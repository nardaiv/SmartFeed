#include "power_manager.h"

#include <Preferences.h>
#include <WiFi.h>
#include <driver/rtc_io.h>
#include <esp_ota_ops.h>
#include <esp_sleep.h>
#include <esp_wifi.h>
#include <time.h>

#include "app_config.h"
#include "core/watchdog.h"
#include "drivers/button.h"
#include "drivers/buzzer.h"
#include "drivers/display.h"
#include "drivers/gate_servo.h"
#include "drivers/rgb_led.h"
#include "drivers/rtc_clock.h"
#include "drivers/scale.h"
#include "pins.h"
#include "services/feeder.h"
#include "services/gui.h"
#include "services/local_auth.h"
#include "services/sensors.h"
#include "services/storage.h"
#include "services/timekeeper.h"

namespace power {

enum class Request : uint8_t { None, Toggle, Normal, Eco, Setup, Reboot };

static PowerMode s_mode = PowerMode::Normal;
static volatile Request s_request = Request::None;

static void saveMode(PowerMode m) {
  Preferences p;
  p.begin("power", false);
  p.putUChar("mode", static_cast<uint8_t>(m));
  p.end();
}

PowerMode decideBootMode(bool crashLoop, bool hasWifiCredentials) {
  if (crashLoop) return PowerMode::Safe;
  Preferences p;
  p.begin("power", true);
  auto saved = static_cast<PowerMode>(p.getUChar("mode", static_cast<uint8_t>(PowerMode::Normal)));
  p.end();
  if (saved == PowerMode::Setup) return PowerMode::Setup;
  if (!hasWifiCredentials && saved != PowerMode::Eco) return PowerMode::Setup;  // first boot
  return saved == PowerMode::Eco ? PowerMode::Eco : PowerMode::Normal;
}

void begin(PowerMode mode) {
  s_mode = mode;
  // Undo the deep-sleep pin hold on PERIPH_EN from the previous sleep.
  gpio_hold_dis(pins::PERIPH_EN);
  gpio_deep_sleep_hold_dis();
  app::update([mode](Status& s) { s.mode = mode; });
  if (mode == PowerMode::Normal) {
    // Modem-sleep: radio sleeps between AP beacons (Wi-Fi started by network::begin).
    // Auto light sleep (esp_pm_configure + tickless idle) arrives with the Phase 10 hybrid build.
  }
}

static volatile bool s_healthy = false;

// True while a freshly installed image is still on probation (plan.md §15 R8). Sleeping now would reboot
// before the health mark, and the bootloader would roll back to the old firmware.
bool updateOnProbation() {
  if (s_healthy) return false;
  esp_ota_img_states_t st;
  return esp_ota_get_state_partition(esp_ota_get_running_partition(), &st) == ESP_OK &&
         st == ESP_OTA_IMG_PENDING_VERIFY;
}

void requestToggle() { s_request = Request::Toggle; }
void requestReboot() { s_request = Request::Reboot; }
void requestMode(PowerMode m) {
  s_request = m == PowerMode::Eco ? Request::Eco : m == PowerMode::Setup ? Request::Setup : Request::Normal;
}

// ---------------------------------------------------------- deep sleep ---

static void enterDeepSleep() {
  storage::Config c = storage::config();

  // Never sleep with the button held: ext1 ANY_LOW would wake us immediately.
  while (button::isHeld() || digitalRead(pins::BTN) == LOW) delay(20);

  storage::drain();
  timekeeper::snapshot();

  uint64_t sleepUs = static_cast<uint64_t>(c.ecoSampleMin) * 60ULL * 1000000ULL;
  if (timekeeper::valid()) {
    uint8_t slot;
    float grams;
    uint32_t now = time(nullptr);
    uint32_t next = feeder::nextFeed(now, slot, grams);
    if (next) {
      rtcclock::setAlarmUtc(next);  // exact wake at feed time via DS3231 INT
      // Fallback if no DS3231 is fitted: also wake by timer at the feed time.
      if (!rtcclock::present() && (next - now) * 1000000ULL < sleepUs) sleepUs = (next - now) * 1000000ULL;
    }
  }

  display::sleep(true);
  rgb::off();
  gate::relax();
  scale::powerDown();
  digitalWrite(pins::PERIPH_EN, HIGH);  // cut 5 V peripherals
  gpio_hold_en(pins::PERIPH_EN);
  gpio_deep_sleep_hold_en();

  rtc_gpio_pullup_en(pins::BTN);
  rtc_gpio_pulldown_dis(pins::BTN);
  rtc_gpio_pullup_en(pins::RTC_INT);
  rtc_gpio_pulldown_dis(pins::RTC_INT);
  esp_sleep_enable_ext1_wakeup(pins::WAKE_MASK, ESP_EXT1_WAKEUP_ANY_LOW);
  esp_sleep_enable_timer_wakeup(sleepUs);
  log_i("deep sleep for up to %llu s", sleepUs / 1000000ULL);
  Serial.flush();
  esp_deep_sleep_start();
}

static void waitUntil(const std::function<bool()>& cond, uint32_t timeoutMs) {
  uint32_t start = millis();
  while (!cond() && millis() - start < timeoutMs) {
    wdt::feed();
    vTaskDelay(pdMS_TO_TICKS(50));
  }
}

// One ECO wake: figure out why we woke, do the work, go back to sleep.
static void ecoCycle() {
  esp_sleep_wakeup_cause_t cause = esp_sleep_get_wakeup_cause();
  uint64_t ext1 = cause == ESP_SLEEP_WAKEUP_EXT1 ? esp_sleep_get_ext1_wakeup_status() : 0;
  bool byButton = ext1 & (1ULL << pins::BTN);
  bool byAlarm = ext1 & (1ULL << pins::RTC_INT);
  if (byAlarm) rtcclock::clearAlarm();

  sensors::forceRecord();
  waitUntil([] { return sensors::hasFreshSample(); }, 3000);

  if (byButton) {
    // Show status for 10 s; a long press during this window switches to NORMAL.
    gui::onButtonActivity(false);
    uint32_t start = millis();
    while (millis() - start < 10000) {
      wdt::feed();
      if (s_request != Request::None) return;  // handled by the task loop
      vTaskDelay(pdMS_TO_TICKS(50));
    }
  }
  // Scheduled feed (if due) is triggered by feeder's own schedule check; wait for it to finish.
  vTaskDelay(pdMS_TO_TICKS(1500));
  waitUntil([] { return feeder::idle(); }, 30000);
  enterDeepSleep();
}

static void apply(Request r) {
  switch (r) {
    case Request::Toggle:
      apply(s_mode == PowerMode::Eco ? Request::Normal : Request::Eco);
      return;
    case Request::Eco:
      if (s_mode == PowerMode::Eco) return;
      if (updateOnProbation()) {
        gui::message("Just updated", "ECO in a minute", 2500);
        return;
      }
      saveMode(PowerMode::Eco);
      app::postEvent(EventType::ModeChanged, FeedSource::Button, 0, 0, static_cast<int32_t>(PowerMode::Eco));
      buzzer::play(buzzer::Pattern::ModeEco);
      gui::message("ECO mode", "WiFi+BT off", 2000);
      vTaskDelay(pdMS_TO_TICKS(2000));  // let the event reach the cloud/WS listeners
      WiFi.mode(WIFI_OFF);
      enterDeepSleep();
      return;
    case Request::Normal:
      saveMode(PowerMode::Normal);
      buzzer::play(buzzer::Pattern::ModeNormal);
      gui::message("NORMAL mode", "starting WiFi+BT", 1500);
      vTaskDelay(pdMS_TO_TICKS(1500));
      storage::drain();
      ESP.restart();
      return;
    case Request::Setup:
      // Only reachable with the physical 10 s button hold, which proves physical access, so this is
      // also the "forgot my PIN" recovery path.
      localauth::setPin("");
      saveMode(PowerMode::Setup);
      gui::message("SETUP mode", "restarting...", 1500);
      vTaskDelay(pdMS_TO_TICKS(1500));
      storage::drain();
      ESP.restart();
      return;
    case Request::Reboot:
      storage::drain();
      vTaskDelay(pdMS_TO_TICKS(500));
      ESP.restart();
      return;
    case Request::None:
      return;
  }
}

static void task(void*) {
  wdt::subscribe();
  if (s_mode == PowerMode::Eco) ecoCycle();
  uint32_t bootMs = millis();
  bool healthy = false;
  for (;;) {
    wdt::feed();
    Request r = s_request;
    if (r != Request::None) {
      s_request = Request::None;
      apply(r);
      if (s_mode == PowerMode::Eco) ecoCycle();  // e.g. button wake that didn't switch mode
    }
    if (!healthy && millis() - bootMs > cfg::HEALTHY_AFTER_MS) {
      healthy = true;
      s_healthy = true;
      wdt::markHealthy();
      // OTA health check passed: keep this image (cancels bootloader rollback, plan.md §6.6).
      esp_ota_mark_app_valid_cancel_rollback();
    }
    vTaskDelay(pdMS_TO_TICKS(100));
  }
}

void startTask() { xTaskCreatePinnedToCore(task, "power", 4096, nullptr, 3, nullptr, 1); }

}  // namespace power
