package dev.petfeeder.app.transport

import dev.petfeeder.app.core.LogCodec
import dev.petfeeder.app.model.Ack
import dev.petfeeder.app.model.Config
import dev.petfeeder.app.model.FeederEvent
import dev.petfeeder.app.model.Frame
import dev.petfeeder.app.model.Info
import dev.petfeeder.app.model.LogRecord
import dev.petfeeder.app.model.ProtocolJson
import dev.petfeeder.app.model.ProvisionState
import dev.petfeeder.app.model.Status
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The feeder's local HTTP API (docs/protocol.md §2). `baseUrl` like "http://192.168.1.50".
 * `token` is the PIN session token (null when the feeder has no PIN); [auth] fetches one.
 */
class LanTransport(
    private val baseUrl: String,
    var token: String? = null,
    private val client: OkHttpClient = defaultClient,
) : Transport {
    override val kind = Transport.Kind.LAN
    private val jsonType = "application/json".toMediaType()

    private fun request(path: String) = Request.Builder().url(baseUrl.trimEnd('/') + path).apply {
        token?.let { header("Authorization", "Bearer $it") }
    }

    private suspend fun call(req: Request): Response = suspendCancellableCoroutine { cont ->
        val call = client.newCall(req)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
            override fun onResponse(call: Call, response: Response) = cont.resume(response)
        })
    }

    private suspend fun text(req: Request): String = withContext(Dispatchers.IO) {
        call(req).use { res ->
            val body = res.body.string()
            if (res.code == 401) throw AuthRequiredException()
            if (!res.isSuccessful) {
                val msg = runCatching { ProtocolJson.parseToJsonElement(body).jsonObject["error"]?.jsonPrimitive?.content }.getOrNull()
                throw IOException(msg ?: "HTTP ${res.code}")
            }
            body
        }
    }

    private suspend fun get(path: String) = text(request(path).get().build())
    private suspend fun post(path: String, body: String) = text(request(path).post(body.toRequestBody(jsonType)).build())

    /** Exchanges the PIN for a session token (429 = locked out after 5 failures). */
    suspend fun auth(pin: String): String {
        val body = post("/api/auth", buildJsonObject { put("pin", pin) }.toString())
        return ProtocolJson.parseToJsonElement(body).jsonObject["token"]!!.jsonPrimitive.content.also { token = it }
    }

    override suspend fun info(): Info = ProtocolJson.decodeFromString(get("/api/info"))
    override suspend fun status(): Status = ProtocolJson.decodeFromString(get("/api/status"))
    override suspend fun getConfig(): Config = ProtocolJson.decodeFromString(get("/api/config"))

    override suspend fun setConfig(partial: JsonObject) {
        text(request("/api/config").put(partial.toString().toRequestBody(jsonType)).build())
    }

    override suspend fun command(cmd: String, args: JsonObject?): JsonObject {
        val body = buildJsonObject {
            put("cmd", cmd)
            args?.let { put("args", it) }
        }
        val ack = ProtocolJson.parseToJsonElement(post("/api/command", body.toString())).jsonObject
        val parsed = ProtocolJson.decodeFromJsonElement<Ack>(ack)
        if (!parsed.ok) throw CommandFailedException(parsed.error ?: "command failed")
        return ack
    }

    override suspend fun logs(from: Long, to: Long): List<LogRecord> = withContext(Dispatchers.IO) {
        call(request("/api/logs?from=$from&to=$to").get().build()).use { res ->
            if (!res.isSuccessful) throw IOException("logs HTTP ${res.code}")
            LogCodec.decode(res.body.bytes())  // binary: ~4x smaller than NDJSON
        }
    }

    override suspend fun events(): List<FeederEvent> =
        get("/api/events").lineSequence().filter { it.isNotBlank() }
            .map { ProtocolJson.decodeFromString<FeederEvent>(it) }.toList()

    override suspend fun syncTime(epoch: Long) {
        post("/api/time", buildJsonObject { put("epoch", epoch) }.toString())
    }

    override fun provisionWifi(ssid: String, pass: String): Flow<ProvisionState> = flow {
        post("/api/wifi", buildJsonObject { put("ssid", ssid); put("pass", pass) }.toString())
        emit(ProvisionState("connecting"))
        // The feeder tests the credentials, then saves and reboots only on success.
        repeat(30) {
            delay(1000)
            val st = runCatching { ProtocolJson.decodeFromString<ProvisionState>(get("/api/wifi/status")) }
                .getOrElse { return@flow emit(ProvisionState("ok")) }  // gone = rebooting onto the new network
            if (st.state == "ok" || st.state == "fail") return@flow emit(st)
        }
        emit(ProvisionState("fail", error = "timed out"))
    }

    /** /ws with automatic reconnect (exponential backoff up to 30 s). */
    override fun live(): Flow<Live> = callbackFlow {
        val url = baseUrl.replaceFirst("http", "ws").trimEnd('/') + "/ws"
        val ws = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                token?.let { webSocket.send("""{"t":"auth","d":{"token":"$it"}}""") }
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                parseFrame(text)?.let { trySend(it) }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { close(t) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { close(IOException("closed $code")) }
        })
        awaitClose { ws.close(1000, null) }
    }.retryWhen { _, attempt ->
        delay(minOf(30_000L, 1000L shl attempt.toInt().coerceAtMost(5)))
        true
    }

    companion object {
        val defaultClient: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()

        /** Parses one WebSocket frame (protocol.md §3); unknown frame types are ignored. */
        fun parseFrame(text: String): Live? = runCatching {
            val f = ProtocolJson.decodeFromString<Frame>(text)
            val d = f.d ?: return null
            when (f.t) {
                "status" -> Live.StatusUpdate(ProtocolJson.decodeFromJsonElement(d))
                "event" -> Live.Event(ProtocolJson.decodeFromJsonElement(d))
                "ota" -> Live.Ota(d.jsonObject["phase"]?.jsonPrimitive?.content ?: "", d.jsonObject["pct"]?.jsonPrimitive?.intOrNull)
                else -> null
            }
        }.getOrNull()
    }
}
