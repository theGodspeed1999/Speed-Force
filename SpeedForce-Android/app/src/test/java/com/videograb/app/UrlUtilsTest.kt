package com.videograb.app

import com.videograb.app.util.StreamKind
import com.videograb.app.util.UrlUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlUtilsTest {

    @Test fun addressBarInput() {
        assertEquals("https://example.com", UrlUtils.toUrlOrSearch("example.com"))
        assertEquals("https://example.com/a/b?x=1", UrlUtils.toUrlOrSearch("  example.com/a/b?x=1 "))
        assertEquals("http://site.org/v", UrlUtils.toUrlOrSearch("http://site.org/v"))
        assertEquals("https://duckduckgo.com/?q=big+buck+bunny", UrlUtils.toUrlOrSearch("big buck bunny"))
        assertEquals("https://duckduckgo.com/?q=hello", UrlUtils.toUrlOrSearch("hello"))
        assertEquals("", UrlUtils.toUrlOrSearch("   "))
    }

    @Test fun extractSharedLink() {
        assertEquals("https://site.com/watch?v=1", UrlUtils.extractUrl("Look at this! https://site.com/watch?v=1"))
        assertEquals("https://a.b/c", UrlUtils.extractUrl("https://a.b/c."))
        assertNull(UrlUtils.extractUrl("no link here"))
        assertNull(UrlUtils.extractUrl(null))
    }

    @Test fun hostAndOrigin() {
        assertEquals("example.com", UrlUtils.host("https://www.Example.com/path"))
        assertEquals("cdn.x.net", UrlUtils.host("https://cdn.x.net:8443/a.m3u8?t=1"))
        assertEquals("https://cdn.x.net:8443", UrlUtils.origin("https://cdn.x.net:8443/a.m3u8"))
        assertEquals("https://x.com", UrlUtils.origin("https://x.com/page"))
    }

    @Test fun adHostMatching() {
        val list = setOf("exoclick.com", "doubleclick.net")
        assertTrue(UrlUtils.isBlockedHost("exoclick.com", list))
        assertTrue(UrlUtils.isBlockedHost("syndication.exoclick.com", list))
        assertTrue(UrlUtils.isBlockedHost("a.b.doubleclick.net", list))
        assertFalse(UrlUtils.isBlockedHost("notexoclick.com", list))
        assertFalse(UrlUtils.isBlockedHost("example.com", list))
        assertFalse(UrlUtils.isBlockedHost(null, list))
    }

    @Test fun streamClassification() {
        assertEquals(StreamKind.HLS, UrlUtils.classifyStream("https://cdn.site/hls/master.m3u8?token=abc"))
        assertEquals(StreamKind.DASH, UrlUtils.classifyStream("https://cdn.site/manifest.mpd"))
        assertEquals(StreamKind.MP4, UrlUtils.classifyStream("https://cdn.site/video_720.mp4?e=1#t=5"))
        assertEquals(StreamKind.WEBM, UrlUtils.classifyStream("http://x/y.webm"))
        assertNull(UrlUtils.classifyStream("https://cdn.site/seg-001.ts"))
        assertNull(UrlUtils.classifyStream("https://cdn.site/chunk.m4s"))
        assertNull(UrlUtils.classifyStream("https://site/page.html?file=a.mp4"))
        assertNull(UrlUtils.classifyStream("blob:https://site/123"))
    }

    @Test fun dedupeAndShortName() {
        assertEquals(
            UrlUtils.dedupeKey("https://cdn/x/master.m3u8?t=1"),
            UrlUtils.dedupeKey("https://CDN/x/master.m3u8?t=2"),
        )
        assertEquals("cdn.site/…/master.m3u8", UrlUtils.shortName("https://cdn.site/a/b/master.m3u8?t=1"))
    }

    @Test fun cookieFile() {
        val txt = UrlUtils.netscapeCookies("site.com", "a=1; session=xyz=2 ; bad; =x")
        val lines = txt.trim().lines()
        assertEquals(2, lines.size)
        assertEquals(".site.com\tTRUE\t/\tFALSE\t2147483647\ta\t1", lines[0])
        assertEquals(".site.com\tTRUE\t/\tFALSE\t2147483647\tsession\txyz=2", lines[1])
        assertEquals("", UrlUtils.netscapeCookies("site.com", null))
    }

    @Test fun sniffMediaContainersAndRejectUnsafeFiles() {
        // Valid containers (e.g. saved with a .php URL)
        val mp4 = byteArrayOf(0, 0, 0, 0x20, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte())
        assertEquals("mp4", UrlUtils.sniffMediaExtension(mp4))
        val mkv = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x9F.toByte(), 0, 0, 0)
        assertEquals("mkv", UrlUtils.sniffMediaExtension(mkv))
        val flv = byteArrayOf('F'.code.toByte(), 'L'.code.toByte(), 'V'.code.toByte(), 1, 5, 0, 0, 0)
        assertEquals("flv", UrlUtils.sniffMediaExtension(flv))
        val ts = ByteArray(200).apply { this[0] = 0x47; this[188] = 0x47 }
        assertEquals("ts", UrlUtils.sniffMediaExtension(ts))

        // Unsafe / HTML / APK / EXE / PHP must be rejected
        assertNull(UrlUtils.sniffMediaExtension("<!DOCTYPE html><html></html>".toByteArray()))
        assertNull(UrlUtils.sniffMediaExtension("<?php echo 1; ?>".toByteArray()))
        assertNull(UrlUtils.sniffMediaExtension(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0, 0, 0))) // PK/APK
        assertNull(UrlUtils.sniffMediaExtension(byteArrayOf(0x4D, 0x5A, 0x90.toByte(), 0, 3, 0, 0, 0))) // MZ/EXE
    }

    @Test fun downloadItemKeepsRecoverPageUrl() {
        val item = com.videograb.app.download.DownloadItem(
            id = "1", url = "https://cdn.example.com/master.m3u8?ttl=123",
            title = "Video", format = "b", formatLabel = "720p", audioOnly = false,
            pageUrl = "https://www.example.com/view_video.php?viewkey=abc",
        )
        val roundTrip = com.videograb.app.download.DownloadItem.fromJson(item.toJson())
        assertEquals("https://www.example.com/view_video.php?viewkey=abc", roundTrip.pageUrl)
        assertEquals("https://www.example.com/view_video.php?viewkey=abc", roundTrip.recoverUrl)
    }

    @Test fun playerOwnFilesAreNotTheFilm() {
        assertTrue(UrlUtils.isPlayerAsset("https://cdn.fluidplayer.com/v3/current/static/blank.mp4"))
        assertTrue(UrlUtils.isPlayerAsset("https://player.example.com/assets/blank.mp4?v=2"))
        assertFalse(UrlUtils.isPlayerAsset("https://st2.example.com/videos/Some-Title-1080p.mp4"))
        assertFalse(UrlUtils.isPlayerAsset("https://cdn.example.com/blank-space-trailer.mp4"))
    }
}
