package io.github.mazengomaa.heatblend.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.live.Readings

/** Hottest values (and max cells) in red, coldest (and min cells) in blue: the same colours as the markers' meaning. */
val HOT_TEXT = Color(0xFFFF6B5E)
val COLD_TEXT = Color(0xFF6CBCFF)
private val DELTA_TEXT = Color(0xFFFFB24D)

/**
 * Hottest, Coldest and Centre side by side (each only while its marker is on), label over value. [big] is the
 * readings panel's size; full screen's narrow band uses the small one. [inline] puts label and value on one line (small
 * size; a short readings panel). Leaf: reads the readings itself.
 */
@Composable
fun MarkerReadings(r: () -> Readings?, s: LiveSettings, big: Boolean = true, modifier: Modifier = Modifier, inline: Boolean = false) {
    if (!s.showHot && !s.showCold && !s.showCentre) return
    val rd = r()
    val style = if (big) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleSmall
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (s.showHot) MarkerCell("Hottest", rd?.hotText, HOT_TEXT, style, inline)
        if (s.showCold) MarkerCell("Coldest", rd?.coldText, COLD_TEXT, style, inline)
        if (s.showCentre) MarkerCell("Centre", rd?.centreText, Color.Unspecified, style, inline)
    }
}

@Composable
private fun RowScope.MarkerCell(name: String, value: String?, color: Color, style: TextStyle, inline: Boolean) {
    val label = MaterialTheme.typography.labelSmall
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.weight(1f)) {
        // One line only while the label fits whole and the value keeps at least 80 % of its size; else two lines.
        val need = with(LocalDensity.current) {
            (measurer.measure(name, label).size.width + 0.8f * measurer.measure(value ?: "--", style).size.width).toDp() + 4.dp
        }
        if (inline && maxWidth >= need) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(name, Modifier.alignByBaseline(), style = label, color = muted, maxLines = 1)
                FitText(value ?: "--", Modifier.weight(1f).alignByBaseline(), style = style, color = color)
            }
        } else {
            Column {
                FitText(name, style = label, color = muted)
                FitText(value ?: "--", style = style, color = color)
            }
        }
    }
}

/** Leaf: the Δ row on its own ("Δ  S1 − S2 = 3.1 C"); a blank line of the same height while there is no Δ. */
@Composable
fun DeltaLine(r: () -> Readings?, modifier: Modifier = Modifier) {
    val style = MaterialTheme.typography.bodyMedium
    val t = r()?.deltaText
    if (t == null) Text(" ", modifier, style = style) else FitText("Δ  $t", modifier, style, DELTA_TEXT)
}

/**
 * The tools as a grid: a header (unit | max | min | avg), one row per tool (a Spot fills only the first value cell),
 * then the Δ row. In difference mode: unit | value (a Spot's reading, the others' average) | Δ ref | max. [columns] 2 puts two tools side by side (half the rows, for a short panel). Nothing while there are
 * no tools. Leaf: reads the readings itself.
 */
@Composable
fun ToolGrid(r: () -> Readings?, unit: TempUnit, modifier: Modifier = Modifier, columns: Int = 1, withDelta: Boolean = true) {
    val rd = r() ?: return
    if (rd.toolRows.isEmpty()) return
    val style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 15.sp)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val line = MaterialTheme.colorScheme.onSurface.copy(alpha = GRID_LINE_ALPHA)
    val gap = Arrangement.spacedBy(14.dp)
    // Two columns only where each still has room for a row (label and three values) at this font size.
    val minColumn = 150.dp * LocalDensity.current.fontScale
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val columns = if (columns > 1 && maxWidth >= minColumn * 2 + 14.dp) columns else 1
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = gap) {
                repeat(columns) { k ->
                    val u = if (unit == TempUnit.F) "F" else "C"
                    // Difference mode: the change since the reference takes the min column.
                    if (rd.diff != null) GridRow(u, "value", "Δ ref", "max", style, muted, muted, muted, muted, line, k > 0, Modifier.weight(1f))
                    else GridRow(u, "max", "min", "avg", style, muted, muted, muted, muted, line, k > 0, Modifier.weight(1f))
                }
            }
            for (pair in rd.toolRows.chunked(columns)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = gap) {
                    for (k in 0 until columns) {
                        val row = pair.getOrNull(k)
                        val m = Modifier.weight(1f)
                        when {
                            row == null -> Spacer(m)
                            rd.diff != null -> GridRow(
                                row.label, row.avgText, row.refDelta ?: "", row.maxText, style, muted, Color.Unspecified, DELTA_TEXT, HOT_TEXT,
                                line, k > 0, m,
                            )
                            row.area -> GridRow(row.label, row.maxText, row.minText, row.avgText, style, muted, HOT_TEXT, COLD_TEXT, Color.Unspecified, line, k > 0, m)
                            else -> GridRow(row.label, row.avgText, "", "", style, muted, Color.Unspecified, Color.Unspecified, Color.Unspecified, line, k > 0, m)
                        }
                    }
                }
            }
            if (withDelta) rd.deltaText?.let { FitText("Δ  $it", style = style, color = DELTA_TEXT) }
        }
    }
}

@Composable
private fun GridRow(
    label: String, a: String, b: String, c: String, style: TextStyle, labelColor: Color, aColor: Color, bColor: Color,
    cColor: Color, line: Color, secondColumn: Boolean, modifier: Modifier,
) {
    // Grid lines: one under the row, one before each value cell (in the middle of the 6 dp gap), and one between the
    // two tool columns (the middle of their 14 dp gap), so every value is tied to its tool and column.
    Row(
        modifier.drawBehind {
            val w = 1.dp.toPx()
            drawLine(line, Offset(0f, size.height), Offset(size.width, size.height), w)
            if (secondColumn) drawLine(line, Offset(-7.dp.toPx(), 0f), Offset(-7.dp.toPx(), size.height), w)
        }.padding(vertical = 1.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(label, style = style, color = labelColor, modifier = Modifier.widthIn(min = 22.dp), maxLines = 1)
        FitText(a, Modifier.weight(1f).cellLine(line), style, aColor)
        FitText(b, Modifier.weight(1f).cellLine(line), style, bColor)
        FitText(c, Modifier.weight(1f).cellLine(line), style, cColor)
    }
}

/** A grid line along the cell's left side, in the middle of the 6 dp gap before it (row padding included). */
private fun Modifier.cellLine(color: Color) = drawBehind {
    val x = -3.dp.toPx()
    val pad = 1.dp.toPx()
    drawLine(color, Offset(x, -pad), Offset(x, size.height + pad), 1.dp.toPx())
}

private const val GRID_LINE_ALPHA = 0.18f
