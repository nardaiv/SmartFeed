#pragma once
// TaskNetwork: Wi-Fi STA / SoftAP (setup + fallback), captive DNS, mDNS, NTP; drives web, cloud, OTA loops.
#include <Arduino.h>

#include <functional>

#include "core/app_state.h"

namespace network {

bool hasCredentials();
bool saveCredentials(const char* ssid, const char* pass);
void begin(PowerMode mode);
void startTask();
String scanJson();               // [{ssid, rssi, secure}], or "" while an async scan is running

// Provisioning (Phase 6): try the credentials first; save + reboot only if the feeder really joins.
// `report` gets JSON like {"state":"connecting|ok|fail","ip":"...","error":"..."} (called from a task).
using ProvisionReport = std::function<void(const String& json)>;
bool provisionAsync(const String& ssid, const String& pass, ProvisionReport report = nullptr);
String provisionStatusJson();    // last result, for clients that poll (the AP may hop channels)
const char* apSsid();
const char* apPass();

}  // namespace network
