package com.cutly.core.audio

/**
 * Gain envelope math for clip volume, fades and automatic transition
 * crossfades. The Android audio processor evaluates [gainAtSample] per sample.
 */
class GainEnvelope(
    private val sampleRate: Int,
    private val totalSamples: Long,
    private val fadeInSamples: Long,
    private val fadeOutSamples: Long,
    private val baseGain: Float,
) {
    private var position = 0L

    fun reset() {
        position = 0L
    }

    /** Linear fade in/out with constant gain in between. */
    fun gainAtSample(): Float {
        val pos = position
        position++
        var gain = baseGain
        if (fadeInSamples > 0 && pos < fadeInSamples) {
            gain *= pos.toFloat() / fadeInSamples.toFloat()
        }
        val fromEnd = totalSamples - pos
        if (fadeOutSamples > 0 && fromEnd <= fadeOutSamples && fromEnd > 0) {
            gain *= fromEnd.toFloat() / fadeOutSamples.toFloat()
        }
        return gain.coerceIn(0f, 4f)
    }

    companion object {
        fun msToSamples(ms: Long, sampleRate: Int): Long = ms * sampleRate / 1000

        /** Convenience factory from millisecond parameters. */
        fun create(
            sampleRate: Int,
            durationMs: Long,
            fadeInMs: Long,
            fadeOutMs: Long,
            baseGain: Float,
        ): GainEnvelope {
            val total = msToSamples(durationMs, sampleRate).coerceAtLeast(1L)
            val fadeIn = msToSamples(fadeInMs, sampleRate).coerceIn(0L, total)
            val fadeOut = msToSamples(fadeOutMs, sampleRate).coerceIn(0L, total)
            return GainEnvelope(sampleRate, total, fadeIn, fadeOut, baseGain)
        }
    }
}
