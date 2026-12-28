package io.github.mazengomaa.heatblend.capture

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.provider.MediaStore
import java.io.EOFException
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer

/**
 * Captures in shared storage through MediaStore (no storage permission: an app always sees its own files on API 29+).
 * Where each part goes: JPEGs in `Pictures/HeatBlend`, the MP4 in `Movies/HeatBlend`, everything else (`.tir`, `.trv`, `.json`, CSV)
 * in `Documents/HeatBlend` with an explicit MIME type, since MediaStore would otherwise guess from the extension and refuse some.
 * Listing queries the Files table, which holds all three kinds. Not testable on the JVM; the emulator test covers it.
 */
class MediaStoreCaptureStore(private val ctx: Context) : CaptureStore {
    private val cr: ContentResolver get() = ctx.contentResolver
    private val files: Uri = MediaStore.Files.getContentUri("external")

    private fun folder(part: CapturePart) = when (part) {
        CapturePart.RENDERED, CapturePart.PHONE -> "Pictures/HeatBlend"
        CapturePart.VIDEO -> "Movies/HeatBlend"
        else -> "Documents/HeatBlend"
    }

    /** The collection to insert into / address by id; images and video use their own so other apps see them as media. */
    private fun collection(part: CapturePart): Uri = when (part) {
        CapturePart.RENDERED, CapturePart.PHONE -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        CapturePart.VIDEO -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else -> files
    }

    private fun insert(name: String, part: CapturePart, pending: Boolean = false): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, part.mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder(part))
            if (pending) put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return cr.insert(collection(part), values) ?: throw IOException("MediaStore refused $name")
    }

    /** Inserts pending and writes: not visible until [publish]; on failure the row is deleted. Returns its Uri. */
    private fun writePending(name: String, part: CapturePart, bytes: ByteArray): Uri {
        val uri = insert(name, part, pending = true)
        try {
            (cr.openOutputStream(uri) ?: throw IOException("cannot open $name")).use { it.write(bytes) }
        } catch (e: Exception) {
            cr.delete(uri, null, null) // no half-written file left behind
            throw e
        }
        return uri
    }

    /** [writePending], then published. */
    private fun write(name: String, part: CapturePart, bytes: ByteArray) {
        val uri = writePending(name, part, bytes)
        try {
            publish(uri)
        } catch (e: Exception) {
            cr.delete(uri, null, null)
            throw e
        }
    }

    private fun publish(uri: Uri) = setPending(uri, 0)

    private fun setPending(uri: Uri, pending: Int) {
        cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, pending) }, null, null)
    }

    /** [f], tried up to [TRIES] times with a short wait: the media provider can refuse a call when it is busy. */
    private fun retry(f: () -> Unit) {
        for (i in 1..TRIES) {
            try { return f() } catch (e: Exception) { if (i == TRIES) throw e }
            Thread.sleep(RETRY_MS)
        }
    }

    /** Pending rows are hidden from plain queries, so they are asked for explicitly: a name must be unique against everything. */
    private fun nameExists(name: String): Boolean = find(name) != null

    /** The id and pending flag of the row called [name], pending ones too; null = none. */
    private fun find(name: String): Pair<Long, Boolean>? {
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.DISPLAY_NAME}=?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(name))
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        return cr.query(pendingQueryUri(files), arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.IS_PENDING), args, null)?.use {
            if (it.moveToFirst()) it.getLong(0) to (it.getInt(1) == 1) else null
        }
    }

    private val stems = StemReserve()

    override fun newStem(now: Long) = stems.next(now, ::nameExists)

    override fun savePhoto(stem: String, jpeg: ByteArray, raw: ByteArray?, meta: String, phoneJpeg: ByteArray?, refRaw: ByteArray?) {
        // All or nothing: parts already written are deleted if a later one fails (without a .json they would be
        // invisible to the gallery and could never be deleted from it).
        val written = ArrayList<Uri>()
        try {
            val bytes = mapOf(
                CapturePart.RAW to raw, CapturePart.RENDERED to jpeg, CapturePart.PHONE to phoneJpeg, CapturePart.REF to refRaw,
                CapturePart.META to meta.toByteArray(),
            )
            for (part in PHOTO_PARTS) bytes[part]?.let { written += writePending(stem + part.suffix, part, it) }
            written.forEach { publish(it) } // the sidecar last: listed only when complete
        } catch (e: Exception) {
            written.forEach { runCatching { cr.delete(it, null, null) } }
            throw e
        }
    }

    override fun removeStrayPhotos(): Int {
        val stems = pendingRows().keys.mapNotNull { CaptureNames.split(it) }.filter { it.second in PHOTO_PARTS }.map { it.first }.distinct()
            .filter { it !in this.stems && CaptureNames.timeOf(it) != null }
        return stems.count { stem ->
            val rows = PHOTO_PARTS.mapNotNull { part -> find(stem + part.suffix)?.let { part to it } }
            // A published sidecar: the capture is complete. Else its published parts go too, the gallery would never show them.
            if (rows.any { (part, row) -> part == CapturePart.META && !row.second }) return@count false
            rows.map { (part, row) ->
                runCatching { cr.delete(ContentUris.withAppendedId(collection(part), row.first), null, null) > 0 }.getOrDefault(false)
            }.any { it }
        }
    }

    override fun openVideo(stem: String, raw: Boolean): VideoTarget {
        val mp4 = insert(stem + CapturePart.VIDEO.suffix, CapturePart.VIDEO, pending = true)
        val pfd: ParcelFileDescriptor = cr.openFileDescriptor(mp4, "rw")
            ?: run { cr.delete(mp4, null, null); throw IOException("cannot open mp4") }
        var rawUri: Uri? = null
        var rawStream: OutputStream? = null
        if (raw) {
            try {
                rawUri = insert(stem + CapturePart.RAW_VIDEO.suffix, CapturePart.RAW_VIDEO, pending = true)
                rawStream = cr.openOutputStream(rawUri) ?: throw IOException("cannot open trv")
            } catch (e: Exception) {
                pfd.close(); cr.delete(mp4, null, null); rawUri?.let { cr.delete(it, null, null) }
                throw e
            }
        }
        val out = rawStream
        val rawU = rawUri
        return object : VideoTarget {
            override val fd: FileDescriptor get() = pfd.fileDescriptor
            override val rawOut: OutputStream? = out
            private var finished = false
            override fun finish(meta: String, keepVideo: Boolean, keepRaw: Boolean) {
                if (finished) return
                finished = true
                // a raw stream that fails to close may be truncated, so it is not kept
                val rawClosed = runCatching { out?.close() }.isSuccess
                runCatching { pfd.close() }
                val rawKept = keepRaw && rawClosed && rawU != null
                if (!keepVideo) cr.delete(mp4, null, null)
                if (!rawKept) rawU?.let { cr.delete(it, null, null) }
                if (!keepVideo && !rawKept) return
                if (keepVideo) retry { publish(mp4) }
                if (rawKept) rawU?.let { retry { publish(it) } }
                try {
                    retry { write(stem + CapturePart.META.suffix, CapturePart.META, meta.toByteArray()) }
                } catch (e: Exception) {
                    // The files stay. Pending again, the raw frames are a leftover: the next start gives them a sidecar.
                    if (rawKept) rawU?.let { runCatching { setPending(it, 1) } }
                    throw SidecarException(e)
                }
            }
        }
    }

    /** Our own pending rows (name -> Uri) in the three folders; other apps' pending rows are never visible. */
    private fun pendingRows(): Map<String, Uri> {
        val col = MediaStore.MediaColumns.RELATIVE_PATH
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.IS_PENDING}=1 AND ($col LIKE ? OR $col LIKE ? OR $col LIKE ?)")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("Documents/HeatBlend%", "Pictures/HeatBlend%", "Movies/HeatBlend%"))
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        val rows = HashMap<String, Uri>()
        cr.query(pendingQueryUri(files), arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME), args, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                val part = CaptureNames.split(name)?.second ?: continue
                rows[name] = ContentUris.withAppendedId(collection(part), c.getLong(0))
            }
        }
        return rows
    }

    override fun leftovers(): List<Leftover> {
        val rows = pendingRows()
        val stems = rows.keys.mapNotNull { CaptureNames.split(it) }
            .filter { (_, part) -> part == CapturePart.VIDEO || part == CapturePart.RAW_VIDEO }.map { it.first }.distinct()
        return stems.filter { CaptureNames.timeOf(it) != null && !nameExists(it + CapturePart.META.suffix) }.map { stem ->
            Leftover(stem, stem + CapturePart.VIDEO.suffix in rows, stem + CapturePart.RAW_VIDEO.suffix in rows)
        }
    }

    override fun openLeftoverRaw(stem: String): SeekableHandle =
        seekable(pendingRows()[stem + CapturePart.RAW_VIDEO.suffix] ?: throw IOException("$stem has no pending raw video"), stem)

    override fun settleLeftover(stem: String, meta: String?) {
        val rows = pendingRows()
        rows[stem + CapturePart.VIDEO.suffix]?.let { cr.delete(it, null, null) }
        val trv = rows[stem + CapturePart.RAW_VIDEO.suffix]
        if (meta == null || trv == null) {
            trv?.let { cr.delete(it, null, null) }
            return
        }
        publish(trv)
        write(stem + CapturePart.META.suffix, CapturePart.META, meta.toByteArray())
    }

    override fun saveText(name: String, mime: String, text: String): SavedText {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Documents/HeatBlend")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = cr.insert(files, values) ?: throw IOException("MediaStore refused $name")
        try {
            (cr.openOutputStream(uri) ?: throw IOException("cannot open $name")).use { it.write(text.toByteArray()) }
            publish(uri)
        } catch (e: Exception) {
            cr.delete(uri, null, null) // no empty row left behind
            throw e
        }
        // MediaStore renames a taken name ("x (1).csv") at insert or publish: read back the name the file got.
        val saved = runCatching {
            cr.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
        return SavedText(uri, saved ?: name)
    }

    override fun list(): List<CaptureItem> {
        // One query over the Files table for our three folders; group rows by stem, keep the stems that have a sidecar.
        val col = MediaStore.MediaColumns.RELATIVE_PATH
        val sel = "$col LIKE ? OR $col LIKE ? OR $col LIKE ?"
        val args = arrayOf("Documents/HeatBlend%", "Pictures/HeatBlend%", "Movies/HeatBlend%")
        val byStem = HashMap<String, MutableMap<CapturePart, Uri>>()
        cr.query(files, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME), sel, args, null)?.use { c ->
            while (c.moveToNext()) {
                val (stem, part) = CaptureNames.split(c.getString(1) ?: continue) ?: continue
                if (part == CapturePart.CSV) continue // CSV names are free-form, not stem-based
                byStem.getOrPut(stem) { HashMap() }[part] = ContentUris.withAppendedId(collection(part), c.getLong(0))
            }
        }
        return byStem.mapNotNull { (stem, parts) ->
            if (CapturePart.META !in parts) return@mapNotNull null
            val time = CaptureNames.timeOf(stem) ?: return@mapNotNull null
            CaptureItem(stem, captureKind(parts.keys), time, parts.toMap())
        }.sortedWith(compareByDescending<CaptureItem> { it.time }.thenByDescending { it.stem })
    }

    private fun uriOf(item: CaptureItem, part: CapturePart) = item.parts[part] ?: throw IOException("${item.stem} has no $part")

    override fun open(item: CaptureItem, part: CapturePart): InputStream =
        cr.openInputStream(uriOf(item, part)) ?: throw IOException("cannot open ${item.stem}$part")

    override fun openSeekable(item: CaptureItem, part: CapturePart): SeekableHandle = seekable(uriOf(item, part), item.stem)

    private fun seekable(uri: Uri, stem: String): SeekableHandle {
        val pfd = cr.openFileDescriptor(uri, "r") ?: throw IOException("cannot open $stem")
        val stream = FileInputStream(pfd.fileDescriptor)
        val ch = stream.channel
        return object : SeekableHandle {
            override fun length() = ch.size()
            override fun seek(pos: Long) { ch.position(pos) }
            override fun readFully(buf: ByteArray, off: Int, len: Int) {
                val bb = ByteBuffer.wrap(buf, off, len)
                while (bb.hasRemaining()) if (ch.read(bb) < 0) throw EOFException()
            }
            override fun close() { runCatching { stream.close() }; runCatching { pfd.close() } }
        }
    }

    override fun delete(item: CaptureItem): Boolean {
        val (meta, others) = item.parts.entries.partition { it.key == CapturePart.META }
        return others.map { deleted(it.value) }.all { it } && meta.all { deleted(it.value) }
    }

    /** Deletes the row; true also when it was gone already. */
    private fun deleted(uri: Uri): Boolean = runCatching {
        cr.delete(uri, null, null) > 0 || cr.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.count == 0 } == true
    }.getOrDefault(false)

    override fun freeBytes(): Long = StatFs(Environment.getExternalStorageDirectory().path).availableBytes

    override fun shareUris(item: CaptureItem, parts: List<CapturePart>): List<Uri> = parts.mapNotNull { item.parts[it] }

    private companion object {
        const val TRIES = 3
        const val RETRY_MS = 200L
    }
}

/**
 * [files] as a query that also returns pending rows: API 30+ takes the QUERY_ARG_MATCH_PENDING argument (the uri stays),
 * Android 10 only knows [MediaStore.setIncludePending] on the uri.
 */
@Suppress("DEPRECATION")
internal fun pendingQueryUri(files: Uri, sdkInt: Int = android.os.Build.VERSION.SDK_INT): Uri =
    if (sdkInt >= 30) files else MediaStore.setIncludePending(files)
