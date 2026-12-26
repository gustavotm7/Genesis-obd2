# App results on these fixtures

`FixtureAcceptanceTest` (android/app/src/test/.../wheels/) runs the fixtures through the app's own
`LogReader` → `PulseSpeedCalculator` → `FaultDetector` → `DriveReport`, with the code clears
from `genesis_highway_abs_events.csv`. Expected values are from `README.md` (`analyze_4b1.py`).

| Check | Highway: expected | Highway: app | City: expected | City: app |
|---|---|---|---|---|
| RL fault onsets | 3, ~100 / 120 / 105 km/h | **3, at 102 / 118 / 104 km/h** | 0 | **0** |
| RL/RR just before each fault | ~1.00 | **1.002 / 1.001 / 0.998** | — | — |
| Time RL latched by ABS module | ~29 s | **30 s** | 0 s | **0 s** |
| Stalls / deviation alarms | — | **0 / 0** | — | **0 / 0** |
| RL/RR on straights while alive | ~0.998 | **0.9998** (see below) | ~0.9997 | **0.9997** |
| FL/FR on straights while alive | ~0.999 | **0.9988** | ~0.999 | **0.9989** |
| Max speed | ~118 km/h | **119 km/h** | ~85 km/h | **85 km/h** |

## What the fixtures showed

**When the ESC module latches a fault, it sets the counter to FF** in that same frame and holds it
there: `00 55 3B 9C` → `1B 6F FF B6`, then RL stays `FF`. Counted as Δ mod 256, that step is a fake
+196 pulses (+246 and +132 at the other two faults). The app treats a delta that is impossible next
to the other three wheels in the same frame (> 2× their median and > median + 16) as a counter
glitch worth 0 pulses, so the latch starts on that frame and the jump does not show as a burst of
speed or an RL/RR deviation just before the fault.

**Why RL/RR on straights is 0.9998 and not 0.998.** `analyze_4b1.py` counts those fake jumps as
RL pulses and keeps one 0.5 s window in which RL froze part-way through as "alive" on a straight.
The two errors pull in opposite directions and net out at 0.998. Re-running the same script logic
with the jumps set to 0 and the half-frozen windows dropped gives **0.9996**, consistent with the
app's 0.9998 and with "about 0.999" in the acceptance criteria. The test therefore checks
0.999 ± 0.002.

**Gaps.** The ATMA window restarts show as ~120 ms gaps with ~150 pulses on every wheel. The app
unwraps them when they cannot hide a counter wrap (less than ¾ of a wrap at the current speed),
instead of dropping them as the script does; the joined segments' long gaps reset the history.
