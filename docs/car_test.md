# Car test: Genesis Coupe, 15 minutes

Everything built since build 38 has only met simulated cars. This is the list for one visit to the car, most important
first. Stop whenever you like: every line helps by itself. "As before" means as in the build you used last.

**Before you start:** install the latest build over the old one from
[the download page](https://github.com/gustavotm7/obd-bench/releases/tag/android-debug). The version is at the
bottom of the connection page (button at the top right).

## Standing, ignition on, engine off (5 min)

| # | Do | Right if |
|---|---|---|
| 1 | Open the app, let it connect | About as quick as before; the title says 2014 Genesis Coupe by itself |
| 2 | Look at the ECU tiles after the scan | The ECUs you saw before, each with a tick or a number, none with a "?" |
| 3 | Hold the **ABS / ESC** tile, then **Airbag** | The same codes as before, not "could not be read" |
| 4 | **Report**, then Share PDF | VIN right, all ECUs named, nothing you know to be wrong |
| 5 | Ignition off, wait a minute, **Scan all**; ignition on, Try again | First "The car does not answer", then it works |

## Engine running (5 min)

| # | Do | Right if |
|---|---|---|
| 6 | **Live → Large** | Values change smoothly, no gaps |
| 7 | **Tools → Battery**, and start the engine when it asks | It finishes, also if the adapter blinks while cranking |
| 8 | **Tools → Catalyst / O2**, engine warm | It moves on by itself; the result is plausible |

## A short drive (5 min, a passenger holds the phone)

| # | Do | Right if |
|---|---|---|
| 9 | **Tools → Wheel speeds** | Four similar speeds, near the speedometer; no fault unless there is one |
| 10 | Stop, look at the drive report | Top speed close to what you drove |

## Then send

- One line for each number that was not right.
- For anything wrong: connection chip → **Report a problem**, and the file it makes.
- If all is well: **Tools → Adapter check → Share car record**. It is the first real car on file, and from then on every
  build is tested against it.

Clear codes only if you want them gone.
