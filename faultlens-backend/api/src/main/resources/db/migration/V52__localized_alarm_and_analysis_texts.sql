-- Alarm messages and rule-based analyses in Turkish and English: the existing column stays Turkish,
-- the new one holds English. NULL (rows of earlier versions, AI answers) means "read the Turkish one".
-- Nullable columns without a default change only the catalog: no table rewrite, a lock for a moment.
-- The application role's table rights (V32) cover new columns. Old versions ignore them.
--
-- Rollback (manual):
--   ALTER TABLE alarms DROP COLUMN message_en;
--   ALTER TABLE analyses DROP COLUMN root_cause_en, DROP COLUMN suggestion_en;
--   DELETE FROM flyway_schema_history WHERE version = '52';
ALTER TABLE alarms ADD COLUMN message_en TEXT;
ALTER TABLE analyses ADD COLUMN root_cause_en TEXT, ADD COLUMN suggestion_en TEXT;
