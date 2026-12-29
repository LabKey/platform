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
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.After;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.admin.sitevalidation.SiteValidationProvider;
import org.labkey.api.admin.sitevalidation.SiteValidationProviderFactory;
import org.labkey.api.admin.sitevalidation.SiteValidationResult;
import org.labkey.api.admin.sitevalidation.SiteValidationResultList;
import org.labkey.api.data.ColumnInfo;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.DbSchema;
import org.labkey.api.data.RequestCancellation;
import org.labkey.api.data.RuntimeSQLException;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SqlExecutor;
import org.labkey.api.data.SqlSelector;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.dialect.SqlDialect;
import org.labkey.api.exp.PropertyType;
import org.labkey.api.exp.property.Domain;
import org.labkey.api.query.BatchValidationException;
import org.labkey.api.query.QueryUpdateService;
import org.labkey.api.security.User;
import org.labkey.api.study.Dataset;
import org.labkey.api.study.TimepointType;
import org.labkey.api.util.ExceptionUtil;
import org.labkey.api.util.StringUtilsLabKey;
import org.labkey.api.util.TestContext;
import org.labkey.api.util.logging.LogHelper;
import org.labkey.api.view.ActionURL;
import org.labkey.study.StudySchema;
import org.labkey.study.controllers.StudyController;
import org.labkey.study.model.DatasetDefinition;
import org.labkey.study.model.DatasetDomainKind;
import org.labkey.study.model.StudyImpl;
import org.labkey.study.model.StudyManager;
import org.labkey.study.model.StudyTestHelper;
import org.labkey.study.query.StudyQuerySchema;
import org.springframework.jdbc.UncategorizedSQLException;

import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Finds dataset rows that share a participant, visit, and additional key. The unique indexes compare the key's text
 * (_key and LSID), which can differ for equal values, so this compares the key field itself.
 */
public class DatasetDuplicateKeyValidatorFactory implements SiteValidationProviderFactory
{
    private static final Logger LOG = LogHelper.getLogger(DatasetDuplicateKeyValidatorFactory.class, "Dataset duplicate key validation");
    private static final int QUERY_TIMEOUT_SECONDS = 60;

    @Override
    public String getName()
    {
        return "Dataset Duplicate Key Validator";
    }

    @Override
    public String getDescription()
    {
        return "Report study dataset rows that have the same participant, visit, and additional key";
    }

    @Override
    public SiteValidationProvider getSiteValidationProvider()
    {
        return new SiteValidationProvider()
        {
            @Override
            public SiteValidationProviderFactory getFactory()
            {
                return DatasetDuplicateKeyValidatorFactory.this;
            }

            @Override
            public @Nullable SiteValidationResultList runValidation(Container c, User u)
            {
                StudyImpl study = StudyManager.getInstance().getStudy(c);
                return null == study ? null : validate(study);
            }
        };
    }

    /** @param extraRows rows beyond the first for each duplicated key */
    private record Duplicates(long duplicateKeys, long extraRows) {}

    /** Shared datasets are checked only in the project that defines them, covering the rows of every folder */
    private static @Nullable SiteValidationResultList validate(StudyImpl study)
    {
        SiteValidationResultList results = new SiteValidationResultList();
        for (DatasetDefinition def : StudyManager.getInstance().getDatasetDefinitionsLocal(study))
        {
            ActionURL url = new ActionURL(StudyController.DatasetAction.class, study.getContainer()).addParameter(Dataset.DATASET_KEY, def.getDatasetId());
            String prefix = "Dataset \"" + def.getName() + "\" ";
            long start = System.nanoTime();
            try
            {
                TableInfo table = def.getStorageTableInfo(false);
                if (null == table)
                    continue;

                List<ColumnInfo> keyColumns = getKeyColumns(def, table);
                if (null == keyColumns)
                {
                    results.addWarn(prefix + "was not checked: its additional key field \"" + def.getKeyPropertyName() + "\" does not exist.", url);
                    continue;
                }

                Duplicates duplicates = findDuplicates(table, keyColumns);
                if (duplicates.duplicateKeys() > 0)
                {
                    results.addError(prefix + "has " + StringUtilsLabKey.pluralize(duplicates.duplicateKeys(), "duplicated key") + " with "
                        + StringUtilsLabKey.pluralize(duplicates.extraRows(), "extra row") + ". Rows should be unique by " + describeKey(def) + ".", url);
                }
            }
            catch (RuntimeException e)
            {
                Duration elapsed = Duration.ofNanos(System.nanoTime() - start);
                if (isRunStopped(e, elapsed))
                    throw e;
                if (hasSQLException(e, SqlDialect::isCancelException))
                {
                    results.addWarn(prefix + "was not checked: the query took longer than " + QUERY_TIMEOUT_SECONDS + " seconds.", url);
                }
                else
                {
                    LOG.warn("Failed to check dataset {} in {} for duplicate keys", def.getDatasetId(), study.getContainer().getPath(), e);
                    results.addWarn(prefix + "was not checked: an unexpected error occurred. See the server log for details.", url);
                }
            }
        }
        return results.nullIfEmpty();
    }

    /** @return the storage columns that identify a row, or null if the additional key field is missing */
    private static @Nullable List<ColumnInfo> getKeyColumns(DatasetDefinition def, TableInfo table)
    {
        List<ColumnInfo> columns = new ArrayList<>();
        // Present only in datasets defined by a shared study
        ColumnInfo container = table.getColumn(DatasetDomainKind.CONTAINER);
        if (null != container)
            columns.add(container);
        columns.add(table.getColumn(DatasetDomainKind.PARTICIPANTID));

        if (!def.isDemographicData())
        {
            columns.add(table.getColumn(DatasetDomainKind.SEQUENCENUM));
            if (def.getUseTimeKeyField())
            {
                columns.add(table.getColumn(DatasetDomainKind.DATE));
            }
            else if (null != def.getKeyPropertyName())
            {
                ColumnInfo keyColumn = table.getColumn(def.getKeyPropertyName());
                if (null == keyColumn)
                    return null;
                // Leaves out the missing-value indicator, so all missing keys collide even though import gives each indicator its own _key and LSID
                columns.add(keyColumn);
            }
        }
        return columns;
    }

    private static Duplicates findDuplicates(TableInfo table, List<ColumnInfo> keyColumns)
    {
        SQLFragment sql = SQLFragment.unsafe("SELECT COUNT(*) AS DuplicateKeys, COALESCE(SUM(KeyRows - 1), 0) AS ExtraRows FROM (SELECT COUNT(*) AS KeyRows FROM ")
            .append(table, "ds");
        SQLFragment.SqlSeparator sep = SQLFragment.sep(" GROUP BY ", ", ");
        for (ColumnInfo column : keyColumns)
            sql.append(sep.next()).append(column.getValueSql("ds"));
        sql.unsafeAppend(" HAVING COUNT(*) > 1) dups");

        return new SqlSelector(StudySchema.getInstance().getSchema(), sql)
            .setQueryTimeout(QUERY_TIMEOUT_SECONDS)
            .getObject(Duplicates.class);
    }

    private static @NotNull String describeKey(DatasetDefinition def)
    {
        String subject = def.getStudy().getSubjectColumnName();
        if (def.isDemographicData())
            return subject;
        String visit = subject + " and " + (def.getStudy().getTimepointType().isVisitBased() ? "visit" : "date");
        if (def.getUseTimeKeyField())
            return visit + ", including time";
        return null == def.getKeyPropertyName() ? visit : visit + " and " + def.getKeyPropertyName();
    }

    /** @return true if the whole validation run is being stopped, rather than one dataset's check failing or timing out */
    private static boolean isRunStopped(RuntimeException e, Duration elapsed)
    {
        if (null != RequestCancellation.getSource(Thread.currentThread()) || hasSQLException(e, SqlDialect::isConnectionLostException))
            return true;
        // Canceling a pipeline job cancels its queries without setting a RequestCancellation source, so only elapsed time tells it from a timeout
        return hasSQLException(e, SqlDialect::isCancelException) && elapsed.toSeconds() < QUERY_TIMEOUT_SECONDS;
    }

    private static boolean hasSQLException(RuntimeException e, Predicate<SQLException> predicate)
    {
        // RuntimeSQLException.getCause() skips its SQLException, but ExceptionUtil.getCause() doesn't
        for (Throwable t = e; t != null; t = ExceptionUtil.getCause(t))
        {
            if (t instanceof SQLException se && predicate.test(se))
                return true;
        }
        return false;
    }

    public static class TestCase extends Assert
    {
        private final User _user = TestContext.get().getUser();
        private final List<Container> _containers = new ArrayList<>();
        private int _datasetId = 1000;

        @After
        public void deleteContainers()
        {
            _containers.forEach(c -> ContainerManager.delete(c, _user));
        }

        private StudyImpl createStudy(TimepointType type)
        {
            StudyImpl study = StudyTestHelper.createStudy(_user, type);
            _containers.add(study.getContainer());
            return study;
        }

        private DatasetDefinition.Builder builder(String name)
        {
            return new DatasetDefinition.Builder(name).setDatasetId(++_datasetId);
        }

        private void insert(DatasetDefinition def, String ptid, Object timepoint, @Nullable Object keyValue) throws Exception
        {
            StudyImpl study = def.getStudy();
            TableInfo table = Objects.requireNonNull(StudyQuerySchema.createSchema(study, _user).getTable(def.getName()));
            Map<String, Object> row = new HashMap<>();
            row.put(study.getSubjectColumnName(), ptid);
            row.put(study.getTimepointType().isVisitBased() ? DatasetDomainKind.SEQUENCENUM : DatasetDomainKind.DATE, timepoint);
            row.put(StudyTestHelper.KEY_FIELD, keyValue);
            QueryUpdateService qus = Objects.requireNonNull(table.getUpdateService());
            BatchValidationException errors = new BatchValidationException();
            qus.insertRows(_user, study.getContainer(), List.of(row), errors, null, null);
            if (errors.hasErrors())
                throw errors;
        }

        /** Changes the key text the unique indexes compare, but not the key itself, so the same rows can be inserted again */
        private void changeKeyText(DatasetDefinition def)
        {
            new SqlExecutor(StudySchema.getInstance().getSchema()).execute(SQLFragment.unsafe("UPDATE ")
                .append(def.getStorageTableInfo(false)).unsafeAppend(" SET _key = COALESCE(_key, '') || '.000', lsid = lsid || '.000'"));
        }

        private List<String> getMessages(StudyImpl study)
        {
            SiteValidationResultList results = new DatasetDuplicateKeyValidatorFactory().getSiteValidationProvider().runValidation(study.getContainer(), _user);
            return null == results ? List.of() : results.getResults().stream().map(r -> r.getLevel() + " " + r.getMessage()).toList();
        }

        private void assertOneDuplicate(DatasetDefinition def, String expectedKey)
        {
            assertEquals(def.getName(), List.of(SiteValidationResult.Level.ERROR + " Dataset &quot;" + def.getName()
                + "&quot; has 1 duplicated key with 1 extra row. Rows should be unique by " + expectedKey + "."), getMessages(def.getStudy()));
        }

        private void verifyDuplicates(DatasetDefinition def, Object timepoint, @Nullable Object keyValue, @Nullable Object otherValue, String expectedKey) throws Exception
        {
            insert(def, "S1", timepoint, keyValue);
            insert(def, "S2", timepoint, keyValue);
            if (null != otherValue)
                insert(def, "S1", timepoint, otherValue);
            assertEquals(def.getName(), List.of(), getMessages(def.getStudy()));

            changeKeyText(def);
            insert(def, "S1", timepoint, keyValue);
            assertOneDuplicate(def, expectedKey);

            // Leave the study clean for the next dataset
            def.deleteRows((Date) null);
        }

        @Test
        public void testVisitBased() throws Exception
        {
            StudyImpl study = createStudy(TimepointType.VISIT);
            String expectedKey = "SubjectID and visit and " + StudyTestHelper.KEY_FIELD;
            record Case(PropertyType type, Object value, Object otherValue) {}
            for (Case c : List.of(
                new Case(PropertyType.DATE_TIME, "2026-10-29 17:39", "2026-10-29 17:40"),
                new Case(PropertyType.DATE, "2026-10-29", "2026-10-30"),
                new Case(PropertyType.TIME, "17:39", "17:40"),
                new Case(PropertyType.DOUBLE, 1.0, 1.5),
                new Case(PropertyType.DECIMAL, "1.5", "1.25"),
                new Case(PropertyType.INTEGER, 1, 2),
                new Case(PropertyType.STRING, "a", "b")))
            {
                DatasetDefinition def = StudyTestHelper.createDataset(study, _user, c.type(), builder("Key" + c.type().getXarName()).setKeyPropertyName(StudyTestHelper.KEY_FIELD));
                verifyDuplicates(def, 1, c.value(), c.otherValue(), expectedKey);
            }

            DatasetDefinition nullKey = StudyTestHelper.createDataset(study, _user, PropertyType.DATE_TIME, builder("NullKey").setKeyPropertyName(StudyTestHelper.KEY_FIELD));
            verifyDuplicates(nullKey, 1, null, "2026-10-29", expectedKey);

            DatasetDefinition noKey = StudyTestHelper.createDataset(study, _user, PropertyType.INTEGER, builder("NoKey"));
            verifyDuplicates(noKey, 1, 1, null, "SubjectID and visit");

            DatasetDefinition demographic = StudyTestHelper.createDataset(study, _user, PropertyType.INTEGER, builder("Demographic").setDemographicData(true));
            insert(demographic, "S1", 1, 1);
            insert(demographic, "S2", 2, 1);
            assertEquals(List.of(), getMessages(study));
            // Insert rejects a second demographic row for a participant, whatever its key text
            new SqlExecutor(StudySchema.getInstance().getSchema()).execute(SQLFragment.unsafe("UPDATE ")
                .append(demographic.getStorageTableInfo(false)).unsafeAppend(" SET participantid = 'S1'"));
            assertOneDuplicate(demographic, "SubjectID");
        }

        @Test
        public void testTimeKey() throws Exception
        {
            DatasetDefinition def = StudyTestHelper.createDataset(createStudy(TimepointType.DATE), _user, PropertyType.INTEGER, builder("TimeKey").setUseTimeKeyField(true));
            insert(def, "S1", "2026-10-29 17:40", 1);
            verifyDuplicates(def, "2026-10-29 17:39", 1, null, "SubjectID and date, including time");
        }

        @Test
        public void testMissingValuesCollide() throws Exception
        {
            StudyImpl study = createStudy(TimepointType.VISIT);
            DatasetDefinition def = StudyTestHelper.createDataset(study, _user, PropertyType.STRING, builder("MissingValues").setKeyPropertyName(StudyTestHelper.KEY_FIELD));
            Domain domain = Objects.requireNonNull(def.getDomain(true));
            domain.getPropertyByName(StudyTestHelper.KEY_FIELD).setMvEnabled(true);
            domain.save(_user);

            insert(def, "S1", 1, "a");
            insert(def, "S1", 1, "Q");
            assertEquals(List.of(), getMessages(study));
            insert(def, "S1", 1, "N");
            assertOneDuplicate(def, "SubjectID and visit and " + StudyTestHelper.KEY_FIELD);
            insert(def, "S1", 1, null);
            List<String> messages = getMessages(study);
            assertEquals(1, messages.size());
            assertTrue(messages.getFirst(), messages.getFirst().contains("1 duplicated key with 2 extra rows"));
        }

        @Test
        public void testMissingKeyField() throws Exception
        {
            StudyImpl study = createStudy(TimepointType.VISIT);
            StudyTestHelper.createDataset(study, _user, null, builder("MissingKey").setKeyPropertyName(StudyTestHelper.KEY_FIELD));
            assertEquals(List.of(SiteValidationResult.Level.WARN + " Dataset &quot;MissingKey&quot; was not checked: its additional key field &quot;"
                + StudyTestHelper.KEY_FIELD + "&quot; does not exist."), getMessages(study));
        }

        private void renameStorageTable(String from, String to)
        {
            DbSchema schema = StudySchema.getInstance().getDatasetSchema();
            new SqlExecutor(schema).execute(SQLFragment.unsafe("ALTER TABLE ").appendDottedIdentifiers(schema.getName(), from).unsafeAppend(" RENAME TO ").appendIdentifier(to));
            for (String name : List.of(from, to))
                schema.getScope().invalidateTable(schema.getName(), name, schema.getType());
        }

        @Test
        public void testMissingStorageTable() throws Exception
        {
            StudyImpl study = createStudy(TimepointType.VISIT);
            DatasetDefinition broken = StudyTestHelper.createDataset(study, _user, null, builder("Broken"));
            StudyTestHelper.createDataset(study, _user, null, builder("MissingKey").setKeyPropertyName(StudyTestHelper.KEY_FIELD));
            String storageName = broken.getStorageTableInfo(false).getName();
            String movedName = storageName + "_moved";
            renameStorageTable(storageName, movedName);
            try
            {
                List<String> messages = getMessages(study);
                assertEquals("Validation should continue past the broken dataset", 2, messages.size());
                assertTrue(messages.toString(), messages.stream().anyMatch(m -> m.contains("Broken") && m.contains("an unexpected error occurred")));
            }
            finally
            {
                renameStorageTable(movedName, storageName);
            }
        }

        @Test
        public void testRunStopped()
        {
            record Case(String sqlState, int seconds, boolean expected) {}
            for (Case c : List.of(
                new Case("57014", 5, true), // Canceled by something other than our timeout
                new Case("57014", QUERY_TIMEOUT_SECONDS, false),
                new Case("57P01", 5, true), // Backend terminated
                new Case("42P01", 5, false))) // Undefined table
            {
                SQLException sqlx = new SQLException("test", c.sqlState());
                for (RuntimeException e : List.of(new RuntimeSQLException(sqlx), new UncategorizedSQLException("test", null, sqlx)))
                    assertEquals(c + " " + e.getClass().getSimpleName(), c.expected(), isRunStopped(e, Duration.ofSeconds(c.seconds())));
            }
        }
    }
}
