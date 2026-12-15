/*
 * Copyright (c) 2005-2026 Fred Hutchinson Cancer Research Center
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

package org.labkey.api.data.dialect;

import jakarta.servlet.ServletException;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.labkey.api.collections.CaseInsensitiveHashMap;
import org.labkey.api.collections.CaseInsensitiveHashSet;
import org.labkey.api.collections.CsvSet;
import org.labkey.api.collections.IntHashMap;
import org.labkey.api.collections.Sets;
import org.labkey.api.data.ColumnInfo;
import org.labkey.api.data.CompareType;
import org.labkey.api.data.ConnectionWrapper;
import org.labkey.api.data.CoreSchema;
import org.labkey.api.data.DatabaseIdentifier;
import org.labkey.api.data.DatabaseTableType;
import org.labkey.api.data.DbSchema;
import org.labkey.api.data.DbScope;
import org.labkey.api.data.DbScope.LabKeyDataSource;
import org.labkey.api.data.InClauseGenerator;
import org.labkey.api.data.JdbcMetaDataSelector;
import org.labkey.api.data.JdbcMetaDataSelector.JdbcMetaDataResultSetFactory;
import org.labkey.api.data.JdbcType;
import org.labkey.api.data.LookupColumn;
import org.labkey.api.data.ParameterMarkerInClauseGenerator;
import org.labkey.api.data.PropertyStorageSpec;
import org.labkey.api.data.RuntimeSQLException;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SchemaTableInfoFactory;
import org.labkey.api.data.SqlExecutingSelector.ConnectionFactory;
import org.labkey.api.data.SqlExecutor;
import org.labkey.api.data.SqlScanner;
import org.labkey.api.data.SqlScriptExecutor;
import org.labkey.api.data.SqlSelector;
import org.labkey.api.data.Table;
import org.labkey.api.data.TableChange;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TempTableTracker;
import org.labkey.api.data.TransactionFilter;
import org.labkey.api.module.ModuleContext;
import org.labkey.api.module.ModuleLoader;
import org.labkey.api.query.FieldKey;
import org.labkey.api.test.TestWhen;
import org.labkey.api.util.ExceptionUtil;
import org.labkey.api.util.HtmlString;
import org.labkey.api.util.JunitUtil;
import org.labkey.api.util.MemTracker;
import org.labkey.api.util.StringUtilsLabKey;
import org.labkey.api.util.SystemMaintenance;
import org.labkey.api.util.logging.LogHelper;
import org.labkey.api.view.template.Warnings;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.jdbc.BadSqlGrammarException;

import javax.sql.DataSource;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Driver;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

// Isolate the big SQL differences between database servers. A new SqlDialect instance is created for each DbScope; the
// dialect holds state specific to each database, for example, reserved words, user defined type information, etc.
public abstract class SqlDialect
{
    public static final String GENERIC_ERROR_MESSAGE = "The database experienced an unexpected problem. Please check your input and try again.";
    public static final String CUSTOM_UNIQUE_ERROR_MESSAGE = "Constraint violation: cannot insert duplicate value for column";
    public static final int TEMP_TABLE_GENERATOR_MIN_SIZE = 1001; // 1001 so that lists up to the App UI selection limit of 1000 use the consistent inline path; temp tables are used only for larger lists.

    protected static final Logger LOG = LogHelper.getLogger(SqlDialect.class, "Database warnings and errors");
    protected static final int MAX_VARCHAR_SIZE = 4000;  //Any length over this will be set to nvarchar(max)/text

    public static final String DEFAULT_DECIMAL_SCALE_PRECISION = "(15,4)";

    private DialectStringHandler _stringHandler = null;

    private final Set<String> _reservedWordSet;
    private final Map<String, Integer> _sqlTypeNameMap = new CaseInsensitiveHashMap<>();
    private final Map<Integer, String> _sqlTypeIntMap = new IntHashMap<>();
    private final Map<String, DatabaseTableType> _tableTypeMap = new HashMap<>();
    private final String[] _tableTypes;

    protected SqlDialect()
    {
        initializeSqlTypeNameMap();
        initializeSqlTypeIntMap();
        initializeJdbcTableTypeMap(_tableTypeMap);
        _tableTypes = _tableTypeMap.entrySet().stream()
            .filter(e -> e.getValue() != DatabaseTableType.NOT_IN_DB)
            .map(Map.Entry::getKey)
            .toArray(String[]::new);
        _reservedWordSet = getReservedWords();

        // NOTE: do not call createStringHandler() here; it may depend on child member fields being initialized (they are not initialized yet!)

        MemTracker.getInstance().put(this);
    }

    protected void initializeJdbcTableTypeMap(Map<String, DatabaseTableType> map)
    {
        for (DatabaseTableType type : DatabaseTableType.values())
            map.put(type.getJdbcTypeName(), type);
    }

    public DatabaseTableType getTableType(String tableTypeName)
    {
        DatabaseTableType tableType = _tableTypeMap.get(tableTypeName);

        if (null == tableType)
            throw new IllegalStateException("Unknown table type: " + tableTypeName);

        return tableType;
    }

    public @Nullable String getTableDescription(@Nullable String description)
    {
        return description;
    }

    public String nameIndex(String tableName, String[] indexedColumns){
        throw new UnsupportedOperationException("Update " + this.getClass().getSimpleName() + " to add this functionality");
    }

    protected abstract @NotNull Set<String> getReservedWords();

    public static final String SEPARATOR_BANNER = "******** Other thread info *********";

    public String getOtherDatabaseThreads()
    {
        StringBuilder sb = new StringBuilder();

        // Per Issue 18789, also include threads without db connections.
        List<Thread> dbThreads = new ArrayList<>();

        for (Map.Entry<Thread, StackTraceElement[]> entry : Thread.getAllStackTraces().entrySet())
        {
            Thread thread = entry.getKey();
            // Dump out any thread that was talking to the database
            Set<Integer> spids = ConnectionWrapper.getSPIDsForThread(thread);

            if (!spids.isEmpty())
            {
                if (sb.isEmpty())
                {
                    sb.append("Other threads with active database connections:\n");
                }
                else
                {
                    sb.append("\n");
                }
                dbThreads.add(thread);
                sb.append(thread.getName());
                sb.append(", SPIDs = ");
                sb.append(spids);
                sb.append("\n");
                TransactionFilter.RequestTracker uri = TransactionFilter.getRequestSummary(thread);
                if (null != uri)
                {
                    sb.append("\t");
                    sb.append(uri.toLogString());
                    sb.append("\n");
                }

                for (StackTraceElement stackTraceElement : entry.getValue())
                {
                    sb.append("\t");
                    sb.append(stackTraceElement);
                    sb.append("\n");
                }
            }
        }

        if (dbThreads.isEmpty())
            sb.append("No other threads with active database connections to report.\n");

        sb.append("All other threads without active database connections:\n");
        for (Map.Entry<Thread, StackTraceElement[]> entry : Thread.getAllStackTraces().entrySet())
        {
            Thread thread = entry.getKey();
            if (!dbThreads.contains(thread))
            {
                sb.append("\n");
                sb.append(thread.getName());
                sb.append("\n");

                for (StackTraceElement stackTraceElement : entry.getValue())
                {
                    sb.append("\t");
                    sb.append(stackTraceElement);
                    sb.append("\n");
                }
            }
        }

        if (!sb.isEmpty())
        {
            sb.insert(0, SEPARATOR_BANNER + "\n\n");
        }

        return sb.toString();
    }

    static
    {
        SystemMaintenance.addTask(new DatabaseMaintenanceTask());
    }


    private void initializeSqlTypeNameMap()
    {
        _sqlTypeNameMap.put("ARRAY", Types.ARRAY);
        _sqlTypeNameMap.put("BIGINT", Types.BIGINT);
        _sqlTypeNameMap.put("BIT", Types.BIT);
        _sqlTypeNameMap.put("BLOB", Types.BLOB);
        _sqlTypeNameMap.put("BOOLEAN", Types.BOOLEAN);
        _sqlTypeNameMap.put("CHAR", Types.CHAR);
        _sqlTypeNameMap.put("CLOB", Types.CLOB);
        _sqlTypeNameMap.put("DATALINK", Types.DATALINK);
        _sqlTypeNameMap.put("DATE", Types.DATE);
        _sqlTypeNameMap.put("DECIMAL", Types.DECIMAL);
        _sqlTypeNameMap.put("DISTINCT", Types.DISTINCT);
        _sqlTypeNameMap.put("DOUBLE", Types.DOUBLE);
        _sqlTypeNameMap.put("DOUBLE PRECISION", Types.DOUBLE);
        _sqlTypeNameMap.put("INTEGER", Types.INTEGER);
        _sqlTypeNameMap.put("INT", Types.INTEGER);
        _sqlTypeNameMap.put("JAVA_OBJECT", Types.JAVA_OBJECT);
        _sqlTypeNameMap.put("LONGVARBINARY", Types.LONGVARBINARY);
        _sqlTypeNameMap.put("LONGVARCHAR", Types.LONGVARCHAR);
        _sqlTypeNameMap.put("NULL", Types.NULL);
        _sqlTypeNameMap.put("NUMERIC", Types.NUMERIC);
        _sqlTypeNameMap.put("OTHER", Types.OTHER);
        _sqlTypeNameMap.put("REAL", Types.REAL);
        _sqlTypeNameMap.put("REF", Types.REF);
        _sqlTypeNameMap.put("SMALLINT", Types.SMALLINT);
        _sqlTypeNameMap.put("STRUCT", Types.STRUCT);
        _sqlTypeNameMap.put("TEXT", Types.LONGVARCHAR);
        _sqlTypeNameMap.put("TIME", Types.TIME);
        _sqlTypeNameMap.put("TINYINT", Types.TINYINT);
        _sqlTypeNameMap.put("UNKNOWN", Types.OTHER);
        _sqlTypeNameMap.put("VARBINARY", Types.VARBINARY);
        _sqlTypeNameMap.put("VARCHAR", Types.VARCHAR);

        // Some databases call Types.TIMESTAMP "TIMESTAMP" and some call it "DATETIME"
        // however we always want to accept "DATETIME" which can be used unambiguously in schema.xml
        _sqlTypeNameMap.put("DATETIME", Types.TIMESTAMP);

        addSqlTypeNames(_sqlTypeNameMap);
    }

    protected Map<String, Integer> getSqlTypeNameMap()
    {
        return _sqlTypeNameMap;
    }

    private void initializeSqlTypeIntMap()
    {
        _sqlTypeIntMap.put(Types.ARRAY, "ARRAY");
        _sqlTypeIntMap.put(Types.BIGINT, "BIGINT");
        _sqlTypeIntMap.put(Types.BLOB, "BLOB");
        _sqlTypeIntMap.put(Types.CHAR, "CHAR");
        _sqlTypeIntMap.put(Types.CLOB, "CLOB");
        _sqlTypeIntMap.put(Types.DATALINK, "DATALINK");
        _sqlTypeIntMap.put(Types.DATE, "DATE");
        _sqlTypeIntMap.put(Types.DECIMAL, "DECIMAL");
        _sqlTypeIntMap.put(Types.DISTINCT, "DISTINCT");
        _sqlTypeIntMap.put(Types.INTEGER, "INTEGER");
        _sqlTypeIntMap.put(Types.JAVA_OBJECT, "JAVA_OBJECT");
        _sqlTypeIntMap.put(Types.NULL, "NULL");
        _sqlTypeIntMap.put(Types.NUMERIC, "NUMERIC");
        _sqlTypeIntMap.put(Types.OTHER, "OTHER");
        _sqlTypeIntMap.put(Types.REAL, "REAL");
        _sqlTypeIntMap.put(Types.REF, "REF");
        _sqlTypeIntMap.put(Types.SMALLINT, "SMALLINT");
        _sqlTypeIntMap.put(Types.STRUCT, "STRUCT");
        _sqlTypeIntMap.put(Types.TIME, "TIME");
        _sqlTypeIntMap.put(Types.TIMESTAMP, "TIMESTAMP");
        _sqlTypeIntMap.put(Types.TINYINT, "TINYINT");
        _sqlTypeIntMap.put(Types.VARBINARY, "VARBINARY");
        _sqlTypeIntMap.put(Types.VARCHAR, "VARCHAR");

        addSqlTypeInts(_sqlTypeIntMap);
    }


    protected abstract void addSqlTypeNames(Map<String, Integer> sqlTypeNameMap);
    protected abstract void addSqlTypeInts(Map<Integer, String> sqlTypeIntMap);

    public int sqlTypeIntFromSqlTypeName(String sqlTypeName)
    {
        Integer i = _sqlTypeNameMap.get(sqlTypeName);

        if (null != i)
            return i;
        else
        {
            LOG.info("Unknown SQL Type Name \"{}\"; using OTHER instead.", sqlTypeName);
            return Types.OTHER;
        }
    }

    @Nullable
    public String getSqlTypeName(JdbcType type)
    {
        if (Objects.requireNonNull(type) == JdbcType.GUID)
        {
            return getGuidType();
        }
        return _sqlTypeIntMap.get(type.sqlType);
    }

    public final @Nullable SQLFragment getSqlTypeNameAsSql(JdbcType type)
    {
        String sql = getSqlTypeName(type);
        if (null == sql)
            return null;
        SQLFragment ret = new SQLFragment();
        ret.setSqlUnsafe(sql);
        return ret;
    }

    // Override for alternative behavior
    @Nullable
    public String getSqlCastTypeName(JdbcType type)
    {
        return getSqlTypeName(type);
    }

    public final @Nullable SQLFragment getSqlCastTypeNameAsSql(JdbcType type)
    {
        String sql = getSqlCastTypeName(type);
        if (null == sql)
            return null;
        SQLFragment ret = new SQLFragment();
        ret.setSqlUnsafe(sql);
        return ret;
    }

    public abstract String getSqlTypeName(PropertyStorageSpec prop);

    public final SQLFragment getSqlTypeNameAsSql(PropertyStorageSpec prop)
    {
        SQLFragment ret = new SQLFragment();
        ret.setSqlUnsafe(getSqlTypeName(prop));
        return ret;
    }

    protected @Nullable SQLFragment getDatabaseMaintenanceSql()
    {
        return null;
    }

    // Return a ConnectionFactory only if the default behavior needs to be overridden. selfContained indicates that the
    // ResultSet will be fully consumed and closed within a single selector call (so the shared, ref-counted thread
    // connection can be borrowed and its state restored on release); when false, the connection escapes to the caller
    // as a live ResultSet/Stream and must therefore be an unshared connection whose lifetime the caller controls.
    public @Nullable ConnectionFactory getConnectionFactory(boolean useJdbcCaching, boolean selfContained, DbScope scope, SQLFragment sql)
    {
        return null;
    }

    /**
     * @return any additional information that should be sent to the mothership in the case of a SQLException
     */
    public String getExtraInfo(SQLException e)
    {
        return null;
    }

    public static boolean isCancelException(SQLException x)
    {
        String sqlState = x.getSQLState();
        if (null == sqlState)
            return false;
        return sqlState.equals("57014") || // Postgres
               sqlState.equalsIgnoreCase("HY008"); // SQLServer
    }

    /** Connection failures (class 08) and Postgres shutdown, crash, or failover (57P*) */
    public static boolean isConnectionLostException(SQLException x)
    {
        String sqlState = x.getSQLState();
        return null != sqlState && (sqlState.startsWith("08") || sqlState.startsWith("57P"));
    }


    public static boolean isTransactionException(Exception x)
    {
        if (x instanceof ConcurrencyFailureException)
            return true;
        if (x instanceof RuntimeSQLException)
            x = ((RuntimeSQLException)x).getSQLException();
        if (x instanceof SQLException)
        {
            String msg = Objects.toString(x.getMessage(), "");
            String state = Objects.toString(((SQLException) x).getSQLState(), "");
            return msg.toLowerCase().contains("deadlock") || state.startsWith("25") || state.startsWith("40");
        }
        return false;
    }

    public static boolean isObjectNotFoundException(Exception x)
    {
        SQLException sqlx = null;
        if (x instanceof BadSqlGrammarException)
            sqlx = ((BadSqlGrammarException)x).getSQLException();
        else if (x instanceof RuntimeSQLException)
            sqlx = ((RuntimeSQLException)x).getSQLException();
        else if (x instanceof SQLException)
            sqlx = (SQLException)x;
        if (null == sqlx)
            return false;
        String sqlstate = sqlx.getSQLState();
        return ("42P01".equals(sqlstate) || "42S02".equals(sqlstate) || "S0002".equals(sqlstate));
    }

    public static boolean isConfigurationException(Exception x)
    {
        SQLException sqlx = null;
        if (x instanceof RuntimeSQLException)
            sqlx = ((RuntimeSQLException)x).getSQLException();
        else if (x instanceof SQLException)
            sqlx = (SQLException)x;
        if (null == sqlx)
            return false;
        String sqlState = sqlx.getSQLState();
        if (null == sqlState)
            return false;
        return sqlState.equals("42501"); // Insufficient Privilege // TODO verify SQL Server
    }

    // JDBC driver has been loaded and first connection is about to be attempted. May be called multiple times on the
    // same driver.
    public void prepareDriver(Class<Driver> driverClass)
    {
    }

    // We're bootstrapping a new labkey database; do nothing by default
    public void prepareNewLabKeyDatabase(DbScope scope)
    {
    }

    // Core module is done upgrading. Do any required work in the core database, nothing by default.
    public void afterCoreUpgrade(ModuleContext context)
    {
    }

    // Called once on each LabKeyDataSource before any connections are attempted. Do not create connections in this
    // method otherwise the "other connections to this database" check will fail.
    public void prepare(LabKeyDataSource dataSource)
    {
    }

    // Do dialect-specific initialization work for this scope. This is called after prepare(LabKeyDataSource) and
    // after the "other connections to this database" check. Note: this might be called multiple times, for example,
    // during bootstrap or upgrade.
    public @Nullable String prepare(DbScope scope)
    {
        synchronized (this)
        {
            // prepare code may have changed state that requires a new stringHandler
            _stringHandler = null;
        }

        return null;
    }

    public abstract void prepareConnection(Connection conn) throws SQLException;

    // Called once when new scope is being prepared
    protected DialectStringHandler createStringHandler()
    {
        return new StandardDialectStringHandler();
    }

    // Override createStringHandler() instead
    public final synchronized DialectStringHandler getStringHandler()
    {
        if (null == _stringHandler)
            _stringHandler = createStringHandler();
        return _stringHandler;
    }

    public String quoteStringLiteral(String s)
    {
        return getStringHandler().quoteStringLiteral(s);
    }

    // Set of keywords returned by DatabaseMetaData.getMetaData() plus the SQL 2003 keywords
    protected Set<String> getJdbcKeywords(SqlExecutor executor) throws SQLException, IOException
    {
        Set<String> keywordSet = new CaseInsensitiveHashSet();
        keywordSet.addAll(KeywordCandidates.get().getSql2003Keywords());
        String keywords = executor.getConnection().getMetaData().getSQLKeywords();

        // Microsoft JDBC driver reports "within group" as a single keyword, so split it out
        for (String metadataKeyword : new CsvSet(keywords))
        {
            keywordSet.addAll(Arrays.asList(metadataKeyword.split(" ")));
        }

        return keywordSet;
    }

    // Human-readable product version number. Pass through by default; dialects should override this if they can provide
    // more useful product version information than what's returned from DatabaseMetaData.getDatabaseProductVersion().
    public @Nullable String getProductVersion(String dbmdProductVersion)
    {
        return dbmdProductVersion;
    }

    public abstract String getProductName();

    public abstract String getSQLScriptPath();

    /**
     * Adds dialect-specific SQL that re-selects a value (e.g., from an auto-increment column) at INSERT or UPDATE time,
     * returning it either as a result set (proposedVariable = null) or into a SQL variable (proposedVariable = not null).
     * Limitations: Can only select an INTEGER value from a single column where a single row has been inserted or updated.
     * In the future, we may enhance support for other scenarios, but that's not needed yet.
     *
     * @param sql And INSERT or UPDATE statement that needs re-selecting
     * @param column Column from which to reselect
     * @param proposedVariable Null to return a result set via code; Not null to select the value into a SQL variable
     * @return If proposedVariable is not null then actual variable used in the SQL. Otherwise, null. Callers using
     * proposedVariable must use the returned variable name in subsequent code, since it may differ from what was
     * proposed.
     */
    public abstract String addReselect(SQLFragment sql, ColumnInfo column, @Nullable String proposedVariable);

    // Could be INSERT, UPDATE, or DELETE statement
    public abstract @NotNull ResultSet executeWithResults(@NotNull PreparedStatement stmt) throws SQLException;

    private static final InClauseGenerator DEFAULT_GENERATOR = new ParameterMarkerInClauseGenerator();

    public InClauseGenerator getDefaultInClauseGenerator()
    {
        return DEFAULT_GENERATOR;
    }

    // Dialects that support temp-table IN clauses must override this method
    public InClauseGenerator getTempTableInClauseGenerator()
    {
        return null;
    }

    /**
     * Prefer {@link SQLFragment#appendInClause(SQLFragment, Collection, SqlDialect)}, which yields FALSE for an empty collection and negates correctly.
     * To negate, use {@link SQLFragment#appendNotInClause(SQLFragment, Collection, SqlDialect)}; don't append after NOT.
     */
    public final SQLFragment appendInClauseSql(SQLFragment sql, @NotNull Collection<?> params)
    {
        return appendInClauseSqlWithCustomInClauseGenerator(sql, params, getTempTableInClauseGenerator());
    }

    private static final Pattern NOT_SUFFIX = Pattern.compile("(?i)\\bNOT\\s*$");

    /**
     * Call directly only in cases where the default temp-table generator won't do, e.g., you need to apply a large IN clause in an external data source.
     * To negate, use {@link SQLFragment#appendNotInClause(SQLFragment, Collection, SqlDialect)}; don't append after NOT.
     */
    public final SQLFragment appendInClauseSqlWithCustomInClauseGenerator(SQLFragment sql, @NotNull Collection<?> params, @Nullable InClauseGenerator largeInClauseGenerator)
    {
        // Postgres renders 2+ values as "= ANY (?)" and an empty list as "IN (NULL)", so "x NOT" + IN clause is invalid or never matches
        assert !NOT_SUFFIX.matcher(sql.getSqlCharSequence()).find() : "Don't append an IN clause after NOT; use SQLFragment.appendNotInClause() instead";
        if (params.size() >= TEMP_TABLE_GENERATOR_MIN_SIZE && largeInClauseGenerator != null)
        {
            SQLFragment ret = largeInClauseGenerator.appendInClauseSql(sql, params);
            if (null != ret)
                return ret;
        }
        return getDefaultInClauseGenerator().appendInClauseSql(sql, params);
    }

    public SQLFragment appendCaseInsensitiveLikeClause(SQLFragment sql, @NotNull String matchStr, @Nullable String wildcardPrefix, @Nullable String wildcardSuffix, char escapeChar)
    {
        String prefix = wildcardPrefix != null ? wildcardPrefix : "";
        String suffix = wildcardSuffix != null ? wildcardSuffix : "";
        String prefixLike = prefix + CompareType.escapeLikePattern(matchStr, escapeChar) + suffix;
        // Printable ASCII only, and no quote or backslash, so the character can't end the string literal (MySQL treats backslash as an escape)
        if (escapeChar <= ' ' || escapeChar > '~' || escapeChar == '\'' || escapeChar == '\\')
            throw new IllegalArgumentException("Unsupported LIKE escape character: " + escapeChar);
        SQLFragment escapeToken = new SQLFragment();
        escapeToken.setSqlUnsafe(" ESCAPE '" + escapeChar + "'");
        sql.unsafeAppend(" ")
            .append(getCaseInsensitiveLikeOperatorAsSql())
            .unsafeAppend(" ")
            .appendValue(prefixLike)
            .append(escapeToken);
        return sql;
    }

    public SQLFragment appendCaseInsensitiveLikeClause(SQLFragment sql, @NotNull String matchStr, @Nullable String wildcardPrefix, @Nullable String wildcardSuffix)
    {
        return appendCaseInsensitiveLikeClause(sql, matchStr, wildcardPrefix, wildcardSuffix, '!');
    }

    public SQLFragment appendCaseInsensitiveLikeClause(SQLFragment sql, @NotNull String matchStr)
    {
        return appendCaseInsensitiveLikeClause(sql, matchStr, "%", "%", '!');
    }

    public SQLFragment appendCaseInsensitiveStartsWith(SQLFragment sql, @NotNull String matchStr)
    {
        return appendCaseInsensitiveLikeClause(sql, matchStr, null, "%", '!');
    }

    public SQLFragment appendCaseInsensitiveEndsWith(SQLFragment sql, @NotNull String matchStr)
    {
        return appendCaseInsensitiveLikeClause(sql, matchStr, "%", null, '!');
    }

    public abstract boolean requiresStatementMaxRows();

    /**
     * Limit a SELECT query to the specified number of rows (Table.ALL_ROWS == no limit).
     * @param sql a SELECT query
     * @param maxRows return the first maxRows number of rows (Table.ALL_ROWS == no limit).
     * @return the query
     */
    public abstract SQLFragment limitRows(SQLFragment sql, int maxRows);

    /**
     * Composes the fragments into a SQL query that will be limited by rowCount
     * starting at the given 0-based offset.
     *
     * @param select must not be null
     * @param from must not be null
     * @param filter may be null
     * @param order may be null
     * @param groupBy may be null
     * @param maxRows Table.ALL_ROWS means all rows, 0 (Table.NO_ROWS) means no rows, > 0 limits result set
     * @param offset 0 based   @return the query
     */
    public abstract SQLFragment limitRows(SQLFragment select, SQLFragment from, SQLFragment filter, SQLFragment order, SQLFragment groupBy, int maxRows, long offset);

    /** Does the dialect support limitRows() with an offset? */
    public abstract boolean supportsOffset();

    public abstract boolean supportsComments();

    /**
     * Build a SQL statement that invokes a stored procedure. The schema and procedure names are safely
     * quoted and escaped via {@link #getProcedureSelectName} before delegating to the dialect-specific
     * {@link #doExecute}, so it is safe to pass less-trusted names. Names with special characters or
     * reserved words are quoted; plain legal identifiers are emitted bare. Throws
     * {@link IllegalArgumentException} if a name contains a control character or is otherwise malformed.
     */
    public final SQLFragment execute(DbSchema schema, String procedureName, SQLFragment parameters)
    {
        return doExecute(getProcedureSelectName(schema.getName(), procedureName), parameters);
    }

    /**
     * Dialect-specific worker for {@link #execute} that builds the procedure invocation SQL around the
     * already-quoted, schema-qualified {@code qualifiedProcName}. Always invoke {@code execute()}, never this method.
     */
    protected abstract SQLFragment doExecute(SQLFragment qualifiedProcName, SQLFragment parameters);

    /**
     * Build a safely quoted, schema-qualified name for invoking a stored procedure/function in a CALL/EXEC/SELECT statement.
     */
    protected SQLFragment getProcedureSelectName(String schemaName, String procName)
    {
        return new SQLFragment().appendDottedIdentifiers(quoteProcedureIdentifier(schemaName), quoteProcedureIdentifier(procName));
    }

    private String quoteProcedureIdentifier(String id)
    {
        // The schema and procedure names are separate parameters, so a single component may not itself
        // contain a '.' -- a dotted name is an ambiguous (possibly smuggled) schema-qualified reference.
        if (id.indexOf('.') >= 0)
            throw new IllegalArgumentException("Procedure schema/name may not contain '.': " + id);
        return shouldQuoteIdentifier(id) ? quoteIdentifier(id) : id;
    }

    public abstract String concatenate(String... args);

    public abstract SQLFragment concatenate(SQLFragment... args);

    /**
     * Return the operator which, in addition to the usual LIKE things ('%' and '_'), also supports
     * character classes. (i.e. [abc] matching a,b or c)
     * If you do not need the functionality of character classes, then "LIKE" will work just fine with all SQL dialects.
     */
    public abstract String getCharClassLikeOperator();

    public final SQLFragment getCharClassLikeOperatorAsSql()
    {
        SQLFragment ret = new SQLFragment();
        ret.setSqlUnsafe(getCharClassLikeOperator());
        return ret;
    }

    public abstract String getCaseInsensitiveLikeOperator();

    public final SQLFragment getCaseInsensitiveLikeOperatorAsSql()
    {
        SQLFragment ret = new SQLFragment();
        ret.setSqlUnsafe(getCaseInsensitiveLikeOperator());
        return ret;
    }

    public abstract String getVarcharLengthFunction();

    public final SQLFragment getVarcharLengthFunctionAsSql()
    {
        SQLFragment ret = new SQLFragment();
        ret.setSqlUnsafe(getVarcharLengthFunction());
        return ret;
    }

    public abstract String getStdDevFunction();
    public abstract String getStdDevPopFunction();
    public abstract String getVarianceFunction();
    public abstract String getVarPopFunction();
    public abstract String getMedianFunction();

    public abstract String getClobLengthFunction();

    /** Literal string search, no wildcards supported */
    public abstract SQLFragment getStringIndexOfFunction(SQLFragment toFind, SQLFragment toSearch);

    public abstract String getSubstringFunction(String s, String start, String length);

    public abstract SQLFragment getSubstringFunction(SQLFragment s, SQLFragment start, SQLFragment length);

    public String getXorOperator()
    {
        return "^";
    }

    /**
     * Converts a boolean SQL expression into an expression that can be selected. Example fragments that could be passed:
     * <pre>
     * {@code
     *     EXISTS (SELECT 1 FROM core.Users)
     *     EXISTS (SELECT * FROM comm.Messages WHERE CreatedBy = ?) OR EXISTS (SELECT * FROM comm.Pages WHERE CreatedBy = ?)")
     *     FieldName LIKE '%[A-Za-z0-9]%'
     * }
     * </pre>
     * The method wraps the fragment with syntax required by this database to produce a SQL statement that can be used with SELECT.
     * For example, PostgreSQL can SELECT boolean expressions directly, but SQL Server can't... it requires wrapping with a CASE statement.
     */
    public abstract SQLFragment wrapBooleanExpression(SQLFragment booleanSql);

    public abstract boolean supportsGroupConcat();

    // GroupConcat is usable as an aggregate function within a GROUP BY
    public SQLFragment getGroupConcat(SQLFragment sql, boolean distinct, boolean sorted)
    {
        return getGroupConcat(sql, distinct, sorted, ",");
    }

    /**
     * GroupConcat is usable as an aggregate function within a GROUP BY
     *
     * @param delimiter Simple Java string to use as a delimiter (not SQL!)
     * @return SQLFragment holding dialect-specific GROUP_CONCAT expression
     */
    public final SQLFragment getGroupConcat(SQLFragment sql, boolean distinct, boolean sorted, @NotNull String delimiter)
    {
        SQLFragment delimiterFrag = new SQLFragment().appendStringLiteral(delimiter, this);
        return getGroupConcat(sql, distinct, sorted, new SQLFragment(delimiterFrag));
    }

    /**
     * GroupConcat is usable as an aggregate function within a GROUP BY
     *
     * @param delimiterSQL SQL expression to use as a delimiter
     * @return SQLFragment holding dialect-specific GROUP_CONCAT expression
     */
    public final SQLFragment getGroupConcat(SQLFragment sql, boolean distinct, boolean sorted, @NotNull SQLFragment delimiterSQL)
    {
        return getGroupConcat(sql, distinct, sorted, delimiterSQL, false);
    }

    /**
     * @param includeNulls whether to include null values as empty strings between delimiters
     */
    public abstract SQLFragment getGroupConcat(SQLFragment sql, boolean distinct, boolean sorted, @NotNull SQLFragment delimiterSQL, boolean includeNulls);

    public boolean supportsGroupConcatSubSelect()
    {
        return true;
    }

    /** Whether the dialect supports {@link #appendLateralJoin} */
    public boolean supportsLateralJoin()
    {
        return false;
    }

    /** Append a join to an aliased subquery that references earlier FROM items; the correlation lives in the subquery, so there's no join condition */
    public void appendLateralJoin(SQLFragment sql, LookupColumn.JoinType joinType, SQLFragment aliasedSubquery)
    {
        throw new UnsupportedOperationException("Lateral joins are not supported by " + getProductName());
    }

    // SelectConcat returns SQL that will generate a comma separated list of the results from the passed in select SQL.
    // This is not generally usable within a GROUP BY. Include distinct, order by, etc. in the selectSql if desired
    public abstract SQLFragment getSelectConcat(SQLFragment selectSql, String delimiter);

    public final void runSql(String script, DbSchema schema, String sql, ModuleContext moduleContext, @Nullable Connection conn)
    {
        SqlScriptExecutor parser = new SqlScriptExecutor(script, sql, getSQLScriptSplitPattern(), getSQLScriptProcPattern(), schema, moduleContext, conn);
        parser.execute();
    }

    protected abstract @Nullable Pattern getSQLScriptSplitPattern();

    /**
     * @return A dialect-specific regex pattern for finding an executeJavaCode stored procedure call in a SQL script.
     *         The regex must match either procedure name plus the associated parameters and define these specific capturing groups:
     *              Group 1: executeJavaCode procedure name and parameter
     *              Group 2: executeJavaCode parameter value
     */
    protected abstract @NotNull Pattern getSQLScriptProcPattern();

    /**
     * Database that's created by default on this database server. This is the database to which we'll connect if the
     * specified labkey database doesn't exist and we need to create it.
     */
    public abstract String getDefaultDatabaseName();

    public abstract String getDefaultDateTimeDataType();

    public final SQLFragment getDefaultDateTimeDataTypeAsSql()
    {
        SQLFragment ret = new SQLFragment();
        ret.setSqlUnsafe(getDefaultDateTimeDataType());
        return ret;
    }

    public abstract String getUniqueIdentType();

    public final SQLFragment getUniqueIdentTypeAsSql()
    {
        SQLFragment ret = new SQLFragment();
        ret.setSqlUnsafe(getUniqueIdentType());
        return ret;
    }

    public abstract String getGuidType();

    public final SQLFragment getGuidTypeAsSql()
    {
        SQLFragment ret = new SQLFragment();
        ret.setSqlUnsafe(getGuidType());
        return ret;
    }

    public abstract String getLsidType();

    public final SQLFragment getLsidTypeAsSql()
    {
        SQLFragment ret = new SQLFragment();
        ret.setSqlUnsafe(getLsidType());
        return ret;
    }

    public abstract String getTempTableKeyword();

    public final SQLFragment getTempTableKeywordAsSql()
    {
        SQLFragment ret = new SQLFragment();
        ret.setSqlUnsafe(getTempTableKeyword());
        return ret;
    }

    public abstract String getTempTablePrefix();

    public abstract String getGlobalTempTablePrefix();

    public abstract boolean isNoDatabaseException(SQLException e);

    public abstract boolean isSortableDataType(String sqlDataTypeName);

    public abstract String getDropIndexCommand(String tableName, String indexName);

    public abstract String getCreateDatabaseSql(String dbName);

    public abstract String getTruncateSql(String tableName);

    public abstract String getCreateSchemaSql(String schemaName);

    /**
     * @param part the java.util.Calendar field for the unit of time, such as Calendar.DATE or Calendar.MINUTE
     * @deprecated Use {@link #getDateDiff(int, SQLFragment, SQLFragment)}.
     */
    @Deprecated
    public abstract String getDateDiff(int part, String value1, String value2);

    /** @param part the java.util.Calendar field for the unit of time, such as Calendar.DATE or Calendar.MINUTE */
    public abstract SQLFragment getDateDiff(int part, SQLFragment value1, SQLFragment value2);

    /** @param part the java.util.Calendar field for the unit of time, such as Calendar.DATE or Calendar.MINUTE */
    public abstract String getDatePart(int part, String value);

    public final SQLFragment getDatePartAsSql(int part, String value)
    {
        SQLFragment ret = new SQLFragment();
        ret.setSqlUnsafe(getDatePart(part, value));
        return ret;
    }

    public SQLFragment getDatePart(int part, SQLFragment value)
    {
        SQLFragment datePartExpr = new SQLFragment(value);
        datePartExpr.setSqlUnsafe(getDatePart(part, datePartExpr.getRawSQL()));
        return datePartExpr;
    }

    /** @param expression The expression with datetime value for which a date value is desired */
    public abstract String getDateTimeToDateCast(String expression);

    public abstract String getDateTimeToTimeCast(String expression);

    /** @param expression The expression with datetime value for which a date value is desired */
    public SQLFragment getDateTimeToDateCast(SQLFragment expression)
    {
        SQLFragment cast = new SQLFragment(expression);
        cast.setSqlUnsafe(getDateTimeToDateCast(cast.getRawSQL()));
        return cast;
    }

    public SQLFragment getVarcharCast(SQLFragment expression)
    {
        SQLFragment cast = new SQLFragment(expression);
        cast.setSqlUnsafe( "CAST(" + cast.getRawSQL() + " AS " + getSqlCastTypeName(JdbcType.VARCHAR) + ")");
        return cast;
    }

    public SQLFragment getNumericCast(SQLFragment expression)
    {
        SQLFragment cast = new SQLFragment(expression);
        cast.setSqlUnsafe("CAST(" + cast.getRawSQL() + " AS NUMERIC)");
        return cast;
    }

    public abstract String getRoundFunction(String valueToRound);


    // does provider support ROUND(double,x) where x != 0
    public abstract boolean supportsRoundDouble();

    /**
     * Does the dialect have native greatest() and least() methods, in which case they will be passed through,
     * or should an alternate explicit SQL construct be used instead?
     */
    public abstract boolean supportsNativeGreatestAndLeast();

    /**
     * The alternate SQL construct to use for dialects without native support for greatest() and least()
     * @param method "greatest" or "least"
     * @param arguments Arguments passed from the LK SQL
     * @return the dialect equivalent SQLFragrment
     */
    public SQLFragment getGreatestAndLeastSQL(String method, SQLFragment... arguments)
    {
        throw new UnsupportedOperationException(getClass().getSimpleName() + " does not implement");
    }

    public boolean supportsIsNumeric()
    {
        return false;
    }

    public SQLFragment isNumericExpr(SQLFragment expression)
    {
        throw new UnsupportedOperationException(getClass().getSimpleName() + " does not implement");
    }

    /**
     * ISO 8601 week number, 1 to 53: weeks start Monday and week 1 is the week holding the year's first Thursday.
     * A week belongs to whichever year owns its Thursday, so Jan 1-3 can number as week 52 or 53 of the prior year (2027-01-01 is week 53) and Dec 29-31 as week 1 of the next.
     */
    public SQLFragment weekIsoExpr(SQLFragment expression)
    {
        throw new UnsupportedOperationException(getClass().getSimpleName() + " does not implement");
    }

    /**
     * Does the dialect natively support the standard "IS [NOT] DISTINCT FROM" predicate? PostgreSQL and Snowflake
     * do; SQL Server, MySQL, and Oracle do not (SQL Server added GREATEST/LEAST in recent versions but has never
     * added this predicate). Dialects that return false here get a portable CASE-based rewrite instead; see
     * Method.IsDistinctFromMethodInfo.
     */
    public boolean supportsNativeIsDistinctFrom()
    {
        return false;
    }

    /**
     * US week number, 1 to 54: weeks start Sunday and week 1 is whatever week holds Jan 1, so the first and last weeks of a year are both partial.
     * Every date numbers within its own calendar year, so Jan 1 is always week 1. Matches SQL Server's DATEPART(week, x) under the default DATEFIRST 7.
     */
    public SQLFragment weekUsExpr(SQLFragment expression)
    {
        throw new UnsupportedOperationException(getClass().getSimpleName() + " does not implement");
    }

    public void handleCreateDatabaseException(SQLException e) throws ServletException
    {
        throw(new ServletException("Can't create database", e));
    }

    /**
     * Wrap one or more INSERT statements to allow explicit specification
     * of values for auto-incrementing columns (e.g. IDENTITY in SQL Server
     * or SERIAL in Postgres). The input StringBuilder is modified to
     * wrap the statements in dialect-specific code to allow this.
     *
     * @param statements the insert statements. If more than one,
     *                   they must have been joined by appendStatement
     *                   and must all refer to the same table.
     * @param tinfo      table used in the insert(s)
     */
    public abstract void overrideAutoIncrement(StringBuilder statements, TableInfo tinfo);

    protected String getSystemTableNames()
    {
        return "";
    }

    private final Set<String> systemTableSet = Sets.newCaseInsensitiveHashSet(new CsvSet(getSystemTableNames()));

    public boolean isSystemTable(String tableName)
    {
        return systemTableSet.contains(tableName);
    }

    // Default value for the "Schemas to Exclude" box on the test data source page
    public @NotNull String getDefaultSchemasToExcludeFromTesting()
    {
        return "";
    }

    // Default value for the "Tables to Exclude" box on the test data source page
    public @NotNull String getDefaultTablesToExcludeFromTesting()
    {
        return "";
    }

    public abstract boolean isSystemSchema(String schemaName);

    public boolean isReserved(String word)
    {
        return _reservedWordSet.contains(word);
    }

    public SQLFragment getColumnSelectName(String columnName)
    {
        // Special case "*"... otherwise, just makeLegalIdentifier()
        if ("*".equals(columnName))
            return SQLFragment.unsafe("*");
        else
            return new SQLFragment().appendIdentifier(makeLegalIdentifier(columnName));
    }

    private final Map<String,Boolean> _validatedIds = new HashMap<>();

    private boolean validateIdentifier(DatabaseIdentifier id)
    {
        if (LOG.isTraceEnabled())
        {
            final var me = this;
            return _validatedIds.computeIfAbsent(id.getId(), _ ->
            {
                var optScope = DbScope.getDbScopesToTest().stream().filter(s -> s.getSqlDialect().getClass() == me.getClass()).findFirst();
                if (optScope.isPresent())
                {
                    SQLFragment sql = SQLFragment.unsafe("SELECT NULL AS ").appendIdentifier(id);
                    try (var results = new SqlSelector(optScope.get(), sql).getResultSet(false))
                    {
                        assert id.getId().equals(results.getMetaData().getColumnName(1));
                    }
                    catch (SQLException e)
                    {
                        throw new RuntimeException(e);
                    }
                }
                return true;
            });
        }
        return true;
    }

    // dialect is just for debugging reference
    protected record _DatabaseIdentifier(String id, SQLFragment sql, SqlDialect dialect) implements DatabaseIdentifier
    {
        public _DatabaseIdentifier(String id, String sql, SqlDialect dialect)
        {
            this(id, new SQLFragment().appendIdentifier(sql), dialect);
            assert null==dialect || dialect.validateIdentifier(this);
        }

        @Override
        public String getId()
        {
            return id;
        }

        @Override
        public SQLFragment getSql()
        {
            return sql;
        }

        @Override
        public @NotNull String toString()
        {
            assert false : "[id=" + id + " sql=" + sql.getRawSQL() + "]";
            return "[id=" + id + " sql=" + sql.getRawSQL() + "]";
        }
    }

    // Use this method to wrap a name provided by the database for an existing object (schema, table, column etc).
    // In this case the name must be preserved exactly as-is.
    public DatabaseIdentifier makeIdentifierFromMetaDataName(String metaDataName)
    {
        return new _DatabaseIdentifier(metaDataName, quoteIdentifier(metaDataName), this);
    }

    // Create a DatabaseIdentifier for the desired alias
    public DatabaseIdentifier makeDatabaseIdentifier(String alias)
    {
        if (isIdentifierTooLong(alias))
            throw new UnsupportedOperationException("Name is too long: " + alias);


        // what we want:
        //   SQLFragment quoted = new SQLFragment().appendIdentifier(quoteIdentifier(alias));
        //   return new _DatabaseIdentifier(alias, quoted, this);
        return new _DatabaseIdentifier(alias, makeLegalIdentifier(alias), this);
    }

    /* ONLY use for special cases! */
    public static DatabaseIdentifier makeDatabaseIdentifier(String alias, SQLFragment sql)
    {
        return new _DatabaseIdentifier(alias, sql, null);
    }

    // If necessary, quote identifier
    @Deprecated
    public String makeLegalIdentifier(String id)
    {
        if (shouldQuoteIdentifier(id))
            return quoteIdentifier(id);
        else
            return id;
    }

    public String makeLegalIdentifierName(String id)
    {
        return id;
    }

    // Escape quotes and quote the identifier
    public String quoteIdentifier(String id)
    {
        // Be defensive: NUL/CR/LF, DEL, and other non-printable control characters in an identifier
        // would either be silently truncated by the driver (SQL Server on NUL) or surface as an
        // opaque JDBC error. Reject them here with a clear message before any bytes leave the JVM.
        // Character.isISOControl covers the C0 (0x00-0x1F) and C1 (0x7F-0x9F) control ranges; tab is
        // the one control character we tolerate.
        for (int i = 0, len = id.length(); i < len; i++)
        {
            char c = id.charAt(i);
            if (Character.isISOControl(c) && c != '\t')
                throw new IllegalArgumentException("Identifier contains illegal control character (0x" + Integer.toHexString(c) + "): " + id);
        }
        return "\"" + Strings.CS.replace(id, "\"", "\"\"") + "\"";
    }


    protected boolean shouldQuoteIdentifier(String id)
    {
        return isReserved(id) || !isLegalName(id);
    }

    public boolean isLegalName(String str)
    {
        int length = str.length();
        for (int i = 0; i < length; i++)
        {
            if (!isLegalNameChar(str.charAt(i), i == 0))
                return false;
        }
        return true;
    }

    public boolean isLegalNameChar(char ch, boolean first)
    {
        // quick check
        if (ch >= 'A' && ch <= 'Z' || ch >= 'a' && ch <= 'z')
            return true;
        if (!first && ch >= '0' && ch <= '9')
            return true;

        // TODO be more lenient here (allow more unicode characters as "legal")
        return ch == '_';
    }

    public String legalNameFromName(String str)
    {
        int i;
        char ch=0;

        int length = str.length();
        for (i = 0; i < length; i ++)
        {
            ch = str.charAt(i);
            if (!isLegalNameChar(ch, i==0))
                break;
        }
        if (i==length)
            return str;

        StringBuilder sb = new StringBuilder(length+20);
        if (i==0)
        {
            sb.append("X_");
            if (isLegalNameChar(ch, false))
            {
                sb.append(ch);
                i++;
            }
        }
        else
        {
            sb.append(str, 0, i);
        }

        for ( ; i < length ; i ++)
        {
            ch = str.charAt(i);
            boolean isLegal = isLegalNameChar(ch, false);
            if (isLegal)
            {
                sb.append(ch);
            }
            else
            {
                switch (ch)
                {
                    case '+' : sb.append("_plus_"); break;
                    case '-' : sb.append("_minus_"); break;
                    case '(' : sb.append("_lp_"); break;
                    case ')' : sb.append("_rp_"); break;
                    case '/' : sb.append("_fs_"); break;
                    case '\\' : sb.append("_bs_"); break;
                    case '&' : sb.append("_amp_"); break;
                    case '<' : sb.append("_lt_"); break;
                    case '>' : sb.append("_gt_"); break;
                    default: sb.append("_"); break;
                }
            }
        }
        var ret = sb.toString();
        assert isLegalName(ret);
        return ret;
    }

    public String makeLegalName(String str, boolean truncate, int reserveCount)
    {
        String ret = legalNameFromName(str);
        if (isReserved(ret))
            ret = ret + "_";
        int length = ret.length();
        if (0 == length)
            ret = "X_";
        ret = makeLegalIdentifierName(ret);
        ret = truncate ? truncate(ret, reserveCount) : ret;
        assert isLegalName(ret);
        return ret;
    }

    public String makeLegalName(FieldKey key, int reserveCount)
    {
        if (key.getParent() == null)
            return makeLegalName(key.getName(), true, reserveCount);
        StringBuilder sb = new StringBuilder();
        String connector = "";
        for (String part : key.getParts())
        {
            sb.append(connector);
            sb.append(legalNameFromName(part));
            connector = "_";
        }
        var ret = truncate(sb.toString(), reserveCount);
        assert isLegalName(ret);
        return ret;
    }

    // For internal use only
    protected int getIdentifierMaxCharLength()
    {
        return 63;
    }

    public boolean isIdentifierTooLong(String identifier)
    {
        return identifier.length() > getIdentifierMaxCharLength();
    }

    public String truncateAndJoin(String... parts)
    {
        int length = getIdentifierMaxCharLength();
        String ret = String.join("$", parts);

        if (ret.length() > length)
        {
            StringBuilder sb = new StringBuilder(length);
            int partsLength = parts.length;
            int remainingLength = length - partsLength + 1; // Make room for dollar signs
            for (int i = 0; i < partsLength; i++)
            {
                String truncated = truncateCharacters(parts[i], remainingLength / (partsLength - i));
                if (i > 0)
                    sb.append("$");
                sb.append(truncated);
                remainingLength -= truncated.length();
            }
            ret = sb.toString();
            assert ret.length() <= length;
        }

        return ret;
    }

    /**
     * Override to implement database-specific truncation rules
     */
    public String truncate(String str, int reserved)
    {
        return truncateCharacters(str, getIdentifierMaxCharLength() - reserved);
    }

    private static String truncateCharacters(String str, int maxLength)
    {
        if (maxLength < 11)
            throw new IllegalStateException("maxLength for legal name too small: " + maxLength);
        int len = str.length();
        if (len > maxLength)
        {
            String prefix = generateIdentifierPrefix(str);
            str = prefix + StringUtilsLabKey.rightSurrogatePairFriendly(str, maxLength - prefix.length());
        }
        assert str.length() <= maxLength;
        assert !StringUtilsLabKey.hasBrokenSurrogate(str);
        return str;
    }

    // Prefix is the string's first character followed by a full-string hash.
    protected static String generateIdentifierPrefix(String str)
    {
        String hash = String.valueOf(str.hashCode() & 0x7fffffff);
        char firstChar = str.charAt(0);
        String prefix;
        if (Character.isHighSurrogate(firstChar)) // Don't split a surrogate pair
            prefix = "" + firstChar + str.charAt(1) + hash;
        else
            prefix = firstChar + hash;
        return prefix;
    }

    public void testDialectKeywords(SqlExecutor executor)
    {
        Set<String> candidates = KeywordCandidates.get().getCandidates();
        Set<String> shouldAdd = new TreeSet<>();
        Set<String> shouldRemove = new TreeSet<>();

        // First, test the test: execute the test SQL with an identifier that definitely isn't a keyword. If this
        // fails, there's a syntax issue with the test SQL.
        if (isKeyword(executor, "abcdefghi"))
            throw new IllegalStateException("Legitimate identifier generated an error on " + getProductName());

        for (String candidate : candidates)
        {
            boolean reserved = isKeyword(executor, candidate);

            if (isReserved(candidate) != reserved)
            {
                if (reserved)
                {
                    if (!_reservedWordSet.contains(candidate))
                        shouldAdd.add(candidate);
                }
                else
                {
                    if (_reservedWordSet.contains(candidate))
                        shouldRemove.add(candidate);
                }
            }
        }

        if (!shouldAdd.isEmpty())
            throw new IllegalStateException("Need to add " + StringUtilsLabKey.pluralize(shouldAdd.size(), "keyword") + " to " + getProductName() + " reserved word list: " + shouldAdd);

        if (!shouldRemove.isEmpty())
            LOG.info("Should remove {} from {} reserved word list: {}", StringUtilsLabKey.pluralize(shouldRemove.size(), "keyword"), getClass().getName(), shouldRemove);
    }


    protected boolean isKeyword(SqlExecutor executor, String candidate)
    {
        SQLFragment sql = getIdentifierTestSql(candidate);

        try
        {
            executor.execute(sql);
            return false;
        }
        catch (Exception e)
        {
            return true;
        }
    }

    public void testKeywordCandidates(SqlExecutor executor) throws IOException, SQLException
    {
        Set<String> jdbcKeywords = getJdbcKeywords(executor);

        if (!KeywordCandidates.get().containsAll(jdbcKeywords, getProductName()))
            throw new IllegalStateException("JDBC keywords from " + getProductName() + " are not all in the keyword candidate list (sqlKeywords.txt). See log for details.");

        if (!KeywordCandidates.get().containsAll(_reservedWordSet, getProductName()))
            throw new IllegalStateException(getProductName() + " reserved words are not all in the keyword candidate list (sqlKeywords.txt). See log for details.");
    }

    protected SQLFragment getIdentifierTestSql(String candidate)
    {
        // Candidates must stay unquoted, and appendIdentifier() rejects some of them (e.g., end-exec)
        SQLFragment id = new SQLFragment();
        id.setSqlUnsafe(candidate);
        SQLFragment name = new SQLFragment();
        name.setSqlUnsafe(getTempTablePrefix() + candidate);

        return new SQLFragment()
            .unsafeAppend("SELECT ").append(id).unsafeAppend(" FROM (SELECT 1 AS ").append(id).unsafeAppend(") x ORDER BY ").append(id).appendEOS()
            .unsafeAppend("CREATE ").append(getTempTableKeywordAsSql()).unsafeAppend(" TABLE ").append(name).unsafeAppend(" (").append(id).unsafeAppend(" VARCHAR(50))").appendEOS()
            .unsafeAppend("DROP TABLE ").append(name).appendEOS();
    }

    public final void checkSqlScript(String sql) throws SQLSyntaxException
    {
        // SQL script writers can choose to bypass our normal syntax checking by including a @SkipLabKeySyntaxCheck "annotation"
        // in a comment somewhere in the file. While typically not recommended, this is helpful in cases where clients or third
        // parties provide us SQL scripts that don't conform to our rules.
        if (sql.contains("@SkipLabKeySyntaxCheck"))
            return;

        Collection<String> errors = new ArrayList<>();

        try
        {
            String noComments = new SqlScanner(sql).stripComments().toString();
            String lowerNoComments = noComments.toLowerCase();
            String lowerNoCommentsNoWhiteSpace = lowerNoComments.replaceAll("\\s", "");

            if (lowerNoCommentsNoWhiteSpace.contains("primarykey,"))
                errors.add("Do not designate PRIMARY KEY on the column definition line; this creates a PK with an arbitrary name, making it more difficult to change later. Instead, create the PK as a named constraint (e.g., PK_MyTable).");

            checkSqlScript(lowerNoComments, lowerNoCommentsNoWhiteSpace, errors);
        }
        catch (Exception e)
        {
            errors.add(e.getMessage());
        }

        if (!errors.isEmpty())
            throw new SQLSyntaxException(errors);
    }


    abstract protected void checkSqlScript(String lowerNoComments, String lowerNoCommentsNoWhiteSpace, Collection<String> errors);

    public String getJDBCArrayType(Object object)
    {
        return StringUtils.lowerCase(getSqlTypeNameFromObject(object));
    }

    public String getJDBCArrayType(Object[] array)
    {
        String typeName;
        if (array.length == 0 || array[0] == null)
        {
            // Handle empty arrays by inferring the SQL element type from the Java component type.
            // Primary target is String[0], but handle a reasonable set of common types defensively.
            Class<?> componentType = array.getClass().getComponentType();
            if (String.class.equals(componentType))
            {
                // Use dialect mapping for a String instance
                typeName = getJDBCArrayType("");
            }
            else if (Integer.class.equals(componentType))
            {
                typeName = getJDBCArrayType(0);
            }
            else if (Long.class.equals(componentType))
            {
                typeName = getJDBCArrayType(0L);
            }
            else if (Double.class.equals(componentType))
            {
                typeName = getJDBCArrayType(0.0d);
            }
            else if (Float.class.equals(componentType))
            {
                typeName = getJDBCArrayType(0.0f);
            }
            else if (Boolean.class.equals(componentType))
            {
                typeName = getJDBCArrayType(Boolean.FALSE);
            }
            else
            {
                // Fallback to VARCHAR which is the safest for most text use-cases
                typeName = getSqlTypeName(JdbcType.VARCHAR);
                if (typeName != null)
                    typeName = typeName.toLowerCase();
            }
        }
        else
        {
            typeName = getJDBCArrayType(array[0]);
        }

        return typeName;
    }

    public Collection<String> getScriptWarnings(String name, String sql)
    {
        return Collections.emptyList();
    }

    private static final TableResolver STANDARD_TABLE_RESOLVER = new StandardTableResolver();

    public TableResolver getTableResolver()
    {
        return STANDARD_TABLE_RESOLVER;
    }

    public final void addTableInfoFactories(Map<String, SchemaTableInfoFactory> map, DbScope scope, String schemaName) throws SQLException
    {
        getTableResolver().addTableInfoFactories(map, scope, schemaName);
    }

    public final ForeignKeyResolver getForeignKeyResolver(DbScope scope, @Nullable String schemaName, @Nullable String tableName)
    {
        return getTableResolver().getForeignKeyResolver(scope, schemaName, tableName);
    }

    /** Selects the locator's table's foreign keys as a {@link DatabaseMetaData#getImportedKeys} result set, ordered by PK table, FK_NAME, KEY_SEQ */
    public JdbcMetaDataSelector getImportedKeysSelector(JdbcMetaDataLocator locator)
    {
        return new JdbcMetaDataSelector(locator, (dbmd, l) -> dbmd.getImportedKeys(l.getCatalogName(), l.getSchemaName(), l.getTableName()));
    }

    // Pass-through by default. Dialects can override if they need special handling.
    public JdbcMetaDataResultSetFactory getJdbcMetaDataResultSetFactory(JdbcMetaDataResultSetFactory jdbcMetaDataResultSetFactory)
    {
        return jdbcMetaDataResultSetFactory;
    }

    public abstract boolean canExecuteUpgradeScripts();

    public DatabaseMetaData wrapDatabaseMetaData(DatabaseMetaData md, DbScope scope)
    {
        return md;
    }

    /** Not all databases support checking of indices on non-tables (such as views) */
    public boolean canCheckIndices(TableInfo ti)
    {
        return true;
    }

    /** @return null if dialect doesn't support this feature, otherwise the SQL to get the size of the specified DB in bytes */
    @Nullable
    public SQLFragment getDatabaseSizeSql(String databaseName)
    {
        return null;
    }

    public ResultSet getSchemas(DatabaseMetaData dbmd, String databaseName) throws SQLException
    {
        // TODO: On develop, consider calling getSchemas(databaseName, null) by default and eliminating Snowflake override
        return dbmd.getSchemas();
    }

    protected static class SQLSyntaxException extends SQLException
    {
        private final Collection<String> _errors;

        protected SQLSyntaxException(Collection<String> errors)
        {
            _errors = errors;
        }

        @Override
        public String getMessage()
        {
            return StringUtils.join(_errors.iterator(), '\n');
        }
    }

    public SQLFragment getAnalyzeCommandForTable(String tableName)
    {
        return getAnalyzeCommandForTable(new SQLFragment().appendIdentifier(tableName));
    }

    public abstract SQLFragment getAnalyzeCommandForTable(SQLFragment tableName);

    protected abstract String getSIDQuery();

    public Integer getSPID(Connection conn) throws SQLException
    {
        try (PreparedStatement stmt = conn.prepareStatement(getSIDQuery()); ResultSet rs = stmt.executeQuery())
        {
            if (!rs.next())
            {
                throw new SQLException("SID query returned no results");
            }
            return rs.getInt(1);
        }
    }

    /**
     * Stop work in progress on the sessions behind the given connections, which typically belong to a thread that's
     * blocked in JDBC and can't respond to a request to stop. Cancelling throws an exception so the thread unwinds
     * and releases its own connection; terminating kills the session outright, leaving its pooled connection dead.
     * @return false if this dialect can't stop queries out of band
     */
    public boolean cancelQueries(DbScope scope, Collection<ConnectionWrapper> connections, boolean terminate)
    {
        return cancelQueries(scope, connections, terminate, Runnable::run);
    }

    /**
     * Like {@link #cancelQueries(DbScope, Collection, boolean)}, but only the signalling runs through {@code signaller},
     * so a caller can hold a lock for that without also holding it while the dialect connects
     */
    public boolean cancelQueries(DbScope scope, Collection<ConnectionWrapper> connections, boolean terminate, Consumer<Runnable> signaller)
    {
        return false;
    }

    /**
     * Like a {@link #cancelQueries} cancel, but signals each session without opening a database connection.
     * @return the connections it signalled; the caller should fall back to {@link #cancelQueries} for the rest
     */
    public Set<ConnectionWrapper> cancelQueriesViaOwningConnection(Collection<ConnectionWrapper> connections)
    {
        return connections.stream()
            .filter(c -> c.isAllocated() && c.cancelOpenStatements())
            .collect(Collectors.toSet());
    }

    /** Add driver settings this dialect wants by default; leave any the data source already sets */
    public void addDefaultConnectionProperties(Properties props)
    {
    }

    public boolean updateStatistics(TableInfo table)
    {
        SQLFragment sql = getAnalyzeCommandForTable(table.getSQLName());
        if (sql != null)
        {
            new SqlExecutor(table.getSchema()).execute(sql);
            return true;
        }
        else
            return false;
    }


    public abstract String getBooleanDataType();

    public final SQLFragment getBooleanDataTypeAsSql()
    {
        SQLFragment ret = new SQLFragment();
        ret.setSqlUnsafe(getBooleanDataType());
        return ret;
    }

    public String getBooleanTRUE()
    {
        return "CAST(1 AS " + getBooleanDataType() + ")";
    }

    public String getBooleanFALSE()
    {
        return "CAST(0 AS " + getBooleanDataType() + ")";
    }

    public final String getBooleanLiteral(boolean b)
    {
        return getStringHandler().booleanValue(b);
    }

    public abstract String getBinaryDataType();

    public final SQLFragment getBinaryDataTypeAsSql()
    {
        SQLFragment ret = new SQLFragment();
        ret.setSqlUnsafe(getBinaryDataType());
        return ret;
    }

    // We need to determine the database name from a data source, so we've implemented a helper that parses the JDBC connection
    // string for each driver we support. This is necessary because, unfortunately, there appears to be no standard, reliable
    // way to ask a JDBC driver for individual components of the URL or to programmatically assemble a new connection URL.
    // Driver.getPropertyInfo(), for example, doesn't return the database name on PostgreSQL if it's specified as part of the URL.
    //
    // Currently, JdbcHelper only finds the database name. It could be extended if we require querying other components or if
    // replacement/reassembly becomes necessary.
    public String getDatabaseName(DataSourcePropertyReader props) throws ServletException
    {
        try
        {
            String url = props.getUrl();
            return getDatabaseName(url);
        }
        catch (Exception e)
        {
            throw new ServletException("Error retrieving database name from DataSource", e);
        }
    }


    public String getDatabaseName(String url) throws ServletException
    {
        return getJdbcHelper().getDatabase(url);
    }


    public abstract JdbcHelper getJdbcHelper();

    /**
     * Drop a schema if it exists.
     * Throws an exception if schema exists and could not be dropped.
     * @param scope DbScope where the schema might exist
     * @param schemaName Name of the schema to drop. Casing must match the name in the database exactly. By convention,
     *                   schema names are all lowercase, but quoting supports mixed case and uppercase as well.
     */
    public void dropSchema(DbScope scope, String schemaName)
    {
        new SqlExecutor(scope).execute(SQLFragment.unsafe("DROP SCHEMA IF EXISTS ").appendIdentifier(quoteIdentifier(schemaName)).unsafeAppend(" CASCADE"));
    }

    /**
     * Drop an object (table, view) or subobject (index) if it exists
     *
     * @param schema  dbSchema in which the object lives
     * @param objectName the name of the table or view to be dropped, or the table on which the index is defined
     * @param objectType "TABLE", "VIEW", "INDEX"
     * @param subObjectName index name;  ignored if not an index
     */
    public void dropIfExists(DbSchema schema, String objectName, String objectType, @Nullable String subObjectName)
    {
        String schemaName = schema.getName();
        if (Strings.CS.contains(objectName,".") && Strings.CS.startsWith(objectName,getGlobalTempTablePrefix()))
        {
            schemaName = objectName.substring(0,objectName.indexOf("."));
            objectName = objectName.substring(objectName.indexOf(".")+1);
        }
        SQLFragment sql = schema.getSqlDialect().execute(CoreSchema.getInstance().getSchema(), "fn_dropifexists", SQLFragment.unsafe("?, ?, ?, ?", objectName, schemaName, objectType, subObjectName));
        new SqlExecutor(schema).execute(sql);
    }

    /**
     * Returns a SQL fragment for the integer expression indicating the (1-based) first occurrence of littleString in bigString
     */
    abstract public SQLFragment sqlLocate(SQLFragment littleString, SQLFragment bigString);

    /**
     * Returns a SQL fragment for the integer expression indicating the (1-based) first occurrence of littleString in bigString starting at (1-based) startIndex.
     */
    abstract public SQLFragment sqlLocate(SQLFragment littleString, SQLFragment bigString, SQLFragment startIndex);

    /**
     * Most databases are fine with queries like:
     * <p>
     * {@code SELECT * FROM (SELECT * FROM core.Modules ORDER BY Name) x}
     * </p>
     * SQL Server is not, unless you append {@code OFFSET 0 ROWS} to the end of that {@code ORDER BY} clause
     * @return true unless you have a weird database server like SQL Server
     */
    abstract public boolean allowSortOnSubqueryWithoutLimit();

    public void appendSortOnSubqueryWithoutLimitQualifier(SQLFragment builder)
    {
    }

    // Substitute parameter values into the SQL statement. Use for logging and debugging. Returned string is not
    // guaranteed to be valid or safe SQL!
    public String substituteParameters(SQLFragment frag)
    {
        return getStringHandler().substituteParameters(frag);
    }


    // Trying to be DataSource-implementation agnostic here. DataSource interface doesn't provide access to any of
    // these properties, but we don't want to cast to a specific implementation class, so use reflection to get them.
    public static class DataSourcePropertyReader
    {
        private final String _dsName;
        private final DataSource _ds;

        public DataSourcePropertyReader(String dsName, DataSource ds)
        {
            _dsName = dsName; // Used only for error logging
            _ds = ds;
        }

        private String getProperty(String methodName) throws ServletException
        {
            return callGetter(methodName);
        }

        private <K> K callGetter(String methodName) throws ServletException
        {
            try
            {
                Method method = _ds.getClass().getMethod(methodName);
                return (K)method.invoke(_ds);
            }
            catch (Exception e)
            {
                throw new ServletException("Unable to retrieve DataSource property via " + methodName, e);
            }
        }

        public String getUrl() throws ServletException
        {
            return getProperty("getUrl");
        }

        public String getDriverClassName() throws ServletException
        {
            return getProperty("getDriverClassName");
        }

        public String getUsername() throws ServletException
        {
            return getProperty("getUsername");
        }

        public String getPassword() throws ServletException
        {
            return getProperty("getPassword");
        }

        public Integer getMaxTotal()
        {
            try
            {
                return callGetter("getMaxTotal");
            }
            catch (ServletException e)
            {
                LOG.error("Could not extract connection pool max size from data source \"{}\"", _dsName);
                return null;
            }
        }

        public Integer getMaxIdle()
        {
            try
            {
                return callGetter("getMaxIdle");
            }
            catch (ServletException e)
            {
                LOG.error("Could not extract connection pool max idle from data source \"{}\"", _dsName);
                return null;
            }
        }

        public Integer getNumActive()
        {
            try
            {
                return callGetter("getNumActive");
            }
            catch (ServletException e)
            {
                LOG.error("Could not extract connection num active from data source \"{}\"", _dsName);
                return null;
            }
        }
        public Integer getNumIdle()
        {
            try
            {
                return callGetter("getNumIdle");
            }
            catch (ServletException e)
            {
                LOG.error("Could not extract connection num idle from data source \"{}\"", _dsName);
                return null;
            }
        }

        public Long getMaxWaitMillis()
        {
            try
            {
                return callGetter("getMaxWaitMillis");
            }
            catch (ServletException e)
            {
                LOG.error("Could not extract connection pool max wait (ms) from data source \"{}\"", _dsName);
                return null;
            }
        }

        /**
         * Statistics tracked by the commons-pool2 GenericObjectPool that BasicDataSource wraps. They're reachable only
         * through the pool itself; BasicDataSource doesn't republish them the way it does numActive/numIdle.
         */
        public record PoolStatistics(
            // Total connections opened
            long createdCount,
            // Tocal connections closed, for any reason
            long destroyedCount,
            // Total connections closed by the idle evictor, either for exceeding the idle timeout or failing idle validation
            long destroyedByEvictorCount,
            // Total connections closed because they failed validation when a caller tried to borrow them
            long destroyedByBorrowValidationCount,
            // Total connections handed out
            long borrowedCount,
            // Threads currently blocked waiting for a connection
            long numWaiters,
            // Mean wait time to borrow a connection, over the most recent 100 borrows
            long meanBorrowWaitMillis,
            // Longest a caller has ever waited to borrow a connection
            long maxBorrowWaitMillis
        ) {}

        public @Nullable PoolStatistics getPoolStatistics()
        {
            try
            {
                Object pool = _ds.getClass().getMethod("getConnectionPool").invoke(_ds);

                // BasicDataSource creates the pool lazily, on the first connection request
                if (null == pool)
                    return null;

                return new PoolStatistics(
                    getPoolStatistic(pool, "getCreatedCount"),
                    getPoolStatistic(pool, "getDestroyedCount"),
                    getPoolStatistic(pool, "getDestroyedByEvictorCount"),
                    getPoolStatistic(pool, "getDestroyedByBorrowValidationCount"),
                    getPoolStatistic(pool, "getBorrowedCount"),
                    getPoolStatistic(pool, "getNumWaiters"),
                    getPoolStatistic(pool, "getMeanBorrowWaitTimeMillis"),
                    getPoolStatistic(pool, "getMaxBorrowWaitTimeMillis")
                );
            }
            catch (Exception e)
            {
                LOG.warn("Could not extract connection pool statistics from data source \"{}\"", _dsName, e);
                return null;
            }
        }

        private static long getPoolStatistic(Object pool, String methodName) throws ReflectiveOperationException
        {
            return ((Number)pool.getClass().getMethod(methodName).invoke(pool)).longValue();
        }

        public @Nullable Properties getConnectionProperties()
        {
            try
            {
                Method method = _ds.getClass().getDeclaredMethod("getConnectionProperties");
                method.setAccessible(true);
                return (Properties) method.invoke(_ds);
            }
            catch (InvocationTargetException | IllegalAccessException | NoSuchMethodException e)
            {
                LOG.error("Could not extract connection properties from data source \"{}\"", _dsName);
                return null;
            }
        }
    }

    // All statement creation passes through these two methods. We return our standard statement wrappers in most
    // cases, but dialects can return their own subclasses of StatementWrapper to work around JDBC driver bugs.
    public StatementWrapper getStatementWrapper(ConnectionWrapper conn, Statement stmt)
    {
        return new StatementWrapper(conn, stmt);
    }

    public StatementWrapper getStatementWrapper(ConnectionWrapper conn, Statement stmt, String sql)
    {
        return new StatementWrapper(conn, stmt, sql);
    }

    protected String getDatePartName(int part)
    {
        String partName;

        switch (part)
        {
            case Calendar.YEAR:
            {
                partName = "year";
                break;
            }
            case Calendar.MONTH:
            {
                partName = "month";
                break;
            }
            case Calendar.DAY_OF_MONTH:
            {
                partName = "day";
                break;
            }
            case Calendar.HOUR:
            {
                partName = "hour";
                break;
            }
            case Calendar.MINUTE:
            {
                partName = "minute";
                break;
            }
            case Calendar.SECOND:
            {
                partName = "second";
                break;
            }
            case Calendar.MILLISECOND:
            {
                partName = "millisecond";
                break;
            }
            default:
            {
                throw new IllegalArgumentException("Unsupported time unit: " + part);
            }
        }

        return partName;
    }


    /**
     *  ISO without the "T" "2012-02-03 11:01:03.000" like DateUtil.toISO()
     */
    public SQLFragment getISOFormat(SQLFragment date)
    {
        // ONLY primary dialects need to support this for now
        throw new UnsupportedOperationException();
    }

    public static boolean isGUIDType(String sqlTypeName)
    {
        return Strings.CI.equals("entityid", sqlTypeName) ||
                Strings.CI.equals("uniqueidentifier", sqlTypeName);
    }

    public static boolean isJSONType(String sqlTypeName)
    {
        return Strings.CI.equals("json", sqlTypeName) ||
                Strings.CI.equals("jsonb", sqlTypeName);
    }

    public JdbcType getJdbcType(int type, String typeName)
    {
        JdbcType t = JdbcType.valueOf(type);

        if (null != typeName)
        {
            if (t == JdbcType.VARCHAR || t == JdbcType.CHAR)
            {
                if (isGUIDType(typeName))
                    t = JdbcType.GUID;
            }
            else if (t == JdbcType.OTHER)
            {
                // CONSIDER is it useful to have an internal JSON type? (yes, this is a no-op)
                if (isJSONType(typeName))
                {
                    // NOTE: LabKey SQL doesn't understand JSON types and treats them like VARCHAR (much like SQL Server)
                    // However, for a INSERT (jsonb) PreparedStatement(i, OTHER, "{JSON}") works but PreparedStatement(i, VARCHAR, "{JSON}") does not.
                    //use JdbcType.OTHER
                    t = JdbcType.OTHER;
                }
            }
        }
        return t;
    }


    public SQLFragment implicitConvertToString(JdbcType from, SQLFragment sql)
    {
        if (from == JdbcType.GUID)
        {
            SQLFragment ret = new SQLFragment();
            ret.unsafeAppend("CAST(");
            ret.append(sql).unsafeAppend(" AS ");
            ret.append(getSqlTypeNameAsSql(from)).unsafeAppend("(36))");
            return ret;
        }
        // let server do default conversion
        return sql;
    }


    protected int getJdbcVersion(DbScope scope)
    {
        try (Connection conn = scope.getConnection())
        {
            DatabaseMetaData dbmd = conn.getMetaData();

            return Math.min(dbmd.getJDBCMajorVersion(), getTomcatJdbcVersion());
        }
        catch (SQLException e)
        {
            ExceptionUtil.logExceptionToMothership(null, e);
            return 2;
        }
    }


    private int getTomcatJdbcVersion()
    {
        int version = 2;  // Assume JDBC2
        String serverInfo = ModuleLoader.getServletContext().getServerInfo();

        if (serverInfo.startsWith("Apache Tomcat/"))
        {
            String[] versionParts = serverInfo.substring(14).split("\\.");
            int majorVersion = Integer.parseInt(versionParts[0]);

            if (majorVersion >= 6)
                version = 4;
        }

        return version;
    }

    // Return the SQL type name for this object if it can be found, otherwise null
    public @Nullable String getSqlTypeNameFromObject(Object o)
    {
        JdbcType jdbcType = JdbcType.valueOf(o.getClass());

        if (null == jdbcType)
            return null;

        return _sqlTypeIntMap.get(jdbcType.sqlType);
    }

    public final @Nullable SQLFragment getSqlTypeNameFromObjectAsSql(Object o)
    {
        String sql = getSqlTypeNameFromObject(o);
        if (null == sql)
            return null;
        SQLFragment ret = new SQLFragment();
        ret.setSqlUnsafe(sql);
        return ret;
    }

    /**
     * Encode wildcard characters in search string used by LIKE operator to force exact match of those characters.
     * Currently only encodes single wildcard character '_' and '%' used by LIKE, while more complicated pattern such as [], {} are not encoded.
     * Example:
     * <pre>
     * {@code
     *      // Ensures an exact match of substring "search_string" and won't treat an underscore as a wildcard.
     *      String searchString = "search_string";
     *      SqlFragment sqlFragment = ...
     *      ...
     *      sqlFragment.append(" LIKE ?");
     *      sqlFragment.add("_" + encodeLikeOpSearchString(searchString) + "%");
     * }
     * </pre>
     * @param search search string
     * @return encoded search string
     */
    public String encodeLikeOpSearchString(String search)
    {
        return search;
    }

    // Return the interesting table types for this dialect. Types array is passed to DatabaseMetaData.getTables().
    public String[] getTableTypes()
    {
        return _tableTypes;
    }

    public abstract boolean canShowExecutionPlan(ExecutionPlanType type);
    protected abstract Collection<String> getQueryExecutionPlan(Connection conn, DbScope scope, SQLFragment sql, ExecutionPlanType type);

    public enum ExecutionPlanType
    {
        Estimated("Estimated Execution Plan")
        {
            @Override
            public @Nullable String getUnavailableReason(String sql)
            {
                // Any query
                return null;
            }
        },
        Actual("Execution Plan With Actual Timing")
        {
            @Override
            public @Nullable String getUnavailableReason(String sql)
            {
                // Only SELECT statements. We don't want to re-execute INSERT, UPDATE, or DELETE statements.
                if (Table.isSelect(sql))
                    return null;

                // Skip the ( that opens a parenthesized UNION
                String firstWord = new SqlScanner(sql).stripComments().toString().replaceFirst("^[(\\s]+", "").split("\\s+", 2)[0].toUpperCase();
                // isSelect() also rejects a SELECT or WITH it can't parse, e.g. an unbalanced CTE
                if (firstWord.equals("SELECT") || firstWord.equals("WITH"))
                    return "It starts with " + firstWord + ", but it couldn't be confirmed to be a read-only SELECT, so it isn't re-run to measure actual timing. The estimated plan doesn't run it.";
                return "It's not a SELECT" + (firstWord.isEmpty() ? "" : " (it starts with " + firstWord + ")") + ", so re-running it to measure actual timing could modify data. The estimated plan doesn't run it.";
            }
        };

        private final String _description;

        ExecutionPlanType(String description)
        {
            _description = description;
        }

        public String getDescription()
        {
            return _description;
        }

        /** Why this type of plan can't be shown for the SQL, or null if it can */
        public abstract @Nullable String getUnavailableReason(String sql);
    }

    public final Collection<String> getExecutionPlan(DbScope scope, SQLFragment sql, ExecutionPlanType type)
    {
        // Callers shouldn't be asking for an execution plan that the dialect doesn't support
        assert canShowExecutionPlan(type);

        // Issue 35102 - use an unpooled connection so that nobody else tries to use this connection. Other code that
        // executes on this same thread (and therefore the scope's normal connection) could be trying to retrieve
        // properties, do logging, etc. This also ensures that unusual connection settings and other side effects are
        // always discarded.
        try (Connection conn = scope.getUnpooledConnection())
        {
            return getQueryExecutionPlan(conn, scope, sql, type);
        }
        catch (SQLException e)
        {
            throw new RuntimeSQLException(e);
        }
    }

    // Add any database configuration warnings (e.g., missing aggregate function or deprecated database server version)
    // to display in the page header for administrators. This will be called:
    // - Only on the LabKey DataSource's dialect instance (not external data sources)
    // - After the core module has been upgraded, and the dialect has been prepared for the last time, meaning the dialect
    //   should reflect the final database configuration
    public void addAdminWarningMessages(Warnings warnings, boolean showAllWarnings)
    {
    }

    public static final long TIME_DIFFERENCE_WARNING_SECONDS = 10;

    public static ServerDatabaseTimeDifference getServerDatabaseTimeDifference(DbScope scope)
    {
        // Compare LocalDateTime to capture any difference in server and database times (skew or timezone).
        LocalDateTime serverTime = LocalDateTime.now();
        LocalDateTime databaseTime = new SqlSelector(scope, SQLFragment.unsafe("SELECT CURRENT_TIMESTAMP")).getObject(LocalDateTime.class);

        return new ServerDatabaseTimeDifference(serverTime, databaseTime);
    }

    public record ServerDatabaseTimeDifference(LocalDateTime serverTime, LocalDateTime databaseTime)
    {
        public long getSeconds()
        {
            return Math.abs(Duration.between(serverTime, databaseTime).toSeconds());
        }

        public boolean exceedsWarningThreshold()
        {
            return getSeconds() > TIME_DIFFERENCE_WARNING_SECONDS;
        }
    }

    // GH Issue #1223: Add a site configuration warning for administrators if the server and database clocks differ.
    protected void addTimeDifferenceWarning(Warnings warnings, boolean showAllWarnings)
    {
        try
        {
            ServerDatabaseTimeDifference difference = getServerDatabaseTimeDifference(DbScope.getLabKeyScope());

            if (difference.exceedsWarningThreshold())
                warnings.add(getTimeDifferenceWarning(difference.getSeconds()));
            else if (showAllWarnings)
                warnings.add(getTimeDifferenceWarning(TIME_DIFFERENCE_WARNING_SECONDS + 1));
        }
        catch (Exception e)
        {
            LOG.warn("Unable to compare web server and database server times", e);
        }
    }

    private HtmlString getTimeDifferenceWarning(long seconds)
    {
        return HtmlString.of("The web server and database server times differ by " + seconds + " seconds. " +
            "LabKey Server often relies on comparing timestamps stored in the database with timestamps generated by " +
            "the web server, so this difference can lead to data integrity issues. Synchronize the clocks on these servers.");
    }

    public abstract List<SQLFragment> getChangeStatements(TableChange change);

    public abstract void purgeTempSchema(Map<String, TempTableTracker> createdTableNames);

    // Track any tables found in the temp schema that aren't already known
    protected void trackTempTables(Map<String, TempTableTracker> createdTableNames) throws SQLException
    {
        Object noref = new Object();
        DbSchema schema = DbSchema.getTemp();
        Map<String, SchemaTableInfoFactory> tableInfoFactoryMap = DbSchema.loadTableMetaData(schema.getScope(), schema.getName(), false);
        for (String tableName : tableInfoFactoryMap.keySet())
        {
            String tempName = schema.getName() + "." + tableName;
            if (!createdTableNames.containsKey(tempName))
                TempTableTracker.track(tableName, noref);
        }
    }

    // Defragment an index, if necessary
    public void defragmentIndex(DbSchema schema, String tableSelectName, String indexName)
    {
        // By default, do nothing
    }

    public boolean isTableExists(DbScope scope, String schema, String name)
    {
        /* Does not handle overloaded functions for dialects that support them (Postgres) */
        SQLFragment sqlf = SQLFragment.unsafe("SELECT 1 FROM information_schema.tables WHERE UPPER(table_schema) = UPPER(?) AND UPPER(table_name) = UPPER(?)");
        sqlf.add(schema);
        sqlf.add(name);
        return new SqlSelector(scope, sqlf).exists();
    }

    public boolean hasTriggers(DbSchema scope, String schema, String tableName)
    {
        SQLFragment sqlf = SQLFragment.unsafe("SELECT 1 FROM information_schema.triggers WHERE UPPER(event_object_schema) = UPPER(?) AND UPPER(event_object_table) = UPPER(?)");
        sqlf.add(schema);
        sqlf.add(tableName);
        return new SqlSelector(scope, sqlf).exists();
    }

    public abstract boolean isCaseSensitive();
    public abstract boolean isEditable();
    public abstract boolean isSqlServer();
    public abstract boolean isPostgreSQL();
    public abstract boolean isOracle();

    /**
     *
     * @return true If the dialect is one supported for the backend LabKey database. i.e., Postgres or SQL Server
     */
    public boolean isLabKeyDbDialect()
    {
        return isPostgreSQL() || isSqlServer();
    }

    public abstract ColumnMetaDataReader getColumnMetaDataReader(ResultSet rsCols, TableInfo table);
    public abstract PkMetaDataReader getPkMetaDataReader(ResultSet rs);

    /* Procedure- / function-related methods */

    public boolean isProcedureExists(DbScope scope, String schema, String name)
    {
        /* Does not handle overloaded functions for dialects that support them (Postgres) */
        SQLFragment sqlf = SQLFragment.unsafe("SELECT 1 FROM INFORMATION_SCHEMA.ROUTINES WHERE UPPER(specific_schema) = UPPER(?) AND UPPER(routine_name) = UPPER(?)");
        sqlf.add(schema);
        sqlf.add(name);
        return new SqlSelector(scope, sqlf).exists();
    }

    public boolean isProcedureSupportsInlineResults()
    {
        return false;
    }

    public enum ParamTraits
    {
        direction,
        datatype,
        required
    }

    // Simple check. Subclasses can override to provide better checks.
    public boolean isRds(DbScope scope)
    {
        return Strings.CI.equals(scope.getDatabaseUrl(), "rds.amazonaws.com");
    }

    public static final class MetadataParameterInfo
    {
        private final Map<ParamTraits, Integer> paramTraits;
        private Object value = new Object();

        public MetadataParameterInfo(Map<ParamTraits, Integer> paramTraits)
        {
            this.paramTraits = paramTraits;
        }

        public Map<ParamTraits, Integer> getParamTraits()
        {
            return paramTraits;
        }

        public Object getParamValue()
        {
            return value;
        }

        public void setParamValue(Object value)
        {
            this.value = value;
        }
    }

    /**
     * Queries the database in a dialect-specific way to determine the procedure's parameter names, datatypes, and directions.
     * @return A map of parameter name / ParameterInfo pairs
     */
    public abstract Map<String, MetadataParameterInfo> getParametersFromDbMetadata(DbScope scope, String procSchema, String procName) throws SQLException;

    /**
     * Build the string to call the procedure, with the correct number and placement of parameter placeholders.
     * The schema and procedure names are safely quoted and escaped via {@link #getProcedureSelectName} before
     * delegating to the dialect-specific {@link #doBuildProcedureCall}, so it is safe to pass less-trusted names.
     * Throws {@link IllegalArgumentException} if a name contains a control character or is otherwise malformed.
     *
     * @param assignResult true if the call string should include an assignment (e.g., "? = CALL...) Some dialects always need this; for others it is dependent on return type
     */
    public final SQLFragment buildProcedureCall(String procSchema, String procName, int paramCount, boolean hasReturn, boolean assignResult, DbScope procScope)
    {
        return doBuildProcedureCall(getProcedureSelectName(procSchema, procName), paramCount, hasReturn, assignResult, procScope);
    }

    /**
     * Dialect-specific worker for {@link #buildProcedureCall} that builds the call syntax around the already-quoted,
     * schema-qualified {@code qualifiedProcName}. Always invoke {@code buildProcedureCall()}, never this method.
     */
    protected abstract SQLFragment doBuildProcedureCall(SQLFragment qualifiedProcName, int paramCount, boolean hasReturn, boolean assignResult, DbScope procScope);

    /**
     * Register and set the input value for each INPUT or INPUT/OUTPUT parameter from the parameters map into the CallableStatement, and register
     * the output parameters.
     */
    public abstract void registerParameters(DbScope scope, CallableStatement stmt, Map<String, MetadataParameterInfo> parameters, boolean registerOutputAssignment) throws SQLException;

    /**
     * Read the values of each INPUT/OUTPUT or OUTPUT parameter, and write them into the parameters map.
     * @return The return code/status from the procedure, if any. Return -1 if procedure does not have a return code.
     */
    public abstract int readOutputParameters(DbScope scope, CallableStatement stmt, Map<String, MetadataParameterInfo> parameters) throws SQLException;

    /**
     * Convert parameter names between dialect specific conventions (for example, SQL Server parameters have a "@" prefix), and plain
     * alphanumeric text.
     * @param dialectSpecific true to convert to dialect specific convention, false to convert to plain alphanumeric text
     */
    public abstract String translateParameterName(String name, boolean dialectSpecific);

    public SQLFragment formatFunction(SQLFragment target, String fn, SQLFragment... arguments)
    {
        target.appendIdentifier(fn);
        target.unsafeAppend("(");
        SQLFragment.SqlSeparator comma = SQLFragment.sep("", ",");
        for (SQLFragment argument : arguments)
        {
            target.append(comma.next());
            target.append(argument);
        }
        target.unsafeAppend(")");
        return target;
    }

    public SQLFragment formatJdbcFunction(String fn, SQLFragment... arguments)
    {
        SQLFragment ret = new SQLFragment();
        ret.unsafeAppend("{fn ");
        formatFunction(ret, fn, arguments);
        ret.unsafeAppend("}");
        return ret;
    }

    public boolean isLabKeyWithSupported()
    {
        return false;
    }

    public boolean isWithRecursiveKeywordRequired()
    {
        return false;
    }

    /**
     * Default is, if LabKey SQL CTEs are supported at all, both recursive and nonrecursive forms are supported. Not true of all dialects.
     */
    public boolean isRecursiveLabKeyWithSupported()
    {
        return isLabKeyWithSupported();
    }

    // return true if Statement.RETURN_GENERATED_KEYS can be used with PreparedStatement.addBatch()
    public boolean supportsBatchGeneratedKeys()
    {
        return false;
    }

    // Does this driver allow stmt.executeBatch() to be called on different thread?
    // Seems to work reliably for postgres but not mssql
    public boolean allowAsynchronousExecute() { return false; }

    public boolean shouldTest()
    {
        return true;
    }

    public @Nullable String getApplicationNameParameter()
    {
        return null;
    }

    // Returns SQL that queries the current connections application name
    public @Nullable String getApplicationNameSql()
    {
        return null;
    }

    public @Nullable String getDefaultApplicationName()
    {
        return null;
    }

    // Returns SQL that queries all other connections to a specific database and are tagged with a specific application
    // name. SQL must have two parameter placeholders for database name and application name (in that order).
    public @Nullable String getApplicationConnectionsSql()
    {
        return null;
    }

    public record Sequence(String schemaName, String tableName, String columnName, Long lastValue) {}

    // Returns information about all auto-increment / serial sequences associated with a table. PostgreSQL tables can
    // have more than one. Sequence value will be null if the sequence hasn't been incremented yet.
    public @NotNull Collection<Sequence> getAutoIncrementSequences(TableInfo table)
    {
        throw new UnsupportedOperationException(getClass().getSimpleName() + " does not implement");
    }

    public @Nullable String getIndexFilterCondition(ResultSet rs, String schemaName, String tableName, String indexName) throws SQLException
    {
        // Most dialects return filter conditions in the ResultSet returned by getIndexInfo()
        return rs.getString("FILTER_CONDITION");
    }



    //
    // ARRAY SUPPORT
    //

    public boolean supportsArrays()
    {
        return false;
    }

    // construct a sql array from SQLFragment elements
    public SQLFragment array_construct(SQLFragment[] elements)
    {
        assert !supportsArrays();
        throw new UnsupportedOperationException(getClass().getSimpleName() + " does not implement");
    }

    public SQLFragment array_is_empty(SQLFragment a)
    {
        assert !supportsArrays();
        throw new UnsupportedOperationException(getClass().getSimpleName() + " does not implement");
    }

    // element a is in array b
    public SQLFragment element_in_array(SQLFragment a, SQLFragment b)
    {
        assert !supportsArrays();
        throw new UnsupportedOperationException(getClass().getSimpleName() + " does not implement");
    }

    // element a is not in array b
    public SQLFragment element_not_in_array(SQLFragment a, SQLFragment b)
    {
        assert !supportsArrays();
        throw new UnsupportedOperationException(getClass().getSimpleName() + " does not implement");
    }

    // SET OPERATORS FOR ARRAY TYPE

    // all elements of array a are contained in array b
    public SQLFragment array_all_in_array(SQLFragment a, SQLFragment b)
    {
        assert !supportsArrays();
        throw new UnsupportedOperationException(getClass().getSimpleName() + " does not implement");
    }

    // some elements of array a are contained in array b
    public SQLFragment array_some_in_array(SQLFragment a, SQLFragment b)
    {
        assert !supportsArrays();
        throw new UnsupportedOperationException(getClass().getSimpleName() + " does not implement");
    }

    // no elements of array a are contained in array b
    public SQLFragment array_none_in_array(SQLFragment a, SQLFragment b)
    {
        assert !supportsArrays();
        throw new UnsupportedOperationException(getClass().getSimpleName() + " does not implement");
    }

    // arrays a and b contain the same elements equivalent to (A all in B) AND (B all in A)
    public SQLFragment array_same_array(SQLFragment a, SQLFragment b)
    {
        assert !supportsArrays();
        throw new UnsupportedOperationException(getClass().getSimpleName() + " does not implement");
    }

    // array a and array b do not contain the same elements
    public SQLFragment array_not_same_array(SQLFragment a, SQLFragment b)
    {
        assert !supportsArrays();
        throw new UnsupportedOperationException(getClass().getSimpleName() + " does not implement");
    }

    // SELECT returning one row per element of the bound array
    public SQLFragment array_unnest(JdbcType elementType, Collection<?> values)
    {
        assert !supportsArrays();
        throw new UnsupportedOperationException(getClass().getSimpleName() + " does not implement");
    }

    // true if the array a contains, for EACH given value, some element matching it with a case-insensitive substring
    public SQLFragment array_element_like(SQLFragment a, String... values)
    {
        assert !supportsArrays();
        throw new UnsupportedOperationException(getClass().getSimpleName() + " does not implement");
    }


    //
    // TESTS
    //

    @TestWhen(TestWhen.When.DBSCOPE)
    @RunWith(Parameterized.class)
    public static class DialectTestCase
    {
        @Parameterized.Parameters(name = "{1}")
        public static Collection<Object[]> schemas()
        {
            return JunitUtil.getDbScopesTestParameters();
        }

        private final DbScope s;
        private final SqlDialect d;

        public DialectTestCase(DbScope scope, String displayName)
        {
            this.s = scope;
            this.d = scope.getSqlDialect();
        }

        void testEquals(String expected, SQLFragment sqlf)
        {
            if (d.isOracle() && expected.isEmpty())
                expected = null; // Oracle returns 'null' for an empty string
            try
            {
                assertEquals(expected, new SqlSelector(s, sqlf).getObject(String.class));
            }
            catch (AssertionError | Exception ae)
            {
                throw new AssertionError("Expected [" + expected + "] Failed for dialect " + d.getClass().getName() + " on scope " + s.getDatabaseUrl() + ": " + sqlf.toDebugString(), ae);
            }
        }

        @Test
        public void testDialectStringHandler()
        {
            // quotes backslashes etc
            for (String v : Arrays.asList("", " ", "'", "\"", "\\", "''", "\\'", "\\\\'", "'''", "><&/%\\' \"1~\\!@$&'()\"_+{}-=[],.#\u2603\u00E4\u00F6\u00FC\u00C5"))
                testEquals(v, SQLFragment.unsafe("SELECT ").appendStringLiteral(v, d));

            // test things that look like postgres escapes
            //  https://www.postgresql.org/docs/15/sql-syntax-lexical.html#SQL-SYNTAX-STRINGS-ESCAPE
            for (String v : Arrays.asList("\\b", "\\f", "\\n", "\\r", "\\t", "\\1", "\\22", "\\333", "\\xf", "\\x20", "\\1234", "\\U12345678"))
                testEquals(v, SQLFragment.unsafe("SELECT ").appendStringLiteral(v, d));
        }

        @Test
        public void testLikeOperator()
        {
            String stringLiteralPrefix = d.isSqlServer() ? " N" : " ";
            assertEquals("SELECT * FROM A WHERE Name " + d.getCaseInsensitiveLikeOperator() + stringLiteralPrefix + "'ABC%' ESCAPE '!'", d.appendCaseInsensitiveStartsWith(SQLFragment.unsafe("SELECT * FROM A WHERE Name"), "ABC").toDebugString(d));
            assertEquals("SELECT * FROM A WHERE Name " + d.getCaseInsensitiveLikeOperator() + stringLiteralPrefix + "'a!%bc%' ESCAPE '!'", d.appendCaseInsensitiveStartsWith(SQLFragment.unsafe("SELECT * FROM A WHERE Name"), "a%bc").toDebugString(d));
            assertEquals("SELECT * FROM A WHERE Name " + d.getCaseInsensitiveLikeOperator() + stringLiteralPrefix + "'%ab!_C' ESCAPE '!'", d.appendCaseInsensitiveEndsWith(SQLFragment.unsafe("SELECT * FROM A WHERE Name"), "ab_C").toDebugString(d));
            assertEquals("SELECT * FROM A WHERE Name " + d.getCaseInsensitiveLikeOperator() + stringLiteralPrefix + "'%a![b]C%' ESCAPE '!'", d.appendCaseInsensitiveLikeClause(SQLFragment.unsafe("SELECT * FROM A WHERE Name"), "a[b]C").toDebugString(d));
            assertEquals("SELECT * FROM A WHERE Name " + d.getCaseInsensitiveLikeOperator() + stringLiteralPrefix + "'a![b]C_' ESCAPE '!'", d.appendCaseInsensitiveLikeClause(SQLFragment.unsafe("SELECT * FROM A WHERE Name"), "a[b]C", null, "_").toDebugString(d));
            assertEquals("SELECT * FROM A WHERE Name " + d.getCaseInsensitiveLikeOperator() + stringLiteralPrefix + "'_a!_![b]C%' ESCAPE '!'", d.appendCaseInsensitiveLikeClause(SQLFragment.unsafe("SELECT * FROM A WHERE Name"), "a_[b]C", "_", "%").toDebugString(d));
            assertEquals("SELECT * FROM A WHERE Name " + d.getCaseInsensitiveLikeOperator() + stringLiteralPrefix + "'_a[_[[b]C!d%' ESCAPE '['", d.appendCaseInsensitiveLikeClause(SQLFragment.unsafe("SELECT * FROM A WHERE Name"), "a_[b]C!d", "_", "%", '[').toDebugString(d));
        }
    }

    public static class ExecutionPlanTypeTestCase extends Assert
    {
        @Test
        public void testUnavailableReason()
        {
            for (String select : List.of("SELECT * FROM core.containers", "WITH c AS (SELECT 1 AS x) SELECT * FROM c"))
                for (ExecutionPlanType type : ExecutionPlanType.values())
                    assertNull(type.getUnavailableReason(select));

            assertNull(ExecutionPlanType.Estimated.getUnavailableReason("DELETE FROM core.containers"));

            String reason = ExecutionPlanType.Actual.getUnavailableReason("/* comment */\nupdate\tcore.containers SET Name = ?");
            assertNotNull(reason);
            assertTrue(reason, reason.contains("(it starts with UPDATE)"));

            reason = ExecutionPlanType.Actual.getUnavailableReason("WITH c AS (SELECT 1 AS x SELECT * FROM c");
            assertNotNull(reason);
            assertTrue(reason, reason.startsWith("It starts with WITH, but it couldn't be confirmed"));

            reason = ExecutionPlanType.Actual.getUnavailableReason(" ( SELECT * FROM core.containers) UNION (SELECT * FROM core.containers)");
            assertNotNull(reason);
            assertTrue(reason, reason.startsWith("It starts with SELECT, but it couldn't be confirmed"));
        }
    }

    public static class LabKeyScopeDialectTestCase
    {
        @Test
        public void testAutoIncrementQuery()
        {
            TableInfo tableInfo = CoreSchema.getInstance().getTableInfoContainers();
            Collection<Sequence> sequences = DbScope.getLabKeyScope().getSqlDialect().getAutoIncrementSequences(tableInfo);
            assertEquals(1, sequences.size());
            Sequence seq = sequences.stream().findFirst().orElseThrow();
            assertEquals("rowid", seq.columnName().toLowerCase());
        }

        @Test
        public void testProcedureIdentifierQuoting()
        {
            DbScope scope = DbScope.getLabKeyScope();
            SqlDialect dialect = scope.getSqlDialect();
            DbSchema core = CoreSchema.getInstance().getSchema();

            // Plain legal names are emitted bare (no behavior change), through both execute() and buildProcedureCall()
            assertTrue(dialect.execute(core, "fn_dropifexists", SQLFragment.unsafe("?, ?, ?, ?")).getSQL().contains("core.fn_dropifexists"));
            assertTrue(dialect.buildProcedureCall(core.getName(), "fn_dropifexists", 0, false, false, scope).getSQL().contains("core.fn_dropifexists"));

            // Names with special characters are quoted and embedded quotes are doubled (cannot break out of the quoted identifier)
            assertTrue(dialect.execute(core, "a\"b", SQLFragment.unsafe("?")).getSQL().contains("\"a\"\"b\""));
            assertTrue(dialect.buildProcedureCall(core.getName(), "weird name", 0, false, false, scope).getSQL().contains("\"weird name\""));

            // A reserved word is quoted
            assertTrue(dialect.buildProcedureCall(core.getName(), "select", 0, false, false, scope).getSQL().contains("\"select\""));

            // A special-character schema name is quoted
            assertTrue(dialect.buildProcedureCall("weird schema", "proc", 0, false, false, scope).getSQL().contains("\"weird schema\""));

            // Control characters are hard failures
            assertThrows(IllegalArgumentException.class, () -> dialect.execute(core, "a\0b", SQLFragment.unsafe("?")));
            assertThrows(IllegalArgumentException.class, () -> dialect.buildProcedureCall(core.getName(), "a\0b", 0, false, false, scope));
            // A dotted name is rejected: schema and procedure are separate parameters, so a '.' in a single component is an ambiguous schema-qualified reference
            assertThrows(IllegalArgumentException.class, () -> dialect.buildProcedureCall(core.getName(), "a.b", 0, false, false, scope));
        }

        // GH Issue #1223: Verify the server/database clock-skew arithmetic and warning threshold
        @Test
        public void testServerDatabaseTimeDifference()
        {
            LocalDateTime base = LocalDateTime.of(2026, 7, 6, 12, 0, 0);

            // Identical times: zero difference, no warning
            ServerDatabaseTimeDifference equal = new ServerDatabaseTimeDifference(base, base);
            assertEquals(0, equal.getSeconds());
            assertFalse(equal.exceedsWarningThreshold());

            // Comfortably below the threshold: no warning
            ServerDatabaseTimeDifference below = new ServerDatabaseTimeDifference(base, base.plusSeconds(5));
            assertEquals(5, below.getSeconds());
            assertFalse(below.exceedsWarningThreshold());

            // Exactly at the threshold: no warning (comparison is strictly greater-than)
            ServerDatabaseTimeDifference atThreshold = new ServerDatabaseTimeDifference(base, base.plusSeconds(TIME_DIFFERENCE_WARNING_SECONDS));
            assertEquals(TIME_DIFFERENCE_WARNING_SECONDS, atThreshold.getSeconds());
            assertFalse(atThreshold.exceedsWarningThreshold());

            // Just past the threshold: warning
            ServerDatabaseTimeDifference over = new ServerDatabaseTimeDifference(base, base.plusSeconds(TIME_DIFFERENCE_WARNING_SECONDS + 1));
            assertEquals(TIME_DIFFERENCE_WARNING_SECONDS + 1, over.getSeconds());
            assertTrue(over.exceedsWarningThreshold());

            // Difference is absolute: database clock behind the web server is treated the same as ahead
            ServerDatabaseTimeDifference behind = new ServerDatabaseTimeDifference(base, base.minusSeconds(TIME_DIFFERENCE_WARNING_SECONDS + 1));
            assertEquals(TIME_DIFFERENCE_WARNING_SECONDS + 1, behind.getSeconds());
            assertTrue(behind.exceedsWarningThreshold());
        }
    }
}
