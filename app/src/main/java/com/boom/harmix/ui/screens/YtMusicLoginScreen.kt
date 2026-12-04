package com.boom.harmix.ui.screens

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.boom.harmix.innertube.InnertubeClient
import com.boom.harmix.innertube.YtMusicSession
import com.boom.harmix.ui.theme.Charcoal
import com.boom.harmix.ui.theme.GlassFloatingBarBrush
import com.boom.harmix.ui.theme.GlassSpecularBorder
import com.boom.harmix.ui.theme.Ivory
import com.boom.harmix.ui.theme.PureBlack
import com.boom.harmix.ui.theme.SoftGrey
import org.json.JSONObject

private const val YTM_LOGIN_URL =
    "https://accounts.google.com/ServiceLogin" +
        "?ltmpl=music&service=youtube&prompt=select_account" +
        "&continue=https%3A%2F%2Fmusic.youtube.com%2F"

/**
 * In-app YouTube Music sign-in screen modeled after BitChord's WebSession flow.
 *
 * Loads the real Google sign-in page redirecting to `music.youtube.com`, reads
 * `window.ytcfg` + session cookies once signed in, and lets the user confirm
 * (giving multi-channel / brand accounts time to switch profiles before saving).
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YtMusicLoginScreen(
    onCaptured: (YtMusicSession) -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var isOnMusicSignedIn by remember { mutableStateOf(false) }
    var isCapturing by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("Sign in to your Google account for YouTube Music") }

    fun probeSignedInState(view: WebView?) {
        view ?: return
        val js = """
            (function() {
                try {
                    var cfg = window.ytcfg;
                    if (!cfg || typeof cfg.get !== 'function') return JSON.stringify({loggedIn:false});
                    return JSON.stringify({
                        loggedIn: !!cfg.get('LOGGED_IN'),
                        dataSyncId: cfg.get('DATASYNC_ID') || null,
                        pageId: cfg.get('DELEGATED_SESSION_ID') || null,
                        authUser: String(cfg.get('SESSION_INDEX') || '0'),
                        visitorData: cfg.get('VISITOR_DATA') || null,
                        clientVersion: cfg.get('INNERTUBE_CLIENT_VERSION') || null
                    });
                } catch (e) {
                    return JSON.stringify({loggedIn:false});
                }
            })();
        """.trimIndent()
        view.evaluateJavascript(js) { raw ->
            val decoded = decodeJsStringResult(raw)
            val obj = runCatching { JSONObject(decoded) }.getOrNull()
            val loggedIn = obj?.optBoolean("loggedIn", false) == true
            val cookie = runCatching {
                CookieManager.getInstance().getCookie(InnertubeClient.MUSIC_ORIGIN)
            }.getOrNull().orEmpty()
            val hasSapisid = YtMusicSession.extractSapisid(cookie) != null
            isOnMusicSignedIn = loggedIn && hasSapisid
            if (isOnMusicSignedIn) {
                statusText = "YouTube Music ready! Tap Connect below (or switch channel first)."
            }
        }
    }

    fun captureCurrentSession() {
        val view = webViewRef ?: return
        isCapturing = true
        val js = """
            (function() {
                try {
                    var cfg = window.ytcfg;
                    return JSON.stringify({
                        loggedIn: !!(cfg && cfg.get && cfg.get('LOGGED_IN')),
                        dataSyncId: (cfg && cfg.get && cfg.get('DATASYNC_ID')) || null,
                        pageId: (cfg && cfg.get && cfg.get('DELEGATED_SESSION_ID')) || null,
                        authUser: String((cfg && cfg.get && cfg.get('SESSION_INDEX')) || '0'),
                        visitorData: (cfg && cfg.get && cfg.get('VISITOR_DATA')) || null,
                        clientVersion: (cfg && cfg.get && cfg.get('INNERTUBE_CLIENT_VERSION')) || null
                    });
                } catch (e) {
                    return JSON.stringify({loggedIn:false});
                }
            })();
        """.trimIndent()
        view.evaluateJavascript(js) { raw ->
            val decoded = decodeJsStringResult(raw)
            val obj = runCatching { JSONObject(decoded) }.getOrNull()
            val cookie = runCatching {
                CookieManager.getInstance().getCookie(InnertubeClient.MUSIC_ORIGIN)
            }.getOrNull().orEmpty()

            if (cookie.isNotBlank() && YtMusicSession.extractSapisid(cookie) != null) {
                val rawSyncId = obj?.optString("dataSyncId").orEmpty().ifBlank { null }
                val pageId = obj?.optString("pageId").orEmpty().ifBlank { null }
                val session = YtMusicSession(
                    cookie = cookie,
                    visitorData = obj?.optString("visitorData").orEmpty().ifBlank { null },
                    dataSyncId = pageId ?: rawSyncId?.substringBefore("||")?.ifBlank { null },
                    pageId = pageId,
                    authUser = obj?.optString("authUser", "0").orEmpty().ifBlank { "0" },
                    clientVersion = obj?.optString("clientVersion").orEmpty().ifBlank { null }
                )
                onCaptured(session)
            } else {
                isCapturing = false
                statusText = "Couldn't read session yet — please finish signing in first."
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(PureBlack)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Charcoal)
                    .statusBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("ytm_login_back_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = Ivory
                    )
                }
                Column(modifier = Modifier.weight(1f).padding(start = 4.dp, end = 12.dp)) {
                    Text(
                        text = "Connect YouTube Music",
                        color = Ivory,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = statusText,
                        color = SoftGrey,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1
                    )
                }
            }

            if (loadProgress in 1..99) {
                LinearProgressIndicator(
                    progress = { loadProgress / 100f },
                    color = Ivory,
                    trackColor = Charcoal,
                    modifier = Modifier.fillMaxWidth().height(2.dp)
                )
            }

            AndroidView(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                factory = { context ->
                    val cookieManager = CookieManager.getInstance()
                    cookieManager.setAcceptCookie(true)
                    // Clear stale WebView cookies so switching accounts works cleanly
                    cookieManager.removeAllCookies(null)
                    cookieManager.flush()

                    WebView(context).apply {
                        cookieManager.setAcceptThirdPartyCookies(this, true)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.databaseEnabled = true
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                loadProgress = newProgress
                            }
                        }
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                if (url != null && url.startsWith(InnertubeClient.MUSIC_ORIGIN)) {
                                    probeSignedInState(view)
                                }
                            }
                        }
                        webViewRef = this
                        loadUrl(YTM_LOGIN_URL)
                    }
                }
            )
        }

        // Floating glass confirm bar once music.youtube.com loads signed in
        AnimatedVisibility(
            visible = isOnMusicSignedIn,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            val shape = RoundedCornerShape(24.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(GlassFloatingBarBrush)
                    .border(BorderStroke(1.dp, GlassSpecularBorder), shape)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = Ivory,
                    modifier = Modifier.size(22.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Signed in to YouTube Music",
                        color = Ivory,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.5.sp
                    )
                    Text(
                        text = "Sync Liked Music, saved playlists & mixes",
                        color = SoftGrey,
                        fontSize = 11.5.sp
                    )
                }
                Button(
                    onClick = { if (!isCapturing) captureCurrentSession() },
                    enabled = !isCapturing,
                    colors = ButtonDefaults.buttonColors(containerColor = Ivory, contentColor = PureBlack),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.testTag("ytm_login_confirm_button")
                ) {
                    if (isCapturing) {
                        CircularProgressIndicator(
                            color = PureBlack,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp)
                        )
                    } else {
                        Text("Connect", fontWeight = FontWeight.Black, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

private fun decodeJsStringResult(raw: String?): String {
    if (raw.isNullOrBlank() || raw == "null") return "{}"
    // WebView evaluateJavascript wraps returned strings in double-quotes with JSON escapes.
    return runCatching {
        JSONObject("{\"v\":$raw}").getString("v")
    }.getOrDefault(raw.trim('"'))
}
