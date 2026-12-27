package com.tarayici.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.tarayici.app.sensor.OrientationTracker

/** Izgara, hedef çerçeve (ArUco'ya göre yeşil/kırmızı), su terazisi ve açı halkası. */
class OverlayView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    var markerVisible = false
        set(value) { field = value; invalidate() }
    var orientation: OrientationTracker.State? = null
        set(value) { field = value; invalidate() }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dp = resources.displayMetrics.density

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        stroke(Color.argb(90, 255, 255, 255), 1f)
        for (i in 1..2) {
            canvas.drawLine(w * i / 3, 0f, w * i / 3, h, paint)
            canvas.drawLine(0f, h * i / 3, w, h * i / 3, paint)
        }
        stroke(if (markerVisible) Color.GREEN else Color.RED, 4f)
        canvas.drawRect(w * 0.1f, h * 0.15f, w * 0.9f, h * 0.85f, paint)

        val s = orientation ?: return
        // Su terazisi: kabarcık ortadaysa telefon yana yatık değil
        val cx = w / 2
        val y = 24 * dp
        stroke(Color.WHITE, 2f)
        canvas.drawRoundRect(cx - 60 * dp, y - 10 * dp, cx + 60 * dp, y + 10 * dp, 10 * dp, 10 * dp, paint)
        fill(if (kotlin.math.abs(s.roll) < 3) Color.GREEN else Color.YELLOW)
        canvas.drawCircle(cx + s.roll.coerceIn(-25f, 25f) * 2 * dp, y, 8 * dp, paint)
        fill(Color.WHITE)
        paint.textSize = 14 * dp
        canvas.drawText("Eğim ${s.elevation.toInt()}°", 8 * dp, y + 5 * dp, paint)

        // Açı halkası: dış = 30°, iç = 60°; beyaz çizgi şu anki yön
        val rx = w - 58 * dp
        val ry = h - 58 * dp
        val step = 360f / OrientationTracker.SECTORS
        s.done.forEachIndexed { layer, sectors ->
            val radius = (48 - layer * 16) * dp
            val box = RectF(rx - radius, ry - radius, rx + radius, ry + radius)
            sectors.forEachIndexed { i, filled ->
                stroke(if (filled) Color.GREEN else Color.argb(110, 200, 200, 200), 11f)
                canvas.drawArc(box, -(i + 1) * step + 1, step - 2, false, paint)
            }
        }
        val a = Math.toRadians(-s.azimuth.toDouble())
        stroke(Color.WHITE, 3f)
        canvas.drawLine(rx, ry, rx + (54 * dp * Math.cos(a)).toFloat(), ry + (54 * dp * Math.sin(a)).toFloat(), paint)
    }

    private fun stroke(color: Int, widthDp: Float) {
        paint.style = Paint.Style.STROKE
        paint.color = color
        paint.strokeWidth = widthDp * dp
    }

    private fun fill(color: Int) {
        paint.style = Paint.Style.FILL
        paint.color = color
    }
}
