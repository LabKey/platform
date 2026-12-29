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
package org.labkey.search.model;

import com.google.common.collect.ImmutableMap;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.SegmentInfos;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.SearcherFactory;
import org.apache.lucene.search.SearcherManager;
import org.apache.lucene.store.AlreadyClosedException;
import org.apache.lucene.store.Directory;
import org.labkey.api.search.SearchService;
import org.labkey.api.usageMetrics.SimpleMetricsService;
import org.labkey.api.util.ConfigurationException;
import org.labkey.api.util.ExceptionUtil;
import org.labkey.search.SearchMetricArea;
import org.quartz.DateBuilder;
import org.quartz.Job;
import org.quartz.JobBuilder;
import org.quartz.JobDetail;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.SimpleScheduleBuilder;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.TriggerKey;
import org.quartz.impl.StdSchedulerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * User: adam
 * Date: Apr 18, 2010
 * Time: 9:08:19 AM
 */

// Adds synchronization for writing, in addition to searching synchronization provided by IndexManager
class WritableIndexManagerImpl extends IndexManager implements WritableIndexManager
{
    private static final Logger _log = LogManager.getLogger(WritableIndexManagerImpl.class);
    private static final AtomicInteger _maybeRefreshRequests = new AtomicInteger();

    private final Object _writerLock = new Object();
    private final IndexWriter _iw;

    private boolean _closed = false;

    // For manual testing only: set via the debugger to make every index() call throw this exception
    static volatile RuntimeException _testIndexFailure = null;

    static
    {
        // Never ever cache queries, #26416
        IndexSearcher.setDefaultQueryCache(null);
    }

    static WritableIndexManager get(Path indexPath, Analyzer analyzer) throws IOException
    {
        SearcherFactory factory = new SearcherFactory()
        {
            @Override
            public IndexSearcher newSearcher(IndexReader reader, IndexReader previousReader) throws IOException
            {
                // TODO: Warm the new searcher before returning
                return super.newSearcher(reader, previousReader);
            }
        };

        Directory directory = openDirectory(indexPath);
        IndexWriter iw = null;

        try
        {
            // Consider: wrap analyzer with LimitTokenCountAnalyzer to limit indexed content?
            // Lucene's 16 MB default flushes many small segments during bulk reindexing, and merging them costs nearly as much CPU as indexing
            iw = new IndexWriter(directory, new IndexWriterConfig(analyzer).setRAMBufferSizeMB(64));
        }
        finally
        {
            if (null == iw)
                directory.close();
        }

        WritableIndexManagerImpl impl = new WritableIndexManagerImpl(iw, factory, directory);
        MaybeRefreshJob.initializeTimer();

        return impl;
    }

    /**
     * Open a Lucene Directory of the appropriate type. By default, we use the standard Lucene factory method, FSDirectory.open(),
     * but an administrator can override this default and select a specific Directory type (MMapDirectory, SimpleFSDirectory,
     * NIOFSDirectory) instead.
     * @param path The path in the file system to store the index
     * @return The opened Directory implementation
     */
    static Directory openDirectory(Path path) throws IOException
    {
        return LuceneSearchServiceImpl.getDirectoryType().open(path);
    }

    private WritableIndexManagerImpl(IndexWriter iw, SearcherFactory factory, Directory directory) throws IOException
    {
        super(new SearcherManager(iw, factory), directory);
        _iw = iw;
    }

    IndexWriter getIndexWriter()
    {
        // This can happen in a race between the indexing thread and an admin changing the search configuration. We
        // use our own exception here (instead of the standard IndexWriter AlreadyClosedException) to distinguish an
        // explicit IndexManager close by our code from an unexpected IndexWriter.close().
        if (_closed)
            throw new IndexManagerClosedException();

        return _iw;
    }


    @Override
    public void index(String id, Document doc) throws IOException
    {
        RuntimeException testFailure = _testIndexFailure;
        if (testFailure != null)
            throw testFailure;

        synchronized (_writerLock)
        {
            IndexWriter iw = getIndexWriter();
            // A major failure, such as in a background merge, closes the writer on its own
            if (!iw.isOpen())
                throw new AlreadyClosedException("this IndexWriter is closed", iw.getTragicException());
            Term idTerm = new Term(LuceneSearchServiceImpl.FIELD_NAME.uniqueId.toString(), id);
            try
            {
                iw.updateDocument(idTerm, doc);
            }
            catch (IllegalArgumentException e)
            {
                // Lucene skips the delete when the new version fails, so remove the old one rather than leave stale content searchable
                iw.deleteDocuments(idTerm);
                throw e;
            }
            maybeRefresh(); // Make this document immediately available for searching (i.e., near-real-time searching), see #39330
        }
    }


    @Override
    public void deleteDocument(String id)
    {
        deleteDocuments(List.of(id));
    }

    @Override
    public void deleteDocuments(Collection<String> ids)
    {
        String currentId = null;
        try
        {
            synchronized (_writerLock)
            {
                IndexWriter iw = getIndexWriter();
                for (var id : ids)
                {
                    currentId = id;
                    iw.deleteDocuments(new Term(LuceneSearchServiceImpl.FIELD_NAME.uniqueId.toString(), id));
                }
                maybeRefresh();
            }
        }
        catch (IndexManagerClosedException x)
        {
            // Happens when an admin switches the index configuration, e.g., setting a new path to the index files.
            // We've swapped in the new IndexManager, but the indexing thread still holds an old (closed) IndexManager.
            // The document is not marked as indexed so it'll get reindexed... plus we're switching index directories
            // anyway, so everything's getting reindexed anyway.
        }
        catch (AlreadyClosedException e)
        {
            if (isDiskFull(e))
            {
                throw new ConfigurationException("Unable to write to search index, Disk is full", e);
            }
            else
            {
                _log.error("Indexing error deleting {} indexer is already closed", StringUtils.trimToEmpty(currentId), e);
                SimpleMetricsService.get().increment(SearchMetricArea.DELETE, "IndexAlreadyClosed");
            }
        }
        catch (Throwable e)
        {
            _log.error("Indexing error deleting {}", StringUtils.trimToEmpty(currentId), e);
            ExceptionUtil.logExceptionToMothership(null, e);
        }
    }

    @Override
    public void deleteQuery(Query query) throws IOException
    {
        try
        {
            synchronized (_writerLock)
            {
                IndexWriter w = getIndexWriter();
                w.deleteDocuments(query);
                maybeRefresh();
            }
        }
        catch (AlreadyClosedException e)
        {
            if (isDiskFull(e))
            {
                throw new ConfigurationException("Unable to write to search index, Disk is full", e);
            }
            else
                throw e;
        }
        catch (IndexManagerClosedException e)
        {
            // Configuration was changed
        }
    }

    static boolean isDiskFull(AlreadyClosedException e)
    {
        return e.getCause() instanceof IOException && "No space left on device".equalsIgnoreCase(e.getCause().getMessage());
    }

    @Override
    public void close() throws IOException
    {
        synchronized (_writerLock)
        {
            _closed = true;
            _iw.close();
            _manager.close();
            _directory.close();
        }
    }

    // If this throws then re-initialize the index manager
    @Override
    public void commit()
    {
        synchronized (_writerLock)
        {
            IndexWriter iw = getIndexWriter();

            try
            {
                iw.commit();
                _manager.maybeRefreshBlocking();

                // Forced repro for GitHub Issue 959: Fallback when indexing hits IO problems. Retained for debugging purposes.
//                boolean b = false;
//                if (b)
//                {
//                    throw new FileNotFoundException("fake");
//                }
            }
            catch (IOException e)
            {
                // Index is unwritable. Wrap in a ConfigurationException to notify admins
                throw new ConfigurationException("Unable to write to Full-Text search index: " + e.getMessage(), e);
            }
            catch (OutOfMemoryError e)
            {
                // JavaDoc strongly recommends closing the IndexWriter on OOM
                try
                {
                    try
                    {
                        iw.close();
                    }
                    catch (IOException e1)
                    {
                        // Log it and try again (per Lucene JavaDoc)
                        ExceptionUtil.logExceptionToMothership(null, e1);

                        try
                        {
                            iw.close();
                        }
                        catch (IOException e2)
                        {
                            ExceptionUtil.logExceptionToMothership(null, e2);
                        }
                    }
                }
                finally
                {
                    try
                    {
                        _directory.close();
                    }
                    catch (IOException e1)
                    {
                        ExceptionUtil.logExceptionToMothership(null, e1);
                    }
                    finally
                    {
                        throw e;
                    }
                }
            }
        }
    }


    @Override
    public Map<String, String> getIndexFormatProperties()
    {
        try
        {
            SegmentInfos segmentInfos = SegmentInfos.readLatestCommit(_directory);
            return ImmutableMap.of(
                "Index created major version", Integer.toString(segmentInfos.getIndexCreatedVersionMajor()),
                "Minimum segment version", segmentInfos.getMinSegmentLuceneVersion().toString(),
                "Latest commit version", segmentInfos.getCommitLuceneVersion().toString()
            );
        }
        catch (Exception e)
        {
            return Collections.singletonMap("Format", "Unknown");
        }
    }

    @Override
    public Directory getCurrentDirectory()
    {
        return getIndexWriter().getDirectory();
    }

    @Override
    public boolean isReal()
    {
        return true;
    }

    @Override
    public boolean isClosed()
    {
        return _closed;
    }

    private void maybeRefresh()
    {
        _maybeRefreshRequests.incrementAndGet();
    }

    public static class MaybeRefreshJob implements Job
    {
        private static final int MAYBE_REFRESH_SECONDS = 5;
        private static final TriggerKey TRIGGER_KEY = new TriggerKey(MaybeRefreshJob.class.getName());

        private static void initializeTimer()
        {
            try
            {
                Scheduler scheduler = StdSchedulerFactory.getDefaultScheduler();

                // Clear previous job, if present
                if (scheduler.checkExists(TRIGGER_KEY))
                    scheduler.unscheduleJob(TRIGGER_KEY);

                // Configure quartz Trigger
                Trigger trigger = TriggerBuilder.newTrigger()
                    .withSchedule(SimpleScheduleBuilder.repeatSecondlyForever(MAYBE_REFRESH_SECONDS))
                    .startAt(DateBuilder.futureDate(MAYBE_REFRESH_SECONDS, DateBuilder.IntervalUnit.SECOND))
                    .build();

                // Quartz Job that executes maybe refresh
                JobDetail job = JobBuilder.newJob(MaybeRefreshJob.class).build();

                // Schedule trigger to execute the maybe refresh job on the configured schedule
                scheduler.scheduleJob(job, trigger);
            }
            catch (SchedulerException e)
            {
                throw new RuntimeException("Failed to schedule maybeRefresh job", e);
            }
        }

        @Override
        public void execute(JobExecutionContext context) throws JobExecutionException
        {
            try
            {
                int requests = _maybeRefreshRequests.getAndSet(0);
                if (requests > 0)
                {
                    Objects.requireNonNull(SearchService.get()).refreshNow();
                }
            }
            catch (Exception e)
            {
                throw new JobExecutionException(e);
            }
        }
    }

    @Override
    public void refreshNow() throws IOException
    {
        _manager.maybeRefresh();
    }
}
