package io.github.mazengomaa.heatblend.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import io.github.mazengomaa.heatblend.blend.BlendMode
import io.github.mazengomaa.heatblend.core.MeasureTool
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.live.Readings
import io.github.mazengomaa.heatblend.render.BlendPainter
import io.github.mazengomaa.heatblend.render.BlendView
import io.github.mazengomaa.heatblend.render.OverlayPainter

/**
 * The thermal picture, letterboxed (whole image, never cropped), turned by [orientation], with the hot / cold / centre
 * markers that [settings] enables, the user's measurement [tools] (white with a dark outline, a compact label each,
 * hottest / coldest dots for lines and areas), the rubber band of a tool being drawn ([preview]) and, if [statusText]
 * is given, the status line on the picture. The isotherm is already in the picture's pixels.
 *
 * Blend ([blend] not null): Mix draws the phone [photo] under the picture through the alignment and the picture at the
 * blend opacity; Photo draws the photo instead of the picture; PiP draws the picture and the photo as a corner inset.
 * Markers and tools always come from the thermal frame. Without a photo yet the picture is drawn as in Thermal mode.
 *
 * [frameTick], [readings], [tools], [preview], [statusText], [placeholder] and [photo] are read inside the
 * draw block only, so a new frame or a tool drag redraws without recomposing anything. Paints, the matrix and the geometry are reused; nothing
 * is allocated per frame here.
 */
@Composable
fun ThermalImage(
    bitmap: () -> Bitmap,
    frameTick: State<Int>,
    hasPicture: Boolean,
    readings: () -> Readings?,
    settings: LiveSettings,
    orientation: Orientation,
    statusText: (() -> String)?,
    placeholder: () -> String,
    tools: () -> List<MeasureTool>,
    preview: () -> Shape?,
    modifier: Modifier = Modifier,
    blend: BlendView? = null,
    photo: () -> Bitmap? = { null },
    /** Filled each draw with the PiP inset's left, top, width, height (width 0 = no inset), for the inset tap. */
    insetOut: FloatArray? = null,
    /** True while the focus aid is open: the scored area's outline (read in the draw block). */
    focusArea: () -> Boolean = { false },
    /** The sharp edges to colour in that area (read in the draw block). */
    focusEdges: () -> IntArray? = { null },
    /** Live view: the pinch zoom (read in the draw block); the picture and everything measured on it grow, clipped to the letterbox. */
    zoom: PictureZoom? = null,
) {
    val density = LocalDensity.current.density
    val painter = remember(density) { OverlayPainter(density) }
    val blendPainter = remember(density) { BlendPainter(density) }
    Canvas(modifier) {
        frameTick.value // subscribe: redraw on every new picture
        drawIntoCanvas { c ->
            val nc = c.nativeCanvas
            val seen = painter.layout(size.width, size.height, orientation, zoom?.scale ?: 1f, zoom?.cx ?: 0.5f, zoom?.cy ?: 0.5f)
            val fit = painter.fit
            if (!hasPicture) {
                painter.drawPlaceholder(nc, seen, placeholder())
                return@drawIntoCanvas
            }
            val ph = if (blend != null) photo() else null
            nc.save()
            if (zoom?.zoomed == true) nc.clipRect(seen.left, seen.top, seen.left + seen.width, seen.top + seen.height)
            when {
                blend == null || ph == null || blend.mode == BlendMode.PiP -> painter.drawPicture(nc, bitmap())
                blend.mode == BlendMode.Mix -> {
                    blendPainter.drawUnder(nc, fit, ph, blend)
                    painter.drawPicture(nc, bitmap(), blendPainter.thermalAlpha(blend))
                }
                else -> blendPainter.drawUnder(nc, fit, ph, blend) // Photo
            }
            val r = readings()
            if (focusArea()) {
                focusEdges()?.let { painter.drawFocusEdges(nc, orientation, it) }
                painter.drawFocusArea(nc, orientation)
            }
            painter.drawOverlays(nc, orientation, r, settings, tools(), preview())
            nc.restore()
            if (blend?.mode == BlendMode.PiP && ph != null) {
                blendPainter.drawInset(nc, seen, ph, blend)
                insetOut?.let { blendPainter.insetRect(seen, ph, blend, it) }
            } else {
                insetOut?.set(2, 0f)
            }
            if (statusText != null) painter.drawStatus(nc, statusText())
        }
    }
}
