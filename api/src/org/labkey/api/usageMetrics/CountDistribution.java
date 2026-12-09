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
package org.labkey.api.usageMetrics;

import org.jetbrains.annotations.NotNull;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.data.CoreSchema;
import org.labkey.api.data.DbSchema;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SqlSelector;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.LongSummaryStatistics;
import java.util.Map;

/**
 * Spread of per-group counts, such as fields per domain or statuses per container, for a size usage metric.
 * Avg is rounded to one decimal. Min, max and avg are 0 when there are no groups.
 * @param groups how many groups had a count
 */
public record CountDistribution(long groups, @NotNull Number min, @NotNull Number max, @NotNull Number avg)
{
    /** @param countsSql one row per group, with its count in column n */
    public static CountDistribution get(DbSchema schema, SQLFragment countsSql)
    {
        return getAll(schema, Map.of("counts", countsSql)).get("counts");
    }

    /** Computes every distribution in one statement. */
    public static Map<String, CountDistribution> getAll(DbSchema schema, Map<String, SQLFragment> countsByName)
    {
        List<String> names = new ArrayList<>(countsByName.keySet());
        List<SQLFragment> stats = new ArrayList<>();
        for (int i = 0; i < names.size(); i++)
        {
            stats.add(new SQLFragment().LP().SELECT()
                    .unsafeAppend("COUNT(*)").AS().appendIdentifier("groups" + i).COMMA()
                    .unsafeAppend(" MIN(x.n)").AS().appendIdentifier("min" + i).COMMA()
                    .unsafeAppend(" MAX(x.n)").AS().appendIdentifier("max" + i).COMMA()
                    .unsafeAppend(" ROUND(AVG(x.n), 1)").AS().appendIdentifier("avg" + i)
                    .FROM().LP().append(countsByName.get(names.get(i))).RP().unsafeAppend(" x").RP().SP().appendIdentifier("d" + i));
        }
        Map<String, Object> row = new SqlSelector(schema, new SQLFragment().SELECT().unsafeAppend("*").FROM().append(stats, " CROSS JOIN ")).getMap();

        Map<String, CountDistribution> result = new LinkedHashMap<>();
        for (int i = 0; i < names.size(); i++)
        {
            result.put(names.get(i), new CountDistribution(((Number) row.get("groups" + i)).longValue(),
                    orZero(row.get("min" + i)), orZero(row.get("max" + i)), orZero(row.get("avg" + i))));
        }
        return result;
    }

    /** For counts computed in Java, one per group; rounds avg as Postgres does. */
    public static CountDistribution of(Collection<? extends Number> counts)
    {
        if (counts.isEmpty())
            return new CountDistribution(0, 0, 0, 0);
        LongSummaryStatistics stats = counts.stream().mapToLong(Number::longValue).summaryStatistics();
        BigDecimal avg = BigDecimal.valueOf(stats.getSum()).divide(BigDecimal.valueOf(stats.getCount()), 1, RoundingMode.HALF_UP);
        return new CountDistribution(stats.getCount(), stats.getMin(), stats.getMax(), avg);
    }

    private static Number orZero(Object value)
    {
        return value == null ? 0 : (Number) value;
    }

    /** min, max and avg */
    public Map<String, Object> toMap()
    {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("min", min);
        map.put("max", max);
        map.put("avg", avg);
        return map;
    }

    public static class TestCase extends Assert
    {
        @Test
        public void testGetAll()
        {
            Map<String, SQLFragment> counts = new LinkedHashMap<>();
            counts.put("some", SQLFragment.unsafe("SELECT n FROM (VALUES (1), (2), (2)) AS v(n)"));
            counts.put("none", SQLFragment.unsafe("SELECT 1 AS n WHERE 1 = 0"));
            Map<String, CountDistribution> distributions = getAll(CoreSchema.getInstance().getSchema(), counts);

            CountDistribution some = distributions.get("some");
            assertEquals(3, some.groups());
            assertEquals(1, some.min().longValue());
            assertEquals(2, some.max().longValue());
            assertEquals(new BigDecimal("1.7"), some.avg());

            assertEquals(new CountDistribution(0, 0, 0, 0), distributions.get("none"));
            assertEquals(Map.of("min", 0, "max", 0, "avg", 0), distributions.get("none").toMap());
            assertEquals(some, get(CoreSchema.getInstance().getSchema(), counts.get("some")));
        }

        @Test
        public void testOf()
        {
            assertEquals(new CountDistribution(3, 1L, 2L, new BigDecimal("1.7")), of(List.of(2L, 1L, 2L)));
            assertEquals(new BigDecimal("1.3"), of(List.of(1, 1, 1, 2)).avg());
            assertEquals(new CountDistribution(0, 0, 0, 0), of(List.of()));
        }
    }
}
