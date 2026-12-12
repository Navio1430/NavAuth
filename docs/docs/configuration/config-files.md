# Config files

NavAuth keeps its settings in the `plugins/navauth/` folder of the proxy. The big topics have a
file of their own, and `messages.yml` holds every text players see.

| File | What it sets |
| --- | --- |
| `general.yml` | servers (`initialServers`, `limboServers`), login and registration times and attempts, the pre-auth hold limit, the invalid session message, and `configVersion` |
| `database.yml` | the database connection ([database](/general/database)) |
| `passwords.yml` | password rules, the hashing algorithm and its Argon2 settings, rehashing on login ([passwords and hashing](/configuration/passwords)), and the encryption queue (`encryptionQueueConfig`): how many passwords are hashed or checked at the same time |
| `two-factor.yml` | what authenticator apps show for [2FA](/general/2fa) |
| `usernames.yml` | which names players may join with (`usernamePattern`) |
| `premium-lookups.yml` | the profile APIs that tell whether a name is premium, and how long their answers are kept ([premium name lookups](/configuration/premium-name-lookups)) |
| `database-cache.yml` | the accounts cache ([caching and Redis](/configuration/caching-and-redis)) |
| `redis.yml` | the optional Redis server shared by your proxies, off by default ([caching and Redis](/configuration/caching-and-redis)) |
| `offline-encryption.yml` | encrypted connections for cracked players, off by default ([offline encryption](/general/offline-encryption)) |
| `messages.yml` | every message, kick text and notice ([multification](/configuration/multification)) |
| `commands.yml` | command names, aliases, enabled or not |
| `migration.yml` | imports from other plugins and database type migration ([migration](/migration/migration)) |
| `libraries.properties` | lite jar only: where the libraries are downloaded from ([full and lite jar](/general/full-and-lite-jar#libraries-properties)) |

Each file is created with its defaults on the first start. A key missing from a file is added with
its default on the next start, and your values stay as they are. Comments in the files are written
by NavAuth: your own comments are not kept. Only `messages.yml` can be reloaded without a restart
([/navauth reload](/general/commands.html#navauth-reload)).

Renaming a command in `commands.yml` does not change the texts that name it: the login and register
prompts in `messages.yml` still say `/login` and `/register` until you change them too.

## configVersion

`configVersion` in `general.yml` is the version of this layout. NavAuth sets it. Do not change it:
on start, NavAuth updates older files to the current layout and then sets the new number.

## Updating from 0.4.0 or older

Before 0.5.0 all settings were sections of `general.yml`. On the first start of 0.5.0 (or later),
NavAuth moves every section into its file, with every value exactly as you set it:

| Section of the old `general.yml` | New place |
| --- | --- |
| `databaseConfig` | `database.yml` |
| `passwordsConfig` | `passwords.yml` |
| `encryptionQueueConfig` | `passwords.yml`, section `encryptionQueueConfig` |
| `twoFactorAuthConfig` | `two-factor.yml` |
| `usernamesConfig` | `usernames.yml` |
| `mojangAPIConfig` | `premium-lookups.yml` |

The keys inside a section keep their names: `databaseConfig.port` of the old file is `port` in
`database.yml`. The other keys stay in `general.yml`, which gets `configVersion: 1`.

The old `general.yml` is kept as `general.yml.bak-before-v1`, unchanged. The log says
`Config migration 1 done` with the name of the backup. Nothing has to be done by hand.

- If the proxy stops in the middle of the update (a crash, a power cut), the next start finishes it.
  Nothing is lost or written twice.
- If one of the new files already exists with other settings than its section of `general.yml`
  (you made it by hand, or an earlier start of 0.5.0 created it with defaults before you copied
  the old `general.yml` in), NavAuth does not choose between them. It stops the proxy before it
  changes anything, and the log names the files and the sections. Keep the one you want:
  - to use the settings of `general.yml`, remove or rename the new file (NavAuth creates it again
    from `general.yml`);
  - to keep the new file, remove its section from `general.yml`.

  A new file that already holds every value of its section (left by an interrupted update) is
  kept. An empty one, or one with only comments, `{}`, `---` or `~`, is filled from the section.
- If a file cannot be read (for example a YAML syntax error in `general.yml` or in a new file you
  made), NavAuth stops the proxy before it changes anything and names the file in the log. Fix
  the file or remove the new one, then start again.
- The backup is never replaced. If `general.yml.bak-before-v1` already exists with other content,
  the backup is `general.yml.bak-before-v1-2` (then `-3`, …).

## Shared, linked or mounted general.yml

NavAuth does not split a `general.yml` that is a symbolic link, a hard link, or a file mounted on
its own (for example a single-file Docker volume). Other proxies using the same file, or a new
container, would get the new `general.yml` without the new files, and start with defaults: an
empty H2 database instead of yours. NavAuth stops the proxy before it changes anything and says
so in the log. Either:

- make `general.yml` a plain file in the plugin folder (in Docker, mount the whole
  `plugins/navauth` folder instead of single files), start once, and share or mount the new files
  as well; or
- split it by hand, with every proxy that uses it stopped:
  1. Keep a copy of `general.yml`.
  2. For each section in the table above, create its file and copy the lines of the section into
     it, one indentation level less, without the section's own line. `encryptionQueueConfig` goes
     into `passwords.yml` as it is, with its own line.
  3. Remove those sections from `general.yml` and add `configVersion: 1` as its first line.
  4. Share or mount the new files the same way as `general.yml`, then start the proxies.

For example, this part of the old `general.yml`:

```yaml
databaseConfig:
  driverType: MYSQL
  port: 3307
```

becomes `database.yml`:

```yaml
driverType: MYSQL
port: 3307
```

## Going back to an older NavAuth

An older NavAuth (0.4.0 or older) reads only `general.yml`. Started on the new layout, it would add
default sections to it: an H2 database instead of your MySQL, for example. To go back:

1. Stop the proxy.
2. Copy `general.yml.bak-before-v1` over `general.yml`. Settings you changed in the new files
   since the update are not in it: change them in `general.yml` again.
3. Move `database.yml`, `passwords.yml`, `two-factor.yml`, `usernames.yml` and
   `premium-lookups.yml` out of the folder.
4. Put the older jar in place and start the proxy.

When you update again later, `general.yml` is split again the same way.

If an older NavAuth already wrote its default sections into a `general.yml` of the new layout,
NavAuth ignores them and warns about each one: remove them from `general.yml`. Your settings are
the ones in the new files.
