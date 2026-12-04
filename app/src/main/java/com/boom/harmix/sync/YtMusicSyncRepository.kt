package com.boom.harmix.sync

import android.util.Log
import com.boom.harmix.auth.GoogleAccountsRepository
import com.boom.harmix.auth.YtTokenResult
import com.boom.harmix.core.NetworkMonitor
import com.boom.harmix.data.local.LibraryRepository
import com.boom.harmix.extractor.StreamItem
import com.boom.harmix.innertube.InnertubeRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class SyncSummary(val playlists: Int, val songs: Int, val likedSongs: Int = 0)

/** Google needs the user to approve the YouTube scope: launch [intent]. */
class YtConsentRequiredException(val intent: android.content.Intent) :
    Exception("Google needs your permission to read YouTube playlists.")

/**
 * Syncs YouTube Music library into Harmix.
 *
 * Primary path: Pure Kotlin InnerTube (`InnertubeRepository`) using the user's
 * YouTube Music WebView session. Syncs:
 *  - YouTube Music Liked Music (`VLLM`) into Harmix Liked Songs + playlist
 *  - All user-created AND saved YouTube Music playlists (`FEmusic_liked_playlists`)
 *
 * Legacy fallback: YouTube Data API v3 via Google OAuth if only an OAuth account is linked.
 */
@Singleton
class YtMusicSyncRepository @Inject constructor(
    private val accounts: GoogleAccountsRepository,
    private val innertubeRepository: InnertubeRepository,
    private val libraryRepository: LibraryRepository,
    private val networkMonitor: NetworkMonitor
) {

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .build()

    suspend fun syncPlaylists(): SyncSummary = withContext(Dispatchers.IO) {
        networkMonitor.requireOnline()
        if (innertubeRepository.isSignedIn) {
            return@withContext syncViaInnertube()
        }
        syncViaLegacyYoutubeDataApi()
    }

    private suspend fun syncViaInnertube(): SyncSummary {
        var playlistCount = 0
        var songCount = 0
        var likedCount = 0

        // 1. Sync YouTube Music Liked Music (VLLM)
        val likedTracks = runCatching { innertubeRepository.getLikedMusic(maxTracks = 200) }
            .onFailure { Log.w(TAG, "Failed fetching YT Music Liked Music", it) }
            .getOrDefault(emptyList())

        if (likedTracks.isNotEmpty()) {
            val likedPlaylistId = libraryRepository.getOrCreateRemotePlaylist(
                remoteId = "ytm_VLLM",
                name = "Liked Music (YT Music)"
            )
            playlistCount++
            for (track in likedTracks) {
                if (libraryRepository.addSongToPlaylistIfAbsent(likedPlaylistId, track)) {
                    songCount++
                }
                if (!libraryRepository.isSongSaved(track.url)) {
                    libraryRepository.saveSong(track)
                    likedCount++
                }
            }
        }

        // 2. Sync all created AND saved YouTube Music playlists (FEmusic_liked_playlists)
        val remotePlaylists = innertubeRepository.getLibraryPlaylists()
        for (card in remotePlaylists) {
            val localId = libraryRepository.getOrCreateRemotePlaylist(
                remoteId = "ytm_${card.playlistId}",
                name = "${card.title} (YT Music)"
            )
            playlistCount++
            val tracks = runCatching {
                innertubeRepository.fetchPlaylistTracksPaged(
                    browseId = card.browseId,
                    maxTracks = 200,
                    useAuth = true
                )
            }.onFailure {
                Log.w(TAG, "Failed fetching tracks for YT Music playlist ${card.title}", it)
            }.getOrDefault(emptyList())

            for (track in tracks) {
                if (libraryRepository.addSongToPlaylistIfAbsent(localId, track)) {
                    songCount++
                }
            }
        }

        return SyncSummary(playlists = playlistCount, songs = songCount, likedSongs = likedCount)
    }

    private suspend fun syncViaLegacyYoutubeDataApi(): SyncSummary {
        val token = when (val result = accounts.youtubeAccessToken()) {
            is YtTokenResult.Success -> result.token
            is YtTokenResult.NeedsConsent -> throw YtConsentRequiredException(result.intent)
            is YtTokenResult.NotConnected ->
                throw IllegalStateException("Connect your YouTube Music account first.")
            is YtTokenResult.Error -> throw IllegalStateException(result.message)
        }

        var playlistCount = 0
        var songCount = 0

        var pageToken: String? = null
        do {
            val url = buildString {
                append("https://www.googleapis.com/youtube/v3/playlists")
                append("?part=snippet&mine=true&maxResults=50")
                if (pageToken != null) append("&pageToken=$pageToken")
            }
            val json = getJson(url, token)
            val items = json.optJSONArray("items") ?: break

            for (i in 0 until items.length()) {
                val playlist = items.optJSONObject(i) ?: continue
                val playlistId = playlist.optString("id")
                if (playlistId.isBlank()) continue
                val name = playlist.optJSONObject("snippet")?.optString("title").orEmpty()
                    .ifBlank { "YouTube playlist" }

                val localId = libraryRepository.getOrCreateRemotePlaylist(playlistId, "$name (YouTube)")
                playlistCount++
                songCount += importPlaylistItems(playlistId, localId, token)
            }
            pageToken = json.optString("nextPageToken").ifBlank { null }
        } while (pageToken != null)

        return SyncSummary(playlistCount, songCount)
    }

    private suspend fun importPlaylistItems(
        remotePlaylistId: String,
        localPlaylistId: Long,
        token: String
    ): Int {
        var added = 0
        var pageToken: String? = null
        do {
            val url = buildString {
                append("https://www.googleapis.com/youtube/v3/playlistItems")
                append("?part=snippet&maxResults=50&playlistId=$remotePlaylistId")
                if (pageToken != null) append("&pageToken=$pageToken")
            }
            val json = getJson(url, token)
            val items = json.optJSONArray("items") ?: break

            for (i in 0 until items.length()) {
                val snippet = items.optJSONObject(i)?.optJSONObject("snippet") ?: continue
                val videoId = snippet.optJSONObject("resourceId")?.optString("videoId").orEmpty()
                if (videoId.isBlank()) continue
                val title = snippet.optString("title", "Unknown title")
                if (title == "Private video" || title == "Deleted video") continue

                val thumb = snippet.optJSONObject("thumbnails")
                    ?.let { it.optJSONObject("high") ?: it.optJSONObject("default") }
                    ?.optString("url")

                val wasAdded = libraryRepository.addSongToPlaylistIfAbsent(
                    localPlaylistId,
                    StreamItem(
                        title = title,
                        url = "https://www.youtube.com/watch?v=$videoId",
                        thumbnailUrl = thumb?.ifBlank { null },
                        uploader = snippet.optString("videoOwnerChannelTitle", "")
                    )
                )
                if (wasAdded) added++
            }
            pageToken = json.optString("nextPageToken").ifBlank { null }
        } while (pageToken != null)
        return added
    }

    private fun getJson(url: String, token: String): JSONObject {
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .build()

        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("YouTube sync failed (${response.code}). $body")
            }
            return JSONObject(body)
        }
    }

    private companion object {
        const val TAG = "HarmixYtmSync"
    }
}