#pragma once
// MG90S sliding gate driven by a 50 Hz LEDC PWM signal (course topic 4).
#include <Arduino.h>

namespace gate {

void begin();
void setAngle(float deg);
void open();
void close();
void relax();      // stop pulses: no jitter/current while closed
bool isOpen();
void wiggle();     // small back-and-forth to clear a jam

}  // namespace gate
