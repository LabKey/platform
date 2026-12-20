/*
 * Copyright (c) 2026 LabKey Corporation
 *
 * Licensed under the Apache License, Version 2.0: http://www.apache.org/licenses/LICENSE-2.0
 */
-- Loading an issue looks up its duplicates by this column
CREATE INDEX IX_Issues_Duplicate ON issues.Issues (Duplicate);
