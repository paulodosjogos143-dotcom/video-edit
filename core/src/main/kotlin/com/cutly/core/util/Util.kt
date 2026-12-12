package com.cutly.core.util

import java.util.UUID

/** Small shared helpers with no dependencies. */
object Ids {

    fun newId(prefix: String = "id"): String =
        "$prefix-" + UUID.randomUUID().toString().replace("-", "").take(16)
}

object TimeFormat {

    /** Formats milliseconds as `m:ss` (or `h:mm:ss` past an hour). */
    fun timeline(ms: Long): String {
        val totalSeconds = (ms.coerceAtLeast(0L)) / 1000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) {
            String.format("%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format("%d:%02d", minutes, seconds)
        }
    }

    /** Formats milliseconds with tenths: `m:ss.t`. */
    fun precise(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val tenths = (clamped % 1000) / 100
        return "${timeline(clamped)}.$tenths"
    }
}

/** Linear interpolation helpers used by zoom/pan and fades. */
object Mathx {

    fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    fun clamp01(v: Float): Float = v.coerceIn(0f, 1f)

    fun smoothstep(t: Float): Float {
        val x = clamp01(t)
        return x * x * (3f - 2f * x)
    }
}
