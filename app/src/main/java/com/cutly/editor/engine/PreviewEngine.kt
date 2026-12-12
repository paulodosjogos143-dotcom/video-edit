package com.cutly.editor.engine

import android.os.Handler
import android.os.Looper
import android.view.SurfaceView
import androidx.media3.common.Player
import androidx.media3.common.util.Size
import androidx.media3.effect.MultipleInputVideoGraph
import androidx.media3.transformer.Composition
import androidx.media3.transformer.CompositionPlayer
import com.cutly.editor.CutlyApp

/**
 * Drives the editor preview with a [CompositionPlayer] rendering the exact
 * same [Composition] that export uses (WYSIWYG).
 *
 * All public methods must be called from the main thread.
 */
class PreviewEngine {

    interface Listener {
        fun onPlaybackChanged(isPlaying: Boolean, positionMs: Long, durationMs: Long) {}
        fun onStateChanged(state: Int) {}
        fun onError(message: String) {}
        fun onFirstFrame() {}
    }

    var listener: Listener? = null

    private var player: CompositionPlayer? = null
    private var surfaceView: SurfaceView? = null
    private var durationMs: Long = 0
    private var released = false
    private var prepared = false

    private val handler = Handler(Looper.getMainLooper())
    private val poller = object : Runnable {
        override fun run() {
            val p = player ?: return
            listener?.onPlaybackChanged(
                p.isPlaying,
                p.currentPosition.coerceAtLeast(0L),
                durationMs,
            )
            if (p.isPlaying) handler.postDelayed(this, 100)
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            listener?.onStateChanged(playbackState)
            if (playbackState == Player.STATE_READY) {
                val p = player ?: return
                durationMs = if (p.duration > 0) p.duration else durationMs
            }
            handler.removeCallbacks(poller)
            handler.post(poller)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            listener?.onPlaybackChanged(
                isPlaying,
                player?.currentPosition?.coerceAtLeast(0L) ?: 0L,
                durationMs,
            )
            handler.removeCallbacks(poller)
            if (isPlaying) handler.post(poller)
        }

        override fun onRenderedFirstFrame() {
            listener?.onFirstFrame()
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            listener?.onError(error.message ?: "Erro no preview")
        }
    }

    fun attach(surfaceView: SurfaceView) {
        this.surfaceView = surfaceView
        val p = ensurePlayer()
        p.setVideoSurfaceView(surfaceView)
    }

    fun detach() {
        handler.removeCallbacks(poller)
        player?.setVideoSurfaceView(null)
        surfaceView = null
    }

    /** Installs a new composition, preserving playback position when possible. */
    fun setComposition(composition: Composition, newDurationMs: Long, restartAtZero: Boolean) {
        val p = ensurePlayer()
        val resume = if (restartAtZero) 0L else p.currentPosition.coerceAtLeast(0L)
        durationMs = newDurationMs
        prepared = false
        p.setComposition(composition, resume)
        p.prepare()
        prepared = true
        surfaceView?.let { p.setVideoSurfaceView(it) }
        p.seekTo(resume.coerceAtMost((newDurationMs - 1).coerceAtLeast(0L)))
        handler.removeCallbacks(poller)
        handler.post(poller)
        listener?.onPlaybackChanged(p.isPlaying, p.currentPosition, durationMs)
    }

    fun play() {
        ensurePlayer().play()
        handler.removeCallbacks(poller)
        handler.post(poller)
    }

    fun pause() {
        player?.pause()
        handler.removeCallbacks(poller)
        handler.post(poller)
    }

    fun seekTo(positionMs: Long) {
        val p = ensurePlayer()
        p.seekTo(positionMs.coerceIn(0L, (durationMs - 1).coerceAtLeast(0L)))
        listener?.onPlaybackChanged(p.isPlaying, p.currentPosition, durationMs)
    }

    fun setScrubbing(enabled: Boolean) {
        player?.setScrubbingModeEnabled(enabled)
    }

    fun isPlaying(): Boolean = player?.isPlaying == true

    fun positionMs(): Long = player?.currentPosition?.coerceAtLeast(0L) ?: 0L

    fun durationMs(): Long = durationMs

    fun release() {
        if (released) return
        released = true
        handler.removeCallbacksAndMessages(null)
        player?.removeListener(playerListener)
        player?.release()
        player = null
        surfaceView = null
    }

    private fun ensurePlayer(): CompositionPlayer {
        player?.let { return it }
        check(Looper.myLooper() == Looper.getMainLooper()) {
            "PreviewEngine must be used on the main thread"
        }
        val p = CompositionPlayer.Builder(CutlyApp.appContext)
            .setVideoGraphFactory(MultipleInputVideoGraph.Factory())
            .experimentalSetEnableReplayableCache(true)
            .build()
        p.addListener(playerListener)
        surfaceView?.let { p.setVideoSurfaceView(it) }
        player = p
        return p
    }
}
