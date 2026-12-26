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
package org.labkey.list.view;

import org.jetbrains.annotations.NotNull;
import org.labkey.api.attachments.AttachmentParentType;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.dialect.SqlDialect;
import org.labkey.api.exp.PropertyType;
import org.labkey.api.exp.property.Domain;
import org.labkey.list.model.ListManager;
import org.labkey.list.model.ListSchema;

import java.util.LinkedList;
import java.util.List;

public class ListItemType implements AttachmentParentType
{
    private static final ListItemType INSTANCE = new ListItemType();

    public static ListItemType get()
    {
        return INSTANCE;
    }

    private ListItemType()
    {
    }

    @Override
    public @NotNull String getUniqueName()
    {
        return "ListItem";
    }

    @Override
    public @NotNull SQLFragment getSelectEntityIdContainerAndDescriptionSql()
    {
        SqlDialect dialect = ListSchema.getInstance().getSchema().getSqlDialect();
        List<SQLFragment> selectStatements = new LinkedList<>();

        ListManager.get().getListsWithAttachmentFields().forEach(list -> {
            Domain domain = list.getDomain();
            // A ConceptURI can override an attachment RangeURI, so confirm the resolved type
            if (null != domain && domain.getProperties().stream().anyMatch(p -> p.getPropertyType() == PropertyType.ATTACHMENT))
                selectStatements.add(SQLFragment.unsafe("\n    SELECT EntityId, Container, ")
                    .append(dialect.concatenate(
                        SQLFragment.unsafe("?", domain.getName()),
                        SQLFragment.unsafe("':'"),
                        SQLFragment.unsafe("CAST(")
                            .append(dialect.makeDatabaseIdentifier(domain.getPropertyByName(list.getKeyName()).getPropertyDescriptor().getStorageColumnName().toLowerCase()).getSql()))
                            .unsafeAppend(" AS VARCHAR)")
                    )
                    .unsafeAppend(" AS Description FROM list.").appendIdentifier(domain.getStorageTableName())
                );
        });

        return selectStatements.isEmpty() ?
            NO_ROWS : // No lists with attachment columns
            SQLFragment.join(selectStatements, SQLFragment.unsafe("\n    UNION ALL"));
    }
}
