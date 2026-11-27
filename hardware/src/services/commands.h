#pragma once
// One command dispatcher for every transport (web, BLE, cloud): docs/protocol.md §1 "Commands".
#include <ArduinoJson.h>

#include "core/app_state.h"

namespace commands {

// cmd = {"id": "...", "cmd": "feed", "args": {...}}; fills ack = {"id","ok","error"}.
// `local` = request came over LAN/BLE (some commands are refused remotely).
void execute(JsonVariantConst cmd, FeedSource src, bool local, JsonObject ack);

}  // namespace commands
