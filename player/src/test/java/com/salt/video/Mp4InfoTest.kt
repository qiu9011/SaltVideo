package com.salt.video

import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class Mp4InfoTest {
    private fun int(v: Int) = ByteBuffer.allocate(4).putInt(v).array()
    private fun box(type: String, data: ByteArray) = int(data.size + 8) + type.toByteArray() + data
    private fun parse(data: ByteArray) = Mp4Info(data.size.toLong()) { offset, target, count ->
        data.copyInto(target, 0, offset.toInt(), offset.toInt() + count)
        count
    }.tracks()
    private fun movie(sizes: ByteArray, fragment: Boolean = false): ByteArray {
        val hdr = box("tkhd", ByteArray(12) + int(3))
        val handler = box("hdlr", ByteArray(8) + "vide".toByteArray())
        val hevc = box("hvcC", ByteArray(16) + byteArrayOf(-3, -6, -6))
        val dv = box("dvvC", byteArrayOf(1, 0, 16, 61, 16))
        val entry = box("hvc1", ByteArray(78) + hevc + dv)
        val table = box("stsd", int(0) + int(1) + entry) + box("stsz", int(0) + sizes)
        val media = box("mdia", handler + box("minf", box("stbl", table)))
        val mvex = if (fragment) box("mvex", ByteArray(0)) else ByteArray(0)
        return box("mdat", ByteArray(96)) + box("moov", box("trak", hdr + media) + mvex)
    }

    @Test fun readsVariableSamplesAndHevcMetadata() {
        val bytes = movie(int(0) + int(3) + int(10) + int(23) + int(63))
        val row = parse(bytes).single()
        assertEquals(Mp4Track(3, "vide", 96, "4:2:0", 10, 10, "Dolby Vision 8.1 · Level 7"), row)
    }

    @Test fun refusesTruncatedAndOversizedTables() {
        assertNull(parse(movie(int(0) + int(-1))).single().bytes)
        assertNull(parse(movie(int(30) + int(-1))).single().bytes)
        assertNull(parse(movie(int(0) + int(20) + int(1))).single().bytes)
        assertTrue(parse(int(1) + "moov".toByteArray() + ByteArray(8)).isEmpty())
        assertTrue(parse(int(-1) + "mdat".toByteArray()).isEmpty())
        val valid = movie(int(10) + int(9))
        for (end in valid.indices) assertTrue(parse(valid.copyOf(end)).isEmpty())
    }

    @Test fun ignoresPartialSizesForFragmentedMovies() {
        assertEquals(90L, parse(movie(int(10) + int(9))).single().bytes)
        assertNull(parse(movie(int(10) + int(9), fragment = true)).single().bytes)
    }
}
