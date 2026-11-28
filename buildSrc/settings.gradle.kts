// the root version catalog, so buildSrc uses the same plugin versions as the build
dependencyResolutionManagement {
  versionCatalogs { create("libs") { from(files("../gradle/libs.versions.toml")) } }
}
