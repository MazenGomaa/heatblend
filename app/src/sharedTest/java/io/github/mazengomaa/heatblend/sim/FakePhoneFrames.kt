package io.github.mazengomaa.heatblend.sim

import io.github.mazengomaa.heatblend.blend.PhoneCamInfo
import io.github.mazengomaa.heatblend.blend.PhoneFrameRing
import io.github.mazengomaa.heatblend.blend.PhoneFrameSource
import io.github.mazengomaa.heatblend.core.BlendAlignment
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.displayHeight
import io.github.mazengomaa.heatblend.core.displayWidth
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.core.toSensor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.random.Random

/**
 * A phone camera for the sim: a grey photo of the same [SimCamera.Scene] (brighter = warmer), seen through a known
 * alignment ([scale], [dx], [dy], normalised display units as in BlendGeometry) and stamped [latencyNs] before the
 * thermal frame it goes with (the thermal picture arrives later than the photo). Pictures are in the sensor
 * orientation like Camera2's ([sensorOrientation] degrees clockwise to upright), [width] x [height].
 */
class FakePhoneFrames(
    @Volatile var scale: Double = 1.0,
    @Volatile var dx: Double = 0.0,
    @Volatile var dy: Double = 0.0,
    @Volatile var latencyNs: Long = 90_000_000L,
    val width: Int = 320,
    val height: Int = 240,
    val sensorOrientation: Int = 90,
    /** Grey-level noise (standard deviation) added to each pixel. */
    val noise: Double = 0.0,
    seed: Int = 11,
    /** How the thermal picture is turned on screen, so both pictures share display coordinates. */
    val thermalOrientation: Orientation = Orientation.DEFAULT,
) : PhoneFrameSource {
    override val frames = PhoneFrameRing(maxWidth = width, maxHeight = height)
    override val focusDistanceM = MutableStateFlow<Double?>(null)
    override val info = MutableStateFlow<PhoneCamInfo?>(null)

    @Volatile override var running = false
        private set
    private val rnd = Random(seed)
    private val turns = Math.floorMod(sensorOrientation / 90, 4)
    private val dispW = if (turns % 2 == 1) height else width
    private val dispH = if (turns % 2 == 1) width else height

    /** The alignment the fake photo was made with. */
    val truth: BlendAlignment get() = BlendAlignment(scale = scale, dx = dx, dy = dy)

    override fun start() {
        running = true
        info.value = PhoneCamInfo(70.0, 6.3, 9.0, sensorOrientation, true, 25 to 25, width, height)
    }

    override fun stop() {
        running = false
        frames.clear()
        focusDistanceM.value = null
    }

    @Volatile override var onFailed: (() -> Unit)? = null

    /** A camera error, as Camera2FrameSource reports one: stops by itself and tells its owner. */
    fun fail() {
        stop()
        onFailed?.invoke()
    }

    /** Grey level of [c] °C: 10 °C black, about 52 °C white. */
    fun grey(c: Double): Int = ((c - 10.0) * 6.0).toInt().coerceIn(0, 255)

    /**
     * Takes a photo of [scene] for the thermal frame arriving at [thermalArrivalNs]: stamped [latencyNs] earlier.
     * Returns the slot written, or -1 when every slot is held.
     */
    fun shoot(scene: SimCamera.Scene, thermalArrivalNs: Long): Int {
        val slot = frames.beginWrite()
        if (slot < 0) return -1
        val px = frames.pixels(slot)
        val s = FloatArray(2)
        val o = thermalOrientation
        val tw = o.displayWidth(); val th = o.displayHeight()
        for (sy in 0 until height) for (sx in 0 until width) {
            // sensor pixel -> upright display pixel (rotate clockwise [turns] times)
            val (ddx, ddy) = when (turns) {
                0 -> sx to sy
                1 -> (height - 1 - sy) to sx
                2 -> (width - 1 - sx) to (height - 1 - sy)
                else -> sy to (width - 1 - sx)
            }
            val u = (ddx + 0.5) / dispW; val v = (ddy + 0.5) / dispH
            // photo = c + scale·(thermal − c) + (dx, dy)  =>  thermal = c + (photo − c − d)/scale
            val tu = 0.5 + (u - 0.5 - dx) / scale; val tv = 0.5 + (v - 0.5 - dy) / scale
            o.toSensor((tu * tw - 0.5).toFloat(), (tv * th - 0.5).toFloat(), s)
            val x = Math.round(s[0]).coerceIn(0, W - 1); val y = Math.round(s[1]).coerceIn(0, H - 1)
            var g = grey(scene.at(x, y).first)
            if (noise > 0) g = (g + rnd.nextDouble(-1.0, 1.0) * noise * 1.7320508).toInt().coerceIn(0, 255) // uniform, same sd
            px[sy * width + sx] = (0xFF shl 24) or (g shl 16) or (g shl 8) or g
        }
        frames.endWrite(slot, width, height, thermalArrivalNs - latencyNs)
        return slot
    }
}
