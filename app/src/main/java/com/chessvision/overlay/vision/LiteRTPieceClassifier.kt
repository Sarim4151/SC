package com.chessvision.overlay.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.util.Log
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/**
 * Optional on-device LiteRT 13-class 64-square batch classifier.
 * If app/src/main/assets/chess_pieces.tflite is present, this enables full mid-game board
 * scanning from any arbitrary position in ~15-25 ms.
 */
class LiteRTPieceClassifier(private val context: Context) {

    private var interpreter: Interpreter? = null
    private val labels = charArrayOf('.', 'P', 'N', 'B', 'R', 'Q', 'K', 'p', 'n', 'b', 'r', 'q', 'k')

    val isAvailable: Boolean
        get() = interpreter != null

    init {
        try {
            val buffer = loadModelFile(MODEL_FILE)
            val options = Interpreter.Options().apply {
                numThreads = 4
            }
            interpreter = Interpreter(buffer, options)
            Log.i(TAG, "Loaded optional LiteRT piece classifier: $MODEL_FILE")
        } catch (_: Exception) {
            // Model not bundled yet; hybrid move-delta tracker handles real-time play automatically.
            interpreter = null
        }
    }

    fun classifyBoard(bitmap: Bitmap, boardRect: Rect, playingWhite: Boolean): CharArray? {
        val interp = interpreter ?: return null
        val inputBuffer = ByteBuffer.allocateDirect(4 * 64 * INPUT_SIZE * INPUT_SIZE * 3)
            .order(ByteOrder.nativeOrder())

        val sqW = boardRect.width() / 8f
        val sqH = boardRect.height() / 8f
        val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)

        for (boardRow in 0 until 8) {
            for (boardCol in 0 until 8) {
                val screenRow = if (playingWhite) boardRow else 7 - boardRow
                val screenCol = if (playingWhite) boardCol else 7 - boardCol

                val left = (boardRect.left + screenCol * sqW).toInt().coerceIn(0, bitmap.width - 2)
                val top = (boardRect.top + screenRow * sqH).toInt().coerceIn(0, bitmap.height - 2)
                val w = sqW.toInt().coerceIn(1, bitmap.width - left)
                val h = sqH.toInt().coerceIn(1, bitmap.height - top)

                val crop = Bitmap.createBitmap(bitmap, left, top, w, h)
                val resized = Bitmap.createScaledBitmap(crop, INPUT_SIZE, INPUT_SIZE, true)
                resized.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
                crop.recycle()
                resized.recycle()

                for (p in pixels) {
                    inputBuffer.putFloat(((p shr 16) and 0xFF) / 255f)
                    inputBuffer.putFloat(((p shr 8) and 0xFF) / 255f)
                    inputBuffer.putFloat((p and 0xFF) / 255f)
                }
            }
        }

        val output = Array(64) { FloatArray(13) }
        interp.run(inputBuffer, output)

        val result = CharArray(64)
        for (i in 0 until 64) {
            var bestIdx = 0
            var bestVal = output[i][0]
            for (c in 1 until 13) {
                if (output[i][c] > bestVal) {
                    bestVal = output[i][c]
                    bestIdx = c
                }
            }
            result[i] = labels[bestIdx]
        }
        return result
    }

    fun close() {
        interpreter?.close()
        interpreter = null
    }

    private fun loadModelFile(assetName: String): MappedByteBuffer {
        val afd = context.assets.openFd(assetName)
        FileInputStream(afd.fileDescriptor).use { fis ->
            val channel = fis.channel
            return channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength)
        }
    }

    companion object {
        private const val TAG = "LiteRTPieceClassifier"
        private const val MODEL_FILE = "chess_pieces.tflite"
        private const val INPUT_SIZE = 64
    }
}
