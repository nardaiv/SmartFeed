// Phase 1 bench test (pio run -e esp32s3-bench -t upload && pio device monitor)
// Serial commands:
//   s  = I2C scan          t = tare scale         c<grams> = calibrate with known weight, e.g. c200
//   w  = read weight       u = ultrasonic (mm)    a<deg> = servo angle, e.g. a75
//   b  = buzzer chime      r/g/l = LED red/green/blue    o = OLED test
#include <Arduino.h>
#include <HX711.h>
#include <U8g2lib.h>
#include <Wire.h>

#include "app_config.h"
#include "pins.h"

static HX711 hx;
static U8G2_SSD1306_128X64_NONAME_F_HW_I2C oled(U8G2_R0, U8X8_PIN_NONE);
static float factor = 420.0f;

static void servoAngle(float deg) {
  float us = cfg::SERVO_MIN_US + (cfg::SERVO_MAX_US - cfg::SERVO_MIN_US) * (deg / 180.0f);
  ledcWrite(pins::SERVO, static_cast<uint32_t>(us / 20000.0f * 16383));
}

static uint16_t ultrasonicMm() {
  digitalWrite(pins::US_TRIG, LOW);
  delayMicroseconds(2);
  digitalWrite(pins::US_TRIG, HIGH);
  delayMicroseconds(10);
  digitalWrite(pins::US_TRIG, LOW);
  return pulseIn(pins::US_ECHO, HIGH, 30000) * 0.343f / 2;
}

void setup() {
  Serial.begin(115200);
  delay(1500);
  pinMode(pins::PERIPH_EN, OUTPUT);
  digitalWrite(pins::PERIPH_EN, LOW);
  Wire.begin(pins::I2C_SDA, pins::I2C_SCL);
  hx.begin(pins::HX711_DOUT, pins::HX711_SCK);
  hx.set_scale(factor);
  pinMode(pins::US_TRIG, OUTPUT);
  pinMode(pins::US_ECHO, INPUT);
  ledcAttach(pins::SERVO, 50, 14);
  ledcAttach(pins::BUZZER, 2000, 10);
  ledcAttach(pins::LED_R, 5000, 8);
  ledcAttach(pins::LED_G, 5000, 8);
  ledcAttach(pins::LED_B, 5000, 8);
  oled.begin();
  servoAngle(cfg::GATE_CLOSED_DEG);
  Serial.println("bench ready: s t c<g> w u a<deg> b r g l o");
}

void loop() {
  if (!Serial.available()) return;
  String line = Serial.readStringUntil('\n');
  line.trim();
  if (line.isEmpty()) return;
  char cmd = line[0];
  float arg = line.substring(1).toFloat();
  switch (cmd) {
    case 's':
      for (uint8_t a = 1; a < 127; a++) {
        Wire.beginTransmission(a);
        if (Wire.endTransmission() == 0) Serial.printf("I2C device at 0x%02X\n", a);
      }
      break;
    case 't': hx.tare(20); Serial.println("tared"); break;
    case 'c':
      factor = hx.get_value(20) / arg;
      hx.set_scale(factor);
      Serial.printf("factor = %.3f  (put this in config.scale.factor)\n", factor);
      break;
    case 'w': Serial.printf("%.1f g\n", hx.get_units(10)); break;
    case 'u': Serial.printf("%u mm\n", ultrasonicMm()); break;
    case 'a': servoAngle(arg); Serial.printf("servo %.0f deg\n", arg); break;
    case 'b':
      for (int f : {1047, 1319, 1568}) { ledcWriteTone(pins::BUZZER, f); delay(150); }
      ledcWriteTone(pins::BUZZER, 0);
      break;
    case 'r': ledcWrite(pins::LED_R, 255); ledcWrite(pins::LED_G, 0); ledcWrite(pins::LED_B, 0); break;
    case 'g': ledcWrite(pins::LED_R, 0); ledcWrite(pins::LED_G, 255); ledcWrite(pins::LED_B, 0); break;
    case 'l': ledcWrite(pins::LED_R, 0); ledcWrite(pins::LED_G, 0); ledcWrite(pins::LED_B, 255); break;
    case 'o':
      oled.clearBuffer();
      oled.setFont(u8g2_font_7x14B_tf);
      oled.drawStr(0, 30, "OLED OK");
      oled.sendBuffer();
      break;
    default: Serial.println("?"); break;
  }
}
