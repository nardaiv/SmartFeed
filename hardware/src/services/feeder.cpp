#include "feeder.h"

#include <Preferences.h>
#include <time.h>

#include "core/app_state.h"
#include "core/timer_tick.h"
#include "core/watchdog.h"
#include "drivers/buzzer.h"
#include "drivers/gate_servo.h"
#include "services/sensors.h"
#include "services/storage.h"
#include "services/timekeeper.h"

namespace feeder {

enum FaultReason : int32_t { FAULT_JAM = 0, FAULT_NO_FOOD = 1, FAULT_TIMEOUT = 2 };

static TaskHandle_t s_task = nullptr;
static FeederState s_state = FeederState::Idle;
static uint32_t s_stateSince = 0;
static FeedRequest s_req{};
static float s_target = 0;
static float s_startG = 0;
static uint32_t s_startMs = 0;
static uint8_t s_retries = 0;

// Interrupted-feed recovery (power cut / WDT reset mid-feed), resolved once the scale has a reading.
struct Recovery { bool pending; uint8_t slot; float target; float startG; };
static Recovery s_recovery{};

// ------------------------------------------------------------- helpers ---

static float bowl() { return app::snapshot().bowlG; }

static void enter(FeederState st) {
  s_state = st;
  s_stateSince = millis();
  app::update([st](Status& s) {
    s.feeder = st;
    if (st == FeederState::Idle) s.feedTargetG = s.feedDispensedG = 0;  // progress is only shown while a feed runs
  });
}

// Live progress for the apps' "dispensing" bar (grams that reached the bowl since the feed began).
static float s_shownG = -1;
static void publishProgress() {
  float got = fmaxf(0.0f, bowl() - s_startG);
  if (fabsf(got - s_shownG) < 0.1f) return;
  s_shownG = got;
  app::update([got](Status& s) { s.feedDispensedG = got; });
}

static uint32_t inState() { return millis() - s_stateSince; }

static uint32_t todayKey(uint32_t now) {  // local YYYYMMDD
  time_t t = now;
  struct tm tm;
  localtime_r(&t, &tm);
  return (tm.tm_year + 1900) * 10000 + (tm.tm_mon + 1) * 100 + tm.tm_mday;
}

static void persistInProgress(bool on) {
  Preferences p;
  p.begin("feeder", false);
  if (on) {
    p.putUChar("ip_slot", s_req.slot);
    p.putFloat("ip_start", s_startG);
    p.putFloat("ip_target", s_target);
  }
  p.putBool("in_prog", on);
  p.end();
}

static void markSlotFed(uint8_t slot, uint32_t now) {
  if (!slot) return;
  Preferences p;
  p.begin("feeder", false);
  char key[8];
  snprintf(key, sizeof key, "lf%u", slot);
  p.putUInt(key, todayKey(now));
  p.end();
}

static uint32_t lastFedDay(uint8_t slot) {
  Preferences p;
  p.begin("feeder", true);
  char key[8];
  snprintf(key, sizeof key, "lf%u", slot);
  uint32_t v = p.getUInt(key, 0);
  p.end();
  return v;
}

static void finish(bool ok, int32_t reason = 0) {
  gate::close();
  float dispensed = bowl() - s_startG;
  uint32_t now = time(nullptr);
  if (ok) {
    app::postEvent(EventType::FeedDone, s_req.source, s_target, dispensed, millis() - s_startMs);
    buzzer::play(buzzer::Pattern::Ok);
  } else {
    app::postEvent(EventType::FeedFault, s_req.source, s_target, dispensed, reason);
    buzzer::play(buzzer::Pattern::Alarm);
  }
  LogRecord r{now, static_cast<int32_t>(bowl() * 1000), app::snapshot().hopperMm, 0,
              static_cast<uint8_t>(RecordType::Feed),
              static_cast<uint8_t>(timekeeper::synced() ? 0 : REC_UNSYNCED), 0};
  app::postRecord(r);
  markSlotFed(s_req.slot, now);  // a faulted slot is not retried automatically
  persistInProgress(false);
  tick::disarmGateTimeout();
}

// ------------------------------------------------------------ schedule ---

uint32_t nextFeed(uint32_t now, uint8_t& slot, float& grams) {
  storage::Config c = storage::config();
  time_t t = now;
  struct tm tm;
  localtime_r(&t, &tm);
  uint32_t best = 0;
  for (int dayOffset = 0; dayOffset < 2; dayOffset++) {
    for (uint8_t i = 0; i < c.scheduleCount; i++) {
      const auto& s = c.schedule[i];
      if (!s.enabled) continue;
      struct tm cand = tm;
      cand.tm_mday += dayOffset;
      cand.tm_hour = s.hour;
      cand.tm_min = s.minute;
      cand.tm_sec = 0;
      uint32_t ts = mktime(&cand);
      if (ts > now && (best == 0 || ts < best)) {
        best = ts;
        slot = s.id;
        grams = s.grams;
      }
    }
    if (best) break;
  }
  return best;
}

static void checkSchedule() {
  if (!timekeeper::valid()) return;  // never feed on a 1970 clock
  if (s_recovery.pending) return;    // resolve an interrupted feed first
  uint32_t now = time(nullptr);
  storage::Config c = storage::config();
  time_t t = now;
  struct tm tm;
  localtime_r(&t, &tm);
  uint32_t today = todayKey(now);
  for (uint8_t i = 0; i < c.scheduleCount; i++) {
    const auto& s = c.schedule[i];
    if (!s.enabled) continue;
    struct tm slotTm = tm;
    slotTm.tm_hour = s.hour;
    slotTm.tm_min = s.minute;
    slotTm.tm_sec = 0;
    uint32_t slotTs = mktime(&slotTm);
    if (now < slotTs || lastFedDay(s.id) == today) continue;
    if (now - slotTs <= c.graceMin * 60UL) {
      app::requestFeed(s.grams, FeedSource::Schedule, s.id);
    } else {
      app::postEvent(EventType::FeedMissed, FeedSource::Schedule, s.grams, 0, s.id);
      markSlotFed(s.id, now);  // don't report it again today
    }
  }
  uint8_t slot = 0;
  float grams = 0;
  uint32_t nf = nextFeed(now, slot, grams);
  app::update([&](Status& st) {
    st.nextFeedTs = nf;
    st.nextFeedSlot = slot;
    st.nextFeedG = grams;
  });
}

// ------------------------------------------------------- state machine ---

// ----------------------------------------------------------- servo test ---
// A test is a short list of gate moves, advanced from the feeder task so only one task ever drives the gate.

struct TestStep { bool open; uint16_t ms; };
static const TestStep TEST_OPEN[]  = {{true, 3000}, {false, 600}};   // never stays open: it closes itself
static const TestStep TEST_CLOSE[] = {{false, 600}};
static const TestStep TEST_SWEEP[] = {{true, 800}, {false, 800}, {true, 800}, {false, 800}};
static volatile uint8_t s_testReq = 0;   // 1 open, 2 close, 3 sweep; set by servoTest(), taken in Idle
static const TestStep* s_test = nullptr;
static uint8_t s_testLen = 0, s_testIdx = 0;
static uint32_t s_testStepAt = 0;

// True while a test owns the gate (a queued feed waits until it ends).
static bool runServoTest() {
  if (!s_test) {
    uint8_t r = s_testReq;
    if (!r) return false;
    s_testReq = 0;
    s_test = r == 1 ? TEST_OPEN : r == 2 ? TEST_CLOSE : TEST_SWEEP;
    s_testLen = r == 1 ? 2 : r == 2 ? 1 : 4;
    s_testIdx = 0;
    s_testStepAt = millis();
    s_test[0].open ? gate::open() : gate::close();
    return true;
  }
  if (millis() - s_testStepAt < s_test[s_testIdx].ms) return true;
  if (++s_testIdx >= s_testLen) {
    gate::relax();   // stop the pulses: no jitter or current while closed
    s_test = nullptr;
    return false;
  }
  s_testStepAt = millis();
  s_test[s_testIdx].open ? gate::open() : gate::close();
  return true;
}

static void step() {
  storage::Config c = storage::config();
  switch (s_state) {
    case FeederState::Idle: {
      if (runServoTest()) return;
      if (xQueueReceive(app::feedQueue, &s_req, 0) != pdTRUE) return;
      s_target = s_req.grams > 0 ? s_req.grams : c.defaultPortionG;
      s_startG = bowl();
      s_startMs = millis();
      s_retries = 0;
      persistInProgress(true);
      s_shownG = -1;
      app::update([](Status& s) { s.feedTargetG = s_target; s.feedDispensedG = 0; });
      app::postEvent(EventType::FeedStart, s_req.source, s_target);
      if (c.chime) buzzer::play(buzzer::Pattern::Chime);
      enter(FeederState::Prechime);
      break;
    }
    case FeederState::Prechime:
      if (inState() > 600) {
        gate::open();
        tick::armGateTimeout(c.maxOpenMs);  // enforced by the 100 ms ISR
        enter(FeederState::Dispensing);
      }
      break;
    case FeederState::Opening:  // folded into Prechime -> Dispensing
      enter(FeederState::Dispensing);
      break;
    case FeederState::Dispensing: {
      float dispensed = bowl() - s_startG;
      publishProgress();
      if (dispensed >= s_target - c.overshootG) {
        gate::close();
        tick::disarmGateTimeout();
        enter(FeederState::Closing);
      } else if (tick::gateTimedOut()) {
        if (dispensed < 2.0f && s_retries == 0) {
          s_retries++;
          gate::wiggle();
          tick::armGateTimeout(c.maxOpenMs / 2);
        } else {
          int32_t reason = dispensed >= 2.0f ? FAULT_TIMEOUT
                           : (app::snapshot().hopperPct == 0 ? FAULT_NO_FOOD : FAULT_JAM);
          finish(false, reason);
          enter(FeederState::Fault);
        }
      }
      break;
    }
    case FeederState::Closing:
      if (inState() > 400) {
        gate::relax();
        enter(FeederState::Settle);
      }
      break;
    case FeederState::Settle:
      publishProgress();
      if (inState() > 1500) {  // let kibble settle before the final weight
        finish(true);
        enter(FeederState::Idle);
      }
      break;
    case FeederState::Fault:
      if (inState() > 10000) {
        gate::relax();
        enter(FeederState::Idle);
      }
      break;
  }
}

// Policy (plan.md §6.2): never repeat a whole meal after a reset. Only top up when less than half of the
// target reached the bowl, and only up to the original target, so a reset can't double-feed.
static void resolveRecovery() {
  if (!s_recovery.pending || !sensors::hasFreshSample()) return;
  s_recovery.pending = false;
  // The interrupted slot counts as fed today, otherwise checkSchedule() would start the full meal again.
  if (timekeeper::valid()) markSlotFed(s_recovery.slot, time(nullptr));
  float dispensed = bowl() - s_recovery.startG;
  float topUp = core::topUpGrams(s_recovery.target, dispensed);
  if (topUp <= 0) {
    log_i("interrupted feed had dispensed %.1f g of %.1f g: no top-up", dispensed, s_recovery.target);
    return;
  }
  log_w("interrupted feed: topping up %.1f g", topUp);
  app::requestFeed(topUp, FeedSource::Schedule, s_recovery.slot);
}

static void task(void*) {
  wdt::subscribe();
  uint32_t lastScheduleCheck = 0;
  for (;;) {
    ulTaskNotifyTake(pdTRUE, pdMS_TO_TICKS(250));  // woken by the 100 ms ISR
    wdt::feed();
    step();
    if (s_state == FeederState::Idle) resolveRecovery();
    if (s_state == FeederState::Idle && millis() - lastScheduleCheck > 1000) {
      lastScheduleCheck = millis();
      checkSchedule();
    }
  }
}

// --------------------------------------------------------------- public ---

bool servoTest(const char* action) {
  uint8_t r = !strcmp(action, "open") ? 1 : !strcmp(action, "close") ? 2 : !strcmp(action, "sweep") ? 3 : 0;
  if (!r || !idle() || s_test || s_testReq) return false;
  s_testReq = r;
  return true;
}

void begin() {
  gate::begin();  // drives the gate CLOSED first thing
  Preferences p;
  p.begin("feeder", true);
  bool wasFeeding = p.getBool("in_prog", false);
  uint8_t slot = p.getUChar("ip_slot", 0);
  float target = p.getFloat("ip_target", 0);
  float startG = p.getFloat("ip_start", 0);
  p.end();
  if (wasFeeding) {
    log_w("feed was interrupted by a reset (slot %u)", slot);
    app::postEvent(EventType::FeedInterrupted, FeedSource::Schedule, target, 0, slot);
    s_req.slot = slot;
    persistInProgress(false);
    s_recovery = {true, slot, target, startG};  // decided in resolveRecovery() once the scale is up
  }
}

void startTask() { xTaskCreatePinnedToCore(task, "feeder", 4096, nullptr, 5, &s_task, 1); }
TaskHandle_t handle() { return s_task; }
bool idle() { return s_state == FeederState::Idle && !s_test && !s_testReq && uxQueueMessagesWaiting(app::feedQueue) == 0; }

}  // namespace feeder
