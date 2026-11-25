# ChessVision Overlay v1.1 (Android)

Real-time Android screen-overlay chess analyzer powered by **Stockfish (ARM64 NNUE)** with a built-in pure-Kotlin Alpha-Beta fallback engine so it never stalls.

## What's Fixed in v1.1
- Fixed the infinite `THINK...` stall by adding `-static-libstdc++` (plus automatic `libc++_shared.so` bundling) for Stockfish in GitHub Actions, strict `uciok`/`readyok` verification, and timeout guards.
- Added a built-in pure-Kotlin **FastChessEngine** automatic fallback (`AI:e2e4` vs `SF:e2e4`) so you always get instant move arrows on any device.
- Fixed punch-hole / status-bar overlay offset (`LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES` + `FLAG_LAYOUT_NO_LIMITS`) so the arrow and 8x8 grid align pixel-perfectly.
- Improved dark/low-contrast board move sensitivity and made the move badge tappable to force an instant re-calculation.
