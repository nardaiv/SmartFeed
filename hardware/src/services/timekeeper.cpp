#include "timekeeper.h"

#include <Preferences.h>
#include <esp_attr.h>
#include <esp_sleep.h>
#include <esp_sntp.h>
#include <sys/time.h>
#include <time.h>

#include "app_config.h"
#include "core/app_state.h"
#include "drivers/rtc_clock.h"

namespace timekeeper {

static constexpr uint32_t PLAUSIBLE_EPOCH = 1735689600;  // 2025-01-01
RTC_DATA_ATTR static bool s_syncedAcrossSleep = false;     // survives deep sleep only
static bool s_synced = false;
static uint32_t s_lastSnapshotMs = 0;
static String s_tz;

static void setSystemTime(uint32_t epoch) {
  struct timeval tv = {static_cast<time_t>(epoch), 0};
  settimeofday(&tv, nullptr);
}

static void markSynced(uint32_t epoch, const char* source) {
  rtcclock::setUtc(epoch);
  s_synced = true;
  s_syncedAcrossSleep = true;
  Preferences p;
  p.begin("time", false);
  p.putBool("rtc_trusted", rtcclock::present());
  p.end();
  snapshot();
  app::update([](Status& s) { s.timeSynced = true; });
  app::postEvent(EventType::TimeSynced);
  log_i("time synced from %s: %u", source, epoch);
}

static void onSntpSync(struct timeval* tv) { markSynced(tv->tv_sec, "ntp"); }

void begin(const char* tz) {
  s_tz = tz;
  setenv("TZ", tz, 1);
  tzset();

  Preferences p;
  p.begin("time", true);
  uint32_t snap = p.getUInt("snapshot", 0);
  bool rtcTrusted = p.getBool("rtc_trusted", false);
  p.end();

  bool fromDeepSleep = esp_sleep_get_wakeup_cause() != ESP_SLEEP_WAKEUP_UNDEFINED;
  uint32_t rtcNow = rtcclock::nowUtc();
  bool rtcOk = rtcclock::present() && !rtcclock::lostPower() && rtcNow > PLAUSIBLE_EPOCH;

  if (fromDeepSleep && rtcOk) {
    setSystemTime(rtcNow);  // the ESP32's own RTC also kept time; DS3231 is more accurate
    s_synced = s_syncedAcrossSleep;
  } else if (rtcOk) {
    setSystemTime(rtcNow);
    s_synced = rtcTrusted;  // DS3231 kept running since the last real sync
  } else if (snap > PLAUSIBLE_EPOCH) {
    setSystemTime(snap);    // last known time: better than 1970, but flagged unsynced
    s_synced = false;
    if (rtcclock::present()) rtcclock::setUtc(snap);
    p.begin("time", false);
    p.putBool("rtc_trusted", false);
    p.end();
  } else {
    s_synced = false;       // first boot ever: no time until NTP or a client provides it
  }
  s_syncedAcrossSleep = s_synced;
  app::update([](Status& s) { s.timeSynced = s_synced; });
  log_i("time: %s (synced=%d)", valid() ? "valid" : "unknown", s_synced);
}

void startNtp() {
  sntp_set_time_sync_notification_cb(onSntpSync);
  configTzTime(s_tz.c_str(), cfg::NTP_1, cfg::NTP_2);
  // SNTP re-syncs automatically (default interval 1 h; plan says 6 h is enough).
}

// A phone or browser may set the clock (plan.md §15 R2), but it may not wind a synced clock (NTP, RTC or
// an earlier client) by more than a day: that would silently move every feeding time.
bool setFromClient(uint32_t epoch, const char* source) {
  if (epoch < PLAUSIBLE_EPOCH) return false;
  long diff = labs(static_cast<long>(epoch) - static_cast<long>(time(nullptr)));
  if (s_synced && diff > 86400L) return false;
  if (s_synced && diff < 5) return true;
  setSystemTime(epoch);
  markSynced(epoch, source);
  return true;
}

bool synced() { return s_synced; }
bool valid() { return time(nullptr) > PLAUSIBLE_EPOCH; }

void snapshot() {
  if (!valid()) return;
  Preferences p;
  p.begin("time", false);
  p.putUInt("snapshot", static_cast<uint32_t>(time(nullptr)));
  p.end();
  s_lastSnapshotMs = millis();
}

void periodic() {
  if (millis() - s_lastSnapshotMs > 3600UL * 1000UL) snapshot();
}

}  // namespace timekeeper
