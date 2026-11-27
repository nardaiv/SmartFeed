#include "storage.h"

#include <LittleFS.h>
#include <Preferences.h>
#include <nvs_flash.h>
#include <time.h>

#include "core/json_codec.h"
#include "core/watchdog.h"
#include "services/timekeeper.h"

namespace storage {

static constexpr const char* CONFIG_PATH = "/config/config.json";
static constexpr const char* CONFIG_TMP = "/config/config.json.tmp";
static constexpr const char* EVENTS_PATH = "/logs/events.ndjson";
static constexpr size_t EVENTS_MAX = 256 * 1024;
static constexpr size_t PRUNE_AT_PERCENT = 80;

static SemaphoreHandle_t s_mutex = nullptr;
static Config s_config;

// ---------------------------------------------------------------- config ---

void configToJson(const Config& c, JsonObject o) {
  o["v"] = 1;
  o["name"] = c.name;
  o["tz"] = c.tz;
  JsonArray sch = o["schedule"].to<JsonArray>();
  for (uint8_t i = 0; i < c.scheduleCount; i++) {
    const ScheduleSlot& s = c.schedule[i];
    JsonObject j = sch.add<JsonObject>();
    char hhmm[6];
    snprintf(hhmm, sizeof hhmm, "%02u:%02u", s.hour, s.minute);
    j["id"] = s.id;
    j["time"] = hhmm;
    j["grams"] = s.grams;
    j["enabled"] = s.enabled;
  }
  JsonObject feed = o["feed"].to<JsonObject>();
  feed["default_g"] = c.defaultPortionG;
  feed["max_open_ms"] = c.maxOpenMs;
  feed["grace_min"] = c.graceMin;
  feed["chime"] = c.chime;
  feed["overshoot_g"] = c.overshootG;
  JsonObject hop = o["hopper"].to<JsonObject>();
  hop["empty_mm"] = c.hopperEmptyMm;
  hop["full_mm"] = c.hopperFullMm;
  hop["low_pct"] = c.lowPct;
  JsonObject sc = o["scale"].to<JsonObject>();
  sc["factor"] = c.scaleFactor;
  sc["offset"] = c.scaleOffset;
  JsonObject pw = o["power"].to<JsonObject>();
  pw["eco_sample_min"] = c.ecoSampleMin;
  pw["oled_timeout_s"] = c.oledTimeoutS;
  pw["ble_in_normal"] = c.bleInNormal;
  JsonObject ota = o["ota"].to<JsonObject>();
  ota["repo"] = c.otaRepo;
  ota["auto_check"] = c.otaAutoCheck;
  JsonObject cl = o["cloud"].to<JsonObject>();
  cl["enabled"] = c.cloudEnabled;
  cl["url"] = c.cloudUrl;
}

bool configFromJson(JsonVariantConst in, Config& c, String& err) {
  // Partial updates allowed: missing keys keep their current value.
  if (in["name"].is<const char*>()) strlcpy(c.name, in["name"], sizeof c.name);
  if (in["tz"].is<const char*>()) strlcpy(c.tz, in["tz"], sizeof c.tz);
  if (in["schedule"].is<JsonArrayConst>()) {
    JsonArrayConst arr = in["schedule"];
    if (arr.size() > MAX_SLOTS) { err = "too many schedule slots"; return false; }
    uint8_t n = 0;
    for (JsonObjectConst j : arr) {
      unsigned h = 0, m = 0;
      if (sscanf(j["time"] | "", "%u:%u", &h, &m) != 2 || h > 23 || m > 59) {
        err = "bad schedule time";
        return false;
      }
      float g = j["grams"] | 0.0f;
      if (g <= 0 || g > 200) { err = "bad schedule grams"; return false; }
      c.schedule[n] = {static_cast<uint8_t>(j["id"] | (n + 1)), static_cast<uint8_t>(h),
                       static_cast<uint8_t>(m), g, j["enabled"] | true};
      n++;
    }
    c.scheduleCount = n;
  }
  JsonVariantConst f = in["feed"];
  c.defaultPortionG = f["default_g"] | c.defaultPortionG;
  c.maxOpenMs = f["max_open_ms"] | c.maxOpenMs;
  c.graceMin = f["grace_min"] | c.graceMin;
  c.chime = f["chime"] | c.chime;
  c.overshootG = f["overshoot_g"] | c.overshootG;
  JsonVariantConst h = in["hopper"];
  c.hopperEmptyMm = h["empty_mm"] | c.hopperEmptyMm;
  c.hopperFullMm = h["full_mm"] | c.hopperFullMm;
  c.lowPct = h["low_pct"] | c.lowPct;
  JsonVariantConst s = in["scale"];
  c.scaleFactor = s["factor"] | c.scaleFactor;
  c.scaleOffset = s["offset"] | c.scaleOffset;
  JsonVariantConst p = in["power"];
  c.ecoSampleMin = constrain(p["eco_sample_min"] | c.ecoSampleMin, 1, 240);
  c.oledTimeoutS = p["oled_timeout_s"] | c.oledTimeoutS;
  c.bleInNormal = p["ble_in_normal"] | c.bleInNormal;
  JsonVariantConst o = in["ota"];
  if (o["repo"].is<const char*>()) strlcpy(c.otaRepo, o["repo"], sizeof c.otaRepo);
  c.otaAutoCheck = o["auto_check"] | c.otaAutoCheck;
  JsonVariantConst cl = in["cloud"];
  c.cloudEnabled = cl["enabled"] | c.cloudEnabled;
  if (cl["url"].is<const char*>()) strlcpy(c.cloudUrl, cl["url"], sizeof c.cloudUrl);
  if (c.hopperEmptyMm <= c.hopperFullMm) { err = "hopper empty_mm must be > full_mm"; return false; }
  return true;
}

static void loadConfig() {
  File f = LittleFS.open(CONFIG_PATH, "r");
  if (!f) {
    log_w("no config, using defaults");
    return;
  }
  JsonDocument doc;
  DeserializationError e = deserializeJson(doc, f);
  f.close();
  String err;
  Config c;
  if (e || !configFromJson(doc.as<JsonVariantConst>(), c, err)) {
    log_e("config invalid (%s %s), using defaults", e.c_str(), err.c_str());
    return;
  }
  s_config = c;
}

Config config() {
  xSemaphoreTake(s_mutex, portMAX_DELAY);
  Config c = s_config;
  xSemaphoreGive(s_mutex);
  return c;
}

bool saveConfig(const Config& c) {
  JsonDocument doc;
  configToJson(c, doc.to<JsonObject>());
  xSemaphoreTake(s_mutex, portMAX_DELAY);
  File f = LittleFS.open(CONFIG_TMP, "w", true);
  bool ok = f && serializeJson(doc, f) > 0;
  if (f) f.close();
  ok = ok && LittleFS.rename(CONFIG_TMP, CONFIG_PATH);  // atomic replace
  if (ok) s_config = c;
  xSemaphoreGive(s_mutex);
  if (ok) app::postEvent(EventType::ConfigChanged);
  return ok;
}

void factoryReset() {
  LittleFS.remove(CONFIG_PATH);
  File dir = LittleFS.open("/logs");
  for (File f = dir.openNextFile(); f; f = dir.openNextFile()) {
    String p = String("/logs/") + f.name();
    f.close();
    LittleFS.remove(p);
  }
  nvs_flash_erase();
}

// ------------------------------------------------------------------ logs ---

uint16_t crc16(const uint8_t* data, size_t len) {  // CRC-16/CCITT-FALSE
  uint16_t crc = 0xFFFF;
  while (len--) {
    crc ^= static_cast<uint16_t>(*data++) << 8;
    for (int i = 0; i < 8; i++) crc = (crc & 0x8000) ? (crc << 1) ^ 0x1021 : crc << 1;
  }
  return crc;
}

String logPathForDay(uint32_t ts) {
  time_t t = ts;
  struct tm tm;
  gmtime_r(&t, &tm);
  char p[24];
  strftime(p, sizeof p, "/logs/%Y%m%d.bin", &tm);
  return String(p);
}

size_t usedPercent() { return LittleFS.totalBytes() ? (LittleFS.usedBytes() * 100) / LittleFS.totalBytes() : 0; }

String wwwVersion() {
  // The frontend build writes /www/version.txt next to index.html.gz.
  File f = LittleFS.open("/www/version.txt", "r");
  if (!f) return "none";
  String v = f.readStringUntil('\n');
  f.close();
  v.trim();
  return v;
}

bool recordValid(const LogRecord& r) {
  return crc16(reinterpret_cast<const uint8_t*>(&r), sizeof(r) - sizeof(r.crc16)) == r.crc16;
}

void recordToJson(const LogRecord& r, JsonObject o) {
  static const char* types[] = {"sample", "feed", "event"};
  o["ts"] = r.ts;
  o["bowl_g"] = serialized(String(r.bowl_mg / 1000.0f, 1));
  o["hopper_mm"] = r.hopper_mm;
  o["vbat_mv"] = r.vbat_mv;
  o["type"] = types[r.type < 3 ? r.type : 0];
  o["unsynced"] = (r.flags & REC_UNSYNCED) != 0;
  o["eco"] = (r.flags & REC_ECO) != 0;
}

LogReader::LogReader(uint32_t from, uint32_t to) : from_(from), to_(to), day_(from - from % 86400) {}

bool LogReader::next(LogRecord& out) {
  while (day_ < to_) {
    if (!file_) {
      String path = logPathForDay(day_);
      if (LittleFS.exists(path)) file_ = LittleFS.open(path, "r");
      if (!file_) {
        day_ += 86400;
        continue;
      }
    }
    while (file_.read(reinterpret_cast<uint8_t*>(&out), sizeof out) == sizeof out) {
      if (recordValid(out) && out.ts >= from_ && out.ts < to_) return true;
    }
    file_.close();
    day_ += 86400;
  }
  return false;
}

static void pruneOldest() {
  // Daily files are named YYYYMMDD.bin, so the lexicographically smallest is the oldest.
  while (usedPercent() > PRUNE_AT_PERCENT) {
    String oldest;
    File dir = LittleFS.open("/logs");
    for (File f = dir.openNextFile(); f; f = dir.openNextFile()) {
      String n = f.name();
      if (n.endsWith(".bin") && (oldest.isEmpty() || n < oldest)) oldest = n;
      f.close();
    }
    if (oldest.isEmpty()) return;
    log_w("pruning /logs/%s", oldest.c_str());
    LittleFS.remove("/logs/" + oldest);
  }
}

static void writeRecord(LogRecord r) {
  r.crc16 = crc16(reinterpret_cast<const uint8_t*>(&r), sizeof(r) - sizeof(r.crc16));
  File f = LittleFS.open(logPathForDay(r.ts), "a", true);
  if (!f) {
    log_e("log open failed");
    return;
  }
  f.write(reinterpret_cast<const uint8_t*>(&r), sizeof r);
  f.close();
}

static void writeEvent(const AppEvent& e) {
  if (LittleFS.exists(EVENTS_PATH)) {
    File chk = LittleFS.open(EVENTS_PATH, "r");
    size_t sz = chk.size();
    chk.close();
    if (sz > EVENTS_MAX) {
      LittleFS.remove("/logs/events.1.ndjson");
      LittleFS.rename(EVENTS_PATH, "/logs/events.1.ndjson");
    }
  }
  JsonDocument doc;
  codec::event(doc.to<JsonObject>(), e);
  File f = LittleFS.open(EVENTS_PATH, "a", true);
  if (!f) return;
  serializeJson(doc, f);
  f.print('\n');
  f.close();
}

static void processQueues(TickType_t wait) {
  LogRecord r;
  if (xQueueReceive(app::logQueue, &r, wait) == pdTRUE) {
    writeRecord(r);
    while (xQueueReceive(app::logQueue, &r, 0) == pdTRUE) writeRecord(r);
  }
  AppEvent e;
  while (xQueueReceive(app::eventQueue, &e, 0) == pdTRUE) {
    writeEvent(e);
    app::dispatchEvent(e);  // WS / BLE / cloud listeners
  }
}

void drain() { processQueues(0); }

static void task(void*) {
  wdt::subscribe();
  uint32_t lastPrune = 0;
  for (;;) {
    wdt::feed();
    processQueues(pdMS_TO_TICKS(500));
    if (millis() - lastPrune > 60000) {
      lastPrune = millis();
      pruneOldest();
      timekeeper::periodic();  // hourly NVS time snapshot
    }
  }
}

bool begin() {
  s_mutex = xSemaphoreCreateMutex();
  if (!LittleFS.begin(true /*format on fail*/, "/littlefs", 10, "spiffs")) {
    log_e("LittleFS mount failed");
    return false;
  }
  LittleFS.mkdir("/config");
  LittleFS.mkdir("/logs");
  LittleFS.mkdir("/www");
  LittleFS.mkdir("/ota");
  loadConfig();
  log_i("LittleFS %u/%u bytes used", LittleFS.usedBytes(), LittleFS.totalBytes());
  return true;
}

void startTask() { xTaskCreatePinnedToCore(task, "storage", 6144, nullptr, 2, nullptr, 1); }

}  // namespace storage
