/*
 * Copyright (c) 2008-2026 LabKey Corporation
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

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.labkey.api.analytics.AnalyticsService;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.CoreSchema;
import org.labkey.api.data.DbScope;
import org.labkey.api.data.PropertyManager;
import org.labkey.api.data.PropertyManager.WritablePropertyMap;
import org.labkey.api.module.ModuleLoader;
import org.labkey.api.security.Directive;
import org.labkey.api.security.User;
import org.labkey.api.security.UserManager;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.settings.AbstractWriteableSettingsGroup;
import org.labkey.api.settings.AppProps;
import org.labkey.api.settings.StandardStartupPropertyHandler;
import org.labkey.api.settings.StartupProperty;
import org.labkey.api.settings.StartupPropertyEntry;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.StringExpression;
import org.labkey.api.util.StringExpressionFactory;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.HttpView;
import org.labkey.api.view.ViewContext;
import org.labkey.core.webdav.DavController;
import org.labkey.filters.ContentSecurityPolicyFilter;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class AnalyticsServiceImpl implements AnalyticsService
{
    private static final String SEPARATOR = ",";
    private static final String GOOGLE_TAG_MANAGER_URL = "https://www.googletagmanager.com";
    private static final String GOOGLE_URL = "https://www.google.com";
    private static final String ANALYTICS_CSP_KEY = AnalyticsServiceImpl.class.getName();

    public static AnalyticsServiceImpl get()
    {
        return (AnalyticsServiceImpl) AnalyticsService.get();
    }

    public static void register()
    {
        AnalyticsService.setInstance(new AnalyticsServiceImpl());
    }


    private static final String PROP_CATEGORY = "analytics";

    public enum TrackingStatus
    {
        disabled
                {
                    @Override
                    public String getRawScript()
                    {
                        return "";
                    }
                },
        ga4FullUrl
                {
                    @Override
                    public String getRawScript()
                    {
                        return GA4_TRACKING_SCRIPT_TEMPLATE;
                    }
                },
        /** Custom tracking script */
        script
                {
                    @Override
                    public String getRawScript()
                    {
                        return get().getSavedScript();
                    }
                };

        public abstract String getRawScript();
    }

    public enum AnalyticsProperty implements StartupProperty
    {
        trackingStatus("Analytics tracking status. Valid values (comma delimited listing allowed): " + Arrays.toString(TrackingStatus.values())),
        measurementId("Google Analytics 4 Measurement ID"),
        trackingScript("Custom analytics script");

        private final String _description;

        AnalyticsProperty(String description)
        {
            _description = description;
        }

        @Override
        public String getDescription()
        {
            return _description;
        }
    }

    public void resetCSP()
    {
        ContentSecurityPolicyFilter.unregisterAllowedSources(ANALYTICS_CSP_KEY, Directive.Connection);
        ContentSecurityPolicyFilter.unregisterAllowedSources(ANALYTICS_CSP_KEY, Directive.Image);

        if (getTrackingStatus().contains(TrackingStatus.ga4FullUrl))
        {
            // Per https://developers.google.com/tag-platform/security/guides/csp (plus other variants we have seen in the wild)
            ContentSecurityPolicyFilter.registerAllowedSources(ANALYTICS_CSP_KEY, Directive.Connection, "https://*.googletagmanager.com", "https://*.google-analytics.com", "https://*.analytics.google.com", GOOGLE_URL);
            ContentSecurityPolicyFilter.registerAllowedSources(ANALYTICS_CSP_KEY, Directive.Image, GOOGLE_TAG_MANAGER_URL);
        }
    }

    private String getProperty(AnalyticsProperty property)
    {
        Map<String, String> properties = PropertyManager.getProperties(PROP_CATEGORY);
        return properties.get(property.toString());
    }

    public void setSettings(Set<TrackingStatus> trackingStatus, String measurementId, String script, User user)
    {
        AnalyticsSettingsGroup g = new AnalyticsSettingsGroup();
        g.store(trackingStatus, measurementId, script, user);
    }

    /** Issue 36870 - an admittedly clunky way to hook into audit behavior */
    private static class AnalyticsSettingsGroup extends AbstractWriteableSettingsGroup
    {
        @Override
        protected String getType()
        {
            return "Analytics";
        }

        @Override
        protected String getGroupName()
        {
            return PROP_CATEGORY;
        }

        @Override
        protected User getPropertyConfigUser()
        {
            return PropertyManager.SHARED_USER;
        }

        public void store(Set<TrackingStatus> trackingStatus, String measurementId, String script, User user)
        {
            Container c = ContainerManager.getRoot();
            makeWriteable(c);

            try (DbScope.Transaction t = CoreSchema.getInstance().getScope().ensureTransaction())
            {
                String statusString = StringUtils.trimToNull(StringUtils.join(trackingStatus.toArray(), SEPARATOR));
                storeStringValue(AnalyticsProperty.trackingStatus.toString(), statusString);
                storeStringValue(AnalyticsProperty.measurementId.toString(), StringUtils.trimToNull(measurementId));
                storeStringValue(AnalyticsProperty.trackingScript.toString(), StringUtils.trimToNull(script));

                save();
                writeAuditLogEvent(c, user);
                t.commit();
            }

            get().resetCSP();
        }
    }

    @NotNull
    public Set<TrackingStatus> getTrackingStatus()
    {
        String allStatuses = getProperty(AnalyticsProperty.trackingStatus);
        if (allStatuses == null)
        {
            return Collections.emptySet();
        }

        Set<TrackingStatus> result = new HashSet<>();

        for (String status : allStatuses.split(SEPARATOR))
        {
            try
            {
                result.add(TrackingStatus.valueOf(status));
            }
            catch (IllegalArgumentException ignored) {}
        }
        return result;
    }

    public String getMeasurementId()
    {
        return getProperty(AnalyticsProperty.measurementId);
    }

    /** Null if no container identifies the page. WebDAV requests always have the root container, not the listed folder. */
    private static @Nullable Container getPageContainer(ViewContext context)
    {
        return DavController.name.equals(context.getActionURL().getController()) ? null : context.getContainer();
    }

    private static boolean isGuestReadable(@Nullable Container c)
    {
        return null != c && c.hasPermission(UserManager.getGuestUser(), ReadPermission.class);
    }

    /** The page's URL with the container's entity ID, if there is a container, in place of its path, and without parameters */
    private static ActionURL getRedactedUrl(ActionURL url, @Nullable Container c)
    {
        return new ActionURL(url.getController(), url.getAction(), null).setExtraPath(null == c ? "" : c.getId());
    }

    /**
     * Returns the page URL, without the server name, that custom scripts get as ${PAGE_URL}.
     * For privacy reasons, if guests can't read the container, we strip off the URL parameters and replace the container
     * path with its entity ID.
     * We append the serverGUID parameter to the URL.
     */
    private static String getSanitizedUrl(ViewContext context)
    {
        Container c = getPageContainer(context);
        ActionURL actionUrl = isGuestReadable(c) ? context.cloneActionURL() : getRedactedUrl(context.getActionURL(), c);

        // Add the server GUID to the URL.  Remove the "-" because they are problematic for Google Analytics regular
        // expressions.
        String guid = AppProps.getInstance().getServerGUID();
        guid = Strings.CS.replace(guid, "-", ".");
        actionUrl.addParameter("serverGUID", guid);
        return actionUrl.toString();
    }

    // Not java.net.URI, which rejects characters that browsers leave unencoded in external URLs
    private static final Pattern REFERRER_PATTERN = Pattern.compile("[a-z][a-z0-9+.-]*://([^/\\\\?#]*)([^?#]*)", Pattern.CASE_INSENSITIVE);
    private static final int MAX_REFERRER_PATH_LENGTH = 2048;

    /** Whether the request came from a page on this server that isn't known to be in a guest-readable folder */
    private static boolean isReferrerRestricted(@Nullable HttpServletRequest request)
    {
        String referrer = null == request ? null : request.getHeader("Referer");
        if (StringUtils.isBlank(referrer))
            return false;

        Matcher matcher = REFERRER_PATTERN.matcher(referrer);
        if (!matcher.lookingAt())
            return true;

        // Ignore the scheme and port, which can differ from the browser's when there's a proxy
        String host = normalizeHost(matcher.group(1).replaceFirst("^.*@", "").replaceFirst(":\\d*$", ""));
        if (!host.equalsIgnoreCase(normalizeHost(request.getServerName())) && !host.equalsIgnoreCase(normalizeHost(AppProps.getInstance().getServerName())))
            return false;

        String path = matcher.group(2);
        if (matcher.end() == referrer.length() && (path.isEmpty() || "/".equals(path)))
            return false; // Already just an origin

        // ActionURL accepts any path that starts with the same characters as the context path
        if (path.length() > MAX_REFERRER_PATH_LENGTH || !path.startsWith(AppProps.getInstance().getContextPath() + "/"))
            return true;

        // Without an action's extension, the last part of the path could be a folder or file name
        if (!path.endsWith(".view") && !path.endsWith(".post"))
            return true;

        try
        {
            ActionURL url = new ActionURL(matcher.group());
            return !url.isCanonical()
                || !isRegisteredController(url.getController())
                || !isGuestReadable(ContainerManager.getForPath(url.getParsedExtraPath()));
        }
        catch (IllegalArgumentException e)
        {
            return true;
        }
    }

    // Not getModuleForController(), which accepts, and permanently caches, any name that starts with a controller's name and a dash
    private static boolean isRegisteredController(String name)
    {
        return ModuleLoader.getInstance().getModules().stream()
            .flatMap(m -> m.getControllerNameToClass().keySet().stream())
            .anyMatch(name::equalsIgnoreCase);
    }

    /** Drops the trailing dot of a fully qualified name and the brackets of an IPv6 address */
    private static String normalizeHost(@Nullable String host)
    {
        return StringUtils.strip(Strings.CS.removeEnd(StringUtils.trimToEmpty(host), "."), "[]");
    }

    /**
     * Returns the JavaScript properties that replace what the browser reports to Google Analytics 4, or null if there's
     * nothing to redact.
     */
    private static @Nullable String getRedactedPageFields(ViewContext context)
    {
        Container c = getPageContainer(context);
        boolean guestReadable = isGuestReadable(c);
        if (guestReadable && !isReferrerRestricted(context.getRequest()))
            return null;

        String referrer = "page_referrer: document.referrer.split(/[/?#]/, 3).join('/')";
        if (guestReadable)
            return referrer;

        // Google Analytics falls back to document.title if the title is blank
        String title = null == c ? "Restricted page" : c.getId();
        return "page_location: window.location.origin + " + PageFlowUtil.jsString(getRedactedUrl(context.getActionURL(), c)) +
            ", page_title: " + PageFlowUtil.jsString(title) +
            ", " + referrer;
    }


    private static final String GA4_TRACKING_SCRIPT_TEMPLATE =
            """
                    <!-- Global site tag (gtag.js) - Google Analytics -->
                    <script async src="${GA4_JS:htmlEncode}" nonce="${SCRIPT_NONCE:htmlEncode}"></script>
                    <script nonce="${SCRIPT_NONCE:htmlEncode}">
                      window.dataLayer = window.dataLayer || [];
                      function gtag(){dataLayer.push(arguments);}
                      gtag('js', new Date());
                      gtag('config', ${MEASUREMENT_ID:jsString}, { 'send_page_view': ${SEND_PAGE_VIEW} });
                    </script>
                    """;


    /**
     * Overrides the page fields in every event and config command, since an event's own values win over the config's.
     * gtag.js only processes dataLayer entries that are arguments objects, hence push().
     */
    private static final String GA4_REDACTED_TRACKING_SCRIPT_TEMPLATE =
            """
                    <!-- Global site tag (gtag.js) - Google Analytics -->
                    <script async src="${GA4_JS:htmlEncode}" nonce="${SCRIPT_NONCE:htmlEncode}"></script>
                    <script nonce="${SCRIPT_NONCE:htmlEncode}">
                      window.dataLayer = window.dataLayer || [];
                      var gtag = (function() {
                        var pageFields = { ${PAGE_FIELDS} };
                        function push(){dataLayer.push(arguments);}
                        return function(command, target, params) {
                          if (command !== 'event' && command !== 'config') {
                            push.apply(null, arguments);
                            return;
                          }
                          var merged = {};
                          [params || {}, pageFields].forEach(function(source) {
                            Object.keys(source).forEach(function(key) { merged[key] = source[key]; });
                          });
                          push(command, target, merged);
                        };
                      })();
                      gtag('js', new Date());
                      gtag('config', ${MEASUREMENT_ID:jsString}, { 'send_page_view': ${SEND_PAGE_VIEW} });
                    </script>
                    """;


    public String getSavedScript()
    {
        return getProperty(AnalyticsProperty.trackingScript);
    }


    @Override
    public String getTrackingScript(ViewContext context)
    {
        if (getTrackingStatus().isEmpty())
            return "";

        ActionURL url = context.getActionURL();
        if (null == url)
            return "";

        String ga4JS = GOOGLE_TAG_MANAGER_URL + "/gtag/js?id=" + getMeasurementId();
        Boolean sendPageView = true;

        if (context.isAppView())
            sendPageView = false;

        StringBuilder sb = new StringBuilder();
        for (TrackingStatus trackingStatus : getTrackingStatus())
        {
            String pageFields = TrackingStatus.ga4FullUrl == trackingStatus ? getRedactedPageFields(context) : null;
            StringExpression se = StringExpressionFactory.create(null == pageFields ? trackingStatus.getRawScript() : GA4_REDACTED_TRACKING_SCRIPT_TEMPLATE);
            sb.append(se.eval(PageFlowUtil.map(
                    "PAGE_URL", getSanitizedUrl(context),
                    "GA4_JS", ga4JS,
                    "MEASUREMENT_ID", getMeasurementId(),
                    "SEND_PAGE_VIEW", sendPageView,
                    "PAGE_FIELDS", pageFields,
                    "SCRIPT_NONCE", HttpView.currentPageConfig().getScriptNonce())));
        }
        return sb.toString();
    }

    public static void populateSettingsWithStartupProps()
    {
        WritablePropertyMap properties = PropertyManager.getWritableProperties(PROP_CATEGORY, true);
        ModuleLoader.getInstance().handleStartupProperties(new StandardStartupPropertyHandler<>(PROP_CATEGORY, AnalyticsProperty.class)
        {
            @Override
            public void handle(Map<AnalyticsProperty, StartupPropertyEntry> startupProperties)
            {
                startupProperties.forEach((ap, cp)->properties.put(ap.toString(), cp.getValue()));
            }
        });
        properties.save();
        get().resetCSP();
    }
}
