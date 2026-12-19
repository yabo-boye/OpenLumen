package com.openlumen.engine

import kotlin.math.log10
import kotlin.math.pow

/**
 * Fork (Papel build 2): black point, white point and contrast as the eye
 * reads them, on a matrix that works in linear light.
 *
 * Measured on the S20 FE (19 Dec, teste-hwc): the Qualcomm HWC honours the
 * 1015 matrix's offset column, in LINEAR light, with a precision of at least
 * 0.004. A "black point 3%" written straight as 0.03 linear cuts about 19%
 * of the grays. The sliders speak in percent of gray (what the eye sees), so
 * the value is decoded with the sRGB curve before it reaches the matrix:
 * 2% gray is 0.0015 linear, 5% is 0.0039, 10% is 0.010.
 *
 * AMOLED rule: a lit pixel is light. Black is only ever cut (a negative
 * offset), never lifted.
 */
object Srgb {
    fun toLinear(c: Float): Float {
        if (!c.isFinite()) return 0f
        val x = c.coerceIn(0f, 1f)
        return if (x <= 0.04045f) x / 12.92f else ((x + 0.055f) / 1.055f).pow(2.4f)
    }

    fun fromLinear(l: Float): Float {
        if (!l.isFinite()) return 0f
        val x = l.coerceIn(0f, 1f)
        return if (x <= 0.0031308f) x * 12.92f else 1.055f * x.pow(1f / 2.4f) - 0.055f
    }
}

/** sRGB 50% gray in linear light: the pivot the eye calls "middle". */
const val MID_GRAY_LINEAR: Float = 0.2140f

/**
 * Black and white points given in percent of gray, as the linear pair the
 * matrix takes. The defaults (0, 1) stay exactly (0, 1).
 */
fun grayLevelsToLinear(blackGray: Float, whiteGray: Float): Pair<Float, Float> {
    val (b, w) = safeLevels(blackGray, whiteGray)
    if (b == 0f && w == 1f) return 0f to 1f
    return safeLevels(Srgb.toLinear(b), Srgb.toLinear(w))
}

/**
 * Contrast around the eye's middle gray, never lifting black.
 *
 * Above 1 it is the usual stretch around 50% gray (in linear light that is
 * 0.214, not 0.5), so it cuts the darkest grays and brightens the light ones.
 * Below 1 the stretch would lift black, which on AMOLED is lit pixels, so it
 * only lowers the white instead and black stays off.
 */
fun LumenMatrix.withPerceptualContrast(contrast: Float): LumenMatrix {
    if (!contrast.isFinite() || contrast == 1f) return this
    val shifted = withContrast(contrast)
    // withContrast added (1 - c) * 0.5; swap it for the bias wanted here.
    val upstream = (1f - contrast) * 0.5f
    val wanted = if (contrast > 1f) (1f - contrast) * MID_GRAY_LINEAR else 0f
    val fix = wanted - upstream
    return shifted.copy(
        biasR = (shifted.biasR + fix).coerceIn(-1f, 0f.coerceAtLeast(biasR)),
        biasG = (shifted.biasG + fix).coerceIn(-1f, 0f.coerceAtLeast(biasG)),
        biasB = (shifted.biasB + fix).coerceIn(-1f, 0f.coerceAtLeast(biasB))
    )
}

/**
 * The levels and contrast offsets made relative to a picture the paper mode
 * dims by [dim] in the matrix. Without this a black point cut would grow,
 * relative to the picture, as the room gets darker (the offset is not scaled
 * by dim). With it, "cut the darkest 3% of grays" means the same at 2 nits
 * as at 200.
 */
fun LumenMatrix.levelsRelativeToDim(dim: Float): LumenMatrix {
    if (!dim.isFinite() || dim <= 0f) return this
    val k = (1f - dim).coerceIn(0.05f, 1f)
    val (b, w) = safeLevels(blackPoint, whitePoint)
    val nb = b * k
    val nw = (nb + (w - b)).coerceAtMost(1f)
    return copy(
        biasR = biasR.coerceAtMost(0f) * k + biasR.coerceAtLeast(0f),
        biasG = biasG.coerceAtMost(0f) * k + biasG.coerceAtLeast(0f),
        biasB = biasB.coerceAtMost(0f) * k + biasB.coerceAtLeast(0f),
        blackPoint = if (hasLevels) nb else blackPoint,
        whitePoint = if (hasLevels) nw else whitePoint
    )
}

/**
 * Reference paper for the "beautiful white" (light mode): the colour the
 * screen's white takes, and the reflectance the brightness curve uses.
 *
 * Colours are linear-light channel multipliers (max 1) relative to the
 * panel's D65 white, from typical CIELAB of each paper under D65:
 * office paper L95 b-4 (optical brighteners, a touch blue; kept nearly
 * neutral here so it is never cooler than the panel), notebook L94 b+5,
 * book cream "polen" L92 b+13, Kindle's e-ink white L90 b+4. The e-ink
 * white reflects much less than paper (about 45%), so at the same lux it is
 * dimmer: that is part of why a Kindle feels calm.
 */
enum class PaperStock(val label: String, val r: Float, val g: Float, val b: Float, val reflectance: Float) {
    NONE("Tela (sem papel)", 1f, 1f, 1f, PaperCurve.PAPER_REFLECTANCE),
    OFFICE("Sulfite", 0.985f, 0.990f, 1f, 0.88f),
    NOTEBOOK("Caderno", 1f, 0.957f, 0.875f, 0.85f),
    BOOK("Livro (pólen)", 1f, 0.875f, 0.689f, 0.81f),
    KINDLE("Kindle (e-ink)", 1f, 0.964f, 0.895f, 0.45f);

    val rgb: FloatArray get() = floatArrayOf(r, g, b)
}

/**
 * Personal brightness curve from the sheet test ("folha sob a mesma luz").
 *
 * Each point is a room (lux, as the sensor reads it through the film in use)
 * and the screen luminance the user matched to a sheet of paper held beside
 * the phone. Between points the curve is straight in log-lux / log-nits, so
 * it never steps; it is forced to never go down as the light goes up (a
 * mistaken point cannot make a brighter room give a darker screen). Past the
 * last point on either side it follows paper itself (nits proportional to
 * lux), the physics the points are samples of.
 */
data class CalPoint(val lux: Float, val nits: Float)

object PaperCalibration {
    /** Below this the sensor says 0 (dark room); points there sit here. */
    const val MIN_LUX: Float = 0.5f

    /** Points closer than this, in decades of lux, replace each other. */
    const val SAME_ROOM_DECADES: Float = 0.15f

    fun nits(lux: Float, points: List<CalPoint>): Float? {
        val pts = monotone(points)
        if (pts.isEmpty()) return null
        val x = log10(lux.coerceAtLeast(MIN_LUX))
        val xs = pts.map { log10(it.lux.coerceAtLeast(MIN_LUX)) }
        val ys = pts.map { log10(it.nits) }
        val y = when {
            x <= xs.first() -> {
                // Darker than the darkest point: follow paper down, but a
                // point taken in a dark room (sensor at its floor) holds.
                if (xs.first() <= log10(MIN_LUX) + 1e-4f) ys.first() else ys.first() + (x - xs.first())
            }
            x >= xs.last() -> ys.last() + (x - xs.last())
            else -> {
                var i = 1
                while (x > xs[i]) i++
                val t = (x - xs[i - 1]) / (xs[i] - xs[i - 1]).coerceAtLeast(1e-6f)
                ys[i - 1] + t * (ys[i] - ys[i - 1])
            }
        }
        return 10f.pow(y)
    }

    /** Sorted by lux, rooms merged, and never darker as the light rises. */
    fun monotone(points: List<CalPoint>): List<CalPoint> {
        val clean = points.filter { it.lux.isFinite() && it.nits.isFinite() && it.lux >= 0f && it.nits > 0f }
            .map { CalPoint(it.lux.coerceAtLeast(MIN_LUX), it.nits) }
            .sortedBy { it.lux }
        if (clean.isEmpty()) return emptyList()
        // Pool adjacent violators in log-nits (isotonic regression).
        val xs = ArrayList<Float>()
        val ys = ArrayList<Float>()
        val ws = ArrayList<Int>()
        for (p in clean) {
            xs.add(p.lux); ys.add(log10(p.nits)); ws.add(1)
            while (ys.size >= 2 && ys[ys.size - 2] > ys[ys.size - 1]) {
                val n = ys.size
                val w = ws[n - 2] + ws[n - 1]
                val y = (ys[n - 2] * ws[n - 2] + ys[n - 1] * ws[n - 1]) / w
                val x = 10f.pow((log10(xs[n - 2]) * ws[n - 2] + log10(xs[n - 1]) * ws[n - 1]) / w)
                ys.removeAt(n - 1); xs.removeAt(n - 1); ws.removeAt(n - 1)
                ys[n - 2] = y; xs[n - 2] = x; ws[n - 2] = w
            }
        }
        return xs.indices.map { CalPoint(xs[it], 10f.pow(ys[it])) }
    }

    /** [points] with [p] added, replacing a point from the same room. */
    fun add(points: List<CalPoint>, p: CalPoint): List<CalPoint> {
        val x = log10(p.lux.coerceAtLeast(MIN_LUX))
        return (points.filter { kotlin.math.abs(log10(it.lux.coerceAtLeast(MIN_LUX)) - x) >= SAME_ROOM_DECADES } + p)
            .sortedBy { it.lux }
    }

    /**
     * Implied reflectance of the user's "paper" at each point, nits * pi / lux.
     * Shown on the card: a steady value means the screen is behaving like
     * paper; a rising one in the dark means the eye wants more than paper
     * there (common: the eye adapts).
     */
    fun impliedReflectance(p: CalPoint): Float =
        if (p.lux < 1f) Float.NaN else p.nits * Math.PI.toFloat() / p.lux

    fun encode(points: List<CalPoint>): String =
        points.joinToString(";") { String.format(java.util.Locale.US, "%.2f:%.3f", it.lux, it.nits) }

    fun decode(s: String?): List<CalPoint> =
        s.orEmpty().split(';').mapNotNull { part ->
            val f = part.split(':')
            val l = f.getOrNull(0)?.toFloatOrNull()
            val n = f.getOrNull(1)?.toFloatOrNull()
            if (l != null && n != null && l.isFinite() && n.isFinite() && n > 0f) CalPoint(l, n) else null
        }
}

/**
 * Learning from the user's own corrections ("mais claro / mais escuro agora").
 *
 * Each correction is a room (lux) and how many stops the user moved the
 * screen there. The correction at any lux is a kernel-weighted average of the
 * saved ones (Gaussian in log-lux, half a decade wide), pulled towards zero
 * far from any of them by a small prior weight. So a correction made in the
 * living room at night changes the living room at night and its neighbours,
 * not the sun outside: the same idea as Android's adaptive brightness, which
 * learns from manual adjustments, but local and visible on the card.
 */
data class LearnPoint(val lux: Float, val stops: Float)

object PaperLearning {
    const val STEP_STOPS: Float = 1f / 3f
    const val MAX_STOPS: Float = 3f
    private const val WIDTH_DECADES: Float = 0.5f
    private const val PRIOR_WEIGHT: Float = 0.02f

    fun stopsAt(lux: Float, points: List<LearnPoint>): Float {
        if (points.isEmpty()) return 0f
        val x = log10(lux.coerceAtLeast(PaperCalibration.MIN_LUX))
        var sw = PRIOR_WEIGHT
        var s = 0f
        for (p in points) {
            val d = (log10(p.lux.coerceAtLeast(PaperCalibration.MIN_LUX)) - x) / WIDTH_DECADES
            val w = kotlin.math.exp(-d * d)
            sw += w
            s += w * p.stops
        }
        return (s / sw).coerceIn(-MAX_STOPS, MAX_STOPS)
    }

    /**
     * [points] after the user moved the screen by [delta] stops at [lux]: the
     * correction there becomes what it was plus [delta], replacing a point
     * from the same room.
     */
    fun nudge(points: List<LearnPoint>, lux: Float, delta: Float): List<LearnPoint> {
        val now = stopsAt(lux, points)
        val x = log10(lux.coerceAtLeast(PaperCalibration.MIN_LUX))
        val kept = points.filter {
            kotlin.math.abs(log10(it.lux.coerceAtLeast(PaperCalibration.MIN_LUX)) - x) >= PaperCalibration.SAME_ROOM_DECADES
        }
        // Solve for the point's own value so the curve lands on now + delta here.
        val target = (now + delta).coerceIn(-MAX_STOPS, MAX_STOPS)
        var sw = PRIOR_WEIGHT
        var s = 0f
        for (p in kept) {
            val d = (log10(p.lux.coerceAtLeast(PaperCalibration.MIN_LUX)) - x) / WIDTH_DECADES
            val w = kotlin.math.exp(-d * d)
            sw += w
            s += w * p.stops
        }
        // target = (s + 1 * v) / (sw + 1)  =>  v = target * (sw + 1) - s
        val v = (target * (sw + 1f) - s).coerceIn(-2f * MAX_STOPS, 2f * MAX_STOPS)
        return (kept + LearnPoint(lux.coerceAtLeast(0f), v)).sortedBy { it.lux }
    }

    fun encode(points: List<LearnPoint>): String =
        points.joinToString(";") { String.format(java.util.Locale.US, "%.2f:%.3f", it.lux, it.stops) }

    fun decode(s: String?): List<LearnPoint> =
        s.orEmpty().split(';').mapNotNull { part ->
            val f = part.split(':')
            val l = f.getOrNull(0)?.toFloatOrNull()
            val v = f.getOrNull(1)?.toFloatOrNull()
            if (l != null && v != null && l.isFinite() && v.isFinite()) LearnPoint(l, v) else null
        }
}
