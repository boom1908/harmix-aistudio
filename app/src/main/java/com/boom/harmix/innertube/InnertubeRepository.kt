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
    private val sessionStore: YtMusicSessionStore
) {
    private val artistIdCache = ConcurrentHashMap<String, String>()
    private val artistHeaderCache = ConcurrentHashMap<String, ArtistPageData>()
    private val artistFullCache = ConcurrentHashMap<String, ArtistPageData>()

    val sessionFlow = sessionStore.session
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

        val quickPicks = homeData?.quickPicks.orEmpty().take(16)

        // Resolve the first personal mix (My Supermix / My Mix 1) into actual tracks for Daily Mix!
        val candidateMixes = (mixedData?.mixPlaylists.orEmpty() + homeData?.mixPlaylists.orEmpty())
            .distinctBy { it.playlistId }
        val dailyMixTracks = candidateMixes.firstOrNull()?.let { mix ->
            runCatching {
                val watchTracks = InnertubeParser.parseWatchQueue(client.nextPlaylist(mix.playlistId, useAuth = true))
                if (watchTracks.isNotEmpty()) watchTracks
                else fetchPlaylistTracksPaged(mix.browseId, maxTracks = 25, useAuth = true)
            }.getOrDefault(emptyList())
        }.orEmpty().take(20)

        dailyMixTracks to quickPicks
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
    }
}
