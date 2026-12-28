package io.github.mazengomaa.heatblend.capture

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The phone's store on a stand-in for Android's MediaStore (one SQLite table and plain files). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MediaStoreCaptureStoreTest : CaptureStoreContract() {
    private lateinit var media: FakeMedia
    private lateinit var store: MediaStoreCaptureStore

    @Before fun setUp() {
        media = Robolectric.setupContentProvider(FakeMedia::class.java, MediaStore.AUTHORITY)
        media.dir = tmp.root
        store = MediaStoreCaptureStore(ApplicationProvider.getApplicationContext())
    }

    override fun open(): CaptureStore = MediaStoreCaptureStore(ApplicationProvider.getApplicationContext())
    override fun onStep(f: (String, String) -> Unit) { media.onStep = f }
    override fun files() = media.files()

    private fun video(stem: String): VideoTarget = store.openVideo(stem, raw = true).also {
        FileOutputStream(it.fd).write(byteArrayOf(1, 2, 3))
        it.rawOut!!.write(byteArrayOf(4, 5))
    }

    @Test fun aFinishedVideoIsListedWithItsFiles() {
        val stem = store.newStem(now)
        video(stem).finish("{}", keepVideo = true, keepRaw = true)
        val item = store.list().single()
        assertEquals(setOf(CapturePart.VIDEO, CapturePart.RAW_VIDEO, CapturePart.META), item.parts.keys)
        assertArrayEquals(byteArrayOf(1, 2, 3), media.bytes("$stem.mp4"))
        assertTrue(store.leftovers().isEmpty())
    }

    /** The settings file cannot be written: the video stays, and the caller hears about it. */
    @Test fun aFailedSidecarNeverDeletesTheVideo() {
        val stem = store.newStem(now)
        val target = video(stem)
        media.refuse = { it.endsWith(".json") }
        val e = runCatching { target.finish("{}", keepVideo = true, keepRaw = true) }.exceptionOrNull()
        assertArrayEquals(byteArrayOf(1, 2, 3), media.bytes("$stem.mp4"))
        assertEquals("the MP4 is visible to other apps", false, media.pending("$stem.mp4"))
        assertTrue("reported: $e", e is SidecarException)
        // The raw frames wait for the next start's recovery, which gives them a sidecar and leaves the MP4 alone.
        media.refuse = { false }
        assertEquals(listOf(Leftover(stem, video = false, raw = true)), store.leftovers())
        store.settleLeftover(stem, "{}")
        assertEquals(setOf(CapturePart.VIDEO, CapturePart.RAW_VIDEO, CapturePart.META), store.list().single().parts.keys)
    }

    @Test fun aSidecarThatFailsOnceIsTriedAgain() {
        val stem = store.newStem(now)
        val target = video(stem)
        var failures = 1
        media.refuse = { it.endsWith(".json") && failures-- > 0 }
        target.finish("{}", keepVideo = true, keepRaw = true)
        assertEquals(stem, store.list().single().stem)
        assertEquals(3, store.list().single().parts.size)
    }

    /** I8: a photo still being encoded has no file yet: a video started in the same second must not take its name. */
    @Test fun aStemIsGivenOutOnce() {
        assertNotEquals(store.newStem(now), store.newStem(now))
    }

    /** The parts of MediaStore the store uses: rows with a name, a folder and the pending flag, a file per row. */
    class FakeMedia : ContentProvider() {
        lateinit var dir: File
        @Volatile var refuse: (String) -> Boolean = { false }
        @Volatile var onStep: (String, String) -> Unit = { _, _ -> }
        private val db = SQLiteDatabase.create(null).apply {
            execSQL("CREATE TABLE f (_id INTEGER PRIMARY KEY, _display_name TEXT, mime_type TEXT, relative_path TEXT, is_pending INTEGER DEFAULT 0)")
        }

        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri? {
            if (refuse(values!!.getAsString("_display_name"))) return null
            onStep("write", values.getAsString("_display_name"))
            val id = db.insertOrThrow("f", null, values)
            file(id).createNewFile()
            return ContentUris.withAppendedId(uri, id)
        }

        override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<String>?): Int {
            if (values!!.getAsInteger("is_pending") == 0) onStep("publish", nameOf(uri))
            return db.update("f", values, "_id=${ContentUris.parseId(uri)}", null)
        }

        override fun delete(uri: Uri, s: String?, a: Array<String>?): Int {
            nameOf(uri).let { if (it.isNotEmpty()) onStep("delete", it) }
            file(ContentUris.parseId(uri)).delete()
            return db.delete("f", "_id=${ContentUris.parseId(uri)}", null)
        }

        override fun query(uri: Uri, projection: Array<String>?, args: Bundle?, signal: CancellationSignal?): Cursor {
            val sel = args?.getString("android:query-arg-sql-selection")
            val all = args?.getInt(MediaStore.QUERY_ARG_MATCH_PENDING) == MediaStore.MATCH_INCLUDE
            return db.query("f", projection, listOfNotNull(
                sel?.let { "($it)" }, if (all) null else "is_pending=0", uri.lastPathSegment?.toLongOrNull()?.let { "_id=$it" },
            ).joinToString(" AND "),
                args?.getStringArray("android:query-arg-sql-selection-args"), null, null, null)
        }

        override fun query(uri: Uri, projection: Array<String>?, s: String?, a: Array<String>?, sort: String?): Cursor =
            query(uri, projection, Bundle().apply {
                putString("android:query-arg-sql-selection", s)
                putStringArray("android:query-arg-sql-selection-args", a)
            }, null)

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
            ParcelFileDescriptor.open(file(ContentUris.parseId(uri)), ParcelFileDescriptor.parseMode(mode))

        private fun file(id: Long) = File(dir, "row$id")

        private fun <T> row(name: String, f: (Cursor) -> T): T? =
            db.query("f", arrayOf("_id", "is_pending"), "_display_name=?", arrayOf(name), null, null, null).use { if (it.moveToFirst()) f(it) else null }

        private fun nameOf(uri: Uri): String =
            db.query("f", arrayOf("_display_name"), "_id=${ContentUris.parseId(uri)}", null, null, null, null).use { if (it.moveToFirst()) it.getString(0) else "" }

        fun files(): Map<String, Boolean> = db.query("f", arrayOf("_display_name", "is_pending"), null, null, null, null, null).use {
            buildMap { while (it.moveToNext()) put(it.getString(0), it.getInt(1) == 1) }
        }

        fun bytes(name: String): ByteArray? = row(name) { file(it.getLong(0)).readBytes() }
        fun pending(name: String): Boolean? = row(name) { it.getInt(1) == 1 }
    }
}
