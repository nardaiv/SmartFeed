package dev.petfeeder.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import dev.petfeeder.app.transport.Transport

@Composable
fun SettingsScreen(vm: FeederViewModel, ui: UiState, modifier: Modifier) {
    var wifi by remember { mutableStateOf(false) }
    Column(modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall)
        ui.info?.let { Text("${it.deviceId} · firmware ${it.fw} · web ${it.www} · ${it.model}") }
        OutlinedButton(onClick = vm::syncTime) { Text("Set the feeder clock from this phone") }
        OutlinedButton(onClick = vm::refresh) { Text("Refresh") }
        if (ui.transportKind == Transport.Kind.BLE) OutlinedButton(onClick = { wifi = true }) { Text("Change Wi-Fi") }
        OutlinedButton(onClick = vm::disconnect) { Text("Disconnect") }
        Text(
            "ECO mode turns Wi-Fi and Bluetooth off to save the battery; switch back with the button on the feeder.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
    if (wifi) AlertDialog(
        onDismissRequest = { wifi = false },
        confirmButton = { TextButton(onClick = { wifi = false }) { Text("Close") } },
        text = { SetupScreen(vm, Modifier) },
    )
}

@Composable
fun PinDialog(onSubmit: (String) -> Unit, onDismiss: () -> Unit) {
    var pin by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Feeder PIN") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("This feeder has a local PIN. Forgot it? Hold the feeder's button for 10 s to reset.")
                OutlinedTextField(
                    pin, { if (it.length <= 8 && it.all(Char::isDigit)) pin = it }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSubmit(pin) }, enabled = pin.length >= 4) { Text("Unlock") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
