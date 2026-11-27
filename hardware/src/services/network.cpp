#include "network.h"

#include <ArduinoJson.h>
#include <DNSServer.h>
#include <ESPmDNS.h>
#include <Preferences.h>
#include <WiFi.h>

#include "app_config.h"
#include "core/watchdog.h"
#include "services/ble_service.h"
#include "services/cloud_link.h"
#include "services/gui.h"
#include "services/ota.h"
#include "services/timekeeper.h"
#include "services/web_api.h"

namespace network {

static PowerMode s_mode = PowerMode::Normal;
static DNSServer s_dns;
static bool s_apUp = false;
static char s_apSsid[33] = "";
static char s_apPass[17] = "";
static uint32_t s_staStart = 0;

bool hasCredentials() {
  Preferences p;
  p.begin("wifi", true);
  bool has = p.isKey("ssid") && p.getString("ssid", "").length() > 0;
  p.end();
  return has;
}

bool saveCredentials(const char* ssid, const char* pass) {
  if (!ssid || !*ssid) return false;
  Preferences p;
  p.begin("wifi", false);
  p.putString("ssid", ssid);
  p.putString("pass", pass ? pass : "");
  p.end();
  return true;
}

const char* apSsid() { return s_apSsid; }
const char* apPass() { return s_apPass; }

static void makeApCredentials() {
  uint8_t mac[6];
  WiFi.macAddress(mac);
  snprintf(s_apSsid, sizeof s_apSsid, "PetFeeder-%02X%02X", mac[4], mac[5]);
  Preferences p;
  p.begin("wifi", false);
  String pass = p.getString("ap_pass", "");
  if (pass.length() < 8) {  // random once, then stable so the printed/OLED value stays valid
    const char* alphabet = "abcdefghjkmnpqrstuvwxyz23456789";
    pass = "";
    for (int i = 0; i < 8; i++) pass += alphabet[esp_random() % strlen(alphabet)];
    p.putString("ap_pass", pass);
  }
  p.end();
  strlcpy(s_apPass, pass.c_str(), sizeof s_apPass);
}

static void startAp(bool captive) {
  WiFi.softAP(s_apSsid, s_apPass);
  s_apUp = true;
  if (captive) s_dns.start(53, "*", WiFi.softAPIP());  // every hostname -> us = captive portal
  log_i("AP %s up at %s", s_apSsid, WiFi.softAPIP().toString().c_str());
}

static void onWifiEvent(WiFiEvent_t event, WiFiEventInfo_t) {
  switch (event) {
    case ARDUINO_EVENT_WIFI_STA_GOT_IP: {
      String ip = WiFi.localIP().toString();
      app::update([&](Status& s) {
        s.wifi = LinkState::Up;
        strlcpy(s.ip, ip.c_str(), sizeof s.ip);
      });
      timekeeper::startNtp();
      MDNS.begin(cfg::MDNS_NAME);
      MDNS.addService("http", "tcp", 80);
      MDNS.addService("petfeeder", "tcp", 80);  // the app discovers _petfeeder._tcp
      cloud::begin();
      break;
    }
    case ARDUINO_EVENT_WIFI_STA_DISCONNECTED:
      app::update([](Status& s) {
        s.wifi = LinkState::Connecting;
        s.ip[0] = 0;
      });
      break;
    default:
      break;
  }
}

String scanJson() {
  int n = WiFi.scanNetworks();
  JsonDocument doc;
  JsonArray arr = doc.to<JsonArray>();
  for (int i = 0; i < n; i++) {
    JsonObject o = arr.add<JsonObject>();
    o["ssid"] = WiFi.SSID(i);
    o["rssi"] = WiFi.RSSI(i);
    o["secure"] = WiFi.encryptionType(i) != WIFI_AUTH_OPEN;
  }
  WiFi.scanDelete();
  String out;
  serializeJson(doc, out);
  return out;
}

void begin(PowerMode mode) {
  s_mode = mode;
  WiFi.persistent(false);  // we keep credentials in our own NVS namespace
  WiFi.onEvent(onWifiEvent);
  makeApCredentials();

  if (mode == PowerMode::Setup || mode == PowerMode::Safe) {
    WiFi.mode(WIFI_AP_STA);  // STA needed for scanning
    startAp(true);
    gui::setupInfo(s_apSsid, s_apPass, s_apSsid);
  } else {
    Preferences p;
    p.begin("wifi", true);
    String ssid = p.getString("ssid", "");
    String pass = p.getString("pass", "");
    p.end();
    WiFi.mode(WIFI_STA);
    WiFi.setSleep(true);  // modem-sleep (WIFI_PS_MIN_MODEM)
    WiFi.setHostname(cfg::MDNS_NAME);
    WiFi.begin(ssid.c_str(), pass.c_str());
    s_staStart = millis();
    app::update([](Status& s) { s.wifi = LinkState::Connecting; });
  }
  webapi::begin(mode);
}

static void task(void*) {
  wdt::subscribe();
  uint32_t lastRssi = 0;
  for (;;) {
    wdt::feed();
    if (s_apUp) s_dns.processNextRequest();

    // Fallback AP (original plan): STA failed for too long -> also open the AP so the user can fix it.
    if (s_mode == PowerMode::Normal && !s_apUp && WiFi.status() != WL_CONNECTED &&
        millis() - s_staStart > cfg::STA_CONNECT_TIMEOUT_MS) {
      WiFi.mode(WIFI_AP_STA);
      startAp(true);
    }
    if (millis() - lastRssi > 5000 && WiFi.status() == WL_CONNECTED) {
      lastRssi = millis();
      int8_t rssi = WiFi.RSSI();
      app::update([rssi](Status& s) { s.rssi = rssi; });
    }

    webapi::loop();
    ble::loop();
    cloud::loop();
    vTaskDelay(pdMS_TO_TICKS(20));
  }
}

void startTask() { xTaskCreatePinnedToCore(task, "network", 8192, nullptr, 3, nullptr, 0); }

}  // namespace network
