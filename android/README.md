# Genesis OBD — Android app

Native Android app (Kotlin, Jetpack Compose) for the Veepeak OBDCheck BLE (ELM327 v1.5 clone).
The web wheel tool at the repository root (`index.html`) is separate and unchanged.

## Getting the APK on your phone

Every push that changes `android/` runs **Actions → Android APK**, which runs the unit tests and
builds a debug APK.

- **From `main`:** open the repository's **Releases → "Android debug build (latest)"** and tap
  `GenesisOBD-debug.apk`. This is the easiest route on a phone.
- **From any branch (or `main`):** **Actions → latest "Android APK" run → Artifacts →
  `GenesisOBD-debug-<n>`**. Artifacts download as a `.zip` (you need to be signed in to GitHub);
  open it in Files and tap the `.apk` inside.

The APK is signed with the debug key in `keystore/debug.keystore` (debug only, password
`android`), so each new build installs over the previous one. The version code is the Actions run
number.

The first install asks you to allow installs from your browser or Files app.

## Building locally (optional)

JDK 21, Android SDK with platform 37.2, then from `android/`: `./gradlew testDebugUnitTest assembleDebug`.

Toolchain: AGP 9.5.3 (built-in Kotlin), Gradle 9.9.4, Kotlin 2.4.21, Compose BOM 2026.12.00,
`compileSdk` 37.2, `targetSdk` 37, `minSdk` 26.

## Layout

```
app/src/main/java/io/github/gustavotm7/obd/
  transport/  Transport, BleTransport (GATT serial, runtime discovery), ClassicTransport (SPP), DemoTransport
  elm/        ElmParser, ElmSession (single queue, '>' detection, timeouts, stop-then-init, probe)
  safety/     CommandGuard (allow / confirm / block)
  log/        SessionLogger (CSV created at app start)
  vehicles/   VehicleProfile, GenesisBK2
  bt/         BLE scanner, paired devices, permissions
  ui/         Connect, Terminal, Log screens
```

## Changelog

### Phase 0 — skeleton, build pipeline, connection

- `/android` project, GitHub Actions workflow (tests + debug APK + artifact, rolling pre-release on
  `main`), committed debug keystore.
- **Connect screen:** BLE scan (Veepeak-like names first) plus paired Classic devices for SPP, one-tap
  reconnect to the last adapter, and a **demo adapter** that needs no car.
- **BLE:** finds the serial service at runtime (FFF0/FFF1/FFF2 first, then any custom service with a
  notify and a write characteristic), writes in ≤ 20-byte chunks, one GATT operation at a time,
  retries once on the common status-133 failure. The service and characteristics used are shown.
- **Stop-then-init on connect:** sends one stop character (no CR), drains for 300 ms of quiet
  (2.5 s max), then `ATD ATE0 ATL0 ATS1 ATH1 ATSP6 ATAT1`. If the adapter was idle, the stop
  character makes the first `ATD` come back `?`, so it is resent once. Anything drained is shown on
  the Connect screen and logged.
- **Capability probe:** `ATI`, `AT@1`, `ATRV`, `ATDP`, `ATDPN`, `0100`.
- **ElmSession:** one lock around the adapter, so only one command is ever on the wire; replies end at
  `>`; per-command timeouts (AT 2 s, ATD 3 s, requests 5 s); stray input between commands is logged,
  not lost.
- **Terminal:** guarded, history, quick buttons (ATI, Voltage, Protocol, 0100, RPM, Speed, Coolant,
  Codes, VIN, ABS mode, ABS codes, Engine mode). Commands and macros run strictly in order.
- **CommandGuard** as in the plan, plus these extra rules (say if you want any removed):
  - empty input is blocked (a bare CR repeats the previous command);
  - `ATCF*` is blocked, which includes `ATCFC`, because the clone may read it as `ATCF`;
  - `ATMR`/`ATMT` are treated like `ATMA` (monitor only);
  - bare `ATCRA` is blocked with the "use ATD" hint;
  - `ATBRD`/`ATBRT` (baud rate) are blocked; `ATPP` (adapter memory) needs a confirm;
  - other `14 …` variants, `10 xx` other than `01`/`03`, mode `08` and any service not on the list are
    blocked (default deny).
- **Session CSV** `OBD_GenesisBK2_<YYYYMMDD_HHMMSS>.csv`, created at app start in app storage, columns
  `timestamp_ms,source,id,name,raw_hex,value,unit`. Every command and full reply is an `ELM` row
  (`value` = reply time in ms); connection events are `SYS`, drained/stray text `RX`, the stop
  character `TX`, terminal blocks/confirms `TERM`. The Log tab shows the latest rows and shares this
  or earlier files.
- Unit tests: ELM parser, CommandGuard, CSV logger, and an end-to-end session against the demo
  adapter (stop-then-init from both a monitoring and an idle adapter, serialised commands, ABS over
  KWP, multi-frame VIN).

Not in Phase 0 (by plan): the wheel monitor, the foreground service, DTC decoding, CAN explorer.

## Vehicle roadmap

Each car gets its own `VehicleProfile`, which also sets the vehicle name in the session CSV.
Protocols marked "to verify" are expectations, not yet tested on the car.

| Car | Engine | Expected OBD protocol | Status |
|---|---|---|---|
| 2014 Hyundai Genesis Coupe 2.0T (BK2) | Theta II 2.0T | ISO 15765-4 CAN 11/500 (`ATSP6`) | confirmed, main car |
| 2000 Honda S2000 (AP1) | F20C | ISO 9141-2 K-line (`ATSP3`) | planned, engine data only |
| Honda Civic Si (FA5) | K20Z3 | ISO 15765-4 CAN (to verify) | planned |
| BMW 330i (E46) | M54B30 | ISO 9141-2 K-line (to verify) | planned |

## What to test in the car (Phase 0)

1. Install the APK. Open it once with no car: **Connect → Use demo adapter**. It should show
   ELM327 v1.5, 12.4V, ISO 15765-4 (CAN 11/500), "Car (0100): responds", and a "Stopped on connect"
   box with 4B1 frames and `STOPPED`.
2. In the car, with the ignition on: **Allow Bluetooth → Scan for adapters** and tap the Veepeak.
   **Done when the status bar and Connect screen show `ELM327 v1.5`.** Note the "Link" line (service
   and characteristics); it should say FFF0 / FFF1 / FFF2.
3. Disconnect and reconnect with **Reconnect …**: it should work again without re-scanning.
4. **Terminal:** ATI, Voltage, 0100, VIN (should show your VIN bytes over three lines), then
   **ABS mode** and **ABS codes** (expect `58 00` with no codes). Try `ATCM` and `2E F1 90 00`
   to see them blocked, and `04` to see the confirm dialog (press Cancel).
5. **Log → Share CSV** and send me the file. If anything fails, the CSV has every byte exchanged.
6. Optional: if the Veepeak also shows up as a paired Classic device, try the SPP entry.
