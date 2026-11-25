# ChessVision Overlay v1.4 (Android)

## What's Fixed in v1.4
- **Fixed zero move detection on MediaTek / Mali phones:** Replaced `Bitmap.copyPixelsFromBuffer()` (which throws `Buffer not large enough for pixels` on padded `rowStride` frames and was silently returning `null`) with direct `Image.Plane` ByteBuffer sampling (<0.5 ms, zero allocations).
- **Forced "Entire Screen" capture default on Android 14/15** via `MediaProjectionConfig.createConfigForDefaultDisplay()`.
- **Fixed Stockfish in the overlay service:** Matched the proven 1-thread / 16 MB config from `MainActivity` and added an end-to-end `go movetime 80` check on startup.
- **Live vision indicator:** The `::` drag handle on the floating pill turns **green** the moment live screen capture frames are flowing.
