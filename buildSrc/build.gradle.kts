plugins {
  `kotlin-dsl`
  `java-library`
}

repositories {
  gradlePluginPortal()
  mavenCentral()
}

dependencies {
  implementation(libs.shadow.gradle.plugin)
}
