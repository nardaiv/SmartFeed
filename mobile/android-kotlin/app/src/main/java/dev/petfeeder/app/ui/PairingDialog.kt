package dev.petfeeder.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.petfeeder.app.ble.PairingPrompt

/** Asks for the 6-digit code on the feeder's OLED while Bluetooth pairing is in progress (see [PairingPrompt]). */
@Composable
fun PairingDialog() {
    val waiting by PairingPrompt.waiting.collectAsStateWithLifecycle()
    val name = waiting ?: return
    var code by remember(name) { mutableStateOf("") }
    var sent by remember(name) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = {},   // pairing gives up by itself after 2 minutes; no half-closed state
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text("Pair with $name") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Type the 6-digit code shown on the feeder's screen.")
                OutlinedTextField(
                    code, { code = it.filter(Char::isDigit).take(6); sent = false },
                    label = { Text("Code") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (sent) Caption("Checking the code with the feeder…")
                else Caption("No code on the screen? Press the feeder's button once, then connect again.")
            }
        },
        confirmButton = {
            Button(onClick = { PairingPrompt.submit(code); sent = true }, enabled = PairingPrompt.valid(code) && !sent) { Text("Pair") }
        },
    )
}
