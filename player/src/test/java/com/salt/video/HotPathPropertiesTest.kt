package com.salt.video

import kotlin.random.Random
import kotlin.system.measureNanoTime
import org.junit.Assert.*
import org.junit.Test

class HotPathPropertiesTest {
    private fun entry(i: Int) = IndexedVideo("media:a", "content://media/a/video/media/$i",
        "节目${i % 211} 第${i / 211}集 1080p.mp4", "Movies/合集${i % 97}", 60_000, i.toLong())

    @Test fun mergedIdsMatchMembershipEvenForRepeatedAndMissingIds() {
        val rng = Random(412)
        repeat(2000) {
            val old = LongArray(rng.nextInt(100)) { rng.nextLong(30) }
            val visible = LongArray(rng.nextInt(100)) { rng.nextLong(30) }
            val changes = (0..29).filter { rng.nextBoolean() }
            val result = mediaDelta(old, changes.map(::entry), visible)
            if (visible.any { it !in old && it.toInt() !in changes }) assertNull(result)
            else {
                assertEquals(old.filter { it !in visible }, checkNotNull(result).removed)
                assertEquals(changes.filter { it.toLong() in visible }.map(::entry), result.changed)
            }
        }
    }

    private fun listing(entries: List<NetworkEntry>) = entries.filter { it.directory || it.isPlayable() }
        .sortedWith(compareBy<NetworkEntry> { !it.directory }.thenBy { it.name.lowercase(java.util.Locale.ROOT) })

    @Test fun foldedDirectoryMatchesOriginalOrderIncludingTies() {
        val rng = Random(412)
        repeat(400) {
            val entries = List(rng.nextInt(200)) { i ->
                val name = listOf("a", "A", "İ", "片", "ß", "ΑΘΉΝΑ", "𐐀").random(rng) +
                    listOf(".PNG", ".mp4", ".MP4", ".srt", ".MkV", "").random(rng)
                NetworkEntry(listOf(name), rng.nextBoolean(), i.toLong())
            }
            assertEquals(listing(entries), entries.orderedEntries())
        }
    }

    // Opt-in comparison with the exact pre-change algorithms; no wall-clock pass threshold.
    @Test fun compareHotPaths() {
        if (System.getenv("SALT_BENCH") != "1") return
        val rng = Random(412)
        val stored = LongArray(50_000) { it.toLong() }
        val visible = LongArray(50_000) { it.toLong() + 1 }
        val rows = listOf(entry(50_000))
        fun oldDelta(): MediaDelta? {
            val a = stored.copyOf()
            val b = visible.copyOf()
            a.sort()
            b.sort()
            val updated = rows.associateBy { it.uri.substringAfterLast('/').toLong() }
            if (b.any { a.binarySearch(it) < 0 && it !in updated }) return null
            return MediaDelta(updated.filterKeys { b.binarySearch(it) >= 0 }.values.toList(),
                a.filter { b.binarySearch(it) < 0 })
        }
        val entries = List(10_000) { NetworkEntry(listOf("Film HD ${rng.nextInt()}.MKV"), it % 7 == 0) }
        fun compare(label: String, before: () -> Any?, after: () -> Any?) {
            val samples = List(2) { mutableListOf<Long>() }
            repeat(25) { round ->
                for (j in 0..1) {
                    val i = (round + j) % 2
                    val op = if (i == 0) before else after
                    val nanos = measureNanoTime { checkNotNull(op()) }
                    if (round >= 4) samples[i].add(nanos)
                }
            }
            println("HOT $label median ms (before,after) " + samples.map { it.sorted()[10] / 1e6 })
        }
        compare("delta50k", ::oldDelta, { mediaDelta(stored.copyOf(), rows, visible.copyOf()) })
        compare("network10k", { listing(entries) }, { entries.orderedEntries() })
    }
}
