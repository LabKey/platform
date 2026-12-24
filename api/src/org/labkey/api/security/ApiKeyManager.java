/*
 * Copyright (c) 2017-2026 LabKey Corporation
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

import jakarta.servlet.http.HttpSession;
import jakarta.servlet.http.HttpSessionEvent;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.time.DateUtils;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.audit.AuditLogService;
import org.labkey.api.cache.BlockingCache;
import org.labkey.api.cache.CacheManager;
import org.labkey.api.data.CompareType;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.CoreSchema;
import org.labkey.api.data.DbScope;
import org.labkey.api.data.DbScope.Transaction;
import org.labkey.api.data.DbScope.TransactionKind;
import org.labkey.api.data.Filter;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.SqlExecutor;
import org.labkey.api.data.Table;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TableSelector;
import org.labkey.api.module.ModuleLoader;
import org.labkey.api.query.FieldKey;
import org.labkey.api.security.AuthenticationManager.AuthenticationStatus;
import org.labkey.api.security.AuthenticationManager.PrimaryAuthenticationResult;
import org.labkey.api.security.UserManager.SessionHandler;
import org.labkey.api.security.ValidEmail.InvalidEmailException;
import org.labkey.api.security.permissions.AdminPermission;
import org.labkey.api.security.permissions.DeletePermission;
import org.labkey.api.security.permissions.InsertPermission;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.security.permissions.UpdatePermission;
import org.labkey.api.security.roles.EditorRole;
import org.labkey.api.security.roles.ReaderRole;
import org.labkey.api.security.roles.Role;
import org.labkey.api.security.roles.RoleManager;
import org.labkey.api.settings.AppProps;
import org.labkey.api.settings.LenientStartupPropertyHandler;
import org.labkey.api.settings.StartupProperty;
import org.labkey.api.settings.StartupPropertyEntry;
import org.labkey.api.util.ConfigurationException;
import org.labkey.api.util.GUID;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.StringUtilsLabKey;
import org.labkey.api.util.SystemMaintenance.MaintenanceTask;
import org.labkey.api.util.TestContext;
import org.labkey.api.util.logging.LogHelper;
import org.labkey.api.view.UnauthorizedException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.labkey.api.util.IntegerUtils.asInteger;

public class ApiKeyManager
{
    private static final Logger LOG = LogHelper.getLogger(ApiKeyManager.class, "API key bookkeeping");
    private static final ApiKeyManager INSTANCE = new ApiKeyManager();
    private static final TransactionKind TRANSACTION_KIND = () -> "APIKEY";

    // Keyed on the API key's hash. Not a DatabaseCache, since API key transactions commit even if the caller's rolls back.
    private static final BlockingCache<String, ApiKeyAuthentication> CACHE = CacheManager.getBlockingCache(String.class, 1000, CacheManager.HOUR, "API keys", (crypt, _) -> {
        try (Transaction t = CoreSchema.getInstance().getScope().beginTransaction(TRANSACTION_KIND))
        {
            ApiKeyAuthentication ret = new TableSelector(CoreSchema.getInstance().getTableAPIKeys(), Set.of("CreatedBy", "RowId", "RestrictionRole", "Description", "Expiration"), new SimpleFilter(FieldKey.fromParts("Crypt"), crypt), null).getObject(ApiKeyAuthentication.class);
            t.commit();
            return ret;
        }
    });

    public static final String API_KEY_ROW_ID = "apiKeyRowID";
    public static final int EXPIRED_KEY_RETENTION_DAYS = 30;

    public static ApiKeyManager get()
    {
        return INSTANCE;
    }

    private ApiKeyManager()
    {
    }

    /**
     * Create an API key associated with a user and persist it in the database.
     * @param user User to be associated with the new API key.
     * @return An API key that expires after the admin-configured duration
     */
    public @NotNull String createKey(@NotNull User user, @Nullable String description, @Nullable Class<? extends Role> restrictionRole)
    {
        return createKey(user, AppProps.getInstance().getApiKeyExpirationSeconds(), description, restrictionRole);
    }

    /**
     * Create an API key associated with a user and persist it in the database.
     * @param user User to be associated with the new API key.
     * @param expirationSeconds Number of seconds until expiration. -1 means no expiration.
     * @return An API key that expires after the specified number of seconds
     */
    public @NotNull String createKey(@NotNull User user, int expirationSeconds, @Nullable String description)
    {
        return createKey(user, expirationSeconds, description, null);
    }

    /**
     * Create an API key associated with a user and persist it in the database.
     * @param user User to be associated with the new API key.
     * @param expirationSeconds Number of seconds until expiration. -1 means no expiration.
     * @param restrictionRole Role class that limits this API key's permissions. null means no restrictions.
     * @return An API key that expires after the specified number of seconds
     */
    public @NotNull String createKey(@NotNull User user, int expirationSeconds, @Nullable String description, @Nullable Class<? extends Role> restrictionRole)
    {
        return createKeyWithRowId(user, expirationSeconds, description, restrictionRole).apiKey();
    }

    public record CreatedApiKey(@NotNull String apiKey, int rowId) {}

    /** Also returns the new key's RowId, which lets a caller delete the key later via {@link #deleteKey(User, int)} without retaining it */
    public @NotNull CreatedApiKey createKeyWithRowId(@NotNull User user, int expirationSeconds, @Nullable String description, @Nullable Class<? extends Role> restrictionRole)
    {
        if (user.isGuest())
            throw new IllegalStateException("Can't create an API key for a guest");

        // Disallow API key creation while impersonating, #34580
        if (user.isImpersonated())
            throw new UnauthorizedException("Can't create an API key while impersonating");

        Map<String, Object> map = new HashMap<>();

        String apiKey = GUID.makeLongHash();
        map.put("Crypt", crypt(apiKey));

        if (-1 != expirationSeconds)
        {
            LocalDateTime ldt = LocalDateTime.now().plusSeconds(expirationSeconds);
            Instant instant = ldt.atZone(ZoneId.systemDefault()).toInstant();
            map.put("Expiration", Date.from(instant));
        }

        if (description != null)
            map.put("Description", StringUtils.abbreviate(description.trim(), 256));

        if (restrictionRole != null)
            map.put("RestrictionRole", restrictionRole.getName());

        Map<String, Object> inserted;
        try (Transaction t = CoreSchema.getInstance().getScope().beginTransaction(TRANSACTION_KIND))
        {
            inserted = Table.insert(user, CoreSchema.getInstance().getTableAPIKeys(), map);
            t.commit();
        }

        return new CreatedApiKey(apiKey, asInteger(inserted.get("RowId")));
    }

    // Delete a single API key and clear any active sessions that were established using it
    public void deleteKey(String apiKey)
    {
        deleteKeys(new SimpleFilter(FieldKey.fromParts("Crypt"), crypt(apiKey)));
    }

    // Delete a single API key by RowId, ignoring keys that belong to other users, and clear any active sessions that were established using it
    public void deleteKey(@NotNull User user, int rowId)
    {
        SimpleFilter filter = new SimpleFilter(FieldKey.fromParts("RowId"), rowId);
        filter.addCondition(FieldKey.fromParts("CreatedBy"), user);
        deleteKeys(filter);
    }

    // Delete all API keys that match the filter and clear all active sessions that were established using them
    public void deleteKeys(Filter filter)
    {
        TableInfo table = CoreSchema.getInstance().getTableAPIKeys();
        Map<Integer, String> deleted;

        try (Transaction t = CoreSchema.getInstance().getScope().beginTransaction(TRANSACTION_KIND))
        {
            deleted = new TableSelector(table, PageFlowUtil.set("RowId", "Crypt"), filter, null).getValueMap(Integer.class);
            deleted.keySet().forEach(rowId -> Table.delete(table, rowId));
            t.commit();
        }

        // After the commit, so a concurrent lookup can't re-cache a deleted key; before the sweep, so later requests can't start sessions from a cached key
        deleted.values().forEach(CACHE::remove);

        // Matched by key, not owner: a key's user is null when its restriction role no longer exists
        if (!deleted.isEmpty())
            UserManager.handleAllSessions(sessionInvalidator(deleted.keySet()));
    }

    // Expired keys stay listed for EXPIRED_KEY_RETENTION_DAYS so their owners can see what expired, but their sessions end at the first run after expiry
    private void purgeExpiredKeys()
    {
        Date now = new Date();
        Set<Integer> expired = new HashSet<>();
        new TableSelector(CoreSchema.getInstance().getTableAPIKeys(), Collections.singleton("RowId"),
            new SimpleFilter(FieldKey.fromParts("Expiration"), now, CompareType.LTE), null).forEach(Integer.class, expired::add);
        if (!expired.isEmpty())
            UserManager.handleAllSessions(sessionInvalidator(expired));
        Date cutoff = DateUtils.addDays(now, -EXPIRED_KEY_RETENTION_DAYS);
        deleteKeys(new SimpleFilter(FieldKey.fromParts("Expiration"), cutoff, CompareType.LTE));
    }

    // Invalidates each session established using one of the given API keys
    private static SessionHandler sessionInvalidator(Set<Integer> rowIds)
    {
        return new SessionHandler()
        {
            @Override
            public boolean handleSession(HttpSession session)
            {
                Integer apiKeyRowId = asInteger(AuthenticationManager.getAuthenticationProperties(session).get(API_KEY_ROW_ID));

                if (null != apiKeyRowId && rowIds.contains(apiKeyRowId))
                {
                    LOG.debug("Attempting to invalidate session {} which used API key {}", session.getId(), apiKeyRowId);
                    session.invalidate();
                    return true;
                }

                return false;
            }

            @Override
            public void complete(int count)
            {
                LOG.debug("Invalidated {} for API keys {}.", StringUtilsLabKey.pluralize(count, "API key session"), rowIds);
            }
        };
    }

    public void updateLastUsed(int rowId)
    {
        DbScope scope = CoreSchema.getInstance().getScope();

        try (Transaction t = scope.beginTransaction(TRANSACTION_KIND))
        {
            SQLFragment sql = SQLFragment.unsafe("UPDATE ")
                .append(CoreSchema.getInstance().getTableAPIKeys())
                .unsafeAppend(" SET LastUsed = ? WHERE RowId = ?")
                .add(new Date())
                .add(rowId);
            new SqlExecutor(scope).execute(sql);
            t.commit();
        }
    }

    public record ApiKeyAuthentication(int createdBy, int rowId, @Nullable Class<? extends Role> restrictionRole, @Nullable String description, @Nullable Date expiration)
    {
        public boolean isExpired()
        {
            return null != expiration && !expiration.after(new Date());
        }

        public @Nullable User getUser()
        {
            User user = UserManager.getUser(createdBy());
            if (restrictionRole != null)
            {
                Role role = RoleManager.getRole(restrictionRole);
                if (role == null)
                {
                    LOG.error("API key for {} specifies a restriction role {} that was not found", user, restrictionRole.getName());
                    user = null;
                }
                else
                {
                    user = new PermissionsRestrictedUser(user, role.getPermissions());
                }
            }
            return user;
        }
    }

    /**
     * Returns a record containing the User associated with the supplied API key and the API key's rowID, if API key is
     * valid. User could be inactive.
     * @param apiKey The API key to validate
     * @return An ApiKeyAuthentication associated with the API key or null if API key is invalid or expired
     */
    public @Nullable ApiKeyAuthentication authenticateFromApiKey(@NotNull String apiKey)
    {
        ApiKeyAuthentication ret = lookUpApiKeyIncludingExpired(apiKey);
        return null == ret || ret.isExpired() ? null : ret;
    }

    /** Callers must check {@link ApiKeyAuthentication#isExpired()} on every lookup, since a key can expire while cached. */
    public @Nullable ApiKeyAuthentication lookUpApiKeyIncludingExpired(@NotNull String apiKey)
    {
        String crypt = crypt(apiKey);
        ApiKeyAuthentication ret = CACHE.get(crypt);

        // Don't let guessed keys fill the cache
        if (null == ret)
            CACHE.remove(crypt);

        return ret;
    }

    private static final String API_KEY_SCOPE = "ApiKey";

    private static final class ApiKeyStartupProperty implements StartupProperty
    {
        @Override
        public String getPropertyName()
        {
            return "<user email address>";
        }

        @Override
        public String getDescription()
        {
            return "Assigns the specified API key to the specified user. User must already exist.";
        }
    }

    public void handleStartupProperties()
    {
        ModuleLoader.getInstance().handleStartupProperties(new LenientStartupPropertyHandler<>(API_KEY_SCOPE, new ApiKeyStartupProperty())
        {
            @Override
            public void handle(Collection<StartupPropertyEntry> entries)
            {
                entries.forEach(prop -> {
                    try
                    {
                        User user = UserManager.getUser(new ValidEmail(prop.getName()));

                        if (null == user)
                            throw new ConfigurationException("Unrecognized user specified in ApiKey startup property: " + prop.getName());

                        String apiKey = prop.getValue();

                        createKey(user, -1, apiKey);
                    }
                    catch (InvalidEmailException e)
                    {
                        throw new ConfigurationException("Invalid email address specified in ApiKey startup property: " + prop.getName(), e);
                    }
                });
            }
        });
    }

    private static @NotNull String crypt(@NotNull String apiKey)
    {
        return Crypt.SHA256.digestWithPrefix(apiKey);
    }

    public static class TestCase extends Assert
    {
        @Test
        public void testCreateAndExpire() throws InterruptedException
        {
            User user = TestContext.get().getUser();
            String oneSecondKey = ApiKeyManager.get().createKey(user, 1, "Created by ApiKeyManager.TestCase");
            String noExpireKey = ApiKeyManager.get().createKey(user, -1, "Created by ApiKeyManager.TestCase");

            ApiKeyAuthentication auth = ApiKeyManager.get().authenticateFromApiKey(oneSecondKey);
            assertNotNull(auth);
            assertEquals(user, auth.getUser());
            Thread.sleep(1100);
            assertNull("API key should have expired after one second", ApiKeyManager.get().authenticateFromApiKey(oneSecondKey));

            auth = ApiKeyManager.get().authenticateFromApiKey(noExpireKey);
            assertNotNull(auth);
            assertEquals(user, auth.getUser());

            ApiKeyManager.get().deleteKey(oneSecondKey);
            ApiKeyManager.get().deleteKey(noExpireKey);
            assertNull(ApiKeyManager.get().authenticateFromApiKey(noExpireKey));
        }

        @Test
        public void testDeleteByRowId()
        {
            User user = TestContext.get().getUser();
            CreatedApiKey created = ApiKeyManager.get().createKeyWithRowId(user, 10, "Created by ApiKeyManager.TestCase", null);
            ApiKeyAuthentication auth = ApiKeyManager.get().authenticateFromApiKey(created.apiKey());
            assertNotNull(auth);
            assertEquals(created.rowId(), auth.rowId());

            ApiKeyManager.get().deleteKey(User.guest, created.rowId());
            assertNotNull("Another user's key must not be deleted", ApiKeyManager.get().authenticateFromApiKey(created.apiKey()));

            ApiKeyManager.get().deleteKey(user, created.rowId());
            assertNull(ApiKeyManager.get().lookUpApiKeyIncludingExpired(created.apiKey()));
        }

        @Test
        public void testPurgeKeepsRecentlyExpiredKeys()
        {
            User user = TestContext.get().getUser();
            TableInfo table = CoreSchema.getInstance().getTableAPIKeys();
            int expired = ApiKeyManager.get().createKeyWithRowId(user, 0, "Created by ApiKeyManager.TestCase", null).rowId();
            int longExpired = ApiKeyManager.get().createKeyWithRowId(user, 0, "Created by ApiKeyManager.TestCase", null).rowId();
            Table.update(user, table, Map.of("Expiration", DateUtils.addDays(new Date(), -EXPIRED_KEY_RETENTION_DAYS - 1)), longExpired);

            try
            {
                ApiKeyManager.get().purgeExpiredKeys();
                assertTrue(new TableSelector(table, new SimpleFilter(FieldKey.fromParts("RowId"), expired), null).exists());
                assertFalse(new TableSelector(table, new SimpleFilter(FieldKey.fromParts("RowId"), longExpired), null).exists());
            }
            finally
            {
                ApiKeyManager.get().deleteKeys(new SimpleFilter(FieldKey.fromParts("RowId"), List.of(expired, longExpired), CompareType.IN));
            }
        }

        @Test
        public void testPurgeEndsSessionsOfEveryExpiredKey()
        {
            User user = TestContext.get().getUser();
            int expired = ApiKeyManager.get().createKeyWithRowId(user, 10, "Created by ApiKeyManager.TestCase", null).rowId();
            int active = ApiKeyManager.get().createKeyWithRowId(user, 10, "Created by ApiKeyManager.TestCase", null).rowId();
            // Expired well before the nightly run, as when earlier runs were skipped
            Table.update(user, CoreSchema.getInstance().getTableAPIKeys(), Map.of("Expiration", DateUtils.addDays(new Date(), -3)), expired);
            MockHttpSession expiredSession = trackApiKeySession(user, expired);
            MockHttpSession activeSession = trackApiKeySession(user, active);

            try
            {
                ApiKeyManager.get().purgeExpiredKeys();
                assertTrue(expiredSession.isInvalid());
                assertFalse(activeSession.isInvalid());
            }
            finally
            {
                if (!activeSession.isInvalid())
                    activeSession.invalidate();
                ApiKeyManager.get().deleteKeys(new SimpleFilter(FieldKey.fromParts("RowId"), List.of(expired, active), CompareType.IN));
            }
        }

        private static MockHttpSession trackApiKeySession(User user, int rowId)
        {
            MockHttpSession session = new MockHttpSession()
            {
                // As in Tomcat, listeners hear of the invalidation, so the session stops being tracked
                @Override
                public void invalidate()
                {
                    new UserManager.SessionListener().sessionDestroyed(new HttpSessionEvent(this));
                    super.invalidate();
                }
            };
            session.setAttribute(SecurityManager.AUTHENTICATION_PROPERTIES, Map.of(API_KEY_ROW_ID, rowId));
            UserManager.ensureSessionTracked(user, session);
            return session;
        }

        @Test
        public void testDescriptionInLoginAuditEvent() throws InvalidEmailException
        {
            User user = TestContext.get().getUser();
            // Unique description defeats AuthenticationManager's duplicate-message suppression
            String description = "ApiKeyManager.TestCase " + GUID.makeGUID();
            String apiKey = ApiKeyManager.get().createKey(user, 10, description);

            try
            {
                PrimaryAuthenticationResult result = AuthenticationManager.authenticate(new MockHttpServletRequest(), SecurityManager.API_KEY, apiKey, null, false);
                assertEquals(AuthenticationStatus.Success, result.getStatus());

                SimpleFilter filter = new SimpleFilter(FieldKey.fromParts("Comment"), description, CompareType.CONTAINS);
                List<UserManager.UserAuditEvent> events = AuditLogService.get().getAuditEvents(ContainerManager.getRoot(), user, UserManager.USER_AUDIT_EVENT, filter, null);
                assertEquals(1, events.size());
                assertEquals(user.getEmail() + " " + UserManager.UserAuditEvent.LOGGED_IN + " successfully via " + UserManager.UserAuditEvent.API_KEY + " (\"" + description + "\").", events.getFirst().getComment());
            }
            finally
            {
                ApiKeyManager.get().deleteKey(apiKey);
            }
        }

        @Test
        public void testExpiredKeyNamesOwnerOnlyInAudit() throws InvalidEmailException
        {
            User user = TestContext.get().getUser();
            String description = "ApiKeyManager.TestCase " + GUID.makeGUID();
            String apiKey = ApiKeyManager.get().createKey(user, 0, description);
            MockHttpServletRequest request = new MockHttpServletRequest();
            request.setRemoteAddr("10.0.2." + (int) (Math.random() * 256));

            try
            {
                ApiKeyAuthentication auth = ApiKeyManager.get().lookUpApiKeyIncludingExpired(apiKey);
                assertNotNull(auth);
                assertTrue(auth.isExpired());
                assertNull(ApiKeyManager.get().authenticateFromApiKey(apiKey));

                PrimaryAuthenticationResult result = AuthenticationManager.authenticate(request, SecurityManager.API_KEY, apiKey, null, true);
                assertEquals(AuthenticationStatus.ExpiredApiKey, result.getStatus());
                String message = result.getStatusErrorMessage(AuthenticationManager.DisplayLocation.API);
                assertEquals("The API key you provided has expired.", message);

                SimpleFilter filter = new SimpleFilter(FieldKey.fromParts("Comment"), description, CompareType.CONTAINS);
                List<UserManager.UserAuditEvent> events = AuditLogService.get().getAuditEvents(ContainerManager.getRoot(), user, UserManager.USER_AUDIT_EVENT, filter, null);
                assertEquals(1, events.size());
                assertTrue(events.getFirst().getComment(), events.getFirst().getComment().startsWith(user.getEmail() + " failed to login: expired API key (\"" + description + "\")"));
            }
            finally
            {
                ApiKeyManager.get().deleteKey(apiKey);
            }
        }

        @Test
        public void testBadKeysRefusedWithoutBlockingValidKeys() throws InvalidEmailException
        {
            User user = TestContext.get().getUser();
            String apiKey = ApiKeyManager.get().createKey(user, 10, "ApiKeyManager.TestCase " + GUID.makeGUID());
            MockHttpServletRequest request = new MockHttpServletRequest();
            request.setRemoteAddr("10.0.1." + (int) (Math.random() * 256));

            try
            {
                // A short burst, such as a retried request, still gets the real reason
                for (int i = 0; i < 10; i++)
                    assertEquals("attempt " + i, AuthenticationStatus.BadApiKey, AuthenticationManager.authenticate(request, SecurityManager.API_KEY, "bogus" + GUID.makeGUID(), null, true).getStatus());

                AuthenticationStatus status = null;
                for (int i = 0; i < 200 && status != AuthenticationStatus.LoginPaused; i++)
                    status = AuthenticationManager.authenticate(request, SecurityManager.API_KEY, "bogus" + GUID.makeGUID(), null, true).getStatus();
                assertEquals("Bad keys from one address were never refused", AuthenticationStatus.LoginPaused, status);

                assertEquals(AuthenticationStatus.Success, AuthenticationManager.authenticate(request, SecurityManager.API_KEY, apiKey, null, false).getStatus());
            }
            finally
            {
                ApiKeyManager.get().deleteKey(apiKey);
            }
        }

        @Test(expected = IllegalStateException.class)
        public void testGuest()
        {
            // Should throw
            ApiKeyManager.get().createKey(User.guest, -1, "Created by ApiKeyManager.TestCase");
        }

        @Test
        public void testTransaction()
        {
            User user = TestContext.get().getUser();

            String apikey;

            try (Transaction ignored = DbScope.getLabKeyScope().beginTransaction())
            {
                apikey = ApiKeyManager.get().createKey(user, 10, "Created by ApiKeyManager.TestCase");
                ApiKeyAuthentication auth = ApiKeyManager.get().authenticateFromApiKey(apikey);
                assertNotNull(auth);
                assertEquals(user, auth.getUser());
            }

            ApiKeyAuthentication auth = ApiKeyManager.get().authenticateFromApiKey(apikey);
            assertNotNull(auth);
            assertEquals("API key should be valid even after rollback", user, auth.getUser());

            ApiKeyManager.get().deleteKey(apikey);
            assertNull(ApiKeyManager.get().authenticateFromApiKey(apikey));
        }

        private record UserAndKey(User user, String apiKey){}

        @Test
        public void testRoleRestrictions()
        {
            User admin = TestContext.get().getUser();
            UserAndKey readerUAK = createApiKeyAndRetrieveUser(admin, ReaderRole.class);
            User reader = readerUAK.user();
            UserAndKey editorUAK = createApiKeyAndRetrieveUser(admin, EditorRole.class);
            User editor = editorUAK.user();

            // Locked projects deny everyone but admins, so the restricted keys would fail every check there
            ContainerManager.getAllChildren(ContainerManager.getRoot(), admin, AdminPermission.class).stream()
                .filter(child -> null == child.getProject() || !child.getProject().getLockState().isLocked())
                .limit(5)
                .forEach(child -> {
                    String path = child.getPath();
                    assertTrue(path, child.hasPermission(admin, AdminPermission.class));
                    assertFalse(path, child.hasPermission(editor, AdminPermission.class));
                    assertFalse(path, child.hasPermission(reader, AdminPermission.class));
                    Stream.of(DeletePermission.class, UpdatePermission.class, InsertPermission.class)
                        .forEach(perm -> {
                            String message = path + ": " + perm.getSimpleName();
                            assertTrue(message, child.hasPermission(admin, perm));
                            assertTrue(message, child.hasPermission(editor, perm));
                            assertFalse(message, child.hasPermission(reader, perm));
                        });
                    assertTrue(path, child.hasPermission(admin, ReadPermission.class));
                    assertTrue(path, child.hasPermission(editor, ReadPermission.class));
                    assertTrue(path, child.hasPermission(reader, ReadPermission.class));
                });

            ApiKeyManager.get().deleteKey(readerUAK.apiKey());
            ApiKeyManager.get().deleteKey(editorUAK.apiKey());
            assertNull(ApiKeyManager.get().authenticateFromApiKey(readerUAK.apiKey()));
            assertNull(ApiKeyManager.get().authenticateFromApiKey(editorUAK.apiKey()));
        }

        private UserAndKey createApiKeyAndRetrieveUser(User user, Class<? extends Role> restrictionRole)
        {
            String apiKey = ApiKeyManager.get().createKey(user, 10, "Created by ApiKeyManager.TestCase", restrictionRole);
            ApiKeyAuthentication auth = ApiKeyManager.get().authenticateFromApiKey(apiKey);
            assertNotNull(auth);
            User restrictedUser = auth.getUser();
            assertNotNull(restrictedUser);
            assertEquals(user.getUserId(), restrictedUser.getUserId());
            assertTrue(restrictedUser instanceof PermissionsRestrictedUser);

            return new UserAndKey(restrictedUser, apiKey);
        }
    }

    public static class ApiKeyMaintenanceTask implements MaintenanceTask
    {
        @Override
        public String getDescription()
        {
            return "Purge expired API keys";
        }

        @Override
        public String getName()
        {
            return "PurgeExpiredApiKeys";
        }

        @Override
        public void run(Logger log)
        {
            ApiKeyManager.get().purgeExpiredKeys();
        }

        @Override
        public boolean canDisable()
        {
            return false;
        }
    }
}
