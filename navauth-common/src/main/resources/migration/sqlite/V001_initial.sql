-- NavAuth initial schema (SQLite): exactly the statements NavAuth 0.3.0 (OrmLite 6.1) ran on an
-- empty database, so fresh installs and installs upgraded from 0.3.0 have the same schema and every
-- later migration sees one schema. Schema changes go into a new version, never into this script.
-- `uuid` has no NOT NULL: SQLite does not imply it for a text primary key, and 0.3.0 did not add it.
-- navauth_users_sessions is 0.3.0's player session log: NavAuth no longer reads or writes it.

CREATE TABLE IF NOT EXISTS `navauth_users` (`uuid` VARCHAR , `mojang_uuid` VARCHAR , `username` VARCHAR NOT NULL , `username_lowercase` VARCHAR NOT NULL , `credentials_required` BOOLEAN NOT NULL , PRIMARY KEY (`uuid`) );
CREATE INDEX IF NOT EXISTS `navauth_users_mojang_uuid_idx` ON `navauth_users` ( `mojang_uuid` );
CREATE INDEX IF NOT EXISTS `navauth_users_username_lowercase_idx` ON `navauth_users` ( `username_lowercase` );
CREATE INDEX IF NOT EXISTS `navauth_users_username_idx` ON `navauth_users` ( `username` );
CREATE TABLE IF NOT EXISTS `navauth_credentials` (`uuid` VARCHAR , `passwordHash` VARCHAR , `algo` VARCHAR , `twoFactorSecret` VARCHAR , PRIMARY KEY (`uuid`) );
CREATE TABLE IF NOT EXISTS `navauth_users_sessions` (`uuid` VARCHAR NOT NULL , `joined_at` BIGINT NOT NULL , `left_at` BIGINT NOT NULL , `ip` BIGINT );
CREATE INDEX IF NOT EXISTS `navauth_users_sessions_left_at_idx` ON `navauth_users_sessions` ( `left_at` );
CREATE INDEX IF NOT EXISTS `navauth_users_sessions_uuid_idx` ON `navauth_users_sessions` ( `uuid` );
