package io.github.mazengomaa.heatblend.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.mazengomaa.heatblend.capture.CaptureItem
import io.github.mazengomaa.heatblend.capture.ShareSet
import io.github.mazengomaa.heatblend.capture.isDamaged
import io.github.mazengomaa.heatblend.capture.shareOptions
import io.github.mazengomaa.heatblend.gallery.DAMAGED
import io.github.mazengomaa.heatblend.gallery.GalleryViewModel
import io.github.mazengomaa.heatblend.gallery.OpenResult
import io.github.mazengomaa.heatblend.gallery.galleryDays
import io.github.mazengomaa.heatblend.gallery.lengthText
import java.text.SimpleDateFormat
import java.time.ZoneId
import java.util.Date
import java.util.Locale

/**
 * The in-app gallery: every capture as an upright picture under its day, newest first. A tap opens it: in the viewer when it
 * has raw data ([onOpenViewer]), in the phone's player or picture viewer when it has none, not at all when damaged (a
 * message says so). Select, or a long press, starts selecting: taps then pick, and the bar at the bottom has Info, Share
 * and Delete for what is picked; Back or the X ends it.
 */
@Composable
fun GalleryScreen(vm: GalleryViewModel, onBack: () -> Unit, onOpenViewer: () -> Unit) {
    val ctx = LocalContext.current
    LaunchedEffect(vm) { vm.refresh(opened = true) }
    var over by remember { mutableStateOf<Over?>(null) }
    val picked = vm.selectedItems
    LaunchedEffect(picked.isEmpty()) { if (picked.isEmpty()) over = null } // deleted, or gone from the phone
    BackHandler(enabled = vm.selecting) { vm.endSelecting() }

    val open: (CaptureItem) -> Unit = { item ->
        when (val r = vm.open(item)) {
            OpenResult.Viewer -> onOpenViewer()
            is OpenResult.External -> try { ctx.startActivity(r.intent) } catch (e: Exception) { vm.onExternalFailed(e) }
            OpenResult.Damaged -> Unit
            OpenResult.Busy -> Unit
        }
    }
    val share: (ShareSet) -> Unit = { set ->
        over = null
        vm.message = null
        vm.share(picked, set)?.let { intent -> startShare(ctx, intent) { vm.message = it } }
    }
    val panel = over.takeIf { picked.isNotEmpty() }
    Box(Modifier.fillMaxSize()) {
        val hidden = panel == Over.Info || panel == Over.Share // a dialog hides the screen by itself
        Column(Modifier.fillMaxSize().safeDrawingPadding().then(if (hidden) Modifier.clearAndSetSemantics { } else Modifier)) {
            TopBar(vm, onBack)
            val side = Modifier.padding(horizontal = SIDE_DP.dp)
            vm.message?.let { Text(it, side.padding(bottom = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
            val items = vm.items
            when {
                items == null -> Text("Loading…", side, style = MaterialTheme.typography.bodyMedium)
                items.isEmpty() -> Text("No photos or videos yet: take them with Photo and Video on the live view.", side, style = MaterialTheme.typography.bodyMedium)
                else -> Grid(vm, items, Modifier.weight(1f), open)
            }
            if (vm.selecting) {
                if (items.isNullOrEmpty()) Spacer(Modifier.weight(1f))
                val options = shareOptions(picked)
                BottomBar(
                    canShare = !vm.busy && options.isNotEmpty(), canInfo = !vm.busy && picked.size == 1, canDelete = !vm.busy && picked.isNotEmpty(),
                    onShare = { if (options.size == 1) share(options[0].set) else over = Over.Share },
                    onInfo = { over = Over.Info }, onDelete = { over = Over.Delete },
                )
            }
        }
        when (panel) {
            Over.Info -> picked.first().let { item -> InfoPanel(item.stem, { vm.info(item) }, onClose = { over = null }) }
            Over.Share -> {
                val title = if (picked.size == 1) shareTitle(picked[0]) else "Share ${picked.size} captures"
                SharePanel(title, shareOptions(picked), share, onCsv = null, onClose = { over = null })
            }
            Over.Delete -> DeleteDialog(picked, onDelete = { over = null; vm.delete(picked) }, onDismiss = { over = null })
            null -> Unit
        }
    }
}

/** The smallest a picture gets (dp): three across on an upright phone, more on a wider screen. */
private const val CELL_MIN_DP = 110

/** The space beside texts and buttons (dp); the pictures go to the edge. */
private const val SIDE_DP = 12

/** Back, the title and Select; while selecting the X, how many are picked and Select all (only "All" in a very narrow window). */
@Composable
private fun TopBar(vm: GalleryViewModel, onBack: () -> Unit) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    val n = vm.items?.size
    val narrow = maxWidth < 165.dp * LocalDensity.current.fontScale
    Row(
        Modifier.fillMaxWidth().padding(horizontal = SIDE_DP.dp, vertical = 8.dp),
        Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
    ) {
        val pad = PaddingValues(horizontal = 16.dp)
        if (vm.selecting) {
            RoundButton(ToolIcons.Close, "Stop selecting", vm::endSelecting)
            FitText("${vm.selected.size} selected", Modifier.weight(1f), MaterialTheme.typography.titleLarge)
            if (n != null && n > 0) OutlinedButton(onClick = vm::selectAll, Modifier.semantics { contentDescription = "Select all" }, contentPadding = pad) {
                Text(if (narrow) "All" else "Select all", softWrap = false)
            }
        } else {
            RoundButton(ToolIcons.Back, "Back", onBack)
            FitText(if (n == null) "Gallery" else "Gallery ($n)", Modifier.weight(1f), MaterialTheme.typography.titleLarge)
            if (n != null && n > 0) OutlinedButton(onClick = { vm.startSelecting() }, contentPadding = pad) { Text("Select", softWrap = false) }
        }
    }
}

@Composable
internal fun RoundButton(icon: ImageVector, name: String, onClick: () -> Unit) {
    OutlinedIconButton(onClick = onClick, Modifier.size(44.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) {
        Icon(icon, contentDescription = name, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun Grid(vm: GalleryViewModel, items: List<CaptureItem>, modifier: Modifier, onOpen: (CaptureItem) -> Unit) {
    val days = remember(items) { galleryDays(items, System.currentTimeMillis(), ZoneId.systemDefault()) }
    LazyVerticalGrid(
        GridCells.Adaptive(CELL_MIN_DP.dp), modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(3.dp), horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        for (day in days) {
            item(key = "day ${day.heading}", span = { GridItemSpan(maxLineSpan) }, contentType = "day") {
                Text(
                    day.heading, Modifier.padding(horizontal = SIDE_DP.dp, vertical = 8.dp).semantics { heading() },
                    style = MaterialTheme.typography.titleSmall,
                )
            }
            items(day.items, key = { it.stem }, contentType = { "capture" }) { item -> GalleryCell(vm, item) { onOpen(item) } }
        }
    }
}

/**
 * One capture. An upright picture fills the cell (a photo's caption strip, at its bottom, is cut off); one taken sideways is shown
 * whole. On it: a video's length, Raw, "Damaged", and while selecting the tick.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GalleryCell(vm: GalleryViewModel, item: CaptureItem, onOpen: () -> Unit) {
    LaunchedEffect(item.stem) { vm.requestThumb(item) }
    val colors = MaterialTheme.colorScheme
    val thumb = vm.thumbs[item.stem]
    val length = vm.lengths[item.stem]?.let(::lengthText)
    val damaged = isDamaged(item)
    val picked = item.stem in vm.selected
    val what = listOfNotNull(
        if (!vm.selecting) null else if (picked) "Selected" else "Not selected",
        if (damaged) DAMAGED else if (item.kind == "video") "Video" else "Photo", length, if (item.hasRaw) "raw data" else null,
    ).joinToString(", ")
    Box(
        Modifier.fillMaxWidth().aspectRatio(3f / 4f).background(Color.Black)
            .combinedClickable(
                onLongClickLabel = "Select", onLongClick = { if (vm.selecting) vm.toggle(item) else vm.startSelecting(item) },
                onClick = { if (vm.selecting) vm.toggle(item) else onOpen() },
            )
            .semantics {
                contentDescription = "${if (vm.selecting) "Select" else "Open"} ${item.stem}"
                stateDescription = what
            }
            .then(if (picked) Modifier.border(4.dp, colors.primary) else Modifier),
    ) {
        if (thumb != null) {
            val image = remember(thumb) { thumb.asImageBitmap() }
            val sideways = thumb.width > thumb.height
            Image(
                image, null, Modifier.fillMaxSize(), alignment = if (sideways) Alignment.Center else Alignment.TopCenter,
                contentScale = if (sideways) ContentScale.Fit else ContentScale.Crop,
            )
        }
        if (damaged) FitText(DAMAGED, Modifier.align(Alignment.Center).padding(8.dp), MaterialTheme.typography.labelLarge, colors.onSurfaceVariant)
        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(7.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                if (length != null) Mark {
                    Icon(ToolIcons.Play, contentDescription = null, Modifier.size(10.dp), tint = Color.White)
                    FitText(length, style = MaterialTheme.typography.labelMedium, color = Color.White)
                }
            }
            if (item.hasRaw) Mark { FitText("Raw", style = MaterialTheme.typography.labelMedium, color = colors.onSecondaryContainer) }
        }
        if (vm.selecting) Box(
            Modifier.align(Alignment.TopEnd).padding(7.dp).size(26.dp)
                .background(if (picked) colors.primary else Color.Black.copy(alpha = 0.4f), CircleShape)
                .then(if (picked) Modifier else Modifier.border(2.dp, Color.White, CircleShape)),
            Alignment.Center,
        ) { if (picked) Icon(ToolIcons.Check, contentDescription = null, Modifier.size(18.dp), tint = colors.onPrimary) }
    }
}

/** A small dark label on a picture. */
@Composable
private fun Mark(content: @Composable RowScope.() -> Unit) = Row(
    Modifier.background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(4.dp)).padding(horizontal = 5.dp, vertical = 2.dp),
    Arrangement.spacedBy(3.dp), Alignment.CenterVertically, content,
)

/** Share, Info and Delete for what is picked. */
@Composable
private fun BottomBar(canShare: Boolean, canInfo: Boolean, canDelete: Boolean, onShare: () -> Unit, onInfo: () -> Unit, onDelete: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(horizontal = SIDE_DP.dp, vertical = 8.dp),
        Arrangement.spacedBy(8.dp),
    ) {
        BarButton(ToolIcons.Share, "Share", canShare, onShare)
        BarButton(ToolIcons.Info, "Info", canInfo, onInfo)
        BarButton(ToolIcons.Bin, "Delete", canDelete, onDelete)
    }
}

@Composable
private fun RowScope.BarButton(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.weight(1f).heightIn(min = 52.dp).alpha(if (enabled) 1f else DISABLED_ALPHA).clip(RoundedCornerShape(16.dp))
            .background(colors.secondaryContainer).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 5.dp),
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = null, Modifier.size(20.dp), tint = colors.onSecondaryContainer)
        FitText(label, style = MaterialTheme.typography.labelMedium, color = colors.onSecondaryContainer)
    }
}

/** A capture's time as "2026-11-09 10:15:00" (local time). */
internal fun timeText(ms: Long): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(ms))
