plugins {
  alias(libs.plugins.android.library)
}

val obsidianEdition = (project.findProperty("obsidianEdition") as? String ?: "libre").lowercase()
val enableNativeJni = (project.findProperty("obsidianEnableNativeJni") as? String)?.toBoolean() == true
val androidSdkRootDir = System.getenv("ANDROID_SDK_ROOT")?.let(::file)
val hasNdkAndCmake = androidSdkRootDir != null &&
  androidSdkRootDir.resolve("ndk").listFiles()?.isNotEmpty() == true &&
  androidSdkRootDir.resolve("cmake").listFiles()?.isNotEmpty() == true

android {
  namespace = "com.obsidianlens.core.decoders"
  compileSdk { version = release(37) { minorApiLevel = 0 } }

  defaultConfig {
    minSdk = 24
    buildConfigField("String", "EDITION", "\"$obsidianEdition\"")
    buildConfigField("Boolean", "IS_LIBRE", "${obsidianEdition == "libre"}")
    buildConfigField("Boolean", "OPTIONAL_CODECS_ENABLED", "${obsidianEdition == "full"}")
    buildConfigField("int", "NATIVE_PAGE_ALIGNMENT_BYTES", "16384")

    if (enableNativeJni && hasNdkAndCmake) {
      externalNativeBuild {
        cmake {
          arguments(
            "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON",
            "-DOBSIDIAN_WITH_LIBAVIF=${if (obsidianEdition == "full") "ON" else "OFF"}",
            "-DOBSIDIAN_WITH_LIBJXL=${if (obsidianEdition == "full") "ON" else "OFF"}",
            "-DOBSIDIAN_WITH_LIBRAW=${if (obsidianEdition == "full") "ON" else "OFF"}",
            "-DOBSIDIAN_WITH_LGPL_FFMPEG=${if (obsidianEdition == "full") "ON" else "OFF"}",
          )
        }
      }
    }
  }

  if (enableNativeJni && hasNdkAndCmake) {
    externalNativeBuild {
      cmake {
        path = file("src/main/cpp/CMakeLists.txt")
      }
    }
  }

  packaging {
    jniLibs {
      // Required for Android 15+ 16 KB page-size alignment of uncompressed .so modules
      useLegacyPackaging = false
    }
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }

  buildFeatures {
    buildConfig = true
  }

  testOptions {
    unitTests {
      isIncludeAndroidResources = true
    }
  }
}

dependencies {
  api(libs.kotlinx.coroutines.core)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.exifinterface)
  implementation(libs.metadata.extractor)

  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
}
