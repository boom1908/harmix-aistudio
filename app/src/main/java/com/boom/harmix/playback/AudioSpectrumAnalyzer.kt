@file:OptIn(UnstableApi::class)

package com.boom.harmix.playback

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
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Real-time PCM audio spectrum analyzer tapped directly from ExoPlayer's decoded
 * audio pipeline via [TeeAudioProcessor.AudioBufferSink] — zero microphone permissions.
 *
 * Tuned for high sensitivity and crisp musical accuracy:
 * - Logarithmic 32-band mapping from 35 Hz to 14.5 kHz so kick drums, basslines,
 *   vocals, guitars, and hi-hats all register clearly across the waveform.
 * - Adaptive perceptual loudness tracking (soft AGC) so both quiet acoustic intros
 *   and loud mastered choruses produce expressive, accurate motion without flatlining.
 * - Snappy transient attack with smooth, natural decay at ~50 fps.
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
    private var lastEmitTimeMs: Long = 0L

    @Volatile
    private var playbackActive: Boolean = false

    // Circular mono sample ring buffer owned by ExoPlayer's audio thread
    private val ringBuffer = FloatArray(FFT_SIZE)
    private var ringWriteIndex = 0
    private var samplesCollected = 0

    // Reusable FFT scratch buffers (zero allocation per audio frame)
    private val fftReal = FloatArray(FFT_SIZE)
    private val fftImag = FloatArray(FFT_SIZE)
    private val smoothedBands = FloatArray(BAND_COUNT)
    private val hannWindow = FloatArray(FFT_SIZE) { i ->
        (0.5 * (1.0 - cos(2.0 * PI * i / (FFT_SIZE - 1)))).toFloat()
    }

    // Adaptive peak-level tracker (in dB) so quiet passages stay vivid and loud tracks stay punchy
    private var adaptiveCeilingDb: Float = -14f

    // Precomputed bit-reversal table and twiddle factors for fast radix-2 FFT
    private val bitReversed = IntArray(FFT_SIZE).also { table ->
        val bits = Integer.numberOfTrailingZeros(FFT_SIZE)
        for (i in 0 until FFT_SIZE) {
            table[i] = Integer.reverse(i) ushr (32 - bits)
        }
    }

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        this.sampleRateHz = sampleRateHz.coerceAtLeast(8_000)
        this.channelCount = channelCount.coerceAtLeast(1)
        this.encoding = encoding
        ringWriteIndex = 0
        samplesCollected = 0
        adaptiveCeilingDb = -14f
        smoothedBands.fill(0f)
        _bands.value = FloatArray(BAND_COUNT)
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
        ringWriteIndex = 0
        samplesCollected = 0
        adaptiveCeilingDb = -14f
        smoothedBands.fill(0f)
        _bands.value = FloatArray(BAND_COUNT)
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        if (!playbackActive || !buffer.hasRemaining()) return

        val copy = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val channels = channelCount
        var written = 0

        when (encoding) {
            C.ENCODING_PCM_16BIT -> {
                val frameBytes = channels * 2
                while (copy.remaining() >= frameBytes) {
                    var sum = 0f
                    for (c in 0 until channels) {
                        sum += copy.short.toFloat() / 32_768f
                    }
                    ringBuffer[ringWriteIndex] = sum / channels
                    ringWriteIndex = (ringWriteIndex + 1) and FFT_MASK
                    written++
                }
            }

            C.ENCODING_PCM_FLOAT -> {
                val frameBytes = channels * 4
                while (copy.remaining() >= frameBytes) {
                    var sum = 0f
                    for (c in 0 until channels) {
                        sum += copy.float
                    }
                    ringBuffer[ringWriteIndex] = (sum / channels).coerceIn(-1f, 1f)
                    ringWriteIndex = (ringWriteIndex + 1) and FFT_MASK
                    written++
                }
            }

            else -> return
        }

        samplesCollected = min(FFT_SIZE, samplesCollected + written)
        if (samplesCollected < FFT_SIZE) return

        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastEmitTimeMs < MIN_EMIT_INTERVAL_MS) return
        lastEmitTimeMs = now

        computeAndEmitBands()
    }

    private fun computeAndEmitBands() {
        // Copy windowed mono samples in chronological order + compute RMS for transient punch
        var readIdx = ringWriteIndex
        var rmsSum = 0.0
        for (i in 0 until FFT_SIZE) {
            val sample = ringBuffer[readIdx]
            rmsSum += sample * sample
            fftReal[i] = sample * hannWindow[i]
            fftImag[i] = 0f
            readIdx = (readIdx + 1) and FFT_MASK
        }

        val rms = sqrt(rmsSum / FFT_SIZE).toFloat()
        if (rms < 0.0004f) {
            // Near-silence: gently decay to zero so the wave rests calmly
            val output = FloatArray(BAND_COUNT)
            for (b in 0 until BAND_COUNT) {
                smoothedBands[b] *= 0.65f
                if (smoothedBands[b] < 0.004f) smoothedBands[b] = 0f
                output[b] = smoothedBands[b]
            }
            _bands.value = output
            return
        }

        fftInPlace(fftReal, fftImag)

        val nyquist = sampleRateHz / 2f
        val binHz = sampleRateHz.toFloat() / FFT_SIZE
        val maxBin = FFT_SIZE / 2 - 1

        val minFreq = 35f
        val maxFreq = min(14_500f, nyquist * 0.94f)
        val logRatio = ln((maxFreq / minFreq).toDouble())

        val bandDbs = FloatArray(BAND_COUNT)
        var framePeakDb = -80f

        for (b in 0 until BAND_COUNT) {
            val f0 = (minFreq * Math.exp(logRatio * b / BAND_COUNT)).toFloat()
            val f1 = (minFreq * Math.exp(logRatio * (b + 1) / BAND_COUNT)).toFloat()
            val startBin = (f0 / binHz).toInt().coerceIn(1, maxBin)
            val endBin = max(startBin, (f1 / binHz).toInt().coerceIn(startBin, maxBin))

            // Blend peak + energy so crisp snare/hi-hat transients AND sustained chords both read cleanly
            var peakMag = 0f
            var energySum = 0f
            var count = 0
            for (k in startBin..endBin) {
                val mag = hypot(fftReal[k], fftImag[k])
                if (mag > peakMag) peakMag = mag
                energySum += mag
                count++
            }
            val avgMag = if (count > 0) energySum / count else 0f
            val combinedMag = peakMag * 0.72f + avgMag * 0.28f

            // Subtle treble presence lift (+0 dB in sub-bass up to +7.5 dB in upper vocals/air)
            val bandRatio = b.toFloat() / (BAND_COUNT - 1).coerceAtLeast(1)
            val spectralLiftDb = bandRatio.pow(0.75f) * 7.5f

            val normalizedMag = combinedMag / (FFT_SIZE / 6f)
            val db = (20.0 * log10(max(normalizedMag, 1e-6f).toDouble())).toFloat() + spectralLiftDb
            bandDbs[b] = db
            if (db > framePeakDb) framePeakDb = db
        }

        // Track song loudness smoothly: rise quickly on loud drops, relax gently on quiet verses
        val targetCeiling = framePeakDb.coerceIn(-28f, -6f)
        adaptiveCeilingDb = if (targetCeiling > adaptiveCeilingDb) {
            adaptiveCeilingDb + (targetCeiling - adaptiveCeilingDb) * 0.22f
        } else {
            adaptiveCeilingDb + (targetCeiling - adaptiveCeilingDb) * 0.03f
        }
        val floorDb = (adaptiveCeilingDb - DYNAMIC_RANGE_DB).coerceAtLeast(-66f)
        val spanDb = (adaptiveCeilingDb - floorDb).coerceAtLeast(18f)

        val output = FloatArray(BAND_COUNT)
        for (b in 0 until BAND_COUNT) {
            val linear = ((bandDbs[b] - floorDb) / spanDb).coerceIn(0f, 1f)
            // Gentle expansion below 1.0 makes subtle beats clearly visible while keeping peak headroom
            val curved = linear.pow(0.86f)
            val prev = smoothedBands[b]
            val next = if (curved > prev) {
                prev + (curved - prev) * ATTACK_ALPHA
            } else {
                prev + (curved - prev) * DECAY_ALPHA
            }
            smoothedBands[b] = next
            output[b] = next
        }

        _bands.value = output
    }

    private fun fftInPlace(real: FloatArray, imag: FloatArray) {
        val n = real.size
        for (i in 0 until n) {
            val j = bitReversed[i]
            if (j > i) {
                val tr = real[i]
                real[i] = real[j]
                real[j] = tr
                val ti = imag[i]
                imag[i] = imag[j]
                imag[j] = ti
            }
        }

        var len = 2
        while (len <= n) {
            val half = len shr 1
            val angleStep = (-2.0 * PI / len)
            val wStepR = cos(angleStep).toFloat()
            val wStepI = sin(angleStep).toFloat()

            var start = 0
            while (start < n) {
                var wr = 1f
                var wi = 0f
                for (k in 0 until half) {
                    val u = start + k
                    val v = u + half
                    val tr = wr * real[v] - wi * imag[v]
                    val ti = wr * imag[v] + wi * real[v]
                    real[v] = real[u] - tr
                    imag[v] = imag[u] - ti
                    real[u] += tr
                    imag[u] += ti

                    val nextWr = wr * wStepR - wi * wStepI
                    wi = wr * wStepI + wi * wStepR
                    wr = nextWr
                }
                start += len
            }
            len = len shl 1
        }
    }

    companion object {
        const val BAND_COUNT = 32
        private const val FFT_SIZE = 1024
        private const val FFT_MASK = FFT_SIZE - 1
        private const val MIN_EMIT_INTERVAL_MS = 20L
        private const val DYNAMIC_RANGE_DB = 42f
        private const val ATTACK_ALPHA = 0.86f
        private const val DECAY_ALPHA = 0.36f
    }
}
