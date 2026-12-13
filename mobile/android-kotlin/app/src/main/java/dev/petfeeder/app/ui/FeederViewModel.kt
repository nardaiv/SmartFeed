package dev.petfeeder.app.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlinx.coroutines.withTimeoutOrNull
import dev.petfeeder.app.discovery.LocalNameDns
import kotlinx.serialization.json.JsonObject
import dev.petfeeder.app.model.WifiNetwork
import android.app.Application
import android.bluetooth.BluetoothDevice
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.petfeeder.app.BuildConfig
import dev.petfeeder.app.ble.GattClient
import dev.petfeeder.app.cloud.CloudClient
import dev.petfeeder.app.cloud.CloudDevice
import dev.petfeeder.app.cloud.GoogleSignIn
import dev.petfeeder.app.ota.BleOta
import dev.petfeeder.app.ota.OtaService
import dev.petfeeder.app.push.Fcm
import dev.petfeeder.app.transport.CloudTransport
import dev.petfeeder.app.update.FirmwareDownloader
import java.security.SecureRandom
import dev.petfeeder.app.core.Analytics
import dev.petfeeder.app.core.PeriodStats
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

data class HistoryState(
    val loading: Boolean = false,
    val rangeDays: Int = 7,
    val stats: PeriodStats? = null,
    val mealHours: List<Int> = List(24) { 0 },
    val mealCount: Int = 0,
    val days: List<DaySummary> = emptyList(),
    val meals: List<Meal> = emptyList(),
    val daysUntilEmpty: Double? = null,
    val appetite: Appetite? = null,
    val approximate: Boolean = false,  // some records were stamped while the clock was unsynced
)

enum class OtaVia { WIFI, BLE, FILE }

/**
 * Progress of one firmware update, shown full screen (UpdateUi.kt). Phases: "start", "www", "download", "write"
 * (feeder over Wi-Fi), "fetch", "send-www", "send" (phone over Bluetooth), "upload" (file), "restart", "done".
 */
data class OtaUi(
    val via: OtaVia,
    val phase: String,
    val from: String,
    val to: String? = null,
    val pct: Int? = null,
    val error: String? = null,
) {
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
    /** BLE link dropped; the app is trying to get it back (plan.md §15 R7). */
    val reconnecting: Boolean = false,
    val transportKind: Transport.Kind? = null,
    val info: Info? = null,
    val status: Status? = null,
    /** SystemClock.elapsedRealtime() when [status] last arrived, for the "Live / updated Ns ago" label. */
    val statusAt: Long = 0,
    val config: Config? = null,
    val events: List<FeederEvent> = emptyList(),
    val history: HistoryState = HistoryState(),
    val needPin: Boolean = false,
    /** The latest release, when it is newer than the feeder's firmware. */
    val release: GhRelease? = null,
    val latest: GhRelease? = null,
    val checking: Boolean = false,
    val checkError: String? = null,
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
    private var bleWatchJob: Job? = null
    private var otaJob: Job? = null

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

    fun connectLan(baseUrl: String) = connect {
        val url = baseUrl.toHttpUrlOrNull() ?: throw IllegalArgumentException("Enter an address like http://smartfeed.local")
        // A feeder picked from the search list comes as an IP; keep its name instead when that points to it.
        val best = withContext(Dispatchers.IO) { LocalNameDns.shared.preferName(url) }.toString().trimEnd('/')
        LanTransport(best, prefs.token()).also { it.info(); prefs.setLan(best); rememberAddress(it, best) }
    }

    /** Saves where a `.local` feeder is right now, as a fallback for when the name lookup fails. */
    private suspend fun rememberAddress(lan: LanTransport, baseUrl: String) {
        val url = baseUrl.toHttpUrlOrNull() ?: return
        runCatching { LocalNameDns.shared.remember(url, lan.status().ip, lan.info().deviceId) }
    }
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
                if (t is BleTransport) watchBle(t)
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
        finishLogin(c, c.login(email.trim(), password, signup))
    }

    /**
     * Google sign-in. The app only offers it when this build has a Google *Web* client ID, and only against a server
     * that reports the same ID (a server from another Google project would reject our tokens). [getIdToken] shows the
     * Google sheet; it throws [GoogleSignIn.Cancelled] when the user backs out.
     */
    fun cloudGoogleLogin(url: String, getIdToken: suspend (webClientId: String) -> String) = cloudSafe {
        val appId = BuildConfig.GOOGLE_WEB_CLIENT_ID
        if (appId.isBlank()) return@cloudSafe say("Google sign-in isn't set up in this copy of the app. Use email and password.")
        val c = CloudClient(LanTransport.defaultClient, url.trim())
        val serverId = c.publicConfig().googleClientId
        if (serverId.isBlank()) return@cloudSafe say("This server doesn't offer Google sign-in. Use email and password.")
        if (serverId != appId) return@cloudSafe say("This server uses a different Google project than the app, so use email and password.")
        val idToken = try { getIdToken(appId) } catch (_: GoogleSignIn.Cancelled) { return@cloudSafe }
        finishLogin(c, c.googleLogin(idToken))
    }

    private suspend fun finishLogin(c: CloudClient, token: String) {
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
        val topic = prefs.ntfyTopic() ?: ("smartfeed-" + ByteArray(9).also { SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it) }).also { prefs.setNtfyTopic(it) }
        c.addPushTarget("ntfy", topic)
        _cloud.update { it.copy(ntfyTopic = topic) }
    }

    private fun startLive(t: Transport) {
        liveJob?.cancel()
        liveJob = viewModelScope.launch {
            t.live().collect { live ->
                when (live) {
                    is Live.StatusUpdate -> _ui.update { it.copy(status = live.status, statusAt = SystemClock.elapsedRealtime()) }
                    is Live.Event -> {
                        if (live.event.type == "ota_failed") {
                            failUpdate("The feeder couldn't download or verify the update. It keeps its current firmware.")
                        }
                        _ui.update { it.copy(events = (listOf(live.event) + it.events).take(50)) }
                        // Instant local notifications while connected (BLE or LAN), no server involved.
                        Notifications.forEvent(live.event)?.let { (ch, text) ->
                            Notifications.show(getApplication(), live.event.ts.toInt(), ch, text)
                        }
                    }
                    is Live.Ota -> onFeederProgress(live.phase, live.pct)
                }
            }
        }
    }

    /**
     * When the BLE link drops, reconnect after 1, 2, 4, 8, 15, 15, 15 s (about a minute in all), then give up
     * with "out of range". Without this the UI stayed "connected" while every action failed (R7).
     */
    private fun watchBle(t: BleTransport) {
        bleWatchJob?.cancel()
        bleWatchJob = viewModelScope.launch {
            t.gatt.connected.first { !it }
            val device = t.gatt.device
            liveJob?.cancel()
            t.close()
            if (transport === t) transport = null
            _ui.update { it.copy(reconnecting = true) }
            for (wait in listOf(1L, 2, 4, 8, 15, 15, 15)) {
                delay(wait * 1000)
                val fresh = runCatching { BleTransport.open(GattClient(getApplication(), device)) }.getOrNull() ?: continue
                transport = fresh
                _ui.update { it.copy(reconnecting = false, message = "Reconnected") }
                startLive(fresh)
                refresh()
                watchBle(fresh)
                return@launch
            }
            bleWatchJob = null
            disconnect()
            say("Feeder out of range. Move closer and connect again.")
        }
    }

    fun disconnect() {
        otaJob?.cancel()
        otaJob = null
        bleWatchJob?.cancel()
        bleWatchJob = null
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
        _ui.update { it.copy(status = status, statusAt = SystemClock.elapsedRealtime(), config = config, events = events.ifEmpty { it.events }) }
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

    /** Moves the gate without feeding ("open" closes itself after 3 s, "close", "sweep"). The feeder refuses while busy. */
    fun servoTest(action: String) = launchSafe {
        transport?.command("servo_test", buildJsonObject { put("action", action) })
        say(when (action) { "open" -> "Gate opening for 3 s"; "close" -> "Gate closing"; else -> "Sweeping the gate" })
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

    // ---- feeder settings page (DeviceSettingsScreen) ----

    /** Networks the feeder can see. Throws (the screen shows the message). */
    suspend fun scanWifi(): List<WifiNetwork> = (transport ?: error("not connected")).scanWifi()

    /** One partial set_config with every edited section, then re-read so the page shows what the feeder kept. */
    fun saveDeviceSettings(partial: JsonObject) = launchSafe {
        val t = transport ?: return@launchSafe
        t.setConfig(partial)
        _ui.update { it.copy(config = t.getConfig()) }
        say("Feeder settings saved")
    }

    /** Put a known weight on the empty bowl's scale, then call this (firmware `calibrate{known_g}`). */
    fun calibrate(knownG: Double) = launchSafe {
        transport?.command("calibrate", buildJsonObject { put("known_g", knownG) })
        _ui.update { it.copy(config = transport?.getConfig() ?: it.config) }
        say("Scale calibrated with $knownG g")
    }

    /** Sets, changes or ("") removes the LAN PIN: over the home network or over Bluetooth, never from the cloud. */
    fun setPin(pin: String) = launchSafe {
        when (val t = transport) {
            is LanTransport -> { t.setPin(pin); prefs.setToken(t.token) }
            is BleTransport -> t.command("set_pin", buildJsonObject { put("pin", pin) })
            is DemoTransport -> {}
            else -> return@launchSafe say("The PIN can only be changed at home (Wi-Fi or Bluetooth)")
        }
        refreshInfo()
        say(if (pin.isEmpty()) "PIN removed: anyone on your Wi-Fi can control the feeder" else "PIN set")
    }

    fun refreshInfo() = launchSafe {
        val t = transport ?: return@launchSafe
        _ui.update { it.copy(info = t.info()) }
    }

    fun reboot() = launchSafe {
        transport?.command("reboot")
        say("The feeder is restarting")
    }

    fun switchToEco() = launchSafe {
        transport?.command("set_mode", buildJsonObject { put("mode", "eco") })
        say("ECO on: Wi-Fi and Bluetooth turn off. Press the feeder's button for 3 s to come back.")
    }

    fun factoryReset() = launchSafe {
        transport?.command("factory_reset", buildJsonObject { put("confirm", true) })
        disconnect()
        say("Factory reset: the feeder restarts in setup mode")
    }

    /** Optional LAN PIN, sent over Bluetooth before Wi-Fi provisioning (plan.md §15 R6). Throws with the feeder's reason. */
    suspend fun setPinOverBle(pin: String) {
        val t = transport ?: error("not connected")
        val ack = t.command("set_pin", buildJsonObject { put("pin", pin) })
        if (ack["ok"]?.jsonPrimitive?.booleanOrNull == false) error(ack["error"]?.jsonPrimitive?.contentOrNull ?: "PIN refused")
    }

    fun loadHistory(days: Int = 7) = launchSafe {
        val t = transport ?: return@launchSafe
        _ui.update { it.copy(history = it.history.copy(loading = true, rangeDays = days)) }
        try {
            val to = System.currentTimeMillis() / 1000 + 1
            val records = t.logs(to - days * 86400L, to)  // one request for the whole range
            val events = _ui.value.events
            val summaries = Analytics.dailySummaries(records, events)
            val emptyMm = _ui.value.config?.hopper?.emptyMm ?: 250
            val allMeals = Analytics.detectMeals(records)
            _ui.update {
                it.copy(history = HistoryState(
                    rangeDays = days,
                    days = summaries,
                    stats = Analytics.periodStats(summaries),
                    mealHours = Analytics.mealHours(allMeals),
                    mealCount = allMeals.size,
                    meals = allMeals.takeLast(20).reversed(),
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

    fun checkForUpdates() {
        _ui.value.info?.let { checkUpdate(it, force = true) }
    }

    private fun checkUpdate(info: Info, force: Boolean = false) = viewModelScope.launch {
        val repo = info.otaRepo.ifBlank { BuildConfig.OTA_REPO }
        _ui.update { it.copy(checking = true, checkError = null) }
        try {
            val rel = releases.latest(repo, force)
            _ui.update {
                it.copy(latest = rel, release = rel?.takeIf { r -> GitHubReleases.updateAvailable(info.fw, r) })
            }
        } catch (e: Exception) {
            _ui.update { it.copy(checkError = e.message ?: e.toString()) }
        } finally {
            _ui.update { it.copy(checking = false) }
        }
    }

    private fun setOta(change: (OtaUi) -> OtaUi) = _ui.update { s -> s.copy(ota = s.ota?.let(change)) }

    private fun failUpdate(reason: String) {
        if (_ui.value.ota?.running != true) return
        otaJob?.cancel()
        setOta { it.copy(error = reason) }
    }

    /** "ota" frames from the feeder (also when the update was started from the web page). */
    private fun onFeederProgress(phase: String, pct: Int?) {
        if (phase !in setOf("www", "download", "write", "reboot")) return
        val shown = if (phase == "reboot") "restart" else phase
        val current = _ui.value.ota
        if (current == null) {
            val from = _ui.value.info?.fw ?: return
            _ui.update { it.copy(ota = OtaUi(OtaVia.WIFI, shown, from, it.release?.version, pct)) }
            awaitRestart()
        } else if (current.running && current.via == OtaVia.WIFI) {
            setOta { it.copy(phase = shown, pct = pct.takeIf { phase == "write" }) }
        }
    }

    /** Asks the feeder for its version until the new firmware answers. */
    private fun awaitRestart() {
        otaJob?.cancel()
        otaJob = viewModelScope.launch {
            val start = SystemClock.elapsedRealtime()
            var restartingSince: Long? = null
            while (true) {
                delay(2000)
                val ota = _ui.value.ota?.takeIf { it.running } ?: return@launch
                val now = SystemClock.elapsedRealtime()
                if (ota.phase == "restart" && restartingSince == null) restartingSince = now
                val info = withTimeoutOrNull(5000) { runCatching { transport?.info() }.getOrNull() }
                val waited = restartingSince?.let { now - it } ?: 0
                val updated = info != null && info.fw != ota.from
                // A file from the user's phone may carry the same version number as the running firmware.
                val sameVersionFile = info != null && ota.via == OtaVia.FILE && waited > 20_000
                if (info != null && (updated || sameVersionFile)) {
                    _ui.update { it.copy(info = info, release = null, ota = it.ota?.copy(phase = "done", to = info.fw)) }
                    checkUpdate(info)
                    refresh()
                    return@launch
                }
                if (info != null && waited > 40_000) return@launch failUpdate("The feeder is still on ${info.fw}. It kept its old firmware.")
                if (now - start > 6 * 60_000) return@launch failUpdate("The feeder didn't come back. Check its power and Wi-Fi, then reconnect.")
            }
        }
    }

    /** Wi-Fi OTA: the feeder downloads the release itself. */
    fun startWifiUpdate() = launchSafe {
        val t = transport ?: return@launchSafe
        val from = _ui.value.info?.fw ?: return@launchSafe
        _ui.update { it.copy(ota = OtaUi(OtaVia.WIFI, "start", from, it.release?.version)) }
        try {
            t.command("ota_start", buildJsonObject { put("target", "both") })
        } catch (e: AuthRequiredException) {
            dismissOta()   // the PIN dialog comes first; the user presses Install again
            throw e
        } catch (e: Exception) {
            failUpdate(e.message ?: e.toString())
            return@launchSafe
        }
        awaitRestart()
    }

    /**
     * BLE OTA (Phase 12): the phone downloads firmware.bin from the GitHub release, checks size + SHA-256
     * against manifest.json, then streams it. Works with no Wi-Fi at the feeder; a dropped link resumes.
     */
    fun startBleUpdate() = launchSafe {
        val t = transport as? BleTransport ?: return@launchSafe say("Connect over Bluetooth to update this way")
        val rel = _ui.value.release ?: return@launchSafe
        val info = _ui.value.info ?: return@launchSafe
        _ui.update { it.copy(ota = OtaUi(OtaVia.BLE, "fetch", info.fw, rel.version)) }
        fun set(phase: String, pct: Int? = null) {
            setOta { it.copy(phase = phase, pct = pct) }
            if (phase.startsWith("send")) OtaService.progress.value = pct ?: 0
        }
        try {
            OtaService.start(getApplication())
            val dl = FirmwareDownloader(LanTransport.defaultClient)
            val manifest = releases.manifest(rel)
            dl.checkCompatible(manifest, info.fw, info.model)
            // Web UI first (no reboot needed), then firmware (the feeder reboots after it).
            val www = manifest.www
            if (www != null && compareSemver(info.www, manifest.version) < 0) {
                val page = dl.download(www)
                set("send-www", 0)
                BleOta(t.otaLink(), page, "www", manifest.version, www.sig).run { done, total -> set("send-www", (done * 100L / total).toInt()) }
            }
            val image = dl.download(manifest.firmware)
            set("send", 0)
            BleOta(t.otaLink(), image, sig = manifest.firmware.sig).run { done, total -> set("send", (done * 100L / total).toInt()) }
            set("restart")
            awaitRestart()
        } catch (e: Exception) {
            setOta { it.copy(error = e.message ?: e.toString()) }
        } finally {
            OtaService.stop()
        }
    }

    /** Manual upload (LAN only): firmware.bin and firmware.bin.sig picked from the phone's storage. */
    fun uploadFirmware(image: Uri, signature: Uri) = launchSafe {
        val lan = transport as? LanTransport ?: return@launchSafe say("Connect over Wi-Fi to upload a file")
        val from = _ui.value.info?.fw ?: return@launchSafe
        _ui.update { it.copy(ota = OtaUi(OtaVia.FILE, "upload", from)) }
        try {
            val (bytes, sig) = withContext(Dispatchers.IO) {
                val resolver = getApplication<Application>().contentResolver
                fun read(uri: Uri, max: Int): ByteArray = resolver.openInputStream(uri)?.use { input ->
                    val data = input.readNBytesCompat(max + 1)
                    require(data.size <= max) { "That file is too large. Pick firmware.bin and firmware.bin.sig." }
                    data
                } ?: throw IllegalArgumentException("Couldn't open the file")
                read(image, 4 * 1024 * 1024) to read(signature, 1024).decodeToString().trim()
            }
            lan.uploadFirmware(bytes, sig)
        } catch (e: AuthRequiredException) {
            dismissOta()
            throw e
        } catch (e: Exception) {
            setOta { it.copy(error = e.message ?: e.toString()) }
            return@launchSafe
        }
        setOta { it.copy(phase = "restart") }
        awaitRestart()
    }

    fun dismissOta() = _ui.update { it.copy(ota = null) }

    override fun onCleared() = disconnect()
}

/** InputStream.readNBytes needs API 33. */
private fun InputStream.readNBytesCompat(max: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    while (out.size() < max) {
        val n = read(buf, 0, minOf(buf.size, max - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}
