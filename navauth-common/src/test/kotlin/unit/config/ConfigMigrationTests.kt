/*
 * NavAuth
 * Copyright © 2025 Oliwier Fijas (Navio1430)
 *
 * NavAuth is free software; You can redistribute it and/or modify it under the terms of:
 * the GNU Affero General Public License version 3 as published by the Free Software Foundation.
 *
 * NavAuth is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with NavAuth. If not, see <https://www.gnu.org/licenses/>
 * and navigate to version 3 of the GNU Affero General Public License.
 *
 */
package unit.config

import com.google.inject.Guice
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileSystemException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.time.Duration
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import pl.spcode.navauth.common.config.GeneralConfig
import pl.spcode.navauth.common.config.MessagesConfig
import pl.spcode.navauth.common.config.MojangAPIConfig
import pl.spcode.navauth.common.config.PasswordsConfig
import pl.spcode.navauth.common.config.RedisConfig
import pl.spcode.navauth.common.config.TwoFactorAuthConfig
import pl.spcode.navauth.common.config.migration.AtomicConfigFileStore
import pl.spcode.navauth.common.config.migration.ConfigFileLinks
import pl.spcode.navauth.common.config.migration.ConfigFileStore
import pl.spcode.navauth.common.config.migration.ConfigMigration
import pl.spcode.navauth.common.config.migration.ConfigMigrationContext
import pl.spcode.navauth.common.config.migration.ConfigMigrationException
import pl.spcode.navauth.common.config.migration.ConfigMigrations
import pl.spcode.navauth.common.config.migration.ConfigMigrator
import pl.spcode.navauth.common.domain.mojang.MojangProfileApi
import pl.spcode.navauth.common.infra.database.DatabaseConfig
import pl.spcode.navauth.common.infra.database.DatabaseDriverType
import pl.spcode.navauth.common.infra.database.DatabaseManager
import pl.spcode.navauth.common.module.ConfigModules
import pl.spcode.navauth.common.module.DataPersistenceModule
import pl.spcode.navauth.common.module.PluginDirectoryModule
import pl.spcode.navauth.common.module.YamlConfigModule
import unit.config.ConfigTestFiles.data
import unit.config.ConfigTestFiles.fixture
import unit.config.ConfigTestFiles.newPluginFolder
import unit.config.ConfigTestFiles.pluginFolderWith
import unit.config.ConfigTestFiles.snapshot
import unit.config.ConfigTestFiles.start

/**
 * The config migrations themselves: crashes, files that already exist, broken files, versions. The
 * values of every release are checked in [ConfigUpgradeTests].
 */
class ConfigMigrationTests :
  FunSpec({
    fun migrator(folder: Path, store: ConfigFileStore = AtomicConfigFileStore()) =
      ConfigMigrator(folder, ConfigMigrations.ALL, store)

    fun write(folder: Path, name: String, text: String): Path = folder.also {
      Files.writeString(it.resolve(name), text.trimIndent() + "\n")
    }

    fun general(folder: Path, text: String): Path = write(folder, "general.yml", text)

    fun names(folder: Path): Set<String> = folder.listDirectoryEntries().map { it.name }.toSet()

    /** Every write, move and delete of the migration, in order. */
    class Operations(val crashAt: Int, val leaveHalfWrittenTemporary: Boolean) : ConfigFileStore {
      var count = 0
      private val atomic = AtomicConfigFileStore()

      private fun step(onCrash: () -> Unit = {}) {
        if (count++ == crashAt) {
          onCrash()
          throw IOException("simulated crash")
        }
      }

      override fun write(target: Path, content: ByteArray, permissionsOf: Path) {
        step {
          if (leaveHalfWrittenTemporary) {
            Files.write(
              target.resolveSibling("${target.fileName}.tmp"),
              content.copyOf(content.size / 2),
            )
          }
        }
        atomic.write(target, content, permissionsOf)
      }

      override fun move(source: Path, target: Path) {
        step()
        atomic.move(source, target)
      }

      override fun delete(file: Path) {
        step()
        atomic.delete(file)
      }
    }

    test("fresh install: config.yml and the other files with defaults, nothing migrated") {
      val folder = newPluginFolder()

      migrator(folder).migrate().version shouldBe null
      val injector = start(folder)

      names(folder) shouldBe ConfigTestFiles.allFiles
      injector.getInstance(GeneralConfig::class.java).configVersion shouldBe
        ConfigMigrations.LATEST_VERSION
      data(folder, "config.yml")["configVersion"] shouldBe ConfigMigrations.LATEST_VERSION
      Files.readAllLines(folder.resolve("config.yml")).first { !it.startsWith("#") } shouldBe
        "configVersion: 1"
      injector.getInstance(DatabaseConfig::class.java).driverType shouldBe
        DatabaseDriverType.H2_FILE
      injector.getInstance(MojangAPIConfig::class.java).apiOrder shouldBe MojangAPIConfig().apiOrder
      injector.getInstance(RedisConfig::class.java).enabled shouldBe false
      data(folder, "config.yml").keys shouldBe
        setOf(
          "configVersion",
          "databaseConfig",
          "initialServers",
          "limboServers",
          "maxLoginAttempts",
          "maxRegistrationDuration",
          "intervalBetweenRegisterMultification",
          "maxLoginDuration",
          "intervalBetweenLoginMultification",
          "premiumAuthMultificationDelay",
          "maxPreAuthHold",
          "usernamesConfig",
          "twoFactorAuthConfig",
          "passwordsConfig",
          "encryptionQueueConfig",
          "descriptiveInvalidSessionEnabled",
          "descriptiveInvalidSessionCacheTimeMs",
          "mojangAPIConfig",
          "redisConfig",
          "databaseCacheConfig",
          "offlineEncryptionConfig",
        )

      val afterFirstStart = snapshot(folder)
      start(folder)
      snapshot(folder) shouldBe afterFirstStart
    }

    test("steps are numbered 1, 2, 3, … and a fresh config.yml gets the latest version") {
      ConfigMigrations.ALL.map { it.version } shouldBe (1..ConfigMigrations.ALL.size).toList()
      ConfigMigrations.LATEST_VERSION shouldBe ConfigMigrations.ALL.size
      GeneralConfig().configVersion shouldBe ConfigMigrations.LATEST_VERSION

      val gap =
        object : ConfigMigration {
          override val version = 3
          override val description = "gap"

          override fun migrate(context: ConfigMigrationContext) {}
        }
      shouldThrow<IllegalArgumentException> {
        ConfigMigrator(newPluginFolder(), ConfigMigrations.ALL + gap, AtomicConfigFileStore())
      }
    }

    test("the rename writes config.yml first and moves general.yml aside last") {
      val folder = pluginFolderWith("general-0.4.0.yml")
      val counting = Operations(crashAt = -1, leaveHalfWrittenTemporary = false)

      val result = migrator(folder, counting).migrate()

      counting.count shouldBe 2
      result.version shouldBe 1
      result.backups shouldContainExactly listOf("general.yml.bak-before-v1")
      result.warnings.shouldBeEmpty()
      names(folder) shouldBe setOf("config.yml", "general.yml.bak-before-v1")
      // nothing but the version changes before the config is loaded
      data(folder, "config.yml") shouldBe
        data(fixture("general-0.4.0.yml")) + ("configVersion" to 1)
    }

    listOf(false, true).forEach { leaveTemporary ->
      test(
        "a crash at any step of the rename, half-written temporary file left: $leaveTemporary; " +
          "the next start ends like an uninterrupted one"
      ) {
        val fixtureName = "general-0.5.0-before-split-from-0.3.0.yml"
        val clean = pluginFolderWith(fixtureName)
        start(clean)
        val expected = snapshot(clean)

        for (crashAt in 0 until 2) {
          val folder = pluginFolderWith(fixtureName)
          shouldThrow<IOException> {
            migrator(folder, Operations(crashAt, leaveTemporary)).migrate()
          }
          // the old file is never gone before config.yml is complete
          Files.readAllBytes(folder.resolve("general.yml")) shouldBe fixture(fixtureName)

          val result = migrator(folder).migrate()
          start(folder)

          result.version shouldBe 1
          result.warnings.shouldBeEmpty()
          result.backups shouldContainExactly listOf("general.yml.bak-before-v1")
          snapshot(folder) shouldBe expected
        }
      }
    }

    test("config.yml with every setting of general.yml: general.yml is only moved aside") {
      val folder = pluginFolderWith("general-0.4.0.yml")
      start(folder)
      val config = Files.readAllBytes(folder.resolve("config.yml"))
      // an admin put the backup back unchanged
      Files.copy(folder.resolve("general.yml.bak-before-v1"), folder.resolve("general.yml"))

      val result = migrator(folder).migrate()

      result.backups shouldContainExactly listOf("general.yml.bak-before-v1")
      names(folder) shouldBe ConfigTestFiles.allFiles + "general.yml.bak-before-v1"
      Files.readAllBytes(folder.resolve("config.yml")) shouldBe config
      Files.readAllBytes(folder.resolve("general.yml.bak-before-v1")) shouldBe
        fixture("general-0.4.0.yml")
    }

    test("downgrade as the upgrade notes say, then upgrade again: same files, one backup") {
      val folder = pluginFolderWith("general-0.4.0.yml")
      start(folder)
      val afterUpgrade = snapshot(folder)
      // the backup renamed back to general.yml; the older NavAuth ignores config.yml
      Files.move(folder.resolve("general.yml.bak-before-v1"), folder.resolve("general.yml"))

      val result = migrator(folder).migrate()
      start(folder)

      result.backups shouldContainExactly listOf("general.yml.bak-before-v1")
      snapshot(folder) shouldBe afterUpgrade
    }

    test("config.yml and general.yml with different settings stop startup, nothing changes") {
      val folder = pluginFolderWith("general-0.4.0.yml")
      start(folder)
      // an older NavAuth ran meanwhile and changed a setting in general.yml
      Files.move(folder.resolve("general.yml.bak-before-v1"), folder.resolve("general.yml"))
      val general = folder.resolve("general.yml")
      Files.writeString(
        general,
        Files.readString(general).replace("maxLoginAttempts: 5", "maxLoginAttempts: 9"),
      )
      val before = snapshot(folder)

      val e = shouldThrow<ConfigMigrationException> { migrator(folder).migrate() }

      snapshot(folder) shouldBe before
      e.message shouldContain "config.yml and general.yml both exist with different settings"
      e.message shouldContain "configuration/config-files.html"
      e.message shouldNotContain "nav_user"

      // the way out the message names: config.yml moved away, general.yml's settings are used
      Files.move(folder.resolve("config.yml"), newPluginFolder().resolve("config.yml"))
      start(folder).getInstance(GeneralConfig::class.java).maxLoginAttempts shouldBe 9
    }

    test("a general.yml with defaults written by an older NavAuth next to config.yml stops") {
      val folder = pluginFolderWith("general-0.4.0.yml")
      start(folder)
      // an older NavAuth started without general.yml and wrote its defaults (an H2 database)
      general(folder, "databaseConfig:\n  driverType: H2_FILE\nmaxLoginAttempts: 3\n")
      val before = snapshot(folder)

      shouldThrow<ConfigMigrationException> { migrator(folder).migrate() }

      snapshot(folder) shouldBe before
    }

    test("a backup name taken by another file is never overwritten") {
      val folder = pluginFolderWith("general-0.4.0.yml")
      Files.writeString(folder.resolve("general.yml.bak-before-v1"), "someone else's file\n")

      val result = migrator(folder).migrate()

      result.backups shouldContainExactly listOf("general.yml.bak-before-v1-2")
      Files.readString(folder.resolve("general.yml.bak-before-v1")) shouldBe "someone else's file\n"
      Files.readAllBytes(folder.resolve("general.yml.bak-before-v1-2")) shouldBe
        fixture("general-0.4.0.yml")
      Files.exists(folder.resolve("general.yml")) shouldBe false
    }

    test("a backup with the same content is reused; general.yml is not kept twice") {
      val folder = pluginFolderWith("general-0.4.0.yml")
      Files.write(folder.resolve("general.yml.bak-before-v1"), fixture("general-0.4.0.yml"))

      val result = migrator(folder).migrate()

      result.backups shouldContainExactly listOf("general.yml.bak-before-v1")
      names(folder) shouldBe setOf("config.yml", "general.yml.bak-before-v1")
    }

    test("a general.yml of the split layout (configVersion 1 or more) stops startup") {
      listOf(1, 2).forEach { version ->
        val folder = general(newPluginFolder(), "configVersion: $version\nmaxLoginAttempts: 4\n")
        Files.writeString(folder.resolve("database.yml"), "driverType: MYSQL\n")
        val before = snapshot(folder)

        val e = shouldThrow<ConfigMigrationException> { migrator(folder).migrate() }

        snapshot(folder) shouldBe before
        e.message shouldContain "general.yml has configVersion $version and there is no config.yml"
        e.message shouldContain "general.yml.bak-before-v1"
      }
    }

    test("a general.yml that is not valid YAML stops startup; the message holds no values") {
      val folder =
        general(
          newPluginFolder(),
          """
          databaseConfig:
            password: 'secret-value
          maxLoginAttempts: 3
          """,
        )
      val before = snapshot(folder)

      val e = shouldThrow<ConfigMigrationException> { migrator(folder).migrate() }

      e.message shouldContain "general.yml"
      // the startup logs the whole exception chain
      e.stackTraceToString() shouldNotContain "secret-value"
      snapshot(folder) shouldBe before
    }

    test("a config.yml that is not valid YAML stops startup; general.yml is not touched") {
      listOf(false, true).forEach { withGeneral ->
        val folder = write(newPluginFolder(), "config.yml", "databaseConfig: [unclosed\n")
        if (withGeneral) Files.write(folder.resolve("general.yml"), fixture("general-0.4.0.yml"))
        val before = snapshot(folder)

        val e = shouldThrow<ConfigMigrationException> { migrator(folder).migrate() }

        e.message shouldContain "config.yml is not valid YAML"
        e.message shouldContain "line 2"
        snapshot(folder) shouldBe before
      }
    }

    test("a broken general.yml next to config.yml stops startup") {
      val folder = newPluginFolder()
      start(folder)
      general(folder, "maxLoginAttempts: [unclosed\n")
      val before = snapshot(folder)

      shouldThrow<ConfigMigrationException> { migrator(folder).migrate() }.message shouldContain
        "general.yml is not valid YAML"
      snapshot(folder) shouldBe before
    }

    test("a general.yml or config.yml that is a list stops startup") {
      listOf("general.yml", "config.yml").forEach { name ->
        val folder = write(newPluginFolder(), name, "- databaseConfig\n- maxLoginAttempts\n")

        shouldThrow<ConfigMigrationException> { migrator(folder).migrate() }.message shouldContain
          name

        names(folder) shouldBe setOf(name)
      }
    }

    test("a configVersion that is not a whole number stops startup") {
      listOf("general.yml", "config.yml").forEach { name ->
        listOf("configVersion: two\n", "configVersion: -1\n", "configVersion: [1]\n").forEach {
          val folder = write(newPluginFolder(), name, "maxLoginAttempts: 3\n$it")

          shouldThrow<ConfigMigrationException> { migrator(folder).migrate() }.message shouldContain
            "configVersion in $name"
        }
      }
    }

    test("a configVersion newer than this NavAuth: nothing is migrated, a warning") {
      val folder =
        write(
          newPluginFolder(),
          "config.yml",
          """
          configVersion: 99
          databaseConfig:
            driverType: MYSQL
          """,
        )
      Files.write(folder.resolve("general.yml"), fixture("general-0.4.0.yml"))
      val before = snapshot(folder)

      val result = migrator(folder).migrate()

      result.version shouldBe 99
      result.warnings shouldHaveSize 1
      result.warnings[0] shouldContain "config.yml has configVersion 99"
      snapshot(folder) shouldBe before
    }

    test("an empty general.yml (also ---, ~, comments) becomes config.yml with defaults") {
      listOf("", "---", "~", "# only a comment").forEach { text ->
        val folder = general(newPluginFolder(), text)

        val result = migrator(folder).migrate()
        start(folder)

        result.version shouldBe 1
        data(folder, "config.yml")["configVersion"] shouldBe 1
        data(folder, "config.yml")["maxLoginAttempts"] shouldBe 3
        names(folder) shouldBe ConfigTestFiles.allFiles + "general.yml.bak-before-v1"
      }
    }

    test("a partial general.yml: present sections are kept, missing ones get their defaults") {
      val folder =
        general(
          newPluginFolder(),
          """
          maxLoginAttempts: 7
          databaseConfig:
            driverType: POSTGRESQL
            port: 5433
          encryptionQueueConfig:
            encryptionQueueMaxThreads: 8
          twoFactorAuthConfig:
          """,
        )

      val injector = start(folder)

      injector.getInstance(GeneralConfig::class.java).maxLoginAttempts shouldBe 7
      injector.getInstance(DatabaseConfig::class.java).apply {
        driverType shouldBe DatabaseDriverType.POSTGRESQL
        port shouldBe 5433
        hostname shouldBe DatabaseConfig().hostname
      }
      injector.getInstance(GeneralConfig::class.java).encryptionQueueConfig.apply {
        encryptionQueueMaxThreads shouldBe 8
        encryptionQueueMinThreads shouldBe 2
      }
      injector.getInstance(PasswordsConfig::class.java).minLength shouldBe
        PasswordsConfig().minLength
      injector.getInstance(TwoFactorAuthConfig::class.java).issuer shouldBe
        TwoFactorAuthConfig().issuer
      data(folder, "config.yml")["twoFactorAuthConfig"].asMap()["issuer"] shouldBe
        TwoFactorAuthConfig().issuer
    }

    test("unknown keys, flow style, quotes, durations and block texts are kept") {
      val folder =
        general(
          newPluginFolder(),
          """
          twoFactorAuthConfig:
            issuer: "Server: \"Main\" #1"
            accountName: |
              %USERNAME%
            qrMap:
              errorCorrection: AUTO
          mojangAPIConfig: {apiOrder: [MOJANG], apiTimeout: 7s, failureCooldown: '0', profileCacheTTL: 1h30m}
          databaseConfig:
            password: 012345
            username: 'yes'
          laterKey: kept
          """,
        )

      val injector = start(folder)

      injector.getInstance(TwoFactorAuthConfig::class.java).apply {
        issuer shouldBe "Server: \"Main\" #1"
        accountName shouldBe "%USERNAME%\n"
      }
      data(folder, "config.yml")["twoFactorAuthConfig"].asMap()["qrMap"] shouldBe
        mapOf("errorCorrection" to "AUTO")
      data(folder, "config.yml")["laterKey"] shouldBe "kept"
      injector.getInstance(MojangAPIConfig::class.java).apply {
        apiOrder shouldBe listOf(MojangProfileApi.MOJANG)
        apiTimeout shouldBe Duration.ofSeconds(7)
        failureCooldown shouldBe Duration.ZERO
        profileCacheTTL shouldBe Duration.ofMinutes(90)
      }
      injector.getInstance(DatabaseConfig::class.java).apply {
        // YAML 1.1 reads an unquoted 012345 as an octal number, in 0.4.0 as well
        password shouldBe "5349"
        username shouldBe "yes"
      }
    }

    test("a config.yml without configVersion (a general.yml copied by hand) gets version 1") {
      val folder = newPluginFolder()
      Files.write(folder.resolve("config.yml"), fixture("general-0.4.0.yml"))

      val result = migrator(folder).migrate()
      val injector = start(folder)

      result.version shouldBe 1
      result.backups shouldContainExactly listOf("config.yml.bak-before-v1")
      Files.readAllBytes(folder.resolve("config.yml.bak-before-v1")) shouldBe
        fixture("general-0.4.0.yml")
      injector.getInstance(DatabaseConfig::class.java).port shouldBe 3307
      data(folder, "config.yml")["configVersion"] shouldBe 1
    }

    test("database settings of general.yml open the same database file") {
      val folder =
        general(
          newPluginFolder(),
          """
          databaseConfig:
            driverType: H2_FILE
            poolSize: 2
            database: network-accounts
          """,
        )
      val injector =
        Guice.createInjector(
          ConfigModules.create(folder) + PluginDirectoryModule(folder) + DataPersistenceModule()
        )

      val databaseManager = injector.getInstance(DatabaseManager::class.java)
      databaseManager.connectAndInit()
      databaseManager.closeConnections()

      Files.exists(folder.resolve("network-accounts.mv.db")) shouldBe true
      Files.exists(folder.resolve("default.mv.db")) shouldBe false
    }

    test("config.yml gets the permissions of general.yml; the backup keeps them").config(
      enabled = "posix" in FileSystems.getDefault().supportedFileAttributeViews()
    ) {
      val folder = pluginFolderWith("general-0.4.0.yml")
      val ownerOnly = PosixFilePermissions.fromString("rw-------")
      Files.setPosixFilePermissions(folder.resolve("general.yml"), ownerOnly)

      migrator(folder).migrate()

      listOf("config.yml", "general.yml.bak-before-v1").forEach {
        Files.getPosixFilePermissions(folder.resolve(it)) shouldBe ownerOnly
      }
    }

    val posix = "posix" in FileSystems.getDefault().supportedFileAttributeViews()
    val symbolicLinks =
      try {
        val folder = newPluginFolder()
        Files.createSymbolicLink(folder.resolve("link"), folder.resolve("target"))
        true
      } catch (e: Exception) {
        false // Windows without the privilege
      }

    /** A `general.yml` of 0.4.0 outside the plugin folder, as several proxies may share it. */
    fun sharedGeneral(): Path =
      newPluginFolder().resolve("shared-general.yml").also {
        Files.write(it, fixture("general-0.4.0.yml"))
      }

    test("a general.yml that is a symbolic link is not renamed; nothing changes").config(
      enabled = symbolicLinks
    ) {
      val shared = sharedGeneral()
      val folder = newPluginFolder()
      Files.createSymbolicLink(folder.resolve("general.yml"), shared)

      val e = shouldThrow<ConfigMigrationException> { migrator(folder).migrate() }

      e.message shouldContain "general.yml is a symbolic link"
      names(folder) shouldBe setOf("general.yml")
      Files.isSymbolicLink(folder.resolve("general.yml")) shouldBe true
      Files.readAllBytes(shared) shouldBe fixture("general-0.4.0.yml")
    }

    test("a general.yml that is a hard link is not renamed; nothing changes").config(
      enabled = posix
    ) {
      val shared = sharedGeneral()
      val folder = newPluginFolder()
      Files.createLink(folder.resolve("general.yml"), shared)

      val e = shouldThrow<ConfigMigrationException> { migrator(folder).migrate() }

      e.message shouldContain "general.yml is a hard link (one file with 2 names)"
      names(folder) shouldBe setOf("general.yml")
      Files.readAllBytes(shared) shouldBe fixture("general-0.4.0.yml")
    }

    test("a general.yml mounted on its own is not renamed; nothing changes") {
      val mounted = { file: Path ->
        if (file.name == "general.yml") ConfigFileLinks.reason(false, 1, mountPoint = true)
        else null
      }
      fun mountedMigrator(folder: Path) =
        ConfigMigrator(folder, ConfigMigrations.ALL, AtomicConfigFileStore(), mounted)

      val folder = pluginFolderWith("general-0.4.0.yml")
      val e = shouldThrow<ConfigMigrationException> { mountedMigrator(folder).migrate() }

      e.message shouldContain "general.yml is mounted on its own"
      e.message shouldContain "Share or mount config.yml instead"
      e.message shouldContain "configuration/config-files.html"
      names(folder) shouldBe setOf("general.yml")

      // next to a config.yml with the same settings it is not moved aside either
      val both = pluginFolderWith("general-0.4.0.yml")
      start(both)
      Files.copy(both.resolve("general.yml.bak-before-v1"), both.resolve("general.yml"))
      val before = snapshot(both)
      shouldThrow<ConfigMigrationException> { mountedMigrator(both).migrate() }
      snapshot(both) shouldBe before

      // the admin mounts config.yml instead: nothing has to be renamed
      Files.delete(both.resolve("general.yml"))
      mountedMigrator(both).migrate().version shouldBe 1
    }

    test("links and mount points are recognised") {
      ConfigFileLinks.reason(symbolicLink = false, links = 1, mountPoint = false) shouldBe null
      ConfigFileLinks.reason(symbolicLink = true, links = 1, mountPoint = false)!! shouldContain
        "symbolic link"
      ConfigFileLinks.reason(symbolicLink = false, links = 3, mountPoint = false)!! shouldContain
        "3 names"
      ConfigFileLinks.reason(symbolicLink = false, links = 1, mountPoint = true)!! shouldContain
        "mount point"
      ConfigFileLinks.mountPoints(
        listOf(
          "36 35 98:0 /mnt1 /mnt2 rw,noatime master:1 - ext3 /dev/root rw,errors=continue",
          "612 590 259:2 /srv/navauth/general.yml /server/plugins/navauth/general.yml rw - " +
            "ext4 /dev/nvme0n1p2 rw",
          "613 590 0:52 / /server/my\\040plugins rw - tmpfs tmpfs rw",
          "",
        )
      ) shouldBe setOf("/mnt2", "/server/plugins/navauth/general.yml", "/server/my plugins")
      ConfigFileLinks.sharedReason(pluginFolderWith("general-0.4.0.yml").resolve("general.yml"))
        .shouldBeNull()
    }

    /** A store whose moves fail as a rename onto a mount point does. */
    fun busyStore() = AtomicConfigFileStore { _, to, _ ->
      throw FileSystemException(to.toString(), null, "Device or resource busy")
    }

    test("a file that cannot be replaced by a move is written in place; no temporary file stays") {
      val folder = newPluginFolder()
      val target = folder.resolve("config.yml")
      Files.writeString(target, "old\n")

      busyStore().write(target, "new\n".toByteArray(), target)

      Files.readString(target) shouldBe "new\n"
      names(folder) shouldBe setOf("config.yml")
    }

    test("a move without atomic support replaces the file; no temporary file stays") {
      val folder = newPluginFolder()
      val target = folder.resolve("config.yml")
      Files.writeString(target, "old\n")
      val noAtomicMove = AtomicConfigFileStore { from, to, option ->
        if (option == StandardCopyOption.ATOMIC_MOVE) {
          throw AtomicMoveNotSupportedException(from.toString(), to.toString(), "test")
        }
        Files.move(from, to, option)
      }

      noAtomicMove.write(target, "new\n".toByteArray(), target)

      Files.readString(target) shouldBe "new\n"
      names(folder) shouldBe setOf("config.yml")
    }

    test("a write that fails leaves no temporary file (it may hold the database password)") {
      val folder = newPluginFolder()
      // neither a move nor a write in place can replace a folder
      val target = Files.createDirectory(folder.resolve("config.yml"))

      shouldThrow<IOException> { busyStore().write(target, "password: x\n".toByteArray(), target) }

      Files.exists(folder.resolve("config.yml.tmp")) shouldBe false
    }

    test("a config.yml mounted on its own (no move possible) gets its version in place") {
      val clean = newPluginFolder()
      Files.write(clean.resolve("config.yml"), fixture("general-0.4.0.yml"))
      migrator(clean).migrate()
      val expected = snapshot(clean)
      val folder = newPluginFolder()
      Files.write(folder.resolve("config.yml"), fixture("general-0.4.0.yml"))

      migrator(folder, busyStore()).migrate()

      snapshot(folder) shouldBe expected
    }

    test("a config.yml that is a hard link is written through the link").config(enabled = posix) {
      val folder = newPluginFolder()
      val shared = newPluginFolder().resolve("shared-config.yml")
      Files.write(shared, fixture("general-0.4.0.yml"))
      Files.createLink(folder.resolve("config.yml"), shared)

      migrator(folder).migrate()

      ConfigTestFiles.data(Files.readAllBytes(shared))["configVersion"] shouldBe 1
    }

    test("a reloaded config file is not left open") {
      val folder = newPluginFolder()
      val messages =
        Guice.createInjector(
            YamlConfigModule(MessagesConfig::class, folder.resolve("m.yml").toFile())
          )
          .getInstance(MessagesConfig::class.java)

      repeat(3) { YamlConfigModule.reload(messages) }

      // Windows refuses to move or delete a file that is still open
      Files.move(folder.resolve("m.yml"), folder.resolve("moved.yml"))
      Files.delete(folder.resolve("moved.yml"))
    }
  })

@Suppress("UNCHECKED_CAST") private fun Any?.asMap(): Map<String, Any?> = this as Map<String, Any?>
