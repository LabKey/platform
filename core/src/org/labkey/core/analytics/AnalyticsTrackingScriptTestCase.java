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
package org.labkey.core.analytics;

import org.apache.commons.lang3.Strings;
import org.jetbrains.annotations.Nullable;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.labkey.api.analytics.AnalyticsService;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.portal.ProjectUrls;
import org.labkey.api.query.QueryUrls;
import org.labkey.api.security.Group;
import org.labkey.api.security.MutableSecurityPolicy;
import org.labkey.api.security.SecurityManager;
import org.labkey.api.security.SecurityPolicyManager;
import org.labkey.api.security.permissions.AbstractContainerScopingTest;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.security.roles.ReaderRole;
import org.labkey.api.settings.AppProps;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.HttpView;
import org.labkey.api.view.ViewContext;
import org.labkey.api.view.ViewServlet;
import org.labkey.api.webdav.WebdavService;
import org.labkey.core.analytics.AnalyticsServiceImpl.TrackingStatus;
import org.labkey.core.query.CoreQuerySchema;
import org.labkey.core.webdav.DavController;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.ContextFactory;
import org.mozilla.javascript.Scriptable;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Runs the emitted tracking script against a stubbed browser page and checks what Google Analytics would receive */
public class AnalyticsTrackingScriptTestCase extends AbstractContainerScopingTest
{
    private static final String MEASUREMENT_ID = "G-JUNIT";
    private static final String RESTRICTED_NAME = "Secret Study";
    private static final String DOCUMENT_TITLE = "Users: /Secret Study";
    private static final String APP_TITLE = "Participant P-1234";
    private static final String FILE_NAME = "study.sky";
    private static final String EXTERNAL_ORIGIN = "https://www.example.com";
    private static final String EXTERNAL_REFERRER = EXTERNAL_ORIGIN + "/search?q=secret";

    /** The call that sendPageView() in @labkey/premium makes */
    private static final String APP_PAGE_VIEW =
        "gtag('event', 'page_view', {page_location: window.location.toString(), page_title: '" + APP_TITLE + "'});";
    private static final String EVENT_WITHOUT_PARAMETERS = "gtag('event', 'login');";
    private static final String EVENT_WITH_PAGE_FIELDS =
        "gtag('event', 'download', {fileName: '" + FILE_NAME + "', page_location: window.location.href, page_title: document.title, page_referrer: document.referrer});";

    private static final Pattern INLINE_SCRIPT = Pattern.compile("<script(?![^>]*\\ssrc=)[^>]*>(.*?)</script>", Pattern.DOTALL);

    private Set<TrackingStatus> _savedStatus;
    private String _savedMeasurementId;
    private String _savedScript;

    private Container _public;
    private Container _restricted;

    @Before
    public void setUp() throws Exception
    {
        AnalyticsServiceImpl svc = AnalyticsServiceImpl.get();
        _savedMeasurementId = svc.getMeasurementId();
        _savedScript = svc.getSavedScript();
        _savedStatus = svc.getTrackingStatus();

        Group guests = Objects.requireNonNull(SecurityManager.getGroup(Group.groupGuests));
        _public = getSharedContainer("Public");
        _restricted = _public.getChild(RESTRICTED_NAME);
        if (null == _restricted)
        {
            grantRole(guests, _public, ReaderRole.class);

            // Deleted along with its parent
            _restricted = ContainerManager.createContainer(_public, RESTRICTED_NAME, getAdmin());
            // Non-empty, so the folder doesn't inherit the parent's policy
            MutableSecurityPolicy policy = new MutableSecurityPolicy(_restricted);
            policy.addRoleAssignment(getAdmin(), ReaderRole.class);
            SecurityPolicyManager.savePolicyForTests(policy, getAdmin());
        }
        assertTrue(_public.hasPermission(guests, ReadPermission.class));
        assertFalse(_restricted.hasPermission(guests, ReadPermission.class));

        svc.setSettings(EnumSet.of(TrackingStatus.ga4FullUrl), MEASUREMENT_ID, null, getAdmin());
    }

    @After
    public void restoreSettings()
    {
        if (null != _savedStatus)
            AnalyticsServiceImpl.get().setSettings(_savedStatus, _savedMeasurementId, _savedScript, getAdmin());
    }

    @Test
    public void testRestrictedFolder()
    {
        for (boolean appView : new boolean[]{false, true})
        {
            Page page = actionPage(gridUrl(_restricted), EXTERNAL_REFERRER, appView);
            String message = "Restricted folder, appView=" + appView;
            DataLayer dataLayer = load(page, APP_PAGE_VIEW, EVENT_WITHOUT_PARAMETERS, EVENT_WITH_PAGE_FIELDS);

            assertEquals(message, !appView, dataLayer.config().getBoolean("send_page_view"));
            for (Report report : dataLayer.reports(page))
            {
                assertEquals(message + ", " + report.event() + ": page_location", redactedLocation(page, _restricted), report.location());
                assertEquals(message + ", " + report.event() + ": page_title", _restricted.getId(), report.title());
                assertEquals(message + ", " + report.event() + ": page_referrer", EXTERNAL_ORIGIN, Strings.CS.removeEnd(report.referrer(), "/"));
            }
            assertEquals(message + ": other parameters are kept", FILE_NAME, dataLayer.events().getLast().getString("fileName"));
        }
    }

    @Test
    public void testNoUsableContainer()
    {
        ActionURL missing = new ActionURL("project", "begin", null).setExtraPath("/No Such Folder").addParameter("pageId", "secret");

        for (Page page : List.of(
            webdavPage(_public),
            webdavPage(_restricted),
            actionPage(missing, EXTERNAL_REFERRER, false)))
        {
            String location = redactedLocation(page, null);
            for (Report report : load(page, APP_PAGE_VIEW, EVENT_WITHOUT_PARAMETERS, EVENT_WITH_PAGE_FIELDS).reports(page))
            {
                String message = page.href() + ", " + report.event();
                assertEquals(message + ": page_location", location, report.location());
                assertEquals(message + ": page_referrer", EXTERNAL_ORIGIN, Strings.CS.removeEnd(report.referrer(), "/"));
                assertFalse(message + ": blank page_title falls back to document.title", report.title().isBlank());
                assertNotEquals(message + ": page_title", DOCUMENT_TITLE, report.title());
                assertNotEquals(message + ": page_title", APP_TITLE, report.title());
            }
        }
    }

    @Test
    public void testGuestReadableFolder()
    {
        for (boolean appView : new boolean[]{false, true})
        {
            Page page = actionPage(gridUrl(_public), EXTERNAL_REFERRER, appView);
            DataLayer dataLayer = load(page, APP_PAGE_VIEW, EVENT_WITHOUT_PARAMETERS);

            assertEquals(!appView, dataLayer.config().getBoolean("send_page_view"));
            assertEquals("Guest-readable folder, appView=" + appView, List.of(
                new Report("config", page.href(), DOCUMENT_TITLE, EXTERNAL_REFERRER),
                new Report("page_view", page.href(), APP_TITLE, EXTERNAL_REFERRER),
                new Report("login", page.href(), DOCUMENT_TITLE, EXTERNAL_REFERRER)), dataLayer.reports(page));
        }
    }

    @Test
    public void testReferrer()
    {
        String base = ActionURL.getBaseServerURL();
        String origin = beginUrl(_public).getBaseServerURI();
        ActionURL missing = new ActionURL("project", "begin", null).setExtraPath("/No Such Folder");

        record Case(String referrer, String fromPublic, String fromRestricted) {}

        for (Case c : List.of(
            new Case("", "", ""),
            new Case(EXTERNAL_REFERRER, EXTERNAL_REFERRER, EXTERNAL_ORIGIN),
            new Case(gridUrl(_public).getURIString(), gridUrl(_public).getURIString(), origin),
            new Case(gridUrl(_restricted).getURIString(), origin, origin),
            new Case(base + "/" + _restricted.getId() + "/project-begin.view", origin, origin),
            new Case(base + "/project" + _restricted.getEncodedPath() + "begin.view", origin, origin),
            new Case(missing.getURIString(), origin, origin),
            new Case(base + "/reports/secret.html", origin, origin),
            new Case(webdavUrl(_public), origin, origin),
            new Case(webdavUrl(_restricted), origin, origin)))
        {
            for (Container container : List.of(_public, _restricted))
            {
                Page page = actionPage(beginUrl(container), c.referrer(), false);
                String expected = container == _public ? c.fromPublic() : c.fromRestricted();
                for (Report report : load(page, APP_PAGE_VIEW, EVENT_WITHOUT_PARAMETERS).reports(page))
                {
                    String actual = expected.equals(c.referrer()) ? report.referrer() : Strings.CS.removeEnd(report.referrer(), "/");
                    assertEquals(container.getName() + " page, referrer " + c.referrer() + ", " + report.event(), expected, actual);
                }
            }
        }
    }

    @Test
    public void testCustomScriptPageUrl()
    {
        AnalyticsServiceImpl.get().setSettings(EnumSet.of(TrackingStatus.script), MEASUREMENT_ID, "${PAGE_URL}", getAdmin());

        String serverGuid = AppProps.getInstance().getServerGUID().replace('-', '.');
        String redactedQuery = "?serverGUID=" + serverGuid;
        String origin = beginUrl(_public).getBaseServerURI();
        Page publicPage = actionPage(gridUrl(_public), "", false);
        Page restrictedPage = actionPage(gridUrl(_restricted), "", false);
        Page webdavPage = webdavPage(_restricted);

        assertEquals("Guest-readable folder", gridUrl(_public).addParameter("serverGUID", serverGuid).toString(), trackingScript(publicPage));
        assertEquals("Restricted folder", redactedLocation(restrictedPage, _restricted).substring(origin.length()) + redactedQuery, trackingScript(restrictedPage));
        assertEquals("WebDAV listing", redactedLocation(webdavPage, null).substring(origin.length()) + redactedQuery, trackingScript(webdavPage));
    }

    private static ActionURL gridUrl(Container c)
    {
        return PageFlowUtil.urlProvider(QueryUrls.class).urlExecuteQuery(c, CoreQuerySchema.NAME, CoreQuerySchema.USERS_TABLE_NAME)
            .addParameter("query.Email~eq", "patient@labkey.test");
    }

    private static ActionURL beginUrl(Container c)
    {
        return PageFlowUtil.urlProvider(ProjectUrls.class).getBeginURL(c);
    }

    private static String webdavUrl(Container c)
    {
        return ActionURL.getBaseServerURL() + WebdavService.getPath().append(c.getParsedPath()).encode("/", "/");
    }

    /** What a restricted page reports. A null container means the entity ID is left out. */
    private static String redactedLocation(Page page, @Nullable Container c)
    {
        ActionURL url = page.context().getActionURL();
        return ActionURL.getBaseServerURL() + "/" + (null == c ? "" : c.getId() + "/") + url.getController() + "-" + url.getAction() + ".view";
    }

    /** A page in the browser: the server's context for the request, window.location, and document.referrer */
    private record Page(ViewContext context, String href, String referrer) {}

    private Page actionPage(ActionURL url, String referrer, boolean appView)
    {
        ViewContext context = createContext(url, referrer);
        context.setAppView(appView);
        return new Page(context, url.getURIString() + "#/samples/P-1234", referrer);
    }

    /** Mirrors the request and context that WebdavServlet sets up, which has the root container instead of the listed one */
    private Page webdavPage(Container c)
    {
        String path = WebdavService.getPath().append(c.getParsedPath()).toString("/", "/");
        ViewContext context = createContext(new ActionURL(DavController.name, "get", null).addParameter("path", path), EXTERNAL_REFERRER);
        String href = webdavUrl(c);

        MockHttpServletRequest request = (MockHttpServletRequest) context.getRequestOrThrow();
        request.setRequestURI(href.substring(beginUrl(c).getBaseServerURI().length()));
        request.setServletPath("/" + WebdavService.getServletPath());
        request.setPathInfo(path.substring(request.getServletPath().length()));
        request.setAttribute(ViewServlet.ORIGINAL_URL_STRING, href);

        return new Page(context, href, EXTERNAL_REFERRER);
    }

    private ViewContext createContext(ActionURL url, String referrer)
    {
        Map<String, Object> headers = referrer.isEmpty() ? Map.of() : Map.of("Referer", referrer);
        ViewContext context = new ViewContext(ViewServlet.mockRequest("GET", url, getAdmin(), headers, null), null, url);
        context.setUser(getAdmin());
        return context;
    }

    private static String trackingScript(Page page)
    {
        // The script nonce comes from the current page config
        try (var _ = HttpView.initForRequest(page.context(), page.context().getRequest(), null))
        {
            return AnalyticsService.get().getTrackingScript(page.context());
        }
    }

    /** The page fields GA4 records for one event */
    private record Report(String event, String location, String title, String referrer) {}

    /** @param config parameters of the config command, which apply to every event that doesn't set its own */
    private record DataLayer(JSONObject config, List<JSONObject> events)
    {
        /** The first report stands for the events GA4 collects by itself, such as the automatic page view */
        List<Report> reports(Page page)
        {
            List<Report> result = new ArrayList<>();
            result.add(report("config", new JSONObject(), page));
            events.forEach(event -> result.add(report(event.getString("event"), event, page)));
            return result;
        }

        private Report report(String name, JSONObject params, Page page)
        {
            return new Report(name,
                value("page_location", params, page.href()),
                value("page_title", params, DOCUMENT_TITLE),
                value("page_referrer", params, page.referrer()));
        }

        private String value(String field, JSONObject params, String browserValue)
        {
            return params.optString(field, config.optString(field, browserValue));
        }
    }

    /** Runs the page's tracking script and then the given gtag calls, and returns what landed in dataLayer */
    private static DataLayer load(Page page, String... gtagCalls)
    {
        StringBuilder script = new StringBuilder();
        Matcher matcher = INLINE_SCRIPT.matcher(trackingScript(page));
        while (matcher.find())
            script.append(matcher.group(1)).append("\n");
        assertFalse("No inline script was emitted", script.isEmpty());

        JSONArray entries = new JSONArray(evaluate(page, script + String.join("\n", gtagCalls)));
        JSONObject config = null;
        List<JSONObject> events = new ArrayList<>();
        for (int i = 0; i < entries.length(); i++)
        {
            JSONObject entry = entries.getJSONObject(i);
            JSONArray args = entry.getJSONArray("args");
            assertEquals("gtag.js ignores dataLayer entries that aren't arguments objects: " + args, "[object Arguments]", entry.getString("type"));

            JSONObject params = args.optJSONObject(2, new JSONObject());
            switch (args.getString(0))
            {
                case "config" -> {
                    assertEquals(MEASUREMENT_ID, args.getString(1));
                    config = params;
                }
                case "event" -> events.add(params.put("event", args.getString(1)));
            }
        }
        assertNotNull("No config command", config);
        assertEquals("Events in dataLayer", gtagCalls.length, events.size());
        return new DataLayer(config, events);
    }

    private static String evaluate(Page page, String script)
    {
        URIParts uri = URIParts.of(page.href());
        JSONObject location = new JSONObject(Map.of(
            "href", page.href(),
            "origin", uri.origin(),
            "protocol", uri.protocol(),
            "host", uri.host(),
            "pathname", uri.pathname(),
            "search", uri.search(),
            "hash", uri.hash()));
        String browser = "var window = this;\n" +
            "var location = " + location + ";\n" +
            "location.toString = function() { return this.href; };\n" +
            "var document = " + new JSONObject(Map.of("title", DOCUMENT_TITLE, "referrer", page.referrer(), "URL", page.href())) + ";\n" +
            "document.location = location;\n";
        String result = "\nJSON.stringify(dataLayer.map(function(entry) {" +
            " return {type: Object.prototype.toString.call(entry), args: Array.prototype.slice.call(entry)}; }));";

        // A private factory, because the global one is the sandbox for trigger scripts
        Context cx = new ContextFactory().enterContext();
        try
        {
            cx.setLanguageVersion(Context.VERSION_1_8);
            cx.setOptimizationLevel(-1);
            Scriptable scope = cx.initStandardObjects();
            return Context.toString(cx.evaluateString(scope, browser + script + result, "trackingScript", 1, null));
        }
        finally
        {
            Context.exit();
        }
    }

    /** The parts of window.location, which keep their delimiters and are never null, unlike java.net.URI's */
    private record URIParts(String protocol, String host, String pathname, String search, String hash)
    {
        private static final Pattern URL = Pattern.compile("(https?:)//([^/?#]+)([^?#]*)(\\?[^#]*)?(#.*)?");

        static URIParts of(String href)
        {
            Matcher m = URL.matcher(href);
            assertTrue(href, m.matches());
            return new URIParts(m.group(1), m.group(2), m.group(3), m.group(4) == null ? "" : m.group(4), m.group(5) == null ? "" : m.group(5));
        }

        String origin()
        {
            return protocol + "//" + host;
        }
    }
}
