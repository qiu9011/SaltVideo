package com.salt.video

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InterruptedIOException
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class NetworkRecoveryTest {
    private val size = 3L * 1024 * 1024

    private class Dav(val server: HttpServer) : AutoCloseable {
        val root = "http://127.0.0.1:" + server.address.port + "/dav"
        override fun close() = server.stop(0)
    }

    private fun dav(handler: (HttpExchange) -> Unit): Dav {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            try { handler(exchange) } catch (_: Exception) { } finally { exchange.close() }
        }
        server.start()
        return Dav(server)
    }

    private fun HttpExchange.partial(first: Long, last: Long, total: Long = size) {
        responseHeaders.set("Content-Range", "bytes $first-$last/$total")
        sendResponseHeaders(206, last - first + 1)
        responseBody.use { out ->
            var at = first
            while (at <= last) {
                val n = minOf(64 * 1024L, last - at + 1).toInt()
                out.write(ByteArray(n) { byteAt(at++) })
            }
        }
    }

    private fun HttpExchange.whole(total: Long = size) {
        sendResponseHeaders(200, total)
        responseBody.use { out ->
            var at = 0L
            while (at < total) {
                val n = minOf(64 * 1024L, total - at).toInt()
                out.write(ByteArray(n) { byteAt(at++) })
            }
        }
    }

    private fun read(access: RemoteAccess, offset: Long, length: Int): ByteArray {
        val data = ByteArray(length)
        assertEquals(length, access.readAt(offset, length, data))
        for (i in 0 until length) assertEquals(byteAt(offset + i), data[i])
        return data
    }

    private fun remote(dav: Dav) = makeNetworkRemote(NetworkProtocol.WEB_DAV, dav.root, "viewer", "secret-pass", "") as MediaRemote

    @Test fun aServerIgnoringRangeServesFromZeroButNotByJumping() {
        val gets = AtomicInteger()
        dav { exchange ->
            gets.incrementAndGet()
            exchange.whole()
        }.use { dav ->
            val entry = NetworkEntry(listOf("clip.mp4"), false, size)
            val file = NetworkFile(remote(dav), entry)
            RemoteAccess(file, size, 64 * 1024, 8).use { access ->
                read(access, 0, 1000)
                read(access, 1000, 5000)
                // 200 does not end, so the whole file would arrive. Only the first stretch is accepted.
                val thrown = assertThrows(NetworkIssue::class.java) { access.readAt(size - 10L, 10, ByteArray(10)) }
                assertEquals("WebDAV 服务器不支持从此位置读取", thrown.display)
                assertFalse(thrown.lasting)
                assertNull(access.refusal)
                read(access, 3000, 2000)
            }
            assertTrue("whole file was not fetched", gets.get() <= 2)
        }
    }

    @Test fun aChangedSizeIsAnExplicitFinalFailure() {
        val gets = AtomicInteger()
        dav { exchange ->
            gets.incrementAndGet()
            exchange.partial(0, 65535, total = size + 1L)
        }.use { dav ->
            val entry = NetworkEntry(listOf("clip.mp4"), false, size)
            RemoteAccess(NetworkFile(remote(dav), entry), size, 64 * 1024, 8).use { access ->
                repeat(3) {
                    val thrown = assertThrows(NetworkIssue::class.java) { access.readAt(0, 10, ByteArray(10)) }
                    assertEquals("网络文件大小已变化，请刷新目录后重试", thrown.display)
                }
                assertNotNull(access.refusal)
            }
            assertEquals(1, gets.get())
        }
    }

    @Test fun unknownTotalSizeIsAccepted() {
        // Content-Range with * instead of a total.
        dav { exchange ->
            val range = exchange.requestHeaders.getFirst("Range")!!.removePrefix("bytes=").split('-')
            val first = range[0].toLong()
            val last = range[1].toLong()
            exchange.responseHeaders.set("Content-Range", "bytes $first-$last/*")
            exchange.sendResponseHeaders(206, last - first + 1)
            exchange.responseBody.use { out ->
                var at = first
                while (at <= last) {
                    val n = minOf(64 * 1024L, last - at + 1).toInt()
                    out.write(ByteArray(n) { byteAt(at++) })
                }
            }
        }.use { star ->
            val entry = NetworkEntry(listOf("clip.mp4"), false, size)
            RemoteAccess(NetworkFile(remote(star), entry), size, 64 * 1024, 8).use { access ->
                read(access, 0, 500)
                read(access, 1_000_000, 500)
            }
        }
    }

    @Test fun authenticationFailureIsNotRetried() {
        val gets = AtomicInteger()
        dav { exchange ->
            gets.incrementAndGet()
            exchange.responseHeaders.set("WWW-Authenticate", "Basic realm=\"nas\"")
            exchange.sendResponseHeaders(401, -1)
        }.use { dav ->
            val entry = NetworkEntry(listOf("clip.mp4"), false, size)
            RemoteAccess(NetworkFile(remote(dav), entry), size).use { access ->
                repeat(4) { _ ->
                    val thrown = assertThrows(NetworkIssue::class.java) { access.readAt(0, 10, ByteArray(10)) }
                    assertEquals("WebDAV 拒绝访问，请检查账号及目录权限", thrown.display)
                    assertFalse(thrown.toString().contains("secret-pass"))
                }
            }
            assertEquals(1, gets.get())
        }
    }

    @Test fun aGoneFileIsNotRetried() {
        val gets = AtomicInteger()
        dav { exchange ->
            gets.incrementAndGet()
            exchange.sendResponseHeaders(404, -1)
        }.use { dav ->
            val entry = NetworkEntry(listOf("clip.mp4"), false, size)
            RemoteAccess(NetworkFile(remote(dav), entry), size).use { access ->
                val thrown = assertThrows(NetworkIssue::class.java) { access.readAt(0, 10, ByteArray(10)) }
                assertEquals("找不到 WebDAV 路径", thrown.display)
                assertNotNull(access.refusal)
            }
            assertEquals(1, gets.get())
        }
    }

    @Test fun transientServerErrorsReconnectThenContinue() {
        val gets = AtomicInteger()
        dav { exchange ->
            when (gets.incrementAndGet()) {
                1, 2 -> exchange.sendResponseHeaders(503, -1)
                else -> {
                    val range = exchange.requestHeaders.getFirst("Range")!!.removePrefix("bytes=").split('-')
                    exchange.partial(range[0].toLong(), range[1].toLong())
                }
            }
        }.use { dav ->
            val entry = NetworkEntry(listOf("clip.mp4"), false, size)
            RemoteAccess(NetworkFile(remote(dav), entry), size, 64 * 1024, 8, longArrayOf(0, 1)).use { access ->
                read(access, 0, 1000)
                read(access, 700_000, 1000)
            }
            assertEquals(4, gets.get())
        }
    }

    @Test fun aDroppedBodyResumesFromTheNextByte() {
        val gets = AtomicInteger()
        dav { exchange ->
            val range = exchange.requestHeaders.getFirst("Range")!!.removePrefix("bytes=").split('-')
            val first = range[0].toLong()
            val last = range[1].toLong()
            if (gets.incrementAndGet() == 1) {
                // Announces more than it sends, then drops the connection.
                exchange.responseHeaders.set("Content-Range", "bytes $first-$last/$size")
                exchange.sendResponseHeaders(206, last - first + 1)
                exchange.responseBody.write(ByteArray(1000) { i -> byteAt(first + i) })
                exchange.responseBody.flush()
                throw java.io.IOException("drop")
            }
            exchange.partial(first, last)
        }.use { dav ->
            val entry = NetworkEntry(listOf("clip.mp4"), false, size)
            RemoteAccess(NetworkFile(remote(dav), entry), size, 64 * 1024, 8, longArrayOf(0, 1)).use { access ->
                read(access, 0, 4096)
            }
            assertEquals(2, gets.get())
        }
    }

    @Test fun aStalledBodyIsBrokenByCloseWithoutWaitingForTimeouts() {
        val started = CountDownLatch(1)
        val stalled = CountDownLatch(1)
        dav { exchange ->
            exchange.responseHeaders.set("Content-Range", "bytes 0-${size - 1}/$size")
            exchange.sendResponseHeaders(206, size)
            exchange.responseBody.write(ByteArray(1000))
            exchange.responseBody.flush()
            started.countDown()
            stalled.await(20, TimeUnit.SECONDS)
        }.use { dav ->
            val entry = NetworkEntry(listOf("clip.mp4"), false, size)
            val access = RemoteAccess(NetworkFile(remote(dav), entry), size, 64 * 1024, 8)
            val done = AtomicInteger()
            val reader = thread {
                try { access.readAt(0, 100_000, ByteArray(100_000)) } catch (_: Exception) { done.incrementAndGet() }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val begin = System.nanoTime()
            access.close()
            reader.join(2_000)
            assertFalse(reader.isAlive)
            assertEquals(1, done.get())
            assertTrue(System.nanoTime() - begin < 1_000_000_000)
            stalled.countDown()
        }
        assertNoPumps()
    }

    @Test fun credentialsStayOutOfErrorsAndUrls() {
        val thrown = assertThrows(NetworkIssue::class.java) {
            makeNetworkRemote(NetworkProtocol.WEB_DAV, "http://user:secret-pass@nas.test/dav", "", "", "")
        }
        assertFalse(thrown.toString().contains("secret-pass"))
        val smb = assertThrows(NetworkIssue::class.java) {
            makeNetworkRemote(NetworkProtocol.SMB, "smb://nas.test", "viewer", "secret-pass", "")
        }
        assertFalse(smb.toString().contains("secret-pass"))
        val wrapped = networkFailure(RuntimeException("auth failed for viewer:secret-pass at smb://nas.test"))
        assertFalse(wrapped.toString().contains("secret-pass"))
        assertFalse(wrapped.toString().contains("nas.test"))
        assertNull(wrapped.cause)
        assertTrue(NetworkIssue("x").display == "x")
    }
}
