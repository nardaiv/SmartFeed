#pragma once
// DS3231: battery-backed clock + Alarm1 on INT pin to wake the ESP32 from deep sleep at feed time.
#include <Arduino.h>

namespace rtcclock {

bool begin();                    // Wire must already be started
bool present();
bool lostPower();                // oscillator-stop flag: time is not trustworthy
uint32_t nowUtc();               // epoch seconds (0 if not present)
void setUtc(uint32_t epoch);
void setAlarmUtc(uint32_t epoch);  // Alarm1, matches date+h+m+s, INT goes LOW
bool alarmFired();
void clearAlarm();

}  // namespace rtcclock
