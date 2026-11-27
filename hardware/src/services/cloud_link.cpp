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
static bool s_connected = false;
static QueueHandle_t s_eventQueue = nullptr;  // events from TaskStorage; sent by the network task only

// Log backlog upload: records with ts > cursor go up in batches; the cursor (NVS) only advances when
// the server acks, and inserts are idempotent, so a dropped connection just means a resend.
static constexpr uint16_t BACKLOG_BATCH = 100;
static constexpr uint32_t BACKLOG_IDLE_MS = 60000;   // when caught up
static constexpr uint32_t BACKLOG_BUSY_MS = 500;     // while catching up
static uint32_t s_cursor = 0;
static uint32_t s_pendingCursor = 0;                 // last ts of the batch awaiting logs_ack
static uint32_t s_lastBacklog = 0;
static bool s_caughtUp = false;

// ESP-IDF certificate bundle (Mozilla CA list) linked into the Arduino core's mbedtls library.
extern const uint8_t x509_bundle_start[] asm("_binary_x509_crt_bundle_start");
extern const uint8_t x509_bundle_end[] asm("_binary_x509_crt_bundle_end");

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
  // Upload at most the last 30 days of history on first pairing (a full year would take hours).
  uint32_t now = time(nullptr);
  p.putUInt("cursor", now > 30UL * 86400 ? now - 30UL * 86400 : 0);
  p.end();
  storage::Config c = storage::config();
  c.cloudEnabled = true;
  strlcpy(c.cloudUrl, serverUrl.c_str(), sizeof c.cloudUrl);
  storage::saveConfig(c);
  return true;
}

static bool send(const String& frame) {
  return s_active && s_connected && s_ws.sendTXT(frame.c_str(), frame.length());
}

static void saveCursor(uint32_t c) {
  s_cursor = c;
  Preferences p;
  p.begin("cloud", false);
  p.putUInt("cursor", c);
  p.end();
}

static void sendBacklogBatch() {
  storage::LogReader reader(s_cursor + 1, static_cast<uint32_t>(time(nullptr)) + 1);
  JsonDocument doc;
  doc["t"] = "logs";
  JsonObject d = doc["d"].to<JsonObject>();
  JsonArray recs = d["records"].to<JsonArray>();
  LogRecord r;
  uint32_t last = s_cursor;
  uint16_t n = 0;
  while (n < BACKLOG_BATCH && reader.next(r)) {
    storage::recordToJson(r, recs.add<JsonObject>());
    last = r.ts;
    n++;
  }
  s_caughtUp = n < BACKLOG_BATCH;
  if (n == 0) return;
  d["cursor"] = last;
  String out;
  serializeJson(doc, out);
  if (send(out)) s_pendingCursor = last;
}

static void onWsEvent(WStype_t type, uint8_t* payload, size_t length) {
  switch (type) {
    case WStype_CONNECTED:
      s_connected = true;
      app::update([](Status& s) { s.cloud = LinkState::Up; });
      send(codec::frame("hello", [](JsonObject d) { codec::info(d); }));
      s_pendingCursor = 0;
      s_caughtUp = false;  // start uploading the backlog right away
      s_lastBacklog = 0;
      break;
    case WStype_DISCONNECTED:
      s_connected = false;
      s_pendingCursor = 0;  // unacked batch will be resent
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
      } else if (!strcmp(t, "logs_ack")) {
        uint32_t c = in["d"]["cursor"] | 0u;
        if (c && c == s_pendingCursor) {
          saveCursor(c);
          s_pendingCursor = 0;
        }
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
  // TLS: verify the server certificate against the CA bundle (works with Let's Encrypt / Caddy and
  // Cloudflare). A plain http:// URL is only meant for a server on your own LAN.
  if (u.tls) {
    s_ws.beginSslWithBundle(u.host.c_str(), u.port, path.c_str(), x509_bundle_start,
                            x509_bundle_end - x509_bundle_start, "arduino");
  } else {
    s_ws.begin(u.host.c_str(), u.port, path.c_str());
  }
  s_authHeader = "Authorization: Bearer " + s_token;
  s_ws.setExtraHeaders(s_authHeader.c_str());
  s_ws.onEvent(onWsEvent);
  s_ws.setReconnectInterval(5000);
  s_ws.enableHeartbeat(30000, 5000, 3);

  Preferences pc;
  pc.begin("cloud", true);
  s_cursor = pc.getUInt("cursor", 0);
  pc.end();

  static bool listenerAdded = false;  // begin() runs again after stop() (mode/network changes)
  if (!listenerAdded) {
    listenerAdded = true;
    s_eventQueue = xQueueCreate(16, sizeof(AppEvent));
    app::addEventListener([](const AppEvent& e) {
      if (s_active) xQueueSend(s_eventQueue, &e, 0);  // never block TaskStorage
    });
  }
  s_active = true;
  app::update([](Status& s) { s.cloud = LinkState::Connecting; });
}

void loop() {
  if (!s_active) return;
  s_ws.loop();
  uint32_t now = millis();
  AppEvent e;
  while (xQueueReceive(s_eventQueue, &e, 0) == pdTRUE) {
    send(codec::frame("event", [&](JsonObject d) { codec::event(d, e); }));
  }
  if (s_connected && s_pendingCursor == 0 &&
      now - s_lastBacklog > (s_caughtUp ? BACKLOG_IDLE_MS : BACKLOG_BUSY_MS)) {
    s_lastBacklog = now;
    sendBacklogBatch();
  }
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
  s_connected = false;
  app::update([](Status& s) { s.cloud = LinkState::Off; });
}

}  // namespace cloud
