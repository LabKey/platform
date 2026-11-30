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
package org.labkey.api.util;

import org.jetbrains.annotations.Nullable;
import org.junit.Assert;
import org.junit.Test;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Objects;

public class ValueUtil
{
    private ValueUtil()
    {
    }

    /** Whether a stored value and a submitted one are the same, ignoring numeric type, Date subclass, and collection order */
    public static boolean valuesEqual(@Nullable Object stored, @Nullable Object submitted)
    {
        if (Objects.equals(stored, submitted))
            return true;
        if (stored == null || submitted == null)
            return false;
        if (stored instanceof Date a && submitted instanceof Date b)
            return a.getTime() == b.getTime();
        if (stored instanceof Number a && submitted instanceof Number b)
        {
            if (!(a instanceof BigDecimal || b instanceof BigDecimal) && (isFloatingPoint(a) || isFloatingPoint(b)))
                return a.doubleValue() == b.doubleValue();
            // Doubles can't distinguish longs above 2^53
            return new BigDecimal(a.toString()).compareTo(new BigDecimal(b.toString())) == 0;
        }
        if (stored instanceof Collection<?> a && submitted instanceof Collection<?> b)
        {
            List<Object> remaining = new ArrayList<>(a);
            for (Object s : b)
            {
                boolean found = false;
                for (int i = 0; i < remaining.size(); i++)
                {
                    if (valuesEqual(remaining.get(i), s))
                    {
                        remaining.remove(i);
                        found = true;
                        break;
                    }
                }
                if (!found)
                    return false;
            }
            return remaining.isEmpty();
        }
        return false;
    }

    private static boolean isFloatingPoint(Number n)
    {
        return n instanceof Double || n instanceof Float;
    }

    public static class TestCase extends Assert
    {
        private record Case(String name, Object stored, Object submitted, boolean equal) {}

        @Test
        public void testValuesEqual()
        {
            long big = (1L << 53) + 1;
            Date now = new Date();
            for (Case c : List.of(
                new Case("both null", null, null, true),
                new Case("one null", null, 1, false),
                new Case("Integer vs Long", 5, 5L, true),
                new Case("Integer vs different Long", 5, 6L, false),
                new Case("Double vs BigDecimal", 1.5, new BigDecimal("1.50"), true),
                new Case("Float vs Double", 0.5f, 0.5, true),
                new Case("Integer vs Double", 2, 2.0, true),
                new Case("longs above 2^53 differing by 1", big, big + 1, false),
                new Case("Long vs BigDecimal above 2^53", big, new BigDecimal(big), true),
                new Case("Timestamp vs Date", new Timestamp(now.getTime()), now, true),
                new Case("Dates differing by 1ms", new Date(now.getTime() + 1), now, false),
                new Case("reordered list", List.of(1, 2, 2), List.of(2, 1, 2L), true),
                new Case("list with different duplicates", List.of(1, 1, 2), List.of(1, 2, 2), false),
                new Case("list of different size", List.of(1, 2), List.of(1, 2, 3), false),
                new Case("String vs Integer", "1", 1, false)))
            {
                assertEquals(c.name(), c.equal(), valuesEqual(c.stored(), c.submitted()));
                assertEquals(c.name() + " (reversed)", c.equal(), valuesEqual(c.submitted(), c.stored()));
            }
        }
    }
}
