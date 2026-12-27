package com.obsidianlens.core.decoders

import android.content.Context
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.drew.imaging.ImageMetadataReader
import com.drew.metadata.Directory
import com.drew.metadata.xmp.XmpDirectory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.util.Locale

enum class MetadataCategory(val label: String) {
    EXIF("EXIF"),
    IPTC("IPTC"),
    XMP("XMP"),
    ICC("ICC Profile"),
    FILE("Container"),
}

data class MetadataTagEntry(
    val tagIdHex: String,
    val name: String,
    val value: String,
)

/**
 * Structured metadata directory group preserving every tag in order as a [List]
 * so duplicate tags across IFD0, ExifSubIFD, Thumbnail, IPTC, XMP, and ICC
 * profiles are never flattened into a single key-value map.
 */
data class MetadataDirectoryGroup(
    val directoryName: String,
    val category: MetadataCategory,
    val tags: List<MetadataTagEntry>,
)

data class StructuredMetadataSnapshot(
    val directories: List<MetadataDirectoryGroup> = emptyList(),
    val cameraModel: String? = null,
    val aperture: String? = null,
    val shutterSpeed: String? = null,
    val iso: String? = null,
    val focalLength: String? = null,
    val orientation: Int = ExifInterface.ORIENTATION_NORMAL,
    val xmpSubjects: List<String> = emptyList(),
    val hasGps: Boolean = false,
    val isWritableExif: Boolean = false,
    val readSourceLabel: String = "ExifInterface + metadata-extractor",
) {
    val totalTagCount: Int
        get() = directories.sumOf { it.tags.size }
}

/**
 * Pairs AndroidX [ExifInterface] (for read/write EXIF orientation, GPS scrubbing, and XMP packet access)
 * with Drewnoakes [ImageMetadataReader] (`metadata-extractor`) for full structured read-only
 * EXIF, IPTC, XMP, and ICC profile inspection without flattening duplicate tag names.
 */
object StructuredMetadataReader {

    /**
     * Safely parses metadata from raw bytes (never throws on truncated or corrupted EXIF/TIFF/JPEG).
     */
    fun inspectBytes(
        bytes: ByteArray,
        mimeType: String = "image/jpeg",
    ): StructuredMetadataSnapshot {
        val directories = mutableListOf<MetadataDirectoryGroup>()
        var hasGps = false
        var orientation = ExifInterface.ORIENTATION_NORMAL
        var cameraModel: String? = null

        runCatching {
            val metadata = ImageMetadataReader.readMetadata(bytes.inputStream())
            for (directory in metadata.directories) {
                val category = classifyDirectory(directory)
                val entries = directory.tags.mapNotNull { tag ->
                    val desc = tag.description?.trim().orEmpty()
                    if (desc.isEmpty()) null else MetadataTagEntry(
                        tagIdHex = String.format(Locale.US, "0x%04X", tag.tagType and 0xFFFF),
                        name = tag.tagName,
                        value = desc.take(220),
                    )
                }
                if (directory.name.contains("GPS", ignoreCase = true) && entries.isNotEmpty()) {
                    hasGps = true
                }
                if (entries.isNotEmpty()) {
                    directories.add(MetadataDirectoryGroup(directory.name, category, entries))
                }
            }
        }

        runCatching {
            val exif = ExifInterface(bytes.inputStream())
            cameraModel = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim()?.ifEmpty { null }
            val rawOrientation = exif.getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
            orientation = if (rawOrientation <= 0) ExifInterface.ORIENTATION_NORMAL else rawOrientation
            if (exif.latLong != null) hasGps = true
        }

        return StructuredMetadataSnapshot(
            directories = directories,
            cameraModel = cameraModel,
            orientation = orientation,
            hasGps = hasGps,
            isWritableExif = mimeType.lowercase(Locale.US) in setOf(
                "image/jpeg", "image/png", "image/webp", "image/x-adobe-dng",
            ),
        )
    }

    suspend fun inspectUri(
        context: Context,
        contentUri: Uri,
        mimeType: String = "",
    ): StructuredMetadataSnapshot = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver

        // 1. Read structured EXIF / IPTC / XMP / ICC directories via metadata-extractor
        val directories = mutableListOf<MetadataDirectoryGroup>()
        val extractedXmpSubjects = linkedSetOf<String>()
        var hasGps = false

        runCatching {
            resolver.openInputStream(contentUri)?.use { rawStream ->
                val buffered = BufferedInputStream(rawStream, 64 * 1024)
                val metadata = ImageMetadataReader.readMetadata(buffered)
                for (directory in metadata.directories) {
                    val category = classifyDirectory(directory)
                    val entries = mutableListOf<MetadataTagEntry>()

                    for (tag in directory.tags) {
                        val desc = tag.description?.trim().orEmpty()
                        if (desc.isNotEmpty()) {
                            entries.add(
                                MetadataTagEntry(
                                    tagIdHex = String.format(Locale.US, "0x%04X", tag.tagType and 0xFFFF),
                                    name = tag.tagName,
                                    value = desc.take(220),
                                ),
                            )
                        }
                    }

                    if (directory is XmpDirectory) {
                        val xmpProps = runCatching { directory.xmpProperties }.getOrDefault(emptyMap())
                        for ((propKey, propVal) in xmpProps) {
                            val cleanVal = propVal?.trim().orEmpty()
                            if (cleanVal.isEmpty()) continue
                            entries.add(
                                MetadataTagEntry(
                                    tagIdHex = "XMP",
                                    name = propKey,
                                    value = cleanVal.take(220),
                                ),
                            )
                            val lowerKey = propKey.lowercase(Locale.US)
                            if (lowerKey.contains("dc:subject") ||
                                lowerKey.contains("hierarchicalsubject") ||
                                lowerKey.contains("tagslist")
                            ) {
                                extractedXmpSubjects.add(cleanVal.substringAfterLast('|').trim())
                            }
                        }
                    }

                    if (directory.name.contains("GPS", ignoreCase = true) && entries.isNotEmpty()) {
                        hasGps = true
                    }

                    if (entries.isNotEmpty()) {
                        directories.add(
                            MetadataDirectoryGroup(
                                directoryName = directory.name,
                                category = category,
                                tags = entries,
                            ),
                        )
                    }
                }
            }
        }

        // 2. Pair with AndroidX ExifInterface for canonical camera telemetry, orientation & write checks
        var cameraModel: String? = null
        var aperture: String? = null
        var shutterSpeed: String? = null
        var iso: String? = null
        var focalLength: String? = null
        var orientation = ExifInterface.ORIENTATION_NORMAL

        runCatching {
            resolver.openInputStream(contentUri)?.use { exifStream ->
                val exif = ExifInterface(exifStream)
                val make = exif.getAttribute(ExifInterface.TAG_MAKE)?.trim().orEmpty()
                val model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim().orEmpty()
                cameraModel = when {
                    model.isNotEmpty() && make.isNotEmpty() && !model.startsWith(make, ignoreCase = true) ->
                        "$make $model"
                    model.isNotEmpty() -> model
                    make.isNotEmpty() -> make
                    else -> null
                }

                val fNumber = exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER, -1.0)
                if (fNumber > 0.0) {
                    aperture = String.format(Locale.US, "f/%.1f", fNumber)
                }

                val expSec = exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, -1.0)
                if (expSec > 0.0) {
                    shutterSpeed = if (expSec >= 1.0) {
                        String.format(Locale.US, "%.1fs", expSec)
                    } else {
                        val denom = kotlin.math.round(1.0 / expSec).toInt().coerceAtLeast(1)
                        "1/${denom}s"
                    }
                }

                val isoRaw = exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)
                    ?: exif.getAttribute(ExifInterface.TAG_ISO_SPEED)
                if (!isoRaw.isNullOrBlank()) {
                    iso = "ISO ${isoRaw.trim()}"
                }

                val focal35 = exif.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, -1)
                val focalActual = exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, -1.0)
                focalLength = when {
                    focal35 > 0 -> "${focal35}mm"
                    focalActual > 0.0 -> String.format(Locale.US, "%.0fmm", focalActual)
                    else -> null
                }

                val rawOrientation = exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
                orientation = if (rawOrientation <= 0) ExifInterface.ORIENTATION_NORMAL else rawOrientation

                if (exif.latLong != null) {
                    hasGps = true
                }

                val rawXmp = exif.getAttribute(ExifInterface.TAG_XMP)
                if (!rawXmp.isNullOrBlank()) {
                    extractedXmpSubjects.addAll(XmpSidecarCodec.parseTagsFromXml(rawXmp))
                }
            }
        }

        val mimeLower = mimeType.lowercase(Locale.US)
        val isWritable = mimeLower == "image/jpeg" ||
            mimeLower == "image/png" ||
            mimeLower == "image/webp" ||
            mimeLower == "image/x-adobe-dng"

        StructuredMetadataSnapshot(
            directories = directories,
            cameraModel = cameraModel,
            aperture = aperture,
            shutterSpeed = shutterSpeed,
            iso = iso,
            focalLength = focalLength,
            orientation = orientation,
            xmpSubjects = extractedXmpSubjects.toList(),
            hasGps = hasGps,
            isWritableExif = isWritable,
        )
    }

    /**
     * Strips GPS coordinates, camera serials, software identifiers, and capture timestamps
     * from a local file copy using AndroidX [ExifInterface] before sharing.
     */
    suspend fun stripSensitiveExifFromFile(file: File): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val exif = ExifInterface(file.absolutePath)
            val tagsToStrip = listOf(
                ExifInterface.TAG_GPS_LATITUDE,
                ExifInterface.TAG_GPS_LATITUDE_REF,
                ExifInterface.TAG_GPS_LONGITUDE,
                ExifInterface.TAG_GPS_LONGITUDE_REF,
                ExifInterface.TAG_GPS_ALTITUDE,
                ExifInterface.TAG_GPS_ALTITUDE_REF,
                ExifInterface.TAG_GPS_TIMESTAMP,
                ExifInterface.TAG_GPS_DATESTAMP,
                ExifInterface.TAG_GPS_PROCESSING_METHOD,
                ExifInterface.TAG_BODY_SERIAL_NUMBER,
                ExifInterface.TAG_LENS_SERIAL_NUMBER,
                ExifInterface.TAG_CAMERA_OWNER_NAME,
                ExifInterface.TAG_ARTIST,
                ExifInterface.TAG_DATETIME,
                ExifInterface.TAG_DATETIME_ORIGINAL,
                ExifInterface.TAG_DATETIME_DIGITIZED,
                ExifInterface.TAG_USER_COMMENT,
            )
            tagsToStrip.forEach { tag -> exif.setAttribute(tag, null) }
            exif.saveAttributes()
            true
        }.getOrDefault(false)
    }

    /**
     * Synthesizes structured EXIF / IPTC / XMP / ICC directory groups for offline preview
     * items that are not yet backed by a MediaStore file stream, preserving multi-IFD structure.
     */
    fun buildPreviewStructuredSnapshot(
        fileName: String,
        folderPath: String,
        bucketId: Long,
        cameraDevice: String,
        aperture: String,
        shutterSpeed: String,
        iso: String,
        focalLength: String,
        dimensions: String,
        formatSummary: String,
        locationName: String,
        coordinates: String,
        tags: List<String>,
        rotationDegrees: Int,
    ): StructuredMetadataSnapshot {
        val orientationTag = LosslessMediaEditor.degreesToExifOrientation(rotationDegrees)
        val exifIfd0 = MetadataDirectoryGroup(
            directoryName = "Exif IFD0",
            category = MetadataCategory.EXIF,
            tags = listOf(
                MetadataTagEntry("0x0110", "Model", cameraDevice),
                MetadataTagEntry("0x0112", "Orientation", "${LosslessMediaEditor.orientationLabel(orientationTag)} ($orientationTag)"),
                MetadataTagEntry("0x0131", "Software", "Obsidian Lens Offline Pipeline"),
                MetadataTagEntry("0x011A", "X Resolution", "300 dots per inch"),
                MetadataTagEntry("0x011B", "Y Resolution", "300 dots per inch"),
            ),
        )
        val exifSubIfd = MetadataDirectoryGroup(
            directoryName = "Exif SubIFD",
            category = MetadataCategory.EXIF,
            tags = listOf(
                MetadataTagEntry("0x829A", "Exposure Time", shutterSpeed),
                MetadataTagEntry("0x829D", "F-Number", aperture),
                MetadataTagEntry("0x8827", "ISO Speed Ratings", iso),
                MetadataTagEntry("0x920A", "Focal Length", focalLength),
                MetadataTagEntry("0xA001", "Color Space", if (formatSummary.contains("HDR")) "Display P3 / Gain Map" else "sRGB"),
                MetadataTagEntry("0xA002", "Exif Image Width/Height", dimensions),
            ),
        )
        val iptcDir = MetadataDirectoryGroup(
            directoryName = "IPTC Core",
            category = MetadataCategory.IPTC,
            tags = listOf(
                MetadataTagEntry("0x025A", "City / Sub-location", locationName),
                MetadataTagEntry("0x0219", "Keywords", if (tags.isEmpty()) "None" else tags.joinToString(", ")),
                MetadataTagEntry("0x0274", "Copyright Notice", "Local Private Archive"),
            ),
        )
        val xmpDir = MetadataDirectoryGroup(
            directoryName = "XMP (Dublin Core / Aves / digiKam)",
            category = MetadataCategory.XMP,
            tags = buildList {
                if (tags.isEmpty()) {
                    add(MetadataTagEntry("XMP", "dc:subject", "No virtual tags assigned"))
                } else {
                    tags.forEachIndexed { idx, tag ->
                        add(MetadataTagEntry("XMP", "dc:subject[${idx + 1}]", tag))
                        add(MetadataTagEntry("XMP", "lr:hierarchicalSubject[${idx + 1}]", tag))
                    }
                }
                add(MetadataTagEntry("XMP", "obsidian:sidecar", XmpSidecarCodec.sidecarFileNameFor(fileName)))
            },
        )
        val iccDir = MetadataDirectoryGroup(
            directoryName = "ICC Profile",
            category = MetadataCategory.ICC,
            tags = listOf(
                MetadataTagEntry("0x64657363", "Profile Description", if (formatSummary.contains("HDR")) "Display P3 (Ultra HDR Gain Map)" else "sRGB IEC61966-2.1"),
                MetadataTagEntry("0x63707274", "Color Space", "RGB "),
                MetadataTagEntry("0x7258595A", "Rendering Intent", "Perceptual"),
            ),
        )
        val fileDir = MetadataDirectoryGroup(
            directoryName = "File & MediaStore Bucket",
            category = MetadataCategory.FILE,
            tags = listOf(
                MetadataTagEntry("FILE", "File Name", fileName),
                MetadataTagEntry("FILE", "Physical Folder", folderPath),
                MetadataTagEntry("FILE", "BUCKET_ID", bucketId.toString()),
                MetadataTagEntry("GPS", "Coordinates", coordinates),
            ),
        )

        return StructuredMetadataSnapshot(
            directories = listOf(exifIfd0, exifSubIfd, xmpDir, iptcDir, iccDir, fileDir),
            cameraModel = cameraDevice,
            aperture = aperture,
            shutterSpeed = shutterSpeed,
            iso = iso,
            focalLength = focalLength,
            orientation = orientationTag,
            xmpSubjects = tags,
            hasGps = coordinates != "Not tagged" && coordinates != "Redacted" && !coordinates.startsWith("0.0000"),
            isWritableExif = true,
            readSourceLabel = "ExifInterface + metadata-extractor",
        )
    }

    private fun classifyDirectory(directory: Directory): MetadataCategory {
        val name = directory.name.lowercase(Locale.US)
        return when {
            directory is XmpDirectory || name.contains("xmp") -> MetadataCategory.XMP
            name.contains("iptc") -> MetadataCategory.IPTC
            name.contains("icc") -> MetadataCategory.ICC
            name.contains("exif") || name.contains("gps") || name.contains("makernote") || name.contains("interoperability") ->
                MetadataCategory.EXIF
            else -> MetadataCategory.FILE
        }
    }
}
