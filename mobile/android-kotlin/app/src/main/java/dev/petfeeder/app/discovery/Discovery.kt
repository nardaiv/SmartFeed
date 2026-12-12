// Finding feeders: BLE scan for the feeder service UUID (setup / no Wi-Fi) and mDNS `_smartfeed._tcp` (home LAN).
package dev.petfeeder.app.discovery

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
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

/** Plain words for ScanCallback error codes (Android limits an app to about 5 scan starts per 30 s). */
internal fun scanFailure(code: Int) = when (code) {
    ScanCallback.SCAN_FAILED_ALREADY_STARTED -> "A scan is already running"
    ScanCallback.SCAN_FAILED_APPLICATION_REGISTRATION_FAILED, ScanCallback.SCAN_FAILED_OUT_OF_HARDWARE_RESOURCES ->
        "The phone's Bluetooth is busy; turn Bluetooth off and on, then search again"
    ScanCallback.SCAN_FAILED_SCANNING_TOO_FREQUENTLY -> "Android is limiting scans; wait 30 seconds, then search again"
    ScanCallback.SCAN_FAILED_FEATURE_UNSUPPORTED -> "This phone can't scan for Bluetooth Low Energy devices"
    else -> "Bluetooth scan failed (code $code)"
}

/** The feeder advertises its service UUID and is named "SmartFeed-XXXX" (its setup Wi-Fi name). */
internal fun isFeeder(services: List<java.util.UUID>?, name: String?) =
    services?.contains(FeederUuids.SERVICE) == true || name?.startsWith("SmartFeed", ignoreCase = true) == true

/** Needs BLUETOOTH_SCAN (Android 12+) or location (Android 8–11); the UI asks first. */
@SuppressLint("MissingPermission")
fun scanBle(context: Context): Flow<Found.Ble> = callbackFlow {
    val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner
    if (scanner == null) {
        close(IllegalStateException("Bluetooth is off"))
        return@callbackFlow
    }
    // No hardware filter: some phones (Xiaomi among them) apply a service-UUID filter to only part of the
    // advertisement and then show nothing. The feeder is recognised here instead: by the service it advertises
    // or by its "SmartFeed-XXXX" name (the name can sit in the scan response, the UUID in the main packet).
    val seen = HashMap<String, Int>()
    val cb = object : ScanCallback() {
        override fun onScanResult(type: Int, r: ScanResult) {
            if (!isFeeder(r.scanRecord?.serviceUuids?.map { it.uuid }, r.scanRecord?.deviceName ?: r.device.name)) return
            // Several adverts a second per device: pass one on, plus changes of more than 5 dBm.
            val prev = seen[r.device.address]
            if (prev != null && kotlin.math.abs(prev - r.rssi) < 5) return
            seen[r.device.address] = r.rssi
            trySend(Found.Ble(r.device, r.scanRecord?.deviceName ?: r.device.name ?: "SmartFeed", r.rssi))
        }
        override fun onScanFailed(errorCode: Int) { close(IllegalStateException(scanFailure(errorCode))) }
    }
    val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
    scanner.startScan(null, settings, cb)
    awaitClose { runCatching { scanner.stopScan(cb) } }
}

/** mDNS browse for `_smartfeed._tcp` (the firmware registers it next to `_http._tcp`). */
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
    nsd.discoverServices("_smartfeed._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
    awaitClose { runCatching { nsd.stopServiceDiscovery(listener) } }
}
