#include "cloud_link.h"

#include <ArduinoJson.h>
#include <Preferences.h>
#include <WebSocketsClient.h>
#include <WiFi.h>

#include "core/json_codec.h"
#include "services/commands.h"
#include "services/https_client.h"
#include "services/storage.h"
#include "services/timekeeper.h"

namespace cloud {

static WebSocketsClient s_ws;
static bool s_active = false;
static String s_token;
static String s_authHeader;
static uint32_t s_lastHeartbeat = 0;
static uint32_t s_lastStatus = 0;
static String s_lastStatusJson;

struct Url { bool tls; String host; uint16_t port; String base; };

static bool parseUrl(const String& url, Url& out) {
  int p = url.indexOf("://");
  if (p < 0) return false;
  out.tls = url.startsWith("https");
  String rest = url.substring(p + 3);
  int slash = rest.indexOf('/');
  String hostPort = slash < 0 ? rest : rest.substring(0, slash);
  out.base = slash < 0 ? "" : rest.substring(slash);
  if (out.base.endsWith("/")) out.base.remove(out.base.length() - 1);
  int colon = hostPort.indexOf(':');
  out.host = colon < 0 ? hostPort : hostPort.substring(0, colon);
  out.port = colon < 0 ? (out.tls ? 443 : 80) : hostPort.substring(colon + 1).toInt();
  return out.host.length() > 0;
}

bool paired() {
  Preferences p;
  p.begin("cloud", true);
  bool has = p.getString("token", "").length() > 0;
  p.end();
  return has;
}

bool claim(const String& serverUrl, const String& code, String& err) {
  JsonDocument req;
  req["code"] = code;
  req["device_id"] = WiFi.macAddress();
  req["fw"] = FW_VERSION;
  String body, resp;
  serializeJson(req, body);
  int status = https::postJson(serverUrl + "/v1/devices/claim", body, resp);
  if (status != 200) {
    err = "claim failed: HTTP " + String(status);
    return false;
  }
  JsonDocument d;
  if (deserializeJson(d, resp) || !d["device_token"].is<const char*>()) {
    err = "bad claim response";
    return false;
  }
  Preferences p;
  p.begin("cloud", false);
  p.putString("token", d["device_token"].as<const char*>());
  p.end();
  storage::Config c = storage::config();
  c.cloudEnabled = true;
  strlcpy(c.cloudUrl, serverUrl.c_str(), sizeof c.cloudUrl);
  storage::saveConfig(c);
  return true;
}

static void send(const String& frame) {
  if (s_active) s_ws.sendTXT(frame.c_str(), frame.length());
}

static void onWsEvent(WStype_t type, uint8_t* payload, size_t length) {
  switch (type) {
    case WStype_CONNECTED:
      app::update([](Status& s) { s.cloud = LinkState::Up; });
      send(codec::frame("hello", [](JsonObject d) { codec::info(d); }));
      // TODO(Phase 14): upload log backlog since cloud_cursor (stored in NVS)
      break;
    case WStype_DISCONNECTED:
      app::update([](Status& s) { s.cloud = LinkState::Connecting; });
      break;
    case WStype_TEXT: {
      JsonDocument in;
      if (deserializeJson(in, payload, length)) return;
      const char* t = in["t"] | "";
      if (!strcmp(t, "cmd")) {
        JsonDocument ack;
        commands::execute(in["d"], FeedSource::Cloud, false, ack.to<JsonObject>());
        send(codec::frame("ack", [&](JsonObject d) { d.set(ack.as<JsonObjectConst>()); }));
      } else if (!strcmp(t, "hb")) {
        uint32_t serverTs = in["d"]["ts"] | 0u;
        if (!timekeeper::synced() && serverTs) timekeeper::setFromClient(serverTs, "cloud");
      }
      break;
    }
    default:
      break;
  }
}

void begin() {
  storage::Config c = storage::config();
  if (s_active || !c.cloudEnabled) return;
  Preferences p;
  p.begin("cloud", true);
  s_token = p.getString("token", "");
  p.end();
  Url u;
  if (s_token.isEmpty() || !parseUrl(c.cloudUrl, u)) return;

  String path = u.base + "/v1/device/ws";
  // TODO(Phase 14): verify the server certificate: use beginSslWithBundle() with the core CA bundle
  // (see the library example esp32_pio/WebSocketClientSSLBundle) instead of trusting any TLS cert.
  if (u.tls) s_ws.beginSSL(u.host.c_str(), u.port, path.c_str());
  else s_ws.begin(u.host.c_str(), u.port, path.c_str());
  s_authHeader = "Authorization: Bearer " + s_token;
  s_ws.setExtraHeaders(s_authHeader.c_str());
  s_ws.onEvent(onWsEvent);
  s_ws.setReconnectInterval(5000);
  s_ws.enableHeartbeat(30000, 5000, 3);

  app::addEventListener([](const AppEvent& e) {
    send(codec::frame("event", [&](JsonObject d) { codec::event(d, e); }));
  });
  s_active = true;
  app::update([](Status& s) { s.cloud = LinkState::Connecting; });
}

void loop() {
  if (!s_active) return;
  s_ws.loop();
  uint32_t now = millis();
  if (now - s_lastHeartbeat > 30000) {
    s_lastHeartbeat = now;
    send(codec::frame("hb", [](JsonObject d) { d["ts"] = static_cast<uint32_t>(time(nullptr)); }));
  }
  // Status on change, at most every 5 s.
  if (now - s_lastStatus > 5000) {
    s_lastStatus = now;
    String st = codec::frame("status", [](JsonObject d) {
      Status s = app::snapshot();
      codec::status(d, s);
      d.remove("ts");
      d.remove("uptime_s");
      d.remove("rssi");
    });
    if (st != s_lastStatusJson) {
      s_lastStatusJson = st;
      send(codec::frame("status", [](JsonObject d) { codec::status(d, app::snapshot()); }));
    }
  }
}

void stop() {
  if (!s_active) return;
  s_ws.disconnect();
  s_active = false;
  app::update([](Status& s) { s.cloud = LinkState::Off; });
}

}  // namespace cloud
