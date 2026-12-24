package com.garickbox.gc.feature.mode1

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.garickbox.gc.core.control.ControlSource
import com.garickbox.gc.core.model.ControlCommand
import com.garickbox.gc.core.model.CursorPoint
import com.garickbox.gc.core.model.ModeConfig
import com.garickbox.gc.core.model.ScrollDirection
import kotlinx.coroutines.CoroutineScope
import kotlin.math.abs

/**
 * Mode 1 (MVP): floating relative touchpad panel rendered in its OWN touchable
 * TYPE_ACCESSIBILITY_OVERLAY window, completely decoupled from the cursor window.
 */
class TouchpadControlSource(
    private val context: Context,
    private val windowManager: WindowManager,
) : ControlSource {

    override val id: String = "mode1_touchpad"
    override val title: String = "Режим 1 · Курсор (Тачпад)"
    override val description: String = "Плавающий тачпад с кнопками клика, 2×, долгого нажатия и прокрутки."

    private var sink: ((ControlCommand) -> Unit)? = null
    private var panelView: LinearLayout? = null
    private var bubbleView: TextView? = null
    private var panelLp: WindowManager.LayoutParams? = null
    private var bubbleLp: WindowManager.LayoutParams? = null
    private var isCollapsed = false
    private var temporarilyHidden = false

    override fun start(scope: CoroutineScope, config: ModeConfig, sink: (ControlCommand) -> Unit) {
        this.sink = sink
        attachPanel()
    }

    override fun stop() {
        removeViewSafe(panelView)
        removeViewSafe(bubbleView)
        panelView = null
        bubbleView = null
        panelLp = null
        bubbleLp = null
        sink = null
        isCollapsed = false
        temporarilyHidden = false
    }

    /**
     * Prevents tapping the touchpad panel itself if the cursor happens to sit over it.
     */
    fun temporarilyHideIfCovering(pt: CursorPoint): Boolean {
        val v = if (isCollapsed) bubbleView else panelView
        if (v == null || v.visibility != View.VISIBLE) return false
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        val rect = Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
        if (!rect.contains(pt.x.toInt(), pt.y.toInt())) return false
        v.visibility = View.INVISIBLE
        temporarilyHidden = true
        return true
    }

    fun restoreVisibility() {
        if (!temporarilyHidden) return
        temporarilyHidden = false
        val v = if (isCollapsed) bubbleView else panelView
        v?.visibility = View.VISIBLE
    }

    private fun attachPanel() {
        if (panelView != null) {
            panelView?.visibility = if (isCollapsed) View.GONE else View.VISIBLE
            bubbleView?.visibility = if (isCollapsed) View.VISIBLE else View.GONE
            return
        }

        val density = context.resources.displayMetrics.density
        val pad = (10 * density).toInt()

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E60B1222"))
                cornerRadius = 18 * density
                setStroke((1.5f * density).toInt(), Color.parseColor("#38BDF8"))
            }
        }

        // Draggable header bar to reposition the touchpad anywhere on screen
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, (6 * density).toInt())
        }
        val titleTv = TextView(context).apply {
            text = "⋮⋮ GC Тачпад"
            setTextColor(Color.parseColor("#7DD3FC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val minBtn = smallButton("—") { toggleCollapse(true) }
        val closeBtn = smallButton("✕") { sink?.invoke(ControlCommand.HideControls) }
        header.addView(titleTv)
        header.addView(minBtn)
        header.addView(closeBtn)

        // Relative trackpad zone
        val padArea = TextView(context).apply {
            text = "Води пальцем здесь\n(тап = клик)"
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            layoutParams = LinearLayout.LayoutParams(
                (210 * density).toInt(),
                (118 * density).toInt(),
            )
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E293B"))
                cornerRadius = 12 * density
                setStroke((1 * density).toInt(), Color.parseColor("#334155"))
            }
        }

        var lastX = 0f
        var lastY = 0f
        var totalMove = 0f
        var downTime = 0L
        padArea.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastX = ev.rawX
                    lastY = ev.rawY
                    totalMove = 0f
                    downTime = System.currentTimeMillis()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - lastX
                    val dy = ev.rawY - lastY
                    lastX = ev.rawX
                    lastY = ev.rawY
                    totalMove += abs(dx) + abs(dy)
                    sink?.invoke(ControlCommand.MoveDelta(dx, dy))
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val elapsed = System.currentTimeMillis() - downTime
                    if (totalMove < 14 * density && elapsed < 260L) {
                        sink?.invoke(ControlCommand.Click)
                    }
                    true
                }
                else -> false
            }
        }

        // Primary action row
        val row1 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (6 * density).toInt(), 0, 0)
        }
        row1.addView(actionButton("Клик", "#0EA5E9") { sink?.invoke(ControlCommand.Click) })
        row1.addView(actionButton("2×", "#334155") { sink?.invoke(ControlCommand.DoubleClick) })
        row1.addView(actionButton("Долгий", "#334155") { sink?.invoke(ControlCommand.LongClick) })

        // Scroll & drag row
        val row2 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (5 * density).toInt(), 0, 0)
        }
        row2.addView(actionButton("▲", "#1E293B") { sink?.invoke(ControlCommand.Scroll(ScrollDirection.UP)) })
        row2.addView(actionButton("▼", "#1E293B") { sink?.invoke(ControlCommand.Scroll(ScrollDirection.DOWN)) })
        row2.addView(actionButton("Тянуть", "#B45309") { sink?.invoke(ControlCommand.ToggleDragMode) })

        container.addView(header)
        container.addView(padArea)
        container.addView(row1)
        container.addView(row2)

        val lp = overlayParams(
            width = WindowManager.LayoutParams.WRAP_CONTENT,
            height = WindowManager.LayoutParams.WRAP_CONTENT,
            x = (16 * density).toInt(),
            y = (180 * density).toInt(),
        )
        attachDragToMove(header, container, lp)

        val bubble = TextView(context).apply {
            text = "GC"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            layoutParams = LinearLayout.LayoutParams((46 * density).toInt(), (46 * density).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E60284C7"))
                setStroke((2 * density).toInt(), Color.WHITE)
            }
            visibility = View.GONE
            setOnClickListener { toggleCollapse(false) }
        }
        val bLp = overlayParams(
            width = (46 * density).toInt(),
            height = (46 * density).toInt(),
            x = (12 * density).toInt(),
            y = (220 * density).toInt(),
        )
        attachDragToMove(bubble, bubble, bLp, clickToExpand = true)

        runCatching {
            windowManager.addView(container, lp)
            windowManager.addView(bubble, bLp)
            panelView = container
            panelLp = lp
            bubbleView = bubble
            bubbleLp = bLp
        }
    }

    private fun toggleCollapse(collapse: Boolean) {
        isCollapsed = collapse
        panelView?.visibility = if (collapse) View.GONE else View.VISIBLE
        bubbleView?.visibility = if (collapse) View.VISIBLE else View.GONE
    }

    private fun attachDragToMove(
        handle: View,
        targetView: View,
        lp: WindowManager.LayoutParams,
        clickToExpand: Boolean = false,
    ) {
        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = 0f
        handle.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initX = lp.x
                    initY = lp.y
                    touchX = ev.rawX
                    touchY = ev.rawY
                    moved = 0f
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - touchX
                    val dy = ev.rawY - touchY
                    moved += abs(dx) + abs(dy)
                    lp.x = initX + dx.toInt()
                    lp.y = initY + dy.toInt()
                    runCatching { windowManager.updateViewLayout(targetView, lp) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (clickToExpand && moved < 16f) toggleCollapse(false)
                    true
                }
                else -> false
            }
        }
    }

    private fun actionButton(label: String, hexColor: String, onClick: () -> Unit): Button {
        val d = context.resources.displayMetrics.density
        return Button(context).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding((6 * d).toInt(), (4 * d).toInt(), (6 * d).toInt(), (4 * d).toInt())
            minHeight = (34 * d).toInt()
            minimumHeight = (34 * d).toInt()
            minWidth = 0
            minimumWidth = 0
            background = GradientDrawable().apply {
                setColor(Color.parseColor(hexColor))
                cornerRadius = 9 * d
            }
            layoutParams = LinearLayout.LayoutParams(0, (34 * d).toInt(), 1f).apply {
                marginEnd = (4 * d).toInt()
            }
            setOnClickListener { onClick() }
        }
    }

    private fun smallButton(label: String, onClick: () -> Unit): TextView {
        val d = context.resources.displayMetrics.density
        return TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding((8 * d).toInt(), (2 * d).toInt(), (8 * d).toInt(), (2 * d).toInt())
            setOnClickListener { onClick() }
        }
    }

    private fun overlayParams(width: Int, height: Int, x: Int, y: Int): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            width,
            height,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.START
            this.x = x
            this.y = y
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private fun removeViewSafe(v: View?) {
        if (v != null) runCatching { windowManager.removeView(v) }
    }
}
