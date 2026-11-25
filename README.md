# ChessVision Overlay v1.3 (Android)

## What's Fixed in v1.3
- Compiled Stockfish with `-fPIE` and `-pie -static-libstdc++` (Android strictly requires PIE binaries and rejects non-PIE executables on launch).
- Added a live on-screen Stockfish diagnostic banner on the main screen (`Engine: Stockfish READY` or the exact error line if anything fails, no laptop/Logcat needed).
- Includes all v1.2 move-tracking fixes (static-frame move detection, 2-ply instant bot-reply tracking, and hollow square borders).
