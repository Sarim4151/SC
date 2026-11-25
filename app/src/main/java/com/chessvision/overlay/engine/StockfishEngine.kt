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

    @Volatile
    private var isReady = false

    @Volatile
    var usingFallback = false
        private set

    @Volatile
    var diagnosticMessage = "not tested"
        private set

    suspend fun start(threads: Int = 1, hashMb: Int = 16): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (isReady && process?.isAlive == true) return@withLock true
            val ok = withTimeoutOrNull(6000L) {
                startNativeStockfish(threads, hashMb)
            } ?: run {
                diagnosticMessage = "timeout starting Stockfish"
                false
            }

            if (!ok) {
                stopInternal()
                usingFallback = true
                Log.w(TAG, "Stockfish unavailable ($diagnosticMessage); using fallback engine.")
            } else {
                usingFallback = false
            }
            true
        }
    }

    private fun startNativeStockfish(threads: Int, hashMb: Int): Boolean {
        return try {
            val libDir = context.applicationInfo.nativeLibraryDir
            val binary = File(libDir, "libstockfish.so")
            if (!binary.exists()) {
                diagnosticMessage = "libstockfish.so missing in $libDir"
                return false
            }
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
                diagnosticMessage = "uci exit=$exitCode: ${uciLog.take(100)}"
                return false
            }
            sendRaw("setoption name Threads value $threads")
            sendRaw("setoption name Hash value $hashMb")
            sendRaw("isready")
            val (readyOk, readyLog) = waitForToken("readyok")
            if (!readyOk) {
                diagnosticMessage = "ready fail: ${readyLog.take(100)}"
                return false
            }
            isReady = true
            val idLine = uciLog.lines().firstOrNull { it.startsWith("id name ") }?.removePrefix("id name ") ?: "ARM64"
            diagnosticMessage = idLine
            true
        } catch (e: Exception) {
            diagnosticMessage = "${e.javaClass.simpleName}: ${e.message}"
            Log.e(TAG, "Failed to start native Stockfish", e)
            isReady = false
            false
        }
    }

    suspend fun findBestMove(
        state: ChessGameState,
        moveTimeMs: Long = 160L
    ): EngineResult? = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!isReady && !usingFallback) {
                // Ensure engine is started before first query
                val ok = withTimeoutOrNull(6000L) { startNativeStockfish(1, 16) } ?: false
                if (!ok) {
                    stopInternal()
                    usingFallback = true
                }
            }
            if (isReady && process?.isAlive == true && !usingFallback) {
                val fen = state.toFen()
                val nativeResult = withTimeoutOrNull(moveTimeMs + 3500L) {
                    queryNativeStockfish(fen, moveTimeMs)
                }
                if (nativeResult != null) return@withLock nativeResult
                diagnosticMessage = "go failed/timeout (last=$lastGoLine)"
                stopInternal()
                usingFallback = true
            }
            return@withLock FastChessEngine.findBestMove(state, moveTimeMs)
        }
    }

    @Volatile
    private var lastGoLine = ""

    private fun queryNativeStockfish(fen: String, moveTimeMs: Long): EngineResult? {
        return try {
            sendRaw("position fen $fen")
            sendRaw("go movetime $moveTimeMs")

            var latestEval = ""
            while (true) {
                val line = reader?.readLine() ?: return null
                lastGoLine = line.take(80)
                if (line.startsWith("info") && line.contains(" score ")) {
                    latestEval = parseScore(line)
                }
                if (line.startsWith("bestmove ")) {
                    val parts = line.split(" ")
                    val move = parts.getOrNull(1).orEmpty()
                    if (move.length >= 4 && move != "(none)") {
                        return EngineResult(move, latestEval, "SF")
                    }
                    return null
                }
            }
            null
        } catch (e: Exception) {
            lastGoLine = "${e.javaClass.simpleName}: ${e.message}"
            Log.e(TAG, "Stockfish query exception", e)
            null
        }
    }

    fun stop() {
        stopInternal()
    }

    private fun stopInternal() {
        try {
            isReady = false
            writer?.write("quit\n")
            writer?.flush()
        } catch (_: Exception) {}
        try { process?.destroy() } catch (_: Exception) {}
        process = null
        reader = null
        writer = null
    }

    private fun sendRaw(cmd: String) {
        writer?.write(cmd)
        writer?.newLine()
        writer?.flush()
    }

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
            "cp" -> {
                val pawns = value / 100.0
                if (pawns >= 0) String.format("+%.1f", pawns) else String.format("%.1f", pawns)
            }
            else -> ""
        }
    }

    companion object {
        private const val TAG = "StockfishEngine"
    }
}
