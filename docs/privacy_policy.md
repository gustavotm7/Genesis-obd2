# Privacy policy: OBD Bench

> **Draft, not in force.** Before publishing: fill in the three places in [brackets], have it read by someone who knows
> the law where you live, and remove this note. Everything below was checked against the app's code on 2026-12-24.

**Last changed:** [date]
**Who is responsible:** [name] · **Contact:** [e-mail address]

OBD Bench reads data from a car through an adapter. It has no accounts and no advertising, and there is no server of ours
that it talks to. What it reads stays on your phone until you delete it or share it yourself.

## What is stored on your phone

| What | Why | How long |
|---|---|---|
| Session logs: commands to the adapter and the car's replies, including the VIN and fault codes | Looking things up later, reports, finding faults in the app | Until you delete them in **Logs**, or uninstall the app |
| Positions, in the same logs | Only while you use **Track** or calibrate the speed by GPS | The same |
| The list of ECUs of a car, cleared codes, settings, your own values | So that you do not have to do it again | Until you uninstall the app or clear its data |
| Details of the last crash | So that you can send them, if you want | Until you share or dismiss them |

The app switches Android's cloud backup off for all of this.

## What leaves your phone

1. **What you share.** Reports, logs, problem reports and car records go only to whom you choose in Android's share menu.
   Problem reports and car records leave out the last six characters of the VIN; problem reports also leave out
   positions. PDF reports and logs contain them.
2. **Recalls online.** If you tap it and agree, the VIN goes to the US road safety agency NHTSA (vpic.nhtsa.dot.gov), and
   make, model and year to api.nhtsa.gov, over an encrypted connection. NHTSA also sees your IP address, as every website
   does.
3. **Reading the VIN with the camera.** Pictures are processed on the phone and not stored. The text recognition is
   Google's ML Kit, part of Google Play services. Google collects technical data about its use, such as the type of phone
   and how well it worked ([ML Kit terms](https://developers.google.com/ml-kit/terms),
   [what is collected](https://developers.google.com/ml-kit/android-data-disclosure)). Typing the VIN avoids this.
4. **Search web** opens the fault code in your browser.

## Permissions

| Permission | Used for | Without it |
|---|---|---|
| Bluetooth (Android 12 and newer) | Finding the adapter and talking to it | Only Wi-Fi adapters work |
| Location | Android 8 to 11: needed by Android to find Bluetooth devices. All versions: Track and GPS calibration, only while you use them | These functions do not work |
| Camera | Reading the VIN | Type it |
| Notifications | Showing that the wheel monitor runs with the screen off, and its warnings | It runs without them |

## Your rights

We hold no data about you, so there is nothing we could show, correct or delete. What is on your phone is in your hands:
**Logs** deletes single logs or all of them, and uninstalling the app deletes the rest.

## Children

The app is for people who work on cars. It is not directed at children.

## Changes

A new version of this text is published here with its date.
