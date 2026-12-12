package com.cutly.editor.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import androidx.media3.common.OverlaySettings
import androidx.media3.effect.CanvasOverlay
import androidx.media3.effect.StaticOverlaySettings
import com.cutly.core.model.LayerSpec
import com.cutly.core.model.TextSpec

/**
 * A single composition-level overlay (text or image) with a time window.
 *
 * The overlay draws on the compositor's output canvas, which matches the
 * export resolution, and fades in/out at its edges so cuts never pop.
 */
class CutlyCanvasOverlay(
    private val startMs: Long,
    private val endMs: Long,
    private val fadeInMs: Long,
    private val fadeOutMs: Long,
    private val drawer: Drawer,
) : CanvasOverlay(/* useInputFrameSize= */ true) {

    interface Drawer {
        fun draw(canvas: Canvas, timeMs: Long)
    }

    override fun onDraw(canvas: Canvas, presentationTimeUs: Long) {
        val timeMs = presentationTimeUs / 1000
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        if (timeMs < startMs || timeMs >= endMs) return
        drawer.draw(canvas, timeMs)
    }

    override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
        val timeMs = presentationTimeUs / 1000
        var alpha = 0f
        if (timeMs in startMs until endMs) {
            alpha = 1f
            if (fadeInMs > 0 && timeMs - startMs < fadeInMs) {
                alpha = (timeMs - startMs).toFloat() / fadeInMs.toFloat()
            }
            val remaining = endMs - timeMs
            if (fadeOutMs > 0 && remaining < fadeOutMs) {
                alpha = minOf(alpha, remaining.toFloat() / fadeOutMs.toFloat())
            }
        }
        return StaticOverlaySettings.Builder()
            .setAlphaScale(alpha.coerceIn(0f, 1f))
            .build()
    }
}

object OverlayFactory {

    fun forText(spec: TextSpec, startMs: Long, endMs: Long): CutlyCanvasOverlay =
        CutlyCanvasOverlay(startMs, endMs, 160, 160, TextDrawer(spec))

    fun forImage(
        context: Context,
        uri: String,
        layer: LayerSpec,
        rotationDeg: Int,
        startMs: Long,
        endMs: Long,
    ): CutlyCanvasOverlay =
        CutlyCanvasOverlay(
            startMs,
            endMs,
            160,
            160,
            ImageDrawer(context, uri, layer, rotationDeg),
        )
}

/** Draws a text block, scaled against a 1080-tall reference canvas. */
private class TextDrawer(private val spec: TextSpec) : CutlyCanvasOverlay.Drawer {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: Canvas, timeMs: Long) {
        val w = canvas.width.toFloat()
        val h = canvas.height.toFloat()
        val scale = h / 1080f

        val lines = spec.text.split('\n')
        paint.textSize = spec.fontSize * scale
        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = when {
            spec.bold && spec.italic -> Typeface.create(Typeface.DEFAULT, Typeface.BOLD_ITALIC)
            spec.bold -> Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            spec.italic -> Typeface.create(Typeface.DEFAULT, Typeface.ITALIC)
            else -> Typeface.DEFAULT
        }
        paint.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)

        val lineHeight = paint.textSize * 1.2f
        val totalHeight = lineHeight * lines.size
        val cx = spec.cx * w
        val cy = spec.cy * h
        val firstBaseline = cy - totalHeight / 2f + paint.textSize * 0.85f

        if (spec.backgroundColor != Color.TRANSPARENT) {
            var maxWidth = 0f
            for (line in lines) maxWidth = maxOf(maxWidth, paint.measureText(line))
            val padX = paint.textSize * 0.45f
            val padY = paint.textSize * 0.3f
            val rect = RectF(
                cx - maxWidth / 2f - padX,
                cy - totalHeight / 2f - padY,
                cx + maxWidth / 2f + padX,
                cy + totalHeight / 2f + padY,
            )
            paint.color = spec.backgroundColor
            canvas.drawRoundRect(rect, rect.height() / 2f, rect.height() / 2f, paint)
        }

        if (spec.strokeWidth > 0) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = spec.strokeWidth * scale
            paint.strokeJoin = Paint.Join.ROUND
            paint.color = spec.strokeColor
            var i = 0
            for (line in lines) {
                canvas.drawText(line, cx, firstBaseline + i * lineHeight, paint)
                i++
            }
            paint.style = Paint.Style.FILL
        }

        paint.color = spec.color
        if (spec.shadow) {
            paint.setShadowLayer(
                paint.textSize * 0.12f,
                0f,
                paint.textSize * 0.05f,
                0xAA000000.toInt(),
            )
        }
        var i = 0
        for (line in lines) {
            canvas.drawText(line, cx, firstBaseline + i * lineHeight, paint)
            i++
        }
        paint.clearShadowLayer()
    }
}

/** Draws an image sticker with rotation, corner radius and alpha. */
private class ImageDrawer(
    context: Context,
    private val uri: String,
    private val layer: LayerSpec,
    private val rotationDeg: Int,
) : CutlyCanvasOverlay.Drawer {
    private val appContext = context.applicationContext
    private var bitmap: Bitmap? = null
    private var loaded = false

    override fun draw(canvas: Canvas, timeMs: Long) {
        if (!loaded) {
            loaded = true
            bitmap = loadBitmap()
        }
        val bmp = bitmap ?: return
        val w = canvas.width.toFloat()
        val h = canvas.height.toFloat()
        val destW = layer.widthFrac * w
        val destH = destW * bmp.height / bmp.width
        val cx = layer.cx * w
        val cy = layer.cy * h
        val radius = layer.cornerRadiusFrac * destW

        canvas.save()
        canvas.rotate(rotationDeg + layer.rotationDeg, cx, cy)
        if (radius > 1f) {
            val path = Path()
            path.addRoundRect(
                RectF(cx - destW / 2f, cy - destH / 2f, cx + destW / 2f, cy + destH / 2f),
                radius,
                radius,
                Path.Direction.CW,
            )
            canvas.clipPath(path)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.alpha = (layer.alpha * 255).toInt().coerceIn(0, 255)
        canvas.drawBitmap(
            bmp,
            null,
            RectF(cx - destW / 2f, cy - destH / 2f, cx + destW / 2f, cy + destH / 2f),
            paint,
        )
        canvas.restore()
    }

    private fun loadBitmap(): Bitmap? = runCatching {
        val resolver = appContext.contentResolver
        val imageUri = android.net.Uri.parse(uri)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(imageUri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        val target = 1600
        while (bounds.outWidth / (sample * 2) >= target && bounds.outHeight / (sample * 2) >= target) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        resolver.openInputStream(imageUri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    }.getOrNull()
}
