package com.boom.harmix.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.boom.harmix.playback.AudioSpectrumAnalyzer
import com.boom.harmix.ui.theme.Ivory
import com.boom.harmix.ui.theme.SoftGrey
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

/**
 * Minimal, transparent mirrored audio wave visualizer driven directly by real decoded PCM
 * spectrum bands from [AudioSpectrumAnalyzer].
 *
 * Purely visual accent (no card background, no border, no text labels, no tap chrome)
 * designed to float seamlessly between the player controls and the Lyrics / Up Next pills.
 */
@Composable
fun AudioVisualizer(
    bandsFlow: StateFlow<FloatArray>,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    accentColor: Color = Ivory
) {
    val rawBands by bandsFlow.collectAsStateWithLifecycle()

    val count = AudioSpectrumAnalyzer.BAND_COUNT
    val displayLevels = remember { FloatArray(count) }
    var frameTick by remember { mutableStateOf(0L) }

    // Smooth 60 fps interpolation so fast beats feel crisp and releases glide organically
    LaunchedEffect(isPlaying) {
        var lastNanos = 0L
        while (true) {
            withFrameNanos { now ->
                val dt = if (lastNanos == 0L) 1f / 60f else ((now - lastNanos) / 1_000_000_000f).coerceIn(0.004f, 0.05f)
                lastNanos = now
                val target = rawBands
                val riseRate = (dt * 26f).coerceIn(0.18f, 0.72f)
                val fallRate = (dt * 11f).coerceIn(0.08f, 0.34f)
                var hasMotion = false
                for (i in 0 until count) {
                    val goal = if (isPlaying && i < target.size) target[i] else 0f
                    val cur = displayLevels[i]
                    val next = if (goal > cur) {
                        cur + (goal - cur) * riseRate
                    } else {
                        cur + (goal - cur) * fallRate
                    }
                    val clamped = if (next < 0.002f) 0f else next.coerceIn(0f, 1f)
                    displayLevels[i] = clamped
                    if (clamped > 0.002f) hasMotion = true
                }
                if (isPlaying || hasMotion) {
                    frameTick = now
                }
            }
        }
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(54.dp)
            .testTag("now_playing_audio_visualizer")
    ) {
        // Bind frameTick so Canvas redraws smoothly every active frame
        @Suppress("UNUSED_VARIABLE")
        val tick = frameTick

        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas

        val centerY = h * 0.5f
        val maxAmp = h * 0.46f

        // Mirror bass/low-mid energy into the center and radiate highs gently outward,
        // giving the wave a natural symmetrical silhouette that reacts tightly to every beat.
        val points = count
        val amplitudes = FloatArray(points) { i ->
            val t = i.toFloat() / (points - 1).coerceAtLeast(1)
            val distFromCenter = kotlin.math.abs(t - 0.5f) * 2f // 0 at center, 1 at edges
            // Map center -> low/mid-bass bands (0..12), outer -> mids/highs (12..31)
            val bandIdx = (distFromCenter * (count - 1) * 0.85f).toInt().coerceIn(0, count - 1)
            val neighborIdx = (bandIdx + 1).coerceAtMost(count - 1)
            val raw = displayLevels[bandIdx] * 0.7f + displayLevels[neighborIdx] * 0.3f
            // Soft cosine taper at far left/right edges so the wave floats cleanly with no hard cutoff
            val edgeWindow = sin(t * PI).toFloat().coerceAtLeast(0f)
            val sculptedWindow = 0.22f + 0.78f * edgeWindow
            val minRipple = if (isPlaying) 0.035f * edgeWindow else 0.012f * edgeWindow
            max(raw * sculptedWindow, minRipple).coerceIn(0f, 1f)
        }

        val stepX = w / (points - 1).coerceAtLeast(1)

        val upperPath = Path()
        val lowerPath = Path()
        val fillPath = Path()

        val firstYTop = centerY - amplitudes[0] * maxAmp
        val firstYBot = centerY + amplitudes[0] * maxAmp
        upperPath.moveTo(0f, firstYTop)
        lowerPath.moveTo(0f, firstYBot)
        fillPath.moveTo(0f, firstYTop)

        for (i in 1 until points) {
            val prevX = (i - 1) * stepX
            val x = i * stepX
            val midX = (prevX + x) * 0.5f

            val prevTop = centerY - amplitudes[i - 1] * maxAmp
            val curTop = centerY - amplitudes[i] * maxAmp
            upperPath.quadraticTo(prevX, prevTop, midX, (prevTop + curTop) * 0.5f)
            fillPath.quadraticTo(prevX, prevTop, midX, (prevTop + curTop) * 0.5f)

            val prevBot = centerY + amplitudes[i - 1] * maxAmp
            val curBot = centerY + amplitudes[i] * maxAmp
            lowerPath.quadraticTo(prevX, prevBot, midX, (prevBot + curBot) * 0.5f)
        }

        val lastX = (points - 1) * stepX
        val lastTop = centerY - amplitudes[points - 1] * maxAmp
        val lastBot = centerY + amplitudes[points - 1] * maxAmp
        upperPath.lineTo(lastX, lastTop)
        lowerPath.lineTo(lastX, lastBot)
        fillPath.lineTo(lastX, lastTop)
        fillPath.lineTo(lastX, lastBot)

        for (i in points - 2 downTo 0) {
            val nextX = (i + 1) * stepX
            val x = i * stepX
            val midX = (nextX + x) * 0.5f
            val nextBot = centerY + amplitudes[i + 1] * maxAmp
            val curBot = centerY + amplitudes[i] * maxAmp
            fillPath.quadraticTo(nextX, nextBot, midX, (nextBot + curBot) * 0.5f)
        }
        fillPath.lineTo(0f, firstYBot)
        fillPath.close()

        // Horizontal fade so both ends dissolve gracefully into the Now Playing backdrop
        val strokeBrush = Brush.horizontalGradient(
            colors = listOf(
                accentColor.copy(alpha = 0f),
                accentColor.copy(alpha = 0.78f),
                accentColor.copy(alpha = 0.96f),
                accentColor.copy(alpha = 0.78f),
                accentColor.copy(alpha = 0f)
            )
        )
        val fillBrush = Brush.verticalGradient(
            colors = listOf(
                accentColor.copy(alpha = 0.24f),
                accentColor.copy(alpha = 0.08f),
                accentColor.copy(alpha = 0.24f)
            )
        )

        // Subtle whisper-thin center axis line
        drawLine(
            brush = Brush.horizontalGradient(
                colors = listOf(
                    Color.Transparent,
                    SoftGrey.copy(alpha = if (isPlaying) 0.22f else 0.14f),
                    Color.Transparent
                )
            ),
            start = Offset(0f, centerY),
            end = Offset(w, centerY),
            strokeWidth = 1.dp.toPx()
        )

        // Soft glowing body between mirrored upper & lower curves
        drawPath(path = fillPath, brush = fillBrush)

        // Crisp mirrored waveform contour lines
        val stroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
        drawPath(path = upperPath, brush = strokeBrush, style = stroke)
        drawPath(path = lowerPath, brush = strokeBrush, style = stroke)
    }
}
