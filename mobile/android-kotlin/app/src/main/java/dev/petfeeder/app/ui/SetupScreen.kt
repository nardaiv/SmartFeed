package dev.petfeeder.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.petfeeder.app.model.ProvisionState
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

/** Wi-Fi provisioning (plan.md Phase 6/11): the feeder tests the credentials before saving them. */
@Composable
fun SetupScreen(vm: FeederViewModel, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    var ssid by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var state by remember { mutableStateOf<ProvisionState?>(null) }
    val busy = state?.state == "connecting"

    Column(modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Connect the feeder to Wi-Fi", style = MaterialTheme.typography.headlineSmall)
        Text("Use a 2.4 GHz network. The feeder tries it first and only keeps it if it works.", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(ssid, { ssid = it }, label = { Text("Network name (SSID)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            pass, { pass = it }, label = { Text("Password") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        )
        Button(enabled = ssid.isNotBlank() && !busy, onClick = {
            val flow = vm.provisionWifi(ssid, pass) ?: return@Button
            scope.launch {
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
