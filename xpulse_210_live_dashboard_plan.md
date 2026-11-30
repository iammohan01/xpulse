# Complete Engineering Plan: Hero XPulse 210 Live Telemetry Dashboard (CAN Bus + BLE)

> **Revision 2 — 2026-12-01.** Adds a zero-cost pre-flight verification step
> (§3A), app-side preparation that lands before the hardware (§9A), and
> corrections from review: the CAN IDs in §8 are *placeholders to be decoded*,
> the 6-pin pinout must be meter-verified before first power-up, and a 10 Hz
> fallback rate is documented for phones that drop 20 Hz notifies.

---

## 1. System Architecture Overview

The **Hero XPulse 210** uses two separate communication paths:
1. **Cluster Native BLE (Phone → Bike):** Acts primarily as a one-way notification sink for turn-by-turn navigation, caller ID, and SMS alerts. It does **not** stream real-time high-frequency engine/chassis telemetry.
2. **Internal CAN Bus (ECU / ABS / Cluster ↔ Diagnostic Port):** Operates at **500 kbps (ISO 11898 / ISO 15765-4)** and carries real-time RPM, speed, gear position, coolant temperature, fuel level, side-stand/kill-switch states, battery voltage, and total odometer readings.

### Dual-BLE Connection Architecture
Your mobile dashboard app connects to **two BLE peripherals simultaneously** (supported natively by Android and iOS BLE stacks):
* **Peripheral A (Stock XPulse 210 TFT Cluster):** Receives turn-by-turn navigation and call/SMS alerts from your phone (already implemented).
* **Peripheral B (Custom ESP32 CAN-to-BLE Bridge):** Passively sniffs raw CAN frames from the under-seat **6-pin Euro 5 / BS6 diagnostic port** in **Listen-Only mode** and streams packed binary telemetry packets to your phone at **20 Hz (every 50 ms)**.

---

## 2. Bill of Materials (BOM) & Cost Breakdown (India)

All parts are available from Indian electronics retailers (**Robu.in**, **ElectronicsComp**, **Amazon.in**) or local electrical hardware stores.

| Component | Recommended Specification | Estimated Cost (INR) | Where to Buy |
| :--- | :--- | :--- | :--- |
| **Microcontroller** | **ESP32 DevKit V1** (30-pin/38-pin) or **ESP32-C3 SuperMini** (Native TWAI CAN 2.0 + BLE 4.2/5.0) | ₹250 – ₹450 | Robu.in, ElectronicsComp, Amazon.in |
| **CAN Transceiver** | **SN65HVD230** 3.3V CAN Bus Module *(Do NOT use 5V TJA1050 without a level shifter)* | ₹120 – ₹200 | Robu.in, Amazon.in |
| **DC-DC Buck Converter** | **LM2596** or **MP1584EN** Adjustable Step-Down Module (12V–14.4V input → 5.0V output) | ₹70 – ₹140 | Robu.in, ElectronicsComp |
| **Bike Diagnostic Plug** | **6-Pin Euro 5 / BS6 Motorcycle Male Plug** (Red ISO 19689 connector with pigtail wires, or cut from a 6-pin-to-16-pin OBD2 cable) | ₹200 – ₹350 | Amazon.in, Flipkart, local auto-diagnostic shops |
| **Enclosure & Insulation** | **ABS Plastic Project Box** (`70×45×30mm` or `100×60×25mm`), heat-shrink tubing, EVA foam padding, zip ties, RTV silicone | ₹80 – ₹150 | Robu.in or local electrical shop |
| **Shipping** | Consolidated single-cart shipping | ₹50 – ₹100 | — |
| **Total Hardware Cost** | — | **₹850 – ₹1,450** | *(Software & tools: ₹0)* |

*(Optional one-time tools if not already owned: basic digital multimeter + soldering iron kit ≈ ₹350–₹500).*

---

## 3. Warranty & Electrical Safety Guidelines

1. **Zero Factory Wire Cutting:** The red **6-pin Euro 5 diagnostic port** sits under the rider seat covered by a rubber dust cap. Using a matching male 6-pin plug means **zero splicing or stripping** of the bike's stock wiring harness.
2. **No Direct Battery Connection Needed:** Power is drawn directly from **Pin 6 (`+12V` Ignition-Switched)** and **Pin 4 (`GND`)** on the 6-pin diagnostic connector. When the ignition key is turned **OFF**, power cuts completely—preventing overnight battery drain.
3. **Strict Listen-Only Mode:** The ESP32 TWAI driver must be configured in `TWAI_MODE_LISTEN_ONLY`. In this mode, the transceiver never transmits dominant bits, ACK bits, or error frames onto the bus, preventing ECU fault codes or Check Engine Light (MIL) triggers.
4. **Service Center Best Practice:** Unplug the 6-pin connector and reinstall the factory rubber dust cap before scheduled Hero MotoCorp service visits so technicians have unobstructed access to the diagnostic port and cannot attribute unrelated electrical issues to an aftermarket accessory.

---

## 3A. Pre-Flight Verification (Do This Before Ordering Anything — ₹0)

**Step 1 — Confirm the port exists.** Remove the rider seat and locate the red **6-pin Euro 5 / BS6 diagnostic connector** under a rubber dust cap. Photograph it. BS6 Phase 2 mandates the port, so it should be there on every Xpulse 210 variant — but confirm before spending a rupee.

**Step 2 — Verify the pinout with a multimeter.** The pin assignments used throughout this plan (Pin 1 = CAN-H, Pin 2 = CAN-L, Pin 4 = GND, Pin 6 = +12V) come from generic Euro 5 documentation; **Hero's actual layout must be confirmed on your bike:**

| Check | Method | Expected |
| :--- | :--- | :--- |
| GND pin | Continuity to battery negative / frame | < 1 Ω |
| +12V pin | Voltage, ignition ON vs OFF | ~12.6–14.4 V with key ON, **0 V with key OFF** |
| CAN-H / CAN-L | Voltage to GND, ignition ON, bus active | CAN-H ≈ 2.5–3.5 V, CAN-L ≈ 1.5–2.5 V, both wiggling |
| CAN termination | Resistance CAN-H ↔ CAN-L, ignition OFF | ≈ 60 Ω (two 120 Ω terminators in parallel) |

⚠️ **If Pin 6 reads +12V with the key OFF**, it is a permanent-battery feed, not ignition-switched — either find the true switched pin or budget a separate switched tap, otherwise the ESP32 will drain the battery overnight. The ~60 Ω termination reading confirms the bus ends are already terminated (this is why §4.1 removes the transceiver module's own 120 Ω resistor).

---

## 4. Hardware Preparation & Pin-to-Pin Wiring

### Step 4.1: Critical Pre-Assembly Checks (Do Before Connecting ESP32)
1. **Calibrate Buck Converter to 5.0V:** Connect a 12V bench supply (or bike battery) to `IN+` and `IN-` of the buck converter. Turn the brass potentiometer screw while measuring `OUT+` and `OUT-` with a multimeter until it reads **5.00V** (±0.05V). Apply a drop of nail polish or hot glue to lock the screw against vibration. *(Feeding raw 12V into the ESP32 will destroy it immediately.)*
2. **Remove the 120Ω Termination Resistor:** Inspect the **SN65HVD230** module for a tiny surface-mount resistor labeled `120` bridging `CANH` and `CANL`. Desolder/remove this resistor—your XPulse 210's CAN bus is already terminated at both ends (ECU and TFT cluster).

### Step 4.2: Complete Pinout Table

| Source: 6-Pin Euro 5 Plug | Buck Converter | SN65HVD230 Transceiver | ESP32 DevKit V1 | Function |
| :--- | :--- | :--- | :--- | :--- |
| **Pin 6** (`+12V` Switched) | `IN+` | — | — | Ignition-switched 12V input |
| **Pin 4** (`GND`) | `IN-` & `OUT-` | `GND` | `GND` | Common vehicle ground |
| *(Buck `OUT+` 5.0V)* | `OUT+` (5.0V) | — | `VIN` / `5V` | Regulated 5V microcontroller power |
| *(ESP32 `3V3` Pin)* | — | `3V3` / `VCC` | `3V3` | 3.3V transceiver logic power |
| **Pin 1** (`CAN-H`) | — | `CANH` | — | CAN High differential line |
| **Pin 2** (`CAN-L`) | — | `CANL` | — | CAN Low differential line |
| *(Pins 3 & 5)* | — | — | — | Unused (tape/heat-shrink ends) |
| — | — | `CTX` (or `TX`) | `GPIO 5` | CAN Transmit (disabled in Listen-Only) |
| — | — | `CRX` (or `RX`) | `GPIO 4` | CAN Receive |

### Step 4.3: Waterproofing & Mounting
1. Slide large heat-shrink tubing (or wrap Kapton/electrical tape) individually around the ESP32, buck converter, and SN65HVD230 boards so they cannot short against each other.
2. Line the inside of the ABS project box with thin EVA foam or sponge to absorb off-road trail vibrations.
3. Route the 4-wire pigtail through a small notch in the box and seal the notch and lid seam with **RTV silicone sealant** or hot glue.
4. Zip-tie the enclosure securely to a frame rail under the rider seat, away from the exhaust header and rear tire splash zone.

---

## 5. Phase-by-Phase Execution Timeline

* **Day 0 (Pre-flight, ₹0):** §3A — confirm the 6-pin port exists, meter-verify GND / +12V-switched / CAN-H / CAN-L, and read the ~60 Ω bus termination. Order the BOM only after this passes.
* **Days 0–14 (App-side, parallel):** §9A — `TelemetryService`, packet decoder + tests, state plumbing, dev-screen telemetry viewer. No hardware needed; finishes before the parts arrive.
* **Days 1–3 (Procurement & Prep):** Order BOM components, calibrate the buck converter to 5.0V, and remove the 120Ω resistor on the SN65HVD230.
* **Day 4 (Assembly & Bench Flash):** Wire all 4 connections, flash the Listen-Only CAN Sniffer sketch, and verify clean serial output on the workbench.
* **Days 5–6 (CAN Capture & Signal Decoding):** Connect to the XPulse 210 under-seat port via laptop USB, confirm **500 kbps** baud rate, and isolate CAN Arbitration IDs for each dashboard metric. **This is the real reverse-engineering work** — every ID and byte offset in §8 is a placeholder until proven here.
* **Days 7–8 (BLE GATT Server Firmware):** Flash the combined CAN-parser + BLE GATT Notify firmware onto the ESP32.
* **Days 9–11 (Mobile App Integration):** With §9A done, this shrinks to: flash → open the dev-screen telemetry viewer → confirm live decoded values, rate, and checksum health. Then build the gauge UI on proven data.
* **Days 12–14 (Enclose & Road Test):** Seal the ABS box, zip-tie under the seat, verify zero current draw with key OFF, and test on-road.

---

## 6. ESP32 Firmware: Stage 1 (Listen-Only CAN Sniffer)

Use this sketch in **Arduino IDE** (with ESP32 board support installed) to log raw CAN frames over USB Serial at `115200` baud and discover your bike's CAN IDs.

```cpp
#include "driver/twai.h"

#define CAN_TX_PIN GPIO_NUM_5
#define CAN_RX_PIN GPIO_NUM_4

void setup() {
  Serial.begin(115200);
  delay(1000);

  // Strictly passive Listen-Only mode: zero bus interference
  twai_general_config_t g_config = TWAI_GENERAL_CONFIG_DEFAULT(CAN_TX_PIN, CAN_RX_PIN, TWAI_MODE_LISTEN_ONLY);
  twai_timing_config_t t_config = TWAI_TIMING_CONFIG_500KBITS(); // Standard BS6 Phase 2 baud rate
  twai_filter_config_t f_config = TWAI_FILTER_CONFIG_ACCEPT_ALL();

  if (twai_driver_install(&g_config, &t_config, &f_config) != ESP_OK) {
    Serial.println("ERROR: Failed to install TWAI driver");
    return;
  }

  if (twai_start() != ESP_OK) {
    Serial.println("ERROR: Failed to start TWAI driver");
    return;
  }

  Serial.println("Listening to Hero XPulse 210 CAN Bus at 500 kbps...");
}

void loop() {
  twai_message_t message;
  if (twai_receive(&message, pdMS_TO_TICKS(10)) == ESP_OK) {
    Serial.print("ID:0x");
    Serial.print(message.identifier, HEX);
    Serial.print(" DLC:");
    Serial.print(message.data_length_code);
    Serial.print(" DATA:");

    for (int i = 0; i < message.data_length_code; i++) {
      if (message.data[i] < 0x10) Serial.print("0");
      Serial.print(message.data[i], HEX);
      Serial.print(" ");
    }
    Serial.println();
  }
}
```

---

## 7. CAN Signal & Odometer Decoding Guide

Capture isolated 10-second serial logs while performing **one physical action at a time** so you can pinpoint exact Arbitration IDs and byte offsets:

| Telemetry Metric | Test Procedure on XPulse 210 | Expected Hex Behavior |
| :--- | :--- | :--- |
| **Gear Position** | Ignition ON, Engine OFF. Shift `N → 1 → N → 2 → 3 → 4 → 5 → 6` | Single byte stepping cleanly (`0x00` = N, `0x01` = 1st, `0x02` = 2nd, etc.) |
| **Side Stand & Kill Switch** | Ignition ON, Engine OFF. Flip side stand up/down; toggle kill switch | Single bit flip (`0x00` ↔ `0x01` or bitmask change in a status byte) |
| **Indicators & High Beam** | Toggle left/right turn signals and high-beam flasher | Dedicated status bits toggling in sync with lights |
| **Engine RPM** | Engine ON in Neutral. Hold idle (~1,400 RPM), then hold ~3,000 RPM | 16-bit integer (2 bytes) scaling proportionally with engine revs |
| **Wheel / Vehicle Speed** | Bike on center stand (or rolling). Spin front/rear wheel | 16-bit integer (2 bytes) rising from `0x0000` when wheel rotates |
| **Coolant / Engine Temp** | Cold start → idle warm-up for 3–4 minutes | Single byte incrementing steadily (often `Raw_Byte - 40 = °C`) |
| **Fuel Level** | Log before and after refueling | Single byte changing based on fuel tank float resistance |
| **Total Odometer (km)** | Log before a ride, ride **1–2 km** until cluster km ticks up, log again | 3-byte or 4-byte integer stored in cluster EEPROM incrementing by `+1` (or `+10` if stored in `0.1 km` units) |

*(Backup Distance Calculation: If the odometer CAN ID takes time to isolate, your app can immediately compute **Trip A / Trip B** and **Lifetime App Distance** by integrating live CAN speed over time: `Distance += Speed_kmh * (delta_ms / 3600000.0)` and persisting to local storage.)*

---

## 8. BLE GATT Protocol & ESP32 Stage 2 Firmware

Once your CAN IDs are mapped, run this production firmware on the ESP32. It parses incoming CAN frames into a compact **12-byte binary packet** and broadcasts it via BLE Notify at **20 Hz (50 ms interval)**.

### 8.1 BLE GATT Specification
* **Device Name:** `XPulse210-Telemetry`
* **Service UUID:** `4fafc201-1fb5-459e-8fcc-c5c9c331914b`
* **Characteristic UUID (Notify):** `beb5483e-36e1-4688-b7f5-ea07361b26a8`

### 8.2 12-Byte Telemetry Packet Layout (Big-Endian)

| Byte Offset | Field | Data Type | Scaling / Encoding |
| :--- | :--- | :--- | :--- |
| `0 – 1` | Engine RPM | `uint16` | Direct value (e.g., `0x0578` = `1400` RPM) |
| `2` | Vehicle Speed | `uint8` | Direct km/h (`0 – 255`) |
| `3` | Gear Position | `uint8` | `0` = Neutral, `1–6` = Gears `1–6` |
| `4` | Coolant Temp | `uint8` | °C (`Raw - 40` offset applied on ESP32) |
| `5` | Fuel Level | `uint8` | Percentage (`0 – 100%`) |
| `6` | Status Bitmask | `uint8` | `Bit 0`: Side Stand, `Bit 1`: High Beam, `Bit 2`: Left Ind, `Bit 3`: Right Ind, `Bit 4`: ABS |
| `7` | Battery Voltage | `uint8` | `Volts × 10` (e.g., `142` = `14.2V`) |
| `8 – 10` | Total Odometer | `uint24` | Total kilometers (`0 – 16,777,215` km) |
| `11` | XOR Checksum | `uint8` | `Byte[0] ^ Byte[1] ^ ... ^ Byte[10]` |

### 8.3 Production ESP32 Code (CAN Parser + BLE GATT Server)

```cpp
#include "driver/twai.h"
#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLEUtils.h>
#include <BLE2902.h>

#define CAN_TX_PIN GPIO_NUM_5
#define CAN_RX_PIN GPIO_NUM_4

#define SERVICE_UUID        "4fafc201-1fb5-459e-8fcc-c5c9c331914b"
#define CHARACTERISTIC_UUID "beb5483e-36e1-4688-b7f5-ea07361b26a8"

// ⚠️ PLACEHOLDERS. Hero's CAN ID map is undocumented; these IDs and the byte
// offsets in parseCanFrame() MUST be replaced with what you decode in Days 5–6
// (§7). Do not trust any value here until it is confirmed against a capture
// from your own bike.
#define CAN_ID_RPM_SPEED   0x110
#define CAN_ID_GEAR_STATUS 0x220
#define CAN_ID_TEMP_FUEL   0x330
#define CAN_ID_ODOMETER    0x440

BLECharacteristic *pTelemetryChar;
bool deviceConnected = false;

// Live telemetry state variables
uint16_t rpm = 0;
uint8_t speedKmh = 0;
uint8_t gear = 0;
uint8_t coolantTempC = 0;
uint8_t fuelPct = 0;
uint8_t statusMask = 0;
uint8_t batteryVoltsX10 = 0;
uint32_t odometerKm = 0;

unsigned long lastNotifyMs = 0;

class ServerCallbacks : public BLEServerCallbacks {
  void onConnect(BLEServer* pServer) { deviceConnected = true; }
  void onDisconnect(BLEServer* pServer) {
    deviceConnected = false;
    BLEDevice::startAdvertising(); // Auto-restart advertising on disconnect
  }
};

void setup() {
  Serial.begin(115200);

  // 1. Initialize TWAI CAN in Listen-Only Mode (500 kbps)
  twai_general_config_t g_config = TWAI_GENERAL_CONFIG_DEFAULT(CAN_TX_PIN, CAN_RX_PIN, TWAI_MODE_LISTEN_ONLY);
  twai_timing_config_t t_config = TWAI_TIMING_CONFIG_500KBITS();
  twai_filter_config_t f_config = TWAI_FILTER_CONFIG_ACCEPT_ALL();
  twai_driver_install(&g_config, &t_config, &f_config);
  twai_start();

  // 2. Initialize BLE GATT Server
  BLEDevice::init("XPulse210-Telemetry");
  BLEServer *pServer = BLEDevice::createServer();
  pServer->setCallbacks(new ServerCallbacks());

  BLEService *pService = pServer->createService(SERVICE_UUID);
  pTelemetryChar = pService->createCharacteristic(
    CHARACTERISTIC_UUID,
    BLECharacteristic::PROPERTY_NOTIFY
  );
  pTelemetryChar->addDescriptor(new BLE2902());
  pService->start();

  BLEAdvertising *pAdvertising = BLEDevice::getAdvertising();
  pAdvertising->addServiceUUID(SERVICE_UUID);
  pAdvertising->setScanResponse(true);
  BLEDevice::startAdvertising();
}

void parseCanFrame(const twai_message_t &msg) {
  // Update byte offsets below once verified against your XPulse 210 CAN logs
  switch (msg.identifier) {
    case CAN_ID_RPM_SPEED:
      rpm = (msg.data[0] << 8) | msg.data[1];
      speedKmh = msg.data[2];
      break;
    case CAN_ID_GEAR_STATUS:
      gear = msg.data[0];
      statusMask = msg.data[1];
      break;
    case CAN_ID_TEMP_FUEL:
      coolantTempC = msg.data[0];
      fuelPct = msg.data[1];
      batteryVoltsX10 = msg.data[2];
      break;
    case CAN_ID_ODOMETER:
      odometerKm = ((uint32_t)msg.data[0] << 16) | ((uint32_t)msg.data[1] << 8) | msg.data[2];
      break;
  }
}

void sendBleTelemetry() {
  uint8_t packet[12];
  packet[0] = (rpm >> 8) & 0xFF;
  packet[1] = rpm & 0xFF;
  packet[2] = speedKmh;
  packet[3] = gear;
  packet[4] = coolantTempC;
  packet[5] = fuelPct;
  packet[6] = statusMask;
  packet[7] = batteryVoltsX10;
  packet[8] = (odometerKm >> 16) & 0xFF;
  packet[9] = (odometerKm >> 8) & 0xFF;
  packet[10] = odometerKm & 0xFF;

  uint8_t checksum = 0;
  for (int i = 0; i < 11; i++) checksum ^= packet[i];
  packet[11] = checksum;

  pTelemetryChar->setValue(packet, 12);
  pTelemetryChar->notify();
}

void loop() {
  twai_message_t msg;
  while (twai_receive(&msg, 0) == ESP_OK) {
    parseCanFrame(msg);
  }

  if (deviceConnected && (millis() - lastNotifyMs >= 50)) { // 20 Hz update rate
    lastNotifyMs = millis();
    sendBleTelemetry();
  }
}
```

---

## 9. Mobile App Integration Best Practices

1. **Concurrent Dual-BLE Management:** Keep your existing BLE connection to the XPulse 210 cluster active for sending turn-by-turn navigation/call alerts, and open a second `BluetoothGatt` / `CBPeripheral` connection filtered by `SERVICE_UUID` (`4fafc201-1fb5-459e-8fcc-c5c9c331914b`).
2. **60 FPS Gauge Interpolation:** Apply a lightweight Exponential Moving Average (`displayRpm = displayRpm * 0.7 + rawRpm * 0.3`) on incoming 20 Hz packets so digital tachometer needles animate smoothly without stepping.
3. **Stale-Data Watchdog:** Track `lastPacketTimestamp`. If no BLE notification arrives for `> 1000 ms` (e.g., ignition turned off), dim/zero the gauges so frozen speed or gear values are never displayed.
4. **Checksum Verification:** Verify `packet[11] == (packet[0] ^ ... ^ packet[10])` before updating UI state to discard corrupted frames.
5. **Rate Fallback:** If the phone drops notifies at 50 ms (20 Hz) — common on busy BLE stacks with two concurrent links — rebuild the firmware with a 100 ms period (10 Hz). With the EMA above, 10 Hz still animates smoothly; dashboard legibility is unaffected.

---

## 9A. App-Side Preparation (Build While Parts Ship — Days 0–14, parallel)

The Android side needs no hardware to write. Prepare it in the existing **Xpulse Ride** codebase so Day 9 integration is already done when the package arrives:

1. **`TelemetryService` skeleton** — a second foreground GATT client beside `LinkService`, scanning for a peripheral named `XPulse210-Telemetry` advertising `4fafc201-…`, connecting, and subscribing to the notify characteristic. Modeled on `LinkService`'s reconnect/heartbeat structure.
2. **Packet decoder** — pure-Kotlin parser for the 12-byte layout in §8.2 (big-endian, XOR checksum first, then field extraction), unit-tested against hand-built packets. Keep it Android-free so it runs on the JVM in `app/src/test`.
3. **State plumbing** — decoded frames land in `Ride.kt` as a `StateFlow<BikeTelemetry?>`, exactly like `activeTrip`; UI collects it.
4. **Dev-screen telemetry viewer** — raw hex of the last packet, decoded fields, packet rate (Hz), checksum-failure counter, and the stale-data watchdog state. This is the bench tool for Days 5–6: it validates the firmware end-to-end before any gauge UI exists.
5. **Dashboard UI (last)** — monochrome gauges consistent with the app's design language; RPM bar, speed, gear, fuel, temp. Only start this once real packets are flowing; the dev viewer tells you everything until then.

This ordering means Days 9–11 of the timeline become: flash firmware → open dev screen → watch live decoded telemetry. No app work remains.
