#pragma once
// SSD1306 128x64 I2C OLED via U8g2 (course topic 6: local GUI).
#include <Arduino.h>

#include "core/app_state.h"

namespace display {

enum class Screen : uint8_t { Home, Detail, Network, Setup, Message, Ota, Passkey };

struct SetupInfo {
  char ssid[33];
  char pass[17];
  char bleName[24];
};

void begin();                                  // Wire must already be started
void render(Screen screen, const Status& s);
void showSetup(const SetupInfo& info, bool qrPage);  // text page / Wi-Fi QR page (GUI alternates them)
void showMessage(const char* line1, const char* line2 = nullptr);
void showPasskey(uint32_t passkey);
void showOtaProgress(uint8_t pct);
void sleep(bool on);                           // OLED panel off/on (µA in sleep)

}  // namespace display
