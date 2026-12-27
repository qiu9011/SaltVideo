package com.salt.video

import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/**
 * Random access for a native reader. One pump thread owns the connection and fills a fixed set of blocks.
 * Readers only wait for blocks, so [close] releases them at once even while the network is stuck.
 */
internal class RemoteAccess(
    private val file: NetworkFile,
    val size: Long,
    private val blockSize: Int = 256 * 1024,
    private val maxBlocks: Int = 32,
    private val retryDelays: LongArray = longArrayOf(0, 500, 2_000, 5_000),
    private val patience: Long = 30_000
) : Closeable {
    // Valid bytes are [from, to), in file offsets. A jump may start in the middle of a block.
    private class Block(val data: ByteArray, var from: Long, var to: Long)

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val blocks = LinkedHashMap<Long, Block>(16, .75f, true)
    // Read-ahead past what was asked, and the first request of a connection. Both stay within the cache.
    private val ahead = blockSize * maxOf(1, maxBlocks / 5).toLong()
    private val firstRange = blockSize * 8L

    // Guarded by lock.
    private var cancelled = false
    private var pump: Thread? = null
    private var session: NetworkSession? = null
    private var demand = 0L
    private var cursor = -1L
    private var busy = false
    private var interrupted = false
    private var failure: IOException? = null

    /** The server refused this file. Another transport would only be refused again. */
    val refusal: NetworkIssue? get() = lock.withLock { (failure as? NetworkIssue)?.takeIf { it.lasting } }
    val cachedBytes: Long get() = lock.withLock { blocks.size.toLong() * blockSize }

    fun readAt(offset: Long, requested: Int, buffer: ByteArray): Int {
        require(offset >= 0 && requested in 0..buffer.size)
        lock.withLock {
            if (cancelled) throw InterruptedIOException()
            if (offset >= size || requested == 0) return 0
            val length = minOf(requested.toLong(), size - offset).toInt()
            var total = 0
            var deadline = 0L
            while (true) {
                val copied = copy(offset + total, buffer, total, length - total)
                total += copied
                demand = offset + total
                changed.signalAll()
                if (total == length) return total
                // A new request may try again after a lost connection, but not after a refusal.
                if (deadline == 0L && (failure as? NetworkIssue)?.lasting != true) failure = null
                failure?.let { throw it }
                if (deadline == 0L || copied > 0) deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(patience)
                if (pump == null) pump = thread(isDaemon = true, name = "Salt-remote-io", block = ::pump)
                if (busy && !reachable(demand)) {
                    interrupted = true
                    session?.interrupt()
                }
                val left = deadline - System.nanoTime()
                if (left <= 0) {
                    session?.abort()
                    throw SocketTimeoutException("网络文件读取超时")
                }
                try {
                    changed.awaitNanos(minOf(left, RECHECK_NANOS))
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException()
                }
                if (cancelled) throw InterruptedIOException()
            }
        }
    }

    override fun close() {
        val active = lock.withLock {
            if (cancelled) return
            cancelled = true
            blocks.clear()
            changed.signalAll()
            session
        }
        active?.abort()
    }

    private fun copy(offset: Long, buffer: ByteArray, start: Int, length: Int): Int {
        var done = 0
        while (done < length) {
            val at = offset + done
            val block = blocks[at / blockSize]?.takeIf { at in it.from until it.to } ?: break
            val count = minOf(block.to - at, (length - done).toLong()).toInt()
            System.arraycopy(block.data, (at % blockSize).toInt(), buffer, start + done, count)
            done += count
        }
        return done
    }

    private fun reachable(target: Long) = cursor >= 0 && target - cursor in 0..(session?.reach ?: 0)

    /** The next byte to fetch, or -1 to idle. */
    private fun wanted(): Long {
        if (failure != null) return -1
        val limit = minOf(size, demand + ahead)
        var at = demand
        while (at < limit) at = blocks[at / blockSize]?.takeIf { at in it.from until it.to }?.to ?: break
        return when {
            at >= limit -> -1
            reachable(at) -> at
            // Interleaved readers would otherwise reconnect on every turn just to top up both places.
            at - demand < ahead / 4 -> at
            else -> -1
        }
    }

    private fun blockAt(position: Long): Block {
        val index = position / blockSize
        blocks[index]?.let { block ->
            if (position != block.to) {
                block.from = position
                block.to = position
            }
            return block
        }
        val data = if (blocks.size < maxBlocks) ByteArray(blockSize) else {
            // Pages about to be read were just touched, so the eldest is always outside the window.
            val eldest = blocks.entries.iterator()
            eldest.next().value.data.also { eldest.remove() }
        }
        return Block(data, position, position).also { blocks[index] = it }
    }

    private fun pump() {
        var stream: InputStream? = null
        var end = 0L
        var range = 0L
        var failures = 0
        var received = 0L
        var discard: ByteArray? = null
        fun drop() {
            runCatching { stream?.close() }
            stream = null
        }
        try {
            while (true) {
                var at = -1L
                var fresh = false
                var block: Block? = null
                var length = 0
                val source = lock.withLock {
                    while (!cancelled) {
                        at = wanted()
                        if (at >= 0) break
                        changed.await()
                    }
                    if (cancelled) return
                    if (stream == null || cursor >= end || !reachable(at)) {
                        // Probes stay short to keep an HTTP connection reusable. Steady reading soon runs to the end.
                        range = if (at == end && range > 0) range * 4 else firstRange
                        fresh = true
                        cursor = at
                    }
                    val cached = blocks[cursor / blockSize]?.takeIf { cursor in it.from until it.to }
                    if (cached == null) block = blockAt(cursor)
                    length = ((cached?.to ?: ((cursor / blockSize + 1) * blockSize)) - cursor).toInt()
                    busy = true
                    interrupted = false
                    session ?: file.remote.session(file.entry, size).also { session = it }
                }
                var count = 0
                var error: Exception? = null
                try {
                    if (fresh) {
                        drop()
                        end = if (source.ranged && range < firstRange * 64) minOf(size, cursor + range) else size
                        stream = source.open(cursor, end - 1)
                        // The answer may show that the server ignores ranges.
                        if (!source.ranged) end = size
                    }
                    val target = block?.data ?: discard ?: ByteArray(DISCARD_BYTES).also { discard = it }
                    val start = if (block == null) 0 else (cursor % blockSize).toInt()
                    count = checkNotNull(stream).read(target, start, minOf(length.toLong(), target.size.toLong(), end - cursor).toInt())
                    if (count <= 0) throw EOFException()
                } catch (problem: Exception) {
                    count = 0
                    error = problem
                }
                val broken = lock.withLock {
                    busy = false
                    if (cancelled) return
                    cursor += count
                    block?.to = cursor
                    received += count
                    if (received >= blockSize) failures = 0
                    changed.signalAll()
                    if (error == null && !interrupted) return@withLock null
                    cursor = -1
                    if (interrupted) return@withLock null
                    received = 0
                    session.also { session = null }
                }
                if (cursor < 0) drop()
                if (broken != null) {
                    broken.abort()
                    broken.close()
                    val problem = networkFailure(checkNotNull(error))
                    lock.withLock {
                        if (failures == retryDelays.size || problem is NetworkIssue && problem.scope != NetworkIssue.Scope.PASSING) {
                            failures = 0
                            failure = problem
                            changed.signalAll()
                        } else {
                            var left = TimeUnit.MILLISECONDS.toNanos(retryDelays[failures++])
                            while (left > 0 && !cancelled) left = changed.awaitNanos(left)
                        }
                    }
                }
            }
        } finally {
            drop()
            runCatching { lock.withLock { session.also { session = null } }?.close() }
        }
    }

    companion object {
        private const val DISCARD_BYTES = 64 * 1024
        private val RECHECK_NANOS = TimeUnit.MILLISECONDS.toNanos(250)
    }
}
