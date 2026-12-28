package io.github.mazengomaa.heatblend.live

import android.content.SharedPreferences
import io.github.mazengomaa.heatblend.blend.BlendMode
import io.github.mazengomaa.heatblend.blend.BlendSettings
import io.github.mazengomaa.heatblend.core.FocusTracker
import io.github.mazengomaa.heatblend.core.blendAlignmentOf
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.PaletteId
import io.github.mazengomaa.heatblend.core.RangeLock
import io.github.mazengomaa.heatblend.core.RangeMode
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.core.toJson
import org.json.JSONObject

data class LiveSettings(
    val orientation: Orientation = Orientation.DEFAULT,
    val showHot: Boolean = true,
    val showCold: Boolean = true,
    val showCentre: Boolean = true,
    val mirrorCamera: Boolean = false,
    val palette: PaletteId = PaletteId.IRON,
    val unit: TempUnit = TempUnit.C,
    val rangeMode: RangeMode = RangeMode.Auto,
    /** Camera range (gain): applied after every connect's init commands, and at once when changed while streaming. */
    val rangeLock: RangeLock = RangeLock.Auto,
    /** Shown degrees C (after calibration); null = alarm off. */
    val alarmHighC: Double? = null,
    val alarmLowC: Double? = null,
    /** Camera parameters (sent to the camera after every connect and on change). */
    val emissivity: Double = 0.95,
    val distanceM: Double = 1.0,
    val ambientC: Double = 25.0,
    val materialName: String? = null,
    /** Video: also save every raw thermal frame (`.trv`), and record the microphone ("Raw data" switch, Mic). */
    val recordRaw: Boolean = false,
    val recordAudio: Boolean = false,
    val blend: BlendSettings = BlendSettings(),
    /** Smooth picture: 1 (off), 2 or 4 (display only; Settings > Picture). */
    val smoothing: Int = 1,
    /** Noise filter and Detail boost (display only; Settings > Picture). */
    val noiseFilter: Boolean = true,
    val detailBoost: Boolean = true,
    /** Focus aid: the green edges show from this % of the best focus on ([FOCUS_EDGES_FROM]); higher = stricter. */
    val focusEdgesFrom: Int = 80,
    /** Focus aid in the High camera range: below this score it says "Not enough detail". */
    val focusLimitHigh: Double = FocusTracker.NOISE_FLOOR_LOW,
) {
    /** An alarm is on (frames are then drawn and read on every screen). */
    val alarmSet: Boolean get() = alarmHighC != null || alarmLowC != null
}

/** Smooth picture's choices: off, 2x, 4x. */
val SMOOTHING_FACTORS = listOf(1, 2, 4)

/** Focus aid, where the green edges may start (% of the best focus), in steps of 5. */
val FOCUS_EDGES_FROM = 50..100

/** Focus aid, "Not enough detail" in the High range: the choices (0.4: the limit before 0.9.3). */
val FOCUS_LIMITS_HIGH = listOf(0.4, 0.6, 0.8, 1.0)

interface KeyValueStore {
    fun getInt(k: String, d: Int): Int
    fun getBoolean(k: String, d: Boolean): Boolean
    fun putInt(k: String, v: Int)
    fun putBoolean(k: String, v: Boolean)
    fun getFloat(k: String, d: Float): Float
    fun putFloat(k: String, v: Float)
    fun getString(k: String, d: String): String
    fun putString(k: String, v: String)
    fun remove(k: String)

    /** Runs [block]; a store that can do so writes all of its puts in one step. */
    fun batch(block: () -> Unit) = block()
}

class LiveSettingsStore(private val store: KeyValueStore) {
    fun load(): LiveSettings {
        // The preference file is shared (CorrectionStore), so only keys this class once wrote are removed, by name.
        OLD_KEYS.forEach(store::remove)
        val d = LiveSettings()
        return LiveSettings(
            orientation = Orientation(
                Math.floorMod(store.getInt(K_TURNS, d.orientation.quarterTurnsCw), 4),
                store.getBoolean(K_FLIP, d.orientation.flipX),
            ),
            showHot = store.getBoolean(K_HOT, d.showHot),
            showCold = store.getBoolean(K_COLD, d.showCold),
            showCentre = store.getBoolean(K_CENTRE, d.showCentre),
            mirrorCamera = store.getBoolean(K_MIRROR, d.mirrorCamera),
            palette = PaletteId.values().firstOrNull { it.name == store.getString(K_PALETTE, "") } ?: d.palette,
            unit = TempUnit.values().firstOrNull { it.name == store.getString(K_UNIT, "") } ?: d.unit,
            rangeMode = loadRange(),
            rangeLock = RangeLock.entries.firstOrNull { it.name == store.getString(K_RANGE_LOCK, "") } ?: d.rangeLock,
            alarmHighC = store.getFloat(K_ALARM_HI, Float.NaN).takeUnless { it.isNaN() }?.toDouble(),
            alarmLowC = store.getFloat(K_ALARM_LO, Float.NaN).takeUnless { it.isNaN() }?.toDouble(),
            emissivity = loadDouble(K_EMISSIVITY, d.emissivity),
            distanceM = loadDouble(K_DISTANCE, d.distanceM),
            ambientC = loadDouble(K_AMBIENT, d.ambientC),
            materialName = store.getString(K_MATERIAL, "").takeIf { it.isNotEmpty() },
            recordRaw = store.getBoolean(K_REC_RAW, d.recordRaw),
            recordAudio = store.getBoolean(K_REC_AUDIO, d.recordAudio),
            blend = loadBlend(),
            smoothing = store.getInt(K_SMOOTHING, d.smoothing).takeIf { it in SMOOTHING_FACTORS } ?: d.smoothing,
            noiseFilter = store.getBoolean(K_NOISE_FILTER, d.noiseFilter),
            detailBoost = store.getBoolean(K_DETAIL_BOOST, d.detailBoost),
            focusEdgesFrom = store.getInt(K_FOCUS_EDGES, d.focusEdgesFrom).takeIf { it in FOCUS_EDGES_FROM } ?: d.focusEdgesFrom,
            focusLimitHigh = loadDouble(K_FOCUS_LIMIT, d.focusLimitHigh).takeIf { it in FOCUS_LIMITS_HIGH } ?: d.focusLimitHigh,
        )
    }

    private fun loadBlend(): BlendSettings {
        val d = BlendSettings()
        return BlendSettings(
            mode = BlendMode.entries.firstOrNull { it.name == store.getString(K_BLEND_MODE, "") } ?: d.mode,
            opacity = loadDouble(K_BLEND_OPACITY, d.opacity).coerceIn(0.0, 1.0),
            syncMs = store.getInt(K_BLEND_SYNC, d.syncMs).coerceIn(BlendSettings.MIN_SYNC_MS, BlendSettings.MAX_SYNC_MS),
            alignment = store.getString(K_BLEND_ALIGN, "").takeIf { it.isNotEmpty() }?.let {
                try { blendAlignmentOf(JSONObject(it)) } catch (_: Exception) { null }
            },
            thermalBelow = store.getBoolean(K_BLEND_BELOW, d.thermalBelow),
            pipCorner = store.getInt(K_BLEND_PIP, d.pipCorner).coerceIn(0, 3),
        )
    }

    /** Stored as text so 0.95 round-trips exactly (a Float would give 0.949999988...). */
    private fun loadDouble(k: String, d: Double): Double = store.getString(k, "").toDoubleOrNull()?.takeIf { it.isFinite() } ?: d

    private fun loadRange(): RangeMode {
        if (store.getString(K_RANGE, "auto") != "manual") return RangeMode.Auto
        val lo = store.getFloat(K_RANGE_LO, Float.NaN); val hi = store.getFloat(K_RANGE_HI, Float.NaN)
        return if (lo.isNaN() || hi.isNaN() || !(lo < hi)) RangeMode.Auto else RangeMode.Manual(lo.toDouble(), hi.toDouble())
    }

    // The value last written per key: a save writes only the keys whose value changed since (a slider or a switch
    // changes one of about thirty), all in one batch. Nothing else writes these keys.
    private val written = HashMap<String, Any>()

    private fun putInt(k: String, v: Int) { if (written.put(k, v) != v) store.putInt(k, v) }
    private fun putBoolean(k: String, v: Boolean) { if (written.put(k, v) != v) store.putBoolean(k, v) }
    private fun putFloat(k: String, v: Float) { if (written.put(k, v) != v) store.putFloat(k, v) } // boxed: NaN equals NaN
    private fun putString(k: String, v: String) { if (written.put(k, v) != v) store.putString(k, v) }

    @Synchronized
    fun save(s: LiveSettings) = store.batch { write(s) }

    private fun write(s: LiveSettings) {
        putInt(K_TURNS, Math.floorMod(s.orientation.quarterTurnsCw, 4))
        putBoolean(K_FLIP, s.orientation.flipX)
        putBoolean(K_HOT, s.showHot)
        putBoolean(K_COLD, s.showCold)
        putBoolean(K_CENTRE, s.showCentre)
        putBoolean(K_MIRROR, s.mirrorCamera)
        putString(K_PALETTE, s.palette.name)
        putString(K_UNIT, s.unit.name)
        when (val r = s.rangeMode) {
            RangeMode.Auto -> putString(K_RANGE, "auto")
            is RangeMode.Manual -> {
                putString(K_RANGE, "manual")
                putFloat(K_RANGE_LO, r.loC.toFloat()); putFloat(K_RANGE_HI, r.hiC.toFloat())
            }
        }
        putString(K_RANGE_LOCK, s.rangeLock.name)
        putFloat(K_ALARM_HI, s.alarmHighC?.toFloat() ?: Float.NaN)
        putFloat(K_ALARM_LO, s.alarmLowC?.toFloat() ?: Float.NaN)
        putString(K_EMISSIVITY, s.emissivity.toString())
        putString(K_DISTANCE, s.distanceM.toString())
        putString(K_AMBIENT, s.ambientC.toString())
        putString(K_MATERIAL, s.materialName ?: "")
        putBoolean(K_REC_RAW, s.recordRaw)
        putBoolean(K_REC_AUDIO, s.recordAudio)
        putInt(K_SMOOTHING, s.smoothing)
        putBoolean(K_NOISE_FILTER, s.noiseFilter)
        putBoolean(K_DETAIL_BOOST, s.detailBoost)
        putInt(K_FOCUS_EDGES, s.focusEdgesFrom)
        putString(K_FOCUS_LIMIT, s.focusLimitHigh.toString())
        val b = s.blend
        putString(K_BLEND_MODE, b.mode.name)
        putString(K_BLEND_OPACITY, b.opacity.toString())
        putInt(K_BLEND_SYNC, b.syncMs)
        putString(K_BLEND_ALIGN, b.alignment?.toJson()?.toString() ?: "")
        putBoolean(K_BLEND_BELOW, b.thermalBelow)
        putInt(K_BLEND_PIP, b.pipCorner)
    }

    private companion object {
        const val K_TURNS = "quarterTurnsCw"
        const val K_FLIP = "flipX"
        const val K_HOT = "showHot"
        const val K_COLD = "showCold"
        const val K_CENTRE = "showCentre"
        const val K_MIRROR = "mirrorCamera"
        const val K_PALETTE = "palette"
        const val K_UNIT = "unit"
        const val K_RANGE = "rangeMode"
        const val K_RANGE_LO = "rangeLoC"
        const val K_RANGE_HI = "rangeHiC"
        const val K_RANGE_LOCK = "rangeLock"
        const val K_ALARM_HI = "alarmHighC"
        const val K_ALARM_LO = "alarmLowC"
        const val K_EMISSIVITY = "emissivity"
        const val K_DISTANCE = "distanceM"
        const val K_AMBIENT = "ambientC"
        const val K_MATERIAL = "materialName"
        const val K_REC_RAW = "recordRaw"
        const val K_REC_AUDIO = "recordAudio"
        const val K_SMOOTHING = "smoothing"
        const val K_NOISE_FILTER = "noiseFilter"
        const val K_DETAIL_BOOST = "detailBoost"
        const val K_FOCUS_EDGES = "focusEdgesFrom"
        const val K_FOCUS_LIMIT = "focusLimitHigh"
        const val K_BLEND_MODE = "blendMode"
        const val K_BLEND_OPACITY = "blendOpacity"
        // Blend had a distance up to 0.9.5; load removes its keys.
        val OLD_KEYS = listOf("blendDistanceAuto", "blendManualDistanceM", "blendDistancePick", "blendManualDistance")
        const val K_BLEND_SYNC = "blendSyncMs"
        const val K_BLEND_ALIGN = "blendAlignment"
        const val K_BLEND_BELOW = "blendThermalBelow"
        const val K_BLEND_PIP = "blendPipCorner"
    }
}

class PrefsStore(private val prefs: SharedPreferences) : KeyValueStore {
    private var open: SharedPreferences.Editor? = null // the batch under way, if any

    @Synchronized
    private fun put(f: (SharedPreferences.Editor) -> Unit) {
        val e = open
        if (e != null) f(e) else prefs.edit().also(f).apply()
    }

    /** One editor and one apply for every put in [block]: one copy of the preference map, one queued disk write. */
    @Synchronized
    override fun batch(block: () -> Unit) {
        if (open != null) {
            block()
            return
        }
        val e = prefs.edit()
        open = e
        try {
            block()
        } finally {
            open = null
            e.apply()
        }
    }

    override fun getInt(k: String, d: Int) = prefs.getInt(k, d)
    override fun getBoolean(k: String, d: Boolean) = prefs.getBoolean(k, d)
    override fun putInt(k: String, v: Int) = put { it.putInt(k, v) }
    override fun putBoolean(k: String, v: Boolean) = put { it.putBoolean(k, v) }
    override fun getFloat(k: String, d: Float) = prefs.getFloat(k, d)
    override fun putFloat(k: String, v: Float) = put { it.putFloat(k, v) }
    override fun getString(k: String, d: String) = prefs.getString(k, d) ?: d
    override fun putString(k: String, v: String) = put { it.putString(k, v) }
    override fun remove(k: String) { if (prefs.contains(k)) put { it.remove(k) } }
}
