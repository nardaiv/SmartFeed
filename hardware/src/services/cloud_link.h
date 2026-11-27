#pragma once
// Optional cloud link (Phase 14): outbound WSS to the Go server; works behind NAT/CGNAT.
#include <Arduino.h>

namespace cloud {

void begin();                                   // no-op unless enabled + paired
void loop();
void stop();
bool claim(const String& serverUrl, const String& code, String& err);  // pairing with a 6-digit code
bool paired();

}  // namespace cloud
