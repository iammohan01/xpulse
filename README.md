# Xpulse Ride

A small Android companion for the **Hero Xpulse 210** that mirrors what matters
onto the bike's TFT cluster over Bluetooth LE — and nothing more:

- **Turn-by-turn navigation** from Google Maps (read locally from Maps'
  navigation notifications — no network, no account, no Maps API key)
- **Battery level, incoming/missed calls, unread messages, music metadata**
- **Trip recording** to GPX (phone GPS; export and open in any GPX viewer)

No servers, no tracking, no ads. The app does **not** hold the `INTERNET`
permission. ~1.8 MB release APK, four accent themes from the Xpulse 210 paint
codes — the launcher icon swaps to match the accent you pick in Settings.

## Why it exists

The official Hero app does all of this, but it is a ~140 MB application that
asks for dozens of permissions, most of them for features that have nothing to
do with the cluster. Xpulse Ride is the cluster link on its own.

## How it talks to the bike

BLE GATT, using the Telit Terminal I/O profile on service
`E837D9A2-9C49-4493-9547-8E6918A59CA8`. ASCII frames of the shape
`\n` + opcode + fields + `\n`.

| Role | Characteristic |
|---|---|
| Phone writes app-to-console bytes | `64AECB40-849A-44F1-934F-ADDC4B316423` |
| Console notifies console-to-phone | `B792A4BB-DB87-436A-9066-DB63C5FB3F00` |
| Phone grants credits | `F535DD6E-7975-4ABD-9719-491E38A81179` |
| Console grants credits | `36E8614B-2DED-45C1-9AD3-C9F59A01F21E` |

### Navigation direction tokens (verified on a live Xpulse 210)

The single direction byte in the navigation frame was mapped by probing every
letter on a real cluster:

| Token | Cluster renders | Token | Cluster renders |
|---|---|---|---|
| `I` / `J` | Turn left / right | `Q` / `R` | Keep left / right (forks) |
| `G` | Straight ahead | `N` | Roundabout (exit right) |
| `C` / `D` | Slight left / right | `T` / `U` | Roundabout exit left / back |
| `E` / `F` | Sharp left / right | `O` | U-turn |
| `K` / `L` | Ramp / ramp right | `B` | RE-ROUTE banner |
| `V` | Merge | `P` / `Y` | Vehicle / ferry pictograms |
| `H` | Arrived (tick) | `A` `M` `S` `W` | (no response) |

## Protocol documentation

Everything reverse-engineered so far, with evidence tags (`observed`,
`inferred`, `UNRESOLVED`) on every claim:

- **[docs/XPULSE-210-TFT-PROTOCOL-SPEC.md](docs/XPULSE-210-TFT-PROTOCOL-SPEC.md)** —
  the Xpulse 210 TFT/TIO specification: frames, opcodes, the navigation frame
  layout
- **[docs/XPULSE-210-CONTEXT.md](docs/XPULSE-210-CONTEXT.md)** — working notes
  from the Xpulse 210 bring-up
- **[docs/HERO-CONSOLE-PROTOCOL.md](docs/HERO-CONSOLE-PROTOCOL.md)** — pairing
  and connection flow across Hero consoles
- **[docs/XTREME-125R-CONSOLE-BLE-SPEC.md](docs/XTREME-125R-CONSOLE-BLE-SPEC.md)** —
  the Xtreme 125R console spec (where the protocol was first decoded)
- **[TCU-PROTOCOL.md](TCU-PROTOCOL.md)** — the *other* Hero stack: the TCU's
  encrypted, memory-mapped VarEx protocol (trip history, telemetry). Separate
  device from the TFT; documented for completeness.

## Building

```bash
./gradlew :app:assembleRelease   # APK in app/build/outputs/apk/release/
./gradlew :app:testDebugUnitTest # parser + protocol unit tests
```

Without a `keystore.properties`, release builds are signed with the debug key.
Tagged pushes (`git tag v1.x && git push origin v1.x`) build and publish the
APK to GitHub Releases via CI (`.github/workflows/release.yml`); add the
`KEYSTORE_*` repo secrets to sign releases with a real key.

## Credits & thanks

- **[Knight](https://github.com/thirdbyte/knight)** — the sister project this
  app grew out of. Knight decoded the Hero console protocol (originally for
  the Xtreme 125R) and proved the minimal, permission-light approach. The
  protocol specs in `docs/` and the frame-level implementation here stand
  directly on that work.
- **[Arjun P — "Reverse-engineering my Suzuki Connect"](https://www.arjunp.pro/projects/suzuki-connect-re.html)** —
  special thanks for the key insight that Google Maps' turn-by-turn guidance
  can be read locally from its navigation notifications, no API or network
  needed. The Maps → cluster pipeline in this app follows that idea.
- **[REA — Reverse Engineer Anything](https://github.com/morluto/rea)** —
  the agent-driven reverse-engineering toolkit used to take the official Hero
  app apart: APK inspection, Dalvik-level method decompilation, and
  evidence-tagged analysis. The protocol specs in `docs/` (including the raw
  Dalvik verification that corrected misleading decompiler output for the
  battery-bucket logic) were produced with REA over headless JADX.
- **[OpenCode](https://github.com/sst/opencode)** — the open-source AI coding
  agent that built most of this app: the Compose UI, the BLE link layer, the
  Maps notification parser, trip recording, and the CI release pipeline, all
  developed conversationally with the cluster in the loop for live protocol
  verification.
- The Hero Xpulse 210 owner community — for the bike worth reverse-engineering.

## License

Source available for personal, non-commercial use. The protocol documentation
is shared in the open spirit it was gathered: verify on your own hardware
before trusting it on the road.
