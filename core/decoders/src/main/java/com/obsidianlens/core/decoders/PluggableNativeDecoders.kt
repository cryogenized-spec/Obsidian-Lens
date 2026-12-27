package com.obsidianlens.core.decoders

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import java.nio.ByteBuffer
import java.util.Locale

enum class DecodeStage {
    /** 120 Hz timeline grid thumbnails — NEVER invokes LibRaw. */
    THUMBNAIL_GRID,

    /** Initial unzoomed full-screen frame — uses fast embedded preview for RAW. */
    FULLSCREEN_FIT,

    /** Deep pinch-zoom full-screen inspection — eligible for LibRaw full demosaic. */
    FULLSCREEN_ZOOM,

    /** High-precision editor export — eligible for LibRaw full demosaic. */
    EXPORT,
}

data class PluggableDecodeResult(
    val bitmap: Bitmap?,
    val decoderId: String,
    val license: String,
    val stage: DecodeStage,
    val usedNativeJni: Boolean,
    val pageAlignmentBytes: Int = CodecRegistry.REQUIRED_PAGE_ALIGNMENT_BYTES,
    val fallbackNote: String? = null,
)

/**
 * Runtime JNI loader and capability inspector for 16 KB page-aligned native modules.
 * All native libraries are strictly optional and gracefully degrade when absent in `libre` builds.
 */
object NativeDecoderBridge {

    @Volatile
    private var umbrellaLoaded: Boolean? = null

    @Volatile
    private var avifNativeLoaded: Boolean? = null

    @Volatile
    private var jxlNativeLoaded: Boolean? = null

    @Volatile
    private var rawNativeLoaded: Boolean? = null

    @Volatile
    private var lgplFfmpegLoaded: Boolean? = null

    @Volatile
    private var libmpvLoaded: Boolean? = null

    fun isUmbrellaNativeAvailable(): Boolean {
        umbrellaLoaded?.let { return it }
        val loaded = tryLoad("obsidian_decoders")
        umbrellaLoaded = loaded
        return loaded
    }

    fun compiledCapabilityTokens(): Set<String> {
        if (!isUmbrellaNativeAvailable()) return emptySet()
        return runCatching {
            nativeGetCompiledCapabilities()
                .split(';')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
        }.getOrDefault(emptySet())
    }

    private fun hasCompiledNativeCapability(prefix: String): Boolean =
        compiledCapabilityTokens().any { it.startsWith(prefix) }

    fun isAvifNativeAvailable(): Boolean {
        avifNativeLoaded?.let { return it }
        val loaded = hasCompiledNativeCapability("avif=") ||
            tryLoad("avif_obsidian") ||
            tryLoad("avif_android") ||
            hasClass("org.aomedia.avif.android.AvifDecoder")
        avifNativeLoaded = loaded
        return loaded
    }

    fun isJxlNativeAvailable(): Boolean {
        jxlNativeLoaded?.let { return it }
        val loaded = hasCompiledNativeCapability("jxl=") ||
            tryLoad("jxl_obsidian") ||
            tryLoad("jxlcoder") ||
            hasClass("com.awxkee.jxlcoder.JxlCoder")
        jxlNativeLoaded = loaded
        return loaded
    }

    fun isLibRawNativeAvailable(): Boolean {
        rawNativeLoaded?.let { return it }
        val loaded = hasCompiledNativeCapability("raw=") ||
            tryLoad("raw_obsidian") ||
            tryLoad("raw")
        rawNativeLoaded = loaded
        return loaded
    }

    fun isLgplFfmpegAvailable(): Boolean {
        lgplFfmpegLoaded?.let { return it }
        val hasRenderer = hasClass("androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer")
        val hasNative = hasCompiledNativeCapability("audio=ffmpeg") || tryLoad("ffmpegJNI")
        val loaded = hasRenderer && hasNative
        lgplFfmpegLoaded = loaded
        return loaded
    }

    fun isLibmpvAvailable(): Boolean {
        libmpvLoaded?.let { return it }
        val loaded = tryLoad("mpv") && hasClass("is.xyz.mpv.MPVLib")
        libmpvLoaded = loaded
        return loaded
    }

    fun reportedPageAlignmentBytes(): Int {
        if (!isUmbrellaNativeAvailable()) return CodecRegistry.REQUIRED_PAGE_ALIGNMENT_BYTES
        return runCatching { nativeGetPageAlignmentBytes() }
            .getOrDefault(CodecRegistry.REQUIRED_PAGE_ALIGNMENT_BYTES)
    }

    fun decodeAvifViaJni(encodedBytes: ByteArray, maxDimension: Int): Bitmap? {
        if (!isUmbrellaNativeAvailable()) return null
        return runCatching {
            val outDims = IntArray(2)
            val rgba = nativeDecodeAvifRgba(encodedBytes, maxDimension, outDims) ?: return null
            rgbaBytesToBitmap(rgba, outDims[0], outDims[1])
        }.getOrNull()
    }

    fun decodeJxlViaJni(encodedBytes: ByteArray, maxDimension: Int): Bitmap? {
        if (!isUmbrellaNativeAvailable()) return null
        return runCatching {
            val outDims = IntArray(2)
            val rgba = nativeDecodeJxlRgba(encodedBytes, maxDimension, outDims) ?: return null
            rgbaBytesToBitmap(rgba, outDims[0], outDims[1])
        }.getOrNull()
    }

    fun decodeRawFullViaLibRaw(rawBytes: ByteArray, halfSize: Boolean): Bitmap? {
        if (!isUmbrellaNativeAvailable()) return null
        return runCatching {
            val outDims = IntArray(2)
            val rgba = nativeDecodeRawFullRgba(rawBytes, halfSize, outDims) ?: return null
            rgbaBytesToBitmap(rgba, outDims[0], outDims[1])
        }.getOrNull()
    }

    private fun rgbaBytesToBitmap(rgba: ByteArray, width: Int, height: Int): Bitmap? {
        if (width <= 0 || height <= 0 || rgba.size < width * height * 4) return null
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(rgba))
        return bitmap
    }

    private fun tryLoad(libName: String): Boolean =
        runCatching {
            System.loadLibrary(libName)
            true
        }.getOrDefault(false)

    private fun hasClass(fqcn: String): Boolean =
        runCatching {
            Class.forName(fqcn)
            true
        }.getOrDefault(false)

    @JvmStatic
    private external fun nativeGetPageAlignmentBytes(): Int

    @JvmStatic
    private external fun nativeGetCompiledCapabilities(): String

    @JvmStatic
    private external fun nativeDecodeAvifRgba(
        encodedBytes: ByteArray,
        maxDimension: Int,
        outWidthHeight: IntArray,
    ): ByteArray?

    @JvmStatic
    private external fun nativeDecodeJxlRgba(
        encodedBytes: ByteArray,
        maxDimension: Int,
        outWidthHeight: IntArray,
    ): ByteArray?

    @JvmStatic
    private external fun nativeDecodeRawFullRgba(
        rawBytes: ByteArray,
        halfSize: Boolean,
        outWidthHeight: IntArray,
    ): ByteArray?
}

/**
 * AVIF routing strategy:
 * - **API 31+ (Android 12+)**: Zero-bloat platform `ImageDecoder`.
 * - **API 24–30**: Optional `libavif` + AOM JNI module (`~2–3 MB/ABI`, `BSD-2-Clause`).
 */
object AvifDecoderRouter {

    enum class Backend(val id: String, val license: String) {
        PLATFORM_IMAGE_DECODER("platform_imagedecoder_avif", "AOSP Platform (API 31+)"),
        OPTIONAL_LIBAVIF_AOM("libavif_aom_jni", "BSD-2-Clause"),
        UNAVAILABLE("avif_unavailable", "BSD-2-Clause"),
    }

    fun selectBackend(
        sdkInt: Int = Build.VERSION.SDK_INT,
        optionalCodecsEnabled: Boolean = AppEdition.current.includesOptionalCodecs,
        nativeAvifPresent: Boolean = NativeDecoderBridge.isAvifNativeAvailable(),
    ): Backend = when {
        sdkInt >= Build.VERSION_CODES.S -> Backend.PLATFORM_IMAGE_DECODER
        optionalCodecsEnabled && nativeAvifPresent -> Backend.OPTIONAL_LIBAVIF_AOM
        else -> Backend.UNAVAILABLE
    }

    fun decode(
        encodedBytes: ByteArray,
        maxDimensionPx: Int = 2048,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): PluggableDecodeResult {
        val backend = selectBackend(sdkInt = sdkInt)
        if (backend == Backend.PLATFORM_IMAGE_DECODER && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val bitmap = runCatching {
                val source = ImageDecoder.createSource(ByteBuffer.wrap(encodedBytes))
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    val maxSrc = maxOf(info.size.width, info.size.height).coerceAtLeast(1)
                    if (maxSrc > maxDimensionPx) {
                        val scale = maxDimensionPx.toFloat() / maxSrc
                        decoder.setTargetSize(
                            (info.size.width * scale).toInt().coerceAtLeast(1),
                            (info.size.height * scale).toInt().coerceAtLeast(1),
                        )
                    }
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }.getOrNull()
            return PluggableDecodeResult(
                bitmap = bitmap,
                decoderId = backend.id,
                license = backend.license,
                stage = DecodeStage.FULLSCREEN_FIT,
                usedNativeJni = false,
            )
        }

        if (backend == Backend.OPTIONAL_LIBAVIF_AOM) {
            val jniBitmap = NativeDecoderBridge.decodeAvifViaJni(encodedBytes, maxDimensionPx)
                ?: decodeViaAomAvifReflection(encodedBytes)
            return PluggableDecodeResult(
                bitmap = jniBitmap,
                decoderId = backend.id,
                license = backend.license,
                stage = DecodeStage.FULLSCREEN_FIT,
                usedNativeJni = jniBitmap != null,
                fallbackNote = if (jniBitmap == null) "libavif JNI returned null frame" else null,
            )
        }

        return PluggableDecodeResult(
            bitmap = null,
            decoderId = backend.id,
            license = backend.license,
            stage = DecodeStage.FULLSCREEN_FIT,
            usedNativeJni = false,
            fallbackNote = "AVIF on API < 31 requires full edition with optional libavif+AOM module",
        )
    }

    private fun decodeViaAomAvifReflection(encodedBytes: ByteArray): Bitmap? = runCatching {
        val cls = Class.forName("org.aomedia.avif.android.AvifDecoder")
        val infoCls = Class.forName("org.aomedia.avif.android.AvifDecoder\$Info")
        val info = infoCls.getDeclaredConstructor().newInstance()
        val buf = ByteBuffer.allocateDirect(encodedBytes.size).apply {
            put(encodedBytes)
            rewind()
        }
        val getInfo = cls.getMethod("getInfo", ByteBuffer::class.java, Int::class.javaPrimitiveType, infoCls)
        val ok = getInfo.invoke(null, buf, encodedBytes.size, info) as? Boolean ?: false
        if (!ok) return@runCatching null
        val w = infoCls.getField("width").getInt(info)
        val h = infoCls.getField("height").getInt(info)
        if (w <= 0 || h <= 0) return@runCatching null
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val decode = cls.getMethod(
            "decode",
            ByteBuffer::class.java,
            Int::class.javaPrimitiveType,
            Bitmap::class.java,
        )
        val decoded = decode.invoke(null, buf, encodedBytes.size, bitmap) as? Boolean ?: false
        if (decoded) bitmap else null
    }.getOrNull()
}

/**
 * Optional JPEG XL (`.jxl`) native decoder router (`BSD-3-Clause / Apache-2.0`).
 */
object JxlDecoderRouter {

    const val DECODER_ID: String = "libjxl_jni"
    const val LICENSE: String = "BSD-3-Clause / Apache-2.0"

    fun isAvailable(
        optionalCodecsEnabled: Boolean = AppEdition.current.includesOptionalCodecs,
        nativeJxlPresent: Boolean = NativeDecoderBridge.isJxlNativeAvailable(),
    ): Boolean = optionalCodecsEnabled && nativeJxlPresent

    fun decode(
        encodedBytes: ByteArray,
        maxDimensionPx: Int = 2048,
    ): PluggableDecodeResult {
        if (!isAvailable()) {
            return PluggableDecodeResult(
                bitmap = null,
                decoderId = DECODER_ID,
                license = LICENSE,
                stage = DecodeStage.FULLSCREEN_FIT,
                usedNativeJni = false,
                fallbackNote = "JPEG XL requires optional libjxl module (BSD-3-Clause / Apache-2.0)",
            )
        }

        val bitmap = NativeDecoderBridge.decodeJxlViaJni(encodedBytes, maxDimensionPx)
            ?: decodeViaJxlCoderReflection(encodedBytes)

        return PluggableDecodeResult(
            bitmap = bitmap,
            decoderId = DECODER_ID,
            license = LICENSE,
            stage = DecodeStage.FULLSCREEN_FIT,
            usedNativeJni = bitmap != null,
            fallbackNote = if (bitmap == null) "libjxl module did not decode frame" else null,
        )
    }

    private fun decodeViaJxlCoderReflection(encodedBytes: ByteArray): Bitmap? = runCatching {
        val cls = Class.forName("com.awxkee.jxlcoder.JxlCoder")
        val instance = cls.getField("INSTANCE").get(null)
        val method = cls.getMethod("decode", ByteArray::class.java)
        method.invoke(instance, encodedBytes) as? Bitmap
    }.getOrNull()
}

/** Injectable seam so unit tests can strictly verify when LibRaw is (and is NOT) invoked. */
fun interface LibRawInvoker {
    fun decodeFullRaw(rawBytes: ByteArray, halfSize: Boolean): Bitmap?
}

/**
 * Two-stage Camera RAW decoder router (`DNG`, `CR2`, `CR3`, `NEF`, `ARW`, `RAF`):
 * 1. `THUMBNAIL_GRID` / `FULLSCREEN_FIT` -> **Fast-path embedded JPEG preview** (ZERO LibRaw calls).
 * 2. `FULLSCREEN_ZOOM` / `EXPORT` -> **LibRaw (`LGPL-2.1 / CDDL-1.0`)** invoked strictly here,
 *    with automatic fallback to platform `ImageDecoder` (DNG) or full-res embedded preview.
 */
object RawDecoderRouter {

    const val EMBEDDED_PREVIEW_ID: String = "raw_embedded_jpeg_fastpath"
    const val LIBRAW_ID: String = "libraw_lgpl_jni"
    const val LIBRAW_LICENSE: String = "LGPL-2.1 / CDDL-1.0"

    fun shouldInvokeLibRaw(
        stage: DecodeStage,
        optionalCodecsEnabled: Boolean = AppEdition.current.includesOptionalCodecs,
        libRawNativePresent: Boolean = NativeDecoderBridge.isLibRawNativeAvailable(),
    ): Boolean {
        val stageRequiresFullDemosaic = stage == DecodeStage.FULLSCREEN_ZOOM || stage == DecodeStage.EXPORT
        return stageRequiresFullDemosaic && optionalCodecsEnabled && libRawNativePresent
    }

    fun decodeBytesForStage(
        rawBytes: ByteArray,
        stage: DecodeStage,
        fileName: String? = null,
        mimeType: String? = null,
        maxDimensionPx: Int = if (stage == DecodeStage.THUMBNAIL_GRID) 480 else 2560,
        optionalCodecsEnabled: Boolean = AppEdition.current.includesOptionalCodecs,
        libRawNativePresent: Boolean = NativeDecoderBridge.isLibRawNativeAvailable(),
        libRawInvoker: LibRawInvoker = LibRawInvoker { bytes, halfSize ->
            NativeDecoderBridge.decodeRawFullViaLibRaw(bytes, halfSize)
        },
        previewBitmapDecoder: (ByteArray, Int) -> Bitmap? = { jpeg, maxDim ->
            RawEmbeddedPreviewExtractor.decodeSampledJpeg(jpeg, maxDim)
        },
    ): PluggableDecodeResult {
        // Strictly invoke LibRaw ONLY when zooming full-screen or exporting
        if (shouldInvokeLibRaw(stage, optionalCodecsEnabled, libRawNativePresent)) {
            val fullDemosaic = libRawInvoker.decodeFullRaw(
                rawBytes,
                stage == DecodeStage.FULLSCREEN_ZOOM,
            )
            if (fullDemosaic != null) {
                return PluggableDecodeResult(
                    bitmap = fullDemosaic,
                    decoderId = LIBRAW_ID,
                    license = LIBRAW_LICENSE,
                    stage = stage,
                    usedNativeJni = true,
                )
            }
        }

        // Fast-path embedded JPEG preview (guaranteed on THUMBNAIL_GRID & FULLSCREEN_FIT)
        val preview = RawEmbeddedPreviewExtractor.extractFromBytes(rawBytes, fileName, mimeType)
        val previewBitmap = preview?.let { previewBitmapDecoder(it.jpegBytes, maxDimensionPx) }
        return PluggableDecodeResult(
            bitmap = previewBitmap,
            decoderId = EMBEDDED_PREVIEW_ID,
            license = "Built-in Pure Kotlin",
            stage = stage,
            usedNativeJni = false,
            fallbackNote = preview?.extractionStrategy ?: "No embedded JPEG preview found",
        )
    }

    fun decodeUriForStage(
        context: Context,
        uri: Uri,
        stage: DecodeStage,
        fileName: String? = null,
        mimeType: String? = null,
        maxDimensionPx: Int = if (stage == DecodeStage.THUMBNAIL_GRID) 480 else 2560,
    ): PluggableDecodeResult {
        // On grid thumbnails, never load the entire 80 MB RAW into RAM — stream bounded preview only
        if (stage == DecodeStage.THUMBNAIL_GRID) {
            val bitmap = RawEmbeddedPreviewExtractor.decodePreviewBitmap(
                context = context,
                uri = uri,
                fileName = fileName,
                mimeType = mimeType,
                maxDimensionPx = maxDimensionPx,
            )
            return PluggableDecodeResult(
                bitmap = bitmap,
                decoderId = EMBEDDED_PREVIEW_ID,
                license = "Built-in Pure Kotlin",
                stage = stage,
                usedNativeJni = false,
                fallbackNote = "Timeline fast-path embedded JPEG (LibRaw bypassed)",
            )
        }

        val rawBytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }.getOrNull() ?: return PluggableDecodeResult(
            bitmap = null,
            decoderId = EMBEDDED_PREVIEW_ID,
            license = "Built-in Pure Kotlin",
            stage = stage,
            usedNativeJni = false,
            fallbackNote = "Unable to open RAW stream",
        )

        val result = decodeBytesForStage(
            rawBytes = rawBytes,
            stage = stage,
            fileName = fileName,
            mimeType = mimeType,
            maxDimensionPx = maxDimensionPx,
        )
        if (result.bitmap != null) return result

        // Platform DNG ImageDecoder fallback on API 28+ when LibRaw isn't present and no JPEG preview exists
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val platformDng = runCatching {
                val src = ImageDecoder.createSource(context.contentResolver, uri)
                ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                    val maxSrc = maxOf(info.size.width, info.size.height).coerceAtLeast(1)
                    if (maxSrc > maxDimensionPx) {
                        val scale = maxDimensionPx.toFloat() / maxSrc
                        decoder.setTargetSize(
                            (info.size.width * scale).toInt().coerceAtLeast(1),
                            (info.size.height * scale).toInt().coerceAtLeast(1),
                        )
                    }
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }.getOrNull()
            if (platformDng != null) {
                return PluggableDecodeResult(
                    bitmap = platformDng,
                    decoderId = "platform_imagedecoder_dng",
                    license = "AOSP Platform",
                    stage = stage,
                    usedNativeJni = false,
                )
            }
        }
        return result
    }
}

enum class VideoAudioEngine(
    val badgeLabel: String,
    val license: String,
    val approxSizeLabel: String,
) {
    HARDWARE_MEDIACODEC(
        badgeLabel = "MEDIA3 • HW MEDIACODEC",
        license = "AOSP Platform",
        approxSizeLabel = "0 KB",
    ),
    MEDIA3_LGPL_FFMPEG(
        badgeLabel = "MEDIA3 • LGPL FFMPEG",
        license = "LGPL-2.1 (0 GPL)",
        approxSizeLabel = "~8.7 MB libffmpegJNI.so",
    ),
    LIBMPV_LGPL(
        badgeLabel = "LIBMPV • LGPL",
        license = "LGPL-2.1+ (0 GPL)",
        approxSizeLabel = "~11.1 MB libmpv",
    ),
}

/**
 * LGPL-only non-standard video container & audio codec policy for AndroidX Media3:
 * supports MKV, AVI, AC-3, DTS, E-AC-3, and TrueHD via optional LGPL `libffmpegJNI.so`
 * (~8.7 MB compressed) or `libmpv` (~11.0–11.3 MB) with **zero GPL codecs bundled**.
 */
object Media3LgplAudioPolicy {

    val extendedAudioMimeTypes: Set<String> = setOf(
        "audio/ac3",
        "audio/eac3",
        "audio/eac3-joc",
        "audio/vnd.dts",
        "audio/vnd.dts.hd",
        "audio/true-hd",
        "audio/flac",
        "audio/alac",
    )

    val extendedContainerExtensions: Set<String> = setOf("mkv", "avi", "mka", "ts", "m2ts")

    fun isCodecLgplCompliant(codecIdentifier: String): Boolean {
        val normalized = codecIdentifier.lowercase(Locale.US).trim()
        if (normalized.isEmpty()) return false
        return CodecRegistry.prohibitedGplCodecs.none { forbidden ->
            normalized.contains(forbidden)
        }
    }

    fun requiresExtendedAudioOrContainer(fileName: String?, mimeType: String?): Boolean {
        val kind = FormatMagicDetector.detectFromMetadata(fileName, mimeType)
        if (kind.isNonStandardVideoContainer) return true
        val ext = fileName?.substringAfterLast('.', "")?.lowercase(Locale.US).orEmpty()
        val mime = mimeType?.lowercase(Locale.US).orEmpty()
        return ext in extendedContainerExtensions || mime in extendedAudioMimeTypes
    }

    fun resolveVideoAudioEngine(
        fileName: String?,
        mimeType: String?,
        optionalCodecsEnabled: Boolean = AppEdition.current.includesOptionalCodecs,
        lgplFfmpegPresent: Boolean = NativeDecoderBridge.isLgplFfmpegAvailable(),
        libmpvPresent: Boolean = NativeDecoderBridge.isLibmpvAvailable(),
    ): VideoAudioEngine {
        val needsExtension = requiresExtendedAudioOrContainer(fileName, mimeType)
        if (optionalCodecsEnabled && lgplFfmpegPresent) {
            return VideoAudioEngine.MEDIA3_LGPL_FFMPEG
        }
        if (optionalCodecsEnabled && needsExtension && libmpvPresent) {
            return VideoAudioEngine.LIBMPV_LGPL
        }
        return VideoAudioEngine.HARDWARE_MEDIACODEC
    }
}
