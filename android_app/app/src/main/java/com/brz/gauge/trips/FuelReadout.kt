package com.brz.gauge.trips

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import kotlin.math.roundToInt

internal class FuelReadout(context: Context, light: Boolean) : LinearLayout(context) {
    private fun dp(n: Int) = (n * resources.displayMetrics.density).roundToInt()
    private val ink = if (light) Color.rgb(24, 29, 39) else Color.WHITE
    private val muted = if (light) Color.rgb(69, 83, 101) else Color.rgb(209, 221, 234)
    private fun value(size: Float, color: Int) = TextView(context).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textSize = size
        includeFontPadding = false
        setTextColor(color)
    }
    private val percent = value(17f, ink)
    private val volume = value(15f, muted)
    private val pump = PumpIcon(context, muted)
    private val approx = value(19f, muted).apply {
        gravity = Gravity.CENTER
        text = "≈"
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private fun row(icon: View, text: TextView) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        isBaselineAligned = false
        addView(icon, LayoutParams(dp(18), if (icon === pump) dp(18) else -2))
        addView(text, LayoutParams(-2, -2).apply { marginStart = dp(6) })
    }
    private val percentRow = row(pump, percent)
    private val volumeRow = row(approx, volume)
    private val note = value(12f, muted)

    init {
        orientation = VERTICAL
        addView(percentRow)
        addView(volumeRow, LayoutParams(-2, -2).apply { topMargin = dp(1) })
        addView(note, LayoutParams(-2, -2).apply { gravity = Gravity.END })
        setPadding(0, 0, 0, dp(2))
    }

    fun bind(level: Double?, tankLitres: Double, manual: Boolean) {
        val hasLevel = level != null
        percentRow.visibility = if (hasLevel) VISIBLE else GONE
        volumeRow.visibility = percentRow.visibility
        note.visibility = if (!hasLevel || manual) VISIBLE else GONE
        if (level == null) {
            note.text = "油量暂不可用"
            return
        }
        if (manual) note.text = "App 估算"
        val locale = Locale.getDefault()
        percent.text = String.format(locale, "%.0f%%", level)
        // Compute litres from the measured level before rounding the percentage for display.
        volume.text = String.format(locale, "%.1f L", tankLitres * level / 100.0)
        percent.contentDescription = "剩余油量 ${percent.text}"
        volume.contentDescription = "约 ${volume.text}"
    }
}

// The same four outlines as create_fuel_level_row in ui_ScreenPageEasterEgg.c.
private class PumpIcon(context: Context, color: Int) : View(context) {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = 2.3f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val outline = Path().apply {
        moveTo(3f, 26f); lineTo(3f, 3f); lineTo(18f, 3f); lineTo(18f, 26f)
        addRect(7f, 7f, 14f, 13f, Path.Direction.CW)
        moveTo(1f, 26f); lineTo(20f, 26f)
        moveTo(18f, 17f); lineTo(22f, 17f); lineTo(22f, 23f)
        lineTo(27f, 23f); lineTo(27f, 10f); lineTo(22f, 5f)
    }
    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.scale(width / 29f, height / 29f)
        canvas.drawPath(outline, stroke)
        canvas.restore()
    }
}
