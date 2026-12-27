package com.salt.video

data class DecoderKey(
    val device: String, val codec: String, val profile: String, val bits: Int,
    val width: Int, val height: Int, val fps: Double
)

// Process-local: an OS or codec update cannot reuse a result across restarts.
// A failed capability query is unknown, never a permanent negative.
class DecoderCache(private val capacity: Int = 96) {
    init { require(capacity > 0) }
    private val entries = LinkedHashMap<DecoderKey, Boolean>(capacity, .75f, true)
    @Synchronized fun supports(key: DecoderKey, probe: () -> Boolean?): Boolean? {
        entries[key]?.let { return it }
        val result = probe() ?: return null
        entries[key] = result
        if (entries.size > capacity) entries.remove(entries.keys.first())
        return result
    }
    @Synchronized fun invalidate(key: DecoderKey) { entries.remove(key) }
}

// What one hardware decoder declares for a stream. Null means the vendor said nothing.
data class DecoderOffer(
    val name: String, val profile: Boolean?, val size: Boolean?, val rate: Boolean?,
    val points: Boolean? = null, val level: Boolean? = null, val hdrProfile: Boolean? = null
)

data class HardwareSupport(val usable: Boolean?, val decoder: String? = null, val hdrProfile: Boolean? = null)

// A missing profile or an impossible size rules a decoder out. Rate, level and performance
// points are often conservative, and a CPU would be slower still, so they only leave doubt.
fun hardwareSupport(offers: List<DecoderOffer>): HardwareSupport {
    val possible = offers.filter { it.profile != false && it.size != false }
    val certain = possible.firstOrNull {
        it.profile == true && it.size == true && it.level != false &&
            (it.points == true || it.points == null && it.rate == true)
    }
    val best = certain ?: possible.firstOrNull() ?: return HardwareSupport(false)
    return HardwareSupport(if (certain != null) true else null, best.name, best.hdrProfile)
}

// Remembers real playback failures. One accident never disables a decoder that declares
// support, and every verdict expires so a busy codec or a hot phone is not held against it.
class DecoderFailures(private val ttl: Long = 30 * 60_000L, private val capacity: Int = 32) {
    private class Entry(val count: Int, val at: Long)
    private val entries = LinkedHashMap<DecoderKey, Entry>()
    @Synchronized fun record(key: DecoderKey, now: Long) {
        val previous = entries.remove(key)?.takeIf { now - it.at < ttl }
        entries[key] = Entry((previous?.count ?: 0) + 1, now)
        if (entries.size > capacity) entries.remove(entries.keys.first())
    }
    @Synchronized fun blocks(key: DecoderKey, declared: Boolean?, now: Long): Boolean {
        val entry = entries[key] ?: return false
        if (now - entry.at >= ttl) {
            entries.remove(key)
            return false
        }
        return entry.count >= if (declared == true) 2 else 1
    }
    @Synchronized fun clear(key: DecoderKey) { entries.remove(key) }
}

fun streamDepth(profile: String?, pixelFormat: String?): Int {
    val format = pixelFormat.orEmpty().lowercase()
    if (format.startsWith("p010")) return 10
    if (format.startsWith("p012")) return 12
    Regex("""(?:p|gray)(10|12|14|16)(?:le|be)?$""").find(format)?.let { return it.groupValues[1].toInt() }
    if (format in setOf("yuv420p","yuv422p","yuv444p","nv12","nv21")) return 8
    val name = profile.orEmpty().lowercase().replace(" ", "")
    return when {
        "12" in name -> 12
        "10" in name -> 10
        else -> 0
    }
}
