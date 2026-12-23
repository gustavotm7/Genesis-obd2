# Track day mode: research and feasibility plan

*Written 2026-12-21. Status: proposal. Nothing here is built yet.*

This plan looks at track-day lap timers and data loggers, what the Veepeak can really feed them,
and how OBD Bench could add a track mode. "OBD Harry" in the request is taken to mean
**Harry's LapTimer**, which reads OBD-II.

**Assumptions** (not confirmed, change them if they are wrong):
- The first car on track is the Genesis Coupe 2.0T (BK2), manual, rear-wheel drive.
- The phone is an ordinary recent Android phone with 1 Hz GPS, mounted in a dash or windscreen
  holder.
- The goal is track days and HPDE, not wheel-to-wheel racing with official timing.
- Spending of roughly $200–300 on extra hardware is acceptable if it clearly helps, but the plan
  must also work with only the phone and the Veepeak.

## Contents

1. Summary
2. Existing apps and devices
3. Technical constraints (GPS, the Veepeak, sensor fusion)
4. Useful statistics and features
5. Recommendation: where to build it
6. Hardware tiers
7. Phased roadmap with acceptance criteria
8. Risks
9. What to reuse from this repository
10. Sources

---

## 1. Summary

- **Buy before you build.** RaceChrono Pro (about $20–30) or Harry's LapTimer already do lap timing,
  predictive delta, video and OBD on Android. Both list the Veepeak OBDCheck BLE as supported. For
  the next track day, use one of them with the phone's GPS.
- **What OBD Bench can do that they cannot:** read the Genesis's **4B1 wheel pulse counters at
  about 47 frames/s** through the cheap ELM327 clone (ATMA with one ID filter). The common apps
  only poll Mode 01 PIDs on an ELM327, and read raw CAN only with an OBDLink or a DIY reader.
  Wheel speeds at 47 Hz give smooth speed traces, wheel lockup and wheelspin, and better
  interpolation of the start/finish crossing between 1 Hz GPS fixes. The app also already has
  the boost, timing, heat-soak and fault analysis for this car.
- **Recommended approach:** a **Track mode inside OBD Bench**, in its own `track/` package with no
  UI dependencies, reusing the transports, `ElmSession`, `CanMonitor`, the wheel calculator, the
  session CSV and the demo/replay transports. Not a separate app. One app must own the BLE
  adapter, and splitting would mean two apps fighting for it.
- **Be honest about the Veepeak.** It is a single serial pipe. It can either stream one CAN ID
  (about 47 frames/s) **or** poll Mode 01 PIDs (probably 5–12 requests/s, not yet measured on the
  car), not both at once. Engine data on track will be slow unless the engine values are found in
  the broadcast frames, or a better adapter is used.
- **Phone GPS is the weak link for lap times.** About 1 Hz on most phones. Expect lap times within
  roughly ±0.1–0.3 s per lap. A 25 Hz RaceBox Mini (about $200–300) fixes most of this.

## 2. Existing apps and devices

### 2.1 Comparison table

Prices are from store and retailer pages seen in December 2026 and vary by region. "Phone GPS"
means the phone's own receiver, which is about 1 Hz on most phones.

| Product | Platforms | Price | GPS | OBD / CAN | Video overlay | Predictive / delta | Track DB | Export |
|---|---|---|---|---|---|---|---|---|
| **Harry's LapTimer** (Rookie / Petrolhead / Grand Prix) | iOS, Android | about $9 / $17–20 / $23–28 ([products](http://www.gps-laptimer.de/products), [Play](https://play.google.com/store/apps/details?id=com.harrys.laptimerpro&hl=en_US)) | Phone, or external 10 Hz+; >20 Hz needs Grand Prix | OBD-II over Bluetooth, Veepeak BLE listed ([products](http://www.gps-laptimer.de/products)); "engine data" and pro sensors in Grand Prix | Yes, on-device, Petrolhead and up | Yes | 1000+ tracks | CSV, VBO ([RaceRender](https://racerender.com/RR3/docs/HowTo-DataInput.html), [forum](https://www.corvetteforum.com/forums/autocrossing-and-roadracing/3974870-harry-s-laptimer-cool-new-feature.html)) |
| **RaceChrono Pro** | Android, iOS | about $20–30 ([App Store](https://apps.apple.com/us/app/racechrono-pro/id1129429340)) | Phone, RaceBox, VBOX, Garmin GLO, Qstarz, Dual and more | OBD-II readers incl. Veepeak, Vgate, OBDLink; **raw CAN** with OBDLink LX/MX/MX+ or DIY ESP32 readers ([CAN FAQ](https://racechrono.com/article/faq/how-do-i-log-can-bus-messages)) | Yes, synced video | Yes, delta vs reference | 2600+ tracks | CSV, VBO, NMEA, ODS ([App Store](https://apps.apple.com/us/app/racechrono-pro/id1129429340)) |
| **TrackAddict Pro** (HP Tuners) | iOS, Android | free base; Pro about $10–15 ([App Store](https://apps.apple.com/us/app/trackaddict-pro/id490135959)) | Phone or external | OBD-II, OBDLink LX recommended on Android; **classic Bluetooth only on Android, not BLE**; up to 20 Hz ([docs](https://support.hptuners.com/support/solutions/articles/153000175762-trackaddict-documentation), [interop](https://www.racerender.com/TrackAddict/docs/Interop.html)) | Yes, live overlay; RaceRender for more | Yes (circuit mode) | Yes | CSV, VBO, NMEA, GPX, TCX, FIT ([HP Tuners](https://www.hptuners.com/?p=1078390)) |
| **Track Attack!** | iOS | free, Pro subscription ([App Store](https://apps.apple.com/app/id1557802135)) | Phone or external | OBD BLE adapters (OBDLink CX, Vgate iCar Pro …): RPM, throttle, wheel speed, temperatures | — | Yes | Yes, with maps | — |
| **APEX Pro** | iOS (+ own hardware) | hardware plus subscription ([App Store](https://apps.apple.com/us/app/id1622912479)) | Own GPS/IMU unit, or phone | OBD-II with its OBD hardware | — | Coaching lights | Yes | — |
| **AiM Solo 2 DL** | Standalone, Race Studio 3 on PC | about $900 / £630 + VAT ([BimmerWorld](https://www.bimmerworld.com/Gauges-Data-Acquisition/AiM-SOLO2-DL-GPS-Lap-Timer-and-Data-Logger.html), [AiM shop](https://www.aimshop.com/products/aim-solo-2-dl-lap-timer-gps-ecu-racing-dash-logger)) | **25 Hz** multi-GNSS, 100 Hz 6-axis IMU ([AiM](https://www.aim-sportline.com/en/products/solo2-solo2dl/)) | **Wired CAN, K-line or RS232** to the ECU, 1000+ ECU protocols; early OBD-II ECUs too slow | With AiM SmartyCam | Yes, on its display | Yes, in Race Studio | Race Studio formats, CSV |
| **VBOX Sport** (Racelogic) | Standalone + Circuit Tools (Windows, macOS, iOS) | used about $400–650; **discontinued** ([VBOX](https://vboxmotorsport.co.uk/en/vbox-sport)) | 20 Hz | none on the Sport | Circuit Tools syncs video | In Circuit Tools | Yes | VBO ([formats](https://en.racelogic.support/Knowledge_Base/File_Formats)) |
| **VBOX LapTimer** | Standalone | see [VBOX](https://vboxmotorsport.co.uk/en/vbox-laptimer) | 10–20 Hz class | — | Circuit Tools | Yes, on its screen | Yes | VBO |
| **RaceBox Mini / Mini S / Pro** | BLE to iOS/Android apps; Mini S logs on its own | Mini S about $220–300 ([RaceBox](https://racebox.pro/products/sku/RB08), [Mini](https://www.racebox.pro/mini)) | **25 Hz**, claims 10 cm | Pro: logs BLE OBD adapters ([features](https://racebox.pro/features)) | via apps | In its app and others | 2000+ tracks, 4 splits | Works with Harry's, RaceChrono, TrackAddict |
| **Garmin Catalyst 2** | Standalone + app | about $1,200 ([BimmerWorld](https://www.bimmerworld.com/Gauges-Data-Acquisition/Garmin-Catalyst-2-Driving-Performance-Optimizer-Camera.html)) | 25 Hz multi-GNSS, IMU, camera ([Garmin](https://www.garmin.com/en-AU/blog/optimise-time-on-the-track-with-the-cutting-edge-garmin-catalyst-2/)) | **No OBD** | Yes, built-in camera | Audio coaching, "True Optimal Lap" video | Yes | Saved videos need a Vault plan |
| **Dragy** (+ Dragy Lap) | iOS app + device ([App Store](https://apps.apple.com/us/app/dragy-lap-new-gps-lap-timer/id1617703369)) | about $150–250 | 10 Hz or 25 Hz devices | — | — | Yes | Yes | — |

### 2.2 Notes on each

**Harry's LapTimer.** The most feature-rich phone app. Three editions; video and overlay from
Petrolhead, high-rate GPS and engine data from Grand Prix ([products](http://www.gps-laptimer.de/products)).
It picks up a paired OBD adapter by itself and records it with the lap
([Rennlist](https://rennlist.com/forums/991-gt3-gt3rs-gt2rs-and-911r/913583-harry-s-laptimer-obd2.html)).
Its own Android page says phone GPS works out of the box, and recommends a 10 Hz external receiver
such as the Dual XGPS160 ([compatibility](https://gps-laptimer.de/compatibility/android)).
- *Praised:* depth, sensor support, on-device overlay.
- *Complaints:* "unintuitive" set-up and UI, and sessions that did not record video or OBD
  ([App Store reviews](https://apps.apple.com/app/id338257907)). Older Android builds rendered
  video slowly ([S2KI](https://www.s2ki.com/s2000/topic/1154547-harrys-lap-timer-update-even-better/)).

**RaceChrono Pro.** The Android favourite. Strongest hardware list, including raw CAN through an
OBDLink or DIY ESP32 boards. Auto Express rated it "Recommended"
([Auto Express](https://autoexpress.co.uk/accessories-tyres/92336/gps-lap-timer-apps-tested)).
- *Praised:* lap comparison, video synced with map and graphs, easy sensor set-up. One reviewer
  uses it with a RaceBox Mini and a **Veepeak** ([App Store](https://apps.apple.com/us/app/racechrono-pro/id1129429340)).
- *Complaints:* phone must see the sky, laps merge with a poor fix, a track-editor bug, "didn't
  work at two tracks". On OBD-II, users report **about 7 Hz with 3 PIDs and 3 Hz with 4–5 PIDs**
  even on an OBDLink MX+ ([forum](https://racechrono.com/forum/discussion/comment/12179/)). In CAN mode
  the same adapter reaches up to about 50 Hz ([RaceChrono](https://racechrono.com/?p=2738)).
- *DIY CAN:* an open ESP32 BLE protocol and a community CAN database exist
  ([RaceChronoDiyBleDevice](https://github.com/timurrrr/RaceChronoDiyBleDevice/blob/master/can_db/ft86.md),
  [DIY forum](https://racechrono.com/forum/categories/diy-builds)). Builders report ~50 Hz on many
  channels; the BLE connection interval sets the ceiling.

**TrackAddict.** Free base app, strong live video overlay, RaceRender for editing. On Android it
wants a **classic Bluetooth** OBD adapter, so BLE-only adapters are not in its Android list
([interop](https://www.racerender.com/TrackAddict/docs/Interop.html)). Users have reported GPS and OBD
data out of step by 5 s or more on Android, and Torque holding the adapter so TrackAddict cannot
connect ([HP Tuners forum](https://www.hptuners.com/forum/showthread.php?p=430285)). Both are lessons
for this plan: one owner of the adapter, and one clock for all data.

**Track Attack! / APEX Pro.** iOS only. Track Attack reads OBD BLE adapters including wheel speed
([App Store](https://apps.apple.com/app/id1557802135)). APEX Pro is built around its own unit and a
subscription; a reviewer complains it needs an online account to connect
([App Store](https://apps.apple.com/us/app/id1622912479)). Not usable on this Android set-up.

**AiM Solo 2 DL.** The benchmark for a serious amateur. 25 Hz GNSS, IMU, wired ECU connection and
free Race Studio 3 analysis ([AiM](https://www.aim-sportline.com/en/products/solo2-solo2dl/)). It
reads the ECU over the wired CAN bus, so it is not limited by an ELM327. Cost is the main
complaint, and Race Studio is a PC tool with a learning curve.

**VBOX.** The VBO file format and Circuit Tools are the lingua franca of amateur data. Circuit Tools
is free. The VBOX Sport itself is discontinued ([VBOX](https://vboxmotorsport.co.uk/en/vbox-sport)).

**RaceBox.** The cheapest good GNSS. 25 Hz, BLE to phone apps; the Mini S also logs on its own.
One RaceChrono user saw up to 0.2 s difference between RaceChrono and the RaceBox app on the same
lap ([forum](https://racechrono.com/forum/discussion/comment/13681/)), a reminder that lap detection
code matters as much as the receiver.

**Garmin Catalyst 2.** Best coaching experience (audio cues, optimal lap video), but **no OBD**
([BimmerWorld](https://www.bimmerworld.com/Gauges-Data-Acquisition/Garmin-Catalyst-2-Driving-Performance-Optimizer-Camera.html)),
expensive, and saving videos needs a paid plan.

**Others worth knowing:** Dragy (drag times first, lap app on iOS), Porsche Track Precision
(car-specific), AutoSport Labs RaceCapture (open hardware, CAN, wired). External NMEA receivers
for phone apps: Dual XGPS160 (reported solid at 10 Hz), Qstarz BT-Q818XT (10 Hz, flaky on some
Android versions), Garmin GLO / GLO 2 (jumps between 5 and 10 Hz on Android because of its
Bluetooth link) ([RaceChrono forum](https://racechrono.com/forum/discussion/comment/10108/)).

### 2.3 What to learn from them

1. **Lap timing is a solved problem; data is not.** Every app times laps. Few give high-rate car
   data on a cheap adapter. That is where OBD Bench can be different.
2. **Exports matter more than built-in analysis.** People use Circuit Tools, RaceRender and Race
   Studio. VBO is the common format.
3. **Video is the most loved and most fragile feature** (heat, storage, missing recordings).
   A GoPro plus a good export is more reliable than phone video.
4. **One adapter owner, one clock.** The TrackAddict complaints show what goes wrong otherwise.
5. **Audio and big numbers beat screens.** Catalyst's coaching is audio, and its display avoids
   moving video on purpose.

## 3. Technical constraints

### 3.1 GPS rate and lap timing accuracy

- **Phone GPS: about 1 Hz.** An SAE paper testing Harry's LapTimer found a maximum of 1 Hz on every
  phone it tried ([SAE 2018-01-0513](https://saemobilus.sae.org/content/2018-01-0513),
  [PDF](https://jsheld.com/uploads/Mid-Range-Data-Acquisition-Units-Using-GPS-and-Accelerometers.pdf)).
  Some newer phones may report faster; the app should measure and show the real rate, not assume.
  The current `GpsSpeed` asks for updates every 500 ms from `GPS_PROVIDER`.
- **What 1 Hz means.** At 160 km/h the car moves 44 m between fixes. A lap timer does not wait for
  a fix past the line: it **interpolates** the crossing between the fixes before and after
  ([forum](https://rennlist.com/forums/data-acquisition-and-analysis-for-racing-and-de/952233-hlt-accuracy-for-ax.html)).
  The error then comes mostly from **position error along the track**, not the rate. A 2 m
  along-track error at 160 km/h is 0.045 s at each crossing, so about ±0.06 s on a lap (two
  crossings). Phone fixes are often 3–5 m off and smoothed by the phone's filter, so ±0.1–0.3 s per
  lap is realistic. A constant bias cancels from lap to lap; noise does not.
- **Rate helps more in analysis than in lap time.** RaceChrono's developer and users note that
  accuracy matters more than rate for lap time ([forum](https://racechrono.com/forum/discussion/comment/8315/)).
  But at 1 Hz, corners are drawn as a few straight segments, minimum corner speed is missed, and
  braking points are blurred by up to a second.
- **External GNSS at 10–25 Hz** (RaceBox Mini 25 Hz, Dual XGPS160 10 Hz, Garmin GLO 10 Hz, Qstarz
  10 Hz, Dragy 10/25 Hz) gives 2–4 m between samples at 160 km/h, better antennas, and fixes that
  are not smoothed by the phone. Lap times within a few hundredths, and usable racing lines.
- **Sectors and the line.** Sectors in a corner are worse than the start/finish line on a straight,
  because the car's path crosses the gate at an angle and speed changes. Put gates on straights
  where possible.

### 3.2 What the Veepeak (ELM327 v1.5 clone over BLE) can and cannot do

What is **confirmed on this car**:
- ATMA filtered to one ID (`ATH1 ATCAF0 ATCRA4B1 ATMA`): **about 47 frames/s of 4B1** over BLE, in
  1.5 s windows, stopped with one character. This is the bus rate of 4B1 (~50 Hz) minus small gaps.
- Unfiltered ATMA hits BUFFER FULL in a few frames.
- `ATCM` and `ATCF` **lock the adapter**. Never send them.
- ISO 15765-4 CAN 11/500, one ECU answering `0100`.

What is **built but not measured on the car**:
- Mode 01 with up to 6 PIDs per request, plus the **expected-response digit** (`010C0D 1`) and ATST
  tuning (Tools → Link speed). The ELM327 manual's own example goes from about 6 to 10–12 replies
  per second with the digit ([ELM327 manual p. 32](https://libble.eu/elm-327/online-manual-727154/?page=0032)).
  On a single-ECU CAN car with 6 PIDs per request, a realistic guess is **5–12 requests/s**, so each
  PID at 5–12 Hz if they all fit in one request, less if they need two. Users of the far faster
  OBDLink MX+ report only 3–7 Hz in OBD-II mode with several PIDs
  ([forum](https://racechrono.com/forum/discussion/comment/12179/)); a technical note puts
  typical Bluetooth OBD rates at 7–12 PIDs/s ([scithings](https://scithings.id.au/OBD_rate.pdf)).
  So plan on **about 5 Hz per PID** and treat more as a bonus.

What it **cannot** do:
- **ATMA and Mode 01 at the same time.** There is one serial pipe and `ElmSession` holds a lock.
  Each switch costs a stop, a filter change and the first reply (about 100–300 ms). If the app
  alternates a 1.5 s 4B1 window with one Mode 01 round, the wheels keep ~45 Hz and the engine
  PIDs drop to well under 1 Hz.
- **Several IDs in one ATMA stream** reliably. `ATCF`/`ATCM` (mask and filter) lock this clone.
  The `ATCRA` command takes `X` wildcards in the ELM327 data sheet
  ([data sheet](https://www.scantool.net/scantool/downloads/103/elm327dsh.pdf)), so `ATCRA 2X0`
  would in theory pass 220, 260, 2A0, 2B0 and 2C0. **This is untested on this clone**, and five
  IDs at 50–100 Hz each would likely overflow its buffer. Worth one test (Phase T0).
- **K-line cars are much slower.** The S2000 (ISO 9141-2) takes one PID per request with long
  inter-message gaps: expect **about 2–5 PIDs/s in total**. The E46 330i is the same family. No
  broadcast CAN on the OBD port. The FA5 Civic Si is CAN, so it behaves like the Genesis for
  Mode 01, but its broadcast frames are not mapped.
- **BLE latency and batching.** Notifications carry 20 bytes and arrive in bursts, so the arrival
  time of a frame is only good to a few tens of ms. Fine for 47 Hz traces; not for sub-10 ms
  timing.

**The best path on the Veepeak for track use:** find the engine signals in the **broadcast**
frames, the same way 4B1 was found. The bus already carries `316`, `329` and `545` (likely engine
data), `2B0` (steering angle), `220` (yaw/acceleration), `153` (ESC status) and `1F1`. If RPM,
throttle and brake switch can be read from one or two broadcast IDs, time-slicing between two or
three ATMA windows gives everything at 15–45 Hz without polling at all. The CAN explorer exists to
do exactly this mapping ([method, Mustang example](https://autosportlabs.com/?p=9840)).

**Better adapters** (Tier 2 below):
- **OBDLink MX+ / CX** (STN chip): working multi-ID filters, bigger buffer, faster polling. Vendor
  claims about 100 PIDs/s; real Bluetooth use is lower ([OBDLink](https://Scantool.net/obdlink-mxp),
  [scithings](https://scithings.id.au/OBD_rate.pdf)). RaceChrono uses its CAN mode at up to ~50 Hz.
  The app already detects STN chips.
- **ESP32 + CAN transceiver** (about $20–40 DIY): reads many IDs at full bus rate and sends only
  what is asked over BLE, with the RaceChrono DIY protocol as an open example. The BLE connection
  interval is then the limit (~45 Hz default, 60 Hz+ with high priority, per DIY builders).
- **AiM Solo 2 DL** or **RaceCapture**: wired CAN, no Bluetooth bottleneck.

### 3.3 Sensor fusion and time alignment

- **One clock.** Stamp every sample with `SystemClock.elapsedRealtimeNanos()`: GPS fixes carry it
  (`Location.getElapsedRealtimeNanos()`), and `CanMonitor` already gives monotonic arrival times.
  Never mix wall-clock and monotonic times. Log both once per session for conversion.
- **OBD reply timing.** Stamp a Mode 01 value at the **midpoint** between the request write and the
  reply prompt. With 100–200 ms per request, the error is about ±50–100 ms; record it.
- **GPS latency.** Phone fixes can lag the true position by a few hundred ms because of filtering.
  Estimate it once per session by cross-correlating GPS speed with front-wheel speed (both measure
  the same thing), and shift GPS by that lag.
- **Wheel speed between fixes (the key win).** On the Genesis, **front** wheels are not driven, so
  their pulses measure distance well except under hard braking with ABS. Between two GPS fixes,
  integrate front-wheel distance at 47 Hz to place the car along the track. The start/finish
  crossing is then timed to about one 4B1 frame (~21 ms) along the path, and GPS only anchors where
  the path is. Circumference is calibrated against GPS over the session (calibration code exists).
- **Wheel slip and lockup.** Compare each wheel with the others: rear faster than front = wheelspin
  (RWD), one wheel far slower under braking = lockup or ABS activity. A frozen counter is a fault,
  not a lockup: the fault detector already separates the two.
- **IMU.** The phone's accelerometer and gyroscope give lateral/longitudinal g at 50–200 Hz, but a
  phone in a holder vibrates and is tilted. Calibrate orientation at standstill and while driving
  straight, and low-pass filter. The car's own yaw/acceleration (`220`, if mapped) is better.
- **Simple filter first.** A complementary filter (wheel distance short-term, GPS long-term) is
  enough. A Kalman filter can come later if the simple one is not.

## 4. Useful statistics and features

Ranked by value for this car and this hardware. **Bold** items are in the first releases.

### 4.1 Lap timer
- **Start/finish line as a gate** (two points across the track), interpolated crossing, minimum lap
  time to reject false crossings, direction check.
- **Sectors** (user gates, 2–4 per track), sector times and best sectors.
- **Auto track detection:** when the car is within ~1 km of a known track's line, select it. Small
  bundled list plus user-defined tracks; draw the line by driving it once (mark at the line).
- **Predictive lap time and live delta** against the best lap of the session, by distance along the
  lap. Show as a big number and a colour bar; optional audio every sector.
- **Theoretical best** (sum of best sectors) and **rolling best** (best stretch over the lap by
  distance).
- Out-lap / in-lap detection, pit lane exclusion.

### 4.2 Per lap and per corner
- **Lap summary:** time, max speed, min speed in each corner, top speed on each straight.
- **Corner detection** from the speed trace (local minima) or from curvature of the GPS path; name
  them Turn 1, 2 … per track.
- **Braking points:** distance before each corner where speed starts to drop fast (wheel
  deceleration > ~0.5 g), and brake switch if mapped.
- **Throttle trace** (Mode 01 throttle or a mapped broadcast byte), time at full throttle per lap.
- Lateral and longitudinal g (phone IMU), friction-circle plot.

### 4.3 Comparing laps and sessions
- **Overlay two laps by distance:** speed, delta-time curve, throttle, rpm. This is the most used
  analysis in every tool.
- Best lap of today against best lap of the last visit.
- Consistency: standard deviation of lap times, best 3 average.

### 4.4 This car: Genesis Coupe 2.0T
- **Heat soak per lap:** coolant (05), oil temperature (5C if supported), intake air (0F) at the start
  and end of each lap and the session trend. Warn at limits (e.g. coolant > 105 °C, IAT > 60 °C).
  The intercooler and oil temperatures are known track limits on this platform.
- **Boost per lap:** peak and average at full throttle (MAP − baro, already calculated). Boost
  falling lap after lap = heat soak.
- **Timing (0E) at full throttle:** sudden drops of ≥ 4° (the turbo-pull analyser's rule) flagged
  with their lap and corner. True per-cylinder knock retard needs Phase 6 enhanced data.
- **Lambda under boost** (lean flagged), as in the turbo pull workflow.
- **Wheel speeds from 4B1:** 47 Hz speed trace, wheelspin out of slow corners, lockups, and
  **the RL sensor**: if the C1207 fault latches on track, the app must say so at once and stop using
  RL.
- **Safety note for this car:** with an active wheel-speed fault the ESC module can disable ABS and
  stability control. **Do not take the car on track with C1207 present.** Track mode should read the
  ESC codes before the session and warn.

### 4.5 Tyre and brake temperature
- No OBD source on this car. The BK2's TPMS temperature is not available through the Veepeak.
- Options: an IR pyrometer by hand in the pits (type values into the app per corner of the car),
  Bluetooth TPMS caps, or DIY IR sensors on an ESP32 (as in the RaceChrono DIY community). Later.

### 4.6 Video overlay
- Phone video while logging adds heat and battery drain, and fights the BLE and GPS work for CPU.
- **Recommended:** a separate action camera, and export data that RaceRender or Circuit Tools
  overlays. Sync by a marker (flash the headlights at a known moment, or the first lap crossing).
- Built-in phone video and overlay only as a late, optional phase.

### 4.7 Export
- **CSV** (the app's own, plus a "wide" one row per sample with a time column), for Excel and
  RaceRender.
- **VBO** (Racelogic text format; Circuit Tools is free), the most widely read format
  ([formats](https://en.racelogic.support/Knowledge_Base/File_Formats)). RaceChrono and Harry's both
  export it, so it is also the common ground with them.
- **GPX / KML** for maps.
- **MoTeC i2:** the `.ld` format is not published and MoTeC says writing it breaches the licence
  ([forum](https://forum.motec.com.au/viewtopic.php?p=20617)); open writers exist but are
  reverse-engineered ([motec-i2 crate](https://lib.rs/crates/motec-i2),
  [MotecLogGenerator](https://github.com/KSU-MS/MotecLogGenerator)). Use i2's CSV import instead,
  if needed at all.
- **RaceChrono / Harry's import:** both read VBO; no separate formats are needed at first.

## 5. Recommendation: where to build it

**A Track mode inside OBD Bench**, with the logic in a new `track/` package (later a Gradle module
if it grows), and not a separate app.

Why:
1. **One adapter, one owner.** A BLE adapter talks to one app at a time. `ElmSession` already
   serialises every command and knows how to share time between ATMA windows and requests. A
   second app would have to duplicate that or fight for the link (the Torque/TrackAddict problem).
2. **Most of the hard parts exist:** transports (BLE, Classic SPP, Wi-Fi, demo, replay), ELM
   handling with the clone's quirks, ATMA windows, the 4B1 calculator and fault detector, Mode 01
   with the digit and speed test, the CSV logger, the foreground service, vehicle profiles,
   calibration, triggered capture.
3. **The test set-up carries over:** the demo transport, recorded-drive replay and Robolectric UI
   tests in CI. A track session can be replayed through the same pipe.
4. **The data is per car,** and the profiles, CAN mappings and calibration are already per car.

How to keep it clean:
- `track/` holds pure Kotlin: track model, gates, lap detector, fusion, analysis, exporters. No
  Android or Compose imports, so it is tested on the JVM like `wheels/`.
- An `acquisition/` scheduler decides what the adapter does each moment (ATMA windows and PID
  rounds), so Track mode, the wheel monitor and live data stop being separate loops.
- A separate app can still come later: move `transport/`, `elm/`, `can/`, `log/` and `track/` into
  Gradle library modules and add a second app module. Not worth it now.

**Not recommended:** building a full RaceChrono competitor (track database, video, cloud). Use
RaceChrono or Harry's for that, and make OBD Bench **export what they cannot record**.

## 6. Hardware tiers

| Tier | Hardware | Extra cost | Lap times | Car data | Notes |
|---|---|---|---|---|---|
| **0** | Phone + Veepeak (have) | $0 | ±0.1–0.3 s per lap with phone GPS; better with wheel-speed fusion | 4B1 wheels at ~47 Hz **or** Mode 01 at ~5 Hz per PID; broadcast signals at 15–45 Hz once mapped | Enough for lap times, speed traces, heat soak |
| **1** | + external GNSS: RaceBox Mini/Mini S (25 Hz) or Dual XGPS160 (10 Hz NMEA) | ~$150–300 | Within a few hundredths | Same as Tier 0 | NMEA over Classic SPP reuses `ClassicTransport`; RaceBox uses its own BLE protocol (needs its documentation) |
| **2** | + OBDLink MX+/CX, or an ESP32 CAN reader | ~$40 (DIY) to ~$140 | Same as Tier 1 | Several broadcast IDs at full rate, faster PID polling | Second adapter on a Y-splitter, or replace the Veepeak |
| **3** | AiM Solo 2 DL (or RaceCapture) | ~$900 | Pro grade | Wired CAN | Buy, not build; OBD Bench then only for diagnostics |

Phone mount: a solid windscreen or dash mount with a sky view (the GPS needs it), out of the
driver's sight line, away from the sun if possible. Charge from 12 V.

## 7. Phased roadmap with acceptance criteria

Each phase: build → unit tests and demo/replay → car or track test → next phase. T1 and T2 can be
built offline from recorded drives.

> **Status (2026-12-22):** the app side of T0 and T1 is built: Tools → Track (lap timer) logs every
> GPS fix to the session CSV and shows the fix rate and accuracy; tracks with a start/finish line and
> sectors; live laps; laps of any recorded log; 23 unit tests. The measurements (T0) and the
> real-drive acceptance (T1: 5 laps of a block against a stopwatch) still need the car.

### T0 — measure the car and phone (one evening drive, no new features)
- Run **Tools → Link speed** with the Essentials plus throttle, coolant, IAT, MAP. Record Hz and
  lost replies for plain, digit and ATST settings.
- Terminal test: `ATCRA 2X0` + `ATMA` (if `X` works, and whether it overflows), and `ATCRA 3X6` for
  316.
- CAN explorer: capture A/B for **RPM** (idle vs 3 000 rpm), **throttle** (off vs on), **brake**
  (off vs on), **steering** (straight vs lock) on 316, 329, 545, 2B0, 220, 153.
- A 20-minute drive logging GPS (new: every fix to the CSV, see T1) and 4B1.
- **Done when:** the doc has the measured Mode 01 rate, the ATCRA wildcard result, the phone's real
  GPS rate and accuracy, and which signals were found in broadcast frames.

### T1 — track core, offline
- `GPS` rows in the session CSV (lat, lon, speed, bearing, accuracy, elapsed-realtime time).
- `track/`: track model (start/finish gate, sectors), lap detector with interpolated crossing,
  minimum lap time, direction check. User-defined tracks saved as JSON; a small bundled list
  for local tracks.
- Lap summary and theoretical best from a log file (Logs → Analyse).
- **Done when:** synthetic laps (exact geometry) give lap times within 0.005 s; a recorded loop drive
  (the same block driven 5 times, with a fixed start/finish) gives 5 laps whose times match a
  stopwatch within 0.3 s; false crossings in a car park are rejected; ≥ 20 new unit tests.

### T2 — live Track mode
- `acquisition/` scheduler: profile "Track" = 4B1 windows plus a PID round every N windows (N set
  from T0), or mapped broadcast IDs in turn.
- Foreground service with type `location|connectedDevice` and `FOREGROUND_SERVICE_LOCATION`,
  started only from a user tap ([service types](https://developer.android.com/develop/background-work/services/fgs/service-types),
  [background start limits](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start)).
- **Driving screen:** current lap, last lap, best lap, live delta (big, colour), coolant/IAT warning
  only when out of range. No buttons needed while moving. Audio: lap time read out at the line.
- Pre-session check: reads engine and ESC codes; refuses to start quietly with C1207 present (shows
  why).
- **Done when:** the demo transport with a scripted GPS track runs a full session in CI; at a real
  track day, lap times are within **±0.3 s of the organiser's transponder times** on ≥ 90 % of laps,
  the app records a 20-minute session without a gap > 2 s in 4B1 or GPS, and the phone stays below
  its thermal throttling with the screen on.

### T3 — fusion with wheel speeds
- Front-wheel distance between GPS fixes; GPS lag estimate; circumference auto-calibration over the
  session.
- Speed trace at 47 Hz; wheelspin and lockup events per lap.
- **Done when:** on the same track day log, lap-time spread against transponder times is at least
  **30 % smaller** than T2's GPS-only result; lockup and wheelspin events appear at plausible corners;
  the RL fault (from the highway fixture) is shown as a fault, not as a lockup.

### T4 — analysis
- Corner detection, min corner speed, braking points, time at full throttle.
- Two-lap overlay by distance (speed, delta, rpm/throttle where available).
- Heat-soak report: coolant, oil, IAT, peak boost and timing drops per lap.
- **Done when:** on a recorded session, every corner of the track is found once, braking points are
  within 10 m between consistent laps, and the heat-soak report matches the raw values in the CSV.

### T5 — export
- VBO, wide CSV, GPX.
- **Done when:** a session opens in **Circuit Tools** with correct laps, in **RaceRender** with
  speed and rpm, and in **RaceChrono** (import), with lap times matching the app's within 0.01 s.

### T6 — external GNSS (Tier 1)
- NMEA receiver over Classic SPP (reusing `ClassicTransport`) and over BLE; RaceBox Mini if its
  protocol is available.
- Show the received rate and fix quality; prefer the external receiver when present.
- **Done when:** 10 Hz (or 25 Hz) is sustained for a 20-minute session with < 1 % missing fixes,
  and lap times match transponder times within 0.05 s.

### T7 — better CAN adapters (Tier 2)
- STN multi-ID filters on an OBDLink; an ESP32 reader speaking an open BLE protocol (RaceChrono DIY
  style) so the same board works with RaceChrono too.
- **Done when:** 4B1, RPM, throttle and brake arrive together at ≥ 20 Hz each for a full session.

### T8 — optional: phone video and overlay
- Only if T2–T5 work well and the phone stays cool. Otherwise keep the action-camera route.

### Effort (rough)
T0: one evening at the car. T1: medium. T2: large (scheduler, service, UI). T3: medium. T4: medium.
T5: small. T6: medium. T7: medium to large. T8: large.

## 8. Risks

| Risk | Effect | Mitigation |
|---|---|---|
| **Phone GPS accuracy** (1 Hz, 3–5 m, filtered) | Lap times ±0.1–0.3 s, blurred corners | Interpolated crossings; wheel-speed fusion (T3); external GNSS (T6); show the measured rate and accuracy so the user knows |
| **Veepeak throughput** (one pipe, ATMA or polling) | Engine data at < 1–5 Hz on track | Map broadcast signals (T0); scheduler with clear priorities; Tier 2 adapter for more |
| **Veepeak lock-ups** (`ATCM`/`ATCF`, BUFFER FULL) | Lost session | Command guard already blocks them; restart windows automatically (exists); reconnect without losing the session |
| **Background location limits** (Android 12+ start limits, Android 14+ service types) | GPS stops when the screen is off | Foreground service with `location|connectedDevice` type started from a tap; keep a notification; test with the screen off |
| **Battery and heat** (GPS + BLE + screen in the sun) | Phone throttles or shuts down mid-session | 12 V charging, screen dimmed or off option, no phone video by default, log the phone's thermal status (`PowerManager` thermal API) and warn |
| **Phone mount** | Poor fix, phone falls | Sky-view mount, check fix quality before the session |
| **In-car UI while driving** | Distraction, danger | No interaction needed while moving; big numbers, audio; buttons disabled above walking speed; follow the event's rules on devices |
| **Wheel-speed sensor fault** (C1207) | ABS/ESC may be off; bad RL data | Pre-session ESC code check and warning; drop a latched wheel from fusion |
| **Clock misalignment** (TrackAddict users saw 5 s) | Wrong channels against position | One monotonic clock; measured GPS lag; test with a replay |
| **Data loss** | A whole day wasted | CSV flushed each second (exists); session survives reconnects; marker rows for laps |
| **Scope creep** (track DB, video, cloud) | Never finished | Use RaceChrono/Harry's for what they do well; export to them |

## 9. What to reuse from this repository

| Part | Where | Use in Track mode |
|---|---|---|
| Transports: BLE, Classic SPP, Wi-Fi, demo, replay | `transport/` | Adapter link; **SPP also carries NMEA from an external GPS**; demo and replay for tests |
| `ElmSession` (one queue, `>` detection, stop-then-init, high-priority BLE) | `elm/` | All adapter work; the lock is the base of the scheduler |
| `CanMonitor` (ATMA windows, one-ID filter, stop with one character) | `can/` | 4B1 and any mapped broadcast IDs |
| CAN explorer and signal mappings | `can/`, `vehicles/SignalMapping.kt` | Find RPM, throttle, brake, steering in broadcast frames (T0) |
| `PulseSpeedCalculator`, `FaultDetector`, calibration | `wheels/` | 47 Hz wheel speeds, latched-fault handling, circumference |
| `ObdService` live reads, response digit, link speed test | `obd/` | Mode 01 rounds and the per-car tuning |
| Power, boost and turbo-pull analysis | `obd/Power.kt`, `workflows/` | Boost, timing drops, lambda per lap |
| `TriggeredCapture` | `obd/` | Pattern for "events with seconds before and after" (lockups, overheat) |
| `SessionLogger`, `LogReader` | `log/` | New `GPS` and `LAP` sources in the same CSV; analysis from files |
| `WheelService` (foreground service, wake lock, notification) | `service/` | Becomes the track session service with the location type |
| `GpsSpeed` | `gps/` | Grows into a GPS source with full fixes and elapsed-realtime times |
| Vehicle profiles | `vehicles/` | Per-car channels, limits (coolant, IAT), wheel layout and drive type |
| Recorded fixtures and acceptance tests | `testdata/`, `test/` | Replay drives; add a track session fixture after the first track day |

The web tool `index.html` at the repository root is not touched by any of this.

## 10. Sources

Linked inline above. Main ones:
- Harry's LapTimer: [products](http://www.gps-laptimer.de/products), [Android compatibility](https://gps-laptimer.de/compatibility/android), [Play](https://play.google.com/store/apps/details?id=com.harrys.laptimerpro&hl=en_US), [App Store reviews](https://apps.apple.com/app/id338257907)
- RaceChrono: [App Store](https://apps.apple.com/us/app/racechrono-pro/id1129429340), [CAN-bus FAQ](https://racechrono.com/article/faq/how-do-i-log-can-bus-messages), [DIY BLE device](https://github.com/timurrrr/RaceChronoDiyBleDevice/blob/master/can_db/ft86.md), [forum](https://racechrono.com/forum/categories/diy-builds)
- TrackAddict: [HP Tuners](https://www.hptuners.com/?p=1078390), [interop](https://www.racerender.com/TrackAddict/docs/Interop.html), [documentation](https://support.hptuners.com/support/solutions/articles/153000175762-trackaddict-documentation)
- AiM: [Solo 2 DL](https://www.aim-sportline.com/en/products/solo2-solo2dl/); VBOX: [Sport](https://vboxmotorsport.co.uk/en/vbox-sport), [file formats](https://en.racelogic.support/Knowledge_Base/File_Formats); RaceBox: [Mini](https://www.racebox.pro/mini), [features](https://racebox.pro/features); Garmin: [Catalyst 2](https://www.garmin.com/en-AU/blog/optimise-time-on-the-track-with-the-cutting-edge-garmin-catalyst-2/)
- Comparison test: [Auto Express](https://autoexpress.co.uk/accessories-tyres/92336/gps-lap-timer-apps-tested)
- GPS rate and accuracy: [SAE 2018-01-0513](https://saemobilus.sae.org/content/2018-01-0513), [RaceChrono forum](https://racechrono.com/forum/discussion/comment/8315/)
- OBD rates: [ELM327 data sheet](https://www.scantool.net/scantool/downloads/103/elm327dsh.pdf), [scithings OBD rate note](https://scithings.id.au/OBD_rate.pdf), [OBDLink MX+](https://Scantool.net/obdlink-mxp)
- Android: [foreground service types](https://developer.android.com/develop/background-work/services/fgs/service-types), [background start restrictions](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start), [raw GNSS](https://developer.android.com/guide/topics/sensors/gnss)
- MoTeC: [forum on .ld](https://forum.motec.com.au/viewtopic.php?p=20617)
