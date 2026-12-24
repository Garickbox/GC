package com.garickbox.gc.core.overlay

import com.garickbox.gc.core.model.CursorPoint

/**
 * Fixed-capacity timestamped ring buffer of recent cursor positions.
 * Lets body-tap detection roll clicks back ~120 ms BEFORE the finger nudged the phone.
 */
class CursorHistory(private val maxSamples: Int = 64) {

    private data class Entry(val timestampNs: Long, val x: Float, val y: Float)

    private val entries = ArrayList<Entry>(maxSamples)

    fun clear() {
        entries.clear()
    }

    fun record(timestampNs: Long, x: Float, y: Float) {
        if (entries.size >= maxSamples) {
            entries.removeAt(0)
        }
        entries.add(Entry(timestampNs, x, y))
    }

    /** Returns the cursor position at or immediately before [targetTimestampNs]. */
    fun pointAtOrBefore(targetTimestampNs: Long, fallback: CursorPoint): CursorPoint {
        if (entries.isEmpty()) return fallback
        for (i in entries.lastIndex downTo 0) {
            val e = entries[i]
            if (e.timestampNs <= targetTimestampNs) {
                return CursorPoint(e.x, e.y)
            }
        }
        val first = entries.first()
        return CursorPoint(first.x, first.y)
    }
}
