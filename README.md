# Twist Launch

Wrist-twist to launch the camera, for GrapheneOS and stock Android. A small,
source-available recreation of the Motorola "double twist" camera gesture.

There is no maintained open-source app that does specifically this, so this is a
from-scratch build: a foreground service watches the gyroscope, detects a double
wrist-twist, and fires a camera intent (the secure variant, so it works from the
lock screen).

## Why a foreground service, not an Accessibility Service

Detecting a twist while the phone is in your pocket means reading the gyroscope
with the screen off. On Android 12+ and especially on GrapheneOS, background
sensor delivery is heavily restricted, so the options are a foreground service or
an Accessibility Service.

This uses a **foreground service** (a persistent low-priority notification plus a
partial wake lock). An Accessibility Service could avoid the wake lock, but it
also grants the app the ability to read your screen and inject taps — the most
dangerous permission on Android, and not a trade worth making for a camera
shortcut. The foreground service asks for nothing scary; everything it does is in
`TwistService.kt`.

## How detection works

`TwistDetector.kt` is pure Kotlin with no Android dependencies. It tracks the
magnitude of angular velocity, `|omega| = sqrt(x^2+y^2+z^2)` in rad/s, and counts
sharp spikes above a threshold (with a refractory gap so one flick is one spike).
When `peakCount` spikes land inside `windowMs`, it fires once.

Using magnitude rather than a single axis makes it robust to how the phone is
held. The exact numbers depend on how hard *you* flick your wrist, so they are
all tunable in the app.

## Calibrating (read this — it matters)

I could not test this on a physical Pixel, so the default thresholds are a
starting guess. Open the app and use the **live calibration** screen:

1. Watch the **Gyro magnitude** readout while the phone rests and while you walk —
   note the noise floor.
2. Flick your wrist as you would to launch the camera; note the peak.
3. Set **Peak threshold** between those two (default 6.0 rad/s).
4. Confirm "Double-twist: DETECTED ✓" flashes when you do the gesture.
5. Toggle **Enable** on. The detector now runs in the background.

`Gesture window` is how long the two twists may span; `Twists required` is the
spike count (2 = double twist).

## GrapheneOS notes

- GrapheneOS already supports **double-press power** to launch the camera. This
  adds the wrist-twist on top; it does not replace that.
- For screen-off / in-pocket detection, keep **Hold wake lock** on and exempt the
  app from battery optimization (Settings → Apps → Twist Launch → Battery →
  Unrestricted). Without that the service will be dozed and miss the gesture.
- The wake lock costs battery. If you only want the gesture while the screen is
  on, turn the wake lock off.
- Auto-start on boot is attempted but the platform may refuse to start a
  background foreground service after a reboot; if so, open the app once to
  re-arm.

## Building

CI builds the APK on every push (`.github/workflows/build.yml`) and uploads it as
an artifact. To build locally:

```sh
JAVA_HOME=/path/to/jdk17 ./gradlew assembleDebug
# APK at app/build/outputs/apk/debug/app-debug.apk
```

Requires JDK 17 and an Android SDK with platform 34 and build-tools 35.

## Status

**Working** on a Pixel 6a running GrapheneOS (Android 16): a double wrist-twist
launches the camera, including with the phone locked and the screen off. See
[DEVLOG.md](DEVLOG.md) for the build history, including why the launch goes through
a full-screen-intent notification rather than the overlay/`SYSTEM_ALERT_WINDOW`
route (GrapheneOS won't grant that one).

Gesture thresholds may still want per-person calibration via the in-app meter.
Bug reports from other hardware welcome.

### First-run setup

1. Open the app and tap **Set up background detection**. Grant the
   **full-screen-intent** access (this is what lets the camera launch from the
   lock screen) and the **battery** exemption.
2. Tick **Enable**. Confirm the status line reads
   `Service: RUNNING · Battery exempt: yes · Full-screen: yes`.
3. Twist. (On GrapheneOS the auto-launch fires when locked / screen-off; when the
   phone is unlocked and in active use, a full-screen intent surfaces as a
   tap-to-open notification by design.)

## License

Source-available, all rights reserved. See [LICENSE](LICENSE).
