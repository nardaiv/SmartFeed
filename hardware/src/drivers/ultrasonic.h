#pragma once
// HC-SR04: hopper food level. Echo pulse width measured with micros() (course topic 1).
#include <Arduino.h>

namespace ultrasonic {

void begin();
// Median of `samples` readings. Returns 0 on timeout.
uint16_t readMm(uint8_t samples = 5);
// Converts distance to fill percentage using calibration distances.
uint8_t toPercent(uint16_t mm, uint16_t emptyMm, uint16_t fullMm);

}  // namespace ultrasonic
