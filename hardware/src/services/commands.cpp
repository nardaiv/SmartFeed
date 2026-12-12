#include "commands.h"

#include <algorithm>
#include <vector>

#include "core/json_codec.h"

#include "drivers/buzzer.h"
#include "drivers/scale.h"
#include "services/cloud_link.h"
#include "services/feeder.h"
#include "services/local_auth.h"
#include "services/network.h"
#include "services/ota.h"
#include "services/power_manager.h"
#include "services/storage.h"
#include "services/timekeeper.h"

namespace commands {

static void fail(JsonObject ack, const char* err) {
  ack["ok"] = false;
  ack["error"] = err;
}

void execute(JsonVariantConst cmd, FeedSource src, bool local, JsonObject ack) {
  ack["id"] = cmd["id"] | "";
  ack["ok"] = true;
  const char* name = cmd["cmd"] | "";
  JsonVariantConst args = cmd["args"];

  if (!strcmp(name, "feed")) {
    float grams = args["grams"] | 0.0f;
    if (grams < 0 || grams > 200) return fail(ack, "grams out of range");
    if (!app::requestFeed(grams, src)) return fail(ack, "busy");
  } else if (!strcmp(name, "tare")) {
    scale::tare();
    storage::Config c = storage::config();
    c.scaleOffset = scale::offset();
    storage::saveConfig(c);
  } else if (!strcmp(name, "calibrate")) {
    float known = args["known_g"] | 0.0f;
    if (known <= 0) return fail(ack, "known_g required");
    storage::Config c = storage::config();
    c.scaleFactor = scale::calibrate(known);
    storage::saveConfig(c);
    ack["factor"] = c.scaleFactor;
  } else if (!strcmp(name, "set_time")) {
    uint32_t epoch = args["epoch"] | 0u;
    if (!timekeeper::setFromClient(epoch, app::toString(src))) return fail(ack, "bad epoch");
  } else if (!strcmp(name, "wifi_scan")) {
    // Same async scan as GET /api/wifi/scan, for the app over Bluetooth: {scanning:true} until the results
    // are in (poll again), then {networks:[{ssid,rssi,secure}]}, strongest first, at most 15 (fits a BLE ack).
    if (src == FeedSource::Cloud) return fail(ack, "Wi-Fi can only be changed locally");
    String nets = network::scanJson();
    if (nets.isEmpty()) {
      ack["scanning"] = true;
    } else {
      JsonDocument doc;
      deserializeJson(doc, nets);
      JsonArray in = doc.as<JsonArray>();
      std::vector<JsonObject> v;
      for (JsonObject o : in) v.push_back(o);
      std::sort(v.begin(), v.end(), [](JsonObject a, JsonObject b) { return (a["rssi"] | -127) > (b["rssi"] | -127); });
      JsonArray out = ack["networks"].to<JsonArray>();
      for (size_t i = 0; i < v.size() && i < 15; i++) {
        if (!strlen(v[i]["ssid"] | "")) continue;  // hidden networks
        out.add(v[i]);
      }
    }
  } else if (!strcmp(name, "set_pin")) {
    // LAN PIN from the app's Bluetooth setup (plan.md §15 R6). Only over BLE, whose writes already need
    // a passkey-paired link (R1); the LAN has POST /api/auth/pin and the cloud may not change it.
    if (src != FeedSource::Ble) return fail(ack, "set the PIN over Bluetooth or the local web page");
    if (!localauth::setPin(args["pin"] | "")) return fail(ack, "PIN must be 4-8 digits");
  } else if (!strcmp(name, "set_mode")) {
    const char* m = args["mode"] | "";
    if (!strcmp(m, "eco")) {
      if (power::updateOnProbation()) return fail(ack, "just updated, try again in a minute");
      power::requestMode(PowerMode::Eco);
    }
    else if (!strcmp(m, "normal")) return fail(ack, "already normal");  // ECO -> NORMAL is button-only
    else return fail(ack, "unknown mode");
  } else if (!strcmp(name, "ota_check")) {
    if (!ota::checkAsync()) return fail(ack, "busy");
  } else if (!strcmp(name, "ota_start")) {
    const char* target = args["target"] | "both";
    bool fw = strcmp(target, "www") != 0;
    bool www = strcmp(target, "firmware") != 0;
    if (!ota::startAsync(fw, www)) return fail(ack, "busy or no update");
  } else if (!strcmp(name, "get_info")) {
    // BLE has no /api/info: the app asks with this command and reads ack.info.
    codec::info(ack["info"].to<JsonObject>());
  } else if (!strcmp(name, "get_config")) {
    storage::configToJson(storage::config(), ack["config"].to<JsonObject>());
  } else if (!strcmp(name, "set_config")) {
    // Used by the cloud relay (the config lives on the feeder, not on the server).
    storage::Config c = storage::config();
    String err;
    if (!storage::configFromJson(args, c, err)) return fail(ack, err.c_str());
    if (!storage::saveConfig(c)) return fail(ack, "save failed");
  } else if (!strcmp(name, "cloud_claim")) {
    // Pairing must be started locally (LAN/BLE). HTTPS would block the web server, so run it in a task;
    // the result arrives as a config_changed event + cloud link state in the status.
    if (!local) return fail(ack, "local only");
    struct ClaimArgs { String url, code; };
    auto* a = new ClaimArgs{args["url"] | "", args["code"] | ""};
    if (a->url.isEmpty() || a->code.length() != 6) {
      delete a;
      return fail(ack, "url and 6-digit code required");
    }
    xTaskCreatePinnedToCore(
        [](void* p) {
          auto* a = static_cast<ClaimArgs*>(p);
          String err;
          if (cloud::claim(a->url, a->code, err)) cloud::begin();
          else log_e("%s", err.c_str());
          delete a;
          vTaskDelete(nullptr);
        },
        "claim", 8192, a, 2, nullptr, 0);
    ack["pending"] = true;
  } else if (!strcmp(name, "buzz")) {
    buzzer::play(buzzer::Pattern::Chime);
  } else if (!strcmp(name, "servo_test")) {
    // Moves the gate with nothing to feed, to check the servo and its wiring. Only with someone at the feeder.
    if (!local) return fail(ack, "local only");
    const char* a = args["action"] | "";
    if (strcmp(a, "open") && strcmp(a, "close") && strcmp(a, "sweep")) return fail(ack, "action: open, close or sweep");
    if (!feeder::servoTest(a)) return fail(ack, "busy");
  } else if (!strcmp(name, "reboot")) {
    power::requestReboot();
  } else if (!strcmp(name, "factory_reset")) {
    if (!local) return fail(ack, "local only");
    if (!(args["confirm"] | false)) return fail(ack, "confirm required");
    storage::factoryReset();
    power::requestReboot();
  } else {
    fail(ack, "unknown command");
  }
}

}  // namespace commands
