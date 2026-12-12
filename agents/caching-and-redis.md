# Caching and Redis

NavAuth keeps two caches in the proxy's memory: **profile answers** (is this name premium, see
[mojang-profiles.md](mojang-profiles.md#profile-cache)) and **database reads** (accounts and
credentials). An optional **Redis** server, shared by the proxies of one network, adds a second tier
for profile answers and an invalidation channel: a change on one proxy drops the copies on the
others at once. Every cache is a hint. Security decisions read the database, and only Mojang's
session server proves an identity.

Paths: `common/…` = `navauth-common/src/main/kotlin/pl/spcode/navauth/common/…`,
`velocity/…` = `navauth-velocity/src/main/kotlin/pl/spcode/navauth/velocity/…`.

## Where it lives

| Path | What |
| --- | --- |
| `common/infra/cache/DatabaseReadCache.kt` | the database read cache: entries, TTLs, tickets, `changed` / `changedAll`, stats |
| `common/infra/cache/CachingUserRepository.kt`, `CachingUserCredentialsRepository.kt` | the bound repositories: the cache in front of `UserRepositoryImpl` / `UserCredentialsRepositoryImpl` |
| `common/infra/cache/AfterCommit.kt` | collects the accounts a transaction wrote; reports them after commit, forgets them on rollback |
| `common/infra/cache/CacheInvalidationBus.kt` | invalidation messages between proxies (format below); `coherent` |
| `common/domain/common/CachedRead.kt` | `CachedRead(value, fromCache)`, the answer of a `...Cached` read |
| `common/application/user/UserChangedException.kt` | a PreLogin rename found the row changed since it was cached |
| `common/infra/redis/SharedRedis.kt` | the Redis interface, `DisabledRedis`, `RedisStats` |
| `common/infra/redis/LettuceRedis.kt` | the Lettuce implementation: connections, subscription, health check, timeouts |
| `common/infra/redis/RedisProfileTier.kt` | profile answers in Redis (`SharedProfileTier`), entry format |
| `common/infra/redis/CircuitBreaker.kt`, `RedisAddress.kt` | failure circuit; masked address and sanitised error messages |
| `common/config/RedisConfig.kt`, `DatabaseCacheConfig.kt` | sections `redisConfig`, `databaseCacheConfig` of `config.yml` |
| `common/module/RedisModule.kt` | binds `SharedRedis`, `SharedProfileTier`, the bus (installed by `DataPersistenceModule`) |
| `velocity/command/admin/CacheAdminCommand.kt` | `/navauth cache clear [name]`, `/navauth cache stats` |
| `navauth-common/src/test/kotlin/integration/cache/`, `integration/redis/`, `unit/redis/`, `fake/FakeSharedRedis.kt` | tests; `integration/redis/*` start a Redis container |

## Database read cache

**Bindings.** `DataPersistenceModule` binds `UserRepository` → `CachingUserRepository` and
`UserCredentialsRepository` → `CachingUserCredentialsRepository`, both wrapping the `...Impl`
singletons. Code that builds an `...Impl` itself (migrators, most tests) bypasses the cache.

**Which reads may answer from memory.** Only the `...Cached` reads:
`UserRepository.findByUsernameIgnoreCaseCached`, `findByUserUuidCached` and
`UserCredentialsRepository.findSummaryByUserCached`. Their callers are the whole list:

| Caller | Reads |
| --- | --- |
| PreLogin (`LoginListeners.onPreLogin`) | `UserService.findUserByUsernameIgnoreCaseCached` |
| `/lookup` (`PlayerLookupAdminCommand`) | `UserArgumentResolver.resolve(raw, cached = true)`, `UserCredentialsService.findCredentialsSummaryCached` |

Every other read asks the database: password and 2FA checks, registration, premium switches,
renames, data migration, every command that changes an account, the API. The plain
`findByUsernameIgnoreCase` and `findByUserUuid` refresh the cache with their answer;
`findByExactUsername`, `findByMojangUuid` and credentials `findByUser` neither use nor fill it.

**A join on a cached copy.** PreLogin resolves the name on the copy. A refusal, or any state but
`NO_CHANGE` and `PREMIUM_USERNAME_MIGRATED`, is decided again on the database. A rename
(`PREMIUM_USERNAME_MIGRATED`) reads the row again inside its transaction
(`UserService.migrateUsernameNoTx`); a row that differs from the copy throws `UserChangedException`,
nothing is written and the player is denied with the hardcoded `NavAuth: Auth session expired,
please try again` (`LoginListeners.authSessionExpiredComponent`). `NO_CHANGE`
keeps the copy and flags the handshake session `existingUserFromCache`. GameProfileRequest then reads
the account again (by uuid; by name when the copy was "no account") and
`AuthHandshakeSession.confirmExistingUser` takes the current row when its uuid, name and Mojang
UUID equal the copy's. Otherwise the copy is dropped, the handshake session is closed and LoginEvent
denies the connection ("auth session expired"); the next join reads the database. So a join that
completes still reads its account once before anything rests on it: the cache saves the reads of
connections that never get that far (join floods, refused premium handshakes) and of `/lookup`.

**Entries.** `uuid:<uuid>` holds a row (or "no row"), `name:<name.lowercase()>` points to the uuid
the database lookup returned (with duplicate rows the same, lowest uuid), `credentials:<uuid>`
holds a `CredentialsSummary` (has a password, has 2FA): never the hash or the 2FA secret, which
only the uncached `findByUser` returns. A pointer answers only while its row is cached and still
has that name. `maxSize` accounts (three entries each; the product saturates at `Long.MAX_VALUE`),
`expireAfterWrite` plus a per-entry deadline.

**TTL.** `ttl` (10 min) while `CacheInvalidationBus.coherent` (Redis enabled, subscribed, and
`publishing`: this proxy's own messages reach Redis), else `ttlWithoutRedis` (5 s). Every change of that state drops everything: invalidations may have been
missed and the TTL changes. "No account" entries live `negativeTtl` (default `0s`: never), never
longer than the current TTL. `enabled: false`, `maxSize: 0` or both TTLs `0s` turn the cache off.

**Writes.** `update` and `insert` (users), `save`, `insert`, `deleteByUser` and
`replacePasswordIfUnchanged` (credentials) run in
`transaction(database)`, which joins an outer transaction, and register the account with
`AfterCommit`. After the root transaction commits, `DatabaseReadCache.changed(uuid, keys)` drops
the account here and publishes it; more than 256 accounts in one transaction become one
`changedAll()`. A rollback drops the list: nothing is invalidated or published. This also runs
when the cache is off, so that other proxies drop their copies. An import (`MigrationManager`)
ends with `changedAll()`, also after a failure.

**Races.** A fill takes `ticket()` (a generation counter) before its database read; every
invalidation increments it and a fill with an older ticket is dropped, so a row read before a
commit never outlives the invalidation of that commit. `ProfileCache` does the same for its memory
tier: a Redis answer read before an invalidation of profiles is not put into memory after it. Reads inside a transaction on the same
database neither use nor fill the cache (the row may be uncommitted).

## Redis

**Off by default** (`redisConfig.enabled: false`): `SharedRedis` is `DisabledRedis`, the profile
tier `SharedProfileTier.NONE`, nothing is published and `coherent` is false.

**Lifecycle.** `NavAuthVelocity` calls `SharedRedis.start()` after the database is up and
`close()` at shutdown, before the database closes. `LettuceRedis` connects on its own daemon thread
(`NavAuth Redis`) and retries after 2, 4, 8, 16, then every 30 s: one warning, then debug lines.
NavAuth starts and works while Redis is down. Once connected, Lettuce reconnects by itself
(`autoReconnect`), rejects commands while disconnected, and has a TCP keepalive. Lettuce runs on
Velocity's own Netty; only Netty's DNS resolver ships with NavAuth
([build-and-release.md](build-and-release.md#shading)), so a Lettuce update that needs another
Netty module fails only on a real proxy.

**Two connections.** One for commands; one subscribed to `<keyPrefix>invalidate:v1`. `subscribed`
becomes true on Redis' subscribe confirmation and false when the pub/sub connection drops or the
health check (a `PING` on it every 5 s) fails; the health check also subscribes again. Each change
logs once (info / warning) and reaches the bus listeners, which is what drops the database cache.
A refused subscription logs one warning; `NOPERM` (an ACL user without the channel pattern
`&<keyPrefix>*`) says so. `publishing` is true while the command connection is open, the circuit is
closed and no message was lost.

**Calls.** `get` sends `GET` and `PTTL` together and waits at most `commandTimeout`; it is skipped
(a miss) inside an Exposed transaction, so no pool connection waits for Redis. `set` (`PX`),
`delete` (`UNLINK`) and `publish` are sent without waiting, on one connection and so in order.
`deleteByPrefix(prefix, then)` runs `SCAN MATCH <prefix>*` and `UNLINK` on the Redis thread, then
`then` (also after a failure): `ProfileCache.invalidateAll` publishes `profiles` from there, so no
proxy refills its memory from keys not deleted yet. Three failures in a row open the
`CircuitBreaker`: no calls for 30 s (one warning), then one trial; a success closes it (one info).

**Lost messages.** A `publish` dropped (not connected, circuit open) or failed sets `publishLost`:
`publishing` turns false, so this proxy's own cache is not `coherent` either (one warning until a
message reaches Redis again). Every 5 s the health check sends one `PING` on the command connection
(when the circuit lets a trial through); when it answers, the flag clears and the bus publishes
`users` and `profiles`: the lost messages are unknown, so every proxy drops everything. If those
fail too, the flag is set again and the next check retries.

**Keys and messages** (versioned; a later format gets a new version):

| What | Format |
| --- | --- |
| profile answer | key `<keyPrefix>profile:v1:<name.lowercase()>`, `PX` = the answer's TTL, value `{"s":"found","id":"<uuid>","name":"<Mojang spelling>","src":"PLAYERDB\|MINETOOLS\|MOJANG\|VERIFIED","at":<epoch ms>}` or `{"s":"not_found","at":…}` |
| invalidation | channel `<keyPrefix>invalidate:v1`, `{"v":1,"proxy":"<id>","kind":"profile","name":…}`, `"kind":"profiles"`, `"kind":"user","uuid":…,"keys":[…]`, `"kind":"users"`, `"kind":"user_name","name":…` |

A profile value is used only when `s` is known, `src` is a `ProfileSource`, `id` a canonical UUID
and `name` a Minecraft name equal to the key ignoring case; anything else is a miss (one debug
line). A `user` message carries the uuid and the keys the account has now; the receiving proxy
drops the keys of its own cached row too, which covers the old name. A `user_name` message
(`/navauth cache clear <name>`) drops the name pointer and the row it points to, for a name the
database no longer has. `proxy` is a random id per
start: a proxy ignores its own messages, messages of another `v` and malformed ones (debug).

## Rules

- **Security decisions read the database.** A new caller of a `...Cached` read is a security
  review: it never decides a password, a 2FA code, a premium switch, a registration, a rename or
  an admin change. When unsure, read the database.
- **Every write goes through the repository interface**, so `AfterCommit` sees it. A write that
  bypasses it (a migrator, raw SQL, `/navauth db fix`) must end with
  `DatabaseReadCache.changedAll()`. Flyway migrations run before the cache exists.
- **Invalidate after commit, never before**; a rollback publishes nothing.
- **Invalidate every key an account had and has.** A new cached key (another index) goes into
  `DatabaseReadCache.keysOf` and must be derivable from the row.
- **No account data in Redis:** no rows, hashes, TOTP secrets or credentials; messages carry only
  uuids and keys. Never log the Redis password or a URI with user info: use `RedisAddress.masked`
  and `RedisAddress.sanitize`.
- **Redis is optional:** every Redis failure is a miss, never "not found", never a refused login.
  Never call Redis on a Velocity network thread or inside a database transaction.
- Key normalisation stays `String.lowercase()`, identical to `username_lowercase`.
- Changing a key or message format adds a new version (`profile:v2:`, `invalidate:v2`, `"v":2`):
  proxies of the old and new version share one Redis during a rolling upgrade. The new version
  publishes both formats until no proxy reads only the old one, or older proxies miss its
  invalidations and keep stale copies for the full `ttl`.
- **Only this proxy's own answers are trusted.** A profile answer read from Redis
  (`CachedProfile.Found.shared`) never renames an account and never reaches `fetchProfileInfo`
  (`/premium`, `/forcepremium`, other linking commands), whatever its `src` says: only an API
  answer this proxy got or a login Mojang verified here is.

## Traps

- **Redis must be as protected as the database.** Whoever can write to it can store profile
  answers or flood invalidations. That logs no one in, and a shared answer never renames or links
  an account, even one marked `VERIFIED` ([mojang-profiles.md](mojang-profiles.md#profile-cache)).
  But PreLogin uses shared answers: a forged "found" forces online mode for a name (its cracked
  player cannot join), and a forged "not_found" lets someone register an unregistered premium name
  as cracked; the owner then meets the name-conflict flow. The docs ask for a password or ACL
  user, no internet exposure and `rediss://` across hosts.
- An ACL user without the channel pattern `&<keyPrefix>*` reads and writes keys but never
  subscribes (one warning): its caches stay non-`coherent` (short TTL), and its publishes fail too.
- A read replica or read/write split behind the database URL can return a row from before a commit
  after the invalidation of that commit arrived: that copy then lives the full `ttl`. NavAuth reads
  must go to the primary.
- Proxies of one network need the same `keyPrefix`; networks sharing one Redis need different ones.
  A proxy of an older version neither reads nor publishes: upgrade every proxy before enabling
  Redis.
- Several proxies without Redis: a change on another proxy reaches this proxy's `...Cached` reads
  after up to `ttlWithoutRedis`. Raising it on several proxies only delays `/lookup` and the
  PreLogin decision (GameProfileRequest still reads the database), but keep it short.
- `ticket()` is global: any invalidation drops every fill in flight. That costs a refill, never a
  stale entry.
- A `...Cached` read inside a transaction asks the database; inside `TransactionService` it is no
  cache hit.
- `get` waits for two answers (`GET`, `PTTL`) with one deadline; a profile answer without expiry
  (written by hand) is kept in memory for the memory TTL at most.
- `UsedTotpSteps` (one use of a 2FA code per 30 s step) stays per proxy; Redis does not share it.
- `integration/redis/*` need Docker and the `redis:7.4-alpine` image; they skip without Docker.

## Related

[mojang-profiles.md](mojang-profiles.md) · [persistence.md](persistence.md) ·
[login-flow.md](login-flow.md) · [security.md](security.md) ·
[configs-and-messages.md](configs-and-messages.md) · [../TESTING.md](../TESTING.md) (sections C, D, L)
