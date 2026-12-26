package com.salt.video

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sign
import kotlin.random.Random
import kotlin.system.measureNanoTime

class RegressionPropertiesTest {
    private val random = Random(20261226)

    @Test fun seekAndResumeRespectEndpointsEvenForLongTimelines() {
        val durations = listOf(1L, 999L, 16_777_217L, Long.MAX_VALUE) +
            List(4000) { random.nextLong(1, Long.MAX_VALUE) }
        for (d in durations) {
            val start = random.nextLong()
            assertEquals(0L, timelinePosition(0f, d))
            assertEquals(d, timelinePosition(1f, d))
            assertEquals(0L, storedPosition(start, d, true))
            assertEquals(start.coerceIn(0, d), storedPosition(start, d, false))
            val f = Float.fromBits(random.nextInt())
            assertTrue(scrubPosition(start, d, f) in 0..d)
            assertTrue(timelinePosition(f, d) in 0..d)
            assertEquals(start.coerceIn(0, d), scrubPosition(start, d, 0f))
        }
        assertEquals(Long.MAX_VALUE, scrubPosition(Long.MAX_VALUE, Long.MAX_VALUE, 1f))
    }

    @Test fun lifecycleOrientationAndThemePrecedence() {
        val bool = listOf(false, true)
        for (changing in bool) for (pip in bool) for (bg in bool)
            assertEquals(!(changing || pip || bg), pauseOnStop(changing,pip,bg))
        for (system in bool) {
            assertTrue(darkAppearance("dark",system))
            assertFalse(darkAppearance("light",system))
            assertEquals(system,darkAppearance("system",system))
        }
        for (pinned in listOf(null,0,1,14)) for (manual in listOf(null,6,7)) {
            repeat(100) {
                val auto = if (random.nextBoolean()) null else random.nextInt(6,8)
                val loading = random.nextBoolean()
                val actual = orientationTarget(pinned,manual,auto,-1,loading)
                assertEquals(listOfNotNull(pinned,manual,auto,if (loading) null else -1).firstOrNull(),actual)
            }
        }
        assertNull(acceptedDocument(null))
    }

    @Test fun renameAndMoveKeepTheExtensionAndRejectPathEscapes() {
        for (ext in listOf("mp4","MKV","webm","3gp")) repeat(300) {
            val original = "原片.$ext"
            val name = "新片${random.nextInt(1000)}"
            assertEquals("$name.$ext",renamedVideo(original,name))
            assertEquals("$name.$ext",renamedVideo(original,"$name.${ext.uppercase()}"))
            assertNull(renamedVideo(original,"原片"))
            assertEquals("Movies/$name",destinationFolder("Movies/$name/"))
            for (invalid in listOf("",".","..",".hidden","a:b","a\\b","a\nb","a*","片".repeat(90))) {
                assertNull(renamedVideo(original,invalid))
                assertNull(destinationFolder("Movies/$invalid/$name"))
            }
        }
        assertNull(destinationFolder("/Movies/旅行"))
        assertNull(destinationFolder("Android/data/other"))
        assertNull(renamedVideo("movie.mp4","../movie"))
    }

    @Test fun deletionScopeRequiresAnEntireMediaVideoUri() {
        repeat(2000) {
            val id = random.nextLong(1,Long.MAX_VALUE)
            val valid = "content://media/external_primary/video/media/$id"
            assertTrue(isMediaVideo(valid))
            for (wrong in listOf("x$valid","$valid/extra","$valid?other=$id",
                valid.replace("/video/","/images/"),valid.replace("content:", "file:")))
                assertFalse(isMediaVideo(wrong))
        }
    }

    @Test fun rollingCaptionsAreAttenuatedWithoutFreezingTheScene() {
        for (w in listOf(1, 16, 64, 96)) for (h in listOf(1, 36, 54, 96)) {
            val history = IntArray(w*h)
            val frame = IntArray(w*h) { 0xff000000.toInt() }
            smoothGlass(frame,history,w,h,true)
            if (h >= 36) {
                for (i in frame.lastIndex downTo frame.size - w) frame[i] = -1
                smoothGlass(frame,history,w,h,false)
                assertTrue((history.last() and 255) <= 5)
            }
            frame.fill(-1)
            repeat(12) {
                val previous = history.last() and 255
                smoothGlass(frame,history,w,h,false)
                assertTrue((history.last() and 255) >= previous)
            }
            assertTrue((history.last() and 255) >= 250)
        }
    }

    @Test fun manualAndAutomaticBrightnessStayBounded() {
        var previous = 0f
        repeat(10001) {
            val f = it / 10000f
            val live = windowLevel(f)
            assertTrue(live >= previous && live in .01f..1f)
            previous = live
            val raw = random.nextInt(-100,18000)
            assertEquals(live,initialWindowLevel(f,raw,false),0f)
            val manual = initialWindowLevel(f,raw,true)
            assertTrue(manual in .01f..1f)
            assertEquals(live,manual,.08001f)
        }
    }

    @Test fun everySortIsDeterministicAndPreservesEveryUri() {
        repeat(30) {
            val clips = List(60) { i ->
                Clip("u$i", listOf("第", "A", "a", "０", "!", "片").random(random) +
                    random.nextInt(10) + ".mp4", "目录${i%7}", random.nextLong(5), random.nextLong(3), random.nextLong(10))
            }
            val cmp = NaturalVideoOrder()
            repeat(200) {
                val a = clips.random(random)
                val b = clips.random(random)
                val c = clips.random(random)
                assertEquals(cmp.compare(a,b).sign, -cmp.compare(b,a).sign)
                if (cmp.compare(a,b) <= 0 && cmp.compare(b,c) <= 0) assertTrue(cmp.compare(a,c) <= 0)
            }
            for (order in videoOrders) {
                val sorted = clips.sortedForHome(order)
                assertEquals(clips.toSet(), sorted.toSet())
                assertEquals(sorted, clips.shuffled(random).sortedForHome(order))
                assertEquals(sorted, sorted.sortedForHome(order))
            }
            for (order in folderOrders) {
                val folders = clips.foldersBy(order)
                assertEquals(clips.size,folders.sumOf { it.second })
                assertEquals(folders,clips.shuffled(random).foldersBy(order))
            }
        }
    }

    @Test fun rangesVersionsAndTruncatedContainers() {
        repeat(3000) {
            val n = random.nextLong(1,Long.MAX_VALUE)
            val start = random.nextLong(n)
            assertEquals(start until n, networkByteRange("bytes=$start-",n))
            assertNull(networkByteRange("bytes=$n-",n))
            val patch = random.nextInt(10000)
            assertEquals(1, compareRelease("v1.0.${patch+1}", "1.0.$patch-dev"))
            assertEquals(-1, compareRelease("v1.0.$patch", "1.0.${patch+1}"))
            val data = random.nextBytes(random.nextInt(128))
            Mp4Info(data.size.toLong()) { offset, dest, count ->
                assertTrue(offset >= 0 && offset + count <= data.size)
                data.copyInto(dest,0,offset.toInt(),offset.toInt()+count)
                count
            }.tracks()
        }
        assertNull(compareRelease("not-a-release","0.3.0-dev"))
    }

    @Test fun catalogLookupMatchesScanOnUniqueUris() {
        val clips = List(10000) { Clip("content://media/external/video/media/$it","片段$it") }
        val index = indexClips(clips)
        val requests = List(1200) { "content://media/external/video/media/${random.nextInt(11000)}" }
        val expected = requests.map { uri -> clips.firstOrNull { it.uri == uri } }
        assertEquals(expected,requests.map(index::get))
        if (System.getenv("SALT_BENCH") == "1") {
            repeat(7) {
                val old = measureNanoTime { assertEquals(expected, requests.map { uri -> clips.firstOrNull { it.uri == uri } }) }
                val new = measureNanoTime { assertEquals(expected, requests.map(index::get)) }
                println("Lookup 1200, ns: old=$old new=$new")
            }
        }
    }

    @Test fun generatedSeriesSortMatchesPriorEpisodeOrdering() {
        val clips = List(5000) { i ->
            Clip("u$i","节目${i % 21} 第${i / 21}集.mp4","合集${i%5}")
        }.shuffled(random)
        val expected = clips.sortedWith(OriginalVideoOrder())
        assertEquals(expected, clips.sortedWith(NaturalVideoOrder()))
        val iterations = if (System.getenv("SALT_BENCH") == "1") 9 else 1
        fun time(order: Comparator<Clip>): Long {
            val result: List<Clip>
            val elapsed = measureNanoTime { result = clips.sortedWith(order) }
            assertEquals(expected,result)
            return elapsed
        }
        val old = mutableListOf<Long>()
        val new = mutableListOf<Long>()
        repeat(iterations) {
            if (it % 2 == 0) old.add(time(OriginalVideoOrder()))
            new.add(time(NaturalVideoOrder()))
            if (it % 2 != 0) old.add(time(OriginalVideoOrder()))
        }
        println("Sort 5000, ns: old=$old new=$new")
    }
}
