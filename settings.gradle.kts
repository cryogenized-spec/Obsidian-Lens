pluginManagement {
  repositories {
    google {
      content {
        includeGroupByRegex("com\\.android.*")
        includeGroupByRegex("com\\.google.*")
        includeGroupByRegex("androidx.*")
      }
    }
    mavenCentral()
    gradlePluginPortal()
  }
}

plugins { id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0" }

dependencyResolutionManagement {
  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
  repositories {
    google()
    mavenCentral()
  }
}

rootProject.name = "Obsidian Lens"

include(":app")
include(":core:ui-design")
include(":core:media-index")
include(":core:decoders")
include(":core:crypto-vault")
include(":feature:timeline")
include(":feature:viewer")
include(":feature:search-map")
include(":feature:editor")
