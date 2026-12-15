pluginManagement {
  repositories {
    google()
    mavenCentral()
    gradlePluginPortal()
  }
}
dependencyResolutionManagement {
  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
  repositories {
    google()
    mavenCentral()
    if (providers.gradleProperty("boxForeverOnlineVoice").orNull == "true") {
      maven("https://jitpack.io") {
        content { includeModule("com.github.davidliu", "audioswitch") }
      }
    }
  }
}
rootProject.name = "hakuX"
include(":app")
