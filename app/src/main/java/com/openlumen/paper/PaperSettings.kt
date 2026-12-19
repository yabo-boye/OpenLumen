package com.openlumen.paper

import android.content.Context
import android.content.SharedPreferences
import com.openlumen.engine.PaperCurve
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
    /** Warmth that follows the sun's height, continuous (0 = off). */
    val solarWarm: Float = 0f,
    /** Which sensor value is kelvin; -1 = guess. */
    val cctIndex: Int = -1,
    /** Use LineageOS's own lux-to-nits curve instead of the paper line. */
    val lineageCurve: Boolean = false
) {
    val bands: FloatArray get() = floatArrayOf(bandDark, bandIndoor, bandBright, bandSun)
}

/** Live readings the card shows. */
data class PaperReading(
    val lux: Float = -1f,
    val nits: Float = -1f,
    val dim: Float = 0f,
    /** Warmest white now (room, low light, sun), kelvin; 0 = none. */
    val roomK: Int = 0,
    val cctRaw: String = "",
    /** The colour sensor's own reading, kelvin; 0 = none. */
    val sensorK: Int = 0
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
            solarWarm = p.getFloat("solar_warm", 0f),
            cctIndex = p.getInt("cct_index", -1),
            lineageCurve = p.getBoolean("lineage_curve", false)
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
                solarWarm = it.solarWarm.coerceIn(0f, 1f),
                cctIndex = it.cctIndex.coerceIn(-1, 7)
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
            ?.putFloat("low_light_warm", next.lowLightWarm)?.putFloat("solar_warm", next.solarWarm)
            ?.putInt("cct_index", next.cctIndex)?.putBoolean("lineage_curve", next.lineageCurve)?.apply()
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
