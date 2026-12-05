// Transport abstraction (docs/architecture.md §3): screens talk to a Transport, never to HTTP or GATT directly.
//   LanTransport  - the feeder's HTTP API + /ws on the home network (found by mDNS)
//   BleTransport  - GATT, for setup and when there is no Wi-Fi
//   CloudTransport - the Go server (Phase 14), from anywhere
package dev.petfeeder.app.transport

import dev.petfeeder.app.model.Ack
import dev.petfeeder.app.model.Config
import dev.petfeeder.app.model.FeederEvent
import dev.petfeeder.app.model.Info
import dev.petfeeder.app.model.LogRecord
import dev.petfeeder.app.model.ProvisionState
import dev.petfeeder.app.model.Status
import dev.petfeeder.app.model.ProtocolJson
import dev.petfeeder.app.model.WifiNetwork
import kotlinx.coroutines.delay
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject
import java.io.IOException

/** Live updates pushed by the feeder. */
sealed interface Live {
    data class StatusUpdate(val status: Status) : Live
    data class Event(val event: FeederEvent) : Live
    data class Ota(val phase: String, val pct: Int?) : Live
}

/** The feeder has a local PIN and this session has no valid token (docs/protocol.md §2). */
class AuthRequiredException : IOException("PIN required")

class CommandFailedException(msg: String) : IOException(msg)

interface Transport {
    val kind: Kind
    suspend fun info(): Info
    suspend fun status(): Status
    suspend fun getConfig(): Config
    /** Partial merge, e.g. {"schedule": [...]}. */
    suspend fun setConfig(partial: JsonObject)
    /** Sends a command; throws CommandFailedException when the ack has ok=false. */
    suspend fun command(cmd: String, args: JsonObject? = null): JsonObject
    /** Raw records with from <= ts < to (epoch seconds). */
    suspend fun logs(from: Long, to: Long): List<LogRecord>
    suspend fun events(): List<FeederEvent>
    /** Sets the feeder clock from the phone (accepted while time_synced=false, or with the PIN). */
    suspend fun syncTime(epoch: Long = System.currentTimeMillis() / 1000)
    /**
     * Networks the FEEDER can see (it may be in another room than the phone), strongest first.
     * Default: the `wifi_scan` command, polled while the feeder scans (~2–4 s).
     */
    suspend fun scanWifi(): List<WifiNetwork> {
        repeat(20) {
            val ack = command("wifi_scan")
            ack["networks"]?.let { return ProtocolJson.decodeFromJsonElement(ListSerializer(WifiNetwork.serializer()), it) }
            delay(700)
        }
        throw IOException("the feeder's Wi-Fi scan timed out")
    }
    /** Tests then saves Wi-Fi credentials; emits connecting → ok/fail. */
    fun provisionWifi(ssid: String, pass: String): Flow<ProvisionState>
    fun live(): Flow<Live>
    fun close() {}

    enum class Kind { LAN, BLE, CLOUD, DEMO }
}
