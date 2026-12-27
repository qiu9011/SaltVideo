package com.salt.video

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.DocumentsContract as Docs
import android.provider.MediaStore
import androidx.activity.result.IntentSenderRequest
import androidx.core.net.toUri
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class FileAction { Rename, Move, Delete, Copy, ChooseFolder, ForgetHistory }
internal enum class FilePrompt { Write, Delete, Copy, Folder }

// An activity result belongs to the immutable request that opened the picker.
// Neither a newly selected clip nor edited input may supply its arguments.
internal data class FileRequest(
    val action: FileAction,
    val clip: Clip,
    val target: String = "",
    val tree: String? = null,
) {
    val prompt: FilePrompt? get() = when (action) {
        FileAction.Rename, FileAction.Move -> if (isMediaVideo(clip.uri)) FilePrompt.Write else null
        FileAction.Delete -> if (isMediaVideo(clip.uri)) FilePrompt.Delete else null
        FileAction.Copy -> FilePrompt.Copy
        FileAction.ChooseFolder -> FilePrompt.Folder
        FileAction.ForgetHistory -> null
    }

    fun accepts(result: FilePrompt, selectedUri: String?): Boolean =
        prompt == result && (clip.uri == selectedUri || result == FilePrompt.Delete)

    fun saved() = listOf(action.name, clip.uri, clip.title, clip.folder, clip.duration.toString(),
        clip.modified.toString(), clip.bytes.toString(), target, tree.orEmpty())

    companion object {
        fun restore(values: List<String>): FileRequest? {
            if (values.size != 9) return null
            val action = FileAction.entries.find { it.name == values[0] } ?: return null
            val clip = Clip(values[1], values[2], values[3], values[4].toLongOrNull() ?: return null,
                values[5].toLongOrNull() ?: return null, values[6].toLongOrNull() ?: return null)
            return FileRequest(action, clip, values[7], values[8].ifBlank { null })
        }
    }
}

internal data class FileResult(val message: String, val folder: Uri? = null)

internal class FileProblem(override val message: String) : Exception(message)

internal fun fileProblem(error: Exception): String = when (error) {
    is CancellationException -> throw error
    is FileProblem -> error.message
    is SecurityException -> "没有文件访问权限，请重新授权该文件夹"
    is IOException -> "读写失败，请检查剩余空间和文件权限"
    is ActivityNotFoundException -> "系统文件选择器不可用"
    is IllegalStateException -> "提供方无法完成操作，请刷新后重试"
    else -> "当前位置不支持此操作，请更换目录或使用复制"
}

internal class FileOperations(private val context: Context) {
    private val resolver = context.contentResolver

    suspend fun metadata(clip: Clip): Clip? = withContext(Dispatchers.IO) {
        try { resolver.currentClip(clip) } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) { null }
    }

    suspend fun authorization(request: FileRequest): IntentSenderRequest? = withContext(Dispatchers.IO) {
        val uri = request.clip.uri.toUri()
        val intent = when (request.prompt) {
            FilePrompt.Write -> {
                if (context.checkCallingOrSelfUriPermission(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    == PackageManager.PERMISSION_GRANTED) return@withContext null
                MediaStore.createWriteRequest(resolver, listOf(uri))
            }
            FilePrompt.Delete -> {
                resolver.verifySource(request.clip)
                MediaStore.createDeleteRequest(resolver, listOf(uri))
            }
            else -> return@withContext null
        }
        IntentSenderRequest.Builder(intent.intentSender).build()
    }

    suspend fun execute(
        request: FileRequest,
        approved: FilePrompt? = null,
        picked: Uri? = null,
        progress: (Float) -> Unit,
    ): FileResult = withContext(Dispatchers.IO) {
        val clip = request.clip
        val uri = clip.uri.toUri()
        require(approved == null || approved == request.prompt)
        when (request.action) {
            FileAction.Rename, FileAction.Move -> {
                val rename = request.action == FileAction.Rename
                val tree = if (rename) null else request.tree?.toUri()
                val updated = resolver.changeVideo(clip, request.target.takeIf { rename },
                    request.target.takeUnless { rename }, tree)
                Library.relocated(clip, updated)
                if (tree != null) Library.addTree(tree)
                FileResult(if (rename) "已重命名为 ${updated.title}" else "已移动到 ${updated.folder}")
            }
            FileAction.Delete -> {
                if (isMediaVideo(clip.uri)) {
                    // The system itself already performed the confirmed deletion.
                    require(approved == FilePrompt.Delete)
                } else {
                    require(Docs.isDocumentUri(context, uri))
                    resolver.verifySource(clip)
                    if (!Docs.deleteDocument(resolver, uri)) throw FileProblem("文件夹只读或不支持删除")
                }
                Library.onFileDeleted(clip.uri)
                FileResult("已删除视频")
            }
            FileAction.ForgetHistory -> {
                Library.forgetHistory(clip.uri)
                FileResult("已移除播放记录")
            }
            FileAction.Copy -> {
                require(approved == FilePrompt.Copy)
                val target = requireNotNull(acceptedDocument(picked))
                context.copyVideo(clip, target, progress)
                Library.scan()
                FileResult("副本已保存")
            }
            FileAction.ChooseFolder -> {
                require(approved == FilePrompt.Folder)
                val tree = requireNotNull(acceptedDocument(picked))
                require(Docs.isTreeUri(tree))
                if (tree.authority != uri.authority) throw FileProblem("跨提供方移动不可用，请使用复制")
                val doc = Docs.buildDocumentUriUsingTree(tree, Docs.getTreeDocumentId(tree))
                val name = resolver.query(doc, arrayOf(Docs.Document.COLUMN_DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
                if (name.isNullOrBlank()) throw FileProblem("无法读取所选文件夹")
                FileResult(name, tree)
            }
        }
    }
}
