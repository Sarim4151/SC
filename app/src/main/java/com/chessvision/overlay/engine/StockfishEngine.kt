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
    val altMove: String? = null,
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
    @Volatile private var lastGoLine = ""

    suspend fun start(threads: Int = 1, hashMb: Int = 16): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (isReady && process?.isAlive == true) return@withLock true
            val ok = withTimeoutOrNull(6000L) { startNativeStockfish(threads, hashMb) } ?: run {
                diagnosticMessage = "timeout starting Stockfish"
                false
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
            if (!uciOk) {
                val exitCode = try { proc.exitValue() } catch (_: Exception) { -999 }
                diagnosticMessage = "uci exit=$exitCode"
                return false
            }
            sendRaw("setoption name Threads value $threads")
            sendRaw("setoption name Hash value $hashMb")
            sendRaw("isready")
            val (readyOk, _) = waitForToken("readyok")
            if (!readyOk) { diagnosticMessage = "ready fail"; return false }
            isReady = true
            diagnosticMessage = uciLog.lines().firstOrNull { it.startsWith("id name ") }?.removePrefix("id name ") ?: "ARM64"
            true
        } catch (e: Exception) {
            diagnosticMessage = "${e.javaClass.simpleName}: ${e.message}"
            isReady = false
            false
        }
    }

    suspend fun findBestMove(state: ChessGameState, moveTimeMs: Long = 160L): EngineResult? = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!isReady && !usingFallback) {
                val ok = withTimeoutOrNull(6000L) { startNativeStockfish(1, 16) } ?: false
                if (!ok) { stopInternal(); usingFallback = true }
            }
            if (isReady && process?.isAlive == true && !usingFallback) {
                val fen = state.toFen()
                val nativeResult = withTimeoutOrNull(moveTimeMs + 3500L) { queryNativeStockfish(fen, moveTimeMs) }
                if (nativeResult != null) return@withLock nativeResult
                diagnosticMessage = "go failed (last=$lastGoLine)"
                stopInternal()
                usingFallback = true
            }
            return@withLock FastChessEngine.findBestMove(state, moveTimeMs)
        }
    }

    private fun queryNativeStockfish(fen: String, moveTimeMs: Long): EngineResult? {
        return try {
            sendRaw("position fen $fen")
            sendRaw("go movetime $moveTimeMs")
            var latestEval = ""
            var latestPv = ""
            var latestDepth = ""
            while (true) {
                val line = reader?.readLine() ?: return null
                lastGoLine = line.take(80)
                if (line.startsWith("info") && line.contains(" score ")) {
                    latestEval = parseScore(line)
                    val dIdx = line.indexOf("depth ")
                    if (dIdx != -1) {
                        latestDepth = "d" + line.substring(dIdx + 6).substringBefore(" ")
                    }
                    val pvIdx = line.indexOf(" pv ")
                    if (pvIdx != -1) {
                        latestPv = line.substring(pvIdx + 4).trim().split(" ").take(4).joinToString(" ")
                    }
                }
                if (line.startsWith("bestmove ")) {
                    val move = line.split(" ").getOrNull(1).orEmpty()
                    val detail = if (latestDepth.isNotEmpty() && latestPv.isNotEmpty()) "$latestDepth: $latestPv" else latestPv
                    return if (move.length >= 4 && move != "(none)") {
                        EngineResult(move, latestEval, "SF", null, detail)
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

    private fun parseScore(infoLine: String): String {
        val tokens = infoLine.split(" ")
        val idx = tokens.indexOf("score")
        if (idx == -1 || idx + 2 >= tokens.size) return ""
        val type = tokens[idx + 1]
        val value = tokens[idx + 2].toIntOrNull() ?: return ""
        return when (type) {
            "mate" -> if (value > 0) "M$value" else "-M${-value}"
            "cp" -> { val p = value / 100.0; if (p >= 0) String.format("+%.1f", p) else String.format("%.1f", p) }
            else -> ""
        }
    }

    companion object { private const val TAG = "StockfishEngine" }
}
