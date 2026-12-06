Build "SwiftHID", an ultra-lightweight, 100% offline Android app that turns the phone into a wireless Bluetooth mouse and media remote for Windows PCs, Linux PCs, and Android devices without requiring any companion software on the computer.

Design Goals:
- Keep the app as small and fast as possible, with zero internet access, zero ads or accounts, dynamic system colors (light and dark), and portrait one-handed ergonomics.
- Support Bluetooth pairing directly over standard wireless HID so the host computer treats the phone just like a physical mouse and media remote.

Two-Screen Flow:
1. Connect Screen (shown at launch and whenever disconnected):
   - If Bluetooth is turned off, show a brief message and exit the app immediately (making sure it only checks live Bluetooth state and never exits when Bluetooth is actually on).
   - Keep this screen minimal: show only the short pairing guide for Windows and Linux users (forgetting old pairings on both PC and phone, keeping SwiftHID open while pairing from system Bluetooth Settings, and using Advanced Bluetooth discovery on Windows 11) and the list of paired devices to connect to (with device-type icons and a "Last used" badge sorted first).
   - Keep wireless mouse readiness active if the user temporarily switches to system Bluetooth Settings to pair, and only pause readiness when the app is closed while disconnected.
   - When connecting to a host, show an inline status banner that immediately cancels the attempt if tapped and times out cleanly if the host stops responding.

2. Mouse Control Screen (opens automatically when connected; pressing Back disconnects and closing the app disconnects):
   - Top status bar: displays only a status dot and the connected device's name (no extra text and no interactive media controls).
   - Upper half: a clean, text-free trackpad area with a rounded border, subtle static dot grid, brief flash on tap (without continuous finger-follow glow to save battery), and border highlight when dragging.
     - Single-finger swipe moves the cursor smoothly with battery-friendly pacing and without jumping when starting a swipe or lifting and touching again.
     - Single tap left-clicks.
     - Long press and hold locks left-drag until lifted.
     - Two-finger vertical swipe scrolls and two-finger tap right-clicks.
   - Lower half: a compact 5-button thumb pad:
     - Top, Left, Right, and Down scroll buttons showing only directional arrows (no text), stepping once on tap and repeating smoothly while held.
     - Center Right Click button with no text: single tap or hold performs right-click, and double-tap sends Media Play/Pause without triggering a right-click.

Hardware Buttons & Lock-Screen Behavior:
- Pressing the phone's physical Volume Up and Volume Down buttons while connected adjusts the host device's volume without changing the phone's local volume.
- Allow normal screen timeout (do not force the display to stay awake).
- Keep the Bluetooth connection alive while locked with a quiet ongoing status notification so the system does not freeze or disconnect the session, display the remote directly over the lock screen when waking the phone (when permitted by the phone) so you can control the host immediately without unlocking, and return to the device list if the connection drops.
