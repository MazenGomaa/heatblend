package io.github.mazengomaa.heatblend.capture

import android.content.Intent
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ShareTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun item(vararg parts: CapturePart) =
        CaptureItem("HeatBlend_20261110_120000", "photo", 0L, parts.associateWith { Uri.parse("content://m/${it.name}") })

    @Test fun optionsFollowTheParts() {
        val both = listOf(ShareSet.Pictures, ShareSet.Everything)
        assertEquals(both, shareOptions(listOf(rawPhoto)).map { it.set })
        assertEquals(both, shareOptions(listOf(rawVideo)).map { it.set })
    }

    @Test fun everythingOfAPhotoHasEveryPart() {
        val it = item(CapturePart.RENDERED, CapturePart.RAW, CapturePart.PHONE, CapturePart.REF, CapturePart.META)
        assertEquals(
            listOf(it to listOf(CapturePart.RENDERED, CapturePart.RAW, CapturePart.REF, CapturePart.PHONE, CapturePart.META)),
            shareFiles(listOf(it), ShareSet.Everything),
        )
        assertEquals(listOf(it to listOf(CapturePart.RENDERED)), shareFiles(listOf(it), ShareSet.Pictures))
    }

    @Test fun oneFileSendsMoreSendMultipleWithReadGrants() {
        val one = sendIntent(listOf(Uri.parse("content://m/a")), listOf("image/jpeg"))
        assertEquals(Intent.ACTION_SEND, one.action)
        assertEquals("image/jpeg", one.type)
        assertTrue(one.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(1, one.clipData!!.itemCount)

        val many = sendIntent(listOf(Uri.parse("content://m/a"), Uri.parse("content://m/b")), listOf("image/jpeg", "application/json"))
        assertEquals(Intent.ACTION_SEND_MULTIPLE, many.action)
        assertEquals("*/*", many.type)
        @Suppress("DEPRECATION") val streams = many.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
        assertEquals(2, streams!!.size)
        assertEquals(2, many.clipData!!.itemCount)
        assertEquals("image/*", sendIntent(listOf(Uri.parse("content://a"), Uri.parse("content://b")), listOf("image/jpeg", "image/png")).type)
    }

    private fun video(vararg parts: CapturePart) = item(*parts).copy(kind = "video")
    private val rawPhoto = item(CapturePart.RENDERED, CapturePart.RAW, CapturePart.META)
    private val plainPhoto = item(CapturePart.RENDERED, CapturePart.META)
    private val rawVideo = video(CapturePart.VIDEO, CapturePart.RAW_VIDEO, CapturePart.META)
    private val rawOnlyVideo = video(CapturePart.RAW_VIDEO, CapturePart.META)
    private val damaged = item(CapturePart.META, CapturePart.PHONE)
    private fun texts(vararg items: CaptureItem) = shareOptions(items.toList()).map { Triple(it.set, it.title, it.detail) }
    private val pictures = "Pictures and videos"
    private val everything = "Everything, with raw data"

    @Test fun optionsForAMixedSelection() {
        assertEquals(
            listOf(
                Triple(ShareSet.Pictures, pictures, "2 photos, 1 video"),
                Triple(ShareSet.Everything, everything, "All files. 2 of the 3 have raw data."),
            ),
            texts(rawPhoto, plainPhoto, rawVideo),
        )
        assertEquals("All files", texts(rawPhoto, rawVideo)[1].third)
        assertEquals("All files. 1 of the 2 has raw data.", texts(rawPhoto, plainPhoto)[1].third)
    }

    @Test fun aSinglePhotoWithoutRawHasOneOption() {
        assertEquals(listOf(Triple(ShareSet.Pictures, pictures, "1 photo")), texts(plainPhoto))
    }

    @Test fun aRawOnlyVideoIsLeftOutOfPictures() {
        assertEquals("1 photo. 1 has no picture or video file: left out", texts(plainPhoto, rawOnlyVideo)[0].third)
        assertEquals("1 photo. 2 have no picture or video file: left out", texts(plainPhoto, rawOnlyVideo, rawOnlyVideo)[0].third)
        assertEquals(listOf(plainPhoto to listOf(CapturePart.RENDERED)), shareFiles(listOf(plainPhoto, rawOnlyVideo), ShareSet.Pictures))
        assertEquals(listOf(ShareSet.Everything), shareOptions(listOf(rawOnlyVideo)).map { it.set })
    }

    @Test fun damagedCapturesAreNeverSent() {
        val o = texts(rawPhoto, plainPhoto, damaged)
        assertEquals("2 photos. 1 is damaged: left out", o[0].third)
        assertEquals("All files. 1 of the 2 has raw data. 1 is damaged: left out", o[1].third)
        assertEquals("All files. 2 are damaged: left out", texts(rawPhoto, damaged, damaged)[1].third)
        for (s in ShareSet.entries) assertEquals(listOf(rawPhoto), shareFiles(listOf(damaged, rawPhoto), s).map { it.first })
        assertTrue(shareOptions(listOf(damaged, damaged)).isEmpty())
    }

    @Test fun everythingSendsTheMp4Too() {
        assertEquals(
            listOf(rawVideo to listOf(CapturePart.VIDEO, CapturePart.RAW_VIDEO, CapturePart.META)),
            shareFiles(listOf(rawVideo), ShareSet.Everything),
        )
        assertEquals(listOf(rawVideo to listOf(CapturePart.VIDEO)), shareFiles(listOf(rawVideo), ShareSet.Pictures))
        val full = item(CapturePart.META, CapturePart.PHONE, CapturePart.REF, CapturePart.RAW, CapturePart.RENDERED)
        assertEquals(full.parts.keys, shareFiles(listOf(full), ShareSet.Everything).single().second.toSet())
    }

    @Test fun severalCapturesBecomeOneShare() {
        val store = FileCaptureStore(tmp.root)
        for (k in 1..2) store.savePhoto(store.newStem(k * 60_000L), byteArrayOf(0), null, "{}", null)
        val target = store.openVideo(store.newStem(0L), raw = false)
        target.finish("{\"kind\":\"video\"}", keepVideo = true, keepRaw = false)
        val items = store.list()
        @Suppress("DEPRECATION")
        fun sent(l: List<CaptureItem>) =
            shareSheet(store, shareFiles(l, ShareSet.Pictures), "Share")!!.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!

        val all = sent(items)
        assertEquals(Intent.ACTION_SEND_MULTIPLE, all.action)
        assertEquals("*/*", all.type)
        assertTrue(all.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        @Suppress("DEPRECATION") val streams = all.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)!!
        assertEquals(3, streams.size)
        assertEquals(streams, (0 until all.clipData!!.itemCount).map { all.clipData!!.getItemAt(it).uri })
        assertEquals("image/*", sent(items.filter { it.kind == "photo" }).type)

        assertNull(shareSheet(store, emptyList(), "Share"))
        items.forEach { store.delete(it) } // gone since the list: nothing to send, no crash
        assertNull(shareSheet(store, shareFiles(items, ShareSet.Pictures), "Share"))
    }
}
