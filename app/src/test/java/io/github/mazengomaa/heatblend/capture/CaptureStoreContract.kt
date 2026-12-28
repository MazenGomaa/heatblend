package io.github.mazengomaa.heatblend.capture

import java.io.FileOutputStream
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What every [CaptureStore] must do, run on the phone's store (over a stand-in MediaStore) and on the tests' file store. */
abstract class CaptureStoreContract {
    @get:Rule val tmp = TemporaryFolder()
    protected val now = 1_762_680_900_000L

    /** A store on the same files; a second one stands for the app's next start. */
    protected abstract fun open(): CaptureStore

    /** Called before each step ("write", "publish", "delete") on a file: a throw refuses it, a [Killed] ends the app there. */
    protected abstract fun onStep(f: (String, String) -> Unit)

    /** Every file name on the phone, whether other apps see it yet (false) or not (true: pending). */
    protected abstract fun files(): Map<String, Boolean>

    /** The process died: an Error, so the store's own clean-up does not run. */
    private class Killed : Error()

    private fun CaptureStore.photo(stem: String) =
        savePhoto(stem, byteArrayOf(1), byteArrayOf(2), "{}", byteArrayOf(3), byteArrayOf(4))

    private fun killAt(op: String, suffix: String) = onStep { o, name -> if (o == op && name.endsWith(suffix)) throw Killed() }

    @Test fun aPhotoIsListedWithAllItsParts() {
        val s = open()
        val stem = s.newStem(now)
        s.photo(stem)
        val item = s.list().single()
        assertEquals(PHOTO_PARTS.toSet(), item.parts.keys)
        assertArrayEquals(byteArrayOf(1), s.open(item, CapturePart.RENDERED).use { it.readBytes() })
        assertTrue(files().values.none { it })
    }

    @Test fun nothingIsVisibleBeforeAllIsWrittenAndTheSidecarIsPublishedLast() {
        val s = open()
        val steps = ArrayList<Pair<String, String>>()
        onStep { op, name -> steps += op to CaptureNames.split(name)!!.second.suffix }
        s.photo(s.newStem(now))
        val firstPublish = steps.indexOfFirst { it.first == "publish" }
        assertEquals("all written first: $steps", 5, firstPublish)
        assertEquals("publish" to ".json", steps.last())
    }

    @Test fun aRefusedPartLeavesNothing() {
        for (op in listOf("write", "publish")) for (part in PHOTO_PARTS) {
            val s = open()
            onStep { o, name -> if (o == op && CaptureNames.split(name)?.second == part) throw IOException("refused") }
            val e = runCatching { s.photo(s.newStem(now)) }.exceptionOrNull()
            assertTrue("$op $part: $e", e is IOException)
            onStep { _, _ -> }
            assertEquals("$op $part", emptyMap<String, Boolean>(), files())
        }
    }

    /** M5: the app is killed while a photo is saved: never listed half, and gone at the next start. */
    @Test fun aPhotoCutShortIsNeverListedAndGoesAtTheNextStart() {
        for (op in listOf("write", "publish")) for (suffix in listOf(".tir", ".jpg", ".json")) {
            val s = open()
            val stem = s.newStem(now)
            killAt(op, suffix)
            assertTrue(runCatching { s.photo(stem) }.exceptionOrNull() is Killed)
            onStep { _, _ -> }
            val next = open()
            assertTrue("$op $suffix listed", next.list().isEmpty())
            next.removeStrayPhotos()
            assertEquals("$op $suffix", emptyMap<String, Boolean>(), files())
        }
    }

    @Test fun theSweepLeavesWholePhotosVideosAndAPhotoBeingSaved() {
        val s = open()
        val whole = s.newStem(now)
        s.photo(whole)
        val cutVideo = s.newStem(now + 5_000)
        val target = s.openVideo(cutVideo, raw = true)
        val saving = s.newStem(now + 10_000)
        killAt("publish", ".jpg") // stands for a photo half way in this same process
        runCatching { s.photo(saving) }
        onStep { _, _ -> }
        val before = files()
        assertEquals(0, s.removeStrayPhotos())
        assertEquals(before, files())
        assertEquals(1, open().removeStrayPhotos()) // the next process: only the photo cut short
        assertTrue(files().keys.none { it.startsWith(saving) })
        assertEquals(listOf(whole), s.list().map { it.stem })
        assertEquals(listOf(Leftover(cutVideo, video = true, raw = true)), s.leftovers())
        target.finish("", keepVideo = false, keepRaw = false)
    }

    /** M6: a part that cannot be deleted keeps the capture listed, so the delete can be tried again. */
    @Test fun aFailedDeleteCanBeTriedAgain() {
        val s = open()
        s.photo(s.newStem(now))
        onStep { op, name -> if (op == "delete" && name.endsWith(".tir") && !name.endsWith("_ref.tir")) throw IOException("busy") }
        assertFalse(s.delete(s.list().single()))
        assertEquals(setOf(CapturePart.RAW, CapturePart.META), s.list().single().parts.keys)
        onStep { _, _ -> }
        assertTrue(s.delete(s.list().single()))
        assertEquals(emptyMap<String, Boolean>(), files())
    }

    @Test fun aPartAlreadyGoneDoesNotFailTheDelete() {
        val s = open()
        s.photo(s.newStem(now))
        val item = s.list().single()
        assertTrue(s.delete(item))
        assertTrue(s.delete(item)) // an old list: all gone already
    }

    @Test fun aVideoIsListedOnlyWhenFinished() {
        val s = open()
        val stem = s.newStem(now)
        val v = s.openVideo(stem, raw = true)
        FileOutputStream(v.fd).write(byteArrayOf(1, 2, 3))
        v.rawOut!!.write(byteArrayOf(4, 5))
        assertTrue(s.list().isEmpty())
        v.finish("{}", keepVideo = true, keepRaw = true)
        assertEquals(setOf(CapturePart.VIDEO, CapturePart.RAW_VIDEO, CapturePart.META), s.list().single().parts.keys)
        assertTrue(s.leftovers().isEmpty())
        assertTrue(s.delete(s.list().single()))
        assertEquals(emptyMap<String, Boolean>(), files())
    }

    @Test fun stemsAreGivenOutOnceAndNeverTakeAnExistingName() {
        val s = open()
        val a = s.newStem(now)
        assertNotEquals(a, s.newStem(now))
        killAt("write", ".json")
        runCatching { s.photo(a) }
        onStep { _, _ -> }
        assertNotEquals("a pending file holds its name", a, open().newStem(now))
    }
}
