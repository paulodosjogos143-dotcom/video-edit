package com.cutly.editor.export

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import com.cutly.editor.CutlyApp
import com.cutly.editor.R
import com.cutly.editor.ServiceLocator
import com.cutly.editor.engine.CompositionFactory
import com.cutly.editor.engine.ExportEngine
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground service that renders a project to MP4, shows progress and
 * publishes the result to MediaStore (Movies/Cutly).
 */
class ExportService : Service() {

    companion object {
        const val ACTION_START = "com.cutly.editor.export.START"
        const val ACTION_CANCEL = "com.cutly.editor.export.CANCEL"
        const val EXTRA_PROJECT_ID = "project_id"
        const val EXTRA_WIDTH = "width"
        const val EXTRA_HEIGHT = "height"
        const val EXTRA_FPS = "fps"
        const val EXTRA_VIDEO_MIME = "video_mime"
        const val EXTRA_VIDEO_BITRATE = "video_bitrate"
        const val EXTRA_AUDIO_BITRATE = "audio_bitrate"

        private const val NOTIFICATION_ID = 4210

        fun start(
            context: Context,
            projectId: String,
            width: Int,
            height: Int,
            fps: Int,
            videoMime: String,
            videoBitrate: Int,
            audioBitrate: Int,
        ) {
            val intent = Intent(context, ExportService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_PROJECT_ID, projectId)
                .putExtra(EXTRA_WIDTH, width)
                .putExtra(EXTRA_HEIGHT, height)
                .putExtra(EXTRA_FPS, fps)
                .putExtra(EXTRA_VIDEO_MIME, videoMime)
                .putExtra(EXTRA_VIDEO_BITRATE, videoBitrate)
                .putExtra(EXTRA_AUDIO_BITRATE, audioBitrate)
            context.startForegroundService(intent)
        }

        fun cancel(context: Context) {
            context.startService(
                Intent(context, ExportService::class.java).setAction(ACTION_CANCEL),
            )
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var engine: ExportEngine? = null
    private var lastPercent = -1

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                engine?.cancel()
                ExportBus.failed(getString(R.string.export_cancel))
                stopEverything()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val projectId = intent.getStringExtra(EXTRA_PROJECT_ID)
                if (projectId == null) {
                    stopEverything()
                    return START_NOT_STICKY
                }
                startAsForeground()
                ExportBus.start(projectId)
                runExport(intent, projectId)
            }
        }
        return START_NOT_STICKY
    }

    private fun runExport(intent: Intent, projectId: String) {
        val width = intent.getIntExtra(EXTRA_WIDTH, 1280)
        val height = intent.getIntExtra(EXTRA_HEIGHT, 720)
        val fps = intent.getIntExtra(EXTRA_FPS, 30)
        val videoMime = intent.getStringExtra(EXTRA_VIDEO_MIME)
            ?: androidx.media3.common.MimeTypes.VIDEO_H264
        val videoBitrate = intent.getIntExtra(EXTRA_VIDEO_BITRATE, 8_000_000)
        val audioBitrate = intent.getIntExtra(EXTRA_AUDIO_BITRATE, 128_000)

        val tempFile = File(cacheDir, "export/${projectId}_${System.currentTimeMillis()}.mp4")
        tempFile.parentFile?.mkdirs()

        scope.launch {
            try {
                val project = withContext(Dispatchers.IO) {
                    ServiceLocator.projects.loadSync(projectId)
                } ?: error(getString(R.string.editor_load_failed))
                val built = CompositionFactory(application).build(
                    project = project,
                    outputWidth = width,
                    outputHeight = height,
                    includeAudio = true,
                    exportFps = fps,
                )
                val exportEngine = ExportEngine(application)
                engine = exportEngine
                exportEngine.start(
                    composition = built.composition,
                    outputPath = tempFile.absolutePath,
                    videoMime = videoMime,
                    videoBitrate = videoBitrate,
                    audioBitrate = audioBitrate,
                    listener = object : ExportEngine.Listener {
                        override fun onProgress(percent: Int) {
                            if (percent >= 0 && percent != lastPercent) {
                                lastPercent = percent
                                ExportBus.progress(percent)
                                updateNotification(percent)
                            }
                        }

                        override fun onCompleted(outputPath: String) {
                            scope.launch(Dispatchers.IO) {
                                val uri = publishToMediaStore(File(outputPath))
                                if (uri != null) {
                                    ExportBus.completed(uri.toString())
                                } else {
                                    ExportBus.failed("Não foi possível salvar em Movies/Cutly")
                                }
                                stopEverything()
                            }
                        }

                        override fun onError(message: String) {
                            tempFile.delete()
                            ExportBus.failed(message)
                            stopEverything()
                        }
                    },
                )
            } catch (e: Exception) {
                tempFile.delete()
                ExportBus.failed(e.message ?: "Falha na exportação")
                stopEverything()
            }
        }
    }

    /** Copies the rendered file into MediaStore Movies/Cutly. */
    private fun publishToMediaStore(file: File): android.net.Uri? {
        if (!file.exists()) return null
        return runCatching {
            val name = "CUTLY_" +
                java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
                    .format(java.util.Date()) + ".mp4"
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(
                        MediaStore.Video.Media.RELATIVE_PATH,
                        android.os.Environment.DIRECTORY_MOVIES + "/Cutly",
                    )
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
            }
            val resolver = contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: return null
            resolver.openOutputStream(uri)?.use { out ->
                file.inputStream().use { it.copyTo(out) }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
            file.delete()
            uri
        }.getOrNull()
    }

    private fun startAsForeground() {
        val notification = buildNotification(lastPercent.coerceAtLeast(0))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(percent: Int): Notification {
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, ExportService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CutlyApp.CHANNEL_EXPORT)
            .setSmallIcon(R.drawable.ic_export)
            .setContentTitle(getString(R.string.export_progress, percent.coerceAtLeast(0)))
            .setContentText(getString(R.string.export_notification_text))
            .setProgress(100, percent.coerceAtLeast(0), percent < 0)
            .setOngoing(true)
            .addAction(0, getString(R.string.export_cancel), stopIntent)
            .build()
    }

    private fun updateNotification(percent: Int) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification(percent))
    }

    @Suppress("DEPRECATION")
    private fun stopEverything() {
        engine = null
        stopForeground(true)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
