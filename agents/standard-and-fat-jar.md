# Standard and fat jar, runtime libraries

Every build makes two NavAuth jars from the same classes: the **fat** jar
(`target/navauth-velocity-<version>-fat.jar`, every library inside, built by `shadowJar`) and the
**standard** jar (`target/navauth-velocity-<version>.jar`, about 2 MB, built by `standardJar` from
the fat one). The standard jar is the default download (Modrinth's primary file). The standard jar downloads the libraries
that Maven Central serves into `plugins/navauth/libraries/`, checks each against a SHA-256 pinned
at build time, relocates them at runtime exactly as the fat jar's build does and adds them to
NavAuth's class loader. Everything NavAuth can load resolves to the same bytes in both flavours.

## Where it lives

| Path | What |
| --- | --- |
| `navauth-loader/` | plain Java, the standard jar's bootstrap; not shaded, not relocated, not in the fat jar |
| `navauth-loader/.../loader/NavAuthLoader.java` | the standard jar's main class (`velocity-plugin.json` of the standard jar names it) |
| `navauth-loader/.../loader/library/LibraryLoader.java` | verify, download, relocate, report unused files |
| `navauth-loader/.../loader/library/LibraryManifest.java` | reads `META-INF/navauth/libraries.json` (format 1) |
| `navauth-loader/.../loader/library/LoaderSettings.java`, `Repository.java` | `plugins/navauth/libraries.properties`, repository addresses |
| `navauth-loader/.../loader/relocation/` | `JarRelocator`: port of Shadow's relocation (runs only in an isolated class loader with ASM) |
| `buildSrc/src/main/kotlin/navauth-libraries.gradle.kts` | plugin applied by `navauth-velocity`: tasks `relocateLibraries`, `standardJar` (part of `assemble`), `verifyLibraryDownloads` |
| `buildSrc/src/main/kotlin/buildsrc/libraries/` | the task classes, `ShadingRules` (reads `shadowJar`), `ResolvedLibrary` |

`navauth-loader/...` = `navauth-loader/src/main/java/pl/spcode/navauth/`.

## Build

1. `relocateLibraries` takes every module artifact of `runtimeClasspath` in `shadowJar`'s order,
   the fat jar's relocation rules, excludes and transformers (`ShadingRules`), and relocates each
   library with the loader's own `JarRelocator` and the pinned ASM (configurations `libraryLoader`
   and `libraryRelocator`), as the standard jar will at runtime. It writes
   `navauth-velocity/build/libraries/libraries.json`: per library its repository path, size,
   SHA-256, the relocated file's name and a **content digest** of the relocated jar; the ASM jars
   (`relocator`); the rules; the fat jar's main class.
2. A library is **downloaded** when Gradle resolved it from Maven Central and it is not a
   `-SNAPSHOT`; any other library stays **inside the standard jar** (`bundled` in the json; today
   LiteCommands, okaeri-configs and Multification, which Maven Central does not have). A library
   whose classes are all excluded (Gson, Guice, SLF4J) is neither.
3. `standardJar` = the fat jar's entries minus those the first downloaded library (class path order)
   provides with the same bytes, plus the loader's classes, the json and a `velocity-plugin.json`
   whose `main` is `NavAuthLoader`. It **fails the build** when a downloaded library's class
   differs from the fat jar's, or a library adds an entry or a service provider the fat jar does
   not have. So a dependency change cannot make the flavours drift apart.
4. `verifyLibraryDownloads` (release workflow) downloads every pinned file from Maven Central and
   compares size and SHA-256.

A new dependency needs nothing here: it lands in the json or inside the standard jar by itself.

## Runtime (standard jar)

`NavAuthLoader`'s constructor (Velocity's plugin loading, before `ProxyInitializeEvent`):

1. reads the json and `libraries.properties` (created on first start; system properties
   `navauth.libraries.repositories` / `navauth.libraries.download` override it);
2. `LibraryLoader`, up to 4 threads: deletes `*.navauth-tmp` leftovers; checks every library file
   (size, SHA-256) and every relocated copy (content digest) **on every start**; downloads what is
   missing or wrong from the repositories in order into a temp file, checks size and SHA-256 while
   reading, moves it in atomically, tries the next repository on any mismatch; relocates what is
   missing or wrong in `relocated/` and compares the result with the pinned digest; logs the
   count and size of files no NavAuth library list of this version uses (never deletes them);
3. adds the relocated jars to NavAuth's own plugin class loader;
4. creates `NavAuthVelocity` through the plugin's injector and forwards `ProxyInitializeEvent` and
   `ProxyShutdownEvent` to its `@Subscribe` methods.

Any failure: NavAuth stays disabled, the proxy keeps running, and at `ProxyInitializeEvent`
`LoginRefusal` denies every `PreLoginEvent` and `LoginEvent` (lowest priority, after every other
plugin) and disconnects at `PostLoginEvent`. If even that registration fails, the proxy shuts down.

## Rules

- The SHA-256 values in the jar are the only trust anchor: never read `.sha1`/`.md5` files, never
  add a "skip verification" switch, verify on every start, never use a file before it matched.
- Repositories: `https://` only, no user info, query or fragment; a logged address is masked
  (`Repository.mask`). No repository credentials are supported.
- The relocated copies must be byte-identical to the build's: `JarRelocator` writes entries in
  input order, a fixed time, a fixed manifest; the digest covers names and uncompressed contents.
- The loader is Java without Kotlin (Kotlin is a downloaded library) and uses only what Velocity
  provides (Guice, Gson, SLF4J, Adventure). ASM never enters NavAuth's class loader.
- `libraries.properties` is not YAML: SnakeYAML is one of the downloaded libraries.

## Traps

- **The plugin instance is the loader in the standard jar.** Velocity knows `NavAuthLoader` as
  NavAuth's plugin. Register listeners, tasks and bStats with `VelocityPluginProvider
  .provideInstance()` (`NavAuthVelocity.pluginInstance`), never with `this`: Velocity refuses an
  object it does not know as a plugin. Other plugins must use `navauth-api`, not cast the instance.
- **Only `ProxyInitializeEvent` and `ProxyShutdownEvent` reach `NavAuthVelocity`'s own
  `@Subscribe` methods.** Any other event goes into a listener class registered in
  `registerListeners`.
- **`PluginClasspath` calls Velocity's package-private `PluginClassLoader.addPath` by
  reflection:** `PluginManager.addToClasspath` needs the instance Velocity registers only after
  the constructor, and plugins depending on NavAuth (the AjQueue integration uses NavAuth's
  relocated Kotlin) are created right after it. A Velocity without that method makes the standard jar
  fail closed with "use the fat NavAuth jar".
- **Shadow and ASM move together.** `JarRelocator` ports Shadow 9.6.1's `SimpleRelocator`,
  `RelocatorRemapper` and `ServiceFileTransformer`; `asm` in `libs.versions.toml` is the ASM
  Shadow uses. After a Shadow update `standardJar` fails if the output changed: update `asm` or the
  port. `ShadingRules` fails the build for shadow features the port does not do (another
  transformer or relocator type, `rawString`, `skipStringConstants`, `minimize()`, automatic
  relocation, task `include`).
- **The repository of a library comes from Gradle's internal
  `ResolvedComponentResultInternal.repositoryName`** (no public API). A Gradle update without it
  fails `relocateLibraries`. A library Gradle took from another repository (even a Maven Central
  proxy) is bundled, never downloaded.
- **H2's `data.zip`** (its messages) is rewritten by `RelocatedH2DataTransformer` in the fat
  jar only; the runtime relocation writes the zip as H2 ships it. `standardJar` therefore keeps the
  fat jar's copy (about 240 KB), which comes first on the class path. A transformer `ShadingRules`
  accepts must only write resources, never classes.
- Netty's DNS resolver (`netty-resolver-dns`, `netty-codec-dns`) is downloaded like any library and
  stays unrelocated; the rest of Netty is Velocity's
  ([build-and-release.md](build-and-release.md#shading)).
- `org.sqlite` stays unrelocated in both flavours (see [build-and-release.md](build-and-release.md#shading));
  its native library is extracted as in the fat jar.

## Related

[build-and-release.md](build-and-release.md) · [architecture.md](architecture.md) ·
[security.md](security.md) · user docs: `docs/docs/general/standard-and-fat-jar.md`
