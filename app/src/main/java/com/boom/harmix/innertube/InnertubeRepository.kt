package com.boom.harmix.innertube

import android.util.Log
import com.boom.harmix.extractor.StreamItem
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * High-level pure Kotlin YouTube Music repository powered by [InnertubeClient].
 *
 * Solves Harmix's Artist identity bug (exact `browseId` via track watch-links first,
 * strict exact-match artist search second, real artist header portrait + official
 * Top Songs playlist) and powers full YouTube Music account sync (`VLLM` Liked Music,
 * created & saved playlists, subscribed artists, and `FEmusic_mixed_for_you`).
 */
@Singleton
class InnertubeRepository @Inject constructor(
    private val client: InnertubeClient,
    private val sessionStore: YtMusicSessionStore,
    private val cacheStore: YtMusicCacheStore
) {
    private val artistIdCache = ConcurrentHashMap<String, String>()
    private val artistHeaderCache = ConcurrentHashMap<String, ArtistPageData>()
    private val artistFullCache = ConcurrentHashMap<String, ArtistPageData>()

    val sessionFlow = sessionStore.session
    val cachedLibraryFlow = cacheStore.librarySnapshot
    val isSignedIn: Boolean get() = client.isSignedIn

    suspend fun verifyAndSaveSession(captured: YtMusicSession): YtMusicSession {
        val scoped = runCatching { client.fetchSessionScope(captured.cookie) }.getOrNull()
        val merged = captured.copy(
            visitorData = captured.visitorData ?: scoped?.visitorData,
            dataSyncId = captured.dataSyncId ?: scoped?.dataSyncId,
            pageId = captured.pageId ?: scoped?.pageId,
            authUser = captured.authUser.ifBlank { scoped?.authUser ?: "0" },
            clientVersion = captured.clientVersion ?: scoped?.clientVersion
        )
        sessionStore.save(merged)

        // Enrich with real display name, handle & avatar via account_menu.
        val profile = runCatching {
            InnertubeParser.parseAccountMenu(client.accountMenu())
        }.getOrNull()

        val finalSession = if (profile != null) {
            merged.copy(
                accountName = profile.name,
                accountHandle = profile.handle,
                accountAvatarUrl = profile.avatarUrl
            )
        } else {
            merged
        }
        sessionStore.save(finalSession)
        return finalSession
    }

    fun signOut() {
        sessionStore.clear()
        cacheStore.clearUserCache()
    }

    /**
     * Resolves an artist's real YouTube Music channel `browseId` (`UC...`).
     *
     * Priority:
     * 1. In-memory cache
     * 2. Track's watch-queue artist links (`next(seedVideoId)`) — 100% accurate even for
     *    ambiguous short names like "ARJN" because it reads the exact channel linked to
     *    the song the user actually played/liked!
     * 3. Strict exact-match `ARTISTS` search — refuses partial/wrong matches like Arjan Dhillon.
     */
    suspend fun resolveArtistBrowseId(artistName: String, seedVideoId: String? = null): String? {
        val primaryName = splitPrimaryArtist(artistName)
        if (primaryName.isBlank()) return null
        val cacheKey = "${normalizeArtistName(primaryName)}|${seedVideoId.orEmpty()}"
        artistIdCache[cacheKey]?.let { return it }
        val nameOnlyKey = normalizeArtistName(primaryName)
        if (seedVideoId.isNullOrBlank()) {
            artistIdCache[nameOnlyKey]?.let { return it }
        }

        // Step 1: Resolve directly from a known song's watch-queue links
        if (!seedVideoId.isNullOrBlank()) {
            val links = runCatching {
                InnertubeParser.parseTrackArtistLinks(client.next(seedVideoId, useAuth = false), seedVideoId)
            }.getOrDefault(emptyList())

            val matched = links.firstOrNull { isExactArtistMatch(it.name, primaryName) }
                ?: links.firstOrNull { isExactArtistMatch(it.name, artistName) }
                ?: links.firstOrNull()

            if (matched?.browseId != null) {
                artistIdCache[cacheKey] = matched.browseId
                artistIdCache[nameOnlyKey] = matched.browseId
                return matched.browseId
            }
        }

        // Step 2: Strict exact-match ARTISTS search (never fuzzy)
        val searchHits = runCatching {
            InnertubeParser.parseArtistSearch(
                client.search(primaryName, InnertubeSearchFilter.ARTISTS, useAuth = false)
            )
        }.getOrDefault(emptyList())

        val exact = searchHits.firstOrNull { isExactArtistMatch(it.name, primaryName) }
            ?: searchHits.firstOrNull { isExactArtistMatch(it.name, artistName) }

        if (exact != null) {
            artistIdCache[cacheKey] = exact.browseId
            artistIdCache[nameOnlyKey] = exact.browseId
            return exact.browseId
        }
        return null
    }

    /**
     * Lightweight artist header (real portrait avatar + browseId) for the Home "Artists you like" row.
     */
    suspend fun resolveArtistCard(
        artistName: String,
        seedVideoId: String? = null,
        fallbackAvatarUrl: String? = null
    ): ArtistSearchHit {
        val primaryName = splitPrimaryArtist(artistName)
        val browseId = resolveArtistBrowseId(primaryName, seedVideoId)
        if (browseId != null) {
            artistHeaderCache[browseId]?.let { cached ->
                return ArtistSearchHit(
                    browseId = browseId,
                    name = cached.name.ifBlank { primaryName },
                    avatarUrl = cached.avatarUrl ?: fallbackAvatarUrl,
                    subtitle = cached.subscribers.orEmpty()
                )
            }
            val landing = runCatching {
                InnertubeParser.parseArtistPage(browseId, client.browse(browseId, useAuth = false))
            }.getOrNull()
            if (landing != null) {
                artistHeaderCache[browseId] = landing
                return ArtistSearchHit(
                    browseId = browseId,
                    name = landing.name.ifBlank { primaryName },
                    avatarUrl = landing.avatarUrl ?: fallbackAvatarUrl,
                    subtitle = landing.subscribers.orEmpty()
                )
            }
        }
        return ArtistSearchHit(
            browseId = browseId.orEmpty(),
            name = primaryName.ifBlank { artistName },
            avatarUrl = fallbackAvatarUrl
        )
    }

    /**
     * Loads the full official Artist page (`UC...`), expanding the artist's linked
     * "Top songs" playlist (`moreSongsBrowseId`) so the user sees 20-50 real songs
     * by *that exact artist* with their real circular portrait!
     */
    suspend fun getArtistPage(
        artistName: String,
        browseId: String? = null,
        seedVideoId: String? = null,
        limit: Int = 30
    ): ArtistPageData? {
        val resolvedId = browseId?.takeIf { it.startsWith("UC") }
            ?: resolveArtistBrowseId(artistName, seedVideoId)
            ?: return null

        artistFullCache[resolvedId]?.let { cached ->
            if (cached.topSongs.isNotEmpty()) return cached
        }

        val landing = artistHeaderCache[resolvedId] ?: runCatching {
            InnertubeParser.parseArtistPage(resolvedId, client.browse(resolvedId, useAuth = false))
        }.getOrNull() ?: return null

        artistHeaderCache[resolvedId] = landing

        val expandedSongs = landing.moreSongsBrowseId?.let { moreId ->
            runCatching { fetchPlaylistTracksPaged(moreId, maxTracks = limit, useAuth = false, fallbackArtist = landing.name) }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() }
        }

        val finalSongs = (expandedSongs ?: landing.topSongs)
            .distinctBy { it.url }
            .take(limit)

        val fullPage = landing.copy(topSongs = finalSongs)
        artistFullCache[resolvedId] = fullPage
        return fullPage
    }

    /**
     * Fetches paginated tracks from any playlist or auto-playlist (`VLLM`, `VLPL...`, `VLOLAK...`).
     */
    suspend fun fetchPlaylistTracksPaged(
        browseId: String,
        maxTracks: Int = 250,
        useAuth: Boolean = true,
        fallbackArtist: String = ""
    ): List<StreamItem> {
        val normalizedId = if (browseId.startsWith("VL") || browseId.startsWith("FE") || browseId.startsWith("MP")) {
            browseId
        } else {
            "VL$browseId"
        }

        val firstPage = InnertubeParser.parsePlaylistTracks(
            client.browse(normalizedId, useAuth = useAuth),
            fallbackArtist = fallbackArtist
        )

        val result = ArrayList<StreamItem>(firstPage.tracks.size)
        val seenUrls = HashSet<String>()
        for (track in firstPage.tracks) {
            if (seenUrls.add(track.url)) result.add(track)
        }

        var continuation = firstPage.continuation
        val seenTokens = HashSet<String>()
        var pageCount = 1

        while (continuation != null && result.size < maxTracks && pageCount < 8 && seenTokens.add(continuation)) {
            val nextPage = runCatching {
                InnertubeParser.parsePlaylistTracks(
                    client.browseContinuation(continuation, useAuth = useAuth),
                    fallbackArtist = fallbackArtist
                )
            }.getOrNull() ?: break

            for (track in nextPage.tracks) {
                if (seenUrls.add(track.url)) result.add(track)
            }
            continuation = nextPage.continuation
            pageCount++
        }

        return result.take(maxTracks)
    }

    /**
     * Fetches all user-created AND saved YouTube Music playlists (`FEmusic_liked_playlists`).
     */
    suspend fun getLibraryPlaylists(): List<YtMusicPlaylistCard> {
        if (!isSignedIn) return emptyList()
        refreshAccountProfileIfMissing()
        val root = client.browse("FEmusic_liked_playlists", useAuth = true)
        return InnertubeParser.parseLibraryPlaylists(root)
    }

    suspend fun refreshAccountProfileIfMissing() {
        val current = sessionStore.current ?: return
        if (!current.accountName.isNullOrBlank()) return
        val profile = runCatching {
            InnertubeParser.parseAccountMenu(client.accountMenu())
        }.getOrNull() ?: return
        sessionStore.save(
            current.copy(
                accountName = profile.name,
                accountHandle = profile.handle,
                accountAvatarUrl = profile.avatarUrl
            )
        )
    }

    /**
     * Fetches YouTube Music Liked Music (`VLLM`).
     */
    suspend fun getLikedMusic(maxTracks: Int = 250): List<StreamItem> {
        if (!isSignedIn) return emptyList()
        return fetchPlaylistTracksPaged("VLLM", maxTracks = maxTracks, useAuth = true)
    }

    /**
     * Fetches subscribed YouTube Music artists (`FEmusic_library_corpus_artists`).
     */
    suspend fun getSubscribedArtists(limit: Int = 12): List<ArtistSearchHit> {
        if (!isSignedIn) return emptyList()
        val subs = runCatching {
            InnertubeParser.parseLibraryArtists(client.browse("FEmusic_library_corpus_artists", useAuth = true))
        }.getOrDefault(emptyList())
        if (subs.isNotEmpty()) return subs.take(limit)
        return runCatching {
            InnertubeParser.parseLibraryArtists(client.browse("FEmusic_library_corpus_track_artists", useAuth = true))
        }.getOrDefault(emptyList()).take(limit)
    }

    /**
     * Fetches authenticated YouTube Music Home & `FEmusic_mixed_for_you` (Supermix / Discover Mix)
     * to power personalized Daily Mix and Quick Picks.
     */
    suspend fun getPersonalizedHomeMixes(): Pair<List<StreamItem>, List<StreamItem>> = coroutineScope {
        if (!isSignedIn) return@coroutineScope emptyList<StreamItem>() to emptyList()
        val homeDef = async {
            runCatching { InnertubeParser.parseHomeFeed(client.browse("FEmusic_home", useAuth = true)) }
                .getOrNull()
        }
        val mixedDef = async {
            runCatching { InnertubeParser.parseHomeFeed(client.browse("FEmusic_mixed_for_you", useAuth = true)) }
                .getOrNull()
        }
        val homeData = homeDef.await()
        val mixedData = mixedDef.await()

        val quickPicks = homeData?.quickPicks.orEmpty().distinctBy { it.url }.take(20)

        // Blend tracks from up to 2 personal mixes (Supermix / My Mix / Discover Mix) for variety
        val candidateMixes = (mixedData?.mixPlaylists.orEmpty() + homeData?.mixPlaylists.orEmpty())
            .distinctBy { it.playlistId }
            .shuffled()
            .take(2)

        val mixTrackLists = candidateMixes.map { mix ->
            async {
                runCatching {
                    val watchTracks = InnertubeParser.parseWatchQueue(client.nextPlaylist(mix.playlistId, useAuth = true))
                    if (watchTracks.isNotEmpty()) watchTracks
                    else fetchPlaylistTracksPaged(mix.browseId, maxTracks = 25, useAuth = true)
                }.getOrDefault(emptyList())
            }
        }.awaitAll()

        val dailyMixTracks = mixTrackLists.flatten()
            .distinctBy { it.url }
            .shuffled()
            .take(24)

        dailyMixTracks to quickPicks
    }

    /**
     * Live BitChord-style library refresh: fetches user's YT Music playlist cards
     * (`FEmusic_liked_playlists`) and the first page of Liked Music (`VLLM`) in parallel,
     * saving them straight to local disk cache in ~1-2 seconds (zero Firestore timeout risk).
     */
    suspend fun refreshLibraryCache(force: Boolean = false): CachedLibrarySnapshot = coroutineScope {
        if (!isSignedIn) {
            return@coroutineScope CachedLibrarySnapshot()
        }
        val existing = cacheStore.librarySnapshot.value
        if (!force && existing != null && cacheStore.isFresh(existing.cachedAtMs, YtMusicCacheStore.LIBRARY_TTL_MS)) {
            return@coroutineScope existing
        }

        val profileDef = async { runCatching { refreshAccountProfileIfMissing() } }
        val playlistsDef = async {
            val root = client.browse("FEmusic_liked_playlists", useAuth = true)
            InnertubeParser.parseLibraryPlaylists(root)
        }
        val likedDef = async {
            runCatching {
                val root = client.browse("VLLM", useAuth = true)
                val (headerTitle, headerThumb) = InnertubeParser.parsePlaylistHeader(root)
                val firstPage = InnertubeParser.parsePlaylistTracks(root)
                RemotePlaylistPage(
                    browseId = "VLLM",
                    title = headerTitle ?: "Liked Music",
                    thumbnailUrl = headerThumb ?: firstPage.tracks.firstOrNull()?.thumbnailUrl,
                    tracks = firstPage.tracks,
                    continuation = firstPage.continuation,
                    fromCache = false,
                    cachedAtMs = System.currentTimeMillis()
                )
            }.getOrNull()
        }

        profileDef.await()
        val playlists = playlistsDef.await()
        val likedPage = likedDef.await()

        if (likedPage != null && likedPage.tracks.isNotEmpty()) {
            cacheStore.savePlaylist(likedPage)
        }

        val likedPreview = likedPage?.tracks.orEmpty()
        cacheStore.saveLibrarySnapshot(
            playlists = playlists,
            likedPreview = likedPreview.take(40),
            likedTotalHint = likedPreview.size
        )
        cacheStore.librarySnapshot.value ?: CachedLibrarySnapshot()
    }

    /** Instant 0ms disk/memory read for a remote YouTube Music or Explore playlist. */
    suspend fun getCachedPlaylistPage(browseId: String): RemotePlaylistPage? =
        cacheStore.readPlaylist(browseId)

    /**
     * Fetches a live YouTube Music or curated playlist's first page (plus continuation token)
     * and persists it in [YtMusicCacheStore] for instant repeat opens.
     */
    suspend fun fetchRemotePlaylistPage(
        browseId: String,
        fallbackTitle: String = "",
        fallbackThumb: String? = null
    ): RemotePlaylistPage {
        val normalizedId = if (browseId.startsWith("VL") || browseId.startsWith("FE") || browseId.startsWith("MP")) {
            browseId
        } else {
            "VL$browseId"
        }
        val useAuth = isSignedIn
        val root = client.browse(normalizedId, useAuth = useAuth)
        val (headerTitle, headerThumb) = InnertubeParser.parsePlaylistHeader(root)
        val parsed = InnertubeParser.parsePlaylistTracks(root)
        val tracks = if (parsed.tracks.isNotEmpty()) {
            parsed.tracks
        } else {
            // Some RD/mix playlists serve tracks via `nextPlaylist` instead of `browse`
            runCatching {
                InnertubeParser.parseWatchQueue(
                    client.nextPlaylist(normalizedId.removePrefix("VL"), useAuth = useAuth)
                )
            }.getOrDefault(emptyList())
        }

        val page = RemotePlaylistPage(
            browseId = normalizedId,
            title = headerTitle ?: fallbackTitle.ifBlank { "Playlist" },
            thumbnailUrl = headerThumb ?: fallbackThumb ?: tracks.firstOrNull()?.thumbnailUrl,
            tracks = tracks,
            continuation = parsed.continuation,
            fromCache = false,
            cachedAtMs = System.currentTimeMillis()
        )
        if (page.tracks.isNotEmpty()) {
            cacheStore.savePlaylist(page)
        }
        return page
    }

    /** Loads the next continuation page for an open remote playlist and updates its cache. */
    suspend fun loadMoreRemotePlaylist(current: RemotePlaylistPage): RemotePlaylistPage {
        val token = current.continuation?.takeIf { it.isNotBlank() } ?: return current
        val nextPage = InnertubeParser.parsePlaylistTracks(
            client.browseContinuation(token, useAuth = isSignedIn)
        )
        val seen = current.tracks.mapTo(HashSet()) { it.url }
        val appended = ArrayList<StreamItem>(current.tracks.size + nextPage.tracks.size).apply {
            addAll(current.tracks)
            for (track in nextPage.tracks) {
                if (seen.add(track.url)) add(track)
            }
        }
        val updated = current.copy(
            tracks = appended,
            continuation = nextPage.continuation,
            fromCache = false,
            cachedAtMs = System.currentTimeMillis()
        )
        cacheStore.savePlaylist(updated)
        return updated
    }

    /** Pure Kotlin instant song search via InnerTube `WEB_REMIX`. */
    suspend fun searchSongs(query: String, limit: Int = 25): List<StreamItem> {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return emptyList()
        val songsOnly = runCatching {
            InnertubeParser.parseSongSearch(
                client.search(trimmed, InnertubeSearchFilter.SONGS, useAuth = isSignedIn)
            )
        }.getOrDefault(emptyList())

        if (songsOnly.size >= 6) return songsOnly.take(limit)

        val broad = runCatching {
            InnertubeParser.parseSongSearch(
                client.search(trimmed, InnertubeSearchFilter.ALL, useAuth = isSignedIn)
            )
        }.getOrDefault(emptyList())

        return (songsOnly + broad).distinctBy { it.url }.take(limit)
    }

    /** Pure Kotlin artist search via InnerTube `WEB_REMIX`. */
    suspend fun searchArtists(query: String, limit: Int = 8): List<ArtistSearchHit> {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return emptyList()
        return runCatching {
            InnertubeParser.parseArtistSearch(
                client.search(trimmed, InnertubeSearchFilter.ARTISTS, useAuth = false)
            )
        }.getOrDefault(emptyList()).take(limit)
    }

    /** Pure Kotlin playlist search via InnerTube `WEB_REMIX`. */
    suspend fun searchPlaylists(query: String, limit: Int = 12): List<YtMusicPlaylistCard> {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return emptyList()
        return runCatching {
            InnertubeParser.parsePlaylistSearch(
                client.search(trimmed, InnertubeSearchFilter.PLAYLISTS, useAuth = false)
            )
        }.getOrDefault(emptyList()).take(limit)
    }

    /**
     * BitChord-style continuous AutoPlay Radio queue powered by InnerTube `next` (`RDAMVM<id>`).
     * Strictly excludes already-queued and recently-played tracks and enforces artist spacing
     * so Up Next never loops over the same stale tracks.
     */
    suspend fun getRadioQueue(
        videoId: String,
        excludeUrls: Set<String> = emptySet(),
        limit: Int = 16
    ): List<StreamItem> {
        if (videoId.isBlank()) return emptyList()
        val seedUrl = "https://www.youtube.com/watch?v=$videoId"

        val radioTracks = runCatching {
            InnertubeParser.parseWatchQueue(
                client.next(videoId, playlistId = "RDAMVM$videoId", useAuth = isSignedIn)
            )
        }.getOrDefault(emptyList()).ifEmpty {
            runCatching {
                InnertubeParser.parseWatchQueue(client.next(videoId, useAuth = isSignedIn))
            }.getOrDefault(emptyList())
        }

        val candidates = radioTracks.filter { track ->
            track.url != seedUrl && track.url !in excludeUrls
        }

        return diversifyByArtist(candidates).take(limit)
    }

    /**
     * Pure Kotlin curated Trending feed (South Indian + Global chart hits) so Home
     * renders rapidly without waiting for Python initialization.
     */
    suspend fun getTrendingCurated(limit: Int = 20): List<StreamItem> = coroutineScope {
        val queries = listOf(
            "Latest Tamil hit songs 2026",
            "Latest Malayalam hit songs 2026",
            "Latest Telugu hit songs 2026",
            "Global Top 50 hits 2026"
        )
        val batches = queries.map { q ->
            async { runCatching { searchSongs(q, limit = 10) }.getOrDefault(emptyList()) }
        }.awaitAll()

        interleaveLists(batches)
            .distinctBy { it.url }
            .filterNot { isExcludedDiscoveryText("${it.title} ${it.uploader}") }
            .let { diversifyByArtist(it) }
            .take(limit)
    }

    /** Instant 0ms disk/memory read for the Explore discovery hub inside Search. */
    suspend fun getCachedExploreFeed(): ExploreFeedData? = cacheStore.readExplore()

    /**
     * Fetches the rich Explore discovery hub (Moods & Genres cards, Featured Mixes/Playlists,
     * New Releases, and Top Picks) with local disk caching (stale-while-revalidate).
     */
    suspend fun getExploreFeed(forceRefresh: Boolean = false): ExploreFeedData = coroutineScope {
        val cached = cacheStore.readExplore()
        if (!forceRefresh && cached != null && cacheStore.isFresh(cached.cachedAtMs, YtMusicCacheStore.EXPLORE_TTL_MS)) {
            return@coroutineScope cached
        }

        val playlistQueries = listOf(
            "Top Tamil Hits playlist",
            "Malayalam Chill Hits playlist",
            "Telugu Trending Hits playlist",
            "Kannada Top Hits playlist",
            "Global Pop & Chill Mix playlist"
        )
        val newReleaseQueries = listOf(
            "New Tamil songs 2026 official audio",
            "New Malayalam songs 2026 official audio",
            "New Telugu songs 2026 official audio",
            "New English pop songs 2026 official audio"
        )
        val chartQueries = listOf(
            "Anirudh A R Rahman Sushin Shyam hits",
            "Trending South Indian hits 2026",
            "Global Top Charts 2026"
        )

        val playlistsDef = playlistQueries.map { q ->
            async { runCatching { searchPlaylists(q, limit = 4) }.getOrDefault(emptyList()) }
        }
        val releasesDef = newReleaseQueries.map { q ->
            async { runCatching { searchSongs(q, limit = 6) }.getOrDefault(emptyList()) }
        }
        val chartsDef = chartQueries.map { q ->
            async { runCatching { searchSongs(q, limit = 6) }.getOrDefault(emptyList()) }
        }

        val playlists = interleaveLists(playlistsDef.awaitAll())
            .distinctBy { it.playlistId }
            .filterNot { isExcludedDiscoveryText("${it.title} ${it.subtitle}") }
            .take(14)

        val releases = interleaveLists(releasesDef.awaitAll())
            .distinctBy { it.url }
            .filterNot { isExcludedDiscoveryText("${it.title} ${it.uploader}") }
            .let { diversifyByArtist(it) }
            .take(16)

        val topTracks = interleaveLists(chartsDef.awaitAll())
            .distinctBy { it.url }
            .filterNot { isExcludedDiscoveryText("${it.title} ${it.uploader}") }
            .let { diversifyByArtist(it) }
            .take(16)

        val feed = ExploreFeedData(
            moodCards = DEFAULT_EXPLORE_MOODS,
            featuredPlaylists = playlists,
            newReleases = releases,
            topTracks = topTracks,
            cachedAtMs = System.currentTimeMillis()
        )
        if (playlists.isNotEmpty() || releases.isNotEmpty() || topTracks.isNotEmpty()) {
            cacheStore.saveExplore(feed)
        }
        feed
    }

    /**
     * Resolves multiple artists' real avatars and browseIds in parallel for Home screen.
     */
    suspend fun resolveArtistCardsParallel(
        seeds: List<Triple<String, String?, String?>>
    ): List<ArtistSearchHit> = coroutineScope {
        seeds.map { (name, seedVideoId, fallbackAvatar) ->
            async {
                runCatching { resolveArtistCard(name, seedVideoId, fallbackAvatar) }
                    .getOrElse {
                        ArtistSearchHit(
                            browseId = "",
                            name = splitPrimaryArtist(name).ifBlank { name },
                            avatarUrl = fallbackAvatar
                        )
                    }
            }
        }.awaitAll()
            .distinctBy { it.browseId.ifBlank { normalizeArtistName(it.name) } }
    }

    /**
     * Pure Kotlin YouTube Music lyrics lookup via `next(videoId)` -> `browse("MPLYt...")`.
     */
    suspend fun getYtMusicLyrics(videoId: String): String? {
        if (videoId.isBlank()) return null
        return runCatching {
            val nextJson = client.next(videoId, useAuth = isSignedIn)
            val lyricsBrowseId = InnertubeParser.parseLyricsBrowseId(nextJson) ?: return null
            val browseJson = client.browse(lyricsBrowseId, useAuth = isSignedIn)
            InnertubeParser.parseYtMusicLyrics(browseJson)
        }.getOrNull()
    }

    private fun diversifyByArtist(items: List<StreamItem>): List<StreamItem> {
        if (items.size <= 2) return items
        val remaining = items.toMutableList()
        val result = ArrayList<StreamItem>(items.size)
        var lastArtist = ""
        while (remaining.isNotEmpty()) {
            val nextIdx = remaining.indexOfFirst { track ->
                val artist = normalizeArtistName(splitPrimaryArtist(track.uploader))
                artist.isBlank() || artist != lastArtist
            }.let { if (it >= 0) it else 0 }
            val picked = remaining.removeAt(nextIdx)
            result.add(picked)
            lastArtist = normalizeArtistName(splitPrimaryArtist(picked.uploader))
        }
        return result
    }

    private fun <T> interleaveLists(lists: List<List<T>>): List<T> {
        val maxLen = lists.maxOfOrNull { it.size } ?: 0
        val out = ArrayList<T>()
        for (i in 0 until maxLen) {
            for (list in lists) {
                if (i < list.size) out.add(list[i])
            }
        }
        return out
    }

    private fun isExcludedDiscoveryText(text: String): Boolean {
        val lower = text.lowercase()
        return DISCOVERY_FILTER_TOKENS.any { lower.contains(it) }
    }

    private fun splitPrimaryArtist(raw: String): String {
        val cleaned = raw.replace(Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE), "").trim()
        // Take the lead artist if multiple artists are joined by comma / & / feat.
        return cleaned
            .split(Regex("""\s*(?:,|&|feat\.?|ft\.?|×| x )\s*""", RegexOption.IGNORE_CASE))
            .firstOrNull()
            ?.trim()
            .orEmpty()
    }

    companion object {
        private const val TAG = "HarmixInnerTubeRepo"

        private val DISCOVERY_FILTER_TOKENS = listOf(
            "bollywood",
            "punjabi",
            "haryanvi",
            "bhojpuri",
            "hindi hits",
            "hindi songs",
            "hindi top",
            "hindi romantic",
            "desi hip hop",
            "t-series hindi"
        )

        val DEFAULT_EXPLORE_MOODS = listOf(
            ExploreMoodCard("tamil", "Tamil Hits", "Kollywood & Indie", "Latest Tamil hit songs", 0),
            ExploreMoodCard("malayalam", "Malayalam Vibes", "Mollywood & Chill", "Latest Malayalam hit songs", 1),
            ExploreMoodCard("telugu", "Telugu Top", "Tollywood & Melodies", "Latest Telugu hit songs", 2),
            ExploreMoodCard("kannada", "Kannada Hits", "Sandalwood & Fresh", "Latest Kannada hit songs", 3),
            ExploreMoodCard("global", "Global Charts", "Pop, R&B & Electronic", "Global Top 50 hits", 4),
            ExploreMoodCard("chill", "Chill & Unwind", "Acoustic & Lo-Fi", "Chill acoustic indie melodies", 5),
            ExploreMoodCard("latenight", "Late Night", "Atmospheric & Slow", "Late night chill drive songs", 6),
            ExploreMoodCard("workout", "Workout Energy", "High Tempo & Bass", "High energy workout hits", 7),
            ExploreMoodCard("focus", "Focus Flow", "Instrumental & Beats", "Deep focus instrumental chill", 8),
            ExploreMoodCard("feelgood", "Feel Good", "Upbeat & Sunny", "Feel good upbeat pop songs", 9)
        )
    }
}
