package ai.antigem.data.andee.voice

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Phase 3: Lightweight on-device DSP for custom wake word matching.
 * - 16 kHz mono PCM framing (25 ms frame / 10 ms hop)
 * - Hamming window + radix-2 FFT
 * - 26-band Mel filterbank -> 13 MFCC coefficients (DCT-II)
 * - Sakoe-Chiba banded DTW distance matcher
 */
object MfccDtw {
    const val SAMPLE_RATE = 16_000
    private const val FRAME_LEN = 400 // 25 ms
    private const val HOP_LEN = 160   // 10 ms
    private const val FFT_SIZE = 512
    private const val NUM_MEL = 26
    const val NUM_MFCC = 13

    private val hamming = FloatArray(FRAME_LEN) { i ->
        (0.54 - 0.46 * cos(2.0 * PI * i / (FRAME_LEN - 1))).toFloat()
    }

    private val melFilters: Array<FloatArray> by lazy { buildMelFilterbank() }

    private fun hzToMel(hz: Double): Double = 2595.0 * log10(1.0 + hz / 700.0)
    private fun melToHz(mel: Double): Double = 700.0 * (10.0.pow(mel / 2595.0) - 1.0)

    private fun buildMelFilterbank(): Array<FloatArray> {
        val lowMel = hzToMel(80.0)
        val highMel = hzToMel(SAMPLE_RATE / 2.0)
        val melPts = DoubleArray(NUM_MEL + 2) { i -> lowMel + (highMel - lowMel) * i / (NUM_MEL + 1) }
        val bins = IntArray(NUM_MEL + 2) { i -> ((FFT_SIZE + 1) * melToHz(melPts[i]) / SAMPLE_RATE).toInt().coerceIn(0, FFT_SIZE / 2) }
        return Array(NUM_MEL) { m ->
            val filter = FloatArray(FFT_SIZE / 2 + 1)
            val left = bins[m]; val center = bins[m + 1]; val right = bins[m + 2]
            if (center > left) {
                for (k in left until center) filter[k] = (k - left).toFloat() / (center - left)
            }
            if (right > center) {
                for (k in center..right) filter[k] = (right - k).toFloat() / (right - center)
            }
            filter
        }
    }

    fun extract(pcm: ShortArray): Array<FloatArray> {
        if (pcm.size < FRAME_LEN) return emptyArray()
        val numFrames = ((pcm.size - FRAME_LEN) / HOP_LEN) + 1
        val real = FloatArray(FFT_SIZE)
        val imag = FloatArray(FFT_SIZE)
        val spec = FloatArray(FFT_SIZE / 2 + 1)
        val melEnergies = FloatArray(NUM_MEL)
        val out = ArrayList<FloatArray>(numFrames)

        for (f in 0 until numFrames) {
            val start = f * HOP_LEN
            real.fill(0f)
            imag.fill(0f)
            for (i in 0 until FRAME_LEN) {
                val prev = if (start + i > 0) pcm[start + i - 1].toFloat() else 0f
                val preEmph = pcm[start + i].toFloat() - 0.97f * prev
                real[i] = (preEmph / 32768f) * hamming[i]
            }
            fft(real, imag)
            for (k in 0..FFT_SIZE / 2) {
                spec[k] = real[k] * real[k] + imag[k] * imag[k]
            }
            for (m in 0 until NUM_MEL) {
                var e = 0f
                val filt = melFilters[m]
                for (k in 0..FFT_SIZE / 2) e += spec[k] * filt[k]
                melEnergies[m] = ln(e.coerceAtLeast(1e-10f))
            }
            val cep = FloatArray(NUM_MFCC)
            for (c in 0 until NUM_MFCC) {
                var sum = 0.0
                for (m in 0 until NUM_MEL) {
                    sum += melEnergies[m] * cos(PI * c * (m + 0.5) / NUM_MEL)
                }
                cep[c] = sum.toFloat()
            }
            out.add(cep)
        }
        return cmvn(out.toTypedArray())
    }

    /** Per-utterance cepstral mean normalization for mic/volume invariance. */
    private fun cmvn(frames: Array<FloatArray>): Array<FloatArray> {
        if (frames.isEmpty()) return frames
        val mean = FloatArray(NUM_MFCC)
        for (fr in frames) for (c in 0 until NUM_MFCC) mean[c] += fr[c]
        for (c in 0 until NUM_MFCC) mean[c] /= frames.size
        for (fr in frames) for (c in 0 until NUM_MFCC) fr[c] -= mean[c]
        return frames
    }

    /** Trims leading/trailing silence by RMS energy. */
    fun trimSilence(pcm: ShortArray, rmsThreshold: Float = 450f): ShortArray {
        val win = 320 // 20 ms
        var first = -1
        var last = -1
        var i = 0
        while (i + win <= pcm.size) {
            var sum = 0.0
            for (j in i until i + win) { val v = pcm[j].toDouble(); sum += v * v }
            val rms = sqrt(sum / win).toFloat()
            if (rms >= rmsThreshold) {
                if (first < 0) first = i
                last = i + win
            }
            i += win
        }
        if (first < 0 || last <= first) return ShortArray(0)
        val pad = 800
        return pcm.copyOfRange((first - pad).coerceAtLeast(0), (last + pad).coerceAtMost(pcm.size))
    }

    /** Normalized Sakoe-Chiba DTW distance (lower = closer match). */
    fun dtwDistance(a: Array<FloatArray>, b: Array<FloatArray>): Float {
        val n = a.size
        val m = b.size
        if (n == 0 || m == 0) return Float.POSITIVE_INFINITY
        val band = maxOf(8, kotlin.math.abs(n - m) + min(n, m) / 3)
        val inf = 1e9f
        var prev = FloatArray(m + 1) { inf }
        var cur = FloatArray(m + 1) { inf }
        prev[0] = 0f

        for (i in 1..n) {
            cur.fill(inf)
            val jStart = (i - band).coerceAtLeast(1)
            val jEnd = (i + band).coerceAtMost(m)
            for (j in jStart..jEnd) {
                val cost = euclidean(a[i - 1], b[j - 1])
                val best = minOf(prev[j], cur[j - 1], prev[j - 1])
                cur[j] = cost + best
            }
            val tmp = prev; prev = cur; cur = tmp
        }
        return prev[m] / (n + m)
    }

    private fun euclidean(x: FloatArray, y: FloatArray): Float {
        var s = 0f
        for (k in 1 until min(x.size, y.size)) { // skip c0 (overall energy)
            val d = x[k] - y[k]
            s += d * d
        }
        return sqrt(s)
    }

    private fun fft(real: FloatArray, imag: FloatArray) {
        val n = real.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wLenR = cos(ang).toFloat()
            val wLenI = sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var wR = 1f; var wI = 0f
                for (k in 0 until len / 2) {
                    val uR = real[i + k]; val uI = imag[i + k]
                    val vR = real[i + k + len / 2] * wR - imag[i + k + len / 2] * wI
                    val vI = real[i + k + len / 2] * wI + imag[i + k + len / 2] * wR
                    real[i + k] = uR + vR; imag[i + k] = uI + vI
                    real[i + k + len / 2] = uR - vR; imag[i + k + len / 2] = uI - vI
                    val nxtR = wR * wLenR - wI * wLenI
                    wI = wR * wLenI + wI * wLenR
                    wR = nxtR
                }
                i += len
            }
            len = len shl 1
        }
    }
}
