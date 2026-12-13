package dev.petfeeder.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.petfeeder.app.R

private enum class Tab(val label: String, val icon: Int) {
    Home("Home", R.drawable.ic_feeder),
    Schedule("Schedule", R.drawable.ic_schedule),
    History("History", R.drawable.ic_history),
    Settings("Settings", R.drawable.ic_settings),
}

@Composable
fun PetFeederRoot(vm: FeederViewModel) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(ui.message) {
        ui.message?.let { snack.showSnackbar(it); vm.clearMessage() }
    }
    var tab by rememberSaveable { mutableStateOf(Tab.Home) }
    val connected = ui.info != null
    PairingDialog()   // in-app Bluetooth passkey entry, shown only while pairing

    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        bottomBar = {
            if (connected && ui.info?.mode != "setup") NavigationBar {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t, onClick = { tab = t },
                        icon = {
                            // A dot on Settings while a newer firmware is waiting there.
                            BadgedBox(badge = { if (t == Tab.Settings && ui.release != null) Badge() }) {
                                Icon(painterResource(t.icon), contentDescription = if (t == Tab.Settings && ui.release != null) "Update available" else null)
                            }
                        },
                        label = { Text(t.label) },
                    )
                }
            }
        },
    ) { pad ->
      Column(Modifier.padding(pad)) {
        val m = Modifier.weight(1f)
        if (ui.reconnecting) {
            // BLE dropped (plan.md §15 R7): say so instead of looking connected while actions fail.
            Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                Text(
                    "Bluetooth connection lost. Reconnecting…",
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        when {
            !connected -> ConnectScreen(vm, ui, m)
            ui.info?.mode == "setup" -> SetupScreen(vm, m)   // factory-fresh feeder: Wi-Fi first
            tab == Tab.Home -> DashboardScreen(vm, ui, m)
            tab == Tab.Schedule -> ScheduleScreen(vm, ui, m)
            tab == Tab.History -> HistoryScreen(vm, ui, m)
            else -> SettingsScreen(vm, ui, m)
        }
      }
    }
    ui.ota?.let { UpdateProgress(it, onClose = vm::dismissOta) }
    if (ui.needPin) PinDialog(onSubmit = vm::submitPin, onDismiss = vm::dismissPin)
}
