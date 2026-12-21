# OBD Bench: what's left, and what to improve next

Written 2026-12-21, after the second workflow batch and the OBD Bench rename (PR #3).

## 1. Still open from the earlier plans

The original build plan (`obd_app_plan.md`, Phases 0–4) is done. From `pro_features_plan.md`,
Phase 5 (all-module scan) is done, and so is the C1207 part of Phase 11. The rest is still open:

| Item | State | What it needs |
|---|---|---|
| **Phase 6: enhanced live data.** Explorer for KWP `21 xx` and UDS `22 xxxx` blocks; ESC brake switch, steering angle, yaw, its own wheel speeds; ECM boost target, wastegate duty, knock retard | Not started | A few minutes at the car (steering lock to lock, brake on/off) while the explorer records |
| **Phase 7: procedure recorder and player** | Not started | An OBD Y-splitter and one session with a bidirectional scan tool on the car |
| **Phase 8: service functions.** SAS calibration, G-sensor calibration, ABS bleed, ECM adaptive reset | Not started | Phase 7, then your go-ahead per function |
| **Phase 9: active tests** (ESC pump and valves, fan, fuel pump) | Not started | Phase 7 |
| **Phase 10: read and back up module coding** | Not started | Phase 6's block reader |
| **Phase 11: C1513 brake switch guide** | Waiting | The brake switch mapped in Phase 6 |
| **Wi-Fi adapters** (TCP 35000) and **STN chips** (OBDLink) | Done (2026-12-21); not tried with a real Wi-Fi or STN adapter | A Wi-Fi ELM327 or an OBDLink to test with |
| **FA5 Civic Si, AP1 S2000, E46 330i** | Profiles exist; protocols are guesses | Each car once: confirm the protocol, then its own module scan (Honda and BMW use other addressing) |
| **Testing on the real car** | Nothing since Phase 1 | Phases 2–5, the workflows, the VIN scanner and the new icon have only run on the demo adapter |

## 2. New improvements found in this research

Ranked by benefit for the effort. Items marked *offline* need no car time to build.

### 2.1 Faster live data (offline, then measure on the car)
The app already packs up to 6 PIDs into one Mode 01 request. Three more gains:

- **Expected-response digit.** Add a count after the request, e.g. `010C0D05 1`. This tells the
  ELM327 how many replies to expect, so it returns at once instead of waiting out its timeout.
  The ELM327 manual's own example goes from about 6 to 10–12 replies per second. Learn the count
  at connect from how many ECUs answer `0100` (one, on the manual BK2). Fall back to no digit if
  replies go missing; the manual warns a count that is too low causes resends.
- **ATST tuning per car.** The app uses `ATAT1` with the default timeout. Car Scanner's guide
  lowers ATST step by step until replies drop, then keeps a safe margin. Do this once per car as an
  automatic test, and store the result with the vehicle.
- **BLE connection priority.** Request `CONNECTION_PRIORITY_HIGH` while live data, the
  dashboard or the wheel monitor runs, and go back to balanced when idle. Log the interval the
  phone actually grants, because phones may change it.
- Show the **actual update rate (Hz)** on the Live screen, so each change can be measured.

### 2.2 Complete Mode 06, plus Mode 09 and Mode 05 (offline)
- **All Mode 06 monitor results**, not only misfire. Catalyst, O2 sensors and heaters, EGR and
  EVAP each come with a value, a minimum and a maximum. Show pass/fail and how close each is to
  its limit: catalyst efficiency close to its limit is an early warning before a P0420. The unit
  and scaling IDs are public; Hyundai's own test names are not, so show "OBDMID 21 / TID 84" with
  the generic system name.
- **Mode 09 calibration ID and CVN** (`09 04`, `09 06`): shows a reflashed or tuned ECU.
  Useful in the pre-purchase check.
- **Mode 09 in-use performance counts** (`09 08`): how often each monitor has run, against
  ignition cycles. Very low counts together with "readiness complete" suggest codes were cleared
  recently, which strengthens the pre-purchase check.
- **Mode 05** (O2 sensor test results) for the K-line cars (S2000, E46), where Mode 06 does not
  cover the O2 sensors.

### 2.3 Custom PIDs with formulas
Car Scanner and Torque both let users add enhanced PIDs: header, request, and a formula over bytes
A, B, C. This is the general form of Phase 6: anything found with the block explorer becomes a
saved PID that the dashboard, the log and the workflows can use. Also import Torque-style CSV PID
lists, so community lists for the other cars can be loaded without code changes.

### 2.4 Condition-triggered capture
Generalise the wheel monitor's fault snapshot. Recording starts when a condition is met (for
example, the boost error goes over a limit, an RPM range is entered, or a code appears) and
keeps a few seconds from before the trigger. This catches intermittent faults on a drive without
recording the whole drive.

### 2.5 Adapter pairing through Companion Device Manager
Associate the Veepeak with the app through Android's companion device pairing:

- a system picker for the adapter, with no location permission;
- the app is woken when the adapter comes in range, and may start its foreground service from
  the background.

That allows "start logging when I get in the car" without opening the app. Android 16 changed
these APIs, so build against the current ones.

### 2.6 Online VIN decode and recall check (optional, needs Internet)
NHTSA's free vPIC service decodes a VIN (model, engine, trim, plant). Its recall data can then be
looked up by make, model and year. This suits the pre-purchase workflow. The app has no
Internet permission today; adding it is a privacy decision. Make it an explicit button that
sends only the VIN, and never automatic.

### 2.7 Smaller items
- **Freeze-frame for every stored code**, not only frame 0, where the ECU keeps more than one.
- **A test for each fixture:** replay the recorded drives through the demo adapter in CI, so a
  parser change that breaks real-car data fails the build.
- **Screenshot tests kept in the repo** (Robolectric is already set up temporarily for checks):
  catches layout regressions on small phones.

**Status (2026-12-21):** everything in section 2 is built and in the app (see the changelog in
`android/README.md`), and a bug found on the way was fixed: each live read used to re-send the whole
adapter init. The speed gains still need measuring on the car with the Link speed test.

## 3. Suggested order

1. 2.1 faster live data: offline, a measurable win, and it helps everything else.
2. 2.2 complete Mode 06 and Mode 09: offline, and it makes the pre-purchase check stronger.
3. A car session for Phase 6, then 2.3 custom PIDs on top of it.
4. 2.4 triggered capture, 2.5 companion pairing.
5. Wi-Fi and STN adapters; the other three cars, as you have access to them.
6. Phases 7–10 once you have the Y-splitter and a scan-tool session.

## Sources

- ELM327 manual, expected-response digit: [libble.eu, p. 32](https://libble.eu/elm-327/online-manual-727154/?page=0032)
- Car Scanner, optimising connection speed (ATST, request optimisation): [carscanner.info](https://carscanner.info/?p=169)
- AndrOBD, update time vs number of items: [GitHub wiki](https://github.com/fr3ts0n/AndrOBD/wiki/Data-item-update-time)
- Multi-DID UDS reads vs Mode 01 polling: [RaceChrono forum](https://racechrono.com/forum/discussion/comment/12203/)
- Android BLE connection priority: [BluetoothGatt reference](https://developer.android.com/reference/android/bluetooth/BluetoothGatt);
  connection interval changed by the phone: [Nordic DevZone](https://devzone.nordicsemi.com/f/nordic-q-a/110350/android-ble)
- Mode 06 structure and examples: [MOTOR, generic data stream](https://www.motor.com/wp-content/uploads/DoingItAllWithGenericDatastream-July2014.pdf),
  [Brake & Front End](https://www.brakeandfrontend.com/?p=39044), [OBD-II PIDs](https://www.wikipedia.org/wiki/OBD-II_PIDs)
- Custom PIDs in other apps: [Car Scanner](https://apps.apple.com/app/id1259933623), [OBD Fusion](https://apps.apple.com/PH/app/id650684932)
- Companion device pairing: [Android developers](https://developer.android.com/develop/connectivity/bluetooth/companion-device-pairing),
  [Android 16 changes](https://developer.android.com/about/versions/16/behavior-changes-16)
- NHTSA vPIC VIN decoding: [vPIC API](https://vpic.nhtsa.dot.gov/api/)
- Genesis Coupe 2.0T logging targets (wastegate duty, MAP, IAT, knock): [JD Customs](https://jdcustomsusa.com/collections/hyundai-genesis-coupe-bk1-forced-induction)
