package com.boom.harmix.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.boom.harmix.metadata.LyricLine
import com.boom.harmix.metadata.LyricsResult
import com.boom.harmix.ui.components.KeepScreenOn
import com.boom.harmix.ui.theme.Charcoal
import com.boom.harmix.ui.theme.CoolGray
import com.boom.harmix.ui.theme.GlassFill
import com.boom.harmix.ui.theme.GlassSpecularBorder
import com.boom.harmix.ui.theme.Ivory
import com.boom.harmix.ui.theme.PureBlack
import com.boom.harmix.ui.theme.SoftGrey
import kotlin.math.abs

private val LYRICS_PROVIDERS = listOf(
    "Auto" to "auto",
    "BetterLyrics" to "betterlyrics",
    "LyricsPlus" to "lyricsplus",
    "SimpMusic" to "simpmusic",
    "LRCLIB" to "lrclib",
    "YT Music" to "ytmusic"
)

/**
 * Inline Apple Music / BitChord-style synced lyrics panel rendered directly
 * inside FullScreenPlayerScreen with smooth edge fading, word-by-word karaoke
 * glow, spring line scaling, and tap-to-seek.
 */
@Composable
fun InlineLyricsPanel(
    lyricsResult: LyricsResult?,
    selectedProviderKey: String,
    currentPositionMs: Long,
    onSelectProvider: (provider: String) -> Unit,
    onSeekTo: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    KeepScreenOn()

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp)
    ) {
        // Provider chip bar + Copy button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val activeProviderName = when (lyricsResult) {
                    is LyricsResult.Synced -> lyricsResult.provider
                    is LyricsResult.PlainOnly -> lyricsResult.provider
                    else -> ""
                }

                LYRICS_PROVIDERS.forEach { (label, key) ->
                    val isSelected = selectedProviderKey.equals(key, ignoreCase = true)
                    val isResolved = selectedProviderKey == "auto" &&
                        activeProviderName.equals(label, ignoreCase = true)
                    val chipBg by animateColorAsState(
                        targetValue = when {
                            isSelected -> Ivory
                            isResolved -> Ivory.copy(alpha = 0.22f)
                            else -> GlassFill
                        },
                        animationSpec = tween(220),
                        label = "lyrics_chip_bg"
                    )
                    val chipText by animateColorAsState(
                        targetValue = when {
                            isSelected -> PureBlack
                            isResolved -> Ivory
                            else -> SoftGrey.copy(alpha = 0.8f)
                        },
                        animationSpec = tween(220),
                        label = "lyrics_chip_text"
                    )
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(chipBg)
                            .border(
                                if (isSelected) BorderStroke(1.dp, Ivory) else BorderStroke(1.dp, GlassSpecularBorder),
                                CircleShape
                            )
                            .clickable { onSelectProvider(key) }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                            .testTag("lyrics_provider_$key")
                    ) {
                        Text(
                            text = if (isResolved && key != "auto") "$label •" else label,
                            color = chipText,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (isSelected || isResolved) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            IconButton(
                onClick = {
                    val textToCopy = when (lyricsResult) {
                        is LyricsResult.PlainOnly -> lyricsResult.text
                        is LyricsResult.Synced -> lyricsResult.lines.joinToString("\n") { it.text }
                        else -> null
                    }
                    if (!textToCopy.isNullOrBlank()) {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("Harmix Lyrics", textToCopy))
                        Toast.makeText(context, "Lyrics copied!", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, "No lyrics to copy", Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(GlassFill)
                    .border(BorderStroke(1.dp, GlassSpecularBorder), CircleShape)
                    .testTag("lyrics_copy_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.ContentCopy,
                    contentDescription = "Copy Lyrics",
                    tint = Ivory,
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        // Main lyrics viewport with smooth top & bottom fade edge masks
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .drawWithContent {
                    drawContent()
                    drawRect(
                        brush = Brush.verticalGradient(
                            0.0f to Color.Transparent,
                            0.08f to Color.Black,
                            0.88f to Color.Black,
                            1.0f to Color.Transparent
                        ),
                        blendMode = BlendMode.DstIn
                    )
                }
        ) {
            when (lyricsResult) {
                null -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(
                            color = Ivory,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(28.dp)
                        )
                        Text(
                            text = "Fetching synced lyrics...",
                            color = SoftGrey,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }

                LyricsResult.NotFound -> {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "No lyrics found",
                            color = Ivory,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Try switching providers above (BetterLyrics, LyricsPlus, LRCLIB, YT Music).",
                            color = SoftGrey,
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center
                        )
                    }
                }

                is LyricsResult.PlainOnly -> {
                    LazyColumn(
                        contentPadding = PaddingValues(top = 24.dp, bottom = 72.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        item {
                            Text(
                                text = lyricsResult.text,
                                color = Ivory.copy(alpha = 0.92f),
                                fontSize = 20.sp,
                                lineHeight = 32.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        item {
                            Spacer(Modifier.height(20.dp))
                            Text(
                                text = "Source: ${lyricsResult.provider} (unsynced)",
                                color = SoftGrey.copy(alpha = 0.55f),
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                }

                is LyricsResult.Synced -> {
                    SyncedLyricsList(
                        lines = lyricsResult.lines,
                        providerName = lyricsResult.provider,
                        currentPositionMs = currentPositionMs,
                        onSeekTo = onSeekTo
                    )
                }
            }
        }
    }
}

@Composable
private fun SyncedLyricsList(
    lines: List<LyricLine>,
    providerName: String,
    currentPositionMs: Long,
    onSeekTo: (Long) -> Unit
) {
    val listState = rememberLazyListState()
    val rows = remember(lines) { buildLyricRows(lines) }
    val activeIndex = lines.indexOfLast {
        it.text.isNotBlank() && it.timestampMs <= currentPositionMs + 120L
    }

    LaunchedEffect(activeIndex) {
        if (activeIndex >= 0) {
            val rowIndex = rows.indexOfFirst { it is LyricRow.Line && it.index == activeIndex }
            if (rowIndex >= 0) {
                // Keep the active line gently above vertical center so upcoming lines are easy to read
                listState.animateScrollToItem(
                    index = (rowIndex - 2).coerceAtLeast(0),
                    scrollOffset = 0
                )
            }
        }
    }

    if (rows.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("No synced lyrics found for this track.", color = CoolGray)
        }
        return
    }

    val hasWordSync = remember(lines) { lines.any { it.words.isNotEmpty() } }

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(top = 36.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        items(rows, key = { row ->
            when (row) {
                is LyricRow.Line -> "line-${row.index}"
                is LyricRow.Gap -> "gap-${row.startMs}-${row.endMs}"
            }
        }) { row ->
            when (row) {
                is LyricRow.Line -> {
                    val isActive = row.index == activeIndex
                    val distance = if (activeIndex < 0) 2 else abs(row.index - activeIndex)
                    val targetAlpha = when {
                        isActive -> 1.0f
                        distance == 1 -> 0.48f
                        distance == 2 -> 0.32f
                        else -> 0.22f
                    }
                    val targetScale = if (isActive) 1.04f else 0.96f

                    val animatedAlpha by animateFloatAsState(
                        targetValue = targetAlpha,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMediumLow
                        ),
                        label = "lyric_alpha_${row.index}"
                    )
                    val animatedScale by animateFloatAsState(
                        targetValue = targetScale,
                        animationSpec = spring(
                            dampingRatio = 0.82f,
                            stiffness = 340f
                        ),
                        label = "lyric_scale_${row.index}"
                    )

                    val interaction = remember { MutableInteractionSource() }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(
                                interactionSource = interaction,
                                indication = null
                            ) { onSeekTo(row.line.timestampMs) }
                            .padding(vertical = 2.dp)
                            .graphicsLayer {
                                alpha = animatedAlpha
                                scaleX = animatedScale
                                scaleY = animatedScale
                                transformOrigin = TransformOrigin(0f, 0.5f)
                            }
                    ) {
                        if (isActive && row.line.words.isNotEmpty()) {
                            WordSyncedLineText(
                                line = row.line,
                                currentPositionMs = currentPositionMs
                            )
                        } else {
                            Text(
                                text = row.line.text,
                                color = Ivory,
                                fontSize = 23.sp,
                                lineHeight = 31.sp,
                                fontWeight = if (isActive) FontWeight.ExtraBold else FontWeight.Bold,
                                textAlign = TextAlign.Start,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                is LyricRow.Gap -> InstrumentalDotsGap(row, currentPositionMs)
            }
        }

        item {
            Spacer(Modifier.height(12.dp))
            Text(
                text = buildString {
                    append("Lyrics by $providerName")
                    if (hasWordSync) append(" • Word-synced")
                    append(" • Tap any line to seek")
                },
                color = SoftGrey.copy(alpha = 0.5f),
                style = MaterialTheme.typography.labelSmall
            )
        }
    }
}

@Composable
private fun WordSyncedLineText(
    line: LyricLine,
    currentPositionMs: Long
) {
    val styled = buildAnnotatedString {
        line.words.forEach { word ->
            val wordEnd = if (word.endMs > word.startMs) word.endMs else word.startMs + 280L
            val wordAlpha = when {
                currentPositionMs >= wordEnd -> 1.0f
                currentPositionMs <= word.startMs -> 0.36f
                else -> {
                    val fraction = ((currentPositionMs - word.startMs).toFloat() /
                        (wordEnd - word.startMs).coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
                    0.36f + (0.64f * fraction)
                }
            }
            withStyle(
                SpanStyle(
                    color = Ivory.copy(alpha = wordAlpha),
                    fontWeight = FontWeight.ExtraBold
                )
            ) {
                append(word.text)
            }
        }
    }
    Text(
        text = styled,
        fontSize = 24.sp,
        lineHeight = 32.sp,
        textAlign = TextAlign.Start,
        modifier = Modifier.fillMaxWidth()
    )
}

private sealed interface LyricRow {
    data class Line(val index: Int, val line: LyricLine) : LyricRow
    data class Gap(val startMs: Long, val endMs: Long) : LyricRow
}

private fun buildLyricRows(lines: List<LyricLine>): List<LyricRow> {
    if (lines.isEmpty()) return emptyList()
    val rows = mutableListOf<LyricRow>()
    var instrumentalMarkerMs: Long? = null

    lines.forEachIndexed { index, line ->
        if (line.text.isBlank()) {
            if (instrumentalMarkerMs == null) {
                instrumentalMarkerMs = line.timestampMs
            }
            return@forEachIndexed
        }

        instrumentalMarkerMs?.let { gapStartMs ->
            val gapDurationMs = line.timestampMs - gapStartMs
            if (gapDurationMs > GAP_THRESHOLD_MS) {
                rows += LyricRow.Gap(gapStartMs, line.timestampMs)
            }
        }
        rows += LyricRow.Line(index, line)
        instrumentalMarkerMs = null
    }
    return rows
}

@Composable
private fun InstrumentalDotsGap(gap: LyricRow.Gap, currentPositionMs: Long) {
    val isInGap = currentPositionMs in gap.startMs..gap.endMs
    val progress = ((currentPositionMs - gap.startMs).toFloat() /
        (gap.endMs - gap.startMs).coerceAtLeast(1L)).coerceIn(0f, 1f)

    val pulse = rememberInfiniteTransition(label = "inst_pulse")
    val breathe by pulse.animateFloat(
        initialValue = 0.85f,
        targetValue = 1.15f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "inst_breathe"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        for (dotIndex in 0..2) {
            val dotThreshold = (dotIndex + 1) / 3f
            val dotActive = isInGap && progress >= (dotIndex / 3f)
            val fillAlpha = when {
                !isInGap -> 0.22f
                progress >= dotThreshold -> 1.0f
                dotActive -> 0.45f + 0.55f * ((progress - dotIndex / 3f) * 3f).coerceIn(0f, 1f)
                else -> 0.25f
            }
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .graphicsLayer {
                        val s = if (dotActive) breathe else 0.9f
                        scaleX = s
                        scaleY = s
                        alpha = fillAlpha
                    }
                    .clip(CircleShape)
                    .background(Ivory)
            )
        }
    }
}

private const val GAP_THRESHOLD_MS = 4_000L