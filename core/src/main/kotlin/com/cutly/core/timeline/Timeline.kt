package com.cutly.core.timeline

import com.cutly.core.model.Clip
import com.cutly.core.model.ClipKind
import com.cutly.core.model.Project
import com.cutly.core.model.Track
import com.cutly.core.model.TrackKind
import com.cutly.core.model.TransitionSpec

/**
 * Immutable timeline operations over a [Project].
 *
 * Main-track video clips are contiguous by construction: their order defines
 * their positions, so insert/delete/trim automatically ripple. Layer and audio
 * tracks store explicit start positions and may overlap or gap freely.
 */
object Timeline {

    const val MIN_CLIP_MS = 100L

    // -------------------------------------------------------------------------
    // Lookups & geometry
    // -------------------------------------------------------------------------

    /** Absolute start of each clip on the main track, in clip order. */
    fun mainClipStarts(project: Project): List<Long> {
        val main = project.mainTrack() ?: return emptyList()
        val starts = ArrayList<Long>(main.clips.size)
        var t = 0L
        for (clip in main.clips) {
            starts.add(t)
            t += clip.effectiveDurationMs()
        }
        return starts
    }

    fun mainStartOf(project: Project, clipId: String): Long? {
        val main = project.mainTrack() ?: return null
        val starts = mainClipStarts(project)
        val index = main.clips.indexOfFirst { it.id == clipId }
        return if (index >= 0) starts[index] else null
    }

    fun clipStartOnTrack(track: Track, clipId: String): Long? {
        if (track.kind != TrackKind.VIDEO) {
            val i = track.clips.indexOfFirst { it.id == clipId }
            return if (i >= 0) track.clips[i].startMs else null
        }
        var t = 0L
        for (clip in track.clips) {
            if (clip.id == clipId) return t
            t += clip.effectiveDurationMs()
        }
        return null
    }

    /** Total duration of the main track (the primary timeline length). */
    fun mainDurationMs(project: Project): Long =
        project.mainTrack()?.clips?.sumOf { it.effectiveDurationMs() } ?: 0L

    /** Clip on the main track covering [timeMs], or null. */
    fun mainClipAt(project: Project, timeMs: Long): Clip? {
        val main = project.mainTrack() ?: return null
        var t = 0L
        for (clip in main.clips) {
            val end = t + clip.effectiveDurationMs()
            if (timeMs in t until end) return clip
            t = end
        }
        return null
    }

    fun indexOfClip(track: Track, clipId: String): Int = track.clips.indexOfFirst { it.id == clipId }

    // -------------------------------------------------------------------------
    // Project mutation helpers
    // -------------------------------------------------------------------------

    fun replaceTrack(project: Project, track: Track): Project =
        project.copy(tracks = project.tracks.map { if (it.id == track.id) track else it })

    fun replaceClip(project: Project, clipId: String, transform: (Clip) -> Clip): Project {
        for (track in project.tracks) {
            val index = track.clips.indexOfFirst { it.id == clipId }
            if (index >= 0) {
                val newClips = track.clips.toMutableList()
                newClips[index] = transform(newClips[index])
                return replaceTrack(project, track.copy(clips = newClips))
            }
        }
        return project
    }

    fun withUpdatedTimestamp(project: Project, nowMs: Long): Project =
        project.copy(updatedAtMs = nowMs)

    /**
     * Recomputes derived fields: media clip durations from their source
     * windows, main-track start positions and clamped values. Called after
     * load and after any external mutation.
     */
    fun normalize(project: Project): Project {
        val tracks = project.tracks.map { track ->
            val clips = track.clips.map { clip ->
                when (clip.kind) {
                    ClipKind.VIDEO, ClipKind.AUDIO -> {
                        val dur = clip.effectiveDurationMs()
                        clip.copy(
                            durationMs = dur,
                            speed = clip.speed.coerceIn(0.1f, 8f),
                            volume = clip.volume.coerceIn(0f, 2f),
                            fadeInMs = clip.fadeInMs.coerceIn(0L, dur),
                            fadeOutMs = clip.fadeOutMs.coerceIn(0L, dur),
                            startMs = if (track.kind == TrackKind.VIDEO) 0L else clip.startMs,
                            transition = if (track.kind == TrackKind.VIDEO) clip.transition else TransitionSpec(),
                        )
                    }
                    else -> clip.copy(
                        durationMs = clip.durationMs.coerceAtLeast(MIN_CLIP_MS),
                        startMs = if (track.kind == TrackKind.VIDEO) 0L else clip.startMs,
                        transition = if (track.kind == TrackKind.VIDEO) clip.transition else TransitionSpec(),
                    )
                }
            }
            track.copy(clips = clips)
        }
        return project.copy(tracks = tracks)
    }

    // -------------------------------------------------------------------------
    // Main track editing
    // -------------------------------------------------------------------------

    /** Inserts [clip] at [index] on the main track (ripple). */
    fun insertOnMain(project: Project, index: Int, clip: Clip): Project {
        val main = project.mainTrack() ?: return addMainTrack(project, clip)
        val clamped = index.coerceIn(0, main.clips.size)
        val clips = main.clips.toMutableList()
        clips.add(clamped, clip.copy(startMs = 0L, durationMs = clip.effectiveDurationMs()))
        return replaceTrack(project, main.copy(clips = clips))
    }

    private fun addMainTrack(project: Project, clip: Clip): Project {
        val track = Track(id = newTrackId(project), kind = TrackKind.VIDEO, name = "Principal",
            clips = listOf(clip.copy(startMs = 0L)))
        return project.copy(tracks = listOf(track) + project.tracks)
    }

    /** Appends to the end of the main track. */
    fun appendOnMain(project: Project, clip: Clip): Project =
        insertOnMain(project, project.mainTrack()?.clips?.size ?: 0, clip)

    /** Removes a main-track clip (ripple delete). Returns the removed clip and its start. */
    fun removeFromMain(project: Project, clipId: String): Pair<Project, Clip?> {
        val main = project.mainTrack() ?: return project to null
        val index = indexOfClip(main, clipId)
        if (index < 0) return project to null
        val removed = main.clips[index]
        val clips = main.clips.toMutableList()
        clips.removeAt(index)
        return replaceTrack(project, main.copy(clips = clips)) to removed
    }

    /** Moves a main-track clip to another position (drag & drop reorder). */
    fun moveOnMain(project: Project, clipId: String, toIndex: Int): Project {
        val main = project.mainTrack() ?: return project
        val from = indexOfClip(main, clipId)
        if (from < 0) return project
        val target = toIndex.coerceIn(0, main.clips.size - 1)
        if (from == target) return project
        val clips = main.clips.toMutableList()
        val clip = clips.removeAt(from)
        clips.add(target, clip)
        return replaceTrack(project, main.copy(clips = clips))
    }

    /**
     * Splits the clip covering [timelineMs] into two clips.
     * Returns null when the split is not possible (outside the clip or too close to the edges).
     */
    fun splitMainAt(project: Project, timelineMs: Long): Project? {
        val main = project.mainTrack() ?: return project
        var t = 0L
        main.clips.forEachIndexed { index, clip ->
            val dur = clip.effectiveDurationMs()
            val end = t + dur
            if (timelineMs in t until end) {
                val offsetInClip = timelineMs - t
                if (offsetInClip < MIN_CLIP_MS || dur - offsetInClip < MIN_CLIP_MS) return null
                val (left, right) = splitClip(clip, offsetInClip) ?: return null
                val clips = main.clips.toMutableList()
                clips[index] = left
                clips.add(index + 1, right)
                return replaceTrack(project, main.copy(clips = clips))
            }
            t = end
        }
        return null
    }

    /** Splits a single clip at a local offset (ms inside the clip's timeline span). */
    fun splitClip(clip: Clip, offsetMs: Long): Pair<Clip, Clip>? {
        val dur = clip.effectiveDurationMs()
        if (offsetMs < MIN_CLIP_MS || dur - offsetMs < MIN_CLIP_MS) return null
        return when (clip.kind) {
            ClipKind.VIDEO, ClipKind.AUDIO -> {
                val sourceOffset = Math.round(offsetMs * clip.speed)
                val sourceSplit = (clip.trimInMs + sourceOffset).coerceIn(clip.trimInMs + 1, clip.trimOutMs - 1)
                if (sourceSplit - clip.trimInMs < 1 || clip.trimOutMs - sourceSplit < 1) return null
                val left = clip.copy(
                    trimOutMs = sourceSplit,
                    durationMs = clip.effectiveDurationMs(),
                    transition = clip.transition,
                    fadeInMs = clip.fadeInMs.coerceAtMost(offsetMs),
                    fadeOutMs = clip.fadeOutMs.coerceAtMost(offsetMs),
                )
                val right = clip.copy(
                    id = clip.id + "-b",
                    trimInMs = sourceSplit,
                    durationMs = clip.effectiveDurationMs(),
                    transition = TransitionSpec(),
                    fadeInMs = 0L,
                    fadeOutMs = clip.fadeOutMs,
                )
                left to right
            }
            else -> {
                val left = clip.copy(durationMs = offsetMs)
                val right = clip.copy(
                    id = clip.id + "-b",
                    startMs = clip.startMs + offsetMs,
                    durationMs = dur - offsetMs,
                    transition = TransitionSpec(),
                )
                left to right
            }
        }
    }

    /** Trims the in-point of a clip by [deltaMs] (positive = trim start forward). */
    fun trimIn(project: Project, clipId: String, deltaMs: Long): Project =
        replaceClip(project, clipId) { clip ->
            if (!clip.isMedia()) clip else {
                val minSource = Math.round(MIN_CLIP_MS * clip.speed)
                if (clip.sourceDurationMs() <= minSource) return@replaceClip clip
                val newIn = (clip.trimInMs + deltaMs).coerceIn(0L, clip.trimOutMs - minSource)
                clip.copy(
                    trimInMs = newIn,
                    fadeInMs = clip.fadeInMs.coerceAtMost(clip.effectiveDurationMs()),
                )
            }
        }.let { normalize(it) }

    /** Trims the out-point of a clip by [deltaMs] (positive = trim end backward). */
    fun trimOut(project: Project, clipId: String, deltaMs: Long): Project =
        replaceClip(project, clipId) { clip ->
            if (!clip.isMedia()) clip else {
                val minSource = Math.round(MIN_CLIP_MS * clip.speed)
                if (clip.sourceDurationMs() <= minSource) return@replaceClip clip
                val newOut = (clip.trimOutMs - deltaMs).coerceAtLeast(clip.trimInMs + minSource)
                clip.copy(
                    trimOutMs = newOut,
                    fadeOutMs = clip.fadeOutMs.coerceAtMost(clip.effectiveDurationMs()),
                )
            }
        }.let { normalize(it) }

    /** Changes playback speed and keeps the source window (timeline duration adapts). */
    fun setSpeed(project: Project, clipId: String, speed: Float): Project =
        replaceClip(project, clipId) { clip ->
            if (!clip.isMedia()) clip else clip.copy(speed = speed.coerceIn(0.1f, 8f))
        }.let { normalize(it) }

    /** Sets an explicit timeline duration for image/text clips. */
    fun setDuration(project: Project, clipId: String, durationMs: Long): Project =
        replaceClip(project, clipId) { clip ->
            if (clip.isMedia()) clip else clip.copy(durationMs = durationMs.coerceAtLeast(MIN_CLIP_MS))
        }.let { normalize(it) }

    // -------------------------------------------------------------------------
    // Layer & audio tracks
    // -------------------------------------------------------------------------

    fun addLayerClip(project: Project, clip: Clip): Pair<Project, String> {
        val trackId = newTrackId(project)
        val track = Track(id = trackId, kind = TrackKind.LAYER, name = "Camada", clips = listOf(clip))
        return project.copy(tracks = project.tracks + track) to trackId
    }

    fun addLayerClipToTrack(project: Project, trackId: String, clip: Clip): Project {
        val track = project.tracks.firstOrNull { it.id == trackId } ?: return addLayerClip(project, clip).first
        return replaceTrack(project, track.copy(clips = track.clips + clip))
    }

    fun addAudioClip(project: Project, clip: Clip): Project {
        val existing = project.audioTracks().firstOrNull()
        if (existing != null) {
            return replaceTrack(project, existing.copy(clips = existing.clips + clip))
        }
        val track = Track(id = newTrackId(project), kind = TrackKind.AUDIO, name = "Áudio", clips = listOf(clip))
        return project.copy(tracks = project.tracks + track)
    }

    fun removeClipAnywhere(project: Project, clipId: String): Project {
        val main = project.mainTrack()
        if (main != null && indexOfClip(main, clipId) >= 0) {
            return removeFromMain(project, clipId).first
        }
        val tracks = project.tracks.map { track ->
            if (track.clips.any { it.id == clipId }) {
                track.copy(clips = track.clips.filterNot { it.id == clipId })
            } else track
        }.filterNot { track -> track.kind != TrackKind.VIDEO && track.clips.isEmpty() && track.kind == TrackKind.LAYER }
        return project.copy(tracks = tracks)
    }

    /** Ripple-compacts the positions of layer and audio clips after a duration change. */
    fun compactTrack(project: Project, trackId: String): Project {
        val track = project.tracks.firstOrNull { it.id == trackId } ?: return project
        if (track.kind == TrackKind.VIDEO) return project
        var cursor = 0L
        val clips = track.clips.sortedBy { it.startMs }.map { clip ->
            val start = maxOf(clip.startMs, cursor)
            cursor = start + clip.effectiveDurationMs()
            if (start == clip.startMs) clip else clip.copy(startMs = start)
        }
        return replaceTrack(project, track.copy(clips = clips))
    }

    // -------------------------------------------------------------------------
    // Snapping
    // -------------------------------------------------------------------------

    /**
     * Snaps [value] to the nearest candidate within [thresholdMs].
     * Candidates typically include clip edges, the playhead and beat markers.
     */
    fun snap(value: Long, candidates: Collection<Long>, thresholdMs: Long): Long {
        var best = value
        var bestDist = thresholdMs + 1
        for (c in candidates) {
            val dist = Math.abs(c - value)
            if (dist < bestDist) {
                bestDist = dist
                best = c
            }
        }
        return if (bestDist <= thresholdMs) best else value
    }

    /** All snap targets on the main track (clip edges) plus optional extras. */
    fun snapTargets(project: Project, extra: Collection<Long> = emptyList()): Set<Long> {
        val targets = HashSet<Long>()
        targets.addAll(extra)
        var t = 0L
        for (clip in project.mainTrack()?.clips ?: emptyList()) {
            targets.add(t)
            t += clip.effectiveDurationMs()
            targets.add(t)
        }
        targets.add(0L)
        targets.add(mainDurationMs(project))
        return targets
    }

    fun newTrackId(project: Project): String {
        var i = project.tracks.size
        var id = "track-$i"
        while (project.tracks.any { it.id == id }) {
            i++
            id = "track-$i"
        }
        return id
    }
}
