#pragma once
// Optional local admin PIN (plan.md Phase 6). With no PIN set, the LAN is trusted (easy first setup).
// With a PIN: POST /api/auth {pin} returns a session token for "Authorization: Bearer <token>".
// Tokens live in RAM only (a reboot logs everyone out); the PIN is stored as a salted SHA-256 in NVS.
#include <Arduino.h>

namespace localauth {

bool pinSet();
bool setPin(const String& pin);              // "" removes the PIN; 4..8 digits otherwise
// Returns a token on success. Empty string on a wrong PIN; `retryAfterS` > 0 when locked out.
String login(const String& pin, uint32_t& retryAfterS);
bool checkToken(const String& token);         // true when no PIN is set
void logoutAll();

}  // namespace localauth
