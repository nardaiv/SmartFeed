#include "ble_service.h"

#include <ArduinoJson.h>
#include <NimBLEDevice.h>
#include <time.h>

#include "core/json_codec.h"
#include "services/commands.h"
#include "services/gui.h"
#include "services/network.h"
#include "services/ota.h"
#include "services/power_manager.h"
#include "services/storage.h"
#include "services/timekeeper.h"

namespace ble {

// Base UUID 7a1e0000-5e3d-4c7a-9b1f-feed0000XXXX
#define UUID(x) "7a1e0000-5e3d-4c7a-9b1f-feed0000" x
static const char* SVC_FEEDER = UUID("0001");
static const char* CHR_STATUS = UUID("0002");
static const char* CHR_COMMAND = UUID("0003");
static const char* CHR_EVENT = UUID("0004");
static const char* CHR_CONFIG = UUID("0005");
static const char* CHR_WIFI = UUID("0006");
static const char* CHR_LOGS = UUID("0007");
static const char* CHR_TIME = UUID("0008");
static const char* SVC_OTA = UUID("0101");
static const char* CHR_OTA_CTRL = UUID("0102");
static const char* CHR_OTA_DATA = UUID("0103");

static NimBLEServer* s_server = nullptr;
static NimBLECharacteristic* s_status = nullptr;
static NimBLECharacteristic* s_event = nullptr;
static NimBLECharacteristic* s_wifi = nullptr;
static NimBLECharacteristic* s_otaCtrl = nullptr;
static bool s_started = false;
static uint32_t s_lastNotify = 0;
static volatile uint16_t s_mtu = 23;  // updated in onMTUChange; payload per notify = MTU - 3
static PowerMode s_mode = PowerMode::Normal;
static volatile uint32_t s_pairUntil = 0;  // millis(); a new phone may pair until then (plan.md §15 R1)
static constexpr uint32_t PAIR_WINDOW_MS = 2 * 60 * 1000;

static bool pairingOpen() {
  return s_mode == PowerMode::Setup || (s_pairUntil && static_cast<int32_t>(s_pairUntil - millis()) > 0);
}

void openPairing() {
  if (!s_started || s_mode == PowerMode::Setup) return;
  bool wasOpen = pairingOpen();
  s_pairUntil = millis() + PAIR_WINDOW_MS;
  if (s_pairUntil == 0) s_pairUntil = 1;
  if (!wasOpen) gui::message("Pairing open", "for 2 minutes", 2000);  // not on every screen-cycle press
}

// Chunked notify: [flags][payload...], flags bit0 = more chunks follow (protocol.md §4).
// notify() fails when the controller's buffers are full, so retry briefly instead of dropping.
static bool notifyRaw(NimBLECharacteristic* c, const uint8_t* data, size_t len) {
  for (int i = 0; i < 50; i++) {
    if (c->notify(data, len)) return true;
    vTaskDelay(pdMS_TO_TICKS(5));
  }
  return false;
}

static void notifyChunked(NimBLECharacteristic* c, const String& json) {
  if (!s_server || s_server->getConnectedCount() == 0) return;
  const size_t maxPayload = std::max<int>(1, s_mtu - 3 - 1);  // MTU 23: 19 B + flags = the 20 B ATT limit
  uint8_t buf[514];
  size_t off = 0;
  do {
    size_t n = std::min(maxPayload, json.length() - off);
    buf[0] = (off + n < json.length()) ? 1 : 0;
    memcpy(buf + 1, json.c_str() + off, n);
    if (!notifyRaw(c, buf, n + 1)) return;
    off += n;
  } while (off < json.length());
}

// Chunked writes are reassembled by core::Reassembler (lib/feeder_core, unit-tested natively).
struct Reassembler {
  core::Reassembler r;
  bool feed(const NimBLEAttValue& v, std::string& out) { return r.feed(v.data(), v.length(), out); }
};

class ServerCallbacks : public NimBLEServerCallbacks {
  // Bonded phones may always connect. A new phone only in SETUP mode or within 2 minutes of a short
  // button press, so pairing needs someone standing at the feeder (plan.md §15 R1).
  void onConnect(NimBLEServer* s, NimBLEConnInfo& info) override {
    if (!pairingOpen() && !NimBLEDevice::isBonded(info.getIdAddress())) {
      gui::message("New phone refused", "press button first", 2500);
      s->disconnect(info.getConnHandle());
      return;
    }
    app::update([](Status& s) { s.ble = LinkState::Up; });
  }
  void onDisconnect(NimBLEServer*, NimBLEConnInfo&, int) override {
    s_mtu = 23;
    app::update([](Status& s) { s.ble = LinkState::Connecting; });
    gui::passkey(0, false);
    NimBLEDevice::startAdvertising();
  }
  void onMTUChange(uint16_t mtu, NimBLEConnInfo&) override { s_mtu = mtu; }
  uint32_t onPassKeyDisplay() override {
    uint32_t key = esp_random() % 1000000;
    gui::passkey(key, true);  // shown on the OLED; user types it on the phone
    return key;
  }
  // "Just Works" pairing gives an encrypted link that is NOT authenticated: nobody typed the OLED passkey.
  // Drop it, and its bond, so only passkey-paired phones stay (plan.md §15 R1).
  void onAuthenticationComplete(NimBLEConnInfo& info) override {
    gui::passkey(0, false);
    if (!info.isEncrypted() || !info.isAuthenticated()) {
      NimBLEDevice::deleteBond(info.getIdAddress());
      NimBLEDevice::getServer()->disconnect(info.getConnHandle());
      return;
    }
    s_pairUntil = 0;  // one phone per button press
  }
};

class CommandCallbacks : public NimBLECharacteristicCallbacks {
  Reassembler rx;
  void onWrite(NimBLECharacteristic* c, NimBLEConnInfo&) override {
    std::string msg;
    if (!rx.feed(c->getValue(), msg)) return;
    JsonDocument cmd, ack;
    if (deserializeJson(cmd, msg)) return;
    commands::execute(cmd.as<JsonVariantConst>(), FeedSource::Ble, true, ack.to<JsonObject>());
    String out;
    serializeJson(ack, out);
    notifyChunked(s_event, out);
  }
};

// Config JSON is often > 512 bytes (the BLE attribute limit), so both directions are chunked:
//   write {"op":"get"}           -> config notified in chunks on this characteristic
//   write <chunked partial JSON> -> applied, then {"ok":true} or {"ok":false,"error":...} notified
static NimBLECharacteristic* s_config = nullptr;

class ConfigCallbacks : public NimBLECharacteristicCallbacks {
  Reassembler rx;
  void onWrite(NimBLECharacteristic* c, NimBLEConnInfo&) override {
    std::string msg;
    if (!rx.feed(c->getValue(), msg)) return;
    JsonDocument d;
    if (deserializeJson(d, msg)) return notifyChunked(s_config, R"({"ok":false,"error":"bad JSON"})");
    if (d["op"] == "get") {
      JsonDocument out;
      storage::configToJson(storage::config(), out.to<JsonObject>());
      String json;
      serializeJson(out, json);
      return notifyChunked(s_config, json);
    }
    storage::Config cfg = storage::config();
    String err;
    bool ok = storage::configFromJson(d.as<JsonVariantConst>(), cfg, err) && storage::saveConfig(cfg);
    notifyChunked(s_config, ok ? String(R"({"ok":true})") : String(R"({"ok":false,"error":")") + err + "\"}");
  }
};

class WifiCallbacks : public NimBLECharacteristicCallbacks {
  Reassembler rx;
  void onWrite(NimBLECharacteristic* c, NimBLEConnInfo&) override {
    std::string msg;
    if (!rx.feed(c->getValue(), msg)) return;
    JsonDocument d;
    if (deserializeJson(d, msg)) return;
    // Notifies {"state":"connecting"} then {"state":"ok","ip":...} (followed by a reboot) or {"state":"fail",...}
    bool started = network::provisionAsync(d["ssid"] | "", d["pass"] | "",
                                           [](const String& json) { notifyChunked(s_wifi, json); });
    if (!started) notifyChunked(s_wifi, R"({"state":"fail","error":"bad ssid/password or busy"})");
  }
};

class TimeCallbacks : public NimBLECharacteristicCallbacks {
  void onWrite(NimBLECharacteristic* c, NimBLEConnInfo&) override {
    NimBLEAttValue v = c->getValue();
    if (v.length() != 4) return;
    uint32_t epoch;
    memcpy(&epoch, v.data(), 4);
    timekeeper::setFromClient(epoch, "ble");
  }
};

// Logs: write {"from":<epoch>,"to":<epoch>} -> notifications [flags][N x 16-byte records],
// ending with a single [0x00] (empty, last). Streamed from a task so the NimBLE host isn't blocked.
static NimBLECharacteristic* s_logs = nullptr;
static volatile bool s_logsBusy = false;
struct LogRange { uint32_t from, to; };

static void logsTask(void* p) {
  LogRange r = *static_cast<LogRange*>(p);
  delete static_cast<LogRange*>(p);
  storage::LogReader reader(r.from, r.to);
  uint8_t buf[1 + 31 * sizeof(LogRecord)];
  size_t perChunk = std::max<size_t>(1, std::min<size_t>(31, (s_mtu - 3 - 1) / sizeof(LogRecord)));
  LogRecord rec;
  size_t n = 0;
  bool ok = true;
  while (ok && reader.next(rec)) {
    memcpy(buf + 1 + n * sizeof rec, &rec, sizeof rec);
    if (++n == perChunk) {
      buf[0] = 1;  // more follows (the empty terminator at least)
      ok = notifyRaw(s_logs, buf, 1 + n * sizeof rec);
      n = 0;
    }
  }
  if (ok && n) {
    buf[0] = 1;
    ok = notifyRaw(s_logs, buf, 1 + n * sizeof rec);
  }
  uint8_t end = 0;
  if (ok) notifyRaw(s_logs, &end, 1);
  s_logsBusy = false;
  vTaskDelete(nullptr);
}

class LogsCallbacks : public NimBLECharacteristicCallbacks {
  void onWrite(NimBLECharacteristic* c, NimBLEConnInfo&) override {
    JsonDocument d;
    if (deserializeJson(d, c->getValue().c_str()) || s_logsBusy) return;
    uint32_t from = d["from"] | 0u, to = d["to"] | static_cast<uint32_t>(time(nullptr) + 1);
    if (to <= from) return;
    s_logsBusy = true;
    if (xTaskCreatePinnedToCore(logsTask, "ble_logs", 4096, new LogRange{from, to}, 2, nullptr, 0) != pdPASS) {
      s_logsBusy = false;
    }
  }
};

// BLE OTA (Phase 12). The phone downloads firmware.bin from the GitHub Release, then:
//   ctrl {"op":"begin","size":N,"sha256":"..."} -> {"ok":true,"next_offset":X}
//        (X > 0 when resuming the same image after a dropped connection)
//   data [uint32 offset LE][bytes] (write without response), in 8 KB windows
//   ctrl notify {"ok":true,"next_offset":X} after every window; {"ok":false,"next_offset":X} on a gap,
//        so the phone rewinds to X
//   ctrl {"op":"end","sig":"<base64>"} -> SHA-256 + signature checked -> {"ok":true} -> reboot -> health check / rollback
static constexpr size_t OTA_WINDOW = 8192;

// Every reply names what it answers ("op"), so the app never mistakes a late window ack for the
// answer to "end" (devlog #36).
static void otaReply(const char* op, bool ok, const char* err = nullptr) {
  JsonDocument d;
  d["op"] = op;
  d["ok"] = ok;
  d["next_offset"] = ota::written();
  if (err) d["error"] = err;
  String out;
  serializeJson(d, out);
  notifyChunked(s_otaCtrl, out);
}

class OtaCtrlCallbacks : public NimBLECharacteristicCallbacks {
  void onWrite(NimBLECharacteristic* c, NimBLEConnInfo&) override {
    JsonDocument d;
    if (deserializeJson(d, c->getValue().c_str())) return;
    const char* op = d["op"] | "";
    if (!strcmp(op, "begin")) {
      size_t size = d["size"] | 0;
      const char* sha = d["sha256"] | "";
      if (size == 0 || strlen(sha) != 64) return otaReply("begin", false, "size and sha256 required");
      if (ota::matches(size, sha)) return otaReply("begin", true);  // resume
      if (ota::busy()) return otaReply("begin", false, "Wi-Fi OTA in progress");
      // "target":"www" streams the web UI file to LittleFS instead of firmware (Phase 12).
      ota::Target target = strcmp(d["target"] | "firmware", "www") ? ota::Target::Firmware : ota::Target::Www;
      bool ok = ota::writeBegin(size, sha, target, d["version"] | "");
      return otaReply("begin", ok, ok ? nullptr : "begin failed");
    }
    if (!strcmp(op, "end")) {
      bool ok = ota::writeEnd(d["sig"] | "");  // {"op":"end","sig":"<base64>"} (R5)
      otaReply("end", ok, ok ? nullptr : "verify failed");
      if (ok && ota::target() == ota::Target::Firmware) power::requestReboot();  // a new web file needs no reboot
      return;
    }
    if (!strcmp(op, "abort")) {
      ota::writeAbort();
      otaReply("abort", true);
    }
  }
};

class OtaDataCallbacks : public NimBLECharacteristicCallbacks {
  void onWrite(NimBLECharacteristic* c, NimBLEConnInfo&) override {
    NimBLEAttValue v = c->getValue();
    if (!ota::active() || v.length() <= 4) return;
    uint32_t offset;
    memcpy(&offset, v.data(), 4);
    size_t before = ota::written();
    if (offset != before) {
      // Duplicate (already have it) or gap (lost writes): tell the phone where to continue.
      if (offset > before) otaReply("gap", false, "gap");
      return;
    }
    if (!ota::write(v.data() + 4, v.length() - 4)) {
      ota::writeAbort();
      return otaReply("data", false, "flash write failed");
    }
    if (before / OTA_WINDOW != ota::written() / OTA_WINDOW) otaReply("window", true);  // window complete
  }
};

// Writes need an encrypted AND authenticated (passkey) link: R1/R2. Notifications carry no secrets.
static constexpr uint32_t WRITE_SECURE = NIMBLE_PROPERTY::WRITE_ENC | NIMBLE_PROPERTY::WRITE_AUTHEN;

void begin(PowerMode mode, const char* name) {
  s_mode = mode;
  NimBLEDevice::init(name);
  NimBLEDevice::setMTU(517);
  NimBLEDevice::setSecurityAuth(true /*bond*/, true /*MITM*/, true /*secure connections*/);
  NimBLEDevice::setSecurityIOCap(BLE_HS_IO_DISPLAY_ONLY);  // passkey shown on the OLED

  s_server = NimBLEDevice::createServer();
  s_server->setCallbacks(new ServerCallbacks());

  NimBLEService* feeder = s_server->createService(SVC_FEEDER);
  s_status = feeder->createCharacteristic(CHR_STATUS, NIMBLE_PROPERTY::READ | NIMBLE_PROPERTY::NOTIFY);
  feeder->createCharacteristic(CHR_COMMAND, NIMBLE_PROPERTY::WRITE | WRITE_SECURE)
      ->setCallbacks(new CommandCallbacks());
  s_event = feeder->createCharacteristic(CHR_EVENT, NIMBLE_PROPERTY::NOTIFY);
  s_config = feeder->createCharacteristic(CHR_CONFIG,
                                          NIMBLE_PROPERTY::WRITE | WRITE_SECURE | NIMBLE_PROPERTY::NOTIFY);
  s_config->setCallbacks(new ConfigCallbacks());
  s_wifi = feeder->createCharacteristic(CHR_WIFI,
                                        NIMBLE_PROPERTY::WRITE | WRITE_SECURE | NIMBLE_PROPERTY::NOTIFY);
  s_wifi->setCallbacks(new WifiCallbacks());
  s_logs = feeder->createCharacteristic(CHR_LOGS,
                                        NIMBLE_PROPERTY::WRITE | WRITE_SECURE | NIMBLE_PROPERTY::NOTIFY);
  s_logs->setCallbacks(new LogsCallbacks());
  feeder->createCharacteristic(CHR_TIME, NIMBLE_PROPERTY::WRITE | WRITE_SECURE)->setCallbacks(new TimeCallbacks());

  NimBLEService* otaSvc = s_server->createService(SVC_OTA);
  s_otaCtrl = otaSvc->createCharacteristic(CHR_OTA_CTRL,
                                           NIMBLE_PROPERTY::WRITE | WRITE_SECURE | NIMBLE_PROPERTY::NOTIFY);
  s_otaCtrl->setCallbacks(new OtaCtrlCallbacks());
  otaSvc->createCharacteristic(CHR_OTA_DATA, NIMBLE_PROPERTY::WRITE_NR | WRITE_SECURE)
      ->setCallbacks(new OtaDataCallbacks());

  NimBLEAdvertising* adv = NimBLEDevice::getAdvertising();
  // A 31-byte advert can't hold the flags, the 128-bit service UUID and "SmartFeed-XXXX" together: the UUID
  // goes in the advert (apps filter on it) and the name in the scan response. Without the scan response the
  // name took the space and addServiceUUID failed silently, so phones filtering on the UUID saw nothing.
  adv->enableScanResponse(true);
  adv->setName(name);
  if (!adv->addServiceUUID(SVC_FEEDER)) log_e("service UUID does not fit in the advert");
  // Slow adverts in NORMAL save power; fast in SETUP so the app finds it immediately (units of 0.625 ms).
  bool fast = mode == PowerMode::Setup || mode == PowerMode::Safe;
  adv->setMinInterval(fast ? 160 : 1600);   // 100 ms : 1 s
  adv->setMaxInterval(fast ? 320 : 3200);   // 200 ms : 2 s
  adv->start();

  app::addEventListener([](const AppEvent& e) {
    JsonDocument d;
    codec::event(d.to<JsonObject>(), e);
    String out;
    serializeJson(d, out);
    notifyChunked(s_event, out);
  });
  app::update([](Status& s) { s.ble = LinkState::Connecting; });
  s_started = true;
}

void loop() {
  if (!s_started || millis() - s_lastNotify < 1000) return;
  s_lastNotify = millis();
  if (s_server->getConnectedCount() == 0) return;
  JsonDocument d;
  codec::status(d.to<JsonObject>(), app::snapshot());
  String out;
  serializeJson(d, out);
  notifyChunked(s_status, out);
}

void stop() {
  if (!s_started) return;
  NimBLEDevice::deinit(true);
  s_started = false;
  app::update([](Status& s) { s.ble = LinkState::Off; });
}

}  // namespace ble
