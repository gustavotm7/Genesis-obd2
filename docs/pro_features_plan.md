# Plan: professional scan-tool functions in the app

*Written 2026-12-20, after Phases 0–4. Phase 5 is built; the order for the rest is in
[`closing_gaps_plan.md`](closing_gaps_plan.md).*

## 1. What "professional" tools do

From scan-tool catalogs and Hyundai service information (sources at the end), professional
bidirectional tools offer roughly nine kinds of function:

| # | Function | What it means | Diagnostic service used |
|---|---|---|---|
| A | All-system scan | Find every module, read and clear its codes | KWP `18`/`14`, UDS `19`/`14`, ID reads `1A` / `22 F1xx` |
| B | Enhanced live data | Manufacturer data beyond OBD-II (ESC wheel speeds, steering angle, yaw, brake switch, boost target, knock retard…) | KWP `21 xx`, UDS `22 xxxx` |
| C | Active tests | Run an actuator: ABS pump and valves, fans, fuel pump, lamps | KWP `30`, UDS `2F` |
| D | Service functions and calibrations | SAS calibration, longitudinal G sensor calibration, ABS air bleeding, adaptive value resets, oil/battery/TPMS resets | UDS `31` routines (KWP `31`/`3B` on older modules), often in an extended session (`10 03`) |
| E | Coding and adaptations | Change module configuration (variant coding) | KWP `3B`, UDS `2E`, usually after security access `27` |
| F | Programming (flashing) | Replace module software | `10 02`, `27`, `34`–`37` |
| G | Security and keys | Immobiliser, key programming, PIN codes | `27` and manufacturer procedures |
| H | Guided diagnostics | Step-by-step tests per fault code, specs, wiring | Repair information, not a protocol |
| I | Measurement | Oscilloscope, multimeter, sensor signal shape | Extra hardware |

Hyundai's dealer tool (GDS) lists, for the ESC module on recent Genesis models, **Air Bleeding
Mode**, **SAS calibration (CAN-ESP)** and **Longitudinal G sensor calibration (HAC/DBC only)**.
No source found gives these for the Genesis Coupe BK specifically, or the request bytes behind
them for any Hyundai.

## 2. Can the Veepeak (ELM327 v1.5 clone over BLE) do it?

| # | Function | Adapter can carry it? | What actually limits it | Verdict |
|---|---|---|---|---|
| A | All-system scan | Yes | Which module addresses exist on the BK (not published) | **Do** (Phase 5) |
| B | Enhanced live data | Yes | Meaning of each data byte (mapped by experiment) | **Do** (Phase 6) |
| C | Active tests | Yes, short single-frame requests on CAN | Request bytes are Hyundai data; must be learned from a real tool | **Do, learned per test** (Phases 7, 9) |
| D | Service functions | Yes, if the request fits in 7 bytes and needs no security access | Same as C, plus preconditions (wheel straight, standstill, battery) | **Do, learned per function** (Phases 7, 8) |
| E | Coding | Partly: long writes need multi-frame sending, which the ELM327 does not do reliably; most need `27` | Hyundai's security algorithm is proprietary | **Read and back up only** (Phase 10) |
| F | Flashing | No: too slow, no reliable multi-frame transmit, a dropped BLE link can brick a module | Hardware and risk | **Never** |
| G | Keys / immobiliser | — | Theft-relevant; proprietary | **Never** |
| H | Guided diagnostics | n/a | Content, which we can write for the faults you have | **Do for your codes** (Phase 11) |
| I | Measurement | No | Needs a scope or multimeter | Out of scope; the app can record what you measure |

In short: an ELM327 is a serial pass-through. On CAN it can send any short diagnostic request,
so **the limit for A–D is knowing the right bytes, not the adapter**. E–G are blocked by
security access, the adapter's multi-frame and reliability limits, and safety.

An **STN-based adapter** (e.g. OBDLink MX+/CX) would remove some limits: bigger buffer,
multi-ID filters, reliable multi-frame transmit, higher throughput. The app's transport layer is
ready for one, but it is optional: nothing in Phases 5–11 requires it.

## 3. Safety rules for anything that writes

These extend the CommandGuard from the original plan. The **terminal stays read-only**; anything
that acts on the car only runs as a **procedure**:

1. **One procedure per function**, stored as a reviewed script: module, session, exact request
   bytes, expected replies, timing, and how to stop it. No free-form `2F`/`31`/`3B` from the
   terminal, ever.
2. **Bound to the car:** a procedure learned on your Genesis (VIN `KMHHT6KD4EU115970`, ESC
   identification from `1A`) only runs when the VIN and the module identification match.
3. **Preconditions checked live before and during:**
   - standstill: 4B1 wheel speeds 0 and `010D` = 0;
   - battery ≥ 12.2 V (`ATRV`);
   - engine state as the procedure needs (RPM from `010C`);
   - steering straight for SAS calibration (angle from the ESC data block);
   - no other monitor running.
4. **Confirm screen** with the procedure's steps, risks and how to undo. The user taps *Run*.
5. **Watchdog:** each procedure has a maximum duration. If a reply is missing, the link drops or
   a precondition fails, the app runs the procedure's stop steps (end the routine or return
   control `2F … 00`, then `10 01` default session) and reports it.
6. **Everything logged** in the session CSV with a `PROC` source, so any run can be reviewed.
7. **Never:** flashing, security-access workarounds, immobiliser/keys, odometer, or turning off
   safety or emissions functions (ABS, ESC, airbags, catalyst/O2 monitoring).

## 4. Where the request bytes come from

1. **Recording a professional tool (main route).** Plug an OBD **Y-splitter** into the car, with
   the Veepeak on one branch and a bidirectional tool (borrowed, rented, or a shop's) on the
   other.
   - The app listens to the diagnostic IDs while the tool runs, say, SAS calibration. On CAN,
     request and reply IDs differ only in the last digit (7D1/7D9), so `ATCRA 7DX` should catch
     both; this clone's support for the `X` wildcard must be tested first.
   - It turns the recording into a draft procedure: session changes, requests, replies, timing.
   - We review it together, mark the preconditions, and test it with you at the car.
   - A recording that contains security access (`27`) cannot be replayed (the seed changes each
     time) and is marked unsupported.
2. **Published procedures**, where Hyundai or a reliable source documents the bytes.
3. **Never by guessing.** No trying routine IDs on a live module.

## 5. Phased roadmap

Each phase: build → unit tests and demo adapter → you test on the car → next phase.

### Phase 5 — all-module scan (read-only)
- Probe the usual Hyundai CAN diagnostic pairs (`7D0`–`7D7` → `+8`, `7E0`–`7E7` → `+8`, and
  others found with the CAN explorer) with tester present `3E` and identification
  (`1A 80`–`9F` KWP, `22 F1 87/89/90` UDS). Short timeouts; read-only.
- List each module found: address, protocol, part number, software version.
- Read codes from every module, with status bytes, and offer *clear* per module behind a confirm,
  as for ABS today.
- One-tap **health report** (all modules, codes, readiness, wheel report), shareable.
- **Done when:** the scan finds ECM (7E0) and ESC (7D1) plus whatever else the BK has, and the
  report matches what a dealer scan would show.

### Phase 6 — enhanced live data (read-only)
- **Data-block explorer** for KWP `21 01`…`21 FF` and UDS `22 xxxx`: read each block, then rank
  bytes A/B the way the CAN explorer does (e.g. wheel straight vs turned, brake pedal off vs on).
- First targets on the ESC: **brake light switch** (your C1513), **steering angle**, **yaw and
  lateral G**, the ESC's own four wheel speeds and sensor status (useful for C1207).
- ECM targets for the 2.0T: boost target vs actual, wastegate duty, knock retard per cylinder,
  if present.
- Mapped values join the dashboard and the log.
- **Done when:** the brake switch and steering angle are mapped and shown live from the ESC.

### Phase 7 — procedure recorder and player
- Recorder (Y-splitter mode): capture `7DX`/`7EX` traffic with timing; draft a procedure from it.
- Player with the rules in section 3. Procedures are stored as reviewable text in the repo
  (`procedures/BK2/…`).
- Simulated on the demo adapter first: a fake ESC that answers a recorded SAS calibration,
  including failure paths (a precondition lost mid-way, no reply, link drop).
- **Done when:** a recorded procedure replays correctly on the demo ESC, and on the car it
  replays a harmless read-only sequence identically.

### Phase 8 — service functions (one at a time)
Candidates, in order of usefulness and safety for your car:
1. **SAS calibration** (ESC). Needed after alignment or steering work. Preconditions: standstill,
   engine running or ignition on per Hyundai's procedure, steering wheel exactly straight
   (checked from the mapped angle).
2. **Longitudinal G sensor calibration** (ESC), if the BK's ESC offers it (only listed for
   HAC/DBC-equipped models).
3. **ABS air bleeding mode** (ESC). Guided: a helper on the pedal, fluid level checks, the
   sequence of wheels, pump cycles timed by the module.
4. **ECM adaptive values reset** (fuel trims, throttle relearn), if the ECM exposes it.

Each one is learned with the recorder, reviewed, tested on the car with you present, then
enabled.

### Phase 9 — active tests
- ESC: pump motor run, individual inlet/outlet valve tests.
- Body/engine: cooling fan, fuel pump, lamps, as the modules found in Phase 5 allow.
- Limits: standstill only, time-limited by the module or the app's watchdog, a big *Stop*
  button that sends the return-control request.

### Phase 10 — coding: read and back up only
- Read and save every module's configuration/coding data (`22`/`21`), stamped with VIN and
  software version, so a shop's later changes can be compared or restored by the shop.
- No writing of coding from the app: it needs security access and long multi-frame writes,
  which this adapter and this project should not attempt.

### Phase 11 — guided diagnostics for your faults
- **C1207 (RL wheel speed sensor, range/performance)**:
  - checklist with the shop-manual values (air gap 0.5–1.5 mm, sensor bolt 6.9–10.8 N·m);
  - tone-ring and bearing checks;
  - a guided highway reproduction drive using the Phase 1 onset detection;
  - a before/after comparison when the new Mando 25A5040 sensor is fitted.
- **C1513 (brake light switch)**: live switch state from the ESC (Phase 6) against the brake
  lamp, pedal free play, and a guided adjustment check.
- Same template for any new code found by the all-module scan.

### Alongside
- **Wi-Fi transport** (TCP 35000) and optional **STN adapter** support.
- FA5 Civic Si and E46 330i: confirm protocols on the cars, then their own all-module scans
  (Honda and BMW use different addressing; BMW E46 modules sit behind K-line diagnostics).

## 6. What I need from you

- **Phase 5:** nothing beyond the car and the Veepeak.
- **Phase 6:** a few minutes at the car: steering lock to lock, brake pedal on/off, while the
  explorer records.
- **Phase 7 onwards:** an **OBD-II Y-splitter cable** (cheap), and **one session with a
  bidirectional scan tool** that supports the Genesis Coupe's ESC (borrowed, rented, or at a shop
  that lets you plug in alongside). Each function it performs once can then be learned.
- Your go-ahead per function before it is enabled on the car.

## Sources

- Hyundai GDS ESC menus (other Hyundai/Genesis models): [G90 ESC](https://scandoc.online/last/0/32/1/38/4/0/5?lng=DA),
  [G80 VDC](https://scandoc.online/last/0/32/1/21/3/1/5), [EQ900 VDC](https://d2.scandoc.online/last/0/32/1/16/3/2/4)
- Hyundai ESC training document (SAS calibration): [ESC i20 RM](https://www.scribd.com/document/525212473/ESC-i20-RM)
- Hyundai Elantra SAS testing and calibration: [autorepairshq](https://manuals.autorepairshq.com/Hyundai/2007/Elantra%20L4-2.0L/Repair%20and%20Diagnosis/Brakes%20and%20Traction%20Control/Antilock%20Brakes%20%2F%20Traction%20Control%20Systems/Steering%20Angle%20Sensor/Testing%20and%20Inspection)
- Xtool H6 Pro manual (SAS calibration preconditions): [manualslib](https://www.manualslib.com/manual/3105815/Xtool-H6-Pro.html?page=38)
- Autel catalog (active tests, service resets): [issuu](https://issuu.com/autel2/docs/fulltool-catalog-07112024)
- UDS services (27, 2F, 31): [Wikipedia](https://Www.Wikipedia.org/wiki/Unified_Diagnostic_Services)
- ELM327 limits (8-byte limit on K-line, CAN procedures, clone quality): [dap4cs](https://dap4cs.com/elm327),
  [ELM327 data sheet](https://www.scantool.net/scantool/downloads/103/elm327dsh.pdf)
- Security access in third-party dongles: [Pen Test Partners on OBDeleven](https://www.pentestpartners.com/security-blog/obdeleven-vulnerability)
- Hyundai variant coding and calibration notes: [I-CAR](https://rts.i-car.com/collision-repair-news/calibration-research-tips-hyundai-variant-coding.html)
- Genesis Coupe BK body module (IBU/BCM) bulletin: [NHTSA MC-11000314](https://static.nhtsa.gov/odi/tsbs/2024/MC-11000314-0001.pdf)
- Hyundai-specific scan tools with actuator tests: [HiCOM](https://www.slideshare.net/buyobdtool/how-tousehicomforhyundaiandkia),
  [Carista Hyundai functions](https://carista.com/en-us/apps/supported-cars/hyundai/elantra/5th-gen)
