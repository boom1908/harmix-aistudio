package com.boom.harmix

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import androidx.glance.appwidget.updateAll
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.boom.harmix.auth.UserSession
import com.boom.harmix.auth.UserSessionRepository
import com.boom.harmix.data.cloud.ListeningHistoryRepository
import com.boom.harmix.data.local.LibraryRepository
import com.boom.harmix.data.local.PlaylistUi
import com.boom.harmix.diagnostics.AppLogger
import com.boom.harmix.extractor.StreamItem
import com.boom.harmix.innertube.YtMusicPlaylistCard
import com.boom.harmix.metadata.LyricsResult
import com.boom.harmix.metadata.MetadataRepository
import com.boom.harmix.playback.AudioSpectrumAnalyzer
import com.boom.harmix.playback.HarmixPlaybackService
import com.boom.harmix.playback.LastPlayedStore
import com.boom.harmix.playback.QueueItemUi
import com.boom.harmix.sync.YtMusicSyncRepository
import com.boom.harmix.ui.components.AppUpdateDialog
import com.boom.harmix.ui.screens.MainScreen
import com.boom.harmix.ui.theme.HarmixTheme
import com.boom.harmix.updater.AppUpdateManager
import com.boom.harmix.widget.NowPlayingWidget
import com.boom.harmix.widget.NowPlayingWidgetState
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var libraryRepository: LibraryRepository

    @Inject
    lateinit var metadataRepository: MetadataRepository

    @Inject
    lateinit var userSessionRepository: UserSessionRepository

    @Inject
    lateinit var lastPlayedStore: LastPlayedStore

    @Inject
    lateinit var listeningHistoryRepository: ListeningHistoryRepository

    @Inject
    lateinit var innertubeRepository: com.boom.harmix.innertube.InnertubeRepository

    @Inject
    lateinit var ytMusicSyncRepository: YtMusicSyncRepository

    @Inject
    lateinit var appUpdateManager: AppUpdateManager

    @Inject
    lateinit var audioSpectrumAnalyzer: AudioSpectrumAnalyzer

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null

    private var currentSongTitle by mutableStateOf("Nothing playing")
    private var currentArtist by mutableStateOf("")
    private var currentArtworkUrl by mutableStateOf<String?>(null)
    private var currentTrackUrl by mutableStateOf<String?>(null)
    private var isPlaying by mutableStateOf(false)
    private var currentPositionMs by mutableLongStateOf(0L)
    private var rawPlayerDurationMs by mutableLongStateOf(0L)
    private var prefetchedDurationMs by mutableLongStateOf(0L)

    private val effectiveDurationMs: Long
        get() = if (rawPlayerDurationMs > 0) rawPlayerDurationMs else prefetchedDurationMs

    private var canSkipNext by mutableStateOf(false)
    private var canSkipPrevious by mutableStateOf(false)
    private var playlists by mutableStateOf<List<PlaylistUi>>(emptyList())
    private var ytMusicPlaylists by mutableStateOf<List<YtMusicPlaylistCard>>(emptyList())
    private var isYtMusicConnected by mutableStateOf(false)
    private var isGuest by mutableStateOf(true)
    private var sessionState by mutableStateOf<UserSession>(UserSession.Loading)
    private var queueItems by mutableStateOf<List<QueueItemUi>>(emptyList())
    private var playlistDialogTarget by mutableStateOf<StreamItem?>(null)
    private var lyricsResult by mutableStateOf<LyricsResult?>(null)
    private var isExtendingQueue = false
    private var isLoadingMoreQueue by mutableStateOf(false)
    private var startupMigrationTriggeredUid: String? = null

    private var isLiked by mutableStateOf(false)
    private var likedUrls by mutableStateOf<Set<String>>(emptySet())
    private var isShuffleOn by mutableStateOf(false)
    private var repeatMode by mutableStateOf(Player.REPEAT_MODE_OFF)

    private var isBuffering by mutableStateOf(false)
    private var pendingBufferingJob: Job? = null
    private var playbackSpeed by mutableStateOf(1f)
    private var sleepTimerJob: Job? = null
    private var sleepAtEndOfTrackUrl: String? = null
    private var sleepTimerDeadlineMs by mutableStateOf<Long?>(null)
    private var sleepTimerRemainingMs by mutableLongStateOf(0L)
    private var lastPositionPersistedAtMs = 0L
    private var restoringLastPlayed = false
    private var trackedPlaybackItem: StreamItem? = null
    private var trackedPlaybackUid: String? = null
    private var trackedPlaybackMs = 0L
    private var lastPlaybackSampleElapsedMs: Long? = null
    private var pendingListeningMs = 0L
    private var pendingListeningUid: String? = null
    private var autoRadioItemsAdded = 0
    private var personalizedQueueLoaded = false
    private var personalizedQueueFailures = 0
    private val sessionPlayedOrQueuedUrls = LinkedHashSet<String>()
    private val usedRadioSeedVideoIds = LinkedHashSet<String>()

    private var crashDialogContent by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        com.boom.harmix.auth.FirebaseInitializer.init(this)
        super.onCreate(savedInstanceState)

        val crashPrefs = getSharedPreferences("harmix_crash", Context.MODE_PRIVATE)
        val savedCrash = crashPrefs.getString("last_crash", null)
        if (!savedCrash.isNullOrBlank()) {
            crashDialogContent = savedCrash
            crashPrefs.edit().remove("last_crash").apply()
        } else if (HarmixApplication.startupError != null) {
            crashDialogContent = "Python Engine Error: ${HarmixApplication.startupError}"
        }

        lastPlayedStore.read()?.let { lastPlayed ->
            currentSongTitle = lastPlayed.title
            currentArtist = lastPlayed.artist
            currentArtworkUrl = lastPlayed.artworkUrl
            currentTrackUrl = lastPlayed.url
        }
        AppLogger.i("MainActivity", "Harmix started (${appUpdateManager.installedVersionLabel})")

        observePlaylists()
        lifecycleScope.launch {
            innertubeRepository.cachedLibraryFlow.collect { snapshot ->
                ytMusicPlaylists = snapshot?.playlists.orEmpty().map { it.toModel() }
            }
        }
        lifecycleScope.launch {
            innertubeRepository.sessionFlow.collect { session ->
                isYtMusicConnected = session?.isSignedIn == true
            }
        }
        lifecycleScope.launch {
            libraryRepository.getLikedUrls().collect { urls ->
                likedUrls = urls
                isLiked = currentTrackUrl?.let { com.boom.harmix.innertube.isUrlLiked(it, urls) } == true
                currentTrackUrl?.let { refreshWidgetLibraryState(it) }
            }
        }
        lifecycleScope.launch {
            combine(userSessionRepository.session, innertubeRepository.sessionFlow) { session, ytm ->
                Pair(session, ytm?.isSignedIn == true)
            }.collect { (session, ytmSignedIn) ->
                sessionState = session
                isGuest = session !is UserSession.Authenticated
                val authed = session as? UserSession.Authenticated
                if (authed != null && ytmSignedIn && startupMigrationTriggeredUid != authed.uid) {
                    startupMigrationTriggeredUid = authed.uid
                    launch {
                        runCatching {
                            val migrated = ytMusicSyncRepository.migrateLegacyFirestorePlaylistsIfNeeded(authed.uid)
                            if (migrated > 0) {
                                AppLogger.i("MainActivity", "Auto-migrated $migrated legacy playlists to YouTube Music")
                                Toast.makeText(
                                    this@MainActivity,
                                    "Migrated $migrated playlist${if (migrated == 1) "" else "s"} to YouTube Music",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                            innertubeRepository.refreshLibraryCache(force = false)
                        }.onFailure { err ->
                            AppLogger.w("MainActivity", "Background YT Music migration/refresh skipped: ${err.message}")
                        }
                    }
                }
            }
        }

        // Silent GitHub Releases auto-update check shortly after app launch
        lifecycleScope.launch {
            delay(3_000L)
            appUpdateManager.checkForUpdate(manual = false)
        }

        val sessionToken = SessionToken(this, ComponentName(this, HarmixPlaybackService::class.java))

        controllerFuture = MediaController.Builder(this, sessionToken).buildAsync().also { future ->
            future.addListener(
                {
                    try {
                        mediaController = future.get()
                        attachPlayerListener()
                        startPositionTicker()
                        handleWidgetIntent(intent)
                    } catch (e: Exception) {
                        Log.e("Harmix", "Failed to connect MediaController", e)
                        AppLogger.e("MainActivity", "Failed to connect MediaController", e)
                    }
                },
                MoreExecutors.directExecutor()
            )
        }

        setContent {
            val updateState by appUpdateManager.state.collectAsState()
            HarmixTheme {
                Surface(color = MaterialTheme.colorScheme.background) {
                    MainScreen(
                        playTrack = { item -> playQueue(listOf(item), 0) },
                        onPlayQueue = ::playQueue,
                        onPlayNext = ::playNext,
                        onAddToQueue = ::addToQueue,
                        currentSongTitle = currentSongTitle,
                        currentArtist = currentArtist,
                        currentArtworkUrl = currentArtworkUrl,
                        isPlaying = isPlaying,
                        isBuffering = isBuffering,
                        currentPositionMs = currentPositionMs,
                        durationMs = effectiveDurationMs,
                        canSkipNext = canSkipNext,
                        canSkipPrevious = canSkipPrevious,
                        queueItems = queueItems,
                        playlists = playlists,
                        ytMusicPlaylists = ytMusicPlaylists,
                        isYtMusicConnected = isYtMusicConnected,
                        likedUrls = likedUrls,
                        isGuest = isGuest,
                        sessionState = sessionState,
                        isLiked = isLiked,
                        isShuffleOn = isShuffleOn,
                        repeatMode = repeatMode,
                        onToggleLike = ::toggleLikeForCurrentTrack,
                        onToggleLikeForItem = ::toggleLikeForItem,
                        onToggleShuffle = ::toggleShuffle,
                        onCycleRepeat = ::cycleRepeat,
                        onSignIn = { },
                        onSignOut = { },
                        onPlayPauseClick = ::togglePlayPause,
                        onSkipNext = { mediaController?.seekToNext() },
                        onSkipPrevious = { mediaController?.seekToPrevious() },
                        onSeekTo = { positionMs -> mediaController?.seekTo(positionMs) },
                        onQueueItemClick = { index -> mediaController?.seekTo(index, 0L) },
                        onQueueItemRemove = ::removeQueueItem,
                        onMoveQueueItemToNext = ::moveQueueItemToNext,
                        isLoadingMoreQueue = isLoadingMoreQueue,
                        onLoadMoreQueue = { maybeExtendQueue(force = true) },
                        playlistDialogTarget = playlistDialogTarget,
                        onAddToPlaylistRequest = { item -> playlistDialogTarget = item },
                        onDismissPlaylistDialog = { playlistDialogTarget = null },
                        onSelectPlaylistForTarget = ::addTargetToPlaylist,
                        onCreatePlaylistForTarget = ::createPlaylistAndAddTarget,
                        onSelectYtPlaylistForTarget = ::addTargetToYtPlaylist,
                        onCreateYtPlaylistForTarget = ::createYtPlaylistAndAddTarget,
                        currentTrackForPlaylist = currentStreamItemOrNull(),
                        lyricsResult = lyricsResult,
                        onRetrySession = userSessionRepository::refresh,
                        onLyricsClick = { fetchLyricsForCurrentTrack("auto") },
                        onSelectLyricsProvider = { provider -> fetchLyricsForCurrentTrack(provider) },
                        playbackSpeed = playbackSpeed,
                        onPlaybackSpeedChange = ::applyPlaybackSpeed,
                        onSetSleepTimer = ::setSleepTimer,
                        sleepTimerActive = sleepTimerDeadlineMs != null || sleepAtEndOfTrackUrl != null,
                        sleepTimerRemainingMs = sleepTimerRemainingMs,
                        onCancelSleepTimer = ::cancelSleepTimer,
                        visualizerBandsFlow = audioSpectrumAnalyzer.bands,
                        metadataRepository = metadataRepository
                    )

                    AppUpdateDialog(
                        state = updateState,
                        onDownload = { info ->
                            lifecycleScope.launch { appUpdateManager.downloadAndInstall(info) }
                        },
                        onInstall = { apkFile ->
                            appUpdateManager.launchApkInstaller(apkFile)
                        },
                        onDismiss = { tagName -> appUpdateManager.dismissForNow(tagName) }
                    )

                    crashDialogContent?.let { crashText ->
                        AlertDialog(
                            onDismissRequest = { crashDialogContent = null },
                            title = { Text("Diagnostic Notice") },
                            text = {
                                Text(
                                    text = crashText,
                                    modifier = Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()),
                                    style = MaterialTheme.typography.bodySmall
                                )
                            },
                            confirmButton = {
                                TextButton(
                                    onClick = {
                                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        clipboard?.setPrimaryClip(ClipData.newPlainText("Harmix Crash Log", crashText))
                                        Toast.makeText(this@MainActivity, "Copied log to clipboard", Toast.LENGTH_SHORT).show()
                                        crashDialogContent = null
                                    }
                                ) {
                                    Text("Copy Log")
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { crashDialogContent = null }) {
                                    Text("Dismiss")
                                }
                            }
                        )
                    }
                }
            }
        }
        handleWidgetIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleWidgetIntent(intent)
    }

    private fun handleWidgetIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_PLAYLIST_PICKER, false) != true) return
        val item = currentStreamItemOrNull() ?: return
        playlistDialogTarget = item
        intent.removeExtra(EXTRA_OPEN_PLAYLIST_PICKER)
    }

    private fun observePlaylists() {
        lifecycleScope.launch {
            libraryRepository.getPlaylists().collect { list ->
                playlists = list
                currentTrackUrl?.let { refreshWidgetLibraryState(it) }
            }
        }
    }

    private fun attachPlayerListener() {
        val controller = mediaController ?: return
        controller.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                Log.e("Harmix", "Playback error", error)
                AppLogger.e("Playback", "Player error: ${error.errorCodeName}", error)
                clearBufferingImmediately()
            }
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                if (playing) clearBufferingImmediately()
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_BUFFERING) scheduleBufferingIndicator()
                else clearBufferingImmediately()
                if (playbackState == Player.STATE_ENDED) {
                    finalizeTrackedPlayback(forceHistory = true)
                    // If playback reached the very end (e.g. user cleared upcoming queue),
                    // auto-load fresh radio tracks and resume seamlessly.
                    maybeExtendQueue(force = true, autoAdvanceIfEnded = true)
                }
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                finalizeTrackedPlayback(
                    forceHistory = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
                )
                currentSongTitle = mediaItem?.mediaMetadata?.title?.toString() ?: "Nothing playing"
                currentArtist = mediaItem?.mediaMetadata?.artist?.toString() ?: ""
                currentArtworkUrl = mediaItem?.mediaMetadata?.artworkUri?.toString()
                currentTrackUrl = mediaItem?.mediaId
                isLiked = mediaItem?.mediaId?.let { com.boom.harmix.innertube.isUrlLiked(it, likedUrls) } == true
                prefetchedDurationMs = mediaItem?.mediaMetadata?.extras?.getLong("harmix_duration_ms") ?: 0L
                rawPlayerDurationMs = 0L
                lyricsResult = null
                isExtendingQueue = false
                trackedPlaybackItem = mediaItem?.toStreamItem()
                trackedPlaybackUid = (sessionState as? UserSession.Authenticated)?.uid
                trackedPlaybackMs = 0L
                lastPlaybackSampleElapsedMs = null
                if (!restoringLastPlayed) {
                    mediaItem?.let(::rememberLastPlayed)
                }
                if (sleepAtEndOfTrackUrl != null && sleepAtEndOfTrackUrl != mediaItem?.mediaId) {
                    controller.pause()
                    sleepAtEndOfTrackUrl = null
                }
                refreshQueueState()
                maybeExtendQueue()
            }
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                refreshQueueState()
            }
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_METADATA_CHANGED, Player.EVENT_AVAILABLE_COMMANDS_CHANGED)) {
                    val reportedDuration = player.duration
                    if (reportedDuration != C.TIME_UNSET && reportedDuration > 0) {
                        rawPlayerDurationMs = reportedDuration
                    }
                    canSkipNext = player.hasNextMediaItem() || player.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT)
                    canSkipPrevious = player.hasPreviousMediaItem() || player.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS)
                }
            }
        })
        controller.setPlaybackSpeed(playbackSpeed)
        syncControllerState(controller)
    }

    private fun syncControllerState(controller: MediaController) {
        if (controller.mediaItemCount == 0) {
            restoreLastPlayed(controller)
        }
        isPlaying = controller.isPlaying
        currentPositionMs = controller.currentPosition.coerceAtLeast(0L)
        controller.currentMediaItem?.let { mediaItem ->
            currentSongTitle = mediaItem.mediaMetadata.title?.toString()
                .orEmpty()
                .ifBlank { currentSongTitle }
            currentArtist = mediaItem.mediaMetadata.artist?.toString().orEmpty()
            currentArtworkUrl = mediaItem.mediaMetadata.artworkUri?.toString()
            currentTrackUrl = mediaItem.mediaId
            prefetchedDurationMs = mediaItem.mediaMetadata.extras?.getLong("harmix_duration_ms") ?: 0L
            rememberLastPlayed(mediaItem)
        }
        refreshQueueState()
    }

    private fun restoreLastPlayed(controller: MediaController) {
        val saved = lastPlayedStore.read() ?: return
        val resumePositionMs = saved.positionMs.coerceAtLeast(0L)

        restoringLastPlayed = true
        try {
            controller.playWhenReady = false
            controller.setMediaItem(saved.toMediaItem(), resumePositionMs)
            controller.prepare()
            controller.seekTo(resumePositionMs)
        } finally {
            restoringLastPlayed = false
        }

        currentSongTitle = saved.title
        currentArtist = saved.artist
        currentArtworkUrl = saved.artworkUrl
        currentTrackUrl = saved.url
        currentPositionMs = resumePositionMs
        prefetchedDurationMs = saved.durationMs
        rawPlayerDurationMs = 0L
        lastPlayedStore.save(saved.copy(positionMs = resumePositionMs))
    }

    private fun scheduleBufferingIndicator() {
        if (pendingBufferingJob?.isActive == true) return
        pendingBufferingJob = lifecycleScope.launch {
            delay(300)
            isBuffering = true
        }
    }

    private fun clearBufferingImmediately() {
        pendingBufferingJob?.cancel()
        pendingBufferingJob = null
        isBuffering = false
    }

    private fun startPositionTicker() {
        lifecycleScope.launch {
            while (isActive) {
                val controller = mediaController
                currentPositionMs = controller?.currentPosition?.coerceAtLeast(0L) ?: 0L
                samplePlayback(controller)
                val now = System.currentTimeMillis()
                if (now - lastPositionPersistedAtMs >= POSITION_PERSIST_INTERVAL_MS) {
                    controller?.currentMediaItem?.let {
                        rememberLastPlayed(it)
                        lastPositionPersistedAtMs = now
                    }
                }
                val timerTrack = sleepAtEndOfTrackUrl
                val deadline = sleepTimerDeadlineMs
                if (deadline != null) {
                    sleepTimerRemainingMs = (deadline - System.currentTimeMillis()).coerceAtLeast(0L)
                } else if (timerTrack != null && currentTrackUrl == timerTrack && effectiveDurationMs > 0L) {
                    sleepTimerRemainingMs = (effectiveDurationMs - currentPositionMs).coerceAtLeast(0L)
                } else if (timerTrack == null) {
                    sleepTimerRemainingMs = 0L
                }
                if (timerTrack != null && currentTrackUrl != timerTrack) {
                    controller?.pause()
                    clearSleepTimerState()
                } else if (
                    timerTrack != null &&
                    currentTrackUrl == timerTrack &&
                    effectiveDurationMs > 0L &&
                    currentPositionMs >= effectiveDurationMs - 750L
                ) {
                    controller?.pause()
                    clearSleepTimerState()
                }
                delay(if (controller?.isPlaying == true) 60L else 250L)
            }
        }
    }

    private fun samplePlayback(controller: MediaController?) {
        val mediaItem = controller?.currentMediaItem ?: run {
            lastPlaybackSampleElapsedMs = null
            return
        }
        val uid = (sessionState as? UserSession.Authenticated)?.uid
        if (uid == null || !controller.isPlaying) {
            lastPlaybackSampleElapsedMs = null
            return
        }
        if (trackedPlaybackItem?.url != mediaItem.mediaId) {
            trackedPlaybackItem = mediaItem.toStreamItem()
            trackedPlaybackUid = uid
            trackedPlaybackMs = 0L
        }

        val now = SystemClock.elapsedRealtime()
        lastPlaybackSampleElapsedMs?.let { previous ->
            val delta = (now - previous).coerceIn(0L, 2_000L)
            trackedPlaybackMs += delta
            pendingListeningMs += delta
        }
        lastPlaybackSampleElapsedMs = now
        pendingListeningUid = uid
        if (pendingListeningMs >= LISTENING_FLUSH_INTERVAL_MS) {
            flushListeningSeconds()
        }
    }

    private fun finalizeTrackedPlayback(forceHistory: Boolean) {
        val item = trackedPlaybackItem ?: return
        flushListeningSeconds()
        val uid = trackedPlaybackUid
        if (uid != null && (forceHistory || trackedPlaybackMs > HISTORY_THRESHOLD_MS)) {
            lifecycleScope.launch {
                if (innertubeRepository.isSignedIn) {
                    runCatching {
                        innertubeRepository.reportPlaybackToYtMusic(item)
                    }.onFailure { error ->
                        AppLogger.w("History", "YT Music playback ping failed: ${error.message}")
                    }
                } else {
                    runCatching {
                        listeningHistoryRepository.recordPlayedTrack(uid, item)
                    }.onFailure { error ->
                        Log.e("Harmix", "Failed to record listening history", error)
                    }
                }
            }
        }
        trackedPlaybackItem = null
        trackedPlaybackUid = null
        trackedPlaybackMs = 0L
        lastPlaybackSampleElapsedMs = null
    }

    private fun flushListeningSeconds() {
        val uid = pendingListeningUid ?: return
        val seconds = pendingListeningMs / 1_000L
        if (seconds <= 0L) return
        pendingListeningMs -= seconds * 1_000L
        lifecycleScope.launch {
            runCatching {
                listeningHistoryRepository.addListeningSeconds(uid, seconds)
            }.onFailure { error ->
                Log.e("Harmix", "Failed to update listening time", error)
            }
        }
    }

    private fun refreshQueueState() {
        val controller = mediaController ?: return
        val currentIndex = controller.currentMediaItemIndex
        queueItems = (0 until controller.mediaItemCount).map { index ->
            val item = controller.getMediaItemAt(index)
            QueueItemUi(
                index = index,
                title = item.mediaMetadata.title?.toString() ?: "Unknown title",
                artist = item.mediaMetadata.artist?.toString().orEmpty(),
                url = item.mediaId,
                thumbnailUrl = item.mediaMetadata.artworkUri?.toString(),
                isCurrent = index == currentIndex
            )
        }
        canSkipNext = controller.hasNextMediaItem() || controller.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT)
        canSkipPrevious = controller.hasPreviousMediaItem() || controller.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS)
    }

    private fun maybeExtendQueue(force: Boolean = false, autoAdvanceIfEnded: Boolean = false) {
        val controller = mediaController ?: return
        if (isExtendingQueue) return
        if (!force && (controller.mediaItemCount - 1 - controller.currentMediaItemIndex) > 2) return
        val authenticated = sessionState as? UserSession.Authenticated
        isExtendingQueue = true
        isLoadingMoreQueue = true
        lifecycleScope.launch {
            var addedCount = 0
            try {
                // Collect every track currently in the queue + everything already heard this session
                val existingUrls = HashSet<String>()
                for (i in 0 until controller.mediaItemCount) {
                    val url = controller.getMediaItemAt(i).mediaId
                    if (url.isNotBlank()) {
                        existingUrls.add(url)
                        rememberSessionUrl(url)
                    }
                }
                val excludeUrls = existingUrls + sessionPlayedOrQueuedUrls

                // 1. Primary path (BitChord-style): seed InnerTube radio from the LAST track in the
                // queue so Up Next smoothly evolves along the current listening vibe instead of
                // repeating the same static artist list!
                val tailUrl = if (controller.mediaItemCount > 0) {
                    controller.getMediaItemAt(controller.mediaItemCount - 1).mediaId
                } else {
                    currentTrackUrl.orEmpty()
                }
                val tailVideoId = extractVideoId(tailUrl) ?: extractVideoId(currentTrackUrl.orEmpty())

                if (tailVideoId != null) {
                    addedCount = runCatching {
                        withTimeout(QUEUE_FETCH_TIMEOUT_MS) {
                            val radio = innertubeRepository.getRadioQueue(
                                videoId = tailVideoId,
                                excludeUrls = excludeUrls,
                                limit = 12
                            )
                            Log.d("Harmix", "InnerTube Radio ($tailVideoId) fetched ${radio.size} fresh tracks")
                            appendToQueue(controller, radio)
                        }
                    }.getOrElse { error ->
                        Log.w("Harmix", "InnerTube Radio failed for $tailVideoId: ${error.message}")
                        0
                    }
                }

                // 2. If the tail seed ran dry (all returned tracks already played), pick a fresh
                // rotating track seed from the user's liked songs / recent history / YT Music cache
                // and chain an InnerTube radio station from it!
                if (addedCount == 0 && authenticated != null) {
                    val freshSeed = pickFreshTasteSeedVideoId(authenticated.uid)
                    if (freshSeed != null) {
                        usedRadioSeedVideoIds.add(freshSeed)
                        addedCount = runCatching {
                            withTimeout(QUEUE_FETCH_TIMEOUT_MS) {
                                val radio = innertubeRepository.getRadioQueue(
                                    videoId = freshSeed,
                                    excludeUrls = excludeUrls,
                                    limit = 12
                                )
                                Log.d("Harmix", "Taste-seeded Radio ($freshSeed) fetched ${radio.size} fresh tracks")
                                appendToQueue(controller, radio)
                            }
                        }.getOrDefault(0)
                    }
                }

                // 3. Last-resort fallback: retry radio with relaxed history exclusion or Python UpNext
                if (addedCount == 0 && tailVideoId != null) {
                    addedCount = runCatching {
                        withTimeout(QUEUE_FETCH_TIMEOUT_MS) {
                            val relaxed = innertubeRepository.getRadioQueue(
                                videoId = tailVideoId,
                                excludeUrls = existingUrls,
                                limit = 10
                            ).ifEmpty {
                                metadataRepository.getUpNext(tailVideoId, limit = 10)
                            }
                            appendToQueue(controller, relaxed)
                        }
                    }.getOrDefault(0)
                }

                if (addedCount > 0 && authenticated != null) {
                    autoRadioItemsAdded += addedCount
                } else if (addedCount == 0) {
                    Log.w("Harmix", "Queue extension produced no new tracks")
                }
                refreshQueueState()
                if (autoAdvanceIfEnded && addedCount > 0 && controller.playbackState == Player.STATE_ENDED && controller.hasNextMediaItem()) {
                    controller.seekToNext()
                    controller.play()
                }
            } catch (e: Exception) {
                Log.e("Harmix", "Queue extension error", e)
            } finally {
                isExtendingQueue = false
                isLoadingMoreQueue = false
            }
        }
    }

    private fun rememberSessionUrl(url: String) {
        if (url.isBlank()) return
        sessionPlayedOrQueuedUrls.add(url)
        if (sessionPlayedOrQueuedUrls.size > 250) {
            val iterator = sessionPlayedOrQueuedUrls.iterator()
            if (iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            }
        }
    }

    private suspend fun pickFreshTasteSeedVideoId(uid: String): String? {
        val liked = runCatching { libraryRepository.getLikedSongs().first() }.getOrDefault(emptyList())
        val history = runCatching { listeningHistoryRepository.getRecentHistory(uid).first().map { it.song } }
            .getOrDefault(emptyList())
        val ytmLiked = innertubeRepository.cachedLibraryFlow.value
            ?.likedPreview.orEmpty().map { it.toStreamItem() }

        val candidateIds = (history + liked + ytmLiked)
            .mapNotNull { extractVideoId(it.url) }
            .distinct()
            .shuffled()

        val unused = candidateIds.firstOrNull { it !in usedRadioSeedVideoIds }
        if (unused != null) return unused
        usedRadioSeedVideoIds.clear()
        return candidateIds.firstOrNull()
    }

    /** Appends items that are not already queued and returns how many were added. */
    private fun appendToQueue(controller: MediaController, items: List<StreamItem>): Int {
        if (items.isEmpty()) return 0
        val existingUrls = (0 until controller.mediaItemCount)
            .map { controller.getMediaItemAt(it).mediaId }
            .toMutableSet()
        var added = 0
        items.forEach { item ->
            if (existingUrls.add(item.url)) {
                controller.addMediaItem(item.toMediaItem())
                rememberSessionUrl(item.url)
                added += 1
            }
        }
        return added
    }

    private fun toggleLikeForCurrentTrack() {
        val item = currentStreamItemOrNull() ?: return
        toggleLikeForItem(item)
    }

    private fun toggleLikeForItem(item: StreamItem) {
        if (!isGuest && !innertubeRepository.isSignedIn) {
            Toast.makeText(this, "Connect YouTube Music in Account to like songs", Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            val liked = runCatching { libraryRepository.toggleLike(item) }.getOrElse { err ->
                AppLogger.e("Library", "Like toggle failed", err)
                Toast.makeText(this@MainActivity, err.message ?: "Couldn't update like", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val currentUrl = currentTrackUrl
            if (currentUrl != null &&
                com.boom.harmix.innertube.canonicalYouTubeUrl(item.url) ==
                com.boom.harmix.innertube.canonicalYouTubeUrl(currentUrl)
            ) {
                isLiked = liked
                refreshWidgetLibraryState(currentUrl)
            }
        }
    }

    private fun toggleShuffle() {
        val controller = mediaController ?: return
        isShuffleOn = !controller.shuffleModeEnabled
        controller.shuffleModeEnabled = isShuffleOn
    }

    private fun cycleRepeat() {
        val controller = mediaController ?: return
        repeatMode = when (controller.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        controller.repeatMode = repeatMode
    }

    private fun extractVideoId(url: String): String? = runCatching { Uri.parse(url).getQueryParameter("v") }.getOrNull()
    private fun currentStreamItemOrNull(): StreamItem? = currentTrackUrl?.let { StreamItem(title = currentSongTitle, url = it, thumbnailUrl = currentArtworkUrl, uploader = currentArtist) }
    private fun fetchLyricsForCurrentTrack(provider: String = "auto") {
        lyricsResult = null
        val videoId = currentTrackUrl?.let { extractVideoId(it) }.orEmpty()
        lifecycleScope.launch {
            lyricsResult = metadataRepository.getLyrics(
                title = currentSongTitle,
                artist = currentArtist,
                durationSeconds = (effectiveDurationMs / 1000L).toInt(),
                videoId = videoId,
                provider = provider
            )
        }
    }

    private fun applyPlaybackSpeed(speed: Float) {
        playbackSpeed = speed.coerceIn(0.5f, 2f)
        mediaController?.setPlaybackSpeed(playbackSpeed)
    }

    private fun setSleepTimer(durationMs: Long?, endOfCurrentTrack: Boolean) {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        sleepAtEndOfTrackUrl = null
        sleepTimerDeadlineMs = null
        sleepTimerRemainingMs = 0L

        if (endOfCurrentTrack) {
            sleepAtEndOfTrackUrl = currentTrackUrl
            if (currentTrackUrl != null && effectiveDurationMs > 0L) {
                sleepTimerRemainingMs = (effectiveDurationMs - currentPositionMs).coerceAtLeast(0L)
            }
        } else if (durationMs != null && durationMs > 0L) {
            sleepTimerDeadlineMs = System.currentTimeMillis() + durationMs
            sleepTimerRemainingMs = durationMs
            sleepTimerJob = lifecycleScope.launch {
                delay(durationMs)
                mediaController?.pause()
                sleepTimerJob = null
                sleepTimerDeadlineMs = null
                sleepTimerRemainingMs = 0L
            }
        }
    }

    private fun cancelSleepTimer() {
        sleepTimerJob?.cancel()
        clearSleepTimerState()
    }

    private fun clearSleepTimerState() {
        sleepTimerJob = null
        sleepAtEndOfTrackUrl = null
        sleepTimerDeadlineMs = null
        sleepTimerRemainingMs = 0L
    }

    private fun rememberLastPlayed(mediaItem: MediaItem) {
        val url = mediaItem.mediaId.takeIf { it.isNotBlank() } ?: return
        lastPlayedStore.save(
            com.boom.harmix.playback.LastPlayedTrack(
                title = mediaItem.mediaMetadata.title?.toString().orEmpty().ifBlank { "Unknown title" },
                artist = mediaItem.mediaMetadata.artist?.toString().orEmpty(),
                artworkUrl = mediaItem.mediaMetadata.artworkUri?.toString(),
                url = url,
                positionMs = mediaController?.currentPosition?.coerceAtLeast(0L) ?: currentPositionMs,
                durationMs = effectiveDurationMs
            )
        )
    }
    private fun addTargetToPlaylist(playlistId: Long) {
        val item = playlistDialogTarget ?: return
        lifecycleScope.launch {
            libraryRepository.addSongToPlaylist(playlistId, item)
            playlistDialogTarget = null
            if (item.url == currentTrackUrl) refreshWidgetLibraryState(item.url)
        }
    }

    private fun createPlaylistAndAddTarget(name: String) {
        if (name.isBlank()) return
        val item = playlistDialogTarget ?: return
        lifecycleScope.launch {
            val newPlaylistId = libraryRepository.createPlaylist(name)
            libraryRepository.addSongToPlaylist(newPlaylistId, item)
            playlistDialogTarget = null
            if (item.url == currentTrackUrl) refreshWidgetLibraryState(item.url)
        }
    }

    private fun addTargetToYtPlaylist(playlistId: String) {
        val item = playlistDialogTarget ?: return
        playlistDialogTarget = null
        lifecycleScope.launch {
            runCatching {
                innertubeRepository.addTracksToYtPlaylist(playlistId, listOf(item))
            }.onSuccess {
                Toast.makeText(this@MainActivity, "Added to YouTube Music playlist", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                AppLogger.e("Library", "Add track to YT playlist failed", err)
                Toast.makeText(this@MainActivity, err.message ?: "Couldn't add to playlist", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun createYtPlaylistAndAddTarget(name: String) {
        val trimmed = name.trim()
        if (trimmed.isBlank()) return
        val item = playlistDialogTarget ?: return
        playlistDialogTarget = null
        lifecycleScope.launch {
            runCatching {
                innertubeRepository.createYtPlaylist(trimmed, listOf(item))
            }.onSuccess {
                Toast.makeText(this@MainActivity, "Created '$trimmed' & added track", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                AppLogger.e("Library", "Create YT playlist failed", err)
                Toast.makeText(this@MainActivity, err.message ?: "Couldn't create playlist", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private suspend fun refreshWidgetLibraryState(url: String) {
        NowPlayingWidgetState.refreshLibraryState(this, url)
        NowPlayingWidget.updateAll(this)
    }

    private fun playQueue(items: List<StreamItem>, startIndex: Int) {
        val controller = mediaController ?: return
        if (items.isEmpty()) return
        autoRadioItemsAdded = 0
        personalizedQueueLoaded = false
        personalizedQueueFailures = 0
        val mediaItems = items.map { it.toMediaItem() }
        val safeIndex = startIndex.coerceIn(0, mediaItems.lastIndex)
        isBuffering = true
        controller.setMediaItems(mediaItems, safeIndex, 0L)
        controller.prepare()
        controller.play()
        val startItem = items[safeIndex]
        currentSongTitle = startItem.title
        currentArtist = startItem.uploader
        currentArtworkUrl = startItem.thumbnailUrl
        currentTrackUrl = startItem.url
        isLiked = com.boom.harmix.innertube.isUrlLiked(startItem.url, likedUrls)
        prefetchedDurationMs = (startItem.durationSeconds ?: 0) * 1000L
        rawPlayerDurationMs = 0L
        lastPlayedStore.save(
            com.boom.harmix.playback.LastPlayedTrack(
                title = startItem.title,
                artist = startItem.uploader,
                artworkUrl = startItem.thumbnailUrl,
                url = startItem.url,
                positionMs = 0L,
                durationMs = (startItem.durationSeconds ?: 0).toLong() * 1000L
            )
        )
    }

    private fun playNext(item: StreamItem) {
        mediaController?.let {
            it.addMediaItem((it.currentMediaItemIndex + 1).coerceAtMost(it.mediaItemCount), item.toMediaItem())
            refreshQueueState()
            Toast.makeText(this, "Playing next: ${item.title}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun addToQueue(item: StreamItem) {
        mediaController?.let {
            it.addMediaItem(item.toMediaItem())
            refreshQueueState()
            Toast.makeText(this, "Added to queue", Toast.LENGTH_SHORT).show()
        }
    }

    private fun removeQueueItem(index: Int) {
        mediaController?.let { controller ->
            if (index !in 0 until controller.mediaItemCount) return@let
            controller.removeMediaItem(index)
            refreshQueueState()
            // Automatically refill radio queue when upcoming tracks run low (including 0 left)
            val remainingUpcoming = controller.mediaItemCount - 1 - controller.currentMediaItemIndex
            if (remainingUpcoming <= 2 && controller.mediaItemCount > 0) {
                maybeExtendQueue(force = false)
            }
        }
    }

    private fun moveQueueItemToNext(fromIndex: Int) {
        mediaController?.let { controller ->
            val currentIndex = controller.currentMediaItemIndex
            if (fromIndex !in 0 until controller.mediaItemCount || fromIndex == currentIndex) return@let
            val targetIndex = if (fromIndex < currentIndex) {
                currentIndex
            } else {
                (currentIndex + 1).coerceAtMost(controller.mediaItemCount - 1)
            }
            if (fromIndex != targetIndex) {
                controller.moveMediaItem(fromIndex, targetIndex)
                refreshQueueState()
                Toast.makeText(this, "Moved to play next", Toast.LENGTH_SHORT).show()
            }
        }
    }
    private fun togglePlayPause() { mediaController?.let { if (it.isPlaying) it.pause() else it.play() } }

    override fun onStop() {
        samplePlayback(mediaController)
        flushListeningSeconds()
        mediaController?.currentMediaItem?.let(::rememberLastPlayed)
        super.onStop()
    }

    override fun onDestroy() {
        cancelSleepTimer()
        controllerFuture?.let { MediaController.releaseFuture(it) }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_OPEN_PLAYLIST_PICKER = "com.boom.harmix.OPEN_PLAYLIST_PICKER"
    }
}

private fun com.boom.harmix.playback.LastPlayedTrack.toMediaItem(): MediaItem {
    val extras = android.os.Bundle().apply {
        if (durationMs > 0L) putLong("harmix_duration_ms", durationMs)
    }
    return MediaItem.Builder()
        .setMediaId(url)
        .setRequestMetadata(
            MediaItem.RequestMetadata.Builder()
                .setMediaUri(Uri.parse(url))
                .build()
        )
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setExtras(extras)
                .apply { artworkUrl?.let { setArtworkUri(Uri.parse(it)) } }
                .build()
        )
        .build()
}

private fun MediaItem.toStreamItem(): StreamItem = StreamItem(
    title = mediaMetadata.title?.toString().orEmpty().ifBlank { "Unknown title" },
    url = mediaId,
    thumbnailUrl = mediaMetadata.artworkUri?.toString(),
    uploader = mediaMetadata.artist?.toString().orEmpty(),
    durationSeconds = mediaMetadata.extras
        ?.getLong("harmix_duration_ms", 0L)
        ?.takeIf { it > 0L }
        ?.div(1_000L)
        ?.toInt()
)

private fun StreamItem.toMediaItem(): MediaItem {
    val extras = android.os.Bundle().apply { durationSeconds?.let { putLong("harmix_duration_ms", it.toLong() * 1000L) } }
    return MediaItem.Builder().setMediaId(url)
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(Uri.parse(url)).build())
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(uploader).setExtras(extras).apply { thumbnailUrl?.let { setArtworkUri(Uri.parse(it)) } }.build())
        .build()
}

private const val POSITION_PERSIST_INTERVAL_MS = 5_000L
private const val LISTENING_FLUSH_INTERVAL_MS = 5_000L
private const val HISTORY_THRESHOLD_MS = 20_000L
private const val AUTO_RADIO_TRACK_LIMIT = 10
private const val PERSONALIZED_QUEUE_MAX_ATTEMPTS = 3
private const val QUEUE_FETCH_TIMEOUT_MS = 12_000L
