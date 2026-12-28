package io.github.mazengomaa.heatblend.capture

import android.net.Uri
import io.github.mazengomaa.heatblend.core.SeekableInput
import java.io.Closeable
import java.io.FileDescriptor
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The files one capture is made of. All share the capture's stem; [suffix] is what follows it in the file name. */
enum class CapturePart(val suffix: String, val mime: String) {
    RENDERED(".jpg", "image/jpeg"),
    PHONE("_phone.jpg", "image/jpeg"),
    RAW(".tir", "application/octet-stream"),
    /** Difference mode's reference frame, raw like [RAW]. */
    REF("_ref.tir", "application/octet-stream"),
    RAW_VIDEO(".trv", "application/octet-stream"),
    VIDEO(".mp4", "video/mp4"),
    META(".json", "application/json"),
    CSV(".csv", "text/csv"),
}

/**
 * One capture as the gallery sees it: found by its sidecar `.json`, with whichever partner files exist next to it.
 * [parts] maps each existing part to its Uri; [time] is the capture time in ms (from the stem).
 */
data class CaptureItem(val stem: String, val kind: String, val time: Long, val parts: Map<CapturePart, Uri>) {
    val renderedUri: Uri? get() = parts[CapturePart.RENDERED]
    val videoUri: Uri? get() = parts[CapturePart.VIDEO]
    val metaUri: Uri? get() = parts[CapturePart.META]
    val hasRaw: Boolean get() = CapturePart.RAW in parts || CapturePart.RAW_VIDEO in parts
    val phonePhoto: Boolean get() = CapturePart.PHONE in parts
    val csv: Boolean get() = CapturePart.CSV in parts
}

/** A capture with no picture left to open (only its sidecar, maybe a phone photo): it can only be deleted. */
fun isDamaged(item: CaptureItem): Boolean =
    listOf(CapturePart.RENDERED, CapturePart.RAW, CapturePart.VIDEO, CapturePart.RAW_VIDEO).none { it in item.parts }

/** A text file saved by [CaptureStore.saveText]: its Uri and the name it got (the store renames a name already taken). */
data class SavedText(val uri: Uri, val name: String)

/** "video" when the capture has an MP4 or a `.trv` (a video whose MP4 was lost keeps its raw frames), else "photo". */
fun captureKind(parts: Set<CapturePart>): String =
    if (CapturePart.VIDEO in parts || CapturePart.RAW_VIDEO in parts) "video" else "photo"

/** A read handle for the raw video reader; closing it releases the file descriptor (the reader never does). */
interface SeekableHandle : SeekableInput, Closeable

/**
 * An MP4 being recorded. [fd] is open for writing (the encoder's muxer takes it), [rawOut] is the `.trv` stream when raw is on.
 * [finish] closes both and keeps what is whole: [keepVideo] publishes the MP4 (else it is deleted), [keepRaw] the `.trv`
 * (else deleted; a raw stream that fails to close is not kept either). When anything is kept, [meta] is written as the
 * sidecar, last, so a capture only shows in the list when complete; when nothing is, no meta is written. A sidecar that
 * cannot be written never costs the files: they stay and [finish] throws [SidecarException]. A second call does nothing.
 */
interface VideoTarget {
    val fd: FileDescriptor
    val rawOut: OutputStream?
    fun finish(meta: String, keepVideo: Boolean, keepRaw: Boolean)
}

/** [VideoTarget.finish] kept the files but could not write their sidecar. */
class SidecarException(cause: Throwable) : IOException("settings file not written: ${cause.message}", cause)

/**
 * Video files left by a recording that never finished (the app was killed or crashed): an `.mp4` and/or `.trv` of the
 * app's own with no sidecar (still pending in MediaStore, so nothing else sees them).
 */
data class Leftover(val stem: String, val video: Boolean, val raw: Boolean)

/**
 * Where captures live. The phone implementation is [MediaStoreCaptureStore]; tests use a plain-file fake. A capture is
 * listed only once its `.json` exists, so the sidecar is always written last.
 */
interface CaptureStore {
    /**
     * `HeatBlend_yyyyMMdd_HHmmss`, with `_2`, `_3`... when any file of that stem already exists in the store or the stem
     * was given out before (a photo and a video in one second: the first may not have written its files yet).
     */
    fun newStem(now: Long): String

    /**
     * Saves a photo: rendered JPEG, raw `.tir` (null when raw is off), optional phone photo, optional difference
     * reference `_ref.tir` ([refRaw]), then the sidecar [meta]. All or nothing: every part stays pending until all are
     * written, then they are published, the sidecar last; a failure deletes them all and rethrows. What a killed app
     * leaves goes with [removeStrayPhotos].
     */
    fun savePhoto(stem: String, jpeg: ByteArray, raw: ByteArray?, meta: String, phoneJpeg: ByteArray?, refRaw: ByteArray? = null)

    /** Starts a video: the MP4 is pending (invisible to other apps) until [VideoTarget.finish]. [raw] opens the `.trv` stream. */
    fun openVideo(stem: String, raw: Boolean): VideoTarget

    /**
     * Saves a text file (CSV export) under [name] in the documents folder; returns its Uri (for the share sheet) and
     * the name it was saved under (MediaStore makes a taken name "x (1).csv").
     */
    fun saveText(name: String, mime: String, text: String): SavedText

    /** All complete captures, newest first. */
    fun list(): List<CaptureItem>

    fun open(item: CaptureItem, part: CapturePart): InputStream

    /** Random-access read of a part (the `.trv` for the gallery's raw video reader); the caller closes the handle. */
    fun openSeekable(item: CaptureItem, part: CapturePart): SeekableHandle

    /**
     * Deletes every part of the capture; false if any part could not be deleted. The sidecar goes last and only when the
     * others are gone, so the capture stays listed and the delete can be tried again.
     */
    fun delete(item: CaptureItem): Boolean

    fun freeBytes(): Long

    /** Deletes the parts of photos whose saving never finished (the app was killed); not those this store is saving. How many. */
    fun removeStrayPhotos(): Int

    /** Unfinished recordings ([Leftover]); the crash-recovery sweep settles each one with [settleLeftover]. */
    fun leftovers(): List<Leftover>

    /** Random-access read of a leftover's `.trv` (to count its whole frames); the caller closes the handle. */
    fun openLeftoverRaw(stem: String): SeekableHandle

    /**
     * Settles a leftover: the MP4 is always deleted (the muxer never wrote its index, so it does not play); with [meta]
     * the `.trv` is published and [meta] written as its sidecar, without it the `.trv` is deleted too.
     */
    fun settleLeftover(stem: String, meta: String?)

    /** Uris to hand to the share sheet; the phone implementation returns content Uris, the fake file Uris. */
    fun shareUris(item: CaptureItem, parts: List<CapturePart>): List<Uri>
}

/** The stems a store has given out since it was made; each only once ([CaptureStore.newStem]). Thread safe. */
class StemReserve {
    private val given = HashSet<String>()

    /** Whether this store gave [stem] out: its files may be on their way. */
    @Synchronized
    operator fun contains(stem: String) = stem in given

    @Synchronized
    fun next(now: Long, taken: (String) -> Boolean): String = CaptureNames.newStem(now, given, taken).also { given += it }
}

/** The parts a photo can have, in the order they are written and published: the sidecar last. */
val PHOTO_PARTS = listOf(CapturePart.RAW, CapturePart.RENDERED, CapturePart.PHONE, CapturePart.REF, CapturePart.META)

/** Naming rules shared by every store, so the fake and the phone agree. */
object CaptureNames {
    private const val PREFIX = "HeatBlend_"
    private fun fmt() = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)

    /** First free stem for [now], not in [given]; [taken] says whether a full file name exists in the store. */
    fun newStem(now: Long, given: Set<String>, taken: (String) -> Boolean): String {
        val base = PREFIX + fmt().format(Date(now))
        var stem = base
        var n = 2
        while (stem in given || CapturePart.entries.any { taken(stem + it.suffix) }) stem = "${base}_${n++}"
        return stem
    }

    /** Capture time in ms from a stem (a `_n` tail is ignored), or null if it is not one of ours. */
    fun timeOf(stem: String): Long? {
        if (!stem.startsWith(PREFIX)) return null
        return fmt().parse(stem.substring(PREFIX.length), ParsePosition(0))?.time
    }

    /** The part a file name is, and its stem; the longest suffix wins so `_phone.jpg` is not read as `.jpg`. */
    fun split(fileName: String): Pair<String, CapturePart>? {
        val part = CapturePart.entries.sortedByDescending { it.suffix.length }.firstOrNull { fileName.endsWith(it.suffix) } ?: return null
        return fileName.removeSuffix(part.suffix) to part
    }
}
