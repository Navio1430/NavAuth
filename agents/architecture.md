# Architecture

NavAuth is a Velocity plugin split into a platform-independent core (`navauth-common`) and a
Velocity adapter (`navauth-velocity`) that wires everything with Guice and ships the shaded jar. A
small public API (`navauth-api`) lets other plugins read auth state and subscribe to events.

## Modules

| Module | What it is |
| --- | --- |
| `navauth-api` | Public Java API: `NavAuthAPI`, `AuthUser`, `AuthPlayer`, events. Published to GitHub Packages. See [api-and-events.md](api-and-events.md). |
| `navauth-common` | Core: domain, services, persistence (Exposed + Flyway), crypto, Mojang profile API, migrators, configs. No Velocity classes. |
| `navauth-velocity` | Velocity adapter: bootstrap, listeners, commands, auth sessions, multification, scheduler. Builds `target/navauth-velocity-<version>.jar` (standard: downloads its libraries) and `target/navauth-velocity-<version>-fat.jar` (fat: libraries inside). |
| `navauth-loader` | Plain Java bootstrap of the standard jar: downloads, verifies and relocates the libraries, then starts `NavAuthVelocity`. See [standard-and-fat-jar.md](standard-and-fat-jar.md). |
| `integration/ajqueue` | Separate plugin connecting NavAuth to AjQueue. |
| `navauth-docs-gen` | Generates `docs/docs/generated/*` from annotations (commands, events, migration origins). |
| `navauth-api-examples` | Example API consumer. |
| `buildSrc` | Shading convention `navauth-shadow`; `navauth-libraries` (standard jar, `libraries.json`). |
| `docs/` | VitePress user docs ([docs-site.md](docs-site.md)). |

## Layers in `navauth-common`

| Package | Holds | May import |
| --- | --- | --- |
| `domain/` | models, value classes (`UserUuid`, `MojangId`, `Username`), repository interfaces, auth session and handshake models | nothing from Exposed, JDBC, Velocity or HTTP |
| `application/` | services and use cases (`UserService`, `UsernameResolutionService`, `AuthHandshakeSessionService`, …) | domain |
| `infra/` | Exposed tables and repositories (`infra/persistence`), database connection and Flyway (`infra/database`), crypto and hashers, Mojang HTTP clients, event bus | anything |
| `migrate/` | migrators from other plugins and between databases | |
| `config/`, `component/` | okaeri configs, `TextComponent` | |
| `command/` | platform-independent command pieces (argument resolver, handlers, configurer interface) | |
| `module/` | Guice modules | |

Platform code (Velocity events, commands, players) lives only in `navauth-velocity`. A directory
path always equals the package name.

## Guice modules

Built in `velocity/NavAuthVelocity.kt` as a child injector of Velocity's, in this order:
`PluginDirectoryModule`, one `YamlConfigModule` per config file from `ConfigModules.create` (which
first runs the config migrations: [configs-and-messages.md](configs-and-messages.md)), `ExecutorsModule`, `EventsModule`, `VelocityMultificationsModule`,
`VelocityCommandsModule`, `SchedulerModule`, `GsonModule`, `HttpClientModule`,
`DataPersistenceModule` (which installs `RedisModule`), `ServicesModule`, `VelocityServicesModule`,
`QrMapModule`, `OfflineEncryptionModule` ([offline-encryption.md](offline-encryption.md)),
`MigrationModule`. The order matters: later modules read configs bound by earlier ones.

## Startup and shutdown

In the standard jar, `NavAuthLoader` is Velocity's plugin: its constructor makes the libraries ready,
creates `NavAuthVelocity` and forwards the two lifecycle events to it; when the libraries cannot be
loaded, it refuses every login instead ([standard-and-fat-jar.md](standard-and-fat-jar.md)). Register anything with
Velocity for `provideInstance()`, not for `NavAuthVelocity` itself.

`NavAuthVelocity.onProxyInitializeEvent`:
1. runs the config migrations, then builds the injector (configs are created or updated on disk
   here);
2. `DatabaseManager.connectAndInit()`: Hikari pool, Flyway migrations, Exposed `Database`
   ([persistence.md](persistence.md)). **Nothing may resolve a repository before this**, because
   repositories get the bound Exposed `Database`. While schema version 4 waits for the admin's
   approval of its row changes, the migration throws `DatabaseChangesNotApprovedException` and the
   proxy shuts down ([persistence.md](persistence.md)); then `SharedRedis.start()`, which connects in the background and never blocks or fails the
   startup ([caching-and-redis.md](caching-and-redis.md#redis));
3. sets the `NavAuthAPI` instance, starts bStats, registers listeners
   (`VelocityListenersRegistry`), commands (`CommandsRegistry`, LiteCommands) and the 2FA QR map
   (`registerQrMap`, with PacketEvents), then logs the password algorithm counts in the background
   (`UserCredentialsService.logPasswordAlgorithmCounts()`).

Any `Throwable` during startup shuts the proxy down: a proxy without NavAuth's listeners would let
everyone in unauthenticated. `ProxyShutdownEvent` closes the pool and unregisters commands, and
tolerates a failed startup (uninitialised injector). It closes Redis before the pool.

## Where the main flows live

| Flow | Entry point |
| --- | --- |
| Joining the proxy | `velocity/listener/velocity/LoginListeners.kt` ([login-flow.md](login-flow.md)) |
| Limbo, initial server, disconnects | `velocity/listener/velocity/ConnectionListeners.kt` |
| Chat and commands before login | `velocity/listener/velocity/ChatListeners.kt`, `CommandsListeners.kt` |
| Encrypting cracked connections, the join notice | `velocity/listener/velocity/OfflineEncryptionListeners.kt` ([offline-encryption.md](offline-encryption.md)) |
| Login, register, 2FA sessions | `velocity/infra/auth/*AuthSession.kt`, `common/infra/auth/*` |
| Account changes | `common/application/user/UserService.kt` ([accounts.md](accounts.md)) |
| Commands | `velocity/command/**` ([commands-and-permissions.md](commands-and-permissions.md)) |
| Database | `common/infra/database`, `common/infra/persistence` ([persistence.md](persistence.md)) |

## Rules

- **State kept per player or connection must not outlive it.** A map keyed by a player, `User`,
  UUID or connection is removed on disconnect, or is a cache with an expiry (Guava `CacheBuilder`
  with `expireAfterWrite`), or holds its keys weakly (`MapMaker().weakKeys()`) — best both removal
  and one of the others, because a packet or task can still run after the disconnect and put an
  entry back. A plain `ConcurrentHashMap` filled with `computeIfAbsent` and never cleared grows
  with every player who ever joined.

## Related

[login-flow.md](login-flow.md) · [persistence.md](persistence.md) ·
[build-and-release.md](build-and-release.md) · [README.md](README.md)
