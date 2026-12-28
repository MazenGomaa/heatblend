package io.github.mazengomaa.heatblend.ui

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// The controls every tool panel is built from (layout 3c): label left, control right, one button height.
// A control's tap area is not clipped, by itself or by its parent: Compose extends a small one to 48 dp only then. So the
// tap sits outside and the rounded shape (with the ripple) on a box inside it.

/** The drawn height of every button and bar (more only when a very large font needs it). */
internal val CONTROL_HEIGHT = 32.dp

/** The height of a line with a slider or number pills: their touch height. The pills are drawn [CONTROL_HEIGHT] high in it. */
internal val LINE_HEIGHT = 44.dp

/** The drawn thickness of a slider's track. */
internal val SLIDER_TRACK = 12.dp

internal const val DISABLED_ALPHA = 0.38f
private val PILL = RoundedCornerShape(50)

/** The most of a [PanelRow]'s width its control may take. */
private const val CONTROL_SHARE = 0.7f

/** True when a [PanelRow] has no room for its label beside the control: the landscape column, or a very large font. */
@Composable
internal fun panelStacked(wide: Boolean): Boolean = !wide || LocalDensity.current.fontScale > 1.5f

/**
 * One line of a panel: [label] (with [sub] small under it) at the left and [control] at the right end; [stacked]: the
 * label above the control. A control with `Modifier.weight` fills its share of the line. [enabled] dims the label only:
 * the control dims itself.
 */
@Composable
internal fun PanelRow(
    label: String, stacked: Boolean = false, sub: String? = null, subColor: Color = Color.Unspecified, enabled: Boolean = true,
    control: @Composable RowScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val texts: @Composable (Modifier) -> Unit = { m ->
        Column(m.alpha(if (enabled) 1f else DISABLED_ALPHA)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            if (sub != null) {
                val color = if (subColor == Color.Unspecified) colors.onSurfaceVariant else subColor
                Text(sub, style = MaterialTheme.typography.bodySmall, color = color)
            }
        }
    }
    if (stacked) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            texts(Modifier)
            Controls(Modifier, control)
        }
    } else {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            texts(Modifier.weight(1f))
            Controls(Modifier.layout { m, c ->
                val p = m.measure(c.copy(minWidth = 0, maxWidth = (c.maxWidth * CONTROL_SHARE).toInt()))
                layout(p.width, p.height) { p.placeRelative(0, 0) }
            }, control)
        }
    }
}

@Composable
private fun Controls(modifier: Modifier, control: @Composable RowScope.() -> Unit) =
    Row(modifier, Arrangement.spacedBy(8.dp), Alignment.CenterVertically, control)

/**
 * Choices joined in one pill with equal segments. [single]: one of many (radio buttons), else each on or off by itself
 * (checkboxes). [describe]: what TalkBack says instead of the label.
 */
@Composable
internal fun <T> JoinedBar(
    options: List<T>, label: (T) -> String, selected: (T) -> Boolean, modifier: Modifier = Modifier, enabled: Boolean = true,
    single: Boolean = true, describe: ((T) -> String)? = null, onClick: (T) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    // From the font, not from each label: a label that shrinks to fit must not make its segment lower than the others.
    val height = with(LocalDensity.current) { maxOf(CONTROL_HEIGHT, MaterialTheme.typography.labelLarge.lineHeight.toDp() + 2.dp) }
    Row(modifier.alpha(if (enabled) 1f else DISABLED_ALPHA).border(1.dp, colors.outline, PILL)) {
        options.forEachIndexed { i, o ->
            val on = selected(o)
            val press = remember { MutableInteractionSource() }
            val left = if (i == 0) 50 else 0
            val right = if (i == options.lastIndex) 50 else 0
            Box(
                Modifier.weight(1f)
                    .then(
                        if (single) Modifier.selectable(on, press, indication = null, enabled = enabled, role = Role.RadioButton) { onClick(o) }
                        else Modifier.toggleable(on, press, indication = null, enabled = enabled, role = Role.Checkbox) { onClick(o) },
                    )
                    .then(if (describe != null) Modifier.semantics { contentDescription = describe(o) } else Modifier)
                    .drawBehind {
                        if (i > 0) drawLine(colors.outline, Offset.Zero, Offset(0f, size.height), 1.dp.toPx())
                    },
            ) {
                Box(
                    Modifier.fillMaxWidth().heightIn(min = height).padding(1.dp)
                        .clip(RoundedCornerShape(left, right, right, left))
                        .background(if (on) colors.secondaryContainer else Color.Transparent)
                        .indication(press, LocalIndication.current).padding(horizontal = 2.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    FitText(label(o), style = MaterialTheme.typography.labelLarge, color = if (on) colors.primary else colors.onSurface)
                }
            }
        }
    }
}

/** A button of the panels: outlined, or filled amber for the panel's main action ([primary]). */
@Composable
internal fun PillButton(
    label: String, modifier: Modifier = Modifier, primary: Boolean = false, enabled: Boolean = true, onClick: () -> Unit,
) = Pill(modifier, primary, enabled, onClick) {
    val colors = MaterialTheme.colorScheme
    FitText(label, style = MaterialTheme.typography.labelLarge, color = if (primary) colors.onPrimary else colors.primary)
}

/**
 * A button showing [face] and a ▾ that opens a menu of [items]; `close` shuts the menu. TalkBack says [description].
 * [onOpen] hears it open and close (also when the button itself goes).
 */
@Composable
internal fun PillMenu(
    description: String, modifier: Modifier = Modifier, enabled: Boolean = true, onOpen: (Boolean) -> Unit = {},
    face: @Composable RowScope.() -> Unit, items: @Composable ColumnScope.(close: () -> Unit) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val tell by rememberUpdatedState(onOpen)
    fun set(on: Boolean) {
        open = on
        tell(on)
    }
    DisposableEffect(Unit) { onDispose { if (open) tell(false) } }
    Box(modifier) {
        Pill(Modifier.semantics { contentDescription = description }, primary = false, enabled, { set(true) }, padding = 10.dp) {
            face()
            Icon(ToolIcons.Down, contentDescription = null, Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onSurface)
        }
        DropdownMenu(open, onDismissRequest = { set(false) }) { items { set(false) } }
    }
}

@Composable
private fun Pill(
    modifier: Modifier, primary: Boolean, enabled: Boolean, onClick: () -> Unit, padding: Dp = 14.dp, face: @Composable RowScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val press = remember { MutableInteractionSource() }
    Box(
        modifier.alpha(if (enabled) 1f else DISABLED_ALPHA)
            .clickable(press, indication = null, enabled = enabled, role = Role.Button, onClick = onClick),
        propagateMinConstraints = true, // a width given to the button reaches the drawn pill
    ) {
        Row(
            Modifier.heightIn(min = CONTROL_HEIGHT).clip(PILL)
                .then(if (primary) Modifier.background(colors.primary) else Modifier.border(1.dp, colors.outline, PILL))
                .indication(press, LocalIndication.current).padding(horizontal = padding),
            Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), Alignment.CenterVertically, face,
        )
    }
}

/**
 * A tap acts once; held, it repeats after 400 ms every 60 ms until the finger lifts, moves past the touch slop, a second
 * finger lands on it or [enabled] ends. The touches are not consumed, so a drag that starts here still reaches what
 * lies under it. TalkBack hears a button named [label].
 */
internal fun Modifier.repeatingClick(enabled: Boolean, label: String, onStep: () -> Unit): Modifier = composed {
    val step by rememberUpdatedState(onStep)
    semantics(mergeDescendants = true) {
        role = Role.Button
        contentDescription = label
        if (enabled) onClick { step(); true } else disabled()
    }.pointerInput(enabled) {
        if (!enabled) return@pointerInput
        coroutineScope {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                var tap = true
                val repeat = launch {
                    delay(REPEAT_AFTER_MS)
                    tap = false
                    while (true) {
                        step()
                        delay(REPEAT_EVERY_MS)
                    }
                }
                try {
                    while (true) {
                        val changes = awaitPointerEvent().changes
                        val c = changes.firstOrNull { it.id == down.id }
                        if (c == null || changes.size > 1 || (c.position - down.position).getDistance() > viewConfiguration.touchSlop) tap = false
                        else if (c.pressed) continue
                        break
                    }
                } finally {
                    repeat.cancel()
                }
                if (tap) step()
            }
        }
    }
}

private const val REPEAT_AFTER_MS = 400L
private const val REPEAT_EVERY_MS = 60L

/** A slider's handle: an amber bar, grey when not [enabled]; [height] to the touch. */
@Composable
internal fun SliderHandle(enabled: Boolean, modifier: Modifier = Modifier, height: Dp = LINE_HEIGHT) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.size(4.dp, height), Alignment.Center) {
        Box(Modifier.size(4.dp, 28.dp).background(if (enabled) colors.primary else colors.onSurface, RoundedCornerShape(2.dp)))
    }
}
