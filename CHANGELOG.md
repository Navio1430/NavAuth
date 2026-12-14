## 0.5.0

### Changes
**2FA**
```diff
+ The 2FA setup shows its QR code on a map in the player's hand, readable on every client version,
  in every game mode and on any server. The map exists only on the player's screen: their own item
  comes back when the map is dropped, moved, the hotbar slot changes, the player switches servers,
  2FA is enabled or the setup expires
- The 2FA secret is no longer sent in chat (Minecraft saves chat to the player's log files), and
  the QR code drawn in chat is gone
+ The 2FA setup needs the optional PacketEvents plugin on the proxy. Without it NavAuth starts with
  a warning and /setup2fa tells players that the setup is not available; existing 2FA logins keep
  working
+ The QR code holds an issuer and an account name of up to 64 characters each (before: an issuer
  of at most 15), percent-encoded so spaces and other characters read correctly in every app
```

**Releases**
```diff
+ Every GitHub release has SHA256SUMS.txt to check the downloaded jars
```

**Standard jar**
```diff
+ navauth-velocity-X.Y.Z.jar (GitHub, and Modrinth's main file) is now about 2 MB instead of about
  50 MB. It downloads its libraries once from Maven Central (or the mirrors in the new
  plugins/navauth/libraries.properties) into plugins/navauth/libraries/ and uses only files whose
  SHA-256 matches the one built into the jar, checked on every start; a restart downloads nothing
+ The jar with every library inside, as before, is now navauth-velocity-X.Y.Z-fat.jar: take it
  when the proxy has no internet access
+ When the standard jar cannot load its libraries, NavAuth stays off, the proxy keeps running and
  every login is refused with a message pointing to the proxy log
+ Files of older versions in plugins/navauth/libraries/ are kept and their size is logged
+ Both jars contain the same NavAuth; switching between them keeps every account and setting
```

**Libraries**
```diff
+ Updated libraries, among them H2 2.5.252, Exposed 1.6.1, Flyway 13.14.0, MySQL Connector/J
  26.10.0, PostgreSQL JDBC 42.7.15, SQLite JDBC 3.55.0.0, Bouncy Castle 1.87 and the Kotlin 2.5.0
  runtime. H2 database files of earlier releases open unchanged, and stay readable by them after a
  rollback
```

**API docs**
```diff
+ The dependency examples show the current NavAuth version instead of an old one
+ The developer API page is split into three pages under /developers/api/ (overview, events,
  pre-auth hold); links to the old /developers/api page need updating
```

**Usernames**
```diff
+ A new cracked player can take a name that a renamed cracked account used before. That account
  kept the name's offline UUID, so the new player gets a new random UUID instead of being
  refused. The renamed account and its data are unchanged
```

**Pre-auth hold**
```diff
+ Other plugins (for example an antibot check on the limbo) can hold a player before NavAuth logs them
  in. A held cracked player waits on the limbo without NavAuth's time limit and prompts, and
  /login, /2fa and /register answer with cantUseThisCommandNowError; after the release the login or
  registration starts with the full time limit. A held premium player, already verified by
  Mojang, waits on the limbo and is logged in and sent on after the release. A player still held
  after maxPreAuthHold is disconnected. Without such a plugin nothing changes
+ A plugin's check that fails with an error, or a listener that fails after holding a player,
  disconnects the player with preAuthHoldFailedError instead of leaving them waiting
```

**Limbo**
```diff
+ A player who is not logged in and whom a command or another plugin tries to move off the limbo
  stays on the limbo instead of being disconnected
+ A player whose connection cannot reach the limbo is disconnected with limboUnreachableError
  instead of a message about connecting to a different server
+ A player disconnected during login no longer causes warnings about choosing or connecting to a server
```

**Config files**
```diff
+ general.yml is renamed to config.yml, with every key and value as it was, and gets configVersion.
  On start NavAuth updates older config files to the current layout by itself, keeps the old
  general.yml as a backup and finishes the update after a crash
+ A section left empty in a config file gets its default values written in
+ Config files are no longer left open after loading or /navauth reload (on Windows they could
  not be replaced while the proxy ran)
```

**Premium name lookups**
```diff
+ PlayerDB (playerdb.co) as a new profile API; new installs ask it first (PLAYERDB, MINETOOLS, MOJANG)
+ A profile API that answers "too many requests" is not asked again until the time it gives has
  passed; Mojang, which gives none, waits rateLimitCooldown, doubled while it keeps refusing
+ A profile API that failed is asked after the others for failureCooldown, so one slow API does not
  slow down every join
+ Profile API requests identify NavAuth in their User-Agent header
```

**Caching and Redis**
```diff
+ Optional Redis (redisConfig, off by default, recommended for networks with several proxies): every
  proxy shares the premium name answers, also across restarts, and an account change on one proxy
  makes the other proxies forget their copy at once. Account data, passwords and 2FA secrets never
  go to Redis, and shared answers only speed up joins: renames and linking commands use only
  answers a proxy got itself. NavAuth starts and keeps working while Redis is down; changes it
  could not announce meanwhile make every proxy forget its caches once Redis answers again. Protect
  Redis like the database
+ Accounts read while players join and by /lookup are kept in the proxy's memory
  (databaseCacheConfig): 10 minutes with Redis, 5 seconds without. Passwords, 2FA, premium
  switches, registrations and commands that change accounts always read the database
+ A player whose account changed on another proxy while they were joining is asked to join again
  instead of joining with the old state
+ "Not premium" answers can be kept for a time of their own (profileNotFoundCacheTTL), at most
  profileCacheMaxSize answers are kept in memory, and a premium login confirmed by Mojang updates
  the answer for its name
+ /navauth cache stats (console or RCON only) shows the caches and Redis
+ The Redis client (Lettuce) is bundled and relocated like every other library and uses the
  proxy's own Netty
```

**Database rules**
```diff
+ The database refuses a second account for a name (in any letter case) or for a Mojang UUID,
  credentials without an account, a password without its hashing algorithm and credentials with
  neither password nor 2FA. A bug or a race can no longer store such rows; two players
  registering the same name at the same moment get one account
+ Rows that break these rules are changed first, and only after the admin approved them: the
  first start of the new version writes every needed change to
  plugins/navauth/pending-database-changes.yml and stops the proxy without changing anything;
  once approve: true is set there, the next start makes exactly these changes (a database that
  changed in between is listed again). The account with the lowest uuid keeps a shared name or
  Mojang UUID, the others keep their data under a placeholder name (~ and the start of their uuid;
  those that shared a Mojang UUID become cracked accounts), and broken credentials rows are copied
  to the new navauth_credentials_orphans table before they are removed or corrected. No account is
  deleted; the file and the log name accounts by uuid and name, never with password hashes or 2FA
  secrets. The file also lists cracked accounts nobody can log in to (no usable password or 2FA)
  and cracked accounts a 2FA code alone logs in to (2FA but no usable password)
+ /migration start with NAVAUTH copies only into an empty database (before: a second run copied the
  old accounts over the new ones), in one transaction (a failed copy leaves the new database
  empty), resolves such rows of the old database on the way and also copies the backup table
  navauth_credentials_orphans
+ /premium and /forcepremium answer mojangAccountAlreadyLinkedError also when another account took
  the Mojang account at the same moment
+ PostgreSQL errors in the log no longer include the values of the refused row
+ H2 errors in the log show their message (before: only "Message ... not found" and the code)
```

**Password rehash**
```diff
+ A player who logs in with their password and whose stored hash uses another algorithm than
  hashingAlgorithm, or weaker settings (lower Argon2 memory, iterations or parallelism, a lower
  BCrypt cost), gets the password hashed again with the configured algorithm and settings. Players
  notice nothing: the login does not wait for it, and the password keeps working
+ The rehash waits behind every login in the encryption queue and is skipped while the queue is
  busy (the next login does it). A password changed at the same moment is kept
+ A password longer than 72 bytes keeps its hash when BCRYPT is configured, as BCrypt cannot hash it
+ The console shows on startup how many stored passwords use each hashing algorithm
```

**Offline encryption**
```diff
+ Cracked players on Minecraft 1.20.5 to 26.4 can get an encrypted connection without Mojang, like
  premium players: their passwords, 2FA codes and chat can no longer be read by people watching the
  network. On by default: offlineEncryptionConfig.enabled. It is not identity: an encrypted
  cracked player still logs in with a password and is never treated as premium
+ Minecraft 26.4 players get the new key exchange of 26.4. It needs a Velocity build with 26.4
  support (Velocity 4.4.0 or newer, or a 4.3.2 snapshot from build 59); on an older build only
  26.4 players join unencrypted, and the startup log says so once. With PacketEvents installed it
  also needs PacketEvents 2.15.0 or newer: an older PacketEvents cannot pass on 26.4's packet that
  switches encryption on, so 26.4 players then join unencrypted and the startup log says why
+ Players whose game cannot do it (older than 1.20.5, a version translated by ViaVersion on the
  proxy, a version newer than NavAuth knows) join unencrypted as before. A Velocity build without
  what the feature needs logs a warning at startup and everyone joins unencrypted
+ A cracked player whose game fails the encryption is disconnected with
  offlineEncryptionFailedKickMessage, never let in unencrypted
+ While it is enabled, every player gets connectionEncryptedInfo or connectionNotEncryptedInfo when
  joining (premium players the first). An empty notice is not sent
```

### Fixes
- **Security:** fixed an issue in the login flow. Every server should update.
- `/navauth reload` reported success after it failed to read `messages.yml`, and its error only said
  "failed #load". It now names the cause (for example the line of a YAML error) and logs it; the old
  messages stay in use
- After a wrong 2FA code, "Logging in, please wait..." came after the error message
- On SQLite, two changes to one account at the same moment (for example a password change while a
  login updates the password's hash) could fail with "database is locked"; they now wait for each
  other
- **Security:** hardened the handling of sensitive values

### Config
**General** config (`config.yml`, renamed from `general.yml`):
```diff
+ configVersion
+ maxPreAuthHold
+ passwordsConfig.rehashOnLogin
+ twoFactorAuthConfig.accountName
+ mojangAPIConfig.rateLimitCooldown
+ mojangAPIConfig.failureCooldown
+ mojangAPIConfig.profileNotFoundCacheTTL
+ mojangAPIConfig.profileCacheMaxSize
+ redisConfig.enabled
+ redisConfig.uri
+ redisConfig.username
+ redisConfig.password
+ redisConfig.database
+ redisConfig.keyPrefix
+ redisConfig.connectTimeout
+ redisConfig.commandTimeout
+ databaseCacheConfig.enabled
+ databaseCacheConfig.ttl
+ databaseCacheConfig.ttlWithoutRedis
+ databaseCacheConfig.negativeTtl
+ databaseCacheConfig.maxSize
+ offlineEncryptionConfig.enabled
```

**Libraries** config (`libraries.properties`, new file, standard jar only):
```diff
+ repositories
+ download
```

**Messages** config:
```diff
+ preAuthHoldTimeoutError
+ preAuthHoldFailedError
+ limboUnreachableError
+ twoFactorSetupScanMap
+ twoFactorSetupUnavailable
+ twoFactorQrMapRemoved
+ offlineEncryptionFailedKickMessage
+ connectionEncryptedInfo
+ connectionNotEncryptedInfo
+ loginCredentialsChangedError
- twoFactorSetupInstruction
```

### Permissions
```diff
+ navauth.admin.cache (/navauth cache stats, which also needs the console or RCON)
```

### API
```diff
+ PreAuthSessionEvent and AuthHold: hold a player's session before NavAuth starts it
+ PreAuthSessionEvent.holdUntil and AuthHoldResult: a hold that ends when the plugin's check
  completes, also when the check fails
```

### Database
- New table `navauth_credentials_orphans` (version 3): copies of credentials rows NavAuth removed
  or corrected, with the reason and the time. It holds password hashes and 2FA secrets: protect it
  like `navauth_credentials`.
- Version 4 (all five databases): first resolves the rows that break the new rules (see *Changes*),
  then adds `UNIQUE` on `navauth_users.username_lowercase` and `navauth_users.mojang_uuid`
  (replacing their plain indexes), a foreign key from `navauth_credentials.uuid` to
  `navauth_users.uuid` (`ON DELETE NO ACTION`: an account with credentials cannot be deleted) and
  two `CHECK` constraints on `navauth_credentials`. SQLite rebuilds `navauth_credentials` (its
  indexes, triggers and the views that read it are kept) and turns foreign keys on for NavAuth's
  connections. MySQL before 8.0.16 and MariaDB before 10.2.1 ignore `CHECK`: there only the other
  rules are added, with a warning. If a start stops in the middle of version 3 or 4, the next start
  runs it again.
- Rollback: possible. 0.4.0 and 0.3.0 start on the upgraded database (0.4.0 logs that the schema is
  newer than it knows) and use it as before, but the database now refuses what they would write
  wrong: an older NavAuth that tries to store a second account for a name or a Mojang UUID gets a
  database error instead of a duplicate. Placeholder names, the backup table and the constraints
  stay; upgrading again changes nothing more. On MySQL and MariaDB, 0.4.0 writes account changes
  as an upsert, which these databases apply to the row that already holds the name or Mojang UUID:
  in the rare race that 0.4.0's own checks cannot see, it could change the other account. Do not
  keep 0.4.0 running on an upgraded MySQL or MariaDB database longer than needed.

### Upgrade notes
- **Back up the database before upgrading.** If the database holds rows that break the new rules
  (see *Database rules*), the first start stops the proxy and lists the changes
  in `plugins/navauth/pending-database-changes.yml`; nothing is changed until you set
  `approve: true` there and start again. With several proxies on one database, approve on one of
  them first. Accounts that move to a placeholder name (`~...`) are listed there; rename cracked
  ones with `/migrateuser` or set a password with `/forcesetpassword`, naming the account by its
  uuid (a placeholder is not a valid player name). Accounts listed under `accountsToCheck` (no
  password, or only 2FA, which a code alone logs in to) need one from `/forcesetpassword`.
- MySQL and MariaDB copy `navauth_users` and `navauth_credentials` once while adding the rules,
  blocking writes to them meanwhile: a few seconds per hundred thousand accounts. Large networks
  should upgrade at a quiet time. The database user needs the `ALTER`, `CREATE`, `INSERT` and
  `REFERENCES` privileges on NavAuth's tables (a user with all privileges on the database has
  them). On PostgreSQL the database user must own NavAuth's tables (the user that created them
  does); otherwise the upgrade fails, is rolled back and the proxy stops.
- MySQL 5.6, MariaDB 10.1 and older, or a `navauth_users` table converted to the `COMPACT` or
  `REDUNDANT` row format, cannot index a whole name: the upgrade stops before changing anything and
  the log says how to convert the table (`ROW_FORMAT=DYNAMIC`). On SQLite it stops the same way when
  another table has a foreign key to `navauth_credentials`.
- Several proxies on one database: update all of them together. A proxy still on 0.4.0 keeps
  working, but its writes that break the rules now fail.
- `/migration start` with `NAVAUTH` stops with an error when `databaseConfig` points at a database
  that already has NavAuth accounts; empty `navauth_users` and `navauth_credentials` there or use a
  new database.
- Scripts and web panels that write `navauth_users` or `navauth_credentials` must respect the new
  rules (create the account before its credentials, no second account for a name or Mojang UUID).
  Never use `REPLACE INTO` (MySQL, MariaDB) or `INSERT OR REPLACE` (SQLite) on `navauth_users`:
  they delete every row with the same uuid, name or Mojang UUID first, which may be another
  account. It fails while that account has credentials; use `UPDATE`.
- On SQLite, tools other than NavAuth do not check the account rule of `navauth_credentials` unless
  they turn foreign keys on; NavAuth warns about such rows on its next start.
- `general.yml` is renamed to `config.yml` on the first start. Every key, section and value stays
  as you set it, nothing has to be done; the keys and sections added in 0.5.0 get defaults that
  keep NavAuth working as before. `config.yml` is written completely first, then the old file is
  renamed to `general.yml.bak-before-v1` (or `-2`, … if that name is taken), so nothing named
  `general.yml` is left to edit by mistake; a start after a crash finishes the update. NavAuth
  stops the proxy without changing anything, and the log says what to do, when `config.yml` and
  `general.yml` both exist with different settings, when `general.yml` is a symbolic or hard link
  or mounted on its own (a single-file Docker volume: mount `config.yml` instead), or when a file
  is not valid YAML. See the
  [config files](https://navio1430.github.io/NavAuth/docs/configuration/config-files.html) page.
- **Downgrading** to 0.4.0 or older: stop the proxy, rename `general.yml.bak-before-v1` back to
  `general.yml`, then start the older jar. It ignores `config.yml`, and an older NavAuth ignores
  keys it does not know (Redis, the accounts cache, offline encryption, the new lookup keys).
  Settings changed after the upgrade must be set in `general.yml` again. When you update again,
  NavAuth renames `general.yml` aside again if `config.yml` holds the same settings, and otherwise
  stops and asks you to keep one of the two files.
- Install [PacketEvents](https://modrinth.com/plugin/packetevents) on the proxy to keep `/setup2fa`
  working. Without it nothing else changes: players who have 2FA still log in with their codes.
- A changed `twoFactorSetupInstruction` text is not carried over: the new `twoFactorSetupScanMap`
  starts with its default text.
- `apiOrder` (`mojangAPIConfig`) of an existing install stays as it is. Add `- PLAYERDB`
  to the list (first, to ask it first) to use PlayerDB.
- Redis is off and nothing has to be done. Networks with several proxies should connect one
  ([caching and Redis](https://navio1430.github.io/NavAuth/docs/configuration/caching-and-redis.html));
  update NavAuth on every proxy before enabling it, and secure Redis as the page says.
- The accounts cache is on. A single proxy sees no difference. Several proxies without Redis:
  `/lookup` and the start of a join can see an account change made on another proxy up to 5 s
  (`ttlWithoutRedis`) late; passwords, 2FA and every other decision read the database. Set
  `enabled: false` in `databaseCacheConfig` to turn it off.
- At most 100 000 premium answers are kept in memory (`profileCacheMaxSize`; before: no limit).
- `rehashOnLogin` (new in `passwordsConfig`) is on after the update: players whose stored hash uses
  another algorithm than `hashingAlgorithm` or weaker settings (for example passwords imported from
  another plugin) are rehashed at their next login. Such a login costs about double the CPU of a
  normal login (the old hash is checked, then the new one is made), once per player. Switching
  `hashingAlgorithm` or raising the Argon2 settings later starts such a wave again: expect more CPU
  usage while most players log in for the first time. The startup line in the console shows how
  many passwords use each algorithm. Set `rehashOnLogin: false` to keep every hash as it is.
- Rehashed passwords are BCrypt or Argon2 hashes, which every earlier NavAuth release checks: a
  rollback keeps them working.
- **navauth-velocity-X.Y.Z.jar now downloads its libraries** on its first start: the proxy needs
  HTTPS access to Maven Central (or a mirror set in plugins/navauth/libraries.properties). Without
  it NavAuth stays off and every login is refused. A proxy without internet access takes
  navauth-velocity-X.Y.Z-fat.jar, which is the jar of earlier releases (every library inside) and
  needs nothing. Modrinth's main file, and so tools that update from Modrinth, now give the
  downloading jar. Plugins that use the NavAuth plugin instance instead of the API get the library
  loader with navauth-velocity-X.Y.Z.jar.
- **Offline encryption is on after the update:** cracked players on 1.20.5 and newer get an
  encrypted connection. Read the
  [offline encryption](https://navio1430.github.io/NavAuth/docs/general/offline-encryption.html)
  page: do not combine it with another plugin that encrypts offline players. To keep the old
  behaviour, set `enabled: false` in `offlineEncryptionConfig` and restart.


## 0.4.0

### Changes
```diff
+ Storage rewritten from OrmLite to JetBrains Exposed; the database schema is managed by Flyway
  migrations (history table `navauth_flyway_schema_history`). A failed migration stops the proxy
+ Premium accounts are bound to their Mojang account. When a premium name changes owner on Mojang,
  the new owner is refused until the previous owner joins once with their new name (example in
  the upgrade notes)
+ When navauth_users holds several rows for one name or Mojang UUID, the row with the lowest uuid
  is used every time (before: whichever row the database returned first) and a warning names the
  duplicates
+ A password left on a premium account (LibreLogin imports of earlier versions) is removed the next
  time its owner joins with the premium account; 2FA stays
+ LibreLogin migration skips the rows it cannot import (missing or invalid nickname or uuid,
  unknown or damaged password hash, account already in NavAuth), logs each with the reason and
  ends with a summary of imported and skipped rows
- Player session log (join/leave times and IP addresses), the /lookup sessions command and the
  "Last IP" line of /lookup profile
+ /changepassword, /forcesetpassword and /forcecracked with a chosen password apply the password
  rules of passwordsConfig like /register and answer registerPasswordInvalidError
+ The libraries new in this version (Flyway and its Jackson) are relocated under
  pl.spcode.navauth.lib like all others, so other plugins' copies cannot clash with NavAuth's
+ /migration start with NAVAUTH no longer copies the old session log (navauth_users_sessions) and
  no longer creates NavAuth's tables in the source database: a source without them stops the
  migration with "table not found"
```

### Fixes
- **Security:** fixed several issues in the login flow and in account handling that could let a
  player into another player's account or past the login checks. Every server should update.
- `/setup2fa` did nothing for players without a password (premium players); it starts the 2FA
  setup now
- `/disable2fa` could lock out a non-premium account whose only credential was 2FA; it now asks for
  a password to be set first, and `/forcesetpassword` can set a password for a non-premium account
  that has no credentials (repairs accounts locked out this way)
- `/premium`, `/forcepremium` and `/migrateuser` showed nothing when the Mojang profile lookup
  failed; they show an error now
- When MineTools failed (timeout, unreadable answer) and Mojang answered "not found", the lookup
  failed and the player was kicked with `profileApiFailureKickMessage`; Mojang's answer decides
  now. An error answer of MineTools (rate limit, server error) no longer counts as "not found"
  (this mattered only with `apiOrder: [MINETOOLS]`)
- The console error of a failed profile lookup said "All APIs failed" even when an API had answered
  "not found"; it names each API's answer now (e.g. `MINETOOLS: not found, MOJANG: failed`)
- API: event listeners are called in their `@Subscribe(priority)` order, listeners with the same
  priority in registration order
- Database statements are no longer written to the debug log
- Players with a premium name connecting over IPv6 were kicked during login ("Auth session expired")
- LibreLogin migration: premium players who had a password stored in LibreLogin are no longer asked
  to `/login`; like after `/premium`, they keep only their 2FA secret (#46)
- Players who were not logged in could not use the aliases of the login and register commands
  (`/l`, `/reg`), names or aliases changed in commands.yml, nor these commands in another letter
  case (`/LOGIN`)
- LibreLogin migration: one row with an invalid nickname or an unknown hash algorithm stopped the
  whole migration; an imported row could overwrite the NavAuth account with the same uuid
- A startup failure caused by an error rather than an exception (for example a missing class) left
  the proxy running without NavAuth's login checks; every startup failure now stops the proxy
- Three password changes saved at the same moment: the third failed with an unexpected error; it
  waits for its turn now
- `encryptionQueueMaxThreads` had no effect: at most `encryptionQueueMinThreads` passwords were
  hashed at once. Under load the pool now grows to `encryptionQueueMaxThreads`
- `/register` and `/forcecracked` gave no answer when saving the account failed; they answer with
  the unexpected-error message now
- With `BCRYPT`, a password longer than 72 bytes (BCrypt's limit) could not be registered (no
  answer) and a login with one failed with an unexpected error; the password rules refuse it now,
  and such a login is a wrong password
- LibreLogin migration: passwords LibreLogin imported from LogIt (`LOGIT-SHA-256`) never worked
  after the import; they are imported correctly now, and accounts imported by an earlier version
  log in with their password without a new import
- LibreLogin migration: SHA-256, SHA-512 and LogIt passwords without a salt were not imported (the
  account was skipped, or imported with only its 2FA secret). A LibreLogin table without columns
  NavAuth does not use (`joined`, `last_seen`, `ip`, `last_authentication`, `last_server`,
  `email`) or from before 2FA (no `secret` column) could not be read; both are imported now
- A message with a literal `%` (for example `100%`), such as a kick message, a command usage or
  `adminCopyPasswordText`, failed to show; a placeholder a message does not support showed `null`.
  Both are shown as written now
- MySQL 8 with `ssl: false`: the first connection after a MySQL restart failed with "Public Key
  Retrieval is not allowed" (MySQL's default login needs the server's public key without TLS).
  `ssl: false` now allows the driver to fetch it; `ssl: true` is unchanged
- With `hashingAlgorithm: SHA256`, `SHA512` or a `LIBRELOGIN_*` value, which can only check
  passwords imported from another plugin, `/register`, `/forcesetpassword` and `/forcecracked` gave
  no answer; they answer with the unexpected-error message now, and the console logs an error
  asking for `BCRYPT` or `ARGON2`
- `/migration start` kept its connections to the source database open until the proxy restarted (a
  SQLite source file stayed in use); they are closed when the migration ends

### Config
**Messages** config:
```diff
+ premiumUsernameOwnedByAnotherAccountError
+ unexpectedLoginErrorKickMessage
+ usernameUnavailableKickMessage
+ mojangAccountAlreadyLinkedError
+ adminCmdMojangAccountAlreadyLinkedError
+ twoFactorDisablePasswordRequiredError
- configVersion (never read; the leftover line does nothing, you can delete it)
```
The default of `registerPasswordInvalidError` now describes the default password rules (it asked for
an uppercase letter, which is not required by default). Only new installs get it; an existing
`messages.yml` keeps its text.

**General** config:
```diff
- sessionsConfig (no longer read; you can delete the section)
- configVersion (never read; the leftover line does nothing, you can delete it)
```

### Permissions
```diff
- navauth.admin.playerlookup.sessions
- navauth.admin.playerlookup.profile (`/lookup profile` needs only navauth.admin.playerlookup)
```

### API
```diff
+ EventPriority constants (LOWEST, LOW, NORMAL, HIGH, HIGHEST) are public; values are unchanged
```

### Database
- New installs: Flyway creates `navauth_users` and `navauth_credentials` exactly as 0.3.0 did, so
  they are identical on new and upgraded databases. `navauth_users_sessions` is no longer created.
- Existing installs: on the first start the current schema is recorded as version 1 in
  `navauth_flyway_schema_history`. No existing table or row is changed.
- `navauth_users_sessions` **stays in your database with all its data**, but NavAuth no longer reads
  or writes it. It holds players' IP addresses, which are personal data (e.g. under GDPR). If you
  do not need them, back the table up and remove it yourself:
  `DROP TABLE navauth_users_sessions;`
- Rollback: possible. 0.3.0 runs on the same database (it ignores the Flyway history table).
  Exception: players imported from LibreLogin by 0.4.0 with a LogIt password or a password without
  a salt cannot log in on 0.3.0, where those passwords never worked or were not imported.
- MySQL and MariaDB: `driverType` can still be switched between `MYSQL` and `MARIADB`; both use
  the same migrations.

### Upgrade notes
- Replace the jar and restart; nothing else is required.
- Under load up to `encryptionQueueMaxThreads` (default 4) passwords are now hashed at once, before
  at most `encryptionQueueMinThreads` (default 2). With `ARGON2` each running hash uses
  `argon2.memoryKb` (64 MiB by default); set `encryptionQueueMaxThreads` to your
  `encryptionQueueMinThreads` value to keep the old peak.
- A premium name can change owner on Mojang. Example: Anna's premium account is stored as `Anna`.
  She renames to `Anna2` on Mojang, and Bob takes the free name `Anna`. When Bob joins as `Anna`,
  NavAuth refuses him with `premiumUsernameOwnedByAnotherAccountError`, because the stored account
  `Anna` still belongs to Anna's Mojang account. As soon as Anna joins once as `Anna2`, her account
  is renamed to `Anna2`, the name `Anna` is free, and Bob's next join creates his own account.
  There is no command to free the name sooner. The next update is planned to resolve this
  automatically, without waiting for Anna; other login plugins we checked do not resolve it
  automatically either.
- If you imported from LibreLogin with an earlier version, premium players asked for a password are
  fixed automatically the next time they join with their premium account.
- Some names that could register before are refused now with `usernameUnavailableKickMessage`, for
  example the old name of an account renamed with `/migrateuser`, which stays reserved for that
  account; the player joins with another name.
- `/premium` and `/forcepremium` refuse a Mojang account that is already linked to another NavAuth
  account (`mojangAccountAlreadyLinkedError`, `adminCmdMojangAccountAlreadyLinkedError`).
- Remove `sessionsConfig` from `general.yml` and the `navauth.admin.playerlookup.sessions`
  permission from your permission plugin when convenient; leftovers do no harm.
- `/lookup profile` no longer checks `navauth.admin.playerlookup.profile`: everyone with
  `navauth.admin.playerlookup` can use it. If you gave that permission only for the removed
  `/lookup sessions`, check who has it.

### New contributors
**Thanks!**
- Pawelusze - responsibly reported security issues and helped fix them

## 0.3.0

### Changes
```diff
+ Update to Java 25
+ Update to Velocity 4.1.2

+ Added commands configuration: [name, aliases, enabled] per command

+ Mojang profile lookup now also caches non-premium (not found) usernames, so repeated login
  attempts against nicknames that have no Mojang account no longer hit the profile API every time
+ Only username resolution during login/register reads this not-found cache (avoids rate limits /
  latency on login spam and brute-force attempts)
+ Authoritative lookups (e.g. /premium, admin commands, username migration) keep using the live
  API and ignore the not-found cache, so they always reflect the current Mojang state
+ After successful login/register, the player is now sent directly to the initial
  server via VelocityServerConnectService instead of firing a faked PlayerChooseInitialServerEvent
+ Priority of PlayerChooseInitialServerEvent and ServerPreConnectEvent listeners set to always
  have the final say (MIN)
- No more fake PlayerChooseInitialServerEvent dispatch
```

### Tradeoffs
- A not-found cache entry is stored for the configured `profileCacheTTL`.
  If a player becomes premium (buys the game / renames to that nickname) within that window,
  username resolution may briefly still treat the name as non-premium until the cache expires.

### Fixes
- fix unexpectedErrorOccurred message: changed val to var (this was causing warning messages and no changes after /reload)
- /changepassword now notifies premium accounts that they can't change their password
- fix accountMigrationSuccess multification: not being sent to the player

### Config
**Messages** config:
```diff
+ profileApiFailureKickMessage
+ accountNotNonPremiumError
```

**General** config:
```diff
+ commandsConfig
```

### New contributors
**Thanks!**
- WejsoneKK - implemented command aliases
- ThomasWega - bug hunting

## 0.2.0

### Changes
```diff
+ Encryption queue (backpressure especially for Argon2 and BCrypt hashing methods which can lead to OOM killer)
+ Argon2 configuration settings
+ Mojang profile API order (API fallback)
+ MineTools profile API support (preferred one by default)
+ NavAuthAPI.isAuthenticated(UUID) method for checking player auth state
+ AjQueue integration plugin
```

### Fixes
- fix register command always using BCrypt instead of the selected algo
- fix different letter case same username migration

### API
```diff
+ NavAuthAPI#isAuthenticated(UUID)
```

### Config
**General** config:
```diff
+ encryptionQueueConfig
+ mojangAPIConfig
+ Argon2 settings
```

**Messages** config:
```diff
+ unexpectedErrorOccurred
+ processAlreadyInProgressError
+ alreadyTryingToLoginError
+ registeringInfo
+ loggingInInfo
```

### New integration for AjQueue (as a separate plugin)
- Automatically adds authenticated players to a configurable AjQueue queue
- Optionally cancel AjQueue `PreQueueEvent` for unauthenticated players

### Docs
- AjQueue integration info
