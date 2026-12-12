package com.cutly.editor.editor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import androidx.core.content.ContextCompat
import com.cutly.core.model.Clip
import com.cutly.core.model.ClipKind
import com.cutly.core.model.Project
import com.cutly.core.model.TrackKind
import com.cutly.editor.R
import com.cutly.editor.ServiceLocator
import kotlin.math.abs
import kotlin.math.max

/**
 * Multi-track timeline: ruler, main track, layer tracks and audio tracks.
 *
 * Gestures:
 *  - drag horizontally → scrub the playhead;
 *  - tap a clip → select it; tap empty space → deselect + seek;
 *  - long-press + drag a clip → reorder (main track) / move in time (layers);
 *  - pinch → zoom the time scale.
 */
class TimelineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    interface Listener {
        fun onSeek(timeMs: Long)
        fun onSelect(clipId: String?)
        fun onMoveClip(clipId: String, toIndex: Int, newStartMs: Long)
        fun onHaptic() {}
    }

    var listener: Listener? = null

    var project: Project? = null
        set(value) {
            field = value
            recompute()
        }

    var playheadMs: Long = 0L
        set(value) {
            field = value.coerceAtLeast(0L)
            postInvalidate()
        }

    var selectedClipId: String? = null
        set(value) {
            field = value
            postInvalidate()
        }

    // --- scale ---
    private var pxPerMs = 0.12f // ~120px per second at default
    private var scrollMs = 0L
    private val minPxPerMs = 0.02f
    private val maxPxPerMs = 1.2f

    // --- geometry ---
    private val rulerH = dp(22f)
    private val mainH = dp(58f)
    private val layerH = dp(44f)
    private val audioH = dp(40f)
    private val rowGap = dp(4f)
    private val trackLabelW = dp(0f)

    // --- paints ---
    private val paintBg = Paint().apply { color = ContextCompat.getColor(context, R.color.cutly_surface) }
    private val paintRuler = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.cutly_text_muted)
        textSize = dp(9f)
    }
    private val paintRulerLine = Paint().apply {
        color = ContextCompat.getColor(context, R.color.cutly_stroke)
        strokeWidth = dp(1f)
    }
    private val paintClip = Paint(Paint.ANTI_ALIAS_FLAG)
    private val paintClipStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        color = ContextCompat.getColor(context, R.color.cutly_primary)
    }
    private val paintClipSelected = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        color = ContextCompat.getColor(context, R.color.cutly_primary)
    }
    private val paintLabel = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = dp(10f)
        setShadowLayer(dp(2f), 0f, 0f, Color.BLACK)
    }
    private val paintPlayhead = Paint().apply {
        color = ContextCompat.getColor(context, R.color.cutly_primary)
        strokeWidth = dp(2f)
    }
    private val paintPlayheadHead = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.cutly_primary)
    }
    private val paintGap = Paint().apply {
        color = ContextCompat.getColor(context, R.color.cutly_surface_high)
    }
    private val paintTrackLabel = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.cutly_text_muted)
        textSize = dp(8f)
    }
    private val paintBeat = Paint().apply {
        color = ContextCompat.getColor(context, R.color.cutly_accent)
        strokeWidth = dp(1.5f)
    }

    private val thumbCache = HashMap<String, android.graphics.Bitmap?>()
    private val pendingThumbs = HashSet<String>()

    // --- gesture state ---
    private var draggingClipId: String? = null
    private var dragStartX = 0f
    private var dragStartY = 0f
    private var dragOffsetMs = 0L
    private var longPressArmed = false
    private var scrubbing = false
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val focusMs = scrollMs + (detector.focusX / pxPerMs).toLong()
            pxPerMs = (pxPerMs * detector.scaleFactor).coerceIn(minPxPerMs, maxPxPerMs)
            scrollMs = (focusMs - (detector.focusX / pxPerMs).toLong()).coerceAtLeast(0L)
            postInvalidate()
            return true
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onShowPress(e: MotionEvent) {
            if (!longPressArmed && draggingClipId == null) {
                val clip = clipAt(e.x, e.y)
                if (clip != null) {
                    longPressArmed = true
                    draggingClipId = clip.id
                    dragStartX = e.x
                    dragStartY = e.y
                    dragOffsetMs = 0L
                    listener?.onHaptic()
                    postInvalidate()
                }
            }
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (draggingClipId != null) return true
            val clip = clipAt(e.x, e.y)
            if (clip != null) {
                listener?.onSelect(clip.id)
            } else {
                listener?.onSelect(null)
                seekTo(e.x)
            }
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (draggingClipId != null) {
                dragOffsetMs = ((e2.x - dragStartX) / pxPerMs).toLong()
                postInvalidate()
                return true
            }
            if (!scrubbing && abs(e2.x - (e1?.x ?: e2.x)) > touchSlop) scrubbing = true
            scrollMs = (scrollMs + (dx / pxPerMs).toLong()).coerceAtLeast(0L)
            postInvalidate()
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (draggingClipId == null) {
                val clip = clipAt(e.x, e.y) ?: return
                longPressArmed = true
                draggingClipId = clip.id
                dragStartX = e.x
                dragStartY = e.y
                dragOffsetMs = 0L
                listener?.onHaptic()
                postInvalidate()
            }
        }
    })

    private fun seekTo(x: Float) {
        val t = (scrollMs + x / pxPerMs).toLong()
        listener?.onSeek(t)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val dragged = draggingClipId
                val offset = dragOffsetMs
                val moved = dragged != null && (abs(offset) > 10 || longPressArmed)
                if (dragged != null && moved && longPressArmed) {
                    finishDrag(dragged, offset, event.x, event.y)
                } else if (scrubbing) {
                    val t = (scrollMs + event.x / pxPerMs).toLong()
                    listener?.onSeek(t)
                }
                draggingClipId = null
                dragOffsetMs = 0L
                longPressArmed = false
                scrubbing = false
                postInvalidate()
            }
        }
        return true
    }

    private fun finishDrag(clipId: String, offsetMs: Long, x: Float, y: Float) {
        val p = project ?: return
        val clip = p.findClip(clipId)?.second ?: return
        if (offsetMs == 0L) return
        when (clip.kind) {
            ClipKind.VIDEO -> {
                // Reorder on the main track based on horizontal target.
                val main = p.mainTrack() ?: return
                val index = main.clips.indexOfFirst { it.id == clipId }
                if (index < 0) return
                val target = xToTime(x)
                var toIndex = index
                var acc = 0L
                for ((i, c) in main.clips.withIndex()) {
                    val dur = c.effectiveDurationMs()
                    if (i != index && target >= acc && target < acc + dur) {
                        toIndex = i
                        break
                    }
                    acc += dur
                }
                if (toIndex != index) listener?.onMoveClip(clipId, toIndex, 0L)
            }
            else -> {
                val newStart = (clip.startMs + offsetMs).coerceAtLeast(0L)
                listener?.onMoveClip(clipId, -1, newStart)
            }
        }
    }

    private fun xToTime(x: Float): Long = (scrollMs + x / pxPerMs).toLong()

    // ------------------------------------------------------------------
    // Layout helpers
    // ------------------------------------------------------------------

    private data class Row(val kind: String, val trackIndex: Int, val top: Float, val height: Float)

    private fun rows(): List<Row> {
        val out = ArrayList<Row>()
        var y = rulerH + rowGap
        out.add(Row("main", 0, y, mainH)); y += mainH + rowGap
        val p = project ?: return out
        p.tracks.forEachIndexed { index, track ->
            when (track.kind) {
                TrackKind.LAYER -> { out.add(Row("layer", index, y, layerH)); y += layerH + rowGap }
                TrackKind.AUDIO -> { out.add(Row("audio", index, y, audioH)); y += audioH + rowGap }
                else -> Unit
            }
        }
        return out
    }

    private fun totalHeight(): Float = rows().lastOrNull()?.let { it.top + it.height } ?: (rulerH + mainH)

    private fun clipRect(row: Row, clip: Clip): RectF {
        val x0 = (clip.startMs - scrollMs) * pxPerMs
        val x1 = x0 + clip.effectiveDurationMs() * pxPerMs
        return RectF(x0, row.top + dp(2f), x1, row.top + row.height - dp(2f))
    }

    private fun clipAt(x: Float, y: Float): Clip? {
        val p = project ?: return null
        for (row in rows()) {
            if (y < row.top || y > row.top + row.height) continue
            val track = when (row.kind) {
                "main" -> p.mainTrack()
                else -> p.tracks.getOrNull(row.trackIndex)
            } ?: continue
            for (clip in track.clips) {
                val r = clipRect(row, clip)
                if (x >= r.left && x <= r.right) return clip
            }
        }
        return null
    }

    private fun recompute() {
        val p = project
        if (p != null) {
            // Keep playhead visible after edits.
            val dur = p.totalDurationMs()
            if (playheadMs > dur) playheadMs = dur
        }
        thumbCache.clear()
        postInvalidate()
    }

    // ------------------------------------------------------------------
    // Drawing
    // ------------------------------------------------------------------

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = (totalHeight() + dp(6f)).toInt().coerceAtLeast(dp(120f).toInt())
        setMeasuredDimension(
            MeasureSpec.getSize(widthMeasureSpec),
            MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY),
        )
    }

    override fun onDraw(canvas: Canvas) {
        val p = project
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paintBg)

        drawRuler(canvas)

        if (p == null) return
        val rows = rows()
        for (row in rows) {
            val track = when (row.kind) {
                "main" -> p.mainTrack()
                else -> p.tracks.getOrNull(row.trackIndex)
            } ?: continue
            val bg = when (row.kind) {
                "main" -> ContextCompat.getColor(context, R.color.cutly_surface_high)
                "layer" -> 0x331B2A44
                else -> 0x332A1B44
            }
            canvas.drawRect(0f, row.top, width.toFloat(), row.top + row.height, Paint().apply { color = bg })

            for (clip in track.clips) {
                drawClip(canvas, row, clip, track.kind == TrackKind.AUDIO)
            }

            if (track.clips.isEmpty()) {
                val label = when (row.kind) {
                    "main" -> "Toque em + para adicionar"
                    "layer" -> "Camadas"
                    else -> "Áudio"
                }
                canvas.drawText(label, dp(10f), row.top + row.height / 2f + dp(4f), paintTrackLabel)
            }
        }

        // Beat markers
        for (marker in p.beatMarkers) {
            val x = (marker.timeMs - scrollMs) * pxPerMs
            if (x < 0 || x > width) continue
            canvas.drawLine(x, rulerH, x, height.toFloat(), paintBeat)
        }

        // Drag ghost
        val draggedId = draggingClipId
        if (draggedId != null && dragOffsetMs != 0L) {
            val found = p.findClip(draggedId)
            if (found != null) {
                val (track, clip) = found
                val row = rows().firstOrNull { r ->
                    (r.kind == "main" && track.kind == TrackKind.VIDEO) ||
                        (r.kind == "layer" && track.kind == TrackKind.LAYER) ||
                        (r.kind == "audio" && track.kind == TrackKind.AUDIO)
                }
                if (row != null) {
                    val ghost = clip.copy(startMs = clip.startMs + dragOffsetMs)
                    val rect = clipRect(row, ghost)
                    paintClip.color = ContextCompat.getColor(context, R.color.cutly_primary)
                    paintClip.alpha = 160
                    canvas.drawRoundRect(rect, dp(6f), dp(6f), paintClip)
                    paintClip.alpha = 255
                }
            }
        }

        drawPlayhead(canvas)
    }

    private fun drawRuler(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), rulerH, Paint().apply {
            color = ContextCompat.getColor(context, R.color.cutly_surface_high)
        })
        // Choose a step of ~60px between labels.
        val steps = intArrayOf(100, 250, 500, 1000, 2000, 5000, 10_000, 30_000, 60_000)
        var stepMs = steps.last()
        for (s in steps) {
            if (s * pxPerMs >= 56f) { stepMs = s; break }
        }
        var t = (scrollMs / stepMs) * stepMs
        while (true) {
            val x = (t - scrollMs) * pxPerMs
            if (x > width + 40) break
            if (x >= -40) {
                canvas.drawLine(x, rulerH - dp(5f), x, rulerH, paintRulerLine)
                val label = formatTime(t)
                canvas.drawText(label, x + dp(3f), rulerH - dp(7f), paintRuler)
            }
            t += stepMs
        }
        canvas.drawLine(0f, rulerH, width.toFloat(), rulerH, paintRulerLine)
    }

    private fun drawClip(canvas: Canvas, row: Row, clip: Clip, isAudio: Boolean) {
        val rect = clipRect(row, clip)
        if (rect.right < -4 || rect.left > width + 4) return

        val baseColor = when {
            isAudio -> ContextCompat.getColor(context, R.color.cutly_accent)
            clip.kind == ClipKind.TEXT -> 0xFF7A5AF8.toInt()
            clip.kind == ClipKind.IMAGE -> 0xFF2AA79B.toInt()
            row.kind == "layer" -> 0xFF3D5A98.toInt()
            else -> 0xFF4A4E63.toInt()
        }
        paintClip.color = baseColor
        canvas.drawRoundRect(rect, dp(6f), dp(6f), paintClip)

        // Thumbnail background for video clips.
        if (clip.kind == ClipKind.VIDEO && clip.uri != null && rect.width() > dp(30f)) {
            val key = "${clip.uri}_0"
            val bmp = thumbCache[key]
            if (bmp == null && !pendingThumbs.contains(key)) {
                pendingThumbs.add(key)
                val uri = clip.uri
                if (uri == null) return@drawClip
                ServiceLocator.thumbnails.request(uri, clip.trimInMs, dp(48f).toInt()) { bitmap ->
                    thumbCache[key] = bitmap
                    pendingThumbs.remove(key)
                    postInvalidate()
                }
            }
            if (bmp != null) {
                paintClip.alpha = 90
                val shader = android.graphics.BitmapShader(
                    bmp, android.graphics.Shader.TileMode.REPEAT, android.graphics.Shader.TileMode.CLAMP,
                )
                paintClip.shader = shader
                canvas.drawRoundRect(rect, dp(6f), dp(6f), paintClip)
                paintClip.shader = null
                paintClip.alpha = 255
                // tint
                paintClip.color = baseColor
                paintClip.alpha = 70
                canvas.drawRoundRect(rect, dp(6f), dp(6f), paintClip)
                paintClip.alpha = 255
            }
        }

        // Selection / drag highlight
        if (clip.id == selectedClipId || clip.id == draggingClipId) {
            canvas.drawRoundRect(rect, dp(6f), dp(6f), paintClipSelected)
        }

        // Label
        if (rect.width() > dp(34f)) {
            val label = when {
                clip.kind == ClipKind.TEXT -> clip.text?.text?.take(18) ?: "Texto"
                clip.kind == ClipKind.IMAGE -> "Imagem"
                else -> null
            } ?: clipLabelForKind(clip, isAudio)
            canvas.save()
            canvas.clipRect(rect)
            canvas.drawText(label, rect.left + dp(6f), rect.bottom - dp(7f), paintLabel)
            canvas.restore()
        }

        // Speed badge
        if (clip.kind == ClipKind.VIDEO && clip.speed != 1f && rect.width() > dp(46f)) {
            canvas.drawText("${clip.speed}x", rect.left + dp(6f), rect.top + dp(13f), paintLabel)
        }
    }

    private fun clipLabelForKind(clip: Clip, isAudio: Boolean): String = when {
        isAudio -> "♪ Música"
        else -> "Vídeo"
    }

    private fun drawPlayhead(canvas: Canvas) {
        val x = (playheadMs - scrollMs) * pxPerMs
        if (x < -6 || x > width + 6) return
        canvas.drawLine(x, 0f, x, height.toFloat(), paintPlayhead)
        val head = Path().apply {
            moveTo(x - dp(5f), 0f)
            lineTo(x + dp(5f), 0f)
            lineTo(x, dp(8f))
            close()
        }
        canvas.drawPath(head, paintPlayheadHead)
    }

    private fun formatTime(ms: Long): String {
        val totalSec = ms / 1000
        val m = totalSec / 60
        val s = totalSec % 60
        return if (m > 0) "%d:%02d".format(m, s) else "%d.%01ds".format(s, (ms % 1000) / 100)
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density

    /** Scrolls so [timeMs] is visible (called when the playhead moves externally). */
    fun ensureVisible(timeMs: Long) {
        val x = (timeMs - scrollMs) * pxPerMs
        val margin = width * 0.25f
        when {
            x < margin -> scrollMs = (timeMs - margin / pxPerMs).coerceAtLeast(0f).toLong()
            x > width - margin -> scrollMs = (timeMs - (width - margin) / pxPerMs).coerceAtLeast(0f).toLong()
        }
        postInvalidate()
    }

    fun scrollMs(): Long = scrollMs
}
