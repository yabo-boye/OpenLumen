package com.openlumen.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Color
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
import com.openlumen.paper.PaperReaction
import com.openlumen.paper.PaperSettings
import com.openlumen.engine.PaperCalibration
import com.openlumen.engine.PaperCurve
import com.openlumen.engine.PaperLearning
import com.openlumen.engine.PaperStock
import java.util.Locale
import kotlin.math.roundToInt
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
            PaceRow(config.pace == PaperPace.CONTINUOUS, "Contínuo", "segue mudanças que duram (0,5 s; saltos grandes 1–1,5 s, para ignorar mão e inclinação)") {
                save { it.copy(pace = PaperPace.CONTINUOUS) }
            }
            PaceRow(config.pace == PaperPace.CALM, "Calmo", "acerta ao acender; depois só mudança grande que dura 10 s") {
                save { it.copy(pace = PaperPace.CALM) }
            }
            PaceRow(config.pace == PaperPace.ONE_SHOT, "Só ao acender", "como o one-shot do Lineage: lê 0,5 s ao acender, ajusta e congela") {
                save { it.copy(pace = PaperPace.ONE_SHOT) }
            }

            if (config.pace == PaperPace.CONTINUOUS) {
                Text(
                    "Reação: espera ~" + String.format(Locale.US, "%.1f", 0.35f * config.reaction.scale) +
                        " s (saltos grandes ~" + String.format(Locale.US, "%.1f", 0.8f * config.reaction.scale) + " s)",
                    style = MaterialTheme.typography.bodySmall
                )
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    PaperReaction.entries.forEach { r ->
                        TextButton(onClick = { save { it.copy(reaction = r) } }) {
                            Text(r.label + (if (config.reaction == r) " ●" else ""))
                        }
                    }
                }
            }

            // ---- Learning: corrections in this room ----
            Text("Aqui, agora", style = MaterialTheme.typography.labelLarge)
            Text(
                "Cada toque muda 1/3 de stop neste ambiente e fica aprendido para luzes parecidas " +
                    "(não mexe no resto da curva).",
                style = MaterialTheme.typography.bodySmall
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(
                    onClick = { PaperSettings.nudge(context, reading.rawLux, -PaperLearning.STEP_STOPS) },
                    enabled = reading.rawLux >= 0f
                ) { Text("Mais escuro") }
                OutlinedButton(
                    onClick = { PaperSettings.nudge(context, reading.rawLux, PaperLearning.STEP_STOPS) },
                    enabled = reading.rawLux >= 0f
                ) { Text("Mais claro") }
            }
            if (config.learnPoints.isNotEmpty()) {
                Text(
                    "Aprendido (película atual): " + config.learnPoints.joinToString("  ·  ") {
                        String.format(Locale.US, "%.0f lux %+.2f", it.lux, PaperLearning.stopsAt(it.lux, config.learnPoints))
                    },
                    style = MaterialTheme.typography.bodySmall
                )
                TextButton(onClick = { PaperSettings.forgetLearned(context, config.film) }) {
                    Text("Esquecer o aprendido")
                }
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

            // ---- Light mode: the white of a real paper ----
            Text("Branco da tela (papel de referência)", style = MaterialTheme.typography.labelLarge)
            Text(
                "Para o modo claro: o branco toma a cor do papel escolhido e o brilho usa a " +
                    "refletância dele (o e-ink do Kindle reflete ~45%, por isso é mais calmo).",
                style = MaterialTheme.typography.bodySmall
            )
            PaperStock.entries.forEach { st ->
                PaceRow(config.stock == st, st.label, stockDetail(st)) { save { it.copy(stock = st) } }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("Tema claro/escuro pela luz", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "claro acima do limite, escuro abaixo da metade dele; só troca com a tela apagada (sem clarão)",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(checked = config.autoTheme, onCheckedChange = { on -> save { it.copy(autoTheme = on) } })
            }
            if (config.autoTheme) {
                StepSlider(
                    label = { v -> String.format(Locale.US, "Claro acima de %.0f lux", 10.0.pow(v.toDouble())) },
                    value = kotlin.math.log10(config.themeLux),
                    range = 1f..3.5f,
                    steps = 9
                ) { v -> save { it.copy(themeLux = 10.0.pow(v.toDouble()).toFloat()) } }
            }

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("Nunca mais fria que a luz do ambiente", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "experimental: o sensor de cor do S20 não entrega Kelvin (só canais crus), então hoje não muda nada",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(
                    checked = config.followRoomColor,
                    onCheckedChange = { on -> save { it.copy(followRoomColor = on) } }
                )
            }

            // ---- Colour: the warmest of room, low light and sun, in mired ----
            Text("Cor da tela: vale a mais quente entre as fontes (em mired)", style = MaterialTheme.typography.labelLarge)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("Curva solar", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "o branco segue a altura do sol: mais quente ao amanhecer, mais frio com o sol alto, " +
                            "voltando ao quente no fim da tarde. Substitui o filtro de dia e o preset da noite " +
                            "(o vermelho da hora de dormir continua). Usa a localização do Agendamento.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(
                    checked = config.solarWarm > 0f,
                    onCheckedChange = { on -> save { it.copy(solarWarm = if (on) 1f else 0f) } }
                )
            }
            if (config.solarWarm > 0f) {
                StepSlider(
                    label = { v -> String.format(Locale.US, "Mais fria (sol alto, ≥25°): %d K", v.toInt()) },
                    value = config.solarNoonK.toFloat(),
                    range = 2000f..6500f,
                    steps = 44
                ) { v -> save { it.copy(solarNoonK = (v / 100f).toInt() * 100) } }
                StepSlider(
                    label = { v -> String.format(Locale.US, "Mais quente (noite, sol a −6°): %d K", v.toInt()) },
                    value = config.solarNightK.toFloat(),
                    range = 1000f..4000f,
                    steps = 29
                ) { v -> save { it.copy(solarNightK = (v / 100f).toInt() * 100) } }
                StepSlider(
                    label = { v ->
                        if (v >= config.solarNightK - 50f) "Mais funda (hora de dormir): sem aprofundar"
                        else String.format(Locale.US, "Mais funda (hora de dormir): %d K — esquenta devagar depois de escurecer", v.toInt())
                    },
                    value = (if (config.solarDeepK > 0) config.solarDeepK else config.solarNightK).toFloat(),
                    range = 800f..config.solarNightK.toFloat().coerceAtLeast(900f),
                    steps = ((config.solarNightK - 800) / 100 - 1).coerceAtLeast(0)
                ) { v ->
                    val k = (v / 100f).toInt() * 100
                    save { it.copy(solarDeepK = if (k >= it.solarNightK) 0 else k) }
                }
            }
            StepSlider(
                label = { v ->
                    if (v < 0.01f) "Esquentar com menos luz (casa de dia): não"
                    else String.format(
                        Locale.US, "Esquentar com menos luz (casa de dia): até %d K no escuro",
                        PaperCurve.kelvinOf(PaperCurve.REF_MIRED + v * (PaperCurve.LOW_LIGHT_MAX_MIRED - PaperCurve.REF_MIRED))
                    )
                },
                value = config.lowLightWarm,
                range = 0f..1f,
                steps = 9
            ) { v -> save { it.copy(lowLightWarm = v) } }
            if (config.lowLightWarm > 0f) {
                val fromSteps = listOf(100, 200, 500, 1000, 2000, 5000)
                StepSlider(
                    label = { v ->
                        String.format(
                            Locale.US, "começa abaixo de %d lux (rua de dia: 10 000+; casa: 50–500)",
                            fromSteps[v.roundToInt().coerceIn(0, fromSteps.lastIndex)]
                        )
                    },
                    value = fromSteps.indexOfFirst { it >= config.lowLightFromLux }.let { if (it < 0) fromSteps.lastIndex else it }.toFloat(),
                    range = 0f..fromSteps.lastIndex.toFloat(),
                    steps = fromSteps.size - 2
                ) { v -> save { it.copy(lowLightFromLux = fromSteps[v.roundToInt().coerceIn(0, fromSteps.lastIndex)]) } }
                Text(
                    "vale o mais quente entre isto e a curva solar: com sol alto em 3800 K, " +
                        "300 lux em casa dá ~3100 K no máximo; na rua fica a curva solar.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            StepSlider(
                label = { v ->
                    if (v < 0.01f) "Brilho extra no branco quente: nenhum"
                    else String.format(Locale.US, "Brilho extra no branco quente: %.0f%% do que o quente tira", v * 100f)
                },
                value = config.warmCompensation,
                range = 0f..1f,
                steps = 9
            ) { v -> save { it.copy(warmCompensation = v) } }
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

            if (config.points.isNotEmpty() && config.useCalibration) {
                Text(
                    "Esta película tem teste da folha: os valores iniciais acima não são usados.",
                    style = MaterialTheme.typography.bodySmall
                )
            }

            SheetTest(config, reading.rawLux, save)

            if (reading.lux >= 0f) {
                Text(
                    String.format(Locale.US, "Ambiente %.0f lux · tela ", reading.lux) + nits(reading.nits) +
                        (if (reading.source.isNotEmpty()) " (${reading.source})" else "") +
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

private fun stockDetail(s: PaperStock): String = when (s) {
    PaperStock.NONE -> "branco do painel, sem mudança"
    PaperStock.OFFICE -> "branco de escritório, quase neutro"
    PaperStock.NOTEBOOK -> "levemente creme"
    PaperStock.BOOK -> "creme de livro (pólen)"
    PaperStock.KINDLE -> "branco do e-ink, mais escuro e um pouco quente"
}

/**
 * The sheet test ("folha sob a mesma luz"): hold a sheet of paper beside the
 * phone, match the white box to it, save. Each saved point is one room.
 */
@Composable
private fun SheetTest(config: PaperConfig, rawLux: Float, save: ((PaperConfig) -> PaperConfig) -> Unit) {
    val context = LocalContext.current
    val checking by PaperSettings.calibrating.collectAsState()
    DisposableEffect(Unit) { onDispose { PaperSettings.setCalibrating(null) } }
    val log2 = { x: Float -> (ln(x.toDouble()) / ln(2.0)).toFloat() }

    Text("Teste da folha (curva pessoal)", style = MaterialTheme.typography.labelLarge)
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f)) {
            Text("Usar a curva da folha", style = MaterialTheme.typography.bodyMedium)
            Text(
                "película atual: ${config.points.size} ponto(s); sem pontos vale a curva de papel",
                style = MaterialTheme.typography.bodySmall
            )
        }
        Switch(checked = config.useCalibration, onCheckedChange = { on -> save { it.copy(useCalibration = on) } })
    }
    if (checking == null) {
        OutlinedButton(onClick = {
            val start = PaperSettings.reading.value.nits.takeIf { it > 0f } ?: 10f
            PaperSettings.setCalibrating(start)
        }) { Text("Começar o teste") }
    } else {
        val n = checking ?: 10f
        Text(
            "Segure uma folha ao lado do celular, na mesma posição. Mexa até o quadro " +
                "parecer tão claro quanto a folha (ignore a cor). Depois grave.",
            style = MaterialTheme.typography.bodySmall
        )
        Box(Modifier.fillMaxWidth().height(96.dp).background(Color.White))
        Text(
            String.format(Locale.US, "Sensor %.0f lux · quadro ", rawLux.coerceAtLeast(0f)) + nits(n),
            style = MaterialTheme.typography.bodyMedium
        )
        Slider(
            value = log2(n).coerceIn(-1f, log2(PaperCurve.maxNits)),
            onValueChange = { PaperSettings.setCalibrating(2.0.pow(it.toDouble()).toFloat()) },
            valueRange = -1f..log2(PaperCurve.maxNits)
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { PaperSettings.setCalibrating(n / 2.0.pow(0.1).toFloat()) }) { Text("−") }
            OutlinedButton(onClick = { PaperSettings.setCalibrating(n * 2.0.pow(0.1).toFloat()) }) { Text("+") }
            OutlinedButton(onClick = { PaperSettings.recordPoint(context, rawLux, n) }, enabled = rawLux >= 0f) {
                Text("Gravar")
            }
            TextButton(onClick = { PaperSettings.setCalibrating(null) }) { Text("Sair") }
        }
    }
    config.points.forEach { p ->
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            val r = PaperCalibration.impliedReflectance(p)
            Text(
                String.format(Locale.US, "%.0f lux → ", p.lux) + nits(p.nits) +
                    (if (r.isFinite()) String.format(Locale.US, "  (papel %.0f%%)", r * 100f) else "  (escuro)"),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = { PaperSettings.removePoint(context, p) }) { Text("apagar") }
        }
    }
    if (config.points.isNotEmpty()) {
        TextButton(onClick = { PaperSettings.clearPoints(context, config.film) }) {
            Text("Apagar todos os pontos desta película")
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
