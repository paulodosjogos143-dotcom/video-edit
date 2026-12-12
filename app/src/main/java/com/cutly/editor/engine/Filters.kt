package com.cutly.editor.engine

import androidx.media3.common.Effect
import androidx.media3.effect.Brightness
import androidx.media3.effect.Contrast
import androidx.media3.effect.HslAdjustment
import androidx.media3.effect.RgbAdjustment
import androidx.media3.effect.RgbFilter
import com.cutly.core.model.Adjustments
import com.cutly.core.model.FilterId

/**
 * Maps CUTLY filter presets and manual adjustments to media3 video effects.
 * The exact same list is used for preview and export.
 */
object Filters {

    /** Base adjustments baked into each preset. */
    private data class Preset(val adjustments: Adjustments = Adjustments(), val grayscale: Boolean = false)

    private val presets: Map<FilterId, Preset> = mapOf(
        FilterId.ORIGINAL to Preset(),
        FilterId.VIVID to Preset(Adjustments(saturation = 25, contrast = 15)),
        FilterId.WARM to Preset(Adjustments(warmth = 30, saturation = 8)),
        FilterId.COOL to Preset(Adjustments(warmth = -30, brightness = 3)),
        FilterId.MONO to Preset(grayscale = true),
        FilterId.SEPIA to Preset(Adjustments(brightness = 6, warmth = 55), grayscale = true),
        FilterId.CINEMATIC to Preset(Adjustments(contrast = 20, saturation = -8, warmth = 10, brightness = -4)),
        FilterId.PUNCH to Preset(Adjustments(contrast = 30, saturation = 15)),
        FilterId.MATTE to Preset(Adjustments(contrast = -18, brightness = 8, saturation = -12)),
        FilterId.BW_SOFT to Preset(Adjustments(contrast = -10, brightness = 6), grayscale = true),
    )

    fun presetAdjustments(id: FilterId): Adjustments = presets[id]?.adjustments ?: Adjustments()

    fun isGrayscale(id: FilterId): Boolean = presets[id]?.grayscale == true

    /**
     * Builds the ordered effect chain for a clip: preset first, then the
     * user's manual adjustments.
     */
    fun effectsFor(filter: FilterId, adjustments: Adjustments): List<Effect> {
        val preset = presets[filter] ?: Preset()
        val out = ArrayList<Effect>(6)
        appendColorEffects(out, preset.adjustments)
        if (preset.grayscale) out.add(RgbFilter.createGrayscaleFilter())
        appendColorEffects(out, adjustments.clamped())
        return out
    }

    private fun appendColorEffects(out: MutableList<Effect>, a: Adjustments) {
        if (a.isNeutral()) return
        if (a.brightness != 0) {
            out.add(Brightness(a.brightness / 100f))
        }
        if (a.contrast != 0) {
            out.add(Contrast(a.contrast / 100f))
        }
        if (a.saturation != 0) {
            out.add(
                HslAdjustment.Builder()
                    .adjustSaturation(a.saturation.toFloat())
                    .build()
            )
        }
        if (a.warmth != 0) {
            val delta = a.warmth / 200f
            out.add(
                RgbAdjustment.Builder()
                    .setRedScale(1f + delta)
                    .setGreenScale(1f)
                    .setBlueScale(1f - delta)
                    .build()
            )
        }
    }

    /** Filter labels used by the UI (kept in PT-BR here to avoid R churn). */
    fun labelOf(id: FilterId): String = when (id) {
        FilterId.ORIGINAL -> "Original"
        FilterId.VIVID -> "Vívido"
        FilterId.WARM -> "Quente"
        FilterId.COOL -> "Frio"
        FilterId.MONO -> "Preto e branco"
        FilterId.SEPIA -> "Sépia"
        FilterId.CINEMATIC -> "Cinema"
        FilterId.PUNCH -> "Impacto"
        FilterId.MATTE -> "Fosco"
        FilterId.BW_SOFT -> "PB suave"
    }
}
