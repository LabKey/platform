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
package org.labkey.api.security.permissions;

import jakarta.servlet.http.HttpServletResponse;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.ClassRule;
import org.junit.rules.TestRule;
import org.junit.runners.model.Statement;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.module.Module;
import org.labkey.api.security.MutableSecurityPolicy;
import org.labkey.api.security.SecurityManager;
import org.labkey.api.security.SecurityPolicyManager;
import org.labkey.api.security.User;
import org.labkey.api.security.UserPrincipal;
import org.labkey.api.security.UserManager;
import org.labkey.api.security.ValidEmail;
import org.labkey.api.security.roles.ReaderRole;
import org.labkey.api.security.roles.Role;
import org.labkey.api.security.roles.RoleManager;
import org.labkey.api.util.JunitUtil;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.Pair;
import org.labkey.api.util.TestContext;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.ViewServlet;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Base class for "container scoping" (a.k.a. broken-object-level-authorization / BOLA / IDOR) integration tests. These
 * tests verify that an action whose {@code @RequiresPermission} annotation is correct for the current container still
 * rejects an object resolved by a global id that belongs to a <em>different</em> container.
 *
 * <p>The repeated scaffolding lives here so each subclass keeps only its data fixture and the action under test:
 * <ul>
 *   <li>{@link #createContainer(String, Module...)} — make a throwaway child of the junit container (auto-cleaned).</li>
 *   <li>{@link #getSharedContainer(String, Module...)} — the same, but reused across the class's tests, which must
 *       then assert only on data they create.</li>
 *   <li>{@link #createUserInRole(Container, Class)} — make a user with a role assigned in <em>one</em> folder only
 *       (auto-cleaned). Use this to obtain a caller who is, say, admin in folder A, but has no rights in folder B.</li>
 *   <li>{@link #createRestrictedContainer(String, Module...)} — a throwaway container only site admins can read.</li>
 *   <li>{@link #createProject(String, Module...)} — a throwaway top-level project, for code that depends on project-level state.</li>
 *   <li>{@link #grantRootRole(User, Class)} — grant a site-wide role such as Platform Developer (auto-cleaned).</li>
 *   <li>{@link #get(ActionURL, User)} / {@link #post(ActionURL, User)} — dispatch an in-JVM request as a given user
 *       and inspect the {@link MockHttpServletResponse} status. Parameters travel on the {@link ActionURL}.</li>
 * </ul>
 *
 * <p>Note: WebDAV verbs (MOVE, PROPPATCH, ...) are not served through {@link ViewServlet} dispatch, so a WebDAV test
 * should still use this class for its container/user fixtures but drive the verb through {@code WebdavServlet} itself.
 */
public abstract class AbstractContainerScopingTest extends Assert
{
    private static final Map<String, Object> FORM_HEADERS = Map.of("Content-Type", "application/x-www-form-urlencoded");
    private static final Map<String, Object> JSON_HEADERS = Map.of("Content-Type", "application/json");

    // Keyed by test class so one class's cleanup never deletes another's
    private static final Map<Class<?>, Map<String, Container>> SHARED_CONTAINERS = new ConcurrentHashMap<>();

    @ClassRule
    public static final TestRule SHARED_CONTAINER_CLEANUP = (base, description) -> new Statement()
    {
        @Override
        public void evaluate() throws Throwable
        {
            try
            {
                base.evaluate();
            }
            finally
            {
                Map<String, Container> shared = SHARED_CONTAINERS.remove(description.getTestClass());
                if (shared != null)
                    shared.values().forEach(AbstractContainerScopingTest::deleteQuietly);
            }
        }
    };

    private final List<Container> _containers = new ArrayList<>();
    private final List<User> _users = new ArrayList<>();
    private final List<Pair<User, Class<? extends Role>>> _rootRoleGrants = new ArrayList<>();
    private JunitUtil.Restorer _guestAccess = null;

    /** The site-admin user (from {@link TestContext}) that owns the test fixtures. */
    protected User getAdmin()
    {
        return TestContext.get().getUser();
    }

    /**
     * Create a throwaway child container of the junit container, named uniquely per test class, registered for
     * automatic cleanup. Callers pass a short local name (e.g. "A"/"B"/"Source"); the class name is prepended so two
     * test classes can both ask for "A" without colliding.
     */
    protected Container createContainer(String name, org.labkey.api.module.Module... enabledModules)
    {
        Container c = activateModules(createFreshContainer(name), enabledModules);
        _containers.add(c);
        return c;
    }

    /** Like {@link #createContainer(String, Module...)}, but with its own policy, so only site admins can read it */
    protected Container createRestrictedContainer(String name, Module... enabledModules)
    {
        Container c = createContainer(name, enabledModules);
        // Non-empty, so the folder doesn't inherit the parent's policy
        MutableSecurityPolicy policy = new MutableSecurityPolicy(c);
        policy.addRoleAssignment(getAdmin(), ReaderRole.class);
        SecurityPolicyManager.savePolicyForTests(policy, getAdmin());
        return c;
    }

    /**
     * Create a throwaway subfolder of {@code parent} (for example, one from {@link #createContainer(String, Module...)}),
     * registered for cleanup ahead of its parent.
     */
    protected Container createChildContainer(Container parent, String name, Module... enabledModules)
    {
        Container c = activateModules(ContainerManager.createContainer(parent, name, getAdmin()), enabledModules);
        _containers.addFirst(c);
        return c;
    }

    /**
     * Create a throwaway top-level project, registered for automatic cleanup. Use it only when the code under test
     * depends on project-level state (project settings, the project's own policy, /Shared-vs-project lookups);
     * otherwise {@link #createContainer(String, Module...)} is enough.
     */
    protected Container createProject(String name, Module... enabledModules)
    {
        Container c = activateModules(createFreshContainer(ContainerManager.getRoot(), "_junit-", name), enabledModules);
        _containers.add(c);
        return c;
    }

    /**
     * Like {@link #createContainer(String, Module...)}, but created once and reused by every test in the class, then
     * deleted after the last one. Container deletes are slow, so prefer this whenever a test only asserts on data it
     * creates itself. Users and role grants are still per test.
     */
    protected Container getSharedContainer(String name, Module... enabledModules)
    {
        return SHARED_CONTAINERS.computeIfAbsent(getClass(), k -> new ConcurrentHashMap<>())
            .computeIfAbsent(name, n -> activateModules(createFreshContainer("shared-" + n), enabledModules));
    }

    private Container createFreshContainer(String name)
    {
        return createFreshContainer(JunitUtil.getTestContainer(), "", name);
    }

    private Container createFreshContainer(Container parent, String leading, String name)
    {
        // Use the fully-qualified class name, not getSimpleName(): the nested test class is named
        // "ContainerScopingTestCase" in nearly every controller, so getSimpleName() would give them all the SAME
        // /_junit child path and they would share fixtures (and collide on unique constraints across runs). Sanitize
        // to a valid folder name, and force-delete any fixture an interrupted prior run left behind so each run starts
        // from a clean container even when a previous @After could not complete.
        String prefix = getClass().getName().replaceAll("[^A-Za-z0-9]", "_");
        var path = parent.getParsedPath().append(leading + prefix + "-" + name, true);
        Container existing = ContainerManager.getForPath(path);
        if (existing != null)
            ContainerManager.deleteAll(existing, getAdmin());
        return ContainerManager.ensureContainer(path, getAdmin());
    }

    protected Container activateModules(Container c, Module... enabledModules)
    {
        if (enabledModules.length > 0)
        {
            Set<org.labkey.api.module.Module> m = new HashSet<>(c.getActiveModules());
            Collections.addAll(m, enabledModules);
            c.setActiveModules(m, getAdmin());
        }
        return c;
    }

    /**
     * Create a user that has {@code role} assigned in {@code scope} <em>only</em> (it has no rights in any other
     * container), registered for automatic cleanup. This is the canonical way to build a caller who is privileged in
     * one folder but not another. Do not use {@code LimitedUser} for this — that grants roles unconditionally in every
     * container.
     */
    protected User createUserInRole(Container scope, Class<? extends Role> role) throws Exception
    {
        User user = createUser();
        grantRole(user, scope, role);
        return user;
    }

    /** Create a user with no role assignments, registered for automatic cleanup. */
    protected User createUser() throws Exception
    {
        String email = getClass().getSimpleName().toLowerCase() + "-" + _users.size() + "@containerscoping.test";
        User user = SecurityManager.addUser(new ValidEmail(email), null).getUser();
        _users.add(user);
        return user;
    }

    /**
     * Grant {@code role} to an existing user or group (including Guests) in {@code scope}, on top of any roles it
     * already holds in that container. Use this to build a caller with different roles in different folders (e.g. delete rights in a source
     * folder but only read access in a target folder).
     */
    protected void grantRole(UserPrincipal principal, Container scope, Class<? extends Role> role) throws Exception
    {
        MutableSecurityPolicy policy = new MutableSecurityPolicy(scope.getPolicy());
        policy.addRoleAssignment(principal, role);
        SecurityPolicyManager.savePolicyForTests(policy, getAdmin());
    }

    /**
     * Grant {@code role} to {@code user} at the site level, for permissions that are only ever checked against the root
     * container (Platform Developer and the other {@code User.isTrusted*} roles). Registered for cleanup: the root
     * policy is site-wide, so an assignment left behind would outlive the test.
     */
    protected void grantRootRole(User user, Class<? extends Role> role) throws Exception
    {
        grantRole(user, ContainerManager.getRoot(), role);
        _rootRoleGrants.add(new Pair<>(user, role));
    }

    /**
     * Dispatch a GET to the action addressed by {@code url} as {@code user}. Put request parameters on the URL. No
     * request-body Content-Type is sent: a GET carries no body, and an "application/json" Content-Type would make an
     * API action ({@code ReadOnlyApiAction}) try to parse the empty body as JSON and fail with 400 before its
     * {@code execute()} runs. With no Content-Type the form binds from the URL parameters, as a real GET would.
     */
    protected MockHttpServletResponse get(ActionURL url, User user) throws Exception
    {
        return ViewServlet.GET(url, user, Map.of());
    }

    /** Dispatch a POST to the action addressed by {@code url} as {@code user}. Put request parameters on the URL. */
    protected MockHttpServletResponse post(ActionURL url, User user) throws Exception
    {
        return ViewServlet.POST(url, user, FORM_HEADERS, null);
    }

    /** Dispatch a POST as {@code user} with {@code parameters} in a form-encoded body, for values refused on a URL. */
    protected MockHttpServletResponse postForm(ActionURL url, User user, Map<String, String> parameters) throws Exception
    {
        return ViewServlet.POST(url, user, FORM_HEADERS, PageFlowUtil.toQueryString(parameters.entrySet()));
    }

    /** Like {@link #postForm(ActionURL, User, Map)}, but as guest in {@code session}, for login flows that span requests */
    protected MockHttpServletResponse postForm(ActionURL url, MockHttpSession session, Map<String, String> parameters) throws Exception
    {
        return postForm(url, User.guest, session, parameters);
    }

    /** Like {@link #postForm(ActionURL, User, Map)}, but in {@code session}, for login flows that span requests */
    protected MockHttpServletResponse postForm(ActionURL url, User user, MockHttpSession session, Map<String, String> parameters) throws Exception
    {
        MockHttpServletRequest request = (MockHttpServletRequest)ViewServlet.mockRequest("POST", url, user, FORM_HEADERS, PageFlowUtil.toQueryString(parameters.entrySet()));
        request.setSession(session);
        return ViewServlet.mockDispatch(request, null);
    }

    /** Dispatch a GET as guest in {@code session} with extra request {@code headers}, for login flows that span requests */
    protected MockHttpServletResponse get(ActionURL url, MockHttpSession session, Map<String, Object> headers) throws Exception
    {
        MockHttpServletRequest request = (MockHttpServletRequest)ViewServlet.mockRequest("GET", url, User.guest, headers, null);
        request.setSession(session);
        return ViewServlet.mockDispatch(request, null);
    }

    /** Dispatch a JSON POST to a {@code @Marshal(Jackson)} API action, with {@code body} supplied as the request body. */
    protected MockHttpServletResponse postJson(ActionURL url, User user, JSONObject body) throws Exception
    {
        return ViewServlet.POST(url, user, JSON_HEADERS, body.toString());
    }

    /** Assert that a dispatched response has the expected HTTP status code. */
    protected void assertStatus(int expected, HttpServletResponse response)
    {
        assertEquals("Unexpected HTTP status", expected, response.getStatus());
    }

    @After
    public void cleanupContainerScopingFixtures()
    {
        User admin = getAdmin();

        if (!_rootRoleGrants.isEmpty())
        {
            try
            {
                MutableSecurityPolicy rootPolicy = new MutableSecurityPolicy(ContainerManager.getRoot().getPolicy());
                // Remove only what grantRootRole added: clearAssignedRoles() would drop every root assignment the
                // principal holds, which is site-wide and unrecoverable if the caller passed a pre-existing user.
                _rootRoleGrants.forEach(grant -> rootPolicy.removeRoleAssignment(grant.getKey(), RoleManager.getRole(grant.getValue())));
                SecurityPolicyManager.savePolicyForTests(rootPolicy, admin);
            }
            catch (Exception ignored)
            {
            }
            _rootRoleGrants.clear();
        }

        for (User user : _users)
        {
            try
            {
                UserManager.deleteUser(user.getUserId());
            }
            catch (Exception ignored)
            {
            }
        }
        _users.clear();

        _containers.forEach(AbstractContainerScopingTest::deleteQuietly);
        _containers.clear();

        if (_guestAccess != null)
        {
            _guestAccess.close();
            _guestAccess = null;
        }
    }

    /** Allow guest access for the rest of the test, for tests that act as the guest. Restored after the test. */
    protected void allowGuestAccess()
    {
        if (_guestAccess == null)
            _guestAccess = JunitUtil.allowGuestAccess();
    }

    private static void deleteQuietly(Container c)
    {
        try
        {
            ContainerManager.deleteAll(c, TestContext.get().getUser());
        }
        catch (Exception ignored)
        {
        }
    }
}
