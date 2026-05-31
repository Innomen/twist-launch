# Development log

An honest record of building Twist Launch, including the wrong turns. Kept
because the interesting part of "replicate the Moto twist gesture" turned out to
be the Android background-execution model, not the gesture math.

## Iteration 0 — scaffold (v1.0)

Decisions made up front:
- **Foreground service, not an Accessibility Service.** An a11y service can read
  sensors in the background without a wake lock, but it also grants screen-reading
  and tap-injection — the most dangerous permission on Android. Not worth it for a
  camera shortcut, especially on a GrapheneOS phone.
- **Gyroscope magnitude, not a single axis.** `|omega| = sqrt(x^2+y^2+z^2)`, count
  sharp spikes. Robust to how the phone is held; the detector (`TwistDetector.kt`)
  is pure Kotlin so the thresholds are easy to reason about.
- **Lock-screen launch** via `INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE` with a
  fallback to the non-secure action.
- Build toolchain: JDK 17, AGP 8.6.1, Gradle 8.9, compileSdk 34. The dev machine's
  default JDK was 26, too new for AGP, so the build is pinned to JDK 17.

Compiled first try. Thresholds were a pure guess (couldn't test on a physical
Pixel from the dev box), so the app shipped with a live calibration meter instead
of hard-coded numbers.

## Iteration 1 — first on-device test

Report from the Pixel 6a (GrapheneOS, Android 16):
- Twist launches the camera **only while the app is open and focused**. Back out
  and it does nothing.
- No feedback that the app (vs. coincidence) fired.

Diagnosis: since `MainActivity` never launches the camera itself, the launches
*were* the foreground service — but it died as soon as the app lost focus. Added:
- A **setup flow** (the button now requests notification permission, then the
  battery-optimization exemption dialog, with a fallback to app settings) so the
  service can survive GrapheneOS's aggressive dozing.
- A **status line** ("Background service: RUNNING · Battery exempt: yes/no").
- **Toast + vibrate** on detection.

## Iteration 2 — the real bug (v1.1)

Still only worked while focused, and now produced a crash log:

```
android.app.RemoteServiceException$ForegroundServiceDidNotStartInTimeException:
Context.startForegroundService() did not then call Service.startForeground()
```

That was the whole story. The OS starts the service and expects `startForeground()`
within ~5 seconds; we weren't guaranteeing it on every path, so Android **killed
the service**. While the app was focused it survived inside the grace window —
which is exactly why it "worked when focused" and died on backgrounding.

Two contributing bugs:
1. `startForeground()` wasn't unconditionally first in `onStartCommand`.
2. Every slider drag did `stop()` + `start()`, firing rapid `startForegroundService()`
   calls that race — a textbook trigger for this exception.

Fixes:
- Call `startForegroundCompat()` as the **first line** of `onStartCommand`, on
  every branch (including stop). Google's own recommended mitigation.
- Replaced the stop/start churn with a lightweight `ACTION_UPDATE` that re-reads
  thresholds in place without restarting the service.
- Guarded the wake lock and sensor registration against double-acquire.

## Iteration 3 — detection works everywhere; launch blocked (v1.2)

The `startForeground()` fix worked completely. On-device report: the "Twist
detected" toast now fires while backgrounded **and** while locked with the screen
off. Detection and the service are solid in every state.

New, narrower symptom: the toast fires but **the camera does not launch** when the
app isn't focused (backgrounded-unlocked, and locked-screen-off). Launches fine
while focused.

Diagnosis: **Background Activity Launch (BAL) restriction.** Since Android 10 a
non-visible app can't `startActivity()`; the system silently drops it. Toasts are
exempt, activity starts are not — which is exactly the observed split.

Fixes:
- Request **`SYSTEM_ALERT_WINDOW`** ("display over other apps"), the documented BAL
  exemption. Added to the setup chain (notifications → battery → overlay) and to
  the status line.
- Added **`TriggerActivity`**: a transparent activity with `showWhenLocked` +
  `turnScreenOn` that the service launches instead of the camera directly. It
  wakes the screen, shows over the keyguard, forwards to the secure camera, and
  finishes — handling the screen-off/locked case that a bare intent couldn't.

## Iteration 4 — GrapheneOS denies the overlay exemption

On-device result: GrapheneOS **refused to grant `SYSTEM_ALERT_WINDOW`** ("display
over other apps") at all — the BAL exemption we were counting on is simply not
available on this OS. Good datapoint: on GrapheneOS you cannot lean on overlay
permission to launch activities from the background.

Pivot (chose the least-radical option to learn what GrapheneOS *does* allow):
the **full-screen-intent notification** — the same mechanism incoming-call and
alarm apps use, which is explicitly permitted to launch an activity from the
background and over the keyguard.

- Dropped `SYSTEM_ALERT_WINDOW`; added `USE_FULL_SCREEN_INTENT`.
- On detection the service now posts a high-importance notification with
  `setFullScreenIntent(...)` pointing at `TriggerActivity` (plus a direct
  `startActivity` for the already-foreground case).
- Setup chain now requests **full-screen-intent special access** (Android 14's
  `ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT`) instead of overlay; status line
  shows `Full-screen: yes/no`.

Expected behaviour difference to verify: this should **auto-launch when locked /
screen-off** (the in-pocket case), but when the phone is unlocked and in active
use a full-screen intent legally degrades to a tap-to-open heads-up notification
rather than auto-launching.

## Iteration 5 — works (v1.4)

On-device result on the Pixel 6a / GrapheneOS: **GrapheneOS allows the
full-screen-intent grant, and the camera auto-launches on a twist when the phone
is locked / screen off.** The in-pocket case — the whole point — works.

### What the journey taught us about GrapheneOS

- Background sensor monitoring is fine *if* the work lives in a foreground service
  with a wake lock (and you don't trip the `startForeground()` deadline).
- `SYSTEM_ALERT_WINDOW` as a background-activity-launch exemption is **not
  grantable** here — don't design around it.
- The **full-screen-intent** path **is** allowed and is the correct way to launch
  an activity from the background / over the keyguard on this OS.

Five iterations, and only the first (the gesture math) was easy. Everything after
was the Android/GrapheneOS background-execution and activity-launch model.

## Iteration 6 — flashlight chop, camera picker, setup fix (v1.5)

Added a double-chop → flashlight gesture (torch via `setTorchMode`, which is *not*
an activity launch so it sidesteps the whole BAL saga), a camera-app picker, and
fixed the one-tap-per-permission setup so it auto-advances. Renamed nothing yet.

## Iteration 7 — central recognizer + rename to "Motion Actions" (v1.6)

On-device report: gestures were too sensitive and **cross-triggered** — a twist
fired the flashlight. Root cause: both detectors just counted magnitude spikes, so
any vigorous motion satisfied either, and a twist throws enough linear
acceleration to trip the chop.

Researched how Moto actually does it. Key finding, and the deflating one:
**Moto runs chop/twist on a dedicated sensor-hub coprocessor (STM32) with a
trained classifier; the thresholds live in closed firmware and are not public.**
Moto even disables the gestures on devices whose hub can't do them reliably. So
there is no constant list to copy — this is black-box hardware emulation, which is
why hand-tuned thresholds feel bad. (Research used: sign-reversal method and a
~60°/s floor from gesture-recognition literature; no Moto numbers exist.)

Rewrote detection as one **central** `GestureRecognizer` fed both sensor streams
(the only way to tell the gestures apart — two separate apps could never
coordinate): twist = alternating-sign rotation oscillation, chop = double accel
spike, each cross-gated on the other sensor being quiet, plus a shared refractory.
Renamed the app **Motion Actions** (kept the package ID so it updates in place).

## Iteration 8 — record-to-calibrate + simulator (v1.7)

Sliders are a terrible UI for a physical gesture. Added "record-to-calibrate"
(demonstrate the gesture like enrolling a fingerprint; the app derives thresholds
from your motion) and a **calibration panel that simulates** — while the app is
focused the service stands down (`suppressActions`) and shows a banner instead of
actually firing the camera/torch.

## Iteration 9 — forgiving + axis-locked; the simulator never fired (v1.8)

On-device: **the simulator never triggered**, and recording moved the sliders but
changed nothing real. Two genuine bugs:

1. **Axis flicker.** The twist detector chose its "dominant axis" *per sample*, so
   sensor noise made it hop between axes and the reversal chain reset constantly —
   it could almost never reach the required count. Fix: recording now **locks the
   axis** (`twistAxis` pref) and the runtime watches only that one.
2. **Cross-gate too tight.** A real twist throws >12 m/s² of linear acceleration,
   which tripped the "this might be a chop, abort" guard, so it silently never
   fired. Raised the ceilings to only veto on *violent* opposing motion (accel 25
   m/s², gyro 8 rad/s).

Also made it forgiving by design: defaults dropped to 2 reversals / 2.5 rad/s;
recording sets the trigger at **half** your demonstrated peak and requires **one
fewer** reversal than you showed; and the UI now displays the **actual captured
numbers** (axis, your peak, the chosen threshold) plus a live "reversals X / N
needed" readout, so it is no longer a black box.

### The honest takeaway

"Add a flashlight gesture" turned into reverse-engineering a firmware motion
classifier with no reference values, on an OS (GrapheneOS) that correctly
restricts everything a background gesture app wants to do. The twist→camera launch
(iterations 0–5) worked and was worth it. The gesture *discrimination and
sensitivity* (6–9) is the genuinely hard part, because the thing we're imitating
runs on dedicated silicon with a trained model we can't see. Android never solved
this in the framework precisely because OEMs solved it in hardware instead.
