package com.cutly.editor.engine

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.Size
import androidx.media3.effect.OverlayEffect
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import com.cutly.core.model.Clip
import com.cutly.core.model.ClipKind
import com.cutly.core.model.LayerSpec
import com.cutly.core.model.Project
import com.cutly.core.timeline.SequencePlanner
import com.cutly.editor.media.PcmDecoder
import android.net.Uri

/**
 * Turns a CUTLY project into a media3 [Composition] used identically by the
 * preview player and the export transformer (WYSIWYG).
 *
 * Sequence layout (index 0 renders on top and drives output timing):
 *   [video layer 0 .. n-1] [main] [transition partner?] [audio layers...]
 */
class CompositionFactory(private val context: Context) {

    private companion object {
        const val MAX_LAYER_SEQUENCES = 4
    }

    data class Built(
        val composition: Composition,
        val plan: SequencePlanner.Plan,
        val outputWidth: Int,
        val outputHeight: Int,
        val mainIndex: Int,
        val layerCount: Int,
    )

    private class ConstantSpeed(private val speed: Float) : SpeedProvider {
        override fun getSpeed(timeUs: Long): Float = speed
        override fun getNextSpeedChangeTimeUs(timeUs: Long): Long = C.TIME_UNSET
    }

    suspend fun build(
        project: Project,
        outputWidth: Int,
        outputHeight: Int,
        includeAudio: Boolean,
        exportFps: Int? = null,
    ): Built {
        val mainClips = project.mainTrack()?.clips ?: emptyList()
        val layerClips = project.tracks
            .filter { it.kind == com.cutly.core.model.TrackKind.LAYER }
            .flatMap { it.clips }
            .sortedBy { it.startMs }
        val videoLayerClips = layerClips.filter { it.kind == ClipKind.VIDEO }

        val layerCount = videoLayerClips.size.coerceAtMost(MAX_LAYER_SEQUENCES)
        val plan = SequencePlanner.plan(mainClips, layerCount)

        // Display sizes (rotation applied) for every media clip.
        val sizes = HashMap<Clip, Pair<Int, Int>>()
        val allMediaClips = mainClips.filter { it.kind == ClipKind.VIDEO } + videoLayerClips
        for (clip in allMediaClips) {
            val uri = clip.uri ?: continue
            if (sizes.containsKey(clip)) continue
            val meta = PcmDecoder.readVideoMeta(context, Uri.parse(uri)) ?: continue
            sizes[clip] = if (meta.rotation % 180 == 90) {
                meta.height to meta.width
            } else {
                meta.width to meta.height
            }
        }

        val sequences = ArrayList<EditedMediaItemSequence>()
        val sourceSizes = HashMap<Int, ArrayList<CutlyCompositorSettings.SizedRange>>()
        val layerSpecs = HashMap<Int, LayerSpec>()

        // ---- Video layers (picture-in-picture) ----
        for ((index, clip) in videoLayerClips.withIndex()) {
            val (w, h) = sizes[clip] ?: (1280 to 720)
            val builder = EditedMediaItemSequence.Builder(
                setOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO),
            )
            val spec = clip.layer ?: LayerSpec()
            builder.addGap(clip.startMs * 1000L)
            builder.addItem(editedItem(clip, spec, w, h, null, includeAudio, false))
            val remaining = project.totalDurationMs() - clip.startMs - clip.effectiveDurationMs()
            if (remaining > 0) builder.addGap(remaining * 1000L)
            sequences.add(builder.build())
            sourceSizes[index] = arrayListOf(
                CutlyCompositorSettings.SizedRange(
                    clip.startMs,
                    clip.startMs + clip.effectiveDurationMs(),
                    w,
                    h,
                ),
            )
            layerSpecs[index] = spec
        }

        val mainIndex = layerCount
        val partnerIndex = mainIndex + 1

        // ---- Main sequence ----
        val mainBuilder = EditedMediaItemSequence.Builder(
            setOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO),
        )
        val mainRanges = ArrayList<CutlyCompositorSettings.SizedRange>()
        for (seg in plan.segmentsForSequence(mainIndex)) {
            val clip = mainClips.firstOrNull { it.id == seg.clipId } ?: continue
            if (isOverlayClip(clip)) {
                mainBuilder.addGap(seg.durationMs * 1000L)
                continue
            }
            val (w, h) = sizes[clip] ?: (1280 to 720)
            mainBuilder.addItem(
                editedItem(clip, clip.layer, w, h, seg, includeAudio, exportFps != null, exportFps),
            )
            mainRanges.add(
                CutlyCompositorSettings.SizedRange(seg.startMs, seg.startMs + seg.durationMs, w, h),
            )
        }
        sequences.add(mainBuilder.build())
        sourceSizes[mainIndex] = mainRanges

        // ---- Transition partner sequence ----
        if (!plan.singleSequence) {
            val partnerBuilder = EditedMediaItemSequence.Builder(
                setOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO),
            )
            val partnerRanges = ArrayList<CutlyCompositorSettings.SizedRange>()
            for (seg in plan.segmentsForSequence(partnerIndex)) {
                val clip = mainClips.firstOrNull { it.id == seg.clipId } ?: continue
                val (w, h) = sizes[clip] ?: (1280 to 720)
                partnerBuilder.addItem(
                    editedItem(clip, clip.layer, w, h, seg, includeAudio, exportFps != null, exportFps),
                )
                partnerRanges.add(
                    CutlyCompositorSettings.SizedRange(
                        seg.startMs,
                        seg.startMs + seg.durationMs,
                        w,
                        h,
                    ),
                )
            }
            sequences.add(partnerBuilder.build())
            sourceSizes[partnerIndex] = partnerRanges
        }

        // ---- Audio layers (music / voice-over) ----
        val audioClips = project.tracks
            .filter { it.kind == com.cutly.core.model.TrackKind.AUDIO && !it.muted }
            .flatMap { track -> track.clips.map { it to track } }
            .filter { (clip, _) -> clip.kind == ClipKind.AUDIO && !clip.muted && includeAudio }
            .sortedBy { (clip, _) -> clip.startMs }
        for ((clip, _) in audioClips) {
            val builder = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO))
            builder.addGap(clip.startMs * 1000L)
            builder.addItem(editedItem(clip, null, 0, 0, null, includeAudio, false))
            val remaining = project.totalDurationMs() - clip.startMs - clip.effectiveDurationMs()
            if (remaining > 0) builder.addGap(remaining * 1000L)
            sequences.add(builder.build())
        }

        // ---- Composition-level overlays (text + image stickers) ----
        val overlays = buildOverlays(project, plan, mainClips, layerCount)
        val effects = if (overlays.isEmpty()) {
            null
        } else {
            OverlayEffect(overlays)
        }

        val settings = CutlyCompositorSettings(
            outputWidth = outputWidth,
            outputHeight = outputHeight,
            plan = plan,
            mainIndex = mainIndex,
            partnerIndex = partnerIndex,
            sourceSizes = sourceSizes,
            layerSpecs = layerSpecs,
        )

        val builder = Composition.Builder(sequences)
            .setVideoCompositorSettings(settings)
            .experimentalSetForceAudioTrack(true)
        if (effects != null) {
            builder.setEffects(
                androidx.media3.transformer.Effects(
                    emptyList<AudioProcessor>(),
                    listOf<Effect>(effects),
                ),
            )
        }

        return Built(
            composition = builder.build(),
            plan = plan,
            outputWidth = outputWidth,
            outputHeight = outputHeight,
            mainIndex = mainIndex,
            layerCount = layerCount,
        )
    }

    private fun isOverlayClip(clip: Clip): Boolean =
        clip.kind == ClipKind.TEXT || clip.kind == ClipKind.IMAGE

    private fun editedItem(
        clip: Clip,
        layer: LayerSpec?,
        sourceWidth: Int,
        sourceHeight: Int,
        segment: SequencePlanner.PlannedSegment?,
        includeAudio: Boolean,
        setFps: Boolean,
        fps: Int? = null,
    ): EditedMediaItem {
        val sourceIn = segment?.sourceInMs ?: clip.trimInMs
        val sourceOut = segment?.sourceOutMs ?: clip.trimOutMs
        val mediaItem = MediaItem.Builder()
            .setUri(clip.uri)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(sourceIn)
                    .setEndPositionMs(sourceOut)
                    .build(),
            )
            .build()

        val presentationDuration = (segment?.durationMs ?: clip.effectiveDurationMs())
            .coerceAtLeast(1L)

        val videoEffects = ArrayList<Effect>()
        videoEffects.addAll(
            Filters.effectsFor(clip.filter, clip.adjustments),
        )
        if (clip.rotationDeg != 0) {
            videoEffects.add(
                androidx.media3.effect.ScaleAndRotateTransformation.Builder()
                    .setRotationDegrees(clip.rotationDeg.toFloat())
                    .build(),
            )
        }
        KenBurnsTransformation.createOrNull(
            segment?.startMs ?: clip.startMs,
            presentationDuration,
            clip.zoom,
        )?.let { videoEffects.add(it) }

        val audioProcessors = ArrayList<AudioProcessor>()
        if (includeAudio && !clip.muted && (clip.kind == ClipKind.VIDEO || clip.kind == ClipKind.AUDIO)) {
            audioProcessors.add(
                GainAudioProcessor(
                    durationMs = presentationDuration,
                    fadeInMs = segment?.audioFadeInMs ?: clip.fadeInMs,
                    fadeOutMs = segment?.audioFadeOutMs ?: clip.fadeOutMs,
                    baseGain = clip.volume,
                ),
            )
        }

        val itemBuilder = EditedMediaItem.Builder(mediaItem)
            .setEffects(
                androidx.media3.transformer.Effects(audioProcessors, videoEffects),
            )
            .setSpeed(ConstantSpeed(clip.speed))
            .setRemoveAudio(!includeAudio || clip.muted)
        if (setFps && fps != null) {
            itemBuilder.setFrameRate(fps)
        }
        return itemBuilder.build()
    }

    private fun buildOverlays(
        project: Project,
        plan: SequencePlanner.Plan,
        mainClips: List<Clip>,
        layerCount: Int,
    ): List<androidx.media3.effect.TextureOverlay> {
        val out = ArrayList<androidx.media3.effect.TextureOverlay>()

        // Text/image clips on the main track: window comes from the plan.
        for (seg in plan.segments) {
            if (seg.sequenceIndex != layerCount) continue
            val clip = mainClips.firstOrNull { it.id == seg.clipId } ?: continue
            val start = seg.startMs
            val end = seg.startMs + seg.durationMs
            when (clip.kind) {
                ClipKind.TEXT -> clip.text?.let { out.add(OverlayFactory.forText(it, start, end)) }
                ClipKind.IMAGE -> clip.imageUri?.let { uri ->
                    out.add(
                        OverlayFactory.forImage(
                            context,
                            uri,
                            clip.layer ?: LayerSpec(),
                            clip.rotationDeg,
                            start,
                            end,
                        ),
                    )
                }
                else -> Unit
            }
        }

        // Stickers on layer tracks (text/image kind).
        for (track in project.tracks) {
            if (track.kind != com.cutly.core.model.TrackKind.LAYER) continue
            for (clip in track.clips) {
                val start = clip.startMs
                val end = start + clip.effectiveDurationMs()
                when (clip.kind) {
                    ClipKind.TEXT -> clip.text?.let { out.add(OverlayFactory.forText(it, start, end)) }
                    ClipKind.IMAGE -> clip.imageUri?.let { uri ->
                        out.add(
                            OverlayFactory.forImage(
                                context,
                                uri,
                                clip.layer ?: LayerSpec(),
                                clip.rotationDeg,
                                start,
                                end,
                            ),
                        )
                    }
                    else -> Unit
                }
            }
        }
        return out
    }
}
