package io.github.mazengomaa.heatblend.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.mazengomaa.heatblend.core.PaletteId
import io.github.mazengomaa.heatblend.core.DIFF_LUT
import io.github.mazengomaa.heatblend.core.lut

private val STOPS: Map<PaletteId, List<Color>> = PaletteId.entries.associateWith { id ->
    val l = lut(id)
    (0 until 256 step 16).map { Color(l[it]) } + Color(l[255])
}

/** 17 colours of [id], cold to hot, for a gradient. */
internal fun paletteStops(id: PaletteId): List<Color> = STOPS.getValue(id)

/** Each palette as a left (cold) to right (hot) gradient, built once. */
private val BRUSHES: Map<PaletteId, Brush> = PaletteId.entries.associateWith { id ->
    Brush.horizontalGradient(paletteStops(id))
}

/** Difference mode's blue-white-red gradient (fall left, rise right). */
private val DIFF_BRUSH: Brush = Brush.horizontalGradient((0 until 256 step 16).map { Color(DIFF_LUT[it]) } + Color(DIFF_LUT[255]))

/** The gradient of [id] (cold left, hot right), for the colour bar. */
fun paletteBrush(id: PaletteId): Brush = BRUSHES.getValue(id)

/** The same colours top (hot) to bottom (cold), for the palette samples. */
private val SAMPLES: Map<PaletteId, Brush> = PaletteId.entries.associateWith { id ->
    val l = lut(id)
    Brush.verticalGradient(listOf(Color(l[255])) + (240 downTo 0 step 16).map { Color(l[it]) })
}

/** The gradient of [id] with the hottest colour on top. */
internal fun paletteSampleBrush(id: PaletteId): Brush = SAMPLES.getValue(id)

/**
 * Horizontal colour bar of [palette] with the current range ends ([loText], [hiText], in the current unit) under it;
 * [labels] false draws the bar only (the range is shown elsewhere). [difference]: difference mode's blue-white-red bar
 * (the texts are then −range and +range).
 */
@Composable
fun ColorBar(
    loText: String, hiText: String, palette: PaletteId, modifier: Modifier = Modifier, labels: Boolean = true,
    difference: Boolean = false,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Box(
            Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(3.dp)).background(if (difference) DIFF_BRUSH else paletteBrush(palette)),
        )
        if (labels) {
            // Half the width each, shrinking to fit: a long end ("1022.0 °F" at a big font) never wraps and grows the band.
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                FitText(loText, Modifier.weight(1f).wrapContentWidth(Alignment.Start), MaterialTheme.typography.labelSmall)
                FitText(hiText, Modifier.weight(1f).wrapContentWidth(Alignment.End), MaterialTheme.typography.labelSmall)
            }
        }
    }
}
