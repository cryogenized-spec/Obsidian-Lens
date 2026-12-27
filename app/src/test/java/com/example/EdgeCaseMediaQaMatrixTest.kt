package com.example

import android.Manifest
import android.app.Application
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.obsidianlens.core.decoders.DecodeStage
import com.obsidianlens.core.decoders.FormatMagicDetector
import com.obsidianlens.core.decoders.LibRawInvoker
import com.obsidianlens.core.decoders.Media3LgplAudioPolicy
import com.obsidianlens.core.decoders.MediaEdgeCaseGuards
import com.obsidianlens.core.decoders.MediaFormatKind
import com.obsidianlens.core.decoders.RawDecoderRouter
import com.obsidianlens.core.decoders.RawEmbeddedPreviewExtractor
import com.obsidianlens.core.decoders.StructuredMetadataReader
import com.obsidianlens.core.decoders.VideoAudioEngine
import com.obsidianlens.core.mediaindex.BundledMediaDrawables
import com.obsidianlens.core.mediaindex.MediaAccessLevel
import com.obsidianlens.core.mediaindex.MediaPermissions
import com.obsidianlens.core.mediaindex.db.MediaEntityMapper
import com.obsidianlens.core.mediaindex.db.MediaIndexEntity
import com.obsidianlens.feature.searchmap.OfflineColorHistogram
import com.obsidianlens.feature.searchmap.PerceptualHasher
import com.obsidianlens.feature.viewer.resolveTargetWindowColorMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Obsidian Lens v1.0 Edge-Case Media QA Matrix:
 * 1. 10-bit / Ultra HDR gain-map JPEGs (API 34+ toggle vs SDR fallback)
 * 2. Corrupted / Epoch-0 EXIF fallbacks
 * 3. 50–100 MB RAW + JPEG pairs (fast-path embedded preview vs LibRaw on zoom)
 * 4. 100+ MP panoramas (extreme 1:8 aspect ratios)
 * 5. 4K MKV with AC-3 / DTS / E-AC-3 / TrueHD audio (LGPL-only, 0 GPL)
 * 6. Android 14+ partial-access revoke / reselect lifecycle
 * 7. Animated WebP / AVIF / JXL frame timing normalization
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EdgeCaseMediaQaMatrixTest {

    private val dummyDrawables = BundledMediaDrawables(
        coastalCliff = 0,
        surfAction = 0,
        neonStreet = 0,
        mountainMist = 0,
    )

    // 1. 10-bit / Ultra HDR gain-map JPEGs (API 34+ toggle)
    @Test
    fun qaMatrix_1_ultraHdrGainMapDetectionAndApi34Toggle() {
        val ultraHdrXmpHeader =
            ("\u00FF\u00D8\u00FF\u00E1http://ns.adobe.com/hdr-gain-map/1.0/ hdrgm:Version=\"1.0\"")
                .toByteArray(Charsets.ISO_8859_1)
        val isoGainMapHeader =
            ("\u00FF\u00D8\u00FF\u00E2urn:iso:std:iso:ts:21496:-1")
                .toByteArray(Charsets.ISO_8859_1)
        val standardSdrHeader =
            ("\u00FF\u00D8\u00FF\u00E0JFIF\u0000standard sRGB JPEG")
                .toByteArray(Charsets.ISO_8859_1)

        assertTrue(MediaEdgeCaseGuards.hasUltraHdrGainMapSignature(ultraHdrXmpHeader))
        assertTrue(MediaEdgeCaseGuards.hasUltraHdrGainMapSignature(isoGainMapHeader))
        assertFalse(MediaEdgeCaseGuards.hasUltraHdrGainMapSignature(standardSdrHeader))

        // API 34+ with toggle ON + HDR content -> COLOR_MODE_HDR
        assertEquals(
            ActivityInfo.COLOR_MODE_HDR,
            resolveTargetWindowColorMode(
                apiLevel = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                hdrEnabled = true,
                contentHasHdr = true,
            ),
        )
        // API 34+ with toggle OFF -> SDR fallback (COLOR_MODE_DEFAULT)
        assertEquals(
            ActivityInfo.COLOR_MODE_DEFAULT,
            resolveTargetWindowColorMode(
                apiLevel = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                hdrEnabled = false,
                contentHasHdr = true,
            ),
        )
        // Pre-API 34 -> safe SDR fallback
        assertEquals(
            ActivityInfo.COLOR_MODE_DEFAULT,
            resolveTargetWindowColorMode(
                apiLevel = Build.VERSION_CODES.TIRAMISU,
                hdrEnabled = true,
                contentHasHdr = true,
            ),
        )
    }

    // 2. Corrupted / Epoch-0 EXIF fallbacks
    @Test
    fun qaMatrix_2_corruptedAndEpochZeroExifFallbacks() {
        val corruptJpegExif = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(),
            0x00, 0x10, 0x45, 0x78, 0x69, 0x66, 0x00, 0x00,
            0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte(), 0xEF.toByte(),
        )
        val snapshot = StructuredMetadataReader.inspectBytes(corruptJpegExif, "image/jpeg")
        assertEquals(1, snapshot.orientation) // ExifInterface.ORIENTATION_NORMAL
        assertFalse(snapshot.hasGps)

        // Epoch-0 dateTaken with valid dateModified -> falls back cleanly (never Jan 1970)
        val validModifiedSec = 1_766_707_200L // Dec 26, 2025
        val entityWithEpochZero = MediaIndexEntity(
            id = 9001L,
            uri = "content://media/external/images/media/9001",
            volumeName = "external_primary",
            bucketId = 42L,
            bucketName = "Camera",
            relativePath = "DCIM/Camera/",
            displayName = "CORRUPT_EXIF.jpg",
            dateTaken = 0L,
            dateModified = validModifiedSec,
            generationModified = 1L,
            width = 4000,
            height = 3000,
            sizeBytes = 2_400_000L,
            mimeType = "image/jpeg",
            duration = 0L,
            isFavorite = false,
            isTrashed = false,
            isInVault = false,
            latLon = "0.0,0.0",
            tags = "",
            exifJson = "{CORRUPTED_JSON",
        )
        val mapped = MediaEntityMapper.toDomain(entityWithEpochZero, dummyDrawables)
        assertFalse("Must never show Jan 1970", mapped.sectionKey.contains("1970"))
        assertNull("0.0,0.0 sentinel must not resolve as valid GPS pin", mapped.resolvedLatLon())

        // Both dateTaken = 1000L (1970) and dateModified = 0L -> Undated / Unknown date
        val undatedEntity = entityWithEpochZero.copy(id = 9002L, dateTaken = 1000L, dateModified = 0L)
        val mappedUndated = MediaEntityMapper.toDomain(undatedEntity, dummyDrawables)
        assertEquals("Undated", mappedUndated.sectionKey)
        assertEquals("Unknown date", mappedUndated.timestampLabel)
    }

    // 3. 50–100 MB RAW + JPEG pairs
    @Test
    fun qaMatrix_3_largeRawPlusJpegPairsAndTwoStageDecoderIsolation() {
        val pairs = MediaEdgeCaseGuards.groupRawJpegPairs(
            listOf(
                "DSC04821.ARW",
                "DSC04821.JPG",
                "IMG_9910.CR3",
                "IMG_9910.jpeg",
                "DSCF0102.RAF",
                "STANDALONE.JPG",
            ),
        )
        assertEquals(3, pairs.size)
        assertEquals("DSC04821.JPG", pairs.first { it.rawFileName == "DSC04821.ARW" }.jpegSidecarFileName)
        assertEquals("IMG_9910.jpeg", pairs.first { it.rawFileName == "IMG_9910.CR3" }.jpegSidecarFileName)
        assertNull(pairs.first { it.rawFileName == "DSCF0102.RAF" }.jpegSidecarFileName)

        // Build synthetic Fujifilm RAF with embedded JPEG preview at offset 160
        val fakeJpeg = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
            0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01,
            0x01, 0x01, 0x00, 0x48, 0x00, 0x48, 0x00, 0x00,
            0xFF.toByte(), 0xDA.toByte(), 0xFF.toByte(), 0xD9.toByte(),
        )
        val rafBytes = ByteArray(256)
        "FUJIFILMCCD-RAW ".toByteArray(Charsets.US_ASCII).copyInto(rafBytes, 0)
        ByteBuffer.wrap(rafBytes, 84, 8).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(160) // JPEG offset
            putInt(fakeJpeg.size) // JPEG length
        }
        fakeJpeg.copyInto(rafBytes, 160)

        val preview = RawEmbeddedPreviewExtractor.extractFromBytes(rafBytes, "DSCF0102.RAF", "image/x-fuji-raf")
        assertNotNull(preview)
        assertEquals(fakeJpeg.size, preview!!.jpegBytes.size)

        // Verify LibRaw is NEVER invoked on THUMBNAIL_GRID, and ONLY invoked on FULLSCREEN_ZOOM/EXPORT
        var libRawInvocations = 0
        val spyLibRaw = LibRawInvoker { _, _ ->
            libRawInvocations++
            Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        }
        val fakePreviewDecoder: (ByteArray, Int) -> Bitmap? = { _, _ ->
            Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        }

        val gridResult = RawDecoderRouter.decodeBytesForStage(
            rawBytes = rafBytes,
            stage = DecodeStage.THUMBNAIL_GRID,
            fileName = "DSCF0102.RAF",
            optionalCodecsEnabled = true,
            libRawNativePresent = true,
            libRawInvoker = spyLibRaw,
            previewBitmapDecoder = fakePreviewDecoder,
        )
        assertEquals(0, libRawInvocations)
        assertFalse(gridResult.usedNativeJni)

        val zoomResult = RawDecoderRouter.decodeBytesForStage(
            rawBytes = rafBytes,
            stage = DecodeStage.FULLSCREEN_ZOOM,
            fileName = "DSCF0102.RAF",
            optionalCodecsEnabled = true,
            libRawNativePresent = true,
            libRawInvoker = spyLibRaw,
            previewBitmapDecoder = fakePreviewDecoder,
        )
        assertEquals(1, libRawInvocations)
        assertTrue(zoomResult.usedNativeJni)
    }

    // 4. 100+ MP panoramas (extreme 1:8 aspect ratios)
    @Test
    fun qaMatrix_4_hundredMegapixelExtremePanoramaGeometryAndHashing() {
        val spec = MediaEdgeCaseGuards.analyzePanoramaGeometry(width = 32_000, height = 4_000)
        assertEquals(128.0, spec.megapixels, 0.01)
        assertEquals(8.0f, spec.aspectRatio, 0.01f)
        assertTrue(spec.isExtremePanorama)
        assertTrue(spec.requiresRegionTiling)
        assertEquals(24.0f, spec.adaptiveMaxZoomFactor, 0.01f)

        // Safe thumbnail bounds prevent zero-height collapse and OOM
        val (thumbW, thumbH) = MediaEdgeCaseGuards.computeSafeThumbnailBounds(32_000, 4_000)
        assertTrue("Short edge must stay readable (>= 48 px), was $thumbH", thumbH >= 48)
        assertTrue("Decoded tile stays memory bounded (<= 1 MP), was ${thumbW * thumbH}", thumbW * thumbH <= 1_000_000)

        // Pure-Kotlin PerceptualHasher + OfflineColorHistogram handle extreme 1:8 bitmap cleanly
        val panoBmp = Bitmap.createBitmap(320, 40, Bitmap.Config.ARGB_8888)
        panoBmp.eraseColor(Color.rgb(25, 118, 240))
        val fp = PerceptualHasher.computeFingerprint(panoBmp)
        val hist = OfflineColorHistogram.analyze(panoBmp)
        assertNotNull(fp)
        assertNotNull(hist.dominantColor)
    }

    // 5. 4K MKV with AC-3 / DTS / E-AC-3 / TrueHD audio
    @Test
    fun qaMatrix_5_mkvContainerAndLgplOnlyAc3DtsTrueHdRouting() {
        val mkvHeader = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x01, 0x00, 0x00, 0x00)
        assertEquals(MediaFormatKind.VIDEO_MKV, FormatMagicDetector.detect(mkvHeader, "4k_movie.mkv"))
        assertTrue(Media3LgplAudioPolicy.requiresExtendedAudioOrContainer("4k_movie.mkv", "video/x-matroska"))
        assertTrue(Media3LgplAudioPolicy.requiresExtendedAudioOrContainer("track.mka", "audio/ac3"))
        assertTrue(Media3LgplAudioPolicy.requiresExtendedAudioOrContainer("track.mka", "audio/vnd.dts"))
        assertTrue(Media3LgplAudioPolicy.requiresExtendedAudioOrContainer("track.mka", "audio/eac3"))
        assertTrue(Media3LgplAudioPolicy.requiresExtendedAudioOrContainer("track.mka", "audio/true-hd"))

        // LGPL compliance gate: AC-3 / DTS / E-AC-3 / TrueHD permitted; GPL encoders forbidden
        assertTrue(Media3LgplAudioPolicy.isCodecLgplCompliant("ac3"))
        assertTrue(Media3LgplAudioPolicy.isCodecLgplCompliant("dts"))
        assertTrue(Media3LgplAudioPolicy.isCodecLgplCompliant("truehd"))
        assertFalse(Media3LgplAudioPolicy.isCodecLgplCompliant("libx264"))
        assertFalse(Media3LgplAudioPolicy.isCodecLgplCompliant("libx265"))

        // Libre mode stays strictly on hardware MediaCodec; full mode with LGPL FFmpeg upgrades cleanly
        assertEquals(
            VideoAudioEngine.HARDWARE_MEDIACODEC,
            Media3LgplAudioPolicy.resolveVideoAudioEngine(
                fileName = "4k_hdr_dts.mkv",
                mimeType = "video/x-matroska",
                optionalCodecsEnabled = false,
                lgplFfmpegPresent = true,
            ),
        )
        assertEquals(
            VideoAudioEngine.MEDIA3_LGPL_FFMPEG,
            Media3LgplAudioPolicy.resolveVideoAudioEngine(
                fileName = "4k_hdr_dts.mkv",
                mimeType = "video/x-matroska",
                optionalCodecsEnabled = true,
                lgplFfmpegPresent = true,
            ),
        )
    }

    // 6. Android 14+ partial-access revoke / reselect
    @Test
    fun qaMatrix_6_android14PartialAccessGrantReselectAndRevoke() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val shadowApp = Shadows.shadowOf(app)

        // Initial: all denied
        shadowApp.denyPermissions(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            Manifest.permission.ACCESS_MEDIA_LOCATION,
        )
        val initial = MediaPermissions.evaluate(app, Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        assertEquals(MediaAccessLevel.DENIED, initial.accessLevel)
        assertFalse(initial.canReadMedia)

        // Step 1: User grants Android 14+ Partial Photo Access ("Select photos and videos")
        shadowApp.grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        val partial = MediaPermissions.evaluate(app, Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        assertEquals(MediaAccessLevel.PARTIAL, partial.accessLevel)
        assertTrue(partial.canReadMedia)

        // Step 2: User upgrades to Full Access + ACCESS_MEDIA_LOCATION
        shadowApp.grantPermissions(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.ACCESS_MEDIA_LOCATION,
        )
        val full = MediaPermissions.evaluate(app, Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        assertEquals(MediaAccessLevel.FULL, full.accessLevel)
        assertTrue(full.hasMediaLocation)

        // Step 3: User revokes full access back to partial, then fully revokes
        shadowApp.denyPermissions(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
        )
        assertEquals(
            MediaAccessLevel.PARTIAL,
            MediaPermissions.evaluate(app, Build.VERSION_CODES.UPSIDE_DOWN_CAKE).accessLevel,
        )
        shadowApp.denyPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        val revoked = MediaPermissions.evaluate(app, Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        assertEquals(MediaAccessLevel.DENIED, revoked.accessLevel)
        assertFalse(revoked.canReadMedia)
    }

    // 7. Animated WebP / AVIF / JXL frame timing
    @Test
    fun qaMatrix_7_animatedWebpAvifJxlFrameTimingNormalization() {
        // Construct minimal valid animated WebP container: RIFF + WEBP + VP8X(anim=1) + 2 ANMF chunks
        val out = ByteArrayOutputStream()
        fun writeLe32(v: Int) {
            out.write(v and 0xFF)
            out.write((v shr 8) and 0xFF)
            out.write((v shr 16) and 0xFF)
            out.write((v shr 24) and 0xFF)
        }
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        writeLe32(80)
        out.write("WEBP".toByteArray(Charsets.US_ASCII))
        // VP8X chunk (10 bytes payload, flags = 0x02 animation bit)
        out.write("VP8X".toByteArray(Charsets.US_ASCII))
        writeLe32(10)
        out.write(byteArrayOf(0x02, 0, 0, 0, 0x3F, 0, 0, 0x3F, 0, 0))
        // ANMF frame 1: broken 0 ms delay (must normalize to 100 ms)
        out.write("ANMF".toByteArray(Charsets.US_ASCII))
        writeLe32(16)
        out.write(ByteArray(12)) // x, y, w, h
        out.write(byteArrayOf(0x00, 0x00, 0x00, 0x00)) // 0 ms duration + flags
        // ANMF frame 2: valid 42 ms delay
        out.write("ANMF".toByteArray(Charsets.US_ASCII))
        writeLe32(16)
        out.write(ByteArray(12))
        out.write(byteArrayOf(42, 0x00, 0x00, 0x00)) // 42 ms duration + flags

        val webpTiming = MediaEdgeCaseGuards.inspectAnimatedTiming(out.toByteArray(), "anim.webp", "image/webp")
        assertEquals("WEBP", webpTiming.format)
        assertTrue(webpTiming.isAnimated)
        assertEquals(listOf(100, 42), webpTiming.frameDurationsMs)
        assertEquals(142, webpTiming.totalLoopDurationMs)

        // Animated AVIF (`ftyp avis`)
        val avifAnimHeader = ByteArray(20)
        avifAnimHeader[3] = 20
        "ftypavis".toByteArray(Charsets.US_ASCII).copyInto(avifAnimHeader, 4)
        val avifTiming = MediaEdgeCaseGuards.inspectAnimatedTiming(avifAnimHeader, "loop.avif", "image/avif")
        assertEquals("AVIF", avifTiming.format)
        assertTrue(avifTiming.isAnimated)
        assertTrue(avifTiming.totalLoopDurationMs >= 16)

        // JPEG XL raw codestream detection
        val jxlRaw = byteArrayOf(0xFF.toByte(), 0x0A, 0x00, 0x00)
        val jxlTiming = MediaEdgeCaseGuards.inspectAnimatedTiming(jxlRaw, "photo.jxl", "image/jxl")
        assertEquals("JXL", jxlTiming.format)
        assertEquals(100, MediaEdgeCaseGuards.normalizeFrameDurationMs(0))
        assertEquals(60_000, MediaEdgeCaseGuards.normalizeFrameDurationMs(999_999))
    }
}
