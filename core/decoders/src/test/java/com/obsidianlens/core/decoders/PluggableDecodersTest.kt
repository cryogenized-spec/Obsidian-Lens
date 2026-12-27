package com.obsidianlens.core.decoders

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PluggableDecodersTest {

    @Test
    fun magicDetector_identifiesAvifJxlRawAndVideoContainers() {
        // AVIF ISOBMFF ftyp box
        val avifHeader = byteArrayOf(
            0x00, 0x00, 0x00, 0x1C,
            'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'a'.code.toByte(), 'v'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(),
        )
        assertEquals(MediaFormatKind.AVIF, FormatMagicDetector.detect(avifHeader))

        // JXL raw codestream (FF 0A)
        val jxlCodestream = byteArrayOf(0xFF.toByte(), 0x0A.toByte(), 0x00, 0x10)
        assertEquals(MediaFormatKind.JXL, FormatMagicDetector.detect(jxlCodestream))

        // JXL ISOBMFF container signature
        val jxlContainer = byteArrayOf(
            0x00, 0x00, 0x00, 0x0C,
            0x4A, 0x58, 0x4C, 0x20,
            0x0D, 0x0A, 0x87.toByte(), 0x0A,
        )
        assertEquals(MediaFormatKind.JXL, FormatMagicDetector.detect(jxlContainer))

        // Fujifilm RAF
        val rafHeader = "FUJIFILMCCD-RAW 0201".toByteArray(Charsets.US_ASCII)
        assertEquals(MediaFormatKind.RAW_RAF, FormatMagicDetector.detect(rafHeader))

        // Canon CR3
        val cr3Header = byteArrayOf(
            0x00, 0x00, 0x00, 0x18,
            'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'c'.code.toByte(), 'r'.code.toByte(), 'x'.code.toByte(), ' '.code.toByte(),
        )
        assertEquals(MediaFormatKind.RAW_CR3, FormatMagicDetector.detect(cr3Header))

        // Canon CR2
        val cr2Header = byteArrayOf(
            0x49, 0x49, 0x2A, 0x00, 0x10, 0x00, 0x00, 0x00,
            'C'.code.toByte(), 'R'.code.toByte(), 0x02, 0x00,
        )
        assertEquals(MediaFormatKind.RAW_CR2, FormatMagicDetector.detect(cr2Header))

        // MKV (EBML) & AVI (RIFF)
        val mkvHeader = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x9F.toByte())
        assertEquals(MediaFormatKind.VIDEO_MKV, FormatMagicDetector.detect(mkvHeader))

        val aviHeader = "RIFF\u0000\u0000\u0000\u0000AVI ".toByteArray(Charsets.US_ASCII)
        assertEquals(MediaFormatKind.VIDEO_AVI, FormatMagicDetector.detect(aviHeader))
    }

    @Test
    fun rawEmbeddedPreviewExtractor_extractsFromRafCr3AndTiffDng() {
        val fakeJpeg = buildSyntheticJpegPayload(64)

        // 1. Fujifilm RAF fixture (JPEG offset at 84..87, length at 88..91)
        val rafBuf = ByteArray(128 + fakeJpeg.size)
        "FUJIFILMCCD-RAW ".toByteArray(Charsets.US_ASCII).copyInto(rafBuf, 0)
        ByteBuffer.wrap(rafBuf, 84, 8).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(128)
            putInt(fakeJpeg.size)
        }
        fakeJpeg.copyInto(rafBuf, 128)

        val rafPreview = RawEmbeddedPreviewExtractor.extractFromBytes(rafBuf, "DSCF1024.RAF")
        assertNotNull(rafPreview)
        assertEquals(MediaFormatKind.RAW_RAF, rafPreview!!.format)
        assertArrayEquals(fakeJpeg, rafPreview.jpegBytes)

        // 2. Canon CR3 fixture (ftyp crx  + PRVW box)
        val cr3Stream = ByteArrayOutputStream().apply {
            // ftyp box (16 bytes)
            write(intBe(16))
            write("ftypcrx ".toByteArray(Charsets.US_ASCII))
            write(byteArrayOf(0, 0, 0, 0))
            // PRVW box containing header bytes + fakeJpeg
            val prvwPayloadSize = 8 + fakeJpeg.size
            write(intBe(8 + prvwPayloadSize))
            write("PRVW".toByteArray(Charsets.US_ASCII))
            write(ByteArray(8))
            write(fakeJpeg)
        }.toByteArray()

        val cr3Preview = RawEmbeddedPreviewExtractor.extractFromBytes(cr3Stream, "IMG_4021.CR3")
        assertNotNull(cr3Preview)
        assertEquals(MediaFormatKind.RAW_CR3, cr3Preview!!.format)
        assertArrayEquals(fakeJpeg, cr3Preview.jpegBytes)

        // 3. TIFF-based RAW (DNG / NEF / ARW) with JPEGInterchangeFormat (0x0201) + Length (0x0202)
        val jpegOffset = 64
        val tiff = ByteArray(jpegOffset + fakeJpeg.size)
        val bb = ByteBuffer.wrap(tiff).order(ByteOrder.LITTLE_ENDIAN)
        bb.put(0x49).put(0x49).putShort(42).putInt(8) // Header -> IFD0 at 8
        bb.position(8)
        bb.putShort(2) // 2 entries
        // Entry 1: tag 0x0201 (JPEGInterchangeFormat), LONG (4), count 1, value = jpegOffset
        bb.putShort(0x0201).putShort(4).putInt(1).putInt(jpegOffset)
        // Entry 2: tag 0x0202 (JPEGInterchangeFormatLength), LONG (4), count 1, value = size
        bb.putShort(0x0202).putShort(4).putInt(1).putInt(fakeJpeg.size)
        bb.putInt(0) // next IFD = 0
        fakeJpeg.copyInto(tiff, jpegOffset)

        val dngPreview = RawEmbeddedPreviewExtractor.extractFromBytes(tiff, "L1002311.DNG")
        assertNotNull(dngPreview)
        assertEquals(MediaFormatKind.RAW_DNG, dngPreview!!.format)
        assertArrayEquals(fakeJpeg, dngPreview.jpegBytes)
    }

    @Test
    fun rawDecoderRouter_neverInvokesLibRawOnGridAndStrictlyInvokesOnZoomOrExport() {
        val fakeJpeg = buildSyntheticJpegPayload(48)
        val rafBuf = ByteArray(128 + fakeJpeg.size)
        "FUJIFILMCCD-RAW ".toByteArray(Charsets.US_ASCII).copyInto(rafBuf, 0)
        ByteBuffer.wrap(rafBuf, 84, 8).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(128)
            putInt(fakeJpeg.size)
        }
        fakeJpeg.copyInto(rafBuf, 128)

        var libRawCalls = 0
        var previewCalls = 0

        // Timeline Grid: MUST NOT invoke LibRaw even when optionalCodecsEnabled + native present!
        assertFalse(
            RawDecoderRouter.shouldInvokeLibRaw(
                stage = DecodeStage.THUMBNAIL_GRID,
                optionalCodecsEnabled = true,
                libRawNativePresent = true,
            ),
        )
        RawDecoderRouter.decodeBytesForStage(
            rawBytes = rafBuf,
            stage = DecodeStage.THUMBNAIL_GRID,
            fileName = "DSCF1024.RAF",
            optionalCodecsEnabled = true,
            libRawNativePresent = true,
            libRawInvoker = { _, _ ->
                libRawCalls++
                null
            },
            previewBitmapDecoder = { _, _ ->
                previewCalls++
                null
            },
        )
        assertEquals(0, libRawCalls)
        assertEquals(1, previewCalls)

        // Fullscreen unzoomed fit: also MUST NOT invoke LibRaw
        assertFalse(
            RawDecoderRouter.shouldInvokeLibRaw(
                stage = DecodeStage.FULLSCREEN_FIT,
                optionalCodecsEnabled = true,
                libRawNativePresent = true,
            ),
        )

        // Fullscreen zoom: MUST invoke LibRaw
        assertTrue(
            RawDecoderRouter.shouldInvokeLibRaw(
                stage = DecodeStage.FULLSCREEN_ZOOM,
                optionalCodecsEnabled = true,
                libRawNativePresent = true,
            ),
        )
        RawDecoderRouter.decodeBytesForStage(
            rawBytes = rafBuf,
            stage = DecodeStage.FULLSCREEN_ZOOM,
            fileName = "DSCF1024.RAF",
            optionalCodecsEnabled = true,
            libRawNativePresent = true,
            libRawInvoker = { _, halfSize ->
                assertTrue(halfSize)
                libRawCalls++
                null
            },
            previewBitmapDecoder = { _, _ -> null },
        )
        assertEquals(1, libRawCalls)

        // Export: MUST invoke LibRaw at full resolution (halfSize == false)
        assertTrue(
            RawDecoderRouter.shouldInvokeLibRaw(
                stage = DecodeStage.EXPORT,
                optionalCodecsEnabled = true,
                libRawNativePresent = true,
            ),
        )
        RawDecoderRouter.decodeBytesForStage(
            rawBytes = rafBuf,
            stage = DecodeStage.EXPORT,
            fileName = "DSCF1024.RAF",
            optionalCodecsEnabled = true,
            libRawNativePresent = true,
            libRawInvoker = { _, halfSize ->
                assertFalse(halfSize)
                libRawCalls++
                null
            },
            previewBitmapDecoder = { _, _ -> null },
        )
        assertEquals(2, libRawCalls)
    }

    @Test
    fun avifRouter_prefersPlatformImageDecoderOnApi31PlusAndLibavifBelowApi31() {
        assertEquals(
            AvifDecoderRouter.Backend.PLATFORM_IMAGE_DECODER,
            AvifDecoderRouter.selectBackend(
                sdkInt = 31,
                optionalCodecsEnabled = false,
                nativeAvifPresent = false,
            ),
        )
        assertEquals(
            AvifDecoderRouter.Backend.OPTIONAL_LIBAVIF_AOM,
            AvifDecoderRouter.selectBackend(
                sdkInt = 30,
                optionalCodecsEnabled = true,
                nativeAvifPresent = true,
            ),
        )
        assertEquals(
            AvifDecoderRouter.Backend.UNAVAILABLE,
            AvifDecoderRouter.selectBackend(
                sdkInt = 29,
                optionalCodecsEnabled = false,
                nativeAvifPresent = false,
            ),
        )
    }

    @Test
    fun codecRegistryAndMedia3Policy_enforceZeroGplAnd16KbAlignment() {
        assertEquals(16_384, CodecRegistry.REQUIRED_PAGE_ALIGNMENT_BYTES)
        assertTrue(CodecRegistry.verifyLicenseAndAlignmentPolicy(AppEdition.LIBRE, sdkInt = 35))
        assertTrue(CodecRegistry.verifyLicenseAndAlignmentPolicy(AppEdition.FULL, sdkInt = 30))

        // LGPL audio codecs permitted
        assertTrue(Media3LgplAudioPolicy.isCodecLgplCompliant("ac3"))
        assertTrue(Media3LgplAudioPolicy.isCodecLgplCompliant("eac3"))
        assertTrue(Media3LgplAudioPolicy.isCodecLgplCompliant("dts"))
        assertTrue(Media3LgplAudioPolicy.isCodecLgplCompliant("truehd"))

        // GPL codecs strictly forbidden
        assertFalse(Media3LgplAudioPolicy.isCodecLgplCompliant("libx264"))
        assertFalse(Media3LgplAudioPolicy.isCodecLgplCompliant("libx265"))
        assertFalse(Media3LgplAudioPolicy.isCodecLgplCompliant("libfdk_aac"))

        // Non-standard video container & audio routing
        assertTrue(Media3LgplAudioPolicy.requiresExtendedAudioOrContainer("concert.mkv", "video/x-matroska"))
        assertTrue(Media3LgplAudioPolicy.requiresExtendedAudioOrContainer("clip.avi", "video/x-msvideo"))
        assertTrue(Media3LgplAudioPolicy.requiresExtendedAudioOrContainer("movie.mp4", "audio/ac3"))
        assertEquals(
            VideoAudioEngine.MEDIA3_LGPL_FFMPEG,
            Media3LgplAudioPolicy.resolveVideoAudioEngine(
                fileName = "concert.mkv",
                mimeType = "video/x-matroska",
                optionalCodecsEnabled = true,
                lgplFfmpegPresent = true,
            ),
        )
        assertEquals(
            VideoAudioEngine.HARDWARE_MEDIACODEC,
            Media3LgplAudioPolicy.resolveVideoAudioEngine(
                fileName = "concert.mkv",
                mimeType = "video/x-matroska",
                optionalCodecsEnabled = false,
                lgplFfmpegPresent = false,
            ),
        )

        // Truthful capability reporting: optional native codecs must report disabled when binaries are absent
        val unbundledFullCaps = CodecRegistry.capabilities(
            edition = AppEdition.FULL,
            sdkInt = 30,
            avifNativePresent = false,
            jxlNativePresent = false,
            libRawNativePresent = false,
            lgplFfmpegPresent = false,
        ).associateBy { it.formatId }
        assertFalse(unbundledFullCaps.getValue("avif").enabledInCurrentEdition)
        assertFalse(unbundledFullCaps.getValue("jxl").enabledInCurrentEdition)
        assertFalse(unbundledFullCaps.getValue("video_lgpl_ffmpeg").enabledInCurrentEdition)
        assertTrue(unbundledFullCaps.getValue("camera_raw").enabledInCurrentEdition) // Embedded preview fast-path
        assertTrue(unbundledFullCaps.getValue("camera_raw").strategy.contains("Embedded JPEG preview only"))
    }

    private fun buildSyntheticJpegPayload(bodyBytes: Int): ByteArray {
        val out = ByteArray(bodyBytes + 6)
        out[0] = 0xFF.toByte()
        out[1] = 0xD8.toByte()
        out[2] = 0xFF.toByte()
        out[3] = 0xE0.toByte()
        for (i in 4 until out.size - 2) {
            out[i] = (i and 0x7F).toByte()
        }
        out[out.size - 2] = 0xFF.toByte()
        out[out.size - 1] = 0xD9.toByte()
        return out
    }

    private fun intBe(value: Int): ByteArray = ByteBuffer
        .allocate(4)
        .order(ByteOrder.BIG_ENDIAN)
        .putInt(value)
        .array()
}
