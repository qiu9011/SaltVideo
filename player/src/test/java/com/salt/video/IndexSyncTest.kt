package com.salt.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IndexSyncTest {
    private val source = "media:external_primary"
    private val saved = MediaCheckpoint(source, "A", 41)
    private fun video(id: Long) = IndexedVideo(
        source, "content://media/external_primary/video/media/$id", "$id.mp4", "Movies", 1, 1000, 500,
    )

    @Test fun onlyReuseMatchingVolumeVersionAndGenerationWithFullAccess() {
        assertEquals(MediaRefresh.Reuse, mediaRefresh(VideoAccess.Full, saved, saved))
        assertEquals(MediaRefresh.Delta, mediaRefresh(VideoAccess.Full, saved, saved.copy(generation = 42)))
        for (current in listOf(null, saved.copy(source = "media:sd"), saved.copy(version = "B"),
            saved.copy(generation = 1))) {
            assertEquals(MediaRefresh.Full, mediaRefresh(VideoAccess.Full, saved, current))
        }
        assertEquals(MediaRefresh.Full, mediaRefresh(VideoAccess.Full, null, saved))
        for (access in listOf(VideoAccess.Selected, VideoAccess.Denied)) {
            assertEquals(MediaRefresh.Full, mediaRefresh(access, saved, saved))
            assertEquals(MediaRefresh.Full, mediaRefresh(access, saved, saved.copy(generation = 42)))
        }
    }

    @Test fun deltaMatchesTheFullComparison() {
        val random = kotlin.random.Random(41)
        var usable = 0
        repeat(4000) {
            val old = (1L..12L).filter { random.nextBoolean() }.map(::video)
            val changed = (1L..14L).filter { random.nextInt(4) == 0 }.map {
                video(it).copy(title = if (random.nextBoolean()) "$it.mp4" else "改名$it.mp4")
            }
            val visible = (1L..14L).filter { id ->
                random.nextInt(5) > 0 && (random.nextInt(12) == 0 || (old + changed).any { it.uri == video(id).uri })
            }
            // The rows as they were merged before deltas worked on IDs.
            val rows = (old + changed).associateBy(IndexedVideo::uri).values
                .filter { it.uri.substringAfterLast('/').toLong() in visible }
            val delta = mediaDelta(old.map { it.uri.substringAfterLast('/').toLong() }.shuffled(random).toLongArray(),
                changed, visible.shuffled(random).toLongArray())
            assertEquals(rows.size == visible.size, delta != null)
            if (delta != null) {
                usable++
                val expected = sourceUpdate(source, old, rows, saved)
                assertEquals(expected.changed.toSet(), delta.changed.filter { it !in old }.toSet())
                assertEquals(expected.removed.toSet(), delta.removed.map { video(it).uri }.toSet())
            }
        }
        assertTrue(usable > 1000)
    }

    @Test fun mergesRenamedAndNewFilesWhileReconcilingDeletionAndTrash() {
        val renamed = video(1).copy(title = "new.mp4", folder = "New")
        val added = video(Long.MAX_VALUE)
        val delta = checkNotNull(mediaDelta(longArrayOf(3, 1, 2), listOf(renamed, added, video(4)),
            longArrayOf(Long.MAX_VALUE, 3, 1)))
        assertEquals(listOf(renamed, added), delta.changed)
        assertEquals(listOf(2L), delta.removed)
        val update = sourceUpdate(source, listOf(video(1), video(2), video(3)), listOf(video(3), added, renamed), saved)
        assertEquals(listOf(added, renamed), update.changed)
        assertEquals(listOf(video(2).uri), update.removed)
        assertEquals(saved, update.checkpoint)
    }

    @Test fun unreportedVisibleIdsAndInvalidCacheRequireFullRead() {
        assertNull(mediaDelta(longArrayOf(1), emptyList(), longArrayOf(1, 2)))
        assertNull(mediaDelta(longArrayOf(1, -1), emptyList(), longArrayOf(1)))
        assertNull(mediaDelta(longArrayOf(), listOf(video(1).copy(uri = "bad")), longArrayOf()))
        assertEquals(listOf(1L), mediaDelta(longArrayOf(1), emptyList(), longArrayOf())?.removed)
    }

    @Test fun sizeOnlyChangesPersistAndReorderingDoesNotWrite() {
        val old = listOf(video(1), video(2))
        val resized = video(1).copy(bytes = 5_000_000_000L)
        val update = sourceUpdate(source, old, listOf(video(2), resized), saved)
        assertEquals(listOf(resized), update.changed)
        assertEquals(resized.bytes, update.changed.single().clip().bytes)
        assertEquals(SourceUpdate(source, emptyList(), emptyList(), saved),
            sourceUpdate(source, old, old.reversed(), saved))
    }
}
