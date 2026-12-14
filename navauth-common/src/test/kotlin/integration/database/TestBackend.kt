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

package integration.database

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import org.testcontainers.containers.JdbcDatabaseContainer
import org.testcontainers.mariadb.MariaDBContainer
import org.testcontainers.mysql.MySQLContainer
import org.testcontainers.postgresql.PostgreSQLContainer
import pl.spcode.navauth.common.infra.database.DatabaseConfig
import pl.spcode.navauth.common.infra.database.DatabaseDriverType
import pl.spcode.navauth.common.infra.database.DatabaseManager

enum class TestBackend(
  val driverType: DatabaseDriverType,
  val containerFactory: (() -> JdbcDatabaseContainer<*>)?,
  private val localJdbcUrlFactory: (() -> String)?,
  val localUser: String = "",
  val localPassword: String = "",
) {
  H2_MEM(
    DatabaseDriverType.H2_MEM,
    null,
    // the plugin's URL: H2's V001 creates upper-case names, as OrmLite did
    {
      DatabaseDriverType.H2_MEM.jdbcUrlFormat.format("navauth_it_${UUID.randomUUID()}") +
        ";DB_CLOSE_DELAY=-1"
    },
    localUser = "sa",
  ),
  SQLITE(
    DatabaseDriverType.SQLITE,
    null,
    { "jdbc:sqlite:${Files.createTempFile("navauth-it", ".db").toAbsolutePath()}" },
  ),
  MYSQL(
    DatabaseDriverType.MYSQL,
    {
      MySQLContainer("mysql:8.4")
        .withDatabaseName("navauth")
        .withUsername("test")
        .withPassword("test")
    },
    null,
  ),
  MARIADB(
    DatabaseDriverType.MARIADB,
    {
      NavAuthMariaDbContainer("mariadb:11.4")
        .withDatabaseName("navauth")
        .withUsername("test")
        .withPassword("test")
    },
    null,
  ),
  POSTGRESQL(
    DatabaseDriverType.POSTGRESQL,
    {
      PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("navauth")
        .withUsername("test")
        .withPassword("test")
    },
    null,
  );

  fun localJdbcUrl(): String =
    requireNotNull(localJdbcUrlFactory) { "No local JDBC URL for $name" }()
}

/**
 * NavAuth talks to MariaDB through the MySQL Connector/J driver (see [DatabaseDriverType.MARIADB]),
 * so the test container must expose a `jdbc:mysql://` URL and load the MySQL driver instead of the
 * default MariaDB client, which is not on the classpath.
 */
private class NavAuthMariaDbContainer(image: String) : MariaDBContainer(image) {
  override fun getDriverClassName(): String = DatabaseDriverType.MYSQL.driverClassName

  override fun getJdbcUrl(): String =
    "jdbc:mysql://$host:$firstMappedPort/$databaseName?sslMode=DISABLED"
}

/** A started backend (container, or in-process database) with a connection pool to it. */
class TestDatabase(val backend: TestBackend) : AutoCloseable {

  private val container: JdbcDatabaseContainer<*>? =
    backend.containerFactory?.invoke()?.also { it.start() }

  val dataSource: HikariDataSource =
    HikariDataSource(
      HikariConfig().apply {
        jdbcUrl = container?.jdbcUrl ?: backend.localJdbcUrl()
        username = container?.username ?: backend.localUser
        password = container?.password ?: backend.localPassword
        maximumPoolSize = 4
        driverClassName = backend.driverType.driverClassName
        addDataSourceProperty("useInformationSchema", "false")
        DatabaseManager.connectionProperties(backend.driverType).forEach { (key, value) ->
          addDataSourceProperty(key, value)
        }
      }
    )

  /**
   * Settings that point NavAuth's own
   * [DatabaseManager][pl.spcode.navauth.common.infra.database.DatabaseManager] at this backend: the
   * container's database, or a new H2 or SQLite file in [directory].
   */
  fun navAuthConfig(directory: Path): DatabaseConfig {
    val container =
      container
        ?: return TestDatabaseConfig(
          driverType =
            if (backend == TestBackend.SQLITE) DatabaseDriverType.SQLITE
            else DatabaseDriverType.H2_FILE,
          database = directory.resolve("navauth-${UUID.randomUUID()}").toString(),
          username = backend.localUser,
          password = backend.localPassword,
        )
    return TestDatabaseConfig(
      driverType = backend.driverType,
      database = container.databaseName,
      hostname = container.host,
      port = container.firstMappedPort,
      username = container.username,
      password = container.password,
    )
  }

  /** Runs [sql] as the root user with the `mysql` client inside the MySQL or MariaDB container. */
  fun runAsRoot(sql: String) {
    val container = requireNotNull(container) { "${backend.name} has no container" }
    val client = if (backend == TestBackend.MARIADB) "mariadb" else "mysql"
    val result = container.execInContainer(client, "-uroot", "-p${container.password}", "-e", sql)
    check(result.exitCode == 0) { "$sql failed: ${result.stderr}" }
  }

  override fun close() {
    dataSource.close()
    container?.stop()
  }
}

/** `databaseConfig` settings for NavAuth's own `DatabaseManager` in tests. */
class TestDatabaseConfig(
  driverType: DatabaseDriverType,
  database: String,
  hostname: String = "localhost",
  port: Int = 0,
  username: String = "",
  password: String = "",
  ssl: Boolean = false,
) : DatabaseConfig() {
  init {
    this.driverType = driverType
    this.database = database
    this.hostname = hostname
    this.port = port
    this.username = username
    this.password = password
    this.ssl = ssl
    poolSize = 2
    connectionTimeout = 10_000
  }
}
