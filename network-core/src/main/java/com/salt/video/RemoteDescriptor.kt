package com.salt.video

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.OsConstants
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

// No password, URL or listening socket crosses the native decoder boundary.
class RemoteDescriptor private constructor(
    private val access: RemoteAccess, private val worker: HandlerThread
) : ProxyFileDescriptorCallback(), Closeable {
    lateinit var descriptor: ParcelFileDescriptor
        private set
    private val handler = Handler(worker.looper)
    private val closed = AtomicBoolean()
    @Volatile private var asked = false
    @Volatile private var released = false

    /** Native code never reached [onRead]: this device rejects proxy descriptors, so the bridge may still work. */
    val needsBridge: Boolean get() = !asked
    /** Set when the server refused the file. The bridge would be refused too; show [NetworkIssue.display]. */
    val issue: NetworkIssue? get() = access.refusal

    override fun onGetSize() = access.size
    override fun onRead(offset: Long, size: Int, data: ByteArray): Int = try {
        asked = true
        access.readAt(offset, size, data)
    } catch (_: Exception) {
        throw ErrnoException("read", OsConstants.EIO)
    }
    override fun onRelease() {
        cancel()
        released = true
        worker.quitSafely()
    }
    fun cancel() { runCatching { access.close() } }
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        cancel()
        if (::descriptor.isInitialized) {
            runCatching { descriptor.close() }
            // The framework forgets this callback only after its RELEASE message ran on this looper.
            // Quitting now would leak both, so onRelease quits. The delay covers a mount that never answers.
            if (!released) handler.postDelayed(worker::quitSafely, 5_000)
        } else worker.quitSafely()
    }

    companion object {
        fun open(context: Context, file: NetworkFile): RemoteDescriptor {
            val size = networkIo { file.remote.size(file.entry) }
            if (size < 0) throw NetworkIssue("服务器未提供文件大小")
            val worker = HandlerThread("Salt-remote").apply { start() }
            val proxy = RemoteDescriptor(RemoteAccess(file, size), worker)
            try {
                proxy.descriptor = context.getSystemService(StorageManager::class.java)
                    .openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, proxy, proxy.handler)
                return proxy
            } catch (failure: Exception) {
                proxy.close()
                throw failure
            }
        }
    }
}
