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

    @Volatile
    private var cachedPlayerAnonVisitorData: String? = null

    @Volatile
    private var cachedSignatureTimestamp: Int? = null

    private val failedAudioClients = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val cachedHlsFallbacks = java.util.concurrent.ConcurrentHashMap<String, ResolvedAudioStream>()

    val isSignedIn: Boolean
        get() = sessionStore.current?.isSignedIn == true

    data class ResolvedAudioStream(
        val url: String,
        val durationSeconds: Int?,
        val userAgent: String,
        val clientName: String,
        val headers: Map<String, String> = mapOf("User-Agent" to userAgent),
        val isHls: Boolean = false
    )

    data class PlaybackTrackingData(
        val playbackUrl: String,
        val watchtimeUrl: String?,
        val atrUrl: String?,
        val atrDelaySeconds: Long = 5L
    )

    /**
     * Marks a player client as temporarily unhealthy (e.g., ExoPlayer hit HTTP 403 mid-stream)
     * so subsequent resolutions skip it and immediately try the next working client.
     */
    fun markAudioClientFailed(clientName: String) {
        if (clientName.isBlank()) return
        failedAudioClients[clientName] = System.currentTimeMillis() + CLIENT_COOLDOWN_MS
        AppLogger.w(TAG, "Demoting audio client $clientName for 15m after playback HTTP failure")
    }

    /**
     * Resolves a verified direct progressive audio stream URL using YouTube InnerTube player
     * clients (BitChord / Metrolist / Prism strategy):
     * - Prioritizes the last proven-working client first (e.g., VISIONOS) so tracks resolve
     *   in a single round-trip with zero wasted retries or log noise.
     * - Automatically demotes clients that return LOGIN_REQUIRED, UNPLAYABLE, ERROR, or 403.
     * - Keeps unauthenticated clients isolated from WEB_REMIX cookies/visitorData.
     * - Probes each candidate with a bounded 64KB range GET matching ChunkedDataSource.
     */
    fun resolveAudioStreamBlocking(videoId: String): ResolvedAudioStream? {
        if (videoId.isBlank()) return null
        val locale = Locale.getDefault()
        val hl = locale.language.ifBlank { "en" }
        val gl = locale.country.ifBlank { "US" }
        val session = sessionStore.current?.takeIf { it.isSignedIn }
        val now = System.currentTimeMillis()
        val preferredId = sessionStore.preferredAudioClient()

        // Order: 1) sticky preferred healthy client, 2) other healthy clients, 3) cooled-down clients
        val orderedProfiles = AUDIO_PLAYER_CLIENTS.sortedWith(
            compareBy<AudioPlayerProfile>(
                { profile ->
                    val cooldownUntil = failedAudioClients[profile.profileId] ?: 0L
                    when {
                        cooldownUntil > now -> 2
                        profile.profileId == preferredId -> 0
                        else -> 1
                    }
                }
            )
        )

        val failureSummary = mutableListOf<String>()

        for (profile in orderedProfiles) {
            if (profile.requiresAuth && session == null) continue
            try {
                val useAuth = profile.supportsCookieAuth && session != null
                val visitorData = if (useAuth) {
                    session?.visitorData
                } else {
                    cachedPlayerAnonVisitorData
                }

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
                    .url("$YOUTUBE_ORIGIN/youtubei/v1/player?prettyPrint=false")
                    .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                    .header("User-Agent", profile.userAgent)
                    .header("X-YouTube-Client-Name", profile.clientIdHeader)
                    .header("X-YouTube-Client-Version", profile.clientVersion)
                    .header("Accept-Language", acceptLanguageHeader())
                if (!visitorData.isNullOrBlank()) {
                    reqBuilder.header("X-Goog-Visitor-Id", visitorData)
                }
                if (useAuth && session != null) {
                    reqBuilder.header("Origin", YOUTUBE_ORIGIN)
                    reqBuilder.header("X-Origin", YOUTUBE_ORIGIN)
                    reqBuilder.header("Referer", "$YOUTUBE_ORIGIN/")
                    reqBuilder.header("Cookie", session.cookie)
                    buildAuthHeader(session.cookie, YOUTUBE_ORIGIN)?.let { auth ->
                        reqBuilder.header("Authorization", auth)
                    }
                    reqBuilder.header("X-Goog-AuthUser", session.authUser)
                    reqBuilder.header("X-YouTube-Bootstrap-Logged-In", "true")
                }

                val respJson = http.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        failureSummary.add("${profile.profileId}=HTTP_${resp.code}")
                        failedAudioClients[profile.profileId] = now + CLIENT_COOLDOWN_MS
                        return@use null
                    }
                    val raw = resp.body?.string().orEmpty()
                    if (raw.isBlank()) return@use null
                    json.parseToJsonElement(raw).jsonObject
                } ?: continue

                if (!useAuth && cachedPlayerAnonVisitorData == null) {
                    val freshVisitor = (respJson["responseContext"] as? JsonObject)
                        ?.get("visitorData")
                        ?.let { (it as? JsonPrimitive)?.content }
                        ?.takeIf { it.isNotBlank() }
                    if (freshVisitor != null) {
                        cachedPlayerAnonVisitorData = freshVisitor
                    }
                }

                val status = respJson["playabilityStatus"]?.jsonObject
                    ?.get("status")?.jsonPrimitive?.contentOrNull
                if (status != "OK") {
                    val reason = respJson["playabilityStatus"]?.jsonObject
                        ?.get("reason")?.jsonPrimitive?.contentOrNull.orEmpty()
                    failureSummary.add("${profile.profileId}=$status")
                    AppLogger.d(TAG, "Audio player ${profile.profileId} skipped ($status: $reason) for $videoId")
                    if (status == "LOGIN_REQUIRED" || status == "UNPLAYABLE" || status == "ERROR") {
                        failedAudioClients[profile.profileId] = now + CLIENT_COOLDOWN_MS
                    }
                    continue
                }

                val durationSec = respJson["videoDetails"]?.jsonObject
                    ?.get("lengthSeconds")?.jsonPrimitive?.contentOrNull?.toIntOrNull()

                val streamingData = respJson["streamingData"]?.jsonObject ?: continue
                val adaptiveFormats = streamingData["adaptiveFormats"] as? kotlinx.serialization.json.JsonArray
                val muxedFormats = streamingData["formats"] as? kotlinx.serialization.json.JsonArray

                val streamHeaders = buildStreamHeaders(profile, if (useAuth) session else null)

                // Save HLS manifest if present so HarmixPlaybackService can fall back to HLS if needed
                val hlsUrl = streamingData["hlsManifestUrl"]?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.startsWith("http") }
                if (hlsUrl != null) {
                    cachedHlsFallbacks[videoId] = ResolvedAudioStream(
                        url = hlsUrl,
                        durationSeconds = durationSec,
                        userAgent = profile.userAgent,
                        clientName = "${profile.profileId}_HLS",
                        headers = streamHeaders,
                        isHls = true
                    )
                }

                // Try candidate direct URLs ranked by user's selected AudioQuality.
                // CRITICAL: adaptiveFormats contains video-only streams (no audio track);
                // strictly accept only audio/* streams from adaptiveFormats!
                val quality = sessionStore.audioQuality.value
                val candidates = rankDirectAudioUrls(adaptiveFormats, quality, requireAudioOnly = true) +
                    rankDirectAudioUrls(muxedFormats, quality, requireAudioOnly = false)
                if (candidates.isEmpty()) {
                    failureSummary.add("${profile.profileId}=CIPHER_ONLY")
                    continue
                }

                for (candidateUrl in candidates.take(2)) {
                    if (verifyStreamUrlPlayable(candidateUrl, streamHeaders, "${profile.profileId}/$videoId")) {
                        failedAudioClients.remove(profile.profileId)
                        sessionStore.savePreferredAudioClient(profile.profileId)
                        AppLogger.i(TAG, "Resolved audio for $videoId via ${profile.profileId}")
                        return ResolvedAudioStream(
                            url = candidateUrl,
                            durationSeconds = durationSec,
                            userAgent = profile.userAgent,
                            clientName = profile.profileId,
                            headers = streamHeaders,
                            isHls = false
                        )
                    }
                }
                failureSummary.add("${profile.profileId}=PROBE_FAIL")
                failedAudioClients[profile.profileId] = now + CLIENT_COOLDOWN_MS
            } catch (e: Exception) {
                failureSummary.add("${profile.profileId}=ERR")
                AppLogger.d(TAG, "Audio player ${profile.profileId} error for $videoId: ${e.message}")
            }
        }
        AppLogger.w(TAG, "All InnerTube audio clients skipped for $videoId (${failureSummary.joinToString(", ")})")
        return null
    }

    /**
     * Returns a verified HLS (.m3u8) fallback stream for [videoId] (populated from IOS/VISIONOS)
     * when progressive audio formats are blocked or return HTTP 403.
     */
    fun resolveHlsAudioStreamBlocking(videoId: String): ResolvedAudioStream? {
        if (videoId.isBlank()) return null
        val cached = cachedHlsFallbacks[videoId]
        if (cached != null && verifyHlsManifestPlayable(cached.url, cached.headers, videoId)) {
            AppLogger.i(TAG, "Resolved HLS fallback for $videoId via ${cached.clientName}")
            return cached
        }
        // Trigger a fresh lookup on HLS-capable clients if cache didn't have one yet
        val locale = Locale.getDefault()
        val hl = locale.language.ifBlank { "en" }
        val gl = locale.country.ifBlank { "US" }
        for (profile in AUDIO_PLAYER_CLIENTS.filter { it.profileId == "IOS" || it.profileId == "VISIONOS" }) {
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
                        }
                    }
                    put("videoId", videoId)
                    put("contentCheckOk", true)
                    put("racyCheckOk", true)
                }
                val req = Request.Builder()
                    .url("$YOUTUBE_ORIGIN/youtubei/v1/player?prettyPrint=false")
                    .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                    .header("User-Agent", profile.userAgent)
                    .header("X-YouTube-Client-Name", profile.clientIdHeader)
                    .header("X-YouTube-Client-Version", profile.clientVersion)
                    .header("Accept-Language", acceptLanguageHeader())
                    .build()
                val respJson = http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val raw = resp.body?.string().orEmpty()
                    if (raw.isBlank()) null else json.parseToJsonElement(raw).jsonObject
                } ?: continue
                val hlsUrl = respJson["streamingData"]?.jsonObject
                    ?.get("hlsManifestUrl")?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.startsWith("http") } ?: continue
                val durationSec = respJson["videoDetails"]?.jsonObject
                    ?.get("lengthSeconds")?.jsonPrimitive?.contentOrNull?.toIntOrNull()
                val headers = buildStreamHeaders(profile, null)
                if (verifyHlsManifestPlayable(hlsUrl, headers, videoId)) {
                    val resolved = ResolvedAudioStream(
                        url = hlsUrl,
                        durationSeconds = durationSec,
                        userAgent = profile.userAgent,
                        clientName = "${profile.profileId}_HLS",
                        headers = headers,
                        isHls = true
                    )
                    cachedHlsFallbacks[videoId] = resolved
                    AppLogger.i(TAG, "Resolved fresh HLS fallback for $videoId via ${resolved.clientName}")
                    return resolved
                }
            } catch (e: Exception) {
                AppLogger.w(TAG, "HLS lookup ${profile.profileId} error for $videoId: ${e.message}")
            }
        }
        return null
    }

    private fun buildStreamHeaders(profile: AudioPlayerProfile, session: YtMusicSession?): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        headers["User-Agent"] = profile.userAgent
        if (profile.supportsCookieAuth && session != null) {
            headers["Origin"] = YOUTUBE_ORIGIN
            headers["Referer"] = "$YOUTUBE_ORIGIN/"
            headers["Cookie"] = session.cookie
        }
        return headers
    }

    private fun rankDirectAudioUrls(
        formats: kotlinx.serialization.json.JsonArray?,
        quality: AudioQuality = AudioQuality.HIGH,
        requireAudioOnly: Boolean = true
    ): List<String> {
        if (formats == null) return emptyList()
        val scored = mutableListOf<Pair<Int, String>>()

        for (el in formats) {
            val obj = el as? JsonObject ?: continue
            val url = obj["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("http") } ?: continue
            val mime = obj["mimeType"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase()
            val isAudioOnly = mime.startsWith("audio/")
            val itag = obj["itag"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0

            if (requireAudioOnly) {
                // Never pick video-only adaptive streams (they have no audio track!)
                if (!isAudioOnly) continue
            } else {
                // Muxed fallback must actually carry an audio track
                val hasAudioTrack = isAudioOnly ||
                    obj["audioChannels"] != null ||
                    obj["audioSampleRate"] != null ||
                    itag == 18 || itag == 22
                if (!hasAudioTrack) continue
            }

            val bitrate = obj["averageBitrate"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
                ?: obj["bitrate"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
                ?: 0
            val kbps = (bitrate / 1_000).coerceIn(0, 1_000)
            val isOpus = mime.contains("audio/webm") && mime.contains("opus")
            val isM4a = mime.contains("audio/mp4") || itag == 140 || itag == 141 || itag == 139

            var score = if (isAudioOnly) 100_000 else 0
            if (itag == 18) score += 500

            // Prefer original/default audio track when multi-language audio tracks exist
            val audioTrack = obj["audioTrack"] as? JsonObject
            if (audioTrack != null) {
                val isDefault = audioTrack["audioIsDefault"]?.jsonPrimitive?.contentOrNull == "true"
                val isAutoDubbed = audioTrack["isAutoDubbed"]?.jsonPrimitive?.contentOrNull == "true"
                if (isDefault) score += 5_000
                if (isAutoDubbed) score -= 8_000
            }

            when (quality) {
                AudioQuality.HIGH -> {
                    // Prefer Opus (itag 251 ~160kbps) over standard AAC 140 (~128kbps),
                    // while letting 256kbps Premium AAC (itag 141) win when available.
                    score += kbps * 10
                    if (isOpus) score += 2_600
                    else if (isM4a) score += 2_100
                    if (itag == 141) score += 1_200
                    if (itag == 251) score += 600
                }
                AudioQuality.NORMAL -> {
                    // Target ~128 kbps balanced stream (itag 140 AAC or itag 250/251 Opus)
                    val targetKbps = 128
                    score += 3_000 - kotlin.math.abs(kbps - targetKbps) * 18
                    if (isOpus) score += 500
                    else if (isM4a) score += 450
                }
                AudioQuality.DATA_SAVER -> {
                    // Target lowest-data audio-only stream (~48–70 kbps: itag 249/250/139)
                    val effectiveKbps = if (kbps > 0) kbps else 128
                    score += 4_000 - effectiveKbps * 20
                    if (isOpus) score += 600 // Opus sounds noticeably cleaner at 48-64 kbps
                    else if (isM4a) score += 300
                }
            }

            scored.add(score to url)
        }
        return scored.sortedByDescending { it.first }.map { it.second }.distinct()
    }

    /**
     * Probes a candidate stream URL with a bounded 64KB range GET matching ChunkedDataSource
     * and verifies we receive HTTP 200/206 plus real non-HTML audio bytes.
     */
    fun verifyStreamUrlPlayable(
        url: String,
        headers: Map<String, String>,
        label: String = "stream"
    ): Boolean {
        return runCatching {
            val reqBuilder = Request.Builder()
                .url(url)
                .get()
                .header("Range", "bytes=0-65535")
            headers.forEach { (k, v) -> reqBuilder.header(k, v) }
            http.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.code != 200 && resp.code != 206) {
                    AppLogger.d(TAG, "Stream probe [$label] returned HTTP ${resp.code}")
                    return@use false
                }
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                if (contentType.contains("text/html")) {
                    AppLogger.d(TAG, "Stream probe [$label] returned HTML instead of audio")
                    return@use false
                }
                val source = resp.body?.source() ?: return@use false
                val buf = ByteArray(2048)
                val bytesRead = source.read(buf, 0, buf.size)
                bytesRead > 0
            }
        }.onFailure { err ->
            AppLogger.d(TAG, "Stream probe [$label] failed: ${err.message}")
        }.getOrDefault(false)
    }

    private fun verifyHlsManifestPlayable(
        url: String,
        headers: Map<String, String>,
        videoId: String
    ): Boolean {
        return runCatching {
            val reqBuilder = Request.Builder().url(url).get()
            headers.forEach { (k, v) -> reqBuilder.header(k, v) }
            http.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    AppLogger.w(TAG, "HLS manifest probe for $videoId HTTP ${resp.code}")
                    return@use false
                }
                val text = resp.body?.string().orEmpty()
                text.contains("#EXTM3U")
            }
        }.getOrDefault(false)
    }

    private data class AudioPlayerProfile(
        val profileId: String,
        val clientName: String,
        val clientVersion: String,
        val clientIdHeader: String,
        val userAgent: String,
        val deviceMake: String? = null,
        val deviceModel: String? = null,
        val osName: String? = null,
        val osVersion: String? = null,
        val androidSdkVersion: Int? = null,
        val isEmbedded: Boolean = false,
        val supportsCookieAuth: Boolean = false,
        val requiresAuth: Boolean = false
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
        CONFIG_STS.find(html)?.groupValues?.get(1)?.toIntOrNull()?.let { sts ->
            cachedSignatureTimestamp = sts
        }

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
        useAuth: Boolean = isSignedIn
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
     * Fetches the current YouTube Music player `signatureTimestamp` (`STS`) once per process.
     * Required by `/youtubei/v1/player` on `WEB_REMIX` to return the `playbackTracking` block.
     */
    suspend fun getSignatureTimestamp(): Int? = withContext(Dispatchers.IO) {
        cachedSignatureTimestamp?.let { return@withContext it }
        val session = sessionStore.current?.takeIf { it.isSignedIn }
        val reqBuilder = Request.Builder()
            .url("$MUSIC_ORIGIN/")
            .header("User-Agent", WEB_USER_AGENT)
            .header("Accept-Language", acceptLanguageHeader())
        if (session != null) {
            reqBuilder.header("Cookie", session.cookie)
            buildAuthHeader(session.cookie)?.let { reqBuilder.header("Authorization", it) }
        }
        val html = runCatching {
            http.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use ""
                resp.body?.string().orEmpty()
            }
        }.getOrDefault("")

        CONFIG_STS.find(html)?.groupValues?.get(1)?.toIntOrNull()?.let { sts ->
            cachedSignatureTimestamp = sts
            return@withContext sts
        }

        // Fallback: read `signatureTimestamp` directly from the player JS bundle referenced in HTML
        val jsPath = CONFIG_JS_URL.find(html)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
            ?: return@withContext null
        val jsUrl = if (jsPath.startsWith("http")) jsPath else "$MUSIC_ORIGIN$jsPath"
        val jsBody = runCatching {
            http.newCall(
                Request.Builder()
                    .url(jsUrl)
                    .header("User-Agent", WEB_USER_AGENT)
                    .build()
            ).execute().use { resp ->
                if (!resp.isSuccessful) return@use ""
                resp.body?.string().orEmpty()
            }
        }.getOrDefault("")

        JS_STS.find(jsBody)?.groupValues?.get(1)?.toIntOrNull()?.also { sts ->
            cachedSignatureTimestamp = sts
        }
    }

    fun newPlaybackCpn(): String = randomCpn()

    /**
     * Requests `playbackTracking` URLs (`videostatsPlaybackUrl`, `videostatsWatchtimeUrl`,
     * `atrUrl`) from YouTube Music's `WEB_REMIX` `/player` endpoint, matching BitChord's
     * exact `playbackContext.contentPlaybackContext` + `signatureTimestamp` payload.
     */
    suspend fun fetchPlaybackTracking(videoId: String): PlaybackTrackingData? = withContext(Dispatchers.IO) {
        if (!isSignedIn || videoId.isBlank()) return@withContext null
        val sts = getSignatureTimestamp()
        val playerResp = runCatching {
            postMusic("player", useAuth = true) {
                put("videoId", videoId)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
                putJsonObject("playbackContext") {
                    putJsonObject("contentPlaybackContext") {
                        put("html5Preference", "HTML5_PREF_WANTS")
                        put("referer", "$MUSIC_ORIGIN/watch?v=$videoId")
                        if (sts != null) {
                            put("signatureTimestamp", sts)
                        }
                    }
                }
            }
        }.onFailure { err ->
            AppLogger.w(TAG, "fetchPlaybackTracking failed for $videoId: ${err.message}")
        }.getOrNull() ?: return@withContext null

        val tracking = playerResp["playbackTracking"]?.jsonObject ?: return@withContext null
        val playbackUrl = tracking["videostatsPlaybackUrl"]?.jsonObject
            ?.get("baseUrl")?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }
            ?: return@withContext null
        val watchtimeUrl = tracking["videostatsWatchtimeUrl"]?.jsonObject
            ?.get("baseUrl")?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }
        val atrObj = tracking["atrUrl"]?.jsonObject
        val atrUrl = atrObj?.get("baseUrl")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val atrDelay = atrObj?.get("elapsedMediaTimeSeconds")?.jsonPrimitive?.contentOrNull
            ?.toLongOrNull()?.coerceIn(2L, 30L) ?: 5L

        PlaybackTrackingData(
            playbackUrl = playbackUrl,
            watchtimeUrl = watchtimeUrl,
            atrUrl = atrUrl,
            atrDelaySeconds = atrDelay
        )
    }

    /** Step 1 of 3: registers the track play in YouTube Music Listening History. */
    suspend fun pingPlaybackStart(baseUrl: String, cpn: String): Int =
        pingStats(baseUrl, cpn) {}

    /** Step 2 of 3: confirms the play actually progressed past initial playback start. */
    suspend fun pingAtr(baseUrl: String, cpn: String): Int = withContext(Dispatchers.IO) {
        val session = sessionStore.current?.takeIf { it.isSignedIn } ?: return@withContext -1
        val url = baseUrl.toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("cpn", cpn)
            ?.build()
            ?: return@withContext -1
        val reqBuilder = Request.Builder().url(url).get()
        applyStatsHeaders(reqBuilder, session)
        runCatching {
            http.newCall(reqBuilder.build()).execute().use { it.code }
        }.getOrDefault(-1)
    }

    /** Step 3 of 3: reports watched seconds periodically and with `final=1` when ending/switching. */
    suspend fun pingWatchtime(
        baseUrl: String,
        cpn: String,
        seconds: Long,
        final: Boolean = false
    ): Int = pingStats(baseUrl, cpn) {
        addQueryParameter("st", "0")
        addQueryParameter("et", seconds.toString())
        addQueryParameter("cmt", seconds.toString())
        addQueryParameter("state", if (final) "paused" else "playing")
        if (final) addQueryParameter("final", "1")
    }

    private suspend fun pingStats(
        baseUrl: String,
        cpn: String,
        extras: okhttp3.HttpUrl.Builder.() -> Unit
    ): Int = withContext(Dispatchers.IO) {
        val session = sessionStore.current?.takeIf { it.isSignedIn } ?: return@withContext -1
        val clientVersion = session.clientVersion ?: DEFAULT_WEB_REMIX_VERSION
        val locale = Locale.getDefault()
        val hl = locale.language.ifBlank { "en" }
        val cr = locale.country.ifBlank { "US" }
        val urlBuilder = baseUrl.toHttpUrlOrNull()?.newBuilder() ?: return@withContext -1
        urlBuilder
            .addQueryParameter("ver", "2")
            .addQueryParameter("c", "WEB_REMIX")
            .addQueryParameter("cver", clientVersion)
            .addQueryParameter("cpn", cpn)
            .addQueryParameter("cplayer", "UNIPLAYER")
            .addQueryParameter("cbr", "Chrome")
            .addQueryParameter("cbrver", "141.0.0.0")
            .addQueryParameter("cos", "Windows")
            .addQueryParameter("cosver", "10.0")
            .addQueryParameter("hl", hl)
            .addQueryParameter("cr", cr)
        urlBuilder.extras()

        val reqBuilder = Request.Builder().url(urlBuilder.build()).get()
        applyStatsHeaders(reqBuilder, session)
        runCatching {
            http.newCall(reqBuilder.build()).execute().use { it.code }
        }.getOrDefault(-1)
    }

    private fun applyStatsHeaders(reqBuilder: Request.Builder, session: YtMusicSession) {
        reqBuilder
            .header("X-Origin", MUSIC_ORIGIN)
            .header("Origin", MUSIC_ORIGIN)
            .header("Referer", "$MUSIC_ORIGIN/")
            .header("User-Agent", WEB_USER_AGENT)
            .header("Cookie", session.cookie)
            .header("X-Goog-AuthUser", session.authUser)
        session.visitorData?.takeIf { it.isNotBlank() }?.let {
            reqBuilder.header("X-Goog-Visitor-Id", it)
        }
        val pageId = session.pageId?.takeIf {
            it.isNotBlank() && delegationRejectedForCookie != session.cookie
        }
        if (pageId != null) {
            reqBuilder.header("X-Goog-PageId", pageId)
        }
        buildAuthHeader(session.cookie)?.let { reqBuilder.header("Authorization", it) }
    }

    /** Backwards-compatible helper used for single-shot reporting when needed. */
    suspend fun reportPlaybackHistory(videoId: String) {
        val tracking = fetchPlaybackTracking(videoId) ?: return
        val cpn = newPlaybackCpn()
        val code = pingPlaybackStart(tracking.playbackUrl, cpn)
        AppLogger.d(TAG, "Reported YT Music playback start for $videoId (HTTP $code)")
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
                // Immediately disable delegation before retrying so concurrent calls and
                // future cold starts never trigger HTTP 500 again.
                delegationRejectedForCookie = session.cookie
                sessionStore.clearDelegatedPageId()
                AppLogger.i(TAG, "Switched YT Music session to direct auth after HTTP ${e.code} on $endpoint")
                executePostMusic(
                    endpoint = endpoint,
                    queryParams = queryParams,
                    session = session,
                    includeDelegatedPage = false,
                    buildBody = buildBody
                )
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
                    val isAutoRecoverableDelegation =
                        includeDelegatedPage && (response.code == 500 || response.code == 400)
                    if (isAutoRecoverableDelegation) {
                        AppLogger.d(TAG, "InnerTube $endpoint HTTP ${response.code} with pageId (switching to direct auth)")
                    } else {
                        AppLogger.e(TAG, "InnerTube $endpoint HTTP ${response.code}: ${raw.take(180)}")
                    }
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

    private fun buildAuthHeader(cookie: String, origin: String = MUSIC_ORIGIN): String? {
        val timestamp = System.currentTimeMillis() / 1000L
        val parts = mutableListOf<String>()
        val sapisid = YtMusicSession.extractCookieValue(cookie, "SAPISID")
        val p1 = YtMusicSession.extractCookieValue(cookie, "__Secure-1PAPISID")
        val p3 = YtMusicSession.extractCookieValue(cookie, "__Secure-3PAPISID")

        val mainSapisid = sapisid ?: p3 ?: p1 ?: return null
        parts.add("SAPISIDHASH ${timestamp}_${sha1Hex("$timestamp $mainSapisid $origin")}")
        if (p1 != null) {
            parts.add("SAPISID1PHASH ${timestamp}_${sha1Hex("$timestamp $p1 $origin")}")
        }
        if (p3 != null) {
            parts.add("SAPISID3PHASH ${timestamp}_${sha1Hex("$timestamp $p3 $origin")}")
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
        private const val YOUTUBE_ORIGIN = "https://www.youtube.com"
        private const val CLIENT_COOLDOWN_MS = 15L * 60 * 1000
        private const val DEFAULT_WEB_REMIX_VERSION = "1.20260707.12.00"
        private const val WEB_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"
        private const val TV_USER_AGENT =
            "Mozilla/5.0(SMART-TV; Linux; Tizen 4.0.0.2) AppleWebkit/605.1.15 " +
                "(KHTML, like Gecko) SamsungBrowser/9.2 TV Safari/605.1.15"
        private const val VISIONOS_USER_AGENT =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 " +
                "(KHTML, like Gecko) Version/18.0 Safari/605.1.15"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private val CONFIG_LOGGED_IN = Regex(""""LOGGED_IN"\s*:\s*(true|false)""")
        private val CONFIG_DATASYNC_ID = Regex(""""DATASYNC_ID"\s*:\s*"([^"]+)"""")
        private val CONFIG_PAGE_ID = Regex(""""DELEGATED_SESSION_ID"\s*:\s*"([^"]+)"""")
        private val CONFIG_SESSION_INDEX = Regex(""""SESSION_INDEX"\s*:\s*"?(\d+)""")
        private val CONFIG_VISITOR_DATA = Regex(""""VISITOR_DATA"\s*:\s*"([^"]+)"""")
        private val CONFIG_CLIENT_VERSION = Regex(""""INNERTUBE_CLIENT_VERSION"\s*:\s*"([^"]+)"""")
        private val CONFIG_STS = Regex(""""STS"\s*:\s*(\d+)""")
        private val CONFIG_JS_URL = Regex(""""jsUrl"\s*:\s*"([^"]+\.js)"""")
        private val JS_STS = Regex("""signatureTimestamp\s*:\s*(\d+)""")

        private val AUDIO_PLAYER_CLIENTS = listOf(
            // 1. VisionOS Safari (fastest direct stream + HLS without PO token / bot-check)
            AudioPlayerProfile(
                profileId = "VISIONOS",
                clientName = "VISIONOS",
                clientVersion = "0.1",
                clientIdHeader = "101",
                userAgent = VISIONOS_USER_AGENT,
                deviceMake = "Apple",
                osName = "visionOS",
                osVersion = "1.0"
            ),
            // 2. ANDROID_VR 1.65.10 (BitChord/Metrolist 2026 version, isolated from WEB_REMIX cookies)
            AudioPlayerProfile(
                profileId = "ANDROID_VR",
                clientName = "ANDROID_VR",
                clientVersion = "1.65.10",
                clientIdHeader = "28",
                userAgent = "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                deviceMake = "Oculus",
                deviceModel = "Quest 3",
                osName = "Android",
                osVersion = "12L",
                androidSdkVersion = 32
            ),
            // 3. iOS 21.29.1 (BitChord 2026 version, exact iOS User-Agent preserved by OkHttpDataSource)
            AudioPlayerProfile(
                profileId = "IOS",
                clientName = "IOS",
                clientVersion = "21.29.1",
                clientIdHeader = "5",
                userAgent = "com.google.ios.youtube/21.29.1 (iPhone16,2; U; CPU iOS 18_5 like Mac OS X;)",
                deviceMake = "Apple",
                deviceModel = "iPhone16,2",
                osName = "iPhone",
                osVersion = "18.5.22F76"
            ),
            // 4. Authenticated TVHTML5 (BitChord 2026 Samsung SmartTV UA + real user cookie)
            AudioPlayerProfile(
                profileId = "TVHTML5_AUTH",
                clientName = "TVHTML5",
                clientVersion = "7.20260707.07.00",
                clientIdHeader = "7",
                userAgent = TV_USER_AGENT,
                supportsCookieAuth = true,
                requiresAuth = true
            ),
            // 5. Legacy ANDROID_VR 1.43 (Quest 3 Cronet UA)
            AudioPlayerProfile(
                profileId = "ANDROID_VR_143",
                clientName = "ANDROID_VR",
                clientVersion = "1.43.32",
                clientIdHeader = "28",
                userAgent = "com.google.android.apps.youtube.vr.oculus/1.43.32 (Linux; U; Android 12; en_US; Quest 3; Build/SQ3A.220605.009.A1; Cronet/107.0.5284.2)",
                deviceMake = "Oculus",
                deviceModel = "Quest 3",
                osName = "Android",
                osVersion = "12",
                androidSdkVersion = 32
            ),
            // 6. Authenticated Web Embedded Player
            AudioPlayerProfile(
                profileId = "WEB_EMBEDDED_AUTH",
                clientName = "WEB_EMBEDDED_PLAYER",
                clientVersion = "1.20260707.01.00",
                clientIdHeader = "56",
                userAgent = WEB_USER_AGENT,
                isEmbedded = true,
                supportsCookieAuth = true,
                requiresAuth = true
            ),
            // 7. Android Testsuite fallback
            AudioPlayerProfile(
                profileId = "ANDROID_TESTSUITE",
                clientName = "ANDROID_TESTSUITE",
                clientVersion = "1.9",
                clientIdHeader = "30",
                userAgent = "com.google.android.youtube/1.9 (Linux; U; Android 11) gzip",
                osName = "Android",
                osVersion = "11",
                androidSdkVersion = 30
            )
        )
    }
}
