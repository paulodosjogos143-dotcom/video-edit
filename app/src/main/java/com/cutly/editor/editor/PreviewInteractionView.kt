package com.cutly.editor.editor

import androidx.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.abs

/**
 * Transparent layer over the preview surface handling:
 *  - pinch → manual zoom of the selected clip (both ends of the Ken Burns
 *    range move together);
 *  - drag → pan the selected clip;
 *  - single tap → play/pause.
 */
class PreviewInteractionView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    interface Listener {
        fun onTap()
        /** Manual zoom gesture; [scale] is relative (1 = unchanged). */
        fun onManualZoom(scale: Float, panX: Float, panY: Float)
        fun onGestureEnd()
    }

    var listener: Listener? = null

    private var baseScale = 1f
    private var basePanX = 0f
    private var basePanY = 0f
    private var currentScale = 1f
    private var currentPanX = 0f
    private var currentPanY = 0f
    private var gestureActive = false

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            if (!gestureActive) {
                gestureActive = true
                baseScale = currentScale
                basePanX = currentPanX
                basePanY = currentPanY
            }
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            currentScale = (baseScale * detector.scaleFactor).coerceIn(1f, 4f)
            listener?.onManualZoom(currentScale, currentPanX, currentPanY)
            return true
        }
    })

    private val tapDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            listener?.onTap()
            return true
        }
    })

    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var panning = false

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        tapDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = event.x
                lastTouchY = event.y
                panning = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount == 1 && gestureActive && currentScale > 1.02f) {
                    val dx = (event.x - lastTouchX) / width * 2f
                    val dy = (event.y - lastTouchY) / height * 2f
                    currentPanX = (currentPanX + dx).coerceIn(-1f, 1f)
                    currentPanY = (currentPanY - dy).coerceIn(-1f, 1f)
                    panning = true
                    listener?.onManualZoom(currentScale, currentPanX, currentPanY)
                }
                lastTouchX = event.x
                lastTouchY = event.y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (gestureActive) {
                    gestureActive = false
                    panning = false
                    listener?.onGestureEnd()
                }
            }
        }
        return true
    }

    /** Called by the editor when the selection changes (resets the gesture base). */
    fun reset(scale: Float, panX: Float, panY: Float) {
        currentScale = scale
        currentPanX = panX
        currentPanY = panY
        baseScale = scale
        basePanX = panX
        basePanY = panY
        gestureActive = false
    }

    fun isGestureActive(): Boolean = gestureActive
}
