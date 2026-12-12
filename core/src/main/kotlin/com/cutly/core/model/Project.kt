package com.cutly.core.model

/**
 * CUTLY core project model.
 *
 * Pure Kotlin data structures shared by the timeline engine, the JSON codec
 * and the Android app layer. All times are milliseconds. All positions inside
 * a media window ([Clip.trimInMs]..[Clip.trimOutMs]) are relative to the
 * beginning of the source media.
 */

// ---------------------------------------------------------------------------
// Enumerations
// ---------------------------------------------------------------------------

enum class TrackKind { VIDEO, LAYER, AUDIO }

enum class ClipKind { VIDEO, AUDIO, IMAGE, TEXT }

enum class TransitionType {
    NONE,
    /** Linear cross-dissolve between the outgoing and incoming clip. */
    DISSOLVE,
    /** Fade the outgoing clip to black, then fade the incoming clip in. */
    FADE_BLACK,
    /** The outgoing clip slides out of the frame revealing the incoming clip. */
    SLIDE_LEFT,
    /** Mirror of [SLIDE_LEFT]. */
    SLIDE_RIGHT;

    companion object {
        fun fromName(name: String?): TransitionType =
            entries.firstOrNull { it.name == name } ?: NONE
    }
}

enum class FilterId {
    ORIGINAL, VIVID, WARM, COOL, MONO, SEPIA, CINEMATIC, PUNCH, MATTE, BW_SOFT;

    companion object {
        fun fromName(name: String?): FilterId =
            entries.firstOrNull { it.name == name } ?: ORIGINAL
    }
}

enum class ExportHeight(val pixels: Int) {
    H_480(480), H_720(720), H_1080(1080), H_2160(2160);

    companion object {
        fun fromName(name: String?): ExportHeight =
            entries.firstOrNull { it.name == name } ?: H_1080
    }
}

enum class ExportFps(val value: Int) {
    FPS_24(24), FPS_30(30), FPS_60(60);

    companion object {
        fun fromName(name: String?): ExportFps =
            entries.firstOrNull { it.name == name } ?: FPS_30
    }
}

enum class ExportQuality {
    /** Smaller files, faster exports. */
    DRAFT,
    /** Balanced bitrate (default). */
    STANDARD,
    /** High bitrate for archival / further editing. */
    HIGH;

    companion object {
        fun fromName(name: String?): ExportQuality =
            entries.firstOrNull { it.name == name } ?: STANDARD
    }
}

// ---------------------------------------------------------------------------
// Value types
// ---------------------------------------------------------------------------

/** Color adjustments, all in [-100, 100] where 0 is neutral. */
data class Adjustments(
    val brightness: Int = 0,
    val contrast: Int = 0,
    val saturation: Int = 0,
    val warmth: Int = 0,
) {
    fun isNeutral(): Boolean =
        brightness == 0 && contrast == 0 && saturation == 0 && warmth == 0

    fun clamped(): Adjustments = Adjustments(
        brightness = brightness.coerceIn(-100, 100),
        contrast = contrast.coerceIn(-100, 100),
        saturation = saturation.coerceIn(-100, 100),
        warmth = warmth.coerceIn(-100, 100),
    )
}

/**
 * Ken Burns style zoom/pan. Scale values are multipliers (1 = no zoom).
 * When start equals end the transform is static.
 */
data class ZoomSpec(
    val startScale: Float = 1f,
    val endScale: Float = 1f,
    /** Normalized horizontal pan offset in [-1, 1] (0 = centered). */
    val startPanX: Float = 0f,
    val startPanY: Float = 0f,
    val endPanX: Float = 0f,
    val endPanY: Float = 0f,
) {
    fun isIdentity(): Boolean =
        startScale == 1f && endScale == 1f &&
            startPanX == 0f && startPanY == 0f && endPanX == 0f && endPanY == 0f

    fun isAnimated(): Boolean =
        startScale != endScale || startPanX != endPanX || startPanY != endPanY
}

/** Text overlay styling. Sizes are in scale-independent pixels relative to a 1080-height canvas. */
data class TextSpec(
    val text: String = "",
    val fontSize: Float = 64f,
    val color: Int = 0xFFFFFFFF.toInt(),
    val backgroundColor: Int = 0x00000000,
    val strokeColor: Int = 0xFF000000.toInt(),
    val strokeWidth: Float = 0f,
    val shadow: Boolean = true,
    val align: Int = 0, // 0 = center, 1 = start(left), 2 = end(right)
    val bold: Boolean = false,
    val italic: Boolean = false,
    /** Center position normalized to the canvas (0..1). */
    val cx: Float = 0.5f,
    val cy: Float = 0.5f,
)

/** Position/size of an image or video layer, normalized to the canvas. */
data class LayerSpec(
    /** Center X in [0,1] of the canvas. */
    val cx: Float = 0.5f,
    val cy: Float = 0.5f,
    /** Width relative to the canvas width in (0,1]. */
    val widthFrac: Float = 0.5f,
    val alpha: Float = 1f,
    val rotationDeg: Float = 0f,
    val cornerRadiusFrac: Float = 0f,
)

data class TransitionSpec(
    val type: TransitionType = TransitionType.NONE,
    val durationMs: Long = 500L,
) {
    fun effectiveDuration(clipDurationMs: Long, nextClipDurationMs: Long): Long {
        if (type == TransitionType.NONE) return 0L
        val requested = durationMs.coerceAtLeast(1L)
        // Keep transitions short enough to never consume more than 40% of
        // either neighbouring clip and never collide in the partner sequence.
        val cap = (minOf(clipDurationMs, nextClipDurationMs) * 2) / 5
        return requested.coerceAtMost(cap).coerceAtLeast(1L)
    }
}

data class ExportSettings(
    val height: ExportHeight = ExportHeight.H_1080,
    val fps: ExportFps = ExportFps.FPS_30,
    val quality: ExportQuality = ExportQuality.STANDARD,
    val includeAudio: Boolean = true,
)

// ---------------------------------------------------------------------------
// Clips & tracks
// ---------------------------------------------------------------------------

data class Clip(
    val id: String,
    val kind: ClipKind,
    /** Content URI (video/audio/image) or null for pure text clips. */
    val uri: String? = null,
    /** Position on the timeline. For main-track video clips this is derived from clip order. */
    val startMs: Long = 0L,
    /** Timeline duration in milliseconds. Kept in sync with the source window for media clips. */
    val durationMs: Long = 0L,
    // Source window (media clips only).
    val trimInMs: Long = 0L,
    val trimOutMs: Long = 0L,
    // Playback.
    val speed: Float = 1f,
    val volume: Float = 1f,
    val muted: Boolean = false,
    val fadeInMs: Long = 0L,
    val fadeOutMs: Long = 0L,
    // Look.
    val filter: FilterId = FilterId.ORIGINAL,
    val adjustments: Adjustments = Adjustments(),
    val zoom: ZoomSpec = ZoomSpec(),
    val rotationDeg: Int = 0,
    // Text / image layers.
    val text: TextSpec? = null,
    val imageUri: String? = null,
    val layer: LayerSpec? = null,
    // Transition to the next clip on the same track.
    val transition: TransitionSpec = TransitionSpec(),
    /** True when this caption block was created by the automatic caption flow. */
    val autoGenerated: Boolean = false,
) {
    fun sourceDurationMs(): Long = (trimOutMs - trimInMs).coerceAtLeast(0L)

    /**
     * Media clips derive their timeline duration from the source window and
     * speed; text/image clips use the explicit [durationMs].
     */
    fun effectiveDurationMs(): Long = when (kind) {
        ClipKind.VIDEO, ClipKind.AUDIO -> {
            val source = sourceDurationMs()
            if (speed > 0f) Math.round(source / speed).toLong() else source
        }
        ClipKind.IMAGE, ClipKind.TEXT -> durationMs
    }

    fun endMs(): Long = startMs + effectiveDurationMs()

    fun isMedia(): Boolean = kind == ClipKind.VIDEO || kind == ClipKind.AUDIO
}

data class Track(
    val id: String,
    val kind: TrackKind,
    val name: String = "",
    val clips: List<Clip> = emptyList(),
    val muted: Boolean = false,
)

data class BeatMarker(val timeMs: Long)

data class Project(
    val id: String,
    val name: String,
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    /** Canvas size used for export and preview (the project aspect ratio). */
    val canvasWidth: Int = 1920,
    val canvasHeight: Int = 1080,
    val tracks: List<Track> = emptyList(),
    val beatMarkers: List<BeatMarker> = emptyList(),
    val export: ExportSettings = ExportSettings(),
    /** Null means "choose automatically from the device profile". */
    val performanceProfile: String? = null,
    val schemaVersion: Int = CURRENT_SCHEMA,
) {
    companion object {
        const val CURRENT_SCHEMA = 1
    }

    fun mainTrack(): Track? = tracks.firstOrNull { it.kind == TrackKind.VIDEO }

    fun layerTracks(): List<Track> = tracks.filter { it.kind == TrackKind.LAYER }

    fun audioTracks(): List<Track> = tracks.filter { it.kind == TrackKind.AUDIO }

    fun totalDurationMs(): Long {
        val main = mainTrack()
        val mainDur = main?.clips?.sumOf { it.effectiveDurationMs() } ?: 0L
        val layers = layerTracks().maxOfOrNull { t -> t.clips.maxOfOrNull { it.endMs() } ?: 0L } ?: 0L
        val audio = audioTracks().maxOfOrNull { t -> t.clips.maxOfOrNull { it.endMs() } ?: 0L } ?: 0L
        return maxOf(mainDur, layers, audio)
    }

    fun findClip(clipId: String): Pair<Track, Clip>? {
        for (track in tracks) {
            val clip = track.clips.firstOrNull { it.id == clipId } ?: continue
            return track to clip
        }
        return null
    }

    fun aspectRatio(): Float = canvasWidth.toFloat() / canvasHeight.toFloat()
}
