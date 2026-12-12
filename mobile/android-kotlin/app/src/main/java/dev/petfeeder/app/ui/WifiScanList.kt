package dev.petfeeder.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.petfeeder.app.model.WifiNetwork
import kotlinx.coroutines.launch

/**
 * "Scan for networks" button plus the list it fills (strongest first). The feeder does the scanning (over
 * Bluetooth or the home network), so the list is what *it* can reach, 2.4 GHz only. Tapping a row calls [onPick].
 * Shared by the first-time setup screen and Feeder settings.
 */
@Composable
fun WifiScanList(vm: FeederViewModel, selected: String, current: String = "", enabled: Boolean = true, onPick: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val p = smartPalette()
    var networks by remember { mutableStateOf<List<WifiNetwork>>(emptyList()) }
    var scanning by remember { mutableStateOf(false) }
    var scanError by remember { mutableStateOf<String?>(null) }
    var scanned by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(onClick = {
            scope.launch {
                scanning = true; scanError = null
                try { networks = vm.scanWifi(); scanned = true } catch (e: Exception) { scanError = e.message ?: "scan failed" } finally { scanning = false }
            }
        }, enabled = !scanning && enabled) { Text(if (scanning) "Scanning…" else if (networks.isEmpty()) "Scan for networks" else "Scan again") }
        scanError?.let { Banner(it, kind = PillKind.Bad) }
        if (scanned && networks.isEmpty() && scanError == null) {
            Banner("The feeder found no networks. It only sees 2.4 GHz Wi-Fi; check the router, then scan again, or type the name below.", kind = PillKind.Warn)
        }
        networks.forEach { n ->
            Surface(
                color = if (n.ssid == selected) p.mint else MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth().clickable { onPick(n.ssid) },
            ) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(signalBars(n.rssi), style = MaterialTheme.typography.titleSmall, color = p.greenStrong)
                    Text(n.ssid, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    if (n.ssid == current) Pill("current")
                    if (!n.secure) Pill("open", kind = PillKind.Warn)
                }
            }
        }
    }
}
