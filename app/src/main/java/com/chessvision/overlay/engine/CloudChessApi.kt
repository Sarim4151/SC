package com.chessvision.overlay.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Online Chess Intelligence Client using official public Lichess APIs (no API key required):
 * 1. Syzygy 7-Piece Endgame Tablebase (tablebase.lichess.ovh) -> 100% solved endgames
 * 2. Lichess Cloud Eval (lichess.org/api/cloud-eval) -> depth 35-60+ multi-PV Stockfish lines
 * 3. Lichess Masters Opening Explorer (explorer.lichess.org/masters) -> opening name + master book moves
 */
object CloudChessApi {

    suspend fun queryBestAnalysis(state: ChessGameState): EngineResult? = withContext(Dispatchers.IO) {
        val fen = state.toFen()
        val pieceCount = state.board.count { it != '.' }

        // 1. Endgame (<= 7 pieces): query Syzygy Tablebase for mathematically perfect play
        if (pieceCount <= 7) {
            fetchTablebase(fen)?.let { return@withContext it }
        }

        // 2. Query Cloud Eval + Masters Opening Explorer in parallel for maximum speed
        coroutineScope {
            val cloudDeferred = async { fetchCloudEval(fen) }
            val openingDeferred = async {
                if (pieceCount >= 20) fetchOpeningInfo(fen) else null
            }

            val cloud = cloudDeferred.await()
            val opening = openingDeferred.await()

            if (cloud != null) {
                val detail = buildString {
                    if (!opening?.openingName.isNullOrEmpty()) {
                        append(opening!!.openingName)
                    }
                    if (cloud.detailText.isNotEmpty()) {
                        if (isNotEmpty()) append(" • ")
                        append(cloud.detailText)
                    }
                }
                return@coroutineScope cloud.copy(detailText = detail)
            }

            // If position wasn't in Cloud Eval but Masters Opening Explorer has a top book move
            if (opening != null && opening.bestUci.length >= 4) {
                return@coroutineScope EngineResult(
                    bestMove = opening.bestUci,
                    evalText = "BOOK",
                    engineTag = "BK",
                    altMove = opening.secondUci,
                    detailText = opening.openingName.ifEmpty { "Masters Opening Book" }
                )
            }
            null
        }
    }

    private fun fetchCloudEval(fen: String): EngineResult? {
        return try {
            val encoded = URLEncoder.encode(fen, "UTF-8")
            val jsonStr = httpGet("https://lichess.org/api/cloud-eval?fen=$encoded&multiPv=2", 950) ?: return null
            val obj = JSONObject(jsonStr)
            val depth = obj.optInt("depth", 0)
            val pvs = obj.optJSONArray("pvs") ?: return null
            if (pvs.length() == 0) return null

            val pv0 = pvs.getJSONObject(0)
            val moves0 = pv0.optString("moves", "").trim().split(" ").filter { it.isNotEmpty() }
            val bestMove = moves0.firstOrNull() ?: return null
            val evalText = when {
                pv0.has("mate") -> {
                    val m = pv0.getInt("mate")
                    if (m > 0) "M$m" else "-M${-m}"
                }
                pv0.has("cp") -> {
                    val p = pv0.getInt("cp") / 100.0
                    if (p >= 0) String.format("+%.1f", p) else String.format("%.1f", p)
                }
                else -> ""
            }

            val altMove = if (pvs.length() >= 2) {
                pvs.getJSONObject(1).optString("moves", "").trim().split(" ").firstOrNull()
            } else null

            val linePreview = moves0.take(4).joinToString(" ")
            val detail = if (depth > 0) "d$depth: $linePreview" else linePreview
            EngineResult(
                bestMove = bestMove,
                evalText = evalText,
                engineTag = "CLD",
                altMove = altMove,
                detailText = detail
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchTablebase(fen: String): EngineResult? {
        return try {
            val fenUnderscored = fen.replace(" ", "_")
            val jsonStr = httpGet("https://tablebase.lichess.ovh/standard?fen=$fenUnderscored", 950) ?: return null
            val obj = JSONObject(jsonStr)
            val category = obj.optString("category", "")
            val moves = obj.optJSONArray("moves") ?: return null
            if (moves.length() == 0) return null

            val best = moves.getJSONObject(0)
            val uci = best.optString("uci", "")
            if (uci.length < 4) return null
            val alt = if (moves.length() >= 2) moves.getJSONObject(1).optString("uci", "") else null
            val tag = when (category) {
                "win", "cursed-win" -> "WIN"
                "draw" -> "DRAW"
                "loss", "blessed-loss" -> "LOSS"
                else -> "TB"
            }
            val dtmNum = if (!best.isNull("dtm")) kotlin.math.abs(best.optInt("dtm")) else 0
            val dtm = if (dtmNum > 0) " M$dtmNum" else ""
            EngineResult(
                bestMove = uci,
                evalText = "$tag$dtm",
                engineTag = "TB",
                altMove = alt?.takeIf { it.length >= 4 },
                detailText = "Syzygy 7-piece solved endgame"
            )
        } catch (_: Exception) {
            null
        }
    }

    private data class OpeningInfo(
        val openingName: String,
        val bestUci: String,
        val secondUci: String?
    )

    private fun fetchOpeningInfo(fen: String): OpeningInfo? {
        return try {
            val encoded = URLEncoder.encode(fen, "UTF-8")
            val jsonStr = httpGet("https://explorer.lichess.org/masters?fen=$encoded&moves=2&topGames=0", 850) ?: return null
            val obj = JSONObject(jsonStr)
            val openingObj = obj.optJSONObject("opening")
            val name = openingObj?.optString("name", "").orEmpty()
            val moves = obj.optJSONArray("moves")
            val m1 = if (moves != null && moves.length() > 0) moves.getJSONObject(0).optString("uci", "") else ""
            val m2 = if (moves != null && moves.length() > 1) moves.getJSONObject(1).optString("uci", "") else null
            if (name.isEmpty() && m1.isEmpty()) return null
            OpeningInfo(name, m1, m2?.takeIf { it.length >= 4 })
        } catch (_: Exception) {
            null
        }
    }

    private fun httpGet(urlStr: String, timeoutMs: Int): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "ChessVisionOverlay/2.1")
            }
            if (conn.responseCode != 200) return null
            BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
