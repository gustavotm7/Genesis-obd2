# MVP plan: OBD Bench in the hands of real people

Written 2026-12-23, after a full review of the app. The Play Store is the reference for "good enough
for strangers"; store paperwork is left for later.

## The MVP in one sentence

Plug a cheap ELM327 adapter into almost any car, and within a minute know what is wrong with it,
with an answer you can trust and hand to someone else.

**Who it is for:** people who work on their own cars or inspect cars before buying. Not beginners;
they know what a fault code is, but they do not know this app.

**The three jobs that must work every time**

1. Connect and read every system the adapter can reach.
2. The report, for the owner or before buying a car, as a PDF.
3. Clear codes and see whether they come back.

Live data and the fault workflows support these. Everything else (track mode, CAN explorer, wheel
monitor, custom PIDs, terminal) stays in the app but does not hold up a release.

## What the review found

| Finding | Why it matters | State |
|---|---|---|
| Systems that did not answer counted as "no codes"; unread readiness counted as "complete" | A buyer could be told a faulty car is clean | Fixed |
| A second car could show the first car's VIN and codes | Wrong car in the report | Fixed |
| "Not tested yet" UDS codes listed as faults; Hyundai code texts shown on other makes | False alarms, wrong descriptions | Fixed |
| Modules that ask for more time ("response pending") counted as a refusal | Codes missed on newer cars | Fixed |
| Stop in the middle of a command shifted every later reply by one | Wrong values under the right names | Fixed |
| Cancel did nothing while the Bluetooth link was opening | App looks frozen | Fixed |
| One 1100-line class ran everything; three copies of the live-data loop | Each fix risked breaking something else | Fixed: one controller per area |
| No first-run guidance, no crash record, no way to report a problem or delete logs | Testers give up silently | Fixed |
| Damaged replies from cheap adapters were taken as they came: 93 false statements in a simulation of nine kinds of faults | ABS "no codes" although it had one, ECUs left out | Fixed, and tested on every push |
| A damaged line looked like a wheel that stands still; one lost character could turn a read into "clear codes" | False wheel faults; codes erased without a yes | Fixed, and tested on every push |
| An adapter that lacks a command: "the car does not answer", or ABS and airbag missing without a word | Wrong advice; a car called clean after reading the engine only | Fixed: worked around, or said |
| Tested on one car and one adapter only | The biggest open risk | **The beta is for this** |

## Release gates

A build goes to testers only when all of these hold:

- Unit, demo-car and screen tests pass, and lint has no errors (CI, every push).
- The **release** build (not only the debug one) has been through the 10-minute check below on a phone. The part
  without a car is done by the [tour](../android/README.md) on every push, on Android 8 and 14.
- No open bug where the app says something false about a car. These block a release; missing
  features and looks do not.

**10-minute check, on a real car with the release build**

1. Fresh install: start card → Connect → allow Bluetooth → adapter found → connected.
2. Every ECU read by itself; the number of ECUs is plausible; the VIN is right. Then hold the ABS tile: only
   ABS is read.
3. Ignition off, reconnect: the app says the car does not answer. Ignition on, Try again: works.
4. Pull the adapter out during a scan: a clear message, and reconnecting works.
5. Report: type the odometer; share the PDF; open it.
6. Live data for one minute; leave the app and come back.
7. Connection chip → Report a problem → read the file: no full VIN, no position.

## Beta in three rounds

| Round | Who | Goal | Move on when |
|---|---|---|---|
| **A: you** | You, 2 or 3 different cars | The 10-minute check passes on each | No false statement on any car |
| **B: people you know** | 3 to 5 people, their own adapters and cars, signed APK from GitHub | Can they do job 1 without help? | 4 of 5 connect on the first try; every problem has a report |
| **C: store test** | 12 or more, Play closed test | Many adapters and makes | 14 days, no blocker open, at least 10 different cars scanned |

Round C has a fixed rule: a personal Play account created after 13 November 2023 needs a closed test
with **at least 12 testers opted in for 14 days in a row** before it can publish
([Google's help page](https://support.google.com/googleplay/android-developer/answer/14151465)).
Recruit 15 to 20, as some will drop out. Rounds A and B do not need a Play account. Play's *internal*
test (up to 100 people, no waiting) is an alternative to sending APKs in round B
([help page](https://support.google.com/googleplay/android-developer/answer/9845334)).

**What to ask each tester**, nothing more: car (make, model, year), adapter name, did it connect on
the first try, was anything it said wrong, one thing that annoyed you. For any problem: Connection →
Report a problem. All of it is in the [tester guide](tester_guide.md). To forward with the link:

> I'm building an app that reads the fault codes of a car, all ECUs and not only the engine. It needs a Bluetooth or
> Wi-Fi OBD adapter and an Android phone. Would you try it on your car? 15 minutes. It only reads, no account, no ads.
> How it works: https://github.com/gustavotm7/obd-bench/blob/main/docs/tester_guide.md

**What to measure** (by hand, in a table; the app sends nothing by itself): share of testers who
connect on the first try, cars where the protocol was found, modules found per make, false statements
(target: zero), crashes.

## Not in the MVP, on purpose

- Coding, actuator tests, service functions: need other hardware and carry real risk.
- Accounts, cloud sync, analytics, ads, payments.
- Track mode beyond what is there.
- Brand code databases inside the app (licensing). Users can import their own list.

## Next, in this order

1. Whatever rounds A and B show. Real cars outrank everything below. Round A starts with the
   [car test](car_test.md), 15 minutes.
2. ~~Imperial units (mph, °F, psi) and hp, before testers in the US or UK join.~~ Done: Connection → Units.
3. Translations: move the texts to string resources first; Portuguese is the likely first one.
4. The gaps to a professional scanner: [`closing_gaps_plan.md`](closing_gaps_plan.md).
5. Store paperwork. Drafts are ready: [privacy policy](privacy_policy.md), and
   [texts, data-safety form and declarations](store_listing.md). Pictures: [store/](store). Open: the video,
   and what only the owner can fill in.

## Decisions only the owner can make

- The four release-key secrets in GitHub: without them no signed build for testers exists.
- Who the first 3 to 5 testers are.
- Where reports go (an e-mail address or a chat group). The app opens the share sheet and does not
  contain an address.
- Before the first store upload: the application ID `io.github.gustavotm7.obd` can never change after it.
