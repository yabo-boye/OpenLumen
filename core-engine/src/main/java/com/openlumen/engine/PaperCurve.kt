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

    /** Never aim below this, however dark the room. */
    const val DEFAULT_FLOOR_NITS: Float = 0.5f

    /**
     * Galaxy S20 FE (r8q) DisplayDeviceConfig on LineageOS 24,
     * `/vendor/etc/displayconfig/display_id_4630947232161729153.xml`:
     * backlight (0..1) against nits, without high brightness mode.
     */
    val R8Q_BACKLIGHT: FloatArray =
        floatArrayOf(0f, 0.0082f, 0.0185f, 0.0247f, 0.0658f, 0.2016f, 0.3457f, 0.4733f, 0.5247f)
    val R8Q_NITS: FloatArray =
        floatArrayOf(2f, 4.4f, 6.9f, 10.3f, 30.6f, 124.7f, 249.4f, 372f, 420f)

    val minNits: Float get() = R8Q_NITS.first()
    val maxNits: Float get() = R8Q_NITS.last()

    fun paperNits(lux: Float, offsetStops: Float, floorNits: Float = DEFAULT_FLOOR_NITS): Float {
        val l = if (lux.isFinite() && lux > 0f) lux else 0f
        // The floor moves with the offset too: in a dark room the sensor reads
        // 0 lux (1 lux steps on the S20 FE), so the floor is what you see.
        val paper = (PAPER_REFLECTANCE * l / PI.toFloat()).coerceAtLeast(floorNits.coerceAtLeast(0.05f))
        return (paper * 2.0.pow(offsetStops.toDouble()).toFloat()).coerceIn(0.05f, maxNits)
    }

    /** Backlight value for [nits], interpolating the device table. */
    fun backlightFor(nits: Float): Float {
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
