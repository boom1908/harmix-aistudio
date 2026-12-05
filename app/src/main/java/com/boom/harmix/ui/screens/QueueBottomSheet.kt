package com.boom.harmix.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.boom.harmix.extractor.StreamItem
import com.boom.harmix.playback.QueueItemUi
import com.boom.harmix.ui.components.Artwork
import com.boom.harmix.ui.theme.Bone
import com.boom.harmix.ui.theme.Charcoal
import com.boom.harmix.ui.theme.EmberRed
import com.boom.harmix.ui.theme.GlassFill
import com.boom.harmix.ui.theme.GlassSpecularBorder
import com.boom.harmix.ui.theme.Ivory
import com.boom.harmix.ui.theme.PureBlack
import com.boom.harmix.ui.theme.Sand
import com.boom.harmix.ui.theme.SoftGrey
import com.boom.harmix.ui.theme.SunsetGold
import kotlinx.coroutines.launch

/**
 * Locked 80%-height "Up next" queue sheet:
 * - Expands to 80% of screen height with smooth spring physics.
 * - Body is locked so scrolling & horizontal swipe-to-remove NEVER fight vertical dismissal.
 * - Dismisses ONLY via dragging the top header zone, tapping the top scrim / close chevron,
 *   or pressing the system Back button.
 * - Non-current song cards swipe sideways to remove; all cards have a three-dots menu.
 * - Includes a "Load more" button at the end of the queue to pull fresh AutoPlay Radio tracks.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueBottomSheet(
    queueItems: List<QueueItemUi>,
    isGuest: Boolean,
    isLoadingMore: Boolean,
    onDismiss: () -> Unit,
    onItemClick: (index: Int) -> Unit,
    onRemoveItem: (index: Int) -> Unit,
    onLoadMore: () -> Unit,
    onPlayNext: (StreamItem) -> Unit,
    onAddToQueue: (StreamItem) -> Unit,
    onAddToPlaylistRequest: (StreamItem) -> Unit
) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    var optionsTarget by remember { mutableStateOf<QueueItemUi?>(null) }

    val currentIndex = queueItems.indexOfFirst { it.isCurrent }
    var didInitialScroll by remember { mutableStateOf(false) }

    // Scroll to the active track once when opening the sheet (not on every swipe removal)
    LaunchedEffect(currentIndex) {
        if (!didInitialScroll && currentIndex >= 0) {
            didInitialScroll = true
            listState.scrollToItem(index = currentIndex, scrollOffset = -120)
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val sheetHeightDp = maxHeight * 0.80f
        val sheetHeightPx = with(density) { sheetHeightDp.toPx() }.coerceAtLeast(1f)
        // 0f = fully open at 80%, sheetHeightPx = completely hidden below screen
        val offsetY = remember { Animatable(sheetHeightPx) }

        fun animateDismiss(initialVelocity: Float = 0f) {
            scope.launch {
                offsetY.animateTo(
                    targetValue = sheetHeightPx,
                    animationSpec = spring(dampingRatio = 0.90f, stiffness = 380f),
                    initialVelocity = initialVelocity
                )
                onDismiss()
            }
        }

        LaunchedEffect(Unit) {
            offsetY.animateTo(
                targetValue = 0f,
                animationSpec = spring(dampingRatio = 0.86f, stiffness = 340f)
            )
        }

        BackHandler(enabled = true) {
            if (optionsTarget != null) {
                optionsTarget = null
            } else {
                animateDismiss()
            }
        }

        val openProgress = (1f - (offsetY.value / sheetHeightPx)).coerceIn(0f, 1f)

        // Dimmed scrim over top 20% — tap to dismiss
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(PureBlack.copy(alpha = 0.62f * openProgress))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { animateDismiss() }
                )
        )

        val sheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)

        // Locked 80% height sheet container
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(sheetHeightDp)
                .graphicsLayer {
                    translationY = offsetY.value.coerceAtLeast(0f)
                }
                .clip(sheetShape)
                .background(Charcoal)
                .border(BorderStroke(1.dp, GlassSpecularBorder), sheetShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {} // Consume taps inside sheet body
                )
                .navigationBarsPadding()
                .testTag("queue_sheet_container")
        ) {
            // TOP DRAG ZONE ONLY: dragging down here slides the queue sheet away smoothly
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .pointerInput(sheetHeightPx) {
                        val velocityTracker = VelocityTracker()
                        detectVerticalDragGestures(
                            onDragStart = { velocityTracker.resetTracking() },
                            onVerticalDrag = { change, dragAmount ->
                                velocityTracker.addPosition(change.uptimeMillis, change.position)
                                change.consume()
                                val next = (offsetY.value + dragAmount).coerceIn(0f, sheetHeightPx)
                                scope.launch { offsetY.snapTo(next) }
                            },
                            onDragEnd = {
                                val vy = velocityTracker.calculateVelocity().y
                                if (vy > 750f || offsetY.value > sheetHeightPx * 0.25f) {
                                    animateDismiss(initialVelocity = vy.coerceAtLeast(0f))
                                } else {
                                    scope.launch {
                                        offsetY.animateTo(
                                            targetValue = 0f,
                                            animationSpec = spring(dampingRatio = 0.86f, stiffness = 360f)
                                        )
                                    }
                                }
                            },
                            onDragCancel = {
                                scope.launch {
                                    offsetY.animateTo(
                                        targetValue = 0f,
                                        animationSpec = spring(dampingRatio = 0.86f, stiffness = 360f)
                                    )
                                }
                            }
                        )
                    }
                    .padding(top = 10.dp, bottom = 6.dp)
                    .testTag("queue_sheet_drag_header"),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .width(42.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(Ivory.copy(alpha = 0.34f))
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 22.dp, end = 12.dp, top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Up next",
                            color = Bone,
                            fontWeight = FontWeight.Black,
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = if (queueItems.size <= 1) {
                                "Swipe tracks to remove · Drag header to close"
                            } else {
                                "${queueItems.size} tracks · Swipe sideways to remove"
                            },
                            color = SoftGrey,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = { animateDismiss() },
                        modifier = Modifier.testTag("queue_sheet_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.KeyboardArrowDown,
                            contentDescription = "Close queue",
                            tint = Ivory
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(Ivory.copy(alpha = 0.08f))
            )

            // LOCKED SCROLLABLE QUEUE LIST (never drags sheet vertically)
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp)
            ) {
                if (queueItems.isEmpty()) {
                    item {
                        Text(
                            text = "Queue is empty.",
                            color = Sand,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(horizontal = 22.dp, vertical = 18.dp)
                        )
                    }
                } else {
                    itemsIndexed(
                        items = queueItems,
                        key = { idx, item -> "${item.url.ifBlank { item.title }}_$idx" }
                    ) { _, queueItem ->
                        // Key SwipeToDismissBox per unique item so shifted rows never reuse dismissed state
                        key("${queueItem.url}_${queueItem.index}") {
                            SwipeableQueueRow(
                                item = queueItem,
                                onClick = { onItemClick(queueItem.index) },
                                onSwipeRemove = { onRemoveItem(queueItem.index) },
                                onMoreClick = { optionsTarget = queueItem }
                            )
                        }
                    }
                }

                // "Load more" radio pill right at the bottom of the queue
                item(key = "queue_load_more_footer") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(GlassFill)
                                .border(BorderStroke(1.dp, GlassSpecularBorder), CircleShape)
                                .clickable(enabled = !isLoadingMore, onClick = onLoadMore)
                                .padding(horizontal = 22.dp, vertical = 12.dp)
                                .testTag("queue_load_more_button"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (isLoadingMore) {
                                CircularProgressIndicator(
                                    color = Ivory,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Loading more songs...",
                                    color = Ivory,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Filled.Add,
                                    contentDescription = "Load more songs",
                                    tint = Ivory,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "Load more",
                                    color = Ivory,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    optionsTarget?.let { target ->
        SongOptionsBottomSheet(
            item = target.toStreamItem(),
            isGuest = isGuest,
            onDismiss = { optionsTarget = null },
            onPlayNext = onPlayNext,
            onAddToQueue = onAddToQueue,
            onAddToPlaylistRequest = onAddToPlaylistRequest,
            onRemoveFromQueue = if (!target.isCurrent) {
                { onRemoveItem(target.index) }
            } else {
                null
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeableQueueRow(
    item: QueueItemUi,
    onClick: () -> Unit,
    onSwipeRemove: () -> Unit,
    onMoreClick: () -> Unit
) {
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            if (!item.isCurrent && value != SwipeToDismissBoxValue.Settled) {
                onSwipeRemove()
                true
            } else {
                false
            }
        }
    )

    SwipeToDismissBox(
        state = dismissState,
        enableDismissFromStartToEnd = !item.isCurrent,
        enableDismissFromEndToStart = !item.isCurrent,
        backgroundContent = {
            val direction = dismissState.dismissDirection
            val bgColor by animateColorAsState(
                targetValue = if (direction == SwipeToDismissBoxValue.Settled) {
                    Color.Transparent
                } else {
                    EmberRed.copy(alpha = 0.28f)
                },
                label = "swipe_bg_color"
            )
            val alignment = if (direction == SwipeToDismissBoxValue.StartToEnd) {
                Alignment.CenterStart
            } else {
                Alignment.CenterEnd
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 14.dp, vertical = 3.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(bgColor)
                    .padding(horizontal = 20.dp),
                contentAlignment = alignment
            ) {
                if (direction != SwipeToDismissBoxValue.Settled) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = "Remove from queue",
                        tint = EmberRed,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        },
        content = {
            QueueRow(
                item = item,
                onClick = onClick,
                onMoreClick = onMoreClick
            )
        }
    )
}

@Composable
private fun QueueRow(
    item: QueueItemUi,
    onClick: () -> Unit,
    onMoreClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 3.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (item.isCurrent) GlassFill else Charcoal)
            .then(
                if (item.isCurrent) {
                    Modifier.border(BorderStroke(1.dp, GlassSpecularBorder), RoundedCornerShape(16.dp))
                } else {
                    Modifier
                }
            )
            .clickable(onClick = onClick)
            .padding(start = 8.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Artwork(item.thumbnailUrl, item.title, modifier = Modifier.size(46.dp))

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp)
        ) {
            Text(
                text = item.title,
                color = if (item.isCurrent) SunsetGold else Bone,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (item.isCurrent) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (item.artist.isNotBlank()) {
                Text(
                    text = if (item.isCurrent) "Playing now · ${item.artist}" else item.artist,
                    color = if (item.isCurrent) Ivory.copy(alpha = 0.72f) else SoftGrey,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        IconButton(
            onClick = onMoreClick,
            modifier = Modifier.testTag("queue_item_more_${item.index}")
        ) {
            Icon(
                imageVector = Icons.Filled.MoreVert,
                contentDescription = "Song options",
                tint = Sand
            )
        }
    }
}
