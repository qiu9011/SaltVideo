package com.salt.video

import android.content.res.Configuration
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.math.BigInteger
import kotlin.random.Random

class TransitionPropertiesTest {
    @Test fun firstFrameOnlyWaitsForKnownOppositeOrientation() {
        for (w in listOf(0, 1, 1920)) for (h in listOf(0, 1, 1080))
            for (aspect in listOf(0f, Float.NaN, Float.POSITIVE_INFINITY, .5625f, 1f, 1.777f)) {
                val valid = w > 0 && h > 0 && aspect.isFinite() && aspect > 0
                assertEquals(valid && aspect > 1f, waitingForRotation(w, h, aspect, Configuration.ORIENTATION_PORTRAIT))
                assertEquals(valid && aspect < 1f, waitingForRotation(w, h, aspect, Configuration.ORIENTATION_LANDSCAPE))
                assertFalse(waitingForRotation(w, h, aspect, Configuration.ORIENTATION_UNDEFINED))
            }
    }

    @Test fun restoreOnlyWaitsForAnActualOrientationChange() {
        val flags = listOf(false, true)
        val orientations = listOf(Configuration.ORIENTATION_PORTRAIT, Configuration.ORIENTATION_LANDSCAPE)
        for (home in orientations) for (measured in orientations) for (windowed in flags) for (external in flags) {
            val restore = returnOrientation(home, windowed, external)
            assertEquals(!windowed && !external && measured != home, waitForHomeRotation(restore, measured, home))
        }
        for (covered in flags) for (done in flags) for (rotated in flags) for (back in flags) {
            val hidden = hideLibrary(covered, done, rotated, back)
            if (!covered || back) assertFalse(hidden)
            else if (rotated || done) assertTrue(hidden)
            else assertFalse(hidden)
        }
        for (before in flags) for (after in flags) for (started in flags)
            assertEquals(before && !after && !started, pauseOnPipChange(before, after, started))
    }

    @Test fun pickerCancellationAndDeniedAccessNeverOpenAMediaItem() {
        val random = Random(903)
        repeat(1000) {
            val authority = "provider.${random.nextInt(99999)}"
            assertTrue(validDocument("content", authority))
            for (scheme in listOf(null, "file", "http", "https", "contentx"))
                assertFalse(validDocument(scheme, authority))
            assertFalse(validDocument("content", " ".repeat(it % 40)))
            assertNull(acceptedDocument(null))
            var opened = false
            val denied = random.nextBoolean()
            val message = documentError {
                if (denied) throw SecurityException()
                opened = true
            }
            assertEquals(denied, message != null)
            assertEquals(!denied, opened)
        }
    }

    @Test fun duplicateTrackLabelsCannotCollideWithAuthoredOrdinals() {
        val rng = Random(892)
        repeat(1000) {
            val tracks = List(rng.nextInt(1, 50)) { id ->
                Track(id, if (rng.nextBoolean()) "audio" else "sub",
                    listOf("A", "A", "A · #1", "A · #2", "A · #1 · #1").random(rng), id == 0)
            }
            val labels = numberTracks(tracks)
            assertEquals(tracks.size, labels.distinctBy { it.kind to it.name }.size)
            assertEquals(tracks, labels.mapIndexed { i, t -> t.copy(name = tracks[i].name) })
            assertEquals(labels, numberTracks(labels))
        }
    }

    @Test fun doubleTapNeverWrapsAroundEitherEndpoint() {
        val random = Random(57)
        repeat(10_000) { i ->
            val duration = if (i % 2 == 0) Long.MAX_VALUE else random.nextLong(1, Long.MAX_VALUE)
            val position = when (i % 3) { 0 -> duration; 1 -> 0L; else -> random.nextLong(duration) }
            for (delta in listOf(-10_000L, 10_000L, random.nextLong())) {
                val expected = (position.toBigInteger() + delta.toBigInteger()).coerceIn(BigInteger.ZERO, duration.toBigInteger())
                assertEquals(expected.toLong(), shiftedPosition(position, duration, delta))
            }
        }
    }

    @Test fun openingNeverWaitsForNeighbours() = runBlocking {
        val random = Random(864)
        repeat(300) {
            val index = random.nextInt(4096)
            var reads = 0
            val clips = ClipPages(LongArray(4096) { it.toLong() }) { group ->
                reads++
                check(index.toLong() in group)
                group.associateWith { Clip("u$it", "$it") }
            }
            val queue = clips.queue(index) as ClipQueue
            assertEquals("u$index", queue.await(index)?.uri)
            assertEquals(1, reads)
        }
    }

    @Test fun delayedPageCannotWinAfterCancellationEvenIfProviderIgnoresIt() = runBlocking {
        val late = CompletableDeferred<Unit>()
        val first = ClipQueue(1) {
            withContext(NonCancellable) { late.await() }
            listOf(Clip("stale", "old"))
        }
        val opened = mutableListOf<String>()
        val requests = PlaybackQueue({ Now() }, this) { now, _ -> opened += now.clip!!.uri }
        requests.open(first, 0, 0)
        yield()
        requests.open(listOf(Clip("latest", "new")), 0, 0)
        late.complete(Unit)
        yield()
        assertEquals(listOf("latest"), opened)
    }
}
