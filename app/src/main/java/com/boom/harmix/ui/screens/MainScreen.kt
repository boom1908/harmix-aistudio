package com.boom.harmix.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.boom.harmix.auth.UserSession
import com.boom.harmix.data.local.PlaylistUi
import com.boom.harmix.extractor.StreamItem
import com.boom.harmix.innertube.YtMusicPlaylistCard
import com.boom.harmix.metadata.LyricsResult
import com.boom.harmix.navigation.HarmixDestination
import com.boom.harmix.navigation.HarmixNavHost
import com.boom.harmix.navigation.bottomNavItemsFor
import com.boom.harmix.playback.QueueItemUi
import com.boom.harmix.ui.components.Artwork
import com.boom.harmix.ui.components.LocalBottomOverlayPadding
import com.boom.harmix.ui.components.OfflineBanner
import com.boom.harmix.ui.components.SleepTimerBanner
import com.boom.harmix.ui.theme.GlassFloatingBarBrush
import com.boom.harmix.ui.theme.GlassSpecularBorder
import com.boom.harmix.ui.theme.GlassTabPillBorder
import com.boom.harmix.ui.theme.GlassTabPillBrush
import com.boom.harmix.ui.theme.Ivory
import com.boom.harmix.ui.theme.PureBlack
import com.boom.harmix.ui.theme.Slate
import com.boom.harmix.ui.theme.SoftGrey
import com.boom.harmix.playback.AudioSpectrumAnalyzer
import com.boom.harmix.ui.viewmodel.NetworkViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private val FloatingMiniPlayerBrush = Brush.verticalGradient(
    listOf(Color(0xC218181B), Color(0xD60B0B0D))
)

private val FloatingNavBarBrush = Brush.verticalGradient(
    listOf(Color(0xC8141417), Color(0xE009090B))
)

private val BottomEdgeFadeBrush = Brush.verticalGradient(
    listOf(
        Color.Transparent,
        PureBlack.copy(alpha = 0.45f),
        PureBlack.copy(alpha = 0.85f)
    )
)

@Composable
fun MainScreen(
    playTrack: (StreamItem) -> Unit,
    onPlayQueue: (List<StreamItem>, Int) -> Unit,
    onPlayNext: (StreamItem) -> Unit,
    onAddToQueue: (StreamItem) -> Unit,
    currentSongTitle: String,
    currentArtist: String,
    currentArtworkUrl: String?,
    isPlaying: Boolean,
    isBuffering: Boolean,
    currentPositionMs: Long,
    durationMs: Long,
    canSkipNext: Boolean,
    canSkipPrevious: Boolean,
    queueItems: List<QueueItemUi>,
    playlists: List<PlaylistUi>,
    ytMusicPlaylists: List<YtMusicPlaylistCard> = emptyList(),
    isYtMusicConnected: Boolean = false,
    isGuest: Boolean,
    sessionState: UserSession,
    likedUrls: Set<String>,
    isLiked: Boolean,
    isShuffleOn: Boolean,
    repeatMode: Int,
    onRetrySession: () -> Unit,
    onToggleLike: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    lyricsResult: LyricsResult?,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onPlayPauseClick: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onQueueItemClick: (index: Int) -> Unit,
    onQueueItemRemove: (index: Int) -> Unit,
    onMoveQueueItemToNext: (index: Int) -> Unit = {},
    isLoadingMoreQueue: Boolean = false,
    onLoadMoreQueue: () -> Unit = {},
    onLyricsClick: () -> Unit,
    onSelectLyricsProvider: (String) -> Unit = {},
    playbackSpeed: Float,
    onPlaybackSpeedChange: (Float) -> Unit,
    onSetSleepTimer: (durationMs: Long?, endOfCurrentTrack: Boolean) -> Unit,
    sleepTimerActive: Boolean,
    sleepTimerRemainingMs: Long,
    onCancelSleepTimer: () -> Unit,
    onToggleLikeForItem: (StreamItem) -> Unit,
    playlistDialogTarget: StreamItem?,
    currentTrackForPlaylist: StreamItem?,
    onAddToPlaylistRequest: (StreamItem) -> Unit,
    onDismissPlaylistDialog: () -> Unit,
    onSelectPlaylistForTarget: (playlistId: Long) -> Unit,
    onCreatePlaylistForTarget: (name: String) -> Unit,
    onSelectYtPlaylistForTarget: (playlistId: String) -> Unit = {},
    onCreateYtPlaylistForTarget: (name: String) -> Unit = {},
    visualizerBandsFlow: StateFlow<FloatArray> = MutableStateFlow(FloatArray(AudioSpectrumAnalyzer.BAND_COUNT)),
    metadataRepository: com.boom.harmix.metadata.MetadataRepository? = null
) {
    when (val session = sessionState) {
        UserSession.Loading -> {
            SessionLoadingScreen()
            return
        }
        is UserSession.Error -> {
            SessionErrorScreen(message = session.message, onRetry = onRetrySession)
            return
        }
        is UserSession.NeedsUsername -> {
            UsernameSetupScreen()
            return
        }
        UserSession.Guest,
        is UserSession.Authenticated -> Unit
    }

    val navController = rememberNavController()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    // Continuous 0f (collapsed) .. 1f (expanded) physics progress for silky 1:1 Now Playing sheet
    val sheetProgress = remember { Animatable(0f) }
    val sheetSpringSpec = remember {
        spring<Float>(
            dampingRatio = 0.88f,
            stiffness = 340f
        )
    }

    fun expandPlayer() {
        scope.launch {
            sheetProgress.animateTo(1f, animationSpec = sheetSpringSpec)
        }
    }

    fun collapsePlayer(initialVelocityNormalized: Float = 0f) {
        scope.launch {
            sheetProgress.animateTo(
                targetValue = 0f,
                animationSpec = spring(dampingRatio = 0.90f, stiffness = 360f),
                initialVelocity = initialVelocityNormalized
            )
        }
    }

    val networkViewModel: NetworkViewModel = hiltViewModel()
    val isOnline by networkViewModel.isOnline.collectAsState()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route
    val hideChrome = currentRoute?.startsWith("ytmusic-login") == true ||
        currentRoute == "diagnostics-logs"

    BackHandler(enabled = sheetProgress.value > 0.05f) {
        collapsePlayer()
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(PureBlack)
    ) {
        val fullHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        val progress = sheetProgress.value.coerceIn(0f, 1f)

        val bgScale = 1f - 0.055f * progress
        val bgCorner = (26f * progress).dp
        val chromeSlidePx = with(density) { 44.dp.toPx() } * progress
        val chromeAlpha = (1f - progress * 2.1f).coerceIn(0f, 1f)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = bgScale
                    scaleY = bgScale
                    shape = RoundedCornerShape(bgCorner)
                    clip = progress > 0.01f
                    transformOrigin = TransformOrigin(0.5f, 0.5f)
                }
        ) {
            Scaffold(
                containerColor = PureBlack,
                topBar = {
                    if (!hideChrome) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .statusBarsPadding()
                        ) {
                            if (!isOnline) {
                                OfflineBanner(onRetry = { networkViewModel.recheck() })
                            }
                            if (sleepTimerActive && sleepTimerRemainingMs > 0) {
                                SleepTimerBanner(
                                    remainingMs = sleepTimerRemainingMs,
                                    onCancel = onCancelSleepTimer
                                )
                            }
                        }
                    }
                }
            ) { innerPadding ->
                CompositionLocalProvider(
                    LocalBottomOverlayPadding provides if (hideChrome) 0.dp else 168.dp
                ) {
                    HarmixNavHost(
                        navController = navController,
                        playTrack = playTrack,
                        onPlayQueue = onPlayQueue,
                        isGuest = isGuest,
                        username = (sessionState as? UserSession.Authenticated)?.username,
                        onSignIn = onSignIn,
                        onSignOut = onSignOut,
                        onPlayNext = onPlayNext,
                        onAddToQueue = onAddToQueue,
                        onAddToPlaylistRequest = onAddToPlaylistRequest,
                        likedUrls = likedUrls,
                        onToggleLike = onToggleLikeForItem,
                        onOpenSettings = { navController.navigate("settings") },
                        onOpenListeningHistory = { navController.navigate("listening-history") },
                        onOpenYtMusicLogin = { clearCookies ->
                            navController.navigate("ytmusic-login?clearCookies=$clearCookies")
                        },
                        metadataRepository = metadataRepository,
                        modifier = if (hideChrome) {
                            Modifier.fillMaxSize()
                        } else {
                            Modifier
                                .fillMaxSize()
                                .padding(top = innerPadding.calculateTopPadding())
                        }
                    )
                }
            }

            // Truly floating translucent Mini-Player + Bottom Navigation overlay (no solid black backing)
            if (!hideChrome) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(BottomEdgeFadeBrush)
                        .navigationBarsPadding()
                        .padding(top = 12.dp, bottom = 8.dp)
                        .graphicsLayer {
                            translationY = chromeSlidePx
                            alpha = chromeAlpha
                        }
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        MiniPlayer(
                            songTitle = currentSongTitle,
                            artist = currentArtist,
                            artworkUrl = currentArtworkUrl,
                            isPlaying = isPlaying,
                            isBuffering = isBuffering,
                            canSkipNext = canSkipNext,
                            canSkipPrevious = canSkipPrevious,
                            onPlayPauseClick = onPlayPauseClick,
                            onSkipNext = onSkipNext,
                            onSkipPrevious = onSkipPrevious,
                            onExpandClick = ::expandPlayer,
                            onDragUpDelta = { deltaY ->
                                val next = (sheetProgress.value - deltaY / fullHeightPx).coerceIn(0f, 1f)
                                scope.launch { sheetProgress.snapTo(next) }
                            },
                            onDragUpEnd = { velocityY ->
                                if (velocityY < -700f || sheetProgress.value > 0.22f) {
                                    val normVel = (-velocityY / fullHeightPx).coerceIn(-6f, 6f)
                                    scope.launch {
                                        sheetProgress.animateTo(
                                            1f,
                                            animationSpec = sheetSpringSpec,
                                            initialVelocity = normVel
                                        )
                                    }
                                } else {
                                    collapsePlayer()
                                }
                            }
                        )
                        HarmixBottomBar(
                            navController = navController,
                            isGuest = isGuest
                        )
                    }
                }
            }

            // Soft darkening scrim over main app while Now Playing rises
            if (progress > 0.005f) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(PureBlack.copy(alpha = 0.55f * progress))
                )
            }
        }

        // Continuous physics-driven Now Playing sheet
        if (progress > 0.001f) {
            val sheetCorner = (34f * (1f - progress)).dp
            val sheetScale = 0.96f + 0.04f * progress

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationY = fullHeightPx * (1f - progress)
                        scaleX = sheetScale
                        scaleY = sheetScale
                        shape = RoundedCornerShape(
                            topStart = sheetCorner,
                            topEnd = sheetCorner
                        )
                        clip = progress < 0.995f
                        transformOrigin = TransformOrigin(0.5f, 0f)
                    }
            ) {
                FullScreenPlayerScreen(
                    songTitle = currentSongTitle,
                    artist = currentArtist,
                    artworkUrl = currentArtworkUrl,
                    isPlaying = isPlaying,
                    isBuffering = isBuffering,
                    currentPositionMs = currentPositionMs,
                    durationMs = durationMs,
                    canSkipNext = canSkipNext,
                    canSkipPrevious = canSkipPrevious,
                    isGuest = isGuest,
                    isLiked = isLiked,
                    isShuffleOn = isShuffleOn,
                    repeatMode = repeatMode,
                    onToggleLike = onToggleLike,
                    onToggleShuffle = onToggleShuffle,
                    onCycleRepeat = onCycleRepeat,
                    queueItems = queueItems,
                    lyricsResult = lyricsResult,
                    onPlayPauseClick = onPlayPauseClick,
                    onSkipNext = onSkipNext,
                    onSkipPrevious = onSkipPrevious,
                    onSeekTo = onSeekTo,
                    onAddCurrentTrackToPlaylistRequest = {
                        currentTrackForPlaylist?.let { onAddToPlaylistRequest(it) }
                    },
                    onQueueItemClick = onQueueItemClick,
                    onQueueItemRemove = onQueueItemRemove,
                    onMoveQueueItemToNext = onMoveQueueItemToNext,
                    likedUrls = likedUrls,
                    onToggleLikeForItem = onToggleLikeForItem,
                    isLoadingMoreQueue = isLoadingMoreQueue,
                    onLoadMoreQueue = onLoadMoreQueue,
                    onPlayNext = onPlayNext,
                    onAddToQueue = onAddToQueue,
                    onAddToPlaylistRequest = onAddToPlaylistRequest,
                    onLyricsClick = onLyricsClick,
                    onSelectLyricsProvider = onSelectLyricsProvider,
                    playbackSpeed = playbackSpeed,
                    onPlaybackSpeedChange = onPlaybackSpeedChange,
                    onSetSleepTimer = onSetSleepTimer,
                    sleepTimerActive = sleepTimerActive,
                    sleepTimerRemainingMs = sleepTimerRemainingMs,
                    onCancelSleepTimer = onCancelSleepTimer,
                    visualizerBandsFlow = visualizerBandsFlow,
                    onCollapse = { collapsePlayer() },
                    onDragDelta = { deltaY ->
                        val next = (sheetProgress.value - deltaY / fullHeightPx).coerceIn(0f, 1f)
                        scope.launch { sheetProgress.snapTo(next) }
                    },
                    onDragEnd = { velocityY ->
                        val shouldDismiss = velocityY > 850f || sheetProgress.value < 0.72f
                        if (shouldDismiss) {
                            val normVel = (-velocityY / fullHeightPx).coerceIn(-6f, 0f)
                            collapsePlayer(initialVelocityNormalized = normVel)
                        } else {
                            expandPlayer()
                        }
                    }
                )
            }
        }
    }

    if (playlistDialogTarget != null) {
        PlaylistSelectionDialog(
            isGuest = isGuest,
            isYtMusicConnected = isYtMusicConnected,
            playlists = playlists,
            ytMusicPlaylists = ytMusicPlaylists,
            onDismiss = onDismissPlaylistDialog,
            onSelectPlaylist = onSelectPlaylistForTarget,
            onCreateAndSelect = onCreatePlaylistForTarget,
            onSelectYtPlaylist = onSelectYtPlaylistForTarget,
            onCreateYtAndSelect = onCreateYtPlaylistForTarget,
            onConnectYtMusic = {
                onDismissPlaylistDialog()
                navController.navigate("ytmusic-login?clearCookies=false")
            }
        )
    }
}

private enum class MiniDragAxis { NONE, HORIZONTAL, VERTICAL }

@Composable
private fun MiniPlayer(
    songTitle: String,
    artist: String,
    artworkUrl: String?,
    isPlaying: Boolean,
    isBuffering: Boolean,
    canSkipNext: Boolean,
    canSkipPrevious: Boolean,
    onPlayPauseClick: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onExpandClick: () -> Unit,
    onDragUpDelta: (Float) -> Unit = {},
    onDragUpEnd: (velocityY: Float) -> Unit = {}
) {
    val idle = songTitle == "Nothing playing"
    val shape = RoundedCornerShape(22.dp)
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val swipeOffsetX = remember { Animatable(0f) }
    val skipThresholdPx = with(density) { 72.dp.toPx() }
    val maxDragPx = with(density) { 108.dp.toPx() }

    val swipeRatio = (abs(swipeOffsetX.value) / skipThresholdPx).coerceIn(0f, 1f)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp)
            .height(68.dp)
            .clip(shape)
            .background(FloatingMiniPlayerBrush)
            .border(BorderStroke(1.dp, GlassSpecularBorder), shape)
            .pointerInput(idle, canSkipNext, canSkipPrevious) {
                val velocityTracker = VelocityTracker()
                var axis = MiniDragAxis.NONE
                var accumX = 0f
                var accumY = 0f

                detectDragGestures(
                    onDragStart = {
                        velocityTracker.resetTracking()
                        axis = MiniDragAxis.NONE
                        accumX = 0f
                        accumY = 0f
                    },
                    onDrag = { change, dragAmount ->
                        accumX += dragAmount.x
                        accumY += dragAmount.y
                        if (axis == MiniDragAxis.NONE && (abs(accumX) > 10f || abs(accumY) > 10f)) {
                            axis = if (!idle && abs(accumX) > abs(accumY) * 1.15f) {
                                MiniDragAxis.HORIZONTAL
                            } else {
                                MiniDragAxis.VERTICAL
                            }
                        }

                        when (axis) {
                            MiniDragAxis.HORIZONTAL -> {
                                change.consume()
                                velocityTracker.addPosition(change.uptimeMillis, change.position)
                                val nextX = (swipeOffsetX.value + dragAmount.x * 0.72f)
                                    .coerceIn(-maxDragPx, maxDragPx)
                                scope.launch { swipeOffsetX.snapTo(nextX) }
                            }
                            MiniDragAxis.VERTICAL -> {
                                if (dragAmount.y < 0f || accumY < 0f) {
                                    change.consume()
                                    velocityTracker.addPosition(change.uptimeMillis, change.position)
                                    onDragUpDelta(dragAmount.y)
                                }
                            }
                            MiniDragAxis.NONE -> Unit
                        }
                    },
                    onDragEnd = {
                        val vel = velocityTracker.calculateVelocity()
                        when (axis) {
                            MiniDragAxis.HORIZONTAL -> {
                                val dx = swipeOffsetX.value
                                val vx = vel.x
                                if ((dx <= -skipThresholdPx || vx < -650f) && canSkipNext) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSkipNext()
                                } else if ((dx >= skipThresholdPx || vx > 650f) && canSkipPrevious) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSkipPrevious()
                                }
                                scope.launch {
                                    swipeOffsetX.animateTo(
                                        0f,
                                        animationSpec = spring(dampingRatio = 0.75f, stiffness = 420f)
                                    )
                                }
                            }
                            MiniDragAxis.VERTICAL -> {
                                onDragUpEnd(vel.y)
                            }
                            MiniDragAxis.NONE -> Unit
                        }
                        axis = MiniDragAxis.NONE
                    },
                    onDragCancel = {
                        if (axis == MiniDragAxis.HORIZONTAL) {
                            scope.launch { swipeOffsetX.animateTo(0f) }
                        } else if (axis == MiniDragAxis.VERTICAL) {
                            onDragUpEnd(0f)
                        }
                        axis = MiniDragAxis.NONE
                    }
                )
            }
            .clickable(onClick = onExpandClick)
            .testTag("mini_player_bar")
    ) {
        // Subtle directional swipe indicators behind the sliding track row
        if (swipeOffsetX.value > 12f && canSkipPrevious) {
            Icon(
                imageVector = Icons.Filled.SkipPrevious,
                contentDescription = "Previous track",
                tint = Ivory.copy(alpha = (0.35f + 0.65f * swipeRatio)),
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 18.dp)
                    .size(24.dp)
            )
        } else if (swipeOffsetX.value < -12f && canSkipNext) {
            Icon(
                imageVector = Icons.Filled.SkipNext,
                contentDescription = "Next track",
                tint = Ivory.copy(alpha = (0.35f + 0.65f * swipeRatio)),
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 68.dp)
                    .size(24.dp)
            )
        }

        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .offset { IntOffset(swipeOffsetX.value.roundToInt(), 0) },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Artwork(artworkUrl, songTitle, modifier = Modifier.size(48.dp))
                Column(modifier = Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(
                        text = songTitle,
                        color = if (idle) Slate else Ivory,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!idle) {
                        Text(
                            text = artist.ifBlank { "Unknown artist" },
                            color = SoftGrey,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (isBuffering && !isPlaying) {
                CircularProgressIndicator(
                    color = Ivory,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(Modifier.size(12.dp))
            } else {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(Ivory)
                        .clickable(onClick = onPlayPauseClick)
                        .testTag("mini_player_play_pause"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = if (isPlaying) "Pause" else "Play",
                        tint = PureBlack
                    )
                }
            }
        }
    }
}

@Composable
private fun HarmixBottomBar(
    navController: androidx.navigation.NavHostController,
    isGuest: Boolean
) {
    val items = bottomNavItemsFor(isGuest)
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination
    val shape = RoundedCornerShape(26.dp)

    val currentRoute = currentDestination?.route
    val activeTabRoute = when {
        currentRoute == null -> null
        currentRoute.startsWith("artist") -> HarmixDestination.Home.route
        currentRoute.startsWith("playlist") || currentRoute.startsWith("ytplaylist") -> HarmixDestination.Library.route
        currentRoute == "listening-history" ||
            currentRoute == "settings" ||
            currentRoute.startsWith("ytmusic-login") -> HarmixDestination.Account.route
        items.any { it.route == currentRoute } -> currentRoute
        else -> null
    }

    var selectedIndex by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(activeTabRoute, items.size) {
        if (activeTabRoute != null) {
            val found = items.indexOfFirst { it.route == activeTabRoute }
            if (found >= 0) {
                selectedIndex = found
            }
        }
    }

    val animatedIndex by animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = spring(
            dampingRatio = 0.85f,
            stiffness = 380f
        ),
        label = "tab_slide"
    )

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp)
            .height(68.dp)
            .clip(shape)
            .background(FloatingNavBarBrush)
            .border(BorderStroke(1.dp, GlassSpecularBorder), shape)
            .padding(horizontal = 6.dp, vertical = 5.dp)
    ) {
        val tabWidth = maxWidth / items.size

        Box(
            modifier = Modifier
                .offset(x = tabWidth * animatedIndex)
                .width(tabWidth)
                .fillMaxHeight()
                .padding(horizontal = 6.dp, vertical = 3.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(GlassTabPillBrush)
                .border(BorderStroke(1.dp, GlassTabPillBorder), RoundedCornerShape(18.dp))
        )

        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            items.forEachIndexed { index, destination ->
                val selected = selectedIndex == index
                val textColor by animateColorAsState(
                    targetValue = if (selected) Ivory else SoftGrey.copy(alpha = 0.50f),
                    animationSpec = tween(durationMillis = 200),
                    label = "tab_text_color"
                )
                val iconTint by animateColorAsState(
                    targetValue = if (selected) Ivory else SoftGrey.copy(alpha = 0.50f),
                    animationSpec = tween(durationMillis = 200),
                    label = "tab_icon_color"
                )

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(18.dp))
                        .clickable {
                            selectedIndex = index
                            val isReclickingActiveTabSubroute =
                                activeTabRoute == destination.route && currentRoute != destination.route
                            if (currentRoute == destination.route) {
                                // Already at root of this tab
                            } else if (isReclickingActiveTabSubroute) {
                                navController.popBackStack(destination.route, inclusive = false)
                            } else if (destination == HarmixDestination.Home) {
                                // Always pop cleanly to Home root so Home can never get wedged on another tab
                                val popped = navController.popBackStack(HarmixDestination.Home.route, inclusive = false)
                                if (!popped) {
                                    navController.navigate(HarmixDestination.Home.route) {
                                        popUpTo(navController.graph.findStartDestination().id) {
                                            saveState = true
                                        }
                                        launchSingleTop = true
                                        restoreState = false
                                    }
                                }
                            } else {
                                navController.navigate(destination.route) {
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            }
                        }
                        .padding(vertical = 4.dp)
                        .testTag("bottom_tab_${destination.route}"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        destination.icon,
                        contentDescription = destination.label,
                        tint = iconTint,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = destination.label,
                        color = textColor,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }
        }
    }
}
