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

import org.apache.commons.lang3.Strings;
import org.apache.commons.lang3.time.DateUtils;
import org.junit.After;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.data.Container;
import org.labkey.api.data.CoreSchema;
import org.labkey.api.data.DbScope;
import org.labkey.api.data.QueryLogging;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.Table;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TableSelector;
import org.labkey.api.data.queryprofiler.QueryCounter;
import org.labkey.api.query.FieldKey;
import org.labkey.api.security.ApiKeyManager.ApiKeyAuthentication;
import org.labkey.api.security.ApiKeyManager.ApiKeyMaintenanceTask;
import org.labkey.api.security.ApiKeyManager.CreatedApiKey;
import org.labkey.api.security.AuthenticationManager.AuthenticationStatus;
import org.labkey.api.security.permissions.AbstractActionPermissionTest;
import org.labkey.api.util.GUID;
import org.labkey.api.util.JunitUtil;
import org.labkey.api.util.TestContext;
import org.labkey.api.util.UnexpectedException;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Tests that API key requests don't repeat database work, and that a cached key never outlives its row, expiration, or owner */
public class ApiKeyCacheTest extends Assert
{
    private static final int REQUESTS = 3;
    private static final int KEY_LIFETIME_SECONDS = 600;

    private final List<String> _emails = new ArrayList<>();
    // Failed API key attempts are rate limited by address
    private final String _remoteAddr = "10.0.3." + (int) (Math.random() * 256);

    @After
    public void deleteUsers()
    {
        // Deleting a user also deletes its API keys
        AbstractActionPermissionTest.cleanupUsers(_emails.toArray(String[]::new));
    }

    // Always a new user, since earlier logins by an existing one could already be throttled
    private User createUser()
    {
        // The initial display name is derived from the email and limited to 64 characters
        String email = GUID.makeGUID() + "@apikeycache.test";
        _emails.add(email);
        return AbstractActionPermissionTest.createUsers(new String[]{email}).get(email);
    }

    private static CreatedApiKey createKey(User user, int expirationSeconds)
    {
        return ApiKeyManager.get().createKeyWithRowId(user, expirationSeconds, "Created by ApiKeyCacheTest", null);
    }

    private AuthenticationStatus authenticate(String apiKey) throws Exception
    {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(_remoteAddr);
        return AuthenticationManager.authenticate(request, SecurityManager.API_KEY, apiKey, null, true).getStatus();
    }

    private static TableInfo apiKeys()
    {
        return CoreSchema.getInstance().getTableAPIKeys();
    }

    private static TableInfo usersData()
    {
        return CoreSchema.getInstance().getTableInfoUsersData();
    }

    // Excludes the throttled LastUsed update
    private static boolean isSelect(String sql)
    {
        return Strings.CI.contains(sql, "SELECT");
    }

    private static int countSelects(QueryCounter counter)
    {
        return (int) counter.getSql().stream().filter(ApiKeyCacheTest::isSelect).count();
    }

    private static int countLastLoginUpdates(QueryCounter counter)
    {
        return (int) counter.getSql().stream()
            .filter(sql -> Strings.CI.contains(sql, "UPDATE") && Strings.CI.contains(sql, "LastLogin"))
            .count();
    }

    private static Date getLastLogin(User user)
    {
        return new TableSelector(usersData(), Collections.singleton("LastLogin"), new SimpleFilter(FieldKey.fromParts("UserId"), user.getUserId()), null).getObject(Date.class);
    }

    private interface KeyRequest
    {
        void run(CreatedApiKey key) throws Exception;
    }

    @Test
    public void testRepeatedRequestsSelectKeyOnce() throws Exception
    {
        User user = createUser();
        Map<String, KeyRequest> requests = new LinkedHashMap<>();
        requests.put("lookUpApiKeyIncludingExpired", key -> assertFound(key, ApiKeyManager.get().lookUpApiKeyIncludingExpired(key.apiKey())));
        requests.put("authenticateFromApiKey", key -> assertFound(key, ApiKeyManager.get().authenticateFromApiKey(key.apiKey())));
        requests.put("authenticate", key -> assertEquals(AuthenticationStatus.Success, authenticate(key.apiKey())));

        Map<String, Integer> expected = new LinkedHashMap<>();
        Map<String, Integer> actual = new LinkedHashMap<>();
        for (Map.Entry<String, KeyRequest> request : requests.entrySet())
        {
            CreatedApiKey key = createKey(user, KEY_LIFETIME_SECONDS);
            try (QueryCounter counter = new QueryCounter(apiKeys().getName()))
            {
                for (int i = 0; i < REQUESTS; i++)
                    request.getValue().run(key);
                expected.put(request.getKey(), 1);
                actual.put(request.getKey(), countSelects(counter));
            }
        }

        assertEquals("API key SELECTs during " + REQUESTS + " requests with one key", expected, actual);
    }

    private static void assertFound(CreatedApiKey key, ApiKeyAuthentication auth)
    {
        assertNotNull(auth);
        assertEquals(key.rowId(), auth.rowId());
    }

    @Test
    public void testUnknownKeysAreNotCached()
    {
        String unknown = GUID.makeLongHash();
        try (QueryCounter counter = new QueryCounter(apiKeys().getName()))
        {
            for (int i = 0; i < REQUESTS; i++)
                assertNull(ApiKeyManager.get().lookUpApiKeyIncludingExpired(unknown));
            assertEquals("API key SELECTs during " + REQUESTS + " lookups of an unknown key", REQUESTS, countSelects(counter));
        }
    }

    private interface KeyDeleter
    {
        void delete(User user, CreatedApiKey key) throws Exception;
    }

    @Test
    public void testDeletedKeyStopsAuthenticating() throws Exception
    {
        Map<String, KeyDeleter> deleters = new LinkedHashMap<>();
        deleters.put("deleteKey(String)", (_, key) -> ApiKeyManager.get().deleteKey(key.apiKey()));
        deleters.put("deleteKey(User, int)", (user, key) -> ApiKeyManager.get().deleteKey(user, key.rowId()));
        deleters.put("deleteKeys(Filter)", (_, key) -> ApiKeyManager.get().deleteKeys(new SimpleFilter(FieldKey.fromParts("RowId"), key.rowId())));
        deleters.put("purge of expired keys", (user, key) -> {
            Table.update(user, apiKeys(), Map.of("Expiration", DateUtils.addDays(new Date(), -ApiKeyManager.EXPIRED_KEY_RETENTION_DAYS - 1)), key.rowId());
            new ApiKeyMaintenanceTask().run(null);
        });
        // Last, since it deletes the shared user
        deleters.put("deleteUser", (user, _) -> UserManager.deleteUser(user.getUserId()));

        User user = createUser();
        for (Map.Entry<String, KeyDeleter> deleter : deleters.entrySet())
        {
            String message = deleter.getKey();
            CreatedApiKey key = createKey(user, KEY_LIFETIME_SECONDS);
            assertEquals(message, AuthenticationStatus.Success, authenticate(key.apiKey()));

            deleter.getValue().delete(user, key);

            assertNull(message, ApiKeyManager.get().lookUpApiKeyIncludingExpired(key.apiKey()));
            assertEquals(message, AuthenticationStatus.BadApiKey, authenticate(key.apiKey()));
        }
    }

    @Test
    public void testKeyDeletedDuringLookup()
    {
        User user = createUser();
        CreatedApiKey key = createKey(user, KEY_LIFETIME_SECONDS);
        boolean[] deleted = {false};

        // Listeners run on the querying thread after the statement executes, so this deletes the key between the
        // lookup's SELECT and its return
        try (QueryCounter _ = new QueryCounter(apiKeys().getName())
        {
            @Override
            public void queryInvoked(DbScope scope, String sql, User queryUser, Container container, QueryLogging queryLogging)
            {
                if (deleted[0] || !isSelect(sql))
                    return;
                deleted[0] = true;
                try
                {
                    JunitUtil.runOnNewThread("ApiKeyCacheTest delete", () -> ApiKeyManager.get().deleteKey(user, key.rowId()));
                }
                catch (Exception e)
                {
                    throw UnexpectedException.wrap(e);
                }
            }
        })
        {
            // May or may not find the key, since the delete is concurrent
            ApiKeyManager.get().lookUpApiKeyIncludingExpired(key.apiKey());
        }

        assertTrue("The lookup didn't query, so nothing was deleted", deleted[0]);
        assertNull("A key deleted during a lookup was still found afterward", ApiKeyManager.get().lookUpApiKeyIncludingExpired(key.apiKey()));
    }

    @Test
    public void testKeyExpiresAfterLookup() throws Exception
    {
        CreatedApiKey key = createKey(createUser(), 2);
        assertFound(key, ApiKeyManager.get().authenticateFromApiKey(key.apiKey()));

        long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(10);
        while (null != ApiKeyManager.get().authenticateFromApiKey(key.apiKey()))
        {
            assertTrue("Key with a two-second lifetime still authenticates", System.currentTimeMillis() < deadline);
            //noinspection BusyWait
            Thread.sleep(50);
        }

        ApiKeyAuthentication expired = ApiKeyManager.get().lookUpApiKeyIncludingExpired(key.apiKey());
        assertNotNull(expired);
        assertTrue(expired.isExpired());
        assertEquals(AuthenticationStatus.ExpiredApiKey, authenticate(key.apiKey()));
    }

    @Test
    public void testDeactivatedOwnerIsRefusedImmediately() throws Exception
    {
        User user = createUser();
        CreatedApiKey key = createKey(user, KEY_LIFETIME_SECONDS);
        assertEquals(AuthenticationStatus.Success, authenticate(key.apiKey()));

        UserManager.setUserActive(TestContext.get().getUser(), user, false);
        assertEquals(AuthenticationStatus.InactiveUser, authenticate(key.apiKey()));
    }

    @Test
    public void testRepeatedLoginsUpdateLastLoginOnce() throws Exception
    {
        User direct = createUser();
        User viaApiKey = createUser();
        CreatedApiKey key = createKey(viaApiKey, KEY_LIFETIME_SECONDS);
        int directUpdates;
        int apiKeyUpdates;

        try (QueryCounter counter = new QueryCounter(usersData().getName()))
        {
            for (int i = 0; i < REQUESTS; i++)
                UserManager.updateLogin(direct);
            directUpdates = countLastLoginUpdates(counter);
        }

        try (QueryCounter counter = new QueryCounter(usersData().getName()))
        {
            for (int i = 0; i < REQUESTS; i++)
                assertEquals(AuthenticationStatus.Success, authenticate(key.apiKey()));
            apiKeyUpdates = countLastLoginUpdates(counter);
        }

        assertEquals("LastLogin updates during " + REQUESTS + " logins by one user",
            Map.of("updateLogin", 1, "authenticate", 1), Map.of("updateLogin", directUpdates, "authenticate", apiKeyUpdates));
    }

    @Test
    public void testFirstLoginRecordedForEachUser() throws Exception
    {
        for (String name : List.of("first user", "second user"))
        {
            User user = createUser();
            CreatedApiKey key = createKey(user, KEY_LIFETIME_SECONDS);
            assertNull(name, getLastLogin(user));
            assertEquals(name, AuthenticationStatus.Success, authenticate(key.apiKey()));
            assertNotNull(name + "'s first login wasn't recorded", getLastLogin(user));
        }
    }
}
