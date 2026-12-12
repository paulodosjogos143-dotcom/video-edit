package com.cutly.core.perf

/**
 * Hardware detection -> performance profile selection.
 *
 * The app collects a [DeviceInfo] from Android and maps it onto one of five
 * profiles. Every budget defined here is actually consumed by the app
 * (preview resolution, thumbnail cache, layer count, export caps, encoder
 * tuning), so the profiles change real behaviour instead of being cosmetic.
 */
enum class PerformanceProfile(
    val displayName: String,
    /** Maximum simultaneous video layer sequences (PIP). */
    val maxVideoLayers: Int,
    /** Maximum preview surface height in pixels. */
    val previewMaxHeight: Int,
    /** Thumbnail/disk cache budget in megabytes. */
    val thumbnailCacheMb: Int,
    /** Maximum export height regardless of user selection. */
    val maxExportHeight: Int,
    /** Maximum export frame rate regardless of user selection. */
    val maxExportFps: Int,
    /** Soft cap of frames buffered in the encoder. */
    val maxFramesInEncoder: Int,
    /** Whether GL transition alpha compositing is enabled. */
    val enableCompositorAlpha: Boolean,
    /** Whether the timeline draws filmstrip thumbnails per clip. */
    val drawClipThumbnails: Boolean,
    /** Target number of thumbnail frames extracted per clip. */
    val thumbnailsPerClip: Int,
    /** Whether offline AI analyses (beats, scene split) run by default. */
    val enableBackgroundAnalysis: Boolean,
    /** Whether scrubbing uses the reduced-quality scrub mode. */
    val aggressiveScrubbing: Boolean,
) {
    MICRO(
        displayName = "Micro",
        maxVideoLayers = 0,
        previewMaxHeight = 360,
        thumbnailCacheMb = 24,
        maxExportHeight = 720,
        maxExportFps = 30,
        maxFramesInEncoder = 2,
        enableCompositorAlpha = true,
        drawClipThumbnails = false,
        thumbnailsPerClip = 1,
        enableBackgroundAnalysis = false,
        aggressiveScrubbing = true,
    ),
    LITE(
        displayName = "Lite",
        maxVideoLayers = 1,
        previewMaxHeight = 480,
        thumbnailCacheMb = 48,
        maxExportHeight = 720,
        maxExportFps = 30,
        maxFramesInEncoder = 3,
        enableCompositorAlpha = true,
        drawClipThumbnails = true,
        thumbnailsPerClip = 2,
        enableBackgroundAnalysis = true,
        aggressiveScrubbing = true,
    ),
    STANDARD(
        displayName = "Standard",
        maxVideoLayers = 2,
        previewMaxHeight = 720,
        thumbnailCacheMb = 96,
        maxExportHeight = 1080,
        maxExportFps = 60,
        maxFramesInEncoder = 4,
        enableCompositorAlpha = true,
        drawClipThumbnails = true,
        thumbnailsPerClip = 4,
        enableBackgroundAnalysis = true,
        aggressiveScrubbing = false,
    ),
    PRO(
        displayName = "Pro",
        maxVideoLayers = 3,
        previewMaxHeight = 1080,
        thumbnailCacheMb = 192,
        maxExportHeight = 2160,
        maxExportFps = 60,
        maxFramesInEncoder = 6,
        enableCompositorAlpha = true,
        drawClipThumbnails = true,
        thumbnailsPerClip = 6,
        enableBackgroundAnalysis = true,
        aggressiveScrubbing = false,
    ),
    ULTRA(
        displayName = "Ultra",
        maxVideoLayers = 4,
        previewMaxHeight = 1440,
        thumbnailCacheMb = 384,
        maxExportHeight = 2160,
        maxExportFps = 60,
        maxFramesInEncoder = 8,
        enableCompositorAlpha = true,
        drawClipThumbnails = true,
        thumbnailsPerClip = 8,
        enableBackgroundAnalysis = true,
        aggressiveScrubbing = false,
    );

    companion object {
        fun fromName(name: String?): PerformanceProfile? =
            entries.firstOrNull { it.name == name || it.displayName.equals(name, ignoreCase = true) }
    }
}

/** Hardware facts collected by the Android layer. */
data class DeviceInfo(
    val cpuCores: Int,
    val ramTotalMb: Long,
    val storageFreeGb: Long,
    val apiLevel: Int,
    /** `ActivityManager.isLowRamDevice` (true on Android Go devices). */
    val isLowRamDevice: Boolean,
    /** Total CPU frequency in MHz (0 when unknown). */
    val cpuMaxMhz: Int = 0,
    /** Whether the device advertises a 4K-capable H.264/HEVC encoder. */
    val supports4kEncode: Boolean = false,
)

object PerformanceSelector {

    /**
     * Deterministic profile choice. Stability first: low-RAM and old devices
     * are kept on light profiles no matter what the user would like.
     */
    fun select(info: DeviceInfo): PerformanceProfile {
        if (info.isLowRamDevice) {
            return if (info.ramTotalMb <= 1536) PerformanceProfile.MICRO else PerformanceProfile.LITE
        }
        val ram = info.ramTotalMb
        val cores = info.cpuCores
        val api = info.apiLevel

        // Very old or very small devices.
        if (ram in 1..1536 || cores <= 2) return PerformanceProfile.MICRO
        if (ram <= 2560 || cores <= 3 || api < 26) return PerformanceProfile.LITE
        if (ram <= 4096 || cores == 4) return PerformanceProfile.STANDARD
        if (ram <= 6144) return PerformanceProfile.PRO

        // High-end phones: only expose Ultra when the SoC looks fast enough
        // (8 cores and a high peak clock or very large RAM).
        return if (cores >= 8 && (info.cpuMaxMhz >= 2400 || ram >= 10_000)) {
            PerformanceProfile.ULTRA
        } else {
            PerformanceProfile.PRO
        }
    }

    /** Clamps user-selected export settings to what the profile/device supports. */
    fun clampExportHeight(profile: PerformanceProfile, requestedPixels: Int): Int =
        minOf(requestedPixels, profile.maxExportHeight)

    fun clampExportFps(profile: PerformanceProfile, requestedFps: Int): Int =
        minOf(requestedFps, profile.maxExportFps)

    /** Bitrate multiplier per profile used by the export engine. */
    fun bitrateMultiplier(profile: PerformanceProfile): Float = when (profile) {
        PerformanceProfile.MICRO -> 0.7f
        PerformanceProfile.LITE -> 0.85f
        PerformanceProfile.STANDARD -> 1f
        PerformanceProfile.PRO -> 1.15f
        PerformanceProfile.ULTRA -> 1.3f
    }

    /** Human readable summary used by the settings screen. */
    fun describe(info: DeviceInfo, profile: PerformanceProfile): String =
        "${info.cpuCores} núcleos · ${info.ramTotalMb / 1024} GB RAM · " +
            "API ${info.apiLevel} · perfil ${profile.displayName}"
}
