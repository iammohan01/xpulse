# Hero TCU BLE Protocol — local-only implementation guide

Reverse-engineered from the Hero app (`hero-base.apk`, decompiled in
`hero-source/`). This documents the **TCU (Telematics Control Unit) BLE
protocol** — the encrypted, memory-mapped stack used for trip history,
real-time telemetry, and remote actions. It is a *different* stack from the
TIO display protocol used by the TFT cluster.

**Goal of this document:** enough detail to build a *local-only* client that
talks to the TCU directly and keeps all data on the phone. **Nothing here
requires Hero's servers.** The server upload path is documented for context
only; a local client replaces it with on-device storage.

Sources are cited as `[file]` against `hero-source/sources/`.

---

## 1. Big picture

| Layer | What it is | Where |
|---|---|---|
| GATT service | One custom service holding all TCU characteristics | `OtcBle.java` |
| VarEx | Memory-mapped read/write protocol over 4 characteristics | `VarEx.java` |
| Crypto | AES-128-ECB over the 16-byte payload of each 20-byte frame | `Crypt.java` |
| Real-time | Four notify/read characteristics (0x09–0x0C) of live telemetry | `Status.java`, `BleSDK.java` |
| Tracklog | Binary route files read from TCU flash via VarEx | `FileTransfer.java`, `TracklogGenerator.java` |
| Upload | `PUT /file/upload` to Hero — **skip for local-only** | `FileTransfer.java`, `Network.java` |

The TCU and the TFT cluster are **separate devices**. On the Xpulse 210 the
cluster (`MDL01…`) speaks TIO; the TCU is a different BLE peripheral (or may
not be provisioned at all — see §10).

---

## 2. GATT layout

### 2.1 Service

```
Service UUID:  0010676e-6972-6565-6e69-676e4543544f
```

The ASCII tail of every characteristic UUID is the same; the leading byte(s)
select the characteristic. Helper in the app:

```java
UUID.fromString(prefix + "10676e-6972-6565-6e69-676e4543544f")
```

`[OtcBle.SUFFIX]`

### 2.2 Characteristics

| Prefix | Full UUID (prefix + suffix) | Use | Access |
|---|---|---|---|
| `01` | `0110676e-…` | VarEx command write (phone → TCU) | write |
| `02` | `0210676e-…` | VarEx write ack (TCU → phone) | read |
| `03` | `0310676e-…` | VarEx read response (TCU → phone) | read |
| `04` | `0410676e-…` | VarEx read ack / flow control (phone → TCU) | write |
| `09` | `0910676e-…` | Real-time block 9 (vehicle data) | read/notify |
| `0A` | `0A10676e-…` | Real-time block 10 (GPS + IMEI) | read |
| `0B` | `0B10676e-…` | Real-time block 11 (VIN, speed, log pointers) | read |
| `0C` | `0C10676e-…` | Real-time block 12 (heartbeat, remote action) | read/notify |

The app scans for the service UUID, connects, and checks for service
`0010676e-…` before proceeding. `[OtcBle.lambda$connect$9]`

---

## 3. Frame encryption

Every VarEx characteristic value is a **20-byte frame**. When encryption is
enabled, the middle 16 bytes (offset 3..18) are AES-encrypted; bytes 0..2 and
byte 19 pass through in the clear. `[Crypt.encryptBle / decryptBle]`

| Bytes | Content |
|---|---|
| 0 | frame counter (`idTrama`) |
| 1 | flags / zero |
| 2 | payload length this frame |
| 3..18 | 16-byte payload — **AES-128-ECB, NoPadding** |
| 19 | checksum = sum of all 20 bytes (computed on plaintext) mod 256 |

- Cipher: `AES/ECB/NoPadding`, 16-byte key. `[Crypt]`
- Default key baked into the app: the ASCII bytes of `"abcdefghijklmnop"`.
  `[OtcBle.<init>]` — obviously not secure; treat as obfuscation.
- `BleSDK.setBleKey(byte[])` replaces it and enables `crypt` only for a valid
  key. Encryption applies only to characteristic prefixes `< 0x08` (the VarEx
  set); real-time blocks 0x09+ are **not** encrypted.
  `[OtcBle.lambda$readCharacteristicCrypt$20]`
- Encrypt-then-verify: after encrypting, the app decrypts and compares CRC32 of
  plaintext vs round-trip; a mismatch returns null. `[Crypt.encrypt]`

A separate mechanism, `EncodingUtils`, is AES-GCM with an Android-Keystore key
(`otcherokey`) used for **local SharedPreferences**, not for BLE.

---

## 4. VarEx — memory-mapped read/write

VarEx treats the TCU as an address space. Reads and writes are queued
(`ArrayBlockingQueue`, capacity 100, fair) and driven by a 75 ms state machine.
`[VarEx]`

### 4.1 Command payload (built by `VarExCommand.bake`)

**Read request** (8 bytes):

```
[0]    0x01 = internal read, 0x02 = external read
[1..4] address, big-endian dword (Utils.intToDword)
[5..6] length, big-endian word  (Utils.intToWord)
[7]    checksum = sum(bytes 0..6) mod 256
```

**Write request** (8 + N bytes):

```
[0]      0x03 = internal write, 0x04 = external write
[1..4]   address, big-endian dword
[5..6]   payload length, big-endian word
[7..7+N) payload
[last]   checksum = sum(all preceding bytes) mod 256
```

`Utils.computeChecksum` sums all bytes (unsigned) — note the read checksum in
`bake()` is computed over the 8-byte buffer with byte 7 still 0, so it is the
sum of bytes 0..6. `dwordToInt`/`wordToInt` are big-endian.
`[VarEx.VarExCommand.bake, Utils]`

### 4.2 Transfer state machine

States: `Sleep → Write → WriteRsp → Read → ReadRsp → Sleep`, with `Wait` while
a GATT op is in flight. Driven by `VarEx.a()` every 75 ms.

For a **read** command (`bytesToWrite = 8`, `bytesToRead = length + 2`):

1. `varexWrite()` — send the 8-byte read request in 16-byte chunks on char
   `01`. Each chunk is a 20-byte frame; `idTrama` increments per chunk.
2. `varexWriteRsp()` — read char `02` (ack) until the echo counter matches.
3. `varexRead()` — read char `03`; each frame carries up to 16 payload bytes.
   Decrement `bytesToRead` by `frame[2]`; append payload to `mInfo`.
4. `varexReadRsp()` — write the (mutated) response frame back on char `04` as
   flow control / ack. When `bytesToRead` reaches 0, strip the first and last
   bytes and deliver `length` bytes to the caller.

For a **write** command (`bytesToWrite = 8 + N`, `bytesToRead = 8`): same four
steps, but char `03` returns the TCU's write result and the final `04` write
confirms it. A response with `frame[3] == 0xFF` flags an error
(`getVarExError`: 1 receive error, 2 unknown command, 3 params out of range,
4 cannot process).

Mismatch recovery: if the echoed `idTrama` doesn't match, retry (2 tries on
read, 30 on write-ack), then rewind the counter and resend.
`[VarEx.lambda$varexRead$6, lambda$varexWriteRsp$5]`

### 4.3 Connection bootstrap

After service discovery:

1. `requestConnectionPriority()` (high).
2. `checkTCU()` → `VarEx.createRead(address 0, len 1, internal)` reads
   **TYPE_ID**.
3. Load the address map for that type and "bake" it into a name→address map.
   `[OtcBle.checkTCU, readAndBakeCsv]`

---

## 5. TCU types and address maps

TYPE_ID values `[OtcBle.lambda$checkTCU$7]`:

| ID | Type | Address-map asset |
|---|---|---|
| 0 | OTC | `OTC.csv` |
| 1 | Hero / MSSL | `Hero.csv` |
| 2 | OTC test | `OTC_v2.csv` |
| 3 | Hero v2 | `Hero.csv` |

For TCU type 3 the app requires a bonded link before any VarEx command
(`shouldSendRequest`). `[VarEx.shouldSendRequest]`

Key addresses (from the CSVs in `hero-base.apk/assets/`). Hero/MSSL uses
flash-mapped addresses; OTC uses `0x200…` RAM-ish addresses.

| Tag | Hero/MSSL | OTC | OTC v2 | Meaning |
|---|---|---|---|---|
| `TYPE_ID` | `0x00000000` | `0x00000000` | `0x20000050` | TCU type (1 byte) |
| `SERIAL_NUMBER` | `0xFEDF8001` | `0x20000401` | `0x20000051` | serial (8 bytes) |
| `TRACKLOG_N` | `0xFEDF80D0` | `0x200004D0` | `0x20000161` | "new" tracklog counter |
| `TRACKLOG_0` | `0xFEDF80D1` | `0x200004D1` | `0x20000162` | "uploaded" counter |
| `TRACKLOG_00` | `0xFEDF9421` | `0x20001A5B` | `0x200014B3` | write-back slot |
| `TRACKLOG_PTR` | `0x005000` | `0x00070010` | `0x00003000` | flash region: pointer table |
| `STATLOG_PTR` | `0x406000` | `0x00071010` | `0x00001000` | status-log region |
| `ERRLOG_PTR` | `0x7A800` | `0x7A800` | `0x7A800` | error-log region |
| `DIAGNOSIS_PTR` | `0x37A000` | `0x37A000` | `0x00005000` | diagnosis-log region |
| `CAR_DATA` | `0xFEDF8034` | `0x20000434` | `0x20000084` | vehicle data block |
| `GPS_DATA` | `0xFEDF807A` | `0x2000047A` | `0x200000D6` | GPS block |
| `NOTIF_ENABLE` | `0xFEDF91C9` | `0x20001803` | `0x20001456` | notification switches |
| `REGPROC_W` | `0x20001403` | `0x20001403` | `0x2000197D` | registration write |
| `IMEI` / `ICCID` / `VIN` | via `DataConstants` | — | — | read from real-time/tags |

Each `*_PTR` region starts with a pointer table; `*_PTR_NEXT_OFFSET` is the
stride between entries (0x10 or 0x20). `bleSpec.csv` also lists a small legacy
MSSL address set (`CARDATA`, `SN`, `FW_VER`, `autenticate01/02`, `MGD_MAC`).

---

## 6. Real-time telemetry (characteristics 0x09–0x0C)

`BleSDK.readRealTime` reads char `09`, then chains `0A → 0B → 0C`, and feeds all
four into `Status.update`. `Status.setCharacteristic` dispatches:
9 → `processCharacteristic9`, 11 → `processCharacteristic11`,
12 → `processCharacteristic12`, 10 → stored raw.

Each block is up to 20 bytes with a **checksum at byte 16** (sum of bytes
0..15) and a **page index at byte 17**. Characteristic 9 is multi-page: pages
1–10 map to `DataStatusProcessor.processCh9Part1..10`, and each page's first
16 bytes are stored in `ch9Full[page]`. `[Status.processCharacteristic9]`

Field layout comes from `assets/bleCharacteristics.csv` (block; byteStart;
bitStart; byteEnd; bitEnd). Notable fields:

**Characteristic 9** — `DONGLE`, `Odometer`, `GearShiftPattern`, `DrivingTime`,
`Battery`, `Fuel`, `SideStand`, `RollOver`, `EngineTempStatus`, `SeatLockStatus`,
`ImmoStatus`, `Ignition`, plus alert flags (theft, accident, fall, panic,
overspeed, fuel-theft, battery-removal), `ThrottleOpening`, `McuFwVer`,
`Ch9Checksum`.

**Characteristic 10** — RTC (`Year..Second`), `LatitudeDegrees/Decimals`,
`LongitudeDegrees/Decimals`, `Ch10Checksum`. Block 0A also carries the IMEI
(`BleSDK.readImei` reads first 17 bytes).

**Characteristic 11** — `Vin` (17 bytes), log counters `Tracklog0/N`,
`Statlog0/N`, `Errorlog0/N`, `DiagnosislogPending`, `Speed`, `EngineSpeed`,
`EngineTemperature`, `DistanceWithMil`, `Heartbeat`, `Ch11ChecksumB`.

**Characteristic 12** — heartbeat + remote-action notify. If `bArr[10] == 1`
the TCU asks the app to resend everything from the start (used to re-sync
after a reset). `[Status.processCharacteristic12]`

The richer per-signal table (`assets/realTimeData9.csv`) names CAN-sourced
signals: `GPSLAT/GPSLONG/MSLALTITUDE/SPEEDOVERGROUND/COURSEOVERGROUND` (float),
`BATTERYFUEL`, `LEANANGLE`, `ENGINETEMPERATURE`, `VehicleSpeed`,
`EngineSpeedRPM`, `ODOSignal`, `ICVehicleSpeed`, `GearShiftPattern`,
`FrontWheelSpeedSensor`, ABS fields, and the TCU state machine flags
(`DONGLESTATUS`, `BIKEPARKED`, `BIKEONROUTE`, `BLECONNECTED`, …).

`Status.DataEntry` decodes values little-endian: `getInt` folds the byte array
from most-significant last; `getFloat` = `Float.intBitsToFloat(getInt())`;
`getBoolean` = `data[0] != 0`.

---

## 7. Tracklog (route history) retrieval

This is the flow that produces trip history. `[BleSDK.readFiles, FileTransfer]`

1. `BleSDK.readFiles()` → `VarEx.createRead("TRACKLOG_N", 6, internal)` and read
   the counter block. `BleSDK.lambda$readFiles$10` compares:
   - bytes[0], bytes[1] → tracklog recorded vs uploaded counters
   - bytes[2], bytes[3] → status-log recorded vs uploaded counters
2. If they differ → `FileTransfer.checkTracklog(recorded, uploaded)` (or
   `checkStatus` for the status log).
3. `readFile(base = index * 16 + getAddress("TRACKLOG_PTR"))` reads the 16-byte
   pointer entry: two big-endian dwords = start and end offsets in flash.
   `dwordToInt(-1)` or 0, or a non-positive/over-8 MiB span, marks "no more
   data" (returns `{-1}`). `[FileTransfer.lambda$readFile$0]`
4. `VarEx.createRead(start, span, external = true)` streams the tracklog bytes
   out of flash.
5. **Hero path (skip):** wrap in protobuf `UploadFile{fileName:
   "route<epochMs>.log", fileData}` and `PUT /file/upload` with
   `Authorization: A1 <apiToken>`. On SUCCESS write back `TRACKLOG_00 =
   uploaded+1` to advance the pointer.
6. **Local path (use instead):** write the bytes to a local file
   (`route<epochMs>.bin`), then advance `TRACKLOG_00` exactly as above so the
   TCU knows the chunk was consumed. Loop `checkTracklog` until the counters
   match.

---

## 8. Tracklog binary format

`TracklogGenerator.generateTracklog` lays out a file as
`Header + N×Body + Footer + CRC32`. All multi-byte integers are **big-endian**;
floats are IEEE-754 big-endian (`Float.floatToRawIntBits`).

**Header (25 bytes):**

| Field | Size | Notes |
|---|---|---|
| typeOfFile | 1 | 2 |
| version | 1 | 2 |
| dateTimeCreation | 6 | day, month, year−2000, hh, mm, ss |
| vehicleType | 1 | |
| userId | 2 | |
| mileageStart | 2 | |
| driveMode | 1 | |
| fileNumber | 2 | |
| samplingTime | 1 | 100 (×10 ms) |
| serialNumber | 8 | 8 hex-pair bytes |

**Body (168 bytes per point)** — the `(points.size() * 168) / 60` trip-duration
formula confirms 168:

| Field | Size |
|---|---|
| latitude | 4 (float) |
| longitude | 4 (float) |
| altitude | 2 |
| speedOverGround | 2 |
| courseOverGround | 2 |
| brakeEvent | 2 |
| leanAngle | 6 |
| bikeStatus | 44 |
| *(remaining)* | 100 reserved |

**Footer (23 bytes):** dateTimeEnd(6), mileageEnd(2), trip(4), odometer(4),
fuelConsumption(2), fuelStart(1), fuelEnd(1), averageSpeed(1), maxSpeed(1),
drivingTechnique(1).

**Trailer:** CRC32 (4 bytes, big-endian) over everything before it.

Note: `TracklogGenerator` in the app builds *synthetic* logs (random odometer,
constant speeds) — it's a test fixture. The parser for real TCU logs is the
inverse of this layout; treat field semantics beyond lat/long/time as
unverified until checked against a genuine capture.

---

## 9. HTTP API (for context only — not needed locally)

- Base URL: `https://mobile.hero-ice-prod.otc010.com/`
  (`com.nativelib.otc.network.a.b`; preprod host exists too).
- Auth: `Authorization: A1 <apiToken>` on private endpoints; public endpoints
  use the literal `A1 public_access:0` plus header `Public-Api: True`.
  `[AuthInterceptorKt]`
- Login: `POST /v1/welcome/ice-user/login` `{phoneNumber, iceAppSessionToken}`
  → `{apiToken, expiration, userId, vehicleData}`. Single token; refreshed via
  `GET /v1/welcome/user/login/refresh` (no stored refresh token).
  `[IceSDK$iceLogin$1$1, m0.java]`
- Trips: `GET /v1/vehicle`, `GET /v1/trip/routes/analysis/{interval}/{vehicleId}`,
  `GET /v1/trip/route/{id}`, GPX from the file API. `[TripApi, TripViewVm]`

A local-only client needs **none** of this. The TCU holds the raw tracklogs;
everything else is server bookkeeping.

---

## 10. Xpulse 210 status and open questions

- The Xpulse TFT cluster (`MDL01…`) exposes the TIO display service and **not**
  the `0010676e-…` OTC service (confirmed by GATT inventory). The TCU, if
  present and provisioned, is a **separate BLE peripheral** — scan for it with
  the ignition on.
- Unverified on this bike: whether a TCU is fitted/active, its TYPE_ID, whether
  encryption uses the default `"abcdefghijklmnop"` key or a provisioned one,
  and whether the flash layout matches `Hero.csv` (MSSL) or `OTC.csv`.
- First live steps for a local client:
  1. Scan for a device advertising `0010676e-…`.
  2. Connect, request high connection priority, read TYPE_ID at address 0.
  3. Read characteristic 11 → VIN, speed, log counters (unencrypted).
  4. Read `TRACKLOG_N`/`TRACKLOG_0`; if they differ, pull one tracklog chunk
     and parse it per §8.
- Do **not** write `TRACKLOG_00` until a chunk has been safely stored locally —
  advancing the pointer discards data from the TCU's perspective.

---

## 11. Reference implementation notes (local-only)

- BLE: any GATT client works; the app uses RxAndroidBle but plain
  `BluetoothGatt` is enough. MTU 20-byte frames — no MTU negotiation needed.
- Threading: serialize VarEx commands on one executor; the state machine is not
  re-entrant. Honor the 75 ms tick and the retry/mismatch rules in §4.2.
- Crypto: `AES/ECB/NoPadding` over bytes 3..18 only; keep bytes 0..2 and 19
  plaintext; checksum on plaintext.
- Storage: one file per tracklog chunk, plus a small index
  `(startOffset, endOffset, receivedAt, parsed?)`. Advance `TRACKLOG_00` only
  after the file is fsynced.
- Privacy: everything stays in app-private storage; no `INTERNET` permission is
  required for the local path.
