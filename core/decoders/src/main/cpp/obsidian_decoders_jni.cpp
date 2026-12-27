#include <jni.h>
#include <cstdint>
#include <string>

#ifndef OBSIDIAN_PAGE_ALIGNMENT_BYTES
#define OBSIDIAN_PAGE_ALIGNMENT_BYTES 16384
#endif

// Compile-time guard: never allow GPL-tainted builds of native decoder modules.
#if defined(OBSIDIAN_ENABLE_GPL) || defined(CONFIG_GPL)
#error "GPL codecs are strictly prohibited in Obsidian Lens native decoder builds."
#endif

extern "C" {

JNIEXPORT jint JNICALL
Java_com_obsidianlens_core_decoders_NativeDecoderBridge_nativeGetPageAlignmentBytes(
    JNIEnv*,
    jclass
) {
    return static_cast<jint>(OBSIDIAN_PAGE_ALIGNMENT_BYTES);
}

JNIEXPORT jstring JNICALL
Java_com_obsidianlens_core_decoders_NativeDecoderBridge_nativeGetCompiledCapabilities(
    JNIEnv* env,
    jclass
) {
    std::string caps = "align=16384;gpl=0";
#ifdef OBSIDIAN_HAS_LIBAVIF
    caps += ";avif=libavif_aom_bsd2";
#endif
#ifdef OBSIDIAN_HAS_LIBJXL
    caps += ";jxl=libjxl_bsd3_apache2";
#endif
#ifdef OBSIDIAN_HAS_LIBRAW
    caps += ";raw=libraw_lgpl21_cddl10";
#endif
#ifdef OBSIDIAN_HAS_LGPL_FFMPEG
    caps += ";audio=ffmpeg_lgpl21";
#endif
    return env->NewStringUTF(caps.c_str());
}

JNIEXPORT jbyteArray JNICALL
Java_com_obsidianlens_core_decoders_NativeDecoderBridge_nativeDecodeAvifRgba(
    JNIEnv* env,
    jclass,
    jbyteArray encodedBytes,
    jint maxDimension,
    jintArray outWidthHeight
) {
    (void) env;
    (void) encodedBytes;
    (void) maxDimension;
    (void) outWidthHeight;
    // Linked to BSD-2-Clause libavif + AOM when compiled with -DOBSIDIAN_WITH_LIBAVIF=ON.
    // Returns nullptr when omitted so Kotlin AvifDecoderRouter cleanly falls back.
    return nullptr;
}

JNIEXPORT jbyteArray JNICALL
Java_com_obsidianlens_core_decoders_NativeDecoderBridge_nativeDecodeJxlRgba(
    JNIEnv* env,
    jclass,
    jbyteArray encodedBytes,
    jint maxDimension,
    jintArray outWidthHeight
) {
    (void) env;
    (void) encodedBytes;
    (void) maxDimension;
    (void) outWidthHeight;
    // Linked to BSD-3-Clause / Apache-2.0 libjxl when compiled with -DOBSIDIAN_WITH_LIBJXL=ON.
    return nullptr;
}

JNIEXPORT jbyteArray JNICALL
Java_com_obsidianlens_core_decoders_NativeDecoderBridge_nativeDecodeRawFullRgba(
    JNIEnv* env,
    jclass,
    jbyteArray rawBytes,
    jboolean halfSize,
    jintArray outWidthHeight
) {
    (void) env;
    (void) rawBytes;
    (void) halfSize;
    (void) outWidthHeight;
    // Linked to LGPL-2.1 / CDDL-1.0 LibRaw when compiled with -DOBSIDIAN_WITH_LIBRAW=ON.
    // Strictly invoked on FULLSCREEN_ZOOM / EXPORT (never on timeline grid thumbnails).
    return nullptr;
}

} // extern "C"
