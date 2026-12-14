plugins {
  alias(libs.plugins.blossom)
  id("buildsrc.navauth-shadow")
  // the standard jar (target/navauth-velocity-<version>.jar, downloads its libraries) next to the
  // fat one (target/navauth-velocity-<version>-fat.jar, libraries inside)
  id("buildsrc.navauth-libraries")
  kotlin("kapt")
}

val projectName = "navauth"

tasks.shadowJar {
  destinationDirectory.set(file("../target"))

  archiveBaseName.set("${projectName}-velocity")
  // the jar with every library inside; the standard jar (standardJar) has no suffix
  archiveClassifier = "fat"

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
}

dependencies {
  implementation(project(":navauth-common"))

  implementation(libs.litecommands.velocity)

  compileOnly(libs.velocitypowered.velocity.api)
  kapt(libs.velocitypowered.velocity.api)

  // PacketEvents: optional plugin installed by the admin (dialogs); never bundled
  compileOnly(libs.packetevents.velocity)

  // Netty of Velocity itself: offline encryption works on the connection's pipeline; never bundled
  compileOnly(libs.netty.transport)

  // bstats
  implementation(libs.bstats.velocity)

  // Tribufu-Rcon used in itzg containers
  compileOnly(libs.tribufu.velocity.rcon)

  // tests
  testImplementation(libs.velocitypowered.velocity.api)
  testImplementation(libs.packetevents.velocity)
  testImplementation(libs.netty.transport)
  testImplementation(libs.kotest.runner.junit5)
  testImplementation(libs.kotest.assertions.core)
  testImplementation(libs.mockk)
}

tasks.test {
  // optional: a Velocity proxy jar (-PvelocityJar=<path>) for the tests that check offline
  // encryption against Velocity's own classes; they are skipped without it. The jar comes first
  // on the classpath, so NavAuth runs on that build's API classes as on a real proxy (the
  // velocity-api it compiles against may be older than the jar)
  providers.gradleProperty("velocityJar").orNull?.let {
    systemProperty("navauth.velocityJar", it)
    classpath = files(it) + classpath
  }
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile> {
  compilerOptions {
    freeCompilerArgs.add("-java-parameters")
  }
}
