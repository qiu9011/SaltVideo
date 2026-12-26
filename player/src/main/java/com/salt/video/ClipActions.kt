package com.salt.video

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.DocumentsContract as Docs
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import kotlinx.coroutines.*

internal val LocalClipActions = staticCompositionLocalOf<(Clip) -> Unit> { {} }
private enum class Page(val label: String) {
    Actions("视频操作"), Rename("重命名"), Move("移动到"), Info("视频信息"),
    Delete("永久删除"), History("移除播放记录")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ClipActionsHost(content: @Composable () -> Unit) {
    var selected by remember { mutableStateOf<Clip?>(null) }
    var pendingDelete by rememberSaveable { mutableStateOf<String?>(null) }
    var page by remember { mutableStateOf(Page.Actions) }
    var name by remember { mutableStateOf("") }
    var destination by remember { mutableStateOf("") }
    var tree by remember { mutableStateOf<Uri?>(null) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(-1f) }
    var problem by remember { mutableStateOf("") }
    val context = LocalContext.current
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    fun toast(message: String) = Toast.makeText(context,message,Toast.LENGTH_SHORT).show()
    fun dismiss() { if (!busy) selected = null }
    fun navigate(target: Page) {
        problem = ""
        page = target
    }
    fun perform(work: suspend (Clip) -> String) {
        val clip = selected ?: return
        if (busy) return
        busy = true
        progress = -1f
        problem = ""
        scope.launch {
            try {
                val message = withContext(Dispatchers.IO) { work(clip) }
                selected = null
                toast(message)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = when (e) {
                    is SecurityException -> "没有写入权限，请重新授权该文件夹"
                    is IllegalStateException -> e.message?.takeIf { it.firstOrNull()?.code in 0x4e00..0x9fff }
                        ?: "提供方无法完成操作，请刷新后重试"
                    is java.io.IOException -> "读写失败，请检查剩余空间和文件权限"
                    else -> "当前位置不支持此操作，请更换目录或使用复制"
                }
            } finally { busy = false }
        }
    }
    val delete = rememberLauncherForActivityResult(StartIntentSenderForResult()) { result ->
        val uri = pendingDelete
        pendingDelete = null
        if (result.resultCode == Activity.RESULT_OK && uri != null) {
            Library.onFileDeleted(uri)
            selected = null
            toast("已删除视频")
        }
    }
    fun applyChange() {
        val clip = selected ?: return
        val rename = page == Page.Rename
        val title = if (rename) renamedVideo(clip.title,name) ?: return else null
        val folder = if (rename) null else destination.trim().trimEnd('/')
        val targetTree = tree
        perform {
            val updated = resolver.changeVideo(it,title,folder,targetTree)
            Library.relocated(it,updated)
            if (targetTree != null && !rename) Library.addTree(targetTree)
            if (rename) "已重命名为 ${updated.title}" else "已移动到 ${updated.folder}"
        }
    }
    val write = rememberLauncherForActivityResult(StartIntentSenderForResult()) {
        if (it.resultCode == Activity.RESULT_OK && page in listOf(Page.Move,Page.Rename)) applyChange()
    }
    val copy = rememberLauncherForActivityResult(CreateDocument("video/*")) { target ->
        if (target != null) perform { clip ->
            context.copyVideo(clip, target) { progress = it }
            Library.scan()
            "副本已保存"
        }
    }
    val folderPicker = rememberLauncherForActivityResult(OpenDocumentTree()) { uri ->
        if (uri != null) {
            val doc = Docs.buildDocumentUriUsingTree(uri, Docs.getTreeDocumentId(uri))
            tree = uri
            scope.launch {
                destination = withContext(Dispatchers.IO) {
                    runCatching { resolver.query(doc, arrayOf(Docs.Document.COLUMN_DISPLAY_NAME), null,null,null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull().orEmpty()
                }
                if (destination.isBlank()) problem = "无法读取所选文件夹"
            }
        }
    }
    val show: (Clip) -> Unit = remember { { item ->
        selected = item
        name = item.title.substringBeforeLast('.')
        destination = ""
        tree = null
        page = Page.Actions
        problem = ""
    } }
    CompositionLocalProvider(LocalClipActions provides show, content = content)
    val clip = selected ?: return
    val uri = clip.uri.toUri()
    LaunchedEffect(clip.uri) {
        val current = withContext(Dispatchers.IO) { runCatching { resolver.currentClip(clip) }.getOrNull() }
        if (current != null && selected?.uri == current.uri && page == Page.Actions) {
            selected = current
            name = current.title.substringBeforeLast('.')
        }
    }
    val media = isMediaVideo(clip.uri)
    val document = !media && uri.scheme == "content" && Docs.isDocumentUri(context,uri)
    val favorites by Library.favorites.collectAsState()
    val played by Library.history.collectAsState()
    val bookmarked = favorites.any { it.uri == clip.uri }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true,
        confirmValueChange = { !busy })
    fun goBack() { if (!busy) { if (page == Page.Actions) dismiss() else navigate(Page.Actions) } }
    ModalBottomSheet(onDismissRequest = ::dismiss, sheetState = sheet,
        containerColor = MaterialTheme.colorScheme.surface, sheetMaxWidth = 580.dp,
        shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
        dragHandle = { Box(Modifier.padding(vertical = 12.dp).size(42.dp,4.dp)
            .background(MaterialTheme.colorScheme.outlineVariant,CircleShape)) }) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp).padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                HomeThumbnail(clip, Modifier.size(94.dp,66.dp).clip(RoundedCornerShape(15.dp)))
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(clip.title, style = MaterialTheme.typography.titleMedium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                    Text(listOfNotNull(clip.bytes.takeIf { it > 0 }?.let(::infoSize),
                        clip.duration.takeIf { it > 0 }?.let { infoDuration(it).substringBefore('.') },
                        clip.folder.substringAfterLast('/').ifBlank { null }).joinToString("  ·  "),
                        style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                FilledTonalIconButton(onClick = ::goBack, enabled = !busy) {
                    if (page == Page.Actions) Icon(Icons.Rounded.Close,"关闭")
                    else Icon(Icons.AutoMirrored.Rounded.ArrowBack,"返回操作")
                }
            }
            if (busy) {
                if (progress < 0) LinearProgressIndicator(Modifier.fillMaxWidth())
                else LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                Text(if (progress < 0) "正在处理…" else "正在复制  ${(progress*100).toInt()}%")
            } else AnimatedContent(page, label = "文件操作切换", transitionSpec = {
                (fadeIn() + slideInHorizontally { if (targetState == Page.Actions) -it/8 else it/8 })
                    .togetherWith(fadeOut())
            }) { current ->
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (current != Page.Actions) Text(current.label, style = MaterialTheme.typography.titleLarge)
                    when (current) {
                        Page.Actions -> {
                            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                QuickAction(Icons.Rounded.Replay,"从头播放") {
                                    PlaybackService.current.value?.open(listOf(clip),0,at = 0L)
                                    dismiss()
                                }
                                QuickAction(if (bookmarked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                                    if (bookmarked) "取消收藏" else "收藏") { Library.favorite(clip) }
                                QuickAction(Icons.Rounded.Share,"分享") {
                                    val send = Intent(Intent.ACTION_SEND).setType("video/*")
                                        .putExtra(Intent.EXTRA_STREAM,uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    launchDocument(context) { context.startActivity(Intent.createChooser(send,"分享视频")) }
                                }
                                QuickAction(Icons.Rounded.Info,"详情") { navigate(Page.Info) }
                            }
                            ActionGroup {
                                if (media || document) {
                                    ActionRow(Icons.Rounded.DriveFileRenameOutline,"重命名") { navigate(Page.Rename) }
                                    ActionRow(Icons.Rounded.DriveFileMove,"移动到") { navigate(Page.Move) }
                                }
                                ActionRow(Icons.Rounded.FileCopy,"复制到") {
                                    launchDocument(context) { copy.launch(clip.title) }
                                }
                                ActionRow(Icons.Rounded.OpenInNew,"其他应用打开") {
                                    val open = Intent(Intent.ACTION_VIEW).setDataAndType(uri,"video/*")
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    launchDocument(context) { context.startActivity(Intent.createChooser(open,"打开方式")) }
                                }
                            }
                            ActionGroup {
                                if (played.any { it.uri == clip.uri }) ActionRow(Icons.Rounded.History,"移除播放记录") {
                                    navigate(Page.History)
                                }
                                if (media || document) ActionRow(Icons.Rounded.DeleteOutline,"永久删除",true) {
                                    navigate(Page.Delete)
                                }
                            }
                        }
                        Page.Rename, Page.Move -> {
                            val rename = current == Page.Rename
                            if (rename) {
                                OutlinedTextField(name,{ name = it }, Modifier.fillMaxWidth(),
                                    label = { Text("文件名") }, singleLine = true,
                                    suffix = { clip.title.substringAfterLast('.', "").takeIf { it.isNotBlank() }?.let { Text(".$it") } })
                            } else if (media) {
                                FolderChoices(clip, destination) { destination = it }
                            } else {
                                Text("选择同一文件提供方的目录。移动后将目标文件夹添加到媒体库。")
                                OutlinedButton(onClick = { launchDocument(context) { folderPicker.launch(null) } }) {
                                    Text(destination.ifBlank { "选择目标文件夹" })
                                }
                            }
                            val target = if (rename) renamedVideo(clip.title,name)
                                else if (media) destinationFolder(destination)?.takeIf { it != clip.folder }
                                else destination.takeIf { tree != null && it.isNotBlank() }
                            Text(target?.let { if (rename) "新名称  $it" else "目标  $it/${clip.title}" }
                                ?: if (rename) "保留原扩展名，不能使用路径字符" else "请选择与原位置不同的有效目录",
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Button(modifier = Modifier.fillMaxWidth(), enabled = target != null, onClick = {
                                if (media && context.checkCallingOrSelfUriPermission(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                                    != PackageManager.PERMISSION_GRANTED) {
                                    runCatching {
                                        val sender = MediaStore.createWriteRequest(resolver,listOf(uri)).intentSender
                                        write.launch(IntentSenderRequest.Builder(sender).build())
                                    }.onFailure { problem = "无法发起系统写入请求" }
                                } else applyChange()
                            }) { Text(if (rename) "保存名称" else "确认移动") }
                        }
                        Page.Info -> FileDetails(clip)
                        Page.History, Page.Delete -> {
                            val deleting = current == Page.Delete
                            Text(if (deleting) "文件将从存储中永久删除，收藏和播放记录也会移除。此操作无法撤销。"
                                else "清除此视频的历史和续播位置，保留视频文件与收藏。")
                            Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                OutlinedButton(onClick = ::goBack, modifier = Modifier.weight(1f)) { Text("取消") }
                                Button(modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error), onClick = {
                                    if (!deleting) {
                                        Library.forgetHistory(clip.uri)
                                        dismiss()
                                    } else if (media) {
                                        runCatching {
                                            val sender = MediaStore.createDeleteRequest(resolver,listOf(uri)).intentSender
                                            pendingDelete = clip.uri
                                            delete.launch(IntentSenderRequest.Builder(sender).build())
                                        }.onFailure { pendingDelete = null; problem = "无法请求系统删除" }
                                    } else if (document) perform {
                                        check(Docs.deleteDocument(resolver,uri)) { "文件夹只读或不支持删除" }
                                        Library.onFileDeleted(it.uri)
                                        "已删除视频"
                                    }
                                }) { Text(if (deleting) "永久删除" else "移除记录") }
                            }
                        }
                    }
                }
            }
            if (problem.isNotBlank()) Text(problem, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun RowScope.QuickAction(icon: ImageVector, title: String, click: () -> Unit) {
    val lemon = title == "从头播放" || title == "取消收藏"
    Column(Modifier.weight(1f).clip(RoundedCornerShape(18.dp)).clickable(onClick = click)
        .padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Box(Modifier.size(50.dp).background(if (lemon) Color(0xFFFFE969)
            else MaterialTheme.colorScheme.primaryContainer,CircleShape),contentAlignment = Alignment.Center) {
            Icon(icon,null,tint = if (lemon) Color(0xFF193C68) else MaterialTheme.colorScheme.primary)
        }
        Text(title,style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun ActionGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp))
        .background(MaterialTheme.colorScheme.surfaceContainer).padding(vertical = 3.dp),content = content)
}

@Composable
private fun ActionRow(icon: ImageVector, title: String, danger: Boolean = false, click: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clickable(onClick = click).heightIn(min = 54.dp)
        .padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Icon(icon,null,Modifier.size(22.dp),tint = if (danger) colors.error else colors.primary)
        Text(title,Modifier.weight(1f),color = if (danger) colors.error else colors.onSurface,
            style = MaterialTheme.typography.bodyLarge)
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,null,Modifier.size(18.dp),tint = colors.onSurfaceVariant)
    }
}

@Composable
private fun FolderChoices(clip: Clip, value: String, select: (String) -> Unit) {
    val videos by Library.videos.collectAsState()
    val folders = remember(videos,clip) {
        val volume = clip.uri.toUri().pathSegments.firstOrNull()
        (listOf("Movies","DCIM","Pictures") + videos.asSequence()
            .filter { it.uri.startsWith("content://media/$volume/") }
            .mapNotNull { destinationFolder(it.folder) }.distinct().sorted().toList())
            .distinct().filterNot { it == clip.folder }
    }
    Text("当前位置  ${clip.folder}",style = MaterialTheme.typography.bodySmall)
    OutlinedTextField(value,select,Modifier.fillMaxWidth(),singleLine = true,
        label = { Text("同一存储卷内的目标目录") }, placeholder = { Text("Movies/旅行") })
    Text("点选目录或输入新路径。跨存储卷请使用复制。",style = MaterialTheme.typography.bodySmall)
    androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth().heightIn(max = 210.dp)) {
        items(folders.size) { i ->
            ActionRow(if (value == folders[i]) Icons.Rounded.CheckCircle else Icons.Rounded.Folder,
                folders[i]) { select(folders[i]) }
        }
    }
}

@Composable
private fun FileDetails(clip: Clip) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val sections by produceState<List<VideoInfoSection>?>(null, clip.uri) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val file = readVideoInfo(context, clip.uri.toUri())
                videoInfoSections(clip, clip.duration, "", emptyList(), file)
            }.getOrDefault(emptyList())
        }
    }
    val path = if (clip.folder.isBlank()) clip.uri else "${clip.folder}/${clip.title}"
    Text(path,style = MaterialTheme.typography.bodyMedium)
    TextButton(onClick = { scope.launch {
        clipboard.setClipEntry(ClipEntry(android.content.ClipData.newPlainText("视频位置",path)))
    } }) { Text("复制位置") }
    if (sections == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    else if (sections.isNullOrEmpty()) Text("无法读取详细信息，请检查文件授权")
    for (section in sections.orEmpty()) {
        Text(section.name,color = MaterialTheme.colorScheme.primary,fontWeight = FontWeight.SemiBold)
        ActionGroup {
            for ((key, value) in section.rows) Row(Modifier.padding(16.dp,7.dp)) {
                Text(key,Modifier.weight(.35f),color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value,Modifier.weight(.65f))
            }
        }
    }
}
