/*
 * Copyright (c) 2014-2026 LabKey Corporation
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

package org.labkey.api.data.queryprofiler;

import datadog.trace.api.interceptor.MutableSpan;
import io.opentracing.util.GlobalTracer;
import org.apache.commons.collections4.map.AbstractReferenceMap.ReferenceStrength;
import org.apache.commons.collections4.map.ReferenceMap;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.data.Container;
import org.labkey.api.data.CoreSchema;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.DbScope;
import org.labkey.api.data.QueryLogging;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.TSVWriter;
import org.labkey.api.data.dialect.SqlDialect.ExecutionPlanType;
import org.labkey.api.miniprofiler.MiniProfiler;
import org.labkey.api.query.QueryService;
import org.labkey.api.security.User;
import org.labkey.api.util.ContextListener;
import org.labkey.api.util.DOM;
import org.labkey.api.util.DateUtil;
import org.labkey.api.util.Formats;
import org.labkey.api.util.HashHelpers;
import org.labkey.api.util.HtmlString;
import org.labkey.api.util.LinkBuilder;
import org.labkey.api.util.LogPrintWriter;
import org.labkey.api.util.ShutdownListener;
import org.labkey.api.util.TagRecordingSpan;
import org.labkey.api.util.logging.LogHelper;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.HtmlView;
import org.labkey.api.view.HttpView;
import org.labkey.api.view.NotFoundException;
import org.labkey.api.view.ViewServlet;
import org.labkey.api.view.template.ClientDependency;

import java.io.IOException;
import java.io.PrintWriter;
import java.lang.management.ManagementFactory;
import java.lang.management.RuntimeMXBean;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.stream.Stream;

import static org.labkey.api.util.DOM.Attribute.id;
import static org.labkey.api.util.DOM.Attribute.style;
import static org.labkey.api.util.DOM.BR;
import static org.labkey.api.util.DOM.DIV;
import static org.labkey.api.util.DOM.P;
import static org.labkey.api.util.DOM.PRE;
import static org.labkey.api.util.DOM.SCRIPT;
import static org.labkey.api.util.DOM.STRONG;
import static org.labkey.api.util.DOM.TABLE;
import static org.labkey.api.util.DOM.TD;
import static org.labkey.api.util.DOM.TR;
import static org.labkey.api.util.DOM.at;
import static org.labkey.api.util.DOM.cl;

public class QueryProfiler
{
    private static final Logger LOG = LogHelper.getLogger(QueryProfiler.class, "Tracks SQL query execution and duration");
    private static final QueryProfiler INSTANCE = new QueryProfiler();

    /** Limit to the size of queries that we keep in memory */
    private static final int LONG_SQL_LIMIT = 100_000;
    /** How many queries longer than our threshold above to keep around at a time */
    private static final int MAX_LONG_SQL_QUERIES = 5;

    /** Short enough to copy and search for, long enough that queries, whose statistics are keyed by hash, won't collide */
    private static final int SQL_HASH_LENGTH = 12;

    private static final long SLOW_SQL_SPAN_TAG_MS = 1000;
    // Same hash as the Admin Console's sqlHash parameter, so a trace leads to the query's stack traces and execution plan
    private static final String SLOW_SQL_HASH_TAG = "labkey.slow_sql.hash";
    private static final String SLOW_SQL_MS_TAG = "labkey.slow_sql.ms";

    private final List<WeakReference<QueryTracker>> _longSqlTextQueries = new ArrayList<>();

    private final BlockingQueue<Query> _queue = new LinkedBlockingQueue<>(1000);
    /** Hash of SQL -> query tracking info */
    private final Map<String, QueryTracker> _queries = new ReferenceMap<>(ReferenceStrength.HARD, ReferenceStrength.WEAK);
    private final Object _lock = new Object();
    private final Collection<QueryTrackerSet> _trackerSets = new ArrayList<>();

    // All access to these guarded by LOCK
    private long _requestQueryCount;
    private long _requestQueryTime;
    private long _backgroundQueryCount;
    private long _backgroundQueryTime;
    private long _uniqueQueryCountEstimate;  // This is a ceiling; true unique count is likely less than this since we're limiting capacity
    private int _requestCountAtLastReset;
    private long _upTimeAtLastReset;
    private boolean _hasBeenReset = false;

    private final List<DatabaseQueryListener> _listeners = new CopyOnWriteArrayList<>();
    private int _droppedQueries;

    public static QueryProfiler getInstance()
    {
        return INSTANCE;
    }

    private QueryProfiler()
    {
        getTrackerSets().add(new InvocationQueryTrackerSet());

        getTrackerSets().add(new QueryTrackerSet("Total", "highest cumulative execution time", false, true, new QueryTrackerComparator()
        {
            @Override
            long getPrimaryStatisticValue(QueryTracker qt)
            {
                return qt.getCumulative();
            }

            @Override
            long getSecondaryStatisticValue(QueryTracker qt)
            {
                return qt.getCount();
            }
        }));

        getTrackerSets().add(new QueryTrackerSet("Avg", "highest average execution time", false, true, new QueryTrackerComparator()
        {
            @Override
            long getPrimaryStatisticValue(QueryTracker qt)
            {
                return qt.getAverage();
            }

            @Override
            long getSecondaryStatisticValue(QueryTracker qt)
            {
                return qt.getCumulative();
            }
        }));

        getTrackerSets().add(new QueryTrackerSet("Max", "highest maximum execution time", false, true, new QueryTrackerComparator()
        {
            @Override
            long getPrimaryStatisticValue(QueryTracker qt)
            {
                return qt.getMax();
            }

            @Override
            long getSecondaryStatisticValue(QueryTracker qt)
            {
                return qt.getCumulative();
            }
        }));

        getTrackerSets().add(new QueryTrackerSet("Last", "most recent invocation time", false, true, new QueryTrackerComparator()
        {
            @Override
            long getPrimaryStatisticValue(QueryTracker qt)
            {
                return qt.getLastInvocation();
            }

            @Override
            long getSecondaryStatisticValue(QueryTracker qt)
            {
                return qt.getCumulative();
            }

            @Override
            String getFormattedPrimaryStatistic(QueryTracker qt)
            {
                return DateUtil.formatDateTime(ContainerManager.getRoot(), new Date(getPrimaryStatisticValue(qt)));
            }
        }));

        // Not displayed, but gives new queries some time to get above one of the other thresholds. Without this,
        // the first N unique queries would dominate the statistics.
        getTrackerSets().add(new QueryTrackerSet("First", "first invocation time", true, false, new QueryTrackerComparator()
        {
            @Override
            long getPrimaryStatisticValue(QueryTracker qt)
            {
                return qt.getFirstInvocation();
            }

            @Override
            long getSecondaryStatisticValue(QueryTracker qt)
            {
                return 0;   // Don't care about secondary sort -- we don't display this anyway
            }
        }));

        initializeCounters();
        QueryProfilerThread thread = new QueryProfilerThread();
        // It's a daemon thread, but shutdown listener ensures orderly shutdown and logs query stats at shutdown
        ContextListener.addShutdownListener(thread);

        thread.start();
    }

    public void addListener(DatabaseQueryListener listener)
    {
        _listeners.add(listener);
    }

    public void removeListener(DatabaseQueryListener listener)
    {
        _listeners.remove(listener);
    }

    @NotNull
    public Query preTrack(@Nullable DbScope scope, String sql, @Nullable List<Object> parameters,
                          @Nullable StackTraceElement[] stackTrace, boolean requestThread)
    {
        // Don't block if queue is full
        Query query = new Query(scope, sql, parameters, -1, stackTrace, requestThread);
        if (!_queue.offer(query))
        {
            _droppedQueries++;
        }
        return query;
    }

    @NotNull
    public Query track(@Nullable DbScope scope, String sql, @Nullable List<Object> parameters, long elapsed,
          @Nullable StackTraceElement[] stackTrace, boolean requestThread, QueryLogging queryLogging)
    {
        if (null == stackTrace)
            stackTrace = MiniProfiler.getTroubleshootingStackTrace();

        for (DatabaseQueryListener listener : _listeners)
        {
            if (listener.matches(scope, sql, queryLogging))
            {
                listener.queryInvoked(scope, sql,
                        (User) QueryService.get().getEnvironment(QueryService.Environment.USER),
                        (Container)QueryService.get().getEnvironment(QueryService.Environment.CONTAINER), queryLogging);
            }
        }

        MiniProfiler.addQuery(elapsed, sql, stackTrace);

        Query query = new Query(scope, sql, parameters, elapsed, stackTrace, requestThread);
        // dd-trace's spans are MutableSpans, which can report the slowest statement tagged so far
        if (elapsed >= SLOW_SQL_SPAN_TAG_MS && GlobalTracer.get().activeSpan() instanceof MutableSpan span)
            tagActiveSpan(span, query);

        // Don't block if queue is full
        if (!_queue.offer(query))
        {
            _droppedQueries++;
        }
        return query;
    }

    /** Hash that identifies this SQL's statistics, given the SQL as executed */
    public static String getSqlHash(String originalSql)
    {
        return hashSql(new Query(null, originalSql, null, 0, null, false).getSql());
    }

    // Expects SQL from Query.getSql(), which has generated names removed
    private static String hashSql(String sql)
    {
        return HashHelpers.hash(sql).substring(0, SQL_HASH_LENGTH);
    }

    // The driver opens and closes the JDBC span itself, so the enclosing span carries the slowest statement's hash instead
    private static void tagActiveSpan(MutableSpan span, Query query)
    {
        if (span.getTag(SLOW_SQL_MS_TAG) instanceof Number prior && prior.longValue() >= query.getElapsed())
            return;

        span.setTag(SLOW_SQL_HASH_TAG, hashSql(query.getSql()));
        span.setTag(SLOW_SQL_MS_TAG, query.getElapsed());
    }

    public void resetAllStatistics()
    {
        synchronized (_lock)
        {
            for (QueryTrackerSet set : getTrackerSets())
                set.clear();

            _queries.clear();
            _longSqlTextQueries.clear();

            initializeCounters();

            _hasBeenReset = true;
        }
    }

    private void initializeCounters()
    {
        synchronized (_lock)
        {
            _requestQueryCount = 0;
            _requestQueryTime = 0;
            _backgroundQueryCount = 0;
            _backgroundQueryTime = 0;
            _uniqueQueryCountEstimate = 0;
            _requestCountAtLastReset = ViewServlet.getRequestCount();

            RuntimeMXBean runtimeBean = ManagementFactory.getRuntimeMXBean();
            if (runtimeBean != null)
                _upTimeAtLastReset = runtimeBean.getUptime();
        }
    }

    private class ReportView extends HttpView<Object>
    {
        private final String _statName;
        private final HtmlString _buttons;
        private final ActionURLFactory _captionURLFactory;
        private final ActionURLFactory _stackTraceURLFactory;

        private ReportView(String statName, HtmlString buttons, ActionURLFactory captionURLFactory, ActionURLFactory stackTraceURLFactory)
        {
            _statName = statName;
            _buttons = buttons;
            _captionURLFactory = captionURLFactory;
            _stackTraceURLFactory = stackTraceURLFactory;
        }

        @Override
        protected void renderInternal(Object model, PrintWriter out)
        {
            for (QueryTrackerSet set : getTrackerSets())
            {
                if (set.getCaption().equals(_statName))
                {
                    // Don't update anything while we're rendering the report or vice versa. DOM elements render lazily,
                    // so they must be written while holding the lock.
                    synchronized (_lock)
                    {
                        DOM.createHtmlFragment(out,
                            renderSummary(),
                            BR(), BR(),
                            TABLE(TR(TD("Unique queries with the " + set.getDescription() + " (top " + Formats.commaf0.format(set.size()) + "):"))),
                            BR(),
                            renderGrid(set)
                        );
                    }

                    return;
                }
            }

            DIV(cl("labkey-error"), "Error: Query statistic \"" + _statName + "\" does not exist").appendTo(out);
        }

        private DOM.Renderable renderSummary()
        {
            int requests = ViewServlet.getRequestCount() - _requestCountAtLastReset;
            RuntimeMXBean runtimeBean = ManagementFactory.getRuntimeMXBean();
            List<DOM.Renderable> elapsedTime = List.of();

            if (runtimeBean != null)
            {
                long upTime = runtimeBean.getUptime() - _upTimeAtLastReset;
                upTime = upTime - (upTime % 1000);
                elapsedTime = statistic(_hasBeenReset ? "Elapsed Time Since Last Reset" : "Server Uptime", DateUtil.formatDuration(upTime));
            }

            return TABLE(
                TR(TD(at().colspan(5), _buttons)),

                sectionHeader("Queries Executed Within HTTP Requests"),
                TR(
                    statistic("Query Count", Formats.commaf0.format(_requestQueryCount)),
                    spacer(),
                    statistic("Query Time", Formats.commaf0.format(_requestQueryTime))
                ),
                TR(
                    statistic("Queries per Request", Formats.f1.format((double) _requestQueryCount / requests)),
                    spacer(),
                    statistic("Query Time per Request", Formats.f1.format((double) _requestQueryTime / requests))
                ),
                TR(
                    statistic(_hasBeenReset ? "Request Count Since Last Reset" : "Request Count", Formats.commaf0.format(requests)),
                    TD(at().colspan(3))
                ),
                sectionFooter(),

                sectionHeader("Queries Executed Within Background Threads"),
                TR(
                    statistic("Query Count", Formats.commaf0.format(_backgroundQueryCount)),
                    spacer(),
                    statistic("Query Time", Formats.commaf0.format(_backgroundQueryTime))
                ),
                sectionFooter(),
                TR(TD(at().colspan(5), HtmlString.NBSP)),

                TR(
                    statistic("Total Unique Queries" + (_uniqueQueryCountEstimate > QueryTrackerSet.STANDARD_LIMIT ? " (Estimate)" : ""), Formats.commaf0.format(_uniqueQueryCountEstimate)),
                    spacer(),
                    elapsedTime
                ),
                TR(statistic("Dropped Due to Throttling", Formats.commaf0.format(_droppedQueries)))
            );
        }

        private DOM.Renderable sectionHeader(String title)
        {
            return TR(TD(at(style, "border-top:1px solid;text-align:center").colspan(5), title));
        }

        private DOM.Renderable sectionFooter()
        {
            return TR(TD(at(style, "border-top:1px solid").colspan(5), HtmlString.NBSP));
        }

        private DOM.Renderable spacer()
        {
            return TD(at(style, "width:10px"), HtmlString.NBSP);
        }

        private List<DOM.Renderable> statistic(String label, String value)
        {
            return List.of(
                TD(label + ":"),
                TD(at(style, "text-align:right"), value)
            );
        }

        private DOM.Renderable renderGrid(QueryTrackerSet set)
        {
            List<DOM.Renderable> rows = new ArrayList<>();

            for (QueryTracker tracker : set.descendingSet())
                rows.add(tracker.renderRow(rows.size() % 2 == 0 ? "labkey-row" : "labkey-alternate-row", _stackTraceURLFactory));

            return TABLE(cl("labkey-data-region-legacy", "labkey-show-borders", "labkey-data-region-header-lock"),
                QueryTracker.renderRowHeader(set, _captionURLFactory),
                rows
            );
        }
    }

    public HttpView<?> getReportView(String statName, HtmlString buttons, ActionURLFactory captionURLFactory, ActionURLFactory stackTraceURLFactory)
    {
        return new ReportView(statName, buttons, captionURLFactory, stackTraceURLFactory);
    }

    public HttpView<?> getStackTraceView(final String sqlHash, final ActionURLFactory executeFactory)
    {
        // Don't update anything while we're rendering the report or vice versa
        synchronized (_lock)
        {
            QueryTracker tracker = _queries.get(sqlHash);

            if (null == tracker)
            {
                return new HtmlView(DIV(cl("labkey-error"), "Error: That query no longer exists"));
            }

            HttpView<?> result = new HtmlView(DIV(
                TABLE(
                    at(style, "width: 100%"),
                    TR(
                        TD(at(style, "white-space: nowrap; width: 50%;"), STRONG("SQL" + (tracker.isTruncated() ? " (truncated)" : ""))),
                        TD(at(style, "white-space: nowrap; width: 50%;"), STRONG("SQL With Parameters" + (tracker.isTruncated() ? " (truncated)" : "")))
                    ),
                    TR(
                        TD(copyToClipboardLink("copyToClipboardNoParams", "sqlNoParams")),
                        TD(copyToClipboardLink("copyToClipboardWithParams", "sqlWithParams"))
                    ),
                    TR(
                        TD(at(id, "sqlNoParams"), HtmlString.of(tracker.getSql(), true)),
                        TD(at(id, "sqlWithParams"), HtmlString.of(tracker.getSqlAndParameters(), true))
                    )
                ),

                SCRIPT(HtmlString.unsafe("new Clipboard('#copyToClipboardNoParams');new Clipboard('#copyToClipboardWithParams');")),
                BR(),
                Arrays.stream(ExecutionPlanType.values()).
                    map(type -> {
                        String unavailableReason = tracker.getExecutionPlanUnavailableReason(type);
                        if (null != unavailableReason)
                            return DIV(cl("text-muted"), type.getDescription() + " isn't available. " + unavailableReason);

                        return DIV(
                            LinkBuilder.labkeyLink("Show " + type.getDescription(),
                                executeFactory.getActionURL(tracker.getHash()).addParameter("type", type.name())).build(),
                            ExecutionPlanType.Actual == type ? DIV(LinkBuilder.labkeyLink("Log " + type.getDescription() + " to primary site log",
                                executeFactory.getActionURL(tracker.getHash()).addParameter("type", type.name()).addParameter("log", true)).build()) : null
                        );
                    }),
                BR(),
                tracker.renderStackTraces()
            ));
            result.addClientDependencies(Set.of(ClientDependency.fromPath("internal/clipboard/clipboard-1.5.9.min.js")));
            return result;
        }
    }

    private LinkBuilder.Link copyToClipboardLink(String linkId, String targetId)
    {
        return LinkBuilder.labkeyLink("copy to clipboard").
            onClick("return false;").
            id(linkId).
            attributes(Collections.singletonMap("data-clipboard-target", "#" + targetId)).
            build();
    }

    public HttpView<?> getExecutionPlanView(String sqlHash, ExecutionPlanType type, boolean log)
    {
        SQLFragment sql;
        String sqlWithParameters;
        DbScope scope;

        // Don't update anything while we're gathering the SQL and parameters
        synchronized (_lock)
        {
            QueryTracker tracker = _queries.get(sqlHash);

            if (null == tracker)
                return new HtmlView(P(cl("labkey-error"), "Error: That query no longer exists"));

            String unavailableReason = tracker.getExecutionPlanUnavailableReason(type);
            if (null != unavailableReason)
                throw new NotFoundException("Can't show the \"" + type.name() + "\" execution plan for this query. " + unavailableReason);

            scope = tracker.getScope();

            if (null == scope)
                throw new IllegalStateException("Scope should not be null");

            sql = tracker.getSQLFragment();
            sqlWithParameters = tracker.getSqlAndParameters() + "\n";
        }

        Collection<String> executionPlan = scope.getSqlDialect().getExecutionPlan(scope, sql, type);
        String fullPlan = StringUtils.join(executionPlan, "\n");
        final HttpView<?> view;

        if (log)
        {
            // The log option is useful for retrieving actual timing information about very long-running queries when
            // proxy timeouts prevent viewing the plan via the web page
            LOG.info("An administrator initiated the logging of this query execution plan with actual timing:\n{}{}", sqlWithParameters, fullPlan);
            view = new HtmlView(HtmlString.of("Execution plan with actual timing was logged to the primary site log file"));
        }
        else
        {
            view = new HtmlView(
                DIV(
                    DIV(copyToClipboardLink("copyToClipboard", "executionPlan")),
                    PRE(at(id, "executionPlan"), sqlWithParameters, "\n\n", fullPlan),
                    SCRIPT(HtmlString.unsafe("new Clipboard('#copyToClipboard');"))
                )
            );
            view.addClientDependencies(Set.of(ClientDependency.fromPath("internal/clipboard/clipboard-1.5.9.min.js")));
        }

        return view;
    }

    public Collection<QueryTrackerSet> getTrackerSets()
    {
        return _trackerSets;
    }

    Stream<QueryTrackerSet> getDisplayedTrackerSets()
    {
        return _trackerSets.stream().filter(QueryTrackerSet::shouldDisplay);
    }

    public static class QueryStatTsvWriter extends TSVWriter
    {
        @Override
        protected int write()
        {
            QueryTrackerSet export = new InvocationQueryTrackerSet() {
                @Override
                protected int getLimit()
                {
                    return Integer.MAX_VALUE;
                }
            };

            // Don't update anything while we're rendering the report or vice versa
            synchronized (getInstance()._lock)
            {
                getInstance().getDisplayedTrackerSets().forEach(export::addAll);

                long upTime = 0;
                RuntimeMXBean runtimeBean = ManagementFactory.getRuntimeMXBean();
                if (runtimeBean != null)
                {
                    upTime = runtimeBean.getUptime() - getInstance()._upTimeAtLastReset;
                    upTime = upTime - (upTime % 1000);
                }
                _pw.printf("#Summary - unique queries: %,d, elapsed time: %s\n", getInstance()._uniqueQueryCountEstimate, DateUtil.formatDuration(upTime));

                int requests = ViewServlet.getRequestCount() - getInstance()._requestCountAtLastReset;
                _pw.printf("#HTTP Requests - query count: %,d, query time (ms): %,d, request count: %d\n", getInstance()._requestQueryCount, getInstance()._requestQueryTime, requests);
                _pw.printf("#Background Threads - query count: %,d, query time (ms): %,d\n", getInstance()._backgroundQueryCount, getInstance()._backgroundQueryTime);

                QueryTracker.exportRowHeader(_pw);

                for (QueryTracker tracker : export.descendingSet())
                    tracker.exportRow(this);
            }

            return export.size();
        }
    }

    private class QueryProfilerThread extends Thread implements ShutdownListener
    {
        private QueryProfilerThread()
        {
            setDaemon(true);
            setName(QueryProfilerThread.class.getSimpleName());
        }

        @Override
        public void run()
        {
            try
            {
                while (!interrupted())
                {
                    Query query = _queue.take();

                    boolean preTrack = query.getElapsed() < 0;

                    // Don't update or add while we're rendering the report or vice versa
                    synchronized (_lock)
                    {
                        if (query.isRequestThread())
                        {
                            if (preTrack)
                            {
                                _requestQueryCount++;
                            }
                            else
                            {
                                _requestQueryTime += query.getElapsed();
                            }
                        }
                        else
                        {
                            if (preTrack)
                            {
                                _backgroundQueryCount++;
                            }
                            else
                            {
                                _backgroundQueryTime += query.getElapsed();
                            }
                        }

                        String sql = query.getSql();
                        String hash = hashSql(sql);
                        QueryTracker tracker = _queries.get(hash);

                        if (null == tracker)
                        {
                            tracker = new QueryTracker(query.getScope(), sql, hash, query.getElapsed(), query.getStackTrace(), query.getNormalizationReason(), query.isTruncated());
                            if (sql.length() > LONG_SQL_LIMIT)
                            {
                                manageLongSql(tracker);
                            }

                            // First instance of this query, so always save its parameters
                            tracker.setParameters(query.getParameters());

                            _uniqueQueryCountEstimate++;

                            for (QueryTrackerSet set : getTrackerSets())
                                set.add(tracker);

                            _queries.put(hash, tracker);
                        }
                        else if (!preTrack)
                        {
                            for (QueryTrackerSet set : getTrackerSets())
                                set.beforeUpdate(tracker);

                            tracker.addInvocation(query.getElapsed(), query.getStackTrace());

                            for (QueryTrackerSet set : getTrackerSets())
                                set.update(tracker);

                            // Save the parameters of the longest running query
                            if (tracker.getMax() == query.getElapsed())
                                tracker.setParameters(query.getParameters());
                        }
                    }
                }
            }
            catch (InterruptedException e)
            {
                LOG.debug("{} is terminating due to interruption", getClass().getSimpleName());
            }
        }

        private void manageLongSql(QueryTracker tracker)
        {
            synchronized (_lock)
            {
                while (_longSqlTextQueries.size() >= MAX_LONG_SQL_QUERIES)
                {
                    WeakReference<QueryTracker> ref = _longSqlTextQueries.removeFirst();
                    QueryTracker oldTracker = ref.get();
                    if (oldTracker != null)
                    {
                        oldTracker.truncate(LONG_SQL_LIMIT);
                    }
                }
                _longSqlTextQueries.add(new WeakReference<>(tracker));
            }
        }

        // stupid tomcat won't let me construct one of these at shutdown, so stash one statically
        private final QueryStatTsvWriter shutdownWriter = new QueryStatTsvWriter();

        @Override
        public void shutdownPre()
        {
            interrupt();
        }

        @Override
        public void shutdownStarted()
        {
            Logger logger = LogManager.getLogger(QueryProfilerThread.class);

            if (null != logger)
            {
//                LOG.info("Starting to log statistics for queries prior to web application shut down");
//                LoggerContext ctx = (LoggerContext) LogManager.getContext(false);
//                Configuration config = ctx.getConfiguration();
//                Appender appender = config.getAppender("QUERY_STATS");
//                if (null != appender && appender instanceof RollingFileAppender)
//                    ((RollingFileAppender)appender).rollOver();
//                else
//                    LOG.warn("Could not rollover the query stats tsv file--there was no appender named QUERY_STATS, or it is not a RollingFileAppender.");

                try (PrintWriter logWriter = new LogPrintWriter(logger, Level.INFO))
                {
                    shutdownWriter.write(logWriter);
                }
                catch (IOException e)
                {
                    LOG.error("Exception writing query stats", e);
                }
                LOG.info("Completed logging statistics for queries prior to web application shut down");
            }
        }
    }

    // Static class since we use this in a couple places
    private static class InvocationQueryTrackerSet extends QueryTrackerSet
    {
        InvocationQueryTrackerSet()
        {
            super("Count", "highest number of invocations", false, true, new QueryTrackerComparator()
            {
                @Override
                long getPrimaryStatisticValue(QueryTracker qt)
                {
                    return qt.getCount();
                }

                @Override
                long getSecondaryStatisticValue(QueryTracker qt)
                {
                    return qt.getCumulative();
                }
            });
        }
    }

    public interface ActionURLFactory
    {
        ActionURL getActionURL(String name);
    }

    public static class TestCase extends Assert
    {
        @Test
        public void testSlowestStatementTagsSpan()
        {
            Map<String, Object> tags = new HashMap<>();
            MutableSpan span = TagRecordingSpan.create(tags);

            Query slow = Query.TestCase.query("SELECT * FROM core.containers", 2000);
            tagActiveSpan(span, slow);
            tagActiveSpan(span, Query.TestCase.query("SELECT 1", 1500));
            tagActiveSpan(span, Query.TestCase.query("SELECT 2", 2000));
            assertEquals(Map.of(SLOW_SQL_HASH_TAG, hashSql(slow.getSql()), SLOW_SQL_MS_TAG, 2000L), tags);

            Query slower = Query.TestCase.query("SELECT 3", 2500);
            tagActiveSpan(span, slower);
            assertEquals(Map.of(SLOW_SQL_HASH_TAG, hashSql(slower.getSql()), SLOW_SQL_MS_TAG, 2500L), tags);
        }

        @Test
        public void testHashSql()
        {
            assertEquals("42364a017b73", hashSql("SELECT 1"));
        }

        private static String marker(String text)
        {
            return "<div class=\"text-muted\"><em>[ " + text + " ]</em></div>";
        }

        @Test
        public void testAbbreviateSql()
        {
            String atLimit = "x".repeat(QueryTracker.GRID_SQL_LIMIT);
            assertEquals(atLimit, QueryTracker.abbreviateSql(atLimit, false).toString());

            String start = "a".repeat(QueryTracker.GRID_SQL_EXCERPT_LENGTH);
            String end = "z".repeat(QueryTracker.GRID_SQL_EXCERPT_LENGTH);
            String distantBreakStart = "a".repeat(600) + "\n" + "a".repeat(149);
            String distantBreakEnd = "z".repeat(149) + "\n" + "z".repeat(600);
            String htmlStart = "<b>" + start.substring(3);
            String htmlEnd = end.substring(3) + "<b>";
            String middle = "m".repeat(8_500);
            String omitted = marker("8,500 of 10,000 characters omitted (85%)");

            record Case(String sql, boolean truncated, String expected) {}

            for (Case c : List.of(
                new Case(start + middle + end, false, start + omitted + end),
                // Excerpts shrink to the nearest line break
                new Case(start.substring(10) + "\n" + middle + "\n" + end.substring(10), false,
                    start.substring(10) + marker("8,502 of 9,982 characters omitted (85%), about 2 lines") + end.substring(10)),
                // Line breaks too far from the cut are ignored
                new Case(distantBreakStart + middle + distantBreakEnd, false,
                    HtmlString.of(distantBreakStart, true) + omitted + HtmlString.of(distantBreakEnd, true)),
                new Case(htmlStart + middle + htmlEnd, false, HtmlString.of(htmlStart) + omitted + HtmlString.of(htmlEnd)),
                new Case(start + middle + end, true,
                    start + omitted + end + marker("SQL truncated at 10,000 characters; the end was not kept"))))
            {
                assertEquals(c.expected(), QueryTracker.abbreviateSql(c.sql(), c.truncated()).toString());
            }
        }

        @Test
        public void testHashIgnoresGeneratedNames()
        {
            Map<String, Object> first = new HashMap<>();
            Map<String, Object> second = new HashMap<>();
            tagActiveSpan(TagRecordingSpan.create(first), Query.TestCase.query("SELECT * FROM temp.tt_lsids$0123456789abcdef0123456789abcdef", 2000));
            tagActiveSpan(TagRecordingSpan.create(second), Query.TestCase.query("SELECT * FROM temp.tt_lsids$fedcba9876543210fedcba9876543210", 2000));
            assertEquals(first.get(SLOW_SQL_HASH_TAG), second.get(SLOW_SQL_HASH_TAG));
            assertEquals(first.get(SLOW_SQL_HASH_TAG), getSqlHash("SELECT * FROM temp.tt_lsids$00112233445566778899aabbccddeeff"));
        }
    }

    /** Headers and rows are built separately, so verify that they line up. Formatting dates requires a running server. */
    public static class ColumnTestCase extends Assert
    {
        private static final String HASH = "0123456789ab";

        private static QueryTracker createTracker(String sql)
        {
            QueryTracker tracker = new QueryTracker(null, sql, HASH, 5, MiniProfiler.NO_STACK_TRACE_AVAILABLE, null, false);
            tracker.addInvocation(5, MiniProfiler.NO_STACK_TRACE_AVAILABLE);
            return tracker;
        }

        @Test
        public void testExportColumns() throws IOException
        {
            String sql = "SELECT 1";
            StringBuilder tsv = new StringBuilder();

            try (QueryStatTsvWriter writer = new QueryStatTsvWriter())
            {
                writer.prepare(tsv);
                QueryTracker.exportRowHeader(writer.getPrintWriter());
                createTracker(sql).exportRow(writer);
            }

            String[] lines = tsv.toString().split("\n");
            assertEquals(2, lines.length);
            List<String> header = List.of(lines[0].split("\t"));
            List<String> row = List.of(lines[1].split("\t"));

            assertEquals(header.size(), row.size());
            assertEquals(HASH, row.get(header.indexOf("Hash")));
            assertEquals(sql, row.get(header.indexOf("SQL")));
        }

        private static List<String> getCells(DOM.Renderable row)
        {
            return Arrays.stream(DOM.createHtml(row).toString().split("<td")).skip(1).toList();
        }

        @Test
        public void testGridColumns()
        {
            String sql = "SELECT '<script>'";
            ActionURLFactory factory = name -> new ActionURL("test", "link", ContainerManager.getRoot()).addParameter("name", name);
            List<String> header = getCells(QueryTracker.renderRowHeader(null, factory));
            List<String> row = getCells(createTracker(sql).renderRow("labkey-row", factory));

            assertEquals(header.size(), row.size());
            // The last two columns
            assertTrue(header.get(header.size() - 2).contains(">Hash<"));
            assertTrue(header.getLast().contains(">SQL<"));

            String hashCell = row.get(row.size() - 2);
            assertTrue(hashCell, hashCell.contains("name=" + HASH + "\">" + HASH + "</a>"));
            assertTrue(row.getLast(), row.getLast().contains(">" + HtmlString.of(sql) + "<"));
        }
    }

    public static class ExecutionPlanUnavailableTestCase extends Assert
    {
        private static final String UPDATE = "UPDATE core.containers SET Name = ?";

        private static @Nullable String reason(@Nullable DbScope scope, String sql, @Nullable String normalizationReason, boolean truncated, ExecutionPlanType type)
        {
            return new QueryTracker(scope, sql, "hash", 0, "", normalizationReason, truncated).getExecutionPlanUnavailableReason(type);
        }

        private static void assertStartsWith(String expectedPrefix, @Nullable String actual)
        {
            assertNotNull(actual);
            assertTrue(actual, actual.startsWith(expectedPrefix));
        }

        @Test
        public void testReasonPrecedence()
        {
            DbScope scope = CoreSchema.getInstance().getScope();

            for (ExecutionPlanType type : ExecutionPlanType.values())
            {
                // Each case also has every later problem, so a reason checked out of order shows up as the wrong message
                assertStartsWith("It isn't a SQL statement run against a database connection", reason(null, UPDATE, "Normalized", true, type));
                assertStartsWith("Its SQL was truncated", reason(scope, UPDATE, "Normalized", true, type));
                assertEquals("Normalized", reason(scope, UPDATE, "Normalized", false, type));

                if (scope.getSqlDialect().canShowExecutionPlan(type))
                    assertNull(reason(scope, "SELECT * FROM core.containers", null, false, type));
            }

            if (scope.getSqlDialect().canShowExecutionPlan(ExecutionPlanType.Actual))
                assertStartsWith("It's not a SELECT (it starts with UPDATE)", reason(scope, UPDATE, null, false, ExecutionPlanType.Actual));
            if (scope.getSqlDialect().canShowExecutionPlan(ExecutionPlanType.Estimated))
                assertNull(reason(scope, UPDATE, null, false, ExecutionPlanType.Estimated));
        }
    }
}
