package com.salt.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryTest {
    @Test
    fun sortsChineseTitlesAndEpisodeNumbers() {
        val titles = listOf("视频12.mp4", "阿姨3.mkv", "视频2.mp4", "阿姨1.mkv", "视频1.mp4")
        val sorted = titles.map { Clip("content://library/$it", it) }
            .sortedWith(NaturalVideoOrder()).map(Clip::title)
        assertEquals(listOf("阿姨1.mkv", "阿姨3.mkv", "视频1.mp4", "视频2.mp4", "视频12.mp4"), sorted)
    }

    @Test
    fun comparesNumericRunsLargerThanLong() {
        val short = Clip("content://library/1", "第99999999999999999999集")
        val long = Clip("content://library/2", "第100000000000000000000集")
        assertEquals(listOf(short, long), listOf(long, short).sortedWith(NaturalVideoOrder()))
    }

    @Test
    fun keepsStableOrderForIdenticalNames() {
        val first = Clip("content://library/1", "视频.mp4", "文件夹2")
        val second = Clip("content://library/2", "视频.mp4", "文件夹10")
        val third = Clip("content://library/3", "视频.mp4", "文件夹10")
        assertEquals(listOf(first, second, third), listOf(third, second, first).sortedWith(NaturalVideoOrder()))
    }

    @Test
    fun detectsVideosFromMimeTypeOrGenericDocumentNames() {
        assertTrue(isVideoDocument("video/mp4", "video"))
        assertTrue(isVideoDocument("application/x-matroska", "video"))
        assertTrue(isVideoDocument("application/octet-stream", "片段.MKV"))
        assertTrue(isVideoDocument(null, "片段.mov"))
        assertFalse(isVideoDocument("image/png", "片段.mp4"))
        assertFalse(isVideoDocument(null, "mp4"))
        assertFalse(isVideoDocument("application/octet-stream", "片段.txt"))
    }

    @Test
    fun normalizesBreakpointsAndResetsCompletedVideos() {
        assertEquals(0L, storedPosition(40_000, 40_000, completed = true))
        assertEquals(0L, storedPosition(-5, 40_000, completed = false))
        assertEquals(40_000L, storedPosition(50_000, 40_000, completed = false))
        assertEquals(20_000L, storedPosition(20_000, 0, completed = false))
    }
}
