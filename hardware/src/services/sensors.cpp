#include "sensors.h"

#include <time.h>

#include "app_config.h"
#include "core/app_state.h"
#include "core/timer_tick.h"
#include "core/watchdog.h"
#include "drivers/button.h"
#include "drivers/scale.h"
#include "drivers/ultrasonic.h"
#include "pins.h"
#include "services/ble_service.h"
#include "services/gui.h"
#include "services/power_manager.h"
#include "services/storage.h"
#include "services/timekeeper.h"

namespace sensors {

static TaskHandle_t s_task = nullptr;
static volatile bool s_force = false;
static volatile bool s_fresh = false;
static float s_lastLoggedG = -1000;
static uint32_t s_lastLoggedTs = 0;
static bool s_lowFoodReported = false;
static bool s_batteryLowReported = false;

static void handleGesture(button::Gesture g) {
  switch (g) {
    case button::Gesture::Short:
      gui::onButtonActivity(true);
      ble::openPairing();
      break;
    case button::Gesture::Feed: gui::onButtonActivity(false); app::requestFeed(0, FeedSource::Button); break;
    case button::Gesture::ModeToggle: power::requestToggle(); break;
    case button::Gesture::Setup: power::requestMode(PowerMode::Setup); break;
    case button::Gesture::None: break;
  }
}

static void sampleSlow() {
  storage::Config c = storage::config();
  uint16_t mm = ultrasonic::readMm(3);
  uint8_t pct = ultrasonic::toPercent(mm, c.hopperEmptyMm, c.hopperFullMm);
  // With no battery (USB or adapter) the divider reads ~0 or 5 V: don't read it, don't report it.
  uint16_t vbat = c.batteryPresent ? analogReadMilliVolts(pins::VBAT_ADC) * 2 : 0;  // 100k/100k divider
  app::update([&](Status& s) {
    s.hopperMm = mm;
    s.hopperPct = pct;
    s.vbatMv = vbat;
    s.batteryPresent = c.batteryPresent;
  });

  if (mm && pct < c.lowPct && !s_lowFoodReported) {
    app::postEvent(EventType::LowFood, FeedSource::Schedule, pct);
    s_lowFoodReported = true;
  } else if (pct >= c.lowPct + 5) {
    s_lowFoodReported = false;  // hysteresis
  }
  if (c.batteryPresent && vbat > 2500 && vbat < cfg::VBAT_LOW_MV && !s_batteryLowReported) {
    app::postEvent(EventType::BatteryLow, FeedSource::Schedule, vbat);
    s_batteryLowReported = true;
  }
}

static void maybeLog(float bowlG) {
  Status s = app::snapshot();
  uint32_t now = time(nullptr);
  bool changed = fabsf(bowlG - s_lastLoggedG) >= cfg::LOG_DELTA_G;
  bool stale = now - s_lastLoggedTs >= cfg::LOG_MAX_GAP_S;
  if (!(changed || stale || s_force) || !timekeeper::valid()) return;
  uint8_t flags = (timekeeper::synced() ? 0 : REC_UNSYNCED) | (s.mode == PowerMode::Eco ? REC_ECO : 0);
  LogRecord r{now, static_cast<int32_t>(bowlG * 1000), s.hopperMm, s.vbatMv,
              static_cast<uint8_t>(RecordType::Sample), flags, 0};
  app::postRecord(r);
  s_lastLoggedG = bowlG;
  s_lastLoggedTs = now;
  s_force = false;
}

static void task(void*) {
  wdt::subscribe();
  uint32_t slowCounter = cfg::ULTRASONIC_EVERY;  // do a slow sample on the first tick
  TickType_t last = xTaskGetTickCount();
  for (;;) {
    vTaskDelayUntil(&last, pdMS_TO_TICKS(cfg::SENSOR_LOOP_MS));
    wdt::feed();
    handleGesture(button::poll());

    // 100 ms tick from the hardware timer ISR = sampling flag
    if (ulTaskNotifyTake(pdTRUE, 0) == 0) continue;
    float g;
    if (scale::read(g)) app::update([g](Status& s) { s.bowlG = g; });
    if (++slowCounter >= cfg::ULTRASONIC_EVERY) {
      slowCounter = 0;
      sampleSlow();
      maybeLog(app::snapshot().bowlG);
      s_fresh = true;
    }
  }
}

void begin() {
  pinMode(pins::PERIPH_EN, OUTPUT);
  digitalWrite(pins::PERIPH_EN, LOW);  // power the 5 V peripherals
  analogReadResolution(12);
  button::begin();
  ultrasonic::begin();
  storage::Config c = storage::config();
  scale::begin(c.scaleFactor, c.scaleOffset);
}

void startTask() { xTaskCreatePinnedToCore(task, "sensors", 4096, nullptr, 4, &s_task, 1); }
TaskHandle_t handle() { return s_task; }
void forceRecord() { s_force = true; }
bool hasFreshSample() { return s_fresh; }

}  // namespace sensors
