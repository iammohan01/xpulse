# Hero instrument console: pairing, connection and protocol

How a phone pairs with a Hero motorcycle console, how the link is brought up,
and what is sent over it. It covers the Xtreme 125R (the console Knight was
written for) and the Xpulse 210 (the one being tested now).

Every claim carries a tag so you can tell how much to trust it:

| Tag | Meaning |
|---|---|
| **[bike]** | Seen on a real console, in `adb logcat -s Knight` |
| **[hero-app]** | Read from the decompiled Hero app (`com.customerapp.hero`) |
| **[inferred]** | A reasoned guess. Not confirmed |
| **[UNRESOLVED]** | Not found yet. Where to look is noted |

Nothing here has been checked on a console beyond the two sessions logged in §9.

---

## 1. The big picture

```
 Phone (Knight or Hero app)                         Console (BLE peripheral)
 ──────────────────────────                         ────────────────────────
 1. scan, find device by name/MAC     ─────────────▶ advertises, no service UUID in the advert
 2. connect GATT (LE)                 ─────────────▶
 3. console demands encryption        ◀───────────── pairing starts, 6 digit passkey on console
    user types passkey on phone       ─────────────▶ bonded
 4. discover services, set MTU        ◀────────────▶
 5. subscribe to two characteristics  ─────────────▶ "Terminal I/O" (TIO) serial-over-BLE
 6. grant the console 10 credits      ─────────────▶
 7. send ASCII frames                 ─────────────▶ console draws icons and text
 8. console sends frames of its own   ◀───────────── buttons, keep-alives, credit grants
```

The console is a **dumb display fed by an ASCII text stream**. There are no
audio or media profiles, no Android Auto, and no Google Maps integration
anywhere in the protocol. That is why a normal Bluetooth pairing from the phone
settings does nothing useful, and why Google Maps can't talk to it directly.

---

## 2. Discovery

- The console advertises as `<model>_<last two bytes of MAC>`. On the 125R that
  was `JAU02_78A4` on `74:46:B3:B9:78:A4`. **[bike]**
- It does **not** put its service UUID in the advert, so a scan filtered on the
  service finds nothing. Scan unfiltered and classify results afterwards.
  **[bike]**
- The Hero app filters on the first five characters of a `bleName` that its
  backend returns per vehicle. **[hero-app]** (from the earlier spec)
- Xpulse 210 console: MAC `D4:06:0F:96:1C:D7`. **[bike]** Its advertised name
  was not captured. **[UNRESOLVED]**: it needs a scan log.

---

## 3. Pairing (bonding)

- The console's characteristics require encryption. Touching them makes Android
  raise pairing by itself, and the console shows a **six digit passkey** which
  you type into the phone. **[bike]** (both consoles)
- The Hero app never calls `createBond()`. It only calls
  `connectGatt(context, false, callback)` and lets the stack pair.
  **[hero-app]** `BluetoothConnectionService.java:579`
- Knight calls `createBond()` itself before connecting, because an unbonded
  GATT connect can only fail. **[bike]** Xpulse: "Pairing · look for a six
  digit code" at 12:02:50, bonded at 12:03:05, about 15 seconds including typing
  the code.
- After bonding, Knight connects at once. The Hero app gates service discovery
  on `getBondState() == BOND_BONDED (12)`. **[hero-app]**
- A bond made by the Hero app is reusable by Knight and the other way round, but
  Android caches the GATT table for bonded devices. Knight clears that cache
  (hidden `refresh()`) before discovery. **[bike]** "Service cache · cleared"
- Only one phone is paired at a time on these consoles. **[inferred]** Not
  tested. If connecting from a second phone fails, remove the first phone's
  bond from the console first.

Reset recipe when things go odd: remove the console from the phone's Bluetooth
list, remove the phone from the console's paired list, then pair again.

---

## 4. GATT layout

Dump of the Xpulse 210 console. **[bike]**

| Service | Characteristics | Use |
|---|---|---|
| `1800` Generic Access | `2A00` name, `2A01` appearance, `2A04` PPCP | standard |
| `1801` Generic Attribute | none | standard |
| `180A` Device Information | `2A23`, `2A24`, `2A25`, `2A26`, `2A27`, `2A28`, `25`, `2A2A`, `2A50` | **never read**, see §10 |
| `E837D9A2-9C49-4493-9547-8E6918A59CA8` | the four below | the Terminal I/O link |

The same `E837D9A2` set was found on the 125R, so the Xpulse needs no new UUIDs.

| Role | UUID | Properties seen | Direction |
|---|---|---|---|
| Data RX | `64AECB40-849A-44F1-934F-ADDC4B316423` | **`w` (write without response only)** | phone writes frames here |
| Data TX | `B792A4BB-DB87-436A-9066-DB63C5FB3F00` | `N` notify, has CCCD | console sends frames here |
| Credits RX | `F535DD6E-7975-4ABD-9719-491E38A81179` | `W` write | phone grants the console credits |
| Credits TX | `36E8614B-2DED-45C1-9AD3-C9F59A01F21E` | `I` indicate, has CCCD | console grants the phone credits |

The Hero app also carries a second set under `0000FEFB-0000-1000-8000-00805F9B34FB`
(Telit's own assignment, characteristics `00000001..4-0000-1000-8000-008025000000`)
and picks one at discovery with `serviceTypeValidation`. **[hero-app]** Same
frames and roles, different addresses. Neither tested console uses it.

---

## 5. Bring-up sequence

The order matters. The console is strict about it. **[bike]**, in 4 seconds:

```
t+0.0   connectGatt (LE)                         GATT connected
t+0.6   refresh cache, discoverServices          4 services found
t+2.1   requestMtu(65)                           MTU 146 granted
t+2.5   CCCD = indicate on Credits TX            ok
t+2.8   CCCD = notify on Data TX                 ok
        console starts sending its own frames here
t+2.8   write uint8 10 to Credits RX             "I will accept 10 frames"
t+3.4   (no credit grant from the console)       Knight waits 2.5 s, then proceeds anyway
t+3.5   first frame sent to Data RX              write accepted
```

- **MTU**: 65 requested, 146 granted on the Xpulse. Every frame is under 62
  bytes, so one write holds a frame.
- **Credits** are Terminal I/O's flow control. Each side tells the other how
  many frames it will accept. Knight grants 10 and tops up when it falls to 2,
  one decrement per frame received from the console.
- **Readiness**: the Hero app treats the link as live (`UART_CONNECTED`) when
  its write to Credits RX **completes** while bonded, `onCharacteristicWrite`
  at `bluetoothGattCallback$1.java:~520`. **[hero-app]** It also accepts
  console command `53`. It does not wait for the console's own credit grant.
  Knight waits for the console's credit grant, and falls back to "ready" after
  2.5 s. Neither tested console sent a grant.
- **Writes are serial**: one at a time, wait for `onCharacteristicWrite`.
  Android drops concurrent writes. One `Write rejected` was seen when the credit
  grant raced the descriptor write. **[bike]** The retry worked.

---

## 6. Phone to console frames

All frames are ASCII: `\n` + opcode + fields + `\n`, written to Data RX.
Allowed characters are `A-Z a-z 0-9` and space. Pad character is `~`.

### 6.1 Frames used on all consoles

| Opcode | Frame | Meaning | Source |
|---|---|---|---|
| `2` | `\n2<number>\n` | Incoming call, resend once a second while ringing | [hero-app] |
| `5` | `\n5<NN>\n` | Missed calls, two digits | [hero-app] |
| `6` | `\n60<count>\n` | Unread messages, literal `0` after the 6 | [hero-app] |
| `7` | `\n7<name18><state><name18>0<dur6><vol>\n` | Call state, with `~` padding | [hero-app] |

125R: calls, missed calls, messages and battery all confirmed on the dial.
**[bike]**. Xpulse 210: **none of these has been seen on the dial yet.**
**[UNRESOLVED]**

### 6.2 Battery frame (opcode `3`): the tier matters

The Hero app picks the battery frame by the vehicle's `featureType`, which its
backend supplies. **[hero-app]**, read from raw Dalvik of
`SendDataToCluster.sendBatteryNetworkData`.

| featureType | Frame | Bucket rule |
|---|---|---|
| `CommonFeatures` (125R) | `\n3<bucket><signal><name>\n` | ≤20→0, 21-39→1, 40-59→2, 60-79→3, ≥80→4 |
| `CommonFeatureMusic` | `\n3<bucket><signal><name padded>\n`, resent at +2 s and +5 s | same as above |
| `Navigation` | **`\n3<bucket>\n`, no signal field** | <20→0, ==40→1, ==60→2, anything else→3 |

For `Navigation` the app has special handling:
- It tracks the last level it sent. If the level hasn't changed, it sends nothing.
- It sends `\n3<bucket>\n` **only** when the level is one of **19, 10, 8, 6, 4 or 2**.
- For every other level it sends the fixed frame **`\n33\n`**, then resends it at +2 s.
- That strongly suggests a Navigation console has **no battery gauge**: only a
  low-battery warning near the bottom of the range. **[inferred]**

Knight currently sends `\n340\n` at 81%, the 125R format. For a Navigation
console that has the wrong shape and uses bucket `4`, which the Navigation code
never produces. This is the most likely reason the battery doesn't show.
**[inferred]**

### 6.3 Navigation frames

`NavigationPacket.toPacketString()` and `NavigateFragment` have now been traced.
The Hero field order, nominal widths, optional suffix, sender paths, and remaining
unknowns are documented in **[XPULSE-210-TFT-PROTOCOL-SPEC.md](XPULSE-210-TFT-PROTOCOL-SPEC.md) §6.7**.
This is evidence of what the Hero app constructs, not proof that the Xpulse
renders it. The exact maneuver-token map and live ETA values still need a
captured official-app route session.

---

## 7. Console to phone frames

The console notifies on Data TX. The Hero app reads the command from the
**numeric value of byte 2** of the payload. **[hero-app]**

| Code | Meaning | Hero app does |
|---|---|---|
| 10 | Answer call | `acceptRingingCall()` |
| 15 | End call | `endCall()` |
| 35 | Play/pause | media key |
| 40, 45 | Next, previous track | media |
| 50 | Mute | media |
| 53 | Link established | `UART_CONNECTED` |
| 55, 60 | Call volume up, down | volume |
| 65, 70 | Music volume up, down | volume |

Codes 20, 25 and 30 are missing from the Hero app's table. **[UNRESOLVED]**

### The Xpulse keep-alive

After the subscriptions the Xpulse console sends this every 0.6 to 0.9 seconds,
forever. **[bike]**

```
0A 41 00 32 65 0A     =     \n  A  \x00  2  e  \n
```

- Byte 2 is `0x00`, which matches no known command, so Knight and the Hero app both
  ignore it.
- The `A` matches a constant in the Hero app, `GATT_INITIAL_DATA = "A"`. My
  search found only the definition, no use. **[UNRESOLVED]**
- Is it a heartbeat, a status word, or a request for data? **[UNRESOLVED]**
  Its content never changed across about 25 frames, so it is probably a
  heartbeat. `2e` may be a version or counter, but that is a guess.
- It is **not** a credit grant. Credits arrive on Credits TX, and none did.

---

## 8. Phone-side behaviour (Knight)

- The link runs in a foreground service (`connectedDevice` type), or Android
  kills it.
- After a drop, one direct retry covers a blip. If the console is not there,
  nothing keeps dialling and nothing polls: the service waits idle with a
  **Connect** action on its notification, and the link only comes back when the
  user taps it.
- Battery is restated every 30 s: the console shows one thing at a time, so a
  call alert replaces it.
- Toggles for what is mirrored can only change while disconnected. No frame
  takes something back off the dial.
- Permissions: Bluetooth scan/connect, phone state, call log, receive SMS and
  notifications. No location, no network.

### Fix made in this session

`TioClient.incoming()` used to mark the console "ready" step as settled on
**every** incoming data frame. The Xpulse sends frames constantly, so that
cancelled the 2.5 s fallback and the phone sat at "connecting" forever, while
the console already showed "connected". Data frames no longer settle it, and they
are logged in full. **[bike]**: the link now reaches ready.

### Temporary test hook: remove before release

`LinkService` has a `com.knight.console.DEBUG_SEND` broadcast that writes any
text to the console, for probing frames from the PC:

```
adb shell am broadcast -a com.knight.console.DEBUG_SEND --es text '\n33\n' -p com.knight.console
```

It is registered **exported**, so any app on the phone could write to your
bike's console. Delete it and its `addAction` line before building a release.

---

## 9. What was observed, in order

**Session 1** (old build): paired, connected, discovered, subscribed, granted
credits. The console streamed a frame every ~0.6 s and never granted credits.
The phone stayed on "connecting" because of the bug above.

**Session 2** (fixed build): same bring-up, link reached ready after the 2.5 s
fallback, `\n340\n` written and accepted, **nothing appeared on the console.**

---

## 10. Open questions, in the order I'd chase them

1. **Is the Xpulse a `Navigation` tier console?** I inferred it. The Hero app
   stores the answer in a preference (`VdsObject`) that I can't read without
   root. **[UNRESOLVED]**
2. **Send `\n33\n` and `\n30\n` with the debug hook** and watch the dial. This
   costs nothing and settles the battery question.
3. **Write type.** Data RX advertises only *write without response* but
   `TioClient.write()` forces `WRITE_TYPE_DEFAULT` (a write request). The stack
   reported "accepted", so the console tolerated it, but the Hero app uses the
   characteristic's own default type. Knight may be doing it wrong.
   **[inferred]** Easy to test: set `WRITE_TYPE_NO_RESPONSE` on Data RX.
4. **Does the console require credits before it accepts frames?** Terminal I/O
   says yes. The console granted none, and Hero's app sends anyway.
   **[UNRESOLVED]**
5. **Read the Device Information Service** (`2A26` firmware, `2A24` model) and
   record it. Never done.
6. **The `A\x002e` frame.** See §7.
7. **Navigation packet layout.** See §6.3. Needed for Google Maps.
8. **Codes 20, 25, 30**, and phone opcodes `0`, `1`, `4`, `8`.
9. **Xpulse advertised name**, and whether the first five characters match a
   known model code.

---

## 11. Getting the missing pieces

The cheapest way to resolve most of §10 at once is a **Bluetooth HCI snoop log
of the Hero app working with the Xpulse**:

1. Developer options → *Enable Bluetooth HCI snoop log*, then toggle Bluetooth.
2. Pair the Hero app with the bike, start navigation to somewhere close, take a
   few turns, receive one test call.
3. `adb bugreport` and open the `btsnoop_hci.log` in Wireshark.
4. Filter on ATT writes to handle of Data RX. Those are the exact frames.

For the code side, the decompiled Hero app is at
`~/.local/share/hero/out/sources/` (JADX 1.5.1, 169 methods failed to
decompile). Raw-Dalvik versions of single classes can be had with
`--decompilation-mode fallback --single-class <name>`. `SendDataToCluster` is
done and saved at `~/.local/share/hero/fb/`.

Build tooling used: JDK 17 at `~/.local/share/jdk17`, Android SDK at
`~/.local/share/android-sdk`, adb at `~/.local/share/platform-tools/adb`.

---

## 12. Differences between the Hero app and Knight

| Area | Hero app | Knight |
|---|---|---|
| Bonding | implicit, lets Android prompt | explicit `createBond()` first |
| Transport | default | forced LE |
| Cache | untouched | cleared before discovery |
| Readiness | credits write completes, or command 53 | console credit grant, else 2.5 s timer |
| Write type | the characteristic's own default | forced `WRITE_TYPE_DEFAULT` |
| Battery frame | per tier, see §6.2 | the 125R form only |
| Navigation | yes | none |
| Permissions | 46 | 6 |
