package io.github.mazengomaa.heatblend.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.core.parseTemperature

/**
 * A value to type on the keypad: [start] is the current value as text, shown with [suffix]; [parse] turns the typed text into
 * the stored unit and [onDone] gets it, inside [limits]. Without [signed] the ± key is off. What is typed so far is kept
 * here, so a rotation keeps it.
 */
class KeypadRequest(
    val label: String, val start: String, val suffix: String, val limits: ClosedFloatingPointRange<Double>, val limitsText: String,
    val decimals: Int, val signed: Boolean, val parse: (String) -> Double?, val onDone: (Double) -> Unit,
) {
    /** A temperature typed in [unit]; [limits] and [onDone] in C. */
    constructor(
        label: String, start: String, unit: TempUnit, limits: ClosedFloatingPointRange<Double> = TYPED_LIMITS_C, onDone: (Double) -> Unit,
    ) : this(
        label, start, if (unit == TempUnit.F) "F" else "C", limits, limitsText(limits, unit), decimals = 1, signed = true,
        parse = { parseTemperature(it, unit) }, onDone = onDone,
    )

    internal var typed by mutableStateOf(KeypadText.start(start, decimals))
}

/**
 * The app's number keypad, in place of the panel (never over the picture). Done applies and closes; Cancel and Back
 * close without a change. The key rows share the height they get, so Done always shows (portrait on the Android 17 phone
 * leaves about 280 dp, landscape about 330), and the keys have no inner padding, so a digit fits a 70 dp wide key.
 */
@Composable
fun NumberKeypad(req: KeypadRequest, onClose: () -> Unit, modifier: Modifier) {
    val t = req.typed
    val typed = req.parse(t.text.removeSuffix("."))
    val value = typed?.let { withinLimits(it, req.limits) }
    val keyShape = RoundedCornerShape(10.dp)
    @Composable
    fun RowScope.KeyButton(label: String, key: Key, weight: Float = 1f, enabled: Boolean = true) {
        FilledTonalButton(
            onClick = { req.typed = req.typed.press(key) }, shape = keyShape, contentPadding = NO_PADDING,
            modifier = Modifier.weight(weight).fillMaxHeight(), enabled = enabled,
        ) { KeyLabel(label, MaterialTheme.typography.titleLarge) }
    }
    Column(modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // Label and Cancel on one line, the typed value under them across the whole width: on one line the three
        // do not fit a narrow column at a large font size.
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(req.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 2)
            TextButton(onClick = onClose) { Text("Cancel") }
        }
        val shown = t.text.replace('-', '−').ifEmpty { "--" } + " " + req.suffix
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FitText(
                shown, Modifier.weight(1f), MaterialTheme.typography.headlineSmall,
                color = if (t.fresh) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
            FitText(
                req.limitsText, Modifier.weight(1f), MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End,
                color = if (typed != null && value == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val gap = Arrangement.spacedBy(6.dp)
        val row = Modifier.fillMaxWidth().weight(1f)
        Row(row, horizontalArrangement = gap) {
            KeyButton("7", Key.Digit(7)); KeyButton("8", Key.Digit(8)); KeyButton("9", Key.Digit(9)); KeyButton("⌫", Key.Delete)
        }
        Row(row, horizontalArrangement = gap) {
            KeyButton("4", Key.Digit(4)); KeyButton("5", Key.Digit(5)); KeyButton("6", Key.Digit(6)); KeyButton("±", Key.Sign, enabled = req.signed)
        }
        Row(row, horizontalArrangement = gap) {
            KeyButton("1", Key.Digit(1)); KeyButton("2", Key.Digit(2)); KeyButton("3", Key.Digit(3)); KeyButton(".", Key.Dot)
        }
        Row(row, horizontalArrangement = gap) {
            KeyButton("0", Key.Digit(0), weight = 2f)
            Button(
                onClick = { if (value != null) { req.onDone(value); onClose() } },
                enabled = value != null, shape = keyShape, contentPadding = NO_PADDING,
                modifier = Modifier.weight(2f).fillMaxHeight(),
                colors = ButtonDefaults.buttonColors(),
            ) { KeyLabel("Done", MaterialTheme.typography.titleMedium) }
        }
    }
}

/**
 * The keypad as a card at the bottom over a darkened page, like [BottomPanel]: keys of a normal size, lower only when the window
 * is. A tap beside it closes it without a change; the caller hides the page from TalkBack.
 */
@Composable
internal fun KeypadCard(req: KeypadRequest, onClose: () -> Unit) {
    val close by rememberUpdatedState(onClose)
    val height = 400.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.4f)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)).pointerInput(Unit) { detectTapGestures { close() } })
        Surface(
            Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .widthIn(max = 560.dp).fillMaxWidth(),
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        ) {
            NumberKeypad(req, onClose, Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)).height(height))
        }
    }
}

/** A key's label, smaller when the key is too low for it (a very large font on a short screen). */
@Composable
private fun KeyLabel(text: String, style: TextStyle) = BoxWithConstraints(contentAlignment = Alignment.Center) {
    // Through dp: at large fonts Android scales sp unevenly, so half the sp is more than half the height.
    val size = with(LocalDensity.current) { minOf(style.fontSize.toDp(), maxHeight / KEY_LINE).toSp() }
    Text(text, style = style.copy(fontSize = size, lineHeight = KEY_LINE.em), softWrap = false)
}

/** The height of a key's line, in font sizes. */
private const val KEY_LINE = 1.2f

private val NO_PADDING = PaddingValues(0.dp)
