// Shared message types: mirror docs/protocol.md §1 and frontend/src/lib/types.ts.
// Unknown fields are ignored (Json { ignoreUnknownKeys }), so older apps keep working with newer firmware.
package dev.petfeeder.app.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

val ProtocolJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = false
    coerceInputValues = true
}

@Serializable
data class CloudInfo(val paired: Boolean = false, val enabled: Boolean = false, val url: String = "")

@Serializable
data class Info(
    val proto: Int = 1,
    @SerialName("device_id") val deviceId: String = "",
    val model: String = "",
    val fw: String = "",
    val www: String = "",
    val mode: String = "normal",          // setup|normal|eco|safe
    @SerialName("time_synced") val timeSynced: Boolean = false,
    val cloud: CloudInfo = CloudInfo(),
    @SerialName("ota_repo") val otaRepo: String = "",
    @SerialName("pin_set") val pinSet: Boolean = false,
    /** Home network the feeder is connected to; empty when not connected. */
    @SerialName("wifi_ssid") val wifiSsid: String = "",
)

@Serializable
data class NextFeed(val slot: Int = 0, val ts: Long = 0, val grams: Double = 0.0)

@Serializable
data class Status(
    val ts: Long = 0,
    @SerialName("bowl_g") val bowlG: Double = 0.0,
    @SerialName("hopper_pct") val hopperPct: Int = 0,
    @SerialName("hopper_mm") val hopperMm: Int = 0,
    @SerialName("vbat_mv") val vbatMv: Int = 0,          // 0 when no battery is configured
    /** Config power.battery; null on firmware that predates the setting. */
    val battery: Boolean? = null,
    /** While a feed runs: the portion asked for and the grams that reached the bowl so far. */
    @SerialName("feed_target_g") val feedTargetG: Double = 0.0,
    @SerialName("feed_dispensed_g") val feedDispensedG: Double = 0.0,
    val mode: String = "normal",
    @SerialName("time_synced") val timeSynced: Boolean = false,
    val feeder: String = "idle",          // idle|prechime|opening|dispensing|closing|settle|fault
    @SerialName("next_feed") val nextFeed: NextFeed? = null,
    val wifi: String = "",
    val rssi: Int = 0,
    val ble: String = "",
    val cloud: String = "",
    val ip: String = "",
    @SerialName("uptime_s") val uptimeS: Long = 0,
)

@Serializable
data class FeederEvent(
    val ts: Long,
    val type: String,
    val source: String = "",
    val data: JsonObject = JsonObject(emptyMap()),
)

@Serializable
data class ScheduleSlot(val id: Int, val time: String, val grams: Double, val enabled: Boolean = true)

@Serializable
data class HopperConfig(
    @SerialName("empty_mm") val emptyMm: Int = 250,
    @SerialName("full_mm") val fullMm: Int = 40,
    @SerialName("low_pct") val lowPct: Int = 15,
)

@Serializable
data class OtaConfig(val repo: String = "", @SerialName("auto_check") val autoCheck: Boolean = true)

/** The parts of the config the app edits. Writes send only changed sections (set_config is a partial merge). */
@Serializable
data class Config(
    val v: Int = 1,
    val name: String = "",
    val tz: String = "WIB-7",
    val schedule: List<ScheduleSlot> = emptyList(),
    val feed: FeedConfig = FeedConfig(),
    val hopper: HopperConfig = HopperConfig(),
    val power: PowerConfig = PowerConfig(),
    val ota: OtaConfig = OtaConfig(),
)

/** Feeding behaviour (firmware storage::Config, docs/protocol.md config). */
@Serializable
data class FeedConfig(
    @SerialName("default_g") val defaultG: Double = 20.0,
    val chime: Boolean = true,
    @SerialName("grace_min") val graceMin: Int = 30,
    @SerialName("max_open_ms") val maxOpenMs: Int = 8000,
    @SerialName("overshoot_g") val overshootG: Double = 2.0,
)

@Serializable
data class PowerConfig(
    @SerialName("eco_sample_min") val ecoSampleMin: Int = 15,
    @SerialName("oled_timeout_s") val oledTimeoutS: Int = 60,
    @SerialName("ble_in_normal") val bleInNormal: Boolean = true,
    /** The feeder runs on a battery. Off (the default): no battery reading, the apps say "No battery". */
    val battery: Boolean = false,
)

@Serializable
data class Command(val id: String? = null, val cmd: String, val args: JsonObject? = null)

@Serializable
data class Ack(val id: String? = null, val ok: Boolean = false, val error: String? = null)

/** Decoded 16-byte raw log record (core/LogCodec.kt). Field names match the shared fixtures. */
@Serializable
data class LogRecord(
    val ts: Long,
    @SerialName("bowl_g") val bowlG: Double,
    @SerialName("hopper_mm") val hopperMm: Int,
    @SerialName("vbat_mv") val vbatMv: Int,
    val type: String,                    // sample|feed|event
    val unsynced: Boolean = false,
    val eco: Boolean = false,
)

/** WebSocket envelope (protocol.md §3): {"t": "...", "d": {...}}. */
@Serializable
data class Frame(val t: String, val d: JsonElement? = null)

/** One network from a feeder-side Wi-Fi scan (GET /api/wifi/scan or the `wifi_scan` command). */
@Serializable
data class WifiNetwork(val ssid: String, val rssi: Int = 0, val secure: Boolean = true)

/** Wi-Fi provisioning progress, from /api/wifi/status or the BLE wifi_prov characteristic. */
@Serializable
data class ProvisionState(val state: String, val ip: String? = null, val error: String? = null)
