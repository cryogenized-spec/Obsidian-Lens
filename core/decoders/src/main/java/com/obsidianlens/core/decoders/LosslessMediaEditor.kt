package com.obsidianlens.core.decoders

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.DrawableRes
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

enum class EditExportMode {
    LOSSLESS_EXIF_ORIENTATION,
    RENDERED_COPY,
    INDEX_ONLY,
}

data class EditExportResult(
    val success: Boolean,
    val mode: EditExportMode,
    val outputUri: Uri? = null,
    val outputLabel: String = "",
    val errorMessage: String? = null,
)

/**
 * Built-in offline photo editor engine supporting:
 * 1. **Lossless JPEG/PNG/WebP rotation** by updating ONLY `ExifInterface.TAG_ORIENTATION`
 *    (zero pixel re-compression or generation loss).
 * 2. **Rendered copy export** for crop aspect ratio, straighten angle (`-45°..+45°`),
 *    and tone adjustments (exposure, contrast, saturation, warmth).
 */
object LosslessMediaEditor {

    private val losslessExifMimes = setOf(
        "image/jpeg",
        "image/jpg",
        "image/png",
        "image/webp",
    )

    /**
     * Returns true when ONLY 90°/180°/270° rotation changed on a JPEG/PNG/WebP file,
     * allowing an instant lossless EXIF orientation tag write with zero pixel decode/re-encode.
     */
    fun isLosslessOrientationOnly(
        rotationDegrees: Int,
        straightenDegrees: Float,
        aspectLabel: String,
        exposure: Float,
        contrast: Float,
        saturation: Float,
        warmth: Float,
        mimeType: String,
    ): Boolean {
        val normalizedRot = ((rotationDegrees % 360) + 360) % 360
        val hasQuarterTurn = normalizedRot == 90 || normalizedRot == 180 || normalizedRot == 270
        val hasPixelEdits = abs(straightenDegrees) > 0.05f ||
            aspectLabel != "FREE" ||
            abs(exposure) > 0.005f ||
            abs(contrast - 1f) > 0.005f ||
            abs(saturation - 1f) > 0.005f ||
            abs(warmth) > 0.005f

        val mimeLower = mimeType.lowercase(Locale.US)
        val mimeSupported = mimeLower.isEmpty() || mimeLower in losslessExifMimes
        return hasQuarterTurn && !hasPixelEdits && mimeSupported
    }

    /**
     * Computes the new EXIF orientation tag value after rotating clockwise by
     * [deltaDegreesCw] (normalized to 0, 90, 180, or 270). Preserves horizontal/vertical
     * flip states if present in the source tag.
     */
    fun computeRotatedExifOrientation(
        currentOrientation: Int,
        deltaDegreesCw: Int,
    ): Int {
        val steps = (((deltaDegreesCw % 360) + 360) % 360) / 90
        if (steps == 0) return if (currentOrientation == ExifInterface.ORIENTATION_UNDEFINED) {
            ExifInterface.ORIENTATION_NORMAL
        } else {
            currentOrientation
        }

        val normalCycle = listOf(
            ExifInterface.ORIENTATION_NORMAL,
            ExifInterface.ORIENTATION_ROTATE_90,
            ExifInterface.ORIENTATION_ROTATE_180,
            ExifInterface.ORIENTATION_ROTATE_270,
        )
        val flippedCycle = listOf(
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL,
            ExifInterface.ORIENTATION_TRANSPOSE,
            ExifInterface.ORIENTATION_FLIP_VERTICAL,
            ExifInterface.ORIENTATION_TRANSVERSE,
        )

        val normalIdx = normalCycle.indexOf(currentOrientation)
        if (normalIdx >= 0) {
            return normalCycle[(normalIdx + steps) % 4]
        }
        val flippedIdx = flippedCycle.indexOf(currentOrientation)
        if (flippedIdx >= 0) {
            return flippedCycle[(flippedIdx + steps) % 4]
        }
        return normalCycle[steps % 4]
    }

    fun degreesToExifOrientation(rotationDegrees: Int): Int =
        computeRotatedExifOrientation(ExifInterface.ORIENTATION_NORMAL, rotationDegrees)

    fun orientationLabel(orientation: Int): String = when (orientation) {
        ExifInterface.ORIENTATION_NORMAL -> "Top-left (0°)"
        ExifInterface.ORIENTATION_ROTATE_90 -> "Right-top (90° CW)"
        ExifInterface.ORIENTATION_ROTATE_180 -> "Bottom-right (180°)"
        ExifInterface.ORIENTATION_ROTATE_270 -> "Left-bottom (270° CW)"
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> "Mirrored Horizontal"
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> "Mirrored Vertical"
        else -> "Standard"
    }

    /**
     * Performs lossless orientation-tag-only rotation on a JPEG/PNG/WebP MediaStore URI
     * via AndroidX [ExifInterface.saveAttributes] without touching compressed pixel streams.
     */
    suspend fun applyLosslessOrientationRotation(
        context: Context,
        contentUri: Uri,
        deltaDegreesCw: Int,
    ): EditExportResult = withContext(Dispatchers.IO) {
        val result = runCatching {
            context.contentResolver.openFileDescriptor(contentUri, "rw")?.use { pfd ->
                val exif = ExifInterface(pfd.fileDescriptor)
                val current = exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
                val updated = computeRotatedExifOrientation(current, deltaDegreesCw)
                exif.setAttribute(ExifInterface.TAG_ORIENTATION, updated.toString())
                exif.saveAttributes()
                EditExportResult(
                    success = true,
                    mode = EditExportMode.LOSSLESS_EXIF_ORIENTATION,
                    outputUri = contentUri,
                    outputLabel = "Lossless EXIF rotation (${orientationLabel(updated)})",
                )
            } ?: EditExportResult(
                success = false,
                mode = EditExportMode.INDEX_ONLY,
                errorMessage = "Read-write descriptor unavailable for URI",
            )
        }
        result.getOrElse { err ->
            EditExportResult(
                success = false,
                mode = EditExportMode.INDEX_ONLY,
                errorMessage = err.message ?: "EXIF write requires user media permission",
            )
        }
    }

    /**
     * Renders crop, straighten, rotation, and tone adjustments into a brand-new copy
     * saved to MediaStore (Pictures/ObsidianLens) or local fallback storage.
     */
    suspend fun renderEditedCopy(
        context: Context,
        sourceUri: Uri?,
        @DrawableRes fallbackRes: Int,
        sourceFileName: String,
        mimeType: String,
        rotationDegrees: Int,
        straightenDegrees: Float,
        aspectLabel: String,
        exposure: Float,
        contrast: Float,
        saturation: Float,
        warmth: Float,
    ): EditExportResult = withContext(Dispatchers.IO) {
        if (sourceUri != null && isLosslessOrientationOnly(
                rotationDegrees = rotationDegrees,
                straightenDegrees = straightenDegrees,
                aspectLabel = aspectLabel,
                exposure = exposure,
                contrast = contrast,
                saturation = saturation,
                warmth = warmth,
                mimeType = mimeType,
            )
        ) {
            val lossless = applyLosslessOrientationRotation(context, sourceUri, rotationDegrees)
            if (lossless.success) return@withContext lossless
        }

        runCatching {
            val decoded = decodeBoundedBitmap(
                context = context,
                sourceUri = sourceUri,
                fallbackRes = fallbackRes,
                sourceFileName = sourceFileName,
                mimeType = mimeType,
                maxDim = 2560,
            )
                ?: return@withContext EditExportResult(
                    success = false,
                    mode = EditExportMode.INDEX_ONLY,
                    errorMessage = "Unable to decode source bitmap",
                )

            val processed = renderBitmapPipeline(
                source = decoded,
                rotationDegrees = rotationDegrees,
                straightenDegrees = straightenDegrees,
                aspectLabel = aspectLabel,
                exposure = exposure,
                contrast = contrast,
                saturation = saturation,
                warmth = warmth,
            )

            val baseName = sourceFileName.substringBeforeLast('.').ifBlank { "IMG_EDIT" }
            val stamp = System.currentTimeMillis() / 1000L
            val mimeLower = mimeType.lowercase(Locale.US)
            val (ext, outMime, compressFormat) = when {
                mimeLower == "image/png" -> Triple("png", "image/png", Bitmap.CompressFormat.PNG)
                mimeLower == "image/webp" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                    Triple("webp", "image/webp", Bitmap.CompressFormat.WEBP_LOSSY)
                else -> Triple("jpg", "image/jpeg", Bitmap.CompressFormat.JPEG)
            }
            val outputName = "${baseName}_ED_$stamp.$ext"

            val savedUri = saveBitmapToMediaStoreOrAppStorage(
                context = context,
                bitmap = processed,
                displayName = outputName,
                mimeType = outMime,
                format = compressFormat,
            )

            if (processed !== decoded) processed.recycle()
            decoded.recycle()

            EditExportResult(
                success = savedUri != null,
                mode = EditExportMode.RENDERED_COPY,
                outputUri = savedUri,
                outputLabel = "Saved edited copy $outputName",
            )
        }.getOrElse { err ->
            EditExportResult(
                success = false,
                mode = EditExportMode.INDEX_ONLY,
                errorMessage = err.message ?: "Export failed",
            )
        }
    }

    private fun decodeBoundedBitmap(
        context: Context,
        sourceUri: Uri?,
        @DrawableRes fallbackRes: Int,
        sourceFileName: String,
        mimeType: String,
        maxDim: Int,
    ): Bitmap? {
        if (sourceUri != null) {
            // Invoke LibRaw strictly on EXPORT stage for Camera RAW sources (DNG/CR2/CR3/NEF/ARW/RAF)
            if (FormatMagicDetector.isRawExtensionOrMime(sourceFileName, mimeType)) {
                val rawDecoded = RawDecoderRouter.decodeUriForStage(
                    context = context,
                    uri = sourceUri,
                    stage = DecodeStage.EXPORT,
                    fileName = sourceFileName,
                    mimeType = mimeType,
                    maxDimensionPx = maxDim,
                )
                if (rawDecoded.bitmap != null) return rawDecoded.bitmap
            }

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(sourceUri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                val sampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxDim)
                val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
                return context.contentResolver.openInputStream(sourceUri)?.use {
                    BitmapFactory.decodeStream(it, null, decodeOpts)
                }
            }
            return null
        }
        return BitmapFactory.decodeResource(context.resources, fallbackRes)
    }

    private fun computeInSampleSize(width: Int, height: Int, maxDim: Int): Int {
        var sample = 1
        while (width / sample > maxDim || height / sample > maxDim) {
            sample *= 2
        }
        return sample
    }

    private fun renderBitmapPipeline(
        source: Bitmap,
        rotationDegrees: Int,
        straightenDegrees: Float,
        aspectLabel: String,
        exposure: Float,
        contrast: Float,
        saturation: Float,
        warmth: Float,
    ): Bitmap {
        val totalAngle = rotationDegrees.toFloat() + straightenDegrees
        val quarterTurnSwapsDims = ((rotationDegrees % 180) + 180) % 180 == 90
        val baseW = if (quarterTurnSwapsDims) source.height else source.width
        val baseH = if (quarterTurnSwapsDims) source.width else source.height

        // Target crop rectangle honoring aspect ratio
        val targetAspect = when (aspectLabel) {
            "1:1" -> 1f
            "4:3" -> 4f / 3f
            "16:9" -> 16f / 9f
            else -> baseW.toFloat() / baseH.coerceAtLeast(1).toFloat()
        }
        val currentAspect = baseW.toFloat() / baseH.coerceAtLeast(1).toFloat()
        val outW: Int
        val outH: Int
        if (currentAspect > targetAspect) {
            outH = baseH
            outW = (baseH * targetAspect).roundToInt().coerceIn(1, baseW)
        } else {
            outW = baseW
            outH = (baseW / targetAspect).roundToInt().coerceIn(1, baseH)
        }

        // Auto-scale slightly when straighten is non-zero so rotated corners never expose black gaps
        val straightenRad = Math.toRadians(abs(straightenDegrees).toDouble())
        val autoZoom = if (abs(straightenDegrees) > 0.05f) {
            (cos(straightenRad) + sin(straightenRad)).toFloat()
        } else {
            1f
        }

        val output = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val matrix = Matrix().apply {
            postTranslate(-source.width / 2f, -source.height / 2f)
            postRotate(totalAngle)
            postScale(autoZoom, autoZoom)
            postTranslate(outW / 2f, outH / 2f)
        }

        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val hasTone = abs(exposure) > 0.005f ||
            abs(contrast - 1f) > 0.005f ||
            abs(saturation - 1f) > 0.005f ||
            abs(warmth) > 0.005f
        if (hasTone) {
            val satMatrix = ColorMatrix().apply { setSaturation(saturation) }
            val arr = satMatrix.array
            val c = contrast
            val b = exposure * 70f + (1f - c) * 128f
            val warmR = warmth * 24f
            val warmB = -warmth * 24f
            val combined = ColorMatrix(
                floatArrayOf(
                    arr[0] * c, arr[1] * c, arr[2] * c, 0f, b + warmR,
                    arr[5] * c, arr[6] * c, arr[7] * c, 0f, b,
                    arr[10] * c, arr[11] * c, arr[12] * c, 0f, b + warmB,
                    0f, 0f, 0f, 1f, 0f,
                ),
            )
            paint.colorFilter = ColorMatrixColorFilter(combined)
        }

        canvas.drawBitmap(source, matrix, paint)
        return output
    }

    private fun saveBitmapToMediaStoreOrAppStorage(
        context: Context,
        bitmap: Bitmap,
        displayName: String,
        mimeType: String,
        format: Bitmap.CompressFormat,
    ): Uri? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_PICTURES}/ObsidianLens",
                )
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val inserted = runCatching {
                resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            }.getOrNull()

            if (inserted != null) {
                val written = runCatching {
                    resolver.openOutputStream(inserted)?.use { out ->
                        bitmap.compress(format, 95, out)
                    } ?: false
                }.getOrDefault(false)

                if (written) {
                    val finalizeValues = ContentValues().apply {
                        put(MediaStore.Images.Media.IS_PENDING, 0)
                    }
                    resolver.update(inserted, finalizeValues, null, null)
                    return inserted
                } else {
                    resolver.delete(inserted, null, null)
                }
            }
        }

        // App-private Pictures fallback (always succeeds offline without extra permissions)
        val outDir = File(context.filesDir, "edited_exports").apply { mkdirs() }
        val outFile = File(outDir, displayName)
        FileOutputStream(outFile).use { fos ->
            bitmap.compress(format, 95, fos)
        }
        return Uri.fromFile(outFile)
    }
}
