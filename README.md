# ChessVision Overlay v1.5 (Android)

## What's Fixed in v1.5
- **Fixed the root cause of yellow `::` dots & zero move tracking:** `Activity.RESULT_OK` in Android is `-1`, and `ChessOverlayService` checked `if (resultCode != -1)`—so screen capture (`startMediaProjection`) and the background loop were skipped on startup! Fixed to `resultCode == Activity.RESULT_OK`.
- **Upgraded to event-driven `ImageReader.OnImageAvailableListener`** on a dedicated `HandlerThread` for instant, zero-drop frame capture.
- **Updated GitHub Actions to `@v5`** to silence the Node.js 20 deprecation warnings.
