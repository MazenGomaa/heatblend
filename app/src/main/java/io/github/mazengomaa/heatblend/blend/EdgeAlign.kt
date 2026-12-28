package io.github.mazengomaa.heatblend.blend

import io.github.mazengomaa.heatblend.core.BlendAlignment
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Auto-align: finds the scale and offset that lay the phone picture's edges on the thermal picture's edges.
 * Pure Kotlin, off the main thread; allocates its own work arrays (one run per tap).
 *
 * Matches which way edges run, not only how strong they are: a soft hot glow must not match any busy spot of the photo.
 * Each pixel of both blurred pictures becomes two numbers, m cos 2a and m sin 2a ([Edges]); the score is the normalised
 * sum of their products. The photo is boxed down so that one of its pixels is one thermal pixel at the starting scale.
 *
 * Search: scale 0.7..1.36 x the starting scale and offset ±0.2 (photo widths) around the start, first every 6 % and 3 px
 * at every 4th thermal pixel. The [PEAKS] best separate places are then climbed to their own tops, so that the runner-up
 * is judged as fairly as the best; the winner ends at steps of 1 % and one thermal pixel. Refuses with [TOO_FEW_EDGES]
 * when either picture has too little edge content, and with [AMBIGUOUS] when the best fit is weak or not clearly better
 * than the next one at least 0.05 away ([accepted]). A match near the start needs less of a lead: of 330 wrong pairs only
 * 4 land there, with a lead of 1.10 at most. The limits come from real captures.
 */
object EdgeAlign {
    const val TOO_FEW_EDGES = "TooFewEdges"
    const val AMBIGUOUS = "Ambiguous"

    /** A thermal edge pixel: Sobel magnitude (°C units) at least this. */
    const val THERMAL_EDGE = 2.0
    /** A photo edge pixel: Sobel magnitude (luminance 0..255 units) at least this. */
    const val PHOTO_EDGE = 60.0
    /** Fewer edge pixels than this share (in either picture): nothing to align on. */
    const val MIN_EDGE_SHARE = 0.005
    /** Wrong pairs reach 1.8 at a score of 0.14 and 1.59 at 0.17; right ones start at 1.72 and 0.19. */
    private const val AMBIGUITY_RATIO = 1.65
    private const val MIN_SCORE = 0.165
    /** Near the start (thermal pixels moved, share of the size changed) this lead is enough. */
    private const val NEAR_RATIO = 1.3
    private const val NEAR_PX = 12.0
    private const val NEAR_SIZE = 0.12
    private const val AWAY = 0.05
    /** Share of the thermal picture that must land on the photo. */
    private const val MIN_OVERLAP = 0.9
    private const val RANGE = 0.2
    private const val STEP = 3
    private const val STRIDE = 4
    private const val PEAKS = 8
    private const val SIGMA = 1.5

    sealed class Result {
        /** [alignment]: [start] with the found scale and offset; [score] how well the edges agree (0..1; right matches are about 0.2 to 0.4); [confidence] 1 − runner-up / best; [ratio] best / runner-up, null without a runner-up. */
        data class Ok(val alignment: BlendAlignment, val score: Double, val confidence: Double, val ratio: Double?) : Result()
        /** [score] and [ratio] of the best match, null when none was looked for. */
        data class Refused(val reason: String, val score: Double? = null, val ratio: Double? = null) : Result()
    }

    /**
     * [thermalC]: °C, display orientation, [tw] x [th]. [photoLum]: luminance 0..255, upright, [pw] x [ph]. [start]: the
     * current alignment (scale, offset).
     */
    fun align(thermalC: FloatArray, tw: Int, th: Int, photoLum: FloatArray, pw: Int, ph: Int, start: BlendAlignment): Result {
        val et = sobel(thermalC, tw, th)
        val gw = (tw * 1.5).roundToInt()
        val gh = (gw.toDouble() * ph / pw).roundToInt()
        val ep = sobel(boxDown(photoLum, pw, ph, gw, gh), gw, gh)
        if (share(et, THERMAL_EDGE) < MIN_EDGE_SHARE || share(ep, PHOTO_EDGE) < MIN_EDGE_SHARE) return Result.Refused(TOO_FEW_EDGES)

        val t = Edges(thermalC, tw, th)
        val pgw = (tw / start.scale).roundToInt(); val pgh = (th / start.scale).roundToInt()
        val p = Edges(boxDown(photoLum, pw, ph, pgw, pgh), pgw, pgh)
        val all = coarse(t, p, start)
        val peaks = ArrayList<Fit>()
        while (peaks.size < PEAKS) {
            val top = all.filter { f -> peaks.all { away(it, f) } }.maxByOrNull { it.score } ?: break
            peaks += top
        }
        val climbed = peaks.map { climb(t, p, it, step = 2, stride = 2) }
        val best = climbed.maxByOrNull { it.score } ?: return Result.Refused(AMBIGUOUS)
        val runnerUp = climbed.filter { away(it, best) }.maxOfOrNull { it.score }?.coerceAtLeast(0.0) ?: 0.0
        val ratio = if (runnerUp > 0) best.score / runnerUp else null
        val offPx = hypot((best.dx - start.dx) * tw / start.scale, (best.dy - start.dy) * th / start.scale)
        if (!accepted(best.score, ratio, offPx, abs(best.scale / start.scale - 1))) return Result.Refused(AMBIGUOUS, best.score, ratio)
        val r = climb(t, p, best, step = 1, stride = 1)
        return Result.Ok(start.copy(scale = r.scale, dx = r.dx, dy = r.dy), r.score, 1.0 - runnerUp / best.score, ratio)
    }

    /** [offPx]: distance from the start in thermal pixels; [sizeChange]: |scale / start scale - 1|; [ratio] null = no runner-up. */
    internal fun accepted(score: Double, ratio: Double?, offPx: Double, sizeChange: Double): Boolean {
        val near = offPx <= NEAR_PX && sizeChange <= NEAR_SIZE
        return score >= MIN_SCORE && (ratio == null || ratio >= if (near) NEAR_RATIO else AMBIGUITY_RATIO)
    }

    private class Fit(val scale: Double, val dx: Double, val dy: Double, val score: Double)

    private fun away(a: Fit, b: Fit) = abs(a.dx - b.dx) >= AWAY || abs(a.dy - b.dy) >= AWAY

    /**
     * The edges of [v] ([w] x [h]) after a blur of [SIGMA] px: [c] = m cos 2a, [s] = m sin 2a. a is the angle of the gradient,
     * doubled so that hot on cold matches cold on hot; m is the root of its strength, capped at the picture's 97th percentile.
     */
    private class Edges(v: FloatArray, val w: Int, val h: Int) {
        val c = FloatArray(w * h)
        val s = FloatArray(w * h)

        init {
            val b = gauss(v, w, h)
            val m = FloatArray(w * h)
            for (y in 1 until h - 1) for (x in 1 until w - 1) {
                val i = y * w + x
                val gx = (b[i - w + 1] + 2 * b[i + 1] + b[i + w + 1]) - (b[i - w - 1] + 2 * b[i - 1] + b[i + w - 1])
                val gy = (b[i + w - 1] + 2 * b[i + w] + b[i + w + 1]) - (b[i - w - 1] + 2 * b[i - w] + b[i - w + 1])
                m[i] = sqrt(gx * gx + gy * gy)
                c[i] = gx * gx - gy * gy
                s[i] = 2 * gx * gy
            }
            val cap = m.copyOf().apply { sort() }[(0.97 * (m.size - 1)).toInt()]
            for (i in m.indices) {
                val k = if (m[i] > 0) sqrt(minOf(m[i], cap)) / (m[i] * m[i]) else 0f
                c[i] *= k
                s[i] *= k
            }
        }
    }

    /** Every scale and offset of the search, at whole photo pixels; only those with enough overlap. */
    private fun coarse(t: Edges, p: Edges, start: BlendAlignment): List<Fit> {
        val nx = (RANGE * p.w).toInt() / STEP; val ny = (RANGE * p.h).toInt() / STEP
        val cols = 2 * nx + 1; val rows = 2 * ny + 1
        val pe = FloatArray(p.w * p.h) { p.c[it] * p.c[it] + p.s[it] * p.s[it] }
        val out = ArrayList<Fit>()
        for (k in 0 until 12) {
            val s = start.scale * (0.70 + k * 0.06)
            val sum = FloatArray(cols * rows); val energy = FloatArray(cols * rows)
            var te = 0.0
            for (y in STRIDE / 2 until t.h step STRIDE) for (x in STRIDE / 2 until t.w step STRIDE) {
                val a = t.c[y * t.w + x]; val b = t.s[y * t.w + x]
                te += a * a + b * b
                val x0 = floor((0.5 + s * ((x + 0.5) / t.w - 0.5) + start.dx) * p.w).toInt() - nx * STEP
                val y0 = floor((0.5 + s * ((y + 0.5) / t.h - 0.5) + start.dy) * p.h).toInt() - ny * STEP
                for (j in 0 until rows) {
                    val py = y0 + j * STEP
                    if (py < 0 || py >= p.h) continue
                    var o = j * cols
                    var px = x0
                    for (i in 0 until cols) {
                        if (px >= 0 && px < p.w) {
                            val q = py * p.w + px
                            sum[o] += a * p.c[q] + b * p.s[q]
                            energy[o] += pe[q]
                        }
                        o++
                        px += STEP
                    }
                }
            }
            for (j in 0 until rows) for (i in 0 until cols) {
                val dx = start.dx + (i - nx) * STEP.toDouble() / p.w; val dy = start.dy + (j - ny) * STEP.toDouble() / p.h
                val e = energy[j * cols + i] * te
                if (e > 0 && inside(s, dx) * inside(s, dy) >= MIN_OVERLAP) out += Fit(s, dx, dy, sum[j * cols + i] / sqrt(e))
            }
        }
        return out
    }

    /** Share of the thermal width (or height) that lands on the photo. */
    private fun inside(s: Double, d: Double): Double = ((minOf(1.0, 0.5 + s / 2 + d) - maxOf(0.0, 0.5 - s / 2 + d)) / s).coerceAtLeast(0.0)

    /** The best fit one [step] (% of scale, thermal pixels) around [f], read between the photo's pixels. */
    private fun climb(t: Edges, p: Edges, f: Fit, step: Int, stride: Int): Fit {
        var best = Fit(f.scale, f.dx, f.dy, -1.0)
        for (i in -1..1) for (j in -1..1) for (l in -1..1) {
            val s = f.scale * (1 + i * step * 0.01); val dx = f.dx + j * step * f.scale / t.w; val dy = f.dy + l * step * f.scale / t.h
            val v = score(t, p, s, dx, dy, stride)
            if (v > best.score) best = Fit(s, dx, dy, v)
        }
        return best
    }

    /** Agreement of the thermal edges with the photo edges they land on (bilinear), every [stride]-th thermal pixel. */
    private fun score(t: Edges, p: Edges, s: Double, dx: Double, dy: Double, stride: Int): Double {
        var sum = 0.0; var te = 0.0; var pe = 0.0
        for (y in stride / 2 until t.h step stride) {
            val gy = (0.5 + s * ((y + 0.5) / t.h - 0.5) + dy) * p.h - 0.5
            for (x in stride / 2 until t.w step stride) {
                val a = t.c[y * t.w + x]; val b = t.s[y * t.w + x]
                te += a * a + b * b
                val gx = (0.5 + s * ((x + 0.5) / t.w - 0.5) + dx) * p.w - 0.5
                if (gx < 0 || gy < 0 || gx >= p.w - 1 || gy >= p.h - 1) continue
                val x0 = gx.toInt(); val y0 = gy.toInt()
                val fx = gx - x0; val fy = gy - y0
                val i = y0 * p.w + x0
                val w00 = (1 - fx) * (1 - fy); val w10 = fx * (1 - fy); val w01 = (1 - fx) * fy; val w11 = fx * fy
                val c = p.c[i] * w00 + p.c[i + 1] * w10 + p.c[i + p.w] * w01 + p.c[i + p.w + 1] * w11
                val d = p.s[i] * w00 + p.s[i + 1] * w10 + p.s[i + p.w] * w01 + p.s[i + p.w + 1] * w11
                sum += a * c + b * d; pe += c * c + d * d
            }
        }
        return if (te > 0 && pe > 0) sum / sqrt(te * pe) else 0.0
    }

    /** Sobel gradient magnitude; the border row and column are 0. */
    internal fun sobel(v: FloatArray, w: Int, h: Int): FloatArray {
        val out = FloatArray(w * h)
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            val gx = (v[i - w + 1] + 2 * v[i + 1] + v[i + w + 1]) - (v[i - w - 1] + 2 * v[i - 1] + v[i + w - 1])
            val gy = (v[i + w - 1] + 2 * v[i + w] + v[i + w + 1]) - (v[i - w - 1] + 2 * v[i - w] + v[i - w + 1])
            out[i] = sqrt(gx * gx + gy * gy)
        }
        return out
    }

    /** Area-average resize of [v] ([w] x [h]) to [ow] x [oh] (shrinking). */
    internal fun boxDown(v: FloatArray, w: Int, h: Int, ow: Int, oh: Int): FloatArray {
        val out = FloatArray(ow * oh)
        for (oy in 0 until oh) {
            val y0 = oy * h / oh; val y1 = maxOf(y0 + 1, (oy + 1) * h / oh)
            for (ox in 0 until ow) {
                val x0 = ox * w / ow; val x1 = maxOf(x0 + 1, (ox + 1) * w / ow)
                var sum = 0.0
                for (y in y0 until y1) for (x in x0 until x1) sum += v[y * w + x]
                out[oy * ow + ox] = (sum / ((y1 - y0) * (x1 - x0))).toFloat()
            }
        }
        return out
    }

    /** Gaussian blur of [SIGMA] px (edges clamped). */
    private fun gauss(v: FloatArray, w: Int, h: Int): FloatArray {
        val r = (4 * SIGMA).toInt()
        val g = FloatArray(2 * r + 1) { exp(-(it - r) * (it - r) / (2 * SIGMA * SIGMA)).toFloat() }
        val total = g.sum()
        val tmp = FloatArray(w * h)
        val out = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0f
            for (k in -r..r) s += g[k + r] * v[y * w + (x + k).coerceIn(0, w - 1)]
            tmp[y * w + x] = s / total
        }
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0f
            for (k in -r..r) s += g[k + r] * tmp[(y + k).coerceIn(0, h - 1) * w + x]
            out[y * w + x] = s / total
        }
        return out
    }

    private fun share(v: FloatArray, threshold: Double): Double = v.count { it >= threshold }.toDouble() / v.size
}
