package com.salt.video

import android.net.Uri
import androidx.core.net.toUri
import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.IOException

// Owns what mpv borrows through fd://. Everything stays open until native shutdown.
internal class MpvInput(private val service: PlaybackService) : Closeable {
    private val files = mutableListOf<ParcelFileDescriptor>()
    @Volatile private var proxy: RemoteDescriptor? = null
    private var bridge: String? = null

    fun open(url: String): String {
        if (!url.startsWith("remote://")) return local(url.toUri())
        val file = NetworkSources.fileForUri(url)
        return try {
            val input = RemoteDescriptor.open(service, file)
            bridge = url
            proxy = input
            "fd://${input.descriptor.fd}"
        } catch (refused: NetworkIssue) {
            // The server refused this file; the loopback bridge would be refused the same way.
            throw refused
        } catch (_: UnsupportedOperationException) {
            NetworkSources.bridgeUrl(url)
        } catch (_: IOException) {
            NetworkSources.bridgeUrl(url)
        }
    }

    fun local(uri: Uri): String = when (uri.scheme) {
        "content", "file" -> {
            val file = service.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException()
            files.add(file)
            "fd://${file.fd}"
        }
        "https", "http" -> uri.toString()
        else -> throw IOException()
    }

    // Some vendors create a proxy descriptor but reject native reads. Retry the
    // transport once before the file loads, never as a decoder failure.
    fun fallback(): String? = bridge?.let { bridge = null; NetworkSources.bridgeUrl(it) }
    // Set once the server refused the file through the descriptor: no bridge retry then.
    fun refusal(): String? = proxy?.issue?.display
    fun loaded() { bridge = null }

    fun cancel() { proxy?.cancel() }
    override fun close() {
        proxy?.close()
        proxy = null
        files.forEach { runCatching { it.close() } }
        files.clear()
    }
}
