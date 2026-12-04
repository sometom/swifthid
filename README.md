# SwiftHID

**SwiftHID** is an offline, low-latency Android Bluetooth HID Mouse & Media Volume Remote built with Kotlin, Android Views (XML + ViewBinding), Material Design 3 Dynamic Color, and Android's `BluetoothHidDevice` API (Android 9+).

## Features

- **Two-Screen One-Handed Flow**:
  - **Connect Screen**: Handles Android 12+ Bluetooth runtime permissions (`BLUETOOTH_CONNECT`, `BLUETOOTH_ADVERTISE`), Bluetooth enable prompts, 120-second discoverability, quick access to system Bluetooth Settings, Windows pairing guidance, and a 1-tap list of bonded PCs/devices (prioritizing the last-connected host).
  - **Mouse Control Screen**: Automatically opens upon connection with an upper trackpad box and a symmetric 5-button lower thumb pad.
- **Trackpad Gestures (`TrackpadView`)**:
  - Single-finger swipe for cursor movement with speed-adaptive acceleration.
  - Single tap for Left mouse click.
  - Double-tap-and-hold for Left mouse button drag lock.
  - Two-finger vertical swipe for scrolling and two-finger tap for right click.
- **5-Button Lower Pad**:
  - **Scroll Up / Scroll Down / Scroll Left / Scroll Right**: Single step on tap, smooth continuous auto-repeat when held (`AC Pan` horizontal scroll + standard vertical wheel).
  - **Middle Button (`Right Click`)**: Supports both tap and press-and-hold right click.
- **Physical Volume Button Forwarding**: When connected, pressing the phone's hardware Volume Up / Volume Down buttons sends HID Consumer Control volume commands (`0xE9` / `0xEA`, Report ID `2`) to the connected Windows PC or Android host without altering the phone's local media/ringer volume.
- **Windows 10/11 & Android HID Compatibility**: Uses `SUBCLASS1_COMBO` with explicit Report ID framing (`Report ID 1` 5-byte mouse + AC Pan, `Report ID 2` 1-byte consumer volume), QoS `SERVICE_BEST_EFFORT` (`11250` latency) with fallback, strict `onGetReport` / `onSetProtocol` (Report & Boot protocol) / `onVirtualCableUnplug` handling, and clear Windows re-pairing guidance on connection failure.
- **100% Offline & Lightweight**: No `INTERNET` permission, no Firebase/Google Services, and no Jetpack Compose overhead.

---

## Prompt to Recreate This Project

Copy and paste the prompt below into Google AI Studio or an Android coding agent to recreate **SwiftHID** from scratch:

```text
Build "SwiftHID", an offline, small, and fast native Android app in Kotlin using XML Views + ViewBinding (do NOT use Jetpack Compose, Firebase, Google Services, Retrofit/networking, or the INTERNET permission) that turns the phone into a Bluetooth Classic HID Mouse + Volume Remote compatible with both Windows 10/11 PCs and Android hosts.

### 1. App Identity, Stack & Visual Design
- App name: "SwiftHID" (portrait-locked, edge-to-edge with WindowInsetsCompat padding).
- Architecture: Single-Activity MVVM (`MainActivity`, `MouseViewModel`, `SharedPreferences` for last connected host address) using StateFlow + `repeatOnLifecycle`.
- Styling: Material Design 3 Dynamic Color (`Theme.Material3.DynamicColors.DayNight.NoActionBar` + `DynamicColors.applyToActivitiesIfAvailable` in `SwiftHidApplication`), bundled local `.ttf` fonts (`Space Grotesk` for titles/buttons, `Inter` for body text), and a custom adaptive launcher icon.
- Minimum touch target size of 48dp across all buttons and interactive rows.

### 2. Two-Screen One-Handed Flow (`ViewFlipper` in `activity_main.xml`)
- **Screen 1 (Connect Screen — shown at launch and whenever disconnected):**
  - Top status card with colored status dot, title, subtitle, and contextual action button (Grant Permission / Enable Bluetooth / Cancel while connecting).
  - Outlined tip card explaining Windows pairing: remove old non-HID pairings on the PC and pair fresh while SwiftHID is open.
  - Scrollable list of bonded devices (`hostName`, MAC address, category icon for Computer vs. Phone/Tablet vs. Other, and "Last used" badge sorted first) for 1-tap connection.
  - Bottom action bar with **Make Discoverable** (120s) and **Bluetooth Settings** buttons.
- **Screen 2 (Mouse Control Screen — auto-switches when `ConnectionState.Connected`, Back button or Disconnect returns to Screen 1):**
  - Slim top header with active indicator dot, connected host name, "Volume keys control host" subtitle, and **Disconnect** button.
  - **Upper Box (~54% height): Custom `TrackpadView`** with rounded border, subtle dot-grid background, active finger radial glow, and tap ripple:
    - Single-finger movement with speed-adaptive acceleration tuned for one-handed thumb sweeps.
    - Single tap = Left mouse click.
    - Double-tap-and-hold = Left mouse drag lock (holds Left button until finger lifts; show a visible "DRAGGING" chip while active).
    - Also support two-finger vertical scroll and two-finger tap right-click.
  - **Lower Half (~46% height): Symmetric 5-Button Compass Pad** for centered one-handed thumb use:
    - Top full-width row: **Scroll Up**
    - Middle 3-button row: **Scroll Left** | **Right Click** (middle primary action, supports tap & press-and-hold) | **Scroll Right**
    - Bottom full-width row: **Scroll Down**
    - All 4 scroll buttons trigger 1 step immediately on press and auto-repeat smoothly while held (210ms initial delay, 55ms repeat interval).

### 3. Physical Volume Buttons
- When connected on Screen 2, intercept hardware `KEYCODE_VOLUME_UP` and `KEYCODE_VOLUME_DOWN` in `onKeyDown`/`onKeyUp` (returning `true` so local phone volume does not change) and send HID Consumer Control press/release reports to the connected host.
- Release all held mouse buttons and consumer keys automatically on `onPause()` and on disconnect.

### 4. Bluetooth HID Descriptor & Windows 10/11 Compatibility (`BluetoothHidDevice`, API 28+)
- Manifest permissions: `BLUETOOTH` & `BLUETOOTH_ADMIN` (`maxSdkVersion="30"`), `BLUETOOTH_CONNECT`, `BLUETOOTH_ADVERTISE`, and `<uses-feature android:name="android.hardware.bluetooth" android:required="false" />`.
- Register SDP with `BluetoothHidDevice.SUBCLASS1_COMBO` and QoS `SERVICE_BEST_EFFORT` (latency `11250`, falling back to `null` if rejected).
- Use a multi-collection HID Report Descriptor:
  - **Report ID 1 (5-byte Mouse Report)**: Byte 0 = 3 buttons (Left, Right, Middle) + 5 padding bits; Byte 1 = Relative X (-127..127); Byte 2 = Relative Y (-127..127); Byte 3 = Vertical Wheel (-127..127); Byte 4 = Horizontal Scroll `AC Pan` (`0x0C / 0x0238`, -127..127).
  - **Report ID 2 (1-byte Consumer Control Report)**: Bit 0 = Volume Increment (`0xE9`), Bit 1 = Volume Decrement (`0xEA`), Bits 2..7 = padding.
- Implement `HidReportAccumulator` to preserve fractional pointer/scroll deltas without drift and chunk movements >127 across consecutive reports.
- In `BluetoothHidDevice.Callback`:
  - Send report payloads to `sendReport(host, reportId, payload)` **without** duplicating the `reportId` byte inside `payload`.
  - Support `onSetProtocol` (Report Mode vs. 3-byte Boot Mouse Mode).
  - Strictly implement `onGetReport`: reject non-`REPORT_TYPE_INPUT` with `ERROR_RSP_UNSUPPORTED_REQ`, reply per requested `Report ID` (`1`, `0`, `2`) or Boot mode, and return `ERROR_RSP_INVALID_RPT_ID` for unknown IDs.
  - Handle `onVirtualCableUnplug` and detect failed `STATE_CONNECTING -> STATE_DISCONNECTED` handshakes to surface a Windows re-pairing hint.

### 5. Unit Tests & GitHub Actions CI
- Add JUnit + Robolectric tests verifying HID report descriptor framing, 5-byte mouse + AC Pan encoding, 3-byte Boot mode encoding, 1-byte Consumer Volume encoding, delta accumulation/chunking, and the two-screen `MainActivity` layout & controls.
- Add `.github/workflows/build-apk.yml` targeting Node 24-compatible actions (`actions/checkout@v6`, `actions/setup-node@v6` with Node 24, `actions/setup-java@v5` Temurin JDK 21, `gradle/actions/setup-gradle@v6` with `gradle-version: 'current'`, `actions/upload-artifact@v6`), accepting Android SDK licenses, decoding `debug.keystore.base64` with a `keytool -genkeypair` fallback if missing, running `gradle testDebugUnitTest assembleDebug --no-daemon --stacktrace`, and uploading the debug APK artifact.
```
