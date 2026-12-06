/*
 * Copyright (c) 2009-2026 LabKey Corporation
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

package org.labkey.core.junit;

import junit.framework.TestCase;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;
import org.junit.runner.Description;
import org.junit.runner.JUnitCore;
import org.junit.runner.Request;
import org.junit.runner.Result;
import org.junit.runner.Runner;
import org.junit.runner.manipulation.Filter;
import org.junit.runner.manipulation.NoTestsRemainException;
import org.junit.runner.notification.Failure;
import org.junit.runner.notification.RunListener;
import org.labkey.api.util.CPUTimer;
import org.labkey.api.util.StringUtilsLabKey;
import org.labkey.api.util.TestContext;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/*
* User: adam
* Date: Jul 5, 2009
* Time: 10:54:59 AM
*/
public class JunitRunner
{
    private static final Logger LOG = LogManager.getLogger(JunitRunner.class);

    public static class RunnerResult
    {
        Result junitResult = new Result();
        ArrayList<CPUTimer> perfResults;
        Map<Description, List<CPUTimer>> individualPerfResults;
    }

    /** @return null if clazz has no test named method */
    static @Nullable RunnerResult run(Class<?> clazz, String method)
    {
        Runner runner = Request.aClass(clazz).getRunner();
        try
        {
            methodFilter(method).apply(runner);
        }
        catch (NoTestsRemainException e)
        {
            return null;
        }
        return run(Request.runner(runner));
    }

    // A bare method name also matches every Parameterized invocation ("method[0]", "method[1]", ...); Request.method() needs the full invocation name
    private static Filter methodFilter(String method)
    {
        return new Filter()
        {
            @Override
            public boolean shouldRun(Description description)
            {
                if (description.isTest())
                {
                    String name = description.getMethodName();
                    return name != null && (name.equals(method) || name.startsWith(method + "["));
                }
                return description.getChildren().stream().anyMatch(this::shouldRun);
            }

            @Override
            public String describe()
            {
                return "Method " + method;
            }
        };
    }

    static RunnerResult run(Class<?> clazz)
    {
        assert !TestCase.class.isAssignableFrom(clazz) : clazz + " is not a TestCase";
        Request request = Request.classes(clazz);
        return run(request);
    }

    private static RunnerResult run(Request request)
    {
        Runner runner = request.getRunner();
        Description desc = runner.getDescription();
        ArrayList<Description> children = desc.getChildren();
        String description = children.stream()
            .map(Description::toString)
            .collect(Collectors.joining(", "));

        try
        {
            LOG.info("Starting suite: {} ({})", description, StringUtilsLabKey.pluralize(desc.testCount(), "test"));

            ArrayList<CPUTimer> allTimers = new ArrayList<>();
            Map<Description, ArrayList<CPUTimer>> testTimers = new LinkedHashMap<>();

            JUnitCore core = new JUnitCore();
            core.addListener(new RunListener() {
                @Override
                public void testStarted(Description description)
                {
                    LOG.debug("Starting test: {}", description);
                    TestContext.get().clearPerfResults();
                }

                @Override
                public void testFinished(Description description)
                {
                    LOG.debug("Finished test: {}", description);
                    ArrayList<CPUTimer> timers = TestContext.get().getPerfResults();
                    testTimers.put(description, timers);
                    allTimers.addAll(timers);
                }

                @Override
                public void testFailure(Failure failure)
                {
                    Throwable t = failure.getException();
                    LOG.error("Test failed: {}:\n{}", failure.getDescription(), JunitController.renderTrace(t));
                }
            });
            Result result = core.run(request);

            RunnerResult r = new RunnerResult();
            r.junitResult = result;
            r.perfResults = allTimers;
            if (r.junitResult.wasSuccessful())
                r.perfResults = allTimers;
            return r;
        }
        finally
        {
            // Mockito keeps the last mock invocation, and its arguments, in a ThreadLocal on this long-lived request thread
            Mockito.reset();
            TestContext.get().clearPerfResults();
            LOG.info("Completed suite: {}", description);
        }
    }
}
