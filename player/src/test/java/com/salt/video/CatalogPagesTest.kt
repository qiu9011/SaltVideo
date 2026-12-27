package com.salt.video

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class CatalogPagesTest {
    @Test fun unknownSizesStayLastEvenForMaximumLong() {
        for (ascending in listOf(true, false)) {
            assertTrue(compareMediaValue(0, Long.MAX_VALUE, ascending) > 0)
            assertTrue(compareMediaValue(Long.MAX_VALUE, -1, ascending) < 0)
            assertEquals(0, compareMediaValue(0, -1, ascending))
        }
    }

    private fun row(id: Long) = Clip("u$id", "视频$id")

    @Test fun lazyReadsAreBoundedStableAndCoalesced() = runBlocking {
        val ids = LongArray(10_007) { 20_000L - it }
        var calls = 0
        val pages = ClipPages(ids) { keys ->
            assertTrue(keys.size <= 64)
            calls++
            yield()
            keys.reversed().associateWith(::row)
        }
        assertEquals(0, calls)
        assertEquals(ids.take(30).map(::row), (0..29).map { async { pages.item(it) } }.awaitAll())
        assertEquals(1, calls)
        for (index in ids.indices step 64) assertEquals(row(ids[index]), pages.item(index))
        assertTrue(pages.cachedPages <= 6)
        assertEquals(row(ids.last()), pages.item(ids.lastIndex))
        assertEquals(ids.size, ids.indices.map(pages::key).toSet().size)
    }

    @Test fun missingRowsCannotShiftClickedItem() = runBlocking {
        val pages = ClipPages(longArrayOf(1, 2, 3), listOf(Clip("old", "历史"))) {
            assertArrayEquals(longArrayOf(1, 2, 3), it)
            mapOf(3L to row(3), 1L to row(1))
        }
        assertEquals(4, pages.size)
        assertNull(pages.item(1))
        assertEquals(row(3), pages.item(2))
        assertEquals("old", pages.item(3)?.uri)
        val queue = pages.queue(2)
        assertEquals(listOf("u1", "", "u3", "old"), queue.map(Clip::uri))
    }

    @Test fun extraClipsAcrossPageBoundariesKeepTheirPlace() = runBlocking {
        for (rows in listOf(0, 1, 63, 64, 65, 130)) for (count in listOf(0, 1, 64, 90)) {
            val extras = List(count) { Clip("extra$it", "历史$it") }
            val pages = ClipPages(LongArray(rows) { it + 1L }, extras) { ids -> ids.toList().associateWith(::row) }
            val expected = List(rows) { row(it + 1L) } + extras
            assertEquals(expected, expected.indices.map { pages.item(it) })
            if (expected.isEmpty()) assertTrue(pages.isEmpty())
            else assertEquals(expected.last(), pages.queue(expected.lastIndex).last())
        }
    }

    @Test fun queueReadsOnlyWhatIsNearAndNeverSubstitutesAnItem() = runBlocking {
        val reads = mutableListOf<Int>()
        val removed = 40_001L
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        var broken = false
        val queue = ClipQueue(50_000, scope) { page ->
            reads.add(page)
            if (broken) error("database")
            List(minOf(64, 50_000 - page * 64)) { i -> (page * 64L + i).takeIf { it != removed }?.let(::row) }
        }
        queue.load(20_000)
        assertEquals(listOf(311, 312, 313), reads)
        assertEquals(50_000, queue.size)
        // Both neighbours of every item near the start are there without another read.
        for (i in 19_968 - 64..20_031 + 64) assertEquals("u$i", queue[i].uri)
        // Far away: a placeholder that cannot be opened, then the right item.
        val seen = queue[40_000]
        assertEquals("", seen.uri)
        while (queue[40_000].uri.isEmpty()) yield()
        assertEquals("u40000", queue[40_000].uri)
        assertEquals("", queue[removed.toInt()].uri)
        assertNotEquals(seen.title, queue[removed.toInt()].title)
        assertEquals("u40002", queue[40_002].uri)
        // Auto-advance through several pages always finds the next item in memory.
        for (i in 20_000..20_400) { assertEquals("u$i", queue[i].uri); repeat(5) { yield() } }
        // Failed reads are tried again and do not hide pages that were read.
        broken = true
        assertEquals("", queue[0].uri)
        repeat(20) { yield() }
        broken = false
        assertEquals("", queue[0].uri)
        repeat(20) { yield() }
        assertEquals("u0", queue[0].uri)
        assertEquals("u0", runBlocking { queue.await(0) }?.uri)
        assertNull(runBlocking { queue.await(removed.toInt()) })
        assertEquals("u40002", runBlocking { queue.await(40_002) }?.uri)
        assertEquals("u20000", queue[20_000].uri)
        assertThrows(IndexOutOfBoundsException::class.java) { queue[50_000] }
        assertNull(queue.getOrNull(-1))
        // Comparing player states must not read the list.
        val before = reads.size
        val now = Now(queue, 20_000)
        assertEquals(now, now.copy(queue = queue))
        assertNotEquals(now, now.copy(queue = List(3) { row(1) }))
        assertNotEquals(Now(), now)
        now.hashCode(); now.toString()
        repeat(5) { yield() }
        assertEquals(before, reads.size)
        scope.coroutineContext[Job]!!.cancel()
    }
}
