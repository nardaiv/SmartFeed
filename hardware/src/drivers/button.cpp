#include "button.h"

#include "drivers/buzzer.h"
#include "pins.h"

namespace button {

static constexpr uint32_t DEBOUNCE_MS = 30;
static constexpr uint32_t FEED_MS = 1000;
static constexpr uint32_t MODE_MS = 3000;
static constexpr uint32_t SETUP_MS = 10000;

static bool s_stable = false;      // true = pressed
static bool s_lastRaw = false;
static uint32_t s_changedAt = 0;
static uint32_t s_pressedAt = 0;
static uint8_t s_cuesGiven = 0;
static bool s_setupFired = false;

void begin() { pinMode(pins::BTN, INPUT_PULLUP); }

bool isHeld() { return s_stable; }

Gesture poll() {
  uint32_t now = millis();
  bool raw = digitalRead(pins::BTN) == LOW;
  if (raw != s_lastRaw) {
    s_lastRaw = raw;
    s_changedAt = now;
  }
  if (now - s_changedAt < DEBOUNCE_MS) return Gesture::None;

  if (raw && !s_stable) {  // pressed
    s_stable = true;
    s_pressedAt = now;
    s_cuesGiven = 0;
    s_setupFired = false;
    return Gesture::None;
  }

  if (s_stable && raw) {  // still held: give cues, fire setup at 10 s
    uint32_t held = now - s_pressedAt;
    if (s_cuesGiven == 0 && held >= FEED_MS) { buzzer::play(buzzer::Pattern::Tick); s_cuesGiven = 1; }
    if (s_cuesGiven == 1 && held >= MODE_MS) { buzzer::play(buzzer::Pattern::Tick); s_cuesGiven = 2; }
    if (!s_setupFired && held >= SETUP_MS) {
      buzzer::play(buzzer::Pattern::Alarm);
      s_setupFired = true;
      return Gesture::Setup;
    }
    return Gesture::None;
  }

  if (!raw && s_stable) {  // released
    s_stable = false;
    if (s_setupFired) return Gesture::None;
    uint32_t held = now - s_pressedAt;
    if (held >= MODE_MS) return Gesture::ModeToggle;
    if (held >= FEED_MS) return Gesture::Feed;
    return Gesture::Short;
  }
  return Gesture::None;
}

}  // namespace button
