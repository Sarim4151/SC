package com.chessvision.overlay.vision

import android.graphics.Bitmap
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin ultra-fast chessboard detector (~8-15 ms on mobile CPUs).
 * Finds the dominant square 8x8 grid region using horizontal & vertical edge periodicity.
 */
object BoardDetector {

    fun detectBoard(bitmap: Bitmap): Rect? {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 200 || h < 200) return null

        // Downscale to width ~240px for speed
        val scale = w / 240f
        val sw = 240
        val sh = (h / scale).toInt().coerceAtLeast(100)
        val small = Bitmap.createScaledBitmap(bitmap, sw, sh, false)
        val pixels = IntArray(sw * sh)
        small.getPixels(pixels, 0, sw, 0, 0, sw, sh)
        small.recycle()

        // Compute row-wise horizontal edge energy to find the vertical span of the board
        val rowEnergy = FloatArray(sh)
        for (y in 1 until sh - 1) {
            var sum = 0f
            val rowOff = y * sw
            for (x in 1 until sw - 1) {
                val p1 = luma(pixels[rowOff + x])
                val p2 = luma(pixels[rowOff + x + 1])
                val p3 = luma(pixels[(y + 1) * sw + x])
                sum += abs(p1 - p2) + abs(p1 - p3)
            }
            rowEnergy[y] = sum / sw
        }

        // Most mobile chess apps place a full-width (or near-full-width) square board centered horizontally.
        // Slide a square window of size S (from 75% to 100% of screen width) to maximize periodic 8x8 border contrast.
        var bestScore = -1f
        var bestRect: Rect? = null

        val candidateSizes = listOf(sw, (sw * 0.96f).toInt(), (sw * 0.92f).toInt(), (sw * 0.86f).toInt())
        for (size in candidateSizes) {
            if (size >= sh) continue
            val left = (sw - size) / 2
            val stepY = 4
            var y = (sh * 0.08f).toInt()
            val maxY = (sh - size - sh * 0.05f).toInt()
            while (y <= maxY) {
                val score = scoreGrid(pixels, sw, left, y, size)
                if (score > bestScore) {
                    bestScore = score
                    bestRect = Rect(
                        (left * scale).toInt().coerceIn(0, w - 1),
                        (y * scale).toInt().coerceIn(0, h - 1),
                        ((left + size) * scale).toInt().coerceIn(1, w),
                        ((y + size) * scale).toInt().coerceIn(1, h)
                    )
                }
                y += stepY
            }
        }

        return if (bestScore > 14f) bestRect else null
    }

    private fun scoreGrid(pixels: IntArray, sw: Int, left: Int, top: Int, size: Int): Float {
        val sq = size / 8f
        var borderContrast = 0f
        var count = 0

        // Check alternating light/dark contrast across 7 internal horizontal & vertical grid lines
        for (i in 1..7) {
            val gx = (left + i * sq).toInt()
            val gy = (top + i * sq).toInt()
            for (k in 0 until 8) {
                val sampleY = (top + (k + 0.5f) * sq).toInt()
                val l1 = luma(pixels[sampleY * sw + max(0, gx - 2)])
                val l2 = luma(pixels[sampleY * sw + min(sw - 1, gx + 2)])
                borderContrast += abs(l1 - l2)

                val sampleX = (left + (k + 0.5f) * sq).toInt()
                val t1 = luma(pixels[max(0, gy - 2) * sw + sampleX])
                val t2 = luma(pixels[(gy + 2) * sw + sampleX])
                borderContrast += abs(t1 - t2)
                count += 2
            }
        }
        return if (count > 0) borderContrast / count else 0f
    }

    private fun luma(argb: Int): Float {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return 0.299f * r + 0.587f * g + 0.114f * b
    }
}
