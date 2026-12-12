package com.cutly.editor.engine

import androidx.media3.common.util.Size
import androidx.media3.common.OverlaySettings
import androidx.media3.common.VideoCompositorSettings
import androidx.media3.effect.StaticOverlaySettings
import com.cutly.core.timeline.SequencePlanner
import com.cutly.core.model.LayerSpec

/**
 * Composition-level compositor settings: a fixed output canvas and
 * time-resolved transforms for every input.
 *
 * Responsibilities:
 *  - letterbox the main track (and transition partner) into the output;
 *  - scale/anchor layer sequences (picture-in-picture);
 *  - resolve crossfade/slide alpha for transitions;
 *  - keep gap (blank) frames fully transparent.
 */
class CutlyCompositorSettings(
    private val outputWidth: Int,
    private val outputHeight: Int,
    private val plan: SequencePlanner.Plan,
    private val mainIndex: Int,
    private val partnerIndex: Int,
    /** inputId -> source display sizes (rotation applied) per active window. */
    private val sourceSizes: Map<Int, List<SizedRange>>,
    /** inputId -> layer transform for video-layer inputs. */
    private val layerSpecs: Map<Int, LayerSpec>,
) : VideoCompositorSettings {

    data class SizedRange(val startMs: Long, val endMs: Long, val width: Int, val height: Int) {
        fun contains(t: Long) = t >= startMs && t < endMs
    }

    override fun getOverlaySettings(inputId: Int, timeUs: Long): OverlaySettings {
        val t = timeUs / 1000
        val size = sourceSizes[inputId]?.firstOrNull { it.contains(t) }
            ?: return invisible()

        val layer = layerSpecs[inputId]
        return if (layer != null) {
            layerSettings(layer, size)
        } else {
            trackSettings(inputId, size, t)
        }
    }

    override fun getOutputSize(inputSizes: List<Size>): Size = Size(outputWidth, outputHeight)

    private fun invisible(): OverlaySettings =
        StaticOverlaySettings.Builder().setAlphaScale(0f).build()

    private fun layerSettings(layer: LayerSpec, size: SizedRange): OverlaySettings {
        // Uniform scale so the layer keeps its aspect while occupying the
        // requested fraction of the canvas width.
        val targetW = layer.widthFrac * outputWidth
        val scale = if (size.width > 0) targetW / size.width.toFloat() else 1f
        val anchorX = (layer.cx * 2f - 1f).coerceIn(-1f, 1f)
        val anchorY = (1f - layer.cy * 2f).coerceIn(-1f, 1f)
        return StaticOverlaySettings.Builder()
            .setScale(scale, scale)
            .setBackgroundFrameAnchor(anchorX, anchorY)
            .setAlphaScale(layer.alpha.coerceIn(0f, 1f))
            .build()
    }

    private fun trackSettings(inputId: Int, size: SizedRange, t: Long): OverlaySettings {
        val fit = minOf(
            outputWidth / size.width.toFloat(),
            outputHeight / size.height.toFloat(),
        )
        var alpha = 1f
        var slideX = 0f

        if (inputId == partnerIndex) {
            alpha = SequencePlanner.incomingAlpha(plan, clipIdOf(inputId, t), t)
        } else {
            val clipId = clipIdOf(inputId, t)
            alpha = SequencePlanner.outgoingAlpha(plan, clipId, t)
            slideX = SequencePlanner.outgoingSlideOffset(plan, clipId, t)
        }
        if (alpha <= 0f) return invisible()

        val builder = StaticOverlaySettings.Builder()
            .setScale(fit, fit)
            .setAlphaScale(alpha.coerceIn(0f, 1f))
        if (slideX != 0f) {
            builder.setBackgroundFrameAnchor((slideX * 2f).coerceIn(-2f, 2f), 0f)
        }
        return builder.build()
    }

    private fun clipIdOf(inputId: Int, t: Long): String =
        plan.segments
            .firstOrNull {
                it.sequenceIndex == inputId &&
                    t >= it.startMs &&
                    t < it.startMs + it.durationMs
            }
            ?.clipId ?: ""
}
