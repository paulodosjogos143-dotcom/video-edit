package com.cutly.core.audio

/**
 * Automatic musical beat detection over mono PCM audio.
 *
 * Pipeline: framing -> Hann window -> FFT -> spectral flux -> adaptive
 * thresholding (running median) -> peak picking -> tempo estimation.
 * Pure Kotlin, operates on [FloatArray] samples in [-1, 1].
 */
object BeatDetector {

    data class Result(
        /** Beat positions in milliseconds. */
        val beatsMs: List<Long>,
        /** Estimated tempo in BPM, or null when no reliable tempo found. */
        val bpm: Double?,
        /** Per-frame onset strength curve (for visualization), frame i at time i*hop/sampleRate. */
        val onsetStrength: FloatArray = FloatArray(0),
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Result) return false
            return beatsMs == other.beatsMs && bpm == other.bpm
        }

        override fun hashCode(): Int = 31 * beatsMs.hashCode() + (bpm?.hashCode() ?: 0)
    }

    const val DEFAULT_SENSITIVITY = 1.4f

    private const val FRAME_SIZE = 1024
    private const val HOP_SIZE = 512
    private const val MIN_ONSET_GAP_MS = 180L
    private const val MAX_BPM = 200.0
    private const val MIN_BPM = 40.0

    fun detect(
        samples: FloatArray,
        sampleRate: Int,
        sensitivity: Float = DEFAULT_SENSITIVITY,
    ): Result {
        if (samples.isEmpty() || sampleRate <= 0) return Result(emptyList(), null)
        val frameCount = if (samples.size < FRAME_SIZE) 0 else 1 + (samples.size - FRAME_SIZE) / HOP_SIZE
        if (frameCount < 4) return Result(emptyList(), null)

        val window = FloatArray(FRAME_SIZE) { i ->
            (0.5 - 0.5 * Math.cos(2.0 * Math.PI * i / (FRAME_SIZE - 1))).toFloat()
        }
        val real = FloatArray(FRAME_SIZE)
        val imag = FloatArray(FRAME_SIZE)
        val prevMag = FloatArray(FRAME_SIZE / 2)
        val flux = FloatArray(frameCount)

        for (f in 0 until frameCount) {
            val offset = f * HOP_SIZE
            for (i in 0 until FRAME_SIZE) {
                real[i] = samples[offset + i] * window[i]
                imag[i] = 0f
            }
            Fft.transform(real, imag)
            var frameFlux = 0f
            for (k in 0 until FRAME_SIZE / 2) {
                val mag = Math.hypot(real[k].toDouble(), imag[k].toDouble()).toFloat()
                val diff = mag - prevMag[k]
                if (diff > 0f) frameFlux += diff
                prevMag[k] = mag
            }
            flux[f] = frameFlux
        }

        // Adaptive threshold: running median over a local window + margin.
        val threshold = FloatArray(frameCount)
        val windowRadius = 16 // ~1.7 s at hop 512/44.1k
        for (i in flux.indices) {
            val lo = maxOf(0, i - windowRadius)
            val hi = minOf(flux.size - 1, i + windowRadius)
            val slice = flux.slice(lo..hi).sorted()
            val median = slice[slice.size / 2]
            threshold[i] = median * sensitivity + 1e-4f
        }

        // Peak picking with refractory period.
        val hopMs = HOP_SIZE * 1000.0 / sampleRate
        val minGapFrames = (MIN_ONSET_GAP_MS / hopMs).toInt().coerceAtLeast(1)
        val beats = ArrayList<Long>()
        val strength = FloatArray(frameCount)
        var lastPick = -minGapFrames
        for (i in 1 until frameCount - 1) {
            val v = flux[i]
            if (v > threshold[i] && v >= flux[i - 1] && v > flux[i + 1] && i - lastPick >= minGapFrames) {
                // Parabolic interpolation around the peak for sub-frame accuracy.
                val denom = flux[i - 1] - 2f * v + flux[i + 1]
                val delta = if (denom != 0f) 0.5f * (flux[i - 1] - flux[i + 1]) / denom else 0f
                val timeMs = ((i + delta) * hopMs).toLong()
                beats.add(timeMs)
                strength[i] = v
                lastPick = i
            } else if (i - lastPick < minGapFrames) {
                strength[i] = 0f
            } else {
                strength[i] = v
            }
        }

        return Result(beats, estimateBpm(beats), strength)
    }

    /** Estimates BPM from inter-onset intervals, folding into [MIN_BPM, MAX_BPM]. */
    fun estimateBpm(beatsMs: List<Long>): Double? {
        if (beatsMs.size < 4) return null
        val intervals = ArrayList<Double>()
        for (i in 1 until beatsMs.size) {
            val d = (beatsMs[i] - beatsMs[i - 1]).toDouble()
            if (d in 250.0..1600.0) intervals.add(d)
        }
        if (intervals.size < 3) return null
        val sorted = intervals.sorted()
        var medianMs = sorted[sorted.size / 2]
        var bpm = 60_000.0 / medianMs
        while (bpm < MIN_BPM) bpm *= 2.0
        while (bpm > MAX_BPM) bpm /= 2.0
        // Refine using the median of intervals close to the folded tempo.
        val target = 60_000.0 / bpm
        val close = intervals.filter { Math.abs(it - target) < target * 0.25 }.sorted()
        if (close.isNotEmpty()) {
            bpm = 60_000.0 / close[close.size / 2]
            while (bpm < MIN_BPM) bpm *= 2.0
            while (bpm > MAX_BPM) bpm /= 2.0
        }
        return Math.round(bpm * 10.0) / 10.0
    }
}
