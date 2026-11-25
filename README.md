# ChessVision Overlay (Android)

Real-time Android screen-overlay chess analyzer powered by **Stockfish (ARM64 NNUE)**, fast pure-Kotlin chessboard detection, legal move-delta tracking, and an optional **LiteRT (`.tflite`)** 13-class piece classifier.

> **Fair-Play Notice:** Designed for offline study, analysis, and bot matches. Using real-time engine assistance in rated online multiplayer games violates platform Fair Play rules and can result in account bans.

## How to Build the APK on Your Phone (No Laptop Needed)

1. Unzip `ChessVisionOverlay-Android.zip` on your phone (or upload the extracted files directly).
2. Open [GitHub](https://github.com) in your phone browser (Desktop Site mode helps) and create a **New Repository** (e.g., `ChessVisionOverlay`).
3. Upload all files and folders from inside `ChessVisionOverlay/` to the root of your repository — make sure `.github/workflows/build-apk.yml` is included!
   - *Tip:* If uploading via mobile browser skips hidden folders starting with `.`, create a new file in GitHub named `.github/workflows/build-apk.yml` and paste the contents of `.github/workflows/build-apk.yml` from the ZIP.
4. Go to the **Actions** tab in your GitHub repository.
5. Click **Build ChessVisionOverlay APK** -> **Run workflow** (it also starts automatically on push).
6. Wait ~3–4 minutes while GitHub compiles Stockfish for `arm64-v8a` and builds the APK.
7. Open the finished workflow run, scroll to **Artifacts**, and download **ChessVisionOverlay-debug-apk** — unzip it and install `app-debug.apk`!

## How to Use on Any Chess App

1. Open **ChessVision Overlay**, tap **1. Grant Draw Over Apps Permission**, and allow it.
2. Choose **White** or **Black** and your engine speed (**Ultra 80ms**, **Fast 160ms**, or **Strong 350ms**).
3. Tap **2. Start Real-Time Chess Overlay** and approve screen capture.
4. Open any chess app. Tap **Lock** on the floating pill to align the green 8x8 grid over the board once (saved automatically for next time).
5. Tap **New** when a game starts. Every move is tracked in real time (<5 ms vision + 80–160 ms Stockfish) and drawn as a translucent click-through arrow.

## Optional: Full Mid-Game Scanning with LiteRT

The built-in move-delta engine works out of the box on **any chess app and any piece theme** from the starting position. If you also want arbitrary mid-game position scanning, train a 13-class model with `ml/train_piece_classifier.py` and place `chess_pieces.tflite` in `app/src/main/assets/`. The app loads it automatically.
