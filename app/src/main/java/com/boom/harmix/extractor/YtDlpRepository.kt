package com.boom.harmix.extractor

import android.util.Log
import com.boom.harmix.diagnostics.AppLogger
import com.boom.harmix.innertube.InnertubeClient
import com.boom.harmix.innertube.extractVideoIdFromUrl
import com.chaquo.python.Python
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

data class AudioStreamResult(
    val url: String,
    val durationSeconds: Int?,
    val userAgent: String? = null
)

@Singleton
class YtDlpRepository @Inject constructor(
    private val innertubeClient: InnertubeClient
) {

    private data class CacheEntry(val result: AudioStreamResult, val expiresAtMillis: Long)

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    /** Blocking resolve — safe to call from ExoPlayer's loader thread. */
    fun getAudioStreamUrlBlocking(videoIdOrUrl: String): AudioStreamResult {
        cache[videoIdOrUrl]?.let { entry ->
            if (entry.expiresAtMillis > System.currentTimeMillis()) return entry.result
            cache.remove(videoIdOrUrl)
        }

        val started = System.currentTimeMillis()
        val videoId = extractVideoId(videoIdOrUrl)

        // 1. Primary path: Pure Kotlin InnerTube player resolver (ANDROID_VR -> IOS -> TV_EMBEDDED).
        // Instant on cold start (no Python init wait) and immune to yt-dlp web player regressions.
        if (videoId != null) {
            val direct = runCatching {
                innertubeClient.resolveAudioStreamBlocking(videoId)
            }.onFailure { err ->
                AppLogger.w(TAG, "InnerTube audio resolve error for $videoId: ${err.message}")
            }.getOrNull()

            if (direct != null) {
                val result = AudioStreamResult(
                    url = direct.url,
                    durationSeconds = direct.durationSeconds,
                    userAgent = direct.userAgent
                )
                cache[videoIdOrUrl] = CacheEntry(result, System.currentTimeMillis() + CACHE_TTL_MS)
                Log.d(TAG, "Resolved $videoId via ${direct.clientName} in ${System.currentTimeMillis() - started}ms")
                return result
            }
        }

        // 2. Secondary fallback: Python yt-dlp extractor (only if InnerTube player clients didn't return a stream)
        val raw = try {
            val module = Python.getInstance().getModule("harmix_engine")
            module.callAttr("get_audio_url", videoIdOrUrl).toString()
        } catch (e: Exception) {
            Log.e(TAG, "Extraction failed for $videoIdOrUrl", e)
            AppLogger.e(TAG, "Extraction failed for $videoIdOrUrl: ${e.message}", e)
            throw RuntimeException("Couldn't load this song: ${e.message}", e)
        }

        val result = if (raw.startsWith("http")) {
            AudioStreamResult(url = raw, durationSeconds = null)
        } else {
            val json = JSONObject(raw)
            val url = json.optString("url")
            if (url.isBlank()) throw RuntimeException("Couldn't load this song (empty stream URL).")
            AudioStreamResult(
                url = url,
                durationSeconds = if (json.isNull("durationSeconds")) null else json.optInt("durationSeconds")
            )
        }

        cache[videoIdOrUrl] = CacheEntry(result, System.currentTimeMillis() + CACHE_TTL_MS)
        Log.d(TAG, "Resolved $videoIdOrUrl via yt-dlp in ${System.currentTimeMillis() - started}ms")
        return result
    }

    suspend fun getAudioStreamUrl(videoIdOrUrl: String): AudioStreamResult =
        withContext(Dispatchers.IO) { getAudioStreamUrlBlocking(videoIdOrUrl) }

    /** Warms the cache for an upcoming track so the next skip starts instantly. */
    suspend fun prefetch(videoIdOrUrl: String) = withContext(Dispatchers.IO) {
        val cached = cache[videoIdOrUrl]
        if (cached != null && cached.expiresAtMillis > System.currentTimeMillis()) return@withContext
        runCatching { getAudioStreamUrlBlocking(videoIdOrUrl) }
            .onFailure { Log.w(TAG, "Prefetch failed for $videoIdOrUrl: ${it.message}") }
        Unit
    }

    private fun extractVideoId(input: String): String? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        if (!trimmed.contains("/") && !trimmed.contains("?") && trimmed.length in 8..20) {
            return trimmed
        }
        return extractVideoIdFromUrl(trimmed)
    }

    private companion object {
        const val TAG = "HarmixExtractor"
        const val CACHE_TTL_MS = 4L * 60 * 60 * 1000
    }
}
