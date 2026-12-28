package io.github.mazengomaa.heatblend.gallery

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.capture.CaptureItem
import io.github.mazengomaa.heatblend.capture.CapturePart
import io.github.mazengomaa.heatblend.capture.CaptureStore
import io.github.mazengomaa.heatblend.capture.ShareSet
import io.github.mazengomaa.heatblend.capture.sendIntent
import io.github.mazengomaa.heatblend.capture.shareFiles
import io.github.mazengomaa.heatblend.capture.shareSheet
import io.github.mazengomaa.heatblend.core.CaptureMeta
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.RangeMode
import io.github.mazengomaa.heatblend.core.SavedCalibration
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.core.displayHeight
import io.github.mazengomaa.heatblend.core.displayWidth
import io.github.mazengomaa.heatblend.core.toDisplay
import io.github.mazengomaa.heatblend.live.DrawKind
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.live.PANEL_INTERVAL_MS
import io.github.mazengomaa.heatblend.live.Readings
import io.github.mazengomaa.heatblend.live.ToolList
import io.github.mazengomaa.heatblend.log.AppLog
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** How a gallery item opens: in the app's viewer (it has raw data), in another app (no raw), or not at all (damaged), or not now (deleting). */
sealed interface OpenResult {
    object Viewer : OpenResult
    class External(val intent: Intent) : OpenResult
    object Damaged : OpenResult
    object Busy : OpenResult
}

const val DAMAGED = "Damaged"

/**
 * The in-app gallery: every complete capture, newest first, with thumbnails, selecting, delete, and the viewer that
 * re-measures photos and raw videos ([ViewerModel]).
 *
 * The first list waits for the crash-recovery sweep ([CameraRuntime.recoverySweep]), so a recording cut short shows
 * as its recovered raw video, never as half-written files. Thumbnails are made on Dispatchers.IO, one at a time, when
 * a cell first shows, and kept in memory per stem: the rendered JPEG decoded small (inSampleSize); a capture without
 * one (a raw video) is rendered from its first raw frame with its saved palette and the app's Noise filter and Detail
 * boost switches (made again when they changed); an MP4 without raw uses the video's first frame.
 */
class GalleryViewModel internal constructor(
    app: Application,
    private val store: CaptureStore,
    private val log: AppLog,
    private val sweep: Job?,
    private val calibrations: () -> Map<Gain, SavedCalibration>,
    private val settings: () -> LiveSettings,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : AndroidViewModel(app) {
    constructor(app: Application) : this(app, CameraRuntime.get(app))

    private constructor(app: Application, rt: CameraRuntime) :
        this(app, rt.captureStore, rt.log, rt.recoverySweep, { rt.calibrations.value }, { rt.settings.value })

    private val ctx = app.applicationContext

    /** The captures, newest first; null until the first list is done. A refresh keeps the old list until the new one. */
    var items by mutableStateOf<List<CaptureItem>?>(null)
        private set

    /** A short message under the title (a failed delete, a damaged item, no app for a video); null = none. */
    var message by mutableStateOf<String?>(null)

    /** Several captures are being picked ([selected]); kept here so turning the phone keeps it. */
    var selecting by mutableStateOf(false)
        private set

    /** The stems picked; always of listed captures. */
    var selected by mutableStateOf<Set<String>>(emptySet())
        private set
    val selectedItems: List<CaptureItem> get() = items.orEmpty().filter { it.stem in selected }

    /** From a [delete] until the list is read again: selecting, opening, sharing and another delete do nothing. */
    var busy by mutableStateOf(false)
        private set
    private var listings = 0 // main thread only: lists started, and the newest one shown (an older one ending later is dropped)
    private var listingShown = 0

    /** The videos' lengths (ms) by stem, filled with the thumbnails; none for a video that saved no length. */
    val lengths = mutableStateMapOf<String, Long>()

    /** Thumbnails by stem, filled as they are made; the least recently shown leave when [thumbCache] is full. */
    val thumbs = mutableStateMapOf<String, Bitmap>()
    private val thumbCache = ThumbCache<Bitmap>(THUMB_CACHE_BYTES) { it.byteCount } // main thread only
    private val thumbFilters = HashMap<String, Pair<Boolean, Boolean>?>() // main thread only: the switches each thumbnail was made with
    private val pending = HashSet<String>() // main thread only: stems asked for and not made yet
    private val thumbQueue = Channel<CaptureItem>(Channel.UNLIMITED)

    /** The capture open in the viewer; null when none. */
    var viewer by mutableStateOf<ViewerModel?>(null)
        private set

    init {
        viewModelScope.launch(io) { for (item in thumbQueue) makeThumb(item) }
    }

    /** Lists the store again (on opening the gallery and after a delete); logs `gallery_open` when [opened]. */
    fun refresh(opened: Boolean = false) {
        viewModelScope.launch {
            val list = readList()
            if (opened) log.event("gallery_open", mapOf("count" to list.getOrNull()?.size, "error" to list.exceptionOrNull()?.toString()))
        }
    }

    /** Reads the list and shows it; a capture that is gone is no longer selected. */
    private suspend fun readList(): Result<List<CaptureItem>> {
        sweep?.join()
        val n = ++listings
        val list = withContext(io) { runCatching { store.list() } }
        if (n < listingShown) return list
        listingShown = n
        list.onSuccess { new ->
            items = new
            selected = selected intersect new.mapTo(HashSet()) { it.stem }
        }.onFailure { message = "Could not read the captures: ${it.message}" }
        return list
    }

    /** Test hook (screenshots, on the test's main thread): lists and makes every thumbnail before returning. */
    internal fun loadNow() {
        val list = store.list()
        items = list
        val s = settings()
        for (item in list) {
            lengthOf(item)?.let { lengths[item.stem] = it }
            runCatching { thumbnail(item, s) }.getOrNull()?.let { keepThumb(item, it, s) }
        }
    }

    /** The switches [item]'s thumbnail depends on; null when it is not made from raw. */
    private fun filtersFor(item: CaptureItem, s: LiveSettings): Pair<Boolean, Boolean>? =
        if (item.hasRaw && CapturePart.RENDERED !in item.parts) s.noiseFilter to s.detailBoost else null

    /** A cell showed: make its thumbnail if it is not cached (as the filter switches are now) or on its way. Main thread. */
    fun requestThumb(item: CaptureItem) {
        if (item.stem in thumbs && thumbFilters[item.stem] == filtersFor(item, settings())) {
            thumbCache.touch(item.stem)
            return
        }
        if (!pending.add(item.stem)) return
        thumbQueue.trySend(item)
    }

    /** Main thread: [b], made with [s], into the cache; what the cache drops for it leaves [thumbs] (and is made again when shown). */
    private fun keepThumb(item: CaptureItem, b: Bitmap, s: LiveSettings) {
        val stem = item.stem
        for (gone in thumbCache.put(stem, b)) thumbs.remove(gone)
        if (stem in thumbCache) thumbs[stem] = b
        thumbFilters[stem] = filtersFor(item, s)
    }

    private suspend fun makeThumb(item: CaptureItem) {
        val s = settings()
        val length = lengthOf(item)
        val b = runCatching { thumbnail(item, s) }.getOrNull()
        withContext(Dispatchers.Main) {
            pending.remove(item.stem)
            if (length != null) lengths[item.stem] = length
            if (b != null) keepThumb(item, b, s)
        }
    }

    /** A video's saved length (ms); null for a photo or when none was saved. */
    private fun lengthOf(item: CaptureItem): Long? =
        if (item.kind == "video") CaptureViewer.readMeta(store, item).durationMs.takeIf { it > 0 } else null

    private fun thumbnail(item: CaptureItem, s: LiveSettings): Bitmap? {
        if (CapturePart.RENDERED in item.parts) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            store.open(item, CapturePart.RENDERED).use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= THUMB_PX) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.RGB_565 }
            return store.open(item, CapturePart.RENDERED).use { BitmapFactory.decodeStream(it, null, opts) }
        }
        if (item.hasRaw) {
            // Only the records the loop below can reach are indexed, not the whole video.
            CaptureViewer.open(store, item, maxFrames = MAX_BLANK_TRIES) { null }.use { v ->
                var i = 0
                // The first frame that is not blank (a video may start on one).
                while (i < v.frameCount) {
                    v.seek(i)
                    val o = ViewerOptions.of(v.meta).filteredAs(s)
                    if (v.render(o, savedTools(v.meta), withProfile = false) != null) return oriented(v.pixels, v.meta)
                    i++
                    if (i >= MAX_BLANK_TRIES) break
                }
            }
            return null
        }
        val video = item.videoUri ?: return null
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(ctx, video)
            val f = r.getFrameAtTime(0) ?: return null
            val k = THUMB_PX.toFloat() / maxOf(f.width, f.height)
            if (k >= 1f) return f
            return Bitmap.createScaledBitmap(f, (f.width * k).toInt().coerceAtLeast(1), (f.height * k).toInt().coerceAtLeast(1), true)
                .also { if (it !== f) f.recycle() }
        } finally {
            runCatching { r.release() }
        }
    }

    /** The sensor-order [pixels] turned as the capture was saved. */
    private fun oriented(pixels: IntArray, meta: CaptureMeta): Bitmap {
        val o = meta.orientation
        val dw = o.displayWidth()
        val out = IntArray(W * H)
        val p = IntArray(2)
        for (y in 0 until H) for (x in 0 until W) {
            o.toDisplay(x, y, p)
            out[p[1] * dw + p[0]] = pixels[y * W + x]
        }
        return Bitmap.createBitmap(out, dw, o.displayHeight(), Bitmap.Config.ARGB_8888)
    }

    /**
     * Opens [item]: with raw data in the viewer (then show the Viewer screen), an MP4 or JPEG without raw in another app
     * ([OpenResult.External]: the caller starts the intent), a damaged item not at all (a message says so),
     * nothing while deleting. Main thread.
     */
    fun open(item: CaptureItem): OpenResult {
        if (busy) return OpenResult.Busy
        if (item.hasRaw) {
            viewer?.close()
            viewer = ViewerModel(item, store, log, calibrations, settings, viewModelScope)
            return OpenResult.Viewer
        }
        val uri = item.videoUri ?: item.renderedUri
        if (uri == null) {
            message = "$DAMAGED capture: nothing left to open; Delete removes it"
            log.event("viewer_open", mapOf("stem" to item.stem, "kind" to item.kind, "ok" to false, "error" to "damaged"))
            return OpenResult.Damaged
        }
        val mime = if (item.videoUri != null) CapturePart.VIDEO.mime else CapturePart.RENDERED.mime
        log.event("viewer_open", mapOf("stem" to item.stem, "kind" to item.kind, "external" to true))
        return OpenResult.External(viewIntent(uri, mime))
    }

    /** Another app could not open it (none installed for the type). */
    fun onExternalFailed(e: Exception) {
        message = "No app on the phone opens this file"
        log.event("viewer_open_failed", mapOf("error" to e.toString()))
    }

    /** Closes the viewer (Back from the Viewer screen). */
    fun closeViewer() {
        viewer?.close()
        viewer = null
    }

    /** One share sheet for [items] as [set] (null and a message when nothing is left to send); logged. Main thread. */
    fun share(items: List<CaptureItem>, set: ShareSet): Intent? = if (busy) null else shareCaptures(store, log, items, set) { message = it }

    /** What the info card says of [item]. */
    suspend fun info(item: CaptureItem): CaptureInfo = withContext(io) { readCaptureInfo(store, item) }

    /** Starts selecting, with [item] when a long press on it did. Main thread, as all of the selection. */
    fun startSelecting(item: CaptureItem? = null) {
        if (busy) return
        selecting = true
        selected = setOfNotNull(item?.stem)
    }

    fun toggle(item: CaptureItem) {
        if (busy || !selecting) return
        selected = if (item.stem in selected) selected - item.stem else selected + item.stem
    }

    fun selectAll() {
        if (busy || !selecting) return
        selected = items.orEmpty().mapTo(LinkedHashSet()) { it.stem }
    }

    fun endSelecting() {
        if (!busy) clearSelection()
    }

    private fun clearSelection() {
        selecting = false
        selected = emptySet()
    }

    /** Closes the viewer and deletes its capture (after the screen's confirm); then show the gallery. Main thread. */
    fun deleteOpen() {
        val v = viewer ?: return
        closeViewer()
        delete(listOf(v.item), closing = v)
    }

    /**
     * Deletes every part of [items] (after the screen's confirm), one capture after the other, then lists again.
     * Selecting ends when all are gone; what could not be deleted stays selected, and a message says so. Main thread.
     */
    fun delete(items: List<CaptureItem>) = delete(items, closing = null)

    /** [closing]: a closed viewer whose file must be released first. */
    private fun delete(items: List<CaptureItem>, closing: ViewerModel?) {
        if (busy || items.isEmpty()) return
        busy = true
        viewModelScope.launch {
            try {
                closing?.awaitClosed()
                val failed = HashSet<String>()
                for (item in items) {
                    val ok = withContext(io) { runCatching { store.delete(item) }.getOrDefault(false) }
                    log.event("capture_delete", mapOf("stem" to item.stem, "ok" to ok))
                    if (!ok) {
                        failed += item.stem
                        continue
                    }
                    thumbs.remove(item.stem)
                    thumbCache.remove(item.stem)
                    lengths.remove(item.stem)
                }
                message = when {
                    failed.isEmpty() -> null
                    selecting -> "Could not delete ${failed.size} of ${items.size}: still selected"
                    else -> "Could not delete every file of ${failed.joinToString(", ")}"
                }
                if (failed.isEmpty()) clearSelection() else if (selecting) selected = failed
                readList()
            } finally {
                busy = false
            }
        }
    }

    override fun onCleared() {
        viewer?.close()
        thumbQueue.close()
        super.onCleared()
    }

    private companion object {
        /** A thumbnail's longest side, about (px). */
        const val THUMB_PX = 256

        /** About 140 photo thumbnails (115 KB each at 256 px, RGB 565). */
        const val THUMB_CACHE_BYTES = 16L * 1024 * 1024

        /** A raw video whose first frames are blank: how many to try for a thumbnail. */
        const val MAX_BLANK_TRIES = 25

        fun viewIntent(uri: Uri, mime: String) = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

/**
 * One capture open in the viewer. Its [CaptureViewer] lives in one coroutine on Dispatchers.Default (the renderer is
 * not thread-safe), started here and cancelled by [close]. The main thread only sets the wanted state ([options],
 * [tools], seek, play) and wakes that coroutine; it renders into the back one of two reused bitmaps and swaps them on
 * the main thread, as the live view does, so nothing is allocated per frame on the main thread.
 *
 * Playback follows the saved frame times ([PlaybackClock]); the picture, its markers and [frameTick] change every
 * frame (read only in the draw block), the panel readings, position and time every [PANEL_INTERVAL_MS] while playing.
 */
class ViewerModel internal constructor(
    val item: CaptureItem,
    private val store: CaptureStore,
    private val log: AppLog,
    private val calibrations: () -> Map<Gain, SavedCalibration>,
    private val settings: () -> LiveSettings,
    parent: CoroutineScope,
    /** Opens the capture (blocking file work, run on IO); a test swaps it to hold the open or watch the close. */
    private val opener: (CaptureStore, CaptureItem, (Gain) -> SavedCalibration?) -> CaptureViewer =
        { s, i, c -> CaptureViewer.open(s, i, currentCalibration = c) },
) {
    private val scope = CoroutineScope(parent.coroutineContext + Job(parent.coroutineContext[Job]))
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** The sidecar (defaults until loaded or when unreadable). */
    var meta by mutableStateOf(CaptureMeta(kind = item.kind, stem = item.stem))
        private set

    /** Why the capture could not be shown; null while fine. */
    var error by mutableStateOf<String?>(null)
        private set

    var hasPicture by mutableStateOf(false)
        private set

    var frameCount by mutableIntStateOf(1)
        private set

    /** The frame and its time (ns) as last published (every frame when paused, at panel rate while playing). */
    var position by mutableIntStateOf(0)
        private set
    var positionNs by mutableLongStateOf(0L)
        private set
    var durationNs by mutableLongStateOf(0L)
        private set

    var playing by mutableStateOf(false)
        private set
    @Volatile private var playWanted = false

    val isVideo: Boolean get() = item.kind == "video"

    private val seekTo = AtomicInteger(-1)
    private val stepBy = AtomicInteger(0)

    private var _options = mutableStateOf<ViewerOptions?>(null)

    /** The display choices (null until the capture is loaded). Main thread; a change re-renders. */
    var options: ViewerOptions?
        get() = _options.value
        set(v) { _options.value = v; wantedOptions = v; wake.trySend(Unit) }
    @Volatile private var wantedOptions: ViewerOptions? = null

    private var _tools = mutableStateOf(ToolList())

    /** The tools (the saved ones first, then the user's edits). Main thread; a change re-renders. */
    var tools: ToolList
        get() = _tools.value
        private set(v) { _tools.value = v; wantedTools = v; wake.trySend(Unit) }
    @Volatile private var wantedTools = ToolList()

    /** What a drag from an empty part of the picture draws. */
    var drawKind by mutableStateOf(DrawKind.Spot)

    /** The share sheet to start (Share, or after a CSV export); the screen starts it and calls [shareStarted]. Main thread. */
    var pendingShare by mutableStateOf<Intent?>(null)
        private set

    /** "Saved Documents/HeatBlend/x.csv" or why the export or a share failed; null = none. Main thread. */
    var csvMessage by mutableStateOf<String?>(null)
    private val csvRequest = java.util.concurrent.atomic.AtomicBoolean(false)

    fun shareStarted() { pendingShare = null }

    /** Shares this capture as [set]. Main thread. */
    fun share(set: ShareSet) {
        csvMessage = null
        pendingShare = shareCaptures(store, log, listOf(item), set) { csvMessage = it }
    }

    /** What the info card says of this capture. */
    suspend fun info(): CaptureInfo = withContext(Dispatchers.IO) { readCaptureInfo(store, item) }

    /** Exports the frame shown as CSV (with the chosen calibration, flatten and unit), then offers to share it. */
    fun exportCsv() {
        csvRequest.set(true)
        wake.trySend(Unit)
    }

    /** Render coroutine: the requested CSV of [v]'s frame, saved through the store, then offered to share. */
    private suspend fun csvNow(v: CaptureViewer, o: ViewerOptions, t: ToolList) {
        val msg: String
        var share: Intent? = null
        try {
            val f = v.csv(item.stem, o, t)
            val saved = withContext(Dispatchers.IO) { store.saveText(f.name, CapturePart.CSV.mime, f.text) }
            log.event("csv_export", mapOf("stem" to item.stem, "name" to saved.name, "rows" to H, "cols" to W, "unit" to f.unit.name, "ok" to true))
            msg = "Saved Documents/HeatBlend/${saved.name}"
            share = Intent.createChooser(sendIntent(listOf(saved.uri), listOf(CapturePart.CSV.mime)), "Send ${saved.name}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.event("csv_export", mapOf("stem" to item.stem, "ok" to false, "error" to e.toString()))
            withContext(Dispatchers.Main) { csvMessage = "Could not export the CSV: ${e.message}" }
            return
        }
        withContext(Dispatchers.Main) {
            csvMessage = msg
            pendingShare = share
        }
    }

    private val buffers = arrayOf(newBitmap(), newBitmap())
    @Volatile private var front = 0

    /** The picture to draw (sensor order). Read it together with [frameTick]. */
    val bitmap: Bitmap get() = buffers[front]
    private val _frameTick = mutableIntStateOf(0)
    val frameTick: State<Int> = _frameTick
    private val _markers = mutableStateOf<Readings?>(null)

    /** Every frame's readings, for the markers and tool labels; read only inside a draw block. */
    val markers: State<Readings?> = _markers

    /** The readings for the panels (throttled while playing). */
    var panelReadings by mutableStateOf<Readings?>(null)
        private set

    init {
        scope.launch(Dispatchers.Default) { run() }
    }

    /** The settings the picture's overlays and the readings panel follow: the saved orientation and markers, the chosen palette, unit and range. */
    fun viewSettings(): LiveSettings {
        val m = meta
        val o = options ?: ViewerOptions.of(m)
        return LiveSettings(
            orientation = m.orientation, showHot = m.markers.hot, showCold = m.markers.cold, showCentre = m.markers.centre,
            palette = o.palette, unit = o.unit, rangeMode = o.rangeMode,
        )
    }

    fun addTool(shape: Shape): Boolean {
        val n = tools.add(shape) ?: return false
        tools = n
        return true
    }

    fun moveTool(id: Int, dx: Int, dy: Int) { tools = tools.move(id, dx, dy) }

    fun removeTool(id: Int) { tools = tools.remove(id) }

    fun clearTools() { if (tools.tools.isNotEmpty()) tools = tools.clear() }

    /** Auto, or locked at the range the picture uses now (as "Manual" starts in the live view). */
    fun toggleRange() {
        val o = options ?: return
        if (o.rangeMode is RangeMode.Manual) { options = o.copy(rangeMode = RangeMode.Auto); return }
        val lock = _markers.value?.lockRange ?: return
        options = o.copy(rangeMode = lock)
    }

    fun togglePlay() {
        if (!playWanted && frameCount <= 1) return // nothing to play: the button stays on Play
        playWanted = !playWanted
        playing = playWanted
        wake.trySend(Unit)
    }

    fun pause() {
        playWanted = false
        playing = false
        wake.trySend(Unit)
    }

    /** Pauses and moves [d] frames. */
    fun step(d: Int) {
        playWanted = false
        playing = false
        stepBy.addAndGet(d)
        wake.trySend(Unit)
    }

    /** Jumps to frame [i] (the seek slider); playback goes on from there if it was playing. */
    fun seek(i: Int) {
        seekTo.set(i)
        position = i.coerceIn(0, maxOf(0, frameCount - 1))
        wake.trySend(Unit)
    }

    /** Stops the viewer's coroutine and releases its file (Back, or another capture opened). */
    fun close() = scope.cancel()

    /** After [close]: waits until the file is released. */
    suspend fun awaitClosed() = scope.coroutineContext[Job]!!.join()

    private suspend fun run() {
        // Held outside the IO block: a Back that lands just as the open finishes makes withContext throw after the file
        // was opened, and that viewer must still be closed.
        var opened: CaptureViewer? = null
        val v = try {
            withContext(Dispatchers.IO) { opener(store, item) { g -> calibrations()[g] }.also { opened = it } }
        } catch (e: CancellationException) {
            opened?.close() // closed before it was shown: not a failure, nothing to log
            throw e
        } catch (e: Exception) {
            log.event("viewer_open", mapOf("stem" to item.stem, "kind" to item.kind, "ok" to false, "error" to e.toString()))
            withContext(Dispatchers.Main) { error = "Could not open ${item.stem}: ${e.message ?: e.javaClass.simpleName}" }
            return
        }
        try {
            log.event("viewer_open", mapOf(
                "stem" to item.stem, "kind" to item.kind, "ok" to true, "frames" to v.frameCount, "durationMs" to v.durationNs / 1_000_000,
                "metaError" to v.meta.error.takeIf { it == CaptureViewer.UNREADABLE_SIDECAR },
            ))
            val start = ViewerOptions.of(v.meta).filteredAs(settings())
            val startTools = savedTools(v.meta)
            wantedOptions = start
            wantedTools = startTools
            withContext(Dispatchers.Main) {
                meta = v.meta
                frameCount = v.frameCount
                durationNs = v.durationNs
                if (v.frameCount == 0) error = "This video has no whole frame"
                _options.value = start
                _tools.value = startTools
            }
            if (v.frameCount > 0) loop(v) // nothing to show or play in a video cut before its first frame
        } finally {
            v.close()
        }
    }

    private suspend fun loop(v: CaptureViewer) {
        val clock = PlaybackClock(v::timeNs, v.frameCount)
        var playingNow = false
        var shownIndex = -1
        var shownOptions: ViewerOptions? = null
        var shownTools: ToolList? = null
        var lastPanelNs = Long.MIN_VALUE / 2
        var damagedRun = false // inside a run of corrupt frames: logged once at its first frame, cleared by a good one
        while (true) {
            scope.ensureActive()
            val now = SystemClock.elapsedRealtimeNanos()
            val seek = seekTo.getAndSet(-1)
            val step = stepBy.getAndSet(0)
            if (seek >= 0) {
                v.seek(seek)
                if (playingNow) clock.start(v.index, now)
            } else if (step != 0) {
                v.seek(v.index + step)
            }
            val want = playWanted
            if (want && !playingNow) {
                if (v.index >= v.frameCount - 1) v.seek(0) // from the start again once at the end
                clock.start(v.index, now)
            }
            if (want && v.frameCount <= 1) { // a one-frame video has nothing to play: back to Play
                playWanted = false
                withContext(Dispatchers.Main) { playing = false }
            }
            playingNow = want && v.frameCount > 1
            if (playingNow) v.advanceTo(clock.frameAt(v.index, now))
            val atEnd = playingNow && v.index >= v.frameCount - 1
            val o = wantedOptions ?: return
            val t = wantedTools
            if (v.index != shownIndex || o != shownOptions || t !== shownTools) {
                val panelDue = !playingNow || atEnd || now - lastPanelNs >= PANEL_INTERVAL_MS * 1_000_000
                if (panelDue) lastPanelNs = now
                var failed = false
                val r = try {
                    v.render(o, t, withProfile = panelDue)
                } catch (e: Exception) {
                    if (!damagedRun) log.event("viewer_error", mapOf("stem" to item.stem, "frame" to v.index, "error" to e.toString()))
                    failed = true
                    null
                }
                if (failed) {
                    damagedRun = true
                    withContext(Dispatchers.Main) { error = "Frame ${v.index + 1} is damaged" }
                } else if (damagedRun) {
                    damagedRun = false
                    withContext(Dispatchers.Main) { error = null }
                }
                shownIndex = v.index; shownOptions = o; shownTools = t
                publish(v, r, panelDue)
            }
            if (csvRequest.getAndSet(false)) csvNow(v, o, t)
            if (atEnd) {
                playWanted = false
                playingNow = false
                withContext(Dispatchers.Main) { playing = false }
            }
            val waitNs = if (playingNow) clock.waitNs(v.index, SystemClock.elapsedRealtimeNanos()) else -1
            if (waitNs < 0) wake.receive() else withTimeoutOrNull(maxOf(1L, waitNs / 1_000_000)) { wake.receive() }
        }
    }

    /** Render thread: the new picture into the back bitmap, then swapped in on the main thread with its readings. */
    private suspend fun publish(v: CaptureViewer, r: Readings?, panel: Boolean) {
        val index = v.index
        val timeNs = v.timeNs(index)
        if (r == null) {
            withContext(Dispatchers.Main) { position = index; positionNs = timeNs }
            return
        }
        val back = 1 - front
        buffers[back].setPixels(v.pixels, 0, W, 0, 0, W, H)
        withContext(Dispatchers.Main) {
            front = back
            _markers.value = r
            if (panel || panelReadings == null) {
                panelReadings = r
                position = index
                positionNs = timeNs
            }
            hasPicture = true
            _frameTick.intValue++
        }
    }

    private companion object {
        fun newBitmap(): Bitmap = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
    }
}

/**
 * One share sheet for [items] as [set], logged as `share` (`count`, `set`, `files`); null when nothing is left to send, with
 * the reason through [onMessage].
 */
private fun shareCaptures(store: CaptureStore, log: AppLog, items: List<CaptureItem>, set: ShareSet, onMessage: (String) -> Unit): Intent? {
    val files = shareFiles(items, set)
    fun logged(ok: Boolean, error: Exception? = null) = log.event("share", buildMap {
        put("count", files.size)
        put("set", set.name)
        put("files", files.sumOf { it.second.size })
        put("ok", ok)
        if (error != null) put("error", error.toString())
    })
    val intent = try {
        shareSheet(store, files, if (files.size == 1) "Send ${files[0].first.stem}" else "Send ${files.size} captures")
    } catch (e: Exception) {
        logged(false, e)
        onMessage("Could not share: ${e.message}")
        return null
    }
    logged(intent != null)
    if (intent == null) onMessage("Nothing left to share")
    return intent
}
