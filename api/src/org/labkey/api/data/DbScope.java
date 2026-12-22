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

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletException;
import org.apache.commons.collections4.IteratorUtils;
import org.apache.commons.lang3.Strings;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.NullUnmarked;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.labkey.api.action.ApiUsageException;
import org.labkey.api.audit.TransactionAuditProvider;
import org.labkey.api.cache.Cache;
import org.labkey.api.data.ConnectionWrapper.Closer;
import org.labkey.api.data.dialect.SimpleSqlDialect;
import org.labkey.api.data.dialect.SqlDialect;
import org.labkey.api.data.dialect.SqlDialect.DataSourcePropertyReader;
import org.labkey.api.data.dialect.SqlDialectManager;
import org.labkey.api.module.Module;
import org.labkey.api.module.ModuleLoader;
import org.labkey.api.module.ModuleResourceCache;
import org.labkey.api.module.ModuleResourceCaches;
import org.labkey.api.module.ResourceRootProvider;
import org.labkey.api.query.QueryService;
import org.labkey.api.security.User;
import org.labkey.api.settings.AppProps;
import org.labkey.api.test.TestWhen;
import org.labkey.api.util.AbortedRequestException;
import org.labkey.api.util.ConfigurationException;
import org.labkey.api.util.DeadlockPreventingException;
import org.labkey.api.util.DebugInfoDumper;
import org.labkey.api.util.GUID;
import org.labkey.api.util.JunitUtil;
import org.labkey.api.util.LoggerWriter;
import org.labkey.api.util.MemTracker;
import org.labkey.api.util.ResultSetUtil;
import org.labkey.api.util.SimpleLoggerWriter;
import org.labkey.api.util.SkipMothershipLogging;
import org.labkey.api.util.StringUtilsLabKey;
import org.labkey.api.util.TestContext;
import org.labkey.api.util.UnexpectedException;
import org.labkey.api.util.logging.LogHelper;
import org.labkey.data.xml.TablesDocument;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.support.SQLErrorCodesFactory;

import javax.naming.Binding;
import javax.naming.Context;
import javax.naming.InitialContext;
import javax.naming.NamingEnumeration;
import javax.naming.NamingException;
import javax.sql.DataSource;
import java.io.IOException;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Driver;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Random;
import java.util.RandomAccess;
import java.util.Set;
import java.util.TreeMap;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Class that wraps a data source and is shared amongst that data source's DbSchemas. Allows "nested" transactions,
 * implemented via a reference-counting style approach. Each (potentially nested) set of code should call
 * {@code ensureTransaction()}. This will either start a new transaction or join an existing one. Once the outermost
 * caller calls commit(), the WHOLE transaction will be committed at once. The most common usage scenario looks
 * something like:
 * <pre>{@code
 * DbScope scope = dbSchemaInstance.getScope();
 * try (DbScope.Transaction transaction = scope.ensureTransaction())
 * {
 *     // Do the real work
 *     transaction.commit();
 * }
 *
 * }
 * </pre>
 * The DbScope.Transaction class implements AutoCloseable, so it will be cleaned up automatically via try-with-resources.
 * <p>
 * All return pathways inside the transaction must commit, or the transaction will be considered abandoned to be rolled
 * back. There should be no further database work prior to exiting the try block after the commit. Example:
 * <pre>{@code
 * DbScope scope = dbSchemaInstance.getScope();
 * try (DbScope.Transaction transaction = scope.ensureTransaction())
 * {
 *     // Do some work
 *     if (condition) {
 *         transaction.commit();
 *         return true;
 *     }
 *     // Do some other work
 *     boolean result = determineResult();
 *     transaction.commit();
 *     return result;
 * }
 *
 * }
 * </pre>
 */
@NullMarked
public class DbScope
{
    private static final Logger LOG = LogHelper.getLogger(DbScope.class, "Retrieving database connections and managing transactions");
    private static final ConnectionMap _initializedConnections = newConnectionMap();
    private static final Map<String, DbScopeLoader> _scopeLoaders = new LinkedHashMap<>();
    /**
     * Some background threads should share Connections with their parent thread. A key example is AsyncQueryRequest,
     * which should share the Connection with the HTTP request thread that spawned it. This is useful for ensuring
     * that it sees any open transactions, as well as avoiding depleting the connection pool.
     */
    private static final Map<Thread, Thread> _sharedConnections = new WeakHashMap<>();
    private static final Map<String, Throwable> _dataSourceFailures = new ConcurrentHashMap<>();
    // Cache for schema metadata XML files, shared across the whole server
    private static final ModuleResourceCache<Map<String, TablesDocument>> SCHEMA_XML_CACHE =
        ModuleResourceCaches.create("Parsed schema XML metadata", new SchemaXmlCacheHandler(), ResourceRootProvider.getStandard(QueryService.MODULE_SCHEMAS_PATH));

    private static volatile @Nullable DbScope _labkeyScope = null;

    /** Threads that we are attempting to cancel and shouldn't be allowed to get another DB connection */
    private static final Set<Thread> BANNED_THREADS = Collections.synchronizedSet(new HashSet<>());

    /** Once shutdown starts cancelling queries, the only thread still allowed a pooled connection */
    private static volatile @Nullable Thread _shutdownThread = null;

    private final DbScopeLoader _dbScopeLoader;
    private final @Nullable String _databaseName;    // Possibly null, e.g., for SAS data sources
    private final String _databaseProductName;
    private final String _databaseProductVersion;
    private final String _driverName;
    private final String _driverVersion;
    private final String _driverLocation;
    private final DbSchemaCache _schemaCache;
    private final SchemaTableInfoCache _provisionedTableCache;
    private final SchemaTableInfoCache _nonProvisionedTableCache;
    private final Map<Thread, List<TransactionImpl>> _transaction = new WeakHashMap<>();
    private final Map<Thread, ConnectionHolder> _threadConnections = new WeakHashMap<>();
    private final boolean _rds;
    private final String _escape; // LIKE escape character
    private @Nullable AutoCloseable _closeOnClose = null;


    /**
     * Only useful for integration testing purposes to simulate a problem setting autoCommit on a connection and ensuring we
     * unwind properly. Added since we entered an infinite loop trying to unwind a partially setup
     * transaction previously.
     */
    private final static ReentrantLock AUTO_COMMIT_FAILURE_SIMULATOR = new ReentrantLock();

    private SqlDialect _dialect;

    /**
     * @return the size of the database in bytes, or -1 if we don't know how to get it
     */
    public long getDatabaseSize()
    {
        SQLFragment sql = getSqlDialect().getDatabaseSizeSql(getDatabaseName());
        if (sql != null)
        {
            Long result = new SqlSelector(this, sql).getObject(Long.class);
            // Check for null as we might not have permission in the DB to find the size. See issue 47674
            if (result != null)
            {
                return result.longValue();
            }
        }
        return -1;
    }

    public interface TransactionKind
    {
        /**
         * A short description of what this transactions usage scenario is
         */
        @NotNull
        String getKind();

        /**
         * If true, any Locks acquired as part of initializing the DbScope.Transaction will not be released until the
         * outermost layer of the transaction has completed (either by committing or closing the connection).
         */
        default boolean isReleaseLocksOnFinalCommit()
        {
            return false;
        }
    }


    public static abstract class ServerLock implements Lock
    {
        @Override
        public void lockInterruptibly()
        {
            lock();
        }

        @Override
        public boolean tryLock()
        {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean tryLock(long time, @NotNull TimeUnit unit)
        {
            lock();
            return true;
            // We don't really support tryLock() but pass through to lock() to help with our deadlock prevention
        }

        @Override
        final public void unlock()
        {
            /* noop, release with commit/rollback */
        }

        @NotNull
        @Override
        public Condition newCondition()
        {
            throw new UnsupportedOperationException("ServerRowLock does not support newCondition()");
        }
    }


    public static class ServerNoopLock extends ServerLock
    {
        @Override
        public void lock()
        {
            /* do nothing */
        }
    }

    public static final TransactionKind NORMAL_TRANSACTION_KIND = () -> "NORMAL";

    private static IllegalStateException createIllegalStateException(String message, @Nullable DbScope scope, @Nullable ConnectionWrapper conn)
    {
        StringBuilder sb = new StringBuilder();
        if (null != conn)
        {
            sb.append("SPID=").append(conn.getSPID()).append(" ");
        }
        if (null != scope)
        {
            sb.append("DbScope=").append(scope.getDisplayName()).append(" ");
        }
        sb.append(message);
        Throwable t = conn != null ? conn.getSuspiciousCloseStackTrace() : null;
        throw new IllegalStateException(sb.toString(), t);
    }

    public static final TransactionKind FINAL_COMMIT_UNLOCK_TRANSACTION_KIND = new TransactionKind()
    {
        @Override
        @NotNull
        public String getKind()
        {
            return "NORMAL";
        }

        @Override
        public boolean isReleaseLocksOnFinalCommit()
        {
            return true;
        }
    };

    // Used only for testing and internal marker
    @SuppressWarnings("NullAway")
    protected DbScope()
    {
        _dbScopeLoader = null;
        _databaseName = null;
        _databaseProductName = null;
        _databaseProductVersion = null;
        _driverName = null;
        _driverVersion = null;
        _driverLocation = null;
        _schemaCache = null;
        _nonProvisionedTableCache = null;
        _provisionedTableCache = null;
        _rds = false;
        _escape = null;
    }

    // Used only for testing
    public DbScope(String dsName, LabKeyDataSource dataSource) throws ServletException, SQLException
    {
        this(new DbScopeLoader(dsName, dataSource));
    }

    /**
     * <p>Wraps a {@link DataSource}, validating the data source, adding LabKey-specific properties, and
     * setting an application name that LabKey sends on every connection. With the exception of
     * {@code ScopeQueryLoggingProfilerListener.TestCase}, there's a one-to-one correspondence between LabKeyDataSource
     * and valid data sources defined in application.properties. That's not the case with {@link DbScopeLoader} and {@link DbScope}</p>
     *
     * <p>This class handles the special LabKey-specific properties that administrators can add to application.properties and
     * associate with a data source. To add support for a new property, simply add a getter & setter to this class and
     * then do something with the typed value in DbScope.</p>
     *
     * <p>Example usage of these properties:</p>
     *
     * <p>{@code <Parameter name="mySpecialDataSource:LogQueries" value="true"/>}</p>
     */
    public static class LabKeyDataSource
    {
        public static final String LABKEY_DATA_SOURCE = "labkeyDataSource";
        private static final String DEFAULT_APPLICATION_NAME = "LabKey Server";

        private final String _dsName; // DataSource name from application.properties
        private final DataSource _ds;
        private final DataSourcePropertyReader _dsPropertyReader;
        private final @Nullable Properties _connectionProperties;
        private final String _driverClassName;
        private final SqlDialect _dialect;
        private final Class<Driver> _driverClass;
        private final String _url;

        private boolean _logQueries = false;
        private @Nullable String _displayName = null;
        private boolean _primary = false;

        @SuppressWarnings({"unused", "NullAway"}) // Used by BeanObjectFactory
        public LabKeyDataSource()
        {
            _ds = null;
            _dsName = null;
            _dsPropertyReader = null;
            _connectionProperties = null;
            _driverClassName = null;
            _dialect = null;
            _driverClass = null;
            _url = null;
        }

        public LabKeyDataSource(DataSource ds, String dsName) throws ServletException
        {
            _ds = ds;
            _dsName = dsName; // Used internally in error messages
            _dsPropertyReader = new DataSourcePropertyReader(_dsName, _ds);
            _connectionProperties = _dsPropertyReader.getConnectionProperties();
            _driverClassName = _dsPropertyReader.getDriverClassName();
            // Note: Dialect won't be versioned with the corresponding database
            _dialect = SqlDialectManager.getFromDriverClassname(_dsName, _driverClassName);
            MemTracker.get().remove(_dialect);
            _driverClass = initializeDriver();
            _url = _dsPropertyReader.getUrl();

            if (_dialect.isPostgreSQL())
            {
                // Starting with 17.x, PostgreSQL won't connect to a database name longer than 63 bytes, but it fails
                // with a misleading message, so we proactively look for this and throw. Issue #51676.
                String name = _dialect.getDatabaseName(_url);

                // This isn't ideal because the dialect isn't versioned to the database. But if we can't connect, we
                // don't know what database version is there.
                if (_dialect.isIdentifierTooLong(name))
                    throw new ConfigurationException("Database name \"" + name + "\" in DataSource \"" + dsName + "\" exceeds the maximum identifier length");
            }

            if (_connectionProperties != null)
                _dialect.addDefaultConnectionProperties(_connectionProperties);

            // Validate that the data source is using a supported connection pool
            validateConnectionPool();

            // Populate LabKey-specific data source properties like LogQueries and DisplayName
            populateLabKeySpecificProperties();
        }

        public boolean isLogQueries()
        {
            return _logQueries;
        }

        public void setLogQueries(boolean logQueries)
        {
            _logQueries = logQueries;
        }

        public @Nullable String getDisplayName()
        {
            return _displayName;
        }

        public void setDisplayName(String displayName)
        {
            _displayName = displayName;
        }

        DataSource getDataSource()
        {
            return _ds;
        }

        private String getDsName()
        {
            return _dsName;
        }

        DataSourcePropertyReader getDataSourcePropertyReader()
        {
            return _dsPropertyReader;
        }

        private @Nullable Properties getConnectionProperties()
        {
            return _connectionProperties;
        }

        private String getDriverClassName()
        {
            return _driverClassName;
        }

        private SqlDialect getDialect()
        {
            return _dialect;
        }

        private Class<Driver> getDriverClass()
        {
            return _driverClass;
        }

        private String getUrl()
        {
            return _url;
        }

        private void setPrimary()
        {
            _primary = true;
        }

        public boolean isPrimary()
        {
            return _primary;
        }

        // Set the default application name for all connections on this data source
        private String setDefaultApplicationName()
        {
            // Push application name into the connection properties
            setConnectionProperty(_dialect.getApplicationNameParameter(), DEFAULT_APPLICATION_NAME);

            return DEFAULT_APPLICATION_NAME;
        }

        public void setConnectionProperty(@Nullable String key, @Nullable Object value)
        {
            if (key == null || value == null)
                return;

            if (_connectionProperties != null)
                _connectionProperties.put(key, value);
        }

        // Reject data sources configured with the Tomcat JDBC connection pool, #42125
        private void validateConnectionPool() throws ServletException
        {
            String dataSourceClassName = _ds.getClass().getName();
            if (!dataSourceClassName.equals("org.apache.tomcat.dbcp.dbcp2.BasicDataSource"))
            {
                String message;
                if (dataSourceClassName.equals("org.apache.tomcat.jdbc.pool.DataSource"))
                {
                    message = "Tomcat JDBC connection pool is not supported;";
                }
                else
                {
                    message = "Unknown DataSource implementation, \"" + dataSourceClassName + "\";";
                }

                throw new ServletException(message + " LabKey only supports the Commons DBCP connection pool. Please remove the \"factory\" attribute from the \"" + getDsName() + "\" DataSource definition.");
            }
        }

        private void populateLabKeySpecificProperties()
        {
            Map<String, String> dsProperties = new HashMap<>();
            ServletContext ctx = Objects.requireNonNull(ModuleLoader.getServletContext());
            IteratorUtils.asIterator(ctx.getInitParameterNames()).forEachRemaining(name -> {
                if (name.startsWith("jdbc/" + getDsName() + ":"))
                    dsProperties.put(name.substring(name.indexOf(':') + 1), ctx.getInitParameter(name));
            });
            if (!dsProperties.isEmpty())
                BeanObjectFactory.Registry.getFactory(LabKeyDataSource.class).fromMap(this, dsProperties);
        }

        private Class<Driver> initializeDriver()
        {
            try
            {
                @SuppressWarnings("unchecked")
                Class<Driver> driverClass = (Class<Driver>) Class.forName(_driverClassName);
                _dialect.prepareDriver(driverClass);

                return driverClass;
            }
            catch (ClassNotFoundException e)
            {
                throw new RuntimeException(e);
            }
        }

        // Now that all the DataSources are collected, determine which one is primary
        private static LabKeyDataSource setPrimaryDataSource(Map<String, LabKeyDataSource> dataSourceMap)
        {
            LabKeyDataSource primaryDS = dataSourceMap.get(LABKEY_DATA_SOURCE);

            if (null == primaryDS)
                throw new ConfigurationException("You must have a DataSource named \"" + LABKEY_DATA_SOURCE + "\" defined in " + AppProps.getInstance().getWebappConfigurationFilename() + ".");

            primaryDS.setPrimary();

            if (primaryDS.isLogQueries())
            {
                LOG.warn("Ignoring unsupported parameter in {} to log queries for LabKey DataSource \"{}\"", AppProps.getInstance().getWebappConfigurationFilename(), primaryDS.getDsName());
                primaryDS.setLogQueries(false);
            }

            return primaryDS;
        }
    }

    // Standard DbScope constructor. Attempt a (non-pooled) connection to the datasource to gather metadata properties.
    // We don't use DbSchema or normal pooled connections here because failed connections seem to get added into the pool.
    DbScope(DbScopeLoader loader) throws ServletException, SQLException
    {
        _dbScopeLoader = loader;
        LabKeyDataSource dataSource = loader.getLabKeyDataSource();

        try (Connection conn = getRawConnection(dataSource))
        {
            DatabaseMetaData dbmd = conn.getMetaData();
            _databaseProductVersion = dbmd.getDatabaseProductVersion();
            _databaseProductName = dbmd.getDatabaseProductName();
            _driverName = dbmd.getDriverName();
            _driverVersion = dbmd.getDriverVersion();
            String additionalLogging = null;

            try
            {
                _dialect = SqlDialectManager.getFromMetaData(dbmd, true, dataSource.isPrimary());
                MemTracker.getInstance().remove(_dialect);

                if (_dialect != null)
                {
                    additionalLogging = _dialect.prepare(this);
                }
            }
            finally
            {
                Integer maxTotal = getDataSourceProperties().getMaxTotal();
                _databaseName = (null != _dialect ? _dialect.getDatabaseName(getDataSourceProperties()) : null);

                // Always log the attempt, even if DatabaseNotSupportedException, etc. occurs, to help with diagnosis
                LOG.info(
                        "Initializing DbScope with the following configuration:" +
                                "\n    DataSource Name:          " + getDbScopeLoader().getDsName() +
                                "\n    Server URL:               " + dbmd.getURL() +
                                "\n    Database Name:            " + _databaseName +
                                "\n    Database Product Name:    " + _databaseProductName +
                                "\n    Database Product Version: " + (null != _dialect ? _dialect.getProductVersion(_databaseProductVersion) : _databaseProductVersion) +
                                "\n    JDBC Driver Name:         " + _driverName +
                                "\n    JDBC Driver Version:      " + _driverVersion +
                                (null != _dialect ? "\n    SQL Dialect:              " + _dialect.getClass().getSimpleName() : "") +
                                (null != maxTotal ? "\n    Connection Pool Size:     " + maxTotal : "") +
                                (null != additionalLogging ? additionalLogging : "")
                );
            }

            _driverLocation = determineDriverLocation(dataSource.getDriverClass());
            _schemaCache = new DbSchemaCache(this);
            _nonProvisionedTableCache = new SchemaTableInfoCache(this, false);
            _provisionedTableCache = new SchemaTableInfoCache(this, true);
            _rds = _dialect.isRds(this);
            _escape = dbmd.getSearchStringEscape();

            // Issue 50488: Pre-register this data source's SQL error codes in Spring to prevent deadlocks
            SQLErrorCodesFactory.getInstance().registerDatabase(dataSource.getDataSource(), _databaseProductName);
        }
    }

    private String determineDriverLocation(Class<Driver> driverClass)
    {
        try
        {
            return driverClass.getProtectionDomain().getCodeSource().getLocation().toString();
        }
        catch (Exception ignored)
        {
            return "UNKNOWN";
        }
    }

    public String toString()
    {
        return getDataSourceName();
    }

    private DbScopeLoader getDbScopeLoader()
    {
        return _dbScopeLoader;
    }

    public String getDataSourceName()
    {
        return getDbScopeLoader().getDsName();
    }

    public String getDisplayName()
    {
        return getDbScopeLoader().getDisplayName();
    }

    @JsonIgnore
    public DataSource getDataSource()
    {
        return getDbScopeLoader().getDataSource();
    }

    public @Nullable String getDatabaseName()
    {
        return _databaseName;
    }

    public String getDatabaseUrl()
    {
        try
        {
            return getDataSourceProperties().getUrl();
        }
        catch (ServletException e)
        {
            throw new RuntimeException("Unable to retrieve URL property", e);
        }
    }

    public String getDatabaseProductName()
    {
        return _databaseProductName;
    }

    public @Nullable String getDatabaseProductVersion()
    {
        // Dialect may be able to provide more useful version information
        return _dialect.getProductVersion(_databaseProductVersion);
    }

    public String getDriverName()
    {
        return _driverName;
    }

    public String getDriverVersion()
    {
        return _driverVersion;
    }

    public String getDriverLocation()
    {
        return _driverLocation;
    }

    public LabKeyDataSource getLabKeyDataSource()
    {
        return getDbScopeLoader().getLabKeyDataSource();
    }

    @JsonIgnore // this contains password, don't show
    public DataSourcePropertyReader getDataSourceProperties()
    {
        return getDbScopeLoader().getDsProps();
    }

    /**
     * Ensures that there is an active database transaction. If one is already in progress for this DbScope, it is
     * joined (and a counter is incremented) such that the outermost commit() attempt actually performs the commit.
     * <p>
     * The preferred usage pattern is:
     * <pre>
     *     try (DbScope.Transaction transaction = scope.ensureTransaction()) {
     *         // Do some database work
     *         transaction.commit();
     *     } // Transaction.close() automatically invoked by auto-closeable.
     * </pre>
     * <p>
     * Note that if there are multiple exit points from inside the try-block (such as return statements),
     * they should all call commit() first if the transaction should be persisted.
     *
     * @param locks locks which should be acquired AFTER a connection has been retrieved from the connection pool,
     *              which prevents Java/connection pool deadlocks by always taking the locks in the same order.
     *              Locks will be released when close() is called on the Transaction.
     */
    public Transaction ensureTransaction(Lock... locks)
    {
        return ensureTransaction(NORMAL_TRANSACTION_KIND, locks);
    }

    /**
     * Ensures that there is an active database transaction. If one is already in progress for this DbScope, it is
     * joined (and a counter is incremented) such that the outermost commit() attempt actually performs the commit.
     * The preferred usage pattern is:
     * <pre>
     *     try (DbScope.Transaction transaction = scope.ensureTransaction()) {
     *         // Do some database work
     *         transaction.commit();
     *     } // Transaction.close() automatically invoked by auto-closeable.
     * </pre>
     * <p>
     * Note that if there are multiple exit points from inside the try-block (such as return statements), they should
     * all call commit() first if the transaction should be persisted.
     *
     * @param transactionKind indication of the purpose of this usage. If it doesn't match an existing transaction's
     *                        kind, a new Connection is handed out and used until it is committed/rolled back.
     * @param locks           locks which should be acquired AFTER a connection has been retrieved from the connection pool,
     *                        which prevents Java/connection pool deadlocks by always taking the locks in the same order.
     *                        Locks will be released when close() is called on the Transaction.
     */
    public Transaction ensureTransaction(TransactionKind transactionKind, Lock... locks)
    {
        // Note: it's theoretically possible to get 3 or more transactions on the transaction stack, if we call this
        //       with isPipelineStatus (false, true, false) or (true, false, true). This should not be done because
        //       it could cause a deadlock. We could change getCurrentTransactionImpl to take the flag and look past
        //       the top of the stack, but that would require a *lot* of places knowing which they are looking for,
        //       which is not feasible.
        if (isTransactionActive())
        {
            TransactionImpl transaction = getCurrentTransactionImpl();
            assert null != transaction;
            if (transactionKind.getKind().equals(transaction.getTransactionKind().getKind()))
            {
                transaction.increment(transactionKind.isReleaseLocksOnFinalCommit(), Arrays.asList(locks));
                return transaction;
            }
        }
        return beginTransaction(transactionKind, locks);
    }

    /**
     * Starts a new transaction using a new Connection. Most callers should use ensureTransaction() to join an existing
     * transaction in the same database.
     * <p>
     * The preferred usage pattern is:
     * <pre>
     *     try (DbScope.Transaction transaction = scope.beginTransaction()) {
     *         // Do some database work
     *         transaction.commit();
     *     } // Transaction.close() automatically invoked by auto-closeable.
     * </pre>
     * <p>
     * Note that if there are multiple exit points from inside the try-block (such as return statements),
     * they should all call commit() first if the transaction should be persisted.
     *
     * @param locks locks which should be acquired AFTER a connection has been retrieved from the connection pool,
     *              which prevents Java/connection pool deadlocks by always taking the locks in the same order.
     *              Locks will be released when close() is called on the Transaction (or closeConnection() on the scope).
     */
    public Transaction beginTransaction(Lock... locks)
    {
        return beginTransaction(NORMAL_TRANSACTION_KIND, locks);
    }

    /**
     * Starts a new transaction using a new Connection. Most callers should use ensureTransaction() to join an existing
     * transaction in the same database.
     * <p>
     * The preferred usage pattern is:
     * <pre>
     *     try (DbScope.Transaction transaction = scope.beginTransaction()) {
     *         // Do some database work
     *         transaction.commit();
     *     } // Transaction.close() automatically invoked by auto-closeable.
     * </pre>
     * <p>
     * Note that if there are multiple exit points from inside the try-block (such as return statements),
     * they should all call commit() first if the transaction should be persisted.
     *
     * @param transactionKind indication of the purpose of this usage. If it doesn't match an existing transaction's kind,
     *                        a new Connection is handed out and used until it is committed/rolled back.
     * @param locks           locks which should be acquired AFTER a connection has been retrieved from the connection pool,
     *                        which prevents Java/connection pool deadlocks by always taking the locks in the same order.
     *                        Locks will be released when close() is called on the Transaction (or closeConnection() on the scope).
     */
    public Transaction beginTransaction(TransactionKind transactionKind, Lock... locks)
    {
        ConnectionWrapper conn = null;
        TransactionImpl result = null;

        boolean connectionSetupSuccessful = false;

        // try/finally ensures that closeConnection() works even if setAutoCommit() throws 
        try
        {
            conn = getPooledConnection(ConnectionType.Transaction, null);

            if (locks.length > 0 && locks[0] == AUTO_COMMIT_FAILURE_SIMULATOR)
            {
                throw new SQLException("For testing purposes - simulated autocommit setting failure");
            }

            LOG.debug("setAutoCommit(false)");
            conn.setAutoCommit(false);
            connectionSetupSuccessful = true;
        }
        catch (SQLException e)
        {
            throw new RuntimeSQLException(e);
        }
        finally
        {
            if (null != conn)
            {
                if (connectionSetupSuccessful)
                {
                    // Acquire the requested locks BEFORE entering the synchronized block for mapping the transaction
                    // to the current thread
                    List<Lock> serverLocks = Arrays.stream(locks)
                            .filter((l) -> l instanceof ServerLock)
                            .toList();
                    List<Lock> memoryLocks;
                    if (serverLocks.isEmpty())
                        memoryLocks = Arrays.asList(locks);
                    else
                        memoryLocks = Arrays.stream(locks)
                                .filter((l) -> !(l instanceof ServerLock))
                                .collect(Collectors.toList());

                    boolean createdTransactionObject = false;
                    try
                    {
                        result = new TransactionImpl(conn, transactionKind, memoryLocks);
                        createdTransactionObject = true;

                        int stackDepth;
                        synchronized (_transaction)
                        {
                            List<TransactionImpl> transactions = _transaction.computeIfAbsent(getEffectiveThread(), _ -> new ArrayList<>());
                            transactions.add(result);
                            stackDepth = transactions.size();
                        }
                        boolean serverLockSuccess = false;
                        try
                        {
                            serverLocks.forEach(Lock::lock);
                            serverLockSuccess = true;

                            pushThreadDumpContext("database: " + this._databaseName + " transaction started");
                        }
                        finally
                        {
                            if (!serverLockSuccess)
                            {
                                // We're throwing an exception so the caller will never get the transaction object to
                                // be able to close it, so do it now
                                result.close();
                            }
                        }
                        if (stackDepth > 2)
                            LOG.info("Transaction stack for thread '{}' is {}", getEffectiveThread().getName(), stackDepth);
                    }
                    finally
                    {
                        if (!createdTransactionObject)
                        {
                            // We failed to create the Transaction object (perhaps because of problems acquiring
                            // the locks) - close the otherwise orphaned connection to avoid a leak
                            try
                            {
                                conn.close();
                            }
                            catch (SQLException ignored)
                            {
                            }
                        }
                    }
                }
                else
                {
                    // Problem trying to set autocommit which resulted in a SQLException.
                    // Close the connection and bail out
                    try
                    {
                        conn.close();
                    }
                    catch (SQLException ignored)
                    {
                    }
                }
            }
        }

        return result;
    }


    // NOTE: beginTransaction() and close() are not necessarily in the same function (e.g. in a try-with-resources block), but they usually are
    // seems more useful than not to call pushThreadDumpContext from here, rather than in every usage of ensureTransaction().
    private void pushThreadDumpContext(String mesg)
    {
        _closeOnClose = DebugInfoDumper.pushThreadDumpContext(mesg);
    }


    static final ThreadLocal<Boolean> _inScopeExecuteWithRetry = ThreadLocal.withInitial(() -> false);


    public interface RetryFn<ReturnType>
    {
        ReturnType exec(@Nullable Transaction tx) throws PessimisticLockingFailureException, RuntimeSQLException;
    }

    /**
     * Carries a checked exception out of code that can't throw it, such as executeWithRetry, a lambda, or a Stream
     */
    public static class RetryPassthroughException extends RuntimeException
    {
        public RetryPassthroughException(@NotNull Exception x)
        {
            super(x);
        }

        public <T extends Throwable> void rethrow(Class<T> clazz) throws T
        {
            if (clazz.isAssignableFrom(getCause().getClass()))
                throw (T) getCause();
        }

        /* this "returns" RuntimeException so the caller can do the following to avoid compiler warnings:
         *     throw retryException.throwRuntimeException()
         */
        public RuntimeException throwRuntimeException() throws RuntimeException
        {
            throw UnexpectedException.wrap(getCause());
        }
    }

    /**
     * If there's a deadlock exception, retry two more times after a delay. Won't retry if we're already in a transaction
     * fn() should throw DeadlockLoserDataAccessException or RuntimeSQLException to get the retry behavior
     */
    public <ReturnType> ReturnType executeWithRetry(RetryFn<ReturnType> fn, Lock... extraLocks)
    {
        return _executeWithRetry(true, fn, extraLocks);
    }


    public <ReturnType> ReturnType executeWithRetryReadOnly(RetryFn<ReturnType> fn)
    {
        return _executeWithRetry(false, fn);
    }


    private <ReturnType> ReturnType _executeWithRetry(boolean useTx, RetryFn<ReturnType> fn, Lock... extraLocks)
    {
        final boolean isNested = _inScopeExecuteWithRetry.get();

        try
        {
            _inScopeExecuteWithRetry.set(true);

            // don't retry if we're already in a transaction, it won't help
            // also don't retry if we are in a nested _executeWithRetry()
            ReturnType ret = null;
            int tries = isTransactionActive() || isNested ? 1 : 3;
            long delay = 100;
            RuntimeException lastException = null;
            for (var tri = 0; tri < tries; tri++)
            {
                if (tri > 0)
                {
                    try
                    {
                        Thread.sleep(tri * delay);
                    }
                    catch (InterruptedException ignored)
                    {
                    }
                    LOG.info("Retrying operation after deadlock", new Throwable());
                }

                lastException = null;
                try
                {
                    if (useTx)
                    {
                        try (Transaction transaction = ensureTransaction(extraLocks))
                        {
                            ret = fn.exec(transaction);
                            transaction.commit();
                            break;
                        }
                    }
                    else
                    {
                        ret = fn.exec(null);
                        break;
                    }
                }
                catch (PessimisticLockingFailureException e)
                {
                    lastException = e;
                }
                catch (RuntimeSQLException e)
                {
                    lastException = e;
                    if (!SqlDialect.isTransactionException(e))
                        break;
                }
            }

            if (null != lastException)
                throw lastException;

            return ret;
        }
        finally
        {
            _inScopeExecuteWithRetry.set(isNested);
        }
    }

    /**
     * @return the thread that owns the connections for the given thread. Background threads may piggyback on an
     * HTTP request thread, for example. If no sharing has been established, use the current thread
     */
    public static Thread getEffectiveThread()
    {
        return getEffectiveThread(Thread.currentThread());
    }

    public static Thread getEffectiveThread(Thread thread)
    {
        synchronized (_sharedConnections)
        {
            Thread result = _sharedConnections.get(thread);
            return Objects.requireNonNullElse(result, thread);
        }
    }


    public boolean isTransactionActive()
    {
        Transaction tx = getCurrentTransaction();
        return null != tx;
    }


    @JsonIgnore
    public @Nullable Transaction getCurrentTransaction()
    {
        return getCurrentTransactionImpl();
    }

    /* package */
    @Nullable TransactionImpl getCurrentTransactionImpl()
    {
        Thread thread = getEffectiveThread();
        synchronized (_transaction)
        {
            List<TransactionImpl> transactions = _transaction.get(thread);
            return transactions == null ? null : transactions.getLast();
        }
    }

    @JsonIgnore
    public Connection getConnection() throws SQLException
    {
        return getConnection(null);
    }

    public Connection getConnection(@Nullable Logger log) throws SQLException
    {
        Transaction t = getCurrentTransaction();
        final Connection conn;

        if (null == t)
            conn = getCurrentConnection(log);
        else
            conn = t.getConnection();

        return conn;
    }

    public enum ConnectionType
    {
        Pooled()
                {
                    @Override
                    void close(DbScope scope, Connection conn, Closer closer) throws SQLException
                    {
                        closer.close();
                    }
                },
        Thread()
                {
                    @Override
                    void close(DbScope scope, Connection conn, Closer closer) throws SQLException
                    {
                        // Looking the holder up by effective thread is wrong once an AsyncQueryRequest worker outlives its share
                        ConnectionHolder holder = conn instanceof ConnectionWrapper w && w.getThreadConnectionHolder() != null ? w.getThreadConnectionHolder() : scope.getConnectionHolder();
                        if (holder.release(conn))
                        {
                            closer.close();
                        }
                    }
                },
        Transaction()
                {
                    @Override
                    void close(DbScope scope, Connection conn, Closer closer) throws SQLException
                    {
                        closer.close();
                    }
                };

        abstract void close(DbScope scope, Connection conn, Closer closer) throws SQLException;
    }

    class ConnectionHolder
    {
        private int _refCount = 0;
        private Connection _conn;

        public ConnectionHolder()
        {
        }

        public synchronized Connection get(@Nullable Logger log) throws SQLException
        {
            if (0 == _refCount)
            {
                ConnectionWrapper conn = getPooledConnection(ConnectionType.Thread, log);
                conn.setThreadConnectionHolder(this);
                _conn = conn;
            }

            _refCount++;

            log(() -> 1 == _refCount ? "New connection [1]: " + _conn.toString() : "Existing connection [" + _refCount + "]: " + _conn.toString());
            log(() -> _refCount > 2 ? "ConnectionHolder RefCount: " + _refCount : null);

            return _conn;
        }

        public synchronized boolean release(Connection conn)
        {
            log(() -> 1 == _refCount ? "Releasing connection [1]: " + conn.toString() : "Attempting to decrease count of connection [" + _refCount + "]: " + conn.toString());

            if (_conn == null)
                throw new ConnectionAlreadyReleasedException("Connection has already been nulled out, but was passed: " + conn);

            if (_conn != conn)
                throw new DifferentConnectionException("Incorrect Connection: " + conn + " vs. " + _conn);

            if (_refCount <= 0)
                throw new IllegalStateException("Reference count is too low (" + _refCount + ") for " + _conn);

            _refCount--;

            if (0 == _refCount)
            {
                _conn = null;
            }

            return 0 == _refCount;
        }

        public synchronized int getRefCount()
        {
            return _refCount;
        }
    }

    /**
     * Special case for when the connection that we expected to close has already been closed.
     * Makes it easier to ignore this error for scenarios that are prone to race conditions, like killing pipeline jobs.
     */
    public static class ConnectionAlreadyReleasedException extends IllegalStateException implements SkipMothershipLogging
    {
        public ConnectionAlreadyReleasedException(String s)
        {
            super(s);
        }
    }

    /** Special case for when the connection that we expected to close has already been closed and another connection is in use instead */
    public static class DifferentConnectionException extends IllegalStateException implements SkipMothershipLogging
    {
        public DifferentConnectionException(String s)
        {
            super(s);
        }
    }

    private void log(Supplier<String> supplier)
    {
        if (LOG.isDebugEnabled())
        {
            String message = supplier.get();

            if (null != message)
                LOG.debug(message);
        }
    }

    @NotNull
    private ConnectionHolder getConnectionHolder()
    {
        Thread thread = getEffectiveThread();

        // Synchronize just long enough to get a ConnectionHolder into the map
        synchronized (_threadConnections)
        {
            return _threadConnections.computeIfAbsent(thread, _ -> new ConnectionHolder());
        }
    }

    // Get the connection associated with this thread
    private Connection getCurrentConnection(@Nullable Logger log) throws SQLException
    {
        return getConnectionHolder().get(log);
    }

    /**
     * @return true if this thread already holds the shared, ref-counted thread connection — i.e., some code up the stack
     * called {@link #getConnection()} and hasn't released it. Reports the existing {@link ConnectionHolder} ref count
     * that governs {@link ConnectionType#Thread} sharing.
     * <p>
     * A caller that borrows the thread connection and temporarily changes its state (e.g. disabling JDBC caching for a
     * streaming read) must do so only when this returns false, so it is the outermost borrower and can restore the
     * original state via runOnClose, which {@link ConnectionType#Thread} fires when the last holder releases it.
     */
    public boolean isThreadConnectionActive()
    {
        return getConnectionHolder().getRefCount() > 0;
    }

    /**
     * Runs the task with this thread's connection pinned, so its statements share one borrow instead of taking one apiece.
     * The task must not begin a transaction or stream a large result: either would hold a second connection or defeat
     * the outermost borrower's JDBC caching setup.
     */
    public void runHoldingThreadConnection(Runnable task)
    {
        Connection held = holdThreadConnection();
        try
        {
            task.run();
        }
        finally
        {
            releaseHeldConnection(held);
        }
    }

    /** Null when nothing was pinned */
    private @Nullable Connection holdThreadConnection()
    {
        // A banned thread's next borrow throws, which would skip the caller's work entirely
        if (isTransactionActive() || BANNED_THREADS.contains(getEffectiveThread()))
            return null;

        try
        {
            return getConnection();
        }
        catch (SQLException | RuntimeException e)
        {
            LOG.debug("Proceeding without a held thread connection", e);
            return null;
        }
    }

    /** Logs rather than throws, since callers often run after their transaction has committed */
    private void releaseHeldConnection(@Nullable Connection conn)
    {
        if (null == conn)
            return;

        try
        {
            conn.close();
        }
        catch (SQLException | RuntimeException e)
        {
            LOG.warn("Failed to release a held thread connection", e);
        }
    }

    /**
     * Get a fresh connection directly from the pool... not part of the current transaction, not shared with the thread, etc.
     */
    @JsonIgnore
    public Connection getPooledConnection() throws SQLException
    {
        return getPooledConnection(ConnectionType.Pooled, null);
    }

    /**
     * Create a new connection that completely bypasses the connection pool.
     */
    @JsonIgnore
    public Connection getUnpooledConnection() throws SQLException
    {
        return getUnpooledConnection(null);
    }

    /** @param overrides driver properties that replace the data source's for this connection */
    public Connection getUnpooledConnection(@Nullable Properties overrides) throws SQLException
    {
        try
        {
            LabKeyDataSource dataSource = getDbScopeLoader().getLabKeyDataSource();
            Connection raw = getRawConnection(dataSource.getUrl(), dataSource, overrides);
            return new SimpleConnectionWrapper(raw, this);
        }
        catch (ServletException e)
        {
            throw new RuntimeException(e);
        }
    }

    static Class<?> classDelegatingConnection = null;
    static Method methodGetInnermostDelegate = null;
    static boolean isDelegating = false;
    static boolean isDelegationInitialized;
    private static final Object delegationLock = new Object();

    private static void ensureDelegation(Connection conn)
    {
        synchronized (delegationLock)
        {
            if (isDelegationInitialized)
                return;

            try
            {
                classDelegatingConnection = conn.getClass();
                methodGetInnermostDelegate = classDelegatingConnection.getMethod("getInnermostDelegate");

                while (true)
                {
                    try
                    {
                        // Test the method to make sure we can access it
                        var _ = (Connection) methodGetInnermostDelegate.invoke(conn);
                        isDelegating = true;
                        return;
                    }
                    catch (Exception e)
                    {
                        // Probably an IllegalAccessViolation -- ignore
                    }

                    // Try the superclass
                    classDelegatingConnection = classDelegatingConnection.getSuperclass();
                    methodGetInnermostDelegate = classDelegatingConnection.getMethod("getInnermostDelegate");
                }
            }
            catch (Exception x)
            {
                LOG.info("Could not find class DelegatingConnection", x);
            }
            finally
            {
                isDelegationInitialized = true;
            }
        }
    }

    static Connection getDelegate(Connection conn)
    {
        Connection delegate = null;

        // This approach is required for Commons DBCP (default Tomcat connection pool)
        ensureDelegation(conn);

        if (isDelegating && classDelegatingConnection.isAssignableFrom(conn.getClass()))
        {
            try
            {
                delegate = (Connection) methodGetInnermostDelegate.invoke(conn);
            }
            catch (Exception x)
            {
                LOG.error("Unexpected error", x);
            }
        }
        if (null == delegate)
            delegate = conn;
        return delegate;
    }

    /**
     * Write to the standard log file information about all threads (active or dead) that appear to be holding onto
     * database connections, having started via beginning a transaction.
     */
    public void logCurrentConnectionState()
    {
        logCurrentConnectionState(LOG);
    }

    public void logCurrentConnectionState(LoggerWriter log)
    {
        synchronized (_transaction)
        {
            DataSourcePropertyReader props = getDbScopeLoader().getDsProps();

            log.info("Data source " + this +
                    ". Max connections: " + props.getMaxTotal() +
                    ", active: " + props.getNumActive() +
                    ", idle: " + props.getNumIdle() +
                    ", maxWaitMillis: " + props.getMaxWaitMillis());

            DataSourcePropertyReader.PoolStatistics pool = props.getPoolStatistics();

            if (null != pool)
                log.info("Connection pool for data source " + this +
                        ". Opened: " + pool.createdCount() +
                        ", closed: " + pool.destroyedCount() +
                        " (evictor: " + pool.destroyedByEvictorCount() +
                        ", failed validation: " + pool.destroyedByBorrowValidationCount() +
                        "), borrowed: " + pool.borrowedCount() +
                        ", waiting threads: " + pool.numWaiters() +
                        ", meanBorrowWaitMillis (last 100): " + pool.meanBorrowWaitMillis() +
                        ", maxBorrowWaitMillis: " + pool.maxBorrowWaitMillis());

            if (_transaction.isEmpty())
            {
                log.info("There are no threads holding transactions for the data source '" + this + "'");
            }
            else
            {
                log.info("There is/are " + _transaction.size() + " thread(s) holding a transaction for the data source '" + this + "':");
                for (Map.Entry<Thread, List<TransactionImpl>> entry : _transaction.entrySet())
                {
                    Thread thread = entry.getKey();
                    log.info("\t'" + thread.getName() + "', State = " + thread.getState());
                    if (thread.getState() == Thread.State.TERMINATED || thread.getState() == Thread.State.NEW)
                    {
                        for (TransactionImpl transaction : entry.getValue())
                        {
                            for (StackTraceElement stackTraceElement : transaction._creation.getStackTrace())
                            {
                                log.info("\t\t" + stackTraceElement.toString());
                            }
                            log.info("");
                        }
                    }
                    log.info("");
                }
            }
        }
    }

    public void logCurrentConnectionState(@NotNull Logger log)
    {
        logCurrentConnectionState(new SimpleLoggerWriter(log));
    }

    private static final int spidUnknown = -1;

    public ConnectionWrapper getPooledConnection(ConnectionType type, @Nullable Logger log) throws SQLException
    {
        Thread thread = getEffectiveThread();
        Thread shutdownThread = _shutdownThread;
        // GH Issue 1976: a query started now would outlive the server and block its next startup. A deferral, e.g. an audit insert, is short and may finish.
        if (shutdownThread != null && thread != shutdownThread && !TransactionFilter.isCancellationDeferred(thread))
        {
            throw new AbortedRequestException("Cannot get a DB connection while the server is shutting down");
        }

        // If the thread is banned, release the ban so that future DB cleanup (dropping temp tables, for example) can proceed.
        // A deferral, e.g. an audit insert, is exempt; the ban waits for the thread's next connection after it.
        if (BANNED_THREADS.contains(thread) && !TransactionFilter.isCancellationDeferred(thread) && BANNED_THREADS.remove(thread))
        {
            throw new AbortedRequestException("Cannot get another DB connection for this thread");
        }

        Connection conn;
        boolean trackUsage = ConnectionUsage.isEnabled();
        long acquireStart = trackUsage ? System.nanoTime() : 0;

        try
        {
            conn = getDataSource().getConnection();
        }
        catch (SQLException e)
        {
            throw new ConfigurationException("Can't create a database connection for data source " + getDbScopeLoader().getDsName(), e);
        }

        long poolDone = trackUsage ? System.nanoTime() : 0;

        try
        {
            if (!conn.getAutoCommit())
                throw new ConfigurationException("A database connection is in an unexpected state: auto-commit is false. This indicates a configuration problem with the datasource definition or the database connection pool.");

            //
            // Handle one time per-connection setup
            // relies on pool implementation reusing same connection/wrapper instances
            //

            Connection delegate = getDelegate(conn);
            Integer spid = _initializedConnections.get(delegate);

            if (null == spid)
            {
                if (null != _dialect)
                {
                    _dialect.prepareConnection(conn);
                    spid = _dialect.getSPID(delegate);
                }

                _initializedConnections.put(delegate, spid == null ? spidUnknown : spid);
            }

            long setupDone = trackUsage ? System.nanoTime() : 0;
            ConnectionWrapper wrapper = new ConnectionWrapper(conn, this, spid, type, log);
            if (trackUsage)
                wrapper.trackUsage(acquireStart, poolDone, setupDone);
            return wrapper;
        }
        catch (Throwable t)
        {
            // If the ConnectionWrapper didn't get created and returned, nothing else can close the connection
            closeQuietly(conn, t);
            throw t;
        }
    }

    /**
     * Identical to conn.close() and try-with-resources on Connection, except it logs SQLException instead of throwing
     **/
    public void releaseConnection(Connection conn)
    {
        try
        {
            conn.close();
        }
        catch (SQLException e)
        {
            LOG.warn("Error releasing connection", e);
        }
    }

    /**
     * Release a connection while an exception is already propagating. Pool implementations can throw unchecked from
     * close(), which would otherwise replace the failure we're unwinding from.
     **/
    public void closeQuietly(Connection conn, Throwable propagating)
    {
        try
        {
            releaseConnection(conn);
        }
        catch (Throwable t)
        {
            propagating.addSuppressed(t);
        }
    }

    @JsonIgnore
    public SqlDialect getSqlDialect()
    {
        return _dialect;
    }

    public ResultSet getSchemas(DatabaseMetaData dbmd) throws SQLException
    {
        return getSqlDialect().getSchemas(dbmd, getDatabaseName());
    }

    @NotNull
    // Load metadata from database and overlay schema.xml, if DbSchemaType requires it
    protected DbSchema loadSchema(String schemaName, DbSchemaType type) throws SQLException
    {
        LOG.debug("Loading DbSchema \"{}.{}\" ({})", getDisplayName(), schemaName, type.name());

        DbSchema schema = DbSchema.createFromMetaData(this, schemaName, type);
        // Consider:  Logging the cases where loadSchema is called in a transaction, because this causes a JDBC call that is vulnerable to deadlocking
        // if (schema.getScope().isTransactionActive())
        //        LOG.info("Loading IN TRAN");
        if (type.applyXmlMetaData())
            applyMetaDataXML(schema, schemaName);

        return schema;
    }

    private void applyMetaDataXML(DbSchema schema, String schemaName)
    {
        TablesDocument tablesDoc = getSchemaXml(schema);

        if (null == tablesDoc)
        {
            String displayName = DbSchema.getDisplayName(schema.getScope(), schemaName);
            LOG.info("no schema metadata xml file found for schema \"{}\"", displayName);

            DbSchemaType type = ModuleLoader.getInstance().getSchemaType(schema.getScope(), schemaName);

            if (null != type && !type.applyXmlMetaData())
                LOG.info("Shouldn't be loading metadata for {} schema \"{}\"", type.name(), displayName);
        }
        else
        {
            schema.setTablesDocument(tablesDoc);
        }
    }

    public static @Nullable TablesDocument getSchemaXml(DbSchema schema)
    {
        String filename = schema.getResourcePrefix() + ".xml";
        return SCHEMA_XML_CACHE.getResourceMap(schema.getModule()).get(filename);
    }

    // Return an unmodifiable, sorted list of schema names in this module
    public static @NotNull List<String> getSchemaNames(Module module)
    {
        // Don't use the cache until startup is complete. The cache registers file listeners with module references,
        // and that ends up "leaking" modules if we haven't yet pruned them based on supported database, etc.
        return getSchemaNames(module, ModuleLoader.getInstance().isStartupComplete());
    }

    private static List<String> getSchemaNames(Module module, boolean useCache)
    {
        return
        (
            useCache ?
                SCHEMA_XML_CACHE.getResourceMap(module).keySet().stream() :
                SchemaXmlCacheHandler.getSchemaFilenames(module)
        )
            .map(filename -> filename.substring(0, filename.length() - ".xml".length()))
            .toList();
    }

    // Verify that the two ways for determining schema names yield identical results
    @NullUnmarked
    public static class SchemaNameTestCase extends Assert
    {
        @Test
        public void testSchemaNames()
        {
            ModuleLoader.getInstance().getModules()
                .forEach(m -> assertEquals(getSchemaNames(m, true), getSchemaNames(m, false)));
        }
    }

    @JsonIgnore
    public @NotNull DbSchema getSchema(String schemaName, DbSchemaType type)
    {
        return _schemaCache.get(schemaName, type);
    }

    // Get the special "labkey" schema created in each module data source
    @JsonIgnore
    public @NotNull DbSchema getLabKeySchema()
    {
        return getSchema("labkey", DbSchemaType.Module);
    }

    // Each scope holds a map with a table cache for each DbSchemaType. This makes it easier to 1) configure that cache
    // on a per-scope and per-DbSchemaType basis and 2) invalidate schemas and their tables together
    public <OptionType extends SchemaTableOptions> SchemaTableInfo getTable(OptionType options)
    {
        return getTableInfoCache(options.getSchema().getType()).get(options);
    }

    /**
     * This is expensive... use only for local debugging and troubleshooting
     */
    public <OptionType extends SchemaTableOptions> boolean isCached(OptionType options)
    {
        return getTableInfoCache(options.getSchema().getType()).isCached(options);
    }

    private SchemaTableInfoCache getTableInfoCache(DbSchemaType type)
    {
        return type == DbSchemaType.Provisioned ? _provisionedTableCache : _nonProvisionedTableCache;
    }

    // Collection of schema names in this scope, in no particular order.
    public Collection<String> getSchemaNames()
    {
        return SchemaNameCache.get().getSchemaNameMap(this).values();
    }

    /**
     * Invalidates this schema and all its associated tables
     */
    public void invalidateSchema(DbSchema schema)
    {
        invalidateSchema(schema.getName(), schema.getType());
    }

    /**
     * Invalidates this schema and all its associated tables
     */
    public void invalidateSchema(String schemaName, DbSchemaType type)
    {
        _schemaCache.remove(schemaName, type);
        invalidateAllTables(schemaName, type);
    }

    // Invalidates all tables in the table cache. Careful: callers probably need to invalidate the schema as well (it holds a list of table names).
    private void invalidateAllTables(String schemaName, DbSchemaType type)
    {
        getTableInfoCache(type).removeAllTables(schemaName, type);
    }

    // DbSchema holds a list of table names, so we need to invalidate the DbSchema to update this list. Note that all
    // other TableInfos remain cached; this is simply invalidating the schema info and reloading the metadata XML. If
    // this is too heavyweight, we could instead cache and invalidate the list of table names separate from the
    // DbSchema.
    public void invalidateTable(String schemaName, String tableName, DbSchemaType type)
    {
        getTableInfoCache(type).remove(schemaName, tableName, type);
        _schemaCache.remove(schemaName, type);
    }


    /**
     * If a transaction is active, the task is run after it's committed. If not, it's run immediately and synchronously.
     * <p>
     * The tasks are put into a LinkedHashSet, so they'll run in order, but we will avoid running identical tasks
     * multiple times. Make sure you have implemented hashCode() and equals() on your task if you want to only run it
     * once per transaction.
     *
     * @return the task that was inserted or the existing class that will be run instead
     */
    @NotNull
    public <T extends Runnable> T addCommitTask(T task, CommitTaskOption firstOption, CommitTaskOption... additionalOptions)
    {
        Transaction t = getCurrentTransaction();

        if (null == t)
        {
            // No active transaction, so run the task immediately
            task.run();
            return task;
        }
        else
        {
            return t.addCommitTask(task, firstOption, additionalOptions);
        }
    }

    // Enumerate each jdbc DataSource and save them. Ensure primary database is correctly configured, created, and
    // accessible. Connections to other databases are attempted later, on demand.
    public static void initializeDataSources()
    {
        LOG.debug("Loading data source configurations from application.properties and ensuring that primary data source is accessible");

        Map<String, LabKeyDataSource> dataSources = new TreeMap<>(String::compareTo);

        String labkeyDsName;

        try
        {
            InitialContext ctx = new InitialContext();
            Context envCtx = (Context) ctx.lookup("java:comp/env");
            NamingEnumeration<Binding> iter = envCtx.listBindings("jdbc");

            while (iter.hasMore())
            {
                try
                {
                    Binding o = iter.next();
                    String dsName = o.getName();
                    LabKeyDataSource ds = new LabKeyDataSource((DataSource) o.getObject(), dsName);
                    dataSources.put(dsName, ds);
                }
                catch (NamingException e)
                {
                    LOG.error("DataSources are not properly configured in {}.", AppProps.getInstance().getWebappConfigurationFilename(), e);
                }
            }

            // Ensure that the labkeyDataSource is defined and supported; designate it as the primary data source.
            LabKeyDataSource primaryDS = LabKeyDataSource.setPrimaryDataSource(dataSources);
            labkeyDsName = primaryDS.getDsName();
            // Now that we've tagged the primary datasource we can prepare them all
            dataSources.values().forEach(ds -> ds.getDialect().prepare(ds));
            // Create the primary database if it doesn't already exist
            ensureDatabase(primaryDS);
        }
        catch (Exception e)
        {
            throw new ConfigurationException("DataSources are not properly configured in " + AppProps.getInstance().getWebappConfigurationFilename() + ".", e);
        }

        initializeScopes(labkeyDsName, dataSources);
    }

    private static void initializeScopes(String labkeyDsName, Map<String, LabKeyDataSource> dataSources)
    {
        synchronized (_scopeLoaders)
        {
            if (!_scopeLoaders.isEmpty())
                throw new IllegalStateException("DbScopes are already initialized");

            if (!dataSources.containsKey(labkeyDsName))
                throw new IllegalStateException(labkeyDsName + " DataSource not found");

            // Find all the external data sources required by module schemas; we attempt to create these databases
            Set<String> moduleDataSources = ModuleLoader.getInstance().getAllModuleDataSourceNames();

            // Make sorted collection of data sources names, but with labkey data source first
            Set<String> dsNames = new LinkedHashSet<>();
            dsNames.add(labkeyDsName);

            for (String dsName : dataSources.keySet())
                if (!dsName.equals(labkeyDsName))
                    dsNames.add(dsName);

            for (String dsName : dsNames)
            {
                LabKeyDataSource ds = Objects.requireNonNull(dataSources.get(dsName));

                // Attempt to create databases in data sources required by modules
                if (moduleDataSources.contains(dsName))
                {
                    try
                    {
                        ensureDatabase(ds);
                    }
                    catch (Throwable t)
                    {
                        // Database creation failed, but the data source may still be usable for external schemas
                        // (e.g., a MySQL data source), so continue on and attempt to initialize the scope
                        LOG.info("Failed to create database", t);
                        addDataSourceFailure(dsName, t);
                    }
                }

                addScope(dsName, ds);
            }

            _labkeyScope = getDbScope(labkeyDsName);

            if (null == _labkeyScope)
            {
                ConfigurationException ce = new ConfigurationException("Cannot connect to DataSource \"" + labkeyDsName + "\" defined in " + AppProps.getInstance().getWebappConfigurationFilename() + ". Server cannot start.");
                Throwable cause = DbScope.getDataSourceFailure(labkeyDsName);
                if (cause != null)
                    ce.initCause(cause);
                throw ce;
            }

            _labkeyScope.getSqlDialect().prepareNewLabKeyDatabase(_labkeyScope);
        }
    }

    public static void addScope(String dsName, LabKeyDataSource dataSource)
    {
        DbScopeLoader loader = new DbScopeLoader(dsName, dataSource);

        synchronized (_scopeLoaders)
        {
            _scopeLoaders.put(dsName, loader);
        }
    }

    @TestOnly
    public static void removeScope(String dsName)
    {
        synchronized (_scopeLoaders)
        {
            _scopeLoaders.remove(dsName);
        }

        _dataSourceFailures.remove(dsName);
    }

    public boolean isRds()
    {
        return _rds;
    }

    public String getDatabaseSearchStringEscape()
    {
        return _escape;
    }

    // Ensure we can connect to the specified datasource. If successful, and this is the primary datasource, attempt to
    // detect if there are existing LabKey connections to this database. If the connection fails with a "database doesn't
    // exist" exception then attempt to create the database. Throw if some other exception occurs (e.g., connection
    // fails repeatedly with something other than "database doesn't exist" or database can't be created).
    public static void ensureDatabase(LabKeyDataSource ds) throws ServletException
    {
        SqlDialect dialect = ds.getDialect(); // Not versioned with the database server version
        SQLException lastException = null;

        // Attempt a connection three times before giving up
        for (int i = 0; i < 3; i++)
        {
            // Create non-pooled connection... don't want to pool a failed connection
            try (Connection conn = getRawConnection(ds.getUrl(), ds))
            {
                LOG.debug("Successful connection to \"{}\" at {}", ds.getDsName(), ds.getUrl());

                if (ds.isPrimary())
                {
                    String applicationName = ensureApplicationName(conn, ds);
                    detectOtherLabKeyInstances(conn, ds, applicationName);
                }

                return;
            }
            catch (SQLException e)
            {
                if (dialect.isNoDatabaseException(e))
                {
                    createDataBase(dialect, ds);
                }
                else
                {
                    LOG.warn("Connection to \"{}\" at {} failed with the following error:", ds.getDsName(), ds.getUrl());
                    LOG.warn("Message: {} SQLState: {} ErrorCode: {}", e.getMessage(), e.getSQLState(), e.getErrorCode(), e);
                    lastException = e;

                    if (i < 2)
                    {
                        LOG.warn("Retrying connection to \"{}\" at {} in 10 seconds", ds.getDsName(), ds.getUrl());

                        try
                        {
                            Thread.sleep(10000);  // Wait 10 seconds before trying again
                        }
                        catch (InterruptedException ie)
                        {
                            LOG.warn("ensureDataBase", ie);
                        }
                    }
                }
            }
            catch (Exception e)
            {
                throw new ServletException("Connection to \"" + ds.getDsName() + "\" at " + ds.getUrl() + " failed", e);
            }
        }

        LOG.error("Attempted to connect three times... giving up.", lastException);
        throw new ConfigurationException("Can't connect to data source \"" + ds.getDsName() + "\".", "Make sure that your LabKey Server configuration file includes the correct user name, password, url, port, etc. for your database and that the database server is running.", lastException);
    }

    // Set to true to test detection of unexpected connections
    private static final boolean MOCK_EXISTING_CONNECTIONS = false;

    // Called on primary data source only
    private static void detectOtherLabKeyInstances(Connection conn, LabKeyDataSource ds, @Nullable String applicationName) throws ServletException
    {
        try
        {
            if (MOCK_EXISTING_CONNECTIONS)
            {
                // For testing purposes only - create a couple unexpected connections
                try (Connection ignored1 = getRawConnection(ds.getUrl(), ds); Connection ignored2 = getRawConnection(ds.getUrl(), ds))
                {
                    detectUnexpectedConnections(conn, ds, applicationName);
                }
            }
            else
            {
                detectUnexpectedConnections(conn, ds, applicationName);
            }
        }
        catch (SQLException e)
        {
            throw new RuntimeSQLException(e);
        }
    }

    private static void detectUnexpectedConnections(Connection conn, LabKeyDataSource ds, @Nullable String applicationName) throws ServletException
    {
        SqlDialect dialect = ds.getDialect();
        String databaseName = dialect.getDatabaseName(ds.getUrl());
        String applicationConnectionsSql = dialect.getApplicationConnectionsSql();
        assert applicationConnectionsSql != null : "Need to implement both getApplicationName() and getApplicationConnectionCountSql() (or neither of them)";

        int count;
        ConfigurationException exception = null;

        try (PreparedStatement stmt = conn.prepareStatement(applicationConnectionsSql))
        {
            stmt.setString(1, databaseName);
            stmt.setString(2, applicationName);

            try (CachedResultSet rs = CachedResultSetBuilder.create(stmt.executeQuery()).setMaxRows(1000).build())
            {
                count = rs.getSize();
                if (count != 0)
                {
                    String message = "There " + (1 == count ? "is " : "are ") + StringUtilsLabKey.pluralize(count, "other connection") +
                            " to database \"" + databaseName + "\" with the application name \"" + applicationName + "\"! " +
                            "This likely means another LabKey Server instance is already using this database.";
                    LOG.fatal("{} Information about existing connections:\n{}", message, ResultSetUtil.getData(rs));
                    boolean terminate = Boolean.valueOf(Objects.toString(System.getProperty("terminateOnExistingConnections"), "true"));
                    if (terminate)
                    {
                        exception = new ConfigurationException(message);
                    }
                }
                else
                {
                    LOG.info("No other connections to database \"{}\" with the application name \"{}\" were detected", databaseName, applicationName);
                }
            }
        }
        catch (Exception e)
        {
            LOG.warn("Attempt to detect other LabKey Server instances using this database failed", e);
        }

        if (exception != null)
        {
            throw exception;
        }
    }

    // It's too early to use SqlSelector since DbScopes haven't been set up yet, so use vanilla JDBC
    private static @Nullable String ensureApplicationName(Connection conn, LabKeyDataSource ds)
    {
        String applicationName = null;

        // For now, set application name only on primary data source
        if (ds.isPrimary())
        {
            SqlDialect dialect = ds.getDialect();

            try (PreparedStatement stmt = conn.prepareStatement(dialect.getApplicationNameSql()); ResultSet rs = stmt.executeQuery())
            {
                if (rs.next())
                {
                    applicationName = rs.getString(1);
                    assert applicationName != null;
                    String message = "Application name detected on first database connection: \"" + applicationName + "\"";

                    // If connection shows the default application name (i.e., application name is not set on the JDBC URL)
                    // then set our default application name on the data source so it's set on every connection.
                    if (applicationName.equals(dialect.getDefaultApplicationName()))
                    {
                        // Set LabKey's default application name ("LabKey Server") into the connection properties
                        applicationName = ds.setDefaultApplicationName();
                        LOG.info("{} (the default name); all subsequent connections will use \"{}\" instead.", message, applicationName);
                    }
                    else
                    {
                        LOG.info("{}; this will continue to be used on all subsequent connections.", message);
                    }
                }
                else
                {
                    throw new IllegalStateException("Application name query returned no rows!");
                }
            }
            catch (SQLException e)
            {
                LOG.warn("Attempt to determine application name failed: {}", e.getMessage());
                applicationName = ds.setDefaultApplicationName();
            }
        }

        return applicationName;
    }

    // Establish a direct data source connection that bypasses the connection pool
    private static Connection getRawConnection(LabKeyDataSource dataSource) throws ServletException, SQLException
    {
        return getRawConnection(dataSource.getUrl(), dataSource);
    }

    // Attempt to establish a direct connection to the specified URL using the data source's driver and credentials.
    // This bypasses the connection pool.
    private static Connection getRawConnection(String url, LabKeyDataSource dataSource) throws ServletException, SQLException
    {
        return getRawConnection(url, dataSource, null);
    }

    private static Connection getRawConnection(String url, LabKeyDataSource dataSource, @Nullable Properties overrides) throws ServletException, SQLException
    {
        DataSourcePropertyReader reader = dataSource.getDataSourcePropertyReader();
        Driver driver;
        Properties props;
        try
        {
            driver = dataSource.getDriverClass().getConstructor().newInstance();
            Properties dsProps = dataSource.getConnectionProperties();
            props = dsProps != null ? new Properties(dsProps) : new Properties();
            if (reader.getUsername() != null)
            {
                props.put("user", reader.getUsername());
            }
            if (reader.getPassword() != null)
            {
                props.put("password", reader.getPassword());
            }
            if (overrides != null)
            {
                props.putAll(overrides);
            }
        }
        catch (Exception e)
        {
            throw new ServletException("Unable to retrieve data source properties", e);
        }

        if (!driver.acceptsURL(url))
            throw new ServletException("The specified driver (\"" + dataSource.getDriverClassName() + "\") does not accept the specified URL (\"" + url + "\")");

        return driver.connect(url, props);
    }

    private static void createDataBase(SqlDialect dialect, LabKeyDataSource ds) throws ServletException
    {
        String url = ds.getUrl();
        String dbName = dialect.getDatabaseName(url);

        LOG.info("Attempting to create database \"{}\"", dbName);

        String defaultUrl = Strings.CS.replace(url, dbName, dialect.getDefaultDatabaseName());
        String createSql = "(undefined)";

        try (Connection conn = getRawConnection(defaultUrl, ds))
        {
            // Get version-specific dialect; don't log version warnings.
            dialect = SqlDialectManager.getFromMetaData(conn.getMetaData(), false, ds.isPrimary());
            createSql = dialect.getCreateDatabaseSql(dbName);

            try (PreparedStatement stmt = conn.prepareStatement(createSql))
            {
                stmt.execute();
                LOG.info("Database \"{}\" created", dbName);
            }
        }
        catch (SQLException e)
        {
            LOG.error("Create database failed, SQL: {}", createSql, e);
            dialect.handleCreateDatabaseException(e);
        }
    }

    // Store the initial failure message for each data source
    static void addDataSourceFailure(String dsName, Throwable t)
    {
        if (!_dataSourceFailures.containsKey(dsName))
            //noinspection ThrowableResultOfMethodCallIgnored
            _dataSourceFailures.put(dsName, t);
    }


    @JsonIgnore
    public static @Nullable Throwable getDataSourceFailure(String dsName)
    {
        return _dataSourceFailures.get(dsName);
    }


    public static DbScope getLabKeyScope()
    {
        return Objects.requireNonNull(_labkeyScope);
    }


    // Called from the dialect while the LabKey scope itself is being constructed, before _labkeyScope is set
    public boolean isLabKeyScope()
    {
        return this == _labkeyScope;
    }

    /**
     * Gets a DbScope based on the data source name from the Tomcat deployment descriptor
     */
    @Nullable
    public static DbScope getDbScope(String dsName)
    {
        DbScopeLoader loader;

        synchronized (_scopeLoaders)
        {
            loader = _scopeLoaders.get(dsName);
        }

        return null != loader ? loader.get() : null;
    }

    private static @NotNull Collection<DbScopeLoader> getLoaders()
    {
        synchronized (_scopeLoaders)
        {
            return new LinkedList<>(_scopeLoaders.values());
        }
    }

    public static @NotNull Set<String> getDataSourceNames()
    {
        return getLoaders().stream()
            .map(DbScopeLoader::getDsName)
            .collect(Collectors.toCollection(LinkedHashSet::new)); // Keep them in application.properties order for schema browser, etc.
    }

    /**
     * Ensures that initialization has been attempted on all DbScopes and returns those that were successfully initialized
     *
     * @return A collection of DbScopes
     */
    public static @NotNull Collection<DbScope> getDbScopes()
    {
        return getLoaders().stream()
                .map(DbScopeLoader::get)
                .filter(Objects::nonNull)
                .toList();
    }

    /**
     * Some DbScopes shouldn't be exercised by junit tests (e.g., an external data source connected to LabKey Server via
     * the PostgreSQL wire protocol)
     * Tests that use this should be annotated with '@TestWhen(TestWhen.When.DBSCOPE)' to ensure they run in suites that
     * configure external data sources on TeamCity.
     *
     * @return A collection of DbScopes that are suitable for testing
     */
    public static @NotNull Collection<DbScope> getDbScopesToTest()
    {
        return getDbScopes().stream()
                .filter(scope -> scope.getSqlDialect().shouldTest())
                .toList();
    }

    /**
     * Returns all DbScopes that have been successfully initialized, ignoring those that haven't been initialized yet
     *
     * @return A collection of initialized DbScopes
     */
    public static @NotNull Collection<DbScope> getInitializedDbScopes()
    {
        return getLoaders().stream()
                .map(DbScopeLoader::getIfPresent)
                .filter(Objects::nonNull)
                .toList();
    }

    /**
     * Returns the names of data sources whose connection attempt failed, which {@link #getDbScopes()} omits
     */
    public static @NotNull Set<String> getFailedDataSourceNames()
    {
        return getLoaders().stream()
            .filter(DbScopeLoader::isFailed)
            .map(DbScopeLoader::getDsName)
            .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * Clear out the DbScopeLoaders that previously failed to connect to their data source. Next call to getDbScopes()
     * will attempt to retry those failed connections.
     */
    public static void clearFailedDbScopes()
    {
        getLoaders().stream()
                .filter(DbScopeLoader::isFailed)
                .forEach(DbScopeLoader::clearDbScope);
    }



    /** The thread's next attempt to get a new connection throws an AbortedRequestException; cleared when it finishes with the thread */
    static void banNewConnections(Thread thread)
    {
        BANNED_THREADS.add(thread);
    }

    /** For the rest of the process, refuse a pooled connection to every thread except the caller, threads sharing its connections, and open cancellation deferrals */
    static void banNewConnectionsForShutdown()
    {
        _shutdownThread = Thread.currentThread();
    }

    /** Next connection request from the thread gets a new holder; wrappers already handed out still release through their own */
    static void detachConnectionHolders(Thread thread)
    {
        for (DbScope scope : getInitializedDbScopes())
        {
            synchronized (scope._threadConnections)
            {
                scope._threadConnections.remove(thread);
            }
        }
    }

    /**
     * Shuts down any connections associated with DbScopes that have been handed out to the current thread or its
     * associated/effective thread. Also releases locks acquired as part of opening the transaction.
     */
    public static void closeAllConnectionsForCurrentThread()
    {
        for (DbScope scope : getInitializedDbScopes())
        {
            TransactionImpl t = scope.getCurrentTransactionImpl();
            int count = 0;
            while (t != null)
            {
                if (count++ > 100)
                {
                    // Avoid getting into an infinite loop if someone's messed up the transaction stack
                    LOG.error("Aborting trying to close connections after processing {} transaction objects", count);
                    break;
                }
                try
                {
                    LOG.warn("Forcing close of still-pending transaction object started at {}. Current stack is ", t._creation, new Throwable());
                    t.close();
                }
                catch (ConnectionAlreadyReleasedException ignored)
                {
                    // The code in another thread has already released the connection
                }
                catch (Exception x)
                {
                    LOG.error("Failed to force the still-pending transaction object closed on DB scope {}", scope, x);
                }

                // We may have nested concurrent transactions for a given scope, so be sure we close them all
                TransactionImpl t2 = scope.getCurrentTransactionImpl();
                t = (t2 == null || t2 == t) ? null : t2;
            }
        }

        // Also close down connections that might not have been connected with a Transaction object
        ConnectionWrapper.closeConnections();
    }

    /**
     * Shut down connections and clear all environments
     */
    public static void finishedWithThread()
    {
        ConnectionWrapper.dumpLeaksForThread(Thread.currentThread());
        closeAllConnectionsForCurrentThread();
        if (QueryService.get() != null)  // Check enables calling during a unit test
        {
            QueryService.get().clearEnvironment();
        }
        BANNED_THREADS.remove(Thread.currentThread());
    }

    /**
     * Causes any connections associated with the current thread to be used by the passed-in thread. This allows
     * an async thread to participate in the same transaction as the original HTTP request processing thread, for
     * example
     * @param primaryThread the thread that should be treated as the owner for any connections used
     * @param piggybackingThread the thread that should use the database connections of the primary thread
     * @return an AutoCloseable that will stop sharing the database connection with the other thread
     */
    public static ConnectionSharingCloseable shareConnections(Thread primaryThread, final Thread piggybackingThread)
    {
        synchronized (_sharedConnections)
        {
            if (_sharedConnections.containsKey(piggybackingThread))
            {
                throw new IllegalStateException("Thread '" + piggybackingThread.getName() + "' is already sharing the connections of thread '" + _sharedConnections.get(piggybackingThread) + "'");
            }
            _sharedConnections.put(piggybackingThread, primaryThread);
        }

        return new ConnectionSharingCloseable(piggybackingThread);
    }

    interface ConnectionMap
    {
        @Nullable Integer get(Connection c);
        Integer put(Connection c, Integer spid);
    }


    static ConnectionMap newConnectionMap()
    {
        final _WeakestLinkMap<Connection, Integer> m = new _WeakestLinkMap<>();

        return new ConnectionMap() {
            @Override
            public synchronized @Nullable Integer get(Connection c)
            {
                return m.get(c);
            }

            @Override
            public synchronized Integer put(Connection c, Integer spid)
            {
                return m.put(c,spid);
            }
        };
    }


    /** weak identity hash map, could just subclass WeakHashMap but eq() is static (and not overridable) */
    private static class _WeakestLinkMap<K, V>
    {
        private final ReferenceQueue<K> _q = new ReferenceQueue<>();

        private int _max = 1000;

        LinkedHashMap<_IdentityWrapper, V> _map = new LinkedHashMap<>()
        {
            @Override
            protected boolean removeEldestEntry(Map.Entry<_IdentityWrapper, V> eldest)
            {
                _purge();
                return size() > _max;
            }
        };

        private class _IdentityWrapper extends WeakReference<K>
        {
            int _hash;

            _IdentityWrapper(K o)
            {
                super(o, _q);
                _hash = System.identityHashCode(get());
            }

            public int hashCode()
            {
                return _hash;
            }

            public boolean equals(Object obj)
            {
                return obj instanceof Reference<?> ref && get() == ref.get();
            }
        }

        _WeakestLinkMap()
        {
        }

        _WeakestLinkMap(int max)
        {
            _max = max;
        }

        public V put(K key, V value)
        {
            return _map.put(new _IdentityWrapper(key), value);
        }

        public @Nullable V get(K key)
        {
            return _map.get(new _IdentityWrapper(key));
        }

        private void _purge()
        {
            _IdentityWrapper w;
            while (null != (w = (_IdentityWrapper)_q.poll()))
            {
                _map.remove(w);
            }
        }
    }

    public static void test()
    {
        _WeakestLinkMap<String,Integer> m = new _WeakestLinkMap<>(10);
        //noinspection MismatchedQueryAndUpdateOfCollection
        Set<String> save = new HashSet<>();
        
        for (int i = 0 ; i < 100000; i++)
        {
            if (i % 1000 == 0) System.gc();
            String s = "" + i;
            if (i % 3 == 0)
                save.add(s);
            m.put(s,i);
        }
    }

    public enum CommitTaskOption
    {
        /** Run inside the same transaction, immediately before committing it */
        PRECOMMIT
        {
            @Override
            CommitTaskQueue getQueue(TransactionImpl transaction)
            {
                return transaction._preCommitQueue;
            }
        },
        /** Run after the main transaction has been committed, separate from the transaction itself */
        POSTCOMMIT
        {
            @Override
            CommitTaskQueue getQueue(TransactionImpl transaction)
            {
                return transaction._postCommitQueue;
            }
        },
        /** Run after every POSTCOMMIT task, so it sees the effects of post-commit signals such as materialized view refreshes */
        LATE_POSTCOMMIT
        {
            @Override
            CommitTaskQueue getQueue(TransactionImpl transaction)
            {
                return transaction._latePostCommitQueue;
            }
        },
        /** Run after the transaction has been completely rolled back and abandoned, but not if it was committed */
        POSTROLLBACK
        {
            @Override
            CommitTaskQueue getQueue(TransactionImpl transaction)
            {
                return transaction._postRollbackQueue;
            }
        },
        /** Run immediately. Useful for cache-clearing tasks, which often want to fire right away, as well as after the commit */
        IMMEDIATE
        {
            @Override
            CommitTaskQueue getQueue(TransactionImpl transaction)
            {
                throw new UnsupportedOperationException();
            }

            @Override
            public <T extends Runnable> T add(TransactionImpl transaction, T task)
            {
                task.run();
                return task;
            }
        };

        abstract CommitTaskQueue getQueue(TransactionImpl transaction);

        public void run(TransactionImpl transaction)
        {
            try
            {
                getQueue(transaction).run(this);
            }
            finally
            {
                transaction.closeCaches();
            }
        }

        public <T extends Runnable> T add(TransactionImpl transaction, T task)
        {
            return getQueue(transaction).add(task);
        }
    }

    /** The tasks queued for one {@link CommitTaskOption} of a transaction, and the monitor watching them for repeats */
    static class CommitTaskQueue
    {
        // Map so that we can coalesce identical tasks and avoid duplicating the effort, and efficiently find the
        // originally added task
        private final Map<Runnable, Runnable> _tasks = new LinkedHashMap<>();
        private final RepeatedCommitTaskMonitor _monitor = new RepeatedCommitTaskMonitor();

        <T extends Runnable> T add(T task)
        {
            @SuppressWarnings("unchecked")
            T existing = (T)_tasks.putIfAbsent(task, task);
            if (existing != null)
            {
                LOG.debug("Skipping duplicate runnable: {}", task.toString());
                return existing;
            }
            _monitor.added(task);
            return task;
        }

        void run(CommitTaskOption option)
        {
            // Copy to avoid ConcurrentModificationExceptions, retaining original order from LinkedHashMap
            List<Runnable> tasks = new ArrayList<>(_tasks.keySet());
            for (Runnable task : tasks)
            {
                _monitor.run(task);
            }
            _monitor.warnOfRepeats(option, tasks.size());
        }

        int size()
        {
            return _tasks.size();
        }

        RepeatedCommitTaskMonitor getMonitor()
        {
            return _monitor;
        }

        void clear()
        {
            _tasks.clear();
            _monitor.clear();
        }
    }

    public interface Transaction extends AutoCloseable
    {
        /**
         * @return the task that was inserted or the existing object (equal to the runnable passed in) that will be run instead
         */
        @NotNull
        <T extends Runnable> T addCommitTask(@NotNull T runnable, @NotNull CommitTaskOption firstOption, CommitTaskOption... additionalOptions);
        @NotNull
        Connection getConnection();
        @Override
        void close();
        void commit();

        /**
         * Commit the current transaction, running pre- and post-commit tasks, but don't close the connection or remove
         * transaction from thread pool. Effectively starts new transaction with same pre- and post-commit tasks.
         */
        void commitAndKeepConnection();

        boolean isAborted();

        String getId();

        @Nullable
        Long getAuditId();

        @Nullable
        TransactionAuditProvider.TransactionAuditEvent getAuditEvent();

        void setAuditEvent(TransactionAuditProvider.TransactionAuditEvent event);
    }

    /** A dummy object for swap-in usage when no transaction is actually desired */
    public static final Transaction NO_OP_TRANSACTION = new Transaction()
    {
        @Override
        @NotNull
        public <T extends Runnable> T addCommitTask(@NotNull T runnable, @NotNull CommitTaskOption firstOption, CommitTaskOption... additionalOptions)
        {
            runnable.run();
            return runnable;
        }

        @Override
        public String getId()
        {
            return "-";
        }

        @Override
        @NotNull
        public Connection getConnection()
        {
            throw new UnsupportedOperationException();
        }

        @Override
        public void close()
        {
        }

        @Override
        public void commit()
        {
        }

        @Override
        public void commitAndKeepConnection()
        {
        }

        @Override
        public boolean isAborted()
        {
            return false;
        }

        @Override @Nullable
        public Long getAuditId()
        {
            return null;
        }

        @Override @Nullable
        public TransactionAuditProvider.TransactionAuditEvent getAuditEvent()
        {
            return null;
        }

        @Override
        public void setAuditEvent(TransactionAuditProvider.TransactionAuditEvent event)
        {

        }
    };


    private void popCurrentTransaction()
    {
        Thread thread = getEffectiveThread();
        synchronized (_transaction)
        {
            List<TransactionImpl> transactions = Objects.requireNonNull(_transaction.get(thread));
            transactions.removeLast();
            if (transactions.isEmpty())
            {
                _transaction.remove(thread);
            }
        }
    }

    // Counterpart to popCurrentTransaction(), for callers that need to detach a transaction from its thread
    // temporarily. See TransactionImpl.commitAndKeepConnection().
    private void pushCurrentTransaction(TransactionImpl transaction)
    {
        synchronized (_transaction)
        {
            _transaction.computeIfAbsent(getEffectiveThread(), _ -> new ArrayList<>()).add(transaction);
        }
    }

    public static class ConnectionSharingCloseable implements AutoCloseable
    {
        private final Thread _asyncThread;

        public ConnectionSharingCloseable(Thread asyncThread)
        {
            _asyncThread = asyncThread;
        }

        @Override
        public void close()
        {
            synchronized (_sharedConnections)
            {
                _sharedConnections.remove(_asyncThread);
            }
        }
    }

    /**
     * Represents a single database transaction. Holds onto the Connection, the temporary caches to use during that
     * transaction, and the tasks to run immediately after commit to update the shared caches with removals.
     */
    protected class TransactionImpl implements Transaction
    {
        private final String id = GUID.makeGUID();
        @NotNull
        private final ConnectionWrapper _conn;
        private final Map<DatabaseCache<?, ?>, Cache<?, ?>> _caches = new HashMap<>(20);

        private final CommitTaskQueue _preCommitQueue = new CommitTaskQueue();
        private final CommitTaskQueue _postCommitQueue = new CommitTaskQueue();
        private final CommitTaskQueue _latePostCommitQueue = new CommitTaskQueue();
        private final CommitTaskQueue _postRollbackQueue = new CommitTaskQueue();

        private final List<List<Lock>> _locks = new ArrayList<>();
        private final Throwable _creation = new Throwable();
        private final TransactionKind _transactionKind;

        /** The transaction has been abandoned because it wasn't commited */
        private boolean _aborted = false;
        private int _closesToIgnore = 0;
        private @Nullable TransactionAuditProvider.TransactionAuditEvent _auditEvent = null;

        private int _lockTimeout = 5;
        private TimeUnit _lockTimeoutUnit = TimeUnit.MINUTES;

        TransactionImpl(@NotNull ConnectionWrapper conn, TransactionKind transactionKind)
        {
            this(conn, transactionKind, Collections.emptyList());
        }

        TransactionImpl(@NotNull ConnectionWrapper conn, TransactionKind transactionKind, List<Lock> extraLocks)
        {
            _conn = conn;
            _transactionKind = transactionKind;
            increment(transactionKind.isReleaseLocksOnFinalCommit(), extraLocks);
            MemTracker.get().put(this);
        }

        @Override @Nullable
        public Long getAuditId()
        {
            return _auditEvent == null ? null : _auditEvent.getRowId();
        }

        @Override @Nullable
        public TransactionAuditProvider.TransactionAuditEvent getAuditEvent()
        {
            return _auditEvent;
        }

        @Override
        public void setAuditEvent(TransactionAuditProvider.TransactionAuditEvent event)
        {
            _auditEvent = event;
        }

        @Nullable <K, V> Cache<K, V> getCache(DatabaseCache<K, V> cache)
        {
            return (Cache<K, V>)_caches.get(cache);
        }

        <K, V> void addCache(DatabaseCache<K, V> cache, Cache<K, V> map)
        {
            _caches.put(cache, map);
        }

        @Override
        @NotNull
        public <T extends Runnable> T addCommitTask(@NotNull T task, @NotNull CommitTaskOption firstOption, CommitTaskOption... additionalOptions)
        {
            T result = firstOption.add(this, task);
            for (CommitTaskOption taskOption : additionalOptions)
            {
                result = taskOption.add(this, task);
            }

            return result;
        }

        @Override
        @NotNull
        public ConnectionWrapper getConnection()
        {
            return _conn;
        }

        private void clearCommitTasks()
        {
            _preCommitQueue.clear();
            _postCommitQueue.clear();
            _latePostCommitQueue.clear();
            _postRollbackQueue.clear();
            closeCaches();
        }

        @Override
        public String getId()
        {
            return id;
        }

        @Override
        public void close()
        {
            if (_closesToIgnore == 0)
            {
                boolean locksEmpty = isOutermostTransaction();
                decrement();
                if (!locksEmpty)
                {
                    _conn.markAsSuspiciouslyClosed();
                    _aborted = true;
                }

                closeConnection();

                if (locksEmpty)
                {
                    // Don't pop until locks are empty, because other closes have yet to occur,
                    // and we want to use _abort to ensure no one tries to commit this transaction
                    popCurrentTransaction();

                    if (_aborted)
                    {
                        // Run this now that we've been disassociated with a potentially trashed connection
                        CommitTaskOption.POSTROLLBACK.run(this);
                    }
                }

                clearCommitTasks();

                if (null != _closeOnClose)
                    try {_closeOnClose.close();} catch (Exception ignore) {}
            }
            else
            {
                _closesToIgnore--;
            }
            if (_closesToIgnore < 0)
            {
                throw createIllegalStateException("Popped too many closes from the stack", DbScope.this,_conn);
            }
        }

        @Override
        public void commit()
        {
            if (_aborted)
            {
                throw createIllegalStateException("Transaction has already been rolled back", DbScope.this, _conn);
            }
            if (_closesToIgnore > 0)
            {
                _closesToIgnore = 0;
                closeConnection();
                clearCommitTasks();
                throw createIllegalStateException("Missing expected call to close after prior commit", DbScope.this, _conn);
            }

            _closesToIgnore++;
            try
            {
                if (isOutermostTransaction())
                {
                    try
                    {
                        // Can't use try-with-resources here because we need to bypass ConnectionWrapper.close() transaction handling
                        ConnectionWrapper conn = null;

                        try
                        {
                            conn = getConnection();
                            CommitTaskOption.PRECOMMIT.run(this);
                            conn.commit();
                            conn.setAutoCommit(true);
                            LOG.debug("setAutoCommit(true)");
                        }
                        finally
                        {
                            if (null != _closeOnClose)
                                try { _closeOnClose.close(); } catch (Exception ignore) {}
                            if (null != conn)
                                conn.internalClose();

                            // Make sure to pop whether we successfully committed or not
                            popCurrentTransaction();
                        }

                        CommitTaskOption.POSTCOMMIT.run(this);
                        CommitTaskOption.LATE_POSTCOMMIT.run(this);
                    }
                    catch (SQLException e)
                    {
                        throw new RuntimeSQLException(e);
                    }
                }
            }
            finally // do transaction/lock bookkeeping no matter what else has happened.
            {
                decrement();
            }
        }

        @Override
        public void commitAndKeepConnection()
        {
            try
            {
                CommitTaskOption.PRECOMMIT.run(this);
                getConnection().commit();
                closeCaches();

                // Detach this transaction from the thread while the POSTCOMMIT tasks run, matching commit(), which
                // pops before running them. Commit tasks that invalidate a DatabaseCache resolve their target through
                // getCurrentTransactionImpl(): with this transaction still on the thread they build a fresh
                // TransactionCache and clear that throwaway private cache, so the shared cache goes on serving
                // pre-commit values until they expire. Skip the swap if we somehow aren't the innermost transaction,
                // since popping would then corrupt the thread's transaction stack.
                boolean detached = this == getCurrentTransactionImpl();

                if (detached)
                    popCurrentTransaction();

                try
                {
                    CommitTaskOption.POSTCOMMIT.run(this);
                    CommitTaskOption.LATE_POSTCOMMIT.run(this);
                }
                finally
                {
                    if (detached)
                        pushCurrentTransaction(this);
                }

                clearCommitTasks();
            }
            catch (SQLException e)
            {
                throw new RuntimeSQLException(e);
            }
        }

        DbScope getScope()
        {
            return DbScope.this;
        }

        public void setLockTimeout(int timeout, TimeUnit units)
        {
            _lockTimeout = timeout;
            _lockTimeoutUnit = units;
        }

        @Override
        public boolean isAborted()
        {
            return _aborted;
        }

        private void closeCaches()
        {
            for (Cache<?, ?> cache : _caches.values())
                cache.close();
            _caches.clear();
        }

        private boolean isOutermostTransaction()
        {
            if (_locks.isEmpty())
            {
                throw createIllegalStateException("No transactions remain, can't decrement!", DbScope.this, _conn);
            }
            return _locks.size() == 1;
        }

        /** Remove current transaction nesting and unlock any locks */
        private void decrement()
        {
            List<Lock> locks = _locks.removeLast();
            for (Lock lock : locks)
            {
                // Release all the locks
                lock.unlock();
            }
        }

        /** Closes the underlying DB connection but doesn't pop the stack on tracked transaction */
        private void closeConnection()
        {
            _aborted = true;
            ConnectionWrapper conn = getConnection();

            try
            {
                conn.internalClose();
            }
            catch (SQLException e)
            {
                LOG.error("Failed to close connection", e);
            }
        }

        public void increment(boolean releaseOnFinalCommit, List<Lock> extraLocks)
        {
            List<Lock> locksToUnlock = new ArrayList<>();
            boolean successLocking = false;
            try
            {
                for (Lock extraLock : extraLocks)
                {
                    // Clear the interrupted status of this thread so a previous, lingering interrupt won't prevent us
                    // from acquiring a new lock - perhaps we should clear this at the start of every HTTP request
                    // or background job that's using a thread pool?
                    //noinspection ResultOfMethodCallIgnored
                    Thread.interrupted();
                    try
                    {
                        boolean locked = extraLock.tryLock(_lockTimeout, _lockTimeoutUnit);
                        if (!locked)
                        {
                            throw new DeadlockPreventingException("Failed to acquire lock within timeout: " + extraLock);
                        }
                        locksToUnlock.add(extraLock);
                    }
                    catch (InterruptedException e)
                    {
                        throw new DeadlockPreventingException("Failed to acquire lock: " + extraLock, e);
                    }
                }
                successLocking = true;

                // Check if we're inside a nested transaction, and we want to hold the lock until the outermost layer is complete
                if (!_locks.isEmpty() && releaseOnFinalCommit)
                {
                    // Add the new locks to the outermost set of locks
                    _locks.getFirst().addAll(extraLocks);
                    // Add an empty list to this layer of the transaction
                    _locks.add(new ArrayList<>());
                }
                else
                {
                    _locks.add(new ArrayList<>(extraLocks));
                }
            }
            finally
            {
                if (!successLocking)
                {
                    for (Lock lock : locksToUnlock)
                    {
                        lock.unlock();
                    }
                }
            }
        }

        public TransactionKind getTransactionKind()
        {
            return _transactionKind;
        }
    }


    /**
     * Represents options for retrieving schemas from the cache
     */
    public static class SchemaTableOptions
    {
        private final DbSchema _schema;
        private final String _tableName;

        public SchemaTableOptions(DbSchema schema, String tableName)
        {
            _schema = schema;
            _tableName = tableName;
        }

        public DbSchema getSchema()
        {
            return _schema;
        }

        public String getTableName()
        {
            return _tableName;
        }

        public void afterLoadTable(SchemaTableInfo ti)
        {
        }
    }

    // Test dialects that are in-use; only for tests that require connecting to the database.
    @TestWhen(TestWhen.When.DBSCOPE)
    @RunWith(Parameterized.class)
    @NullUnmarked
    public static class DialectTestCase extends Assert
    {
        @Parameterized.Parameters(name = "{1}")
        public static Collection<Object[]> schemas()
        {
            return JunitUtil.getDbScopesTestParameters();
        }

        private final DbScope scope;

        public DialectTestCase(DbScope scope, String displayName)
        {
            this.scope = scope;
        }

        @Test
        public void testKeywords() throws SQLException, IOException
        {
            SqlDialect dialect = scope.getSqlDialect();

            try (Connection conn = scope.getConnection())
            {
                SqlExecutor executor = new SqlExecutor(scope, conn).setLogLevel(Level.OFF);  // We're about to generate a lot of SQLExceptions
                dialect.testDialectKeywords(executor);
                dialect.testKeywordCandidates(executor);
            }
        }

        @Test
        public void testDateDiff()
        {
            SqlDialect dialect = scope.getSqlDialect();
            Assume.assumeFalse("Datediff not supported for " + dialect.getClass().getSimpleName(), dialect instanceof SimpleSqlDialect);

            _testDateDiff(scope, dialect, "2/1/2000", "1/1/2000", Calendar.DATE, 31);
            _testDateDiff(scope, dialect, "1/1/2001", "1/1/2000", Calendar.DATE, 366);

            _testDateDiff(scope, dialect, "2/1/2000", "1/1/2000", Calendar.MONTH, 1);
            _testDateDiff(scope, dialect, "2/1/2000", "1/31/2000", Calendar.MONTH, 1);
            _testDateDiff(scope, dialect, "1/1/2000", "1/1/2000", Calendar.MONTH, 0);
            _testDateDiff(scope, dialect, "1/31/2000", "1/1/2000", Calendar.MONTH, 0);
            _testDateDiff(scope, dialect, "12/31/2000", "1/1/2000", Calendar.MONTH, 11);
            _testDateDiff(scope, dialect, "1/1/2001", "1/1/2000", Calendar.MONTH, 12);
            _testDateDiff(scope, dialect, "1/31/2001", "1/1/2000", Calendar.MONTH, 12);

            _testDateDiff(scope, dialect, "1/1/2000", "12/31/2000", Calendar.YEAR, 0);
            _testDateDiff(scope, dialect, "1/1/2001", "1/1/2000", Calendar.YEAR, 1);
        }

        private void _testDateDiff(DbScope scope, SqlDialect dialect, String date1, String date2, int part, int expected)
        {
            SQLFragment sql = SQLFragment.unsafe("SELECT (");
            SQLFragment value1 = SQLFragment.unsafe("CAST(").appendValue(date1, dialect).unsafeAppend(" AS ").append(dialect.getDefaultDateTimeDataTypeAsSql()).unsafeAppend(")");
            SQLFragment value2 = SQLFragment.unsafe("CAST(").appendValue(date2, dialect).unsafeAppend(" AS ").append(dialect.getDefaultDateTimeDataTypeAsSql()).unsafeAppend(")");
            sql.append(dialect.getDateDiff(part, value1, value2));
            sql.unsafeAppend(") AS Diff");

            int actual = new SqlSelector(scope, sql).getObject(Integer.class);
            assertEquals(expected, actual);
        }
    }

    @TestWhen(TestWhen.When.DBSCOPE)
    @RunWith(Parameterized.class)
    @NullUnmarked
    public static class GroupConcatTestCase extends Assert
    {
        @Parameterized.Parameters(name = "{1}")
        public static Collection<Object[]> schemas()
        {
            return JunitUtil.getDbScopesTestParameters(scope -> scope.getSqlDialect().supportsGroupConcat());
        }

        private final DbScope scope;

        public GroupConcatTestCase(DbScope scope, String displayName)
        {
            this.scope = scope;
        }

        @Test
        public void testGroupConcat()
        {
            SqlDialect dialect = scope.getSqlDialect();

            boolean caseInsensitiveCollation = dialect.isSqlServer();

            testGroupConcat(scope, dialect, false, false, "x Y z z y");
            testGroupConcat(scope, dialect, true, false, caseInsensitiveCollation ? "x Y z" : "x y Y z");
            testGroupConcat(scope, dialect, false, true, "x y Y z z");
            testGroupConcat(scope, dialect, true, true, caseInsensitiveCollation ? "x Y z" : "x y Y z");
        }

        private void testGroupConcat(DbScope scope, SqlDialect dialect, boolean distinct, boolean sorted, String expected)
        {
            String delimiter = " ";

            SQLFragment query = SQLFragment.unsafe("SELECT\n");
            query.unsafeAppend("  COUNT(*) AS NumRows,\n");
            query.unsafeAppend("  ").append(dialect.getGroupConcat(SQLFragment.unsafe("StrVal"), distinct, sorted, delimiter)).unsafeAppend(" AS StrVals\n");
            query.unsafeAppend("FROM (\n");
            query.unsafeAppend("  VALUES\n");
            query.unsafeAppend("  (1, 'x'),\n");
            query.unsafeAppend("  (2, 'Y'),\n");
            query.unsafeAppend("  (3, 'z'),\n");
            query.unsafeAppend("  (4, 'z'),\n");
            query.unsafeAppend("  (5, 'y')\n");
            query.unsafeAppend(") AS t (IntVal, StrVal)\n");

            Map<String, Object> map = new SqlSelector(scope, query).getMap();
            Number numRows = (Number)map.get("NumRows");
            String strVals = (String)map.get("StrVals");

            assertEquals(5, numRows.intValue());
            assertEquals(expected, strVals);
        }
    }

    @TestWhen(TestWhen.When.DBSCOPE)
    @NullUnmarked
    public static class TransactionTestCase extends Assert
    {
        @Test
        public void testMultiScopeTransaction() throws SQLException
        {
            // Test that a transaction in one scope doesn't affect other scopes. Start a transaction in the labkeyScope
            // and then SELECT 10 rows from a random table in a random schema in every datasource.
            List<TableInfo> tablesToTest = new LinkedList<>();

            for (DbScope scope : getDbScopesToTest())
            {
                SqlDialect dialect = scope.getSqlDialect();
                List<String> schemaNames = new ArrayList<>();

                for (String schemaName : scope.getSchemaNames())
                    if (!dialect.isSystemSchema(schemaName))
                        schemaNames.add(schemaName);

                if (schemaNames.isEmpty())
                    continue;

                String randomSchemaName = pickRandomElement(schemaNames);

                // Calling getSchema() with type Unknown will use Module type by default... we want Bare by default here
                DbSchemaType type = ModuleLoader.getInstance().getSchemaType(scope, randomSchemaName);
                if (null == type)
                    type = DbSchemaType.Bare;

                DbSchema schema = scope.getSchema(randomSchemaName, type);

                // For performance reasons, we don't bother loading the table list in Provisioned schemas, so we need special handling to get them here
                Collection<String> tableNames = DbSchemaType.Provisioned == type ? DbSchema.loadTableMetaData(scope, randomSchemaName).keySet() : schema.getTableNames();
                TableInfo tinfo = pickRandomTable(schema, tableNames);

                if (null != tinfo)
                    tablesToTest.add(tinfo);
            }

            try (Transaction ignored = getLabKeyScope().ensureTransaction())
            {
                // LabKey scope should have an active transaction, and all other scopes should not
                for (DbScope scope : getDbScopesToTest())
                    Assert.assertEquals(scope.isLabKeyScope(), scope.isTransactionActive());

                for (TableInfo table : tablesToTest)
                {
                    TableSelector selector = new TableSelector(table);
                    selector.setMaxRows(10);
                    selector.getMapCollection();
                }
            }
        }


        private @Nullable TableInfo pickRandomTable(DbSchema schema, Collection<String> tableNames)
        {
            List<String> names = new ArrayList<>(tableNames);

            // Randomize the collection and then return the first legitimate table. Previously, we built a list of
            // good TableInfos and then picked one at random... but building all those TableInfos could be expensive
            // in the Provisioned case.
            Collections.shuffle(names);

            for (String name : names)
            {
                TableInfo table = schema.getTable(name);

                if (null == table)
                    LOG.error("Table is null: {}.{}", schema.getName(), name);
                else if (table.getTableType() != DatabaseTableType.NOT_IN_DB)
                    return table;
            }

            return null;
        }


        private <E> E pickRandomElement(List<E> list)
        {
            int size = list.size();
            assert size > 0;

            int i = new Random().nextInt(size);
            E element;

            if (list instanceof RandomAccess)
            {
                return list.get(i);
            }
            else
            {
                Iterator<E> iter = list.iterator();
                do
                {
                    element = iter.next();
                }
                while (i-- > 0);
            }

            return element;
        }


        @Test(expected = IllegalStateException.class)
        public void testExtraCloseException()
        {
            try (Transaction t = getLabKeyScope().ensureTransaction())
            {
                assertTrue(getLabKeyScope().isTransactionActive());
                t.commit();
                assertFalse(getLabKeyScope().isTransactionActive());
                t.close();
                //noinspection RedundantExplicitClose
                t.close();
            }
        }

        @Test
        public void testLockReleasedCommitted()
        {
            ReentrantLock lock = new ReentrantLock();
            ReentrantLock lock2 = new ReentrantLock();
            try (Transaction t = getLabKeyScope().ensureTransaction(lock))
            {
                assertEquals("Lock should be singly held", 1, lock.getHoldCount());
                try (Transaction t2 = getLabKeyScope().ensureTransaction(lock, lock2))
                {
                    assertEquals("Lock should be doubly held", 2, lock.getHoldCount());
                    assertEquals("Lock should be singly held", 1, lock2.getHoldCount());
                    t2.commit();
                }
                assertEquals("Lock should be singly held", 1, lock.getHoldCount());
                assertEquals("Lock should be released", 0, lock2.getHoldCount());
                t.commit();
            }
            assertEquals("Lock should be released", 0, lock.getHoldCount());
            assertEquals("Lock should be released", 0, lock2.getHoldCount());
        }

        @Test
        public void testCloseAllConnections()
        {
            Transaction ignored = getLabKeyScope().ensureTransaction();
            // Intentionally don't call t.close(), make sure it unwinds correctly
            assertTrue(getLabKeyScope().isTransactionActive());
            closeAllConnectionsForCurrentThread();
            assertFalse(getLabKeyScope().isTransactionActive());
        }

        @Test
        public void testAutoCommitFailure()
        {
            try (Transaction ignored = getLabKeyScope().ensureTransaction(AUTO_COMMIT_FAILURE_SIMULATOR))
            {
                fail("Shouldn't have gotten here, expected RuntimeSQLException");
            }
            catch (RuntimeSQLException e)
            {
                assertTrue("Bad message: " + e.getMessage(), e.getMessage().contains("simulated"));
            }
            assertFalse(getLabKeyScope().isTransactionActive());
            closeAllConnectionsForCurrentThread();
        }

        @Test
        public void tesCommitTaskFailure()
        {
            String message = "Expected failure";
            try (Transaction t = getLabKeyScope().ensureTransaction())
            {
                t.addCommitTask(() -> { throw new ApiUsageException("Expected failure"); }, CommitTaskOption.PRECOMMIT);
                t.commit();
                fail("Shouldn't have gotten here, expected ApiUsageException");
            }
            catch (ApiUsageException e)
            {
                assertEquals("Bad message", message, e.getMessage());
            }
            assertFalse(getLabKeyScope().isTransactionActive());
            closeAllConnectionsForCurrentThread();
        }

        @Test
        public void testLatePostCommitOrder()
        {
            DbScope scope = getLabKeyScope();
            List<String> order = new ArrayList<>();

            try (Transaction t = scope.ensureTransaction())
            {
                t.addCommitTask(() -> order.add("late"), CommitTaskOption.LATE_POSTCOMMIT);
                t.addCommitTask(() -> order.add("post"), CommitTaskOption.POSTCOMMIT);
                // Added while the PRECOMMIT queue runs, after it has been snapshotted
                t.addCommitTask(() -> t.addCommitTask(() -> order.add("lateFromPre"), CommitTaskOption.LATE_POSTCOMMIT), CommitTaskOption.PRECOMMIT);

                t.commitAndKeepConnection();
                assertEquals(List.of("post", "late", "lateFromPre"), order);

                order.clear();
                t.addCommitTask(() -> order.add("late"), CommitTaskOption.LATE_POSTCOMMIT);
                t.addCommitTask(() -> order.add("post"), CommitTaskOption.POSTCOMMIT);
                t.commit();
            }
            assertEquals(List.of("post", "late"), order);
            assertFalse(scope.isTransactionActive());
        }

        // Replayed cache reloads share one borrow; other post-commit tasks run without a held connection, so they can open transactions safely
        @Test
        public void testCacheReplaySharesThreadConnection()
        {
            DbScope scope = getLabKeyScope();
            assertFalse("Test thread should not already hold a connection", scope.isThreadConnectionActive());

            for (boolean keepConnection : List.of(false, true))
            {
                List<Connection> seen = new ArrayList<>();
                List<Boolean> plainTaskHeld = new ArrayList<>();
                Runnable reload = () -> {
                    try (Connection conn = scope.getConnection())
                    {
                        new SqlSelector(scope, "SELECT 1").getObject(Integer.class);
                        seen.add(conn);
                    }
                    catch (SQLException e)
                    {
                        throw new RuntimeSQLException(e);
                    }
                };

                try (Transaction t = scope.ensureTransaction())
                {
                    CacheReplayCommitTask replay = CacheReplayCommitTask.get(t);
                    replay.reload("cache", "a", 10, reload);
                    replay.reload("cache", "b", 10, reload);
                    t.addCommitTask(() -> plainTaskHeld.add(scope.isThreadConnectionActive()), CommitTaskOption.POSTCOMMIT);
                    if (keepConnection)
                    {
                        t.commitAndKeepConnection();
                        assertTrue(scope.isTransactionActive());
                    }
                    t.commit();
                }

                String message = "keepConnection=" + keepConnection;
                assertEquals(message, 2, seen.size());
                assertSame(message + ": replayed reloads should share one borrow", seen.get(0), seen.get(1));
                assertEquals(message, List.of(false), plainTaskHeld);
                assertFalse(message + ": the held connection should be released", scope.isThreadConnectionActive());
            }
        }

        @Test
        public void testCommitAndKeepConnection()
        {
            DbScope scope = getLabKeyScope();

            // TempDatabaseCache's shared cache is temporary, so it stays out of KNOWN_CACHES; close() it below
            try (DatabaseCache<String, String> cache = new DatabaseCache.TestCase.TempDatabaseCache<>(scope, 10, "commitAndKeepConnection test"))
            {
                cache.put("key_1", "value_1");
                cache.put("key_2", "value_2");

                List<Transaction> transactionsSeenByPostCommitTask = new ArrayList<>();

                try (Transaction t = scope.ensureTransaction())
                {
                    t.addCommitTask(() -> transactionsSeenByPostCommitTask.add(scope.getCurrentTransaction()), CommitTaskOption.POSTCOMMIT);
                    cache.remove("key_1");

                    // DatabaseCache defers removals to the commit, so the shared cache still serves the old value
                    assertTrue("Shared cache should still hold key_1 before the commit", cache.getKeys().anyMatch("key_1"::equals));

                    t.commitAndKeepConnection();

                    // The deferred removal must land on the shared cache. If this transaction is still on the thread
                    // while the POSTCOMMIT tasks run, the removal builds a fresh TransactionCache and clears that
                    // throwaway private cache instead, leaving key_1 in the shared cache until it expires.
                    assertFalse("commitAndKeepConnection() must invalidate the shared cache", cache.getKeys().anyMatch("key_1"::equals));
                    assertTrue("commitAndKeepConnection() should leave unrelated keys alone", cache.getKeys().anyMatch("key_2"::equals));

                    // POSTCOMMIT tasks must run detached from the transaction, exactly as they do under commit()
                    assertEquals("POSTCOMMIT task should have run exactly once", 1, transactionsSeenByPostCommitTask.size());
                    assertNull("POSTCOMMIT tasks must not see an active transaction", transactionsSeenByPostCommitTask.get(0));

                    // ...and the transaction must be back on the thread, still active and still usable
                    assertTrue(scope.isTransactionActive());
                    assertSame("commitAndKeepConnection() must leave the transaction on the thread", t, scope.getCurrentTransaction());

                    cache.remove("key_2");
                    assertTrue("Removal after commitAndKeepConnection() should be deferred again", cache.getKeys().anyMatch("key_2"::equals));

                    t.commit();
                }

                assertFalse("commit() must invalidate the shared cache", cache.getKeys().anyMatch("key_2"::equals));
                assertFalse(scope.isTransactionActive());
            }
        }

        @Test
        public void testLockReleasedException()
        {
            ReentrantLock lock = new ReentrantLock();
            ReentrantLock lock2 = new ReentrantLock();
            try
            {
                try (Transaction ignored = getLabKeyScope().ensureTransaction(lock))
                {
                    try
                    {
                        assertEquals("Lock should be singly held", 1, lock.getHoldCount());
                        try (Transaction ignored2 = getLabKeyScope().ensureTransaction(lock, lock2))
                        {
                            assertEquals("Lock should be doubly held", 2, lock.getHoldCount());
                            assertEquals("Lock should be singly held", 1, lock2.getHoldCount());
                            // no commit!
                            throw new RuntimeException();
                        }
                    }
                    catch (RuntimeException e)
                    {
                        assertEquals("Lock should be singly held", 1, lock.getHoldCount());
                        assertEquals("Lock should be released", 0, lock2.getHoldCount());
                        throw e;
                    }
                }
            }
            catch (RuntimeException ignored) {}
            assertEquals("Lock should be released", 0, lock.getHoldCount());
            assertEquals("Lock should be released", 0, lock2.getHoldCount());
        }

        @Test
        public void testNested()
        {
            // Create three nested transactions and make sure we don't really commit until the outermost one is complete
            try (Transaction t = getLabKeyScope().ensureTransaction())
            {
                Connection connection = t.getConnection();
                assertTrue(getLabKeyScope().isTransactionActive());
                try (Transaction t2 = getLabKeyScope().ensureTransaction())
                {
                    assertTrue(getLabKeyScope().isTransactionActive());
                    assertSame(connection, t2.getConnection());
                    try (Transaction t3 = getLabKeyScope().ensureTransaction())
                    {
                        assertTrue(getLabKeyScope().isTransactionActive());
                        assertSame(connection, t3.getConnection());
                        t3.commit();
                        assertTrue(getLabKeyScope().isTransactionActive());
                    }
                    assertSame(connection, t2.getConnection());
                    t2.commit();
                    assertTrue(getLabKeyScope().isTransactionActive());
                }
                t.commit();
                assertFalse(getLabKeyScope().isTransactionActive());
            }
            assertFalse(getLabKeyScope().isTransactionActive());
        }

        @Test(expected = IllegalStateException.class)
        public void testExtraCommit()
        {
            try (Transaction t = getLabKeyScope().ensureTransaction())
            {
                assertTrue(getLabKeyScope().isTransactionActive());
                t.commit();
                assertFalse(getLabKeyScope().isTransactionActive());
                // This call should cause an IllegalStateException, since we already committed the transaction
                t.commit();
            }
        }

        @Test
        public void testLockTimeout()
        {
            ReentrantLock lock1 = new ReentrantLock();
            ReentrantLock lock2 = new ReentrantLock();
            attemptToDeadlock(lock1, lock2, (x) -> ((TransactionImpl)x).setLockTimeout(5, TimeUnit.SECONDS), DeadlockPreventingException.class);

            assertFalse("Lock 1 is still locked", lock1.isLocked());
            assertFalse("Lock 2 is still locked", lock2.isLocked());
        }

        @Test(expected = IllegalStateException.class)
        public void testNestedFailureCondition()
        {
            try (Transaction t = getLabKeyScope().ensureTransaction())
            {
                assertTrue(getLabKeyScope().isTransactionActive());
                //noinspection EmptyTryBlock
                try (Transaction ignored2 = getLabKeyScope().ensureTransaction())
                {
                    // Intentionally miss a call to commit!
                }
                // Should be aborted because the inner transaction never called commit() before it was closed
                assertTrue(getLabKeyScope().isTransactionActive());
                assertTrue(getLabKeyScope().getCurrentTransactionImpl()._aborted);
                // This call should cause an IllegalStateException
                t.commit();
            }
        }

        @Test(expected = IllegalStateException.class)
        public void testNestedMissingClose()
        {
            try
            {
                try (Transaction t = getLabKeyScope().ensureTransaction())
                {
                    assertTrue(getLabKeyScope().isTransactionActive());
                    @SuppressWarnings("resource")
                    Transaction t2 = getLabKeyScope().ensureTransaction();
                    t2.commit();
                    // Intentionally don't call t2.close(), make sure we blow up with an IllegalStateException
                    t.commit();
                }
            }
            finally
            {
                assertFalse(getLabKeyScope().isTransactionActive());
            }
        }

        @Test(expected = IllegalStateException.class)
        public void testNestedMissingCommit()
        {
            try
            {
                try (Transaction t = getLabKeyScope().ensureTransaction())
                {
                    Connection c = t.getConnection();
                    assertTrue(getLabKeyScope().isTransactionActive());
                    //noinspection EmptyTryBlock
                    try (Transaction ignored = getLabKeyScope().ensureTransaction())
                    {
                        // Intentionally, don't call t2.commit();
                    }
                    try
                    {
                        c.prepareStatement("SELECT 1");
                        fail("Should have gotten a SQLException");
                    }
                    catch (SQLException e)
                    {
                        assertTrue("Wrong message", e.getMessage().contains("See nested exception for potentially suspect code"));
                        assertTrue("Wrong message", e.getCause().getMessage().contains("This connection may have been closed by a codepath that did not intend to leave it in this state"));
                    }
                    t.commit();
                }
            }
            finally
            {
                assertFalse(getLabKeyScope().isTransactionActive());
            }
        }

        @Test
        public void testMultipleTransactionKinds()
        {
            try (Transaction t = getLabKeyScope().ensureTransaction())
            {
                Connection connection = t.getConnection();
                assertTrue(getLabKeyScope().isTransactionActive());
                try (Transaction t2 = getLabKeyScope().ensureTransaction())
                {
                    assertSame(connection, t2.getConnection());
                    try (Transaction t3 = getLabKeyScope().ensureTransaction(() -> {
                        return "PIPELINESTATUS";  // We can't really see PipelineStatus here, but just need something non-normal to test
                    }))
                    {
                        assertTrue(getLabKeyScope().isTransactionActive());
                        assertNotSame("Should have 2 connections", connection, t3.getConnection());
                        t3.commit();
                        assertTrue(getLabKeyScope().isTransactionActive());
                    }
                    assertSame(getLabKeyScope().getCurrentTransaction(), t2);
                    t2.commit();
                    assertTrue(getLabKeyScope().isTransactionActive());
                }
                t.commit();
                assertFalse(getLabKeyScope().isTransactionActive());
            }
            assertFalse(getLabKeyScope().isTransactionActive());
        }

        @Test
        public void testServerRowLock()
        {
            final User user = TestContext.get().getUser();

            Lock lockUser = new ServerPrimaryKeyLock(true, CoreSchema.getInstance().getTableInfoUsersData(), user.getUserId());
            Lock lockHome = new ServerPrimaryKeyLock(true, CoreSchema.getInstance().getTableInfoContainers(), ContainerManager.getHomeContainer().getId());

            attemptToDeadlock(lockUser, lockHome, (_) -> {}, PessimisticLockingFailureException.class);
        }

        private void attemptToDeadlock(Lock lock1, Lock lock2, @NotNull Consumer<Transaction> transactionModifier, Class<? extends Throwable> expectedException)
        {
            final CountDownLatch bkgHasLock2 = new CountDownLatch(1);
            final List<Throwable> result = new ArrayList<>();

            // let's try to intentionally cause a deadlock
            Thread bkg = new Thread(() -> {
                // lock2 should succeed fg has not locked this yet

                // Use an outer transaction on both threads so that we can customize the timeout to keep the test running quickly
                try (Transaction outerTx = CoreSchema.getInstance().getScope().ensureTransaction())
                {
                    transactionModifier.accept(outerTx);

                    try (Transaction txBg = CoreSchema.getInstance().getScope().ensureTransaction(lock2))
                    {
                        bkgHasLock2.countDown();
                        // should block on fg thread, but we're not deadlocked yet
                        try (Transaction inner = CoreSchema.getInstance().getScope().ensureTransaction(lock1))
                        {
                            inner.commit();
                        }
                        txBg.commit();
                    }
                    catch (Throwable x)
                    {
                        result.add(x);
                    }
                }
            });


            // lock1 should succeed (bg has not even started yet)
            try (Transaction outerTx = CoreSchema.getInstance().getScope().ensureTransaction())
            {
                transactionModifier.accept(outerTx);

                try (Transaction txFg = CoreSchema.getInstance().getScope().ensureTransaction(lock1))
                {
                    // wait for background to acquire first locks
                    bkg.start();
                    // wait for bkg to acquire lock2
                    bkgHasLock2.await(60, TimeUnit.SECONDS);
                    // try to acquire my second lock
                    // this should cause a deadlock
                    try (Transaction inner = CoreSchema.getInstance().getScope().ensureTransaction(lock2))
                    {
                        inner.commit();
                    }
                    txFg.commit();
                }
                catch (InterruptedException x)
                {
                    throw new RuntimeException(x);
                }
                catch (Throwable x)
                {
                    result.add(x);
                }
                finally
                {
                    bkg.interrupt();
                    try
                    {
                        bkg.join();
                    }
                    catch (InterruptedException ignored)
                    {
                    }
                }
            }

            assertFalse("No exceptions from attempted deadlock.", result.isEmpty());
            result.stream().filter(t -> !expectedException.isAssignableFrom(t.getClass()))
                .findAny().ifPresent(t -> {
                    throw new AssertionError("Wrong error from deadlock. expected: <" +
                        expectedException.getSimpleName() + ">, but was <" + t.getClass().getSimpleName() + ">", t);
                });
        }

         @Test
        public void testLockException()
        {
            // test ServerLock failures

            Lock failServerLock = new ServerLock()
            {
                @Override
                public void lock()
                {
                    throw new PessimisticLockingFailureException("test",null);
                }
            };

            try (Transaction txFg = CoreSchema.getInstance().getScope().ensureTransaction(failServerLock))
            {
                fail("shouldn't get here");
                txFg.commit();
            }
            catch (Exception x)
            {
                assertTrue(x instanceof PessimisticLockingFailureException);
            }
            new TableSelector(CoreSchema.getInstance().getTableInfoUsers(), TableSelector.ALL_COLUMNS).getRowCount();


            try (Transaction txFg = CoreSchema.getInstance().getScope().ensureTransaction())
            {
                try (Transaction ignored = CoreSchema.getInstance().getScope().ensureTransaction(failServerLock))
                {
                    fail("shouldn't get here");
                    txFg.commit();
                }
                fail("shouldn't get here");
                txFg.commit();
            }
            catch (Exception x)
            {
                assertTrue(x instanceof PessimisticLockingFailureException);
            }
            new TableSelector(CoreSchema.getInstance().getTableInfoUsers(), TableSelector.ALL_COLUMNS).getRowCount();

            // test _non_ ServerLock failures

            Lock failLock = new Lock()
            {
                @Override public void lock() { throw new NullPointerException(); }
                @Override public void lockInterruptibly() { }
                @Override public boolean tryLock() { return false; }
                @Override public boolean tryLock(long time, @NotNull TimeUnit unit) { throw new NullPointerException(); }
                @Override public void unlock() { }
                @NotNull @Override public Condition newCondition() { throw new UnsupportedOperationException(); }
            };

            try (Transaction txFg = CoreSchema.getInstance().getScope().ensureTransaction(failLock))
            {
                fail("shouldn't get here");
                txFg.commit();
            }
            catch (NullPointerException x)
            {
                // Expected exception
            }
            new TableSelector(CoreSchema.getInstance().getTableInfoUsers(), TableSelector.ALL_COLUMNS).getRowCount();


            try (Transaction txFg = CoreSchema.getInstance().getScope().ensureTransaction())
            {
                try (Transaction ignored = CoreSchema.getInstance().getScope().ensureTransaction(failLock))
                {
                    fail("shouldn't get here");
                    txFg.commit();
                }
                fail("shouldn't get here");
                txFg.commit();
            }
            catch (NullPointerException x)
            {
                // Expected exception
            }
            new TableSelector(CoreSchema.getInstance().getTableInfoUsers(), TableSelector.ALL_COLUMNS).getRowCount();
        }


        @Test
        public void testTryWithResources() throws SQLException
        {
            try (Transaction t = getLabKeyScope().ensureTransaction())
            {
                Connection c = t.getConnection();
                assertFalse(c.isClosed());

                try (Transaction t2 = getLabKeyScope().ensureTransaction())
                {
                    try (Connection c2 = t2.getConnection())
                    {
                        assertSame(c, c2);
                        c2.getMetaData().getDatabaseProductName();
                    }
                    assertFalse(c.isClosed());
                    t2.commit();
                    assertFalse(c.isClosed());
                }
                t.commit();
                assertTrue(c.isClosed());
            }
        }

        @Test
        public void testRetryException()
        {
            var r = new RetryPassthroughException(new IllegalArgumentException());
            try
            {
                r.rethrow(IllegalArgumentException.class);
                fail("should have thrown");
            }
            catch (IllegalArgumentException x)
            {
                // expected!
            }
        }
    }

    @NullUnmarked
    public static class PoolStatisticsTestCase extends Assert
    {
        @Test
        public void testPoolStatistics() throws SQLException
        {
            DataSourcePropertyReader props = getLabKeyScope().getDataSourceProperties();
            DataSourcePropertyReader.PoolStatistics before = props.getPoolStatistics();
            assertNotNull("Could not read connection pool statistics; see log for the reflection failure", before);

            assertTrue(before.createdCount() >= 1);
            assertTrue(before.destroyedCount() <= before.createdCount());
            assertTrue(before.destroyedByEvictorCount() <= before.destroyedCount());
            assertTrue(before.destroyedByBorrowValidationCount() <= before.destroyedCount());
            assertTrue(before.numWaiters() >= 0);
            assertTrue(before.meanBorrowWaitMillis() >= 0);
            assertTrue(before.maxBorrowWaitMillis() >= before.meanBorrowWaitMillis());

            try (Connection ignored = getLabKeyScope().getPooledConnection())
            {
                DataSourcePropertyReader.PoolStatistics after = props.getPoolStatistics();
                assertNotNull(after);
                assertTrue(after.borrowedCount() > before.borrowedCount());
            }
        }
    }
}

