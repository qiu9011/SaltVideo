package com.salt.video

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val OPAQUE = 0xff shl 24

// Captions sit below this row. The scene colour here stands in for them.
internal fun glassAnchor(height: Int) = (height * .72f).toInt().coerceIn(0, height - 1)

// Sample pixels that can reach the screen: columns from left, rows above upper and from lower on.
internal data class GlassArea(val left: Int, val upper: Int, val lower: Int) {
    fun covers(other: GlassArea) = left <= other.left && upper >= other.upper &&
        (upper >= lower || lower <= other.lower)
    fun pixels(width: Int, height: Int) = (width - left) * (upper + height - lower)
    inline fun rows(height: Int, body: (Int) -> Unit) {
        for (y in 0 until upper) body(y)
        for (y in lower until height) body(y)
    }

    companion object {
        fun full(height: Int) = GlassArea(0, height, height)
        fun of(left: Int, upper: Int, lower: Int, height: Int): GlassArea {
            // The bottom band borrows the anchor row.
            val start = if (lower < height) min(lower, glassAnchor(height)) else height
            return if (upper >= start) GlassArea(left, height, height) else GlassArea(left, upper, start)
        }
    }
}

// Screen pixels. panel is the width of a side panel, sheet marks the portrait bottom panel.
internal data class GlassGeometry(
    val width: Float, val height: Float, val aspect: Float,
    val upperBar: Float, val lowerBar: Float, val fade: Float, val panel: Float, val sheet: Boolean
) {
    val videoWidth = min(width, height * aspect)
    val videoHeight = min(height, width / aspect)
    val left = (width - videoWidth) / 2
    val top = (height - videoHeight) / 2
    private val upperVisible get() = upperBar > top + 1f
    private val lowerVisible get() = height - lowerBar < top + videoHeight - 1f
    val visible get() = panel > 0f || sheet || upperVisible || lowerVisible

    // One extra row or column covers bilinear filtering at the boundary.
    fun area(w: Int, h: Int): GlassArea {
        fun before(value: Float, size: Int) = (floor(value).toInt() - 1).coerceIn(0, size - 1)
        fun row(y: Float) = (y - top) / videoHeight * h
        if (panel > 0f) return GlassArea.of(before((width - panel - left) / videoWidth * w, w), h, h, h)
        if (sheet) return GlassArea.of(0, 0, before(row(height * .30f), h), h)
        val upper = if (upperVisible) (ceil(row(upperBar)).toInt() + 1).coerceAtMost(h) else 0
        return GlassArea.of(0, upper, if (lowerVisible) before(row(height - lowerBar), h) else h, h)
    }
}

private fun blurLine(input: IntArray, output: IntArray, base: Int, step: Int, span: Int, from: Int, to: Int) {
    if (from >= to) return
    val last = span - 1
    var rb = 0
    var green = 0
    for (i in from - 2..from + 2) {
        val c = input[base + i.coerceIn(0, last) * step]
        rb += c and 0xff00ff
        green += c and 0x00ff00
    }
    for (i in from until to) {
        output[base + i * step] = OPAQUE or (((rb ushr 16) / 5) shl 16) or
            ((green / 5) and 0xff00) or ((rb and 0xffff) / 5)
        val next = input[base + min(i + 3, last) * step]
        val gone = input[base + max(i - 2, 0) * step]
        rb += (next and 0xff00ff) - (gone and 0xff00ff)
        green += (next and 0x00ff00) - (gone and 0x00ff00)
    }
}

// One separable blur before GPU scaling. output may be the input array.
internal fun softenFrame(
    pixels: IntArray, scratch: IntArray, w: Int, h: Int,
    output: IntArray = pixels, area: GlassArea = GlassArea.full(h)
) {
    // The vertical pass reads two rows beyond each band.
    val split = min(area.upper + 2, h)
    for (y in 0 until split) blurLine(pixels, scratch, y * w, 1, w, area.left, w)
    for (y in max(split, area.lower - 2) until h) blurLine(pixels, scratch, y * w, 1, w, area.left, w)
    for (x in area.left until w) {
        blurLine(scratch, output, x, w, h, 0, area.upper)
        blurLine(scratch, output, x, w, h, area.lower, h)
    }
}

// 11-bit weights keep 255 * mix * gain inside an Int.
private fun ease(value: Int, scene: Int, old: Int, mix: Int, gain: Int): Int {
    val target = (value shl 11) + (scene - value) * mix
    return ((old shl 22) + (target - (old shl 11)) * gain + (1 shl 21)) ushr 22
}

// Limit the influence of high-contrast captions in the bottom video band.
// Extend the nearby scene colour downwards, then filter over time in RGB.
internal fun smoothGlass(
    frame: IntArray, history: IntArray, width: Int, height: Int, fresh: Boolean,
    area: GlassArea = GlassArea.full(height)
) {
    val anchor = glassAnchor(height)
    val gain = if (fresh) 2048 else 655
    area.rows(height) { y ->
        val mix = (((y - anchor) * 7f / height).coerceIn(0f, .95f) * 2048).roundToInt()
        for (x in area.left until width) {
            val i = y * width + x
            val c = frame[i]
            val s = frame[anchor * width + x]
            val old = history[i]
            history[i] = OPAQUE or
                (ease((c ushr 16) and 255, (s ushr 16) and 255, (old ushr 16) and 255, mix, gain) shl 16) or
                (ease((c ushr 8) and 255, (s ushr 8) and 255, (old ushr 8) and 255, mix, gain) shl 8) or
                ease(c and 255, s and 255, old and 255, mix, gain)
        }
    }
}

// A single level is not visible through the control shade and does not justify a redraw.
internal fun glassDiffers(a: IntArray, b: IntArray, width: Int, height: Int, area: GlassArea): Boolean {
    area.rows(height) { y ->
        for (i in y * width + area.left until (y + 1) * width) {
            val p = a[i]
            val q = b[i]
            if (p != q && ((((p ushr 16) and 255) - ((q ushr 16) and 255)) !in -1..1 ||
                    (((p ushr 8) and 255) - ((q ushr 8) and 255)) !in -1..1 ||
                    ((p and 255) - (q and 255)) !in -1..1)) return true
        }
    }
    return false
}

internal fun glassInterval(budget: RenderBudget, spent: Long, quiet: Int): Long {
    val stretched = budget.interval * when {
        quiet >= 8 -> 3
        quiet >= 3 -> 2
        else -> 1
    }
    return max(max(budget.interval, min(stretched, 700)), spent * 5)
}

// RenderThread may upload a bitmap after draw() returns. A replaced slot becomes writable
// only after a frame recorded with its successor has been committed. Main thread only.
internal class GlassSlots(count: Int = 3) {
    private val state = LongArray(count)
    private var front = -1
    var serial = 0L
        private set

    fun acquire(): Int = state.indexOfFirst { it == FREE }.also { if (it >= 0) state[it] = WRITING }

    // The caller must give this slot a new bitmap. The old one may still be in use.
    fun steal(): Int {
        var oldest = -1
        for (i in state.indices) if (state[i] > 0 && (oldest < 0 || state[i] < state[oldest])) oldest = i
        if (oldest >= 0) state[oldest] = WRITING
        return oldest
    }
    fun release(slot: Int) { if (state[slot] == WRITING) state[slot] = FREE }
    fun publish(slot: Int): Long {
        check(state[slot] == WRITING)
        serial++
        if (front >= 0) state[front] = serial
        state[slot] = FRONT
        front = slot
        return serial
    }
    fun committed(drawn: Long) {
        for (i in state.indices) if (state[i] in 1..drawn) state[i] = FREE
    }

    private companion object {
        const val FREE = 0L
        const val WRITING = -1L
        const val FRONT = -2L
    }
}

internal class SampleTimes(size: Int = 64) {
    private val values = FloatArray(size)
    private var count = 0
    fun add(ms: Float) { values[count++ % values.size] = ms }
    fun summary(): Pair<Float, Float> {
        val used = min(count, values.size)
        if (used == 0) return 0f to 0f
        val sorted = values.copyOf(used).apply { sort() }
        return sorted.average().toFloat() to sorted[ceil(used * .95f).toInt() - 1]
    }
}
