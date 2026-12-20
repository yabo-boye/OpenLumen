package com.openlumen.paper

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Log
import com.openlumen.engine.PaperCalibration
import com.openlumen.engine.PaperCurve
import com.openlumen.engine.PaperLearning
import com.openlumen.engine.PaperStock
import com.openlumen.engine.Su
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign

/**
 * Paper mode v2 (fork): follows the room's light the way a sheet of paper does.
 *
 * Two things are kept apart. The goal (what the room asks for) only changes
 * for a real change of light, past small flickers and shadows, and how often
 * it may change depends on [PaperPace]. The brightness on screen then glides
 * to the goal in small steps (a few percent each, about 20 a second, through
 * one root shell). In continuous pace a change ends in about 0.3 s, with
 * the room, the way paper changes: a change that lags the room is what looks
 * artificial (thread of 12 Dec).
 *
 * At screen on the panel starts at the last brightness written, which is also
 * the system's saved manual brightness, so it never lights up brighter than
 * it was. Nothing is written while the screen is off.
 */
internal class PaperController(
    private val context: Context,
    private val scope: CoroutineScope,
    /** Sun height in degrees for the saved location, or null if none. */
    private val sunElevation: (Long) -> Float? = { null },
    /** Bedtime as minutes after midnight, for the deepening after dark. */
    private val bedtimeMinutes: () -> Int? = { null },
    private val onLookChanged: suspend () -> Unit
) {
    @Volatile var dim: Float = 0f
        private set

    /** Paper white times room warmth, before the preset; see [colorFor]. */
    @Volatile var roomK: Int = 0
        private set

    private var config = PaperConfig()
    private val samples = ArrayDeque<Float>()
    @Volatile private var medianLux: Float = -1f
    private var shownNits: Float? = null
    private var writtenNits: Float? = null
    private var goalNits: Float? = null
    private var candidateSince: Long = 0L
    private var candidateDir = 0f
    private var wakeAt = 0L
    private var waking = false
    private var oneShotDone = false
    private var calmReadjust = false
    private var ticker: Job? = null
    private var screenOn = true
    private var silentTicks = 0
    private var lastLogAt = 0L

    val active: Boolean get() = config.enabled

    /**
     * Luminance of the screen's white through the colour matrix (before any
     * dim), 0..1, set by the service on every look change. A warm white has
     * less: 1900 K keeps about 55%.
     */
    @Volatile var whiteLuminance: Float = 1f
    val tint: Float get() = config.tint
    val yellow: Float get() = config.yellow
    val followRoomColor: Boolean get() = config.followRoomColor
    val stock: PaperStock get() = config.stock

    suspend fun setConfig(next: PaperConfig) {
        val was = config
        config = next
        if (next.enabled && !was.enabled) {
            takeManualBrightness()
            startWake()
            startTicker()
            updateColorSensor()
            onLookChanged()
        } else if (!next.enabled && was.enabled) {
            stopTicker()
            updateColorSensor()
            restoreBrightnessMode()
            shownNits = null
            writtenNits = null
            goalNits = null
            roomK = 0
            warmK = 0
            warmMired = 0f
            glideColor = false
            setDim(0f)
            onLookChanged()
            PaperSettings.publish(PaperReading())
        } else if (next.enabled && next != was) {
            PaperLog.write(context, "correction", medianLux, shownNits ?: -1f, roomK, cctRaw, next)
            if (next.offsetStops != was.offsetStops || next.floorNits != was.floorNits ||
                next.pace != was.pace || next.lineageCurve != was.lineageCurve || next.bands.contentEquals(was.bands).not() || next.film != was.film ||
                next.stock != was.stock || next.calibration != was.calibration ||
                next.useCalibration != was.useCalibration || next.learned != was.learned
            ) {
                // Moved by hand: the user is looking, follow at once.
                goalNits = null
                oneShotDone = false
            }
            if (next.lowLightWarm != was.lowLightWarm || next.lowLightFromLux != was.lowLightFromLux || next.solarWarm != was.solarWarm) {
                // Moved by hand: show the new colour at once, not over a minute.
                glideColor = false
                sunNightShown = -1f
                warmCheckAt = 0L
            }
            if (next.followRoomColor != was.followRoomColor || next.cctIndex != was.cctIndex) {
                cctSamples.clear()
                updateColorSensor()
                if (!next.followRoomColor) roomK = 0
                warmCheckAt = 0L
            }
            onLookChanged()
        }
    }

    fun onLux(lux: Float) {
        if (!lux.isFinite() || lux < 0f) return
        silentTicks = 0
        // Raw: the film factor is applied in step(), and not at all when the
        // sheet test for this film already saw the room through the film.
        samples.addLast(lux)
        while (samples.size > LUX_MEDIAN) samples.removeFirst()
        medianLux = samples.sorted()[samples.size / 2]
    }

    fun screenOff() {
        // A sheet test never outlives the screen: the brightness must not stay
        // frozen at a hand-set value once the user has left.
        if (PaperSettings.calibrating.value != null) PaperSettings.setCalibrating(null)
        if (config.enabled && config.autoTheme && luxLogEma.isFinite()) {
            // Dark to light theme is a big change of light on screen, so it
            // happens only here, with the panel off: never a flash.
            val lux = 10.0.pow(luxLogEma.toDouble()).toFloat()
            val wantLight = when (lightTheme) {
                true -> lux >= config.themeLux / 2f
                false -> lux >= config.themeLux
                null -> lux >= config.themeLux
            }
            if (wantLight != lightTheme) {
                lightTheme = wantLight
                scope.launch {
                    Su.runCommand("cmd uimode night " + if (wantLight) "no" else "yes")
                }
            }
        }
        screenOn = false
        stopTicker()
        updateColorSensor()
        samples.clear()
        medianLux = -1f
    }

    fun screenOn() {
        screenOn = true
        // Keep gliding from where the colour was; the time off does not count.
        lastWarmAt = 0L
        lastSunAt = 0L
        if (config.enabled) {
            startWake()
            startTicker()
            updateColorSensor()
        }
    }

    fun stop() {
        stopTicker()
        screenOn = false
        updateColorSensor()
    }

    private fun startWake() {
        wakeAt = System.nanoTime()
        waking = true
        oneShotDone = false
        calmReadjust = false
        candidateDir = 0f
    }

    private fun startTicker() {
        if (ticker?.isActive == true || !screenOn) return
        ticker = scope.launch {
            var last = System.nanoTime()
            while (isActive) {
                delay(TICK_MS)
                val now = System.nanoTime()
                val dt = ((now - last) / 1e9f).coerceIn(0.001f, 0.5f)
                last = now
                step(now, dt)
            }
        }
    }

    private fun stopTicker() {
        ticker?.cancel()
        ticker = null
    }

    /** Slow average of the light (log10 lux, ~5 s), for the theme decision. */
    private var luxLogEma: Float = Float.NaN
    /** The theme this controller last set; null = not set yet. */
    private var lightTheme: Boolean? = null
    private var wasChecking = false

    private suspend fun step(now: Long, dt: Float) {
        // The light sensor only reports changes: in a dark room that holds
        // at 0 lux it may say nothing at all. After a second of silence, take
        // the silence as darkness.
        if (medianLux < 0f) {
            silentTicks++
            if (silentTicks < SILENCE_TICKS) return
            medianLux = 0f
        }
        val rawLux = medianLux
        val calibrated = config.calibrated
        // The sheet test was done through the film, so its lux and nits already
        // carry the film; only the guessed film factors need applying otherwise.
        val lux = if (calibrated) rawLux else rawLux * config.film.sensorFactor
        val l10 = kotlin.math.log10(lux.coerceAtLeast(0.5f))
        luxLogEma = if (luxLogEma.isNaN()) l10 else luxLogEma + (l10 - luxLogEma) * (dt / 5f).coerceAtMost(1f)
        val bands = PaperCurve.bandStops(lux, config.bands)
        if (PaperSettings.calibrating.value != null &&
            android.os.SystemClock.elapsedRealtime() - PaperSettings.calibratingTouchedMs > SHEET_TEST_IDLE_MS
        ) {
            PaperSettings.setCalibrating(null)
        }
        val checking = PaperSettings.calibrating.value
        if (checking == null && wasChecking) goalNits = null
        wasChecking = checking != null
        val (askedRaw, source) = when {
            checking != null -> checking to "teste da folha"
            calibrated -> {
                var base = PaperCalibration.nits(lux, config.points) ?: config.floorNits
                // Without a sheet-test point in the dark, the dark-room slider
                // still holds the floor (the curve would follow paper down to ~0).
                if (config.points.none { it.lux <= DARK_POINT_LUX }) base = base.coerceAtLeast(config.floorNits)
                val learn = PaperLearning.stopsAt(rawLux, config.learnPoints)
                (base * 2.0.pow((config.offsetStops + bands + learn).toDouble()).toFloat())
                    .coerceIn(0.05f, PaperCurve.maxNits) to (if (config.learnPoints.isEmpty()) "folha" else "folha + aprendido")
            }
            else -> {
                val learn = PaperLearning.stopsAt(rawLux, config.learnPoints)
                PaperCurve.paperNits(
                    lux, config.offsetStops, config.floorNits, bands + config.film.screenStops + learn,
                    config.lineageCurve, config.stock.reflectance
                ) to ((if (config.lineageCurve) "Lineage" else "papel") + (if (config.learnPoints.isEmpty()) "" else " + aprendido"))
            }
        }
        // Give back some of the light the warm white takes away. Applied to
        // the goal like any other change, so it follows the colour's own slow
        // glide; at most 1.5 stops.
        val asked = if (config.warmCompensation > 0f && checking == null) {
            val y = whiteLuminance.coerceIn(0.05f, 1f)
            val stopsBack = (config.warmCompensation * -kotlin.math.log2(y)).coerceAtMost(1.5f)
            (askedRaw * 2.0.pow(stopsBack.toDouble()).toFloat()).coerceAtMost(PaperCurve.maxNits)
        } else askedRaw
        val shown = shownNits ?: asked.also { shownNits = it }
        val sinceWake = (now - wakeAt) / 1e9f

        // 1) The goal.
        val goal = goalNits
        when {
            checking != null -> {
                // Sheet test: the user is matching by hand, follow at once.
                goalNits = checking
                waking = false
                candidateDir = 0f
            }
            goal == null -> {
                goalNits = asked
                calmReadjust = false
            }
            waking && config.pace != PaperPace.CONTINUOUS -> {
                // Read the room for half a second, then decide once. One-shot
                // (like Lineage's) always takes what the room asks, then holds;
                // calm only goes darker at once, or brighter by 2x or more.
                if (sinceWake >= WAKE_READ_S) {
                    waking = false
                    oneShotDone = true
                    val d = PaperCurve.stops(asked, shown)
                    if (config.pace == PaperPace.ONE_SHOT || d < 0f || d >= 1f) goalNits = asked
                    calmReadjust = false
                }
            }
            config.pace == PaperPace.ONE_SHOT -> Unit
            config.pace == PaperPace.CALM -> {
                // Only a big change (4x) that holds for 10 s, then slowly.
                val d = PaperCurve.stops(asked, goal)
                if (abs(d) >= 2f && sign(d) == candidateDir) {
                    if ((now - candidateSince) / 1e9f >= CALM_HOLD_S) {
                        goalNits = asked
                        calmReadjust = true
                        candidateDir = 0f
                    }
                } else if (abs(d) >= 2f) {
                    candidateDir = sign(d)
                    candidateSince = now
                } else {
                    candidateDir = 0f
                }
            }
            else -> {
                waking = false
                // Continuous: past flickers. A real change (over a third of a
                // stop) must hold briefly; a slow drift is followed too.
                val d = PaperCurve.stops(asked, goal)
                // A sudden fall to near darkness is usually a hand or a
                // pocket over the sensor: hold the brightness a while longer.
                val occluded = d < 0f && lux <= OCCLUDED_LUX && goal > config.floorNits * 1.5f
                // The sensor sits beside the camera: a hand, the body or a
                // tilt changes what it sees while the room stays the same,
                // and the paper beside the phone would not change. A change
                // only counts once it holds; the bigger the jump, the longer,
                // since big jumps that vanish are hands and tilts. A real
                // lamp switched on or off holds and is followed.
                val big = abs(d) >= BIG_STOPS
                val hold = config.reaction.scale * when {
                    occluded -> OCCLUDED_HOLD_S
                    big && d < 0f -> BIG_FALL_HOLD_S
                    big -> BIG_RISE_HOLD_S
                    d > 0f -> RISE_HOLD_S
                    else -> FALL_HOLD_S
                }
                val dir = sign(d)
                if (abs(d) >= CHANGE_STOPS) {
                    if (dir != candidateDir) {
                        candidateDir = dir
                        candidateSince = now
                    } else if ((now - candidateSince) / 1e9f >= hold) {
                        goalNits = asked
                        candidateDir = 0f
                    }
                } else if (abs(d) >= DRIFT_STOPS) {
                    if (dir != candidateDir) {
                        candidateDir = dir
                        candidateSince = now
                    } else if ((now - candidateSince) / 1e9f >= DRIFT_HOLD_S) {
                        goalNits = asked
                        candidateDir = 0f
                    }
                } else {
                    candidateDir = 0f
                }
            }
        }

        // 2) The glide.
        val target = goalNits ?: asked
        val delta = PaperCurve.stops(target, shown)
        val next = if (abs(delta) < 0.005f) {
            target
        } else {
            val maxRate = when {
                calmReadjust -> CALM_RATE
                delta > 0f -> RISE_RATE
                else -> FALL_RATE
            }
            val eased = delta * (1f - exp(-dt / GLIDE_TAU_S))
            val minStep = MIN_RATE * dt
            val limited = sign(delta) * min(max(abs(eased), minStep), maxRate * dt)
            val s = if (abs(limited) > abs(delta)) delta else limited
            shown * 2.0.pow(s.toDouble()).toFloat()
        }
        shownNits = next
        val written = writtenNits
        if (written == null ||
            abs(PaperCurve.stops(next, written)) >= WRITE_STEP_STOPS ||
            (next == target && next != written)
        ) {
            write(next)
        }
        refreshWarmth(now)
        PaperSettings.publish(
            PaperReading(
                lux = lux, rawLux = rawLux, nits = next, dim = dim, roomK = warmK,
                cctRaw = cctRaw, sensorK = roomK, source = source
            )
        )
        if (now - lastLogAt >= LOG_EVERY_NS) {
            lastLogAt = now
            PaperLog.write(context, "sample", lux, next, roomK, cctRaw, config)
        }
    }

    /** The warmest of the room, the low light and the sun, as kelvin; 0 = none. */
    @Volatile var warmK: Int = 0
        private set
    private var warmCheckAt = 0L

    /**
     * Colour sources are compared in mired, so the blend is even. Checked
     * five times a second; the look is redone only past a few mired, which is
     * too little to see, so the colour glides rather than steps.
     */
    private suspend fun refreshWarmth(now: Long) {
        if (now - warmCheckAt < 200_000_000L) return
        warmCheckAt = now
        val lux = medianLux.coerceAtLeast(0f)
        val room = if (config.followRoomColor && roomK > 0) PaperCurve.mired(roomK) else 0f
        val low = PaperCurve.lowLightMired(lux, config.lowLightWarm, config.lowLightFromLux.toFloat())
        // The sun is handled apart (see [sunNight]): it may make the white
        // cooler as well as warmer, and it must stay continuous when the
        // schedule swaps the day white for the night preset at sunset.
        refreshSun(now)
        val k = PaperCurve.warmestKelvin(room, low)
        // Glide in mired with the eye's own pace: chromatic adaptation takes
        // tens of seconds (about 90% in a minute), so a colour that moves
        // faster than that is seen as the screen changing colour, a lamp,
        // rather than as the room. No warmth glides back to the 4000 K start
        // of the scales, where it has no effect on a warmer preset.
        val target = if (k > 0) PaperCurve.mired(k) else PaperCurve.REF_MIRED
        val dtS = if (lastWarmAt == 0L) 0f else (now - lastWarmAt) / 1e9f
        lastWarmAt = now
        warmMired = if (warmMired <= 0f || !glideColor) target
        else warmMired + (target - warmMired) * (1f - exp(-dtS / COLOR_TAU_S))
        glideColor = true
        val nextK = if (k == 0 && warmMired <= PaperCurve.REF_MIRED + 1f) 0 else PaperCurve.kelvinOf(warmMired)
        val oldM = if (warmK > 0) PaperCurve.mired(warmK) else PaperCurve.REF_MIRED
        if (abs(warmMired - oldM) >= COLOR_STEP_MIRED || (nextK == 0) != (warmK == 0)) {
            warmK = nextK
            onLookChanged()
        }
    }

    /**
     * The sun's way to night, 0 (high sun) .. 1 (dark), gliding at the eye's
     * pace, or -1 when the solar curve is off or there is no location. The
     * service turns it into a white between the day and night ones.
     */
    @Volatile var sunNight: Float = -1f
        private set
    private var sunNightShown = -1f
    private var lastSunAt = 0L

    private suspend fun refreshSun(now: Long) {
        val elev = if (config.solarWarm > 0f) sunElevation(System.currentTimeMillis()) else null
        if (elev == null) {
            lastSunAt = 0L
            if (sunNight >= 0f) { sunNight = -1f; sunNightShown = -1f; onLookChanged() }
            return
        }
        val target = PaperCurve.sunNightFraction(elev)
        val dtS = if (lastSunAt == 0L) 0f else (now - lastSunAt) / 1e9f
        lastSunAt = now
        sunNightShown = if (sunNightShown < 0f) target
        else sunNightShown + (target - sunNightShown) * (1f - exp(-dtS / COLOR_TAU_S))
        val deep = deepFraction(elev)
        if (sunNight < 0f || abs(sunNightShown - sunNight) >= 0.005f || abs(deep - deepNight) >= 0.005f) {
            sunNight = sunNightShown
            deepNight = deep
            onLookChanged()
        }
    }

    /**
     * How far the night has deepened, 0 at the end of dusk (sun at -6 deg)
     * to 1 at bedtime, by the clock; 1 from bedtime until noon, so dawn
     * starts from the deepest white. 0 before dusk in the afternoon.
     */
    @Volatile var deepNight: Float = 0f
        private set
    private var duskMs = 0L
    private var duskDay = -1

    private fun deepFraction(elevNow: Float): Float {
        if (config.solarDeepK <= 0) return 0f
        val zone = java.time.ZoneId.systemDefault()
        val now = java.time.ZonedDateTime.now(zone)
        if (now.hour < 12) return 1f
        if (elevNow > PaperCurve.SUN_NIGHT_DEG) return 0f
        // Find today's end of dusk once: step back from now until the sun
        // was above -6 deg (5-minute steps, up to 8 hours).
        if (duskDay != now.dayOfYear) {
            var t = System.currentTimeMillis()
            val stop = t - 8L * 3600_000
            while (t > stop && (sunElevation(t) ?: 90f) <= PaperCurve.SUN_NIGHT_DEG) t -= 300_000
            duskMs = t
            duskDay = now.dayOfYear
        }
        val bed = bedtimeMinutes() ?: return 0f
        val bedMs = now.toLocalDate().atStartOfDay(zone).plusMinutes(bed.toLong())
            .let { if (bed < 12 * 60) it.plusDays(1) else it }.toInstant().toEpochMilli()
        val span = (bedMs - duskMs).coerceAtLeast(30 * 60_000L)
        return ((System.currentTimeMillis() - duskMs).toFloat() / span).coerceIn(0f, 1f)
    }

    private var warmMired = 0f
    private var lastWarmAt = 0L
    /** False until the first reading, so the first colour is taken at once. */
    private var glideColor = false

    private suspend fun write(nits: Float) {
        val backlight = PaperCurve.backlightFor(nits)
        val res = Su.runCommand(
            "cmd display set-brightness " + String.format(Locale.US, "%.5f", backlight)
        )
        if (res.exitCode != 0) Log.w(TAG, "set-brightness failed: ${res.stdout.take(160)}")
        writtenNits = nits
        setDim(PaperCurve.dimFor(nits))
    }

    private suspend fun setDim(next: Float) {
        if (abs(next - dim) < 0.015f && !(next == 0f && dim != 0f)) return
        dim = next
        onLookChanged()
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

    // ---- Colour of the room's light (Samsung "light_cct" sensor) ----

    private val sensorManager by lazy { context.getSystemService(SensorManager::class.java) }
    private var cctSensor: Sensor? = null
    private var cctListening = false
    private val cctSamples = ArrayDeque<Int>()
    @Volatile private var cctRaw: String = ""

    private val cctListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val v = event.values
            cctRaw = v.take(8).withIndex().joinToString(" ") { (i, x) -> "$i=" + String.format(Locale.US, "%.0f", x) }
            val k = pickKelvin(v, config.cctIndex) ?: return
            // In the dark the colour reading means nothing; keep the last.
            if (medianLux in 0f..MIN_LUX_FOR_COLOR) return
            cctSamples.addLast(k)
            while (cctSamples.size > 7) cctSamples.removeFirst()
            val median = cctSamples.sorted()[cctSamples.size / 2]
            // Mired steps, not kelvin: 6 mired is invisible at any temperature.
            val dM = abs(PaperCurve.mired(median) - (if (roomK > 0) PaperCurve.mired(roomK) else 0f))
            if (dM >= WARM_STEP_MIRED) roomK = median
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private fun findCctSensor(): Sensor? {
        cctSensor?.let { return it }
        val all = runCatching { sensorManager?.getSensorList(Sensor.TYPE_ALL) }.getOrNull().orEmpty()
        val s = all.firstOrNull {
            it.name.contains("cct", ignoreCase = true) || it.stringType.contains("cct", ignoreCase = true)
        }
        if (s == null) Log.i(TAG, "no colour (cct) sensor") else Log.i(TAG, "cct sensor: ${s.name} / ${s.stringType}")
        cctSensor = s
        return s
    }

    private fun updateColorSensor() {
        val want = config.enabled && config.followRoomColor && screenOn
        if (want && !cctListening) {
            val s = findCctSensor() ?: return
            cctListening = runCatching {
                sensorManager?.registerListener(cctListener, s, SensorManager.SENSOR_DELAY_NORMAL) == true
            }.getOrDefault(false)
        } else if (!want && cctListening) {
            runCatching { sensorManager?.unregisterListener(cctListener) }
            cctListening = false
            cctSamples.clear()
        }
    }

    companion object {
        private const val TAG = "OpenLumen/Paper"
        private const val TICK_MS = 50L
        /** A sheet test left untouched this long ends by itself. */
        private const val SHEET_TEST_IDLE_MS = 3L * 60 * 1000
        private const val SILENCE_TICKS = 20
        /** One sensor line in the log every 30 s while the screen is on. */
        private const val LOG_EVERY_NS = 30_000_000_000L
        /** Half a second of reading at screen on (calm and one-shot). */
        const val WAKE_READ_S = 0.5f
        /** Continuous: a change bigger than this is a real one... */
        const val CHANGE_STOPS = 0.35f
        /** ...once it holds this long (brighter) or this long (darker). */
        const val RISE_HOLD_S = 0.35f
        const val FALL_HOLD_S = 0.35f
        /** Jumps of 1.5 stops or more hold longer: usually a hand or a tilt. */
        const val BIG_STOPS = 1.5f
        const val BIG_RISE_HOLD_S = 0.6f
        const val BIG_FALL_HOLD_S = 0.8f
        /** Median of this many sensor samples (~6 a second): about 0.6 s. */
        const val LUX_MEDIAN = 4
        /** A sheet-test point at or under this many lux counts as the dark room. */
        const val DARK_POINT_LUX = 3f
        /** Colour glides like the eye's own adaptation: ~90% in a minute. */
        const val COLOR_TAU_S = 25f
        /** Near-zero light after a lit room: hand or pocket until it holds. */
        const val OCCLUDED_LUX = 2f
        const val OCCLUDED_HOLD_S = 2.5f
        /** Slow drift: followed when it holds for a while. */
        const val DRIFT_STOPS = 0.2f
        const val DRIFT_HOLD_S = 3f
        /** Calm: only a 4x change that holds 10 s. */
        const val CALM_HOLD_S = 10f
        /** Glide: eased, at most these many stops per second. */
        const val GLIDE_TAU_S = 0.12f
        const val RISE_RATE = 8f
        const val FALL_RATE = 10f
        const val CALM_RATE = 0.6f
        const val MIN_RATE = 0.15f
        /** Smallest change written while gliding (1.4 percent). */
        const val WRITE_STEP_STOPS = 0.02f
        const val MIN_LUX_FOR_COLOR = 5f
        const val WARM_STEP_MIRED = 6f
        /** Smallest colour step written while gliding: far under what can be seen. */
        const val COLOR_STEP_MIRED = 1.5f

        /**
         * The S20 FE's cct sensor layout is not documented: take the first
         * value after the first that looks like a colour temperature, else
         * the first. Shown raw on the card so it can be checked.
         */
        fun pickKelvin(v: FloatArray, index: Int = -1): Int? {
            fun ok(x: Float) = x.isFinite() && x in 1500f..12000f
            if (index >= 0) return v.getOrNull(index)?.takeIf { ok(it) }?.toInt()
            for (i in 1 until v.size) if (ok(v[i])) return v[i].toInt()
            return v.firstOrNull()?.takeIf { ok(it) }?.toInt()
        }

        /**
         * Paper white (tint, cream) and, when on, the room's warmth, as
         * per-channel multipliers for a preset whose white is [presetK].
         */
        fun colorFor(
            tint: Float,
            yellow: Float,
            roomK: Int,
            presetK: Int,
            stock: PaperStock = PaperStock.NONE,
            solarK: Int = 0
        ): FloatArray {
            val p = PaperCurve.paperColor(tint, yellow)
            val w = if (solarK > 0) {
                // The sun sets the white, cooler or warmer than the preset;
                // low light or the room can still only make it warmer.
                val m = maxOf(PaperCurve.mired(solarK), if (roomK > 0) PaperCurve.mired(roomK) else 0f)
                PaperCurve.whiteShift(presetK, PaperCurve.kelvinOf(m))
            } else {
                PaperCurve.ambientWarmth(presetK, roomK)
            }
            val s = stock.rgb
            val out = floatArrayOf(p[0] * w[0] * s[0], p[1] * w[1] * s[1], p[2] * w[2] * s[2])
            val m = out.maxOrNull()?.takeIf { it > 0f } ?: 1f
            return floatArrayOf(out[0] / m, out[1] / m, out[2] / m)
        }
    }
}
