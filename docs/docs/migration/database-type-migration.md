# Migrate database type

If you've encountered any problems with your current database type, or you want to scale up,
then you can move NavAuth to another database type (for example from H2 to PostgreSQL or MySQL).
It works the same as [migrating from other plugins](./migration.html), with the migrated plugin type
`NAVAUTH`: your `migration.yml` config has the current database and `databaseConfig` in your
`config.yml` has the new one.

## How to migrate the database type?

> [!CAUTION]
> DO NOT LET PLAYERS ON THE SERVER BEFORE SUCCESSFUL MIGRATION!

1. Stop the proxy and back up your current database.
2. In `migration.yml`, set `originPluginType: NAVAUTH` and set `sourceDatabaseConfig` to your
   current database: copy the settings of `databaseConfig` (in `config.yml`) under it. NavAuth reads
   `migration.yml` only when it starts, so edit it while the proxy is stopped.
3. In `databaseConfig` of `config.yml`, set the new, empty database.
4. Start the proxy. NavAuth creates its tables in the new database.
5. Before any player joins, run [/migration start](/general/commands.html#migration-start) in the
   console and wait for `Migrated successfully!`. The log shows how many accounts were copied.

Every account is copied with its password, 2FA secret and premium status, so players log in as
before. The backup copies in `navauth_credentials_orphans` are copied too. The old player session
log (`navauth_users_sessions`) is not copied. The old database is not changed: keep it as a backup.

The new database refuses two accounts with one name or one Mojang UUID, and broken credentials
rows ([Rules the database enforces](/general/database#rules-the-database-enforces)). If the old
database has such rows, the copy resolves them on the way exactly as the
[database upgrade](/general/database#approving-database-changes) does and logs each change; the old database keeps
them as they are.

MySQL and MariaDB usually compare names without accents (`é` equals `e`). If your
`usernamePattern` lets in names that differ only that way, a copy into MySQL or MariaDB can fail
on two such accounts even though the old database holds them apart, and nothing is written. Rename
one of them with [/migrateuser](/general/commands.html#migrateuser) while the proxy still uses the
old database, then run the copy again. With the default pattern this cannot happen.

> [!WARNING]
> The migration copies only into an empty database. If the new database already has NavAuth
> accounts (a second run, or players joined it), `/migration start` stops with
> `Migration failed: The database in databaseConfig of config.yml already has NavAuth accounts...` and changes
> nothing. Empty `navauth_users` and `navauth_credentials` there, or point `databaseConfig` at a new
> database, and run it again. If a copy fails half way, nothing is written to the new database:
> fix the cause and run it again.
