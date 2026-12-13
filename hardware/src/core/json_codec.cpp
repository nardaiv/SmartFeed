#include "json_codec.h"

#include <WiFi.h>
#include <esp_timer.h>
#include <time.h>

#include "app_config.h"
#include "services/local_auth.h"
#include "services/storage.h"

namespace codec {

// Text taken from a Status or Config must be copied into the document (hence String(...)): ArduinoJson only keeps a
// pointer to a `const char[N]`, and those structs are usually temporaries that are gone before it is serialized.

static String deviceId() {
  uint8_t mac[6];
  WiFi.macAddress(mac);
  char id[16];
  snprintf(id, sizeof id, "pf-%02x%02x%02x", mac[3], mac[4], mac[5]);
  return String(id);
}

void info(JsonObject o) {
  Status s = app::snapshot();
  storage::Config c = storage::config();
  o["proto"] = cfg::PROTO_VERSION;
  o["device_id"] = deviceId();
  o["model"] = cfg::MODEL;
  o["fw"] = FW_VERSION;
  o["www"] = storage::wwwVersion();
  o["mode"] = app::toString(s.mode);
  o["time_synced"] = s.timeSynced;
  JsonObject cloud = o["cloud"].to<JsonObject>();
  cloud["enabled"] = c.cloudEnabled;
  cloud["url"] = String(c.cloudUrl);
  o["ota_repo"] = String(c.otaRepo);
  o["pin_set"] = localauth::pinSet();
  if (WiFi.status() == WL_CONNECTED) o["wifi_ssid"] = WiFi.SSID();  // home network the feeder is on
}

void status(JsonObject o, const Status& s) {
  o["ts"] = static_cast<uint32_t>(time(nullptr));
  o["bowl_g"] = serialized(String(s.bowlG, 1));
  o["hopper_pct"] = s.hopperPct;
  o["hopper_mm"] = s.hopperMm;
  o["battery"] = s.batteryPresent;
  o["vbat_mv"] = s.batteryPresent ? s.vbatMv : 0;
  o["feed_target_g"] = serialized(String(s.feedTargetG, 1));
  o["feed_dispensed_g"] = serialized(String(s.feedDispensedG, 1));
  o["mode"] = app::toString(s.mode);
  o["time_synced"] = s.timeSynced;
  o["feeder"] = app::toString(s.feeder);
  if (s.nextFeedTs) {
    JsonObject nf = o["next_feed"].to<JsonObject>();
    nf["slot"] = s.nextFeedSlot;
    nf["ts"] = s.nextFeedTs;
    nf["grams"] = s.nextFeedG;
  }
  o["wifi"] = app::toString(s.wifi);
  o["rssi"] = s.rssi;
  o["ble"] = app::toString(s.ble);
  o["cloud"] = app::toString(s.cloud);
  o["ip"] = String(s.ip);
  o["uptime_s"] = static_cast<uint32_t>(esp_timer_get_time() / 1000000);
}

void event(JsonObject o, const AppEvent& e) {
  o["ts"] = e.ts;
  o["type"] = app::toString(e.type);
  o["source"] = app::toString(e.source);
  JsonObject d = o["data"].to<JsonObject>();
  switch (e.type) {
    case EventType::FeedStart:
      d["target_g"] = e.a;
      break;
    case EventType::FeedDone:
      d["target_g"] = e.a;
      d["dispensed_g"] = e.b;
      d["duration_ms"] = e.code;
      break;
    case EventType::FeedFault: {
      static const char* reasons[] = {"jam", "no_food", "timeout"};
      d["reason"] = reasons[constrain(e.code, 0, 2)];
      d["dispensed_g"] = e.b;
      break;
    }
    case EventType::LowFood:
      d["hopper_pct"] = e.a;
      break;
    case EventType::BatteryLow:
      d["vbat_mv"] = e.a;
      break;
    case EventType::ModeChanged:
      d["mode"] = app::toString(static_cast<PowerMode>(e.code));
      break;
    case EventType::Reset:
      d["reason_code"] = e.code;
      break;
    default:
      if (e.a) d["a"] = e.a;
      if (e.b) d["b"] = e.b;
      if (e.code) d["code"] = e.code;
  }
}

String frame(const char* type, const std::function<void(JsonObject)>& fill) {
  JsonDocument doc;
  doc["t"] = type;
  fill(doc["d"].to<JsonObject>());
  String out;
  serializeJson(doc, out);
  return out;
}

}  // namespace codec
