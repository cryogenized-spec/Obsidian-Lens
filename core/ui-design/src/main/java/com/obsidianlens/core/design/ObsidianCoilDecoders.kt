package com.obsidianlens.core.design

import android.os.Build
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.decode.ImageSource
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.size.pxOrElse
import com.obsidianlens.core.decoders.AvifDecoderRouter
import com.obsidianlens.core.decoders.DecodeStage
import com.obsidianlens.core.decoders.FormatMagicDetector
import com.obsidianlens.core.decoders.JxlDecoderRouter
import com.obsidianlens.core.decoders.MediaFormatKind
import com.obsidianlens.core.decoders.RawDecoderRouter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Coil 3 pluggable [Decoder] integrating `:core:decoders` directly into the 120 Hz gallery pipeline:
 * - **Camera RAW (DNG, CR2, CR3, NEF, ARW, RAF)**: fast-path pure-Kotlin embedded JPEG preview
 *   extraction (`DecodeStage.THUMBNAIL_GRID`) — NEVER invokes LibRaw during timeline scrolling.
 * - **AVIF**: delegates to Android platform `ImageDecoder` on API 31+, and routes API 24–30 to
 *   optional BSD-2-Clause `libavif` + AOM JNI when bundled.
 * - **JPEG XL (`.jxl`)**: routes raw codestream & ISOBMFF containers to optional
 *   BSD-3-Clause / Apache-2.0 `libjxl` native module.
 */
class PluggableFormatCoilDecoder(
    private val source: ImageSource,
    private val options: Options,
    private val format: MediaFormatKind,
    private val mimeType: String?,
) : Decoder {

    override suspend fun decode(): DecodeResult = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()

        val maxDim = maxOf(
            options.size.width.pxOrElse { DEFAULT_GRID_MAX_PX },
            options.size.height.pxOrElse { DEFAULT_GRID_MAX_PX },
        ).coerceIn(128, 2560)

        val encodedBytes = source.source().use { buffered ->
            buffered.readByteArray()
        }
        currentCoroutineContext().ensureActive()

        val result = when {
            format.isRawCamera -> RawDecoderRouter.decodeBytesForStage(
                rawBytes = encodedBytes,
                stage = DecodeStage.THUMBNAIL_GRID,
                mimeType = mimeType,
                maxDimensionPx = maxDim,
            )
            format == MediaFormatKind.AVIF -> AvifDecoderRouter.decode(
                encodedBytes = encodedBytes,
                maxDimensionPx = maxDim,
            )
            format == MediaFormatKind.JXL -> JxlDecoderRouter.decode(
                encodedBytes = encodedBytes,
                maxDimensionPx = maxDim,
            )
            else -> throw IllegalStateException("Unsupported pluggable format: $format")
        }

        val bitmap = result.bitmap
            ?: throw IllegalStateException(
                result.fallbackNote ?: "Pluggable decoder ${result.decoderId} returned null",
            )

        DecodeResult(
            image = bitmap.asImage(),
            isSampled = true,
        )
    }

    class Factory : Decoder.Factory {

        override fun create(
            result: SourceFetchResult,
            options: Options,
            imageLoader: ImageLoader,
        ): Decoder? {
            val headerBytes = runCatching {
                val peek = result.source.source().peek()
                if (peek.request(64L)) {
                    peek.readByteArray(64L)
                } else {
                    val available = peek.buffer.size.toInt().coerceIn(0, 64)
                    if (available > 0) peek.readByteArray(available.toLong()) else ByteArray(0)
                }
            }.getOrDefault(ByteArray(0))

            val detected = FormatMagicDetector.detect(
                headerBytes = headerBytes,
                fileName = null,
                mimeType = result.mimeType,
            )

            return when {
                detected.isRawCamera -> PluggableFormatCoilDecoder(
                    source = result.source,
                    options = options,
                    format = detected,
                    mimeType = result.mimeType,
                )
                detected == MediaFormatKind.JXL && JxlDecoderRouter.isAvailable() ->
                    PluggableFormatCoilDecoder(
                        source = result.source,
                        options = options,
                        format = detected,
                        mimeType = result.mimeType,
                    )
                // AVIF: on API 31+ let Android's native ImageDecoder handle it with zero JNI bloat;
                // on API 24-30 engage optional libavif + AOM JNI when available.
                detected == MediaFormatKind.AVIF &&
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.S &&
                    AvifDecoderRouter.selectBackend() == AvifDecoderRouter.Backend.OPTIONAL_LIBAVIF_AOM ->
                    PluggableFormatCoilDecoder(
                        source = result.source,
                        options = options,
                        format = detected,
                        mimeType = result.mimeType,
                    )
                else -> null
            }
        }
    }

    companion object {
        private const val DEFAULT_GRID_MAX_PX = 512
    }
}
