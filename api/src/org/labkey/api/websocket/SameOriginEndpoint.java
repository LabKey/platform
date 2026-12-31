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
package org.labkey.api.websocket;

import jakarta.websocket.CloseReason;
import jakarta.websocket.Endpoint;
import jakarta.websocket.EndpointConfig;
import jakarta.websocket.HandshakeResponse;
import jakarta.websocket.Session;
import jakarta.websocket.server.HandshakeRequest;
import jakarta.websocket.server.ServerEndpointConfig;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.settings.AppProps;
import org.labkey.api.util.URLHelper;
import org.labkey.api.util.logging.LogHelper;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Base class for server WebSocket endpoints. Browsers don't apply the same-origin policy to WebSocket handshakes, so
 * a page on any site can open one with the user's cookies; onOpen() closes connections from other origins before the
 * subclass sees them. GH Issue 1846
 */
public abstract class SameOriginEndpoint extends Endpoint
{
    private static final Logger LOG = LogHelper.getLogger(SameOriginEndpoint.class, "WebSocket origin checks");

    private static final String CAPTURED = SameOriginEndpoint.class.getName() + ".captured";
    private static final String ORIGIN = SameOriginEndpoint.class.getName() + ".origin";
    private static final String HOST = SameOriginEndpoint.class.getName() + ".host";
    private static final String SCHEME = SameOriginEndpoint.class.getName() + ".scheme";
    private static final Pattern HOST_AND_PORT = Pattern.compile("([A-Za-z0-9._-]+)(?::(\\d{1,5}))?");

    /** WebSocket.js matches this text to stop reconnecting */
    private static final String REJECTED_REASON = "Origin not allowed";

    /** Records the handshake's origin for onOpen(); subclasses that override modifyHandshake() must call super. */
    public static class Configurator extends ServerEndpointConfig.Configurator
    {
        @Override
        public void modifyHandshake(ServerEndpointConfig config, HandshakeRequest request, HandshakeResponse response)
        {
            Map<String, Object> props = config.getUserProperties();
            props.put(CAPTURED, Boolean.TRUE);
            putIfNotNull(props, ORIGIN, firstHeader(request, "Origin"));
            putIfNotNull(props, HOST, firstHeader(request, "Host"));
            putIfNotNull(props, SCHEME, null == request.getRequestURI() ? null : request.getRequestURI().getScheme());
        }

        private static @Nullable String firstHeader(HandshakeRequest request, String name)
        {
            List<String> values = request.getHeaders().get(name);
            return null == values || values.isEmpty() ? null : values.getFirst();
        }

        // getUserProperties() is a ConcurrentHashMap, which rejects null values
        private static void putIfNotNull(Map<String, Object> props, String key, @Nullable String value)
        {
            if (null != value)
                props.put(key, value);
        }
    }

    @Override
    public final void onOpen(Session session, EndpointConfig config)
    {
        Map<String, Object> props = config.getUserProperties();
        if (!Boolean.TRUE.equals(props.get(CAPTURED)))
        {
            LOG.error("{} must use a configurator that extends SameOriginEndpoint.Configurator", getClass().getName());
            reject(session);
            return;
        }

        String origin = (String) props.get(ORIGIN);
        if (!isAllowedOrigin(origin, (String) props.get(SCHEME), (String) props.get(HOST), AppProps.getInstance().getBaseServerUrl()))
        {
            LOG.info("Rejected WebSocket {} from origin {}", session.getRequestURI(), origin);
            reject(session);
            return;
        }

        doOpen(session, config);
    }

    /** Called from onOpen() once the connection's origin is accepted */
    protected abstract void doOpen(Session session, EndpointConfig config);

    private static void reject(Session session)
    {
        try
        {
            session.close(new CloseReason(CloseReason.CloseCodes.VIOLATED_POLICY, REJECTED_REASON));
        }
        catch (IOException e)
        {
            LOG.debug("Error closing rejected WebSocket", e);
        }
    }

    /**
     * Accepts the server's own origin: the base server URL, or the host this handshake was sent to (e.g. a dev machine
     * reached as 127.0.0.1 or a local DNS name). A missing Origin means a non-browser client, which can't be hijacked.
     */
    static boolean isAllowedOrigin(@Nullable String origin, @Nullable String requestScheme, @Nullable String host, @Nullable String baseServerUrl)
    {
        if (null == origin)
            return true;

        if (isSameOrigin(origin, baseServerUrl))
            return true;

        // An https page's handshake arrives as ws when TLS ends at a proxy, but an http page's never arrives as wss
        return null != host && (isSameOrigin(origin, "https://" + host) ||
            ("ws".equalsIgnoreCase(requestScheme) && isSameOrigin(origin, "http://" + host)));
    }

    private static boolean isSameOrigin(@NotNull String origin, @Nullable String url)
    {
        URLHelper originUrl = parseOrigin(origin);
        URLHelper otherUrl = null == url ? null : parseOrigin(url);
        return null != originUrl && null != otherUrl && originUrl.isSameOrigin(otherUrl);
    }

    // Keeps only the scheme, host, and port
    private static @Nullable URLHelper parseOrigin(@NotNull String url)
    {
        try
        {
            URI uri = new URI(url.strip());
            String host = uri.getHost();
            int port = uri.getPort();
            if (null == host && null != uri.getRawAuthority())
            {
                // URI.getHost() is null for a host name with an underscore
                Matcher matcher = HOST_AND_PORT.matcher(uri.getRawAuthority());
                if (!matcher.matches())
                    return null;
                host = matcher.group(1);
                port = null == matcher.group(2) ? -1 : Integer.parseInt(matcher.group(2));
            }

            URLHelper result = new URLHelper(false);
            result.setScheme(uri.getScheme());
            result.setHost(host);
            result.setPort(port);
            return result;
        }
        catch (URISyntaxException e)
        {
            return null;
        }
    }

    public static class TestCase extends Assert
    {
        private static final String BASE = "https://labkey.example.com";

        private static boolean allowed(@Nullable String origin, @NotNull String scheme, @NotNull String host)
        {
            return isAllowedOrigin(origin, scheme, host, BASE);
        }

        @Test
        public void testBaseServerUrl()
        {
            assertTrue(allowed("https://labkey.example.com", "wss", "labkey.example.com"));
            assertTrue(allowed("https://LabKey.Example.com:443", "wss", "labkey.example.com"));
            // A reverse proxy that rewrites Host still matches the base server URL
            assertTrue(allowed("https://labkey.example.com", "ws", "tomcat-internal:8080"));
            assertTrue(isAllowedOrigin("https://labkey.example.com", "ws", "tomcat-internal:8080", BASE + "/labkey/"));
        }

        @Test
        public void testSameHost()
        {
            assertTrue(isAllowedOrigin("http://127.0.0.1:8080", "ws", "127.0.0.1:8080", "http://localhost:8080"));
            assertTrue(isAllowedOrigin("http://dev-box.local:8080", "ws", "dev-box.local:8080", "http://localhost:8080"));
            assertTrue(isAllowedOrigin("http://[::1]:8080", "ws", "[::1]:8080", "http://localhost:8080"));
            assertTrue("underscore in host", isAllowedOrigin("http://my_server:8080", "ws", "my_server:8080", "http://localhost:8080"));
            assertFalse("scheme must match", isAllowedOrigin("http://dev-box.local", "wss", "dev-box.local", "http://localhost:8080"));
            assertFalse("port must match", isAllowedOrigin("http://dev-box.local:9090", "ws", "dev-box.local:8080", "http://localhost:8080"));
        }

        @Test
        public void testTlsEndsAtProxy()
        {
            assertTrue(allowed("https://alias.example.com", "ws", "alias.example.com"));
            assertTrue(allowed("https://alias.example.com:8443", "ws", "alias.example.com:8443"));
            assertTrue("base server URL still http", isAllowedOrigin("https://labkey.example.com", "ws", "labkey.example.com", "http://labkey.example.com"));
            assertFalse("http page on an https server", allowed("http://alias.example.com", "wss", "alias.example.com"));
            assertFalse(allowed("https://evil.example.net", "ws", "alias.example.com"));
        }

        @Test
        public void testRejected()
        {
            assertFalse(allowed("https://evil.example.net", "wss", "labkey.example.com"));
            assertFalse(allowed("https://labkey.example.com.evil.net", "wss", "labkey.example.com"));
            assertFalse(allowed("https://evil.labkey.example.com", "wss", "labkey.example.com"));
            assertFalse(allowed("http://labkey.example.com", "wss", "labkey.example.com"));
            assertFalse(allowed("null", "wss", "labkey.example.com"));
            assertFalse(allowed("", "wss", "labkey.example.com"));
            assertFalse(allowed("file://", "wss", "labkey.example.com"));
            assertFalse(allowed("https://evil_host.example.net", "wss", "labkey.example.com"));
            assertFalse(allowed("https://my_server@evil.example.net", "wss", "my_server"));
            assertFalse(allowed("https://evil_host@my_server", "wss", "my_server"));
        }

        @Test
        public void testMissingOrigin()
        {
            assertTrue(allowed(null, "wss", "labkey.example.com"));
        }
    }
}
