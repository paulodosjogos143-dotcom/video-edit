package com.cutly.editor.engine

import android.graphics.Matrix
import androidx.media3.common.util.Size
import androidx.media3.effect.MatrixTransformation
import com.cutly.core.model.ZoomSpec
import com.cutly.core.util.Mathx

/**
 * Ken Burns style zoom/pan applied to a clip segment. The transformation is
 * evaluated against composition timestamps, so it matches what the user sees
 * on the timeline in both preview and export.
 */
class KenBurnsTransformation(
    private val startMs: Long,
    private val durationMs: Long,
    private val zoom: ZoomSpec,
) : MatrixTransformation {

    private val matrix = Matrix()

    override fun getMatrix(presentationTimeUs: Long): Matrix {
        val timeMs = presentationTimeUs / 1000
        val progress = if (durationMs <= 0) {
            0f
        } else {
            ((timeMs - startMs).toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        }
        val t = Mathx.smoothstep(progress)
        val scale = Mathx.lerp(zoom.startScale, zoom.endScale, t).coerceAtLeast(0.05f)
        val panX = Mathx.lerp(zoom.startPanX, zoom.endPanX, t)
        val panY = Mathx.lerp(zoom.startPanY, zoom.endPanY, t)

        // Pan offsets are a fraction of the overscan created by the zoom, so
        // the frame edge never enters the picture for scales >= 1.
        val tx = panX * (scale - 1f)
        val ty = panY * (scale - 1f)

        matrix.reset()
        matrix.setScale(scale, scale)
        matrix.postTranslate(tx, ty)
        return matrix
    }

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean = zoom.isIdentity()

    override fun configure(inputWidth: Int, inputHeight: Int): Size = Size(inputWidth, inputHeight)

    companion object {
        fun createOrNull(startMs: Long, durationMs: Long, zoom: ZoomSpec): KenBurnsTransformation? =
            if (zoom.isIdentity()) null else KenBurnsTransformation(startMs, durationMs, zoom)
    }
}
