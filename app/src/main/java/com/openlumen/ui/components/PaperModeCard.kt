package com.openlumen.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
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
import com.openlumen.paper.PaperSettings
import java.util.Locale

/** Paper mode (fork): brightness follows the room like a sheet of paper. */
@Composable
fun PaperModeCard() {
    val context = LocalContext.current
    LaunchedEffect(Unit) { PaperSettings.init(context) }
    val config by PaperSettings.config.collectAsState()
    val reading by PaperSettings.reading.collectAsState()
    var offset by remember { mutableFloatStateOf(config.offsetStops) }
    LaunchedEffect(config.offsetStops) { offset = config.offsetStops }

    Card(shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("Modo papel", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "O brilho segue a luz do ambiente, como uma folha de papel. " +
                            "Desligue o brilho automático, o Extra dim e o Night Light do Android.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(
                    checked = config.enabled,
                    onCheckedChange = { on -> PaperSettings.update(context) { it.copy(enabled = on) } }
                )
            }
            if (config.enabled) {
                val sign = if (offset >= 0f) "+" else ""
                Text(
                    "Mais escuro / mais claro: $sign" + String.format(Locale.US, "%.1f", offset) + " stops",
                    style = MaterialTheme.typography.bodySmall
                )
                Slider(
                    value = offset,
                    onValueChange = { offset = it },
                    onValueChangeFinished = {
                        PaperSettings.update(context) { it.copy(offsetStops = offset) }
                    },
                    valueRange = -4f..4f,
                    steps = 15
                )
                if (reading.lux >= 0f) {
                    Text(
                        String.format(
                            Locale.US,
                            "Ambiente %.1f lux · tela %.1f nits%s",
                            reading.lux,
                            reading.nits,
                            if (reading.dim > 0f) String.format(Locale.US, " · matriz −%.0f%%", reading.dim * 100f) else ""
                        ),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }
}
