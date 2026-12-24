package com.garickbox.gc.feature.mode2

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.garickbox.gc.core.model.SnapRect
import kotlin.math.hypot
import kotlin.math.max

/**
 * Event-cached map of interactive on-screen UI targets (buttons, links, switches, inputs).
 * Refreshed strictly from Accessibility events (throttled) — NEVER polled per camera frame.
 */
class TargetSnapper {

    @Volatile
    private var cachedTargets: List<SnapRect> = emptyList()

    fun clear() {
        cachedTargets = emptyList()
    }

    fun targetCount(): Int = cachedTargets.size

    fun refreshFromRoot(root: AccessibilityNodeInfo?, screenW: Int, screenH: Int) {
        if (root == null || screenW <= 0 || screenH <= 0) {
            cachedTargets = emptyList()
            return
        }
        val screenArea = screenW.toLong() * screenH.toLong()
        val maxAllowedArea = (screenArea * 0.72).toLong()
        val results = ArrayList<SnapRect>(64)
        collectNodes(
            node = root,
            depth = 0,
            screenW = screenW,
            screenH = screenH,
            maxAllowedArea = maxAllowedArea,
            out = results,
        )
        // Sort smallest-first so inner buttons win over enclosing clickable cards
        results.sortBy { it.area }
        cachedTargets = results
    }

    /**
     * Finds the best interactive target within [radiusPx] of (x, y).
     * Prefers the smallest target containing the cursor; otherwise the closest edge within radiusPx.
     */
    fun findBestSnap(x: Float, y: Float, radiusPx: Float): SnapRect? {
        val list = cachedTargets
        if (list.isEmpty()) return null

        // 1. Direct hit (list is sorted smallest-first)
        for (sr in list) {
            if (x >= sr.left && x <= sr.right && y >= sr.top && y <= sr.bottom) {
                return sr
            }
        }

        // 2. Magnetic proximity snap within radiusPx
        var best: SnapRect? = null
        var bestDist = radiusPx
        for (sr in list) {
            val dx = max(max(sr.left - x, 0f), x - sr.right)
            val dy = max(max(sr.top - y, 0f), y - sr.bottom)
            val d = hypot(dx, dy)
            if (d <= bestDist) {
                bestDist = d
                best = sr
            }
        }
        return best
    }

    private fun collectNodes(
        node: AccessibilityNodeInfo,
        depth: Int,
        screenW: Int,
        screenH: Int,
        maxAllowedArea: Long,
        out: MutableList<SnapRect>,
    ) {
        if (depth > 20 || out.size >= 140) return
        val visible = runCatching { node.isVisibleToUser }.getOrDefault(true)
        if (!visible) return

        val interactive = runCatching {
            node.isClickable || node.isLongClickable || node.isEditable || node.isCheckable
        }.getOrDefault(false)

        if (interactive) {
            val r = Rect()
            val ok = runCatching { node.getBoundsInScreen(r) }.isSuccess
            if (ok) {
                val left = r.left.coerceIn(0, screenW)
                val top = r.top.coerceIn(0, screenH)
                val right = r.right.coerceIn(0, screenW)
                val bottom = r.bottom.coerceIn(0, screenH)
                val w = right - left
                val h = bottom - top
                val area = w.toLong() * h.toLong()
                if (w >= 16 && h >= 16 && area in 256L..maxAllowedArea) {
                    out.add(SnapRect(left, top, right, bottom))
                }
            }
        }

        val count = runCatching { node.childCount }.getOrDefault(0).coerceAtMost(48)
        for (i in 0 until count) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            collectNodes(child, depth + 1, screenW, screenH, maxAllowedArea, out)
        }
    }
}
