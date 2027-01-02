package com.salt.video

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun NetworkEditDialog(
    original: NetworkRecord, records: List<NetworkRecord>,
    dismiss: () -> Unit, save: (List<NetworkRecord>) -> Unit
) {
    val scope = rememberCoroutineScope()
    var note by remember { mutableStateOf(original.note) }
    var address by remember { mutableStateOf(original.address) }
    var protocol by remember { mutableStateOf(original.protocol) }
    var username by remember { mutableStateOf(original.username) }
    var domain by remember { mutableStateOf(original.domain) }
    var password by remember { mutableStateOf("") }
    var keepPassword by remember { mutableStateOf(original.sealedPassword.isNotEmpty()) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val type = protocol

    fun submit() {
        saving = true
        error = null
        val draft = NetworkRecord(address, type, username, domain, note = note)
        val replacement = if (keepPassword) null else password
        scope.launch {
            try {
                save(withContext(Dispatchers.IO) { records.editRecord(original, draft, replacement) })
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: RecordEditError) {
                error = failure.display
            } catch (failure: NetworkIssue) {
                error = failure.display
            } catch (_: Exception) {
                error = "无法保存，请重新输入密码后重试"
            } finally {
                saving = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!saving) dismiss() },
        title = { Text(if (type == null) "编辑链接" else "编辑服务器") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                NetworkField(note, { note = it }, "备注名称（可选）", enabled = !saving)
                if (type == null) {
                    NetworkField(address, { address = it }, "播放链接", enabled = !saving, keyboardType = KeyboardType.Uri)
                } else {
                    HomeSegments(NetworkProtocol.entries.map { it.label }, type.ordinal,
                        { if (!saving) protocol = NetworkProtocol.entries[it] }, Modifier.fillMaxWidth())
                    NetworkField(address, { address = it }, "服务器地址", type.example, !saving, KeyboardType.Uri)
                    if (type == NetworkProtocol.FTP ||
                        (type == NetworkProtocol.WEB_DAV && address.trim().startsWith("http://", true))) {
                        Text("此连接会明文传输账号和密码，请只在可信网络使用。",
                            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                    NetworkField(username, { username = it }, "用户名（可选）", enabled = !saving)
                    if (type == NetworkProtocol.SMB) {
                        NetworkField(domain, { domain = it }, "域（可选）", enabled = !saving)
                    }
                    if (original.sealedPassword.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .toggleable(keepPassword, enabled = !saving, role = Role.Checkbox,
                                onValueChange = { keepPassword = it }),
                            verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(keepPassword, onCheckedChange = null, enabled = !saving)
                            Text("沿用已保存的密码", Modifier.padding(start = 10.dp))
                        }
                    }
                    if (!keepPassword) {
                        OutlinedTextField(password, { password = it }, enabled = !saving,
                            label = { Text(if (original.sealedPassword.isEmpty()) "密码（可选）" else "新密码（留空清除）") },
                            singleLine = true, shape = SaltShapes.Control, modifier = Modifier.fillMaxWidth(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            visualTransformation = PasswordVisualTransformation())
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(onClick = ::submit, enabled = !saving && address.isNotBlank()) {
                Text(if (saving) "保存中…" else "保存")
            }
        },
        dismissButton = { TextButton(onClick = dismiss, enabled = !saving) { Text("取消") } }
    )
}
