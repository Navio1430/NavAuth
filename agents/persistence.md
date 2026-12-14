# Persistence

Accounts live in two tables accessed through JetBrains Exposed (DSL only); Flyway owns the schema.
Five databases are supported: H2 (file), SQLite, MySQL, MariaDB (through the MySQL driver) and
PostgreSQL. Servers upgrade with data in place, so every rule below protects existing installs.

## Where it lives

| Path | What |
| --- | --- |
| `common/infra/database/DatabaseManager.kt` | Hikari pool (`configureDataSource`, opens no connection), migrations (`migrate`), Exposed `Database` (`connectAndInit`); `connectExposed` / `exposedDatabaseConfig` (silent `sqlLogger`) in its companion |
| `common/infra/database/SchemaMigrations.kt` | Flyway setup and baseline rules, Java migrations (`javaMigrations`), the re-run of a failed version 3 or 4, `schemaVersion`, `tableExists`; used by the plugin and the tests |
| `common/infra/database/DatabaseDriverType.kt` | driver class, JDBC URL format, migration directory per driver |
| `common/infra/database/DatabaseConfig.kt` | section `databaseConfig` of `config.yml` (driver, pool, credentials, SSL) |
| `navauth-common/src/main/resources/migration/<h2\|mysql\|mariadb\|postgresql\|sqlite>/` | Flyway scripts: `V001_initial.sql` (the statements 0.3.0/OrmLite ran, verbatim), `V003_credentials_orphans.sql` |
| `common/infra/database/migration/V004SchemaConstraints.kt` | version 4, a Java migration for all five databases: account cleanup, then the constraints |
| `common/infra/database/integrity/` | `AccountIntegrity` (finds and resolves rows the constraints refuse), `IntegrityModel.kt` (counts, plan), `SchemaConstraints` (adds the constraints, `missing`), `PendingDatabaseChanges` (the admin's approval of version 4's row changes), `Jdbc` (plain JDBC with backticks, for migrations and the cleanup) |
| `common/infra/persistence/exposed/UsersTable.kt`, `CredentialsTable.kt`, `CredentialsBackupTable.kt` | table objects (`CredentialsBackupTable` = `navauth_credentials_orphans`, written only) |
| `common/infra/persistence/exposed/UuidVarchar.kt` | UUIDs as `VARCHAR(48)` text |
| `common/infra/persistence/impl/user/UserRepositoryImpl.kt`, `impl/credentials/UserCredentialsRepositoryImpl.kt` | repositories |
| `common/infra/persistence/impl/AccountKeyViolations.kt` | a refused duplicate name or Mojang UUID → domain error |
| `common/infra/persistence/impl/common/TransactionServiceImpl.kt` | `TransactionService.inTransaction` |
| `common/infra/persistence/mapper/*` | `ResultRow` → domain mapping |
| `common/module/DataPersistenceModule.kt` | Guice bindings (`UserRepository` and `UserCredentialsRepository` → the caching repositories); provides the Exposed `Database` |
| `common/infra/cache/*` | the database read cache in front of both repositories ([caching-and-redis.md](caching-and-redis.md#database-read-cache)) |

## Schema

| Table | Columns |
| --- | --- |
| `navauth_users` | `uuid` PK, `mojang_uuid` (null = cracked; `UNIQUE`), `username`, `username_lowercase` (`UNIQUE`), `credentials_required` |
| `navauth_credentials` | `uuid` PK (the user's; foreign key to `navauth_users.uuid`, `ON DELETE NO ACTION`), `passwordHash`, `algo` (`HashingAlgorithm` name), `twoFactorSecret` |
| `navauth_credentials_orphans` | credentials rows the account cleanup took out (V003): `id`, `uuid`, `passwordHash`, `algo`, `twoFactorSecret` (as they were), `reason`, `moved_at` (epoch ms); NavAuth reads it only to copy it in the `NAVAUTH` migration |
| `navauth_users_sessions` | only on installs from 0.3.0 or older: the player session log (`uuid`, `joined_at`, `left_at`, `ip`; no PK); unused |
| `navauth_flyway_schema_history` | Flyway's history |

V001 is, per dialect, **exactly the statements 0.3.0 (OrmLite 6.1) ran** on an empty database for
`navauth_users` and `navauth_credentials`, so these tables are the same on fresh and upgraded
installs, down to key and index names. OrmLite enforced nothing beyond the primary keys; version 4
adds the rules the code relies on:

| Constraint | Name |
| --- | --- |
| unique `username_lowercase` (replaces the plain index) | `navauth_users_username_lowercase_idx` |
| unique `mojang_uuid`, several NULLs allowed on all five databases (replaces the plain index) | `navauth_users_mojang_uuid_idx` |
| foreign key credentials → account, `ON DELETE NO ACTION` (an account with credentials cannot be deleted) | `navauth_credentials_user_fk` |
| `CHECK`: a password has its algorithm and the reverse | `navauth_credentials_password_algo_chk` |
| `CHECK`: a row holds a password or a 2FA secret | `navauth_credentials_not_empty_chk` |

Version 2 is not used, and **no V002 can be added once a database has applied version 3**: Flyway
refuses to start on a database that has a higher version applied and a lower one missing. A new
migration takes the next number above the highest one.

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
  never limit them to `MARIADB`. `DatabaseManager.connectionProperties` adds per driver:
  SQLite `foreign_keys=true` (SQLite enforces foreign keys only on connections that turn them on)
  and `transaction_mode=IMMEDIATE` (every transaction takes the write lock at `BEGIN` and waits up
  to the driver's busy timeout, 3 s, while another connection holds it: see Traps),
  PostgreSQL `logServerErrorDetail=false` (otherwise a refused row's error message, and so the log,
  carries the whole row, hash and 2FA secret included). The repository test pools (`TestBackend`)
  and the seeder use the same map.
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
  with other plugins, is baselined at 0 so V001 runs. A schema with `navauth_users` but without
  `navauth_credentials` stops the startup before anything is migrated; after migrating, both must
  exist or startup fails.
- **Java migrations:** version 4 is a Kotlin class registered with `javaMigrations(...)` (no
  classpath scanning, so the shaded jar needs nothing extra). Its history row stores the class
  name, and Flyway compares its description and checksum (a constant in the class) at every start:
  never rename or move `V004SchemaConstraints` or change those values (its constructor argument,
  the approved plan id, is not part of either). A database that ran version 4 never runs it again,
  so a later change to the cleanup reaches only databases that have not run it yet.
- **A failed version 3 or 4 runs again:** MySQL, MariaDB and H2 commit each DDL statement, so a
  start that fails half way leaves part of the migration applied and Flyway records it as failed
  (it then refuses to start). `SchemaMigrations.resumeFailedMigrations` deletes the failed history
  rows of these versions (`RESUMABLE_VERSIONS`) before migrating, with a warning; every step of
  both checks what exists first. PostgreSQL and SQLite roll the whole migration back instead.
- **Version 4 (`SchemaConstraints.apply`):** first `checkPossible` stops with a message naming the
  fix, before anything is changed, where a later step would fail on every start (MySQL/MariaDB
  commit the cleanup at the first `ALTER TABLE`): a MySQL/MariaDB `navauth_users` that cannot index
  a whole `username_lowercase` (`VARCHAR(255)`, 1020 bytes in `utf8mb4`; InnoDB `COMPACT` or
  `REDUNDANT` row format or `innodb_large_prefix` off: 767 bytes, the defaults of MySQL 5.6 and
  MariaDB 10.1; MyISAM: 1000), and on SQLite another table with a foreign key to
  `navauth_credentials` (dropping it would delete or refuse that table's rows). Then the account
  cleanup below, then the unique indexes (MySQL/MariaDB: one `ALTER TABLE` drops and adds both, one
  table copy), then the foreign key and the `CHECK`s (MySQL/MariaDB: one `ALTER TABLE`; H2 and
  PostgreSQL: one per constraint; SQLite: `navauth_credentials` is created again with them, filled
  with `INSERT ... SELECT`, the old table dropped and the new one renamed, SQLite's documented way;
  the table's own indexes and triggers are created again from their SQL in `sqlite_master`, and the
  rename runs with `legacy_alter_table` on, so views and other tables' triggers that name the table
  are not checked against the dropped one and find the new one by name). MySQL before 8.0.16 and
  MariaDB before 10.2.1 accept `CHECK` and ignore it: there only the foreign key is added, with a
  warning.
- **Approval before version 4 (`PendingDatabaseChanges`):** version 4 changes existing rows, so
  the admin approves them first, once. `SchemaMigrations.migrate` with an `approval` (always from
  `DatabaseManager.migrate`, the plugin's path; tests pass none and version 4 then applies any plan)
  does, while version 4 is pending: migrate to target 3, run `AccountIntegrity.plan` in a rolled
  back transaction, then `requireApproval(plan)`:
  - empty plan: go on (a leftover file is deleted; accounts without a usable password are logged);
  - otherwise the file `plugins/navauth/pending-database-changes.yml` must hold `approve: true` and
    the `planId` of this plan (first 8 bytes of SHA-256 over `plan.changes()` and the
    `withoutLogin`/`twoFactorOnly` lists), or it is (re)written with `approve: false` and
    `DatabaseChangesNotApprovedException` stops the startup. Nothing has changed then: the schema
    is at version 3 and Flyway recorded no failure.
  - approved: the rest is migrated with `V004SchemaConstraints(approvedPlan)`, which plans again in
    its own transaction and throws before any change when the id differs (another proxy wrote in
    between); after it the file is renamed `database-changes-applied-<yyyyMMdd-HHmmss>.yml` (`-2`, `-3`… when that name exists); a failed write can leave a harmless `.tmp` file.
  - version 4 already applied (by another proxy): a leftover file is deleted; no check runs.
  The file is written to a temporary file and moved (owner-only permissions where POSIX), lists
  are written as double-quoted lines (`quote`, JSON escapes: stored names may hold any character)
  and read back with SnakeYAML's `SafeConstructor`; an unreadable file counts as not approved and is
  written again. It names accounts by uuid and name only. `NavAuthVelocity` logs the exception's
  message without a stack trace and shuts the proxy down. After version 4 nothing checks the rows
  again on startup.
- **Flyway class loader:** `Flyway.configure(SchemaMigrations::class.java.classLoader)`. Velocity's
  context class loader cannot see the plugin jar; with it Flyway finds no scripts.
- **Transactions:** repositories open `transaction(database)` themselves; work spanning
  repositories goes through `TransactionService.inTransaction` (nested Exposed transactions join
  the outer one). Exposed retries are off (`defaultMaxAttempts = 1`): a block never runs twice.
- **Lookups:** `findByUsernameIgnoreCase` compares `username_lowercase` with
  `username.lowercase()`. The unique keys make duplicates impossible from version 4 on, but every
  lookup still orders by `uuid` and takes the first row, logging a warning that names the
  duplicates (an older NavAuth after a rollback, a MySQL that ignores `CHECK`). `findByExactUsername`
  queries the lowercase column and filters the exact spelling in Kotlin.
- **Read cache:** the bound repositories are `CachingUserRepository` and
  `CachingUserCredentialsRepository`. Only their `...Cached` reads may answer from memory; every
  other read queries the database, and every write reports the account after commit
  ([caching-and-redis.md](caching-and-redis.md#database-read-cache)).
- **Writes, no upsert:** MySQL/MariaDB run an upsert as `INSERT ... ON DUPLICATE KEY UPDATE`, which
  fires on **any** unique key: with the unique name index, saving account B under a name A holds
  would overwrite A's row. So:
  - `UserRepository.insert` creates an account and fails when the uuid exists;
    `UserRepository.update` changes the account with that uuid and fails
    (`IllegalStateException`) when there is none. Neither ever touches another row.
  - `UserCredentialsRepository.insert` creates a row; `save` updates the row of that uuid and
    inserts it when none matched, in one transaction; a concurrent insert fails on the primary key.
    On MySQL/MariaDB it reads first (a plain `SELECT`): an `UPDATE` that finds nothing takes a gap
    lock (see Traps). Elsewhere it updates first (written before SQLite transactions took the write
    lock at `BEGIN`; harmless now).
  - `UserCredentialsRepository.replacePasswordIfUnchanged` (rehash on login) is a conditional
    `UPDATE` (`uuid`, `passwordHash` and `algo` in the `WHERE`), so a password changed meanwhile
    is never overwritten ([accounts.md](accounts.md#rehash-on-login)). On MySQL/MariaDB its
    `passwordHash = ?` compares without letter case (collation, see Traps); two hashes with
    random salts never differ only in case.
  - Both user writes turn a violated key into the error of the check before the write:
    `UsernameAlreadyTakenException` (name in any letter case; on insert also the uuid) or
    `MojangAccountAlreadyLinkedException` (`mapAccountKeyViolations`). The violation is recognised
    by code, never by message (`isDuplicateKey`: SQLState `23505` on H2 and PostgreSQL, vendor code
    1062/1586 with SQLState `23xxx` on MySQL/MariaDB, extended result code
    `SQLITE_CONSTRAINT_UNIQUE`/`_PRIMARYKEY` on SQLite); which key collided is then looked up
    (another account with the name, the uuid on insert, the Mojang UUID). Exposed has rolled the
    failed transaction back by then, an enclosing one too (it shares the connection), so the lookup
    sees committed rows on every database (PostgreSQL aborts a transaction on an error, MySQL reads
    a snapshot under REPEATABLE READ); the databases wait for a concurrent writer of the same key
    before reporting the violation, so its row is committed. No holder found: the error passes
    unchanged. `/premium` and `/forcepremium` answer the Mojang error with their "already linked"
    message. Credentials violations (no account, `CHECK`) stay database errors: the domain model
    cannot build such a row.

## Account cleanup (`AccountIntegrity`)

One rule set, used by version 4 before it adds the constraints (after the admin's approval, see
above) and by the `NAVAUTH` copy on the way ([migrators.md](migrators.md)); the tests reach it
through `DatabaseIntegrityService` (test sources). `plan` only reads; `apply` changes the
rows in the caller's transaction.

- **Mojang UUID on several accounts** (resolved first): the lowest `uuid` keeps it; the others become
  cracked accounts (`mojang_uuid` NULL, `credentials_required` true) on a placeholder name.
- **Account rows without a `uuid`** (SQLite only: its text primary key is nullable) are told apart
  by `rowid`, sort after every account with a uuid and so never keep a name or Mojang UUID one of
  those shares; rows that all lack a uuid keep the lowest `rowid`. Their placeholder is
  `~rowid<n>`; `PlannedRename.uuid` is null and `rowId` set. Nobody can log in to such a row.
- **Name on several accounts** (`username_lowercase`, among the rows left): the lowest `uuid` keeps
  it; the others move to a placeholder name and keep their Mojang UUID.
- **Placeholder names:** `~` + the first 15 hex digits of the account uuid (16 characters, a valid
  Minecraft name length; `~` cannot be a Minecraft name, so no player owns it). Taken → `~` + all 32
  hex digits, then `~<32 hex>~<n>`. Checked against the database and against the plan.
- **Credentials:** a row without an account is moved (reason `orphan`); a password without its
  algorithm loses the password (`password_without_algorithm`; the whole row goes when nothing is
  left); an algorithm without a password loses the algorithm (`algorithm_without_password`); a row
  with neither password nor 2FA is moved (`empty`). **Every row touched is first copied, byte for
  byte, to `navauth_credentials_orphans`** with the reason. Nothing is deleted without a copy.
- **Premium accounts left without credentials** that still require them log in automatically again
  (`credentials_required` false), as `/premium` leaves them.
- **Accounts nobody can log in to** (cracked, no usable password or 2FA, also those the cleanup made
  cracked: `withoutLogin`) and **cracked accounts with 2FA but no usable password** (a premium
  account with 2FA made cracked, a password cleared for lack of its algorithm, or such a row as it
  was: `twoFactorOnly`; a 2FA code alone logs in to them) are listed for the admin
  (`/forcesetpassword`), never changed. A premium account with 2FA alone is normal: Mojang verifies
  the player first.
- `apply` guards every statement with the values the plan saw (`WHERE uuid = ? AND username = ?`,
  the credentials conditions again), so a row that changed in between is skipped with a warning
  instead of being overwritten. Each change is logged (`Account fix: ...`) with uuids and names,
  never hashes or secrets; the SQL never reads them either (only `IS NULL` flags).
- The fix runs in one transaction and then calls `DatabaseReadCache.changedAll()`; version 4 runs
  before the cache exists. On SQLite the transaction holds the write lock from `BEGIN`
  (`transaction_mode=IMMEDIATE`), so another connection's write cannot slip in between the plan and
  `apply`.

## Rules

- **Flyway owns the schema.** Nothing creates or alters tables outside Flyway (`SchemaUtils` only in
  tests).
- A schema change adds the same version to **all five** dialect directories
  (`V005_<description>.sql`, separator `_`), or one Java migration for all of them, registered in
  `SchemaMigrations.flyway`. A new version is higher than every released one (no V002, see Schema).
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
- Migrations must succeed on real, imperfect data (an older NavAuth may have written rows the
  constraints refuse). Set-based SQL only, never a loop over users; networks have hundreds of
  thousands of rows (the account cleanup loops only over the rows it changes).
- **Every write respects the constraints:** create the account before its credentials, never
  write a credentials row that has neither password nor 2FA (delete it instead), never a password
  without its algorithm. A data migration that would leave such rows (for example taking passwords
  away) must remove the row, not null its columns.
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
  (`String.lowercase()`, locale-independent): the unique index compares exactly that column.
- Constraint and index names are fixed (`SchemaConstraints`): the error mapping, `missing()` and the
  re-run find them by name.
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
  first row; a NULL there nulls that column for every later row. NavAuth no longer upserts;
  `batchInsert` (plain `INSERT` batches) is not affected.
- **SQLite write locks:** in a default (deferred) SQLite transaction, a connection that read first
  cannot wait for the write lock another connection holds: SQLite answers `SQLITE_BUSY` at once
  instead of using the busy timeout (two writes to one account at once, such as a password change
  during a login rehash). NavAuth's pools therefore set `transaction_mode=IMMEDIATE`: every
  transaction, reads included, takes the write lock at `BEGIN`, so SQLite runs NavAuth's
  transactions one at a time and a waiting one fails only after 3 s. Keep transactions short on
  SQLite; the migrators' source pools (another plugin's SQLite file) get the same setting, so a
  running plugin cannot write that file while a migration reads it
  (`ConcurrentWriteTests` on all five databases).
- **SQLite foreign keys** are enforced only on connections with `foreign_keys` on. NavAuth's pool
  turns it on; another tool (an SQLite browser, a web panel) can still write credentials without an
  account. Lookups tolerate such rows; nothing reports them after version 4. `CHECK`s are always
  enforced.
- **SQLite account rows with a NULL `uuid`** (possible: the text primary key is nullable): `uuid <>`
  comparisons are NULL for them, so the cleanup compares `rowid` on SQLite. The foreign key ignores
  NULL child keys and `navauth_credentials.uuid` is `NOT NULL` since version 4.
- **`REPLACE INTO` (MySQL/MariaDB) and `INSERT OR REPLACE` (SQLite)** delete every row that holds
  the same primary key or unique key, then insert. With the unique name and Mojang UUID keys such a
  statement written by an admin or a panel would delete *another* account; the foreign key is
  `NO ACTION` so it fails instead when that account has credentials (a cascade would have deleted
  them without a copy). SQLite checks `NO ACTION` at the end of the statement, so an
  `INSERT OR REPLACE` of the same uuid succeeds and keeps the credentials; MySQL/MariaDB refuse it.
  PostgreSQL and H2 have no such statement (`ON CONFLICT`/`MERGE` update in place).
- **MySQL/MariaDB `ALTER TABLE`** copies the table and blocks writes to it while it runs (the unique
  indexes on `navauth_users`, the foreign key and `CHECK`s on `navauth_credentials`): seconds per
  hundred thousand rows. The foreign key also needs the `REFERENCES` privilege and identical column
  types and character sets on both tables (true for NavAuth's own tables; a hand-made copy may
  differ).
- **H2 in the shaded jar** is relocated (`pl.spcode.navauth.lib.org.h2`), and H2 files store class
  names of that package: a file written by a plain H2 (a tool, a test) cannot be opened by the
  plugin and the reverse (`ClassNotFoundException: org.h2.mvstore.db...`). H2 reads its error
  messages from `org/h2/util/data.zip` by a path the relocation rewrites; the build writes that zip
  with relocated entries (`buildSrc/.../RelocatedH2DataTransformer`), without it every message is
  `(Message 23505 not found) [23505-240]`. **Never decide anything by a driver's message text**:
  it differs by database, version and server language. Use SQLState and vendor codes.
- **MySQL/MariaDB collation** is case-insensitive (usually accent-insensitive too): `username = ?`
  also matches other letter cases, and the unique index on `username_lowercase` refuses names that
  differ only in accents (possible only with a non-default `usernamePattern`).
- **MySQL/MariaDB DDL auto-commits** (H2 too): a failed script leaves half its changes; keep each
  statement safe to re-run or one change per script, and add the version to `RESUMABLE_VERSIONS`
  only when every step checks what exists first. **SQLite** has limited `ALTER TABLE`:
  create-copy-swap.
- **MySQL/MariaDB updates** cannot subquery the table being updated; subquery the other table.
- **MySQL/MariaDB gap locks:** under REPEATABLE READ (InnoDB's default; READ COMMITTED mostly
  skips them) a `DELETE` or locking read that finds no row locks the gap where the row would be
  (in an empty table: the whole index). Gap locks do not block each other, but an `INSERT` into
  the gap needs an insert-intention lock, which conflicts with the other transaction's gap lock:
  two transactions that each delete a missing row and then insert deadlock, and one is rolled back
  (NavAuth does not retry: `defaultMaxAttempts = 1`). `UserCredentialsRepositoryImpl.deleteByUser`
  (used when registering) and `save` therefore check with a plain `SELECT` (a non-locking read)
  first and change only an existing row, which on the primary key takes only a record lock. Two
  registrations of the same uuid cannot race there: the `navauth_users` primary key fails the second
  one first. Tests: D25, D61.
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
reads through the `...Cached` methods (`CachedReadRepositories.kt`); the `Upgraded…RepositoryTests`
run them on a database upgraded from the 0.3.0 schema with problem rows
(`AbstractRepositoryIntegrationTest.prepareSchema`).
A new migration gets an upgrade test from the previous schema with data, the OrmLite schema
included (`SchemaMigrationTests`, `H2OrmLiteUpgradeTests`, `SchemaConstraintsTests`).
`ProblemRows` seeds every kind of row the constraints refuse and asserts how the cleanup resolves
them (`AccountIntegrityTests`, `SchemaConstraintsTests`, the `NAVAUTH` copy tests);
`SchemaMigrations.migrate(..., target = "3")` builds an older release's schema. See
[../TESTING.md](../TESTING.md) section D.

**Seeded accounts** (`navauth-common/src/test/kotlin/seed/`): `SeedData.generate(count, seed)`
makes a deterministic mix of fake accounts (premium with and without a password, cracked with
BCRYPT, ARGON2, SHA512 and LibreLogin SHA512 hashes, 2FA), with names unique ignoring case;
premium accounts get a random Mojang UUID as their uuid, cracked ones their offline UUID. The
names and UUIDs are made up: tests answer premium lookups with `FakeProfileService` and never ask
Mojang. `DatabaseSeeder` writes them with plain JDBC into a 0.3.0 or 0.4.0 schema and
`assertIntact` checks every row and password afterwards; `SeededUpgradeTests` upgrades seeded
databases on all five backends, with and without `ProblemRows` next to them. The `seedDatabase`
task fills an empty database the same way for a playtest and writes a TSV of names, passwords,
Mojang UUIDs and 2FA secrets (test data only; keep the file out of the repository).

## Related

[accounts.md](accounts.md) · [migrators.md](migrators.md) · [build-and-release.md](build-and-release.md) ·
[security.md](security.md)
