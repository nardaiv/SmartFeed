#pragma once
// Shared state between FreeRTOS tasks (course topic 3).
//  - Status: latest values, protected by a mutex (app::snapshot / app::update)
//  - feedQueue: feed requests from any source (button, schedule, web, BLE, cloud)
//  - eventQueue: things that happened -> logged + fanned out to listeners (WS, BLE, cloud)
//  - logQueue: raw sensor records -> TaskStorage
#include <Arduino.h>
#include <functional>
#include <freertos/FreeRTOS.h>
#include <freertos/queue.h>
#include <freertos/semphr.h>

enum class PowerMode : uint8_t { Setup, Normal, Eco, Safe };
enum class FeederState : uint8_t { Idle, Prechime, Opening, Dispensing, Closing, Settle, Fault };
enum class FeedSource : uint8_t { Schedule, Button, Web, Ble, Cloud };
enum class EventType : uint8_t {
  FeedStart, FeedDone, FeedFault, FeedMissed, FeedInterrupted,
  LowFood, BatteryLow, ModeChanged, TimeSynced, Reset,
  OtaStarted, OtaDone, OtaFailed, ConfigChanged
};
enum class LinkState : uint8_t { Off, Connecting, Up };

struct FeedRequest {
  float grams;        // <= 0 means "use default portion"
  FeedSource source;
  uint8_t slot;       // schedule slot id, 0 = manual
};

struct AppEvent {
  uint32_t ts;
  EventType type;
  FeedSource source;
  float a;            // meaning depends on type (e.g. target_g)
  float b;            // e.g. dispensed_g
  int32_t code;       // e.g. fault reason / reset reason / mode
};

// Raw log record: exactly 16 bytes on flash (plan.md §6.4)
enum class RecordType : uint8_t { Sample = 0, Feed = 1, Event = 2 };
enum RecordFlags : uint8_t { REC_UNSYNCED = 1 << 0, REC_ECO = 1 << 1, REC_ESTIMATED = 1 << 2 };
struct __attribute__((packed)) LogRecord {
  uint32_t ts;
  int32_t bowl_mg;
  uint16_t hopper_mm;
  uint16_t vbat_mv;
  uint8_t type;
  uint8_t flags;
  uint16_t crc16;
};
static_assert(sizeof(LogRecord) == 16, "LogRecord must be 16 bytes");

struct Status {
  float bowlG = 0;
  uint8_t hopperPct = 0;
  uint16_t hopperMm = 0;
  uint16_t vbatMv = 0;
  FeederState feeder = FeederState::Idle;
  PowerMode mode = PowerMode::Normal;
  bool timeSynced = false;
  LinkState wifi = LinkState::Off;
  LinkState ble = LinkState::Off;
  LinkState cloud = LinkState::Off;
  int8_t rssi = 0;
  uint32_t nextFeedTs = 0;
  uint8_t nextFeedSlot = 0;
  float nextFeedG = 0;
  char ip[16] = "";
};

namespace app {

extern QueueHandle_t feedQueue;
extern QueueHandle_t eventQueue;
extern QueueHandle_t logQueue;

using EventListener = std::function<void(const AppEvent&)>;

void begin();
Status snapshot();
void update(const std::function<void(Status&)>& fn);

bool requestFeed(float grams, FeedSource src, uint8_t slot = 0);
void postEvent(EventType t, FeedSource src = FeedSource::Schedule, float a = 0, float b = 0, int32_t code = 0);
void postRecord(const LogRecord& r);

// Listeners are called from TaskStorage after an event is persisted. Must not block.
void addEventListener(EventListener fn);
void dispatchEvent(const AppEvent& e);

const char* toString(PowerMode m);
const char* toString(FeederState s);
const char* toString(FeedSource s);
const char* toString(EventType t);
const char* toString(LinkState s);

}  // namespace app
