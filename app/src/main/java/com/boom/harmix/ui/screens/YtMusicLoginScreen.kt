package com.boom.harmix.ui.screens

import android.annotation.SuppressLint
import android.net.Uri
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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.boom.harmix.diagnostics.AppLogger
import com.boom.harmix.innertube.InnertubeClient
import com.boom.harmix.innertube.YtMusicSession
import com.boom.harmix.ui.theme.Charcoal
import com.boom.harmix.ui.theme.GlassFloatingBarBrush
import com.boom.harmix.ui.theme.GlassSpecularBorder
import com.boom.harmix.ui.theme.Ivory
import com.boom.harmix.ui.theme.PureBlack
import com.boom.harmix.ui.theme.SoftGrey
import org.json.JSONObject

private const val YTM_LOGIN_BASE_URL =
    "https://accounts.google.com/ServiceLogin" +
        "?ltmpl=music&service=youtube&prompt=select_account" +
        "&continue=https%3A%2F%2Fmusic.youtube.com%2F"

/**
 * In-app YouTube Music sign-in screen.
 *
 * Includes safe auto-redirect (Fix A): if Google lands on an account-manager /
 * security-checkup interstitial *after* valid YouTube Music session cookies already
 * exist, we bounce straight to `music.youtube.com` once automatically, and also
 * provide a top-bar "YT Music" button + history-aware Back navigation.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YtMusicLoginScreen(
    expectedEmail: String? = null,
    clearCookiesOnStart: Boolean = false,
    onCaptured: (YtMusicSession) -> Unit,
    onBack: () -> Unit
) {
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var isOnMusicSignedIn by remember { mutableStateOf(false) }
    var isCapturing by remember { mutableStateOf(false) }
    var autoRedirectCount by remember { mutableIntStateOf(0) }
    var statusText by remember(expectedEmail) {
        mutableStateOf(
            if (!expectedEmail.isNullOrBlank()) {
                "Sign in with $expectedEmail for YouTube Music"
            } else {
                "Sign in to your Google account for YouTube Music"
            }
        )
    }

    BackHandler {
        val wv = webViewRef
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
        } else {
            onBack()
        }
    }

    val loginUrl = remember(expectedEmail) {
        if (!expectedEmail.isNullOrBlank()) {
            "$YTM_LOGIN_BASE_URL&Email=${Uri.encode(expectedEmail)}"
        } else {
            YTM_LOGIN_BASE_URL
        }
    }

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
                AppLogger.i("YtMusicLogin", "Captured YouTube Music session")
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
                Column(modifier = Modifier.weight(1f).padding(start = 4.dp, end = 8.dp)) {
                    Text(
                        text = "Connect YouTube Music",
                        color = Ivory,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = statusText,
                        color = SoftGrey,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                OutlinedButton(
                    onClick = {
                        webViewRef?.loadUrl("${InnertubeClient.MUSIC_ORIGIN}/")
                    },
                    border = BorderStroke(1.dp, GlassSpecularBorder),
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier
                        .height(34.dp)
                        .testTag("ytm_login_open_music_button")
                ) {
                    Text(
                        text = "YT Music",
                        color = Ivory,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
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
                    if (clearCookiesOnStart) {
                        AppLogger.i("YtMusicLogin", "Clearing WebView cookies for account switch")
                        cookieManager.removeAllCookies(null)
                        cookieManager.flush()
                    }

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
                                if (url.isNullOrBlank()) return

                                if (url.startsWith(InnertubeClient.MUSIC_ORIGIN)) {
                                    probeSignedInState(view)
                                    return
                                }

                                // Safe Fix (A): if Google drops the user onto Account Manager /
                                // post-login interstitial even though valid YouTube Music session
                                // cookies already exist, redirect once straight to music.youtube.com.
                                val isAccountInterstitial =
                                    url.contains("myaccount.google.com", ignoreCase = true) ||
                                        url.contains("ManageAccount", ignoreCase = true) ||
                                        url.contains("gds.google.com/web/chip", ignoreCase = true)
                                if (isAccountInterstitial && autoRedirectCount < 1) {
                                    val musicCookie = runCatching {
                                        CookieManager.getInstance().getCookie(InnertubeClient.MUSIC_ORIGIN)
                                    }.getOrNull().orEmpty()
                                    if (YtMusicSession.extractSapisid(musicCookie) != null) {
                                        autoRedirectCount += 1
                                        statusText = "Redirecting to YouTube Music..."
                                        AppLogger.i("YtMusicLogin", "Auto-redirecting from $url to YouTube Music")
                                        view?.loadUrl("${InnertubeClient.MUSIC_ORIGIN}/")
                                    }
                                }
                            }
                        }
                        webViewRef = this
                        loadUrl(loginUrl)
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
                        text = "2-way sync Liked Music, playlists & artists",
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
    return runCatching {
        JSONObject("{\"v\":$raw}").getString("v")
    }.getOrDefault(raw.trim('"'))
}
