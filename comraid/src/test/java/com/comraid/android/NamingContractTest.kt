package com.comraid.android

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contract: shipped Android SDK paths must not contain the misspelling
 * comraide / Comraide / com.comraide. Intentional mentions in this test file
 * are the negative assertions themselves.
 */
class NamingContractTest {
  @Test
  fun mavenAndNamespaceAreComraidOnly() {
    val buildScript = locate("comraid/build.gradle.kts", "build.gradle.kts")
    val text = buildScript.readText()
    assertTrue("project group must be com.github.comraid-io", text.contains("group = \"com.github.comraid-io\""))
    assertTrue("namespace must be com.comraid.android", text.contains("namespace = \"com.comraid.android\""))
    assertTrue(
      "Maven coordinates must stay com.github.comraid-io:comraid-android",
      text.contains("groupId = \"com.github.comraid-io\"") && text.contains("artifactId = \"comraid-android\"")
    )
    val props = locate("gradle.properties", "../gradle.properties").readText()
    val declared = Regex("(?m)^comraidVersion=(.+)$").find(props)?.groupValues?.get(1)?.trim()
    assertTrue("comraidVersion must be declared in gradle.properties", !declared.isNullOrBlank())
    assertTrue("publishable version must be non-SNAPSHOT", !declared!!.contains("SNAPSHOT"))
    assertTrue("build script must read the version from gradle.properties", text.contains("gradleProperty(\"comraidVersion\")"))
    assertFalse("legacy groupId com.comraide must be removed", text.contains("com.comraide"))
    assertFalse("legacy misspelling comraide must be removed", text.contains("comraide"))
  }

  @Test
  fun sourcesLiveUnderComComraidPackage() {
    val main = locate(
      "comraid/src/main/java/com/comraid/android/ComRaid.kt",
      "src/main/java/com/comraid/android/ComRaid.kt"
    )
    assertTrue(main.readText().contains("package com.comraid.android"))
    assertTrue(main.readText().contains("object ComRaid"))
  }

  @Test
  fun publicTypeAliasesFileIsRemoved() {
    val aliases = sequenceOf(
      File("comraid/src/main/java/com/comraid/android/Aliases.kt"),
      File("src/main/java/com/comraid/android/Aliases.kt")
    )
    assertFalse(
      "Aliases.kt must be deleted under the naming contract",
      aliases.any { it.isFile }
    )
  }

  @Test
  fun shippedMainSourcesContainNoComraideMisspelling() {
    val mainRoot = locateDir(
      "comraid/src/main",
      "src/main"
    )
    val buildScript = locate("comraid/build.gradle.kts", "build.gradle.kts")
    val offenders = mutableListOf<String>()
    sequenceOf(buildScript).plus(mainRoot.walkTopDown().filter { it.isFile }).forEach { file ->
      val text = file.readText()
      for (needle in listOf("comraide", "Comraide", "com.comraide")) {
        if (text.contains(needle)) {
          offenders += "${file.relativeTo(mainRoot.parentFile ?: mainRoot)}:$needle"
        }
      }
    }
    assertTrue(
      "shipped paths must not contain comraide misspellings: $offenders",
      offenders.isEmpty()
    )
  }

  private fun locate(vararg candidates: String): File = candidates.map(::File).firstOrNull { it.isFile }
    ?: error("could not locate ${candidates.joinToString()} from ${System.getProperty("user.dir")}")

  private fun locateDir(vararg candidates: String): File = candidates.map(::File).firstOrNull { it.isDirectory }
    ?: error("could not locate dir ${candidates.joinToString()} from ${System.getProperty("user.dir")}")
}
