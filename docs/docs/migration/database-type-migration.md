# Migrate database type

If you've encountered any problems with your current database type, or you want to scale up,
then you can move NavAuth to another database type (for example from H2 to PostgreSQL or MySQL).
It works the same as [migrating from other plugins](./migration.html), with the migrated plugin type
`NAVAUTH`: your `migration.yml` config has the current database and your `general.yml` config has
the new one.

## How to migrate the database type?

> [!CAUTION]
> DO NOT LET PLAYERS ON THE SERVER BEFORE SUCCESSFUL MIGRATION!

1. Stop the proxy and back up your current database.
2. In `migration.yml`, set `originPluginType: NAVAUTH` and set `sourceDatabaseConfig` to your
   current database: copy the `databaseConfig` section of `general.yml`. NavAuth reads
   `migration.yml` only when it starts, so edit it while the proxy is stopped.
3. In `general.yml`, set `databaseConfig` to the new, empty database.
4. Start the proxy. NavAuth creates its tables in the new database.
5. Before any player joins, run [/migration start](/general/commands.html#migration-start) in the
   console and wait for `Migrated successfully!`. The log shows how many accounts were copied.

Every account is copied with its password, 2FA secret and premium status, so players log in as
before. The old player session log (`navauth_users_sessions`) is not copied. The old database is
not changed: keep it as a backup.

> [!WARNING]
> Run the migration once, into an empty database. Running it again copies every account of the old
> database over the new one, so changes made in the new database since (a new password, a premium
> switch) are reverted. Accounts that exist only in the new database are kept.
