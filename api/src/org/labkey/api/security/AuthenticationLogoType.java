/*
 * Copyright (c) 2017-2026 LabKey Corporation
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
package org.labkey.api.security;

import org.jetbrains.annotations.NotNull;
import org.labkey.api.attachments.AttachmentParentType;
import org.labkey.api.data.CoreSchema;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.TableInfo;

public class AuthenticationLogoType implements AttachmentParentType
{
    private static final AuthenticationLogoType INSTANCE = new AuthenticationLogoType();

    public static AuthenticationLogoType get()
    {
        return INSTANCE;
    }

    private AuthenticationLogoType()
    {
    }

    @Override
    public @NotNull String getUniqueName()
    {
        return "AuthenticationLogo";
    }

    @Override
    public @NotNull SQLFragment getSelectEntityIdContainerAndDescriptionSql()
    {
        TableInfo table = CoreSchema.getInstance().getTableInfoAuthenticationConfigurations();

        return SQLFragment.unsafe("SELECT EntityId, ")
            .append(SQLFragment.unsafe("(SELECT EntityId FROM ").append(CoreSchema.getInstance().getTableInfoContainers(), "c").unsafeAppend(" WHERE Parent IS NULL) AS Container, "))
            .append(table.getSqlDialect().concatenate(SQLFragment.unsafe("'Configuration #'"), SQLFragment.unsafe("CAST(RowId AS VARCHAR)"), SQLFragment.unsafe("' ('"), SQLFragment.unsafe("description"), SQLFragment.unsafe("')'")))
            .unsafeAppend(" AS Description FROM ")
            .append(table, "acs");
    }
}
