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
package org.labkey.api.reports.report;

import org.jetbrains.annotations.NotNull;
import org.labkey.api.attachments.AttachmentParentType;
import org.labkey.api.data.CoreSchema;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.TableInfo;

public class ReportType implements AttachmentParentType
{
    private static final ReportType INSTANCE = new ReportType();

    public static ReportType get()
    {
        return INSTANCE;
    }

    private ReportType()
    {
    }

    @Override
    public @NotNull String getUniqueName()
    {
        return "Report";
    }

    @Override
    public @NotNull SQLFragment getSelectEntityIdContainerAndDescriptionSql()
    {
        TableInfo table = CoreSchema.getInstance().getTableInfoReport();
        return SQLFragment.unsafe("SELECT EntityId, ContainerId AS Container, ")
            .append(table.getSqlDialect().concatenate(SQLFragment.unsafe("ReportKey"), SQLFragment.unsafe("':'"), SQLFragment.unsafe("CAST(RowId AS VARCHAR)")))
            .unsafeAppend(" AS Description FROM ")
            .append(table, "reports");
    }
}
