/*
 * Copyright (c) 2026 LabKey Corporation
 *
 * Licensed under the Apache License, Version 2.0: http://www.apache.org/licenses/LICENSE-2.0
 */
-- GH Issue 1284: null keeps the default plate metadata field order
ALTER TABLE assay.PlateSetProperty ADD COLUMN SortOrder INT;
