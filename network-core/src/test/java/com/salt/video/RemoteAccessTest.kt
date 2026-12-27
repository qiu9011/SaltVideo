package com.salt.video

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.random.Random

class RemoteAccessTest {
    @After fun noThreadSurvives() = assertNoPumps()

    private fun RemoteAccess.verify(offset: Long, length: Int) {
        val buffer = ByteArray(length)
        val expected = minOf(length.toLong(), maxOf(0, size - offset)).toInt()
        assertEquals(expected, readAt(offset, length, buffer))
        for (i in 0 until expected) assertEquals("at ${offset + i}", byteAt(offset + i), buffer[i])
    }

    @Test fun boundariesAndEndOfFile() {
        val remote = FakeRemote(10_000) { first, last -> Pattern(first, last) }
        RemoteAccess(remote.file(), 10_000, 4096, 4).use {
            it.verify(4000, 200)
            it.verify(0, 9000)
            it.verify(9999, 4096)
            it.verify(10_000, 1)
            it.verify(Long.MAX_VALUE, 8)
            it.verify(5, 0)
            assertThrows(IllegalArgumentException::class.java) { it.readAt(-1, 1, ByteArray(1)) }
            assertThrows(IllegalArgumentException::class.java) { it.readAt(0, 2, ByteArray(1)) }
        }
        assertEquals(1, remote.sessions.get())
        RemoteAccess(remote.file(), 0).use { assertEquals(0, it.readAt(0, 8, ByteArray(8))) }
        awaitLive(remote)
    }

    @Test fun randomReadsMatchTheFileWithinTheMemoryLimit() {
        val random = Random(20261227)
        for (reach in listOf(0L, 3_000L)) for (ranged in listOf(false, true)) {
            val size = 400_001L
            // Short reads are normal on a socket.
            val remote = FakeRemote(size, reach, ranged) { first, last ->
                object : Pattern(first, last) {
                    override fun read(buffer: ByteArray, offset: Int, length: Int) =
                        super.read(buffer, offset, minOf(length, 1 + length * 3 / 4))
                }
            }
            RemoteAccess(remote.file(), size, 4096, 8).use {
                var at = 0L
                repeat(3000) { _ ->
                    if (random.nextInt(4) == 0) at = random.nextLong(size)
                    else if (random.nextInt(4) == 0) at = (at + random.nextLong(-6_000, 9_000)).coerceIn(0, size)
                    val length = random.nextInt(1, 9_000)
                    it.verify(at, length)
                    at = minOf(size, at + length)
                    assertTrue(it.cachedBytes <= 8 * 4096)
                }
            }
            assertEquals(1, remote.sessions.get())
        }
    }

    @Test fun longPlaybackKeepsEightMegabytes() {
        val size = 40L * 1024 * 1024
        val remote = FakeRemote(size) { first, last -> Pattern(first, last) }
        RemoteAccess(remote.file(), size).use {
            val buffer = ByteArray(128 * 1024)
            for (at in 0 until size step buffer.size.toLong()) {
                it.readAt(at, buffer.size, buffer)
                assertEquals(byteAt(at), buffer[0])
                assertTrue(it.cachedBytes <= 8 * 1024 * 1024)
            }
            assertEquals(8L * 1024 * 1024, it.cachedBytes)
        }
        assertEquals(1, remote.opens.size)
    }

    @Test fun aLostConnectionResumesAtTheNextByte() {
        val drops = AtomicInteger()
        val size = 300_000L
        val remote = FakeRemote(size) { first, last ->
            if (drops.getAndIncrement() % 3 == 1) throw SocketException("reset")
            object : Pattern(first, last) {
                private var left = 20_000
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (left == 0) throw SocketException("reset")
                    return super.read(buffer, offset, minOf(left, length)).also { left -= it }
                }
            }
        }
        RemoteAccess(remote.file(), size, 4096, 8, longArrayOf(0, 1, 1)).use {
            for (at in 0 until size step 7_000) it.verify(at, 7_000)
        }
        awaitLive(remote)
    }

    @Test fun aDeadServerGetsALimitedNumberOfAttempts() {
        val remote = FakeRemote(50_000) { _, _ -> throw SocketException("viewer:example@nas.test refused") }
        RemoteAccess(remote.file(), 50_000, 4096, 8, longArrayOf(0, 1, 1)).use {
            val failure = assertThrows(IOException::class.java) { it.readAt(0, 10, ByteArray(10)) }
            assertFalse(failure.toString().contains("nas.test"))
            assertNull(failure.cause)
            assertEquals(4, remote.opens.size)
            assertNull(it.refusal)
            // A later request, such as a user seek, gets its own attempts.
            assertThrows(IOException::class.java) { it.readAt(0, 10, ByteArray(10)) }
            assertEquals(8, remote.opens.size)
        }
    }

    @Test fun aServerThatEndsEarlyEveryTimeIsNotRetriedForever() {
        val remote = FakeRemote(50_000) { _, _ -> Pattern(0, 2) }
        RemoteAccess(remote.file(), 50_000, 4096, 8, longArrayOf(0, 1, 1)).use {
            assertThrows(java.io.EOFException::class.java) { it.readAt(0, 4096, ByteArray(4096)) }
        }
        assertEquals(4, remote.opens.size)
    }

    @Test fun refusalsAreFinalAndCostOneRequest() {
        val remote = FakeRemote(50_000) { _, _ -> throw NetworkIssue("拒绝访问") }
        RemoteAccess(remote.file(), 50_000, 4096, 8).use {
            repeat(5) { _ ->
                assertEquals("拒绝访问", assertThrows(NetworkIssue::class.java) { it.readAt(9_000, 10, ByteArray(10)) }.display)
            }
            assertNotNull(it.refusal)
        }
        assertEquals(1, remote.opens.size)
    }

    @Test fun anUnreachablePositionLeavesTheRestPlayable() {
        val remote = FakeRemote(50_000) { first, last ->
            if (first > 40_000) throw NetworkIssue("不支持", NetworkIssue.Scope.POSITION)
            Pattern(first, last)
        }
        RemoteAccess(remote.file(), 50_000, 4096, 4).use {
            it.verify(0, 100)
            assertThrows(NetworkIssue::class.java) { it.readAt(45_000, 10, ByteArray(10)) }
            assertNull(it.refusal)
            it.verify(100, 20_000)
        }
    }

    /** Blocks like a silent server until the session breaks the socket. */
    private class Stall(private val released: CountDownLatch, private val entered: CountDownLatch) : java.io.InputStream() {
        override fun read() = throw AssertionError()
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            entered.countDown()
            assertTrue(released.await(20, TimeUnit.SECONDS))
            throw SocketException("Socket closed")
        }
    }

    @Test fun closeReleasesABlockedReaderAtOnce() {
        val released = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val remote = FakeRemote(50_000, onAbort = released::countDown) { _, _ -> Stall(released, entered) }
        val access = RemoteAccess(remote.file(), 50_000)
        val result = AtomicReference<Exception>()
        val reader = thread { try { access.readAt(0, 10, ByteArray(10)) } catch (e: Exception) { result.set(e) } }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val start = System.nanoTime()
        access.close()
        reader.join(5_000)
        assertTrue(result.get() is InterruptedIOException)
        assertTrue(System.nanoTime() - start < 1_000_000_000)
        access.close()
        assertThrows(InterruptedIOException::class.java) { access.readAt(0, 1, ByteArray(1)) }
        assertNoPumps()
        awaitLive(remote)
    }

    @Test fun closeReleasesTheReaderEvenWhenTheNetworkCallCannotBeBroken() {
        val dns = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val remote = FakeRemote(50_000) { _, _ -> Stall(dns, entered) }
        val access = RemoteAccess(remote.file(), 50_000)
        val reader = thread { runCatching { access.readAt(0, 10, ByteArray(10)) } }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        access.close()
        reader.join(1_000)
        assertFalse(reader.isAlive)
        dns.countDown()
        assertNoPumps()
        awaitLive(remote)
    }

    @Test fun aSeekBreaksAStalledReadAhead() {
        val released = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val size = 1_000_000L
        val remote = FakeRemote(size, reach = 1_000, onInterrupt = released::countDown) { first, last ->
            if (first > 0) Pattern(first, last) else object : Pattern(first, last) {
                private var left = 100
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (left == 0) return Stall(released, entered).read(buffer, offset, length)
                    return super.read(buffer, offset, minOf(left, length)).also { left -= it }
                }
            }
        }
        RemoteAccess(remote.file(), size, 4096, 16, longArrayOf(20_000)).use {
            it.verify(0, 100)
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val start = System.nanoTime()
            it.verify(800_000, 5_000)
            assertTrue(System.nanoTime() - start < 1_000_000_000)
        }
        // The jump was not a failure: same login, no back-off.
        assertEquals(1, remote.sessions.get())
        awaitLive(remote)
    }

    @Test fun aSilentServerHitsTheReadDeadline() {
        val released = CountDownLatch(1)
        val remote = FakeRemote(50_000, onAbort = released::countDown) { _, _ -> Stall(released, CountDownLatch(1)) }
        RemoteAccess(remote.file(), 50_000, patience = 300).use {
            assertThrows(SocketTimeoutException::class.java) { it.readAt(0, 10, ByteArray(10)) }
        }
    }

    @Test fun racingClosesLeakNothing() {
        val random = Random(7)
        val remote = FakeRemote(5_000_000, reach = 10_000) { first, last -> Pattern(first, last) }
        repeat(300) { round ->
            val access = RemoteAccess(remote.file(), 5_000_000, 4096, 8)
            val start = CountDownLatch(1)
            val problem = AtomicReference<Throwable>()
            val reader = thread {
                start.await()
                try {
                    while (true) access.verify(random.nextLong(5_000_000), 3_000)
                } catch (_: InterruptedIOException) {
                } catch (e: Throwable) { problem.set(e) }
            }
            val closers = List(3) { thread { start.await(); if (round % 3 > 0) Thread.sleep(round % 4L); access.close() } }
            start.countDown()
            (closers + reader).forEach { it.join(5_000); assertFalse(it.isAlive) }
            assertNull(problem.get())
            assertEquals(0L, access.cachedBytes)
            awaitLive(remote)
        }
        assertNoPumps()
        awaitLive(remote)
    }
}

/** The pump closes its session on its own thread just after the reader was released. */
internal fun awaitLive(remote: FakeRemote) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    while (remote.live.get() != 0 && System.nanoTime() < deadline) Thread.sleep(5)
    assertEquals(0, remote.live.get())
}

internal fun assertNoPumps() {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    fun names() = Thread.getAllStackTraces().keys.map(Thread::getName)
        .filter { it.startsWith("Salt-remote") || it.startsWith("Packet Reader") }
    while (names().isNotEmpty() && System.nanoTime() < deadline) Thread.sleep(10)
    assertEquals(emptyList<String>(), names())
}
