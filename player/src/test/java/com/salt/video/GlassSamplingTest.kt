package com.salt.video

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class GlassSamplingTest {
    private val random = Random(20261227)
    private fun noise(size: Int) = IntArray(size) { random.nextInt() or (0xff shl 24) }

    // The 0.4.0-dev float filter and whole-frame blur, kept as the visual reference.
    private fun referenceSoften(pixels: IntArray, w: Int, h: Int) {
        fun pass(input: IntArray, output: IntArray, direction: Int, span: Int, lines: Int, step: Int) {
            for (line in 0 until lines) for (x in 0 until span) {
                var color = 0xff
                for (shift in listOf(16, 8, 0)) color = (color shl 8) or
                    ((-2..2).sumOf { (input[line * step + (x + it).coerceIn(0, span - 1) * direction] ushr shift) and 255 } / 5)
                output[line * step + x * direction] = color
            }
        }
        val scratch = IntArray(pixels.size)
        pass(pixels, scratch, 1, w, h, w)
        pass(scratch, pixels, w, h, w, 1)
    }
    private fun referenceSmooth(frame: IntArray, history: IntArray, w: Int, h: Int, fresh: Boolean) {
        val anchor = (h * .72f).toInt().coerceIn(0, h - 1)
        for (y in 0 until h) for (x in 0 until w) {
            val mix = ((y - anchor) * 7f / h).coerceIn(0f, .95f)
            val i = y * w + x
            var color = 0xff
            for (shift in listOf(16, 8, 0)) {
                val value = (frame[i] ushr shift) and 255
                val scene = (frame[anchor * w + x] ushr shift) and 255
                val target = value + (scene - value) * mix
                val old = (history[i] ushr shift) and 255
                color = (color shl 8) or (if (fresh) target else old + (target - old) * .32f).roundToInt()
            }
            history[i] = color
        }
    }
    private fun distance(a: Int, b: Int) = listOf(16, 8, 0).maxOf { abs(((a ushr it) and 255) - ((b ushr it) and 255)) }

    @Test fun integerFilterFollowsTheFloatReference() {
        for ((w, h) in listOf(1 to 1, 2 to 3, 27 to 48, 96 to 54, 64 to 64)) {
            val old = IntArray(w * h)
            val new = IntArray(w * h)
            var frame = noise(w * h)
            repeat(60) { round ->
                if (round % 7 == 0) frame = noise(w * h)
                val expected = frame.copyOf().also { referenceSoften(it, w, h) }
                val actual = frame.copyOf().also { softenFrame(it, IntArray(w * h), w, h) }
                assertArrayEquals(expected, actual)
                referenceSmooth(expected, old, w, h, round == 0)
                smoothGlass(actual, new, w, h, round == 0)
                assertTrue(old.indices.all { distance(old[it], new[it]) <= 2 })
            }
        }
    }

    @Test fun partialAreasMatchTheWholeFrame() {
        repeat(400) {
            val w = random.nextInt(1, 97)
            val h = random.nextInt(1, 97)
            val frame = noise(w * h)
            val area = GlassArea.of(random.nextInt(w), random.nextInt(h + 1), random.nextInt(h + 1), h)
            // Rows above the anchor never need it, so an upper band may stand alone.
            if (area.upper <= glassAnchor(h) || area.upper == h) {
                val whole = IntArray(w * h)
                val part = IntArray(w * h)
                val soft = IntArray(w * h)
                val before = frame.copyOf()
                softenFrame(frame, IntArray(w * h), w, h, soft, area)
                assertArrayEquals(before, frame)
                smoothGlass(soft, part, w, h, true, area)
                softenFrame(frame, IntArray(w * h), w, h)
                smoothGlass(frame, whole, w, h, true)
                var count = 0
                area.rows(h) { y -> for (x in area.left until w) { assertEquals(whole[y * w + x], part[y * w + x]); count++ } }
                assertEquals(count, area.pixels(w, h))
                assertFalse(glassDiffers(whole, part, w, h, area))
            }
        }
    }

    @Test fun redrawNeedsMoreThanOneLevel() {
        val a = IntArray(100) { 0xff808080.toInt() }
        val b = a.copyOf()
        val area = GlassArea.full(10)
        b[55] = 0xff81817f.toInt()
        assertFalse(glassDiffers(a, b, 10, 10, area))
        for (changed in listOf(0xff828080, 0xff807e80, 0xff808082)) {
            b[55] = changed.toInt()
            assertTrue(glassDiffers(a, b, 10, 10, area))
        }
        assertFalse(glassDiffers(a, b, 10, 10, GlassArea(6, 10, 10)))
    }

    private fun shape(width: Float, height: Float, aspect: Float, panel: Float = 0f, sheet: Boolean = false) =
        GlassGeometry(width, height, aspect, minOf(height * .18f, 190f), minOf(height * .235f, 280f), 98f, panel, sheet)

    @Test fun onlyCoveredPartsAreSampled() {
        // Controls of a portrait screen sit on the black bars.
        assertFalse(shape(1272f, 2800f, 16 / 9f).visible)
        assertTrue(shape(1272f, 2800f, 9 / 16f).visible)
        val bars = shape(2800f, 1272f, 16 / 9f)
        val area = bars.area(96, 54)
        assertEquals(0, area.left)
        assertTrue(area.upper in 9..11)
        assertTrue(area.lower <= glassAnchor(54))
        assertTrue(area.pixels(96, 54) < 96 * 54 / 2)
        val side = shape(2800f, 1272f, 16 / 9f, panel = 756f).area(96, 54)
        assertTrue(side.left in 70..75)
        assertEquals(54, side.upper)
        assertFalse(area.covers(side))
        assertFalse(side.covers(area))
        assertTrue(GlassArea.full(54).covers(side) && GlassArea.full(54).covers(area))
        assertTrue(shape(1272f, 2800f, 16 / 9f, sheet = true).visible)
    }

    @Test fun everyVisibleRowIsInsideTheArea() {
        repeat(3000) {
            val s = shape(random.nextInt(300, 3200).toFloat(), random.nextInt(300, 3200).toFloat(),
                .4f + random.nextFloat() * 2.5f, if (it % 3 == 0) 250f else 0f, it % 3 == 1)
            if (s.visible) {
                val area = s.area(64, 48)
                assertTrue(area.left in 0..63 && area.upper in 0..48 && area.lower in 0..48)
                val rows = buildSet { area.rows(48) { y -> assertTrue(add(y)) } }
                fun check(y: Float) {
                    if (y !in s.top..s.top + s.videoHeight) return
                    assertTrue(((y - s.top) / s.videoHeight * 48).toInt().coerceAtMost(47) in rows)
                }
                for (step in 0..20) if (s.panel > 0f) check(s.height * step / 20)
                else if (s.sheet) check(s.height * (.30f + .70f * step / 20))
                else {
                    check((s.upperBar - 1.1f) * step / 20)
                    check(s.height - (s.lowerBar - 1.1f) * step / 20)
                }
            }
        }
    }

    @Test fun slotsNeverExposeABitmapTheRendererMayRead() {
        val slots = GlassSlots()
        val first = slots.acquire()
        slots.publish(first)
        val second = slots.acquire()
        val serial = slots.publish(second)
        val third = slots.acquire()
        assertEquals(3, setOf(first, second, third).size)
        slots.publish(third)
        assertEquals(-1, slots.acquire())
        slots.committed(serial)
        assertEquals(first, slots.acquire())
        // The front slot survives even an acknowledgement from the future.
        slots.committed(Long.MAX_VALUE)
        assertEquals(second, slots.acquire())
        assertEquals(-1, slots.acquire())
        assertEquals(-1, slots.steal())
        slots.release(second)
        assertEquals(second, slots.acquire())
    }

    @Test fun missingFrameCommitsOnlyCostNewBitmaps() {
        val slots = GlassSlots()
        val inUse = mutableMapOf<Int, Long>() // slot to the serial that replaced it
        var front = -1
        var stolen = 0
        repeat(5000) {
            var slot = slots.acquire()
            if (slot < 0) { slot = slots.steal(); stolen++; inUse.remove(slot) }
            assertTrue(slot >= 0 && slot != front && slot !in inUse)
            if (random.nextInt(5) == 0) slots.release(slot)
            else {
                val serial = slots.publish(slot)
                if (front >= 0) inUse[front] = serial
                front = slot
            }
            if (random.nextInt(4) == 0) {
                val seen = slots.serial - random.nextInt(2)
                slots.committed(seen)
                inUse.values.removeAll { it <= seen }
            }
        }
        assertTrue(stolen in 1..4999)
    }

    @Test fun stillPicturesAreSampledLessButNeverAbandoned() {
        val full = glassBudget(PowerTier.Full, false)
        assertEquals(220, glassInterval(full, 5, 0))
        assertEquals(440, glassInterval(full, 5, 3))
        assertEquals(660, glassInterval(full, 5, 1000))
        assertEquals(1000, glassInterval(full, 200, 0))
        assertEquals(960, glassInterval(glassBudget(PowerTier.Limited, true), 5, 1000))
    }

    @Test fun samplingTimesReportMeanAndTail() {
        val times = SampleTimes(20)
        assertEquals(0f to 0f, times.summary())
        repeat(50) { times.add(99f) }
        for (i in 1..20) times.add(i.toFloat())
        assertEquals(10.5f, times.summary().first, .001f)
        assertEquals(19f, times.summary().second, 0f)
    }
}
