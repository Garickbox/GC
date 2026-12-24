package com.garickbox.gc.core.overlay

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.garickbox.gc.core.model.SnapRect
import kotlin.math.hypot
import kotlin.math.max

/**
 * Event-cached map of interactive on-screen UI targets (buttons, links, switches, inputs).
 * Refreshed strictly from throttled Accessibility events — never polled.
 */
class TargetSnapper {

    @Volatile
    private var cachedTargets: List<SnapRect> = emptyList()

    fun clear() {
        cachedTargets = emptyList()
    }

    fun refreshFromRoot(root: AccessibilityNodeInfo?, screenW: Int, screenH: Int) {
        if (root == null || screenW <= 0 || screenH <= 0) {
            cachedTargets = emptyList()
            return
        }
        val screenArea = screenW.toLong() * screenH.toLong()
        val maxAllowedArea = (screenArea * 0.72).toLong()
        val results = ArrayList<SnapRect>(64)
        collectNodes(root, 0, screenW, screenH, maxAllowedArea, results)
        results.sortBy { it.area }
        cachedTargets = results
    }

    fun findBestSnap(x: Float, y: Float, radiusPx: Float): SnapRect? {
        val list = cachedTargets
        if (list.isEmpty()) return null
        for (sr in list) {
            if (x >= sr.left && x <= sr.right && y >= sr.top && y <= sr.bottom) {
                return sr
            }
        }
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
