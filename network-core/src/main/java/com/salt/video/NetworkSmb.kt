package com.salt.video

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.msfscc.fileinformation.FileStandardInformation
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.security.bc.BCSecurityProvider
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.File
import java.io.InputStream
import java.util.concurrent.TimeUnit

internal class SmbRemote(
    override val host: String,
    private val port: Int,
    private val root: List<String>,
    private val username: String,
    private val password: String,
    private val domain: String
) : MediaRemote {
    private fun remotePath(parts: List<String>) = (root.drop(1) + parts).joinToString("\\")
    private fun authentication() = if (username.isBlank()) AuthenticationContext.guest() else
        AuthenticationContext(username, password.toCharArray(), domain)

    // The packet reader treats a quiet socket as a dead one. Replies have their own timeout, so a paused
    // video may keep its session and file handle.
    private fun client(sockets: NetworkSockets) = SMBClient(SmbConfig.builder()
        .withSecurityProvider(SECURITY)
        .withSocketFactory(sockets)
        .withTimeout(READ_TIMEOUT.toLong(), TimeUnit.MILLISECONDS)
        .withSoTimeout(0, TimeUnit.MILLISECONDS)
        .build())

    private fun SMBClient.share(): DiskShare =
        connect(host, port).authenticate(authentication()).connectShare(root.first()) as? DiskShare
            ?: throw NetworkIssue("该 SMB 共享无法浏览文件")

    private fun <T> withShare(use: (DiskShare) -> T): T = smb("找不到 SMB 共享或目录", "无法读取 SMB 目录") {
        NetworkSockets().use { sockets -> client(sockets).use { use(it.share()) } }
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

    override fun session(entry: NetworkEntry, size: Long): NetworkSession = object : NetworkSession {
        override val reach get() = 0L
        private val sockets = NetworkSockets()
        private var client: SMBClient? = null
        private var file: File? = null

        // SMB reads carry their own offset. One handle serves every position.
        override fun open(first: Long, last: Long): InputStream = smb(MISSING, UNREADABLE) {
            val source = file ?: connect().also { file = it }
            object : InputStream() {
                private var position = first
                private val single = ByteArray(1)

                override fun read(): Int = if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 255

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (length == 0) return 0
                    if (position > last) return -1
                    val wanted = minOf(length.toLong(), last - position + 1).toInt()
                    val count = smb(MISSING, UNREADABLE) { source.read(buffer, position, offset, wanted) }
                    if (count > 0) position += count
                    return count
                }
            }
        }

        private fun connect(): File {
            val share = client(sockets).also { client = it }.share()
            val opened = share.openFile(
                remotePath(entry.path), setOf(AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN, setOf(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
            )
            if (opened.getFileInformation(FileStandardInformation::class.java).endOfFile != size) throw sizeChanged()
            return opened
        }

        override fun abort() = sockets.close()
        override fun close() {
            runCatching { file?.close() }
            runCatching { client?.close() }
            sockets.close()
        }
    }

    private inline fun <T> smb(missing: String, other: String, block: () -> T): T = try {
        block()
    } catch (failure: SMBApiException) {
        throw when (failure.status.name) {
            "STATUS_LOGON_FAILURE", "STATUS_ACCESS_DENIED", "STATUS_WRONG_PASSWORD" ->
                NetworkIssue("SMB 拒绝访问，请检查账号及共享权限")
            "STATUS_BAD_NETWORK_NAME", "STATUS_OBJECT_NAME_NOT_FOUND", "STATUS_OBJECT_PATH_NOT_FOUND" ->
                NetworkIssue(missing)
            else -> NetworkIssue(other, NetworkIssue.Scope.PASSING)
        }
    }

    companion object {
        private const val MISSING = "找不到 SMB 文件"
        private const val UNREADABLE = "无法读取 SMB 文件"
        private val SECURITY = BCSecurityProvider()
    }
}
