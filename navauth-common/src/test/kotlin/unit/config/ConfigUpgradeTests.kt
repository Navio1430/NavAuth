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
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.File
import java.nio.file.Files
import java.time.Duration
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.reflect.KClass
import pl.spcode.navauth.common.config.DatabaseCacheConfig
import pl.spcode.navauth.common.config.EncryptionQueueConfig
import pl.spcode.navauth.common.config.GeneralConfig
import pl.spcode.navauth.common.config.MessagesConfig
import pl.spcode.navauth.common.config.MojangAPIConfig
import pl.spcode.navauth.common.config.OfflineEncryptionConfig
import pl.spcode.navauth.common.config.PasswordsConfig
import pl.spcode.navauth.common.config.RedisConfig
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
        "general-0.5.0-dev.yml" to
          Expected(
            maxPreAuthHold = since050.maxPreAuthHold,
            accountName = since050.accountName,
            apiOrder = listOf(MojangProfileApi.MOJANG, MojangProfileApi.PLAYERDB),
            rateLimitCooldown = since050.rateLimitCooldown,
            failureCooldown = since050.failureCooldown,
          ),
        "general-0.5.0-dev-from-0.3.0.yml" to since050,
      )

    fun assertValues(injector: Injector, expect: Expected) {
      val general = injector.getInstance(GeneralConfig::class.java)
      general.apply {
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
        this shouldBe general.databaseConfig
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
        this shouldBe general.twoFactorAuthConfig
        issuer shouldBe "My Server"
        accountName shouldBe expect.accountName
      }
      val passwords = injector.getInstance(PasswordsConfig::class.java)
      passwords.apply {
        this shouldBe general.passwordsConfig
        hashingAlgorithm shouldBe HashingAlgorithm.ARGON2
        rehashOnLogin shouldBe true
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
        this shouldBe general.encryptionQueueConfig
        encryptionQueueMinThreads shouldBe 3
        encryptionQueueMaxThreads shouldBe 6
      }
      injector.getInstance(MojangAPIConfig::class.java).apply {
        this shouldBe general.mojangAPIConfig
        profileCacheTTL shouldBe Duration.ofMinutes(10)
        apiOrder shouldBe expect.apiOrder
        apiTimeout shouldBe Duration.ofSeconds(3)
        rateLimitCooldown shouldBe expect.rateLimitCooldown
        failureCooldown shouldBe expect.failureCooldown
      }
      // sections no release before 0.5.0 had: their defaults keep the old behaviour
      injector.getInstance(RedisConfig::class.java).apply {
        this shouldBe general.redisConfig
        enabled shouldBe false
      }
      injector.getInstance(DatabaseCacheConfig::class.java).apply {
        this shouldBe general.databaseCacheConfig
        ttlWithoutRedis shouldBe DatabaseCacheConfig().ttlWithoutRedis
      }
      injector.getInstance(OfflineEncryptionConfig::class.java).apply {
        this shouldBe general.offlineEncryptionConfig
        enabled shouldBe true
      }
    }

    /** Every key of [old] (recursively) with the same value in [new]. */
    fun assertKept(old: Map<String, Any?>, new: Map<String, Any?>, path: String = "") {
      old.forEach { (key, value) ->
        val newValue = new[key]
        if (value is Map<*, *> && newValue is Map<*, *>) {
          @Suppress("UNCHECKED_CAST")
          assertKept(value as Map<String, Any?>, newValue as Map<String, Any?>, "$path$key.")
        } else {
          ("$path$key" to newValue) shouldBe ("$path$key" to value)
        }
      }
    }

    expected.forEach { (fixtureName, expect) ->
      test("$fixtureName: config.yml has every setting with the admin's value") {
        val folder = pluginFolderWith(fixtureName)

        assertValues(start(folder), expect)

        folder.listDirectoryEntries().map { it.name }.toSet() shouldBe
          ConfigTestFiles.allFiles + "general.yml.bak-before-v1"
        Files.readAllBytes(folder.resolve("general.yml.bak-before-v1")) shouldBe
          fixture(fixtureName)
      }

      test("$fixtureName: every key keeps its YAML value, unknown keys included") {
        val folder = pluginFolderWith(fixtureName)
        val old = data(fixture(fixtureName))

        start(folder)

        val config = data(folder, "config.yml")
        assertKept(old.filterKeys { it != "configVersion" }, config)
        config["configVersion"] shouldBe 1
        // last of the keys NavAuth knows; keys it does not know (sessionsConfig of 0.3.0) follow
        config.keys.toList().let { it[it.indexOf("offlineEncryptionConfig") + 1] } shouldBe
          "configVersion"
        if ("sessionsConfig" in old) ("sessionsConfig" in config) shouldBe true
      }

      test("$fixtureName: a second start changes no file") {
        val folder = pluginFolderWith(fixtureName)
        start(folder)
        val afterFirstStart = snapshot(folder)

        start(folder)

        snapshot(folder) shouldBe afterFirstStart
      }
    }

    test("general.yml from 0.4.0: config.yml gets the keys and sections of 0.5.0") {
      val folder = pluginFolderWith("general-0.4.0.yml")

      start(folder)

      val config = data(folder, "config.yml")
      config["maxPreAuthHold"] shouldBe "1m"
      config["passwordsConfig"].asMap()["rehashOnLogin"] shouldBe true
      config["twoFactorAuthConfig"].asMap()["accountName"] shouldBe "%USERNAME%"
      config["mojangAPIConfig"].asMap().keys shouldBe
        setOf(
          "profileCacheTTL",
          "profileNotFoundCacheTTL",
          "profileCacheMaxSize",
          "apiOrder",
          "apiTimeout",
          "rateLimitCooldown",
          "failureCooldown",
        )
      config["redisConfig"].asMap()["enabled"] shouldBe false
      config["databaseCacheConfig"].asMap()["enabled"] shouldBe true
      config["offlineEncryptionConfig"] shouldBe mapOf("enabled" to true)
      // top-level as in 0.4.0, not inside passwordsConfig
      config["encryptionQueueConfig"].asMap()["encryptionQueueMaxThreads"] shouldBe 6
      ("encryptionQueueConfig" in config["passwordsConfig"].asMap()) shouldBe false
    }

    test("general.yml from 0.4.0 keeps its apiOrder without PLAYERDB and gets the cooldowns") {
      val folder = pluginFolderWith("general-0.4.0.yml")

      val config = start(folder).getInstance(MojangAPIConfig::class.java)

      config.apiOrder shouldBe listOf(MojangProfileApi.MOJANG, MojangProfileApi.MINETOOLS)
      config.rateLimitCooldown shouldBe MojangAPIConfig().rateLimitCooldown
      config.failureCooldown shouldBe MojangAPIConfig().failureCooldown
      Files.readString(folder.resolve("config.yml")) shouldContain "rateLimitCooldown:"
      Files.readString(folder.resolve("config.yml")) shouldContain "failureCooldown:"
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

    test("an install from before offline encryption gets it switched on; nothing else changes") {
      val folder = pluginFolderWith("general-0.5.0-dev.yml")
      start(folder)
      // the files of the release before offline encryption
      val configFile = folder.resolve("config.yml")
      Files.writeString(
        configFile,
        withoutKey(Files.readString(configFile), "offlineEncryptionConfig"),
      )
      val messages = folder.resolve("messages.yml")
      var text = Files.readString(messages)
      for (key in OFFLINE_ENCRYPTION_MESSAGES) text = withoutKey(text, key)
      text =
        text.replace(Regex("invalidUsernameError: .*"), "invalidUsernameError: <red>Custom text")
      Files.writeString(messages, text)
      OFFLINE_ENCRYPTION_MESSAGES.forEach { Files.readString(messages) shouldNotContain it }
      val before = snapshot(folder)
      val configBefore = data(folder, "config.yml")
      ("offlineEncryptionConfig" in configBefore) shouldBe false

      val injector = start(folder)

      injector.getInstance(OfflineEncryptionConfig::class.java).enabled shouldBe true
      data(folder, "config.yml") shouldBe
        configBefore + ("offlineEncryptionConfig" to mapOf("enabled" to true))
      val after = snapshot(folder)
      after.keys shouldBe before.keys
      after.filterKeys { it != "messages.yml" && it != "config.yml" } shouldBe
        before.filterKeys { it != "messages.yml" && it != "config.yml" }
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
      val file = folder.resolve("config.yml")
      val text = Files.readString(file)
      val section = text.indexOf("offlineEncryptionConfig:")
      Files.writeString(
        file,
        text.substring(0, section) +
          text.substring(section).replaceFirst("enabled: false", "enabled: true"),
      )
      val messages = folder.resolve("messages.yml")
      Files.writeString(
        messages,
        Files.readString(messages)
          .replace(Regex("connectionEncryptedInfo: .*"), "connectionEncryptedInfo: ''"),
      )

      val injector = start(folder)

      injector.getInstance(OfflineEncryptionConfig::class.java).enabled shouldBe true
      injector.getInstance(RedisConfig::class.java).enabled shouldBe false
      data(folder, "messages.yml")["multification"].asMap()["connectionEncryptedInfo"] shouldBe ""
      start(folder)
      data(folder, "config.yml")["offlineEncryptionConfig"] shouldBe mapOf("enabled" to true)
    }

    test("messages.yml from 0.3.0 with the removed configVersion still loads") {
      val file = tempFile()
      load(MessagesConfig::class, file)
      file.readText() shouldNotContain "configVersion"
      file.appendText(System.lineSeparator() + "configVersion: 0" + System.lineSeparator())

      load(MessagesConfig::class, file)

      file.readText() shouldContain "configVersion: 0"
    }

    test("passwordsConfig without rehashOnLogin gets it switched on and keeps the algorithm") {
      val folder = newPluginFolder()
      start(folder) // writes the current layout
      val file = folder.resolve("config.yml")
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
  }
}

@Suppress("UNCHECKED_CAST") private fun Any?.asMap(): Map<String, Any?> = this as Map<String, Any?>
