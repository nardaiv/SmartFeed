#pragma once
// Robustness layer (plan.md §6.6): task watchdog, reset-reason tracking, crash-loop detection.
#include <Arduino.h>
#include <esp_system.h>

namespace wdt {

// Call first thing in setup(): classifies the reset and updates the crash counter.
void recordBoot();
esp_reset_reason_t resetReason();
const char* resetReasonStr(esp_reset_reason_t r);
bool inCrashLoop();          // >= CRASH_LOOP_LIMIT abnormal resets in a row -> SAFE mode

void begin();                // configure task WDT (8 s, panic on timeout)
void subscribe();            // call at the top of each task loop function
void feed();                 // call once per task loop iteration
void markHealthy();          // after HEALTHY_AFTER_MS of normal running: clear crash counter

}  // namespace wdt
