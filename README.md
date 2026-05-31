# Motion Actions

Motorola-style motion gestures for GrapheneOS and stock Android, built from
scratch because no maintained open-source app does this:

- **Double wrist-twist → launch the camera** (works from the lock screen / screen
  off, in your pocket).
- **Double chop → toggle the flashlight.**

A foreground service watches the gyroscope and the linear accelerometer; a single
central recognizer tells the two gestures apart and triggers the action.

> Formerly "Twist Launch" — renamed once it grew the flashlight gesture. The
> package ID is unchanged so it updates in place.

## Why a foreground service, not an Accessibility Service

Detecting a gesture while the phone is in your pocket means reading the sensors
with the screen off. On Android 12+ and especially GrapheneOS, background sensor
delivery is heavily restricted, so the realistic options are a foreground service
or an Accessibility Service.

This uses a **foreground service** (a persistent low-priority notification plus a
partial wake lock). An Accessibility Service could avoid the wake lock, but it
also grants the app the ability to read your screen and inject taps — the most
dangerous permission on Android, and not a trade worth making for a camera
shortcut. The foreground service asks for nothing scary.

## How detection works

`GestureRecognizer.kt` is pure Kotlin (no Android deps, so it's testable) and is
fed *both* sensor streams so it can discriminate — something two separate apps
could never coordinate:

- **Twist** is an *oscillation*: the gyroscope on one locked axis must swing
  through several **alternating-sign** peaks (rotate one way, back, …) within a
  window. A single jerk or general shaking has no clean alternation and is
  rejected. Cross-gated on linear acceleration staying low.
- **Chop** is two sharp linear-acceleration spikes within a window, cross-gated on
  rotation staying low.
- A shared refractory means whichever fires suppresses the other, so one motion
  never triggers both.

The flashlight is toggled with `setTorchMode` (not an activity launch), so it
works regardless of lock state. The camera goes through a full-screen-intent
notification + a transparent `TriggerActivity` — see [DEVLOG.md](DEVLOG.md) for
why that, and not the overlay/`SYSTEM_ALERT_WINDOW` route (GrapheneOS won't grant
that one).

## Calibrating: record the gesture, don't fiddle sliders

Open the app's **Calibration** panel. Nothing actually fires here — results are
*simulated* (a banner) so you can dial it in safely while the screen is on.

1. Tap **● Record twist**, perform your wrist twist once, tap **■ Stop & save**.
   The app locks the axis and derives the threshold/strictness from *your* motion
   (it shows you the actual numbers it measured).
2. Twist again and watch **Twist reversals: X / N needed** climb; when it hits N
   the **📷 CAMERA (simulated)** banner flashes.
3. Same with **● Record chop** for the flashlight.
4. Tick **Enable**, then leave the app — now the gestures fire for real.

The sliders still exist under **Advanced**, auto-filled by recording, if you want
to nudge anything.

## GrapheneOS notes

- GrapheneOS already supports **double-press power** for the camera; this adds the
  wrist-twist and chop on top.
- For screen-off / in-pocket detection, run **Set up background detection** to
  grant the full-screen-intent access and the battery-optimization exemption, and
  keep the wake lock on. Without the exemption the service gets dozed.
- The wake lock costs battery; turn it off if you only want gestures while the
  screen is on.
- `SYSTEM_ALERT_WINDOW` (overlay) is **not** grantable on GrapheneOS — the camera
  launch deliberately doesn't depend on it.

## Building

CI builds the APK on every push (`.github/workflows/build.yml`) and uploads it as
an artifact; releases carry a prebuilt APK. To build locally:

```sh
JAVA_HOME=/path/to/jdk17 ./gradlew assembleDebug
# APK at app/build/outputs/apk/debug/app-debug.apk
```

Requires JDK 17 and an Android SDK with platform 34 and build-tools 35.

## Status

**Working** on a Pixel 6a running GrapheneOS (Android 16). The twist→camera launch
is solid; gesture sensitivity is tunable by recording. The honest story of how
hard the *discrimination* was (it imitates a firmware motion classifier with no
public reference values) is in [DEVLOG.md](DEVLOG.md).

## License

GNU Affero General Public License v3.0 or later — see [LICENSE](LICENSE).

Copyright (C) 2026 Brandon Sergent.

This program is free software: you can redistribute it and/or modify it under the
terms of the AGPL as published by the Free Software Foundation, either version 3
of the License, or (at your option) any later version. It is distributed in the
hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied
warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
