#include "buzzer.h"

#include "pins.h"

namespace buzzer {

struct Note { uint16_t hz; uint16_t ms; };

static QueueHandle_t s_queue = nullptr;
static bool s_enabled = true;

static const Note CHIME[] = {{1047, 120}, {1319, 120}, {1568, 200}, {0, 0}};
static const Note OK[] = {{1568, 80}, {2093, 120}, {0, 0}};
static const Note ALARM[] = {{2000, 200}, {0, 100}, {2000, 200}, {0, 100}, {2000, 400}, {0, 0}};
static const Note CLICK[] = {{3000, 15}, {0, 0}};
static const Note TICK[] = {{2500, 40}, {0, 0}};
static const Note ECO[] = {{1568, 120}, {1047, 120}, {784, 200}, {0, 0}};
static const Note NORMAL[] = {{784, 120}, {1047, 120}, {1568, 200}, {0, 0}};

static const Note* notesFor(Pattern p) {
  switch (p) {
    case Pattern::Chime: return CHIME;
    case Pattern::Ok: return OK;
    case Pattern::Alarm: return ALARM;
    case Pattern::Click: return CLICK;
    case Pattern::Tick: return TICK;
    case Pattern::ModeEco: return ECO;
    case Pattern::ModeNormal: return NORMAL;
  }
  return CLICK;
}

static void task(void*) {
  Pattern p;
  for (;;) {
    if (xQueueReceive(s_queue, &p, portMAX_DELAY) != pdTRUE) continue;
    for (const Note* n = notesFor(p); n->ms != 0; n++) {
      ledcWriteTone(pins::BUZZER, n->hz);
      vTaskDelay(pdMS_TO_TICKS(n->ms));
    }
    ledcWriteTone(pins::BUZZER, 0);
  }
}

void begin() {
  ledcAttach(pins::BUZZER, 2000, 10);
  ledcWriteTone(pins::BUZZER, 0);
  s_queue = xQueueCreate(4, sizeof(Pattern));
  xTaskCreatePinnedToCore(task, "buzzer", 2048, nullptr, 1, nullptr, 1);
}

void play(Pattern p) {
  if (s_enabled && s_queue) xQueueSend(s_queue, &p, 0);
}

void setEnabled(bool on) { s_enabled = on; }

}  // namespace buzzer
