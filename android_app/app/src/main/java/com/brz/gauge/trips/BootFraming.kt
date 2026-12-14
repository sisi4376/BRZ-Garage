package com.brz.gauge.trips

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import kotlin.math.hypot

/** zoom=1 fills the circle. Translation is in screen diameters, after EXIF rotation. */
internal data class BootFraming(val zoom: Float = 1f, val x: Float = 0f, val y: Float = 0f) {
    fun adjusted(frame: BootFrame, next: Float, dx: Float = 0f, dy: Float = 0f): BootFraming {
        val z = next.coerceIn(frame.fit / 4, 8f)
        fun axis(old: Float, shift: Float, size: Int): Float {
            val limit = maxOf(.45f, z * size / frame.short / 2)
            return (old * z / zoom + shift).coerceIn(-limit, limit)
        }
        val px = axis(x, dx, frame.width)
        val py = axis(y, dy, frame.height)
        // Keep the nearest point of a small picture inside the circular mask.
        val ex = (kotlin.math.abs(px) - z * frame.width / frame.short / 2).coerceAtLeast(0f)
        val ey = (kotlin.math.abs(py) - z * frame.height / frame.short / 2).coerceAtLeast(0f)
        val scale = maxOf(1f, hypot(ex, ey) / .44f)
        return BootFraming(z, px / scale, py / scale)
    }
}

internal class BootFrame(val bitmap: Bitmap, private val orientation: Int = 1) {
    val width = if (orientation in 5..8) bitmap.height else bitmap.width
    val height = if (orientation in 5..8) bitmap.width else bitmap.height
    val short = minOf(width, height).toFloat()
    val fit = short / hypot(width.toFloat(), height.toFloat())

    fun draw(canvas: Canvas, side: Float, framing: BootFraming) {
        canvas.drawColor(Color.BLACK)
        canvas.save()
        canvas.translate(side * (.5f + framing.x), side * (.5f + framing.y))
        val s = side * framing.zoom / short
        canvas.scale(s, s)
        canvas.rotate(when (orientation) {
            3, 4 -> 180f
            5, 8 -> -90f
            6, 7 -> 90f
            else -> 0f
        })
        if (orientation == 2 || orientation == 4 || orientation == 5 || orientation == 7) canvas.scale(-1f, 1f)
        val w = bitmap.width / 2f
        val h = bitmap.height / 2f
        canvas.drawBitmap(bitmap, null, RectF(-w, -h, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
        canvas.restore()
    }
}
