package com.salt.video

import androidx.media3.datasource.DataSourceException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.InterruptedIOException

class NetworkDataSourceTest {
    private val entry = NetworkEntry(listOf("clip.mp4"), false, 10)
    private val requests = mutableListOf<LongRange>()
    private var closes = 0
    private val remote = FakeRemote(10) { first, last ->
        requests += first..last
        object : ByteArrayInputStream("0123456789".toByteArray().drop(first.toInt()).toByteArray()) {
            override fun close() { closes++ }
        }
    }
    private val file = NetworkFile(remote, entry)

    @Test
    fun seekingUsesNewRangesClampedWithoutOverflow() {
        val buffer = ByteArray(10)
        NetworkRangeReader(file, 7, Long.MAX_VALUE).use {
            assertEquals(3L, it.remaining)
            assertEquals(3, it.read(buffer, 1, 8))
            assertEquals("789", String(buffer, 1, 3))
            assertEquals(0, it.read(buffer, 0, 0))
            assertEquals(-1, it.read(buffer, 0, 1))
        }
        NetworkRangeReader(file, 2, -1).use {
            assertEquals(8L, it.remaining)
            assertEquals(1, it.read(buffer, 0, 1))
        }
        assertEquals(listOf(7L..9L, 2L..9L), requests)
        assertEquals(2, closes)
    }

    @Test
    fun eofAndInvalidOffsetsDoNotOpenStreams() {
        NetworkRangeReader(file, 10, -1).use {
            assertEquals(-1, it.read(ByteArray(1), 0, 1))
        }
        assertThrows(DataSourceException::class.java) { NetworkRangeReader(file, 11, -1) }
        assertTrue(requests.isEmpty())
    }

    @Test
    fun prematureEndIsAnErrorAndReleasesTheStream() {
        val truncated = NetworkFile(remote, entry.copy(size = 20))
        assertThrows(EOFException::class.java) {
            NetworkRangeReader(truncated, 9, -1).use {
                val buffer = ByteArray(10)
                assertEquals(1, it.read(buffer, 0, buffer.size))
                it.read(buffer, 0, buffer.size)
            }
        }
        assertEquals(1, closes)
    }

    @Test
    fun cancellationPreventsAnotherReadAndStillCloses() {
        try {
            assertThrows(InterruptedIOException::class.java) {
                NetworkRangeReader(file, 0, -1).use {
                    Thread.currentThread().interrupt()
                    it.read(ByteArray(1), 0, 1)
                }
            }
        } finally {
            Thread.interrupted()
        }
        assertEquals(1, closes)
    }

    @Test
    fun onlyCurrentPlaylistTokensCanResolve() {
        try {
            val uri = NetworkSources.playlist(remote, listOf(entry)).single().uri
            assertTrue(uri.matches(Regex("remote://[a-f0-9-]{36}")))
            assertSame(remote, NetworkSources.fileForUri(uri).remote)
            assertThrows(NetworkIssue::class.java) { NetworkSources.fileForUri(uri + "/extra") }
            val next = NetworkSources.playlist(remote, listOf(entry)).single().uri
            assertThrows(NetworkIssue::class.java) { NetworkSources.fileForUri(uri) }
            NetworkSources.close()
            assertThrows(NetworkIssue::class.java) { NetworkSources.fileForUri(next) }
        } finally {
            NetworkSources.close()
        }
    }
}
