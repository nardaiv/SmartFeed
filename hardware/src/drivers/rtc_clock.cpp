#include "rtc_clock.h"

#include <RTClib.h>

namespace rtcclock {

static RTC_DS3231 s_rtc;
static bool s_present = false;

bool begin() {
  s_present = s_rtc.begin();
  if (s_present) {
    s_rtc.disable32K();
    s_rtc.writeSqwPinMode(DS3231_OFF);  // SQW pin acts as alarm interrupt output
    s_rtc.disableAlarm(2);
  }
  return s_present;
}

bool present() { return s_present; }
bool lostPower() { return !s_present || s_rtc.lostPower(); }

// The DS3231 stores UTC in this project (timezone is applied by the ESP32's TZ setting).
uint32_t nowUtc() { return s_present ? s_rtc.now().unixtime() : 0; }

void setUtc(uint32_t epoch) {
  if (s_present) s_rtc.adjust(DateTime(epoch));
}

void setAlarmUtc(uint32_t epoch) {
  if (!s_present) return;
  s_rtc.clearAlarm(1);
  s_rtc.setAlarm1(DateTime(epoch), DS3231_A1_Date);
}

bool alarmFired() { return s_present && s_rtc.alarmFired(1); }

void clearAlarm() {
  if (s_present) s_rtc.clearAlarm(1);
}

}  // namespace rtcclock
