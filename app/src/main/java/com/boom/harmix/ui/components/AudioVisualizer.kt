package com.boom.harmix.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.boom.harmix.playback.AudioSpectrumAnalyzer
import com.boom.harmix.ui.theme.GlassCardBrush
import com.boom.harmix.ui.theme.GlassSpecularBorder
import com.boom.harmix.ui.theme.Ivory
import com.boom.harmix.ui.theme.SoftGrey
import com.boom.harmix.ui.theme.SunsetGold
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs

private enum class VisualizerStyle(val label: String) {
    BARS("SPECTRUM"),
    MIRROR("WAVEFORM")
}

/**
 * Real-time audio-reactive spectrum visualizer for the Now Playing screen.
 *
 * Collects live FFT bands directly from [bandsFlow] (so parent screens never recompose
 * on audio frames) and interpolates smoothly at display refresh rate with peak-hold caps.
 * Tap to switch between rising Spectrum Bars and Mirrored Waveform styles.
 */
@Composable
fun AudioVisualizer(
    bandsFlow: StateFlow<FloatArray>,
    isPlaying: Boolean,
    modifier: Modifier = Modifier
) {
    val targetBands by bandsFlow.collectAsStateWithLifecycle()
    var styleIndex by rememberSaveable { mutableIntStateOf(0) }
    val style = VisualizerStyle.entries[styleIndex % VisualizerStyle.entries.size]

    val bandCount = AudioSpectrumAnalyzer.BAND_COUNT
    val displayBands = remember { FloatArray(bandCount) }
    val peakCaps = remember { FloatArray(bandCount) }
    var frameTick by remember { mutableLongStateOf(0L) }

    // Smooth 60fps frame interpolation with peak-hold gravity while playing or settling
    LaunchedEffect(isPlaying) {
        var lastNanos = 0L
        while (true) {
            val now = withFrameNanos { it }
            val dtSec = if (lastNanos == 0L) 0.016f else ((now - lastNanos) / 1_000_000_000f).coerceIn(0.004f, 0.05f)
            lastNanos = now

            val latest = bandsFlow.value
            var maxRemaining = 0f
            for (i in 0 until bandCount) {
                val target = if (isPlaying && i < latest.size) latest[i] else 0f
                val current = displayBands[i]
                val speed = if (target > current) 22f else 9.5f
                val next = current + (target - current) * (speed * dtSec).coerceIn(0f, 1f)
                displayBands[i] = if (abs(next) < 0.003f) 0f else next

                if (next >= peakCaps[i]) {
                    peakCaps[i] = next
                } else {
                    peakCaps[i] = (peakCaps[i] - 0.85f * dtSec).coerceAtLeast(next)
                }
                if (peakCaps[i] > maxRemaining) maxRemaining = peakCaps[i]
            }
            frameTick = now

            // Stop ticking completely once paused and settled to save battery
            if (!isPlaying && maxRemaining <= 0.004f) {
                displayBands.fill(0f)
                peakCaps.fill(0f)
                frameTick = now + 1L
                break
            }
        }
    }

    val shape = RoundedCornerShape(22.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(68.dp)
            .clip(shape)
            .background(GlassCardBrush)
            .border(BorderStroke(1.dp, GlassSpecularBorder), shape)
            .clickable { styleIndex = (styleIndex + 1) % VisualizerStyle.entries.size }
            .semantics { contentDescription = "Live audio visualizer. Tap to switch style." }
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .testTag("player_audio_visualizer")
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(if (isPlaying) SunsetGold else SoftGrey.copy(alpha = 0.4f))
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = style.label,
                        color = SoftGrey.copy(alpha = 0.78f),
                        fontSize = 9.sp,
                        letterSpacing = 1.6.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = "TAP STYLE",
                    color = SoftGrey.copy(alpha = 0.45f),
                    fontSize = 8.5.sp,
                    letterSpacing = 1.2.sp,
                    fontWeight = FontWeight.Medium
                )
            }

            Spacer(Modifier.height(4.dp))

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                // Read frameTick & targetBands to guarantee invalidation on active frames
                val tickGuard = frameTick + targetBands.size
                if (tickGuard == Long.MIN_VALUE) return@Canvas

                val width = size.width
                val height = size.height
                if (width <= 0f || height <= 0f) return@Canvas

                val gap = (width / (bandCount * 2.7f)).coerceIn(2.dp.toPx(), 5.dp.toPx())
                val barWidth = ((width - gap * (bandCount - 1)) / bandCount).coerceAtLeast(2.dp.toPx())
                val radius = CornerRadius(barWidth / 2f, barWidth / 2f)

                when (style) {
                    VisualizerStyle.BARS -> {
                        val barBrush = Brush.verticalGradient(
                            colors = listOf(
                                SunsetGold,
                                Ivory.copy(alpha = 0.92f),
                                Ivory.copy(alpha = 0.28f)
                            ),
                            startY = 0f,
                            endY = height
                        )
                        val minBarH = 3.dp.toPx().coerceAtMost(height)
                        for (i in 0 until bandCount) {
                            val amp = displayBands[i].coerceIn(0f, 1f)
                            val barH = (minBarH + amp * (height - minBarH - 3.dp.toPx()))
                                .coerceIn(minBarH, height)
                            val x = i * (barWidth + gap)
                            val topY = height - barH

                            drawRoundRect(
                                brush = barBrush,
                                topLeft = Offset(x, topY),
                                size = Size(barWidth, barH),
                                cornerRadius = radius
                            )

                            // Delicate floating specular peak cap
                            val peakAmp = peakCaps[i].coerceIn(0f, 1f)
                            if (peakAmp > 0.04f) {
                                val peakH = (minBarH + peakAmp * (height - minBarH - 3.dp.toPx()))
                                    .coerceIn(minBarH, height)
                                val capY = (height - peakH - 2.5.dp.toPx()).coerceAtLeast(0f)
                                drawRoundRect(
                                    color = Ivory.copy(alpha = (0.35f + 0.65f * peakAmp)),
                                    topLeft = Offset(x, capY),
                                    size = Size(barWidth, 2.dp.toPx()),
                                    cornerRadius = radius
                                )
                            }
                        }
                    }

                    VisualizerStyle.MIRROR -> {
                        val midY = height / 2f
                        // Subtle horizon centerline
                        drawLine(
                            color = Ivory.copy(alpha = 0.14f),
                            start = Offset(0f, midY),
                            end = Offset(width, midY),
                            strokeWidth = 1.dp.toPx()
                        )
                        val waveBrush = Brush.verticalGradient(
                            colors = listOf(
                                SunsetGold.copy(alpha = 0.95f),
                                Ivory.copy(alpha = 0.88f),
                                SunsetGold.copy(alpha = 0.95f)
                            ),
                            startY = 0f,
                            endY = height
                        )
                        val minHalfH = 1.5.dp.toPx()
                        val maxHalfH = (midY - 1.dp.toPx()).coerceAtLeast(minHalfH)
                        for (i in 0 until bandCount) {
                            val amp = displayBands[i].coerceIn(0f, 1f)
                            val halfH = (minHalfH + amp * (maxHalfH - minHalfH)).coerceAtMost(maxHalfH)
                            val x = i * (barWidth + gap)
                            drawRoundRect(
                                brush = waveBrush,
                                topLeft = Offset(x, midY - halfH),
                                size = Size(barWidth, halfH * 2f),
                                cornerRadius = radius
                            )
                        }
                    }
                }
            }
        }
    }
}
