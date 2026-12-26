package com.salt.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class VideoInfoValuesTest {
    @Test fun namesTracksWithoutInternalMimeTypes() {
        assertEquals("英语 · AAC · 2 声道", trackLabel("en", "en", "audio/mp4a-latm", 2, false))
        assertEquals("中文 · 内嵌字幕", trackLabel(null, "zh", "application/x-media3-cues", -1, true))
        assertEquals("音轨", trackLabel(null, "und", null, -1, false))
        val tracks = listOf(Track(0,"audio","原声",true), Track(1,"sub","原声",false), Track(2,"audio","原声",false))
        assertEquals(listOf("原声 · #1","原声","原声 · #2"), numberTracks(tracks).map { it.name })
    }

    @Test fun preciseDurationAndUnits() {
        assertEquals("00:00:00.009", infoDuration(9))
        assertEquals("26:07:01.010", infoDuration(94_021_010))
        assertEquals("1.50 MiB", infoSize(1_572_864))
        assertEquals("317.4 kb/s", infoRate(317_400))
        assertEquals("10.50 Mb/s", infoRate(10_500_000))
    }

    @Test fun averagesRequireLengthAndDuration() {
        assertNull(infoTotalRate(null, 1200))
        assertNull(infoTotalRate(-1, 1200))
        assertNull(infoTotalRate(1024, 0))
        assertEquals(8_000_000L, infoTotalRate(5_000_000_000, 5_000_000))
    }

    @Test fun languageAndNetworkFieldsDoNotExposeLocations() {
        assertNull(infoLanguage("und"))
        assertNull(infoLanguage("https://example.org/?token=example"))
        assertEquals("英语", infoLanguage("en"))
        val url = "https://user:example@example.org/demo.mp4?token=example"
        val rows = videoInfoSections(Clip(url, url), 0, "video/avc · c2.android.avc.decoder · $url",
            emptyList(), VideoInfoFile()).single().rows.toMap()
        assertEquals("网络媒体", rows["名称"])
        assertEquals("video/avc · c2.android.avc.decoder", rows["当前解码器"])
        assertFalse(rows.toString().contains("example"))
        assertFalse(rows.containsKey("总平均码率"))
    }
}
