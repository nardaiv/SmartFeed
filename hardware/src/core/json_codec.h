#pragma once
// JSON encoders for the shared message formats (docs/protocol.md §1).
// Used by every transport: local HTTP/WS, BLE, cloud WS.
#include <ArduinoJson.h>

#include "core/app_state.h"

namespace codec {

void info(JsonObject o);
void status(JsonObject o, const Status& s);
void event(JsonObject o, const AppEvent& e);
// Envelope: {"t": type, "d": {...}}
String frame(const char* type, const std::function<void(JsonObject)>& fill);

}  // namespace codec
