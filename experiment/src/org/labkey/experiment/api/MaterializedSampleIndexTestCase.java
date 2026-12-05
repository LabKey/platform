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
package org.labkey.experiment.api;

import org.junit.After;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Test;
import org.labkey.api.collections.CaseInsensitiveHashMap;
import org.labkey.api.data.ColumnInfo;
import org.labkey.api.data.Container;
import org.labkey.api.data.DbScope;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SqlSelector;
import org.labkey.api.data.TableInfo;
import org.labkey.api.exp.api.ExpSampleType;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.exp.api.SampleTypeService;
import org.labkey.api.exp.api.SampleTypeTestHelper;
import org.labkey.api.exp.api.StorageProvisioner;
import org.labkey.api.exp.property.DomainProperty;
import org.labkey.api.gwt.client.model.GWTIndex;
import org.labkey.api.gwt.client.model.GWTPropertyDescriptor;
import org.labkey.api.security.User;
import org.labkey.api.util.GUID;
import org.labkey.api.util.JunitUtil;
import org.labkey.api.util.TestContext;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Pins the exact indexes built on a materialized sample type temp table, including mirrored domain indices. */
public class MaterializedSampleIndexTestCase extends Assert
{
    private static final String PLAIN_PROP = "plainProp";
    private static final String QUOTED_PROP = "Mixed Case Prop";

    private static User _user;
    private static Container _c;
    private ExpSampleType _st;

    @BeforeClass
    public static void setup()
    {
        _c = JunitUtil.getTestContainer();
        _user = TestContext.get().getUser();
    }

    @After
    public void cleanup() throws Exception
    {
        if (null != _st)
        {
            ExpMaterialTableImpl.removeMaterializedView(_st.getLSID());
            SampleTypeService.get().deleteSampleType(_st.getRowId(), _c, _user, null);
            _st = null;
        }
    }

    @Test
    public void testMaterializedIndexes() throws Exception
    {
        Assume.assumeTrue("Domain indices are only mirrored on PostgreSQL", ExperimentService.get().getSchema().getSqlDialect().isPostgreSQL());

        _st = SampleTypeTestHelper.create(_c, _user, "MatIdx" + GUID.makeHash().substring(0, 8),
            List.of(SampleTypeTestHelper.nameProperty(), new GWTPropertyDescriptor(PLAIN_PROP, "string"), new GWTPropertyDescriptor(QUOTED_PROP, "string")),
            List.of(
                new GWTIndex(List.of(QUOTED_PROP), true),
                new GWTIndex(List.of(PLAIN_PROP), false),
                new GWTIndex(List.of(PLAIN_PROP, QUOTED_PROP), false)));

        SampleTypeTestHelper.insert(_c, _user, _st, List.of(
            CaseInsensitiveHashMap.of("name", "S1", PLAIN_PROP, "same", QUOTED_PROP, "a"),
            CaseInsensitiveHashMap.of("name", "S2", PLAIN_PROP, "same", QUOTED_PROP, "b")));

        DbScope scope = ExperimentServiceImpl.getExpSchema().getScope();
        String plain = quoteIdent(scope, storageColumn(PLAIN_PROP));
        String quotedColumn = storageColumn(QUOTED_PROP);
        String quoted = quoteIdent(scope, quotedColumn);
        assertNotEquals("Fixture must produce a storage column that needs quoting", quotedColumn, quoted);

        ExpMaterialTableImpl table = (ExpMaterialTableImpl) SampleTypeTestHelper.getTable(_c, _user, _st);
        // Loads synchronously; a load holds its lock until the deferred indexes are built, so they exist on return.
        SQLFragment from = table.getOrCreateMQH().getFromSql(null);

        Map<String, Object> rel = new SqlSelector(scope, SQLFragment.unsafe(
            "SELECT n.nspname, c.relname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace WHERE c.oid = CAST(? AS regclass)", from.getSQL())).getMap();
        assertNotNull("Materialized table not found: " + from.getSQL(), rel);
        String tableName = (String) rel.get("relname");
        String qualified = quoteIdent(scope, (String) rel.get("nspname")) + "." + quoteIdent(scope, tableName);

        Set<String> expected = Set.of(
            "CREATE UNIQUE INDEX " + quoteIdent(scope, "uq_" + tableName + "_rowid") + " ON " + qualified + " USING btree (rowid)",
            "CREATE INDEX " + quoteIdent(scope, "idx_" + tableName + "_container") + " ON " + qualified + " USING btree (container)",
            "CREATE INDEX " + quoteIdent(scope, "idx_" + tableName + "_root") + " ON " + qualified + " USING btree (rootmaterialrowid)",
            "CREATE UNIQUE INDEX " + quoteIdent(scope, "uq_" + tableName + "_lsid") + " ON " + qualified + " USING btree (lsid)",
            "CREATE INDEX idx_" + tableName + "_d# ON " + qualified + " USING btree (" + quoted + ")",
            "CREATE INDEX idx_" + tableName + "_d# ON " + qualified + " USING btree (" + plain + ")",
            "CREATE INDEX idx_" + tableName + "_d# ON " + qualified + " USING btree (" + plain + ", " + quoted + ")");

        // Domain index ordinals follow the provisioned table's index order, so compare them apart from the definitions.
        Pattern ordinal = Pattern.compile("^idx_" + Pattern.quote(tableName) + "_d(\\d+)$");
        Set<String> actual = new HashSet<>();
        Set<String> ordinals = new HashSet<>();
        new SqlSelector(scope, SQLFragment.unsafe("SELECT indexname, indexdef FROM pg_indexes WHERE schemaname = ? AND tablename = ?", rel.get("nspname"), tableName))
            .forEachMap(row -> {
                String name = (String) row.get("indexname");
                String def = (String) row.get("indexdef");
                var m = ordinal.matcher(name);
                if (m.matches())
                {
                    ordinals.add(m.group(1));
                    def = def.replace(name, "idx_" + tableName + "_d#");
                }
                actual.add(def);
            });

        assertEquals("Index definitions on " + qualified, expected, actual);
        assertEquals("Domain index ordinals on " + qualified, Set.of("0", "1", "2"), ordinals);
    }

    /** The provisioned column backing a property, as the database names it. */
    private String storageColumn(String propertyName)
    {
        DomainProperty dp = _st.getDomain().getPropertyByName(propertyName);
        assertNotNull(propertyName, dp);
        TableInfo provisioned = StorageProvisioner.get().getSchemaTableInfo(_st.getDomain());
        ColumnInfo column = provisioned.getColumn(dp.getPropertyDescriptor().getStorageColumnName());
        assertNotNull("Provisioned column for " + propertyName, column);
        return column.getSelectIdentifier().getId();
    }

    /** PostgreSQL's own quoting, which is what pg_indexes.indexdef uses. */
    private static String quoteIdent(DbScope scope, String identifier)
    {
        return new SqlSelector(scope, SQLFragment.unsafe("SELECT quote_ident(?)", identifier)).getObject(String.class);
    }
}
