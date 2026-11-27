#pragma once
// Common-cathode RGB LED with LEDC PWM dimming (course topic 4).
#include <Arduino.h>

#include "core/app_state.h"

namespace rgb {

void begin();
void set(uint8_t r, uint8_t g, uint8_t b);
// Called periodically by TaskGUI: picks a colour from status and "breathes" it.
void showStatus(const Status& s, bool lowFood);
void off();

}  // namespace rgb
