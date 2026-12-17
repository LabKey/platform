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
package org.labkey.core.query;

import org.apache.commons.lang3.time.DateUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.data.ColumnInfo;
import org.labkey.api.data.CompareType;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.CoreSchema;
import org.labkey.api.data.DataColumn;
import org.labkey.api.data.JdbcType;
import org.labkey.api.data.MutableColumnInfo;
import org.labkey.api.data.RenderContext;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.Table;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TableSelector;
import org.labkey.api.query.ExprColumn;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.FilteredTable;
import org.labkey.api.query.QueryUpdateService;
import org.labkey.api.security.ApiKeyManager;
import org.labkey.api.security.User;
import org.labkey.api.security.UserPrincipal;
import org.labkey.api.security.permissions.DeletePermission;
import org.labkey.api.security.permissions.Permission;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.security.roles.Role;
import org.labkey.api.security.roles.RoleManager;
import org.labkey.api.util.TestContext;

import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * All users can view and delete from the "filtered to current user" version of this table. CoreQuerySchema shows
 * the unfiltered version only to those with UserManagementPermission (i.e., site and application admins).
 * ApiKeysUpdateService ensures that only the high-level admins can delete others' API keys.
 */
public class ApiKeysTableInfo extends FilteredTable<CoreQuerySchema>
{
    public static final String STATUS_COLUMN_NAME = "Status";
    public static final String STATUS_ACTIVE = "Active";
    public static final String STATUS_EXPIRED = "Expired";
    public static final String STATUS_REVOKED = "Revoked";
    public static final int EXPIRED_KEY_VISIBLE_DAYS = 30;

    public ApiKeysTableInfo(@NotNull CoreQuerySchema schema, boolean filterToCurrentUser)
    {
        super(schema.getDbSchema().getTable(CoreQuerySchema.API_KEYS_TABLE_NAME), schema);
        addWrapColumn(getRealTable().getColumn("RowId")).setHidden(true);
        MutableColumnInfo createdBy = addWrapColumn(getRealTable().getColumn("CreatedBy"));
        addWrapColumn(getRealTable().getColumn("Created"));
        ColumnInfo expiration = addWrapColumn(getRealTable().getColumn("Expiration"));
        Date now = new Date();
        // A revoked key keeps its row but loses its hash
        SQLFragment status = SQLFragment.unsafe("CASE WHEN ")
            .appendDottedIdentifiers(ExprColumn.STR_TABLE_ALIAS, "Crypt").unsafeAppend(" IS NULL THEN ? WHEN ", STATUS_REVOKED)
            .appendDottedIdentifiers(ExprColumn.STR_TABLE_ALIAS, "Expiration").unsafeAppend(" <= ? THEN ? ELSE ? END", now, STATUS_EXPIRED, STATUS_ACTIVE);
        addColumn(new ExprColumn(this, STATUS_COLUMN_NAME, status, JdbcType.VARCHAR, expiration));
        addWrapColumn(getRealTable().getColumn("LastUsed"));
        addWrapColumn(getRealTable().getColumn("Description"));
        // Show the role's display name instead of the fully qualified Java class name that's stored
        addWrapColumn(getRealTable().getColumn("RestrictionRole")).setDisplayColumnFactory(colInfo -> new DataColumn(colInfo){
            @Override
            public Object getDisplayValue(RenderContext ctx)
            {
                String value = (String)super.getDisplayValue(ctx);
                if (value != null)
                {
                    Role role = RoleManager.getRole(value);
                    value = role != null ? role.getDisplayName() : "<Unknown Role>";
                }
                return value;
            }
        });

        if (filterToCurrentUser)
        {
            setTitle("User API Keys");
            createdBy.setHidden(true);
            addCondition(new SimpleFilter(createdBy.getFieldKey(), schema.getUser().getUserId(), CompareType.EQUAL));
            // Revoked keys, and keys long expired, stay in the database for audit history but leave the user's list
            Date cutoff = DateUtils.addDays(now, -EXPIRED_KEY_VISIBLE_DAYS);
            addCondition(SQLFragment.unsafe("Crypt IS NOT NULL AND (Expiration IS NULL OR Expiration > ?)", cutoff), expiration.getFieldKey());
        }
    }

    @Override
    public boolean supportsContainerFilter()
    {
        return false;
    }

    @Override
    public boolean hasPermission(@NotNull UserPrincipal principal, @NotNull Class<? extends Permission> perm)
    {
        if (principal instanceof User user)
        {
            if (user.isImpersonated())
                return false;

            // We allow only read and delete on this table.
            return perm.equals(ReadPermission.class) || perm.equals(DeletePermission.class);
        }
        return false;
    }

    @Override
    public @Nullable QueryUpdateService getUpdateService()
    {
        return new ApiKeysUpdateService(this, getRealTable());
    }

    public static class TestCase extends Assert
    {
        @Test
        public void testExpiredKeysInUserList()
        {
            User user = TestContext.get().getUser();
            int active = ApiKeyManager.get().createKeyWithRowId(user, 60, "ApiKeysTableInfo.TestCase", null).rowId();
            int expired = ApiKeyManager.get().createKeyWithRowId(user, 0, "ApiKeysTableInfo.TestCase", null).rowId();
            int longExpired = ApiKeyManager.get().createKeyWithRowId(user, 0, "ApiKeysTableInfo.TestCase", null).rowId();
            Table.update(user, CoreSchema.getInstance().getTableAPIKeys(), Map.of("Expiration", DateUtils.addDays(new Date(), -EXPIRED_KEY_VISIBLE_DAYS - 1)), longExpired);
            int revoked = ApiKeyManager.get().createKeyWithRowId(user, 60, "ApiKeysTableInfo.TestCase", null).rowId();
            ApiKeyManager.get().deleteKey(user, revoked);
            List<Integer> rowIds = List.of(active, expired, longExpired, revoked);

            try
            {
                CoreQuerySchema schema = new CoreQuerySchema(user, ContainerManager.getRoot());
                assertEquals(Map.of(active, STATUS_ACTIVE, expired, STATUS_EXPIRED), getStatuses(schema, CoreQuerySchema.USER_API_KEYS_TABLE_NAME, rowIds));
                assertEquals(Map.of(active, STATUS_ACTIVE, expired, STATUS_EXPIRED, longExpired, STATUS_EXPIRED, revoked, STATUS_REVOKED), getStatuses(schema, CoreQuerySchema.API_KEYS_TABLE_NAME, rowIds));
            }
            finally
            {
                for (int rowId : rowIds)
                    ApiKeyManager.get().deleteKey(user, rowId);
            }
        }

        private Map<Integer, String> getStatuses(CoreQuerySchema schema, String tableName, List<Integer> rowIds)
        {
            TableInfo table = schema.getTable(tableName);
            assertNotNull(tableName, table);
            Map<Integer, String> statuses = new HashMap<>();
            new TableSelector(table, Set.of("RowId", STATUS_COLUMN_NAME), new SimpleFilter(FieldKey.fromParts("RowId"), rowIds, CompareType.IN), null)
                .forEachMap(row -> statuses.put((Integer) row.get("RowId"), (String) row.get(STATUS_COLUMN_NAME)));
            return statuses;
        }
    }
}
