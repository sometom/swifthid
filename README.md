# SwiftHID

**SwiftHID** is an ultra-lightweight, offline, low-latency Android Bluetooth HID Mouse & Media Volume Remote built with Kotlin, pure Android 9+ (`minSdk = 28`) framework Views (`android.app.Activity` + XML, zero AndroidX/Coroutines/ViewBinding/Compose/Material overhead), Android 12+ system Dynamic Color, and Android's `BluetoothHidDevice` API.

## Features

- **Two-Screen One-Handed Flow**:
  - **Connect Screen**: Handles Android 12+ Bluetooth runtime permissions (`BLUETOOTH_CONNECT`, `BLUETOOTH_ADVERTISE`), Bluetooth enable prompts, 120-second discoverability, quick access to system Bluetooth Settings, Windows pairing guidance, and a 1-tap list of bonded PCs/devices (prioritizing the last-connected host).
  - **Mouse Control Screen**: Automatically opens upon connection with a slim status header, upper trackpad box, and a symmetric 5-button lower thumb pad. Pressing **Back** disconnects back to the Connect screen, and closing the app disconnects automatically.
- **Lock-Screen Resume & Battery-Friendly Sleep**: Allows normal system display timeout (`keepScreenOn` is off) and keeps the Bluetooth HID link active when the screen turns off (releasing any held inputs on pause). While connected, the Mouse Control screen displays above the lock screen (like Waze, using `singleTask`, manifest `showWhenLocked`, `setShowWhenLocked`, and `FLAG_SHOW_WHEN_LOCKED`) so waking a closed phone resumes control immediately without unlocking.
- **Trackpad Gestures (`TrackpadView`)**:
  - Single-finger swipe for cursor movement with speed-adaptive acceleration.
  - Single tap for Left mouse click.
  - Long-press-and-hold for Left mouse button drag lock.
  - Two-finger vertical swipe for scrolling and two-finger tap for right click.
- **5-Button Lower Pad**:
  - **Scroll Up / Scroll Down / Scroll Left / Scroll Right**: Single step on tap, smooth continuous auto-repeat when held (`AC Pan` horizontal scroll + standard vertical wheel).
  - **Middle Button (`Right Click`)**: Single tap or press-and-hold sends Right mouse button; **double tap** sends HID Media Play/Pause (`0xCD`) without triggering a stray right click.
- **Physical Volume Button Forwarding**: When connected, pressing the phone's hardware Volume Up / Volume Down buttons sends HID Consumer Control volume commands (`0xE9` / `0xEA`, Report ID `2`) to the connected Windows PC or Android host without altering the phone's local media/ringer volume.
- **Windows 10/11 & Android HID Compatibility**: Uses `SUBCLASS1_MOUSE` with explicit Report ID framing (`Report ID 1` 5-byte mouse + AC Pan, `Report ID 2` 1-byte consumer Volume + Play/Pause), `null` L2CAP QoS parameters (avoiding Windows FlowSpec rejections), `DEVICE_TYPE_LE` filtering (so BLE-only Phone Link/Swift Pair bonds don't masquerade as Classic HID hosts), strict `onGetReport` / `onSetProtocol` (Report & Boot protocol) / `onVirtualCableUnplug` handling, and clear Windows 11 (`Bluetooth devices discovery = Advanced`) re-pairing guidance.
- **Tiny Footprint & 100% Offline**: No `INTERNET` permission, no Firebase/Google Services, no AndroidX/Coroutines/ViewBinding/Material/Compose bloat, system typography + vector adaptive icon, and R8 code/resource shrinking enabled on both debug and release builds.

---

## Prompt to Recreate This Project

Copy and paste the prompt below into Google AI Studio or an Android coding agent to recreate **SwiftHID** from scratch:

```text
Build "SwiftHID", an offline, ultra-small, and fast native Android app (minSdk 28 / Android 9+) in Kotlin using pure Android framework APIs (`android.app.Activity`, `Application`, `Handler`, `LinearLayout`, `FrameLayout`, `Button`, `ImageButton`, `ViewFlipper` — zero AndroidX/Jetpack, zero Kotlin Coroutines, zero ViewBinding, zero Material/AppCompat/ConstraintLayout/Compose, zero Firebase/networking/INTERNET permission) that turns the phone into a Bluetooth Classic HID Mouse + Volume Remote compatible with both Windows 10/11 PCs and Android hosts.

### 1. App Identity, Stack & Visual Design
- App name: "SwiftHID" (`minSdk = 28`, portrait-locked, edge-to-edge with native `WindowInsets` padding).
- Architecture: Pure framework `MainActivity` (`android.app.Activity` + `findViewById` + `Handler`) backed by `SwiftHidApplication` holding the `BluetoothHidMouseController` + `SharedPreferences` across configuration changes and screen locks.
- Styling: Keep APK size tiny using `android:Theme.Material.Light.NoActionBar` / `values-night` `android:Theme.Material.NoActionBar`, custom semantic theme attributes in `attrs.xml`, Material 3 fallback colors in `values`/`values-night`, and native Android 12+ Dynamic Color in `values-v31`/`values-night-v31` using `@android:color/system_accent1_*` and `@android:color/system_neutral1_*`. Style cards and buttons with lightweight XML `<ripple>` + `<shape>` rounded drawables (`bg_card_high`, `bg_card_outlined`, `bg_card_clickable`, `bg_button_tonal`, `bg_button_primary_tonal`, `bg_button_outlined`). Use built-in system fonts (`sans-serif-medium` for titles/buttons, `sans-serif` for body text) and a custom vector adaptive launcher icon (`ic_launcher_foreground.xml` + gradient `ic_launcher_background.xml` + quantized `PNG8` fallbacks). Enable R8 (`isMinifyEnabled = true`, `isShrinkResources = true`) on both `debug` and `release`, and exclude Kotlin/coroutines metadata resources in `packaging`.
- Minimum touch target size of 48dp across all buttons and interactive rows.

### 2. Two-Screen One-Handed Flow (`ViewFlipper` in `activity_main.xml`)
- **Screen 1 (Connect Screen — shown at launch and whenever disconnected):**
  - Top status card with colored status dot, title, subtitle, and contextual action button (Grant Permission / Enable Bluetooth / Cancel while connecting).
  - Outlined tip card explaining Windows 10/11 pairing: set Windows 11 *Bluetooth devices discovery* to **Advanced**, remove old pairings on both PC & Phone, tap **Discoverable (120s)**, and pair from Windows Bluetooth Settings.
  - Scrollable list of Classic/Dual bonded devices (`hostName`, MAC address, category icon for Computer vs. Phone/Tablet vs. Other, and "Last used" badge sorted first; filter out `DEVICE_TYPE_LE` BLE-only bonds) for 1-tap connection.
  - Bottom action bar with **Make Discoverable** (120s) and **Bluetooth Settings** buttons.
- **Screen 2 (Mouse Control Screen — auto-switches when `ConnectionState.Connected`, Back button or closing the app disconnects):**
  - Slim top header with active indicator dot, connected host name, and `"2× Right = Play/Pause · Volume = Host · Back disconnects"` subtitle (no Disconnect button).
  - Allow normal system screen timeout (do not force `keepScreenOn`). Keep the HID link connected when the screen turns off/locks (releasing any held buttons/keys in `onPause()`), configure `MainActivity` with `launchMode="singleTask"`, `showWhenLocked="true"`, and non-theme `configChanges`, and dynamically sync `setShowWhenLocked(isConnected)` + `FLAG_SHOW_WHEN_LOCKED` across lifecycle/state changes **only while connected** so waking a closed screen opens the remote immediately over the lock screen like Waze without unlocking.
  - **Upper Box (~54% height): Custom `TrackpadView`** with rounded border, subtle dot-grid background, active finger radial glow, and tap ripple:
    - Single-finger movement with speed-adaptive acceleration tuned for one-handed thumb sweeps.
    - Single tap = Left mouse click.
    - Long-press-and-hold (~350–400ms stationary hold) = Left mouse drag lock (holds Left button until finger lifts; show a visible "Drag active" chip while active).
    - Also support two-finger vertical scroll and two-finger tap right-click.
  - **Lower Half (~46% height): Symmetric 5-Button Compass Pad** for centered one-handed thumb use:
    - Top full-width row: **Scroll Up**
    - Middle 3-button row: **Scroll Left** | **Right Click** (single tap sends Right click after the double-tap window, press-and-hold holds Right mouse button, **double tap** sends HID Media Play/Pause `0xCD` without firing a stray Right click) | **Scroll Right**
    - Bottom full-width row: **Scroll Down**
    - All 4 scroll buttons trigger 1 step immediately on press and auto-repeat smoothly while held (210ms initial delay, 55ms repeat interval).

### 3. Physical Volume Buttons
- When connected on Screen 2, intercept hardware `KEYCODE_VOLUME_UP` and `KEYCODE_VOLUME_DOWN` in `onKeyDown`/`onKeyUp` (returning `true` so local phone volume does not change) and send HID Consumer Control press/release reports to the connected host.
- Release all held mouse buttons and consumer keys automatically on `onPause()` and on disconnect, while preserving the active Bluetooth HID session across screen locks.

### 4. Bluetooth HID Descriptor & Windows 10/11 Compatibility (`BluetoothHidDevice`, API 28+)
- Manifest permissions: `BLUETOOTH` & `BLUETOOTH_ADMIN` (`maxSdkVersion="30"`), `BLUETOOTH_CONNECT`, `BLUETOOTH_ADVERTISE`, and `<uses-feature android:name="android.hardware.bluetooth" android:required="false" />`.
- Register SDP with `BluetoothHidDevice.SUBCLASS1_MOUSE` and `inQos = null, outQos = null` (do not send strict L2CAP FlowSpec QoS parameters that Windows Bluetooth adapters reject).
- Use a multi-collection HID Report Descriptor:
  - **Report ID 1 (5-byte Mouse Report)**: Byte 0 = 3 buttons (Left, Right, Middle) + 5 padding bits; Byte 1 = Relative X (-127..127); Byte 2 = Relative Y (-127..127); Byte 3 = Vertical Wheel (-127..127); Byte 4 = Horizontal Scroll `AC Pan` (`0x0C / 0x0238`, -127..127).
  - **Report ID 2 (1-byte Consumer Control Report)**: Bit 0 = Volume Increment (`0xE9`), Bit 1 = Volume Decrement (`0xEA`), Bit 2 = Play/Pause (`0xCD`), Bits 3..7 = padding.
- Implement `HidReportAccumulator` to preserve fractional pointer/scroll deltas without drift and chunk movements >127 across consecutive reports.
- In `BluetoothHidDevice.Callback`:
  - Send report payloads to `sendReport(host, reportId, payload)` **without** duplicating the `reportId` byte inside `payload`.
  - Support `onSetProtocol` (Report Mode vs. 3-byte Boot Mouse Mode).
  - Strictly implement `onGetReport`: reject non-`REPORT_TYPE_INPUT` with `ERROR_RSP_UNSUPPORTED_REQ`, reply per requested `Report ID` (`1`, `0`, `2`) or Boot mode, and return `ERROR_RSP_INVALID_RPT_ID` for unknown IDs.
  - Handle `onVirtualCableUnplug`, filter out `DEVICE_TYPE_LE` bonds, resync active `connectedDevices` on resume, and detect failed `STATE_CONNECTING -> STATE_DISCONNECTED` handshakes to surface Windows 11 re-pairing guidance.

### 5. Unit Tests & GitHub Actions CI
- Add JUnit + Robolectric tests verifying HID report descriptor framing, 5-byte mouse + AC Pan encoding, 3-byte Boot mode encoding, 1-byte Consumer Volume + Play/Pause (`0xCD`) encoding, delta accumulation/chunking, long-press-and-hold drag on `TrackpadView`, and the two-screen `MainActivity` layout & controls.
- Add `.github/workflows/build-apk.yml` targeting Node 24-compatible actions (`actions/checkout@v6`, `actions/setup-node@v6` with Node 24, `actions/setup-java@v5` Temurin JDK 21, `gradle/actions/setup-gradle@v6` with `gradle-version: 'current'`, `actions/upload-artifact@v6`), accepting Android SDK licenses, decoding `debug.keystore.base64` with a `keytool -genkeypair` fallback if missing, running `gradle testDebugUnitTest assembleDebug --no-daemon --stacktrace`, and uploading the debug APK artifact.
```
