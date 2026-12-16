/*
 * Copyright (c) 2016-2026 LabKey Corporation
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

import datadog.trace.api.CorrelationIdentifier;
import datadog.trace.api.DDTags;
import io.opentracing.Scope;
import io.opentracing.Span;
import io.opentracing.Tracer;
import io.opentracing.log.Fields;
import io.opentracing.tag.Tags;
import io.opentracing.util.GlobalTracer;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.ThreadContext;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.After;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.labkey.api.action.SpringActionController;
import org.labkey.api.cache.CacheListener;
import org.labkey.api.cache.CacheManager;
import org.labkey.api.data.dialect.SqlDialect;
import org.labkey.api.test.TestWhen;
import org.labkey.api.util.ContextListener;
import org.labkey.api.util.GUID;
import org.labkey.api.util.HeartBeat;
import org.labkey.api.util.JobRunner;
import org.labkey.api.util.MemTracker;
import org.labkey.api.util.TracedOperation;
import org.labkey.api.util.UnexpectedException;
import org.labkey.api.util.logging.LogHelper;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.labkey.api.test.TestWhen.When.BVT;

/**
 *  Helper for creating materialized SQL into temp-tables with invalidation
 */
public class MaterializedQueryHelper implements CacheListener, AutoCloseable
{
    private static final Logger LOG = LogHelper.getLogger(MaterializedQueryHelper.class, "Materialized query helper");
    private static final JobRunner _materializationRunner = new JobRunner("MaterializedQueryHelper", 1);

    public static class Materialized
    {
        MaterializedQueryHelper _mqh;
        private final long _created;
        private final String _cacheKey;
        private final SQLFragment _fromSql;
        private final String _tableName;
        private final ArrayList<Invalidator> _invalidators = new ArrayList<>(3);

        protected final Lock _loadingLock = new ReentrantLock();
        public enum LoadingState { BEFORELOAD, LOADING, LOADED, ERROR }

        public final AtomicReference<LoadingState> _loadingState = new AtomicReference<>(LoadingState.BEFORELOAD);
        public RuntimeException _loadException = null;


        public Materialized(MaterializedQueryHelper parent, String tableName, String cacheKey, long created, SQLFragment sql)
        {
            _mqh = parent;
            _created = created;
            _cacheKey = cacheKey;
            _tableName = tableName;
            _fromSql = sql;
        }

        /** The materialized table, for SQL that reads or maintains it. */
        public SQLFragment getTableSql()
        {
            return new SQLFragment(_fromSql);
        }

        public void addUpToDateQuery(SQLFragment uptodate)
        {
            if (null != uptodate)
                _invalidators.add(new SqlInvalidator(_mqh, uptodate));
        }

        public void addMaxTimeToCache(long max)
        {
            if (max != CacheManager.UNLIMITED)
                _invalidators.add(new TimeInvalidator(max));
        }

        public void addInvalidator(Supplier<String> sup)
        {
            if (null != sup)
                _invalidators.add(new SupplierInvalidator(sup));
        }

        public void reset()
        {
            long now = HeartBeat.currentTimeMillis();
            for (Invalidator i : _invalidators)
                i.stillValid(now);
        }

        /**
         * Returns true if calling getFromSql() performs synchronous DB work (full rebuild via SELECT INTO,
         * or incremental update SQL). This check is non-destructive: it does not consume the invalidation state.
         */
        public boolean needsSynchronousWork()
        {
            for (Invalidator i : _invalidators)
            {
                if (!i.peekValid(_created))
                    return true;
            }
            return false;
        }

        /** return false if we did not acquire the loadingLock */
        boolean load(SQLFragment selectQuery)
        {
            boolean lockAcquired = false;
            try
            {
                try
                {
                    if (!(lockAcquired = _loadingLock.tryLock(5, TimeUnit.MINUTES)))
                        return false;
                }
                catch (InterruptedException x)
                {
                    throw UnexpectedException.wrap(x);
                }

                if (LoadingState.LOADED == _loadingState.get())
                    return true;
                if (null != _loadException)
                    throw _loadException;

                assert LoadingState.LOADING != _loadingState.get();
                _loadingState.set(LoadingState.LOADING);

                TempTableTracker.track(_tableName, this);

                _mqh.traced("full", () -> {
                    // UNLOGGED skips WAL when populating and indexing the table.
                    SQLFragment selectInto = SQLFragment.unsafe("SELECT * INTO ")
                            .unsafeAppend(_mqh._unlogged ? "UNLOGGED " : "")
                            .append(_fromSql).unsafeAppend("\nFROM (\n");
                    selectInto.append(selectQuery);
                    selectInto.unsafeAppend("\n) _sql_");
                    _mqh.executeRefresh(selectInto);

                    try (var ignored = SpringActionController.ignoreSqlUpdates())
                    {
                        createIndexes(_mqh._indexes, false);
                        analyze();
                    }
                });

                // Published here, not after the deferred indexes: those only make the table faster, and building them
                // first keeps every reader on the unmaterialized query for the length of the slowest index.
                _loadingState.set(LoadingState.LOADED);

                if (!_mqh._deferredIndexes.isEmpty())
                    _mqh.traced("full.deferredIndexes", () -> createIndexes(_mqh._deferredIndexes, true));

                return true;
            }
            catch (RuntimeException rex)
            {
                setError(rex);
                throw _loadException;
            }
            finally
            {
                if (lockAcquired)
                    _loadingLock.unlock();
            }
        }

        /**
         * @param tolerateFailure true once the table is serving reads, where a missing index costs speed but nothing else,
         *                        so the failure is logged and the remaining indexes are still attempted
         */
        private void createIndexes(List<Index> indexes, boolean tolerateFailure)
        {
            for (Index index : indexes)
            {
                // Unnamed so Postgres picks a unique name; one derived from the table name can exceed 63 chars and collide.
                SQLFragment sql = SQLFragment.unsafe(index.unique() ? "CREATE UNIQUE INDEX ON " : "CREATE INDEX ON ")
                        .append(_fromSql).unsafeAppend(" (").append(index.columns(), ", ").unsafeAppend(")");
                try
                {
                    new SqlExecutor(_mqh._scope).execute(sql);
                }
                catch (RuntimeException x)
                {
                    if (!tolerateFailure)
                        throw x;
                    LOG.error("Failed to create index on materialized table {}. The table is serving queries without it. DDL: {}", _tableName, sql.getSQL(), x);
                }
            }
        }

        /** SELECT INTO leaves the table with no statistics, so the planner guesses until autovacuum eventually analyzes it. */
        private void analyze()
        {
            try
            {
                SQLFragment sql = _mqh._scope.getSqlDialect().getAnalyzeCommandForTable(_fromSql);
                if (null != sql)
                    new SqlExecutor(_mqh._scope).execute(sql);
            }
            catch (RuntimeException x)
            {
                // Statistics are an optimization, so a dialect that can't analyze must not fail the materialization
                LOG.error("Failed to update statistics for materialized table {}", _tableName, x);
            }
        }

        public void setError(RuntimeException rex)
        {
            _loadException = rex;
            _loadingState.set(LoadingState.ERROR);
        }
    }


    enum CacheCheck
    {
        OK,             // looks fine
        COALESCE,       // invalid, but within coalesce/delay window
                        // a) treat COALESCE==OK,
                        // b) treat COALESCE==INVALID,
                        // c) return cached value but invalidate cache
                        // d) return cached value and reload in background
        INVALID         // invalid
    }

    public static abstract class Invalidator
    {
        private final int _coalesceDelay = 0;

        public CacheCheck checkValid(long createdTime)
        {
            boolean valid = stillValid(createdTime);
            if (valid)
                return CacheCheck.OK;
            if (_coalesceDelay == 0 || createdTime + _coalesceDelay < HeartBeat.currentTimeMillis())
                return CacheCheck.INVALID;
            return CacheCheck.COALESCE;
        }
        public abstract boolean stillValid(long createdTime);

        /**
         * Non-destructive validity check. Returns false if the entry should be considered stale without updating
         * any stored state. Use this in read-only probes (e.g. {@link Materialized#needsSynchronousWork()}) to avoid
         * consuming invalidation state before the actual update logic has run.
         */
        public boolean peekValid(long createdTime)
        {
            return true;
        }
    }


    private static class SqlInvalidator extends Invalidator
    {
        final MaterializedQueryHelper mqh;
        final SQLFragment upToDateSql;
        final AtomicReference<String> result = new AtomicReference<>();

        SqlInvalidator(MaterializedQueryHelper mqh, SQLFragment sql)
        {
            this.mqh = mqh;
            this.upToDateSql = sql;
        }

        /* Has anything changed since last time stillValid() was called, this method must keep its own state */
        @Override
        public boolean stillValid(long createdTime)
        {
            String prevResult = result.get();
            String newResult = new SqlSelector(mqh._scope, mqh._uptodateQuery).getObject(String.class);
            if (Strings.CS.equals(prevResult,newResult))
                return true;
            result.set(newResult);
            return false;
        }
    }


    private static class TimeInvalidator extends Invalidator
    {
        private final long _maxTime;

        TimeInvalidator(long t)
        {
            _maxTime = t;
        }

        @Override
        public boolean stillValid(long createdTime)
        {
            return _maxTime != -1 && createdTime + _maxTime > HeartBeat.currentTimeMillis();
        }

        @Override
        public boolean peekValid(long createdTime)
        {
            return stillValid(createdTime); // pure time arithmetic; non-destructive
        }
    }


    public static class SupplierInvalidator extends Invalidator
    {
        private final Supplier<String> _supplier;
        private final AtomicReference<String> _result = new AtomicReference<>();

        public SupplierInvalidator(Supplier<String> sup)
        {
            _supplier = sup;
        }

        @Override
        public boolean stillValid(long createdTime)
        {
            String prevResult = _result.get();
            String newResult = _supplier.get();
            if (Strings.CS.equals(prevResult,newResult))
                return true;
            _result.set(newResult);
            return false;
        }

        /**
         * Non-destructive validity check: returns false if the supplier value has changed since the last
         * {@link #stillValid} call, without updating the stored snapshot.
         * Use this in read-only staleness checks (e.g. {@code needsSynchronousWork()}) to avoid consuming
         * the invalidation before the incremental-update logic has had a chance to run.
         */
        public boolean peekValid()
        {
            return Strings.CS.equals(_result.get(), _supplier.get());
        }

        @Override
        public boolean peekValid(long createdTime)
        {
            return peekValid();
        }

        /** Supplier value as of the last {@link #stillValid} or {@link #markValidAs}; null before either. */
        public @Nullable String snapshot()
        {
            return _result.get();
        }

        /**
         * Current supplier value, with no change to the stored snapshot. Capture this before doing work,
         * then pass it to {@link #markValidAs} once the work has committed.
         */
        public String current()
        {
            return _supplier.get();
        }

        /**
         * Accept a previously {@link #current() captured} supplier value as the new snapshot, marking the
         * entry valid up to that point. Call this only after the work the invalidation represents has actually
         * committed, so that a concurrent {@link #peekValid()} reports stale (not valid) for the entire duration
         * of the work.
         */
        public void markValidAs(String token)
        {
            _result.set(token);
        }
    }

    private String makeKey(DbScope.Transaction t)
    {
        return (null == t ? "-" : t.getId());
    }

    /** An index on the materialized table; columns are identifiers. */
    public record Index(boolean unique, List<SQLFragment> columns)
    {
        public Index
        {
            if (columns.isEmpty())
                throw new IllegalArgumentException("An index needs at least one column");
            if (columns.stream().anyMatch(column -> !column.getParams().isEmpty()))
                throw new IllegalArgumentException("Index columns can't carry parameters, since DDL can't bind them");
            columns = List.copyOf(columns);
        }

        public static Index on(String... columns)
        {
            return new Index(false, identifiers(columns));
        }

        public static Index uniqueOn(String... columns)
        {
            return new Index(true, identifiers(columns));
        }

        private static List<SQLFragment> identifiers(String... columns)
        {
            return Arrays.stream(columns).map(column -> new SQLFragment().appendIdentifier(column)).toList();
        }
    }

    /**
     * Names the view in APM and logs. The kind goes in resource names, so keep it to one value per kind of view,
     * like "samples"; the query and the container it's defined in carry the specifics.
     */
    public record TraceLabel(@NotNull String kind, @Nullable String query, @Nullable String containerId)
    {
        // Held by cached helpers, so keep the container's id rather than the Container itself
        public TraceLabel(@NotNull String kind, @Nullable String query, @Nullable Container container)
        {
            this(kind, query, null == container ? null : container.getId());
        }
    }

    protected final String _prefix;
    protected final DbScope _scope;
    protected final @Nullable TraceLabel _traceLabel;
    private final SQLFragment _selectQuery;
    private final boolean _unlogged;
    protected final SQLFragment _uptodateQuery;
    protected final Supplier<String> _supplier;
    private final List<Index> _indexes = new ArrayList<>();
    private final List<Index> _deferredIndexes = new ArrayList<>();
    protected final long _maxTimeToCache;
    private final Map<String, Materialized> _map = Collections.synchronizedMap(new LinkedHashMap<>()
    {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Materialized> eldest)
        {
            if (_maxTimeToCache == 0) return false;
            if (_maxTimeToCache == -1) return true;
            return eldest.getValue()._created + _maxTimeToCache < HeartBeat.currentTimeMillis();
        }
    });
    private final ReentrantLock materializeLock = new ReentrantLock();

    // DEBUG variables
    private final AtomicInteger _countGetFromSql = new AtomicInteger();
    private final AtomicLong _lastUsed = new AtomicLong(HeartBeat.currentTimeMillis());
    private final AtomicBoolean _backgroundTaskRunning = new AtomicBoolean(false);

    private boolean _closed = false;

    protected MaterializedQueryHelper(String prefix, DbScope scope, SQLFragment select, @Nullable SQLFragment uptodate, Supplier<String> supplier, @Nullable Collection<Index> indexes, @Nullable Collection<Index> deferredIndexes, long maxTimeToCache,
                                    boolean unlogged, @Nullable TraceLabel traceLabel)
    {
        _prefix = Objects.toString(prefix,"mat");
        _scope = scope;
        _traceLabel = traceLabel;
        _selectQuery = select;
        _uptodateQuery = uptodate;
        _supplier = supplier;
        _maxTimeToCache = maxTimeToCache;
        if (null != indexes)
            _indexes.addAll(indexes);
        if (null != deferredIndexes)
            _deferredIndexes.addAll(deferredIndexes);
        _unlogged = unlogged && scope.getSqlDialect().isPostgreSQL();
        assert MemTracker.get().put(this);
    }


    /** this is only expected to be used for test cases */
    @Override
    public void close()
    {
        CacheManager.removeListener(this);
        _closed = true;
    }


    @Override
    public void clearCaches()
    {
        _map.clear();
    }

    /** @return true if nothing will read this helper's view any more, so a queued {@link #materializeAsync()} can skip the build */
    protected boolean isObsolete()
    {
        return false;
    }

    /** @return true if this view's source tables were dropped after it was built */
    protected boolean isSourceDropped()
    {
        return false;
    }

    /** @return true if t is a refresh failing to find a source that was dropped, which is expected rather than an error */
    public boolean isDroppedSourceFailure(Throwable t)
    {
        // After a failure Postgres rejects every statement in the transaction, so the lookup can't run there
        if (!(t instanceof Exception e) || !SqlDialect.isObjectNotFoundException(e) || _scope.isTransactionActive())
            return false;

        try
        {
            return isSourceDropped();
        }
        catch (RuntimeException lookupFailure)
        {
            t.addSuppressed(lookupFailure);
            return false;
        }
    }

    /**
     * Submits a background task to build or incrementally update the materialized view.
     * Only one background task runs at a time per MQH instance (guarded by CAS on _backgroundTaskRunning).
     */
    public void materializeAsync()
    {
        if (_backgroundTaskRunning.compareAndSet(false, true))
        {
            String triggeringTraceId = CorrelationIdentifier.getTraceId();
            String triggeringSpanId = CorrelationIdentifier.getSpanId();

            _materializationRunner.execute(() -> {
                // Materialization outlives the request that triggers it and then serves every later request, so it gets its own trace; the trigger is recorded as tags rather than as a parent
                Tracer tracer = GlobalTracer.get();
                Span span = tracer.buildSpan("MaterializeAsync").ignoreActiveSpan().start();
                span.setTag(DDTags.RESOURCE_NAME, getTraceKind());
                span.setTag("labkey.materialized_view", getMaterializationName());
                if (!"0".equals(triggeringTraceId))
                {
                    span.setTag("labkey.triggering_trace_id", triggeringTraceId);
                    span.setTag("labkey.triggering_span_id", triggeringSpanId);
                }

                try (Scope ignored = tracer.activateSpan(span))
                {
                    // Connect log messages with the active trace and span
                    ThreadContext.put(CorrelationIdentifier.getTraceIdKey(), CorrelationIdentifier.getTraceId());
                    ThreadContext.put(CorrelationIdentifier.getSpanIdKey(), CorrelationIdentifier.getSpanId());

                    // Shutdown leaves queued builds in the runner, and each would fail on a refused connection
                    if (ContextListener.isShuttingDown())
                        span.setTag("labkey.skipped_shutdown", true);
                    else if (isObsolete())
                        span.setTag("labkey.skipped_obsolete", true);
                    else
                        getFromSql("_bg_");
                }
                catch (Throwable t)
                {
                    Tags.ERROR.set(span, true);
                    span.log(Map.of(Fields.ERROR_OBJECT, t));
                    if (isDroppedSourceFailure(t))
                        LOG.debug("Background materialization of {} stopped; its source was dropped.", getMaterializationName(), t);
                    else
                        LOG.warn("Background materialization failed.", t);
                    // Broad enough to tag an Error on the span, but only Exceptions are swallowed
                    if (t instanceof Error e)
                        throw e;
                }
                finally
                {
                    span.finish();
                    ThreadContext.remove(CorrelationIdentifier.getTraceIdKey());
                    ThreadContext.remove(CorrelationIdentifier.getSpanIdKey());
                    _backgroundTaskRunning.set(false);
                }
            });
        }
    }

    /**
     * Non-blocking variant of {@link #getFromSql(String)}: returns a SQL fragment referencing the cached materialized
     * temp table only if the view is currently LOADED with no pending synchronous work, without triggering any rebuild
     * or incremental-update SQL. Returns {@code null} if the view is not available (not yet built, still loading, or
     * stale), so the caller can fall back immediately without blocking.
     */
    public @Nullable SQLFragment tryGetFromSqlIfLoaded(String tableAlias)
    {
        Materialized m = _map.get(makeKey(null));
        if (m == null || m._loadingState.get() != Materialized.LoadingState.LOADED)
            return null;
        if (m.needsSynchronousWork())
            return null;
        _lastUsed.set(HeartBeat.currentTimeMillis());
        _countGetFromSql.incrementAndGet();
        SQLFragment sqlf = new SQLFragment(m._fromSql);
        if (!StringUtils.isBlank(tableAlias))
            sqlf.unsafeAppend(" ").appendIdentifier(tableAlias);
        sqlf.addTempToken(m);
        return sqlf;
    }

    /**
     * NOTE: invalidating within a transaction, may NOT force re-materialize for subsequent call within the transaction
     * because it could re-use the global cached result.
     *
     * TODO: if that's a problem we could put a marker into the cache
     */
    public synchronized void uncache(final Container c)
    {
        assert null == c;
        materializeLock.lock();
        try
        {
            final String txCacheKey = makeKey(_scope.getCurrentTransaction());
            _map.remove(txCacheKey);
            if (_scope.isTransactionActive())
                _scope.getCurrentTransaction().addCommitTask(() -> _map.remove(makeKey(null)), DbScope.CommitTaskOption.POSTCOMMIT);
        }
        finally
        {
            materializeLock.unlock();
        }
    }

    // this is a method so you can subclass MaterializedQueryHelper
    protected String getUpToDateKey()
    {
        if (null != _uptodateQuery)
            return new SqlSelector(_scope, _uptodateQuery).getObject(String.class);
        return null;
    }

    public SQLFragment getFromSql(String tableAlias)
    {
        if (null == _selectQuery)
            throw new IllegalStateException("Must specify source query in constructor or in getFromSql()");
        return getFromSql(_selectQuery, tableAlias);
    }

    public SQLFragment getViewSourceSql()
    {
        return new SQLFragment(_selectQuery);
    }


    /** Run maintenance SQL against the current materialized table, if it has been loaded; sql builds it from the table reference. */
    public int upsert(Function<SQLFragment, SQLFragment> sql)
    {
        // We want to avoid materializing the table if it has never been used.
        if (null == _map.get(makeKey(null)))
        {
            var tx = _scope.getCurrentTransaction();
            if (null == tx || null == _map.get(makeKey(tx)))
                return -1;
        }
        // We also don't want to execute the update if it will be materialized by the next user (e.g. after invalidation check)
        Materialized m = getMaterialized(true);
        if (Materialized.LoadingState.BEFORELOAD == m._loadingState.get())
            return -1;

        return upsert(m, sql);
    }

    /** Execute an incremental update against this specific view's table, skipping the cache lookup. */
    protected int upsert(Materialized m, Function<SQLFragment, SQLFragment> sql)
    {
        try (var ignored = SpringActionController.ignoreSqlUpdates())
        {
            return executeRefresh(sql.apply(m.getTableSql()));
        }
    }

    /** Run SQL that reads this view's source, logging a failure as {@link SqlExecutor} would unless a dropped source explains it */
    private int executeRefresh(SQLFragment statement)
    {
        try
        {
            return new SqlExecutor(_scope).setLogLevel(Level.OFF).execute(statement);
        }
        catch (RuntimeException e)
        {
            if (e.getCause() instanceof SQLException sqlx && !isDroppedSourceFailure(e))
                Table.logException(statement, null, sqlx, Level.WARN);
            throw e;
        }
    }

    /** For helpers built without a source query, which supply it per call (Flow's background junction). */
    public SQLFragment getFromSql(@NotNull SQLFragment selectQuery, String tableAlias)
    {
        Materialized materialized = getMaterializedAndLoad(selectQuery);
        incrementalUpdateBeforeSelect(materialized);

        _lastUsed.set(HeartBeat.currentTimeMillis());
        SQLFragment sqlf = new SQLFragment(materialized._fromSql);
        if (!StringUtils.isBlank(tableAlias))
            sqlf.unsafeAppend(" ").appendIdentifier(tableAlias);
        sqlf.addTempToken(materialized);
        _countGetFromSql.incrementAndGet();
        return sqlf;
    }

    protected void incrementalUpdateBeforeSelect(Materialized m)
    {
    }

    /**
     * Runs DB work inside its own Datadog APM span so each kind of materialization is a separate resource. Nests under
     * MaterializeAsync on the background thread and under the HTTP request when a stale view is rebuilt inline.
     */
    protected void traced(String phase, Runnable work)
    {
        String description = null == _traceLabel || null == _traceLabel.query() ? getMaterializationName() : _traceLabel.query();
        Container c = null == _traceLabel || null == _traceLabel.containerId() ? null : ContainerManager.getForId(_traceLabel.containerId());
        TracedOperation.builder("labkey.materialize")
                .resource(phase + " " + getTraceKind())
                .describedAs("materialize " + phase + " " + description + (null == c ? "" : " defined in " + c.getPath()))
                .tag("labkey.materialized_view", getMaterializationName())
                .tag("labkey.query", null == _traceLabel ? null : _traceLabel.query())
                .container(c)
                .run(work);
    }

    private String getTraceKind()
    {
        return null != _traceLabel ? _traceLabel.kind() : StringUtils.defaultIfEmpty(_prefix, getClass().getSimpleName());
    }

    /** Identifies the view in APM. Carried as a tag, never a resource name, to keep per-view cardinality out of trace metrics. */
    protected String getMaterializationName()
    {
        return StringUtils.defaultIfEmpty(_prefix, getClass().getSimpleName());
    }

    /**
     * A Materialized represents a particular instance of materialized view (stored in a temp table).
     * We want to avoid two threads materializing the same view.  This is why we synchronize first creating the
     * Materialized and then executing the SELECT INTO.  This is conceptually simple.  The tricky part is error
     * handling.  When something goes wrong fall-back on using non-shared Materialized objects (and therefore non-shared temp
     * tables) and toss out the cached Materialized if appropriate.
     */
    @NotNull
    private Materialized getMaterialized(boolean forWrite)
    {
        if (_closed)
            throw new IllegalStateException();

        Materialized materialized = null;
        String txCacheKey = makeKey(_scope.getCurrentTransaction());
        boolean hasLock = false;

        try
        {
            try
            {
                hasLock = materializeLock.tryLock(1, TimeUnit.MINUTES);
            }
            catch (InterruptedException x)
            {
                throw UnexpectedException.wrap(x);
            }

            // If we fail to get a lock, it could be due to contention on other threads.  We will
            // skip using the cache and create a new one-time-use Materialized object.

            if (hasLock)
            {
                if (!_scope.isTransactionActive())
                {
                    materialized = _map.get(makeKey(null));
                    if (null != materialized && Materialized.LoadingState.ERROR == materialized._loadingState.get())
                        materialized = null;
                }
                else
                {
                    materialized = _map.get(txCacheKey);
                    if (null != materialized && Materialized.LoadingState.ERROR == materialized._loadingState.get())
                        materialized = null;
                    if (null == materialized && !forWrite)
                        materialized = _map.get(makeKey(null));
                    if (null != materialized && Materialized.LoadingState.ERROR == materialized._loadingState.get())
                        materialized = null;
                }

                if (null != materialized)
                {
                    boolean replace = false;
                    for (Invalidator i : materialized._invalidators)
                    {
                        CacheCheck cc = i.checkValid(materialized._created);
                        if (cc != CacheCheck.OK)
                            replace = true;
                    }
                    if (replace)
                        materialized = null;
                }
            }

            if (null == materialized)
            {
                materialized = createMaterialized(txCacheKey);
                if (hasLock)
                    _map.put(materialized._cacheKey, materialized);
            }

            return materialized;
        }
        finally
        {
            if (hasLock)
                materializeLock.unlock();
        }
    }

    private Materialized getMaterializedAndLoad(SQLFragment selectQuery)
    {
        Materialized materialized = getMaterialized(false);

        if (materialized.load(selectQuery))
            return materialized;

        // If there was a problem (but no thrown exception), try one more time from scratch;
        materialized = createMaterialized(materialized._cacheKey);
        if (materialized.load(selectQuery))
            return materialized;

        // load() shouldn't get here.  Materialized is not shared, so there should be no way to get a timeout.
        throw new IllegalStateException("Failed to create materialized table");
    }

    protected Materialized createMaterialized(String txCacheKey)
    {
        DbSchema temp = DbSchema.getTemp();
        String name = _prefix + "_" + GUID.makeHash();
        Materialized materialized = new Materialized(this, name, txCacheKey, HeartBeat.currentTimeMillis(), new SQLFragment().appendDottedIdentifiers(temp.getSqlDialect().quoteIdentifier(temp.getName()), temp.getSqlDialect().quoteIdentifier(name)));
        initMaterialized(materialized);
        return materialized;
    }

    protected void initMaterialized(Materialized materialized)
    {
        materialized.addMaxTimeToCache(_maxTimeToCache);
        materialized.addUpToDateQuery(_uptodateQuery);
        materialized.addInvalidator(_supplier);
        if (_unlogged)
            materialized.addInvalidator(UnloggedTableGeneration::current);
        materialized.reset();
    }

    /**
     *  To be consistent with CacheManager maxTimeToCache==0 means UNLIMITED, so we use maxTimeToCache==-1 to mean no caching, just materialize and return
     *
     *  NOTE: the uptodate query should be very fast WRT the select query, the caller should use "uncache" as the primary means of making
     *  sure the materialized table is kept consistent.
     *
     *  If you are not putting your MQH in a Cache, you may want to do
     *    CacheManager.addListener(mqh);
     *
     *  that will hook up your MQH to the global cache clear event
     */
    public static class Builder implements org.labkey.api.data.Builder<MaterializedQueryHelper>
    {
        protected final String _prefix;
        protected final DbScope _scope;
        protected final SQLFragment _select;

        protected boolean _unlogged = false;
        protected long _max = CacheManager.UNLIMITED;
        protected SQLFragment _uptodate = null;
        protected Supplier<String> _supplier = null;
        protected Collection<Index> _indexes = new ArrayList<>();
        protected Collection<Index> _deferredIndexes = new ArrayList<>();
        protected TraceLabel _traceLabel = null;

        public Builder(String prefix, DbScope scope, SQLFragment select)
        {
            _prefix = prefix;
            _scope = scope;
            _select = select;
        }

        /**
         * Request that the materialized table be created UNLOGGED, skipping WAL when populating and indexing it.
         * Honored only on PostgreSQL.
         */
        public Builder unlogged(boolean b)
        {
            _unlogged = b;
            return this;
        }

        public Builder upToDateSql(SQLFragment uptodate)
        {
            _uptodate = uptodate;
            return this;
        }

        public Builder maxTimeToCache(long max)
        {
            _max = max;
            return this;
        }

        public Builder addInvalidCheck(Supplier<String> supplier)
        {
            _supplier = supplier;
            return this;
        }

        /** Index built before the table is published, for anything a reader or the incremental maintenance SQL cannot go without. */
        public Builder addIndex(Index index)
        {
            _indexes.add(index);
            return this;
        }

        /** Index built after the table is published to readers; a failure is logged and the table serves without it. */
        public Builder addDeferredIndex(Index index)
        {
            _deferredIndexes.add(index);
            return this;
        }

        public Builder traceLabel(@NotNull TraceLabel traceLabel)
        {
            _traceLabel = traceLabel;
            return this;
        }

        @Override
        public MaterializedQueryHelper build()
        {
            return new MaterializedQueryHelper(_prefix, _scope, _select, _uptodate, _supplier, _indexes, _deferredIndexes, _max, _unlogged, _traceLabel);
        }
    }

    @TestWhen(BVT)
    public static class TestCase extends Assert
    {
        @Before
        public void setup()
        {
            DbSchema temp = DbSchema.getTemp();
            temp.dropTableIfExists("MQH_TESTCASE");
            new SqlExecutor(temp).execute(SQLFragment.unsafe("CREATE TABLE temp.MQH_TESTCASE (x INT)"));
        }

        @After
        public void cleanup()
        {
            DbSchema temp = DbSchema.getTemp();
            new SqlExecutor(temp).execute(SQLFragment.unsafe("DROP TABLE temp.MQH_TESTCASE"));
        }

        @Test
        public void testSimple()
        {
            DbSchema temp = DbSchema.getTemp();
            DbScope s = temp.getScope();
            SQLFragment select = SQLFragment.unsafe("SELECT * FROM temp.MQH_TESTCASE");
            SQLFragment uptodate = SQLFragment.unsafe("SELECT COALESCE(CAST(SUM(x) AS VARCHAR(40)),'-') FROM temp.MQH_TESTCASE");
            try (MaterializedQueryHelper mqh = new Builder("test", s, select).upToDateSql(uptodate).build())
            {
                SQLFragment emptyA = mqh.getFromSql("_");
                SQLFragment emptyB = mqh.getFromSql("_");
                assertEquals(emptyA,emptyB);
                new SqlExecutor(temp).execute(SQLFragment.unsafe("INSERT INTO temp.MQH_TESTCASE (x) VALUES (1)"));
                SQLFragment one = mqh.getFromSql("_");
                assertNotEquals(emptyA, one);
            }
        }

        @Test
        public void testThreads() throws Exception
        {
            final AtomicReference<Exception> error = new AtomicReference<>();
            final AtomicInteger queries = new AtomicInteger();
            final long stop = System.currentTimeMillis() + 5000;
            final Random r = new Random();

            DbSchema temp = DbSchema.getTemp();
            DbScope s = temp.getScope();
            SQLFragment select = SQLFragment.unsafe("SELECT x, x*x as y FROM temp.MQH_TESTCASE");
            SQLFragment uptodate = SQLFragment.unsafe("SELECT COALESCE(CAST(SUM(x) AS VARCHAR(40)),'-') FROM temp.MQH_TESTCASE");
            try (final MaterializedQueryHelper mqh = new Builder("test", s, select).upToDateSql(uptodate).build())
            {
                Runnable inserter = () ->
                {
                    try
                    {
                        while (System.currentTimeMillis() < stop)
                        {
                            new SqlExecutor(temp).execute(SQLFragment.unsafe("INSERT INTO temp.MQH_TESTCASE (x) VALUES (").appendValue(r.nextInt()%1000).unsafeAppend(")"));
                            queries.incrementAndGet();
                            try { Thread.sleep(100); } catch (InterruptedException x) {/* */}
                        }
                    }
                    catch (Exception x)
                    {
                        error.set(x);
                    }
                };
                Runnable reader = () ->
                {
                    try
                    {
                        while (System.currentTimeMillis() < stop)
                        {
                            new SqlSelector(temp, SQLFragment.unsafe("SELECT * FROM ").append(mqh.getFromSql("_"))).getMapCollection();
                            queries.incrementAndGet();
                        }
                    }
                    catch (Exception x)
                    {
                        error.set(x);
                    }
                };

                List<Thread> list = new ArrayList<>();
                _run(list, inserter);
                for (int i=1 ; i<3 ; i++)
                    _run(list, reader);
                _join(list);
                Exception x = error.get();
                if (null != x)
                    throw x;
            }
        }

        private void _run(List<Thread> list, Runnable r)
        {
            Thread t = new Thread(r);
            list.add(t);
            t.start();
        }
        private void _join(List<Thread> list)
        {
            list.forEach((t) -> {try{t.join();}catch(InterruptedException x){/* */}});
        }

        @Test
        public void testPeekValidNonDestructive()
        {
            // Arrange: supplier starts at "A", reset stores "A"
            AtomicReference<String> supplierValue = new AtomicReference<>("A");
            SupplierInvalidator inv = new SupplierInvalidator(supplierValue::get);
            inv.stillValid(0); // seed the stored snapshot to "A"

            // Verify valid when unchanged
            assertTrue("peekValid should return true when supplier unchanged", inv.peekValid());
            assertTrue("peekValid(long) should return true when supplier unchanged", inv.peekValid(0));

            // Change supplier without calling stillValid
            supplierValue.set("B");

            // peekValid should detect the change
            assertFalse("peekValid should return false after supplier changes", inv.peekValid());
            assertFalse("peekValid(long) should return false after supplier changes", inv.peekValid(0));

            // Critically: calling peekValid must NOT have consumed the invalidation.
            // stillValid should still return false (snapshot is still "A", supplier is "B").
            assertFalse("stillValid must still return false after peekValid — invalidation was not consumed", inv.stillValid(0));
        }

        @Test
        public void testNeedsSynchronousWorkNonDestructive()
        {
            DbSchema temp = DbSchema.getTemp();
            DbScope s = temp.getScope();
            AtomicReference<String> supplierValue = new AtomicReference<>("v1");
            SQLFragment select = SQLFragment.unsafe("SELECT * FROM temp.MQH_TESTCASE");

            try (MaterializedQueryHelper mqh = new Builder("test", s, select)
                    .addInvalidCheck(supplierValue::get)
                    .build())
            {
                // Materialize once so m is LOADED and snapshot is "v1"
                mqh.getFromSql("_");

                Materialized m = mqh._map.get(mqh.makeKey(null));
                assertNotNull(m);
                assertFalse("should not need synchronous work right after materialization", m.needsSynchronousWork());

                // Invalidate by changing the supplier
                supplierValue.set("v2");
                assertTrue("should need synchronous work after supplier changes", m.needsSynchronousWork());

                // Call needsSynchronousWork a second time — must still report stale (state was not consumed)
                assertTrue("needsSynchronousWork must remain true; state must not have been consumed", m.needsSynchronousWork());

                // Consuming the state via getFromSql triggers a rebuild; afterwards no synchronous work needed
                mqh.getFromSql("_");
                Materialized m2 = mqh._map.get(mqh.makeKey(null));
                assertNotNull(m2);
                assertFalse("no synchronous work needed after rebuild", m2.needsSynchronousWork());
            }
        }

        @Test
        public void testUnloggedReset()
        {
            DbSchema temp = DbSchema.getTemp();
            DbScope s = temp.getScope();
            Assume.assumeTrue("UNLOGGED is only supported on PostgreSQL", s.getSqlDialect().isPostgreSQL());
            new SqlExecutor(temp).execute(SQLFragment.unsafe("INSERT INTO temp.MQH_TESTCASE (x) VALUES (1)"));
            SQLFragment select = SQLFragment.unsafe("SELECT * FROM temp.MQH_TESTCASE");

            try (MaterializedQueryHelper mqh = new Builder("test", s, select).unlogged(true).build())
            {
                SQLFragment before = mqh.getFromSql(null);
                UnloggedTableGeneration.checkForTest();
                assertEquals("An intact marker must keep the table", before, mqh.tryGetFromSqlIfLoaded(null));

                // Empty the table and the marker as a failover or crash recovery would
                new SqlExecutor(temp).execute(SQLFragment.unsafe("TRUNCATE ").append(before));
                UnloggedTableGeneration.simulateResetForTest();

                assertNull("A reset table must not be served", mqh.tryGetFromSqlIfLoaded(null));
                SQLFragment after = mqh.getFromSql(null);
                assertNotEquals("A reset table must be rebuilt into a new table", before, after);
                assertEquals(Integer.valueOf(1), new SqlSelector(temp, SQLFragment.unsafe("SELECT COUNT(*) FROM ").append(after)).getObject(Integer.class));
            }
        }

        @Test
        public void testUnloggedMarkerDropped()
        {
            DbSchema temp = DbSchema.getTemp();
            Assume.assumeTrue("UNLOGGED is only supported on PostgreSQL", temp.getSqlDialect().isPostgreSQL());

            UnloggedTableGeneration.checkForTest();
            String before = UnloggedTableGeneration.markerNameForTest();
            assertNotNull("The initial check must create a marker", before);
            long generation = Long.parseLong(UnloggedTableGeneration.current());

            new SqlExecutor(temp).execute(SQLFragment.unsafe("DROP TABLE temp.").appendIdentifier(before));
            UnloggedTableGeneration.checkForTest();

            assertTrue("A dropped marker must bump the generation", Long.parseLong(UnloggedTableGeneration.current()) > generation);
            String after = UnloggedTableGeneration.markerNameForTest();
            assertNotEquals("A dropped marker must be replaced under a new name", before, after);
            assertEquals(Integer.valueOf(1), new SqlSelector(temp, SQLFragment.unsafe("SELECT COUNT(*) FROM temp.").appendIdentifier(after)).getObject(Integer.class));
        }
    }
}
