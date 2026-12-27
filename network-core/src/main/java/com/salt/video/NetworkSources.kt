@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.salt.video

import androidx.media3.datasource.DataSource
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

object NetworkSources {
    private const val PREFIX = "remote://"
    private val sources = mutableMapOf<String, NetworkFile>()
    private var bridge: NetworkBridge? = null

    internal val bridging: Boolean @Synchronized get() = bridge != null

    @Synchronized
    fun playlist(remote: NetworkRemote, entries: List<NetworkEntry>): List<Clip> {
        close()
        val media = when (remote) { is MediaRemote -> remote }
        return entries.map { entry ->
            val token = UUID.randomUUID().toString()
            sources[token] = NetworkFile(media, entry)
            Clip(PREFIX + token, entry.name, folder = remote.host, modified = entry.modified)
        }
    }

    fun dataSourceFactory(fallback: DataSource.Factory) = DataSource.Factory {
        NetworkRoutingDataSource(fallback.createDataSource(), ::fileForUri)
    }

    fun fileForUri(uri: String): NetworkFile {
        if (!uri.startsWith(PREFIX)) throw NetworkIssue("网络文件地址无效")
        return findSource(uri.removePrefix(PREFIX))
            ?: throw NetworkIssue("该网络文件的连接已失效，请重新打开目录")
    }

    /** Last resort for devices without proxy descriptors. Nothing listens until the first call. */
    fun bridgeUrl(uri: String): String {
        if (!uri.startsWith(PREFIX)) throw NetworkIssue("网络文件地址无效")
        return open(uri.removePrefix(PREFIX))
    }

    @Synchronized
    private fun open(token: String): String {
        if (token !in sources) throw NetworkIssue("该网络文件的连接已失效，请重新打开目录")
        val runningBridge = bridge ?: NetworkBridge(::findSource).also { bridge = it }
        return runningBridge.url(token)
    }

    @Synchronized
    private fun findSource(token: String): NetworkFile? = sources[token]

    @Synchronized
    fun close() {
        bridge?.close()
        bridge = null
        sources.clear()
    }
}

class NetworkFile internal constructor(internal val remote: MediaRemote, internal val entry: NetworkEntry)

internal class NetworkBridge(private val findSource: (String) -> NetworkFile?) : Closeable {
    private val secret = UUID.randomUUID().toString()
    private val server = ServerSocket().apply {
        bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 8)
    }
    private val workers = ThreadPoolExecutor(
        4, 4, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(8),
        { runnable -> Thread(runnable, "network-media-reader").apply { isDaemon = true } }
    )
    private val clients = mutableSetOf<Socket>()
    private val sessions = mutableSetOf<NetworkSession>()
    private val prefix = "/$secret/"

    init {
        thread(isDaemon = true, name = "network-media-accept") {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (_: SocketException) {
                    break
                } catch (_: IOException) {
                    break
                }
                val keep = synchronized(clients) {
                    if (server.isClosed) false else clients.add(socket)
                }
                if (!keep) {
                    runCatching { socket.close() }
                    break
                }
                try {
                    workers.execute {
                        try {
                            socket.use(::serve)
                        } catch (_: Exception) {
                            // The player can close the connection mid-read when it seeks.
                        } finally {
                            synchronized(clients) { clients.remove(socket) }
                        }
                    }
                } catch (_: RejectedExecutionException) {
                    synchronized(clients) { clients.remove(socket) }
                    runCatching { socket.close() }
                }
            }
        }
    }

    fun url(token: String) = "http://127.0.0.1:" + server.localPort + prefix + token

    override fun close() {
        runCatching { server.close() }
        synchronized(clients) {
            clients.forEach { runCatching { it.close() } }
            clients.clear()
            sessions.forEach(NetworkSession::abort)
        }
        workers.shutdownNow()
    }

    private fun serve(socket: Socket) {
        socket.soTimeout = 4_000
        val input = BufferedInputStream(socket.getInputStream())
        val output = BufferedOutputStream(socket.getOutputStream())
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
        val request = input.line(deadline)?.split(' ') ?: return
        if (request.size != 3 || request[2] !in setOf("HTTP/1.0", "HTTP/1.1")) {
            output.respond("400 Bad Request")
            return
        }
        val method = request[0]
        if (method != "GET" && method != "HEAD") {
            output.respond("405 Method Not Allowed", "Allow: GET, HEAD\r\n")
            return
        }
        val target = request[1]
        val token = target.removePrefix(prefix)
        val file = if (target.startsWith(prefix) && TOKEN.matches(token)) findSource(token) else null
        if (file == null) {
            output.respond("404 Not Found")
            return
        }

        var rangeHeader: String? = null
        var headers = 0
        while (true) {
            val line = input.line(deadline) ?: return
            if (line.isEmpty()) break
            val name = line.substringBefore(':').lowercase(Locale.ROOT)
            if (++headers > 32 || ':' !in line || name == "range" && rangeHeader != null) {
                output.respond("400 Bad Request")
                return
            }
            if (name == "range") rangeHeader = line.substringAfter(':').trim()
        }
        val size = try {
            file.remote.size(file.entry).also { if (it < 0) throw IOException("Unknown file size") }
        } catch (_: Exception) {
            output.respond("502 Bad Gateway")
            return
        }
        val range = if (rangeHeader == null) 0L until size else networkByteRange(rangeHeader, size)
        if (range == null) {
            output.respond("416 Range Not Satisfiable", "Content-Range: bytes */$size\r\n")
            return
        }
        val length = if (range.isEmpty()) 0 else range.last - range.first + 1
        val status = if (rangeHeader == null) "200 OK" else "206 Partial Content"
        val contentRange = if (rangeHeader == null) "" else
            "Content-Range: bytes " + range.first + "-" + range.last + "/$size\r\n"
        val responseHeaders = "Content-Type: application/octet-stream\r\nAccept-Ranges: bytes\r\n$contentRange"
        if (method == "HEAD" || length == 0L) {
            output.respond(status, responseHeaders, length)
            return
        }

        val session = file.remote.session(file.entry, size)
        try {
            val open = synchronized(clients) { !server.isClosed && sessions.add(session) }
            if (!open) return
            val stream = try {
                session.open(range.first, range.last)
            } catch (_: Exception) {
                output.respond("502 Bad Gateway")
                return
            }
            stream.use {
                output.respond(status, responseHeaders, length)
                val buffer = ByteArray(128 * 1024)
                var remaining = length
                while (remaining > 0) {
                    val count = it.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                    if (count <= 0) break
                    output.write(buffer, 0, count)
                    remaining -= count
                }
                output.flush()
            }
        } finally {
            synchronized(clients) { sessions.remove(session) }
            session.close()
        }
    }

    private fun OutputStream.respond(status: String, headers: String = "", length: Long = 0) {
        write(("HTTP/1.1 $status\r\nConnection: close\r\nCache-Control: no-store\r\n" +
            "Content-Length: $length\r\n$headers\r\n").toByteArray(Charsets.US_ASCII))
        flush()
    }

    private fun BufferedInputStream.line(deadline: Long): String? {
        val line = ByteArrayOutputStream()
        while (line.size() < 4096 && System.nanoTime() <= deadline) {
            when (val byte = read()) {
                -1 -> return null
                '\n'.code -> return line.toString(Charsets.US_ASCII.name()).removeSuffix("\r")
                else -> line.write(byte)
            }
        }
        return null
    }

    companion object {
        private val TOKEN = Regex("[0-9a-f-]{36}")
    }
}

private val RANGE = Regex("bytes=([0-9]*)-([0-9]*)", RegexOption.IGNORE_CASE)

internal fun networkByteRange(value: String, size: Long): LongRange? {
    val match = RANGE.matchEntire(value) ?: return null
    if (size <= 0) return null
    val (first, last) = match.destructured
    if (first.isEmpty()) {
        val suffix = last.toLongOrNull()?.takeIf { it > 0 } ?: return null
        return (size - minOf(size, suffix)) until size
    }
    val start = first.toLongOrNull()?.takeIf { it < size } ?: return null
    val end = if (last.isEmpty()) size - 1 else last.toLongOrNull() ?: return null
    return start.takeIf { it <= end }?.rangeTo(minOf(end, size - 1))
}
