package io.github.mazengomaa.heatblend.capture

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.text.SimpleDateFormat
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
class FileCaptureStoreTest : CaptureStoreContract() {
    private var step: (String, String) -> Unit = { _, _ -> }
    override fun open(): CaptureStore = store().also { it.onStep = { op, name -> step(op, name) } }
    override fun onStep(f: (String, String) -> Unit) { step = f }
    override fun files() = tmp.root.list()!!.associate { it.removeSuffix(".pending") to it.endsWith(".pending") }

    private val t0 = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).parse("20261109_101500")!!.time
    private fun store() = FileCaptureStore(tmp.root)
    private fun photo(s: FileCaptureStore, now: Long, raw: Boolean = true, phone: Boolean = false): String {
        val stem = s.newStem(now)
        s.savePhoto(stem, byteArrayOf(1, 2), if (raw) byteArrayOf(3) else null, "{\"stem\":\"$stem\"}", if (phone) byteArrayOf(4) else null)
        return stem
    }

    @Test fun stemsAreUniqueWithinOneSecond() {
        val s = store()
        val a = photo(s, t0)
        val b = photo(s, t0 + 400)
        val c = photo(s, t0 + 900)
        assertEquals("HeatBlend_20261109_101500", a)
        assertEquals("HeatBlend_20261109_101500_2", b)
        assertEquals("HeatBlend_20261109_101500_3", c)
    }

    @Test fun stemChecksTheStoreNotJustMemory() {
        photo(store(), t0)
        assertEquals("HeatBlend_20261109_101500_2", store().newStem(t0)) // a fresh instance sees the existing files
    }

    @Test fun aStemIsGivenOutOnceEvenBeforeItsFilesExist() {
        val s = store()
        assertEquals("HeatBlend_20261109_101500", s.newStem(t0))
        assertEquals("HeatBlend_20261109_101500_2", s.newStem(t0))
    }

    @Test fun aFailedSidecarKeepsTheVideo() {
        val s = store()
        val stem = s.newStem(t0)
        val v = s.openVideo(stem, raw = true)
        java.io.File(tmp.root, "$stem.json").mkdir() // the sidecar write fails
        val e = runCatching { v.finish("{}", keepVideo = true, keepRaw = true) }.exceptionOrNull()
        assertTrue("$e", e is SidecarException)
        assertTrue(java.io.File(tmp.root, "$stem.mp4").exists())
        assertTrue(java.io.File(tmp.root, "$stem.trv").exists())
    }

    @Test fun listIsNewestFirstWithPartners() {
        val s = store()
        val old = photo(s, t0, raw = false)
        val mid = photo(s, t0 + 5_000, phone = true)
        val newest = photo(s, t0 + 10_000)
        val items = s.list()
        assertEquals(listOf(newest, mid, old), items.map { it.stem })
        assertTrue(items[1].phonePhoto); assertTrue(items[1].hasRaw)
        assertFalse(items[2].hasRaw); assertFalse(items[2].phonePhoto)
        assertEquals("photo", items[0].kind)
        assertEquals(t0 + 5_000, items[1].time)
    }

    @Test fun failedSavePhotoLeavesNothingBehind() {
        val s = store()
        val stem = s.newStem(t0)
        java.io.File(tmp.root, "$stem.json").mkdir() // makes the sidecar write fail, after the other parts were written
        try {
            s.savePhoto(stem, byteArrayOf(1), byteArrayOf(2), "{}", byteArrayOf(3))
            org.junit.Assert.fail("expected an exception")
        } catch (e: java.io.IOException) { /* expected */ }
        assertEquals(0, tmp.root.list()!!.size) // cleanup also removed the blocker (the failed part is cleaned too)
    }

    @Test fun finishIsIdempotentAndDeleteReportsSuccess() {
        val s = store()
        val v = s.openVideo(s.newStem(t0), raw = false)
        java.io.FileOutputStream(v.fd).use { it.write(1) }
        v.finish("{}", keepVideo = true, keepRaw = true)
        v.finish("{}", keepVideo = false, keepRaw = false) // a second call must not delete the finished capture
        val item = s.list().single()
        assertTrue(s.delete(item))
        assertTrue(s.list().isEmpty())
    }

    @Test fun captureWithoutSidecarIsNotListed() {
        tmp.newFile("HeatBlend_20261109_101500.jpg")
        assertTrue(store().list().isEmpty())
    }

    @Test fun deleteRemovesAllParts() {
        val s = store()
        val stem = photo(s, t0, phone = true)
        photo(s, t0 + 5_000)
        s.delete(s.list().first { it.stem == stem })
        assertEquals(1, s.list().size)
        assertEquals(listOf<String>(), tmp.root.list()!!.filter { it.startsWith(stem) })
    }

    @Test fun videoFinishOkWritesMetaAndKeepsFiles() {
        val s = store()
        val stem = s.newStem(t0)
        val v = s.openVideo(stem, raw = true)
        java.io.FileOutputStream(v.fd).use { it.write(byteArrayOf(9, 9, 9)) }
        v.rawOut!!.write(byteArrayOf(7));
        v.finish("{}", keepVideo = true, keepRaw = true)
        val item = s.list().single()
        assertEquals("video", item.kind); assertTrue(item.hasRaw)
        assertArrayEquals(byteArrayOf(9, 9, 9), s.open(item, CapturePart.VIDEO).use { it.readBytes() })
        s.openSeekable(item, CapturePart.RAW_VIDEO).use { h ->
            assertEquals(1L, h.length())
            val b = ByteArray(1); h.seek(0); h.readFully(b, 0, 1); assertEquals(7, b[0].toInt())
        }
    }

    @Test fun videoFinishNotOkDeletesEverything() {
        val s = store()
        val stem = s.newStem(t0)
        val v = s.openVideo(stem, raw = true)
        java.io.FileOutputStream(v.fd).use { it.write(1) }
        v.finish("{}", keepVideo = false, keepRaw = false)
        assertTrue(s.list().isEmpty())
        assertEquals(0, tmp.root.list()!!.size)
    }

    @Test fun videoFinishKeepsOnlyTheWholeParts() {
        val s = store()
        val a = s.newStem(t0)
        s.openVideo(a, raw = true).also { it.rawOut!!.write(7) }.finish("{}", keepVideo = false, keepRaw = true)
        val b = s.newStem(t0 + 5_000)
        s.openVideo(b, raw = true).also { it.rawOut!!.write(7) }.finish("{}", keepVideo = true, keepRaw = false)
        val items = s.list().associateBy { it.stem }
        val rawOnly = items.getValue(a)
        assertEquals("video", rawOnly.kind) // a video whose MP4 was lost is still a video
        assertTrue(rawOnly.hasRaw); assertEquals(null, rawOnly.videoUri)
        val videoOnly = items.getValue(b)
        assertFalse(videoOnly.hasRaw); assertTrue(videoOnly.videoUri != null)
        assertFalse(java.io.File(tmp.root, "$a.mp4").exists())
        assertFalse(java.io.File(tmp.root, "$b.trv").exists())
    }

    @Test fun leftoversAreTheVideoFilesWithoutASidecar() {
        val s = store()
        val done = s.newStem(t0)
        s.openVideo(done, raw = true).finish("{}", keepVideo = true, keepRaw = true)
        // Recordings killed mid-way (the process died, so nothing is open): their files, no sidecar.
        val cut = "HeatBlend_20261109_101505"
        tmp.newFile("$cut.mp4").writeBytes(byteArrayOf(9))
        tmp.newFile("$cut.trv").writeBytes(byteArrayOf(1, 2, 3))
        val noRaw = "HeatBlend_20261109_101510"
        tmp.newFile("$noRaw.mp4").writeBytes(byteArrayOf(9))
        tmp.newFile("HeatBlend_20261109_101530.jpg") // a stray photo part is not a leftover video
        assertEquals(
            setOf(Leftover(cut, video = true, raw = true), Leftover(noRaw, video = true, raw = false)),
            s.leftovers().toSet(),
        )
        s.openLeftoverRaw(cut).use { assertEquals(3L, it.length()) }
        s.settleLeftover(cut, "{\"recovered\":true}")
        s.settleLeftover(noRaw, null)
        assertTrue(s.leftovers().isEmpty())
        assertFalse(java.io.File(tmp.root, "$cut.mp4").exists())
        assertTrue(java.io.File(tmp.root, "$cut.trv").exists())
        assertEquals(listOf(cut, done), s.list().map { it.stem })
        assertFalse(java.io.File(tmp.root, "$noRaw.mp4").exists())
    }

    @Test fun saveTextAndFreeBytesAndShareUris() {
        val s = store()
        s.saveText("graph.csv", "text/csv", "a,b\n1,2\n")
        assertEquals("a,b\n1,2\n", java.io.File(tmp.root, "graph.csv").readText())
        assertTrue(s.freeBytes() > 0)
        val stem = photo(s, t0)
        val uris = s.shareUris(s.list().single(), listOf(CapturePart.RENDERED, CapturePart.META))
        assertEquals(2, uris.size)
        assertEquals("file", uris[0].scheme)
        assertEquals(stem + ".jpg", java.io.File(uris[0].path!!).name)
    }
}
