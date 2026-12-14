# Caching and Redis

NavAuth keeps two caches in the proxy's memory, so that joins need fewer requests:

- **Premium answers:** whether a name belongs to a premium (Mojang) account, as the
  [profile APIs](/configuration/premium-name-lookups) said.
- **Accounts:** accounts read from the database while players join, and by `/lookup`.

Both work without anything else. **Redis is optional.** With Redis the premium answers are kept
outside the proxy:

- **One proxy:** the answers survive a restart or a crash of the proxy, so after it the proxy does
  not have to ask the profile APIs again for every player, and joins keep working with fewer
  lookups when an API is slow, rate-limited or down.
- **Several proxies:** every proxy of your network also shares the answers, and when an account
  changes on one proxy, every other proxy forgets its copy at once. **With several proxies, use
  Redis.**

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
The accounts cache in the proxy's memory keeps no password hashes or 2FA secrets either: for
`/lookup` it keeps only whether an account has a password and 2FA.

Premium answers another proxy shared through Redis only speed up joins. They never rename an
account, and commands such as `/premium` and `/forcepremium` always ask the profile APIs (or use an
answer this proxy got itself).

## Accounts cache (`databaseCacheConfig`)

In `config.yml`:

```yml
databaseCacheConfig:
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
other proxy can change an account behind its back. If you edit the database by hand anyway,
restart every proxy that uses it afterwards: until then they may keep their old copy.

## Premium answers cache (`mojangAPIConfig`)

In `config.yml`, next to the other [premium name lookup](/configuration/premium-name-lookups) settings:

```yml
mojangAPIConfig:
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

## Redis (`redisConfig`)

In `config.yml`:

```yml
redisConfig:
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

Restart the proxy to apply a change to `redisConfig` or `databaseCacheConfig` (`/navauth reload`
does not apply it).

### Setting it up for several proxies

1. Install Redis 6 or newer where every proxy can reach it, and [secure it](#securing-redis).
2. **Update NavAuth on every proxy first.** A proxy with an older NavAuth neither reads Redis nor
   tells the others about changes.
3. Give every proxy the same `redisConfig` in `config.yml` (same `uri`, `database` and
   `keyPrefix`), with `enabled: true`.
4. Restart the proxies. The log says `Connected to Redis at …` and
   `Listening to cache invalidations of other proxies over Redis`.
5. Check with `/navauth cache stats`: Redis connected, invalidations in `yes` out `yes`, accounts
   kept `10 min`.

### When Redis is down

Players keep joining. The proxy logs one warning, asks the profile APIs and the database instead,
and keeps accounts only for `ttlWithoutRedis`, because it may miss changes made on other proxies.
NavAuth reconnects by itself and logs when Redis answers again. NavAuth also starts while Redis is
down.

If a change made on this proxy could not be announced through Redis (Redis down, or not answering
for a moment), the other proxies may keep their old copy of that account: for example, a player
switched to cracked may still be asked for a Mojang login on another proxy. As soon as Redis takes
messages again, this proxy tells every proxy to forget every cached account and premium answer.
Until then it keeps accounts only for `ttlWithoutRedis` itself.

### Securing Redis

Protect Redis as well as your database. Whoever can write to it cannot log in as anyone, rename an
account or link one to a Mojang account, but can disturb logins on your network: refuse them, make
a cracked name ask for a Mojang login, or claim that a premium name nobody has registered yet is not
premium, so that someone can register it as a cracked account (when the real owner joins later,
NavAuth handles it as a name conflict).

- **Set a password.** Better: give NavAuth its own ACL user limited to its keys. With the default
  `keyPrefix`:

  ```
  ACL SETUSER navauth on >a-long-random-password ~navauth:* &navauth:* +@read +@write +@pubsub +@connection +select -@dangerous
  ```

  Then set `username: navauth` and the password in `redisConfig`. The channel pattern
  (`&navauth:*`) is required: without it the proxy never hears about other proxies' changes, logs
  a warning (`Redis refused the subscription …`) and keeps accounts only for `ttlWithoutRedis`.
- **Never expose Redis to the internet.** Bind it to a private address (`bind` in `redis.conf`)
  and allow only your proxies in the firewall.
- **Use TLS (`rediss://`) when Redis runs on another machine** than the proxies, unless the
  connection runs over a private network you trust. The certificate must be valid for the host in
  `uri` and signed by a CA that the proxy's Java trusts. For a certificate from your own CA, add that
  CA to a copy of Java's `cacerts` file and start Velocity with
  `-Djavax.net.ssl.trustStore=<file> -Djavax.net.ssl.trustStorePassword=<password>`. Do not use a
  trust store that holds only your CA: Java then trusts no public site, and the standard jar can no
  longer download its libraries.
- Use a `keyPrefix` (or a `database`) of its own for each network that shares one Redis.
- Point `databaseConfig` at the primary database server, not at a read replica: a replica that lags
  behind can hand a proxy an account from before a change it was just told about, and that copy is
  then kept for `ttl`.

## Commands

| Command | Permission | What it does |
| --- | --- | --- |
| `/navauth cache stats` | console or RCON only | entries, hits and misses of each cache, and the Redis state of this proxy |

## Upgrading

Nothing has to be done. Redis stays off, and the premium answers cache behaves as before (same
`profileCacheTTL`; a size limit of 100 000 answers is new). The accounts cache is on: a single
proxy sees no difference. **Several proxies without Redis:** `/lookup` and the start of a join may
see an account change made on another proxy up to `ttlWithoutRedis` (5 s) late; passwords, 2FA and
every other decision are unaffected. Set `enabled: false` in `databaseCacheConfig` if you do not
want that, or better, connect Redis.
