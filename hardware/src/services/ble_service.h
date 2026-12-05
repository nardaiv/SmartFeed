#pragma once
// BLE GATT peripheral via NimBLE (docs/protocol.md §4, Phase 9 + BLE OTA Phase 12).
#include <Arduino.h>

#include "core/app_state.h"

namespace ble {

void begin(PowerMode mode, const char* name);
void loop();          // status notify at 1 Hz while connected
void stop();
void openPairing();   // short button press: a new phone may pair for 2 minutes (R1)

}  // namespace ble
