package com.cutly.core.timeline

import com.cutly.core.model.Clip
import com.cutly.core.model.TransitionType

/**
 * Plans how main-track clips are distributed across media3 sequences for
 * preview and export.
 *
 * media3's `Composition` composites multiple `EditedMediaItemSequence`s:
 * sequence 0 is rendered on top and acts as the primary (timing) input.
 * Consecutive clips that overlap because of a transition must live in
 * different sequences, so this planner alternates clips across the main
 * sequence (index 0 when no video layers exist, index 1 otherwise) and a
 * dedicated "partner" sequence that only carries the head segment of incoming
 * clips plus transparent gaps everywhere else.
 *
 * Timeline construction (left to right):
 *   - Clip i occupies the composition interval [S_i, E_i] with
 *     S_0 = 0, E_i = E_{i-1} + dur_i - H_i, where H_i is the incoming
 *     transition head that is co-shown with clip i-1's tail.
 *   - The main sequence holds each clip's body [E_{i-1}, E_i].
 *   - The partner sequence holds heads [E_{i-1} - H_i, E_{i-1}].
 *   - H_i is clamped so partner heads can never collide.
 *
 * Everything here is pure math over millisecond values and is unit tested.
 */
object SequencePlanner {

    /** One planned presentation of a clip (possibly a split part of it). */
    data class PlannedSegment(
        val clipId: String,
        /** 0 = main sequence, 1 = partner sequence. */
        val sequenceIndex: Int,
        /** Start on the composition timeline. */
        val startMs: Long,
        /** Timeline duration of this segment. */
        val durationMs: Long,
        /** Source window (relative to the original media). */
        val sourceInMs: Long,
        val sourceOutMs: Long,
        /** True when the segment only exists because of an incoming transition. */
        val isTransitionHead: Boolean,
        /** Audio fade applied to this segment (crossfade / click prevention). */
        val audioFadeInMs: Long,
        val audioFadeOutMs: Long,
        /** Visual fade-out window start inside this segment (composition time), or null. */
        val visualFadeOutStartMs: Long?,
    )

    data class TransitionWindow(
        val type: TransitionType,
        /** Composition-time window during which the transition happens. */
        val startMs: Long,
        val endMs: Long,
        val outgoingClipId: String,
        val incomingClipId: String,
        /** Index of the sequence holding the outgoing clip. */
        val outgoingSequence: Int,
        /** Index of the sequence holding the incoming (head) clip. */
        val incomingSequence: Int,
    )

    data class Plan(
        val segments: List<PlannedSegment>,
        val transitions: List<TransitionWindow>,
        /** True when a single sequence suffices (no overlapping content). */
        val singleSequence: Boolean,
    ) {
        fun segmentsForSequence(index: Int): List<PlannedSegment> =
            segments.filter { it.sequenceIndex == index }
    }

    /** Micro fade used on hard cuts to avoid audio clicks. */
    const val CLICK_PREVENT_FADE_MS = 10L

    private const val MAIN_SEQ = 0
    private const val PARTNER_SEQ = 1

    /**
     * @param clips main-track clips in timeline order
     * @param layerSequenceCount how many video-layer sequences occupy the top
     *        of the stack (shifting main to index [layerSequenceCount])
     */
    fun plan(clips: List<Clip>, layerSequenceCount: Int = 0): Plan {
        val hasLayers = layerSequenceCount > 0
        if (clips.isEmpty()) {
            return Plan(emptyList(), emptyList(), singleSequence = !hasLayers)
        }

        val mainIndex = MAIN_SEQ + layerSequenceCount
        val partnerIndex = mainIndex + 1

        // Effective requested transition durations between clip i and i+1.
        val requested = LongArray(clips.size - 1)
        var anyTransition = false
        for (i in 0 until clips.size - 1) {
            val spec = clips[i].transition
            val d = spec.effectiveDuration(clips[i].effectiveDurationMs(), clips[i + 1].effectiveDurationMs())
            requested[i] = if (d > 0 && spec.type != TransitionType.NONE) d else 0L
            if (requested[i] > 0) anyTransition = true
        }

        if (!anyTransition) {
            val segments = ArrayList<PlannedSegment>()
            var t = 0L
            for (clip in clips) {
                val dur = clip.effectiveDurationMs()
                segments.add(
                    PlannedSegment(
                        clipId = clip.id,
                        sequenceIndex = mainIndex,
                        startMs = t,
                        durationMs = dur,
                        sourceInMs = clip.trimInMs,
                        sourceOutMs = clip.trimOutMs,
                        isTransitionHead = false,
                        audioFadeInMs = maxOf(clip.fadeInMs, CLICK_PREVENT_FADE_MS),
                        audioFadeOutMs = maxOf(clip.fadeOutMs, CLICK_PREVENT_FADE_MS),
                        visualFadeOutStartMs = null,
                    )
                )
                t += dur
            }
            return Plan(segments, emptyList(), singleSequence = !hasLayers)
        }

        val segments = ArrayList<PlannedSegment>()
        val transitions = ArrayList<TransitionWindow>()

        // Sequential pass: compute clamped heads, main bodies and partner heads.
        val bodyStart = LongArray(clips.size)
        val bodyDur = LongArray(clips.size)
        val headDur = LongArray(clips.size) // incoming head of clip i (0 for i = 0)

        var cursor = 0L
        var prevBody = 0L
        for (i in clips.indices) {
            var incoming = if (i > 0) requested[i - 1] else 0L
            if (incoming > 0 && i > 0) {
                // A head can never be longer than the previous clip's body,
                // which guarantees partner sequence items never overlap.
                incoming = incoming.coerceAtMost(prevBody)
                if (incoming < 1) incoming = 0L
            }
            headDur[i] = incoming
            val dur = clips[i].effectiveDurationMs()
            bodyStart[i] = cursor
            bodyDur[i] = dur - incoming
            if (bodyDur[i] < 1) bodyDur[i] = 1
            cursor += bodyDur[i]
            prevBody = bodyDur[i]
        }

        // Partner sequence: heads of incoming clips.
        for (i in 1 until clips.size) {
            val h = headDur[i]
            if (h <= 0) continue
            val clip = clips[i]
            val headStart = bodyStart[i] - h
            val headEnd = bodyStart[i]
            segments.add(
                PlannedSegment(
                    clipId = clip.id,
                    sequenceIndex = partnerIndex,
                    startMs = headStart,
                    durationMs = h,
                    sourceInMs = clip.trimInMs,
                    sourceOutMs = clip.trimInMs + Math.round(h * clip.speed),
                    isTransitionHead = true,
                    audioFadeInMs = if (clips[i - 1].transition.type == TransitionType.FADE_BLACK) {
                        h
                    } else {
                        h // dissolve: incoming fades in across the whole head
                    },
                    audioFadeOutMs = 0L,
                    visualFadeOutStartMs = null,
                )
            )
            transitions.add(
                TransitionWindow(
                    type = clips[i - 1].transition.type,
                    startMs = headStart,
                    endMs = headEnd,
                    outgoingClipId = clips[i - 1].id,
                    incomingClipId = clip.id,
                    outgoingSequence = mainIndex,
                    incomingSequence = partnerIndex,
                )
            )
        }

        // Main sequence: bodies of every clip.
        for (i in clips.indices) {
            val clip = clips[i]
            val incoming = headDur[i]
            val bodyStartMs = bodyStart[i]
            val bodyDurMs = bodyDur[i]
            val outgoingTransition = if (i < requested.size && requested[i] > 0 && headDur[i + 1] > 0) {
                headDur[i + 1]
            } else 0L

            val sourceIn = clip.trimInMs + Math.round(incoming * clip.speed)
            val sourceOut = clip.trimInMs + Math.round((incoming + bodyDurMs) * clip.speed)
            val fadeOutStart = if (outgoingTransition > 0) bodyStartMs + bodyDurMs - outgoingTransition else null

            segments.add(
                PlannedSegment(
                    clipId = clip.id,
                    sequenceIndex = mainIndex,
                    startMs = bodyStartMs,
                    durationMs = bodyDurMs,
                    sourceInMs = sourceIn,
                    sourceOutMs = minOf(sourceOut, clip.trimOutMs),
                    isTransitionHead = false,
                    audioFadeInMs = if (incoming > 0) CLICK_PREVENT_FADE_MS else maxOf(clip.fadeInMs, CLICK_PREVENT_FADE_MS),
                    audioFadeOutMs = if (outgoingTransition > 0) outgoingTransition else maxOf(clip.fadeOutMs, CLICK_PREVENT_FADE_MS),
                    visualFadeOutStartMs = fadeOutStart,
                )
            )
        }

        segments.sortBy { it.startMs }
        return Plan(segments, transitions, singleSequence = false)
    }

    /**
     * Visual alpha of the outgoing clip of a transition at composition time
     * [timeMs]. Returns 1 when no transition is active for [clipId] at that time.
     */
    fun outgoingAlpha(plan: Plan, clipId: String, timeMs: Long): Float {
        for (window in plan.transitions) {
            if (window.outgoingClipId != clipId) continue
            if (timeMs < window.startMs || timeMs > window.endMs) continue
            val span = (window.endMs - window.startMs).coerceAtLeast(1L)
            val progress = (timeMs - window.startMs).toFloat() / span
            return when (window.type) {
                TransitionType.DISSOLVE -> 1f - progress
                TransitionType.FADE_BLACK -> if (progress < 0.5f) 1f - progress * 2f else 0f
                TransitionType.SLIDE_LEFT, TransitionType.SLIDE_RIGHT -> 1f
                TransitionType.NONE -> 1f
            }
        }
        return 1f
    }

    /**
     * Alpha of the incoming (partner) clip of a transition at composition time
     * [timeMs]. Returns -1 when the time is not inside a transition for [clipId].
     */
    fun incomingAlpha(plan: Plan, clipId: String, timeMs: Long): Float {
        for (window in plan.transitions) {
            if (window.incomingClipId != clipId) continue
            if (timeMs < window.startMs || timeMs > window.endMs) continue
            val span = (window.endMs - window.startMs).coerceAtLeast(1L)
            val progress = (timeMs - window.startMs).toFloat() / span
            return when (window.type) {
                // The incoming clip is drawn underneath at full opacity; only the
                // outgoing clip fades, which yields an exact linear cross-dissolve
                // with "over" blending.
                TransitionType.DISSOLVE -> 1f
                TransitionType.FADE_BLACK -> if (progress < 0.5f) 0f else (progress - 0.5f) * 2f
                TransitionType.SLIDE_LEFT, TransitionType.SLIDE_RIGHT -> 1f
                TransitionType.NONE -> 1f
            }
        }
        return -1f
    }

    /**
     * Horizontal offset (in canvas widths) applied to the outgoing clip during
     * a slide transition, for compositor anchor animation. Returns 0 otherwise.
     */
    fun outgoingSlideOffset(plan: Plan, clipId: String, timeMs: Long): Float {
        for (window in plan.transitions) {
            if (window.outgoingClipId != clipId) continue
            if (timeMs < window.startMs || timeMs > window.endMs) continue
            if (window.type != TransitionType.SLIDE_LEFT && window.type != TransitionType.SLIDE_RIGHT) return 0f
            val span = (window.endMs - window.startMs).coerceAtLeast(1L)
            val progress = (timeMs - window.startMs).toFloat() / span
            val direction = if (window.type == TransitionType.SLIDE_LEFT) -1f else 1f
            return direction * progress
        }
        return 0f
    }
}
