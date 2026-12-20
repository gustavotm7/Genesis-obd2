"""Reference analysis for Genesis Coupe (BK2) 4B1 wheel pulse counters.

Usage:  python analyze_4b1.py fixtures/genesis_4b1_highway_faults.csv
Input:  CSV with columns id,timestamp_ms,raw_hex (raw_hex = 8 data bytes, space separated)
Byte map (1-based): 1=FL 2=FR 3=RL 4=RR, 8-bit counters, 2 pulses per tooth.
"""
import sys
import numpy as np
import pandas as pd

WHEELS = ["FL", "FR", "RL", "RR"]
PULSES_PER_REV = np.array([92, 92, 94, 94])   # 46/47 teeth x 2 edges
CIRC_M = 2.00                                 # uncalibrated
MAX_FRAME_GAP_S = 0.1                         # larger gaps are not unwrapped (8-bit wrap risk)
WIN_S = 0.5


def load(path):
    f = pd.read_csv(path, dtype={"raw_hex": str})
    b = np.array([[int(x, 16) for x in s.split()[:4]] for s in f.raw_hex])
    t = (f.timestamp_ms.values - f.timestamp_ms.values[0]) / 1000.0
    return t, b


def analyse(path):
    t, b = load(path)
    dt = np.diff(t)
    d = (np.diff(b, axis=0) % 256).astype(float)
    ok = dt < MAX_FRAME_GAP_S
    tt, d, dt = t[1:][ok], d[ok], dt[ok]

    # 0.5 s windows -> speed per wheel
    edges = np.arange(0, tt[-1] + WIN_S, WIN_S)
    idx = np.digitize(tt, edges)
    rows = []
    for k in np.unique(idx):
        m = idx == k
        span = dt[m].sum()
        if span < 0.3:
            continue
        p = d[m].sum(0)
        v = p / span / PULSES_PER_REV * CIRC_M * 3.6
        rows.append([edges[k - 1], *v, *p])
    S = pd.DataFrame(rows, columns=["t", *WHEELS, *["p" + w for w in WHEELS]])
    ref = S[["FL", "FR", "RR"]].median(axis=1)

    # fault onset = first window where RL has 0 pulses while the others are above 5 km/h;
    # following frozen windows are "latched by ABS module", not new faults
    dead = (S.pRL == 0) & (S[["FL", "FR", "RR"]].min(axis=1) > 5)
    onsets, latched_s = [], 0.0
    prev = False
    for i, x in enumerate(dead):
        if x and not prev:
            onsets.append((S.t[i], ref[i]))
        if x:
            latched_s += WIN_S
        prev = x

    alive = ~dead & (ref > 15)
    straight = alive & ((S.FL - S.FR).abs() / ref < 0.01)
    ratio = lambda a, c, m: S.loc[m, "p" + a].sum() / max(S.loc[m, "p" + c].sum(), 1)

    print(f"file: {path}")
    print(f"frames: {len(t)}, duration {t[-1]:.1f} s, max speed ~{ref.max():.0f} km/h")
    print(f"RL fault onsets: {len(onsets)}")
    for ts, v in onsets:
        print(f"  t={ts:7.1f} s  speed ~{v:.0f} km/h")
    print(f"time latched by ABS module (RL frozen): {latched_s:.1f} s")
    print(f"RL/RR on straights while alive: {ratio('RL', 'RR', straight):.4f}")
    print(f"FL/FR on straights while alive: {ratio('FL', 'FR', straight):.4f}")
    return onsets


if __name__ == "__main__":
    for p in sys.argv[1:]:
        analyse(p)
        print()
