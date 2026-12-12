package com.example.dsp

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Process
import com.example.data.YouTubeAudioSearchClient
import com.example.model.CrossfaderCurve
import com.example.model.DeckControlMode
import com.example.model.DeckUiState
import com.example.model.MixerAudioEarsTelemetry
import com.example.model.MixerDeckId
import com.example.model.RemixDeckSettings
import com.example.model.SongMixerBetaState
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 100% local, offline 2-deck PCM audio mixer inspired by djay Pro ("Song Mixer (Beta)").
 *
 * Key architecture & performance guarantees:
 * - Decodes local audio tracks via built-in Android [MediaExtractor] + [MediaCodec] to a bounded
 *   temporary 48 kHz stereo PCM cache file streamed directly from disk via fixed `<= 16 KB`
 *   [RandomAccessFile] chunk windows (`0` full-track arrays in Java heap, `0` `mmap` address bloat).
 * - Strictly **0-byte heap allocation** inside the PCM rendering hot path ([mixBlockZeroAlloc]).
 * - **0% CPU idle parking:** When both decks pause/stop, immediately calls `AudioTrack.pause()` +
 *   `flush()` and parks the mixer thread on `Condition.await()`.
 * - All DSP parameters are sanitized against `NaN`/`Infinity` and clamped safely.
 * - Attaches the [AudioTrack] session ID to [onAudioSessionChanged] so Studio EQ's hardware
 *   `DynamicsProcessing` engine processes the live mix seamlessly.
 */
class SongMixerBetaEngine(
    private val cacheDir: File? = null,
    private val onAudioSessionChanged: ((Int) -> Unit)? = null
) {

    enum class StemSlot { DRUMS, HARMONICS, VOCALS }
    enum class EqSlot { LOW, MID, HIGH }

    /**
     * Zero-heap-allocation fixed-size (`<= 16 KB`) sliding PCM chunk reader backed by
     * [RandomAccessFile]. Streams 48 kHz stereo 16-bit PCM directly from disk without holding
     * full songs in JVM heap or reserving `MappedByteBuffer` virtual memory.
     */
    internal class PcmChunkStream {
        private var raf: RandomAccessFile? = null
        private val byteBuf = ByteArray(STREAM_CHUNK_BYTES) // 16,384 bytes = 4,096 stereo frames
        private var windowStartFrame: Int = -1
        private var windowValidFrames: Int = 0
        private var streamTotalFrames: Int = 0

        val isOpen: Boolean get() = raf != null

        fun attach(openedRaf: RandomAccessFile, totalFrames: Int) {
            raf = openedRaf
            streamTotalFrames = totalFrames.coerceAtLeast(0)
            windowStartFrame = -1
            windowValidFrames = 0
        }

        fun detach(): RandomAccessFile? {
            val prev = raf
            raf = null
            streamTotalFrames = 0
            windowStartFrame = -1
            windowValidFrames = 0
            return prev
        }

        fun readSampleL(frameIndex: Int, validLimitFrames: Int = streamTotalFrames): Float {
            val limit = min(streamTotalFrames, validLimitFrames).coerceAtLeast(1)
            val clamped = frameIndex.coerceIn(0, limit - 1)
            if (!ensureWindow(clamped, limit)) return 0f
            val byteOff = (clamped - windowStartFrame) shl 2
            val lo = byteBuf[byteOff].toInt() and 0xFF
            val hi = byteBuf[byteOff + 1].toInt() shl 8
            return ((hi or lo).toShort()) * INV_SHORT_MAX
        }

        fun readSampleR(frameIndex: Int, validLimitFrames: Int = streamTotalFrames): Float {
            val limit = min(streamTotalFrames, validLimitFrames).coerceAtLeast(1)
            val clamped = frameIndex.coerceIn(0, limit - 1)
            if (!ensureWindow(clamped, limit)) return 0f
            val byteOff = ((clamped - windowStartFrame) shl 2) + 2
            val lo = byteBuf[byteOff].toInt() and 0xFF
            val hi = byteBuf[byteOff + 1].toInt() shl 8
            return ((hi or lo).toShort()) * INV_SHORT_MAX
        }

        private fun ensureWindow(frameIndex: Int, validLimitFrames: Int): Boolean {
            val r = raf ?: return false
            if (windowStartFrame >= 0 &&
                frameIndex >= windowStartFrame &&
                frameIndex < windowStartFrame + windowValidFrames
            ) {
                return true
            }
            val loadStart = if (windowStartFrame >= 0 && frameIndex < windowStartFrame) {
                (frameIndex - (STREAM_CHUNK_FRAMES - 128)).coerceAtLeast(0)
            } else {
                (frameIndex - 16).coerceAtLeast(0)
            }
            val framesToRead = min(STREAM_CHUNK_FRAMES, validLimitFrames - loadStart).coerceAtLeast(0)
            if (framesToRead <= 0) return false
            val bytesWanted = framesToRead shl 2
            var bytesRead = 0
            try {
                r.seek(loadStart.toLong() * 4L)
                while (bytesRead < bytesWanted) {
                    val n = r.read(byteBuf, bytesRead, bytesWanted - bytesRead)
                    if (n <= 0) break
                    bytesRead += n
                }
            } catch (_: Throwable) {
                windowStartFrame = -1
                windowValidFrames = 0
                return false
            }
            val decodedFrames = bytesRead ushr 2
            if (decodedFrames <= 0) {
                windowStartFrame = -1
                windowValidFrames = 0
                return false
            }
            windowStartFrame = loadStart
            windowValidFrames = decodedFrames
            return frameIndex >= windowStartFrame && frameIndex < windowStartFrame + windowValidFrames
        }

        companion object {
            const val STREAM_CHUNK_FRAMES = 4096 // 16 KB per stream
            const val STREAM_CHUNK_BYTES = STREAM_CHUNK_FRAMES * 4 // 16,384 bytes (<= 16 KB)
        }
    }

    /**
     * Zero-allocation stereo 2nd-order RBJ biquad filter with denormal and non-finite guards.
     */
    internal class StereoBiquad {
        var b0 = 1.0f
        var b1 = 0.0f
        var b2 = 0.0f
        var a1 = 0.0f
        var a2 = 0.0f

        var z1L = 0.0f
        var z2L = 0.0f
        var z1R = 0.0f
        var z2R = 0.0f

        fun resetState() {
            z1L = 0f
            z2L = 0f
            z1R = 0f
            z2R = 0f
        }

        fun setLowPass(cutoffHz: Float, q: Float, sampleRate: Int = OUTPUT_SAMPLE_RATE) {
            val fc = sanitizeFinite(cutoffHz, 1000f).coerceIn(30f, sampleRate * 0.45f)
            val safeQ = sanitizeFinite(q, 0.7071f).coerceIn(0.4f, 4.5f)
            val w0 = 2.0 * PI * fc.toDouble() / sampleRate.toDouble()
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0 * safeQ.toDouble())
            val a0 = 1.0 + alpha
            val invA0 = 1.0 / a0
            val nb0 = (((1.0 - cosW0) * 0.5) * invA0).toFloat()
            val nb1 = ((1.0 - cosW0) * invA0).toFloat()
            val na1 = ((-2.0 * cosW0) * invA0).toFloat()
            val na2 = ((1.0 - alpha) * invA0).toFloat()
            if (nb0.isFinite() && nb1.isFinite() && na1.isFinite() && na2.isFinite()) {
                b0 = nb0
                b1 = nb1
                b2 = nb0
                a1 = na1
                a2 = na2
            } else {
                resetState()
            }
        }

        fun setHighPass(cutoffHz: Float, q: Float, sampleRate: Int = OUTPUT_SAMPLE_RATE) {
            val fc = sanitizeFinite(cutoffHz, 1000f).coerceIn(25f, sampleRate * 0.45f)
            val safeQ = sanitizeFinite(q, 0.7071f).coerceIn(0.4f, 4.5f)
            val w0 = 2.0 * PI * fc.toDouble() / sampleRate.toDouble()
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0 * safeQ.toDouble())
            val a0 = 1.0 + alpha
            val invA0 = 1.0 / a0
            val nb0 = (((1.0 + cosW0) * 0.5) * invA0).toFloat()
            val nb1 = (-(1.0 + cosW0) * invA0).toFloat()
            val na1 = ((-2.0 * cosW0) * invA0).toFloat()
            val na2 = ((1.0 - alpha) * invA0).toFloat()
            if (nb0.isFinite() && nb1.isFinite() && na1.isFinite() && na2.isFinite()) {
                b0 = nb0
                b1 = nb1
                b2 = nb0
                a1 = na1
                a2 = na2
            } else {
                resetState()
            }
        }

        fun processLeft(x: Float): Float {
            val y = b0 * x + z1L
            z1L = b1 * x - a1 * y + z2L
            z2L = b2 * x - a2 * y
            if (!y.isFinite() || !z1L.isFinite() || !z2L.isFinite()) {
                z1L = 0f
                z2L = 0f
                return 0f
            }
            if (abs(z1L) < 1e-18f) z1L = 0f
            if (abs(z2L) < 1e-18f) z2L = 0f
            return y
        }

        fun processRight(x: Float): Float {
            val y = b0 * x + z1R
            z1R = b1 * x - a1 * y + z2R
            z2R = b2 * x - a2 * y
            if (!y.isFinite() || !z1R.isFinite() || !z2R.isFinite()) {
                z1R = 0f
                z2R = 0f
                return 0f
            }
            if (abs(z1R) < 1e-18f) z1R = 0f
            if (abs(z2R) < 1e-18f) z2R = 0f
            return y
        }
    }

    /**
     * Zero-allocation, real-time 512-point Overlap-Add STFT Spectral Stem Separator
     * (50% COLA half-sine/sqrt-Hann analysis + synthesis window, 256-sample hop).
     *
     * Combines stereo center coherence `|M|^2 / (|M|^2 + |S|^2)`, 9-frame temporal / 7-bin
     * frequency HPSS median filtering, broadband percussive burst duration gating (`< 25 ms`),
     * steep `p = 4` Wiener masking + hard vocal subtraction (`gainVoc < 0.05f`), and Mid-channel
     * suppression in HRM (`220 Hz - 5.5 kHz`) to eliminate vocal & reverb bleed in DRM and HRM.
     *
     * Strictly 0-byte heap allocation during [processSampleZeroAlloc].
     */
    internal class StftStemSeparator(private val sampleRate: Int = OUTPUT_SAMPLE_RATE) {
        // Pre-computed FFT lookup tables
        private val bitRev = IntArray(STFT_SIZE)
        private val cosTable = FloatArray(STFT_HOP)
        private val sinTable = FloatArray(STFT_HOP)

        // COLA analysis/synthesis window: win[n] = sqrt(periodicHann[n]) so win[n]^2 + win[n+256]^2 = 1.0
        private val window = FloatArray(STFT_SIZE)

        // Pre-computed frequency-domain weights per bin 0..256
        private val binHzArr = FloatArray(STFT_HALF_BINS)
        private val binSubWeight = FloatArray(STFT_HALF_BINS)
        private val binHighDrumWeight = FloatArray(STFT_HALF_BINS)
        private val binVocalBandWeight = FloatArray(STFT_HALF_BINS)

        // Input shift buffers (first 256 = previous hop, last 256 = current hop being filled)
        private val inBufL = FloatArray(STFT_SIZE)
        private val inBufR = FloatArray(STFT_SIZE)

        // FFT scratch buffers (reused for L and R transforms)
        private val fftReL = FloatArray(STFT_SIZE)
        private val fftImL = FloatArray(STFT_SIZE)
        private val fftReR = FloatArray(STFT_SIZE)
        private val fftImR = FloatArray(STFT_SIZE)

        // Pre-allocated HPSS ring buffer & median scratch arrays (0 heap alloc)
        private val magHistory = FloatArray(HPSS_FRAMES * STFT_HALF_BINS)
        private val magCurrent = FloatArray(STFT_HALF_BINS)
        private val harmHpss = FloatArray(STFT_HALF_BINS)
        private val percHpss = FloatArray(STFT_HALF_BINS)
        private val tempTimeSort = FloatArray(HPSS_FRAMES)
        private val tempFreqSort = FloatArray(FREQ_MED_LEN)
        private var magHistRow: Int = 0
        private var broadbandBurstAge: Int = 0

        // Per-bin Wiener mask buffers
        private val maskDrmArr = FloatArray(STFT_HALF_BINS)
        private val maskHrmArr = FloatArray(STFT_HALF_BINS)
        private val maskVocArr = FloatArray(STFT_HALF_BINS)

        // Overlap-add output buffers (256-sample hop + 256-sample tail)
        private val olaTailL = FloatArray(STFT_HOP)
        private val olaTailR = FloatArray(STFT_HOP)
        private val outHopL = FloatArray(STFT_HOP)
        private val outHopR = FloatArray(STFT_HOP)

        // Optional isolated Mute-FX echo-send STFT buffers (only executed during active mute drop)
        private val echoFftReL = FloatArray(STFT_SIZE)
        private val echoFftImL = FloatArray(STFT_SIZE)
        private val echoFftReR = FloatArray(STFT_SIZE)
        private val echoFftImR = FloatArray(STFT_SIZE)
        private val echoOlaTailL = FloatArray(STFT_HOP)
        private val echoOlaTailR = FloatArray(STFT_HOP)
        private val echoOutHopL = FloatArray(STFT_HOP)
        private val echoOutHopR = FloatArray(STFT_HOP)

        private var hopIdx: Int = 0
        private var midDrumLowBin: Int = 3
        private var midDrumHighBin: Int = 58

        var outSampleL: Float = 0f
            private set
        var outSampleR: Float = 0f
            private set
        var outEchoSampleL: Float = 0f
            private set
        var outEchoSampleR: Float = 0f
            private set

        init {
            // Bit-reversal table for N = 512 (9 bits)
            for (i in 0 until STFT_SIZE) {
                var x = i
                var rev = 0
                for (b in 0 until STFT_LOG2) {
                    rev = (rev shl 1) or (x and 1)
                    x = x shr 1
                }
                bitRev[i] = rev
            }

            // Twiddle factors exp(-j * 2*PI * m / N) for m in 0 until N/2
            val twoPiOverN = (2.0 * PI) / STFT_SIZE.toDouble()
            for (m in 0 until STFT_HOP) {
                val angle = twoPiOverN * m.toDouble()
                cosTable[m] = cos(angle).toFloat()
                sinTable[m] = (-sin(angle)).toFloat()
            }

            // Periodic sqrt-Hann window: sin(PI * n / N)
            for (n in 0 until STFT_SIZE) {
                val hann = 0.5 * (1.0 - cos(twoPiOverN * n.toDouble()))
                window[n] = sqrt(hann.coerceAtLeast(0.0)).toFloat()
            }

            // Pre-compute static bin frequency weights
            val df = sampleRate.toFloat() / STFT_SIZE.toFloat()
            midDrumLowBin = ((200f / df).roundToInt()).coerceIn(2, STFT_HALF_BINS - 2)
            midDrumHighBin = ((5500f / df).roundToInt()).coerceIn(midDrumLowBin + 1, STFT_HALF_BINS - 1)

            for (k in 0 until STFT_HALF_BINS) {
                val binHz = k.toFloat() * df
                binHzArr[k] = binHz
                // Sub-bass drums weight (< 160 Hz full, zero by 180 Hz)
                binSubWeight[k] = when {
                    binHz <= 160f -> 1.0f
                    binHz < 180f -> (180f - binHz) / 20f
                    else -> 0.0f
                }
                // High-end hi-hats / cymbals weight (> 6.5 kHz)
                binHighDrumWeight[k] = when {
                    binHz >= 6800f -> 1.0f
                    binHz > 6300f -> (binHz - 6300f) / 500f
                    else -> 0.0f
                }
                // Vocal formant & consonant band (180 Hz - 6.5 kHz)
                binVocalBandWeight[k] = when {
                    binHz < 165f -> 0.0f
                    binHz < 185f -> (binHz - 165f) / 20f
                    binHz <= 5500f -> 1.0f
                    binHz <= 6500f -> 1.0f - 0.65f * ((binHz - 5500f) / 1000f)
                    else -> 0.0f
                }
            }
        }

        fun reset() {
            hopIdx = 0
            magHistRow = 0
            broadbandBurstAge = 0
            outSampleL = 0f
            outSampleR = 0f
            outEchoSampleL = 0f
            outEchoSampleR = 0f
            for (i in 0 until STFT_SIZE) {
                inBufL[i] = 0f
                inBufR[i] = 0f
                fftReL[i] = 0f
                fftImL[i] = 0f
                fftReR[i] = 0f
                fftImR[i] = 0f
            }
            for (i in 0 until STFT_HOP) {
                olaTailL[i] = 0f
                olaTailR[i] = 0f
                outHopL[i] = 0f
                outHopR[i] = 0f
                echoOlaTailL[i] = 0f
                echoOlaTailR[i] = 0f
                echoOutHopL[i] = 0f
                echoOutHopR[i] = 0f
            }
            for (i in 0 until magHistory.size) {
                magHistory[i] = 0f
            }
            for (k in 0 until STFT_HALF_BINS) {
                magCurrent[k] = 0f
                harmHpss[k] = 0f
                percHpss[k] = 0f
                maskDrmArr[k] = 0f
                maskHrmArr[k] = 0f
                maskVocArr[k] = 0f
            }
        }

        fun processSampleZeroAlloc(
            inL: Float,
            inR: Float,
            gainDrums: Float,
            gainHarmonics: Float,
            gainVocals: Float,
            muteFxEnabled: Boolean,
            dropDrums: Float,
            dropHarmonics: Float,
            dropVocals: Float
        ) {
            val safeL = if (inL.isFinite()) inL else 0f
            val safeR = if (inR.isFinite()) inR else 0f
            inBufL[STFT_HOP + hopIdx] = safeL
            inBufR[STFT_HOP + hopIdx] = safeR

            outSampleL = outHopL[hopIdx]
            outSampleR = outHopR[hopIdx]
            outEchoSampleL = echoOutHopL[hopIdx]
            outEchoSampleR = echoOutHopR[hopIdx]

            hopIdx++
            if (hopIdx >= STFT_HOP) {
                processHopZeroAlloc(
                    gainDrums = gainDrums,
                    gainHarmonics = gainHarmonics,
                    gainVocals = gainVocals,
                    muteFxEnabled = muteFxEnabled,
                    dropDrums = dropDrums,
                    dropHarmonics = dropHarmonics,
                    dropVocals = dropVocals
                )
                hopIdx = 0
            }
        }

        private fun sortSmallArray(arr: FloatArray, len: Int) {
            for (i in 1 until len) {
                val key = arr[i]
                var j = i - 1
                while (j >= 0 && arr[j] > key) {
                    arr[j + 1] = arr[j]
                    j--
                }
                arr[j + 1] = key
            }
        }

        private fun smoothstep(x: Float): Float {
            val t = x.coerceIn(0f, 1f)
            return t * t * (3.0f - 2.0f * t)
        }

        private fun processHopZeroAlloc(
            gainDrums: Float,
            gainHarmonics: Float,
            gainVocals: Float,
            muteFxEnabled: Boolean,
            dropDrums: Float,
            dropHarmonics: Float,
            dropVocals: Float
        ) {
            val gD = if (gainDrums.isFinite()) gainDrums.coerceIn(0f, MAX_STEM_GAIN) else 1f
            val gH = if (gainHarmonics.isFinite()) gainHarmonics.coerceIn(0f, MAX_STEM_GAIN) else 1f
            val gV = if (gainVocals.isFinite()) gainVocals.coerceIn(0f, MAX_STEM_GAIN) else 1f
            val vocHardMuted = gV < 0.05f

            // 1. Apply analysis window into FFT scratch buffers
            for (n in 0 until STFT_SIZE) {
                val w = window[n]
                fftReL[n] = inBufL[n] * w
                fftImL[n] = 0f
                fftReR[n] = inBufR[n] * w
                fftImR[n] = 0f
            }

            // 2. Forward 512-pt FFT for L and R
            fftInPlace(fftReL, fftImL)
            fftInPlace(fftReR, fftImR)

            // 3. Collect per-bin magnitudes into HPSS history & compute 9-frame temporal median H[k]
            val writeBase = magHistRow * STFT_HALF_BINS
            for (k in 0 until STFT_HALF_BINS) {
                val reL = fftReL[k]
                val imL = fftImL[k]
                val reR = fftReR[k]
                val imR = fftImR[k]
                val eL = reL * reL + imL * imL
                val eR = reR * reR + imR * imR
                val mag = sqrt(0.5f * (eL + eR))
                val safeMag = if (mag.isFinite() && mag > 1e-18f) mag else 0f
                magCurrent[k] = safeMag
                magHistory[writeBase + k] = safeMag

                for (r in 0 until HPSS_FRAMES) {
                    tempTimeSort[r] = magHistory[r * STFT_HALF_BINS + k]
                }
                sortSmallArray(tempTimeSort, HPSS_FRAMES)
                harmHpss[k] = tempTimeSort[HPSS_MEDIAN_IDX]
            }
            magHistRow = (magHistRow + 1) % HPSS_FRAMES

            // 4. Compute 7-bin frequency median P[k] & broadband mid-band percussive burst gate (< 25 ms)
            var peakMidMag = 0f
            for (k in midDrumLowBin..midDrumHighBin) {
                val m = magCurrent[k]
                if (m > peakMidMag) peakMidMag = m
            }

            var broadbandSpikeBins = 0
            val midBinSpan = (midDrumHighBin - midDrumLowBin + 1).coerceAtLeast(1)
            for (k in 0 until STFT_HALF_BINS) {
                for (d in 0 until FREQ_MED_LEN) {
                    val idx = (k + d - FREQ_MED_RADIUS).coerceIn(0, STFT_HALF_BINS - 1)
                    tempFreqSort[d] = magCurrent[idx]
                }
                sortSmallArray(tempFreqSort, FREQ_MED_LEN)
                val pVal = tempFreqSort[FREQ_MED_IDX]
                percHpss[k] = pVal

                if (k in midDrumLowBin..midDrumHighBin) {
                    val hVal = harmHpss[k]
                    if (pVal > hVal * 1.25f && pVal > peakMidMag * 0.06f && pVal > 1e-4f) {
                        broadbandSpikeBins++
                    }
                }
            }

            val broadbandFrac = broadbandSpikeBins.toFloat() / midBinSpan.toFloat()
            broadbandBurstAge = if (broadbandFrac >= 0.35f) broadbandBurstAge + 1 else 0
            // Ultra-short broadband percussive spikes (< 25 ms ~= <= 5 hops of 5.33 ms)
            val midDrumGate = if (broadbandBurstAge in 1..5 && broadbandFrac >= 0.35f) 1.0f else 0.0f

            val needEchoSend = muteFxEnabled && (dropDrums > 0.02f || dropHarmonics > 0.02f || dropVocals > 0.02f)
            val sD = if (needEchoSend && dropDrums > 0.02f) dropDrums.coerceAtMost(0.6f) else 0f
            val sH = if (needEchoSend && dropHarmonics > 0.02f) dropHarmonics.coerceAtMost(0.6f) else 0f
            val sV = if (needEchoSend && dropVocals > 0.02f) dropVocals.coerceAtMost(0.6f) else 0f

            // 5. Compute mutually exclusive p=4 Wiener masks, hard vocal gate & Mid/Side stem mixing
            for (k in 0 until STFT_HALF_BINS) {
                val reL = fftReL[k]
                val imL = fftImL[k]
                val reR = fftReR[k]
                val imR = fftImR[k]

                val mRe = reL + reR
                val mIm = imL + imR
                val sRe = reL - reR
                val sIm = imL - imR

                val magMidSq = mRe * mRe + mIm * mIm
                val magSideSq = sRe * sRe + sIm * sIm
                val totE = magMidSq + magSideSq + 1e-12f

                val midFrac = (magMidSq / totE).coerceIn(0f, 1f)
                val sideFrac = (magSideSq / totE).coerceIn(0f, 1f)

                val hVal = harmHpss[k]
                val pVal = percHpss[k]
                val hpssHarmRatio = hVal / (hVal + pVal + 1e-6f)
                val hpssPercRatio = pVal / (pVal + hVal + 1e-6f)

                val binHz = binHzArr[k]
                val subW = binSubWeight[k]
                val highDrmW = binHighDrumWeight[k]
                val vocBandW = binVocalBandWeight[k]

                // Sharp center-coherence + HPSS harmonic gate for vocals (180 Hz - 6.5 kHz)
                val midGate = smoothstep((midFrac - 0.54f) / 0.22f)
                val rawVoc = vocBandW * midGate * (0.20f + 0.80f * hpssHarmRatio)

                // Formant-protected drum score: full <160 Hz and >6.5 kHz; mid 200-5.5 kHz ONLY <25 ms broadband spikes
                val midBandPerc = if (binHz in 185f..6500f) midDrumGate * hpssPercRatio else 0.0f
                val highBandPerc = highDrmW * (0.45f + 0.55f * hpssPercRatio)
                val rawDrm = max(subW, max(midBandPerc, highBandPerc)).coerceIn(0f, 1.5f)

                // Harmonic instrument score: stereo side (> 16% sideFrac) + non-vocal steady content
                val sideGate = smoothstep((sideFrac - 0.16f) / 0.22f)
                val nonVocalSteady = (1.0f - vocBandW) * (1.0f - subW) * (1.0f - highDrmW * 0.65f) * hpssHarmRatio
                val rawHrm = (sideGate * (1.0f - subW) * (1.0f - midDrumGate * 0.65f) + nonVocalSteady).coerceIn(0f, 1.5f)

                // High-exponent Wiener normalization (p = 4.0)
                val wD = rawDrm * rawDrm * rawDrm * rawDrm
                val wH = rawHrm * rawHrm * rawHrm * rawHrm
                val wV = rawVoc * rawVoc * rawVoc * rawVoc
                val wSum = wD + wH + wV

                var maskD: Float
                var maskH: Float
                var maskV: Float
                if (wSum > 1e-18f && wSum.isFinite()) {
                    val invSum = 1.0f / wSum
                    maskD = wD * invSum
                    maskH = wH * invSum
                    maskV = wV * invSum
                } else {
                    maskD = if (subW >= 0.5f || highDrmW >= 0.5f) 1.0f else 0.0f
                    maskH = 1.0f - maskD
                    maskV = 0.0f
                }

                // Hard-gated vocal subtraction when VOC is muted and bin is vocal-dominated
                if (vocHardMuted && rawVoc > 0.72f && midDrumGate < 0.5f && maskV < 0.96f) {
                    val rem = maskD + maskH
                    val targetRem = 0.04f
                    if (rem > 1e-6f) {
                        val scale = targetRem / rem
                        maskD *= scale
                        maskH *= scale
                    } else {
                        maskD = 0f
                        maskH = targetRem
                    }
                    maskV = 0.96f
                }

                maskDrmArr[k] = maskD
                maskHrmArr[k] = maskH
                maskVocArr[k] = maskV

                // Gentle Wiener vocal-dominance suppression on HRM Mid-channel inside 250 Hz - 4.5 kHz
                // when VOC is muted: suppresses center lead vocal while preserving natural warmth on non-vocal bins.
                val vocDom = (maskV * maskV) / (maskV * maskV + maskH * maskH + 1e-6f)
                val hrmMidScale = if (vocHardMuted && binHz in 250f..4500f) {
                    (1.0f - vocDom).coerceIn(0.05f, 1.0f)
                } else {
                    1.0f
                }

                val gMidRaw = maskD * gD + maskH * gH * hrmMidScale + maskV * gV
                val gSideRaw = maskD * gD + maskH * gH + maskV * gV
                val gMid = if (gMidRaw.isFinite()) gMidRaw.coerceIn(0f, MAX_STEM_GAIN) else 0f
                val gSide = if (gSideRaw.isFinite()) gSideRaw.coerceIn(0f, MAX_STEM_GAIN) else 0f

                val outReL = 0.5f * (gMid * mRe + gSide * sRe)
                val outImL = if (k == 0 || k == STFT_HOP) 0f else 0.5f * (gMid * mIm + gSide * sIm)
                val outReR = 0.5f * (gMid * mRe - gSide * sRe)
                val outImR = if (k == 0 || k == STFT_HOP) 0f else 0.5f * (gMid * mIm - gSide * sIm)

                fftReL[k] = outReL
                fftImL[k] = outImL
                fftReR[k] = outReR
                fftImR[k] = outImR

                if (k in 1 until STFT_HOP) {
                    val conjIdx = STFT_SIZE - k
                    fftReL[conjIdx] = outReL
                    fftImL[conjIdx] = -outImL
                    fftReR[conjIdx] = outReR
                    fftImR[conjIdx] = -outImR
                }

                if (needEchoSend) {
                    val ge = (maskD * sD + maskH * sH + maskV * sV).coerceIn(0f, 0.8f)
                    val eReL = reL * ge
                    val eImL = if (k == 0 || k == STFT_HOP) 0f else imL * ge
                    val eReR = reR * ge
                    val eImR = if (k == 0 || k == STFT_HOP) 0f else imR * ge
                    echoFftReL[k] = eReL
                    echoFftImL[k] = eImL
                    echoFftReR[k] = eReR
                    echoFftImR[k] = eImR
                    if (k in 1 until STFT_HOP) {
                        val conjIdx = STFT_SIZE - k
                        echoFftReL[conjIdx] = eReL
                        echoFftImL[conjIdx] = -eImL
                        echoFftReR[conjIdx] = eReR
                        echoFftImR[conjIdx] = -eImR
                    }
                }
            }

            // 6. Inverse 512-pt FFT + synthesis window + 50% Overlap-Add
            ifftInPlace(fftReL, fftImL)
            ifftInPlace(fftReR, fftImR)

            for (n in 0 until STFT_HOP) {
                val w0 = window[n]
                val w1 = window[STFT_HOP + n]
                val s0L = fftReL[n] * w0
                val s0R = fftReR[n] * w0
                val tailL = olaTailL[n]
                val tailR = olaTailR[n]
                val yL = tailL + s0L
                val yR = tailR + s0R
                outHopL[n] = if (yL.isFinite()) yL else 0f
                outHopR[n] = if (yR.isFinite()) yR else 0f

                val nextTailL = fftReL[STFT_HOP + n] * w1
                val nextTailR = fftReR[STFT_HOP + n] * w1
                olaTailL[n] = if (nextTailL.isFinite() && abs(nextTailL) > 1e-18f) nextTailL else 0f
                olaTailR[n] = if (nextTailR.isFinite() && abs(nextTailR) > 1e-18f) nextTailR else 0f
            }

            if (needEchoSend) {
                ifftInPlace(echoFftReL, echoFftImL)
                ifftInPlace(echoFftReR, echoFftImR)
                for (n in 0 until STFT_HOP) {
                    val w0 = window[n]
                    val w1 = window[STFT_HOP + n]
                    val yL = echoOlaTailL[n] + echoFftReL[n] * w0
                    val yR = echoOlaTailR[n] + echoFftReR[n] * w0
                    echoOutHopL[n] = if (yL.isFinite()) yL else 0f
                    echoOutHopR[n] = if (yR.isFinite()) yR else 0f
                    val nextTailL = echoFftReL[STFT_HOP + n] * w1
                    val nextTailR = echoFftReR[STFT_HOP + n] * w1
                    echoOlaTailL[n] = if (nextTailL.isFinite() && abs(nextTailL) > 1e-18f) nextTailL else 0f
                    echoOlaTailR[n] = if (nextTailR.isFinite() && abs(nextTailR) > 1e-18f) nextTailR else 0f
                }
            } else {
                for (n in 0 until STFT_HOP) {
                    val tailL = echoOlaTailL[n]
                    val tailR = echoOlaTailR[n]
                    echoOutHopL[n] = tailL
                    echoOutHopR[n] = tailR
                    echoOlaTailL[n] = 0f
                    echoOlaTailR[n] = 0f
                }
            }

            // 7. Shift second half of input buffer into first half (0-allocation arraycopy)
            System.arraycopy(inBufL, STFT_HOP, inBufL, 0, STFT_HOP)
            System.arraycopy(inBufR, STFT_HOP, inBufR, 0, STFT_HOP)
        }

        private fun fftInPlace(re: FloatArray, im: FloatArray) {
            for (i in 0 until STFT_SIZE) {
                val j = bitRev[i]
                if (i < j) {
                    val tr = re[i]
                    val ti = im[i]
                    re[i] = re[j]
                    im[i] = im[j]
                    re[j] = tr
                    im[j] = ti
                }
            }

            var len = 2
            while (len <= STFT_SIZE) {
                val halfLen = len shr 1
                val tableStep = STFT_SIZE / len
                var start = 0
                while (start < STFT_SIZE) {
                    for (j in 0 until halfLen) {
                        val twIdx = j * tableStep
                        val wRe = cosTable[twIdx]
                        val wIm = sinTable[twIdx]
                        val uIdx = start + j
                        val vIdx = uIdx + halfLen
                        val vRe = re[vIdx]
                        val vIm = im[vIdx]
                        val tRe = vRe * wRe - vIm * wIm
                        val tIm = vRe * wIm + vIm * wRe
                        val uRe = re[uIdx]
                        val uIm = im[uIdx]
                        re[uIdx] = uRe + tRe
                        im[uIdx] = uIm + tIm
                        re[vIdx] = uRe - tRe
                        im[vIdx] = uIm - tIm
                    }
                    start += len
                }
                len = len shl 1
            }
        }

        private fun ifftInPlace(re: FloatArray, im: FloatArray) {
            for (i in 0 until STFT_SIZE) {
                im[i] = -im[i]
            }
            fftInPlace(re, im)
            for (i in 0 until STFT_SIZE) {
                re[i] *= INV_STFT_SIZE
                im[i] = -im[i] * INV_STFT_SIZE
            }
        }

        companion object {
            const val STFT_SIZE = 512
            const val STFT_HOP = 256
            const val STFT_HALF_BINS = STFT_HOP + 1
            private const val STFT_LOG2 = 9
            private const val INV_STFT_SIZE = 1.0f / STFT_SIZE.toFloat()
            private const val HPSS_FRAMES = 9
            private const val HPSS_MEDIAN_IDX = HPSS_FRAMES / 2
            private const val FREQ_MED_RADIUS = 3
            private const val FREQ_MED_LEN = FREQ_MED_RADIUS * 2 + 1
            private const val FREQ_MED_IDX = FREQ_MED_LEN / 2
        }
    }

    /**
     * Mutable zero-allocation per-deck playback + DSP state.
     */
    internal class DeckChannel(val deckId: MixerDeckId) {
        val ioLock = Any()

        @Volatile var trackTitle: String = ""
        @Volatile var isLoaded: Boolean = false
        @Volatile var isLoading: Boolean = false
        @Volatile var isPlaying: Boolean = false
        @Volatile var isOnlineSource: Boolean = false
        @Volatile var totalFrames: Int = 0
        @Volatile var firstAudibleFrame: Int = 0
        @Volatile var playheadFrame: Double = 0.0
        @Volatile var detectedBpm: Float = 120.0f
        @Volatile var tempoPercent: Float = 0.0f
        @Volatile var pitchBendPercent: Float = 0.0f
        @Volatile var vinylBrakeActive: Boolean = false
        @Volatile var isSynced: Boolean = false
        @Volatile var controlMode: DeckControlMode = DeckControlMode.STEMS
        var brakeSpeedFactor: Float = 1.0f

        // 3-Stem gains (0.0..1.5) & mute/solo
        @Volatile var drumsGain: Float = 1.0f
        @Volatile var harmonicsGain: Float = 1.0f
        @Volatile var vocalsGain: Float = 1.0f
        @Volatile var drumsMuted: Boolean = false
        @Volatile var harmonicsMuted: Boolean = false
        @Volatile var vocalsMuted: Boolean = false
        @Volatile var drumsSolo: Boolean = false
        @Volatile var harmonicsSolo: Boolean = false
        @Volatile var vocalsSolo: Boolean = false
        @Volatile var muteFxEchoEnabled: Boolean = true

        // Classic 3-Band EQ gains (0.0..1.5)
        @Volatile var eqLowGain: Float = 1.0f
        @Volatile var eqMidGain: Float = 1.0f
        @Volatile var eqHighGain: Float = 1.0f

        // Dual-mode filter (-1.0 LPF .. 0.0 Off .. +1.0 HPF)
        @Volatile var filterPosition: Float = 0.0f
        private var lastComputedFilterPos: Float = Float.NaN

        // 4 Hot Cues stored in primitive LongArray (-1L = unset)
        val hotCuesMs = LongArray(4) { -1L }

        // Auto-Loop state
        @Volatile var activeLoopBeats: Int = 0
        @Volatile var loopStartFrame: Double = 0.0
        @Volatile var loopEndFrame: Double = 0.0

        // Peak meter (0..1)
        @Volatile var peakLevel: Float = 0.0f

        // PCM backing: <=16 KB sliding disk stream (production) or ShortArray (JVM tests)
        val pcmStream = PcmChunkStream()
        @Volatile var testPcmArray: ShortArray? = null
        @Volatile var waveformPreview: FloatArray = DeckUiState.EMPTY_WAVEFORM
        private var cacheFile: File? = null

        // Lockstep 3-stem PCM backing (Neural AI output files: VOC, DRM, HRM)
        @Volatile var hasNeuralThreeStems: Boolean = false
        @Volatile var stemFrames: Int = 0
        val readyNeuralFrames = AtomicInteger(0)
        @Volatile var neuralChunkStepFrames: Int = 0
        @Volatile var neuralChunkReadyFlags: BooleanArray? = null
        @Volatile var lastSampleUsedNeural: Boolean = false
        val stemVocStream = PcmChunkStream()
        val stemDrmStream = PcmChunkStream()
        val stemHrmStream = PcmChunkStream()
        @Volatile var testVocArray: ShortArray? = null
        @Volatile var testDrmArray: ShortArray? = null
        @Volatile var testHrmArray: ShortArray? = null
        private var stemVocFile: File? = null
        private var stemDrmFile: File? = null
        private var stemHrmFile: File? = null
        @Volatile var trackGeneration: Long = 0L
        @Volatile var neuralSwapFadeRemaining: Int = 0

        // Pre-allocated zero-alloc DSP filter & scratch state
        val lowSplitFilter = StereoBiquad().apply { setLowPass(CROSSOVER_LOW_HZ, 0.7071f) }
        val highSplitFilter = StereoBiquad().apply { setHighPass(CROSSOVER_HIGH_HZ, 0.7071f) }
        val sweepFilter = StereoBiquad()
        val stftSeparator = StftStemSeparator(OUTPUT_SAMPLE_RATE)

        // Envelope followers for transient diagnostics
        var fastEnv: Float = 0f
        var slowEnv: Float = 0f

        // Per-sample smoothed DSP parameters (~13.9 ms one-pole) for click-free control changes
        var smoothParamsInitialized: Boolean = false
        var smoothDrumsGain: Float = 1.0f
        var smoothHarmonicsGain: Float = 1.0f
        var smoothVocalsGain: Float = 1.0f
        var smoothEqLowGain: Float = 1.0f
        var smoothEqMidGain: Float = 1.0f
        var smoothEqHighGain: Float = 1.0f
        var smoothFilterPos: Float = 0.0f
        var smoothFilterWet: Float = 0.0f
        private var lastSweepModeSign: Int = 0 // -1 LPF, 0 off, +1 HPF

        // 5 ms micro-fade state for click-free play/pause, seek, hot-cue, and loop wrap transitions
        @Volatile var jumpFadeRemaining: Int = 0
        @Volatile var pauseFadeRemaining: Int = 0
        @Volatile var playStartFadeRemaining: Int = 0
        var lastOutLowL: Float = 0f
        var lastOutLowR: Float = 0f
        var lastOutRestL: Float = 0f
        var lastOutRestR: Float = 0f
        var dcTailLowL: Float = 0f
        var dcTailLowR: Float = 0f
        var dcTailRestL: Float = 0f
        var dcTailRestR: Float = 0f

        // Short circular echo delay buffer for smooth Mute FX echo tail (250 ms stereo)
        val echoBufferL = FloatArray(ECHO_DELAY_FRAMES)
        val echoBufferR = FloatArray(ECHO_DELAY_FRAMES)
        var echoWriteIdx: Int = 0
        var echoTailEnergy: Float = 0f

        // Pre-allocated per-block output buffers (low band + mid/high band for Bass-Swap)
        val blockLowL = FloatArray(BLOCK_FRAMES)
        val blockLowR = FloatArray(BLOCK_FRAMES)
        val blockRestL = FloatArray(BLOCK_FRAMES)
        val blockRestR = FloatArray(BLOCK_FRAMES)

        fun durationMs(): Long = (totalFrames.toLong() * 1000L) / OUTPUT_SAMPLE_RATE
        fun positionMs(): Long = ((playheadFrame.toLong().coerceIn(0L, totalFrames.toLong())) * 1000L) / OUTPUT_SAMPLE_RATE
        fun effectiveBpm(): Float = (detectedBpm * (1.0f + tempoPercent / 100.0f)).coerceIn(50f, 220f)

        fun effectiveStemGain(slot: StemSlot): Float {
            val anySolo = drumsSolo || harmonicsSolo || vocalsSolo
            return when (slot) {
                StemSlot.DRUMS -> when {
                    drumsMuted -> 0f
                    anySolo -> if (drumsSolo) drumsGain else 0f
                    else -> drumsGain
                }
                StemSlot.HARMONICS -> when {
                    harmonicsMuted -> 0f
                    anySolo -> if (harmonicsSolo) harmonicsGain else 0f
                    else -> harmonicsGain
                }
                StemSlot.VOCALS -> when {
                    vocalsMuted -> 0f
                    anySolo -> if (vocalsSolo) vocalsGain else 0f
                    else -> vocalsGain
                }
            }.coerceIn(0f, MAX_STEM_GAIN)
        }

        fun updateSweepFilterForPosition(smoothedPos: Float): Boolean {
            val pos = sanitizeFinite(smoothedPos, 0f).coerceIn(-1f, 1f)
            if (abs(pos) < FILTER_DEADZONE) {
                if (smoothFilterWet < 1e-4f && lastSweepModeSign != 0) {
                    sweepFilter.resetState()
                    lastSweepModeSign = 0
                    lastComputedFilterPos = 0f
                }
                return false
            }
            val modeSign = if (pos < 0f) -1 else 1
            if (lastSweepModeSign != 0 && lastSweepModeSign != modeSign) {
                sweepFilter.resetState()
            }
            if (lastComputedFilterPos.isNaN() || abs(pos - lastComputedFilterPos) > 0.0004f || lastSweepModeSign != modeSign) {
                if (pos < 0f) {
                    val norm = ((-pos - FILTER_DEADZONE) / (1f - FILTER_DEADZONE)).coerceIn(0f, 1f)
                    // Logarithmic sweep from 18,000 Hz down to 120 Hz
                    val cutoff = (18000.0 * (120.0 / 18000.0).pow(norm.toDouble())).toFloat()
                    val q = 0.85f + norm * 2.15f
                    sweepFilter.setLowPass(cutoff, q)
                } else {
                    val norm = ((pos - FILTER_DEADZONE) / (1f - FILTER_DEADZONE)).coerceIn(0f, 1f)
                    // Logarithmic sweep from 35 Hz up to 8,500 Hz
                    val cutoff = (35.0 * (8500.0 / 35.0).pow(norm.toDouble())).toFloat()
                    val q = 0.85f + norm * 2.15f
                    sweepFilter.setHighPass(cutoff, q)
                }
                lastComputedFilterPos = pos
                lastSweepModeSign = modeSign
            }
            return true
        }

        fun armMicroFadeJump() {
            dcTailLowL = lastOutLowL
            dcTailLowR = lastOutLowR
            dcTailRestL = lastOutRestL
            dcTailRestR = lastOutRestR
            jumpFadeRemaining = MICRO_FADE_FRAMES
        }

        fun armPauseMicroFade() {
            dcTailLowL = lastOutLowL
            dcTailLowR = lastOutLowR
            dcTailRestL = lastOutRestL
            dcTailRestR = lastOutRestR
            pauseFadeRemaining = if (
                abs(dcTailLowL) > 1e-5f || abs(dcTailLowR) > 1e-5f ||
                abs(dcTailRestL) > 1e-5f || abs(dcTailRestR) > 1e-5f
            ) {
                MICRO_FADE_FRAMES
            } else {
                0
            }
        }

        fun resetDspState() {
            lowSplitFilter.resetState()
            highSplitFilter.resetState()
            sweepFilter.resetState()
            stftSeparator.reset()
            lastComputedFilterPos = Float.NaN
            lastSweepModeSign = 0
            lastSampleUsedNeural = false
            smoothParamsInitialized = false
            smoothFilterPos = 0f
            smoothFilterWet = 0f
            jumpFadeRemaining = 0
            pauseFadeRemaining = 0
            playStartFadeRemaining = 0
            lastOutLowL = 0f
            lastOutLowR = 0f
            lastOutRestL = 0f
            lastOutRestR = 0f
            dcTailLowL = 0f
            dcTailLowR = 0f
            dcTailRestL = 0f
            dcTailRestR = 0f
            fastEnv = 0f
            slowEnv = 0f
            echoWriteIdx = 0
            echoTailEnergy = 0f
            for (i in 0 until ECHO_DELAY_FRAMES) {
                echoBufferL[i] = 0f
                echoBufferR[i] = 0f
            }
        }

        fun attachMappedFile(
            file: File,
            frames: Int,
            title: String,
            bpm: Float,
            onlineSource: Boolean = false,
            waveformBars: FloatArray = DeckUiState.EMPTY_WAVEFORM,
            firstAudibleFrame: Int = 0
        ) {
            val raf = RandomAccessFile(file, "r")
            val cappedWaveform = if (waveformBars.size <= DeckUiState.MAX_WAVEFORM_BARS) {
                waveformBars
            } else {
                waveformBars.copyOf(DeckUiState.MAX_WAVEFORM_BARS)
            }
            val safeFirstAudible = firstAudibleFrame.coerceIn(0, (frames - 1).coerceAtLeast(0))

            var oldFilesToDelete: List<File?> = emptyList()
            var oldChannelsToClose: List<java.io.Closeable?> = emptyList()
            synchronized(ioLock) {
                val (files, closeables) = detachBackingLocked()
                oldFilesToDelete = files
                oldChannelsToClose = closeables
                pcmStream.attach(raf, frames)
                testPcmArray = null
                cacheFile = file
                waveformPreview = cappedWaveform
                totalFrames = frames
                this.firstAudibleFrame = safeFirstAudible
                playheadFrame = safeFirstAudible.toDouble()
                trackTitle = title
                isOnlineSource = onlineSource
                detectedBpm = sanitizeFinite(bpm, 120f).coerceIn(65f, 185f)
                tempoPercent = 0f
                pitchBendPercent = 0f
                vinylBrakeActive = false
                brakeSpeedFactor = 1.0f
                isSynced = false
                activeLoopBeats = 0
                loopStartFrame = 0.0
                loopEndFrame = 0.0
                for (i in 0 until 4) hotCuesMs[i] = -1L
                isPlaying = false
                isLoading = false
                isLoaded = frames > 0
                neuralSwapFadeRemaining = 0
                trackGeneration++
                resetDspState()
            }
            closeQuietlyAndDelete(oldChannelsToClose, oldFilesToDelete)
        }

        fun attachThreeStemFiles(
            vocFile: File,
            drmFile: File,
            hrmFile: File,
            frames: Int,
            expectedGeneration: Long,
            initialReadyFrames: Int = frames,
            initialReadyChunkIndex: Int = -1,
            chunkStepFrames: Int = 0,
            totalChunks: Int = 0
        ): Boolean {
            if (frames <= 0 || !vocFile.exists() || !drmFile.exists() || !hrmFile.exists()) return false
            var vRaf: RandomAccessFile? = null
            var dRaf: RandomAccessFile? = null
            var hRaf: RandomAccessFile? = null
            return try {
                vRaf = RandomAccessFile(vocFile, "r")
                dRaf = RandomAccessFile(drmFile, "r")
                hRaf = RandomAccessFile(hrmFile, "r")

                var oldCloseables: List<java.io.Closeable?> = emptyList()
                var oldFiles: List<File?> = emptyList()
                var attached = false
                synchronized(ioLock) {
                    if (isLoaded && trackGeneration == expectedGeneration) {
                        val (files, closeables) = detachThreeStemBackingLocked(
                            keepVocFile = vocFile,
                            keepDrmFile = drmFile,
                            keepHrmFile = hrmFile
                        )
                        oldFiles = files
                        oldCloseables = closeables
                        val safeFrames = min(frames, totalFrames)
                        stemVocStream.attach(vRaf, safeFrames)
                        stemDrmStream.attach(dRaf, safeFrames)
                        stemHrmStream.attach(hRaf, safeFrames)
                        stemVocFile = vocFile
                        stemDrmFile = drmFile
                        stemHrmFile = hrmFile
                        testVocArray = null
                        testDrmArray = null
                        testHrmArray = null
                        stemFrames = safeFrames
                        val clampedReady = initialReadyFrames.coerceIn(0, stemFrames)
                        readyNeuralFrames.set(clampedReady)
                        if (chunkStepFrames > 0 && totalChunks > 0) {
                            val flags = BooleanArray(totalChunks)
                            if (initialReadyChunkIndex in 0 until totalChunks) {
                                flags[initialReadyChunkIndex] = true
                            }
                            neuralChunkStepFrames = chunkStepFrames
                            neuralChunkReadyFlags = flags
                        } else {
                            neuralChunkStepFrames = 0
                            neuralChunkReadyFlags = null
                        }
                        hasNeuralThreeStems = stemFrames > 1 && (clampedReady > 1 || initialReadyChunkIndex >= 0)
                        lastSampleUsedNeural = false
                        neuralSwapFadeRemaining = if (hasNeuralThreeStems && isPlaying) NEURAL_SWAP_FADE_FRAMES else 0
                        attached = hasNeuralThreeStems
                    }
                }
                if (attached) {
                    closeQuietlyAndDelete(oldCloseables, oldFiles)
                } else {
                    closeQuietlyAndDelete(listOf(vRaf, dRaf, hRaf), emptyList())
                }
                attached
            } catch (_: Throwable) {
                closeQuietlyAndDelete(listOf(vRaf, dRaf, hRaf), emptyList())
                false
            }
        }

        fun updateReadyNeuralFrames(readyFrames: Int, expectedGeneration: Long): Boolean = synchronized(ioLock) {
            if (!isLoaded || trackGeneration != expectedGeneration || !hasNeuralThreeStems) return false
            val clamped = readyFrames.coerceIn(0, stemFrames)
            val current = readyNeuralFrames.get()
            if (clamped > current) {
                readyNeuralFrames.set(clamped)
            }
            true
        }

        fun markNeuralChunkReady(
            chunkIndex: Int,
            stepFrames: Int,
            totalChunks: Int,
            contiguousReadyFrames: Int,
            expectedGeneration: Long
        ): Boolean = synchronized(ioLock) {
            if (!isLoaded || trackGeneration != expectedGeneration || !hasNeuralThreeStems) return false
            val clamped = contiguousReadyFrames.coerceIn(0, stemFrames)
            if (clamped > readyNeuralFrames.get()) {
                readyNeuralFrames.set(clamped)
            }
            if (stepFrames > 0 && totalChunks > 0 && chunkIndex in 0 until totalChunks) {
                var flags = neuralChunkReadyFlags
                if (flags == null || flags.size != totalChunks) {
                    flags = BooleanArray(totalChunks)
                    neuralChunkReadyFlags = flags
                }
                neuralChunkStepFrames = stepFrames
                flags[chunkIndex] = true
            }
            true
        }

        fun detachThreeStems(expectedGeneration: Long? = null) {
            var oldFiles: List<File?> = emptyList()
            var oldCloseables: List<java.io.Closeable?> = emptyList()
            synchronized(ioLock) {
                if (expectedGeneration != null && trackGeneration != expectedGeneration) return
                val (files, closeables) = detachThreeStemBackingLocked()
                oldFiles = files
                oldCloseables = closeables
            }
            closeQuietlyAndDelete(oldCloseables, oldFiles)
        }

        fun getSourcePcmSnapshot(): Triple<File?, Int, Long> = synchronized(ioLock) {
            Triple(cacheFile, totalFrames, trackGeneration)
        }

        fun attachTestPcmArray(
            interleavedStereo: ShortArray,
            title: String,
            bpm: Float
        ) {
            val detectedFirstAudible = findFirstAudibleFrame(interleavedStereo)
            var oldFilesToDelete: List<File?> = emptyList()
            var oldChannelsToClose: List<java.io.Closeable?> = emptyList()
            synchronized(ioLock) {
                val (files, closeables) = detachBackingLocked()
                oldFilesToDelete = files
                oldChannelsToClose = closeables
                testPcmArray = interleavedStereo
                waveformPreview = DeckUiState.EMPTY_WAVEFORM
                totalFrames = interleavedStereo.size / 2
                firstAudibleFrame = detectedFirstAudible.coerceIn(0, (totalFrames - 1).coerceAtLeast(0))
                playheadFrame = 0.0
                trackTitle = title
                detectedBpm = sanitizeFinite(bpm, 120f).coerceIn(65f, 185f)
                tempoPercent = 0f
                isSynced = false
                activeLoopBeats = 0
                loopStartFrame = 0.0
                loopEndFrame = 0.0
                for (i in 0 until 4) hotCuesMs[i] = -1L
                isPlaying = false
                isLoading = false
                isLoaded = totalFrames > 0
                trackGeneration++
                resetDspState()
            }
            closeQuietlyAndDelete(oldChannelsToClose, oldFilesToDelete)
        }

        fun attachTestThreeStemArrays(
            vocInterleaved: ShortArray,
            drmInterleaved: ShortArray,
            hrmInterleaved: ShortArray,
            title: String,
            bpm: Float
        ) {
            val frames = min(vocInterleaved.size, min(drmInterleaved.size, hrmInterleaved.size)) / 2
            val mixInterleaved = ShortArray(frames * 2) { idx ->
                val sum = vocInterleaved[idx].toInt() + drmInterleaved[idx].toInt() + hrmInterleaved[idx].toInt()
                sum.coerceIn(-32768, 32767).toShort()
            }
            val detectedFirstAudible = findFirstAudibleFrame(mixInterleaved)
            var oldFilesToDelete: List<File?> = emptyList()
            var oldChannelsToClose: List<java.io.Closeable?> = emptyList()
            synchronized(ioLock) {
                val (files, closeables) = detachBackingLocked()
                oldFilesToDelete = files
                oldChannelsToClose = closeables
                testPcmArray = mixInterleaved
                testVocArray = vocInterleaved
                testDrmArray = drmInterleaved
                testHrmArray = hrmInterleaved
                waveformPreview = DeckUiState.EMPTY_WAVEFORM
                totalFrames = frames
                firstAudibleFrame = detectedFirstAudible.coerceIn(0, (frames - 1).coerceAtLeast(0))
                stemFrames = frames
                readyNeuralFrames.set(frames)
                hasNeuralThreeStems = frames > 1
                lastSampleUsedNeural = hasNeuralThreeStems
                playheadFrame = 0.0
                trackTitle = title
                detectedBpm = sanitizeFinite(bpm, 120f).coerceIn(65f, 185f)
                tempoPercent = 0f
                isSynced = false
                activeLoopBeats = 0
                loopStartFrame = 0.0
                loopEndFrame = 0.0
                for (i in 0 until 4) hotCuesMs[i] = -1L
                isPlaying = false
                isLoading = false
                isLoaded = frames > 0
                neuralSwapFadeRemaining = 0
                trackGeneration++
                resetDspState()
            }
            closeQuietlyAndDelete(oldChannelsToClose, oldFilesToDelete)
        }

        fun releaseBacking(deleteFile: Boolean = true) {
            var oldFilesToDelete: List<File?> = emptyList()
            var oldChannelsToClose: List<java.io.Closeable?> = emptyList()
            synchronized(ioLock) {
                val (files, closeables) = detachBackingLocked()
                oldFilesToDelete = if (deleteFile) files else emptyList()
                oldChannelsToClose = closeables
                isPlaying = false
                isLoaded = false
                isLoading = false
                isOnlineSource = false
                totalFrames = 0
                firstAudibleFrame = 0
                playheadFrame = 0.0
                peakLevel = 0f
                trackTitle = ""
                detectedBpm = 120.0f
                tempoPercent = 0.0f
                pitchBendPercent = 0.0f
                vinylBrakeActive = false
                brakeSpeedFactor = 1.0f
                isSynced = false
                activeLoopBeats = 0
                loopStartFrame = 0.0
                loopEndFrame = 0.0
                for (i in 0 until 4) hotCuesMs[i] = -1L
                drumsGain = 1.0f
                harmonicsGain = 1.0f
                vocalsGain = 1.0f
                drumsMuted = false
                harmonicsMuted = false
                vocalsMuted = false
                drumsSolo = false
                harmonicsSolo = false
                vocalsSolo = false
                eqLowGain = 1.0f
                eqMidGain = 1.0f
                eqHighGain = 1.0f
                filterPosition = 0.0f
                waveformPreview = DeckUiState.EMPTY_WAVEFORM
                trackGeneration++
                resetDspState()
            }
            closeQuietlyAndDelete(oldChannelsToClose, oldFilesToDelete)
        }

        private fun detachBackingLocked(): Pair<List<File?>, List<java.io.Closeable?>> {
            val (stemFiles, stemCloseables) = detachThreeStemBackingLocked()
            val files = ArrayList<File?>(4).apply {
                add(cacheFile)
                addAll(stemFiles)
            }
            val closeables = ArrayList<java.io.Closeable?>(4).apply {
                add(pcmStream.detach())
                addAll(stemCloseables)
            }
            testPcmArray = null
            cacheFile = null
            return files to closeables
        }

        private fun detachThreeStemBackingLocked(
            keepVocFile: File? = null,
            keepDrmFile: File? = null,
            keepHrmFile: File? = null
        ): Pair<List<File?>, List<java.io.Closeable?>> {
            hasNeuralThreeStems = false
            stemFrames = 0
            readyNeuralFrames.set(0)
            neuralChunkStepFrames = 0
            neuralChunkReadyFlags = null
            lastSampleUsedNeural = false
            testVocArray = null
            testDrmArray = null
            testHrmArray = null
            val closeables = listOf<java.io.Closeable?>(
                stemVocStream.detach(),
                stemDrmStream.detach(),
                stemHrmStream.detach()
            )
            val files = listOf<File?>(
                stemVocFile?.takeIf { it != keepVocFile },
                stemDrmFile?.takeIf { it != keepDrmFile },
                stemHrmFile?.takeIf { it != keepHrmFile }
            )
            stemVocFile = null
            stemDrmFile = null
            stemHrmFile = null
            return files to closeables
        }

        private fun closeQuietlyAndDelete(
            closeables: List<java.io.Closeable?>,
            files: List<File?>
        ) {
            for (c in closeables) {
                if (c != null) runCatching { c.close() }
            }
            for (f in files) {
                if (f != null) runCatching { f.delete() }
            }
        }

        /**
         * Reads a stereo sample pair `(L, R)` normalized to `[-1, +1]` at [frameIndex] with 0 allocations.
         */
        fun readSampleL(frameIndex: Int): Float {
            val arr = testPcmArray
            if (arr != null) {
                val idx = frameIndex.coerceIn(0, totalFrames - 1) shl 1
                return arr[idx] * INV_SHORT_MAX
            }
            return pcmStream.readSampleL(frameIndex, totalFrames)
        }

        fun readSampleR(frameIndex: Int): Float {
            val arr = testPcmArray
            if (arr != null) {
                val idx = (frameIndex.coerceIn(0, totalFrames - 1) shl 1) + 1
                return arr[idx] * INV_SHORT_MAX
            }
            return pcmStream.readSampleR(frameIndex, totalFrames)
        }

        fun readStemSampleL(slot: StemSlot, frameIndex: Int, maxFrames: Int): Float {
            val arr = when (slot) {
                StemSlot.VOCALS -> testVocArray
                StemSlot.DRUMS -> testDrmArray
                StemSlot.HARMONICS -> testHrmArray
            }
            if (arr != null) {
                val idx = frameIndex.coerceIn(0, maxFrames - 1) shl 1
                return arr[idx] * INV_SHORT_MAX
            }
            val stream = when (slot) {
                StemSlot.VOCALS -> stemVocStream
                StemSlot.DRUMS -> stemDrmStream
                StemSlot.HARMONICS -> stemHrmStream
            }
            return stream.readSampleL(frameIndex, maxFrames)
        }

        fun readStemSampleR(slot: StemSlot, frameIndex: Int, maxFrames: Int): Float {
            val arr = when (slot) {
                StemSlot.VOCALS -> testVocArray
                StemSlot.DRUMS -> testDrmArray
                StemSlot.HARMONICS -> testHrmArray
            }
            if (arr != null) {
                val idx = (frameIndex.coerceIn(0, maxFrames - 1) shl 1) + 1
                return arr[idx] * INV_SHORT_MAX
            }
            val stream = when (slot) {
                StemSlot.VOCALS -> stemVocStream
                StemSlot.DRUMS -> stemDrmStream
                StemSlot.HARMONICS -> stemHrmStream
            }
            return stream.readSampleR(frameIndex, maxFrames)
        }

        fun readInterpolatedStemL(slot: StemSlot, i0: Int, frac: Float, maxFrames: Int): Float {
            val s0 = readStemSampleL(slot, i0, maxFrames)
            val s1 = readStemSampleL(slot, i0 + 1, maxFrames)
            return if (i0 > 0 && i0 + 2 < maxFrames) {
                val sm1 = readStemSampleL(slot, i0 - 1, maxFrames)
                val s2 = readStemSampleL(slot, i0 + 2, maxFrames)
                cubicHermite(sm1, s0, s1, s2, frac)
            } else {
                s0 + (s1 - s0) * frac
            }
        }

        fun readInterpolatedStemR(slot: StemSlot, i0: Int, frac: Float, maxFrames: Int): Float {
            val s0 = readStemSampleR(slot, i0, maxFrames)
            val s1 = readStemSampleR(slot, i0 + 1, maxFrames)
            return if (i0 > 0 && i0 + 2 < maxFrames) {
                val sm1 = readStemSampleR(slot, i0 - 1, maxFrames)
                val s2 = readStemSampleR(slot, i0 + 2, maxFrames)
                cubicHermite(sm1, s0, s1, s2, frac)
            } else {
                s0 + (s1 - s0) * frac
            }
        }

        fun toUiState(): DeckUiState = DeckUiState(
            deckId = deckId,
            trackTitle = trackTitle,
            isLoaded = isLoaded,
            isLoading = isLoading,
            isPlaying = isPlaying,
            isOnlineSource = isOnlineSource,
            vinylBrakeActive = vinylBrakeActive,
            pitchBendPercent = pitchBendPercent,
            durationMs = durationMs(),
            positionMs = positionMs(),
            detectedBpm = detectedBpm,
            tempoPercent = tempoPercent,
            isSynced = isSynced,
            controlMode = controlMode,
            drumsGain = drumsGain,
            harmonicsGain = harmonicsGain,
            vocalsGain = vocalsGain,
            drumsMuted = drumsMuted,
            harmonicsMuted = harmonicsMuted,
            vocalsMuted = vocalsMuted,
            drumsSolo = drumsSolo,
            harmonicsSolo = harmonicsSolo,
            vocalsSolo = vocalsSolo,
            muteFxEchoEnabled = muteFxEchoEnabled,
            eqLowGain = eqLowGain,
            eqMidGain = eqMidGain,
            eqHighGain = eqHighGain,
            filterPosition = filterPosition,
            hotCuesMs = listOf(
                hotCuesMs[0].takeIf { it >= 0L },
                hotCuesMs[1].takeIf { it >= 0L },
                hotCuesMs[2].takeIf { it >= 0L },
                hotCuesMs[3].takeIf { it >= 0L }
            ),
            activeLoopBeats = activeLoopBeats.takeIf { it > 0 },
            peakLevel = peakLevel,
            neuralStemsReady = hasNeuralThreeStems,
            waveformPreview = waveformPreview
        )
    }

    internal val deckA = DeckChannel(MixerDeckId.DECK_A)
    internal val deckB = DeckChannel(MixerDeckId.DECK_B)

    @Volatile var crossfader: Float = 0.0f
        private set
    @Volatile var crossfaderCurve: CrossfaderCurve = CrossfaderCurve.CONSTANT_POWER
        private set
    @Volatile var automixEnabled: Boolean = false
        private set
    @Volatile var isAutomixing: Boolean = false
        private set
    @Volatile var automixTargetDeck: MixerDeckId? = null
        private set
    @Volatile var automixProgress: Float = 0.0f
        private set
    @Volatile private var automixStartCrossfader: Float = -1.0f
    @Volatile private var automixElapsedMs: Float = 0.0f
    @Volatile private var activeAutomixDurationMs: Float = AUTOMIX_DURATION_MS
    @Volatile private var activeAutomixCurve: CrossfaderCurve = CrossfaderCurve.BASS_SWAP

    @Volatile var masterPeakLevel: Float = 0.0f
        private set
    @Volatile var activeAudioSessionId: Int = 0
        private set
    @Volatile var statusMessage: String? = null
        private set
    @Volatile var duckGain: Float = 1.0f
        private set

    init {
        pruneStaleCacheFiles()
    }

    private fun pruneStaleCacheFiles() {
        NeuralStemSeparator.wipeAllMixerTempCacheFiles(cacheDir?.parentFile ?: cacheDir)
        val dir = cacheDir ?: return
        if (!dir.exists() || !dir.isDirectory) return
        runCatching {
            dir.listFiles()?.forEach { file ->
                if (file.isFile && (file.name.startsWith("mixer_") || file.name.startsWith("deck_")) && file.name.endsWith(".pcm")) {
                    runCatching { file.delete() }
                }
            }
        }
    }

    // Pre-allocated PCM output block buffer (0-alloc audio thread)
    private val outputPcmBlock = ShortArray(BLOCK_FRAMES * 2)

    // Pre-allocated crossfader gain pair scratch array [gainA, gainB, lowGainA, lowGainB]
    private val cfGainsScratch = FloatArray(4)

    // Per-sample smoothed crossfader & master duck gains (0-alloc, ~13.9 ms one-pole)
    private var crossfaderSmoothInitialized: Boolean = false
    private var smoothCfGainA: Float = 0.7071f
    private var smoothCfGainB: Float = 0.7071f
    private var smoothCfLowGainA: Float = 0.7071f
    private var smoothCfLowGainB: Float = 0.7071f
    private var smoothMasterDuck: Float = 1.0f

    /**
     * Zero-allocation real-time acoustic listener ("AI Ears") running directly inside
     * [mixBlockZeroAlloc]. Uses primitive 1-pole band filters and updates `@Volatile` RMS &
     * clash scores every ~50 ms (2400 frames at 48 kHz) with strictly 0 heap bytes allocated.
     */
    private class AudioEarsAnalyzer(sampleRate: Int = OUTPUT_SAMPLE_RATE) {
        private val sr = sampleRate.coerceAtLeast(8000).toDouble()
        private val alpha160 = (1.0 - exp(-2.0 * PI * 160.0 / sr)).toFloat()
        private val alpha200 = (1.0 - exp(-2.0 * PI * 200.0 / sr)).toFloat()
        private val alpha300 = (1.0 - exp(-2.0 * PI * 300.0 / sr)).toFloat()
        private val alpha500 = (1.0 - exp(-2.0 * PI * 500.0 / sr)).toFloat()
        private val alpha3500 = (1.0 - exp(-2.0 * PI * 3500.0 / sr)).toFloat()
        private val alpha6000 = (1.0 - exp(-2.0 * PI * 6000.0 / sr)).toFloat()
        private val fastEnvAlpha = (1.0 - exp(-1.0 / (0.008 * sr))).toFloat()
        private val slowEnvAlpha = (1.0 - exp(-1.0 / (0.120 * sr))).toFloat()

        // Deck A 1-pole filter states
        private var aLp160 = 0f
        private var aLp300 = 0f
        private var aLp3500 = 0f
        private var aLp6000 = 0f

        // Deck B 1-pole filter states
        private var bLp160 = 0f
        private var bLp300 = 0f
        private var bLp3500 = 0f
        private var bLp6000 = 0f

        // Master 1-pole filter states
        private var mLp160 = 0f
        private var mLp200 = 0f
        private var mLp300 = 0f
        private var mLp500 = 0f
        private var mLp3500 = 0f
        private var mLp6000 = 0f
        private var mFastEnv = 0f
        private var mSlowEnv = 0f

        // Window accumulators (reset every EARS_WINDOW_FRAMES = 2400 samples)
        private var accCount = 0
        private var accABassSq = 0f
        private var accAVocSq = 0f
        private var accAHighSq = 0f
        private var accBBassSq = 0f
        private var accBVocSq = 0f
        private var accBHighSq = 0f
        private var accMBassSq = 0f
        private var accMMudSq = 0f
        private var accMVocSq = 0f
        private var accMHighSq = 0f
        private var accMTotalSq = 0f
        private var accMPeak = 0f
        private var accOnsetPeak = 0f

        // Published lock-free telemetry primitives (read off-thread via snapshot())
        @Volatile var deckABassRms: Float = 0f
        @Volatile var deckAVocalRms: Float = 0f
        @Volatile var deckAHighRms: Float = 0f
        @Volatile var deckBBassRms: Float = 0f
        @Volatile var deckBVocalRms: Float = 0f
        @Volatile var deckBHighRms: Float = 0f
        @Volatile var masterBassRms: Float = 0f
        @Volatile var masterVocalRms: Float = 0f
        @Volatile var masterHighRms: Float = 0f
        @Volatile var masterPeak: Float = 0f
        @Volatile var masterHeadroomDb: Float = 18f
        @Volatile var beatOnsetEnergy: Float = 0f
        @Volatile var bassClashScore: Float = 0f
        @Volatile var vocalClashScore: Float = 0f
        @Volatile var mudScore: Float = 0f
        @Volatile var clipRiskScore: Float = 0f
        @Volatile var updateCounter: Long = 0L

        fun reset() {
            aLp160 = 0f; aLp300 = 0f; aLp3500 = 0f; aLp6000 = 0f
            bLp160 = 0f; bLp300 = 0f; bLp3500 = 0f; bLp6000 = 0f
            mLp160 = 0f; mLp200 = 0f; mLp300 = 0f; mLp500 = 0f; mLp3500 = 0f; mLp6000 = 0f
            mFastEnv = 0f; mSlowEnv = 0f
            accCount = 0
            accABassSq = 0f; accAVocSq = 0f; accAHighSq = 0f
            accBBassSq = 0f; accBVocSq = 0f; accBHighSq = 0f
            accMBassSq = 0f; accMMudSq = 0f; accMVocSq = 0f; accMHighSq = 0f; accMTotalSq = 0f
            accMPeak = 0f; accOnsetPeak = 0f
            deckABassRms = 0f; deckAVocalRms = 0f; deckAHighRms = 0f
            deckBBassRms = 0f; deckBVocalRms = 0f; deckBHighRms = 0f
            masterBassRms = 0f; masterVocalRms = 0f; masterHighRms = 0f
            masterPeak = 0f; masterHeadroomDb = 18f; beatOnsetEnergy = 0f
            bassClashScore = 0f; vocalClashScore = 0f; mudScore = 0f; clipRiskScore = 0f
            updateCounter = 0L
        }

        fun pushFrameZeroAlloc(deckAMono: Float, deckBMono: Float, masterMono: Float, masterAbsPeak: Float) {
            val a = if (deckAMono.isFinite()) deckAMono else 0f
            val b = if (deckBMono.isFinite()) deckBMono else 0f
            val m = if (masterMono.isFinite()) masterMono else 0f

            aLp160 += (a - aLp160) * alpha160
            aLp300 += (a - aLp300) * alpha300
            aLp3500 += (a - aLp3500) * alpha3500
            aLp6000 += (a - aLp6000) * alpha6000
            val aVoc = aLp3500 - aLp300
            val aHigh = a - aLp6000
            accABassSq += aLp160 * aLp160
            accAVocSq += aVoc * aVoc
            accAHighSq += aHigh * aHigh

            bLp160 += (b - bLp160) * alpha160
            bLp300 += (b - bLp300) * alpha300
            bLp3500 += (b - bLp3500) * alpha3500
            bLp6000 += (b - bLp6000) * alpha6000
            val bVoc = bLp3500 - bLp300
            val bHigh = b - bLp6000
            accBBassSq += bLp160 * bLp160
            accBVocSq += bVoc * bVoc
            accBHighSq += bHigh * bHigh

            mLp160 += (m - mLp160) * alpha160
            mLp200 += (m - mLp200) * alpha200
            mLp300 += (m - mLp300) * alpha300
            mLp500 += (m - mLp500) * alpha500
            mLp3500 += (m - mLp3500) * alpha3500
            mLp6000 += (m - mLp6000) * alpha6000
            val mMud = mLp500 - mLp200
            val mVoc = mLp3500 - mLp300
            val mHigh = m - mLp6000
            accMBassSq += mLp160 * mLp160
            accMMudSq += mMud * mMud
            accMVocSq += mVoc * mVoc
            accMHighSq += mHigh * mHigh
            accMTotalSq += m * m

            val absM = abs(m)
            mFastEnv += (absM - mFastEnv) * fastEnvAlpha
            mSlowEnv += (absM - mSlowEnv) * slowEnvAlpha
            val onset = (mFastEnv - mSlowEnv).coerceAtLeast(0f)
            if (onset > accOnsetPeak) accOnsetPeak = onset
            if (masterAbsPeak > accMPeak) accMPeak = masterAbsPeak

            accCount++
            if (accCount >= EARS_WINDOW_FRAMES) {
                val inv = 1.0f / accCount.toFloat()
                val aB = sqrt((accABassSq * inv).coerceAtLeast(0f))
                val aV = sqrt((accAVocSq * inv).coerceAtLeast(0f))
                val aH = sqrt((accAHighSq * inv).coerceAtLeast(0f))
                val bB = sqrt((accBBassSq * inv).coerceAtLeast(0f))
                val bV = sqrt((accBVocSq * inv).coerceAtLeast(0f))
                val bH = sqrt((accBHighSq * inv).coerceAtLeast(0f))
                val mB = sqrt((accMBassSq * inv).coerceAtLeast(0f))
                val mMudRms = sqrt((accMMudSq * inv).coerceAtLeast(0f))
                val mV = sqrt((accMVocSq * inv).coerceAtLeast(0f))
                val mH = sqrt((accMHighSq * inv).coerceAtLeast(0f))
                val mTot = sqrt((accMTotalSq * inv).coerceAtLeast(0f))
                val pk = accMPeak.coerceIn(0f, 1.5f)
                val headroomDb = if (pk > 1e-4f) {
                    (-20.0 * ln(pk.toDouble()) / ln(10.0)).toFloat().coerceIn(-3f, 48f)
                } else {
                    48f
                }

                // Bass clash: both decks carrying strong < 160 Hz energy simultaneously
                val minBass = min(aB, bB)
                val maxBass = max(aB, bB)
                val bassBalance = if (maxBass > 1e-4f) (minBass / maxBass).coerceIn(0f, 1f) else 0f
                val bassEnergyGate = (minBass / 0.055f).coerceIn(0f, 1f)
                val bassClash = (bassBalance * bassEnergyGate).coerceIn(0f, 1f)

                // Vocal clash: both decks carrying active 300 Hz - 3.5 kHz vocal-band energy simultaneously
                val minVoc = min(aV, bV)
                val maxVoc = max(aV, bV)
                val vocBalance = if (maxVoc > 1e-4f) (minVoc / maxVoc).coerceIn(0f, 1f) else 0f
                val vocEnergyGate = (minVoc / 0.045f).coerceIn(0f, 1f)
                val vocalClash = (vocBalance * vocEnergyGate).coerceIn(0f, 1f)

                // Mud score: excessive 200 - 500 Hz buildup on Master bus
                val mudRatio = if (mTot > 1e-4f) (mMudRms / mTot) else 0f
                val mudGate = (mMudRms / 0.05f).coerceIn(0f, 1f)
                val mud = (((mudRatio - 0.30f) / 0.45f).coerceIn(0f, 1f) * mudGate).coerceIn(0f, 1f)

                // Clip risk: approaching limiter knee (> 0.80 peak)
                val clipRisk = ((pk - 0.80f) / 0.18f).coerceIn(0f, 1f)

                deckABassRms = aB
                deckAVocalRms = aV
                deckAHighRms = aH
                deckBBassRms = bB
                deckBVocalRms = bV
                deckBHighRms = bH
                masterBassRms = mB
                masterVocalRms = mV
                masterHighRms = mH
                masterPeak = pk
                masterHeadroomDb = headroomDb
                beatOnsetEnergy = (accOnsetPeak * 4.0f).coerceIn(0f, 1f)
                bassClashScore = bassClash
                vocalClashScore = vocalClash
                mudScore = mud
                clipRiskScore = clipRisk
                updateCounter++

                // Reset window accumulators (keep IIR filter states continuous across windows!)
                accCount = 0
                accABassSq = 0f; accAVocSq = 0f; accAHighSq = 0f
                accBBassSq = 0f; accBVocSq = 0f; accBHighSq = 0f
                accMBassSq = 0f; accMMudSq = 0f; accMVocSq = 0f; accMHighSq = 0f; accMTotalSq = 0f
                accMPeak = 0f; accOnsetPeak = 0f
            }
        }

        fun snapshot(): MixerAudioEarsTelemetry = MixerAudioEarsTelemetry(
            deckABassRms = deckABassRms,
            deckAVocalRms = deckAVocalRms,
            deckAHighRms = deckAHighRms,
            deckBBassRms = deckBBassRms,
            deckBVocalRms = deckBVocalRms,
            deckBHighRms = deckBHighRms,
            masterBassRms = masterBassRms,
            masterVocalRms = masterVocalRms,
            masterHighRms = masterHighRms,
            masterPeak = masterPeak,
            masterHeadroomDb = masterHeadroomDb,
            beatOnsetEnergy = beatOnsetEnergy,
            bassClashScore = bassClashScore,
            vocalClashScore = vocalClashScore,
            mudScore = mudScore,
            clipRiskScore = clipRiskScore,
            updateCounter = updateCounter
        )
    }

    private val audioEars = AudioEarsAnalyzer(OUTPUT_SAMPLE_RATE)

    fun snapshotAudioEarsTelemetry(): MixerAudioEarsTelemetry = audioEars.snapshot()

    private val isThreadRunning = AtomicBoolean(false)
    @Volatile private var isReleased = false
    private var audioThread: Thread? = null
    private var audioTrack: AudioTrack? = null
    private val trackLock = Any()
    private val playbackLock = ReentrantLock()
    private val playbackCondition = playbackLock.newCondition()
    @Volatile private var isAudioTrackPaused = true

    internal fun channelFor(deck: MixerDeckId): DeckChannel =
        if (deck == MixerDeckId.DECK_A) deckA else deckB

    fun snapshotState(): SongMixerBetaState = SongMixerBetaState(
        deckA = deckA.toUiState(),
        deckB = deckB.toUiState(),
        crossfader = crossfader,
        crossfaderCurve = crossfaderCurve,
        automixEnabled = automixEnabled,
        isAutomixing = isAutomixing,
        automixTargetDeck = automixTargetDeck,
        automixProgress = automixProgress,
        masterPeakLevel = masterPeakLevel,
        audioSessionId = activeAudioSessionId,
        statusMessage = statusMessage
    )

    // --- Track Loading (Offline MediaExtractor + MediaCodec -> mmap cache file) ---

    fun markDeckLoading(deck: MixerDeckId, loading: Boolean) {
        channelFor(deck).isLoading = loading
    }

    fun setStatusMessage(message: String?) {
        statusMessage = message
    }

    /**
     * Re-arms the engine after [releaseAndWipeAllMemory] so reusing the same instance on mixer
     * reopen never silently aborts decoding or playback.
     */
    fun prepareForSession() {
        isReleased = false
    }

    internal fun isReleasedForTest(): Boolean = isReleased

    internal fun getPlayStartFadeRemainingForTest(deck: MixerDeckId): Int =
        channelFor(deck).playStartFadeRemaining

    /**
     * Decodes a local audio [uri] (from `OpenDocument`) on a background I/O thread into a temporary
     * 48 kHz stereo 16-bit PCM file in [cacheDir], estimates its BPM locally via onset autocorrelation,
     * and memory-maps it read-only (0 Java heap).
     */
    fun loadTrackFromUri(context: Context, deck: MixerDeckId, uri: Uri, displayTitle: String): Boolean {
        isReleased = false
        val ch = channelFor(deck)
        ch.isLoading = true
        val extractor = MediaExtractor()
        return try {
            val afd = context.contentResolver.openAssetFileDescriptor(uri, "r")
                ?: return false.also {
                    ch.isLoading = false
                    statusMessage = "Could not open selected local audio file."
                }
            afd.use { fd ->
                extractor.setDataSource(fd.fileDescriptor, fd.startOffset, fd.length)
            }
            decodeExtractorToDeck(
                context = context,
                deck = deck,
                extractor = extractor,
                displayTitle = displayTitle,
                knownBpm = null,
                onlineSource = false
            )
        } catch (t: Throwable) {
            ch.isLoading = false
            statusMessage = "Could not decode local audio track: ${t.message ?: "unsupported file"}"
            false
        } finally {
            runCatching { extractor.release() }
        }
    }

    /**
     * Decodes a downloaded local seekable audio [file] (e.g. `mixer_deck_a.m4a` / `.webm`)
     * on a background I/O thread via built-in Android [MediaExtractor] + [MediaCodec] into a
     * bounded read-only mmap PCM cache file. Opening a local file avoids native `MediaExtractor`
     * remote-stream failures (`Failed to instantiate extractor.`) on `googlevideo.com` URLs.
     */
    fun loadTrackFromLocalFile(
        context: Context,
        deck: MixerDeckId,
        file: File,
        displayTitle: String,
        knownBpm: Float? = null,
        onlineSource: Boolean = true
    ): Boolean {
        isReleased = false
        val ch = channelFor(deck)
        ch.isLoading = true
        if (!file.exists() || !file.isFile || file.length() <= 0L) {
            ch.isLoading = false
            statusMessage = "Downloaded audio cache file is missing or empty."
            return false
        }
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            decodeExtractorToDeck(
                context = context,
                deck = deck,
                extractor = extractor,
                displayTitle = displayTitle,
                knownBpm = knownBpm,
                onlineSource = onlineSource
            )
        } catch (t: Throwable) {
            ch.isLoading = false
            statusMessage = "Could not decode downloaded audio: ${t.message ?: "unsupported format"}"
            false
        } finally {
            runCatching { extractor.release() }
        }
    }

    /**
     * Decodes a validated YouTube HTTPS audio stream URL on a background I/O thread via built-in
     * Android [MediaExtractor] + [MediaCodec] into a bounded read-only mmap PCM cache file.
     * Prefer downloading to a local cache file and calling [loadTrackFromLocalFile].
     */
    fun loadTrackFromStreamUrl(
        context: Context,
        deck: MixerDeckId,
        streamUrl: String,
        displayTitle: String,
        knownBpm: Float? = null,
        userAgent: String = YouTubeAudioSearchClient.USER_AGENT
    ): Boolean {
        isReleased = false
        val ch = channelFor(deck)
        ch.isLoading = true
        val safeUrl = YouTubeAudioSearchClient.validateSafeHttpsUrl(streamUrl)
        if (safeUrl == null) {
            ch.isLoading = false
            statusMessage = "Blocked unsafe stream URL."
            return false
        }
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(
                safeUrl,
                mapOf("User-Agent" to userAgent.ifBlank { YouTubeAudioSearchClient.USER_AGENT })
            )
            decodeExtractorToDeck(
                context = context,
                deck = deck,
                extractor = extractor,
                displayTitle = displayTitle,
                knownBpm = knownBpm,
                onlineSource = true
            )
        } catch (t: Throwable) {
            ch.isLoading = false
            statusMessage = "Could not load YouTube audio stream: ${t.message ?: "network unavailable"}"
            false
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun decodeExtractorToDeck(
        context: Context,
        deck: MixerDeckId,
        extractor: MediaExtractor,
        displayTitle: String,
        knownBpm: Float? = null,
        onlineSource: Boolean = false
    ): Boolean {
        val ch = channelFor(deck)
        val dir = cacheDir ?: File(context.cacheDir, "song_mixer_beta")
        if (!dir.exists()) dir.mkdirs()
        val tempFile = File(dir, "mixer_${deck.name.lowercase()}_${System.nanoTime()}.pcm")
        var codec: MediaCodec? = null
        try {
            var audioTrackIdx = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) {
                    audioTrackIdx = i
                    inputFormat = fmt
                    break
                }
            }
            if (audioTrackIdx < 0 || inputFormat == null) {
                ch.isLoading = false
                statusMessage = "Unsupported audio track format."
                return false
            }
            extractor.selectTrack(audioTrackIdx)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: return false
            val srcRate = if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceIn(8000, 192000)
            } else {
                OUTPUT_SAMPLE_RATE
            }
            val srcChannels = if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 8)
            } else {
                2
            }

            codec = MediaCodec.createDecoderByType(mime).also {
                it.configure(inputFormat, null, null, 0)
                it.start()
            }

            val bufferInfo = MediaCodec.BufferInfo()
            var inputEos = false
            var outputEos = false
            var actualRate = srcRate
            var actualChannels = srcChannels
            var outFramesWritten = 0
            var firstAudibleFrame = -1
            val maxFrames = OUTPUT_SAMPLE_RATE * MAX_TRACK_SECONDS

            // Streaming onset envelope collector for BPM estimation (100 Hz = 10ms hop, capped at 90s = 9000 floats)
            val maxOnsetFrames = 9000
            val onsetEnergy = FloatArray(maxOnsetFrames)
            var onsetCount = 0
            var onsetAccum = 0.0f
            var onsetSampleCounter = 0
            val onsetHopFrames = OUTPUT_SAMPLE_RATE / ONSET_ENV_HZ // 480 frames = 10 ms

            // Compact 1-second peak buckets (< 2 KB) downsampled to <= 96 waveform bars on completion
            val secPeaks = FloatArray(MAX_TRACK_SECONDS)
            var secPeakCount = 0
            var secPeakAccum = 0f
            var secSampleCounter = 0

            // Resampler state & small reusable byte write buffer (16 KB)
            var resamplePhase = 0.0
            var prevL = 0f
            var prevR = 0f
            val writeBuf = ByteArray(16384)
            var writePos = 0

            BufferedOutputStream(FileOutputStream(tempFile), 32768).use { fos ->
                while (!outputEos && outFramesWritten < maxFrames && !isReleased) {
                    if (!inputEos) {
                        val inIdx = codec.dequeueInputBuffer(10_000L)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)
                            if (inBuf != null) {
                                val sampleSize = extractor.readSampleData(inBuf, 0)
                                if (sampleSize < 0) {
                                    codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputEos = true
                                } else {
                                    val pts = extractor.sampleTime
                                    codec.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                                    extractor.advance()
                                }
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFmt = codec.outputFormat
                            if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                actualRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceIn(8000, 192000)
                            }
                            if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                actualChannels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 8)
                            }
                        }
                        outIdx >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null && bufferInfo.size > 0) {
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                outBuf.order(ByteOrder.LITTLE_ENDIAN)
                                val srcFrames = bufferInfo.size / (2 * actualChannels)
                                val rateStep = actualRate.toDouble() / OUTPUT_SAMPLE_RATE.toDouble()

                                var inFrame = 0
                                while (inFrame < srcFrames && outFramesWritten < maxFrames) {
                                    val byteOff = bufferInfo.offset + inFrame * actualChannels * 2
                                    val curL = outBuf.getShort(byteOff) * INV_SHORT_MAX
                                    val curR = if (actualChannels >= 2) {
                                        outBuf.getShort(byteOff + 2) * INV_SHORT_MAX
                                    } else {
                                        curL
                                    }

                                    while (resamplePhase < 1.0 && outFramesWritten < maxFrames) {
                                        val frac = resamplePhase.toFloat()
                                        val outL = prevL + (curL - prevL) * frac
                                        val outR = prevR + (curR - prevR) * frac
                                        val sL = (outL.coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(-32768, 32767)
                                        val sR = (outR.coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(-32768, 32767)
                                        writeBuf[writePos++] = (sL and 0xFF).toByte()
                                        writeBuf[writePos++] = ((sL shr 8) and 0xFF).toByte()
                                        writeBuf[writePos++] = (sR and 0xFF).toByte()
                                        writeBuf[writePos++] = ((sR shr 8) and 0xFF).toByte()
                                        if (writePos >= writeBuf.size) {
                                            fos.write(writeBuf, 0, writePos)
                                            writePos = 0
                                        }
                                        if (firstAudibleFrame < 0 && (abs(outL) > SILENCE_THRESHOLD || abs(outR) > SILENCE_THRESHOLD)) {
                                            firstAudibleFrame = outFramesWritten
                                        }
                                        outFramesWritten++

                                        // Accumulate mono energy for local BPM onset detection + capped waveform preview
                                        val mono = 0.5f * (outL + outR)
                                        val absMono = abs(mono)
                                        if (absMono > secPeakAccum) secPeakAccum = absMono
                                        secSampleCounter++
                                        if (secSampleCounter >= OUTPUT_SAMPLE_RATE) {
                                            if (secPeakCount < MAX_TRACK_SECONDS) {
                                                secPeaks[secPeakCount++] = secPeakAccum
                                            }
                                            secPeakAccum = 0f
                                            secSampleCounter = 0
                                        }
                                        if (onsetCount < maxOnsetFrames) {
                                            onsetAccum += mono * mono
                                            onsetSampleCounter++
                                            if (onsetSampleCounter >= onsetHopFrames) {
                                                onsetEnergy[onsetCount++] = sqrt(onsetAccum / onsetHopFrames)
                                                onsetAccum = 0f
                                                onsetSampleCounter = 0
                                            }
                                        }
                                        resamplePhase += rateStep
                                    }
                                    resamplePhase -= 1.0
                                    prevL = curL
                                    prevR = curR
                                    inFrame++
                                }
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputEos = true
                            }
                        }
                    }
                }
                if (writePos > 0) {
                    fos.write(writeBuf, 0, writePos)
                }
                fos.flush()
            }

            if (isReleased || outFramesWritten <= 0) {
                runCatching { tempFile.delete() }
                ch.isLoading = false
                if (!isReleased) {
                    statusMessage = "Audio file contained no decodable PCM frames."
                }
                return false
            }

            if (secSampleCounter > 0 && secPeakCount < MAX_TRACK_SECONDS) {
                secPeaks[secPeakCount++] = secPeakAccum
            }
            val waveformBars = downsampleCappedWaveformBars(secPeaks, secPeakCount)

            val bpm = knownBpm?.takeIf { it.isFinite() && it in 60f..195f }
                ?: estimateBpmFromOnsetEnvelope(onsetEnergy, onsetCount)
            val cleanTitle = displayTitle.substringBeforeLast('.').trim().take(48)
                .ifBlank { if (onlineSource) "YouTube Audio" else "Local Track" }
            ch.attachMappedFile(
                file = tempFile,
                frames = outFramesWritten,
                title = cleanTitle,
                bpm = bpm,
                onlineSource = onlineSource,
                waveformBars = waveformBars,
                firstAudibleFrame = if (firstAudibleFrame >= 0) firstAudibleFrame else 0
            )
            statusMessage = "Loaded \"$cleanTitle\" (${String.format(java.util.Locale.US, "%.1f", bpm)} BPM)"
            return true
        } catch (t: Throwable) {
            runCatching { tempFile.delete() }
            ch.isLoading = false
            statusMessage = "Could not decode audio track: ${t.message ?: "unsupported file"}"
            return false
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
        }
    }

    /**
     * Loads a deterministic in-memory stereo PCM buffer for JVM unit tests (no Android MediaCodec needed).
     */
    fun loadTestPcm(deck: MixerDeckId, interleavedStereo: ShortArray, title: String = "Test Track", bpm: Float? = null) {
        isReleased = false
        val resolvedBpm = bpm ?: estimateBpmFromStereoPcm(interleavedStereo)
        channelFor(deck).attachTestPcmArray(interleavedStereo, title, resolvedBpm)
    }

    /**
     * Loads 3 lockstep in-memory stem PCM buffers (`VOC`, `DRM`, `HRM`) for deterministic unit tests.
     */
    fun loadTestThreeStemsPcm(
        deck: MixerDeckId,
        vocInterleaved: ShortArray,
        drmInterleaved: ShortArray,
        hrmInterleaved: ShortArray,
        title: String = "Neural 3-Stem Track",
        bpm: Float = 124.0f
    ) {
        isReleased = false
        channelFor(deck).attachTestThreeStemArrays(
            vocInterleaved = vocInterleaved,
            drmInterleaved = drmInterleaved,
            hrmInterleaved = hrmInterleaved,
            title = title,
            bpm = bpm
        )
    }

    internal fun getDeckSourcePcmSnapshot(deck: MixerDeckId): Triple<File?, Int, Long> =
        channelFor(deck).getSourcePcmSnapshot()

    fun attachNeuralThreeStems(
        deck: MixerDeckId,
        vocFile: File,
        drmFile: File,
        hrmFile: File,
        frames: Int,
        expectedGeneration: Long,
        initialReadyFrames: Int = frames,
        initialReadyChunkIndex: Int = -1,
        chunkStepFrames: Int = 0,
        totalChunks: Int = 0
    ): Boolean = channelFor(deck).attachThreeStemFiles(
        vocFile = vocFile,
        drmFile = drmFile,
        hrmFile = hrmFile,
        frames = frames,
        expectedGeneration = expectedGeneration,
        initialReadyFrames = initialReadyFrames,
        initialReadyChunkIndex = initialReadyChunkIndex,
        chunkStepFrames = chunkStepFrames,
        totalChunks = totalChunks
    )

    fun updateNeuralReadyFrames(
        deck: MixerDeckId,
        readyFrames: Int,
        expectedGeneration: Long
    ): Boolean = channelFor(deck).updateReadyNeuralFrames(readyFrames, expectedGeneration)

    fun markNeuralChunkReady(
        deck: MixerDeckId,
        chunkIndex: Int,
        stepFrames: Int,
        totalChunks: Int,
        contiguousReadyFrames: Int,
        expectedGeneration: Long
    ): Boolean = channelFor(deck).markNeuralChunkReady(
        chunkIndex = chunkIndex,
        stepFrames = stepFrames,
        totalChunks = totalChunks,
        contiguousReadyFrames = contiguousReadyFrames,
        expectedGeneration = expectedGeneration
    )

    fun getDeckPlayheadFrame(deck: MixerDeckId): Int {
        val ch = channelFor(deck)
        return ch.playheadFrame.toInt().coerceIn(0, (ch.totalFrames - 1).coerceAtLeast(0))
    }

    fun getFirstAudibleFrame(deck: MixerDeckId): Int = channelFor(deck).firstAudibleFrame

    fun clearNeuralThreeStems(
        deck: MixerDeckId,
        expectedGeneration: Long? = null
    ) {
        channelFor(deck).detachThreeStems(expectedGeneration)
    }

    internal fun setTestNeuralReadyFrames(deck: MixerDeckId, readyFrames: Int) {
        val ch = channelFor(deck)
        synchronized(ch.ioLock) {
            ch.readyNeuralFrames.set(readyFrames.coerceIn(0, ch.stemFrames))
        }
    }

    internal fun getReadyNeuralFrames(deck: MixerDeckId): Int =
        channelFor(deck).readyNeuralFrames.get()

    // --- Transport, Cue, Loop, Stem, EQ, Filter & Crossfader Controls ---

    fun togglePlayPause(deck: MixerDeckId) {
        val ch = channelFor(deck)
        if (!ch.isLoaded) return
        if (ch.isPlaying) {
            ch.armPauseMicroFade()
            ch.isPlaying = false
            if (!deckA.isPlaying && !deckB.isPlaying) {
                pauseAndParkAudioLoop()
            }
        } else {
            val cueFrame = ch.firstAudibleFrame.coerceIn(0, (ch.totalFrames - 1).coerceAtLeast(0))
            if (ch.playheadFrame >= (ch.totalFrames - 1).coerceAtLeast(0) ||
                (ch.playheadFrame == 0.0 && cueFrame > 0)
            ) {
                ch.playheadFrame = cueFrame.toDouble()
            }
            ch.pauseFadeRemaining = 0
            ch.playStartFadeRemaining = MICRO_FADE_FRAMES
            ch.isPlaying = true
            ensureAudioPlaybackLoopStarted()
        }
    }

    fun hasAnyDeckPlaying(): Boolean = deckA.isPlaying || deckB.isPlaying

    /**
     * Smoothly ducks or restores master output gain (`0.15f..1.0f`) on `AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK`
     * with strictly 0 heap allocations in the audio loop.
     */
    fun setDuckGain(gain: Float) {
        duckGain = sanitizeFinite(gain, 1.0f).coerceIn(0.15f, 1.0f)
    }

    /**
     * Pauses both decks, flushes `AudioTrack`, and parks the mixer thread with 0% CPU
     * while keeping loaded tracks ready to resume instantaneously.
     */
    fun pauseAllDecks() {
        if (deckA.isPlaying) deckA.armPauseMicroFade()
        if (deckB.isPlaying) deckB.armPauseMicroFade()
        deckA.isPlaying = false
        deckB.isPlaying = false
        pauseAndParkAudioLoop()
    }

    /**
     * Pauses a single deck cleanly with a micro-fade and parks the audio thread only if both decks are paused.
     */
    fun pauseDeck(deck: MixerDeckId) {
        val ch = channelFor(deck)
        if (ch.isPlaying) {
            ch.armPauseMicroFade()
            ch.isPlaying = false
        }
        if (!deckA.isPlaying && !deckB.isPlaying) {
            pauseAndParkAudioLoop()
        }
    }

    /**
     * Ensures a loaded deck is playing for an incoming AI DJ transition without toggling off an already playing deck.
     */
    fun ensureDeckPlayingForMix(deck: MixerDeckId, startAudioLoop: Boolean = true) {
        val ch = channelFor(deck)
        if (!ch.isLoaded || ch.isPlaying) return
        val cueFrame = ch.firstAudibleFrame.coerceIn(0, (ch.totalFrames - 1).coerceAtLeast(0))
        if (ch.playheadFrame >= (ch.totalFrames - 1).coerceAtLeast(0) ||
            (ch.playheadFrame == 0.0 && cueFrame > 0)
        ) {
            ch.playheadFrame = cueFrame.toDouble()
        }
        ch.pauseFadeRemaining = 0
        ch.playStartFadeRemaining = MICRO_FADE_FRAMES
        ch.isPlaying = true
        if (startAudioLoop) {
            ensureAudioPlaybackLoopStarted()
        }
    }

    fun setPlayingForTest(deck: MixerDeckId, playing: Boolean) {
        val ch = channelFor(deck)
        if (!ch.isLoaded) return
        if (playing && !ch.isPlaying) {
            ch.pauseFadeRemaining = 0
            ch.playStartFadeRemaining = MICRO_FADE_FRAMES
        } else if (!playing && ch.isPlaying) {
            ch.armPauseMicroFade()
        }
        ch.isPlaying = playing
    }

    fun seekToMs(deck: MixerDeckId, positionMs: Long) {
        val ch = channelFor(deck)
        if (!ch.isLoaded || ch.totalFrames <= 0) return
        val targetFrame = ((positionMs.coerceAtLeast(0L) * OUTPUT_SAMPLE_RATE.toLong()) / 1000L)
            .toDouble()
            .coerceIn(0.0, (ch.totalFrames - 1).toDouble())
        ch.armMicroFadeJump()
        ch.playheadFrame = targetFrame
        ch.stftSeparator.reset()
    }

    /**
     * Fine touch-scrub on the turntable platter (`deltaMs` positive = forward, negative = reverse).
     */
    fun scrubRelativeMs(deck: MixerDeckId, deltaMs: Long) {
        val ch = channelFor(deck)
        if (!ch.isLoaded || ch.totalFrames <= 0) return
        val deltaFrames = (deltaMs.coerceIn(-10_000L, 10_000L) * OUTPUT_SAMPLE_RATE.toLong()) / 1000.0
        ch.armMicroFadeJump()
        ch.playheadFrame = (ch.playheadFrame + deltaFrames).coerceIn(0.0, (ch.totalFrames - 1).toDouble())
        ch.stftSeparator.reset()
    }

    /**
     * Momentary platter pitch-bend nudge (`-8%..+8%`), sanitized against `NaN`/`Infinity`.
     */
    fun nudgePitchBend(deck: MixerDeckId, bendPercent: Float) {
        val ch = channelFor(deck)
        ch.pitchBendPercent = sanitizeFinite(bendPercent, 0f).coerceIn(-MAX_PITCH_BEND_PERCENT, MAX_PITCH_BEND_PERCENT)
    }

    /**
     * Momentary vinyl-brake platter hold: decelerates playback smoothly to 0x while held,
     * and smoothly spins back up to tempo on release.
     */
    fun setVinylBrake(deck: MixerDeckId, active: Boolean) {
        channelFor(deck).vinylBrakeActive = active
    }

    fun setDeckControlMode(deck: MixerDeckId, mode: DeckControlMode) {
        val ch = channelFor(deck)
        if (ch.controlMode != mode) {
            ch.armMicroFadeJump()
            ch.controlMode = mode
            ch.stftSeparator.reset()
        }
    }

    fun setStemGain(deck: MixerDeckId, slot: StemSlot, gain: Float) {
        val safe = sanitizeFinite(gain, 1.0f).coerceIn(0f, MAX_STEM_GAIN)
        val ch = channelFor(deck)
        when (slot) {
            StemSlot.DRUMS -> ch.drumsGain = safe
            StemSlot.HARMONICS -> ch.harmonicsGain = safe
            StemSlot.VOCALS -> ch.vocalsGain = safe
        }
    }

    fun toggleStemMute(deck: MixerDeckId, slot: StemSlot) {
        val ch = channelFor(deck)
        when (slot) {
            StemSlot.DRUMS -> ch.drumsMuted = !ch.drumsMuted
            StemSlot.HARMONICS -> ch.harmonicsMuted = !ch.harmonicsMuted
            StemSlot.VOCALS -> ch.vocalsMuted = !ch.vocalsMuted
        }
    }

    fun toggleStemSolo(deck: MixerDeckId, slot: StemSlot) {
        val ch = channelFor(deck)
        when (slot) {
            StemSlot.DRUMS -> ch.drumsSolo = !ch.drumsSolo
            StemSlot.HARMONICS -> ch.harmonicsSolo = !ch.harmonicsSolo
            StemSlot.VOCALS -> ch.vocalsSolo = !ch.vocalsSolo
        }
    }

    fun setMuteFxEchoEnabled(deck: MixerDeckId, enabled: Boolean) {
        channelFor(deck).muteFxEchoEnabled = enabled
    }

    fun setClassicEqGain(deck: MixerDeckId, slot: EqSlot, gain: Float) {
        val safe = sanitizeFinite(gain, 1.0f).coerceIn(0f, MAX_STEM_GAIN)
        val ch = channelFor(deck)
        when (slot) {
            EqSlot.LOW -> ch.eqLowGain = safe
            EqSlot.MID -> ch.eqMidGain = safe
            EqSlot.HIGH -> ch.eqHighGain = safe
        }
    }

    fun setFilterPosition(deck: MixerDeckId, position: Float) {
        channelFor(deck).filterPosition = sanitizeFinite(position, 0f).coerceIn(-1f, 1f)
    }

    /**
     * Atomically updates 3-band EQ (`LOW`/`MID`/`HIGH`) and resonant `LPF/HPF` filter targets on [deck].
     * The audio thread ramps toward these targets via its existing per-sample smoothers (0 crackling, 0 allocation).
     */
    fun applyDeckEqAndFilter(
        deck: MixerDeckId,
        eqLowGain: Float,
        eqMidGain: Float,
        eqHighGain: Float,
        filterPosition: Float
    ) {
        val ch = channelFor(deck)
        ch.eqLowGain = sanitizeFinite(eqLowGain, 1.0f).coerceIn(0f, MAX_STEM_GAIN)
        ch.eqMidGain = sanitizeFinite(eqMidGain, 1.0f).coerceIn(0f, MAX_STEM_GAIN)
        ch.eqHighGain = sanitizeFinite(eqHighGain, 1.0f).coerceIn(0f, MAX_STEM_GAIN)
        ch.filterPosition = sanitizeFinite(filterPosition, 0f).coerceIn(-1f, 1f)
    }

    /**
     * Applies a full [RemixDeckSettings] target (`VOC`/`DRM`/`HRM`, mutes, 3-band EQ, `LPF/HPF`)
     * cleanly using the engine's existing per-sample smoothers.
     */
    fun applyDeckRemixSettings(
        deck: MixerDeckId,
        settings: RemixDeckSettings,
        applyStems: Boolean = true,
        applyEqAndFilter: Boolean = true
    ) {
        val ch = channelFor(deck)
        if (applyStems) {
            ch.vocalsSolo = false
            ch.drumsSolo = false
            ch.harmonicsSolo = false
            ch.vocalsMuted = settings.vocalsMuted
            ch.drumsMuted = settings.drumsMuted
            ch.harmonicsMuted = settings.harmonicsMuted
            ch.vocalsGain = sanitizeFinite(settings.vocalsGain, 1.0f).coerceIn(0f, MAX_STEM_GAIN)
            ch.drumsGain = sanitizeFinite(settings.drumsGain, 1.0f).coerceIn(0f, MAX_STEM_GAIN)
            ch.harmonicsGain = sanitizeFinite(settings.harmonicsGain, 1.0f).coerceIn(0f, MAX_STEM_GAIN)
        }
        if (applyEqAndFilter) {
            ch.eqLowGain = sanitizeFinite(settings.eqLowGain, 1.0f).coerceIn(0f, MAX_STEM_GAIN)
            ch.eqMidGain = sanitizeFinite(settings.eqMidGain, 1.0f).coerceIn(0f, MAX_STEM_GAIN)
            ch.eqHighGain = sanitizeFinite(settings.eqHighGain, 1.0f).coerceIn(0f, MAX_STEM_GAIN)
            ch.filterPosition = sanitizeFinite(settings.filterPosition, 0f).coerceIn(-1f, 1f)
        }
    }

    fun setTempoPercent(deck: MixerDeckId, percent: Float) {
        val ch = channelFor(deck)
        ch.tempoPercent = sanitizeFinite(percent, 0f).coerceIn(-MAX_TEMPO_PERCENT, MAX_TEMPO_PERCENT)
        ch.isSynced = false
    }

    /**
     * 1-tap BPM Sync: matches [targetDeck]'s effective BPM to the opposite deck's effective BPM
     * (with smart half/double-time folding if closer to 1.0x) within `±16%`.
     */
    fun syncDeckBpm(targetDeck: MixerDeckId): Float {
        val target = channelFor(targetDeck)
        val master = channelFor(targetDeck.opposite())
        val syncedPct = computeSyncTempoPercent(
            targetBaseBpm = target.detectedBpm,
            masterEffectiveBpm = master.effectiveBpm()
        )
        target.tempoPercent = syncedPct
        target.isSynced = true
        return syncedPct
    }

    /**
     * Hot Cue pad tap: if slot is unset, stores current position; if set, jumps immediately to slot.
     */
    fun triggerHotCue(deck: MixerDeckId, slotIndex: Int) {
        if (slotIndex !in 0..3) return
        val ch = channelFor(deck)
        if (!ch.isLoaded) return
        val existing = ch.hotCuesMs[slotIndex]
        if (existing < 0L) {
            ch.hotCuesMs[slotIndex] = ch.positionMs()
        } else {
            seekToMs(deck, existing)
        }
    }

    /**
     * Jumps directly to Hot Cue [slotIndex] (`0..3`) if it is populated, returning `true` on jump.
     */
    fun jumpToHotCueIfSet(deck: MixerDeckId, slotIndex: Int): Boolean {
        if (slotIndex !in 0..3) return false
        val ch = channelFor(deck)
        if (!ch.isLoaded) return false
        val posMs = ch.hotCuesMs[slotIndex]
        if (posMs < 0L) return false
        seekToMs(deck, posMs)
        return true
    }

    /**
     * Analyzes [deck]'s duration, first audible beat, and waveform preview energy to auto-populate
     * any empty Hot Cue slots (`C1` Intro/First Beat, `C2` Verse/Vocal Entry, `C3` Buildup, `C4` Drop/Chorus).
     * Never overwrites user-defined cues that are already set.
     */
    fun populateSmartHotCuesIfEmpty(deck: MixerDeckId): Boolean {
        val ch = channelFor(deck)
        if (!ch.isLoaded || ch.totalFrames <= 0) return false
        val durMs = ch.durationMs().coerceAtLeast(1_000L)
        val wf = ch.waveformPreview
        val firstBeatMs = ((ch.firstAudibleFrame.toLong() * 1000L) / OUTPUT_SAMPLE_RATE.toLong())
            .coerceIn(0L, (durMs - 500L).coerceAtLeast(0L))

        fun pickPeakMs(startFrac: Float, endFrac: Float, fallbackFrac: Float): Long {
            if (wf.size < 8) return (durMs * fallbackFrac).toLong().coerceIn(0L, durMs)
            val lo = (wf.size * startFrac).toInt().coerceIn(0, wf.size - 1)
            val hi = (wf.size * endFrac).toInt().coerceIn(lo, wf.size - 1)
            var bestIdx = lo
            var bestVal = -1f
            for (idx in lo..hi) {
                val v = sanitizeFinite(wf[idx], 0f)
                if (v > bestVal) {
                    bestVal = v
                    bestIdx = idx
                }
            }
            val frac = (bestIdx.toFloat() / wf.size.toFloat()).coerceIn(0.05f, 0.90f)
            return (durMs * frac).toLong().coerceIn(0L, durMs)
        }

        val candidates = longArrayOf(
            firstBeatMs,
            pickPeakMs(0.14f, 0.30f, 0.20f),
            pickPeakMs(0.36f, 0.52f, 0.44f),
            pickPeakMs(0.54f, 0.82f, 0.62f)
        )
        var populatedAny = false
        for (slot in 0..3) {
            if (ch.hotCuesMs[slot] < 0L) {
                ch.hotCuesMs[slot] = candidates[slot]
                populatedAny = true
            }
        }
        return populatedAny
    }

    fun clearHotCue(deck: MixerDeckId, slotIndex: Int) {
        if (slotIndex !in 0..3) return
        channelFor(deck).hotCuesMs[slotIndex] = -1L
    }

    /**
     * Auto-Loop toggle (`1`, `2`, `4`, `8` beats). Tapping the active beat length disables the loop.
     */
    fun toggleAutoLoop(deck: MixerDeckId, beats: Int) {
        val ch = channelFor(deck)
        if (!ch.isLoaded || beats !in intArrayOf(1, 2, 4, 8)) return
        if (ch.activeLoopBeats == beats) {
            ch.activeLoopBeats = 0
            ch.loopStartFrame = 0.0
            ch.loopEndFrame = 0.0
            return
        }
        setAutoLoopBeats(deck, beats)
    }

    /**
     * Deterministic loop setter for Autonomous AI DJ (`0` disables active loop; `1/2/4/8` engages beat-locked loop).
     */
    fun setAutoLoopBeats(deck: MixerDeckId, beats: Int) {
        val ch = channelFor(deck)
        if (!ch.isLoaded) return
        if (beats <= 0) {
            ch.activeLoopBeats = 0
            ch.loopStartFrame = 0.0
            ch.loopEndFrame = 0.0
            return
        }
        if (beats !in intArrayOf(1, 2, 4, 8)) return
        val framesPerBeat = (OUTPUT_SAMPLE_RATE.toDouble() * 60.0) / ch.detectedBpm.toDouble().coerceIn(65.0, 185.0)
        val loopLenFrames = framesPerBeat * beats.toDouble()
        val start = ch.playheadFrame.coerceIn(0.0, (ch.totalFrames - 1).coerceAtLeast(0).toDouble())
        val end = (start + loopLenFrames).coerceAtMost(ch.totalFrames.toDouble())
        if (end - start >= 512.0) {
            ch.loopStartFrame = start
            ch.loopEndFrame = end
            ch.activeLoopBeats = beats
        }
    }

    /**
     * Force-disables any active loop on [deck] immediately so playback resumes normal forward progression.
     */
    fun forceDisableAutoLoop(deck: MixerDeckId) {
        val ch = channelFor(deck)
        ch.activeLoopBeats = 0
        ch.loopStartFrame = 0.0
        ch.loopEndFrame = 0.0
    }

    fun setCrossfader(value: Float) {
        crossfader = sanitizeFinite(value, 0f).coerceIn(-1f, 1f)
    }

    fun setCrossfaderCurve(curve: CrossfaderCurve) {
        crossfaderCurve = curve
        activeAutomixCurve = curve
    }

    fun setAutomixEnabled(enabled: Boolean) {
        automixEnabled = enabled
        if (!enabled) {
            isAutomixing = false
            automixTargetDeck = null
            automixProgress = 0f
            automixElapsedMs = 0f
        }
    }

    fun configureAutomixFromSuggestion(curve: CrossfaderCurve, durationSec: Int) {
        crossfaderCurve = curve
        activeAutomixCurve = curve
        activeAutomixDurationMs = (durationSec.coerceIn(4, 12) * 1000f)
    }

    /**
     * Manually triggers an immediate smooth transition toward the opposite loaded deck.
     */
    fun triggerMixNow(startAudioLoop: Boolean = true): Boolean {
        val target = when {
            deckA.isPlaying && !deckB.isPlaying && deckB.isLoaded -> MixerDeckId.DECK_B
            deckB.isPlaying && !deckA.isPlaying && deckA.isLoaded -> MixerDeckId.DECK_A
            crossfader <= 0f && deckB.isLoaded -> MixerDeckId.DECK_B
            crossfader > 0f && deckA.isLoaded -> MixerDeckId.DECK_A
            else -> return false
        }
        startAutomixTransition(target, startAudioLoop)
        return true
    }

    private fun startAutomixTransition(target: MixerDeckId, startAudioLoop: Boolean) {
        val incoming = channelFor(target)
        val outgoing = channelFor(target.opposite())
        if (!incoming.isLoaded) return
        if (outgoing.isLoaded && incoming.detectedBpm > 0f) {
            syncDeckBpm(target)
        }
        val wasPlaying = incoming.isPlaying
        val cueFrame = incoming.firstAudibleFrame.coerceIn(0, (incoming.totalFrames - 1).coerceAtLeast(0))
        if (!wasPlaying && (
                incoming.playheadFrame < cueFrame ||
                    incoming.playheadFrame >= (incoming.totalFrames - OUTPUT_SAMPLE_RATE).coerceAtLeast(0)
                )
        ) {
            incoming.playheadFrame = cueFrame.toDouble()
        } else if (incoming.playheadFrame >= (incoming.totalFrames - OUTPUT_SAMPLE_RATE).coerceAtLeast(0)) {
            incoming.playheadFrame = cueFrame.toDouble()
        }
        if (!wasPlaying) {
            incoming.pauseFadeRemaining = 0
            incoming.playStartFadeRemaining = MICRO_FADE_FRAMES
        }
        incoming.isPlaying = true
        crossfaderCurve = activeAutomixCurve
        automixStartCrossfader = crossfader
        automixTargetDeck = target
        automixElapsedMs = 0f
        automixProgress = 0f
        isAutomixing = true
        statusMessage = if (target == MixerDeckId.DECK_B) {
            "Automix AI transitioning to Deck 2"
        } else {
            "Automix AI transitioning to Deck 1"
        }
        if (startAudioLoop) {
            ensureAudioPlaybackLoopStarted()
        }
    }

    /**
     * Advances the Automix AI state machine by [deltaMs] milliseconds.
     * Strictly 0-allocation so it can run directly on the audio render thread or in unit tests.
     */
    fun stepAutomixZeroAlloc(deltaMs: Float, startAudioLoop: Boolean = false) {
        val safeDelta = if (deltaMs.isFinite() && deltaMs > 0f) deltaMs else return
        if (!isAutomixing) {
            if (!automixEnabled) return
            // Trigger automatically when the active playing deck enters its final 12 seconds
            val aRemaining = deckA.durationMs() - deckA.positionMs()
            val bRemaining = deckB.durationMs() - deckB.positionMs()
            if (deckA.isPlaying && !deckB.isPlaying && deckB.isLoaded &&
                deckA.durationMs() > AUTOMIX_OUTRO_TRIGGER_MS && aRemaining in 1L..AUTOMIX_OUTRO_TRIGGER_MS
            ) {
                startAutomixTransition(MixerDeckId.DECK_B, startAudioLoop)
            } else if (deckB.isPlaying && !deckA.isPlaying && deckA.isLoaded &&
                deckB.durationMs() > AUTOMIX_OUTRO_TRIGGER_MS && bRemaining in 1L..AUTOMIX_OUTRO_TRIGGER_MS
            ) {
                startAutomixTransition(MixerDeckId.DECK_A, startAudioLoop)
            }
            return
        }

        val target = automixTargetDeck ?: run {
            isAutomixing = false
            return
        }
        automixElapsedMs += safeDelta
        val durationMs = if (activeAutomixCurve == CrossfaderCurve.FAST_CUT) {
            AUTOMIX_CUT_DURATION_MS
        } else {
            activeAutomixDurationMs.coerceIn(4_000f, 12_000f)
        }
        val p = (automixElapsedMs / durationMs).coerceIn(0f, 1f)
        automixProgress = p
        val destCf = if (target == MixerDeckId.DECK_B) 1.0f else -1.0f
        // Smooth S-curve crossfade progression (or crisp 100ms hard cut when FAST_CUT is selected)
        val eased = if (activeAutomixCurve == CrossfaderCurve.FAST_CUT) p else p * p * (3f - 2f * p)
        crossfader = (automixStartCrossfader + (destCf - automixStartCrossfader) * eased).coerceIn(-1f, 1f)

        if (p >= 1.0f) {
            val outgoing = channelFor(target.opposite())
            outgoing.isPlaying = false
            isAutomixing = false
            automixTargetDeck = null
            automixElapsedMs = 0f
        }
    }

    // --- Strictly 0-Byte Heap Allocation PCM Mixing Hot Path ---

    /**
     * Renders [frameCount] stereo frames (up to [BLOCK_FRAMES]) into [outInterleavedPcm]
     * (length >= `frameCount * 2`) with **0 bytes of heap allocation**.
     */
    fun mixBlockZeroAlloc(outInterleavedPcm: ShortArray, frameCount: Int = BLOCK_FRAMES) {
        val frames = frameCount.coerceIn(1, min(BLOCK_FRAMES, outInterleavedPcm.size / 2))
        val blockDurationMs = (frames * 1000.0f) / OUTPUT_SAMPLE_RATE.toFloat()

        stepAutomixZeroAlloc(blockDurationMs, startAudioLoop = false)

        renderDeckBlockZeroAlloc(deckA, frames)
        renderDeckBlockZeroAlloc(deckB, frames)

        val effectiveCurve = if (isAutomixing) activeAutomixCurve else crossfaderCurve
        computeCrossfaderGainsZeroAlloc(crossfader, effectiveCurve, cfGainsScratch)
        val targetGainA = cfGainsScratch[0]
        val targetGainB = cfGainsScratch[1]
        val targetLowGainA = cfGainsScratch[2]
        val targetLowGainB = cfGainsScratch[3]
        val targetMasterDuck = sanitizeFinite(duckGain, 1.0f).coerceIn(0.15f, 1.0f)

        if (!crossfaderSmoothInitialized) {
            smoothCfGainA = targetGainA
            smoothCfGainB = targetGainB
            smoothCfLowGainA = targetLowGainA
            smoothCfLowGainB = targetLowGainB
            smoothMasterDuck = targetMasterDuck
            crossfaderSmoothInitialized = true
        }

        var smGainA = smoothCfGainA
        var smGainB = smoothCfGainB
        var smLowGainA = smoothCfLowGainA
        var smLowGainB = smoothCfLowGainB
        var smDuck = smoothMasterDuck

        val aLowL = deckA.blockLowL
        val aLowR = deckA.blockLowR
        val aRestL = deckA.blockRestL
        val aRestR = deckA.blockRestR
        val bLowL = deckB.blockLowL
        val bLowR = deckB.blockLowR
        val bRestL = deckB.blockRestL
        val bRestR = deckB.blockRestR

        val ears = audioEars
        var peak = 0f
        var outIdx = 0
        for (i in 0 until frames) {
            smGainA += (targetGainA - smGainA) * GAIN_SMOOTH_COEFF
            smGainB += (targetGainB - smGainB) * GAIN_SMOOTH_COEFF
            smLowGainA += (targetLowGainA - smLowGainA) * GAIN_SMOOTH_COEFF
            smLowGainB += (targetLowGainB - smLowGainB) * GAIN_SMOOTH_COEFF
            smDuck += (targetMasterDuck - smDuck) * GAIN_SMOOTH_COEFF

            val deckAL = aLowL[i] * smLowGainA + aRestL[i] * smGainA
            val deckAR = aLowR[i] * smLowGainA + aRestR[i] * smGainA
            val deckBL = bLowL[i] * smLowGainB + bRestL[i] * smGainB
            val deckBR = bLowR[i] * smLowGainB + bRestR[i] * smGainB

            val rawL = (deckAL + deckBL) * smDuck
            val rawR = (deckAR + deckBR) * smDuck

            val limL = softClipSample(rawL)
            val limR = softClipSample(rawR)
            val absL = abs(limL)
            val absR = abs(limR)
            val framePeak = if (absL > absR) absL else absR
            if (framePeak > peak) peak = framePeak

            ears.pushFrameZeroAlloc(
                deckAMono = 0.5f * (deckAL + deckAR),
                deckBMono = 0.5f * (deckBL + deckBR),
                masterMono = 0.5f * (limL + limR),
                masterAbsPeak = framePeak
            )

            outInterleavedPcm[outIdx++] = (limL * 32767.0f).toInt().coerceIn(-32768, 32767).toShort()
            outInterleavedPcm[outIdx++] = (limR * 32767.0f).toInt().coerceIn(-32768, 32767).toShort()
        }
        smoothCfGainA = smGainA
        smoothCfGainB = smGainB
        smoothCfLowGainA = smLowGainA
        smoothCfLowGainB = smLowGainB
        smoothMasterDuck = smDuck
        masterPeakLevel = peak
    }

    private fun renderDeckBlockZeroAlloc(ch: DeckChannel, frames: Int) {
        val dstLowL = ch.blockLowL
        val dstLowR = ch.blockLowR
        val dstRestL = ch.blockRestL
        val dstRestR = ch.blockRestR

        synchronized(ch.ioLock) {
            val canPlay = ch.isLoaded && ch.isPlaying && ch.totalFrames > 1 &&
                (ch.testPcmArray != null || ch.pcmStream.isOpen)

            if (!canPlay) {
                var pFade = ch.pauseFadeRemaining
                if (pFade > 0) {
                    val invMicro = 1.0f / MICRO_FADE_FRAMES.toFloat()
                    var peakFade = 0f
                    for (i in 0 until frames) {
                        if (pFade > 0) {
                            val env = pFade.toFloat() * invMicro
                            val lLow = ch.dcTailLowL * env
                            val rLow = ch.dcTailLowR * env
                            val lRest = ch.dcTailRestL * env
                            val rRest = ch.dcTailRestR * env
                            dstLowL[i] = lLow
                            dstLowR[i] = rLow
                            dstRestL[i] = lRest
                            dstRestR[i] = rRest
                            val sp = max(abs(lLow + lRest), abs(rLow + rRest))
                            if (sp > peakFade) peakFade = sp
                            pFade--
                        } else {
                            dstLowL[i] = 0f
                            dstLowR[i] = 0f
                            dstRestL[i] = 0f
                            dstRestR[i] = 0f
                        }
                    }
                    ch.pauseFadeRemaining = pFade
                    ch.lastOutLowL = dstLowL[frames - 1]
                    ch.lastOutLowR = dstLowR[frames - 1]
                    ch.lastOutRestL = dstRestL[frames - 1]
                    ch.lastOutRestR = dstRestR[frames - 1]
                    ch.peakLevel = peakFade.coerceIn(0f, 1f)
                } else {
                    for (i in 0 until frames) {
                        dstLowL[i] = 0f
                        dstLowR[i] = 0f
                        dstRestL[i] = 0f
                        dstRestR[i] = 0f
                    }
                    ch.lastOutLowL = 0f
                    ch.lastOutLowR = 0f
                    ch.lastOutRestL = 0f
                    ch.lastOutRestR = 0f
                    ch.peakLevel = 0f
                }
                return
            }

            val total = ch.totalFrames
            val blockDtSec = frames.toFloat() / OUTPUT_SAMPLE_RATE.toFloat()
            val brakeFactor = stepVinylBrakeFactor(
                currentFactor = ch.brakeSpeedFactor,
                isBraking = ch.vinylBrakeActive,
                isPlaying = ch.isPlaying,
                dtSec = blockDtSec
            )
            ch.brakeSpeedFactor = brakeFactor
            val totalPitchPct = sanitizeFinite(ch.tempoPercent, 0f).coerceIn(-MAX_TEMPO_PERCENT, MAX_TEMPO_PERCENT) +
                sanitizeFinite(ch.pitchBendPercent, 0f).coerceIn(-MAX_PITCH_BEND_PERCENT, MAX_PITCH_BEND_PERCENT)
            val rate = ((1.0 + totalPitchPct / 100.0) * brakeFactor.toDouble()).coerceIn(0.0, 1.35)
            val loopActive = ch.activeLoopBeats > 0 && ch.loopEndFrame > ch.loopStartFrame + 256.0
            val loopStart = ch.loopStartFrame
            val loopEnd = ch.loopEndFrame
            val loopSpan = loopEnd - loopStart

            val stemMode = ch.controlMode == DeckControlMode.STEMS
            val useLockstepThreeStems = stemMode && ch.hasNeuralThreeStems && ch.stemFrames > 1
            val stemMaxFrames = ch.stemFrames
            val readyNeuralLimit = if (useLockstepThreeStems) {
                min(stemMaxFrames, ch.readyNeuralFrames.get())
            } else {
                0
            }
            val chunkMask = if (useLockstepThreeStems) ch.neuralChunkReadyFlags else null
            val chunkStep = if (useLockstepThreeStems) ch.neuralChunkStepFrames else 0

            val targetDrums = ch.effectiveStemGain(StemSlot.DRUMS)
            val targetHarm = ch.effectiveStemGain(StemSlot.HARMONICS)
            val targetVocals = ch.effectiveStemGain(StemSlot.VOCALS)
            val muteFxOn = ch.muteFxEchoEnabled

            val targetEqLow = sanitizeFinite(ch.eqLowGain, 1f).coerceIn(0f, MAX_STEM_GAIN)
            val targetEqMid = sanitizeFinite(ch.eqMidGain, 1f).coerceIn(0f, MAX_STEM_GAIN)
            val targetEqHigh = sanitizeFinite(ch.eqHighGain, 1f).coerceIn(0f, MAX_STEM_GAIN)
            val targetFilterPos = sanitizeFinite(ch.filterPosition, 0f).coerceIn(-1f, 1f)

            if (!ch.smoothParamsInitialized) {
                ch.smoothDrumsGain = targetDrums
                ch.smoothHarmonicsGain = targetHarm
                ch.smoothVocalsGain = targetVocals
                ch.smoothEqLowGain = targetEqLow
                ch.smoothEqMidGain = targetEqMid
                ch.smoothEqHighGain = targetEqHigh
                ch.smoothFilterPos = targetFilterPos
                ch.smoothFilterWet = if (abs(targetFilterPos) >= FILTER_DEADZONE) 1.0f else 0.0f
                ch.updateSweepFilterForPosition(targetFilterPos)
                ch.smoothParamsInitialized = true
            }

            val lowSplit = ch.lowSplitFilter
            val highSplit = ch.highSplitFilter
            val sweep = ch.sweepFilter
            val stft = ch.stftSeparator
            val echoL = ch.echoBufferL
            val echoR = ch.echoBufferR

            var pos = ch.playheadFrame
            val fEnv = ch.fastEnv
            val sEnv = ch.slowEnv
            var smD = ch.smoothDrumsGain
            var smH = ch.smoothHarmonicsGain
            var smV = ch.smoothVocalsGain
            var smEqL = ch.smoothEqLowGain
            var smEqM = ch.smoothEqMidGain
            var smEqH = ch.smoothEqHighGain
            var smFilterPos = ch.smoothFilterPos
            var smFilterWet = ch.smoothFilterWet
            var sweepActive = ch.updateSweepFilterForPosition(smFilterPos)
            var echoIdx = ch.echoWriteIdx
            var echoEnergy = ch.echoTailEnergy
            var swapFadeRem = ch.neuralSwapFadeRemaining
            var prevUsedNeural = ch.lastSampleUsedNeural
            var jumpFadeRem = ch.jumpFadeRemaining
            var startFadeRem = ch.playStartFadeRemaining
            var lastLowL = ch.lastOutLowL
            var lastLowR = ch.lastOutLowR
            var lastRestL = ch.lastOutRestL
            var lastRestR = ch.lastOutRestR
            var deckPeak = 0f
            val invMicroFade = 1.0f / MICRO_FADE_FRAMES.toFloat()

            for (i in 0 until frames) {
                if (loopActive && pos >= loopEnd) {
                    // 5 ms crossfade across loop wrap boundary to prevent DC pop
                    ch.dcTailLowL = lastLowL
                    ch.dcTailLowR = lastLowR
                    ch.dcTailRestL = lastRestL
                    ch.dcTailRestR = lastRestR
                    jumpFadeRem = MICRO_FADE_FRAMES
                    pos = loopStart + ((pos - loopStart) % loopSpan)
                }
                if (pos >= total - 1) {
                    ch.isPlaying = false
                    for (rem in i until frames) {
                        dstLowL[rem] = 0f
                        dstLowR[rem] = 0f
                        dstRestL[rem] = 0f
                        dstRestR[rem] = 0f
                    }
                    lastLowL = 0f
                    lastLowR = 0f
                    lastRestL = 0f
                    lastRestR = 0f
                    break
                }

                val i0 = pos.toInt()
                val frac = (pos - i0).toFloat()
                pos += rate

                var sampleNeuralLimit = 0
                if (useLockstepThreeStems) {
                    if (i0 < readyNeuralLimit) {
                        sampleNeuralLimit = readyNeuralLimit
                    } else if (chunkMask != null && chunkStep > 0) {
                        val cIdx = i0 / chunkStep
                        if (cIdx >= 0 && cIdx < chunkMask.size && chunkMask[cIdx]) {
                            sampleNeuralLimit = min(stemMaxFrames, (cIdx + 1) * chunkStep)
                        }
                    }
                }
                val useNeuralForSample = sampleNeuralLimit > 0
                if (useNeuralForSample != prevUsedNeural) {
                    if (!useNeuralForSample) {
                        stft.reset()
                    } else if (i0 > 0) {
                        swapFadeRem = NEURAL_SWAP_FADE_FRAMES
                    }
                    prevUsedNeural = useNeuralForSample
                }

                var outLowL: Float
                var outLowR: Float
                var outRestL: Float
                var outRestR: Float

                if (useNeuralForSample) {
                    // Neural AI 3-Stem Lockstep Streaming (0-byte heap allocation)
                    val prevD = smD
                    val prevH = smH
                    val prevV = smV
                    smD += (targetDrums - smD) * GAIN_SMOOTH_COEFF
                    smH += (targetHarm - smH) * GAIN_SMOOTH_COEFF
                    smV += (targetVocals - smV) * GAIN_SMOOTH_COEFF

                    val stemIdx = if (i0 < sampleNeuralLimit) i0 else sampleNeuralLimit - 1
                    val vocL = ch.readInterpolatedStemL(StemSlot.VOCALS, stemIdx, frac, sampleNeuralLimit)
                    val vocR = ch.readInterpolatedStemR(StemSlot.VOCALS, stemIdx, frac, sampleNeuralLimit)
                    val drmL = ch.readInterpolatedStemL(StemSlot.DRUMS, stemIdx, frac, sampleNeuralLimit)
                    val drmR = ch.readInterpolatedStemR(StemSlot.DRUMS, stemIdx, frac, sampleNeuralLimit)
                    val hrmL = ch.readInterpolatedStemL(StemSlot.HARMONICS, stemIdx, frac, sampleNeuralLimit)
                    val hrmR = ch.readInterpolatedStemR(StemSlot.HARMONICS, stemIdx, frac, sampleNeuralLimit)

                    var stemOutL = drmL * smD + hrmL * smH + vocL * smV
                    var stemOutR = drmR * smD + hrmR * smH + vocR * smV

                    if (swapFadeRem > 0) {
                        val blend = 1.0f - (swapFadeRem.toFloat() / NEURAL_SWAP_FADE_FRAMES.toFloat())
                        val invBlend = 1.0f - blend
                        val base0L = ch.readSampleL(i0)
                        val base1L = ch.readSampleL(i0 + 1)
                        val base0R = ch.readSampleR(i0)
                        val base1R = ch.readSampleR(i0 + 1)
                        val fullL = base0L + (base1L - base0L) * frac
                        val fullR = base0R + (base1R - base0R) * frac
                        stemOutL = fullL * invBlend + stemOutL * blend
                        stemOutR = fullR * invBlend + stemOutR * blend
                        swapFadeRem--
                    }

                    smEqL += (targetEqLow - smEqL) * GAIN_SMOOTH_COEFF
                    smEqM += (targetEqMid - smEqM) * GAIN_SMOOTH_COEFF
                    smEqH += (targetEqHigh - smEqH) * GAIN_SMOOTH_COEFF

                    val lowL = lowSplit.processLeft(stemOutL)
                    val lowR = lowSplit.processRight(stemOutR)
                    val highL = highSplit.processLeft(stemOutL)
                    val highR = highSplit.processRight(stemOutR)
                    val midL = stemOutL - lowL - highL
                    val midR = stemOutR - lowR - highR

                    outLowL = lowL * smEqL
                    outLowR = lowR * smEqL
                    outRestL = midL * smEqM + highL * smEqH
                    outRestR = midR * smEqM + highR * smEqH

                    if (muteFxOn) {
                        val dropD = (prevD - targetDrums).coerceIn(0f, 0.6f)
                        val dropH = (prevH - targetHarm).coerceIn(0f, 0.6f)
                        val dropV = (prevV - targetVocals).coerceIn(0f, 0.6f)
                        val muteSendL = drmL * dropD + hrmL * dropH + vocL * dropV
                        val muteSendR = drmR * dropD + hrmR * dropH + vocR * dropV
                        val delayedL = echoL[echoIdx]
                        val delayedR = echoR[echoIdx]
                        val nextEchoL = muteSendL + delayedL * MUTE_FX_FEEDBACK
                        val nextEchoR = muteSendR + delayedR * MUTE_FX_FEEDBACK
                        echoL[echoIdx] = if (abs(nextEchoL) < 1e-6f) 0f else nextEchoL
                        echoR[echoIdx] = if (abs(nextEchoR) < 1e-6f) 0f else nextEchoR
                        echoIdx++
                        if (echoIdx >= ECHO_DELAY_FRAMES) echoIdx = 0
                        if (abs(delayedL) > 1e-5f || abs(delayedR) > 1e-5f) {
                            outRestL += delayedL * 0.48f
                            outRestR += delayedR * 0.48f
                            echoEnergy = max(echoEnergy * 0.999f, abs(delayedL) + abs(delayedR))
                        } else {
                            echoEnergy *= 0.995f
                        }
                    }
                } else {
                    val s0L = ch.readSampleL(i0)
                    val s1L = ch.readSampleL(i0 + 1)
                    val s0R = ch.readSampleR(i0)
                    val s1R = ch.readSampleR(i0 + 1)

                    // Smooth 4-point cubic Hermite interpolation when interior frames are available
                    val inL: Float
                    val inR: Float
                    if (i0 > 0 && i0 + 2 < total) {
                        val sm1L = ch.readSampleL(i0 - 1)
                        val s2L = ch.readSampleL(i0 + 2)
                        val sm1R = ch.readSampleR(i0 - 1)
                        val s2R = ch.readSampleR(i0 + 2)
                        inL = cubicHermite(sm1L, s0L, s1L, s2L, frac)
                        inR = cubicHermite(sm1R, s0R, s1R, s2R, frac)
                    } else {
                        inL = s0L + (s1L - s0L) * frac
                        inR = s0R + (s1R - s0R) * frac
                    }

                    if (stemMode) {
                        // Built-in STFT Fallback (used offline before Neural AI model is downloaded)
                        val prevD = smD
                        val prevH = smH
                        val prevV = smV
                        smD += (targetDrums - smD) * GAIN_SMOOTH_COEFF
                        smH += (targetHarm - smH) * GAIN_SMOOTH_COEFF
                        smV += (targetVocals - smV) * GAIN_SMOOTH_COEFF

                        val dropD = (prevD - targetDrums).coerceAtLeast(0f)
                        val dropH = (prevH - targetHarm).coerceAtLeast(0f)
                        val dropV = (prevV - targetVocals).coerceAtLeast(0f)

                        stft.processSampleZeroAlloc(
                            inL = inL,
                            inR = inR,
                            gainDrums = smD,
                            gainHarmonics = smH,
                            gainVocals = smV,
                            muteFxEnabled = muteFxOn,
                            dropDrums = dropD,
                            dropHarmonics = dropH,
                            dropVocals = dropV
                        )
                        val stemOutL = stft.outSampleL
                        val stemOutR = stft.outSampleR

                        // Split STFT stem mix at 240 Hz / 2.8 kHz for Bass-Swap & live 3-band EQ smoothing (0-alloc)
                        smEqL += (targetEqLow - smEqL) * GAIN_SMOOTH_COEFF
                        smEqM += (targetEqMid - smEqM) * GAIN_SMOOTH_COEFF
                        smEqH += (targetEqHigh - smEqH) * GAIN_SMOOTH_COEFF

                        val lowL = lowSplit.processLeft(stemOutL)
                        val lowR = lowSplit.processRight(stemOutR)
                        val highL = highSplit.processLeft(stemOutL)
                        val highR = highSplit.processRight(stemOutR)
                        val midL = stemOutL - lowL - highL
                        val midR = stemOutR - lowR - highR

                        outLowL = lowL * smEqL
                        outLowR = lowR * smEqL
                        outRestL = midL * smEqM + highL * smEqH
                        outRestR = midR * smEqM + highR * smEqH

                        if (muteFxOn) {
                            val muteSendL = stft.outEchoSampleL
                            val muteSendR = stft.outEchoSampleR
                            val delayedL = echoL[echoIdx]
                            val delayedR = echoR[echoIdx]
                            val nextEchoL = muteSendL + delayedL * MUTE_FX_FEEDBACK
                            val nextEchoR = muteSendR + delayedR * MUTE_FX_FEEDBACK
                            echoL[echoIdx] = if (abs(nextEchoL) < 1e-6f) 0f else nextEchoL
                            echoR[echoIdx] = if (abs(nextEchoR) < 1e-6f) 0f else nextEchoR
                            echoIdx++
                            if (echoIdx >= ECHO_DELAY_FRAMES) echoIdx = 0
                            if (abs(delayedL) > 1e-5f || abs(delayedR) > 1e-5f) {
                                outRestL += delayedL * 0.48f
                                outRestR += delayedR * 0.48f
                                echoEnergy = max(echoEnergy * 0.999f, abs(delayedL) + abs(delayedR))
                            } else {
                                echoEnergy *= 0.995f
                            }
                        }
                    } else {
                        // Classic 3-Band DJ EQ mode (Low / Mid / High kill & boost with per-sample smoothing)
                        smEqL += (targetEqLow - smEqL) * GAIN_SMOOTH_COEFF
                        smEqM += (targetEqMid - smEqM) * GAIN_SMOOTH_COEFF
                        smEqH += (targetEqHigh - smEqH) * GAIN_SMOOTH_COEFF

                        val lowL = lowSplit.processLeft(inL)
                        val lowR = lowSplit.processRight(inR)
                        val highL = highSplit.processLeft(inL)
                        val highR = highSplit.processRight(inR)
                        val midL = inL - lowL - highL
                        val midR = inR - lowR - highR

                        outLowL = lowL * smEqL
                        outLowR = lowR * smEqL
                        outRestL = midL * smEqM + highL * smEqH
                        outRestR = midR * smEqM + highR * smEqH
                    }
                }

                // Per-sample smoothed resonant LPF/HPF filter sweep (coefficients updated every 16 samples)
                smFilterPos += (targetFilterPos - smFilterPos) * GAIN_SMOOTH_COEFF
                val targetWet = if (abs(smFilterPos) >= FILTER_DEADZONE) 1.0f else 0.0f
                smFilterWet += (targetWet - smFilterWet) * FILTER_WET_SMOOTH_COEFF
                if ((i and 15) == 0) {
                    ch.smoothFilterWet = smFilterWet
                    sweepActive = ch.updateSweepFilterForPosition(smFilterPos)
                }

                if (sweepActive || smFilterWet > 1e-4f) {
                    val combinedL = outLowL + outRestL
                    val combinedR = outLowR + outRestR
                    val filtL = sweep.processLeft(combinedL)
                    val filtR = sweep.processRight(combinedR)
                    val lowShare = 0.50f - 0.35f * (smFilterPos / 0.15f).coerceIn(0f, 1f)
                    val wetLowL = filtL * lowShare
                    val wetLowR = filtR * lowShare
                    val wetRestL = filtL * (1f - lowShare)
                    val wetRestR = filtR * (1f - lowShare)
                    val dry = 1.0f - smFilterWet
                    outLowL = outLowL * dry + wetLowL * smFilterWet
                    outLowR = outLowR * dry + wetLowR * smFilterWet
                    outRestL = outRestL * dry + wetRestL * smFilterWet
                    outRestR = outRestR * dry + wetRestR * smFilterWet
                }

                // 5 ms click-free crossfade on seek / scrub / hot-cue / loop wrap
                if (jumpFadeRem > 0) {
                    val fadeIn = 1.0f - (jumpFadeRem.toFloat() * invMicroFade)
                    val fadeOut = 1.0f - fadeIn
                    outLowL = ch.dcTailLowL * fadeOut + outLowL * fadeIn
                    outLowR = ch.dcTailLowR * fadeOut + outLowR * fadeIn
                    outRestL = ch.dcTailRestL * fadeOut + outRestL * fadeIn
                    outRestR = ch.dcTailRestR * fadeOut + outRestR * fadeIn
                    jumpFadeRem--
                }

                // 5 ms micro-fade-in on transport play start
                if (startFadeRem > 0) {
                    val env = 1.0f - (startFadeRem.toFloat() * invMicroFade)
                    outLowL *= env
                    outLowR *= env
                    outRestL *= env
                    outRestR *= env
                    startFadeRem--
                }

                dstLowL[i] = outLowL
                dstLowR[i] = outLowR
                dstRestL[i] = outRestL
                dstRestR[i] = outRestR
                lastLowL = outLowL
                lastLowR = outLowR
                lastRestL = outRestL
                lastRestR = outRestR

                val samplePeak = max(abs(outLowL + outRestL), abs(outLowR + outRestR))
                if (samplePeak > deckPeak) deckPeak = samplePeak
            }

            ch.playheadFrame = pos
            ch.fastEnv = fEnv
            ch.slowEnv = sEnv
            ch.smoothDrumsGain = smD
            ch.smoothHarmonicsGain = smH
            ch.smoothVocalsGain = smV
            ch.smoothEqLowGain = smEqL
            ch.smoothEqMidGain = smEqM
            ch.smoothEqHighGain = smEqH
            ch.smoothFilterPos = smFilterPos
            ch.smoothFilterWet = smFilterWet
            ch.echoWriteIdx = echoIdx
            ch.echoTailEnergy = echoEnergy
            ch.neuralSwapFadeRemaining = swapFadeRem
            ch.lastSampleUsedNeural = prevUsedNeural
            ch.jumpFadeRemaining = jumpFadeRem
            ch.playStartFadeRemaining = startFadeRem
            ch.lastOutLowL = lastLowL
            ch.lastOutLowR = lastLowR
            ch.lastOutRestL = lastRestL
            ch.lastOutRestR = lastRestR
            ch.peakLevel = deckPeak.coerceIn(0f, 1f)
        }
    }

    // --- AudioTrack Playback Thread Management ---

    private fun ensureAudioPlaybackLoopStarted() {
        synchronized(trackLock) {
            val existingTrack = audioTrack
            if (isThreadRunning.get() && existingTrack != null) {
                if (isAudioTrackPaused) {
                    runCatching { existingTrack.play() }
                    isAudioTrackPaused = false
                }
                signalPlaybackThread()
                return
            }

            val minBuf = AudioTrack.getMinBufferSize(
                OUTPUT_SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(BLOCK_FRAMES * 4)
            // ~100 ms stereo 16-bit headroom (or 4x minBufferSize) to eliminate AudioTrack underruns
            val bufferBytes = max(minBuf * 4, (OUTPUT_SAMPLE_RATE * 4) / 10)

            val track = runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(OUTPUT_SAMPLE_RATE)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build()
                    )
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(bufferBytes)
                    .build()
            }.getOrNull() ?: return

            audioTrack = track
            val sessionId = runCatching { track.audioSessionId }.getOrDefault(0)
            activeAudioSessionId = sessionId
            if (sessionId > 0) {
                onAudioSessionChanged?.invoke(sessionId)
            }

            runCatching { track.play() }
            isAudioTrackPaused = false
            isThreadRunning.set(true)
            audioThread = Thread({
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
                while (isThreadRunning.get()) {
                    if (!deckA.isPlaying && !deckB.isPlaying) {
                        // Drain 5 ms pause micro-fade block before pausing AudioTrack so pause never pops
                        if (deckA.pauseFadeRemaining > 0 || deckB.pauseFadeRemaining > 0) {
                            mixBlockZeroAlloc(outputPcmBlock, BLOCK_FRAMES)
                            runCatching {
                                track.write(outputPcmBlock, 0, BLOCK_FRAMES * 2, AudioTrack.WRITE_BLOCKING)
                            }
                        }
                        pauseAudioTrackLocked(track)
                        playbackLock.lock()
                        try {
                            while (isThreadRunning.get() && !deckA.isPlaying && !deckB.isPlaying) {
                                playbackCondition.await()
                            }
                        } catch (_: InterruptedException) {
                            if (!isThreadRunning.get()) break
                        } finally {
                            playbackLock.unlock()
                        }
                        if (!isThreadRunning.get()) break
                        synchronized(trackLock) {
                            if (audioTrack === track && isAudioTrackPaused && (deckA.isPlaying || deckB.isPlaying)) {
                                runCatching { track.play() }
                                isAudioTrackPaused = false
                            }
                        }
                        continue
                    }

                    mixBlockZeroAlloc(outputPcmBlock, BLOCK_FRAMES)
                    val written = runCatching {
                        track.write(outputPcmBlock, 0, BLOCK_FRAMES * 2, AudioTrack.WRITE_BLOCKING)
                    }.getOrDefault(-1)
                    if (written < 0) {
                        if (!isThreadRunning.get()) break
                        if (deckA.isPlaying || deckB.isPlaying) break
                    }
                }
                isThreadRunning.set(false)
                synchronized(trackLock) {
                    if (audioTrack === track) {
                        releaseAudioTrackLocked()
                    }
                }
            }, "StudioEq-SongMixerBeta").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun pauseAndParkAudioLoop() {
        val hasPendingPauseFade = deckA.pauseFadeRemaining > 0 || deckB.pauseFadeRemaining > 0
        if (hasPendingPauseFade && isThreadRunning.get()) {
            // Let the audio thread render & write the 5 ms pause micro-fade block before pausing/flushing AudioTrack.
            signalPlaybackThread()
            return
        }
        synchronized(trackLock) {
            val track = audioTrack ?: return
            pauseAudioTrackLocked(track)
        }
        signalPlaybackThread()
    }

    private fun pauseAudioTrackLocked(track: AudioTrack) {
        synchronized(trackLock) {
            if (audioTrack === track && !isAudioTrackPaused) {
                runCatching { track.pause() }
                runCatching { track.flush() }
                isAudioTrackPaused = true
                masterPeakLevel = 0f
            }
        }
    }

    private fun signalPlaybackThread() {
        playbackLock.lock()
        try {
            playbackCondition.signalAll()
        } finally {
            playbackLock.unlock()
        }
    }

    private fun stopAudioPlaybackLoop() {
        isThreadRunning.set(false)
        signalPlaybackThread()
        val threadToJoin = synchronized(trackLock) {
            val t = audioThread
            audioThread = null
            releaseAudioTrackLocked()
            t
        }
        if (threadToJoin != null && threadToJoin !== Thread.currentThread()) {
            threadToJoin.interrupt()
            runCatching { threadToJoin.join(350L) }
        }
    }

    private fun releaseAudioTrackLocked() {
        val track = audioTrack ?: return
        audioTrack = null
        isAudioTrackPaused = true
        runCatching { track.pause() }
        runCatching { track.flush() }
        runCatching { track.release() }
        if (activeAudioSessionId != 0) {
            activeAudioSessionId = 0
            onAudioSessionChanged?.invoke(0)
        }
        masterPeakLevel = 0f
    }

    internal fun hasAnyOpenPcmStreamsForTest(): Boolean =
        deckA.pcmStream.isOpen ||
            deckA.stemVocStream.isOpen ||
            deckA.stemDrmStream.isOpen ||
            deckA.stemHrmStream.isOpen ||
            deckB.pcmStream.isOpen ||
            deckB.stemVocStream.isOpen ||
            deckB.stemDrmStream.isOpen ||
            deckB.stemHrmStream.isOpen

    /**
     * Releases idle resources under memory pressure without interrupting active playback.
     */
    fun onMemoryPressure(isPlayingAllowed: Boolean) {
        if (!deckA.isPlaying && !deckB.isPlaying) {
            stopAudioPlaybackLoop()
            if (!isPlayingAllowed) {
                deckA.releaseBacking(deleteFile = true)
                deckB.releaseBacking(deleteFile = true)
                cleanupStaleTempAudioCacheFiles()
            }
        }
    }

    /**
     * Releases all `AudioTrack`, threads, mapped buffers, and temporary PCM/audio cache files cleanly.
     */
    fun release() {
        isReleased = true
        deckA.isPlaying = false
        deckB.isPlaying = false
        isAutomixing = false
        automixTargetDeck = null
        stopAudioPlaybackLoop()
        deckA.releaseBacking(deleteFile = true)
        deckB.releaseBacking(deleteFile = true)
        cleanupStaleTempAudioCacheFiles(extraCacheRoot = null)
    }

    /**
     * Complete memory & cache wipe triggered when exiting Song Mixer (Beta):
     * - Stops and releases `AudioTrack`, render thread, and both decks.
     * - Unmaps and deletes all decoded deck PCM and 3-stem PCM files (`deck_a_*.pcm`,
     *   `deck_b_*.pcm`, `mixer_deck_*`, `mixer_*.pcm`) from [cacheDir] and [extraCacheRoot].
     * - Resets crossfader, automix, peak meters, and status state back to neutral.
     */
    fun releaseAndWipeAllMemory(extraCacheRoot: File? = null) {
        isReleased = true
        deckA.isPlaying = false
        deckB.isPlaying = false
        automixEnabled = false
        isAutomixing = false
        automixTargetDeck = null
        automixProgress = 0.0f
        automixElapsedMs = 0.0f
        crossfader = 0.0f
        crossfaderSmoothInitialized = false
        masterPeakLevel = 0.0f
        duckGain = 1.0f
        statusMessage = null
        audioEars.reset()
        stopAudioPlaybackLoop()
        deckA.releaseBacking(deleteFile = true)
        deckB.releaseBacking(deleteFile = true)
        cleanupStaleTempAudioCacheFiles(extraCacheRoot = extraCacheRoot)
    }

    private fun cleanupStaleTempAudioCacheFiles(extraCacheRoot: File? = null) {
        NeuralStemSeparator.wipeAllMixerTempCacheFiles(cacheDir?.parentFile ?: cacheDir)
        if (extraCacheRoot != null) {
            NeuralStemSeparator.wipeAllMixerTempCacheFiles(extraCacheRoot)
        }
    }

    companion object {
        const val OUTPUT_SAMPLE_RATE = 48_000
        const val BLOCK_FRAMES = 512
        const val EARS_WINDOW_FRAMES = 2_400 // 50 ms acoustic analysis window at 48 kHz
        const val MAX_TRACK_SECONDS = 480 // 8-minute cap per deck to respect Android 17 App Memory Limits
        const val MAX_STEM_GAIN = 1.5f
        const val MAX_TEMPO_PERCENT = 16.0f
        const val MAX_PITCH_BEND_PERCENT = 8.0f
        const val DISC_BASE_DEG_PER_SEC = 200.0f // 33.333 RPM = 200 deg/sec
        const val VINYL_BRAKE_RAMP_SEC = 0.22f
        const val FILTER_DEADZONE = 0.02f
        const val CROSSOVER_LOW_HZ = 200.0f
        const val CROSSOVER_HIGH_HZ = 3400.0f
        const val ECHO_DELAY_FRAMES = 12_000 // 250 ms at 48 kHz
        const val MUTE_FX_FEEDBACK = 0.42f
        const val GAIN_SMOOTH_COEFF = 0.0015f // ~13.9 ms one-pole smoother at 48 kHz
        const val FILTER_WET_SMOOTH_COEFF = 0.0035f // ~6 ms filter bypass crossfade at 48 kHz
        const val MICRO_FADE_FRAMES = 240 // 5.0 ms anti-pop micro-fade at 48 kHz
        const val NEURAL_SWAP_FADE_FRAMES = 256
        const val ONSET_ENV_HZ = 100
        const val AUTOMIX_OUTRO_TRIGGER_MS = 12_000L
        const val AUTOMIX_DURATION_MS = 8_000.0f
        const val AUTOMIX_CUT_DURATION_MS = 100.0f
        const val SILENCE_THRESHOLD = 0.015f
        private const val INV_SHORT_MAX = 1.0f / 32768.0f

        /**
         * Scans interleaved 16-bit stereo PCM for the first frame whose amplitude exceeds [SILENCE_THRESHOLD].
         * Zero heap allocation.
         */
        fun findFirstAudibleFrame(interleavedStereo: ShortArray): Int {
            val totalFrames = interleavedStereo.size / 2
            var i = 0
            while (i < totalFrames) {
                val base = i * 2
                val l = abs(interleavedStereo[base].toInt()) * INV_SHORT_MAX
                val r = abs(interleavedStereo[base + 1].toInt()) * INV_SHORT_MAX
                if (l > SILENCE_THRESHOLD || r > SILENCE_THRESHOLD) {
                    return i
                }
                i++
            }
            return 0
        }

        /**
         * Downsamples per-second streaming decode peaks into a capped `<= 96`-bar preview array.
         */
        fun downsampleCappedWaveformBars(secPeaks: FloatArray, secCount: Int): FloatArray {
            if (secCount <= 0) return DeckUiState.EMPTY_WAVEFORM
            val barCount = secCount.coerceIn(1, DeckUiState.MAX_WAVEFORM_BARS)
            val bars = FloatArray(barCount)
            var globalMax = 0f
            for (b in 0 until barCount) {
                val start = (b * secCount) / barCount
                val end = (((b + 1) * secCount) / barCount).coerceAtLeast(start + 1).coerceAtMost(secCount)
                var peak = 0f
                for (i in start until end) {
                    val v = sanitizeFinite(secPeaks[i], 0f)
                    if (v > peak) peak = v
                }
                bars[b] = peak
                if (peak > globalMax) globalMax = peak
            }
            if (globalMax > 1e-4f) {
                val inv = 1f / globalMax
                for (b in 0 until barCount) {
                    bars[b] = (bars[b] * inv).coerceIn(0f, 1f)
                }
            }
            return bars
        }

        /**
         * Advances normalized vinyl-brake speed factor `[0.0, 1.0]` smoothly over [dtSec] seconds.
         */
        fun stepVinylBrakeFactor(
            currentFactor: Float,
            isBraking: Boolean,
            isPlaying: Boolean,
            dtSec: Float
        ): Float {
            val cur = sanitizeFinite(currentFactor, 1f).coerceIn(0f, 1f)
            val dt = sanitizeFinite(dtSec, 0f).coerceIn(0f, 0.25f)
            val target = if (isPlaying && !isBraking) 1.0f else 0.0f
            val step = (dt / VINYL_BRAKE_RAMP_SEC).coerceIn(0f, 1f)
            return if (cur < target) {
                (cur + step).coerceAtMost(target)
            } else {
                (cur - step).coerceAtLeast(target)
            }
        }

        /**
         * Computes turntable disc angular velocity in degrees/sec for 33.3 RPM scaled by
         * tempo (`±16%`), pitch-bend (`±8%`), and vinyl-brake factor `[0..1]`.
         */
        fun computeDiscAngularVelocityDegPerSec(
            tempoPercent: Float,
            pitchBendPercent: Float = 0f,
            brakeFactor: Float = 1f
        ): Float {
            val safeTempo = sanitizeFinite(tempoPercent, 0f).coerceIn(-MAX_TEMPO_PERCENT, MAX_TEMPO_PERCENT)
            val safeBend = sanitizeFinite(pitchBendPercent, 0f).coerceIn(-MAX_PITCH_BEND_PERCENT, MAX_PITCH_BEND_PERCENT)
            val safeBrake = sanitizeFinite(brakeFactor, 0f).coerceIn(0f, 1f)
            val speedRatio = (1.0f + (safeTempo + safeBend) / 100.0f).coerceIn(0.76f, 1.24f)
            return (DISC_BASE_DEG_PER_SEC * speedRatio * safeBrake).coerceIn(0f, DISC_BASE_DEG_PER_SEC * 1.25f)
        }

        fun sanitizeFinite(value: Float, fallback: Float): Float =
            if (value.isFinite()) value else fallback

        fun softClipSample(x: Float): Float {
            if (!x.isFinite()) return 0f
            val ax = abs(x)
            if (ax <= 0.85f) return x
            val excess = ax - 0.85f
            val shaped = 0.85f + (excess / (1.0f + excess * 6.5f)) * 0.14f
            val clamped = shaped.coerceAtMost(0.99f)
            return if (x >= 0f) clamped else -clamped
        }

        private fun cubicHermite(ym1: Float, y0: Float, y1: Float, y2: Float, t: Float): Float {
            val c0 = y0
            val c1 = 0.5f * (y1 - ym1)
            val c2 = ym1 - 2.5f * y0 + 2.0f * y1 - 0.5f * y2
            val c3 = 0.5f * (y2 - ym1) + 1.5f * (y0 - y1)
            return ((c3 * t + c2) * t + c1) * t + c0
        }

        /**
         * Computes crossfader gains `[gainA, gainB, lowGainA, lowGainB]` into [out4] with 0 allocations.
         */
        fun computeCrossfaderGainsZeroAlloc(
            crossfader: Float,
            curve: CrossfaderCurve,
            out4: FloatArray
        ) {
            val cf = sanitizeFinite(crossfader, 0f).coerceIn(-1f, 1f)
            val t = (cf + 1.0f) * 0.5f // 0.0 = full A, 1.0 = full B
            when (curve) {
                CrossfaderCurve.CONSTANT_POWER -> {
                    val angle = t.toDouble() * (PI * 0.5)
                    val gA = cos(angle).toFloat().coerceIn(0f, 1f)
                    val gB = sin(angle).toFloat().coerceIn(0f, 1f)
                    out4[0] = gA
                    out4[1] = gB
                    out4[2] = gA
                    out4[3] = gB
                }
                CrossfaderCurve.FAST_CUT -> {
                    // Full gain across center with sharp DJ scratch cut at extreme ends (< 0.12 / > 0.88)
                    val gA = when {
                        t <= 0.88f -> 1.0f
                        t >= 0.94f -> 0.0f
                        else -> ((0.94f - t) / 0.06f).coerceIn(0f, 1f)
                    }
                    val gB = when {
                        t >= 0.12f -> 1.0f
                        t <= 0.06f -> 0.0f
                        else -> ((t - 0.06f) / 0.06f).coerceIn(0f, 1f)
                    }
                    out4[0] = gA
                    out4[1] = gB
                    out4[2] = gA
                    out4[3] = gB
                }
                CrossfaderCurve.BASS_SWAP -> {
                    // Mid/High: constant power across full travel
                    val angle = t.toDouble() * (PI * 0.5)
                    val midA = cos(angle).toFloat().coerceIn(0f, 1f)
                    val midB = sin(angle).toFloat().coerceIn(0f, 1f)
                    // Low-end (< 200 Hz): crisp zero-clash swap across center 0.45..0.55
                    val lowA = when {
                        t <= 0.45f -> 1.0f
                        t >= 0.50f -> 0.0f
                        else -> {
                            val u = (t - 0.45f) / 0.05f
                            (1.0f - (u * u * (3f - 2f * u))).coerceIn(0f, 1f)
                        }
                    }
                    val lowB = when {
                        t <= 0.50f -> 0.0f
                        t >= 0.55f -> 1.0f
                        else -> {
                            val u = (t - 0.50f) / 0.05f
                            (u * u * (3f - 2f * u)).coerceIn(0f, 1f)
                        }
                    }
                    out4[0] = midA
                    out4[1] = midB
                    out4[2] = lowA
                    out4[3] = lowB
                }
            }
        }

        /**
         * Computes the tempo percent adjustment (`-16%..+16%`) to match [targetBaseBpm] to [masterEffectiveBpm],
         * folding half-time or double-time tempos when closer to 1.0x.
         */
        fun computeSyncTempoPercent(targetBaseBpm: Float, masterEffectiveBpm: Float): Float {
            val base = sanitizeFinite(targetBaseBpm, 120f).coerceIn(50f, 220f)
            val master = sanitizeFinite(masterEffectiveBpm, 120f).coerceIn(50f, 220f)
            val rDirect = master / base
            val rHalf = (master * 0.5f) / base
            val rDouble = (master * 2.0f) / base
            var best = rDirect
            if (abs(rHalf - 1.0f) < abs(best - 1.0f)) best = rHalf
            if (abs(rDouble - 1.0f) < abs(best - 1.0f)) best = rDouble
            return ((best - 1.0f) * 100.0f).coerceIn(-MAX_TEMPO_PERCENT, MAX_TEMPO_PERCENT)
        }

        /**
         * Local onset-based BPM estimator using lag autocorrelation across 70..175 BPM.
         */
        fun estimateBpmFromOnsetEnvelope(energy: FloatArray, count: Int): Float {
            if (count < 250) return 120.0f
            val onset = FloatArray(count)
            var mean = 0f
            for (i in 1 until count) {
                val diff = energy[i] - energy[i - 1]
                if (diff > 0f) {
                    onset[i] = diff
                    mean += diff
                }
            }
            if (mean <= 1e-5f) return 120.0f
            mean /= count

            val minLag = (ONSET_ENV_HZ * 60.0 / 175.0).roundToInt().coerceAtLeast(25)
            val maxLag = (ONSET_ENV_HZ * 60.0 / 70.0).roundToInt().coerceAtMost(count / 2)
            if (maxLag <= minLag) return 120.0f

            var bestLag = (ONSET_ENV_HZ * 60.0 / 120.0).roundToInt()
            var bestScore = -1.0
            for (lag in minLag..maxLag) {
                var corr = 0.0
                val n = count - lag
                for (i in 0 until n) {
                    val a = onset[i] - mean
                    val b = onset[i + lag] - mean
                    corr += (a * b).toDouble()
                }
                corr /= n.toDouble()
                // Gentle perceptual tempo prior centered around 120 BPM (avoids sub-harmonic bias)
                val bpmCandidate = (ONSET_ENV_HZ * 60.0) / lag.toDouble()
                val prior = exp(-0.5 * ((ln(bpmCandidate / 120.0) / 0.42).pow(2.0)))
                val score = corr * (0.75 + 0.25 * prior)
                if (score > bestScore) {
                    bestScore = score
                    bestLag = lag
                }
            }
            val estimated = ((ONSET_ENV_HZ * 60.0) / bestLag.toDouble()).toFloat()
            return if (estimated.isFinite()) estimated.coerceIn(70f, 175f) else 120.0f
        }

        fun estimateBpmFromStereoPcm(interleavedStereo: ShortArray, sampleRate: Int = OUTPUT_SAMPLE_RATE): Float {
            val totalFrames = interleavedStereo.size / 2
            val hop = (sampleRate / ONSET_ENV_HZ).coerceAtLeast(1)
            val envCount = (totalFrames / hop).coerceAtMost(9000)
            if (envCount < 250) return 120.0f
            val env = FloatArray(envCount)
            for (e in 0 until envCount) {
                var sumSq = 0f
                val startFrame = e * hop
                for (k in 0 until hop) {
                    val idx = (startFrame + k) shl 1
                    val mono = 0.5f * (interleavedStereo[idx] + interleavedStereo[idx + 1]) * INV_SHORT_MAX
                    sumSq += mono * mono
                }
                env[e] = sqrt(sumSq / hop)
            }
            return estimateBpmFromOnsetEnvelope(env, envCount)
        }
    }
}
