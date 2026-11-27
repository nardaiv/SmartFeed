#pragma once
// TaskSensors: HX711 (every tick), HC-SR04 + battery (1 Hz), button (20 ms). Writes AppState + raw log.
#include <Arduino.h>

namespace sensors {

void begin();
void startTask();
TaskHandle_t handle();
void forceRecord();         // log the next sample regardless of change (ECO wake)
bool hasFreshSample();      // at least one full sample since boot (ECO cycle waits for it)

}  // namespace sensors
