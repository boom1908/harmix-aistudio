package com.boom.harmix.innertube

import com.boom.harmix.core.NetworkMonitor
import com.boom.harmix.diagnostics.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pure Kotlin YouTube Music InnerTube (`WEB_REMIX`) API client.
 *
 * Supports both read endpoints (library, search, suggestions, artist pages, radio,
 * Explore, lyrics, history) and full 2-way write endpoints (like/unlike, playlist
 * create/edit/rename/delete, artist subscribe/unsubscribe, search history delete,
 * and playback history reporting).
 */
@Singleton
class InnertubeClient @Inject constructor(
    private val sessionStore: YtMusicSessionStore,
    private val networkMonitor: NetworkMonitor
) {
    private val json = Json { ignoreUnknownKeys = true }

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var cachedAnonVisitorData: String? = sessionStore.anonymousVisitorData()

    @Volatile
    private var delegationRejectedForCookie: String? = null

    val isSignedIn: Boolean
        get() = sessionStore.current?.isSignedIn == true

    data class ResolvedAudioStream(
        val url: String,
        val durationSeconds: Int?,
        val userAgent: String,
        val clientName: String
    )

    /**
     * Resolves a direct playable audio stream URL using YouTube's cipher-free InnerTube
     * player clients (`ANDROID_VR`, `IOS`, `TVHTML5_SIMPLY_EMBEDDED_PLAYER`) in pure Kotlin.
     * Verifies the URL responds 200/206 with a tiny 2-byte range probe so ExoPlayer never hits 403.
     */
    fun resolveAudioStreamBlocking(videoId: String): ResolvedAudioStream? {
        if (videoId.isBlank()) return null
        val locale = Locale.getDefault()
        val hl = locale.language.ifBlank { "en" }
        val gl = locale.country.ifBlank { "US" }
        val visitorData = sessionStore.current?.visitorData ?: cachedAnonVisitorData

        for (profile in AUDIO_PLAYER_CLIENTS) {
            try {
                val payload = buildJsonObject {
                    putJsonObject("context") {
                        putJsonObject("client") {
                            put("clientName", profile.clientName)
                            put("clientVersion", profile.clientVersion)
                            put("hl", hl)
                            put("gl", gl)
                            if (!profile.deviceMake.isNullOrBlank()) put("deviceMake", profile.deviceMake)
                            if (!profile.deviceModel.isNullOrBlank()) put("deviceModel", profile.deviceModel)
                            if (!profile.osName.isNullOrBlank()) put("osName", profile.osName)
                            if (!profile.osVersion.isNullOrBlank()) put("osVersion", profile.osVersion)
                            if (profile.androidSdkVersion != null) put("androidSdkVersion", profile.androidSdkVersion)
                            if (!visitorData.isNullOrBlank()) put("visitorData", visitorData)
                        }
                        if (profile.isEmbedded) {
                            putJsonObject("thirdParty") {
                                put("embedUrl", "https://www.youtube.com/")
                            }
                        }
                    }
                    put("videoId", videoId)
                    put("contentCheckOk", true)
                    put("racyCheckOk", true)
                }

                val reqBuilder = Request.Builder()
                    .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                    .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                    .header("User-Agent", profile.userAgent)
                    .header("X-YouTube-Client-Name", profile.clientIdHeader)
                    .header("X-YouTube-Client-Version", profile.clientVersion)
                    .header("Accept-Language", acceptLanguageHeader())
                if (!visitorData.isNullOrBlank()) {
                    reqBuilder.header("X-Goog-Visitor-Id", visitorData)
                }

                val respJson = http.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        AppLogger.w(TAG, "Audio player ${profile.clientName} HTTP ${resp.code} for $videoId")
                        return@use null
                    }
                    val raw = resp.body?.string().orEmpty()
                    if (raw.isBlank()) return@use null
                    json.parseToJsonElement(raw).jsonObject
                } ?: continue

                val status = respJson["playabilityStatus"]?.jsonObject
                    ?.get("status")?.jsonPrimitive?.contentOrNull
                if (status != "OK") {
                    val reason = respJson["playabilityStatus"]?.jsonObject
                        ?.get("reason")?.jsonPrimitive?.contentOrNull.orEmpty()
                    AppLogger.w(TAG, "Audio player ${profile.clientName} status=$status ($reason) for $videoId")
                    continue
                }

                val durationSec = respJson["videoDetails"]?.jsonObject
                    ?.get("lengthSeconds")?.jsonPrimitive?.contentOrNull?.toIntOrNull()

                val streamingData = respJson["streamingData"]?.jsonObject ?: continue
                val adaptiveFormats = streamingData["adaptiveFormats"] as? kotlinx.serialization.json.JsonArray
                val muxedFormats = streamingData["formats"] as? kotlinx.serialization.json.JsonArray

                val bestUrl = pickBestDirectAudioUrl(adaptiveFormats)
                    ?: pickBestDirectAudioUrl(muxedFormats)
                    ?: streamingData["hlsManifestUrl"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("http") }

                if (bestUrl.isNullOrBlank()) {
                    AppLogger.w(TAG, "Audio player ${profile.clientName} returned no direct URL for $videoId")
                    continue
                }

                // Verify the resolved URL actually serves bytes (not 403) before handing it to ExoPlayer
                if (!bestUrl.contains(".m3u8") && !verifyStreamUrlPlayable(bestUrl, profile.userAgent)) {
                    AppLogger.w(TAG, "Audio player ${profile.clientName} URL failed probe for $videoId; trying next")
                    continue
                }

                AppLogger.i(TAG, "Resolved audio for $videoId via ${profile.clientName}")
                return ResolvedAudioStream(
                    url = bestUrl,
                    durationSeconds = durationSec,
                    userAgent = profile.userAgent,
                    clientName = profile.clientName
                )
            } catch (e: Exception) {
                AppLogger.w(TAG, "Audio player ${profile.clientName} error for $videoId: ${e.message}")
            }
        }
        return null
    }

    private fun pickBestDirectAudioUrl(formats: kotlinx.serialization.json.JsonArray?): String? {
        if (formats == null) return null
        var bestUrl: String? = null
        var bestScore = Int.MIN_VALUE

        for (el in formats) {
            val obj = el as? JsonObject ?: continue
            val url = obj["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("http") } ?: continue
            val mime = obj["mimeType"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase()
            val isAudioOnly = mime.startsWith("audio/")
            val bitrate = obj["averageBitrate"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
                ?: obj["bitrate"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
                ?: 0
            val itag = obj["itag"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0

            // Prefer direct audio-only m4a (140/141) & webm/opus (251/250/249) at clean bitrates
            var score = bitrate / 1_000
            if (isAudioOnly) score += 10_000
            if (mime.contains("audio/mp4") || itag == 140 || itag == 141) score += 2_000
            if (mime.contains("audio/webm") && mime.contains("opus")) score += 1_800

            if (score > bestScore) {
                bestScore = score
                bestUrl = url
            }
        }
        return bestUrl
    }

    private fun verifyStreamUrlPlayable(url: String, userAgent: String): Boolean {
        return runCatching {
            val probeReq = Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", userAgent)
                .header("Range", "bytes=0-1")
                .build()
            http.newCall(probeReq).execute().use { resp ->
                resp.code == 200 || resp.code == 206
            }
        }.getOrDefault(false)
    }

    private data class AudioPlayerProfile(
        val clientName: String,
        val clientVersion: String,
        val clientIdHeader: String,
        val userAgent: String,
        val deviceMake: String? = null,
        val deviceModel: String? = null,
        val osName: String? = null,
        val osVersion: String? = null,
        val androidSdkVersion: Int? = null,
        val isEmbedded: Boolean = false
    )

    suspend fun fetchSessionScope(cookie: String): YtMusicSession? = withContext(Dispatchers.IO) {
        networkMonitor.requireOnline()
        val reqBuilder = Request.Builder()
            .url("$MUSIC_ORIGIN/")
            .header("User-Agent", WEB_USER_AGENT)
            .header("Accept-Language", acceptLanguageHeader())
            .header("Cookie", cookie)

        YtMusicSession.extractSapisid(cookie)?.let { sapisid ->
            reqBuilder.header("Authorization", sapisidHash(sapisid))
        }

        val html = http.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) return@withContext null
            resp.body?.string().orEmpty()
        }

        val loggedIn = CONFIG_LOGGED_IN.find(html)?.groupValues?.get(1) == "true"
        if (!loggedIn) {
            AppLogger.w(TAG, "music.youtube.com served signed-out shell")
            return@withContext null
        }

        val pageId = CONFIG_PAGE_ID.find(html)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
        val rawDataSyncId = CONFIG_DATASYNC_ID.find(html)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
        val dataSyncId = pageId ?: rawDataSyncId?.substringBefore("||")?.takeIf { it.isNotBlank() }
        val authUser = CONFIG_SESSION_INDEX.find(html)?.groupValues?.get(1)?.takeIf { it.isNotBlank() } ?: "0"
        val visitorData = CONFIG_VISITOR_DATA.find(html)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
        val clientVersion = CONFIG_CLIENT_VERSION.find(html)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }

        YtMusicSession(
            cookie = cookie,
            visitorData = visitorData,
            dataSyncId = dataSyncId,
            pageId = pageId,
            authUser = authUser,
            clientVersion = clientVersion
        )
    }

    suspend fun accountMenu(): JsonObject = postMusic("account/account_menu", useAuth = true) {}

    suspend fun browse(
        browseId: String,
        params: String? = null,
        useAuth: Boolean = true
    ): JsonObject = postMusic("browse", useAuth = useAuth) {
        put("browseId", browseId)
        if (!params.isNullOrBlank()) put("params", params)
    }

    suspend fun browseContinuation(
        continuation: String,
        useAuth: Boolean = true
    ): JsonObject = postMusic(
        endpoint = "browse",
        queryParams = "ctoken=$continuation&continuation=$continuation&type=next",
        useAuth = useAuth
    ) {
        put("continuation", continuation)
    }

    suspend fun search(
        query: String,
        filter: InnertubeSearchFilter = InnertubeSearchFilter.ALL,
        useAuth: Boolean = false
    ): JsonObject = postMusic("search", useAuth = useAuth) {
        put("query", query)
        filter.params?.let { put("params", it) }
    }

    suspend fun getSearchSuggestions(
        input: String,
        useAuth: Boolean = isSignedIn
    ): JsonObject = postMusic("music/get_search_suggestions", useAuth = useAuth) {
        put("input", input)
    }

    suspend fun sendFeedback(feedbackTokens: List<String>): JsonObject =
        postMusic("feedback", useAuth = true) {
            putJsonArray("feedbackTokens") {
                feedbackTokens.forEach { add(it) }
            }
        }

    suspend fun next(
        videoId: String,
        playlistId: String? = null,
        useAuth: Boolean = true
    ): JsonObject = postMusic("next", useAuth = useAuth) {
        put("videoId", videoId)
        if (!playlistId.isNullOrBlank()) put("playlistId", playlistId)
        put("isAudioOnly", true)
    }

    suspend fun nextPlaylist(
        playlistId: String,
        useAuth: Boolean = true
    ): JsonObject = postMusic("next", useAuth = useAuth) {
        put("playlistId", playlistId)
        put("isAudioOnly", true)
    }

    // ---- 2-Way YouTube Music Write Endpoints ----

    suspend fun likeVideo(videoId: String): JsonObject = postMusic("like/like", useAuth = true) {
        putJsonObject("target") {
            put("videoId", videoId)
        }
    }

    suspend fun removeLikeVideo(videoId: String): JsonObject =
        postMusic("like/removelike", useAuth = true) {
            putJsonObject("target") {
                put("videoId", videoId)
            }
        }

    suspend fun createPlaylist(
        title: String,
        videoIds: List<String> = emptyList(),
        privacyStatus: String = "PRIVATE"
    ): String {
        val resp = postMusic("playlist/create", useAuth = true) {
            put("title", title)
            put("privacyStatus", privacyStatus)
            if (videoIds.isNotEmpty()) {
                putJsonArray("videoIds") {
                    videoIds.distinct().forEach { add(it) }
                }
            }
        }
        return resp["playlistId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("YouTube Music did not return a playlistId.")
    }

    suspend fun addVideosToPlaylist(playlistId: String, videoIds: List<String>): JsonObject {
        val cleanId = playlistId.removePrefix("VL")
        return postMusic("browse/edit_playlist", useAuth = true) {
            put("playlistId", cleanId)
            putJsonArray("actions") {
                videoIds.distinct().forEach { vid ->
                    addJsonObject {
                        put("action", "ACTION_ADD_VIDEO")
                        put("addedVideoId", vid)
                    }
                }
            }
        }
    }

    suspend fun removeVideoFromPlaylist(
        playlistId: String,
        videoId: String,
        setVideoId: String
    ): JsonObject {
        val cleanId = playlistId.removePrefix("VL")
        return postMusic("browse/edit_playlist", useAuth = true) {
            put("playlistId", cleanId)
            putJsonArray("actions") {
                addJsonObject {
                    put("action", "ACTION_REMOVE_VIDEO")
                    put("removedVideoId", videoId)
                    put("setVideoId", setVideoId)
                }
            }
        }
    }

    suspend fun renamePlaylist(playlistId: String, newTitle: String): JsonObject {
        val cleanId = playlistId.removePrefix("VL")
        return postMusic("browse/edit_playlist", useAuth = true) {
            put("playlistId", cleanId)
            putJsonArray("actions") {
                addJsonObject {
                    put("action", "ACTION_SET_PLAYLIST_NAME")
                    put("playlistName", newTitle)
                }
            }
        }
    }

    suspend fun deletePlaylist(playlistId: String): JsonObject {
        val cleanId = playlistId.removePrefix("VL")
        return postMusic("playlist/delete", useAuth = true) {
            put("playlistId", cleanId)
        }
    }

    suspend fun subscribeChannel(channelId: String): JsonObject =
        postMusic("subscription/subscribe", useAuth = true) {
            putJsonArray("channelIds") { add(channelId) }
        }

    suspend fun unsubscribeChannel(channelId: String): JsonObject =
        postMusic("subscription/unsubscribe", useAuth = true) {
            putJsonArray("channelIds") { add(channelId) }
        }

    /**
     * Reports playback start to YouTube Music's `videostatsPlaybackUrl` so played tracks
     * sync into the user's real YouTube Music Listening History (`FEmusic_history`).
     */
    suspend fun reportPlaybackHistory(videoId: String) = withContext(Dispatchers.IO) {
        val session = sessionStore.current?.takeIf { it.isSignedIn } ?: return@withContext
        val playerResp = runCatching {
            postMusic("player", useAuth = true) {
                put("videoId", videoId)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
            }
        }.getOrNull() ?: return@withContext

        val baseUrl = playerResp["playbackTracking"]?.jsonObject
            ?.get("videostatsPlaybackUrl")?.jsonObject
            ?.get("baseUrl")?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }
            ?: return@withContext

        val cpn = randomCpn()
        val clientVersion = session.clientVersion ?: DEFAULT_WEB_REMIX_VERSION
        val trackingUrl = baseUrl.toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("ver", "2")
            ?.addQueryParameter("c", "WEB_REMIX")
            ?.addQueryParameter("cver", clientVersion)
            ?.addQueryParameter("cpn", cpn)
            ?.build()
            ?: return@withContext

        val reqBuilder = Request.Builder()
            .url(trackingUrl)
            .get()
            .header("User-Agent", WEB_USER_AGENT)
            .header("Origin", MUSIC_ORIGIN)
            .header("Referer", "$MUSIC_ORIGIN/")
            .header("Cookie", session.cookie)
            .header("X-Goog-AuthUser", session.authUser)

        buildAuthHeader(session.cookie)?.let { reqBuilder.header("Authorization", it) }

        runCatching {
            http.newCall(reqBuilder.build()).execute().use { resp ->
                AppLogger.d(TAG, "Reported YT Music playback history for $videoId (HTTP ${resp.code})")
            }
        }.onFailure {
            AppLogger.w(TAG, "Failed reporting YT Music playback history for $videoId", it)
        }
    }

    private suspend fun postMusic(
        endpoint: String,
        queryParams: String? = null,
        useAuth: Boolean = true,
        buildBody: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit
    ): JsonObject = withContext(Dispatchers.IO) {
        networkMonitor.requireOnline()
        val session = if (useAuth) sessionStore.current?.takeIf { it.isSignedIn } else null
        val shouldTryDelegation = session != null &&
            !session.pageId.isNullOrBlank() &&
            delegationRejectedForCookie != session.cookie

        try {
            executePostMusic(
                endpoint = endpoint,
                queryParams = queryParams,
                session = session,
                includeDelegatedPage = shouldTryDelegation,
                buildBody = buildBody
            )
        } catch (e: InnerTubeHttpException) {
            if (shouldTryDelegation && session != null && (e.code == 500 || e.code == 400)) {
                AppLogger.w(TAG, "InnerTube $endpoint HTTP ${e.code} with pageId; switching session to direct auth")
                val retryResult = executePostMusic(
                    endpoint = endpoint,
                    queryParams = queryParams,
                    session = session,
                    includeDelegatedPage = false,
                    buildBody = buildBody
                )
                delegationRejectedForCookie = session.cookie
                retryResult
            } else {
                throw e
            }
        }
    }

    private suspend fun executePostMusic(
        endpoint: String,
        queryParams: String?,
        session: YtMusicSession?,
        includeDelegatedPage: Boolean,
        buildBody: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit
    ): JsonObject {
        val visitorData = session?.visitorData ?: cachedAnonVisitorData
        val clientVersion = session?.clientVersion ?: DEFAULT_WEB_REMIX_VERSION
        val locale = Locale.getDefault()
        val hl = locale.language.ifBlank { "en" }
        val gl = locale.country.ifBlank { "US" }
        val delegatedPageId = if (includeDelegatedPage) session?.pageId?.takeIf { it.isNotBlank() } else null

        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "WEB_REMIX")
                    put("clientVersion", clientVersion)
                    put("hl", hl)
                    put("gl", gl)
                    if (!visitorData.isNullOrBlank()) {
                        put("visitorData", visitorData)
                    }
                }
                if (delegatedPageId != null) {
                    putJsonObject("user") {
                        put("onBehalfOfUser", delegatedPageId)
                    }
                }
            }
            buildBody()
        }

        val url = buildString {
            append("$MUSIC_ORIGIN/youtubei/v1/$endpoint?prettyPrint=false")
            if (!queryParams.isNullOrBlank()) {
                append("&$queryParams")
            }
        }

        val bodyText = payload.toString()
        return withRetry {
            val reqBuilder = Request.Builder()
                .url(url)
                .post(bodyText.toRequestBody(JSON_MEDIA_TYPE))
                .header("User-Agent", WEB_USER_AGENT)
                .header("Origin", MUSIC_ORIGIN)
                .header("X-Origin", MUSIC_ORIGIN)
                .header("Referer", "$MUSIC_ORIGIN/")
                .header("Accept-Language", acceptLanguageHeader())
                .header("X-YouTube-Client-Name", "67")
                .header("X-YouTube-Client-Version", clientVersion)

            if (!visitorData.isNullOrBlank()) {
                reqBuilder.header("X-Goog-Visitor-Id", visitorData)
            }
            if (session != null) {
                reqBuilder.header("Cookie", session.cookie)
                buildAuthHeader(session.cookie)?.let { auth ->
                    reqBuilder.header("Authorization", auth)
                }
                reqBuilder.header("X-Goog-AuthUser", session.authUser)
                reqBuilder.header("X-YouTube-Bootstrap-Logged-In", "true")
                if (delegatedPageId != null) {
                    reqBuilder.header("X-Goog-PageId", delegatedPageId)
                }
            }

            http.newCall(reqBuilder.build()).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    AppLogger.e(TAG, "InnerTube $endpoint HTTP ${response.code}: ${raw.take(180)}")
                    throw InnerTubeHttpException(
                        code = response.code,
                        message = "InnerTube $endpoint HTTP ${response.code}: ${raw.take(200)}"
                    )
                }
                val parsed = json.parseToJsonElement(raw).jsonObject
                if (session == null && cachedAnonVisitorData == null) {
                    val returnedVisitor = (parsed["responseContext"] as? JsonObject)
                        ?.get("visitorData")
                        ?.let { (it as? JsonPrimitive)?.content }
                        ?.takeIf { it.isNotBlank() }
                    if (returnedVisitor != null) {
                        cachedAnonVisitorData = returnedVisitor
                        sessionStore.updateVisitorData(returnedVisitor)
                    }
                }
                parsed
            }
        }
    }

    private suspend fun <T> withRetry(attempts: Int = 2, block: suspend () -> T): T {
        var backoffMs = 400L
        repeat(attempts - 1) {
            try {
                return block()
            } catch (e: InnerTubeHttpException) {
                throw e
            } catch (e: SocketTimeoutException) {
                throw e
            } catch (e: IOException) {
                AppLogger.d(TAG, "InnerTube retry after IOException: ${e.message}")
            }
            delay(backoffMs)
            backoffMs *= 2
        }
        return block()
    }

    private fun buildAuthHeader(cookie: String): String? {
        val timestamp = System.currentTimeMillis() / 1000L
        val parts = mutableListOf<String>()
        val sapisid = YtMusicSession.extractCookieValue(cookie, "SAPISID")
        val p1 = YtMusicSession.extractCookieValue(cookie, "__Secure-1PAPISID")
        val p3 = YtMusicSession.extractCookieValue(cookie, "__Secure-3PAPISID")

        val mainSapisid = sapisid ?: p3 ?: p1 ?: return null
        parts.add("SAPISIDHASH ${timestamp}_${sha1Hex("$timestamp $mainSapisid $MUSIC_ORIGIN")}")
        if (p1 != null) {
            parts.add("SAPISID1PHASH ${timestamp}_${sha1Hex("$timestamp $p1 $MUSIC_ORIGIN")}")
        }
        if (p3 != null) {
            parts.add("SAPISID3PHASH ${timestamp}_${sha1Hex("$timestamp $p3 $MUSIC_ORIGIN")}")
        }
        return parts.joinToString(" ")
    }

    private fun sapisidHash(sapisid: String): String {
        val timestamp = System.currentTimeMillis() / 1000L
        return "SAPISIDHASH ${timestamp}_${sha1Hex("$timestamp $sapisid $MUSIC_ORIGIN")}"
    }

    private fun sha1Hex(input: String): String =
        MessageDigest.getInstance("SHA-1")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun randomCpn(): String {
        val chars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_"
        val rnd = SecureRandom()
        return CharArray(16) { chars[rnd.nextInt(chars.length)] }.concatToString()
    }

    private fun acceptLanguageHeader(): String {
        val locale = Locale.getDefault()
        val lang = locale.language.ifBlank { "en" }
        val country = locale.country
        return if (country.isNotBlank()) "$lang-$country,$lang;q=0.9,en;q=0.8" else "$lang,en;q=0.8"
    }

    private class InnerTubeHttpException(val code: Int, message: String) : IOException(message)

    companion object {
        private const val TAG = "HarmixInnerTube"
        const val MUSIC_ORIGIN = "https://music.youtube.com"
        private const val DEFAULT_WEB_REMIX_VERSION = "1.20260301.01.00"
        private const val WEB_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private val CONFIG_LOGGED_IN = Regex(""""LOGGED_IN"\s*:\s*(true|false)""")
        private val CONFIG_DATASYNC_ID = Regex(""""DATASYNC_ID"\s*:\s*"([^"]+)"""")
        private val CONFIG_PAGE_ID = Regex(""""DELEGATED_SESSION_ID"\s*:\s*"([^"]+)"""")
        private val CONFIG_SESSION_INDEX = Regex(""""SESSION_INDEX"\s*:\s*"?(\d+)""")
        private val CONFIG_VISITOR_DATA = Regex(""""VISITOR_DATA"\s*:\s*"([^"]+)"""")
        private val CONFIG_CLIENT_VERSION = Regex(""""INNERTUBE_CLIENT_VERSION"\s*:\s*"([^"]+)"""")

        private val AUDIO_PLAYER_CLIENTS = listOf(
            AudioPlayerProfile(
                clientName = "ANDROID_VR",
                clientVersion = "1.61.48",
                clientIdHeader = "28",
                userAgent = "com.google.android.apps.youtube.vr.oculus/1.61.48 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                deviceMake = "Oculus",
                deviceModel = "Quest 3",
                osName = "Android",
                osVersion = "12L",
                androidSdkVersion = 32
            ),
            AudioPlayerProfile(
                clientName = "IOS",
                clientVersion = "20.10.4",
                clientIdHeader = "5",
                userAgent = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
                deviceMake = "Apple",
                deviceModel = "iPhone16,2",
                osName = "iPhone",
                osVersion = "18.3.2.22D82"
            ),
            AudioPlayerProfile(
                clientName = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
                clientVersion = "2.0",
                clientIdHeader = "85",
                userAgent = WEB_USER_AGENT,
                isEmbedded = true
            )
        )
    }
}
