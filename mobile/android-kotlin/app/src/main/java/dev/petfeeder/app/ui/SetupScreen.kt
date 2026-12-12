package dev.petfeeder.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import dev.petfeeder.app.model.ProvisionState
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

/** Wi-Fi provisioning (plan.md Phase 6/11): the feeder tests the credentials before saving them. */
@Composable
fun SetupScreen(vm: FeederViewModel, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    var ssid by remember { mutableStateOf("") }
    val passState = rememberTextFieldState()
    val pinState = rememberTextFieldState()
    var state by remember { mutableStateOf<ProvisionState?>(null) }
    val busy = state?.state == "connecting"

    Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Connect the feeder to Wi-Fi", style = MaterialTheme.typography.headlineSmall)
        Text("Use a 2.4 GHz network. The feeder tries it first and only keeps it if it works.", style = MaterialTheme.typography.bodySmall)
        // The feeder scans and lists what it can reach; tap one to fill in the name. Hidden networks: type it below.
        WifiScanList(vm, selected = ssid, enabled = !busy) { ssid = it }
        OutlinedTextField(ssid, { ssid = it.take(32) }, label = { Text("Network name (SSID)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedSecureTextField(passState, label = { Text("Password") }, modifier = Modifier.fillMaxWidth())
        // plan.md §15 R6: without a PIN anyone on the Wi-Fi can control the feeder.
        OutlinedSecureTextField(
            pinState, label = { Text("Feeder PIN (recommended, 4–8 digits)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            modifier = Modifier.fillMaxWidth(),
        )
        Text("Without a PIN, anyone on your Wi-Fi can feed or change settings.", style = MaterialTheme.typography.bodySmall)
        val pin = pinState.text.toString()
        val pinOk = pin.isEmpty() || (pin.length in 4..8 && pin.all { it.isDigit() })
        Button(enabled = ssid.isNotBlank() && !busy && pinOk, onClick = {
            scope.launch {
                if (pin.isNotEmpty()) {
                    try {
                        vm.setPinOverBle(pin)
                    } catch (e: Exception) {
                        state = ProvisionState("fail", error = "PIN: ${e.message}")
                        return@launch
                    }
                }
                val flow = vm.provisionWifi(ssid, passState.text.toString()) ?: return@launch
                flow.catch { state = ProvisionState("fail", error = it.message) }.collect { state = it }
            }
        }) { Text("Connect") }
        when (state?.state) {
            "connecting" -> CircularProgressIndicator()
            "ok" -> Text("Connected${state?.ip?.let { " ($it)" } ?: ""}. The feeder restarts on your Wi-Fi; search again to find it there.")
            "fail" -> Text("Could not connect: ${state?.error ?: "unknown error"}", color = MaterialTheme.colorScheme.error)
        }
    }
}
