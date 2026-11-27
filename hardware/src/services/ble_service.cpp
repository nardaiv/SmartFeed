#include "ble_service.h"

#include <ArduinoJson.h>
#include <NimBLEDevice.h>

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

// Chunked notify: [flags][payload...], flags bit0 = more chunks follow (protocol.md §4)
static void notifyChunked(NimBLECharacteristic* c, const String& json) {
  if (!s_server || s_server->getConnectedCount() == 0) return;
  const size_t maxPayload = 180;  // conservative; raise after MTU negotiation
  size_t off = 0;
  do {
    size_t n = std::min(maxPayload, json.length() - off);
    uint8_t buf[maxPayload + 1];
    buf[0] = (off + n < json.length()) ? 1 : 0;
    memcpy(buf + 1, json.c_str() + off, n);
    c->setValue(buf, n + 1);
    c->notify();
    off += n;
  } while (off < json.length());
}

class ServerCallbacks : public NimBLEServerCallbacks {
  void onConnect(NimBLEServer*, NimBLEConnInfo&) override {
    app::update([](Status& s) { s.ble = LinkState::Up; });
  }
  void onDisconnect(NimBLEServer*, NimBLEConnInfo&, int) override {
    app::update([](Status& s) { s.ble = LinkState::Connecting; });
    gui::passkey(0, false);
    NimBLEDevice::startAdvertising();
  }
  uint32_t onPassKeyDisplay() override {
    uint32_t key = esp_random() % 1000000;
    gui::passkey(key, true);  // shown on the OLED; user types it on the phone
    return key;
  }
  void onAuthenticationComplete(NimBLEConnInfo& info) override {
    gui::passkey(0, false);
    if (!info.isEncrypted()) NimBLEDevice::getServer()->disconnect(info.getConnHandle());
  }
};

class CommandCallbacks : public NimBLECharacteristicCallbacks {
  void onWrite(NimBLECharacteristic* c, NimBLEConnInfo&) override {
    JsonDocument cmd, ack;
    if (deserializeJson(cmd, c->getValue().c_str())) return;
    commands::execute(cmd.as<JsonVariantConst>(), FeedSource::Ble, true, ack.to<JsonObject>());
    String out;
    serializeJson(ack, out);
    notifyChunked(s_event, out);
  }
};

class ConfigCallbacks : public NimBLECharacteristicCallbacks {
  void onRead(NimBLECharacteristic* c, NimBLEConnInfo&) override {
    JsonDocument d;
    storage::configToJson(storage::config(), d.to<JsonObject>());
    String out;
    serializeJson(d, out);
    c->setValue(out);  // TODO(Phase 9): chunk configs larger than MTU via long reads
  }
  void onWrite(NimBLECharacteristic* c, NimBLEConnInfo&) override {
    JsonDocument d;
    if (deserializeJson(d, c->getValue().c_str())) return;
    storage::Config cfg = storage::config();
    String err;
    if (storage::configFromJson(d.as<JsonVariantConst>(), cfg, err)) storage::saveConfig(cfg);
  }
};

class WifiCallbacks : public NimBLECharacteristicCallbacks {
  void onWrite(NimBLECharacteristic* c, NimBLEConnInfo&) override {
    JsonDocument d;
    if (deserializeJson(d, c->getValue().c_str())) return;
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

class OtaCtrlCallbacks : public NimBLECharacteristicCallbacks {
  void onWrite(NimBLECharacteristic* c, NimBLEConnInfo&) override {
    JsonDocument d;
    if (deserializeJson(d, c->getValue().c_str())) return;
    const char* op = d["op"] | "";
    bool ok = false;
    if (!strcmp(op, "begin")) ok = ota::writeBegin(d["size"] | 0, d["sha256"] | "");
    else if (!strcmp(op, "end")) ok = ota::writeEnd();
    else if (!strcmp(op, "abort")) { ota::writeAbort(); ok = true; }
    String out = ok ? R"({"ok":true})" : R"({"ok":false})";
    notifyChunked(s_otaCtrl, out);
    if (ok && !strcmp(op, "end")) power::requestReboot();
  }
};

class OtaDataCallbacks : public NimBLECharacteristicCallbacks {
  void onWrite(NimBLECharacteristic* c, NimBLEConnInfo&) override {
    // Format: [uint32 offset][bytes]. TODO(Phase 12): check offset, ack every 8 KB window with next_offset.
    NimBLEAttValue v = c->getValue();
    if (v.length() <= 4) return;
    ota::write(v.data() + 4, v.length() - 4);
  }
};

void begin(PowerMode mode, const char* name) {
  NimBLEDevice::init(name);
  NimBLEDevice::setMTU(517);
  NimBLEDevice::setSecurityAuth(true /*bond*/, true /*MITM*/, true /*secure connections*/);
  NimBLEDevice::setSecurityIOCap(BLE_HS_IO_DISPLAY_ONLY);  // passkey shown on the OLED

  s_server = NimBLEDevice::createServer();
  s_server->setCallbacks(new ServerCallbacks());

  NimBLEService* feeder = s_server->createService(SVC_FEEDER);
  s_status = feeder->createCharacteristic(CHR_STATUS, NIMBLE_PROPERTY::READ | NIMBLE_PROPERTY::NOTIFY);
  feeder->createCharacteristic(CHR_COMMAND, NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_ENC)
      ->setCallbacks(new CommandCallbacks());
  s_event = feeder->createCharacteristic(CHR_EVENT, NIMBLE_PROPERTY::NOTIFY);
  feeder->createCharacteristic(CHR_CONFIG, NIMBLE_PROPERTY::READ | NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_ENC)
      ->setCallbacks(new ConfigCallbacks());
  s_wifi = feeder->createCharacteristic(CHR_WIFI,
                                        NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_ENC | NIMBLE_PROPERTY::NOTIFY);
  s_wifi->setCallbacks(new WifiCallbacks());
  feeder->createCharacteristic(CHR_LOGS, NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::NOTIFY);  // TODO(Phase 9)
  feeder->createCharacteristic(CHR_TIME, NIMBLE_PROPERTY::WRITE)->setCallbacks(new TimeCallbacks());

  NimBLEService* otaSvc = s_server->createService(SVC_OTA);
  s_otaCtrl = otaSvc->createCharacteristic(CHR_OTA_CTRL,
                                           NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_ENC | NIMBLE_PROPERTY::NOTIFY);
  s_otaCtrl->setCallbacks(new OtaCtrlCallbacks());
  otaSvc->createCharacteristic(CHR_OTA_DATA, NIMBLE_PROPERTY::WRITE_NR | NIMBLE_PROPERTY::WRITE_ENC)
      ->setCallbacks(new OtaDataCallbacks());

  NimBLEAdvertising* adv = NimBLEDevice::getAdvertising();
  adv->setName(name);
  adv->addServiceUUID(SVC_FEEDER);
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
