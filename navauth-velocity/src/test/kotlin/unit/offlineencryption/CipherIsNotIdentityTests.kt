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

package unit.offlineencryption

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isDirectory
import kotlin.io.path.readBytes
import kotlin.io.path.relativeTo
import kotlin.streams.asSequence
import pl.spcode.navauth.velocity.application.offlineencryption.OfflineEncryptionService

/**
 * An encrypted cracked connection is still a cracked connection: nothing in NavAuth's login,
 * sessions, commands or API may read the cipher state. Only offline encryption itself (the guard
 * before asking and the join notice) does.
 */
class CipherIsNotIdentityTests :
  FunSpec({
    val readsOfTheCipher = listOf("getCipherDecoderName", "isConnectionEncrypted", "cipher-decoder")
    val allowed =
      listOf(
        "pl/spcode/navauth/velocity/infra/offlineencryption/",
        "pl/spcode/navauth/velocity/application/offlineencryption/",
      )

    test("only offline encryption reads whether a connection is encrypted") {
      val classes =
        Path.of(OfflineEncryptionService::class.java.protectionDomain.codeSource.location.toURI())
      classes.isDirectory() shouldBe true

      val all =
        Files.walk(classes).use { paths ->
          paths.asSequence().filter { it.extension == "class" }.toList()
        }
      val readers =
        all
          .map {
            it.relativeTo(classes).invariantSeparatorsPathString to
              String(it.readBytes(), Charsets.ISO_8859_1)
          }
          .filter { (_, bytes) -> readsOfTheCipher.any { bytes.contains(it) } }
          .map { it.first }

      readers.shouldNotBeEmpty()
      readers.filterNot { path -> allowed.any { path.startsWith(it) } }.shouldBeEmpty()
    }
  })
