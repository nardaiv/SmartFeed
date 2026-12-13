// ESP32-S3 SmartFeed: boot sequence.
// See plan.md (phases) and docs/architecture.md (how the parts fit together).
//
// Order matters:
//   1. classify the reset (watchdog layer), drive the gate CLOSED
//   2. mount storage, restore time
//   3. decide the power mode (SETUP / NORMAL / ECO / SAFE)
//   4. start the core tasks (always): sensors, feeder, gui, storage, power
//   5. start radios only in SETUP / NORMAL / SAFE: Wi-Fi + web + BLE (+ cloud once paired)
#include <Arduino.h>
#include <Wire.h>
#include <esp_heap_caps.h>
#include <mbedtls/platform.h>

#include "app_config.h"
#include "core/app_state.h"
#include "core/timer_tick.h"
#include "core/watchdog.h"
#include "drivers/buzzer.h"
#include "drivers/rtc_clock.h"
#include "pins.h"
#include "services/ble_service.h"
#include "services/feeder.h"
#include "services/gui.h"
#include "services/network.h"
#include "services/power_manager.h"
#include "services/sensors.h"
#include "services/storage.h"
#include "services/timekeeper.h"

// The core is built to keep TLS buffers in internal RAM, which is too scarce next to Wi-Fi and BLE: HTTPS then
// fails with mbedtls -0x7F00 (out of memory) and no update can be checked or downloaded. Use PSRAM first.
static void* tlsCalloc(size_t n, size_t size) {
  return heap_caps_calloc_prefer(n, size, 2, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT, MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT);
}

void setup() {
  mbedtls_platform_set_calloc_free(tlsCalloc, heap_caps_free);  // before anything opens a TLS connection
  Serial.begin(115200);
  wdt::recordBoot();
  app::begin();

  feeder::begin();  // gate CLOSED before anything else can go wrong
  Wire.begin(pins::I2C_SDA, pins::I2C_SCL, 400000);
  rtcclock::begin();
  buzzer::begin();

  storage::begin();
  storage::Config cfgNow = storage::config();
  timekeeper::begin(cfgNow.tz);
  buzzer::setEnabled(cfgNow.chime);

  PowerMode mode = power::decideBootMode(wdt::inCrashLoop(), network::hasCredentials());
  power::begin(mode);
  log_i("FW %s booting in %s mode", FW_VERSION, app::toString(mode));

  if (wdt::resetReason() != ESP_RST_DEEPSLEEP) {
    app::postEvent(EventType::Reset, FeedSource::Schedule, 0, 0, static_cast<int32_t>(wdt::resetReason()));
  }

  wdt::begin();
  sensors::begin();
  gui::begin();

  storage::startTask();
  sensors::startTask();
  feeder::startTask();
  gui::startTask();
  tick::begin(sensors::handle(), feeder::handle());  // 100 ms ISR drives sampling + safety
  power::startTask();

  if (mode != PowerMode::Eco) {
    network::begin(mode);
    storage::Config c = storage::config();
    if (mode != PowerMode::Normal || c.bleInNormal) ble::begin(mode, network::apSsid());
    network::startTask();
  }
}

void loop() {
  // Everything runs in FreeRTOS tasks; free the Arduino loop task's stack.
  vTaskDelete(nullptr);
}
