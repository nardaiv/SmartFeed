package dev.petfeeder.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import android.os.SystemClock
import dev.petfeeder.app.core.Freshness
import dev.petfeeder.app.core.batteryText
import dev.petfeeder.app.core.feedProgress
import dev.petfeeder.app.core.freshness
import dev.petfeeder.app.model.Status
import kotlinx.coroutines.delay

/** Live readings from the feeder's sensors, how fresh they are, and a progress bar while a feed runs. */
@Composable
fun LiveSensorsCard(s: Status, statusAt: Long, modifier: Modifier = Modifier) {
    val p = smartPalette()
    val now by produceState(SystemClock.elapsedRealtime()) {
        while (true) { value = SystemClock.elapsedRealtime(); delay(1000) }
    }
    val (label, state) = freshness(if (statusAt == 0L) 999 else maxOf(0L, (now - statusAt) / 1000))
    val bat = batteryText(s)
    SmartCard(modifier) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Live sensors", style = MaterialTheme.typography.titleMedium)
            Pill(label, kind = when (state) { Freshness.Live -> PillKind.Ok; Freshness.Slow -> PillKind.Low; Freshness.Stale -> PillKind.Warn })
        }
        feedProgress(s)?.let { (got, target) ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Dispensing")
                Text("%.0f of %.0f g".format(got, target), style = MaterialTheme.typography.titleSmall)
            }
            LinearProgressIndicator(
                progress = { (got / target).toFloat().coerceIn(0f, 1f) }, color = p.green,
                trackColor = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.fillMaxWidth().height(8.dp),
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Reading("Bowl weight", "%.1f g".format(s.bowlG))
            Reading("Food distance", if (s.hopperMm > 0) "${s.hopperMm} mm · ${s.hopperPct}% left" else "No reading")
            Reading("Battery", bat.text, warn = bat.warn)
            Reading("Wi-Fi signal", if (s.rssi != 0) "${s.rssi} dBm" else "—")
        }
    }
}

@Composable
private fun Reading(name: String, value: String, warn: Boolean = false) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(name, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleSmall, color = if (warn) smartPalette().low else MaterialTheme.colorScheme.onSurface)
    }
}
