/*
 * Copyright (c) 2014-2026 LabKey Corporation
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
package org.labkey.list.model;

import org.jetbrains.annotations.NotNull;
import org.labkey.api.data.ColumnInfo;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerFilter;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.DataColumn;
import org.labkey.api.data.DisplayColumn;
import org.labkey.api.data.DisplayColumnFactory;
import org.labkey.api.data.MutableColumnInfo;
import org.labkey.api.data.RenderContext;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TableSelector;
import org.labkey.api.exp.list.ListDefinition;
import org.labkey.api.exp.list.ListService;
import org.labkey.api.query.DetailsURL;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.FilteredTable;
import org.labkey.api.security.User;
import org.labkey.api.security.UserPrincipal;
import org.labkey.api.security.permissions.Permission;
import org.labkey.api.util.HtmlString;

import java.util.Arrays;
import java.util.Set;

import static org.labkey.api.util.IntegerUtils.asInteger;

/**
 * Created by Joe on 8/19/2014.
 */
public class ListManagerTable extends FilteredTable<ListManagerSchema>
{
    private final String _publicName;

    public ListManagerTable(ListManagerSchema userSchema, TableInfo table, ContainerFilter cf)
    {
        this(userSchema, table, cf, ListManagerSchema.LIST_MANAGER);
    }

    /** Root-admin-only variant behind {@link ListManagerSchema#ALL_PICKLISTS}: every picklist, including private ones the admin cannot read, so an orphaned one can be found and deleted. */
    static ListManagerTable allPicklists(ListManagerSchema userSchema, TableInfo table, ContainerFilter cf)
    {
        return new ListManagerTable(userSchema, table, cf, ListManagerSchema.ALL_PICKLISTS);
    }

    private ListManagerTable(ListManagerSchema userSchema, TableInfo table, ContainerFilter cf, String publicName)
    {
        super(table, userSchema, cf);
        _publicName = publicName;

        addWrapColumn(_rootTable.getColumn(FieldKey.fromParts("ListID")));
        {
            var column = addWrapColumn(_rootTable.getColumn(FieldKey.fromParts("Name")));

            // This overrides the details URL for the "name" of the list column to always
            // resolve to the current folder. This is done because lists can contain data that span multiple folders
            // and we want to default to showing users data in the list for the folder their working in.
            if (column.getURL() instanceof DetailsURL detailsURL)
                detailsURL.setContainerContext(getContainer());
        }
        addWrapColumn(_rootTable.getColumn(FieldKey.fromParts("Description")));

        {
            var column = addWrapColumn(_rootTable.getColumn(FieldKey.fromParts("Container")));
            column.setLabel("Folder");
        }
        addWrapColumn(_rootTable.getColumn(FieldKey.fromParts("Created")));
        addWrapColumn(_rootTable.getColumn(FieldKey.fromParts("CreatedBy")));
        addWrapColumn(_rootTable.getColumn(FieldKey.fromParts("Modified")));
        addWrapColumn(_rootTable.getColumn(FieldKey.fromParts("ModifiedBy")));
        addWrapColumn( _rootTable.getColumn(FieldKey.fromParts("Category")));
        MutableColumnInfo sharingCol = addWrapColumn("Sharing", _rootTable.getColumn(FieldKey.fromParts("Category")));
        sharingCol.setDisplayColumnFactory(new DisplayColumnFactory()
        {
            @Override
            public DisplayColumn createRenderer(ColumnInfo colInfo)
            {
                return new ListCategoryColumn(colInfo);
            }

            static class ListCategoryColumn extends DataColumn
            {
                public ListCategoryColumn(ColumnInfo col) { super(col, false); }

                @Override
                public Object getValue(RenderContext ctx)
                {
                    String category = (String) super.getValue(ctx);

                    if (ListDefinition.Category.PublicPicklist.toString().equals(category))
                        return "Yes";
                    else if (ListDefinition.Category.PrivatePicklist.toString().equals(category))
                        return "No";
                    return null;
                }

                @Override
                public Object getDisplayValue(RenderContext ctx)
                {
                    return this.getValue(ctx);
                }

                @Override
                public @NotNull HtmlString getFormattedHtml(RenderContext ctx)
                {
                    return HtmlString.of(getDisplayValue(ctx));
                }
            }
        });

        MutableColumnInfo countCol = addWrapColumn("ItemCount", _rootTable.getColumn(FieldKey.fromParts("ListID")));
        countCol.setHidden(true);
        countCol.setDisplayColumnFactory(new DisplayColumnFactory()
        {
            @Override
            public DisplayColumn createRenderer(ColumnInfo colInfo)
            {
                return new ListItemCountColumn(colInfo);
            }

            class ListItemCountColumn extends DataColumn
            {
                public ListItemCountColumn(ColumnInfo col)
                {
                    super(col, false);
                }

                @Override
                public void addQueryFieldKeys(Set<FieldKey> keys)
                {
                    super.addQueryFieldKeys(keys);
                    keys.add(FieldKey.fromParts("ListID"));
                    keys.add(FieldKey.fromParts("Container"));
                }

                @Override
                public Object getValue(RenderContext ctx)
                {
                    Integer listId = asInteger(ctx.get("ListID"));
                    String listContainerId = (String) ctx.get("Container");
                    Container listContainer = ContainerManager.getForId(listContainerId);
                    if (listId == null || listContainer == null)
                        return 0;

                    ListDefinition list = ListService.get().getList(listContainer, listId);
                    if (list == null)
                        return 0;

                    User user = userSchema.getUser();
                    ContainerFilter cf = ListService.get().getPicklistContainerFilter(getContainer(), user, list);
                    if (cf == null)
                        cf = getContainerFilter();

                    TableInfo listTable = list.getTable(user, listContainer, cf);
                    // Null on the AllPicklists table: the admin sees someone else's private picklist, but ListQuerySchema withholds its data, and its size is part of that.
                    // Blank rather than 0, which would read as "empty, so safe to delete".
                    if (listTable == null)
                        return null;

                    return new TableSelector(listTable).getRowCount();
                }

                @Override
                public Object getDisplayValue(RenderContext ctx)
                {
                    return this.getValue(ctx);
                }

                @Override
                public @NotNull HtmlString getFormattedHtml(RenderContext ctx)
                {
                    return HtmlString.of(getDisplayValue(ctx));
                }
            }
        });

        if (ListManagerSchema.ALL_PICKLISTS.equals(publicName))
        {
            addCondition(SQLFragment.unsafe("Category IS NOT NULL"), FieldKey.fromParts("Category"));
        }
        else
        {
            // exclude private picklists not owned by current user
            addCondition(
                SQLFragment.unsafe("(Category IS NULL OR Category <> ")
                    .appendValue(ListDefinition.Category.PrivatePicklist)
                    .unsafeAppend(" OR CreatedBy = ")
                    .appendValue(userSchema.getUser().getUserId())
                    .unsafeAppend(")"),
                FieldKey.fromParts("Category"), FieldKey.fromParts("CreatedBy"));
        }

        // CreatedBy is shown on AllPicklists because the owner is what identifies an orphan
        setDefaultVisibleColumns(ListManagerSchema.ALL_PICKLISTS.equals(publicName)
            ? Arrays.asList(
                FieldKey.fromParts("Name"),
                FieldKey.fromParts("Description"),
                FieldKey.fromParts("Container"),
                FieldKey.fromParts("CreatedBy"),
                FieldKey.fromParts("Category"))
            : Arrays.asList(
                FieldKey.fromParts("Name"),
                FieldKey.fromParts("Description"),
                FieldKey.fromParts("Container")
        ));
    }

    @Override
    public String getPublicName()
    {
        return _publicName;
    }

    @Override
    public boolean hasPermission(@NotNull UserPrincipal user, @NotNull Class<? extends Permission> perm)
    {
        return getContainer().hasPermission(this.getClass().getName() + " " + getName(), user, perm);
    }
}
