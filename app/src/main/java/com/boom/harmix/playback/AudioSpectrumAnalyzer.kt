@file:OptIn(UnstableApi::class)

package com.boom.harmix.playback

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Real-time PCM audio spectrum analyzer tapped directly from ExoPlayer's audio pipeline
 * via Media3's [TeeAudioProcessor].
 *
 * Requires ZERO microphone (`RECORD_AUDIO`) permissions and computes a 512-point
 * Hann-windowed Radix-2 FFT mapped logarithmically into [BAND_COUNT] perceptual frequency
 * bands (sub-bass to treble) for live audio-reactive visualization in Now Playing.
 */
@Singleton
class AudioSpectrumAnalyzer @Inject constructor() : TeeAudioProcessor.AudioBufferSink {

    private val _bands = MutableStateFlow(FloatArray(BAND_COUNT))
    val bands: StateFlow<FloatArray> = _bands.asStateFlow()

    @Volatile
    private var sampleRateHz: Int = 44_100
    @Volatile
    private var channelCount: Int = 2
    @Volatile
    private var encoding: Int = C.ENCODING_PCM_16BIT
    @Volatile
    private var playbackActive: Boolean = false

    // Ring buffer and FFT scratch arrays (accessed only on ExoPlayer's audio renderer thread)
    private val ringBuffer = FloatArray(FFT_SIZE)
    private var ringWriteIndex = 0
    private var samplesAccumulated = 0
    private var lastEmitElapsedMs = 0L

    private val fftReal = FloatArray(FFT_SIZE)
    private val fftImag = FloatArray(FFT_SIZE)
    private val smoothedBands = FloatArray(BAND_COUNT)

    private val hannWindow = FloatArray(FFT_SIZE) { i ->
        (0.5 * (1.0 - cos(2.0 * PI * i / (FFT_SIZE - 1)))).toFloat()
    }

    // Precomputed bit-reversal table and twiddle factors for fast zero-allocation FFT
    private val bitReverse = IntArray(FFT_SIZE) { i ->
        var x = i
        var rev = 0
        repeat(FFT_LOG2) {
            rev = (rev shl 1) or (x and 1)
            x = x ushr 1
        }
        rev
    }

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        this.sampleRateHz = sampleRateHz.coerceAtLeast(8_000)
        this.channelCount = channelCount.coerceAtLeast(1)
        this.encoding = encoding
        ringBuffer.fill(0f)
        ringWriteIndex = 0
        samplesAccumulated = 0
        smoothedBands.fill(0f)
        _bands.value = FloatArray(BAND_COUNT)
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        if (!playbackActive) return
        val remaining = buffer.remaining()
        if (remaining <= 0) return

        // Always read from a duplicate buffer so ExoPlayer's playback stream is untouched
        val dup = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val channels = channelCount.coerceAtLeast(1)

        when (encoding) {
            C.ENCODING_PCM_16BIT -> {
                val frameBytes = channels * 2
                val frameCount = remaining / frameBytes
                if (frameCount <= 0) return
                // Downsample stride if a single buffer is very large so we stay ultra-fast
                val step = (frameCount / FFT_SIZE).coerceAtLeast(1)
                var frame = 0
                while (frame < frameCount) {
                    val pos = dup.position() + frame * frameBytes
                    if (pos + frameBytes > dup.limit()) break
                    var mono = 0f
                    for (ch in 0 until channels) {
                        mono += dup.getShort(pos + ch * 2) / 32768f
                    }
                    mono /= channels
                    ringBuffer[ringWriteIndex] = mono
                    ringWriteIndex = (ringWriteIndex + 1) and FFT_MASK
                    samplesAccumulated++
                    frame += step
                }
            }
            C.ENCODING_PCM_FLOAT -> {
                val frameBytes = channels * 4
                val frameCount = remaining / frameBytes
                if (frameCount <= 0) return
                val step = (frameCount / FFT_SIZE).coerceAtLeast(1)
                var frame = 0
                while (frame < frameCount) {
                    val pos = dup.position() + frame * frameBytes
                    if (pos + frameBytes > dup.limit()) break
                    var mono = 0f
                    for (ch in 0 until channels) {
                        mono += dup.getFloat(pos + ch * 4)
                    }
                    mono = (mono / channels).coerceIn(-1f, 1f)
                    ringBuffer[ringWriteIndex] = mono
                    ringWriteIndex = (ringWriteIndex + 1) and FFT_MASK
                    samplesAccumulated++
                    frame += step
                }
            }
            else -> return
        }

        val now = SystemClock.elapsedRealtime()
        if (samplesAccumulated >= FFT_SIZE / 2 && now - lastEmitElapsedMs >= MIN_EMIT_INTERVAL_MS) {
            lastEmitElapsedMs = now
            computeAndPublishSpectrum()
        }
    }

    fun onPlaybackActiveChanged(isPlaying: Boolean) {
        playbackActive = isPlaying
        if (!isPlaying) {
            smoothedBands.fill(0f)
            _bands.value = FloatArray(BAND_COUNT)
        }
    }

    fun reset() {
        playbackActive = false
        smoothedBands.fill(0f)
        _bands.value = FloatArray(BAND_COUNT)
    }

    private fun computeAndPublishSpectrum() {
        // Copy ring buffer in chronological order with Hann window applied
        var idx = ringWriteIndex
        for (i in 0 until FFT_SIZE) {
            val sample = ringBuffer[idx] * hannWindow[i]
            val rev = bitReverse[i]
            fftReal[rev] = sample
            fftImag[rev] = 0f
            idx = (idx + 1) and FFT_MASK
        }

        // In-place iterative Radix-2 Cooley-Tukey FFT
        var size = 2
        while (size <= FFT_SIZE) {
            val half = size ushr 1
            val angleStep = (-2.0 * PI / size)
            val wStepR = cos(angleStep).toFloat()
            val wStepI = sin(angleStep).toFloat()

            var start = 0
            while (start < FFT_SIZE) {
                var wr = 1f
                var wi = 0f
                for (k in 0 until half) {
                    val i1 = start + k
                    val i2 = i1 + half
                    val tr = wr * fftReal[i2] - wi * fftImag[i2]
                    val ti = wr * fftImag[i2] + wi * fftReal[i2]
                    fftReal[i2] = fftReal[i1] - tr
                    fftImag[i2] = fftImag[i1] - ti
                    fftReal[i1] += tr
                    fftImag[i1] += ti

                    val nextWr = wr * wStepR - wi * wStepI
                    wi = wr * wStepI + wi * wStepR
                    wr = nextWr
                }
                start += size
            }
            size = size shl 1
        }

        // Group FFT bins logarithmically from ~45 Hz up to ~14.5 kHz into BAND_COUNT bands
        val nyquist = (sampleRateHz / 2f).coerceAtLeast(4_000f)
        val minFreq = 45f
        val maxFreq = nyquist.coerceAtMost(14_500f)
        val binHz = sampleRateHz.toFloat() / FFT_SIZE.toFloat()
        val halfBins = FFT_SIZE / 2

        val published = FloatArray(BAND_COUNT)
        for (b in 0 until BAND_COUNT) {
            val f0 = minFreq * (maxFreq / minFreq).pow(b.toFloat() / BAND_COUNT.toFloat())
            val f1 = minFreq * (maxFreq / minFreq).pow((b + 1).toFloat() / BAND_COUNT.toFloat())
            val startBin = (f0 / binHz).toInt().coerceIn(1, halfBins - 1)
            val endBin = (f1 / binHz).toInt().coerceIn(startBin, halfBins - 1)

            var energySum = 0f
            var peakMag = 0f
            val count = (endBin - startBin + 1).coerceAtLeast(1)
            for (bin in startBin..endBin) {
                val re = fftReal[bin]
                val im = fftImag[bin]
                val mag = sqrt(re * re + im * im) / (FFT_SIZE / 4f)
                energySum += mag
                if (mag > peakMag) peakMag = mag
            }
            val combinedMag = (energySum / count) * 0.55f + peakMag * 0.45f

            // Perceptual tilt gives vocals & hi-hats lively response alongside sub-bass
            val tilt = 1.0f + 0.65f * (b.toFloat() / (BAND_COUNT - 1).toFloat())
            val db = 20f * (ln((combinedMag * tilt).coerceAtLeast(1e-5f)) / LN_10)
            // Map [-52 dB .. -4 dB] into [0f .. 1f] with gentle dynamic curve
            val normalized = ((db + 52f) / 48f).coerceIn(0f, 1f).pow(1.18f)

            val prev = smoothedBands[b]
            val smooth = if (normalized > prev) {
                prev + (normalized - prev) * ATTACK_ALPHA
            } else {
                prev + (normalized - prev) * DECAY_ALPHA
            }
            smoothedBands[b] = smooth
            published[b] = smooth
        }

        _bands.value = published
    }

    companion object {
        const val BAND_COUNT = 28
        private const val FFT_SIZE = 512
        private const val FFT_LOG2 = 9
        private const val FFT_MASK = FFT_SIZE - 1
        private const val MIN_EMIT_INTERVAL_MS = 26L
        private const val ATTACK_ALPHA = 0.72f
        private const val DECAY_ALPHA = 0.28f
        private const val LN_10 = 2.3025851f
    }
}
