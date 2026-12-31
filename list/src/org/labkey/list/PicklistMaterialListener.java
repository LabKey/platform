/*
 * Copyright (c) 2021-2026 LabKey Corporation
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
package org.labkey.list;

import org.jetbrains.annotations.Nullable;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;
import org.labkey.api.collections.CaseInsensitiveHashSet;
import org.labkey.api.data.Container;
import org.labkey.api.data.DbSchema;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SqlExecutor;
import org.labkey.api.data.SqlSelector;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TableSelector;
import org.labkey.api.data.dialect.SqlDialect;
import org.labkey.api.exp.PropertyType;
import org.labkey.api.exp.api.ExpMaterial;
import org.labkey.api.exp.api.ExpSampleType;
import org.labkey.api.exp.api.ExperimentListener;
import org.labkey.api.exp.api.SampleTypeTestHelper;
import org.labkey.api.exp.api.StorageProvisioner;
import org.labkey.api.exp.list.ListDefinition;
import org.labkey.api.exp.list.ListService;
import org.labkey.api.exp.property.Domain;
import org.labkey.api.exp.property.DomainProperty;
import org.labkey.api.exp.property.PropertyService;
import org.labkey.api.exp.query.ExpMaterialTable;
import org.labkey.api.query.QueryUpdateServiceTestUtil;
import org.labkey.api.security.User;
import org.labkey.api.util.GUID;
import org.labkey.api.util.JunitUtil;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.TestContext;
import org.labkey.list.model.ListDef;
import org.labkey.list.model.ListDomainKind;
import org.labkey.list.model.ListManager;
import org.labkey.list.model.ListSchema;
import org.labkey.list.model.PicklistDomainKind;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

public class PicklistMaterialListener implements ExperimentListener
{
    // Keeps each probe statement's text and the planner's work bounded in folders with thousands of picklists
    private static final int PROBE_CHUNK_SIZE = 200;

    /** A picklist's provisioned table, resolved without building a ListTable. */
    private record PicklistTable(int listId, String storageTableName, String sampleIdColumnName) {}

    @Override
    public void beforeMaterialDelete(List<? extends ExpMaterial> materials, Container container, User user, @Nullable String auditUserComment)
    {
        if (materials.isEmpty())
            return;

        // Deleted samples must leave every picklist, including private ones the deleting user can't see
        List<PicklistTable> picklists = resolvePicklistTables(container);
        if (picklists.isEmpty())
            return;

        DbSchema schema = ListSchema.getInstance().getSchema();
        picklists = filterToExistingTables(schema, picklists);
        if (picklists.isEmpty())
            return;

        List<Long> materialIds = materials.stream().map(ExpMaterial::getRowId).toList();
        // Build the value set once: the dialect may stage large lists in a temp table, and reusing the fragment reuses that table
        SQLFragment inValues = new SQLFragment().appendInClause(materialIds, schema.getSqlDialect());

        for (PicklistTable picklist : findPicklistsHoldingSamples(schema, picklists, inValues))
        {
            SQLFragment delete = SQLFragment.unsafe("DELETE FROM ")
                .appendDottedIdentifiers(ListSchema.getInstance().getSchemaName(), picklist.storageTableName())
                .unsafeAppend(" WHERE ")
                .appendIdentifier(picklist.sampleIdColumnName())
                .append(inValues);
            new SqlExecutor(schema).execute(delete);
        }
    }

    private List<PicklistTable> resolvePicklistTables(Container container)
    {
        List<PicklistTable> picklists = new ArrayList<>();

        for (ListDef def : ListManager.get().getPicklists(container))
        {
            Domain domain = PropertyService.get().getDomain(def.getDomainId());
            if (null == domain || null == domain.getStorageTableName())
                continue;

            DomainProperty sampleId = domain.getPropertyByName(PicklistDomainKind.PICK_OBJECT_COLUMN_NAME);
            if (null == sampleId)
                continue;

            // A domain awaiting provisioning repair has no storage column name, and appendIdentifier(null) appends nothing rather than failing
            String sampleIdColumnName = sampleId.getPropertyDescriptor().getStorageColumnName();
            if (null == sampleIdColumnName)
                continue;

            picklists.add(new PicklistTable(def.getListId(), domain.getStorageTableName(), sampleIdColumnName));
        }

        return picklists;
    }

    /**
     * Drops picklists whose provisioned table is already gone. The list definitions are cached per JVM with no
     * cross-node invalidation, so they can name a table another node (or a concurrent delete on this one) has dropped.
     * LabKey has no savepoints, so one DELETE against a missing table aborts the whole sample delete rather than
     * failing on its own; the table has to be ruled out before any statement touches it.
     */
    private List<PicklistTable> filterToExistingTables(DbSchema schema, List<PicklistTable> picklists)
    {
        SqlDialect dialect = schema.getSqlDialect();
        List<String> candidates = picklists.stream().map(p -> p.storageTableName().toLowerCase()).toList();

        SQLFragment sql = SQLFragment.unsafe("SELECT table_name FROM information_schema.tables WHERE table_schema = ")
            .appendValue(ListSchema.getInstance().getSchemaName(), dialect)
            .unsafeAppend(" AND LOWER(table_name) ")
            .appendInClause(candidates, dialect);

        Set<String> existing = new CaseInsensitiveHashSet(new SqlSelector(schema, sql).getCollection(String.class));

        return picklists.stream().filter(p -> existing.contains(p.storageTableName())).toList();
    }

    /**
     * One UNION ALL probe per chunk of picklists, so the cost tracks the picklists that actually hold these samples
     * rather than the folder's picklist count. A picklist dropped after filterToExistingTables ran still aborts the
     * delete, and that window spans every probe and DELETE below; closing it would mean locking exp.list rows in the
     * opposite order from ListManager.deleteList, trading the abort for a deadlock.
     */
    private Collection<PicklistTable> findPicklistsHoldingSamples(DbSchema schema, List<PicklistTable> picklists, SQLFragment inValues)
    {
        Map<Integer, PicklistTable> byListId = picklists.stream().collect(Collectors.toMap(PicklistTable::listId, Function.identity()));
        List<PicklistTable> matches = new ArrayList<>();

        for (int start = 0; start < picklists.size(); start += PROBE_CHUNK_SIZE)
        {
            List<SQLFragment> branches = new ArrayList<>();

            for (PicklistTable picklist : picklists.subList(start, Math.min(start + PROBE_CHUNK_SIZE, picklists.size())))
            {
                // appendValue(int) inlines the id rather than binding it: PostgreSQL can't infer a bare parameter's type in a UNION branch
                branches.add(SQLFragment.unsafe("SELECT ")
                    .appendValue(picklist.listId())
                    .unsafeAppend(" AS ListId WHERE EXISTS (SELECT 1 FROM ")
                    .appendDottedIdentifiers(ListSchema.getInstance().getSchemaName(), picklist.storageTableName())
                    .unsafeAppend(" WHERE ")
                    .appendIdentifier(picklist.sampleIdColumnName())
                    .append(inValues)
                    .unsafeAppend(")"));
            }

            SQLFragment probe = SQLFragment.join(branches, SQLFragment.unsafe("\nUNION ALL "));
            new SqlSelector(schema, probe).getCollection(Integer.class).forEach(listId -> matches.add(byListId.get(listId)));
        }

        return matches;
    }

    public static class TestCase extends Assert
    {
        private static Container _c;
        private static User _user;
        private static ExpSampleType _sampleType;

        private final List<String> _picklistNames = new ArrayList<>();

        @BeforeClass
        public static void setUp() throws Exception
        {
            _c = JunitUtil.getTestContainer();
            _user = TestContext.get().getUser();
            _sampleType = SampleTypeTestHelper.create(_c, _user, "PicklistListenerTest-" + GUID.makeGUID());
        }

        @AfterClass
        public static void tearDown() throws Exception
        {
            if (null != _sampleType)
                _sampleType.delete(_user);
        }

        @After
        public void deletePicklists() throws Exception
        {
            for (String name : _picklistNames)
            {
                ListDefinition list = ListService.get().getList(_c, name);
                if (null != list)
                    list.delete(_user);
            }
        }

        @Test
        public void testDeletesOnlyFromPicklistsHoldingTheSamples() throws Exception
        {
            long keep = createSample();
            long delete = createSample();
            String holdsDeleted = createPicklist(delete);
            String holdsKept = createPicklist(keep);

            deleteSample(delete);

            assertEquals("Picklist holding the deleted sample", List.of(), sampleIds(holdsDeleted));
            assertEquals("Picklist holding an untouched sample", List.of(keep), sampleIds(holdsKept));
        }

        /** The failure in GH Issue 1921: a picklist dropped after its definition was cached aborted the whole sample delete */
        @Test
        public void testDroppedPicklistTableDoesNotBlockSampleDelete() throws Exception
        {
            long sampleId = createSample();
            String dropped = createPicklist(sampleId);
            String survivor = createPicklist(sampleId);

            DbSchema schema = ListSchema.getInstance().getSchema();
            Domain domain = ListService.get().getList(_c, dropped).getDomain();
            new SqlExecutor(schema).execute(SQLFragment.unsafe("DROP TABLE ")
                .appendDottedIdentifiers(ListSchema.getInstance().getSchemaName(), domain.getStorageTableName()));

            try
            {
                deleteSample(sampleId);

                assertEquals("Picklist whose table still exists", List.of(), sampleIds(survivor));
            }
            finally
            {
                // Put the table back so the @After delete of this picklist takes the ordinary path
                StorageProvisioner.get().createStorageTable(domain, domain.getDomainKind(), schema.getScope());
            }
        }

        private long createSample() throws Exception
        {
            String name = "sample-" + GUID.makeGUID();
            List<Map<String, Object>> inserted = SampleTypeTestHelper.insert(_c, _user, _sampleType, List.of(Map.of("Name", name)));
            return ((Number) inserted.get(0).get(ExpMaterialTable.Column.RowId.name())).longValue();
        }

        private void deleteSample(long rowId) throws Exception
        {
            TableInfo samples = SampleTypeTestHelper.getTable(_c, _user, _sampleType);
            QueryUpdateServiceTestUtil.delete(samples, _user, _c, List.of(Map.of(ExpMaterialTable.Column.RowId.name(), rowId)));
        }

        /** A picklist holding one sample, shaped like the client's createPicklist: auto-increment key plus a SampleID integer */
        private String createPicklist(long sampleId) throws Exception
        {
            String name = "picklist-" + GUID.makeGUID();
            ListDefinition list = ListService.get().createList(_c, name, ListDefinition.KeyType.AutoIncrementInteger, null, ListDefinition.Category.PublicPicklist);
            list.setKeyName("id");

            Domain domain = list.getDomain();
            DomainProperty sampleIdProperty = domain.addProperty();
            sampleIdProperty.setName(PicklistDomainKind.PICK_OBJECT_COLUMN_NAME);
            sampleIdProperty.setType(PropertyService.get().getType(_c, PropertyType.INTEGER.getXmlName()));
            sampleIdProperty.setPropertyURI(ListDomainKind.createPropertyURI(name, PicklistDomainKind.PICK_OBJECT_COLUMN_NAME, _c, list.getKeyType()).toString());
            list.save(_user);
            _picklistNames.add(name);

            TableInfo table = ListManager.getMaintenanceTable(_c, name, _user);
            QueryUpdateServiceTestUtil.insert(table, _user, _c, List.of(Map.of(PicklistDomainKind.PICK_OBJECT_COLUMN_NAME, sampleId)));

            return name;
        }

        private List<Long> sampleIds(String picklistName)
        {
            TableInfo table = ListManager.getMaintenanceTable(_c, picklistName, _user);
            return new TableSelector(table, PageFlowUtil.set(PicklistDomainKind.PICK_OBJECT_COLUMN_NAME), null, null).getArrayList(Long.class);
        }
    }
}
