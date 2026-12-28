package io.github.mazengomaa.heatblend.capture

import android.net.Uri
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile

/**
 * [CaptureStore] over plain files in one directory (JVM and emulator tests). Same names and the same rules as the MediaStore
 * one ([CaptureStoreContract] runs on both): the sidecar comes last, a failed video keeps only its whole parts. A photo part
 * not published yet is `<name>.pending`; a video file of ours with no sidecar stands for a leftover of an unfinished recording.
 */
class FileCaptureStore(private val dir: File) : CaptureStore {
    init { dir.mkdirs() }

    /** Before each step ("write", "publish", "delete") on a file: a test throws here to refuse it or to kill the app. */
    var onStep: (String, String) -> Unit = { _, _ -> }

    private fun file(stem: String, part: CapturePart) = File(dir, stem + part.suffix)

    private val stems = StemReserve()

    override fun newStem(now: Long) = stems.next(now) { File(dir, it).exists() || File(dir, it + PENDING).exists() }

    override fun savePhoto(stem: String, jpeg: ByteArray, raw: ByteArray?, meta: String, phoneJpeg: ByteArray?, refRaw: ByteArray?) {
        val written = ArrayList<File>()
        val bytes = mapOf(
            CapturePart.RAW to raw, CapturePart.RENDERED to jpeg, CapturePart.PHONE to phoneJpeg, CapturePart.REF to refRaw,
            CapturePart.META to meta.toByteArray(),
        )
        try {
            for (part in PHOTO_PARTS) bytes[part]?.let { b ->
                val f = file(stem, part)
                written += f
                onStep("write", f.name)
                pending(f).writeBytes(b)
            }
            for (f in written) {
                onStep("publish", f.name)
                if (!pending(f).renameTo(f)) throw IOException("cannot publish ${f.name}")
            }
        } catch (e: Exception) {
            written.forEach { it.delete(); pending(it).delete() } // all or nothing, as in the MediaStore store
            throw e
        }
    }

    private fun pending(f: File) = File(dir, f.name + PENDING)

    override fun removeStrayPhotos(): Int {
        val stems = (dir.listFiles() ?: emptyArray()).filter { it.name.endsWith(PENDING) }
            .mapNotNull { CaptureNames.split(it.name.removeSuffix(PENDING))?.first }.distinct()
            .filter { it !in this.stems && CaptureNames.timeOf(it) != null && !file(it, CapturePart.META).exists() }
        for (stem in stems) for (part in PHOTO_PARTS) file(stem, part).let { it.delete(); pending(it).delete() }
        return stems.size
    }

    override fun openVideo(stem: String, raw: Boolean): VideoTarget {
        val mp4 = file(stem, CapturePart.VIDEO)
        val raf = RandomAccessFile(mp4, "rw")
        val trv = if (raw) file(stem, CapturePart.RAW_VIDEO) else null
        val out = trv?.let { FileOutputStream(it) }
        return object : VideoTarget {
            override val fd: FileDescriptor get() = raf.fd
            override val rawOut: OutputStream? = out
            private var finished = false
            override fun finish(meta: String, keepVideo: Boolean, keepRaw: Boolean) {
                if (finished) return
                finished = true
                val rawClosed = runCatching { out?.close() }.isSuccess
                runCatching { raf.close() }
                val rawKept = keepRaw && rawClosed && trv != null
                if (!keepVideo) mp4.delete()
                if (!rawKept) trv?.delete()
                if (keepVideo || rawKept) {
                    try { file(stem, CapturePart.META).writeText(meta) } catch (e: Exception) { throw SidecarException(e) }
                }
            }
        }
    }

    override fun leftovers(): List<Leftover> =
        (dir.listFiles() ?: emptyArray()).mapNotNull { f -> CaptureNames.split(f.name)?.first }.distinct()
            .filter { stem -> CaptureNames.timeOf(stem) != null && !file(stem, CapturePart.META).exists() }
            .map { Leftover(it, file(it, CapturePart.VIDEO).exists(), file(it, CapturePart.RAW_VIDEO).exists()) }
            .filter { it.video || it.raw }

    override fun openLeftoverRaw(stem: String): SeekableHandle = seekable(file(stem, CapturePart.RAW_VIDEO))

    override fun settleLeftover(stem: String, meta: String?) {
        file(stem, CapturePart.VIDEO).delete()
        if (meta != null) file(stem, CapturePart.META).writeText(meta) else file(stem, CapturePart.RAW_VIDEO).delete()
    }

    override fun saveText(name: String, mime: String, text: String): SavedText =
        File(dir, name).let { it.writeText(text); SavedText(Uri.fromFile(it), name) }

    override fun list(): List<CaptureItem> =
        (dir.listFiles() ?: emptyArray()).mapNotNull { f ->
            val (stem, part) = CaptureNames.split(f.name) ?: return@mapNotNull null
            if (part != CapturePart.META) return@mapNotNull null
            val time = CaptureNames.timeOf(stem) ?: return@mapNotNull null
            val parts = CapturePart.entries.filter { it != CapturePart.CSV && file(stem, it).exists() }.associateWith { Uri.fromFile(file(stem, it)) }
            CaptureItem(stem, captureKind(parts.keys), time, parts)
        }.sortedWith(compareByDescending<CaptureItem> { it.time }.thenByDescending { it.stem })

    private fun fileOf(item: CaptureItem, part: CapturePart) = file(item.stem, part)

    override fun open(item: CaptureItem, part: CapturePart): InputStream = fileOf(item, part).inputStream()

    override fun openSeekable(item: CaptureItem, part: CapturePart): SeekableHandle = seekable(fileOf(item, part))

    private fun seekable(f: File): SeekableHandle {
        val raf = RandomAccessFile(f, "r")
        return object : SeekableHandle {
            override fun length() = raf.length()
            override fun seek(pos: Long) = raf.seek(pos)
            override fun readFully(buf: ByteArray, off: Int, len: Int) = raf.readFully(buf, off, len)
            override fun close() = raf.close()
        }
    }

    override fun delete(item: CaptureItem): Boolean =
        (CapturePart.entries - CapturePart.META).map { deleted(fileOf(item, it)) }.all { it } && deleted(fileOf(item, CapturePart.META))

    private fun deleted(f: File) = !f.exists() || runCatching { onStep("delete", f.name); f.delete() }.getOrDefault(false)

    override fun freeBytes(): Long = dir.usableSpace

    override fun shareUris(item: CaptureItem, parts: List<CapturePart>): List<Uri> =
        parts.filter { fileOf(item, it).exists() }.map { Uri.fromFile(fileOf(item, it)) }

    private companion object {
        const val PENDING = ".pending"
    }
}
