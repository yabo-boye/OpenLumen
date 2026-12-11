package com.openlumen.paper

import android.content.Context
import android.util.Log
import com.openlumen.engine.PaperCurve
import com.openlumen.engine.Su
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow

/**
 * Paper mode (fork): follows the room's light the way a sheet of paper does.
 *
 * Darkening is quick and brightening is slow, both in stops, and nothing is
 * written while the screen is off. The brightness written is also the one the
 * system keeps as the manual brightness, so the panel lights up at it instead
 * of the old saved value (the S20 FE briefly showed 420 nits on every screen
 * on while automatic brightness caught up).
 */
internal class PaperController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onDimChanged: suspend () -> Unit
) {
    @Volatile var dim: Float = 0f
        private set

    private var config = PaperConfig()
    private val samples = ArrayDeque<Float>()
    @Volatile private var medianLux: Float = -1f
    private var smoothedNits: Float? = null
    private var writtenNits: Float? = null
    private var ticker: Job? = null
    private var screenOn = true
    private var silentTicks = 0

    val active: Boolean get() = config.enabled

    suspend fun setConfig(next: PaperConfig) {
        val was = config
        config = next
        if (next.enabled && !was.enabled) {
            takeManualBrightness()
            startTicker()
        } else if (!next.enabled && was.enabled) {
            stopTicker()
            restoreBrightnessMode()
            smoothedNits = null
            writtenNits = null
            setDim(0f)
            PaperSettings.publish(PaperReading())
        } else if (next.enabled && next != was) {
            // Offset changed by hand: follow at once, the user is looking.
            smoothedNits = null
        }
    }

    fun onLux(lux: Float) {
        if (!lux.isFinite() || lux < 0f) return
        silentTicks = 0
        samples.addLast(lux)
        while (samples.size > 5) samples.removeFirst()
        medianLux = samples.sorted()[samples.size / 2]
    }

    fun screenOff() {
        screenOn = false
        stopTicker()
        samples.clear()
    }

    fun screenOn() {
        screenOn = true
        if (config.enabled) startTicker()
    }

    fun stop() {
        stopTicker()
    }

    private fun startTicker() {
        if (ticker?.isActive == true || !screenOn) return
        ticker = scope.launch {
            var last = System.nanoTime()
            while (isActive) {
                delay(TICK_MS)
                val now = System.nanoTime()
                val dt = (now - last) / 1e9f
                last = now
                step(dt)
            }
        }
    }

    private fun stopTicker() {
        ticker?.cancel()
        ticker = null
    }

    private suspend fun step(dt: Float) {
        // The light sensor only reports changes: in a dark room that holds
        // at 0 lux it may say nothing at all. After a second of silence, take
        // the silence as darkness.
        if (medianLux < 0f) {
            silentTicks++
            if (silentTicks < SILENCE_TICKS) return
            medianLux = 0f
        }
        val lux = medianLux
        val target = PaperCurve.paperNits(lux, config.offsetStops, config.floorNits)
        val current = smoothedNits
        val next = if (current == null) {
            target
        } else {
            val tau = if (target < current) FALL_TAU_S else RISE_TAU_S
            val k = 1f - exp(-dt / tau)
            // Move in stops, so a step from 1 to 2 nits feels like 100 to 200.
            val s = PaperCurve.stops(target, current) * k
            current * 2.0.pow(s.toDouble()).toFloat()
        }
        smoothedNits = next
        val written = writtenNits
        if (written == null || abs(PaperCurve.stops(next, written)) >= WRITE_THRESHOLD_STOPS) {
            write(next)
        }
        PaperSettings.publish(PaperReading(lux = lux, nits = next, dim = dim))
    }

    private suspend fun write(nits: Float) {
        val backlight = PaperCurve.backlightFor(nits)
        val res = Su.runCommand(
            "cmd display set-brightness " + String.format(Locale.US, "%.4f", backlight)
        )
        if (res.exitCode != 0) Log.w(TAG, "set-brightness failed: ${res.stdout.take(160)}")
        writtenNits = nits
        setDim(PaperCurve.dimFor(nits))
    }

    private suspend fun setDim(next: Float) {
        if (abs(next - dim) < 0.01f && !(next == 0f && dim != 0f)) return
        dim = next
        onDimChanged()
    }

    private suspend fun takeManualBrightness() {
        val res = Su.runCommand("settings get system screen_brightness_mode")
        val mode = res.stdout.trim().toIntOrNull()
        if (PaperSettings.savedBrightnessMode(context) == null && mode != null) {
            PaperSettings.saveBrightnessMode(context, mode)
        }
        Su.runCommand("settings put system screen_brightness_mode 0")
    }

    private suspend fun restoreBrightnessMode() {
        val saved = PaperSettings.savedBrightnessMode(context) ?: return
        Su.runCommand("settings put system screen_brightness_mode $saved")
        PaperSettings.saveBrightnessMode(context, null)
    }

    companion object {
        private const val TAG = "OpenLumen/Paper"
        private const val TICK_MS = 250L
        /** Time constant when the room gets darker: the screen follows quickly. */
        const val FALL_TAU_S = 1.5f
        /** When it gets brighter: slow, never a jump of light into the eyes. */
        const val RISE_TAU_S = 8f
        /** Smallest change written, in stops (about 4 percent). */
        const val WRITE_THRESHOLD_STOPS = 0.06f
        private const val SILENCE_TICKS = 4
    }
}
