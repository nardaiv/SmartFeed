#pragma once
// TaskFeederControl: schedule + feeding state machine (plan.md §6.2).
#include <Arduino.h>

namespace feeder {

void begin();                 // closes the gate, handles an interrupted feed from before a reset
void startTask();
TaskHandle_t handle();
bool idle();                  // no feed running and none queued
// Moves the gate on request, for checking the servo and linkage without feeding: "open" (3 s, then it closes
// itself), "close", or "sweep" (open and close twice). Runs in the feeder task. false = not idle or a bad action.
bool servoTest(const char* action);
// Next enabled schedule slot after `now` (UTC epoch). Returns 0 if none.
uint32_t nextFeed(uint32_t now, uint8_t& slot, float& grams);

}  // namespace feeder
