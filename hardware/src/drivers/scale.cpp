#include "scale.h"

#include <HX711.h>

#include "pins.h"

namespace scale {

static HX711 s_hx;
static float s_filtered = 0;
static bool s_primed = false;

void begin(float factor, int32_t off) {
  s_hx.begin(pins::HX711_DOUT, pins::HX711_SCK);
  s_hx.set_scale(factor);
  s_hx.set_offset(off);
}

bool read(float& grams) {
  if (!s_hx.is_ready()) return false;
  float g = s_hx.get_units(1);
  // Simple exponential filter; feeding logic wants responsiveness, so alpha is high.
  s_filtered = s_primed ? (0.6f * g + 0.4f * s_filtered) : g;
  s_primed = true;
  grams = s_filtered;
  return true;
}

void tare() {
  s_hx.tare(10);
  s_primed = false;
}

float calibrate(float knownGrams) {
  // Call with the known weight on the (tared) platform.
  long raw = s_hx.get_value(10);
  float factor = raw / knownGrams;
  s_hx.set_scale(factor);
  return factor;
}

int32_t offset() { return s_hx.get_offset(); }
void powerDown() { s_hx.power_down(); }
void powerUp() { s_hx.power_up(); }

}  // namespace scale
