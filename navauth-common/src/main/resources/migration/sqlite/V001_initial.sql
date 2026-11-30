-- NavAuth initial schema (SQLite): exactly the statements NavAuth 0.3.0 (OrmLite 6.1) ran on an
-- empty database for navauth_users and navauth_credentials, so these tables are the same on fresh
-- installs and on installs upgraded from 0.3.0, and every later migration sees one schema. Schema
-- changes go into a new version, never into this script.
-- `uuid` has no NOT NULL: SQLite does not imply it for a text primary key, and 0.3.0 did not add it.
-- 0.3.0's player session log (navauth_users_sessions) is not created: NavAuth no longer uses it,
-- and installs upgraded from 0.3.0 keep theirs untouched.

CREATE TABLE IF NOT EXISTS `navauth_users` (`uuid` VARCHAR , `mojang_uuid` VARCHAR , `username` VARCHAR NOT NULL , `username_lowercase` VARCHAR NOT NULL , `credentials_required` BOOLEAN NOT NULL , PRIMARY KEY (`uuid`) );
CREATE INDEX IF NOT EXISTS `navauth_users_mojang_uuid_idx` ON `navauth_users` ( `mojang_uuid` );
CREATE INDEX IF NOT EXISTS `navauth_users_username_lowercase_idx` ON `navauth_users` ( `username_lowercase` );
CREATE INDEX IF NOT EXISTS `navauth_users_username_idx` ON `navauth_users` ( `username` );
CREATE TABLE IF NOT EXISTS `navauth_credentials` (`uuid` VARCHAR , `passwordHash` VARCHAR , `algo` VARCHAR , `twoFactorSecret` VARCHAR , PRIMARY KEY (`uuid`) );
