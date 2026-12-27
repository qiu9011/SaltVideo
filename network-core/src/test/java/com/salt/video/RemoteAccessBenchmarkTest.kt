package com.salt.video

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.BufferedWriter
import java.io.Closeable
import java.io.EOFException
import java.io.FilterInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * The same read trace through the old model (one connection per discontinuity) and the new one.
 * Sessions are logins; opens are requests. FUSE reads arrive in pieces of at most 128 KiB.
 */
class RemoteAccessBenchmarkTest {
    private val size = 24L * 1024 * 1024
    private val fuse = 128L * 1024

    /** MP4 header and moov at the end, then MKV-like cue jumps of about 4 MiB with playback between. */
    private fun trace(): List<Long> {
        val at = mutableListOf<Long>()
        fun sequential(from: Long, reads: Int) { for (i in 0 until reads) at += from + i * fuse }
        sequential(0, 3)
        sequential(size - fuse * 4, 4)
        sequential(fuse * 4, 24)
        sequential(7L * 1024 * 1024 + fuse * 2, 1)
        sequential(11L * 1024 * 1024 + fuse * 2, 20)
        sequential(size - fuse * 8, 3)
        sequential(fuse * 8, 1)
        sequential(5L * 1024 * 1024, 2)
        sequential(9L * 1024 * 1024 + fuse / 2, 12)
        sequential(size - fuse, 1)
        return at
    }

    /** The old RemoteAccess and NetworkRangeReader, kept here as the baseline. */
    private class Old(private val file: NetworkFile, private val size: Long) : Closeable {
        private var position = -1L
        private var stream: InputStream? = null
        private var session: NetworkSession? = null
        var sessions = 0
        var opens = 0
        fun readAt(offset: Long, requested: Int, buffer: ByteArray): Int {
            if (offset >= size || requested == 0) return 0
            if (position != offset || stream == null) {
                stream?.close()
                stream = null
                session?.close()
                session = null
                val s = file.remote.session(file.entry, size)
                session = s
                sessions++
                opens++
                stream = s.open(offset, size - 1)
                position = offset
            }
            val length = minOf(requested.toLong(), size - offset).toInt()
            var total = 0
            while (total < length) {
                val count = stream!!.read(buffer, total, length - total)
                if (count <= 0) throw EOFException()
                total += count
                position += count
            }
            return total
        }
        override fun close() {
            stream?.close()
            session?.close()
            session = null
            stream = null
        }
    }

    @Test fun countingRemoteBeforeAndAfter() {
        // A live connection survives jumps up to eight megabytes; each open is one request on it.
        val remote = FakeRemote(size, reach = 8L * 1024 * 1024) { first, last -> Pattern(first, last) }
        val file = remote.file()
        val at = trace()
        fun check(offset: Long, buffer: ByteArray) {
            for (i in 0 until fuse.toInt()) assertEquals(byteAt(offset + i), buffer[i])
        }

        val before = Old(file, size)
        before.use { old ->
            for (offset in at) {
                val buffer = ByteArray(fuse.toInt())
                assertEquals(fuse.toInt(), old.readAt(offset, fuse.toInt(), buffer))
                check(offset, buffer)
            }
        }
        var afterSessions = 0
        var afterOpens = 0
        RemoteAccess(file, size).use { access ->
            for (offset in at) {
                val buffer = ByteArray(fuse.toInt())
                assertEquals(fuse.toInt(), access.readAt(offset, fuse.toInt(), buffer))
                check(offset, buffer)
            }
        }
        afterSessions = remote.sessions.get() - before.sessions
        afterOpens = remote.opens.size - before.opens
        awaitLive(remote)
        println("COUNTING_REMOTE fuseReads=${at.size} before: sessions=${before.sessions} opens=${before.opens} " +
            "after: sessions=$afterSessions opens=$afterOpens")
        assertEquals(10, before.sessions)
        assertEquals(10, before.opens)
        assertEquals(1, afterSessions)
        assertTrue(afterOpens <= before.opens - 4)
    }

    @Test fun webdavBeforeAndAfter() {
        val gets = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = java.util.concurrent.Executors.newCachedThreadPool()
        server.createContext("/") { exchange ->
            try {
                gets.incrementAndGet()
                val range = exchange.requestHeaders.getFirst("Range")!!.removePrefix("bytes=").split('-')
                val first = range[0].toLong()
                val last = range[1].toLong()
                exchange.responseHeaders.set("Content-Range", "bytes $first-$last/$size")
                exchange.sendResponseHeaders(206, last - first + 1)
                exchange.responseBody.use { out ->
                    var p = first
                    val chunk = ByteArray(64 * 1024)
                    while (p <= last) {
                        val n = minOf(chunk.size.toLong(), last - p + 1).toInt()
                        for (i in 0 until n) chunk[i] = byteAt(p + i)
                        out.write(chunk, 0, n)
                        p += n
                    }
                }
            } catch (_: Exception) {
            } finally {
                exchange.close()
            }
        }
        server.start()
        try {
            val root = "http://127.0.0.1:" + server.address.port + "/dav"
            val remote = makeNetworkRemote(NetworkProtocol.WEB_DAV, root, "viewer", "secret-pass", "") as MediaRemote
            val file = NetworkFile(remote, NetworkEntry(listOf("clip.mkv"), false, size))
            val at = trace().take(12) + trace().takeLast(6)
            var oldGets = 0
            for (offset in at) {
                NetworkRangeReader(file, offset, -1).use { reader ->
                    val buffer = ByteArray(fuse.toInt())
                    var used = 0
                    while (used < fuse.toInt()) used += reader.read(buffer, used, fuse.toInt() - used)
                    for (i in 0 until fuse.toInt()) assertEquals(byteAt(offset + i), buffer[i])
                }
            }
            oldGets = gets.get()
            val beforeNew = gets.get()
            RemoteAccess(file, size).use { access ->
                for (offset in at) {
                    val buffer = ByteArray(fuse.toInt())
                    assertEquals(fuse.toInt(), access.readAt(offset, fuse.toInt(), buffer))
                    for (i in 0 until fuse.toInt()) assertEquals(byteAt(offset + i), buffer[i])
                }
            }
            val newGets = gets.get() - beforeNew
            println("WEBDAV fuseReads=${at.size} before: gets=$oldGets after: gets=$newGets")
            assertEquals(at.size, oldGets)
            assertTrue(newGets <= oldGets / 3)
        } finally {
            server.stop(0)
        }
    }

    @Test fun ftpBeforeAndAfter() {
        LoopbackFtp(size).use { server ->
            val root = "ftp://127.0.0.1:${server.port}/media"
            val remote = makeNetworkRemote(NetworkProtocol.FTP, root, "viewer", "secret-pass", "") as MediaRemote
            val file = NetworkFile(remote, NetworkEntry(listOf("clip.mkv"), false, size))
            val at = trace().take(12) + trace().takeLast(6)
            for (offset in at) {
                NetworkRangeReader(file, offset, -1).use { reader ->
                    val buffer = ByteArray(fuse.toInt())
                    var used = 0
                    while (used < fuse.toInt()) used += reader.read(buffer, used, fuse.toInt() - used)
                    for (i in 0 until fuse.toInt()) assertEquals(byteAt(offset + i), buffer[i])
                }
            }
            val oldLogins = server.logins.get()
            val oldCommands = server.commands.size
            RemoteAccess(file, size).use { access ->
                for (offset in at) {
                    val buffer = ByteArray(fuse.toInt())
                    assertEquals(fuse.toInt(), access.readAt(offset, fuse.toInt(), buffer))
                    for (i in 0 until fuse.toInt()) assertEquals(byteAt(offset + i), buffer[i])
                }
            }
            val newLogins = server.logins.get() - oldLogins
            val newCommands = server.commands.size - oldCommands
            println("FTP fuseReads=${at.size} before: logins=$oldLogins commands=$oldCommands " +
                "after: logins=$newLogins commands=$newCommands")
            assertEquals(at.size, oldLogins)
            assertEquals(1, newLogins)
            assertTrue(newCommands < oldCommands / 3)
        }
    }

    /** A passive-mode FTP server that keeps a login open for as many transfers as the client wants. */
    private class LoopbackFtp(private val size: Long) : Closeable {
        private val loopback = InetAddress.getByName("127.0.0.1")
        private val control = ServerSocket(0, 3, loopback).apply { soTimeout = 5_000 }
        val port = control.localPort
        val commands = ConcurrentLinkedQueue<String>()
        val logins = AtomicInteger()
        private val worker = thread(isDaemon = true, name = "ftp-benchmark") {
            while (!control.isClosed) {
                val connection = try { control.accept() } catch (_: java.io.IOException) { break }
                thread(isDaemon = true) { connection.use(::serve) }
            }
        }
        override fun close() {
            control.close()
            worker.join(2_000)
        }
        private fun serve(connection: Socket) {
            connection.soTimeout = 10_000
            val reader = connection.getInputStream().bufferedReader(Charsets.UTF_8)
            val writer = connection.getOutputStream().bufferedWriter(Charsets.UTF_8)
            var data: ServerSocket? = null
            var offset = 0L
            var signedIn = false
            writer.reply("220 Local FTP")
            try {
                while (true) {
                    val line = reader.readLine() ?: break
                    val command = line.substringBefore(' ')
                    val argument = line.substringAfter(' ', "")
                    if (command != "PASS") commands += line
                    if (!signedIn && command != "USER" && command != "PASS") { writer.reply("530 Sign in first"); continue }
                    when (command) {
                        "FEAT" -> writer.reply("211-Features\r\n UTF8\r\n REST STREAM\r\n211 End")
                        "USER" -> writer.reply("331 Password required")
                        "PASS" -> {
                            signedIn = true
                            logins.incrementAndGet()
                            writer.reply("230 Signed in")
                        }
                        "TYPE" -> writer.reply("200 Binary mode")
                        "SIZE" -> writer.reply("213 $size")
                        "PASV" -> {
                            data?.close()
                            data = ServerSocket(0, 1, loopback).apply { soTimeout = 3_000 }
                            val p = data!!.localPort
                            writer.reply("227 Entering Passive Mode (127,0,0,1,${p / 256},${p % 256})")
                        }
                        "REST" -> { offset = argument.toLong(); writer.reply("350 Restart marker accepted") }
                        "RETR" -> {
                            val listener = data
                            if (listener == null) { writer.reply("425 Enter passive mode first"); continue }
                            data = null
                            writer.reply("150 Opening data connection")
                            val start = offset
                            offset = 0
                            listener.use {
                                it.accept().use { socket ->
                                    try {
                                        val out = socket.getOutputStream()
                                        val chunk = ByteArray(64 * 1024)
                                        var p = start
                                        while (p < size) {
                                            val n = minOf(chunk.size.toLong(), size - p).toInt()
                                            for (i in 0 until n) chunk[i] = byteAt(p + i)
                                            out.write(chunk, 0, n)
                                            p += n
                                        }
                                    } catch (_: java.io.IOException) {
                                    }
                                }
                            }
                            writer.reply("226 Transfer complete")
                        }
                        "QUIT" -> { writer.reply("221 Bye"); break }
                        else -> writer.reply("502 Unsupported command")
                    }
                }
            } catch (_: java.io.IOException) {
            } finally {
                data?.close()
            }
        }
        private fun BufferedWriter.reply(line: String) {
            write(line)
            write("\r\n")
            flush()
        }
    }
}
