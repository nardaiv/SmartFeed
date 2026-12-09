#include "display.h"

#include <U8g2lib.h>
#include <qrcode.h>  // ESP-IDF espressif/qrcode component, bundled with Arduino core 3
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
      if (s.batteryPresent) snprintf(buf, sizeof buf, "Battery: %umV", s.vbatMv);
      else snprintf(buf, sizeof buf, "Battery: none (USB)");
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
      u8g2.drawStr(0, 48, "smartfeed.local");
      snprintf(buf, sizeof buf, "Cloud: %s", app::toString(s.cloud));
      u8g2.drawStr(0, 60, buf);
      break;
    default:
      break;
  }
  u8g2.sendBuffer();
}

// Wi-Fi join QR (WIFI:S:<ssid>;T:WPA;P:<pass>;;). The encoder calls back synchronously, so a static
// origin is enough to pass the drawing position.
static int s_qrX = 0, s_qrY = 0, s_qrScale = 2;

static void drawQr(esp_qrcode_handle_t qr) {
  int size = esp_qrcode_get_size(qr);
  s_qrScale = (64 / size) >= 2 ? 2 : 1;
  int px = size * s_qrScale;
  s_qrY = (64 - px) / 2;
  s_qrX = 128 - px - s_qrY;
  u8g2.setDrawColor(1);
  u8g2.drawBox(s_qrX - 2, s_qrY - 2, px + 4, px + 4);  // light quiet zone (OLED: lit = white)
  u8g2.setDrawColor(0);
  for (int y = 0; y < size; y++)
    for (int x = 0; x < size; x++)
      if (esp_qrcode_get_module(qr, x, y)) u8g2.drawBox(s_qrX + x * s_qrScale, s_qrY + y * s_qrScale, s_qrScale, s_qrScale);
  u8g2.setDrawColor(1);
}

static String escapeWifi(const char* in) {  // the WIFI: format reserves \ ; , : "
  String out;
  for (const char* p = in; *p; p++) {
    if (strchr("\\;,:\"", *p)) out += '\\';
    out += *p;
  }
  return out;
}

void showSetup(const SetupInfo& info, bool qrPage) {
  u8g2.clearBuffer();
  u8g2.setFont(u8g2_font_6x10_tf);
  char buf[32];
  if (qrPage) {
    String text = "WIFI:S:" + escapeWifi(info.ssid) + ";T:WPA;P:" + escapeWifi(info.pass) + ";;";
    esp_qrcode_config_t cfg = {drawQr, 4, ESP_QRCODE_ECC_LOW};
    if (esp_qrcode_generate(&cfg, text.c_str()) != ESP_OK) {
      u8g2.drawStr(0, 30, "QR failed");
    }
    u8g2.drawStr(0, 10, "SETUP");
    u8g2.drawStr(0, 26, "Scan to");
    u8g2.drawStr(0, 37, "join the");
    u8g2.drawStr(0, 48, "feeder");
    u8g2.drawStr(0, 59, "WiFi");
  } else {
    u8g2.drawStr(0, 9, "SETUP - join WiFi:");
    u8g2.drawStr(0, 21, info.ssid);
    snprintf(buf, sizeof buf, "pass: %s", info.pass);
    u8g2.drawStr(0, 33, buf);
    u8g2.drawStr(0, 45, "open 192.168.4.1");
    snprintf(buf, sizeof buf, "or app: %s", info.bleName);
    u8g2.drawStr(0, 57, buf);
  }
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
