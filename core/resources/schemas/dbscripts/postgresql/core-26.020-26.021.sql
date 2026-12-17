-- Revoking an API key clears its hash; the row stays for audit history
ALTER TABLE core.APIKeys ALTER COLUMN Crypt DROP NOT NULL;
