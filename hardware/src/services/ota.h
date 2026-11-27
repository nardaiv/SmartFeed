#pragma once
// OTA from GitHub Releases (plan.md §6.7, Phase 8). BLE OTA (Phase 12) reuses writeBegin/write/end.
#include <ArduinoJson.h>

namespace ota {

int compareSemver(const char* a, const char* b);   // <0, 0, >0

bool checkAsync();                  // fetch manifest in a background task; result -> WS {"t":"ota"}
bool startAsync(bool firmware, bool www);
bool busy();
void lastCheck(JsonObject o);       // {current, latest, available, notes, checked_at}

// Streaming install used by BLE OTA and manual uploads.
bool writeBegin(size_t size, const char* sha256Hex);
bool write(const uint8_t* data, size_t len);
bool writeEnd();                    // verifies SHA-256, sets boot partition
void writeAbort();
bool active();                      // a streaming install is open (BLE OTA can resume it)
size_t written();
bool matches(size_t size, const char* sha256Hex);  // same image as the open install?

}  // namespace ota
