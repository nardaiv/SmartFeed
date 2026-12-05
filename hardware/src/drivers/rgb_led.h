#pragma once
// Status light: three separate red / green / blue LEDs (not one RGB LED) with LEDC PWM dimming (course topic 4).
// The module keeps its name; set(r, g, b) is the brightness of the red, green and blue LED.
#include <Arduino.h>

#include "core/app_state.h"

namespace rgb {

void begin();
void set(uint8_t r, uint8_t g, uint8_t b);
// Called periodically by TaskGUI: picks which LED to light and how (solid / blink / breathe) from the status.
void showStatus(const Status& s, bool lowFood);
void off();

}  // namespace rgb
