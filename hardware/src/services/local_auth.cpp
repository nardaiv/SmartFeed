#include "local_auth.h"

#include <Preferences.h>
#include <esp_random.h>
#include <mbedtls/sha256.h>

namespace localauth {

static constexpr uint8_t MAX_SESSIONS = 4;
static constexpr uint32_t SESSION_TTL_MS = 7UL * 24 * 3600 * 1000;  // a week (or until reboot)
static constexpr uint8_t MAX_FAILS = 5;
static constexpr uint32_t LOCKOUT_MS = 60000;

struct Session { char token[33]; uint32_t createdMs; };
static Session s_sessions[MAX_SESSIONS] = {};
static uint8_t s_fails = 0;
static uint32_t s_lockedUntil = 0;
static portMUX_TYPE s_lock = portMUX_INITIALIZER_UNLOCKED;

static String hexRandom(size_t bytes) {
  String out;
  for (size_t i = 0; i < bytes; i++) {
    char b[3];
    snprintf(b, sizeof b, "%02x", static_cast<uint8_t>(esp_random()));
    out += b;
  }
  return out;
}

static String hashPin(const String& salt, const String& pin) {
  uint8_t d[32];
  String in = salt + ":" + pin;
  mbedtls_sha256(reinterpret_cast<const uint8_t*>(in.c_str()), in.length(), d, 0);
  String out;
  for (uint8_t b : d) {
    char h[3];
    snprintf(h, sizeof h, "%02x", b);
    out += h;
  }
  return out;
}

static int8_t s_pinCached = -1;  // -1 unknown, 0 no, 1 yes (avoids an NVS read per request)

bool pinSet() {
  if (s_pinCached < 0) {
    Preferences p;
    p.begin("auth", true);
    s_pinCached = p.getString("hash", "").length() > 0;
    p.end();
  }
  return s_pinCached == 1;
}

bool setPin(const String& pin) {
  Preferences p;
  p.begin("auth", false);
  if (pin.isEmpty()) {
    p.remove("hash");
    p.remove("salt");
    p.end();
    s_pinCached = 0;
    logoutAll();
    return true;
  }
  if (pin.length() < 4 || pin.length() > 8) { p.end(); return false; }
  for (char c : pin) if (!isdigit(c)) { p.end(); return false; }
  String salt = hexRandom(16);
  p.putString("salt", salt);
  p.putString("hash", hashPin(salt, pin));
  p.end();
  s_pinCached = 1;
  logoutAll();  // changing the PIN ends every session
  return true;
}

String login(const String& pin, uint32_t& retryAfterS) {
  retryAfterS = 0;
  uint32_t now = millis();
  if (static_cast<int32_t>(s_lockedUntil - now) > 0) {
    retryAfterS = (s_lockedUntil - now) / 1000 + 1;
    return "";
  }
  Preferences p;
  p.begin("auth", true);
  String salt = p.getString("salt", ""), hash = p.getString("hash", "");
  p.end();
  if (hash.isEmpty() || hashPin(salt, pin) != hash) {
    if (++s_fails >= MAX_FAILS) {
      s_fails = 0;
      s_lockedUntil = now + LOCKOUT_MS;
      retryAfterS = LOCKOUT_MS / 1000;
    }
    return "";
  }
  s_fails = 0;
  String token = hexRandom(16);
  portENTER_CRITICAL(&s_lock);
  uint8_t slot = 0;  // reuse the oldest slot
  for (uint8_t i = 1; i < MAX_SESSIONS; i++)
    if (s_sessions[i].createdMs < s_sessions[slot].createdMs) slot = i;
  strlcpy(s_sessions[slot].token, token.c_str(), sizeof s_sessions[slot].token);
  s_sessions[slot].createdMs = now | 1;  // never 0 (0 = empty)
  portEXIT_CRITICAL(&s_lock);
  return token;
}

bool checkToken(const String& token) {
  if (!pinSet()) return true;
  if (token.length() != 32) return false;
  bool ok = false;
  uint32_t now = millis();
  portENTER_CRITICAL(&s_lock);
  for (auto& s : s_sessions) {
    if (s.createdMs && now - s.createdMs < SESSION_TTL_MS && token == s.token) ok = true;
  }
  portEXIT_CRITICAL(&s_lock);
  return ok;
}

void logoutAll() {
  portENTER_CRITICAL(&s_lock);
  memset(s_sessions, 0, sizeof s_sessions);
  portEXIT_CRITICAL(&s_lock);
}

}  // namespace localauth
