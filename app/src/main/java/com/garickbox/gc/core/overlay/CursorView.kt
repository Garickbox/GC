package com.garickbox.gc.core.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.garickbox.gc.core.model.SnapRect

/**
 * Pure non-interactive cursor drawn inside a full-screen FLAG_NOT_TOUCHABLE overlay.
 * Also draws a glowing highlight frame around snapped buttons/links discovered via Accessibility.
 */
class CursorView(context: Context) : View(context) {

    var cursorX: Float = 0f
        set(value) { field = value; invalidate() }

    var cursorY: Float = 0f
        set(value) { field = value; invalidate() }

    var cursorRadiusPx: Float = 26f
        set(value) { field = value; invalidate() }

    var cursorAlpha: Float = 0.92f
        set(value) { field = value.coerceIn(0.2f, 1f); invalidate() }

    var dwellProgress: Float = 0f
        set(value) { field = value.coerceIn(0f, 1f); invalidate() }

    var dragModeActive: Boolean = false
        set(value) { field = value; invalidate() }

    var tintMode: String = "normal"
        set(value) { field = value; invalidate() }

    var snappedRect: SnapRect? = null
        set(value) { field = value; invalidate() }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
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
    private val snapStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
        color = Color.parseColor("#34D399")
    }
    private val snapFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#1A34D399")
    }
    private val centerDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val arcRect = RectF()
    private val targetRectF = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val a = (cursorAlpha * 255).toInt()
        val r = cursorRadiusPx.coerceAtLeast(10f)

        snappedRect?.let { sr ->
            val pad = 6f
            targetRectF.set(sr.left - pad, sr.top - pad, sr.right + pad, sr.bottom + pad)
            snapFillPaint.alpha = (a * 0.16f).toInt()
            snapStrokePaint.alpha = (a * 0.90f).toInt()
            canvas.drawRoundRect(targetRectF, 18f, 18f, snapFillPaint)
            canvas.drawRoundRect(targetRectF, 18f, 18f, snapStrokePaint)
        }

        val hex = when {
            dragModeActive -> "#F59E0B"
            tintMode == "paused" -> "#A855F7"
            tintMode == "lost" -> "#64748B"
            tintMode == "wink" -> "#34D399"
            tintMode == "long" -> "#F43F5E"
            snappedRect != null -> "#34D399"
            else -> "#38BDF8"
        }
        fillPaint.color = Color.parseColor(hex)
        fillPaint.alpha = (a * 0.56f).toInt()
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
