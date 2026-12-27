package com.obsidianlens.core.decoders

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.charset.StandardCharsets

class MotionPhotoParserTest {

    @Test
    fun parsesPixelMotionPhotoV2XmpContainer() {
        val xmp = """
            <x:xmpmeta>
              <Container:Directory>
                <rdf:li Container:Item:Mime="image/jpeg" Container:Item:Semantic="Primary" />
                <rdf:li Container:Item:Mime="video/mp4" Container:Item:Semantic="MotionPhoto" Container:Item:Length="245760" />
              </Container:Directory>
            </x:xmpmeta>
        """.trimIndent().toByteArray(StandardCharsets.ISO_8859_1)

        val totalSize = 3_000_000L
        val trailer = MotionPhotoParser.parseTrailer(xmp, totalSize)

        assertNotNull(trailer)
        assertEquals(totalSize - 245_760L, trailer!!.videoOffsetBytes)
        assertEquals(245_760L, trailer.videoLengthBytes)
        assertEquals("MotionPhoto V2 (XMP)", trailer.format)
    }

    @Test
    fun parsesLegacyMicroVideoV1Offset() {
        val xmp = """
            <rdf:Description GCamera:MicroVideo="1" GCamera:MicroVideoVersion="1" GCamera:MicroVideoOffset="128000" />
        """.trimIndent().toByteArray(StandardCharsets.ISO_8859_1)

        val totalSize = 1_500_000L
        val trailer = MotionPhotoParser.parseTrailer(xmp, totalSize)

        assertNotNull(trailer)
        assertEquals(totalSize - 128_000L, trailer!!.videoOffsetBytes)
        assertEquals(128_000L, trailer.videoLengthBytes)
        assertEquals("MicroVideo V1 (XMP)", trailer.format)
    }

    @Test
    fun parsesFallbackEmbeddedMp4FtypBox() {
        val fakeJpegPrefix = ByteArray(64) { 0x41 }
        val mp4Box = byteArrayOf(0x00, 0x00, 0x00, 0x18) +
            "ftypmp42".toByteArray(StandardCharsets.US_ASCII) +
            ByteArray(40) { 0x00 }
        val combined = fakeJpegPrefix + mp4Box

        val trailer = MotionPhotoParser.parseTrailer(
            headerBytes = combined,
            totalFileSize = combined.size.toLong(),
            fullBytesForFallback = combined,
        )

        assertNotNull(trailer)
        assertEquals(64L, trailer!!.videoOffsetBytes)
        assertEquals(mp4Box.size.toLong(), trailer.videoLengthBytes)
    }

    @Test
    fun returnsNullForPlainStillPhoto() {
        val stillBytes = "Plain JPEG header without motion trailer".toByteArray(StandardCharsets.ISO_8859_1)
        assertNull(MotionPhotoParser.parseTrailer(stillBytes, 2_000_000L))
    }
}
