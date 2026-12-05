// Small coroutine wrapper over android.bluetooth.BluetoothGatt.
// GATT allows ONE outstanding operation at a time, so every operation takes `opLock` and waits for its callback.
package dev.petfeeder.app.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.io.IOException
import android.util.Log
import kotlinx.coroutines.delay
import java.util.UUID

class GattException(msg: String, val status: Int = 0) : IOException(msg)

/** All calls need BLUETOOTH_CONNECT (Android 12+); the UI asks for it before creating a client. */
@SuppressLint("MissingPermission")
class GattClient(private val context: Context, val device: BluetoothDevice) {
    data class Notification(val uuid: UUID, val value: ByteArray)

    private var gatt: BluetoothGatt? = null
    private val opLock = Mutex()
    private var pending: CompletableDeferred<Any?>? = null
    private val _connected = MutableStateFlow(false)
    // tryEmit never suspends: when the buffer is full a notification is lost, so the buffer is large and
    // every loss is counted and logged (plan.md §15 R9).
    private val _notifications = MutableSharedFlow<Notification>(
        extraBufferCapacity = 1024, onBufferOverflow = BufferOverflow.SUSPEND,
    )
    private val _dropped = java.util.concurrent.atomic.AtomicInteger()
    /** Notifications lost because nobody collected them fast enough. */
    val droppedNotifications: Int get() = _dropped.get()

    private fun emit(n: Notification) {
        if (!_notifications.tryEmit(n)) {
            val total = _dropped.incrementAndGet()
            if (total == 1 || total % 100 == 0) Log.w(TAG, "BLE notification buffer full: $total dropped so far")
        }
    }

    val connected: StateFlow<Boolean> = _connected.asStateFlow()
    val notifications: SharedFlow<Notification> = _notifications.asSharedFlow()
    var mtu = 23
        private set

    private fun complete(value: Any?) { pending?.complete(value) }
    private fun fail(msg: String, status: Int = 0) { pending?.completeExceptionally(GattException(msg, status)) }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            val up = newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS
            _connected.value = up
            if (up) complete(Unit) else fail(disconnectMessage(status), status)
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) =
            if (status == BluetoothGatt.GATT_SUCCESS) complete(Unit) else fail("discovery failed ($status)")
        override fun onMtuChanged(g: BluetoothGatt, newMtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) mtu = newMtu
            complete(Unit)  // keep the default MTU on failure; chunking adapts
        }
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) =
            if (status == BluetoothGatt.GATT_SUCCESS) complete(Unit) else fail("write ${c.uuid} failed ($status)")
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) =
            if (status == BluetoothGatt.GATT_SUCCESS) complete(Unit) else fail("CCCD write failed ($status)")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) =
            if (status == BluetoothGatt.GATT_SUCCESS) complete(value) else fail("read ${c.uuid} failed ($status)")
        @Deprecated("API < 33")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            @Suppress("DEPRECATION")
            if (status == BluetoothGatt.GATT_SUCCESS) complete(c.value) else fail("read ${c.uuid} failed ($status)")
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            emit(Notification(c.uuid, value))
        }
        @Deprecated("API < 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            emit(Notification(c.uuid, c.value.copyOf()))
        }
    }

    private suspend fun <T> op(timeoutMs: Long = 10_000, start: () -> Boolean): T = opLock.withLock {
        val d = CompletableDeferred<Any?>()
        pending = d
        try {
            if (!start()) throw GattException("operation rejected by the Bluetooth stack")
            @Suppress("UNCHECKED_CAST")
            withTimeout(timeoutMs) { d.await() as T }
        } finally {
            pending = null
        }
    }

    /**
     * Connects, bonds (passkey shown on the feeder's OLED), requests a large MTU and discovers services.
     * Android's catch-all GATT error 133 is usually transient, so the link is retried up to 3 times (R7).
     */
    suspend fun connect() {
        var attempt = 0
        while (true) {
            try {
                op<Unit>(15_000) {
                    // Deprecated in API 37 in favour of a builder; this form still works on every Android 8+ phone.
                    @Suppress("DEPRECATION")
                    gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
                    gatt != null
                }
                break
            } catch (e: GattException) {
                gatt?.close()
                gatt = null
                if (e.status != GATT_ERROR_133 || ++attempt > 3) throw e
                delay(500)
            }
        }
        val g = gatt!!
        if (device.bondState != BluetoothDevice.BOND_BONDED) awaitBond()
        g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
        op<Unit> { g.requestMtu(517) }
        g.setPreferredPhy(BluetoothDevice.PHY_LE_2M_MASK, BluetoothDevice.PHY_LE_2M_MASK, BluetoothDevice.PHY_OPTION_NO_PREFERRED)
        op<Unit>(15_000) { g.discoverServices() }
    }

    /** Bonding: the system shows the passkey dialog; the user types the 6 digits from the OLED. */
    private suspend fun awaitBond() {
        val done = CompletableDeferred<Boolean>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val dev: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33)
                    i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                else @Suppress("DEPRECATION") i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                if (dev?.address != device.address) return
                when (i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1)) {
                    BluetoothDevice.BOND_BONDED -> done.complete(true)
                    BluetoothDevice.BOND_NONE -> done.complete(false)
                }
            }
        }
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED,
        )
        try {
            if (!device.createBond() && device.bondState != BluetoothDevice.BOND_BONDING) {
                throw GattException("could not start pairing")
            }
            if (!withTimeout(90_000) { done.await() }) throw GattException(BOND_HELP)
        } finally {
            context.unregisterReceiver(receiver)
        }
    }

    private fun char(service: UUID, uuid: UUID): BluetoothGattCharacteristic =
        gatt?.getService(service)?.getCharacteristic(uuid) ?: throw GattException("characteristic $uuid not found")

    suspend fun enableNotifications(service: UUID, uuid: UUID) {
        val g = gatt ?: throw GattException("not connected")
        val c = char(service, uuid)
        g.setCharacteristicNotification(c, true)
        val cccd = c.getDescriptor(FeederUuids.CCCD) ?: throw GattException("no CCCD on $uuid")
        val value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        op<Unit> {
            if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(cccd, value) == BluetoothStatusCodes.SUCCESS
            else @Suppress("DEPRECATION") run { cccd.value = value; g.writeDescriptor(cccd) }
        }
    }

    suspend fun read(service: UUID, uuid: UUID): ByteArray {
        val g = gatt ?: throw GattException("not connected")
        val c = char(service, uuid)
        return op { g.readCharacteristic(c) }
    }

    /**
     * Writes one ATT value. `withResponse = false` is used for OTA data: Android still calls
     * onCharacteristicWrite once the packet is queued, which gives natural flow control.
     */
    suspend fun write(service: UUID, uuid: UUID, value: ByteArray, withResponse: Boolean = true) {
        val g = gatt ?: throw GattException("not connected")
        val c = char(service, uuid)
        val type = if (withResponse) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        op<Unit> {
            if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, value, type) == BluetoothStatusCodes.SUCCESS
            else @Suppress("DEPRECATION") run { c.writeType = type; c.value = value; g.writeCharacteristic(c) }
        }
    }

    /** Writes a JSON message, chunked to the negotiated MTU. */
    suspend fun writeMessage(service: UUID, uuid: UUID, json: String) {
        for (chunk in BleFraming.split(json.toByteArray(), mtu)) write(service, uuid, chunk)
    }

    companion object {
        private const val TAG = "GattClient"
        const val GATT_ERROR_133 = 133
        /** The feeder only lets a new phone pair in setup mode or right after a button press (plan.md §15 R1). */
        const val BOND_HELP = "Pairing failed. Press the feeder's button once, then try again and type the code shown on its screen. " +
            "If it still fails, remove SmartFeed in Android Bluetooth settings first."

        /** 5/137 = insufficient authentication, 19 = remote closed (also what the feeder does to an unknown phone). */
        fun disconnectMessage(status: Int): String = when (status) {
            5, 137 -> "The feeder no longer knows this phone. Remove SmartFeed in Android Bluetooth settings, then connect again."
            19 -> "The feeder closed the connection. If this phone is new to it, press the feeder's button once and try again."
            else -> "disconnected (status $status)"
        }
    }

    fun close() {
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        _connected.value = false
        pending?.completeExceptionally(GattException("closed"))
    }
}
