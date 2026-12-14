<h1><img src="assets/logo.svg" alt="" width="36" align="top"> SmartFeed</h1>

A smart pet feeder built on the ESP32-S3. It feeds by weight, on a schedule, and can be controlled from a phone or a browser.

<p align="center">
  <a href="https://github.com/nardaiv/SmartFeed/actions/workflows/ci.yml"><img src="https://github.com/nardaiv/SmartFeed/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
  <a href="https://github.com/nardaiv/SmartFeed/releases/latest"><img src="https://img.shields.io/github/v/release/nardaiv/SmartFeed" alt="Release"></a>
  <br>
  <img src="https://img.shields.io/badge/ESP32--S3-E7352C?logo=espressif&logoColor=white" alt="ESP32-S3">
  <img src="https://img.shields.io/badge/PlatformIO-F5822A?logo=platformio&logoColor=white" alt="PlatformIO">
  <img src="https://img.shields.io/badge/C++-00599C?logo=cplusplus&logoColor=white" alt="C++">
  <img src="https://img.shields.io/badge/FreeRTOS-3E8E41" alt="FreeRTOS">
  <img src="https://img.shields.io/badge/React-20232A?logo=react&logoColor=61DAFB" alt="React">
  <img src="https://img.shields.io/badge/TypeScript-3178C6?logo=typescript&logoColor=white" alt="TypeScript">
  <img src="https://img.shields.io/badge/Vite-646CFF?logo=vite&logoColor=white" alt="Vite">
  <img src="https://img.shields.io/badge/Go-00ADD8?logo=go&logoColor=white" alt="Go">
  <img src="https://img.shields.io/badge/SQLite-003B57?logo=sqlite&logoColor=white" alt="SQLite">
  <img src="https://img.shields.io/badge/Kotlin-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin">
  <img src="https://img.shields.io/badge/Jetpack%20Compose-4285F4?logo=jetpackcompose&logoColor=white" alt="Jetpack Compose">
  <img src="https://img.shields.io/badge/Docker-2496ED?logo=docker&logoColor=white" alt="Docker">
</p>

## About

SmartFeed is an automatic pet feeder that weighs every portion. It feeds on a schedule, warns when the food runs low and records how much was eaten. It works on your home network without an account, and an optional server adds access from anywhere.

## Features

- **Weighed portions:** a load cell closes the gate at the target weight.
- **Scheduled and manual feeding:** from the schedule, the web page, the app or the button.
- **Food level:** an ultrasonic sensor warns when the container is nearly empty.
- **Statistics:** meals, daily totals and days until the food runs out.
- **Wireless updates:** signed firmware and web page from GitHub Releases.
- **ECO mode:** deep sleep with Wi-Fi and Bluetooth off.

## How it works

```mermaid
flowchart LR
    App["Android app"] <-->|Wi-Fi or Bluetooth| Feeder["Feeder (ESP32-S3)"]
    Browser["Web browser"] <-->|Wi-Fi| Feeder
    Feeder <-->|Internet| Cloud["Cloud server (optional)"]
    Cloud <-->|Internet| Remote["App or browser away from home"]
```

The feeder does the feeding and keeps its own schedule and history, so it keeps working if the phone or internet is unavailable.

## Android app

- Sets up a new feeder over Bluetooth, with no Wi-Fi needed
- Shows live bowl weight and food level, and feeds with one tap
- Edits the schedule and feeder settings
- Shows eating statistics
- Updates the feeder over Wi-Fi or Bluetooth
- Sends notifications for low food and faults

## Web page and cloud

The feeder serves its own web page at `http://smartfeed.local`, with an optional PIN. The cloud server is a separate program you host yourself. It offers the same controls from outside your home, using an email or Google account.

## Hardware

- ESP32-S3 DevKitC-1 **N16R8**
- 5 kg load cell with HX711
- HC-SR04 ultrasonic sensor
- MG90S servo
- SSD1306 0.96" OLED screen
- Passive buzzer, three LEDs and a push button

| Button hold | Action |
| --- | --- |
| Under 1 s | Next screen, allow a new phone to pair |
| 1 to 3 s | Feed now |
| 3 to 10 s | Switch between normal and ECO mode |
| 10 s or more | Setup mode |

## Getting started

Steps 1 to 3 are enough for home use.

1. **Wire the parts**

   | Part | Connect to |
   | --- | --- |
   | Push button | GPIO 1 and GND |
   | HX711 (3.3 V) | DT to GPIO 4, SCK to GPIO 5 |
   | HC-SR04 (3.3 V) | TRIG to GPIO 6, ECHO to GPIO 7 through a 1k resistor |
   | OLED (3.3 V) | SDA to GPIO 8, SCL to GPIO 9 |
   | DS3231, optional (3.3 V) | SDA and SCL as the OLED, SQW to GPIO 2 |
   | Buzzer | GPIO 11 and GND |
   | Red, green, blue LEDs | GPIO 12, 13, 14, each through 220 ohm |
   | Servo (5 V) | Signal to GPIO 17 |


2. **Upload the firmware and web page**

   Needs [PlatformIO](https://platformio.org/) and Node.js 22.

   ```sh
   cd frontend
   npm install
   npm run build:device

   cd ../hardware
   pio run -t upload        # firmware
   pio run -t uploadfs      # web page
   ```

   Then set up Wi-Fi:

   - The screen shows a Wi-Fi name (`SmartFeed-XXXX`). Join it.
   - Open `http://192.168.4.1` and enter your home Wi-Fi.
   - After the restart, open `http://smartfeed.local` or the feeder's IP address.

3. **Install the Android app**

   Download the APK from the [latest release](https://github.com/nardaiv/SmartFeed/releases/latest), or build it:

   ```sh
   cd mobile/android-kotlin
   ./gradlew installDebug
   ```

   Open the app and search for the feeder. On older Android versions, turn on Location for Bluetooth search.

4. **Run the cloud server (optional)**

   **On your computer**

   Needs Go 1.26 and Node.js 22.

   ```sh
   cd frontend
   npm run build:cloud

   cd ../backend
   PUBLIC_URL=http://YOUR_PC_IP:8080 go run ./cmd/server
   ```

   Open `http://localhost:8080` and create an account. To pair, connect the app to the feeder, open **Settings > Cloud account and remote alerts** and enter `http://YOUR_PC_IP:8080`.

   <details>
   <summary><b>On a VPS with your own domain</b></summary>

   1. In Cloudflare, add an `A` record pointing to the server, set to **DNS only**.
   2. Connect with SSH, install Docker and allow ports 22, 80 and 443.
   3. Copy `docker-compose.yml`, `Caddyfile` and `.env.example` from `backend/` into a folder named `smartfeed`.
   4. Rename `.env.example` to `.env` and set `DOMAIN` and `PUBLIC_URL`.
   5. Start it:

      ```sh
      docker compose create
      docker run --rm -v smartfeed_data:/data alpine chown -R 65532:65532 /data
      docker compose up -d
      ```

   Open your domain, create your account, then set `SIGNUP_ENABLED=false` and run `docker compose up -d` again.

   </details><br>

5. **Publish an update**

   Once, create your signing key with `scripts/gen-signing-key.sh`, add the private key as the GitHub secret `FW_SIGNING_KEY`, commit the public key and upload the firmware over USB.

   For each release:

   ```sh
   git tag v1.0.0
   git push origin v1.0.0
   ```

   GitHub Actions builds the files. Then update from the web page or the app. The new version number must be higher than the feeder's; builds uploaded from your computer report `0.1.0`.

## Folder structure

```text
SmartFeed/
├── hardware/            Firmware (PlatformIO)
│   ├── src/core/        Shared state, timer, watchdog, JSON
│   ├── src/drivers/     Scale, servo, ultrasonic, display, button, buzzer, LED
│   ├── src/services/    Feeding, Wi-Fi, Bluetooth, web API, OTA, power, storage
│   ├── lib/             Pure logic, testable on a PC
│   └── include/         Pins and settings
├── frontend/            Web page (React), used by both the feeder and the cloud
├── backend/             Cloud server (Go), Docker Compose and Caddy files
├── mobile/              Android app (Kotlin, Jetpack Compose)
├── scripts/             Signing and project setup scripts
├── .github/workflows/   Tests and release automation
└── assets/              Logo
```

## Credits

The logo is the Lucide "paw-print" icon (ISC license). The font is Mulish (SIL Open Font License).
