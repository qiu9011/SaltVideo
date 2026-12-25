package com.salt.video

import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.protocol.commons.socket.ProxySocketFactory
import com.hierynomus.security.bc.BCSecurityProvider
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.share.DiskShare
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPReply
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.Proxy
import java.net.URI
import java.time.Duration
import java.util.Locale
import java.util.concurrent.TimeUnit

internal enum class NetworkProtocol(val label: String, val example: String) {
    WEB_DAV("WebDAV", "https://nas.example.com/dav/"),
    SMB("SMB", "smb://192.168.1.2/共享名"),
    FTP("FTP", "ftp://192.168.1.2/视频/")
}

internal data class NetworkEntry(
    val path: List<String>,
    val directory: Boolean,
    val size: Long = -1,
    val modified: Long = 0
) {
    val name: String get() = path.last()
}

internal class NetworkIssue(val display: String) : IOException(display)

internal interface NetworkRemote {
    val host: String
    fun list(path: List<String>): List<NetworkEntry>
    fun size(entry: NetworkEntry): Long
    fun read(entry: NetworkEntry, first: Long, last: Long): InputStream
}

internal fun makeNetworkRemote(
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

internal fun networkHttpUrl(address: String): HttpUrl? {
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

internal fun NetworkEntry.isPlayable() =
    !directory && name.substringAfterLast('.', "").lowercase(Locale.ROOT) in networkMediaExtensions

private class DavRemote(root: HttpUrl, username: String, password: String) : NetworkRemote {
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

    override fun read(entry: NetworkEntry, first: Long, last: Long): InputStream {
        val response = DAV_CLIENT.newCall(request(url(entry.path, false)).header("Range", "bytes=$first-$last").build()).execute()
        try {
            checkStatus(response.code)
            if (response.code == 206) {
                val bounds = response.header("Content-Range")?.let(DAV_CONTENT_RANGE::matchEntire)
                if (bounds == null || bounds.groupValues[1].toLongOrNull() != first ||
                    bounds.groupValues[2].toLongOrNull() != last) {
                    throw NetworkIssue("WebDAV 返回的读取范围不正确")
                }
            } else if (response.code != 200 || first != 0L) {
                throw NetworkIssue("WebDAV 服务器不支持从此位置读取")
            }
            val stream = response.body?.byteStream() ?: throw IOException("Empty WebDAV body")
            return object : FilterInputStream(stream) {
                override fun close() = response.close()
            }
        } catch (failure: Exception) {
            response.close()
            throw failure
        }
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
            else -> throw NetworkIssue("WebDAV 请求失败（HTTP $code）")
        }
    }

    companion object {
        private const val MAX_LISTING_BYTES = 8L * 1024 * 1024
        private const val PROPFIND_XML =
            """<?xml version="1.0" encoding="utf-8"?><D:propfind xmlns:D="DAV:"><D:prop><D:resourcetype/><D:getcontentlength/><D:getlastmodified/></D:prop></D:propfind>"""
        private val DAV_CONTENT_RANGE = Regex("""bytes (\d+)-(\d+)/(\d+|\*)""")
        private val DAV_CLIENT = OkHttpClient.Builder()
            .followRedirects(false)
            .proxy(Proxy.NO_PROXY)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}

private class SmbRemote(
    override val host: String,
    private val port: Int,
    private val root: List<String>,
    private val username: String,
    private val password: String,
    private val domain: String
) : NetworkRemote {
    private fun remotePath(parts: List<String>) = (root.drop(1) + parts).joinToString("\\")
    private fun authentication() = if (username.isBlank()) AuthenticationContext.guest() else
        AuthenticationContext(username, password.toCharArray(), domain)

    private fun <T> withShare(use: (DiskShare) -> T): T = SMBClient(SMB_CONFIG).use { client ->
        client.connect(host, port).use { connection ->
            connection.authenticate(authentication()).connectShare(root.first()).use { share ->
                if (share !is DiskShare) throw NetworkIssue("该 SMB 共享无法浏览文件")
                use(share)
            }
        }
    }

    override fun list(path: List<String>): List<NetworkEntry> = withShare { share ->
        share.list(remotePath(path)).mapNotNull { item ->
            val name = item.fileName.takeIf(::validNetworkSegment) ?: return@mapNotNull null
            val directory = item.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L
            NetworkEntry(path + name, directory, item.endOfFile, item.lastWriteTime.toEpochMillis())
        }
    }

    override fun size(entry: NetworkEntry): Long = if (entry.size >= 0) entry.size else
        withShare { it.getFileInformation(remotePath(entry.path)).standardInformation.endOfFile }

    override fun read(entry: NetworkEntry, first: Long, last: Long): InputStream {
        val client = SMBClient(SMB_CONFIG)
        try {
            val connection = client.connect(host, port)
            val share = connection.authenticate(authentication()).connectShare(root.first()) as? DiskShare
                ?: throw NetworkIssue("该 SMB 共享无法读取文件")
            val file = share.openFile(
                remotePath(entry.path), setOf(AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN, setOf(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
            )
            return object : InputStream() {
                private var position = first
                private val single = ByteArray(1)

                override fun read(): Int = if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 255

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (length == 0) return 0
                    if (position > last) return -1
                    val count = file.read(buffer, position, offset, minOf(length.toLong(), last - position + 1).toInt())
                    if (count > 0) position += count
                    return count
                }

                override fun close() {
                    try {
                        file.close()
                    } finally {
                        client.close()
                    }
                }
            }
        } catch (failure: Exception) {
            client.close()
            throw failure
        }
    }

    companion object {
        private val SMB_CONFIG = SmbConfig.builder()
            .withSecurityProvider(BCSecurityProvider())
            .withSocketFactory(ProxySocketFactory(8_000))
            .withTimeout(15, TimeUnit.SECONDS)
            .withSoTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}

private class FtpRemote(
    override val host: String,
    private val port: Int,
    private val root: List<String>,
    private val username: String,
    private val password: String
) : NetworkRemote {
    private fun remotePath(parts: List<String>) = (root + parts).joinToString("/", prefix = "/")

    private fun connect(): FTPClient {
        val client = FTPClient().apply {
            connectTimeout = 8_000
            defaultTimeout = 15_000
            setDataTimeout(Duration.ofSeconds(15))
            setAutodetectUTF8(true)
            setIpAddressFromPasvResponse(false)
        }
        try {
            client.connect(host, port)
            if (!FTPReply.isPositiveCompletion(client.replyCode)) throw NetworkIssue("FTP 服务器拒绝连接")
            if (!client.login(username.ifBlank { "anonymous" }, if (username.isBlank()) "" else password)) {
                throw NetworkIssue("FTP 登录失败，请检查账号和密码")
            }
            client.enterLocalPassiveMode()
            if (!client.setFileType(FTP.BINARY_FILE_TYPE)) throw NetworkIssue("FTP 服务器无法开启二进制传输")
            return client
        } catch (failure: Exception) {
            client.disconnectQuietly()
            throw failure
        }
    }

    override fun list(path: List<String>): List<NetworkEntry> {
        val client = connect()
        try {
            if (!client.changeWorkingDirectory(remotePath(path))) throw NetworkIssue("无法打开 FTP 目录")
            val machineList = client.mlistDir()
            val entries = if (FTPReply.isPositiveCompletion(client.replyCode)) machineList else client.listFiles()
            if (!FTPReply.isPositiveCompletion(client.replyCode)) throw NetworkIssue("无法读取 FTP 目录")
            return entries.mapNotNull { remote ->
                val name = remote.name?.takeIf(::validNetworkSegment) ?: return@mapNotNull null
                if (!remote.isDirectory && !remote.isFile) return@mapNotNull null
                NetworkEntry(path + name, remote.isDirectory, remote.size, remote.timestampInstant?.toEpochMilli() ?: 0)
            }.distinctBy(NetworkEntry::path)
        } finally {
            client.disconnectQuietly()
        }
    }

    override fun size(entry: NetworkEntry): Long {
        if (entry.size >= 0) return entry.size
        val client = connect()
        try {
            return client.getSize(remotePath(entry.path))?.trim()?.toLongOrNull()
                ?: throw NetworkIssue("FTP 服务器未提供文件大小")
        } finally {
            client.disconnectQuietly()
        }
    }

    override fun read(entry: NetworkEntry, first: Long, last: Long): InputStream {
        val client = connect()
        try {
            client.restartOffset = first
            val data = client.retrieveFileStream(remotePath(entry.path))
                ?: throw NetworkIssue("FTP 服务器无法读取文件或不支持该读取位置")
            return object : FilterInputStream(data) {
                override fun close() {
                    try {
                        super.close()
                    } finally {
                        client.disconnectQuietly()
                    }
                }
            }
        } catch (failure: Exception) {
            client.disconnectQuietly()
            throw failure
        }
    }

    private fun FTPClient.disconnectQuietly() {
        if (isConnected) runCatching { disconnect() }
    }
}
