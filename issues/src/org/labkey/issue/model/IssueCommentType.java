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
package org.labkey.issue.model;

import org.jetbrains.annotations.NotNull;
import org.labkey.api.attachments.AttachmentParentType;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.TableInfo;
import org.labkey.api.issues.IssuesSchema;

public class IssueCommentType implements AttachmentParentType
{
    private static final IssueCommentType INSTANCE = new IssueCommentType();

    public static IssueCommentType get()
    {
        return INSTANCE;
    }

    private IssueCommentType()
    {
    }

    @Override
    public @NotNull String getUniqueName()
    {
        return "IssueComment";
    }

    @Override
    public @NotNull SQLFragment getSelectEntityIdContainerAndDescriptionSql()
    {
        TableInfo table = IssuesSchema.getInstance().getTableInfoComments();

        // Comments have no Container column; their attachment parent uses the issue's container
        return SQLFragment.unsafe("SELECT comments.EntityId, issues.Container, ")
            .append(table.getSqlDialect().concatenate(SQLFragment.unsafe("'Issue #'"), SQLFragment.unsafe("CAST(comments.IssueId AS VARCHAR)")))
            .unsafeAppend(" AS Description FROM ")
            .append(table, "comments")
            .unsafeAppend(" INNER JOIN ")
            .append(IssuesSchema.getInstance().getTableInfoIssues(), "issues")
            .unsafeAppend(" ON issues.IssueId = comments.IssueId");
    }
}
