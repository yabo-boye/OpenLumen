package com.openlumen.paper

import android.content.Context
import android.content.SharedPreferences
import com.openlumen.engine.CalPoint
import com.openlumen.engine.LearnPoint
import com.openlumen.engine.PaperLearning
import com.openlumen.engine.PaperCalibration
import com.openlumen.engine.PaperCurve
import com.openlumen.engine.PaperStock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.pow

/** How often paper mode moves the brightness. */
enum class PaperPace {
    /** Follows the room all the time, changing with it in about 0.3 s. */
    CONTINUOUS,
    /** Sets the brightness at screen on; then only for a big change that holds 10 s. */
    CALM,
    /** Only at screen on, like Lineage's one-shot automatic brightness. */
    ONE_SHOT
}

/** How long a change of light must hold before the screen follows (continuous). */
enum class PaperReaction(val scale: Float, val label: String) {
    QUICK(0.5f, "Rápida"),
    MEDIUM(1f, "Média"),
    SLOW(1.8f, "Lenta")
}

/**
 * Screen film in front of the panel and sensor. Starting values, to be set by
 * the sheet test with the film on; NONE changes nothing.
 * [sensorFactor] multiplies the lux read (a film over the sensor reads less),
 * [screenStops] is added to the brightness (a film takes some light off).
 */
enum class PaperFilm(val sensorFactor: Float, val screenStops: Float) {
    NONE(1f, 0f),
    MATTE(1.15f, 0.15f),
    GLOSSY(1.05f, 0.05f)
}

/** Paper mode settings (fork). Kept apart from the main schema on purpose. */
data class PaperConfig(
    val enabled: Boolean = false,
    /** Lit-room side, in stops: -2..+2. */
    val offsetStops: Float = 0f,
    /** Dark-room side, in nits. */
    val floorNits: Float = PaperCurve.DEFAULT_FLOOR_NITS,
    val pace: PaperPace = PaperPace.CONTINUOUS,
    /** -1 green .. +1 magenta. */
    val tint: Float = 0f,
    /** 0 white .. 1 book-paper cream. */
    val yellow: Float = 0f,
    /** Never cooler than the room's light (colour sensor). */
    val followRoomColor: Boolean = false,
    /** Extra stops per light band: dark room, indoors, bright, sun. 0 = none. */
    val bandDark: Float = 0f,
    val bandIndoor: Float = 0f,
    val bandBright: Float = 0f,
    val bandSun: Float = 0f,
    val film: PaperFilm = PaperFilm.NONE,
    /** Warmer white as the light falls (0 = off, 1 = down to 1800 K). */
    val lowLightWarm: Float = 0f,
    /** Lux where that warming starts (the street by day is far above it). */
    val lowLightFromLux: Int = 2000,
    /** Warmth that follows the sun's height, continuous (0 = off). */
    val solarWarm: Float = 0f,
    /** Solar curve ends, kelvin: the coolest white (high sun) and the warmest (night). */
    val solarNoonK: Int = 3800,
    val solarNightK: Int = 1900,
    /**
     * How much brighter the screen gets as its white warms and loses
     * luminance (a warm white is dimmer, and letters start to blur):
     * 0 = none, 1 = all of it back.
     */
    val warmCompensation: Float = 0f,
    /** Deepest white at bedtime, kelvin; 0 = no deepening after dark. */
    val solarDeepK: Int = 0,
    /** Which sensor value is kelvin; -1 = guess. */
    val cctIndex: Int = -1,
    /** Use LineageOS's own lux-to-nits curve instead of the paper line. */
    val lineageCurve: Boolean = false,
    /** Reference paper: the white's colour and the curve's reflectance. */
    val stock: PaperStock = PaperStock.NONE,
    /** Sheet-test points, per film (the film changes what both sensor and eye get). */
    val calibration: Map<PaperFilm, List<CalPoint>> = emptyMap(),
    /** Use the sheet-test curve for the current film when it has points. */
    val useCalibration: Boolean = true,
    val reaction: PaperReaction = PaperReaction.MEDIUM,
    /** Corrections learned from "mais claro / mais escuro agora", per film. */
    val learned: Map<PaperFilm, List<LearnPoint>> = emptyMap(),
    /** Light/dark system theme by the room's light, switched only while the screen is off. */
    val autoTheme: Boolean = false,
    /** Above this many lux the theme turns light. */
    val themeLux: Float = 150f
) {
    /** Points for the film in use. */
    val points: List<CalPoint> get() = calibration[film].orEmpty()
    /** Learned corrections for the film in use. */
    val learnPoints: List<LearnPoint> get() = learned[film].orEmpty()
    /** True when the brightness comes from the sheet test. */
    val calibrated: Boolean get() = useCalibration && points.isNotEmpty() && !lineageCurve

    val bands: FloatArray get() = floatArrayOf(bandDark, bandIndoor, bandBright, bandSun)
}

/** Live readings the card shows. */
data class PaperReading(
    val lux: Float = -1f,
    /** The sensor's own lux, before any film factor (what the sheet test saves). */
    val rawLux: Float = -1f,
    val nits: Float = -1f,
    val dim: Float = 0f,
    /** Warmest white now (room, low light, sun), kelvin; 0 = none. */
    val roomK: Int = 0,
    val cctRaw: String = "",
    /** The colour sensor's own reading, kelvin; 0 = none. */
    val sensorK: Int = 0,
    /** Where the brightness came from: "folha", "papel" or "Lineage". */
    val source: String = ""
)

object PaperSettings {
    private const val FILE = "paper_mode"
    const val FLOOR_MIN = 0.1f
    const val FLOOR_MAX = 16f
    private var sp: SharedPreferences? = null
    private val _config = MutableStateFlow(PaperConfig())
    val config: StateFlow<PaperConfig> = _config.asStateFlow()
    private val _reading = MutableStateFlow(PaperReading())
    val reading: StateFlow<PaperReading> = _reading.asStateFlow()

    /**
     * Sheet test in progress: the nits the user is matching to the sheet, or
     * null. Not saved: leaving the screen ends it.
     */
    private val _calibrating = MutableStateFlow<Float?>(null)
    val calibrating: StateFlow<Float?> = _calibrating.asStateFlow()

    /** Last touch of the sheet test (elapsed ms), so a forgotten test ends by itself. */
    @Volatile var calibratingTouchedMs: Long = 0L
        private set

    fun setCalibrating(nits: Float?) {
        calibratingTouchedMs = android.os.SystemClock.elapsedRealtime()
        _calibrating.value = nits?.coerceIn(0.3f, PaperCurve.maxNits)
    }

    /** Saves the point (room now, nits matched) for the film in use. */
    fun recordPoint(context: Context, lux: Float, nits: Float) {
        if (lux < 0f || !nits.isFinite()) return
        update(context) { c ->
            val next = PaperCalibration.add(c.points, CalPoint(lux, nits))
            c.copy(calibration = c.calibration + (c.film to next))
        }
    }

    /** The user asked for a brighter (+) or darker (-) screen in this room. */
    fun nudge(context: Context, rawLux: Float, deltaStops: Float) {
        if (rawLux < 0f || !deltaStops.isFinite()) return
        update(context) { c ->
            c.copy(learned = c.learned + (c.film to PaperLearning.nudge(c.learnPoints, rawLux, deltaStops)))
        }
    }

    fun forgetLearned(context: Context, film: PaperFilm) {
        update(context) { c -> c.copy(learned = c.learned - film) }
    }

    fun clearPoints(context: Context, film: PaperFilm) {
        update(context) { c -> c.copy(calibration = c.calibration - film) }
    }

    fun removePoint(context: Context, point: CalPoint) {
        update(context) { c -> c.copy(calibration = c.calibration + (c.film to (c.points - point))) }
    }

    @Synchronized
    fun init(context: Context) {
        if (sp != null) return
        // Device-protected, so the service can read it before the first unlock.
        val p = context.applicationContext.createDeviceProtectedStorageContext()
            .getSharedPreferences(FILE, Context.MODE_PRIVATE)
        sp = p
        if (!p.contains("v2")) migrateV1(p)
        _config.value = PaperConfig(
            enabled = p.getBoolean("enabled", false),
            offsetStops = p.getFloat("offset", 0f),
            floorNits = p.getFloat("floor", PaperCurve.DEFAULT_FLOOR_NITS),
            pace = runCatching { PaperPace.valueOf(p.getString("pace", null) ?: "") }
                .getOrDefault(PaperPace.CONTINUOUS),
            tint = p.getFloat("tint", 0f),
            yellow = p.getFloat("yellow", 0f),
            followRoomColor = p.getBoolean("room_color", false),
            bandDark = p.getFloat("band_dark", 0f),
            bandIndoor = p.getFloat("band_indoor", 0f),
            bandBright = p.getFloat("band_bright", 0f),
            bandSun = p.getFloat("band_sun", 0f),
            film = runCatching { PaperFilm.valueOf(p.getString("film", null) ?: "") }
                .getOrDefault(PaperFilm.NONE),
            lowLightWarm = p.getFloat("low_light_warm", 0f),
            lowLightFromLux = p.getInt("low_light_from", 2000),
            solarWarm = p.getFloat("solar_warm", 0f),
            solarNoonK = p.getInt("solar_noon_k", 3800),
            solarNightK = p.getInt("solar_night_k", 1900),
            solarDeepK = p.getInt("solar_deep_k", 0),
            warmCompensation = p.getFloat("warm_comp", 0f),
            cctIndex = p.getInt("cct_index", -1),
            lineageCurve = p.getBoolean("lineage_curve", false),
            stock = runCatching { PaperStock.valueOf(p.getString("stock", null) ?: "") }
                .getOrDefault(PaperStock.NONE),
            calibration = PaperFilm.entries.associateWith {
                PaperCalibration.decode(p.getString("cal_" + it.name, null))
            }.filterValues { it.isNotEmpty() },
            learned = PaperFilm.entries.associateWith {
                PaperLearning.decode(p.getString("learn_" + it.name, null))
            }.filterValues { it.isNotEmpty() },
            useCalibration = p.getBoolean("use_cal", true),
            reaction = runCatching { PaperReaction.valueOf(p.getString("reaction", null) ?: "") }
                .getOrDefault(PaperReaction.MEDIUM),
            autoTheme = p.getBoolean("auto_theme", false),
            themeLux = p.getFloat("theme_lux", 150f)
        )
    }

    /** v1 moved the floor with the offset; keep what the user saw in the dark. */
    private fun migrateV1(p: SharedPreferences) {
        val e = p.edit()
        if (p.contains("offset") || p.contains("floor")) {
            val off = p.getFloat("offset", 0f)
            val floor = p.getFloat("floor", 0.5f)
            e.putFloat("floor", (floor * 2.0.pow(off.toDouble()).toFloat()).coerceIn(FLOOR_MIN, FLOOR_MAX))
            e.putFloat("offset", off.coerceIn(-2f, 2f))
        }
        e.putBoolean("v2", true).apply()
    }

    fun update(context: Context, change: (PaperConfig) -> PaperConfig) {
        init(context)
        val next = change(_config.value).let {
            it.copy(
                offsetStops = it.offsetStops.coerceIn(-2f, 2f),
                floorNits = it.floorNits.coerceIn(FLOOR_MIN, FLOOR_MAX),
                tint = it.tint.coerceIn(-1f, 1f),
                yellow = it.yellow.coerceIn(0f, 1f),
                bandDark = it.bandDark.coerceIn(-2f, 2f),
                bandIndoor = it.bandIndoor.coerceIn(-2f, 2f),
                bandBright = it.bandBright.coerceIn(-2f, 2f),
                bandSun = it.bandSun.coerceIn(-2f, 2f),
                lowLightWarm = it.lowLightWarm.coerceIn(0f, 1f),
                lowLightFromLux = it.lowLightFromLux.coerceIn(20, 20000),
                solarWarm = it.solarWarm.coerceIn(0f, 1f),
                solarNoonK = it.solarNoonK.coerceIn(2000, 6500),
                solarNightK = it.solarNightK.coerceIn(1000, it.solarNoonK.coerceIn(2000, 6500)),
                warmCompensation = it.warmCompensation.coerceIn(0f, 1f),
                solarDeepK = if (it.solarDeepK <= 0) 0 else it.solarDeepK.coerceIn(800, it.solarNightK.coerceIn(1000, 6500)),
                cctIndex = it.cctIndex.coerceIn(-1, 7),
                themeLux = it.themeLux.coerceIn(5f, 5000f)
            )
        }
        _config.value = next
        sp?.edit()?.putBoolean("enabled", next.enabled)?.putFloat("offset", next.offsetStops)
            ?.putFloat("floor", next.floorNits)?.putString("pace", next.pace.name)
            ?.putFloat("tint", next.tint)?.putFloat("yellow", next.yellow)
            ?.putBoolean("room_color", next.followRoomColor)
            ?.putFloat("band_dark", next.bandDark)?.putFloat("band_indoor", next.bandIndoor)
            ?.putFloat("band_bright", next.bandBright)?.putFloat("band_sun", next.bandSun)
            ?.putString("film", next.film.name)
            ?.putFloat("low_light_warm", next.lowLightWarm)?.putInt("low_light_from", next.lowLightFromLux)?.putFloat("solar_warm", next.solarWarm)
            ?.putInt("solar_noon_k", next.solarNoonK)?.putInt("solar_night_k", next.solarNightK)?.putInt("solar_deep_k", next.solarDeepK)?.putFloat("warm_comp", next.warmCompensation)
            ?.putInt("cct_index", next.cctIndex)?.putBoolean("lineage_curve", next.lineageCurve)
            ?.putString("stock", next.stock.name)?.putString("reaction", next.reaction.name)?.putBoolean("use_cal", next.useCalibration)
            ?.putBoolean("auto_theme", next.autoTheme)?.putFloat("theme_lux", next.themeLux)
            ?.also { e ->
                PaperFilm.entries.forEach { f ->
                    val pts = next.calibration[f].orEmpty()
                    if (pts.isEmpty()) e.remove("cal_" + f.name) else e.putString("cal_" + f.name, PaperCalibration.encode(pts))
                    val lp = next.learned[f].orEmpty()
                    if (lp.isEmpty()) e.remove("learn_" + f.name) else e.putString("learn_" + f.name, PaperLearning.encode(lp))
                }
            }?.apply()
    }

    internal fun publish(reading: PaperReading) {
        _reading.value = reading
    }

    internal fun savedBrightnessMode(context: Context): Int? {
        init(context)
        return sp?.getInt("saved_mode", -1)?.takeIf { it >= 0 }
    }

    internal fun saveBrightnessMode(context: Context, mode: Int?) {
        init(context)
        sp?.edit()?.apply { if (mode == null) remove("saved_mode") else putInt("saved_mode", mode) }?.apply()
    }
}
