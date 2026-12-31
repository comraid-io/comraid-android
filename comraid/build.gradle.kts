plugins {
  id("com.android.library")
  id("maven-publish")
}

group = "com.github.comraid-io"

val sdkVersion: String = providers.gradleProperty("comraidVersion").get()
version = sdkVersion

kotlin {
  // Nothing becomes public by accident: visibility and return types must be written out.
  explicitApi()
  // A new warning fails the build, so they cannot pile up again.
  compilerOptions.allWarningsAsErrors.set(true)
}

android {
  namespace = "com.comraid.android"
  compileSdk = 36

  lint {
    warningsAsErrors = true
    // Versions are held back so host apps on older build tools can use the SDK.
    disable += setOf("GradleDependency", "AndroidGradlePluginVersion")
  }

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
    // Local-notification sound tests resolve host res/raw files through getIdentifier.
    unitTests.isIncludeAndroidResources = true
  }

  publishing {
    singleVariant("release") {
      withSourcesJar()
      withJavadocJar()
    }
  }
}

dependencies {
  implementation("androidx.core:core-ktx:1.18.0")
  implementation("androidx.work:work-runtime-ktx:2.11.2")
  compileOnly("com.google.firebase:firebase-messaging:26.0.3")

  testImplementation("com.google.firebase:firebase-messaging:26.0.3")
  testImplementation("junit:junit:4.13.2")
  testImplementation("org.json:json:20260814")
  testImplementation("org.robolectric:robolectric:4.18.1")
}

publishing {
  publications {
    register<MavenPublication>("release") {
      groupId = "com.github.comraid-io"
      artifactId = "comraid-android"
      version = project.version.toString()

      afterEvaluate { from(components["release"]) }

      pom {
        name.set("comraid")
        description.set(
          "ComRaid Android SDK for push Subscriptions, remote display, and delivery ACKs"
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

tasks.register("validatePublication") {
  group = "publishing"
  description = "Dry-run: publish to build/repo and check required artifacts + POM fields"
  dependsOn("publishReleasePublicationToLocalTestRepository")
  doLast {
    val versionDir =
      layout.buildDirectory.dir("repo/com/github/comraid-io/comraid-android/$version").get().asFile
    require(versionDir.isDirectory) { "Missing published version dir: $versionDir" }

    val required =
      listOf(
        "comraid-android-$version.aar",
        "comraid-android-$version-sources.jar",
        "comraid-android-$version-javadoc.jar",
        "comraid-android-$version.pom"
      )
    required.forEach { name ->
      val file = File(versionDir, name)
      require(file.isFile && file.length() > 0) { "Missing or empty artifact: $file" }
    }

    val pom = File(versionDir, "comraid-android-$version.pom").readText()
    listOf(
      "<url>https://github.com/comraid-io/comraid-android</url>",
      "<name>MIT License</name>",
      "<connection>scm:git:git://github.com/comraid-io/comraid-android.git</connection>",
      "<id>comraid</id>",
      "<groupId>com.github.comraid-io</groupId>",
      "<artifactId>comraid-android</artifactId>"
    ).forEach { needle ->
      require(pom.contains(needle)) { "POM missing required metadata: $needle" }
    }

    logger.lifecycle("Publication validation OK: $versionDir")
  }
}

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
