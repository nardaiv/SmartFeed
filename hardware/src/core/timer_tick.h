#pragma once
// 100 ms hardware timer ISR (course topic 2: periodic interrupt).
//  - deterministic tick counter
//  - motor safety timeout (jam / over-dispense) that fires even if a task hangs
//  - wakes the sensor + feeder tasks via task notifications (no blocking in ISR)
#include <Arduino.h>

namespace tick {

void begin(TaskHandle_t sensorTask, TaskHandle_t feederTask);
uint32_t count();

// Safety timeout for the gate. Armed by the feeder before opening.
void armGateTimeout(uint32_t ms);
void disarmGateTimeout();
bool gateTimedOut();

}  // namespace tick
