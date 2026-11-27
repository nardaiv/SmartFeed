#include "rgb_led.h"

#include <math.h>

#include "pins.h"

namespace rgb {

void begin() {
  ledcAttach(pins::LED_R, 5000, 8);
  ledcAttach(pins::LED_G, 5000, 8);
  ledcAttach(pins::LED_B, 5000, 8);
  off();
}

void set(uint8_t r, uint8_t g, uint8_t b) {
  ledcWrite(pins::LED_R, r);
  ledcWrite(pins::LED_G, g);
  ledcWrite(pins::LED_B, b);
}

void off() { set(0, 0, 0); }

void showStatus(const Status& s, bool lowFood) {
  // Breathing brightness 10..100 % with a 3 s period.
  float phase = (millis() % 3000) / 3000.0f;
  float k = 0.1f + 0.9f * (0.5f - 0.5f * cosf(phase * 2 * PI));
  uint8_t r = 0, g = 0, b = 0;

  if (s.feeder == FeederState::Fault)            { r = 255; }                  // red: fault
  else if (s.feeder != FeederState::Idle)        { b = 255; k = 1.0f; }        // blue: dispensing
  else if (s.mode == PowerMode::Setup)           { r = 160; b = 255; }         // purple: setup
  else if (lowFood)                              { r = 255; g = 120; }         // amber: low food
  else                                           { g = 255; k *= 0.3f; }       // dim green: ready

  set(r * k, g * k, b * k);
}

}  // namespace rgb
