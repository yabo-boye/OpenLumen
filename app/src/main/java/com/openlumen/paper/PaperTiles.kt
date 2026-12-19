package com.openlumen.paper

import android.content.Context
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.openlumen.engine.PaperLearning
import java.util.Locale

/**
 * Fork: the Papel's everyday controls outside the app, as Quick Settings
 * tiles and notification actions: on/off, darker and brighter here (learned
 * for this room, see [PaperSettings.nudge]) and the pace. All go through
 * [PaperActions] so a tile and a notification button do the same thing.
 */
object PaperActions {
    const val OP_TOGGLE = "toggle"
    const val OP_DARKER = "darker"
    const val OP_BRIGHTER = "brighter"
    const val OP_PACE = "pace"

    fun run(context: Context, op: String) {
        PaperSettings.init(context)
        when (op) {
            OP_TOGGLE -> PaperSettings.update(context) { it.copy(enabled = !it.enabled) }
            OP_DARKER -> nudge(context, -PaperLearning.STEP_STOPS)
            OP_BRIGHTER -> nudge(context, PaperLearning.STEP_STOPS)
            OP_PACE -> PaperSettings.update(context) {
                it.copy(
                    pace = when (it.pace) {
                        PaperPace.CONTINUOUS -> PaperPace.CALM
                        PaperPace.CALM -> PaperPace.ONE_SHOT
                        PaperPace.ONE_SHOT -> PaperPace.CONTINUOUS
                    }
                )
            }
        }
    }

    private fun nudge(context: Context, delta: Float) {
        if (!PaperSettings.config.value.enabled) return
        val lux = PaperSettings.reading.value.rawLux
        if (lux >= 0f) PaperSettings.nudge(context, lux, delta)
    }

    fun paceName(p: PaperPace): String = when (p) {
        PaperPace.CONTINUOUS -> "Contínuo"
        PaperPace.CALM -> "Calmo"
        PaperPace.ONE_SHOT -> "Só ao acender"
    }

    /** "12 nits · 40 lux", or empty when there is no reading yet. */
    fun readingText(): String {
        val r = PaperSettings.reading.value
        if (r.nits <= 0f || r.lux < 0f) return ""
        val n = if (r.nits < 10f) String.format(Locale.US, "%.1f", r.nits) else String.format(Locale.US, "%.0f", r.nits)
        return String.format(Locale.US, "%s nits · %.0f lux", n, r.lux)
    }
}

abstract class PaperTileService : TileService() {
    protected abstract val op: String

    override fun onStartListening() {
        super.onStartListening()
        PaperSettings.init(this)
        refresh()
    }

    override fun onClick() {
        super.onClick()
        PaperActions.run(this, op)
        refresh()
    }

    protected abstract fun render(tile: Tile, config: PaperConfig)

    private fun refresh() {
        val tile = qsTile ?: return
        render(tile, PaperSettings.config.value)
        tile.updateTile()
    }

    protected fun Tile.sub(text: String) {
        if (Build.VERSION.SDK_INT >= 29) subtitle = text
    }
}

class PaperToggleTileService : PaperTileService() {
    override val op = PaperActions.OP_TOGGLE
    override fun render(tile: Tile, config: PaperConfig) {
        tile.label = "Papel"
        tile.state = if (config.enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.sub(if (config.enabled) PaperActions.readingText().ifEmpty { "ligado" } else "desligado")
    }
}

class PaperDarkerTileService : PaperTileService() {
    override val op = PaperActions.OP_DARKER
    override fun render(tile: Tile, config: PaperConfig) {
        tile.label = "Papel −"
        tile.state = if (config.enabled) Tile.STATE_INACTIVE else Tile.STATE_UNAVAILABLE
        tile.sub(if (config.enabled) PaperActions.readingText().ifEmpty { "mais escuro aqui" } else "Papel desligado")
    }
}

class PaperBrighterTileService : PaperTileService() {
    override val op = PaperActions.OP_BRIGHTER
    override fun render(tile: Tile, config: PaperConfig) {
        tile.label = "Papel +"
        tile.state = if (config.enabled) Tile.STATE_INACTIVE else Tile.STATE_UNAVAILABLE
        tile.sub(if (config.enabled) PaperActions.readingText().ifEmpty { "mais claro aqui" } else "Papel desligado")
    }
}

class PaperPaceTileService : PaperTileService() {
    override val op = PaperActions.OP_PACE
    override fun render(tile: Tile, config: PaperConfig) {
        tile.label = "Papel: ritmo"
        tile.state = if (config.enabled) Tile.STATE_ACTIVE else Tile.STATE_UNAVAILABLE
        tile.sub(PaperActions.paceName(config.pace))
    }
}
