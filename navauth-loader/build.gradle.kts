// The standard jar's library loader. Plain Java: it runs before any library (Kotlin included) is on
// the class path. It is not shaded and not relocated: the standard jar takes its classes as they are.

dependencies {
  // Guice, Gson, SLF4J and Adventure come with Velocity
  compileOnly(libs.velocitypowered.velocity.api)
  // the relocator classes run only in an isolated class loader next to the downloaded ASM jars
  compileOnly(libs.asm.commons)

  testImplementation(libs.velocitypowered.velocity.api)
  testImplementation(libs.asm.commons)
  testImplementation(libs.kotest.runner.junit5)
  testImplementation(libs.kotest.assertions.core)
  testImplementation(libs.mockk)
}
