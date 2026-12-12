package com.boom.harmix.extractor

import android.util.Log
import com.boom.harmix.diagnostics.AppLogger
import com.boom.harmix.innertube.InnertubeClient
import com.boom.harmix.innertube.YtMusicSessionStore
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
    val userAgent: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val clientName: String = "unknown",
    val isHls: Boolean = false
)

@Singleton
class YtDlpRepository @Inject constructor(
    private val innertubeClient: InnertubeClient,
    private val sessionStore: YtMusicSessionStore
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

        // 1. Primary path: Pure Kotlin InnerTube player resolver (ANDROID_VR, authenticated TVHTML5,
        //    TVHTML5_SIMPLY_EMBEDDED, IOS, VISIONOS, etc.) verified with a real GET byte probe.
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
                    userAgent = direct.userAgent,
                    headers = direct.headers,
                    clientName = direct.clientName,
                    isHls = direct.isHls
                )
                cache[videoIdOrUrl] = CacheEntry(result, System.currentTimeMillis() + CACHE_TTL_MS)
                Log.d(TAG, "Resolved $videoId via ${direct.clientName} in ${System.currentTimeMillis() - started}ms")
                return result
            }
        }

        // 2. Secondary fallback: Python yt-dlp extractor (with user's YT cookies when signed in)
        val cookie = sessionStore.current?.takeIf { it.isSignedIn }?.cookie.orEmpty()
        val raw = try {
            val module = Python.getInstance().getModule("harmix_engine")
            module.callAttr("get_audio_url", videoIdOrUrl, cookie).toString()
        } catch (e: Exception) {
            Log.e(TAG, "Extraction failed for $videoIdOrUrl", e)
            AppLogger.e(TAG, "Extraction failed for $videoIdOrUrl: ${e.message}", e)
            throw RuntimeException("Couldn't load this song: ${e.message}", e)
        }

        val result = if (raw.startsWith("http")) {
            AudioStreamResult(url = raw, durationSeconds = null, clientName = "yt_dlp")
        } else {
            val json = JSONObject(raw)
            val url = json.optString("url")
            if (url.isBlank()) throw RuntimeException("Couldn't load this song (empty stream URL).")
            val headers = LinkedHashMap<String, String>()
            val headersObj = json.optJSONObject("httpHeaders")
            if (headersObj != null) {
                val keys = headersObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val value = headersObj.optString(key)
                    if (value.isNotBlank()) headers[key] = value
                }
            }
            val ua = json.optString("userAgent").takeIf { it.isNotBlank() }
                ?: headers["User-Agent"]
            if (!ua.isNullOrBlank()) {
                headers["User-Agent"] = ua
            }
            AudioStreamResult(
                url = url,
                durationSeconds = if (json.isNull("durationSeconds")) null else json.optInt("durationSeconds"),
                userAgent = ua,
                headers = headers,
                clientName = "yt_dlp",
                isHls = json.optBoolean("isHls", false) || url.contains(".m3u8")
            )
        }

        cache[videoIdOrUrl] = CacheEntry(result, System.currentTimeMillis() + CACHE_TTL_MS)
        AppLogger.i(TAG, "Resolved $videoIdOrUrl via yt-dlp in ${System.currentTimeMillis() - started}ms")
        return result
    }

    /**
     * Fetches a verified HLS (.m3u8) fallback stream when progressive streams fail with HTTP 403.
     */
    suspend fun getHlsFallbackStream(videoIdOrUrl: String): AudioStreamResult? = withContext(Dispatchers.IO) {
        val videoId = extractVideoId(videoIdOrUrl) ?: return@withContext null
        val hls = runCatching {
            innertubeClient.resolveHlsAudioStreamBlocking(videoId)
        }.getOrNull() ?: return@withContext null
        AudioStreamResult(
            url = hls.url,
            durationSeconds = hls.durationSeconds,
            userAgent = hls.userAgent,
            headers = hls.headers,
            clientName = hls.clientName,
            isHls = true
        )
    }

    /**
     * Evicts a cached stream URL and demotes the client that produced it after a playback HTTP 403/410.
     */
    fun reportPlaybackStreamFailed(videoIdOrUrl: String, clientName: String?) {
        cache.remove(videoIdOrUrl)
        val videoId = extractVideoId(videoIdOrUrl)
        if (videoId != null && videoId != videoIdOrUrl) {
            cache.remove(videoId)
        }
        if (!clientName.isNullOrBlank() && clientName != "yt_dlp") {
            innertubeClient.markAudioClientFailed(clientName)
        }
        if (clientName == "yt_dlp" && Python.isStarted()) {
            runCatching {
                val module = Python.getInstance().getModule("harmix_engine")
                module.callAttr("invalidate_cache", videoIdOrUrl)
            }
        }
    }

    /** Clears in-memory resolved stream URLs (e.g., when switching Audio Quality). */
    fun clearStreamUrlCache() {
        cache.clear()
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
        const val CACHE_TTL_MS = 3L * 60 * 60 * 1000
    }
}
