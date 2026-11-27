#pragma once
// Passive piezo: square-wave tones via ledcWriteTone (course topic 4). Non-blocking: own tiny task.
#include <Arduino.h>

namespace buzzer {

enum class Pattern : uint8_t { Chime, Ok, Alarm, Click, Tick, ModeEco, ModeNormal };

void begin();
void play(Pattern p);
void setEnabled(bool on);

}  // namespace buzzer
