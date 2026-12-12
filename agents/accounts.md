# Accounts, credentials and 2FA

A NavAuth account is one `navauth_users` row (`User`) plus at most one `navauth_credentials` row
(`UserCredentials`) under the same UUID. That UUID is what backends see and key player data by; it
is fixed at creation, while the name, the premium flag and the credentials can change. Passwords
are hashed on a bounded encryption queue; 2FA is TOTP (RFC 6238).

Paths: `common/…` = `navauth-common/src/main/kotlin/pl/spcode/navauth/common/…`,
`velocity/…` = `navauth-velocity/src/main/kotlin/pl/spcode/navauth/velocity/…`.

## Where it lives

| Path | What |
| --- | --- |
| `common/domain/user/User.kt` | `User`, value classes `UserUuid`, `MojangId`, `Username`; factories `nonPremium` / `premium` |
| `common/domain/credentials/UserCredentials.kt` | `UserCredentials`, `TOTPSecret` |
| `common/domain/credentials/HashingAlgorithm.kt` | algorithm enum; its names are stored in `navauth_credentials.algo` |
| `common/application/user/UserService.kt` | every account state change |
| `common/application/credentials/UserCredentialsService.kt` | store/delete credentials (`storeNewUserCredentials` for a new account), queued hash and verify, `updatePassword`, rehash on login (`rehashAfterLogin` → `PasswordRehashResult`), startup count per algorithm (`logPasswordAlgorithmCounts`), 2FA code checks (`findUnusedCodeStep`, `useCodeStep`, `verifyCode`, `verifySetupCode`) |
| `common/application/credentials/CredentialsHasherFactory.kt` | hasher for a stored algorithm, default hasher from config, `needsRehash` |
| `common/infra/crypto/hasher/*` | BCrypt, Argon2, SHA (PBKDF2) and LibreLogin SHA hashers |
| `common/infra/crypto/queue/EncryptionQueueServiceImpl.kt` | encryption queue |
| `common/infra/crypto/TOTP2FA.kt` | TOTP codes and secrets |
| `common/shared/qr/QRCodeGenerator.kt`, `QrMapRenderer.kt` | `otpauth://` URI, QR code drawn on a 128×128 map |
| `common/application/validator/UsernameValidator.kt`, `PasswordValidator.kt` | name and password rules |
| `common/config/PasswordsConfig.kt` (with `EncryptionQueueConfig.kt`), `TwoFactorAuthConfig.kt`, `UsernamesConfig.kt` | sections `passwordsConfig`, `encryptionQueueConfig` (top level, not inside `passwordsConfig`), `twoFactorAuthConfig`, `usernamesConfig` of `config.yml` (read at startup only) |
| `velocity/command/user/*`, `velocity/command/admin/*` | account commands |
| `velocity/application/totp/TotpSetupSessionService.kt` | 2FA setup sessions |
| `velocity/application/totp/TwoFactorSetupService.kt` | `/setup2fa`, `/generate2faqr`, `/verify2fa`: session, map, messages |
| `velocity/infra/packetevents/*`, `velocity/module/QrMapModule.kt` | the client-only QR map (optional PacketEvents plugin) |
| `velocity/listener/velocity/LoginListeners.kt` | new premium accounts (`createAndStorePremiumUser`), stored identity applied in `GameProfileRequestEvent` |

## The account model

`User(uuid, username, credentialsRequired, mojangUuid)`:

- `uuid` — primary key and the identity backends see (at login the connection's profile gets the
  stored `uuid` and `username`, skin properties kept).
- `username` — stored spelling. `username_lowercase` is `username.lowercase()` (Kotlin,
  locale-independent), written by `UserRepositoryImpl.insert` / `update`; every case-insensitive
  lookup lower-cases its input the same way. The database refuses a second account for a name in
  any letter case or for a Mojang UUID; lookups still tolerate duplicate rows, see
  [persistence.md](persistence.md).
- `mojangUuid` — `null` = cracked (non-premium); set = premium, owned by that Mojang account.
  `isPremium` is `mojangUuid != null`. It often differs from `uuid`.
- `credentialsRequired` — the player must log in with NavAuth credentials. Cracked: always `true`
  (`User.nonPremium` sets it, and `UserMapper` reads every cracked row as `true` whatever the column
  holds). Premium: `true` only while the account has a 2FA secret.

`UserCredentials(userUuid, hashedPassword, totpSecret)`:

- At least one of `hashedPassword` (`PasswordHash` + `HashingAlgorithm`) and `totpSecret` is set
  (constructor `require`): `withoutPassword()` needs a secret, `withoutTotpSecret()` throws without
  a password. `TOTPSecret` has at least 16 characters.
- `storeUserCredentials` requires the user's `credentialsRequired` and a matching uuid;
  `deleteUserCredentials` requires `!credentialsRequired`. Set the flag before storing
  credentials; clear it before deleting them. `storeNewUserCredentials` (the first credentials of an
  account inserted in the same transaction) has the same requirements and replaces a credentials
  row that belongs to no user.

## How the UUID is derived

| Path | `uuid` | `mojangUuid` | Where |
| --- | --- | --- | --- |
| New premium player | Mojang UUID authenticated by the session server | same | `LoginListeners.createAndStorePremiumUser` (PostLogin, online mode only) |
| New cracked player | Velocity's offline UUID of the name as typed, `UUID.nameUUIDFromBytes("OfflinePlayer:<name>")`: no account exists, so the connection keeps its own profile. When an account already has that UUID (registered under this name, renamed since): a fresh random version 3 UUID no account has, given at GameProfileRequest (a new one on every join until `/register` stores it) | `null` | `RegisterCommand`: `User.nonPremium(UserUuid(sender.uniqueId), …)` |
| Premium/cracked switch, rename | unchanged | set / cleared / unchanged | `UserService` |
| LibreLogin import | LibreLogin `uuid` (offline, random or Mojang, depending on LibreLogin's UUID creator) | `premium_uuid` | [migrators.md](migrators.md) |
| `NAVAUTH` database copy | unchanged | unchanged | [migrators.md](migrators.md) |

So a cracked account that went premium keeps its offline UUID, and a premium account forced to
cracked keeps its Mojang UUID as `uuid`.

## UserService operations

Changes that write more than one row run in one `TransactionService.inTransaction`; events are
posted after it commits. Account creation only inserts (`UserRepository.insert` and
`UserCredentialsRepository.insert` fail on an existing uuid and never change a row); changes use
`UserRepository.update` (fails when the account does not exist) and `UserCredentialsRepository.save`
(update, else insert). The credentials of an account are written after the account.

| Method | What it does | Called by |
| --- | --- | --- |
| `createAndStoreUserWithNewCredentials(user, password)` | one transaction: `UsernameAlreadyTakenException` when an account has the uuid or the name in any letter case; otherwise inserts the cracked user and its password row (a credentials row under the new uuid that belongs to no user is replaced) | `/register` |
| `storePremiumUser(user)` | inserts the premium user row only (`require(isPremium)`); fails when the uuid exists | PostLogin, new premium player |
| `migrateToPremium(user, mojangId)` | sets `mojangUuid`; drops the password; keeps a 2FA secret (`credentialsRequired = true`), otherwise deletes the credentials row; `UserPremiumMigrationEvent` | `/premium`, `/forcepremium` |
| `migrateToNonPremium(user, newPassword)` | `require(isPremium)`; clears `mojangUuid`, `credentialsRequired = true`, sets the password, keeps a 2FA secret; `UserNonPremiumMigrationEvent` | `/forcecracked` |
| `migrateUsername(user, newName)` | rename keeping `uuid`; same exact name → `IllegalArgumentException`; a letter-case change is allowed; name held by another uuid in any case → `UsernameAlreadyTakenException`; the stored row differs from `user` (a cached copy outdated by another proxy) → `UserChangedException`, nothing written; `UserUsernameMigrationEvent` | PreLogin username resolution ([login-flow.md](login-flow.md#username-resolution)) |
| `migrateData(user, newName)` | the same rename for cracked accounts only; refuses a name the profile API knows as premium; posts no event | `/migrateuser` |
| `enableTwoFactorAuth(user, secret)` | creates credentials if missing, sets `credentialsRequired`, stores the secret | `/verify2fa` |
| `disableTwoFactorAuth(user)` | with a password: removes the secret; without a password (`check(isPremium)`, premium accounts only): deletes the credentials row, clears `credentialsRequired` | `/disable2fa` |
| `removeLeftoverPremiumPassword(user)` | premium account still holding a password (old imports): drops it, keeps 2FA, repairs `credentialsRequired` when no row exists; logs the uuid | PostLogin, only after Mojang verified the owner |

## Commands

`<name|uuid>` is resolved by `UserArgumentResolver`: a string matching the username pattern is
looked up as a name (any case), anything else is parsed as a UUID (32 hex digits or dashed) and
looked up as the account `uuid`, never as the Mojang UUID. Permissions: [commands-and-permissions.md](commands-and-permissions.md).

| Command | Precondition | Calls |
| --- | --- | --- |
| `/register <password> <repeat>` | REGISTER session | `PasswordValidator`, repeat check → `enqueueHashPassword` → `createAndStoreUserWithNewCredentials` → `session.authenticate()`; a failed creation sends `unexpectedErrorOccurred` and the session stays unauthenticated |
| `/login <password> [code]`, `/2fa <code>` | LOGIN session | `LoginAuthSession.enqueueAuthTask`: 2FA code checked first, then the password on the queue; the code is used up only when the whole login succeeds, and every attempt only while the credentials the session read are still stored (`isStillStored`, else `CredentialsChanged`) ([login-flow.md](login-flow.md)); after a successful login with a password: [rehash](#rehash-on-login) |
| `/changepassword <current> <new>` | cracked, has a password | `PasswordValidator` on the new password (`registerPasswordInvalidError`) → `enqueueVerifyPassword` → `updatePassword` |
| `/premium` | cracked | `fetchProfileInfo(own name)` (`ProfileApiFetchException` → `unexpectedErrorOccurred`) → refused with `mojangAccountAlreadyLinkedError` when another account has that Mojang UUID → `migrateToPremium` |
| `/setup2fa [password]` (`enable2fa`) | 2FA not enabled | with a password on the account: verify it on the queue first; without one: starts directly, only on a connection Mojang authenticated (`isOnlineMode`), else `cantUseThisCommandNowError`. Without PacketEvents refused with `twoFactorSetupUnavailable` (before the password check). Then a new secret in a setup session, shown as a QR map with `twoFactorSetupScanMap` |
| `/generate2faqr` | open setup session | the session's QR map and `twoFactorSetupScanMap` again |
| `/verify2fa <code>` (`complete2fa`) | open setup session | `verifySetupCode(session secret)` (check and use up) → `enableTwoFactorAuth`, session closed |
| `/disable2fa <code>` | 2FA enabled; a non-premium account without a password is refused (`twoFactorDisablePasswordRequiredError`) | `verifyCode` (check and use up) → `disableTwoFactorAuth` |
| `/forcepremium <name\|uuid>` | cracked target | `fetchProfileInfo(stored name)` (`ProfileApiFetchException` → `unexpectedErrorOccurred`) → refused with `adminCmdMojangAccountAlreadyLinkedError` when another account has that Mojang UUID → `migrateToPremium` |
| `/forcecracked <name\|uuid> [password]` | premium target | a given password must pass `PasswordValidator` (`registerPasswordInvalidError`); 8 random characters (`StringUtils.generateRandomString`, `SecureRandom`, not checked against the rules) when none is given → `enqueueHashPassword` (queue key: target uuid) → `migrateToNonPremium`; the console sees the password, a player gets `adminCopyPasswordText` |
| `/forcesetpassword <name\|uuid> <password>` | cracked target | `PasswordValidator` (`registerPasswordInvalidError`) → `updatePassword` (2FA kept; creates the credentials row when the account has none) |
| `/migrateuser <name\|uuid> <newName>` | run by a player (not the console), cracked target | `UsernameValidator`, profile lookup must find nothing (`ProfileApiFetchException` → `unexpectedErrorOccurred`) → `migrateData` → kicks the online player |
| `/lookup profile <name\|uuid>` | — | read only; may show a copy from the read cache ([caching-and-redis.md](caching-and-redis.md)) |

`/unregister` and `/forceunregister` are commented out in their files and not registered.

## Hashing

| `HashingAlgorithm` | Hasher | Stored `passwordHash` | Written for |
| --- | --- | --- | --- |
| `BCRYPT` | `BCryptCredentialsHasher` (favre bcrypt, cost 10) | `$2a$10$<salt><hash>` | new passwords (default), LibreLogin `BCrypt-*` |
| `ARGON2` | `Argon2CredentialsHasher` (BouncyCastle Argon2id, 16-byte salt) | `$argon2id$v=19$m=<kb>,t=<it>,p=<par>$<salt>$<hash>`, Base64 without padding | new passwords when configured, LibreLogin `Argon-2ID` |
| `SHA256`, `SHA512` | `SHACredentialsHasher` (PBKDF2-HMAC, 100 000 iterations; `SHA256` also accepts SHA-256(password + hex salt), see below) | `pbkdf2-sha256$<salt>$<hash>` / `pbkdf2-sha512$…`, Base64 | LibreLogin `LOGIT-SHA-256` imports before 0.4.0's fix only |
| `LIBRELOGIN_SHA256`, `LIBRELOGIN_SHA512` | `LibreLoginSHACredentialsHasher`: hex(sha(hex(sha(password)) + salt)), hex(sha(password)) without a salt | `SHA256$<saltHex>$<hashHex>`, `SHA256$<hashHex>` | LibreLogin `SHA-*` imports only |
| `LIBRELOGIN_LOGIT_SHA256` | `LibreLoginLogitCredentialsHasher`: hex(sha256(password + salt)), hex(sha256(password)) without a salt; never hashes | `SHA256$<salt>$<hashHex>` (the salt is text and may contain `$`), `SHA256$<hashHex>` | LibreLogin `LOGIT-SHA-256` imports only |

- `SHA256` rows were written only by the LibreLogin import of `LOGIT-SHA-256` before 0.4.0's fix,
  in the wrong (PBKDF2) form; `SHACredentialsHasher.verify` also tries the LOGIT digest with the
  salt as lower and upper case hex, so those accounts log in. 0.3.0 cannot read
  `LIBRELOGIN_LOGIT_SHA256` or a LibreLogin hash without a salt (two parts): after a rollback those
  accounts fail at login, as their passwords did on 0.3.0.
- `createHasher(algo)` picks the verifier from the stored algorithm. `createDefaultHasher()` uses
  `passwordsConfig.hashingAlgorithm` (default `BCRYPT`) and accepts only `BCRYPT` and `ARGON2`.
  With any other value `enqueueHashPassword` logs an error naming the setting and returns a failed
  future without queueing anything; every command that hashes a new password (`/register`,
  `/changepassword`, `/forcesetpassword`, `/forcecracked`) then answers `unexpectedErrorOccurred`
  and changes nothing.
- BCrypt reads at most 72 bytes of the UTF-8 password and the library throws for longer ones:
  with `BCRYPT` configured, `PasswordValidator` refuses them, and `verify` returns false for them
  (no stored BCrypt hash came from such a password).
- Argon2 settings (`passwordsConfig.argon2`): `hashLength` 16, `memoryKb` 65536 (64 MiB per running
  hash), `iterations` 3, `parallelism` 4. They apply to new hashes only; verification reads the
  parameters from the stored string, so changing them never breaks stored hashes.
- A hash keeps its algorithm until the password changes (`/changepassword`, `/forcesetpassword`,
  `/forcecracked`) or a login rehashes it (below).

### Rehash on login

`passwordsConfig.rehashOnLogin` (default `true`, also on upgraded installs) moves stored hashes to
the configured algorithm and settings, one player at a time, with the password just verified.

- **Trigger:** `LoginAuthSession.enqueueAuthTask`, after a `Success` has been applied (the session
  is authenticated and the command's continuation ran), only when the credentials require a
  password, so the password was verified. It calls `UserCredentialsService.rehashAfterLogin` with
  the session's credentials snapshot. A wrong password, a 2FA code used up meanwhile, a 2FA-only
  login and an already authenticated session rehash nothing. A failure to start it is logged and
  never fails the login.
- **Only `/login`:** `/changepassword` writes a new hash anyway; `/setup2fa` checks the password of
  a player who is already logged in, when the login already rehashed.
- **Decision** (`CredentialsHasherFactory.needsRehash`): false when the configured algorithm is not
  in `NEW_PASSWORD_ALGORITHMS` (`BCRYPT`, `ARGON2`); true when the stored algorithm differs from it,
  or `CredentialsHasher.needsRehash` of the configured hasher says the stored hash is weaker.
  BCrypt: cost below `BCryptCredentialsHasher.COST` (10). Argon2: not Argon2id, version below 19,
  or `m`, `t`, `p`, hash length or salt length below the configured ones. A stronger hash is kept,
  so lowering a setting never rehashes. Formats without settings (PBKDF2 SHA with its fixed
  100 000 iterations, LibreLogin SHA) answer false; they are never the configured algorithm.
  A password the configured hasher cannot hash (`CredentialsHasher.canHash`: BCrypt and more than
  72 UTF-8 bytes, possible from Argon2 or an import) is skipped (`UNSUPPORTED_PASSWORD`) before
  anything is queued, so such a login never logs a failure.
- **Work:** at most one rehash per account (`pendingRehashes`, in memory, the entry leaves when the
  rehash ends). The hash runs as a low-priority task of the encryption queue (below); the write
  runs on the `db` executor.
- **Compare-and-set:** `UserCredentialsRepository.replacePasswordIfUnchanged` is one `UPDATE` with
  `uuid`, `passwordHash` and `algo` of the verified hash in its `WHERE`. A password changed or
  removed meanwhile (other hash, `NULL`, row deleted) matches nothing (`PASSWORD_CHANGED`), so a
  concurrent `/changepassword`, `/forcesetpassword` or premium switch always wins, in either order
  of the two writes. The 2FA secret is not touched.
- **Results** (`PasswordRehashResult`): `REHASHED`, `NOT_NEEDED`, `DISABLED`,
  `UNSUPPORTED_PASSWORD`, `ALREADY_QUEUED`, `QUEUE_SATURATED` (tried again at the next login),
  `PASSWORD_CHANGED`, `FAILED` (logged with the uuid and the exception class only; the old hash
  stays). Successful rehashes are logged at debug.
- **Cost:** a rehash login costs about two hashes (verify the old, hash the new). After a change of
  algorithm or Argon2 settings the first login of every player is that heavy; the docs and the
  config comment say so.
- **Startup line:** `logPasswordAlgorithmCounts` (called at the end of
  `NavAuthVelocity.onProxyInitializeEvent`) counts passwords per `algo` on the `db` executor
  (`countPasswordsByAlgorithm`, one `GROUP BY`) and logs one line with `hashingAlgorithm` and
  `rehashOnLogin`; a failure logs a warning only.
- Rehashed hashes are `BCRYPT` or `ARGON2`, which every NavAuth release verifies: a rollback keeps
  them working.

## Encryption queue

BCrypt and Argon2 cost CPU and memory (Argon2: `memoryKb` per hash); unbounded parallel hashing in
a join wave would exhaust the proxy, and hashing on Velocity threads would stall it. Every hash and
verification goes through `UserCredentialsService.enqueue*` into `EncryptionQueueServiceImpl`:

- `ThreadPoolExecutor(encryptionQueueMinThreads = 2, encryptionQueueMaxThreads = 4, 60 s)` with an
  unbounded priority queue (`GrowFirstQueue`), default thread factory, idle threads (core ones
  too) stop after 60 s. The queue refuses a task while every thread is busy and the pool is below
  its maximum, so the pool grows to `encryptionQueueMaxThreads` before tasks wait; the rejection
  handler queues a task that finds the pool full. At most `encryptionQueueMaxThreads` hashes run at
  once (Argon2: that many × `memoryKb`).
- **One task per player**, keyed by `player.uniqueId` (the account uuid; admin commands use the
  target's uuid), claimed with `putIfAbsent`. A second `submitTask` throws
  `EncryptionTaskAlreadyQueuedException`; commands answer `processAlreadyInProgressError` /
  `alreadyTryingToLoginError`.
- **One authentication attempt per login session** (`LoginAuthSession.enqueueAuthTask`): a second
  attempt while one is being verified throws `EncryptionTaskAlreadyQueuedException`. The attempts
  left are an atomic counter checked before verifying; `maxLoginAttempts` below 1 counts as 1; the
  too-many-attempts hook fires once. A closed (`isInvalidated`) session verifies nothing
  (`FailedTooManyAttempts`); an authenticated one returns `Success` without verifying.
- The operation calls `finishTask` (frees the player's slot) **before** completing its future, so
  a continuation may enqueue the next task for the same player (`/changepassword`: verify, then
  hash).
- **Low-priority tasks** (`submitLowPriorityTask`, used by the rehash on login): the work queue is a
  `PriorityBlockingQueue` ordered by priority, then submission order, so a waiting low-priority
  task runs only after every waiting normal task, also those submitted after it. It holds no
  player's slot and `dequeueTask` leaves it alone. When at least `encryptionQueueMaxThreads` tasks
  already wait, it is dropped (`false`) instead of queued, so a join wave skips rehashes and the
  number of waiting ones (each holding a password in memory) stays small. A running low-priority
  task is not interrupted: a login arriving then waits for at most one hash per thread.
- **Dequeue on disconnect** (`ConnectionListeners.onDisconnect` → `dequeueTask`): a waiting task is
  removed and its future fails with `CancellationException`; a running task is only marked
  cancelled and still completes.
- `updatePassword` hashes on the queue, then writes on the `db` executor
  (`common/module/ExecutorsModule.kt`: `navauth-db-N`, 2 threads that stop after 60 s idle, an
  unbounded queue: a third simultaneous write waits).

## TOTP 2FA

- `TOTP2FA`: HMAC-SHA1, 6 digits, 30 s steps; secrets are 20 `SecureRandom` bytes in Base32
  (32 characters). `TOTP2FA.findMatchingStep` checks the previous, current and next step
  (`window = 1`), every step each time, comparing with `MessageDigest.isEqual`; `verifyTOTP` is
  `findMatchingStep != null`.
- **Each code is accepted once per account.** `UserCredentialsService` remembers the last used time
  step per account in memory (`UsedTotpSteps`: per proxy, lost on restart); a code of that step or
  an earlier one is refused. An entry expires 90 s after its last write (`2 * window + 1` steps):
  by then no code of that step or an earlier one is inside the window, so the map does not grow
  with every 2FA account. A larger `window` needs a longer `RETENTION`, which is derived from
  `TOTP2FA.DEFAULT_WINDOW`. `findUnusedCodeStep` checks without using the code up and `useCodeStep` uses it up.
  `/login` and `/2fa` use it up only when the whole login succeeds (the password too);
  `/disable2fa` calls `verifyCode` (check and use up); `/verify2fa` calls `verifySetupCode`, which
  checks against the setup secret and uses the step up for the account.
- Setup: `/setup2fa` verifies the password when the account has one, then `TotpSetupSessionService`
  keeps the new secret in memory (Guava cache by account uuid, 300 s after write, not cleared on
  disconnect; a new `/setup2fa` replaces it). `/verify2fa` checks a code against the setup secret and
  uses it up (`verifySetupCode`), then stores the secret.
- **The secret is never sent in chat** (Minecraft writes chat to the client's log files). It is
  only in the QR code on a map.
- QR: `otpauth://totp/<accountName>?secret=<secret>&issuer=<issuer>`, both percent-encoded (a `:`
  in the account name stays), each cut to 64 characters (`QRCodeGenerator.MAX_*_LENGTH`).
  `algorithm`, `digits` and `period` are never written: `TOTP2FA` is fixed at SHA-1, 6 digits,
  30 s, the defaults every app assumes, so they must not become config keys.
  `QrMapRenderer` picks the largest pixels per square that fit 128×128, then the strongest error
  correction keeping that size (a typical URI: M, 3 px). Tests decode the map with ZXing.
- The map (`PacketEventsTwoFactorQrMapSender`) exists only on the client: map data with a fixed id
  (`MAP_ID`; every client keeps its own map pictures, so one id serves all players) and a `SetSlot`
  into the held hotbar slot. The backend keeps its real item there. The sender follows, per
  connection, the held slot, the hotbar and off-hand items the backend sends, the state id and the
  game mode; while the map is shown, backend updates of its slot are remembered instead of sent.
  Dropping, swapping, another hotbar slot, an inventory click, a respawn, a game mode change or a
  server switch end it and put the remembered item back (`twoFactorQrMapRemoved` when the player
  did it). Using the map (right click) is cancelled so the hidden item is not used. Spectators get
  a client-side adventure mode while the map is shown. The map is hidden after `/verify2fa`
  succeeds and when the session expires.
- PacketEvents is optional (`@Dependency(optional = true)`, `compileOnly`, never shaded). Without
  it NavAuth starts with a warning; `/setup2fa` is refused and existing 2FA logins keep working.

## Validation

- `UsernameValidator`: full match of `usernamesConfig.usernamePattern` (default
  `^[a-zA-Z0-9_]{3,16}$`); an invalid regex logs a warning and falls back to the default. Used at
  PreLogin, by `UserArgumentResolver` (name vs. UUID), `/migrateuser` and migrators. A wider
  pattern also changes what reaches the profile API ([mojang-profiles.md](mojang-profiles.md#traps)).
- `PasswordValidator` (`passwordsConfig`): `minLength` 5, `requireLowercase` true, `requireDigit`
  true, `requireUppercase` false, `requireSpecial` false (special = not a letter or digit);
  whitespace is always rejected; no maximum length. Only `/register` calls it.

## Rules

- **Never change how a user's UUID is derived** (table above): backends key player data by it.
  Switches, renames and imports never change `uuid`.
- **A premium account belongs to its Mojang UUID, not to its name.** Names are released and
  reclaimed on Mojang; only the Mojang-verified UUID may receive a premium account's identity
  ([login-flow.md](login-flow.md)).
- **NavAuth never leaves a password on a premium account**, only a 2FA secret. Every path that
  makes an account premium drops the password (`migrateToPremium`, imports,
  `removeLeftoverPremiumPassword`).
- **Every password hash ever written keeps verifying.** Legacy hashers (LibreLogin SHA, PBKDF2
  SHA, BCrypt, Argon2), their stored formats and their `HashingAlgorithm` names stay until the
  owner removes them.
- **Moving users to another algorithm happens only by rehashing on a successful login**
  (compare-and-set over the verified hash, behind every login in the queue), with the
  password just verified; never convert stored hashes in bulk.
- **Hashing never runs on Velocity network threads** and never inside a transaction: use the
  encryption queue.
- Account changes go through `UserService` (transaction, flag/credentials order, events). Only
  migrators write rows through the repositories directly.
- **Account creation only inserts**: it never changes an existing row, and registration re-checks
  inside its transaction that no account has the uuid or the name (any letter case).
- Never log passwords, hashes, salts or TOTP secrets; log the uuid.

## Traps

- `PriorityBlockingQueue.put` and `add` call `offer`, which `GrowFirstQueue` overrides to refuse
  tasks: the rejection handler must queue with `enqueue` (`super.offer`), or a task is lost.
- Triggering the rehash inside `tryAuth` would run it before the session is authenticated when the
  verification future is already complete (nothing attached yet): it belongs after `handleResult`
  in `enqueueAuthTask`.
- A `ThreadPoolExecutor` with an unbounded queue never grows past its core size: the encryption
  queue relies on `GrowFirstQueue.offer` refusing tasks; replacing the queue silently caps it at
  `encryptionQueueMinThreads` again.
- Continuations without an executor run on the queue thread: `/forcecracked` switches the account
  there. `/register` and `/forcecracked` report an exception in that continuation
  (`unexpectedErrorOccurred`).
- A continuation attached to an already failed future runs at once on the calling thread.
  `/register` therefore sends `registeringInfo` before it attaches its handlers, so the success or
  error message always comes second.
- `createDefaultHasher()` throws for any configured algorithm other than `BCRYPT`/`ARGON2`, at hash
  time (registration, password changes); nothing checks the value at startup. Code that hashes a
  new password goes through `enqueueHashPassword`, which turns that into a failed future.
  `needsRehash` checks the value first and rehashes nothing then.

## Related

[login-flow.md](login-flow.md) · [persistence.md](persistence.md) · [mojang-profiles.md](mojang-profiles.md) ·
[migrators.md](migrators.md) · [commands-and-permissions.md](commands-and-permissions.md) ·
[configs-and-messages.md](configs-and-messages.md) · [api-and-events.md](api-and-events.md) ·
[security.md](security.md) · [../TESTING.md](../TESTING.md) (sections S and P)
