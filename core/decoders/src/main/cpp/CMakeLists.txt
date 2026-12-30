cmake_minimum_required(VERSION 3.22.1)
project(obsidian_decoders LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# ==============================================================================
# Obsidian Lens — Pluggable Native Decoders (16 KB Page-Aligned, Zero GPL)
#
# Optional permissive / LGPL codec backends (compiled only when present):
#   -DOBSIDIAN_WITH_LIBAVIF=ON  -> libavif + AOM (BSD-2-Clause, ~2-3 MB/ABI, API < 31)
#   -DOBSIDIAN_WITH_LIBJXL=ON   -> libjxl (BSD-3-Clause / Apache-2.0)
#   -DOBSIDIAN_WITH_LIBRAW=ON   -> LibRaw (LGPL-2.1 / CDDL-1.0, Zoom & Export only)
#   -DOBSIDIAN_WITH_LGPL_FFMPEG=ON -> LGPL-only libffmpegJNI.so (MKV/AVI/AC-3/DTS/E-AC-3/TrueHD)
#
# GPL codecs (libx264, libx265, libfdk_aac, --enable-gpl) are strictly forbidden.
# ==============================================================================

option(OBSIDIAN_WITH_LIBAVIF "Link BSD-2-Clause libavif + AOM for API < 31" OFF)
option(OBSIDIAN_WITH_LIBJXL "Link BSD-3-Clause/Apache-2.0 libjxl" OFF)
option(OBSIDIAN_WITH_LIBRAW "Link LGPL-2.1/CDDL-1.0 LibRaw for zoom/export" OFF)
option(OBSIDIAN_WITH_LGPL_FFMPEG "Mark LGPL-only Media3 FFmpeg audio companion enabled" OFF)

# This checkout contains JNI stubs, not linked codec implementations.
if(OBSIDIAN_WITH_LIBAVIF OR OBSIDIAN_WITH_LIBJXL OR OBSIDIAN_WITH_LIBRAW OR OBSIDIAN_WITH_LGPL_FFMPEG)
    message(FATAL_ERROR "Optional native backends are not implemented in this checkout")
endif()

add_library(obsidian_decoders SHARED
    obsidian_decoders_jni.cpp
)

# Enforce Android 15+ 16 KB ELF LOAD segment alignment across all ABIs (arm64-v8a, x86_64)
target_link_options(obsidian_decoders PRIVATE
    "-Wl,-z,max-page-size=16384"
    "-Wl,-z,common-page-size=16384"
)

target_compile_definitions(obsidian_decoders PRIVATE
    OBSIDIAN_PAGE_ALIGNMENT_BYTES=16384
    OBSIDIAN_GPL_FORBIDDEN=1
    $<$<BOOL:${OBSIDIAN_WITH_LIBAVIF}>:OBSIDIAN_HAS_LIBAVIF=1>
    $<$<BOOL:${OBSIDIAN_WITH_LIBJXL}>:OBSIDIAN_HAS_LIBJXL=1>
    $<$<BOOL:${OBSIDIAN_WITH_LIBRAW}>:OBSIDIAN_HAS_LIBRAW=1>
    $<$<BOOL:${OBSIDIAN_WITH_LGPL_FFMPEG}>:OBSIDIAN_HAS_LGPL_FFMPEG=1>
)

find_library(log-lib log)

target_link_libraries(obsidian_decoders
    ${log-lib}
)
