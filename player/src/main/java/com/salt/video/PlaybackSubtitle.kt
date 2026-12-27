@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.salt.video

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal suspend fun Context.loadPlaybackSubtitle(uri: Uri): MediaItem.SubtitleConfiguration? {
    val name = withContext(Dispatchers.IO) {
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()
    } ?: uri.lastPathSegment.orEmpty()
    val mime = when (name.substringAfterLast('.').lowercase()) {
        "ass", "ssa" -> MimeTypes.TEXT_SSA
        "vtt" -> MimeTypes.TEXT_VTT
        "ttml", "xml" -> MimeTypes.APPLICATION_TTML
        "srt" -> MimeTypes.APPLICATION_SUBRIP
        else -> {
            Toast.makeText(this, "支持 SRT、ASS、SSA、VTT 和 TTML 字幕", Toast.LENGTH_SHORT).show()
            return null
        }
    }
    val readable = withContext(Dispatchers.IO) {
        runCatching {
            contentResolver.openAssetFileDescriptor(uri, "r")?.use {
                it.length != 0L && it.length <= 16L * 1024 * 1024
            } == true
        }.getOrDefault(false)
    }
    if (!readable) {
        Toast.makeText(this, "字幕无法读取或文件超过 16 MiB", Toast.LENGTH_SHORT).show()
        return null
    }
    return MediaItem.SubtitleConfiguration.Builder(uri).setMimeType(mime).setId("salt-external-subtitle")
        .setLabel(name).setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()
}
