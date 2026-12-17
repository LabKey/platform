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
import org.labkey.api.cache.Cache;
import org.labkey.api.cache.CacheManager;
import org.labkey.api.security.AuthenticationProvider.FailureReason;
import org.labkey.api.util.logging.LogHelper;

import java.util.ArrayList;
import java.util.List;

import static org.labkey.api.security.AuthenticationManager.AUTH_LOGGING_THROTTLE_TTL;

/**
 * Logs failed login attempts as key=value lines. Logs the first failure per client address and reason in each window,
 * then a count of the rest when the next window opens.
 */
public class LoginFailureLogger
{
    private static final Logger LOG = LogHelper.getLogger(LoginFailureLogger.class, "Failed login attempts, summarized per client address and reason");
    private static final Cache<String, Window> WINDOWS = CacheManager.getCache(String.class, 1000, CacheManager.HOUR, "Login failure log windows");

    public static void log(@Nullable String clientIp, @NotNull FailureReason reason, @Nullable String user)
    {
        Window window = WINDOWS.get(clientIp + "|" + reason.name(), null, (_, _) -> new Window());
        window.record(clientIp, reason, user, System.currentTimeMillis()).forEach(LOG::warn);
    }

    static class Window
    {
        private long _start = -1;
        private int _suppressed = 0;

        synchronized List<String> record(@Nullable String clientIp, @NotNull FailureReason reason, @Nullable String user, long now)
        {
            List<String> lines = new ArrayList<>(2);

            if (_start >= 0 && now - _start < AUTH_LOGGING_THROTTLE_TTL)
            {
                _suppressed++;
                return lines;
            }

            if (_suppressed > 0)
                lines.add("Failed logins: reason=" + reason.name() + " clientIp=" + clientIp + " count=" + _suppressed + " windowMinutes=" + ((now - _start) / 60_000));

            lines.add("Failed login: reason=" + reason.name() + " clientIp=" + clientIp + " user=\"" + user + "\" message=\"" + reason.getMessage() + "\"");
            _start = now;
            _suppressed = 0;

            return lines;
        }
    }

    public static class TestCase extends Assert
    {
        @Test
        public void testWindow()
        {
            Window window = new Window();
            String ip = "10.0.0.1";
            FailureReason reason = FailureReason.badApiKey;

            List<String> first = window.record(ip, reason, "Unknown user", 0);
            assertEquals(1, first.size());
            assertTrue(first.getFirst(), first.getFirst().startsWith("Failed login: reason=badApiKey clientIp=" + ip));

            for (int i = 1; i <= 5; i++)
                assertEquals("attempt " + i, List.of(), window.record(ip, reason, "Unknown user", i * 1000L));

            List<String> next = window.record(ip, reason, "Unknown user", AUTH_LOGGING_THROTTLE_TTL);
            assertEquals(2, next.size());
            assertEquals("Failed logins: reason=badApiKey clientIp=" + ip + " count=5 windowMinutes=" + AUTH_LOGGING_THROTTLE_TTL / 60_000, next.getFirst());

            // A quiet window logs no summary
            List<String> later = window.record(ip, reason, "Unknown user", 3 * AUTH_LOGGING_THROTTLE_TTL);
            assertEquals(1, later.size());
        }
    }
}
