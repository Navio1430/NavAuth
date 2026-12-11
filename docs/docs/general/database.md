# Database

NavAuth stores accounts in H2 (file), SQLite, MySQL, MariaDB or PostgreSQL, configured in
`database.yml` ([config files](/configuration/config-files)). A MySQL or PostgreSQL database can be shared with other
plugins: NavAuth only touches its own tables.

## Tables

| Table | Content |
| --- | --- |
| `navauth_users` | one row per account: uuid, Mojang UUID (premium accounts), name, whether credentials are required |
| `navauth_credentials` | password hash and its algorithm, 2FA secret |
| `navauth_users_sessions` | only on databases created by NavAuth 0.3.0 or older: the player session log (join/leave times, IP addresses). NavAuth no longer reads or writes it, new installs do not get it, and an existing one keeps its old rows |
| `navauth_flyway_schema_history` | the schema version (see below) |

Web panels and scripts may read `navauth_users` directly. Its table and column names do not
change between minor releases.

## Schema migrations

NavAuth creates and upgrades its tables itself on startup with
[Flyway](https://documentation.red-gate.com/flyway). The applied versions are recorded in
`navauth_flyway_schema_history`:

- Do not edit or drop this table, and do not create or alter NavAuth's tables by hand.
- An install made before this table existed is recognised by `navauth_users` and recorded as
  version 1 on its first start, without changing any table or row.
- `MYSQL` and `MARIADB` use the same migrations, so a MySQL or MariaDB server can switch
  `driverType` between the two.
- If a migration fails, NavAuth stops the proxy instead of running on a half-migrated schema. Fix
  the cause shown in the log (or restore your backup) and start again.

## SSL

`ssl` in `database.yml` applies to MySQL, MariaDB and PostgreSQL. With `ssl: true` the connection
must use TLS.

With `ssl: false`, MySQL and MariaDB connections allow the driver to fetch the server's public key
(`allowPublicKeyRetrieval=true`). MySQL 8's default login method needs that key to send the
password without TLS. Without it, the first connection after a MySQL restart fails with "Public Key
Retrieval is not allowed". Use `ssl: true` when the connection to the database crosses a network you
do not trust.
