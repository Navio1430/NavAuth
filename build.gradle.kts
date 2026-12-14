
plugins {
  id("java")
  kotlin("jvm") version "2.5.0"
  alias(libs.plugins.spotless)
}

repositories {
  mavenCentral()
}

allprojects {
  group = "pl.spcode.navauth"
  version = "0.5.0-SNAPSHOT"
}

tasks.register("formatAll") {
  group = "formatting"
  description = "Runs format task on all subprojects"

  dependsOn(subprojects.mapNotNull { it.tasks.findByName("formatAll") })
}

subprojects {
  repositories {
    mavenCentral()
    maven {
      name = "papermc"
      url = uri("https://repo.papermc.io/repository/maven-public/")
    }
    maven("https://storehouse.okaeri.eu/repository/maven-public/")
    maven("https://repo.eternalcode.pl/releases")
  }

  apply {
    plugin("java")
    plugin("kotlin")
    plugin("com.diffplug.spotless")
  }

  dependencies {
    testImplementation(kotlin("test"))
  }

  kotlin {
    jvmToolchain(25)
  }

  java {
    toolchain {
      languageVersion = JavaLanguageVersion.of(25)
      targetCompatibility = JavaVersion.VERSION_25
      sourceCompatibility = JavaVersion.VERSION_25
    }
  }

  tasks.test {
    useJUnitPlatform()
  }

  tasks.register("formatAll") {
    group = "formatting"

    description = "Runs spotless tasks"

    dependsOn("spotlessJavaApply")
    dependsOn("spotlessKotlinApply")
    dependsOn("spotlessCheck")
  }

  spotless {
    java {
      // formatter versions are pinned: a Spotless update must not restyle the code base
      googleJavaFormat("1.30.0").reorderImports(false)
    }
    kotlin {
      ktfmt("0.63").googleStyle()
    }
  }

}
