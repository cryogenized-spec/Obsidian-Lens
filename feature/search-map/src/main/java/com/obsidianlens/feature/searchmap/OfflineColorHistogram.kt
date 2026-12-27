package com.obsidianlens.feature.searchmap

import android.graphics.Bitmap
import android.graphics.Color
import com.obsidianlens.core.mediaindex.ColorTag
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Downsampled offline RGB -> HSL color histogram engine with zero external dependencies.
 * Extracts a 5-bucket perceptual palette aligned to [ColorTag] plus a 12-bin hue histogram
 * for dominant-color filtering and visual color similarity.
 */
data class ColorHistogramResult(
    val dominantColor: ColorTag,
    val bucketWeights: Map<ColorTag, Float>,
    val hueBins12: FloatArray,
    val averageSaturation: Float,
    val averageLightness: Float,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ColorHistogramResult) return false
        return dominantColor == other.dominantColor &&
            bucketWeights == other.bucketWeights &&
            hueBins12.contentEquals(other.hueBins12) &&
            averageSaturation == other.averageSaturation &&
            averageLightness == other.averageLightness
    }

    override fun hashCode(): Int {
        var result = dominantColor.hashCode()
        result = 31 * result + bucketWeights.hashCode()
        result = 31 * result + hueBins12.contentHashCode()
        result = 31 * result + averageSaturation.hashCode()
        result = 31 * result + averageLightness.hashCode()
        return result
    }
}

object OfflineColorHistogram {

    private const val SAMPLE_GRID = 32

    fun analyze(bitmap: Bitmap): ColorHistogramResult {
        val w = bitmap.width.coerceAtLeast(1)
        val h = bitmap.height.coerceAtLeast(1)
        val stepX = max(1, w / SAMPLE_GRID)
        val stepY = max(1, h / SAMPLE_GRID)

        val hueBins = FloatArray(12)
        val tagAccum = FloatArray(ColorTag.entries.size)
        var totalWeight = 0f
        var satSum = 0f
        var lightSum = 0f
        var pixelCount = 0

        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val pixel = bitmap.getPixel(x, y)
                val r = Color.red(pixel) / 255f
                val g = Color.green(pixel) / 255f
                val b = Color.blue(pixel) / 255f

                val (hue, sat, light) = rgbToHsl(r, g, b)
                satSum += sat
                lightSum += light
                pixelCount++

                // Weight chromatic mid-tone pixels higher than pure black/white shadows/highlights
                val lightnessWeight = 1f - abs(light * 2f - 1f) * 0.7f
                val weight = if (sat >= 0.14f && light in 0.08f..0.94f) {
                    (sat * lightnessWeight).coerceAtLeast(0.05f)
                } else {
                    0.02f
                }

                val bin = ((hue / 30f).toInt() % 12 + 12) % 12
                hueBins[bin] += weight

                val tag = mapHueToColorTag(hue, sat, light)
                tagAccum[tag.ordinal] += weight
                totalWeight += weight

                x += stepX
            }
            y += stepY
        }

        val safeTotal = totalWeight.coerceAtLeast(1e-5f)
        for (i in hueBins.indices) {
            hueBins[i] /= safeTotal
        }

        val weights = ColorTag.entries.associateWith { tag ->
            (tagAccum[tag.ordinal] / safeTotal).coerceIn(0f, 1f)
        }

        val dominant = weights.maxByOrNull { it.value }?.key ?: ColorTag.SAPPHIRE
        val countF = pixelCount.coerceAtLeast(1).toFloat()

        return ColorHistogramResult(
            dominantColor = dominant,
            bucketWeights = weights,
            hueBins12 = hueBins,
            averageSaturation = satSum / countF,
            averageLightness = lightSum / countF,
        )
    }

    /**
     * Cosine similarity `[0.0, 1.0]` between two 12-bin HSL hue histograms.
     */
    fun similarity(a: ColorHistogramResult, b: ColorHistogramResult): Float {
        var dot = 0f
        var normA = 0f
        var normB = 0f
        for (i in 0 until 12) {
            val va = a.hueBins12[i]
            val vb = b.hueBins12[i]
            dot += va * vb
            normA += va * va
            normB += vb * vb
        }
        val denom = sqrt(normA) * sqrt(normB)
        return if (denom > 1e-6f) (dot / denom).coerceIn(0f, 1f) else 0f
    }

    internal fun rgbToHsl(r: Float, g: Float, b: Float): Triple<Float, Float, Float> {
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val delta = maxC - minC
        val l = (maxC + minC) / 2f

        if (delta < 1e-5f) {
            return Triple(0f, 0f, l)
        }

        val s = delta / (1f - abs(2f * l - 1f)).coerceAtLeast(1e-5f)
        var h = when (maxC) {
            r -> ((g - b) / delta) % 6f
            g -> ((b - r) / delta) + 2f
            else -> ((r - g) / delta) + 4f
        } * 60f
        if (h < 0f) h += 360f
        return Triple(h, s.coerceIn(0f, 1f), l.coerceIn(0f, 1f))
    }

    private fun mapHueToColorTag(hue: Float, saturation: Float, lightness: Float): ColorTag {
        // Low-saturation scenes fall back to cool Sapphire (dark/neutral) or warm Amber
        if (saturation < 0.12f) {
            return if (lightness > 0.65f) ColorTag.AMBER else ColorTag.SAPPHIRE
        }
        return when {
            hue < 18f || hue >= 330f -> ColorTag.CRIMSON
            hue < 72f -> ColorTag.AMBER
            hue < 168f -> ColorTag.EMERALD
            hue < 258f -> ColorTag.SAPPHIRE
            else -> ColorTag.AMETHYST
        }
    }
}
