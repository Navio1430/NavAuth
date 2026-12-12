# Passwords and hashing

NavAuth never stores a password. It stores a hash: a one-way fingerprint that can check a
password but cannot be turned back into it. The settings are in the
`passwordsConfig` section of `config.yml` ([config files](/configuration/config-files)).

## Hashing algorithm

`hashingAlgorithm` sets the algorithm for new passwords (`/register`, `/changepassword`,
`/forcesetpassword`, `/forcecracked`):

| Value | Notes |
| --- | --- |
| `BCRYPT` | the default. Passwords of at most 72 bytes |
| `ARGON2` | Argon2id, the stronger choice. Its cost is set in `argon2` (below) |

```yml
passwordsConfig:
  hashingAlgorithm: ARGON2
  argon2:
    hashLength: 16
    memoryKb: 65536
    iterations: 3
    parallelism: 4
```

Each Argon2 check uses `memoryKb` of memory (64 MiB by default) while it runs. Raise `memoryKb` or
`iterations` only if your proxy has the CPU and memory to spare: every login pays for it.

Passwords imported from other plugins keep their own algorithm (for example SHA-256 or SHA-512)
and keep working. NavAuth can check them but never hashes new passwords with them, so
`hashingAlgorithm` must be `BCRYPT` or `ARGON2`.

## Rehash on login

A hash cannot be converted to another algorithm without the password. But players type their
password on every login, so NavAuth uses that moment: when a player logs in with the right
password and their stored hash uses another algorithm or weaker settings than configured, NavAuth
hashes the password again with the current algorithm and settings and stores the new hash.

For example, you switch `hashingAlgorithm` from `BCRYPT` to `ARGON2`. Nothing changes for players.
Each player's password is moved to Argon2 the next time they log in, and after that their logins
check the Argon2 hash.

A hash is rehashed when:

- its algorithm is not `hashingAlgorithm` (BCrypt after switching to Argon2, Argon2 after
  switching to BCrypt, any imported SHA hash)
- it is an Argon2 hash with less `memoryKb`, fewer `iterations`, a lower `parallelism` or a
  shorter `hashLength` than configured
- it is a BCrypt hash with a lower cost than NavAuth's (10), as some imported hashes have

Lowering a setting never rehashes: a hash that is stronger than the configuration is kept.

BCrypt cannot hash a password longer than 72 bytes. After a switch to `BCRYPT`, a longer password
that was set while Argon2 was configured, or imported from another plugin, keeps its old hash and
keeps working.

```yml
passwordsConfig:
  rehashOnLogin: true
```

`rehashOnLogin` is on by default, also on servers that update from an older NavAuth. Set it to
`false` to keep every hash as it is.

::: warning CPU usage
A login that triggers a rehash costs about **double the CPU** of a normal login: NavAuth first
checks the password against the old hash, then makes the new one. After you change the algorithm
or raise the Argon2 settings, the first login of every player is heavier. Each player pays it
once. Expect more CPU usage than usual in the first hours or days after such a change, while most
of your players log in.
:::

What keeps a rehash from slowing logins down:

- The player is logged in as soon as the password is checked. The rehash happens afterwards, in
  the background.
- A rehash waits in the encryption queue behind every login and password command. When the queue
  is busy (as many tasks waiting as `encryptionQueueMaxThreads` in the `encryptionQueueConfig`
  section of `config.yml`), the rehash is skipped and done at the player's next login.
- A rehash only replaces the hash the player just logged in with. If the password is changed at
  the same moment (`/changepassword`, `/forcesetpassword`), the new password is kept.
- A rehash never locks anyone out: it only runs after a login with the right password, and the
  new hash checks the same password.

Only `/login` rehashes. Commands that check the current password (`/changepassword`, `/setup2fa`)
run after the player has logged in, when the login already did it, and `/changepassword` stores a
new hash anyway. Players who log in only with a 2FA code have no password to rehash.

### How many players are left

On every start NavAuth logs how many stored passwords use each algorithm:

```
Stored passwords per hashing algorithm: BCRYPT 1520, ARGON2 312, LIBRELOGIN_SHA256 12 (hashingAlgorithm: ARGON2, rehashOnLogin: true)
```

The same numbers with SQL:

```sql
SELECT algo, COUNT(*) FROM navauth_credentials WHERE passwordHash IS NOT NULL GROUP BY algo;
```

Players who never log in again keep their old hash: rehashing needs their password.

### Rolling back

Rehashed passwords are BCrypt or Argon2 hashes, which every NavAuth release can check, so a
rollback to an older NavAuth keeps them working. Players whose imported hash was rehashed even
gain from it: older releases could not check every imported format.
