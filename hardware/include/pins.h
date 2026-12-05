#pragma once
// Single source of truth for wiring. See plan.md §4.2.
// ESP32-S3 DevKitC-1 N16R8. Avoid: 0/3/45/46 (strapping), 19/20 (USB), 26-37 (flash/PSRAM).
#include <driver/gpio.h>

namespace pins {

// Deep-sleep wake sources: must be RTC GPIOs (0..21), active LOW, used with ext1.
constexpr gpio_num_t BTN      = GPIO_NUM_1;   // tactile button to GND
constexpr gpio_num_t RTC_INT  = GPIO_NUM_2;   // DS3231 SQW/INT (open drain)

constexpr int HX711_DOUT = 4;
constexpr int HX711_SCK  = 5;

constexpr int US_TRIG = 6;
constexpr int US_ECHO = 7;                     // through 1k/2k divider (5V -> 3.3V)

constexpr int I2C_SDA = 8;                     // OLED 0x3C + DS3231 0x68
constexpr int I2C_SCL = 9;

constexpr int VBAT_ADC = 10;                   // ADC1_CH9, 100k/100k divider

constexpr int BUZZER = 11;

constexpr int LED_R = 12;                       // red LED   (GPIO -> 220 ohm -> long leg, short leg -> GND)
constexpr int LED_G = 13;                       // green LED
constexpr int LED_B = 14;                       // blue LED

constexpr gpio_num_t PERIPH_EN = GPIO_NUM_15;  // P-MOSFET gate, LOW = peripherals powered

constexpr int SERVO = 17;

constexpr uint64_t WAKE_MASK = (1ULL << BTN) | (1ULL << RTC_INT);

}  // namespace pins
