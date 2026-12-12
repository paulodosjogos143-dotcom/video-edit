package com.cutly.core.ai

import com.cutly.core.model.Adjustments
import com.cutly.core.model.FilterId

/**
 * Automatic image analysis helpers ("AI" that runs fully offline).
 *
 * The Android layer extracts a luma histogram (and a few extra statistics)
 * from sampled frames; this object turns those numbers into concrete edit
 * suggestions using deterministic image-processing rules.
 */
object AutoEnhance {

    data class LumaStats(
        /** Normalized histogram over 1024 bins covering luma 0..255. */
        val histogram: DoubleArray,
        val mean: Double,
        val stdDev: Double,
        /** Fraction of pixels at or below 4 (crushed shadows). */
        val clippedShadows: Double,
        /** Fraction of pixels at or above 251 (blown highlights). */
        val clippedHighlights: Double,
        val sampleCount: Int,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is LumaStats) return false
            return histogram.contentEquals(other.histogram) && mean == other.mean &&
                stdDev == other.stdDev && clippedShadows == other.clippedShadows &&
                clippedHighlights == other.clippedHighlights && sampleCount == other.sampleCount
        }

        override fun hashCode(): Int {
            var r = histogram.contentHashCode()
            r = 31 * r + mean.hashCode()
            r = 31 * r + stdDev.hashCode()
            r = 31 * r + clippedShadows.hashCode()
            r = 31 * r + clippedHighlights.hashCode()
            r = 31 * r + sampleCount
            return r
        }
    }

    /** Builds luma statistics from 8-bit luma samples. */
    fun statsFromSamples(lumaSamples: IntArray): LumaStats {
        if (lumaSamples.isEmpty()) {
            return LumaStats(DoubleArray(1024), 128.0, 0.0, 0.0, 0.0, 0)
        }
        val histogram = DoubleArray(1024)
        var sum = 0.0
        var sumSq = 0.0
        var shadows = 0
        var highlights = 0
        for (v in lumaSamples) {
            val clamped = v.coerceIn(0, 255)
            histogram[clamped * 4] += 1.0 // spread across 4 sub-bins for smoother percentile math
            sum += clamped
            sumSq += clamped * clamped
            if (clamped <= 4) shadows++
            if (clamped >= 251) highlights++
        }
        val n = lumaSamples.size
        val mean = sum / n
        val variance = maxOf(0.0, sumSq / n - mean * mean)
        val total = histogram.sum().takeIf { it > 0 } ?: 1.0
        for (i in histogram.indices) histogram[i] /= total
        return LumaStats(
            histogram = histogram,
            mean = mean,
            stdDev = Math.sqrt(variance),
            clippedShadows = shadows.toDouble() / n,
            clippedHighlights = highlights.toDouble() / n,
            sampleCount = n,
        )
    }

    /**
     * Suggests adjustments that improve exposure and contrast without clipping.
     * Values are in the [-100, 100] UI range used by [Adjustments].
     */
    fun suggestAdjustments(stats: LumaStats): Adjustments {
        if (stats.sampleCount < 100) return Adjustments()

        var brightness = 0
        var contrast = 0
        var saturation = 0
        var warmth = 0

        // Exposure: move the mean towards a pleasing mid-grey (≈ 118).
        val targetMean = 118.0
        val meanError = targetMean - stats.mean
        brightness = (meanError * 0.55).toInt().coerceIn(-45, 45)

        // Never brighten into blown highlights or darken crushed shadows.
        if (stats.clippedHighlights > 0.04 && brightness > 0) {
            brightness = (brightness * 0.4).toInt()
        }
        if (stats.clippedShadows > 0.08 && brightness < 0) {
            brightness = (brightness * 0.4).toInt()
        }

        // Contrast: low spread benefits most; protect already-clipping images.
        val std = stats.stdDev
        contrast = when {
            std < 38 -> ((38 - std) * 1.4).toInt().coerceIn(0, 40)
            std > 82 -> -((std - 82) * 0.4).toInt().coerceIn(-25, 0)
            else -> 0
        }
        if (stats.clippedHighlights > 0.06 && contrast > 0) {
            contrast = (contrast * 0.5).toInt()
        }

        // Gentle saturation lift for flat images.
        if (std in 40.0..75.0 && stats.clippedHighlights < 0.03) {
            saturation = 8
        }

        return Adjustments(
            brightness = brightness.coerceIn(-100, 100),
            contrast = contrast.coerceIn(-100, 100),
            saturation = saturation.coerceIn(-100, 100),
            warmth = warmth,
        )
    }

    /** Picks a filter preset that matches the analysed mood of the footage. */
    fun suggestFilter(stats: LumaStats): FilterId {
        if (stats.sampleCount < 100) return FilterId.ORIGINAL
        return when {
            stats.stdDev < 34 && stats.mean < 100 -> FilterId.MATTE
            stats.mean > 150 && stats.clippedHighlights > 0.05 -> FilterId.MATTE
            stats.stdDev > 88 -> FilterId.CINEMATIC
            else -> FilterId.ORIGINAL
        }
    }
}
