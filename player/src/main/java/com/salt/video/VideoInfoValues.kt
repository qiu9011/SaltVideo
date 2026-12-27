package com.salt.video

import java.util.Locale

internal fun infoDuration(ms: Long): String =
    String.format(Locale.ROOT, "%02d:%02d:%02d.%03d", ms / 3600000, ms / 60000 % 60, ms / 1000 % 60, ms % 1000)

internal fun infoSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    var size = bytes.toDouble()
    for (unit in listOf("KiB", "MiB", "GiB", "TiB")) {
        size /= 1024
        if (size < 1024 || unit == "TiB") return String.format(Locale.ROOT, "%.2f %s", size, unit)
    }
    return "$bytes B"
}

internal fun infoRate(bps: Long): String = when {
    bps >= 1_000_000 -> String.format(Locale.ROOT, "%.2f Mb/s", bps / 1_000_000.0)
    bps >= 1000 -> String.format(Locale.ROOT, "%.1f kb/s", bps / 1000.0)
    else -> "$bps b/s"
}

internal fun infoTotalRate(bytes: Long?, duration: Long): Long? =
    bytes?.takeIf { it > 0 && duration > 0 }?.let { (it * 8000.0 / duration).toLong() }

internal fun trackLabel(label: String?, language: String?, mime: String?, channels: Int, subtitle: Boolean): String {
    val title = label?.trim()?.takeUnless { it.isEmpty() || it.equals(language, true) }
    val codec = codecName(mime)?.substringBefore(" (")?.substringBefore(" / ")
    return listOfNotNull(title, infoLanguage(language), codec,
        channels.takeIf { !subtitle && it > 0 }?.let { "$it 声道" })
        .distinct().joinToString(" · ").ifBlank { if (subtitle) "内嵌字幕" else "音轨" }
}

internal fun numberTracks(tracks: List<Track>): List<Track> {
    val totals = tracks.groupingBy { it.kind to it.name }.eachCount()
    val used = totals.keys.toMutableSet()
    val seen = mutableMapOf<Pair<String, String>, Int>()
    return tracks.map { track ->
        val key = track.kind to track.name
        if (totals.getValue(key) == 1) track else {
            var ordinal = seen.getOrDefault(key, 0)
            var label: String
            do { label = "${track.name} · #${++ordinal}" } while (!used.add(track.kind to label))
            seen[key] = ordinal
            track.copy(name = label)
        }
    }
}

internal fun infoLanguage(tag: String?): String? {
    if (tag.isNullOrBlank() || tag == "und" || !tag.matches(Regex("[a-zA-Z]{2,3}(-[a-zA-Z0-9]{2,8})*"))) return null
    return Locale.forLanguageTag(tag).getDisplayName(Locale.SIMPLIFIED_CHINESE).ifBlank { tag }
}
