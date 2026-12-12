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
    /** Follows the room all the time, past small flickers, gliding in ~2 s. */
    CONTINUOUS,
    /** Sets the brightness at screen on; then only for a big change that holds 10 s. */
    CALM,
    /** Only at screen on, like Lineage's one-shot automatic brightness. */
    ONE_SHOT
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
    val followRoomColor: Boolean = false
)

/** Live readings the card shows. */
data class PaperReading(
    val lux: Float = -1f,
    val nits: Float = -1f,
    val dim: Float = 0f,
    val roomK: Int = 0,
    val cctRaw: String = ""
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
            followRoomColor = p.getBoolean("room_color", false)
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
                yellow = it.yellow.coerceIn(0f, 1f)
            )
        }
        _config.value = next
        sp?.edit()?.putBoolean("enabled", next.enabled)?.putFloat("offset", next.offsetStops)
            ?.putFloat("floor", next.floorNits)?.putString("pace", next.pace.name)
            ?.putFloat("tint", next.tint)?.putFloat("yellow", next.yellow)
            ?.putBoolean("room_color", next.followRoomColor)?.apply()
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
