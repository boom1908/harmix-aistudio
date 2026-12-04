package com.boom.harmix.lyrics

import android.util.Log
import com.boom.harmix.core.NetworkMonitor
import com.boom.harmix.innertube.InnertubeRepository
import com.boom.harmix.metadata.LyricLine
import com.boom.harmix.metadata.LyricWord
import com.boom.harmix.metadata.LyricsResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pure Kotlin multi-provider lyrics engine inspired by BitChord.
 *
 * Providers (in Auto priority order):
 *  1. BetterLyrics (TTML word/syllable-synced)
 *  2. LyricsPlus   (JSON word/syllable-synced)
 *  3. SimpMusic    (Exact YouTube videoId matched LRC)
 *  4. LRCLIB       (Line-synced LRC + plain fallback)
 *  5. YT Music     (Native InnerTube `MPLYt...` browse)
 */
@Singleton
class LyricsEngine @Inject constructor(
    private val innertubeRepository: InnertubeRepository,
    private val networkMonitor: NetworkMonitor
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()

    private val cache = ConcurrentHashMap<String, LyricsResult>()

    suspend fun fetchLyrics(
        title: String,
        artist: String,
        durationSeconds: Int = 0,
        videoId: String = "",
        provider: String = "auto"
    ): LyricsResult = withContext(Dispatchers.IO) {
        if (!networkMonitor.isOnline()) return@withContext LyricsResult.NotFound

        val cleanTitle = cleanTrackTitle(title)
        val cleanArtist = cleanArtistName(artist)
        val normalizedProvider = provider.lowercase().trim().ifBlank { "auto" }
        val cacheKey = "${videoId.ifBlank { "$cleanTitle|$cleanArtist" }}|$normalizedProvider"

        cache[cacheKey]?.let { return@withContext it }

        val result = when (normalizedProvider) {
            "betterlyrics" -> fetchBetterLyrics(cleanTitle, cleanArtist, durationSeconds)
            "lyricsplus" -> fetchLyricsPlus(cleanTitle, cleanArtist, durationSeconds)
            "simpmusic" -> fetchSimpMusic(videoId)
            "lrclib" -> fetchLrcLib(cleanTitle, cleanArtist, durationSeconds)
            "ytmusic" -> fetchYtMusic(videoId)
            else -> fetchAutoCascade(cleanTitle, cleanArtist, durationSeconds, videoId)
        }

        if (result !is LyricsResult.NotFound) {
            cache[cacheKey] = result
        }
        result
    }

    private suspend fun fetchAutoCascade(
        title: String,
        artist: String,
        durationSeconds: Int,
        videoId: String
    ): LyricsResult {
        var bestPlain: LyricsResult.PlainOnly? = null

        val providers: List<suspend () -> LyricsResult> = listOf(
            { fetchBetterLyrics(title, artist, durationSeconds) },
            { fetchLyricsPlus(title, artist, durationSeconds) },
            { fetchSimpMusic(videoId) },
            { fetchLrcLib(title, artist, durationSeconds) },
            { fetchYtMusic(videoId) }
        )

        for (loader in providers) {
            val res = runCatching { loader() }.getOrDefault(LyricsResult.NotFound)
            when (res) {
                is LyricsResult.Synced -> return res
                is LyricsResult.PlainOnly -> if (bestPlain == null) bestPlain = res
                LyricsResult.NotFound -> Unit
            }
        }
        return bestPlain ?: LyricsResult.NotFound
    }

    // ---- 1. BetterLyrics (TTML word-synced) ----
    private fun fetchBetterLyrics(title: String, artist: String, durationSeconds: Int): LyricsResult {
        if (title.isBlank()) return LyricsResult.NotFound
        val urlBuilder = "https://lyrics-api.boidu.dev/getLyrics".toHttpUrl().newBuilder()
            .addQueryParameter("s", title)
            .addQueryParameter("a", artist)
        if (durationSeconds > 0) {
            urlBuilder.addQueryParameter("d", durationSeconds.toString())
        }
        val body = getText(urlBuilder.build().toString()) ?: return LyricsResult.NotFound
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return LyricsResult.NotFound
        val ttml = json.optString("ttml").takeIf { it.isNotBlank() && it != "null" }
            ?: return LyricsResult.NotFound

        val lines = parseTtml(ttml)
        return if (lines.isNotEmpty()) {
            LyricsResult.Synced(lines, provider = "BetterLyrics")
        } else {
            LyricsResult.NotFound
        }
    }

    // ---- 2. LyricsPlus (JSON word/syllable-synced) ----
    private fun fetchLyricsPlus(title: String, artist: String, durationSeconds: Int): LyricsResult {
        if (title.isBlank()) return LyricsResult.NotFound
        val hosts = listOf(
            "https://lyricsplus.prjktla.workers.dev/v2/lyrics/get",
            "https://lyricsplus-seven.vercel.app/v2/lyrics/get"
        )
        for (base in hosts) {
            val urlBuilder = base.toHttpUrl().newBuilder()
                .addQueryParameter("title", title)
                .addQueryParameter("artist", artist)
                .addQueryParameter("source", "apple,lyricsplus,musixmatch,spotify")
            if (durationSeconds > 0) {
                urlBuilder.addQueryParameter("duration", durationSeconds.toString())
            }
            val body = getText(urlBuilder.build().toString()) ?: continue
            val parsed = parseLyricsPlusJson(body)
            if (parsed !is LyricsResult.NotFound) return parsed
        }
        return LyricsResult.NotFound
    }

    private fun parseLyricsPlusJson(body: String): LyricsResult {
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return LyricsResult.NotFound
        val arr = json.optJSONArray("lyrics") ?: return LyricsResult.NotFound
        val lines = mutableListOf<LyricLine>()

        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val startMs = item.optLong("time", -1L)
            val durationMs = item.optLong("duration", 0L).coerceAtLeast(0L)
            val rawText = item.optString("text").trim()
            if (startMs < 0L) continue

            val words = mutableListOf<LyricWord>()
            val syllabus = item.optJSONArray("syllabus")
            if (syllabus != null && syllabus.length() > 0) {
                for (j in 0 until syllabus.length()) {
                    val syl = syllabus.optJSONObject(j) ?: continue
                    val wStart = syl.optLong("time", -1L)
                    val wDur = syl.optLong("duration", 0L).coerceAtLeast(0L)
                    val wText = syl.optString("text")
                    if (wStart >= 0L && wText.isNotEmpty()) {
                        words.add(
                            LyricWord(
                                startMs = wStart,
                                endMs = wStart + wDur,
                                text = wText
                            )
                        )
                    }
                }
            }

            val lineText = rawText.ifBlank { words.joinToString("") { it.text }.trim() }
            if (lineText.isBlank()) continue
            lines.add(
                LyricLine(
                    timestampMs = startMs,
                    endMs = if (durationMs > 0L) startMs + durationMs else 0L,
                    text = lineText,
                    words = words
                )
            )
        }
        return if (lines.isNotEmpty()) {
            LyricsResult.Synced(lines.sortedBy { it.timestampMs }, provider = "LyricsPlus")
        } else {
            LyricsResult.NotFound
        }
    }

    // ---- 3. SimpMusic (Exact videoId LRC) ----
    private fun fetchSimpMusic(videoId: String): LyricsResult {
        if (videoId.isBlank()) return LyricsResult.NotFound
        val body = getText("https://api-lyrics.simpmusic.org/v1/$videoId") ?: return LyricsResult.NotFound
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return LyricsResult.NotFound
        val dataArr = root.optJSONArray("data") ?: return LyricsResult.NotFound
        for (i in 0 until dataArr.length()) {
            val entry = dataArr.optJSONObject(i) ?: continue
            val synced = entry.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }
            if (synced != null) {
                val parsed = parseLrc(synced)
                if (parsed.isNotEmpty()) return LyricsResult.Synced(parsed, provider = "SimpMusic")
            }
            val plain = entry.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" }
            if (plain != null) {
                return LyricsResult.PlainOnly(plain, provider = "SimpMusic")
            }
        }
        return LyricsResult.NotFound
    }

    // ---- 4. LRCLIB (Direct match + Search fallback) ----
    private fun fetchLrcLib(title: String, artist: String, durationSeconds: Int): LyricsResult {
        if (title.isBlank()) return LyricsResult.NotFound
        val getUrl = "https://lrclib.net/api/get".toHttpUrl().newBuilder()
            .addQueryParameter("track_name", title)
            .addQueryParameter("artist_name", artist)
            .apply { if (durationSeconds > 0) addQueryParameter("duration", durationSeconds.toString()) }
            .build().toString()

        getText(getUrl)?.let { body ->
            val obj = runCatching { JSONObject(body) }.getOrNull()
            parseLrcLibObject(obj)?.let { return it }
        }

        val searchUrl = "https://lrclib.net/api/search".toHttpUrl().newBuilder()
            .addQueryParameter("q", "$title $artist".trim())
            .build().toString()

        val searchBody = getText(searchUrl) ?: return LyricsResult.NotFound
        val results = runCatching { JSONArray(searchBody) }.getOrNull() ?: return LyricsResult.NotFound

        var bestPlain: LyricsResult.PlainOnly? = null
        for (i in 0 until results.length()) {
            val obj = results.optJSONObject(i) ?: continue
            if (durationSeconds > 0) {
                val dur = obj.optDouble("duration", -1.0)
                if (dur > 0 && kotlin.math.abs(dur - durationSeconds) > 15.0) continue
            }
            when (val res = parseLrcLibObject(obj)) {
                is LyricsResult.Synced -> return res
                is LyricsResult.PlainOnly -> if (bestPlain == null) bestPlain = res
                else -> Unit
            }
        }
        return bestPlain ?: LyricsResult.NotFound
    }

    private fun parseLrcLibObject(obj: JSONObject?): LyricsResult? {
        if (obj == null) return null
        val synced = obj.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }
        if (synced != null) {
            val lines = parseLrc(synced)
            if (lines.isNotEmpty()) return LyricsResult.Synced(lines, provider = "LRCLIB")
        }
        val plain = obj.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" }
        if (plain != null) return LyricsResult.PlainOnly(plain, provider = "LRCLIB")
        return null
    }

    // ---- 5. YouTube Music (Native InnerTube) ----
    private suspend fun fetchYtMusic(videoId: String): LyricsResult {
        val text = innertubeRepository.getYtMusicLyrics(videoId) ?: return LyricsResult.NotFound
        return LyricsResult.PlainOnly(text, provider = "YT Music")
    }

    // ---- Parsers ----

    private fun parseTtml(ttml: String): List<LyricLine> {
        val lines = mutableListOf<LyricLine>()
        try {
            val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }
            val parser = factory.newPullParser()
            parser.setInput(StringReader(ttml))

            var inParagraph = false
            var pBegin = -1L
            var pEnd = 0L
            val pTextBuilder = StringBuilder()
            val pWords = mutableListOf<LyricWord>()

            var inSpan = false
            var sBegin = -1L
            var sEnd = 0L
            val sTextBuilder = StringBuilder()

            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        when (parser.name?.lowercase()) {
                            "p" -> {
                                inParagraph = true
                                pBegin = parseTtmlTimeMs(parser.getAttributeValue(null, "begin"))
                                pEnd = parseTtmlTimeMs(parser.getAttributeValue(null, "end")).coerceAtLeast(0L)
                                pTextBuilder.clear()
                                pWords.clear()
                            }
                            "span" -> if (inParagraph) {
                                val beginAttr = parser.getAttributeValue(null, "begin")
                                if (beginAttr != null) {
                                    inSpan = true
                                    sBegin = parseTtmlTimeMs(beginAttr)
                                    sEnd = parseTtmlTimeMs(parser.getAttributeValue(null, "end")).coerceAtLeast(0L)
                                    sTextBuilder.clear()
                                }
                            }
                        }
                    }
                    XmlPullParser.TEXT -> {
                        val txt = parser.text.orEmpty()
                        if (inSpan) {
                            sTextBuilder.append(txt)
                        } else if (inParagraph) {
                            pTextBuilder.append(txt)
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        when (parser.name?.lowercase()) {
                            "span" -> if (inSpan) {
                                val wordText = sTextBuilder.toString()
                                if (sBegin >= 0L && wordText.isNotEmpty()) {
                                    // Preserve trailing space between words when TTML separates spans
                                    val spaced = if (pWords.isNotEmpty() && !wordText.startsWith(" ") && !pWords.last().text.endsWith(" ")) {
                                        " $wordText"
                                    } else {
                                        wordText
                                    }
                                    pWords.add(LyricWord(sBegin, if (sEnd > sBegin) sEnd else sBegin + 250L, spaced))
                                    pTextBuilder.append(spaced)
                                }
                                inSpan = false
                            }
                            "p" -> if (inParagraph) {
                                val text = pTextBuilder.toString().replace(Regex("""\s+"""), " ").trim()
                                val effectiveBegin = if (pBegin >= 0L) pBegin else pWords.firstOrNull()?.startMs ?: -1L
                                if (effectiveBegin >= 0L && text.isNotBlank()) {
                                    lines.add(
                                        LyricLine(
                                            timestampMs = effectiveBegin,
                                            endMs = pEnd,
                                            text = text,
                                            words = pWords.toList()
                                        )
                                    )
                                }
                                inParagraph = false
                            }
                        }
                    }
                }
                event = parser.next()
            }
        } catch (e: Exception) {
            Log.w(TAG, "TTML parse failed: ${e.message}")
        }
        return lines.sortedBy { it.timestampMs }
    }

    private fun parseTtmlTimeMs(raw: String?): Long {
        if (raw.isNullOrBlank()) return -1L
        val trimmed = raw.trim()
        if (trimmed.endsWith("s") && !trimmed.contains(":")) {
            val sec = trimmed.removeSuffix("s").toDoubleOrNull() ?: return -1L
            return (sec * 1000.0).toLong()
        }
        val parts = trimmed.split(":")
        return try {
            when (parts.size) {
                3 -> {
                    val h = parts[0].toLong()
                    val m = parts[1].toLong()
                    val s = parts[2].toDouble()
                    ((h * 3600 + m * 60) * 1000L) + (s * 1000.0).toLong()
                }
                2 -> {
                    val m = parts[0].toLong()
                    val s = parts[1].toDouble()
                    (m * 60_000L) + (s * 1000.0).toLong()
                }
                1 -> (parts[0].toDouble() * 1000.0).toLong()
                else -> -1L
            }
        } catch (_: Exception) {
            -1L
        }
    }

    private fun parseLrc(raw: String): List<LyricLine> {
        val lrcLinePattern = Regex("""\[(\d{1,2}):(\d{2})(?:\.(\d{1,3}))?]\s*(.*)""")
        val enhancedWordPattern = Regex("""<(\d{1,2}):(\d{2})(?:\.(\d{1,3}))?>([^<]*)""")
        val lines = mutableListOf<LyricLine>()

        raw.lines().forEach { line ->
            val match = lrcLinePattern.find(line) ?: return@forEach
            val (minStr, secStr, fracStr, rest) = match.destructured
            val timestampMs = toMillis(minStr, secStr, fracStr)

            val wordMatches = enhancedWordPattern.findAll(rest).toList()
            if (wordMatches.isNotEmpty()) {
                val words = wordMatches.mapIndexed { idx, wm ->
                    val (wmMin, wmSec, wmFrac, wText) = wm.destructured
                    val start = toMillis(wmMin, wmSec, wmFrac)
                    val nextStart = wordMatches.getOrNull(idx + 1)?.let { next ->
                        toMillis(next.groupValues[1], next.groupValues[2], next.groupValues[3])
                    } ?: (start + 400L)
                    LyricWord(startMs = start, endMs = nextStart, text = wText)
                }
                val cleanText = words.joinToString("") { it.text }.trim()
                lines.add(LyricLine(timestampMs = timestampMs, text = cleanText, words = words))
            } else {
                lines.add(LyricLine(timestampMs = timestampMs, text = rest.trim()))
            }
        }
        return lines.sortedBy { it.timestampMs }
    }

    private fun toMillis(minStr: String, secStr: String, fracStr: String): Long {
        val m = minStr.toLongOrNull() ?: 0L
        val s = secStr.toLongOrNull() ?: 0L
        val ms = when (fracStr.length) {
            0 -> 0L
            1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
            2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
            else -> fracStr.take(3).toLongOrNull() ?: 0L
        }
        return (m * 60_000L) + (s * 1000L) + ms
    }

    private fun getText(url: String): String? {
        return try {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "Harmix/1.0 (Android)")
                .header("Accept", "application/json, text/plain, */*")
                .build()
            http.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return null
                resp.body?.string()?.takeIf { it.isNotBlank() }
            }
        } catch (e: Exception) {
            Log.d(TAG, "Lyrics HTTP failed for $url: ${e.message}")
            null
        }
    }

    private fun cleanTrackTitle(raw: String): String =
        raw.replace(Regex("""\s*[\(\[](?:official|lyric|music|video|audio|hd|4k|visualizer|full|ft\.|feat\.)[^\)\]]*[\)\]]""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*\|\s*.*$"""), "")
            .trim()
            .ifBlank { raw.trim() }

    private fun cleanArtistName(raw: String): String =
        raw.replace(Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE), "")
            .split(Regex("""\s*(?:,|&|feat\.?|ft\.?)\s*""", RegexOption.IGNORE_CASE))
            .firstOrNull()
            ?.trim()
            .orEmpty()
            .ifBlank { raw.trim() }

    private companion object {
        const val TAG = "HarmixLyricsEngine"
    }
}
