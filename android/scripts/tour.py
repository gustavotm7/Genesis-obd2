#!/usr/bin/env python3
"""Taps through the app on a phone or emulator, with the demo car, and fails at the first crash.

    python3 scripts/tour.py app.apk [folder for screenshots]

Made for the release build: it is shrunk by R8, which no unit test sees. Needs only adb and Python.
SLOW=<factor> multiplies every wait, for an emulator without hardware acceleration.
"""
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

APP = "io.github.gustavotm7.obd"
SLOW = float(os.environ.get("SLOW", "1"))
shots = sys.argv[2] if len(sys.argv) > 2 else None
start = time.time()
count = 0


def adb(*args, check=False, binary=False):
    r = subprocess.run(["adb", *args], capture_output=True, timeout=180 * SLOW)
    if check and r.returncode != 0:
        sys.exit(f"adb {' '.join(args)}: {r.stdout.decode()} {r.stderr.decode()}")
    return r.stdout if binary else r.stdout.decode(errors="replace")


def sh(cmd):
    return adb("shell", cmd)


def fail(why):
    print(f"FAILED: {why}\n--- on the screen: {' | '.join(texts())[:1500]}\n--- crash log:\n{crashes() or 'none'}")
    print("--- last lines of the app:\n" + "\n".join(sh(f"logcat -d -t 300 --pid=$(pidof {APP}) | grep -vE 'zygote|EGL|OpenGL|GC freed'").splitlines()[-25:]))
    shot("failed")
    sys.exit(1)


def crashes():
    log = sh("logcat -d -b crash")
    return log if APP in log else ""


def nodes():
    """What the screen says, with the middle of each text. Also what a screen reader would read."""
    for _ in range(4):
        sh("uiautomator dump /sdcard/tour.xml > /dev/null 2>&1")
        xml = sh("cat /sdcard/tour.xml; rm -f /sdcard/tour.xml")
        if "<hierarchy" in xml:
            out = []
            for n in ET.fromstring(xml[xml.index("<hierarchy"):]).iter("node"):
                x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
                for t in {n.get("text"), n.get("content-desc")} - {"", None}:
                    if x2 > x1 and y2 > y1:
                        out.append((t, (x1 + x2) // 2, (y1 + y2) // 2, n.get("package")))
            return out
        time.sleep(1)
    return []


def texts():
    return [t for t, *_ in nodes()]


def find(label, exact):
    for t, x, y, _ in nodes():
        if t == label or not exact and label in t:
            return x, y
    return None


def alive(step):
    if crashes():
        fail(f"crash at “{step}”")
    if not sh(f"pidof {APP}").strip():
        fail(f"the app is gone at “{step}”")


def see(label, wait=20, exact=False):
    end = time.time() + wait * SLOW
    while time.time() < end:
        at = find(label, exact)
        if at:
            return at
        alive(label)
    fail(f"“{label}” did not appear")


def size():
    w, h = map(int, re.findall(r"(\d+)x(\d+)", sh("wm size"))[-1])
    return w, h


def tap(label, exact=True, wait=20, scroll=False):
    """Taps what says [label]; with [scroll], looks for it further down, then further up."""
    global count
    if scroll:
        w, h = size()
        for a, b in [(0, 0)] + [(0.7, 0.35)] * 6 + [(0.35, 0.7)] * 7:
            if a:
                sh(f"input swipe {w // 2} {int(h * a)} {w // 2} {int(h * b)} 400")
            at = find(label, exact)
            if at and at[1] < h * 0.86:
                break
        else:
            fail(f"“{label}” not found")
    else:
        at = see(label, wait, exact)
    sh(f"input tap {at[0]} {at[1]}")
    count += 1
    time.sleep(0.5 * SLOW)
    alive(label)


def press(at, name):
    """Taps a place that is known already. A page whose values change all the time cannot be read."""
    global count
    sh(f"input tap {at[0]} {at[1]}")
    count += 1
    time.sleep(3 * SLOW)
    alive(name)


def back():
    sh("input keyevent BACK")
    time.sleep(0.5 * SLOW)


def answer_android():
    """Says yes to Android's own questions (permissions, Bluetooth), which lie over the app."""
    for _ in range(6):
        focus = sh("dumpsys window | grep mCurrentFocus")
        if APP in focus and "Application Error" not in focus:
            return
        on_top = [n for n in nodes() if n[3] not in (APP, "com.android.systemui")]
        if not on_top and "Application Error" in focus:
            time.sleep(1)
            continue
        if not on_top:
            return
        print("          Android asks: " + " | ".join(t for t, *_ in on_top)[:160], flush=True)
        for yes in ("while using the app", "allow", "yes", "ok", "open app again", "close app", "close"):
            at = next(((x, y) for t, x, y, _ in on_top if t.lower() == yes), None)
            if at:
                sh(f"input tap {at[0]} {at[1]}")
                break
        else:
            sh("input keyevent BACK")
        time.sleep(2 * SLOW)
        alive("Android's questions")


def shot(name):
    if shots:
        os.makedirs(shots, exist_ok=True)
        with open(f"{shots}/{name}.png", "wb") as f:
            f.write(adb("exec-out", "screencap", "-p", binary=True))


def step(what):
    print(f"{time.time() - start:6.0f} s  {what}", flush=True)


def launch():
    sh(f"am start -W -n {APP}/.MainActivity")


adb("install", "-r", "-g", sys.argv[1], check=True)
sh(f"pm clear {APP}; logcat -c; logcat -b crash -c; settings put global hide_error_dialogs 1; settings put system accelerometer_rotation 0; settings put system user_rotation 0")

step("first start")
launch()
see("Start here", 60)
shot("1-first-start")
tap("Try a demo car")
see("P0301", 90)
see("ABS / ESC", 60)
shot("2-car")
TAB = {t: see(t, exact=True) for t in ("Car", "Live", "Tools", "Logs")}
RIGHT = see("Report", exact=True)  # the last button of the bar at the bottom, on every page

step("car page")
tap("P0301")
see("FREEZE FRAME")
back()
tap("Car details")
see("‹ Car")
tap("‹ Car")

step("report and PDF")
tap("Report")
see("codes in", 120)
shot("3-report")
tap("Share PDF", wait=60)
time.sleep(6 * SLOW)
alive("Share PDF")
launch()
see("Share PDF", 40)
tap("‹ Car")

step("live values")
press(TAB["Live"], "Live")
shot("4-live")
press(RIGHT, "Live, large numbers")
shot("5-live-large")
press(RIGHT, "Live, as a list")
press(TAB["Tools"], "from Live to Tools")

step("another car, connected by hand")
tap("Demo", exact=False)
tap("Disconnect", scroll=True)
time.sleep(3 * SLOW)
answer_android()
tap("Without a car", exact=False, scroll=True)
tap("Demo: Genesis Coupe", scroll=True)
see("2014 Genesis", 60)
time.sleep(20 * SLOW)  # the scan
if find("Disconnect", True):
    back()
press(TAB["Tools"], "Tools")

step("every tool")
TOOLS = [
    "Misfire", "Fuel trims", "Catalyst / O2", "Sensors", "Warm-up", "Readiness", "Monitor tests", "Wheel sensor", "Wheel speeds",
    "Battery", "Turbo pull", "Track", "Capture", "Custom PIDs", "Value finder", "CAN explorer", "Terminal", "Adapter check", "Link speed",
]
for t in TOOLS:
    tap(t, scroll=True)
    time.sleep(3 * SLOW)
    alive(t)
    answer_android()
    shot("tool-" + re.sub(r"\W+", "-", t.lower()))
    print(f"          {t}", flush=True)
    # Once closes the page; with a keyboard open, twice.
    for _ in range(3):
        back()
        alive(f"leaving {t}")
        if sum(x in TOOLS for x in texts()) >= 3:
            break
    else:
        fail(f"no way back from {t}")

step("wheel speeds with the screen off")
tap("Wheel speeds", scroll=True)
time.sleep(2 * SLOW)
# After a drive with a fault it shows that result, and starts again only when told to.
if find("Start", True):
    tap("Start")
time.sleep(4 * SLOW)
service = sh(f"dumpsys activity services {APP}")
if "WheelService" not in service or "isForeground=true" not in service:
    fail("the wheel monitor has no foreground service")
sh("input keyevent HOME; input keyevent SLEEP")
time.sleep(5 * SLOW)
alive("screen off")
sh("input keyevent WAKEUP; wm dismiss-keyguard")
launch()
time.sleep(2 * SLOW)
shot("6-wheel-speeds")
back()
alive("leaving wheel speeds")

step("logs, connection page, units")
press(TAB["Logs"], "Logs")
see("OBD_", 30)
tap("Demo", exact=False)
tap("US", scroll=True)
tap("Metric", scroll=True)
back()

step("on its side, in the background, and started again by the system")
press(TAB["Car"], "Car")
for r in (1, 0):
    sh(f"settings put system user_rotation {r}")
    time.sleep(3 * SLOW)
    alive("rotation")
see("P0301", 60)
sh("input keyevent HOME")
time.sleep(2 * SLOW)
alive("background")
launch()
see("P0301", 60)
sh("input keyevent HOME")
time.sleep(2 * SLOW)
sh(f"am kill {APP}")
time.sleep(1 * SLOW)
launch()
see("Car", 60, exact=True)
time.sleep(2 * SLOW)
alive("start after the system ended it")
shot("7-again")

step("a crash on purpose: is it noticed, and offered to report?")
sh(f"am crash {APP}")
time.sleep(4 * SLOW)
if not crashes():
    fail("this tour would not notice a crash")
sh("logcat -b crash -c")
launch()
time.sleep(2 * SLOW)
answer_android()
see("The app closed unexpectedly", 40)
tap("Dismiss")

print(f"OK: {count} taps, no crash, {time.time() - start:.0f} s")
