package com.boom.harmix.innertube

import com.boom.harmix.diagnostics.AppLogger
import com.boom.harmix.extractor.StreamItem
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * High-level pure Kotlin YouTube Music repository powered by [InnertubeClient] and
 * [YtMusicCacheStore].
 *
 * Powers 2-way YouTube Music sync (Liked Music `VLLM`, playlist create/add/remove/rename/delete,
 * artist subscribe/unsubscribe, live search suggestions & synced history, playback history),
 * local disk caching for 0ms opens, Explore discovery, and session-aware AutoPlay Radio.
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
    val cachedHistoryFlow = cacheStore.historySnapshot
    val syncHistoryEnabledFlow = sessionStore.syncHistoryEnabled
    val audioQualityFlow = sessionStore.audioQuality

    val likedUrlsFlow: Flow<Set<String>> = cachedLibraryFlow.map { snap ->
        val urls = HashSet<String>()
        snap?.likedUrls?.forEach { urls.add(canonicalYouTubeUrl(it)) }
        snap?.likedPreview?.forEach { urls.add(canonicalYouTubeUrl(it.url)) }
        urls
    }

    val likedSongsFlow: Flow<List<StreamItem>> = cachedLibraryFlow.map { snap ->
        snap?.likedPreview.orEmpty().map { it.toStreamItem() }
    }

    val subscribedArtistIdsFlow: Flow<Set<String>> = cachedLibraryFlow.map { snap ->
        snap?.subscribedArtists.orEmpty().mapTo(HashSet()) { it.browseId }
    }

    val isSignedIn: Boolean get() = client.isSignedIn

    fun setSyncHistoryEnabled(enabled: Boolean) = sessionStore.setSyncHistoryEnabled(enabled)

    fun setAudioQuality(quality: AudioQuality) = sessionStore.setAudioQuality(quality)

    fun isMigrationMarkedDone(uid: String): Boolean = sessionStore.isMigrationMarkedDone(uid)

    fun markMigrationDone(uid: String) = sessionStore.markMigrationDone(uid)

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

        val profile = runCatching {
            InnertubeParser.parseAccountMenu(client.accountMenu())
        }.getOrNull()

        val finalSession = if (profile != null) {
            merged.copy(
                accountName = profile.name,
                accountHandle = profile.handle,
                accountEmail = profile.email,
                accountAvatarUrl = profile.avatarUrl
            )
        } else {
            merged
        }
        sessionStore.save(finalSession)
        AppLogger.i(TAG, "Verified YT Music session: name=${finalSession.accountName}, email=${finalSession.accountEmail}")
        return finalSession
    }

    fun signOut() {
        AppLogger.i(TAG, "Signing out of YouTube Music session")
        sessionStore.clear()
        cacheStore.clearUserCache()
    }

    // ---- 2-Way YouTube Music Write Operations (Optimistic Cache + Remote Sync) ----

    suspend fun toggleLikeTrack(item: StreamItem): Boolean {
        val videoId = extractVideoIdFromUrl(item.url)
            ?: throw IllegalArgumentException("Track has no YouTube videoId")
        val normalizedItem = item.copy(url = canonicalYouTubeUrl(item.url))
        val snap = cachedLibraryFlow.value
        val currentUrls = HashSet<String>().apply {
            snap?.likedUrls?.forEach { add(canonicalYouTubeUrl(it)) }
            snap?.likedPreview?.forEach { add(canonicalYouTubeUrl(it.url)) }
        }
        val currentlyLiked = isUrlLiked(normalizedItem.url, currentUrls)
        val targetLiked = !currentlyLiked

        cacheStore.updateLikedOptimistic(normalizedItem, targetLiked)
        if (!isSignedIn) return targetLiked

        return try {
            val response = if (targetLiked) client.likeVideo(videoId) else client.removeLikeVideo(videoId)
            val info = InnertubeParser.parseMutationResponse(response)
            if (info.loggedOut) {
                throw IllegalStateException("YouTube Music session expired — please reconnect in Account.")
            }
            AppLogger.i(
                TAG,
                "2-way like=$targetLiked synced to YT Music for $videoId (actions=${info.actionCount}, toast=${info.toastText ?: "ok"})"
            )
            targetLiked
        } catch (e: Exception) {
            AppLogger.e(TAG, "2-way like=$targetLiked failed for $videoId; rolling back cache", e)
            cacheStore.updateLikedOptimistic(normalizedItem, currentlyLiked)
            throw e
        }
    }

    suspend fun createYtPlaylist(
        title: String,
        initialTracks: List<StreamItem> = emptyList(),
        privacyStatus: String = "PRIVATE"
    ): YtMusicPlaylistCard {
        val cleanTitle = title.trim().ifBlank { "Untitled Playlist" }
        val videoIds = initialTracks.mapNotNull { extractVideoIdFromUrl(it.url) }.distinct()
        val playlistId = client.createPlaylist(cleanTitle, videoIds, privacyStatus)
        val card = YtMusicPlaylistCard(
            browseId = "VL$playlistId",
            playlistId = playlistId,
            title = cleanTitle,
            subtitle = if (videoIds.isNotEmpty()) "${videoIds.size} songs" else "YouTube Music",
            thumbnailUrl = initialTracks.firstOrNull()?.thumbnailUrl,
            isEditable = true
        )
        cacheStore.addPlaylistCardOptimistic(card, initialTracks)
        AppLogger.i(TAG, "Created YT Music playlist '$cleanTitle' ($playlistId, ${videoIds.size} tracks)")
        return card
    }

    suspend fun addTracksToYtPlaylist(playlistId: String, items: List<StreamItem>) {
        val videoIds = items.mapNotNull { extractVideoIdFromUrl(it.url) }.distinct()
        if (videoIds.isEmpty()) return
        val cleanId = playlistId.removePrefix("VL")
        client.addVideosToPlaylist(cleanId, videoIds)
        cacheStore.appendTracksToPlaylistOptimistic(cleanId, items)
        AppLogger.i(TAG, "Added ${videoIds.size} track(s) to YT Music playlist $cleanId")
    }

    suspend fun removeTrackFromYtPlaylist(
        playlistId: String,
        item: StreamItem,
        knownSetVideoId: String? = null
    ) {
        val cleanId = playlistId.removePrefix("VL")
        val videoId = extractVideoIdFromUrl(item.url)
            ?: throw IllegalArgumentException("Track has no videoId")

        // Ensure we have setVideoId (refresh playlist once if not cached yet)
        var setVideoId = knownSetVideoId
            ?: cacheStore.readPlaylist("VL$cleanId")?.setVideoIds?.get(videoId)
        if (setVideoId.isNullOrBlank()) {
            val fresh = fetchRemotePlaylistPage("VL$cleanId")
            setVideoId = fresh.setVideoIds[videoId]
        }
        if (setVideoId.isNullOrBlank()) {
            throw IllegalStateException("Couldn't find track entry ID to remove from playlist.")
        }

        client.removeVideoFromPlaylist(cleanId, videoId, setVideoId)
        cacheStore.removeTrackFromPlaylistOptimistic(cleanId, item.url)
        AppLogger.i(TAG, "Removed $videoId from YT Music playlist $cleanId")
    }

    suspend fun renameYtPlaylist(playlistId: String, newTitle: String) {
        val trimmed = newTitle.trim()
        if (trimmed.isBlank()) return
        val cleanId = playlistId.removePrefix("VL")
        client.renamePlaylist(cleanId, trimmed)
        cacheStore.renamePlaylistOptimistic(cleanId, trimmed)
        AppLogger.i(TAG, "Renamed YT Music playlist $cleanId to '$trimmed'")
    }

    suspend fun deleteYtPlaylist(playlistId: String) {
        val cleanId = playlistId.removePrefix("VL")
        client.deletePlaylist(cleanId)
        cacheStore.deletePlaylistOptimistic(cleanId)
        AppLogger.i(TAG, "Deleted YT Music playlist $cleanId")
    }

    suspend fun toggleSubscribeArtist(
        channelId: String,
        name: String,
        avatarUrl: String?,
        currentlySubscribed: Boolean
    ): Boolean {
        if (!channelId.startsWith("UC")) return currentlySubscribed
        val target = !currentlySubscribed
        val hit = ArtistSearchHit(browseId = channelId, name = name, avatarUrl = avatarUrl)
        cacheStore.updateSubscribedArtistOptimistic(hit, target)
        return try {
            if (target) client.subscribeChannel(channelId) else client.unsubscribeChannel(channelId)
            // Update cached artist page so reopening reflects the new state
            artistFullCache[channelId]?.let { artistFullCache[channelId] = it.copy(isSubscribed = target) }
            artistHeaderCache[channelId]?.let { artistHeaderCache[channelId] = it.copy(isSubscribed = target) }
            AppLogger.i(TAG, "2-way artist subscribe=$target synced for $name ($channelId)")
            target
        } catch (e: Exception) {
            cacheStore.updateSubscribedArtistOptimistic(hit, currentlySubscribed)
            AppLogger.e(TAG, "Artist subscribe toggle failed for $channelId", e)
            throw e
        }
    }

    suspend fun getSearchSuggestions(input: String): List<SearchSuggestionItem> {
        return runCatching {
            InnertubeParser.parseSearchSuggestions(
                client.getSearchSuggestions(input, useAuth = isSignedIn)
            )
        }.getOrDefault(emptyList())
    }

    suspend fun removeSearchHistorySuggestion(feedbackToken: String) {
        if (!isSignedIn || feedbackToken.isBlank()) return
        runCatching {
            client.sendFeedback(listOf(feedbackToken))
            AppLogger.i(TAG, "Deleted YT Music synced search history item")
        }.onFailure {
            AppLogger.w(TAG, "Failed deleting YT Music search history item", it)
        }
    }

    suspend fun resolveTrackByVideoId(videoId: String): StreamItem {
        val fallback = StreamItem(
            title = "YouTube Track",
            url = "https://www.youtube.com/watch?v=$videoId",
            thumbnailUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
            uploader = ""
        )
        return runCatching {
            InnertubeParser.parseTrackFromWatchNext(
                client.next(videoId, useAuth = isSignedIn),
                targetVideoId = videoId
            )
        }.getOrNull() ?: fallback
    }

    suspend fun refreshListeningHistory(): List<StreamItem> {
        if (!isSignedIn) return emptyList()
        val parsed = runCatching {
            InnertubeParser.parsePlaylistTracks(client.browse("FEmusic_history", useAuth = true))
        }.getOrNull() ?: return cacheStore.historySnapshot.value
        if (parsed.tracks.isNotEmpty()) {
            cacheStore.saveListeningHistory(parsed.tracks)
        }
        return parsed.tracks
    }

    suspend fun reportPlaybackToYtMusic(item: StreamItem) {
        if (!isSignedIn || !sessionStore.syncHistoryEnabled.value) return
        if (extractVideoIdFromUrl(item.url) == null) return
        // Optimistic local history update; full 3-step YouTube Music reporting
        // (playback + atr + watchtime) is handled continuously by PlaybackHistoryTracker.
        cacheStore.prependListeningHistoryOptimistic(item)
    }

    // ---- Artist Identity & Pages ----

    suspend fun resolveArtistBrowseId(artistName: String, seedVideoId: String? = null): String? {
        val primaryName = splitPrimaryArtist(artistName)
        if (primaryName.isBlank()) return null
        val cacheKey = "${normalizeArtistName(primaryName)}|${seedVideoId.orEmpty()}"
        artistIdCache[cacheKey]?.let { return it }
        val nameOnlyKey = normalizeArtistName(primaryName)
        if (seedVideoId.isNullOrBlank()) {
            artistIdCache[nameOnlyKey]?.let { return it }
        }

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

        val landing = runCatching {
            InnertubeParser.parseArtistPage(resolvedId, client.browse(resolvedId, useAuth = isSignedIn))
        }.getOrNull() ?: artistHeaderCache[resolvedId] ?: return null

        artistHeaderCache[resolvedId] = landing

        val expandedSongs = landing.moreSongsBrowseId?.let { moreId ->
            runCatching { fetchPlaylistTracksPaged(moreId, maxTracks = limit, useAuth = false, fallbackArtist = landing.name) }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() }
        }

        val finalSongs = (expandedSongs ?: landing.topSongs)
            .distinctBy { it.url }
            .take(limit)

        val subscribedFromCache = cachedLibraryFlow.value?.subscribedArtists
            ?.any { it.browseId == resolvedId } == true

        val fullPage = landing.copy(
            topSongs = finalSongs,
            isSubscribed = landing.isSubscribed || subscribedFromCache
        )
        artistFullCache[resolvedId] = fullPage
        return fullPage
    }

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
                accountEmail = profile.email ?: current.accountEmail,
                accountAvatarUrl = profile.avatarUrl
            )
        )
    }

    suspend fun getLikedMusic(maxTracks: Int = 250): List<StreamItem> {
        if (!isSignedIn) return emptyList()
        return fetchPlaylistTracksPaged("VLLM", maxTracks = maxTracks, useAuth = true)
    }

    suspend fun getSubscribedArtists(limit: Int = 30): List<ArtistSearchHit> {
        if (!isSignedIn) return emptyList()
        val subs = runCatching {
            InnertubeParser.parseLibraryArtists(client.browse("FEmusic_library_corpus_artists", useAuth = true))
        }.getOrDefault(emptyList())
        if (subs.isNotEmpty()) return subs.take(limit)
        return runCatching {
            InnertubeParser.parseLibraryArtists(client.browse("FEmusic_library_corpus_track_artists", useAuth = true))
        }.getOrDefault(emptyList()).take(limit)
    }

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
     * Live BitChord-style library refresh: fetches user's YT Music playlist cards,
     * Liked Music (`VLLM`), and subscribed artists in parallel and persists ALL of them
     * into [YtMusicCacheStore] for 0ms opens and offline browsing.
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
                val (headerTitle, headerThumb, _) = InnertubeParser.parsePlaylistHeader(root)
                val firstPage = InnertubeParser.parsePlaylistTracks(root)

                val allTracks = ArrayList<StreamItem>(firstPage.tracks.size)
                val seenUrls = HashSet<String>()
                for (track in firstPage.tracks) {
                    val normalized = track.copy(url = canonicalYouTubeUrl(track.url))
                    if (seenUrls.add(normalized.url)) allTracks.add(normalized)
                }
                val allSetVideoIds = LinkedHashMap<String, String>(firstPage.setVideoIds)

                // Paginate all of Liked Music (VLLM) so every liked song keeps its filled heart!
                var continuation = firstPage.continuation
                val seenTokens = HashSet<String>()
                var pageCount = 1
                while (!continuation.isNullOrBlank() && pageCount < 25 && seenTokens.add(continuation)) {
                    val nextPage = runCatching {
                        InnertubeParser.parsePlaylistTracks(
                            client.browseContinuation(continuation, useAuth = true)
                        )
                    }.getOrNull() ?: break
                    var added = 0
                    for (track in nextPage.tracks) {
                        val normalized = track.copy(url = canonicalYouTubeUrl(track.url))
                        if (seenUrls.add(normalized.url)) {
                            allTracks.add(normalized)
                            added++
                        }
                    }
                    allSetVideoIds.putAll(nextPage.setVideoIds)
                    val nextToken = nextPage.continuation
                    if (added == 0 && nextToken == continuation) break
                    continuation = nextToken
                    pageCount++
                }

                RemotePlaylistPage(
                    browseId = "VLLM",
                    title = headerTitle ?: "Liked Music",
                    thumbnailUrl = headerThumb ?: allTracks.firstOrNull()?.thumbnailUrl,
                    tracks = allTracks,
                    continuation = continuation,
                    setVideoIds = allSetVideoIds,
                    isEditable = false,
                    fromCache = false,
                    cachedAtMs = System.currentTimeMillis()
                )
            }.getOrNull()
        }
        val artistsDef = async {
            runCatching { getSubscribedArtists(limit = 40) }.getOrDefault(emptyList())
        }

        profileDef.await()
        val playlists = playlistsDef.await()
        val likedPage = likedDef.await()
        val subscribedArtists = artistsDef.await()

        val savedLikedPage = if (likedPage != null && likedPage.tracks.isNotEmpty()) {
            cacheStore.savePlaylist(likedPage)
        } else {
            likedPage
        }

        cacheStore.saveLibrarySnapshot(
            playlists = playlists,
            likedTracks = savedLikedPage?.tracks,
            isCompleteLikedList = savedLikedPage != null && savedLikedPage.continuation.isNullOrBlank(),
            likedTotalHint = savedLikedPage?.tracks?.size ?: 0,
            subscribedArtists = subscribedArtists
        )
        AppLogger.i(
            TAG,
            "Refreshed YT Music cache: ${playlists.size} playlists, ${savedLikedPage?.tracks?.size ?: -1} liked (complete=${savedLikedPage?.continuation.isNullOrBlank()}), ${subscribedArtists.size} artists"
        )
        cacheStore.librarySnapshot.value ?: CachedLibrarySnapshot()
    }

    suspend fun getCachedPlaylistPage(browseId: String): RemotePlaylistPage? =
        cacheStore.readPlaylist(browseId)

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
        val (headerTitle, headerThumb, headerEditable) = InnertubeParser.parsePlaylistHeader(root)
        val parsed = InnertubeParser.parsePlaylistTracks(root)
        val rawTracks = if (parsed.tracks.isNotEmpty()) {
            parsed.tracks
        } else {
            runCatching {
                InnertubeParser.parseWatchQueue(
                    client.nextPlaylist(normalizedId.removePrefix("VL"), useAuth = useAuth)
                )
            }.getOrDefault(emptyList())
        }
        val tracks = rawTracks.map { it.copy(url = canonicalYouTubeUrl(it.url)) }

        val isEditable = headerEditable && !normalizedId.equals("VLLM", ignoreCase = true)

        val page = RemotePlaylistPage(
            browseId = normalizedId,
            title = headerTitle ?: fallbackTitle.ifBlank { "Playlist" },
            thumbnailUrl = headerThumb ?: fallbackThumb ?: tracks.firstOrNull()?.thumbnailUrl,
            tracks = tracks,
            continuation = parsed.continuation,
            setVideoIds = parsed.setVideoIds,
            isEditable = isEditable,
            fromCache = false,
            cachedAtMs = System.currentTimeMillis()
        )
        AppLogger.d(
            TAG,
            "Loaded playlist $normalizedId page 1: ${tracks.size} tracks, hasMore=${!parsed.continuation.isNullOrBlank()}"
        )
        return if (page.tracks.isNotEmpty() || isEditable) {
            cacheStore.savePlaylist(page)
        } else {
            page
        }
    }

    suspend fun loadMoreRemotePlaylist(current: RemotePlaylistPage): RemotePlaylistPage {
        val token = current.continuation?.takeIf { it.isNotBlank() } ?: return current
        val nextPage = InnertubeParser.parsePlaylistTracks(
            client.browseContinuation(token, useAuth = isSignedIn)
        )
        val seen = current.tracks.mapTo(HashSet()) { canonicalYouTubeUrl(it.url) }
        var addedCount = 0
        val appended = ArrayList<StreamItem>(current.tracks.size + nextPage.tracks.size).apply {
            addAll(current.tracks)
            for (track in nextPage.tracks) {
                val normalized = track.copy(url = canonicalYouTubeUrl(track.url))
                if (seen.add(normalized.url)) {
                    add(normalized)
                    addedCount++
                }
            }
        }
        val nextToken = nextPage.continuation?.takeIf { it.isNotBlank() && it != token }
        val mergedSetIds = current.setVideoIds + nextPage.setVideoIds
        val updated = current.copy(
            tracks = appended,
            continuation = if (addedCount == 0 && nextToken == null) null else nextToken,
            setVideoIds = mergedSetIds,
            fromCache = false,
            cachedAtMs = System.currentTimeMillis()
        )
        AppLogger.d(
            TAG,
            "Loaded playlist ${current.browseId} continuation: +$addedCount tracks (total=${appended.size}, hasMore=${!updated.continuation.isNullOrBlank()})"
        )
        return cacheStore.savePlaylist(updated)
    }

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

    suspend fun searchArtists(query: String, limit: Int = 8): List<ArtistSearchHit> {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return emptyList()
        return runCatching {
            InnertubeParser.parseArtistSearch(
                client.search(trimmed, InnertubeSearchFilter.ARTISTS, useAuth = false)
            )
        }.getOrDefault(emptyList()).take(limit)
    }

    suspend fun searchPlaylists(query: String, limit: Int = 12): List<YtMusicPlaylistCard> {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return emptyList()
        return runCatching {
            InnertubeParser.parsePlaylistSearch(
                client.search(trimmed, InnertubeSearchFilter.PLAYLISTS, useAuth = false)
            )
        }.getOrDefault(emptyList()).take(limit)
    }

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

    private val moodPlaylistCache = java.util.concurrent.ConcurrentHashMap<String, YtMusicPlaylistCard>()

    suspend fun getCachedExploreFeed(): ExploreFeedData? = cacheStore.readExplore()

    suspend fun getExploreFeed(forceRefresh: Boolean = false): ExploreFeedData = coroutineScope {
        val cached = cacheStore.readExplore()
        if (!forceRefresh && cached != null && cached.moodCards.isNotEmpty() &&
            cacheStore.isFresh(cached.cachedAtMs, YtMusicCacheStore.EXPLORE_TTL_MS)
        ) {
            return@coroutineScope cached
        }

        // Fetch YouTube Music's real Moods & Genres hub (BitChord-style FEmusic_moods_and_genres)
        val remoteMoods = runCatching {
            val json = client.browse("FEmusic_moods_and_genres", useAuth = isSignedIn)
            InnertubeParser.parseMoodsAndGenres(json)
        }.getOrDefault(emptyList())
            .filterNot { isExcludedDiscoveryText("${it.title} ${it.subtitle}") }

        // Pair curated regional + global mood tiles with live YT Music mood/genre categories
        val mergedMoods = buildList {
            val seenTitles = HashSet<String>()
            DEFAULT_EXPLORE_MOODS.forEach { card ->
                // If YouTube Music returned a live category matching this mood, attach its browse endpoint
                val liveMatch = remoteMoods.firstOrNull {
                    it.title.equals(card.title, ignoreCase = true) ||
                        it.title.contains(card.id, ignoreCase = true)
                }
                val enriched = if (liveMatch != null) {
                    card.copy(browseId = liveMatch.browseId, params = liveMatch.params)
                } else {
                    card
                }
                if (seenTitles.add(enriched.title.lowercase())) {
                    add(enriched)
                }
            }
            var accent = DEFAULT_EXPLORE_MOODS.size
            remoteMoods.forEach { remote ->
                if (size >= 16) return@forEach
                val lower = remote.title.lowercase()
                if (seenTitles.add(lower)) {
                    add(remote.copy(accentIndex = accent++ % 10))
                }
            }
        }

        val feed = ExploreFeedData(
            moodCards = mergedMoods.ifEmpty { DEFAULT_EXPLORE_MOODS },
            cachedAtMs = System.currentTimeMillis()
        )
        cacheStore.saveExplore(feed)
        feed
    }

    /**
     * Resolves a tapped Explore mood/genre tile directly to a curated YouTube Music playlist.
     * Prefers the live `FEmusic_moods_and_genres_category` browse endpoint when present,
     * falling back to curated playlist search, and caches the resolved playlist in memory.
     */
    suspend fun resolveMoodPlaylist(mood: ExploreMoodCard): YtMusicPlaylistCard? {
        mood.playlistBrowseId?.takeIf { it.isNotBlank() }?.let { bid ->
            return YtMusicPlaylistCard(
                browseId = bid,
                playlistId = bid.removePrefix("VL"),
                title = mood.title,
                subtitle = mood.subtitle
            )
        }
        moodPlaylistCache[mood.id]?.let { return it }

        val fromCategory = if (!mood.browseId.isNullOrBlank()) {
            runCatching {
                val json = client.browse(mood.browseId, params = mood.params, useAuth = isSignedIn)
                InnertubeParser.parseCategoryPlaylists(json)
            }.getOrDefault(emptyList())
                .filterNot { isExcludedDiscoveryText("${it.title} ${it.subtitle}") }
        } else {
            emptyList()
        }

        val candidates = fromCategory.ifEmpty {
            val searchQuery = if (mood.query.contains("playlist", ignoreCase = true)) {
                mood.query
            } else {
                "${mood.query} playlist"
            }
            runCatching { searchPlaylists(searchQuery, limit = 10) }
                .getOrDefault(emptyList())
                .filterNot { isExcludedDiscoveryText("${it.title} ${it.subtitle}") }
        }

        val picked = candidates.firstOrNull {
            it.playlistId.startsWith("RDCLAK") || it.subtitle.contains("YouTube Music", ignoreCase = true)
        } ?: candidates.firstOrNull()

        if (picked != null) {
            moodPlaylistCache[mood.id] = picked
        }
        return picked
    }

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
