#include "watchdog.h"

#include <esp_attr.h>
#include <esp_task_wdt.h>

#include "app_config.h"

namespace wdt {

// Survives software/WDT/panic resets (not power-on). Magic guards against garbage after power-on.
RTC_NOINIT_ATTR static uint32_t s_magic;
RTC_NOINIT_ATTR static uint32_t s_crashCount;
static constexpr uint32_t MAGIC = 0xFEED1234;
static esp_reset_reason_t s_reason = ESP_RST_UNKNOWN;

static bool isAbnormal(esp_reset_reason_t r) {
  return r == ESP_RST_PANIC || r == ESP_RST_INT_WDT || r == ESP_RST_TASK_WDT || r == ESP_RST_WDT ||
         r == ESP_RST_BROWNOUT;
}

void recordBoot() {
  s_reason = esp_reset_reason();
  if (s_magic != MAGIC || s_reason == ESP_RST_POWERON) {
    s_magic = MAGIC;
    s_crashCount = 0;
  }
  if (isAbnormal(s_reason)) {
    s_crashCount++;
  } else if (s_reason != ESP_RST_DEEPSLEEP) {
    s_crashCount = 0;
  }
  log_i("reset reason: %s, crash count: %u", resetReasonStr(s_reason), s_crashCount);
}

esp_reset_reason_t resetReason() { return s_reason; }

const char* resetReasonStr(esp_reset_reason_t r) {
  switch (r) {
    case ESP_RST_POWERON: return "poweron";
    case ESP_RST_SW: return "sw";
    case ESP_RST_PANIC: return "panic";
    case ESP_RST_INT_WDT: return "int_wdt";
    case ESP_RST_TASK_WDT: return "task_wdt";
    case ESP_RST_WDT: return "wdt";
    case ESP_RST_DEEPSLEEP: return "deepsleep";
    case ESP_RST_BROWNOUT: return "brownout";
    default: return "other";
  }
}

bool inCrashLoop() { return s_crashCount >= cfg::CRASH_LOOP_LIMIT; }

void begin() {
  esp_task_wdt_config_t c = {};
  c.timeout_ms = cfg::WDT_TIMEOUT_MS;
  c.idle_core_mask = 0;  // don't watch idle tasks (light sleep friendly)
  c.trigger_panic = true;
  if (esp_task_wdt_reconfigure(&c) != ESP_OK) esp_task_wdt_init(&c);
}

void subscribe() { esp_task_wdt_add(nullptr); }
void feed() { esp_task_wdt_reset(); }
void markHealthy() { s_crashCount = 0; }

}  // namespace wdt
