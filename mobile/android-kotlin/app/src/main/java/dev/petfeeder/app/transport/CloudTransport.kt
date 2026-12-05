package dev.petfeeder.app.transport

import dev.petfeeder.app.cloud.CloudClient
import dev.petfeeder.app.model.Ack
import dev.petfeeder.app.model.Config
import dev.petfeeder.app.model.FeederEvent
import dev.petfeeder.app.model.Info
import dev.petfeeder.app.model.LogRecord
import dev.petfeeder.app.model.ProtocolJson
import dev.petfeeder.app.model.ProvisionState
import dev.petfeeder.app.model.Status
import dev.petfeeder.app.model.WifiNetwork
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.retryWhen
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException

/**
 * One feeder through the Go server (Phase 14). The server relays commands over the device's WebSocket
 * and answers from the last known status when the feeder is offline (e.g. in ECO).
 */
class CloudTransport(private val cloud: CloudClient, val deviceId: String) : Transport {
    override val kind = Transport.Kind.CLOUD
    private val http get() = cloud.http
    private fun dev(p: String) = "/api/v1/devices/$deviceId$p"

    override suspend fun info(): Info = ProtocolJson.decodeFromString(http.get(dev("/info")))
    override suspend fun status(): Status = ProtocolJson.decodeFromString(http.get(dev("/status")))
    override suspend fun getConfig(): Config = ProtocolJson.decodeFromString(http.get(dev("/config")))
    override suspend fun setConfig(partial: JsonObject) { command("set_config", partial) }

    override suspend fun command(cmd: String, args: JsonObject?): JsonObject {
        val body = buildJsonObject { put("cmd", cmd); args?.let { put("args", it) } }
        val ack = ProtocolJson.parseToJsonElement(http.post(dev("/commands"), body.toString())).jsonObject
        val parsed = ProtocolJson.decodeFromJsonElement<Ack>(ack)
        if (!parsed.ok) throw CommandFailedException(parsed.error ?: "command failed")
        return ack
    }

    override suspend fun logs(from: Long, to: Long): List<LogRecord> =
        ProtocolJson.decodeFromString(http.get(dev("/telemetry?from=$from&to=$to")))

    override suspend fun events(): List<FeederEvent> = ProtocolJson.decodeFromString(http.get(dev("/events")))

    override suspend fun syncTime(epoch: Long) { command("set_time", buildJsonObject { put("epoch", epoch) }) }

    override suspend fun scanWifi(): List<WifiNetwork> =
        throw IOException("Wi-Fi can only be changed locally (Bluetooth or the home network)")

    override fun provisionWifi(ssid: String, pass: String): Flow<ProvisionState> =
        flowOf(ProvisionState("fail", error = "Wi-Fi can only be changed locally (Bluetooth or the setup hotspot)"))

    override fun live(): Flow<Live> = callbackFlow {
        val url = http.base.replaceFirst("http", "ws") + "/api/v1/ws?device=$deviceId"
        val req = Request.Builder().url(url).apply { cloud.token?.let { header("Authorization", "Bearer $it") } }.build()
        val ws = cloud.client.newWebSocket(req, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                LanTransport.parseFrame(text)?.let { trySend(it) }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { close(t) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { close(IOException("closed $code")) }
        })
        awaitClose { ws.close(1000, null) }
    }.retryWhen { _, attempt ->
        delay(minOf(30_000L, 1000L shl attempt.toInt().coerceAtMost(5)))
        true
    }
}
