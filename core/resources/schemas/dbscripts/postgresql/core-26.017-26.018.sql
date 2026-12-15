/*
 * Copyright (c) 2026 LabKey Corporation
 *
 * Licensed under the Apache License, Version 2.0: http://www.apache.org/licenses/LICENSE-2.0
 */

-- @LongRunningScript('hashing and deduplicating all database attachments')

-- Deduplicated content can sit behind many uploads, so each pointer keeps the type its upload declared
ALTER TABLE core.AttachmentPointers ADD Type VARCHAR(500) DEFAULT 'text/plain';
UPDATE core.AttachmentPointers ap SET Type = a.Type FROM core.Attachments a WHERE a.RowId = ap.AttachmentId;
ALTER TABLE core.Attachments DROP COLUMN Type;

-- Unreferenced content would be hashed only for the cleanup task to delete it
DELETE FROM core.Attachments a WHERE NOT EXISTS (SELECT 1 FROM core.AttachmentPointers ap WHERE ap.AttachmentId = a.RowId);

-- Duplicates can't be hashed under the unique constraint; nothing else writes during the upgrade
ALTER TABLE core.Attachments DROP CONSTRAINT UQ_Attachments_Hash;
UPDATE core.Attachments SET Hash = encode(sha256(Document), 'hex') WHERE Hash IS NULL AND Document IS NOT NULL;

CREATE TEMPORARY TABLE AttachmentDuplicates AS
    SELECT RowId, KeepId FROM (SELECT RowId, MIN(RowId) OVER (PARTITION BY Hash) AS KeepId FROM core.Attachments) d
    WHERE RowId <> KeepId;

UPDATE core.AttachmentPointers ap SET AttachmentId = d.KeepId FROM AttachmentDuplicates d WHERE ap.AttachmentId = d.RowId;
DELETE FROM core.Attachments a USING AttachmentDuplicates d WHERE a.RowId = d.RowId;
DROP TABLE AttachmentDuplicates;

ALTER TABLE core.Attachments ALTER COLUMN Hash SET NOT NULL;
ALTER TABLE core.Attachments ADD CONSTRAINT UQ_Attachments_Hash UNIQUE (Hash);
