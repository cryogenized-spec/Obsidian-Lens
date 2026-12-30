plugins {
  alias(libs.plugins.android.library)
  alias(libs.plugins.kotlin.compose)
}

android {
  namespace = "com.obsidianlens.feature.viewer"
  compileSdk { version = release(36) { minorApiLevel = 0 } }

  defaultConfig {
    minSdk = 24
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }

  buildFeatures {
    compose = true
  }

  testOptions {
    unitTests {
      isIncludeAndroidResources = true
    }
  }
}

dependencies {
  implementation(project(":core:ui-design"))
  implementation(project(":core:media-index"))
  implementation(project(":core:decoders"))
  implementation(project(":core:crypto-vault"))
  implementation(libs.androidx.activity.compose)
  implementation(libs.telephoto.zoomable.image.coil3)
  implementation(libs.androidx.media3.exoplayer)
  implementation(libs.androidx.media3.ui)

  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
}
