| Command name                  | Permission                     | Description                                                                                                                                                                                                                                                                                                                                                                                    |
| ----------------------------- | ------------------------------ | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `/login`                      | available by default           | Logs in into account using password (and 2FA code if set). Password parameter is always required (check `/2fa` command which is responsible for 2FA code only). If you want to disable this command for specific group, then set  their `navauth.user.login` permission value to **FALSE**.                                                                                                    |
| `/2fa`                        | available by default           | Logs in into account using 2FA code. Works only if user account has TOTP2FA code set as the only one required to authenticate. If you want to disable this command for specific group, then set  their `navauth.user.login` permission value to **FALSE**.                                                                                                                                     |
| `/register`                   | available by default           | Creates a new account with specified password. Applicable only for non-premium players. If you want to disable this command for specific group, then set  their `navauth.user.register` permission value to **FALSE**.                                                                                                                                                                         |
| `/changepassword`             | navauth.user.changepassword    | Changes account password to new one. Requires current password.                                                                                                                                                                                                                                                                                                                                |
| `/premium`                    | available by default           | Migrates account mode to premium account. Applicable for non-premium players only. Enables auto-login and migrates to premium. This command will remove bound **password** and will leave **2FA** secret if enabled.                                                                                                                                                                           |
| `/verify2fa`<br>(complete2fa) | available by default           | Completes 2FA setup process.                                                                                                                                                                                                                                                                                                                                                                   |
| `/generate2faqr`              | available by default           | Puts the QR map of the running 2FA setup into the player's hand again. Available only if 2FA setup session is found.                                                                                                                                                                                                                                                                           |
| `/setup2fa`<br>(enable2fa)    | available by default           | Starts 2FA setup: a QR code on a map in the hand (needs PacketEvents on the proxy).                                                                                                                                                                                                                                                                                                            |
| `/disable2fa`                 | available by default           | Disables 2FA after successful verification.                                                                                                                                                                                                                                                                                                                                                    |
| `/forcesetpassword`           | navauth.admin.forcesetpassword | Force set password for specified user. Works like register command, but doesn't require password.                                                                                                                                                                                                                                                                                              |
| `/forcecracked`               | navauth.admin.forcecracked     | Forces a premium user account into non-premium (cracked) mode. Generates or assigns a new password and updates the user’s authentication data accordingly.                                                                                                                                                                                                                                     |
| `/forcepremium`               | navauth.admin.forcepremium     | Does the same thing as `/premium` on specified user, buy forcefully used as admin                                                                                                                                                                                                                                                                                                              |
| `/migrateuser`                | navauth.admin.migrateuserdata  | Migrates user data from an existing cracked account to a new username. The command validates usernames, checks for conflicts or premium accounts, and safely transfers all stored data to the specified new account. If you want to migrate premium user, then use /forcecracked command first.                                                                                                |
| `/lookup profile`             | navauth.admin.playerlookup     | Displays information about specified user.                                                                                                                                                                                                                                                                                                                                                     |
| `/navauth reload`             | navauth.admin.reload           | Reloads the messages config (`messages.yml`).                                                                                                                                                                                                                                                                                                                                                  |
| `/navauth cache clear`        | navauth.admin.cache            | Clears the cached premium name answers and accounts, or only those of one name, on this proxy and (with Redis) on every other one. Use it after editing the database by hand.                                                                                                                                                                                                                  |
| `/navauth cache stats`        | navauth.admin.cache            | Shows the caches of this proxy: entries, hits and misses, and the Redis state.                                                                                                                                                                                                                                                                                                                 |
| `/navauth db check`           | navauth.admin.database         | Checks the accounts in the database: names or Mojang UUIDs that several accounts hold, credentials without an account, with a password that cannot be verified or with neither password nor 2FA, and cracked accounts without a password (nobody can log in to them, or a 2FA code alone logs in). Changes nothing.                                                                            |
| `/navauth db fix`             | navauth.admin.database         | Resolves what `/navauth db check` finds: the account with the lowest uuid keeps a shared name or Mojang UUID, the others move to a placeholder name (`~` and their uuid; those that shared a Mojang UUID also become cracked), and broken credentials rows move to the `navauth_credentials_orphans` table. With `--dry-run` it only lists the changes. Every change is logged in the console. |
| `/migration start`            | navauth.root                   | Starts the account data migration process based on provided migration config. Ensures only console or RCON can run it, prevents parallel executions, and reports whether the migration finished successfully or failed.                                                                                                                                                                        |
## /login

Logs in into account using password (and 2FA code if set). Password parameter is always required (check `/2fa` command which is responsible for 2FA code only). If you want to disable this command for specific group, then set  their `navauth.user.login` permission value to **FALSE**.

**PERM**: `available by default`
## /2fa

Logs in into account using 2FA code. Works only if user account has TOTP2FA code set as the only one required to authenticate. If you want to disable this command for specific group, then set  their `navauth.user.login` permission value to **FALSE**.

**PERM**: `available by default`
## /register

Creates a new account with specified password. Applicable only for non-premium players. If you want to disable this command for specific group, then set  their `navauth.user.register` permission value to **FALSE**.

**PERM**: `available by default`
## /changepassword

Changes account password to new one. Requires current password.

**PERM**: `navauth.user.changepassword`
## /premium

Migrates account mode to premium account. Applicable for non-premium players only. Enables auto-login and migrates to premium. This command will remove bound **password** and will leave **2FA** secret if enabled.

**PERM**: `available by default`
## /verify2fa
**Aliases**: `complete2fa`

Completes 2FA setup process.

**PERM**: `available by default`
## /generate2faqr

Puts the QR map of the running 2FA setup into the player's hand again. Available only if 2FA setup session is found.

**PERM**: `available by default`
## /setup2fa
**Aliases**: `enable2fa`

Starts 2FA setup: a QR code on a map in the hand (needs PacketEvents on the proxy).

**PERM**: `available by default`
## /disable2fa

Disables 2FA after successful verification.

**PERM**: `available by default`
## /forcesetpassword

Force set password for specified user. Works like register command, but doesn't require password.

**PERM**: `navauth.admin.forcesetpassword`
## /forcecracked

Forces a premium user account into non-premium (cracked) mode. Generates or assigns a new password and updates the user’s authentication data accordingly.

**PERM**: `navauth.admin.forcecracked`
## /forcepremium

Does the same thing as `/premium` on specified user, buy forcefully used as admin

**PERM**: `navauth.admin.forcepremium`
## /migrateuser

Migrates user data from an existing cracked account to a new username. The command validates usernames, checks for conflicts or premium accounts, and safely transfers all stored data to the specified new account. If you want to migrate premium user, then use /forcecracked command first.

**PERM**: `navauth.admin.migrateuserdata`
## /lookup profile

Displays information about specified user.

**PERM**: `navauth.admin.playerlookup`
## /navauth reload

Reloads the messages config (`messages.yml`).

**PERM**: `navauth.admin.reload`
## /navauth cache clear

Clears the cached premium name answers and accounts, or only those of one name, on this proxy and (with Redis) on every other one. Use it after editing the database by hand.

**PERM**: `navauth.admin.cache`
## /navauth cache stats

Shows the caches of this proxy: entries, hits and misses, and the Redis state.

**PERM**: `navauth.admin.cache`
## /navauth db check

Checks the accounts in the database: names or Mojang UUIDs that several accounts hold, credentials without an account, with a password that cannot be verified or with neither password nor 2FA, and cracked accounts without a password (nobody can log in to them, or a 2FA code alone logs in). Changes nothing.

**PERM**: `navauth.admin.database`
## /navauth db fix

Resolves what `/navauth db check` finds: the account with the lowest uuid keeps a shared name or Mojang UUID, the others move to a placeholder name (`~` and their uuid; those that shared a Mojang UUID also become cracked), and broken credentials rows move to the `navauth_credentials_orphans` table. With `--dry-run` it only lists the changes. Every change is logged in the console.

**PERM**: `navauth.admin.database`
## /migration start

Starts the account data migration process based on provided migration config. Ensures only console or RCON can run it, prevents parallel executions, and reports whether the migration finished successfully or failed.

**PERM**: `navauth.root`
