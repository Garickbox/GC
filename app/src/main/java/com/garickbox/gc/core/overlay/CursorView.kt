package com.garickbox.gc.core.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * Pure non-interactive cursor drawn inside a full-screen FLAG_NOT_TOUCHABLE overlay.
 * Supports dwell-click radial progress ring and color states for drag / pause / wink / long-click.
 */
class CursorView(context: Context) : View(context) {

    var cursorX: Float = 0f
        set(value) {
            field = value
            invalidate()
        }

    var cursorY: Float = 0f
        set(value) {
            field = value
            invalidate()
        }

    var cursorRadiusPx: Float = 26f
        set(value) {
            field = value
            invalidate()
        }

    var cursorAlpha: Float = 0.92f
        set(value) {
            field = value.coerceIn(0.2f, 1f)
            invalidate()
        }

    var dwellProgress: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    var dragModeActive: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    var tintMode: String = "normal"
        set(value) {
            field = value
            invalidate()
        }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
        color = Color.WHITE
    }
    private val outerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = Color.parseColor("#0F172A")
    }
    private val dwellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 8f
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#34D399")
    }
    private val centerDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val arcRect = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val a = (cursorAlpha * 255).toInt()
        val r = cursorRadiusPx.coerceAtLeast(10f)
        val hex = when {
            dragModeActive -> "#F59E0B"
            tintMode == "paused" -> "#A855F7"
            tintMode == "wink" -> "#34D399"
            tintMode == "long" -> "#F43F5E"
            else -> "#38BDF8"
        }
        fillPaint.color = Color.parseColor(hex)
        fillPaint.alpha = (a * 0.58f).toInt()
        strokePaint.alpha = a
        outerRingPaint.alpha = a
        centerDotPaint.alpha = a

        canvas.drawCircle(cursorX, cursorY, r, fillPaint)
        canvas.drawCircle(cursorX, cursorY, r + 2f, outerRingPaint)
        canvas.drawCircle(cursorX, cursorY, r, strokePaint)
        canvas.drawCircle(cursorX, cursorY, (r * 0.16f).coerceAtLeast(3f), centerDotPaint)

        if (dwellProgress > 0.01f) {
            val pad = r + 10f
            arcRect.set(cursorX - pad, cursorY - pad, cursorX + pad, cursorY + pad)
            dwellPaint.color = if (tintMode == "long") Color.parseColor("#F43F5E") else Color.parseColor("#34D399")
            dwellPaint.alpha = a
            canvas.drawArc(arcRect, -90f, dwellProgress * 360f, false, dwellPaint)
        }
    }
}
