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
import com.google.inject.Injector
import eu.okaeri.configs.OkaeriConfig
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.File
import java.nio.file.Files
import java.time.Duration
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.reflect.KClass
import pl.spcode.navauth.common.config.EncryptionQueueConfig
import pl.spcode.navauth.common.config.GeneralConfig
import pl.spcode.navauth.common.config.MessagesConfig
import pl.spcode.navauth.common.config.MojangAPIConfig
import pl.spcode.navauth.common.config.OfflineEncryptionConfig
import pl.spcode.navauth.common.config.PasswordsConfig
import pl.spcode.navauth.common.config.TwoFactorAuthConfig
import pl.spcode.navauth.common.config.UsernamesConfig
import pl.spcode.navauth.common.domain.credentials.HashingAlgorithm
import pl.spcode.navauth.common.domain.mojang.MojangProfileApi
import pl.spcode.navauth.common.infra.database.DatabaseConfig
import pl.spcode.navauth.common.infra.database.DatabaseDriverType
import pl.spcode.navauth.common.module.YamlConfigModule
import unit.config.ConfigTestFiles.data
import unit.config.ConfigTestFiles.fixture
import unit.config.ConfigTestFiles.newPluginFolder
import unit.config.ConfigTestFiles.pluginFolderWith
import unit.config.ConfigTestFiles.snapshot
import unit.config.ConfigTestFiles.start

/**
 * Configs are edited by admins and survive plugin updates. These tests start the plugin's config
 * loading (migrations, then `YamlConfigModule` per file) on files written by older releases.
 */
class ConfigUpgradeTests :
  FunSpec({
    fun <T : OkaeriConfig> load(type: KClass<T>, file: File): T =
      Guice.createInjector(YamlConfigModule(type, file)).getInstance(type.java)

    fun tempFile(): File =
      Files.createTempFile("navauth-config", ".yml").toFile().also { it.delete() }

    /** Values of a fixture that differ between releases (keys a release did not have yet). */
    class Expected(
      val maxPreAuthHold: Duration = GeneralConfig().maxPreAuthHold,
      val accountName: String = TwoFactorAuthConfig().accountName,
      val apiOrder: List<MojangProfileApi> =
        listOf(MojangProfileApi.MOJANG, MojangProfileApi.MINETOOLS),
      val rateLimitCooldown: Duration = MojangAPIConfig().rateLimitCooldown,
      val failureCooldown: Duration = MojangAPIConfig().failureCooldown,
    )

    val before050 = Expected()
    val since050 =
      Expected(
        maxPreAuthHold = Duration.ofSeconds(90),
        accountName = "MyServer:%USERNAME%",
        rateLimitCooldown = Duration.ofMinutes(2),
        failureCooldown = Duration.ZERO,
      )
    val expected =
      mapOf(
        "general-0.3.0.yml" to before050,
        "general-0.4.0.yml" to before050,
        "general-0.4.0-from-0.3.0.yml" to before050,
        "general-0.5.0-before-split.yml" to
          Expected(
            maxPreAuthHold = since050.maxPreAuthHold,
            accountName = since050.accountName,
            apiOrder = listOf(MojangProfileApi.MOJANG, MojangProfileApi.PLAYERDB),
            rateLimitCooldown = since050.rateLimitCooldown,
            failureCooldown = since050.failureCooldown,
          ),
        "general-0.5.0-before-split-from-0.3.0.yml" to since050,
      )

    fun assertValues(injector: Injector, expect: Expected) {
      injector.getInstance(GeneralConfig::class.java).apply {
        configVersion shouldBe 1
        initialServers shouldBe listOf("lobby-1", "lobby-2")
        limboServers shouldBe listOf("auth-limbo")
        maxLoginAttempts shouldBe 5
        maxRegistrationDuration shouldBe Duration.ofSeconds(45)
        intervalBetweenRegisterMultification shouldBe Duration.ofSeconds(2)
        maxLoginDuration shouldBe Duration.ofMinutes(1)
        intervalBetweenLoginMultification shouldBe Duration.ofSeconds(4)
        premiumAuthMultificationDelay shouldBe Duration.ofMillis(1500)
        maxPreAuthHold shouldBe expect.maxPreAuthHold
        descriptiveInvalidSessionEnabled shouldBe false
        descriptiveInvalidSessionCacheTimeMs shouldBe 12000
      }
      injector.getInstance(DatabaseConfig::class.java).apply {
        driverType shouldBe DatabaseDriverType.MARIADB
        poolSize shouldBe 7
        connectionTimeout shouldBe 12345L
        username shouldBe "nav_user"
        password shouldBe "p@ss: 'w0rd' #1"
        hostname shouldBe "db.example.com"
        port shouldBe 3307
        ssl shouldBe true
        database shouldBe "navauth_prod"
      }
      injector.getInstance(UsernamesConfig::class.java).usernamePattern shouldBe
        "^[a-zA-Z0-9_.]{3,16}$"
      injector.getInstance(TwoFactorAuthConfig::class.java).apply {
        issuer shouldBe "My Server"
        accountName shouldBe expect.accountName
      }
      val passwords = injector.getInstance(PasswordsConfig::class.java)
      passwords.apply {
        hashingAlgorithm shouldBe HashingAlgorithm.ARGON2
        minLength shouldBe 8
        requireUppercase shouldBe true
        requireLowercase shouldBe false
        requireDigit shouldBe false
        requireSpecial shouldBe true
      }
      injector.getInstance(PasswordsConfig.Argon2Config::class.java).apply {
        this shouldBe passwords.argon2
        hashLength shouldBe 32
        memoryKb shouldBe 131072
        iterations shouldBe 4
        parallelism shouldBe 2
      }
      injector.getInstance(EncryptionQueueConfig::class.java).apply {
        this shouldBe passwords.encryptionQueueConfig
        encryptionQueueMinThreads shouldBe 3
        encryptionQueueMaxThreads shouldBe 6
      }
      injector.getInstance(MojangAPIConfig::class.java).apply {
        profileCacheTTL shouldBe Duration.ofMinutes(10)
        apiOrder shouldBe expect.apiOrder
        apiTimeout shouldBe Duration.ofSeconds(3)
        rateLimitCooldown shouldBe expect.rateLimitCooldown
        failureCooldown shouldBe expect.failureCooldown
      }
    }

    expected.forEach { (fixtureName, expect) ->
      test("$fixtureName: every setting is read from its new file with the admin's value") {
        val folder = pluginFolderWith(fixtureName)

        assertValues(start(folder), expect)

        folder.listDirectoryEntries().map { it.name } shouldContainAll
          ConfigTestFiles.allFiles + "general.yml.bak-before-v1"
        Files.readAllBytes(folder.resolve("general.yml.bak-before-v1")) shouldBe
          fixture(fixtureName)
      }

      test("$fixtureName: every key keeps its YAML value, unknown keys included") {
        val folder = pluginFolderWith(fixtureName)
        val old = data(fixture(fixtureName))

        start(folder)

        @Suppress("UNCHECKED_CAST") fun section(key: String) = old[key] as Map<String, Any?>
        fun assertMoved(oldValues: Map<String, Any?>, newValues: Map<String, Any?>) =
          oldValues.forEach { (key, value) ->
            (key to newValues[key]) shouldBe (key to value)
          }

        val passwords = data(folder, "passwords.yml")
        assertMoved(section("databaseConfig"), data(folder, "database.yml"))
        assertMoved(section("passwordsConfig"), passwords)
        assertMoved(section("encryptionQueueConfig"), passwords["encryptionQueueConfig"].asMap())
        assertMoved(section("twoFactorAuthConfig"), data(folder, "two-factor.yml"))
        assertMoved(section("usernamesConfig"), data(folder, "usernames.yml"))
        assertMoved(section("mojangAPIConfig"), data(folder, "premium-lookups.yml"))

        val general = data(folder, "general.yml")
        val moved = SPLIT_SECTIONS + "configVersion"
        assertMoved(old.filterKeys { it !in moved }, general)
        general["configVersion"] shouldBe 1
        general.keys.filter { it in SPLIT_SECTIONS } shouldBe emptyList()
        if ("sessionsConfig" in old) ("sessionsConfig" in general) shouldBe true
      }

      test("$fixtureName: a second start changes no file") {
        val folder = pluginFolderWith(fixtureName)
        start(folder)
        val afterFirstStart = snapshot(folder)

        start(folder)

        snapshot(folder) shouldBe afterFirstStart
      }
    }

    test("general.yml from 0.4.0 keeps its apiOrder without PLAYERDB and gets the cooldowns") {
      val folder = pluginFolderWith("general-0.4.0.yml")

      val config = start(folder).getInstance(MojangAPIConfig::class.java)

      config.apiOrder shouldBe listOf(MojangProfileApi.MOJANG, MojangProfileApi.MINETOOLS)
      config.rateLimitCooldown shouldBe MojangAPIConfig().rateLimitCooldown
      config.failureCooldown shouldBe MojangAPIConfig().failureCooldown
      Files.readString(folder.resolve("premium-lookups.yml")) shouldContain "rateLimitCooldown:"
      Files.readString(folder.resolve("premium-lookups.yml")) shouldContain "failureCooldown:"
    }

    /** [text] without [key] and its continuation lines, as a release without the key wrote it. */
    fun withoutKey(text: String, key: String): String {
      var skipIndent = -1
      return text
        .lines()
        .filter { line ->
          val indent = line.length - line.trimStart().length
          if (skipIndent >= 0 && line.isNotBlank() && indent > skipIndent) return@filter false
          skipIndent = -1
          if (line.trimStart().startsWith("$key:")) {
            skipIndent = indent
            false
          } else true
        }
        .joinToString("\n")
    }

    test("an install from before offline encryption gets it switched off; nothing else changes") {
      val folder = pluginFolderWith("general-0.5.0-before-split.yml")
      start(folder)
      // the files of the release before offline encryption
      Files.delete(folder.resolve("offline-encryption.yml"))
      val messages = folder.resolve("messages.yml")
      var text = Files.readString(messages)
      for (key in OFFLINE_ENCRYPTION_MESSAGES) text = withoutKey(text, key)
      text =
        text.replace(Regex("invalidUsernameError: .*"), "invalidUsernameError: <red>Custom text")
      Files.writeString(messages, text)
      OFFLINE_ENCRYPTION_MESSAGES.forEach { Files.readString(messages) shouldNotContain it }
      val before = snapshot(folder)

      val injector = start(folder)

      injector.getInstance(OfflineEncryptionConfig::class.java).enabled shouldBe false
      data(folder, "offline-encryption.yml") shouldBe mapOf("enabled" to false)
      val after = snapshot(folder)
      after.keys shouldBe before.keys + "offline-encryption.yml"
      after.filterKeys { it != "messages.yml" && it != "offline-encryption.yml" } shouldBe
        before.filterKeys { it != "messages.yml" }
      val defaults = MessagesConfig()
      val written = data(folder, "messages.yml")
      written["offlineEncryptionFailedKickMessage"] shouldBe
        defaults.offlineEncryptionFailedKickMessage.plainText
      written["multification"].asMap()["connectionEncryptedInfo"] shouldBe
        "<green>Your connection to this server is encrypted.</green>"
      written["multification"].asMap()["connectionNotEncryptedInfo"].toString() shouldContain
        "Use Minecraft 1.20.5 or newer"
      written["invalidUsernameError"] shouldBe "<red>Custom text"
    }

    test("an admin's offline encryption setting and notice texts survive a restart") {
      val folder = newPluginFolder()
      start(folder)
      val file = folder.resolve("offline-encryption.yml")
      Files.writeString(file, Files.readString(file).replace("enabled: false", "enabled: true"))
      val messages = folder.resolve("messages.yml")
      Files.writeString(
        messages,
        Files.readString(messages)
          .replace(Regex("connectionEncryptedInfo: .*"), "connectionEncryptedInfo: ''"),
      )

      val injector = start(folder)

      injector.getInstance(OfflineEncryptionConfig::class.java).enabled shouldBe true
      data(folder, "messages.yml")["multification"].asMap()["connectionEncryptedInfo"] shouldBe ""
      start(folder)
      data(folder, "offline-encryption.yml") shouldBe mapOf("enabled" to true)
    }

    test("messages.yml from 0.3.0 with the removed configVersion still loads") {
      val file = tempFile()
      load(MessagesConfig::class, file)
      file.readText() shouldNotContain "configVersion"
      file.appendText(System.lineSeparator() + "configVersion: 0" + System.lineSeparator())

      load(MessagesConfig::class, file)

      file.readText() shouldContain "configVersion: 0"
    }

    test("general.yml from 0.4.0 split into passwords.yml gets rehashOnLogin switched on") {
      val folder = pluginFolderWith("general-0.4.0.yml")

      val config = start(folder).getInstance(PasswordsConfig::class.java)

      config.rehashOnLogin shouldBe true
      config.hashingAlgorithm shouldBe HashingAlgorithm.ARGON2
      Files.readString(folder.resolve("passwords.yml")) shouldContain "rehashOnLogin: true"
    }

    test("passwords.yml without rehashOnLogin gets it switched on and keeps the algorithm") {
      val folder = ConfigTestFiles.newPluginFolder()
      start(folder) // writes the current layout
      val file = folder.resolve("passwords.yml")
      val withoutKey =
        Files.readAllLines(file)
          .filterNot { it.trimStart().startsWith("rehashOnLogin:") }
          .joinToString(System.lineSeparator())
          .replace("hashingAlgorithm: BCRYPT", "hashingAlgorithm: ARGON2")
      Files.writeString(file, withoutKey)
      Files.readString(file) shouldNotContain "rehashOnLogin:"

      val config = start(folder).getInstance(PasswordsConfig::class.java)

      config.rehashOnLogin shouldBe true
      config.hashingAlgorithm shouldBe HashingAlgorithm.ARGON2
      Files.readString(file) shouldContain "rehashOnLogin: true"
    }

    test("messages.yml without a key added in 0.4.0 gets its default and keeps the rest") {
      val file = tempFile()
      load(MessagesConfig::class, file)
      val withoutNewKey =
        buildList {
            var skipping = false
            for (line in file.readLines()) {
              // drop the key and its continuation lines (long values are wrapped)
              if (line.startsWith("premiumUsernameOwnedByAnotherAccountError")) skipping = true
              else if (skipping && !line.startsWith(" ")) skipping = false
              if (!skipping) add(line)
            }
          }
          .joinToString(System.lineSeparator())
          .replace(Regex("invalidUsernameError: .*"), "invalidUsernameError: <red>Custom text")
      file.writeText(withoutNewKey)
      file.readText() shouldNotContain "premiumUsernameOwnedByAnotherAccountError"

      val config = load(MessagesConfig::class, file)

      config.premiumUsernameOwnedByAnotherAccountError.plainText shouldBe
        MessagesConfig().premiumUsernameOwnedByAnotherAccountError.plainText
      file.readText() shouldContain "premiumUsernameOwnedByAnotherAccountError"
      file.readText() shouldContain "invalidUsernameError: <red>Custom text"
    }
  }) {
  companion object {
    val OFFLINE_ENCRYPTION_MESSAGES =
      listOf(
        "offlineEncryptionFailedKickMessage",
        "connectionEncryptedInfo",
        "connectionNotEncryptedInfo",
      )

    val SPLIT_SECTIONS =
      setOf(
        "databaseConfig",
        "passwordsConfig",
        "encryptionQueueConfig",
        "twoFactorAuthConfig",
        "usernamesConfig",
        "mojangAPIConfig",
      )
  }
}

@Suppress("UNCHECKED_CAST") private fun Any?.asMap(): Map<String, Any?> = this as Map<String, Any?>
