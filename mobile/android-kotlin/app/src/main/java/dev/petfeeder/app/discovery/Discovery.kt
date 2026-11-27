// Finding feeders: BLE scan for the feeder service UUID (setup / no Wi-Fi) and mDNS `_petfeeder._tcp` (home LAN).
package dev.petfeeder.app.discovery

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.ParcelUuid
import dev.petfeeder.app.ble.FeederUuids
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

sealed interface Found {
    val name: String
    val key: String

    data class Ble(val device: BluetoothDevice, override val name: String, val rssi: Int) : Found {
        override val key get() = "ble:${device.address}"
    }

    data class Lan(override val name: String, val baseUrl: String) : Found {
        override val key get() = "lan:$baseUrl"
    }
}

/** Needs BLUETOOTH_SCAN (Android 12+) or location (Android 8–11); the UI asks first. */
@SuppressLint("MissingPermission")
fun scanBle(context: Context): Flow<Found.Ble> = callbackFlow {
    val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner
    if (scanner == null) {
        close(IllegalStateException("Bluetooth is off"))
        return@callbackFlow
    }
    val cb = object : ScanCallback() {
        override fun onScanResult(type: Int, r: ScanResult) {
            trySend(Found.Ble(r.device, r.scanRecord?.deviceName ?: r.device.name ?: "Pet feeder", r.rssi))
        }
        override fun onScanFailed(errorCode: Int) { close(IllegalStateException("BLE scan failed ($errorCode)")) }
    }
    val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(FeederUuids.SERVICE)).build()
    val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
    scanner.startScan(listOf(filter), settings, cb)
    awaitClose { runCatching { scanner.stopScan(cb) } }
}

/** mDNS browse for `_petfeeder._tcp` (the firmware registers it next to `_http._tcp`). */
fun browseLan(context: Context): Flow<Found.Lan> = callbackFlow {
    val nsd = context.getSystemService(NsdManager::class.java)
    fun emitResolved(info: NsdServiceInfo) {
        val host = if (Build.VERSION.SDK_INT >= 34) info.hostAddresses.firstOrNull()?.hostAddress
        else @Suppress("DEPRECATION") info.host?.hostAddress
        if (host != null) trySend(Found.Lan(info.serviceName, "http://$host:${info.port}"))
    }
    val listener = object : NsdManager.DiscoveryListener {
        override fun onServiceFound(info: NsdServiceInfo) {
            @Suppress("DEPRECATION")  // the callback-based resolve is fine for one service at a time
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onServiceResolved(resolved: NsdServiceInfo) = emitResolved(resolved)
                override fun onResolveFailed(i: NsdServiceInfo, errorCode: Int) {}
            })
        }
        override fun onServiceLost(info: NsdServiceInfo) {}
        override fun onDiscoveryStarted(serviceType: String) {}
        override fun onDiscoveryStopped(serviceType: String) {}
        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { close(IllegalStateException("mDNS failed ($errorCode)")) }
        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
    }
    nsd.discoverServices("_petfeeder._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
    awaitClose { runCatching { nsd.stopServiceDiscovery(listener) } }
}
