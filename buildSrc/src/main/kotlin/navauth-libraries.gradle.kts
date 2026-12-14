package buildsrc

import buildsrc.libraries.StandardJarTask
import buildsrc.libraries.RelocateLibrariesTask
import buildsrc.libraries.ResolvedLibrary
import buildsrc.libraries.ShadingRules
import buildsrc.libraries.VerifyLibraryDownloadsTask
import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar

// The standard jar: the fat shadowJar without the libraries that Maven Central serves; the standard jar
// downloads, verifies and relocates them at runtime (navauth-loader). Everything here is derived
// from shadowJar and the runtime class path: a new dependency needs no change here.

plugins {
  id("com.gradleup.shadow")
}

val catalog = extensions.getByType<VersionCatalogsExtension>().named("libs")

fun Configuration.javaRuntimeJars() {
  isCanBeConsumed = false
  isCanBeResolved = true
  attributes {
    attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
    attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
    attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
    attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
  }
}

/** The loader's own jar (its classes go into the standard jar as they are). */
val libraryLoader =
  configurations.create("libraryLoader") {
    javaRuntimeJars()
    isTransitive = false
  }

/** ASM for the runtime relocation; pinned in libraries.json like the libraries. */
val libraryRelocator = configurations.create("libraryRelocator") { javaRuntimeJars() }

dependencies {
  libraryLoader(project(":navauth-loader"))
  libraryRelocator(catalog.findLibrary("asm-commons").get())
}

val shadowJar = tasks.named<ShadowJar>("shadowJar")
val runtimeClasspath = configurations.named("runtimeClasspath")

val relocateLibraries =
  tasks.register<RelocateLibrariesTask>("relocateLibraries") {
    group = "build"
    description = "Relocates the fat jar's libraries as the standard jar does and pins them."
    fatJar.set(shadowJar.flatMap { it.archiveFile })
    libraries.set(
      provider {
        ResolvedLibrary.of(
          project,
          runtimeClasspath.get(),
          shadowJar.get().includedDependencies.files.toList(),
        )
      }
    )
    relocatorLibraries.set(provider { ResolvedLibrary.of(project, libraryRelocator, null) })
    relocatorClasspath.from(libraryLoader, libraryRelocator)
    rulesJson.set(provider { ShadingRules.toJson(shadowJar.get()) })
    version.set(provider { project.version.toString() })
    outputDirectory.set(layout.buildDirectory.dir("libraries/relocated"))
    manifestFile.set(layout.buildDirectory.file("libraries/libraries.json"))
  }

val standardJar =
  tasks.register<StandardJarTask>("standardJar") {
    group = "build"
    description = "Builds the standard jar next to the fat jar."
    fatJar.set(shadowJar.flatMap { it.archiveFile })
    manifestFile.set(relocateLibraries.flatMap { it.manifestFile })
    relocatedDirectory.set(relocateLibraries.flatMap { it.outputDirectory })
    loaderJar.from(libraryLoader)
    loaderMainClass.set("pl.spcode.navauth.loader.NavAuthLoader")
    standardJar.set(
      shadowJar.flatMap { fat ->
        fat.destinationDirectory.zip(fat.archiveFileName) { directory, name ->
          // navauth-velocity-<version>-fat.jar -> navauth-velocity-<version>.jar
          check(name.endsWith("-fat.jar")) { "shadowJar must have the classifier fat: $name" }
          directory.file(name.removeSuffix("-fat.jar") + ".jar")
        }
      }
    )
  }

tasks.named("assemble") { dependsOn(standardJar) }

tasks.register<VerifyLibraryDownloadsTask>("verifyLibraryDownloads") {
  group = "verification"
  description = "Downloads the standard jar's libraries from Maven Central and checks their SHA-256."
  manifestFile.set(relocateLibraries.flatMap { it.manifestFile })
}
