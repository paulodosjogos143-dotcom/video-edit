package com.cutly.core.audio

/**
 * Energy based voice-activity / silence segmentation over mono PCM.
 * Used by the offline caption planner to create timed caption blocks and by
 * the auto-split ("Body Split") tool to cut clips at natural pauses.
 */
object SilenceSegmenter {

    data class Segment(val startMs: Long, val endMs: Long) {
        val durationMs: Long get() = endMs - startMs
    }

    data class Params(
        /** Frame length in ms. */
        val frameMs: Int = 20,
        /** Hop length in ms. */
        val hopMs: Int = 10,
        /** Minimum speech level in dBFS; frames below are silence. */
        val speechThresholdDb: Float = -38f,
        /** Silence longer than this ends a segment. */
        val minSilenceMs: Long = 350,
        /** Hangover keeps a segment open across short pauses. */
        val hangoverMs: Long = 250,
        /** Segments shorter than this are discarded. */
        val minSpeechMs: Long = 250,
        /** Segments longer than this are split at their quietest point. */
        val maxSegmentMs: Long = 6_000,
    )

    fun segment(samples: FloatArray, sampleRate: Int, params: Params = Params()): List<Segment> {
        if (samples.isEmpty() || sampleRate <= 0) return emptyList()
        val frameLen = (sampleRate * params.frameMs / 1000).coerceAtLeast(1)
        val hopLen = (sampleRate * params.hopMs / 1000).coerceAtLeast(1)

        // Frame RMS in dBFS.
        val frameCount = maxOf(1, 1 + (samples.size - frameLen) / hopLen)
        val rmsDb = FloatArray(frameCount)
        for (f in 0 until frameCount) {
            val offset = f * hopLen
            var sum = 0.0
            val end = minOf(offset + frameLen, samples.size)
            for (i in offset until end) {
                val s = samples[i].toDouble()
                sum += s * s
            }
            val count = maxOf(1, end - offset)
            val rms = Math.sqrt(sum / count)
            rmsDb[f] = if (rms > 1e-9) (20.0 * Math.log10(rms)).toFloat() else -120f
        }

        // Adaptive threshold: max(floor, noise floor + margin).
        val sorted = rmsDb.sorted()
        val noiseFloor = sorted[(sorted.size * 0.2).toInt().coerceIn(0, sorted.size - 1)]
        val threshold = maxOf(params.speechThresholdDb, noiseFloor + 12f)

        val hopMs = params.hopMs.toLong()
        val segments = ArrayList<Segment>()
        var segStartFrame = -1
        var lastLoudFrame = -1

        fun close(endFrame: Int) {
            if (segStartFrame < 0) return
            val startMs = segStartFrame * hopMs
            val endMs = endFrame * hopMs
            if (endMs - startMs >= params.minSpeechMs) {
                segments.add(Segment(startMs, endMs))
            }
            segStartFrame = -1
        }

        for (f in 0 until frameCount) {
            val loud = rmsDb[f] >= threshold
            if (loud) {
                if (segStartFrame < 0) segStartFrame = f
                lastLoudFrame = f
            } else if (segStartFrame >= 0) {
                val silentMs = (f - lastLoudFrame) * hopMs
                if (silentMs >= params.minSilenceMs + params.hangoverMs) {
                    close(lastLoudFrame + 1)
                }
            }
        }
        close(if (lastLoudFrame >= 0) lastLoudFrame + 1 else frameCount)

        // Split overly long segments at their quietest interior frame.
        val result = ArrayList<Segment>()
        for (seg in segments) {
            var current = seg
            var guard = 0
            while (current.durationMs > params.maxSegmentMs && guard < 8) {
                guard++
                val splitMs = findQuietestSplit(samples, sampleRate, current) ?: break
                if (splitMs - current.startMs < params.minSpeechMs ||
                    current.endMs - splitMs < params.minSpeechMs
                ) break
                result.add(Segment(current.startMs, splitMs))
                current = Segment(splitMs, current.endMs)
            }
            result.add(current)
        }
        return result
    }

    private fun findQuietestSplit(samples: FloatArray, sampleRate: Int, seg: Segment): Long? {
        val startSample = (seg.startMs * sampleRate / 1000).toInt().coerceIn(0, samples.size - 1)
        val endSample = (seg.endMs * sampleRate / 1000).toInt().coerceIn(startSample + 1, samples.size)
        val window = (sampleRate / 20).coerceAtLeast(1) // 50 ms
        val step = (sampleRate / 100).coerceAtLeast(1) // 10 ms
        var bestPos = -1
        var bestEnergy = Double.MAX_VALUE
        var pos = startSample + window
        while (pos + window < endSample) {
            var sum = 0.0
            for (i in pos - window until pos + window) {
                val s = samples[i].toDouble()
                sum += s * s
            }
            val energy = sum / (2 * window)
            if (energy < bestEnergy) {
                bestEnergy = energy
                bestPos = pos
            }
            pos += step
        }
        if (bestPos < 0) return null
        return bestPos * 1000L / sampleRate
    }

    /** RMS of a sample range in dBFS (used by the waveform view). */
    fun rmsDb(samples: FloatArray, from: Int, to: Int): Float {
        if (to <= from) return -120f
        var sum = 0.0
        for (i in from until minOf(to, samples.size)) {
            val s = samples[i].toDouble()
            sum += s * s
        }
        val rms = Math.sqrt(sum / maxOf(1, to - from))
        return if (rms > 1e-9) (20.0 * Math.log10(rms)).toFloat() else -120f
    }
}
