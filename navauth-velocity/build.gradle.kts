plugins {
  alias(libs.plugins.blossom)
  id("buildsrc.navauth-shadow")
  kotlin("kapt")
}

val projectName = "navauth"

tasks.shadowJar {
  destinationDirectory.set(file("../target"))

  archiveBaseName.set("${projectName}-velocity")
  archiveClassifier = null

  doLast {
    val pluginsDir = file("./run/velocity/plugins")
    if (pluginsDir.exists() && pluginsDir.isDirectory) {
      pluginsDir.listFiles { _, name -> name.startsWith("${projectName}-velocity") }?.forEach {
        it.delete()
      }

      val builtJar = archiveFile.get().asFile
      copy {
        from(builtJar)
        into(pluginsDir)
      }
    } else {
      logger.warn("run directory does not exist, skipping plugin copy to run directory")
    }
  }
}

sourceSets {
  main {
    blossom {
      kotlinSources {
        property("version", rootProject.version.toString())
      }
    }
  }
}

repositories {
  maven { url = uri("https://repo.panda-lang.org/releases") }
  maven { url = uri("https://mvn.tribufu.com/releases") }
  maven {
    url = uri("https://repo.codemc.io/repository/maven-releases/")
    content { includeGroup("com.github.retrooper") }
  }
  maven { url = uri("https://repo.opencollab.dev/main/") }
}

dependencies {
  implementation(project(":navauth-common"))

  implementation(libs.litecommands.velocity)

  compileOnly(libs.velocitypowered.velocity.api)
  kapt(libs.velocitypowered.velocity.api)

  // PacketEvents: optional plugin installed by the admin (dialogs); never bundled
  compileOnly(libs.packetevents.velocity)

  // bstats
  implementation(libs.bstats.velocity)

  // Tribufu-Rcon used in itzg containers
  compileOnly(libs.tribufu.velocity.rcon)

  // Bedrock players
  compileOnly(libs.floodgate.api)

  // tests
  testImplementation(libs.velocitypowered.velocity.api)
  testImplementation(libs.packetevents.velocity)
  testImplementation(libs.kotest.runner.junit5)
  testImplementation(libs.kotest.assertions.core)
  testImplementation(libs.mockk)
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile> {
  compilerOptions {
    freeCompilerArgs.add("-java-parameters")
  }
}
