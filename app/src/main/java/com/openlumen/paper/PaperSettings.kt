package com.openlumen.paper

import android.content.Context
import android.content.SharedPreferences
import com.openlumen.engine.PaperCurve
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Paper mode settings (fork). Kept apart from the main schema on purpose. */
data class PaperConfig(
    val enabled: Boolean = false,
    val offsetStops: Float = 0f,
    val floorNits: Float = PaperCurve.DEFAULT_FLOOR_NITS
)

/** Live readings the card shows. */
data class PaperReading(val lux: Float = -1f, val nits: Float = -1f, val dim: Float = 0f)

object PaperSettings {
    private const val FILE = "paper_mode"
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
        _config.value = PaperConfig(
            enabled = p.getBoolean("enabled", false),
            offsetStops = p.getFloat("offset", 0f),
            floorNits = p.getFloat("floor", PaperCurve.DEFAULT_FLOOR_NITS)
        )
    }

    fun update(context: Context, change: (PaperConfig) -> PaperConfig) {
        init(context)
        val next = change(_config.value).let {
            it.copy(offsetStops = it.offsetStops.coerceIn(-4f, 4f), floorNits = it.floorNits.coerceIn(0.05f, 20f))
        }
        _config.value = next
        sp?.edit()?.putBoolean("enabled", next.enabled)?.putFloat("offset", next.offsetStops)
            ?.putFloat("floor", next.floorNits)?.apply()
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
