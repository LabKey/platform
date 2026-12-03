/*
 * Copyright (c) 2012-2026 LabKey Corporation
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
package org.labkey.core.dialect;

import jakarta.servlet.ServletException;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.jetbrains.annotations.NotNull;
import org.labkey.api.collections.CopyOnWriteHashMap;
import org.labkey.api.data.Constraint;
import org.labkey.api.data.CoreSchema;
import org.labkey.api.data.DatabaseIdentifier;
import org.labkey.api.data.DbSchema;
import org.labkey.api.data.DbSchemaType;
import org.labkey.api.data.DbScope;
import org.labkey.api.data.InClauseGenerator;
import org.labkey.api.data.JdbcMetaDataSelector;
import org.labkey.api.data.JdbcType;
import org.labkey.api.data.ParameterMarkerInClauseGenerator;
import org.labkey.api.data.PropertyStorageSpec;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.Selector;
import org.labkey.api.data.Selector.ForEachBlock;
import org.labkey.api.data.SqlExecutor;
import org.labkey.api.data.SqlSelector;
import org.labkey.api.data.TableChange;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TempTableInClauseGenerator;
import org.labkey.api.data.TempTableTracker;
import org.labkey.api.data.dialect.BackslashEscapingStringHandler;
import org.labkey.api.data.dialect.BasePostgreSqlDialect;
import org.labkey.api.data.dialect.ColumnMetaDataReader;
import org.labkey.api.data.dialect.DialectStringHandler;
import org.labkey.api.data.dialect.JdbcHelper;
import org.labkey.api.data.dialect.JdbcMetaDataLocator;
import org.labkey.api.data.dialect.SqlDialect;
import org.labkey.api.data.dialect.StandardJdbcHelper;
import org.labkey.api.exp.PropertyType;
import org.labkey.api.query.AliasManager;
import org.labkey.api.util.ConfigurationException;
import org.labkey.api.util.ExceptionUtil;
import org.labkey.api.util.HtmlString;
import org.labkey.api.util.StringUtilsLabKey;
import org.labkey.api.view.template.Warnings;
import org.labkey.core.admin.sql.ScriptReorderer;
import org.springframework.jdbc.BadSqlGrammarException;

import java.lang.reflect.Array;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.LogManager;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/*
 * This is the base class defining PostgreSQL-specific (i.e., not Redshift) behavior. PostgreSQL 9.2 is no longer
 * supported; however, we keep this class to track changes we implemented specifically for this version.
 */
abstract class PostgreSql92Dialect extends BasePostgreSqlDialect
{
    public static final String PRODUCT_NAME = "PostgreSQL";

    // This has been the standard PostgreSQL identifier max byte length for many years. However, this could change in
    // the future plus servers can be compiled with a different limit, so we query this setting on first connection to
    // each database.
    private int _maxIdentifierByteLength = 63;
    private InClauseGenerator _inClauseGenerator;

    private final TempTableInClauseGenerator _tempTableInClauseGenerator = new TempTableInClauseGenerator();
    private final AtomicBoolean _arraySortFunctionExists = new AtomicBoolean(false);

    // Specifies if this PostgreSQL server treats backslashes in string literals as normal characters (as per the SQL
    // standard) or as escape characters (old, non-standard behavior). As of PostgreSQL 9.1, the setting
    // standard_conforming_strings is on by default; before 9.1, it was off by default. We check the server setting
    // when we prepare a new DbScope and use this when we escape and parse string literals.
    private Boolean _standardConformingStrings = Boolean.TRUE;
    private PostgreSqlServerType _serverType = PostgreSqlServerType.PostgreSQL;
    private final Map<String, Integer> _domainScaleMap = new CopyOnWriteHashMap<>();

    public boolean getStandardConformingStrings()
    {
        // This should always be set before prior to getting the value
        if (_standardConformingStrings == null)
            throw new IllegalStateException("Standard Conforming Strings are not set for " + this);
        return _standardConformingStrings;
    }

    @Override
    protected DialectStringHandler createStringHandler()
    {
        // TODO: Should we look at "backslash_quote" setting instead/in addition?
        if (getStandardConformingStrings())
            return super.createStringHandler();
        else
            return new BackslashEscapingStringHandler();
    }

    public void setStandardConformingStrings(boolean standardConformingStrings)
    {
        _standardConformingStrings = standardConformingStrings;
    }

    public PostgreSqlServerType getServerType()
    {
        return _serverType;
    }

    public void setServerType(PostgreSqlServerType serverType)
    {
        _serverType = serverType;
    }

    @Override
    public void addDefaultConnectionProperties(Properties props)
    {
        // The read-only timeout sweep sends cancels while holding up the request's exit,
        // so don't wait out pgjdbc's 10 s default on an unreachable database
        props.putIfAbsent("cancelSignalTimeout", "2");
    }

    // When a new PostgreSQL DbScope is created, we enumerate the domains (user-defined types) in the public schema
    // of the datasource, determine their "scale," and stash that information in a map associated with the DbScope.
    // When the PostgreSQLColumnMetaDataReader reads metadata, it returns these scale values for all domains.
    private void initializeUserDefinedTypes(DbScope scope)
    {
        // Skip domains query if connecting to LabKey Server - it has no user-defined types
        if (getServerType().supportsSpecialMetadataQueries())
        {
            Selector selector = new SqlSelector(scope, SQLFragment.unsafe("SELECT * FROM information_schema.domains"));
            selector.forEach(rs -> {
                String schemaName = rs.getString("domain_schema");
                String domainName = rs.getString("domain_name");
                String dataType = rs.getString("data_type");
                int scale;

                if (dataType.startsWith("character"))
                {
                    String maxLength = rs.getString("character_maximum_length");

                    // VARCHAR with no specific size has null maxLength... but character_octet_length seems okay
                    scale = Integer.parseInt(null != maxLength ? maxLength : rs.getString("character_octet_length"));
                }
                else
                {
                    // Assume everything else is an integer for now. We should support more types for better external schema handling.
                    scale = 4;
                }

                String key = getDomainKey(schemaName, domainName);
                _domainScaleMap.put(key, scale);
            });
        }
    }

    private String getDomainKey(String schemaName, String domainName)
    {
        // Domain names are returned from column metadata fully qualified and quoted, so save them that way. See #26149.
        return ("public".equals(schemaName) ? domainName : "\"" + schemaName + "\".\"" + domainName + "\"");
    }

    @Override
    public ColumnMetaDataReader getColumnMetaDataReader(ResultSet rsCols, TableInfo table)
    {
        // Subclass that supports PostgreSQL-specific domains / user-defined types
        return new PostgreSqlColumnMetaDataReader(rsCols, table)
        {
            @Override
            public int getScale() throws SQLException
            {
                int sqlType = super.getSqlType();

                return Types.DISTINCT == sqlType ? getDomainScale(getSqlTypeName()) : super.getScale();
            }

            private int getDomainScale(String domainName) throws SQLException
            {
                Integer scale = _domainScaleMap.get(domainName);

                if (null == scale)
                {
                    // Some domain wasn't there when we initialized the datasource, so reload now. This will happen at bootstrap.
                    DbSchema schema = _table.getSchema();
                    initializeUserDefinedTypes(schema.getScope());
                    scale = _domainScaleMap.get(domainName);

                    // If scale is still null, then we have a problem. We've seen occasional exception reports showing this,
                    // but haven't had the information to track it down... so log additional info.
                    if (null == scale)
                    {
                        String message = "Null scale for \"" + domainName + "\" in column \"" + _table.getName() + "." + getName() + "\" in schema \"" + schema.getName() + "\"";
                        ExceptionUtil.logExceptionToMothership(null, new Exception(message));
                        assert false : message;
                        return 4;   // Return something on production servers so schema can continue to load
                    }
                }

                return scale;
            }
        };
    }

    // pgjdbc's getImportedKeys() plans a nine-relation join per call (~4ms); this returns the same rows in ~0.3ms
    // Don't look the table up with to_regclass(): it throws when the role lacks USAGE on the schema
    private static final String IMPORTED_KEYS_SQL = """
        SELECT
            (SELECT n.nspname FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace WHERE c.oid = con.confrelid) AS "PKTABLE_SCHEM",
            (SELECT c.relname FROM pg_catalog.pg_class c WHERE c.oid = con.confrelid) AS "PKTABLE_NAME",
            (SELECT a.attname FROM pg_catalog.pg_attribute a WHERE a.attrelid = con.confrelid AND a.attnum = k.pkattnum) AS "PKCOLUMN_NAME",
            (SELECT a.attname FROM pg_catalog.pg_attribute a WHERE a.attrelid = con.conrelid AND a.attnum = k.fkattnum) AS "FKCOLUMN_NAME",
            k.n AS "KEY_SEQ",
            con.conname AS "FK_NAME"
        FROM pg_catalog.pg_constraint con
        JOIN pg_catalog.pg_class t ON t.oid = con.conrelid
        JOIN pg_catalog.pg_namespace tn ON tn.oid = t.relnamespace
        CROSS JOIN LATERAL ROWS FROM (pg_catalog.unnest(con.conkey), pg_catalog.unnest(con.confkey)) WITH ORDINALITY AS k(fkattnum, pkattnum, n)
        WHERE con.contype = 'f' AND tn.nspname = ? AND t.relname = ?
        ORDER BY 1, 2, 6, 5""";

    @Override
    public JdbcMetaDataSelector getImportedKeysSelector(JdbcMetaDataLocator locator)
    {
        return new JdbcMetaDataSelector(locator, (dbmd, l) -> {
            PreparedStatement stmt = dbmd.getConnection().prepareStatement(IMPORTED_KEYS_SQL);
            try
            {
                stmt.setString(1, l.getSchemaName());
                stmt.setString(2, l.getTableName());
                stmt.closeOnCompletion();
                return stmt.executeQuery();
            }
            catch (SQLException e)
            {
                stmt.close();
                throw e;
            }
        });
    }

    @Override
    public void handleCreateDatabaseException(SQLException e) throws ServletException
    {
        if ("55006".equals(e.getSQLState()))
        {
            LOG.error("You must close down pgAdmin III and all other applications accessing PostgreSQL.");
            throw (new ServletException("Close down or disconnect pgAdmin III and all other applications accessing PostgreSQL", e));
        }
        else
        {
            super.handleCreateDatabaseException(e);
        }
    }

    @Override
    public void prepareDriver(Class<Driver> driverClass)
    {
        // PostgreSQL driver 42.0.0 added logging via the Java Logging API (java.util.logging). This caused the driver to
        // start logging SQLExceptions (such as the initial connection failure on bootstrap) to the console... harmless
        // but annoying. This code suppresses the driver logging.
        Logger pgjdbcLogger = LogManager.getLogManager().getLogger("org.postgresql");

        if (null != pgjdbcLogger)
            pgjdbcLogger.setLevel(Level.OFF);
    }

    // Make sure that the PL/pgSQL language is enabled in the associated database. If not, throw. Since 9.0, PostgreSQL has
    // shipped with PL/pgSQL enabled by default, so the check is no longer critical, but continue to verify just to be safe.
    @Override
    public void prepareNewLabKeyDatabase(DbScope scope)
    {
        if (new SqlSelector(scope, SQLFragment.unsafe("SELECT * FROM pg_language WHERE lanname = 'plpgsql'")).exists())
            return;

        String dbName = scope.getDatabaseName();
        String message = "PL/pgSQL is not enabled in the \"" + dbName + "\" database because it is not enabled in your Template1 master database.";
        String advice = "Use PostgreSQL's 'createlang' command line utility to enable PL/pgSQL in the \"" + dbName + "\" database then restart Tomcat.";

        throw new ConfigurationException(message, advice);
    }

    @Override
    public String prepare(DbScope scope)
    {
        initializeInClauseGenerator(scope);
        determineIfArraySortFunctionExists(scope);
        initializeUserDefinedTypes(scope);
        determineSettings(scope);
        return super.prepare(scope);
    }

    @NotNull
    @Override
    protected Set<String> getReservedWords()
    {
        Set<String> words = super.getReservedWords();
        words.add("collation");

        return words;
    }

    /*
    These override method implementations were migrated from PostgreSql91Dialect when that class was promoted to api:
        getProductName()
        createStringHandler()
        getJdbcHelper()
        getScriptWarnings()
        initializeInClauseGenerator()
     */

    @Override
    public String getProductName()
    {
        return PRODUCT_NAME;
    }

    @Override
    protected String getSystemTableNames()
    {
        return "pg_logdir_ls";
    }

    @Override
    public SQLFragment getDatabaseSizeSql(String databaseName)
    {
        return SQLFragment.unsafe("SELECT pg_database_size(?)", databaseName);
    }

    @Override
    public String getExtraInfo(SQLException e)
    {
        // Deadlock between two different DB connections
        if ("40P01".equals(e.getSQLState()))
        {
            return getOtherDatabaseThreads();
        }
        return null;
    }

    @Override
    public @NotNull String getApplicationConnectionsSql()
    {
        return "SELECT pid, usename, client_addr, client_hostname, xact_start, query_start, state, application_name, query FROM pg_stat_activity WHERE pid <> pg_backend_pid() AND datname = ? AND application_name = ?";
    }

    // Query PostgreSQL-specific settings
    protected void determineSettings(DbScope scope)
    {
        if (getServerType().supportsSpecialMetadataQueries())
        {
            Selector selector = new SqlSelector(scope, SQLFragment.unsafe("SELECT setting FROM pg_settings WHERE name = 'standard_conforming_strings'"));
            _standardConformingStrings = "on".equalsIgnoreCase(selector.getObject(String.class));

            String value = new SqlSelector(scope, SQLFragment.unsafe("SELECT setting FROM pg_settings WHERE name = 'max_identifier_length'")).getObject(String.class);
            try
            {
                _maxIdentifierByteLength = Integer.valueOf(value);
            }
            catch (NumberFormatException e)
            {
                LOG.error("Couldn't parse max_identifier_length; continuing with default value of {}", _maxIdentifierByteLength, e);
            }
        }
    }

    @Override
    public boolean isProcedureExists(DbScope scope, String schema, String name)
    {
        // Don't bother querying LabKey for stored procedures
        return getServerType().supportsSpecialMetadataQueries() && super.isProcedureExists(scope, schema, name);
    }

    @Override
    public boolean shouldTest()
    {
        // Don't test a LabKey data source
        return getServerType().shouldTest();
    }

    /*
        PostgreSQL example connection URLs we need to parse:

        jdbc:postgresql:database
        jdbc:postgresql://host/database
        jdbc:postgresql://host:port/database
        jdbc:postgresql:database?user=fred&password=secret&ssl=true
        jdbc:postgresql://host/database?user=fred&password=secret&ssl=true
        jdbc:postgresql://host:port/database?user=fred&password=secret&ssl=true
    */
    @Override
    public JdbcHelper getJdbcHelper()
    {
        return new StandardJdbcHelper(PostgreSqlDialectFactory.JDBC_PREFIX);
    }

    @Override
    public String getDefaultDatabaseName()
    {
        return "template1";
    }

    @Override
    public boolean canExecuteUpgradeScripts()
    {
        return true;
    }

    @Override
    public Collection<String> getScriptWarnings(String name, String sql)
    {
        // Strip out all block- and single-line comments
        Pattern commentPattern = Pattern.compile(ScriptReorderer.COMMENT_REGEX, Pattern.DOTALL + Pattern.MULTILINE);
        Matcher matcher = commentPattern.matcher(sql);
        String noComments = matcher.replaceAll("");

        List<String> warnings = new LinkedList<>();

        // Split statements by semicolon and CRLF
        for (String statement : noComments.split(";[\\n\\r]+"))
        {
            if (Strings.CI.startsWith(statement.trim(), "SET "))
                warnings.add(statement);
        }

        return warnings;
    }

    @Override
    public String getSQLScriptPath()
    {
        return "postgresql";
    }

    @Override
    public String getUniqueIdentType()
    {
        return "SERIAL";
    }

    @Override
    public boolean supportsGroupConcat()
    {
        return getServerType().supportsGroupConcat();
    }

    @Override
    public SQLFragment getSelectConcat(SQLFragment selectSql, String delimiter)
    {
        SQLFragment result = SQLFragment.unsafe("array_to_string(array(");
        result.append(selectSql);
        result.unsafeAppend("), ");
        result.appendStringLiteral(delimiter, this);
        result.unsafeAppend(")");
        return result;
    }

    // Does this datasource include our sort array function? The LabKey datasource should always have it, but external datasources might not
    private void determineIfArraySortFunctionExists(DbScope scope)
    {
        if (getServerType().supportsSpecialMetadataQueries())
        {
            Selector selector = new SqlSelector(scope, SQLFragment.unsafe("SELECT * FROM pg_catalog.pg_namespace n INNER JOIN pg_catalog.pg_proc p ON pronamespace = n.oid WHERE nspname = 'core' AND proname = 'sort'"));
            _arraySortFunctionExists.set(selector.exists());
        }

        // Array sort function should always exist in LabKey scope (for now)
        assert !scope.isLabKeyScope() || _arraySortFunctionExists.get();
    }

    @Override
    public SQLFragment getGroupConcat(SQLFragment sql, boolean distinct, boolean sorted, @NotNull SQLFragment delimiterSQL, boolean includeNulls)
    {
        // Sort function might not exist in external datasource; skip that syntax if not
        boolean useSortFunction = sorted && _arraySortFunctionExists.get();
        SQLFragment result = new SQLFragment();

        if (useSortFunction)
        {
            result.unsafeAppend("array_to_string(");
            result.unsafeAppend("core.sort(");   // TODO: Switch to use ORDER BY option inside array aggregate instead of our custom function
            result.unsafeAppend("array_agg(");
            if (distinct)
            {
                result.unsafeAppend("DISTINCT ");
            }

            if (includeNulls)
            {
                result.unsafeAppend("COALESCE(CAST(");
                result.append(sql);
                result.unsafeAppend(" AS VARCHAR), '')");
            }
            else
            {
                result.append(sql);
            }

            result.unsafeAppend(")"); // array_agg
            result.unsafeAppend(")"); // core.sort
        }
        else
        {
            result.unsafeAppend("string_agg(");
            if (distinct)
            {
                result.unsafeAppend("DISTINCT ");
            }

            if (includeNulls)
            {
                result.unsafeAppend("COALESCE(");
                result.append(sql);
                result.unsafeAppend("::text, '')");
            }
            else
            {
                result.append(sql);
                result.unsafeAppend("::text");
            }
        }

        result.unsafeAppend(", ");
        result.append(delimiterSQL);
        result.unsafeAppend(")"); // array_to_string | string_agg

        return result;
    }

    @Override
    public SQLFragment getAnalyzeCommandForTable(SQLFragment tableName)
    {
        return SQLFragment.unsafe("ANALYZE ").append(tableName);
    }

    private void initializeInClauseGenerator(DbScope scope)
    {
        _inClauseGenerator = getJdbcVersion(scope) >= 4 ? new ArrayParameterInClauseGenerator(scope) : new ParameterMarkerInClauseGenerator();
    }

    @Override
    public InClauseGenerator getDefaultInClauseGenerator()
    {
        return _inClauseGenerator;
    }

    @Override
    public TempTableInClauseGenerator getTempTableInClauseGenerator()
    {
        return _tempTableInClauseGenerator;
    }

    @Override
    public void addAdminWarningMessages(Warnings warnings, boolean showAllWarnings)
    {
        super.addAdminWarningMessages(warnings, showAllWarnings);
        if (showAllWarnings)
            warnings.add(HtmlString.of(PostgreSqlDialectFactory.getStandardWarningMessage("has not been tested against", getMajorVersion() + ".x")));

        addTimeDifferenceWarning(warnings, showAllWarnings);
    }

    private int getIdentifierMaxByteLength()
    {
        return _maxIdentifierByteLength;
    }

    @Override
    public boolean isIdentifierTooLong(String identifier)
    {
        return identifier.getBytes(StandardCharsets.UTF_8).length > getIdentifierMaxByteLength();
    }

    @Override
    public String truncateAndJoin(String... parts)
    {
        String ret = String.join("$", parts);

        if (isIdentifierTooLong(ret))
        {
            int maxBytes = getIdentifierMaxByteLength();
            StringBuilder sb = new StringBuilder(maxBytes);
            int partsLength = parts.length;
            int remainingBytes = maxBytes - partsLength + 1; // Make room for dollar signs
            for (int i = 0; i < partsLength; i++)
            {
                String truncated = truncateBytes(parts[i], remainingBytes / (partsLength - i));
                if (i > 0)
                    sb.append("$");
                sb.append(truncated);
                remainingBytes -= truncated.getBytes(StandardCharsets.UTF_8).length;
            }
            ret = sb.toString();
            assert ret.getBytes(StandardCharsets.UTF_8).length <= maxBytes;
        }

        return ret;
    }

    @Override
    public String truncate(String str, int reserved)
    {
        return truncateBytes(str, getIdentifierMaxByteLength() - reserved);
    }

    // Truncates based on UTF-8 bytes
    private static String truncateBytes(String str, int maxBytes)
    {
        if (maxBytes < 13)
            throw new IllegalStateException("maxBytes for legal name too small: " + maxBytes);
        int len = str.getBytes(StandardCharsets.UTF_8).length;
        if (len > maxBytes)
        {
            String prefix = generateIdentifierPrefix(str);
            str = prefix + StringUtilsLabKey.rightUtf8Bytes(str, maxBytes - prefix.getBytes(StandardCharsets.UTF_8).length);
        }
        assert str.getBytes(StandardCharsets.UTF_8).length <= maxBytes;
        assert !StringUtilsLabKey.hasBrokenSurrogate(str);
        return str;
    }

    @Override
    public boolean canShowExecutionPlan(ExecutionPlanType type)
    {
        return true;
    }

    @Override
    protected Collection<String> getQueryExecutionPlan(Connection conn, DbScope scope, SQLFragment sql, ExecutionPlanType type)
    {
        SQLFragment copy = new SQLFragment(sql);
        copy.insert(0, type == ExecutionPlanType.Estimated ? "EXPLAIN " : "EXPLAIN (ANALYZE, BUFFERS, SETTINGS) ");

        return new SqlSelector(scope, conn, copy).getCollection(String.class);
    }

    @Override
    // No need to split up PostgreSQL scripts; execute all statements in a single block (unless we have a special stored proc call).
    protected Pattern getSQLScriptSplitPattern()
    {
        return null;
    }

    private static final Pattern PROC_PATTERN = Pattern.compile("^\\s*SELECT\\s+core\\.(executeJava(?:Upgrade|Initialization)Code\\s*\\(\\s*'(.+)'\\s*\\))\\s*;\\s*$", Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);

    @NotNull
    @Override
    protected Pattern getSQLScriptProcPattern()
    {
        return PROC_PATTERN;
    }

    @Override
    protected void checkSqlScript(String lowerNoComments, String lowerNoCommentsNoWhiteSpace, Collection<String> errors)
    {
        if (lowerNoCommentsNoWhiteSpace.contains("setsearch_pathto"))
            errors.add("Do not use \"SET search_path TO <schema>\". Instead, schema-qualify references to all objects.");

        if (!lowerNoCommentsNoWhiteSpace.endsWith(";"))
            errors.add("Script must end with a semicolon");
    }

    @Override
    public @NotNull Collection<Sequence> getAutoIncrementSequences(TableInfo table)
    {
        SQLFragment sql = SQLFragment.unsafe("""
            SELECT SchemaName, TableName, ColumnName, LastValue FROM (
                SELECT
                    s.relname AS SequenceName, -- Not used
                    tns.nspname AS SchemaName,
                    t.relname AS TableName,
                    a.attname AS ColumnName,
                    seq.last_value AS LastValue,
                    sns.nspname AS SequenceSchema -- Not used. In theory, sequence could live in a different schema, but not our practice
                FROM
                    pg_depend d
                JOIN
                    pg_class s ON d.objid = s.oid -- The sequence
                JOIN
                    pg_namespace sns ON s.relnamespace = sns.oid
                JOIN
                    pg_class t ON d.refobjid = t.oid -- The table
                JOIN
                    pg_namespace tns ON t.relnamespace = tns.oid
                JOIN
                    pg_attribute a ON d.refobjid = a.attrelid AND d.refobjsubid = a.attnum
                JOIN
                    pg_sequences seq ON s.relname = seq.SequenceName AND tns.nspname = seq.SchemaName -- maybe sns.nspname instead? but that is slower...
                WHERE
                    s.relkind = 'S' -- Sequence
                    AND t.relkind IN ('r', 'P') -- Table (regular table or partitioned table)
                    AND d.deptype IN ('a', 'i') -- Automatic dependency for DEFAULT or index-related for PK
            ) AS x
            WHERE SchemaName ILIKE ? AND TableName ILIKE ?
            """,
            table.getSchema().getName(),
            table.getName()
        );
        return new SqlSelector(table.getSchema(), sql).getCollection(Sequence.class);
    }

    @Override
    public String getBinaryDataType()
    {
        return "BYTEA";
    }

    @Override
    public String getGlobalTempTablePrefix()
    {
        return DbSchema.TEMP_SCHEMA_NAME + ".";
    }

    @Override
    public String getDropIndexCommand(String tableName, String indexName)
    {
        return "DROP INDEX " + indexName;
    }

    @Override
    public String getCreateDatabaseSql(String dbName)
    {
        // This will handle both mixed case and special characters on PostgreSQL
        var legal = makeIdentifierFromMetaDataName(dbName);
        return SQLFragment.unsafe("CREATE DATABASE ").appendIdentifier(legal).unsafeAppend(" WITH ENCODING 'UTF8'").getRawSQL();
    }

    @Override
    public String getCreateSchemaSql(String schemaName)
    {
        if (!isLegalName(schemaName) || isReserved(schemaName))
            throw new IllegalArgumentException("Not a legal schema name: " + schemaName);

        //Quoted schema names are bad news
        return "CREATE SCHEMA " + schemaName;
    }

    @Override
    public String getTruncateSql(String tableName)
    {
        // To be consistent with MS SQL server, always restart the sequence.  Note that the default for postgres
        // is to continue the sequence but we don't have this option with MS SQL Server
        return "TRUNCATE TABLE " + tableName + " RESTART IDENTITY";
    }

    @Override
    public List<SQLFragment> getChangeStatements(TableChange change)
    {
        List<SQLFragment> result = new ArrayList<>();
        switch (change.getType())
        {
            case CreateTable -> result.addAll(getCreateTableStatements(change));
            case DropTable -> {
                SQLFragment f = SQLFragment.unsafe("DROP TABLE ");
                f.appendIdentifier(change.getSchemaName()).unsafeAppend(".").appendIdentifier(change.getTableName());
                result.add(f);
            }
            case AddColumns -> result.addAll(getAddColumnsStatements(change));
            case DropColumns -> result.add(getDropColumnsStatement(change));
            case RenameColumns -> result.addAll(getRenameColumnsStatement(change));
            case DropIndicesByName -> result.addAll(getDropIndexByNameStatements(change));
            case DropConstraintsByName -> result.addAll(getDropConstraintsByNameStatements(change));
            case AddIndices -> result.addAll(getCreateIndexStatements(change));
            case ResizeColumns, ChangeColumnTypes -> result.addAll(getChangeColumnTypeStatement(change));
            case DropConstraints -> result.addAll(getDropConstraintsStatement(change));
            case AddConstraints -> result.addAll(getAddConstraintsStatement(change));
            default -> throw new IllegalArgumentException("Unsupported change type: " + change.getType());
        }

        return result;
    }

    private Collection<? extends SQLFragment> getDropIndexByNameStatements(TableChange change)
    {
        List<SQLFragment> statements = new ArrayList<>();
        for (String indexName : change.getIndicesToBeDroppedByName())
        {
            statements.add(getDropIndexCommand(change, indexName));
        }
        return statements;
    }

    private SQLFragment getDropIndexCommand(TableChange change, String indexName)
    {
        SQLFragment f = SQLFragment.unsafe("DROP INDEX ");
        f.appendIdentifier(change.getSchemaName()).unsafeAppend(".").appendIdentifier(indexName);
        return f;
    }

    private Collection<? extends SQLFragment> getDropConstraintsByNameStatements(TableChange change)
    {
        List<SQLFragment> statements = new ArrayList<>();
        for (String constraintName : change.getConstraintsToBeDroppedByName())
        {
            SQLFragment f = SQLFragment.unsafe("ALTER TABLE ");
            f.appendIdentifier(change.getSchemaName()).unsafeAppend(".").appendIdentifier(change.getTableName());
            f.unsafeAppend(" DROP CONSTRAINT ").appendIdentifier(constraintName);
            statements.add(f);
        }
        return statements;
    }

    /**
     * We've historically created lower-cased column names in provisioned tables in Postgres. Keep doing that
     * for consistency, though ideally we'd stop doing this and update all existing provisioned tables.
     */
    private DatabaseIdentifier makePropertyIdentifier(String name)
    {
        if (isIdentifierTooLong(name))
            throw new UnsupportedOperationException("Name is too long: " + name);
        return new _DatabaseIdentifier(name, quoteIdentifier(name.toLowerCase()), this);
    }

    /**
     * Generate the Alter Table statement to change the size or type of the column
     * <p>
     * NOTE: expects data size check to be done prior,
     *       will throw a SQL exception if not able to change size due to existing data
     */
    private List<SQLFragment> getChangeColumnTypeStatement(TableChange change)
    {
        List<SQLFragment> statements = new ArrayList<>();

        // Postgres allows executing multiple ALTER COLUMN statements under one ALTER TABLE
        List<SQLFragment> nonDateTimeClauses = new ArrayList<>();

        for (PropertyStorageSpec column : change.getColumns())
        {
            PropertyType oldPropertyType = null;
            if (change.getOldPropTypes() != null)
                oldPropertyType = change.getOldPropTypes().get(column.getName());
            DatabaseIdentifier columnIdent = makePropertyIdentifier(column.getName());
            if (column.getJdbcType().isDateOrTime())
            {
                String tempColumnName = column.getName() + "~~temp~~";
                DatabaseIdentifier tempColumnIdent = makePropertyIdentifier(tempColumnName);

                // 1) ADD temp column
                SQLFragment addTemp = SQLFragment.unsafe("ALTER TABLE ");
                addTemp.appendIdentifier(change.getSchemaName()).unsafeAppend(".").appendIdentifier(change.getTableName());
                addTemp.unsafeAppend(" ADD COLUMN ").append(getSqlColumnSpec(column, tempColumnName));
                statements.add(addTemp);

                // 2) UPDATE: copy casted value to temp column
                SQLFragment update = SQLFragment.unsafe("UPDATE ");
                update.appendIdentifier(change.getSchemaName()).unsafeAppend(".").appendIdentifier(change.getTableName());
                update.unsafeAppend(" SET ").appendIdentifier(tempColumnIdent);
                update.unsafeAppend(" = CAST(").appendIdentifier(columnIdent).unsafeAppend(" AS ").append(getSqlTypeNameAsSql(column)).unsafeAppend(")");
                statements.add(update);

                // 3) DROP original column
                SQLFragment drop = SQLFragment.unsafe("ALTER TABLE ");
                drop.appendIdentifier(change.getSchemaName()).unsafeAppend(".").appendIdentifier(change.getTableName());
                drop.unsafeAppend(" DROP COLUMN ").appendIdentifier(columnIdent);
                statements.add(drop);

                // 4) RENAME temp column to original column name
                SQLFragment rename = SQLFragment.unsafe("ALTER TABLE ");
                rename.appendIdentifier(change.getSchemaName()).unsafeAppend(".").appendIdentifier(change.getTableName());
                rename.unsafeAppend(" RENAME COLUMN ").appendIdentifier(tempColumnIdent).unsafeAppend(" TO ").appendIdentifier(columnIdent);
                statements.add(rename);
            }
            else if (oldPropertyType == PropertyType.MULTI_CHOICE && column.getJdbcType().isText())
            {
                // Converting from text[] (array) to text requires an intermediate column and transformation
                String tempColumnName = column.getName() + "~~temp~~";
                DatabaseIdentifier tempColumnIdent = makePropertyIdentifier(tempColumnName);

                // 1) ADD temp column of text type
                SQLFragment addTemp = SQLFragment.unsafe("ALTER TABLE ");
                addTemp.appendIdentifier(change.getSchemaName()).unsafeAppend(".").appendIdentifier(change.getTableName());
                addTemp.unsafeAppend(" ADD COLUMN ").append(getSqlColumnSpec(column, tempColumnName));
                statements.add(addTemp);

                // 2) UPDATE: convert and copy value to temp column
                //    - NULL array -> NULL
                //    - empty array -> NULL
                //    - non-empty array -> concatenate array elements with comma (', ')
                SQLFragment update = SQLFragment.unsafe("UPDATE ");
                update.appendIdentifier(change.getSchemaName()).unsafeAppend(".").appendIdentifier(change.getTableName());
                update.unsafeAppend(" SET ").appendIdentifier(tempColumnIdent).unsafeAppend(" = CASE ");
                update.unsafeAppend(" WHEN ").appendIdentifier(columnIdent).unsafeAppend(" IS NULL THEN NULL ");
                update.unsafeAppend(" WHEN COALESCE(array_length(").appendIdentifier(columnIdent).unsafeAppend(", 1), 0) = 0 THEN NULL ");
                update.unsafeAppend(" ELSE array_to_string(").appendIdentifier(columnIdent).unsafeAppend(", ', ') END");
                statements.add(update);

                // 3) DROP original column
                SQLFragment drop = SQLFragment.unsafe("ALTER TABLE ");
                drop.appendIdentifier(change.getSchemaName()).unsafeAppend(".").appendIdentifier(change.getTableName());
                drop.unsafeAppend(" DROP COLUMN ").appendIdentifier(columnIdent);
                statements.add(drop);

                // 4) RENAME temp column to original column name
                SQLFragment rename = SQLFragment.unsafe("ALTER TABLE ");
                rename.appendIdentifier(change.getSchemaName()).unsafeAppend(".").appendIdentifier(change.getTableName());
                rename.unsafeAppend(" RENAME COLUMN ").appendIdentifier(tempColumnIdent).unsafeAppend(" TO ").appendIdentifier(columnIdent);
                statements.add(rename);
            }
            else if (column.getJdbcType() == JdbcType.ARRAY)
            {
                // Converting from text to text[] requires an intermediate column and transformation
                String tempColumnName = column.getName() + "~~temp~~";
                DatabaseIdentifier tempColumnIdent = makePropertyIdentifier(tempColumnName);

                // 1) ADD temp column of array type (e.g., text[])
                SQLFragment addTemp = SQLFragment.unsafe("ALTER TABLE ");
                addTemp.appendIdentifier(change.getSchemaName()).unsafeAppend(".").appendIdentifier(change.getTableName());
                addTemp.unsafeAppend(" ADD COLUMN ").append(getSqlColumnSpec(column, tempColumnName));
                statements.add(addTemp);

                // 2) UPDATE: copy converted value to temp column as single-element array
                //    - NULL or blank ('') -> empty array []
                //    - otherwise -> single-element array [text]
                SQLFragment update = SQLFragment.unsafe("UPDATE ");
                update.appendIdentifier(change.getSchemaName()).unsafeAppend(".").appendIdentifier(change.getTableName());
                update.unsafeAppend(" SET ").appendIdentifier(tempColumnIdent);
                update.unsafeAppend(" = CASE WHEN ").appendIdentifier(columnIdent).unsafeAppend(" IS NULL OR ").appendIdentifier(columnIdent).unsafeAppend(" = '' THEN ARRAY[]::text[] ELSE ARRAY[");
                update.appendIdentifier(columnIdent).unsafeAppend("]::text[] END");
                statements.add(update);

                // 3) DROP original column
                SQLFragment drop = SQLFragment.unsafe("ALTER TABLE ");
                drop.appendIdentifier(change.getSchemaName()).unsafeAppend(".").appendIdentifier(change.getTableName());
                drop.unsafeAppend(" DROP COLUMN ").appendIdentifier(columnIdent);
                statements.add(drop);

                // 4) RENAME temp column to original column name
                SQLFragment rename = SQLFragment.unsafe("ALTER TABLE ");
                rename.appendIdentifier(change.getSchemaName()).unsafeAppend(".").appendIdentifier(change.getTableName());
                rename.unsafeAppend(" RENAME COLUMN ").appendIdentifier(tempColumnIdent).unsafeAppend(" TO ").appendIdentifier(columnIdent);
                statements.add(rename);
            }
            else
            {
                SQLFragment dbType;
                if (column.getJdbcType().isText())
                {
                    // Using the common default max size to make type change to text
                    dbType = column.getSize() == -1 || column.getSize() > SqlDialect.MAX_VARCHAR_SIZE ?
                        Objects.requireNonNull(getSqlTypeNameAsSql(JdbcType.LONGVARCHAR)) :
                        Objects.requireNonNull(getSqlTypeNameAsSql(column.getJdbcType())).unsafeAppend("(").appendValue(column.getSize()).unsafeAppend(")");
                }
                else if (column.getJdbcType().isDecimal())
                {
                    dbType = Objects.requireNonNull(getSqlTypeNameAsSql(column.getJdbcType())).unsafeAppend(DEFAULT_DECIMAL_SCALE_PRECISION);
                }
                else
                {
                    dbType = Objects.requireNonNull(getSqlTypeNameAsSql(column.getJdbcType()));
                }

                SQLFragment clause = new SQLFragment();
                clause.unsafeAppend("ALTER COLUMN ").appendIdentifier(columnIdent).unsafeAppend(" TYPE ").append(dbType);
                nonDateTimeClauses.add(clause);
            }
        }

        if (!nonDateTimeClauses.isEmpty())
        {
            SQLFragment alter = SQLFragment.unsafe("ALTER TABLE ");
            alter.appendIdentifier(change.getSchemaName()).unsafeAppend(".").appendIdentifier(change.getTableName());
            alter.unsafeAppend(" ");
            SQLFragment.SqlSeparator sep = SQLFragment.sep("", ", ");
            for (SQLFragment c : nonDateTimeClauses)
            {
                alter.append(sep.next()).append(c);
            }
            statements.add(alter);
        }

        return statements;
    }

    private List<SQLFragment> getRenameColumnsStatement(TableChange change)
    {
        List<SQLFragment> statements = new ArrayList<>();
        for (Map.Entry<String, String> oldToNew : change.getColumnRenames().entrySet())
        {
            DatabaseIdentifier oldIdentifier = makePropertyIdentifier(oldToNew.getKey());
            DatabaseIdentifier newIdentifier = makePropertyIdentifier(oldToNew.getValue());
            if (!oldIdentifier.equals(newIdentifier))
            {
                SQLFragment f = SQLFragment.unsafe("ALTER TABLE ");
                f.appendIdentifier(change.getSchemaName()).unsafeAppend(".").appendIdentifier(change.getTableName());
                f.unsafeAppend(" RENAME COLUMN ").appendIdentifier(oldIdentifier).unsafeAppend(" TO ").appendIdentifier(newIdentifier);
                statements.add(f);
            }
        }

        return statements;
    }

    private SQLFragment getDropColumnsStatement(TableChange change)
    {
        List<SQLFragment> sqlParts = new ArrayList<>();
        for (PropertyStorageSpec prop : change.getColumns())
        {
            SQLFragment sql = SQLFragment.unsafe("DROP COLUMN ");
            if (prop.getExactName())
            {
                sql.appendIdentifier(quoteIdentifier(prop.getName()));
            }
            else
            {
                sql.appendIdentifier(makePropertyIdentifier(prop.getName()));
            }
            sqlParts.add(sql);
        }

        SQLFragment f = SQLFragment.unsafe("ALTER TABLE ");
        f.appendIdentifier(change.getSchemaName()).unsafeAppend(".").appendIdentifier(change.getTableName());
        f.unsafeAppend(" ").append(sqlParts, ", ");
        return f;
    }

    // TODO if there are cases where user-defined columns need indices, this method will need to support
    // creating indices like getCreateTableStatement does.
    private List<SQLFragment> getAddColumnsStatements(TableChange change)
    {
        List<SQLFragment> statements = new ArrayList<>();
        String pkColumn = null;
        Constraint constraint = null;

        List<SQLFragment> columnSpecs = new ArrayList<>();
        for (PropertyStorageSpec prop : change.getColumns())
        {
            columnSpecs.add(getSqlColumnSpec(prop));
            if (prop.isPrimaryKey())
            {
                assert null == pkColumn : "no more than one primary key defined";
                pkColumn = prop.getName();
                constraint = new Constraint(change.getTableName(), Constraint.CONSTRAINT_TYPES.PRIMARYKEY, false, null);
            }
        }

        SQLFragment alter = SQLFragment.unsafe("ALTER TABLE ");
        alter.appendIdentifier(change.getSchemaName()).unsafeAppend(".").appendIdentifier(change.getTableName());
        alter.unsafeAppend(" ");
        SQLFragment.SqlSeparator sep = SQLFragment.sep("", ", ");
        for (SQLFragment col : columnSpecs)
        {
            alter.append(sep.next());
            alter.unsafeAppend("ADD COLUMN ");
            alter.append(col);
        }
        statements.add(alter);
        if (null != pkColumn)
        {
            SQLFragment addPk = SQLFragment.unsafe("ALTER TABLE ");
            addPk.appendIdentifier(change.getSchemaName()).unsafeAppend(".").appendIdentifier(change.getTableName());
            addPk.unsafeAppend(" ADD CONSTRAINT ").appendIdentifier(constraint.getName())
                .unsafeAppend(" ").append(constraint.getType().getSqlFragment()).unsafeAppend(" (")
                .appendIdentifier(makePropertyIdentifier(pkColumn)).unsafeAppend(")");
            statements.add(addPk);
        }

        return statements;
    }

    private List<SQLFragment> getDropConstraintsStatement(TableChange change)
    {
        return change.getConstraints().stream().map(constraint -> {
            SQLFragment f = SQLFragment.unsafe("ALTER TABLE ");
            f.appendIdentifier(change.getSchemaName()).unsafeAppend(".").appendIdentifier(change.getTableName());
            f.unsafeAppend(" DROP CONSTRAINT ").appendIdentifier(constraint.getName());
            return f;
        }).collect(Collectors.toList());
    }

    private List<SQLFragment> getAddConstraintsStatement(TableChange change)
    {
        List<SQLFragment> statements = new ArrayList<>();
        Collection<Constraint> constraints = change.getConstraints();

        if (null!=constraints && !constraints.isEmpty())
        {
            statements = constraints.stream().map(constraint -> {
                List<SQLFragment> columns = new ArrayList<>();
                for (String col : constraint.getColumns())
                {
                    columns.add(new SQLFragment().appendIdentifier(col));
                }

                SQLFragment f = new SQLFragment();
                f.unsafeAppend("DO $$\nBEGIN\nIF NOT EXISTS\n(SELECT 1 FROM information_schema.constraint_column_usage\nWHERE table_name = ")
                    .appendStringLiteral(change.getSchemaName() + "." + change.getTableName(), this)
                    .unsafeAppend(" and constraint_name = ")
                    .appendStringLiteral(constraint.getName(), this)
                    .unsafeAppend(") THEN\nALTER TABLE ");
                f.appendIdentifier(change.getSchemaName()).unsafeAppend(".").appendIdentifier(change.getTableName());
                f.unsafeAppend(" ADD CONSTRAINT ").appendIdentifier(constraint.getName()).unsafeAppend(" ")
                    .append(constraint.getType().getSqlFragment()).unsafeAppend(" (")
                    .append(columns, ",")
                    .unsafeAppend(")").appendEOS().unsafeAppend("\nEND IF)").appendEOS().unsafeAppend("\nEND$$").appendEOS();
                return f;
            }).collect(Collectors.toList());
        }

        return statements;
    }

    private List<SQLFragment> getCreateTableStatements(TableChange change)
    {
        List<SQLFragment> statements = new ArrayList<>();
        List<SQLFragment> createTableSqlParts = new ArrayList<>();
        String pkColumn = null;
        for (PropertyStorageSpec prop : change.getColumns())
        {
            createTableSqlParts.add(getSqlColumnSpec(prop));
            if (prop.isPrimaryKey())
            {
                assert null == pkColumn : "no more than one primary key defined";
                pkColumn = prop.getName();
            }
        }

        for (PropertyStorageSpec.ForeignKey foreignKey : change.getForeignKeys())
        {
            DbSchema schema = DbSchema.get(foreignKey.getSchemaName(), DbSchemaType.Module);
            TableInfo tableInfo = foreignKey.isProvisioned() ?
                foreignKey.getTableInfoProvisioned() :
                schema.getTable(foreignKey.getTableName());
            String constraintName = "fk_" + foreignKey.getColumnName() + "_" + change.getTableName() + "_" + tableInfo.getName();
            SQLFragment fkFrag = SQLFragment.unsafe("CONSTRAINT ");
            fkFrag.appendIdentifier(constraintName)
                .unsafeAppend(" FOREIGN KEY (")
                .appendIdentifier(makePropertyIdentifier(foreignKey.getColumnName()))
                .unsafeAppend(") REFERENCES ")
                .appendIdentifier(tableInfo.getSchema().getName()).unsafeAppend(".").appendIdentifier(tableInfo.getName())
                .unsafeAppend(" (")
                .appendIdentifier(makePropertyIdentifier(foreignKey.getForeignColumnName()))
                .unsafeAppend(")");
            createTableSqlParts.add(fkFrag);
        }

        SQLFragment create = SQLFragment.unsafe("CREATE TABLE ");
        create.appendIdentifier(change.getSchemaName()).unsafeAppend(".").appendIdentifier(change.getTableName());
        create.unsafeAppend(" (").append(createTableSqlParts, ", ").unsafeAppend(")");
        statements.add(create);
        if (null != pkColumn)
        {
            // Making this just for consistent naming
            Constraint constraint = new Constraint(change.getTableName(), Constraint.CONSTRAINT_TYPES.PRIMARYKEY, false, null);

            SQLFragment addPk = SQLFragment.unsafe("ALTER TABLE ");
            addPk.appendIdentifier(change.getSchemaName()).unsafeAppend(".").appendIdentifier(change.getTableName());
            addPk.unsafeAppend(" ADD CONSTRAINT ").appendIdentifier(constraint.getName())
                .unsafeAppend(" ").append(constraint.getType().getSqlFragment()).unsafeAppend(" (")
                .appendIdentifier(makePropertyIdentifier(pkColumn)).unsafeAppend(")");
            statements.add(addPk);
        }

        statements.addAll(getCreateIndexStatements(change));
        statements.addAll(getAddConstraintsStatement(change));
        return statements;
    }

    private List<SQLFragment> getCreateIndexStatements(TableChange change)
    {
        List<SQLFragment> statements = new ArrayList<>();
        for (PropertyStorageSpec.Index index : change.getIndexedColumns())
        {
            String newIndexName = nameIndex(change.getTableName(), index.columnNames);
            SQLFragment f = SQLFragment.unsafe("CREATE ");
            if (index.isUnique)
                f.unsafeAppend("UNIQUE ");
            f.unsafeAppend("INDEX ").appendIdentifier(newIndexName).unsafeAppend(" ON ");
            f.appendIdentifier(change.getSchemaName()).unsafeAppend(".").appendIdentifier(change.getTableName());
            f.unsafeAppend(" (");
            SQLFragment.SqlSeparator separator = SQLFragment.sep("", ", ");
            for (String columnName : index.columnNames)
            {
                f.append(separator.next()).appendIdentifier(makePropertyIdentifier(columnName));
            }
            f.unsafeAppend(")");
            f.appendEOS();
            statements.add(f);

            if (index.isClustered)
            {
                SQLFragment c = new SQLFragment();
                c.unsafeAppend("CLUSTER ");
                c.appendIdentifier(change.getSchemaName()).unsafeAppend(".").appendIdentifier(change.getTableName());
                c.unsafeAppend(" USING ").appendIdentifier(newIndexName);
                statements.add(c);
            }
        }
        return statements;
    }

    @Override
    public String nameIndex(String tableName, String[] indexedColumns)
    {
        return AliasManager.makeLegalName(tableName + '_' + StringUtils.join(indexedColumns, "_"), this);
    }

    private SQLFragment getSqlColumnSpec(PropertyStorageSpec prop)
    {
        return getSqlColumnSpec(prop, prop.getName());
    }

    private SQLFragment getSqlColumnSpec(PropertyStorageSpec prop, String columnName)
    {
        SQLFragment colSpec = new SQLFragment();
        colSpec.appendIdentifier(makePropertyIdentifier(columnName)).unsafeAppend(" ");
        colSpec.append(getSqlTypeNameAsSql(prop));

        // Apply size and precision to varchar and Decimal types
        if (prop.getJdbcType() == JdbcType.VARCHAR && prop.getSize() != -1 && prop.getSize() <= SqlDialect.MAX_VARCHAR_SIZE)
        {
            colSpec.unsafeAppend("(").appendValue(prop.getSize()).unsafeAppend(")");
        }
        else if (prop.getJdbcType() == JdbcType.DECIMAL)
        {
            colSpec.unsafeAppend(DEFAULT_DECIMAL_SCALE_PRECISION);
        }

        // CONSIDER let the PropertyType to modify PropertyStorageSpec in the cosntructor
        // For now we have hard-coded some behavior for PropertyType.MULTI_CHOICE
        boolean isMultiChoice = PropertyType.MULTI_CHOICE.getTypeUri().equals(prop.getTypeURI());

        if (prop.isPrimaryKey() || !prop.isNullable() || isMultiChoice)
            colSpec.unsafeAppend(" NOT NULL");

        if (null != prop.getDefaultValue())
        {
            if (prop.getJdbcType() == JdbcType.BOOLEAN)
            {
                colSpec.unsafeAppend(" DEFAULT ");
                colSpec.appendValue((Boolean)prop.getDefaultValue(), this);
            }
            else if (prop.getJdbcType() == JdbcType.VARCHAR)
            {
                colSpec.unsafeAppend(" DEFAULT ");
                colSpec.appendStringLiteral(prop.getDefaultValue().toString(), this);
            }
            else
            {
                throw new IllegalArgumentException("Default value on type " + prop.getJdbcType().name() + " is not supported.");
            }
        }
        else if (isMultiChoice)
        {
            colSpec.unsafeAppend(" DEFAULT '{}'::text[]");
        }
        return colSpec;
    }

    @Override
    public void purgeTempSchema(Map<String, TempTableTracker> createdTableNames)
    {
        try
        {
            trackTempTables(createdTableNames);
        }
        catch (SQLException e)
        {
            LOG.warn("error cleaning up temp schema", e);
        }

        DbSchema coreSchema = CoreSchema.getInstance().getSchema();
        SqlExecutor executor = new SqlExecutor(coreSchema);

        //rs = conn.getMetaData().getFunctions(dbName, tempSchemaName, "%");

        new SqlSelector(coreSchema, SQLFragment.unsafe("SELECT proname AS SPECIFIC_NAME, CAST(proargtypes AS VARCHAR) FROM pg_proc WHERE pronamespace=(select oid from pg_namespace where nspname = ?)", DbSchema.getTemp().getName())).forEach(
            new ForEachBlock<>()
            {
                private Map<String, String> _types = null;

                @Override
                public void exec(ResultSet rs) throws SQLException
                {
                    if (null == _types)
                    {
                        _types = new HashMap<>();
                        new SqlSelector(coreSchema, SQLFragment.unsafe("SELECT CAST(oid AS VARCHAR) as oid, typname, (select nspname from pg_namespace where oid = typnamespace) as nspname FROM pg_type")).forEach(type ->
                            _types.put(type.getString(1), quoteIdentifier(type.getString(3)) + "." + quoteIdentifier(type.getString(2))));
                    }

                    String name = rs.getString(1);
                    String[] oids = StringUtils.split(rs.getString(2), ' ');
                    SQLFragment drop = SQLFragment.unsafe("DROP FUNCTION temp.").appendIdentifier(quoteIdentifier(name));
                    drop.unsafeAppend("(");
                    SQLFragment.SqlSeparator comma = SQLFragment.sep("", ",");
                    for (String oid : oids)
                    {
                        drop.append(comma.next()).appendIdentifier(_types.get(oid));
                    }
                    drop.unsafeAppend(")");

                    try
                    {
                        executor.execute(drop);
                    }
                    catch (BadSqlGrammarException x)
                    {
                        LOG.warn("could not clean up postgres function : temp.{}", name, x);
                    }
                }
            });

        // TODO delete types in temp schema as well! search for "CREATE TYPE" in StatementUtils.java
    }

    //
    // ARRAY and SET syntax
    //

    // NOTE LabKey currently does not support ARRAY[VARCHAR], use ARRAY[text] instead
    //
    // Postgres string literals can be auto-cast to both VARCHAR and TEXT.  These all work
    //    'color' = 'color'::varchar
    //    'color' = 'color'::text
    //     ARRAY['color'] = ARRAY['color'::text];
    // However, ARRAY[text] cannot be auto cast to ARRAY[varchar]
    //     ARRAY['color'] = ARRAY['color'::varchar];    -- ERROR!
    //


    @Override
    public boolean supportsArrays()
    {
        return true;
    }

    @Override
    public SQLFragment array_unnest(JdbcType elementType, Collection<?> values)
    {
        // A typed array lets the JDBC driver pick the element type even when the first element is null
        Object[] array = values.toArray(n -> (Object[]) Array.newInstance(elementType.getJavaClass(), n));
        return SQLFragment.unsafe("SELECT unnest(CAST(? AS ")
            .append(getSqlTypeNameAsSql(elementType))
            .unsafeAppend("[]))")
            .add(array);
    }

    @Override
    public SQLFragment array_construct(SQLFragment[] elements)
    {
        SQLFragment ret = new SQLFragment();
        ret.unsafeAppend("ARRAY[");
        SQLFragment.SqlSeparator separator = SQLFragment.sep("", ", ");
        for (SQLFragment element : elements)
        {
            ret.append(separator.next());
            ret.append(element);
        }
        ret.unsafeAppend("]");
        return ret;
    }

    @Override
    public SQLFragment array_is_empty(SQLFragment a)
    {
        return SQLFragment.unsafe("(cardinality(").append(a).unsafeAppend(")=0)");
    }

    @Override
    public SQLFragment array_all_in_array(SQLFragment a, SQLFragment b)
    {
        SQLFragment ret = new SQLFragment();
        ret.unsafeAppend("(").append(a).unsafeAppend(") <@ (").append(b).unsafeAppend(")");
        return ret;
    }

    @Override
    public SQLFragment array_some_in_array(SQLFragment a, SQLFragment b)
    {
        SQLFragment ret = new SQLFragment();
        ret.unsafeAppend("(").append(a).unsafeAppend(") && (").append(b).unsafeAppend(")");
        return ret;
    }

    @Override
    public SQLFragment array_none_in_array(SQLFragment a, SQLFragment b)
    {
        return SQLFragment.unsafe(" NOT (").append(array_some_in_array(a, b)).unsafeAppend(")");
    }

    @Override
    public SQLFragment array_same_array(SQLFragment a, SQLFragment b)
    {
        SQLFragment ret = new SQLFragment();
        ret.append(array_all_in_array(a, b)).unsafeAppend(" AND ").append(array_all_in_array(b, a));
        return ret;
    }

    @Override
    public SQLFragment array_not_same_array(SQLFragment a, SQLFragment b)
    {
        SQLFragment ret = new SQLFragment();
        ret.unsafeAppend("NOT (").append(array_all_in_array(a, b)).unsafeAppend(") OR NOT (").append(array_all_in_array(b, a)).unsafeAppend(")");
        return ret;
    }

    @Override
    public SQLFragment element_in_array(SQLFragment a, SQLFragment b)
    {
        SQLFragment ret = new SQLFragment();
        ret.unsafeAppend("(").append(a).unsafeAppend(")");
        // DOCs imply that IS NOT DISTINCT FROM ANY should work, but it doesn't???
        // ret.append(" IS NOT DISTINCT FROM ANY(");
        ret.unsafeAppend(" = ANY(");
        ret.append(b);
        ret.unsafeAppend(")");
        return ret;
    }

    @Override
    public SQLFragment element_not_in_array(SQLFragment a, SQLFragment b)
    {
        SQLFragment ret = new SQLFragment();
        ret.unsafeAppend("(").append(a).unsafeAppend(")");
        // DOCs imply that IS NOT DISTINCT FROM ANY should work, but it doesn't???
        // ret.append(" IS DISTINCT FROM ALL(");
        ret.unsafeAppend(" <> ALL(");
        ret.append(b);
        ret.unsafeAppend(")");
        return ret;
    }

    @Override
    public SQLFragment array_element_like(SQLFragment a, String... values)
    {
        SQLFragment sql = SQLFragment.unsafe("(");
        SQLFragment.SqlSeparator sep = SQLFragment.sep("", " AND ");
        for (String value : values)
        {
            sql.append(sep.next());
            sql.unsafeAppend("EXISTS (SELECT 1 FROM unnest(");
            sql.append(a);
            sql.unsafeAppend(") AS _elem WHERE _elem");
            appendCaseInsensitiveLikeClause(sql, value);
            sql.unsafeAppend(")");
        }
        sql.unsafeAppend(")");
        return sql;
    }
}
