package com.openlumen.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.openlumen.paper.PaperConfig
import com.openlumen.paper.PaperFilm
import com.openlumen.paper.PaperPace
import com.openlumen.paper.PaperSettings
import com.openlumen.engine.PaperCurve
import java.util.Locale
import kotlin.math.ln
import kotlin.math.pow

/** Paper mode (fork): brightness follows the room like a sheet of paper. */
@Composable
fun PaperModeCard() {
    val context = LocalContext.current
    LaunchedEffect(Unit) { PaperSettings.init(context) }
    val config by PaperSettings.config.collectAsState()
    val reading by PaperSettings.reading.collectAsState()
    val save: ((PaperConfig) -> PaperConfig) -> Unit = { PaperSettings.update(context, it) }

    Card(shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("Modo papel", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "O brilho segue a luz do ambiente, como uma folha de papel. " +
                            "Deixe desligados o Extra dim e o Night Light do Android.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(checked = config.enabled, onCheckedChange = { on -> save { it.copy(enabled = on) } })
            }
            if (!config.enabled) return@Column

            Text("Ritmo", style = MaterialTheme.typography.labelLarge)
            PaceRow(config.pace == PaperPace.CONTINUOUS, "Contínuo", "segue a luz junto com o ambiente, em ~0,3 s, como papel") {
                save { it.copy(pace = PaperPace.CONTINUOUS) }
            }
            PaceRow(config.pace == PaperPace.CALM, "Calmo", "acerta ao acender; depois só mudança grande que dura 10 s") {
                save { it.copy(pace = PaperPace.CALM) }
            }
            PaceRow(config.pace == PaperPace.ONE_SHOT, "Só ao acender", "como o one-shot do Lineage: lê 0,5 s ao acender, ajusta e congela") {
                save { it.copy(pace = PaperPace.ONE_SHOT) }
            }

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("Curva do Lineage", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "mesmo brilho que o automático do sistema (0 lux = 12 nits, 100 = 134); sem isso vale a curva de papel",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(checked = config.lineageCurve, onCheckedChange = { on -> save { it.copy(lineageCurve = on) } })
            }
            val log2 = { x: Float -> (ln(x.toDouble()) / ln(2.0)).toFloat() }
            StepSlider(
                label = { v -> "No escuro: " + nits(2.0.pow(v.toDouble()).toFloat()) },
                value = log2(config.floorNits),
                range = -3f..4f,
                steps = 27
            ) { v -> save { it.copy(floorNits = 2.0.pow(v.toDouble()).toFloat()) } }
            StepSlider(
                label = { v -> "No claro: " + (if (v >= 0f) "+" else "") + String.format(Locale.US, "%.2f", v) + " stops" },
                value = config.offsetStops,
                range = -2f..2f,
                steps = 15
            ) { v -> save { it.copy(offsetStops = v) } }

            StepSlider(
                label = { v ->
                    "Matiz: " + when {
                        v < -0.01f -> String.format(Locale.US, "verde %.1f", -v)
                        v > 0.01f -> String.format(Locale.US, "magenta %.1f", v)
                        else -> "neutro"
                    }
                },
                value = config.tint,
                range = -1f..1f,
                steps = 19
            ) { v -> save { it.copy(tint = v) } }
            StepSlider(
                label = { v -> if (v < 0.01f) "Papel: branco" else String.format(Locale.US, "Papel amarelado: %.0f%%", v * 100f) },
                value = config.yellow,
                range = 0f..1f,
                steps = 9
            ) { v -> save { it.copy(yellow = v) } }

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    "Nunca mais fria que a luz do ambiente",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = config.followRoomColor,
                    onCheckedChange = { on -> save { it.copy(followRoomColor = on) } }
                )
            }

            // ---- Colour: the warmest of room, low light and sun, in mired ----
            Text("Cor da tela: vale a mais quente entre as fontes (em mired)", style = MaterialTheme.typography.labelLarge)
            StepSlider(
                label = { v -> if (v < 0.01f) "Pouca luz: sem aquecer" else String.format(Locale.US, "Pouca luz: aquece até %.0f K no escuro", PaperCurve.kelvinOf(PaperCurve.REF_MIRED + v * (PaperCurve.LOW_LIGHT_MAX_MIRED - PaperCurve.REF_MIRED)).toFloat()) },
                value = config.lowLightWarm,
                range = 0f..1f,
                steps = 9
            ) { v -> save { it.copy(lowLightWarm = v) } }
            StepSlider(
                label = { v -> if (v < 0.01f) "Curva solar: desligada" else String.format(Locale.US, "Curva solar: %.0f%% (usa a localização do Agendamento)", v * 100f) },
                value = config.solarWarm,
                range = 0f..1f,
                steps = 9
            ) { v -> save { it.copy(solarWarm = v) } }
            Text("Valor do sensor de cor que é Kelvin", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                (-1..3).forEach { i ->
                    TextButton(onClick = { save { it.copy(cctIndex = i) } }) {
                        Text((if (i < 0) "auto" else "#$i") + (if (config.cctIndex == i) " ●" else ""))
                    }
                }
            }

            // ---- Adjust by light band ----
            Text("Ajuste por faixa de luz (0 = como está)", style = MaterialTheme.typography.labelLarge)
            BandSlider("Escuro (<3 lux)", config.bandDark) { v -> save { it.copy(bandDark = v) } }
            BandSlider("Interno (~30 lux)", config.bandIndoor) { v -> save { it.copy(bandIndoor = v) } }
            BandSlider("Claro (~600 lux)", config.bandBright) { v -> save { it.copy(bandBright = v) } }
            BandSlider("Sol (>8000 lux)", config.bandSun) { v -> save { it.copy(bandSun = v) } }

            // ---- Screen film ----
            Text("Película na tela", style = MaterialTheme.typography.labelLarge)
            PaceRow(config.film == PaperFilm.NONE, "Nenhuma", "sem correção") { save { it.copy(film = PaperFilm.NONE) } }
            PaceRow(config.film == PaperFilm.MATTE, "Fosca", "sensor lê ~15% menos, tela +0,15 stop (valores iniciais)") {
                save { it.copy(film = PaperFilm.MATTE) }
            }
            PaceRow(config.film == PaperFilm.GLOSSY, "Lisa / vidro temperado", "sensor lê ~5% menos, tela +0,05 stop (valores iniciais)") {
                save { it.copy(film = PaperFilm.GLOSSY) }
            }

            if (reading.lux >= 0f) {
                Text(
                    String.format(Locale.US, "Ambiente %.0f lux · tela ", reading.lux) + nits(reading.nits) +
                        (if (reading.dim > 0f) String.format(Locale.US, " · matriz −%.0f%%", reading.dim * 100f) else "") +
                        (if (reading.roomK > 0) " · branco ${reading.roomK} K" else "") +
                        (if (config.followRoomColor) {
                            " · sensor " + (if (reading.sensorK > 0) "${reading.sensorK} K" else "?") +
                                (if (reading.cctRaw.isNotEmpty()) " (${reading.cctRaw})" else "")
                        } else ""),
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

private fun nits(n: Float): String =
    if (n < 10f) String.format(Locale.US, "%.1f nits", n) else String.format(Locale.US, "%.0f nits", n)

@Composable
private fun PaceRow(selected: Boolean, title: String, detail: String, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(detail, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun StepSlider(
    label: (Float) -> String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    onDone: (Float) -> Unit
) {
    var v by remember { mutableFloatStateOf(value.coerceIn(range)) }
    LaunchedEffect(value) { v = value.coerceIn(range) }
    Text(label(v), style = MaterialTheme.typography.bodySmall)
    Slider(
        value = v,
        onValueChange = { v = it },
        onValueChangeFinished = { onDone(v) },
        valueRange = range,
        steps = steps
    )
}

@Composable
private fun BandSlider(name: String, value: Float, onDone: (Float) -> Unit) {
    StepSlider(
        label = { v -> name + ": " + (if (v >= 0f) "+" else "") + String.format(Locale.US, "%.2f", v) + " stop" },
        value = value,
        range = -2f..2f,
        steps = 15,
        onDone = onDone
    )
}
