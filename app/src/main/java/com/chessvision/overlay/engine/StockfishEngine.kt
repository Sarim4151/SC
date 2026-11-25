package com.chessvision.overlay.engine

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter

data class EngineResult(
    val bestMove: String,
    val evalText: String,
    val engineTag: String = "SF",
    val cpWhite: Int = 0,
    val altMove: String? = null,
    val oppReply: String? = null,
    val detailText: String = ""
)

class StockfishEngine(private val context: Context) {

    private var process: Process? = null
    private var reader: BufferedReader? = null
    private var writer: BufferedWriter? = null
    private val mutex = Mutex()

    @Volatile private var isReady = false
    @Volatile var usingFallback = false
        private set
    @Volatile var diagnosticMessage = "not tested"
        private set

    // Fast LRU cache for instant 0ms lookups on repeated positions
    private val fenCache = object : LinkedHashMap<String, EngineResult>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, EngineResult>?): Boolean = size > 48
    }

    suspend fun start(threads: Int = 2, hashMb: Int = 32): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (isReady && process?.isAlive == true) return@withLock true
            var ok = withTimeoutOrNull(5000L) { startNativeStockfish(threads, hashMb) } ?: false
            if (!ok && threads > 1) {
                stopInternal()
                ok = withTimeoutOrNull(5000L) { startNativeStockfish(1, 16) } ?: false
            }
            if (!ok) { stopInternal(); usingFallback = true } else { usingFallback = false }
            true
        }
    }

    private fun startNativeStockfish(threads: Int, hashMb: Int): Boolean {
        return try {
            val libDir = context.applicationInfo.nativeLibraryDir
            val binary = File(libDir, "libstockfish.so")
            if (!binary.exists()) { diagnosticMessage = "libstockfish.so missing"; return false }
            binary.setExecutable(true, false)

            val pb = ProcessBuilder(binary.absolutePath)
            pb.directory(context.filesDir)
            pb.environment()["LD_LIBRARY_PATH"] = libDir
            pb.redirectErrorStream(true)

            val proc = pb.start()
            process = proc
            reader = BufferedReader(InputStreamReader(proc.inputStream))
            writer = BufferedWriter(OutputStreamWriter(proc.outputStream))

            sendRaw("uci")
            val (uciOk, uciLog) = waitForToken("uciok")
            if (!uciOk) { diagnosticMessage = "uci failed"; return false }
            sendRaw("setoption name Threads value $threads")
            sendRaw("setoption name Hash value $hashMb")
            sendRaw("setoption name MultiPV value 2")
            sendRaw("isready")
            val (readyOk, _) = waitForToken("readyok")
            if (!readyOk) { diagnosticMessage = "ready failed"; return false }
            isReady = true
            diagnosticMessage = uciLog.lines().firstOrNull { it.startsWith("id name ") }?.removePrefix("id name ") ?: "ARM64"
            true
        } catch (e: Exception) {
            diagnosticMessage = "${e.javaClass.simpleName}: ${e.message}"
            isReady = false
            false
        }
    }

    suspend fun findBestMove(state: ChessGameState, moveTimeMs: Long = 180L): EngineResult? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val fen = state.toFen()
            fenCache[fen]?.let { return@withLock it }

            if (!isReady && !usingFallback) {
                val ok = withTimeoutOrNull(5000L) { startNativeStockfish(1, 16) } ?: false
                if (!ok) { stopInternal(); usingFallback = true }
            }
            if (isReady && process?.isAlive == true && !usingFallback) {
                val nativeResult = withTimeoutOrNull(moveTimeMs + 3500L) {
                    queryNativeStockfish(fen, state.whiteToMove, moveTimeMs)
                }
                if (nativeResult != null) {
                    fenCache[fen] = nativeResult
                    return@withLock nativeResult
                }
                stopInternal()
                usingFallback = true
            }
            val fb = FastChessEngine.findBestMove(state, moveTimeMs)
            if (fb != null) fenCache[fen] = fb
            return@withLock fb
        }
    }

    private fun queryNativeStockfish(fen: String, whiteToMove: Boolean, moveTimeMs: Long): EngineResult? {
        return try {
            sendRaw("position fen $fen")
            sendRaw("go movetime $moveTimeMs")
            var latestEval = ""
            var latestCpWhite = 0
            var pv1Moves: List<String> = emptyList()
            var pv2Move: String? = null
            var latestDepth = ""
            val sideSign = if (whiteToMove) 1 else -1

            while (true) {
                val line = reader?.readLine() ?: return null
                if (line.startsWith("info") && line.contains(" score ")) {
                    val isPv2 = line.contains(" multipv 2 ")
                    val pvIdx = line.indexOf(" pv ")
                    if (isPv2) {
                        if (pvIdx != -1) {
                            pv2Move = line.substring(pvIdx + 4).trim().split(" ").firstOrNull()?.takeIf { it.length >= 4 }
                        }
                    } else {
                        val (evalStr, rawCp) = parseScore(line)
                        latestEval = evalStr
                        latestCpWhite = rawCp * sideSign
                        val dIdx = line.indexOf("depth ")
                        if (dIdx != -1) latestDepth = "d" + line.substring(dIdx + 6).substringBefore(" ")
                        if (pvIdx != -1) {
                            pv1Moves = line.substring(pvIdx + 4).trim().split(" ").filter { it.isNotEmpty() }
                        }
                    }
                }
                if (line.startsWith("bestmove ")) {
                    val parts = line.split(" ")
                    val move = parts.getOrNull(1).orEmpty()
                    val ponder = parts.getOrNull(3)?.takeIf { parts.getOrNull(2) == "ponder" && it.length >= 4 }
                    val oppReply = ponder ?: pv1Moves.getOrNull(1)?.takeIf { it.length >= 4 }
                    val detail = buildString {
                        if (oppReply != null) append("Opp: $oppReply")
                        if (latestDepth.isNotEmpty()) {
                            if (isNotEmpty()) append(" • ")
                            append(latestDepth)
                        }
                        if (pv2Move != null && pv2Move != move) {
                            append(" • Alt: $pv2Move")
                        }
                    }
                    return if (move.length >= 4 && move != "(none)") {
                        EngineResult(move, latestEval, "SF", latestCpWhite, pv2Move, oppReply, detail)
                    } else null
                }
            }
            null
        } catch (e: Exception) {
            Log.e(TAG, "Stockfish query error", e)
            null
        }
    }

    fun stop() { stopInternal() }

    private fun stopInternal() {
        try { isReady = false; writer?.write("quit\n"); writer?.flush() } catch (_: Exception) {}
        try { process?.destroy() } catch (_: Exception) {}
        process = null; reader = null; writer = null
    }

    private fun sendRaw(cmd: String) { writer?.write(cmd); writer?.newLine(); writer?.flush() }

    private fun waitForToken(token: String): Pair<Boolean, String> {
        val sb = StringBuilder()
        while (true) {
            val line = reader?.readLine() ?: return false to sb.toString().trim()
            if (sb.length < 300) sb.append(line).append('\n')
            if (line.trim() == token) return true to sb.toString().trim()
        }
    }

    private fun parseScore(infoLine: String): Pair<String, Int> {
        val tokens = infoLine.split(" ")
        val idx = tokens.indexOf("score")
        if (idx == -1 || idx + 2 >= tokens.size) return "" to 0
        val type = tokens[idx + 1]
        val value = tokens[idx + 2].toIntOrNull() ?: return "" to 0
        return when (type) {
            "mate" -> (if (value > 0) "M$value" else "-M${-value}") to (if (value > 0) 2000 else -2000)
            "cp" -> {
                val p = value / 100.0
                (if (p >= 0) String.format("+%.1f", p) else String.format("%.1f", p)) to value
            }
            else -> "" to 0
        }
    }

    companion object { private const val TAG = "StockfishEngine" }
}
