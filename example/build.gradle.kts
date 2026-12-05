import java.util.Properties

plugins {
  id("com.android.application")
  id("com.google.gms.google-services") version "4.4.4" apply false
}

// Firebase config is optional: without it the app still builds and launches, but cannot get a
// push token.
if (file("google-services.json").exists()) {
  apply(plugin = "com.google.gms.google-services")
} else {
  logger.lifecycle("example: no google-services.json, building without Firebase config")
}

val comraidProperties = Properties().apply {
  val local = file("comraid.properties")
  if (local.exists()) local.inputStream().use { load(it) }
}

fun quoted(key: String, default: String): String {
  val value = comraidProperties.getProperty(key)?.trim().orEmpty().ifEmpty { default }
  return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}

android {
  namespace = "io.comraid.example.android"
  compileSdk = 36

  defaultConfig {
    applicationId = "io.comraid.example.android"
    minSdk = 23
    targetSdk = 36
    versionCode = 1
    versionName = "1.0"

    buildConfigField("String", "COMRAID_APP_ID", quoted("comraid.appId", ""))
    buildConfigField(
      "String",
      "COMRAID_API_BASE_URL",
      quoted("comraid.apiBaseUrl", "http://10.0.2.2:8080"),
    )
  }

  buildFeatures {
    buildConfig = true
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
}

dependencies {
  implementation(project(":comraid"))
  // The SDK compiles against Firebase Messaging only; the host app supplies it.
  implementation("com.google.firebase:firebase-messaging:24.1.1")
}
