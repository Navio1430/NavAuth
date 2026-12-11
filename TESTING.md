# Testing NavAuth

Every edge case NavAuth must handle, where its test lives and how to run it. A change that adds a
case adds a row here and a test; a case without an automated test says how it is checked by hand
or what is missing. This file holds the scenarios and how they are checked, not a log of runs: no
dates, versions or results of a particular playtest (🖐 only says a case is checked by hand).

## Running the tests

| What | Command | Needs |
| --- | --- | --- |
| Everything in `navauth-common` | `./gradlew :navauth-common:test` | Docker (Testcontainers starts `mysql:8.4`, `mariadb:11.4`, `postgres:16-alpine`) |
| Without Docker | the same command: the MySQL, MariaDB and PostgreSQL classes are skipped (`@Testcontainers(disabledWithoutDocker = true)`) | nothing |
| One class | `./gradlew :navauth-common:test --tests 'integration.auth.LoginScenarioTests'` | |
| Velocity listeners | `./gradlew :navauth-velocity:test` | nothing |
| Offline encryption against a real Velocity | `./gradlew :navauth-velocity:test --tests 'unit.offlineencryption.*' -PvelocityJar=<velocity.jar>` | a Velocity proxy jar (`VelocityJarExchangeTests` is skipped without it); run it after every Velocity update |
| Whole build, formatting | `./gradlew build`, `./gradlew formatAll` | |

Reports: `navauth-common/build/reports/tests/test/index.html`,
`navauth-velocity/build/reports/tests/test/index.html`.

## Test layers

| Layer | Where (`navauth-common/src/test/kotlin/`) | Runs on | Proves |
| --- | --- | --- | --- |
| Unit | `unit/**` | JVM only | pure rules: hashers, validators, LibreLogin conversion, handshake identity check, config upgrades |
| Login scenarios | `integration/auth/LoginScenarioTests` | real services, H2, fake Mojang API | every username / premium / cracked path end to end |
| Repositories and schema | `integration/database/*`, one subclass per backend in `RepositoryIntegrationTestBackends.kt` | H2, SQLite in-process; MySQL, MariaDB, PostgreSQL in Docker | SQL and dialect differences, installs and upgrades |
| Migrators | `integration/migrate/*` | SQLite source → H2 target | imports from other auth plugins |
| Velocity listeners | `navauth-velocity/src/test/kotlin/unit/**` | JVM only, mocked Velocity API | session ids, fail-closed login and session listeners, listener priorities, commands allowed before login |
| Velocity runtime | manual, see [below](#velocity-runtime-checks) | real proxy | listeners, kicks, limbo routing, the shaded jar |

**How `LoginScenarioTests` works.** `join(name, client)` performs what the Velocity login listeners
do with one connection: username resolution (PreLogin), online-mode authentication, the identity
check (GameProfileRequest/LoginEvent) and premium account creation (PostLogin), and returns the
outcome (`PremiumLogin`, `PasswordLogin`, `Register`, `Denied(reason)`, `MojangAuthFailed`,
`IdentityMismatch`, `NotAuthenticatedByMojang`). `client` is the Mojang account the client really
is (`null` = cracked client); the test is the source of truth for who owns a name.
`proxyOnlineMode = false` simulates a connection Mojang did not authenticate: it carries its
offline UUID. The fake Mojang API
(`FakeProfileService`) answers like the real one, case-insensitively: `mojangAccount(name)`,
`mojangRename(id, from, to)`, `failing = true`. A **stale cache** is simulated by not updating the
fake after a change on "Mojang". When the Velocity listeners change, keep `join` in step.

## Edge cases

✅ automated · 🖐 manual check · ❌ not covered yet

### L — Login and usernames

| # | Case | Expected | Test |
| --- | --- | --- | --- |
| L01 | New premium name | online mode; account with the Mojang UUID, no password | ✅ LoginScenarioTests |
| L02 | New premium name in the wrong letter case | refused, `PremiumUsernameNotIdentical` | ✅ LoginScenarioTests |
| L03 | New cracked name | register | ✅ LoginScenarioTests |
| L04 | Cracked client with a premium name nobody registered | online mode; the client fails Mojang auth | ✅ LoginScenarioTests |
| L05 | Profile API down (new and known names) | refused, `ProfileAPIFailure` | ✅ LoginScenarioTests, UsernameResolutionServiceTests; ❌ known names should not need the API |
| L06 | Returning premium player, wrong letter case | refused | ✅ LoginScenarioTests |
| L07 | Premium player renamed on Mojang | the account follows to the new name, same UUID | ✅ LoginScenarioTests |
| L08 | … joins with the wrong case of the new name | renamed, then refused; the right spelling logs in | ✅ LoginScenarioTests |
| L09 | Mojang letter-case change of the own name | account renamed to the new spelling | ✅ LoginScenarioTests |
| L10 | Premium player renamed onto a cracked account's name | that account's password login; the premium account is not renamed | ✅ LoginScenarioTests |
| L11 | Premium player with 2FA | 2FA code still required | ✅ LoginScenarioTests |
| L12 | Premium name now owned by another Mojang account | refused, `PremiumUsernameOwnedByAnotherAccount`; stored account untouched | ✅ LoginScenarioTests |
| L13 | … claimed in another letter case | refused; stored account not renamed | ✅ LoginScenarioTests |
| L14 | … with a stale cached profile naming the previous owner | refused after Mojang auth (`IdentityMismatch`) | ✅ LoginScenarioTests, AuthHandshakeSessionTests |
| L15 | … with a stale cached "not found" | refused after Mojang auth | ✅ LoginScenarioTests |
| L16 | Rename made at PreLogin from a stale answer | grants nothing; undone by the owner's next join | ✅ LoginScenarioTests |
| L17 | Previous owner joins with the new name | the old name is free; the new owner gets a new account | ✅ LoginScenarioTests |
| L18 | Claimant already has an account under another name | their own account is renamed | ✅ LoginScenarioTests |
| L19 | Two premium players swap names | both refused until one is resolved | ✅ LoginScenarioTests (lock-out); ❌ automatic resolution |
| L20 | Cracked client with a released premium account's name | online mode; refused | ✅ LoginScenarioTests |
| L21 | Cracked account whose name is premium (same case) | password login, also for the Mojang owner; never auto-login | ✅ LoginScenarioTests |
| L22 | Cracked account, premium name in another case | refused, `NonPremiumWithPremiumConflict` | ✅ LoginScenarioTests |
| L23 | Cracked account, wrong letter case | refused, `NonPremiumUsernameNotIdentical` | ✅ LoginScenarioTests |
| L24 | Name not matching `usernamePattern` | refused before resolution | ✅ ValidatorTests (pattern); 🖐 kick message |
| L25 | Two connections register the same new name at once | one account | ❌ both can be stored (no `UNIQUE`) |
| L26 | Mojang auth takes longer than the 15 s handshake session | session expires 15 s after PreLogin; "Auth session expired" kick at `LoginEvent` | ✅ AuthHandshakeSessionServiceTests (fake clock), LoginListenersSecurityTests |
| L27 | Identity mismatch reaches Velocity | denied in `LoginEvent`, never reaches a backend | ✅ LoginListenersSecurityTests (mocked Velocity); 🖐 V06 needs two real Mojang accounts |
| L28 | Two connections with the same name at the same time | separate handshake and auth sessions | ✅ LoginListenersSecurityTests |
| L29 | Premium name over IPv6 | online mode enforced, as over IPv4 | ✅ LoginListenersSecurityTests |
| L30 | Unexpected error at PreLogin | denied with `unexpectedLoginErrorKickMessage` | ✅ LoginListenersSecurityTests |
| L31 | Handshake session left by an earlier connection with the same id | dropped at PreLogin, never reused | ✅ LoginListenersSecurityTests |
| L32 | Premium account reached by a connection Mojang did not authenticate | refused with `unexpectedLoginErrorKickMessage`; nothing changes | ✅ LoginScenarioTests, AuthHandshakeSessionTests, LoginListenersSecurityTests |
| L33 | … with a new premium name | refused; no account stored (never one with the offline UUID as Mojang UUID) | ✅ LoginScenarioTests, AuthHandshakeSessionTests, LoginListenersSecurityTests |
| L34 | No handshake session at GameProfileRequest or LoginEvent | no exception; denied at `LoginEvent` ("Auth session expired") | ✅ LoginListenersSecurityTests |
| L35 | Unexpected error at GameProfileRequest, LoginEvent or PostLogin | handshake session dropped, connection denied, player disconnected | ✅ LoginListenersSecurityTests |
| L36 | Player without an auth session; one already disconnected during login (e.g. a denied hold) | cannot chat; gets no initial server and cannot connect to any server; the disconnected one without a warning or a second kick | ✅ SessionListenersSecurityTests; 🖐 proxy playtest |
| L37 | Unexpected error at PlayerChooseInitialServer or ServerPreConnect | no initial server, connection denied, player disconnected | ✅ SessionListenersSecurityTests |
| L38 | Another plugin's `LoginEvent` listener would allow a connection NavAuth denied | NavAuth's `LoginEvent` listener runs last (`priority = Short.MIN_VALUE`) and only ever denies; a connection another plugin denied stays denied | ✅ LoginListenersSecurityTests (annotation and behaviour); 🖐 V08 |
| L39 | Auth commands renamed, re-aliased or disabled in `commands.yml` | a player who is not logged in can run `login`, `register` and `2fa` only under their configured names and aliases (any letter case), not under replaced ones nor when disabled; the command list shows only those | ✅ CommandsListenersTests; 🖐 V08 |
| L40 | A profile API answers with an error status or an unexpected body | the lookup fails (`ProfileApiFetchException`), never "not found"; Mojang's own "not found" decides even when another API fails | ✅ MojangProfileServiceImplTest, MineToolsProfileServiceTest, CompositeProfileServiceTest |
| L41 | A cracked player registers a premium player's new name before the owner joins with it, while NavAuth still caches "not found" for the name | the cracked account keeps the name; the owner gets its password login (as L10) and cannot reach their own account until an admin acts | 🖐 proxy playtest; ❌ no automatic resolution |
| L42 | Three premium players rotate their names on Mojang | all three refused until one is resolved (as L19) | 🖐 proxy playtest; ❌ automatic resolution |
| L43 | Cracked account registered as PlayerA, renamed to PlayerB (keeps PlayerA's offline UUID); a new cracked player joins as PlayerA | gets a fresh version 3 UUID no account has, never PlayerB's; registers and logs in with it; PlayerB's account, password and 2FA unchanged; `PreAuthSessionEvent` carries the fresh UUID | ✅ LoginListenersSecurityTests, LoginScenarioTests |
| L44 | A new premium player whose Mojang UUID is an account's UUID (premium account forced cracked, renamed) | refused with `usernameUnavailableKickMessage`; until then a throwaway UUID; no auth session, no `PreAuthSessionEvent` | ✅ LoginListenersSecurityTests, LoginScenarioTests |
| L45 | A player who is not logged in: on the limbo, a command or plugin moves them to another server; with no server yet, Velocity tries another server because the limbo cannot be reached | on the limbo: the move is refused and the player stays, not disconnected; no server yet: refused and disconnected with `limboUnreachableError` | ✅ SessionListenersSecurityTests; 🖐 proxy playtest |
| L46 | Default `apiOrder` asks PlayerDB first: it finds the name; it answers HTTP 400 `minecraft.invalid_username`; it answers HTTP 500 `minecraft.api_failure` (it could not ask Mojang); it answers another 400, 404, 5xx or an unreadable body | found: its profile with Mojang's spelling, the others not asked; unknown name: not found, MineTools and Mojang asked next; `minecraft.api_failure`: no answer, the next APIs decide, PlayerDB stays first; error: a failure, never "not found" | ✅ PlayerDbProfileServiceTest, CompositeProfileServiceTest; 🖐 proxy playtest |
| L47 | A profile API answers HTTP 429 with `Retry-After` (PlayerDB) or without it (Mojang) | not asked until the header's time passed (1 s to 1 h), or for `rateLimitCooldown`, doubled per 429 in a row up to 10 min; the next API answers meanwhile; an answer ends the doubling; every API rate limited: the lookup fails at once without requests | ✅ ProfileApiCooldownsTest, CompositeProfileServiceTest, MojangProfileServiceImplTest, MineToolsProfileServiceTest; 🖐 proxy playtest |
| L48 | A profile API times out or fails | asked after the others for `failureCooldown` (`0s`: in its place), then in its place again; a rate-limited Mojang that was skipped gives no "not found" | ✅ ProfileApiCooldownsTest, CompositeProfileServiceTest; 🖐 proxy playtest |
| L70 | Offline encryption on: a cracked client of 1.20.5 to 26.3 (protocols 766–777) that ViaVersion does not translate | asked at PermissionsSetup: a request with NavAuth's 1024-bit key, a new 4-byte token per connection, authenticate = false; a correct answer switches Velocity's cipher on with the client's secret (both directions agree), the handler leaves the pipeline, the login goes on; `connectionEncryptedInfo` on join | ✅ OfflineEncryptionExchangeTests, OfflineEncryptionPolicyTests, OfflineEncryptionServiceTests, VelocityJarExchangeTests (Velocity's own codecs and cipher, needs `-PvelocityJar`); 🖐 V30 |
| L71 | Offline encryption on: online-mode connection, premium handshake reached offline, no handshake session, client older than 1.20.5, protocol 778 or newer, version translated by ViaVersion or unknown (also when the check throws), not Velocity's player object | not asked, nothing written; joins unencrypted as without the feature | ✅ OfflineEncryptionPolicyTests, OfflineEncryptionServiceTests, ViaVersionProbeTests; 🖐 V31–V33 |
| L72 | After the request: wrong verify token, a secret of 15, 17 or 32 bytes, data that does not decrypt, no answer within 10 s, Velocity's cipher fails to switch on, the exchange's handler removed by something else while the connection is open | disconnected with `offlineEncryptionFailedKickMessage`, one INFO line (name, protocol, reason; no IP, no key material); never continues unencrypted; the login waits until the connection is closed; a late answer is ignored | ✅ OfflineEncryptionExchangeTests, OfflineEncryptionServiceTests |
| L73 | Not safe to send: connection closed, not in LOGIN, Velocity's login past its start (Login Success sent, or another session handler active), cipher or compression already on, Velocity's handler missing, an exchange already running, an error before sending, the encoder refuses the request | nothing reaches the client; the player joins unencrypted; a WARN once per reason | ✅ OfflineEncryptionExchangeTests, OfflineEncryptionServiceTests |
| L74 | Other login packets arrive during the exchange; the client leaves during it | passed on to Velocity unchanged and in order; leaving ends the exchange, cancels the timeout and leaves nothing on the channel | ✅ OfflineEncryptionExchangeTests |
| L75 | Velocity build without a member offline encryption needs (class, method, field, field type, return type, an encoder that ignores the authenticate flag, the login session handler's state) | a startup WARN names the member, nobody is asked, logins work unencrypted, never a startup failure | ✅ ReflectiveVelocityLoginInternalsTests, VelocityJarExchangeTests (every member found in a real Velocity jar; a real login handler past its start is not asked) |
| L76 | Join notices | only while enabled, once, on the first server of the join; encrypted (Velocity's cipher in the pipeline, without the internals online mode) → `connectionEncryptedInfo`, premium players too; otherwise `connectionNotEncryptedInfo`; `''`, `[]`, `{}` or blank lines are not sent, a sound alone is; changed texts apply after `/navauth reload` | ✅ OfflineEncryptionServiceTests |
| L77 | A cracked connection encrypted by offline encryption | still offline for NavAuth: password login or register, never auto-login, a premium identity or a premium account; only offline encryption itself reads the cipher | ✅ CipherIsNotIdentityTests, OfflineEncryptionPolicyTests (premium handshakes never asked); L32, L33 |
| L78 | ViaVersion on the proxy at PermissionsSetup (its connection list is still empty then): no ViaVersion handler in the pipeline; its handlers with equal versions; different versions; versions not set; a handler without a readable connection; an older release (numbers, connection in a private field); handlers under other names | read from ViaVersion's handlers in the connection's pipeline: none → the client speaks Velocity's version; equal → asked; different → not asked; not set or unreadable → not asked; older releases read the same way; renamed handlers found by class | ✅ ViaVersionProbeTests; 🖐 V33 |
| L79 | NavAuth's RSA key over time | 1024 bits; the same key for an hour, then a new one; an exchange started with the old key still completes | ✅ RotatingKeyPairTests, OfflineEncryptionServiceTests |

### S — Account switches and account commands

| # | Case | Expected | Test |
| --- | --- | --- | --- |
| S01 | Cracked → premium (`/premium`) | same UUID, password removed | ✅ LoginScenarioTests |
| S02 | Cracked with 2FA → premium | only the 2FA secret kept | ✅ LoginScenarioTests |
| S03 | Premium → cracked (`/forcecracked`) | same UUID; password login, also from the Mojang account | ✅ LoginScenarioTests |
| S04 | Premium with 2FA → cracked | password set, 2FA kept | ✅ LoginScenarioTests |
| S05 | 2FA on a premium account | enabling requires credentials; disabling removes them | ✅ LoginScenarioTests |
| S06 | Disabling 2FA on a cracked account | password kept | ✅ LoginScenarioTests |
| S07 | Rename onto a name another account holds (any case) | `UsernameAlreadyTakenException` | ✅ LoginScenarioTests |
| S08 | Rename to the same name / to another letter case | refused / allowed | ✅ LoginScenarioTests |
| S09 | Cracked data moved onto a premium name (`/migrateuser`) | refused | ✅ LoginScenarioTests |
| S10 | Premium player switches themself to cracked | — | ❌ not supported |
| S11 | `/setup2fa` for a premium account (no password) | the setup starts without a password step | ✅ TwoFactorCommandsTests |
| S12 | Cracked account with only a 2FA secret | `/disable2fa` is refused (`twoFactorDisablePasswordRequiredError`) and the credentials stay; `/forcesetpassword` creates a credentials row when the account has none | ✅ TwoFactorCommandsTests, TwoFactorCredentialsTests |
| S13 | Registering a uuid under which a credentials row without a user exists | the row is replaced by the new credentials | ✅ LoginScenarioTests |

### P — Passwords, 2FA, hashing

| # | Case | Expected | Test |
| --- | --- | --- | --- |
| P01 | Every hasher (BCrypt, Argon2, SHA, LibreLogin SHA) | right password verifies, wrong one does not | ✅ `unit/crypto/*` |
| P02 | LibreLogin hash formats | converted hashes verify | ✅ LibreLoginSHACredentialsHasherTests, LibreLoginImportedHashesTests, LibreLoginSourceBackendTests (every form end to end) |
| P03 | Password rules (length, lowercase, digit, optional uppercase/special, whitespace) | as configured | ✅ ValidatorTests |
| P04 | TOTP codes, time window | | ✅ TOTP2FATests |
| P05 | Encryption queue: one task per player, removed on disconnect | | ✅ EncryptionQueueServiceTests |
| P06 | Hash moved to the configured algorithm on login | | ❌ not implemented |
| P07 | Too many login attempts, login/register timeout | kick with the configured message | 🖐 |
| P08 | `hashingAlgorithm` set to `SHA256`, `SHA512` or a LibreLogin SHA algorithm (they only check imported hashes) | `/register`, `/changepassword`, `/forcesetpassword`, `/forcecracked` answer `unexpectedErrorOccurred` (after `registeringInfo` for `/register`); the console logs an error naming the setting; no account or password changes | ✅ UserCredentialsServiceTests, PasswordHashingCommandsTests |
| P09 | Password of more than 72 bytes in UTF-8 with `BCRYPT` | refused by the password rules (`registerPasswordInvalidError`); a login with one is a wrong password, no error; 72 bytes work | ✅ ValidatorTests, BCryptCredentialsHasherTests |
| P10 | `/changepassword`, `/forcesetpassword`, `/forcecracked <name> <password>` with a password that breaks the rules | `registerPasswordInvalidError`; nothing is checked, hashed or stored; `/forcecracked` without a password still generates one | ✅ PasswordRulesCommandsTests |
| P11 | More simultaneous hashes than `encryptionQueueMinThreads` | the pool grows to `encryptionQueueMaxThreads`; further tasks wait in the queue | ✅ EncryptionQueueServiceTests |
| P12 | Three password changes write at the same moment | the third waits for one of the two `db` threads, none fails | ✅ DbExecutorTests |
| P13 | `/setup2fa` | the new secret is on the QR map (`otpauth://` URI with the config's account name and issuer); the chat text has no secret and points to `/verify2fa` | ✅ TwoFactorQrMapSetupTests |
| P14 | `/setup2fa` without PacketEvents | refused with `twoFactorSetupUnavailable`, no session started | ✅ TwoFactorQrMapSetupTests |
| P15 | `/generate2faqr` during a setup; `/verify2fa` with a wrong and a right code | the same map again; the map stays after a wrong code and goes when 2FA is enabled | ✅ TwoFactorQrMapSetupTests |
| P16 | QR on the 128×128 map: typical URI, 64-character issuer and account name, data too large | largest squares, then strongest error correction; decodes with ZXing; at least 2 px per square; too large is refused | ✅ QrMapRendererTests |

### D — Database and upgrades (each test runs on H2, SQLite, MySQL, MariaDB and PostgreSQL)

| # | Case | Expected | Test |
| --- | --- | --- | --- |
| D01 | Fresh empty database | V001 creates `navauth_users` and `navauth_credentials` exactly as 0.3.0 did, so fresh and upgraded installs have one schema for them; no session log | ✅ SchemaMigrationTests; schema compared with real 0.3.0 databases: V09 |
| D02 | Database shared with other plugins' tables | V001 still runs (baseline 0) | ✅ SchemaMigrationTests |
| D03 | OrmLite install with users, credentials and session log | baselined at 1; every row readable; session log untouched | ✅ SchemaMigrationTests |
| D04 | Migrating an up-to-date schema again | no change | ✅ SchemaMigrationTests |
| D05 | History table without the NavAuth tables | startup stops | ✅ SchemaMigrationTests |
| D06 | OrmLite install missing `navauth_credentials` | startup stops | ✅ SchemaMigrationTests |
| D07 | Duplicate names (any letter case) | lowest `uuid` wins, warning | ✅ UserRepositoryTests, LoginScenarioTests |
| D08 | Duplicate Mojang UUIDs | lowest `uuid` wins, warning | ✅ UserRepositoryTests |
| D09 | Exact-name lookup on MySQL/MariaDB (case-insensitive collation) | still exact | ✅ UserRepositoryTests |
| D10 | Saving an existing user | upsert by `uuid`, no duplicate | ✅ UserRepositoryTests |
| D11 | Dialect types (TINYINT/BOOLEAN, VARCHAR UUIDs, null Mojang UUID) | round-trip | ✅ UserRepositoryTests, UserCredentialsRepositoryTests |
| D12 | Credentials with only a 2FA secret; delete by user | | ✅ UserCredentialsRepositoryTests |
| D13 | UUIDs typed in upper case by hand in old rows | not found on PostgreSQL/H2/SQLite | ❌ untested, rare |
| D14 | MySQL accent-insensitive collation with a non-ASCII `usernamePattern` | names like `zolw`/`żółw` collide | ❌ note for admins; ASCII by default |
| D15 | `UNIQUE`, foreign key, `CHECK` constraints | | ❌ not implemented |
| D16 | Database type migration (`NAVAUTH` origin, e.g. H2 → MySQL), in chunks | every user and credentials row copied with all its values, also when a chunk starts with a NULL (H2 targets upsert row by row: an H2 batch `MERGE` turns later values of that column into NULL); a second run adds or changes nothing | ✅ NavAuthDatabaseMigratorTests (SQLite → H2), NavAuthDatabaseMigratorBackendTests (into and out of every database) |
| D17 | A transaction fails (e.g. the connection is lost) | the error surfaces once; the block never runs twice (Exposed `defaultMaxAttempts = 1`) | ✅ ExposedConfigTests |
| D18 | Migrations started on a thread whose context class loader cannot see NavAuth (Velocity's) | Flyway still finds its plugins and the scripts (it is given NavAuth's class loader) | ✅ SchemaMigrationTests |
| D19 | H2 file created by OrmLite: upper-case table and column names (`NAVAUTH_USERS.PASSWORDHASH`) | baselined at 1; every row readable (the H2 URL sets `CASE_INSENSITIVE_IDENTIFIERS=TRUE`) | ✅ H2OrmLiteUpgradeTests (H2 only) |
| D20 | `poolSize` of 1 | migrations and startup work (Flyway runs on its own short-lived pool of 2 connections) | ✅ DatabaseManagerPoolTests |
| D21 | A fresh MySQL or MariaDB install switches `driverType` between `MYSQL` and `MARIADB` | still starts: both read identical scripts, so Flyway's checksums match | ✅ SchemaMigrationTests (MySQL, MariaDB), MigrationScriptsTests |
| D22 | A fresh H2 database is used by 0.3.0 after a rollback, then by 0.4.0 again | V001 created OrmLite's upper-case tables, so 0.3.0 creates no second set (only its session log) and reads the accounts made on 0.4.0; 0.4.0 opens the file again | ✅ H2OrmLiteUpgradeTests (H2 only) |
| D23 | MySQL 8.4 with `ssl: false`, first login of the user after a server start (no cached login) | connects: the URL allows public key retrieval without TLS; with TLS it requires TLS | ✅ JdbcUrlTests, MySqlWithoutTlsTests |
| D24 | A fresh install rolled back to 0.3.0, which creates its session log, then started on 0.4.0 again | starts; version 1; the session log is left alone | ✅ SchemaMigrationTests |
| D25 | Many players register at the same moment on an empty table (MySQL/MariaDB lock gaps on a DELETE that finds no row) | every registration succeeds, no deadlock | ✅ UserCredentialsRepositoryTests (all five databases); 🖐 300 bots, proxy stress test |
| D26 | Database settings split from `general.yml` (H2 file with its own name) | `database.yml` opens the same database file; no `default` file is created | ✅ ConfigMigrationTests (H2) |

### C — Configs

| # | Case | Expected | Test |
| --- | --- | --- | --- |
| C01 | `general.yml` from 0.3.0 with `sessionsConfig` | loads; admin values kept; `sessionsConfig` stays in `general.yml`, unread | ✅ ConfigUpgradeTests |
| C02 | `messages.yml` without a key added later | default added; admin texts kept | ✅ ConfigUpgradeTests |
| C03 | Invalid `usernamePattern` | falls back to the Minecraft pattern | ✅ ValidatorTests |
| C04 | `messages.yml` from 0.3.0 with `configVersion` | loads; the leftover line stays and is ignored (in `general.yml`, `configVersion: 0` is the layout version: C08) | ✅ ConfigUpgradeTests |
| C05 | Message with placeholders and a literal `%`, or a `%NAME%` the code does not fill | renders; both stay as written; values are inserted literally | ✅ PlaceholdersTests |
| C06 | `general.yml` from 0.4.0 (`apiOrder` without PLAYERDB, no cooldown keys) | `premium-lookups.yml` keeps its `apiOrder` without PLAYERDB; `rateLimitCooldown` and `failureCooldown` added with their defaults | ✅ ConfigUpgradeTests |
| C07 | Fresh install (empty plugin folder) | every file created in the current layout with defaults, `configVersion` the latest version, no backup; a second start changes no byte | ✅ ConfigMigrationTests |
| C08 | `general.yml` of 0.3.0, 0.4.0 (fresh and upgraded from 0.3.0) and 0.5.0 before the split, non-default values in every section | every value is read from its new file (`database.yml`, `passwords.yml` with `encryptionQueueConfig`, `two-factor.yml`, `usernames.yml`, `premium-lookups.yml`) and equals the old one, typed and as raw YAML (durations, lists, `apiOrder` as set, quoted passwords, `'0'`); the rest stays in `general.yml` with `configVersion: 1`; `general.yml.bak-before-v1` is the old file byte for byte | ✅ ConfigUpgradeTests; 🖐 shaded jar on a real Velocity with an old `general.yml` |
| C09 | Second start after the split | no file changes, no new backup, no migration logged | ✅ ConfigUpgradeTests; 🖐 shaded jar on a real Velocity |
| C10 | The proxy stops at any write of the split (each new file, the backup, `general.yml`), also leaving a half-written temporary file; a file that cannot be replaced by a move (a mount point, a file held open) | the next start ends with exactly the files of an uninterrupted run, one backup, no warning; such a file is written in place and the split ends the same; a failed write leaves no temporary file | ✅ ConfigMigrationTests |
| C11 | A file of the new layout already exists when `general.yml` is split: with other settings (made by hand, or the defaults of an earlier start before an old `general.yml` was copied in) / with every value of its section (an interrupted run, extra keys) / without settings (empty, comments, `{}`, `---`, `~`) | other settings: startup stops before anything is written, one message names every such file and section and both ways out (no value in it); after removing the file the section moves, after removing the section the file is kept / kept as it is / filled from the section | ✅ ConfigMigrationTests; 🖐 shaded jar on a real Velocity (a default `database.yml` of an earlier start) |
| C12 | Unreadable YAML in `general.yml` or in an existing new file; `general.yml` not a mapping; a section that is not a mapping | startup stops with the file name, no line or value in the message; no file is written or changed | ✅ ConfigMigrationTests |
| C13 | `configVersion` not a whole number of 0 or more / newer than this NavAuth | startup stops / nothing migrated, a warning, no file changed | ✅ ConfigMigrationTests |
| C14 | Empty or partial `general.yml` (empty, `---`, `~` or comments only; some sections missing; an empty section) | present values move, missing ones get their defaults; an empty section is removed without a file; an empty file gets the version and no backup, a file without sections the version and a backup | ✅ ConfigMigrationTests |
| C15 | Unknown keys inside a section, flow style, quoted and block scalars, compound durations | move with their section and read back the same (unquoted `012345` reads as octal before and after) | ✅ ConfigMigrationTests; 🖐 shaded jar on a real Velocity (keys of other builds in `twoFactorAuthConfig`) |
| C16 | Downgrade: an older NavAuth wrote an old section back into `general.yml` of the new layout / the backup restored and the new files removed as the upgrade notes say, then upgraded again | ignored, a warning names the section and its file, the new file is read, no migration runs / the same files as after the first upgrade, the backup reused | ✅ ConfigMigrationTests |
| C17 | Backup name taken by another file | that file stays; the backup is `general.yml.bak-before-v1-2` | ✅ ConfigMigrationTests |
| C18 | `general.yml` is a symbolic link, a hard link or a mount point (a single-file Docker volume), with a migration pending | startup stops before anything is written; the message says why and points to the manual split; the shared file is unchanged. At the current version such a file starts as usual | ✅ ConfigMigrationTests (symbolic and hard links only where the system allows them; the mount check with its `/proc/self/mountinfo` parsing) |
| C19 | Config files on disk: POSIX file system with `general.yml` readable by its owner only; a new file that is a hard link; a config file after loading and after `/navauth reload` | new files and the backup get the same permissions; the link is written through, not replaced; the file is not left open (Windows can move and delete it) | ✅ ConfigMigrationTests (POSIX parts skipped on Windows) |
| C40 | Files of the release before offline encryption (no `offline-encryption.yml`, `messages.yml` without its three keys, an admin text) | `offline-encryption.yml` created with `enabled: false`; `messages.yml` gets `offlineEncryptionFailedKickMessage`, `connectionEncryptedInfo` and `connectionNotEncryptedInfo` with their defaults and keeps the admin text; no other file changes | ✅ ConfigUpgradeTests |
| C41 | `enabled: true` and an empty `connectionEncryptedInfo` set by the admin | both kept across restarts | ✅ ConfigUpgradeTests |

### A — API and events

| # | Case | Expected | Test |
| --- | --- | --- | --- |
| A01 | API listeners with different `@Subscribe` priorities | higher priority runs first, equal priorities in registration order; `EventPriority` constants usable from other packages | ✅ EventBusPriorityTests |
| A02 | No plugin holds the session (no listener, a listener without a hold, a hold released during the event, a listener that throws without holding) | the session starts at once, as before | ✅ PreAuthHoldServiceTests, PreAuthHoldsTests |
| A03 | Login or register session held | no time limit, no prompts; `/login`, `/2fa`, `/register` answer `cantUseThisCommandNowError`; starts with the full time limit once every hold is released and the player is on a limbo, whichever comes last; exactly once, also when both happen at the same moment | ✅ PreAuthHoldServiceTests, PreAuthHoldsTests; 🖐 proxy playtest |
| A04 | Several holds, released in any order; two holds with the same reason | starts after the last release; one hold released twice does not release the other | ✅ PreAuthHoldsTests |
| A05 | Premium player held | verified by Mojang (new account stored) but not authenticated, sent to a limbo; after the release authenticated, `UserAuthenticatedEvent`, transfer to the initial server | ✅ PreAuthHoldServiceTests; 🖐 proxy playtest |
| A06 | A hold denies the player, during the event or later | disconnected with the plugin's reason; nothing starts; the other holds end | ✅ PreAuthHoldServiceTests, PreAuthHoldsTests; 🖐 proxy playtest |
| A07 | A hold is never released | after `maxPreAuthHold` kicked with `preAuthHoldTimeoutError`; nothing starts | ✅ PreAuthHoldServiceTests; 🖐 proxy playtest |
| A08 | The player leaves while held; a hold taken after the event | nothing starts, the timeout does nothing; the late hold is refused (`IllegalStateException`) | ✅ PreAuthHoldServiceTests, PreAuthHoldsTests; 🖐 proxy playtest |
| A09 | Identity of the player in `PreAuthSessionEvent` | an existing premium owner has the stored UUID; a refused connection (identity mismatch, offline premium handshake, UUID of another account with its throwaway UUID) gets no event | ✅ LoginListenersSecurityTests |
| A10 | `holdUntil(reason, check)`: the check releases, denies with a reason, fails, is cancelled, completes with `null`, or completed before the call; the hold was released by hand first | release starts the session (at once if already complete); deny kicks with its reason; failure, cancel and `null` kick with `preAuthHoldFailedError` (logged); a hold that already ended ignores the check | ✅ PreAuthHoldServiceTests; 🖐 proxy playtest |
| A11 | A listener takes a hold and then throws; another listener holds too | that listener's hold denies: kicked with `preAuthHoldFailedError`, the other holds end, nothing starts | ✅ PreAuthHoldServiceTests; 🖐 proxy playtest |

### M — Migrators

| # | Case | Expected | Test |
| --- | --- | --- | --- |
| M01 | LibreLogin cracked player with a BCrypt password | password verifies after import | ✅ LibreLoginMigratorTests |
| M02 | LibreLogin premium player with a password (#46) | no password asked | ✅ LibreLoginMigratorTests, LibreLoginUserConversionTests |
| M03 | LibreLogin premium player with 2FA | only the 2FA secret | ✅ both |
| M04 | LibreLogin `RANDOM` UUID creator | LibreLogin UUID kept, Mojang UUID stored | ✅ LibreLoginUserConversionTests |
| M05 | Cracked row without password and 2FA | skipped | ✅ both |
| M06 | Name (any case), uuid or Mojang UUID already in NavAuth | skipped, existing account untouched | ✅ LibreLoginMigratorTests |
| M07 | Missing or invalid nickname or uuid, malformed premium uuid, unknown or missing hash algorithm, malformed hash or 2FA secret | row skipped and logged with the reason (no password data), counted in the summary; the other rows are imported, and a chunk of only skipped rows does not end the migration | ✅ LibreLoginMigratorTests |
| M08 | AuthMe, JPremium, nLogin, FastLogin, LimboAuth | | ❌ not implemented |
| M09 | Premium account an earlier LibreLogin import left with a password (#46); the owner joins, verified by Mojang | password removed, automatic login | ✅ LoginScenarioTests |
| M10 | … with 2FA | only the 2FA secret kept; asked for the code, never a password | ✅ LoginScenarioTests |
| M11 | … a connection Mojang did not verify (cracked client, offline, another account) | nothing changes | ✅ LoginScenarioTests |
| M12 | Cracked account with a password | password kept | ✅ LoginScenarioTests |
| M13 | LibreLogin `LOGIT-SHA-256` password (one SHA-256 of password + salt, a salt that is not hex) | password verifies after import (`LIBRELOGIN_LOGIT_SHA256`) | ✅ LibreLoginImportedHashesTests, LibreLoginSourceBackendTests |
| M14 | LibreLogin `SHA-*` or `LOGIT-*` row with a NULL salt | password verifies after import | ✅ LibreLoginImportedHashesTests, LibreLoginSourceBackendTests |
| M15 | `LOGIT-SHA-256` account imported by an earlier version (stored as PBKDF2 `SHA256`) | logs in with its password, no re-import | ✅ LibreLoginImportedHashesTests |
| M16 | LibreLogin's own table on SQLite, MySQL, MariaDB, PostgreSQL with every hash form (BCrypt-2A, Argon-2ID, SHA-256 with a 31-digit salt, SHA-512 of a non-ASCII password, LOGIT), cracked with 2FA only, premium with password and 2FA | every account logs in with its password, the premium one keeps only 2FA | ✅ LibreLoginSourceBackendTests; 🖐 data written by LibreLogin 0.24.0 itself (SQLite, MySQL 8.4, PostgreSQL 16) imported and logged in, proxy playtest |
| M17 | LibreLogin table without the `secret` column (before 2FA) | imported without 2FA secrets | ✅ LibreLoginSourceBackendTests |
| M18 | Names that differ only in letter case (PostgreSQL, SQLite sources) | the row with the lower uuid is imported, the other skipped | ✅ LibreLoginSourceBackendTests |
| M19 | 450 rows in chunks of 200 with a damaged row in the middle; the migration run again | 449 imported, 1 skipped; the second run imports nothing | ✅ LibreLoginSourceBackendTests |
| M20 | Unknown algorithm with a 2FA secret, `LOGIT-SHA-512`, BCrypt without salt, SHA hash that is not hex, empty `premium_uuid`, short secret | each row skipped, the rest imported | ✅ LibreLoginSourceBackendTests |
| M21 | A migration ends, normally or with an error | the source database's connection pool is closed (no idle connections left, a SQLite source file is released) | ✅ MigrationManagerTests, LibreLoginMigratorTests |

### Velocity runtime checks

Manual, with the shaded jar from `./gradlew :navauth-velocity:shadowJar` on the local network in
`navauth-velocity/docker-compose.yaml` (Velocity, Paper, limbo, PostgreSQL). Cracked clients can be
any offline-mode client; premium checks need real Mojang accounts (L27 needs two).

| # | Check |
| --- | --- |
| V01 | The jar starts on H2, SQLite, MySQL, MariaDB and PostgreSQL: fresh, shared schema, and on a 0.3.0 database (Flyway and Exposed find their relocated service files) |
| V02 | Cracked register, login, wrong password, 2FA setup and login; premium auto-login |
| V03 | An unauthenticated player cannot reach a non-limbo server |
| V04 | Disconnect during login or register closes the session and the hashing task |
| V05 | `/lookup profile` shows no IP; `/lookup sessions` no longer exists |
| V06 | L27: a premium account that is not the stored owner is kicked with `premiumUsernameOwnedByAnotherAccountError` |
| V07 | Premium auto-login and cracked login work over IPv6 like over IPv4 |
| V08 | With `login` renamed in `commands.yml`, a player who is not logged in logs in with the new name and alias; a plugin allowing every `LoginEvent` does not let a denied connection in |
| V09 | Upgrade from the released 0.3.0 jar on H2, SQLite, MySQL, MariaDB and PostgreSQL: accounts 0.3.0 created (BCRYPT, ARGON2, 2FA, premium) log in on 0.4.0; configs and the session log are kept; restart, rollback to 0.3.0 and upgrade again work; a fresh 0.4.0 database has exactly 0.3.0's `navauth_users` and `navauth_credentials` (and no session log) |
| V10 | Database type migration on a proxy (`/migration start`, `NAVAUTH`): accounts 0.3.0 created on H2, upgraded, copied to PostgreSQL, then from PostgreSQL to MySQL: every account (password, ARGON2, 2FA, premium, one made on the middle database) logs in on the target; a second run adds no duplicates |
| V11 | 2FA QR map (PacketEvents on the proxy): appears with the title in survival, creative and spectator on 1.21.x and a pre-1.20.5 client and scans; dropping, swapping, another hotbar slot, an inventory click, a server switch and the end of the setup give the backend's real item back |
| V12 | A plugin holds sessions through `PreAuthSessionEvent`: register, login and premium sessions held (no prompts, no time limit, `cantUseThisCommandNowError` for `/login`, `/2fa` and `/register`) start after the release; a premium player waits on the limbo unauthenticated and is auto-logged in after it; a deny and the `maxPreAuthHold` timeout kick with their reasons; two holds start after the second release; leaving while held ends the hold |
| V13 | L43 on a proxy: PlayerA registered and renamed to PlayerB with `/migrateuser`; a new PlayerA gets a fresh UUID, registers and logs in again with it; PlayerB still logs in with PlayerA's offline UUID and old password |
| V30 | Offline encryption on (the shaded jar): cracked clients of every version from 1.20.5 to 26.3 (bots and a real vanilla client) join encrypted (`cipher-decoder` in the pipeline, `isOnlineMode` false) and get `connectionEncryptedInfo`; register, login, wrong password, `/changepassword`, 2FA setup with the QR map and 2FA login work; the startup log has the "enabled" line and no WARN; tab heads show on 1.20.5–26.1, not on 26.2+ |
| V31 | Offline encryption on: premium players get exactly one Encryption Request (Velocity's), auto-login and `connectionEncryptedInfo`; a cracked client with a premium name fails Mojang as before and is never asked by NavAuth |
| V32 | Offline encryption on: a client older than 1.20.5 gets no request, `connectionNotEncryptedInfo` and logs in normally; `''` for both notices sends nothing; `enabled: false`: no request and no notices, logins as before |
| V33 | Offline encryption with ViaVersion and its backwards add-on on the proxy: a natively supported client is encrypted, a translated one is not and joins normally |
| V34 | Offline encryption on, 50 cracked bots joining: login time against the feature off (one extra round trip), no errors in the proxy log, no NavAuth handler left on any channel |
