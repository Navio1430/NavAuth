-- NavAuth: backup of credentials rows that the schema constraints migration (version 4; when rows
-- must change, only after the admin approved them) takes out of navauth_credentials: rows without
-- an account, and rows whose password cannot be verified or that hold nothing. A row is copied
-- here, as it was, before it is removed or changed; `reason` says why, `moved_at` when (epoch
-- milliseconds). Nothing reads this table: an admin restores a row by hand if they need it.
-- Keep it identical in migration/mysql and migration/mariadb (see V001).

CREATE TABLE IF NOT EXISTS `navauth_credentials_orphans` (`id` BIGINT NOT NULL AUTO_INCREMENT , `uuid` VARCHAR(48) , `passwordHash` VARCHAR(255) , `algo` VARCHAR(100) , `twoFactorSecret` VARCHAR(255) , `reason` VARCHAR(40) NOT NULL , `moved_at` BIGINT NOT NULL , PRIMARY KEY (`id`) ) ENGINE=InnoDB;
