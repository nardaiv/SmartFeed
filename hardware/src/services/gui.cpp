#include "gui.h"

#include "app_config.h"
#include "core/app_state.h"
#include "core/watchdog.h"
#include "drivers/display.h"
#include "drivers/rgb_led.h"
#include "services/storage.h"

namespace gui {

static display::Screen s_screen = display::Screen::Home;
static uint32_t s_lastActivity = 0;
static bool s_asleep = false;
static char s_msg1[24] = "", s_msg2[32] = "";
static uint32_t s_msgUntil = 0;
static volatile int s_otaPct = -1;
static volatile uint32_t s_passkey = 0;
static volatile bool s_showPasskey = false;
static display::SetupInfo s_setup{};
static bool s_hasSetup = false;

void begin() {
  display::begin();
  rgb::begin();
  s_lastActivity = millis();
}

void onButtonActivity(bool nextScreen) {
  s_lastActivity = millis();
  if (s_asleep) {  // first press only wakes the screen
    s_asleep = false;
    display::sleep(false);
    return;
  }
  if (nextScreen) {
    s_screen = static_cast<display::Screen>((static_cast<uint8_t>(s_screen) + 1) % 3);  // Home/Detail/Network
  }
}

void message(const char* l1, const char* l2, uint32_t ms) {
  strlcpy(s_msg1, l1, sizeof s_msg1);
  strlcpy(s_msg2, l2 ? l2 : "", sizeof s_msg2);
  s_msgUntil = millis() + ms;
  s_lastActivity = millis();
}

void otaProgress(int pct) { s_otaPct = pct; }

void passkey(uint32_t key, bool show) {
  s_passkey = key;
  s_showPasskey = show;
  s_lastActivity = millis();
}

void setupInfo(const char* ssid, const char* pass, const char* bleName) {
  strlcpy(s_setup.ssid, ssid, sizeof s_setup.ssid);
  strlcpy(s_setup.pass, pass, sizeof s_setup.pass);
  strlcpy(s_setup.bleName, bleName, sizeof s_setup.bleName);
  s_hasSetup = true;
}

static void task(void*) {
  wdt::subscribe();
  for (;;) {
    vTaskDelay(pdMS_TO_TICKS(cfg::GUI_PERIOD_MS));
    wdt::feed();
    Status s = app::snapshot();
    storage::Config c = storage::config();
    rgb::showStatus(s, s.hopperMm && s.hopperPct < c.lowPct);

    // Screen timeout (not in SETUP, during feeding, or while an overlay is shown)
    bool busy = s.feeder != FeederState::Idle || s.mode == PowerMode::Setup || s_otaPct >= 0 || s_showPasskey;
    if (busy) s_lastActivity = millis();
    if (!s_asleep && c.oledTimeoutS && millis() - s_lastActivity > c.oledTimeoutS * 1000UL) {
      s_asleep = true;
      display::sleep(true);
    }
    if (s_asleep) continue;

    if (s_otaPct >= 0) display::showOtaProgress(s_otaPct);
    else if (s_showPasskey) display::showPasskey(s_passkey);
    else if (millis() < s_msgUntil) display::showMessage(s_msg1, s_msg2);
    else if (s.mode == PowerMode::Setup && s_hasSetup) display::showSetup(s_setup, (millis() / 4000) % 2 == 1);
    else display::render(s_screen, s);
  }
}

void startTask() { xTaskCreatePinnedToCore(task, "gui", 4096, nullptr, 2, nullptr, 1); }

}  // namespace gui
