# Database

NavAuth stores accounts in H2 (file), SQLite, MySQL, MariaDB or PostgreSQL, configured in
the `databaseConfig` section of `config.yml` ([config files](/configuration/config-files)). A MySQL or PostgreSQL database can be shared with other
plugins: NavAuth only touches its own tables.

## Tables

| Table | Content |
| --- | --- |
| `navauth_users` | one row per account: uuid, Mojang UUID (premium accounts), name, whether credentials are required |
| `navauth_credentials` | password hash and its algorithm, 2FA secret |
| `navauth_credentials_orphans` | copies of credentials rows NavAuth took out while cleaning up (see below), with the reason and the time. As sensitive as `navauth_credentials`: it holds password hashes and 2FA secrets |
| `navauth_users_sessions` | only on databases created by NavAuth 0.3.0 or older: the player session log (join/leave times, IP addresses). NavAuth no longer reads or writes it, new installs do not get it, and an existing one keeps its old rows |
| `navauth_flyway_schema_history` | the schema version (see below) |

Web panels and scripts may read `navauth_users` directly. Its table and column names do not
change between minor releases.

## Rules the database enforces

The database itself refuses rows that would break logins:

- one account per name, in any letter case, and one account per Mojang UUID;
- credentials only for an existing account (an account that has credentials cannot be deleted:
  delete its `navauth_credentials` row first);
- a password always with its hashing algorithm, and every credentials row with a password or a 2FA
  secret.

A script or panel that writes NavAuth's tables gets a database error for such a row instead of
creating it. On SQLite the "existing account" rule applies only to connections that turn foreign
keys on (NavAuth does); other tools may still write such rows, and NavAuth reports them.

::: warning Never use REPLACE on NavAuth's tables
`REPLACE INTO` (MySQL, MariaDB) and `INSERT OR REPLACE` (SQLite) first delete every row with the
same uuid, name or Mojang UUID, then insert. On `navauth_users` that could delete another
account. NavAuth's rules make such a statement fail while the account it would delete has
credentials; one without credentials would be deleted. Change accounts with `UPDATE`, and only
while you know what each column means.
:::

## Account check

On startup NavAuth counts the rows that break these rules and logs one warning when it finds any.
Admins with `navauth.admin.database` can look at them and resolve them:

| Command | What it does |
| --- | --- |
| `/navauth db check` | lists what a fix would change; changes nothing |
| `/navauth db fix --dry-run` | the same, and logs every planned change to the console |
| `/navauth db fix` | makes the changes in one transaction and logs each one |

What a fix does, and what the upgrade to these rules did automatically:

- **A name or Mojang UUID held by several accounts:** the account with the lowest uuid keeps it.
  The others keep their uuid, password and 2FA but get a placeholder name: `~` followed by the
  start of their uuid, for example `~3f2a9c01b7d4e5a`. An account that shared a Mojang UUID also
  becomes a cracked account (it needs its password). A cracked account can be renamed with
  [/migrateuser](/general/commands.html#migrateuser); a premium one takes its Mojang name again at
  its next login once no other account holds that name. A placeholder is not a valid player name:
  in commands, name such an account by its uuid.
- **Credentials without an account, or unusable ones** (a password without its algorithm, an
  algorithm without a password, neither password nor 2FA): the row is copied to
  `navauth_credentials_orphans`, then removed or corrected (a 2FA secret is kept). A premium
  account left without credentials logs in automatically again.
- **Accounts nobody can log in to** (cracked, no usable password or 2FA) are listed, not changed:
  give them a password with [/forcesetpassword](/general/commands.html#forcesetpassword) (by uuid
  for an account on a placeholder name).
- **Cracked accounts with 2FA but no password** are listed too: a 2FA code alone logs in to them.
  A fix can create one (a premium account with 2FA that shared a Mojang UUID, or 2FA next to a
  password without its algorithm), and an older database can hold one. Give them a password with
  `/forcesetpassword` as well.

As long as any cracked account has no usable password, the startup log warns about it.

No account is deleted, and no credentials row is removed or changed without a copy in
`navauth_credentials_orphans`. The log names every account by uuid and name; it never shows
password hashes or 2FA secrets.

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
  the cause shown in the log (or restore your backup) and start again. The migration that adds the
  rules above (version 4) runs again by itself on the next start and finishes what is left.
- Version 4 first resolves the rows that break the rules, exactly as `/navauth db fix` does (see
  [Account check](#account-check)), and logs each change. On MySQL and MariaDB it rebuilds both
  tables, which blocks writes to them while it runs: on a big network (hundreds of thousands of
  accounts) start the upgrade at a quiet time and allow a few minutes. MySQL before 8.0.16 and
  MariaDB before 10.2.1 do not enforce the password rules; NavAuth then adds the other rules and
  logs a warning.
- Version 4 needs the right to change NavAuth's tables: on PostgreSQL the database user must own
  them (the user that created them does); on MySQL and MariaDB it needs `ALTER`, `CREATE`,
  `INSERT` and `REFERENCES` on them (a user with all privileges on the database has them).
- Before it changes anything, version 4 stops with a message that names the fix when the upgrade
  could not finish:
  - MySQL 5.6, MariaDB 10.1 and older, or a table converted to the `COMPACT` or `REDUNDANT` row
    format, cannot index a whole name in `utf8mb4`. Convert the table (for example
    `ALTER TABLE navauth_users ENGINE=InnoDB ROW_FORMAT=DYNAMIC`; MySQL 5.6 and MariaDB 10.1 also
    need `innodb_large_prefix=ON` and `innodb_file_format=Barracuda`) or update the server.
  - On SQLite, another table with a foreign key to `navauth_credentials` (version 4 rebuilds that
    table). Views, triggers and indexes on it are kept.

## SSL

`ssl` in `databaseConfig` applies to MySQL, MariaDB and PostgreSQL. With `ssl: true` the connection
must use TLS.

With `ssl: false`, MySQL and MariaDB connections allow the driver to fetch the server's public key
(`allowPublicKeyRetrieval=true`). MySQL 8's default login method needs that key to send the
password without TLS. Without it, the first connection after a MySQL restart fails with "Public Key
Retrieval is not allowed". Use `ssl: true` when the connection to the database crosses a network you
do not trust.
