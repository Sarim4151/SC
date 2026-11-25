package com.chessvision.overlay.engine

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter

data class EngineResult(
    val bestMove: String,
    val evalText: String
)

class StockfishEngine(private val context: Context) {

    private var process: Process? = null
    private var reader: BufferedReader? = null
    private var writer: BufferedWriter? = null
    private val mutex = Mutex()

    @Volatile
    private var isReady = false

    suspend fun start(threads: Int = 2, hashMb: Int = 64): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (isReady && process?.isAlive == true) return@withLock true
            try {
                val binary = File(context.applicationInfo.nativeLibraryDir, "libstockfish.so")
                if (!binary.exists()) {
                    Log.e(TAG, "Stockfish binary not found at ${binary.absolutePath}")
                    return@withLock false
                }
                val pb = ProcessBuilder(binary.absolutePath)
                pb.redirectErrorStream(true)
                val proc = pb.start()
                process = proc
                reader = BufferedReader(InputStreamReader(proc.inputStream))
                writer = BufferedWriter(OutputStreamWriter(proc.outputStream))

                sendRaw("uci")
                waitForToken("uciok")
                sendRaw("setoption name Threads value $threads")
                sendRaw("setoption name Hash value $hashMb")
                sendRaw("isready")
                waitForToken("readyok")
                isReady = true
                Log.i(TAG, "Stockfish started successfully (threads=$threads, hash=${hashMb}MB)")
                true
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start Stockfish", e)
                isReady = false
                false
            }
        }
    }

    suspend fun findBestMove(fen: String, moveTimeMs: Long = 160L): EngineResult? =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                if (!isReady || process?.isAlive != true) {
                    return@withLock null
                }
                try {
                    sendRaw("position fen $fen")
                    sendRaw("go movetime $moveTimeMs")

                    var latestEval = ""
                    while (true) {
                        val line = reader?.readLine() ?: break
                        if (line.startsWith("info") && line.contains(" score ")) {
                            latestEval = parseScore(line)
                        }
                        if (line.startsWith("bestmove ")) {
                            val parts = line.split(" ")
                            val move = parts.getOrNull(1).orEmpty()
                            if (move.length >= 4 && move != "(none)") {
                                return@withLock EngineResult(move, latestEval)
                            }
                            return@withLock null
                        }
                    }
                    null
                } catch (e: Exception) {
                    Log.e(TAG, "Stockfish analysis failed", e)
                    null
                }
            }
        }

    fun stop() {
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

    private fun waitForToken(token: String) {
        while (true) {
            val line = reader?.readLine() ?: break
            if (line.trim() == token) break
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
