-- NavAuth initial schema (H2): exactly the statements NavAuth 0.3.0 (OrmLite 6.1) ran on an empty
-- database, so fresh installs and installs upgraded from 0.3.0 have the same schema and every later
-- migration sees one schema. Schema changes go into a new version, never into this script.
-- H2 reads the backticks like unquoted names and stores them in upper case (NAVAUTH_USERS), as on
-- 0.3.0; NavAuth's H2 URLs set CASE_INSENSITIVE_IDENTIFIERS=TRUE so Exposed finds them.
-- navauth_users_sessions is 0.3.0's player session log: NavAuth no longer reads or writes it.

CREATE TABLE IF NOT EXISTS `navauth_users` (`uuid` VARCHAR(48) , `mojang_uuid` VARCHAR(48) , `username` VARCHAR(255) NOT NULL , `username_lowercase` VARCHAR(255) NOT NULL , `credentials_required` BOOLEAN NOT NULL , PRIMARY KEY (`uuid`) );
CREATE INDEX IF NOT EXISTS `navauth_users_mojang_uuid_idx` ON `navauth_users` ( `mojang_uuid` );
CREATE INDEX IF NOT EXISTS `navauth_users_username_lowercase_idx` ON `navauth_users` ( `username_lowercase` );
CREATE INDEX IF NOT EXISTS `navauth_users_username_idx` ON `navauth_users` ( `username` );
CREATE TABLE IF NOT EXISTS `navauth_credentials` (`uuid` VARCHAR(48) , `passwordHash` VARCHAR(255) , `algo` VARCHAR(100) , `twoFactorSecret` VARCHAR(255) , PRIMARY KEY (`uuid`) );
CREATE TABLE IF NOT EXISTS `navauth_users_sessions` (`uuid` VARCHAR(48) NOT NULL , `joined_at` BIGINT NOT NULL , `left_at` BIGINT NOT NULL , `ip` BIGINT );
CREATE INDEX IF NOT EXISTS `navauth_users_sessions_left_at_idx` ON `navauth_users_sessions` ( `left_at` );
CREATE INDEX IF NOT EXISTS `navauth_users_sessions_uuid_idx` ON `navauth_users_sessions` ( `uuid` );
