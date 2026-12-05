// Native unit tests for lib/feeder_core (plan.md §15 R10). Run on a PC: pio test -e native
#include <feeder_core.h>
#include <unity.h>

#include <cstring>
#include <string>

void setUp() {}
void tearDown() {}

// The same record and bytes are pinned in the Android app's LogCodecTest, so firmware and app can't drift.
static const uint8_t kFeedRecord[16] = {0x4C, 0x4A, 0xFE, 0x6A, 0x30, 0x75, 0x00, 0x00,
                                        0x66, 0x00, 0x04, 0x10, 0x01, 0x00, 0x94, 0x84};

static void test_crc16_check_value() {
  const char* s = "123456789";
  TEST_ASSERT_EQUAL_HEX16(0x29B1, core::crc16(reinterpret_cast<const uint8_t*>(s), 9));
}

static void test_record_bytes_match_the_app() {
  LogRecord r{};
  r.ts = 1795050060;
  r.bowl_mg = 30000;
  r.hopper_mm = 102;
  r.vbat_mv = 4100;
  r.type = static_cast<uint8_t>(RecordType::Feed);
  r.flags = 0;
  core::sealRecord(r);
  TEST_ASSERT_EQUAL_HEX8_ARRAY(kFeedRecord, reinterpret_cast<const uint8_t*>(&r), 16);
  TEST_ASSERT_TRUE(core::recordValid(r));
}

static void test_torn_record_is_invalid() {
  LogRecord r;
  memcpy(&r, kFeedRecord, 16);
  TEST_ASSERT_TRUE(core::recordValid(r));
  reinterpret_cast<uint8_t*>(&r)[3] ^= 0xFF;
  TEST_ASSERT_FALSE(core::recordValid(r));
}

static void test_semver() {
  TEST_ASSERT_LESS_THAN(0, core::compareSemver("v1.2.0", "1.10.0"));
  TEST_ASSERT_EQUAL(0, core::compareSemver("1.2.3", "1.2.3"));
  TEST_ASSERT_GREATER_THAN(0, core::compareSemver("2.0.0", "v1.9.9"));
  TEST_ASSERT_LESS_THAN(0, core::compareSemver("0.1.0", "0.1.1"));
}

static void test_top_up() {
  TEST_ASSERT_EQUAL_FLOAT(25.0f, core::topUpGrams(25, 0));     // nothing reached the bowl
  TEST_ASSERT_EQUAL_FLOAT(25.0f, core::topUpGrams(25, -3));    // scale noise / pet ate: never more than target
  TEST_ASSERT_EQUAL_FLOAT(15.0f, core::topUpGrams(25, 10));
  TEST_ASSERT_EQUAL_FLOAT(0.0f, core::topUpGrams(25, 12.5f));  // half reached: no top-up
  TEST_ASSERT_EQUAL_FLOAT(0.0f, core::topUpGrams(25, 30));
  TEST_ASSERT_EQUAL_FLOAT(0.0f, core::topUpGrams(0, 0));
}

static bool feedStr(core::Reassembler& r, const std::string& chunk, std::string& out) {
  return r.feed(reinterpret_cast<const uint8_t*>(chunk.data()), chunk.size(), out);
}

static void test_reassembler_whole_json() {
  core::Reassembler r;
  std::string out;
  TEST_ASSERT_TRUE(feedStr(r, R"({"cmd":"feed"})", out));
  TEST_ASSERT_EQUAL_STRING(R"({"cmd":"feed"})", out.c_str());
}

static void test_reassembler_chunks() {
  core::Reassembler r;
  std::string out;
  TEST_ASSERT_FALSE(feedStr(r, std::string("\x01{\"cmd\":", 8), out));
  TEST_ASSERT_FALSE(feedStr(r, std::string("\x01\"tare\"", 7), out));
  TEST_ASSERT_TRUE(feedStr(r, std::string("\x00}", 2), out));
  TEST_ASSERT_EQUAL_STRING(R"({"cmd":"tare"})", out.c_str());
  // and it is ready for the next message
  TEST_ASSERT_TRUE(feedStr(r, "{}", out));
  TEST_ASSERT_EQUAL_STRING("{}", out.c_str());
}

static void test_reassembler_drops_oversized() {
  core::Reassembler r;
  std::string out, big(1000, 'x');
  for (int i = 0; i < 5; i++) TEST_ASSERT_FALSE(feedStr(r, "\x01" + big, out));  // > 4096 bytes
  TEST_ASSERT_FALSE(feedStr(r, std::string("\x00", 1) + "end", out));          // last chunk of the junk
  TEST_ASSERT_TRUE(feedStr(r, "{\"ok\":1}", out));                              // recovers
  TEST_ASSERT_EQUAL_STRING("{\"ok\":1}", out.c_str());
}

int main() {
  UNITY_BEGIN();
  RUN_TEST(test_crc16_check_value);
  RUN_TEST(test_record_bytes_match_the_app);
  RUN_TEST(test_torn_record_is_invalid);
  RUN_TEST(test_semver);
  RUN_TEST(test_top_up);
  RUN_TEST(test_reassembler_whole_json);
  RUN_TEST(test_reassembler_chunks);
  RUN_TEST(test_reassembler_drops_oversized);
  return UNITY_END();
}
