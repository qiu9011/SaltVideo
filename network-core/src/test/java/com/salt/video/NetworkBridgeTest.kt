package com.salt.video

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.Proxy
import java.net.URI
import java.util.UUID

class NetworkBridgeTest {
    private val payload = "0123456789".toByteArray()

    @Test
    fun parsesSingleRangesAndClampsEnd() {
        assertEquals(2L..5L, networkByteRange("bytes=2-5", 10))
        assertEquals(8L..9L, networkByteRange("bytes=8-", 10))
        assertEquals(8L..9L, networkByteRange("bytes=-2", 10))
        assertEquals(8L..9L, networkByteRange("bytes=8-999", 10))
        assertEquals(0L..9L, networkByteRange("bytes=-999", 10))
        assertNull(networkByteRange("bytes=10-", 10))
        assertNull(networkByteRange("bytes=0-0", 0))
        assertNull(networkByteRange("bytes=-0", 10))
        assertNull(networkByteRange("bytes=4-2", 10))
        assertNull(networkByteRange("bytes=0-1,8-9", 10))
    }

    @Test
    fun servesRemoteBytesAndReportsUnsatisfiableRanges() {
        val entry = NetworkEntry(listOf("clip.mp4"), directory = false, size = payload.size.toLong())
        val remote = FakeRemote(10) { first, last ->
            ByteArrayInputStream(payload, first.toInt(), (last - first + 1).toInt())
        }
        val token = UUID.randomUUID().toString()
        NetworkBridge { candidate -> if (candidate == token) NetworkFile(remote, entry) else null }.use { bridge ->
            val url = bridge.url(token)
            val head = request(url, method = "HEAD")
            assertEquals(200, head.status)
            assertEquals("bytes", head.acceptRanges)
            assertEquals(10, head.length)
            assertEquals(0, head.data.size)
            assertArrayEquals(payload, request(url).data)

            val range = request(url, range = "bytes=2-5")
            assertEquals(206, range.status)
            assertEquals("bytes 2-5/10", range.contentRange)
            assertArrayEquals("2345".toByteArray(), range.data)
            val suffix = request(url, range = "bytes=-2")
            assertEquals(206, suffix.status)
            assertArrayEquals("89".toByteArray(), suffix.data)

            val invalid = request(url, range = "bytes=10-")
            assertEquals(416, invalid.status)
            assertEquals("bytes */10", invalid.contentRange)
            assertEquals(404, request(bridge.url(UUID.randomUUID().toString())).status)
            val origin = URI(url)
            assertEquals(404, request("http://127.0.0.1:" + origin.port + "/incorrect/" + token).status)
        }
    }

    @Test
    fun everyValidOpenRangeEndsAtTheFileSize() {
        val random = kotlin.random.Random(20261226)
        repeat(3000) {
            val size = random.nextLong(1, Long.MAX_VALUE)
            val start = random.nextLong(size)
            assertEquals(start until size, networkByteRange("bytes=$start-", size))
            assertNull(networkByteRange("bytes=$size-", size))
        }
    }

    @Test
    fun nothingListensUntilTheFallbackIsUsedAndItsPortIsReleased() {
        val remote = FakeRemote(10) { first, _ -> ByteArrayInputStream(payload, first.toInt(), 10) }
        val entry = NetworkEntry(listOf("clip.mp4"), false, 10)
        fun refused(url: String) = assertThrows(java.net.ConnectException::class.java) {
            java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", URI(url).port), 1_000) }
        }
        try {
            val uri = NetworkSources.playlist(remote, listOf(entry)).single().uri
            RemoteAccess(NetworkSources.fileForUri(uri), 10).use { assertEquals(4, it.readAt(3, 4, ByteArray(4))) }
            NetworkRangeReader(NetworkSources.fileForUri(uri), 0, -1).use { it.read(ByteArray(4), 0, 4) }
            assertFalse(NetworkSources.bridging)

            val first = NetworkSources.bridgeUrl(uri)
            assertEquals(first, NetworkSources.bridgeUrl(uri))
            assertArrayEquals(payload, request(first).data)
            val next = NetworkSources.playlist(remote, listOf(entry)).single().uri
            assertFalse(NetworkSources.bridging)
            refused(first)
            val second = NetworkSources.bridgeUrl(next)
            assertArrayEquals(payload, request(second).data)
            NetworkSources.close()
            refused(second)
        } finally {
            NetworkSources.close()
        }
        assertEquals(0, remote.live.get())
    }

    private data class Response(
        val status: Int,
        val acceptRanges: String?,
        val contentRange: String?,
        val length: Int,
        val data: ByteArray
    )

    private fun request(url: String, method: String = "GET", range: String? = null): Response {
        val connection = URI(url).toURL().openConnection(Proxy.NO_PROXY) as java.net.HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 2_000
            connection.readTimeout = 2_000
            range?.let { connection.setRequestProperty("Range", it) }
            val status = connection.responseCode
            val stream = if (status < 400) connection.inputStream else connection.errorStream
            return Response(
                status,
                connection.getHeaderField("Accept-Ranges"),
                connection.getHeaderField("Content-Range"),
                connection.contentLength,
                stream?.use { it.readBytes() } ?: ByteArray(0)
            )
        } finally {
            connection.disconnect()
        }
    }
}
