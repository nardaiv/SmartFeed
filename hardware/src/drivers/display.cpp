#include "display.h"

#include <U8g2lib.h>
#include <time.h>

namespace display {

// Full frame buffer (1 KB): simple, plenty of RAM on the S3.
static U8G2_SSD1306_128X64_NONAME_F_HW_I2C u8g2(U8G2_R0, U8X8_PIN_NONE);

void begin() {
  u8g2.begin();
  u8g2.setContrast(128);
}

static void header(const Status& s) {
  char clock[12] = "--:--";
  time_t now = time(nullptr);
  if (now > 1700000000) {
    struct tm t;
    localtime_r(&now, &t);
    strftime(clock, sizeof clock, "%H:%M", &t);
  }
  u8g2.setFont(u8g2_font_6x10_tf);
  u8g2.drawStr(0, 9, clock);
  if (!s.timeSynced) u8g2.drawStr(32, 9, "!");  // time not synchronised
  // Right side: mode + link icons (text glyphs keep the scaffold simple)
  char right[20];
  snprintf(right, sizeof right, "%s %s%s%s", app::toString(s.mode),
           s.wifi == LinkState::Up ? "W" : "-", s.ble == LinkState::Up ? "B" : "-",
           s.cloud == LinkState::Up ? "C" : "-");
  u8g2.drawStr(128 - u8g2.getStrWidth(right), 9, right);
  u8g2.drawHLine(0, 11, 128);
}

void render(Screen screen, const Status& s) {
  u8g2.clearBuffer();
  header(s);
  char buf[32];
  switch (screen) {
    case Screen::Home: {
      u8g2.setFont(u8g2_font_logisoso16_tf);
      snprintf(buf, sizeof buf, "%.0fg", s.bowlG);
      u8g2.drawStr(0, 34, buf);
      snprintf(buf, sizeof buf, "%u%%", s.hopperPct);
      u8g2.drawStr(80, 34, buf);
      u8g2.setFont(u8g2_font_6x10_tf);
      u8g2.drawStr(0, 46, "bowl");
      u8g2.drawStr(80, 46, "hopper");
      if (s.nextFeedTs) {
        time_t nf = s.nextFeedTs;
        struct tm t;
        localtime_r(&nf, &t);
        snprintf(buf, sizeof buf, "Next %02d:%02d  %.0fg", t.tm_hour, t.tm_min, s.nextFeedG);
      } else {
        snprintf(buf, sizeof buf, "No schedule");
      }
      u8g2.drawStr(0, 62, buf);
      break;
    }
    case Screen::Detail:
      u8g2.setFont(u8g2_font_6x10_tf);
      snprintf(buf, sizeof buf, "Feeder: %s", app::toString(s.feeder));
      u8g2.drawStr(0, 24, buf);
      snprintf(buf, sizeof buf, "Hopper: %umm", s.hopperMm);
      u8g2.drawStr(0, 36, buf);
      snprintf(buf, sizeof buf, "Battery: %umV", s.vbatMv);
      u8g2.drawStr(0, 48, buf);
      snprintf(buf, sizeof buf, "FW %s", FW_VERSION);
      u8g2.drawStr(0, 60, buf);
      break;
    case Screen::Network:
      u8g2.setFont(u8g2_font_6x10_tf);
      snprintf(buf, sizeof buf, "WiFi: %s %ddBm", app::toString(s.wifi), s.rssi);
      u8g2.drawStr(0, 24, buf);
      snprintf(buf, sizeof buf, "IP: %s", s.ip[0] ? s.ip : "-");
      u8g2.drawStr(0, 36, buf);
      u8g2.drawStr(0, 48, "petfeeder.local");
      snprintf(buf, sizeof buf, "Cloud: %s", app::toString(s.cloud));
      u8g2.drawStr(0, 60, buf);
      break;
    default:
      break;
  }
  u8g2.sendBuffer();
}

void showSetup(const SetupInfo& info) {
  u8g2.clearBuffer();
  u8g2.setFont(u8g2_font_6x10_tf);
  u8g2.drawStr(0, 9, "SETUP - join WiFi:");
  u8g2.drawStr(0, 21, info.ssid);
  char buf[32];
  snprintf(buf, sizeof buf, "pass: %s", info.pass);
  u8g2.drawStr(0, 33, buf);
  u8g2.drawStr(0, 45, "open 192.168.4.1");
  snprintf(buf, sizeof buf, "or app: %s", info.bleName);
  u8g2.drawStr(0, 57, buf);
  // TODO(Phase 6): draw a WiFi QR code (WIFI:S:<ssid>;T:WPA;P:<pass>;;) on the right half.
  u8g2.sendBuffer();
}

void showMessage(const char* line1, const char* line2) {
  u8g2.clearBuffer();
  u8g2.setFont(u8g2_font_7x14B_tf);
  u8g2.drawStr(0, 28, line1);
  if (line2) {
    u8g2.setFont(u8g2_font_6x10_tf);
    u8g2.drawStr(0, 48, line2);
  }
  u8g2.sendBuffer();
}

void showPasskey(uint32_t passkey) {
  char buf[16];
  snprintf(buf, sizeof buf, "%06lu", static_cast<unsigned long>(passkey));
  u8g2.clearBuffer();
  u8g2.setFont(u8g2_font_6x10_tf);
  u8g2.drawStr(0, 10, "Bluetooth pairing code");
  u8g2.setFont(u8g2_font_logisoso22_tn);
  u8g2.drawStr(10, 48, buf);
  u8g2.sendBuffer();
}

void showOtaProgress(uint8_t pct) {
  u8g2.clearBuffer();
  u8g2.setFont(u8g2_font_6x10_tf);
  u8g2.drawStr(0, 10, "Updating firmware...");
  u8g2.drawFrame(0, 28, 128, 12);
  u8g2.drawBox(2, 30, (124 * pct) / 100, 8);
  char buf[8];
  snprintf(buf, sizeof buf, "%u%%", pct);
  u8g2.drawStr(54, 56, buf);
  u8g2.sendBuffer();
}

void sleep(bool on) { u8g2.setPowerSave(on ? 1 : 0); }

}  // namespace display
