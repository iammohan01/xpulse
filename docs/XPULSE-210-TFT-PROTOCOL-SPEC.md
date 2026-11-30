# Hero Xpulse 210 TFT / TIO Protocol Specification

**Status:** evidence-based working specification; not a vendor specification  
**Revision:** 0.1 · 2026-11-29  
**Target observed:** Hero Xpulse 210 cluster advertising a name beginning `MDL01`  
**Protocol:** Hero instrument-cluster Terminal I/O (TIO) over Bluetooth LE  
**Primary evidence:** official Hero app APK/decompile, Android GATT captures, and
the Mac GATT Inspector log  

This document describes the **TFT’s phone-to-cluster and cluster-to-phone BLE
protocols**. It does not describe riding operation, phone permissions, app
screens, or an implementation. Claims are marked:

| Tag | Meaning |
|---|---|
| **[XPULSE]** | Observed on the Xpulse 210 connection or in its saved logs |
| **[HERO]** | Observed in the decompiled official Hero app |
| **[DERIVED]** | Directly follows from observed fields or code |
| **[LIKELY]** | Supported by evidence but not confirmed for this exact bike |
| **[UNKNOWN]** | Not determined by available evidence |

## 1. Protocol overview

The Xpulse TFT exposes a BLE **Terminal I/O (TIO)** service. TIO carries
newline-delimited text frames. In the normal direction, the phone supplies
display data and the cluster sends a small set of control/status notifications.

```text
Phone (central)                                  Xpulse TFT (peripheral)
    discover/connect ───────────────────────────────►
    configure notifications/indications ────────────►
    grant receive credits ──────────────────────────►
    display frame ─────────────────────────────────►
    ◄──────────────────────────── status/button notification
```

**No speed, odometer, trip, fuel, or engine telemetry has been observed on this
TIO link.** The TFT displays some of those values internally, but that does not
establish that it exposes them over BLE.

## 2. GATT profile

### 2.1 Xpulse TIO service [XPULSE]

| Role | UUID | Xpulse property | Direction / use |
|---|---|---|---|
| TIO service | `E837D9A2-9C49-4493-9547-8E6918A59CA8` | Primary | Serial-style console link |
| Data RX | `64AECB40-849A-44F1-934F-ADDC4B316423` | Write without response | Phone writes display frames |
| Data TX | `B792A4BB-DB87-436A-9066-DB63C5FB3F00` | Notify; CCCD `2902` | Console sends frames |
| Credits RX | `F535DD6E-7975-4ABD-9719-491E38A81179` | Write | Phone grants receive credits to console |
| Credits TX | `36E8614B-2DED-45C1-9AD3-C9F59A01F21E` | Indicate; CCCD `2902` | Console can grant transmit credits to phone |

The characteristic properties above were observed on the Xpulse by Android and
again by the Mac GATT Inspector. The Mac snapshot showed Device Information
(`180A`) and TIO; Android also showed Generic Access (`1800`) and Generic
Attribute (`1801`). CoreBluetooth may omit or present system-managed services
differently.

### 2.2 Alternate Hero TIO profile [HERO]

The official app recognizes a second UUID set:

| Role | UUID |
|---|---|
| Service | `0000FEFB-0000-1000-8000-00805F9B34FB` |
| Data RX | `00000001-0000-1000-8000-008025000000` |
| Data TX | `00000002-0000-1000-8000-008025000000` |
| Credits RX | `00000003-0000-1000-8000-008025000000` |
| Credits TX | `00000004-0000-1000-8000-008025000000` |

Hero selects a profile after service discovery. **The Xpulse connection
recorded here uses `E837D9A2`; `FEFB` was not present.**

### 2.3 Device Information service [XPULSE]

The Mac GATT Inspector saw Device Information (`0000180A-0000-1000-8000-00805F9B34FB`)
with nine readable characteristics:

| UUID | Value in the saved Mac read | Interpretation |
|---|---|---|
| `00000025-0000-1000-8000-00805F9B34FB` | ASCII `Manufacturer Name` | Literal value returned; not a resolved manufacturer name |
| `00002A23-0000-1000-8000-00805F9B34FB` | 8-byte binary value | System ID-shaped value; exact bytes omitted because it is device-specific |
| `00002A24-0000-1000-8000-00805F9B34FB` | ASCII `Model Number` | Literal value returned |
| `00002A25-0000-1000-8000-00805F9B34FB` | ASCII `Serial Number` | Literal value returned; no serial value was disclosed |
| `00002A26-0000-1000-8000-00805F9B34FB` | ASCII `Firmware Revision` | Literal value returned; not a firmware version |
| `00002A27-0000-1000-8000-00805F9B34FB` | ASCII `Hardware Revision` | Literal value returned |
| `00002A28-0000-1000-8000-00805F9B34FB` | ASCII `Software Revision` | Literal value returned |
| `00002A2A-0000-1000-8000-00805F9B34FB` | `FE 00` + ASCII `experimental` | Raw value; meaning not established |
| `00002A50-0000-1000-8000-00805F9B34FB` | `01 0D 00 00 00 10 01` | PnP ID-shaped value; not vehicle telemetry |

These reads do not reveal speed, trip meters, fuel level, or engine state.

## 3. Link setup and flow control

### 3.1 Hero-app sequence [HERO]

The decompiled Hero TIO client performs the following sequence:

1. Connect over BLE and discover services.
2. Request ATT MTU `65`.
3. Enable **indications** on Credits TX.
4. Enable **notifications** on Data TX.
5. Write one-byte value `10` to Credits RX.
6. Treat the link as ready when the credit write completes or when console
   command `53` is received.

The Xpulse negotiated MTU `146` in an Android session. The Mac/CoreBluetooth
session does not set an explicit MTU in this client; the system negotiates it.

### 3.2 Xpulse observed behavior [XPULSE]

- It sends Data TX notifications before the phone grants credits.
- It did not send a Credits TX indication or command `53` in recorded sessions.
- Knight therefore used a 2.5-second readiness fallback; this is Knight behavior,
  not a Hero protocol response.
- In the Mac TIO session, the phone granted 10 credits and replenished them
  after consuming notifications. The console’s recurring status notification
  continued; credit top-ups are not evidence of telemetry.

Credits are TIO transport flow control, not application-level query replies.

## 4. Frame notation and encoding

### 4.1 Phone-to-cluster framing [HERO]

```text
LF + body + LF
```

`LF` is byte `0A`. There is no separate length, checksum, or escaping layer in
the observed TIO frame builders. Frames are concatenated text fields with no
field separators. They are written to Data RX.

The official app sanitizes most user-facing fields to ASCII before writing.
Ordinary call, battery, SMS, and music fields therefore have the same bytes
under UTF-8/ASCII. Navigation uses the app’s `CP-1252` charset; its fields are
normally ASCII, but road-name handling is not a general Unicode protocol.

Padding uses `~`. Hero’s `padString(s, n)` appends until the old length counter
equals `n`, then appends once more: a short field padded with target `17` is
normally **18 characters**. This quirk is intentional in the following field
descriptions.

### 4.2 Console-to-phone framing [XPULSE]

The observed Xpulse notifications use this six-byte form for the known samples:

```text
0A 41 <command> <parameter-1> <parameter-2> 0A
 LF  A    byte 2       byte 3         byte 4   LF
```

This is the observed shape, not a claim that every future notification must be
six bytes. Hero dispatches commands from the numeric value at raw byte index 2.

## 5. Feature tiers

Hero obtains a per-vehicle `featureType` in `VdsObject` from its service/backend.
The APK contains these tiers:

| `featureType` | Documented frame family |
|---|---|
| `CommonFeatures` | Basic call, battery, missed-call, and message frames |
| `CommonFeatureMusic` | Music-tier battery/call layouts and music metadata |
| `Navigation` | Navigation and special battery behavior |

The observed Xpulse device name begins `MDL01`; compiled-in Hero defaults associate
that prefix with a “Music” list. This is only suggestive: the live
`featureType` returned for this Xpulse has **not** been confirmed. Do not treat
the name-prefix inference as a proven tier assignment.

## 6. Phone-to-cluster application frames

All frames in this section are **observed in Hero source**, not confirmed as
rendered on the Xpulse. The frame body is wrapped in LF bytes as described above.

### 6.1 Incoming call — opcode `2`

```text
LF + "2" + number + LF
```

- Used when `featureType` is not `CommonFeatureMusic`.
- Number is stripped to ASCII letters, digits, and spaces; truncated to 17
  characters.
- Hero repeats it once per second while ringing; it stops when the call is
  answered or ends.

### 6.2 Battery — opcode `3`

**CommonFeatures:**

```text
LF + "3" + bucket + network-level + rider-name + LF
```

| Battery percentage | Bucket |
|---:|:---:|
| 0–20 | `0` |
| 21–39 | `1` |
| 40–59 | `2` |
| 60–79 | `3` |
| 80–100 | `4` |

Network level is one character, `0`–`4`. Rider name is ASCII-sanitized and
truncated to 15 characters; this tier does not pad it. Hero’s ordinary path
sends again at +2 seconds and +5 seconds.

**CommonFeatureMusic:**

```text
LF + "3" + bucket + network-level + padded-rider-name + LF
```

It uses the same five-level battery scale. The rider name is sanitized,
truncated to 15 characters, then padded with Hero’s target-17 padding behavior
(normally 18 characters). The source schedules copies at +2 and +5 seconds.

**Navigation:**

This tier has a different battery path:

- For levels `19, 10, 8, 6, 4, 2`, it sends `LF + "3" + bucket + LF`.
- Other levels send the fixed frame `LF + "33" + LF`.
- The source suppresses repeat reports when the level has not changed; `33` is
  also scheduled for a +2-second repeat.
- The low levels above map to bucket `0`; the source’s other branches contain
  special cases for `40` and `60`. The Hero decompile is imperfect here, so this
  table records the observed code paths rather than inferring a gauge scale.

No Xpulse battery-frame rendering result is included in the available log.

### 6.3 Missed calls — opcode `5`

```text
LF + "5" + two-digit-count + LF
```

One is sent as `LF 35 30 31 0A` (`\n501\n`). Hero schedules it one second after
the missed-call event. The counter is maintained by the app’s phone-state
listener.

### 6.4 Unread messages — opcode `6`

```text
LF + "60" + decimal-count + LF
```

The zero after the opcode is literal. Example: count 3 is `\n603\n`. The app
maintains this count from message-received events.

### 6.5 Call page — opcode `7`

General body shape:

```text
"7" + caller-name(18) + state + second-name(18) + "0" + duration(6) + volume(1)
```

Each `padString(..., 17)` field is normally 18 characters. Caller text is
sanitized to ASCII letters, digits, and spaces, then truncated to 17 before
padding.

| State | Meaning in Hero source |
|:---:|---|
| `1` | Ringing |
| `2` | Active |
| `4` | Outgoing |
| `0` | Clear/no active call |

For music-tier ringing, Hero repeats the state-1 page once per second. The
empty-name fields are tilde-padded; the duration is a six-character placeholder
and volume is a one-character code. Active/outgoing duration content is supplied
by the call-state path; not all timing semantics are established here.

The no-active-call page is:

```text
LF + "7" + "~"×18 + "0" + "~"×18 + "0" + "~"×6 + "d" + LF
```

`d`–`n` are volume buckets generated by Hero’s volume helper:

| Percent | Code | Percent | Code |
|---:|:---:|---:|:---:|
| 0–5 | `d` | 51–60 | `i` |
| 6–10 | `e` | 61–70 | `j` |
| 11–15 | `f` | 71–80 | `k` |
| 16–40 | `g` | 81–90 | `l` |
| 41–50 | `h` | 91–95 | `m` |
| 96–100 | `n` | | |

### 6.6 Music metadata — opcode `9`

```text
LF + "9" + song(20) + album(20) + "00" + play-state + duration-code + volume-code + LF
```

- Song and album are filtered to `[A-Za-z0-9 +\-._]`.
- Each is padded to 20 characters when short (Hero’s loop pads through length
  19); values longer than 20 are truncated to 20.
- A missing value becomes a padded `Unknown` field.
- The two literal zeroes after album are part of the frame.
- The app derives play-state from Android’s music-active state (`0` while active,
  `1` otherwise); the teardown path uses a different literal pair.
- Duration is a one-character field from metadata; Hero maps short/invalid
  duration to `d`, and otherwise converts a parsed integer to a character.
- Volume uses the one-character helper table in §6.5.

### 6.7 Navigation

Hero’s `NavigationPacket.toPacketString()` directly concatenates these fields,
in this exact order:

```text
id
binaryDir
distance
unit
etaHour
meridian
etaMinute
demeridian
roundabout
noSignalPacket
remainDistance
remainUnit
remainTime
nextBinaryDir
secondRoundabout
roadName
```

The complete outer frame is:

```text
LF + NavigationPacket.toPacketString() + LF
```

There are **no field separators** inside the packet body.

| Field | Observed construction / nominal form | Confidence |
|---|---|---|
| `id` | Constant `"1"` | [HERO] |
| `binaryDir` | Mappls maneuver code passed through `setDirBinary`; one observed mapping is `"10" → "J"`. The source has a failed switch reconstruction, so the complete map is unavailable. Under 200 m the token is lowercased; a separate SDK flag can produce `"B"`. | [HERO], mapping partial |
| `distance` | Formatted distance to the next maneuver, nominally five characters with leading zeroes | [HERO] |
| `unit` | `"k"` for kilometre-formatted values; otherwise `"1"` | [HERO] |
| `etaHour`, `meridian`, `etaMinute`, `demeridian` | Parsed/normalized from the route ETA, with hour/minute and AM/PM-style markers | [HERO], exact active values uncertain |
| `roundabout` | Two-digit zero-padded exit count; text parser recognizes 1st through 9th exit | [HERO] |
| `noSignalPacket` | `"1"` when GPS signal is lost, else `"0"`; cancellation forces `"0"` | [HERO] |
| `remainDistance` | Extended tier field, normally five characters; metre values are integer-formatted, kilometre values can have one decimal | [HERO] |
| `remainUnit` | `"1"` or `"k"` | [HERO] |
| `remainTime` | Initialized to `"~~~~"` | [HERO] |
| `nextBinaryDir` | Initialized to `"~"` | [HERO] |
| `secondRoundabout` | Initialized to `"04"` | [HERO] |
| `roadName` | Current Mappls `LegStep.name()`, padded to 18 characters when shorter/equal; if longer than 18, first 18 characters plus `~` (19 characters) | [HERO] |

The six extended route fields are populated in the `CommonFeatureMusic` branch;
other `featureType` branches use empty defaults for these suffix fields.

Nominal base body length is 17 characters when direction is one character.
Nominal extended body length is 48 characters when direction and next direction
are each one character and road name is 18 characters. Length varies with the
direction token and the overlength road-name quirk.

**Sender behavior:** changed packets update the latest navigation state. Hero
sends one frame immediately on a normal progress update when connected; the
decompiled sender coroutine also emits the current state at 800 ms intervals
where started. Cancellation uses direction token `G` and zero-distance
placeholders; completion uses `H`. The exact behavior of the cancellation loop
is not fully reliable in the JADX reconstruction.

**Not established:** a complete direction-token table, exact in-motion ETA byte
values, and whether the Xpulse TFT accepts or renders this packet.

## 7. Console-to-phone commands

The official app dispatches the numeric value at notification payload byte
index 2. Xpulse evidence confirms that index with captured answer/end frames.

| Code | Hero-app behavior |
|---:|---|
| 10 | Accept incoming call |
| 15 | End call |
| 35 | Toggle media play/pause |
| 40 | Next track |
| 45 | Previous track |
| 50 | Mute/unmute music |
| 53 | Mark TIO link ready |
| 55 / 60 | Call volume up/down |
| 65 / 70 | Music volume up/down |

The command table does not establish handlers for 20, 25, or 30. They remain
unknown; they are not specified as request opcodes.

## 8. Xpulse notification records

Observed payloads:

| Hex | Body | Meaning |
|---|---|---|
| `0A 41 00 32 65 0A` | `\nA\x002e\n` | Command `0`; parameters `32 65`; purpose unknown |
| `0A 41 0A 00 00 0A` | `\nA\n\x00\x00\n` | Command `10`; answer call |
| `0A 41 0F 00 00 0A` | `\nA\x0F\x00\x00\n` | Command `15`; end call |

The status record is byte-for-byte constant across the available logs and
arrives about every 0.6–0.9 seconds. The `A` is a marker in these records, not
the command; the command is byte 2. `32 65` must not be interpreted as a
version, counter, or telemetry until a capture shows it changing or source
decodes it.

In the saved Mac TIO session, the only notifications were repeats of the status
record. No speed, odometer, trip, fuel, gear, or engine telemetry notification
was observed.

## 9. Request/response model

No application-level “get speed”, “get trip”, or other telemetry request has
been found in the official TIO source or observed Xpulse traffic. The documented
phone-to-cluster frames are display updates. The observed console-to-phone
frames are status/button events. TIO’s BLE READ/write/notify properties describe
transport access, not a catalog of application commands.

Therefore:

- A successful BLE characteristic read proves only that a value is readable;
  it does not imply an application-level query API.
- The Xpulse Device Information reads returned generic labels/identifiers, not
  live vehicle data.
- No arbitrary request opcodes or response formats are defined here.

## 10. Separate Hero TCU protocol family

The Hero APK also contains a separate OTC/TCU telematics stack. It is **not** the
TFT TIO protocol above. The Xpulse GATT inventories recorded for this project
showed TIO and standard services, but not the separate TCU service.

The APK’s TCU subsystem is associated with cloud/telematics functions, rather
than the observed TIO display stream. Its memory-address and protected-write
details are outside this TFT protocol specification and are not supplied as
XPulse commands.

## 11. Evidence index and limits

### Local source/evidence

| Evidence | Location |
|---|---|
| Official Hero GATT service selection and BLE transport | `hero-source/sources/com/customerapp/hero/ride_guide/BluetoothConnectionService.java` and its `bluetoothGattCallback` |
| Phone-to-cluster frame builders | `hero-source/sources/com/customerapp/hero/views/fragments/rideGuide/SendDataToCluster.java` |
| Navigation field model and exact serializer order | `hero-source/sources/com/customerapp/hero/thorwrapper/rideguidewrapper/NavigationPacket.java:198–224` |
| Navigation field construction, route state, and sends | `hero-source/sources/com/customerapp/hero/views/fragments/quickAction/NavigateFragment.java` |
| Xpulse TIO UUIDs and Android GATT observations | `HERO-CONSOLE-PROTOCOL.md` §§2–3 and `XPULSE-210-CONTEXT.md` §§3, 13, 15 |
| Mac GATT inspection and readable values | `~/Library/Logs/KnightMacTestBench/testbench.log` |

### Important limits

1. `MDL01` is associated with Hero’s compiled-in Music list, but the live
   `featureType` for this bike has not been confirmed.
2. Hero’s navigation direction switch did not decompile completely.
3. ETA construction also has JADX control-flow warnings.
4. No usable official-Hero-app HCI payload capture is available in this evidence
   set.
5. The available Xpulse TIO notifications contain no demonstrated telemetry.
6. GATT inventory may vary by OS view, firmware, variant, or connection state.

This specification distinguishes the Hero app’s **implemented format** from
**Xpulse compatibility**. A format implemented by Hero is not, by itself, proof
that the Xpulse firmware accepts or displays it.
