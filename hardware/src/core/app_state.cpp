#include "app_state.h"

#include <time.h>
#include <vector>

namespace app {

QueueHandle_t feedQueue = nullptr;
QueueHandle_t eventQueue = nullptr;
QueueHandle_t logQueue = nullptr;

static SemaphoreHandle_t s_mutex = nullptr;
static Status s_status;
static std::vector<EventListener> s_listeners;
static SemaphoreHandle_t s_listenerMutex = nullptr;

void begin() {
  s_mutex = xSemaphoreCreateMutex();
  s_listenerMutex = xSemaphoreCreateMutex();
  feedQueue = xQueueCreate(4, sizeof(FeedRequest));
  eventQueue = xQueueCreate(16, sizeof(AppEvent));
  logQueue = xQueueCreate(32, sizeof(LogRecord));
}

Status snapshot() {
  Status copy;
  xSemaphoreTake(s_mutex, portMAX_DELAY);
  copy = s_status;
  xSemaphoreGive(s_mutex);
  return copy;
}

void update(const std::function<void(Status&)>& fn) {
  xSemaphoreTake(s_mutex, portMAX_DELAY);
  fn(s_status);
  xSemaphoreGive(s_mutex);
}

bool requestFeed(float grams, FeedSource src, uint8_t slot) {
  FeedRequest r{grams, src, slot};
  return xQueueSend(feedQueue, &r, 0) == pdTRUE;
}

void postEvent(EventType t, FeedSource src, float a, float b, int32_t code) {
  AppEvent e{static_cast<uint32_t>(time(nullptr)), t, src, a, b, code};
  if (xQueueSend(eventQueue, &e, pdMS_TO_TICKS(10)) != pdTRUE) {
    log_w("eventQueue full, dropped %s", toString(t));
  }
}

void postRecord(const LogRecord& r) {
  if (xQueueSend(logQueue, &r, 0) != pdTRUE) log_w("logQueue full, dropped record");
}

void addEventListener(EventListener fn) {
  xSemaphoreTake(s_listenerMutex, portMAX_DELAY);
  s_listeners.push_back(std::move(fn));
  xSemaphoreGive(s_listenerMutex);
}

void dispatchEvent(const AppEvent& e) {
  xSemaphoreTake(s_listenerMutex, portMAX_DELAY);
  for (auto& l : s_listeners) l(e);
  xSemaphoreGive(s_listenerMutex);
}

const char* toString(PowerMode m) {
  switch (m) {
    case PowerMode::Setup: return "setup";
    case PowerMode::Normal: return "normal";
    case PowerMode::Eco: return "eco";
    case PowerMode::Safe: return "safe";
  }
  return "?";
}

const char* toString(FeederState s) {
  switch (s) {
    case FeederState::Idle: return "idle";
    case FeederState::Prechime: return "prechime";
    case FeederState::Opening: return "opening";
    case FeederState::Dispensing: return "dispensing";
    case FeederState::Closing: return "closing";
    case FeederState::Settle: return "settle";
    case FeederState::Fault: return "fault";
  }
  return "?";
}

const char* toString(FeedSource s) {
  switch (s) {
    case FeedSource::Schedule: return "schedule";
    case FeedSource::Button: return "button";
    case FeedSource::Web: return "web";
    case FeedSource::Ble: return "ble";
    case FeedSource::Cloud: return "cloud";
  }
  return "?";
}

const char* toString(EventType t) {
  switch (t) {
    case EventType::FeedStart: return "feed_start";
    case EventType::FeedDone: return "feed_done";
    case EventType::FeedFault: return "feed_fault";
    case EventType::FeedMissed: return "feed_missed";
    case EventType::FeedInterrupted: return "feed_interrupted";
    case EventType::LowFood: return "low_food";
    case EventType::BatteryLow: return "battery_low";
    case EventType::ModeChanged: return "mode_changed";
    case EventType::TimeSynced: return "time_synced";
    case EventType::Reset: return "reset";
    case EventType::OtaStarted: return "ota_started";
    case EventType::OtaDone: return "ota_done";
    case EventType::OtaFailed: return "ota_failed";
    case EventType::ConfigChanged: return "config_changed";
  }
  return "?";
}

const char* toString(LinkState s) {
  switch (s) {
    case LinkState::Off: return "off";
    case LinkState::Connecting: return "connecting";
    case LinkState::Up: return "up";
  }
  return "?";
}

}  // namespace app
