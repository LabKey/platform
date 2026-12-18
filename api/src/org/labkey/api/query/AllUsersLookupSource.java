/*
 * Copyright (c) 2026 LabKey Corporation
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.labkey.api.query;

import org.jetbrains.annotations.Nullable;
import org.labkey.api.data.TableInfo;

/**
 * A schema that builds the lookup target for {@link UserIdQueryForeignKey} with includeAllUsers. Deliberately not a
 * table name: anything createTable() serves by name is queryable through selectRows.
 */
public interface AllUsersLookupSource
{
    /** Every user; detail columns are blank for users outside the folder unless the viewer can see all user details. */
    @Nullable TableInfo getAllUsersLookupTable();
}
