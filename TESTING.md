# Testing NavAuth

Every edge case NavAuth must handle, where its test lives and how to run it. A change that adds a
case adds a row here and a test; a case without an automated test says how it is checked by hand
or what is missing. This file holds the scenarios and how they are checked, not a log of runs: no
dates, versions or results of a particular playtest (🖐 only says a case is checked by hand).

## Running the tests

| What | Command | Needs |
| --- | --- | --- |
| Everything in `navauth-common` | `./gradlew :navauth-common:test` | Docker (Testcontainers starts `mysql:8.4`, `mariadb:11.4`, `postgres:16-alpine`, `redis:7.4-alpine`) |
| Without Docker | the same command: the MySQL, MariaDB and PostgreSQL classes are skipped (`@Testcontainers(disabledWithoutDocker = true)`) | nothing |
| One class | `./gradlew :navauth-common:test --tests 'integration.auth.LoginScenarioTests'` | |
| Velocity listeners | `./gradlew :navauth-velocity:test` | nothing |
| Standard jar loader | `./gradlew :navauth-loader:test` | nothing |
| Standard jar build check | `./gradlew :navauth-velocity:standardJar` (part of `build`) | nothing |
| Standard jar libraries on Maven Central | `./gradlew :navauth-velocity:verifyLibraryDownloads` | internet |
| Offline encryption against a real Velocity | `./gradlew :navauth-velocity:test --tests 'unit.offlineencryption.*' -PvelocityJar=<velocity.jar>` | a Velocity proxy jar (`VelocityJarExchangeTests` is skipped without it); run it after every Velocity update |
| Seed a database for a playtest | `./gradlew :navauth-common:seedDatabase -PseedArgs="driver=MYSQL url=jdbc:… user=… password=… release=0.4.0 count=300 problems=true out=<file.tsv>"` | an empty database (refused when it has NavAuth tables); writes a TSV of names, passwords, Mojang UUIDs and 2FA secrets |
| Whole build, formatting | `./gradlew build`, `./gradlew formatAll` | |

Reports: `navauth-common/build/reports/tests/test/index.html`,
`navauth-velocity/build/reports/tests/test/index.html`.

## Test layers

| Layer | Where (`navauth-common/src/test/kotlin/`) | Runs on | Proves |
| --- | --- | --- | --- |
| Unit | `unit/**` | JVM only | pure rules: hashers, validators, LibreLogin conversion, handshake identity check, config upgrades |
| Login scenarios | `integration/auth/LoginScenarioTests` | real services, H2, fake Mojang API | every username / premium / cracked path end to end |
| Repositories and schema | `integration/database/*`, one subclass per backend in `RepositoryIntegrationTestBackends.kt` (`Cached…` ones behind the read cache) | H2, SQLite in-process; MySQL, MariaDB, PostgreSQL in Docker | SQL and dialect differences, installs and upgrades |
| Caches | `integration/cache/*`, `unit/redis/*`, `unit/mojang/ProfileCacheTest` | H2, fake Redis (`FakeSharedRedis`, `FakeSharedProfileTier`) | what the caches answer, what drops them and when, security reads bypassing them |
| Redis | `integration/redis/*` | a real Redis in Docker; two cache stacks act as two proxies | sharing, invalidations between proxies, outages, ACL, passwords |
| Migrators | `integration/migrate/*` | SQLite source → H2 target | imports from other auth plugins |
| Velocity listeners | `navauth-velocity/src/test/kotlin/unit/**` | JVM only, mocked Velocity API | session ids, fail-closed login and session listeners, listener priorities, commands allowed before login |
| Standard jar loader | `navauth-loader/src/test/kotlin/**` | JVM only, fake repository, local HTTP server | library verification, downloads, runtime relocation, `libraries.properties`, refused logins when loading fails |
| Standard jar build check | `standardJar` task | the build | every class a downloaded library provides is byte-identical to the fat jar's after runtime relocation; no library adds an entry or service provider the fat jar lacks |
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
fake after a change on "Mojang"; `addSharedAnswer(name, profile)` is an answer another proxy shared
through Redis. `join` reads the account through the read cache like PreLogin and confirms a cached
copy like GameProfileRequest (`JoinAgain` when it is outdated); a change made by another proxy is
a write past the cache (`UserRepositoryImpl`). When the Velocity listeners change, keep `join` in
step.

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
| L25 | Two connections register the same new name at once | one account: the database refuses the second (`UsernameAlreadyTakenException`) | ✅ UserRepositoryTests, SchemaConstraintsTests (the second insert, any letter case) |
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
| L60 | PreLogin decides on a cached copy of the account that still matches the database | the join goes on; GameProfileRequest reads the account and continues with the current row | ✅ LoginListenersSecurityTests, LoginScenarioTests |
| L61 | Cached premium copy of an account switched to cracked on another proxy (no Redis), the owner joins from the Mojang account | asked to join again once (no handshake session, LoginEvent denies), the copy is dropped; then a password login, never an auto-login | ✅ LoginScenarioTests, LoginListenersSecurityTests |
| L62 | Cached cracked copy of an account switched to premium on another proxy; a refusal decided on a cached copy | decided again on the database: online mode, a cracked client fails Mojang, the owner logs in premium; never a password login | ✅ LoginScenarioTests, LoginListenersSecurityTests |
| L63 | A rename at PreLogin (Mojang name or letter case changed) on a cached copy older than a change made elsewhere | nothing written, kicked with `authSessionExpired`; the change made elsewhere stays | ✅ LoginScenarioTests, CacheSecurityBypassTests, LoginListenersSecurityTests |
| L64 | Profile answer shared by another proxy through Redis that names the previous owner of a reclaimed name, or says "not found" for it | the stored identity is never handed out (identity mismatch); a cracked client fails Mojang | ✅ LoginScenarioTests |
| L65 | Profile answer read from Redis that would rename an account or link one (outdated or forged, also one marked Mojang-verified) | the name is looked up again without shared answers; no rename on the shared answer alone; an API failure then refuses (`ProfileAPIFailure`); `/premium` and `/forcepremium` never use a shared answer; only a login this proxy verified may rename | ✅ UsernameResolutionServiceIntegrationTests, LoginScenarioTests, CompositeProfileServiceTest, ProfileCacheTest, RedisProfileCacheTests |
| L66 | Premium login verified by Mojang, also one refused afterwards | name and UUID stored as a verified answer; other proxies drop a different copy; an offline connection stores nothing | ✅ LoginListenersSecurityTests, ProfileCacheTest, RedisProfileCacheTests |
| L67 | Several proxies on one Redis look up the same name | the profile APIs are asked once per network; a shared "not found" serves only joins, commands ask the APIs | ✅ RedisProfileCacheTests |
| L68 | Profile cache: found and not-found TTLs, `profileCacheMaxSize`, `0s` / `0`, a shared entry with less time left, an invalidation that lands while Redis answers | each answer expires on its own TTL; at most the size; nothing kept with 0; memory keeps a shared entry only for its remaining time; a Redis answer read before an invalidation is not kept | ✅ ProfileCacheTest |
| L69 | Two real proxies, one database, one Redis: joins, a password change and `/forcecracked` on one, then joins on the other | the other proxy uses the new state at once | ✅ RedisDatabaseCacheTests (two cache stacks on one Redis and one database); 🖐 two real proxies (`/lookup` on one shows a `/forcecracked` made on the other at once, logins use a password set on the other) |
| L70 | Offline encryption on: a cracked client of 1.20.5 to 26.3 (protocols 766–777) that ViaVersion does not translate, also while the 26.4 key exchange is available | asked at PermissionsSetup with the RSA exchange: a request with NavAuth's 1024-bit key, a new 4-byte token per connection, authenticate = false; a correct answer switches Velocity's cipher on with the client's secret (both directions agree), the handler leaves the pipeline, the login goes on; `connectionEncryptedInfo` on join | ✅ OfflineEncryptionExchangeTests, OfflineEncryptionPolicyTests, OfflineEncryptionServiceTests, VelocityJarExchangeTests (Velocity's own codecs and cipher, needs `-PvelocityJar`); 🖐 V30 |
| L71 | Offline encryption on: online-mode connection, premium handshake reached offline, no handshake session, client older than 1.20.5, protocol 779 or newer or a snapshot protocol, protocol 778 without Velocity's 26.4 key exchange, version translated by ViaVersion or unknown (also when the check throws), not Velocity's player object | not asked, nothing written; joins unencrypted as without the feature | ✅ OfflineEncryptionPolicyTests, OfflineEncryptionServiceTests, ViaVersionProbeTests; 🖐 V31–V33 |
| L72 | After the request: wrong verify token, a secret of 15, 17 or 32 bytes, data that does not decrypt, no answer within 10 s, Velocity's cipher fails to switch on, the exchange's handler removed by something else while the connection is open | disconnected with `offlineEncryptionFailedKickMessage`, one INFO line (name, protocol, reason; no IP, no key material); never continues unencrypted; the login waits until the connection is closed; a late answer is ignored | ✅ OfflineEncryptionExchangeTests, OfflineEncryptionServiceTests |
| L73 | Not safe to send: connection closed, not in LOGIN, Velocity's login past its start (Login Success sent, or another session handler active), cipher or compression already on, Velocity's handler missing, an exchange already running, an error before sending, the encoder refuses the request | nothing reaches the client; the player joins unencrypted; a WARN once per reason | ✅ OfflineEncryptionExchangeTests, OfflineEncryptionServiceTests |
| L74 | Other login packets arrive during the exchange; the client leaves during it | passed on to Velocity unchanged and in order; leaving ends the exchange, cancels the timeout and leaves nothing on the channel | ✅ OfflineEncryptionExchangeTests |
| L75 | Velocity build without a member offline encryption needs (class, method, field, field type, return type, an encoder that ignores the authenticate flag, the login session handler's state) | a startup WARN names the member, nobody is asked, logins work unencrypted, never a startup failure | ✅ ReflectiveVelocityLoginInternalsTests, VelocityJarExchangeTests (every member found in a real Velocity jar; a real login handler past its start is not asked) |
| L76 | Join notices | only while enabled, once, on the first server of the join; encrypted (Velocity's cipher in the pipeline, without the internals online mode) → `connectionEncryptedInfo`, premium players too; otherwise `connectionNotEncryptedInfo`; `''`, `[]`, `{}` or blank lines are not sent, a sound alone is; changed texts apply after `/navauth reload` | ✅ OfflineEncryptionServiceTests |
| L77 | A cracked connection encrypted by offline encryption | still offline for NavAuth: password login or register, never auto-login, a premium identity or a premium account; only offline encryption itself reads the cipher | ✅ CipherIsNotIdentityTests, OfflineEncryptionPolicyTests (premium handshakes never asked); L32, L33 |
| L78 | ViaVersion on the proxy at PermissionsSetup (its connection list is still empty then): no ViaVersion handler in the pipeline; its handlers with equal versions; different versions; versions not set; a handler without a readable connection; an older release (numbers, connection in a private field); handlers under other names | read from ViaVersion's handlers in the connection's pipeline: none → the client speaks Velocity's version; equal → asked; different → not asked; not set or unreadable → not asked; older releases read the same way; renamed handlers found by class | ✅ ViaVersionProbeTests; 🖐 V33 |
| L79 | NavAuth's RSA key over time | 1024 bits; the same key for an hour, then a new one; an exchange started with the old key still completes | ✅ RotatingKeyPairTests, OfflineEncryptionServiceTests |
| L80 | A login (password, 2FA code or both) whose stored credentials were changed or removed after the login session read them (another proxy, an admin command) | not logged in, whether the old or the new password (or a wrong one) was typed, and no attempt is used; the player is kicked with `loginCredentialsChangedError` and checks a new session when joining again | ✅ LoginAuthSessionTests, PasswordRehashTests (H2, SQLite, MySQL, MariaDB, PostgreSQL); 🖐 proxy playtest |
| L81 | Offline encryption on: a cracked 26.4 client (protocol 778) on a Velocity build with 26.4 | asked at PermissionsSetup with the key exchange: a 26.4 request with server id `server`, a new X25519 key and salt per connection, authenticate = false; the signature is checked (constant time) against keys made with the Login Start name and the client's protocol; then only Apply Options (encryption) is written; at Options Applied (consumed by NavAuth) Velocity's cipher goes on with a key and IV per direction (both directions agree), the handler leaves the pipeline, the login goes on. The tests' own 26.4 client matches vanilla's known answers | ✅ OfflineKeyExchangeTests, KeyExchangeKeysTests, OfflineEncryptionPolicyTests, OfflineEncryptionServiceTests, VelocityJarExchangeTests (Velocity's own 26.4 codecs, key exchange and cipher, needs `-PvelocityJar` with a 26.4 build); 🖐 V35 |
| L82 | After a 26.4 request: a signature made for another name, another protocol or authenticate = true, a changed signature, an X448, malformed or empty key, Options Applied before Apply Options, a second Encryption Response, no answer or no Options Applied within 10 s, Apply Options that cannot be written, Velocity's cipher fails to switch on; the client leaves before or after Apply Options | disconnected with `offlineEncryptionFailedKickMessage` (a refused answer gets no Apply Options), never continues unencrypted, a late packet is ignored; leaving ends the exchange and cancels the timeout | ✅ OfflineKeyExchangeTests, OfflineEncryptionServiceTests, VelocityJarExchangeTests |
| L83 | Velocity build without the 26.4 key exchange (4.1.2: protocol 778 unknown; or a missing class, method, an encoder that does not write salt, server id, key and flag in 26.4's order, Apply Options not encoded as the encryption option alone) | one startup line names the member and the "enabled" line says 1.20.5 to 26.3; 26.4 players are not asked (never a per-player WARN); 1.20.5–26.3 keep the RSA exchange; never a startup failure | ✅ ReflectiveVelocityLoginInternalsTests, VelocityJarExchangeTests (Found with a 26.4 jar, Missing with a 4.1.2 jar), OfflineEncryptionPolicyTests, OfflineEncryptionServiceTests |
| L84 | Offline encryption on, Velocity with 26.4, PacketEvents: not installed; installed without 26.4 (2.14.0: `ClientVersion.getById(778)` gives 777); installed with 26.4; a release whose check throws | not installed or with 26.4: the key exchange runs; without 26.4 or a check that throws: the "enabled" line says 1.20.5 to 26.3 plus one INFO line naming the PacketEvents version and 2.15.0, 26.4 players join unencrypted (never disconnected, never a per-player line), 1.20.5–26.3 keep RSA | ✅ PacketEventsCompatibilityTests; 🖐 V35 |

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
| S13 | Credentials without an account | refused by the database (foreign key), through the repositories and by plain SQL; registering stores the account, then its credentials; an account with credentials cannot be deleted (D74) | ✅ LoginScenarioTests, SchemaConstraintsTests |
| S21 | `/navauth cache stats` from the console (or RCON); from a player who holds `navauth.admin.cache` | entries, hits and misses of both caches, the Redis state; the Redis address without user name or password / "This command can only be executed from console.", no cache read | ✅ CacheAdminCommandTests; 🖐 console and a player on the shaded jar |
| S22 | Account commands and `/lookup` while the cache holds an outdated copy | `/forcecracked`, `/forcepremium`, `/forcesetpassword`, `/migrateuser`, `/premium` resolve the account from the database; `/lookup` may show the copy | ✅ CacheSecurityBypassTests |
| S23 | Account switched to cracked (`/forcecracked`) on proxy A while A's messages do not reach Redis (circuit open, refused); the player joins proxy B with a cracked client | B may still force online mode on its premium copy (the cracked client fails Mojang) until Redis takes A's messages again; then every proxy drops every cached account and the player gets the password login; A keeps entries only `ttlWithoutRedis` meanwhile | ✅ DatabaseReadCacheTests, CacheInvalidationBusTest, RedisProfileCacheTests |
| S31 | `/premium` or `/forcepremium` while another account takes the same Mojang account (between the check and the write) | the database refuses it; `mojangAccountAlreadyLinkedError` / `adminCmdMojangAccountAlreadyLinkedError`, no success message | ✅ PremiumMigrationCommandsTests, UserRepositoryTests, SchemaConstraintsTests |
| S32 | Cracked accounts with a 2FA secret but no usable password: as stored, and made by the cleanup (a premium account with 2FA that shared a Mojang UUID, 2FA next to a password without its algorithm) | listed as "2FA only" in the plan and under `accountsToCheck` in `pending-database-changes.yml` with the accounts nobody can log in to (in the startup log when no row needs changing); never changed | ✅ AccountIntegrityTests, DatabaseChangesApprovalTests; 🖐 shaded jar on a real Velocity (H2) |

### P — Passwords, 2FA, hashing

| # | Case | Expected | Test |
| --- | --- | --- | --- |
| P01 | Every hasher (BCrypt, Argon2, SHA, LibreLogin SHA) | right password verifies, wrong one does not | ✅ `unit/crypto/*` |
| P02 | LibreLogin hash formats | converted hashes verify | ✅ LibreLoginSHACredentialsHasherTests, LibreLoginImportedHashesTests, LibreLoginSourceBackendTests (every form end to end) |
| P03 | Password rules (length, lowercase, digit, optional uppercase/special, whitespace) | as configured | ✅ ValidatorTests |
| P04 | TOTP codes, time window | | ✅ TOTP2FATests |
| P05 | Encryption queue: one task per player, removed on disconnect | | ✅ EncryptionQueueServiceTests |
| P06 | Hash moved to the configured algorithm on login (`rehashOnLogin`) | a login with the right password stores the password with `hashingAlgorithm` and its settings once the player is logged in; the same password verifies, a wrong one does not | ✅ PasswordRehashTests (all five databases), LoginAuthSessionTests |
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
| P20 | Needs-rehash decision per hasher: BCrypt cost, Argon2 type, version, `m`, `t`, `p`, hash length; every other algorithm; a configured algorithm that cannot hash | lower cost or another algorithm → rehash; same or stronger settings → kept (lowering a setting rehashes nothing); `hashingAlgorithm` other than `BCRYPT`/`ARGON2` → nothing rehashed | ✅ BCryptCredentialsHasherTests, Argon2CredentialsHasherTests, PasswordRehashDecisionTests |
| P21 | Login with a wrong password, a 2FA code used up meanwhile, or a 2FA-only login | no rehash, the stored hash is unchanged | ✅ LoginAuthSessionTests, PasswordRehashTests |
| P22 | Every imported or older format (BCrypt, PBKDF2 SHA, LibreLogin SHA-256/512, LogIt) with `ARGON2` configured; Argon2 with `BCRYPT` configured; weaker Argon2 settings | stored with the configured algorithm and settings, the same password verifies, the 2FA secret stays | ✅ PasswordRehashTests (all five databases) |
| P23 | The password is changed or removed between the login and the rehash's write, or both are queued at the same moment | the change is kept, the rehash writes nothing over it | ✅ PasswordRehashTests, UserCredentialsRepositoryTests (all five databases) |
| P24 | Encryption queue saturated (`encryptionQueueMaxThreads` tasks waiting) | the rehash is skipped, logins and commands run first, the next login rehashes; a queued rehash runs after every waiting task, holds no player's slot and stays queued when the player leaves | ✅ EncryptionQueueServiceTests, PasswordRehashTests |
| P25 | Two logins of one account while its rehash is still queued | one rehash, the second login queues none | ✅ PasswordRehashTests |
| P26 | `rehashOnLogin: false` | nothing is rehashed | ✅ PasswordRehashTests |
| P27 | Rehashing fails to start, the new hash fails, or its write fails | the login succeeds; the old hash stays; the next login tries again | ✅ LoginAuthSessionTests, UserCredentialsServiceTests |
| P28 | Proxy start | one console line with the stored passwords per algorithm, `hashingAlgorithm` and `rehashOnLogin`; counted in the background | ✅ UserCredentialsServiceTests, UserCredentialsRepositoryTests, PasswordRehashTests (all five databases) |
| P29 | `BCRYPT` configured, a stored Argon2 or imported hash of a password longer than 72 bytes | the login succeeds; no rehash and no warning, the old hash stays and keeps verifying | ✅ PasswordRehashTests, BCryptCredentialsHasherTests |
| P30 | A wrong 2FA code | the error comes last: never a "logging in" line after it | 🖐 proxy playtest |

### D — Database and upgrades (each test runs on H2, SQLite, MySQL, MariaDB and PostgreSQL)

| # | Case | Expected | Test |
| --- | --- | --- | --- |
| D01 | Fresh empty database | V001 creates `navauth_users` and `navauth_credentials` exactly as 0.3.0 did, so fresh and upgraded installs have one schema for them; no session log | ✅ SchemaMigrationTests; schema compared with real 0.3.0 databases: V09 |
| D02 | Database shared with other plugins' tables | V001 still runs (baseline 0) | ✅ SchemaMigrationTests |
| D03 | OrmLite install with users, credentials and session log | baselined at 1; every row readable; session log untouched | ✅ SchemaMigrationTests |
| D04 | Migrating an up-to-date schema again | no change | ✅ SchemaMigrationTests |
| D05 | History table without the NavAuth tables | startup stops | ✅ SchemaMigrationTests |
| D06 | OrmLite install missing `navauth_credentials` | startup stops before anything is migrated | ✅ SchemaMigrationTests |
| D07 | Duplicate names (any letter case) | the database refuses the second account (`insert` and `update`: `UsernameAlreadyTakenException`), the first stays; on a schema without the constraints (an older NavAuth wrote to it) lookups take the lowest `uuid` with a warning | ✅ UserRepositoryTests, LoginScenarioTests, SchemaConstraintsTests |
| D08 | Duplicate Mojang UUIDs | the database refuses the second account (`MojangAccountAlreadyLinkedException`); cracked accounts (NULL) are not limited; without the constraints lookups take the lowest `uuid` | ✅ UserRepositoryTests, SchemaConstraintsTests |
| D09 | Exact-name lookup on MySQL/MariaDB (case-insensitive collation) | still exact | ✅ UserRepositoryTests |
| D10 | Changing an existing account (`update`, credentials `save`); the same values again; an account that does not exist | only the row with that uuid changes, no other row (no upsert); unchanged values succeed; `update` of a missing account fails and creates nothing, `save` of new credentials inserts them | ✅ UserRepositoryTests, UserCredentialsRepositoryTests |
| D11 | Dialect types (TINYINT/BOOLEAN, VARCHAR UUIDs, null Mojang UUID) | round-trip | ✅ UserRepositoryTests, UserCredentialsRepositoryTests |
| D12 | Credentials with only a 2FA secret; delete by user | | ✅ UserCredentialsRepositoryTests |
| D13 | UUIDs typed in upper case by hand in old rows | not found on PostgreSQL/H2/SQLite | ❌ untested, rare |
| D14 | MySQL accent-insensitive collation with a non-ASCII `usernamePattern` | names like `zolw`/`żółw` collide | ❌ note for admins; ASCII by default |
| D15 | `UNIQUE`, foreign key, `CHECK` constraints (version 4) | fresh install has all of them; refused: a second name in any letter case, a second Mojang UUID, credentials without an account, a password without its algorithm (also with 2FA), an algorithm without a password, a row without password and 2FA; a refused row's error shows no hash or 2FA secret (PostgreSQL `logServerErrorDetail=false`) | ✅ SchemaConstraintsTests |
| D16 | Database type migration (`NAVAUTH` origin, e.g. H2 → MySQL), in chunks | every user and credentials row copied with all its values, also when a chunk starts with a NULL; a second run into the filled database is refused and changes nothing (M31) | ✅ NavAuthDatabaseMigratorTests (SQLite → H2), NavAuthDatabaseMigratorBackendTests (into and out of every database) |
| D17 | A transaction fails (e.g. the connection is lost) | the error surfaces once; the block never runs twice (Exposed `defaultMaxAttempts = 1`) | ✅ ExposedConfigTests |
| D18 | Migrations started on a thread whose context class loader cannot see NavAuth (Velocity's) | Flyway still finds its plugins and the scripts (it is given NavAuth's class loader) | ✅ SchemaMigrationTests |
| D19 | H2 file created by OrmLite: upper-case table and column names (`NAVAUTH_USERS.PASSWORDHASH`) | baselined at 1; every row readable (the H2 URL sets `CASE_INSENSITIVE_IDENTIFIERS=TRUE`) | ✅ H2OrmLiteUpgradeTests (H2 only) |
| D20 | `poolSize` of 1 | migrations and startup work (Flyway runs on its own short-lived pool of 2 connections) | ✅ DatabaseManagerPoolTests |
| D21 | A fresh MySQL or MariaDB install switches `driverType` between `MYSQL` and `MARIADB` | still starts: both read identical scripts, so Flyway's checksums match | ✅ SchemaMigrationTests (MySQL, MariaDB), MigrationScriptsTests |
| D22 | A fresh H2 database is used by 0.3.0 after a rollback, then by 0.4.0 again | V001 created OrmLite's upper-case tables, so 0.3.0 creates no second set (only its session log) and reads the accounts made on 0.4.0; 0.4.0 opens the file again | ✅ H2OrmLiteUpgradeTests (H2 only) |
| D23 | MySQL 8.4 with `ssl: false`, first login of the user after a server start (no cached login) | connects: the URL allows public key retrieval without TLS; with TLS it requires TLS | ✅ JdbcUrlTests, MySqlWithoutTlsTests |
| D24 | A fresh install rolled back to 0.3.0, which creates its session log, then started on 0.4.0 again | starts; version 1; the session log is left alone | ✅ SchemaMigrationTests |
| D25 | Many players register at the same moment on an empty table (MySQL/MariaDB lock gaps on a DELETE that finds no row) | every registration succeeds, no deadlock | ✅ UserCredentialsRepositoryTests (all five databases); 🖐 300 bots, proxy stress test |
| D26 | Database settings of `general.yml` (H2 file with its own name) after the rename to `config.yml` | `databaseConfig` opens the same database file; no `default` file is created | ✅ ConfigMigrationTests (H2) |
| D40 | Every repository test again behind the read cache, reads through the cached methods | the same results as without the cache | ✅ Cached…RepositoryTests (all five databases) |
| D41 | Cached read: hit, expiry; plain reads | memory until the entry expires (5 s without Redis); plain reads always ask the database and refresh the cache | ✅ DatabaseReadCacheTests |
| D42 | A second account for a cached name is refused by the database | the cache keeps answering the database's row | ✅ DatabaseReadCacheTests |
| D43 | Rename, premium switch, cracked switch | the old and the new name are dropped; the next cached read sees the change | ✅ DatabaseReadCacheTests |
| D44 | Credentials inserted, password changed, 2FA changed, credentials deleted | the cached summary (has a password, has 2FA) is dropped each time; the cache never holds the hash or the 2FA secret | ✅ DatabaseReadCacheTests |
| D45 | A write in a transaction that rolls back / commits | rollback: the cache is untouched and nothing is published; commit: dropped only after the commit; reads inside the transaction never use or fill the cache | ✅ DatabaseReadCacheTests |
| D46 | A read that started before a commit caches its old row after the commit's invalidation | not cached | ✅ DatabaseReadCacheTests |
| D47 | "No account with this name" | not cached with `negativeTtl` `0s`; otherwise at most `negativeTtl`; a registration of the name drops it | ✅ DatabaseReadCacheTests |
| D48 | `maxSize` (also a huge one); `enabled: false` | at most `maxSize` accounts, no overflow; disabled: every read asks the database | ✅ DatabaseReadCacheTests |
| D49 | Many registrations at the same moment, each in its own transaction | each one is seen through the cache | ✅ DatabaseReadCacheTests |
| D50 | An account changes on proxy A, with Redis | B's cached account and credentials are dropped at once, the old name included; entries live `ttl` | ✅ DatabaseReadCacheTests, RedisDatabaseCacheTests |
| D51 | Redis subscription lost (Redis frozen or down), then back | everything is dropped both times; entries live `ttlWithoutRedis` while it is lost | ✅ DatabaseReadCacheTests, RedisDatabaseCacheTests |
| D52 | An import writes more than 256 accounts in one transaction; an import ends, also with an error | one "drop everything" message instead of one per account; every proxy drops every cached account | ✅ DatabaseReadCacheTests, MigrationManagerTests |
| D53 | Password check, 2FA state, premium state and name lookups while the cache holds an outdated copy (changed behind it) | each reads the database: the old password fails, disabled 2FA is not asked, the switch is seen, a freed name is free | ✅ CacheSecurityBypassTests |
| D54 | An invalidation of proxy A that Redis drops or refuses (circuit open, not connected, no permission), then Redis takes A's messages again | A counts as not coherent (entries live `ttlWithoutRedis`, one warning); the next health check that gets an answer makes A publish "drop every account" and "drop every premium answer"; every proxy drops its copies | ✅ DatabaseReadCacheTests, CacheInvalidationBusTest, RedisProfileCacheTests |
| D60 | Upgrade from 0.3.0 (OrmLite), 0.4.0 (V001) and version 3, seeded with every kind of problem row: one name in three letter cases, one Mojang UUID on three accounts, a Mojang UUID and a name colliding, credentials without an account, a password without algorithm (with and without 2FA), an algorithm without password, rows with neither password nor 2FA (premium and cracked), valid accounts | version 4, every constraint present; every account reachable by uuid; the lowest uuid keeps a name or Mojang UUID, the others get `~` + 15 hex digits of their uuid (all 32 when taken), shared Mojang UUIDs become cracked; credentials moved or corrected with a byte-identical copy and the reason in `navauth_credentials_orphans`; the premium account left without credentials logs in automatically; a real BCrypt password verifies and 2FA secrets are unchanged | ✅ SchemaConstraintsTests; 🖐 shaded jar on a real Velocity (H2 and SQLite databases with 0.3.0's tables and these rows) |
| D61 | Many first credentials saves at the same moment on an empty table (MySQL/MariaDB gap locks, SQLite `SQLITE_BUSY`) | every save succeeds | ✅ UserCredentialsRepositoryTests (all five databases) |
| D62 | Every repository test on a database upgraded from 0.3.0 with the problem rows | the same results as on a fresh one | ✅ Upgraded…RepositoryTests (all five databases) |
| D63 | Upgrade of a database without problem rows | no row changed, no backup row | ✅ SchemaConstraintsTests |
| D64 | A start stops in the middle of version 4 (MySQL, MariaDB and H2 commit each DDL statement: cleanup and unique indexes done, the foreign key failed) | the next start removes the failed history row, runs version 4 again and finishes it; the cleanup is not repeated (every backup row exists once) | ✅ SchemaConstraintsTests (H2, MySQL, MariaDB) |
| D65 | Version 4 fails on PostgreSQL or SQLite | everything is rolled back (version 3, rows unchanged, no backup row); the next start runs it | ✅ SchemaConstraintsTests (PostgreSQL, SQLite) |
| D66 | Rollback: a NavAuth that knows only V001 on a database at version 4 | starts (Flyway warns that the schema is newer), reads and writes accounts | ✅ SchemaConstraintsTests |
| D67 | The account cleanup's plan on the problem rows | counts 3 / 3 / 1 / 5 and 5 cracked accounts without a usable password; the exact renames, credentials changes, automatic logins, accounts nobody can log in to and accounts with 2FA only; no hash or secret in any line; nothing changed; a clean database has nothing to fix | ✅ AccountIntegrityTests (all five databases) |
| D68 | The cleanup applied on its own (`AccountIntegrity.apply`), then again | the same result as the upgrade (D60), counts 0, every proxy drops its cached accounts once; the second run changes nothing | ✅ AccountIntegrityTests |
| D69 | Rows change between the plan and the fix | those rows are skipped with a warning, the rest applied | ✅ AccountIntegrityTests |
| D70 | Names in other letter cases on MySQL/MariaDB (case-insensitive collation); SQLite credentials with a NULL uuid | found and resolved like on the other databases; the NULL-uuid rows are moved as orphans | ✅ AccountIntegrityTests |
| D71 | Start after version 4 with rows written past the rules (SQLite credentials written by another tool without foreign keys) | no check runs, nothing is written to the plugin folder, the proxy starts; lookups tolerate the row | 🖐 shaded jar on a real Velocity (SQLite) |
| D72 | A unique key is violated and the driver's message has no text (H2 relocated without its message file) or another wording; the codes of every driver | recognised by SQLState or vendor code, never by message; the account that holds the name, the uuid (insert) or the Mojang UUID is looked up: `UsernameAlreadyTakenException` / `MojangAccountAlreadyLinkedException`; other constraint errors and a violation nobody holds pass unchanged | ✅ AccountKeyViolationsTests; 🖐 the shaded jar's repository on an H2 file, pairs of registrations of one name at the same moment, with and without H2's message file: one stored, one "name taken" every time |
| D73 | A name or Mojang UUID that another connection stores after the check, while the write runs inside a longer transaction (snapshot reads on MySQL/MariaDB, aborted transaction on PostgreSQL) | `UsernameAlreadyTakenException` / `MojangAccountAlreadyLinkedException`, the transaction rolled back | ✅ UserRepositoryTests (H2, MySQL, MariaDB, PostgreSQL; SQLite has one writer) |
| D74 | Deleting an account that has credentials; `REPLACE INTO` (MySQL/MariaDB) or `INSERT OR REPLACE` (SQLite) on `navauth_users` with another uuid and a taken name, and with the same uuid | refused, the account and its credentials kept; SQLite replaces the same uuid in place and keeps the credentials | ✅ SchemaConstraintsTests |
| D75 | SQLite upgrade with a view, a trigger of another table, and the table's own index and trigger, all naming `navauth_credentials` | version 4 succeeds; all of them exist afterwards and work on the rebuilt table | ✅ SchemaConstraintsTests (SQLite) |
| D76 | SQLite upgrade with another table that has a foreign key to `navauth_credentials` | version 4 stops before any change with a message naming that table; nothing renamed, no backup row | ✅ SchemaConstraintsTests (SQLite) |
| D77 | MySQL/MariaDB upgrade with `navauth_users` in the `COMPACT` row format (`utf8mb4`: a name needs 1020 bytes, the index allows 767) | version 4 stops before the cleanup with a message naming `ROW_FORMAT=DYNAMIC`; rows unchanged; after converting the table the next start finishes | ✅ SchemaConstraintsTests (MySQL, MariaDB) |
| D78 | SQLite account rows without a uuid that share a name or Mojang UUID with accounts that have one, and with each other | the accounts with a uuid keep them; the others get `~rowid<n>` (those with a Mojang UUID become cracked); version 4 then adds every constraint | ✅ AccountIntegrityTests (SQLite) |
| D79 | The cleanup on SQLite while another connection holds a write transaction | it waits for it and succeeds (no `SQLITE_BUSY`) | ✅ AccountIntegrityTests (SQLite) |
| D80 | Start of a version-3 database (or older) without rows that break the rules | version 4 runs without asking; no file in the plugin folder | ✅ DatabaseChangesApprovalTests (all five databases) |
| D81 | Start of a version-3 database with the problem rows (D60), twice without approval | the proxy stops with a message naming `pending-database-changes.yml`; schema at version 3, every row unchanged, no backup row; the file lists every change and the accounts to check by uuid and name, with `approve: false`, no hash or 2FA secret; the second start writes the same `planId` | ✅ DatabaseChangesApprovalTests; 🖐 shaded jar on a real Velocity: the proxy shuts down with one error line, no stack trace |
| D82 | The same database after `approve: true` | version 4 makes exactly the listed changes (D60's result); the file is renamed `database-changes-applied-<time>.yml`; later starts ask nothing | ✅ DatabaseChangesApprovalTests; 🖐 shaded jar on a real Velocity |
| D83 | `approve: true`, then a new problem row before the start | nothing changed; the file is written again with a new `planId` and `approve: false`; the proxy stops | ✅ DatabaseChangesApprovalTests |
| D84 | `approve: true` without `planId`, or a file that is not valid YAML | not approved: nothing changed, the file written again with `approve: false` | ✅ DatabaseChangesApprovalTests |
| D85 | A file left behind once version 4 was applied by another proxy, or once the rows were fixed by other means | the file is deleted, the proxy starts | ✅ DatabaseChangesApprovalTests |
| D86 | Rows change between the approval check and version 4 (another proxy writes) | version 4 sees another plan and stops before any change | ✅ DatabaseChangesApprovalTests |
| D87 | Stored names with quotes, backslashes, line breaks, control characters, `: ` or `#` | the file stays valid YAML and shows each name as stored | ✅ DatabaseChangesApprovalTests |
| D88 | Several proxies on one database at the first start of 0.5.0 | every proxy stops while the changes wait for approval; after the approval on one, the others start normally | 🖐 two shaded jars on one MySQL or PostgreSQL |
| D89 | A database of 0.3.0 (OrmLite) or 0.4.0 (V001) with 400 seeded accounts of every kind: premium with and without a password, cracked with BCRYPT, ARGON2, SHA512 and LibreLogin SHA512 hashes, 2FA | version 4 without asking for approval and without a backup row; every account row and credentials row is byte for byte as before and every password verifies | ✅ SeededUpgradeTests; 🖐 seeded MariaDB (0.3.0) on a real Velocity: logins with each hash format and 2FA |
| D90 | The seeded accounts of D89 next to the problem rows (D60) | `pending-database-changes.yml` lists the problem rows and no seeded account (by uuid); before the approval nothing changes, after it only the problem rows change (D60's result) and every seeded account stays intact | ✅ SeededUpgradeTests; 🖐 seeded MySQL and PostgreSQL on a real Velocity: approval, then logins of seeded accounts |
| D91 | Two transactions on two connections read one account, then both write it (a password change during a login rehash) | both commit, one of the two passwords is stored; SQLite waits for the write lock instead of failing with `SQLITE_BUSY` | ✅ ConcurrentWriteTests |
| D30 | A database used by the fat jar is used by the standard jar, and back | same schema, no migration; every account logs in on either | ✅ the standard jar's classes are the fat jar's byte for byte (standard jar build check); 🖐 V29 on H2 and SQLite |

### C — Configs

| # | Case | Expected | Test |
| --- | --- | --- | --- |
| C01 | `general.yml` from 0.3.0 with `sessionsConfig` | loads as `config.yml`; admin values kept; `sessionsConfig` stays in `config.yml`, unread | ✅ ConfigUpgradeTests |
| C02 | `messages.yml` without a key added later | default added; admin texts kept | ✅ ConfigUpgradeTests |
| C03 | Invalid `usernamePattern` | falls back to the Minecraft pattern | ✅ ValidatorTests |
| C04 | `messages.yml` from 0.3.0 with `configVersion` | loads; the leftover line stays and is ignored (in `config.yml`, `configVersion` is the layout version: C08) | ✅ ConfigUpgradeTests |
| C05 | Message with placeholders and a literal `%`, or a `%NAME%` the code does not fill | renders; both stay as written; values are inserted literally | ✅ PlaceholdersTests |
| C06 | `general.yml` from 0.4.0 (`apiOrder` without PLAYERDB, no cooldown keys) | `mojangAPIConfig` of `config.yml` keeps its `apiOrder` without PLAYERDB; `rateLimitCooldown` and `failureCooldown` added with their defaults | ✅ ConfigUpgradeTests |
| C07 | Fresh install (empty plugin folder) | `config.yml` (every section, `configVersion` the latest version as its last key), `messages.yml`, `commands.yml`, `migration.yml` created with defaults, no backup; a second start changes no byte | ✅ ConfigMigrationTests |
| C08 | `general.yml` of 0.3.0, 0.4.0 (fresh and upgraded from 0.3.0) and of 0.5.0 development builds with the new keys in it, non-default values in every section | renamed to `config.yml`: every value read through its section class equals the old one, typed and as raw YAML (durations, lists, `apiOrder` as set, quoted passwords, `'0'`), unknown keys kept; `configVersion: 1`; the keys and sections of 0.5.0 added with defaults that keep the old behaviour (Redis off, offline encryption on, `rehashOnLogin: true`, `encryptionQueueConfig` still top level); `general.yml.bak-before-v1` is the old file byte for byte; no `general.yml` left; each section bound in Guice is the instance inside `GeneralConfig` | ✅ ConfigUpgradeTests; 🖐 shaded jar on a real Velocity with an old `general.yml` |
| C09 | Second start after the rename | no file changes, no new backup, no migration logged | ✅ ConfigUpgradeTests; 🖐 shaded jar on a real Velocity |
| C10 | The proxy stops at any step of the rename (writing `config.yml`, also leaving a half-written temporary file; moving `general.yml` aside); a file that cannot be replaced by a move (a mount point, a file held open) | `general.yml` is intact until `config.yml` is complete; the next start ends with exactly the files of an uninterrupted run, one backup, no warning; such a file is written in place and the step ends the same; a failed write leaves no temporary file | ✅ ConfigMigrationTests |
| C11 | `config.yml` and `general.yml` both exist: `config.yml` holds every setting of `general.yml` (a crash after the write, a backup put back unchanged, a downgrade that changed nothing) / different settings (an older NavAuth changed a setting, or wrote its defaults into a new `general.yml`) | `general.yml` moved aside to the backup name (an identical backup reused), `config.yml` untouched / startup stops, no file changes, the message names both files and both ways out (no value in it); after moving `config.yml` away the settings of `general.yml` are used | ✅ ConfigMigrationTests |
| C12 | Unreadable YAML in `general.yml` or `config.yml` (alone or next to the other); a file that is not a mapping | startup stops with the file name and line, no value in the message or its causes; no file is written or changed | ✅ ConfigMigrationTests |
| C13 | `configVersion` not a whole number of 0 or more (in either file) / `config.yml` newer than this NavAuth / `general.yml` with `configVersion` 1 or more and no `config.yml` | startup stops / nothing migrated, a warning, no file changed (also a `general.yml` next to it) / renamed like a version 0 file: `config.yml` with `configVersion: 1`, the old file kept as `general.yml.bak-before-v1` | ✅ ConfigMigrationTests |
| C14 | Empty or partial `general.yml` (empty, `---`, `~` or comments only; some sections missing; an empty section) | present values kept, missing keys and sections get their defaults, an empty section is filled with its defaults in the file and in the bound instance; an empty file becomes a default `config.yml`, the old file the backup | ✅ ConfigMigrationTests |
| C15 | Unknown keys at the top level and inside a section, flow style, quoted and block scalars, compound durations | kept in `config.yml` and read back the same (unquoted `012345` reads as octal before and after) | ✅ ConfigMigrationTests |
| C16 | Downgrade as the upgrade notes say (backup renamed back to `general.yml`), then upgraded again / a `config.yml` without `configVersion` (an old `general.yml` copied or mounted as `config.yml` by hand) | the same files as after the first upgrade, one backup / `configVersion: 1` set in place, the old content kept as `config.yml.bak-before-v1`, values kept (also when the file cannot be replaced by a move) | ✅ ConfigMigrationTests |
| C17 | Backup name taken by another file / by an identical copy of `general.yml` | that file stays; the backup is `general.yml.bak-before-v1-2` / the copy is the backup, `general.yml` is removed | ✅ ConfigMigrationTests |
| C18 | `general.yml` is a symbolic link, a hard link or a mount point (a single-file Docker volume), with the rename pending or next to a `config.yml` with the same settings | startup stops before anything is written; the message says why and to share or mount `config.yml` instead; the shared file is unchanged. A shared `config.yml` starts as usual | ✅ ConfigMigrationTests (symbolic and hard links only where the system allows them; the mount check with its `/proc/self/mountinfo` parsing) |
| C19 | Config files on disk: POSIX file system with `general.yml` readable by its owner only; a `config.yml` that is a hard link; a config file after loading and after `/navauth reload` | `config.yml` gets the same permissions, the backup keeps them; the link is written through, not replaced; the file is not left open (Windows can move and delete it) | ✅ ConfigMigrationTests (POSIX parts skipped on Windows) |
| C20 | Fresh install and upgrade (`general.yml` of 0.4.0) | `config.yml` gets `redisConfig` (`enabled: false`) and `databaseCacheConfig` with defaults; `mojangAPIConfig` gets `profileNotFoundCacheTTL: null` and `profileCacheMaxSize`, keeps `profileCacheTTL` | ✅ ConfigMigrationTests, ConfigUpgradeTests; 🖐 shaded jar on a real Velocity |
| C21 | Redis enabled but unreachable at startup, or a wrong password | NavAuth starts, one warning, keeps retrying; answers come from the profile APIs and the database | ✅ RedisProfileCacheTests; 🖐 shaded jar on a real Velocity (closed port) |
| C22 | Redis password, or a URI with user name and password, in errors and logs | never written: the address is shown as `scheme://host:port/db`, error texts are cleaned | ✅ RedisAddressTest; 🖐 shaded jar on a real Velocity |
| C23 | ACL user limited to NavAuth's key prefix and channel | reads, writes, deleting a name and invalidations all work | ✅ RedisProfileCacheTests |
| C24 | Redis stops answering (frozen) | each read gives up after `commandTimeout`; after 3 failures in a row no calls for 30 s, then one trial | ✅ RedisProfileCacheTests, CircuitBreakerTest |
| C25 | Malformed or foreign value under a profile key; malformed message, message of another version, own message | a miss (the APIs answer) / ignored | ✅ RedisProfileCacheTests, RedisProfileTierTest, CacheInvalidationBusTest |
| C26 | ACL user without NavAuth's channel | keys work; one warning naming the missing channel pattern; never counts as coherent (entries short-lived) | ✅ RedisProfileCacheTests |
| C35 | `passwordsConfig` without `rehashOnLogin` (written before the key existed) | `rehashOnLogin: true` added; `hashingAlgorithm` and the other values kept | ✅ ConfigUpgradeTests |
| C30 | Standard jar, no `libraries.properties` | created with Maven Central and `download=true`; an existing file is read and never rewritten; a missing key keeps its default | ✅ LoaderSettingsTests |
| C31 | `-Dnavauth.libraries.repositories` / `-Dnavauth.libraries.download` | override the file | ✅ LoaderSettingsTests |
| C32 | A repository with `http://`, a user name and password, `?` or `#` | refused, NavAuth stays off and refuses logins; the password never appears in the log | ✅ LoaderSettingsTests, LibraryLoaderTests |
| C33 | `download` not `true`/`false`; no repository left | refused with the key named | ✅ LoaderSettingsTests |
| C34 | A repository address without a trailing `/` | the library path is resolved below it | ✅ LoaderSettingsTests |
| C40 | Files of the release before offline encryption (`config.yml` without `offlineEncryptionConfig`, `messages.yml` without its three keys, an admin text) | `offlineEncryptionConfig` added with `enabled: true`, nothing else in `config.yml` changes; `messages.yml` gets `offlineEncryptionFailedKickMessage`, `connectionEncryptedInfo` and `connectionNotEncryptedInfo` with their defaults and keeps the admin text; no other file changes | ✅ ConfigUpgradeTests |
| C41 | `offlineEncryptionConfig.enabled: true` and an empty `connectionEncryptedInfo` set by the admin | both kept across restarts | ✅ ConfigUpgradeTests |
| C42 | `/navauth reload` with a `messages.yml` that cannot be read | the error with its innermost cause on one line (the YAML line and column), the stack trace in the log, no success line; the previous messages stay in use | 🖐 proxy playtest |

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
| M30 | `NAVAUTH` copy of a 0.3.0 SQLite database with the problem rows (D60) into every database | resolved on the way exactly as the upgrade resolves them (backup rows in the target); the source unchanged | ✅ NavAuthDatabaseMigratorBackendTests |
| M31 | `NAVAUTH` copy into a database that already has accounts (a second run) | refused with a message, nothing written | ✅ NavAuthDatabaseMigratorTests, NavAuthDatabaseMigratorBackendTests |
| M32 | `NAVAUTH` copy of a source that has `navauth_credentials_orphans` (after an upgrade, with a row written by hand) | every backup row copied, oldest first, with its values, reason and time | ✅ NavAuthDatabaseMigratorBackendTests (into every database) |

### V — Standard jar: libraries at runtime

| # | Case | Expected | Test |
| --- | --- | --- | --- |
| V14 | First start: no library files | downloaded from the first repository, relocated, added in the fat jar's class path order | ✅ LibraryLoaderTests |
| V15 | Restart with matching files | nothing downloaded or relocated | ✅ LibraryLoaderTests |
| V16 | A library file changed on disk (one byte) or truncated | not used; downloaded again | ✅ LibraryLoaderTests |
| V17 | A repository serves a file with another SHA-256, a larger or a shorter file | not used, the next repository is asked | ✅ LibraryLoaderTests |
| V18 | No repository serves a matching file | NavAuth stays off; the error names each repository's answer; nothing is kept, no temp file | ✅ LibraryLoaderTests |
| V19 | A repository that stops sending, or answers an HTTP error | given up after the read timeout; the status is named | ✅ HttpTransportTests |
| V20 | `download=false` | missing files fail the start without any request; files already there (also copied by hand) are used | ✅ LibraryLoaderTests |
| V21 | A relocated copy changed on disk | prepared again from the verified library file, without a download | ✅ LibraryLoaderTests |
| V22 | The runtime relocation gives another result than the build | NavAuth stays off (pinned digest) | ✅ LibraryLoaderTests |
| V23 | Relocation tools (ASM) | downloaded and verified only when something must be relocated | ✅ LibraryLoaderTests |
| V24 | Files of other versions; `*.navauth-tmp` leftovers of an interrupted start | kept and reported with their size; leftovers deleted | ✅ LibraryLoaderTests |
| V25 | A library path with `..` or an absolute path in the library list; a jar entry leaving its folder | refused | ✅ LoaderSettingsTests, JarRelocatorTests |
| V26 | Relocation rules as in the fat jar's build: class names, string constants, resources, prefix match (`kotlin` covers `kotlinx`), excludes, service files merged, first copy of a name wins, dropped entries, multi-release folders; the same input twice | as Shadow does; the same digest | ✅ JarRelocatorTests; every downloaded class against the fat jar: standard jar build check |
| V27 | The libraries cannot be loaded (any reason above, or a Velocity without the class loader method the loader uses) | the proxy keeps running; every login is refused at PreLogin, Login and PostLogin with one message; if that cannot be registered, the proxy shuts down | ✅ NavAuthLoaderTests |

### Velocity runtime checks

Manual, with the shaded jar from `./gradlew :navauth-velocity:shadowJar` (and the standard jar from
`standardJar` where a check names it) on the local network in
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
| V10 | Database type migration on a proxy (`/migration start`, `NAVAUTH`): accounts 0.3.0 created on H2, upgraded, copied to PostgreSQL, then from PostgreSQL to MySQL: every account (password, ARGON2, 2FA, premium, one made on the middle database) logs in on the target; a second run is refused |
| V11 | 2FA QR map (PacketEvents on the proxy): appears with the title in survival, creative and spectator on 1.21.x and a pre-1.20.5 client and scans; dropping, swapping, another hotbar slot, an inventory click, a server switch and the end of the setup give the backend's real item back |
| V12 | A plugin holds sessions through `PreAuthSessionEvent`: register, login and premium sessions held (no prompts, no time limit, `cantUseThisCommandNowError` for `/login`, `/2fa` and `/register`) start after the release; a premium player waits on the limbo unauthenticated and is auto-logged in after it; a deny and the `maxPreAuthHold` timeout kick with their reasons; two holds start after the second release; leaving while held ends the hold |
| V13 | L43 on a proxy: PlayerA registered and renamed to PlayerB with `/migrateuser`; a new PlayerA gets a fresh UUID, registers and logs in again with it; PlayerB still logs in with PlayerA's offline UUID and old password |
| V40 | Caching and Redis: the jar starts with Redis off and with Redis enabled but unreachable (one warning, no password in the log, `/navauth cache stats` from the console); two proxies on one database and one Redis: joins, a password change and `/forcecracked` on one proxy, then joins on the other; the same over `rediss://` (a Redis with TLS whose CA the proxy's Java trusts) |
| V41 | The shaded jars bundle no Netty but its DNS resolver (unrelocated) and no class names a relocated Netty; on a real Velocity, Redis enabled (reachable or not) and offline encryption enabled work together | Lettuce starts on Velocity's Netty (no `NoClassDefFoundError`), cracked clients are encrypted | ✅ `shadowJar` check; playtest |
| V28 | Standard jar: the first start downloads into `plugins/navauth/libraries/`; a restart downloads nothing; a byte changed in a library with `download=false` keeps NavAuth off and kicks every login with the refusal message, with `download=true` the file is downloaded again; a changed relocated copy is prepared again; an unreachable repository with every file present starts, with one file missing refuses logins; restart time compared with the fat jar |
| V29 | Fat → standard → fat on one H2 and one SQLite database: cracked accounts registered on either flavour log in on the other (a wrong password is refused), a premium account is auto-logged in on both |
| V42 | Standard jar on H2: an H2 error (for example a refused duplicate) is logged | the message is shown, not "Message ... not found" (the standard jar keeps the fat jar's relocated `data.zip`) | playtest |
| V30 | Offline encryption on (the shaded jar): cracked clients of every version from 1.20.5 to 26.3 (bots and a real vanilla client) join encrypted (`cipher-decoder` in the pipeline, `isOnlineMode` false) and get `connectionEncryptedInfo`; register, login, wrong password, `/changepassword`, 2FA setup with the QR map and 2FA login work; the startup log has the "enabled" line and no WARN; tab heads show on 1.20.5–26.1, not on 26.2+ |
| V31 | Offline encryption on: premium players get exactly one Encryption Request (Velocity's), auto-login and `connectionEncryptedInfo`; a cracked client with a premium name fails Mojang as before and is never asked by NavAuth |
| V32 | Offline encryption on: a client older than 1.20.5 gets no request, `connectionNotEncryptedInfo` and logs in normally; `''` for both notices sends nothing; `enabled: false`: no request and no notices, logins as before |
| V33 | Offline encryption with ViaVersion and its backwards add-on on the proxy: a natively supported client is encrypted, a translated one is not and joins normally |
| V34 | Offline encryption on, 50 cracked bots joining: login time against the feature off (one extra round trip), no errors in the proxy log, no NavAuth handler left on any channel |
| V35 | Offline encryption on, Velocity with 26.4 support (the shaded jar): a cracked 26.4 client (a bot and a real vanilla client) joins encrypted (`cipher-decoder`, `isOnlineMode` false), gets `connectionEncryptedInfo`, registers and logs in; the startup line says 1.20.5 to 26.4; on Velocity 4.1.2, or with PacketEvents older than 2.15.0, the line says 26.3 plus the 26.4 line, and 1.20.5–26.3 clients are still encrypted |
