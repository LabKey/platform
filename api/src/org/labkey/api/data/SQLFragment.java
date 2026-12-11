/*
 * Copyright (c) 2008-2026 LabKey Corporation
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

import com.google.errorprone.annotations.CompileTimeConstant;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.data.dialect.SqlDialect;
import org.labkey.api.ontology.Quantity;
import org.labkey.api.query.AliasManager;
import org.labkey.api.query.FieldKey;
import org.labkey.api.util.GUID;
import org.labkey.api.util.JunitUtil;
import org.labkey.api.util.Pair;
import org.labkey.api.util.StringUtilsLabKey;
import org.labkey.api.util.logging.LogHelper;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.labkey.api.query.ExprColumn.STR_TABLE_ALIAS;

/// A composable SQL builder that pairs SQL text with its JDBC parameter values, ensuring
/// they travel together through query construction. Implements [Appendable] and
/// [CharSequence] for fluent assembly of SQL statements.
///
/// Provides type-safe `appendValue()` methods for inlining literals of common
/// types (integers, strings, dates, GUIDs, etc.) and `add()` methods for binding
/// JDBC `?` parameters. Fragments can be composed via `append(SQLFragment)` to
/// merge both SQL text and parameter lists.
///
/// Supports Common Table Expressions (CTEs) through
/// [#addCommonTableExpressionRef(SqlDialect, Object, String, SQLFragment)], which
/// manages deduplication, token substitution, and correct ordering of WITH clauses
/// across nested and combined fragments.
///
/// Enforces basic SQL injection safeguards by rejecting unmatched quotes and
/// semicolons in appended text.
///
/// Use `unsafeAppend()` for compile-time constant SQL and `appendValue()` for values.
/// Keyword methods such as `SELECT()` and `LEFT_OUTER_JOIN()` add a space before when needed
/// and one after; punctuation methods (`LP()`, `RP()`, `COMMA()`, `DOT()`, `SP()`, `NL()`) append exactly one character.
/// ```java
/// SQLFragment sql = new SQLFragment()
///     .SELECT().unsafeAppend("RowId, Name").NL()
///     .FROM().append(table, "t").NL()
///     .WHERE().unsafeAppend("Container = ").appendValue(container)
///         .AND().unsafeAppend("Status").IN().LP().appendValue("A").COMMA().appendValue("B").RP().NL()
///     .ORDER_BY().unsafeAppend("Name");
/// ```
public class SQLFragment
{
    private static final Logger LOG = LogHelper.getLogger(SQLFragment.class, "SQL generated with errors");

    private String sql;
    private StringBuilder sb = null;
    private List<Object> params;          // TODO: Should be List<?>
    private boolean hasError = false;

    // A syntax error on every dialect, in case the SQL escapes hasError() via a string round trip; spaced so no dialect lexes it as one operator or a comment
    private static final String ERROR_MARKER = "< < < ERROR: generated with errors > > >";

    private final List<Object> tempTokens = new ArrayList<>();      // Hold refs to ensure they're not GC'd

    // use ordered map to make sql generation more deterministic (see collectCommonTableExpressions())
    private LinkedHashMap<Object,CTE> commonTableExpressionsMap = null;

    private static class CTE
    {
        CTE(@NotNull SqlDialect dialect, @NotNull String name)
        {
            this.dialect = dialect;
            this.preferredName = name;
            tokens.add("/*$*/" + GUID.makeGUID() + ":" + name + "/*$*/");
        }

        CTE(@NotNull SqlDialect dialect, @NotNull String name, SQLFragment sqlf, boolean recursive)
        {
            this(dialect, name);
            this.sqlf = sqlf;
            this.recursive = recursive;
        }

        CTE(CTE from)
        {
            this.dialect = from.dialect;
            this.preferredName = from.preferredName;
            this.tokens.addAll(from.tokens);
            this.sqlf = from.sqlf;
            this.recursive = from.recursive;
            this.materialized = from.materialized;
        }

        public CTE copy(boolean deep)
        {
            CTE copy = new CTE(this);
            if (deep)
                copy.sqlf = new SQLFragment().append(copy.sqlf);
            return copy;
        }

        private String token()
        {
            return  tokens.iterator().next();
        }

        private final @NotNull SqlDialect dialect;
        final String preferredName;
        boolean recursive = false;        // NOTE this is dialect dependant (getSql() does not take a dialect)
        @Nullable Boolean materialized = null;  // null lets the database decide; honored on PostgreSQL only
        final Set<String> tokens = new TreeSet<>();
        SQLFragment sqlf = null;
    }

    public SQLFragment()
    {
        sql = "";
    }

    /** @deprecated Use {@link #unsafe(String, List)} for constant SQL text, or build with {@link #appendIdentifier(CharSequence)} and {@link #appendValue}. */
    @Deprecated
    public SQLFragment(CharSequence charseq, @Nullable List<?> params)
    {
        if ((StringUtils.countMatches(charseq, '\'') % 2) != 0 ||
                (StringUtils.countMatches(charseq, '\"') % 2) != 0 ||
                StringUtils.contains(charseq, ';'))
        {
            throw new IllegalArgumentException("SQLFragment.append(String) does not allow semicolons or unmatched quotes");
        }

        this.sql = charseq.toString();
        if (null != params)
            this.params = new ArrayList<>(params);
    }


    /** @deprecated Use {@link #unsafe(String, Object...)} for constant SQL text, or build with {@link #appendIdentifier(CharSequence)} and {@link #appendValue}. */
    @Deprecated
    public SQLFragment(CharSequence sql, Object... params)
    {
        this(sql, Arrays.asList(params));
    }


    public SQLFragment(SQLFragment other)
    {
        this(other,false);
    }


    public SQLFragment(SQLFragment other, boolean deep)
    {
        sql = other.getSqlCharSequence().toString();
        hasError = other.hasError;
        if (null != other.params)
            addAll(other.params);
        if (null != other.commonTableExpressionsMap && !other.commonTableExpressionsMap.isEmpty())
        {
            if (null == this.commonTableExpressionsMap)
                this.commonTableExpressionsMap = new LinkedHashMap<>();
            for (Map.Entry<Object,CTE> e : other.commonTableExpressionsMap.entrySet())
            {
                CTE cte = e.getValue().copy(deep);
                this.commonTableExpressionsMap.put(e.getKey(),cte);
            }
        }
        this.tempTokens.addAll(other.tempTokens);
    }


    public boolean isEmpty()
    {
        return (null == sb || sb.isEmpty()) && (sql == null || sql.isEmpty());
    }


    /* same as getSQL() but without CTE handling, and doesn't throw for an error fragment; for inspecting or rewriting SQL text, not executing it */
    public String getRawSQL()
    {
        return null != sb ? sb.toString() : null != sql ? sql : "";
    }

    /** Marks this SQL as never to be executed (e.g. generated after a parse error); getSQL() then throws */
    public SQLFragment appendError()
    {
        unsafeAppend(ERROR_MARKER);
        hasError = true;
        return this;
    }

    /** Flags SQL that must never be executed, without adding the marker text */
    protected void markNotExecutable()
    {
        hasError = true;
    }

    /** Appends without the quote/semicolon check; allowed only once markNotExecutable() has been called */
    protected void appendUnchecked(CharSequence charseq)
    {
        if (!hasError)
            throw new IllegalStateException("appendUnchecked() requires a fragment marked not executable");
        getStringBuilder().append(charseq);
    }

    public boolean hasError()
    {
        // CTE sqlf is null between createCommonTableExpressionToken() and setCommonTableExpressionSql()
        return hasError || (null != commonTableExpressionsMap && commonTableExpressionsMap.values().stream().anyMatch(cte -> null != cte.sqlf && cte.sqlf.hasError()));
    }

    private void checkError()
    {
        if (hasError())
        {
            LOG.debug("SQL was generated with errors and must not be executed:\n{}", _getSQL());
            throw new IllegalStateException("SQL was generated with errors and must not be executed");
        }
    }

    /*
     * Directly set the current SQL.
     *
     * This is useful for wrapping existing SQL, for instance adding a cast
     * Obviously parameter number and order must remain unchanged
     *
     * This can also be used for processing sql scripts (e.g. module .sql update scripts)
     *
     * Returns void on purpose so every use stands out as its own statement; don't make it chainable.
     */
    public void setSqlUnsafe(String unsafe)
    {
        this.sql = unsafe;
        this.sb = null;
    }

    public static SQLFragment unsafe(@CompileTimeConstant String unsafe)
    {
        SQLFragment ret = new SQLFragment();
        ret.setSqlUnsafe(unsafe);
        return ret;
    }

    public static SQLFragment unsafe(@CompileTimeConstant String unsafe, Object... params)
    {
        return unsafe(unsafe).addAll(params);
    }

    public static SQLFragment unsafe(@CompileTimeConstant String unsafe, @Nullable List<?> params)
    {
        SQLFragment ret = unsafe(unsafe);
        return null == params ? ret : ret.addAll(params);
    }


    public SQLFragment append(SqlSeparator sep)
    {
        if (sep._count == 0) throw new IllegalStateException("call next() before append()");
        getStringBuilder().append(sep._count == 1 ? sep._first : sep._rest);
        return this;
    }

    /** next() returns {@code first} on its first call and {@code rest} after that */
    public static SqlSeparator sep(@CompileTimeConstant String first, @CompileTimeConstant String rest)
    {
        return new SqlSeparator(first, rest, null);
    }

    /** Like sep(first, rest); last() returns {@code last} once next() has been called */
    public static SqlSeparator sep(@CompileTimeConstant @NotNull String first, @CompileTimeConstant @NotNull String rest, @CompileTimeConstant String last)
    {
        return new SqlSeparator(first, rest, last);
    }

    public static final class SqlSeparator
    {
        private final @NotNull String _first;
        private final @NotNull String _rest;
        private final String _last;
        private int _count = 0;

        private SqlSeparator(
                @CompileTimeConstant @NotNull String first,
                @CompileTimeConstant @NotNull String rest,
                @CompileTimeConstant String last)
        {
            _first = first;
            _rest = rest;
            _last = last;
        }

        // Returns this so callers write sql.append(sep.next()) without allocating a SQLFragment per separator
        public SqlSeparator next()
        {
            _count++;
            return this;
        }

        public SQLFragment last()
        {
            SQLFragment ret = new SQLFragment();
            if (_count != 0 && _last != null)
                ret.setSqlUnsafe(_last);
            return ret;
        }
    }


    private String replaceCteTokens(String self, String select, List<Pair<String,CTE>> ctes)
    {
        for (Pair<String,CTE> pair : ctes)
        {
            String alias = pair.first;
            CTE cte = pair.second;
            for (String token : cte.tokens)
            {
                select = Strings.CS.replace(select, token, alias);
            }
        }
        if (null != self)
            select = Strings.CS.replace(select, "$SELF$", self);
        return select;
    }


    private List<SQLFragment.CTE> collectCommonTableExpressions()
    {
        List<SQLFragment.CTE> list = new ArrayList<>();
        _collectCommonTableExpressions(list);
        return list;
    }

    private void _collectCommonTableExpressions(List<SQLFragment.CTE> list)
    {
        if (null != commonTableExpressionsMap)
        {
            commonTableExpressionsMap.values().forEach(cte -> cte.sqlf._collectCommonTableExpressions(list));
            list.addAll(commonTableExpressionsMap.values());
        }
    }


    public String getSQL()
    {
        checkError();
        return _getSQL();
    }


    protected String _getSQL()
    {
        if (null == commonTableExpressionsMap || commonTableExpressionsMap.isEmpty())
            return null != sb ? sb.toString() : null != sql ? sql : "";

        List<SQLFragment.CTE> commonTableExpressions = collectCommonTableExpressions();
        assert !commonTableExpressions.isEmpty();

        boolean recursive = commonTableExpressions.stream()
                .anyMatch(cte -> cte.recursive);
        StringBuilder ret = new StringBuilder("WITH" + (recursive ? " RECURSIVE" : ""));

        // generate final aliases for each CTE */
        SqlDialect dialect = Objects.requireNonNull(commonTableExpressions.getFirst().dialect);
        AliasManager am = new AliasManager(dialect);
        List<Pair<String,CTE>> ctes = commonTableExpressions.stream()
                .map(cte -> new Pair<>(am.decideAlias(cte.preferredName),cte))
                .collect(Collectors.toList());

        String comma = "\n/*CTE*/\n\t";
        for (Pair<String,CTE> p : ctes)
        {
            String alias = p.first;
            CTE cte = p.second;
            SQLFragment expr = cte.sqlf;
            String sql = expr._getOwnSql(alias, ctes);
            ret.append(comma).append(alias).append(" AS ");
            if (null != cte.materialized && cte.dialect.isPostgreSQL())
                ret.append(cte.materialized ? "MATERIALIZED " : "NOT MATERIALIZED ");
            ret.append("(").append(sql).append(")");
            comma = "\n,/*CTE*/\n\t";
        }
        ret.append("\n");

        String select = _getOwnSql( null, ctes );
        ret.append(replaceCteTokens(null, select, ctes));
        return ret.toString();
    }


    private String _getOwnSql(String alias, List<Pair<String,CTE>> ctes)
    {
        String ownSql = null != sb ? sb.toString() : null != this.sql ? this.sql : "";
        return replaceCteTokens(alias, ownSql, ctes);
    }


    static Pattern markerPattern = Pattern.compile("/\\*\\$\\*/.*/\\*\\$\\*/");

    /* This is not an exhaustive .equals() test, but it give pretty good confidence that these statements are the same */
    static boolean debugCompareSQL(SQLFragment sql1, SQLFragment sql2)
    {
        String select1 = sql1.getRawSQL();
        String select2 = sql2.getRawSQL();

        if ((null == sql1.commonTableExpressionsMap || sql1.commonTableExpressionsMap.isEmpty()) &&
                (null == sql2.commonTableExpressionsMap || sql2.commonTableExpressionsMap.isEmpty()))
            return select1.equals(select2);

        select1 = markerPattern.matcher(select1).replaceAll("CTE");
        select2 = markerPattern.matcher(select2).replaceAll("CTE");
        if (!select1.equals(select2))
            return false;

        Set<String> ctes1 = sql1.commonTableExpressionsMap.values().stream()
                .map(cte -> markerPattern.matcher(cte.sqlf.getRawSQL()).replaceAll("CTE"))
                .collect(Collectors.toSet());
        Set<String> ctes2 = sql2.commonTableExpressionsMap.values().stream()
                .map(cte -> markerPattern.matcher(cte.sqlf.getRawSQL()).replaceAll("CTE"))
                .collect(Collectors.toSet());
        return ctes1.equals(ctes2);
    }


    // It is a little confusing that getString() does not return the same charsequence that this object purports to
    // represent. However, this is a good "display value" for this object.
    // see getSqlCharSequence()
    @NotNull
    public String toString()
    {
        return "SQLFragment@" + System.identityHashCode(this) + "\n" + toDebugString();
    }

    // Not recommended -- this uses the LabKey scope to dictate parsing of identifiers and string literals... which
    // might not be correct for the incoming SQL.
    @Deprecated // Use the variant below that takes a SqlDialect
    public String toDebugString()
    {
        return toDebugString(DbScope.getLabKeyScope().getSqlDialect());
    }

    public String toDebugString(SqlDialect dialect)
    {
        return dialect.getStringHandler().substituteParameters(_getSQL(), getParams());
    }

    public List<Object> getParams()
    {
        var ctes = collectCommonTableExpressions();
        List<Object> ret = new ArrayList<>();

        for (var cte : ctes)
            ret.addAll(cte.sqlf.getParamsNoCTEs());
        ret.addAll(getParamsNoCTEs());
        return Collections.unmodifiableList(ret);
    }


    public List<Pair<SQLFragment, Integer>> getParamsWithFragments()
    {
        var ctes = collectCommonTableExpressions();
        List<Pair<SQLFragment, Integer>> ret = new ArrayList<>();

        for (CTE cte : ctes)
        {
            if (null != cte.sqlf && null != cte.sqlf.params)
            {
                for (int i = 0; i < cte.sqlf.params.size(); i++)
                {
                    ret.add(new Pair<>(cte.sqlf, i));
                }
            }
        }

        if (null != params)
        {
            for (int i = 0; i < params.size(); i++)
            {
                ret.add(new Pair<>(this, i));
            }
        }
        return ret;
    }

    private final static Object[] EMPTY_ARRAY = new Object[0];

    public Object[] getParamsArray()
    {
        return null == params ? EMPTY_ARRAY : params.toArray();
    }

    public List<Object> getParamsNoCTEs()
    {
        return params == null ? Collections.emptyList() : Collections.unmodifiableList(params);
    }

    private List<Object> getMutableParams()
    {
        if (!(params instanceof ArrayList))
        {
            List<Object> t = new ArrayList<>();
            if (params != null)
                t.addAll(params);
            params = t;
        }
        return params;
    }


    private StringBuilder getStringBuilder()
    {
        if (null == sb)
            sb = new StringBuilder(null==sql?"":sql);
        return sb;
    }

    public SQLFragment unsafeAppend(@CompileTimeConstant String str)
    {
        // These should not need any checking at all,
        // but calling append() with its checks for now.
        return append(str);
    }

    public SQLFragment unsafeAppend(@CompileTimeConstant String str, Object... params)
    {
        return unsafeAppend(str).addAll(params);
    }

    public SQLFragment unsafeAppend(@CompileTimeConstant String str, @Nullable List<?> params)
    {
        unsafeAppend(str);
        return null == params ? this : addAll(params);
    }

    /** @deprecated Use {@link #unsafeAppend(String)} for constant SQL text, {@link #appendIdentifier(CharSequence)} for names, or {@link #appendValue} for values. */
    @Deprecated
    public SQLFragment append(CharSequence charseq)
    {
        if (null == charseq)
            return this;

        if ((StringUtils.countMatches(charseq, '\'') % 2) != 0 ||
                (StringUtils.countMatches(charseq, '\"') % 2) != 0 ||
                StringUtils.contains(charseq, ';'))
        {
            throw new IllegalArgumentException("SQLFragment.append(String) does not allow semicolons or unmatched quotes");
        }

        getStringBuilder().append(charseq);
        return this;
    }

    public SQLFragment appendIdentifier(DatabaseIdentifier id)
    {
        return append(id.getSql());
    }

    /** Appends one identifier or a dotted sequence of them (e.g. a TableInfo select name) */
    public SQLFragment appendIdentifier(CharSequence charseq)
    {
        if (null == charseq)
            return this;
        String identifier = charseq.toString().strip();
        // callers pass "" to mean no alias, e.g. getFromSQL("")
        if (identifier.isEmpty())
            return this;
        if (!isTableAliasPlaceholder(identifier) && countIdentifierParts(identifier) < 1)
            throw new IllegalArgumentException("SQLFragment.appendIdentifier() value is not a well-formed identifier or dotted identifier sequence: " + identifier);
        getStringBuilder().append(identifier);
        return this;
    }

    // ExprColumn replaces STR_TABLE_ALIAS later, and lookups derive aliases from it (e.g. LookupColumn.getTableAlias())
    private static boolean isTableAliasPlaceholder(String s)
    {
        return s.startsWith(STR_TABLE_ALIAS) && s.substring(STR_TABLE_ALIAS.length()).chars()
                .allMatch(c -> Character.isLetterOrDigit(c) || c == '_' || c == '$');
    }

    // Unlike appendIdentifier(), a blank part is an error since it would leave a dangling dot
    private static String requireIdentifierPart(CharSequence part, boolean first)
    {
        String s = null == part ? "" : part.toString().strip();
        int parts = s.isEmpty() ? -1 : countIdentifierParts(s);
        if (first ? parts < 1 && !isTableAliasPlaceholder(s) : parts != 1)
            throw new IllegalArgumentException("SQLFragment.appendDottedIdentifiers() part is not a valid " + (first ? "identifier" : "single identifier") + ": " + part);
        return s;
    }

    // Returns the number of dot-separated parts, or -1 if s isn't a well-formed sequence.
    // A part is "quoted" or `quoted` (with doubled inner quotes), an unquoted name, or a PostgreSQL $N parameter.
    private static int countIdentifierParts(String s)
    {
        int n = s.length();
        int i = 0;
        int parts = 0;
        char quoteChar = 0;
        boolean positional = false;
        while (i < n)
        {
            char c = s.charAt(i);
            int end;
            if (c == '"' || c == '`')
            {
                if (quoteChar != 0 && quoteChar != c)
                    return -1;
                quoteChar = c;
                end = endOfQuotedPart(s, i, c);
            }
            else if (c == '$')
            {
                if (parts > 0)
                    return -1;
                positional = true;
                end = endOfPositionalPart(s, i);
            }
            else
            {
                end = endOfUnquotedPart(s, i, parts == 0);
            }
            if (end < 0)
                return -1;
            parts++;
            if (end == n)
                return positional && parts == 1 ? -1 : parts;
            if (s.charAt(end) != '.')
                return -1;
            i = end + 1;
        }
        return -1;
    }

    private static int endOfQuotedPart(String s, int start, char quote)
    {
        int n = s.length();
        int i = start + 1;
        while (i < n)
        {
            char c = s.charAt(i);
            if (c == quote)
            {
                if (i + 1 < n && s.charAt(i + 1) == quote)
                {
                    i += 2;
                    continue;
                }
                return i == start + 1 ? -1 : i + 1;
            }
            if (Character.isISOControl(c) && c != '\t')
                return -1;
            i++;
        }
        return -1;
    }

    private static int endOfPositionalPart(String s, int start)
    {
        int i = start + 1;
        while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9')
            i++;
        return i == start + 1 ? -1 : i;
    }

    // SQL Server variable (@x) and temp table (#x, ##x) prefixes are allowed only on the first part
    private static int endOfUnquotedPart(String s, int start, boolean first)
    {
        int n = s.length();
        int i = start;
        if (first)
        {
            if (s.startsWith("##", i))
                i += 2;
            else if (s.charAt(i) == '@' || s.charAt(i) == '#')
                i++;
        }
        if (i >= n || !(Character.isLetter(s.charAt(i)) || s.charAt(i) == '_'))
            return -1;
        i++;
        while (i < n && (Character.isLetterOrDigit(s.charAt(i)) || s.charAt(i) == '_' || s.charAt(i) == '$'))
            i++;
        return i;
    }

    /** Appends table.col; table may be schema-qualified */
    public SQLFragment appendDottedIdentifiers(CharSequence table, DatabaseIdentifier col)
    {
        return appendIdentifier(requireIdentifierPart(table, true)).unsafeAppend(".").appendIdentifier(col);
    }

    /** Appends the parts joined by dots; the first part may be qualified, each later part must be a single identifier */
    public SQLFragment appendDottedIdentifiers(CharSequence... ids)
    {
        List<String> parts = IntStream.range(0, ids.length)
                .mapToObj(i -> requireIdentifierPart(ids[i], i == 0))
                .toList();
        var dot = "";
        for (var part : parts)
        {
            getStringBuilder().append(dot);
            appendIdentifier(part);
            dot = ".";
        }
        return this;
    }

    /** append End Of Statement */
    public SQLFragment appendEOS()
    {
        getStringBuilder().append(";\n");
        return this;
    }


    /** @deprecated See {@link #append(CharSequence)}. */
    @Deprecated
    public SQLFragment append(CharSequence csq, int start, int end)
    {
        append(csq.subSequence(start, end));
        return this;
    }

    /** Adds the container's ID as an in-line string constant to the SQL */
    public SQLFragment appendValue(Container c)
    {
        if (null == c)
            return appendNull();
        return appendValue(c, null);
    }

    public SQLFragment appendValue(@NotNull Container c, SqlDialect dialect)
    {
        appendValue(c.getEntityId(), dialect);
        String name = c.getName();
        if (!StringUtils.containsAny(name,"*/\\'\"?"))
            unsafeAppend("/* ").append(name).unsafeAppend(" */");
        return this;
    }

    public SQLFragment appendNull()
    {
        getStringBuilder().append("NULL");
        return this;
    }

    public SQLFragment appendValue(Boolean B, @NotNull SqlDialect dialect)
    {
        if (null == B)
            return unsafeAppend("CAST(NULL AS ").append(dialect.getBooleanDataType()).unsafeAppend(")");
        getStringBuilder().append(B ? dialect.getBooleanTRUE() : dialect.getBooleanFALSE());
        return this;
    }

    public SQLFragment appendValue(Integer I)
    {
        if (null == I)
            return appendNull();
        getStringBuilder().append(I.intValue());
        return this;
    }

    public SQLFragment appendValue(int i)
    {
        getStringBuilder().append(i);
        return this;
    }


    public SQLFragment appendValue(Long L)
    {
        if (null == L)
            return appendNull();
        getStringBuilder().append((long)L);
        return this;
    }

    public SQLFragment appendValue(long l)
    {
        getStringBuilder().append(l);
        return this;
    }

    public SQLFragment appendValue(Float F)
    {
        if (null == F)
            return appendNull();
        return appendValue(F.floatValue());
    }

    public SQLFragment appendValue(float f)
    {
        if (Float.isFinite(f))
        {
            getStringBuilder().append(f);
        }
        else
        {
            getStringBuilder().append("?");
            add(f);
        }
        return this;
    }

    public SQLFragment appendValue(Double D)
    {
        if (null == D)
            return appendNull();
        else
            return appendValue(D.doubleValue());
    }

    public SQLFragment appendValue(double d)
    {
        if (Double.isFinite(d))
        {
            getStringBuilder().append(d);
        }
        else
        {
            getStringBuilder().append("?");
            add(d);
        }
        return this;
    }

    public SQLFragment appendValue(Number N)
    {
        if (null == N)
            return appendNull();

        if (N instanceof Quantity q)
            N = q.value();

        if (N instanceof BigDecimal || N instanceof BigInteger || N instanceof Long)
        {
            getStringBuilder().append(N);
        }
        else if (Double.isFinite(N.doubleValue()))
        {
            getStringBuilder().append(N);
        }
        else
        {
            getStringBuilder().append(" ? ");
            add(N);
        }
        return this;
    }

    public final SQLFragment appendNowTimestamp()
    {
        return appendValue(new NowTimestamp());
    }

    // Issue 27534: Stop using {fn now()} in function declarations
    // Issue 48864: Query Table's use of web server time can cause discrepancies in created/modified timestamps
    public final SQLFragment appendValue(NowTimestamp now)
    {
        if (null == now)
            return appendNull();
        getStringBuilder().append("CURRENT_TIMESTAMP");
        return this;
    }

    public final SQLFragment appendValue(java.util.Date d)
    {
        if (null == d)
            return appendNull();
        if (d.getClass() == java.util.Date.class)
            getStringBuilder().append("{ts '").append(new Timestamp(d.getTime())).append("'}");
        else if (d.getClass() == java.sql.Timestamp.class)
            getStringBuilder().append("{ts '").append(d).append("'}");
        else if (d.getClass() == java.sql.Date.class)
            getStringBuilder().append("{d '").append(d).append("'}");
        else
            throw new IllegalStateException("Unexpected date type: " + d.getClass().getName());
        return this;
    }

    public SQLFragment appendValue(GUID g)
    {
        return appendValue(g, null);
    }

    public SQLFragment appendValue(GUID g, SqlDialect d)
    {
        if (null == g)
            return appendNull();
        // doesn't need StringHandler, just hex and hyphen
        String sqlGUID = "'" + g + "'";
        // I'm testing dialect type, because some dialects do not support getGuidType(), and postgers uses VARCHAR anyway
        if (null != d && d.isSqlServer())
            getStringBuilder().append("CAST(").append(sqlGUID).append(" AS UNIQUEIDENTIFIER)");
        else
            getStringBuilder().append(sqlGUID);
        return this;
    }

    public SQLFragment appendValue(Enum<?> e)
    {
        if (null == e)
            return appendNull();
        String name = e.name();
        // Enum.name() returns a legal Java identifier per JLS, so none of these characters can appear
        // in practice. Defense in depth: reject anything SQL-active rather than only the apostrophe.
        if (StringUtils.containsAny(name, "'\"\\;\r\n\0 "))
            throw new IllegalStateException("Unexpected character in Enum.name(): " + name);
        getStringBuilder().append("'").append(name).append("'");
        return this;
    }

    public SQLFragment append(FieldKey fk)
    {
        if (null == fk)
            return appendNull();
        append(String.valueOf(fk));
        return this;
    }


    /** Adds the object as a JDBC parameter value */
    public SQLFragment add(Object p)
    {
        getMutableParams().add(p);
        return this;
    }

    public SQLFragment add(Object p, JdbcType type)
    {
        getMutableParams().add(new Parameter.TypedValue(p, type));
        return this;
    }

    /** Adds the objects as JDBC parameter values */
    public SQLFragment addAll(Collection<?> l)
    {
        getMutableParams().addAll(l);
        return this;
    }


    /** Adds the objects as JDBC parameter values */
    public SQLFragment addAll(Object... values)
    {
        if (values == null)
            return this;
        addAll(Arrays.asList(values));
        return this;
    }


    /** Sets the parameter at the index to the object's value */
    public void set(int i, Object p)
    {
        getMutableParams().set(i,p);
    }

    /** Append both the SQL and the parameters from the other SQLFragment to this SQLFragment */
    public SQLFragment append(SQLFragment f)
    {
        if (null != f.sb)
            getStringBuilder().append(f.sb);
        else
            getStringBuilder().append(f.sql);
        if (null != f.params)
            addAll(f.params);
        mergeCommonTableExpressions(f);
        tempTokens.addAll(f.tempTokens);
        hasError |= f.hasError;
        return this;
    }

    public SQLFragment append(@NotNull Iterable<SQLFragment> fragments, @CompileTimeConstant @NotNull String separator)
    {
        return append(fragments, sep("", separator, null));
    }

    /** Appends sep.next() before each fragment, then sep.last(). sep is stateful, so pass a fresh one per call. */
    public SQLFragment append(@NotNull Iterable<SQLFragment> fragments, @NotNull SqlSeparator sep)
    {
        for (SQLFragment fragment : fragments)
            append(sep.next()).append(fragment);
        return append(sep.last());
    }

    // return boolean so this can be used in an assert().  passing in a dialect is not ideal, but parsing comments out
    // before submitting the fragment is not reliable and holding statements & comments separately (to eliminate the
    // need to parse them) isn't particularly easy... so punt for now.
    public boolean appendComment(String comment, SqlDialect dialect)
    {
        if (dialect.supportsComments())
        {
            StringBuilder sb = getStringBuilder();
            int len = sb.length();
            if (len > 0 && sb.charAt(len-1) != '\n')
                sb.append('\n');
            sb.append("\n-- ");
            boolean truncated = comment.length() > 1000;
            if (truncated)
                comment = StringUtilsLabKey.leftSurrogatePairFriendly(comment, 1000);
            // Strip CR/LF so an embedded newline can't terminate the `--` comment and turn the rest
            // of the payload into live SQL.
            comment = comment.replace('\r', ' ').replace('\n', ' ');
            sb.append(comment);
            if (StringUtils.countMatches(comment, "'")%2==1)
                sb.append("'");
            if (truncated)
                sb.append("...");
            sb.append('\n');
        }
        return true;
    }


    /** see also append(TableInfo, String alias) */
    public SQLFragment append(TableInfo table)
    {
        SQLFragment s = table.getSQLName();
        if (s != null)
            return append(s);

        // GitHub 1432: Cannot delete a multi-choice option on a source type
        String alias = AliasManager.makeLegalName(table.getName(), table.getSchema().getSqlDialect());
        return append(table.getFromSQL(alias));
    }

    /** Add a table/query to the SQL with an alias, as used in a FROM clause */
    public SQLFragment append(TableInfo table, String alias)
    {
        return append(table.getFromSQL(alias));
    }

    /** This is like appendValue(CharSequence s), but force use of literal syntax
     * CAUTIONARY NOTE: String literals in PostgresSQL are tricky because of overloaded functions
     *    array_agg('string') fails array_agg('string'::VARCHAR) works
     *    json_object('{}) works json_object('string'::VARCHAR) fails
     * In the case of json_object() it expects TEXT. Postgres  will promote 'json' to TEXT, but not 'json'::VARCHAR
     */
    public SQLFragment appendStringLiteral(CharSequence s, @NotNull SqlDialect d)
    {
        if (null==s)
            return appendNull();
        getStringBuilder().append(d.getStringHandler().quoteStringLiteral(s.toString()));
        return this;
    }

    /** Add to the SQL as either an in-line string literal or as a JDBC parameter depending on whether it would need escaping */
    public SQLFragment appendValue(CharSequence s)
    {
        return appendValue(s, null);
    }

    public SQLFragment appendValue(CharSequence s, SqlDialect d)
    {
        if (null==s)
            return appendNull();
        if (null==d || s.length() > 200)
            return unsafeAppend("?").add(s.toString());
        appendStringLiteral(s, d);
        return this;
    }

    /**
     * Appends an IN list to the expression already in this fragment. Prefer {@link #appendInClause(SQLFragment, Collection, SqlDialect)}:
     * an empty collection renders as IN (NULL), which is not FALSE, so negating the result never matches.
     */
    public SQLFragment appendInClause(@NotNull Collection<?> params, SqlDialect dialect)
    {
        dialect.appendInClauseSql(this, params);
        return this;
    }

    /**
     * Appends a complete, parenthesized predicate that is true when expr matches one of values. An empty collection
     * yields FALSE and a null element matches null values of expr, so the predicate negates correctly.
     */
    public SQLFragment appendInClause(@NotNull SQLFragment expr, @NotNull Collection<?> values, SqlDialect dialect)
    {
        List<?> nonNullValues = values.stream().filter(Objects::nonNull).toList();
        boolean matchNull = nonNullValues.size() < values.size();

        unsafeAppend("(");
        if (matchNull)
        {
            append(expr).unsafeAppend(" IS NULL");
            if (!nonNullValues.isEmpty())
                unsafeAppend(" OR ");
        }
        if (!nonNullValues.isEmpty())
            append(expr).appendInClause(nonNullValues, dialect);
        else if (!matchNull)
            unsafeAppend("0 = 1");
        return unsafeAppend(")");
    }

    public SQLFragment appendInClause(@NotNull CharSequence expr, @NotNull Collection<?> values, SqlDialect dialect)
    {
        return appendInClause(new SQLFragment(expr), values, dialect);
    }

    /**
     * Negation of {@link #appendInClause(SQLFragment, Collection, SqlDialect)}; an empty collection yields TRUE.
     * Unlike SimpleFilter's NOT_IN, null values of expr never match unless the collection is empty.
     */
    public SQLFragment appendNotInClause(@NotNull SQLFragment expr, @NotNull Collection<?> values, SqlDialect dialect)
    {
        return unsafeAppend("NOT ").appendInClause(expr, values, dialect);
    }

    public SQLFragment appendNotInClause(@NotNull CharSequence expr, @NotNull Collection<?> values, SqlDialect dialect)
    {
        return appendNotInClause(new SQLFragment(expr), values, dialect);
    }

    public CharSequence getSqlCharSequence()
    {
        if (null != sb)
        {
            return sb;
        }
        return sql;
    }

    public void insert(int index, SQLFragment sql)
    {
        if (!sql.getParams().isEmpty())
        {
            throw new IllegalArgumentException("Not supported for SQLFragments with parameters - they must be inserted/merged separately");
        }
        if (sql.commonTableExpressionsMap != null && !sql.commonTableExpressionsMap.isEmpty())
        {
            throw new IllegalArgumentException("Not supported for SQLFragments with CTEs - they must be inserted/merged separately");
        }
        getStringBuilder().insert(index, sql.getRawSQL());
        tempTokens.addAll(sql.tempTokens);
        hasError |= sql.hasError;
    }

    /** Insert into the SQL
     * TODO @CompileTimeConstant
     */
    public void insert(int index, String str)
    {
        if ((StringUtils.countMatches(str, '\'') % 2) != 0 ||
                (StringUtils.countMatches(str, '\"') % 2) != 0 ||
                StringUtils.contains(str, ';'))
        {
            throw new IllegalArgumentException("SQLFragment.insert(int,String) does not allow semicolons or unmatched quotes");
        }

        getStringBuilder().insert(index, str);
    }

    /** Insert this SQLFragment's SQL and parameters at the start of the existing SQL and parameters */
    public void prepend(SQLFragment sql)
    {
        getStringBuilder().insert(0, sql.getSqlCharSequence().toString());
        if (null != sql.params)
            getMutableParams().addAll(0, sql.params);
        mergeCommonTableExpressions(sql);
        tempTokens.addAll(sql.tempTokens);
        hasError |= sql.hasError;
    }


    public int indexOf(String str)
    {
        return getStringBuilder().indexOf(str);
    }


    // Display query in "English" (display SQL with params substituted)
    // with a little more work could probably be made to be SQL legal
    public String getFilterText()
    {
        String sql = getSQL().replaceFirst("WHERE ", "");
        List<Object> params = getParams();
        for (Object param1 : params)
        {
            String param = param1.toString();
            param = param.replaceAll("\\\\", "\\\\\\\\");
            param = param.replaceAll("\\$", "\\\\\\$");
            sql = sql.replaceFirst("\\?", param);
        }
        return sql.replace("\"", "");
    }

    /**
     * KEY is used as a faster way to look for equivalent CTE expressions.
     * returning a name here allows us to potentially merge CTE at add time
     *
     * if you don't have a key you can just use sqlf.toString()
     *
     * @return a reference to the CTE, to append wherever the CTE is selected from
     */
    public SQLFragment addCommonTableExpressionRef(SqlDialect dialect, Object key, String proposedName, SQLFragment sqlf)
    {
        return addCommonTableExpressionRef(dialect, key, proposedName, sqlf, false);
    }

    public SQLFragment addCommonTableExpressionRef(SqlDialect dialect, Object key, String proposedName, SQLFragment sqlf, boolean recursive)
    {
        SQLFragment ref = new SQLFragment();
        ref.setSqlUnsafe(addCte(dialect, key, proposedName, sqlf, recursive));
        return ref;
    }

    /** @deprecated Use {@link #addCommonTableExpressionRef(SqlDialect, Object, String, SQLFragment)}. */
    @Deprecated
    public String addCommonTableExpression(SqlDialect dialect, Object key, String proposedName, SQLFragment sqlf)
    {
        return addCte(dialect, key, proposedName, sqlf, false);
    }

    /** @deprecated Use {@link #addCommonTableExpressionRef(SqlDialect, Object, String, SQLFragment, boolean)}. */
    @Deprecated
    public String addCommonTableExpression(SqlDialect dialect, Object key, String proposedName, SQLFragment sqlf, boolean recursive)
    {
        return addCte(dialect, key, proposedName, sqlf, recursive);
    }

    private String addCte(SqlDialect dialect, Object key, String proposedName, SQLFragment sqlf, boolean recursive)
    {
        if (null == commonTableExpressionsMap)
            commonTableExpressionsMap = new LinkedHashMap<>();
        CTE prev = commonTableExpressionsMap.get(key);
        if (null != prev)
            return prev.token();
        CTE cte = new CTE(dialect, proposedName, sqlf, recursive);
        commonTableExpressionsMap.put(key, cte);
        return cte.token();
    }

    /** Like {@link #createCommonTableExpressionToken}, but returns the CTE reference as a fragment to append. */
    public SQLFragment createCommonTableExpressionRef(SqlDialect dialect, Object key, String proposedName)
    {
        SQLFragment ref = new SQLFragment();
        ref.setSqlUnsafe(createCommonTableExpressionToken(dialect, key, proposedName));
        return ref;
    }

    public String createCommonTableExpressionToken(SqlDialect dialect, Object key, String proposedName)
    {
        if (null == commonTableExpressionsMap)
            commonTableExpressionsMap = new LinkedHashMap<>();
        CTE prev = commonTableExpressionsMap.get(key);
        if (null != prev)
            throw new IllegalStateException("Cannot create CTE token from already used key.");
        CTE cte = new CTE(dialect ,proposedName);
        commonTableExpressionsMap.put(key, cte);
        return cte.token();
    }

    public void setCommonTableExpressionSql(Object key, SQLFragment sqlf, boolean recursive)
    {
        setCommonTableExpressionSql(key, sqlf, recursive, null);
    }

    /** @param materialized null lets the database decide whether to compute the CTE once or inline it at each reference */
    public void setCommonTableExpressionSql(Object key, SQLFragment sqlf, boolean recursive, @Nullable Boolean materialized)
    {
        if (null == commonTableExpressionsMap)
            commonTableExpressionsMap = new LinkedHashMap<>();

        if (null != sqlf.commonTableExpressionsMap && !sqlf.commonTableExpressionsMap.isEmpty())
        {
            // Need to merge CTEs up; this.cte depends on newSql.ctes, so they need to come first
            SQLFragment newSql = new SQLFragment(sqlf);
            LinkedHashMap<Object, CTE> toMap = new LinkedHashMap<>(newSql.commonTableExpressionsMap);
            for (Map.Entry<Object, CTE> e : commonTableExpressionsMap.entrySet())
            {
                CTE from = e.getValue();
                CTE to = toMap.get(e.getKey());
                if (null != to)
                    to.tokens.addAll(from.tokens);
                else
                    toMap.put(e.getKey(), from.copy(false));
            }

            commonTableExpressionsMap = toMap;
            newSql.commonTableExpressionsMap = null;
            sqlf = newSql;
        }

        CTE cte = commonTableExpressionsMap == null ? null : commonTableExpressionsMap.get(key);
        if (null == cte)
            throw new IllegalStateException("CTE not found.");
        cte.sqlf = sqlf;
        cte.recursive = recursive;
        cte.materialized = materialized;
    }


    private void mergeCommonTableExpressions(SQLFragment sqlFrom)
    {
        if (null == sqlFrom.commonTableExpressionsMap || sqlFrom.commonTableExpressionsMap.isEmpty())
            return;
        if (null == commonTableExpressionsMap)
            commonTableExpressionsMap = new LinkedHashMap<>();
        for (Map.Entry<Object, CTE> e : sqlFrom.commonTableExpressionsMap.entrySet())
        {
            CTE from = e.getValue();
            CTE to = commonTableExpressionsMap.get(e.getKey());
            if (null != to)
                to.tokens.addAll(from.tokens);
            else
                commonTableExpressionsMap.put(e.getKey(), from.copy(false));
        }
    }


    public void addTempToken(Object tempToken)
    {
        tempTokens.add(tempToken);
    }

    public void addTempTokens(SQLFragment other)
    {
        tempTokens.add(other.tempTokens);
    }

    public static SQLFragment prettyPrint(SQLFragment from)
    {
        SQLFragment sqlf = new SQLFragment(from);

        String s = from.getSqlCharSequence().toString();
        StringBuilder sb = new StringBuilder(s.length() + 200);
        String[] lines = StringUtils.split(s, '\n');
        int indent = 0;

        for (String line : lines)
        {
            String t = line.trim();

            if (t.isEmpty())
                continue;

            if (t.startsWith("-- </"))
                indent = Math.max(0,indent-1);

            sb.repeat("\t", Math.max(0, indent));

            sb.append(line);
            sb.append('\n');

            if (t.startsWith("-- <") && !t.startsWith("-- </"))
                indent++;
        }

        sqlf.sb = sb;
        sqlf.sql = null;
        return sqlf;
    }

    // On SQL Server, filters out the N' string constant prefix from the expected debug SQL. Otherwise, no-ops.
    static String filterDebugString(String debugString)
    {
        return DbScope.getLabKeyScope().getSqlDialect().isSqlServer() ? debugString.replace("N'", "'") : debugString;
    }


    // Shortcuts e.g. .SELECT() instead of .appendUnsafe(" SELECT ");

    private void ensureWhiteSpace()
    {
        var sb = getStringBuilder();
        if (!sb.isEmpty() && " \t\n(".indexOf(sb.charAt(sb.length() - 1)) < 0)
            sb.append(" ");
    }

    private SQLFragment keyword(String keyword)
    {
        ensureWhiteSpace();
        getStringBuilder().append(keyword).append(" ");
        return this;
    }

    public SQLFragment SELECT()             { return keyword("SELECT"); }
    public SQLFragment SELECT_DISTINCT()    { return keyword("SELECT DISTINCT"); }
    public SQLFragment DISTINCT()           { return keyword("DISTINCT"); }
    public SQLFragment AS()                 { return keyword("AS"); }
    public SQLFragment FROM()               { return keyword("FROM"); }
    public SQLFragment JOIN()               { return keyword("JOIN"); }
    public SQLFragment INNER_JOIN()         { return keyword("INNER JOIN"); }
    public SQLFragment LEFT_JOIN()          { return keyword("LEFT JOIN"); }
    public SQLFragment LEFT_OUTER_JOIN()    { return keyword("LEFT OUTER JOIN"); }
    public SQLFragment ON()                 { return keyword("ON"); }
    public SQLFragment WHERE()              { return keyword("WHERE"); }
    public SQLFragment AND()                { return keyword("AND"); }
    public SQLFragment OR()                 { return keyword("OR"); }
    public SQLFragment NOT()                { return keyword("NOT"); }
    public SQLFragment IN()                 { return keyword("IN"); }
    public SQLFragment NOT_IN()             { return keyword("NOT IN"); }
    public SQLFragment NULL()               { return keyword("NULL"); }
    public SQLFragment IS_NULL()            { return keyword("IS NULL"); }
    public SQLFragment IS_NOT_NULL()        { return keyword("IS NOT NULL"); }
    public SQLFragment CASE()               { return keyword("CASE"); }
    public SQLFragment WHEN()               { return keyword("WHEN"); }
    public SQLFragment THEN()               { return keyword("THEN"); }
    public SQLFragment ELSE()               { return keyword("ELSE"); }
    public SQLFragment END()                { return keyword("END"); }
    public SQLFragment GROUP_BY()           { return keyword("GROUP BY"); }
    public SQLFragment ORDER_BY()           { return keyword("ORDER BY"); }
    public SQLFragment UNION()              { return keyword("UNION"); }
    public SQLFragment DESC()               { return keyword("DESC"); }
    public SQLFragment INSERT_INTO()        { return keyword("INSERT INTO"); }
    public SQLFragment VALUES()             { return keyword("VALUES"); }
    public SQLFragment UPDATE()             { return keyword("UPDATE"); }
    public SQLFragment SET()                { return keyword("SET"); }
    public SQLFragment DELETE_FROM()        { return keyword("DELETE FROM"); }
    public SQLFragment DEFAULT()            { return keyword("DEFAULT"); }

    private SQLFragment punctuation(char c)
    {
        getStringBuilder().append(c);
        return this;
    }

    public SQLFragment LP()                 { return punctuation('('); }
    public SQLFragment RP()                 { return punctuation(')'); }
    public SQLFragment COMMA()              { return punctuation(','); }
    public SQLFragment DOT()                { return punctuation('.'); }
    public SQLFragment SP()                 { return punctuation(' '); }
    public SQLFragment NL()                 { return punctuation('\n'); }




    // Tests

    public static class UnitTestCase extends Assert
    {
        SqlDialect dialect = CoreSchema.getInstance().getSqlDialect();

        @Test
        public void unsafeWithParams()
        {
            SQLFragment sql = SQLFragment.unsafe("SELECT a FROM b WHERE x = ?", 5)
                .unsafeAppend(" AND y IN (?, ?)", List.of("p", "q"))
                .unsafeAppend(" AND z = ?", "r");
            assertEquals("SELECT a FROM b WHERE x = ? AND y IN (?, ?) AND z = ?", sql.getSQL());
            assertEquals(List.of(5, "p", "q", "r"), sql.getParams());

            assertEquals(List.of("s", "t"), SQLFragment.unsafe("?, ?", List.of("s", "t")).getParams());
            assertTrue(SQLFragment.unsafe("x", (List<?>) null).getParams().isEmpty());
        }

        @Test
        public void appendError()
        {
            SQLFragment bad = SQLFragment.unsafe("SELECT 1 AS x, ").appendError();
            assertTrue(bad.hasError());
            assertThrows(IllegalStateException.class, bad::getSQL);
            assertTrue(bad.getRawSQL().contains(ERROR_MARKER));
            assertTrue(bad.toString().contains(ERROR_MARKER));
            assertEquals(bad, new SQLFragment(bad));
            assertEquals(bad.hashCode(), new SQLFragment(bad).hashCode());

            assertTrue(new SQLFragment(bad).hasError());
            assertTrue(SQLFragment.unsafe("SELECT * FROM (").append(bad).unsafeAppend(") t").hasError());
            SQLFragment prepended = SQLFragment.unsafe(" FROM t");
            prepended.prepend(bad);
            assertTrue(prepended.hasError());
            SQLFragment inserted = SQLFragment.unsafe("SELECT * FROM t");
            inserted.insert(0, bad);
            assertTrue(inserted.hasError());
            SQLFragment withCte = new SQLFragment();
            SQLFragment token = withCte.addCommonTableExpressionRef(dialect, "bad", "bad", bad);
            withCte.unsafeAppend("SELECT * FROM ").append(token);
            assertTrue(withCte.hasError());
            assertThrows(IllegalStateException.class, withCte::getSQL);
            assertThrows(IllegalStateException.class, () -> new SqlSelector(CoreSchema.getInstance().getSchema(), bad));
            assertThrows(IllegalStateException.class, () -> new SqlExecutor(CoreSchema.getInstance().getSchema()).execute(bad));
            SQLFragment pendingCte = new SQLFragment();
            String pendingToken = pendingCte.createCommonTableExpressionToken(dialect, "pending", "pending");
            SQLFragment pendingTokenSql = new SQLFragment();
            pendingTokenSql.setSqlUnsafe(pendingToken);
            pendingCte.unsafeAppend("SELECT * FROM ").append(pendingTokenSql);
            assertFalse(pendingCte.hasError());
            assertEquals("SELECT * FROM " + pendingToken, pendingCte.getRawSQL());

            // The marker must fail on the database too, for SQL that lost the flag through a string round trip
            SQLFragment roundTrip = new SQLFragment();
            roundTrip.setSqlUnsafe(bad.getRawSQL());
            assertFalse(roundTrip.hasError());
            assertThrows(RuntimeException.class, () -> new SqlSelector(CoreSchema.getInstance().getSchema(), roundTrip).getObject(Integer.class));
        }

        @Test
        public void cte()
        {
            SQLFragment a = SQLFragment.unsafe("SELECT a FROM b WHERE x=?", 5);
            assertEquals("SELECT a FROM b WHERE x=?", a.getSQL());
            assertEquals("SELECT a FROM b WHERE x=5", a.toDebugString());

            SQLFragment b = SQLFragment.unsafe("SELECT * FROM CTE WHERE y=?","xxyzzy");
            b.addCommonTableExpressionRef(dialect, new Object(), "CTE", a);
            assertEquals("""
                    WITH
                    /*CTE*/
                    \tCTE AS (SELECT a FROM b WHERE x=?)
                    SELECT * FROM CTE WHERE y=?""",
                    b.getSQL());
            assertEquals("""
                    WITH
                    /*CTE*/
                    \tCTE AS (SELECT a FROM b WHERE x=5)
                    SELECT * FROM CTE WHERE y='xxyzzy'""",
                    filterDebugString(b.toDebugString()));
            List<Object> params = b.getParams();
            assertEquals(2,params.size());
            assertEquals(5, params.get(0));
            assertEquals("xxyzzy", params.get(1));


            SQLFragment c = new SQLFragment(b);
            assertEquals("""
                    WITH
                    /*CTE*/
                    \tCTE AS (SELECT a FROM b WHERE x=?)
                    SELECT * FROM CTE WHERE y=?""",
                    c.getSQL());
            assertEquals("""
                    WITH
                    /*CTE*/
                    \tCTE AS (SELECT a FROM b WHERE x=5)
                    SELECT * FROM CTE WHERE y='xxyzzy'""",
                    filterDebugString(c.toDebugString()));
            params = c.getParams();
            assertEquals(2,params.size());
            assertEquals(5, params.get(0));
            assertEquals("xxyzzy", params.get(1));


            // combining

            SQLFragment sqlf = new SQLFragment();
            SQLFragment token = sqlf.addCommonTableExpressionRef(dialect, "KEY_A", "cte1", SQLFragment.unsafe("SELECT * FROM a"));
            sqlf.unsafeAppend("SELECT * FROM ").append(token).unsafeAppend(" _1");

            assertEquals("""
                    WITH
                    /*CTE*/
                    \tcte1 AS (SELECT * FROM a)
                    SELECT * FROM cte1 _1""",
                    sqlf.getSQL());

            SQLFragment sqlf2 = new SQLFragment();
            SQLFragment token2 = sqlf2.addCommonTableExpressionRef(dialect, "KEY_A", "cte2", SQLFragment.unsafe("SELECT * FROM a"));
            sqlf2.unsafeAppend("SELECT * FROM ").append(token2).unsafeAppend(" _2");
            assertEquals("""
                    WITH
                    /*CTE*/
                    \tcte2 AS (SELECT * FROM a)
                    SELECT * FROM cte2 _2""",
                    sqlf2.getSQL());

            SQLFragment sqlf3 = new SQLFragment();
            SQLFragment token3 = sqlf3.addCommonTableExpressionRef(dialect, "KEY_B", "cte3", SQLFragment.unsafe("SELECT * FROM b"));
            sqlf3.unsafeAppend("SELECT * FROM ").append(token3).unsafeAppend(" _3");
            assertEquals("""
                    WITH
                    /*CTE*/
                    \tcte3 AS (SELECT * FROM b)
                    SELECT * FROM cte3 _3""",
                    sqlf3.getSQL());

            SQLFragment union = new SQLFragment();
            union.append(sqlf);
            union.unsafeAppend("\nUNION\n");
            union.append(sqlf2);
            union.unsafeAppend("\nUNION\n");
            union.append(sqlf3);
            assertEquals("""
                    WITH
                    /*CTE*/
                    \tcte1 AS (SELECT * FROM a)
                    ,/*CTE*/
                    \tcte3 AS (SELECT * FROM b)
                    SELECT * FROM cte1 _1
                    UNION
                    SELECT * FROM cte1 _2
                    UNION
                    SELECT * FROM cte3 _3""",
                    union.getSQL());
        }

        @Test
        public void cteMaterialized()
        {
            record Case(@Nullable Boolean materialized, String keyword) {}
            for (Case c : List.of(new Case(null, ""), new Case(true, "MATERIALIZED "), new Case(false, "NOT MATERIALIZED ")))
            {
                SQLFragment sql = new SQLFragment();
                SQLFragment ref = sql.createCommonTableExpressionRef(dialect, "KEY_A", "cte1");
                sql.setCommonTableExpressionSql("KEY_A", SQLFragment.unsafe("SELECT * FROM a"), false, c.materialized());
                sql.unsafeAppend("SELECT * FROM ").append(ref);
                String keyword = dialect.isPostgreSQL() ? c.keyword() : "";
                assertEquals(String.valueOf(c.materialized()), "WITH\n/*CTE*/\n\tcte1 AS " + keyword + "(SELECT * FROM a)\nSELECT * FROM cte1", sql.getSQL());
            }
        }

        @Test
        public void nested_cte()
        {
            // one-level cte using cteToken (CTE fragment 'a' does not contain a CTE)
            {
                SQLFragment a = SQLFragment.unsafe("SELECT 1 as i, 'one' as s, CAST(? AS VARCHAR) as p", "parameterONE");
                assertEquals("SELECT 1 as i, 'one' as s, CAST('parameterONE' AS VARCHAR) as p", filterDebugString(a.toDebugString()));
                SQLFragment b = new SQLFragment();
                SQLFragment cteToken = b.addCommonTableExpressionRef(dialect, new Object(), "CTE", a);
                b.unsafeAppend("SELECT * FROM ").append(cteToken).unsafeAppend(" WHERE p=?").add("parameterTWO");
                assertEquals("""
                        WITH
                        /*CTE*/
                        \tCTE AS (SELECT 1 as i, 'one' as s, CAST('parameterONE' AS VARCHAR) as p)
                        SELECT * FROM CTE WHERE p='parameterTWO'""",
                        filterDebugString(b.toDebugString()));
                assertEquals("parameterONE", b.getParams().getFirst());
            }

            // two-level cte using cteTokens (CTE fragment 'b' contains a CTE of fragment a)
            {
                SQLFragment a = SQLFragment.unsafe("SELECT 1 as i, 'one' as s, CAST(? AS VARCHAR) as p", "parameterONE");
                assertEquals("SELECT 1 as i, 'one' as s, CAST('parameterONE' AS VARCHAR) as p", filterDebugString(a.toDebugString()));
                SQLFragment b = new SQLFragment();
                SQLFragment cteTokenA = b.addCommonTableExpressionRef(dialect, new Object(), "A_", a);
                b.unsafeAppend("SELECT * FROM ").append(cteTokenA).unsafeAppend(" WHERE p=?").add("parameterTWO");
                SQLFragment c = new SQLFragment();
                SQLFragment cteTokenB = c.addCommonTableExpressionRef(dialect, new Object(), "B_", b);
                c.unsafeAppend("SELECT * FROM ").append(cteTokenB).unsafeAppend(" WHERE i=?").add(3);
                assertEquals("""
                        WITH
                        /*CTE*/
                        \tA_ AS (SELECT 1 as i, 'one' as s, CAST('parameterONE' AS VARCHAR) as p)
                        ,/*CTE*/
                        \tB_ AS (SELECT * FROM A_ WHERE p='parameterTWO')
                        SELECT * FROM B_ WHERE i=3""",
                        filterDebugString(c.toDebugString()));
                List<Object> params = c.getParams();
                assertEquals(3, params.size());
                assertEquals("parameterONE", params.get(0));
                assertEquals("parameterTWO", params.get(1));
                assertEquals(3, params.get(2));
            }

            // Same as previous but top-level query has both a nested and non-nested CTE
            {
                SQLFragment a = SQLFragment.unsafe("SELECT 1 as i, 'Aone' as s, CAST(? AS VARCHAR) as p", "parameterAone");
                SQLFragment a2 = SQLFragment.unsafe("SELECT 2 as i, 'Atwo' as s, CAST(? AS VARCHAR) as p", "parameterAtwo");
                SQLFragment b = new SQLFragment();
                SQLFragment cteTokenA = b.addCommonTableExpressionRef(dialect, new Object(), "A_", a);
                b.unsafeAppend("SELECT * FROM ").append(cteTokenA).unsafeAppend(" WHERE p=?").add("parameterB");
                SQLFragment c = new SQLFragment();
                SQLFragment cteTokenB  = c.addCommonTableExpressionRef(dialect, new Object(), "B_", b);
                SQLFragment cteTokenA2 = c.addCommonTableExpressionRef(dialect, new Object(), "A2_", a2);
                c.unsafeAppend("SELECT *, ? as xyz FROM ").add(4).append(cteTokenB).unsafeAppend(" B, ").append(cteTokenA2).unsafeAppend(" A WHERE B.i=A.i");
                assertEquals("""
                        WITH
                        /*CTE*/
                        \tA_ AS (SELECT 1 as i, 'Aone' as s, CAST('parameterAone' AS VARCHAR) as p)
                        ,/*CTE*/
                        \tB_ AS (SELECT * FROM A_ WHERE p='parameterB')
                        ,/*CTE*/
                        \tA2_ AS (SELECT 2 as i, 'Atwo' as s, CAST('parameterAtwo' AS VARCHAR) as p)
                        SELECT *, 4 as xyz FROM B_ B, A2_ A WHERE B.i=A.i""",
                        filterDebugString(c.toDebugString()));
                List<Object> params = c.getParams();
                assertEquals(4, params.size());
                assertEquals("parameterAone", params.get(0));
                assertEquals("parameterB", params.get(1));
                assertEquals("parameterAtwo", params.get(2));
                assertEquals(4, params.get(3));
            }

            // Same as previous but two of the CTEs are the same and should be collapsed (e.g. imagine a container filter implemented with a CTE)
            // TODO, we only collapse CTEs that are siblings
            {
                SQLFragment cf = SQLFragment.unsafe("SELECT 1 as i, 'Aone' as s, CAST(? AS VARCHAR) as p", "parameterAone");
                SQLFragment b = new SQLFragment();
                SQLFragment cteTokenA = b.addCommonTableExpressionRef(dialect, "CTE_KEY_CF", "A_", cf);
                b.unsafeAppend("SELECT * FROM ").append(cteTokenA).unsafeAppend(" WHERE p=?").add("parameterB");
                SQLFragment c = new SQLFragment();
                SQLFragment cteTokenB  = c.addCommonTableExpressionRef(dialect, new Object(), "B_", b);
                SQLFragment cteTokenA2 = c.addCommonTableExpressionRef(dialect, "CTE_KEY_CF", "A2_", cf);
                c.unsafeAppend("SELECT *, ? as xyz FROM ").add(4).append(cteTokenB).unsafeAppend(" B, ").append(cteTokenA2).unsafeAppend(" A WHERE B.i=A.i");
                assertEquals("""
                        WITH
                        /*CTE*/
                        \tA_ AS (SELECT 1 as i, 'Aone' as s, CAST('parameterAone' AS VARCHAR) as p)
                        ,/*CTE*/
                        \tB_ AS (SELECT * FROM A_ WHERE p='parameterB')
                        ,/*CTE*/
                        \tA2_ AS (SELECT 1 as i, 'Aone' as s, CAST('parameterAone' AS VARCHAR) as p)
                        SELECT *, 4 as xyz FROM B_ B, A2_ A WHERE B.i=A.i""",
                        filterDebugString(c.toDebugString()));
                List<Object> params = c.getParams();
                assertEquals(4, params.size());
                assertEquals("parameterAone", params.get(0));
                assertEquals("parameterB", params.get(1));
                assertEquals("parameterAone", params.get(2));
                assertEquals(4, params.get(3));
            }
        }


        private void shouldFail(Runnable r)
        {
            try
            {
                r.run();
                fail("Expected IllegalArgumentException");
            }
            catch (IllegalArgumentException e)
            {
                // expected
            }
        }


        @Test
        public void testIllegalArgument()
        {
            shouldFail(() -> new SQLFragment(";"));
            shouldFail(() -> new SQLFragment().append(";"));
            shouldFail(() -> new SQLFragment().unsafeAppend(";"));
            shouldFail(() -> new SQLFragment("AND name='"));
            shouldFail(() -> new SQLFragment().append("AND name = '"));
            shouldFail(() -> new SQLFragment().unsafeAppend("AND name = '"));
            shouldFail(() -> new SQLFragment().append("AND name = 'Robert'); DROP TABLE Students; --"));
            shouldFail(() -> new SQLFragment().unsafeAppend("AND name = 'Robert'); DROP TABLE Students; --"));

            shouldFail(() -> new SQLFragment().appendIdentifier("column name"));
            shouldFail(() -> new SQLFragment().appendIdentifier("?"));
            shouldFail(() -> new SQLFragment().appendIdentifier(";"));
            shouldFail(() -> new SQLFragment().appendIdentifier("\"column\"name\""));
        }


        String mysqlQuoteIdentifier(String id)
        {
            return "`" + id.replace("`", "``") + "`";
        }

        @Test
        public void testMysql()
        {
            // OK
            new SQLFragment().appendIdentifier(mysqlQuoteIdentifier("mysql"));
            new SQLFragment().appendIdentifier(mysqlQuoteIdentifier("my`sql"));
            new SQLFragment().appendIdentifier(mysqlQuoteIdentifier("my\"sql"));

            // not OK
            shouldFail(() -> new SQLFragment().appendIdentifier("`"));
            shouldFail(() -> new SQLFragment().appendIdentifier("`a`a`"));
        }

        @Test
        public void testAppendCommentStripsNewlines()
        {
            // PR1-P3: an embedded newline in a comment payload must not terminate the `-- ` comment
            // line and expose the trailing text as live SQL.
            if (!dialect.supportsComments())
                return;

            SQLFragment sqlf = new SQLFragment();
            sqlf.appendComment("hello\nDROP TABLE x;--", dialect);
            String sql = sqlf.getSQL();

            assertFalse("appendComment leaked an embedded newline into emitted SQL: " + sql, sql.contains("hello\nDROP"));
            assertTrue("appendComment should keep the payload on one comment line: " + sql, sql.contains("hello DROP TABLE x;--"));

            // CR is stripped too
            SQLFragment sqlf2 = new SQLFragment();
            sqlf2.appendComment("hi\rDROP TABLE x;--", dialect);
            assertFalse("appendComment leaked an embedded CR: " + sqlf2.getSQL(), sqlf2.getSQL().contains("hi\rDROP"));
        }

        @Test
        public void testAppendIdentifierPreQuotedDottedAccepted()
        {
            // PR2-G1: a dotted sequence of individually well-formed quoted identifiers is legitimate --
            // e.g. a fully-qualified "schema"."table" returned by TableInfo.getSelectName(). The strict
            // check validates each quoted segment rather than blanket-rejecting any interior dot.
            new SQLFragment().appendIdentifier("\"schema\".\"table\"");
            new SQLFragment().appendIdentifier("\"a\".\"b\".\"c\"");
        }

        @Test
        public void testAppendIdentifierPreQuotedDotInsideQuotesAccepted()
        {
            // PR2-G1: a `.` *inside* the quotes is part of a single identifier's name, not a separator.
            // This is the metadata-name case (e.g. a calculated column's generated class name) that the
            // earlier strict check wrongly rejected.
            new SQLFragment().appendIdentifier("\"name.with.dots\"");
            new SQLFragment().appendIdentifier("\"org.labkey.query.sql.CalculatedExpressionColumn6b8f\"");
        }

        @Test
        public void testAppendIdentifierPreQuotedInteriorQuoteRejected()
        {
            // PR2-G1: an interior `"` that isn't part of the standard `""` doubling is a breakout.
            // Even quote count alone is insufficient.
            shouldFail(() -> new SQLFragment().appendIdentifier("\"foo\"bar\"baz\""));
            // A classic breakout: close the identifier early, then inject. The lone interior quote
            // (after `foo`) is followed by non-separator text, so it must be rejected.
            shouldFail(() -> new SQLFragment().appendIdentifier("\"foo\"; DROP TABLE x; --\""));
            // Stray text after a valid segment (not a `.` separator).
            shouldFail(() -> new SQLFragment().appendIdentifier("\"a\" \"b\""));
            // Trailing separator with no following segment.
            shouldFail(() -> new SQLFragment().appendIdentifier("\"a\".\""));
            // Empty segment between separators.
            shouldFail(() -> new SQLFragment().appendIdentifier("\"a\"..\"b\""));
        }

        @Test
        public void testAppendIdentifierPreQuotedValidCases()
        {
            // PR2-G1: legitimate pre-quoted identifiers still pass.
            new SQLFragment().appendIdentifier("\"my_table\"");          // simple quoted
            new SQLFragment().appendIdentifier("\"with a space\"");      // whitespace inside quotes is fine
            new SQLFragment().appendIdentifier("\"foo\"\"bar\"");        // embedded literal " via "" doubling
            new SQLFragment().appendIdentifier("\"contains\"\"more\"\"doubles\"");
            // Doubled interior quotes around a dot decode to a single identifier named weird"."name --
            // distinct from the two-segment "weird"."name" -- and cannot break out, so it's accepted.
            new SQLFragment().appendIdentifier("\"weird\"\".\"\"name\"");
        }

        @Test
        public void testAppendIdentifierGrammar()
        {
            for (String bad : List.of("a)or(1=1", "1=1", "x||y", "[name]", "\"\"", "a..b", ".a", "a.", "a\rb",
                    "`a`)or(`b`", "`a`.\"b\"", "\"a\u0000b\"", "\"a\rb\"", "@a.@b", "a.#b", "$1", "a.$1", "$x.y", "1abc", STR_TABLE_ALIAS + ")or(1=1", STR_TABLE_ALIAS + ".x"))
                shouldFail(() -> new SQLFragment().appendIdentifier(bad));

            for (String good : List.of("\"core\".\"Containers\"", "`core`.`Containers`", "temp.ttw$0a1b", "temp.fn_ab12type",
                    "$1.p1_x", "@p1_x", "#TTemp", "##fn_x", "_$objectid$_", "x$fk$.\"Name\"", "nämé", "\"a\tb\"", "\"a.b\"", "`my``sql`", STR_TABLE_ALIAS, STR_TABLE_ALIAS + "$fk$_C"))
                assertEquals(good, new SQLFragment().appendIdentifier(good).getRawSQL());

            assertEquals("_target_", new SQLFragment().appendIdentifier("_target_ ").getRawSQL());
            assertEquals("", new SQLFragment().appendIdentifier(" ").getRawSQL());
        }

        @Test
        public void testAppendDottedIdentifiers()
        {
            shouldFail(() -> new SQLFragment().appendDottedIdentifiers("a", "\"b\".\"c\""));
            shouldFail(() -> new SQLFragment().appendDottedIdentifiers("a", (CharSequence) null));
            shouldFail(() -> new SQLFragment().appendDottedIdentifiers("", "b"));
            shouldFail(() -> new SQLFragment().appendDottedIdentifiers(null, SqlDialect.makeDatabaseIdentifier("b", SQLFragment.unsafe("b"))));
            SQLFragment partial = new SQLFragment();
            shouldFail(() -> partial.appendDottedIdentifiers("a", "b c"));
            assertEquals("", partial.getRawSQL());
            assertEquals("x.\"Name\"", new SQLFragment().appendDottedIdentifiers("x", "\"Name\"").getRawSQL());
            assertEquals("\"study\".\"participant\".\"Name\"", new SQLFragment().appendDottedIdentifiers("\"study\".\"participant\"", "\"Name\"").getRawSQL());
        }

        @Test
        public void testInsertAndPrependKeepTempTokens()
        {
            Object outer = new Object(), inserted = new Object(), prepended = new Object();
            SQLFragment sqlf = SQLFragment.unsafe("SELECT * FROM t");
            sqlf.addTempToken(outer);

            SQLFragment where = SQLFragment.unsafe(" WHERE 1=1");
            where.addTempToken(inserted);
            sqlf.insert(sqlf.getSqlCharSequence().length(), where);

            SQLFragment prefix = SQLFragment.unsafe("SELECT 0 UNION ALL ");
            prefix.addTempToken(prepended);
            sqlf.prepend(prefix);

            assertEquals("SELECT 0 UNION ALL SELECT * FROM t WHERE 1=1", sqlf.getRawSQL());
            assertTrue(sqlf.tempTokens.containsAll(List.of(outer, inserted, prepended)));
        }

        @Test
        public void testSeparatorWhereClause()
        {
            var where = SQLFragment.sep(" WHERE ", " AND ");
            SQLFragment sqlf = SQLFragment.unsafe("DELETE FROM t");
            sqlf.append(where.next()).unsafeAppend("a = ?").add(1);
            sqlf.append(where.next()).unsafeAppend("b = ?").add("x");
            sqlf.append(where.next()).unsafeAppend("c IS NULL");
            assertEquals("DELETE FROM t WHERE a = ? AND b = ? AND c IS NULL", sqlf.getRawSQL());
            assertEquals(List.of(1, "x"), sqlf.getParams());
        }

        @Test
        public void testSeparatorUnused()
        {
            var where = SQLFragment.sep(" WHERE ", " AND ");
            SQLFragment sqlf = SQLFragment.unsafe("DELETE FROM t").append(where.last());
            assertEquals("DELETE FROM t", sqlf.getRawSQL());

            var terms = SQLFragment.sep("(", ") AND (", ")");
            assertTrue(terms.last().isEmpty());
        }

        @Test
        public void testSeparatorLast()
        {
            var noLast = SQLFragment.sep("", ", ");
            noLast.next();
            assertTrue(noLast.last().isEmpty());

            var single = SQLFragment.sep("(", ") AND (", ")");
            SQLFragment one = new SQLFragment().append(single.next()).unsafeAppend("x").append(single.last());
            assertEquals("(x)", one.getRawSQL());

            var terms = SQLFragment.sep("(", ") AND (", ")");
            SQLFragment cond = new SQLFragment();
            for (String term : List.of("x", "y", "z"))
                cond.append(terms.next()).appendIdentifier(term);
            cond.append(terms.last());
            assertEquals("(x) AND (y) AND (z)", cond.getRawSQL());
            assertEquals(")", terms.last().getRawSQL());
        }

        @Test
        public void testAppendIterable()
        {
            List<SQLFragment> parts = List.of(SQLFragment.unsafe("a = ?", 1), SQLFragment.unsafe("b = ?", 2));

            SQLFragment joined = new SQLFragment().append(parts, " AND ");
            assertEquals("a = ? AND b = ?", joined.getRawSQL());
            assertEquals(List.of(1, 2), joined.getParams());

            SQLFragment wrapped = SQLFragment.unsafe("SELECT * FROM t").append(parts, SQLFragment.sep(" WHERE (", ") AND (", ")"));
            assertEquals("SELECT * FROM t WHERE (a = ?) AND (b = ?)", wrapped.getRawSQL());
            assertEquals(List.of(1, 2), wrapped.getParams());

            SQLFragment empty = SQLFragment.unsafe("SELECT * FROM t").append(List.of(), SQLFragment.sep(" WHERE (", ") AND (", ")"));
            assertEquals("SELECT * FROM t", empty.getRawSQL());
        }
    }

    @Override
    public boolean equals(Object obj)
    {
        if (!(obj instanceof SQLFragment other))
        {
            return false;
        }
        return _getSQL().equals(other._getSQL()) && getParams().equals(other.getParams());
    }

    @Override
    public int hashCode()
    {
        return Objects.hash(_getSQL(), getParams());
    }

    /**
     * Joins the SQLFragments in the provided {@code Iterable} into a single SQLFragment. The SQL is joined by string
     * concatenation using the provided separator. The parameters are combined to form the new parameter list.
     *
     * @param fragments SQLFragments to join together
     * @param separator Separator to use
     * @return A new SQLFragment that joins all the SQLFragments
     */
    public static SQLFragment join(Iterable<SQLFragment> fragments, SQLFragment separator)
    {
        SQLFragment join = new SQLFragment();
        boolean first = true;

        for (SQLFragment fragment : fragments)
        {
            if (first)
                first = false;
            else
                join.append(separator);
            join.append(fragment);
        }

        return join;
    }

    public static class InClauseTestCase extends Assert
    {
        private static final Set<Integer> ALL = new HashSet<>(Arrays.asList(1, 2, 3, null));

        @Test
        public void testInClause()
        {
            verify(List.of(), Set.of());
            verify(List.of(2), Set.of(2));
            verify(List.of(1, 2), Set.of(1, 2));
            verify(Arrays.asList(2, null), new HashSet<>(Arrays.asList(2, null)));
            verify(Collections.singletonList(null), Collections.singleton(null));
            // Large enough for the temp table generator
            verify(IntStream.concat(IntStream.of(2), IntStream.range(4, 4 + SqlDialect.TEMP_TABLE_GENERATOR_MIN_SIZE)).boxed().toList(), Set.of(2));
        }

        @Test
        public void testExpressionParameters()
        {
            DbScope scope = CoreSchema.getInstance().getScope();
            SQLFragment sql = SQLFragment.unsafe("SELECT x FROM (VALUES (1), (2), (3)) v(x) WHERE x > ? AND ", 1)
                .appendInClause(SQLFragment.unsafe("x + ?", 10), List.of(12, 13), scope.getSqlDialect())
                .unsafeAppend(" AND x < ?", 3);
            assertEquals(List.of(2), new SqlSelector(scope, sql).getArrayList(Integer.class));
        }

        @Test
        public void testNotBeforeInClause()
        {
            JunitUtil.assumeAssertionsEnabled();
            SqlDialect dialect = CoreSchema.getInstance().getSqlDialect();
            assertThrows(AssertionError.class, () -> dialect.appendInClauseSql(SQLFragment.unsafe("x NOT"), List.of(1, 2)));
            assertThrows(AssertionError.class, () -> dialect.appendInClauseSql(SQLFragment.unsafe("x not "), List.of()));
            assertThrows(AssertionError.class, () -> SQLFragment.unsafe("x NOT").appendInClause(List.of(1), dialect));
        }

        private void verify(List<Integer> values, Set<Integer> expected)
        {
            assertEquals("IN " + values.size(), expected, select(values, false));
            Set<Integer> notExpected = new HashSet<>(ALL);
            notExpected.removeAll(expected);
            // NOT IN excludes NULL rows unless the list is empty, as in SQL
            if (!values.isEmpty())
                notExpected.remove(null);
            assertEquals("NOT IN " + values.size(), notExpected, select(values, true));
        }

        private Set<Integer> select(List<Integer> values, boolean not)
        {
            DbScope scope = CoreSchema.getInstance().getScope();
            SQLFragment sql = SQLFragment.unsafe("SELECT x FROM (VALUES (1), (2), (3), (CAST(NULL AS INTEGER))) v(x) WHERE ");
            if (not)
                sql.appendNotInClause("x", values, scope.getSqlDialect());
            else
                sql.appendInClause("x", values, scope.getSqlDialect());
            return new HashSet<>(new SqlSelector(scope, sql).getArrayList(Integer.class));
        }
    }
}
