package com.garickbox.gc.core.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.garickbox.gc.core.model.SnapRect

/**
 * Pure non-interactive cursor overlay rendered with FLAG_NOT_TOUCHABLE.
 * Draws a crisp glowing frame around real interactive targets under the cursor.
 */
class CursorView(context: Context) : View(context) {

    var cursorX: Float = 0f
        set(value) { field = value; invalidate() }

    var cursorY: Float = 0f
        set(value) { field = value; invalidate() }

    var cursorRadiusPx: Float = 24f
        set(value) { field = value; invalidate() }

    var cursorAlpha: Float = 0.92f
        set(value) { field = value.coerceIn(0.25f, 1f); invalidate() }

    var tintMode: String = "normal"
        set(value) { field = value; invalidate() }

    var snappedRect: SnapRect? = null
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = Color.WHITE
    }
    private val outerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.parseColor("#CC0F172A")
    }
    private val centerDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val snapFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#10B981")
    }
    private val snapStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
        color = Color.parseColor("#34D399")
    }
    private val targetRectF = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val a = (cursorAlpha * 255).toInt()
        val r = cursorRadiusPx.coerceAtLeast(10f)

        snappedRect?.let { sr ->
            val pad = 5f
            targetRectF.set(sr.left - pad, sr.top - pad, sr.right + pad, sr.bottom + pad)
            snapFillPaint.alpha = (a * 0.14f).toInt()
            snapStrokePaint.alpha = (a * 0.88f).toInt()
            canvas.drawRoundRect(targetRectF, 16f, 16f, snapFillPaint)
            canvas.drawRoundRect(targetRectF, 16f, 16f, snapStrokePaint)
        }

        val hex = when {
            tintMode == "paused" -> "#A855F7"
            tintMode == "tap" -> "#FBBF24"
            tintMode == "long" -> "#F43F5E"
            snappedRect != null -> "#34D399"
            else -> "#10B981"
        }
        fillPaint.color = Color.parseColor(hex)
        fillPaint.alpha = (a * 0.56f).toInt()
        strokePaint.alpha = a
        outerRingPaint.alpha = a
        centerDotPaint.alpha = a

        canvas.drawCircle(cursorX, cursorY, r, fillPaint)
        canvas.drawCircle(cursorX, cursorY, r + 2f, outerRingPaint)
        canvas.drawCircle(cursorX, cursorY, r, strokePaint)
        canvas.drawCircle(cursorX, cursorY, (r * 0.18f).coerceAtLeast(3f), centerDotPaint)
    }
}
