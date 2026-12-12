package com.openlumen.paper

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Paper mode log (fork): every hand correction, and one sensor line every
 * 30 s while the screen is on, so the weights of brightness and colour can
 * be fitted to what the user actually wants, and so the raw values of the
 * colour sensor (layout undocumented) can be read. CSV, in the app's
 * external files dir: Android/data/<package>/files/papel-log.csv.
 */
internal object PaperLog {
    private const val TAG = "OpenLumen/PaperLog"
    private const val FILE = "papel-log.csv"
    private const val MAX_BYTES = 2_000_000L
    private const val HEADER =
        "time,event,lux,nits,room_k,cct_raw,offset_stops,floor_nits,pace,tint,yellow,follow_room\n"
    private val io = Executors.newSingleThreadExecutor()
    private val stamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US)

    fun line(event: String, lux: Float, nits: Float, roomK: Int, cctRaw: String, c: PaperConfig, at: Date): String =
        String.format(
            Locale.US, "%s,%s,%.1f,%.2f,%d,%s,%.2f,%.2f,%s,%.2f,%.2f,%d\n",
            stamp.format(at), event, lux, nits, roomK, cctRaw.replace(',', ' '),
            c.offsetStops, c.floorNits, c.pace.name, c.tint, c.yellow, if (c.followRoomColor) 1 else 0
        )

    fun write(context: Context, event: String, lux: Float, nits: Float, roomK: Int, cctRaw: String, c: PaperConfig) {
        val text = line(event, lux, nits, roomK, cctRaw, c, Date())
        io.execute {
            runCatching {
                val dir = context.getExternalFilesDir(null) ?: context.filesDir
                val f = File(dir, FILE)
                if (f.exists() && f.length() > MAX_BYTES) {
                    f.renameTo(File(dir, "$FILE.1"))
                }
                if (!f.exists()) f.writeText(HEADER)
                f.appendText(text)
            }.onFailure { Log.w(TAG, "log failed", it) }
        }
    }
}
