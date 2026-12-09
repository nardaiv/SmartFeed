#pragma once
// Shared state between FreeRTOS tasks (course topic 3).
//  - Status: latest values, protected by a mutex (app::snapshot / app::update)
//  - feedQueue: feed requests from any source (button, schedule, web, BLE, cloud)
//  - eventQueue: things that happened -> logged + fanned out to listeners (WS, BLE, cloud)
//  - logQueue: raw sensor records -> TaskStorage
#include <Arduino.h>
#include <functional>
#include <feeder_core.h>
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

// LogRecord (16 bytes on flash) lives in lib/feeder_core so the native tests can use it.

struct Status {
  float bowlG = 0;
  uint8_t hopperPct = 0;
  uint16_t hopperMm = 0;
  uint16_t vbatMv = 0;            // 0 when no battery is configured
  bool batteryPresent = false;    // config power.battery: lets the apps say "no battery" instead of a made-up number
  float feedTargetG = 0;          // while a feed runs: the portion asked for, else 0
  float feedDispensedG = 0;       // while a feed runs: grams that reached the bowl so far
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
