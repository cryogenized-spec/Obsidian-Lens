package com.obsidianlens.core.decoders

import androidx.exifinterface.media.ExifInterface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XmpAndLosslessEditorTest {

    @Test
    fun xmpSidecarRoundTripSupportsDublinCoreAvesDigiKamAndXnView() {
        val tags = listOf("golden-hour", "nature/coastline", "raw&hdr")
        val xml = XmpSidecarCodec.serializeSidecarXml(
            tags = tags,
            rating = 5,
            sourceFileName = "IMG_20261226_174208.dng",
        )

        assertTrue(xml.contains("<dc:subject>"))
        assertTrue(xml.contains("<lr:hierarchicalSubject>"))
        assertTrue(xml.contains("<digiKam:TagsList>"))
        assertTrue(xml.contains("nature|coastline"))
        assertTrue(xml.contains("raw&amp;hdr"))
        assertTrue(xml.contains("<xmp:Rating>5</xmp:Rating>"))

        val parsed = XmpSidecarCodec.parseTagsFromXml(xml)
        assertEquals(listOf("golden-hour", "coastline", "raw&hdr"), parsed)
        assertEquals("IMG_20261226_174208.xmp", XmpSidecarCodec.sidecarFileNameFor("IMG_20261226_174208.dng"))
    }

    @Test
    fun losslessOrientationMathCyclesNormalAndFlippedExifStates() {
        assertEquals(
            ExifInterface.ORIENTATION_ROTATE_90,
            LosslessMediaEditor.computeRotatedExifOrientation(ExifInterface.ORIENTATION_NORMAL, 90),
        )
        assertEquals(
            ExifInterface.ORIENTATION_ROTATE_180,
            LosslessMediaEditor.computeRotatedExifOrientation(ExifInterface.ORIENTATION_ROTATE_90, 90),
        )
        assertEquals(
            ExifInterface.ORIENTATION_ROTATE_270,
            LosslessMediaEditor.computeRotatedExifOrientation(ExifInterface.ORIENTATION_NORMAL, 270),
        )
        assertEquals(
            ExifInterface.ORIENTATION_NORMAL,
            LosslessMediaEditor.computeRotatedExifOrientation(ExifInterface.ORIENTATION_ROTATE_270, 90),
        )
        assertEquals(
            ExifInterface.ORIENTATION_TRANSPOSE,
            LosslessMediaEditor.computeRotatedExifOrientation(ExifInterface.ORIENTATION_FLIP_HORIZONTAL, 90),
        )
    }

    @Test
    fun losslessModeDetectsTagOnlyRotationVsPixelEdits() {
        assertTrue(
            LosslessMediaEditor.isLosslessOrientationOnly(
                rotationDegrees = 90,
                straightenDegrees = 0f,
                aspectLabel = "FREE",
                exposure = 0f,
                contrast = 1f,
                saturation = 1f,
                warmth = 0f,
                mimeType = "image/jpeg",
            ),
        )
        assertTrue(
            LosslessMediaEditor.isLosslessOrientationOnly(
                rotationDegrees = 270,
                straightenDegrees = 0f,
                aspectLabel = "FREE",
                exposure = 0f,
                contrast = 1f,
                saturation = 1f,
                warmth = 0f,
                mimeType = "image/webp",
            ),
        )
        // Straighten angle requires pixel re-render
        assertFalse(
            LosslessMediaEditor.isLosslessOrientationOnly(
                rotationDegrees = 90,
                straightenDegrees = 3.5f,
                aspectLabel = "FREE",
                exposure = 0f,
                contrast = 1f,
                saturation = 1f,
                warmth = 0f,
                mimeType = "image/jpeg",
            ),
        )
        // Crop or tone requires pixel re-render
        assertFalse(
            LosslessMediaEditor.isLosslessOrientationOnly(
                rotationDegrees = 90,
                straightenDegrees = 0f,
                aspectLabel = "16:9",
                exposure = 0.25f,
                contrast = 1f,
                saturation = 1f,
                warmth = 0f,
                mimeType = "image/png",
            ),
        )
    }
}
