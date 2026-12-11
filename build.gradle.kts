buildscript {
  repositories {
    google()
    mavenCentral()
  }
  dependencies {
    classpath("com.android.tools.build:gradle:9.2.1")
  }
}

plugins {
  id("org.jetbrains.kotlinx.binary-compatibility-validator") version "0.18.2"
  id("com.diffplug.spotless") version "8.12.0"
}

// `./gradlew spotlessApply` formats; `spotlessCheck` fails on unformatted code. Rules live in .editorconfig.
spotless {
  kotlin {
    target("comraid/src/**/*.kt", "example/src/**/*.kt")
    // @Composable functions are named like types, by Compose convention.
    ktlint("1.8.0").editorConfigOverride(mapOf("ktlint_function_naming_ignore_when_annotated_with" to "Composable"))
  }
  kotlinGradle {
    target("*.gradle.kts", "comraid/*.gradle.kts", "example/*.gradle.kts")
    ktlint("1.8.0")
  }
}
