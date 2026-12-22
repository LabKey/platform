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

import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;
import org.labkey.api.audit.AbstractAuditTypeProvider;
import org.labkey.api.audit.AuditLogService;
import org.labkey.api.audit.SampleTimelineAuditEvent;
import org.labkey.api.collections.CaseInsensitiveHashMap;
import org.labkey.api.data.BatchSize;
import org.labkey.api.data.Container;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.Sort;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TableSelector;
import org.labkey.api.exp.api.ExpSampleType;
import org.labkey.api.exp.api.SampleTypeService;
import org.labkey.api.exp.api.SampleTypeTestHelper;
import org.labkey.api.gwt.client.model.GWTPropertyDescriptor;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.QueryUpdateServiceTestUtil;
import org.labkey.api.security.User;
import org.labkey.api.util.JunitUtil;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.TestContext;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.labkey.api.audit.AbstractAuditTypeProvider.COLUMN_NAME_ROW_ID;
import static org.labkey.api.audit.AuditHandler.USER_PROVIDED_DATA_PREFIX;
import static org.labkey.api.exp.query.ExpMaterialTable.Column.StoredAmount;
import static org.labkey.api.exp.query.ExpMaterialTable.Column.Units;
import static org.labkey.experiment.samples.SampleTimelineAuditProvider.METADATA_COLUMN_NAME;
import static org.labkey.experiment.samples.SampleTimelineAuditProvider.SAMPLE_NAME_COLUMN_NAME;
import static org.labkey.experiment.samples.SampleTimelineAuditProvider.SAMPLE_TYPE_ID_COLUMN_NAME;

/**
 * GH Issue 1640: DetailedAuditLogDataIterator flushes audit events every {@link BatchSize.Kind#ROWS} rows, and each
 * sample's provided amount must stay with that sample across flushes.
 */
public class SampleProvidedAmountAuditTestCase extends Assert
{
    private static final int BATCH_SIZE = 10;
    private static final int ROW_COUNT = 25; // spans three audit batches; the merge's update and insert halves each cross a flush
    private static final String PROVIDED_AMOUNT_KEY = USER_PROVIDED_DATA_PREFIX + StoredAmount.label();

    private static Container _c;
    private static User _user;

    @BeforeClass
    public static void setUp()
    {
        JunitUtil.deleteTestContainer();
        _c = JunitUtil.getTestContainer();
        _user = TestContext.get().getUser();
    }

    @AfterClass
    public static void tearDown()
    {
        JunitUtil.deleteTestContainer();
    }

    @Test
    public void testInsertKeepsProvidedAmountWithRow() throws Exception
    {
        ExpSampleType st = createSampleType("ProvidedAmountInsert");
        Map<String, Integer> expected = new HashMap<>();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 1; i <= ROW_COUNT; i++)
        {
            rows.add(sampleRow("S-" + i, i));
            expected.put("S-" + i, i);
        }

        try (AutoCloseable ignored = BatchSize.override(BatchSize.Kind.ROWS, BATCH_SIZE))
        {
            SampleTypeTestHelper.insert(_c, _user, st, rows);
        }

        assertProvidedAmounts(st, expected);
    }

    @Test
    public void testMergeKeepsProvidedAmountWithRow() throws Exception
    {
        ExpSampleType st = createSampleType("ProvidedAmountMerge");
        int existingCount = ROW_COUNT / 2;
        List<Map<String, Object>> existing = new ArrayList<>();
        for (int i = 1; i <= existingCount; i++)
            existing.add(sampleRow("S-" + i, i));

        SampleTypeTestHelper.insert(_c, _user, st, existing);

        // The first half updates existing samples and the second half inserts new ones, all in one merge
        Map<String, Integer> expected = new HashMap<>();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 1; i <= ROW_COUNT; i++)
        {
            int amount = ROW_COUNT + i;
            rows.add(sampleRow("S-" + i, amount));
            expected.put("S-" + i, amount);
        }

        try (AutoCloseable ignored = BatchSize.override(BatchSize.Kind.ROWS, BATCH_SIZE))
        {
            QueryUpdateServiceTestUtil.merge(SampleTypeTestHelper.getTable(_c, _user, st), _user, _c, rows);
        }

        assertProvidedAmounts(st, expected);
    }

    // GH Issue 1884: an amount re-entered in other units changes no stored field, but its event keeps what was entered
    @Test
    public void testUnchangedAmountKeepsProvidedAmountEvent() throws Exception
    {
        ExpSampleType st = createSampleType("ProvidedAmountUnchanged");
        Object rowId = SampleTypeTestHelper.insert(_c, _user, st, List.of(sampleRow("S-1", 1000))).getFirst().get("RowId");

        SampleTypeTestHelper.update(_c, _user, st, List.of(CaseInsensitiveHashMap.of("RowId", rowId, "name", "S-1", StoredAmount.name(), 1, Units.name(), "mL")));
        QueryUpdateServiceTestUtil.merge(SampleTypeTestHelper.getTable(_c, _user, st), _user, _c, List.of(sampleRow("S-1", 1000)));

        AbstractAuditTypeProvider provider = (AbstractAuditTypeProvider) AuditLogService.get().getAuditProvider(SampleTimelineAuditEvent.EVENT_TYPE);
        SimpleFilter filter = new SimpleFilter(FieldKey.fromParts(SAMPLE_TYPE_ID_COLUMN_NAME), st.getRowId());
        List<String> provided = new TableSelector(provider.createStorageTableInfo(), Collections.singleton(METADATA_COLUMN_NAME), filter, new Sort(COLUMN_NAME_ROW_ID))
            .getArrayList(String.class).stream()
            .map(metadata -> PageFlowUtil.mapFromQueryString(metadata).get(PROVIDED_AMOUNT_KEY))
            .toList();
        assertEquals("Provided amount on each timeline event", List.of("1000 uL", "1 mL", "1000 uL"), provided);
    }

    private static Map<String, Object> sampleRow(String name, int amount)
    {
        return CaseInsensitiveHashMap.of("name", name, StoredAmount.name(), amount, Units.name(), "uL");
    }

    /** Checks the provided amount on each sample's most recent timeline event. */
    private void assertProvidedAmounts(ExpSampleType st, Map<String, Integer> expected)
    {
        AbstractAuditTypeProvider provider = (AbstractAuditTypeProvider) AuditLogService.get().getAuditProvider(SampleTimelineAuditEvent.EVENT_TYPE);
        TableInfo table = provider.createStorageTableInfo();
        SimpleFilter filter = new SimpleFilter(FieldKey.fromParts(SAMPLE_TYPE_ID_COLUMN_NAME), st.getRowId());

        Map<String, String> latestMetadata = new HashMap<>();
        new TableSelector(table, PageFlowUtil.set(COLUMN_NAME_ROW_ID, SAMPLE_NAME_COLUMN_NAME, METADATA_COLUMN_NAME), filter, new Sort(COLUMN_NAME_ROW_ID))
            .forEach(rs -> latestMetadata.put(rs.getString(SAMPLE_NAME_COLUMN_NAME), rs.getString(METADATA_COLUMN_NAME)));

        assertEquals("Timeline event count", expected.size(), latestMetadata.size());
        for (Map.Entry<String, Integer> entry : expected.entrySet())
        {
            String sampleName = entry.getKey();
            String metadata = latestMetadata.get(sampleName);
            assertNotNull("No timeline metadata for " + sampleName, metadata);

            String provided = PageFlowUtil.mapFromQueryString(metadata).get(PROVIDED_AMOUNT_KEY);
            assertNotNull("No provided amount for " + sampleName + ": " + metadata, provided);

            String[] parts = provided.split(" ");
            assertEquals("Provided amount for " + sampleName, entry.getValue(), Double.parseDouble(parts[0]), 0.0);
            assertEquals("Provided units for " + sampleName, "uL", parts[1]);
        }
    }

    private ExpSampleType createSampleType(String name) throws Exception
    {
        List<GWTPropertyDescriptor> props = List.of(SampleTypeTestHelper.nameProperty());
        return SampleTypeService.get().createSampleType(_c, _user, name, null, props, Collections.emptyList(), -1, -1, -1, -1, null, null, null, null, null, "mL");
    }
}
