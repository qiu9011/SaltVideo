package com.salt.video

import android.content.ContentResolver
import android.content.ContentValues
import android.graphics.Bitmap
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.PixelCopy
import android.view.Surface
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.graphics.createBitmap
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import java.io.IOException
import kotlin.coroutines.resume

internal fun Now.hasFrame() = rendered && !loading && error == null && videoWidth > 0 && videoHeight > 0

internal fun frameFits(width: Int, height: Int, budget: Long) =
    width > 0 && height > 0 && width.toLong() * height <= budget / 4

// PixelCopy can still own the destination after the caller is cancelled.
internal suspend fun copyVideoFrame(source: Surface, width: Int, height: Int): Bitmap? {
    if (!source.isValid || !frameFits(width, height, Runtime.getRuntime().maxMemory() / 3)) return null
    val image = createBitmap(width, height)
    val status = withTimeoutOrNull(3_000) {
        suspendCancellableCoroutine { result ->
            PixelCopy.request(source, image, { code -> result.resume(code) }, Handler(Looper.getMainLooper()))
        }
    }
    return image.takeIf { status == PixelCopy.SUCCESS }
}

internal inline fun publishFrame(write: () -> Boolean, publish: () -> Boolean, discard: () -> Unit) {
    var complete = false
    try {
        if (!write() || !publish()) throw IOException("Cannot publish video frame")
        complete = true
    } finally {
        if (!complete) discard()
    }
}

private fun ContentResolver.saveFrame(image: Bitmap) {
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "SaltVideo_${System.currentTimeMillis()}.png")
        put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
        put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/SaltVideo")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: throw IOException("No image destination")
    publishFrame(
        write = { openOutputStream(uri)?.use { image.compress(Bitmap.CompressFormat.PNG, 100, it) } == true },
        publish = {
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            update(uri, values, null, null) == 1
        },
        discard = { delete(uri, null, null) }
    )
}

internal class VideoFrameCapture(private val activity: ComponentActivity) {
    private var busy = false
    private var output: Surface? = null
    private var generation = 0

    fun attach(surface: Surface) {
        output = surface
        generation++
    }

    fun detach(surface: Surface) {
        if (output === surface) output = null
    }

    fun capture(engine: PlaybackController) {
        val surface = output
        val now = engine.status.value
        if (busy) return
        if (!now.hasFrame() || surface == null || !surface.isValid) {
            message("当前没有可截取的视频画面")
            return
        }
        val request = generation
        busy = true
        activity.lifecycleScope.launch {
            try {
                val image = withContext(Dispatchers.Default) {
                    copyVideoFrame(surface, now.videoWidth, now.videoHeight)
                }
                val current = engine.status.value
                if (image == null || !surface.isValid || output !== surface || generation != request ||
                    current.queue !== now.queue || current.index != now.index || !current.hasFrame()) {
                    image?.recycle()
                    message("无法截取当前视频帧")
                    return@launch
                }
                withContext(Dispatchers.IO) {
                    try {
                        activity.contentResolver.saveFrame(image)
                    } finally {
                        image.recycle()
                    }
                }
                message("已保存到相册 · SaltVideo")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: OutOfMemoryError) {
                message("内存不足，无法截取原尺寸画面")
            } catch (_: Exception) {
                message("截帧失败，请检查画面和存储空间")
            } finally {
                busy = false
            }
        }
    }

    private fun message(text: String) = Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()
}
