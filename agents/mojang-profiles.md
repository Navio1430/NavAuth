# Mojang profiles

NavAuth asks a profile API whether a name belongs to a premium (Mojang) account and which Mojang
UUID owns it. The answer decides whether a connection must authenticate with Mojang and gates the
premium switch and renames. It is a hint about a name, not proof of identity: answers are cached
and can be stale, and only Mojang's session server proves who is connecting, during login.

Paths: `common/…` = `navauth-common/src/main/kotlin/pl/spcode/navauth/common/…`,
`velocity/…` = `navauth-velocity/src/main/kotlin/pl/spcode/navauth/velocity/…`.

## Where it lives

| Path | What |
| --- | --- |
| `common/application/mojang/ProfileService.kt` | `fetchProfileInfo(usernameCaseIgnored, useNotFoundCache = false): MojangProfile?`; `lookupProfile(…, sharedAnswers)` → `ProfileLookup(profile, trustedForRename)`; `forget(name)`, `rememberVerified(profile)` |
| `common/application/mojang/ProfileApiFetchException.kt` | "could not decide"; carries `causes` |
| `common/domain/mojang/MojangProfile.kt` | `MojangProfile(uuid: MojangId, name: Username)`, enum `MojangProfileApi { PLAYERDB, MINETOOLS, MOJANG }` |
| `common/infra/mojang/CompositeProfileService.kt` | the bound `ProfileService`: cache, API order, error handling |
| `common/infra/mojang/ProfileApiCooldowns.kt` | which APIs to ask now: rate limits (429) and failures |
| `common/infra/mojang/ProfileApiHttp.kt` | shared request (user agent), 429 → `ProfileApiRateLimitedException` |
| `common/infra/mojang/PlayerDbProfileService.kt` | `GET https://playerdb.co/api/player/minecraft/<name>` |
| `common/infra/mojang/MojangProfileServiceImpl.kt` | `GET https://api.minecraftservices.com/minecraft/profile/lookup/name/<name>` |
| `common/infra/mojang/MineToolsProfileService.kt` | `GET https://api.minetools.eu/uuid/<name>` |
| `common/infra/mojang/ProfileCache.kt` | found / not-found cache in two tiers; `ProfileSource`, `CachedProfile`, stats |
| `common/infra/mojang/SharedProfileTier.kt` | the second tier's interface (`NONE` without Redis); `RedisProfileTier` implements it ([caching-and-redis.md](caching-and-redis.md)) |
| `common/config/MojangAPIConfig.kt` | section `mojangAPIConfig` of `config.yml` |
| `common/module/ServicesModule.kt`, `HttpClientModule.kt` | `ProfileService` → `CompositeProfileService`; the `HttpClient` |
| `navauth-common/src/test/kotlin/unit/mojang/*`, `fake/FakeProfileService.kt` | unit tests; the fake used by login scenario tests |

## How it works

**Answer contract.** A `MojangProfile` means the name is premium: `uuid` is the Mojang UUID and
`name` Mojang's spelling (lookups ignore letter case). `null` means no premium account has that
name: every API said so, or Mojang did (its answer is authoritative, see below).
`ProfileApiFetchException` means NavAuth could not decide.

**`CompositeProfileService.fetchProfileInfo`:**

1. The cache key is `name.lowercase()` ([Profile cache](#profile-cache)). A cached `Found` is
   returned to every caller; one read from Redis only to `lookupProfile` with
   `sharedAnswers = true` (PreLogin's first pass), whatever its source says. A
   cached `NotFound` is returned (as `null`) only when `useNotFoundCache` is true; otherwise it is
   ignored and the APIs are asked.
2. `ProfileApiCooldowns.plan(apiOrder)` decides which APIs to ask (below); default order
   `[PLAYERDB, MINETOOLS, MOJANG]` (new installs; existing files keep theirs). Each request is
   bounded by `apiTimeout` (default 5 s). The first API that returns a profile wins: it is cached
   (with the API as its `ProfileSource`) and returned, even when an earlier API threw.
3. An API that returns `null` passes to the next; one that throws is remembered and the next is
   asked. Every answer (profile or `null`) clears the API's cooldown; a 429 starts a rate limit,
   `ProfileApiNoAnswerException` (the API works but cannot tell about this name) starts none, any
   other exception a failure cooldown. All three leave the lookup undecided.
4. No profile found: when Mojang answered "not found", the result is `null` even if another API
   threw or was skipped; otherwise, if any API threw or was skipped for a rate limit,
   `ProfileApiFetchException` (nothing cached). A `null` result
   is cached as `NotFound` only when `useNotFoundCache` is true.

**What each API calls "not found":** (HTTP 429 from any of them throws
`ProfileApiRateLimitedException` before the body is read)

- PlayerDB: HTTP 400 with `code` `minecraft.invalid_username` → not found; 2xx with `code`
  `player.found`, `data.player.raw_id` and `data.player.username` → a profile; HTTP 500 with
  `code` `minecraft.api_failure` (PlayerDB could not ask Mojang; it answers so for many unknown
  names, the same way every time) → `ProfileApiNoAnswerException`; anything else, also another 400
  `code`, is an error.

- Mojang: HTTP 404 → not found; 2xx → a profile (a missing `id` or `name` is an error); anything
  else is an error.
- MineTools: a non-2xx status is an error. A 2xx answer with `status` `OK`, `id` and `name` is a
  profile; `status` `ERR` with `id` null is not found (MineTools echoes the queried name in
  `name`); anything else, including a body that is not JSON, is an error.

**Cooldowns (`ProfileApiCooldowns`, in memory, per proxy):**

- **Rate limited** (429): not asked until `Retry-After` (seconds or HTTP date, 1 s to 1 h) has
  passed; without the header (Mojang sends none) `rateLimitCooldown` (default 60 s), doubled per
  429 in a row up to 10 min (`MAX_BACKOFF`). An answer resets the doubling. 429s of requests sent
  before the first one arrived do not double it; a later `Retry-After` extends it. A skipped API is
  listed in the outcome as `rate limited, not asked for N s` and counts as a failure.
- **Failed** (any other exception): asked after the APIs without a cooldown for `failureCooldown`
  (default 30 s; `0s` turns it off), never skipped. A failure never shortens a running rate limit.
- Entering a cooldown logs one warning; requests already in flight do not log again.

**HTTP:** blocking `HttpClient.send` with the `User-Agent` `ProfileApiHttp.USER_AGENT` (PlayerDB
asks for an identifying one); worst case for one lookup is about `apiTimeout` × number of APIs
(15 s by default). `ProfileApiFetchException` logs itself when constructed: one error line for
the name plus one per cause with its stack trace.

## Profile cache

`ProfileCache` keeps answers by `name.lowercase()` in two tiers: the proxy's memory (Guava,
`profileCacheMaxSize` entries, default 100 000; `0` keeps none) and, with Redis, a tier every proxy
of the network shares ([caching-and-redis.md](caching-and-redis.md#redis)). Entries are
`Found(profile, source)` or `NotFound`. A `Found` lives `profileCacheTTL` (default 5 min), a
`NotFound` `profileNotFoundCacheTTL` (default `null`: the same), in both tiers; read at startup.

- **Read:** memory, then the shared tier. A shared entry fills memory for its remaining time in
  Redis, never longer than the memory TTL, and is marked `shared`; not when an invalidation landed
  while Redis answered (a generation counter, as in the database read cache).
- **Write:** an API answer goes to both tiers (`putFound`, `putNotFound`).
- **Verified write-through:** when Mojang's session server authenticated a premium handshake
  (GameProfileRequest, online mode, `ENFORCE_PREMIUM`; also when the login is then refused),
  `rememberVerified` stores `Found(name, uuid, VERIFIED)`, and other proxies drop their memory copy
  when this proxy held another answer. The only write not from a profile API.
- **Trust:** `Found.trustedForRename` is true for an answer this proxy got itself (from an API, or
  `VERIFIED` by a login here), false for any read from the shared tier, `VERIFIED` included: anyone
  who can write to Redis can write that source. PreLogin renames an account only on
  a trusted answer: when the first pass would rename on an untrusted one, `UsernameResolutionService`
  asks again with `sharedAnswers = false` (memory answers of this proxy, then the APIs) and decides
  on that. `fetchProfileInfo` (commands) never returns an untrusted shared `Found`.
- **Invalidation:** `invalidate(name)` drops one name in both tiers and on every proxy; its
  caller is a PreLogin rename that moved an account off a name (`forget(oldName)`). Nothing drops
  every answer at once except a received `profiles` message, which clears this proxy's memory
  only (sent after lost Redis messages, [caching-and-redis.md](caching-and-redis.md)).

## Where lookups happen

| Caller | Name | `useNotFoundCache` | On `ProfileApiFetchException` |
| --- | --- | --- | --- |
| PreLogin: `UsernameResolutionService.resolveUsernameConflicts` (`lookupProfile`; a rename on a shared answer asks again with `sharedAnswers = false`) | connection name | `true` (`false` for the second lookup) | `ProfileAPIFailure`: kick with `profileApiFailureKickMessage`, never a guess |
| `/premium` (`velocity/command/user/PremiumAccountCommand.kt`) | the player's name | `false` | `unexpectedErrorOccurred` |
| `/forcepremium` (`ForcePremiumAdminCommand`) | stored name of the target | `false` | `unexpectedErrorOccurred` |
| `/migrateuser` (`MigrateUserDataAdminCommand`), then `UserService.migrateData` | the new name (looked up twice) | `false` | `unexpectedErrorOccurred` |
| Migrators | none: LibreLogin's premium status comes from `premium_uuid` | — | — |

How PreLogin uses the answer (premium or offline, renames, refusals) is in
[login-flow.md](login-flow.md#username-resolution). A found profile can rename the account that
holds its Mojang UUID there, before Mojang verified the connection.

PreLogin may use the not-found cache because every cracked join looks its name up: caching "not
found" spares the APIs during join waves. A stale `NotFound` cannot hand out an account: an
existing premium account still requires online mode, and the session-server check refuses another
Mojang UUID (`LoginScenarioTests`, "stale not-found cache for a reclaimed name").

## Identity

A profile answer can be minutes old (`profileCacheTTL`), another proxy may have written it
(Redis), a third-party API can lag behind Mojang,
and names are released and reclaimed. Identity is proven only by the Mojang session server during
login (online-mode encryption), compared with the stored `mojang_uuid` in
`AuthHandshakeSession.verifyPremiumIdentity`: [login-flow.md](login-flow.md). A stale answer at
PreLogin can refuse a login or demand online mode; it never hands out a stored identity.

## Rules

- **Authoritative decisions never trust the not-found cache.** Premium switches, renames and
  `/migrateuser` call `fetchProfileInfo` with `useNotFoundCache = false`; only PreLogin username
  resolution passes `true`.
- **A profile answer is never proof of identity.** Never hand a connection a stored identity,
  auto-login or rename an account on a profile answer alone; that needs the Mojang-verified UUID
  ([login-flow.md](login-flow.md), [security.md](security.md)).
- **A failed lookup is never "not found".** `ProfileApiFetchException` refuses or aborts; never
  fall back to treating the name as cracked. A Redis error or a malformed Redis value is a miss.
- **An answer read from Redis never renames or links an account**, whatever its `src`
  (`trustedForRename`); a new rename or linking path asks with `sharedAnswers = false`.
- The cache key stays normalised exactly like `username_lowercase` (`String.lowercase()`).
- Lookups are blocking HTTP: never on Velocity network threads, never inside a database
  transaction.
- A new API gets a `MojangProfileApi` constant (admins list them in `apiOrder`, so the names are a
  config contract), builds its request with `ProfileApiHttp.get`, calls
  `ProfileApiHttp.throwIfRateLimited` first and returns `null` only for a definite "not found";
  anything else throws.
- **Never ask a rate-limited API before its wait has passed.** The wait comes from the API
  (`Retry-After`) or from `rateLimitCooldown`; an admin's `apiOrder` never overrides it.
- Mojang's "not found" is authoritative: another API's error never turns it into a failure. Without
  it, any API error fails the lookup.

## Traps

- `Found` entries this proxy got itself are served to every caller, commands included: `/premium`
  can act on an answer up to `profileCacheTTL` old.
- `profileCacheTTL: 0s` keeps no found answer, also not the verified ones.
- A `VERIFIED` entry is still only a hint: it says who held the name when they last logged in on
  this proxy, or (read from Redis) what someone wrote there.
- Names go into the request URL unencoded. The default `usernamePattern` is safe; a pattern that
  allows spaces, `/`, `?` or `#` makes lookups fail or ask about another name.
- `ProfileApiFetchException` already logs at error level; do not log it again with its stack trace.
- `HttpClientModule` is unscoped: each injection gets a new `HttpClient`.
- `integration/service/MojangProfileServiceTests` calls the real Mojang API and needs network.
- PlayerDB serves found players from a cache: its answers carry `Cache-Control: max-age=2678400`
  (31 days) and `meta.cached_at`, which was 4 to 10 days old for well-known names. A renamed or
  reclaimed name can map to its old owner for days (MineTools caches for 24 h, Mojang 5 min). Like
  every stale answer it can refuse a login or trigger a PreLogin rename, never hand out an identity
  ([login-flow.md](login-flow.md#traps)).
- Cooldowns live in memory: a proxy restart forgets them and asks a rate-limited API again.
- PlayerDB's `minecraft.api_failure` must stay a no-answer, not a failure: unknown (cracked)
  names cause it often, and a failure cooldown would keep PlayerDB last most of the time.
- With `MOJANG` rate limited, a cracked name gets no authoritative "not found": unless another
  API finds it, the lookup fails (`ProfileAPIFailure` at PreLogin) until Mojang is asked again.
- Changing the default `apiOrder` reaches only new installs; existing installs keep their list
  (`ConfigUpgradeTests`).

## Related

[login-flow.md](login-flow.md) · [accounts.md](accounts.md) · [security.md](security.md) ·
[configs-and-messages.md](configs-and-messages.md) · [migrators.md](migrators.md) ·
[../TESTING.md](../TESTING.md) (section L)
