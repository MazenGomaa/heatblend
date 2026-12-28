package io.github.mazengomaa.heatblend.gallery

import android.content.Intent
import android.net.Uri
import android.os.Looper
import io.github.mazengomaa.heatblend.capture.CaptureItem
import io.github.mazengomaa.heatblend.capture.CapturePart
import io.github.mazengomaa.heatblend.capture.CaptureStore
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.capture.ShareSet
import io.github.mazengomaa.heatblend.capture.captureMeta
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.usb.RecordingLog
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** Selecting, deleting and sharing several captures. The test thread is the main thread: [waitUntil] runs its hand-offs. */
@RunWith(RobolectricTestRunner::class)
class GallerySelectTest {
    @get:Rule val tmp = TemporaryFolder()
    private val log = RecordingLog()

    /** A store whose delete fails for [failing] and waits for [hold]. */
    private class TestStore(private val inner: FileCaptureStore) : CaptureStore by inner {
        var failing = emptySet<String>()
        var hold: CountDownLatch? = null
        override fun delete(item: CaptureItem): Boolean {
            hold?.await(5, TimeUnit.SECONDS)
            return item.stem !in failing && inner.delete(item)
        }
    }

    private val store by lazy { TestStore(FileCaptureStore(tmp.root)) }

    private fun waitUntil(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("timed out waiting for: $what")
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(2)
        }
    }

    private fun meta(kind: String, stem: String) = captureMeta(
        kind = kind, stem = stem, timeMs = T0, app = "test", gain = Gain.HIGH, settings = LiveSettings(),
        calibration = null, flattenB = null, orientation = Orientation.DEFAULT, tools = emptyList(), deltaPair = null,
        msSinceStreamStart = 1000, settling = false,
    )

    /** A gallery that has listed [n] photos, newest first. */
    private fun gallery(n: Int): GalleryViewModel {
        for (i in 0 until n) {
            val stem = store.newStem(T0 + i * 60_000L)
            store.savePhoto(stem, byteArrayOf(1), null, meta("photo", stem).toJson(), null)
        }
        return listed()
    }

    private fun listed(): GalleryViewModel {
        val vm = GalleryViewModel(RuntimeEnvironment.getApplication(), store, log, null, { emptyMap() }, { LiveSettings() })
        vm.refresh()
        waitUntil("the list") { vm.items != null }
        return vm
    }

    private fun removeOutside(item: CaptureItem) = tmp.root.listFiles()!!.filter { it.name.startsWith(item.stem) }.forEach { assertTrue(it.delete()) }

    private fun deletes() = log.events.filter { it.first == "capture_delete" }.map { it.second["ok"] }

    @Test fun longPressStartsWithThatOne() {
        val vm = gallery(3)
        val item = vm.items!![1]
        vm.startSelecting(item)
        assertTrue(vm.selecting)
        assertEquals(setOf(item.stem), vm.selected)
        assertEquals(listOf(item), vm.selectedItems)
    }

    @Test fun toggleTwiceLeavesNone() {
        val vm = gallery(2)
        vm.startSelecting()
        assertEquals(emptySet<String>(), vm.selected)
        vm.toggle(vm.items!![0])
        assertEquals(setOf(vm.items!![0].stem), vm.selected)
        vm.toggle(vm.items!![0])
        assertEquals(emptySet<String>(), vm.selected)
        assertTrue(vm.selecting)
    }

    @Test fun selectAllThenEnd() {
        val vm = gallery(3)
        vm.startSelecting()
        vm.selectAll()
        assertEquals(vm.items, vm.selectedItems)
        vm.endSelecting()
        assertFalse(vm.selecting)
        assertEquals(emptySet<String>(), vm.selected)
    }

    @Test fun deleteSeveral() {
        val vm = gallery(5)
        val all = vm.items!!
        vm.startSelecting(all[0])
        vm.toggle(all[2])
        vm.toggle(all[4])
        vm.delete(vm.selectedItems)
        assertTrue(vm.busy)
        waitUntil("deleted") { !vm.busy }
        assertEquals(listOf(all[1], all[3]), vm.items)
        assertFalse(vm.selecting)
        assertEquals(emptySet<String>(), vm.selected)
        assertNull(vm.message)
        assertEquals(listOf(true, true, true), deletes())
    }

    @Test fun aFailedDeleteStaysSelected() {
        val vm = gallery(3)
        val bad = vm.items!![1]
        store.failing = setOf(bad.stem)
        vm.startSelecting()
        vm.selectAll()
        vm.delete(vm.selectedItems)
        waitUntil("deleted") { !vm.busy }
        assertEquals(listOf(bad), vm.items)
        assertTrue(vm.selecting)
        assertEquals(setOf(bad.stem), vm.selected)
        assertEquals("Could not delete 1 of 3: still selected", vm.message)
        assertEquals(1, deletes().count { it == false })
    }

    @Test fun aSingleFailedDeleteNamesIt() {
        val vm = gallery(2)
        val bad = vm.items!![0]
        store.failing = setOf(bad.stem)
        vm.delete(listOf(bad))
        waitUntil("deleted") { !vm.busy }
        assertEquals("Could not delete every file of ${bad.stem}", vm.message)
        assertFalse(vm.selecting)
        assertEquals(2, vm.items!!.size)
    }

    @Test fun nothingReactsWhileDeleting() {
        val vm = gallery(3)
        val all = vm.items!!
        val hold = CountDownLatch(1)
        store.hold = hold
        vm.startSelecting(all[0])
        vm.delete(vm.selectedItems)
        vm.toggle(all[1])
        vm.selectAll()
        vm.startSelecting(all[1])
        vm.endSelecting()
        assertTrue(vm.selecting)
        assertEquals(setOf(all[0].stem), vm.selected)
        assertSame(OpenResult.Busy, vm.open(all[1]))
        assertNull(vm.share(listOf(all[1]), ShareSet.Pictures))
        vm.delete(listOf(all[1]))
        hold.countDown()
        waitUntil("deleted") { !vm.busy }
        assertEquals(listOf(all[1], all[2]), vm.items)
        assertEquals(1, deletes().size)
    }

    @Test fun aRefreshDropsWhatIsGone() {
        val vm = gallery(3)
        val all = vm.items!!
        vm.startSelecting(all[0])
        vm.toggle(all[1])
        removeOutside(all[0])
        vm.refresh()
        waitUntil("listed again") { vm.items!!.size == 2 }
        assertEquals(setOf(all[1].stem), vm.selected)

        removeOutside(all[1])
        vm.delete(vm.selectedItems) // gone already, not listed again yet
        waitUntil("deleted") { !vm.busy }
        assertNull(vm.message)
        assertFalse(vm.selecting)
        assertEquals(listOf(all[2]), vm.items)
    }

    @Test fun aGoneCaptureDoesNotCrashInfoOrShare() {
        val vm = gallery(1)
        val item = vm.items!!.single()
        removeOutside(item)
        assertNull(vm.share(listOf(item), ShareSet.Everything))
        assertEquals("Nothing left to share", vm.message)
        val info = CoroutineScope(Dispatchers.Default).async { vm.info(item) }
        waitUntil("info") { info.isCompleted }
        assertNull(info.getCompletionExceptionOrNull())
    }

    @Test fun shareSendsAllAndLogsOnce() {
        val vm = gallery(2)
        val sheet = vm.share(vm.items!!, ShareSet.Everything)
        assertNotNull(sheet)
        @Suppress("DEPRECATION") val send = sheet!!.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        @Suppress("DEPRECATION") assertEquals(4, send.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)!!.size)
        assertEquals(
            listOf(mapOf("count" to 2, "set" to "Everything", "files" to 4, "ok" to true)),
            log.events.filter { it.first == "share" }.map { it.second },
        )
    }

    @Test fun aVideosLengthComesWithItsThumbnail() {
        fun saveVideo(at: Long, durationMs: Long): String {
            val stem = store.newStem(at)
            File(tmp.root, stem + CapturePart.VIDEO.suffix).writeBytes(byteArrayOf(1))
            File(tmp.root, stem + CapturePart.META.suffix).writeText(meta("video", stem).copy(durationMs = durationMs).toJson())
            return stem
        }
        val without = saveVideo(T0 + 60_000, 0)
        val with = saveVideo(T0, 12_000)
        val vm = listed()
        vm.items!!.forEach(vm::requestThumb) // one at a time, in this order: the one without a length is done first
        waitUntil("the length") { with in vm.lengths }
        assertEquals(12_000L, vm.lengths[with])
        assertFalse(without in vm.lengths)
    }

    private companion object {
        const val T0 = 1_762_680_900_000L
    }
}
