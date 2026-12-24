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
import com.garickbox.gc.core.model.SnapRect
import kotlin.math.hypot

/**
 * Renders the virtual cursor in a full-screen TYPE_ACCESSIBILITY_OVERLAY window
 * with FLAG_NOT_TOUCHABLE so touches pass through cleanly.
 * Applies OneEuroFilter + deadzone + max-step clamp so eye tracking stays calm and steady.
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
    private var anchorX = 500f
    private var anchorY = 900f
    private var deadzonePx = 0f

    var currentPoint = CursorPoint(rawX, rawY)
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

    fun attach(config: ModeConfig) {
        if (isAttached) {
            applyConfig(config)
            return
        }
        val bounds = screenBounds()
        rawX = bounds.width() * 0.5f
        rawY = bounds.height() * 0.5f
        anchorX = rawX
        anchorY = rawY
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
        runCatching {
            val density = context.resources.displayMetrics.density
            cursorView?.let { v ->
                v.cursorRadiusPx = (config.cursorSizeDp * density) * 0.5f
                v.cursorAlpha = config.cursorAlpha
            }
            val s = config.smoothingStrength.coerceIn(0f, 1f).toDouble()
            val cutoff = 2.6 - s * 2.15 // at 0.72 -> ~1.05 Hz, very steady
            filterX.minCutoff = cutoff
            filterY.minCutoff = cutoff
            filterX.beta = 0.045 - s * 0.036
            filterY.beta = filterX.beta
            deadzonePx = if (config.activeModeId == "mode2_gaze") config.deadzonePx else 0f
        }
    }

    fun moveDelta(dx: Float, dy: Float, speed: Float, bypassFilter: Boolean = false) {
        val bounds = screenBounds()
        rawX = (rawX + dx * speed).coerceIn(0f, bounds.width().toFloat())
        rawY = (rawY + dy * speed).coerceIn(0f, bounds.height().toFloat())
        if (bypassFilter) {
            anchorX = rawX
            anchorY = rawY
            currentPoint = CursorPoint(rawX, rawY)
            cursorView?.let { v ->
                v.cursorX = rawX
                v.cursorY = rawY
            }
        } else {
            applyFilteredPosition(useDeadzone = false, clampJump = false)
        }
    }

    fun moveTo(x: Float, y: Float) {
        val bounds = screenBounds()
        rawX = x.coerceIn(0f, bounds.width().toFloat())
        rawY = y.coerceIn(0f, bounds.height().toFloat())
        applyFilteredPosition(useDeadzone = true, clampJump = true)
    }

    fun setDwellProgress(progress: Float) {
        cursorView?.dwellProgress = progress
    }

    fun setDragMode(active: Boolean) {
        cursorView?.dragModeActive = active
    }

    fun setTintMode(tint: String) {
        cursorView?.tintMode = tint
    }

    fun setSnapTarget(rect: SnapRect?) {
        cursorView?.snappedRect = rect
    }

    private fun applyFilteredPosition(useDeadzone: Boolean, clampJump: Boolean) {
        val now = System.nanoTime()
        var fx = filterX.filter(rawX.toDouble(), now).toFloat()
        var fy = filterY.filter(rawY.toDouble(), now).toFloat()

        if (clampJump) {
            val dist = hypot(fx - currentPoint.x, fy - currentPoint.y)
            val maxStep = 260f
            if (dist > maxStep) {
                val k = maxStep / dist
                fx = currentPoint.x + (fx - currentPoint.x) * k
                fy = currentPoint.y + (fy - currentPoint.y) * k
            }
        }

        if (useDeadzone && deadzonePx > 1f) {
            val d = hypot(fx - anchorX, fy - anchorY)
            if (d < deadzonePx) {
                fx = anchorX
                fy = anchorY
            } else {
                anchorX = fx
                anchorY = fy
            }
        } else {
            anchorX = fx
            anchorY = fy
        }

        currentPoint = CursorPoint(fx, fy)
        cursorView?.let { v ->
            v.cursorX = fx
            v.cursorY = fy
        }
    }

    fun detach() {
        if (!isAttached) return
        cursorView?.let { v -> runCatching { windowManager.removeView(v) } }
        cursorView = null
        isAttached = false
        filterX.reset()
        filterY.reset()
    }
}
