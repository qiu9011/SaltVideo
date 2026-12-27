package com.salt.video

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract as Docs
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns as Col
import android.provider.OpenableColumns
import androidx.core.net.toUri
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

private fun verifyFile(condition: Boolean, message: String) {
    if (!condition) throw FileProblem(message)
}

internal fun validSegment(name: String): Boolean =
    name.isNotBlank() && name == name.trim() && !name.startsWith('.') && !name.endsWith('.') &&
        name.toByteArray().size <= 255 && name.none { it.isISOControl() || it in "/\\:*?\"<>|" }

internal fun renamedVideo(original: String, stem: String): String? {
    val extension = original.substringAfterLast('.', "")
    val suffix = if (extension.isEmpty()) "" else ".$extension"
    val trimmed = stem.trim()
    val base = if (suffix.isNotEmpty() && trimmed.endsWith(suffix,true))
        trimmed.dropLast(suffix.length) else trimmed
    val name = base + suffix
    return name.takeIf { validSegment(base) && validSegment(name) && it != original }
}

internal fun destinationFolder(value: String): String? {
    val parts = value.trim().trimEnd('/').split('/')
    if (parts.first() !in listOf("Movies","DCIM","Pictures","Download")) return null
    return parts.takeIf { it.all(::validSegment) }?.joinToString("/")
}

internal fun isMediaVideo(value: String) =
    Regex("""content://media/[A-Za-z0-9_-]+/video/media/[0-9]+""").matches(value)

internal fun ContentResolver.currentClip(clip: Clip): Clip {
    val media = isMediaVideo(clip.uri)
    val columns = if (media) arrayOf(Col.DISPLAY_NAME, Col.SIZE, Col.RELATIVE_PATH)
        else arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
    return query(clip.uri.toUri(), columns, null, null, null)?.use {
        if (!it.moveToFirst()) return@use null
        clip.copy(title = it.getString(0) ?: clip.title, bytes = it.getLong(1).coerceAtLeast(0),
            folder = if (media) it.getString(2).orEmpty().trim('/') else clip.folder)
    } ?: throw FileProblem("文件不存在或授权已失效")
}

private fun ContentResolver.checkMediaTarget(uri: Uri, folder: String, name: String) {
    val collection = MediaStore.Video.Media.getContentUri(MediaStore.getVolumeName(uri))
    val duplicate = query(collection, arrayOf(Col._ID),
        "${Col.RELATIVE_PATH} = ? AND ${Col.DISPLAY_NAME} = ?",
        arrayOf("$folder/", name), null)?.use { it.moveToFirst() }
    verifyFile(duplicate == false, "目标位置有同名文件或无法检查，请换个名称")
}

private fun ContentResolver.checkDocumentTarget(parent: Uri, name: String) {
    val children = Docs.buildChildDocumentsUriUsingTree(parent, Docs.getDocumentId(parent))
    val cursor = query(children, arrayOf(Docs.Document.COLUMN_DISPLAY_NAME), null, null, null)
        ?: throw FileProblem("无法读取目标目录")
    cursor.use {
        verifyFile(it.extras.getString(Docs.EXTRA_ERROR) == null, "无法读取目标目录")
        verifyFile(!it.extras.getBoolean(Docs.EXTRA_LOADING), "目录仍在加载，请稍后重试")
        while (it.moveToNext()) verifyFile(!name.equals(it.getString(0),true), "已有同名文件，请先重命名")
    }
}

internal fun matchesSource(expected: Clip, actual: Clip) =
    expected.uri == actual.uri && expected.title == actual.title && expected.folder == actual.folder &&
        (expected.bytes <= 0 || actual.bytes <= 0 || expected.bytes == actual.bytes)

internal fun ContentResolver.verifySource(clip: Clip) {
    verifyFile(matchesSource(clip, currentClip(clip)), "文件已变化，请刷新后重试")
}

internal fun ContentResolver.changeVideo(clip: Clip, rename: String?, folder: String?, tree: Uri?): Clip {
    require((rename == null) != (folder == null))
    val uri = clip.uri.toUri()
    verifySource(clip)
    val title = rename ?: clip.title
    require(rename == null || renamedVideo(clip.title,rename) == rename)
    if (isMediaVideo(clip.uri)) {
        val target = folder ?: clip.folder
        if (folder != null) require(destinationFolder(folder) == folder && folder != clip.folder)
        checkMediaTarget(uri, target, title)
        val values = ContentValues().apply {
            if (rename != null) put(Col.DISPLAY_NAME, title) else put(Col.RELATIVE_PATH, "$target/")
        }
        verifyFile(update(uri, values, null, null) == 1, "系统未能更新文件")
        return currentClip(clip)
    }
    verifyFile(Docs.isTreeUri(uri), "请先在媒体库中添加来源文件夹")
    val path = Docs.findDocumentPath(this, uri)?.path ?: throw FileProblem("文件提供方无法定位原目录")
    verifyFile(path.size >= 2, "找不到原目录")
    val parent = Docs.buildDocumentUriUsingTree(uri, path[path.lastIndex - 1])
    val dest = if (rename != null) parent else {
        if (tree == null || tree.authority != uri.authority) throw FileProblem("跨提供方移动不可用，请使用复制")
        Docs.buildDocumentUriUsingTree(tree, Docs.getTreeDocumentId(tree))
    }
    checkDocumentTarget(dest, title)
    val result = if (rename != null) Docs.renameDocument(this, uri, title)
        else Docs.moveDocument(this, uri, parent, dest)
    if (result == null) throw FileProblem("提供方不支持此操作")
    val newUri = Docs.buildDocumentUriUsingTree(dest, Docs.getDocumentId(result))
    return currentClip(clip.copy(uri = newUri.toString(), folder = folder ?: clip.folder))
}

internal suspend fun Context.copyVideo(clip: Clip, target: Uri, progress: (Float) -> Unit) {
    val resolver = contentResolver
    val source = clip.uri.toUri()
    verifyFile(source != target, "不能覆盖源文件")
    if (isMediaVideo(clip.uri) || Docs.isDocumentUri(this, source)) resolver.verifySource(clip)
    val length = resolver.openFileDescriptor(target,"r")?.use { it.statSize }
    verifyFile(length == 0L, "目标文件非空或无法确认，已停止复制")
    checkNotNull(resolver.openInputStream(source)).use { input ->
        checkNotNull(resolver.openOutputStream(target,"w")).use { output ->
            val buffer = ByteArray(256 * 1024)
            var total = 0L
            var last = 0L
            while (true) {
                coroutineContext.ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                output.write(buffer,0,n)
                total += n
                if (total - last >= 1024 * 1024 && clip.bytes > 0) {
                    progress((total.toFloat() / clip.bytes).coerceIn(0f,1f))
                    last = total
                }
            }
            verifyFile(total > 0 && (clip.bytes <= 0 || total == clip.bytes), "复制不完整，源文件已保留")
        }
    }
}
