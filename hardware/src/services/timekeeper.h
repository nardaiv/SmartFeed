#pragma once
// Timekeeping (plan.md §6.5).
// Source priority: NTP > client push (phone/browser) > cloud heartbeat > DS3231 > last NVS snapshot.
// time_synced is false after first boot / reset unless a DS3231 has kept time since the last real
// sync. While false, records carry the REC_UNSYNCED flag and the OLED shows "!".
#include <Arduino.h>

namespace timekeeper {

void begin(const char* tz);     // restore time from RTC memory / DS3231 / NVS snapshot
void startNtp();                // call once Wi-Fi STA has an IP
bool setFromClient(uint32_t epoch, const char* source);  // false: implausible or > 1 day off a synced clock
bool synced();
bool valid();                   // we have *some* plausible time (synced or estimated)
void snapshot();                // persist now() to NVS (hourly + before deep sleep)
void periodic();                // called every minute by TaskStorage

}  // namespace timekeeper
