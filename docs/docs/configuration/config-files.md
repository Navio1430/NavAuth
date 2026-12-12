# Config files

NavAuth keeps its settings in the `plugins/navauth/` folder of the proxy. `config.yml` holds every
setting, `messages.yml` every text players see.

| File | What it sets |
| --- | --- |
| `config.yml` | every setting of NavAuth, in sections ([below](#what-is-in-config-yml)) |
| `messages.yml` | every message, kick text and notice ([multification](/configuration/multification)) |
| `commands.yml` | command names, aliases, enabled or not |
| `migration.yml` | imports from other plugins and database type migration ([migration](/migration/migration)) |
| `libraries.properties` | lite jar only: where the libraries are downloaded from ([full and lite jar](/general/full-and-lite-jar#libraries-properties)) |

Each file is created with its defaults on the first start. A key missing from a file is added with
its default on the next start, and your values stay as they are; so is a section left empty. Comments
in the files are written by NavAuth: your own comments are not kept. Only `messages.yml` can be
reloaded without a restart ([/navauth reload](/general/commands.html#navauth-reload)).

Renaming a command in `commands.yml` does not change the texts that name it: the login and register
prompts in `messages.yml` still say `/login` and `/register` until you change them too.

## What is in config.yml

| Key or section | What it sets |
| --- | --- |
| `configVersion` | the version of the file's layout ([below](#configversion)) |
| `databaseConfig` | the database connection ([database](/general/database)) |
| `initialServers`, `limboServers` | where players go after logging in, and while they log in |
| `maxLoginAttempts`, `maxLoginDuration`, `maxRegistrationDuration`, `intervalBetween…`, `premiumAuthMultificationDelay` | login and registration attempts and times |
| `maxPreAuthHold` | how long other plugins may hold a player before the login ([pre-auth hold](/developers/api/pre-auth-hold)) |
| `usernamesConfig` | which names players may join with (`usernamePattern`) |
| `twoFactorAuthConfig` | what authenticator apps show for [2FA](/general/2fa) |
| `passwordsConfig` | password rules, the hashing algorithm and its Argon2 settings, rehashing on login ([passwords and hashing](/configuration/passwords)) |
| `encryptionQueueConfig` | how many passwords are hashed or checked at the same time |
| `descriptiveInvalidSession…` | the clearer message for a cracked player who joins with a premium name |
| `mojangAPIConfig` | the profile APIs that tell whether a name is premium, and how long their answers are kept ([premium name lookups](/configuration/premium-name-lookups)) |
| `redisConfig` | the optional Redis server shared by your proxies, off by default ([caching and Redis](/configuration/caching-and-redis)) |
| `databaseCacheConfig` | the accounts cache ([caching and Redis](/configuration/caching-and-redis)) |
| `offlineEncryptionConfig` | encrypted connections for cracked players, off by default ([offline encryption](/general/offline-encryption)) |

## configVersion

`configVersion` in `config.yml` is the version of the layout of NavAuth's config files. NavAuth
sets it. Do not change it: on start, NavAuth updates older files to the current layout and then
sets the new number.

## Updating from 0.4.0 or older

Before 0.5.0 the settings file was called `general.yml`. On the first start of 0.5.0 (or later),
NavAuth renames it to `config.yml`. Nothing has to be done by hand:

- `config.yml` gets every key and section of `general.yml` with your values exactly as you set
  them, also keys NavAuth does not know, plus `configVersion: 1` and the keys and sections added
  since, with defaults that keep NavAuth working as before (Redis and offline encryption off, for
  example).
- The old `general.yml` is then renamed to `general.yml.bak-before-v1`, unchanged. The log says
  `Config migration 1 done` with the name of the backup. Nothing named `general.yml` is left, so
  you cannot edit the old file by mistake. Delete the backup once you no longer want to go back.

What can happen:

- If the proxy stops in the middle of the update (a crash, a power cut), the next start finishes it.
  `config.yml` is written completely before `general.yml` is renamed; a start that finds both with
  the same settings only renames `general.yml`. Nothing is lost.
- If `config.yml` and `general.yml` both exist with different settings (for example you went back
  to an older NavAuth, which wrote a `general.yml`, and updated again), NavAuth does not choose
  between them. It stops the proxy before it changes anything and says so in the log. Keep the
  one you want:
  - to keep `config.yml`, move `general.yml` out of the plugin folder;
  - to use the settings of `general.yml`, move `config.yml` out of the plugin folder: NavAuth
    creates it again from `general.yml`.
- If a file cannot be read (for example a YAML syntax error in `general.yml` or `config.yml`),
  NavAuth stops the proxy before it changes anything and names the file and the line in the log.
  Fix the file, then start again.
- The backup is never replaced. If `general.yml.bak-before-v1` already exists with other content,
  the backup is `general.yml.bak-before-v1-2` (then `-3`, …).
- A `general.yml` with `configVersion: 1` or higher and no `config.yml` comes from a development
  build of 0.5.0 that kept the settings in several files (`database.yml`, `passwords.yml`, …).
  NavAuth stops the proxy and changes nothing. Either rename the `general.yml.bak-before-v1` that
  build left back to `general.yml` (settings you changed in the other files since are not in it),
  or merge `general.yml` and those files into `config.yml` by hand: each file becomes the section
  of the table above (`database.yml` is `databaseConfig`, `redis.yml` is `redisConfig`, …).

## Shared, linked or mounted general.yml

NavAuth does not rename a `general.yml` that is a symbolic link, a hard link, or a file mounted on
its own (for example a single-file Docker volume). Other proxies using the same file, or a new
container, would not see `config.yml` and would start with defaults: an empty H2 database instead
of yours. NavAuth stops the proxy before it changes anything and says so in the log. With every
proxy that uses the file stopped, share or mount `config.yml` instead of `general.yml`, with the
same content (in Docker, mounting the whole `plugins/navauth` folder is easiest), then start the
proxies. NavAuth then only sets `configVersion: 1` in `config.yml` and keeps its old content as
`config.yml.bak-before-v1`.

## Going back to an older NavAuth

An older NavAuth (0.4.0 or older) reads only `general.yml`. To go back:

1. Stop the proxy.
2. Rename `general.yml.bak-before-v1` back to `general.yml`. Settings you changed in `config.yml`
   since the update are not in it: change them in `general.yml` again. (You can also copy
   `config.yml` to `general.yml`: an older NavAuth ignores the keys it does not know.)
3. Put the older jar in place and start the proxy. It ignores `config.yml`.

When you update again later, NavAuth renames `general.yml` aside again if `config.yml` holds the
same settings; if you changed settings in the older NavAuth, it stops and asks you to keep one of
the two files, as described above.
