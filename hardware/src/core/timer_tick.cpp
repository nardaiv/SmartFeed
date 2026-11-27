#include "timer_tick.h"

#include "app_config.h"

namespace tick {

static hw_timer_t* s_timer = nullptr;
static volatile uint32_t s_ticks = 0;
static volatile uint32_t s_gateDeadline = 0;  // 0 = disarmed
static volatile bool s_gateTimeout = false;
static TaskHandle_t s_sensorTask = nullptr;
static TaskHandle_t s_feederTask = nullptr;

static void ARDUINO_ISR_ATTR onTick() {
  BaseType_t woken = pdFALSE;
  uint32_t t = s_ticks + 1;
  s_ticks = t;

  if (s_gateDeadline != 0 && t >= s_gateDeadline) {
    s_gateTimeout = true;
    s_gateDeadline = 0;
  }
  if (s_sensorTask) vTaskNotifyGiveFromISR(s_sensorTask, &woken);
  if (s_feederTask) vTaskNotifyGiveFromISR(s_feederTask, &woken);
  if (woken) portYIELD_FROM_ISR();
}

void begin(TaskHandle_t sensorTask, TaskHandle_t feederTask) {
  s_sensorTask = sensorTask;
  s_feederTask = feederTask;
  s_timer = timerBegin(1000000);                       // 1 MHz timer clock (Arduino core 3.x API)
  timerAttachInterrupt(s_timer, &onTick);
  timerAlarm(s_timer, cfg::TICK_MS * 1000, true, 0);   // every 100 ms, auto-reload, forever
}

uint32_t count() { return s_ticks; }

void armGateTimeout(uint32_t ms) {
  s_gateTimeout = false;
  s_gateDeadline = s_ticks + (ms + cfg::TICK_MS - 1) / cfg::TICK_MS;
}

void disarmGateTimeout() {
  s_gateDeadline = 0;
  s_gateTimeout = false;
}

bool gateTimedOut() { return s_gateTimeout; }

}  // namespace tick
