#pragma once
// Single tactile button with press-length gestures (plan.md Phase 3):
//   Short (<1 s)         -> next OLED screen
//   Hold 1–3 s, release  -> manual feed
//   Hold 3–10 s, release -> toggle NORMAL <-> ECO
//   Hold >= 10 s         -> SETUP mode (fires while still held)
// Audible ticks at 1 s, 3 s and 10 s tell the user which action they will get.
#include <Arduino.h>

namespace button {

enum class Gesture : uint8_t { None, Short, Feed, ModeToggle, Setup };

void begin();
Gesture poll();          // call every ~20 ms
bool isHeld();

}  // namespace button
