package io.github.mazengomaa.heatblend.core

import org.json.JSONArray
import org.json.JSONObject

/** [CaptureMeta.changedDuring]'s names for the two picture filters: the only ones that never touch a reading. */
const val CHANGED_NOISE = "noise filter"
const val CHANGED_DETAIL = "detail boost"

/** Which of the hot / cold / centre markers were on in the picture. */
data class MarkerFlags(val hot: Boolean = false, val cold: Boolean = false, val centre: Boolean = false)

/**
 * How the phone picture is lined up with the thermal one: its size and its offset, fixed (no subject distance). Up to
 * 0.9.5 there were a reference distance and a parallax too; those fields of an old file are ignored.
 */
data class BlendAlignment(val scale: Double = 1.0, val dx: Double = 0.0, val dy: Double = 0.0)

fun BlendAlignment.toJson(): JSONObject = JSONObject().put("scale", scale).put("dx", dx).put("dy", dy)

/** Missing fields take the defaults. */
fun blendAlignmentOf(o: JSONObject): BlendAlignment {
    val d = BlendAlignment()
    return BlendAlignment(o.optDouble("scale", d.scale), o.optDouble("dx", d.dx), o.optDouble("dy", d.dy))
}

/** The Blend view at capture: [mode] name, opacity, alignment, thermal-to-phone sync and the phone photo's file name. */
data class BlendMeta(
    val mode: String,
    val opacity: Double = 0.5,
    val alignment: BlendAlignment? = null,
    val syncMs: Long? = null,
    val phonePhoto: String? = null,
)

/**
 * The sidecar `.json` of a capture: everything needed to recompute or explain the readings later (camera parameters,
 * calibration, display choices, tools). [kind] is "photo" or "video". Defaults cover every field so a file written by
 * an older version parses; unknown fields in a newer file are ignored.
 */
data class CaptureMeta(
    val kind: String = "photo",
    val stem: String = "",
    val timeIso: String = "",
    val app: String = "",
    val gain: Gain = Gain.HIGH,
    val emissivity: Double = 0.95,
    val emsSent: Int = 0,
    val distanceM: Double = 0.0,
    val ambientC: Double = 0.0,
    val material: String? = null,
    val calibration: SavedCalibration? = null,
    val flattenB: Double? = null,
    val orientation: Orientation = Orientation.DEFAULT,
    val palette: PaletteId = PaletteId.IRON,
    val rangeMode: RangeMode = RangeMode.Auto,
    val unit: TempUnit = TempUnit.C,
    val tools: List<MeasureTool> = emptyList(),
    val markers: MarkerFlags = MarkerFlags(),
    val deltaPair: Pair<Int, Int>? = null,
    val blend: BlendMeta? = null,
    val msSinceStreamStart: Long = 0,
    val ffc: Boolean = false,
    val settling: Boolean = false,
    val rawFile: String? = null,
    val renderedFile: String? = null,
    val videoFile: String? = null,
    val frames: Int = 0,
    val durationMs: Long = 0,
    val audio: Boolean = false,
    val difference: Boolean = false,
    /** False when the recording ended with an error and only its whole parts were kept ([error] says why). */
    val ok: Boolean = true,
    val error: String? = null,
    /** True for a `.trv` found unfinished after a crash and published by the recovery sweep (its MP4 was lost). */
    val recovered: Boolean = false,
    /** A video's calibration and flatten of the range that is not [gain], for frames taken after a range switch. */
    val otherCalibration: SavedCalibration? = null,
    val otherFlattenB: Double? = null,
    /** What the user changed while it recorded ("calibration", "flatten", "emissivity"...); the fields here are the start's. */
    val changedDuring: List<String> = emptyList(),
    /** A photo of a frozen picture; the time is the frame's. */
    val frozen: Boolean = false,
    /** The picture filter switches (display only); null when not recorded (older versions). */
    val noiseFilter: Boolean? = null,
    val detailBoost: Boolean? = null,
) {
    /** The saved calibration for a frame taken in [g]. */
    fun calibrationFor(g: Gain): SavedCalibration? = if (g == gain) calibration else otherCalibration

    /** The saved flatten for a frame taken in [g]. */
    fun flattenFor(g: Gain): Double? = if (g == gain) flattenB else otherFlattenB

    /** The settings here are only defaults: the sidecar was unreadable, or a crash left none (every capture names its [app]). */
    val settingsUnknown: Boolean get() = !ok && app.isEmpty()

    val hasFlatten: Boolean get() = flattenB != null || otherFlattenB != null

    fun toJson(): String = JSONObject().apply {
        put("kind", kind); put("stem", stem); put("timeIso", timeIso); put("app", app)
        put("gain", gain.name); put("range", rangeLabelOf(gain)) // range: what the app showed; not read back
        put("emissivity", emissivity); put("emsSent", emsSent)
        put("distanceM", distanceM); put("ambientC", ambientC)
        material?.let { put("material", it) }
        calibration?.let { put("calibration", it.toJson()) }
        flattenB?.let { put("flattenB", it) }
        put("orientation", JSONObject().put("quarterTurnsCw", orientation.quarterTurnsCw).put("flipX", orientation.flipX))
        put("palette", palette.name)
        put("rangeMode", when (val r = rangeMode) {
            RangeMode.Auto -> JSONObject().put("type", "auto")
            is RangeMode.Manual -> JSONObject().put("type", "manual").put("loC", r.loC).put("hiC", r.hiC)
        })
        put("unit", unit.name)
        put("tools", JSONArray().also { a -> tools.forEach { a.put(it.toJson()) } })
        put("markers", JSONObject().put("hot", markers.hot).put("cold", markers.cold).put("centre", markers.centre))
        deltaPair?.let { put("deltaPair", JSONArray().put(it.first).put(it.second)) }
        blend?.let { put("blend", it.toJson()) }
        put("msSinceStreamStart", msSinceStreamStart); put("ffc", ffc); put("settling", settling)
        rawFile?.let { put("rawFile", it) }
        renderedFile?.let { put("renderedFile", it) }
        videoFile?.let { put("videoFile", it) }
        put("frames", frames); put("durationMs", durationMs); put("audio", audio); put("difference", difference)
        if (!ok) put("ok", false)
        error?.let { put("error", it) }
        if (recovered) put("recovered", true)
        if (frozen) put("frozen", true)
        noiseFilter?.let { put("noiseFilter", it) }
        detailBoost?.let { put("detailBoost", it) }
        otherCalibration?.let { put("otherCalibration", it.toJson()) }
        otherFlattenB?.let { put("otherFlattenB", it) }
        if (changedDuring.isNotEmpty()) put("changedDuring", JSONArray(changedDuring))
    }.toString(2)
}

/** Parses a capture sidecar; missing fields take their defaults, unknown ones are ignored. */
fun parseCaptureMeta(s: String): CaptureMeta {
    val j = JSONObject(s)
    val d = CaptureMeta()
    return CaptureMeta(
        kind = j.optString("kind", d.kind),
        stem = j.optString("stem", d.stem),
        timeIso = j.optString("timeIso", d.timeIso),
        app = j.optString("app", d.app),
        gain = j.enumOr("gain", d.gain),
        emissivity = j.optDouble("emissivity", d.emissivity),
        emsSent = j.optInt("emsSent", d.emsSent),
        distanceM = j.optDouble("distanceM", d.distanceM),
        ambientC = j.optDouble("ambientC", d.ambientC),
        material = j.optStringOrNull("material"),
        calibration = j.optJSONObject("calibration")?.toSavedCalibration(),
        flattenB = j.optDoubleOrNull("flattenB"),
        orientation = j.optJSONObject("orientation")?.let {
            Orientation(it.optInt("quarterTurnsCw", Orientation.DEFAULT.quarterTurnsCw), it.optBoolean("flipX", Orientation.DEFAULT.flipX))
        } ?: d.orientation,
        palette = j.enumOr("palette", d.palette),
        rangeMode = j.optJSONObject("rangeMode")?.let {
            if (it.optString("type") == "manual" && it.has("loC") && it.has("hiC")) RangeMode.Manual(it.optDouble("loC"), it.optDouble("hiC")) else RangeMode.Auto
        } ?: d.rangeMode,
        unit = j.enumOr("unit", d.unit),
        tools = j.optJSONArray("tools")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.toTool() } } ?: d.tools,
        markers = j.optJSONObject("markers")?.let {
            MarkerFlags(it.optBoolean("hot"), it.optBoolean("cold"), it.optBoolean("centre"))
        } ?: d.markers,
        deltaPair = j.optJSONArray("deltaPair")?.takeIf { it.length() == 2 }?.let { it.getInt(0) to it.getInt(1) },
        blend = j.optJSONObject("blend")?.toBlendMeta(),
        msSinceStreamStart = j.optLong("msSinceStreamStart", d.msSinceStreamStart),
        ffc = j.optBoolean("ffc", d.ffc),
        settling = j.optBoolean("settling", d.settling),
        rawFile = j.optStringOrNull("rawFile"),
        renderedFile = j.optStringOrNull("renderedFile"),
        videoFile = j.optStringOrNull("videoFile"),
        frames = j.optInt("frames", d.frames),
        durationMs = j.optLong("durationMs", d.durationMs),
        audio = j.optBoolean("audio", d.audio),
        difference = j.optBoolean("difference", d.difference),
        ok = j.optBoolean("ok", d.ok),
        error = j.optStringOrNull("error"),
        recovered = j.optBoolean("recovered", d.recovered),
        frozen = j.optBoolean("frozen", d.frozen),
        noiseFilter = j.optBooleanOrNull("noiseFilter"),
        detailBoost = j.optBooleanOrNull("detailBoost"),
        otherCalibration = j.optJSONObject("otherCalibration")?.toSavedCalibration(),
        otherFlattenB = j.optDoubleOrNull("otherFlattenB"),
        changedDuring = j.optJSONArray("changedDuring")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: d.changedDuring,
    )
}

private inline fun <reified E : Enum<E>> JSONObject.enumOr(key: String, default: E): E =
    enumValues<E>().firstOrNull { it.name == optString(key) } ?: default

private fun JSONObject.optStringOrNull(key: String): String? = if (has(key) && !isNull(key)) getString(key) else null
private fun JSONObject.optBooleanOrNull(key: String): Boolean? = if (has(key) && !isNull(key)) optBoolean(key) else null
private fun JSONObject.optDoubleOrNull(key: String): Double? = if (has(key) && !isNull(key)) getDouble(key) else null
private fun JSONObject.optLongOrNull(key: String): Long? = if (has(key) && !isNull(key)) getLong(key) else null

private fun SavedCalibration.toJson() = JSONObject()
    .put("a", correction.a).put("b", correction.b).put("emsAt", emsAt).put("tuAt", tuAt).put("savedAtMs", savedAtMs)
    .put("points", JSONArray().also { arr -> points.forEach { arr.put(JSONArray().put(it.first).put(it.second)) } })

private fun JSONObject.toSavedCalibration(): SavedCalibration {
    val pts = optJSONArray("points")
    return SavedCalibration(
        Correction(optDouble("a", 0.0), optDouble("b", 1.0)),
        optInt("emsAt"), optInt("tuAt"),
        if (pts == null) emptyList() else (0 until pts.length()).map { pts.getJSONArray(it).let { p -> p.getDouble(0) to p.getDouble(1) } },
        optLong("savedAtMs"),
    )
}

private fun MeasureTool.toJson(): JSONObject {
    val o = JSONObject().put("id", id).put("label", label)
    when (val s = shape) {
        is Shape.Spot -> o.put("shape", "spot").put("x", s.x).put("y", s.y)
        is Shape.Line -> o.put("shape", "line").put("x0", s.x0).put("y0", s.y0).put("x1", s.x1).put("y1", s.y1)
        is Shape.Box -> o.put("shape", "box").put("x0", s.x0).put("y0", s.y0).put("x1", s.x1).put("y1", s.y1)
        is Shape.Circle -> o.put("shape", "circle").put("cx", s.cx).put("cy", s.cy).put("r", s.r)
    }
    return o
}

/** Null for an unknown shape name or a missing coordinate (a newer or damaged file), so that tool is skipped, not the whole parse. */
private fun JSONObject.toTool(): MeasureTool? {
    fun i(k: String): Int? = if (has(k) && !isNull(k)) optInt(k) else null
    val shape = when (optString("shape")) {
        "spot" -> Shape.Spot(i("x") ?: return null, i("y") ?: return null)
        "line" -> Shape.Line(i("x0") ?: return null, i("y0") ?: return null, i("x1") ?: return null, i("y1") ?: return null)
        "box" -> Shape.Box(i("x0") ?: return null, i("y0") ?: return null, i("x1") ?: return null, i("y1") ?: return null)
        "circle" -> Shape.Circle(i("cx") ?: return null, i("cy") ?: return null, i("r") ?: return null)
        else -> return null
    }
    return MeasureTool(i("id") ?: return null, optString("label", ""), shape)
}

private fun BlendMeta.toJson(): JSONObject = JSONObject().apply {
    put("mode", mode); put("opacity", opacity)
    alignment?.let { put("alignment", it.toJson()) }
    syncMs?.let { put("syncMs", it) }
    phonePhoto?.let { put("phonePhoto", it) }
}

private fun JSONObject.toBlendMeta(): BlendMeta {
    return BlendMeta(
        mode = optString("mode", ""),
        opacity = optDouble("opacity", 0.5),
        alignment = optJSONObject("alignment")?.let(::blendAlignmentOf),
        syncMs = optLongOrNull("syncMs"),
        phonePhoto = optStringOrNull("phonePhoto"),
    )
}
