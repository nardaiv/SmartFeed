#include "feeder_core.h"

#include <cstdio>

namespace core {

uint16_t crc16(const uint8_t* data, size_t len) {
  uint16_t crc = 0xFFFF;
  while (len--) {
    crc ^= static_cast<uint16_t>(*data++) << 8;
    for (int i = 0; i < 8; i++) crc = (crc & 0x8000) ? (crc << 1) ^ 0x1021 : crc << 1;
  }
  return crc;
}

void sealRecord(LogRecord& r) {
  r.crc16 = crc16(reinterpret_cast<const uint8_t*>(&r), sizeof(r) - sizeof(r.crc16));
}

bool recordValid(const LogRecord& r) {
  return crc16(reinterpret_cast<const uint8_t*>(&r), sizeof(r) - sizeof(r.crc16)) == r.crc16;
}

int compareSemver(const char* a, const char* b) {
  unsigned am = 0, an = 0, ap = 0, bm = 0, bn = 0, bp = 0;
  sscanf(a[0] == 'v' ? a + 1 : a, "%u.%u.%u", &am, &an, &ap);
  sscanf(b[0] == 'v' ? b + 1 : b, "%u.%u.%u", &bm, &bn, &bp);
  if (am != bm) return am < bm ? -1 : 1;
  if (an != bn) return an < bn ? -1 : 1;
  if (ap != bp) return ap < bp ? -1 : 1;
  return 0;
}

float topUpGrams(float target, float dispensed) {
  if (target <= 0) return 0;
  if (dispensed < 0) dispensed = 0;
  if (dispensed >= target * 0.5f) return 0;
  return target - dispensed;
}

bool Reassembler::feed(const uint8_t* data, size_t len, std::string& out) {
  if (len == 0) return false;
  if (data[0] == '{' && buf_.empty() && !discarding_) {
    out.assign(reinterpret_cast<const char*>(data), len);
    return true;
  }
  bool more = data[0] & 1;
  if (!discarding_) buf_.append(reinterpret_cast<const char*>(data + 1), len - 1);
  if (buf_.size() > kMax) {
    buf_.clear();
    discarding_ = true;
  }
  if (more) return false;
  if (discarding_) {
    discarding_ = false;
    return false;
  }
  out.swap(buf_);
  buf_.clear();
  return true;
}

}  // namespace core
