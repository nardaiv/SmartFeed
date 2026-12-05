#include "web_api.h"

#include <AsyncJson.h>
#include <ESPAsyncWebServer.h>
#include <LittleFS.h>
#include <WiFi.h>
#include <time.h>

#include <memory>
#include <set>

#include "core/json_codec.h"
#include "services/commands.h"
#include "services/local_auth.h"
#include "services/network.h"
#include "services/ota.h"
#include "services/storage.h"
#include "services/timekeeper.h"

namespace webapi {

static AsyncWebServer s_server(80);
static AsyncWebSocket s_ws("/ws");
static PowerMode s_mode = PowerMode::Normal;
static uint32_t s_lastBroadcast = 0;
static bool s_uploadOk = false;  // manual upload: the current one is streaming fine (AsyncTCP task only)

static void sendJson(AsyncWebServerRequest* req, int code, const JsonDocument& doc) {
  String out;
  serializeJson(doc, out);
  req->send(code, "application/json", out);
}

static void sendError(AsyncWebServerRequest* req, int code, const char* msg) {
  JsonDocument d;
  d["ok"] = false;
  d["error"] = msg;
  sendJson(req, code, d);
}

static std::set<uint32_t> s_authedWs;  // WS client ids that sent a valid {"t":"auth"} frame (AsyncTCP task only)

// Optional PIN (services/local_auth): with no PIN set everything on the LAN is allowed.
static bool authorized(AsyncWebServerRequest* req) {
  String token;
  if (req->hasHeader("Authorization")) {
    String h = req->getHeader("Authorization")->value();
    if (h.startsWith("Bearer ")) token = h.substring(7);
  } else if (req->hasParam("token")) {
    token = req->getParam("token")->value();
  }
  return localauth::checkToken(token);
}

static void runCommand(AsyncWebServerRequest* req, JsonVariantConst cmd) {
  if (!authorized(req)) return sendError(req, 401, "unauthorized");
  JsonDocument ack;
  commands::execute(cmd, FeedSource::Web, true, ack.to<JsonObject>());
  sendJson(req, ack["ok"] ? 200 : 400, ack);
}

// Wraps a body-less POST into a command, e.g. POST /api/tare -> {"cmd":"tare"}
static void simpleCommand(const char* path, const char* name) {
  s_server.on(path, HTTP_POST, [name](AsyncWebServerRequest* req) {
    JsonDocument cmd;
    cmd["cmd"] = name;
    runCommand(req, cmd.as<JsonVariantConst>());
  });
}

// JSON-body POST/PUT -> command with args = body
static void jsonCommand(const char* path, const char* name) {
  auto* h = new AsyncCallbackJsonWebHandler(path, [name](AsyncWebServerRequest* req, JsonVariant& body) {
    JsonDocument cmd;
    cmd["cmd"] = name;
    cmd["args"] = body;
    runCommand(req, cmd.as<JsonVariantConst>());
  });
  s_server.addHandler(h);
}

static void onWsEvent(AsyncWebSocket*, AsyncWebSocketClient* client, AwsEventType type, void* arg, uint8_t* data,
                      size_t len) {
  if (type == WS_EVT_DISCONNECT) {
    s_authedWs.erase(client->id());
  } else if (type == WS_EVT_CONNECT) {
    client->text(codec::frame("status", [](JsonObject d) { codec::status(d, app::snapshot()); }));
  } else if (type == WS_EVT_DATA) {
    auto* info = static_cast<AwsFrameInfo*>(arg);
    if (!(info->final && info->index == 0 && info->len == len && info->opcode == WS_TEXT)) return;
    JsonDocument in;
    if (deserializeJson(in, data, len)) return;
    const char* t = in["t"] | "";
    if (!strcmp(t, "auth")) {
      bool ok = localauth::checkToken(in["d"]["token"] | "");
      if (ok) s_authedWs.insert(client->id());
      client->text(codec::frame("auth", [ok](JsonObject d) { d["ok"] = ok; }));
      return;
    }
    if (strcmp(t, "cmd") != 0) return;
    JsonDocument ack;
    if (localauth::pinSet() && !s_authedWs.count(client->id())) {
      ack["id"] = in["d"]["id"] | "";
      ack["ok"] = false;
      ack["error"] = "unauthorized";
      client->text(codec::frame("ack", [&](JsonObject d) { d.set(ack.as<JsonObjectConst>()); }));
      return;
    }
    commands::execute(in["d"], FeedSource::Web, true, ack.to<JsonObject>());
    client->text(codec::frame("ack", [&](JsonObject d) { d.set(ack.as<JsonObjectConst>()); }));
  }
}

static void routes() {
  s_server.on("/api/info", HTTP_GET, [](AsyncWebServerRequest* req) {
    JsonDocument d;
    codec::info(d.to<JsonObject>());
    sendJson(req, 200, d);
  });

  s_server.on("/api/status", HTTP_GET, [](AsyncWebServerRequest* req) {
    JsonDocument d;
    codec::status(d.to<JsonObject>(), app::snapshot());
    sendJson(req, 200, d);
  });

  s_server.on("/api/config", HTTP_GET, [](AsyncWebServerRequest* req) {
    JsonDocument d;
    storage::configToJson(storage::config(), d.to<JsonObject>());
    sendJson(req, 200, d);
  });

  auto* putConfig = new AsyncCallbackJsonWebHandler("/api/config", [](AsyncWebServerRequest* req, JsonVariant& body) {
    if (!authorized(req)) return sendError(req, 401, "unauthorized");
    storage::Config c = storage::config();
    String err;
    if (!storage::configFromJson(body, c, err)) return sendError(req, 400, err.c_str());
    if (!storage::saveConfig(c)) return sendError(req, 500, "save failed");
    JsonDocument d;
    storage::configToJson(c, d.to<JsonObject>());
    sendJson(req, 200, d);
  });
  putConfig->setMethod(HTTP_PUT | HTTP_POST);
  s_server.addHandler(putConfig);

  // Raw logs for client-side analytics (plan.md Phase 5):
  //   GET /api/logs                         -> {"days": [...], "record_size": 16}
  //   GET /api/logs?from=&to=[&format=ndjson] -> 16-byte records (default) or NDJSON, streamed in chunks
  //   GET /api/logs?day=YYYYMMDD            -> one daily file (kept for simple tools)
  s_server.on("/api/logs", HTTP_GET, [](AsyncWebServerRequest* req) {
    if (req->hasParam("day")) {
      String path = "/logs/" + req->getParam("day")->value() + ".bin";
      if (!LittleFS.exists(path)) return sendError(req, 404, "no data");
      return req->send(LittleFS, path, "application/octet-stream");
    }
    if (!req->hasParam("from")) {
      JsonDocument d;
      JsonArray days = d["days"].to<JsonArray>();
      File dir = LittleFS.open("/logs");
      for (File f = dir.openNextFile(); f; f = dir.openNextFile()) {
        String n = f.name();
        if (n.endsWith(".bin")) days.add(n.substring(0, 8));
        f.close();
      }
      d["record_size"] = sizeof(LogRecord);
      return sendJson(req, 200, d);
    }
    uint32_t from = req->getParam("from")->value().toInt();
    uint32_t to = req->hasParam("to") ? req->getParam("to")->value().toInt() : time(nullptr) + 1;
    if (to <= from || to - from > 400UL * 86400) return sendError(req, 400, "bad range (max 400 days)");
    bool ndjson = req->hasParam("format") && req->getParam("format")->value() == "ndjson";

    struct Stream {
      storage::LogReader reader;
      String pending;  // NDJSON text not yet sent
      bool done = false;
      Stream(uint32_t f, uint32_t t) : reader(f, t) {}
    };
    auto st = std::make_shared<Stream>(from, to);
    auto* res = req->beginChunkedResponse(
        ndjson ? "application/x-ndjson" : "application/octet-stream",
        [st, ndjson](uint8_t* buf, size_t maxLen, size_t) -> size_t {
          size_t n = 0;
          LogRecord r;
          if (!ndjson) {
            while (n + sizeof r <= maxLen && st->reader.next(r)) {
              memcpy(buf + n, &r, sizeof r);
              n += sizeof r;
            }
            return n;
          }
          while (n < maxLen) {
            if (st->pending.isEmpty()) {
              if (st->done || !st->reader.next(r)) {
                st->done = true;
                break;
              }
              JsonDocument d;
              storage::recordToJson(r, d.to<JsonObject>());
              serializeJson(d, st->pending);
              st->pending += '\n';
            }
            size_t take = std::min(maxLen - n, (size_t)st->pending.length());
            memcpy(buf + n, st->pending.c_str(), take);
            st->pending.remove(0, take);
            n += take;
          }
          return n;
        });
    req->send(res);
  });

  s_server.on("/api/events", HTTP_GET, [](AsyncWebServerRequest* req) {
    if (!LittleFS.exists("/logs/events.ndjson")) return req->send(200, "application/x-ndjson", "");
    req->send(LittleFS, "/logs/events.ndjson", "application/x-ndjson");
  });

  s_server.on("/api/wifi/scan", HTTP_GET, [](AsyncWebServerRequest* req) {
    String nets = network::scanJson();  // async: 202 until the scan finishes (~2 s), client polls
    if (nets.isEmpty()) return req->send(202, "application/json", R"({"scanning":true})");
    req->send(200, "application/json", nets);
  });

  auto* wifi = new AsyncCallbackJsonWebHandler("/api/wifi", [](AsyncWebServerRequest* req, JsonVariant& body) {
    if (!authorized(req)) return sendError(req, 401, "unauthorized");
    // Connection is tested first; poll GET /api/wifi/status for {"state":"ok","ip":...} or "fail".
    if (!network::provisionAsync(body["ssid"] | "", body["pass"] | "")) return sendError(req, 400, "bad ssid/password or busy");
    req->send(202, "application/json", network::provisionStatusJson());
  });
  s_server.addHandler(wifi);

  auto* login = new AsyncCallbackJsonWebHandler("/api/auth", [](AsyncWebServerRequest* req, JsonVariant& body) {
    uint32_t retry = 0;
    String token = localauth::login(body["pin"] | "", retry);
    if (token.isEmpty()) {
      if (retry) {
        AsyncWebServerResponse* r = req->beginResponse(429, "application/json", R"({"ok":false,"error":"too many attempts"})");
        r->addHeader("Retry-After", String(retry));
        return req->send(r);
      }
      return sendError(req, 401, "wrong PIN");
    }
    JsonDocument d;
    d["ok"] = true;
    d["token"] = token;
    sendJson(req, 200, d);
  });
  s_server.addHandler(login);

  // Set / change / remove ("") the PIN. Needs a valid session once a PIN exists.
  auto* setPin = new AsyncCallbackJsonWebHandler("/api/auth/pin", [](AsyncWebServerRequest* req, JsonVariant& body) {
    if (!authorized(req)) return sendError(req, 401, "unauthorized");
    if (!localauth::setPin(body["pin"] | "")) return sendError(req, 400, "PIN must be 4-8 digits");
    JsonDocument d;
    d["ok"] = true;
    d["pin_set"] = localauth::pinSet();
    sendJson(req, 200, d);
  });
  s_server.addHandler(setPin);

  s_server.on("/api/wifi/status", HTTP_GET, [](AsyncWebServerRequest* req) {
    req->send(200, "application/json", network::provisionStatusJson());
  });

  auto* setTime = new AsyncCallbackJsonWebHandler("/api/time", [](AsyncWebServerRequest* req, JsonVariant& body) {
    // Anyone on the LAN may fix an unsynchronised clock; changing a synced clock needs the PIN.
    if (timekeeper::synced() && !authorized(req)) return sendError(req, 401, "unauthorized");
    JsonDocument cmd;
    cmd["cmd"] = "set_time";
    cmd["args"]["epoch"] = body["epoch"];
    runCommand(req, cmd.as<JsonVariantConst>());
  });
  s_server.addHandler(setTime);

  // Generic command endpoint: body = {"cmd": ..., "args": {...}} (protocol.md §1 "Commands").
  s_server.addHandler(new AsyncCallbackJsonWebHandler("/api/command", [](AsyncWebServerRequest* req, JsonVariant& body) {
    runCommand(req, body.as<JsonVariantConst>());
  }));
  jsonCommand("/api/feed", "feed");
  jsonCommand("/api/mode", "set_mode");
  jsonCommand("/api/ota/start", "ota_start");
  simpleCommand("/api/tare", "tare");
  simpleCommand("/api/reboot", "reboot");

  s_server.on("/api/ota/check", HTTP_POST, [](AsyncWebServerRequest* req) {
    JsonDocument d;
    ota::lastCheck(d.to<JsonObject>());
    if (!ota::busy()) ota::checkAsync();  // result arrives over WS as {"t":"ota",...}
    sendJson(req, 200, d);
  });

  // Manual firmware upload (works with no internet): multipart fields "firmware" (the .bin) and "sig"
  // (contents of firmware.bin.sig from the release, or from scripts/sign-firmware.sh). Same streaming
  // install and signature check as Wi-Fi and BLE OTA (plan.md §15 R5).
  s_server.on(
      "/api/ota/upload", HTTP_POST,
      [](AsyncWebServerRequest* req) {
        if (!authorized(req)) return sendError(req, 401, "unauthorized");
        if (!s_uploadOk || !ota::active()) {
          ota::writeAbort();
          return sendError(req, 500, s_uploadOk ? "no file received" : "busy or flash write failed");
        }
        const AsyncWebParameter* sig = req->getParam("sig", true);
        bool ok = ota::writeEnd(sig ? sig->value().c_str() : "");
        JsonDocument d;
        d["ok"] = ok;
        if (!ok) d["error"] = "signature or checksum rejected";
        sendJson(req, ok ? 200 : 400, d);
        if (ok) {
          JsonDocument cmd;
          cmd["cmd"] = "reboot";
          JsonDocument ack;
          commands::execute(cmd.as<JsonVariantConst>(), FeedSource::Web, true, ack.to<JsonObject>());
        }
      },
      [](AsyncWebServerRequest* req, const String& filename, size_t index, uint8_t* data, size_t len, bool final) {
        if (!authorized(req)) return;
        if (index == 0) {
          // Never cut into a BLE or Wi-Fi OTA that is already running.
          s_uploadOk = !ota::active() && !ota::busy() && ota::writeBegin(0, "");
        }
        if (s_uploadOk && len && !ota::write(data, len)) {
          ota::writeAbort();
          s_uploadOk = false;
        }
      });

  jsonCommand("/api/cloud", "cloud_claim");  // {url, code}: pairing runs in the background

  // Static React app (single gzipped file). serveStatic picks index.html.gz automatically.
  s_server.serveStatic("/", LittleFS, "/www/").setDefaultFile("index.html").setCacheControl("no-cache");

  s_server.onNotFound([](AsyncWebServerRequest* req) {
    if (req->url().startsWith("/api/")) return sendError(req, 404, "not found");
    if (s_mode == PowerMode::Setup || s_mode == PowerMode::Safe) {
      // Captive portal: phones probe e.g. /generate_204; redirect them to our setup page.
      return req->redirect("http://" + WiFi.softAPIP().toString() + "/");
    }
    req->redirect("/");  // SPA fallback
  });
}

void begin(PowerMode mode) {
  s_mode = mode;
  s_ws.onEvent(onWsEvent);
  s_server.addHandler(&s_ws);
  routes();
  DefaultHeaders::Instance().addHeader("Access-Control-Allow-Origin", "*");  // dev: Vite on a laptop
  s_server.begin();

  app::addEventListener([](const AppEvent& e) {
    broadcast(codec::frame("event", [&](JsonObject d) { codec::event(d, e); }));
  });
}

void broadcast(const String& frame) {
  if (s_ws.count()) s_ws.textAll(frame);
}

void loop() {
  if (millis() - s_lastBroadcast >= 1000) {
    s_lastBroadcast = millis();
    s_ws.cleanupClients();
    if (s_ws.count()) broadcast(codec::frame("status", [](JsonObject d) { codec::status(d, app::snapshot()); }));
  }
}

}  // namespace webapi
