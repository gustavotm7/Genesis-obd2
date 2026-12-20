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
  transport/  Transport, BleTransport (GATT serial, runtime discovery), ClassicTransport (SPP),
              DemoTransport (scripted lap, or replay of a recorded log)
  elm/        ElmParser, ElmSession (single queue, '>' detection, timeouts, stop-then-init, probe)
  can/        CanMonitor (ATMA windows, one-ID filter, stop with one character)
  wheels/     PulseSpeedCalculator, FaultDetector (onset / latched / stall / deviation),
              DriveReport, WheelMonitor, LogAnalysis
  diag/       IsoTp (ELM multi-frame), Dtc (KWP/UDS decoding), AbsDiagnostics (read/clear 7D1)
  safety/     CommandGuard (allow / confirm / block)
  log/        SessionLogger (CSV created at app start), LogReader (app and web-tool CSVs)
  vehicles/   VehicleProfile, GenesisBK2 (4B1 mapping, 92/94 pulses per rev, 7D1/7D9)
  service/    WheelService (foreground service, screen-off monitoring)
  gps/        GpsSpeed (calibration)
  bt/         BLE scanner, paired devices, permissions
  ui/         Connect, Wheels, Terminal, Log screens
```

## Changelog

### Phase 1 — wheel speed monitor

Includes the results of real-car testing (`docs/obd_app_plan.md` has the updated plan).

- **Wheels tab:** live FL/FR/RL/RR in a 2×2 grid laid out like the car (RL outlined), a 30 s chart
  with RL on top, an events list, Start/Stop. The screen stays on while monitoring.
- **Speed:** 4B1 bytes 1–4, 8-bit counters, **2 pulses per tooth → 92 front / 94 rear per rev**.
  Speed = Δcount (mod 256) ÷ Δt ÷ pulses per rev × circumference, over 0.5 s (display) and 2 s
  (straight/turn detection, deviation, calibration). After a gap long enough to hide a counter
  wrap (> 600 ms, or more than ¾ of a wrap at the current speed) the history restarts instead of
  guessing.
- **Monitoring:** ATMA in 1.5 s windows filtered to 4B1 (`ATH1 ATCAF0 ATCRA4B1`), stopped with one
  character, restarted automatically after BUFFER FULL / STOPPED. Other commands (terminal, ABS
  codes) can run between windows; the monitor redoes its filter setup afterwards. On stop, the
  adapter is re-initialised so the filter is cleared.
- **Faults, built around the ABS latch seen on the car:**
  - a wheel counter that stops while the others move is a *freeze episode*;
  - back within 0.5 s → **stall** (if the others advanced ≥ 3 in a frame);
  - still frozen at 0.5 s with the others above 5 km/h → **one fault onset**, logged once with
    time, speed (average of the other three wheels just before), the wheel's ratio to its axle
    partner just before, and **the last 2 s of all four counters at full rate** (`FAULT` rows);
  - the frozen stretch after that is shown and reported as **LATCHED by ABS module**, never as
    more dropouts; when the counter moves again the app notes whether codes were cleared just
    before ("resumed after code clear") or not ("resumed by itself");
  - **deviation:** RL vs RR > 2 % on a straight (FL/FR within 1 %, ≥ 20 km/h, over 2 s). Paused
    during and 2.5 s after any freeze, since the 2 s window still holds it.
- **On a fault:** a red banner on the Wheels tab and a heads-up notification prompt you to read and
  clear the ABS codes.
- **ABS codes (7D1/7D9), on the Wheels tab:** read with KWP `18 00 FF 00` (UDS `19 02 FF`
  fallback), clear with `14 FF 00` (UDS `14 FF FF FF` fallback) after a confirm dialog. Each code
  shows its status byte decoded, and C1207 (range/performance: circuit intact, signal
  implausible) is told apart from C1206 (open/short). Reads and clears are logged as `DIAG` rows.
- **Drive report:** duration, distance, frames/s, monitor windows, gaps, **each fault with its
  time, speed, ratio just before and how long it stayed latched**, latched time per wheel, stalls,
  deviations, RL/RR and FL/FR on straights, RL/RR in left and right turns, low-speed segments.
  Frames during a freeze are left out of the ratios. Shareable as text; also written to the CSV
  as `REPORT` rows.
- **Calibration:** type the circumference, compare with a speed you read (tap Hold at the moment
  you read it), or use the phone's GPS (applies after 5 s of steady speed above 30 km/h). Uses
  the front wheels (not driven, no slip). Saved per vehicle.
- **Screen off:** a foreground service with a live notification and a partial wake lock keeps
  monitoring running; Stop from the notification.
- **Demo adapter:** the scripted lap now has 92/94 pulses per rev and a 105 km/h stretch where RL
  faults and the ABS module latches its counter, storing C1207 (status E8), until you clear the
  codes in the app.
- **Replay and analysis of recorded logs:** "Replay a log file" (Connect tab) plays the 4B1 frames
  of a CSV (this app's or the web tool's) through the demo adapter at their recorded timing, so the
  whole UI runs on a real drive. "Analyse a log file" (Log tab) runs a CSV through the same fault
  detection and report instantly.
- **CSV rows added:** `CAN` (every monitored frame), `CALC` (speeds every 0.5 s, flagged when
  latched), `FAULT` (onsets and their 2 s snapshot), `ALARM` (stall, resume, deviation), `DIAG`,
  `REPORT`.
- **Tests (61):** counter unwrap, 36 km/h → 36.0 with 94 pulses/rev, teeth-only doubling the speed,
  wraps and gaps, every fault case (latch = one onset, resume after clear, three highway faults with
  RL/RR 0.999 between, stall vs fault, stops), report ratios, ISO-TP, DTC decoding (`52 07` →
  C1207), ABS read/clear against the demo module, CSV reading, and a recorded latch replayed through
  the emulated adapter into the live monitor.
- **Still to do:** the real fixtures from `Genesis_4B1_testdata.zip` (did not arrive with the
  message): add them to `testdata/`, bundle them as replayable logs, and add the acceptance tests
  (3 RL onsets on the highway log, 0 on the city logs).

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

## What to test (Phase 1)

Without the car:
1. **Connect → Use demo adapter → Open wheel monitor → Start.** Watch one 2-minute lap: the left turn
   (RL/FL drop 4 %), the crawl, two RL stalls at ~94 s, and at ~100 s an **RL fault at 105 km/h**:
   red banner, RL tile LATCHED, a notification.
2. In the banner: **Read codes** (C1207, status E8, "range/performance"), then **Clear codes** →
   confirm. RL should move again within seconds ("resumed after code clear").
3. **Stop → Report:** 1 RL fault at 105 km/h, 2 stalls, RL/RR ≈ 0.999 on straights.
4. **Log → Analyse a log file:** pick a CSV saved by the web tool (e.g. your highway log). It should
   list 3 RL faults at about 100–115 km/h.
5. **Connect → Replay a log file:** the same CSV, then Start on the Wheels tab, to watch it live.
6. With the monitor running, turn the screen off for a minute: the notification keeps updating.

In the car (when you can):
1. Connect, Start, drive. Speeds should be close to the speedometer (slightly under it, as
   speedometers read high). Calibrate with **Use phone GPS** at a steady 50–80 km/h.
2. On the highway, if RL faults: one onset event with the speed, the banner, then read and clear.
3. Stop → Report → Share, and Log → Share CSV.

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
