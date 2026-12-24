-- P11 / 17: users.locale means "the language this person chose", and it is NULL until they choose
-- one. V35 added it as NOT NULL DEFAULT 'tr', which made every account look like it had picked
-- Turkish and kept the instance language (system_settings.language) from ever reaching them.
-- Nothing meaningful is stored in the column yet (the phase is unreleased and no screen could
-- tell a choice from the default), so every existing row goes back to "not chosen". The CHECK from
-- V35 (locale IN ('tr', 'en')) still holds for any value that is set; NULL passes it.
ALTER TABLE users
    ALTER COLUMN locale DROP DEFAULT,
    ALTER COLUMN locale DROP NOT NULL;

UPDATE users SET locale = NULL;
