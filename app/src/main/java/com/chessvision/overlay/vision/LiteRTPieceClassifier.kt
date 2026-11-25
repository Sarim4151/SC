package com.chessvision.overlay.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

class LiteRTPieceClassifier(private val context: Context) {

    private var interpreter: Interpreter? = null
    private val labels = charArrayOf('.', 'P', 'N', 'B', 'R', 'Q', 'K', 'p', 'n', 'b', 'r', 'q', 'k')

    val isAvailable: Boolean get() = interpreter != null

    init {
        try {
            val buffer = loadModelFile("chess_pieces.tflite")
            interpreter = Interpreter(buffer, Interpreter.Options().apply { numThreads = 4 })
        } catch (_: Exception) {
            interpreter = null
        }
    }

    fun classifyBoard(bitmap: Bitmap, boardRect: Rect, playingWhite: Boolean): CharArray? {
        val interp = interpreter ?: return null
        val inputBuffer = ByteBuffer.allocateDirect(4 * 64 * 64 * 64 * 3).order(ByteOrder.nativeOrder())
        val sqW = boardRect.width() / 8f
        val sqH = boardRect.height() / 8f
        val pixels = IntArray(64 * 64)
        for (r in 0 until 8) {
            for (c in 0 until 8) {
                val sr = if (playingWhite) r else 7 - r
                val sc = if (playingWhite) c else 7 - c
                val left = (boardRect.left + sc * sqW).toInt().coerceIn(0, bitmap.width - 2)
                val top = (boardRect.top + sr * sqH).toInt().coerceIn(0, bitmap.height - 2)
                val crop = Bitmap.createBitmap(bitmap, left, top, sqW.toInt().coerceIn(1, bitmap.width - left), sqH.toInt().coerceIn(1, bitmap.height - top))
                val resized = Bitmap.createScaledBitmap(crop, 64, 64, true)
                resized.getPixels(pixels, 0, 64, 0, 0, 64, 64)
                crop.recycle(); resized.recycle()
                for (p in pixels) {
                    inputBuffer.putFloat(((p shr 16) and 0xFF) / 255f)
                    inputBuffer.putFloat(((p shr 8) and 0xFF) / 255f)
                    inputBuffer.putFloat((p and 0xFF) / 255f)
                }
            }
        }
        val output = Array(64) { FloatArray(13) }
        interp.run(inputBuffer, output)
        return CharArray(64) { i ->
            var best = 0
            for (k in 1 until 13) if (output[i][k] > output[i][best]) best = k
            labels[best]
        }
    }

    fun close() { interpreter?.close(); interpreter = null }

    private fun loadModelFile(name: String): MappedByteBuffer {
        val afd = context.assets.openFd(name)
        FileInputStream(afd.fileDescriptor).use { fis ->
            return fis.channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength)
        }
    }
}
