package com.salt.video

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.net.Uri
import android.os.Build
import android.provider.BaseColumns
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import java.text.Collator
import java.util.Locale

internal enum class VideoAccess { Full, Selected, Denied }

internal fun Context.videoAccess(): VideoAccess {
    val permission = if (Build.VERSION.SDK_INT >= 33) {
        Manifest.permission.READ_MEDIA_VIDEO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }
    return when {
        checkSelfPermission(permission) == PERMISSION_GRANTED -> VideoAccess.Full
        Build.VERSION.SDK_INT >= 34 && checkSelfPermission(
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
        ) == PERMISSION_GRANTED -> VideoAccess.Selected
        else -> VideoAccess.Denied
    }
}

private val mediaColumns = arrayOf(
    BaseColumns._ID, MediaColumns.DISPLAY_NAME, MediaColumns.RELATIVE_PATH,
    MediaColumns.DURATION, MediaColumns.DATE_MODIFIED, MediaColumns.SIZE,
)

internal fun mediaCollection(volume: String): Uri = MediaStore.Video.Media.getContentUri(volume)

internal fun ContentResolver.readMedia(volume: String): List<IndexedVideo> {
    val collection = mediaCollection(volume)
    val cursor = checkNotNull(query(collection, mediaColumns, null, null, null))
    return cursor.use {
        val id = it.getColumnIndexOrThrow(BaseColumns._ID)
        val title = it.getColumnIndexOrThrow(MediaColumns.DISPLAY_NAME)
        val folder = it.getColumnIndexOrThrow(MediaColumns.RELATIVE_PATH)
        val duration = it.getColumnIndexOrThrow(MediaColumns.DURATION)
        val modified = it.getColumnIndexOrThrow(MediaColumns.DATE_MODIFIED)
        val sizeColumn = it.getColumnIndex(MediaColumns.SIZE)
        buildList {
            while (it.moveToNext()) {
                val mediaId = it.getLong(id)
                add(
                    IndexedVideo(
                        source = "media:$volume",
                        uri = ContentUris.withAppendedId(collection, mediaId).toString(),
                        title = it.getString(title)?.takeIf(String::isNotBlank) ?: "视频 $mediaId",
                        folder = it.getString(folder).orEmpty().trim('/'),
                        duration = it.getLong(duration).coerceAtLeast(0),
                        modified = it.getLong(modified).coerceAtLeast(0) * 1000,
                    ).apply { if (sizeColumn >= 0) bytes = it.getLong(sizeColumn).coerceAtLeast(0) },
                )
            }
        }
    }
}

private data class DocumentFolder(val id: String, val path: String)

private val documentColumns = arrayOf(
    Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
    Document.COLUMN_LAST_MODIFIED, Document.COLUMN_SIZE,
)

internal fun ContentResolver.readTree(tree: Uri, watched: MutableSet<Uri>): List<IndexedVideo> {
    val rootId = DocumentsContract.getTreeDocumentId(tree)
    val rootUri = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
    watched.add(rootUri)
    val folderName = checkNotNull(query(
        rootUri, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null,
    )).use {
        check(it.moveToFirst()) { "Folder is unavailable" }
        it.getString(0)?.takeIf(String::isNotBlank) ?: "文件夹"
    }
    val source = tree.toString()
    val pending = ArrayDeque<DocumentFolder>()
    val visited = HashSet<String>()
    val result = linkedMapOf<String, IndexedVideo>()
    pending.add(DocumentFolder(rootId, folderName))
    while (pending.isNotEmpty()) {
        val (parentId, path) = pending.removeFirst()
        if (!visited.add(parentId)) continue
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        watched.add(children)
        val cursor = checkNotNull(query(children, documentColumns, null, null, null))
        cursor.use {
            it.notificationUris?.let(watched::addAll)
            check(!it.extras.getBoolean(DocumentsContract.EXTRA_LOADING)) { "Folder is still loading" }
            val id = it.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
            val title = it.getColumnIndex(Document.COLUMN_DISPLAY_NAME)
            val mime = it.getColumnIndex(Document.COLUMN_MIME_TYPE)
            val modified = it.getColumnIndex(Document.COLUMN_LAST_MODIFIED)
            val sizeColumn = it.getColumnIndex(Document.COLUMN_SIZE)
            while (it.moveToNext()) {
                val documentId = it.getString(id)?.takeIf(String::isNotBlank) ?: continue
                val type = if (mime >= 0) it.getString(mime) else null
                val name = (if (title >= 0) it.getString(title) else null)
                    ?.takeIf(String::isNotBlank) ?: documentId.substringAfterLast('/')
                if (type == Document.MIME_TYPE_DIR) {
                    pending.add(DocumentFolder(documentId, "$path/$name"))
                } else if (isVideoDocument(type, name)) {
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, documentId).toString()
                    result[uri] = IndexedVideo(
                        source, uri, name, path, 0,
                        if (modified >= 0) it.getLong(modified).coerceAtLeast(0) else 0,
                    ).apply { if (sizeColumn >= 0) bytes = it.getLong(sizeColumn).coerceAtLeast(0) }
                }
            }
        }
    }
    return result.values.toList()
}

private val videoExtensions = setOf(
    "3g2", "3gp", "asf", "avi", "divx", "f4v", "flv", "m2ts", "m4v", "mkv", "mov", "mp4",
    "mpe", "mpeg", "mpg", "mts", "ogv", "rm", "rmvb", "ts", "vob", "webm", "wmv",
)

internal fun isVideoDocument(mimeType: String?, name: String): Boolean {
    val type = mimeType?.lowercase(Locale.ROOT)
    return when {
        type?.startsWith("video/") == true -> true
        type == "application/x-matroska" || type == "application/vnd.rn-realmedia" -> true
        type == null || type.isBlank() || type == "application/octet-stream" ->
            name.substringAfterLast('.', "").lowercase(Locale.ROOT) in videoExtensions
        else -> false
    }
}

internal class NaturalVideoOrder : Comparator<Clip> {
    private val collator = Collator.getInstance(Locale.SIMPLIFIED_CHINESE).apply {
        strength = Collator.PRIMARY
    }
    // Allocate collation keys only for unequal text. Numeric runs stay in the
    // original string, including episode numbers too large for a Long.
    private val keys = HashMap<String, java.text.CollationKey>()
    private fun key(text: String) = keys.getOrPut(text) { collator.getCollationKey(text) }

    override fun compare(a: Clip, b: Clip): Int = compareNames(a.title, b.title)
        .takeIf { it != 0 } ?: compareNames(a.folder, b.folder)
        .takeIf { it != 0 } ?: a.uri.compareTo(b.uri)

    fun compareNames(left: String, right: String): Int {
        if (left == right) return 0
        var i = 0
        var j = 0
        while (i < left.length && j < right.length) {
            val digit = left[i].isDigit()
            if (digit != right[j].isDigit()) return if (digit) -1 else 1
            val a = i
            val b = j
            do { i++ } while (i < left.length && left[i].isDigit() == digit)
            do { j++ } while (j < right.length && right[j].isDigit() == digit)
            if (!digit) {
                if (i-a == j-b && left.regionMatches(a, right, b, i-a)) continue
                val cmp = key(left.substring(a, i)).compareTo(key(right.substring(b, j)))
                if (cmp != 0) return cmp
                continue
            }
            var x = a
            var y = b
            while (x < i && left[x].digitToInt() == 0) x++
            while (y < j && right[y].digitToInt() == 0) y++
            if (i-x != j-y) return (i-x).compareTo(j-y)
            while (x < i) {
                val cmp = left[x++].digitToInt() - right[y++].digitToInt()
                if (cmp != 0) return cmp
            }
            if (i-a != j-b) return (i-a).compareTo(j-b)
        }
        return (left.length - i).compareTo(right.length - j)
    }
}
