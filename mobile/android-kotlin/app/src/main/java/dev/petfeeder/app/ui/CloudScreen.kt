package dev.petfeeder.app.ui

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.petfeeder.app.BuildConfig
import dev.petfeeder.app.cloud.GoogleSignIn
import dev.petfeeder.app.transport.Transport

/** Optional cloud account (Phase 14): remote control from anywhere, pairing, remote alerts. */
@Composable
fun CloudDialog(vm: FeederViewModel, ui: UiState, onClose: () -> Unit) {
    val cloud by vm.cloud.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    LaunchedEffect(cloud.loggedIn) { if (cloud.loggedIn) vm.cloudDevices() }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Cloud (optional)", style = MaterialTheme.typography.headlineSmall)
                    TextButton(onClick = onClose) { Text("Close") }
                }
                Text(
                    "Everything works at home without an account. The cloud adds control from anywhere and alerts " +
                        "when you're away. Use the default server or your own (self-hosted) address.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (cloud.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (!cloud.loggedIn) LoginForm(
                    cloud.url,
                    onGoogle = { url -> vm.cloudGoogleLogin(url) { id -> GoogleSignIn.idToken(ctx, id) } },
                ) { url, email, pass, signup -> vm.cloudLogin(url, email, pass, signup) }
                else {
                    Text("Signed in to ${cloud.url}")
                    Text("Your feeders", style = MaterialTheme.typography.titleMedium)
                    if (cloud.devices.isEmpty()) Text("None yet. Pair one below while connected to it at home.")
                    cloud.devices.forEach { d ->
                        ListItem(
                            supportingContent = { Text((if (d.online) "online" else "offline") + " · firmware ${d.fw}") },
                            modifier = Modifier.clickable { onClose(); vm.connectCloud(d.id) },
                        ) { Text(d.name.ifBlank { d.id }) }
                    }
                    OutlinedButton(onClick = vm::cloudDevices) { Text("Refresh") }
                    HorizontalDivider()
                    val local = ui.transportKind == Transport.Kind.LAN || ui.transportKind == Transport.Kind.BLE
                    Button(onClick = vm::pairCurrentFeeder, enabled = local) { Text("Pair the connected feeder") }
                    if (!local) Text("Connect to a feeder over Wi-Fi or Bluetooth first to pair it.", style = MaterialTheme.typography.bodySmall)
                    cloud.claimCode?.let { Text("Claim code sent: $it (valid 10 min)") }
                    HorizontalDivider()
                    Text("Alerts while away", style = MaterialTheme.typography.titleMedium)
                    Text(
                        when {
                            cloud.fcmRegistered -> "Android push: on for this phone."
                            cloud.fcmAvailable -> "Android push: registering…"
                            else -> "Android push isn't built into this copy of the app (no Firebase config). Use ntfy below."
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (cloud.ntfyTopic == null) {
                        Button(onClick = vm::enableNtfyAlerts) { Text("Get alerts with ntfy") }
                        Text("Free, no Google account. Install the ntfy app, then subscribe to the topic shown here.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        Text("ntfy topic: ${cloud.ntfyTopic}")
                        OutlinedButton(onClick = {
                            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, "https://ntfy.sh/${cloud.ntfyTopic}".toUri())) }
                        }) { Text("Open in ntfy") }
                    }
                    HorizontalDivider()
                    TextButton(onClick = vm::cloudLogout) { Text("Sign out") }
                }
            }
        }
    }
}

@Composable
private fun LoginForm(defaultUrl: String, onGoogle: (String) -> Unit, onSubmit: (String, String, String, Boolean) -> Unit) {
    var url by remember { mutableStateOf(defaultUrl) }
    var email by remember { mutableStateOf("") }
    val passState = rememberTextFieldState()
    val pass = passState.text.toString()
    val ok = url.startsWith("http") && "@" in email && pass.length >= 8
    OutlinedTextField(url, { url = it }, label = { Text("Server") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    if (BuildConfig.GOOGLE_WEB_CLIENT_ID.isNotBlank()) {
        Button(onClick = { onGoogle(url) }, enabled = url.startsWith("http"), modifier = Modifier.fillMaxWidth()) { Text("Continue with Google") }
        Text("or use email and password", style = MaterialTheme.typography.bodySmall)
    } else {
        Caption("Google sign-in is off in this build (it needs a Google client ID, see the app README). Use email and password.")
    }
    OutlinedTextField(email, { email = it }, label = { Text("Email") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
    OutlinedSecureTextField(passState, label = { Text("Password (8+ characters)") }, modifier = Modifier.fillMaxWidth())
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { onSubmit(url, email, pass, false) }, enabled = ok) { Text("Log in") }
        OutlinedButton(onClick = { onSubmit(url, email, pass, true) }, enabled = ok) { Text("Create account") }
    }
}
