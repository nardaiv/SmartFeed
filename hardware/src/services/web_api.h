#pragma once
// Local REST API + WebSocket + static React app from LittleFS (docs/protocol.md §2–3).
#include <Arduino.h>

#include "core/app_state.h"

namespace webapi {

void begin(PowerMode mode);
void loop();                               // 1 Hz status broadcast, client cleanup
void broadcast(const String& frame);       // to every /ws client

}  // namespace webapi
