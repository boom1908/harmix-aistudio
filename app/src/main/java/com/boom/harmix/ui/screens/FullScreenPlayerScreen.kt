package com.boom.harmix.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import com.boom.harmix.metadata.LyricsResult
import com.boom.harmix.playback.AudioSpectrumAnalyzer
import com.boom.harmix.playback.QueueItemUi
import com.boom.harmix.ui.components.Artwork
import com.boom.harmix.ui.components.AudioVisualizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import com.boom.harmix.ui.theme.Bone
import com.boom.harmix.ui.theme.Charcoal
import com.boom.harmix.ui.theme.GlassCardBrush
import com.boom.harmix.ui.theme.GlassFill
import com.boom.harmix.ui.theme.GlassFloatingBarBrush
import com.boom.harmix.ui.theme.GlassSpecularBorder
import com.boom.harmix.ui.theme.Ivory
import com.boom.harmix.ui.theme.MidnightBlack
import com.boom.harmix.ui.theme.PureBlack
import com.boom.harmix.ui.theme.Sand
import com.boom.harmix.ui.theme.Slate
import com.boom.harmix.ui.theme.SoftGrey
import com.boom.harmix.ui.theme.SunsetGold
import java.util.concurrent.TimeUnit

@Composable
fun FullScreenPlayerScreen(
    songTitle: String,
    artist: String,
    artworkUrl: String?,
    isPlaying: Boolean,
    isBuffering: Boolean,
    currentPositionMs: Long,
    durationMs: Long,
    canSkipNext: Boolean,
    canSkipPrevious: Boolean,
    isGuest: Boolean,
    isLiked: Boolean,
    isShuffleOn: Boolean,
    repeatMode: Int,
    queueItems: List<QueueItemUi>,
    lyricsResult: LyricsResult?,
    onPlayPauseClick: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onToggleLike: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onAddCurrentTrackToPlaylistRequest: () -> Unit,
    onQueueItemClick: (index: Int) -> Unit,
    onQueueItemRemove: (index: Int) -> Unit,
    onMoveQueueItemToNext: (index: Int) -> Unit = {},
    likedUrls: Set<String> = emptySet(),
    onToggleLikeForItem: (com.boom.harmix.extractor.StreamItem) -> Unit = {},
    isLoadingMoreQueue: Boolean = false,
    onLoadMoreQueue: () -> Unit = {},
    onPlayNext: (com.boom.harmix.extractor.StreamItem) -> Unit = {},
    onAddToQueue: (com.boom.harmix.extractor.StreamItem) -> Unit = {},
    onAddToPlaylistRequest: (com.boom.harmix.extractor.StreamItem) -> Unit = {},
    onLyricsClick: () -> Unit,
    onSelectLyricsProvider: (String) -> Unit = {},
    playbackSpeed: Float,
    onPlaybackSpeedChange: (Float) -> Unit,
    onSetSleepTimer: (durationMs: Long?, endOfCurrentTrack: Boolean) -> Unit,
    sleepTimerActive: Boolean,
    sleepTimerRemainingMs: Long,
    onCancelSleepTimer: () -> Unit,
    visualizerBandsFlow: StateFlow<FloatArray> = MutableStateFlow(FloatArray(AudioSpectrumAnalyzer.BAND_COUNT)),
    onCollapse: () -> Unit,
    onDragDelta: (Float) -> Unit = {},
    onDragEnd: (velocityY: Float) -> Unit = { if (it > 800f) onCollapse() }
) {
    var isDraggingSlider by remember { mutableStateOf(false) }
    var dragPositionMs by remember { mutableFloatStateOf(0f) }
    var showQueueSheet by remember { mutableStateOf(false) }
    var showLyrics by remember { mutableStateOf(false) }
    var selectedLyricsProvider by remember { mutableStateOf("auto") }
    var showPlayerMenu by remember { mutableStateOf(false) }
    var showSleepTimerSheet by remember { mutableStateOf(false) }
    var showPlaybackSpeedSheet by remember { mutableStateOf(false) }
    val scrollState = rememberScrollState()
    val density = LocalDensity.current

    // Single continuous butter-smooth spring driving the inline Now Playing <-> Lyrics morph!
    val lyricsProgress by animateFloatAsState(
        targetValue = if (showLyrics) 1f else 0f,
        animationSpec = spring(
            dampingRatio = 0.86f,
            stiffness = 320f
        ),
        label = "lyrics_morph_progress"
    )

    // Artwork gently breathes slightly smaller when paused (Apple Music / BitChord tactile touch)
    val playScale by animateFloatAsState(
        targetValue = if (isPlaying) 1.0f else 0.94f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 280f),
        label = "art_play_scale"
    )

    BackHandler(enabled = true) {
        when {
            showQueueSheet -> showQueueSheet = false
            showLyrics -> showLyrics = false
            showPlayerMenu -> showPlayerMenu = false
            showSleepTimerSheet -> showSleepTimerSheet = false
            showPlaybackSpeedSheet -> showPlaybackSpeedSheet = false
            else -> onCollapse()
        }
    }

    // Shared drag-to-dismiss modifier attached to top handle bar (always active)
    // and main body (active when not scrolled and lyrics closed).
    val headerDragModifier = Modifier.pointerInput(Unit) {
        val velocityTracker = VelocityTracker()
        detectVerticalDragGestures(
            onDragStart = { velocityTracker.resetTracking() },
            onVerticalDrag = { change, dragAmount ->
                velocityTracker.addPosition(change.uptimeMillis, change.position)
                change.consume()
                onDragDelta(dragAmount)
            },
            onDragEnd = {
                val vy = velocityTracker.calculateVelocity().y
                onDragEnd(vy)
            },
            onDragCancel = { onDragEnd(0f) }
        )
    }

    val bodyDragModifier = Modifier.pointerInput(showLyrics, showQueueSheet) {
        if (showLyrics || showQueueSheet) return@pointerInput
        val velocityTracker = VelocityTracker()
        var draggingSheet = false
        detectVerticalDragGestures(
            onDragStart = {
                velocityTracker.resetTracking()
                draggingSheet = false
            },
            onVerticalDrag = { change, dragAmount ->
                if (scrollState.value == 0 && (dragAmount > 0f || draggingSheet)) {
                    draggingSheet = true
                    velocityTracker.addPosition(change.uptimeMillis, change.position)
                    change.consume()
                    onDragDelta(dragAmount)
                }
            },
            onDragEnd = {
                if (draggingSheet) {
                    val vy = velocityTracker.calculateVelocity().y
                    onDragEnd(vy)
                }
                draggingSheet = false
            },
            onDragCancel = {
                if (draggingSheet) onDragEnd(0f)
                draggingSheet = false
            }
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBlack)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .then(bodyDragModifier)
    ) {
        // Atmospheric top gradient glow that subtly deepens during Lyrics mode
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(440.dp)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Charcoal.copy(alpha = 0.50f + 0.15f * lyricsProgress),
                            Color.Transparent
                        )
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            // 1. Sleek grab handle + Top App Bar (always draggable to dismiss sheet 1:1)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(headerDragModifier),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Drag pill indicator
                Box(
                    modifier = Modifier
                        .padding(top = 8.dp, bottom = 2.dp)
                        .width(38.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(Ivory.copy(alpha = 0.28f))
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        IconButton(
                            onClick = onCollapse,
                            modifier = Modifier.testTag("player_collapse_button")
                        ) {
                            Icon(
                                Icons.Filled.KeyboardArrowDown,
                                contentDescription = "Collapse player",
                                tint = Bone
                            )
                        }
                    }
                    Text(
                        text = if (lyricsProgress > 0.5f) "LYRICS" else "NOW PLAYING",
                        color = Sand,
                        fontSize = 11.sp,
                        letterSpacing = 3.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(2f),
                        maxLines = 1
                    )
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (!isGuest) {
                                IconButton(onClick = onAddCurrentTrackToPlaylistRequest) {
                                    Icon(
                                        Icons.Filled.PlaylistAdd,
                                        contentDescription = "Add to playlist",
                                        tint = Sand
                                    )
                                }
                            }
                            Box {
                                IconButton(onClick = { showPlayerMenu = true }) {
                                    Icon(
                                        Icons.Filled.MoreVert,
                                        contentDescription = "Player options",
                                        tint = Sand
                                    )
                                }
                                DropdownMenu(
                                    expanded = showPlayerMenu,
                                    onDismissRequest = { showPlayerMenu = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Sleep Timer") },
                                        onClick = {
                                            showPlayerMenu = false
                                            showSleepTimerSheet = true
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Playback Speed") },
                                        onClick = {
                                            showPlayerMenu = false
                                            showPlaybackSpeedSheet = true
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 2. Main Morphing Content Stage (Player Deck <-> Inline Lyrics)
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                val stageHeight = maxHeight
                val lyricsSlideOffsetPx = with(density) { 48.dp.toPx() }
                val playerExitOffsetPx = with(density) { 36.dp.toPx() }

                // ---- LAYER A: Standard Artwork + Frosted Glass Controls Deck ----
                if (lyricsProgress < 0.99f) {
                    val playerAlpha = (1f - lyricsProgress * 1.45f).coerceIn(0f, 1f)
                    val playerScale = 1f - 0.06f * lyricsProgress
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(scrollState)
                            .padding(horizontal = 22.dp)
                            .graphicsLayer {
                                alpha = playerAlpha
                                scaleX = playerScale
                                scaleY = playerScale
                                translationY = -playerExitOffsetPx * lyricsProgress
                                transformOrigin = TransformOrigin(0.5f, 0.15f)
                            }
                    ) {
                        val artCorner by animateDpAsState(
                            targetValue = lerp(28.dp, 18.dp, lyricsProgress),
                            label = "art_corner"
                        )
                        Artwork(
                            url = artworkUrl,
                            contentDescription = songTitle,
                            shape = RoundedCornerShape(artCorner),
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(1f)
                                .padding(top = 6.dp)
                                .graphicsLayer {
                                    scaleX = playScale
                                    scaleY = playScale
                                }
                                .border(
                                    BorderStroke(1.dp, GlassSpecularBorder),
                                    RoundedCornerShape(artCorner)
                                )
                        )

                        // Frosted Glass Controls Deck
                        val deckShape = RoundedCornerShape(28.dp)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 18.dp)
                                .clip(deckShape)
                                .background(GlassCardBrush)
                                .border(BorderStroke(1.dp, GlassSpecularBorder), deckShape)
                                .padding(18.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = songTitle,
                                        color = Bone,
                                        style = MaterialTheme.typography.headlineSmall,
                                        fontWeight = FontWeight.Black,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = artist.ifBlank { "Unknown artist" },
                                        color = Sand,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(top = 4.dp)
                                    )
                                }
                                if (!isGuest) {
                                    IconButton(onClick = onToggleLike) {
                                        Icon(
                                            imageVector = if (isLiked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                                            contentDescription = if (isLiked) "Remove from liked songs" else "Add to liked songs",
                                            tint = if (isLiked) SunsetGold else Sand
                                        )
                                    }
                                }
                            }

                            val sliderPosition = if (isDraggingSlider) dragPositionMs else currentPositionMs.toFloat()
                            val sliderMax = durationMs.coerceAtLeast(1L).toFloat()

                            Slider(
                                value = sliderPosition.coerceIn(0f, sliderMax),
                                onValueChange = { isDraggingSlider = true; dragPositionMs = it },
                                onValueChangeFinished = { onSeekTo(dragPositionMs.toLong()); isDraggingSlider = false },
                                valueRange = 0f..sliderMax,
                                colors = SliderDefaults.colors(
                                    thumbColor = Ivory,
                                    activeTrackColor = Ivory,
                                    inactiveTrackColor = Slate.copy(alpha = 0.35f)
                                ),
                                modifier = Modifier.padding(top = 8.dp)
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    formatMillis(sliderPosition.toLong()),
                                    color = SoftGrey,
                                    style = MaterialTheme.typography.labelSmall
                                )
                                Text(
                                    formatMillis(durationMs),
                                    color = SoftGrey,
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(onClick = onToggleShuffle) {
                                    Icon(
                                        Icons.Filled.Shuffle,
                                        contentDescription = "Shuffle",
                                        tint = if (isShuffleOn) Ivory else Slate
                                    )
                                }
                                IconButton(onClick = onSkipPrevious, enabled = canSkipPrevious) {
                                    Icon(
                                        Icons.Filled.SkipPrevious,
                                        contentDescription = "Previous",
                                        tint = if (canSkipPrevious) Ivory else Slate.copy(alpha = 0.4f),
                                        modifier = Modifier.size(34.dp)
                                    )
                                }

                                Box(
                                    modifier = Modifier
                                        .size(68.dp)
                                        .clip(CircleShape)
                                        .background(Ivory)
                                        .clickable(
                                            enabled = !(isBuffering && !isPlaying),
                                            onClick = onPlayPauseClick
                                        )
                                        .testTag("player_play_pause_button"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (isBuffering && !isPlaying) {
                                        CircularProgressIndicator(
                                            color = PureBlack,
                                            strokeWidth = 3.dp,
                                            modifier = Modifier.size(26.dp)
                                        )
                                    } else {
                                        Icon(
                                            imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                            contentDescription = if (isPlaying) "Pause" else "Play",
                                            tint = PureBlack,
                                            modifier = Modifier.size(34.dp)
                                        )
                                    }
                                }

                                IconButton(onClick = onSkipNext, enabled = canSkipNext) {
                                    Icon(
                                        Icons.Filled.SkipNext,
                                        contentDescription = "Next",
                                        tint = if (canSkipNext) Ivory else Slate.copy(alpha = 0.4f),
                                        modifier = Modifier.size(34.dp)
                                    )
                                }
                                IconButton(onClick = onCycleRepeat) {
                                    Icon(
                                        imageVector = if (repeatMode == REPEAT_ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat,
                                        contentDescription = "Repeat",
                                        tint = if (repeatMode == REPEAT_OFF) Slate else Ivory
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(12.dp))

                        AudioVisualizer(
                            bandsFlow = visualizerBandsFlow,
                            isPlaying = isPlaying
                        )

                        Spacer(Modifier.height(10.dp))
                    }
                }

                // ---- LAYER B: Compact Morphing Header + Inline Word-Synced Lyrics ----
                if (lyricsProgress > 0.01f) {
                    val lyricsAlpha = ((lyricsProgress - 0.12f) / 0.88f).coerceIn(0f, 1f)
                    val headerScale = 0.92f + 0.08f * lyricsProgress
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                alpha = lyricsAlpha
                            }
                    ) {
                        // Compact docked artwork + title + quick Play/Pause pill (tap art to close lyrics!)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 6.dp)
                                .graphicsLayer {
                                    scaleX = headerScale
                                    scaleY = headerScale
                                    translationY = -18f * (1f - lyricsProgress)
                                }
                                .clip(RoundedCornerShape(20.dp))
                                .background(GlassFloatingBarBrush)
                                .border(BorderStroke(1.dp, GlassSpecularBorder), RoundedCornerShape(20.dp))
                                .clickable { showLyrics = false }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Artwork(
                                url = artworkUrl,
                                contentDescription = songTitle,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .size(48.dp)
                                    .border(BorderStroke(1.dp, GlassSpecularBorder), RoundedCornerShape(12.dp))
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = songTitle,
                                    color = Ivory,
                                    fontWeight = FontWeight.Bold,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = artist.ifBlank { "Unknown artist" },
                                    color = SoftGrey,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(Ivory)
                                    .clickable(onClick = onPlayPauseClick),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                    contentDescription = if (isPlaying) "Pause" else "Play",
                                    tint = PureBlack,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        Spacer(Modifier.height(6.dp))

                        InlineLyricsPanel(
                            lyricsResult = lyricsResult,
                            selectedProviderKey = selectedLyricsProvider,
                            currentPositionMs = currentPositionMs,
                            onSelectProvider = { key ->
                                selectedLyricsProvider = key
                                onSelectLyricsProvider(key)
                            },
                            onSeekTo = onSeekTo,
                            modifier = Modifier
                                .weight(1f)
                                .graphicsLayer {
                                    translationY = lyricsSlideOffsetPx * (1f - lyricsProgress)
                                }
                        )
                    }
                }
            }

            // 3. Anchored Bottom Action Pill Bar (Up next / Lyrics toggle) — smooth active state morph
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(CircleShape)
                        .background(GlassFill)
                        .border(BorderStroke(1.dp, GlassSpecularBorder), CircleShape)
                        .clickable { showQueueSheet = true }
                        .padding(vertical = 13.dp)
                        .testTag("player_up_next_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Text("Up next", color = Ivory, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }

                val lyricsPillBg by animateColorAsState(
                    targetValue = if (showLyrics) Ivory else GlassFill,
                    animationSpec = tween(260),
                    label = "lyrics_pill_bg"
                )
                val lyricsPillText by animateColorAsState(
                    targetValue = if (showLyrics) PureBlack else Ivory,
                    animationSpec = tween(260),
                    label = "lyrics_pill_text"
                )

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(CircleShape)
                        .background(lyricsPillBg)
                        .border(
                            if (showLyrics) BorderStroke(1.dp, Ivory) else BorderStroke(1.dp, GlassSpecularBorder),
                            CircleShape
                        )
                        .clickable {
                            val opening = !showLyrics
                            showLyrics = opening
                            if (opening) {
                                onLyricsClick()
                            }
                        }
                        .padding(vertical = 13.dp)
                        .testTag("player_lyrics_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (showLyrics) "Hide lyrics" else "Lyrics",
                        color = lyricsPillText,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }
            }
        }

        if (showQueueSheet) {
            QueueBottomSheet(
                queueItems = queueItems,
                isGuest = isGuest,
                likedUrls = likedUrls,
                isLoadingMore = isLoadingMoreQueue,
                onDismiss = { showQueueSheet = false },
                onItemClick = onQueueItemClick,
                onRemoveItem = onQueueItemRemove,
                onMoveToNext = onMoveQueueItemToNext,
                onLoadMore = onLoadMoreQueue,
                onToggleLike = onToggleLikeForItem,
                onAddToPlaylistRequest = onAddToPlaylistRequest
            )
        }
    }

    if (showSleepTimerSheet) {
        SleepTimerBottomSheet(
            onDismiss = { showSleepTimerSheet = false },
            isTimerActive = sleepTimerActive,
            remainingMs = sleepTimerRemainingMs,
            onCancel = onCancelSleepTimer,
            onApply = { durationMs, endOfCurrentTrack ->
                onSetSleepTimer(durationMs, endOfCurrentTrack)
                showSleepTimerSheet = false
            }
        )
    }

    if (showPlaybackSpeedSheet) {
        PlaybackSpeedBottomSheet(
            currentSpeed = playbackSpeed,
            onDismiss = { showPlaybackSpeedSheet = false },
            onApply = {
                onPlaybackSpeedChange(it)
                showPlaybackSpeedSheet = false
            }
        )
    }
}

private const val REPEAT_OFF = 0
private const val REPEAT_ONE = 1

private fun formatMillis(millis: Long): String {
    val totalSeconds = TimeUnit.MILLISECONDS.toSeconds(millis.coerceAtLeast(0L))
    return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}
