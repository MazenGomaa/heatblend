package io.github.mazengomaa.heatblend.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.isSpecified

/**
 * [minScale] at this phone's font size: above 1.5x (Android goes to 2.0x) a text may shrink further, down to the size
 * it may have at 1.5x, so a larger font never cuts what a smaller one shows.
 */
private fun floorScale(minScale: Float, fontScale: Float) = minScale * minOf(1f, 1.5f / fontScale)

/**
 * A changing text in a slot of fixed height: always as tall as [lines] lines of [style] at the current font size,
 * whatever the text, so a longer value never grows its column and never moves the picture. It wraps
 * up to [lines] lines, then shrinks (down to [minScale]) instead of growing.
 */
@Composable
fun FixedLines(text: String, lines: Int, style: TextStyle, modifier: Modifier = Modifier, color: Color = Color.Unspecified) =
    FixedLines(AnnotatedString(text), lines, style, modifier, color)

@Composable
fun FixedLines(
    text: AnnotatedString, lines: Int, style: TextStyle, modifier: Modifier = Modifier, color: Color = Color.Unspecified,
    minScale: Float = 0.5f,
) {
    val measurer = rememberTextMeasurer()
    val base = LocalTextStyle.current.merge(style)
    val density = LocalDensity.current
    val floor = floorScale(minScale, density.fontScale)
    // The slot's height comes from a sample, never from the text.
    val slot = remember(base, lines, density) {
        with(density) { measurer.measure(List(lines) { "Ag" }.joinToString("\n"), base).size.height.toDp() }
    }
    BoxWithConstraints(modifier.height(slot), contentAlignment = Alignment.CenterStart) {
        val max = constraints.maxWidth
        val k = remember(text, base, max, lines) {
            if (!constraints.hasBoundedWidth) return@remember 1f
            var k = 1f
            while (k > floor) {
                val r = measurer.measure(text, scaled(base, k), maxLines = lines, constraints = Constraints(maxWidth = max))
                val fits = !r.multiParagraph.didExceedMaxLines && r.multiParagraph.intrinsics.minIntrinsicWidth <= max
                if (fits) break
                k -= 0.05f
            }
            k.coerceAtLeast(floor)
        }
        Text(text, style = scaled(base, k), color = color, maxLines = lines)
    }
}

private fun scaled(base: TextStyle, k: Float): TextStyle = if (k >= 1f) base else base.copy(
    fontSize = base.fontSize * k,
    lineHeight = if (base.lineHeight.isSpecified) base.lineHeight * k else base.lineHeight,
)

/**
 * One line of text that shrinks (never grows) just enough to fit the width it gets, so a large font size or a small
 * phone never cuts a value or a label. At most down to [minScale] of [style] (see [floorScale]); below that it is cut, which the
 * screenshot test reports.
 *
 * The size is estimated by measuring before drawing; if the drawn text still comes out wider (glyph widths do not
 * scale exactly with the font size), it corrects itself from its own layout on the next pass.
 */
@Composable
fun FitText(
    text: String, modifier: Modifier = Modifier, style: TextStyle = LocalTextStyle.current, color: Color = Color.Unspecified,
    textAlign: TextAlign? = null, minScale: Float = 0.5f,
) {
    if (text.isEmpty()) { // an empty grid cell: just the space
        Box(modifier)
        return
    }
    val measurer = rememberTextMeasurer()
    val base = LocalTextStyle.current.merge(style) // what Text will draw with
    val floor = floorScale(minScale, LocalDensity.current.fontScale)
    BoxWithConstraints(modifier) {
        val max = constraints.maxWidth
        val estimate = remember(text, base, max) {
            if (!constraints.hasBoundedWidth) return@remember 1f
            val w = measurer.measure(text, base, maxLines = 1, softWrap = false, constraints = Constraints()).size.width
            if (w <= max || w == 0) 1f else (0.98f * max / w).coerceAtLeast(floor)
        }
        // Extra shrink found from the drawn layout; kept while the text length and the width stay the same, so a
        // reading that changes every few frames does not jump in size.
        var fix by remember(text.length, base, max) { mutableFloatStateOf(1f) }
        val k = (estimate * fix).coerceAtLeast(floor)
        val s = if (k >= 1f) base else base.copy(
            fontSize = base.fontSize * k,
            lineHeight = if (base.lineHeight.isSpecified) base.lineHeight * k else base.lineHeight,
        )
        Text(
            text, style = s, color = color, maxLines = 1, softWrap = false, textAlign = textAlign,
            onTextLayout = { r ->
                val wide = r.multiParagraph.intrinsics.maxIntrinsicWidth
                if (wide > r.size.width + 0.5f && k > floor) fix *= 0.98f * r.size.width / wide
            },
        )
    }
}
