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
package org.labkey.study.dataset;

import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SqlExecutor;
import org.labkey.api.data.SqlSelector;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.dialect.SqlDialect;
import org.labkey.api.exp.PropertyDescriptor;
import org.labkey.api.exp.PropertyType;
import org.labkey.api.security.User;
import org.labkey.api.study.TimepointType;
import org.labkey.api.util.GUID;
import org.labkey.api.util.SystemMaintenance.MaintenanceTask;
import org.labkey.api.util.TestContext;
import org.labkey.api.util.logging.LogHelper;
import org.labkey.study.StudySchema;
import org.labkey.study.model.DatasetDefinition;
import org.labkey.study.model.DatasetDomainKind;
import org.labkey.study.model.StudyImpl;
import org.labkey.study.model.StudyTestHelper;

import java.time.Duration;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * Counts datasets holding a NULL in a column that identifies a row, to show whether those columns could be made NOT NULL.
 * The counts scan dataset rows, so system maintenance calculates them; usage metrics are also collected at startup and only report the last result.
 */
public class DatasetNullKeyMetric implements MaintenanceTask
{
    private static final Logger LOG = LogHelper.getLogger(DatasetNullKeyMetric.class, "Dataset null key metric");
    /** Limits the whole pass */
    private static final Duration TIME_LIMIT = Duration.ofSeconds(60);
    private static final String RUN_TIME = "Run time";

    private static final String THIRD_KEY = "thirdKey";
    private static final String NOT_CHECKED = "notChecked";

    private static volatile Map<String, Object> _lastResult = Map.of(RUN_TIME, "Not run yet.");

    @Override
    public String getName()
    {
        return "DatasetNullKeyMetricsMaintenanceTask";
    }

    @Override
    public String getDescription()
    {
        return "Task to calculate metrics for datasets with null key columns";
    }

    @Override
    public void run(Logger log)
    {
        Map<String, Object> result = new TreeMap<>(getCounts(TIME_LIMIT));
        result.put(RUN_TIME, new Date());
        _lastResult = Collections.unmodifiableMap(result);
    }

    /** @return the counts from the last system maintenance run since startup */
    public static Map<String, Object> getLastResult()
    {
        return _lastResult;
    }

    /** @param keyColumn storage name of the additional key's own column, or null if there's no additional key or its field is missing */
    private record DatasetTable(String storageTableName, boolean hasKey, @Nullable String keyColumn) {}

    private record NullColumns(int nullParticipantId, int nullSequenceNum, int nullLsid, int nullKey, int nullThirdKey) {}

    /** Reports every column, including zeros, so a column that drops to none overwrites its previously reported count */
    private static Map<String, Long> getCounts(Duration timeLimit)
    {
        long participantId = 0, sequenceNum = 0, lsid = 0, key = 0, thirdKey = 0, notChecked = 0;
        long deadline = System.nanoTime() + timeLimit.toNanos();

        for (DatasetTable table : getDatasetTables())
        {
            long secondsLeft = Duration.ofNanos(deadline - System.nanoTime()).toSeconds();
            // A query timeout of zero means no limit
            if (secondsLeft < 1)
            {
                notChecked++;
                continue;
            }

            try
            {
                NullColumns nulls = findNulls(table, (int) secondsLeft);
                participantId += nulls.nullParticipantId();
                sequenceNum += nulls.nullSequenceNum();
                lsid += nulls.nullLsid();
                key += nulls.nullKey();
                thirdKey += nulls.nullThirdKey();
            }
            catch (RuntimeException e)
            {
                // One failure shouldn't discard the other datasets' counts
                LOG.debug("Failed to check {} for null keys", table.storageTableName(), e);
                notChecked++;
            }
        }

        Map<String, Long> counts = new TreeMap<>();
        counts.put(DatasetDomainKind.PARTICIPANTID, participantId);
        counts.put(DatasetDomainKind.SEQUENCENUM, sequenceNum);
        counts.put(DatasetDomainKind.LSID, lsid);
        counts.put(DatasetDomainKind._KEY, key);
        counts.put(THIRD_KEY, thirdKey);
        counts.put(NOT_CHECKED, notChecked);
        return counts;
    }

    private static Iterable<DatasetTable> getDatasetTables()
    {
        // DomainURI is unique only within a project, so group to check each table once
        SQLFragment sql = SQLFragment.unsafe("""
            SELECT StorageTableName, MAX(HasKey) AS HasKey, MAX(KeyColumn) AS KeyColumn FROM (
                SELECT dd.StorageTableName,
                    CASE WHEN ds.KeyPropertyName IS NOT NULL OR ds.UseTimeKeyField = ? THEN 1 ELSE 0 END AS HasKey,
                    CASE WHEN ds.UseTimeKeyField = ? THEN ? ELSE (
                        SELECT MIN(pd.StorageColumnName) FROM exp.PropertyDomain pdom
                            JOIN exp.PropertyDescriptor pd ON pd.PropertyId = pdom.PropertyId
                        WHERE pdom.DomainId = dd.DomainId AND LOWER(pd.Name) = LOWER(ds.KeyPropertyName)
                    ) END AS KeyColumn
                FROM study.Dataset ds
                    JOIN exp.DomainDescriptor dd ON dd.DomainURI = ds.TypeURI
                    JOIN information_schema.tables t ON t.table_schema = dd.StorageSchemaName AND t.table_name = dd.StorageTableName
                WHERE dd.StorageSchemaName = ?
            ) datasets
            GROUP BY StorageTableName
            ORDER BY StorageTableName""", true, true, DatasetDomainKind.DATE, StudySchema.getInstance().getDatasetSchemaName());
        return new SqlSelector(StudySchema.getInstance().getSchema(), sql).getArrayList(DatasetTable.class);
    }

    private static NullColumns findNulls(DatasetTable table, int timeoutSeconds)
    {
        SQLFragment sql = SQLFragment.unsafe("SELECT ");
        appendHasNull(sql, table, DatasetDomainKind.PARTICIPANTID).unsafeAppend(" AS NullParticipantId, ");
        appendHasNull(sql, table, DatasetDomainKind.SEQUENCENUM).unsafeAppend(" AS NullSequenceNum, ");
        appendHasNull(sql, table, DatasetDomainKind.LSID).unsafeAppend(" AS NullLsid, ");
        // _key is always NULL in a dataset without an additional key
        appendHasNull(sql, table, table.hasKey() ? DatasetDomainKind._KEY : null).unsafeAppend(" AS NullKey, ");
        appendHasNull(sql, table, table.keyColumn()).unsafeAppend(" AS NullThirdKey");

        return new SqlSelector(StudySchema.getInstance().getSchema(), sql)
            .setQueryTimeout(timeoutSeconds)
            .getObject(NullColumns.class);
    }

    /** @param storageColumnName null when the dataset has no such column to check */
    private static SQLFragment appendHasNull(SQLFragment sql, DatasetTable table, @Nullable String storageColumnName)
    {
        if (null == storageColumnName)
            return sql.unsafeAppend("0");

        SqlDialect dialect = StudySchema.getInstance().getSqlDialect();
        return sql.unsafeAppend("CASE WHEN EXISTS (SELECT 1 FROM ")
            .appendDottedIdentifiers(StudySchema.getInstance().getDatasetSchemaName(), dialect.makeDatabaseIdentifier(table.storageTableName()))
            .unsafeAppend(" WHERE ").appendIdentifier(PropertyDescriptor.getLegalSelectNameFromStorageName(dialect, storageColumnName))
            .unsafeAppend(" IS NULL) THEN 1 ELSE 0 END");
    }

    public static class TestCase extends Assert
    {
        private final User _user = TestContext.get().getUser();
        private StudyImpl _study;

        @Before
        public void createStudy()
        {
            _study = StudyTestHelper.createStudy(_user, TimepointType.VISIT);
        }

        @After
        public void deleteStudy()
        {
            if (null != _study)
                ContainerManager.delete(_study.getContainer(), _user);
        }

        /** Import rejects most of these nulls, so write to the table directly */
        private void insertRow(DatasetDefinition def, Map<String, Object> values)
        {
            TableInfo table = def.getStorageTableInfo(false);
            SQLFragment sql = SQLFragment.unsafe("INSERT INTO ").append(table);
            SQLFragment.SqlSeparator columnSep = SQLFragment.sep(" (", ", ");
            values.keySet().forEach(name -> sql.append(columnSep.next()).appendIdentifier(table.getColumn(name).getSelectIdentifier()));
            SQLFragment.SqlSeparator valueSep = SQLFragment.sep(") VALUES (", ", ");
            values.values().forEach(value -> sql.append(valueSep.next()).unsafeAppend("?").add(value));
            new SqlExecutor(StudySchema.getInstance().getSchema()).execute(sql.unsafeAppend(")"));
        }

        private void verifyCounts(DatasetDefinition def, Map<String, Object> keyValues, Map<String, String> nullColumnToMetric)
        {
            Map<String, Long> expected = getCounts(TIME_LIMIT);
            Map<String, Object> complete = new HashMap<>(Map.of(DatasetDomainKind.PARTICIPANTID, "S1", DatasetDomainKind.SEQUENCENUM, 1, DatasetDomainKind.LSID, GUID.makeGUID()));
            complete.putAll(keyValues);
            insertRow(def, complete);
            assertEquals(def.getName(), expected, getCounts(TIME_LIMIT));

            nullColumnToMetric.forEach((column, metric) -> {
                // Two rows with nulls count as one dataset
                for (int i = 0; i < 2; i++)
                {
                    Map<String, Object> row = new HashMap<>(complete);
                    row.put(DatasetDomainKind.PARTICIPANTID, column + i);
                    row.put(DatasetDomainKind.LSID, GUID.makeGUID());
                    row.remove(column);
                    insertRow(def, row);
                }
                expected.merge(metric, 1L, Long::sum);
                assertEquals(def.getName() + " " + column, expected, getCounts(TIME_LIMIT));
            });
        }

        @Test
        public void testCounts() throws Exception
        {
            DatasetDefinition noKey = StudyTestHelper.createDataset(_study, _user, null, new DatasetDefinition.Builder("NoKey").setDatasetId(1001));
            verifyCounts(noKey, Map.of(), Map.of(
                DatasetDomainKind.PARTICIPANTID, DatasetDomainKind.PARTICIPANTID,
                DatasetDomainKind.SEQUENCENUM, DatasetDomainKind.SEQUENCENUM,
                DatasetDomainKind.LSID, DatasetDomainKind.LSID));

            // Key name differs in case from the field
            DatasetDefinition fieldKey = StudyTestHelper.createDataset(_study, _user, PropertyType.STRING,
                new DatasetDefinition.Builder("FieldKey").setDatasetId(1002).setKeyPropertyName(StudyTestHelper.KEY_FIELD.toUpperCase()));
            verifyCounts(fieldKey, Map.of(DatasetDomainKind._KEY, "a", StudyTestHelper.KEY_FIELD, "a"),
                Map.of(DatasetDomainKind._KEY, DatasetDomainKind._KEY, StudyTestHelper.KEY_FIELD, THIRD_KEY));

            DatasetDefinition timeKey = StudyTestHelper.createDataset(_study, _user, null,
                new DatasetDefinition.Builder("TimeKey").setDatasetId(1003).setUseTimeKeyField(true));
            verifyCounts(timeKey, Map.of(DatasetDomainKind._KEY, "a", DatasetDomainKind.DATE, new Date()), Map.of(DatasetDomainKind.DATE, THIRD_KEY));
        }

        @Test
        public void testMaintenanceTask()
        {
            new DatasetNullKeyMetric().run(LOG);
            Map<String, Object> result = getLastResult();
            assertTrue(result.toString(), result.get(RUN_TIME) instanceof Date);
            assertTrue(result.toString(), result.keySet().containsAll(getCounts(Duration.ZERO).keySet()));
        }

        @Test
        public void testTimeLimit() throws Exception
        {
            StudyTestHelper.createDataset(_study, _user, null, new DatasetDefinition.Builder("NoKey").setDatasetId(1001));
            Map<String, Long> counts = getCounts(Duration.ZERO);
            assertTrue("Datasets past the time limit should be reported as not checked", counts.get(NOT_CHECKED) > 0);
        }
    }
}
