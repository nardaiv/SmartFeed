#pragma once
// Compile-time defaults. Runtime settings live in /config/config.json (services/storage).
#include <stdint.h>

#ifndef FW_VERSION
#define FW_VERSION "0.0.0-dev"
#endif

namespace cfg {

constexpr const char* MODEL = "esp32s3-n16r8";
constexpr uint8_t PROTO_VERSION = 1;

// Timing
constexpr uint32_t TICK_MS            = 100;    // hardware timer ISR period (course topic 2)
constexpr uint32_t SENSOR_LOOP_MS     = 20;     // button scan period
constexpr uint32_t ULTRASONIC_EVERY   = 10;     // ticks -> 1 Hz
constexpr uint32_t GUI_PERIOD_MS      = 200;
constexpr uint32_t WDT_TIMEOUT_MS     = 8000;
constexpr uint32_t HEALTHY_AFTER_MS   = 60000;  // mark OTA image valid / clear crash counter
constexpr uint8_t  CRASH_LOOP_LIMIT   = 3;

// Servo (MG90S): pulse widths in microseconds; angles tuned in Phase 1
constexpr uint16_t SERVO_MIN_US  = 500;
constexpr uint16_t SERVO_MAX_US  = 2400;
constexpr float    GATE_CLOSED_DEG = 0.0f;
constexpr float    GATE_OPEN_DEG   = 75.0f;

// Logging
constexpr float    LOG_DELTA_G    = 2.0f;       // record when bowl changes by >= 2 g
constexpr uint32_t LOG_MAX_GAP_S  = 60;         // or at least once per minute (NORMAL)

// Battery
constexpr uint16_t VBAT_LOW_MV       = 3400;
constexpr uint16_t VBAT_EMERGENCY_MV = 3300;

// Network
constexpr const char* MDNS_NAME   = "smartfeed";
constexpr const char* NTP_1       = "id.pool.ntp.org";
constexpr const char* NTP_2       = "pool.ntp.org";
constexpr const char* DEFAULT_TZ  = "WIB-7";   // POSIX TZ for UTC+7
constexpr uint32_t    STA_CONNECT_TIMEOUT_MS = 20000;

// OTA (GitHub Releases): change nardaiv/SmartFeed to your repository
constexpr const char* DEFAULT_OTA_REPO = "nardaiv/SmartFeed";

// Cloud (optional)
constexpr const char* DEFAULT_CLOUD_URL = "https://cloud.petfeeder.example";

}  // namespace cfg
