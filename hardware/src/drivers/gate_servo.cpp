#include "gate_servo.h"

#include "app_config.h"
#include "pins.h"

namespace gate {

static constexpr uint32_t FREQ = 50;          // 20 ms period
static constexpr uint8_t RES_BITS = 14;
static constexpr uint32_t MAX_DUTY = (1u << RES_BITS) - 1;
static bool s_open = false;

void begin() {
  ledcAttach(pins::SERVO, FREQ, RES_BITS);
  close();
}

void setAngle(float deg) {
  deg = constrain(deg, 0.0f, 180.0f);
  float us = cfg::SERVO_MIN_US + (cfg::SERVO_MAX_US - cfg::SERVO_MIN_US) * (deg / 180.0f);
  uint32_t duty = static_cast<uint32_t>(us / 20000.0f * MAX_DUTY);
  ledcWrite(pins::SERVO, duty);
}

void open() {
  setAngle(cfg::GATE_OPEN_DEG);
  s_open = true;
}

void close() {
  setAngle(cfg::GATE_CLOSED_DEG);
  s_open = false;
}

void relax() { ledcWrite(pins::SERVO, 0); }

bool isOpen() { return s_open; }

void wiggle() {
  for (int i = 0; i < 3; i++) {
    setAngle(cfg::GATE_OPEN_DEG * 0.5f);
    delay(150);
    setAngle(cfg::GATE_OPEN_DEG);
    delay(150);
  }
}

}  // namespace gate
