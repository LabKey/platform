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
package org.labkey.api.data;

import org.jetbrains.annotations.NotNull;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;
import org.labkey.api.util.JunitUtil;
import org.labkey.api.util.TestContext;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Map;

/**
 * Database row locks held until the current transaction ends, for code that reads and then writes based on what it
 * read (a count, a running total) and must not interleave with another transaction doing the same.
 */
public final class RowLocks
{
    private RowLocks()
    {
    }

    /**
     * Locks the rows in primary key order, so callers that lock overlapping rows can't deadlock each other. NO KEY
     * UPDATE, not UPDATE: the latter conflicts with the locks that child-row inserts take through their foreign key,
     * and deadlocks two transactions that each inserted children before locking the parent (GH Issue 1879). Assumes
     * READ COMMITTED, so later statements see what a transaction committed while this one waited; under REPEATABLE READ
     * a lock that waited throws a serialization failure instead.
     * @return how many of the rows exist and were locked, so a caller can detect one deleted concurrently
     */
    public static int lockForNoKeyUpdate(@NotNull TableInfo table, @NotNull Collection<?> pkValues)
    {
        if (pkValues.isEmpty())
            return 0;

        DbScope scope = table.getSchema().getScope();
        if (!scope.isTransactionActive())
            throw new IllegalStateException("Outside a transaction the lock is released as soon as the statement ends");

        List<ColumnInfo> pkColumns = table.getPkColumns();
        if (pkColumns.size() != 1)
            throw new IllegalArgumentException(table.getName() + " must have a single-column primary key");
        SQLFragment pk = new SQLFragment().unsafeAppend("t.").appendIdentifier(pkColumns.getFirst().getSelectIdentifier());

        SQLFragment sql = new SQLFragment().SELECT().append(pk).FROM().append(table, "t")
                .WHERE().appendInClause(pk, pkValues, scope.getSqlDialect())
                .ORDER_BY().append(pk).unsafeAppend(" FOR NO KEY UPDATE");
        int[] locked = new int[1];
        new SqlSelector(scope, sql).forEach(_ -> locked[0]++);
        return locked[0];
    }

    public static class TestCase extends Assert
    {
        // query_canceled: a blocked lock ends this way without being logged as a server error, unlike lock_timeout
        private static final String QUERY_CANCELED = "57014";
        private static final List<Integer> ROW_IDS = new ArrayList<>();

        private static TableInfo getTable()
        {
            return TestSchema.getInstance().getTableInfoTestTable();
        }

        private static DbScope getScope()
        {
            return getTable().getSchema().getScope();
        }

        @BeforeClass
        public static void insertRows()
        {
            for (int i = 0; i < 2; i++)
            {
                Map<String, Object> row = Table.insert(TestContext.get().getUser(), getTable(), Map.of(
                        "Container", JunitUtil.getTestContainer().getId(),
                        "IntNotNull", i,
                        "DatetimeNotNull", new Date(),
                        "BitNotNull", false));
                ROW_IDS.add(((Number) row.get("RowId")).intValue());
            }
        }

        @AfterClass
        public static void deleteRows()
        {
            for (Integer rowId : ROW_IDS)
                Table.delete(getTable(), rowId);
            ROW_IDS.clear();
        }

        /** In a new transaction, locks the rows and reports whether it had to wait on a lock held by this thread. */
        private static boolean lockWaitsInOtherTransaction(Collection<?> pkValues) throws Exception
        {
            boolean[] waited = new boolean[1];
            JunitUtil.runOnNewThread("RowLocks", () -> {
                try (DbScope.Transaction ignored = getScope().ensureTransaction())
                {
                    new SqlExecutor(getScope()).execute(SQLFragment.unsafe("SET LOCAL statement_timeout = '1s'"));
                    try
                    {
                        lockForNoKeyUpdate(getTable(), pkValues);
                    }
                    catch (RuntimeException e)
                    {
                        if (!JunitUtil.hasCause(e, t -> t instanceof SQLException x && QUERY_CANCELED.equals(x.getSQLState())))
                            throw e;
                        waited[0] = true;
                    }
                }
            });
            return waited[0];
        }

        /** The lock a child-row insert's foreign key check takes on its parent row */
        private static void lockForKeyShare(int rowId)
        {
            new SqlSelector(getScope(), new SQLFragment().SELECT().unsafeAppend("RowId").FROM().append(getTable())
                    .WHERE().unsafeAppend("RowId = ").appendValue(rowId).unsafeAppend(" FOR KEY SHARE")).forEach(_ -> {});
        }

        @Test
        public void testWhatTheLockWaitsOn() throws Exception
        {
            record Case(String description, Runnable holdLock, boolean waits) {}

            for (Case c : List.of(
                    new Case("a child insert's foreign key check", () -> lockForKeyShare(ROW_IDS.getFirst()), false),
                    new Case("another lockForNoKeyUpdate", () -> lockForNoKeyUpdate(getTable(), List.of(ROW_IDS.getFirst())), true)))
            {
                try (DbScope.Transaction ignored = getScope().ensureTransaction())
                {
                    c.holdLock().run();
                    assertEquals(c.description(), c.waits(), lockWaitsInOtherTransaction(ROW_IDS));
                }
            }
        }

        @Test
        public void testLocksOnlyTheGivenRows() throws Exception
        {
            try (DbScope.Transaction ignored = getScope().ensureTransaction())
            {
                // a missing row is skipped, and the count says so
                assertEquals(1, lockForNoKeyUpdate(getTable(), List.of(ROW_IDS.getFirst(), -1)));
                assertFalse(lockWaitsInOtherTransaction(List.of(ROW_IDS.getLast())));
            }
        }

        @Test
        public void testRequiresTransaction()
        {
            assertThrows(IllegalStateException.class, () -> lockForNoKeyUpdate(getTable(), ROW_IDS));
            assertEquals(0, lockForNoKeyUpdate(getTable(), List.of()));
        }
    }
}
