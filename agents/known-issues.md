# Known issues

Bugs and inconsistencies that exist in the code today, so an agent is not surprised by them and
can fix them deliberately. Security weaknesses are never listed here ([security.md](security.md)).
When you fix one, delete its row in the same change (and add a `CHANGELOG.md` entry and tests).

## Commands

| Where | Issue |
| --- | --- |
| `velocity/command/admin/ReloadConfigAdminCommand.kt` | a failed reload sends the error and then the success message (`catch` without `return`) |
| `/verify2fa`, `/generate2faqr` | do not check the inverted `navauth.user.twofactorsetup` permission; only `/setup2fa` does |
| `/lookup profile`, `/migrateuser` | take `@Context sender: Player`, so the console cannot run them |
| `/migration start` (`MigrationRootCommand`) | not `@Async`: the whole migration blocks the console thread; its permission `navauth.root` is a literal, not in `Permissions.kt` |
| `/migrateuser` → `UserService.migrateData` | posts no `UserUsernameMigrationEvent` (`migrateUsername` does); `adminCmdCantMigrateToExistingPremiumAccount` gets the old name in `%USERNAME%` |

## API and events

| Where | Issue |
| --- | --- |
| `navauth-api/src/main/java/.../AuthSessionType.kt` | a Kotlin file in the Java API: the published artifact depends on the Kotlin standard library |
| `docs/docs/developers/api.md` | example `register(NavAuthListeners())` is not valid Java and shows an old version |
| `navauth-api-examples` | a comment says `setInitialServer(null)` disconnects the player; it does not |

## Configs and messages

| Where | Issue |
| --- | --- |
| `migration.yml` | read only at startup; a change needs a proxy restart |
| `passwordsConfig.hashingAlgorithm` | values other than `BCRYPT`/`ARGON2` are accepted at startup; every new password then fails (`unexpectedErrorOccurred`, a console error names the setting) |

## Migrators

| Where | Issue |
| --- | --- |
| LibreLogin `LOGIT-SHA-256` | LibreLogin (checked against 0.24.0's source) stores one SHA-256 of password + salt as hex; NavAuth converts it to its PBKDF2 `SHA256` hash, so imported LOGIT passwords never verify. `LOGIT-SHA-512` does not exist in LibreLogin |
| LibreLogin `SHA-*` and `LOGIT-*` with a NULL `salt` | LibreLogin verifies them as an unsalted digest (rows its Authy import wrote); NavAuth skips the password as "password without a salt" |
| LibreLogin Argon2 | conversion assumes parallelism 1, which matches LibreLogin 0.24.0 (it sets none; BouncyCastle's default is 1), but no test uses a real LibreLogin Argon2 row; only BCrypt is tested end to end |
| LibreLogin | a database error on one row rolls back its whole chunk |
| `NavAuthDatabaseMigrator` (`NAVAUTH`) | overwrites target rows with the same uuid; one damaged row (password without algorithm, 2FA secret under 16 characters) stops the run |
| both migrators | never close their source connection pool |

## Build and docs

| Where | Issue |
| --- | --- |
| `docs/docs/public/lookup/profile.webp` | still shows the removed "Last IP" line (a note above it on `user-lookup.md` says so); replace the screenshot |

## Related

[README.md](README.md) · [security.md](security.md) · [../TESTING.md](../TESTING.md)
