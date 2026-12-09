package dev.petfeeder.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.petfeeder.app.discovery.Found
import dev.petfeeder.app.discovery.browseLan
import dev.petfeeder.app.discovery.scanBle
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.merge

private val blePermissions = if (Build.VERSION.SDK_INT >= 31)
    arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

private const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

@Composable
fun ConnectScreen(vm: FeederViewModel, ui: UiState, modifier: Modifier) {
    val ctx = LocalContext.current
    var scanning by remember { mutableStateOf(false) }
    val found = remember { mutableStateMapOf<String, Found>() }
    var manual by remember { mutableStateOf("http://smartfeed.local") }
    var cloud by remember { mutableStateOf(false) }
    var lanDenied by remember { mutableStateOf(false) }
    if (cloud) CloudDialog(vm, ui) { cloud = false }

    // Search needs only the Bluetooth permissions; refusing notifications or the local network still lets BLE work.
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        scanning = blePermissions.all { granted[it] == true }
        if (granted[LOCAL_NETWORK] != null) lanDenied = granted[LOCAL_NETWORK] == false
    }
    var pendingLan by rememberSaveable { mutableStateOf<String?>(null) }
    val lanPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        lanDenied = !ok
        if (ok) pendingLan?.let(vm::connectLan)
        pendingLan = null
    }
    // Android 17+ blocks the home network without a permission; ask the first time a Wi-Fi feeder is picked.
    fun connectLan(url: String) {
        if (Build.VERSION.SDK_INT >= 37 && ctx.checkSelfPermission(LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED) {
            pendingLan = url
            lanPermission.launch(LOCAL_NETWORK)
        } else {
            vm.connectLan(url)
        }
    }
    LaunchedEffect(scanning) {
        if (!scanning) return@LaunchedEffect
        merge(scanBle(ctx).catch { }, browseLan(ctx).catch { }).collect { found[it.key] = it }
    }

    Column(modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Find your feeder", style = MaterialTheme.typography.headlineSmall)
        Text(
            "A new feeder shows up over Bluetooth. Once it is on your Wi-Fi it also shows up on the network.",
            style = MaterialTheme.typography.bodyMedium,
        )
        if (ui.connecting) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator()
                Text("Connecting… if asked, type the 6-digit code shown on the feeder's screen.")
            }
        }
        Button(onClick = {
            var all = blePermissions
            if (Build.VERSION.SDK_INT >= 33) all += Manifest.permission.POST_NOTIFICATIONS
            if (Build.VERSION.SDK_INT >= 37) all += LOCAL_NETWORK
            permissions.launch(all)
        }, enabled = !scanning) { Text(if (scanning) "Searching…" else "Search") }

        LazyColumn(Modifier.weight(1f)) {
            items(found.values.sortedBy { it.name }, key = { it.key }) { f ->
                ListItem(
                    supportingContent = {
                        Text(when (f) {
                            is Found.Ble -> "Bluetooth · ${f.rssi} dBm"
                            is Found.Lan -> "Wi-Fi · ${f.baseUrl}"
                        })
                    },
                    modifier = Modifier.clickable(enabled = !ui.connecting) {
                        scanning = false
                        when (f) {
                            is Found.Ble -> vm.connectBle(f.device)
                            is Found.Lan -> connectLan(f.baseUrl)
                        }
                    },
                ) { Text(f.name) }
            }
        }

        if (lanDenied) {
            Banner("Wi-Fi connection is blocked: SmartFeed isn't allowed to use the local network. Allow \"Nearby devices\" in the app's settings, or connect over Bluetooth.")
            OutlinedButton(onClick = {
                ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null)))
            }) { Text("Open app settings") }
        }
        OutlinedTextField(manual, { manual = it }, label = { Text("Or enter the address") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { connectLan(manual.trim()) }, enabled = !ui.connecting) { Text("Connect") }
            OutlinedButton(onClick = vm::connectDemo, enabled = !ui.connecting) { Text("Try the demo") }
            OutlinedButton(onClick = { cloud = true }, enabled = !ui.connecting) { Text("Cloud") }
        }
    }
}
