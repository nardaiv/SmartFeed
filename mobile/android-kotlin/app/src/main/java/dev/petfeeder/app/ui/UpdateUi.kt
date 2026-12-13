// Firmware updates: the card on the Settings page and the full-screen progress view.
package dev.petfeeder.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.petfeeder.app.transport.Transport

@Composable
fun UpdateCard(vm: FeederViewModel, ui: UiState) {
    val info = ui.info ?: return
    val release = ui.release
    val ble = ui.transportKind == Transport.Kind.BLE
    SmartCard(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Firmware update", style = MaterialTheme.typography.titleMedium)
            when {
                release != null -> Pill("Update available", kind = PillKind.Info)
                ui.latest != null -> Pill("Up to date", kind = PillKind.Ok)
            }
        }
        Caption("Installed: firmware ${info.fw} · web page ${info.www}")
        ui.latest?.let { Caption("Latest release: ${it.version}" + (it.publishedAt?.let { at -> " (${at.take(10)})" } ?: "")) }
        ui.checkError?.let { Banner("Couldn't check GitHub: $it", kind = PillKind.Warn) }

        if (release != null) {
            release.body?.trim()?.takeIf { it.isNotEmpty() }?.let { Text(it.take(600), style = MaterialTheme.typography.bodySmall) }
            Button(
                onClick = { if (ble) vm.startBleUpdate() else vm.startWifiUpdate() },
                enabled = ui.transportKind != Transport.Kind.DEMO, modifier = Modifier.fillMaxWidth(),
            ) { Text("Install ${release.version}" + if (ble) " over Bluetooth" else "") }
            Caption(
                if (ble) "Your phone downloads the update and sends it to the feeder. Stay close; it takes a few minutes."
                else "The feeder downloads the update itself, then restarts. Keep it powered.",
            )
        }
        OutlinedButton(onClick = { vm.checkForUpdates() }, enabled = !ui.checking, modifier = Modifier.fillMaxWidth()) {
            Text(if (ui.checking) "Checking…" else "Check for updates")
        }
        if (ui.transportKind == Transport.Kind.LAN) ManualUpload { image, sig -> vm.uploadFirmware(image, sig) }
    }
}

/** For a feeder without internet: the two files of a GitHub release, taken from the phone. */
@Composable
private fun ManualUpload(upload: (Uri, Uri) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    var image by rememberSaveable { mutableStateOf<Uri?>(null) }
    var signature by rememberSaveable { mutableStateOf<Uri?>(null) }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { image = it ?: image }
    val pickSignature = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { signature = it ?: signature }

    TextButton(onClick = { open = !open }) { Text(if (open) "Hide manual upload" else "Manual upload") }
    if (!open) return
    Caption("Pick firmware.bin and firmware.bin.sig from the same GitHub release. The feeder only installs signed firmware.")
    OutlinedButton(onClick = { pickImage.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) {
        Text(if (image == null) "Choose firmware.bin" else "firmware.bin chosen ✓")
    }
    OutlinedButton(onClick = { pickSignature.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) {
        Text(if (signature == null) "Choose firmware.bin.sig" else "Signature chosen ✓")
    }
    Button(
        onClick = { upload(image!!, signature!!) }, enabled = image != null && signature != null,
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Upload and install") }
}

private fun steps(via: OtaVia): List<Pair<List<String>, String>> = when (via) {
    OtaVia.WIFI -> listOf(
        listOf("start", "www") to "Get the web page",
        listOf("download", "write") to "Download and install firmware",
        listOf("restart") to "Restart the feeder",
    )
    OtaVia.BLE -> listOf(
        listOf("fetch") to "Download to this phone",
        listOf("send-www") to "Send the web page",
        listOf("send") to "Send the firmware",
        listOf("restart") to "Restart the feeder",
    )
    OtaVia.FILE -> listOf(
        listOf("upload") to "Upload and verify",
        listOf("restart") to "Restart the feeder",
    )
}

/** Covers the app while an update runs; it can only be closed once there is a result. */
@Composable
fun UpdateProgress(ota: OtaUi, onClose: () -> Unit) {
    Dialog(
        onDismissRequest = { if (!ota.running) onClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = !ota.running, dismissOnClickOutside = false),
    ) {
        // Keep the screen on: Android may pause Bluetooth for a sleeping app.
        val view = LocalView.current
        DisposableEffect(ota.running) {
            view.keepScreenOn = ota.running
            onDispose { view.keepScreenOn = false }
        }
        val p = smartPalette()
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Spacer(Modifier.height(32.dp))
                Text(
                    when {
                        ota.error != null -> "Update failed"
                        ota.phase == "done" -> "Update complete"
                        else -> "Updating the feeder"
                    },
                    style = MaterialTheme.typography.headlineSmall,
                )
                Caption(ota.to?.let { "${ota.from} → $it" } ?: "Current firmware: ${ota.from}")

                if (ota.phase == "done") {
                    Banner("The feeder now runs ${ota.to}.", kind = PillKind.Ok)
                } else {
                    SmartCard(Modifier.fillMaxWidth()) {
                        val all = steps(ota.via)
                        val current = all.indexOfFirst { ota.phase in it.first }.coerceAtLeast(0)
                        all.forEachIndexed { i, (_, label) ->
                            val mark = when { i < current -> "✓"; i > current -> "○"; ota.error != null -> "✕"; else -> "●" }
                            Text(
                                "$mark  $label" + (ota.pct?.takeIf { i == current }?.let { "  $it %" } ?: ""),
                                color = when {
                                    i < current -> p.greenStrong
                                    i > current -> MaterialTheme.colorScheme.onSurfaceVariant
                                    ota.error != null -> p.bad
                                    else -> MaterialTheme.colorScheme.onSurface
                                },
                                fontWeight = if (i == current) FontWeight.Bold else FontWeight.Normal,
                            )
                        }
                        if (ota.running) {
                            val bar = Modifier.fillMaxWidth().height(8.dp)
                            val pct = ota.pct
                            if (pct != null) LinearProgressIndicator(progress = { pct / 100f }, modifier = bar, color = p.green)
                            else LinearProgressIndicator(modifier = bar, color = p.green)
                        }
                    }
                }
                ota.error?.let { Banner(it, kind = PillKind.Bad) }
                if (ota.running) Caption(
                    if (ota.via == OtaVia.BLE) "Keep the app open, the phone near the feeder, and the feeder powered."
                    else "Keep the feeder powered. This can take a few minutes.",
                )
                else Button(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text(if (ota.error != null) "Close" else "Done") }
            }
        }
    }
}
