# Findings: making OBD Bench simpler

2026-12-24. Result of steps 1 to 5 of [the research plan](simplify_plan.md). Before-and-after pictures are on a
separate page for the owner. The owner chose on the same day, and it is built (sections 6 to 8). Step 6, watching
testers, is open.

## 1. Baseline and target

From the home screen, connected. Typing, driving and Android's share sheet are not counted.

| Job | Now | Proposed | How counted |
|---|---|---|---|
| See the codes | 1 | 0 | Run on the demo car |
| Clear all codes | 3 | 2 | Run |
| Pre-purchase report as PDF | 4 | 2 | Run |
| Codes before and after a repair | 5 | 3 | Run |
| Battery and charging | 6 | 3 | Run |
| Misfire, coil swap | 5 | 3, from the code's own button | Run |
| Fuel trims | 4 | 2 | Code |
| Wheel sensor (C1207) | 6, plus Finish | 3, plus Finish | Code |
| First connection, new phone | 4 | 3 | Code |

"Run" was measured by a test that taps through the real app; "Code" was counted by reading the workflow, because
the test did not get to the end. "Proposed" is counted on the drawings.

Words on the screen at once (360 × 740 dp): Overview 82, Tools 99, Track 118, Link speed 98, CAN explorer 92,
Triggered capture 81, Custom PIDs 69. In Tools, 7 entries fit on the screen; there are up to 22.

## 2. How others do it

Most of the pages could not be opened from here. This comes from what the search engine quoted from the makers'
manuals, so exact screen counts are missing and details can differ per model.

- **Scan results:** Snap-on lists the systems with their number of codes, then the OBD-II codes and readiness, in
  one report ([ZEUS](https://www.snapon.com/DiagnosticsManuals/ZEUS%20NA/Content/ZEUS/Code_Scan__with_Vehicle_.htm)).
  Launch shows systems with codes in red with their number, the others in green
  ([X-431 PRO3](https://www.autosupply.co.za/wp-content/uploads/2021/04/x-431_pro3_v4.0_manual.pdf)).
- **Clearing:** Snap-on and Launch ask once; Autel shows a warning with Yes and No, then a result screen that has
  to be closed ([SOLUS Legend](https://www.snapon.com/DiagnosticsManuals/SOLUS%20Legend_GB/Content/SolusLegend/NA/SL_Topics/Codes___View___Save_1.htm),
  [MaxiSys](https://www.autel.com/u/cms/www/202404/01020151io71.pdf)). One question is normal, two steps are not needed.
- **Before and after a repair:** some Launch tools compare a new scan with a saved report.
- **From a code to its test:** on Snap-on's TRITON, a Diagnose button opens the help for the selected code
  ([training](https://www.snapon.com/Diagnostics/US/KB/TRITON-D8-Training-Module-2.htm)).
- **Complaints:** technicians mention slow tools and paging through modules
  ([forum](https://www.garagejournal.com/forum/threads/scan-tools-launch-vs-snap-on.192292/)). Phone app users mention
  long set-up and values that their car does not have
  ([reviews](https://justuseapp.com/en/app/1259933623/car-scanner-elm-obd2/reviews)). Few posts, some years old.

## 3. Rules taken from usability research

| Rule | Source |
|---|---|
| Ask only before something serious that cannot be undone; asking often teaches people not to read | [NN/g](https://www.nngroup.com/articles/confirmation-dialog/) |
| Prefer Undo. If something can be undone, do not ask | [NN/g](https://www.nngroup.com/articles/confirmation-dialog/), [Material](https://m2.material.io/design/communication/confirmation-acknowledgement.html) |
| Buttons say what happens ("Clear 3 codes", "Keep"), not Yes or OK | [NN/g](https://www.nngroup.com/articles/confirmation-dialog/) |
| Show the important few, the rest on request; more than two levels is too deep | [NN/g](https://www.nngroup.com/articles/progressive-disclosure/) |
| Remove clutter, not abilities: offer a function where it is relevant | [NN/g](https://www.nngroup.com/articles/complex-application-design/) |
| Touch targets about 1 cm, from bare-hand studies; nothing solid found for gloves | [NN/g](https://www.nngroup.com/articles/touch-target-size/) |

## 4. Every element

| Where | Today | Decision |
|---|---|---|
| Overview | Status tiles, scan, pre-purchase, live data, vehicle table, wheel monitor | Merge with Codes: status in one row. Vehicle table behind "Car details". The rest is in the tabs |
| Overview | Battery tile and protocol | Remove: voltage is in the top bar, protocol goes to Car details |
| Codes | Read and Clear for each system | Move into the system's own detail; the bar at the bottom does all |
| Codes | "No codes" for each system | One line for all of them |
| Codes | "Could not be read" | **Keep, always visible, never folded** |
| Codes | Engine listed twice (OBD-II and its own module) | Merge into one system |
| Codes | "Modules on this car", brand code list | Move to Car details |
| Codes | "You can keep using the app…" during a scan | Remove |
| Codes, wheel monitor | Four different clear dialogs | One: what is cleared, and that readiness restarts. Codes and freeze frame saved first |
| Reports | Health PDF and pre-purchase PDF | One report. Uses the last scan, reads what is missing |
| VIN look-up | Asks for every car | Ask the first time only |
| Workflows | "Measure", "Next", "Start" before each step | Start at once; go on when voltage or engine speed shows the state. Skip always there |
| Repair check | A workflow of its own | Built into Clear and Rescan |
| Wheel sensor | Three checklist pages | One page |
| Tools | List with explanations | Grid, or short list |
| Capture, Custom PIDs, Monitor tests, Link speed, Track, CAN explorer | Explanation always on top | Behind "?" |
| Value finder, imported PIDs | "Car standing still", "not confirmed" | Keep: they change what the user may do or believe |
| Terminal | Asks before clearing commands | Keep |
| Connection | Own permission page, then Android's question; "Scan for adapters" | Android's question at once; the search starts by itself |
| Connection | Demo cars, records and replays | One line, "Without a car", that opens the list |
| Logs | Asks before deleting | Delete with Undo; deleting **all** logs still asks |
| Vehicle | "Use the … profile" restarts the app | Later: switch without a restart |

## 5. Risks to check while building

- **Cranking can restart a cheap adapter.** The battery test must notice that, say so and carry on, not wait forever.
- **Wrong guesses:** a step moves on only after the state has held for a moment, and can be measured again.
- **The report must not mix scans:** if the last scan is old, or from another car, it scans again. It says when each
  system was read.
- **Undone by accident:** "Clear" sits next to "Rescan". It is not the coloured button, and it still asks.

## 6. Choices for the owner

1. Home: **A** tidied, still two pages; **B** one car page. Chosen: **B**.
2. Tools: **A** short list; **B** grid. Chosen: **B**, with a simple line symbol on every tile, maybe one for each
   ECU, and names that are easy to read.
3. Tests that move on by themselves. Chosen: **yes**.
4. One report page. Chosen: **yes**.

Added by the owner: choose some ECUs and read only those, without waiting for a scan; and a small button beside
each ECU that clears only its codes.

## 7. Build order

1. Car page with clear, rescan and comparison. 2. Report page. 3. Workflows that move on by themselves.
4. Tools and help texts. 5. First connection. Each with a maximum number of taps as a test.

## 8. What was built

| Job | Before | Target | Built |
|---|---|---|---|
| See the codes | 1 | 0 | 0 |
| Clear all codes | 3 | 2 | 2 |
| Clear one ECU | 3 (counted) | – | 2 |
| Read two chosen ECUs, car not scanned yet | not possible | – | 3 |
| Report as PDF | 4 | 2 | 2 |
| Codes before and after a repair | 5 | 3 | 3 |
| Battery and charging | 6 | 3 | 3 |
| Misfire, coil swap | 5 | 3 | 2, from the code's own button |
| Fuel trims | 4 | 2 | 2 |
| Wheel sensor (C1207) | 6, plus Finish | 3, plus Finish | 3, plus Finish |
| First connection, new phone | 4 | 3 | 3 (counted, not run) |

The others are run by `TapBudgetTest` and `GenesisProfileTest` on the demo car with every build.

**Different from section 4:**

- The Clear button stays beside each ECU, as the owner asked. Read for one ECU is a long press on its tile.
- The scan still starts by itself on connecting, because it brings the engine's codes within seconds and nothing has
  to wait for it: choosing ECUs or clearing codes interrupts it. "Scan when connected" on the connection sheet turns
  it off; then only the VIN is read.
- The ECUs offered before the first scan come from where makers usually put them. If one does not answer there, the
  app says so and does not call it missing.

**Added after the owner's go-ahead (2026-12-24):** the instruments follow the same rule as the guided tests. Monitor
tests, Wheel speeds and Adapter check start when they are opened (3 taps before, 2 now). Gauges showed the same values
as Live on a page of its own, with a Start button; it is a view of Live now.

The vehicle profile follows the VIN now, without a tap or a restart (it was one tap and a restart).

**Still open:** a try-out with real testers; everything above on a real car.
