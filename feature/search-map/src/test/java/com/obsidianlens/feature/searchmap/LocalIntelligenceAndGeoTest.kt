package com.obsidianlens.feature.searchmap

import android.graphics.Bitmap
import android.graphics.Color
import com.obsidianlens.core.mediaindex.ColorTag
import com.obsidianlens.core.mediaindex.MediaItem
import com.obsidianlens.core.mediaindex.db.OfflineGeoNamesIndex
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.StringReader
import kotlin.math.cos
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalIntelligenceAndGeoTest {

    @After
    fun tearDown() {
        OfflineGeoNamesIndex.resetToBuiltIn()
    }

    private fun createSyntheticScene(width: Int, height: Int, variant: Int = 0): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        for (y in 0 until height) {
            val ny = y.toDouble() / height
            for (x in 0 until width) {
                val nx = x.toDouble() / width
                val luma = when (variant) {
                    0 -> {
                        // Distinct mountain/horizon diagonal landscape structure
                        val sky = 210.0 * (1.0 - ny * 0.65)
                        val ridge = if (ny > 0.45 + 0.14 * sin(nx * 5.0)) 45.0 else sky
                        val sun = if ((nx - 0.72) * (nx - 0.72) + (ny - 0.24) * (ny - 0.24) < 0.025) 250.0 else ridge
                        sun
                    }
                    else -> {
                        // Completely different high-frequency checkerboard / vertical stripe scene
                        val stripe = if (((nx * 6.0).toInt() + (ny * 4.0).toInt()) % 2 == 0) 240.0 else 18.0
                        val wave = 128.0 + 100.0 * cos(nx * 14.0 - ny * 9.0)
                        (stripe * 0.6 + wave * 0.4)
                    }
                }
                val v = luma.toInt().coerceIn(0, 255)
                bmp.setPixel(x, y, Color.rgb(v, (v * 0.92).toInt(), (v * 0.85).toInt()))
            }
        }
        return bmp
    }

    private fun createSolidBitmap(r: Int, g: Int, b: Int, size: Int = 48): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(r, g, b))
        return bmp
    }

    private fun dummyMediaItem(
        id: String,
        fp: PerceptualFingerprint,
        isRaw: Boolean = false,
        sizeMb: Float = 4.0f,
        coords: String = "Not tagged",
        locationName: String = "Local",
    ): MediaItem = MediaItem(
        id = id,
        title = id,
        fileName = "$id.jpg",
        folderPath = "/DCIM/Camera/",
        albumName = "Camera",
        sectionKey = "Today",
        sectionSubtitle = "DEC 26",
        timestampLabel = "Dec 26",
        formatSummary = "JPG",
        fileSizeLabel = "$sizeMb MB",
        sizeBytesMb = sizeMb,
        dimensions = "4000 x 3000",
        cameraDevice = "Pixel 9 Pro",
        aperture = "f/1.8",
        shutterSpeed = "1/120s",
        iso = "ISO 100",
        focalLength = "24mm",
        locationName = locationName,
        coordinates = coords,
        isRaw = isRaw,
        fallbackRes = 0,
        dHash = fp.dHash,
        pHash = fp.pHash,
        cropHash = fp.cropHash,
    )

    @Test
    fun perceptualHasher_detectsExactResizedAndCroppedDuplicates_andRejectsUnrelated() {
        val original = createSyntheticScene(128, 128, variant = 0)
        val resized = Bitmap.createScaledBitmap(original, 48, 48, true)
        val cropped = Bitmap.createBitmap(original, 16, 16, 96, 96) // exact center 75% crop
        val unrelated = createSyntheticScene(128, 128, variant = 1)

        val fpOrig = PerceptualHasher.computeFingerprint(original)
        val fpOrigCopy = PerceptualHasher.computeFingerprint(original)
        val fpResized = PerceptualHasher.computeFingerprint(resized)
        val fpCropped = PerceptualHasher.computeFingerprint(cropped)
        val fpUnrelated = PerceptualHasher.computeFingerprint(unrelated)

        // Exact copy has 0 Hamming distance
        assertEquals(0, PerceptualHasher.hammingDistance(fpOrig.dHash, fpOrigCopy.dHash))
        assertEquals(0, PerceptualHasher.hammingDistance(fpOrig.pHash, fpOrigCopy.pHash))

        // Resized copy stays tightly clustered
        val resizedMatch = PerceptualHasher.classifyPair(fpOrig, fpResized)
        assertNotNull("Expected resized copy to match", resizedMatch)
        assertTrue(resizedMatch!!.second <= 6)

        // Center-cropped copy matches via cropHash cross-check
        val croppedMatch = PerceptualHasher.classifyPair(fpOrig, fpCropped)
        assertNotNull("Expected center-cropped copy to match", croppedMatch)
        assertTrue(croppedMatch!!.second <= 8)

        // Unrelated scene is NOT classified as a duplicate
        val unrelatedMatch = PerceptualHasher.classifyPair(fpOrig, fpUnrelated)
        assertNull("Unrelated scene must not match as duplicate", unrelatedMatch)

        // Union-Find DuplicateClusterEngine groups original + resized + cropped and elects RAW master
        val rawMaster = dummyMediaItem("raw_master", fpOrig, isRaw = true, sizeMb = 24.0f)
        val jpgResized = dummyMediaItem("jpg_resized", fpResized, isRaw = false, sizeMb = 1.8f)
        val jpgCropped = dummyMediaItem("jpg_cropped", fpCropped, isRaw = false, sizeMb = 2.4f)
        val distinct = dummyMediaItem("distinct_shot", fpUnrelated, isRaw = false, sizeMb = 5.0f)

        val clusters = DuplicateClusterEngine.clusterItems(
            listOf(jpgResized, distinct, rawMaster, jpgCropped),
        )
        assertEquals(1, clusters.size)
        assertEquals("raw_master", clusters.first().masterItem.id)
        assertEquals(2, clusters.first().duplicateItems.size)
        assertFalse(clusters.first().allItems.any { it.id == "distinct_shot" })
    }

    @Test
    fun offlineColorHistogram_classifiesDominantColorsAndComputesSimilarity() {
        val blue = OfflineColorHistogram.analyze(createSolidBitmap(30, 110, 245))
        val purple = OfflineColorHistogram.analyze(createSolidBitmap(168, 85, 247))
        val green = OfflineColorHistogram.analyze(createSolidBitmap(16, 185, 129))
        val amber = OfflineColorHistogram.analyze(createSolidBitmap(245, 158, 11))
        val crimson = OfflineColorHistogram.analyze(createSolidBitmap(239, 55, 68))

        assertEquals(ColorTag.SAPPHIRE, blue.dominantColor)
        assertEquals(ColorTag.AMETHYST, purple.dominantColor)
        assertEquals(ColorTag.EMERALD, green.dominantColor)
        assertEquals(ColorTag.AMBER, amber.dominantColor)
        assertEquals(ColorTag.CRIMSON, crimson.dominantColor)

        assertTrue(OfflineColorHistogram.similarity(blue, blue) > 0.99f)
        assertTrue(OfflineColorHistogram.similarity(blue, crimson) < 0.15f)
    }

    @Test
    fun offlineGeoNamesIndex_parsesCities1000TsvAndResolvesViaSpatialGrid() {
        val sampleCities1000Tsv = """
            2657928	Zermatt	Zermatt	Zermatt	46.02071	7.74912	P	PPL	CH		VS				5759	1608	1616	Europe/Zurich	2024-01-01
            3833367	Ushuaia	Ushuaia	Ushuaia	-54.80191	-68.30295	P	PPLA	AR		23				58028		45	America/Argentina/Ushuaia	2024-01-01
            2184055	Queenstown	Queenstown	Queenstown	-45.03116	168.66264	P	PPL	NZ		F7				16000		310	Pacific/Auckland	2024-01-01
        """.trimIndent()

        val loaded = OfflineGeoNamesIndex.loadFromTsvReader(BufferedReader(StringReader(sampleCities1000Tsv)))
        assertEquals(3, loaded)
        assertTrue(OfflineGeoNamesIndex.isCities1000Loaded)

        assertEquals("Zermatt, CH", OfflineGeoNamesIndex.resolveCity(46.025, 7.752))
        assertEquals("Ushuaia, AR", OfflineGeoNamesIndex.resolveCity(-54.80, -68.31))
        assertEquals("Queenstown, NZ", OfflineGeoNamesIndex.resolveCity(-45.03, 168.67))
        // Mid-Pacific point far from any loaded town
        assertNull(OfflineGeoNamesIndex.resolveCity(0.5, -140.0))
    }

    @Test
    fun optInGeoMapPolicy_blocksExternalTilesUntilOptInAndClustersMarkers() {
        // Default unselected & offline vector layers MUST never produce external tile URLs
        assertNull(OptInGeoMapPolicy.tileUrlFor(MapLayerChoice.NONE_UNSELECTED, 5, 16, 18))
        assertNull(OptInGeoMapPolicy.tileUrlFor(MapLayerChoice.OFFLINE_VECTOR_GRID, 5, 16, 18))

        // Opted-in OSM layers use open OpenStreetMap tile servers, never Google Maps
        val osmStd = OptInGeoMapPolicy.tileUrlFor(MapLayerChoice.OSM_STANDARD, 6, 37, 37)
        val osmTopo = OptInGeoMapPolicy.tileUrlFor(MapLayerChoice.OSM_TOPO, 6, 37, 37)
        assertEquals("https://tile.openstreetmap.org/6/37/37.png", osmStd)
        assertEquals("https://a.tile.opentopomap.org/6/37/37.png", osmTopo)
        assertFalse(osmStd!!.contains("google", ignoreCase = true))
        assertFalse(osmTopo!!.contains("google", ignoreCase = true))

        // Coordinate parser & spatial clustering across zoom levels
        val fp = PerceptualFingerprint(1L, 2L, 3L)
        val kzn1 = dummyMediaItem("k1", fp, coords = "29.3282° S, 31.2940° E", locationName = "KwaDukuza, ZA")
        val kzn2 = dummyMediaItem("k2", fp, coords = "29.5391° S, 31.2144° E", locationName = "Ballito, ZA")
        val tokyo = dummyMediaItem("jp1", fp, coords = "35.6938° N, 139.7034° E", locationName = "Shinjuku, JP")

        assertNotNull(kzn1.resolvedLatLon())
        assertTrue(kzn1.resolvedLatLon()!!.first < 0.0)
        assertTrue(kzn1.resolvedLatLon()!!.second > 0.0)

        // Low zoom merges nearby KwaDukuza + Ballito into 1 cluster, keeps Tokyo separate (2 total)
        val lowZoomClusters = OptInGeoMapPolicy.clusterGeotaggedItems(listOf(kzn1, kzn2, tokyo), zoomLevel = 2.0f)
        assertEquals(2, lowZoomClusters.size)

        // High zoom splits KwaDukuza and Ballito into separate pins (3 total)
        val highZoomClusters = OptInGeoMapPolicy.clusterGeotaggedItems(listOf(kzn1, kzn2, tokyo), zoomLevel = 10.0f)
        assertEquals(3, highZoomClusters.size)
    }
}
