package com.boom.harmix.innertube

import android.content.Context
import android.util.Log
import com.boom.harmix.extractor.StreamItem
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class CachedTrackDto(
    val title: String,
    val url: String,
    val thumbnailUrl: String? = null,
    val uploader: String = "",
    val durationSeconds: Int? = null
) {
    fun toStreamItem(): StreamItem = StreamItem(
        title = title,
        url = url,
        thumbnailUrl = thumbnailUrl,
        uploader = uploader,
        durationSeconds = durationSeconds
    )

    companion object {
        fun from(item: StreamItem): CachedTrackDto = CachedTrackDto(
            title = item.title,
            url = item.url,
            thumbnailUrl = item.thumbnailUrl,
            uploader = item.uploader,
            durationSeconds = item.durationSeconds
        )
    }
}

@Serializable
data class CachedArtistDto(
    val browseId: String,
    val name: String,
    val avatarUrl: String? = null,
    val subtitle: String = ""
) {
    fun toModel(): ArtistSearchHit = ArtistSearchHit(
        browseId = browseId,
        name = name,
        avatarUrl = avatarUrl,
        subtitle = subtitle
    )

    companion object {
        fun from(hit: ArtistSearchHit): CachedArtistDto = CachedArtistDto(
            browseId = hit.browseId,
            name = hit.name,
            avatarUrl = hit.avatarUrl,
            subtitle = hit.subtitle
        )
    }
}

@Serializable
data class CachedPlaylistCardDto(
    val browseId: String,
    val playlistId: String,
    val title: String,
    val subtitle: String = "",
    val thumbnailUrl: String? = null,
    val isEditable: Boolean = false
) {
    fun toModel(): YtMusicPlaylistCard = YtMusicPlaylistCard(
        browseId = browseId,
        playlistId = playlistId,
        title = title,
        subtitle = subtitle,
        thumbnailUrl = thumbnailUrl,
        isEditable = isEditable
    )

    companion object {
        fun from(card: YtMusicPlaylistCard): CachedPlaylistCardDto = CachedPlaylistCardDto(
            browseId = card.browseId,
            playlistId = card.playlistId,
            title = card.title,
            subtitle = card.subtitle,
            thumbnailUrl = card.thumbnailUrl,
            isEditable = card.isEditable
        )
    }
}

@Serializable
data class PendingLikeMutation(
    val item: CachedTrackDto,
    val liked: Boolean,
    val timestampMs: Long
)

@Serializable
data class CachedLibrarySnapshot(
    val playlists: List<CachedPlaylistCardDto> = emptyList(),
    val likedPreview: List<CachedTrackDto> = emptyList(),
    val likedUrls: Set<String> = emptySet(),
    val subscribedArtists: List<CachedArtistDto> = emptyList(),
    val likedTotalHint: Int = 0,
    val cachedAtMs: Long = 0L,
    val pendingLikeMutations: Map<String, PendingLikeMutation> = emptyMap()
)

@Serializable
data class CachedPlaylistPageSnapshot(
    val browseId: String,
    val title: String,
    val thumbnailUrl: String? = null,
    val tracks: List<CachedTrackDto> = emptyList(),
    val continuation: String? = null,
    val setVideoIds: Map<String, String> = emptyMap(),
    val isEditable: Boolean = false,
    val cachedAtMs: Long = 0L
) {
    fun toRemotePlaylistPage(): RemotePlaylistPage = RemotePlaylistPage(
        browseId = browseId,
        title = title,
        thumbnailUrl = thumbnailUrl,
        tracks = tracks.map { it.toStreamItem() },
        continuation = continuation,
        setVideoIds = setVideoIds,
        isEditable = isEditable,
        fromCache = true,
        cachedAtMs = cachedAtMs
    )
}

@Serializable
data class CachedExploreMoodDto(
    val id: String,
    val title: String,
    val subtitle: String,
    val query: String,
    val accentIndex: Int = 0,
    val browseId: String? = null,
    val params: String? = null,
    val playlistBrowseId: String? = null
) {
    fun toModel(): ExploreMoodCard = ExploreMoodCard(
        id = id,
        title = title,
        subtitle = subtitle,
        query = query,
        accentIndex = accentIndex,
        browseId = browseId,
        params = params,
        playlistBrowseId = playlistBrowseId
    )

    companion object {
        fun from(card: ExploreMoodCard): CachedExploreMoodDto = CachedExploreMoodDto(
            id = card.id,
            title = card.title,
            subtitle = card.subtitle,
            query = card.query,
            accentIndex = card.accentIndex,
            browseId = card.browseId,
            params = card.params,
            playlistBrowseId = card.playlistBrowseId
        )
    }
}

@Serializable
data class CachedExploreSnapshot(
    val moodCards: List<CachedExploreMoodDto> = emptyList(),
    val featuredPlaylists: List<CachedPlaylistCardDto> = emptyList(),
    val newReleases: List<CachedTrackDto> = emptyList(),
    val topTracks: List<CachedTrackDto> = emptyList(),
    val cachedAtMs: Long = 0L
) {
    fun toExploreFeedData(): ExploreFeedData = ExploreFeedData(
        moodCards = moodCards.map { it.toModel() },
        featuredPlaylists = featuredPlaylists.map { it.toModel() },
        newReleases = newReleases.map { it.toStreamItem() },
        topTracks = topTracks.map { it.toStreamItem() },
        cachedAtMs = cachedAtMs
    )
}

@Serializable
data class CachedHistorySnapshot(
    val tracks: List<CachedTrackDto> = emptyList(),
    val cachedAtMs: Long = 0L
)

/**
 * Local JSON disk + in-memory cache for EVERYTHING synced from YouTube Music:
 * playlists, Liked Music (`VLLM`), subscribed artists, per-playlist tracklists
 * (with `setVideoIds` for 2-way edits), listening history, and Explore shelves.
 *
 * Enables 0ms opens, instant optimistic 2-way mutations, and full offline resilience.
 */
@Singleton
class YtMusicCacheStore @Inject constructor(
    @ApplicationContext context: Context
) {
    private val cacheDir = File(context.cacheDir, "ytm_cache").apply { mkdirs() }
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val libraryMutex = Mutex()
    private val playlistMutex = Mutex()
    private val playlistMemory = ConcurrentHashMap<String, CachedPlaylistPageSnapshot>()
    @Volatile
    private var exploreMemory: CachedExploreSnapshot? = null

    private val _librarySnapshot = MutableStateFlow<CachedLibrarySnapshot?>(readLibraryFromDisk())
    val librarySnapshot: StateFlow<CachedLibrarySnapshot?> = _librarySnapshot.asStateFlow()

    private val _historySnapshot = MutableStateFlow<List<StreamItem>>(readHistoryFromDisk())
    val historySnapshot: StateFlow<List<StreamItem>> = _historySnapshot.asStateFlow()

    fun isFresh(cachedAtMs: Long, ttlMs: Long): Boolean {
        if (cachedAtMs <= 0L) return false
        return (System.currentTimeMillis() - cachedAtMs) < ttlMs
    }

    suspend fun saveLibrarySnapshot(
        playlists: List<YtMusicPlaylistCard>,
        likedTracks: List<StreamItem>?,
        isCompleteLikedList: Boolean = false,
        likedTotalHint: Int = likedTracks?.size ?: 0,
        subscribedArtists: List<ArtistSearchHit>? = null
    ) = withContext(Dispatchers.IO) {
        libraryMutex.withLock {
            val prev = _librarySnapshot.value
            val now = System.currentTimeMillis()
            val finalArtists = subscribedArtists?.map { CachedArtistDto.from(it) }
                ?: prev?.subscribedArtists.orEmpty()

            if (likedTracks == null) {
                // Transient VLLM fetch failure — preserve existing liked songs & hearts instead of wiping!
                val preserved = (prev ?: CachedLibrarySnapshot()).copy(
                    playlists = playlists.map { CachedPlaylistCardDto.from(it) },
                    subscribedArtists = finalArtists,
                    cachedAtMs = now
                )
                persistLibrarySnapshot(preserved)
                return@withLock
            }

            val normalizedTracks = likedTracks.map { it.copy(url = canonicalYouTubeUrl(it.url)) }
            val serverUrlSet = normalizedTracks.mapTo(HashSet()) { it.url }

            val activePending = LinkedHashMap<String, PendingLikeMutation>()
            for ((key, pending) in prev?.pendingLikeMutations.orEmpty()) {
                val pendingUrl = canonicalYouTubeUrl(pending.item.url)
                val reflectedByServer = if (pending.liked) {
                    pendingUrl in serverUrlSet
                } else {
                    isCompleteLikedList && pendingUrl !in serverUrlSet
                }
                if (!reflectedByServer && (now - pending.timestampMs) < PENDING_LIKE_GRACE_MS) {
                    activePending[key] = pending
                }
            }

            val mergedLikedUrls = if (isCompleteLikedList) {
                serverUrlSet.toMutableSet()
            } else {
                prev?.likedUrls.orEmpty().mapTo(HashSet()) { canonicalYouTubeUrl(it) }.apply {
                    addAll(serverUrlSet)
                }
            }
            val mergedPreview = normalizedTracks.map { CachedTrackDto.from(it) }.toMutableList()

            // Re-apply recent optimistic likes/unlikes in chronological order so newest sits at index 0
            for (pending in activePending.values.sortedBy { it.timestampMs }) {
                val pendingUrl = canonicalYouTubeUrl(pending.item.url)
                val normalizedDto = pending.item.copy(url = pendingUrl)
                if (pending.liked) {
                    mergedLikedUrls.add(pendingUrl)
                    mergedPreview.removeAll { canonicalYouTubeUrl(it.url) == pendingUrl }
                    mergedPreview.add(0, normalizedDto)
                } else {
                    mergedLikedUrls.remove(pendingUrl)
                    mergedPreview.removeAll { canonicalYouTubeUrl(it.url) == pendingUrl }
                }
            }

            val snapshot = CachedLibrarySnapshot(
                playlists = playlists.map { CachedPlaylistCardDto.from(it) },
                likedPreview = mergedPreview.take(MAX_LIKED_PREVIEW),
                likedUrls = mergedLikedUrls,
                subscribedArtists = finalArtists,
                likedTotalHint = maxOf(likedTotalHint, mergedLikedUrls.size),
                cachedAtMs = now,
                pendingLikeMutations = activePending
            )
            persistLibrarySnapshot(snapshot)
        }
    }

    suspend fun updateLikedOptimistic(item: StreamItem, liked: Boolean) = withContext(Dispatchers.IO) {
        val canonicalUrl = canonicalYouTubeUrl(item.url)
        val normalizedItem = item.copy(url = canonicalUrl)
        val key = extractVideoIdFromUrl(canonicalUrl) ?: canonicalUrl
        val now = System.currentTimeMillis()

        libraryMutex.withLock {
            val current = _librarySnapshot.value ?: CachedLibrarySnapshot()
            val nextUrls = current.likedUrls.mapTo(HashSet()) { canonicalYouTubeUrl(it) }
            val nextPreview = current.likedPreview.toMutableList()
            val nextPending = current.pendingLikeMutations.toMutableMap()
            nextPending[key] = PendingLikeMutation(
                item = CachedTrackDto.from(normalizedItem),
                liked = liked,
                timestampMs = now
            )

            if (liked) {
                nextUrls.add(canonicalUrl)
                nextPreview.removeAll { canonicalYouTubeUrl(it.url) == canonicalUrl }
                nextPreview.add(0, CachedTrackDto.from(normalizedItem))
            } else {
                nextUrls.remove(canonicalUrl)
                nextPreview.removeAll { canonicalYouTubeUrl(it.url) == canonicalUrl }
            }
            val nextHint = if (liked) maxOf(current.likedTotalHint + 1, nextUrls.size)
            else (current.likedTotalHint - 1).coerceAtLeast(nextUrls.size)
            persistLibrarySnapshot(
                current.copy(
                    likedPreview = nextPreview.take(MAX_LIKED_PREVIEW),
                    likedUrls = nextUrls,
                    likedTotalHint = nextHint,
                    pendingLikeMutations = nextPending
                )
            )
        }

        // Also update cached VLLM playlist page atomically if present
        playlistMutex.withLock {
            readPlaylistUnlocked("VLLM")?.let { vllm ->
                val updatedTracks = if (liked) {
                    listOf(normalizedItem) + vllm.tracks.filterNot { canonicalYouTubeUrl(it.url) == canonicalUrl }
                } else {
                    vllm.tracks.filterNot { canonicalYouTubeUrl(it.url) == canonicalUrl }
                }
                writePlaylistUnlocked(vllm.copy(tracks = updatedTracks))
            }
        }
    }

    suspend fun addPlaylistCardOptimistic(card: YtMusicPlaylistCard, initialTracks: List<StreamItem> = emptyList()) =
        withContext(Dispatchers.IO) {
            val current = _librarySnapshot.value ?: CachedLibrarySnapshot()
            val updatedList = listOf(CachedPlaylistCardDto.from(card)) +
                current.playlists.filterNot { it.playlistId == card.playlistId }
            persistLibrarySnapshot(current.copy(playlists = updatedList))
            if (initialTracks.isNotEmpty() || card.browseId.isNotBlank()) {
                savePlaylist(
                    RemotePlaylistPage(
                        browseId = card.browseId,
                        title = card.title,
                        thumbnailUrl = card.thumbnailUrl ?: initialTracks.firstOrNull()?.thumbnailUrl,
                        tracks = initialTracks,
                        isEditable = true,
                        cachedAtMs = System.currentTimeMillis()
                    )
                )
            }
        }

    suspend fun renamePlaylistOptimistic(playlistId: String, newTitle: String) = withContext(Dispatchers.IO) {
        val cleanId = playlistId.removePrefix("VL")
        val current = _librarySnapshot.value
        if (current != null) {
            val updated = current.playlists.map {
                if (it.playlistId == cleanId) it.copy(title = newTitle) else it
            }
            persistLibrarySnapshot(current.copy(playlists = updated))
        }
        readPlaylist("VL$cleanId")?.let { page ->
            savePlaylist(page.copy(title = newTitle))
        }
    }

    suspend fun deletePlaylistOptimistic(playlistId: String) = withContext(Dispatchers.IO) {
        val cleanId = playlistId.removePrefix("VL")
        val current = _librarySnapshot.value
        if (current != null) {
            val updated = current.playlists.filterNot { it.playlistId == cleanId }
            persistLibrarySnapshot(current.copy(playlists = updated))
        }
        val normalized = normalizeBrowseKey(cleanId)
        playlistMemory.remove(normalized)
        runCatching { playlistFile(normalized).delete() }
    }

    suspend fun appendTracksToPlaylistOptimistic(playlistId: String, items: List<StreamItem>) =
        withContext(Dispatchers.IO) {
            if (items.isEmpty()) return@withContext
            val cleanId = playlistId.removePrefix("VL")
            val existing = readPlaylist("VL$cleanId")
            if (existing != null) {
                val seen = existing.tracks.mapTo(HashSet()) { it.url }
                val merged = existing.tracks + items.filter { seen.add(it.url) }
                savePlaylist(
                    existing.copy(
                        tracks = merged,
                        thumbnailUrl = existing.thumbnailUrl ?: merged.firstOrNull()?.thumbnailUrl
                    )
                )
            }
        }

    suspend fun removeTrackFromPlaylistOptimistic(playlistId: String, trackUrl: String) =
        withContext(Dispatchers.IO) {
            val cleanId = playlistId.removePrefix("VL")
            val existing = readPlaylist("VL$cleanId") ?: return@withContext
            val vid = extractVideoIdFromUrl(trackUrl)
            val nextSetIds = if (vid != null) existing.setVideoIds - vid else existing.setVideoIds
            savePlaylist(
                existing.copy(
                    tracks = existing.tracks.filterNot { it.url == trackUrl },
                    setVideoIds = nextSetIds
                )
            )
        }

    suspend fun updateSubscribedArtistOptimistic(artist: ArtistSearchHit, subscribed: Boolean) =
        withContext(Dispatchers.IO) {
            val current = _librarySnapshot.value ?: CachedLibrarySnapshot()
            val nextArtists = current.subscribedArtists.toMutableList()
            nextArtists.removeAll { it.browseId == artist.browseId }
            if (subscribed) {
                nextArtists.add(0, CachedArtistDto.from(artist))
            }
            persistLibrarySnapshot(current.copy(subscribedArtists = nextArtists))
        }

    suspend fun saveListeningHistory(tracks: List<StreamItem>) = withContext(Dispatchers.IO) {
        _historySnapshot.value = tracks
        val snapshot = CachedHistorySnapshot(
            tracks = tracks.map { CachedTrackDto.from(it) },
            cachedAtMs = System.currentTimeMillis()
        )
        writeJson(File(cacheDir, HISTORY_FILE), json.encodeToString(snapshot))
    }

    suspend fun prependListeningHistoryOptimistic(item: StreamItem) = withContext(Dispatchers.IO) {
        val updated = (listOf(item) + _historySnapshot.value.filterNot { it.url == item.url }).take(100)
        saveListeningHistory(updated)
    }

    suspend fun readPlaylist(browseId: String): RemotePlaylistPage? = withContext(Dispatchers.IO) {
        playlistMutex.withLock {
            readPlaylistUnlocked(browseId)
        }
    }

    private fun readPlaylistUnlocked(browseId: String): RemotePlaylistPage? {
        val normalized = normalizeBrowseKey(browseId)
        playlistMemory[normalized]?.let { return it.toRemotePlaylistPage() }
        val file = playlistFile(normalized)
        if (!file.exists()) return null
        val decoded = runCatching {
            json.decodeFromString<CachedPlaylistPageSnapshot>(file.readText())
        }.getOrNull() ?: return null
        playlistMemory[normalized] = decoded
        return decoded.toRemotePlaylistPage()
    }

    private fun writePlaylistUnlocked(page: RemotePlaylistPage) {
        val normalized = normalizeBrowseKey(page.browseId)
        val snapshot = CachedPlaylistPageSnapshot(
            browseId = normalized,
            title = page.title,
            thumbnailUrl = page.thumbnailUrl,
            tracks = page.tracks.map { CachedTrackDto.from(it) },
            continuation = page.continuation,
            setVideoIds = page.setVideoIds,
            isEditable = page.isEditable,
            cachedAtMs = System.currentTimeMillis()
        )
        playlistMemory[normalized] = snapshot
        writeJson(playlistFile(normalized), json.encodeToString(snapshot))
    }

    /**
     * Persists a playlist page to memory + disk. For Liked Music (`VLLM`), reconciles active
     * optimistic likes/unlikes and syncs `likedUrls` + `likedPreview` into the library snapshot,
     * returning the reconciled [RemotePlaylistPage] so newly liked tracks never vanish on open.
     */
    suspend fun savePlaylist(page: RemotePlaylistPage): RemotePlaylistPage = withContext(Dispatchers.IO) {
        val normalized = normalizeBrowseKey(page.browseId)
        val normalizedTracks = page.tracks.map { it.copy(url = canonicalYouTubeUrl(it.url)) }

        if (!normalized.equals("VLLM", ignoreCase = true)) {
            val cleanPage = page.copy(tracks = normalizedTracks)
            playlistMutex.withLock { writePlaylistUnlocked(cleanPage) }
            return@withContext cleanPage
        }

        // VLLM reconciliation: preserve recent optimistic likes/unlikes across YT Music lag
        val now = System.currentTimeMillis()
        val isCompleteVllm = page.continuation.isNullOrBlank()
        val reconciledTracks = normalizedTracks.toMutableList()
        val serverUrlSet = normalizedTracks.mapTo(HashSet()) { it.url }

        libraryMutex.withLock {
            val lib = _librarySnapshot.value ?: CachedLibrarySnapshot()
            val activePending = LinkedHashMap<String, PendingLikeMutation>()
            for ((key, pending) in lib.pendingLikeMutations) {
                val pendingUrl = canonicalYouTubeUrl(pending.item.url)
                val reflectedByServer = if (pending.liked) {
                    pendingUrl in serverUrlSet
                } else {
                    isCompleteVllm && pendingUrl !in serverUrlSet
                }
                if (!reflectedByServer && (now - pending.timestampMs) < PENDING_LIKE_GRACE_MS) {
                    activePending[key] = pending
                }
            }

            val mergedUrls = if (isCompleteVllm && normalizedTracks.isNotEmpty()) {
                serverUrlSet.toMutableSet()
            } else {
                lib.likedUrls.mapTo(HashSet()) { canonicalYouTubeUrl(it) }.apply {
                    addAll(serverUrlSet)
                }
            }

            for (pending in activePending.values.sortedBy { it.timestampMs }) {
                val pendingUrl = canonicalYouTubeUrl(pending.item.url)
                val pendingTrack = pending.item.toStreamItem().copy(url = pendingUrl)
                if (pending.liked) {
                    mergedUrls.add(pendingUrl)
                    reconciledTracks.removeAll { it.url == pendingUrl }
                    reconciledTracks.add(0, pendingTrack)
                } else {
                    mergedUrls.remove(pendingUrl)
                    reconciledTracks.removeAll { it.url == pendingUrl }
                }
            }

            if (reconciledTracks.isNotEmpty() || isCompleteVllm) {
                persistLibrarySnapshot(
                    lib.copy(
                        likedUrls = mergedUrls,
                        likedPreview = reconciledTracks.take(MAX_LIKED_PREVIEW).map { CachedTrackDto.from(it) },
                        likedTotalHint = maxOf(lib.likedTotalHint, mergedUrls.size),
                        pendingLikeMutations = activePending
                    )
                )
            }
        }

        val reconciledPage = page.copy(tracks = reconciledTracks)
        playlistMutex.withLock { writePlaylistUnlocked(reconciledPage) }
        reconciledPage
    }

    suspend fun readExplore(): ExploreFeedData? = withContext(Dispatchers.IO) {
        exploreMemory?.let { return@withContext it.toExploreFeedData() }
        val file = File(cacheDir, EXPLORE_FILE)
        if (!file.exists()) return@withContext null
        val decoded = runCatching {
            json.decodeFromString<CachedExploreSnapshot>(file.readText())
        }.getOrNull() ?: return@withContext null
        exploreMemory = decoded
        decoded.toExploreFeedData()
    }

    suspend fun saveExplore(feed: ExploreFeedData) = withContext(Dispatchers.IO) {
        val snapshot = CachedExploreSnapshot(
            moodCards = feed.moodCards.map { CachedExploreMoodDto.from(it) },
            featuredPlaylists = feed.featuredPlaylists.map { CachedPlaylistCardDto.from(it) },
            newReleases = feed.newReleases.map { CachedTrackDto.from(it) },
            topTracks = feed.topTracks.map { CachedTrackDto.from(it) },
            cachedAtMs = System.currentTimeMillis()
        )
        exploreMemory = snapshot
        writeJson(File(cacheDir, EXPLORE_FILE), json.encodeToString(snapshot))
    }

    fun clearUserCache() {
        _librarySnapshot.value = null
        _historySnapshot.value = emptyList()
        playlistMemory.clear()
        runCatching {
            File(cacheDir, LIBRARY_FILE).delete()
            File(cacheDir, HISTORY_FILE).delete()
            cacheDir.listFiles { _, name -> name.startsWith("playlist_") }?.forEach { it.delete() }
        }
    }

    private fun persistLibrarySnapshot(snapshot: CachedLibrarySnapshot) {
        _librarySnapshot.value = snapshot
        writeJson(File(cacheDir, LIBRARY_FILE), json.encodeToString(snapshot))
    }

    private fun readLibraryFromDisk(): CachedLibrarySnapshot? {
        val file = File(cacheDir, LIBRARY_FILE)
        if (!file.exists()) return null
        return runCatching {
            json.decodeFromString<CachedLibrarySnapshot>(file.readText())
        }.getOrNull()
    }

    private fun readHistoryFromDisk(): List<StreamItem> {
        val file = File(cacheDir, HISTORY_FILE)
        if (!file.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<CachedHistorySnapshot>(file.readText())
                .tracks.map { it.toStreamItem() }
        }.getOrDefault(emptyList())
    }

    private fun playlistFile(normalizedBrowseId: String): File =
        File(cacheDir, "playlist_${sha1(normalizedBrowseId)}.json")

    private fun normalizeBrowseKey(browseId: String): String {
        val trimmed = browseId.trim()
        return if (trimmed.startsWith("VL") || trimmed.startsWith("FE") || trimmed.startsWith("MP")) {
            trimmed
        } else {
            "VL$trimmed"
        }
    }

    private fun writeJson(file: File, content: String) {
        runCatching {
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(content)
            if (!tmp.renameTo(file)) {
                file.writeText(content)
                tmp.delete()
            }
        }.onFailure { Log.w(TAG, "Failed writing cache file ${file.name}", it) }
    }

    private fun sha1(input: String): String =
        MessageDigest.getInstance("SHA-1")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    companion object {
        private const val TAG = "HarmixYtmCache"
        private const val LIBRARY_FILE = "library_snapshot.json"
        private const val HISTORY_FILE = "history_snapshot.json"
        private const val EXPLORE_FILE = "explore_snapshot.json"
        const val LIBRARY_TTL_MS = 15 * 60 * 1000L
        const val PLAYLIST_TTL_MS = 15 * 60 * 1000L
        const val EXPLORE_TTL_MS = 60 * 60 * 1000L
        private const val PENDING_LIKE_GRACE_MS = 10 * 60 * 1000L
        private const val MAX_LIKED_PREVIEW = 300
    }
}
