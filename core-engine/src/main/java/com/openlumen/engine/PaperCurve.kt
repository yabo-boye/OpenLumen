package com.openlumen.engine

import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.pow

/**
 * Paper mode (fork): the screen's white aims at the luminance a sheet of white
 * paper would have in the same room, as in Apple's US9530362B2.
 *
 * A matte sheet of reflectance R under E lux has a luminance of R * E / pi
 * cd/m2 (nits). The user moves that up or down in photographic stops.
 *
 * The backlight does the work first; only below the panel's lowest backlight
 * does the colour matrix take over, as a dim.
 */
object PaperCurve {
    /** Reflectance of ordinary white office paper. */
    const val PAPER_REFLECTANCE: Float = 0.8f

    /** Never aim below this, however dark the room (dark-room slider). */
    const val DEFAULT_FLOOR_NITS: Float = 2f

    /**
     * Galaxy S20 FE (r8q) DisplayDeviceConfig on LineageOS 24,
     * `/vendor/etc/displayconfig/display_id_4630947232161729153.xml`:
     * backlight (0..1) against nits, without high brightness mode.
     */
    val R8Q_BACKLIGHT: FloatArray =
        floatArrayOf(0f, 0.0082f, 0.0185f, 0.0247f, 0.0658f, 0.2016f, 0.3457f, 0.4733f, 0.5247f)
    val R8Q_NITS: FloatArray =
        floatArrayOf(2f, 4.4f, 6.9f, 10.3f, 30.6f, 124.7f, 249.4f, 372f, 420f)

    /**
     * Lowest nits the backlight is asked for. Below about 4.4 nits the
     * panel has only one or two integer levels (2 -> 4.4 nits is a visible
     * step), so from here down the colour matrix dims instead, smoothly.
     */
    const val HW_FLOOR_NITS: Float = 4.4f

    val minNits: Float get() = HW_FLOOR_NITS
    val maxNits: Float get() = R8Q_NITS.last()

    fun paperNits(lux: Float, offsetStops: Float, floorNits: Float = DEFAULT_FLOOR_NITS): Float {
        val l = if (lux.isFinite() && lux > 0f) lux else 0f
        // v2: the offset moves the lit-room side only; the dark-room floor has
        // a slider of its own, so the two can be set apart.
        val paper = PAPER_REFLECTANCE * l / PI.toFloat() * 2.0.pow(offsetStops.toDouble()).toFloat()
        return paper.coerceAtLeast(floorNits.coerceAtLeast(0.05f)).coerceIn(0.05f, maxNits)
    }

    /**
     * White of the paper itself, as per-channel multipliers (max 1).
     * [tint] -1 (green) .. +1 (magenta), off the black-body line;
     * [yellow] 0..1, towards the cream of book paper, which reflects less blue.
     */
    fun paperColor(tint: Float, yellow: Float): FloatArray {
        val t = tint.coerceIn(-1f, 1f)
        val y = yellow.coerceIn(0f, 1f)
        var r = 1f
        var g = 1f
        var b = 1f
        if (t > 0f) g *= 1f - 0.12f * t else { r *= 1f + 0.08f * t; b *= 1f + 0.08f * t }
        g *= 1f - 0.05f * y
        b *= 1f - 0.22f * y
        val m = maxOf(r, g, b)
        return floatArrayOf(r / m, g / m, b / m)
    }

    /**
     * Extra warmth so the screen is never cooler than the room's light:
     * multipliers that take a white at [presetK] to one at [ambientK] when the
     * room is warmer, and leave it alone otherwise.
     */
    fun ambientWarmth(presetK: Int, ambientK: Int): FloatArray {
        if (ambientK <= 0 || ambientK >= presetK) return floatArrayOf(1f, 1f, 1f)
        val a = Kelvin.toRgb(ambientK)
        val p = Kelvin.toRgb(presetK)
        fun ratio(x: Float, y: Float) = if (y <= 0.001f) 1f else (x / y).coerceIn(0f, 1f)
        val out = floatArrayOf(ratio(a.r, p.r), ratio(a.g, p.g), ratio(a.b, p.b))
        val m = out.maxOrNull()?.takeIf { it > 0f } ?: 1f
        return floatArrayOf(out[0] / m, out[1] / m, out[2] / m)
    }

    /** Backlight value for [nits], interpolating the device table. */
    fun backlightFor(nits: Float): Float {
        if (nits <= HW_FLOOR_NITS) return backlightForTable(HW_FLOOR_NITS)
        return backlightForTable(nits)
    }

    private fun backlightForTable(nits: Float): Float {
        if (nits <= R8Q_NITS.first()) return R8Q_BACKLIGHT.first()
        for (i in 1 until R8Q_NITS.size) {
            if (nits <= R8Q_NITS[i]) {
                val t = (nits - R8Q_NITS[i - 1]) / (R8Q_NITS[i] - R8Q_NITS[i - 1])
                return R8Q_BACKLIGHT[i - 1] + t * (R8Q_BACKLIGHT[i] - R8Q_BACKLIGHT[i - 1])
            }
        }
        return R8Q_BACKLIGHT.last()
    }

    /** Matrix dim that brings the lowest backlight down to [nits]. */
    fun dimFor(nits: Float): Float =
        if (nits >= minNits) 0f else (1f - nits / minNits).coerceIn(0f, 0.9f)

    /** Log-ratio between two luminances; used for thresholds and smoothing. */
    fun stops(a: Float, b: Float): Float = (ln(a.toDouble() / b.toDouble()) / ln(2.0)).toFloat()
}
