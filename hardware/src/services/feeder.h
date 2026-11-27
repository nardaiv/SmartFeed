#pragma once
// TaskFeederControl: schedule + feeding state machine (plan.md §6.2).
#include <Arduino.h>

namespace feeder {

void begin();                 // closes the gate, handles an interrupted feed from before a reset
void startTask();
TaskHandle_t handle();
bool idle();                  // no feed running and none queued
// Next enabled schedule slot after `now` (UTC epoch). Returns 0 if none.
uint32_t nextFeed(uint32_t now, uint8_t& slot, float& grams);

}  // namespace feeder
