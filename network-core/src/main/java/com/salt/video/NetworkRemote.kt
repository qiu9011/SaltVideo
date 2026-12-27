package com.salt.video

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.util.Locale
import javax.net.SocketFactory

enum class NetworkProtocol(val label: String, val example: String) {
    WEB_DAV("WebDAV", "https://nas.example.com/dav/"),
    SMB("SMB", "smb://192.168.1.2/共享名"),
    FTP("FTP", "ftp://192.168.1.2/视频/")
}

data class NetworkEntry(
    val path: List<String>,
    val directory: Boolean,
    val size: Long = -1,
    val modified: Long = 0
) {
    val name: String get() = path.last()
}

/** [display] is shown to the user. It never contains an address, account or server reply. */
class NetworkIssue internal constructor(
    val display: String, internal val scope: Scope = Scope.FILE
) : IOException(display) {
    // Passing: worth another connection. Position: this range only. File: every later read fails too.
    internal enum class Scope { PASSING, POSITION, FILE }
    internal val lasting get() = scope == Scope.FILE
}

/** What the browsing screen needs. Every implementation is also a [MediaRemote]. */
sealed interface NetworkRemote {
    val host: String
    fun list(path: List<String>): List<NetworkEntry>
}

internal interface MediaRemote : NetworkRemote {
    fun size(entry: NetworkEntry): Long
    /** No I/O until the session opens a stream. [size] is what the server must still report by then. */
    fun session(entry: NetworkEntry, size: Long): NetworkSession
}

/** One file, one owner thread, and at most one stream: opening another range replaces the last one. */
internal interface NetworkSession : Closeable {
    /** Bytes worth draining from the current stream instead of opening another. Zero: a read is a round trip. */
    val reach: Long
    /** The server honours an end offset, so short ranges leave the connection reusable. */
    val ranged: Boolean get() = false
    fun open(first: Long, last: Long): InputStream
    /** Ends the current transfer from any thread when the connection can survive that. */
    fun interrupt() {}
    /** Breaks everything, including a connect or login in progress, from any thread and without waiting. */
    fun abort()
}

internal const val CONNECT_TIMEOUT = 8_000
internal const val READ_TIMEOUT = 15_000

/** Tracks the sockets of one session, because neither SMBJ nor commons-net can cancel a connect. */
internal class NetworkSockets : SocketFactory(), Closeable {
    private val sockets = mutableSetOf<Socket>()
    private var closed = false

    @Synchronized
    override fun createSocket(): Socket {
        if (closed) throw SocketException("Closed")
        sockets.removeIf(Socket::isClosed)
        return Socket(Proxy.NO_PROXY).also(sockets::add)
    }

    override fun createSocket(host: String, port: Int): Socket = connect(InetSocketAddress(host, port))
    override fun createSocket(host: InetAddress, port: Int): Socket = connect(InetSocketAddress(host, port))
    override fun createSocket(host: String, port: Int, local: InetAddress?, localPort: Int) = createSocket(host, port)
    override fun createSocket(host: InetAddress, port: Int, local: InetAddress?, localPort: Int) = createSocket(host, port)

    private fun connect(address: InetSocketAddress) = createSocket().also { socket ->
        try {
            socket.connect(address, CONNECT_TIMEOUT)
        } catch (failure: Exception) {
            socket.close()
            throw failure
        }
    }

    override fun close() {
        val owned = synchronized(this) {
            closed = true
            sockets.toList().also { sockets.clear() }
        }
        owned.forEach { runCatching { it.close() } }
    }
}

internal inline fun <T> networkIo(block: () -> T): T {
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
    try {
        return block()
    } catch (failure: Exception) {
        throw networkFailure(failure)
    }
}

/** Libraries put host names and server replies in messages, and media errors reach the log. Keep only the kind. */
internal fun networkFailure(failure: Exception): IOException = when (failure) {
    is NetworkIssue -> failure
    is SocketTimeoutException -> SocketTimeoutException("网络文件读取超时")
    is InterruptedIOException, is InterruptedException -> InterruptedIOException()
    is EOFException -> EOFException("网络文件传输提前结束")
    else -> IOException("读取网络文件失败（${failure.javaClass.simpleName}）")
}

internal fun sizeChanged() = NetworkIssue("网络文件大小已变化，请刷新目录后重试")

fun makeNetworkRemote(
    protocol: NetworkProtocol,
    address: String,
    username: String,
    password: String,
    domain: String
): NetworkRemote {
    val raw = address.trim()
    if (protocol == NetworkProtocol.WEB_DAV) {
        val url = networkHttpUrl(raw) ?: throw NetworkIssue("请输入有效的 HTTP 或 HTTPS 服务器地址")
        if (url.query != null) throw NetworkIssue("WebDAV 根地址不能包含查询参数")
        return DavRemote(url, username, password)
    }
    if ((username + password).any { it.isISOControl() }) throw NetworkIssue("账号或密码含有无效字符")
    val scheme = protocol.name.lowercase(Locale.ROOT)
    val endpoint = runCatching { URI(if ("://" in raw) raw else "$scheme://$raw") }.getOrNull()
    val host = endpoint?.host
    if (endpoint == null || !endpoint.scheme.equals(scheme, true) || host == null ||
        endpoint.rawUserInfo != null || endpoint.rawQuery != null || endpoint.rawFragment != null ||
        endpoint.port != -1 && endpoint.port !in 1..65535
    ) {
        throw NetworkIssue("请输入有效的 " + protocol.label + " 地址，并在下方填写账号")
    }
    val path = endpoint.path.orEmpty().split('/').filter(String::isNotEmpty)
    if (!path.all(::validNetworkSegment)) throw NetworkIssue("服务器路径无效")
    val hostname = host.removeSurrounding("[", "]")
    return if (protocol == NetworkProtocol.SMB) {
        if (path.isEmpty()) throw NetworkIssue("请在 SMB 地址中填写共享名")
        SmbRemote(hostname, endpoint.port.takeIf { it > 0 } ?: 445, path, username, password, domain)
    } else {
        FtpRemote(hostname, endpoint.port.takeIf { it > 0 } ?: 21, path, username, password)
    }
}

fun networkHttpUrl(address: String): HttpUrl? {
    val raw = address.trim()
    if (raw.any { it.isISOControl() || it == '\\' }) return null
    val authority = raw.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
    if ('@' in authority) return null
    return raw.toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
}

internal fun validNetworkSegment(value: String) =
    value.isNotEmpty() && value != "." && value != ".." &&
        value.none { it == '/' || it == '\\' || it.isISOControl() }

private val networkMediaExtensions = setOf(
    "3gp", "3g2", "aac", "ac3", "aiff", "alac", "amr", "ape", "asf", "avi", "dts", "eac3", "f4v",
    "flac", "flv", "m2t", "m2ts", "m4a", "m4v", "mka", "mkv", "mov", "mp2", "mp3", "mp4", "mpe",
    "mpeg", "mpg", "mts", "ogg", "ogv", "opus", "ra", "rm", "rmvb", "ts", "vob", "wav", "webm", "wma", "wmv"
)

fun NetworkEntry.isPlayable() =
    !directory && name.substringAfterLast('.', "").lowercase(Locale.ROOT) in networkMediaExtensions

// Fold once per entry, rather than on both sides of every comparison.
fun List<NetworkEntry>.orderedEntries(): List<NetworkEntry> =
    mapNotNull { if (it.directory || it.isPlayable()) it to it.name.lowercase(Locale.ROOT) else null }
        .sortedWith(compareBy<Pair<NetworkEntry, String>> { !it.first.directory }.thenBy { it.second })
        .map { it.first }
