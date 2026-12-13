package ir.aks_yar.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.security.MessageDigest
import kotlin.math.abs

data class Analysis(
    val sha256: String,
    val dHash: Long,
    val sharpness: Double,
    val exposure: Double
)

object PhotoAnalyzer {

    // Block body is required because this function uses early returns (return null).
    fun analyze(context: Context, uri: Uri): Analysis? {
        return try {
            // Hash the original file as a stream to avoid loading a full-resolution
            // photo into memory just for SHA-256.
            val digest = MessageDigest.getInstance("SHA-256")
            context.contentResolver.openInputStream(uri)?.use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (count > 0) digest.update(buffer, 0, count)
                }
            } ?: return null

            val sha = digest.digest().joinToString("") { byte ->
                "%02x".format(byte)
            }

            val bounds = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            context.contentResolver.openInputStream(uri)?.use { input ->
                BitmapFactory.decodeStream(input, null, bounds)
            } ?: return null

            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            val options = BitmapFactory.Options().apply {
                inSampleSize = calculateSample(bounds.outWidth, bounds.outHeight)
                inPreferredConfig = Bitmap.Config.RGB_565
            }

            val bitmap = context.contentResolver.openInputStream(uri)?.use { input ->
                BitmapFactory.decodeStream(input, null, options)
            } ?: return null

            try {
                val small = Bitmap.createScaledBitmap(bitmap, 9, 8, true)
                var hash = 0L

                for (y in 0 until 8) {
                    for (x in 0 until 8) {
                        val left = gray(small.getPixel(x, y))
                        val right = gray(small.getPixel(x + 1, y))
                        hash = (hash shl 1) or if (left > right) 1L else 0L
                    }
                }
                small.recycle()

                val sample64 = Bitmap.createScaledBitmap(bitmap, 64, 64, true)
                try {
                    var mean = 0.0
                    var sharp = 0.0
                    var count = 0

                    for (y in 1 until 63) {
                        for (x in 1 until 63) {
                            val value = gray(sample64.getPixel(x, y))
                            sharp += abs(value - gray(sample64.getPixel(x - 1, y)))
                            sharp += abs(value - gray(sample64.getPixel(x, y - 1)))
                            mean += value
                            count++
                        }
                    }

                    val exposure =
                        1.0 - abs((mean / count) - 128.0) / 128.0

                    Analysis(
                        sha256 = sha,
                        dHash = hash,
                        sharpness = sharp / count,
                        exposure = exposure.coerceIn(0.0, 1.0)
                    )
                } finally {
                    if (sample64 !== bitmap) sample64.recycle()
                }
            } finally {
                bitmap.recycle()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun calculateSample(width: Int, height: Int): Int {
        var sample = 1
        while (maxOf(width, height) / (sample * 2) >= 1600) {
            sample *= 2
        }
        return sample
    }

    private fun gray(color: Int): Double {
        val red = (color shr 16) and 255
        val green = (color shr 8) and 255
        val blue = color and 255
        return 0.299 * red + 0.587 * green + 0.114 * blue
    }
}
