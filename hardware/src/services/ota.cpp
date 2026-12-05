#include "ota.h"

#include <LittleFS.h>
#include <esp_ota_ops.h>
#include <mbedtls/base64.h>
#include <mbedtls/pk.h>
#include <mbedtls/sha256.h>
#include <time.h>

#include "app_config.h"
#include "ota_pubkey.h"
#include "core/app_state.h"
#include "core/json_codec.h"
#include "services/gui.h"
#include "services/https_client.h"
#include "services/storage.h"
#include "services/web_api.h"

// Arduino core hook: returning true means *we* decide when the new image is valid (health check),
// so the bootloader can roll back a broken update (needs CONFIG_BOOTLOADER_APP_ROLLBACK_ENABLE).
extern "C" bool verifyRollbackLater() { return true; }

namespace ota {

struct Manifest {
  String version, fwUrl, fwSha, fwSig, wwwUrl, wwwSha, wwwSig, notes;
  uint32_t fwSize = 0, wwwSize = 0;
};

static volatile bool s_busy = false;
static Manifest s_latest;
static bool s_checked = false;
static uint32_t s_checkedAt = 0;

// Streaming install state
static esp_ota_handle_t s_handle = 0;
static const esp_partition_t* s_part = nullptr;
static mbedtls_sha256_context s_sha;
static char s_expectSha[65] = "";
static size_t s_expectSize = 0, s_written = 0;

int compareSemver(const char* a, const char* b) { return core::compareSemver(a, b); }

static void toHex(const uint8_t* in, size_t n, char* out) {
  for (size_t i = 0; i < n; i++) sprintf(out + 2 * i, "%02x", in[i]);
  out[2 * n] = 0;
}

// ECDSA P-256 signature (DER, base64) over the image's SHA-256, made by release.yml or
// scripts/sign-firmware.sh (plan.md §15 R5). Checked before the new image or web file goes live.
static bool signatureOk(const uint8_t digest[32], const char* sigB64) {
  if (!sigB64 || !sigB64[0]) {
#ifdef ALLOW_UNSIGNED_OTA
    log_w("unsigned update accepted (ALLOW_UNSIGNED_OTA build)");
    return true;
#else
    log_e("update refused: no signature");
    return false;
#endif
  }
  if (!OTA_PUBKEY_PEM[0]) {
    log_e("update refused: no public key compiled in (run scripts/gen-signing-key.sh)");
    return false;
  }
  uint8_t sig[MBEDTLS_PK_SIGNATURE_MAX_SIZE];
  size_t sigLen = 0;
  if (mbedtls_base64_decode(sig, sizeof sig, &sigLen, reinterpret_cast<const uint8_t*>(sigB64), strlen(sigB64)) != 0) {
    log_e("update refused: signature is not base64");
    return false;
  }
  mbedtls_pk_context pk;
  mbedtls_pk_init(&pk);
  int rc = mbedtls_pk_parse_public_key(&pk, reinterpret_cast<const uint8_t*>(OTA_PUBKEY_PEM), strlen(OTA_PUBKEY_PEM) + 1);
  if (rc == 0) rc = mbedtls_pk_verify(&pk, MBEDTLS_MD_SHA256, digest, 32, sig, sigLen);
  mbedtls_pk_free(&pk);
  if (rc != 0) log_e("update refused: bad signature (-0x%04x)", -rc);
  return rc == 0;
}

static void progress(const char* phase, int pct) {
  static int s_lastPct = -2;
  static const char* s_lastPhase = nullptr;
  if (pct == s_lastPct && phase == s_lastPhase) return;  // only on change: write() runs per chunk
  s_lastPct = pct;
  s_lastPhase = phase;
  gui::otaProgress(pct);
  webapi::broadcast(codec::frame("ota", [&](JsonObject d) {
    d["phase"] = phase;
    d["pct"] = pct;
  }));
}

static bool fetchManifest(Manifest& m, String& err) {
  storage::Config c = storage::config();
  // Redirect URL: no GitHub API rate limit for the device.
  String url = String("https://github.com/") + c.otaRepo + "/releases/latest/download/manifest.json";
  String body;
  int status = https::get(url, body);
  if (status != 200) {
    err = "manifest HTTP " + String(status);
    return false;
  }
  JsonDocument doc;
  if (deserializeJson(doc, body)) {
    err = "manifest JSON";
    return false;
  }
  if (strcmp(doc["board"] | "", cfg::MODEL) != 0) {
    err = "manifest is for another board";
    return false;
  }
  m.version = doc["version"] | "0.0.0";
  m.fwUrl = doc["firmware"]["url"] | "";
  m.fwSha = doc["firmware"]["sha256"] | "";
  m.fwSize = doc["firmware"]["size"] | 0;
  m.fwSig = doc["firmware"]["sig"] | "";
  m.wwwSig = doc["www"]["sig"] | "";
  m.wwwUrl = doc["www"]["url"] | "";
  m.wwwSha = doc["www"]["sha256"] | "";
  m.wwwSize = doc["www"]["size"] | 0;
  m.notes = doc["notes"] | "";
  return true;
}

void lastCheck(JsonObject o) {
  o["current"] = FW_VERSION;
  o["checked"] = s_checked;
  if (s_checked) {
    o["latest"] = s_latest.version;
    o["available"] = compareSemver(FW_VERSION, s_latest.version.c_str()) < 0;
    o["notes"] = s_latest.notes;
    o["checked_at"] = s_checkedAt;
  }
  o["busy"] = s_busy;
}

// ------------------------------------------------------ streaming write ---

static bool s_active = false;
static Target s_target = Target::Firmware;
static File s_wwwFile;
static char s_wwwVersion[24] = "";
static constexpr const char* WWW_PART = "/ota/www.html.gz.part";

bool active() { return s_active; }
Target target() { return s_target; }
size_t written() { return s_written; }
bool matches(size_t size, const char* sha256Hex) {
  return s_active && size == s_expectSize && sha256Hex && strcasecmp(sha256Hex, s_expectSha) == 0;
}

bool writeBegin(size_t size, const char* sha256Hex, Target target, const char* version) {
  if (s_active) writeAbort();
  s_target = target;
  if (target == Target::Www) {
    // Same file + rename as the Wi-Fi path (downloadWww), so a cut transfer never breaks the live page.
    s_wwwFile = LittleFS.open(WWW_PART, "w", true);
    if (!s_wwwFile) return false;
    strlcpy(s_wwwVersion, version ? version : "", sizeof s_wwwVersion);
  } else {
    s_part = esp_ota_get_next_update_partition(nullptr);
    // Erase 4 KB sectors as data arrives (plan.md §15 R3). Passing the size would erase ~1.8 MB here,
    // which blocks the caller (the NimBLE host during BLE OTA) for seconds.
    if (!s_part || esp_ota_begin(s_part, OTA_WITH_SEQUENTIAL_WRITES, &s_handle) != ESP_OK) return false;
  }
  mbedtls_sha256_init(&s_sha);
  mbedtls_sha256_starts(&s_sha, 0);
  strlcpy(s_expectSha, sha256Hex ? sha256Hex : "", sizeof s_expectSha);
  s_expectSize = size;
  s_written = 0;
  s_active = true;
  return true;
}

bool write(const uint8_t* data, size_t len) {
  if (s_target == Target::Www) {
    if (s_wwwFile.write(data, len) != len) return false;
  } else if (esp_ota_write(s_handle, data, len) != ESP_OK) {
    return false;
  }
  mbedtls_sha256_update(&s_sha, data, len);
  s_written += len;
  if (s_expectSize) progress("write", (s_written * 100) / s_expectSize);
  return true;
}

bool writeEnd(const char* sigB64) {
  if (!s_active) return false;
  s_active = false;
  uint8_t digest[32];
  char hex[65];
  mbedtls_sha256_finish(&s_sha, digest);
  mbedtls_sha256_free(&s_sha);
  toHex(digest, 32, hex);
  bool shaOk = !s_expectSha[0] || strcasecmp(hex, s_expectSha) == 0;
  if (!shaOk) log_e("SHA-256 mismatch: got %s", hex);
  shaOk = shaOk && signatureOk(digest, sigB64);  // integrity AND origin (R5)
  if (s_target == Target::Www) {
    s_wwwFile.close();
    if (!shaOk || s_written != s_expectSize) {
      LittleFS.remove(WWW_PART);
      return false;
    }
    LittleFS.remove("/www/index.html.gz");
    if (!LittleFS.rename(WWW_PART, "/www/index.html.gz")) return false;
    if (s_wwwVersion[0]) {
      File v = LittleFS.open("/www/version.txt", "w", true);
      v.println(s_wwwVersion);
      v.close();
    }
    return true;
  }
  if (!shaOk || (s_expectSize && s_written != s_expectSize)) {
    if (shaOk) log_e("size mismatch: got %u, expected %u", (unsigned)s_written, (unsigned)s_expectSize);
    esp_ota_abort(s_handle);
    return false;
  }
  if (esp_ota_end(s_handle) != ESP_OK) return false;
  return esp_ota_set_boot_partition(s_part) == ESP_OK;
}

void writeAbort() {
  if (!s_active) return;
  s_active = false;
  if (s_target == Target::Www) {
    s_wwwFile.close();
    LittleFS.remove(WWW_PART);
  } else {
    esp_ota_abort(s_handle);
  }
  mbedtls_sha256_free(&s_sha);
}

// --------------------------------------------------------------- tasks ---

static void checkTask(void*) {
  String err;
  Manifest m;
  if (fetchManifest(m, err)) {
    s_latest = m;
    s_checked = true;
    s_checkedAt = time(nullptr);
  } else {
    log_w("OTA check failed: %s", err.c_str());
  }
  webapi::broadcast(codec::frame("ota", [&](JsonObject d) {
    d["phase"] = "checked";
    if (!err.isEmpty()) d["error"] = err;
    lastCheck(d);
  }));
  s_busy = false;
  vTaskDelete(nullptr);
}

static bool downloadWww(const Manifest& m) {
  const char* part = "/ota/www.html.gz.part";
  File f = LittleFS.open(part, "w", true);
  if (!f) return false;
  mbedtls_sha256_context sha;
  mbedtls_sha256_init(&sha);
  mbedtls_sha256_starts(&sha, 0);
  int status = https::download(m.wwwUrl, [&](const uint8_t* d, size_t n) {
    mbedtls_sha256_update(&sha, d, n);
    return f.write(d, n) == n;
  });
  f.close();
  uint8_t digest[32];
  char hex[65];
  mbedtls_sha256_finish(&sha, digest);
  mbedtls_sha256_free(&sha);
  toHex(digest, 32, hex);
  if (status != 200 || strcasecmp(hex, m.wwwSha.c_str()) != 0 || !signatureOk(digest, m.wwwSig.c_str())) {
    LittleFS.remove(part);
    return false;
  }
  LittleFS.remove("/www/index.html.gz");
  LittleFS.rename(part, "/www/index.html.gz");
  File v = LittleFS.open("/www/version.txt", "w", true);
  v.println(m.version);
  v.close();
  return true;
}

struct StartArgs { bool fw; bool www; };

static void startTask(void* p) {
  StartArgs a = *static_cast<StartArgs*>(p);
  delete static_cast<StartArgs*>(p);
  String err;
  Manifest m;
  bool ok = fetchManifest(m, err);
  if (ok) app::postEvent(EventType::OtaStarted);
  if (ok && a.www && m.wwwUrl.length()) {
    progress("www", 0);
    ok = downloadWww(m);
    if (!ok) err = "www download/verify failed";
  }
  if (ok && a.fw && compareSemver(FW_VERSION, m.version.c_str()) < 0) {
    progress("download", 0);
    ok = writeBegin(m.fwSize, m.fwSha.c_str());
    if (ok) {
      int status = https::download(m.fwUrl, [](const uint8_t* d, size_t n) { return write(d, n); });
      ok = status == 200 && writeEnd(m.fwSig.c_str());
      if (!ok) {
        writeAbort();
        err = "firmware download/verify failed";
      }
    }
  }
  if (ok) {
    app::postEvent(EventType::OtaDone);
    progress("reboot", 100);
    vTaskDelay(pdMS_TO_TICKS(1500));
    ESP.restart();
  }
  app::postEvent(EventType::OtaFailed);
  log_e("OTA failed: %s", err.c_str());
  gui::otaProgress(-1);
  s_busy = false;
  vTaskDelete(nullptr);
}

bool busy() { return s_busy; }

bool checkAsync() {
  if (s_busy) return false;
  s_busy = true;
  return xTaskCreatePinnedToCore(checkTask, "ota_check", 8192, nullptr, 2, nullptr, 0) == pdPASS;
}

bool startAsync(bool firmware, bool www) {
  if (s_busy || s_active) return false;  // s_active: a BLE OTA is streaming
  s_busy = true;
  return xTaskCreatePinnedToCore(startTask, "ota", 10240, new StartArgs{firmware, www}, 2, nullptr, 0) == pdPASS;
}

}  // namespace ota
