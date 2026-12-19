package com.openlumen.location

import android.os.SystemClock
import com.openlumen.engine.Su

/**
 * Fork (Papel build 2): the system's last known location, read as root.
 *
 * The app only holds coarse "while in use" location (background location is
 * stripped from the manifest on purpose). Paper mode runs in the background
 * all day and needs the sun's height, so with root it reads what the system
 * already knows, from `dumpsys location`, without asking any provider for a
 * new fix and without keeping anything but the coordinates the schedule
 * already stores. Read only; nothing is written to the system.
 */
internal object RootLocation {

    private val LOCATION = Regex("""Location\[(\w+)\s+(-?\d+(?:\.\d+)?),\s*(-?\d+(?:\.\d+)?)([^\]]*)\]""")
    private val ET = Regex("""et=\+?((?:\d+d)?(?:\d+h)?(?:\d+m)?(?:\d+s)?(?:\d+ms)?)""")

    suspend fun fix(nowMs: Long = System.currentTimeMillis()): LocationFix? {
        val res = runCatching { Su.runCommand("dumpsys location | grep -F 'Location['") }.getOrNull() ?: return null
        if (res.exitCode != 0) return null
        return parse(res.stdout, nowMs, SystemClock.elapsedRealtime())
    }

    /** The newest fix in the dump; providers in this order break a tie. */
    fun parse(dump: String, nowMs: Long, elapsedNowMs: Long): LocationFix? {
        val order = listOf("fused", "network", "gps")
        return LOCATION.findAll(dump).mapNotNull { m ->
            val lat = m.groupValues[2].toDoubleOrNull() ?: return@mapNotNull null
            val lng = m.groupValues[3].toDoubleOrNull() ?: return@mapNotNull null
            if (lat == 0.0 && lng == 0.0) return@mapNotNull null
            val et = ET.find(m.groupValues[4])?.groupValues?.get(1)?.let(::elapsedMs)
            // Without an age, call it six hours old: usable, never "fresh".
            val ageMs = if (et != null && et <= elapsedNowMs) elapsedNowMs - et else 6L * 3600_000
            Triple(m.groupValues[1], LocationFix(lat, lng, nowMs - ageMs), ageMs)
        }.sortedWith(
            compareBy<Triple<String, LocationFix, Long>> { it.third }
                .thenBy { order.indexOf(it.first).let { i -> if (i < 0) 9 else i } }
        ).firstOrNull()?.second
    }

    /** "1d2h3m4s567ms" to milliseconds. */
    fun elapsedMs(s: String): Long? {
        if (s.isEmpty()) return null
        var total = 0L
        Regex("""(\d+)(ms|d|h|m|s)""").findAll(s).forEach { m ->
            val n = m.groupValues[1].toLong()
            total += when (m.groupValues[2]) {
                "d" -> n * 86_400_000
                "h" -> n * 3_600_000
                "m" -> n * 60_000
                "s" -> n * 1_000
                else -> n
            }
        }
        return total
    }
}
