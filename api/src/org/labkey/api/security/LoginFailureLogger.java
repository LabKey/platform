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
package org.labkey.api.security;

import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.cache.CacheManager;
import org.labkey.api.security.AuthenticationProvider.FailureReason;
import org.labkey.api.util.ContextListener;
import org.labkey.api.util.ShutdownListener;
import org.labkey.api.util.logging.LogHelper;

import java.util.List;
import java.util.Map;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.ConcurrentHashMap;

import static org.labkey.api.security.AuthenticationManager.AUTH_LOGGING_THROTTLE_TTL;

/**
 * Logs failed login attempts as key=value lines. Logs the first failure per client address and reason in each window,
 * then a count of the rest once the window ends.
 */
public class LoginFailureLogger
{
    private static final Logger LOG = LogHelper.getLogger(LoginFailureLogger.class, "Failed login attempts, summarized per client address and reason");
    private static final int MAX_WINDOWS = 10_000;
    private static final Map<String, Window> WINDOWS = new ConcurrentHashMap<>();

    static
    {
        Timer timer = new Timer("Login failure log flush", true);
        timer.scheduleAtFixedRate(new TimerTask()
        {
            @Override
            public void run()
            {
                flush(System.currentTimeMillis());
            }
        }, CacheManager.MINUTE, CacheManager.MINUTE);
        ContextListener.addShutdownListener(ShutdownListener.of("Login failure log", timer::cancel, () -> flush(Long.MAX_VALUE)));
    }

    /**
     * @param clientIp The connection's address, which the client can't choose
     * @param forwardedFor The X-Forwarded-For header, logged for information only since any client can set it
     */
    public static void log(@Nullable String clientIp, @Nullable String forwardedFor, @NotNull FailureReason reason, @Nullable String user)
    {
        String key = clientIp + "|" + reason.name();
        Window window = WINDOWS.get(key);

        if (null == window)
        {
            // Past the cap, log every failure rather than track more windows
            if (WINDOWS.size() >= MAX_WINDOWS)
            {
                LOG.warn(Window.failureLine(clientIp, forwardedFor, reason, user));
                return;
            }
            window = WINDOWS.computeIfAbsent(key, _ -> new Window(clientIp, reason));
        }

        window.record(forwardedFor, user, System.currentTimeMillis()).forEach(LOG::warn);
    }

    private static void flush(long now)
    {
        WINDOWS.forEach((key, window) -> {
            String summary = window.flush(now);
            if (null != summary)
                LOG.warn(summary);
            if (window.isIdle(now))
                WINDOWS.remove(key, window);
        });
    }

    static class Window
    {
        private final String _clientIp;
        private final FailureReason _reason;
        private long _start = -1;
        private int _suppressed = 0;

        Window(@Nullable String clientIp, @NotNull FailureReason reason)
        {
            _clientIp = clientIp;
            _reason = reason;
        }

        synchronized List<String> record(@Nullable String forwardedFor, @Nullable String user, long now)
        {
            if (_start >= 0 && now - _start < AUTH_LOGGING_THROTTLE_TTL)
            {
                _suppressed++;
                return List.of();
            }

            String summary = flush(now);
            _start = now;
            String line = failureLine(_clientIp, forwardedFor, _reason, user);
            return null == summary ? List.of(line) : List.of(summary, line);
        }

        /** @return The summary of an ended window's suppressed failures, or null if there's nothing to report yet */
        synchronized @Nullable String flush(long now)
        {
            if (_suppressed == 0 || now - _start < AUTH_LOGGING_THROTTLE_TTL)
                return null;

            String summary = "Failed logins: reason=" + _reason.name() + " clientIp=" + quote(_clientIp) + " count=" + _suppressed + " windowMinutes=" + AUTH_LOGGING_THROTTLE_TTL / CacheManager.MINUTE;
            _suppressed = 0;
            return summary;
        }

        synchronized boolean isIdle(long now)
        {
            return _suppressed == 0 && now - _start >= AUTH_LOGGING_THROTTLE_TTL;
        }

        static String failureLine(@Nullable String clientIp, @Nullable String forwardedFor, @NotNull FailureReason reason, @Nullable String user)
        {
            return "Failed login: reason=" + reason.name() + " clientIp=" + quote(clientIp) + (null == forwardedFor ? "" : " forwardedFor=" + quote(forwardedFor)) + " user=" + quote(user) + " message=" + quote(reason.getMessage());
        }

        // Values come from the client, so escape anything that could end the quoted field or the line
        static String quote(@Nullable String value)
        {
            if (null == value)
                return "\"\"";

            StringBuilder sb = new StringBuilder(value.length() + 2).append('"');
            for (char c : value.toCharArray())
            {
                if (c == '"' || c == '\\')
                    sb.append('\\').append(c);
                else if (Character.isISOControl(c))
                    sb.append(String.format("\\u%04x", (int) c));
                else
                    sb.append(c);
            }
            return sb.append('"').toString();
        }
    }

    public static class TestCase extends Assert
    {
        @Test
        public void testWindow()
        {
            Window window = new Window("10.0.0.1", FailureReason.badApiKey);

            List<String> first = window.record(null, "Unknown user", 0);
            assertEquals(List.of("Failed login: reason=badApiKey clientIp=\"10.0.0.1\" user=\"Unknown user\" message=\"invalid API key\""), first);

            for (int i = 1; i <= 5; i++)
                assertEquals("attempt " + i, List.of(), window.record(null, "Unknown user", i * 1000L));

            assertNull("Window still open", window.flush(AUTH_LOGGING_THROTTLE_TTL - 1));
            assertFalse(window.isIdle(AUTH_LOGGING_THROTTLE_TTL));

            String summary = "Failed logins: reason=badApiKey clientIp=\"10.0.0.1\" count=5 windowMinutes=" + AUTH_LOGGING_THROTTLE_TTL / CacheManager.MINUTE;
            assertEquals(summary, window.flush(AUTH_LOGGING_THROTTLE_TTL));
            assertNull("Already flushed", window.flush(AUTH_LOGGING_THROTTLE_TTL + 1));
            assertTrue(window.isIdle(AUTH_LOGGING_THROTTLE_TTL));

            // A failure after a quiet, flushed window logs no summary
            assertEquals(1, window.record(null, "Unknown user", 3 * AUTH_LOGGING_THROTTLE_TTL).size());

            // An unflushed window's summary comes out ahead of the next window's first line
            window.record(null, "Unknown user", 3 * AUTH_LOGGING_THROTTLE_TTL + 1);
            List<String> next = window.record(null, "Unknown user", 4 * AUTH_LOGGING_THROTTLE_TTL);
            assertEquals(2, next.size());
            assertTrue(next.getFirst(), next.getFirst().contains(" count=1 "));
        }

        @Test
        public void testQuote()
        {
            record Case(String value, String expected) {}

            for (Case c : List.of(
                new Case(null, "\"\""),
                new Case("plain@labkey.test", "\"plain@labkey.test\""),
                new Case("x\" reason=Success user=\"admin", "\"x\\\" reason=Success user=\\\"admin\""),
                new Case("a\\b", "\"a\\\\b\""),
                new Case("line\nbreak", "\"line\\u000abreak\"")))
                assertEquals(c.value(), c.expected(), Window.quote(c.value()));
        }
    }
}
