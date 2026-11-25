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

/**
 * Manages the native Stockfish UCI binary (libstockfish.so) with strict readiness verification,
 * timeout guards, and automatic fallback to the built-in Kotlin FastChessEngine so the overlay
 * NEVER hangs on THINK... on any Android device.
 */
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

    suspend fun start(threads: Int = 2, hashMb: Int = 64): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (isReady && process?.isAlive == true) return@withLock true
            val ok = withTimeoutOrNull(4000L) {
                startNativeStockfish(threads, hashMb)
            } ?: false

            if (!ok) {
                stopInternal()
                usingFallback = true
                Log.w(TAG, "Native Stockfish unavailable; switching to built-in Kotlin engine.")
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
                Log.e(TAG, "Stockfish binary missing at ${binary.absolutePath}")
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
            if (!waitForToken("uciok")) {
                Log.e(TAG, "Stockfish exited before uciok")
                return false
            }
            sendRaw("setoption name Threads value $threads")
            sendRaw("setoption name Hash value $hashMb")
            sendRaw("isready")
            if (!waitForToken("readyok")) {
                Log.e(TAG, "Stockfish exited before readyok")
                return false
            }
            isReady = true
            Log.i(TAG, "Native Stockfish ready (threads=$threads, hash=${hashMb}MB)")
            true
        } catch (e: Exception) {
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
            if (isReady && process?.isAlive == true && !usingFallback) {
                val fen = state.toFen()
                val nativeResult = withTimeoutOrNull(moveTimeMs + 2500L) {
                    queryNativeStockfish(fen, moveTimeMs)
                }
                if (nativeResult != null) {
                    return@withLock nativeResult
                }
                // If native Stockfish timed out or crashed mid-game, fall back gracefully
                Log.w(TAG, "Stockfish query failed/timed out; using built-in fallback engine")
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
            while (true) {
                val line = reader?.readLine() ?: return null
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
        } catch (_: Exception) {
        }
        try {
            process?.destroy()
        } catch (_: Exception) {
        }
        process = null
        reader = null
        writer = null
    }

    private fun sendRaw(cmd: String) {
        writer?.write(cmd)
        writer?.newLine()
        writer?.flush()
    }

    private fun waitForToken(token: String): Boolean {
        while (true) {
            val line = reader?.readLine() ?: return false
            if (line.trim() == token) return true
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
