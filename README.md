Build "SwiftHID", an ultra-lightweight, 100% offline Android app that turns the phone into a wireless Bluetooth mouse and media remote for Windows PCs and Android devices without requiring any companion software on the computer.

Design Goals:
- Keep the app as small and fast as possible, with zero internet access, zero ads or accounts, dynamic system colors (light and dark), and portrait one-handed ergonomics.
- Support Bluetooth pairing directly over standard wireless HID so the host computer treats the phone just like a physical mouse and media remote.

Two-Screen Flow:
1. Connect Screen (shown at launch and whenever disconnected):
   - Displays a status card with a colored status dot, current Bluetooth/permission status, and an action button when permission or Bluetooth activation is needed.
   - Displays a short pairing tip for Windows users (using Advanced Bluetooth discovery on Windows 11, forgetting old pairings on both sides, and pairing from Windows while phone Bluetooth settings are open).
   - Lists paired devices with device-type icons and a "Last used" badge sorted first for one-tap connection.
   - Includes a single bottom button to open system Bluetooth settings.

2. Mouse Control Screen (opens automatically when connected; pressing Back disconnects and closing the app disconnects):
   - Top status bar: displays only a status dot and the connected device's name (no extra text and no interactive media controls).
   - Upper half: a clean, text-free trackpad area with a rounded border, subtle dot grid, active touch glow, and border highlight when dragging.
     - Single-finger swipe moves the cursor smoothly without jumping when starting a swipe or lifting and touching again.
     - Single tap left-clicks.
     - Long press and hold locks left-drag until lifted.
     - Two-finger vertical swipe scrolls and two-finger tap right-clicks.
   - Lower half: a compact 5-button thumb pad:
     - Top, Left, Right, and Down scroll buttons showing only directional arrows (no text), stepping once on tap and repeating smoothly while held.
     - Center Right Click button with no text: single tap or hold performs right-click, and double-tap sends Media Play/Pause without triggering a right-click.

Hardware Buttons & Lock-Screen Behavior:
- Pressing the phone's physical Volume Up and Volume Down buttons while connected adjusts the host device's volume without changing the phone's local volume.
- Allow normal screen timeout (do not force the display to stay awake).
- Keep the Bluetooth connection active when locking the screen, and display the remote directly over the lock screen when waking the phone (like Waze) so you can resume controlling the host immediately without unlocking.
