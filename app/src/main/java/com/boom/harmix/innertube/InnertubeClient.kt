package com.boom.harmix.innertube

import android.util.Log
import com.boom.harmix.core.NetworkMonitor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pure Kotlin YouTube Music InnerTube (`WEB_REMIX`) API client.
 *
 * Works both anonymously (for Artist pages, exact artist search, track links,
 * and lyrics) and authenticated via YouTube Music WebView cookies signed with
 * `SAPISIDHASH` (unlocking real YT Music Liked Songs `VLLM`, saved playlists,
 * subscribed artists, and `FEmusic_mixed_for_you`).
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

    val isSignedIn: Boolean
        get() = sessionStore.current?.isSignedIn == true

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
            Log.w(TAG, "music.youtube.com served signed-out shell")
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

    private suspend fun postMusic(
        endpoint: String,
        queryParams: String? = null,
        useAuth: Boolean = true,
        buildBody: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit
    ): JsonObject = withContext(Dispatchers.IO) {
        networkMonitor.requireOnline()
        val session = if (useAuth) sessionStore.current?.takeIf { it.isSignedIn } else null
        try {
            executePostMusic(
                endpoint = endpoint,
                queryParams = queryParams,
                session = session,
                includeDelegatedPage = true,
                buildBody = buildBody
            )
        } catch (e: InnerTubeHttpException) {
            // If Google returns 500/400 when a delegated pageId was attached, retry cleanly without page scoping.
            if (session != null && !session.pageId.isNullOrBlank() && (e.code == 500 || e.code == 400)) {
                Log.w(TAG, "InnerTube $endpoint HTTP ${e.code} with pageId; retrying without delegation")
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
        // Only send onBehalfOfUser / X-Goog-PageId when a real Brand Account DELEGATED_SESSION_ID exists.
        // Passing a personal account's DATASYNC_ID in onBehalfOfUser causes YouTube InnerTube HTTP 500 backendError.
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
                // Don't waste retries on HTTP status responses
                throw e
            } catch (e: SocketTimeoutException) {
                throw e
            } catch (e: IOException) {
                Log.d(TAG, "InnerTube retry after IOException: ${e.message}")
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
    }
}
