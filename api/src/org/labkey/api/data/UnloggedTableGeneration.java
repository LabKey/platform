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

import org.apache.commons.lang3.exception.ExceptionUtils;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;
import org.labkey.api.action.SpringActionController;
import org.labkey.api.cache.CacheManager;
import org.labkey.api.cache.Throttle;
import org.labkey.api.data.dialect.SqlDialect;
import org.labkey.api.util.GUID;
import org.labkey.api.util.HeartBeat;
import org.labkey.api.util.logging.LogHelper;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

/**
 * GH Issue 1698: Detects PostgreSQL emptying UNLOGGED tables, which it does on standby promotion (failover, switchover)
 * and crash recovery. A one-row UNLOGGED marker temp table specific to this Tomcat startup is reset along with them,
 * so a missing row bumps the generation.
 */
public class UnloggedTableGeneration
{
    private static final Logger LOG = LogHelper.getLogger(UnloggedTableGeneration.class, "Detects resets of UNLOGGED materialized tables");
    private static final long CHECK_INTERVAL = TimeUnit.SECONDS.toMillis(5);
    // Held for the life of the server so TempTableTracker drops the marker only at shutdown
    private static final Object MARKER_REF = new Object();
    // A failed check is retried on the next read, so an outage would otherwise warn on every read
    private static final Throttle<String> CHECK_FAILURE_THROTTLE = new Throttle<>(String.class, "UNLOGGED reset check failures", 100, CacheManager.HOUR,
            failure -> LOG.warn("Failed to check for a reset of UNLOGGED tables ({}). Further failures of this kind log at DEBUG for an hour.", failure));

    private static final AtomicLong _generation = new AtomicLong();
    private static final Lock _checkLock = new ReentrantLock();
    private static volatile long _lastCheck = 0;
    private static volatile @Nullable String _markerName = null;

    private UnloggedTableGeneration()
    {
    }

    /**
     * The current generation, checking the marker first if the last check is stale. Cheap enough to call on every read.
     * Checks run only from these calls, never on a timer, so a server that never reads an UNLOGGED table never queries the marker.
     */
    public static String current()
    {
        if (HeartBeat.currentTimeMillis() - _lastCheck > CHECK_INTERVAL)
        {
            // Block rather than skip: a reader returning the old generation mid-check could reuse an emptied table
            _checkLock.lock();
            try
            {
                if (HeartBeat.currentTimeMillis() - _lastCheck > CHECK_INTERVAL)
                    check();
            }
            finally
            {
                _checkLock.unlock();
            }
        }
        return String.valueOf(_generation.get());
    }

    static void checkForTest()
    {
        _checkLock.lock();
        try
        {
            check();
        }
        finally
        {
            _checkLock.unlock();
        }
    }

    static @Nullable String markerNameForTest()
    {
        return _markerName;
    }

    /**
     * Empties the marker as a reset would and checks it immediately. Callers must empty their own UNLOGGED tables.
     * Invalidates every UNLOGGED materialized table on the server, not just the caller's.
     */
    public static void simulateResetForTest()
    {
        current();
        _checkLock.lock();
        try
        {
            String markerName = _markerName;
            if (null == markerName)
                throw new IllegalStateException("No UNLOGGED marker table; the initial check failed");
            new SqlExecutor(DbScope.getLabKeyScope()).execute(SQLFragment.unsafe("TRUNCATE ").append(markerTable(markerName)));
            check();
        }
        finally
        {
            _checkLock.unlock();
        }
    }

    private static void check()
    {
        DbScope scope = DbScope.getLabKeyScope();
        // Own connection, so a caller's rollback can't undo the marker insert
        try (var ignored = SpringActionController.ignoreSqlUpdates(); Connection conn = scope.getPooledConnection())
        {
            String markerName = _markerName;
            if (null == markerName)
                createMarker(scope, conn);
            else
                verifyMarker(scope, conn, markerName);
            _lastCheck = HeartBeat.currentTimeMillis();
        }
        catch (SQLException | RuntimeException x)
        {
            // _lastCheck stays put, so the first read after an outage (e.g. a failover) checks again right away
            CHECK_FAILURE_THROTTLE.execute(failureKind(x));
            LOG.debug("Failed to check for a reset of UNLOGGED tables", x);
        }
    }

    /** Root cause class plus SQLState. Messages can embed hosts or timings, which would defeat the throttle. */
    private static String failureKind(Exception x)
    {
        Throwable t = x instanceof RuntimeSQLException rsx ? rsx.getSQLException() : x;
        SQLException sqlx = ExceptionUtils.throwableOfType(t, SQLException.class);
        Throwable root = Objects.requireNonNullElse(ExceptionUtils.getRootCause(t), t);
        return root.getClass().getSimpleName() + (null == sqlx ? "" : " " + sqlx.getSQLState());
    }

    private static void verifyMarker(DbScope scope, Connection conn, String markerName)
    {
        try
        {
            SQLFragment exists = SQLFragment.unsafe("SELECT EXISTS (SELECT 1 FROM ").append(markerTable(markerName)).unsafeAppend(")");
            // A missing marker is handled below; check() logs other failures through its throttle
            if (Boolean.TRUE.equals(new SqlSelector(scope, conn, exists).setLogLevel(Level.OFF).getObject(Boolean.class)))
                return;

            // Bump only after the repair succeeds, so a failing repair does not bump again on every retry
            new SqlExecutor(scope, conn).execute(SQLFragment.unsafe("INSERT INTO ").append(markerTable(markerName)).unsafeAppend(" (x) VALUES (1)"));
            _generation.incrementAndGet();
            LOG.info("UNLOGGED tables were reset by the database, likely a failover or crash recovery. Materialized views will rebuild.");
        }
        catch (RuntimeException x)
        {
            if (!SqlDialect.isObjectNotFoundException(x))
                throw x;

            createMarker(scope, conn);
            _generation.incrementAndGet();
            LOG.info("UNLOGGED table marker {} is missing. Materialized views will rebuild.", markerName);
        }
    }

    private static void createMarker(DbScope scope, Connection conn)
    {
        TempTableTracker.init();
        String name = "unlogged_marker_" + GUID.makeHash();
        new SqlExecutor(scope, conn).execute(SQLFragment.unsafe("CREATE UNLOGGED TABLE ").append(markerTable(name)).unsafeAppend(" AS SELECT 1 AS x"));
        TempTableTracker.track(name, MARKER_REF);
        _markerName = name;
    }

    private static SQLFragment markerTable(String name)
    {
        return new SQLFragment().appendDottedIdentifiers(DbSchema.getTemp().getName(), name);
    }
}
