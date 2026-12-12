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
import dev.petfeeder.app.model.WifiNetwork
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
    private var pouring = 0.0 to 0.0   // (grams so far, target) while a demo feed runs
    private var config = Config(
        name = "Demo feeder",
        schedule = listOf(ScheduleSlot(1, "07:00", 30.0), ScheduleSlot(2, "18:00", 30.0)),
        ota = dev.petfeeder.app.model.OtaConfig(repo = "nardaiv/SmartFeed"),
    )
    private fun now() = System.currentTimeMillis() / 1000

    /** 30 days of the two scheduled feeds, so the statistics page has "fed" numbers in demo mode. */
    private val events = mutableListOf<FeederEvent>().apply {
        val today = (now() + TZ) / 86400
        for (day in today - 29..today) for (hour in listOf(7, 18)) {
            val ts = day * 86400 + hour * 3600 - TZ
            if (ts > now()) continue
            add(FeederEvent(ts, "feed_done", "schedule", buildJsonObject { put("target_g", 30.0); put("dispensed_g", 29.6) }))
        }
        sortByDescending { it.ts }
    }

    override suspend fun info() = Info(deviceId = "pf-demo", model = "demo", fw = "1.0.0", www = "1.0.0", timeSynced = true, wifiSsid = "HomeNet")

    override suspend fun status() = Status(
        ts = now(), bowlG = bowl, hopperMm = hopperMm,
        hopperPct = ((250 - hopperMm) * 100 / 210).coerceIn(0, 100),
        vbatMv = if (config.power.battery) 3980 else 0, battery = config.power.battery,
        feeder = if (pouring.second > 0) "dispensing" else "idle", feedTargetG = pouring.second, feedDispensedG = pouring.first,
        timeSynced = true, wifi = "up", rssi = -58, ip = "demo",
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
                // Pour in small steps so the dashboard's progress bar has something to show.
                var got = 0.0
                while (got < g) {
                    pouring = got to g
                    delay(400)
                    val step = minOf(g - got, 2.0)
                    got += step
                    bowl += step
                }
                pouring = 0.0 to 0.0
                hopperMm += 2
                events += FeederEvent(now(), "feed_done", "ble", buildJsonObject { put("target_g", g); put("dispensed_g", g - 0.4) })
            }
            "tare" -> bowl = 0.0
            "calibrate" -> delay(800)
            "reboot", "factory_reset", "set_pin" -> {}
        }
        return buildJsonObject { put("ok", true) }
    }

    /**
     * Up to 30 days of 15-minute samples: two feeds a day, an appetite that varies from day to day (so the
     * charts and the appetite alert have something to show) and a slowly falling hopper.
     */
    override suspend fun logs(from: Long, to: Long): List<LogRecord> {
        val out = mutableListOf<LogRecord>()
        var t = max(from, to - 30 * 86400) / 900 * 900
        var b = 0.0
        var mm = 60
        while (t < to) {
            val local = t + TZ
            val hour = (local % 86400) / 3600
            val appetite = 0.8 + 0.35 * sin((local / 86400) * 1.3)  // 0.45 … 1.15 of the usual pace
            val type = if ((hour == 7L || hour == 18L) && local % 3600 == 0L) { b += 29.6; mm += 1; "feed" } else "sample"
            if (type == "sample" && b > 0 && (hour in 7..9 || hour in 18..20)) b = max(0.0, b - appetite * (4 + 2 * sin(t / 5000.0)))
            out += LogRecord(t, Math.round(b * 10) / 10.0, mm.coerceAtMost(240), 4050, type)
            t += 900
        }
        return out
    }

    private companion object {
        const val TZ = 7 * 3600L  // demo data is laid out in WIB, like the analytics default
    }

    override suspend fun scanWifi(): List<WifiNetwork> {
        delay(1500)
        return listOf(WifiNetwork("HomeNet", -48), WifiNetwork("HomeNet-5G-Ext", -61), WifiNetwork("Kos Melati 2", -70),
            WifiNetwork("CoffeeShop Free", -79, secure = false))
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
