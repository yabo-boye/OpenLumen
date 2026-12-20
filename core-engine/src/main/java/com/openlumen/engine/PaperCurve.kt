package com.openlumen.engine

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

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

    /**
     * [postStops] is applied after the floor, so it also moves the dark-room
     * level: the per-band adjustments and the screen film's compensation.
     */
    fun paperNits(
        lux: Float,
        offsetStops: Float,
        floorNits: Float = DEFAULT_FLOOR_NITS,
        postStops: Float = 0f,
        lineageCurve: Boolean = false,
        reflectance: Float = PAPER_REFLECTANCE
    ): Float {
        val l = if (lux.isFinite() && lux > 0f) lux else 0f
        if (lineageCurve) {
            val base = lineageNits(l) * 2.0.pow(offsetStops.toDouble()).toFloat()
            return (base.coerceAtLeast(floorNits.coerceAtLeast(0.05f)) *
                2.0.pow(postStops.toDouble()).toFloat()).coerceIn(0.05f, maxNits)
        }
        // v2: the offset moves the lit-room side only; the dark-room floor has
        // a slider of its own, so the two can be set apart.
        val paper = reflectance.coerceIn(0.1f, 1f) * l / PI.toFloat() * 2.0.pow(offsetStops.toDouble()).toFloat()
        val base = paper.coerceAtLeast(floorNits.coerceAtLeast(0.05f))
        return (base * 2.0.pow(postStops.toDouble()).toFloat()).coerceIn(0.05f, maxNits)
    }

    /**
     * LineageOS's own automatic-brightness curve on the S20 FE (lux -> nits),
     * for the one-shot option: the same brightness the system would pick.
     */
    private val LINEAGE_LUX = floatArrayOf(0f, 1f, 2f, 5f, 10f, 20f, 100f, 1000f, 2000f)
    private val LINEAGE_NITS = floatArrayOf(12f, 17f, 25f, 40f, 62f, 108f, 134f, 249f, 420f)

    fun lineageNits(lux: Float): Float {
        if (lux >= LINEAGE_LUX.last()) return LINEAGE_NITS.last()
        for (i in 1 until LINEAGE_LUX.size) {
            if (lux <= LINEAGE_LUX[i]) {
                val t = (lux - LINEAGE_LUX[i - 1]) / (LINEAGE_LUX[i] - LINEAGE_LUX[i - 1])
                return LINEAGE_NITS[i - 1] + t * (LINEAGE_NITS[i] - LINEAGE_NITS[i - 1])
            }
        }
        return LINEAGE_NITS.last()
    }

    // ---- Manual adjustment by light band (all 0 = no change) ----

    /** Centres of the four bands, in lux: dark room, indoors, bright, sun. */
    val BAND_LUX: FloatArray = floatArrayOf(0.5f, 30f, 600f, 8000f)

    /**
     * Stops to add at [lux]: the four band settings, blended in log-lux so the
     * brightness never steps when the light crosses a band edge.
     */
    fun bandStops(lux: Float, bands: FloatArray): Float {
        if (bands.size < 4) return 0f
        val x = log10(lux.coerceAtLeast(BAND_LUX[0]).toDouble())
        val c = DoubleArray(4) { log10(BAND_LUX[it].toDouble()) }
        if (x <= c[0]) return bands[0]
        for (i in 1 until 4) {
            if (x <= c[i]) {
                val t = ((x - c[i - 1]) / (c[i] - c[i - 1])).toFloat()
                return bands[i - 1] + t * (bands[i] - bands[i - 1])
            }
        }
        return bands[3]
    }

    // ---- Colour in mired (1,000,000 / kelvin): even steps look even ----

    fun mired(kelvin: Int): Float = 1_000_000f / kelvin.coerceAtLeast(500)

    fun kelvinOf(mired: Float): Int = (1_000_000f / mired.coerceAtLeast(50f)).toInt()

    /**
     * Warmer white the less light there is: 0 at [fromLux] and above, the
     * full [strength] at [LOW_LIGHT_START_LUX] and below, linear in log-lux
     * between. A high [fromLux] (~2000) makes a room by day warmer than the
     * street. Returned as mired to compare with the other sources; 0 = none.
     */
    fun lowLightMired(lux: Float, strength: Float, fromLux: Float = LOW_LIGHT_END_LUX): Float {
        if (strength <= 0f) return 0f
        val end = fromLux.coerceAtLeast(LOW_LIGHT_START_LUX * 2f).toDouble()
        val l = lux.coerceAtLeast(LOW_LIGHT_START_LUX)
        val f = ((log10(end) - log10(l.toDouble())) /
            (log10(end) - log10(LOW_LIGHT_START_LUX.toDouble()))).toFloat()
            .coerceIn(0f, 1f)
        return REF_MIRED + f * strength.coerceIn(0f, 1f) * (LOW_LIGHT_MAX_MIRED - REF_MIRED)
    }

    /**
     * Continuous warmth from the sun's height: none above [SOLAR_DAY_DEG],
     * easing to golden-hour amber at the horizon and to the deep end by
     * [SOLAR_NIGHT_DEG]. [strength] scales the whole curve. 0 = none.
     */
    fun solarMired(elevationDeg: Float, strength: Float): Float {
        if (strength <= 0f) return 0f
        val up = ((SOLAR_DAY_DEG - elevationDeg) / (SOLAR_DAY_DEG - SOLAR_NIGHT_DEG)).coerceIn(0f, 1f)
        val eased = up * up * (3f - 2f * up) // smoothstep
        return REF_MIRED + eased * strength.coerceIn(0f, 1f) * (SOLAR_MAX_MIRED - REF_MIRED)
    }

    /**
     * How far the sun is towards night, 0 (high sun, from [SUN_DAY_DEG] up)
     * to 1 (dark, from [SUN_NIGHT_DEG] down), eased so it moves most around
     * sunset, like daylight itself.
     */
    fun sunNightFraction(elevationDeg: Float): Float {
        val up = ((SUN_DAY_DEG - elevationDeg) / (SUN_DAY_DEG - SUN_NIGHT_DEG)).coerceIn(0f, 1f)
        return up * up * (3f - 2f * up)
    }

    /**
     * The white the sun asks for, in kelvin: the day white at high sun, the
     * night preset's white once dark, in even mired steps between. [strength]
     * 0..1 is how far towards the night white it goes.
     */
    fun solarKelvin(sunNight: Float, dayK: Int, nightK: Int, strength: Float): Int {
        val d = mired(dayK)
        val n = mired(nightK)
        return kelvinOf(d + sunNight.coerceIn(0f, 1f) * strength.coerceIn(0f, 1f) * (n - d))
    }

    /**
     * Multipliers that take a white at [presetK] to one at [targetK], warmer
     * or cooler (the largest channel stays 1).
     */
    fun whiteShift(presetK: Int, targetK: Int): FloatArray {
        if (targetK <= 0 || presetK <= 0 || targetK == presetK) return floatArrayOf(1f, 1f, 1f)
        val a = Kelvin.toRgb(targetK)
        val p = Kelvin.toRgb(presetK)
        fun ratio(x: Float, y: Float) = if (y <= 0.001f) 1f else (x / y).coerceIn(0f, 8f)
        val out = floatArrayOf(ratio(a.r, p.r), ratio(a.g, p.g), ratio(a.b, p.b))
        val m = out.maxOrNull()?.takeIf { it > 0f } ?: 1f
        return floatArrayOf(out[0] / m, out[1] / m, out[2] / m)
    }

    const val SUN_DAY_DEG = 25f
    const val SUN_NIGHT_DEG = -6f

    /** Warmest of the sources (largest mired), as kelvin; 0 if none is set. */
    fun warmestKelvin(vararg mireds: Float): Int {
        val m = mireds.maxOrNull() ?: 0f
        return if (m <= 0f) 0 else kelvinOf(m)
    }

    const val REF_MIRED = 250f          // 4000 K, where the scales start
    const val LOW_LIGHT_START_LUX = 1f
    const val LOW_LIGHT_END_LUX = 100f
    const val LOW_LIGHT_MAX_MIRED = 556f // 1800 K
    const val SOLAR_DAY_DEG = 20f
    const val SOLAR_NIGHT_DEG = -12f
    const val SOLAR_MAX_MIRED = 500f     // 2000 K

    /** Sun elevation in degrees (NOAA low-precision formulas, ~0.1 deg). */
    fun sunElevationDeg(latDeg: Double, lonDeg: Double, epochMs: Long): Float {
        val jd = epochMs / 86_400_000.0 + 2440587.5
        val n = jd - 2451545.0
        val l = Math.toRadians((280.460 + 0.9856474 * n) % 360.0)
        val g = Math.toRadians((357.528 + 0.9856003 * n) % 360.0)
        val lambda = l + Math.toRadians(1.915) * sin(g) + Math.toRadians(0.020) * sin(2 * g)
        val eps = Math.toRadians(23.439 - 0.0000004 * n)
        val decl = asin(sin(eps) * sin(lambda))
        val ra = kotlin.math.atan2(cos(eps) * sin(lambda), cos(lambda))
        val gmst = (18.697374558 + 24.06570982441908 * n) % 24.0
        val lst = Math.toRadians(((gmst * 15.0 + lonDeg) % 360.0 + 360.0) % 360.0)
        val ha = lst - ra
        val lat = Math.toRadians(latDeg)
        val sinEl = sin(lat) * sin(decl) + cos(lat) * cos(decl) * cos(ha)
        return Math.toDegrees(asin(sinEl.coerceIn(-1.0, 1.0))).toFloat()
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
