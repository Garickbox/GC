package com.garickbox.gc.core.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.WindowManager
import com.garickbox.gc.core.control.OneEuroFilter
import com.garickbox.gc.core.model.CursorPoint
import com.garickbox.gc.core.model.ModeConfig

/**
 * Renders the virtual cursor in a full-screen TYPE_ACCESSIBILITY_OVERLAY window
 * with FLAG_NOT_TOUCHABLE so touches always pass through to underlying apps.
 * Uses real physical display bounds to keep coordinates 1:1 with dispatchGesture().
 */
class OverlayRenderer(
    private val context: Context,
    private val windowManager: WindowManager,
) {
    private var cursorView: CursorView? = null
    private var isAttached = false

    private val filterX = OneEuroFilter()
    private val filterY = OneEuroFilter()

    private var rawX = 500f
    private var rawY = 900f
    var currentPoint = CursorPoint(rawX, rawY)
        private set

    fun screenBounds(): Rect {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            windowManager.currentWindowMetrics.bounds
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            val size = Point().also { windowManager.defaultDisplay.getRealSize(it) }
            Rect(0, 0, size.x.coerceAtLeast(dm.widthPixels), size.y.coerceAtLeast(dm.heightPixels))
        }
    }

    fun attach(config: ModeConfig) {
        if (isAttached) {
            applyConfig(config)
            return
        }
        val bounds = screenBounds()
        rawX = bounds.width() * 0.5f
        rawY = bounds.height() * 0.5f
        currentPoint = CursorPoint(rawX, rawY)

        val view = CursorView(context).apply {
            cursorX = rawX
            cursorY = rawY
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

    fun applyConfig(config: ModeConfig) {
        val density = context.resources.displayMetrics.density
        cursorView?.let { v ->
            v.cursorRadiusPx = (config.cursorSizeDp * density) * 0.5f
            v.cursorAlpha = config.cursorAlpha
        }
        // Higher smoothingStrength -> lower cutoff -> steadier cursor
        val cutoff = 3.0 - config.smoothingStrength.coerceIn(0f, 1f) * 2.1
        filterX.minCutoff = cutoff
        filterY.minCutoff = cutoff
        filterX.beta = 0.06 - config.smoothingStrength.coerceIn(0f, 1f) * 0.04
        filterY.beta = filterX.beta
    }

    fun moveDelta(dx: Float, dy: Float, speed: Float) {
        val bounds = screenBounds()
        rawX = (rawX + dx * speed).coerceIn(0f, bounds.width().toFloat())
        rawY = (rawY + dy * speed).coerceIn(0f, bounds.height().toFloat())
        applyFilteredPosition()
    }

    fun moveTo(x: Float, y: Float) {
        val bounds = screenBounds()
        rawX = x.coerceIn(0f, bounds.width().toFloat())
        rawY = y.coerceIn(0f, bounds.height().toFloat())
        applyFilteredPosition()
    }

    fun setDwellProgress(progress: Float) {
        cursorView?.dwellProgress = progress
    }

    fun setDragMode(active: Boolean) {
        cursorView?.dragModeActive = active
    }

    private fun applyFilteredPosition() {
        val now = System.nanoTime()
        val fx = filterX.filter(rawX.toDouble(), now).toFloat()
        val fy = filterY.filter(rawY.toDouble(), now).toFloat()
        currentPoint = CursorPoint(fx, fy)
        cursorView?.let { v ->
            v.cursorX = fx
            v.cursorY = fy
        }
    }

    fun detach() {
        if (!isAttached) return
        cursorView?.let { v ->
            runCatching { windowManager.removeView(v) }
        }
        cursorView = null
        isAttached = false
        filterX.reset()
        filterY.reset()
    }
}
