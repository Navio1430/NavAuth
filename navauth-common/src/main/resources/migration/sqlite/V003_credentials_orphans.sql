-- NavAuth: backup of credentials rows that the account check (`/navauth db fix`) and the schema
-- constraints migration take out of navauth_credentials: rows without an account, and rows whose
-- password cannot be verified or that hold nothing. A row is copied here, as it was, before it is
-- removed or changed; `reason` says why, `moved_at` when (epoch milliseconds). Nothing reads this
-- table: an admin restores a row by hand if they need it.

CREATE TABLE IF NOT EXISTS `navauth_credentials_orphans` (`id` INTEGER PRIMARY KEY , `uuid` VARCHAR , `passwordHash` VARCHAR , `algo` VARCHAR , `twoFactorSecret` VARCHAR , `reason` VARCHAR NOT NULL , `moved_at` BIGINT NOT NULL );
