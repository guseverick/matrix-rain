// SPDX-License-Identifier: GPL-3.0-or-later
package org.blacktriangle.matrixrain

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ComposeShader
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Hue/saturation color wheel: angle = hue, distance from center = saturation.
 * Brightness (value) is controlled separately (see SettingsActivity's brightness
 * SeekBar) rather than baked into the wheel — standard split for this kind of
 * picker, keeps the wheel itself always fully legible. */
class ColorWheelView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : View(context, attrs) {

    var value: Float = 1f
    var onColorPicked: ((Int) -> Unit)? = null

    private var radius = 0f
    private var centerX = 0f
    private var centerY = 0f
    private var hue = 0f
    private var sat = 0f
    private val wheelPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val markerPaintOuter = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f
        color = Color.WHITE
    }
    private val markerPaintInner = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = Color.BLACK
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        centerX = w / 2f
        centerY = h / 2f
        radius = min(w, h) / 2f
        if (radius <= 0f) return
        val hues = IntArray(361) { Color.HSVToColor(floatArrayOf(it.toFloat(), 1f, 1f)) }
        val sweep = SweepGradient(centerX, centerY, hues, null)
        val whiteToTransparent = RadialGradient(
            centerX, centerY, radius, Color.WHITE, 0x00FFFFFF, Shader.TileMode.CLAMP)
        wheelPaint.shader = ComposeShader(sweep, whiteToTransparent, PorterDuff.Mode.SRC_OVER)
    }

    override fun onDraw(canvas: Canvas) {
        if (radius <= 0f) return
        canvas.drawCircle(centerX, centerY, radius, wheelPaint)
        val angleRad = Math.toRadians(hue.toDouble())
        val dist = sat * radius
        val mx = centerX + (dist * cos(angleRad)).toFloat()
        val my = centerY + (dist * sin(angleRad)).toFloat()
        canvas.drawCircle(mx, my, 16f, markerPaintOuter)
        canvas.drawCircle(mx, my, 16f, markerPaintInner)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (radius <= 0f || !isEnabled) return false
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                // Otherwise the enclosing ScrollView (activity_settings.xml) steals
                // the gesture once the drag exceeds touch slop and scrolls the page
                // instead of moving the marker — SeekBars do this internally, which
                // is why they don't need it here too.
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        when (event.action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                val dx = event.x - centerX
                val dy = event.y - centerY
                var dist = sqrt(dx * dx + dy * dy)
                if (dist > radius) dist = radius
                var angle = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
                if (angle < 0) angle += 360f
                hue = angle
                sat = (dist / radius).coerceIn(0f, 1f)
                invalidate()
                onColorPicked?.invoke(currentColor())
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    fun currentColor(): Int = Color.HSVToColor(floatArrayOf(hue, sat, value.coerceIn(0.05f, 1f)))

    /** Positions the marker to match an existing color (e.g. when opening Settings). */
    fun setColor(color: Int) {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hue = hsv[0]
        sat = hsv[1]
        value = hsv[2]
        invalidate()
    }
}
