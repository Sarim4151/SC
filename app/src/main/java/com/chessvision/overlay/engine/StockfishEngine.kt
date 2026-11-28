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
    val engineTag: String = "SF"
)

class StockfishEngine(private val context: Context) {

    private var process: Process? = null
    private var reader: BufferedReader? = null
    private var writer: BufferedWriter? = null
    private val mutex = Mutex()

    @Volatile private var isReady = false
    @Volatile private var nativeBootFailed = false
    @Volatile var usingFallback = false
        private set
    @Volatile var diagnosticMessage = "not tested"
        private set

    suspend fun start(threads: Int = 1, hashMb: Int = 16): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (isReady && process?.isAlive == true) return@withLock true
            val ok = withTimeoutOrNull(6000L) { startNativeStockfish(threads, hashMb) } ?: false
            if (!ok) {
                stopInternal()
                nativeBootFailed = true
                usingFallback = true
            } else {
                nativeBootFailed = false
                usingFallback = false
            }
            ok
        }
    }

    private fun startNativeStockfish(threads: Int, hashMb: Int): Boolean {
        return try {
            stopInternal()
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
            sendRaw("setoption name Ponder value false")
            sendRaw("setoption name Skill Level value 20")
            sendRaw("setoption name Move Overhead value 30")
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

    suspend fun findBestMove(state: ChessGameState, moveTimeMs: Long = 200L): EngineResult? = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!state.isLegalForStockfish()) return@withLock null
            if (!nativeBootFailed) {
                if (!isReady || process?.isAlive != true) {
                    val ok = withTimeoutOrNull(6000L) { startNativeStockfish(1, 16) } ?: false
                    if (!ok) {
                        stopInternal()
                        nativeBootFailed = true
                        usingFallback = true
                    } else {
                        usingFallback = false
                    }
                }
                if (isReady && process?.isAlive == true) {
                    val fen = state.toFen()
                    val nativeResult = withTimeoutOrNull(moveTimeMs + 3500L) { queryNativeStockfish(fen, moveTimeMs) }
                    if (nativeResult != null) {
                        usingFallback = false
                        return@withLock nativeResult
                    }
                    val restarted = withTimeoutOrNull(6000L) { startNativeStockfish(1, 16) } ?: false
                    if (restarted && isReady && process?.isAlive == true) {
                        val retryResult = withTimeoutOrNull(moveTimeMs + 3500L) { queryNativeStockfish(fen, moveTimeMs) }
                        if (retryResult != null) {
                            usingFallback = false
                            return@withLock retryResult
                        }
                    }
                    return@withLock null
                }
            }
            return@withLock FastChessEngine.findBestMove(state, moveTimeMs)
        }
    }

    private fun queryNativeStockfish(fen: String, moveTimeMs: Long): EngineResult? {
        return try {
            sendRaw("position fen $fen")
            sendRaw("go movetime $moveTimeMs")
            var latestEval = ""
            while (true) {
                val line = reader?.readLine() ?: return null
                if (line.startsWith("info") && line.contains(" score ")) latestEval = parseScore(line)
                if (line.startsWith("bestmove ")) {
                    val move = line.split(" ").getOrNull(1).orEmpty()
                    return if (move.length >= 4 && move != "(none)") EngineResult(move, latestEval, "SF") else null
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
