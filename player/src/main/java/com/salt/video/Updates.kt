package com.salt.video

import android.content.Intent
import androidx.core.net.toUri
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

private const val repo = "qiu9011/SaltVideo"
private val client by lazy { OkHttpClient.Builder().callTimeout(12, TimeUnit.SECONDS).build() }

internal fun compareRelease(tag: String, installed: String): Int? {
    fun parts(value: String) = Regex("""[vV]?(\d+)\.(\d+)\.(\d+)(?:-([\w.-]+))?""")
        .matchEntire(value.trim())?.groupValues
    val a = parts(tag) ?: return null
    val b = parts(installed) ?: return null
    for (i in 1..3) {
        val cmp = (a[i].toIntOrNull() ?: return null).compareTo(b[i].toIntOrNull() ?: return null)
        if (cmp != 0) return cmp
    }
    if (a[4] == b[4]) return 0
    return if (a[4].isEmpty()) 1 else if (b[4].isEmpty()) -1 else null
}

private data class Update(val summary: String, val path: String)

private fun checkRepository(installed: String): Update {
    fun fetch(path: String): JSONObject? {
        val request = Request.Builder().url("https://api.github.com/repos/$repo/$path").build()
        return client.newCall(request).execute().use { response ->
            if (response.code == 404) return null
            check(response.isSuccessful)
            JSONObject(checkNotNull(response.body).string())
        }
    }
    val release = fetch("releases/latest")
    if (release == null) {
        val head = checkNotNull(fetch("commits/main"))
        val message = head.getJSONObject("commit").getString("message").lineSequence().first().take(100)
        val date = head.getJSONObject("commit").getJSONObject("committer").optString("date").take(10)
        return Update("暂无正式版本\nmain · $date · ${head.getString("sha").take(7)}\n$message", "commits/main")
    }
    val tag = release.getString("tag_name")
    val label = when (compareRelease(tag, installed)) {
        1 -> "发现新版本"
        0 -> "已是最新正式版"
        -1 -> "本机版本高于正式版"
        else -> "仓库正式版"
    }
    return Update("$label · $tag\n${release.optString("body").take(350)}".trim(), "releases/latest")
}

@Composable
internal fun UpdateSettings(installed: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Update?>(null) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Row {
            TextButton(enabled = !loading, onClick = {
                loading = true
                scope.launch {
                    try {
                        result = withContext(Dispatchers.IO) { checkRepository(installed) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        result = Update("检查失败，请稍后重试或直接查看仓库", "")
                    } finally { loading = false }
                }
            }) { Text(if (loading) "正在检查…" else "检查更新") }
            TextButton(onClick = {
                val url = "https://github.com/$repo/${result?.path.orEmpty()}"
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }
                    .onFailure { Toast.makeText(context, "无法打开浏览器", Toast.LENGTH_SHORT).show() }
            }) { Text(if (result?.path == "releases/latest") "查看发布页" else "查看仓库") }
        }
        result?.let { Text(it.summary, style = MaterialTheme.typography.bodyMedium) }
    }
}
