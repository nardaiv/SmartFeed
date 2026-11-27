package dev.petfeeder.app.transport

import dev.petfeeder.app.model.Config
import dev.petfeeder.app.model.FeederEvent
import dev.petfeeder.app.model.Info
import dev.petfeeder.app.model.LogRecord
import dev.petfeeder.app.model.NextFeed
import dev.petfeeder.app.model.ProtocolJson
import dev.petfeeder.app.model.ProvisionState
import dev.petfeeder.app.model.ScheduleSlot
import dev.petfeeder.app.model.Status
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.math.max
import kotlin.math.sin

/** A simulated feeder: lets you work on the UI before the hardware exists (no network, no BLE). */
class DemoTransport : Transport {
    override val kind = Transport.Kind.DEMO
    private var bowl = 12.0
    private var hopperMm = 120
    private var config = Config(
        name = "Demo feeder",
        schedule = listOf(ScheduleSlot(1, "07:00", 30.0), ScheduleSlot(2, "18:00", 30.0)),
        ota = dev.petfeeder.app.model.OtaConfig(repo = "OWNER/REPO"),
    )
    private val events = mutableListOf<FeederEvent>()

    private fun now() = System.currentTimeMillis() / 1000

    override suspend fun info() = Info(deviceId = "pf-demo", model = "demo", fw = "1.0.0", www = "1.0.0", timeSynced = true)

    override suspend fun status() = Status(
        ts = now(), bowlG = bowl, hopperMm = hopperMm,
        hopperPct = ((250 - hopperMm) * 100 / 210).coerceIn(0, 100),
        vbatMv = 4020, timeSynced = true, wifi = "up", rssi = -58, ip = "demo",
        nextFeed = NextFeed(slot = 2, ts = now() + 3 * 3600, grams = 30.0), uptimeS = now() % 100_000,
    )

    override suspend fun getConfig() = config

    override suspend fun setConfig(partial: JsonObject) {
        val merged = JsonObject(ProtocolJson.encodeToJsonElement(Config.serializer(), config).let { it as JsonObject } + partial)
        config = ProtocolJson.decodeFromJsonElement(merged)
    }

    override suspend fun command(cmd: String, args: JsonObject?): JsonObject {
        when (cmd) {
            "feed" -> {
                val g = args?.get("grams")?.jsonPrimitive?.doubleOrNull ?: 20.0
                delay(1500)
                bowl += g
                hopperMm += 2
                events += FeederEvent(now(), "feed_done", "ble", buildJsonObject { put("target_g", g); put("dispensed_g", g - 0.4) })
            }
            "tare" -> bowl = 0.0
        }
        return buildJsonObject { put("ok", true) }
    }

    /** A week of 15-minute samples with two meals a day and a slowly falling hopper. */
    override suspend fun logs(from: Long, to: Long): List<LogRecord> {
        val out = mutableListOf<LogRecord>()
        var t = max(from, to - 7 * 86400) / 900 * 900
        var b = 0.0
        var mm = 80
        while (t < to) {
            val hour = ((t + 7 * 3600) % 86400) / 3600
            val type = if (hour == 7L || hour == 18L) { if (t % 3600 == 0L) { b += 30; mm += 3; "feed" } else "sample" } else "sample"
            if (type == "sample" && b > 0 && (hour in 7..9 || hour in 18..20)) b = max(0.0, b - 4 - 2 * sin(t / 5000.0))
            out += LogRecord(t, Math.round(b * 10) / 10.0, mm, 4050, type)
            t += 900
        }
        return out
    }

    override suspend fun events() = events.toList()
    override suspend fun syncTime(epoch: Long) {}

    override fun provisionWifi(ssid: String, pass: String): Flow<ProvisionState> = flow {
        emit(ProvisionState("connecting"))
        delay(2000)
        emit(if (pass.length >= 8) ProvisionState("ok", ip = "192.168.1.77") else ProvisionState("fail", error = "wrong password"))
    }

    override fun live(): Flow<Live> = flow {
        while (true) {
            delay(1000)
            emit(Live.StatusUpdate(status()))
        }
    }
}
