package com.salt.video

import android.content.Context
import org.json.JSONArray
import org.json.JSONException

internal data class NetworkRecord(
    val address: String,
    val protocol: NetworkProtocol? = null,
    val username: String = "",
    val domain: String = "",
    val sealedPassword: String = "",
    val pinned: Boolean = false,
    val note: String = ""
) {
    // Length prefixes keep fields unambiguous even when an address contains delimiters.
    val identity = listOf(protocol?.name.orEmpty(), address, username, domain)
        .joinToString("") { "${it.length}:$it" }
    val title: String get() = note.ifBlank { displayAddress }
    val displayAddress: String get() = address.substringBefore('?').substringBefore('#')
    val detail: String get() = listOfNotNull(
        protocol?.label, domain.ifBlank { null }, username.ifBlank { null }
    ).joinToString(" · ")
}

internal fun List<NetworkRecord>.withRecent(record: NetworkRecord): List<NetworkRecord> {
    val old = find { it.identity == record.identity }
    val updated = record.copy(pinned = old?.pinned ?: record.pinned,
        note = record.note.trim().ifBlank { old?.note.orEmpty() })
    if (old?.pinned == true) return map { if (it == old) updated else it }
    return (listOf(updated) + filterNot { it == old }).sortedByDescending { it.pinned }
}

internal fun List<NetworkRecord>.togglePin(record: NetworkRecord) =
    (this - record).withRecent(record.copy(pinned = !record.pinned))

internal class NetworkHistory(context: Context) {
    private val prefs = context.getSharedPreferences("network_history", Context.MODE_PRIVATE)

    fun read(): List<NetworkRecord> {
        val rows = try {
            JSONArray(prefs.getString("records", "[]") ?: "[]")
        } catch (_: JSONException) {
            return emptyList()
        }
        return buildList {
            for (index in 0 until rows.length()) {
                val row = rows.optJSONArray(index) ?: continue
                val address = row.optString(0).takeIf { it.isNotBlank() } ?: continue
                val protocol = row.optString(1)
                if (protocol.isEmpty()) {
                    add(NetworkRecord(address, pinned = row.optBoolean(5), note = row.optString(6)))
                } else {
                    val type = NetworkProtocol.entries.find { it.name == protocol } ?: continue
                    add(NetworkRecord(address, type, row.optString(2), row.optString(3),
                        row.optString(4), row.optBoolean(5), row.optString(6)))
                }
            }
        }
    }

    fun write(records: List<NetworkRecord>) {
        val rows = JSONArray()
        for (record in records) {
            rows.put(JSONArray().put(record.address).put(record.protocol?.name.orEmpty())
                .put(record.username).put(record.domain).put(record.sealedPassword).put(record.pinned).put(record.note))
        }
        prefs.edit().putString("records", rows.toString()).apply()
    }
}

internal class RecordEditError(val display: String) : Exception(display)

internal fun List<NetworkRecord>.editRecord(
    original: NetworkRecord, draft: NetworkRecord, newPassword: String?
): List<NetworkRecord> {
    require(original in this && (original.protocol == null) == (draft.protocol == null))
    val normalized = if (draft.protocol == null) {
        val url = networkHttpUrl(draft.address) ?: throw RecordEditError("请输入有效的 HTTP 或 HTTPS 链接")
        NetworkRecord(url.toString())
    } else {
        draft.copy(address = draft.address.trim(), username = draft.username.trim(),
            domain = if (draft.protocol == NetworkProtocol.SMB) draft.domain.trim() else "")
    }
    if (any { it != original && it.identity == normalized.identity }) {
        throw RecordEditError("已有相同记录，请修改后再保存")
    }
    val saved = if (normalized.protocol == null) normalized
    else if (normalized.identity == original.identity && newPassword == null) original
    else {
        val password = newPassword ?: ServerPasswords.open(original)
        makeNetworkRemote(normalized.protocol, normalized.address, normalized.username, password, normalized.domain)
        ServerPasswords.seal(normalized, password)
    }
    return map { if (it == original) saved.copy(pinned = original.pinned, note = draft.note.trim()) else it }
}
