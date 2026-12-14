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

package seed

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import integration.database.ProblemRows
import integration.database.SchemaFixtures
import java.nio.file.Files
import java.nio.file.Path
import pl.spcode.navauth.common.infra.database.DatabaseDriverType
import pl.spcode.navauth.common.infra.database.DatabaseManager
import pl.spcode.navauth.common.infra.database.SchemaMigrations

/**
 * Fills an empty test database with seeded accounts as an older release stored them, for playtests
 * of upgrades on a real proxy (`./gradlew :navauth-common:seedDatabase -PseedArgs="..."`):
 *
 * `driver=MYSQL url=jdbc:mysql://127.0.0.1:3306/navauth user=navauth password=... release=0.4.0
 * count=200 seed=1430 problems=false out=accounts.tsv`
 *
 * `release` is 0.3.0 (its tables, no Flyway history) or 0.4.0 (Flyway version 1). It refuses a
 * database that already has NavAuth's tables. `out` gets one line per account (name, password,
 * premium Mojang UUID, 2FA secret), never the console: the accounts are fake, the file is for bots.
 */
fun main(args: Array<String>) {
  val options =
    args
      .flatMap { it.split(' ') }
      .filter { it.isNotBlank() }
      .associate { arg ->
        val (key, value) =
          arg.split('=', limit = 2).also { require(it.size == 2) { "key=value: $arg" } }
        key to value
      }
  fun option(key: String) = requireNotNull(options[key]) { "missing $key=" }

  val driverType = DatabaseDriverType.valueOf(option("driver"))
  val release = options["release"] ?: "0.4.0"
  val count = (options["count"] ?: "200").toInt()
  val seed = (options["seed"] ?: "1430").toLong()
  val out = Path.of(options["out"] ?: "seeded-accounts.tsv")

  HikariDataSource(
      HikariConfig().apply {
        jdbcUrl = option("url")
        username = options["user"] ?: ""
        password = options["password"] ?: ""
        maximumPoolSize = 2
        driverClassName = driverType.driverClassName
        DatabaseManager.connectionProperties(driverType).forEach { (key, value) ->
          addDataSourceProperty(key, value)
        }
      }
    )
    .use { dataSource ->
      val fixtures = SchemaFixtures(dataSource, driverType)
      val existing = fixtures.connection { conn ->
        conn.metaData
          .getTables(conn.catalog, runCatching { conn.schema }.getOrNull(), "%", null)
          .use { buildList { while (it.next()) add(it.getString("TABLE_NAME").lowercase()) } }
      }
      require(existing.none { it.startsWith("navauth_") }) {
        "The database already has NavAuth tables; the seeder only fills an empty one"
      }
      when (release) {
        "0.3.0" -> fixtures.createOrmLiteSchema()
        "0.4.0" -> SchemaMigrations.migrate(dataSource, driverType, target = "1")
        else -> error("release must be 0.3.0 or 0.4.0")
      }
      val accounts = SeedData.generate(count, seed)
      DatabaseSeeder.seed(fixtures, accounts)
      if (options["problems"] == "true") ProblemRows.seed(fixtures)
      Files.write(
        out,
        listOf("# name\tpassword\tmojangUuid\ttwoFactorSecret") +
          accounts.map {
            listOf(it.username, it.password ?: "", it.mojangUuid ?: "", it.twoFactorSecret ?: "")
              .joinToString("\t")
          },
      )
      println(
        "Seeded ${accounts.size} accounts (${accounts.count { it.premium }} premium) as NavAuth " +
          "$release${if (options["problems"] == "true") ", plus the problem rows" else ""}; " +
          "list in ${out.toAbsolutePath()}"
      )
    }
}
