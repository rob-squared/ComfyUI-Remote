# ComfyUI Remote — iOS

The SwiftUI version of ComfyUI Remote, for iPhone and iPad (iOS 17 or later).
It works the same way as the Android app.

## Build

1. Open `ComfyUIRemote.xcodeproj` in Xcode 16 or later.
2. Select the **ComfyUIRemote** target, go to **Signing & Capabilities**, and choose your team.
   Change the bundle identifier (`com.robsquared.ComfyUIRemote`) if you need to.
3. Run it on your device.

New `.swift` files you add to the `ComfyUIRemote/` folder are picked up automatically
(Xcode 16 synchronized folder).

## Notes

- The first time you connect, iOS asks for **Local Network** permission. Tap Allow,
  or the app can't reach servers on your LAN.
- Plain `http://` is allowed, so LAN addresses like `192.168.1.50:8188` work.
- **Save** stores the server's original file in Photos (it asks for add-only access).
  **Share** opens the share sheet.
- Settings are stored separately on each device. Add your servers and import the
  workflow on the iPhone too.
