@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.salt.video

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.Closeable
import java.io.EOFException
import java.io.InputStream

// Select on every open. A MediaSource may also load ordinary URIs for sidecar subtitles.
internal class NetworkRoutingDataSource(
    private val fallback: DataSource,
    findFile: (String) -> NetworkFile
) : DataSource {
    private val direct = NetworkDataSource(findFile)
    private var active: DataSource? = null

    override fun addTransferListener(listener: TransferListener) {
        fallback.addTransferListener(listener)
        direct.addTransferListener(listener)
    }

    override fun open(dataSpec: DataSpec): Long {
        check(active == null)
        val source = if (dataSpec.uri.scheme.equals("remote", true)) direct else fallback
        active = source
        return source.open(dataSpec)
    }

    override fun getUri(): Uri? = active?.uri

    override fun getResponseHeaders() = active?.responseHeaders ?: emptyMap()

    override fun read(buffer: ByteArray, offset: Int, length: Int) =
        checkNotNull(active).read(buffer, offset, length)

    override fun close() {
        val source = active
        active = null
        source?.close()
    }
}

private class NetworkDataSource(private val findFile: (String) -> NetworkFile) : BaseDataSource(true) {
    private var openedUri: Uri? = null
    private var reader: NetworkRangeReader? = null

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val file = findFile(dataSpec.uri.toString())
        val range = NetworkRangeReader(file, dataSpec.position, dataSpec.length)
        reader = range
        openedUri = dataSpec.uri
        transferStarted(dataSpec)
        // Media3 expects the requested length for bounded requests, even if EOF comes first.
        return if (dataSpec.length == C.LENGTH_UNSET.toLong()) range.remaining else dataSpec.length
    }

    override fun getUri() = openedUri

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = checkNotNull(reader).read(buffer, offset, length)
        if (count > 0) bytesTransferred(count)
        return count
    }

    override fun close() {
        val range = reader ?: return
        reader = null
        openedUri = null
        try {
            range.close()
        } finally {
            transferEnded()
        }
    }
}

/** One seek owns one stream. FTP REST gives a start offset but has no end offset. */
internal class NetworkRangeReader(file: NetworkFile, position: Long, length: Long) : Closeable {
    var remaining: Long
        private set
    private var session: NetworkSession? = null
    private var stream: InputStream? = null

    init {
        val size = networkIo { file.remote.size(file.entry) }
        if (size < 0) throw NetworkIssue("服务器未提供文件大小")
        if (position !in 0..size) {
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }
        val available = size - position
        remaining = if (length == C.LENGTH_UNSET.toLong()) available else minOf(available, length)
        if (remaining > 0) try {
            networkIo {
                val source = file.remote.session(file.entry, size).also { session = it }
                val input = source.open(position, position + remaining - 1)
                // An extractor can ask for a few header bytes at a time. Batch these when each read is a round trip.
                stream = if (source.reach == 0L) input.buffered(256 * 1024) else input
            }
        } catch (failure: Exception) {
            close()
            throw failure
        }
    }

    fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val count = networkIo {
            checkNotNull(stream).read(buffer, offset, minOf(length.toLong(), remaining).toInt())
        }
        if (count <= 0) throw EOFException("网络文件传输提前结束")
        remaining -= count
        return count
    }

    override fun close() {
        runCatching { stream?.close() }
        runCatching { session?.close() }
        stream = null
        session = null
    }
}
