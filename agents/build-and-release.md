# Build and release

One Gradle build (Kotlin DSL, JDK 25 toolchain) produces the shaded plugin jar in two flavours
(standard and fat), the published API and the generated docs. Releases go from a version branch through a tag, a draft GitHub release and
Modrinth.

## Where it lives

| Path | What |
| --- | --- |
| `build.gradle.kts` | `allprojects { version = … }` (the single version), repositories, JDK 25 toolchain, spotless, `formatAll` |
| `gradle/libs.versions.toml` | every dependency and plugin version, pinned exactly |
| `buildSrc/src/main/kotlin/navauth-shadow.gradle.kts` | shading convention: relocations, excludes, service-file merging |
| `buildSrc/src/main/kotlin/buildsrc/RelocatedH2DataTransformer.kt` | writes H2's `data.zip` (error messages) at its relocated path |
| `buildSrc/src/main/kotlin/navauth-libraries.gradle.kts`, `buildSrc/.../buildsrc/libraries/` | the standard jar: `relocateLibraries`, `standardJar`, `verifyLibraryDownloads` ([standard-and-fat-jar.md](standard-and-fat-jar.md)) |
| `navauth-loader/` | the standard jar's bootstrap (plain Java) |
| `navauth-velocity/build.gradle.kts` | `shadowJar` → `target/navauth-velocity-<version>-fat.jar`, copy into `navauth-velocity/run/velocity/plugins` when that folder exists; Blossom template `src/main/kotlin-templates/.../BuildParameters.kt.peb` (version); kapt for `velocity-plugin.json` |
| `navauth-api/build.gradle.kts` | `maven-publish` to GitHub Packages |
| `navauth-velocity/docker-compose.yaml`, `navauth-velocity/run/` | local test network (Velocity, Paper, limbo, PostgreSQL); `run/` is git-ignored |
| `.github/workflows/` | CI and release workflows (below) |
| `CHANGELOG.md` | changelog, newest version first |

## Commands

| Command | Does |
| --- | --- |
| `./gradlew build` | compile and test everything |
| `./gradlew formatAll` | spotless: ktfmt (Google style) and google-java-format; run before every commit |
| `./gradlew :navauth-common:seedDatabase -PseedArgs="…"` | fills an empty test database with seeded accounts of 0.3.0 or 0.4.0 for a playtest ([persistence.md](persistence.md#testing)) |
| `./gradlew :navauth-common:test`, `:navauth-velocity:test` | tests (see [../TESTING.md](../TESTING.md)) |
| `./gradlew :navauth-velocity:shadowJar` | the fat plugin jar (`-fat.jar`, libraries inside) in `target/` |
| `./gradlew :navauth-velocity:standardJar` | also the standard jar in `target/` (part of `assemble` and `build`); fails when the two flavours would differ |
| `./gradlew :navauth-velocity:verifyLibraryDownloads` | downloads the standard jar's pinned libraries from Maven Central and compares their SHA-256 (needs internet) |
| `./gradlew :navauth-loader:test` | the standard jar's loader |
| `./gradlew :navauth-docs-gen:generate` | regenerate `docs/docs/generated/` |

## Shading

Velocity gives every plugin its own class loader but plugins can see each other's classes, so a
bundled library that is not relocated can clash with another plugin's copy.

- Every bundled library is relocated under `pl.spcode.navauth.lib`, except `org.sqlite` and Netty's
  DNS resolver (below). Velocity provides Gson, Guice
  and SLF4J: they are excluded, not bundled.
- **`org.sqlite` is not relocated:** its native library looks up `org/sqlite/core/NativeDB` by
  name; relocated, opening a database fails with `NoClassDefFoundError`. It runs fine next to
  another plugin with its own sqlite-jdbc.
- **Never change the relocated name of `org.h2`:** H2 database files store class names of that
  package; a different name cannot open existing `.mv.db` files.
- **H2's `org/h2/util/data.zip`** (error messages, web console files) is read by paths the
  relocation rewrites, but the entries inside the zip keep `org/h2/...`. `RelocatedH2DataTransformer`
  (buildSrc) writes the zip at its relocated path with relocated entries; without it every H2 error
  reads `(Message 23505 not found)`. Check with `unzip -l` on
  `pl/spcode/navauth/lib/org/h2/util/data.zip` inside the jar after a Shadow or H2 update.
- **kotlinx-coroutines** comes from `exposed-core` and is required (`DatabaseConfig` creates
  `Dispatchers.IO`); the `kotlin` relocation prefix also covers `kotlinx`, and `_COROUTINE` is
  relocated separately. Excluding it passes the tests (kotest brings coroutines) but the jar fails
  on the proxy.
- **Jackson 3** (`tools.jackson`, from Flyway) and `com.fasterxml` annotations are kept and
  relocated.
- **Lettuce** (Redis client) brings Reactor, Reactive Streams, JSpecify and `redis.clients`
  (authx): `io.lettuce`, `reactor`, `org.reactivestreams`, `org.jspecify` and `redis.clients` are
  relocated. Lettuce's service files for optional integrations (`javax.enterprise`,
  `io.micrometer`) stay as they are and are never loaded.
- **Netty is Velocity's, never relocated:** offline encryption puts NavAuth's handler into the
  connection's pipeline, so NavAuth's classes must name Velocity's Netty classes, and a relocation
  of `io.netty` renames that reference in every class of the jar (the handler would then be a
  class of a private Netty copy). Lettuce therefore runs on Velocity's Netty (Velocity 4 ships
  Netty 4.2, Lettuce 7 needs 4.2). The shadow dependency filter leaves out every `io.netty` module
  except `netty-resolver-dns` and `netty-codec-dns`: Velocity does not ship the DNS resolver and
  Lettuce creates one in a static initializer (`DefaultClientResources`), so without them every
  Redis start fails with `NoClassDefFoundError`. They are bundled unrelocated; if Velocity ever
  ships them, its copies win (parent first). `shadowJar` fails when the jar has other `io.netty`
  classes or a class names a relocated Netty. After a Lettuce update, check that it still needs
  only these modules (`unzip -l` the jar for `io/netty`, start it with Redis enabled).
- **`META-INF/services` files must be merged** (`DuplicatesStrategy.INCLUDE` for them, relocation
  rewrites their names and contents). With only one jar's copy Flyway finds no database plugin and
  every driver fails at startup. Check with `unzip -p target/<jar> META-INF/services/<name>` after
  changing dependencies.
- The fat jar downloads nothing at runtime; everything ships in it. The standard jar downloads the
  libraries Maven Central serves and relocates them at runtime with the same rules
  ([standard-and-fat-jar.md](standard-and-fat-jar.md)); a shading change that its relocator cannot repeat fails the build.
- **After every Velocity update** run the offline encryption tests against the new proxy jar:
  `./gradlew :navauth-velocity:test --tests 'unit.offlineencryption.*' -PvelocityJar=<velocity.jar>`
  (the property is passed to the tests as `navauth.velocityJar`; without it `VelocityJarExchangeTests`
  is skipped). The jar goes first on the test class path, so its API classes win over the older
  `velocity-api` NavAuth compiles against, as on a real proxy; `log4j2-test.xml` keeps Velocity's
  log4j on the console. It checks every Velocity internal NavAuth uses ([offline-encryption.md](offline-encryption.md)).
- Unit tests run on unshaded classes. After any change to dependencies, shading or startup order,
  start the shaded jar on a real Velocity with every driver (fresh, shared schema, upgrade from the
  previous release), and the standard jar at least on H2 (first start with downloads, restart).

## Dependencies

- Versions are pinned exactly in `gradle/libs.versions.toml`; take the newest stable release that is
  at least two weeks old. An older one kept for a reason has the reason in a comment.
- A new dependency is the owner's decision.
- **Formatter versions are pinned** in the root `build.gradle.kts` (`ktfmt("…")`,
  `googleJavaFormat("…")`): a Spotless update alone must not restyle the code base. After a
  Spotless update `./gradlew formatAll` changes no file; a formatter update is a change of its own
  that reformats everything in one commit.
- **PacketEvents stays at its oldest supported release** (2.14.0) in the catalog: NavAuth compiles
  against it, and `PacketEventsCompatibilityTests` needs a release that does not know 26.4.
- **Netty** (`netty-transport`) is `compileOnly` and `testImplementation` in `navauth-velocity`:
  offline encryption works on the connection's pipeline. The catalog pins a 4.2 release
  (4.2.22.Final); each Velocity bundles its own 4.2 release: NavAuth uses only long-stable Netty
  API, so a release apart does not matter. Velocity provides it at runtime; never bundle or relocate
  it (NavAuth's handler must be Velocity's Netty classes). Lettuce pulls Netty in at runtime too;
  only its DNS resolver ships ([shading](#shading)).
- `buildSrc` reads the root version catalog (`buildSrc/settings.gradle.kts`) and applies Shadow
  through the library `shadow-gradle-plugin`, which shares `shadow` with the `[plugins]` entry.
  A Shadow update changes the shaded jar: compare its file list and service files with the
  previous jar and start it on a real Velocity. Shadow and the `asm` version move together
  ([standard-and-fat-jar.md](standard-and-fat-jar.md#traps)).
- Gradle dependency verification (`verification-metadata.xml`) is not enabled; the standard jar pins
  the SHA-256 of the files Gradle resolved.

## Versioning and changelog

- One version for all modules in the root `build.gradle.kts` (`X.Y.Z-SNAPSHOT` during development
  and in release jar names). The release workflow builds the tag as it is: the jars carry whatever
  version the build has (owner's decision); the AjQueue integration keeps its own version. Patch = fix, minor = new capability or a schema/config change with an
  automatic migration, major = breaking change. `navauth-api` follows SemVer on its own contract.
- Every change adds to `CHANGELOG.md` in the same commit, sections *Changes*, *Fixes*, *Config*
  (diff of keys), *Permissions*, *API*, *Database* (migrations, rollback possible or not),
  *Upgrade notes* (what an admin must know or do), *New contributors*. Security fixes are described
  without details: [security.md](security.md). A feature still in progress gets its entry when it
  is retired ([AGENTS.md → Planning](../AGENTS.md#planning)).
- `CHANGELOG.md` uses CRLF line endings.
- **Changes are grouped by feature:** everything about one feature (for example 2FA: the setup,
  the QR code, its requirements) goes under one bold heading (`**2FA**`) with its own `diff` block,
  not spread over separate bullets among unrelated changes.
- **The *Config* section lists key names only:** `+ key` for a new key, `- key` for a removed one,
  without defaults, descriptions or reasons. What a key does belongs in the key's comment and in
  `docs/docs/`; what an admin must do about it belongs in *Upgrade notes*.

## Branches and release flow

- Each release is developed on a branch named after the version (`0.4.0`) and merged to `main` by
  the owner. Agents never commit to `main`, never merge, never force-push, never push without being
  asked, and commit only when asked.
- Release: push tag `v<version>` → `release.yml` builds the jars into the one **draft** release
  of the tag → the owner publishes it → `modrinth.yml` uploads the standard jar (primary file) and the fat jar with the version's
  `CHANGELOG.md` section (game versions 1.13.1 and newer, a pre-release becomes a Modrinth beta;
  needs the `MODRINTH_PROJECT_ID` variable and the `MODRINTH_TOKEN` secret; a version Modrinth
  already has is skipped).
- Pushing a security fix makes it public: push and release together.

## CI workflows

| Workflow | Trigger | Does |
| --- | --- | --- |
| `build.yml` | push to `main`, pull requests | `./gradlew build` (all five backends; Docker is available), dependency submission |
| `publish.yml` | push to `main`, release published, manual | build and publish `navauth-api` to GitHub Packages |
| `release.yml` | tag `v*`, manual (input `tag`) | release jars and checksums into the tag's draft release ([below](#release-workflow)) |
| `modrinth.yml` | release published, manual | upload to Modrinth |
| `deploy-docs.yml` | push to `main` touching `docs/`, release published, manual | generated docs + javadoc + VitePress → GitHub Pages |

Every action is pinned to a commit SHA with its version in a comment (newest stable release at
least two weeks old). `gradle/actions` uses `cache-provider: basic` (MIT); the default provider
needs accepting Gradle's terms of use (owner's decision).

## Release workflow

`release.yml`, for a tag `v<version>` (push, or started by hand with the tag):

1. Refuses a tag whose release is already **published** (a published release is never changed).
2. Checks out the tag and runs `./gradlew shadowJar standardJar`: the jars carry the version of the
   build, `-SNAPSHOT` included; the tag is not compared with it. **No tests:** `build.yml` tests
   every push and pull request (owner's decision). Then `verifyLibraryDownloads`: a standard jar whose
   pinned libraries Maven Central does not serve byte for byte never reaches a release.
3. Requires exactly one standard `navauth-velocity-*.jar` (any name but `*-fat.jar`), one
   `navauth-velocity-*-fat.jar` and one `navauth-ajqueue-integration-*.jar`, nothing else
   (`modrinth.yml` downloads `navauth-velocity-*.jar` and needs exactly one of each flavour; the
   standard jar is Modrinth's primary file),
   writes `SHA256SUMS.txt`.
4. Notes: the `## <version>` section of `CHANGELOG.md` (CRLF stripped, same `awk` as
   `modrinth.yml`); a missing section gives an empty text and a warning, not a failure.
5. Looks the tag up among **all** releases, drafts included (`gh api …/releases --paginate`:
   drafts are not found by tag, and a draft created in the UI before the tag existed has no tag
   binding): none → `gh release create --draft --verify-tag` titled `NavAuth <version>`; one
   draft → `gh release upload --clobber`, assets this run did not produce are deleted, title and
   text filled only when empty; more than one draft → fails and lists them.
6. Job summary: version, commit, draft URL, checksums.

Re-running the workflow for a tag replaces the draft's assets. Only `gh` and the pinned actions
are used (no third-party release action).

## Related

[architecture.md](architecture.md) · [persistence.md](persistence.md) · [security.md](security.md) ·
[docs-site.md](docs-site.md)
