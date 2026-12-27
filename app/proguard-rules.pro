# Obsidian Lens v1.0 — R8 Full Mode ProGuard / Keep Rules

-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Preserve JNI native entrypoints across pluggable decoder bridges (libavif, libjxl, LibRaw, FFmpeg)
-keepclasseswithmembernames,includedescriptorclasses class com.obsidianlens.core.decoders.** {
    native <methods>;
}
-keep class com.obsidianlens.core.decoders.AppEdition { *; }

# Keep WorkManager CoroutineWorker constructors instantiated by reflection
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class com.obsidianlens.feature.searchmap.LocalIntelligenceWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Keep Room Database & generated *_Impl classes under R8 Full Mode
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-dontwarn androidx.room.paging.**

# Keep Media3 ExoPlayer & optional LGPL FFmpeg Audio Renderer reflective lookup
-keep class androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer { *; }
-dontwarn androidx.media3.decoder.ffmpeg.**
-dontwarn androidx.media3.exoplayer.**

# Keep drewnoakes metadata-extractor directories & XMP core classes
-keep class com.drew.metadata.** { *; }
-dontwarn com.drew.**
-dontwarn com.adobe.internal.xmp.**
-dontwarn org.w3c.dom.**

# Keep AndroidX ExifInterface & Biometric & DataStore internals
-keep class androidx.exifinterface.media.ExifInterface { *; }
-keep class androidx.biometric.** { *; }
-dontwarn androidx.datastore.**

# Keep Coil 3 / Telephoto / Kotlin Coroutines runtime classes
-dontwarn coil3.**
-dontwarn me.saket.telephoto.**
-dontwarn kotlinx.coroutines.**
-dontwarn org.slf4j.**
