@file:OptIn(UnstableApi::class)

package com.boom.harmix.playback

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.glance.appwidget.updateAll
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.boom.harmix.core.NetworkMonitor
import com.boom.harmix.core.OfflineException
import com.boom.harmix.diagnostics.AppLogger
import com.boom.harmix.extractor.AudioStreamResult
import com.boom.harmix.extractor.YtDlpRepository
import com.boom.harmix.innertube.extractVideoIdFromUrl
import com.boom.harmix.widget.NowPlayingWidget
import com.boom.harmix.widget.NowPlayingWidgetState
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/**
 * Playback is resolved lazily. Media items keep a `harmix://` placeholder URI and the
 * real audio stream is extracted by [ResolvingDataSource] the moment ExoPlayer starts
 * loading that item — so queueing a 200 song playlist is instant instead of extracting
 * 200 times up front. The next track is pre-resolved in the background.
 *
 * Uses [OkHttpDataSource] WITHOUT a factory-level User-Agent override so per-stream
 * headers (User-Agent, Cookie, Origin, Referer) from InnerTube/yt-dlp are sent verbatim
 * to googlevideo.com without causing HTTP 403 mismatches.
 *
 * Also taps decoded PCM audio via [TeeAudioProcessor] into [AudioSpectrumAnalyzer] so
 * the Now Playing visualizer reacts to the real audio stream with zero mic permissions.
 */
@AndroidEntryPoint
class HarmixPlaybackService : MediaLibraryService() {

    @Inject
    lateinit var ytDlpRepository: YtDlpRepository

    @Inject
    lateinit var audioSpectrumAnalyzer: AudioSpectrumAnalyzer

    @Inject
    lateinit var audioCacheManager: AudioCacheManager

    @Inject
    lateinit var playbackHistoryTracker: PlaybackHistoryTracker

    @Inject
    lateinit var networkMonitor: NetworkMonitor

    private lateinit var player: ExoPlayer
    private var librarySession: MediaLibrarySession? = null
    private var widgetUpdateJob: Job? = null
    private var historyTrackerJob: Job? = null
    private var recoveryGuardJob: Job? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // Tracks which client resolved each source and retry attempts for automatic 403 recovery
    private val resolvedClientBySource = ConcurrentHashMap<String, String>()
    private val retryAttemptsByMediaId = ConcurrentHashMap<String, Int>()

    @Volatile
    private var activeHlsHeaders: Map<String, String> = emptyMap()

    // Keeps the MediaSession foreground notification alive across brief automatic error recovery
    // so Android 12–15 never drops foreground mode and blocks restart in the background.
    @Volatile
    private var isRecoveringPlayback: Boolean = false

    private data class StreamRefreshTag(val source: String, val clientName: String)

    override fun onCreate() {
        super.onCreate()

        // Share OkHttp transport with an interceptor that ONLY supplies a fallback User-Agent
        // when the request does not already have one (e.g., child HLS segments).
        val streamHttpClient = OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val original = chain.request()
                val builder = original.newBuilder()
                if (original.header("User-Agent").isNullOrBlank()) {
                    val hlsUa = activeHlsHeaders["User-Agent"]
                    builder.header("User-Agent", hlsUa ?: FALLBACK_USER_AGENT)
                }
                if (original.url.toString().contains("googlevideo.com")) {
                    activeHlsHeaders.forEach { (key, value) ->
                        if (!key.equals("User-Agent", ignoreCase = true) && original.header(key) == null) {
                            builder.header(key, value)
                        }
                    }
                }
                chain.proceed(builder.build())
            }
            .build()

        // CRITICAL: Do NOT call .setUserAgent(...) on OkHttpDataSource.Factory because Media3
        // overwrites dataSpec.httpRequestHeaders["User-Agent"] when factory userAgent != null.
        val okHttpFactory = OkHttpDataSource.Factory(streamHttpClient)
        val chunkedFactory = ChunkedDataSource.Factory(
            upstream = okHttpFactory,
            onHttpErrorRefresh = { failedSpec, responseCode ->
                refreshBlockedStream(failedSpec, responseCode)
            }
        )

        val resolvingFactory = ResolvingDataSource.Factory(
            DefaultDataSource.Factory(this, chunkedFactory),
            ResolvingDataSource.Resolver { dataSpec -> resolve(dataSpec) }
        )
        // Cache sits OUTSIDE ResolvingDataSource so cache hits play straight from disk
        // with zero InnerTube calls when "Cache Songs" is enabled in Settings.
        val mediaDataSourceFactory = audioCacheManager.wrapDataSourceFactory(resolvingFactory)

        // Start playing quickly (~0.6s buffered) and buffer up to 6 minutes ahead (~5–6 MB)
        // over the initial warm HTTP/2 connection so entire typical songs finish downloading
        // up front: prevents mid-song 403s AND guarantees 100% full-song on-disk caching.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 30_000,
                /* maxBufferMs = */ 360_000,
                /* bufferForPlaybackMs = */ 600,
                /* bufferForPlaybackAfterRebufferMs = */ 1_200
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        // Tap real decoded PCM audio into AudioSpectrumAnalyzer without needing RECORD_AUDIO
        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(arrayOf(TeeAudioProcessor(audioSpectrumAnalyzer)))
                    .build()
            }
        }

        player = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(mediaDataSourceFactory))
            .setLoadControl(loadControl)
            .setAudioAttributes(AudioAttributes.DEFAULT, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .build()

        // Music player only: disable video track decoding even if a muxed fallback is ever played
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, true)
            .build()

        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    endRecoveryWindow()
                    player.currentMediaItem?.mediaId?.let { retryAttemptsByMediaId.remove(it) }
                    startHistoryTrackingLoop()
                } else {
                    stopHistoryTrackingLoop()
                    audioCacheManager.refreshUsage()
                }
                audioSpectrumAnalyzer.onPlaybackActiveChanged(isPlaying)
                requestWidgetUpdate()
            }

            override fun onMediaMetadataChanged(mediaMetadata: androidx.media3.common.MediaMetadata) {
                requestWidgetUpdate()
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                playbackHistoryTracker.onTrackEndedOrSwitched()
                if (player.isPlaying) {
                    startHistoryTrackingLoop()
                }
                audioCacheManager.refreshUsage()
                prefetchUpcoming()
                requestWidgetUpdate()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    endRecoveryWindow()
                    player.currentMediaItem?.mediaId?.let { retryAttemptsByMediaId.remove(it) }
                }
                if (playbackState == Player.STATE_ENDED) {
                    endRecoveryWindow()
                    val durSec = (player.duration / 1000L).coerceAtLeast(0L)
                    playbackHistoryTracker.onTrackEndedOrSwitched(durSec)
                    stopHistoryTrackingLoop()
                    audioCacheManager.refreshUsage()
                }
                if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
                    audioSpectrumAnalyzer.onPlaybackActiveChanged(false)
                }
                requestWidgetUpdate()
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.e(TAG, "Playback error", error)
                AppLogger.e(
                    TAG,
                    "ExoPlayer error (${error.errorCodeName}): ${error.cause?.message ?: error.message}",
                    error
                )
                stopHistoryTrackingLoop()
                audioSpectrumAnalyzer.onPlaybackActiveChanged(false)
                handlePlaybackError(error)
            }
        })

        librarySession = MediaLibrarySession.Builder(this, player, HarmixLibrarySessionCallback())
            .build()
        requestWidgetUpdate()
    }

    private fun beginRecoveryWindow() {
        isRecoveringPlayback = true
        recoveryGuardJob?.cancel()
        recoveryGuardJob = serviceScope.launch {
            delay(RECOVERY_GUARD_TIMEOUT_MS)
            isRecoveringPlayback = false
        }
    }

    private fun endRecoveryWindow() {
        isRecoveringPlayback = false
        recoveryGuardJob?.cancel()
        recoveryGuardJob = null
    }

    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        val keepForeground = startInForegroundRequired || isRecoveringPlayback
        try {
            super.onUpdateNotification(session, keepForeground)
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e is ForegroundServiceStartNotAllowedException
            ) {
                AppLogger.w(TAG, "Background FGS start blocked by OS; keeping media notification non-foreground")
                runCatching { super.onUpdateNotification(session, false) }
            } else {
                throw e
            }
        }
    }

    private fun handlePlaybackError(error: PlaybackException) {
        val currentItem = player.currentMediaItem
        val currentIndex = player.currentMediaItemIndex
        val resumePositionMs = player.currentPosition.coerceAtLeast(0L)
        val mediaId = currentItem?.mediaId.orEmpty()
        val source = extractSourceFromMediaItem(currentItem) ?: mediaId

        // Offline / firewall / DNS timeout: NEVER evict disk cache, NEVER demote healthy clients,
        // and NEVER cascade timeouts across every uncached track in the queue.
        if (isNetworkOrOfflineError(error)) {
            AppLogger.w(TAG, "Offline/network error for $mediaId — preserving cache")
            if (audioCacheManager.cacheEnabled.value && currentIndex != androidx.media3.common.C.INDEX_UNSET) {
                val nextCachedIndex = findNextCachedQueueIndex(currentIndex + 1)
                if (nextCachedIndex != null) {
                    AppLogger.i(TAG, "Offline mode: jumping to next cached track at index $nextCachedIndex")
                    beginRecoveryWindow()
                    player.seekTo(nextCachedIndex, 0L)
                    player.prepare()
                    player.play()
                    return
                }
            }
            endRecoveryWindow()
            player.pause()
            return
        }

        val httpError = findHttpStatusCause(error)
        val isHttpBlocked = httpError != null && (httpError.responseCode == 403 || httpError.responseCode == 410)
        val failedClient = resolvedClientBySource[source]

        if (source.isNotBlank() && (isHttpBlocked || failedClient != null)) {
            ytDlpRepository.reportPlaybackStreamFailed(source, if (isHttpBlocked) failedClient else null)
        }

        val attempt = (retryAttemptsByMediaId[mediaId] ?: 0) + 1
        if (mediaId.isNotBlank() && currentIndex != androidx.media3.common.C.INDEX_UNSET) {
            retryAttemptsByMediaId[mediaId] = attempt

            // Attempt 1: Evict partial/corrupt cached entry, then retry with the next healthy client
            // while keeping foreground notification alive and preserving playback position.
            if (attempt == 1 && currentItem?.localConfiguration?.mimeType != MimeTypes.APPLICATION_M3U8) {
                beginRecoveryWindow()
                AppLogger.i(TAG, "Retrying $mediaId with next audio client after ${error.errorCodeName}")
                serviceScope.launch {
                    if (source.isNotBlank()) {
                        audioCacheManager.evictTrackNow(source)
                    }
                    if (player.currentMediaItemIndex == currentIndex &&
                        player.currentMediaItem?.mediaId == mediaId
                    ) {
                        player.prepare()
                        if (resumePositionMs > 2_000L) {
                            player.seekTo(currentIndex, resumePositionMs)
                        }
                        player.play()
                    } else {
                        endRecoveryWindow()
                    }
                }
                return
            }

            // Attempt 2: Try HLS (.m3u8) fallback stream via media3-exoplayer-hls
            if (attempt == 2 && source.isNotBlank()) {
                beginRecoveryWindow()
                serviceScope.launch {
                    val hls = ytDlpRepository.getHlsFallbackStream(source)
                    val activeItem = player.currentMediaItem
                    if (hls != null &&
                        activeItem != null &&
                        player.currentMediaItemIndex == currentIndex &&
                        activeItem.mediaId == mediaId
                    ) {
                        AppLogger.i(TAG, "Switching $mediaId to HLS playback (${hls.clientName})")
                        activeHlsHeaders = hls.headers
                        val hlsItem = activeItem.buildUpon()
                            .setUri(hls.url.toUri())
                            .setMimeType(MimeTypes.APPLICATION_M3U8)
                            .build()
                        player.replaceMediaItem(currentIndex, hlsItem)
                        player.prepare()
                        if (resumePositionMs > 2_000L) {
                            player.seekTo(currentIndex, resumePositionMs)
                        }
                        player.play()
                    } else {
                        skipToNextIfAvailable()
                    }
                }
                return
            }
        }

        skipToNextIfAvailable()
    }

    private fun skipToNextIfAvailable() {
        if (player.hasNextMediaItem()) {
            beginRecoveryWindow()
            player.seekToNextMediaItem()
            player.prepare()
            player.play()
        } else {
            endRecoveryWindow()
        }
    }

    private fun findNextCachedQueueIndex(startIndex: Int): Int? {
        val count = player.mediaItemCount
        if (startIndex < 0 || startIndex >= count) return null
        for (idx in startIndex until count) {
            val item = runCatching { player.getMediaItemAt(idx) }.getOrNull() ?: continue
            val itemSource = extractSourceFromMediaItem(item) ?: continue
            if (audioCacheManager.hasCachedAudio(itemSource)) {
                return idx
            }
        }
        return null
    }

    private fun extractSourceFromMediaItem(item: MediaItem?): String? {
        if (item == null) return null
        return item.requestMetadata.mediaUri?.toString()
            ?: item.localConfiguration?.uri?.let { uri ->
                if (uri.scheme == HARMIX_SCHEME) Uri.decode(uri.schemeSpecificPart.removePrefix("//"))
                else null
            }
            ?: item.mediaId.takeIf { it.isNotBlank() }
    }

    private fun isNetworkOrOfflineError(error: PlaybackException): Boolean {
        if (error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
        ) {
            return true
        }
        var cur: Throwable? = error
        while (cur != null) {
            if (cur is OfflineException ||
                cur is UnknownHostException ||
                cur is ConnectException ||
                cur is SocketTimeoutException ||
                cur is NoRouteToHostException
            ) {
                return true
            }
            cur = cur.cause
        }
        return false
    }

    private fun findHttpStatusCause(error: Throwable?): HttpDataSource.InvalidResponseCodeException? {
        var cur: Throwable? = error
        while (cur != null) {
            if (cur is HttpDataSource.InvalidResponseCodeException) return cur
            cur = cur.cause
        }
        return null
    }

    private fun requestWidgetUpdate() {
        widgetUpdateJob?.cancel()
        widgetUpdateJob = serviceScope.launch {
            try {
                NowPlayingWidgetState.persist(this@HarmixPlaybackService, player)
                NowPlayingWidget.updateAll(this@HarmixPlaybackService)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Widget update skipped due to error: ${e.message}")
            }
        }
    }

    private fun resolve(dataSpec: DataSpec): DataSpec {
        val uri = dataSpec.uri
        if (uri.scheme != HARMIX_SCHEME) return dataSpec
        val source = Uri.decode(uri.schemeSpecificPart.removePrefix("//"))
        return try {
            val result = ytDlpRepository.getAudioStreamUrlBlocking(source)
            buildResolvedDataSpec(dataSpec, source, result)
        } catch (e: Exception) {
            throw IOException(e.message ?: "Could not resolve audio stream", e)
        }
    }

    private fun refreshBlockedStream(failedSpec: DataSpec, responseCode: Int): DataSpec? {
        val tag = failedSpec.customData as? StreamRefreshTag ?: return null
        AppLogger.i(TAG, "Refreshing ${tag.source} inline after HTTP $responseCode from ${tag.clientName}")
        val fresh = ytDlpRepository.refreshAudioStreamBlocking(tag.source, tag.clientName) ?: return null
        return buildResolvedDataSpec(failedSpec, tag.source, fresh)
    }

    private fun buildResolvedDataSpec(
        baseSpec: DataSpec,
        source: String,
        result: AudioStreamResult
    ): DataSpec {
        resolvedClientBySource[source] = result.clientName
        val builder = baseSpec.buildUpon()
            .setUri(result.url.toUri())
            .setCustomData(StreamRefreshTag(source, result.clientName))
        val headers = HashMap(baseSpec.httpRequestHeaders)
        result.headers.forEach { (k, v) ->
            if (v.isNotBlank()) headers[k] = v
        }
        if (!result.userAgent.isNullOrBlank()) {
            headers["User-Agent"] = result.userAgent
        }
        if (headers.isNotEmpty()) {
            builder.setHttpRequestHeaders(headers)
        }
        return builder.build()
    }

    private fun prefetchUpcoming() {
        if (!networkMonitor.isOnline()) return
        val nextIndex = player.nextMediaItemIndex
        if (nextIndex == androidx.media3.common.C.INDEX_UNSET) return
        val nextItem = runCatching { player.getMediaItemAt(nextIndex) }.getOrNull() ?: return
        val nextSource = extractSourceFromMediaItem(nextItem) ?: return
        if (nextSource.isBlank()) return
        if (audioCacheManager.isTrackFullyCached(nextSource)) return
        serviceScope.launch {
            try {
                ytDlpRepository.prefetch(nextSource)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Prefetch skipped for $nextSource: ${e.message}")
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        librarySession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val session = librarySession ?: return
        if (!session.player.isPlaying) stopSelf()
    }

    private fun startHistoryTrackingLoop() {
        historyTrackerJob?.cancel()
        historyTrackerJob = serviceScope.launch {
            while (isActive && player.isPlaying) {
                val videoId = currentVideoId()
                if (videoId != null) {
                    val posSec = (player.currentPosition / 1000L).coerceAtLeast(0L)
                    playbackHistoryTracker.onPlaybackProgress(videoId, posSec)
                }
                delay(1_000L)
            }
        }
    }

    private fun stopHistoryTrackingLoop() {
        historyTrackerJob?.cancel()
        historyTrackerJob = null
    }

    private fun currentVideoId(): String? {
        val item = player.currentMediaItem ?: return null
        val candidates = listOfNotNull(
            item.requestMetadata.mediaUri?.toString(),
            item.localConfiguration?.uri?.let { uri ->
                if (uri.scheme == HARMIX_SCHEME) Uri.decode(uri.schemeSpecificPart.removePrefix("//"))
                else uri.toString()
            },
            item.mediaId
        )
        for (raw in candidates) {
            val extracted = extractVideoIdFromUrl(raw)
            if (extracted != null) return extracted
            val trimmed = raw.trim()
            if (trimmed.length == 11 && trimmed.all { it.isLetterOrDigit() || it == '-' || it == '_' }) {
                return trimmed
            }
        }
        return null
    }

    override fun onDestroy() {
        val finalPosSec = if (::player.isInitialized) (player.currentPosition / 1000L).coerceAtLeast(0L) else 0L
        playbackHistoryTracker.onTrackEndedOrSwitched(finalPosSec)
        stopHistoryTrackingLoop()
        audioSpectrumAnalyzer.reset()
        widgetUpdateJob?.cancel()
        librarySession?.run {
            player.release()
            release()
            librarySession = null
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    private inner class HarmixLibrarySessionCallback : MediaLibrarySession.Callback {

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>
        ): ListenableFuture<MutableList<MediaItem>> =
            serviceScope.future {
                mediaItems.map { item -> item.withPlaceholderUri() }.toMutableList()
            }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val rootItem = MediaItem.Builder()
                .setMediaId("harmix_root")
                .setMediaMetadata(
                    androidx.media3.common.MediaMetadata.Builder()
                        .setTitle("Harmix")
                        .setIsBrowsable(true)
                        .setIsPlayable(false)
                        .build()
                )
                .build()
            return Futures.immediateFuture(LibraryResult.ofItem(rootItem, params))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
            Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.of(), params))
    }

    private companion object {
        const val TAG = "HarmixPlayback"
        const val HARMIX_SCHEME = "harmix"
        const val RECOVERY_GUARD_TIMEOUT_MS = 15_000L
        const val FALLBACK_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36"

        fun MediaItem.withPlaceholderUri(): MediaItem {
            val source = requestMetadata.mediaUri?.toString() ?: mediaId
            return buildUpon()
                .setUri("$HARMIX_SCHEME://${Uri.encode(source)}".toUri())
                .build()
        }
    }
}
