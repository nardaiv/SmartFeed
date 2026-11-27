package dev.petfeeder.app.transport

import dev.petfeeder.app.ble.FeederUuids
import dev.petfeeder.app.ble.GattClient
import dev.petfeeder.app.ble.LogStream
import dev.petfeeder.app.ble.Reassembler
import dev.petfeeder.app.core.LogCodec
import dev.petfeeder.app.model.Ack
import dev.petfeeder.app.model.Config
import dev.petfeeder.app.model.FeederEvent
import dev.petfeeder.app.model.Info
import dev.petfeeder.app.model.LogRecord
import dev.petfeeder.app.model.ProtocolJson
import dev.petfeeder.app.model.ProvisionState
import dev.petfeeder.app.model.Status
import dev.petfeeder.app.ota.OtaLink
import dev.petfeeder.app.ota.OtaReply
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * GATT transport (docs/protocol.md §4). Create it with a connected [GattClient] via [open].
 * BLE needs no PIN: the bonded, passkey-encrypted link is the authorization.
 */
class BleTransport private constructor(val gatt: GattClient) : Transport {
    override val kind = Transport.Kind.BLE
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val nextId = AtomicInteger(1)

    /** Complete JSON messages per characteristic, after reassembly. */
    private val messages = MutableSharedFlow<Pair<UUID, JsonObject>>(extraBufferCapacity = 64)
    /** One request at a time per characteristic whose replies are not tagged with an id. */
    private val configLock = Mutex()
    private val logsLock = Mutex()

    /** ota_ctrl replies, consumed by [otaLink]. */
    private val otaReplies = Channel<OtaReply>(Channel.UNLIMITED)

    private fun start() {
        val reassemblers = mutableMapOf<UUID, Reassembler>()
        scope.launch {
            on(FeederUuids.OTA_CTRL).collect { o ->
                otaReplies.trySend(OtaReply(
                    op = o["op"]?.jsonPrimitive?.content ?: "",
                    ok = o["ok"]?.jsonPrimitive?.booleanOrNull ?: false,
                    nextOffset = o["next_offset"]?.jsonPrimitive?.intOrNull ?: 0,
                    error = o["error"]?.jsonPrimitive?.content,
                ))
            }
        }
        scope.launch {
            gatt.notifications.collect { n ->
                if (n.uuid == FeederUuids.LOGS) return@collect  // binary; collected by logs()
                val msg = reassemblers.getOrPut(n.uuid, ::Reassembler).feed(n.value) ?: return@collect
                runCatching { ProtocolJson.parseToJsonElement(msg).jsonObject }
                    .onSuccess { messages.emit(n.uuid to it) }
            }
        }
    }

    private fun on(uuid: UUID) = messages.filter { it.first == uuid }.mapNotNull { it.second }

    override suspend fun command(cmd: String, args: JsonObject?): JsonObject {
        val id = "a-${nextId.getAndIncrement()}"
        val body = buildJsonObject {
            put("id", id)
            put("cmd", cmd)
            args?.let { put("args", it) }
        }
        val ack = coroutineScope {
            // Subscribe before writing, so a fast reply is not missed. Acks share the event characteristic.
            val reply = async { withTimeout(10_000) { on(FeederUuids.EVENT).first { it["id"]?.jsonPrimitive?.content == id && "ok" in it } } }
            gatt.writeMessage(FeederUuids.SERVICE, FeederUuids.COMMAND, body.toString())
            reply.await()
        }
        val parsed = ProtocolJson.decodeFromJsonElement<Ack>(ack)
        if (!parsed.ok) throw CommandFailedException(parsed.error ?: "command failed")
        return ack
    }

    override suspend fun info(): Info =
        ProtocolJson.decodeFromJsonElement(command("get_info")["info"] ?: throw CommandFailedException("firmware has no get_info"))

    /** The status characteristic is notify-only in practice (1 Hz), so wait for the next one. */
    override suspend fun status(): Status = withTimeout(5_000) {
        ProtocolJson.decodeFromJsonElement(on(FeederUuids.STATUS).first())
    }

    override suspend fun getConfig(): Config = configLock.withLock {
        coroutineScope {
            val reply = async { withTimeout(10_000) { on(FeederUuids.CONFIG).first { "v" in it } } }
            gatt.writeMessage(FeederUuids.SERVICE, FeederUuids.CONFIG, """{"op":"get"}""")
            ProtocolJson.decodeFromJsonElement(reply.await())
        }
    }

    override suspend fun setConfig(partial: JsonObject) = configLock.withLock {
        val res = coroutineScope {
            val reply = async { withTimeout(10_000) { on(FeederUuids.CONFIG).first { "ok" in it } } }
            gatt.writeMessage(FeederUuids.SERVICE, FeederUuids.CONFIG, partial.toString())
            ProtocolJson.decodeFromJsonElement<Ack>(reply.await())
        }
        if (!res.ok) throw CommandFailedException(res.error ?: "config rejected")
    }

    override suspend fun logs(from: Long, to: Long): List<LogRecord> = logsLock.withLock {
        val stream = LogStream()
        coroutineScope {
            val collector = async {
                // ~20 KB/s worst case; a week of 5-minute samples is ~32 KB.
                withTimeout(120_000) {
                    gatt.notifications.filter { it.uuid == FeederUuids.LOGS }
                        .takeWhile { stream.feed(it.value); !stream.done }
                        .collect {}
                }
            }
            gatt.write(FeederUuids.SERVICE, FeederUuids.LOGS, """{"from":$from,"to":$to}""".toByteArray())
            collector.await()
        }
        LogCodec.decode(stream.bytes())
    }

    /** Events are not stored for BLE reads yet; the app keeps those it receives live. */
    override suspend fun events(): List<FeederEvent> = emptyList()

    override suspend fun syncTime(epoch: Long) {
        val v = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(epoch.toInt()).array()
        gatt.write(FeederUuids.SERVICE, FeederUuids.TIME, v)
    }

    override fun provisionWifi(ssid: String, pass: String): Flow<ProvisionState> = flow {
        coroutineScope {
            val replies = async {
                withTimeout(45_000) {
                    val out = mutableListOf<ProvisionState>()
                    on(FeederUuids.WIFI).map { ProtocolJson.decodeFromJsonElement<ProvisionState>(it) }
                        .takeWhile { out += it; it.state == "connecting" }.collect {}
                    out.last()
                }
            }
            gatt.writeMessage(FeederUuids.SERVICE, FeederUuids.WIFI, buildJsonObject { put("ssid", ssid); put("pass", pass) }.toString())
            emit(ProvisionState("connecting"))
            emit(replies.await())
        }
    }

    override fun live(): Flow<Live> = messages.mapNotNull { (uuid, obj) ->
        runCatching {
            when {
                uuid == FeederUuids.STATUS -> Live.StatusUpdate(ProtocolJson.decodeFromJsonElement(obj))
                uuid == FeederUuids.EVENT && "type" in obj -> Live.Event(ProtocolJson.decodeFromJsonElement(obj))
                else -> null
            }
        }.getOrNull()
    }

    /** BLE OTA link (Phase 12). ota_ctrl takes a plain JSON write (no chunk flags); replies are matched by `op`. */
    fun otaLink(): OtaLink = object : OtaLink {
        override val mtu get() = gatt.mtu
        override suspend fun ctrl(op: String, json: String): OtaReply {
            drainReplies()
            gatt.write(FeederUuids.OTA_SERVICE, FeederUuids.OTA_CTRL, json.toByteArray())
            // "end" includes the SHA-256 check and partition switch on the feeder.
            return withTimeout(if (op == "end") 20_000 else 10_000) {
                var r = otaReplies.receive()
                while (r.op != op) r = otaReplies.receive()
                r
            }
        }
        override suspend fun data(packet: ByteArray) =
            gatt.write(FeederUuids.OTA_SERVICE, FeederUuids.OTA_DATA, packet, withResponse = false)
        override suspend fun nextReply(timeoutMs: Long): OtaReply? = withTimeoutOrNull(timeoutMs) {
            var r = otaReplies.receive()
            while (r.op !in DATA_OPS) r = otaReplies.receive()
            r
        }
        override fun drainReplies(): List<OtaReply> = buildList {
            while (true) add(otaReplies.tryReceive().getOrNull() ?: break)
        }.filter { it.op in DATA_OPS }
    }

    override fun close() {
        scope.cancel()
        gatt.close()
    }

    companion object {
        private val DATA_OPS = setOf("window", "gap", "data")
        private val NOTIFY = listOf(
            FeederUuids.SERVICE to FeederUuids.STATUS, FeederUuids.SERVICE to FeederUuids.EVENT,
            FeederUuids.SERVICE to FeederUuids.CONFIG, FeederUuids.SERVICE to FeederUuids.WIFI,
            FeederUuids.SERVICE to FeederUuids.LOGS, FeederUuids.OTA_SERVICE to FeederUuids.OTA_CTRL,
        )

        /** Connects (and bonds on first use), enables every notification, and returns a ready transport. */
        suspend fun open(gatt: GattClient): BleTransport {
            gatt.connect()
            val t = BleTransport(gatt)
            t.start()
            try {
                for ((svc, chr) in NOTIFY) gatt.enableNotifications(svc, chr)
            } catch (e: Exception) {
                t.close()
                throw e
            }
            return t
        }
    }
}

