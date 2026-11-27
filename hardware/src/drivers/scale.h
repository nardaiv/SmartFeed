#pragma once
// HX711 + 5 kg load cell: bowl weight in grams.
#include <Arduino.h>

namespace scale {

void begin(float factor, int32_t offset);
bool read(float& grams);            // non-blocking: false if HX711 not ready
void tare();                        // zero with the current load
float calibrate(float knownGrams);  // returns the new factor (store it in config)
int32_t offset();
void powerDown();
void powerUp();

}  // namespace scale
