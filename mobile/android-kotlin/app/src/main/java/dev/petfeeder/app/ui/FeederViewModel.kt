package dev.petfeeder.app.ui

import android.app.Application
import android.bluetooth.BluetoothDevice
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.petfeeder.app.BuildConfig
import dev.petfeeder.app.ble.GattClient
import dev.petfeeder.app.cloud.CloudClient
import dev.petfeeder.app.cloud.CloudDevice
import dev.petfeeder.app.ota.BleOta
import dev.petfeeder.app.ota.OtaService
import dev.petfeeder.app.push.Fcm
import dev.petfeeder.app.transport.CloudTransport
import dev.petfeeder.app.update.FirmwareDownloader
import java.security.SecureRandom
import dev.petfeeder.app.core.Analytics
import dev.petfeeder.app.core.Appetite
import dev.petfeeder.app.core.compareSemver
import dev.petfeeder.app.core.DaySummary
import dev.petfeeder.app.core.Meal
import dev.petfeeder.app.data.Prefs
import dev.petfeeder.app.model.Config
import dev.petfeeder.app.model.FeederEvent
import dev.petfeeder.app.model.Info
import dev.petfeeder.app.model.ProtocolJson
import dev.petfeeder.app.model.ProvisionState
import dev.petfeeder.app.model.ScheduleSlot
import dev.petfeeder.app.model.Status
import dev.petfeeder.app.notify.Notifications
import dev.petfeeder.app.transport.AuthRequiredException
import dev.petfeeder.app.transport.BleTransport
import dev.petfeeder.app.transport.DemoTransport
import dev.petfeeder.app.transport.LanTransport
import dev.petfeeder.app.transport.Live
import dev.petfeeder.app.transport.Transport
import dev.petfeeder.app.update.GhRelease
import dev.petfeeder.app.update.GitHubReleases
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class HistoryState(
    val loading: Boolean = false,
    val days: List<DaySummary> = emptyList(),
    val meals: List<Meal> = emptyList(),
    val daysUntilEmpty: Double? = null,
    val appetite: Appetite? = null,
    val approximate: Boolean = false,  // some records were stamped while the clock was unsynced
)

/** BLE OTA progress (Phase 12). */
data class OtaUi(val phase: String, val pct: Int = 0, val error: String? = null) {
    val running get() = error == null && phase != "done"
}

data class CloudUi(
    val url: String = BuildConfig.DEFAULT_CLOUD_URL,
    val loggedIn: Boolean = false,
    val devices: List<CloudDevice> = emptyList(),
    val claimCode: String? = null,
    val ntfyTopic: String? = null,
    val fcmAvailable: Boolean = false,
    val fcmRegistered: Boolean = false,
    val busy: Boolean = false,
)

data class UiState(
    val connecting: Boolean = false,
    val transportKind: Transport.Kind? = null,
    val info: Info? = null,
    val status: Status? = null,
    val config: Config? = null,
    val events: List<FeederEvent> = emptyList(),
    val history: HistoryState = HistoryState(),
    val needPin: Boolean = false,
    val release: GhRelease? = null,
    val ota: OtaUi? = null,
    val message: String? = null,
)

class FeederViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = Prefs(app)
    private val releases = GitHubReleases(LanTransport.defaultClient)
    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui.asStateFlow()
    private val _cloud = MutableStateFlow(CloudUi())
    val cloud: StateFlow<CloudUi> = _cloud.asStateFlow()
    private var cloudClient: CloudClient? = null

    init {
        viewModelScope.launch {
            val url = prefs.cloudUrl() ?: BuildConfig.DEFAULT_CLOUD_URL
            val token = prefs.cloudToken()
            cloudClient = CloudClient(LanTransport.defaultClient, url, token)
            _cloud.value = CloudUi(url = url, loggedIn = token != null, ntfyTopic = prefs.ntfyTopic(), fcmAvailable = Fcm.available(app))
            if (token != null) registerFcm()
        }
    }

    private var transport: Transport? = null
    private var liveJob: Job? = null

    private fun say(msg: String?) = _ui.update { it.copy(message = msg) }
    fun clearMessage() = say(null)

    private fun launchSafe(block: suspend () -> Unit) = viewModelScope.launch {
        try {
            block()
        } catch (e: AuthRequiredException) {
            _ui.update { it.copy(needPin = true) }
        } catch (e: Exception) {
            say(e.message ?: e.toString())
        }
    }

    // ---- connecting ----

    fun connectLan(baseUrl: String) = connect { LanTransport(baseUrl, prefs.token()).also { prefs.setLan(baseUrl) } }
    fun connectBle(device: BluetoothDevice) = connect { BleTransport.open(GattClient(getApplication(), device)) }
    fun connectDemo() = connect { DemoTransport() }
    fun connectCloud(deviceId: String) = connect { CloudTransport(cloudClient!!, deviceId) }

    private fun connect(make: suspend () -> Transport) {
        disconnect()
        _ui.update { UiState(connecting = true) }
        launchSafe {
            try {
                val t = make()
                transport = t
                val info = t.info()
                // The phone's clock is a good time source while the feeder has never reached NTP (plan.md §6.5).
                if (!info.timeSynced) runCatching { t.syncTime() }
                _ui.update { it.copy(transportKind = t.kind, info = info, connecting = false) }
                startLive(t)
                refresh()
                checkUpdate(info)
            } finally {
                _ui.update { it.copy(connecting = false) }
            }
        }
    }

    // ---- cloud (Phase 14, opt-in) ----

    private fun cloudSafe(block: suspend (CloudClient) -> Unit) = launchSafe {
        val c = cloudClient ?: return@launchSafe
        _cloud.update { it.copy(busy = true) }
        try {
            block(c)
        } catch (e: AuthRequiredException) {
            prefs.setCloud(c.serverUrl, null)
            _cloud.update { it.copy(loggedIn = false) }
            say("Cloud session expired, log in again")
        } finally {
            _cloud.update { it.copy(busy = false) }
        }
    }

    fun cloudLogin(url: String, email: String, password: String, signup: Boolean) = cloudSafe {
        val c = CloudClient(LanTransport.defaultClient, url.trim())
        val token = c.login(email.trim(), password, signup)
        cloudClient = c
        prefs.setCloud(c.serverUrl, token)
        _cloud.update { it.copy(url = c.serverUrl, loggedIn = true) }
        cloudDevices()
        registerFcm()
    }

    fun cloudLogout() = cloudSafe { c ->
        c.logout()
        prefs.setCloud(c.serverUrl, null)
        _cloud.update { CloudUi(url = c.serverUrl, ntfyTopic = it.ntfyTopic, fcmAvailable = it.fcmAvailable) }
    }

    /** Android push for this phone, when the build includes Firebase (google-services.json). */
    private fun registerFcm() = cloudSafe {
        Fcm.requestRegistration(getApplication())             // a fresh token also arrives via FcmService
        if (Fcm.syncWithCloud(getApplication())) _cloud.update { it.copy(fcmRegistered = true) }
    }

    fun cloudDevices() = cloudSafe { c -> _cloud.update { it.copy(devices = c.devices()) } }

    /**
     * One-tap pairing: while connected to the feeder locally (LAN or BLE), create a claim code on the
     * server and hand it to the feeder together with the server URL (cloud_claim is local-only).
     */
    fun pairCurrentFeeder() = cloudSafe { c ->
        val t = transport ?: return@cloudSafe
        if (t.kind == Transport.Kind.CLOUD || t.kind == Transport.Kind.DEMO) return@cloudSafe say("Connect to the feeder locally first")
        val claim = c.createClaim()
        _cloud.update { it.copy(claimCode = claim.code) }
        t.command("cloud_claim", buildJsonObject { put("url", c.serverUrl); put("code", claim.code) })
        say("Pairing… the feeder shows up in your cloud devices in a few seconds")
    }

    /**
     * Remote alerts without Firebase: a random ntfy topic registered as a push target. The user subscribes
     * to it in the ntfy app (works with self-hosted ntfy too). FCM needs the Firebase project (devlog #40).
     */
    fun enableNtfyAlerts() = cloudSafe { c ->
        val topic = prefs.ntfyTopic() ?: ("petfeeder-" + ByteArray(9).also { SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it) }).also { prefs.setNtfyTopic(it) }
        c.addPushTarget("ntfy", topic)
        _cloud.update { it.copy(ntfyTopic = topic) }
    }

    private fun startLive(t: Transport) {
        liveJob?.cancel()
        liveJob = viewModelScope.launch {
            t.live().collect { live ->
                when (live) {
                    is Live.StatusUpdate -> _ui.update { it.copy(status = live.status) }
                    is Live.Event -> {
                        _ui.update { it.copy(events = (listOf(live.event) + it.events).take(50)) }
                        // Instant local notifications while connected (BLE or LAN), no server involved.
                        Notifications.forEvent(live.event)?.let { (ch, text) ->
                            Notifications.show(getApplication(), live.event.ts.toInt(), ch, text)
                        }
                    }
                    is Live.Ota -> say("Update: ${live.phase} ${live.pct ?: ""}%")
                }
            }
        }
    }

    fun disconnect() {
        liveJob?.cancel()
        transport?.close()
        transport = null
        _ui.value = UiState()
    }

    fun refresh() = launchSafe {
        val t = transport ?: return@launchSafe
        val status = t.status()
        val config = t.getConfig()
        val events = runCatching { t.events() }.getOrDefault(emptyList()).sortedByDescending { it.ts }
        _ui.update { it.copy(status = status, config = config, events = events.ifEmpty { it.events }) }
    }

    // ---- PIN ----

    fun submitPin(pin: String) = launchSafe {
        val lan = transport as? LanTransport ?: return@launchSafe
        prefs.setToken(lan.auth(pin))
        _ui.update { it.copy(needPin = false) }
        refresh()
    }

    fun dismissPin() = _ui.update { it.copy(needPin = false) }

    // ---- actions ----

    fun feed(grams: Double?) = launchSafe {
        transport?.command("feed", grams?.let { g -> buildJsonObject { put("grams", g) } })
        say("Feeding…")
    }

    fun tare() = launchSafe {
        transport?.command("tare")
        say("Scale zeroed")
    }

    fun buzz() = launchSafe { transport?.command("buzz", buildJsonObject { put("pattern", "find") }) }

    fun saveSchedule(slots: List<ScheduleSlot>) = launchSafe {
        val t = transport ?: return@launchSafe
        val json = ProtocolJson.encodeToJsonElement(ListSerializer(ScheduleSlot.serializer()), slots)
        t.setConfig(buildJsonObject { put("schedule", json) })
        _ui.update { it.copy(config = t.getConfig()) }
        say("Schedule saved")
    }

    fun syncTime() = launchSafe {
        transport?.syncTime()
        say("Clock set from the phone")
    }

    fun provisionWifi(ssid: String, pass: String): Flow<ProvisionState>? = transport?.provisionWifi(ssid, pass)

    fun loadHistory(days: Int = 7) = launchSafe {
        val t = transport ?: return@launchSafe
        _ui.update { it.copy(history = it.history.copy(loading = true)) }
        try {
            val to = System.currentTimeMillis() / 1000 + 1
            val records = t.logs(to - days * 86400L, to)  // one request for the whole range
            val events = _ui.value.events
            val summaries = Analytics.dailySummaries(records, events)
            val emptyMm = _ui.value.config?.hopper?.emptyMm ?: 250
            _ui.update {
                it.copy(history = HistoryState(
                    days = summaries,
                    meals = Analytics.detectMeals(records).takeLast(20).reversed(),
                    daysUntilEmpty = Analytics.daysUntilEmpty(records, emptyMm),
                    appetite = Analytics.appetiteAlert(summaries),
                    approximate = records.any { r -> r.unsynced },
                ))
            }
        } finally {
            _ui.update { it.copy(history = it.history.copy(loading = false)) }
        }
    }

    // ---- updates ----

    private fun checkUpdate(info: Info) = launchSafe {
        val repo = info.otaRepo.ifBlank { BuildConfig.OTA_REPO }
        val rel = releases.latest(repo)
        _ui.update { it.copy(release = rel?.takeIf { r -> GitHubReleases.updateAvailable(info.fw, r) }) }
    }

    /** Wi-Fi OTA: the feeder downloads the release itself. BLE OTA (the phone streams it) is Phase 12. */
    fun startWifiUpdate() = launchSafe {
        transport?.command("ota_start", buildJsonObject { put("target", "both") })
        say("Update started; the feeder reboots when done")
    }

    /**
     * BLE OTA (Phase 12): the phone downloads firmware.bin from the GitHub release, checks size + SHA-256
     * against manifest.json, then streams it. Works with no Wi-Fi at the feeder; a dropped link resumes.
     */
    fun startBleUpdate() = launchSafe {
        val t = transport as? BleTransport ?: return@launchSafe say("Connect over Bluetooth to update this way")
        val rel = _ui.value.release ?: return@launchSafe
        val info = _ui.value.info ?: return@launchSafe
        fun set(o: OtaUi) {
            _ui.update { it.copy(ota = o) }
            if (o.phase.startsWith("send")) OtaService.progress.value = o.pct
        }
        try {
            OtaService.start(getApplication())
            set(OtaUi("download"))
            val dl = FirmwareDownloader(LanTransport.defaultClient)
            val manifest = releases.manifest(rel)
            dl.checkCompatible(manifest, info.fw, info.model)
            // Web UI first (no reboot needed), then firmware (the feeder reboots after it).
            val www = manifest.www
            if (www != null && compareSemver(info.www, manifest.version) < 0) {
                val page = dl.download(www)
                set(OtaUi("send-www"))
                BleOta(t.otaLink(), page, "www", manifest.version).run { done, total -> set(OtaUi("send-www", (done * 100L / total).toInt())) }
            }
            val image = dl.download(manifest.firmware)
            set(OtaUi("send"))
            BleOta(t.otaLink(), image).run { done, total -> set(OtaUi("send", (done * 100L / total).toInt())) }
            set(OtaUi("done", 100))
            say("Firmware sent; the feeder checks it and restarts")
        } catch (e: Exception) {
            set(OtaUi("failed", error = e.message ?: e.toString()))
        } finally {
            OtaService.stop()
        }
    }

    fun dismissOta() = _ui.update { it.copy(ota = null) }

    override fun onCleared() = disconnect()
}
