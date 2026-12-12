#pragma once
// Persistence (plan.md §6.4):
//   LittleFS: /www (web UI), /config/config.json (settings), /logs (raw records + events)
//   NVS:      small critical values; each module keeps its own Preferences namespace
// Also owns TaskStorage: drains logQueue/eventQueue, writes flash, fans events out to listeners.
#include <ArduinoJson.h>
#include <FS.h>

#include "core/app_state.h"

namespace storage {

constexpr uint8_t MAX_SLOTS = 8;

struct ScheduleSlot {
  uint8_t id;
  uint8_t hour;
  uint8_t minute;
  float grams;
  bool enabled;
};

struct Config {
  char name[32] = "SmartFeed";
  char tz[32] = "WIB-7";
  ScheduleSlot schedule[MAX_SLOTS] = {{1, 7, 0, 30, true}, {2, 18, 0, 30, true}};
  uint8_t scheduleCount = 2;
  float defaultPortionG = 20;
  uint32_t maxOpenMs = 8000;
  uint16_t graceMin = 30;
  bool chime = true;
  float overshootG = 2;
  uint16_t hopperEmptyMm = 250;
  uint16_t hopperFullMm = 40;
  uint8_t lowPct = 15;
  float scaleFactor = 420.0f;
  int32_t scaleOffset = 0;
  uint16_t ecoSampleMin = 15;
  uint16_t oledTimeoutS = 60;
  bool bleInNormal = true;
  bool batteryPresent = false;   // false = powered from USB/adapter: no battery reading, no low-battery alert
  char otaRepo[64] = "nardaiv/SmartFeed";
  bool otaAutoCheck = true;
  bool cloudEnabled = false;
  char cloudUrl[96] = "https://cloud.petfeeder.example";
};

bool begin();                       // mount LittleFS (format on first failure), load config
Config config();                    // thread-safe copy
bool saveConfig(const Config& c);   // atomic: write .tmp, then rename
void configToJson(const Config& c, JsonObject o);
bool configFromJson(JsonVariantConst in, Config& c, String& err);
void factoryReset();                // wipe config, logs, NVS

uint16_t crc16(const uint8_t* data, size_t len);
String logPathForDay(uint32_t ts);
size_t usedPercent();
String wwwVersion();

// Iterates raw records with from <= ts < to across the daily files, skipping records with a bad CRC
// (torn writes after a power cut). Used by /api/logs, the BLE logs characteristic and the cloud backlog.
class LogReader {
 public:
  LogReader(uint32_t from, uint32_t to);
  bool next(LogRecord& out);

 private:
  uint32_t from_, to_, day_;
  fs::File file_;
};

bool recordValid(const LogRecord& r);
void recordToJson(const LogRecord& r, JsonObject o);   // LogRecord JSON shape from protocol.md §1

void startTask();                   // TaskStorage
void drain();                       // synchronously write everything queued (before deep sleep)

}  // namespace storage
