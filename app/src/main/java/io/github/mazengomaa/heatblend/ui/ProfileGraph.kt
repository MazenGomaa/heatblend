package io.github.mazengomaa.heatblend.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.mazengomaa.heatblend.live.Readings

/**
 * The first line tool's temperature profile (from the throttled panel readings), start of the line on the left, with
 * its name ([label]) and its hottest and coldest values under it. Nothing while there is no line. The curve is drawn from the raw values; the texts
 * come from the readings, so they are in the current unit and show over-range as ">185 C".
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfileGraph(readings: () -> Readings?, label: String?, modifier: Modifier = Modifier, height: Dp = 72.dp) {
    val r = readings() ?: return
    val profile = r.profile ?: return
    val path = remember { Path() }
    val line = MaterialTheme.colorScheme.primary
    val density = LocalDensity.current.density
    val stroke = remember(density) { Stroke(width = 2f * density) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Canvas(Modifier.fillMaxWidth().height(height).background(GRAPH_BG, RoundedCornerShape(4.dp))) {
            var lo = Int.MAX_VALUE
            var hi = Int.MIN_VALUE
            for (v in profile) { if (v < lo) lo = v; if (v > hi) hi = v }
            val span = (hi - lo).coerceAtLeast(1).toFloat()
            val pad = 4.dp.toPx()
            val w = size.width - 2 * pad
            val h = size.height - 2 * pad
            val n = profile.size
            path.reset()
            for (i in 0 until n) {
                val x = pad + if (n == 1) w / 2f else w * i / (n - 1)
                val y = pad + h - h * (profile[i] - lo) / span
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            if (n == 1) path.lineTo(pad + w, pad + h - h * (profile[0] - lo) / span)
            drawPath(path, line, style = stroke)
        }
        // Side by side; the values move under the name when the panel is narrow. One unit, at the end.
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            val style = MaterialTheme.typography.bodySmall
            Text("Line ${label ?: ""}".trim(), Modifier.padding(end = 8.dp), style = style)
            Text("max ${r.profileMaxText?.substringBeforeLast(' ') ?: "--"} / min ${r.profileMinText ?: "--"}", style = style, softWrap = false)
        }
    }
}

private val GRAPH_BG = Color(0xFF22252B)
