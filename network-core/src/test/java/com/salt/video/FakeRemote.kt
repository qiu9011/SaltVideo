package com.salt.video

import java.io.InputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Counts what a session costs. A session stands for one connection and login. */
internal class FakeRemote(
    val length: Long, val reach: Long = 0, val ranged: Boolean = false,
    private val onInterrupt: () -> Unit = {}, private val onAbort: () -> Unit = {},
    private val stream: (Long, Long) -> InputStream
) : MediaRemote {
    override val host = "nas.test"
    val sessions = AtomicInteger()
    val live = AtomicInteger()
    val opens = CopyOnWriteArrayList<LongRange>()

    override fun list(path: List<String>) = emptyList<NetworkEntry>()
    override fun size(entry: NetworkEntry) = entry.size
    override fun session(entry: NetworkEntry, size: Long): NetworkSession = object : NetworkSession {
        private var connected = false
        private var closed = false
        override val reach get() = this@FakeRemote.reach
        override val ranged get() = this@FakeRemote.ranged
        override fun open(first: Long, last: Long): InputStream {
            check(!closed)
            if (!connected) {
                connected = true
                sessions.incrementAndGet()
                live.incrementAndGet()
            }
            opens += first..last
            return stream(first, last)
        }
        override fun interrupt() = onInterrupt()
        override fun abort() = onAbort()
        override fun close() {
            if (connected && !closed) live.decrementAndGet()
            closed = true
        }
    }
    fun file() = NetworkFile(this, NetworkEntry(listOf("clip.mkv"), false, length))
}

internal fun byteAt(position: Long) = (position * 31 + (position shr 11)).toByte()

/** A file of any length without holding it. */
internal open class Pattern(private var position: Long, private val last: Long) : InputStream() {
    override fun read() = if (position > last) -1 else byteAt(position++).toInt() and 255
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (position > last) return -1
        val count = minOf(length.toLong(), last - position + 1).toInt()
        for (i in 0 until count) buffer[offset + i] = byteAt(position + i)
        position += count
        return count
    }
}
