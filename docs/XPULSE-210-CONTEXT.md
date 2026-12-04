# Xpulse 210 console: working context

Written 2026-11-29. Goal: make Knight show battery, calls, missed calls and
messages on a Hero Xpulse 210 cluster. Today it connects and shows
connected/disconnected, but nothing appears on the cluster.

Each item is marked **observed** (seen in a log or in decompiled code),
**inferred** (my reasoning) or **unknown**.

---

## 1. Files and tools

| What | Where |
|---|---|
| Hero APK (140 MB, `com.customerapp.hero`) | `/Users/mohan-21973/public_repos/hero-base.apk` (also `knight/hero-base.apk`, same SHA-256 `6bcb9c3d…415c`) |
| Decompiled Hero app (JADX 1.5.1) | `/Users/mohan-21973/public_repos/hero-source/` (`sources/` about 53k Java files, `resources/` manifest, assets, dex) |
| JADX decompile result | 176 errors out of 46,238 classes (under 0.4%) |
| JADX | `/Users/mohan-21973/.local/share/hero/jadx/bin/jadx` |
| adb | `~/.local/share/platform-tools/adb` |
| Android cmdline-tools | `/Users/mohan-21973/Downloads/cmdline-tools` |
| Knight source | `/Users/mohan-21973/public_repos/knight` (git, branch has 2 uncommitted edits, see §6) |
| Existing 125R protocol write-up | `knight/XTREME-125R-CONSOLE-BLE-SPEC.md` |
| Scratch/temp (logs, bugreports) | `/private/var/folders/7s/zz6p3grx541_qwpp7fs2wnqh0000gp/T/opencode/` |

REA's Android tools were **not** usable: they need a separate
`jadx-headless-mcp` 0.7.1 JAR that is not installed. Plain JADX was used.

### Phone and bike

- Phone: OnePlus 13 (CPH2649IN), adb serial `37719338`, Android 16-era build `BP2A.250605.015`.
- Installed: `com.knight.console` (v1.1, last updated 2026-11-29 12:19) and `com.customerapp.hero`.
- Bike cluster BLE address: **`D4:06:0F:96:1C:D7`**, bonded name **`MDL0100000046596`**. Observed.
  - The 125R cluster advertised as `JAU02_78A4`; the Xpulse shows a different naming shape (`MDL…`).
- Pairing passkey shown on the cluster for the official Hero app: `869970` (one time, will change).

---

## 2. How the Hero app talks to clusters (from the decompiled APK)

The APK contains **two separate Bluetooth stacks**.

### Stack A: Terminal I/O (TIO) cluster link, plain ASCII frames

Code: `com/customerapp/hero/ride_guide/BluetoothConnectionService*.java`,
`.../views/fragments/rideGuide/SendDataToCluster.java`,
`.../thorwrapper/rideguidewrapper/DashboardWrapper.java`. Observed.

- Two UUID sets chosen by `serviceTypeValidation()`:
  - `E837D9A2-9C49-4493-9547-8E6918A59CA8`: data RX `64AECB40-…`, data TX `B792A4BB-…`, credits RX `F535DD6E-…`, credits TX `36E8614B-…`
  - `0000FEFB-…` (Telit): `00000001/2/3/4-0000-1000-8000-008025000000`
- Bring-up: connect, discover, MTU, indicate on credits TX, notify on data TX, write 10 credits to credits RX.
- Frames are `\n` + opcode + fields + `\n`, written to data RX. Known opcodes:

| Op | Frame | Meaning |
|---|---|---|
| 2 | `\n2<number>\n` | Incoming call, resent 1/s (the 125R path, `CommonFeatures`) |
| 3 | `\n3<batt bucket><network><name>\n` | Battery/network/name. Bucket 0-4 |
| 3 | `\n3<bucket>\n`, `\n33\n` | Battery-only and nav variants (`Navigation` tier) |
| 5 | `\n5<NN>\n` | Missed calls |
| 6 | `\n60<count>\n` | Unread SMS |
| 7 | `\n7<name17>…<state>…<name17>0<time>d\n` | Active/outgoing call page |
| 9 | `\n9<song20><album20>0x<state><dur><vol>\n` | Music page (`CommonFeatureMusic`) |
| nav | `\n<id><dir><dist>…<roadName>\n` | Turn-by-turn (`NavigationPacket`) |

- Console-to-phone: byte index 3 of `"\n"+payload+"\n"` is the command code (10 answer, 15 end call, 35 play/pause, 40/45 next/prev, 50 mute, **53 link ready**, 55/60 call volume, 65/70 music volume). Observed.
- Padding character for names is `~`.
- **The frame set depends on `featureType`**, fetched from Hero's backend per vehicle and cached in SharedPreferences key `VdsObject` (`VdsBleConnectionObj`: `featureType, serviceType, modelCode, modelName, bleName, vdsCode, nickname`). Values seen in code: `CommonFeatures`, `CommonFeatureMusic`, `Navigation`. Observed. The Xpulse's value is **unknown**.
- Battery bucket differs by tier: `CommonFeatureMusic` uses 0-20/21-39/40-59/60+ and a battery packet that is sent twice (after 3 s and 5 s); `Navigation` sends only on some levels and pairs with `\n33\n`. Observed (decompile of `sendBatteryNetworkData` is partly wrong; JADX duplicated blocks).
- `CommonFeatureMusic` also requires the Notification Listener to be enabled.

### Stack B: OTC TCU stack, encrypted memory-mapped protocol

Code: `com/otcengineering/otcble/*` (`OtcBle`, `BleSDK`, `Crypt`, `VarEx`, `Status`, `KBleSDK`).

- Service UUID `0010676e-6972-6565-6e69-676e4543544f`; characteristic UUIDs are `<2 hex digits>` + `10676e-6972-6565-6e69-676e4543544f`. Observed.
- AES/ECB/NoPadding with key `abcdefghijklmnop` (hard-coded), applied to bytes 3..18 of 20-byte frames. Applies when `crypt` is on. Observed.
- Reads the TCU type from a memory address (`TYPE_ID`): 0 OTC, 1 Hero/MSSL, 2 OTC test, 3 Hero v2, and loads `assets/Hero.csv` / `OTC.csv` / `OTC_v2.csv` (name; address; length tables). Observed.
- `assets/realTimeData9.csv` maps characteristic 9 fields: odometer, battery, fuel, side stand, roll over, ignition, driving time, etc.
- Used for the telematics features: immobilise, geofence, trips, diagnosis, remote actions. The 125R write-up says the 125R does not use it. For the Xpulse this is **unknown**.
- A clock/battery/signal/ETA time-sync write exists in this stack (`BleFunc`, `MsslAddress`, `MemoryAddress`).

---

## 3. What the Xpulse 210 cluster does with Knight (observed, from `adb logcat -s Knight`)

Capture taken 2026-11-29 about 12:34 to 12:38, phone `37719338`.

1. Direct connects failed for about 2 minutes (status 147, then background connect), then connected at 12:36:57 once the ignition/cluster was ready.
2. GATT services: `1800` (2A00 2A01 2A04), `1801` (none), `180A` (device information), and **`E837D9A2`** with 4 characteristics. Observed.

| Characteristic | Properties | Descriptor |
|---|---|---|
| `64AECB40` data RX | write-no-response | none |
| `B792A4BB` data TX | notify | 2902 |
| `F535DD6E` credits RX | write | none |
| `36E8614B` credits TX | indicate | 2902 |

3. MTU negotiated 146. Both subscriptions succeeded.
4. **The cluster sends `0A 41 00 32 65 0A` (`\nA\x002e\n`) about every 0.6 s, 122 times in 3 minutes,** starting before we grant credits. This frame is not in the 125R protocol and is not handled in the Hero app's dispatch. Observed.
5. The cluster **never sends a credit grant and never sends command 53**. Knight's readiness step times out after 2.5 s and goes READY anyway. Observed.
6. Knight then sent battery frame `\n340\n` (94%, bucket 4) every 30 s. All writes were accepted at the GATT level.
7. A probe frame `\n601\n` (1 unread SMS) was sent from Knight with the debug broadcast.
8. User-reported result: **"something showed briefly"** on the cluster (not a persistent icon). Exactly what appeared is **unknown**.
9. Our credit writes (`F535DD6E`) repeat about every 5 s and are accepted.

### Interpretations (inferred, not proven)

- The Xpulse speaks the same TIO transport but a different frame format, or expects a handshake first. The repeating `A` frame may be a "waiting for phone" ping or a version/handshake request.
- The frame set may follow a different `featureType` (`Navigation` or `CommonFeatureMusic`) from the 125R's `CommonFeatures`.
- Frame bytes for that tier may need the Hero-backed data (name field, padded to 17 with `~`, battery/network layout).
- The official app does what Knight does not: the real handshake and the real frame layout. Capturing the official app is the most direct way to learn it.

---

## 4. Capture attempts so far

Goal: record what the official Hero app writes to the Xpulse cluster.

- Official Hero app paired and connected on 2026-11-29 about 12:50 to 12:54 (cluster passkey `869970`). The user said they paired it.
- I set `settings put global bluetooth_btsnoop_log_mode full` (observed value `full`).
- `adb bugreport` (12:54) contained **empty** HCI logs (`BT_HCI_2026_1129_080002.cfa`, 16 bytes). Cause (inferred): packet logging only starts after a Bluetooth restart following the setting change; Bluetooth had last restarted at 08:00.
- I then ran `adb shell svc bluetooth disable` then `enable` at about 12:58 **without asking the user first**. This dropped all Bluetooth links briefly. A new log file `BT_HCI_2026_1129_125840.cfa` started at 12:58.
- The text stack log (`bluetooth_20261129_123209_19635.log`, in the bugreport) shows GATT write events to `1c:d7` and about 329 notifications from the cluster during 12:50 to 12:54, but **not the payload bytes**. Observed.
- A third bugreport at about 13:0x was started and **interrupted by the user**. `br3/` in the temp dir may be incomplete or empty.
- Whether the new log (`…125840`) contains message bytes is **unknown** and still needs to be checked. It is only useful if the user connected the official app after 12:58 and ran the battery, missed-call and SMS actions.

### Pulling and reading a capture

```bash
D=/private/var/folders/7s/zz6p3grx541_qwpp7fs2wnqh0000gp/T/opencode
~/.local/share/platform-tools/adb bugreport $D/brN/b.zip
unzip -l $D/brN/b.zip | grep CsLog_2026_1129          # find the new .cfa
unzip -o -q $D/brN/b.zip 'FS/data/misc/bluetooth/logs/bthci/CsLog_2026_1129_*/*' -d $D/brN/x
```

The `.cfa` files are BTSnoop-style. `tshark` is not installed. A short Python
parser for HCI + L2CAP + ATT writes (opcode 0x12/0x52 to the data RX handle)
would be enough. The data RX handle comes from service discovery in the log.

---

## 5. Phone state changes I made (for the record)

| Action | Effect |
|---|---|
| `adb logcat -c` | cleared the log buffer |
| `am force-stop com.knight.console` + relaunch | restarted Knight |
| `am broadcast … DEBUG_SEND --es text '\\n601\\n'` | sent one probe frame to the cluster |
| `settings put global bluetooth_btsnoop_log_mode full` | **left on**; revert with `… empty` |
| `svc bluetooth disable` / `enable` | restarted Bluetooth once (see §4) |

No APK was installed or updated via adb. Nothing was changed in the Hero app.

---

## 6. Knight code state

`git status` in `knight/`: 2 modified files, plus untracked `.idea/` and this file.

- `LinkService.kt`: adds a `com.knight.console.DEBUG_SEND` receiver that sends `text` extra (with `\\n` turned into newlines) as a raw frame. Useful for probing frames. It is exported, so remove it before any release build.
- `TioClient.kt`: the `console ready` step is no longer settled by a data-TX frame (so the 2.5 s fallback to READY still fires for consoles that never grant credits).

Current Knight supports only the `E837D9A2` service and the 125R frame set
(`Protocol.kt`: ops 2, 3, 5, 60). Command code 53 is treated as "ready"; the
`A` frame decodes as "Unknown command 0x00".

Build notes: Java 17 is available (Microsoft OpenJDK 17.0.21). No
`local.properties`; an Android SDK path was not found at `~/Library/Android/sdk`.
`ANDROID_HOME` is unset. A build has not been attempted yet.

---

## 7. Open questions

1. What does the Xpulse send on connect other than the `A` frame, and what does the official app write back? (Needs the capture.)
2. Which `featureType` does the Xpulse use, and so which frame layout?
3. Is a handshake or reply to the `A` frame required before it accepts display frames?
4. What was the brief thing that showed on the cluster after Knight's frames?
5. Does the Xpulse also expose the OTC service (`0010676e-…`)? The scan during GATT discovery showed only `1800`, `1801`, `180A` and `E837D9A2`, so it did not on this connection. Observed.

## 8. Next steps

1. Re-check or redo the official-app capture (connect official app only, with Knight stopped and Bluetooth not toggled; run battery, missed call, SMS), then pull the bugreport and parse ATT writes to the data RX characteristic.
2. If capture stays unusable, probe from Knight with `DEBUG_SEND`: try the `Navigation` and `CommonFeatureMusic` frame variants, and a reply to the `A` frame, and note what the cluster shows.
3. Add the discovered handshake and frame set to `Protocol.kt` and `LinkService.kt`, behind a model/feature setting so the 125R keeps working.
4. Optionally set the phone's `bluetooth_btsnoop_log_mode` back to `empty` when done.

---

## 9. Graph trace of the Hero app (graphify, 2026-11-29)

Graph built over the cluster/BLE-relevant slice of the decompile:
`/Users/mohan-21973/public_repos/hero-trace/` (copy of 1,445 Java files from
`ride_guide`, `rideGuide`, `thorwrapper`, `otc`, `kogs/dashboard`, `otcengineering`,
`nativelib/{otc,uitls}`, `modellib/hmc`, `bleFeatures`). Output in
`hero-trace/graphify-out/` (`graph.json`, `GRAPH_REPORT.md`): 21,770 nodes,
44,330 edges, 977 communities. AST only (no LLM). Edges are static call/import
links, so reflection, R8 synthetic lambdas and chained calls are missed.

Findings:

1. **Only three code paths write to the cluster.**
   - TIO, plain ASCII: `SendDataToCluster` -> `BluetoothConnectionService.sendData` (calls, SMS, battery, music, nav).
   - TIO nav: `NavigateFragment` -> `sendData` (the graph misses this one, found by grep).
   - TCU path: `BleFunctions`/`BleFunc`/`BleWrite` -> `BleSDK.writeMemory` -> `VarEx` -> `OtcBle` (encrypted OTC service). Observed.
2. **A third way exists to show call/SMS/battery/nav on a cluster: the TCU memory-write path** (`BleWrite.sendMissedCall`, `sendCallState`, `sendSmsCount`, `sendNavData`). It writes bit-packed bytes to fixed addresses (`MemoryAddress`/`MsslAddress`/`JnsAddress`), chosen by `TCUType` (MSSL, MSSL_V2, JNS, JNS_V2). It is used by `BluetoothService` (`nativelib/otc`) for TCU-equipped bikes. It needs the OTC service `0010676e-…`, which the Xpulse did **not** expose on our connection. So this is probably not the Xpulse path. Inferred.
3. **`featureType` selects the TIO frame set** and is read from `VdsObject` in SharedPreferences. The value is saved from backend data in `KogDashboardTab`, `DashboardWrapper` and `HmcDashboardFrg` (`R0.h("VdsObject", …)`). The graph links `getFeatureType` to `DashboardWrapper` (9 uses), `KogDashboardConnected`, `KogDashboardPermissionKt`, `KogDashboardTab`, `PhoneStateReceiver`. The Xpulse's value is still unknown; it comes from Hero's server, not from the APK. A separate TCU-side list (`connected_vds_code` with `feature_type`, checked for `"Music"`) decides music support.
4. **`sendData` writes to `B0.d` (data RX) with `setValue` + `writeCharacteristic`**, only when `isConnected` and `connectionState == 2` (set when console command 53 arrives or a credit write completes on a bonded link). Observed. If the Xpulse never sends 53, the Hero app only reaches state 2 through `onCharacteristicWrite` on the credits characteristic with a bonded, `isConnectedAndBonded` link. Knight does not model this gate.
5. **The repeating `0A 41 00 32 65 0A` frame is not explained yet.** (An earlier version of this note claimed it matched "music volume up". That was wrong: I had misread which index the dispatch reads.) What the code does (`BluetoothConnectionService$bluetoothGattCallback$1.onCharacteristicChanged`): it builds `h = "\n" + getStringValue(0) + "\n"`, converts to CP-1252 bytes, and checks `bytes[3]` against 10, 15, 35 and 53, then switches on `stringValue.charAt(2)`.
   - If `getStringValue` keeps the NUL byte, `bytes[3]` is `0x00` and `charAt(2)` is `0x00`: the frame matches nothing and the Hero app ignores it.
   - If it stopped at the NUL, `stringValue` would be `"\nA"` and `bytes[3]` would be `0x0A` (10, "answer call"), and `charAt(2)` would throw inside the `try`.
   - I have not determined which applies on Android. Either way, no branch in this code handles an `A` frame. Treat it as unexplained until the official-app capture shows how the Hero app answers it.

Next trace targets: `BluetoothScanService.clusterConnected`, `DashboardWrapper.makeClusterConnection`, `PhoneStateReceiver`, and the backend response model that fills `VdsBleConnectionObj` (`featureType`, `serviceType`, `modelCode`) to learn which tier an Xpulse gets.

---

## 10. Lead from the 125R spec + APK defaults: the Xpulse is probably the *music* tier (2026-11-29)

Source: `XTREME-125R-CONSOLE-BLE-SPEC.md` §1c, §3, §7.3, §9 plus
`hero-source/resources/res/xml/remote_config_defaults.xml`.

### Evidence

- Spec §1c: three `featureType` tiers all go through `SendDataToCluster`: `CommonFeatures` (125R: calls, SMS, battery), `CommonFeatureMusic` (adds music), `Navigation` (adds turn by turn). The scan filter in the Hero app matches the **first 5 characters** of `bleName` (a code the backend hands out). 125R cluster: `JAU02_78A4`.
- Our bike's bonded name is `MDL0100000046596`, first five characters **`MDL01`**, no `_<MAC tail>` form. Observed.
- APK default remote config `connected_vds_code` (observed, parsed with Python):

| feature_type | codes |
|---|---|
| `No_Call` | JFW49, KCU07, KCU10, JAU01, KCU17, JFW66 |
| `Music` | **MDL00, MDL01, MDL02**, NCU01 |

  `JAU02` (the 125R) is in neither list. So `MDL01` is on the "Music" list. Code that reads this list: `nativelib/otc/BluetoothService.isMusicEnabled` (checks `feature_type` contains `"Music"`).
- **Caveats (unverified):** this is only the compiled-in default; the live value comes from Hero's server (`connected_vds_code` in Firebase Remote Config). I have **not** traced how `Music` maps to the `featureType` string `CommonFeatureMusic` in `VdsObject`. I assumed the first five characters of the name are the bike's vds code. Treat the "Xpulse = music tier" claim as a strong guess, not a fact.

### What the music tier sends (from the decompile and, for battery, the raw-bytecode fallback decompile)

Raw-bytecode decompile of `SendDataToCluster.sendBatteryNetworkData` was produced with
`jadx --decompilation-mode fallback --single-class …SendDataToCluster classes8.dex`
(output in the temp dir `fb/`). It confirms:

| Tier | Battery bucket (char) | Frame |
|---|---|---|
| `CommonFeatureMusic` | `<21`→`0`, `21..39`→`1`, `40..59`→`2`, `60..79`→`3`, `>=80`→`4` (edge branches at 60..79 fall to `4` as written; see note) | `\n3` + bucket + network + `padString(name, 17)` + `\n`, **sent twice**, +2000 ms and +5000 ms |
| `Navigation` | only on exact levels | `\n3<bucket>\n` or `\n33\n` (nav page) |
| default (`CommonFeatures`, 125R) | `<=20`→`0`, `21..39`→`1`, `40..59`→`2`, `60..79`→`3`, else `4` | `\n3` + bucket + network + name(<=15) + `\n`, +2000 / +5000 ms |

- Note on the music-tier bucket: the bytecode default for `r13` is `"4"` and the `>=80` check falls through to it, so `60..79` jumps to `L7d` (`3`), `>=80` stays `4`. Same 5 buckets as the 125R; only the `<=20` vs `<21` boundary differs (both give `0` for 0..20).
- Music-tier padding: `padString(s, 17)` appends `~` once more before stopping, giving **18** characters (also noted in the 125R spec §3.1). Observed in code: `padString` loops `str = str + "~"` until its counter equals `n` and runs once even when `length == n`. For a name of length L (<= 17) the result is length `17 + 1 = 18` only when the loop starts at L and ends at 17: it appends `17 - L + 1` characters. So the final length is **18**.
- Network field `r4`: a one-character `0`..`4` string (`networkRange`); the 125R path sends `'0'`.
- Incoming call in the music tier uses **op 7**, not op 2. The call page frame is
  `\n7` + `pad(name,17)` + state + `pad(secondName,17)` + `0` + `duration` + `volume` + `\n`
  with `state` `1` ringing, `2` active, `4` outgoing. Ring state is repeated every 1 s via `sendRingingData` (uses `getCallExampleText` music branch: `\n7<pad(name)>1<pad("~")>0<~~~~~~>d\n`).
- Clear the call page: `\n7` + `~`x18 + `0` + `~`x18 + `0` + `~`x6 + `d` + `\n` (`noActiveCallSampleData`).
- Missed calls (`\n5NN\n`) and SMS (`\n60N\n`) use the same frames in every tier. Observed in code. Whether the Xpulse accepts them without the handshake the music tier does is **unknown**.
- Music page (op 9): `\n9` + song(20) + album(20) + `00` + play state + duration char + volume char + `\n`.
- Music-tier permission: the Hero app requires the Notification Listener for this tier (`KogDashboardPermissionKt`).

### Other leads from the spec

- §4: console-to-phone commands are read from byte index 2 of the payload. The repeating `0A 41 00 32 65 0A` from the Xpulse does not match any entry (an `A` at index 1, NUL at index 2). Unexplained.
- §7.3: the spec itself lists "capture console-to-phone traffic with the HCI snoop log" and unknown opcodes `0`, `1`, `4`, `8` as the places hidden behaviour could be.
- §9: open items (full GATT dump, op 3 buckets, op 2 call alert) match what we still need for the Xpulse.

### Phone connection status at 13:27

`adb devices` shows **no devices** (the phone dropped off adb; USB or debugging authorisation lost). All device-side steps (probing, log capture) are blocked until it reconnects.

---

## 11. Build done without the bike (2026-11-29)

Built from the context above only. **Nothing here has been tested on the Xpulse.**

Environment used: `ANDROID_HOME=/Users/mohan-21973/.local/share/android-sdk`
(platforms `android-35`, build-tools `35.0.0`), a `local.properties` with `sdk.dir`
(gitignored), Gradle 8.14 from the wrapper, run with `--offline`.

```bash
cd /Users/mohan-21973/public_repos/knight
export ANDROID_HOME=/Users/mohan-21973/.local/share/android-sdk
./gradlew --offline :app:testDebugUnitTest :app:assembleDebug
```

Result: 20 unit tests pass, debug APK built at
`app/build/outputs/apk/debug/app-debug.apk` (about 22 MB). It is not installed on the phone.

### What changed in Knight

| File | Change |
|---|---|
| `Protocol.kt` | Added the music-tier frame builders: `pad` (the Hero app's off-by-one padding), `musicBattery`, `musicRinging`, `musicCallActive`, `musicCallCleared`; `KNOWN_CLUSTER_CODES`; `looksLikeMusicTier` (MDL00, MDL01, MDL02, NCU01). The 125R frame builders are untouched. |
| `Knight.kt` | New `Tier` (AUTO, COMMON, MUSIC) saved in preferences. AUTO picks MUSIC when the console's name starts with an MDL/NCU code. |
| `LinkService.kt` | In MUSIC tier: battery frame is padded and sent three times (now, +2 s, +5 s, as the Hero app does); ringing uses the op-7 page once a second; the call page is cleared after a call. Missed-call (`\n5NN\n`) and SMS (`\n60N\n`) frames are unchanged in both tiers. |
| `Scanner.kt` | A device is listed as a console if its name starts with a known cluster code, so `MDL0100000046596` (no underscore) is recognised. |
| `ui/App.kt`, `MainActivity.kt` | New "Console type" section on the link screen (Detect from name / Standard / Music), editable only while disconnected. |
| `ProtocolTest.kt` | 8 new tests for the above. |

### Not done / known gaps

- The music-tier frames are transcribed from the decompile and the raw-bytecode fallback; I have no capture showing the Xpulse accepts them.
- **Not handled yet:** the cluster's repeating `\nA\x002e\n` frame (still unexplained), the readiness handshake (Knight still goes READY after a 2.5 s timeout when no credits arrive), music metadata (op 9), turn by turn, and the Hero app's Notification Listener requirement for the music tier.
- Battery signal field is always `0`; the app sends a real 0 to 4 level. Not verified whether the Xpulse cares.
- The `DEBUG_SEND` receiver is still in `LinkService` (exported). Remove before a release build.
- Release build and signing were not attempted (no keystore).

### To test later on the bike

1. `adb install -r app/build/outputs/apk/debug/app-debug.apk` (not run; reinstalling over the current v1.1 build keeps the saved console because the debug key is the same one only if the installed build is also debug-signed; if Android refuses, uninstall first, which clears the saved console).
2. Open Knight, select the bike (`MDL01…`), confirm "Detect from name" shows `music`.
3. Watch: `adb logcat -s Knight`. Expect `-> Battery level N% (music)` frames. Note exactly what the cluster shows for each.
4. If nothing shows, switch Console type to Standard and compare.
5. Capture the official app with HCI snoop logging (see §4) for the ground truth.

---

## 12. Test bench screen (2026-11-29)

Added so frames can be tried and read back on the bench. Open it from the link
screen with **Test bench** (the system back button returns). Rebuilt: 26 unit
tests pass, debug APK at `app/build/outputs/apk/debug/app-debug.apk`. Not run on a phone.

| Area | What it does |
|---|---|
| Battery | Send a chosen level (0 to 100), or go back to the real one. While overridden, real battery changes are ignored. |
| Calls | Ring (repeats 1 per second), Answer, Hang up, Missed call. They call the service's real phone-state handler, so the standard and music frame sets, the call-page clear and the missed counter all run as they would for a real call. |
| Messages | New message (bumps the unread count), Reset counters. |
| Raw frame | Type bytes with backslash-n and backslash-x-HH escapes; ASCII only; sent on the data characteristic. |
| Canned frames | Battery, ring, call-page-cleared, missed calls, unread, in both standard and music form, plus **Grant credits again**. |
| Frame log | Every frame out (amber, →) and in (blue, ←) with printable text and hex, plus link notes (grey). Identical consecutive entries collapse into one with a count (the Xpulse's repeating `A` frame would otherwise flood it). Keeps the newest 400. **COPY** puts the whole log on the clipboard as text; **CLEAR** empties it. |

Code: `ui/TestScreen.kt`, `FrameLog.kt` (log buffer, JVM-testable), `Knight.kt` (log, `TestHooks`,
`batteryOverride`), `LinkService.kt` (implements `TestHooks`, registers while running),
`TioClient.kt` (`regrant()`), `Protocol.parseEscaped`.

Notes:
- The raw and canned sends are **not** gated on the link being ready, so frames can be tried while the link is still settling. With no connection the write is rejected and the log says so.
- The log lives in memory only (lost when the process dies). The same traffic still goes to `adb logcat -s Knight`.
- The screen needs the link service running; if it is not, it says so at the top.
- Console-to-phone frames are all logged now, including ones Knight does not understand, as "Unknown frame (0xNN)".

---

## 13. Console-to-phone frame decoded as far as the data allows (2026-11-29)

From `dump.txt` (about 50 s on the Test bench) and the earlier `knight.log`: 151 copies of one status frame, one answer, one end.

```
0A  41  <cmd>  <p1> <p2>  0A        newline, 'A', command (byte 2), two params, newline
0A 41 00 32 65 0A   command 0   params 32 65   status, about every 0.6 s
0A 41 0A 00 00 0A   command 10  params 00 00   answer call
0A 41 0F 00 00 0A   command 15  params 00 00   end call
```

- The command is at byte 2, as in the Hero app, so Knight's decoder is correct for the Xpulse. Answer and end match the Hero table; command 0 is not in it.
- The `A` at byte 1 is a fixed marker. The earlier "music volume up" reading was wrong.
- The status frame never changed across 151 copies, regardless of what Knight sent or what was pressed. Meaning of `32 65` (numbers 50/101, text `2e`, a counter or a version) is **unknown**. Whether it is a keep-alive, a waiting-for-phone ping or a state report is **unknown**.
- To settle it on the bike: watch whether any byte changes with ignition, handlebar buttons, cluster screen or movement, and whether it stops after any write.

Code: all of this is written up in the comment block above `decode` in `Protocol.kt`, plus `Protocol.STATUS`, `Protocol.parse` (splits a frame into command and params, flags odd shapes) and `Protocol.describe` (the log title; shows params for the status frame and for unknown commands only). The test bench log now reads "Status frame (meaning unknown) (0x00) · 32 65" instead of "Unknown frame". 31 unit tests pass.

### Missed call button, fixed and installed (2026-11-29 14:33)

The dump showed no "Incoming call" line. Cause: the Test bench's **Missed call** button fired ring and hang-up in the same instant, so the ring was cancelled before any frame went out. It now rings, waits 2.5 s, then hangs up (`ui/TestScreen.kt`, using a coroutine delay; the hang-up goes through `Knight.hooks` so it is skipped if the service has stopped meanwhile). Ring then Hang up by hand still works too. Expected log for a missed call in music mode: `Incoming call (music)` frames once a second, then `Clear call page`, then `1 missed call`.

The rebuilt APK (31 unit tests passing) was installed over the previous one with `adb install -r` and reported Success; package update time 14:33:58. Saved console and permissions carried over. Not yet tried on the bike.

### Still open after this round

- What the cluster actually displays for any frame Knight sends. Not recorded yet. The log shows writes accepted at the GATT level only.
- Meaning of the status frame `32 65`, and whether it is a heartbeat or a handshake request.
- The battery repeat frames (+2 s, +5 s) carry the level they were built with, so changing the level within 5 s can send an older level after a newer one. This matches what the Hero app does; not changed.
- The `DEBUG_SEND` receiver is still in `LinkService` and exported; remove before any release build.

---

## 14. Navigation test frames in the bench (2026-11-29)

Added **NAVIGATION · HERO TIO** to `ui/TestScreen.kt`. It builds two editable,
synthetic frames using the field order from Hero's `NavigationPacket`:

- **Send base**: id `1`, direction token, five-character turn distance, unit,
  ETA hour/meridian/minute/marker, roundabout exit, and GPS-lost flag.
- **Send extended**: the same fields plus remaining distance/unit/time, next
  direction/exit, and road name padded like Hero's source. The long-road-name
  `18 chars + "~"` quirk is preserved.

The default direction is `J`, an observed Hero token for one Mappls maneuver
code, but its rendered meaning is not verified. The screen explicitly warns
that these are test frames, not a captured route, and that direction/ETA
semantics remain uncertain. Values can be edited before sending.

Logging:

- A grey **Navigation fields** entry records the field values and the encoded
  body length.
- The amber outgoing frame entry records the printable payload, hex bytes, and
  whether it was queued for GATT. A GATT callback separately reports accepted
  or rejected writes. "Accepted" still does not prove the cluster displayed it.
- The same outgoing payload, hex, and queue status go to Android logcat under
  tag `Knight`: `adb logcat -s Knight`.
- If the link service is off, the app records that the frame was not sent.

Implementation: `Protocol.NavigationFields`, `navigation()`,
`navigationSummary()` and `heroRoadName()` in `Protocol.kt`; test-screen editor
and buttons in `ui/TestScreen.kt`; queue status in `TioClient.send()` and
outgoing logs in `Knight.sent()`.

Verification: `:app:testDebugUnitTest` and `:app:assembleDebug` pass (35 unit
tests). APK is at `app/build/outputs/apk/debug/app-debug.apk`. **Not installed**
or tested against the bike in this round.

---

## 15. Native macOS BLE test bench (2026-11-29)

Added `mac-testbench/`, a Rust GUI using egui/eframe and btleplug/CoreBluetooth.
It scans without a service filter. **Connect · inspect only** connects and
enumerates all discovered services, characteristics, properties and descriptors
without subscribing or writing. Read buttons are available only for
characteristics advertising READ; "Read all" follows the same check. The full
inventory and read results are copied into the in-app and persistent logs.
Subscribe/unsubscribe is explicit and reports that CCCD configuration changes.

**Enable TIO test mode** is separate and opt-in: it subscribes to the known TIO
Data TX and Credits TX characteristics, grants 10 credits, and tops up after
received data frames. Data-RX test writes use write-without-response (matching
the Xpulse characteristic property). No other characteristic writes are
provided.

The window includes battery (standard/music/Navigation candidate; music sends at
0/+2/+5 s), standard and music call frames, repeated one-second ringing, missed
call sequences, call-page clear/active, unread messages, music metadata, raw
escaped frames, editable base/extended navigation frames, incoming notifications,
and a copyable live log. The persistent log is
`~/Library/Logs/KnightMacTestBench/testbench.log`.

`inspect-readonly.sh [target]` is also provided for a one-shot terminal scan,
GATT inventory, and reads of only READ properties. It performs no subscriptions
or writes and saves output under `~/Library/Logs/KnightMacTestBench/`. Do not run
it while the GUI is connected; the console may allow only one active central.
It has been built but not run: the GUI still has the bike connected.

### Mac GATT inspection result

The Mac log at `~/Library/Logs/KnightMacTestBench/testbench.log` records a
successful inspect-only connection to the device named `MDL0100000046596`.
CoreBluetooth enumerated 2 services (`180A` and `E837D9A2`) and 13
characteristics. Nine `180A` characteristics advertised READ and were read.
Revision/model/serial/manufacturer values returned generic label text; the
remaining values were identifiers, not speed/trip data. No readable
characteristic exposed live speed, odometer, trip, fuel, gear, or engine data.

In an earlier explicit TIO test-mode session, Data TX emitted 25 copies of the
same `0A 41 00 32 65 0A` status frame and three credit top-ups. No DATA-RX
application frame was sent in that logged session. The newest log ends with an
inspect-only connection; it has not enabled TIO mode there.

This sends protocol frames directly; it cannot create real phone call/SMS/battery
events or obtain a live Mappls route. Xpulse display behavior remains unknown.
The app labels a CoreBluetooth write result as transport-only, not proof that
the cluster displayed it.

Build needs Rust and macOS Command Line Tools, not Xcode:

```
cd knight/mac-testbench
./build-macos.sh
open target/KnightMacTestBench.app
```

Rust 1.100.1 was installed with rustup here because no Rust toolchain was
present. `cargo test` passes (3 protocol tests); release build and ad-hoc
`.app` packaging succeeded. Bundle:
`mac-testbench/target/KnightMacTestBench.app`. macOS Bluetooth permission and,
if needed, pairing must be approved by the user.

---

## 16. Knight ride features and Google Maps notification navigation (2026-11-29)

Extended the existing Knight Android app (same package/install identity) to
version **1.2 / versionCode 3**. This is an experimental extension of the known
Hero TIO protocol, not a confirmed Xpulse navigation implementation.

- Added an opt-in `NotificationListenerService`. It filters to Google Maps for
  navigation and media-session notifications for music metadata; it does not
  inspect or forward unrelated notification contents. Android's Notification
  Access permission itself is broader, so the user must explicitly grant it.
- Maps parser accepts English maneuver text, next-turn distance, optional route
  distance, and ETA text/duration. It maps common maneuver phrases to Hero's
  Mappls-derived direction tokens. This is a best-effort text bridge, not a
  Google Maps API; notification formats/locales can change. If no ETA is
  extracted, it logs the step preview but does not send a malformed frame.
- Latest parsed Maps instruction is shown in the Link screen. Forwarding is
  off until the user enables **Forward turn-by-turn to console**. When enabled,
  updates use Hero's serialized navigation frame; Music tier gets the extended
  suffix. A stored latest step is sent after TIO reconnect.
- Added Hero `Navigation` battery frame selection, live music metadata, repeated
  active/outgoing music call pages, and console-originated media/volume controls.
  Answer/end call controls use `ANSWER_PHONE_CALLS`; media controls require
  Notification Access. These depend on Android/notification behavior and have
  not yet been tested on the Xpulse.
- Tier selector now includes `Navigation`; `AUTO` still treats the `MDL01` name
  as the compiled-in Music-list guess, not a confirmed backend `featureType`.

Code: `MapsNavigation.kt`, `MapsNotificationListener.kt`, `Protocol.kt`,
`LinkService.kt`, `MainActivity.kt`, `ui/App.kt`, manifest, and parser tests.
Verified with offline `:app:testDebugUnitTest` and `:app:assembleDebug`;
**42 tests pass**. APK: `app/build/outputs/apk/debug/app-debug.apk`. It has not
been installed or exercised with a live Maps route. The cluster's actual
navigation rendering remains unconfirmed.

---

## 17. Live-ride behavior notes (2026-12-04, after real rides + photo sweep)

Field notes from riding with the app, for future debugging. Each links the
symptom to the mechanism so a recurrence is diagnosable from the logs alone.

### Cluster page lifetime and the heartbeat

- The TFT **has no nav-frame timeout**: it holds the last page indefinitely.
  Any frame (battery, call, SMS) replaces what's on screen; the 30 s heartbeat
  (`LinkService.startHeartbeat`) is what puts the navigation page back.
- Freshness windows: a carried-forward maneuver is re-stated while
  `< NAV_STALE_MS` (3 min) old; `forwardMapsNavigation` refuses re-states older
  than 2 min, so a truly silent route transitions heartbeat-re-send → refused
  (log: "older than two minutes") → battery takeover at 3 min. A 1-minute
  silence is a non-event by design.
- `H` (arrival) and `B` (re-route) are **events, not states**: the heartbeat
  never re-states them. H is held 45 s by its own generation-guarded timer
  (`holdArrivalPage`, `ARRIVAL_HOLD_MS`) because Maps dismisses its
  notification ~1 s after arrival and `mapsNavigationEnded()` would otherwise
  wipe the flag instantly.

### Maps notification parsing realities (from maps-dump.log)

- Maps drops the step distance in the last stretch ("Turn right · Arrive
  6:44 pm") — accepted with zero distance when an ETA is present.
- "Rerouting..." maps to token B (RE-ROUTE banner, photo-verified); it carries
  no ETA by definition and is exempt from ETA gating.
- Arrival inference matches `arriving?|arrived?|destination` against the
  **title only** — every Maps posting carries "Arrive H:MM pm" in subText,
  which flipped 130+ mid-route updates into phantom arrivals before the fix.
  The near-zero-distance fallback is title/text/bigText only (hazard posts
  like "Object on road" share the shade).
- U-turns send P (right U-turn; Indian U-turns cross the right lane). O is
  the left U-turn. Maps never names the side.

### Token map: fully photo-verified 2026-12-04

Automated dev-screen sweep photographed all 24 tokens on the live TFT:
I/J turns, G straight, C/D slight, E/F sharp, N roundabout (exit count
inside), U roundabout-back, **O left U-turn, P right U-turn**, Q/R forks,
K/L ramp exits, V merge, Y ferry, **T car pictogram** (NOT roundabout-left —
the earlier manual probe was wrong), B RE-ROUTE banner, **H chequered flag**
(not a tick), A/M/S/W draw nothing. Earlier "verified" notes in this file
predating the sweep are superseded where they conflict.

### Known-open: "Start navigation" shown while Maps is navigating → now fails loudly (2026-12-05)

The watchdog from this section is **implemented**; the symptom below is what
it detects. What now happens instead of silence:

- **Health state** (`Ride.kt`): `lastInboundAt` (stamped only by inbound
  cluster frames), `lastMapsPostingAt` + volatile `lastMapsLivePostingAt`
  (stamped only by live Maps postings), and the `listenerSuspect` latch.
- **Watchdog** (`LinkService.healthCheck`, runs with the 30 s heartbeat):
  LINKED + 20 s of inbound silence = stale link ("Link gone quiet" log,
  hollow header dot, ClusterCard shows "No traffic for Ns — the link may be
  dead" with a Reconnect pill). An active non-arrival route whose listener
  is unbound, deaf for 16 s (≈2 Maps refresh cycles), or whose Maps
  notification vanished without a removal callback sets `listenerSuspect`
  and fires a one-shot system notification on a separate `link-alerts`
  channel ("Maps mirroring lost").
- **NavCard**: when `listenerSuspect` is set, the idle "start navigation"
  copy is replaced by the warning ("Android put the Maps listener to
  sleep — toggle notification access off and on"), the arrow turns amber
  with "do not trust this arrow", and a MIRRORING LOST chip shows. The
  latch clears only when a live posting arrives ("Maps listener recovered").
- **Self-heal**: `onListenerConnected` pulls the current Maps notification
  from the shade when nav state is null (Maps won't re-post unchanged
  wording, so no callback would come), and a mid-route disconnect is logged
  loudly ("Maps listener lost mid-route") instead of as a routine note.
- **Dev screen**: a HEALTH section shows link state, last-inbound/last-post
  ages, and listener verdict — the diagnosis path below in one glance.

Original symptom analysis (kept for the record): the NavCard fell back to
"Start turn-by-turn…" (`nav == null && preview == null`) while Maps was
navigating. Causes, in likelihood order:

1. **NotificationListenerService death** (most likely on OxygenOS): Android
   unbinds the listener; `onListenerDisconnected` sets
   `mapsNotificationAccess=false` and postings stop entirely. Log tell:
   "Notification access · listener disconnected" (now: "Maps listener lost
   mid-route" / "Maps listener suspect" from the watchdog). User fix:
   toggle notification access off/on — the NavCard now deep-links there.
2. **Arrival-hold expiry**: `holdArrivalPage` clears `mapsNavigation` after
   45 s; if Maps keeps its notification posted without reposting, nothing
   refills state until the next update. The reconnect pull (above) covers
   the equivalent gap after listener death; this case remains a benign
   45-second window after a *genuine* arrival.
3. Cold-start shell postings: a collapsed Maps notification with all-null
   extras returns early without setting the preview.

Diagnosis path: dev screen → MAPS DUMP empty while Maps navigates = cause 1;
dump populated but "CAPTURED FROM MAPS" blank = state cleared after capture
(cause 2). The HEALTH section now answers this directly.

### Build flavors

`rider` (clean: no CAMERA, no ACCESS_FINE_LOCATION, no dev screen, no trips)
and `dev` (everything: dev view, in-app-camera render reports, token sweep,
TCU scan, GPS trips). CameraX is `devImplementation`; Camera/TripTracker live
in per-flavor source sets with rider stubs. `BuildFlags.{devTools,cameraTools,
tripTools}` gate UI + permission requests. Release CI builds both and fails
if rider APK contains CAMERA, location permission, CameraX, or TripTracker.
Release sizes: rider ≈ 1.8 MB, dev ≈ 2.9 MB.
