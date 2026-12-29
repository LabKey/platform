-- Crypt was the original primary key, so databases created before the 18.10 bootstrap consolidation have it NOT NULL; make every database match
DELETE FROM core.APIKeys WHERE Crypt IS NULL;
ALTER TABLE core.APIKeys ALTER COLUMN Crypt SET NOT NULL;
