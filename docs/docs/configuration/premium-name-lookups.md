# Premium name lookups

When a player joins, NavAuth asks a profile API whether their name belongs to a premium (Mojang)
account. The answer decides whether the player must log in with Mojang (premium) or with a password
(cracked). It is only a hint: who a premium player really is, is always proven by Mojang's session
server during the login.

The settings are in the `mojangAPIConfig` section of `config.yml`
([config files](/configuration/config-files)).

## Providers

| Provider | Asks |
| --- | --- |
| `PLAYERDB` | [PlayerDB](https://playerdb.co/) |
| `MINETOOLS` | [MineTools](https://api.minetools.eu/) |
| `MOJANG` | Mojang's own API |

`apiOrder` sets the order. NavAuth asks the first provider; when it does not know the name or
fails, it asks the next one. The first one that finds the name wins. PlayerDB cannot answer for
some names that do not exist; NavAuth then simply asks the next provider.

```yml
mojangAPIConfig:
  apiOrder:
  - PLAYERDB
  - MINETOOLS
  - MOJANG
```

New installs use `PLAYERDB, MINETOOLS, MOJANG`. An existing install keeps its own list (taken over
from `general.yml` with every other setting): add `- PLAYERDB` at the top to use it first.

Keep `MOJANG` in the list. Its "no such name" is final: when it says so, the name is treated as
cracked even if another provider failed. Without Mojang, any failing provider makes the lookup fail.

## Rate limits and failures

Profile APIs limit how many requests one server may send. When a provider answers "too many
requests" (HTTP 429), NavAuth stops asking it for a while and asks the next provider instead:

- If the answer says how long to wait (a `Retry-After` header, as PlayerDB sends), NavAuth waits
  exactly that long, at most 1 hour.
- Mojang does not say how long. NavAuth then waits `rateLimitCooldown` (60 s by default) and
  doubles it every time Mojang refuses again, up to 10 minutes. Its first answer ends the doubling.

A provider that failed in another way (no answer in `apiTimeout`, a server error, an answer NavAuth
cannot read) is asked after the other providers for `failureCooldown` (30 s by default), so one
slow provider does not slow down every join. Set it to `0s` to always ask in the `apiOrder` order.

```yml
mojangAPIConfig:
  apiTimeout: 5s
  rateLimitCooldown: 1m
  failureCooldown: 30s
```

When no provider can answer, because every one failed or is waiting for its rate limit, the player
is disconnected with `profileApiFailureKickMessage` and can try again later. NavAuth never guesses
that the name is cracked.

## Cache

`profileCacheTTL` (5 minutes by default) keeps found names so that NavAuth does not ask again on
every join; `profileNotFoundCacheTTL` does the same for names that are not premium, and
`profileCacheMaxSize` limits how many answers are kept. With [Redis](/configuration/caching-and-redis),
every proxy of your network shares the answers. When Mojang confirms a premium player during the
login, NavAuth keeps that answer as the freshest one. The providers keep their own caches too
(MineTools for up to a day, PlayerDB for days), so a name that just changed its owner may take a
while to show up. `/navauth cache clear <name>` forgets NavAuth's answer for a name.
That never lets anyone into another player's account: premium players are always checked by Mojang
during the login.
