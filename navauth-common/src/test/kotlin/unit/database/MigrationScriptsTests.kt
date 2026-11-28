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

package unit.database

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.name
import kotlin.io.path.readLines
import pl.spcode.navauth.common.infra.database.DatabaseDriverType

private fun migrationScripts(driverType: DatabaseDriverType): Map<String, List<String>> {
  val dir =
    requireNotNull(
      DatabaseDriverType::class.java.classLoader.getResource("migration/${driverType.migrationDir}")
    )
  return Files.list(Path.of(dir.toURI())).use { files ->
    files.toList().associate { it.name to it.readLines() }
  }
}

class MigrationScriptsTests :
  FunSpec({
    // Flyway validates the checksum of every applied script. An admin may switch a MySQL or
    // MariaDB install between the MYSQL and MARIADB driver types, which read different
    // directories, so both directories must hold the same scripts line by line (Flyway's checksum
    // ignores line endings only).
    test("MYSQL and MARIADB read identical migration scripts") {
      val mysql = migrationScripts(DatabaseDriverType.MYSQL)
      val mariadb = migrationScripts(DatabaseDriverType.MARIADB)

      mysql.keys.shouldNotBeEmpty()
      mariadb.keys shouldBe mysql.keys
      mysql.forEach { (name, lines) -> mariadb[name] shouldBe lines }
    }
  })
