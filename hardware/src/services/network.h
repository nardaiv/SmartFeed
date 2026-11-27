#pragma once
// TaskNetwork: Wi-Fi STA / SoftAP (setup + fallback), captive DNS, mDNS, NTP; drives web, cloud, OTA loops.
#include <Arduino.h>

#include "core/app_state.h"

namespace network {

bool hasCredentials();
bool saveCredentials(const char* ssid, const char* pass);
void begin(PowerMode mode);
void startTask();
String scanJson();               // [{ssid, rssi, secure}]
const char* apSsid();
const char* apPass();

}  // namespace network
