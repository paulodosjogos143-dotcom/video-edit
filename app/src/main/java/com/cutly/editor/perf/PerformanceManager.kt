package com.cutly.editor.perf

import android.app.ActivityManager
import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import android.os.StatFs
import com.cutly.core.perf.DeviceInfo
import com.cutly.core.perf.PerformanceProfile
import com.cutly.core.perf.PerformanceSelector
import com.cutly.editor.ServiceLocator
import java.io.File
import java.util.concurrent.Executors

/**
 * Collects real device facts and exposes the active performance profile.
 * All five profiles map to concrete budgets consumed by preview, timeline,
 * analysis and export code paths.
 */
class PerformanceManager(
    private val context: Context,
    private val settings: com.cutly.editor.data.SettingsRepository,
) {
    @Volatile
    var deviceInfo: DeviceInfo = collectStatic(context)
        private set

    @Volatile
    var profile: PerformanceProfile = PerformanceProfile.STANDARD
        private set

    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "cutly-perf").apply { isDaemon = true }
    }

    init {
        refresh()
    }

    /** Re-reads the override setting and recomputes the profile. */
    fun refresh() {
        io.execute {
            val info = if (deviceInfo.ramTotalMb <= 0) collectStatic(context) else deviceInfo
            val override = settings.performanceProfile
            val resolved = if (override.isNullOrBlank() || override == "AUTO") {
                PerformanceSelector.select(info)
            } else {
                PerformanceProfile.fromName(override) ?: PerformanceSelector.select(info)
            }
            deviceInfo = info
            profile = resolved
        }
    }

    /** Runs [block] with the current profile, then again after a refresh. */
    fun whenReady(block: (PerformanceProfile) -> Unit) {
        io.execute {
            val p = profile
            android.os.Handler(android.os.Looper.getMainLooper()).post { block(p) }
        }
    }

    companion object {
        fun collectStatic(context: Context): DeviceInfo {
            val am = context.getSystemService(ActivityManager::class.java)
            val memInfo = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(memInfo)

            val cores = Runtime.getRuntime().availableProcessors()
            val ramMb = memInfo.totalMem / (1024 * 1024)
            val lowRam = runCatching { am?.isLowRamDevice == true }.getOrDefault(false)
            val api = Build.VERSION.SDK_INT
            val freeGb = try {
                val stat = StatFs(context.filesDir.absolutePath)
                stat.availableBlocksLong * stat.blockSizeLong / (1024L * 1024L * 1024L)
            } catch (_: Exception) {
                8L
            }
            val maxMhz = readMaxCpuMhz()
            val supports4k = runCatching { check4kEncoder() }.getOrDefault(false)
            return DeviceInfo(
                cpuCores = cores,
                ramTotalMb = ramMb,
                storageFreeGb = freeGb.coerceAtLeast(1L),
                apiLevel = api,
                isLowRamDevice = lowRam,
                cpuMaxMhz = maxMhz,
                supports4kEncode = supports4k,
            )
        }

        private fun readMaxCpuMhz(): Int {
            return try {
                val dir = File("/sys/devices/system/cpu")
                var best = 0
                dir.listFiles { f -> f.isDirectory && f.name.startsWith("cpu") }?.forEach { cpu ->
                    val freq = File(cpu, "cpufreq/cpuinfo_max_freq")
                    if (freq.exists()) {
                        val khz = freq.readText().trim().toIntOrNull() ?: 0
                        if (khz > best) best = khz
                    }
                }
                best / 1000
            } catch (_: Exception) {
                0
            }
        }

        private fun check4kEncoder(): Boolean {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            for (info in list.codecInfos) {
                if (!info.isEncoder) continue
                val types = info.supportedTypes ?: continue
                if (types.none { it.equals("video/avc", true) || it.equals("video/hevc", true) }) continue
                try {
                    val caps = info.getCapabilitiesForType(types.first {
                        it.equals("video/avc", true) || it.equals("video/hevc", true)
                    })
                    val video = caps.videoCapabilities ?: continue
                    if (video.supportedWidths.upper >= 3840 && video.supportedHeights.upper >= 2160) {
                        return true
                    }
                } catch (_: Exception) {
                    continue
                }
            }
            return false
        }
    }
}
