package com.boom.harmix.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.SimpleCache
import com.boom.harmix.core.NetworkMonitor
import com.boom.harmix.diagnostics.AppLogger
import com.boom.harmix.innertube.YtMusicSessionStore
import com.boom.harmix.innertube.extractVideoIdFromUrl
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Process-wide toggleable on-disk song cache modeled after BitChord's `AudioCache`.
 *
 * - Sits **outside** [androidx.media3.datasource.ResolvingDataSource] and keys entries by
 *   `<videoId>#<audioQuality>`, so replaying a cached song reads straight from disk with
 *   zero InnerTube network calls and zero data usage.
 * - When "Cache Songs" is **OFF**, bypasses disk caching completely so songs stream in RAM only.
 * - When "Cache Songs" is **ON**, automatically caches played audio up to the user-selected
 *   size cap (256 MB – 4 GB) using [DynamicLruCacheEvictor].
 * - Stored under [Context.getNoBackupFilesDir] so cached audio is excluded from cloud backups.
 */
@OptIn(UnstableApi::class)
@Singleton
class AudioCacheManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sessionStore: YtMusicSessionStore,
    private val networkMonitor: NetworkMonitor
) {
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val evictor = DynamicLruCacheEvictor(
        initialMaxBytes = sessionStore.songCacheLimitMb.value.toLong() * BYTES_PER_MB
    )

    private val cacheLock = Any()

    @Volatile
    private var simpleCache: SimpleCache? = null

    val cacheEnabled: StateFlow<Boolean> = sessionStore.songCacheEnabled
    val cacheLimitMb: StateFlow<Int> = sessionStore.songCacheLimitMb

    private val _cacheUsedBytes = MutableStateFlow(0L)
    val cacheUsedBytes: StateFlow<Long> = _cacheUsedBytes.asStateFlow()

    private val cacheKeyFactory = CacheKeyFactory { spec ->
        val raw = extractStableId(spec.uri)
        val qualityTag = sessionStore.audioQuality.value.id
        val preferredKey = "${raw}#audio_v2#${qualityTag}"
        val cache = simpleCache
        if (cache != null && !hasCachedData(cache, preferredKey) && !networkMonitor.isOnline()) {
            findAnyCachedKey(cache, raw) ?: preferredKey
        } else {
            preferredKey
        }
    }

    init {
        refreshUsage()
    }

    private fun getOrCreateCache(): SimpleCache {
        simpleCache?.let { return it }
        synchronized(cacheLock) {
            simpleCache?.let { return it }
            val dir = File(context.noBackupFilesDir, CACHE_DIR_NAME)
            if (!dir.exists()) dir.mkdirs()
            val dbProvider = StandaloneDatabaseProvider(context)
            return SimpleCache(dir, evictor, dbProvider).also { created ->
                simpleCache = created
                _cacheUsedBytes.value = created.cacheSpace
            }
        }
    }

    /**
     * Wraps [upstream] (our `ResolvingDataSource.Factory`) so `harmix://` streams read/write
     * through [SimpleCache] when caching is enabled and stream purely in memory when disabled.
     */
    fun wrapDataSourceFactory(upstream: DataSource.Factory): DataSource.Factory {
        val cacheFactory = CacheDataSource.Factory()
            .setCache(getOrCreateCache())
            .setUpstreamDataSourceFactory(upstream)
            .setCacheKeyFactory(cacheKeyFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

        return DataSource.Factory {
            ToggleableCacheDataSource(
                isCacheEnabled = { cacheEnabled.value },
                cachedFactory = cacheFactory,
                directFactory = upstream
            )
        }
    }

    fun setCacheEnabled(enabled: Boolean) {
        sessionStore.setSongCacheEnabled(enabled)
        AppLogger.i(TAG, "On-disk song caching ${if (enabled) "enabled" else "disabled"}")
        refreshUsage()
    }

    fun setCacheLimitMb(limitMb: Int) {
        sessionStore.setSongCacheLimitMb(limitMb)
        val newBytes = sessionStore.songCacheLimitMb.value.toLong() * BYTES_PER_MB
        evictor.maxBytes = newBytes
        ioScope.launch {
            runCatching {
                val cache = getOrCreateCache()
                evictor.applyNow(cache)
                _cacheUsedBytes.value = cache.cacheSpace
            }.onFailure { err ->
                AppLogger.w(TAG, "Failed resizing song cache: ${err.message}")
            }
        }
    }

    fun clearCache() {
        ioScope.launch {
            runCatching {
                val cache = getOrCreateCache()
                val keys = cache.keys.toList()
                for (key in keys) {
                    cache.removeResource(key)
                }
                _cacheUsedBytes.value = cache.cacheSpace
                AppLogger.i(TAG, "Cleared song cache (${keys.size} entries removed)")
            }.onFailure { err ->
                AppLogger.w(TAG, "Failed clearing song cache: ${err.message}")
            }
        }
    }

    fun evictTrack(source: String) {
        ioScope.launch {
            evictTrackNow(source)
        }
    }

    suspend fun evictTrackNow(source: String) = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val videoId = extractVideoIdFromUrl(source) ?: source.trim()
        if (videoId.isBlank()) return@withContext
        runCatching {
            val cache = simpleCache ?: return@withContext
            cache.keys.toList()
                .filter { it == videoId || it.startsWith("$videoId#") }
                .forEach { cache.removeResource(it) }
            _cacheUsedBytes.value = cache.cacheSpace
        }
    }

    /**
     * Returns true if at least some audio bytes for [source] are already stored on disk
     * (in the active quality or any fallback quality). Used for offline playback routing.
     */
    fun hasCachedAudio(source: String): Boolean {
        if (!cacheEnabled.value) return false
        val raw = normalizeSourceId(source) ?: return false
        val cache = runCatching { getOrCreateCache() }.getOrNull() ?: return false
        val preferredKey = "${raw}#audio_v2#${sessionStore.audioQuality.value.id}"
        if (hasCachedData(cache, preferredKey)) return true
        return findAnyCachedKey(cache, raw) != null
    }

    /**
     * Returns true if the entire audio stream for [source] is cached on disk,
     * allowing background prefetching to skip unnecessary InnerTube network calls.
     */
    fun isTrackFullyCached(source: String): Boolean {
        if (!cacheEnabled.value) return false
        val raw = normalizeSourceId(source) ?: return false
        val cache = simpleCache ?: return false
        val preferredKey = "${raw}#audio_v2#${sessionStore.audioQuality.value.id}"
        if (isKeyFullyCached(cache, preferredKey)) return true
        return runCatching {
            val prefix = "$raw#audio_v2#"
            cache.keys.any { key -> key.startsWith(prefix) && isKeyFullyCached(cache, key) }
        }.getOrDefault(false)
    }

    private fun normalizeSourceId(source: String): String? {
        val trimmed = source.trim()
        if (trimmed.isBlank()) return null
        val uri = runCatching { Uri.parse(trimmed) }.getOrNull()
        val id = if (uri != null && uri.scheme == HARMIX_SCHEME) {
            extractStableId(uri)
        } else {
            extractVideoIdFromUrl(trimmed) ?: trimmed
        }
        return id.takeIf { it.isNotBlank() }
    }

    private fun hasCachedData(cache: SimpleCache, key: String): Boolean =
        runCatching {
            cache.getCachedSpans(key).any { it.isCached && it.length > 0L }
        }.getOrDefault(false)

    private fun isKeyFullyCached(cache: SimpleCache, key: String): Boolean =
        runCatching {
            val contentLength = ContentMetadata.getContentLength(cache.getContentMetadata(key))
            if (contentLength <= 0L) return@runCatching false
            val cachedBytes = cache.getCachedSpans(key)
                .filter { it.isCached }
                .sumOf { it.length }
            cachedBytes >= contentLength
        }.getOrDefault(false)

    private fun findAnyCachedKey(cache: SimpleCache, rawId: String): String? =
        runCatching {
            val prefix = "$rawId#audio_v2#"
            val matching = cache.keys.filter { it.startsWith(prefix) && hasCachedData(cache, it) }
            matching.firstOrNull { isKeyFullyCached(cache, it) } ?: matching.firstOrNull()
        }.getOrNull()

    fun refreshUsage() {
        ioScope.launch {
            runCatching {
                val existing = simpleCache
                if (existing != null) {
                    _cacheUsedBytes.value = existing.cacheSpace
                } else {
                    val dir = File(context.noBackupFilesDir, CACHE_DIR_NAME)
                    _cacheUsedBytes.value = if (dir.exists()) computeDirBytes(dir) else 0L
                }
            }
        }
    }

    private fun computeDirBytes(dir: File): Long {
        var total = 0L
        dir.walkTopDown().forEach { file ->
            if (file.isFile) total += file.length()
        }
        return total
    }

    private fun extractStableId(uri: Uri): String {
        if (uri.scheme == HARMIX_SCHEME) {
            val decoded = Uri.decode(uri.schemeSpecificPart.removePrefix("//"))
            return extractVideoIdFromUrl(decoded) ?: decoded
        }
        return extractVideoIdFromUrl(uri.toString()) ?: uri.toString()
    }

    /**
     * Switches cleanly per-open between [CacheDataSource] and direct streaming without
     * ever restarting ExoPlayer or recreating [SimpleCache].
     */
    private class ToggleableCacheDataSource(
        private val isCacheEnabled: () -> Boolean,
        private val cachedFactory: DataSource.Factory,
        private val directFactory: DataSource.Factory
    ) : DataSource {

        private val listeners = mutableListOf<TransferListener>()
        private var active: DataSource? = null

        override fun addTransferListener(transferListener: TransferListener) {
            listeners.add(transferListener)
            active?.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val useCache = isCacheEnabled() && dataSpec.uri.scheme == HARMIX_SCHEME
            val chosen = (if (useCache) cachedFactory else directFactory).createDataSource()
            listeners.forEach { chosen.addTransferListener(it) }
            active = chosen
            return chosen.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            active?.read(buffer, offset, length) ?: -1

        override fun getUri(): Uri? = active?.uri

        override fun getResponseHeaders(): MutableMap<String, MutableList<String>> =
            active?.responseHeaders ?: mutableMapOf()

        override fun close() {
            try {
                active?.close()
            } finally {
                active = null
            }
        }
    }

    companion object {
        private const val TAG = "HarmixAudioCache"
        private const val CACHE_DIR_NAME = "harmix_audio_cache"
        private const val HARMIX_SCHEME = "harmix"
        private const val BYTES_PER_MB = 1024L * 1024L

        val CACHE_LIMIT_OPTIONS_MB = listOf(256, 512, 1024, 2048, 4096)

        fun formatBytes(bytes: Long): String {
            if (bytes <= 0L) return "0 MB"
            val mb = bytes.toDouble() / (1024.0 * 1024.0)
            return if (mb >= 1024.0) {
                String.format(java.util.Locale.US, "%.2f GB", mb / 1024.0)
            } else {
                String.format(java.util.Locale.US, "%.1f MB", mb)
            }
        }

        fun formatLimitMb(limitMb: Int): String =
            if (limitMb >= 1024) "${limitMb / 1024} GB" else "$limitMb MB"
    }
}
