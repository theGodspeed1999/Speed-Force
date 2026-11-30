package com.videograb.app

import com.videograb.app.download.MergePlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MergePlanTest {
    private val wide = """
  Duration: 00:01:02.50, start: 0.000000, bitrate: 509 kb/s
  Stream #0:0[0x1](und): Video: h264 (High) (avc1 / 0x31637661), yuv420p(progressive), 640x360 [SAR 1:1 DAR 16:9], 509 kb/s, 30 fps
  Stream #0:1[0x2](und): Audio: aac (LC) (mp4a / 0x6134706D), 44100 Hz, mono, fltp, 62 kb/s
"""
    private val tallSilent = """
  Duration: 00:00:03.00, start: 0.000000
  Stream #0:0[0x1](und): Video: h264 (High) (avc1 / 0x31637661), yuv420p, 360x640, 25 fps
"""

    @Test
    fun readsSizeSoundAndLength() {
        val c = MergePlan.info(wide)
        assertEquals(640, c.width)
        assertEquals(360, c.height)
        assertEquals(62.5, c.seconds, 0.001)
        assertEquals("aac 44100 mono", c.audio)
    }

    @Test
    fun onlyAlikeClipsAreCopied() {
        val a = MergePlan.info(wide)
        assertTrue(MergePlan.alike(listOf(a, a)))
        assertFalse(MergePlan.alike(listOf(a, MergePlan.info(tallSilent))))
    }

    @Test
    fun sameSizeButOtherTimingIsNotCopied() {
        val a = MergePlan.info(wide)
        val slower = MergePlan.info(wide.replace("509 kb/s, 30 fps", "509 kb/s, 24 fps, 24 tbr, 12288 tbn"))
        assertFalse(MergePlan.alike(listOf(a, slower)))
        // the bit rate alone differs between alike episodes and must not force a conversion
        assertTrue(MergePlan.alike(listOf(a, MergePlan.info(wide.replace("509 kb/s", "731 kb/s")))))
    }

    @Test
    fun differentClipsAreFittedToTheFirstAndSilenceFillsIn() {
        val f = MergePlan.filter(listOf(MergePlan.info(wide), MergePlan.info(tallSilent)))!!
        assertTrue(f.contains("[1:v:0]scale=640:360"))
        assertTrue(f.contains("atrim=duration=3.0[a1]"))
        assertFalse(f.contains("[1:a:0]"))
        assertTrue(f.endsWith("[v0][a0][v1][a1]concat=n=2:v=1:a=1[v][a]"))
        assertNull(MergePlan.filter(listOf(MergePlan.info(""))))
    }
}
