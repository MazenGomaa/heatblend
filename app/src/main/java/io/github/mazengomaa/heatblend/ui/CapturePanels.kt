package io.github.mazengomaa.heatblend.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.mazengomaa.heatblend.capture.CaptureItem
import io.github.mazengomaa.heatblend.capture.ShareOption
import io.github.mazengomaa.heatblend.capture.ShareSet
import io.github.mazengomaa.heatblend.capture.isDamaged
import io.github.mazengomaa.heatblend.gallery.CaptureInfo

// The gallery's info card, and what it shares with an open capture: the share choices and the question before deleting.

internal val DAMAGED_RED = Color(0xFFC62828)

/** What is open over the gallery or an open capture. */
internal enum class Over { Info, Share, Delete }

/** The share panel's title for one capture. */
internal fun shareTitle(item: CaptureItem) = "Share this ${if (item.kind == "video") "video" else "photo"}"

/** The info card of the capture [key]; [load] reads its files (not on the main thread). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun InfoPanel(key: String, load: suspend () -> CaptureInfo, onClose: () -> Unit) {
    var info by remember(key) { mutableStateOf<CaptureInfo?>(null) }
    LaunchedEffect(key) { info = load() }
    val card = info
    BottomPanel(card?.title ?: "Loading…", onClose) {
        if (card == null) return@BottomPanel
        if (card.temps.isNotEmpty()) {
            FlowRow(Modifier.padding(bottom = 10.dp), Arrangement.spacedBy(24.dp), Arrangement.spacedBy(6.dp)) {
                for ((label, value) in card.temps) Column(Modifier.semantics(mergeDescendants = true) { }) {
                    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val color = when (label) { "Hottest" -> HOT_TEXT; "Coldest" -> COLD_TEXT; else -> Color.Unspecified }
                    Text(value, style = MaterialTheme.typography.titleLarge, color = color)
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val beside = maxWidth >= 300.dp * LocalDensity.current.fontScale
            Column(verticalArrangement = Arrangement.spacedBy(if (beside) 10.dp else 8.dp)) {
                for ((label, value) in card.lines) {
                    val name = @Composable { m: Modifier ->
                        Text(label, m, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    val text = @Composable { m: Modifier -> Text(value, m, style = MaterialTheme.typography.bodyMedium) }
                    val line = Modifier.fillMaxWidth().semantics(mergeDescendants = true) { }
                    if (beside) Row(line, Arrangement.spacedBy(8.dp)) { name(Modifier.weight(0.32f)); text(Modifier.weight(0.68f)) }
                    else Column(line) { name(Modifier); text(Modifier) }
                }
            }
        }
    }
}

/** The ways to share, a line each; [onCsv] adds the open capture's readings (null: not offered; grey until [csvEnabled]). */
@Composable
internal fun SharePanel(
    title: String, options: List<ShareOption>, onPick: (ShareSet) -> Unit, onCsv: (() -> Unit)?, csvEnabled: Boolean = true, onClose: () -> Unit,
) {
    BottomPanel(title, onClose) {
        options.forEachIndexed { i, o ->
            if (i > 0) HorizontalDivider()
            ShareLine(if (o.set == ShareSet.Pictures) ToolIcons.Gallery else ToolIcons.Raw, o.title, o.detail) { onPick(o.set) }
        }
        if (onCsv != null) {
            if (options.isNotEmpty()) HorizontalDivider()
            ShareLine(ToolIcons.Log, "Readings as CSV", "The frame shown", csvEnabled, onCsv)
        }
    }
}

@Composable
private fun ShareLine(icon: ImageVector, title: String, detail: String, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().alpha(if (enabled) 1f else DISABLED_ALPHA).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp).padding(vertical = 10.dp),
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, Modifier.size(24.dp), tint = colors.primary)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}

/** The question before [items] are deleted: its title and its text. */
internal fun deleteText(items: List<CaptureItem>): Pair<String, String> {
    val damaged = items.count(::isDamaged)
    val videos = items.count { !isDamaged(it) && it.kind == "video" }
    val photos = items.size - damaged - videos
    val raw = items.any { it.hasRaw }
    if (items.size == 1) {
        val kind = if (damaged == 1) "damaged capture" else if (videos == 1) "video" else "photo"
        return "Delete this $kind?" to "It is removed from the phone${if (raw) " with its raw data" else ""} and cannot be brought back."
    }
    fun count(n: Int, what: String) = if (n == 0) null else "$n $what${if (n == 1) "" else "s"}"
    val counts = listOfNotNull(count(photos, "photo"), count(videos, "video"), count(damaged, "damaged capture"))
    val all = if (counts.size == 1) counts[0] else counts.dropLast(1).joinToString(", ") + " and " + counts.last()
    return "Delete ${items.size} captures?" to
        "$all${if (raw) ", with their raw data" else ""}. They are removed from the phone and cannot be brought back."
}

/** Asks once for all of [items]. */
@Composable
internal fun DeleteDialog(items: List<CaptureItem>, onDelete: () -> Unit, onDismiss: () -> Unit) {
    val (title, text) = deleteText(items)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            Button(onClick = onDelete, colors = ButtonDefaults.buttonColors(containerColor = DAMAGED_RED, contentColor = Color.White)) {
                Text(if (items.size == 1) "Delete" else "Delete ${items.size}")
            }
        },
        dismissButton = { OutlinedButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/**
 * Starts a share sheet. A phone with nothing to receive it is ignored (the chooser itself says so); one that refuses it
 * (too many files for one message between apps) goes to [onFailed] with what to say.
 */
internal fun startShare(ctx: Context, intent: Intent, onFailed: (String) -> Unit) {
    try {
        ctx.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
    } catch (_: RuntimeException) {
        onFailed("Could not share: select fewer captures")
    }
}
