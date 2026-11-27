#include "ultrasonic.h"

#include <algorithm>

#include "pins.h"

namespace ultrasonic {

void begin() {
  pinMode(pins::US_TRIG, OUTPUT);
  digitalWrite(pins::US_TRIG, LOW);
  pinMode(pins::US_ECHO, INPUT);
}

static uint16_t readOnce() {
  digitalWrite(pins::US_TRIG, LOW);
  delayMicroseconds(2);
  digitalWrite(pins::US_TRIG, HIGH);
  delayMicroseconds(10);
  digitalWrite(pins::US_TRIG, LOW);
  unsigned long us = pulseIn(pins::US_ECHO, HIGH, 30000);  // 30 ms timeout ≈ 5 m
  if (us == 0) return 0;
  return static_cast<uint16_t>(us * 0.343f / 2.0f);       // speed of sound 343 m/s
}

uint16_t readMm(uint8_t samples) {
  uint16_t buf[9];
  samples = std::min<uint8_t>(samples, 9);
  uint8_t n = 0;
  for (uint8_t i = 0; i < samples; i++) {
    uint16_t v = readOnce();
    if (v) buf[n++] = v;
    delay(10);  // let echoes die down
  }
  if (n == 0) return 0;
  std::sort(buf, buf + n);
  return buf[n / 2];
}

uint8_t toPercent(uint16_t mm, uint16_t emptyMm, uint16_t fullMm) {
  if (mm == 0 || emptyMm <= fullMm) return 0;
  if (mm <= fullMm) return 100;
  if (mm >= emptyMm) return 0;
  return static_cast<uint8_t>(100.0f * (emptyMm - mm) / (emptyMm - fullMm));
}

}  // namespace ultrasonic
