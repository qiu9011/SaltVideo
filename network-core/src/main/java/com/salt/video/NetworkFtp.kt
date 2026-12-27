package com.salt.video

import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPReply
import java.io.InputStream
import java.time.Duration

internal class FtpRemote(
    override val host: String,
    private val port: Int,
    private val root: List<String>,
    private val username: String,
    private val password: String
) : MediaRemote {
    private fun remotePath(parts: List<String>) = (root + parts).joinToString("/", prefix = "/")

    private fun connect(sockets: NetworkSockets? = null): FTPClient {
        val client = FTPClient().apply {
            sockets?.let(::setSocketFactory)
            connectTimeout = CONNECT_TIMEOUT
            defaultTimeout = READ_TIMEOUT
            setDataTimeout(Duration.ofMillis(READ_TIMEOUT.toLong()))
            setAutodetectUTF8(true)
            setIpAddressFromPasvResponse(false)
        }
        try {
            client.connect(host, port)
            if (!FTPReply.isPositiveCompletion(client.replyCode)) throw NetworkIssue(
                "FTP 服务器拒绝连接", scope(client.replyCode))
            if (!client.login(username.ifBlank { "anonymous" }, if (username.isBlank()) "" else password)) {
                throw NetworkIssue("FTP 登录失败，请检查账号和密码", scope(client.replyCode))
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

    override fun session(entry: NetworkEntry, size: Long): NetworkSession = object : NetworkSession {
        // A jump costs four round trips even on a live login.
        override val reach get() = 2L * 1024 * 1024
        private val sockets = NetworkSockets()
        private var client: FTPClient? = null
        @Volatile private var data: InputStream? = null

        override fun open(first: Long, last: Long): InputStream {
            finishTransfer()
            val path = remotePath(entry.path)
            val active = client ?: run {
                val fresh = connect(sockets)
                // SIZE is optional. Servers without it are only checked by the end of the transfer.
                val current = runCatching { fresh.getSize(path)?.trim()?.toLongOrNull() }.getOrNull()
                if (current != null && current != size) {
                    fresh.disconnectQuietly()
                    throw sizeChanged()
                }
                client = fresh
                fresh
            }
            try {
                active.restartOffset = first
                val input = active.retrieveFileStream(path) ?: throw refused(active.replyCode, first)
                data = input
                return input
            } catch (failure: Exception) {
                // A control connection that timed out or dropped cannot be trusted for the next attempt.
                if (failure !is NetworkIssue) {
                    active.disconnectQuietly()
                    client = null
                }
                throw failure
            }
        }

        // Closing the data connection early ends the transfer. The reply must be read before the next command.
        private fun finishTransfer() {
            val input = data ?: return
            val active = client ?: return
            data = null
            val reusable = runCatching {
                input.close()
                active.soTimeout = 2_000
                active.completePendingCommand()
                active.soTimeout = READ_TIMEOUT
            }.isSuccess
            if (!reusable) {
                active.disconnectQuietly()
                client = null
            }
        }

        private fun refused(code: Int, first: Long) = when {
            code == 550 || code == 553 -> NetworkIssue("找不到 FTP 文件或没有读取权限")
            code == 530 || code == 532 -> NetworkIssue("FTP 服务器拒绝访问，请检查账号及文件权限")
            first > 0 && code in 500..504 ->
                NetworkIssue("FTP 服务器不支持从此位置读取", NetworkIssue.Scope.POSITION)
            else -> NetworkIssue("FTP 服务器无法读取文件", NetworkIssue.Scope.PASSING)
        }

        override fun interrupt() { data?.let { runCatching { it.close() } } }
        override fun abort() = sockets.close()
        override fun close() {
            sockets.close()
            client?.disconnectQuietly()
        }
    }

    private fun scope(code: Int) = if (FTPReply.isNegativeTransient(code)) NetworkIssue.Scope.PASSING else
        NetworkIssue.Scope.FILE

    private fun FTPClient.disconnectQuietly() {
        if (isConnected) runCatching { disconnect() }
    }
}
