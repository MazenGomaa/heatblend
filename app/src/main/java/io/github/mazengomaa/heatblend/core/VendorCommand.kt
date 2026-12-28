package io.github.mazengomaa.heatblend.core

import kotlin.math.roundToInt

// Control requests: vendor type, interface recipient, wValue 0x0078. wIndex selects a window.
const val REQ_OUT = 0x41
const val REQ_IN = 0xC1
const val BREQ_OUT = 0x45
const val BREQ_IN = 0x44
const val WVALUE = 0x0078
const val WIN_HDR = 0x1D00
const val WIN_HDR_PAYLOAD = 0x9D00
const val WIN_DATA = 0x1D08
const val WIN_LONG = 0x1D10
const val WIN_STATUS = 0x0200

sealed interface Step {
    data class Out(val wIndex: Int, val data: ByteArray) : Step
    object Poll : Step
    data class In(val wIndex: Int, val n: Int) : Step
}

class VendorCommand private constructor(
    val name: String,
    val steps: List<Step>,
    val isGainWrite: Boolean = false,
    /** The wIndex probe (device info 0): the only command allowed before the probe has passed. */
    val isProbe: Boolean = false,
) {
    /** The only place that can make a command. */
    object Commands {
        private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

        fun deviceInfo(t: Int): VendorCommand {
            val n = INFO_LEN[t]
            return VendorCommand(
                "get_device_info($t)",
                listOf(Step.Out(WIN_HDR, bytes(0x05, 0x84, t, 0, 0, 0, 0, n)), Step.Poll, Step.In(WIN_DATA, n)),
                isProbe = t == 0,
            )
        }

        fun getProp(kind: PropKind, id: Int): VendorCommand = VendorCommand(
            "get_${kind.name.lowercase()}($id)",
            listOf(
                Step.Out(WIN_HDR_PAYLOAD, bytes(0x14, kind.get shr 8, 0, id, 0, 0, 0, 0)),
                Step.Out(WIN_DATA, bytes(0, 0, 0, 0, 0, 0, 0, 0x02)),
                Step.Poll,
                Step.In(WIN_LONG, 2),
            ),
        )

        fun setProp(kind: PropKind, id: Int, value: Int): VendorCommand {
            require(value in (APP_WRITES[kind to id] ?: IntRange.EMPTY)) { "${kind.name}[$id] = $value is not an approved write" }
            return VendorCommand(
                "set_${kind.name.lowercase()}($id)=$value",
                listOf(
                    Step.Out(WIN_HDR_PAYLOAD, bytes(0x14, kind.set shr 8, 0, id, 0, 0, value shr 8, value and 0xFF)),
                    Step.Out(WIN_DATA, ByteArray(8)),
                    Step.Poll,
                ),
                isGainWrite = kind == PropKind.TPD && id == TPD_GAIN,
            )
        }

        /** Raw ADC count of the core's temperature sensor, 2 bytes big-endian. */
        fun curVtemp(): VendorCommand = VendorCommand(
            "cur_vtemp",
            listOf(Step.Out(WIN_HDR, bytes(0x0D, 0x8B, 0, 0, 0, 0, 0, 2)), Step.Poll, Step.In(WIN_DATA, 2)),
        )

        /** Manual shutter. Refused with status 0x0E during the startup FFC schedule (about the first 30 s). */
        fun manualFfc(): VendorCommand = VendorCommand(
            "manual_shutter",
            listOf(Step.Out(WIN_HDR, bytes(0x0D, 0xC1, 0, 0, 0, 0, 0, 0)), Step.Poll),
        )
    }
}

typealias Commands = VendorCommand.Commands

enum class PropKind(val get: Int, val set: Int) {
    TPD(0x8514, 0xC514),
    SHUTTER(0x8214, 0xC214),
    IMAGE(0x8314, 0xC314),
}

val INFO_LEN = intArrayOf(8, 8, 8, 26, 4, 50, 48, 16)

const val TPD_DISTANCE = 0
const val TPD_TU = 1
const val TPD_EMS = 3
const val TPD_GAIN = 5

/** Every write the app may send (kind, id) -> allowed values. All volatile. */
internal val APP_WRITES: Map<Pair<PropKind, Int>, IntRange> = mapOf(
    (PropKind.TPD to TPD_GAIN) to 0..1,
    (PropKind.TPD to TPD_EMS) to 1..128,
    (PropKind.TPD to TPD_DISTANCE) to 0..25600,
    (PropKind.TPD to TPD_TU) to 230..500,
    (PropKind.SHUTTER to 0) to 0..1,
    (PropKind.SHUTTER to 1) to 0..655,
    (PropKind.SHUTTER to 2) to 0..655,
    (PropKind.SHUTTER to 6) to 0..655,
    (PropKind.IMAGE to 2) to 0..4,
    (PropKind.IMAGE to 9) to 0..3,
)

fun decodeProp(result: ByteArray): Int = ((result[0].toInt() and 0xFF) shl 8) or (result[1].toInt() and 0xFF)

/** 128 = 1.00 (power-on). */
fun emissivityToEms(e: Double): Int = (e * 128).roundToInt().coerceIn(1, 128)

/** 1/128 m per unit (0.25 m -> 32, the power-on value). */
fun distanceToRaw(m: Double): Int = (m * 128).roundToInt().coerceIn(0, 25600)

/** The emissivity the camera actually applies (1/128 steps), shown in the UI. */
fun sentEmissivity(e: Double): Double = emissivityToEms(e) / 128.0

fun ambientToTu(c: Double): Int = (c + 273.15).roundToInt().coerceIn(230, 500)

/** The host must pass the wIndex low byte through unchanged; if it does not, the result just echoes the header. */
fun wIndexProbeOk(header: ByteArray, result: ByteArray): Boolean = !result.contentEquals(header)
