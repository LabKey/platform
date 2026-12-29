/*
 * Copyright (c) 2005-2026 Fred Hutchinson Cancer Research Center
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

import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import jakarta.servlet.SessionCookieConfig;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.websocket.server.HandshakeRequest;
import org.apache.commons.codec.binary.Base64;
import org.apache.commons.collections4.MultiValuedMap;
import org.apache.commons.collections4.multimap.HashSetValuedHashMap;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.labkey.api.action.LabKeyError;
import org.labkey.api.action.LabKeyErrorWithHtml;
import org.labkey.api.action.MutatingApiAction;
import org.labkey.api.action.SpringActionController;
import org.labkey.api.audit.AuditLogService;
import org.labkey.api.audit.provider.GroupAuditProvider;
import org.labkey.api.cache.CacheManager;
import org.labkey.api.cache.Throttle;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.CoreSchema;
import org.labkey.api.data.DbScope;
import org.labkey.api.data.DbScope.CommitTaskOption;
import org.labkey.api.data.DbScope.Transaction;
import org.labkey.api.data.Filter;
import org.labkey.api.data.PropertyManager;
import org.labkey.api.data.PropertyManager.WritablePropertyMap;
import org.labkey.api.data.RuntimeSQLException;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.SqlExecutor;
import org.labkey.api.data.SqlSelector;
import org.labkey.api.data.Table;
import org.labkey.api.data.TableSelector;
import org.labkey.api.module.ModuleLoader;
import org.labkey.api.query.FieldKey;
import org.labkey.api.security.AuthenticationConfiguration.PrimaryAuthenticationConfiguration;
import org.labkey.api.security.AuthenticationManager.AuthenticationValidator;
import org.labkey.api.security.AuthenticationProvider.AuthenticationResponse;
import org.labkey.api.security.AuthenticationProvider.ResetPasswordProvider;
import org.labkey.api.security.ValidEmail.InvalidEmailException;
import org.labkey.api.security.impersonation.GroupImpersonationContextFactory;
import org.labkey.api.security.impersonation.ImpersonationContextFactory;
import org.labkey.api.security.impersonation.RoleImpersonationContextFactory;
import org.labkey.api.security.impersonation.UserImpersonationContextFactory;
import org.labkey.api.security.permissions.AbstractPermission;
import org.labkey.api.security.permissions.AddUserPermission;
import org.labkey.api.security.permissions.AdminPermission;
import org.labkey.api.security.permissions.DeletePermission;
import org.labkey.api.security.permissions.ImpersonatePermission;
import org.labkey.api.security.permissions.InsertPermission;
import org.labkey.api.security.permissions.Permission;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.security.permissions.SeeUserDetailsPermission;
import org.labkey.api.security.permissions.UpdatePermission;
import org.labkey.api.security.roles.AbstractRole;
import org.labkey.api.security.roles.EditorRole;
import org.labkey.api.security.roles.FolderAdminRole;
import org.labkey.api.security.roles.NoPermissionsRole;
import org.labkey.api.security.roles.ProjectAdminRole;
import org.labkey.api.security.roles.ReaderRole;
import org.labkey.api.security.roles.Role;
import org.labkey.api.security.roles.RoleManager;
import org.labkey.api.settings.AppProps;
import org.labkey.api.settings.LenientStartupPropertyHandler;
import org.labkey.api.settings.OptionalFeatureService;
import org.labkey.api.settings.StartupProperty;
import org.labkey.api.settings.StartupPropertyEntry;
import org.labkey.api.usageMetrics.UsageMetricsProvider;
import org.labkey.api.util.ConfigurationException;
import org.labkey.api.util.DateUtil;
import org.labkey.api.util.GUID;
import org.labkey.api.util.HelpTopic;
import org.labkey.api.util.HtmlString;
import org.labkey.api.util.HtmlStringBuilder;
import org.labkey.api.util.JunitUtil;
import org.labkey.api.util.LinkBuilder;
import org.labkey.api.util.MailHelper;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.Pair;
import org.labkey.api.util.SessionHelper;
import org.labkey.api.util.StringUtilsLabKey;
import org.labkey.api.util.TestContext;
import org.labkey.api.util.URLHelper;
import org.labkey.api.util.emailTemplate.EmailTemplateService;
import org.labkey.api.util.emailTemplate.UserOriginatedEmailTemplate;
import org.labkey.api.util.logging.LogHelper;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.BadRequestException;
import org.labkey.api.view.HasHttpRequest;
import org.labkey.api.view.HttpView;
import org.labkey.api.view.NotFoundException;
import org.labkey.api.view.RedirectException;
import org.labkey.api.view.UnauthorizedException;
import org.labkey.api.view.ViewContext;
import org.labkey.api.view.ViewServlet;
import org.labkey.api.webdav.permissions.SeeFilePathsPermission;
import org.labkey.api.writer.ContainerUser;
import org.labkey.filters.ContentSecurityPolicyFilter;
import org.labkey.security.xml.GroupEnumType;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.validation.BindException;
import org.springframework.validation.Errors;

import java.beans.PropertyChangeListener;
import java.io.Closeable;
import java.io.UnsupportedEncodingException;
import java.io.Writer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.labkey.api.action.SpringActionController.ERROR_MSG;
import static org.labkey.api.security.PermissionsRestrictedUser.ALLOWED_PERMISSIONS_KEY;
import static org.labkey.api.util.IntegerUtils.asInteger;

/**
 * Responsible for user authentication, creating or modifying groups, and similar user/group operations.
 * Note should consider implementing a Tomcat REALM, but we've tried to avoid being tomcat specific.
 */

public class SecurityManager
{
    private static final Logger LOG = LogHelper.getLogger(SecurityManager.class, "User and group creation and management");
    private static final Logger AUTH_LOG = LogHelper.getLogger(Authentication.class, "Authentication attempts via session, Basic auth, or API key header");
    private static final CoreSchema core = CoreSchema.getInstance();
    private static final List<ViewFactory> VIEW_FACTORIES = new CopyOnWriteArrayList<>();
    private static final List<TermsOfUseProvider> TERMS_OF_USE_PROVIDERS = new CopyOnWriteArrayList<>();

    static final String NULL_GROUP_ERROR_MESSAGE = "Null group not allowed";
    static final String NULL_PRINCIPAL_ERROR_MESSAGE = "Null principal not allowed";
    static final String ALREADY_A_MEMBER_ERROR_MESSAGE = "Principal is already a member of this group";
    static final String ADD_GROUP_TO_ITSELF_ERROR_MESSAGE = "Can't add a group to itself";
    static final String ADD_SYSTEM_GROUP_ERROR_MESSAGE = "Can't add a system group to another group";
    static final String DIFFERENT_PROJECTS_ERROR_MESSAGE = "Can't add a project group to a group in a different project";
    static final String PROJECT_TO_SITE_ERROR_MESSAGE = "Can't add a project group to a site group";
    static final String CIRCULAR_GROUP_ERROR_MESSAGE = "Can't add a group that results in a circular group relation";

    public static final String TRANSFORM_SESSION_ID = "LabKeyTransformSessionId";  // issue 19748
    /** GH Issue 1489: gates acceptance of the deprecated TRANSFORM_SESSION_ID cookie; default off */
    public static final String FEATUREFLAG_ALLOW_TRANSFORM_SESSION_ID = "AllowTransformSessionIdAuth";
    public static final String FEATURE_FLAG_ALLOW_APIKEY_PARAMETER = "AllowApiKeyParameter";
    public static final String FEATURE_FLAG_ALLOW_APIKEY_PARAMETER_DESCRIPTION = "Allow authentication via 'apikey' URL parameter";
    public static final String API_KEY = "apikey";

    public static final String USER_ID_KEY = User.class.getName() + "$userId";
    private static final String IMPERSONATION_CONTEXT_FACTORY_KEY = User.class.getName() + "$ImpersonationContextFactoryKey";
    private static final String AUTHENTICATION_VALIDATORS_KEY = SecurityManager.class.getName() + "$AuthenticationValidators";
    private static final String AUTHENTICATION_METHOD = "SecurityManager.authenticationMethod";

    public static final String PRIMARY_AUTHENTICATION_CONFIGURATION = PrimaryAuthenticationConfiguration.class.getName();
    public static final String USER_ATTRIBUTES_KEY = User.class.getName() + "$UserAttributes";
    public static final String AUTHENTICATION_PROPERTIES = AuthenticationManager.class.getName() + "$AuthenticationProperties";
    public static final String SCOPE_USER_ROLES = "UserRoles";
    public static final String SCOPE_GROUP_ROLES = "GroupRoles";
    public static final String SCOPE_USER_GROUPS = "UserGroups";

    public static final String JSESSIONID = "JSESSIONID";

    static
    {
        EmailTemplateService.get().registerTemplate(RegistrationEmailTemplate.class);
        EmailTemplateService.get().registerTemplate(RegistrationAdminEmailTemplate.class);
        EmailTemplateService.get().registerTemplate(PasswordResetEmailTemplate.class);
        EmailTemplateService.get().registerTemplate(PasswordResetAdminEmailTemplate.class);
    }

    // Static nested class to separate authentication logging from other SecurityManager logging
    private static class Authentication {}

    public static UsageMetricsProvider getMetricsProvider()
    {
        return metrics -> {
            Supplier<Map<String, Integer>> supplier = () -> {
                MultiValuedMap<Role, UserPrincipal> mvm = new HashSetValuedHashMap<>();
                Set<Role> siteRoles = RoleManager.getSiteRoles();
                for (RoleAssignment assignment : ContainerManager.getRoot().getPolicy().getAssignments())
                {
                    Role role = assignment.getRole();
                    if (siteRoles.contains(role))
                    {
                        UserPrincipal principal = getPrincipal(assignment.getUserId());
                        if (principal != null && principal.isActive())
                        {
                            switch (principal.getPrincipalType())
                            {
                                case USER -> mvm.put(role, principal);
                                case GROUP ->
                                        mvm.putAll(role, getAllGroupMembers((Group) principal, MemberType.ACTIVE_USERS));
                            }
                        }
                    }
                }
                return mvm.keySet().stream()
                    .collect(Collectors.toMap(Role::getName, key -> mvm.get(key).size()));
            };

            return metrics.put("SiteRoleUserCounts", supplier, "Active users holding each site-level role, directly or through group membership");
        };
    }

    /**
     * @param key short description of the purpose of the allowed connection. Mostly to make it possible to update
     *            afterward in the case of dynamically configured sources.
     */
    public static void registerAllowedConnectionSource(String key, String serviceURL)
    {
        if (StringUtils.trimToNull(serviceURL) == null)
        {
            ContentSecurityPolicyFilter.unregisterAllowedSources(key, Directive.Connection);
            LOG.trace("Unregistered [{}] as an allowed connection source", key);
            return;
        }

        ContentSecurityPolicyFilter.registerAllowedSources(key, Directive.Connection, serviceURL);
        LOG.trace("Registered [{}] as an allowed connection source", serviceURL);
    }

    public enum PermissionTypes
    {
        READ(ReadPermission.class),
        INSERT(InsertPermission.class),
        UPDATE(UpdatePermission.class),
        DELETE(DeletePermission.class),
        ADMIN(AdminPermission.class);

        private final Class<? extends Permission> _permission;

        PermissionTypes(Class<? extends Permission> permission)
        {
            _permission = permission;
        }

        public Class<? extends Permission> getPermission()
        {
            return _permission;
        }
    }

    private SecurityManager()
    {
    }


    private static boolean init = false;

    public static void init()
    {
        if (init)
            return;
        init = true;

        // HACK: I really want to make sure we don't have orphaned Groups.typeProject groups
        //
        // either because
        //  a) the container is non-existent or
        //  b) the container is not longer a project

        scrubTables();

        ContainerManager.addContainerListener(new SecurityContainerListener());
        UserManager.addUserListener(new SecurityUserListener());
    }

    //
    // GroupListener
    //

    public interface GroupListener extends PropertyChangeListener
    {
        void principalAddedToGroup(Group group, UserPrincipal principal);

        void principalDeletedFromGroup(Group group, UserPrincipal principal);
    }

    // Thread-safe list implementation that allows iteration and modifications without external synchronization
    private static final List<GroupListener> _listeners = new CopyOnWriteArrayList<>();

    public static void addGroupListener(GroupListener listener)
    {
        addGroupListener(listener, false);
    }

    /** Adds a listener with option to specify that it needs to be executed before the other listeners */
    public static void addGroupListener(GroupListener listener, boolean meFirst)
    {
        if (meFirst)
            _listeners.addFirst(listener);
        else
            _listeners.add(listener);
    }

    private static List<GroupListener> getListeners()
    {
        return _listeners;
    }

    private static void fireAddPrincipalToGroup(Group group, UserPrincipal user)
    {
        if (user == null)
            return;
        List<GroupListener> list = getListeners();
        for (GroupListener GroupListener : list)
        {
            try
            {
                GroupListener.principalAddedToGroup(group, user);
            }
            catch (Throwable t)
            {
                LOG.error("fireAddPrincipalToGroup", t);
            }
        }
    }

    protected static List<Throwable> fireDeletePrincipalFromGroup(int groupId, UserPrincipal user)
    {
        List<Throwable> errors = new ArrayList<>();
        if (user == null)
            return errors;

        Group group = getGroup(groupId);

        List<GroupListener> list = getListeners();
        for (GroupListener gl : list)
        {
            try
            {
                gl.principalDeletedFromGroup(group, user);
            }
            catch (Throwable t)
            {
                LOG.error("fireDeletePrincipalFromGroup", t);
                errors.add(t);
            }
        }
        return errors;
    }

    private static void scrubTables()
    {
        Container root = ContainerManager.getRoot();
        SqlExecutor executor = new SqlExecutor(core.getSchema());

        // missing container
        executor.execute(SQLFragment.unsafe("DELETE FROM ").append(core.getTableInfoPrincipals()).unsafeAppend("\n" +
                "WHERE Container NOT IN (SELECT EntityId FROM ").append(core.getTableInfoContainers()).unsafeAppend(")"));

        // container is not a project (but should be)
        executor.execute(SQLFragment.unsafe("DELETE FROM ").append(core.getTableInfoPrincipals()).unsafeAppend("\n" +
                "WHERE Type='g' AND Container NOT IN (SELECT EntityId FROM ").append(core.getTableInfoContainers()).unsafeAppend("\n" +
                "\tWHERE Parent=? OR Parent IS NULL)", root));

        // missing group
        executor.execute(SQLFragment.unsafe("DELETE FROM ").append(core.getTableInfoMembers()).unsafeAppend("\n" +
                "WHERE GroupId NOT IN (SELECT UserId FROM ").append(core.getTableInfoPrincipals()).unsafeAppend(")"));

        // missing user
        executor.execute(SQLFragment.unsafe("DELETE FROM ").append(core.getTableInfoMembers()).unsafeAppend("\n" +
                "WHERE UserId NOT IN (SELECT UserId FROM ").append(core.getTableInfoPrincipals()).unsafeAppend(")"));
    }

    /** Move is handled by direct call from ContainerManager into SecurityManager */
    private static class SecurityContainerListener implements ContainerManager.ContainerListener
    {
        @Override
        public void containerDeleted(Container c, User user)
        {
            deleteGroups(c, null, user);
        }
    }

    private static class SecurityUserListener implements UserManager.UserListener
    {
        @Override
        public void userDeletedFromSite(User user)
        {
            // This clears the cache of security policies. It does not remove the policies themselves.
            SecurityPolicyManager.removeAll();
        }

        @Override
        public void userAccountDisabled(User user)
        {
            // This clears the cache of security policies. It does not remove the policies themselves.
            SecurityPolicyManager.removeAll();
        }
    }

    private record Credentials(String username, String password, boolean shouldSetSessionCookie)
    {
        Credentials(String username, String password)
        {
            this(username, password, true);
        }
    }

    private static @Nullable Credentials getBasicCredentials(HttpServletRequest request)
    {
        // Authorization: Basic QWxhZGRpbjpvcGVuIHNlc2FtZQ==
        String authorization = request.getHeader("Authorization");
        Credentials ret = null;

        if (null != authorization && authorization.startsWith("Basic"))
        {
            String basic = authorization.substring("Basic".length()).trim();
            byte[] decode = Base64.decodeBase64(basic.getBytes());
            String auth = new String(decode);
            int colon = auth.indexOf(':');
            if (-1 == colon)
                return null;
            String username = auth.substring(0, colon);
            String password = auth.substring(colon+1);

            ret = new Credentials(username, password);
        }

        return ret;
    }

    // Authorization: Basic QWxhZGRpbjpvcGVuIHNlc2FtZQ==
    private static @Nullable User authenticateBasic(HttpServletRequest request, @NotNull Credentials basicCredentials)
    {
        try
        {
            String rawEmail = basicCredentials.username();
            String password = basicCredentials.password();
            if (rawEmail.equalsIgnoreCase("guest"))
                return User.guest;

            return AuthenticationManager.authenticate(request, rawEmail, password);
        }
        catch (ValidEmail.InvalidEmailException e)
        {
            return null;  // Invalid email means failed auth
        }
    }

    public static boolean isBasicAuthentication(HttpServletRequest request)
    {
        return "Basic".equals(request.getAttribute(AUTHENTICATION_METHOD));
    }

    // Most callers should use getSessionUser() instead, which returns the impersonated user if impersonation is active.
    // This method returns the user who originally established the session which could be an impersonating admin. This
    // is useful for code paths that track user sessions.
    public static @Nullable User getSessionOwner(@Nullable HttpSession session)
    {
        User sessionUser = getSessionUser(session);
        return sessionUser != null ? (sessionUser.isImpersonated() ? sessionUser.getImpersonatingUser() : sessionUser) : null;
    }

    // If currently impersonating, returns the impersonated user with impersonation context set
    public static User getSessionUser(HttpServletRequest request)
    {
        User sessionUser = getSessionUser(request.getSession(false));
        if (sessionUser != null && !sessionUser.isActive())
        {
            logoutUser(request, sessionUser, null);
            return null;
        }
        return sessionUser;
    }

    // If currently impersonating, returns the impersonated user with impersonation context set
    public static User getSessionUser(HandshakeRequest request)
    {
        HttpSession session = (HttpSession) request.getHttpSession();
        User sessionUser = getSessionUser(session);
        if (sessionUser != null && !sessionUser.isActive())
        {
            session.invalidate();
            return null;
        }
        return sessionUser;
    }

    // If currently impersonating, returns the impersonated user with impersonation context set
    public static @Nullable User getSessionUser(@Nullable HttpSession session)
    {
        User sessionUser = null;

        Integer userId = null == session ? null : (Integer) session.getAttribute(USER_ID_KEY);

        if (null != userId)
        {
            sessionUser = UserManager.getUser(userId);

            if (null != sessionUser)
            {
                // NOTE: getUser() above returns a cloned object so _groups should be null. This is important to ensure
                // group memberships are calculated on every request (but just once)
                assert sessionUser._groups == null;

                ImpersonationContextFactory factory = (ImpersonationContextFactory) session.getAttribute(IMPERSONATION_CONTEXT_FACTORY_KEY);

                if (null != factory)
                {
                    sessionUser.setPermissionsContext(factory.getImpersonationContext());
                }

                //noinspection unchecked
                Set<Class<? extends Permission>> allowedPermissions = (Set<Class<? extends Permission>>) session.getAttribute(ALLOWED_PERMISSIONS_KEY);
                if (allowedPermissions != null)
                    sessionUser = new PermissionsRestrictedUser(sessionUser, allowedPermissions);
            }
        }

        return sessionUser;
    }

    public record AuthenticationAttempt(User user, HttpServletRequest request) {}

    public static @Nullable AuthenticationAttempt attemptAuthentication(HttpServletRequest request, HttpServletResponse response) throws UnsupportedEncodingException
    {
        AUTH_LOG.debug("Starting authentication attempt via session, Basic auth, or API key header for request \"{}\"", request.getRequestURI());

        // Current best practice is to pass API keys via an "apikey" header, but they can be passed via basic auth
        // (username "apikey"), supported for backwards compatibility and clients that don't support custom headers.
        @Nullable Credentials basicCredentials = getBasicCredentials(request);
        AUTH_LOG.debug("   {}", null == basicCredentials ? "Basic auth credentials not provided" : "Basic auth credentials provided: " + basicCredentials.username() + " and " + basicCredentials.password().length() + " character password");

        if (null == basicCredentials)
        {
            basicCredentials = getApiKey(request);
            AUTH_LOG.debug("   {}", null == basicCredentials ? "API key not provided" : "API key provided: " + basicCredentials.username() + " and " + basicCredentials.password().length() + " character key");
        }

        // Handle session API key early, if present and valid
        if (basicCredentials != null)
        {
            String username = basicCredentials.username();

            if (API_KEY.equals(username))
            {
                String apiKey = basicCredentials.password();
                HttpSession session = SessionApiKeyManager.get().getContext(apiKey);

                if (null != session)
                {
                    AUTH_LOG.debug("   API key is a valid session key");
                    String sessionId = PageFlowUtil.getCookieValue(request.getCookies(), JSESSIONID, null);
                    if (!session.getId().equals(sessionId))
                    {
                        // A URL can be planted in a victim's browser, so a URL parameter key must not set the session cookie
                        if (basicCredentials.shouldSetSessionCookie())
                        {
                            // Match Tomcat's session cookie so this replaces any session cookie the client holds instead of shadowing it
                            SessionCookieConfig cookieConfig = request.getServletContext().getSessionCookieConfig();
                            Cookie sessionCookie = new Cookie(JSESSIONID, session.getId());
                            sessionCookie.setPath(StringUtils.firstNonEmpty(cookieConfig.getPath(), request.getContextPath(), "/"));
                            if (StringUtils.isNotEmpty(cookieConfig.getDomain()))
                                sessionCookie.setDomain(cookieConfig.getDomain());
                            sessionCookie.setHttpOnly(true);
                            if (AppProps.getInstance().isSSLRequired() || request.isSecure())
                                sessionCookie.setSecure(true);
                            response.addCookie(sessionCookie);
                        }
                        request = new SessionReplacingRequest(request, session);
                    }
                }
                else
                {
                    AUTH_LOG.debug("   API key is not a valid session key");
                }
            }
        }

        assert null == request.getUserPrincipal();

        User u = null;

        try
        {
            User sessionUser = getSessionUser(request);

            if (null != sessionUser)
            {
                AUTH_LOG.debug("   Session user present: {}", sessionUser);

                if (!sessionUser.isImpersonated() && "true".equalsIgnoreCase(request.getHeader("LabKey-Disallow-Global-Roles")))
                {
                    sessionUser.setPermissionsContext(DisallowPrivilegedRolesContext.get());
                }

                HttpSession session = request.getSession(false);
                List<AuthenticationValidator> validators = getValidators(session);

                // If we have validators, enumerate them to validate the session user's current login (e.g., smart card is still present)
                if (null != validators)
                {
                    boolean valid = true;

                    // Enumerate all validators on every request (no short circuit) in case the validators have internal state or side effects
                    for (AuthenticationValidator validator : validators)
                    {
                        valid &= validator.test(request);
                    }

                    if (!valid)
                    {
                        // If impersonating, stop so it gets logged
                        if (sessionUser.isImpersonated())
                        {
                            stopImpersonating(request, sessionUser.getPermissionsContext().getFactory());
                            sessionUser = sessionUser.getImpersonatingUser(); // Need to log out the admin
                        }

                        // Now logout the session user
                        logoutUser(request, sessionUser, null);
                        sessionUser = null;
                    }
                }

                u = sessionUser;
            }
            else
            {
                AUTH_LOG.debug("   Session user not present");
            }

            if (null == u && null != basicCredentials)
            {
                u = authenticateBasic(request, basicCredentials);
                if (null != u)
                {
                    AUTH_LOG.debug("   Basic authentication succeeded: {}", u);
                    request.setAttribute(AUTHENTICATION_METHOD, "Basic");
                    // accept Guest as valid credentials from authenticateBasic()
                    return new AuthenticationAttempt(u, request);
                }
                else
                {
                    AUTH_LOG.debug("   Basic authentication failed");
                }
            }

//  We don't register any RequestAuthenticationProvider implementations, so don't bother
//        if (null == u)
//        {
//            u = AuthenticationManager.attemptRequestAuthentication(request);
//        }

            return null == u || u.isGuest() ? null : new AuthenticationAttempt(u, request);
        }
        finally
        {
            AUTH_LOG.debug("Finishing authentication attempt via session, Basic auth, or API key header for request \"{}\". User: {}", request.getRequestURI(), u);
        }
    }

    /**
     * Determine if an API key is present, checking the "apikey" header first, then the deprecated
     * "LabKeyTransformSessionId" cookie (gated behind {@link #FEATUREFLAG_ALLOW_TRANSFORM_SESSION_ID}), and finally
     * the "apikey" GET parameter (supported since SSRS can't be made to use a header, but only if the optional feature
     * flag is enabled). Return the credentials if an API key is present via any of these; otherwise return null.
     * @param request Current request
     * @return First API key found or null if an apikey is not present.
     */
    private static @Nullable Credentials getApiKey(HttpServletRequest request) throws UnsupportedEncodingException
    {
        // Passing via the "apikey" HTTP header is our preferred approach and used by most LabKey client API
        // implementations
        String apiKey = request.getHeader(API_KEY);
        boolean shouldSetSessionCookie = true;

        if (null == apiKey)
        {
            String authorization = request.getHeader("Authorization");
            if (Strings.CI.startsWith(authorization, "Bearer "))
                apiKey = StringUtils.trimToNull(authorization.substring("Bearer ".length()));
        }

        if (null == apiKey)
        {
            // Issue 40482 / GH Issue 1489: Deprecate using 'LabKeyTransformSessionId' cookie in preference for 'apikey'
            // header authentication.
            String transformSessionId = PageFlowUtil.getCookieValue(request.getCookies(), TRANSFORM_SESSION_ID, null);

            if (null != transformSessionId)
            {
                if (OptionalFeatureService.get().isFeatureEnabled(FEATUREFLAG_ALLOW_TRANSFORM_SESSION_ID))
                {
                    apiKey = transformSessionId;
                    AUTH_LOG.warn("Using '" + TRANSFORM_SESSION_ID + "' cookie for authentication is deprecated; use 'apikey' header instead");
                }
                else
                {
                    AUTH_LOG.warn("Rejected deprecated \"" + TRANSFORM_SESSION_ID + "\" cookie authentication attempt; " +
                        "enable the \"Allow script authentication via legacy substitution parameters\" feature flag temporarily, " +
                        "or switch the script to 'apikey' header authentication.");
                }
            }
            else
            {
                // Continue to support "apikey" as a GET parameter only if the optional feature flag is enabled. This
                // supports authentication through SSRS, which can't be made to use BasicAuth, pass cookies, or use HTTP
                // headers.
                Map<String, String> params;
                try
                {
                    // Do not use request.getParameter() since that will consume the POST body, #32711.
                    params = PageFlowUtil.mapFromQueryString(request.getQueryString());
                }
                catch (IllegalArgumentException e)
                {
                    // URLDecoder throws on malformed escapes; AuthFilter maps this to a 400
                    throw new UnsupportedEncodingException(e.getMessage());
                }

                String apiKeyParameter = params.get(API_KEY);

                if (apiKeyParameter != null)
                {
                    if (OptionalFeatureService.get().isFeatureEnabled(FEATURE_FLAG_ALLOW_APIKEY_PARAMETER))
                    {
                        apiKey = apiKeyParameter;
                        shouldSetSessionCookie = false;
                    }
                    else
                    {
                        API_KEY_PARAMETER_WARNING_THROTTLE.execute("Rejected \"" + API_KEY + "\" parameter; " +
                            "enable the \"" + FEATURE_FLAG_ALLOW_APIKEY_PARAMETER_DESCRIPTION + "\" optional feature " +
                            "flag or authenticate via a different approach.");
                    }
                }
                else if (params.get(TRANSFORM_SESSION_ID) != null)
                {
                    String message = "Rejected \"" + TRANSFORM_SESSION_ID + "\" parameter because it's no longer " +
                        "supported. Enable the \"" + FEATURE_FLAG_ALLOW_APIKEY_PARAMETER_DESCRIPTION + "\" optional " +
                        "feature flag and use the \"" + API_KEY + "\" parameter instead.";
                    API_KEY_PARAMETER_WARNING_THROTTLE.execute(message);
                    throw new BadRequestException(message);
                }
            }
        }

        return null != apiKey ? new Credentials(API_KEY, apiKey, shouldSetSessionCookie) : null;
    }

    // Unauthenticated callers can trigger these warnings on every request
    private static final Throttle<String> API_KEY_PARAMETER_WARNING_THROTTLE = new Throttle<>(String.class, "API key parameter warnings", 10, CacheManager.HOUR, AUTH_LOG::warn);

    public static final int SECONDS_PER_DAY = 60*60*24;

    public static abstract class TransformSession implements Closeable
    {
        private final String _apikey;

        protected TransformSession(String apiKey)
        {
            _apikey = apiKey;
        }

        public String getApiKey()
        {
            return _apikey;
        }

        @Override
        public abstract void close();
    }

    private static final class HttpSessionTransformSession extends TransformSession
    {
        /** Creates http session apiKey */
        private HttpSessionTransformSession(@NotNull HttpServletRequest req, @NotNull HttpSession session)
        {
            super(SessionApiKeyManager.get().createKey(req, session));
        }

        @Override
        public void close()
        {
            SessionApiKeyManager.get().invalidateKey(getApiKey());
        }
    }

    private static final class DatabaseTransformSession extends TransformSession
    {
        /** Creates database apiKey */
        private DatabaseTransformSession(@NotNull User user)
        {
            super(ApiKeyManager.get().createKey(user, SECONDS_PER_DAY, "Created for database transform session"));
        }

        @Override
        public void close()
        {
            ApiKeyManager.get().deleteKey(getApiKey());
        }
    }

    /**
     * Works like a standard HTTP session but intended for transform scripts and other API-style usage.
     * Callers must call this in a try-with-resources block to ensure the session is closed (e.g., API key is deleted).
     *
     * This form is intended for background jobs. Prefer using the other form of this method that accepts an
     * HttpSession instead to avoid these limitations:
     * <ul>
     *     <li>inserts the apikey into the database so requires a {@link MutatingApiAction} or
     *     {@link SpringActionController#ignoreSqlUpdates()}</li>
     *     <li>can't be used when impersonating -- see Issue 34580</li>
     * </ul>
     *
     * @return a TransformSession representing the newly created session
     */
    public static @NotNull TransformSession createTransformSession(@NotNull User user)
    {
        return new DatabaseTransformSession(user);
    }

    /**
     * Works like a standard HTTP session but intended for transform scripts and other API-style usage.
     * Callers must call this in a try-with-resources block to ensure the session is closed (e.g., API key is deleted).
     *
     * This form creates a apiKey tied to the user's http session.
     *
     * @return a TransformSession representing the newly created session
     */
    public static @NotNull TransformSession createTransformSession(@NotNull HttpServletRequest req, @NotNull HttpSession session)
    {
        return new HttpSessionTransformSession(req, session);
    }

    /**
     * Works like a standard HTTP session but intended for transform scripts and other API-style usage.
     * Callers must call this in a try-with-resources block to ensure the session is closed (e.g., API key is deleted).
     * @param context A ViewContext or AssayRunUploadContext
     * @return a TransformSession representing the newly created session
     */
    public static @NotNull <T extends ContainerUser & HasHttpRequest> TransformSession createTransformSession(@NotNull T context)
    {
        HttpServletRequest request = context.getRequest();
        if (request != null && !ViewServlet.isMockRequest(request) && request.getSession() != null)
            return createTransformSession(request, request.getSession());
        else
            return createTransformSession(context.getUser());
    }

    public static HttpSession setAuthenticatedUser(HttpServletRequest request, @Nullable AuthenticationResponse response, User user, boolean invalidate)
    {
        SessionHelper.clearSession(request, invalidate, PageFlowUtil.set(WikiTermsOfUseProvider.TERMS_APPROVED_KEY));
        if (!user.isGuest() && request instanceof AuthenticatedRequest)
            ((AuthenticatedRequest)request).convertToLoggedInSession();

        HttpSession newSession = request.getSession(true);
        newSession.setAttribute(USER_ID_KEY, user.getUserId());
        newSession.setAttribute("LABKEY.username", user.getName());

        if (null != response)
        {
            PrimaryAuthenticationConfiguration<?> configuration = response.getConfiguration();
            newSession.setAttribute(PRIMARY_AUTHENTICATION_CONFIGURATION, configuration.getRowId());
            newSession.setAttribute(USER_ATTRIBUTES_KEY, response.getUserAttributeMap());
            newSession.setAttribute(AUTHENTICATION_PROPERTIES, response.getAuthenticationProperties());
            user.getPermissionsContext().modifySession(newSession);
        }

        return newSession;
    }

    public static URLHelper logoutUser(HttpServletRequest request, User user, @Nullable URLHelper returnUrl)
    {
        URLHelper ret = AuthenticationManager.logout(user, request, returnUrl);   // Let AuthenticationProvider clean up auth-specific cookies, etc.
        SessionHelper.clearSession(request, true);
        return ret;
    }

    public static void impersonateUser(ViewContext viewContext, User impersonatedUser, ActionURL returnUrl)
    {
        @Nullable Container project = viewContext.getContainer().getProject();
        User user = viewContext.getUser();

        if (user.hasRootPermission(ImpersonatePermission.class))
            project = null;

        impersonate(viewContext, new UserImpersonationContextFactory(project, user, impersonatedUser, returnUrl));
    }

    public static void impersonateGroup(ViewContext viewContext, Group group, ActionURL returnUrl)
    {
        @Nullable Container project = viewContext.getContainer().getProject();
        impersonate(viewContext, new GroupImpersonationContextFactory(project, viewContext.getUser(), group, returnUrl));
    }

    public static void impersonateRoles(ViewContext viewContext, Collection<Role> newImpersonationRoles, Set<Role> currentImpersonationRoles, ActionURL returnUrl)
    {
        @Nullable Container project = viewContext.getContainer().getProject();
        User user = viewContext.getUser();

        if (user.hasRootPermission(ImpersonatePermission.class))
            project = null;

        impersonate(viewContext, new RoleImpersonationContextFactory(project, user, newImpersonationRoles, currentImpersonationRoles, returnUrl));
    }

    private static void impersonate(ViewContext viewContext, ImpersonationContextFactory factory)
    {
        // Tell the factory to start impersonating
        factory.startImpersonating(viewContext);

        // Stash the factory in session
        HttpServletRequest request = viewContext.getRequest();
        HttpSession session = request.getSession(true);
        session.setAttribute(IMPERSONATION_CONTEXT_FACTORY_KEY, factory);
    }

    public static void stopImpersonating(HttpServletRequest request, ImpersonationContextFactory factory)
    {
        factory.stopImpersonating(request);

        // Remove factory from session
        HttpSession session = request.getSession(true);
        session.removeAttribute(IMPERSONATION_CONTEXT_FACTORY_KEY);
    }

    public static void setValidators(HttpSession session, List<AuthenticationValidator> validators)
    {
        if (validators.isEmpty())
            session.removeAttribute(AUTHENTICATION_VALIDATORS_KEY);
        else
            session.setAttribute(AUTHENTICATION_VALIDATORS_KEY, validators);
    }

    public static @Nullable List<AuthenticationValidator> getValidators(HttpSession session)
    {
        return (List<AuthenticationValidator>)session.getAttribute(AUTHENTICATION_VALIDATORS_KEY);
    }

    public static class NewUserStatus
    {
        private final ValidEmail _email;

        private String _verification;
        private User _user;

        public NewUserStatus(ValidEmail email)
        {
            _email = email;
        }

        public ValidEmail getEmail()
        {
            return _email;
        }

        public boolean isLdapOrSsoEmail()
        {
            return AuthenticationManager.isLdapOrSsoEmail(_email);
        }

        public String getVerification()
        {
            return _verification;
        }

        public void setVerification(String verification)
        {
            _verification = verification;
        }

        public User getUser()
        {
            return _user;
        }

        public void setUser(@NotNull User user)
        {
            _user = user;
        }

        public boolean getHasLogin()
        {
            return null != _verification;
        }
    }

    public static class UserManagementException extends Exception
    {
        private final String _email;

        public UserManagementException(ValidEmail email, String message)
        {
            super(message);
            _email = email.getEmailAddress();
        }

        public UserManagementException(String email, String message)
        {
            super(message);
            _email = email;
        }

        public UserManagementException(ValidEmail email, String message, Exception cause)
        {
            super(message, cause);
            _email = email.getEmailAddress();
        }

        public UserManagementException(ValidEmail email, Exception cause)
        {
            super(cause);
            _email = email.getEmailAddress();
        }

        public UserManagementException(String email, Exception cause)
        {
            super(cause);
            _email = email;
        }

        public String getEmail()
        {
            return _email;
        }
    }

    public static class UserAlreadyExistsException extends UserManagementException
    {
        public UserAlreadyExistsException(ValidEmail email)
        {
            this(email.getEmailAddress());
        }

        public UserAlreadyExistsException(String email)
        {
            super(email, "User already exists");
        }
    }

    /** @param currentUser the user who is adding the new user. Used to set createdBy on the new user record */
    public static NewUserStatus addUser(ValidEmail email, @Nullable User currentUser) throws UserManagementException
    {
        return addUser(email, currentUser, true);
    }

    /**
     * @param currentUser the user who is adding the new user. Used to set createdBy on the new user record
     * @param createLogin false in the case of a new LDAP or SSO user authenticating for the first time, or true
     *                    in any other case (e.g., manually added LDAP user), so we need an additional check below
     *                    to avoid sending verification emails to an LDAP user.
     */
    public static @NotNull NewUserStatus addUser(ValidEmail email, @Nullable User currentUser, boolean createLogin) throws UserManagementException
    {
        if (LimitActiveUsersService.get().isUserLimitReached())
            throw new UserManagementException(email, "User limit has been reached so no more users can be added to this deployment.");

        NewUserStatus status = new NewUserStatus(email);

        if (UserManager.userExists(email))
            throw new UserAlreadyExistsException(email);

        User newUser;
        DbScope scope = core.getSchema().getScope();

        try (Transaction transaction = scope.ensureTransaction())
        {
            try
            {
                Integer userId = null;

                // Add row to Principals
                Map<String, Object> fieldsIn = new HashMap<>();
                fieldsIn.put("Name", email.getEmailAddress());
                fieldsIn.put("Type", PrincipalType.USER.getTypeChar());

                try
                {
                    Map<String, Object> returnMap = Table.insert(currentUser, core.getTableInfoPrincipals(), fieldsIn);
                    userId = asInteger(returnMap.get("UserId"));
                }
                catch (RuntimeSQLException e)
                {
                    if (!"23000".equals(e.getSQLState()))
                    {
                        LOG.debug("createUser: Something failed user: {}", email, e);
                        throw e;
                    }
                }

                // If insert didn't return an id it must already exist... select it
                if (null == userId)
                    userId = new SqlSelector(core.getSchema(),
                            SQLFragment.unsafe("SELECT UserId FROM ").append(core.getTableInfoPrincipals()).unsafeAppend(" WHERE Name = ?",
                           email.getEmailAddress())).getObject(Integer.class);

                if (null == userId)
                {
                    assert false : "User should either exist or not; synchronization problem?";
                    LOG.debug("createUser: Something failed user: {}", email);
                    return null;
                }

                //
                // Add row to Logins table, if needed
                //
                if (createLogin && !status.isLdapOrSsoEmail())
                {
                    String verification = LoginManager.createLogin(userId, email.getEmailAddress());
                    status.setVerification(verification);
                }

                //
                // Add row to UsersData table
                //
                try
                {
                    Map<String, Object> m = new HashMap<>();
                    m.put("UserId", userId);
                    String displayName = displayNameFromEmail(email, userId);
                    m.put("DisplayName", displayName);
                    Table.insert(currentUser, core.getTableInfoUsersData(), m);
                }
                catch (RuntimeSQLException x)
                {
                    if (!"23000".equals(x.getSQLState()))
                    {
                        LOG.debug("createUser: Something failed user: {}", email, x);
                        throw x;
                    }
                }

                UserManager.clearUserList();

                newUser = UserManager.getUser(userId);
                UserManager.fireAddUser(newUser);
            }
            catch (RuntimeSQLException e)
            {
                throw new UserManagementException(email, "Unable to create user.", e);
            }

            if (null == newUser)
                throw new UserManagementException(email, "Couldn't create user.");

            transaction.commit();

            status.setUser(newUser);

            return status;
        }
    }

    private static String displayNameFromEmail(ValidEmail email, Integer userId)
    {
        String displayName;

        if (null != email.getPersonal())
            displayName = email.getPersonal();
        else if (email.getEmailAddress().indexOf("@") > 0)
            displayName = email.getEmailAddress().substring(0, email.getEmailAddress().indexOf("@"));
        else
            displayName = email.getEmailAddress();

        displayName = displayName.replace("."," ");
        displayName = displayName.replace("_"," ");
        displayName = displayName.replace("@"," ");
        displayName = StringUtils.trimToEmpty(displayName);

        SQLFragment select = SQLFragment.unsafe("SELECT UserId FROM ").append(core.getTableInfoUsersData());
        select.unsafeAppend(" WHERE DisplayName = ? AND UserId != ?");
        select.add(displayName);
        select.add(userId);
        Integer existingUserId = new SqlSelector(core.getSchema(), select).getObject(Integer.class);
        if (existingUserId != null)
        {
            displayName += userId;
        }
        return displayName;
    }

    public static void sendEmail(Container c, User fromUser, SecurityMessage message, String to, ActionURL verificationURL, @NotNull Duration linkTimeout) throws ConfigurationException, MessagingException
    {
        MimeMessage m = createMessage(c, fromUser, message, to, verificationURL, linkTimeout);
        MailHelper.send(m, fromUser, c);
    }

    public static void renderEmail(Container c, User fromUser, SecurityMessage message, String to, ActionURL verificationURL, @NotNull Duration linkTimeout, Writer out) throws MessagingException
    {
        MimeMessage m = createMessage(c, fromUser, message, to, verificationURL, linkTimeout);
        MailHelper.renderHtml(m, message.getType(), out);
    }

    private static MimeMessage createMessage(Container c, User fromUser, SecurityMessage message, String to, ActionURL verificationURL, @NotNull Duration linkTimeout) throws MessagingException
    {
        try
        {
            // Issue 33254: only allow Site Admins to see the verification token
            if (message.isMaskToken() && !fromUser.hasSiteAdminPermission())
                verificationURL.replaceParameter("verification", "**********");

            message.setVerificationURL(verificationURL.getURIString());
            message.setLinkTimeout(linkTimeout);
            message.setOriginatingUser(fromUser);
            if (message.getTo() == null)
                message.setTo(to);

            MimeMessage m = message.createMailMessage(c);
            m.addRecipients(Message.RecipientType.TO, to);

            return m;
        }
        catch (UnsupportedEncodingException e)
        {
            throw new MessagingException("Failed to create InternetAddress.", e);
        }
        catch (Exception e)
        {
            throw new MessagingException("Failed to set template context.", e);
        }
    }

    /** @param c assumed to be the root container if none is specified */
    public static Group createGroup(@Nullable Container c, String name, @Nullable User user)
    {
        return createGroup(c, name, user, PrincipalType.GROUP);
    }

    /** @param c assumed to be the root container if none is specified */
    public static Group createGroup(@Nullable Container c, String name, @Nullable User user, PrincipalType type)
    {
        // Consider: add validation rules to enum
        if (type != PrincipalType.GROUP && type != PrincipalType.MODULE)
            throw new IllegalStateException("Can't create a group with type \"" + type + "\"");

        String ownerId;

        if (null == c || c.isRoot())
        {
            ownerId = null;
        }
        else
        {
            ownerId = c.getId();

            // Module groups can be associated with any folder; security groups must be associated with a project
            if (type != PrincipalType.MODULE && !c.isProject())
                throw new IllegalStateException("Security groups can only be associated with a project or the root");
        }

        return createGroup(c, name, user, type, ownerId);
    }

    /** @param c assumed to be the root container if none is specified */
    public static Group createGroup(@Nullable Container c, String name, @Nullable User user, PrincipalType type, String ownerId)
    {
        c = c == null ? ContainerManager.getRoot() : c;
        Group group = new Group(type);
        group.setName(StringUtils.trimToNull(name));
        group.setOwnerId(ownerId);
        group.setContainer(c.isRoot() ? null : c.getId());

        if (null == group.getName())
            throw new IllegalArgumentException("Group can not have blank name");

        String valid = UserManager.validGroupName(group.getName(), group.getPrincipalType());
        if (null != valid)
            throw new IllegalArgumentException(valid);

        if (groupExists(c, group.getName(), group.getOwnerId()))
            throw new IllegalArgumentException("Group '" + group.getName() + "' already exists");

        try (DbScope.Transaction t = core.getSchema().getScope().ensureTransaction())
        {
            group = Table.insert(null, core.getTableInfoPrincipals(), group);
            GroupAuditProvider.GroupAuditEvent event = new GroupAuditProvider.GroupAuditEvent(c,
                    "A new security group named " + name + " was created.",
                    group);
            AuditLogService.get().addEvent(user, event);
            t.commit();
        }
        finally
        {
            ProjectAndSiteGroupsCache.uncache(c);
        }

        return group;
    }

    // Case-insensitive existence check -- disallows groups that differ only by case
    private static boolean groupExists(Container c, String groupName, String ownerId)
    {
        return null != getGroupId(c, groupName, ownerId, false);
    }

    public static void renameGroup(Group group, String newName, User currentUser)
    {
        try (DbScope.Transaction t = core.getSchema().getScope().ensureTransaction())
        {
            String oldName = group.getName();
            if (group.isSystemGroup())
                throw new IllegalArgumentException("System groups may not be renamed!");
            Container c = null == group.getContainer() ? null : ContainerManager.getForId(group.getContainer());
            if (StringUtils.isEmpty(newName))
                throw new IllegalArgumentException("Name is required (may not be blank)");
            String valid = UserManager.validGroupName(newName, group.getPrincipalType());
            if (null != valid)
                throw new IllegalArgumentException(valid);
            if (null != getGroupId(c, newName, false))
                throw new IllegalArgumentException("Cannot rename group '" + group.getName() + "' to '" + newName + "' because that name is already used by another group!");

            Table.update(currentUser, core.getTableInfoPrincipals(), Collections.singletonMap("name", newName), group.getUserId());

            GroupAuditProvider.GroupAuditEvent event = new GroupAuditProvider.GroupAuditEvent(c == null ? ContainerManager.getRoot(): c,
                    "The security group named '" + oldName + "' was renamed to '" + newName + "'.",
                    group);
            AuditLogService.get().addEvent(currentUser, event);

            t.commit();
        }
        finally
        {
            GroupCache.uncache(group.getUserId());
        }
    }

    public static void deleteGroup(@NotNull Group group, @NotNull User user)
    {
        deleteGroup(group.getUserId(), user);
    }

    static void deleteGroup(int groupId, User user)
    {
        Group group = getGroup(groupId);
        if (null == group)
            return;

        if (group.isSystemGroup())
            throw new IllegalArgumentException("The system groups cannot be deleted.");

        try (Transaction transaction = core.getScope().ensureTransaction())
        {
            // NOTE: Most code can not tell the difference between a non-existent SecurityPolicy and an empty SecurityPolicy
            // NOTE: Both are treated as meaning "inherit", we don't want to accidentally create an empty security policy
            // TODO: create an explicit inherit bit on policy (or distinguish undefined/empty)

            SQLFragment sqlf = SQLFragment.unsafe("SELECT DISTINCT ResourceId FROM ").append(core.getTableInfoRoleAssignments()).unsafeAppend(" WHERE UserId = ?", groupId);
            List<String> resources = new SqlSelector(core.getSchema().getScope(), sqlf).getArrayList(String.class);

            Table.delete(core.getTableInfoRoleAssignments(), new SimpleFilter(FieldKey.fromParts("UserId"), groupId));

            // make sure we didn't empty out any policies completely
            // NOTE: we can almost do this with SecurityPolicy objects, but we don't have any SecurableResource objects
            // NOTE: handy, so we'd have to rework the API/caching a bit

            FieldKey resourceId = new FieldKey(null, "resourceid");
            for (String id : resources)
            {
                SimpleFilter f = new SimpleFilter(resourceId, id);
                if (!new TableSelector(core.getTableInfoRoleAssignments(), f, null).exists())
                {
                    SQLFragment insert = SQLFragment.unsafe("INSERT INTO ").append(core.getTableInfoRoleAssignments()).unsafeAppend(" (resourceid, userid, role) VALUES (?, -3, 'org.labkey.api.security.roles.NoPermissionsRole')", id);
                    new SqlExecutor(core.getSchema()).execute(insert);
                }
            }

            Filter groupFilter = new SimpleFilter(FieldKey.fromParts("GroupId"), groupId);
            Table.delete(core.getTableInfoMembers(), groupFilter);

            Filter principalsFilter = new SimpleFilter(FieldKey.fromParts("UserId"), groupId);
            Table.delete(core.getTableInfoPrincipals(), principalsFilter);
            Container c = ContainerManager.getForId(group.getContainer());

            // Clear caches immediately (before the last root admin check) and again after commit/rollback
            transaction.addCommitTask(() -> {
                GroupCache.uncache(groupId);
                ProjectAndSiteGroupsCache.uncache(c);
                // 20329 SecurityPolicy cache still has the role assignments for deleted groups.
                SecurityPolicyManager.notifyPolicyChanges(resources);
                // Invalidate all computed group lists
                GroupMembershipCache.handleGroupChange(group, group);
            }, CommitTaskOption.IMMEDIATE, CommitTaskOption.POSTCOMMIT, CommitTaskOption.POSTROLLBACK);

            if (!group.isProjectGroup())
                ensureAtLeastOneRootAdminExists();

            GroupAuditProvider.GroupAuditEvent event = new GroupAuditProvider.GroupAuditEvent(
                    c == null ? ContainerManager.getRoot() : c,
                    "The security group named " + group.getName() + " was deleted.",
                    group);
            AuditLogService.get().addEvent(user, event);

            transaction.commit();
        }
    }

    public static void deleteGroups(Container c, @Nullable PrincipalType type, User user)
    {
        if (!(null == type || type == PrincipalType.GROUP || type == PrincipalType.MODULE))
            throw new IllegalArgumentException("Illegal group type: " + type);

        if (c.isRoot())
            throw new IllegalArgumentException("Should not call deleteGroups() on the root");

        String typeString = (null == type ? "%" : String.valueOf(type.getTypeChar()));
        new SqlSelector(core.getSchema(), SQLFragment.unsafe("SELECT UserId FROM ").append(core.getTableInfoPrincipals())
            .unsafeAppend("\tWHERE Container=? AND Type LIKE ?", c, typeString)).stream(Integer.class)
            .forEach((g) -> SecurityManager.deleteGroup(g, user));
    }

    public static void deleteMembers(Group group, Collection<UserPrincipal> membersToDelete)
    {
        int groupId = group.getUserId();

        if (membersToDelete != null && !membersToDelete.isEmpty())
        {
            if (group.isSystemGroup())
                throw new IllegalArgumentException("Can't remove a member from the " + group.getName() + " group");

            SQLFragment sql = SQLFragment.unsafe(
            "DELETE FROM ").append(core.getTableInfoMembers()).unsafeAppend("\nWHERE GroupId = ? AND UserId ");
            sql.add(groupId);
            List<Integer> userIds = new ArrayList<>(membersToDelete.size());
            for (UserPrincipal userPrincipal : membersToDelete)
            {
                userIds.add(userPrincipal.getUserId());
            }
            core.getSqlDialect().appendInClauseSql(sql, userIds);

            try (Transaction transaction = core.getScope().ensureTransaction())
            {
                new SqlExecutor(core.getSchema()).execute(sql);

                // Clear caches immediately (before the last root admin check) and again after commit/rollback
                transaction.addCommitTask( () -> {
                    for (UserPrincipal member : membersToDelete)
                        GroupMembershipCache.handleGroupChange(group, member);
                }, CommitTaskOption.IMMEDIATE, CommitTaskOption.POSTCOMMIT, CommitTaskOption.POSTROLLBACK);

                transaction.addCommitTask( () -> {
                    for (UserPrincipal member : membersToDelete)
                        fireDeletePrincipalFromGroup(group.getUserId(), member);
                }, CommitTaskOption.POSTCOMMIT);

                if (!group.isProjectGroup())
                    ensureAtLeastOneRootAdminExists();

                transaction.commit();
            }
        }
    }

    public static void deleteMember(Group group, UserPrincipal principal)
    {
        deleteMembers(group, Set.of(principal));
    }

    /**
     * Throws if the site has no Site Admins, no Application Admins, and no Impersonating Troubleshooters
     */
    public static void ensureAtLeastOneRootAdminExists()
    {
        List<User> siteAdmins = getUsersWithOneOf(ContainerManager.getRoot(), Set.of(ROOT_ADMIN_PERMISSION));
        if (siteAdmins.isEmpty())
        {
            // Skip the check while bootstrapping since some policies are saved before any Site Admins exist
            boolean bootstrapping = ModuleLoader.getInstance().isNewInstall() && !ModuleLoader.getInstance().isStartupComplete();
            if (!bootstrapping)
                throw new UnauthorizedException("You can't remove the last root administrator from the site");
        }
    }

    // A permission class that uniquely identifies the root admins, of which we insist there must be at least one
    public static final Class<? extends Permission> ROOT_ADMIN_PERMISSION = ImpersonatePermission.class;

    public static boolean isRootAdmin(User user)
    {
        return user.hasRootPermission(ROOT_ADMIN_PERMISSION);
    }

    // Returns a list of errors
    public static List<String> addMembers(Group group, Collection<? extends UserPrincipal> principals)
    {
        List<String> errors = new LinkedList<>();

        for (UserPrincipal principal : principals)
        {
            try
            {
                addMember(group, principal);
            }
            catch (InvalidGroupMembershipException e)
            {
                errors.add(principal.getName() + ": " + e.getMessage());
            }
        }

        return errors;
    }

    // Add a single user/group to a single group
    public static void addMember(Group group, UserPrincipal principal) throws InvalidGroupMembershipException
    {
        addMember(group, principal, null);
    }

    // Internal only; used by junit test
    static void addMember(Group group, UserPrincipal principal, @Nullable Runnable afterAddRunnable) throws InvalidGroupMembershipException
    {
        String errorMessage = getAddMemberError(group, principal);

        if (null != errorMessage)
            throw new InvalidGroupMembershipException(errorMessage);

        addMemberWithoutValidation(group, principal);

        if (null != afterAddRunnable)
            afterAddRunnable.run();

        // If we added a group then check for circular relationship... we check this above, but it's possible that
        // another thread concurrently made a change that introduced a cycle. If so, revert the add.
        if (principal instanceof Group && hasCycle(group))
        {
            deleteMember(group, principal);
            throw new InvalidGroupMembershipException(CIRCULAR_GROUP_ERROR_MESSAGE);
        }
    }

    // Internal only; used by junit test
    static void addMemberWithoutValidation(Group group, UserPrincipal principal)
    {
        SqlExecutor executor = new SqlExecutor(core.getSchema()).setLogLevel(Level.ERROR);   // Don't log warnings (e.g., constraint violations)

        try
        {
            executor.execute(SQLFragment.unsafe("INSERT INTO ").append(core.getTableInfoMembers()).unsafeAppend(" (UserId, GroupId) VALUES (?, ?)", principal.getUserId(), group.getUserId()));
        }
        catch (DataIntegrityViolationException e)
        {
            // Assume this is a race condition and ignore, see #14795
            LOG.warn("Member could not be added: {}", e.getMessage());
        }

        fireAddPrincipalToGroup(group, principal);
    }

    // True if current group relationships cycle through root. Does NOT detect all cycles in the group graph nor even
    // in the subgraph represented by root, just the ones that that link back to root itself.
    private static boolean hasCycle(Group root)
    {
        HashSet<Integer> groupSet = new HashSet<>();
        LinkedList<Integer> recurse = new LinkedList<>();
        recurse.add(root.getUserId());

        while (!recurse.isEmpty())
        {
            int id = recurse.removeFirst();
            groupSet.add(id);

            for (int g : GroupMembershipCache.getGroupMemberships(id))
            {
                if (g == root.getUserId())
                    return true;

                if (!groupSet.contains(g))
                    recurse.addLast(g);
            }
        }

        return false;
    }

    public static <K extends UserPrincipal> Collection<K> getValidPrincipals(Group group, Collection<K> candidates)
    {
        Collection<K> valid = new LinkedList<>();
        if (null == group)
            return valid;

        // One load of the group's members beats a membership lookup per candidate, since callers may pass every active user
        PrincipalArray members = GroupMembershipCache.getGroupMembers(group);

        // don't suggest groups that will result in errors (i.e. circular relation, already member, etc.)
        for (K candidate : candidates)
        {
            if (null == getAddMemberError(group, candidate, p -> members.contains(p.getUserId())))
                valid.add(candidate);
        }

        return valid;
    }

    // Return an error message if principal can't be added to the group, otherwise return null
    public static String getAddMemberError(Group group, UserPrincipal principal)
    {
        // The principal's own memberships are small; the group's member list may be huge
        return getAddMemberError(group, principal, p -> GroupMembershipCache.getGroupMemberships(p.getUserId()).contains(group.getUserId()));
    }

    private static String getAddMemberError(Group group, UserPrincipal principal, Predicate<UserPrincipal> isMember)
    {
        if (null == group)
            return NULL_GROUP_ERROR_MESSAGE;

        if (null == principal)
            return NULL_PRINCIPAL_ERROR_MESSAGE;

        if (group.isGuests() || group.isUsers())
            return "Can't add a member to the " + group.getName() + " group";

        if (isMember.test(principal))
            return ALREADY_A_MEMBER_ERROR_MESSAGE;

        // End of checks for a user
        if (principal instanceof User)
            return null;

        // We're adding a group, so do some additional validation checks

        Group newMember = (Group)principal;

        if (group.equals(newMember))
            return ADD_GROUP_TO_ITSELF_ERROR_MESSAGE;

        if (newMember.isSystemGroup())
            return ADD_SYSTEM_GROUP_ERROR_MESSAGE;

        if (group.isProjectGroup())
        {
            if (newMember.isProjectGroup() && !group.getContainer().equals(newMember.getContainer()))
                return DIFFERENT_PROJECTS_ERROR_MESSAGE;
        }
        else
        {
            if (newMember.isProjectGroup())
                return PROJECT_TO_SITE_ERROR_MESSAGE;
        }

        if (group.getGroups().contains(newMember.getUserId()))
            return CIRCULAR_GROUP_ERROR_MESSAGE;

        return null;
    }

    // Site groups are first (if included) followed by project groups. Each list is sorted by name (case-insensitive).
    public static @NotNull List<Group> getGroups(@Nullable Container project, boolean includeGlobalGroups)
    {
        if (null != project)
            return ProjectAndSiteGroupsCache.getProjectGroups(project, includeGlobalGroups);
        else
            return ProjectAndSiteGroupsCache.getSiteGroups();
    }

    @Nullable
    public static Group getGroup(int groupId)
    {
        return GroupCache.get(groupId);
    }

    @Nullable
    public static UserPrincipal getPrincipal(int id)
    {
        UserPrincipal principal = UserManager.getUser(id);
        return null != principal ? principal : getGroup(id);
    }

    /** This will preferentially return project users/groups. If no principal is found at the project level and includeSiteGroups=true, it will check site groups */
    @Nullable
    public static UserPrincipal getPrincipal(String name, Container container, boolean includeSiteGroups)
    {
        UserPrincipal up = getPrincipal(name, container);
        if (up != null || !includeSiteGroups)
        {
            return up;
        }

        return getPrincipal(name, null);
    }

    public static UserPrincipal getPrincipal(String name, Container container)
    {
        Integer id = getGroupId(container, name, false);

        if (null != id)
        {
            return getGroup(id);
        }
        else
        {
            try
            {
                return UserManager.getUser(new ValidEmail(name));
            }
            catch(InvalidEmailException e)
            {
                return null;
            }
        }
    }

    /**
     * Returns a list of Group objects to which the user belongs in the specified container.
     * @param c The container
     * @param u The user
     * @return The list of groups that u belong to in container c
     */
    public static List<Group> getGroups(@NotNull Container c, User u)
    {
        final Container proj = c.isRoot() ? c : c.getProject();

        return u.getGroups().stream()
            .filter(id -> id != u.getUserId()) //ignore user as group
            .map(SecurityManager::getGroup)
            .filter(g -> null != g && (null == g.getContainer() || g.getContainer().equals(proj.getId()))) // Only global groups or groups in this project
            .toList();
    }

    // Returns comma-separated list of group names this user belongs to in this container
    public static HtmlString getGroupList(Container c, User u)
    {
        Container proj = c.getProject();

        if (null == proj || u == null)
            return HtmlString.EMPTY_STRING;

        StringBuilder groupList = new StringBuilder();
        String sep = "";

        for (int groupId : u.getGroups())
        {
            // Ignore Guest, Users, Admins, and user's own id
            if (groupId > 0 && groupId != u.getUserId())
            {
                Group g = getGroup(groupId);

                if (null == g)
                    continue;

                // Only site groups or groups in this project (issue 12026)
                if (!g.isProjectGroup() || g.getContainer().equals(proj.getId()))
                {
                    groupList.append(sep);
                    groupList.append(g.getName());
                    sep = ", ";
                }
            }
        }

        return HtmlString.of(groupList.toString());
    }

    /** Returns the requested direct members of this group (non-recursive) */
    public static @NotNull <P extends UserPrincipal> Set<P> getGroupMembers(Group group, MemberType<P> memberType)
    {
        Set<P> principals = new LinkedHashSet<>();
        PrincipalArray members = GroupMembershipCache.getGroupMembers(group);
        addMembers(principals, members, memberType);

        return principals;
    }

    /** Returns the members of this group dictated by memberType, including those in subgroups (recursive) */
    public static @NotNull <P extends UserPrincipal> Set<P> getAllGroupMembers(Group group, MemberType<P> memberType)
    {
        return getAllGroupMembers(group, memberType, false);
    }

    /** Returns the members of this group dictated by memberType, including those in subgroups (recursive). If group is all site users
     * and returnSiteUsers is false, return empty set */
    public static @NotNull <P extends UserPrincipal> Set<P> getAllGroupMembers(Group group, MemberType<P> memberType, boolean returnSiteUsers)
    {
        Set<Group> visitedGroups = new HashSet<>();
        Set<P> members = new LinkedHashSet<>();
        LinkedList<Group> pendingGroups = new LinkedList<>();
        pendingGroups.add(group);

        while (!pendingGroups.isEmpty())
        {
            Group next = pendingGroups.removeFirst();

            // In nested groups, a group could be present multiple times at different levels, so track visited
            // groups and skip some work if we've already seen this group.
            if (visitedGroups.add(next))
            {
                // 19532 Site user group membership is not explicitly defined in the core.Members table, so that
                // group always returned empty set. Allow a special case of returning real set if explicitly requested.
                if (next.isUsers() && returnSiteUsers)
                {
                    addMembers(members, UserManager.getUserIds(), memberType);
                }
                else
                {
                    PrincipalArray pa = GroupMembershipCache.getGroupMembers(next);
                    // Consider: optimize with a single loop
                    addMembers(members, pa, memberType);
                    addMembers(pendingGroups, pa, MemberType.GROUPS);
                }
            }
        }

        return members;
    }

    private static <P extends UserPrincipal> void addMembers(Collection<P> principals, List<Integer> ids, MemberType<P> memberType)
    {
        ids.stream()
            .map(memberType::getPrincipal)
            .filter(Objects::nonNull)
            .forEach(principals::add);
    }

    private static <P extends UserPrincipal> void addMembers(Collection<P> principals, PrincipalArray members, MemberType<P> memberType)
    {
        addMembers(principals, members.getList(), memberType);
    }

    // get the list of group members that do not need to be direct members because they are a member of a member group (i.e. groups-in-groups)
    public static Map<UserPrincipal, List<UserPrincipal>> getRedundantGroupMembers(Group group)
    {
        Map<UserPrincipal, List<UserPrincipal>> redundantMembers = new HashMap<>();
        Set<UserPrincipal> origMembers = getGroupMembers(group, MemberType.ALL_GROUPS_AND_USERS);
        LinkedList<UserPrincipal> visited = new LinkedList<>();
        for (Group memberGroup : getGroupMembers(group, MemberType.GROUPS))
        {
            visited.addLast(memberGroup);
            checkForRedundantMembers(memberGroup, origMembers, redundantMembers, visited);
            visited.removeLast();
        }
        return redundantMembers;
    }

    private static void checkForRedundantMembers(Group group, Set<UserPrincipal> origMembers, Map<UserPrincipal, List<UserPrincipal>> redundantMembers, LinkedList<UserPrincipal> visited)
    {
        Set<UserPrincipal> members = getGroupMembers(group, MemberType.ALL_GROUPS_AND_USERS);

        for (UserPrincipal principal : members)
        {
            visited.addLast(principal);
            if (origMembers.contains(principal))
            {
                if (!redundantMembers.containsKey(principal))
                    redundantMembers.put(principal, new LinkedList<>(visited));
            }
            else if (principal instanceof Group)
            {
                checkForRedundantMembers((Group)principal, origMembers, redundantMembers, visited);
            }
            visited.removeLast();
        }
    }

    /**
     * With groups-in-groups, a user/group can have multiple pathways of membership to another group
     * (i.e. a is a member of b which is a member of d, and a is a member of c which is a member of d)
     * store each membership pathway as a list of groups and return the set of memberships
     * @param principal The user/group to check membership
     * @param group The root group to find membership pathways for the provided principal
     * @return Set of membership pathways (each as a list of groups)
     */
    public static Set<List<UserPrincipal>> getMembershipPathways(UserPrincipal principal, Group group)
    {
        Set<List<UserPrincipal>> memberships = new HashSet<>();
        if (principal.isInGroup(group.getUserId()))
        {
            LinkedList<UserPrincipal> visited = new LinkedList<>();
            visited.add(group);
            checkForMembership(principal, group, visited, memberships);
        }

        return memberships;
    }

    /**
     * Recursive function to check for membership pathways between two principals
     * @param principal User/Group to check if it has a pathway to the given group
     * @param group Group to check if the user/group is a member
     * @param visited List of groups/users for the given pathway
     * @param memberships The set of membership pathways between the original principals 
     */
    private static void checkForMembership(UserPrincipal principal, Group group, LinkedList<UserPrincipal> visited, Set<List<UserPrincipal>> memberships)
    {
        for (UserPrincipal member : getGroupMembers(group, MemberType.ALL_GROUPS_AND_USERS))
        {
            if (visited.contains(member))
                continue;

            if (member.equals(principal))
            {
                visited.addLast(member);
                memberships.add(new LinkedList<>(visited));
                visited.removeLast();
                break;
            }
        }

        for (Group member : getGroupMembers(group, MemberType.GROUPS))
        {
            if (visited.contains(member) || member.equals(principal))
                continue;

            visited.addLast(member);
            checkForMembership(principal, member, visited, memberships);
            visited.removeLast();
        }
    }

    /**
     * Used to get the display HTML for hovering over a group in the Admin reports
     * Example:
     * Joe is a member of Group A
     *   Which is a member of Group B
     *     Which is a member of Group C
     *       Which is assigned the Reader role
     * @param paths The set of membership paths between a user and the given group
     * @param userDisplay The string to display in the user portion of the display (likely email address or display name)
     * @param role The name of the role the group has in the container for the admin report
     * @return String HTML for the hover display
     */
    public static String getMembershipPathwayHTMLDisplay(Set<List<UserPrincipal>> paths, String userDisplay, String role)
    {
        StringBuilder sb = new StringBuilder();
        for (List<UserPrincipal> path : paths)
        {
            // add an extra line if there are > 1 paths displayed
            if (!sb.isEmpty())
                sb.append("<BR/>");

            StringBuilder spacer = new StringBuilder();
            for (int i = path.size()-1; i > 0 ; i--)
            {
                String beginTxt = (i == path.size()-1 ? PageFlowUtil.filter(userDisplay) : "Which");
                sb.append(spacer).append(beginTxt).append(" is a member of ").append("<strong>").append(PageFlowUtil.filter(path.get(i-1).getName())).append("</strong>");
                sb.append("<BR/>");
                spacer.append("&nbsp;&nbsp;&nbsp;");
            }
            sb.append(spacer).append("Which is assigned the ").append(PageFlowUtil.filter(role)).append(" role");
            sb.append("<BR/>");
        }
        return sb.toString();
    }

    /**
     * @return an immutable list of active Users who have been assigned all the requested permissions in the given container
     */
    public static List<User> getUsersWithPermissions(Container c, Set<Class<? extends Permission>> perms)
    {
        // No cache right now, but performance seems fine. After the user list and policy are cached, no other queries occur.
        return UserManager.getActiveUsers().stream()
            .filter(user -> hasAllPermissions(null, c, user, perms, Set.of()))
            .toList();
    }

    /**
     * @return an immutable list of Users who have been assigned any of the requested permissions in the given container
     */
    public static List<User> getUsersWithOneOf(Container c, Set<Class<? extends Permission>> perms)
    {
        return UserManager.getActiveUsers().stream()
            .filter(user -> hasAnyPermissions(null, c, user, perms, Set.of()))
            .toList();
    }

    /** Returns both users and groups, but direct members only (not recursive) */
    public static List<Pair<Integer, String>> getGroupMemberNamesAndIds(String path, boolean includeInactive)
    {
        Integer groupId = getGroupId(path);
        if (groupId == null)
            return Collections.emptyList();
        else
            return getGroupMemberNamesAndIds(groupId, includeInactive);
    }
    
    /** Returns both users and groups, but direct members only (not recursive) */
    public static List<Pair<Integer, String>> getGroupMemberNamesAndIds(Integer groupId, boolean includeInactive)
    {
        final List<Pair<Integer, String>> members = new ArrayList<>();

        if (groupId != null && groupId == Group.groupUsers)
        {
            // Special-case site users group, which isn't maintained in the database
            for (User user : UserManager.getActiveUsers())
            {
                members.add(new Pair<>(user.getUserId(), user.getEmail()));
            }
        }
        else
        {
            SQLFragment sqlFragment = SQLFragment.unsafe("SELECT Users.UserId, Users.Name\n" +
                    "FROM ").append(core.getTableInfoMembers()).unsafeAppend(" JOIN ").append(core.getTableInfoPrincipals()).unsafeAppend(" Users ON ").append(core.getTableInfoMembers()).unsafeAppend(".UserId = Users.UserId\n" +
                    "WHERE GroupId = ?", groupId);
            if (includeInactive)
            {
                sqlFragment.unsafeAppend("\nORDER BY Users.Name");
            }
            else
            {
                sqlFragment.unsafeAppend(" AND Active=?" + "\nORDER BY Users.Name", true);
            }
            new SqlSelector(core.getSchema(), sqlFragment).forEach(rs -> members.add(new Pair<>(rs.getInt(1), rs.getString(2))));
        }

        return members;
    }

    /** Returns both users and groups, but direct members only (not recursive) */
    public static String[] getGroupMemberNames(Integer groupId)
    {
        List<Pair<Integer, String>> members = getGroupMemberNamesAndIds(groupId, false);
        String[] names = new String[members.size()];
        int i = 0;
        for (Pair<Integer, String> member : members)
            names[i++] = member.getValue();
        return names;
    }

    /** Takes string such as "/test/subfolder/Users" and returns groupId */
    public static Integer getGroupId(String extraPath)
    {
        if (null == extraPath)
            return null;
        
        if (extraPath.startsWith("/"))
            extraPath = extraPath.substring(1);

        int slash = extraPath.lastIndexOf('/');
        String group = extraPath.substring(slash + 1);
        Container c = null;
        if (slash != -1)
        {
            String path = extraPath.substring(0, slash);
            c = ContainerManager.getForPath(path);
            if (null == c)
            {
                throw new NotFoundException();
            }
        }

        return getGroupId(c, group);
    }

    /** Takes Container (or null for root) and group name; returns groupId */
    public static Integer getGroupId(@Nullable Container c, String group)
    {
        return getGroupId(c, group, null, true);
    }

    /** Takes Container (or null for root) and group name; returns groupId */
    public static Integer getGroupId(@Nullable Container c, String group, boolean throwOnFailure)
    {
        return getGroupId(c, group, null, throwOnFailure);
    }

    public static Integer getGroupId(@Nullable Container c, String groupName, @Nullable String ownerId, boolean throwOnFailure)
    {
        SQLFragment sql = SQLFragment.unsafe("SELECT UserId FROM ").append(core.getTableInfoPrincipals()).unsafeAppend(" WHERE Type != 'u' AND LOWER(Name) = ? AND Container ");
        sql.add(groupName.toLowerCase());

        if (c == null || c.isRoot())
        {
            sql.unsafeAppend("IS NULL");
        }
        else
        {
            sql.unsafeAppend("= ?");
            sql.add(c.getId());
            if (ownerId == null)
                ownerId = c.isRoot() ? null : c.getId();
        }

        if (ownerId == null)
        {
            sql.unsafeAppend(" AND OwnerId IS NULL");
        }
        else
        {
            sql.unsafeAppend(" AND OwnerId = ?");
            sql.add(ownerId);
        }

        Integer groupId = new SqlSelector(core.getSchema(), sql).getObject(Integer.class);

        if (groupId == null && throwOnFailure)
        {
            throw new NotFoundException("Group not found: " + groupName);
        }

        return groupId;
    }

    public interface ViewFactory
    {
        @Nullable HttpView<?> createView(ViewContext context);
    }

    // Modules register a factory to add module-specific ui to the permissions page
    public static void addViewFactory(ViewFactory vf)
    {
        VIEW_FACTORIES.add(vf);
    }

    public static List<ViewFactory> getViewFactories()
    {
        return VIEW_FACTORIES;
    }

    public interface TermsOfUseProvider
    {
        /**
         * If a provider's terms are active and the user hasn't yet agreed to them then
         * the provider redirects to its terms action by throwing a RedirectException.
         * @param context the current ViewContext
         * @param isBasicAuth is this a Basic authentication scenario?
         * @throws RedirectException if provider determines that terms still need to be accepted
         */
        void verifyTermsOfUse(ViewContext context, boolean isBasicAuth) throws RedirectException;
    }

    // Modules register a factory to add module-specific ui to the permissions page
    public static void addTermsOfUseProvider(TermsOfUseProvider provider)
    {
        TERMS_OF_USE_PROVIDERS.add(provider);
    }

    public static List<TermsOfUseProvider> getTermsOfUseProviders()
    {
        return TERMS_OF_USE_PROVIDERS;
    }

    public static List<ValidEmail> normalizeEmails(String[] rawEmails, List<String> invalidEmails)
    {
        if (rawEmails == null || rawEmails.length == 0)
            return Collections.emptyList();
        return normalizeEmails(Arrays.asList(rawEmails), invalidEmails);
    }

    public static List<ValidEmail> normalizeEmails(List<String> rawEmails, List<String> invalidEmails)
    {
        if (rawEmails == null || rawEmails.isEmpty())
            return Collections.emptyList();

        List<ValidEmail> emails = new ArrayList<>(rawEmails.size());

        for (String rawEmail : rawEmails)
        {
            if (null == (rawEmail=StringUtils.trimToNull(rawEmail)))
                continue;
            try
            {
                emails.add(new ValidEmail(rawEmail));
            }
            catch(InvalidEmailException e)
            {
                invalidEmails.add(rawEmail);
            }
        }

        return emails;
    }

    public static SecurityMessage getRegistrationMessage(String mailPrefix, boolean isAdminCopy)
    {
        SecurityMessage sm = new SecurityMessage(isAdminCopy);
        Class<? extends RegistrationEmailTemplate> templateClass = isAdminCopy ? RegistrationAdminEmailTemplate.class : RegistrationEmailTemplate.class;
        SecurityEmailTemplate et = EmailTemplateService.get().getEmailTemplate(templateClass);
        sm.setMessagePrefix(mailPrefix);
        sm.setEmailTemplate(et);
        sm.setType("User Registration Email");

        return sm;
    }

    public static SecurityMessage getResetMessage(boolean isAdminCopy)
    {
        return getResetMessage(isAdminCopy, null, null);
    }

    public static SecurityMessage getResetMessage(boolean isAdminCopy, User user, String provider)
    {
        if (provider != null)
        {
            ResetPasswordProvider resetProvider = AuthenticationManager.getResetPasswordProvider(provider);
            if (resetProvider != null)
            {
                SecurityMessage sm = resetProvider.getAPIResetPasswordMessage(user, isAdminCopy);
                if (sm != null)
                    return sm;
            }
        }
        return getDefaultResetMessage(isAdminCopy);
    }

    private static SecurityMessage getDefaultResetMessage(boolean isAdminCopy)
    {
        SecurityMessage sm = new SecurityMessage(isAdminCopy);
        Class<? extends PasswordResetEmailTemplate> templateClass = isAdminCopy ? PasswordResetAdminEmailTemplate.class : PasswordResetEmailTemplate.class;
        SecurityEmailTemplate et = EmailTemplateService.get().getEmailTemplate(templateClass);
        sm.setEmailTemplate(et);
        sm.setType("Reset Password Email");
        return sm;
    }

    public static HtmlString addUser(ViewContext context, ValidEmail email, boolean sendMail, String mailPrefix) throws Exception
    {
        return addUser(context, email, sendMail, mailPrefix, null, null, true);
    }

    /**
     * @return null if the user already exists, or a message indicating success/failure
     */
    public static HtmlString addUser(ViewContext context, ValidEmail email, boolean sendMail, String mailPrefix, @Nullable List<Pair<String, String>> extraParameters, String provider, boolean isAddUser) throws Exception
    {
        if (UserManager.userExists(email))
        {
            return null;
        }

        HtmlStringBuilder message = HtmlStringBuilder.of();
        NewUserStatus newUserStatus;

        ActionURL messageContentsURL = null;
        User currentUser = context.getUser();
        boolean emailFailure = false;

        try
        {
            newUserStatus = addUser(email, currentUser);

            if (newUserStatus.getHasLogin() && sendMail)
            {
                Container c = context.getContainer();
                messageContentsURL = PageFlowUtil.urlProvider(SecurityUrls.class).getShowRegistrationEmailURL(c, newUserStatus.getUser(), mailPrefix);

                sendRegistrationEmail(context, email, mailPrefix, newUserStatus, extraParameters, provider, isAddUser);
            }

            User newUser = newUserStatus.getUser();

            if (newUserStatus.isLdapOrSsoEmail())
            {
                message.append(newUser.getEmail()).append(" added as a new user to the system and NOT emailed since this user will be authenticated via LDAP or SSO.");
                UserManager.addToUserHistory(newUser, newUser.getEmail() + " was added to the system NOT emailed since this user will be authenticated via LDAP or SSO.");
            }
            else if (sendMail)
            {
                message.append(email.getEmailAddress()).append(" added as a new user to the system and emailed successfully.");
                UserManager.addToUserHistory(newUser, newUser.getEmail() + " was added to the system. Verification email was sent successfully.");
            }
            else
            {
                message.append(email.getEmailAddress()).append(" added as a new user to the system, but no email was sent.");

                // Issue 33254: only allow Site Admins to see the verification URL
                if (currentUser.hasSiteAdminPermission())
                {
                    message.append("  Click ");
                    message.unsafeAppend("<a href=\"");
                    message.append(LoginManager.createVerificationURL(context.getContainer(), newUser, newUserStatus.getVerification(), extraParameters).toString());
                    message.unsafeAppend("\" target=\"_blank\">here</a>");
                    message.append(" to change the password from the random one that was assigned.");
                }

                UserManager.addToUserHistory(newUser, newUser.getEmail() + " was added to the system and the administrator chose not to send a verification email.");
            }
        }
        catch (ConfigurationException e)
        {
            message.append(HtmlString.BR);
            message.append(email.getEmailAddress());
            message.unsafeAppend(" was added successfully, but could not be emailed due to a failure:<br><pre>");
            message.append(e.getMessage());
            message.unsafeAppend("</pre>");
            appendMailHelpText(message, messageContentsURL, currentUser.hasRootPermission(AddUserPermission.class));

            User newUser = UserManager.getUser(email);

            if (null != newUser)
                UserManager.addToUserHistory(newUser, newUser.getEmail() + " was added to the system. Sending the verification email failed.");

            // Error message above includes a link to the email contents; set this flag to skip rendering this link again. Issue #51936.
            emailFailure = true;
        }
        catch (UserManagementException e)
        {
            message.append("Failed to create user ").append(email.toString()).append(": ").append(e.getMessage());
        }

        // showRegistrationEmail uses default provider to generate verificationUrl
        // hide showRegistrationEmail link if provider is specified for now
        if (messageContentsURL != null && provider == null)
        {
            // Email failure message already includes link to the contents
            if (!emailFailure)
            {
                LinkBuilder link = LinkBuilder.simpleLink("here", messageContentsURL).target("_blank");
                message.append(" Click ").append(link).append(" to see the email.");
            }

            if (!context.getContainer().isRoot())
            {
                LinkBuilder projectGroupLink = LinkBuilder.simpleLink("here", PageFlowUtil.urlProvider(SecurityUrls.class).getPermissionsURL(context.getContainer()));
                message.append(" Add the new user to a Project Group ").append(projectGroupLink).append(".").append(HtmlString.BR).append(HtmlString.BR);
            }
        }

        return message.getHtmlString();
    }

    @SuppressWarnings("unused") // Called from mGAP and mcc
    public static void sendRegistrationEmail(ViewContext context, ValidEmail email, String mailPrefix, NewUserStatus newUserStatus, @Nullable List<Pair<String, String>> extraParameters) throws Exception
    {
        sendRegistrationEmail(context, email, mailPrefix, newUserStatus, extraParameters, null, true);
    }

    public static void sendRegistrationEmail(ViewContext context, ValidEmail email, String mailPrefix, NewUserStatus newUserStatus, @Nullable List<Pair<String, String>> extraParameters, String provider, boolean isAddUser) throws Exception
    {
        Container c = context.getContainer();
        User currentUser = context.getUser();
        User newUser = newUserStatus.getUser();

        ActionURL verificationURL = LoginManager.createModuleVerificationURL(context.getContainer(), newUser, newUserStatus.getVerification(), extraParameters, provider, isAddUser);

        sendEmail(c, currentUser, getRegistrationMessage(mailPrefix, false), email.getEmailAddress(), verificationURL, LoginManager.SETUP_LINK_TIMEOUT);
        if (!currentUser.isGuest() && !currentUser.equals(newUser))
        {
            SecurityMessage msg = getRegistrationMessage(mailPrefix, true);
            msg.setTo(email.getEmailAddress());
            sendEmail(c, currentUser, msg, currentUser.getEmail(), verificationURL, LoginManager.SETUP_LINK_TIMEOUT);
        }
    }

    public static void addSelfRegisteredUser(ViewContext context, ValidEmail email, @Nullable List<Pair<String, String>> extraParameters, @Nullable String registrationProviderName) throws Exception
    {
        User currentUser = context.getUser();
        NewUserStatus newUserStatus = addUser(email, currentUser);

        User newUser = newUserStatus.getUser();
        if (newUserStatus.getHasLogin())
        {
            try
            {
                sendRegistrationEmail(context, email, null, newUserStatus, extraParameters, registrationProviderName, true);
                UserManager.addToUserHistory(newUser, newUser.getEmail() + " was added to the system via self-registration. Verification email was sent successfully.");
            }
            catch (ConfigurationException e)
            {
                User createdUser = UserManager.getUser(email);

                if (null != createdUser)
                    UserManager.addToUserHistory(createdUser, createdUser.getEmail() + " was added to the system via self-registration. Sending the verification email failed.");
                throw e;
            }
        }
    }

    private static void appendMailHelpText(HtmlStringBuilder builder, ActionURL messageContentsURL, boolean isAdmin)
    {
        if (isAdmin)
        {
            builder
                .unsafeAppend("<p>")
                .append("You can attempt to resend this mail later by going to the Site Users link, clicking on the appropriate user from the list, and resetting their password.");
            appendAdminMailHelpHtml(builder, messageContentsURL);
        }
        else
        {
            builder.append("Please contact your site administrator.");
        }
    }

    public static void appendAdminMailHelpHtml(HtmlStringBuilder builder, ActionURL messageContentsURL)
    {
        if (messageContentsURL != null)
        {
            builder.append(" Alternatively, you can copy the ")
                .append(LinkBuilder.simpleLink("contents of the message", messageContentsURL).target("_blank"))
                .append(" into an email client and send it to the user manually.");
        }

        builder.unsafeAppend("</p><p>")
            .append("Get help fixing your SMTP mail server settings ")
            .append(new HelpTopic("SMTPsettings").getSimpleLinkHtml("here"))
            .append(".")
            .unsafeAppend("</p>");
    }

    public static void createNewProjectGroups(Container project, User user)
    {
        /*
        this check doesn't work well when moving container
        if (!project.isProject())
            throw new IllegalArgumentException("Must be a top level container");
        */

        // Create default groups
        //Note: we are no longer creating the project-level Administrators group
        Group userGroup = createGroup(project, "Users", user);

        // Set default permissions
        Role noPermsRole = RoleManager.getRole(NoPermissionsRole.class);
        MutableSecurityPolicy policy = new MutableSecurityPolicy(project);
        policy.addRoleAssignment(getGroup(Group.groupGuests), noPermsRole);
        
        SecurityPolicyManager.savePolicy(policy, user);
    }

    public static void setAdminOnlyPermissions(Container c, User user)
    {
        MutableSecurityPolicy policy = new MutableSecurityPolicy(c);

        if (!c.isProject())
        {
            //assign all principals who are project admins at the project level to the folder admin role in the container
            SecurityPolicy projectPolicy = c.getProject().getPolicy();
            Role projAdminRole = RoleManager.getRole(ProjectAdminRole.class);
            Role folderAdminRole = RoleManager.getRole(FolderAdminRole.class);
            for (RoleAssignment ra : projectPolicy.getAssignments())
            {
                if (ra.getRole().equals(projAdminRole))
                {
                    UserPrincipal principal = getPrincipal(ra.getUserId());
                    if (null != principal)
                        policy.addRoleAssignment(principal, folderAdminRole);
                }
            }
        }

        //if policy is still empty, add the guests group to the no perms role so that
        //we don't end up with an empty (i.e., inheriting policy)
        if (policy.isEmpty())
            policy.addRoleAssignment(getGroup(Group.groupGuests), NoPermissionsRole.class);

        SecurityPolicyManager.savePolicy(policy, user);
    }

    public static void setInheritPermissions(Container c)
    {
        SecurityPolicyManager.deletePolicy(c);
    }

    private static final String SUBFOLDERS_INHERIT_PERMISSIONS_NAME = "SubfoldersInheritPermissions";
    
    public static boolean shouldNewSubfoldersInheritPermissions(Container project)
    {
        Map<String, String> props = PropertyManager.getProperties(project, SUBFOLDERS_INHERIT_PERMISSIONS_NAME);
        return "true".equals(props.get(SUBFOLDERS_INHERIT_PERMISSIONS_NAME));
    }

    public static void setNewSubfoldersInheritPermissions(Container project, User user, boolean inherit)
    {
        WritablePropertyMap props = PropertyManager.getWritableProperties(project, SUBFOLDERS_INHERIT_PERMISSIONS_NAME, true);
        props.put(SUBFOLDERS_INHERIT_PERMISSIONS_NAME, Boolean.toString(inherit));
        props.save();
        addAuditEvent(project, user, String.format("Container %s was updated so that new subfolders would " + (inherit ? "" : "not ") + "inherit security permissions", project.getName()), null);
    }

    public static void addAuditEvent(Container c, User user, String comment, Group group)
    {
        if (user != null)
        {
            GroupAuditProvider.GroupAuditEvent event = new GroupAuditProvider.GroupAuditEvent(c, comment, group);
            AuditLogService.get().addEvent(user, event);
        }
    }


    public static void changeProject(Container c, Container oldProject, Container newProject, User user)
    {
        assert core.getSchema().getScope().isTransactionActive();

        if (oldProject.getId().equals(newProject.getId()))
            return;

        /* when demoting a project to a regular folder, delete the project groups */
        if (oldProject == c)
        {
            deleteGroups(c, PrincipalType.GROUP, user);
        }

        /*
         * Clear all policies and assignments for folders that changed project!
         */
        SecurityPolicyManager.removeAllChildren(c);

        /* when promoting a folder to a project, create default project groups */
        if (newProject == c)
        {
            createNewProjectGroups(c, user);
        }
    }

    public abstract static class SecurityEmailTemplate extends UserOriginatedEmailTemplate
    {
        protected String _optionalPrefix;
        private String _verificationUrl = "";
        private String _recipient = "";
        private @Nullable Duration _linkTimeout;
        protected boolean _verificationUrlRequired = true;

        protected SecurityEmailTemplate(@NotNull String name, String description, String subject, String body)
        {
            super(name, description, subject, body, ContentType.Plain, Scope.Site);
        }

        public void setOptionPrefix(String optionalPrefix){_optionalPrefix = optionalPrefix;}
        public void setVerificationUrl(String verificationUrl){_verificationUrl = verificationUrl;}
        public void setRecipient(String recipient){_recipient = recipient;}
        public void setLinkTimeout(@Nullable Duration linkTimeout){_linkTimeout = linkTimeout;}

        private static String formatLinkTimeout(Duration timeout)
        {
            long hours = timeout.toHours();
            return hours > 24 && hours % 24 == 0 ? StringUtilsLabKey.pluralize(hours / 24, "day") : StringUtilsLabKey.pluralize(hours, "hour");
        }

        @Override
        protected void addCustomReplacements(Replacements replacements)
        {
            super.addCustomReplacements(replacements);
            replacements.add("verificationURL", String.class, "Link for a user to set a password", ContentType.Plain, c -> _verificationUrl);
            replacements.add("linkExpiration", String.class, "How long the verification link remains valid, e.g., \"7 days\"", ContentType.Plain, c -> null == _linkTimeout ? null : formatLinkTimeout(_linkTimeout));
            replacements.add("emailAddress", String.class, "The email address of the user performing the operation", ContentType.Plain, c -> _originatingUser == null ? null : _originatingUser.getEmail());
            replacements.add("recipient", String.class, "The email address on the 'to:' line", ContentType.Plain, c -> _recipient);
        }

        @Override
        public boolean isValid(String[] error)
        {
            if (super.isValid(error))
            {
                // add a requirement for the verification url
                if (!_verificationUrlRequired || getBody().contains("^verificationURL^"))
                {
                    return true;
                }
                error[0] = "The substitution param: ^verificationURL^ is required to be somewhere in the body of the message";
            }
            return false;
        }
    }

    public static class RegistrationEmailTemplate extends SecurityEmailTemplate
    {
        protected static final String DEFAULT_SUBJECT =
            "Welcome to the ^organizationName^ ^siteShortName^ Web Site new user registration";
        protected static final String DEFAULT_BODY =
            """
                ^optionalMessage^
                
                You now have an account on the ^organizationName^ ^siteShortName^ web site. We are sending \
                you this message to verify your email address and to allow you to create a password that will provide secure \
                access to your data on the web site. To complete the registration process, simply click the link below or \
                copy it to your browser's address bar. You will then be asked to choose a password.^linkExpiration| This link expires in %s.^
                
                ^verificationURL^
                
                The ^siteShortName^ home page is ^homePageURL^. If you have any questions don't hesitate to \
                contact the ^siteShortName^ team at ^systemEmail^.""";

        @SuppressWarnings("UnusedDeclaration") // Constructor called via reflection
        public RegistrationEmailTemplate()
        {
            this("Register new user", DEFAULT_SUBJECT, DEFAULT_BODY);
        }

        private RegistrationEmailTemplate(String name, String subject, String body)
        {
            super(name, "Sent to the new user and administrator when a user is added to the site.", subject, body);
        }

        @Override
        protected void addCustomReplacements(Replacements replacements)
        {
            super.addCustomReplacements(replacements);
            replacements.add("optionalMessage", String.class, "An optional message to include with the new user email", ContentType.Plain, c -> _optionalPrefix);
        }
    }

    public static class RegistrationAdminEmailTemplate extends RegistrationEmailTemplate
    {
        @SuppressWarnings("UnusedDeclaration") // Constructor called via reflection
        public RegistrationAdminEmailTemplate()
        {
            super("Register new user (bcc to admin)", "^recipient^ : " + DEFAULT_SUBJECT, "The following message was sent to ^recipient^ :\n\n" + DEFAULT_BODY);
            _verificationUrlRequired = false;
        }
    }

    public static class PasswordResetEmailTemplate extends SecurityEmailTemplate
    {
        protected static final String DEFAULT_SUBJECT =
            "Reset Password Notification from the ^siteShortName^ Web Site";
        protected static final String DEFAULT_BODY =
            """
                We have reset your password on the ^organizationName^ ^siteShortName^ web site. \
                To sign in to the system you will need \
                to specify a new password. Click the link below or copy it to your browser's address bar. You will then be \
                asked to enter a new password.^linkExpiration| This link expires in %s.^
                
                ^verificationURL^
                
                The ^siteShortName^ home page is ^homePageURL^.""";

        @SuppressWarnings("unused") // Called via reflection from EmailTemplateService
        public PasswordResetEmailTemplate()
        {
            this("Reset password", DEFAULT_SUBJECT, DEFAULT_BODY);
        }

        private PasswordResetEmailTemplate(String name, String subject, String body)
        {
            super(name, "Sent to the user and administrator when the password of a user is reset.", subject, body);
        }
    }

    public static class PasswordResetAdminEmailTemplate extends PasswordResetEmailTemplate
    {
        @SuppressWarnings("unused") // Called via reflection from EmailTemplateService
        public PasswordResetAdminEmailTemplate()
        {
            super("Reset password (bcc to admin)", "^recipient^ : " + DEFAULT_SUBJECT, "The following message was sent to ^recipient^ :\n\n" + DEFAULT_BODY);
            _verificationUrlRequired = false;
        }
    }

    /**
     * Returns a group name that disambiguates between site/project Administrators
     * and site/project Users
     * @param group the group
     * @return The disambiguated name of the group
     */
    public static String getDisambiguatedGroupName(Group group)
    {
        return group.getUserId() == Group.groupUsers ? "All Site Users" : group.getName();
    }

    public static boolean canSeeUserDetails(Container c, User user)
    {
        return c.hasPermission(user, SeeUserDetailsPermission.class) || user.hasRootPermission(SeeUserDetailsPermission.class);
    }

    public static boolean canSeeFilePaths(Container c, User user)
    {
        return (null!=c && c.hasPermission(user, SeeFilePathsPermission.class)) || user.hasRootPermission(SeeFilePathsPermission.class);
    }

    public static void adminRotatePassword(User affectedUser, BindException errors, Container c, User user)
    {
        adminRotatePassword(affectedUser, errors, c, user, HtmlString.EMPTY_STRING);
    }

    public static void adminRotatePassword(User affectedUser, BindException errors, Container c, User currentUser, HtmlString mailErrorHtml)
    {
        // We let admins create passwords (i.e., entries in the logins table) if they don't already exist.
        // This addresses SSO and LDAP scenarios, see #10374.

        boolean loginExists = LoginManager.loginExists(affectedUser);
        String pastVerb = loginExists ? "reset" : "created";
        String infinitiveVerb = loginExists ? "reset" : "create";

        try
        {
            String verification;
            final Duration linkTimeout;

            if (loginExists)
            {
                // Create a placeholder password that's impossible to guess and a separate email
                // verification key that gets emailed.
                LoginManager.setPassword(affectedUser, LoginManager.createTempPassword());
                linkTimeout = LoginManager.RESET_LINK_TIMEOUT;
                verification = LoginManager.createVerification(affectedUser, linkTimeout);
            }
            else
            {
                linkTimeout = LoginManager.SETUP_LINK_TIMEOUT;
                verification = LoginManager.createLogin(affectedUser.getUserId(), affectedUser.getEmail());
            }

            try
            {
                ActionURL verificationURL = LoginManager.createVerificationURL(c, affectedUser, verification, null);
                sendEmail(c, currentUser, getResetMessage(false), affectedUser.getEmail(), verificationURL, linkTimeout);

                if (!currentUser.equals(affectedUser))
                {
                    SecurityMessage msg = getResetMessage(true);
                    msg.setTo(affectedUser.getEmail());
                    sendEmail(c, currentUser, msg, currentUser.getEmail(), verificationURL, linkTimeout);
                }
                UserManager.addToUserHistory(affectedUser, currentUser.getEmail() + " " + pastVerb + " the password.");
            }
            catch (ConfigurationException | MessagingException e)
            {
                String message = "Failed to send email due to: " + e.getMessage();
                errors.addError(!mailErrorHtml.isEmpty() ? new LabKeyErrorWithHtml(message, mailErrorHtml) : new LabKeyError(message));
                UserManager.addToUserHistory(affectedUser, currentUser.getEmail() + " " + pastVerb + " the password, but sending the email failed.");
            }
        }
        catch (UserManagementException e)
        {
            errors.addError(new LabKeyError(new Exception("Failed to reset password due to: " + e.getMessage(), e)));
            UserManager.addToUserHistory(affectedUser, currentUser.getEmail() + " attempted to " + infinitiveVerb + " the password, but the " + infinitiveVerb + " failed: " + e.getMessage());
        }
    }

    private static final class UserGroupsStartupProperty implements StartupProperty
    {
        @Override
        public String getPropertyName()
        {
            return "<user email address>";
        }

        @Override
        public String getDescription()
        {
            return "Ensure user exists and assign to the site security group(s) specified in the value via comma-delimited group names";
        }
    }

    // assign users to groups using values read from startup configuration
    // expects startup properties formatted like: UserGroups.{email};{modifier}=SiteAdministrators,Developers
    private static class UserGroupsStartupPropertyHandler extends LenientStartupPropertyHandler<UserGroupsStartupProperty>
    {
        public UserGroupsStartupPropertyHandler()
        {
            super(SCOPE_USER_GROUPS, new UserGroupsStartupProperty());
        }

        @Override
        public void handle(Collection<StartupPropertyEntry> entries)
        {
            Container rootContainer = ContainerManager.getRoot();

            entries.forEach(prop -> {
                User user = getExistingOrCreateUser(prop.getName(), rootContainer);
                String[] groups = prop.getValue().split(",");
                for (String groupName : groups)
                {
                    groupName = StringUtils.trimToNull(groupName);
                    if (null != groupName)
                    {
                        Group group = GroupManager.getGroup(rootContainer, groupName, GroupEnumType.SITE);
                        if (null == group)
                        {
                            try
                            {
                                group = createGroup(rootContainer, groupName, user, PrincipalType.GROUP);
                            }
                            catch (IllegalArgumentException e)
                            {
                                throw new ConfigurationException("The group specified in startup properties scope UserGroups did not exist. User: " + prop.getName() + "Group: " + groupName, e);
                            }
                        }
                        try
                        {
                            String canUserBeAddedToGroup = getAddMemberError(group, user);
                            if (null == canUserBeAddedToGroup)
                            {
                                addMember(group, user);
                            }
                            else
                            {
                                // ok if the user is already a member of this group, but everything else throw an exception
                                if (!"Principal is already a member of this group".equals(canUserBeAddedToGroup))
                                {
                                    throw new ConfigurationException("Startup properties UserGroups misconfigured. Could not add the user: " + prop.getName() + ", to group: " + groupName + " because: " + canUserBeAddedToGroup);
                                }
                            }
                        }
                        catch (InvalidGroupMembershipException e)
                        {
                            throw new ConfigurationException("Startup properties UserGroups misconfigured. Could not add the user: " + prop.getName() + ", to group: " + groupName, e);
                        }
                    }
                }
            });
        }
    }

    private static final class GroupRolesStartupProperty implements StartupProperty
    {
        @Override
        public String getPropertyName()
        {
            return "<group name>";
        }

        @Override
        public String getDescription()
        {
            return "Ensure site group exists and assign the security role(s) specified in the value via comma-delimited full class names";
        }
    }

    // create groups with specified roles using values read from startup properties
    // expects startup properties formatted like: GroupRoles.{groupName};{modifier}=org.labkey.api.security.roles.ApplicationAdminRole, org.labkey.api.security.roles.SomeOtherStartupRole
    public static class GroupRolesStartupPropertyHandler extends LenientStartupPropertyHandler<GroupRolesStartupProperty>
    {
        public GroupRolesStartupPropertyHandler()
        {
            super(SCOPE_GROUP_ROLES, new GroupRolesStartupProperty());
        }

        @Override
        public void handle(Collection<StartupPropertyEntry> entries)
        {
            Container rootContainer = ContainerManager.getRoot();

            entries.forEach(prop -> {
                Group group = GroupManager.getGroup(rootContainer, prop.getName(), GroupEnumType.SITE);
                if (null == group)
                {
                    try
                    {
                        group = createGroup(rootContainer, prop.getName(), null, PrincipalType.GROUP);
                    }
                    catch (IllegalArgumentException e)
                    {
                        throw new ConfigurationException("Could not add group specified in startup properties GroupRoles: " + prop.getName(), e);
                    }
                }
                String[] roles = prop.getValue().split(",");
                MutableSecurityPolicy policy = new MutableSecurityPolicy(SecurityPolicyManager.getPolicy(rootContainer));
                for (String roleName : roles)
                {
                    roleName = StringUtils.trimToNull(roleName);
                    if (null != roleName)
                    {
                        Role role = RoleManager.getRole(roleName);
                        if (null == role)
                        {
                            // Issue 36611: The provisioner startup properties break deployment of older products
                            LOG.error("Invalid role for group specified in startup properties GroupRoles: {}", roleName);
                            continue;
                        }
                        policy.addRoleAssignment(group, role);
                    }
                }
                SecurityPolicyManager.savePolicy(policy, User.getAdminServiceUser());
            });
        }
    }

    private static final class UserRolesStartupProperty implements StartupProperty
    {
        @Override
        public String getPropertyName()
        {
            return "<user email address>";
        }

        @Override
        public String getDescription()
        {
            return "Ensure user exists and assign the security role(s) specified in the value via comma-delimited full class names";
        }
    }

    // creates users with specified roles using values read from startup properties
    // expects startup properties formatted like: UserRoles.{email};{modifier}=org.labkey.api.security.roles.ApplicationAdminRole, org.labkey.api.security.roles.SomeOtherStartupRole
    private static class UserRolesStartupPropertyHandler extends LenientStartupPropertyHandler<UserRolesStartupProperty>
    {
        public UserRolesStartupPropertyHandler()
        {
            super(SCOPE_USER_ROLES, new UserRolesStartupProperty());
        }

        @Override
        public void handle(Collection<StartupPropertyEntry> entries)
        {
            Container rootContainer = ContainerManager.getRoot();

            entries.forEach(prop -> {
                User user = getExistingOrCreateUser(prop.getName(), rootContainer);
                String[] roles = prop.getValue().split(",");
                MutableSecurityPolicy policy = new MutableSecurityPolicy(SecurityPolicyManager.getPolicy(rootContainer));
                for (String roleName : roles)
                {
                    roleName = StringUtils.trimToNull(roleName);
                    if (null != roleName)
                    {
                        Role role = RoleManager.getRole(roleName);
                        if (null == role)
                        {
                            // Issue 36611: The provisioner startup properties break deployment of older products
                            LOG.warn("Invalid role for user specified in startup properties UserRoles: {}", roleName);
                            continue;
                        }
                        policy.addRoleAssignment(user, role);
                    }
                }
                SecurityPolicyManager.savePolicy(policy, User.getAdminServiceUser());
            });
        }
    }

    // create users and groups and assign roles with values read from startup properties as appropriate for not bootstrap
    public static void populateStartupProperties()
    {
        ModuleLoader.getInstance().handleStartupProperties(new GroupRolesStartupPropertyHandler());
        ModuleLoader.getInstance().handleStartupProperties(new UserRolesStartupPropertyHandler());
        ModuleLoader.getInstance().handleStartupProperties(new UserGroupsStartupPropertyHandler());
    }

    private static User getExistingOrCreateUser(String email, Container rootContainer)
    {
        try
        {
            User currentUser = UserManager.getUser(rootContainer.getCreatedBy());
            ValidEmail userEmail = new ValidEmail(email);
            User user = UserManager.getUser(userEmail);
            if (null == user)
            {
                NewUserStatus userStatus = addUser(userEmail, currentUser);

                user = userStatus.getUser();
                UserManager.addToUserHistory(user, user.getEmail() + " was added to the system via startup properties.");
            }
            return user;
        }
        catch (ValidEmail.InvalidEmailException e)
        {
            throw new ConfigurationException("Invalid email address specified in startup properties for creating new user: " + email, e);
        }
        catch (UserManagementException e)
        {
            throw new ConfigurationException("Unable to add new user for: " + email, e);
        }
    }

    public static List<User> parseRecipientListForContainer(Container container, String recipientList, Errors errors)
    {
        String[] recipientArr = StringUtils.split(StringUtils.trimToEmpty(recipientList), "\n");
        List<User> validRecipients = new ArrayList<>();

        for (String recipient : recipientArr)
        {
            recipient = StringUtils.trimToNull(recipient);
            if (null == recipient)
                continue;

            User user = UserManager.getUserByDisplayName(recipient);
            if (user == null)
            {
                try
                {
                    user = UserManager.getUser(new ValidEmail(recipient));
                }
                catch (InvalidEmailException x)
                {
                  errors.reject(ERROR_MSG, "Invalid email address: " + recipient);
                  continue;
                }
            }
            if (null == user)
            {
                errors.reject(ERROR_MSG, "Unknown user: " + recipient);
                continue;
            }
            if (!container.hasPermission(user, ReadPermission.class))
            {
                errors.reject(ERROR_MSG, "User does not have permissions to this folder: " + user.getEmail());
                continue;
            }
            if (!validRecipients.contains(user))
                validRecipients.add(user);
        }

        if (validRecipients.isEmpty() && !errors.hasErrors())
            errors.reject(ERROR_MSG, "No recipients provided.");

        return validRecipients;
    }

    public static boolean hasAllPermissions(@Nullable String logMsg, SecurableResource resource, UserPrincipal principal, Set<Class<? extends Permission>> perms, Set<Role> contextualRoles)
    {
        // Short circuit for no permissions required -- always true.
        // Optimize for one permission required (use ANY, which is more efficient than ALL).
        return perms.isEmpty() || hasPermissions(logMsg, resource, principal, perms, contextualRoles, perms.size() == 1 ? HasPermissionOption.ANY : HasPermissionOption.ALL);
    }

    public static boolean hasAnyPermissions(@Nullable String logMsg, SecurableResource resource, UserPrincipal principal, Set<Class<? extends Permission>> perms, Set<Role> contextualRoles)
    {
        return hasPermissions(logMsg, resource, principal, perms, contextualRoles, HasPermissionOption.ANY);
    }

    private static boolean hasPermissions(@Nullable String logMsg, SecurableResource resource, UserPrincipal principal, Set<Class<? extends Permission>> permissions, Set<Role> contextualRoles, HasPermissionOption opt)
    {
        try
        {
            SecurityLogger.indent(logMsg);
            permissions.forEach(SecurityPolicy::testPermissionIsRegistered);

            // Note: Must be a sequential stream (NOT parallel)
            var granted = getPermissions(resource, principal, contextualRoles);
            boolean ret = opt.accept(granted, permissions);
            SecurityLogger.log("SecurityPolicy.hasPermissions " + permissions, principal, resource, ret);

            return ret;
        }
        finally
        {
            SecurityLogger.outdent();
        }
    }

    /**
     * This is a choke point for computing permissions. It handles SecurityPolicy permissions, impersonation (via User
     * object), locked projects, and contextual roles. This lets the SecurityPolicy object just handle its own ACL-like
     * functionality e.g. computing the permissions that it explicitly assigns (resolving roles and groups).
     * Note: The returned stream may contain duplicate permissions; if a distinct stream of permissions is required,
     * callers should invoke {@code distinct()} or collect to a set.
     */
    public static Stream<Class<? extends Permission>> getPermissions(SecurableResource resource, UserPrincipal principal, @NotNull Set<Role> contextualRoles)
    {
        if (null == resource || null == principal || !principal.isActive())
            return Stream.empty();

        if (principal instanceof User user && resource.getResourceContainer().isForbiddenProject(user, contextualRoles))
            return Stream.empty();

        return getPermissionsWithoutCheckingForbiddenProjects(resource, principal, contextualRoles);
    }

    /**
     * This method exists to allow isForbiddenProject() to check permissions on the project without reentrancy loops.
     * isForbiddenProject() and getPermissions() are the only methods that should be calling this.
     */
    public static Stream<Class<? extends Permission>> getPermissionsWithoutCheckingForbiddenProjects(@NotNull SecurableResource resource, @NotNull UserPrincipal principal, @NotNull Set<Role> contextualRoles)
    {
        Stream<Role> roles = principal.getAssignedRoles(resource)
            .filter(Objects::nonNull);

        if (!contextualRoles.isEmpty())
            roles = Stream.concat(roles, contextualRoles.stream());

        Stream<Class<? extends Permission>> permissions = roles.flatMap(role -> role.getPermissions().stream());

        if (principal instanceof User user)
            permissions = user.getPermissionsContext().filterPermissions(permissions);

        return permissions;
    }

    @NotNull
    public static Set<String> getPermissionNames(SecurableResource resource, @NotNull UserPrincipal principal)
    {
        return getPermissions(resource, principal, Set.of())
            .map(RoleManager::getPermission)
            .filter(Objects::nonNull)
            .map(Permission::getUniqueName)
            .collect(Collectors.toSet());
    }

    /**
     * Important: Do not use this for permission checking! Doing so will bypass forbidden project checking, permission
     * filtering done by the impersonation context, etc. Code should use hasPermission() variants to check for the
     * presence of specific permission classes; it should not be concerned with role assignments. This method is
     * appropriate only for generating reports about role assignments for administrators.
     * Returns the roles the principal is playing in this securable resource, either due to direct assignment or due
     * to membership in a group that is assigned the role.
     * Note: The returned stream may contain duplicate roles; if a distinct stream of roles is required, callers should
     * invoke {@code distinct()} or collect to a set.
     * @param principal The principal
     * @return The roles this principal is playing in the securable resource
     */
    public static Stream<Role> getEffectiveRoles(@NotNull SecurableResource resource, @NotNull UserPrincipal principal)
    {
        return principal.getAssignedRoles(resource);
    }

    private enum HasPermissionOption
    {
        ANY
        {
            @Override
            boolean accept(Stream<Class<? extends Permission>> granted, Set<Class<? extends Permission>> desired)
            {
                // Short-circuits as soon as any desired permission is seen
                return granted.anyMatch(desired::contains);
            }
        },
        ALL
        {
            @Override
            boolean accept(/* Must be a sequential stream (NOT parallel) */ Stream<Class<? extends Permission>> granted, Set<Class<? extends Permission>> required)
            {
                // Check invariants: stream must not be parallel and required.size() < 2 should route through ANY
                assert !granted.isParallel() && required.size() > 1;

                // Create a mutable copy to track missing elements
                Set<Class<? extends Permission>> remainder = new HashSet<>(required.size());
                remainder.addAll(required);

                // Short-circuits as soon as remainder.isEmpty() becomes true
                return granted.anyMatch(perm -> {
                    remainder.remove(perm);
                    return remainder.isEmpty();
                });
            }
        };

        abstract boolean accept(Stream<Class<? extends Permission>> granted, Set<Class<? extends Permission>> desired);
    }

    public static class TestCase extends Assert
    {
        Group groupA = null;
        Group groupB = null;
        Container project = null;
        static String TEST_USER_1_EMAIL = "testuser1@test.com";
        static String TEST_USER_1_ROLE_NAME = "org.labkey.api.security.roles.ApplicationAdminRole";
        static String TEST_USER_2_EMAIL = "testuser2@test.com";
        static String TEST_USER_2_GROUP_NAME = "Administrators";
        static String TEST_GROUP_1_NAME = "testGroup1";
        // this has to be a role that is applicable to root container
        static String TEST_GROUP_1_ROLE_NAME = "org.labkey.api.security.roles.CanSeeAuditLogRole";

        @Before
        public void setUp()
        {
            project = JunitUtil.getTestContainer().getProject();
            groupA = createGroup(project, "a", TestContext.get().getUser());
            groupB = createGroup(project, "b", TestContext.get().getUser());
        }
        //            try{tearDown();} catch(Exception e){};
        @After
        public void tearDown()
        {
            deleteGroup(groupA, TestContext.get().getUser());
            try{deleteGroup(groupB, TestContext.get().getUser());}catch(Exception ignored){}
        }

        @Test
        public void testRenameGroup()
        {
//            Group g1 = createGroup(project, "group 1");
            String newName  = groupB.getName() + "new";
            int oldGroupId = getGroupId(project, groupB.getName());
            renameGroup(groupB, newName, null);
            assertEquals(oldGroupId, getGroupId(project, newName).intValue());
            groupB.setName(newName);
        }

        @Test
        public void testRenameGroupExpectError()
        {
            Object[][] nameErrors = getRenameGroupExpectError();
            for(Object[] nameError : nameErrors)
            {
                attemptRenameGroupExpectErrors((String) nameError[0],(String) nameError[1]);
            }
        }

        private void attemptRenameGroupExpectErrors(String newName, String expectedErrorMessage)
        {
            try
            {
                renameGroup(groupA, newName, null);
            }
            catch(IllegalArgumentException e)
            {
                assertEquals(expectedErrorMessage, e.getMessage());
            }
        }

        private Object[][] getRenameGroupExpectError()
        {
            return new Object[][]{{"", "Name is required (may not be blank)"},
                    {null, "Name is required (may not be blank)"},
                    {groupA.getName(), "Cannot rename group '" + groupA.getName() +
                            "' to '" + groupA.getName() + "' because that name is already used by another group!"},
                    {groupB.getName(), "Cannot rename group '" + groupA.getName() +
                            "' to '" + groupB.getName() + "' because that name is already used by another group!"}
            };
        }

        @Test
        public void testCircularGroupMembership() throws InvalidGroupMembershipException
        {
            LinkedList<Group> groups = new LinkedList<>();

            try
            {
                int maxLoop = 20;
                int count = 0;

//                for(int i=0; i<=maxLoop; i++)
//                {
//                    try
//                    {
//                        deleteGroup(getGroupId(project, "testGroup" + i, groupA.getOwnerId(), false, true));
//                    }
//                    catch(Exception e){}
//                }

                groups.add(groupB);
                addMember(groupA, groupB);

                while(count++ < maxLoop)
                {
                    Group newGroup = createGroup(project, "testGroup" + count, TestContext.get().getUser());
                    addMember(groups.getLast(), newGroup);
                    groups.add(newGroup);
                    try
                    {
                        addMember(newGroup, groupA);
                        fail("Should have thrown error when attempting to create circular group. Chain is length: " + count);
                    }
                    catch (InvalidGroupMembershipException e)
                    {
                        //eat the exception, it's expected
                    }
                }
            }
            finally
            {
                deleteMember(groupA, groupB);
                while(groups.size()>1)//groupB will be deleted by the tearDown
                {
                    deleteGroup(groups.removeLast(), TestContext.get().getUser());
                }
            }
        }

        @Test
        public void testAddMemberToGroup() throws InvalidGroupMembershipException
        {
            Object[][] groupMemberResponses = getAddMemberErrorArgs();
            for(Object[] groupMemberResponse : groupMemberResponses)
            {
                addMemberToGroupVerifyResponse((Group) groupMemberResponse[0],
                    (UserPrincipal) groupMemberResponse[1], (String) groupMemberResponse[2]);
            }

            addMember(groupA, groupB);
            addMemberToGroupVerifyResponse(groupA, groupB, ALREADY_A_MEMBER_ERROR_MESSAGE);
        }

        private Object[][] getAddMemberErrorArgs()
        {
            return new Object[][]{  {null, null, NULL_GROUP_ERROR_MESSAGE},
                    {groupA, null, NULL_PRINCIPAL_ERROR_MESSAGE},
                    {groupA, groupA, ADD_GROUP_TO_ITSELF_ERROR_MESSAGE}};
        }

        private void addMemberToGroupVerifyResponse(Group group, UserPrincipal principal, String expectedResponse)
        {
            assertEquals(expectedResponse, getAddMemberError(group, principal));
        }

        // GH Issue 1990
        @Test
        public void testAddMemberErrorDoesNotLoadGroupMembers() throws Exception
        {
            User admin = TestContext.get().getUser();
            List<User> users = new ArrayList<>();
            try
            {
                User member = newTestUser("member", users);
                User inactiveMember = newTestUser("inactive", users);
                User nonMember = newTestUser("nonmember", users);

                addMember(groupA, member);
                addMember(groupA, inactiveMember);
                addMember(groupA, groupB);
                UserManager.setUserActive(admin, inactiveMember, false);
                inactiveMember = UserManager.getUser(inactiveMember.getUserId());
                assertNotNull(inactiveMember);
                assertFalse(inactiveMember.isActive());

                GroupMembershipCache.handleGroupChange(groupA, groupA);
                assertFalse("Precondition: group member list should not be cached", GroupMembershipCache.isGroupMembersCached(groupA));

                record Case(String label, UserPrincipal principal, String expected) {}
                for (Case c : List.of(
                    new Case("active user member", member, ALREADY_A_MEMBER_ERROR_MESSAGE),
                    new Case("inactive user member", inactiveMember, ALREADY_A_MEMBER_ERROR_MESSAGE),
                    new Case("group member", groupB, ALREADY_A_MEMBER_ERROR_MESSAGE),
                    new Case("non-member user", nonMember, null)))
                {
                    assertEquals(c.label(), c.expected(), getAddMemberError(groupA, c.principal()));
                }

                assertFalse("getAddMemberError() loaded the group's full member list into GroupMembershipCache", GroupMembershipCache.isGroupMembersCached(groupA));

                assertEquals(List.of(nonMember), new ArrayList<>(getValidPrincipals(groupA, List.of(member, inactiveMember, nonMember))));
            }
            finally
            {
                for (User user : users)
                    UserManager.deleteUser(user.getUserId());
            }
        }

        private static User newTestUser(String prefix, List<User> cleanup) throws Exception
        {
            User user = addUser(new ValidEmail(prefix + "-" + GUID.makeGUID() + "@localhost.xyz"), null).getUser();
            cleanup.add(user);
            return user;
        }

        @Test
        public void testCreateUser() throws Exception
        {
            ValidEmail email;
            String rawEmail;

            // Just in case, loop until we find one that doesn't exist already
            do
            {
                rawEmail = "test_" + Math.round(Math.random() * 10000) + "@localhost.xyz";
                email = new ValidEmail(rawEmail);
            }
            while (UserManager.getUser(email) != null);

            User user = null;

            // Test create user, verify, login, and delete
            try
            {
                NewUserStatus status = addUser(email, null);
                user = status.getUser();
                assertNotNull(user);
                assertTrue("addUser", user.getUserId() != 0);

                User verifiedUser = LoginManager.verify(status.getVerification());
                assertNotNull(verifiedUser);
                assertEquals(user, verifiedUser);

                String stored = new SqlSelector(CoreSchema.getInstance().getSchema(), SQLFragment.unsafe("SELECT PasswordVerification FROM ").append(CoreSchema.getInstance().getTableInfoLogins()).unsafeAppend(" WHERE UserId = ?", user.getUserId())).getObject(String.class);
                assertNotNull(stored);
                assertNotEquals("Verification token stored in plain text", status.getVerification(), stored);

                String rotated = LoginManager.createVerification(user, LoginManager.RESET_LINK_TIMEOUT);
                assertNull("Replaced verification token still valid", LoginManager.verify(status.getVerification()));
                assertEquals(user, LoginManager.verify(rotated));

                String expired = LoginManager.createVerification(user, Duration.ofSeconds(-1));
                assertNull("Expired verification token still valid", LoginManager.verify(expired));
                assertFalse("User with only an expired token reported as verified", LoginManager.isVerified(user));

                LoginManager.clearVerification(user);
                assertTrue(LoginManager.isVerified(user));

                String password = generateStrongPassword(user);
                LoginManager.setPassword(user, password);

                User user2 = AuthenticationManager.authenticate(ViewServlet.mockRequest("GET", new ActionURL(), null, null, null), rawEmail, password);
                assertNotNull("\"" + rawEmail + "\" failed to authenticate with password \"" + password + "\"; check labkey.log around timestamp " + DateUtil.formatDateTime(new Date(), "HH:mm:ss,SSS") + " for the reason", user2);
                assertEquals(user, user2);

                // Now test setting that user to inactive
                Container testContainer = JunitUtil.getTestContainer();
                if (!testContainer.hasPermission(user, ReadPermission.class))
                {
                    addRoleAssignment(new MutableSecurityPolicy(testContainer), user, ReaderRole.class, TestContext.get().getUser());
                    assertTrue(testContainer.hasPermission(user, ReadPermission.class));
                }
                // Set the user to inactive
                UserManager.setUserActive(TestContext.get().getUser(), user, false);
                // Refresh the user from the cache
                user = UserManager.getUser(user.getUserId());
                assertNotNull(user);
                assertFalse(user.isActive());
                try
                {
                    user2 = AuthenticationManager.authenticate(ViewServlet.mockRequest("GET", new ActionURL(), null, null, null), rawEmail, password);
                    fail("Expected authenticate() to throw for inactive user, but it returned " + user2);
                }
                catch (UnauthorizedException ue)
                {
                    // Expected that inactive user can't authenticate
                }
                assertFalse(testContainer.hasPermission(user, ReadPermission.class));
            }
            finally
            {
                UserManager.deleteUser(user.getUserId());
            }
        }

        // GH Issue 1778
        @Test
        public void testEmailChangeTokens() throws Exception
        {
            ValidEmail email;
            ValidEmail newEmail;

            do
            {
                String rawEmail = "test_" + Math.round(Math.random() * 10000) + "@localhost.xyz";
                email = new ValidEmail(rawEmail);
                newEmail = new ValidEmail("changed_" + rawEmail);
            }
            while (UserManager.getUser(email) != null || UserManager.getUser(newEmail) != null);

            User user = null;

            try
            {
                NewUserStatus status = addUser(email, null);
                user = status.getUser();
                String setup = status.getVerification();

                String emailChange = LoginManager.createTempPassword();
                LoginManager.requestEmailChange(user, newEmail, emailChange, user);
                assertEquals("Email change request cancelled the pending setup link", user, LoginManager.verify(setup));
                assertNull("Email-change token accepted as a set-password token", LoginManager.verify(emailChange));
                assertTrue(LoginManager.getVerifyEmail(user).isVerified(emailChange));
                assertFalse("Setup token accepted as an email-change token", LoginManager.getVerifyEmail(user).isVerified(setup));

                LoginManager.clearVerification(user);
                assertTrue("Pending email change reported as an unverified user", LoginManager.isVerified(user));
                assertTrue("Clearing the password token cancelled the email change", LoginManager.getVerifyEmail(user).isVerified(emailChange));

                String reset = LoginManager.createVerification(user, LoginManager.RESET_LINK_TIMEOUT);
                assertTrue("Reset cancelled the pending email change", LoginManager.getVerifyEmail(user).isVerified(emailChange));

                LoginManager.clearEmailVerification(user);
                assertNull(LoginManager.getVerifyEmail(user).requestedEmail());
                assertFalse(LoginManager.getVerifyEmail(user).isVerified(emailChange));
                assertEquals("Clearing the email change cancelled the reset link", user, LoginManager.verify(reset));

                emailChange = LoginManager.createTempPassword();
                LoginManager.requestEmailChange(user, newEmail, emailChange, user);
                LoginManager.setPassword(user, generateStrongPassword(user));
                assertFalse("Setting a password left the pending email change usable", LoginManager.getVerifyEmail(user).isVerified(emailChange));
                assertNull(LoginManager.getVerifyEmail(user).requestedEmail());

                emailChange = LoginManager.createTempPassword();
                LoginManager.requestEmailChange(user, newEmail, emailChange, user);
                try
                {
                    UserManager.changeEmail(user, user, false, newEmail.getEmailAddress(), reset);
                    fail("Reset token completed an email change");
                }
                catch (UserManagementException expected)
                {
                }
                assertEquals(email.getEmailAddress(), UserManager.getUser(user.getUserId()).getEmail());

                UserManager.changeEmail(user, user, false, newEmail.getEmailAddress(), emailChange);
                assertEquals(newEmail.getEmailAddress(), UserManager.getUser(user.getUserId()).getEmail());
                assertNull("Reset link sent to the old address outlived the email change", LoginManager.verify(reset));
                assertNull(LoginManager.getVerifyEmail(user).requestedEmail());
            }
            finally
            {
                if (null != user)
                    UserManager.deleteUser(user.getUserId());
            }
        }

        private String generateStrongPassword(User user)
        {
            String password;

            // Check and loop until password is valid for this user. These randomly generated passwords will often
            // (about 1% of the time) contain a three-character sequence from the email address, which the "Good"
            // rules disallow.
            do
            {
                password = LoginManager.createTempPassword() + "Az9!";
            }
            while (!PasswordRule.Good.isValidForLogin(password, user, null));

            return password;
        }

        @Test
        public void testACLS()
        {
            Container testFolder = JunitUtil.getTestContainer();

            // Ignore all contextual roles for the test user
            final User testuser = TestContext.get().getUser();
            UserPrincipal user = new UserPrincipal(testuser.getName(), testuser.getUserId(), testuser.getPrincipalType())
            {
                @Override
                public PrincipalArray getGroups()
                {
                    return testuser.getGroups();
                }

                @Override
                public Stream<Role> getAssignedRoles(SecurableResource resource)
                {
                    SecurityPolicy policy = SecurityPolicyManager.getPolicy(resource);
                    return policy.getRoles(getGroups());
                }

                @Override
                public boolean isInGroup(int group)
                {
                    return testuser.isInGroup(group);
                }

                @Override
                public boolean isActive()
                {
                    return testuser.isActive();
                }
            };

            // Test Site User and Guest groups
            TestSecurityPolicy policy = new TestSecurityPolicy(testFolder);
            assertFalse("no permission check", policy.hasPermission(user, ReadPermission.class));

            policy.addRoleAssignment(user, ReaderRole.class);
            assertTrue("read permission", policy.hasPermission(user, ReadPermission.class));
            assertFalse("no insert permission", policy.hasPermission(user, InsertPermission.class));
            assertFalse("no update permission", policy.hasPermission(user, UpdatePermission.class));

            Group guestGroup = getGroup(Group.groupGuests);
            Assert.assertNotNull(guestGroup);
            policy.addRoleAssignment(guestGroup, ReaderRole.class);
            assertTrue("read permission", policy.hasPermission(user, ReadPermission.class));
            assertFalse("no insert permission", policy.hasPermission(user, InsertPermission.class));
            assertFalse("no update permission", policy.hasPermission(user, UpdatePermission.class));

            Group userGroup = getGroup(Group.groupUsers);
            Assert.assertNotNull(userGroup);
            policy.addRoleAssignment(userGroup, EditorRole.class);
            assertTrue("read permission", policy.hasPermission(user, ReadPermission.class));
            assertTrue("insert permission", policy.hasPermission(user, InsertPermission.class));
            assertTrue("update permission", policy.hasPermission(user, UpdatePermission.class));

            // Guest
            try (var _ = JunitUtil.allowGuestAccess())
            {
                assertTrue("read permission", policy.hasPermission(User.guest, ReadPermission.class));
                assertFalse("no insert permission", policy.hasPermission(User.guest, InsertPermission.class));
                assertFalse("no update permission", policy.hasPermission(User.guest, UpdatePermission.class));
            }
        }

        private void addRoleAssignment(MutableSecurityPolicy policy, UserPrincipal principal, Class<? extends Role> roleClass, User testUser)
        {
            policy.addRoleAssignment(principal, roleClass);
            SecurityPolicyManager.savePolicy(policy, testUser);
        }

        @Test
        public void testReadOnlyImpersonate() throws InvalidEmailException, UserManagementException
        {
            Container parentFolder = JunitUtil.getTestContainer();

            // Ignore all contextual roles for the test user
            final User testUser = TestContext.get().getUser();
            // this user is subsetted to only permit read permissions (see AllowedForReadOnlyUser)
            User user = addUser(new ValidEmail("impersonate@test.net"), null, false).getUser();
            user.setPermissionsContext(new ReadOnlyPermissionsContext());

            Container testFolder = null;

            try
            {
                testFolder = ContainerManager.createContainer(parentFolder, "impersonate_subfolder", testUser);
                // Test Site User and Guest groups
                assertFalse("no permission check", hasAllPermissions(null, testFolder, user, Set.of(ReadPermission.class), Set.of()));

                MutableSecurityPolicy policy = new MutableSecurityPolicy(testFolder);
                addRoleAssignment(policy, user, ReaderRole.class, testUser);
                assertTrue("read permission", hasAllPermissions(null, testFolder, user, Set.of(ReadPermission.class), Set.of()));
                assertFalse("no insert permission", hasAllPermissions(null, testFolder, user, Set.of(InsertPermission.class), Set.of()));
                assertFalse("no update permission", hasAllPermissions(null, testFolder, user, Set.of(UpdatePermission.class), Set.of()));

                Group guestGroup = getGroup(Group.groupGuests);
                Assert.assertNotNull(guestGroup);
                addRoleAssignment(policy, guestGroup, ReaderRole.class, testUser);
                assertTrue("read permission", hasAllPermissions(null, testFolder, user, Set.of(ReadPermission.class), Set.of()));
                assertFalse("no insert permission", hasAllPermissions(null, testFolder, user, Set.of(InsertPermission.class), Set.of()));
                assertFalse("no update permission", hasAllPermissions(null, testFolder, user, Set.of(UpdatePermission.class), Set.of()));

                Group userGroup = getGroup(Group.groupUsers);
                Assert.assertNotNull(userGroup);
                addRoleAssignment(policy, userGroup, EditorRole.class, testUser);
                assertTrue("read permission", hasAllPermissions(null, testFolder, user, Set.of(ReadPermission.class), Set.of()));
                assertFalse("insert permission", hasAllPermissions(null, testFolder, user, Set.of(InsertPermission.class), Set.of()));
                assertFalse("update permission", hasAllPermissions(null, testFolder, user, Set.of(UpdatePermission.class), Set.of()));

                // Guest
                try (var _ = JunitUtil.allowGuestAccess())
                {
                    assertTrue("read permission", hasAllPermissions(null, testFolder, User.guest, Set.of(ReadPermission.class), Set.of()));
                    assertFalse("no insert permission", hasAllPermissions(null, testFolder, User.guest, Set.of(InsertPermission.class), Set.of()));
                    assertFalse("no update permission", hasAllPermissions(null, testFolder, User.guest, Set.of(UpdatePermission.class), Set.of()));
                }
            }
            finally
            {
                ContainerManager.delete(testFolder, testUser);
                UserManager.deleteUser(user.getUserId());
            }
        }

        @Test
        public void testHasAllPermissionsEmptySet()
        {
            Container parentFolder = JunitUtil.getTestContainer();
            User testUser = TestContext.get().getUser();
            Container testFolder = null;

            try
            {
                testFolder = ContainerManager.createContainer(parentFolder, "hasAllPermissions_empty", testUser);

                // hasAllPermissions() of an empty required-permission set must always be true, regardless of grants
                assertTrue("empty set, guest", hasAllPermissions(null, testFolder, User.guest, Set.of(), Set.of()));
                assertTrue("empty set, admin user", hasAllPermissions(null, testFolder, testUser, Set.of(), Set.of()));
            }
            finally
            {
                if (null != testFolder)
                    ContainerManager.delete(testFolder, testUser);
            }
        }

        @Test
        public void testHasAllPermissionsMultiplePermissions() throws InvalidEmailException, UserManagementException
        {
            Container parentFolder = JunitUtil.getTestContainer();
            User testUser = TestContext.get().getUser();
            User user = addUser(new ValidEmail("hasallperms@test.net"), null, false).getUser();
            Container testFolder = null;

            try
            {
                testFolder = ContainerManager.createContainer(parentFolder, "hasAllPermissions_multi", testUser);
                MutableSecurityPolicy policy = new MutableSecurityPolicy(testFolder);
                addRoleAssignment(policy, user, ReaderRole.class, testUser);

                // Reader grants Read but not Insert -- requiring both should fail
                assertFalse("Reader role should not satisfy {Read, Insert}",
                    hasAllPermissions(null, testFolder, user, Set.of(ReadPermission.class, InsertPermission.class), Set.of()));

                addRoleAssignment(policy, user, EditorRole.class, testUser);

                // Editor grants Read, Insert, Update, Delete -- multi-permission requirements should now succeed
                assertTrue("Editor role should satisfy {Read, Insert}",
                    hasAllPermissions(null, testFolder, user, Set.of(ReadPermission.class, InsertPermission.class), Set.of()));
                assertTrue("Editor role should satisfy {Read, Insert, Update}",
                    hasAllPermissions(null, testFolder, user, Set.of(ReadPermission.class, InsertPermission.class, UpdatePermission.class), Set.of()));
                // ... but Editor does not grant AdminPermission, so a set requiring it should still fail
                assertFalse("Editor role should not satisfy {Read, Admin}",
                    hasAllPermissions(null, testFolder, user, Set.of(ReadPermission.class, AdminPermission.class), Set.of()));
            }
            finally
            {
                ContainerManager.delete(testFolder, testUser);
                UserManager.deleteUser(user.getUserId());
            }
        }

        @Test
        public void testEmailValidation()
        {
            testEmail("this@that.com", true);
            testEmail("foo@fhcrc.org", true);
            testEmail("dots.dots@dots.co.uk", true);
            testEmail("funny_chars#that%are^allowed&in*email!addresses@that.com", true);

            String displayName = "Personal Name";
            ValidEmail email = testEmail(displayName + " <personal@name.com>", true);
            assertEquals("Display name: expected '" + displayName + "' but was '" + email.getPersonal() + "'", displayName, email.getPersonal());

            String defaultDomain = ValidEmail.getDefaultDomain();
            // If default domain is defined this should succeed; if it's not defined, this should fail.
            testEmail("foo", !defaultDomain.isEmpty());

            testEmail("~()@bar.com", false);
            testEmail("this@that.com@con", false);
            testEmail(null, false);
            testEmail("", false);
            testEmail("<@bar.com", false);
            testEmail(displayName + " <personal>", false);  // Can't combine personal name with default domain
        }

        private ValidEmail testEmail(String rawEmail, boolean valid)
        {
            ValidEmail email = null;

            try
            {
                email = new ValidEmail(rawEmail);
                assertTrue(rawEmail, valid);
            }
            catch(InvalidEmailException e)
            {
                assertFalse(rawEmail, valid);
            }

            return email;
        }

        @Test
        public void testDisplayName() throws Exception
        {
            assertEquals("user testdisplayname", displayNameFromEmail(new ValidEmail("user_testDisplayName@labkey.org"), 1));
            assertEquals("first last", displayNameFromEmail(new ValidEmail("first.last@labkey.org"), 1));
            assertEquals("Ricky Bobby", displayNameFromEmail(new ValidEmail("Ricky Bobby <user@labkey.org>"), 1));
        }

        /**
         * Test that a new user can be created with role specified by startup properties
         */
        @Test
        public void testStartupPropertiesForUserRoles() throws Exception
        {
            // examine the original list of users to ensure the test user is not already created
            ValidEmail userEmail = new ValidEmail(TEST_USER_1_EMAIL);
            Map<ValidEmail, User> originalUserEmailMap = UserManager.getUserEmailMap();
            assertFalse("The user defined in the startup properties was already on the user list for this server: " + userEmail, originalUserEmailMap.containsKey(userEmail));

            // Use test startup properties to add a new user with specified role
            ModuleLoader.getInstance().handleStartupProperties(new UserRolesStartupPropertyHandler(){
                @Override
                public @NotNull Collection<StartupPropertyEntry> getStartupPropertyEntries()
                {
                    return List.of(new StartupPropertyEntry(TEST_USER_1_EMAIL, ",," + TEST_USER_1_ROLE_NAME + ",,", "startup", SCOPE_USER_ROLES));
                }

                @Override
                public boolean performChecks()
                {
                    return false;
                }
            });

            // check that the expected user has been added to the list of users
            Map<ValidEmail, User> revisedUserEmailMap = UserManager.getUserEmailMap();
            assertTrue("The user defined in the startup properties was not added to the list of users: " + userEmail, revisedUserEmailMap.containsKey(userEmail));

            // check that the user has the expected role
            Container rootContainer = ContainerManager.getRoot();
            User user = UserManager.getUser(userEmail);
            assertNotNull(user);
            Role role = RoleManager.getRole(TEST_USER_1_ROLE_NAME);
            assertTrue(
                "The user defined in the startup properties: "  + userEmail + " did not have the specified role: " + TEST_USER_1_ROLE_NAME,
                rootContainer.getPolicy().getAssignedRoles(user)
                    .anyMatch(r -> r.equals(role))
            );

            // delete the test user that was added
            UserManager.deleteUser(user.getUserId());
        }

        /**
         * Test that a new group can be created with role specified by startup properties
         */
        @Test
        public void testStartupPropertiesForGroupRoles()
        {
            // examine the original list of groups to ensure the test group is not already created
            Container rootContainer = ContainerManager.getRoot();
            assertNull("The group defined in the startup properties was already on the server: " + TEST_GROUP_1_NAME, GroupManager.getGroup(rootContainer, TEST_GROUP_1_NAME, GroupEnumType.SITE));

            // Use test startup properties to add a new group with specified role
            ModuleLoader.getInstance().handleStartupProperties(new GroupRolesStartupPropertyHandler(){
                @Override
                public @NotNull Collection<StartupPropertyEntry> getStartupPropertyEntries()
                {
                    return List.of(new StartupPropertyEntry(TEST_GROUP_1_NAME, ",," + TEST_GROUP_1_ROLE_NAME + ",,", "startup", SCOPE_GROUP_ROLES));
                }

                @Override
                public boolean performChecks()
                {
                    return false;
                }
            });

            // check that the expected group has been added
            assertNotNull("The group defined in the startup properties was not added to the list of groups: " + TEST_GROUP_1_NAME, GroupManager.getGroup(rootContainer, TEST_GROUP_1_NAME, GroupEnumType.SITE));

            // check that the group has the expected role
            Group group = GroupManager.getGroup(rootContainer, TEST_GROUP_1_NAME, GroupEnumType.SITE);
            assertNotNull(group);
            Role role = RoleManager.getRole(TEST_GROUP_1_ROLE_NAME);
            assertNotNull(role);
            assertTrue(
                "The group defined in the startup properties: "  + TEST_GROUP_1_NAME + " did not have the specified role: " + TEST_GROUP_1_ROLE_NAME,
                rootContainer.getPolicy().getAssignedRoles(group)
                    .anyMatch(r -> r.equals(role))
            );

            // delete the test group that was added
            deleteGroup(group, TestContext.get().getUser());
        }

        /**
         * Test that a new user can be created with group specified by startup properties
         */
        @Test
        public void testStartupPropertiesForUserGroups() throws Exception
        {
            // examine the original list of users to ensure the test user is not already created
            ValidEmail userEmail = new ValidEmail(TEST_USER_2_EMAIL);
            Map<ValidEmail, User> originalUserEmailMap = UserManager.getUserEmailMap();
            assertFalse("The user defined in the startup properties was already on the user list for this server: " + userEmail, originalUserEmailMap.containsKey(userEmail));

            // Use test startup properties to add a user to the specified group
            ModuleLoader.getInstance().handleStartupProperties(new UserGroupsStartupPropertyHandler(){
                @Override
                public @NotNull Collection<StartupPropertyEntry> getStartupPropertyEntries()
                {
                    return List.of(new StartupPropertyEntry(TEST_USER_2_EMAIL, ",," + TEST_USER_2_GROUP_NAME + ",,", "startup", SCOPE_USER_GROUPS));
                }

                @Override
                public boolean performChecks()
                {
                    return false;
                }
            });

            // check that the expected user has been added to the list of users
            Map<ValidEmail, User> revisedUserEmailMap = UserManager.getUserEmailMap();
            assertTrue("The user defined in the startup properties was not added to the list of users: " + userEmail, revisedUserEmailMap.containsKey(userEmail));

            // check that the user has been added to the specified group
            Container rootContainer = ContainerManager.getRoot();
            User user = UserManager.getUser(userEmail);
            Group group = GroupManager.getGroup(rootContainer, TEST_USER_2_GROUP_NAME, GroupEnumType.SITE);
            assertEquals("The user defined in the startup properties: " + TEST_USER_2_EMAIL + " did not have the specified group: " + TEST_USER_2_GROUP_NAME, "Principal is already a member of this group", getAddMemberError(group, user));

            // delete the test user that was added
            UserManager.deleteUser(user.getUserId());
        }

        @Test
        public void testGetUsersWithPermissions() throws Exception
        {
            final Container parentFolder = JunitUtil.getTestContainer();
            final User testUser = TestContext.get().getUser();

            Container testFolder = null;

            Pair<ValidEmail, User> userAB  = new Pair<>(new ValidEmail("AB@localhost.test"), null);
            Pair<ValidEmail, User> userAC  = new Pair<>(new ValidEmail("AC@localhost.test"), null);
            Pair<ValidEmail, User> userABC = new Pair<>(new ValidEmail("ABC@localhost.test"), null);

            List<Role> createdRoles = new LinkedList<>();

            try
            {
                // Create real users
                for (var p : Arrays.asList(userAB, userAC, userABC))
                {
                    if (null == UserManager.getUser(p.getKey()))
                        addUser(p.getKey(), null, false);
                    p.setValue(UserManager.getUser(p.getKey()));
                }

                testFolder = ContainerManager.createContainer(parentFolder, "getusers_subfolder", testUser);
                MutableSecurityPolicy policy = new MutableSecurityPolicy(testFolder);
                createdRoles.add(addRoleAssignment(policy, userAB.getValue(), new RoleAB(), testUser));
                createdRoles.add(addRoleAssignment(policy, userAC.getValue(), new RoleAC(), testUser));
                createdRoles.add(addRoleAssignment(policy, userABC.getValue(), new RoleAB(), testUser));
                createdRoles.add(addRoleAssignment(policy, userABC.getValue(), new RoleAC(), testUser));

                var usersWithAll = new HashSet<>(getUsersWithPermissions(testFolder, Set.of(PermissionA.class)));
                assertEquals(3, usersWithAll.size());
                assertTrue(usersWithAll.contains(userAB.getValue()));
                assertTrue(usersWithAll.contains(userAC.getValue()));
                assertTrue(usersWithAll.contains(userABC.getValue()));
                var usersWithAny = new HashSet<>(getUsersWithOneOf(testFolder, Set.of(PermissionA.class)));
                assertEquals(usersWithAll, usersWithAny);

                usersWithAll = new HashSet<>(getUsersWithPermissions(testFolder, Set.of(PermissionB.class)));
                assertEquals(2, usersWithAll.size());
                assertTrue(usersWithAll.contains(userAB.getValue()));
                assertTrue(usersWithAll.contains(userABC.getValue()));
                usersWithAny = new HashSet<>(getUsersWithOneOf(testFolder, Set.of(PermissionB.class)));
                assertEquals(usersWithAll, usersWithAny);

                usersWithAll = new HashSet<>(getUsersWithPermissions(testFolder, Set.of(PermissionB.class, PermissionC.class)));
                assertEquals(1, usersWithAll.size());
                assertTrue(usersWithAll.contains(userABC.getValue()));
                usersWithAny = new HashSet<>(getUsersWithOneOf(testFolder, Set.of(PermissionB.class, PermissionC.class)));
                assertEquals(3, usersWithAny.size());
                assertTrue(usersWithAny.contains(userAB.getValue()));
                assertTrue(usersWithAny.contains(userAC.getValue()));
                assertTrue(usersWithAny.contains(userABC.getValue()));
            }
            finally
            {
                createdRoles.forEach(RoleManager::unregisterRole);

                for (var p : Arrays.asList(userAB, userAC, userABC))
                    if (null != p.getValue())
                        UserManager.deleteUser(p.getValue().getUserId());

                ContainerManager.delete(testFolder, testUser);
            }
        }

        private Role addRoleAssignment(MutableSecurityPolicy policy, UserPrincipal principal, Role role, User testUser)
        {
            if (!RoleManager.isPermissionRegistered((Class<? extends Permission>) role.getClass()))
                RoleManager.registerRole(role, false);
            policy.addRoleAssignment(principal, role);
            SecurityPolicyManager.savePolicy(policy, testUser);

            return role;
        }
    }

    static class RoleAB extends AbstractRole implements Role.TestRole
    {
        RoleAB()
        {
            super("RoleAB", "RoleAB", PermissionA.class, PermissionB.class);
        }
    }

    static class RoleAC extends AbstractRole implements Role.TestRole
    {
        RoleAC()
        {
            super("RoleAC", "RoleAC", PermissionA.class, PermissionC.class);
        }
    }

    public static class PermissionA extends AbstractPermission implements Permission.TestPermission
    {
        public PermissionA()
        {
            super("PermissionA","PermissionA");
        }
    }

    public static class PermissionB extends AbstractPermission implements Permission.TestPermission
    {
        public PermissionB()
        {
            super("PermissionB","PermissionB");
        }
    }

    public static class PermissionC extends AbstractPermission implements Permission.TestPermission
    {
        public PermissionC()
        {
            super("PermissionC","PermissionC");
        }
    }
}
