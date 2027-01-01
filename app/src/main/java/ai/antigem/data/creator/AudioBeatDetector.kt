package ai.antigem.data.creator

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Pure Android/Kotlin audio beat detector using MediaExtractor + MediaCodec.
 *
 * Decodes audio streams to mono PCM on the fly (memory-bounded), computes weighted
 * spectral-flux onset strength with a 1024-point Hann-windowed radix-2 FFT, picks
 * beat peaks using an adaptive local threshold with minimum spacing, and estimates
 * BPM via octave-folded inter-onset interval histogram + autocorrelation fallback.
 */
object AudioBeatDetector {

    private const val FRAME_SIZE = 1024
    private const val HOP_SIZE = 512
    private const val DEFAULT_PEAK_BINS = 120
    private const val DEFAULT_MAX_DURATION_MS = 300_000L // 5 min cap for fast mobile analysis
    private const val CODEC_TIMEOUT_US = 10_000L
    private const val MIN_BPM = 70
    private const val MAX_BPM = 175

    data class BeatAnalysis(
        val bpm: Int,
        val durationMs: Long,
        val beatsMs: List<Long>,
        val energyPeaks: List<Float>,
        val sourceName: String = ""
    )

    data class Options(
        val sensitivity: Float = 1.35f,
        val minSpacingMs: Long = 260L,
        val peakBins: Int = DEFAULT_PEAK_BINS,
        val maxDurationMs: Long = DEFAULT_MAX_DURATION_MS
    )

    /** Analyzes a content:// or file:// [Uri] on [Dispatchers.IO]. */
    suspend fun analyze(
        context: Context,
        uri: Uri,
        options: Options = Options(),
        onProgress: ((Float) -> Unit)? = null
    ): Result<BeatAnalysis> = withContext(Dispatchers.IO) {
        try {
            val displayName = resolveDisplayName(context, uri)
            val analysis = decodeAndDetect(
                configureExtractor = { extractor ->
                    if (uri.scheme.equals("file", ignoreCase = true) && !uri.path.isNullOrBlank()) {
                        extractor.setDataSource(uri.path!!)
                    } else {
                        extractor.setDataSource(context, uri, null)
                    }
                },
                sourceName = displayName,
                options = options,
                onProgress = onProgress
            )
            Result.success(analysis)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /** Analyzes an audio file from a filesystem path on [Dispatchers.IO]. */
    suspend fun analyzeFile(
        filePath: String,
        options: Options = Options(),
        onProgress: ((Float) -> Unit)? = null
    ): Result<BeatAnalysis> = withContext(Dispatchers.IO) {
        try {
            val file = File(filePath)
            require(file.exists() && file.canRead()) { "Audio file not accessible: $filePath" }
            val analysis = decodeAndDetect(
                configureExtractor = { extractor -> extractor.setDataSource(file.absolutePath) },
                sourceName = file.name,
                options = options,
                onProgress = onProgress
            )
            Result.success(analysis)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private suspend fun decodeAndDetect(
        configureExtractor: (MediaExtractor) -> Unit,
        sourceName: String,
        options: Options,
        onProgress: ((Float) -> Unit)?
    ): BeatAnalysis {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null

        try {
            configureExtractor(extractor)
            val audioTrackIndex = findAudioTrack(extractor)
                ?: throw IllegalArgumentException("No audio track found in selected file.")
            extractor.selectTrack(audioTrackIndex)

            val trackFormat = extractor.getTrackFormat(audioTrackIndex)
            val mime = trackFormat.getString(MediaFormat.KEY_MIME)
                ?: throw IllegalArgumentException("Missing audio MIME type.")

            var sampleRate = trackFormat.getIntOrDefault(MediaFormat.KEY_SAMPLE_RATE, 44100).coerceAtLeast(8000)
            var channelCount = trackFormat.getIntOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 1).coerceAtLeast(1)
            var pcmEncoding = trackFormat.getIntOrDefault(
                MediaFormat.KEY_PCM_ENCODING,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val reportedDurationMs = if (trackFormat.containsKey(MediaFormat.KEY_DURATION)) {
                (trackFormat.getLong(MediaFormat.KEY_DURATION) / 1000L).coerceAtLeast(0L)
            } else {
                0L
            }
            val effectiveMaxMs = options.maxDurationMs.coerceAtLeast(5_000L)
            val targetDurationUs = if (reportedDurationMs > 0L) {
                min(reportedDurationMs, effectiveMaxMs) * 1000L
            } else {
                effectiveMaxMs * 1000L
            }

            codec = MediaCodec.createDecoderByType(mime).also {
                it.configure(trackFormat, null, null, 0)
                it.start()
            }

            val window = FloatArray(FRAME_SIZE) { i ->
                (0.5 * (1.0 - cos(2.0 * PI * i / (FRAME_SIZE - 1)))).toFloat()
            }
            val fftReal = FloatArray(FRAME_SIZE)
            val fftImag = FloatArray(FRAME_SIZE)
            val halfBins = FRAME_SIZE / 2
            val prevMag = FloatArray(halfBins)
            var hasPrevMag = false

            val ring = FloatArray(FRAME_SIZE)
            var ringFill = 0

            val onsetFlux = ArrayList<Float>(4096)
            val frameRms = ArrayList<Float>(4096)

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var totalMonoSamples = 0L
            var lastProgress = -1f
            var lastSampleRate = sampleRate

            val maxSamples = (effectiveMaxMs * sampleRate) / 1000L

            while (!outputDone) {
                coroutineContext.ensureActive()

                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(CODEC_TIMEOUT_US)
                    if (inIndex >= 0) {
                        val inBuffer = codec.getInputBuffer(inIndex)
                        if (inBuffer != null) {
                            inBuffer.clear()
                            val sampleSize = extractor.readSampleData(inBuffer, 0)
                            val sampleTimeUs = extractor.sampleTime
                            if (sampleSize < 0 || (sampleTimeUs >= 0L && sampleTimeUs > effectiveMaxMs * 1000L)) {
                                codec.queueInputBuffer(
                                    inIndex, 0, 0, 0L,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(
                                    inIndex, 0, sampleSize,
                                    sampleTimeUs.coerceAtLeast(0L), 0
                                )
                                extractor.advance()
                            }
                        } else {
                            codec.queueInputBuffer(inIndex, 0, 0, 0L, 0)
                        }
                    }
                }

                val outIndex = codec.dequeueOutputBuffer(bufferInfo, CODEC_TIMEOUT_US)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val newFormat = codec.outputFormat
                        sampleRate = newFormat.getIntOrDefault(MediaFormat.KEY_SAMPLE_RATE, sampleRate).coerceAtLeast(8000)
                        channelCount = newFormat.getIntOrDefault(MediaFormat.KEY_CHANNEL_COUNT, channelCount).coerceAtLeast(1)
                        pcmEncoding = newFormat.getIntOrDefault(MediaFormat.KEY_PCM_ENCODING, pcmEncoding)
                        lastSampleRate = sampleRate
                    }
                    outIndex >= 0 -> {
                        val outBuffer = codec.getOutputBuffer(outIndex)
                        if (outBuffer != null && bufferInfo.size > 0) {
                            outBuffer.position(bufferInfo.offset)
                            outBuffer.limit(bufferInfo.offset + bufferInfo.size)
                            outBuffer.order(ByteOrder.LITTLE_ENDIAN)

                            val samples = decodeChunkToMono(outBuffer, channelCount, pcmEncoding)
                            for (sample in samples) {
                                if (totalMonoSamples >= maxSamples && reportedDurationMs > effectiveMaxMs) {
                                    outputDone = true
                                    break
                                }
                                ring[ringFill++] = sample
                                totalMonoSamples++

                                if (ringFill == FRAME_SIZE) {
                                    // Compute frame RMS and Hann-windowed spectral flux
                                    var sumSq = 0f
                                    for (i in 0 until FRAME_SIZE) {
                                        val s = ring[i]
                                        sumSq += s * s
                                        fftReal[i] = s * window[i]
                                        fftImag[i] = 0f
                                    }
                                    val rms = sqrt(sumSq / FRAME_SIZE)
                                    frameRms.add(rms)

                                    fftInPlace(fftReal, fftImag)

                                    var flux = 0f
                                    val bassEndBin = ((260f * FRAME_SIZE) / lastSampleRate)
                                        .roundToInt()
                                        .coerceIn(2, halfBins - 1)
                                    val midEndBin = ((4200f * FRAME_SIZE) / lastSampleRate)
                                        .roundToInt()
                                        .coerceIn(bassEndBin + 1, halfBins)

                                    for (bin in 1 until midEndBin) {
                                        val mag = hypot(fftReal[bin], fftImag[bin])
                                        if (hasPrevMag) {
                                            val diff = mag - prevMag[bin]
                                            if (diff > 0f) {
                                                val weight = if (bin <= bassEndBin) 1.65f else 1.0f
                                                flux += diff * weight
                                            }
                                        }
                                        prevMag[bin] = mag
                                    }
                                    hasPrevMag = true
                                    onsetFlux.add(flux)

                                    // Slide ring buffer forward by HOP_SIZE
                                    System.arraycopy(ring, HOP_SIZE, ring, 0, FRAME_SIZE - HOP_SIZE)
                                    ringFill = FRAME_SIZE - HOP_SIZE
                                }
                            }
                        }

                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                        codec.releaseOutputBuffer(outIndex, false)

                        if (onProgress != null && targetDurationUs > 0L) {
                            val progress = (bufferInfo.presentationTimeUs.toFloat() / targetDurationUs.toFloat())
                                .coerceIn(0f, 0.96f)
                            if (progress - lastProgress >= 0.03f) {
                                lastProgress = progress
                                onProgress(progress)
                            }
                        }
                    }
                }
            }

            coroutineContext.ensureActive()

            val decodedDurationMs = if (lastSampleRate > 0) {
                (totalMonoSamples * 1000L) / lastSampleRate
            } else {
                0L
            }
            val finalDurationMs = if (reportedDurationMs in 1L..effectiveMaxMs) {
                reportedDurationMs
            } else {
                max(decodedDurationMs, min(reportedDurationMs, effectiveMaxMs))
            }

            val hopDurationMs = (HOP_SIZE * 1000.0) / lastSampleRate.toDouble()
            val smoothed = smoothEnvelope(onsetFlux)
            val beatsMs = pickAdaptivePeaks(
                onset = smoothed,
                hopDurationMs = hopDurationMs,
                sensitivity = options.sensitivity.coerceIn(0.6f, 3.0f),
                minSpacingMs = options.minSpacingMs.coerceIn(180L, 1200L),
                durationMs = finalDurationMs
            )
            val bpm = estimateBpm(beatsMs, smoothed, hopDurationMs)
            val energyPeaks = downsamplePeaks(frameRms, options.peakBins.coerceIn(24, 256))

            onProgress?.invoke(1f)
            return BeatAnalysis(
                bpm = bpm,
                durationMs = finalDurationMs,
                beatsMs = beatsMs,
                energyPeaks = energyPeaks,
                sourceName = sourceName
            )
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun findAudioTrack(extractor: MediaExtractor): Int? {
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) return i
        }
        return null
    }

    private fun decodeChunkToMono(
        buffer: java.nio.ByteBuffer,
        channelCount: Int,
        pcmEncoding: Int
    ): FloatArray {
        val ch = channelCount.coerceAtLeast(1)
        return when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val floatBuf = buffer.asFloatBuffer()
                val totalFloats = floatBuf.remaining()
                val frameCount = totalFloats / ch
                FloatArray(frameCount) { f ->
                    var acc = 0f
                    val base = f * ch
                    for (c in 0 until ch) {
                        acc += floatBuf.get(base + c)
                    }
                    (acc / ch).coerceIn(-1f, 1f)
                }
            }
            AudioFormat.ENCODING_PCM_8BIT -> {
                val totalBytes = buffer.remaining()
                val frameCount = totalBytes / ch
                val start = buffer.position()
                FloatArray(frameCount) { f ->
                    var acc = 0f
                    val base = start + f * ch
                    for (c in 0 until ch) {
                        val unsigned = buffer.get(base + c).toInt() and 0xFF
                        acc += (unsigned - 128) / 128f
                    }
                    (acc / ch).coerceIn(-1f, 1f)
                }
            }
            else -> {
                // Default: 16-bit signed little-endian PCM
                val shortBuf = buffer.asShortBuffer()
                val totalShorts = shortBuf.remaining()
                val frameCount = totalShorts / ch
                FloatArray(frameCount) { f ->
                    var acc = 0f
                    val base = f * ch
                    for (c in 0 until ch) {
                        acc += shortBuf.get(base + c) / 32768f
                    }
                    (acc / ch).coerceIn(-1f, 1f)
                }
            }
        }
    }

    /** In-place iterative Cooley-Tukey radix-2 FFT. Length must be a power of 2. */
    private fun fftInPlace(real: FloatArray, imag: FloatArray) {
        val n = real.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j >= bit) {
                j -= bit
                bit = bit shr 1
            }
            j += bit
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
            }
        }

        var len = 2
        while (len <= n) {
            val half = len shr 1
            val angleStep = (-2.0 * PI) / len
            val wStepR = cos(angleStep).toFloat()
            val wStepI = sin(angleStep).toFloat()
            var start = 0
            while (start < n) {
                var wr = 1f
                var wi = 0f
                for (k in 0 until half) {
                    val uIdx = start + k
                    val vIdx = uIdx + half
                    val tr = wr * real[vIdx] - wi * imag[vIdx]
                    val ti = wr * imag[vIdx] + wi * real[vIdx]
                    real[vIdx] = real[uIdx] - tr
                    imag[vIdx] = imag[uIdx] - ti
                    real[uIdx] += tr
                    imag[uIdx] += ti
                    val nextWr = wr * wStepR - wi * wStepI
                    wi = wr * wStepI + wi * wStepR
                    wr = nextWr
                }
                start += len
            }
            len = len shl 1
        }
    }

    private fun smoothEnvelope(raw: List<Float>): FloatArray {
        val n = raw.size
        if (n == 0) return FloatArray(0)
        var maxVal = 0f
        for (v in raw) if (v > maxVal) maxVal = v
        if (maxVal <= 1e-6f) return FloatArray(n)

        val out = FloatArray(n)
        for (i in 0 until n) {
            val prev = if (i > 0) raw[i - 1] else raw[i]
            val curr = raw[i]
            val next = if (i + 1 < n) raw[i + 1] else raw[i]
            out[i] = (0.25f * prev + 0.5f * curr + 0.25f * next) / maxVal
        }
        return out
    }

    private fun pickAdaptivePeaks(
        onset: FloatArray,
        hopDurationMs: Double,
        sensitivity: Float,
        minSpacingMs: Long,
        durationMs: Long
    ): List<Long> {
        val n = onset.size
        if (n < 5 || hopDurationMs <= 0.0) return emptyList()

        // Global floor so silence never generates spurious beats
        var globalMean = 0.0
        for (v in onset) globalMean += v
        globalMean /= n
        val minFloor = max(0.06, globalMean * 0.65)

        val halfWindow = (450.0 / hopDurationMs).roundToInt().coerceIn(4, 60)
        val minSpacingFrames = (minSpacingMs / hopDurationMs).roundToInt().coerceAtLeast(1)

        // Prefix sums for O(n) local mean & variance
        val prefix = DoubleArray(n + 1)
        val prefixSq = DoubleArray(n + 1)
        for (i in 0 until n) {
            val d = onset[i].toDouble()
            prefix[i + 1] = prefix[i] + d
            prefixSq[i + 1] = prefixSq[i] + d * d
        }

        val peaks = mutableListOf<Int>()
        for (i in 2 until n - 2) {
            val v = onset[i]
            if (v < onset[i - 1] || v < onset[i + 1] || v < onset[i - 2] || v < onset[i + 2]) {
                continue
            }
            val lo = max(0, i - halfWindow)
            val hi = min(n, i + halfWindow + 1)
            val count = (hi - lo).coerceAtLeast(1)
            val mean = (prefix[hi] - prefix[lo]) / count
            val variance = max(0.0, (prefixSq[hi] - prefixSq[lo]) / count - mean * mean)
            val stdDev = sqrt(variance)
            val threshold = max(minFloor, mean + sensitivity * stdDev)
            if (v.toDouble() >= threshold) {
                if (peaks.isEmpty() || i - peaks.last() >= minSpacingFrames) {
                    peaks.add(i)
                } else if (v > onset[peaks.last()]) {
                    // Replace weaker nearby peak inside minSpacing window
                    peaks[peaks.lastIndex] = i
                }
            }
        }

        // Center of each frame sits at FRAME_SIZE/2 = HOP_SIZE ahead of frame start
        return peaks.mapNotNull { idx ->
            val ms = ((idx + 1) * hopDurationMs).toLong().coerceAtLeast(0L)
            if (durationMs <= 0L || ms <= durationMs) ms else null
        }.distinct().sorted()
    }

    private fun estimateBpm(beatsMs: List<Long>, onset: FloatArray, hopDurationMs: Double): Int {
        // 1. Primary estimate: octave-folded IOI histogram from picked beats
        if (beatsMs.size >= 3) {
            val bins = FloatArray(MAX_BPM - MIN_BPM + 1)
            for (i in 1 until beatsMs.size) {
                val deltaMs = beatsMs[i] - beatsMs[i - 1]
                if (deltaMs <= 120L || deltaMs >= 2500L) continue
                var bpm = 60_000.0 / deltaMs
                while (bpm < MIN_BPM) bpm *= 2.0
                while (bpm > MAX_BPM) bpm /= 2.0
                val rounded = bpm.roundToInt().coerceIn(MIN_BPM, MAX_BPM)
                val idx = rounded - MIN_BPM
                // Slight Gaussian smoothing across adjacent BPM bins
                bins[idx] += 1.0f
                if (idx > 0) bins[idx - 1] += 0.5f
                if (idx + 1 < bins.size) bins[idx + 1] += 0.5f
            }
            var bestIdx = -1
            var bestWeight = 0f
            for (i in bins.indices) {
                if (bins[i] > bestWeight) {
                    bestWeight = bins[i]
                    bestIdx = i
                }
            }
            if (bestIdx >= 0 && bestWeight >= 1.5f) {
                return MIN_BPM + bestIdx
            }
        }

        // 2. Fallback: autocorrelation on the onset strength curve
        if (onset.size >= 64 && hopDurationMs > 0.0) {
            val minLag = (60_000.0 / (MAX_BPM * hopDurationMs)).roundToInt().coerceAtLeast(2)
            val maxLag = min(
                onset.size / 2,
                (60_000.0 / (MIN_BPM * hopDurationMs)).roundToInt()
            )
            var bestLag = -1
            var bestScore = 0.0
            val sampleCap = min(onset.size, 3000)
            for (lag in minLag..maxLag) {
                var sum = 0.0
                val limit = sampleCap - lag
                if (limit <= 0) continue
                for (i in 0 until limit) {
                    sum += onset[i] * onset[i + lag]
                }
                val normScore = sum / limit
                if (normScore > bestScore) {
                    bestScore = normScore
                    bestLag = lag
                }
            }
            if (bestLag > 0 && bestScore > 0.005) {
                return (60_000.0 / (bestLag * hopDurationMs)).roundToInt().coerceIn(MIN_BPM, MAX_BPM)
            }
        }

        return 0
    }

    private fun downsamplePeaks(rms: List<Float>, binCount: Int): List<Float> {
        if (rms.isEmpty() || binCount <= 0) return emptyList()
        val out = FloatArray(binCount)
        val total = rms.size
        var maxPeak = 0f
        for (b in 0 until binCount) {
            val start = (b.toLong() * total / binCount).toInt().coerceIn(0, total - 1)
            val end = max(start + 1, ((b + 1).toLong() * total / binCount).toInt().coerceIn(1, total))
            var localMax = 0f
            for (i in start until end) {
                if (rms[i] > localMax) localMax = rms[i]
            }
            out[b] = localMax
            if (localMax > maxPeak) maxPeak = localMax
        }
        if (maxPeak <= 1e-6f) return List(binCount) { 0f }
        return out.map { (it / maxPeak).coerceIn(0f, 1f) }
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            return uri.lastPathSegment?.substringAfterLast('/') ?: "audio"
        }
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = c.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "audio"
    }

    private fun MediaFormat.getIntOrDefault(key: String, defaultValue: Int): Int =
        if (containsKey(key)) runCatching { getInteger(key) }.getOrDefault(defaultValue) else defaultValue
}
