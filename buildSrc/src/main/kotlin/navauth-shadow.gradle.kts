package buildsrc

import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar

plugins {
  id("com.gradleup.shadow")
}

val relocatePrefix = "pl.spcode.navauth.lib"

tasks.named<ShadowJar>("shadowJar") {
  duplicatesStrategy = DuplicatesStrategy.EXCLUDE
  // EXCLUDE would keep only the first jar's copy; Flyway finds its plugins only in the merged files
  filesMatching("META-INF/services/**") { duplicatesStrategy = DuplicatesStrategy.INCLUDE }
  mergeServiceFiles()

  fun relocatePrefixed(pkg: String) {
    relocate(pkg, "$relocatePrefix.$pkg")
  }

  relocate("com.google", "$relocatePrefix.com.google") {
    exclude("com/google/inject/**")
    exclude("com/google/gson/**")
  }

  exclude("com/google/inject/**")
  exclude("com/google/gson/**")

  exclude("org/slf4j/**")

  // also matches kotlinx (coroutines, datetime)
  relocatePrefixed("kotlin")
  relocatePrefixed("_COROUTINE")
  relocatePrefixed("org.bstats")
  relocatePrefixed("at.favre")
  relocatePrefixed("com.eternalcode")
  relocatePrefixed("com.fasterxml")
  relocatePrefixed("com.mysql")
  relocatePrefixed("com.zaxxer")
  relocatePrefixed("dev.rollczi")
  relocatePrefixed("eu.okaeri")
  relocatePrefixed("google.protobuf")
  // Redis client (Lettuce) and what it brings, except Netty (see below)
  relocatePrefixed("io.lettuce")
  relocatePrefixed("reactor")
  relocatePrefixed("org.reactivestreams")
  relocatePrefixed("org.jspecify")
  relocatePrefixed("redis.clients")
  relocatePrefixed("jakarta.inject")
  relocatePrefixed("javax.annotation")
  relocatePrefixed("org.aopalliance")
  relocatePrefixed("org.bouncycastle")
  relocatePrefixed("org.checkerframework")
  relocatePrefixed("org.flywaydb")
  // keep this name: H2 database files store class names from this package
  relocatePrefixed("org.h2")
  // and its messages, which it reads from data.zip by their relocated paths
  transform(RelocatedH2DataTransformer(relocatePrefix.replace('.', '/')))
  relocatePrefixed("org.intellij")
  relocatePrefixed("org.jetbrains")
  relocatePrefixed("org.postgresql")
  // not org.sqlite: its native code finds org/sqlite/core/NativeDB by name (NoClassDefFoundError)
  relocatePrefixed("org.yaml")
  // Jackson 3, pulled in by Flyway
  relocatePrefixed("tools.jackson")

  // Netty is Velocity's: offline encryption puts NavAuth's handler into the connection's pipeline,
  // so NavAuth's classes must name Velocity's Netty classes, and a relocation would rename every
  // reference in the jar. Lettuce runs on Velocity's Netty too (Velocity 4 ships Netty 4.2). Only
  // its DNS resolver, which Velocity does not ship and Lettuce loads in a static initializer, is
  // bundled, unrelocated (the proxy's copy would win if Velocity ever ships one).
  dependencies {
    exclude { it.moduleGroup == "io.netty" && it.moduleName !in bundledNettyModules }
  }

  doLast { checkNettyIsVelocitys(archiveFile.get().asFile) }
}

val bundledNettyModules = setOf("netty-resolver-dns", "netty-codec-dns")

/** Fails the build when the jar bundles or relocates Netty beyond the DNS resolver. */
fun checkNettyIsVelocitys(jar: java.io.File) {
  val bundled = listOf("io/netty/resolver/dns/", "io/netty/handler/codec/dns/")
  val relocated = "${relocatePrefix.replace('.', '/')}/io/netty".toByteArray(Charsets.ISO_8859_1)
  val problems = mutableListOf<String>()
  java.util.zip.ZipFile(jar).use { zip ->
    for (entry in zip.entries()) {
      val name = entry.name
      when {
        entry.isDirectory -> {}
        name.startsWith("io/netty/") && bundled.none { name.startsWith(it) } -> problems += name
        name.endsWith(".class") &&
          zip.getInputStream(entry).use { it.readBytes() }.contains(relocated) -> problems += name
      }
      if (problems.size >= 5) break
    }
  }
  if (problems.isNotEmpty()) {
    throw GradleException(
      "Netty must stay Velocity's (only its DNS resolver is bundled, never relocated): $problems"
    )
  }
}

fun ByteArray.contains(needle: ByteArray): Boolean {
  outer@ for (i in 0..size - needle.size) {
    for (j in needle.indices) if (this[i + j] != needle[j]) continue@outer
    return true
  }
  return false
}
