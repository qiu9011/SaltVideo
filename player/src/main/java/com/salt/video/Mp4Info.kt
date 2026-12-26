package com.salt.video

import java.io.IOException
import java.nio.ByteBuffer

internal data class Mp4Track(
    val id: Int,
    val kind: String,
    val bytes: Long?,
    val chroma: String? = null,
    val lumaDepth: Int? = null,
    val chromaDepth: Int? = null,
    val dolby: String? = null
)

// Random reads only. Skip mdat, bound both the number of headers and total stsz work,
// and never use a box's declared size as an allocation size.
internal class Mp4Info(
    private val length: Long,
    private val readAt: (Long, ByteArray, Int) -> Int
) {
    private data class Box(val type: String, val start: Long, val end: Long)
    private val buffer = ByteBuffer.allocate(8192)
    private var budget = 4096
    private var sampleBudget = 2_000_000

    private fun read(at: Long, n: Int, end: Long): ByteBuffer {
        if (at < 0 || at > end - n || readAt(at, buffer.array(), n) != n) throw IOException()
        buffer.clear()
        buffer.limit(n)
        return buffer
    }

    private fun ByteBuffer.uint(i: Int) = getInt(i).toLong() and 0xffffffffL
    private fun ByteBuffer.code(i: Int) = String(array(), i, 4, Charsets.ISO_8859_1)

    private fun Box.children(skip: Int = 0): Sequence<Box> = sequence {
        var pos = start + skip
        while (pos <= end - 8) {
            if (--budget < 0) throw IOException()
            val head = read(pos, 8, end)
            val name = head.code(4)
            val size = head.uint(0)
            val header = if (size == 1L) 16 else 8
            val total = when (size) {
                0L -> end - pos
                1L -> read(pos + 8, 8, end).getLong(0)
                else -> size
            }
            if (total < header || total > end - pos) throw IOException()
            yield(Box(name, pos + header, pos + total))
            pos += total
        }
    }
    private fun Box.find(type: String) = children().firstOrNull { it.type == type }

    private fun Box.sampleBytes(): Long? {
        val head = read(start, 12, end)
        val fixed = head.uint(4)
        val count = head.uint(8)
        if (count == 0L) return null
        if (fixed != 0L) return if (fixed <= length / count) fixed * count else null
        if (count > sampleBudget || count > (end - start - 12) / 4) return null
        sampleBudget -= count.toInt()
        var pos = start + 12
        var left = count.toInt()
        var total = 0L
        while (left > 0) {
            val take = minOf(left, buffer.capacity() / 4)
            val sizes = read(pos, take * 4, end)
            repeat(take) { total += sizes.uint(it * 4) }
            pos += take * 4
            left -= take
        }
        return total.takeIf { it in 1..length }
    }

    private fun Box.track(fragmented: Boolean): Mp4Track? {
        val tk = find("tkhd") ?: return null
        val version = read(tk.start, 1, tk.end).get(0).toInt()
        if (version !in 0..1) return null
        val id = read(tk.start + if (version == 1) 20 else 12, 4, tk.end).getInt(0)
        val media = find("mdia") ?: return null
        val handler = media.find("hdlr") ?: return null
        val kind = read(handler.start + 8, 4, handler.end).code(0)
        val table = media.find("minf")?.find("stbl") ?: return null
        val size = if (fragmented) null else table.find("stsz")?.sampleBytes()
        var track = Mp4Track(id, kind, size)
        if (kind != "vide") return track
        val entry = table.find("stsd")?.children(8)?.singleOrNull() ?: return track
        if (entry.type !in listOf("hvc1", "hev1", "dvh1", "dvhe")) return track
        for (box in entry.children(78)) {
            when (box.type) {
                "hvcC" -> {
                    val data = read(box.start, 19, box.end)
                    track = track.copy(
                        chroma = listOf("单色", "4:2:0", "4:2:2", "4:4:4")[data[16].toInt() and 3],
                        lumaDepth = 8 + (data[17].toInt() and 7),
                        chromaDepth = 8 + (data[18].toInt() and 7)
                    )
                }
                "dvvC", "dvcC" -> {
                    val data = read(box.start, 5, box.end)
                    val profile = (data[2].toInt() and 255) shr 1
                    val level = ((data[2].toInt() and 1) shl 5) or ((data[3].toInt() and 255) shr 3)
                    val compat = (data[4].toInt() and 255) shr 4
                    val suffix = if (profile == 8) ".$compat" else ""
                    track = track.copy(dolby = "Dolby Vision $profile$suffix · Level $level")
                }
            }
        }
        return track
    }

    fun tracks(): List<Mp4Track> = try {
        val file = Box("", 0, length)
        val moov = file.find("moov")
        if (moov == null) emptyList() else {
            val fragmented = moov.find("mvex") != null
            moov.children().filter { it.type == "trak" }.mapNotNull { it.track(fragmented) }.toList()
        }
    } catch (_: IOException) {
        emptyList()
    }
}
