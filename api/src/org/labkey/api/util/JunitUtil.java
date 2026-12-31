/*
 * Copyright (c) 2004-2026 Fred Hutchinson Cancer Research Center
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

import org.apache.commons.lang3.StringUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.AssumptionViolatedException;
import org.junit.function.ThrowingRunnable;
import org.labkey.api.collections.CaseInsensitiveHashMap;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.DbScope;
import org.labkey.api.module.Module;
import org.labkey.api.security.AuthenticationManager;
import org.labkey.api.settings.AppProps;
import org.w3c.dom.Node;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedList;
import java.util.Map;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;


public class JunitUtil
{
    public static String getAttributeValue(Node elem, String attr)
    {
        Node node = elem.getAttributes().getNamedItem(attr);
        if (null == node)
            return null;
        return node.getNodeValue();
    }

    /**
     * Returns the container called "_junit" to be used by test cases.
     */
    public static Path getTestContainerPath()
    {
        return ContainerManager.getSharedContainer().getParsedPath().append("_junit", true);
    }

    public static Container getTestContainer()
    {
        return ContainerManager.ensureContainer(getTestContainerPath(), TestContext.get().getUser());
    }

    public static void deleteTestContainer()
    {
        Container junit = ContainerManager.getForPath(getTestContainerPath());

        // Could be null, if junit tests have never been run before
        if (null != junit)
            ContainerManager.deleteAll(junit, TestContext.get().getUser());
    }

    /** Deletes the projects that exist, including any left by an interrupted run */
    public static void deleteProjects(Collection<String> names)
    {
        for (String name : names)
        {
            Container project = ContainerManager.getForPath(name);
            if (null != project)
                ContainerManager.deleteAll(project, TestContext.get().getUser());
        }
    }

    /**
     * Simulate race conditions by invoking a runnable in parallel on the specified number of threads (using a CyclicBarrier
     * to synchronize the start of execution) and waiting until all runnables complete, and then repeating that process for
     * the specified number of races. When all races are complete, shutdown the thread pool and wait for termination.
     *
     * @param runnable Task to run
     * @param threads Number of threads to use in parallel during each race
     * @param races Number of successive races to invoke
     * @param timeoutSeconds Maximum allowed timeout while awaiting termination
     */
    public static void createRaces(final Runnable runnable, final int threads, final int races, final int timeoutSeconds) throws Throwable
    {
        final CyclicBarrier barrier = new CyclicBarrier(threads);
        final AtomicInteger iterations = new AtomicInteger(0);
        final AtomicBoolean failFast = new AtomicBoolean(false);

        Runnable runnableWrapper = () -> {
            for (int i = 0; i < races; i++)
            {
                try
                {
                    if (failFast.get())
                        return;

                    barrier.await();
                }
                catch (InterruptedException | BrokenBarrierException e)
                {
                    return;
                }

                try
                {
                    runnable.run();
                }
                catch (Throwable t)
                {
                    // Game over if any runnable throws... shut everybody down, otherwise the other threads will hang
                    // waiting for a barrier condition that can never be met.
                    failFast.set(true);
                    barrier.reset();
                    throw t;
                }

                iterations.incrementAndGet();
            }
        };

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        Collection<Future<?>> futures = new LinkedList<>();

        for (int i = 0; i < threads; i++)
            futures.add(pool.submit(runnableWrapper));

        pool.shutdown();
        pool.awaitTermination(timeoutSeconds, TimeUnit.SECONDS);

        for (Future<?> future : futures)
        {
            try
            {
                if (future.isDone())
                    future.get();
                else
                    future.cancel(true);
            }
            catch (ExecutionException e)
            {
                throw e.getCause();
            }
        }

        final int expected = threads * races;

        if (iterations.intValue() != expected)
            throw new IllegalStateException("Did not execute runnable the expected number of times: " + iterations + " vs. " + expected);
    }

    /**
     * Runs body on a new thread that carries the caller's TestContext, waits up to a minute for it, and rethrows
     * whatever it threw. Use it for work that must not share the test thread's connection, transaction, or request state.
     */
    public static void runOnNewThread(String threadName, ThrowingRunnable body) throws Exception
    {
        TestContext context = TestContext.get();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread thread = new Thread(() -> {
            try
            {
                if (context != null)
                    TestContext.setTestContext(context.getRequest(), context.getUser());
                body.run();
            }
            catch (Throwable t)
            {
                failure.set(t);
            }
            finally
            {
                DbScope.finishedWithThread();
            }
        }, threadName);

        thread.start();
        thread.join(60_000);
        Assert.assertFalse("Thread '" + threadName + "' didn't exit", thread.isAlive());

        switch (failure.get())
        {
            case null -> {}
            case Error e -> throw e;
            case Exception e -> throw e;
            default -> throw new RuntimeException(failure.get());
        }
    }

    /** True if t or anything in its cause chain matches */
    public static boolean hasCause(@Nullable Throwable t, Predicate<Throwable> match)
    {
        for (; t != null; t = ExceptionUtil.getCause(t))
            if (match.test(t))
                return true;
        return false;
    }

    /** Skips the test unless the JVM runs with -ea, for tests of code that only runs inside an assert */
    public static void assumeAssertionsEnabled()
    {
        boolean enabled = false;
        //noinspection AssertWithSideEffects,ConstantValue
        assert enabled = true;
        Assume.assumeTrue("Requires assertions to be enabled (-ea)", enabled);
    }

    public interface Restorer extends AutoCloseable
    {
        @Override
        void close();
    }

    /**
     * Allows guest access until close(), for tests that act as the guest. New installs disallow it, which deactivates
     * the guest. Use with try-with-resources.
     */
    public static Restorer allowGuestAccess()
    {
        if (AuthenticationManager.isGuestAccessAllowed())
            return () -> {};

        AuthenticationManager.saveAuthSetting(TestContext.get().getUser(), AuthenticationManager.ALLOW_GUEST_ACCESS_KEY, true);
        return () -> AuthenticationManager.saveAuthSetting(TestContext.get().getUser(), AuthenticationManager.ALLOW_GUEST_ACCESS_KEY, false);
    }


    private static final java.nio.file.Path SAMPLE_DATA_PATH = Paths.get("test", "sampledata");
    private static final Object MAP_LOCK = new Object();

    private static Map<String, File> _sampleDataDirectories = null;

    /**
     * Retrieves sample data files from the specified module or, if no module is specified, the testAutomation data
     * directory. Similar to TestFileUtils.getSampleData() used in Selenium tests.
     *
     * @param module Module that contains the sample data. If null, testAutomation repository will be searched.
     * @param relativePath e.g. "lists/ListDemo.lists.zip" or "OConnor_Test.folder.zip"
     * @return File object to the specified file or directory, if it exists on this server.
     * @throws AssertionError in dev mode if file is not found.
     * @throws org.junit.AssumptionViolatedException in production mode if file is not found.
     */
    public static @NotNull File getSampleData(@Nullable Module module, String relativePath) throws IOException
    {
        String projectRoot = AppProps.getInstance().getProjectRoot();

        if (AppProps.getInstance().isDevMode())
            Assert.assertNotNull("Project root not found. Can't load sample data.", projectRoot);
        else
            Assume.assumeNotNull("Project root not found. Skipping test in production mode.", projectRoot);

        final File sampleDataDir;

        if (null == module)
        {
            sampleDataDir = new File(projectRoot, "server/testAutomation/data");
        }
        else
        {
            String sourcePath = StringUtils.trimToNull(module.getSourcePath());

            if (null != sourcePath)
            {
                sampleDataDir = new File(sourcePath, "test/sampledata");
            }
            else
            {
                // Modules might have null sourcePath on TeamCity, so crawl for test/sampledata directories and populate
                // a map the first time, then stash the map for future lookups.
                // Convert to a Path since this is the root for the FileLike so asking for its name returns an empty string
                String name = module.getExplodedFileLike().toNioPathForRead().getFileName().toString();

                synchronized (MAP_LOCK)
                {
                    if (null == _sampleDataDirectories)
                    {
                        Map<String, File> map = new CaseInsensitiveHashMap<>();

                        java.nio.file.Path modulesDir = Paths.get("server", "modules");
                        java.nio.file.Path path = Paths.get(projectRoot).resolve(modulesDir);
                        if (Files.exists(path))
                        {
                            try (Stream<java.nio.file.Path> pathStream = Files.walk(path, 2))
                            {
                                pathStream
                                    .filter(Files::isDirectory)
                                    .map(p -> p.resolve(SAMPLE_DATA_PATH))
                                    .filter(Files::isDirectory)
                                    .forEach(p -> map.put(p.getName(p.getNameCount() - 3).toString(), p.toFile()));

                                _sampleDataDirectories = Collections.unmodifiableMap(map);
                            }
                        }
                        else
                        {
                            // No 'server/modules' directory
                            _sampleDataDirectories = Collections.emptyMap();
                        }
                    }

                    sampleDataDir = _sampleDataDirectories.get(name);
                }
            }
        }

        String message;

        if (sampleDataDir != null)
        {
            File file = FileUtil.appendPath(sampleDataDir, Path.parse(relativePath));
            if (file.exists())
                return file;

            message = "No sample data found at [" + file.getAbsolutePath() + "].";
        }
        else
        {
            message = "No sample data found at [" + relativePath + "].";
        }

        if (module != null)
        {
            if (sampleDataDir == null || !sampleDataDir.exists())
            {
                Assume.assumeTrue("Module source not present for [" + module.getName() + "] module.",
                    !StringUtils.isBlank(module.getSourcePath()) && new File(module.getSourcePath()).exists());

                message = "Sample data directory not found for [" + module.getName() + "] module.";
            }
        }

        if (AppProps.getInstance().isDevMode())
        {
            throw new AssertionError(message);
        }
        else
        {
            throw new AssumptionViolatedException(message + " Skipping test in production mode.");
        }
    }

    /**
     * Gets `DbScope.getDbScopesToTest()`, structured for use with `@RunWith(Parameterized.class)`.<br>
     * Tests using these parameters should also be annotated with `@TestWhen(TestWhen.When.DBSCOPE)` to ensure they run
     * in suites that configure external data sources on TeamCity.
     *
     * <pre>{@code
     *     @TestWhen(TestWhen.When.DBSCOPE)
     *     @RunWith(Parameterized.class)
     *     public static class DbScopeTestCase
     *     {
     *         @Parameterized.Parameters(name = "{1}")
     *         public static Collection<Object[]> schemas()
     *         {
     *             return JunitUtil.getDbScopesTestParameters();
     *         }
     *
     *         private final DbScope scope;
     *
     *         public DbScopeTestCase(DbScope scope, String displayName)
     *         {
     *             this.scope = scope;
     *         }
     *
     *         // @Test cases will me multiplied across all found db scopes
     *     }
     * }</pre>
     */
    public static Collection<Object[]> getDbScopesTestParameters(Function<DbScope, Boolean> filter)
    {
        return DbScope.getDbScopesToTest().stream()
                .filter(filter::apply)
                .map(scope -> new Object[]{scope, scope.getSqlDialect().getClass().getSimpleName()})
                .toList();
    }

    public static Collection<Object[]> getDbScopesTestParameters()
    {
        return getDbScopesTestParameters(_ -> true);
    }
}
