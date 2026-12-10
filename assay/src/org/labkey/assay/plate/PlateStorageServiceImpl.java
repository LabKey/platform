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
package org.labkey.assay.plate;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.labkey.api.assay.plate.PlateSetType;
import org.labkey.api.assay.plate.PlateStorageService;
import org.labkey.api.data.CompareType;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerFilter;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.SqlSelector;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TableSelector;
import org.labkey.api.query.FieldKey;
import org.labkey.api.security.User;
import org.labkey.api.util.GUID;
import org.labkey.assay.AssayModule;
import org.labkey.assay.plate.query.PlateTable;
import org.labkey.assay.query.AssayDbSchema;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class PlateStorageServiceImpl implements PlateStorageService
{
    @Override
    public boolean isAvailable(@NotNull Container container)
    {
        return isEnabled() && container.hasActiveModuleByName(AssayModule.NAME);
    }

    @Override
    public @Nullable StoragePlate getStoragePlate(@NotNull Container container, @NotNull User user, long plateRowId)
    {
        Map<Long, StoragePlate> plates = getStoragePlates(container, user, List.of(plateRowId));
        return plates.get(plateRowId);
    }

    @Override
    public @NotNull Map<Long, StoragePlate> getStoragePlates(@NotNull Container container, @NotNull User user, @NotNull Collection<Long> plateRowIds)
    {
        Map<Long, StoragePlate> plates = new HashMap<>();
        if (plateRowIds.isEmpty())
            return plates;

        AssayDbSchema schema = AssayDbSchema.getInstance();
        // Read permission only, not folder scope: callers scope for themselves, and a lookup filter would make a
        // readable plate in a sibling or child folder indistinguishable from an unreadable one
        ContainerFilter cf = ContainerFilter.Type.AllFolders.create(container, user);

        // PlateCache.getPlate materializes every well, well group and custom field; avoid it for these few scalars.
        SQLFragment sql = new SQLFragment()
                .SELECT().unsafeAppend("p.RowId, p.PlateId, p.Name, p.Barcode, p.Container, p.Template, p.Archived,").NL()
                .unsafeAppend("       p.PlateSet AS PlateSetId, ps.Name AS PlateSetName, ps.Type AS PlateSetType,").NL()
                .unsafeAppend("       pt.Description AS PlateTypeName").NL()
                .FROM().append(schema.getTableInfoPlate(), "p").NL()
                .LEFT_JOIN().append(schema.getTableInfoPlateSet(), "ps").ON().unsafeAppend("ps.RowId = p.PlateSet").NL()
                .LEFT_JOIN().append(schema.getTableInfoPlateType(), "pt").ON().unsafeAppend("pt.RowId = p.PlateType").NL()
                .WHERE().append(cf.getSQLFragment(schema.getSchema(), SQLFragment.unsafe("p.Container"))).NL()
                .AND().unsafeAppend("p.RowId").appendInClause(plateRowIds, schema.getSchema().getSqlDialect());

        new SqlSelector(schema.getSchema(), sql).forEach(rs -> {
            long rowId = rs.getLong(PlateTable.Column.RowId.name());
            Number plateSetValue = (Number) rs.getObject("PlateSetId");
            Long plateSetId = plateSetValue == null ? null : plateSetValue.longValue();

            plates.put(rowId, new StoragePlate(
                    rowId,
                    rs.getString(PlateTable.Column.PlateId.name()),
                    rs.getString(PlateTable.Column.Name.name()),
                    rs.getString(PlateTable.Column.Barcode.name()),
                    new GUID(rs.getString(PlateTable.Column.Container.name())),
                    rs.getBoolean(PlateTable.Column.Template.name()),
                    rs.getBoolean(PlateTable.Column.Archived.name()),
                    PlateSetType.assay.name().equalsIgnoreCase(rs.getString("PlateSetType")),
                    plateSetId,
                    rs.getString("PlateSetName"),
                    rs.getString("PlateTypeName")
            ));
        });

        return plates;
    }

    @Override
    public @NotNull Collection<Long> getExistingPlateRowIds(@NotNull Collection<Long> plateRowIds)
    {
        if (plateRowIds.isEmpty())
            return Collections.emptyList();

        TableInfo table = AssayDbSchema.getInstance().getTableInfoPlate();
        return new TableSelector(table, Collections.singleton(PlateTable.Column.RowId.name()),
                new SimpleFilter(FieldKey.fromParts(PlateTable.Column.RowId.name()), plateRowIds, CompareType.IN), null)
                .getCollection(Long.class);
    }

    @Override
    public void lockPlates(@NotNull Collection<Long> plateRowIds)
    {
        PlateManager.get().lockPlates(plateRowIds);
    }
}
