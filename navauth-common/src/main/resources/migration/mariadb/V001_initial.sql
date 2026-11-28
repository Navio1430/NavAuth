-- NavAuth initial schema (MySQL and MariaDB): exactly the statements NavAuth 0.3.0 (OrmLite 6.1) ran
-- on an empty database, so fresh installs and installs upgraded from 0.3.0 have the same schema and
-- every later migration sees one schema. Schema changes go into a new version, never into this
-- script. Keep it identical in migration/mysql and migration/mariadb: an install may switch
-- between the MYSQL and MARIADB driver types, and Flyway refuses a script whose checksum changed.
-- navauth_users_sessions is 0.3.0's player session log: NavAuth no longer reads or writes it.

CREATE TABLE IF NOT EXISTS `navauth_users` (`uuid` VARCHAR(48) , `mojang_uuid` VARCHAR(48) , `username` VARCHAR(255) NOT NULL , `username_lowercase` VARCHAR(255) NOT NULL , `credentials_required` TINYINT(1) NOT NULL , PRIMARY KEY (`uuid`) ) ENGINE=InnoDB;
CREATE INDEX `navauth_users_mojang_uuid_idx` ON `navauth_users` ( `mojang_uuid` );
CREATE INDEX `navauth_users_username_lowercase_idx` ON `navauth_users` ( `username_lowercase` );
CREATE INDEX `navauth_users_username_idx` ON `navauth_users` ( `username` );
CREATE TABLE IF NOT EXISTS `navauth_credentials` (`uuid` VARCHAR(48) , `passwordHash` VARCHAR(255) , `algo` VARCHAR(100) , `twoFactorSecret` VARCHAR(255) , PRIMARY KEY (`uuid`) ) ENGINE=InnoDB;
CREATE TABLE IF NOT EXISTS `navauth_users_sessions` (`uuid` VARCHAR(48) NOT NULL , `joined_at` BIGINT NOT NULL , `left_at` BIGINT NOT NULL , `ip` BIGINT ) ENGINE=InnoDB;
CREATE INDEX `navauth_users_sessions_left_at_idx` ON `navauth_users_sessions` ( `left_at` );
CREATE INDEX `navauth_users_sessions_uuid_idx` ON `navauth_users_sessions` ( `uuid` );
