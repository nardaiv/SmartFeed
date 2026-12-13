package dev.petfeeder.app.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.maxLengthReject
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp

@Composable
fun SettingsScreen(vm: FeederViewModel, ui: UiState, modifier: Modifier) {
    var device by rememberSaveable { mutableStateOf(false) }
    var cloud by remember { mutableStateOf(false) }
    if (device) return DeviceSettingsScreen(vm, ui, onBack = { device = false }, modifier = modifier)
    Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall)
        SmartCard(Modifier.fillMaxWidth()) {
            Text(ui.config?.name?.ifBlank { null } ?: "Feeder", style = MaterialTheme.typography.titleMedium)
            ui.info?.let { Caption("${it.deviceId} · firmware ${it.fw} · web ${it.www} · ${it.model}") }
            Button(onClick = { device = true }, modifier = Modifier.fillMaxWidth()) { Text("Feeder settings") }
            Caption("Wi-Fi, name and time zone, feeding, food container, scale, screen and power, update source, PIN, restart and reset.")
        }
        UpdateCard(vm, ui)
        SmartCard(Modifier.fillMaxWidth()) {
            Text("This app", style = MaterialTheme.typography.titleMedium)
            OutlinedButton(onClick = { cloud = true }, modifier = Modifier.fillMaxWidth()) { Text("Cloud account and remote alerts") }
            OutlinedButton(onClick = vm::refresh, modifier = Modifier.fillMaxWidth()) { Text("Refresh") }
            OutlinedButton(onClick = vm::disconnect, modifier = Modifier.fillMaxWidth()) { Text("Disconnect") }
        }
        Caption("ECO mode turns Wi-Fi and Bluetooth off to save the battery; switch back with the button on the feeder.")
    }
    if (cloud) CloudDialog(vm, ui) { cloud = false }
}

@Composable
fun PinDialog(onSubmit: (String) -> Unit, onDismiss: () -> Unit) {
    val pinState = rememberTextFieldState()
    val pin = pinState.text.toString()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Feeder PIN") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("This feeder has a local PIN. Forgot it? Hold the feeder's button for 10 s to reset.")
                OutlinedSecureTextField(
                    pinState, inputTransformation = InputTransformation.maxLengthReject(8),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSubmit(pin) }, enabled = pin.length >= 4 && pin.all(Char::isDigit)) { Text("Unlock") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
