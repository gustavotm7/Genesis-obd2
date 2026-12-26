# Genesis Coupe 4B1 test data

Real logs from my 2014 Genesis Coupe 2.0T, recorded with the web tool (Veepeak OBDCheck BLE, ELM327 v1.5, `ATCRA4B1` + `ATMA`, about 47 frames/s). Use these for unit and acceptance tests of the wheel-speed and fault-detection code. Put them in the app repo under `testdata/`.

## Files

- `fixtures/genesis_4b1_highway_faults.csv`: 4,968 raw `4B1` frames from a highway drive. It contains segments of about 30 s around each of the 3 rear-left faults, plus 30 s of healthy high-speed running after a code clear. Segments are joined, so there are time gaps between them.
- `fixtures/genesis_4b1_city_clean.csv`: 15,000 frames (about 6 min) of city driving up to about 86 km/h, with no faults.
- `fixtures/genesis_highway_abs_events.csv`: ABS module reads and clears from the same highway session. Each fault gave `C1207` (status E8/F8), and `14 FF 00` cleared it. Ignore the "km/h" in the ALARM rows: they were calculated with the old, 2x-too-high scaling.
- `analyze_4b1.py`: reference analysis in Python. The app's results should match it.

The columns are `id,timestamp_ms,raw_hex`, where `raw_hex` is the 8 data bytes, for example `25 80 18 81 00 00 00 3E`.

## Decoding

- Bytes 1–4 (1-based) are FL, FR, RL and RR. Each is an 8-bit counter that wraps at 255. Byte 8 is the sum of the others (low byte), in every frame of both files.
- 2 pulses per tooth, so 92 pulses per revolution at the front and 94 at the rear. Circumference about 2.00 m (uncalibrated).
- Unwrap with Δ mod 256, and only across frame gaps under 0.1 s.

## Expected results (from analyze_4b1.py)

| Check | Highway fixture | City fixture |
|---|---|---|
| RL fault onsets | **3**, at about 100, 120 and 105 km/h | **0** |
| Time RL latched by ABS module | about 29 s total | 0 s |
| RL/RR on straights while alive | about 0.998 | about 0.9997 |
| FL/FR on straights while alive | about 0.999 | about 0.999 |
| Max speed | about 118 km/h (the script says 126, see below) | about 85 km/h (86) |

**Max speed:** the script takes it from windows of half a second, and frames arrive unevenly over Bluetooth. The car sends one every 20 ms; counting frames instead of trusting their arrival gives 117 to 119 km/h.

**Behaviour to reproduce:** before each fault, RL matches RR to within about ±1 pulse per 0.5 s. Then RL drops to 0 instantly and stays frozen. The ABS module latches the fault, so the app must report **one onset event per fault** and label the frozen time as latched, not as continuous dropouts. The counter resumes only after the DTC is cleared (KWP `14 FF 00`) or the ignition is cycled.
