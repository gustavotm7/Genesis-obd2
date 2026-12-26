<!-- Updated 2026-12-20 with the results of real-car testing (2 pulses per tooth, ABS latching, highway faults, test data). -->
# Build plan: Android OBD app for my Veepeak OBDCheck BLE (Genesis Coupe first, S2000 later)

You are building a native Android app with me. Work in phases. After each phase, deliver a complete, buildable project and wait for my test results before starting the next one. Where something below says "confirmed", it was tested on my car; anything else is a hypothesis to verify.

## 1. Goal

A native Android app (Kotlin, Jetpack Compose) that talks to my ELM327 BLE adapter and does three things well:

1. **Wheel speed monitor** for my 2014 Genesis Coupe: live FL/FR/RL/RR, dropout detection, drive logging and a post-drive report. This is the main feature. I've been chasing an intermittent rear-left wheel speed sensor fault (C1207).
2. **Diagnostics:** standard OBD-II (live data, codes, freeze frame, VIN), plus reading and clearing codes on the ABS/ESC module.
3. **Tools:** a guarded raw terminal and a CAN explorer that finds which message and bytes change, so I can map new data on this car and others.

Out of scope: module programming, coding, actuator tests, and anything that writes to a module (except clearing codes after confirmation).

## 2. Repository and build workflow

- **Repository:** `github.com/gustavotm7/obd-bench` (public; renamed from `Genesis-obd2` on 2026-12-21, old links redirect). It already hosts a working web version of the wheel tool at the repository root (`index.html`, served by GitHub Pages at `gustavotm7.github.io/obd-bench/`). **Do not move or break `index.html`.** Put the Android project in an `/android` folder.
- **I build from my phone, not a PC.** Add a GitHub Actions workflow (`.github/workflows/android.yml`) that, on every push to `main`, builds a **debug APK** from `/android` and uploads it as a workflow artifact. I download the APK on my phone and install it.
- Use a fixed debug keystore committed to the repository (debug only), so each new APK installs over the previous one without uninstalling.
- If you can't push to the repository yourself, give me the files as a zip with the exact folder layout, plus upload steps.
- Keep dependencies minimal: Compose, Coroutines, a small chart library (e.g. Vico) or a hand-drawn Canvas chart. `minSdk 26`, target the latest stable SDK.

## 3. My hardware (confirmed in testing)

**Adapter: Veepeak OBDCheck BLE, `ATI` reports `ELM327 v1.5`** (a clone; behaviour below).
- **BLE works.** Connected from Chrome Web Bluetooth using a GATT serial service: one characteristic with notify, one with write/writeWithoutResponse. It is most likely service `0xFFF0` with notify `0xFFF1` and write `0xFFF2`, but discover at runtime: scan the services and pick the pair with notify and write. It also accepts Bluetooth Classic SPP (`00001101-0000-1000-8000-00805F9B34FB`). Implement BLE first, SPP second, and let the user choose.
- Write in chunks of 20 bytes or fewer. Responses end with the `>` prompt.
- Accepts: `ATD`, `ATE0`, `ATL0`, `ATS1`, `ATH1`, `ATSP6`, `ATAT1`, `ATI`, `ATCAF0`, `ATCAF1`, `ATSH7D1`, `ATCRA<3-hex-digit ID>`, `ATMA`, the diagnostic requests `19 02 FF` and `18 00 FF 00`, and OBD modes.
- Rejects `ATCRA` without an argument (`?`). **Use `ATD` and re-initialise to clear filters.**
- **Locks up on `ATCM`/`ATCF`. Never send them.**
- Unfiltered `ATMA` hits `BUFFER FULL` within a few frames. Always filter to one ID for continuous monitoring.
- **Stop `ATMA` by writing a single character with no carriage return** (a bare `\r` repeats the last command and restarts monitoring). Then wait for `>`.
- **On connect, the adapter may still be monitoring from a previous session** (seen in a log: `4B1 …` frames came back in reply to `ATD`, then `STOPPED`). So on connect, send one stop character, drain input for about 300 ms, then run the init sequence.
- Init that works: `ATD`, `ATE0`, `ATL0`, `ATS1`, `ATH1`, `ATSP6`, `ATAT1`. For monitoring: `ATH1`, `ATCAF0`, `ATCRA<id>`, `ATMA`. For ABS diagnostics: `ATH0`, `ATCAF1`, `ATSH7D1`, `ATCRA7D9`.
- Throughput confirmed: about **47 frames/s** of `4B1` over BLE with `ATMA` windows of 1.5 s.

## 4. Car 1: 2014 Hyundai Genesis Coupe 2.0T (BK2), manual

VIN `KMHHT6KD4EU100000`. ISO 15765-4 CAN, 11-bit, 500 kbps (`ATSP6`). The OBD port carries live broadcast traffic.

**IDs seen on the bus (confirmed):** `153 18F 1F1 220 260 2A0 2B0 2C0 316 329 350 382 430 4B1 4F0 545`. There is **no `386`**: the usual Hyundai WHL_SPD11 message does not exist on this car.

**Wheel data (confirmed): ID `4B1` = wheel pulse counters**
- Byte 1 = FL, byte 2 = FR, byte 3 = RL, byte 4 = RR (1-based). Each is an 8-bit counter that wraps at 255 and holds steady when the car is stationary.
- Byte 8 is a checksum: the sum of bytes 1–7 (low byte), in all 19,968 recorded frames. Bytes 5–7 are 00.
- About 50 Hz on the bus, about **47 frames/s over BLE**. Example frame: `4B1 F0 09 33 CD 00 00 00 F9`.
- **The counters count 2 pulses per tooth** (both edges). Using teeth alone made highway driving read about 200 km/h. Speed = Δcount (mod 256) ÷ Δt ÷ (2 × teeth) × tire circumference. Teeth from the shop manual: **46 front, 47 rear**, so 92 and 94 pulses per revolution. The circumference is about 2.0 m, not yet calibrated. Add a calibration: steady speed against GPS or a user-entered speedometer reading.
- City driving (3 logs, about 16 min, up to about 85 km/h real): RL/RR on straights 0.999, no stalls; RL low only in left turns.
- **Highway driving (log of 2026-12-18 14:57, about 21 min): RL failed 3 times, at about 100, 115 and 102 km/h real.** In each case RL matched RR exactly up to the instant of failure (no gradual missing teeth), then the RL counter **froze** and stayed frozen until the ABS code was cleared, when it resumed within seconds. KWP read returned C1207 with status E8/F8 each time.
- **ABS module behaviour to handle:** after flagging a wheel sensor fault, the ESC module freezes that wheel's counter in `4B1` until the DTC is cleared or the ignition is cycled. The app must report the **onset** (timestamp, speed, the last 2 s of all four counters) as one fault event, mark the frozen period as "latched by ABS module", not count it as continuous dropout, and suggest reading and clearing codes.

**Other IDs (hypotheses, from Hyundai conventions):** `153` TCS11 (ESC status), `2B0` steering angle (byte 1 changes with steering), `220` yaw/acceleration (ESP12), `316`/`329`/`545` engine data, `1F1` zero at standstill with two 2-byte values changing when moving (possibly vehicle speed or torque).

**ABS/ESC module (confirmed):** request `7D1`, response `7D9`. **KWP2000 works:** `18 00 FF 00` returned `58 …`: "no codes" when clean, and **C1207 with status E8/F8** after the highway faults; **`14 FF 00` cleared it**. Use KWP `18` to read DTCs and `14 FF 00` to clear them; UDS `19 02 FF` and `14 FF FF FF` are the fallback. DTC decoding: the two top bits of the first byte select P/C/B/U, so `52 07` = C1207 and `55 13` = C1513. Show the status byte. **C1207 = range/performance (circuit intact, signal implausible); C1206 = open/short.** The UI must say which one it is. Data blocks are KWP `21 xx`, not yet mapped.

**Known codes on this car:** C1207 (rear-left wheel speed sensor range/performance; mounting face cleaned and spacer fitted, but it still sets at highway speed; new HL Mando 25A5040 sensor ordered), C1513 (brake light switch). Shop manual: rear sensor air gap 0.5–1.5 mm, sensor bolt torque 6.9–10.8 N·m.

**Car 2 (later): 2000 Honda S2000 (AP1).** OBD-II over K-line, ISO 9141-2 (`ATSP3`). Engine data only.

## 5. My preferences (follow these)

- **Structured design with early initialisation:** at app start, create the session CSV with a fixed filename format, `OBD_<vehicle>_<YYYYMMDD_HHMMSS>.csv`, and write everything to that one file for the whole session. Columns: `timestamp_ms, source, id, name, raw_hex, value, unit`. Store it in app storage, with a Share button.
- **Metric units** everywhere; engine power in metric horsepower (CV), not kW.
- Clean, minimal, dark UI: one job per screen, 48 dp touch targets, usable one-handed in a garage or by a passenger.

## 6. Architecture

```
android/app/src/main/java/.../
  transport/   Transport interface; BleTransport (GATT serial, runtime discovery), ClassicTransport (SPP); later WifiTransport (TCP 35000)
  elm/         ElmSession: single command queue, '>' detection, timeouts, stop-then-init on connect,
               capability probe, ATMA windows with auto restart on BUFFER FULL/STOPPED
  obd/         Modes 01/02/03/04/07/09/0A + SAE J1979 PID decoders
  diag/        IsoTp via ELM (ATSH/ATCRA/ATCAF1, headers off), KWP2000 (18/14/21/1A) and UDS read services, DTC decode
  can/         CanMonitor (single-ID filters), FrameStore, ByteDiff analyser (still vs moving)
  vehicles/    VehicleProfile: GenesisBK2 (4B1 pulse mapping, teeth, 7D1/7D9), S2000
  wheels/      PulseSpeedCalculator (unwrap, 0.5 s window), DropoutDetector, DriveReport
  safety/      CommandGuard
  log/         SessionLogger (CSV created at app start), log viewer and replay
  ui/          Compose screens
```

- One coroutine owns the adapter. All traffic goes through the ElmSession queue, so nothing sends two commands at once.
- Every raw adapter response goes to the session log.
- A **demo transport** replays scripted frames (including the real `4B1` frame above, with counters advancing), so the UI can be developed without the car.
- Keep the wheel tool running while the screen is off: a foreground service with a notification.

## 7. Safety rules (CommandGuard)

- **Allowed:** `AT*` except `ATCM`/`ATCF`/`ATMA` (`ATMA` only through the monitor); OBD modes 01, 02, 03, 07, 09, 0A; KWP `18`, `1A`, `21`; UDS `10 01`/`10 03`, `19`, `22`, `3E`.
- **Allowed only after a confirm dialog:** OBD mode `04`, KWP `14 FF 00`, UDS `14 FF FF FF`.
- **Always blocked:** `11`, `27`, `28`, `2E`, `2F`, `31`, `34`–`37`, `3B`, `3D`, `85`. The terminal explains why.

## 8. Phases and acceptance criteria

**Phase 0: skeleton, build pipeline and connection**
- `/android` project, a GitHub Actions workflow that builds the APK, and a debug keystore.
- Device scan (BLE) and picker, connect/disconnect, stop-then-init, capability probe.
- A guarded terminal with history and quick buttons.
- The session CSV created at launch.
- **Done when:** I install the APK from Actions on my phone, connect to the Veepeak and get `ELM327 v1.5` back from `ATI`.

**Phase 1: wheel speed monitor (main feature)**
- Live FL/FR/RL/RR numbers and a 30 s graph, with RL highlighted.
- Alarms: **dropout / fault onset** (a wheel with 0 pulses in a 0.5 s window while the others are above 5 km/h), **stall** (a wheel's counter unchanged in a frame while the others advance by 3 or more), **deviation** (RL vs RR above 2% on a straight, where FL and FR are within 1%).
- **Fault onsets (from the highway log):** log each fault **once** as an onset event with timestamp, speed and the last 2 s of all four counters at full rate. Mark the frozen stretch that follows as **"latched by ABS module"**, not as continuous dropout. **Prompt to read and clear ABS codes.**
- **Post-drive report:** duration, frames/s, gaps, stalls and fault onsets per wheel **with the speed at each fault**, time latched, RL/RR and FL/FR pulse ratios on straights, number of low-speed segments.
- Circumference calibration (GPS or a typed speedometer value).
- **Done when:** on the highway fixture the app reports **3 RL fault onsets at about 100–115 km/h** and **RL/RR about 0.999 on straights** between them; on the city fixtures, **zero faults**. The fixtures and their expected results are in `testdata/` (see its README) and are used by the unit tests.

**Phase 2: ABS module and standard OBD**
- Read and clear ABS codes over KWP (UDS fallback), with the status byte shown.
- Engine: live PIDs (RPM, speed, coolant, IAT, MAP/boost, timing, throttle, trims, lambda, voltage), codes, freeze frame, readiness, VIN.
- **Done when:** it shows "no codes" or real codes from 7D1, and my VIN.

**Phase 3: CAN explorer**
- Discover IDs (short unfiltered bursts), per-ID capture, A/B byte-diff ranking, and saving mappings to a vehicle profile.

**Phase 4: logs and extras**
- Log viewer and replay, export.
- A Genesis 2.0T dashboard: boost = MAP − baro, timing, IAT, lambda; power in CV where derived.
- S2000 profile on K-line.

## 9. Testing

- Unit tests: ELM parser, the 8-bit counter unwrap and pulse speed (36 km/h simulated with 94 pulses/rev should give 36.0), ISO-TP reassembly, KWP/UDS DTC decoding (`52 07` → C1207).
- **Real test data** from the car (`Genesis_4B1_testdata.zip`) lives in `testdata/`. Unit tests use it for the 4B1 decoding, the pulse speed calculation and fault-onset detection; results must match the expected results in its README (3 RL onsets on the highway fixture, 0 on the city one).
- The demo transport for all UI work, **including a replay mode that plays these fixtures**.
- With each phase: a short changelog and what I should test in the car.
