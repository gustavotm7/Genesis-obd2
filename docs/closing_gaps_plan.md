# Plan: closing the gaps to a professional scanner

Written 2026-12-23. Follows `mvp_plan.md` (the first public version) and sets the order for what is
left of `pro_features_plan.md` (phases 6 to 9, which hold the technical detail).

**Status, 2026-12-23:** steps 1, 2 and 5 are built, and so is the recorder and player part of step 8. All of
it is tested on simulated cars only. Next is step 3, car session 1.

## The goal

Not "everything a dealer tool does". The goal is: **on the cars we support, a home mechanic only needs
another tool for coding and programming.** Three gaps stand in the way, closed in this order because
each one feeds the next.

| Gap | Now | Closed when |
|---|---|---|
| 1. Proven coverage | 1 car, 1 adapter | 10 cars of 5 makes on record; on CAN cars the app finds at least 80 % of the modules a professional tool finds; no false statement |
| 2. Maker-specific data | You add values one by one | On the Genesis, 20 maker values confirmed on the car, including steering angle and brake switch |
| 3. Active tests and service functions | None | On the Genesis, 3 functions work, each learned from a real tool and repeated 3 times without a problem |

## Gap 1: proven coverage

The code can already talk to many cars. What is missing is evidence, and a way to keep it.

1. **Car record (app).** After a scan, one tap makes a file: make and year from the VIN (without its
   serial part), adapter, protocol, each module that answered and what it supports. It builds on
   "Report a problem", with the same privacy rules, and is shared only by the user.
2. **Every car becomes a test.** Each record is added to the repo as a simulated car. A change that
   would break a Honda is then caught on GitHub, before anyone drives.
3. **Coverage table** in `docs/`: car, adapter, modules found, what was missing. It is also the honest
   answer to "does it work on my car?".
4. **Adapter check (app).** ELM327 clones differ. A short test tells the user what theirs cannot do
   (long replies, 29-bit, filters), so an adapter fault is not reported as a car fault.
5. **Compare with a professional tool** on the same car, same day: modules found and codes read. This
   is the only real measure of coverage. Do it on at least 3 cars.

**Limits to accept**

- **Cars before about 2008:** many use K-line, where the other modules speak maker-specific protocols.
  The S2000 and the E46 stay engine-only with this adapter; EdiabasLib lists the ELM327 as
  [not supporting](https://uholeschak.github.io/ediabaslib/docs/AdapterTypes.html) the E46's DS2.
- **FA5 Civic Si:** engine data should work. ABS and airbag may not be reachable; forum evidence is weak
  and points both ways, so the car decides.

## Gap 2: maker-specific data

Two sources, one rule: **a value from anywhere is a candidate until it is confirmed on a car.**

1. **Import public data.** [OBDb](https://github.com/OBDb) publishes maker-specific values per model. Its
   **Hyundai Genesis Coupe file is empty.** The file for the whole Hyundai make has 1,592 values in 150
   requests, with no model years, and all of it is still marked as to be confirmed. It includes wheel
   speeds, steering angle and brake switch, but nothing says that a BK2 answers any of them. The app
   therefore asks the car first and shows only what answers. The Honda Civic file:
   - All 266 requests are short service-22 reads, which the app already allows and the adapter can send.
   - It is thin for older cars. For a 2008 Civic it offers 286 values, and all but 26 are marked as
     still to be confirmed. For 2018 it is 116 of 265.
2. **Learn the rest on the car** (phase 6). The app reads a module's data blocks, then says "turn the
   wheel left", "press the brake", and ranks the bytes that changed. The ranking exists already for
   broadcast CAN data. Reading only, standing still, one module at a time.
3. **Check against what is known.** Coolant, rpm, speed and battery voltage exist as standard values, so
   the app can compare and suggest the scaling of an unknown byte.
4. **Show the confidence** next to each value: *confirmed on this car*, *reported by others*, *guess*.
   Only confirmed values may be used in a verdict or a PDF.

**First targets on the Genesis:** steering angle, brake switch (your C1513), the ESC's own wheel speeds
(your C1207), yaw and lateral G; then boost target, wastegate duty and knock.

**Licence:** OBDb data is CC BY-SA 4.0: credit is required, and changed versions of the data must be
shared under the same licence. Its authors also ask anyone shipping a product with it to
**contact them first**. Until that is done, users import the file themselves and it is not built in.

## Gap 3: active tests and service functions

These move real parts, so the method matters more than the speed. **Never by guessing**: every byte
comes from recording a real tool doing that job on that car.

1. **Find a tool that really does it on a BK2.** Do not buy on the product page. One Genesis Coupe owner
   [reports](https://www.gencoupe.com/threads/changed-the-master-cylinder-out-today.786463/) that an
   Autel MP808 offers ABS bleeding but cannot connect to the ABS unit. Borrow, rent or visit a shop
   first. Hyundai's own GDS is the safe reference.
2. **Try the recording setup.** OBD Y-splitter, tool on one side, our adapter listening on the other.
   Unknown: whether this clone can hear request and reply together without losing data. If it cannot,
   an OBDLink (STN) adapter is the fallback.
3. **Recorder, then player (app).** A recording becomes a readable script: exact bytes, expected
   replies, preconditions, stop steps, time limit. It runs against a simulated ESC first, including
   lost link and missing reply. **Built.** The player refuses every real car, and there is no setting to
   change that: playing on a car is a separate decision, made with a real recording on the table.
4. **Enable one function at a time**, least risk first:
   1. a harmless recorded read, to prove the player;
   2. cooling fan test, if the tool offers it;
   3. steering angle calibration;
   4. ABS bleeding, last, because a mistake affects the brakes.

**Safety**

- The terminal stays read-only. Only a reviewed script can send these commands, byte for byte.
- A script runs only when the VIN and the module's own identification match the car it was learned on.
- Standstill, battery voltage and engine state are checked before and during. Stop is always on screen.
- A function that needs security access (service 27) is dropped, not worked around.
- **This stays out of the public version** until a function has worked on several cars of the same model.

## Order of work

| Step | What | Who | Go on when |
|---|---|---|---|
| 1 ✓ | Car record, adapter check, simulated cars from records | Claude | Built; the first real record comes from step 3 |
| 2 ✓ | OBDb import with confidence labels; check the Genesis Coupe data | Claude | Built; values show in Live, marked "not confirmed" |
| 3 | **Car session 1:** 10-minute check, car record, confirm the imported values | You, about one visit to the car | We know which values are right |
| 4 | Beta round B: 3 to 5 people send car records | You and testers | 5 cars on record |
| 5 ✓ | Data-block learning tool (Tools → Value finder) | Claude | Built; works on the demo car |
| 6 | **Car session 2:** steering, brake and boost values | You | Gap 2 target met |
| 7 | **Tool session:** compare coverage, record functions through the splitter | You, with a borrowed or shop tool | At least one clean recording |
| 8 | Player on the simulated ESC (✓ built), then the first function on the car | Both | Gap 3 target met |

Step 7 does two jobs at once (gap 1 comparison and gap 3
recordings), so it is worth waiting for a tool that is known to work on a BK2.

**If something fails:** each gap stands alone. If no tool can be recorded, gap 3 stops and the app is
still a better diagnostic tool from gaps 1 and 2.

## Not worth chasing

- **Coding, programming, keys:** proprietary security, and a dropped Bluetooth link can ruin a module.
- **Every make:** deep support for a few models beats thin support for all.
- **Wiring diagrams and repair manuals:** licensed content. Link to them instead.

## Decisions for the owner

1. **Active tests change the original rule** of this project ("anything that writes to a module" is out
   of scope, except clearing codes). Gap 3 needs that rule changed, for a private build only. Gaps 1
   and 2 do not.
2. Contacting OBDb before a public version uses their data.
3. Which tool to borrow for step 7, and a Y-splitter. Buy neither before step 6 is done.
