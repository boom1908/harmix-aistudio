package com.boom.harmix.innertube

import android.content.Context
import android.util.Log
import com.boom.harmix.extractor.StreamItem
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
data class CachedPlaylistCardDto(
    val browseId: String,
    val playlistId: String,
    val title: String,
    val subtitle: String = "",
    val thumbnailUrl: String? = null
) {
    fun toModel(): YtMusicPlaylistCard = YtMusicPlaylistCard(
        browseId = browseId,
        playlistId = playlistId,
        title = title,
        subtitle = subtitle,
        thumbnailUrl = thumbnailUrl
    )

    companion object {
        fun from(card: YtMusicPlaylistCard): CachedPlaylistCardDto = CachedPlaylistCardDto(
            browseId = card.browseId,
            playlistId = card.playlistId,
            title = card.title,
            subtitle = card.subtitle,
            thumbnailUrl = card.thumbnailUrl
        )
    }
}

@Serializable
data class CachedLibrarySnapshot(
    val playlists: List<CachedPlaylistCardDto> = emptyList(),
    val likedPreview: List<CachedTrackDto> = emptyList(),
    val likedTotalHint: Int = 0,
    val cachedAtMs: Long = 0L
)

@Serializable
data class CachedPlaylistPageSnapshot(
    val browseId: String,
    val title: String,
    val thumbnailUrl: String? = null,
    val tracks: List<CachedTrackDto> = emptyList(),
    val continuation: String? = null,
    val cachedAtMs: Long = 0L
) {
    fun toRemotePlaylistPage(): RemotePlaylistPage = RemotePlaylistPage(
        browseId = browseId,
        title = title,
        thumbnailUrl = thumbnailUrl,
        tracks = tracks.map { it.toStreamItem() },
        continuation = continuation,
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
    val accentIndex: Int = 0
) {
    fun toModel(): ExploreMoodCard = ExploreMoodCard(
        id = id,
        title = title,
        subtitle = subtitle,
        query = query,
        accentIndex = accentIndex
    )

    companion object {
        fun from(card: ExploreMoodCard): CachedExploreMoodDto = CachedExploreMoodDto(
            id = card.id,
            title = card.title,
            subtitle = card.subtitle,
            query = card.query,
            accentIndex = card.accentIndex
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

/**
 * Local JSON disk + in-memory cache for live YouTube Music playlists, Liked Music,
 * per-playlist tracklists, and Explore discovery shelves.
 *
 * Enables 0ms stale-while-revalidate loading without duplicating hundreds of tracks
 * into Firestore transactions.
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

    private val playlistMemory = ConcurrentHashMap<String, CachedPlaylistPageSnapshot>()
    @Volatile
    private var exploreMemory: CachedExploreSnapshot? = null

    private val _librarySnapshot = MutableStateFlow<CachedLibrarySnapshot?>(readLibraryFromDisk())
    val librarySnapshot: StateFlow<CachedLibrarySnapshot?> = _librarySnapshot.asStateFlow()

    fun isFresh(cachedAtMs: Long, ttlMs: Long): Boolean {
        if (cachedAtMs <= 0L) return false
        return (System.currentTimeMillis() - cachedAtMs) < ttlMs
    }

    suspend fun saveLibrarySnapshot(
        playlists: List<YtMusicPlaylistCard>,
        likedPreview: List<StreamItem>,
        likedTotalHint: Int = likedPreview.size
    ) = withContext(Dispatchers.IO) {
        val snapshot = CachedLibrarySnapshot(
            playlists = playlists.map { CachedPlaylistCardDto.from(it) },
            likedPreview = likedPreview.map { CachedTrackDto.from(it) },
            likedTotalHint = likedTotalHint,
            cachedAtMs = System.currentTimeMillis()
        )
        _librarySnapshot.value = snapshot
        writeJson(File(cacheDir, LIBRARY_FILE), json.encodeToString(snapshot))
    }

    suspend fun readPlaylist(browseId: String): RemotePlaylistPage? = withContext(Dispatchers.IO) {
        val normalized = normalizeBrowseKey(browseId)
        playlistMemory[normalized]?.let { return@withContext it.toRemotePlaylistPage() }
        val file = playlistFile(normalized)
        if (!file.exists()) return@withContext null
        val decoded = runCatching {
            json.decodeFromString<CachedPlaylistPageSnapshot>(file.readText())
        }.getOrNull() ?: return@withContext null
        playlistMemory[normalized] = decoded
        decoded.toRemotePlaylistPage()
    }

    suspend fun savePlaylist(page: RemotePlaylistPage) = withContext(Dispatchers.IO) {
        val normalized = normalizeBrowseKey(page.browseId)
        val snapshot = CachedPlaylistPageSnapshot(
            browseId = normalized,
            title = page.title,
            thumbnailUrl = page.thumbnailUrl,
            tracks = page.tracks.map { CachedTrackDto.from(it) },
            continuation = page.continuation,
            cachedAtMs = System.currentTimeMillis()
        )
        playlistMemory[normalized] = snapshot
        writeJson(playlistFile(normalized), json.encodeToString(snapshot))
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
        playlistMemory.clear()
        runCatching {
            File(cacheDir, LIBRARY_FILE).delete()
            cacheDir.listFiles { _, name -> name.startsWith("playlist_") }?.forEach { it.delete() }
        }
    }

    private fun readLibraryFromDisk(): CachedLibrarySnapshot? {
        val file = File(cacheDir, LIBRARY_FILE)
        if (!file.exists()) return null
        return runCatching {
            json.decodeFromString<CachedLibrarySnapshot>(file.readText())
        }.getOrNull()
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
        private const val EXPLORE_FILE = "explore_snapshot.json"
        const val LIBRARY_TTL_MS = 15 * 60 * 1000L
        const val PLAYLIST_TTL_MS = 15 * 60 * 1000L
        const val EXPLORE_TTL_MS = 60 * 60 * 1000L
    }
}
