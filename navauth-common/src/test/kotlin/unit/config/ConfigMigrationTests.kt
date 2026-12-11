/*
 * NavAuth
 * Copyright © 2026 Oliwier Fijas (Navio1430)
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
    val splitFiles =
      listOf(
        "database.yml",
        "passwords.yml",
        "two-factor.yml",
        "usernames.yml",
        "premium-lookups.yml",
      )

    fun migrator(folder: Path, store: ConfigFileStore = AtomicConfigFileStore()) =
      ConfigMigrator(folder, ConfigMigrations.ALL, store)

    fun general(folder: Path, text: String): Path = folder.also {
      Files.writeString(it.resolve("general.yml"), text.trimIndent() + "\n")
    }

    /** A store that stops the migration at its [crashAt]-th write, as a crash would. */
    class CrashingStore(val crashAt: Int, val leaveHalfWrittenTemporary: Boolean) :
      ConfigFileStore {
      var writes = 0

      override fun write(target: Path, content: ByteArray, permissionsOf: Path) {
        if (writes++ == crashAt) {
          if (leaveHalfWrittenTemporary) {
            Files.write(
              target.resolveSibling("${target.fileName}.tmp"),
              content.copyOf(content.size / 2),
            )
          }
          throw IOException("simulated crash")
        }
        AtomicConfigFileStore().write(target, content, permissionsOf)
      }
    }

    test("fresh install: every file in the current layout with defaults, nothing migrated") {
      val folder = newPluginFolder()

      migrator(folder).migrate().version shouldBe null
      val injector = start(folder)

      folder.listDirectoryEntries().map { it.name }.toSet() shouldBe ConfigTestFiles.allFiles
      injector.getInstance(GeneralConfig::class.java).configVersion shouldBe
        ConfigMigrations.LATEST_VERSION
      data(folder, "general.yml")["configVersion"] shouldBe ConfigMigrations.LATEST_VERSION
      injector.getInstance(DatabaseConfig::class.java).driverType shouldBe
        DatabaseDriverType.H2_FILE
      injector.getInstance(MojangAPIConfig::class.java).apiOrder shouldBe MojangAPIConfig().apiOrder
      Files.readString(folder.resolve("passwords.yml")) shouldContain "encryptionQueueConfig:"
      Files.readString(folder.resolve("database.yml")) shouldContain
        "# NavAuth database connection."
      Files.readString(folder.resolve("migration.yml")) shouldNotContain
        "NavAuth database connection."

      val afterFirstStart = snapshot(folder)
      start(folder)
      snapshot(folder) shouldBe afterFirstStart
    }

    test("steps are numbered 1, 2, 3, … and a fresh general.yml gets the latest version") {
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

    // every write of the split: the five files, the backup, general.yml
    val writesOfSplit = splitFiles.size + 2
    listOf(false, true).forEach { leaveTemporary ->
      test(
        "a crash at any write of the split, half-written temporary file left: $leaveTemporary; " +
          "the next start ends like an uninterrupted one"
      ) {
        val fixtureName = "general-0.5.0-before-split-from-0.3.0.yml"
        val clean = pluginFolderWith(fixtureName)
        val counting = CrashingStore(crashAt = -1, leaveHalfWrittenTemporary = false)
        migrator(clean, counting).migrate()
        counting.writes shouldBe writesOfSplit
        start(clean)
        val expected = snapshot(clean)

        for (crashAt in 0 until writesOfSplit) {
          val folder = pluginFolderWith(fixtureName)
          shouldThrow<IOException> {
            migrator(folder, CrashingStore(crashAt, leaveTemporary)).migrate()
          }

          val result = migrator(folder).migrate()
          start(folder)

          result.version shouldBe 1
          result.warnings.shouldBeEmpty()
          snapshot(folder) shouldBe expected
        }
      }
    }

    test("new files with other settings stop the split before anything is written") {
      val folder = pluginFolderWith("general-0.4.0.yml")
      Files.writeString(folder.resolve("database.yml"), "driverType: SQLITE\ndatabase: admins.db\n")
      Files.writeString(folder.resolve("passwords.yml"), "minLength: 12\n")
      val before = snapshot(folder)

      val e = shouldThrow<ConfigMigrationException> { migrator(folder).migrate() }

      snapshot(folder) shouldBe before
      e.message shouldContain "database.yml, passwords.yml already exist"
      e.message shouldContain "databaseConfig, passwordsConfig, encryptionQueueConfig of"
      e.message shouldNotContain "admins.db"
      e.message shouldNotContain "nav_user"
    }

    test("other settings in a new file: once the file is removed, general.yml's values move") {
      val folder = pluginFolderWith("general-0.4.0.yml")
      Files.writeString(folder.resolve("database.yml"), "driverType: SQLITE\n")
      shouldThrow<ConfigMigrationException> { migrator(folder).migrate() }.message shouldContain
        "database.yml already exists"

      Files.delete(folder.resolve("database.yml"))

      migrator(folder).migrate().warnings.shouldBeEmpty()
      start(folder).getInstance(DatabaseConfig::class.java).apply {
        driverType shouldBe DatabaseDriverType.MARIADB
        port shouldBe 3307
      }
    }

    test("other settings in a new file: once the section is removed, the file is kept") {
      val folder = pluginFolderWith("general-0.4.0.yml")
      val adminsFile = "driverType: SQLITE\ndatabase: admins.db\n"
      Files.writeString(folder.resolve("database.yml"), adminsFile)
      shouldThrow<ConfigMigrationException> { migrator(folder).migrate() }

      val lines = Files.readAllLines(folder.resolve("general.yml"))
      val sectionLine = lines.indexOfFirst { it.startsWith("databaseConfig:") }
      var end = sectionLine + 1
      while (end < lines.size && (lines[end].isBlank() || lines[end].startsWith(" "))) end++
      Files.write(folder.resolve("general.yml"), lines.subList(0, sectionLine) + lines.drop(end))

      migrator(folder).migrate().warnings.shouldBeEmpty()

      Files.readString(folder.resolve("database.yml")) shouldBe adminsFile
      start(folder).getInstance(DatabaseConfig::class.java).apply {
        driverType shouldBe DatabaseDriverType.SQLITE
        database shouldBe "admins.db"
      }
      data(folder, "two-factor.yml")["issuer"] shouldBe "My Server"
    }

    test("an old general.yml copied over a started new layout stops startup, nothing changes") {
      // the first start of this NavAuth wrote every file with defaults (an H2 database)
      val folder = newPluginFolder()
      start(folder)
      Files.write(folder.resolve("general.yml"), fixture("general-0.4.0.yml"))
      val before = snapshot(folder)

      val e = shouldThrow<ConfigMigrationException> { migrator(folder).migrate() }

      snapshot(folder) shouldBe before
      e.message shouldContain "database.yml"
      e.message shouldContain "databaseConfig"
    }

    test("a new file with the values of its section is kept without a warning") {
      val folder = pluginFolderWith("general-0.4.0.yml")
      Files.writeString(
        folder.resolve("usernames.yml"),
        "# written by hand\nusernamePattern: \"^[a-zA-Z0-9_.]{3,16}$\"\n",
      )

      migrator(folder).migrate().warnings.shouldBeEmpty()

      Files.readString(folder.resolve("usernames.yml")) shouldContain "# written by hand"
    }

    test("a new file with every value of its section and more keys is kept") {
      val folder = pluginFolderWith("general-0.4.0.yml")
      val adminsFile = "usernamePattern: \"^[a-zA-Z0-9_.]{3,16}$\"\nlaterKey: true\n"
      Files.writeString(folder.resolve("usernames.yml"), adminsFile)

      migrator(folder).migrate().warnings.shouldBeEmpty()

      Files.readString(folder.resolve("usernames.yml")) shouldBe adminsFile
    }

    test("a new file without settings (empty, comments, {}, ---, ~) is filled from its section") {
      listOf("", "# database\n", "{}\n", "---\n", "~\n", "--- {}\n").forEach { placeholder ->
        val folder = pluginFolderWith("general-0.4.0.yml")
        Files.writeString(folder.resolve("database.yml"), placeholder)

        migrator(folder).migrate().warnings.shouldBeEmpty()

        data(folder, "database.yml")["hostname"] shouldBe "db.example.com"
      }
    }

    test("a new file that is not valid YAML stops the migration before anything is written") {
      val folder = pluginFolderWith("general-0.4.0.yml")
      Files.writeString(folder.resolve("two-factor.yml"), "issuer: [unclosed\n")
      val before = snapshot(folder)

      val e = shouldThrow<ConfigMigrationException> { migrator(folder).migrate() }

      e.message shouldContain "two-factor.yml"
      snapshot(folder) shouldBe before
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

    test("general.yml that is a list, or a section that is not a section, stops startup") {
      listOf(
          "- databaseConfig\n- maxLoginAttempts\n",
          "databaseConfig: MYSQL\nmaxLoginAttempts: 3\n",
          "passwordsConfig:\n  minLength: 8\nencryptionQueueConfig:\n- 2\n- 4\n",
        )
        .forEach { text ->
          val folder = newPluginFolder()
          Files.writeString(folder.resolve("general.yml"), text)

          shouldThrow<ConfigMigrationException> { migrator(folder).migrate() }

          folder.listDirectoryEntries().map { it.name } shouldBe listOf("general.yml")
        }
    }

    test("a configVersion that is not a whole number stops startup") {
      listOf("configVersion: two\n", "configVersion: -1\n", "configVersion: [1]\n").forEach {
        val folder = newPluginFolder()
        Files.writeString(folder.resolve("general.yml"), "maxLoginAttempts: 3\n$it")

        shouldThrow<ConfigMigrationException> { migrator(folder).migrate() }.message shouldContain
          "configVersion"
      }
    }

    test("a configVersion newer than this NavAuth: nothing is migrated, a warning") {
      val folder =
        general(
          newPluginFolder(),
          """
          configVersion: 99
          databaseConfig:
            driverType: MYSQL
          """,
        )
      val before = snapshot(folder)

      val result = migrator(folder).migrate()

      result.version shouldBe 99
      result.warnings shouldHaveSize 1
      snapshot(folder) shouldBe before
    }

    test("an empty general.yml (also ---, ~, comments) gets the version and default files") {
      listOf("", "---", "~", "# only a comment").forEach { text ->
        val folder = general(newPluginFolder(), text)

        val result = migrator(folder).migrate()
        start(folder)

        result.version shouldBe 1
        result.backups.shouldBeEmpty()
        data(folder, "general.yml")["configVersion"] shouldBe 1
        folder.listDirectoryEntries().map { it.name }.toSet() shouldBe ConfigTestFiles.allFiles
      }
    }

    test("a partial general.yml: present sections move, missing ones get their defaults") {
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
      injector.getInstance(PasswordsConfig::class.java).apply {
        encryptionQueueConfig.encryptionQueueMaxThreads shouldBe 8
        encryptionQueueConfig.encryptionQueueMinThreads shouldBe 2
        minLength shouldBe PasswordsConfig().minLength
      }
      injector.getInstance(TwoFactorAuthConfig::class.java).issuer shouldBe
        TwoFactorAuthConfig().issuer
      data(folder, "general.yml").keys.contains("twoFactorAuthConfig") shouldBe false
    }

    test("unknown keys, flow style, quotes, durations and block texts move unchanged") {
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
          """,
        )

      val injector = start(folder)

      injector.getInstance(TwoFactorAuthConfig::class.java).apply {
        issuer shouldBe "Server: \"Main\" #1"
        accountName shouldBe "%USERNAME%\n"
      }
      data(folder, "two-factor.yml")["qrMap"] shouldBe mapOf("errorCorrection" to "AUTO")
      injector.getInstance(MojangAPIConfig::class.java).apply {
        apiOrder shouldBe listOf(MojangProfileApi.MOJANG)
        apiTimeout shouldBe Duration.ofSeconds(7)
        failureCooldown shouldBe Duration.ZERO
        profileCacheTTL shouldBe Duration.ofMinutes(90)
      }
      injector.getInstance(DatabaseConfig::class.java).apply {
        // YAML 1.1 reads an unquoted 012345 as an octal number, before the split as well
        password shouldBe "5349"
        username shouldBe "yes"
      }
    }

    test("old sections written back by an older NavAuth after a downgrade are ignored") {
      val folder = pluginFolderWith("general-0.4.0.yml")
      start(folder)
      Files.writeString(
        folder.resolve("general.yml"),
        Files.readString(folder.resolve("general.yml")) +
          "databaseConfig:\n  driverType: H2_FILE\n  database: default\n",
      )

      val result = migrator(folder).migrate()

      result.backups.shouldBeEmpty()
      result.warnings shouldHaveSize 1
      result.warnings[0] shouldContain "databaseConfig"
      result.warnings[0] shouldContain "database.yml"
      start(folder).getInstance(DatabaseConfig::class.java).driverType shouldBe
        DatabaseDriverType.MARIADB
    }

    test("downgrade as the upgrade notes say, then upgrade again: same files, one backup") {
      val folder = pluginFolderWith("general-0.4.0.yml")
      start(folder)
      val afterUpgrade = snapshot(folder)
      // restore the backup, remove the new files
      Files.copy(
        folder.resolve("general.yml.bak-before-v1"),
        folder.resolve("general.yml"),
        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
      )
      splitFiles.forEach { Files.delete(folder.resolve(it)) }

      val result = migrator(folder).migrate()
      start(folder)

      result.backups shouldContainExactly listOf("general.yml.bak-before-v1")
      snapshot(folder) shouldBe afterUpgrade
    }

    test("a backup name taken by another file is never overwritten") {
      val folder = pluginFolderWith("general-0.4.0.yml")
      Files.writeString(folder.resolve("general.yml.bak-before-v1"), "someone else's file\n")

      val result = migrator(folder).migrate()

      result.backups shouldContainExactly listOf("general.yml.bak-before-v1-2")
      Files.readString(folder.resolve("general.yml.bak-before-v1")) shouldBe "someone else's file\n"
      Files.readAllBytes(folder.resolve("general.yml.bak-before-v1-2")) shouldBe
        fixture("general-0.4.0.yml")
    }

    test("a general.yml without sections gets the version only; the old file is kept") {
      val folder = general(newPluginFolder(), "maxLoginAttempts: 4\n")

      val result = migrator(folder).migrate()

      result.backups shouldContainExactly listOf("general.yml.bak-before-v1")
      Files.readString(folder.resolve("general.yml.bak-before-v1")) shouldBe "maxLoginAttempts: 4\n"
      data(folder, "general.yml") shouldBe mapOf("configVersion" to 1, "maxLoginAttempts" to 4)
      splitFiles.forEach { Files.exists(folder.resolve(it)) shouldBe false }
    }

    test("database settings split from general.yml open the same database file") {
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

    test("new files and the backup get the permissions of general.yml").config(
      enabled = "posix" in FileSystems.getDefault().supportedFileAttributeViews()
    ) {
      val folder = pluginFolderWith("general-0.4.0.yml")
      val ownerOnly = PosixFilePermissions.fromString("rw-------")
      Files.setPosixFilePermissions(folder.resolve("general.yml"), ownerOnly)

      migrator(folder).migrate()

      (splitFiles + "general.yml.bak-before-v1" + "general.yml").forEach {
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

    test("a general.yml that is a symbolic link is not split; nothing changes").config(
      enabled = symbolicLinks
    ) {
      val shared = sharedGeneral()
      val folder = newPluginFolder()
      Files.createSymbolicLink(folder.resolve("general.yml"), shared)

      val e = shouldThrow<ConfigMigrationException> { migrator(folder).migrate() }

      e.message shouldContain "general.yml is a symbolic link"
      folder.listDirectoryEntries().map { it.name } shouldBe listOf("general.yml")
      Files.isSymbolicLink(folder.resolve("general.yml")) shouldBe true
      Files.readAllBytes(shared) shouldBe fixture("general-0.4.0.yml")
    }

    test("a general.yml that is a hard link is not split; nothing changes").config(
      enabled = posix
    ) {
      val shared = sharedGeneral()
      val folder = newPluginFolder()
      Files.createLink(folder.resolve("general.yml"), shared)

      val e = shouldThrow<ConfigMigrationException> { migrator(folder).migrate() }

      e.message shouldContain "general.yml is a hard link (one file with 2 names)"
      folder.listDirectoryEntries().map { it.name } shouldBe listOf("general.yml")
      Files.readAllBytes(shared) shouldBe fixture("general-0.4.0.yml")
    }

    test("a general.yml mounted on its own is not split; nothing changes") {
      val folder = pluginFolderWith("general-0.4.0.yml")
      val mounted = { file: Path ->
        if (file.name == "general.yml") ConfigFileLinks.reason(false, 1, mountPoint = true)
        else null
      }

      val e =
        shouldThrow<ConfigMigrationException> {
          ConfigMigrator(folder, ConfigMigrations.ALL, AtomicConfigFileStore(), mounted).migrate()
        }

      e.message shouldContain "general.yml is mounted on its own"
      e.message shouldContain "configuration/config-files.html"
      folder.listDirectoryEntries().map { it.name } shouldBe listOf("general.yml")
      // a general.yml of the current layout is not migrated, so it may be shared
      start(folder.also { Files.delete(it.resolve("general.yml")) })
      ConfigMigrator(folder, ConfigMigrations.ALL, AtomicConfigFileStore(), mounted)
        .migrate()
        .version shouldBe 1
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
      val target = folder.resolve("database.yml")
      Files.writeString(target, "old\n")

      busyStore().write(target, "new\n".toByteArray(), target)

      Files.readString(target) shouldBe "new\n"
      folder.listDirectoryEntries().map { it.name } shouldBe listOf("database.yml")
    }

    test("a move without atomic support replaces the file; no temporary file stays") {
      val folder = newPluginFolder()
      val target = folder.resolve("database.yml")
      Files.writeString(target, "old\n")
      val noAtomicMove = AtomicConfigFileStore { from, to, option ->
        if (option == StandardCopyOption.ATOMIC_MOVE) {
          throw AtomicMoveNotSupportedException(from.toString(), to.toString(), "test")
        }
        Files.move(from, to, option)
      }

      noAtomicMove.write(target, "new\n".toByteArray(), target)

      Files.readString(target) shouldBe "new\n"
      folder.listDirectoryEntries().map { it.name } shouldBe listOf("database.yml")
    }

    test("a write that fails leaves no temporary file (it may hold the database password)") {
      val folder = newPluginFolder()
      // neither a move nor a write in place can replace a folder
      val target = Files.createDirectory(folder.resolve("database.yml"))

      shouldThrow<IOException> { busyStore().write(target, "password: x\n".toByteArray(), target) }

      Files.exists(folder.resolve("database.yml.tmp")) shouldBe false
    }

    test("the split ends the same when no file can be replaced by a move") {
      val clean = pluginFolderWith("general-0.4.0.yml")
      migrator(clean).migrate()
      val expected = snapshot(clean)
      val folder = pluginFolderWith("general-0.4.0.yml")

      migrator(folder, busyStore()).migrate()

      snapshot(folder) shouldBe expected
    }

    test("a new file that is a hard link is written through the link").config(enabled = posix) {
      val folder = pluginFolderWith("general-0.4.0.yml")
      val shared = newPluginFolder().resolve("shared-database.yml")
      Files.writeString(shared, "")
      Files.createLink(folder.resolve("database.yml"), shared)

      migrator(folder).migrate()

      ConfigTestFiles.data(Files.readAllBytes(shared))["hostname"] shouldBe "db.example.com"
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
