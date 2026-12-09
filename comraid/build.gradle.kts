plugins {
  id("com.android.library")
  id("maven-publish")
}

group = "io.comraid"
// Single source of truth for the SDK version: `comraidVersion` in gradle.properties.
// Feeds the Maven version, BuildConfig.SDK_VERSION (-> SdkVersion.VALUE) and the HTTP headers.
val sdkVersion: String = providers.gradleProperty("comraidVersion").get()
version = sdkVersion

android {
  namespace = "com.comraid.android"
  compileSdk = 36

  buildFeatures {
    buildConfig = true
  }

  defaultConfig {
    minSdk = 23
    buildConfigField("String", "SDK_VERSION", "\"$sdkVersion\"")
    consumerProguardFiles("consumer-rules.pro")
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }

  testOptions {
    unitTests.isIncludeAndroidResources = false
  }

  // JitPack builds the release variant; ship its sources and javadoc alongside the AAR.
  publishing {
    singleVariant("release") {
      withSourcesJar()
      withJavadocJar()
    }
  }
}

dependencies {
  implementation("androidx.core:core-ktx:1.18.0")
  // Stable EncryptedSharedPreferences (CE-03 storage choice). Avoid 1.1.0-alpha*.
  implementation("androidx.security:security-crypto:1.0.0")
  implementation("androidx.work:work-runtime-ktx:2.10.5")
  // Host apps supply Firebase Messaging at runtime; SDK compiles against it optionally.
  compileOnly("com.google.firebase:firebase-messaging:24.1.1")

  testImplementation("junit:junit:4.13.2")
  testImplementation("org.json:json:20250517")
  testImplementation("org.robolectric:robolectric:4.16")
}

publishing {
  publications {
    register<MavenPublication>("release") {
      // Coordinates: io.comraid:comraid:<comraidVersion> (groupId / artifactId / version).
      groupId = "io.comraid"
      artifactId = "comraid"
      version = project.version.toString()

      afterEvaluate { from(components["release"]) }

      pom {
        name.set("comraid")
        description.set(
          "ComRaid Android SDK for push Subscriptions, remote display, and delivery ACKs",
        )
        inceptionYear.set("2026")
        url.set("https://github.com/comraid-io/comraid-android")
        licenses {
          license {
            name.set("MIT License")
            url.set("https://opensource.org/licenses/MIT")
            distribution.set("repo")
          }
        }
        developers {
          developer {
            id.set("comraid")
            name.set("ComRaid")
            url.set("https://comraid.io")
          }
        }
        scm {
          url.set("https://github.com/comraid-io/comraid-android")
          connection.set("scm:git:git://github.com/comraid-io/comraid-android.git")
          developerConnection.set("scm:git:ssh://git@github.com/comraid-io/comraid-android.git")
        }
      }
    }
  }
  repositories {
    maven {
      name = "localTest"
      url = uri(layout.buildDirectory.dir("repo"))
    }
  }
}

/**
 * Publishes the release publication into build/repo and asserts the published layout
 * (AAR + sources + javadoc + POM metadata), which is what JitPack builds from a tag.
 */
tasks.register("validatePublication") {
  group = "publishing"
  description = "Dry-run: publish to build/repo and check required artifacts + POM fields"
  dependsOn("publishReleasePublicationToLocalTestRepository")
  doLast {
    val versionDir =
      layout.buildDirectory.dir("repo/io/comraid/comraid/$version").get().asFile
    require(versionDir.isDirectory) { "Missing published version dir: $versionDir" }

    val required =
      listOf(
        "comraid-$version.aar",
        "comraid-$version-sources.jar",
        "comraid-$version-javadoc.jar",
        "comraid-$version.pom",
      )
    required.forEach { name ->
      val file = File(versionDir, name)
      require(file.isFile && file.length() > 0) { "Missing or empty artifact: $file" }
    }

    val pom = File(versionDir, "comraid-$version.pom").readText()
    listOf(
      "<url>https://github.com/comraid-io/comraid-android</url>",
      "<name>MIT License</name>",
      "<connection>scm:git:git://github.com/comraid-io/comraid-android.git</connection>",
      "<id>comraid</id>",
      "<groupId>io.comraid</groupId>",
      "<artifactId>comraid</artifactId>",
    ).forEach { needle ->
      require(pom.contains(needle)) { "POM missing required metadata: $needle" }
    }

    logger.lifecycle("Publication validation OK: $versionDir")
  }
}

// ---- Public API lock -------------------------------------------------------------------------
// Kotlin binary-compatibility-validator (apiDump / apiCheck). Its Gradle plugin only auto-wires
// projects using the Kotlin Gradle plugin, and AGP 9 compiles Kotlin itself ("built-in Kotlin"),
// so the plugin's own tasks are wired by hand here from the release compile output.
// `./gradlew check` runs apiCheck and fails when a public signature changes without
// `./gradlew apiDump` (commit the updated comraid/api/comraid.api).
val apiDumpFile = layout.projectDirectory.file("api/comraid.api")
val apiBuild = tasks.register<kotlinx.validation.KotlinApiBuildTask>("apiBuild") {
  group = "verification"
  description = "Builds the public API dump of the release classes"
  val compile = tasks.named("compileReleaseKotlin")
  dependsOn(compile)
  inputClassesDirs.from(compile.map { it.outputs.files })
  outputApiFile.set(layout.buildDirectory.file("api/comraid.api"))
  ignoredPackages.add("com.comraid.android.internal")
  ignoredClasses.add("com.comraid.android.BuildConfig")
}
val apiCheck = tasks.register<kotlinx.validation.KotlinApiCompareTask>("apiCheck") {
  group = "verification"
  description = "Fails when the public API differs from api/comraid.api"
  dependsOn(apiBuild)
  projectApiFile.set(apiDumpFile)
  generatedApiFile.set(apiBuild.flatMap { it.outputApiFile })
}
tasks.register<Copy>("apiDump") {
  group = "other"
  description = "Updates api/comraid.api from the current public API"
  dependsOn(apiBuild)
  from(apiBuild.flatMap { it.outputApiFile })
  into(layout.projectDirectory.dir("api"))
}
tasks.named("check") { dependsOn(apiCheck) }
