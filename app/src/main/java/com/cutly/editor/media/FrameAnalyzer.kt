package com.cutly.editor.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.cutly.core.ai.AutoEnhance
import kotlin.math.abs

/**
 * Offline visual analysis:
 *  - luma statistics for auto-enhance,
 *  - scene-change scoring for the Body Split tool.
 */
object FrameAnalyzer {

    private const val SAMPLE_SIZE = 64 // downscaled analysis resolution

    /** Samples up to [sampleCount] frames across the clip and returns luma stats. */
    fun lumaStats(context: Context, uri: Uri, durationMs: Long, sampleCount: Int = 24): AutoEnhance.LumaStats {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val samples = ArrayList<Int>(SAMPLE_SIZE * SAMPLE_SIZE * sampleCount)
            if (durationMs <= 0) return AutoEnhance.statsFromSamples(IntArray(0))
            val step = maxOf(durationMs / (sampleCount + 1), 1L)
            for (i in 1..sampleCount) {
                val t = step * i
                val frame = retriever.getFrameAtTime(t * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: continue
                collectLuma(frame, samples)
                if (frame !== null) frame.recycle()
            }
            AutoEnhance.statsFromSamples(samples.toIntArray())
        } catch (_: Exception) {
            AutoEnhance.statsFromSamples(IntArray(0))
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun collectLuma(frame: Bitmap, out: MutableList<Int>) {
        val w = frame.width
        val h = frame.height
        if (w <= 0 || h <= 0) return
        val stepX = maxOf(w / SAMPLE_SIZE, 1)
        val stepY = maxOf(h / SAMPLE_SIZE, 1)
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val c = frame.getPixel(x, y)
                val r = Color.red(c)
                val g = Color.green(c)
                val b = Color.blue(c)
                out.add((0.299f * r + 0.587f * g + 0.114f * b).toInt())
                x += stepX
            }
            y += stepY
        }
    }

    data class SceneCuts(val cutPositionsMs: List<Long>, val scores: List<Float>)

    /**
     * Detects scene changes by comparing colour histograms of sampled frames.
     * Returns candidate cut positions (composition positions inside the clip's
     * source window) sorted ascending.
     */
    fun detectScenes(
        context: Context,
        uri: Uri,
        durationMs: Long,
        maxCuts: Int = 24,
    ): SceneCuts {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val frames = ArrayList<Pair<Long, IntArray>>()
            val sampleCount = 60
            val step = maxOf(durationMs / (sampleCount + 1), 1L)
            for (i in 1..sampleCount) {
                val t = step * i
                val frame = retriever.getFrameAtTime(t * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: continue
                frames.add(t to histogram(frame))
                frame.recycle()
            }
            if (frames.size < 4) return SceneCuts(emptyList(), emptyList())

            // Normalized intersection distance between consecutive frames.
            val scores = ArrayList<Float>(frames.size - 1)
            for (i in 1 until frames.size) {
                val a = frames[i - 1].second
                val b = frames[i].second
                var intersection = 0.0
                var totalA = 0.0
                var totalB = 0.0
                for (k in a.indices) {
                    intersection += minOf(a[k], b[k])
                    totalA += a[k]
                    totalB += b[k]
                }
                val similarity = if (totalA + totalB > 0) intersection / ((totalA + totalB) / 2.0) else 1.0
                scores.add((1.0 - similarity).toFloat())
            }

            // Adaptive threshold: mean + k * stddev, plus a minimum gap.
            val mean = scores.average()
            val variance = scores.map { (it - mean) * (it - mean) }.average()
            val stddev = kotlin.math.sqrt(variance)
            val threshold = maxOf(0.16f, (mean + 1.2 * stddev).toFloat())

            val cuts = ArrayList<Long>()
            var lastCut = -1_000L
            for (i in scores.indices) {
                if (scores[i] >= threshold) {
                    val pos = frames[i + 1].first
                    if (pos - lastCut >= 600L) {
                        cuts.add(pos)
                        lastCut = pos
                    }
                }
            }
            SceneCuts(cuts.take(maxCuts), scores)
        } catch (_: Exception) {
            SceneCuts(emptyList(), emptyList())
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun histogram(frame: Bitmap): IntArray {
        val hist = IntArray(64)
        val w = frame.width
        val h = frame.height
        if (w <= 0 || h <= 0) return hist
        val stepX = maxOf(w / SAMPLE_SIZE, 1)
        val stepY = maxOf(h / SAMPLE_SIZE, 1)
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val c = frame.getPixel(x, y)
                val r = Color.red(c)
                val g = Color.green(c)
                val b = Color.blue(c)
                val luma = (0.299f * r + 0.587f * g + 0.114f * b)
                // Quantize into 4 bins per channel contribution for a coarse 64-bin histogram.
                val idx = ((r / 64) * 4 * 4 + (g / 64) * 4 + (b / 64)).coerceIn(0, 63)
                hist[idx] += 1
                x += stepX
            }
            y += stepY
        }
        return hist
    }

    /** Simple frame difference metric used for motion-based split hints. */
    fun frameDifference(a: IntArray, b: IntArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var diff = 0.0
        var total = 0.0
        for (i in a.indices) {
            diff += abs(a[i] - b[i])
            total += maxOf(a[i], b[i])
        }
        return if (total > 0) (diff / total).toFloat() else 0f
    }
}
