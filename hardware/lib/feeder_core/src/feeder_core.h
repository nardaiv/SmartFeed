#pragma once
// Pure logic with no Arduino/ESP-IDF dependency, so it runs both on the feeder and in
// `pio test -e native` on a PC (plan.md §15 R10). Keep it free of String, millis(), logging, etc.
#include <cstddef>
#include <cstdint>
#include <string>

// Raw log record: exactly 16 bytes on flash (plan.md §6.4). The Android app decodes the same bytes
// (LogCodec.kt), so the layout is part of the protocol.
enum class RecordType : uint8_t { Sample = 0, Feed = 1, Event = 2 };
enum RecordFlags : uint8_t { REC_UNSYNCED = 1 << 0, REC_ECO = 1 << 1, REC_ESTIMATED = 1 << 2 };
struct __attribute__((packed)) LogRecord {
  uint32_t ts;
  int32_t bowl_mg;
  uint16_t hopper_mm;
  uint16_t vbat_mv;
  uint8_t type;
  uint8_t flags;
  uint16_t crc16;
};
static_assert(sizeof(LogRecord) == 16, "LogRecord must be 16 bytes");

namespace core {

uint16_t crc16(const uint8_t* data, size_t len);  // CRC-16/CCITT-FALSE
void sealRecord(LogRecord& r);                    // fills in crc16
bool recordValid(const LogRecord& r);

int compareSemver(const char* a, const char* b);  // <0, 0, >0; a leading "v" is ignored

// Interrupted-feed policy (plan.md §6.2): top up only when less than half the target reached the
// bowl, and only up to the original target, so a reset can never double-feed. Returns 0 for "no top-up".
float topUpGrams(float target, float dispensed);

// Reassembles chunked BLE writes (docs/protocol.md §4). A write that starts with '{' while nothing is
// pending is a complete JSON message; otherwise byte 0 is flags (bit 0 = more chunks follow).
// Messages over kMax bytes are dropped up to their last chunk.
class Reassembler {
 public:
  static constexpr size_t kMax = 4096;
  bool feed(const uint8_t* data, size_t len, std::string& out);  // true when `out` holds a message
 private:
  std::string buf_;
  bool discarding_ = false;
};

}  // namespace core
