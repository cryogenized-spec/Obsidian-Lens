package com.obsidianlens.feature.searchmap

import android.graphics.Bitmap
import android.graphics.Color
import com.obsidianlens.core.mediaindex.MediaItem
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure-Kotlin perceptual image hashing (`dHash`, DCT `pHash`, and center-crop `dHash`)
 * with zero ML weights or native dependencies. Surfaces exact, resized, recompressed,
 * cropped, and burst-shot duplicates completely offline.
 */
data class PerceptualFingerprint(
    val dHash: Long,
    val pHash: Long,
    val cropHash: Long,
)

enum class DuplicateMatchKind(val badgeLabel: String) {
    EXACT("EXACT"),
    RESIZED("RESIZED"),
    CROPPED("CROPPED"),
    BURST("BURST"),
}

data class DuplicateCluster(
    val groupId: String,
    val masterItem: MediaItem,
    val duplicateItems: List<MediaItem>,
    val matchKind: DuplicateMatchKind,
    val minHammingDistance: Int,
) {
    val allItems: List<MediaItem> get() = listOf(masterItem) + duplicateItems
    val reclaimableBytes: Long
        get() = duplicateItems.sumOf { (it.sizeBytesMb * 1024f * 1024f).toLong().coerceAtLeast(0L) }
}

object PerceptualHasher {

    private const val PHASH_SIZE = 32
    private const val PHASH_LOW_FREQ = 8

    // Precomputed 32x32 Type-II DCT cosine LUT: cos((2*x + 1) * u * PI / (2 * 32))
    private val dctCosineLut: Array<DoubleArray> by lazy {
        Array(PHASH_SIZE) { u ->
            DoubleArray(PHASH_SIZE) { x ->
                cos(((2 * x + 1) * u * PI) / (2.0 * PHASH_SIZE))
            }
        }
    }

    private val dctAlpha: DoubleArray by lazy {
        DoubleArray(PHASH_SIZE) { u ->
            if (u == 0) sqrt(1.0 / PHASH_SIZE) else sqrt(2.0 / PHASH_SIZE)
        }
    }

    fun computeFingerprint(bitmap: Bitmap): PerceptualFingerprint {
        val dHash = computeDHash(bitmap)
        val pHash = computePHash(bitmap)
        val cropHash = computeCenterCropDHash(bitmap)
        return PerceptualFingerprint(dHash = dHash, pHash = pHash, cropHash = cropHash)
    }

    /**
     * 64-bit horizontal difference hash (`dHash`) over a 9x8 grayscale downsample.
     * Resilient to scaling, aspect tweaks, and light exposure shifts.
     */
    fun computeDHash(bitmap: Bitmap): Long {
        val luma = sampleGrayscaleGrid(
            bitmap = bitmap,
            targetWidth = 9,
            targetHeight = 8,
            cropFraction = 1.0f,
        )
        return encodeDHashFrom9x8(luma)
    }

    /**
     * 64-bit `dHash` computed over the central 75% region so cropped copies share
     * a near-identical center signature with the uncropped original.
     */
    fun computeCenterCropDHash(bitmap: Bitmap, cropFraction: Float = 0.75f): Long {
        val luma = sampleGrayscaleGrid(
            bitmap = bitmap,
            targetWidth = 9,
            targetHeight = 8,
            cropFraction = cropFraction.coerceIn(0.5f, 1.0f),
        )
        return encodeDHashFrom9x8(luma)
    }

    /**
     * 64-bit DCT perceptual hash (`pHash`) over a 32x32 grayscale downsample.
     * Takes the top-left 8x8 low-frequency DCT coefficients (excluding DC (0,0))
     * and sets bits above the median coefficient value.
     */
    fun computePHash(bitmap: Bitmap): Long {
        val gray = sampleGrayscaleGrid(
            bitmap = bitmap,
            targetWidth = PHASH_SIZE,
            targetHeight = PHASH_SIZE,
            cropFraction = 1.0f,
        )

        // Separable 2D Type-II DCT: rows first, then columns (only top 8x8 needed)
        val rowDct = Array(PHASH_SIZE) { DoubleArray(PHASH_LOW_FREQ) }
        for (y in 0 until PHASH_SIZE) {
            val rowOffset = y * PHASH_SIZE
            for (u in 0 until PHASH_LOW_FREQ) {
                var sum = 0.0
                val cosRow = dctCosineLut[u]
                for (x in 0 until PHASH_SIZE) {
                    sum += gray[rowOffset + x] * cosRow[x]
                }
                rowDct[y][u] = dctAlpha[u] * sum
            }
        }

        val lowFreq = DoubleArray(PHASH_LOW_FREQ * PHASH_LOW_FREQ)
        for (v in 0 until PHASH_LOW_FREQ) {
            val cosCol = dctCosineLut[v]
            val alphaV = dctAlpha[v]
            for (u in 0 until PHASH_LOW_FREQ) {
                var sum = 0.0
                for (y in 0 until PHASH_SIZE) {
                    sum += rowDct[y][u] * cosCol[y]
                }
                lowFreq[v * PHASH_LOW_FREQ + u] = alphaV * sum
            }
        }

        // Compute median excluding DC component at index 0
        val acValues = lowFreq.copyOfRange(1, lowFreq.size)
        acValues.sort()
        val median = acValues[acValues.size / 2]

        var hash = 0L
        for (i in 0 until 64) {
            if (i == 0) continue // keep DC bit 0 deterministic
            if (lowFreq[i] > median) {
                hash = hash or (1L shl i)
            }
        }
        return hash
    }

    fun hammingDistance(hashA: Long, hashB: Long): Int =
        java.lang.Long.bitCount(hashA xor hashB)

    fun classifyPair(
        a: PerceptualFingerprint,
        b: PerceptualFingerprint,
        sameBucketBurstHint: Boolean = false,
    ): Pair<DuplicateMatchKind, Int>? {
        val dDist = hammingDistance(a.dHash, b.dHash)
        val pDist = hammingDistance(a.pHash, b.pHash)
        val cDist = hammingDistance(a.cropHash, b.cropHash)
        // Cross-check uncropped center vs cropped full dHash to catch cropped copies
        val crossCropDist = min(
            hammingDistance(a.cropHash, b.dHash),
            hammingDistance(a.dHash, b.cropHash),
        )
        val bestCropDist = min(cDist, crossCropDist)

        return when {
            dDist <= 2 && pDist <= 2 -> DuplicateMatchKind.EXACT to min(dDist, pDist)
            dDist <= 6 || pDist <= 6 -> DuplicateMatchKind.RESIZED to min(dDist, pDist)
            bestCropDist <= 8 -> DuplicateMatchKind.CROPPED to bestCropDist
            pDist <= 10 || (sameBucketBurstHint && pDist <= 14) -> DuplicateMatchKind.BURST to pDist
            else -> null
        }
    }

    private fun encodeDHashFrom9x8(luma: DoubleArray): Long {
        var hash = 0L
        var bitIndex = 0
        for (y in 0 until 8) {
            val rowStart = y * 9
            for (x in 0 until 8) {
                if (luma[rowStart + x] > luma[rowStart + x + 1]) {
                    hash = hash or (1L shl bitIndex)
                }
                bitIndex++
            }
        }
        return hash
    }

    /**
     * Area-averaged grayscale downsample directly from the bitmap without allocating
     * intermediate scaled Bitmaps (keeps peak memory near zero in WorkManager).
     */
    private fun sampleGrayscaleGrid(
        bitmap: Bitmap,
        targetWidth: Int,
        targetHeight: Int,
        cropFraction: Float,
    ): DoubleArray {
        val w = bitmap.width.coerceAtLeast(1)
        val h = bitmap.height.coerceAtLeast(1)

        val cropW = (w * cropFraction).roundToInt().coerceIn(1, w)
        val cropH = (h * cropFraction).roundToInt().coerceIn(1, h)
        val startX = (w - cropW) / 2
        val startY = (h - cropH) / 2

        val pixels = IntArray(cropW * cropH)
        bitmap.getPixels(pixels, 0, cropW, startX, startY, cropW, cropH)

        val out = DoubleArray(targetWidth * targetHeight)
        val scaleX = cropW.toDouble() / targetWidth
        val scaleY = cropH.toDouble() / targetHeight

        for (ty in 0 until targetHeight) {
            val y0 = (ty * scaleY).toInt().coerceIn(0, cropH - 1)
            val y1 = max(y0 + 1, ((ty + 1) * scaleY).toInt().coerceAtMost(cropH))
            for (tx in 0 until targetWidth) {
                val x0 = (tx * scaleX).toInt().coerceIn(0, cropW - 1)
                val x1 = max(x0 + 1, ((tx + 1) * scaleX).toInt().coerceAtMost(cropW))

                var lumaSum = 0.0
                var count = 0
                for (py in y0 until y1) {
                    val row = py * cropW
                    for (px in x0 until x1) {
                        val c = pixels[row + px]
                        val r = Color.red(c)
                        val g = Color.green(c)
                        val b = Color.blue(c)
                        // BT.601 perceptual luminance
                        lumaSum += 0.299 * r + 0.587 * g + 0.114 * b
                        count++
                    }
                }
                out[ty * targetWidth + tx] = if (count > 0) lumaSum / count else 0.0
            }
        }
        return out
    }
}

/**
 * Union-Find duplicate & burst clustering engine over [MediaItem] fingerprints.
 * Elects the best master shot (RAW preferred, then highest pixel area / file size).
 */
object DuplicateClusterEngine {

    fun clusterItems(items: List<MediaItem>): List<DuplicateCluster> {
        val active = items.filter { !it.isTrashed && !it.isInVault }
        val hashed = active.filter { it.dHash != null && it.pHash != null }
        if (hashed.size < 2) return emptyList()

        val n = hashed.size
        val parent = IntArray(n) { it }
        val bestMatchKind = HashMap<Int, DuplicateMatchKind>()
        val bestDist = HashMap<Int, Int>()

        fun find(i: Int): Int {
            var cur = i
            while (parent[cur] != cur) {
                parent[cur] = parent[parent[cur]]
                cur = parent[cur]
            }
            return cur
        }

        fun union(i: Int, j: Int, kind: DuplicateMatchKind, dist: Int) {
            val ri = find(i)
            val rj = find(j)
            if (ri != rj) {
                parent[rj] = ri
                val existingKind = bestMatchKind[ri]
                val otherKind = bestMatchKind[rj]
                bestMatchKind[ri] = pickStrongerKind(kind, existingKind, otherKind)
                bestDist[ri] = minOf(
                    dist,
                    bestDist[ri] ?: Int.MAX_VALUE,
                    bestDist[rj] ?: Int.MAX_VALUE,
                )
            } else {
                bestMatchKind[ri] = pickStrongerKind(kind, bestMatchKind[ri], null)
                bestDist[ri] = min(dist, bestDist[ri] ?: Int.MAX_VALUE)
            }
        }

        for (i in 0 until n) {
            val itemA = hashed[i]
            val fpA = PerceptualFingerprint(
                dHash = itemA.dHash ?: continue,
                pHash = itemA.pHash ?: continue,
                cropHash = itemA.cropHash ?: itemA.dHash ?: continue,
            )
            for (j in i + 1 until n) {
                val itemB = hashed[j]
                val fpB = PerceptualFingerprint(
                    dHash = itemB.dHash ?: continue,
                    pHash = itemB.pHash ?: continue,
                    cropHash = itemB.cropHash ?: itemB.dHash ?: continue,
                )
                val sameBucketBurst = itemA.albumName == itemB.albumName &&
                    itemA.sectionKey == itemB.sectionKey
                val match = PerceptualHasher.classifyPair(fpA, fpB, sameBucketBurst)
                if (match != null) {
                    union(i, j, match.first, match.second)
                }
            }
        }

        val groups = HashMap<Int, MutableList<MediaItem>>()
        for (i in 0 until n) {
            val root = find(i)
            groups.getOrPut(root) { mutableListOf() }.add(hashed[i])
        }

        return groups.entries
            .filter { it.value.size > 1 }
            .mapIndexed { idx, (root, members) ->
                val sorted = members.sortedWith(
                    compareByDescending<MediaItem> { it.isRaw }
                        .thenByDescending { it.isHdr }
                        .thenByDescending { it.isFavorite }
                        .thenByDescending { it.sizeBytesMb },
                )
                DuplicateCluster(
                    groupId = "phash_group_${idx + 1}",
                    masterItem = sorted.first(),
                    duplicateItems = sorted.drop(1),
                    matchKind = bestMatchKind[root] ?: DuplicateMatchKind.BURST,
                    minHammingDistance = bestDist[root] ?: 0,
                )
            }
            .sortedByDescending { it.reclaimableBytes }
    }

    private fun pickStrongerKind(
        a: DuplicateMatchKind,
        b: DuplicateMatchKind?,
        c: DuplicateMatchKind?,
    ): DuplicateMatchKind {
        val candidates = listOfNotNull(a, b, c)
        return candidates.minBy { it.ordinal }
    }
}
