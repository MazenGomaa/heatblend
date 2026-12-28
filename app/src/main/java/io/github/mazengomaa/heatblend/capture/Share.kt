package io.github.mazengomaa.heatblend.capture

import android.content.ClipData
import android.content.Intent
import android.net.Uri

/**
 * The send intent for [uris] (with their [mimes]): ACTION_SEND for one, ACTION_SEND_MULTIPLE for more (any image type
 * when all are images, else any type), with read grants for every Uri (ClipData carries them to the receiving app).
 */
fun sendIntent(uris: List<Uri>, mimes: List<String>): Intent {
    require(uris.isNotEmpty() && uris.size == mimes.size)
    val clip = ClipData.newRawUri(null, uris[0]).also { c -> for (k in 1 until uris.size) c.addItem(ClipData.Item(uris[k])) }
    val send = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).setType(mimes[0]).putExtra(Intent.EXTRA_STREAM, uris[0])
    } else {
        val top = mimes.map { it.substringBefore('/') }.distinct().singleOrNull()
        Intent(Intent.ACTION_SEND_MULTIPLE).setType(if (top != null) "$top/*" else "*/*")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
    }
    send.clipData = clip
    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return send
}

/** One share sheet for all [files] ([shareFiles]) from [store]; null when none of them exists. */
fun shareSheet(store: CaptureStore, files: List<Pair<CaptureItem, List<CapturePart>>>, title: String): Intent? {
    val uris = ArrayList<Uri>()
    val mimes = ArrayList<String>()
    for ((item, parts) in files) {
        val found = store.shareUris(item, parts)
        val present = parts.filter { it in item.parts }
        uris += found
        mimes += if (present.size == found.size) present.map { it.mime } else List(found.size) { "application/octet-stream" }
    }
    if (uris.isEmpty()) return null
    return Intent.createChooser(sendIntent(uris, mimes), title)
}

/** What a selection of captures can be sent as: what any app shows, or every file. */
enum class ShareSet { Pictures, Everything }

/** One choice of the share panel; [detail] says what it holds and what is left out. */
class ShareOption(val set: ShareSet, val title: String, val detail: String)

/** The choices for [items], the simple one first; empty when there is nothing to send. */
fun shareOptions(items: List<CaptureItem>): List<ShareOption> = buildList {
    val whole = items.filterNot(::isDamaged)
    val damaged = items.size - whole.size
    val leftOut = if (damaged == 0) null else "$damaged ${if (damaged == 1) "is" else "are"} damaged: left out"

    val shown = shareFiles(items, ShareSet.Pictures)
    if (shown.isNotEmpty()) {
        val videos = shown.count { CapturePart.VIDEO in it.second }
        val counts = listOfNotNull(countText(shown.size - videos, "photo"), countText(videos, "video")).joinToString(", ")
        val none = whole.size - shown.size
        val noPicture = if (none == 0) null else "$none ${if (none == 1) "has" else "have"} no picture or video file: left out"
        add(ShareOption(ShareSet.Pictures, "Pictures and videos", listOfNotNull(counts, noPicture, leftOut).joinToString(". ")))
    }
    val raw = whole.count { it.hasRaw }
    if (raw > 0) {
        val some = if (raw == whole.size) null else "$raw of the ${whole.size} ${if (raw == 1) "has" else "have"} raw data"
        val detail = listOfNotNull("All files", some, leftOut).joinToString(". ") + if (some != null && leftOut == null) "." else ""
        add(ShareOption(ShareSet.Everything, "Everything, with raw data", detail))
    }
}

private fun countText(n: Int, what: String): String? = if (n == 0) null else "$n $what${if (n == 1) "" else "s"}"

/** The files sent of each of [items] for [set]; damaged captures and those with nothing for it are left out. */
fun shareFiles(items: List<CaptureItem>, set: ShareSet): List<Pair<CaptureItem, List<CapturePart>>> =
    items.filterNot(::isDamaged).map { item ->
        item to when (set) {
            ShareSet.Pictures -> listOfNotNull(listOf(CapturePart.VIDEO, CapturePart.RENDERED).firstOrNull { it in item.parts })
            ShareSet.Everything -> SEND_ORDER.filter { it in item.parts }
        }
    }.filter { it.second.isNotEmpty() }

/** Every part a capture can have: what shows it first, the settings file last. */
private val SEND_ORDER = listOf(
    CapturePart.RENDERED, CapturePart.VIDEO, CapturePart.RAW, CapturePart.RAW_VIDEO, CapturePart.REF, CapturePart.PHONE, CapturePart.META,
)
