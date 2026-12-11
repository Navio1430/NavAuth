# Caching and Redis

NavAuth keeps two caches in the proxy's memory, so that joins need fewer requests:

- **Premium answers:** whether a name belongs to a premium (Mojang) account, as the
  [profile APIs](/configuration/premium-name-lookups) said.
- **Accounts:** accounts read from the database while players join, and by `/lookup`.

Both work without anything else. **Redis is optional, and recommended**: with it, every proxy of
your network shares the premium answers (also after a restart), and when an account changes on one
proxy, every other proxy forgets its copy at once. **With several proxies, use Redis.**

Example: Steve joins proxy A. A asks the profile APIs once and stores the answer in Redis. When
Steve joins proxy B a minute later, B reads the answer from Redis instead of asking the APIs again.
Steve changes his password on A: A writes the database and tells B, through Redis, to forget its
copy of Steve's account.

## What is never cached

Passwords, 2FA codes, premium and cracked switches, registrations, renames and every admin
command that changes an account always read the database. A join that started from a cached copy
of an account reads the account from the database again before Mojang's check and before the login
starts. If the account changed in the meantime (on another proxy), the player is asked to join
again once, and the next join uses the current account.

Account data never goes to Redis: no passwords, 2FA secrets or IP addresses. Redis holds only
premium answers (a name and its Mojang UUID) and short messages that name the accounts to forget.

## Accounts cache (`database-cache.yml`)

```yml
enabled: true
ttl: 10m
ttlWithoutRedis: 5s
negativeTtl: '0'
maxSize: 10000
```

| Key | Default | What it does |
| --- | --- | --- |
| `enabled` | `true` | `false`: every read goes to the database |
| `ttl` | `10m` | how long an account is kept while Redis is connected: every proxy hears of each change at once |
| `ttlWithoutRedis` | `5s` | how long an account is kept without Redis, or while Redis is unreachable: a change made on another proxy shows up after at most this long |
| `negativeTtl` | `'0'` (zero) | how long "no account with this name" is kept, for example `3s` (never longer than the TTL above); zero: never |
| `maxSize` | `10000` | most accounts kept; the least recently used go first |

With a **single proxy** and no Redis, you can set `ttlWithoutRedis` to the same value as `ttl`: no
other proxy can change an account behind its back. If you edit the database by hand, run
[`/navauth cache clear`](#commands) afterwards.

## Premium answers cache (`premium-lookups.yml`)

```yml
profileCacheTTL: 5m
profileNotFoundCacheTTL: null
profileCacheMaxSize: 100000
```

| Key | Default | What it does |
| --- | --- | --- |
| `profileCacheTTL` | `5m` | how long a "premium" answer is kept; with Redis, every proxy shares it this long; `0s` keeps none |
| `profileNotFoundCacheTTL` | `null` | how long a "not premium" answer is kept; only joins use it; `null`: as long as `profileCacheTTL` |
| `profileCacheMaxSize` | `100000` | most answers kept in the proxy's memory; the least recently used go first; `0` keeps none |

When Mojang confirms a premium player during the login, NavAuth stores that name and account as
the freshest answer there is.

## Redis (`redis.yml`)

```yml
enabled: false
uri: redis://127.0.0.1:6379
username: ''
password: ''
database: 0
keyPrefix: 'navauth:'
connectTimeout: 2s
commandTimeout: 500ms
```

| Key | Default | What it does |
| --- | --- | --- |
| `enabled` | `false` | `true`: connect to Redis |
| `uri` | `redis://127.0.0.1:6379` | `redis://host:port`, or `rediss://host:port` for TLS. Put the user name and password in the keys below, not here |
| `username` | empty | ACL user (Redis 6 or newer); empty: the default user |
| `password` | empty | the password (`requirepass` or the ACL user's); never written to the log |
| `database` | `0` | Redis database number |
| `keyPrefix` | `navauth:` | prefix of every key and channel; the same on every proxy of one network, different for networks that share one Redis |
| `connectTimeout` | `2s` | how long a connection attempt may take |
| `commandTimeout` | `500ms` | how long NavAuth waits for one answer; a slower Redis is skipped |

Changes to `redis.yml` and `database-cache.yml` need a restart.

### Setting it up for several proxies

1. Install Redis 6 or newer where every proxy can reach it, and [secure it](#securing-redis).
2. **Update NavAuth on every proxy first.** A proxy with an older NavAuth neither reads Redis nor
   tells the others about changes.
3. Put the same `redis.yml` on every proxy (same `uri`, `database` and `keyPrefix`), with
   `enabled: true`.
4. Restart the proxies. The log says `Connected to Redis at …` and
   `Listening to cache invalidations of other proxies over Redis`.
5. Check with `/navauth cache stats`: Redis connected, invalidations `yes`, accounts kept `10 min`.

### When Redis is down

Players keep joining. The proxy logs one warning, asks the profile APIs and the database instead,
and keeps accounts only for `ttlWithoutRedis`, because it may miss changes made on other proxies.
NavAuth reconnects by itself and logs when Redis answers again. NavAuth also starts while Redis is
down.

### Securing Redis

Treat Redis like your database. Whoever can write to it cannot log in as anyone, but can disturb
logins on your network (refuse them, or make a cracked name ask for a Mojang login).

- **Set a password.** Better: give NavAuth its own ACL user limited to its keys. With the default
  `keyPrefix`:

  ```
  ACL SETUSER navauth on >a-long-random-password ~navauth:* &navauth:* +@read +@write +@pubsub +@connection +select -@dangerous
  ```

  Then set `username: navauth` and the password in `redis.yml`.
- **Never expose Redis to the internet.** Bind it to a private address (`bind` in `redis.conf`)
  and allow only your proxies in the firewall.
- **Use TLS (`rediss://`) when Redis runs on another machine** than the proxies, unless the
  connection runs over a private network you trust.
- Use a `keyPrefix` (or a `database`) of its own for each network that shares one Redis.

## Commands

| Command | Permission | What it does |
| --- | --- | --- |
| `/navauth cache clear` | `navauth.admin.cache` | forgets every cached premium answer and account, on every proxy with Redis |
| `/navauth cache clear <name>` | `navauth.admin.cache` | forgets the premium answer of one name and the account that has this name now |
| `/navauth cache stats` | `navauth.admin.cache` | entries, hits and misses of each cache, and the Redis state of this proxy |

Without Redis, `clear` works on the proxy where you run it only.

## Upgrading

Nothing has to be done. Redis stays off, and the premium answers cache behaves as before (same
`profileCacheTTL`; a size limit of 100 000 answers is new). The accounts cache is on: a single
proxy sees no difference. **Several proxies without Redis:** `/lookup` and the start of a join may
see an account change made on another proxy up to `ttlWithoutRedis` (5 s) late; passwords, 2FA and
every other decision are unaffected. Set `enabled: false` in `database-cache.yml` if you do not
want that, or better, connect Redis.
