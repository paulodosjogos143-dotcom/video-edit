package com.cutly.editor.engine

import android.content.Context
import androidx.media3.transformer.DefaultAudioMixer
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import androidx.media3.transformer.AudioEncoderSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Runs a media3 [Transformer] export with progress polling and bitrate
 * control derived from the active performance profile.
 */
class ExportEngine(context: Context) {

    interface Listener {
        fun onProgress(percent: Int)
        fun onCompleted(outputPath: String)
        fun onError(message: String)
    }

    private val appContext = context.applicationContext
    private var transformer: Transformer? = null
    private var pollJob: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    val isRunning: Boolean get() = transformer != null

    fun start(
        composition: androidx.media3.transformer.Composition,
        outputPath: String,
        videoMime: String,
        videoBitrate: Int,
        audioBitrate: Int,
        listener: Listener,
    ) {
        check(transformer == null) { "Export already running" }

        val encoderFactory = DefaultEncoderFactory.Builder(appContext)
            .setRequestedVideoEncoderSettings(
                VideoEncoderSettings.Builder()
                    .setBitrate(videoBitrate)
                    .build(),
            )
            .setRequestedAudioEncoderSettings(
                AudioEncoderSettings.Builder()
                    .setBitrate(audioBitrate)
                    .build(),
            )
            .build()

        val t = Transformer.Builder(appContext)
            .setVideoMimeType(videoMime)
            .setAudioMimeType(androidx.media3.common.MimeTypes.AUDIO_AAC)
            .setEncoderFactory(encoderFactory)
            .setAudioMixerFactory(DefaultAudioMixer.Factory())
            .build()

        t.addListener(object : Transformer.Listener {
            override fun onCompleted(
                comp: androidx.media3.transformer.Composition,
                exportResult: ExportResult,
            ) {
                cleanup()
                listener.onCompleted(outputPath)
            }

            override fun onError(
                comp: androidx.media3.transformer.Composition,
                exportResult: ExportResult,
                exportException: androidx.media3.transformer.ExportException,
            ) {
                cleanup()
                listener.onError(exportException.message ?: "Falha na exportação")
            }
        })

        transformer = t
        t.start(composition, outputPath)

        val holder = ProgressHolder()
        pollJob = scope.launch {
            while (isActive && transformer != null) {
                delay(300)
                val tr = transformer ?: break
                val state = tr.getProgress(holder)
                when (state) {
                    Transformer.PROGRESS_STATE_AVAILABLE -> listener.onProgress(holder.progress)
                    Transformer.PROGRESS_STATE_NOT_STARTED -> Unit
                    Transformer.PROGRESS_STATE_WAITING_FOR_AVAILABILITY -> listener.onProgress(0)
                    Transformer.PROGRESS_STATE_UNAVAILABLE -> listener.onProgress(-1)
                }
            }
        }
    }

    fun cancel() {
        transformer?.cancel()
        cleanup()
    }

    private fun cleanup() {
        pollJob?.cancel()
        pollJob = null
        transformer = null
    }
}
