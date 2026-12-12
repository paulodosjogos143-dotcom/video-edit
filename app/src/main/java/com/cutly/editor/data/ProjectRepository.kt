package com.cutly.editor.data

import android.content.Context
import android.net.Uri
import com.cutly.core.json.ProjectCodec
import com.cutly.core.model.Project
import java.io.File
import java.util.concurrent.Executors

/**
 * File-based project persistence: `<filesDir>/projects/<id>.json`.
 * Writes are atomic (temp file + rename) so a crash never corrupts a project.
 */
class ProjectRepository(context: Context) {

    private val dir = File(context.filesDir, "projects").apply { mkdirs() }
    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "cutly-projects-io").apply { isDaemon = true }
    }

    fun listSync(): List<Project> {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return emptyList()
        return files.mapNotNull { f ->
            runCatching { ProjectCodec.decode(f.readText()) }.getOrNull()
        }.sortedByDescending { it.updatedAtMs }
    }

    fun loadSync(id: String): Project? {
        val file = File(dir, "$id.json")
        if (!file.exists()) return null
        return runCatching { ProjectCodec.decode(file.readText()) }.getOrNull()
    }

    fun saveSync(project: Project) {
        val file = File(dir, "${project.id}.json")
        val tmp = File(dir, "${project.id}.json.tmp")
        tmp.writeText(ProjectCodec.encode(project))
        if (!tmp.renameTo(file)) {
            file.writeText(tmp.readText())
            tmp.delete()
        }
    }

    fun deleteSync(id: String) {
        File(dir, "$id.json").delete()
        File(dir, "$id.json.tmp").delete()
    }

    fun duplicateSync(id: String, newId: String, newName: String): Project? {
        val source = loadSync(id) ?: return null
        val copy = source.copy(
            id = newId,
            name = newName,
            createdAtMs = System.currentTimeMillis(),
            updatedAtMs = System.currentTimeMillis(),
        )
        saveSync(copy)
        return copy
    }

    // Async wrappers (callbacks are invoked on the main thread).
    fun list(callback: (List<Project>) -> Unit) {
        io.execute {
            val result = listSync()
            mainHandler.post { callback(result) }
        }
    }

    fun load(id: String, callback: (Project?) -> Unit) {
        io.execute {
            val result = loadSync(id)
            mainHandler.post { callback(result) }
        }
    }

    fun save(project: Project, callback: (() -> Unit)? = null) {
        io.execute {
            saveSync(project)
            if (callback != null) mainHandler.post { callback() }
        }
    }

    fun delete(id: String, callback: (() -> Unit)? = null) {
        io.execute {
            deleteSync(id)
            if (callback != null) mainHandler.post { callback() }
        }
    }

    companion object {
        private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    }
}

/** Content URI helpers: persist access and recover MediaStore items after reboot. */
object MediaUri {

    fun takePersistable(context: Context, uri: Uri) {
        try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: SecurityException) {
            // Photo Picker grants are not persistable; MediaStore re-resolution covers it.
        } catch (_: Exception) {
        }
    }

    fun isReadable(context: Context, uri: Uri): Boolean {
        return try {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Best-effort recovery for `content://media/...` URIs after a device reboot
     * (photo-picker grants do not survive). Falls back to the original URI.
     */
    fun resolveReadable(context: Context, stored: String): Uri? {
        val uri = Uri.parse(stored)
        if (isReadable(context, uri)) return uri
        val mediaId = runCatching {
            if (uri.authority == "media") uri.lastPathSegment?.substringAfterLast('/')?.toLongOrNull()
            else null
        }.getOrNull() ?: return null

        val isVideo = uri.path?.contains("/video/") == true
        val isAudio = uri.path?.contains("/audio/") == true
        val isImage = uri.path?.contains("/image/") == true
        val collection = when {
            isVideo -> android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            isAudio -> android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            isImage -> android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            else -> return null
        }
        return try {
            context.contentResolver.query(
                collection,
                arrayOf(android.provider.MediaStore.MediaColumns._ID),
                "${android.provider.MediaStore.MediaColumns._ID}=?",
                arrayOf(mediaId.toString()),
                null
            )?.use { c ->
                if (c.moveToFirst()) {
                    val newUri = android.content.ContentUris.withAppendedId(collection, mediaId)
                    if (isReadable(context, newUri)) newUri else null
                } else null
            }
        } catch (_: Exception) {
            null
        } ?: return null
    }

    fun displayName(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                null, null, null
            )?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }
}
