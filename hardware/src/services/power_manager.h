#pragma once
// TaskPower: SETUP / NORMAL / ECO / SAFE modes (plan.md §6.3).
//   NORMAL: Wi-Fi modem-sleep + BLE slow adverts (+ auto light sleep in the Phase 10 hybrid build)
//   ECO:    radios never started; deep sleep between wakes (DS3231 alarm, timer, button)
// Mode changes go through NVS + restart: simple and leaves no half-stopped radio stacks.
#include <Arduino.h>

#include "core/app_state.h"

namespace power {

PowerMode decideBootMode(bool crashLoop, bool hasWifiCredentials);
void begin(PowerMode mode);
void startTask();

bool updateOnProbation();           // new firmware not yet marked healthy: refuse ECO (R8)
void requestToggle();               // button: NORMAL <-> ECO
void requestMode(PowerMode m);      // API/BLE/button
void requestReboot();

}  // namespace power
