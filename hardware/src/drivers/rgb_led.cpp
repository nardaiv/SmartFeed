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

// Three separate single-colour LEDs (red, green, blue) on LED_R / LED_G / LED_B, each through a 220 ohm
// resistor to GND. Colours can't be mixed, so the status is shown by WHICH LED is lit and HOW:
//   Fault        red, solid
//   Low food     red, short blink every 1.5 s
//   Dispensing   blue, solid
//   Setup mode   blue, 1 Hz blink (on/off 0.5 s)
//   Ready        green, slow breathing
void showStatus(const Status& s, bool lowFood) {
  uint32_t ms = millis();
  uint8_t r = 0, g = 0, b = 0;

  if (s.feeder == FeederState::Fault)            { r = 255; }                                   // red solid
  else if (s.feeder != FeederState::Idle)        { b = 255; }                                   // blue solid
  else if (s.mode == PowerMode::Setup)           { b = (ms % 1000) < 500 ? 255 : 0; }           // blue blink
  else if (lowFood)                              { r = (ms % 1500) < 250 ? 255 : 0; }           // red short blink
  else {                                                                                        // green breathing
    float phase = (ms % 3000) / 3000.0f;
    float k = 0.1f + 0.9f * (0.5f - 0.5f * cosf(phase * 2 * PI));
    g = (uint8_t)(255 * k * 0.3f);
  }
  set(r, g, b);
}

}  // namespace rgb
