package io.github.mazengomaa.heatblend.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * The tool bar and capture-switch icons, drawn from the approved design's `i-*` symbols.
 * 24 x 24, stroke 2, round caps; drawn in
 * black so `Icon` tints them, which is why a part that is lighter in the proposal uses alpha instead of a second colour.
 */
object ToolIcons {
    val Palette: ImageVector = icon("Palette") {
        stroke(rect(6f, 3f, 12f, 18f, 2.5f))
        fill(rect(8.5f, 5.5f, 7f, 4f))
        fill(rect(8.5f, 10f, 7f, 4f), alpha = 0.55f)
        fill(rect(8.5f, 14.5f, 7f, 4f), alpha = 0.22f)
    }

    val Measure: ImageVector = icon("Measure") {
        stroke(circle(12f, 12f, 5.5f))
        stroke("M12 2.5v4M12 17.5v4M2.5 12h4M17.5 12h4")
        fill(circle(12f, 12f, 1.2f))
    }

    val Range: ImageVector = icon("Range") {
        stroke("M5 3.5h14M5 20.5h14M12 7v10M8.5 10 12 6.5l3.5 3.5M8.5 14l3.5 3.5 3.5-3.5")
    }

    val Blend: ImageVector = icon("Blend") {
        stroke(circle(9f, 12f, 6f))
        stroke(circle(15f, 12f, 6f))
        fill("M12 6.8a6 6 0 0 1 0 10.4 6 6 0 0 1 0-10.4z", alpha = 0.45f)
    }

    val Extras: ImageVector = icon("Extras") {
        stroke(rect(3.5f, 3.5f, 7f, 7f, 1.5f))
        stroke(rect(13.5f, 3.5f, 7f, 7f, 1.5f))
        stroke(rect(3.5f, 13.5f, 7f, 7f, 1.5f))
        stroke("M17 13.5v7M13.5 17h7")
    }

    val Gallery: ImageVector = icon("Gallery") {
        stroke(rect(3f, 4.5f, 18f, 15f, 2.5f))
        stroke("M3.5 16.5l5-5 4.5 4.5 3-3 4.5 4.5")
        fill(circle(16f, 9f, 1.6f))
    }

    /**
     * Three sliders. The proposal hides the line under each knob by filling the knob with the bar colour; a tinted icon
     * has one colour only, so the lines stop short of each knob instead.
     */
    val Settings: ImageVector = icon("Settings") {
        stroke("M4 6.5h2.8M11.2 6.5h8.8M4 12h9.3M17.7 12h2.3M4 17.5h1.3M9.7 17.5h10.3")
        stroke(circle(9f, 6.5f, 2.2f))
        stroke(circle(15.5f, 12f, 2.2f))
        stroke(circle(7.5f, 17.5f, 2.2f))
    }

    // The tabs of Measure and Extras (layout 3c, `bars.png`).

    /** A pencil. */
    val Tools: ImageVector = icon("Tools") { stroke("M4 20l1-4.5L16.5 4l3.5 3.5L8.5 19zM13.8 6.7l3.5 3.5") }

    val Delta: ImageVector = icon("Delta") { stroke("M12 4.5 20.5 19.5h-17z") }

    val Markers: ImageVector = icon("Markers") {
        stroke("M12 21.5c-4.5-5-6.7-8.4-6.7-11.8a6.7 6.7 0 0 1 13.4 0c0 3.4-2.2 6.8-6.7 11.8z")
        stroke(circle(12f, 9.7f, 1.9f))
    }

    val Alarms: ImageVector = icon("Alarms") {
        stroke("M4.5 17.5h15M6.5 17.5V10a5.5 5.5 0 0 1 11 0v7.5M10.5 21h3")
    }

    val Flatten: ImageVector = icon("Flatten") { stroke("M3.5 10c3-5.5 5.5-5.5 8.5-2.5s5.5 3 8.5-2.5M3.5 18h17") }

    val Log: ImageVector = icon("Log") { stroke("M4 4v16h16.5M7.5 15l4-5 3 3 5-7") }

    val Difference: ImageVector = icon("Difference") { stroke("M12 4v10M7 9h10M6 19.5h12") }

    val Focus: ImageVector = icon("Focus") {
        stroke("M3.5 8V3.5H8M16 3.5h4.5V8M20.5 16v4.5H16M8 20.5H3.5V16")
        stroke(circle(12f, 12f, 3.2f))
    }

    val Back: ImageVector = icon("Back") { stroke("M14.5 6 8.5 12l6 6", width = 2.4f) }

    // The Settings menu.
    val Next: ImageVector = icon("Next") { stroke("M9.5 6l6 6-6 6", width = 2.4f) }

    val Thermometer: ImageVector = icon("Thermometer") {
        stroke("M9 13.5V5.5a3 3 0 0 1 6 0v8a4.5 4.5 0 1 1-6 0z")
        stroke("M12 8.5v7")
        fill(circle(12f, 16.8f, 1.8f))
    }

    val Video: ImageVector = icon("Video") {
        stroke(rect(2.5f, 6f, 13f, 12f, 2.5f))
        stroke("M15.5 10.8l6-3.3v9l-6-3.3")
    }

    // The gallery's buttons.
    val Share: ImageVector = icon("Share") {
        stroke(circle(18f, 5f, 2.7f))
        stroke(circle(6f, 12f, 2.7f))
        stroke(circle(18f, 19f, 2.7f))
        stroke("M8.4 10.6l7.2-4.2M8.4 13.4l7.2 4.2")
    }

    val Info: ImageVector = icon("Info") {
        stroke(circle(12f, 12f, 9f))
        stroke("M12 11.5V16.5")
        fill(circle(12f, 7.8f, 1.3f))
    }

    val Bin: ImageVector = icon("Bin") { stroke("M4 6.5h16M9 6.5V3.5h6v3M6 6.5l1 14h10l1-14M10 10.5v6M14 10.5v6") }

    val Close: ImageVector = icon("Close") { stroke("M6 6l12 12M18 6 6 18") }

    val Check: ImageVector = icon("Check") { stroke("M5.5 12.5l4.5 4.5 8.5-9.5", width = 2.6f) }

    val Play: ImageVector = icon("Play") { fill("M6 3.5v17L20.5 12z") }

    /** The camera's shutter: an aperture's six blades. */
    val Shutter: ImageVector = icon("Shutter") {
        stroke(circle(12f, 12f, 10f))
        stroke("M14.3 8l5.7 9.9M9.7 8h11.5M7.4 12l5.7-9.9M9.7 16L4 6.1M14.3 16H2.8M16.6 12l-5.7 9.9", width = 1.7f)
    }

    /** The small ▾ of a button that opens a menu. */
    val Down: ImageVector = icon("Down") { fill("M4 8h16L12 18z") }

    // The arrows on the Align screen's picture.
    val ArrowLeft: ImageVector = icon("ArrowLeft") { stroke("M19 12H5M11 6 5 12l6 6") }
    val ArrowUp: ImageVector = icon("ArrowUp") { stroke("M12 19V5M6 11l6-6 6 6") }
    val ArrowRight: ImageVector = icon("ArrowRight") { stroke("M5 12h14M13 6l6 6-6 6") }
    val ArrowDown: ImageVector = icon("ArrowDown") { stroke("M12 5v14M6 13l6 6 6-6") }

    private const val MIC_BODY = "M5.5 11a6.5 6.5 0 0 0 13 0M12 17.5V21M9 21h6"

    val Mic: ImageVector = icon("Mic") {
        stroke(rect(9f, 3f, 6f, 11f, 3f))
        stroke(MIC_BODY)
    }

    val MicOff: ImageVector = icon("MicOff") {
        stroke(rect(9f, 3f, 6f, 11f, 3f))
        stroke(MIC_BODY)
        stroke("M4 3.5l16 17", width = 2.2f)
    }

    private const val RAW_GRID = "M9.2 3.5v17M14.8 3.5v17M3.5 9.2h17M3.5 14.8h17"

    val Raw: ImageVector = icon("Raw") {
        stroke(rect(3.5f, 3.5f, 17f, 17f, 2f))
        stroke(RAW_GRID, width = 1.3f, cap = StrokeCap.Butt)
        fill(rect(14.8f, 3.5f, 5.7f, 5.7f))
    }

    val RawOff: ImageVector = icon("RawOff") {
        stroke(rect(3.5f, 3.5f, 17f, 17f, 2f))
        stroke(RAW_GRID, width = 1.3f, cap = StrokeCap.Butt)
        stroke("M3 3l18 18", width = 2.2f)
    }

    private class Drawing(val b: ImageVector.Builder) {
        fun stroke(d: String, width: Float = 2f, cap: StrokeCap = StrokeCap.Round) {
            b.addPath(
                pathData = addPathNodes(d), stroke = SolidColor(Color.Black), strokeLineWidth = width,
                strokeLineCap = cap, strokeLineJoin = StrokeJoin.Round,
            )
        }

        fun fill(d: String, alpha: Float = 1f) {
            b.addPath(pathData = addPathNodes(d), fill = SolidColor(Color.Black), fillAlpha = alpha)
        }
    }

    private fun icon(name: String, draw: Drawing.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).also { Drawing(it).draw() }.build()

    private fun circle(cx: Float, cy: Float, r: Float) = "M${cx - r} ${cy}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0z"

    /** A rectangle, with corners rounded by [r] like SVG `rx`. */
    private fun rect(x: Float, y: Float, w: Float, h: Float, r: Float = 0f): String =
        if (r == 0f) "M$x ${y}h${w}v${h}h${-w}z"
        else "M${x + r} ${y}h${w - 2 * r}a$r $r 0 0 1 $r ${r}v${h - 2 * r}a$r $r 0 0 1 ${-r} ${r}" +
            "h${-(w - 2 * r)}a$r $r 0 0 1 ${-r} ${-r}v${-(h - 2 * r)}a$r $r 0 0 1 $r ${-r}z"
}
