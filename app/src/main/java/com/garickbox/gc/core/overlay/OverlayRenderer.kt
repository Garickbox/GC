package com.garickbox.gc.core.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.WindowManager
import com.garickbox.gc.core.model.CursorPoint
import com.garickbox.gc.core.model.GyroConfig
import com.garickbox.gc.core.model.SnapRect

/**
 * Full-screen FLAG_NOT_TOUCHABLE virtual cursor overlay with a timestamped history ring buffer
 * so body-tap clicks always roll back to where the cursor was BEFORE finger impact.
 */
class OverlayRenderer(
    private val context: Context,
    private val windowManager: WindowManager,
) {
    private var cursorView: CursorView? = null
    private var isAttached = false
    private val history = CursorHistory(maxSamples = 80)

    private var posX = 500f
    private var posY = 900f

    var currentPoint = CursorPoint(posX, posY)
        private set

    fun screenBounds(): Rect {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                windowManager.currentWindowMetrics.bounds
            } else {
                val dm = DisplayMetrics()
                @Suppress("DEPRECATION")
                val size = Point().also { windowManager.defaultDisplay.getRealSize(it) }
                Rect(0, 0, size.x.coerceAtLeast(dm.widthPixels), size.y.coerceAtLeast(dm.heightPixels))
            }
        }.getOrElse {
            val dm = context.resources.displayMetrics
            Rect(0, 0, dm.widthPixels.coerceAtLeast(720), dm.heightPixels.coerceAtLeast(1280))
        }
    }

    fun attach(config: GyroConfig) {
        if (isAttached) {
            applyConfig(config)
            return
        }
        val bounds = screenBounds()
        posX = bounds.width() * 0.5f
        posY = bounds.height() * 0.5f
        currentPoint = CursorPoint(posX, posY)
        history.clear()
        history.record(System.nanoTime(), posX, posY)

        val view = CursorView(context).apply {
            cursorX = posX
            cursorY = posY
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        runCatching {
            windowManager.addView(view, lp)
            cursorView = view
            isAttached = true
            applyConfig(config)
        }
    }

    fun applyConfig(config: GyroConfig) {
        runCatching {
            val density = context.resources.displayMetrics.density
            cursorView?.let { v ->
                v.cursorRadiusPx = (config.cursorSizeDp * density) * 0.5f
                v.cursorAlpha = config.cursorAlpha
            }
        }
    }

    fun moveDelta(dx: Float, dy: Float) {
        val bounds = screenBounds()
        posX = (posX + dx).coerceIn(0f, bounds.width().toFloat())
        posY = (posY + dy).coerceIn(0f, bounds.height().toFloat())
        currentPoint = CursorPoint(posX, posY)
        history.record(System.nanoTime(), posX, posY)
        cursorView?.let { v ->
            v.cursorX = posX
            v.cursorY = posY
        }
    }

    fun moveTo(x: Float, y: Float) {
        val bounds = screenBounds()
        posX = x.coerceIn(0f, bounds.width().toFloat())
        posY = y.coerceIn(0f, bounds.height().toFloat())
        currentPoint = CursorPoint(posX, posY)
        history.record(System.nanoTime(), posX, posY)
        cursorView?.let { v ->
            v.cursorX = posX
            v.cursorY = posY
        }
    }

    fun center() {
        val b = screenBounds()
        moveTo(b.width() * 0.5f, b.height() * 0.5f)
    }

    fun pointBeforeMs(rollbackMs: Int): CursorPoint {
        val target = System.nanoTime() - rollbackMs.coerceIn(0, 300).toLong() * 1_000_000L
        return history.pointAtOrBefore(target, currentPoint)
    }

    fun setTintMode(tint: String) {
        cursorView?.tintMode = tint
    }

    fun setSnapTarget(rect: SnapRect?) {
        cursorView?.snappedRect = rect
    }

    fun detach() {
        if (!isAttached) return
        cursorView?.let { v -> runCatching { windowManager.removeView(v) } }
        cursorView = null
        isAttached = false
        history.clear()
    }
}
