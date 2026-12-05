#pragma once
// TaskGUI: OLED screens + status LEDs (red/green/blue) (course topic 6).
#include <Arduino.h>

namespace gui {

void begin();
void startTask();
void onButtonActivity(bool nextScreen);   // wakes the OLED; optionally cycles screens
void message(const char* l1, const char* l2, uint32_t ms);
void otaProgress(int pct);                // -1 = done/hide
void passkey(uint32_t key, bool show);
void setupInfo(const char* ssid, const char* pass, const char* bleName);

}  // namespace gui
