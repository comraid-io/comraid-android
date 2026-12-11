import java.util.Properties

plugins {
  id("com.android.application")
  // Compose is used by this sample only. The SDK does not depend on it.
  id("org.jetbrains.kotlin.plugin.compose") version "2.2.10"
  id("com.google.gms.google-services") version "4.4.4" apply false
}

val exampleApplicationId = "io.comraid.example.android"

// Firebase config is optional: without it the app still builds and launches, but cannot get a
// push token. A google-services.json for another app is skipped, as the plugin would fail on it.
val googleServices = file("google-services.json")
if (googleServices.exists() && googleServices.readText().contains("\"$exampleApplicationId\"")) {
  apply(plugin = "com.google.gms.google-services")
} else {
  logger.lifecycle("example: no google-services.json for $exampleApplicationId, building without Firebase config")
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
    applicationId = exampleApplicationId
    minSdk = 23
    targetSdk = 36
    versionCode = 1
    versionName = "1.0"

    buildConfigField("String", "COMRAID_APP_ID", quoted("comraid.appId", ""))
    buildConfigField(
      "String",
      "COMRAID_API_BASE_URL",
      quoted("comraid.apiBaseUrl", "http://10.0.2.2:8080")
    )
  }

  buildFeatures {
    buildConfig = true
    compose = true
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

  // Pinned to releases that still build with compileSdk 36, so this app keeps catching SDK changes
  // that would force hosts onto newer build tools.
  val composeBom = platform("androidx.compose:compose-bom:2025.12.00")
  implementation(composeBom)
  implementation("androidx.activity:activity-compose:1.12.0")
  implementation("androidx.compose.material3:material3")
  implementation("androidx.compose.material:material-icons-core:1.7.8")
}
