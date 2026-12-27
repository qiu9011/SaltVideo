package com.salt.video

import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.Proxy
import java.util.concurrent.TimeUnit

internal class DavRemote(root: HttpUrl, username: String, password: String) : MediaRemote {
    override val host = root.host
    private val rootDirectory = root.newBuilder().apply {
        if (!root.encodedPath.endsWith('/')) addPathSegment("")
    }.fragment(null).build()
    private val authorization = username.takeIf(String::isNotEmpty)?.let {
        Credentials.basic(it, password, Charsets.UTF_8)
    }

    override fun list(path: List<String>): List<NetworkEntry> {
        val directory = url(path, true)
        val parentPath = directory.pathSegments.dropLast(1)
        val request = request(directory)
            .header("Depth", "1")
            .method("PROPFIND", PROPFIND_XML.toRequestBody("application/xml; charset=utf-8".toMediaType()))
            .build()
        DAV_CLIENT.newCall(request).execute().use { response ->
            checkStatus(response.code)
            val source = response.body?.source() ?: throw NetworkIssue("WebDAV 返回了空目录响应")
            if (source.request(MAX_LISTING_BYTES + 1)) throw NetworkIssue("WebDAV 目录过大")
            return readNetworkDavListing(source.inputStream()).mapNotNull { resource ->
                val item = directory.resolve(resource.href) ?: return@mapNotNull null
                if (item.scheme != directory.scheme || item.host != directory.host || item.port != directory.port ||
                    item.username.isNotEmpty() || item.password.isNotEmpty()) return@mapNotNull null
                val parts = item.pathSegments.let { if (it.last().isEmpty()) it.dropLast(1) else it }
                if (parts.size != parentPath.size + 1 || parts.dropLast(1) != parentPath) return@mapNotNull null
                val name = parts.last().takeIf(::validNetworkSegment) ?: return@mapNotNull null
                NetworkEntry(path + name, resource.directory, resource.size, resource.modified)
            }.distinctBy(NetworkEntry::path)
        }
    }

    override fun size(entry: NetworkEntry): Long {
        if (entry.size >= 0) return entry.size
        val file = url(entry.path, false)
        DAV_CLIENT.newCall(request(file).head().build()).execute().use { response ->
            if (response.isSuccessful) response.header("Content-Length")?.toLongOrNull()?.let { return it }
        }
        DAV_CLIENT.newCall(request(file).header("Range", "bytes=0-0").build()).execute().use { response ->
            if (response.code == 416 && response.header("Content-Range") == "bytes */0") return 0
            checkStatus(response.code)
            if (response.code == 206) response.header("Content-Range")?.let { range ->
                DAV_CONTENT_RANGE.matchEntire(range)?.groupValues?.get(3)?.toLongOrNull()?.let { return it }
            }
            if (response.code == 200) response.header("Content-Length")?.toLongOrNull()?.let { return it }
        }
        throw NetworkIssue("服务器未提供文件大小")
    }

    override fun session(entry: NetworkEntry, size: Long): NetworkSession = object : NetworkSession {
        override val reach get() = 1L * 1024 * 1024
        @Volatile override var ranged = true
            private set
        @Volatile private var closed = false
        @Volatile private var call: Call? = null

        override fun open(first: Long, last: Long): InputStream {
            val active = DAV_CLIENT.newCall(request(url(entry.path, false)).header("Range", "bytes=$first-$last").build())
            call = active
            if (closed) throw InterruptedIOException()
            val response = active.execute()
            try {
                if (response.code == 416) throw sizeChanged()
                checkStatus(response.code)
                if (response.header("Content-Encoding", "identity") != "identity") {
                    throw NetworkIssue("WebDAV 服务器返回了压缩数据，无法按位置读取")
                }
                val stream = response.body?.byteStream() ?: throw IOException("Empty WebDAV body")
                if (response.code == 206) {
                    val bounds = response.header("Content-Range")?.let(DAV_CONTENT_RANGE::matchEntire)?.groupValues
                    if (bounds != null && bounds[3] != "*" && bounds[3].toLongOrNull() != size) throw sizeChanged()
                    if (bounds == null || bounds[1].toLongOrNull() != first || bounds[2].toLongOrNull() != last) {
                        throw NetworkIssue("WebDAV 返回的读取范围不正确")
                    }
                } else {
                    // The whole file from byte zero. Reaching far into it would download everything before it.
                    ranged = false
                    if (response.code != 200 || first > reach) {
                        throw NetworkIssue("WebDAV 服务器不支持从此位置读取", NetworkIssue.Scope.POSITION)
                    }
                    if (response.header("Content-Length")?.toLongOrNull()?.let { it != size } == true) throw sizeChanged()
                    val skipped = ByteArray(minOf(first, 64L * 1024).toInt())
                    var remaining = first
                    while (remaining > 0) {
                        val count = stream.read(skipped, 0, minOf(remaining, skipped.size.toLong()).toInt())
                        if (count <= 0) throw EOFException()
                        remaining -= count
                    }
                }
                var left = (if (ranged) last + 1 else size) - first
                return object : FilterInputStream(stream) {
                    override fun read() = super.read().also { if (it >= 0) left-- }
                    override fun read(buffer: ByteArray, offset: Int, length: Int) =
                        super.read(buffer, offset, length).also { if (it > 0) left -= it }
                    override fun close() {
                        // OkHttp spends up to 100 ms draining an unfinished body. Only a short tail is worth it.
                        if (left > DRAIN_BYTES) active.cancel()
                        response.close()
                    }
                }
            } catch (failure: Exception) {
                active.cancel()
                response.close()
                throw failure
            }
        }

        override fun interrupt() { call?.cancel() }
        override fun abort() {
            closed = true
            call?.cancel()
        }
        override fun close() = abort()
    }

    private fun url(path: List<String>, directory: Boolean) = if (path.isEmpty()) rootDirectory else
        rootDirectory.newBuilder().apply {
            path.forEach { addPathSegment(it) }
            if (directory) addPathSegment("")
        }.build()

    private fun request(url: HttpUrl) = Request.Builder().url(url).header("Accept-Encoding", "identity").apply {
        authorization?.let { header("Authorization", it) }
    }

    private fun checkStatus(code: Int) {
        when (code) {
            in 200..299 -> Unit
            401, 403 -> throw NetworkIssue("WebDAV 拒绝访问，请检查账号及目录权限")
            404 -> throw NetworkIssue("找不到 WebDAV 路径")
            in 300..399 -> throw NetworkIssue("请填写 WebDAV 重定向后的服务器地址")
            else -> throw NetworkIssue(
                "WebDAV 请求失败（HTTP $code）",
                if (code == 408 || code == 429 || code >= 500) NetworkIssue.Scope.PASSING else NetworkIssue.Scope.FILE
            )
        }
    }

    companion object {
        private const val MAX_LISTING_BYTES = 8L * 1024 * 1024
        private const val DRAIN_BYTES = 64L * 1024
        private const val PROPFIND_XML =
            """<?xml version="1.0" encoding="utf-8"?><D:propfind xmlns:D="DAV:"><D:prop><D:resourcetype/><D:getcontentlength/><D:getlastmodified/></D:prop></D:propfind>"""
        private val DAV_CONTENT_RANGE = Regex("""bytes (\d+)-(\d+)/(\d+|\*)""")
        private val DAV_CLIENT = OkHttpClient.Builder()
            .followRedirects(false)
            .proxy(Proxy.NO_PROXY)
            .connectTimeout(CONNECT_TIMEOUT.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(READ_TIMEOUT.toLong(), TimeUnit.MILLISECONDS)
            .connectionPool(ConnectionPool(2, 1, TimeUnit.MINUTES))
            .build()
    }
}
