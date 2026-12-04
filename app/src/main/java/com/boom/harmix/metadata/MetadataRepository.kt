package com.boom.harmix.metadata

import com.boom.harmix.core.NetworkMonitor
import com.boom.harmix.extractor.StreamItem
import com.boom.harmix.lyrics.LyricsEngine
import com.chaquo.python.PyException
import com.chaquo.python.Python
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import javax.inject.Inject
import javax.inject.Singleton

data class LyricWord(
    val startMs: Long,
    val endMs: Long,
    val text: String
)

data class LyricLine(
    val timestampMs: Long,
    val text: String,
    val endMs: Long = 0L,
    val words: List<LyricWord> = emptyList()
)

sealed class LyricsResult {
    data class Synced(val lines: List<LyricLine>, val provider: String = "LRCLIB") : LyricsResult()
    data class PlainOnly(val text: String, val provider: String = "Auto") : LyricsResult()
    data object NotFound : LyricsResult()
}

@Singleton
class MetadataRepository @Inject constructor(
    private val networkMonitor: NetworkMonitor,
    private val lyricsEngine: LyricsEngine
) {

    suspend fun getUpNext(videoId: String, limit: Int = 10): List<StreamItem> =
        callPython("get_up_next", videoId, limit)

    suspend fun search(query: String, limit: Int = 20): List<StreamItem> =
        callPython("search_songs", query, limit)

    suspend fun getTrending(limit: Int = 15): List<StreamItem> =
        callPython("get_trending", limit)

    suspend fun getForYou(artists: List<String>, limit: Int = 12): List<StreamItem> =
        callPython("get_for_you", JSONArray(artists).toString(), limit)

    suspend fun getDailyMix(artists: List<String>, dateSeed: String, limit: Int = 20): List<StreamItem> =
        callPython("get_daily_mix", JSONArray(artists).toString(), dateSeed, limit)

    suspend fun getArtistTopTracks(artistName: String, limit: Int = 25): List<StreamItem> =
        callPython("get_artist_top_tracks", artistName, limit)

    suspend fun getLyrics(
        title: String,
        artist: String,
        durationSeconds: Int = 0,
        videoId: String = "",
        provider: String = "auto"
    ): LyricsResult = lyricsEngine.fetchLyrics(
        title = title,
        artist = artist,
        durationSeconds = durationSeconds,
        videoId = videoId,
        provider = provider
    )

    private suspend fun callPython(functionName: String, vararg args: Any): List<StreamItem> =
        withContext(Dispatchers.IO) {
            networkMonitor.requireOnline()
            if (!Python.isStarted()) {
                throw RuntimeException("Engine startup warning: Python runtime is not ready.")
            }
            val python = Python.getInstance()
            val metadataModule = python.getModule("metadata_engine")

            try {
                val jsonResult = metadataModule.callAttr(functionName, *args).toString()
                parseResults(jsonResult)
            } catch (e: PyException) {
                throw RuntimeException("ytmusicapi $functionName failed: ${e.message}", e)
            }
        }

    private fun parseResults(jsonArrayString: String): List<StreamItem> {
        val array = org.json.JSONArray(jsonArrayString)
        val items = mutableListOf<StreamItem>()
        for (i in 0 until array.length()) {
            val entry = array.optJSONObject(i) ?: continue
            val videoId = entry.optString("videoId")
            if (videoId.isBlank()) continue
            val durationSeconds = if (entry.isNull("durationSeconds")) null else entry.optInt("durationSeconds")
            items.add(
                StreamItem(
                    title = entry.optString("title", "Unknown title"),
                    url = "https://www.youtube.com/watch?v=$videoId",
                    thumbnailUrl = entry.optString("thumbnailUrl").ifBlank { null },
                    uploader = entry.optString("artist", ""),
                    durationSeconds = durationSeconds
                )
            )
        }
        return items
    }
}
