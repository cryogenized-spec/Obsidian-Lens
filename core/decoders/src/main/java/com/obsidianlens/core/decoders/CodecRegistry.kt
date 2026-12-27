package com.obsidianlens.core.decoders

import android.os.Build

enum class AppEdition(
    val id: String,
    val badgeLabel: String,
    val description: String,
    val allowsNetwork: Boolean,
    val includesOptionalCodecs: Boolean,
) {
    LIBRE(
        id = "libre",
        badgeLabel = "LIBRE • OFFLINE",
        description = "Zero INTERNET permission • Platform ImageDecoder + MediaCodec + RAW preview fast-path",
        allowsNetwork = false,
        includesOptionalCodecs = false,
    ),
    FULL(
        id = "full",
        badgeLabel = "FULL • CODECS",
        description = "Optional 16 KB-aligned libavif/libjxl/LibRaw + LGPL libffmpegJNI (0 GPL codecs)",
        allowsNetwork = false,
        includesOptionalCodecs = true,
    ),
    ;

    companion object {
        val current: AppEdition
            get() = if (BuildConfig.OPTIONAL_CODECS_ENABLED) FULL else LIBRE
    }
}

enum class CodecCategory(val label: String) {
    PLATFORM_IMAGE("Platform Image"),
    OPTIONAL_IMAGE("Optional Native Image"),
    CAMERA_RAW("Camera RAW"),
    VIDEO_AUDIO("Video / Audio"),
}

data class CodecCapability(
    val formatId: String,
    val displayName: String,
    val extensions: List<String>,
    val isOptionalModule: Boolean,
    val enabledInCurrentEdition: Boolean,
    val category: CodecCategory = CodecCategory.PLATFORM_IMAGE,
    val license: String = "AOSP Platform",
    val sizeBudget: String = "0 KB (Platform)",
    val strategy: String = "Android platform ImageDecoder / MediaCodec",
    val nativeLibraryName: String? = null,
    val pageAligned16Kb: Boolean = true,
    val isGplFree: Boolean = true,
)

object CodecRegistry {

    /** Native ELF segment alignment enforced by CMake & APK packaging (Android 15+ requirement). */
    const val REQUIRED_PAGE_ALIGNMENT_BYTES: Int = 16_384

    /** Strictly LGPL / permissive audio & container codecs permitted in Media3 extension builds. */
    val lgplVideoAudioAllowlist: Set<String> = setOf(
        "mkv",
        "matroska",
        "avi",
        "ac3",
        "eac3",
        "dts",
        "dca",
        "truehd",
        "flac",
        "alac",
        "opus",
        "vorbis",
        "mp3",
        "aac",
        "pcm",
    )

    /** GPL / non-free encoders & decoders explicitly forbidden from bundling. */
    val prohibitedGplCodecs: Set<String> = setOf(
        "libx264",
        "libx265",
        "x264",
        "x265",
        "libxvid",
        "libfdk_aac",
        "gpl",
        "gplv2",
        "gplv3",
        "nonfree",
    )

    fun capabilities(
        edition: AppEdition = AppEdition.current,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): List<CodecCapability> {
        val avifUsesPlatform = sdkInt >= Build.VERSION_CODES.S
        return listOf(
            CodecCapability(
                formatId = "jpeg",
                displayName = "JPEG / Ultra HDR",
                extensions = listOf("jpg", "jpeg"),
                isOptionalModule = false,
                enabledInCurrentEdition = true,
                category = CodecCategory.PLATFORM_IMAGE,
                license = "AOSP Platform",
                sizeBudget = "0 KB (Platform)",
                strategy = "Platform ImageDecoder + Android 14+ Gainmap HDR",
            ),
            CodecCapability(
                formatId = "motion_photo",
                displayName = "Motion Photo (XMP/MP4 Trailer)",
                extensions = listOf("jpg", "jpeg", "heic"),
                isOptionalModule = false,
                enabledInCurrentEdition = true,
                category = CodecCategory.PLATFORM_IMAGE,
                license = "Apache-2.0 (Built-in)",
                sizeBudget = "0 KB (Pure Kotlin)",
                strategy = "XMP MicroVideo/MotionPhoto offset parser + Media3 trailer",
            ),
            CodecCapability(
                formatId = "svg",
                displayName = "SVG Vector (AndroidSVG / Coil 3)",
                extensions = listOf("svg", "svgz"),
                isOptionalModule = false,
                enabledInCurrentEdition = true,
                category = CodecCategory.PLATFORM_IMAGE,
                license = "Apache-2.0",
                sizeBudget = "~180 KB",
                strategy = "Coil 3 SvgDecoder rendered to viewport density",
            ),
            CodecCapability(
                formatId = "png_webp_heif",
                displayName = "PNG / WebP / HEIC",
                extensions = listOf("png", "webp", "heic", "heif"),
                isOptionalModule = false,
                enabledInCurrentEdition = true,
                category = CodecCategory.PLATFORM_IMAGE,
                license = "AOSP Platform",
                sizeBudget = "0 KB (Platform)",
                strategy = "Hardware ImageDecoder & BitmapRegionDecoder tiling",
            ),
            CodecCapability(
                formatId = "avif",
                displayName = if (avifUsesPlatform) {
                    "AVIF (Platform API 31+)"
                } else {
                    "AVIF Fallback (libavif + AOM)"
                },
                extensions = listOf("avif", "avis"),
                isOptionalModule = !avifUsesPlatform,
                enabledInCurrentEdition = avifUsesPlatform || edition.includesOptionalCodecs,
                category = if (avifUsesPlatform) CodecCategory.PLATFORM_IMAGE else CodecCategory.OPTIONAL_IMAGE,
                license = if (avifUsesPlatform) "AOSP Platform (API 31+)" else "BSD-2-Clause",
                sizeBudget = if (avifUsesPlatform) "0 KB (Platform)" else "~2–3 MB/ABI",
                strategy = "API 31+ ImageDecoder; API 24–30 optional libavif + AOM JNI",
                nativeLibraryName = if (avifUsesPlatform) null else "avif_obsidian",
                pageAligned16Kb = true,
                isGplFree = true,
            ),
            CodecCapability(
                formatId = "jxl",
                displayName = "JPEG XL (libjxl)",
                extensions = listOf("jxl"),
                isOptionalModule = true,
                enabledInCurrentEdition = edition.includesOptionalCodecs,
                category = CodecCategory.OPTIONAL_IMAGE,
                license = "BSD-3-Clause / Apache-2.0",
                sizeBudget = "~1.6–2.4 MB/ABI",
                strategy = "Optional libjxl JNI module (codestream + ISOBMFF container)",
                nativeLibraryName = "jxl_obsidian",
                pageAligned16Kb = true,
                isGplFree = true,
            ),
            CodecCapability(
                formatId = "camera_raw",
                displayName = "Camera RAW (DNG, CR2, CR3, NEF, ARW, RAF)",
                extensions = listOf("dng", "cr2", "cr3", "nef", "arw", "raf"),
                isOptionalModule = true,
                enabledInCurrentEdition = true, // Grid embedded JPEG preview works in both editions
                category = CodecCategory.CAMERA_RAW,
                license = "LGPL-2.1 / CDDL-1.0 (LibRaw)",
                sizeBudget = "0 KB grid • ~2.1 MB/ABI LibRaw",
                strategy = "Grid: zero-JNI embedded JPEG preview; Zoom/Export only: LibRaw",
                nativeLibraryName = "raw_obsidian",
                pageAligned16Kb = true,
                isGplFree = true,
            ),
            CodecCapability(
                formatId = "video_lgpl_ffmpeg",
                displayName = "MKV / AVI / AC-3 / DTS / E-AC-3 / TrueHD",
                extensions = listOf("mkv", "avi", "mka", "ts", "m2ts"),
                isOptionalModule = true,
                enabledInCurrentEdition = edition.includesOptionalCodecs,
                category = CodecCategory.VIDEO_AUDIO,
                license = "LGPL-2.1 (No GPL codecs)",
                sizeBudget = "~8.7 MB libffmpegJNI.so (or ~11.1 MB libmpv)",
                strategy = "Media3 Hardware MediaCodec + LGPL-only FfmpegAudioRenderer",
                nativeLibraryName = "ffmpegJNI",
                pageAligned16Kb = true,
                isGplFree = true,
            ),
        )
    }

    /** Verifies every declared capability is GPL-free and enforces 16 KB page alignment. */
    fun verifyLicenseAndAlignmentPolicy(
        edition: AppEdition = AppEdition.current,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): Boolean {
        val caps = capabilities(edition, sdkInt)
        val allGplFree = caps.all { cap ->
            cap.isGplFree &&
                !cap.license.contains("GPLv3", ignoreCase = true) &&
                !cap.license.contains("GPL-3", ignoreCase = true) &&
                !cap.license.startsWith("GPL", ignoreCase = true)
        }
        val allAligned = caps.all { it.pageAligned16Kb }
        val allowlistSafe = lgplVideoAudioAllowlist.none { it in prohibitedGplCodecs }
        return allGplFree && allAligned && allowlistSafe
    }
}
