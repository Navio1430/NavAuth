# Persistence

Accounts live in two tables accessed through JetBrains Exposed (DSL only); Flyway owns the schema.
Five databases are supported: H2 (file), SQLite, MySQL, MariaDB (through the MySQL driver) and
PostgreSQL. Servers upgrade with data in place, so every rule below protects existing installs.

## Where it lives

| Path | What |
| --- | --- |
| `common/infra/database/DatabaseManager.kt` | Hikari pool (`configureDataSource`, opens no connection), migrations (`migrate`), Exposed `Database` (`connectAndInit`); `connectExposed` / `exposedDatabaseConfig` (silent `sqlLogger`) in its companion |
| `common/infra/database/SchemaMigrations.kt` | Flyway setup and baseline rules, `schemaVersion`, `tableExists`; used by the plugin and the tests |
| `common/infra/database/DatabaseDriverType.kt` | driver class, JDBC URL format, migration directory per driver |
| `common/infra/database/DatabaseConfig.kt` | `database.yml` (driver, pool, credentials, SSL) |
| `navauth-common/src/main/resources/migration/<h2\|mysql\|mariadb\|postgresql\|sqlite>/` | Flyway scripts, `V001_initial.sql` (the statements 0.3.0/OrmLite ran, verbatim) |
| `common/infra/persistence/exposed/UsersTable.kt`, `CredentialsTable.kt` | table objects |
| `common/infra/persistence/exposed/UuidVarchar.kt`, `DialectSupport.kt` | UUIDs as `VARCHAR(48)` text; `isMysqlFamily()` for upserts |
| `common/infra/persistence/impl/user/UserRepositoryImpl.kt`, `impl/credentials/UserCredentialsRepositoryImpl.kt` | repositories |
| `common/infra/persistence/impl/common/TransactionServiceImpl.kt` | `TransactionService.inTransaction` |
| `common/infra/persistence/mapper/*` | `ResultRow` → domain mapping |
| `common/module/DataPersistenceModule.kt` | Guice bindings (`UserRepository` and `UserCredentialsRepository` → the caching repositories); provides the Exposed `Database` |
| `common/infra/cache/*` | the database read cache in front of both repositories ([caching-and-redis.md](caching-and-redis.md#database-read-cache)) |

## Schema

| Table | Columns |
| --- | --- |
| `navauth_users` | `uuid` PK, `mojang_uuid` (null = cracked), `username`, `username_lowercase`, `credentials_required` |
| `navauth_credentials` | `uuid` PK (the user's), `passwordHash`, `algo` (`HashingAlgorithm` name), `twoFactorSecret` |
| `navauth_users_sessions` | only on installs from 0.3.0 or older: the player session log (`uuid`, `joined_at`, `left_at`, `ip`; no PK); unused |
| `navauth_flyway_schema_history` | Flyway's history |

V001 is, per dialect, **exactly the statements 0.3.0 (OrmLite 6.1) ran** on an empty database for
`navauth_users` and `navauth_credentials`, so these tables are the same on fresh and upgraded
installs, down to key and index names. There are no `UNIQUE` constraints on `username_lowercase` or
`mojang_uuid` and no foreign key from credentials to users (inherited from OrmLite).

V001 does not create 0.3.0's player session log `navauth_users_sessions` (owner's decision).
Installs from 0.3.0 keep it with its rows (IP addresses); NavAuth never reads or writes it, and
removing it there is the admin's decision or a later migration's. A fresh install gets it only
when it is rolled back to 0.3.0, which creates it (`SchemaMigrationTests`, `H2OrmLiteUpgradeTests`).
So a later migration touching it must expect it to be missing (`DROP TABLE IF EXISTS`).

## How it works

- **Startup:** `configureDataSource` sets up the Hikari pool without opening a connection; only
  `MYSQL` and `MARIADB` get Connector/J settings (statement cache, server-side prepared statements,
  `useInformationSchema=false`, which is the driver's default and keeps it from reading keywords
  from `information_schema`, laid out differently on MariaDB 11.4+; the tests pass on MariaDB 11.4
  without it). All five are names only Connector/J knows (PostgreSQL's driver has its own statement
  cache), so other driver types do not get them. A MariaDB server may be configured as `MYSQL`, so
  never limit them to `MARIADB`.
  `DatabaseManager.migrate` runs Flyway; then the Exposed `Database` is created. Repositories may be
  resolved only after that.
- **Flyway connections:** Flyway holds two connections at once on H2 and PostgreSQL, and
  `SchemaMigrations.schemaVersion` (Flyway `info()`) needs two as well. `DatabaseManager.migrate`
  runs on the plugin pool when `poolSize` is at least 2; below that it opens its own short-lived
  pool of 2 connections (copied from the plugin pool's settings) and closes it afterwards. The
  plugin pool is opened first and keeps the configured size, so an in-memory database survives the
  migration pool.
- **Baseline:** without a history table, a schema that has `navauth_users` is an OrmLite install
  and is baselined at version 1 (V001 skipped, nothing changed); any other schema, empty or shared
  with other plugins, is baselined at 0 so V001 runs. After migrating, `navauth_users` and
  `navauth_credentials` must exist or startup fails.
- **Flyway class loader:** `Flyway.configure(SchemaMigrations::class.java.classLoader)`. Velocity's
  context class loader cannot see the plugin jar; with it Flyway finds no scripts.
- **Transactions:** repositories open `transaction(database)` themselves; work spanning
  repositories goes through `TransactionService.inTransaction` (nested Exposed transactions join
  the outer one). Exposed retries are off (`defaultMaxAttempts = 1`): a block never runs twice.
- **Lookups:** `findByUsernameIgnoreCase` compares `username_lowercase` with
  `username.lowercase()`. Duplicates are expected: every lookup orders by `uuid` and takes the first
  row, logging a warning that names the duplicates. `findByExactUsername` queries the lowercase
  column and filters the exact spelling in Kotlin.
- **Read cache:** the bound repositories are `CachingUserRepository` and
  `CachingUserCredentialsRepository`. Only their `...Cached` reads may answer from memory; every
  other read queries the database, and every write reports the account after commit
  ([caching-and-redis.md](caching-and-redis.md#database-read-cache)).
- **Writes:** `save` is an upsert by `uuid` (MySQL/MariaDB `ON DUPLICATE KEY UPDATE` without key
  columns, others `ON CONFLICT (uuid)`) and serves changes to existing accounts. `insert`
  (`UserRepository`, `UserCredentialsRepository`) creates a row and fails when the uuid exists; it
  never changes an existing row.

## Rules

- **Flyway owns the schema.** Nothing creates or alters tables outside Flyway (`SchemaUtils` only in
  tests).
- A schema change adds the same version to **all five** dialect directories
  (`V002_<description>.sql`, separator `_`).
- **`mysql/` and `mariadb/` hold identical scripts**, comments included: an install may switch
  between the `MYSQL` and `MARIADB` driver types (both talk to the same server), and Flyway refuses
  to start when an applied script's checksum differs. SQL that must differ between the two goes into
  a Java migration that checks the server. `MigrationScriptsTests` enforces it.
- **A released migration is never edited, renamed or deleted** (checksums are validated at startup;
  a mismatch stops every server that ran it).
- **V001 stays exactly 0.3.0's DDL for the account tables** (upgraded installs skip it, so any
  difference splits fresh and upgraded installs). Every schema change, even one that only "fixes"
  V001, is a new version.
- **Expand, then contract:** add in one release, drop or rename only in a later one, once no
  released code reads it. Never drop or rewrite data (`DROP`, destructive `UPDATE`, new
  `UNIQUE`/`NOT NULL` on existing columns) without the owner's decision and an upgrade note.
- Migrations must succeed on real, imperfect data (duplicates exist). Set-based SQL only, never a
  loop over users; networks have hundreds of thousands of rows.
- A new table or column declares `NOT NULL`, `UNIQUE`, foreign keys and `CHECK` from its first
  migration. Tightening an existing column takes two releases: report and clean up offending rows,
  then add the constraint in a migration that resolves leftovers without deleting rows.
- Table and column names are a public contract (web panels read `navauth_users`).
- A failed migration stops the proxy; never run on a half-migrated schema. The changelog says
  whether a release can be rolled back after its migrations ran.
- Open every Exposed `Database` with `DatabaseManager.connectExposed` (plugin, migration sources,
  tests). Exposed DSL only, no DAO entities. Transactions contain database work only: no HTTP,
  hashing or player messages inside.
- `exposedDatabaseConfig` sets a silent `sqlLogger`: Exposed never logs statements, because its
  default logger prints every bound value. Do not add Exposed's default or stdout logger.
- Keep lookups tolerant of duplicate rows and keep `username_lowercase` normalisation identical
  (`String.lowercase()`, locale-independent).
- **Account writes go through `UserRepository` / `UserCredentialsRepository`** (the bound ones),
  so the read caches of every proxy drop the old copy. Code that writes the tables another way
  calls `DatabaseReadCache.changedAll()` when it is done (`MigrationManager` does).
- When replacing a persistence call, keep its edge-case semantics (duplicates, nulls, empty
  strings) or record the difference as a breaking change.

## Traps

- **H2 identifier case:** OrmLite created every H2 name upper case (`NAVAUTH_USERS.PASSWORDHASH`,
  `NAVAUTH_USERS_USERNAME_IDX`, primary keys named by H2): H2 reads its backticks like unquoted
  names. Exposed quotes lower case, so the H2 URLs add `CASE_INSENSITIVE_IDENTIFIERS=TRUE` (the
  tests use the same URL); without it every query fails. **Never use double quotes in an H2
  script:** a quoted lower-case V001 made 0.3.0 create a second, empty set of upper-case tables
  after a rollback, and H2 then refused to open the file with case-insensitive identifiers. Tests
  D19, D22.
- **Names a later migration may meet** (all from 0.3.0, identical on fresh and upgraded installs;
  `navauth_users_sessions` and its indexes only on installs from 0.3.0 or after a rollback):
  PostgreSQL primary keys `navauth_users_pkey` / `navauth_credentials_pkey`; MySQL/MariaDB
  `PRIMARY`; H2 `CONSTRAINT_<n>` (generated, differs per database: never name it); indexes
  `navauth_users_<column>_idx`. On SQLite `uuid` is nullable (text primary key without `NOT NULL`).
- **H2 `batchUpsert`:** Exposed's `MERGE ... USING (VALUES ...)` types each column from the batch's
  first row; a NULL there nulls that column for every later row. Upsert row by row on H2.
- **MySQL/MariaDB collation** is case-insensitive: `username = ?` also matches other letter cases.
- **MySQL/MariaDB DDL auto-commits:** a failed script leaves half its changes; keep each statement
  safe to re-run or one change per script. **SQLite** has limited `ALTER TABLE`: create-copy-swap.
- **MySQL/MariaDB updates** cannot subquery the table being updated; subquery the other table.
- **MySQL/MariaDB gap locks:** under REPEATABLE READ (InnoDB's default; READ COMMITTED mostly
  skips them) a `DELETE` or locking read that finds no row locks the gap where the row would be
  (in an empty table: the whole index). Gap locks do not block each other, but an `INSERT` into
  the gap needs an insert-intention lock, which conflicts with the other transaction's gap lock:
  two transactions that each delete a missing row and then insert deadlock, and one is rolled back
  (NavAuth does not retry: `defaultMaxAttempts = 1`). `UserCredentialsRepositoryImpl.deleteByUser`
  (used when registering) therefore checks with a plain `SELECT` (a non-locking read) and deletes
  only an existing row, which on the primary key takes only a record lock. Two registrations of
  the same uuid cannot race there: the `navauth_users` primary key fails the second one first.
  Test: D25.
- **MySQL 8 without TLS** needs the server's public key on a user's first login after a server
  start (`caching_sha2_password`); `ssl: false` therefore adds `allowPublicKeyRetrieval=true`
  (`DatabaseDriverType.mysqlUrlParams`). Tests only see the failure after `FLUSH PRIVILEGES`: the
  container's startup check caches the login (`MySqlWithoutTlsTests`).
- UUIDs are text; a UUID typed in upper case by hand is not found on PostgreSQL, H2 or SQLite.
- **Booleans** (`credentials_required`) are `BOOLEAN` on H2 and PostgreSQL, `TINYINT(1)` on
  MySQL/MariaDB and integers 0/1 in a `BOOLEAN` column on SQLite. A script compares and writes them
  as `TRUE`/`FALSE` only where the dialect reads those as the stored values.

## Testing

Repository and schema tests run on all five backends: one subclass per backend in
`integration/database/RepositoryIntegrationTestBackends.kt` (Docker classes skip without Docker).
The `Cached…RepositoryTests` classes run the repository tests again behind the read cache, with
reads through the `...Cached` methods (`CachedReadRepositories.kt`).
A new migration gets an upgrade test from the previous schema with data, the OrmLite schema
included (`SchemaMigrationTests`, `H2OrmLiteUpgradeTests`). See [../TESTING.md](../TESTING.md)
section D.

## Related

[accounts.md](accounts.md) · [migrators.md](migrators.md) · [build-and-release.md](build-and-release.md) ·
[security.md](security.md)
