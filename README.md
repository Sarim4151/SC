# ChessVision Overlay v2.1 (Online Cloud + Local Stockfish)

## What's New in v2.1
- **Online Cloud Mode (`CloudChessApi.kt`):** Runs in parallel with local Stockfish using official free Lichess APIs (no API key needed):
  - **`TB:`** Syzygy 7-piece Endgame Tablebase (`tablebase.lichess.ovh`) for mathematically solved endgames.
  - **`CLD:`** Lichess Cloud Eval (`lichess.org/api/cloud-eval`) for depth 35–60+ cloud Stockfish analysis + top 2 lines.
  - **Opening Explorer (`explorer.lichess.org/masters`)** showing live opening names and master continuations right below the move pill.
- **Dual Arrows:** Green arrow = #1 winning move, translucent blue arrow = #2 backup line.
- **Instant Local Stockfish Fallback (`SF:`):** Automatically takes over with zero delay for novel positions or offline play.
