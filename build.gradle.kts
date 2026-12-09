buildscript {
  repositories {
    google()
    mavenCentral()
  }
  dependencies {
    classpath("com.android.tools.build:gradle:9.0.0")
  }
}

plugins {
  id("org.jetbrains.kotlinx.binary-compatibility-validator") version "0.18.1"
}
