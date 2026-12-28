package io.github.mazengomaa.heatblend.live

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.mazengomaa.heatblend.blend.BlendMode
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.rangeLabelOf

enum class EmsMethod(val label: String) { Thermocouple("Thermocouple"), Tape("Tape") }

/** The Calibrate panel's work in progress (typed true value, taken points, last message). Main thread. */
class CalibrateWork {
    /** The typed true value, shown C; cleared after each Take so point 2 needs its own value. */
    var trueC by mutableStateOf<Double?>(null)
    /** Taken points (camera C, true C). */
    var points by mutableStateOf<List<Pair<Double, Double>>>(emptyList())
    var message by mutableStateOf<String?>(null)

    /** The gain [points] were taken in (each range has its own calibration); meaningless without points. */
    var gain = Gain.HIGH
        private set

    /** The camera's gain is [g] now: points of the other one are dropped, with a message. */
    fun onGain(g: Gain) {
        if (points.isEmpty() || g == gain) return
        points = emptyList()
        message = "Range changed to ${rangeLabelOf(g)}: points cleared"
    }

    /**
     * Takes a point from [sample] (only when steady and a true value is typed); a third take replaces point 2. The true
     * value is cleared afterwards. False when nothing was taken.
     */
    fun take(sample: CalSample?, frozen: Boolean): Boolean {
        val t = trueC
        if (sample == null || !sample.steady || sample.overRange || frozen || t == null) return false
        onGain(sample.gain)
        gain = sample.gain
        points = if (points.size >= 2) listOf(points[0], sample.cameraC to t) else points + (sample.cameraC to t)
        trueC = null
        message = null
        return true
    }

    fun clear() { trueC = null; points = emptyList(); message = null }
}

/** The Find emissivity panel's work in progress. Main thread. */
class EmissivityWork {
    var method by mutableStateOf(EmsMethod.Thermocouple)
    var trueC by mutableStateOf<Double?>(null)
    /** Tool ids of the tape and surface Spots; see [syncSpots]. */
    var tapeId by mutableStateOf<Int?>(null)
    var surfaceId by mutableStateOf<Int?>(null)
    var applied by mutableStateOf<String?>(null)
    /** The ε being saved as a material (its name dialog is open), and the name typed so far. */
    var naming by mutableStateOf<Double?>(null)
    val name = mutableStateOf("")

    /** Drops a pick whose tool is gone or is not a Spot (a removed tool's id never comes back). */
    fun syncSpots(spotIds: Set<Int>) {
        if (tapeId != null && tapeId !in spotIds) tapeId = null
        if (surfaceId != null && surfaceId !in spotIds) surfaceId = null
    }

    fun clear() { method = EmsMethod.Thermocouple; trueC = null; tapeId = null; surfaceId = null; applied = null; naming = null }
}

/**
 * The Δ picker's two picks (tool ids; null = Off). The runtime keeps a pair only when both sides are set, so a single
 * pick lives here. A pick whose tool left is dropped at once ([synced]).
 */
data class DeltaPicks(val a: Int?, val b: Int?) {
    /** The runtime's pair wins; otherwise keep only picks whose tool still exists in [ids]. */
    fun synced(pair: Pair<Int, Int>?, ids: Set<Int>): DeltaPicks =
        if (pair != null) DeltaPicks(pair.first, pair.second)
        else DeltaPicks(a?.takeIf { it in ids }, b?.takeIf { it in ids })

    /** Sets one side ([first] = the left dropdown) to [id] (null = Off; an unknown id counts as Off). */
    fun pick(first: Boolean, id: Int?, ids: Set<Int>): DeltaPicks {
        val v = id?.takeIf { it in ids }
        return if (first) copy(a = v) else copy(b = v)
    }

    /** The pair to store: both sides set and different, else null (no Δ row). */
    fun commit(): Pair<Int, Int>? = if (a != null && b != null && a != b) a to b else null
}

/**
 * The panels' state, held by the view model so a rotation (another layout branch) keeps it; cleared when its panel
 * closes (Close, Back, or another panel opening), except the alarm thresholds.
 */
class PanelWork {
    val calibrate = CalibrateWork()
    val emissivity = EmissivityWork()

    /** The threshold (C) an alarm that is off had, or was given, last; null = none yet. Kept until the app ends. */
    var alarmHighC by mutableStateOf<Double?>(null)
    var alarmLowC by mutableStateOf<Double?>(null)

    var deltaPicks by mutableStateOf(DeltaPicks(null, null))
    /** What the last Flatten said (null: it worked). */
    var flattenNote by mutableStateOf<String?>(null)
    /** Manual was tapped before the first picture. */
    var rangeNoPicture by mutableStateOf(false)
    /** The blend mode waiting for the camera permission's answer, and whether that answer was no. */
    var blendAsked by mutableStateOf<BlendMode?>(null)
    var blendDenied by mutableStateOf(false)

    fun onPanel(open: Panel) {
        if (open != Panel.Calibrate) calibrate.clear()
        if (open != Panel.Emissivity) emissivity.clear()
        if (open != Panel.Measure) { deltaPicks = DeltaPicks(null, null); flattenNote = null }
        if (open != Panel.Range) rangeNoPicture = false
        if (open != Panel.Blend) blendDenied = false
    }
}
