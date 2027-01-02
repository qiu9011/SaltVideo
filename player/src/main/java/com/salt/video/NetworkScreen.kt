package com.salt.video

import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.Inet6Address
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

internal const val NETWORK_LOCAL_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

@Composable
fun NetworkScreen(play: (List<Clip>, Int) -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var direct by remember { mutableStateOf(true) }
    var protocol by remember { mutableStateOf(NetworkProtocol.WEB_DAV) }
    var linkNote by remember { mutableStateOf("") }
    var serverNote by remember { mutableStateOf("") }
    var link by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var domain by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var remote by remember { mutableStateOf<NetworkRemote?>(null) }
    var path by remember { mutableStateOf<List<String>>(emptyList()) }
    var entries by remember { mutableStateOf<List<NetworkEntry>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var onPermission by remember { mutableStateOf<(() -> Unit)?>(null) }
    val listState = rememberLazyListState()
    var expanded by remember(direct) { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<NetworkRecord?>(null) }
    val history = remember(context) { NetworkHistory(context) }
    var records by remember(history) { mutableStateOf(history.read()) }
    val visibleRecords = remember(records, direct) {
        records.filter { (it.protocol == null) == direct }
    }

    fun updateHistory(updated: List<NetworkRecord>) {
        records = updated
        history.write(updated)
    }

    // orderedEntries puts all directories before playable files.
    val playable = remember(entries) {
        val first = entries.indexOfFirst { !it.directory }
        if (first < 0) emptyList() else entries.subList(first, entries.size)
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val action = onPermission
        onPermission = null
        if (granted) action?.invoke()
        else {
            busy = false
            error = "请允许访问局域网后重试"
        }
    }

    fun runWithLocalAccess(host: String, action: () -> Unit) {
        busy = true
        error = null
        scope.launch {
            val needsPermission = Build.VERSION.SDK_INT >= 37 &&
                context.applicationInfo.targetSdkVersion >= 37 &&
                context.checkSelfPermission(NETWORK_LOCAL_PERMISSION) != PackageManager.PERMISSION_GRANTED &&
                withContext(Dispatchers.IO) { isLocalNetworkHost(host) }
            if (needsPermission) {
                onPermission = action
                permissionLauncher.launch(NETWORK_LOCAL_PERMISSION)
            } else {
                action()
            }
        }
    }

    fun load(target: NetworkRemote, directory: List<String>, connection: NetworkRecord? = null, newPassword: String? = null) {
        busy = true
        error = null
        scope.launch {
            try {
                entries = withContext(Dispatchers.IO) {
                    target.list(directory).orderedEntries()
                }
                remote = target
                if (connection != null) {
                    val saved = if (newPassword == null) connection else withContext(Dispatchers.IO) {
                        runCatching { ServerPasswords.seal(connection, newPassword) }.getOrNull()
                    }
                    if (saved != null) {
                        updateHistory(records.withRecent(saved))
                        serverNote = ""
                    }
                    else error = "连接成功，但密码加密失败，本次未保存"
                }
                path = directory
                password = ""
                showPassword = false
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                error = networkError(failure)
            } finally {
                busy = false
            }
        }
    }

    fun playLink(value: String, note: String = "") {
        focus.clearFocus()
        val url = networkHttpUrl(value)
        if (url == null) {
            error = "请输入有效的 HTTP 或 HTTPS 链接"
            return
        }
        runWithLocalAccess(url.host) {
            busy = false
            val name = url.pathSegments.lastOrNull()?.takeIf { '.' in it } ?: "网络视频"
            updateHistory(records.withRecent(NetworkRecord(url.toString(), note = note)))
            linkNote = ""
            play(listOf(Clip(url.toString(), name)), 0)
        }
    }

    fun connect(record: NetworkRecord, enteredPassword: String? = null) {
        focus.clearFocus()
        busy = true
        error = null
        scope.launch {
            val secret = enteredPassword ?: withContext(Dispatchers.IO) {
                runCatching { ServerPasswords.open(record) }.getOrNull()
            }
            if (secret == null) {
                busy = false
                error = "无法读取已保存的密码，请重新输入后连接"
                return@launch
            }
            try {
                val target = makeNetworkRemote(requireNotNull(record.protocol), record.address,
                    record.username, secret, record.domain)
                runWithLocalAccess(target.host) { load(target, emptyList(), record, enteredPassword) }
            } catch (failure: NetworkIssue) {
                busy = false
                error = failure.display
            }
        }
    }

    fun goBack() {
        val current = remote ?: return
        if (busy) return
        if (path.isEmpty()) {
            remote = null
            entries = emptyList()
            error = null
        } else {
            load(current, path.dropLast(1))
        }
    }

    BackHandler(enabled = remote != null, onBack = ::goBack)

    editing?.let { original ->
        NetworkEditDialog(original, records, dismiss = { editing = null }) { updated ->
            updateHistory(updated)
            editing = null
            error = null
        }
    }

    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        HomeHeader("网络")
        LazyColumn(
            Modifier.widthIn(max = 720.dp).fillMaxWidth(),
            state = listState,
            contentPadding = PaddingValues(start = SaltSpace.Edge, end = SaltSpace.Edge, top = 6.dp,
                bottom = LocalHomeDockHeight.current + 24.dp),
            verticalArrangement = Arrangement.spacedBy(SaltSpace.Gap)
        ) {
            val current = remote
            if (current == null) {
                item {
                    HomeSegments(listOf("播放链接", "连接服务器"), if (direct) 0 else 1, { index ->
                        if (!busy) {
                            direct = index == 0
                            error = null
                        }
                    }, Modifier.fillMaxWidth())
                }
                item {
                    SaltGroup {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                IconTile(if (direct) Icons.Outlined.Link else Icons.Outlined.Cloud)
                                Column(Modifier.weight(1f)) {
                                    Text(if (direct) "网络链接" else "媒体服务器",
                                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                    Text(if (direct) "粘贴视频地址，直接开始播放" else "浏览局域网或远程目录中的视频",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            if (direct) {
                                NetworkField(
                                    link, { link = it }, "HTTP、HTTPS 或 M3U8 链接",
                                    enabled = !busy, keyboardType = KeyboardType.Uri
                                )
                                NetworkField(linkNote, { linkNote = it }, "备注名称（可选）", enabled = !busy)
                                Button(
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    enabled = link.isNotBlank() && !busy,
                                    onClick = { playLink(link, linkNote) }
                                ) {
                                    Icon(Icons.Outlined.PlayArrow, contentDescription = null)
                                    Text("播放", Modifier.padding(start = 6.dp))
                                }
                            } else {
                                HomeSegments(NetworkProtocol.entries.map { it.label }, protocol.ordinal, { index ->
                                    val option = NetworkProtocol.entries[index]
                                    if (!busy && option != protocol) {
                                        protocol = option
                                        address = ""
                                        serverNote = ""
                                        username = ""
                                        password = ""
                                        domain = ""
                                        showPassword = false
                                        error = null
                                    }
                                }, Modifier.fillMaxWidth())
                                NetworkField(address, { address = it }, "服务器地址", protocol.example, !busy, KeyboardType.Uri)
                                if (protocol == NetworkProtocol.FTP ||
                                    (protocol == NetworkProtocol.WEB_DAV && address.trim().startsWith("http://",true))) {
                                    Text("此连接会明文传输账号和密码。请只在可信网络使用，优先选择 HTTPS WebDAV。",
                                        color=MaterialTheme.colorScheme.error, style=MaterialTheme.typography.bodySmall)
                                }
                                NetworkField(serverNote, { serverNote = it }, "备注名称（可选）", enabled = !busy)
                                NetworkField(username, { username = it }, "用户名（可选）", enabled = !busy)
                                OutlinedTextField(
                                    value = password, onValueChange = { password = it },
                                    label = { Text("密码（可选）") }, enabled = !busy, singleLine = true, shape = SaltShapes.Control,
                                    modifier = Modifier.fillMaxWidth(),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                                    trailingIcon = {
                                        IconButton(onClick = { showPassword = !showPassword }, enabled = !busy) {
                                            Icon(
                                                if (showPassword) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                                contentDescription = if (showPassword) "隐藏密码" else "显示密码"
                                            )
                                        }
                                    }
                                )
                                if (protocol == NetworkProtocol.SMB) {
                                    NetworkField(domain, { domain = it }, "域（可选）", enabled = !busy)
                                }
                                Button(
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    enabled = address.isNotBlank() && !busy,
                                    onClick = { connect(NetworkRecord(address.trim(), protocol, username.trim(), domain.trim(), note = serverNote), password) }
                                ) { Text(if (busy) "正在连接…" else "连接并浏览") }
                            }
                        }
                    }
                }
            } else {
                item {
                    SaltGroup {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = ::goBack, enabled = !busy) {
                                Icon(
                                    Icons.AutoMirrored.Outlined.ArrowBack,
                                    contentDescription = if (path.isEmpty()) "返回连接页" else "上一级"
                                )
                            }
                            Column(Modifier.weight(1f)) {
                                Text(current.host, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    if (path.isEmpty()) "根目录" else path.joinToString(" / "),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                    // The current directory matters most when a deep path does not fit.
                                    maxLines = 1, overflow = TextOverflow.StartEllipsis
                                )
                            }
                            IconButton(onClick = { runWithLocalAccess(current.host) { load(current, path) } }, enabled = !busy) {
                                Icon(Icons.Outlined.Refresh, contentDescription = "刷新目录")
                            }
                        }
                    }
                }
            }
            if (busy) {
                item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 6.dp)) }
            }
            error?.let { message ->
                item {
                    ErrorNotice(message)
                }
            }
            if (current == null && visibleRecords.isNotEmpty()) {
                item {
                    Text(if (direct) "已保存的链接" else "已保存的服务器",
                        modifier = Modifier.padding(start = 8.dp, top = 6.dp),
                        style = MaterialTheme.typography.titleSmall)
                }
                itemsIndexed(visibleRecords, key = { _, record -> record.identity }) { _, record ->
                    NetworkHistoryRow(record, enabled = !busy, expanded = expanded == record.identity,
                        expand = { expanded = if (it) record.identity else null },
                        open = {
                            expanded = null
                            scope.launch { listState.scrollToItem(0) }
                            if (record.protocol == null) {
                                linkNote = ""
                                link = record.address
                                playLink(record.address)
                            } else {
                                serverNote = ""
                                protocol = record.protocol
                                address = record.address
                                username = record.username
                                domain = record.domain
                                password = ""
                                showPassword = false
                                connect(record)
                            }
                        },
                        edit = {
                            expanded = null
                            focus.clearFocus()
                            editing = record
                        },
                        pin = {
                            expanded = null
                            updateHistory(records.togglePin(record))
                            if (!record.pinned) scope.launch { listState.animateScrollToItem(3) }
                        },
                        remove = {
                            expanded = null
                            updateHistory(records - record)
                        }
                    )
                }
            }
            if (current != null && !busy && entries.isEmpty() && error == null) {
                item {
                    Column(Modifier.fillMaxWidth().padding(vertical = 40.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        IconTile(Icons.Outlined.Folder, 60.dp)
                        Text("此目录没有可播放的媒体", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (current != null) {
                val directoryCount = entries.size - playable.size
                itemsIndexed(entries, key = { _, entry -> entry.name }) { index, entry ->
                    Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = .94f), shape = SaltShapes.Tile) {
                        ListItem(
                            modifier = Modifier.clickable(enabled = !busy) {
                                if (entry.directory) {
                                    runWithLocalAccess(current.host) { load(current, entry.path) }
                                } else {
                                    val start = index - directoryCount
                                    if (start >= 0) {
                                        runWithLocalAccess(current.host) {
                                            busy = false
                                            play(NetworkSources.playlist(current, playable), start)
                                        }
                                    }
                                }
                            },
                            headlineContent = { Text(entry.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            supportingContent = if (entry.directory || entry.size < 0) null else {
                                { Text(android.text.format.Formatter.formatShortFileSize(context, entry.size)) }
                            },
                            leadingContent = {
                                IconTile(if (entry.directory) Icons.Outlined.Folder else Icons.Outlined.PlayArrow,
                                    40.dp, lemon = !entry.directory)
                            },
                            trailingContent = if (entry.directory) {
                                { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null) }
                            } else null,
                            colors = androidx.compose.material3.ListItemDefaults.colors(containerColor = Color.Transparent)
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun NetworkField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    hint: String? = null,
    enabled: Boolean = true,
    keyboardType: KeyboardType = KeyboardType.Text
) {
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) },
        placeholder = hint?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = enabled,
        shape = SaltShapes.Control,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType)
    )
}

private fun isLocalNetworkHost(host: String): Boolean {
    val name = host.trimEnd('.')
    if (name.equals("localhost", ignoreCase = true)) return false
    if (name.endsWith(".local", ignoreCase = true) || '.' !in name && ':' !in name) return true
    return runCatching {
        InetAddress.getAllByName(name).any { address ->
            !address.isLoopbackAddress && (address.isSiteLocalAddress || address.isLinkLocalAddress ||
                address is Inet6Address && address.address[0].toInt() and 0xFE == 0xFC)
        }
    }.getOrDefault(false)
}

private fun networkError(failure: Exception): String = when (failure) {
    is NetworkIssue -> failure.display
    is UnknownHostException -> "找不到服务器，请检查地址"
    is SocketTimeoutException -> "连接超时，请检查服务器和网络"
    is SSLException -> "无法验证 HTTPS 服务器证书或建立安全连接"
    else -> "无法连接或读取目录，请检查服务器地址、网络和访问权限"
}
