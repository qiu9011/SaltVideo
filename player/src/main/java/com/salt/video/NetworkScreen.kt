package com.salt.video

import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hierynomus.mssmb2.SMBApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.Inet6Address
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import javax.net.ssl.SSLException

internal const val NETWORK_LOCAL_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

@Composable
fun NetworkScreen(play: (List<Clip>, Int) -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var direct by remember { mutableStateOf(true) }
    var protocol by remember { mutableStateOf(NetworkProtocol.WEB_DAV) }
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

    fun load(target: NetworkRemote, directory: List<String>) {
        busy = true
        error = null
        scope.launch {
            try {
                entries = withContext(Dispatchers.IO) {
                    target.list(directory)
                        .filter { it.directory || it.isPlayable() }
                        .sortedWith(compareBy<NetworkEntry> { !it.directory }.thenBy { it.name.lowercase(Locale.ROOT) })
                }
                remote = target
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

    LazyColumn(
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text("网络", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
        }
        val current = remote
        if (current == null) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = direct, enabled = !busy, label = { Text("播放链接") },
                        onClick = {
                            direct = true
                            error = null
                        }
                    )
                    FilterChip(
                        selected = !direct, enabled = !busy, label = { Text("连接服务器") },
                        onClick = {
                            direct = false
                            error = null
                        }
                    )
                }
            }
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    shape = RoundedCornerShape(22.dp)
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                                Icon(
                                    if (direct) Icons.Outlined.Link else Icons.Outlined.Cloud,
                                    contentDescription = null,
                                    modifier = Modifier.padding(10.dp).size(22.dp),
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                            Text(
                                if (direct) "网络链接" else "媒体服务器",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        if (direct) {
                            NetworkField(
                                link, { link = it }, "HTTP、HTTPS 或 M3U8 链接",
                                enabled = !busy, keyboardType = KeyboardType.Uri
                            )
                            Button(
                                enabled = link.isNotBlank() && !busy,
                                onClick = {
                                    focus.clearFocus()
                                    val url = networkHttpUrl(link)
                                    if (url == null) {
                                        error = "请输入有效的 HTTP 或 HTTPS 链接"
                                    } else {
                                        runWithLocalAccess(url.host) {
                                            busy = false
                                            val name = url.pathSegments.lastOrNull()?.takeIf { '.' in it } ?: "网络视频"
                                            play(listOf(Clip(url.toString(), name)), 0)
                                        }
                                    }
                                }
                            ) {
                                Icon(Icons.Outlined.PlayArrow, contentDescription = null)
                                Text("播放", Modifier.padding(start = 6.dp))
                            }
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                NetworkProtocol.entries.forEach { option ->
                                    FilterChip(
                                        selected = option == protocol, enabled = !busy,
                                        onClick = {
                                            if (option != protocol) {
                                                protocol = option
                                                address = ""
                                                username = ""
                                                password = ""
                                                domain = ""
                                                showPassword = false
                                                error = null
                                            }
                                        },
                                        label = { Text(option.label) }
                                    )
                                }
                            }
                            NetworkField(address, { address = it }, "服务器地址", protocol.example, !busy, KeyboardType.Uri)
                            if (protocol == NetworkProtocol.FTP ||
                                (protocol == NetworkProtocol.WEB_DAV && address.trim().startsWith("http://",true))) {
                                Text("此连接会明文传输账号和密码。请只在可信网络使用，优先选择 HTTPS WebDAV。",
                                    color=MaterialTheme.colorScheme.error, style=MaterialTheme.typography.bodySmall)
                            }
                            NetworkField(username, { username = it }, "用户名（可选）", enabled = !busy)
                            OutlinedTextField(
                                value = password, onValueChange = { password = it },
                                label = { Text("密码（可选）") }, enabled = !busy, singleLine = true,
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
                            FilledTonalButton(
                                enabled = address.isNotBlank() && !busy,
                                onClick = {
                                    focus.clearFocus()
                                    try {
                                        val target = makeNetworkRemote(protocol, address, username.trim(), password, domain.trim())
                                        runWithLocalAccess(target.host) { load(target, emptyList()) }
                                    } catch (failure: NetworkIssue) {
                                        error = failure.display
                                    }
                                }
                            ) { Text("连接并浏览") }
                        }
                    }
                }
            }
        } else {
            item {
                Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(18.dp)) {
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
                                maxLines = 1, overflow = TextOverflow.Ellipsis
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
            item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        }
        error?.let { message ->
            item {
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.errorContainer) {
                    Text(
                        message, modifier = Modifier.fillMaxWidth().padding(12.dp),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }
        if (current != null && !busy && entries.isEmpty() && error == null) {
            item {
                Box(Modifier.fillMaxWidth().height(130.dp), contentAlignment = Alignment.Center) {
                    Text("此目录没有可播放的媒体", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (current != null) {
            val playable = entries.filter(NetworkEntry::isPlayable)
            items(entries, key = { it.name }) { entry ->
                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(14.dp)) {
                    ListItem(
                        modifier = Modifier.clickable(enabled = !busy) {
                            if (entry.directory) {
                                runWithLocalAccess(current.host) { load(current, entry.path) }
                            } else {
                                val start = playable.indexOf(entry)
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
                            Icon(
                                if (entry.directory) Icons.Outlined.Folder else Icons.Outlined.PlayArrow,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        },
                        trailingContent = if (entry.directory) {
                            { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null) }
                        } else null,
                        colors = androidx.compose.material3.ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                    )
                }
            }
        }
    }
}

@Composable
private fun NetworkField(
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
    is SMBApiException -> when (failure.status.name) {
        "STATUS_LOGON_FAILURE", "STATUS_ACCESS_DENIED", "STATUS_WRONG_PASSWORD" -> "SMB 拒绝访问，请检查账号及共享权限"
        "STATUS_BAD_NETWORK_NAME", "STATUS_OBJECT_NAME_NOT_FOUND", "STATUS_OBJECT_PATH_NOT_FOUND" -> "找不到 SMB 共享或目录"
        else -> "无法读取 SMB 目录"
    }
    else -> "无法连接或读取目录，请检查服务器地址、网络和访问权限"
}
