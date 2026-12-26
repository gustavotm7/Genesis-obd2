<img src="../docs/logo.png" width="72" alt="OBD Bench logo">

# OBD Bench — Android app

Native Android app (Kotlin, Jetpack Compose) for ELM327-type adapters (tested with a Veepeak
OBDCheck BLE, an ELM327 v1.5 clone). The plan for the first public version is in
[`docs/mvp_plan.md`](../docs/mvp_plan.md).
The web wheel tool at the repository root (`index.html`) is separate and unchanged.

## How it works

Built for people who know cars: dense screens, raw data visible, few taps. The taps for the everyday jobs are
a test (`TapBudgetTest`), so a new feature cannot make them longer. Counted from the car page, connected:

| Job | Taps |
|---|---|
| See every code in the car | **0**: the app connects to the last adapter when it starts, and scans by itself |
| Read only some ECUs | 1 for each, then **Scan**; or hold one to read it at once |
| Clear all codes | 2 (Clear, and one question) |
| Clear one ECU | 2 (the small Clear beside it, and one question) |
| Codes before and after a repair | 3 (Clear, yes, Scan all) |
| Report as PDF | 2 |
| Battery and charging | 3 |
| Misfire test, from the code | 2 |
| Fuel trims | 2 |
| Catalyst and oxygen sensors | 2 |
| The ECU's own test results | 2 |
| Live data | 1, in large numbers 2 |
| Report a problem | 2 (connection chip → Report a problem) |

**Tabs**
- **Car:** check-engine light, readiness, VIN; one tile for each ECU with its number of codes, a tick, or a "?"
  when it could not be read; below them the codes, grouped by ECU, with the test that fits the code beside it. The
  bar at the bottom scans, clears and opens the report.
  - **Choosing ECUs:** tap one or more tiles, also before anything was scanned or while a scan runs. The page,
    Scan and Clear are then only about these. On a car that was never searched the app offers the usual ones and
    goes straight to where the car's maker puts them.
  - **Tap a code** for its status bits, freeze frame, part number and a web search.
  - **Car details:** protocol, adapter, readiness monitors, every ECU with part number, which ones the automatic
    scan reads, search of the whole car, recalls, own code descriptions.
- **Live:** the values you choose (saved per vehicle), presets (Essentials, Fuel, Turbo), calculated boost, power
  and torque ≈. As a list with min … max and up to 4 traces on one 60 s chart, each on its own scale like scope
  channels; or in **large numbers** that fill the screen, for reading at a glance. Every value is logged.
- **Tools:** guided tests and instruments in a grid, sorted by the part of the car they are about.
- **Logs:** session CSVs: view, share, delete (with Undo); analyse and replay on cars with a wheel mapping.
- **Connection** (the chip at the top right): adapters, demo and recorded drives, the two switches (connect when
  the app starts, scan when connected), the units (metric, US, UK), and the vehicle, for a car that does not report its VIN.

The demo adapter has faults to work with: engine P0301 (stored, check-engine light on, freeze frame) and P0171
(pending), ESC C1513, plus the RL wheel fault at 105 km/h in the lap. Clearing removes them like on a car. Its
engine values follow the lap, so live graphs move; in a guided test it does what the test asks for.

## Getting the APK on your phone

Every push that changes `android/` runs **Actions → Android APK**, which runs the unit tests and
builds a debug APK.

- **From `main`:** open the repository's **Releases → "Android debug build (latest)"** and tap
  `OBDBench-debug.apk`. This is the easiest route on a phone.
- **From any branch (or `main`):** **Actions → latest "Android APK" run → Artifacts →
  `OBDBench-debug-<n>`**. Artifacts download as a `.zip` (you need to be signed in to GitHub);
  open it in Files and tap the `.apk` inside.

The APK is signed with the debug key in `keystore/debug.keystore` (debug only, password
`android`), so each new build installs over the previous one. The version code is the Actions run
number.

The first install asks you to allow installs from your browser or Files app.

## Release build

Besides the debug APK, CI can make a **release build**: optimised with R8 (about 3 MB instead of
about 20 MB, faster to start) and signed with your own release key. That is the build to give to
other people, and its bundle (`OBDBench.aab`) is what the Play Store takes.

- It appears on the [android-release](../../../releases/tag/android-release) release after each
  push to main, once the key is set up. Without the key, CI skips it and says so.
- It **cannot be installed over the debug build** (different signing key): uninstall the debug app
  first. Settings and logs of the debug app are not carried over.
- **Keep the key safe.** Every future update must be signed with the same key; if it is lost, the
  app can only be published again under a new name.

**Setting up the key (once):** create a keystore, then add four repository secrets (GitHub →
repository → Settings → Secrets and variables → Actions → New repository secret):

| Secret | Value |
|---|---|
| `RELEASE_KEYSTORE_B64` | the keystore file, base64-encoded (`base64 -w0 release.keystore`) |
| `RELEASE_STORE_PASSWORD` | the keystore password |
| `RELEASE_KEY_ALIAS` | the key alias (e.g. `obdbench`) |
| `RELEASE_KEY_PASSWORD` | the key password |

On a computer with Java: `keytool -genkeypair -keystore release.keystore -alias obdbench -keyalg RSA
-keysize 4096 -validity 10000`. Store the file and the passwords in a password manager as well.

## The tour: the release build on a real Android

R8 shrinks and renames the release build, and no unit test sees the result. So every push also starts Android 8 (the oldest
the app supports) and Android 14 in an emulator on GitHub, installs the release build and taps through it with
[`scripts/tour.py`](scripts/tour.py): first start, scan, codes, report and PDF, live values, every tool, the wheel monitor
with the screen off, logs, units, rotation, and a restart after Android has ended the app. The first crash stops it. At
the end it crashes the app on purpose, to prove that a crash is noticed and that the app offers to report it. The signed
release is only published after both tours. Bluetooth, camera and GPS are not part of it.

It works on a phone, too, with USB debugging on. **It deletes the app's data there**:

```bash
python3 scripts/tour.py app.apk shots
```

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
  can/        CanMonitor (ATMA windows, one-ID filter, stop with one character),
              CanExplorer (discovery bursts, A/B capture), ByteDiff (ranking), ScaleHint
  wheels/     PulseSpeedCalculator, FaultDetector (onset / latched / stall / deviation),
              DriveReport, WheelMonitor, LogAnalysis
  diag/       IsoTp (ELM multi-frame), Dtc (KWP/UDS decoding), ModuleClient (any module, KWP/UDS),
              ModuleScanner (chosen, known or all modules), ModuleStore, DtcDescriptions, EcuKind (what an
              ECU looks after, and where makers put it), Ecu (one ECU with its codes from every service),
              ClearedCodes (what came back after clearing)
  control/    One controller per area: what the buttons do and what the screens show. Lives as long
              as the app process. AppControllers creates them and resets them on a new connection;
              Poller makes sure only one loop reads the car
  workflows/  Guided tests (they move on when the car shows that a step is done) and their analysis;
              DemoPerson does the person's part on the demo car
  report/     Inspection (what the data means), the report as text and PDF
  support/    Crash record, problem report, removal of private data, CarRecord (a car's replies as a file)
  procedures/ Recorder and player for active procedures; simulated car only, not in the release build
  track/      Tracks, lap timer
  safety/     CommandGuard (allow / confirm / block)
  log/        SessionLogger (CSV created at app start), LogReader (app and web-tool CSVs)
  vehicles/   VehicleProfile, GenesisBK2 (4B1 mapping, 92/94 pulses per rev, 7D1/7D9),
              SignalMapping (signals saved from the CAN explorer)
  service/    WheelService (foreground service, screen-off monitoring)
  gps/        GpsSpeed (calibration)
  bt/         BLE scanner, paired devices, permissions
  obd/        Pids (SAE J1979 decoders), Readiness, ObdService (live, codes, freeze frame, VIN),
              LiveReader (any mix of values in one read), CustomPid (formulas, trust), Obdb (import)
  ui/         The screens (Compose). MainViewModel only hands them the controllers. Symbols: one line drawing
              for each ECU and tool; Tools: the grid's entries, and which one fits a code
```

## Changelog

### The release build runs on a real Android

Nothing in the app has changed here.

- **[The tour](#the-tour-the-release-build-on-a-real-android):** the release build, which nobody had run before, is started
  on Android 8 and 14 on every push and tapped through with the demo cars.
- **The signed release is published only after the tests and both tours.**

### Other adapters

Cheap adapters differ: some lack commands and answer "?", some print their replies in another way. Simulated now
(`OtherAdapterTest`): seven ways to print, and adapters without `ATDPN`, `ATCRA`, `ATAT` / `ATST` or long replies.

- **Without `ATDPN`** the app said "the car does not answer", although it had. Now it finds the protocol by trying the few
  that fit the look of the reply.
- **Without `ATCRA`** ABS, airbag and the others were missing, as if the car had none. Now the page and the report say that
  this adapter cannot reach them. Cars with 29-bit addresses, such as many Hondas, are read all the same.
- **The report on an old car** (K-line) or with such an adapter no longer says "No codes" with a green tick. It says that
  only the engine was read.

### No false conclusions with bad adapters either

The bad adapter again, now for what the app concludes: wheel faults, guided tests, the report.

- **Wheel speeds: no false sensor fault from a damaged line.** With a bad link, 77 of 192 replays of the two recorded drives
  showed wheel faults or stalls that never were, also the clean city drive. Byte 8 of the car's wheel message turned out to be the sum of the others, so a damaged frame is
  recognised and left out. The recorded drives keep exactly their three real faults, however much is lost.
- **The deviation alarm** (rear left against rear right) needs half a second, not one jump.
- **Top speed in the drive report** was up to 8 % too high, because frames arrive unevenly. It is measured over 2 seconds now.
- **Reading can never clear codes.** "0140" asks which values the car has. If the adapter loses the 1, "040" is left, and
  that means "clear the codes". Every command that is one lost character away from it is typed first, and started only when
  the adapter's echo is right.
- **Lists are whole, or the app says so:** misfire counts, the ECU's own tests, supported values, and what the report knows
  about the last code clear.
- **Catalyst / O2 on slow cars:** "the sensor does not react" needs enough readings per second. A short throttle press can fall
  between two readings, and a good sensor was blamed.
- **Turbo pull:** "no sudden timing drops" only if the timing was read often enough, "lean under boost" only from two readings
  in a row.
- **Battery test:** an adapter that restarts several times while cranking no longer counts as a lost connection.

### Nothing false with bad adapters

Cheap adapters lose characters and whole lines, print errors, answer late or start again. A simulated one that does all
of this, far more often than a real one, found 93 false statements in the app: ABS without codes although it had one, ECUs
missing without a word, a pending code left out, values said to be not supported. Now there are none, in about 8,000
faults on four simulated cars (`BadAdapterTest`).

- **Each reply must be whole.** On CAN every line now says who sent it and how long it is, for all ECUs and not only the
  engine. A damaged reply is asked for again; if it stays damaged, the page says "could not be read" and why.
- **Pending and permanent codes** that could not be read are said, too. A gearbox that answered before and now says
  nothing is shown as not read.
- **K-line cars:** a garbled reply no longer counts as "no codes". The number of codes that the car reports has to fit the
  list. The VIN is read on K-line cars that have it.
- **An adapter that started again** (cranking, loose plug) is noticed and set up again. Before, the app could take the
  engine's answer for the ABS's.
- **A hung adapter** is noticed after two unanswered commands, and the app says to unplug it.
- **ABS, airbag and the other usual ECUs are asked twice** in the first search, in case one was asleep.

### The app knows which car it is

- **The vehicle profile follows the VIN**, at once and without a restart. The Genesis has its wheel, ABS and turbo tools
  as soon as it is connected, another car does not. Live values, own PIDs and calibration are those of the car. The last
  car is remembered, so its logs can be analysed without it.
- **Choosing by hand** (Connection → Vehicle) is only for a car that does not report its VIN. The VIN decides otherwise.
- **Connecting works on every protocol**, whatever is chosen: first the one of the last car, then all of them.
- **A car with the ignition off** is recognised with one search instead of one for each question, and the page says what
  to do while the search still runs.
- **Session logs** carry the name of the car that was connected. Another car in the same session gets its own file.

### Ready for other people's phones, cars and adapters

- **Units:** metric, US (mph, °F, psi, hp) or UK (mph, °C, psi, hp), in everything a person reads, the PDF too.
  Connection → Units. A new install takes those of the phone's country; an existing one stays metric. Calculations and
  the numbers in the CSV log are always metric; texts in the log are as they were shown.
- **Classic Bluetooth adapters** are found without pairing them in Android's settings first. Tapping one makes Android
  ask for its PIN.
- **Android 8 to 17:** the screens, the search for adapters and the Bluetooth code are tested on simulated phones with
  Android 8, 11, 13, 16 and 17; Android 8 and 17 in every build. Not tried on a real old phone.
- [Tester guide](../docs/tester_guide.md), with an invitation to forward in [the plan](../docs/mvp_plan.md).

### Instruments that start by themselves, a test for catalyst and oxygen sensors

Tested on simulated cars only so far.

- **Catalyst / O2** (Tools, and beside codes such as P0420, P0131, P0141): the ECU's own results first, then the
  sensors at 2,500 rpm, then three quick throttle presses. It moves on by itself. A dead rear sensor looks as calm as
  one behind a good catalyst; the throttle presses tell them apart. Works with narrow-band and wide-band front
  sensors and with two banks.
  - **Where the limits come from:** the rear signal against the front one, with 75 % as a typical limit (Ford, [OBD operation
    summary 2020–2023](https://www.fordservicecontent.com/Ford_Content/catalog/motorcraft/OBD-Operations-Summary-Gasoline-2020-2023.pdf));
    a front sensor changes 8 times in 10 seconds at 2,500 rpm ([Toyota manual](https://manuals.autorepairshq.com/Toyota/2004/Corolla%20L4-1.8L%20%281ZZ-FE%29/Repair%20and%20Diagnosis/Powertrain%20Management/Computers%20and%20Control%20Systems/Oxygen%20Sensor/Testing%20and%20Inspection));
    a rear sensor moves by more than 0.2 V in three throttle presses ([Saab / GM](https://saabwisonline.com/9-5-9650/2010/2-engine/engine-management-and-fuel-system-v6/fault-diagnosis-diagnostic-trouble-codes/dtc-p0133-p013a-or-p013e-without-lf1)).
    They were read in search results, not on the pages themselves, and a car can have its own. Behind a wide-band
    sensor the app counts the changes of the rear sensor instead; that limit is an estimate.
- **Gauges is now part of Live:** the **Large** button shows the chosen values as large numbers that share the whole
  screen. Torque ≈ can be chosen too. Values this car does not have are no longer offered, power and torque only
  with an air flow sensor or a known engine size.
- **Wheel speeds, Monitor tests and Adapter check start when they are opened.** Wheel speeds end when you leave their
  page. A drive that is being recorded (half a kilometre, or a fault) goes on, and its result is not overwritten.
- **Self-tests that have not run since a code clear** are shown as "not run". Before, they counted as passed, in the
  report too.
- **A phone on its side:** the tabs stand at the side, and the graph beside the values.

### One car page, a grid of tools, tests that move on by themselves

Why and what: [docs/simplify_findings.md](../docs/simplify_findings.md). Tested on simulated cars only so far.

- **Car** replaces Overview and Codes. Every ECU has a tile with its own symbol; its codes from OBD-II, KWP2000 and
  UDS are listed once.
- **Choose what to read:** tap ECUs and scan only those, whether or not the car was ever scanned. Hold a tile to read
  it at once. A running scan makes way.
- **Clear one ECU** with the small button beside it, the chosen ones, or all. One question; the codes and the freeze
  frame go into the log first. When only the engine is chosen, the gearbox keeps its codes. Clearing does not wait
  for a running scan, which goes on afterwards. Permanent codes are not offered for clearing.
- **What came back:** after clearing, every scan is compared with what was there before, also days later. An ECU that
  was not read again is named, never counted as repaired. This replaces the after-repair check.
- **One report** replaces the health report and the pre-purchase check. It uses the scan that was just made and reads
  only what is missing.
- **Tools** is a grid, sorted by the part of the car. Explanations are behind "?". A code shows the test that fits it.
- **Guided tests** start at once and move on when engine speed, voltage or pedal show that a step is done. There is a
  button only where the car cannot tell, and Skip.
- **First connection:** Android's question comes at once and the search starts by itself. The VIN look-up asks only the
  first time. Deleting a log can be undone.
- **More reliable module reads:** the adapter waits a fixed time for each ECU instead of guessing from the last one, and
  asks a silent one again with a longer wait. The usual places are read first, so ABS and airbag codes do not wait
  for the whole search.
- **Fixed, adapter link:** a reply that arrived in the very moment its wait ended could vanish, and with it the prompt
  the app waits for ("Adapter did not stop monitoring"). Leaving the CAN explorer in the middle of a listening window
  left the adapter listening, and the next command got the wrong reply.

### Closing the gaps, first part

See [the plan](../docs/closing_gaps_plan.md). Tested on simulated cars only so far.

- **Tools → Adapter check, car record:** tests what the adapter can do, and writes everything the car
  answered in this session as a text file to share, without the last 6 characters of the VIN. **Connect →
  Open a car record** opens such a file as a simulated car. Files in `testdata/cars` are replayed by the
  tests; [docs/coverage.md](../docs/coverage.md) lists the cars.
- **Custom PIDs** also import [OBDb](https://github.com/OBDb) signal sets (the user picks the file; the data is
  CC BY-SA 4.0 and not bundled). The app asks the car first and offers only the values it answers.
- Every custom PID says how far it can be trusted: *confirmed on this car*, *on another car*, *reported by
  others* or *a guess*. Live data marks the ones not confirmed on the connected car.
- **Tools → Value finder:** reads a module's data blocks (services 21 and 22), compares two states of the
  car, suggests a scale from standard values, and saves a byte as a custom PID. It works only with the car
  standing still.
- **Procedures (debug build only):** listens to another scan tool on the same bus and saves what it did as a
  readable script. Playing works **on the demo car only**. The terminal still refuses those commands.
- The VIN in the docs, tests and demo is now a made-up one.

### First version for other people (MVP)

**Answers you can trust**
- A system that could not be read is never shown as "no codes": Overview, Codes, the pre-purchase
  verdict and the PDF say which ones did not answer. The same for readiness.
- Connecting to another car forgets everything read from the last one.
- UDS codes marked only "not tested yet" are not faults and are left out. "Response pending" is
  waited for. Hyundai code texts appear on Hyundai/Kia only.
- After clearing, the app says when codes come straight back.
- The pre-purchase check reads every known module, also ones you unticked for routine scans.
- Reports made with the demo or a replay say so.

**Fixed**
- Stop during a command no longer mixes up the replies after it. Cancel works while connecting.
- Custom PIDs with 29-bit headers; the CAN explorer on "Any OBD-II car".

**For new users**
- A start card until the first adapter is connected, with a demo car to try.
- "The car does not answer" with what to do, when the ignition is off.
- Pre-purchase check on the Overview; the Codes tile opens the codes; Tools grouped by purpose.
- **Report a problem** (connection chip): a text file to share, with the car's serial number,
  GPS positions and half the Bluetooth address left out. After a crash the app offers it at the next start.
- Delete one log or all earlier ones.

**Inside:** one controller per area instead of one large class, one live-data loop instead of
three, dead code removed.

### Release build, track mode (first steps)

- **Release build:** R8 shrinks the app to about **3 MB** (the debug APK is about 20 MB). CI signs
  it with your release key when the key is set up as repository secrets, and publishes
  `OBDBench.apk` and the Play Store bundle `OBDBench.aab` on the `android-release` release. See
  "Release build" above for setting up the key. Without it, the step is skipped.
- **Tools → Track (lap timer)**, steps T0–T1 of `docs/track_day_plan.md`:
  - **GPS logging:** every fix (position, speed, heading, accuracy, monotonic time) goes into the
    session CSV as `GPS` rows; the screen shows the real fix rate and accuracy.
  - **Tracks:** "Set start/finish here" and "Add sector line here" while driving across the line
    (the line is set at right angles to the GPS heading, 30 m wide). Saved on the phone.
  - **Lap timer:** crossings are timed where the path between two fixes meets the line, not at
    the next fix; only crossings in the driving direction count; a lap needs the minimum lap time
    and 200 m of driving, so car-park shuffling is ignored. Sector splits, best lap, theoretical
    best (best sectors), spread.
  - **Live laps** on the selected track, and **laps of any recorded log** (time a drive again
    later, or on a track defined afterwards).

### Pre-purchase report

- **Odometer step:** the pre-purchase check asks for the dash reading (km) and compares it with what
  the car itself reports:
  - the engine ECU's odometer (PID A6, cars from about 2019): a gap of more than 1 % or 50 km fails;
  - distance since the last code clear, and distance driven with the check-engine light on: more km
    than the dash shows is impossible, so the odometer was wound back or replaced;
  - engine starts counted against the distance (under 2 km per start over 1 000 starts is flagged,
    with the caveat that short trips do this too).
  Snapshot odometers inside module fault records are maker-specific, so they are not decoded.
- **One PDF report** (pre-purchase results → **PDF report**; Codes → **PDF**): A4, logo header,
  verdict with FAIL / CHECK / OK pills, vehicle (VINs from every module, odometers, OBD standard,
  battery, adapter), every code per system with its description, readiness, self-tests and ECU
  software (calibration ID, CVN), and recalls when the NHTSA lookup was done. A plain-text version
  is kept for messaging apps.
- **Codes in plain English:**
  - Failure types of module codes in words (e.g. B1601-13 · circuit open), for the common SAE
    J2012 types; others stay as hex.
  - **Import code descriptions (CSV)** on the Codes screen, per make: one `code,description` per
    line, e.g. from a service manual, so brand codes (P1xxx, B1xxx, C1xxx, U1xxx) get names.
- Fix: Mode 06 counters at 0 (misfires, limits 0–255) are no longer "close to a limit", and misfire
  monitors for cylinders the engine does not have are left out.
- The repository is now `gustavotm7/obd-bench`; docs and README links updated.

### Any OBD-II car, full module scan, compact branding

- **Any OBD-II car** is now the default profile for new installs (existing Genesis installs keep the
  Genesis profile). It finds the protocol on connect (CAN 11/29-bit, K-line, J1850), then keeps it.
  - Codes are read from **every OBD-II ECU** that answers, not only the engine: the transmission
    (7E9) and others show as their own systems, and the clear (mode 04) covers them all.
  - 29-bit CAN cars work (headers like `18 DA F1 10`).
  - New on Overview: make (from the VIN), odometer (PID A6, newer cars), OBD standard, fuel type,
    and the detected protocol.
  - When the VIN matches a car with its own profile (the Genesis, the S2000) the app offers it; a
    car-specific profile on a different car is flagged.
- **Module scan for any car:**
  - **Quick scan** (default): the address ranges the car's maker uses, picked from the VIN, including
    the pairs that do not reply on request + 8 (VW group + 0x6A, GM 24x → 64x). About 10–20 s.
  - **Find every module** (Codes → Modules on this car): listens to the bus for a few seconds so it
    never probes an ID in use, then probes every 11-bit pair 700–7F7 (and, on request or on a 29-bit
    car, every 29-bit 18DAxxF1 address). About a minute, once per car.
  - **Saved per VIN:** what was found is remembered, and later scans read only the ticked modules
    (no probing, a few seconds). Untick the ones you do not want.
  - Runs in the background in batches of 12 addresses: the rest of the app keeps working (adapter work
    waits its turn between batches); a hairline under the top bar shows progress on every tab; **Stop**
    ends it and puts the adapter back to normal.
  - Each module is identified and read in one adapter setup (was two), and named from its own
    system name (UDS F197) where it has one. Clear refusals from security gateways are explained.
  - K-line / J1850 cars: OBD-II codes only; their other modules use maker protocols the ELM327
    cannot reach.
- **Demo cars** (Connect, with "Any OBD-II car"): a VW-style 11-bit car (TCM on 7E9, modules on
  +0x6A) and a Honda-style 29-bit car.
- **Branding:** a small logo and "OBD BENCH" in the top bar, above the car name, in the same row as
  the connection chip (no extra height). The logo is also in the README and on the release page.

### Faster link, monitor tests, custom PIDs, triggered capture, Wi-Fi

- **Bug fix, live data speed:** every read used to re-send the whole adapter init (ATD and six more
  commands) because the service took its own commands for someone else's. Now the init only runs
  after something else has used the adapter. This alone should multiply the live-data rate.
- **Expected-response digit:** with one ECU answering, requests end in the number of replies to
  expect (`010C0D 1`), so the adapter returns without waiting out its timeout. It is first checked
  against a plain request (counting messages, then frames) and switches itself off if replies go
  missing. **Tools → Link speed** runs a speed test (plain, digit, shorter ATST timeouts) and keeps
  the fastest setting that never lost a value, per vehicle. The BLE link asks for high priority
  while live data, the dashboard, the wheel monitor or a capture runs. The dashboard shows updates/s.
- **Tools → Monitor tests:** every Mode 06 result with the ECU's own limits, PASS/FAIL and how close
  each is to its limit (catalyst, O2 sensors and heaters, EVAP, EGR, misfire); Mode 05 O2 tests on
  K-line cars; Mode 09 calibration ID, CVN (tuned-software check), ECU name and in-use monitor
  counts. The **pre-purchase check** now adds failing and near-limit tests, a reset of the monitor
  counters that does not match the code-clear distance, and the calibration ID.
- **All freeze frames:** frames 1, 2 … are read where the ECU keeps them, not only frame 0.
- **Tools → Custom PIDs:** read-only requests (services 01, 21, 22, 1A) to any module header, with
  a formula over the reply bytes (`(A*256+B)/4`, `signed(A)`, `{A:3}` …). Requests that write are
  refused by the command guard. Import Torque-style CSV lists. Custom PIDs appear in Live data and
  in captures.
- **Tools → Triggered capture:** pick a value, above/below a threshold, seconds before and after.
  It polls your Live data selection and saves `CAPTURE_<vehicle>_<time>.csv` around each event, then
  re-arms. Captures show in Logs and can be shared.
- **Online VIN decode and recalls** (Overview → Vehicle): an explicit button that sends the VIN to
  NHTSA (vPIC decode, then recalls by make/model/year), after a confirmation. The only feature that
  uses the Internet.
- **Wi-Fi adapters** (Connect → Wi-Fi adapter, default 192.168.0.10:35000): the socket is opened on
  the Wi-Fi network even though it has no Internet. **STN chips** (OBDLink) are detected and shown.
- **System pairing** (Connect → System pairing): pick the adapter in Android's companion-device
  dialog (no location permission). On Android 12+ the app is told when it comes in range and
  connects by itself (can be switched off).
- **Tests:** the recorded highway drive now also runs end to end through the demo adapter, session
  and live wheel monitor (3 RL onsets at about 103/119/104 km/h); every tool screen is opened in the
  real app on a 320 dp phone with Robolectric.

### OBD Bench: new name, icon, VIN copy

- The app is now **OBD Bench** (was Genesis OBD). The package id is unchanged, so the new build
  installs over the old one and keeps its settings. The APK is now `OBDBench-debug.apk`.
- **New icon:** the OBD-II connector with a live signal trace running through it, on a dark
  oscilloscope grid. Vector adaptive icon, with a one-colour layer for Android 13+ themed icons.
- **Copy the VIN:** the camera scanner's result has a **Copy** button next to Use VIN. On
  Overview, tap the **VIN (ECU)** or **VIN (plate)** row to copy it (marked COPY). Android 13+
  confirms the copy itself; older versions show a short toast.

### Workflows, second batch

- **Sensor sanity (key on, engine off):** cold-soaked temperature sensors must agree within 5 °C
  (with ambient as a third reference, the odd one out is named); MAP must equal barometric ±3 kPa;
  throttle at rest; MAF ≈ 0 g/s; readings at the end of a sensor's range flag a circuit fault.
  Refuses to judge with the engine running, and skips the temperature check on a warm engine.
- **Thermostat / warm-up (P0128):** records coolant from a cold start (to 88 °C or 25 min, or Finish):
  a plateau below 75 °C for 3 min → **thermostat stuck open**; time to 80 °C; overheating > 110 °C.
- **Turbo pull** (turbo cars only): one full-throttle pull, stops when you lift. Peak boost and rpm,
  90 % spool rpm, taper by redline, power ≈, **lean under boost (λ > 0.85) flagged as a problem**,
  sudden timing drops (≥ 4° within 0.6 s: likely knock retard), intake heat soak.
- **Emissions readiness drive:** lists incomplete monitors with generic drive-cycle hints and
  updates every 10 s while driving; finishes when all are complete or you stop.
- **After-repair check:** scans every system, offers to clear, waits for your test drive, rescans
  and reports what is gone, what came back, and what is new.
- **Wheel speed sensor (C1207)** (Genesis): checklist (wiring/connector, air gap 0.5–1.5 mm and
  bolt 6.9–10.8 N·m, tone ring and bearing), ABS codes with optional clear, then a highway drive
  with the wheel monitor showing RL, RR, RL/RR and km above 95 km/h; stops at the first fault onset.
  Result: reproduced at X km/h, or no fault in N km above 95 km/h (≥ 20 km to call it fixed).
- The runner gains "measure until a condition or Finish". Profiles gain `turbo`; workflows a car
  can't use are hidden.
- Tests (113): every new rule, plus sensor sanity, warm-up, turbo pull, readiness drive,
  after-repair and the wheel-sensor drive run end to end on demo cars.

### VIN scanner (camera)

- **Scan the VIN** with the camera: the plate through the windshield (text recognition) or the
  barcode on the door-jamb sticker (Code 39 / 128, Data Matrix, QR, PDF417), live, with torch.
- OCR fixes the usual confusions (a VIN never contains I, O or Q, so O/Q → 0 and I → 1) and finds
  VINs broken by spaces or over two lines. The **check digit** (position 9) is verified: a valid
  VIN is accepted after 2 identical frames (a barcode after 1); one without a valid check digit
  (some non-North-American cars) after 4, marked "compare with the plate".
- **Where:** Overview → Vehicle → **Scan VIN plate** (shown against the ECU's VIN: ✓ or ≠), and the
  **Scan** button in the pre-purchase check's VIN step.
- Recognition is on the phone, through Google Play services: the models download once (needs
  internet the first time), then work offline. This keeps the APK at ~19 MB instead of ~84 MB
  with the models bundled. The camera permission is asked for only when you tap Scan.
- Tests (102): check digit (incl. the X case), OCR normalisation, candidates from noisy text, and
  the frame stabiliser. The camera screen itself needs a real phone to test.

### Guided workflows (Tools → Workflows)

Each workflow is a short series of steps (instruction, timed measurement with live readouts,
result). The result is a list of findings marked **Problem / Check / OK / Note**, worst first,
shareable as text and logged as `REPORT` rows.

- **Pre-purchase check** (2 steps): optional VIN typed from the car; then every module, engine
  codes, readiness, VIN from the ECU and from each module, battery voltage, and the **"codes
  cleared recently" check**: distance (PID 31), warm-ups (30) and engine time (4E) since the last
  clear, and distance/time with the check-engine light on (21, 4D). Flags a VIN mismatch, codes,
  the check-engine light, recent clears with incomplete monitors (a classic sign of a hidden
  fault).
- **Battery and charging** (4 steps): resting voltage, cranking minimum (fast `ATRV` sampling while
  you crank), charging at idle, charging with headlights/blower/defrost on. Workshop thresholds
  (12.6 V full, > 10 V cranking, 13.5–14.8 V charging, < 0.5 V drop under load).
- **Fuel trims (lean / rich)** (3 steps): waits for a warm engine (≥ 80 °C, skippable), averages
  STFT + LTFT for 30 s at idle and 30 s at 2 500 rpm (only samples in 2 200–2 800 count), then:
  normal; lean at idle but better at 2 500 → **unmetered air** (smoke test, PCV, booster line,
  diverter valve, charge pipes); lean at both → **fuel delivery or MAF**; lean under load →
  **fuel supply**; rich → injector / pressure / purge / MAF / O2.
- **Misfire (coil swap)** (3 steps): Mode 06 per-cylinder misfire counters (current and 10-cycle
  average) plus P030x codes; if one cylinder stands out, swap its coil with a neighbour, the app
  clears the codes (mode 04, your tap) so the counters restart, then reads again: the misfire
  **followed the coil → replace the coil**; **stayed → plug, injector, compression**.
- Demo car: Mode 06 counters (cylinder 1 misfires, and stays there after a coil swap), and codes
  "cleared 42 km ago", so all four can be tried without a car.
- Tests (97): every analyser's rules, and the pre-purchase, misfire, battery and fuel-trim
  workflows run end to end on the faulted demo car.

### MVP — workflow-first redesign

- New navigation: **Overview · Codes · Live · Tools · Logs**, with the connection as a sheet
  from the top bar (adapter, battery voltage).
- **Auto-reconnect** at launch and **scan all systems on connect** (both switchable).
- **Codes:** one list for the whole car, clear per system or **Clear all** with automatic
  verification, detail sheet with status bits and freeze frame, health report.
- **Live:** configurable PID list with presets, short mnemonics (RPM, ECT, IAT, MAP, STFT B1 …),
  min/max, multi-trace chart, calculated boost and power; starts when the tab opens.
- **Generic code descriptions** (SAE J2012, ~140 common codes) and code-structure labels for the rest.
- Demo car with faults, and engine values that follow the lap.
- Tests (90): adds the full scan → inspect → clear → verify workflow on the faulted demo car,
  and the generic descriptions.

### Phase 5 — all-module scan (read-only)

From `docs/pro_features_plan.md`.

- **Diag → Modules → Scan all modules.** Sends *tester present* (`3E 00`, which changes nothing)
  to each likely Hyundai diagnostic address (`7A0`–`7A7`, `7B0`–`7B7`, `7C0`–`7C7`, `7D0`–`7D7`,
  `7E0`–`7E7`, `770`–`777`, replies on address + 8), with a ~200 ms reply timeout. Takes about
  15 s.
  - **Never sends to a normal broadcast ID:** the IDs confirmed on your bus (all below `0x600`)
    and any the CAN explorer has heard are skipped, as request or reply.
- **Each module that answers:** identification (KWP `1A 87/88/89/90`, else UDS
  `22 F1 87/89/90`: part number, software, VIN) and stored codes (KWP `18`, else UDS `19`),
  with status decoded.
  - Names: **confirmed** (7D1 ABS/ESC), **standard** (7E0 engine, 7E1 transmission), or
    **likely**, from the Hyundai part-number group (e.g. 58920 ABS/ESC, 95910 airbag, 940xx
    cluster).
  - **Read** again or **Clear** per module (confirm dialog; KWP `14 FF 00`, UDS `14 FF FF FF`
    fallback). Clearing the ESC also tells the wheel monitor, so a latched RL is credited to it.
- The scan also reads the engine's OBD codes, readiness and VIN.
- **Health report:** vehicle, VIN, adapter, a one-line summary, every module with its
  identification and codes, engine codes and readiness, and the last wheel-speed verdict. Share
  as text; also written to the CSV as `REPORT` rows.
- The ABS read/clear now uses the same module client as the scan.
- Demo adapter: modules at 7E0 (engine), 7D1 (ESC), 7D2 (airbag, KWP) and 7C6 (cluster, UDS
  only) to scan.
- Tests (88): candidate list and broadcast exclusion, naming, ASCII/hex identification, a full
  scan of the demo bus (KWP and UDS-only modules, UDS fallback for identification, codes and
  clear, adapter back to normal), and the health report with C1207.

**What to test in the car:** ignition on, engine off. Diag → Modules → Scan all modules.
- The scan should find at least the engine (7E0) and ABS/ESC (7D1), and probably more.
- Share the health report with me. The part numbers will let me confirm each module's name, and
  any module showing as "Unknown" tells us which addresses to look at next.

### Phase 4 — logs, dashboard, more vehicles

- **Log viewer:** View any session (this one or earlier) with filter chips per source (SYS, ELM,
  CAN, CALC, FAULT, ALARM, DIAG, REPORT, TERM …; CAN and CALC hidden by default as they are
  ~50/s). Each earlier session also has **Analyse**, **Replay** and **Share**; **Share all
  sessions** sends every CSV at once.
- **Genesis 2.0T dashboard** (Diag → Dashboard): **boost** (MAP − baro, bar, with peak),
  **power ≈ in CV** with torque (N·m) and peak, RPM, **timing** (with minimum, to spot
  retard), **IAT**, **lambda** (wide-band; amber when very rich, red when lean), throttle,
  coolant, MAP, speed. Polls a smaller PID set faster; the screen stays on.
  Power is estimated from air flow (MAF, else absolute load × displacement, else speed-density
  from MAP and IAT) at 30 % thermal efficiency, ignoring extra fuel when rich: for comparing runs,
  not a dyno figure. Logged as `power_estimate` rows.
- **Vehicles** (Connect → Vehicle → Change): Genesis Coupe 2.0T (BK2); **S2000 (AP1)** on
  K-line ISO 9141-2 (`ATSP3`, headers off, one PID per request, codes over several lines);
  **Civic Si (FA5)** and **BMW 330i (E46)**, engine data only, with automatic protocol
  detection until their protocols are confirmed. Changing vehicle starts a new session CSV named
  after it (the app restarts). Vehicles without a wheel or ABS mapping say so instead of failing;
  calibration and CAN mappings are saved per vehicle.
- **K-line:** the ELM's `BUS INIT: ...OK` notice is no longer taken for an error.
- **CAN explorer:** the ID list folds away once captures exist, so the ranking is near the top.
- Tests (83): BUS INIT handling, the power estimate (MAF, rich/lean, speed-density), profiles,
  the S2000 over K-line on the demo adapter (protocol 3, live data, codes, no wheel/ABS
  mapping), and K-line multi-line codes.

**Not done yet:** Wi-Fi adapters (TCP 35000) and the FA5/E46 protocol confirmation, which needs
the cars.

### Phase 3 — CAN explorer

- **Tools tab** now holds the Terminal and the **CAN explorer**.
- **Find IDs:** 25 short unfiltered ATMA bursts (each ends at BUFFER FULL on this clone), pooled
  into a list of IDs with how often each was heard and its last data. The adapter is
  re-initialised afterwards so the filter is clear.
- **Capture A / B:** each ticked ID gets a 1 s filtered window. Capture A in one state (parked,
  wheel straight) and B in another (rolling, wheel turned).
- **Ranking:** every byte and 16-bit pair of every ID, scored by how differently it behaved in A
  and B (mean shift, change rate, number of distinct values). Alive counters and checksums, which
  change in both, are recognised and pushed down.
- **Mapping:** tap a ranked row to save it as a signal (name, first byte, 8/16-bit, endianness,
  signed, scale, offset, metric unit) on the vehicle profile; **Watch live** decodes it from a
  filtered monitor. Mappings are saved per vehicle.
- The demo bus has signals to practise on: 1F1 bytes 2–3 = speed × 100, 2B0 bytes 1–2 = steering
  angle × 10 (signed, little-endian), 316 bytes 3–4 = rpm × 4, and an alive counter in byte 8.
- Tests (78): counter detection, ranking (signal above counters), mapping decode and storage, and
  discovery plus A/B capture on the demo bus.

### Phase 2 — engine OBD-II and ABS module

- **Diag tab** (new): engine live data, codes and readiness, freeze frame, VIN, and the ABS card.
- **Live data:** RPM, speed, **boost (MAP − baro, in bar)**, MAP, coolant, intake air, timing,
  throttle, load, short/long fuel trims, lambda (wide-band O2 and commanded), module voltage, oil
  temperature: only the PIDs the ECU says it supports (01 00/20/40 bitmaps). Up to six PIDs per
  request when the ECU accepts it, otherwise one at a time. Every value is logged as a `CALC` row.
- **Codes:** stored (03), pending (07), permanent (0A); **clear with mode 04** after a confirm
  dialog. **Readiness (01 01):** check-engine light, code count, each monitor complete or not.
- **Freeze frame (02):** the code that stored it and its values. **VIN (09 02)** with maker and
  model year.
- **ABS/ESC module** (from Phase 1): KWP read/clear with UDS fallback, status byte, C1207 vs C1206.
- Engine requests restore the normal adapter state (init sequence) when anything else changed it,
  so they also work while the wheel monitor runs, between its windows.
- Tests (74): PID formulas, supported bitmaps, multi-PID replies, readiness bits, code parsing,
  VIN helpers, the whole engine flow on the demo ECU, and VIN while the wheel monitor runs.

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
- **Tests (66):** counter unwrap, 36 km/h → 36.0 with 94 pulses/rev, teeth-only doubling the speed,
  wraps and gaps, every fault case (latch = one onset, resume after clear, three highway faults with
  RL/RR 0.999 between, stall vs fault, stops), report ratios, ISO-TP, DTC decoding (`52 07` →
  C1207), ABS read/clear against the demo module, CSV reading, and a recorded latch replayed through
  the emulated adapter into the live monitor, and the acceptance tests on the real fixtures.
- **Acceptance on the real logs (`testdata/`, recorded on the car):** highway → **3 RL fault
  onsets at 102 / 118 / 104 km/h**, RL/RR 1.00 just before each, 30 s latched, no stalls or
  deviations, RL/RR 0.9998 on straights; city → **0 faults**, RL/RR 0.9997. Details and the
  comparison with `analyze_4b1.py` are in `testdata/APP_RESULTS.md`.
- **Found in the fixtures:** when the ESC module latches a fault it sets the counter to **FF** in
  the same frame (a fake jump of +196 pulses), then holds it. A delta impossible next to the other
  three wheels is now a counter glitch worth 0 pulses.
- The highway and city logs are bundled in the app: **Connect → "Highway: 3 RL faults"** or
  **"City: no faults"** replays them through the demo adapter (gaps between the joined segments
  shortened to 2 s).

## What to test (Phase 1)

Without the car:
1. **Connect → Without a car → Demo car**, then **Tools → Wheel speeds**. Watch one 2-minute lap: the left turn
   (RL/FL drop 4 %), the crawl, two RL stalls at ~94 s, and at ~100 s an **RL fault at 105 km/h**:
   red banner, RL tile LATCHED, a notification.
2. In the banner: **Read codes** (C1207, status E8, "range/performance"), then **Clear codes** →
   confirm. RL should move again within seconds ("resumed after code clear").
3. **Stop → Report:** 1 RL fault at 105 km/h, 2 stalls, RL/RR ≈ 0.999 on straights.
4. **Connect → Without a car → "Highway: 3 RL faults"**, then **Tools → Wheel speeds**: three onsets at
   ~102 / 118 / 104 km/h, each followed by LATCHED and a resume (the replay's own code clears).
   **"City: no faults"** should stay clean.
5. **Log → Analyse a log file** / **Connect → Replay a log file:** any CSV from this app or the web
   tool.
6. With the monitor running, turn the screen off for a minute: the notification keeps updating.

In the car (when you can):
1. Connect, open Wheel speeds, drive. Speeds should be close to the speedometer (slightly under it, as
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
