package com.cutly.editor.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import com.cutly.editor.perf.PerformanceManager
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Thumbnail provider with a memory cache sized from the performance profile
 * and a small on-disk cache shared across sessions.
 */
class ThumbnailCache(
    private val context: Context,
    private val performance: PerformanceManager,
) {
    private val diskDir = File(context.cacheDir, "thumbs").apply { mkdirs() }
    private val executor = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "cutly-thumb").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var memoryCache: LruCache<String, Bitmap> = newCache()

    private fun newCache(): LruCache<String, Bitmap> {
        val mb = performance.profile.thumbnailCacheMb
        val bytes = mb * 1024 * 1024
        return object : LruCache<String, Bitmap>(bytes) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
        }
    }

    fun onProfileChanged() {
        val old = memoryCache
        memoryCache = newCache()
        // Old cache is dropped; disk cache remains valid.
        old.evictAll()
    }

    private fun key(uri: String, timeMs: Long, height: Int): String {
        val md = MessageDigest.getInstance("MD5")
        val digest = md.digest("$uri|$timeMs|$height".toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    /** Synchronous memory/disk lookup (never decodes from the source). */
    fun getCached(uri: String, timeMs: Long, height: Int): Bitmap? {
        val k = key(uri, timeMs, height)
        memoryCache.get(k)?.let { return it }
        val file = File(diskDir, "$k.jpg")
        if (file.exists()) {
            val bmp = decodeScaled(file.absolutePath, height) ?: return null
            memoryCache.put(k, bmp)
            return bmp
        }
        return null
    }

    /**
     * Requests a thumbnail; [callback] runs on the main thread with null when
     * the frame cannot be extracted.
     */
    fun request(
        uri: String,
        timeMs: Long,
        height: Int,
        callback: (Bitmap?) -> Unit,
    ) {
        val k = key(uri, timeMs, height)
        memoryCache.get(k)?.let {
            mainHandler.post { callback(it) }
            return
        }
        executor.execute {
            val fromMemory = memoryCache.get(k)
            val bitmap = fromMemory ?: extract(uri, timeMs, height, k)
            mainHandler.post { callback(bitmap) }
        }
    }

    private fun extract(uri: String, timeMs: Long, height: Int, cacheKey: String): Bitmap? {
        val file = File(diskDir, "$cacheKey.jpg")
        if (file.exists()) {
            decodeScaled(file.absolutePath, height)?.let {
                memoryCache.put(cacheKey, it)
                return it
            }
        }
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, Uri.parse(uri))
            val frame = retriever.getFrameAtTime(
                timeMs * 1000,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            ) ?: retriever.frameAtTime
            if (frame == null) return null
            val scaled = scaleToHeight(frame, height)
            if (scaled !== frame) frame.recycle()
            // Persist asynchronously.
            executor.execute {
                try {
                    FileOutputStream(file).use { out ->
                        scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
                    }
                } catch (_: Exception) {
                }
            }
            memoryCache.put(cacheKey, scaled)
            scaled
        } catch (_: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun scaleToHeight(source: Bitmap, height: Int): Bitmap {
        if (height <= 0 || source.height <= height) return source
        val ratio = height.toFloat() / source.height
        val w = (source.width * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, w, height, true)
    }

    private fun decodeScaled(path: String, height: Int): Bitmap? {
        return try {
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            while (bounds.outHeight / (sample * 2) >= height) sample *= 2
            val decode = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
            android.graphics.BitmapFactory.decodeFile(path, decode)
        } catch (_: Exception) {
            null
        }
    }

    /** Total size of the disk cache in bytes. */
    fun diskUsageBytes(): Long = diskDir.listFiles()?.sumOf { it.length() } ?: 0L

    fun clearDisk() {
        diskDir.listFiles()?.forEach { it.delete() }
        memoryCache.evictAll()
    }
}
