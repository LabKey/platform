/*
 * Copyright (c) 2026 LabKey Corporation
 *
 * Licensed under the Apache License, Version 2.0: http://www.apache.org/licenses/LICENSE-2.0
 */
-- Replace the "No Guest Account" optional feature with the "Allow guest access" authentication setting.
SELECT core.executeJavaUpgradeCode('migrateGuestAccessSetting');
