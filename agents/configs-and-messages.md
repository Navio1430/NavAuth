# Configs and messages

NavAuth reads four YAML files that admins edit, all in the plugin data folder (`plugins/navauth/`):
`config.yml` (every setting, in sections), `messages.yml`, `commands.yml` and `migration.yml`.
Before anything loads them, versioned config migrations bring older files to the current layout
(0.4.0 and older called `config.yml` `general.yml`). Each file is an okaeri-configs class loaded
once at startup by `YamlConfigModule` and bound in Guice as a single shared instance; each section
of `config.yml` is a config class of its own, bound by its class too. Only `messages.yml` can be
reloaded at runtime. Kick (disconnect) texts are `TextComponent` MiniMessage strings,
chat/title/action bar/sound notices are multification `Notice`s. The standard jar also reads
`libraries.properties`, a plain properties file outside this system ([standard-and-fat-jar.md](standard-and-fat-jar.md)).

Paths: `common/…` = `navauth-common/src/main/kotlin/pl/spcode/navauth/common/…`, `velocity/…` =
`navauth-velocity/src/main/kotlin/pl/spcode/navauth/velocity/…`.

## Where it lives

| Path | What |
| --- | --- |
| `common/module/ConfigModules.kt` | the file names; `create(dataDirectory)` runs `ConfigMigrator`, then returns one `YamlConfigModule` per file |
| `common/module/YamlConfigModule.kt` | Guice module: loads one file into one config class, fills empty sections with defaults, binds the instance (and, for `config.yml`, every section) |
| `common/config/migration/` | config migrations: `ConfigMigrator` (runs them, renames `general.yml`), `ConfigMigration` (one step), `ConfigMigrations.ALL` (the list), `ConfigMigrationContext` (what a step works with), `ConfigYaml` (YAML node trees), `ConfigFileStore` (atomic writes, moves), `ConfigFileLinks` (links and mount points), `RenameGeneralConfigMigration` (version 1) |
| `common/config/GeneralConfig.kt` | `config.yml`: `configVersion`, servers, login/registration times and attempts, `maxPreAuthHold`, `descriptiveInvalidSession*`, and the sections below |
| `common/infra/database/DatabaseConfig.kt` | section `databaseConfig` (also `sourceDatabaseConfig` of `migration.yml`) |
| `common/config/PasswordsConfig.kt`, `EncryptionQueueConfig.kt` | sections `passwordsConfig` (password rules, `hashingAlgorithm`, `rehashOnLogin`, nested `Argon2Config` `argon2`) and `encryptionQueueConfig` (top level, as in 0.4.0) |
| `common/config/TwoFactorAuthConfig.kt`, `UsernamesConfig.kt`, `MojangAPIConfig.kt` | sections `twoFactorAuthConfig`, `usernamesConfig`, `mojangAPIConfig` (premium name lookups) |
| `common/config/RedisConfig.kt`, `DatabaseCacheConfig.kt` | sections `redisConfig` (off by default), `databaseCacheConfig` ([caching-and-redis.md](caching-and-redis.md)) |
| `common/config/OfflineEncryptionConfig.kt` | section `offlineEncryptionConfig`: `enabled` ([offline-encryption.md](offline-encryption.md)) |
| `common/config/MessagesConfig.kt` | `messages.yml`: top-level `TextComponent` kick texts, `multification:` section (`NoticesConfig`) of `Notice`s |
| `common/config/CommandsConfig.kt`, `common/command/configurer/CommandConfig.kt` | `commands.yml`: per command `name`, `enabled`, `aliases` ([commands-and-permissions.md](commands-and-permissions.md)) |
| `common/config/MigrationConfig.kt` | `migration.yml`: `chunkSize`, `sourceDatabaseConfig`, `originPluginType` ([migrators.md](migrators.md)) |
| `common/config/serdes/` | `TextComponentSerdesPack` + `TextComponentSerializer`: a `TextComponent` is stored as its raw string |
| `common/component/TextComponent.kt` | MiniMessage text with `%KEY%` placeholders |
| `common/extension/StringExtensions.kt` | `applyPlaceholders`, the placeholder engine of `TextComponent` |
| `velocity/multification/VelocityMultification.kt` | sends `Notice`s to players and the console |
| `velocity/multification/VelocityViewerProvider.kt` | console/player lookup for multification |
| `common/component/MultificationProvider.kt`, `common/component/AudienceProvider.kt` | adapt a LiteCommands `Invocation` to a notice broadcast / Adventure audience for the handlers in `common/command/handler/` |
| `velocity/command/admin/ReloadConfigAdminCommand.kt` | `/navauth reload` |
| `navauth-common/src/test/kotlin/unit/config/ConfigUpgradeTests.kt`, `ConfigMigrationTests.kt` | start the config loading as the plugin does on files of older releases, and every migration edge case (TESTING.md section C) |
| `navauth-common/src/test/resources/config/legacy/` | `general.yml` as written by the config classes of 0.3.0, 0.4.0 (fresh and upgraded) and of 0.5.0 development builds that had the new keys in it, non-default values in every section |

## How loading works

`NavAuthVelocity.onProxyInitializeEvent` (in the standard jar forwarded by `NavAuthLoader` once the
libraries are loaded, [standard-and-fat-jar.md](standard-and-fat-jar.md)) calls `ConfigModules.create(dataDirectory)`, which first
runs the config migrations ([below](#config-versions-and-migrations)) and then returns one
`YamlConfigModule` per file; they are installed right after `PluginDirectoryModule`, before every
other module. The module does all the work in `configure()`:

```kotlin
ConfigManager.create(configClass.java) {
  it.configure { opt ->
    opt.configurer(YamlSnakeYamlConfigurer(), SerdesCommons(),
      MultificationSerdesPack(noticeRegistry), TextComponentSerdesPack())
    opt.bindFile(configFile)
  }
  it.saveDefaults()
  it.load(configFile.readBytes())
  fillEmptySections(it)
  it.save()
}
```

- `saveDefaults()` writes the class defaults only when the file does not exist yet.
- `load(bytes)` + `save()` is okaeri's `load(true)`: it reads the file and saves it back. A key
  missing from the admin's file gets its default written in, comments come from the
  `@Comment`/`@Header` annotations (the admin's own comments are dropped), values present are kept.
  Keys the class does not declare stay in the file untouched and are never read, at the top level
  and inside sections (old installs still carry `sessionsConfig` and
  `databaseConfig.connectionTimeoutMs`). `@Header` is written only for the root class of a file, so
  a section class never has one; its explanation is the `@Comment` of its field in `GeneralConfig`.
- A section left empty (`twoFactorAuthConfig:` with nothing below) is read as null;
  `fillEmptySections` puts a default instance in, so `save()` writes its defaults and the binding
  below finds it (without it, Guice would create an unbound default instance just in time and the
  file would keep showing nothing).
- `SerdesCommons` handles `Duration` (written `30s`, `5m`) and the other common types; enums are
  stored by name; `MultificationSerdesPack` parses `Notice`s; `TextComponentSerdesPack` maps
  `TextComponent` to and from a plain string.
- A file that does not parse throws while the child injector is created; the startup `catch` in
  `NavAuthVelocity` shuts the proxy down.
- The loaded object is bound with `toInstance`, so every class injects the same instance.
  Every file binds its root class (`GeneralConfig`, `MessagesConfig`, `CommandsConfig`,
  `MigrationConfig`). `config.yml` is loaded with `autoBindSubconfigs = true`:
  `bindSubconfigsRecursively` walks `declaredFields` and binds every section by its declared field
  type (`DatabaseConfig`, `PasswordsConfig`, `Argon2Config`, `EncryptionQueueConfig`,
  `TwoFactorAuthConfig`, `UsernamesConfig`, `MojangAPIConfig`, `RedisConfig`,
  `DatabaseCacheConfig`, `OfflineEncryptionConfig`), so a service injects only the section it needs.
  The test `TestsConfigModule` binds the same classes with defaults.

### Config versions and migrations

`config.yml` holds `configVersion`, the version of the layout. Before version 1 the settings file
was `general.yml`: every release up to 0.4.0 wrote `configVersion: 0` (0.3.0) or nothing (0.4.0)
there, both version 0. Version 1 is the rename to `config.yml`; the keys kept their names and
nesting. A fresh install gets `GeneralConfig.configVersion`'s default,
`ConfigMigrations.LATEST_VERSION`.

`ConfigMigrator.migrate()` runs in `ConfigModules.create` before any file is loaded. Files are
read as SnakeYAML node trees (`compose`, no objects constructed; an empty document, `---` or `~` is
an empty mapping, as okaeri reads it; not a mapping, or not valid YAML: `ConfigMigrationException`
naming the file and line). `configVersion` is taken as written (missing or empty: 0), never from a
class default; not a whole number of 0 or more: `ConfigMigrationException`.

1. Neither `config.yml` nor `general.yml`: a fresh install, nothing to do (okaeri creates
   `config.yml` in the current layout).
2. `config.yml` exists: its version higher than the latest step (a file of a newer release):
   nothing is migrated (not even a `general.yml` next to it is touched), a warning. Otherwise, if
   `general.yml` exists too: when `config.yml` holds every setting of `general.yml`
   (`ConfigYaml.includes`, `configVersion` ignored, extra keys allowed: a crash after the write, or
   a backup put back unchanged), `general.yml` is moved aside (refused when it is shared, see 4);
   otherwise the startup stops and nothing changes: NavAuth never picks between two sets of
   settings (a downgrade to 0.4.0 that wrote or changed `general.yml`). The pending steps then run
   on `config.yml`.
3. Only `general.yml`: it is version 0 whatever `configVersion` it holds (the value is still
   checked to be a whole number), and the steps run on its tree.
4. Before `general.yml` is renamed, one that is a symbolic link, a hard link (POSIX link count
   above 1) or a mount point (listed in `/proc/self/mountinfo`, as a single-file Docker volume is)
   stops the startup (`ConfigFileLinks.sharedReason`): other proxies sharing it, or a recreated
   container, would not see `config.yml` and start on defaults (an empty H2 database). The admin
   shares or mounts `config.yml` instead; a `config.yml` is never refused (its steps write in
   place through links and mounts).
5. Every step of `ConfigMigrations.ALL` above the version runs in order on the one in-memory tree.
   After each step `config.yml` is written with `configVersion: N` (last key when it was missing, where `GeneralConfig` declares it).
   When the step read `general.yml`, that write comes first, with the permissions of `general.yml`,
   and `general.yml` is then moved to `general.yml.bak-before-v1` (last; a backup with the same
   bytes is reused and `general.yml` deleted; a different file of that name is never replaced:
   `-2`, `-3`, …). When the step read `config.yml` (holding a key), it is first copied to
   `config.yml.bak-before-v<N>` the same way. So a restart after a crash runs the unfinished step
   again or, after the write, finds both files with the same settings (2).

Every write goes through `ConfigFileStore` (`AtomicConfigFileStore`: `<name>.tmp` next to the
target, `force`, then an atomic move over the target), so a reader or a restart finds the old file
or the new one, never a part. Two exceptions write into the target in place (truncate, write,
`force`; not atomic, which is why the backup comes first): a target that is a link (a move would
replace the link with a plain file), and a move that fails with a `FileSystemException` other than
`AtomicMoveNotSupportedException` (a rename onto a mount point fails with `EBUSY`; a file another
program holds open). The `.tmp` file is deleted in every case (it may hold the database password).
`ConfigFileStore.move` (a plain rename that fails when the target exists) and `delete` are the
other two operations, so tests can stop a migration at any of them. A `ConfigMigrationException`
(or any other error) stops the startup: the proxy shuts down, as for any config error. Its message
names the file and never quotes a line, and it has no cause: SnakeYAML's exceptions show the line,
which may hold a password, and the startup logs the whole exception chain.

**Version 1, `RenameGeneralConfigMigration`:** changes nothing in the tree; the migrator writes it
to `config.yml` and moves `general.yml` aside (above). Values stay YAML nodes, so scalars keep
their exact text, quotes and type, and unknown keys (top level and inside sections) are kept. Keys
added in 0.5.0 (`maxPreAuthHold`, `passwordsConfig.rehashOnLogin`,
`twoFactorAuthConfig.accountName`, the cache and cooldown keys of `mojangAPIConfig`, the sections
`redisConfig`, `databaseCacheConfig`, `offlineEncryptionConfig`) get their defaults from okaeri's
`load(true)`. A downgrade only has to rename the backup back; an older NavAuth ignores
`config.yml` and unknown keys.

**Adding to the layout:**

- A new key or section in an existing file: a field with a default that keeps the previous
  behaviour. No step. A new section is a config class (no `@Header`), a field with a `@Comment` in
  `GeneralConfig`, a binding in the test `TestsConfigModule`, a row in
  `docs/docs/configuration/config-files.md`.
- Moving, renaming or retyping existing keys: a new `ConfigMigration` with the next version,
  appended to `ConfigMigrations.ALL` (the migrator refuses gaps). Use the context: `value`,
  `remove`, `read`, `write` (back up a file the step rewrites in place, and make the step
  idempotent: it may run again on its own half-done result). Check every file before the first
  write and throw `ConfigMigrationException` when the admin has to choose. A step that creates
  files next to `config.yml` must refuse a shared `config.yml` first, as the rename does for
  `general.yml`. Add a fixture of the previous layout and tests to
  `ConfigMigrationTests`/`ConfigUpgradeTests`, a TESTING.md row and an *Upgrade notes* entry (with
  how to downgrade).
- A released step is frozen: it names files and keys as they were at its version, never through
  today's constants or classes, because a later step may move them again.

## Messages

### TextComponent: kick texts

`TextComponent(plainText)` keeps the raw MiniMessage string. `toComponent()` parses it as is;
`withPlaceholders().placeholder("USERNAME", value).toComponent()` first runs
`applyPlaceholders` (every `%KEY%` becomes `%s`, then `String.format`), then parses MiniMessage.
Line breaks are `<br>`. It is used wherever one `Component` is needed: disconnect reasons
(`LoginListeners`, `VelocityLoginAuthSession`, `VelocityRegisterAuthSession`,
`MigrateUserDataAdminCommand`), `multification.invalidUsageLine` (one line per usage scheme, sent by
`InvalidUsageHandler`) and the AjQueue integration's `queueAddFailMessage`. Most PreLogin denials
append `supportFooter` (`LoginListeners.withSupportFooter`); the login/register timeout and
too-many-attempts kicks do not.

### Notices: multification

`MessagesConfig.multification` (`NoticesConfig`) holds every chat notice. In YAML a `Notice` is a
string (chat) or a section (`chat`, `actionbar`, `title`, `subtitle`, `sound`, `bossbar`, …); the
user docs are `docs/docs/configuration/multification.md`. `VelocityMultification` extends
`Multification<CommandSource, MessagesConfig>`; its translation provider returns the bound
`MessagesConfig`, its serializer is MiniMessage. Sending:

```kotlin
multification.send(sender) { it.multification.wrongCredentialsError }
multification.create(sender) { it.multification.adminCmdPasswordSetSuccess }
  .placeholder("%USERNAME%", user.username.value).send()
multification.create().player(player.uniqueId).notice(messagesConfig.multification.loginSuccess).send()
```

`create(sender, …)` goes to the console when the sender is not a `Player`. Multification placeholder
keys include the percent signs (`"%USERNAME%"`); `TextComponent` keys do not (`"USERNAME"`).
`adminCopyPasswordText` is a plain `String`: `/forcecracked` fills `%PASSWORD%` with
`applyPlaceholders` and passes the result as `%PASSWORD_TEXT%`, relying on multification replacing
placeholders before MiniMessage parsing so the click tag works.

### Texts that are not configurable

Hardcoded English: the `/lookup profile` output, `UserResolveExceptionHandler` errors, `/migration
start` replies, the `/navauth cache stats` output, the startup texts and `pending-database-changes.yml` of the
database approval, and a few fail-closed kicks in `LoginListeners` and
`ConnectionListeners` (`NavAuth: internal error`, `NavAuth: initial limbo server not found.`,
`NavAuth: Auth session expired…`). Moving one into `messages.yml` means a new key whose default is
today's text.

## Reload

`/navauth reload` calls `YamlConfigModule.reload` on the shared `MessagesConfig` instance (reads
the file's bytes, does not save it). Code that reads `messagesConfig.<key>` at send time gets the new text. What does not change
without a restart:

- Every file but `messages.yml` is never reloaded. Values are also copied at
  construction: `UsernameValidator` compiles `usernamePattern` once, `CommandsListeners` computes its
  whitelist once, LiteCommands applies names and aliases at registration, login/register sessions
  read their durations when they start, and `/migration start` uses the `MigrationConfig`
  loaded at startup.
- A notice captured when a session starts keeps its old text for that session
  (`VelocityLoginAuthSession` picks the login instruction in `start()`).

## Notable keys

| Key | Behaviour |
| --- | --- |
| `initialServers` (`[paper]`) | Least-connected of the names registered in Velocity; unknown names are skipped silently. None found: NavAuth does not set a server for an auto-logged-in player (Velocity decides) and a player who just logged in or registered stays on the limbo (warning logged). Plugins can override it ([api-and-events.md](api-and-events.md)). |
| `limboServers` (`[limbo]`) | None found: the unauthenticated player is disconnected. Found but not reachable (Velocity tries the next server of its list): disconnected with `limboUnreachableError`, unless that next server is a limbo too. |
| `maxLoginAttempts` (3) | Per login session; then the `loginTooManyAttemptsError` kick. |
| `maxLoginDuration` (20s), `maxRegistrationDuration` (30s) | Kick with `loginTimeExceededError` / `registerTimeExceededError`. |
| `intervalBetweenLoginMultification`, `intervalBetweenRegisterMultification` (3s) | Repeat interval of the instruction notice; the first one is sent after 1 s. |
| `premiumAuthMultificationDelay` (1s) | Delay before `premiumAuthSuccess`. |
| `maxPreAuthHold` (60s) | Only used when another plugin holds a session through the API: a player still held after this time is kicked with `preAuthHoldTimeoutError` (there is no option to let them continue). A plugin's check that fails kicks with `preAuthHoldFailedError`. `cantUseThisCommandNowError` answers `/login`, `/2fa`, `/register` while held ([login-flow.md](login-flow.md#pre-auth-hold)). |
| `usernamesConfig.usernamePattern` | Invalid regex: warning and fallback `^[a-zA-Z0-9_]{3,16}$`. It also decides whether a command argument is a username or a UUID ([commands-and-permissions.md](commands-and-permissions.md)). |
| `passwordsConfig` | Rules for passwords a player or admin chooses (`PasswordValidator` in `/register`, `/changepassword`, `/forcesetpassword`, `/forcecracked <name> <password>`; whitespace is always rejected; with `BCRYPT` at most 72 bytes). `hashingAlgorithm` affects new hashes only ([accounts.md](accounts.md)). The `registerPasswordInvalidError` text is not generated from these rules: its default describes the default rules (5 characters, a lowercase letter, a digit, no spaces), so an admin who changes the rules changes the text too. |
| `offlineEncryptionConfig.enabled` (`false`) | Read at startup only. The two join notices `connectionEncryptedInfo` / `connectionNotEncryptedInfo` and `offlineEncryptionFailedKickMessage` are used only while it is `true`, so they have real default texts without changing existing installs; a blank notice is not sent ([offline-encryption.md](offline-encryption.md)). |
| `twoFactorAuthConfig.issuer`, `accountName` | Written into the 2FA QR code; each cut to 64 characters (a longer issuer logs a warning at startup). `accountName` takes `%USERNAME%`. |
| `descriptiveInvalidSession*` | [login-flow.md](login-flow.md). |
| `databaseConfig`, `encryptionQueueConfig`, `mojangAPIConfig` | [persistence.md](persistence.md), [accounts.md](accounts.md), [mojang-profiles.md](mojang-profiles.md). |
| `redisConfig`, `databaseCacheConfig`; `mojangAPIConfig.profileNotFoundCacheTTL` (`null`: as `profileCacheTTL`), `profileCacheMaxSize` | [caching-and-redis.md](caching-and-redis.md), [mojang-profiles.md](mojang-profiles.md#profile-cache). `redisConfig.password` is never logged. `profileNotFoundCacheTTL` is a nullable `Duration`: okaeri writes `null`. |
| `messages.yml` `usernameUnavailableKickMessage`, `mojangAccountAlreadyLinkedError`, `adminCmdMojangAccountAlreadyLinkedError`, `twoFactorDisablePasswordRequiredError` | Keys with English defaults, written into an existing `messages.yml` on the next start ([login-flow.md](login-flow.md), [accounts.md](accounts.md)). |
| `messages.yml` `missingPermissionError` | Gets `%PERM%` (the missing node); the default text does not show it. |
| `commands.yml` `commands` | Map keyed by the command's code name; a missing entry leaves the command as coded ([commands-and-permissions.md](commands-and-permissions.md)). |
| `migration.yml` `sourceDatabaseConfig` | A second `DatabaseConfig`, not bound in Guice ([migrators.md](migrators.md)). |

## Rules

- **A new key gets a default that keeps the previous behaviour on existing installs**: `load(true)`
  writes that default into every admin's file on the next start.
- **Renaming, moving or removing a key, or changing its type, needs a config migration step**
  ([above](#config-versions-and-migrations)). Never silently reset an admin's value: after a plain
  rename, `load(true)` writes the new key with its default and leaves the admin's value under the
  old key, which nothing reads.
- **A migration never loses, overwrites or guesses:** values move as YAML nodes, every write is
  atomic where the file system allows it (in place only after the backup), `config.yml` is
  complete before `general.yml` is moved aside, two files with different settings stop the startup
  instead of one being silently preferred, a shared or mounted `general.yml` is never renamed, and
  a backup is never overwritten.
- **Changing a default changes only new installs**; existing files keep their value. Say so in the
  changelog *Config* section when it matters.
- **Kick messages are `TextComponent`, chat notices are multification `Notice`s** under
  `multification:`. A disconnect reason needs one `Component`; a notice can carry chat, title,
  sound and more.
- Every config property is a `var`: okaeri sets fields by reflection, and a `val` keeps its default
  (the admin's value and reloads are ignored).
- **A config class holds only what admins set:** no `companion object`, constants or limits in an
  `OkaeriConfig` class. A limit or fixed value lives next to the code that uses it (for example
  `QRCodeGenerator.MAX_ISSUER_LENGTH`); the key's comment states it for admins.
- A config upgrade case gets a test in `ConfigUpgradeTests` and a row in
  [../TESTING.md](../TESTING.md) section C. User-facing keys are documented in `docs/docs/` in the
  same change.

## Traps

- `applyPlaceholders` (`TextComponent` placeholders, `adminCopyPasswordText`) replaces only the
  `%KEY%` names it is given; a literal `%` and any other `%NAME%` stay as written. Keys are passed
  without the `%` signs (`placeholder("USERNAME", …)`), unlike multification notices, whose
  `.placeholder("%USERNAME%", …)` takes them with the signs.
- Placeholder values are inserted before MiniMessage parsing, in `TextComponent` and in notices: a
  value containing tags is parsed as MiniMessage. Pass only values that cannot hold tags (validated
  usernames, UUIDs) or escape them.
- `autoBindSubconfigs` binds by declared type: a nested `OkaeriConfig` whose type another file
  already binds (or two fields of one type) makes Guice fail at startup. `DatabaseConfig` is bound
  by `config.yml`; `MigrationConfig.sourceDatabaseConfig` works only because `migration.yml` is
  not auto-bound. Fields inherited from a superclass are not bound (`declaredFields` only).
- The AjQueue integration has a `config.yml` of its own, in its own plugin folder; it has nothing
  to do with NavAuth's.
- okaeri's `load(File)` (and so `load(true)` and `load()`) opens a `FileInputStream` it never
  closes. On Windows an open file cannot be replaced or deleted, so `YamlConfigModule` reads the
  bytes itself, and `/navauth reload` uses `YamlConfigModule.reload`; never call okaeri's `load()`
  on a bound config.
- YAML 1.1 reads unquoted `012345` as an octal number and `yes` as `true`; okaeri then turns that
  value into the field's type (`"5349"`). This was so in 0.4.0 as well; the migration keeps the
  text as written and changes nothing about it.
- A failed `/navauth reload` sends `adminCmdConfigReloadError` with `%CAUSE%` (the innermost cause
  on one line), logs the stack trace and keeps the previous messages; no success line follows.
- `VelocityMultification` is bound without a scope (a new instance per injection); this is harmless
  because all instances read the one `MessagesConfig`. Never copy a `Notice` or text into a field at
  construction if it must follow a reload.

## Related

[architecture.md](architecture.md) (Guice module order) ·
[commands-and-permissions.md](commands-and-permissions.md) · [login-flow.md](login-flow.md) ·
[accounts.md](accounts.md) · [persistence.md](persistence.md) ·
[mojang-profiles.md](mojang-profiles.md) · [migrators.md](migrators.md) ·
[api-and-events.md](api-and-events.md) · [docs-site.md](docs-site.md) · [README.md](README.md) ·
[../TESTING.md](../TESTING.md)
