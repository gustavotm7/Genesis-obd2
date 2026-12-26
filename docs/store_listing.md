# Google Play: drafts for the first upload

Prepared 2026-12-24. Nothing here is submitted. The store rules were read in search excerpts of Google's help pages, not
on the pages themselves, which cannot be opened from the build environment. **Check** marks what to compare in Play
Console before sending it off.

## Texts

**Name** (at most 30 characters): `OBD Bench`

**Short description** (at most 80):

> Fault codes from every ECU it can reach, live data, guided tests, PDF report.

**Full description** (at most 4,000):

> OBD Bench reads your car through an ELM327-type adapter, Bluetooth or Wi-Fi. It is made for people who work on their
> own cars or look at one before buying it.
>
> CODES FROM MORE THAN THE ENGINE
> The app looks for ABS, airbag, gearbox and the other ECUs and reads their codes too. Read one ECU, some, or all of them.
> An ECU that could not be read is shown as such, never as "no faults". After clearing, the app tells you what came back.
>
> A REPORT YOU CAN HAND OVER
> One PDF with codes, readiness, VIN check, recently cleared codes and odometer checks, for a repair or before buying.
>
> GUIDED TESTS
> Battery and charging, misfire, fuel trims, catalyst and oxygen sensors, thermostat, sensors. They tell you what to do,
> move on when the car shows it, and end with a result in plain words.
>
> LIVE DATA
> Values as a list with graphs, or in large numbers. Metric, US or UK units. Your own values with formulas.
>
> FOR PEOPLE WHO WANT TO SEE MORE
> Terminal, CAN explorer, triggered capture, the ECU's own test results (Mode 06), and a log of every command.
>
> IT ONLY READS
> The one thing the app can change is deleting fault codes, and it asks first. It cannot code or program anything.
>
> No account, no ads. Your data stays on your phone unless you share it.
>
> WHAT YOU NEED
> A car with OBD-II (US from 1996, Europe from 2001 for petrol and 2004 for diesel) and an ELM327-type adapter. Engine
> codes work on every OBD-II car. Other ECUs answer on many cars from about 2008, not on all. Cheap adapters differ; the
> app has a test that shows what yours can do.

**Category:** Auto & Vehicles. **Tags** are still to be chosen in Play Console.

## Pictures

In [store/](store), made by the store version of the app itself with the demo car ("Demo data" stays visible, so nobody takes it for a real
car). After a change of the design, make them again:

```bash
cd android && PDF_OUT="$PWD/../docs/store" ./gradlew testReleaseUnitTest \
  -Pandroid.onlyEnableUnitTestForTheTestedBuildType=false --tests '*StorePicturesTest'
```

| File | Shows | Size ([Google's rules](https://support.google.com/googleplay/android-developer/answer/9866151?hl=en)) |
|---|---|---|
| `store-1-codes` | The car page: ECUs and their codes | 1080 × 1920 |
| `store-2-report` | The report | 1080 × 1920 |
| `store-3-live` | Live data in large numbers | 1080 × 1920 |
| `store-4-tools` | The tools | 1080 × 1920 |
| `store-5-guided-test` | A guided test | 1080 × 1920 |
| `store-banner` | Feature graphic | 1024 × 500 |
| `store-icon` | App icon | 512 × 512 |

**Check:** the pictures name the Genesis Coupe. That is the demo car's name, not a claim to be from Hyundai; if you want to
be safe, leave car names out. From April 2027 Google also wants three pictures from a foldable phone.

## How Google's reviewers can test it without a car

App access → "All functions are available without special access", with this note:

> No car or adapter is needed. On the first page tap "Try a demo car". The app then shows a simulated car with faults.
> Bluetooth, location, camera and notifications are only asked for when a function needs them.

## Data safety form

"Collected" means sent off the device; data that is only processed on it does not count. A transfer that the user starts,
or agrees to after a clear question, does not count as "sharing"
([Google](https://support.google.com/googleplay/android-developer/answer/10787469?hl=en)).

| Question | Answer | Why |
|---|---|---|
| Does the app collect or share data? | Yes | Because of the next two rows |
| VIN | Collected: yes, optional, for app functionality. Shared: no | Goes to NHTSA after **Send**. **Check** which type fits; "Other info" or "Device or other IDs" are the candidates |
| Diagnostics, and device or other IDs | Collected: yes, for analytics; done by Google's ML Kit. Shared: no | Take the exact types from [ML Kit's page](https://developers.google.com/ml-kit/android-data-disclosure). **Check** |
| Location | Not collected | Stays in the log on the phone |
| Photos and videos | Not collected | The camera picture is processed on the phone and not stored |
| Files that the user shares | Not collected, not shared | The user chooses the recipient |
| Encrypted in transit | Yes | NHTSA over HTTPS |
| Can users ask for deletion? | No request needed | We hold no data. **Check** how the form wants that said |

## Foreground service: "connected device"

Play Console → App content. The matching use case is "Continuous data transfer to an external device"; Google names cars as
an example ([Google](https://support.google.com/googleplay/android-developer/answer/13392821?hl=en)).

- **What it does:** "Reads the car's four wheel speeds through the user's Bluetooth or Wi-Fi OBD adapter during a drive, to
  find a wheel sensor that drops out. The user opens the page 'Wheel speeds'; a notification with a Stop button shows the
  whole time that it runs."
- **If the system stops it:** "The fault appears only at speed and for a moment. With an interrupted recording it is missed,
  and the drive has to be repeated."
- **Video:** needed. It must show connecting to the adapter **inside the app**, then Tools → Wheel speeds, the screen off,
  the notification, and Stop. Record it in the car with the Genesis: other cars do not have this tool.

## Location

Used only while a page is open that needs it (Track, GPS calibration), and by Android 8 to 11 to find Bluetooth devices.
There is no background location. **Check** whether the newer rules on precise location ask for a statement.

## Other forms

| Form | Answer |
|---|---|
| Ads | No |
| Target age | 18 and over |
| Content rating | No violence, no user content, no purchases |
| News, health, finance, government | No |

## What only the owner can do

1. A Play developer account. A personal one needs a closed test with at least 12 people for 14 days; see
   [the plan](mvp_plan.md).
2. Name and contact address in the [privacy policy](privacy_policy.md), and a public link to it.
3. The release key in the repository's secrets, and a copy of it in a safe place.
4. Deciding about OBDb: its authors ask to be contacted before a product uses their data. The app ships none of it; users
   import the files themselves.
5. The video, and a last look at every **Check** above.
