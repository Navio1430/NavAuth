# Login flow

How a connection becomes an authenticated player. Velocity runs with `online-mode = false`;
NavAuth decides per connection whether Mojang must authenticate it (premium) or the player logs in
with a password (cracked). Everything here is security-critical: read [security.md](security.md)
before changing it.

## Where it lives

| Path | What |
| --- | --- |
| `velocity/listener/velocity/LoginListeners.kt` | PreLogin, GameProfileRequest, LoginEvent, PostLogin |
| `common/application/auth/username/UsernameResolutionService.kt` | decides online/offline mode and renames at PreLogin |
| `common/domain/auth/handshake/AuthHandshakeSession.kt` | state of one connection between PreLogin and PostLogin; `verifyPremiumIdentity` |
| `common/application/auth/handshake/AuthHandshakeSessionService.kt` | handshake sessions, Guava cache, `SESSION_TTL` 15 s |
| `velocity/infra/auth/VelocityUniqueSessionId.kt` | session key `username:ip:port` |
| `common/application/auth/session/AuthSessionService.kt` | auth sessions of connected players |
| `velocity/application/auth/session/VelocityAuthSessionFactory.kt`, `velocity/infra/auth/*AuthSession.kt`, `common/infra/auth/*` | login, register and auto-login sessions, timers, attempts |
| `velocity/listener/velocity/ConnectionListeners.kt` | initial server (limbo or target), server switches, disconnect |
| `velocity/listener/velocity/ChatListeners.kt`, `CommandsListeners.kt` | chat and commands before login |
| `velocity/application/auth/InvalidSessionCacheService.kt` | descriptive "invalid session" message for a failed premium handshake |
| `velocity/application/server/*` | limbo / initial server selection and sending players on |
| `common/domain/auth/session/PreAuthHolds.kt`, `velocity/application/auth/session/PreAuthHoldService.kt` | pre-auth holds of other plugins: post the event, start or hold the session |
| `velocity/listener/velocity/OfflineEncryptionListeners.kt` | offline encryption at PermissionsSetup, the join notice ([offline-encryption.md](offline-encryption.md)) |

## Steps

1. **PreLogin** (`PostOrder.LAST`, whole body in try/catch → deny on any error):
   - drops a stale handshake session with the same id;
   - name must match `usernamePattern`, else `invalidUsernameError`;
   - `UsernameResolutionService.resolveUsernameConflicts(name, accountByNameIgnoreCase)` returns
     `ENFORCE_PREMIUM` (Velocity forces online mode: Mojang encryption + session server) or `NONE`
     (offline), or a failure reason that becomes a kick message. The account may be a copy from the
     read cache: only a `NO_CHANGE` success goes on with it, anything else is decided again on the
     database, and a rename on an outdated copy is denied with the hardcoded `NavAuth: Auth session expired, please
     try again` (`LoginListeners.authSessionExpiredComponent`)
     ([caching-and-redis.md](caching-and-redis.md#database-read-cache));
   - stores an `AuthHandshakeSession(existingUser, connUsername, encryption, state,
     existingUserFromCache)`.
2. **GameProfileRequest** (after Mojang authentication for online connections): a session built
   on a cached copy first reads the account from the database (`confirmExistingUser`); when uuid,
   name or Mojang UUID changed, the copy is dropped and the session closed (LoginEvent denies, the
   player joins again). An online `ENFORCE_PREMIUM` connection's Mojang-verified name and UUID go to
   the profile cache (`rememberVerified`), also when the login is then refused. Then
   `session.verifyPremiumIdentity(event.isOnlineMode, originalProfile.id)`. If it holds and an
   account exists, the profile gets the stored UUID and name (backends see the account's UUID).
   If not, the player keeps their own profile and the session is flagged. When it holds and no
   account exists, but an account already has the UUID Velocity assigned
   (`event.originalProfile.id`):
   - offline connection (a cracked account registered under this name was renamed and kept the
     name's offline UUID): the connection gets a fresh UUID (`unusedOfflineStyleUuid`: random,
     version 3 like an offline UUID, checked against the database; fails closed after 5 tries)
     and goes on as a new player. `/register` stores this UUID;
   - premium connection: the session is flagged `uuidInUseByAnotherAccount` and the connection
     gets a throwaway random-UUID profile (name and properties kept) until LoginEvent denies it.

   Then **PermissionsSetupEvent** (`PostOrder.FIRST`, only with `offlineEncryptionConfig`
   `enabled: true`): a cracked connection of a client that can do it is encrypted without Mojang
   before Velocity writes Set Compression; the login waits for it. A failure after the request
   disconnects the player; anything before it leaves the connection unencrypted
   ([offline-encryption.md](offline-encryption.md)). It changes nothing about identity: the
   connection stays offline.
3. **LoginEvent** (`priority = Short.MIN_VALUE`, runs last, only ever denies): denies a missing
   session ("Auth session expired"), a premium identity mismatch
   (`premiumUsernameOwnedByAnotherAccountError` or `unexpectedLoginErrorKickMessage`) and a premium
   connection whose UUID belongs to an account (`usernameUnavailableKickMessage`).
4. **PostLogin** (`PostOrder.FIRST`): creates and registers the auth session
   (`createAuthSession`), then closes the handshake session. A flagged handshake session gets no
   auth session: the player is disconnected.
   - `ENFORCE_PREMIUM`: refused unless `player.isOnlineMode`. Existing account: a password an
     import left on it is removed (`UserService.removeLeftoverPremiumPassword`); if it still
     requires credentials (2FA) a login session is created, otherwise an auto-login session. No
     account: a premium account is stored with the Mojang UUID as its UUID, then an auto-login
     session.
   - `NONE`: login session for an existing account, register session otherwise.
   - Every session then goes through `PreAuthHoldService.startOrHold` ([Pre-auth hold](#pre-auth-hold)):
     without a hold it starts at once (`AuthSession.start()`: time limit and prompts, or the
     auto-login of a premium session).
5. **Initial server** (`PlayerChooseInitialServer`, lowest priority): unauthenticated players go
   to a `limboServers` server (state `WAITING_FOR_ALLOCATION` → `WAITING_FOR_HANDLER`),
   authenticated ones to `initialServers`. **ServerPreConnect** (`Short.MIN_VALUE`) keeps
   unauthenticated players on the limbo and denies players without a session. It returns when the
   result is already denied and decides on `event.result.server`, the server Velocity really
   connects to. An unauthenticated player already on a server (the limbo) whom a command or plugin
   tries to move elsewhere is only refused and stays there. One with no server yet (Velocity tries
   the next server of its list because the limbo could not be reached) is disconnected with
   `limboUnreachableError`.
6. **Login / register / 2FA** run on the limbo through commands (`/login`, `/register`, `/2fa`).
   The time limit (`maxLoginDuration`) and the repeating prompts start when the session starts:
   in PostLogin, not when the limbo is reached, unless the session was held. `maxLoginAttempts` wrong passwords kick; a login
   session verifies one attempt at a time ([accounts.md](accounts.md#encryption-queue)). The session
   checks the copy of the credentials read in PostLogin; every attempt ends only after
   `UserCredentialsService.isStillStored` (one read on the `db` executor) finds that copy still
   stored. Otherwise (changed by an admin command or another proxy meanwhile) the attempt ends
   `CredentialsChanged`, whatever was typed and without using an attempt, and the player is kicked
   with `loginCredentialsChangedError`. On success
   the session is authenticated (`UserAuthenticatedEvent`) and the player is sent to the initial
   server (`VelocityServerConnectService`); after a password login the stored hash may then be
   rehashed in the background ([accounts.md](accounts.md#rehash-on-login)).
7. **Disconnect** closes the auth session and removes the player's hashing task from the queue.

## Pre-auth hold

Another Velocity plugin (e.g. an antibot check on the limbo) can hold a player through the API
event `PreAuthSessionEvent` ([api-and-events.md](api-and-events.md)) before NavAuth marks them as
logged in:

- cracked player (and a premium one with 2FA): hold → the plugin's check → release → `/login` or
  `/register` → authenticated, `UserAuthenticatedEvent`;
- premium player: Mojang verification and, for a new name, the premium account (both in PostLogin
  as without a hold) → limbo → the plugin's check → release → authenticated,
  `UserAuthenticatedEvent`, `premiumAuthSuccess`, transfer to the initial server.

- The event's `Player` already has the profile GameProfileRequest gave the connection (the one
  backends see): the stored UUID and name of an existing account, the Mojang UUID of a new premium
  player (the account is stored before the event), the offline UUID of a new cracked player, or
  the fresh UUID when that offline UUID belongs to another account (the UUID `/register` stores; a
  new one on every join until then). Only an existing account's UUID is final. A
  flagged handshake (identity mismatch, or the throwaway random UUID of `uuidInUseByAnotherAccount`)
  is disconnected in PostLogin before `createAuthSession`, so no plugin ever sees it in the event.
  A cracked player's identity is claimed, not proven, until the login.
- `startOrHold` attaches a `PreAuthHolds` to the session, posts the event synchronously from
  NavAuth's PostLogin listener (the thread Velocity runs it on, `NavAuth - Task Executor #N`) and
  closes it: listeners can take holds only while the event is posted.
- Every way out ends a hold: `holdUntil(reason, check)` releases or denies when the plugin's
  `CompletionStage<AuthHoldResult>` completes, and an exception, a cancel or a `null` result deny
  with `preAuthHoldFailedError`. A listener that throws after taking holds has them denied the same
  way: `NavAuthEventBusInternal.post` calls `ListenerScopedEvent.listenerStarted`/`listenerFailed`
  around each listener (`MethodInvocation.invoke` throws what the listener threw on).
- No hold (or all released or denied during the event): the session starts at once, exactly as
  without the feature. Denied during the event: the player is disconnected with the plugin's reason.
- Held: the session stays unauthenticated and silent (no timer, no prompts; a premium session is
  not authenticated yet), so the player, a premium one too, goes to a limbo as usual. `/login`, `/2fa` and `/register` answer
  `cantUseThisCommandNowError`. A held session starts only when **every hold is released and the
  player has connected to a `limboServers` server** (`ServerPostConnectEvent` →
  `PreAuthHolds.markArrived`), whichever comes last; the start runs as a scheduler task (a release
  may come from a network thread), with the full time limit. A started premium session
  authenticates and is sent to the initial server.
- One `deny(reason)` disconnects the player and ends every hold; later calls do nothing.
- `maxPreAuthHold` (60 s) after PostLogin a still-held player is always disconnected with
  `preAuthHoldTimeoutError`: an unfinished check never lets a player continue.
- A disconnect closes the holds (`AuthSession.markInvalidated`): nothing starts afterwards and the
  timeout task does nothing.

## Chat and commands before login

`ChatListeners` and `CommandsListeners` deny the chat and the commands of a player who is not
authenticated (no auth session counts as not authenticated). Each has two deny-only handlers, and
neither ever sets `allowed()`:

- `onChatFirst` / `onCommandFirst` at `PostOrder.FIRST`: other plugins already see the input of a
  player who is not logged in as denied.
- `onChat` / `onCommand` at `priority = Short.MIN_VALUE`: run after every other plugin and check
  again. `onCommand` decides on the effective command (the result's replacement command, else the
  typed one) and also denies `forwardToServer` results unless the command is one of the allowed
  auth commands ([commands-and-permissions.md](commands-and-permissions.md#commands-before-login)).
- `onPlayerAvailableCommands` runs at `Short.MIN_VALUE` as well.

Velocity runs handlers by `@Subscribe(priority)` whenever it is not 0, higher values first, and by
`order` otherwise; `PostOrder.LAST` maps to −32767. `Short.MIN_VALUE` therefore runs after every
other plugin.

## Username resolution

Decided in this order (`existing` = account found by name in any letter case, maybe a cached copy;
`profile` = profile API answer for the name, may come from the not-found cache or, with Redis,
from another proxy). A rename needs a trusted answer (this proxy's own API answer or a login
Mojang verified on this proxy): on any answer read from Redis, whatever source it claims, the name
is looked up again without shared answers and decided on that ([mojang-profiles.md](mojang-profiles.md#profile-cache)).

| Situation | Result |
| --- | --- |
| profile API failed | refuse `ProfileAPIFailure` |
| `existing` premium, `profile` belongs to another Mojang UUID | refuse `PremiumUsernameOwnedByAnotherAccount` |
| no `existing`, `profile` premium, an account with that Mojang UUID exists | rename it to the Mojang spelling; then refuse `PremiumUsernameNotIdentical` if the connection's spelling differs, else premium (`PREMIUM_USERNAME_MIGRATED`); rename onto a taken name → `UsernameMigrationFailedUsernameAlreadyTaken` |
| `existing` premium, Mojang spelling differs only in letter case | rename to the Mojang spelling, premium |
| `existing` cracked, `profile` premium with the same spelling | offline (`NONPREMIUM_WITH_SAME_PREMIUM_NICKNAME`): password login, never auto-login |
| `existing` cracked, `profile` premium in another case | refuse `NonPremiumWithPremiumConflict` |
| `existing` cracked, connection spelling differs | refuse `NonPremiumUsernameNotIdentical` |
| `existing` premium | connection spelling must equal the stored one, else `PremiumUsernameNotIdentical`; premium |
| no account | premium name: spelling must match Mojang's, premium (`NEW_ACCOUNT`); else offline register |

## Rules

- Only a connection Mojang authenticated (online mode) completes an `ENFORCE_PREMIUM` handshake;
  an offline connection never gets a premium identity or creates a premium account.
- Only the Mojang-verified UUID proves who is connecting; profile API answers are cached and can be
  stale. A stored identity is handed out only when it equals the stored `mojang_uuid`.
- Nothing after PreLogin rests on a cached account copy: GameProfileRequest confirms it against
  the database first. A new listener step that reads an account reads the database.
- A login completes only with the credentials stored at that moment, never with the session's
  older copy alone (`LoginAuthSession.completeAttempt`).
- Every listener fails closed: an exception or a missing session denies or disconnects. An allowed
  result lets the connection continue without NavAuth's checks.
- Session keys include the IP; never key a session by name or port alone.
- `LoginEvent`, `ServerPreConnect`, command and chat handling stay at `Short.MIN_VALUE` and
  deny-only; PostLogin stays first.
- Nothing blocking (database, HTTP, hashing) on Velocity network threads: listeners use async
  tasks, commands `@Async`, hashing the encryption queue.

## Traps

- Renames at PreLogin happen before Mojang verified anyone, from possibly stale profile data. They
  never grant access (the identity check refuses the login) and the owner's next join undoes them
  (TESTING.md L16).
- A premium name whose previous owner renamed stays blocked for the new owner until the previous
  owner joins with the new name or an admin acts.
- `AuthSessionState.AUTH_IN_PROGRESS` exists but nothing sets it. A held session is not a state:
  it is `AuthSession.isHeld` (its `PreAuthHolds`), so the limbo routing by state is unchanged.
- An auto-login session is not authenticated while held. Code that assumes every premium session
  is authenticated right after PostLogin is wrong for held players.
- A held session that is released before the player reaches the limbo must not start then: a
  premium player would be authenticated while Velocity is still connecting them to the limbo, and
  the transfer to the initial server would fail with the connection in progress.
- `ServerPreConnect` tells "the limbo could not be reached" from "something tries to move the
  player off the limbo" only by `player.currentServer`: empty means the first connection failed
  and Velocity is trying its next server. Kicking in the second case is never needed, the deny
  alone keeps the player on the limbo.
- A hold denied right away disconnects the player during login, yet Velocity still fires
  `PlayerChooseInitialServer` and `ServerPreConnect` for them, with the session already closed.
  Both listeners check `player.isActive` before warning about a missing session: such a player is
  only denied, without a warning or a second kick.
- Holds of a listener that throws are denied only because `MethodInvocation.invoke` throws on what
  the listener threw and `post` reports it to the `ListenerScopedEvent`. An invocation that
  swallowed exceptions again would leave such a player waiting until `maxPreAuthHold`.
- `LoginScenarioTests.join` mirrors these listeners step by step for end-to-end tests, the cached
  PreLogin read and its confirmation included (`Outcome.JoinAgain`); keep it in step when the
  listeners change.
- A copy outdated by a change on another proxy costs the player one "join again" kick; that is
  the price of never deciding on it.

## Related

[security.md](security.md) · [accounts.md](accounts.md) · [mojang-profiles.md](mojang-profiles.md) ·
[commands-and-permissions.md](commands-and-permissions.md) · [../TESTING.md](../TESTING.md) (section L)
