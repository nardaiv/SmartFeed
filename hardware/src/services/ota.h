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
// Target Www writes the web UI to LittleFS (/ota/www.html.gz.part, renamed on success) instead of flash.
enum class Target { Firmware, Www };
bool writeBegin(size_t size, const char* sha256Hex, Target target = Target::Firmware, const char* version = nullptr);
bool write(const uint8_t* data, size_t len);
// Verifies SHA-256 and the ECDSA signature (base64 DER, plan.md §15 R5), then firmware: sets the boot
// partition, www: swaps the file. Without a valid signature nothing changes.
bool writeEnd(const char* sigB64);
Target target();                    // of the open (or last) install
void writeAbort();
bool active();                      // a streaming install is open (BLE OTA can resume it)
size_t written();
bool matches(size_t size, const char* sha256Hex);  // same image as the open install?

}  // namespace ota
