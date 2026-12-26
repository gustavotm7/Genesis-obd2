# Testing OBD Bench

Thank you for trying the app on your car. It takes about 15 minutes. The two things that help most: **does it connect,
and is anything it says about your car wrong?**

## You need

- **A car with an OBD-II socket:** US cars from 1996; in Europe petrol cars from 2001 and diesels from 2004.
- **An ELM327-type adapter,** Bluetooth or Wi-Fi. So far only one has been tried, a Veepeak OBDCheck BLE. If yours
  does not work, that is a useful result too. Some cheap ones, often sold as "v2.1", can read the engine only. The app
  then says so.
- **A phone with Android 8 or newer.**

## Install

1. On the phone, open [OBDBench.apk](https://github.com/gustavotm7/obd-bench/releases/download/android-release/OBDBench.apk).
2. Android asks whether your browser may install apps. Allow it, and tap Install.

A newer version installs over the old one and keeps your settings.

## Connect

1. Plug the adapter in and switch the **ignition on**. The engine can stay off.
2. Open the app, tap **Connect**, allow Bluetooth, and tap your adapter in the list. If Android asks for a PIN, it is
   usually 1234 or 0000. For a Wi-Fi adapter, first join its network in Android's settings.
3. The app reads the car by itself. The first time can take half a minute.

mph, °F, psi and hp: tap the button at the top right, then **Units**.

No car at hand? **Try a demo car** on the first page.

## Please try

1. **Car:** are the VIN, the list of ECUs and the codes right?
2. **Report,** at the bottom of that page: look through it, then Share PDF.
3. **Live → Large** on a drive, with a passenger holding the phone.
4. **Tools:** one test that suits your car. Battery works on every car.

Clear codes only if you want them gone. It also resets the car's own emission checks, and until they have run again the
car may not pass an inspection.

## Please tell

Copy this and fill it in:

```
Car (make, model, year, engine):
Adapter (name on it):
Connected on the first try?
Anything it said that is wrong?
One thing that annoyed you:
```

**Something went wrong?** Button at the top right → **Report a problem**. Write what happened and send the file to the
person who invited you.

**Want your car supported better?** Tools → **Adapter check** → **Share car record**. It lists what the ECUs answered.

## What the app does to the car

It reads. The one thing it can change is deleting fault codes, and it asks first. It cannot program, code or move
anything; such commands are blocked in the app.

## What leaves your phone

Only what you share yourself. There is no account and no advertising, and the app sends nothing about you or your car
by itself.

- **Problem report:** what you wrote, the phone model, the adapter, and the last commands and replies; without your
  position and without the last 6 characters of the VIN.
- **Car record:** the adapter and what the ECUs answered, also without those 6 characters.
- **The PDF report and the log files** contain the whole VIN, and logs of a drive your position. They are meant for you.
- **Recalls online** (Car details) sends the VIN to the US road safety agency NHTSA, after asking you once.
- **Reading the VIN with the camera** uses Google's text recognition. The picture stays on the phone, but Google
  collects technical data about the use of its software ([Google's terms](https://developers.google.com/ml-kit/terms)).

## Known limits

- Every OBD-II car gives engine codes. ABS, airbag and other ECUs answer on many cars from about 2008, not on all.
- Values marked ≈ are calculated, such as power. Use them to compare, not as a measurement.
- The app is in English only.
