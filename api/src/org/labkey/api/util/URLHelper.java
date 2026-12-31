/*
 * Copyright (c) 2004-2026 Fred Hutchinson Cancer Research Center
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

package org.labkey.api.util;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonValue;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.commons.beanutils.ConversionException;
import org.apache.commons.collections4.MultiValuedMap;
import org.apache.commons.collections4.multimap.ArrayListValuedHashMap;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.json.JSONObject;
import org.json.JSONString;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.data.CompareType;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.query.FieldKey;
import org.labkey.api.settings.AppProps;
import org.labkey.api.view.HttpView;
import org.labkey.api.view.ViewContext;
import org.springframework.beans.MutablePropertyValues;
import org.springframework.beans.PropertyValue;
import org.springframework.beans.PropertyValues;

import java.io.Serializable;
import java.lang.reflect.Array;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Hashtable;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;

/**
 * Represents a URL, typically within this instance of LabKey Server.
 */
public class URLHelper implements Cloneable, Serializable, JSONString
{
    private static final Logger LOG = LogManager.getLogger(URLHelper.class);

    protected String _scheme = "http";
    protected String _host = null;
    protected int _port = 80;
    protected Path _contextPath = Path.rootPath;
    protected Path _path = Path.emptyPath;
    protected ArrayList<Pair<String, String>> _parameters = null;    // decoded key/value pairs
    protected String _fragment = null;

    protected boolean _readOnly = false;


    protected URLHelper()
    {
    }


    public URLHelper(boolean useContextPath)
    {
        if (useContextPath)
        {
            setPath(AppProps.getInstance().getParsedContextPath());
            assert isDirectory();
        }
    }


    public URLHelper(URI uri)
    {
        _setURI(uri);
    }


    public URLHelper(String url) throws URISyntaxException
    {
        parse(url);
    }


    protected void parse(String url) throws URISyntaxException
    {
        String p;
        String q;

        String fragment = null;
        int hashIndex = url.indexOf('#');
        if (hashIndex != -1)
        {
            fragment = url.substring(hashIndex + 1);
            url = url.substring(0,hashIndex);
        }

        int i = url.indexOf('?');
        if (i == -1)
        {
            p = url;
            q = "";
        }
        else
        {
            p = url.substring(0,i);
            q = url.substring(i+1);
        }

        if (-1 != p.indexOf(' '))
            p = Strings.CS.replace(p, " ", "%20");
        if (!StringUtils.isEmpty(p))
            _setURI(new URI(p));
        assert _fragment == null : "The call to _setURI unexpectedly resulted in a fragment being set" ;
        _fragment = fragment;
        setRawQuery(q);
    }


    public URLHelper(HttpServletRequest req)
    {
        setHost(req.getServerName());
        setPort(req.getServerPort());
        setScheme(req.getScheme());

        // NOTE: request.getRequestURI() is encoded unlike request.getServletPath()
        setPath(_parsePath(req.getRequestURI(), true));
        _parseQuery(req.getQueryString(), req.getCharacterEncoding());
    }


    public void setReadOnly()
    {
        _readOnly = true;
    }


    public boolean isReadOnly()
    {
        return _readOnly;
    }


    // Scheme + host + port, but no context path
    public static StringBuilder getBaseServer(String scheme, String host, int port)
    {
        StringBuilder serverBuilder = new StringBuilder();
        if (StringUtils.isNotEmpty(scheme) && StringUtils.isNotEmpty(host))
            serverBuilder.append(scheme).append(":");
        if (StringUtils.isNotEmpty(host))
            serverBuilder.append("//").append(host);
        // we need to append a port number for http connections not on port 80, and for https connections not on 443
        if (port == 80 && ("http".equals(scheme) || "ws".equals(scheme)))
            port = -1;
        if (port == 443 && ("https".equals(scheme) || "wss".equals(scheme)))
            port = -1;
        if (port != -1)
            serverBuilder.append(":").append(port);
        return serverBuilder;
    }

    public boolean isLocalUri(ViewContext currentContext)
    {
        return getHost() == null
            || currentContext == null
            || currentContext.getActionURL() == null
            || isSameOrigin(currentContext.getActionURL());
    }

    // Scheme check is here for test SAML redirect, which is to the same host ("localhost") but a different scheme
    public boolean isSameOrigin(@NotNull URLHelper other)
    {
        if (null == getHost() || null == getScheme())
            return false;
        return getHost().equalsIgnoreCase(other.getHost()) && getScheme().equalsIgnoreCase(other.getScheme()) && getEffectivePort() == other.getEffectivePort();
    }

    private int getEffectivePort()
    {
        if (_port != -1)
            return _port;

        return switch (StringUtils.lowerCase(getScheme()))
        {
            case "http", "ws" -> 80;
            case "https", "wss" -> 443;
            case null, default -> -1;
        };
    }

    public String getURIString()
    {
        StringBuilder sb = getBaseServer(getScheme(), getHost(), getPort());
        sb.append(getLocalURIString());
        return sb.toString();
    }


    public String getURIString(boolean allowSubstSyntax)
    {
        StringBuilder sb = getBaseServer(getScheme(), getHost(), getPort());
        sb.append(getLocalURIString(allowSubstSyntax));
        return sb.toString();
    }


    /** Scheme, host, and port only; no context path. Use getURIString() for a full URL. */
    public String getBaseServerURI()
    {
        return getBaseServer(getScheme(), getHost(), getPort()).toString();
    }


    public String getLocalURIString()
    {
        return getLocalURIString(false);
    }

    protected boolean isDirectory()
    {
        return _path.isDirectory();
    }

    public String getLocalURIString(boolean allowSubstSyntax)
    {
        StringBuilder uriString = new StringBuilder(getPath());

        if (uriString.indexOf("/") != 0)
        {
            uriString.insert(0, '/');
        }

        appendParamsAndFragment(uriString, allowSubstSyntax);

        return uriString.toString();
    }

    protected void appendParamsAndFragment(StringBuilder uriString, boolean allowSubstSyntax)
    {
        boolean hasParams = (null != _parameters && !_parameters.isEmpty());
        if (hasParams)
            uriString.append('?').append(getQueryString(allowSubstSyntax));
        if (null != _fragment && !_fragment.isEmpty())
            uriString.append("#").append(_fragment);
    }

    /** Applies HTML encoding to local URI string */
    public String getEncodedLocalURIString()
    {
        return PageFlowUtil.filter(getLocalURIString());
    }


    protected void _setURI(URI uri)
    {
        setHost(uri.getHost());
        setPort(uri.getPort());       // TODO: Don't store -1 if port is not specified -- use scheme to save default ports
        setPath(_parsePath(uri.getRawPath(), true));
        _parseQuery(uri.getRawQuery());
        setScheme(uri.getScheme());
        _fragment = uri.getFragment();
    }


    protected Path _parsePath(String path, boolean decode)
    {
        if (null == path || path.isEmpty() || "/".equals(path))
            return Path.rootPath;
        else
            return decode ? Path.decode(path) : Path.parse(path);
    }


    protected void _parseQuery(String query)
    {
        _parseQuery(query, "UTF-8");
    }

    protected void _parseQuery(String query, String encoding)
    {
        _parameters = new ArrayList<>(PageFlowUtil.fromQueryString(query, encoding));
    }


    public String getPath()
    {
        if (null == _path || _path.isEmpty())
            return "";
        Path p;
        if (_contextPath.isEmpty())
            p = _path;
        else
            p = _contextPath.append(_path);
        return p.encode();
    }


    public String getQueryString()
    {
        return PageFlowUtil.toQueryString(_parameters);
    }

    public String getQueryString(boolean allowSubstSyntax)
    {
        return PageFlowUtil.toQueryString(_parameters, allowSubstSyntax);
    }

    public URLHelper setHost(String host)
    {
        if (_readOnly) throw new java.lang.IllegalStateException();
        _host = host;
        return this;
    }


    /**
     * The path argument is not URL encoded.
     */
    public URLHelper setPath(String path)
    {
        if (StringUtils.isEmpty(path))
            setParsedPath(Path.rootPath);
        else
            setParsedPath(_parsePath(path, false));
        return this;
    }


    public URLHelper setPath(Path path)
    {
        return setParsedPath(path);
    }


    public URLHelper setPort(int port)
    {
        if (_readOnly) throw new java.lang.IllegalStateException();
        _port = port;
        return this;
    }


    public URLHelper setRawQuery(String query)
    {
        _parseQuery(query);
        return this;
    }


    public URLHelper setScheme(String scheme)
    {
        if (_readOnly) throw new java.lang.IllegalStateException();
        _scheme = scheme;
        return this;
    }


    public URLHelper setFragment(String fragment)
    {
        if (_readOnly) throw new java.lang.IllegalStateException();
        _fragment = fragment;
        return this;
    }


    public String getHost()
    {
        return _host;
    }


    /** NOTE URLHelper is dumb wrt contextPath, it does not know what the webapp contextPath is
     * it's up to the caller to use the contextPath and path part consistently
     */
    public URLHelper setContextPath(String contextPath)
    {
        assert contextPath.isEmpty() || contextPath.startsWith("/");
        if (_readOnly) throw new java.lang.IllegalStateException();
        if (StringUtils.isEmpty(contextPath))
            _contextPath = Path.rootPath;
        else
            _contextPath = Path.parse(contextPath);
        return this;
    }

    @JsonIgnore
    public URLHelper setContextPath(Path contextPath)
    {
        if (_readOnly) throw new java.lang.IllegalStateException();
        _contextPath = contextPath;
        return this;
    }


    /** NOTE URLHelper is dumb wrt contextPath, it does not know what the webapp contextPath is */
    public String getContextPath()
    {
        if (_contextPath.isEmpty())
            return "";
        return _contextPath.toString();
    }


    public Path getParsedPath()
    {
        return null == _path ? Path.rootPath : _path;
    }

    public URLHelper setParsedPath(Path path)
    {
        if (_readOnly) throw new java.lang.IllegalStateException();
        _path = path;
        return this;
    }


    public int getPort()
    {
        return _port;
    }


    public String getRawQuery()
    {
        return getQueryString();
    }


    public String getScheme()
    {
        return _scheme;
    }


    public String getFragment()
    {
        return _fragment;
    }

    /*
      * parameter manipulation routines
      */

    // NOTE: this follows ServletRequest.getParameter()
    // DO NOT USE if you expect more than one value to be provided for <i>key</i>
    public String getParameter(String key)
    {
        if (null == _parameters) return null;
        for (Pair<String, String> p : _parameters)
        {
            if ((p.first).equals(key))
                return p.second;
        }
        return null;
    }


    public URLHelper addParameter(Enum<?> key, boolean value)
    {
        return addParameter(key.name(), value);
    }

    public URLHelper addParameter(String key, boolean value)
    {
        return addParameter(key, Boolean.toString(value));
    }


    public URLHelper addParameter(String key, String value)
    {
        if (_readOnly) throw new java.lang.IllegalStateException();
        if (null == _parameters) _parameters = new ArrayList<>();
        _parameters.add(new Pair<>(key, value));
        return this;
    }


    public URLHelper addParameters(Map m)
    {
        return addParameters(null, m);
    }


    public URLHelper addParameters(Pair<String,String>[] parameters)
    {
        return addParameters(Arrays.asList(parameters));
    }

    public URLHelper addParameters(List<Pair<String,String>> parameters)
    {
        for (Pair<String, String> param : parameters)
            addParameter(param.getKey(), param.getValue());

        return this;
    }


    public URLHelper addParameters(String prefix, Map m)
    {
        if (_readOnly) throw new java.lang.IllegalStateException();
        if (null == _parameters) _parameters = new ArrayList<>();
        for (Object o : m.entrySet())
        {
            Map.Entry e = (Map.Entry) o;
            if (null == e.getKey() || null == e.getValue()) continue;
            String key = (null == prefix) ? String.valueOf(e.getKey()) :
                    prefix + e.getKey();
            // HttpServletRequest.getParameterMap() returns String->String[], so handle those specially here
            if (e.getValue() instanceof String[])
            {
                for (String value : (String[])e.getValue())
                {
                    addParameter(key, value);
                }
            }
            else
            {
                _parameters.add(new Pair<>(key, String.valueOf(e.getValue())));
            }
        }
        return this;
    }


    private final String[] _emptyStringArray = new String[0];

    public String[] getKeysByPrefix(String prefix)
    {
        if (null == _parameters)
            return _emptyStringArray;
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        for (Pair<String, String> parameter : _parameters)
        {
            String k = parameter.first;
            if (k.startsWith(prefix))
                keys.add(k);
        }
        return keys.toArray(new String[0]);
    }


    public List<Pair<String,String>> getParameters()
    {
        if (null == _parameters)
            return Collections.emptyList();
        return Collections.unmodifiableList(new ArrayList<>(_parameters));
    }


    public List<String> getParameterValues(String key)
    {
        if (null == _parameters)
            return Collections.emptyList();
        List<String> keys = new ArrayList<>();
        for (Pair<String, String> p : _parameters)
        {
            String k = p.first;
            if (key.equals(k))
                keys.add(p.second);
        }
        return Collections.unmodifiableList(keys);
    }


    /**
     * delete parameter with given key, exact match
     */
    public URLHelper deleteParameter(String key)
    {
        if (_readOnly) throw new java.lang.IllegalStateException();
        if (null != _parameters)
        {
            for (int i = _parameters.size() - 1; i >= 0; i--)
            {
                String k = _parameters.get(i).first;
                if (k.equals(key))
                    _parameters.remove(i);
            }
        }
        return this;
    }

    /**
     * delete all parameters
     */
    public URLHelper deleteParameters()
    {
        if (_readOnly) throw new java.lang.IllegalStateException();
        if (null != _parameters) _parameters.clear();
        return this;
    }


    /**
     * delete parameter with given key, exact match or ~suffix match
     */
    public URLHelper deleteFilterParameters(String key)
    {
        if (_readOnly) throw new java.lang.IllegalStateException();
        if (null != _parameters)
        {
            for (int i = _parameters.size() - 1; i >= 0; i--)
            {
                String k = _parameters.get(i).first;
                if (k.startsWith(key) && (k.equals(key) || k.charAt(key.length()) == '~'))
                    _parameters.remove(i);
            }
        }
        return this;
    }


    /** same as deleteFilterParameters, but for "." instead of "~" */
    public URLHelper deleteScopeParameters(String key)
    {
        if (_readOnly) throw new java.lang.IllegalStateException();
        if (null != _parameters)
        {
            for (int i = _parameters.size() - 1; i >= 0; i--)
            {
                String k = _parameters.get(i).first;
                if (k.startsWith(key) && (k.equals(key) || k.charAt(key.length()) == '.'))
                    _parameters.remove(i);
            }
        }
        return this;
    }


    /**
     * get all parameters that start with key + "."
     * NOTE does not handle duplicate keys
     */
    public Map<String,String> getScopeParameters(String scope)
    {
        TreeMap<String,String> m = new TreeMap<>();
        for (Pair<String,String> p : _parameters)
        {
            String key = p.getKey();
            if (key.length() > scope.length() && key.startsWith(scope) && key.charAt(scope.length()) == '.')
                m.put(key.substring(scope.length()+1), p.getValue());
        }
        return m;
    }


    public URLHelper replaceParameter(String key, String value)
    {
        if (_readOnly) throw new java.lang.IllegalStateException("This ActionURL is immutable");
        // could try preserve parameter order...
        deleteParameter(key);
        return addParameter(key, value);
    }

    public URLHelper replaceParameter(String key, long value)
    {
        return replaceParameter(key, Long.toString(value));
    }

    // CONSIDER: convert URLHelper implementation to use PropertyValues internally
    public PropertyValues getPropertyValues()
    {
        if (null == _parameters || _parameters.isEmpty())
            return new MutablePropertyValues();
        // convert multiple values to String[] if necessary
        MultiValuedMap<String, String> map = new ArrayListValuedHashMap<>();
        for (Pair<String, String> p : _parameters)
            map.put(p.getKey(), p.getValue());
        MutablePropertyValues mpvs = new MutablePropertyValues();
        for (Map.Entry<String, Collection<String>> m : map.asMap().entrySet())
        {
            if (m.getValue().size() == 1)
                mpvs.addPropertyValue(m.getKey(), ((List<String>)m.getValue()).getFirst());
            else
                mpvs.addPropertyValue(m.getKey(), m.getValue().toArray(new String[0]));
        }
        return mpvs;
    }


    public void setPropertyValues(PropertyValues pvs)
    {
        deleteParameters();
        addPropertyValues(pvs);
    }


    public void addPropertyValues(PropertyValues pvs)
    {
        if (null == pvs)
            return;
        for (PropertyValue pv : pvs.getPropertyValues())
        {
            Object v = pv.getValue();
            if (null == v)
                continue;
            if (v.getClass().isArray())
            {
                Object[] a = (Object[])v;
                for (Object o : a)
                {
                    if (o != null)
                        addParameter(pv.getName(), String.valueOf(o));

                }
            }
            else
            {
                addParameter(pv.getName(), String.valueOf(v));
            }
        }
    }


    public URLHelper setFile(String name)
    {
        if (_readOnly) throw new java.lang.IllegalStateException();
        Path p = null==_path ? Path.rootPath : _path;
        if (!p.isDirectory())
            p = p.getParent();
        if (null != name)
            _path = p.append(name, false);
        return this;
    }


    public String getFile()
    {
        if (!_path.isDirectory())
            return null;
        return _path.getName();
    }


    @JsonValue
    public String toString()
    {
        return getLocalURIString(true);
    }

    @Override
    public String toJSONString()
    {
        return JSONObject.quote(toString());
    }

    @Override
    public URLHelper clone()
    {
        try
        {
            URLHelper n = (URLHelper) super.clone();
            n._path = _path;
            n._readOnly = false;
            n._parameters = _parameters == null ? null : new ArrayList<>(_parameters.size());
            if (null != _parameters)
                n._parameters.addAll(_parameters.stream().map(Pair::copy).toList());
            return n;
        }
        catch (Exception x)
        {
            LOG.error("unexpected error", x);
            throw new RuntimeException(x);
        }
    }



    // CONSIDER: translate internal representation to use PropertyValues
    public void addParameters(PropertyValues pvs)
    {
        addParameters(null, pvs);
    }

    public void addParameters(String prefix, PropertyValues pvs)
    {
        for (PropertyValue pv : pvs.getPropertyValues())
        {
            String name = null == prefix ? pv.getName() : prefix + "." + pv.getName();
            Object v = pv.getValue();
            if (null == v) continue;
            if (!(v instanceof Array))
                addParameter(name,String.valueOf(v));
            else
            {
                for (Object o : (Object[])v)
                {
                    addParameter(name,String.valueOf(o));
                }
            }
        }
    }


    // like HttpRequest.getParameterMap
    public Map<String, String[]> getParameterMap()
    {
        PropertyValues pvs = getPropertyValues();
        HashMap<String,String[]> map = new HashMap<>();
        for (PropertyValue pv : pvs.getPropertyValues())
        {
            String name = pv.getName();
            Object o = pv.getValue();
            if (o instanceof String || o == null)
                map.put(name, new String[]{(String)o});
            else
                map.put(name, (String[])o);
        }
        return map;
    }


    // like HttpRequest.getParameterMap
    public Enumeration<String> getParameterNames()
    {
        Hashtable<String,String> h = new Hashtable<>();
        if (null != _parameters)
            for (Pair<String,String> p : _parameters)
                h.put(p.getKey(), p.getKey());
        return h.keys();
    }


    /**
     * works for URLs with out multi-valued parameters
     * no guarantees about what happens with multi-valued parameters, impl may change
     */
    public static boolean queryEqual(URLHelper a, URLHelper b)
    {
        // null check
        if (a._parameters == b._parameters) return true;
        if (a._parameters == null || b._parameters == null) return false;
        if (a._parameters.size() != b._parameters.size()) return false;
        HashMap<String,String> bmap = new HashMap<>(b._parameters.size());
        for (Pair<String,String> p : b._parameters)
            bmap.put(p.first, p.second);
        for (Pair<String,String> p : a._parameters)
        {
            if (!StringUtils.isEmpty(p.second) && !p.second.equals(bmap.get(p.first)))
                return false;
        }
        return true;
    }
    


    public static class Converter implements org.apache.commons.beanutils.Converter
    {
        @Override
        public Object convert(Class type, Object value)
        {
            if (value == null)
                return null;
            if (value instanceof URLHelper)
                return value;
            try
            {
                return new URLHelper(String.valueOf(value));
            }
            catch (URISyntaxException e)
            {
                throw new ConversionException(e);
            }
        }
    }

    public void addFilter(String dataRegionName, FieldKey field, CompareType ct, Object value)
    {
        SimpleFilter filter = new SimpleFilter(field, value, ct);
        filter.applyToURL(this, dataRegionName);
    }

    public boolean isHttpURL()
    {
        if (null == getScheme() && null == getHost())
            return true;
        if (null == getScheme() || null == getHost())
            return false;
        String scheme = getScheme().toLowerCase();
        return "https".equals(scheme) || "http".equals(scheme);
    }

    public static boolean isHttpURL(String url)
    {
        if (StringUtils.isEmpty(url))
            return false;
        try
        {
            return new URLHelper(url).isHttpURL();
        }
        catch (URISyntaxException x)
        {
            return false;
        }
    }

    public static String staticResourceUrl(String resourcePath)
    {
        boolean useStaticServer = false;
        if (useStaticServer)
        {
            // TODO this is for prototype only
            return "http://static:" + AppProps.getInstance().getServerPort() + resourcePath;
        }
        else
        {
            return AppProps.getInstance().getContextPath() + resourcePath;
        }
    }

    // Parameterized to allow unit testing. Caller has trimmed host and checked for null.
    private static boolean isAllowedExternalHost(@NotNull String host, boolean devMode, Supplier<List<String>> allowedHostsSupplier)
    {
        // Allow 'localhost' for servers in dev mode
        if (devMode && "localhost".equalsIgnoreCase(host))
            return true;

        // Count the dots in case there's a wildcard
        int dotCount = StringUtils.countMatches(host, '.');

        return allowedHostsSupplier.get().stream()
            .anyMatch(allowedHost -> isMatch(host, dotCount, allowedHost));
    }

    private static boolean isMatch(@NotNull String host, int dotCount, @NotNull String allowedHost)
    {
        final boolean ret;

        if (allowedHost.startsWith("*."))
        {
            // This wildcard pattern matches the host if 1) they have the same number of dots and 2) the host ends with
            // the portion of the pattern after the wildcard and dot.
            int expectedDotCount = StringUtils.countMatches(allowedHost, '.');
            ret = (dotCount == expectedDotCount && Strings.CI.endsWith(host, allowedHost.substring(2)));
        }
        else
        {
            // Non-wildcard pattern must match the entire host
            ret = Strings.CI.equals(host, allowedHost);
        }

        return ret;
    }

    // Issue 35896 - Disallow external redirects to URLs not on the allowlist
    public boolean isAllowableHost()
    {
        String host = StringUtils.trimToNull(getHost());

        // We have a returnUrl that includes a server host name
        if (host != null)
        {
            // Check if it matches the current server's preferred host name, per the base server URL setting
            String thisHost = null;
            try
            {
                thisHost = new URI(AppProps.getInstance().getBaseServerUrl()).getHost();
            }
            catch (URISyntaxException _)
            {
            }

            if (!host.equalsIgnoreCase(thisHost))
            {
                // Server host name doesn't match base server URL; log and possibly reject based on config.
                if (!isAllowedExternalHost(host, AppProps.getInstance().isDevMode(), ()->AppProps.getInstance().getExternalRedirectHosts()))
                {
                    String logMessageDetails = "returnUrl value: " + getURIString(true);
                    HttpServletRequest request = HttpView.currentRequest();
                    if (request != null)
                    {
                        logMessageDetails += " from URL: " + request.getRequestURL();
                        if (request.getHeader("Referer") != null)
                        {
                            logMessageDetails += " with referrer: " + request.getHeader("Referer");
                        }
                    }

                    LOG.warn("Rejected external host redirect {}\nIf this is a legitimate host that the server should redirect users to, please configure an external redirect host via: Admin gear --> Site --> Admin Console --> Settings --> Allowed External Redirect Hosts", logMessageDetails);
                    return false;
                }
                else
                {
                    LOG.debug("Detected configured external host returnUrl: {}", this);
                }
            }
        }

        return true;
    }

    public static class TestCase extends Assert
    {
        @Test
        public void testSameOrigin() throws URISyntaxException
        {
            URLHelper server = new URLHelper("http://localhost:8111/project/begin.view");
            assertTrue(new URLHelper("http://LOCALHOST:8111/other").isSameOrigin(server));
            assertFalse(new URLHelper("http://localhost:51999/callback").isSameOrigin(server));
            assertFalse(new URLHelper("https://localhost:8111/callback").isSameOrigin(server));
            assertFalse(new URLHelper("http://127.0.0.1:8111/callback").isSameOrigin(server));

            URLHelper defaultPort = new URLHelper("https://www.labkey.org/home");
            assertTrue(new URLHelper("https://www.labkey.org:443/other").isSameOrigin(defaultPort));
            assertFalse(new URLHelper("https://www.labkey.org:8443/other").isSameOrigin(defaultPort));
            assertTrue(new URLHelper("http://www.labkey.org:80/other").isSameOrigin(new URLHelper("http://www.labkey.org/home")));

            assertFalse("No host or scheme", new URLHelper("/other").isSameOrigin(new URLHelper("/home")));
        }

        @Test
        public void testHtmlSafety() throws URISyntaxException
        {
            // urls are included in many jsp w/o additional html encoding
            // so you might ask... is it safe?
            URLHelper h;
            try
            {
                new URLHelper("http://server/<script>hi</script>");
                fail("Should fail with illegal character");
            }
            catch (URISyntaxException x)
            {
            }
            try
            {
                new URLHelper("http://server/\"file");
                fail("Should fail with illegal character");
            }
            catch (URISyntaxException x)
            {
            }
            h = new URLHelper("http://server/'%22%3Cscript%3Ehi%3C/script%3E");
            assertFalse(StringUtils.containsAny(h.toString(), "'\"<>"));
            assertFalse(StringUtils.containsAny(h.getLocalURIString(), "'\"<>"));
            h = new URLHelper("http://server/index.html?'%22<script>hi</script>=x");
            assertFalse(StringUtils.containsAny(h.toString(), "'\"<>"));
            assertFalse(StringUtils.containsAny(h.getLocalURIString(), "'\"<>"));
            h = new URLHelper("http://server/index.html?x='%22<script>hi</script>");
            assertFalse(StringUtils.containsAny(h.toString(), "'\"<>"));
            assertFalse(StringUtils.containsAny(h.getLocalURIString(), "'\"<>"));
        }

        @Test
        public void testQuotes() throws URISyntaxException
        {
            // Test that single and double quotes are encoded in URLs.  Helps ensure that they are safe in various contexts even if not re-encoded.
            String s;
            s = new URLHelper("http://server/single'quote/?q'uery=p'aram").toString();
            assertFalse(s.contains("'"));
            try
            {
                new URLHelper("http://server/double\"quote/?q\"uery=p\"aram").toString();
                fail("Expected throw URISyntaxException");
            }
            catch (URISyntaxException x)
            {
                /* expected */
            }
            s = new URLHelper("http://server/doublequote/?q\"uery=p\"aram").toString();
            assertFalse(s.contains("\""));
            try
            {
                new URLHelper("http://server/back\\slash/?q\\uery=p\\aram").toString();
                fail("Expected throw URISyntaxException");
            }
            catch (URISyntaxException x)
            {
                /* expected */
            }
            s = new URLHelper("http://server/backslash/?q\\uery=p\\aram").toString();
            assertFalse(s.contains("\\"));
        }

        @Test
        public void testParseWithHash() throws URISyntaxException
        {
            URLHelper h = new URLHelper("http://server/ehr-animalHistory.view?#subjects:AB12&inputType:singleSubject&showReport" +
                    ":1&activeReport:virusTesting");

            String url = "/ehr-animalHistory.view#subjects:AB12&inputType:singleSubject&showReport:1&activeReport:virusTesting";

            assertEquals(url, h.toString());
        }

        void expect(String expected, String href) throws URISyntaxException
        {
            assertEquals(expected, new URLHelper(href).getURIString());
        }

        @Test
        public void testPartials() throws Exception
        {
            // URLHelper.getURIString() should handle hrefs that don't include scheme or scheme and host
            // e.g. don't return "null://null/index.html"

            expect("https://labkey.test/", "https://labkey.test/");
            expect("https://labkey.test/","https://labkey.test:443/");
            expect("//labkey.test/","//labkey.test/");
            expect("//labkey.test:443/","//labkey.test:443/");
            expect("//labkey.test/index.html","//labkey.test/index.html");
            expect("/","/");
            expect("/home/project-begin.view","/home/project-begin.view");
        }

        @Test
        public void testAllowedHosts()
        {
            // localhost
            assertTrue(isAllowedExternalHost("localhost", true, List::of));
            assertFalse(isAllowedExternalHost("localhost", false, List::of));
            assertTrue(isAllowedExternalHost("localhost", true, ()->List.of("localhost")));
            assertTrue(isAllowedExternalHost("localhost", true, ()->List.of("localhost")));

            // simple hosts
            List<String> allowedHosts = List.of(
                "www.labkey.org",
                "www.labkey.com",
                "google.com"
            );

            // good
            assertTrue(isAllowedExternalHost("localhost", true, ()->allowedHosts));
            assertTrue(isAllowedExternalHost("www.labkey.org", true, ()->allowedHosts));
            assertTrue(isAllowedExternalHost("www.labkey.com", true, ()->allowedHosts));
            assertTrue(isAllowedExternalHost("google.com", true, ()->allowedHosts));

            // bad
            assertFalse(isAllowedExternalHost("labkey.org", true, ()->allowedHosts));
            assertFalse(isAllowedExternalHost("labkey.com", true, ()->allowedHosts));
            assertFalse(isAllowedExternalHost("sub.labkey.com", true, ()->allowedHosts));
            assertFalse(isAllowedExternalHost("sub.www.labkey.com", true, ()->allowedHosts));
            assertFalse(isAllowedExternalHost("www.google.com", true, ()->allowedHosts));

            // add one more
            List<String> allowedHosts2 = new ArrayList<>(allowedHosts);
            allowedHosts2.add("www.google.com");
            assertTrue(isAllowedExternalHost("www.google.com", true, ()->allowedHosts2));

            // test wildcards
            List<String> wildcardHosts = List.of(
                "*.labkey.com",
                "labkey.com",
                "*.lkpoc.labkey.com",
                "*.trial.labkey.host",
                "*.google.com"
            );

            // good
            assertTrue(isAllowedExternalHost("www.labkey.com", true, ()->wildcardHosts));
            assertTrue(isAllowedExternalHost("lkpoc.labkey.com", true, ()->wildcardHosts));
            assertTrue(isAllowedExternalHost("sub1.labkey.com", true, ()->wildcardHosts));
            assertTrue(isAllowedExternalHost("sub2.labkey.com", true, ()->wildcardHosts));
            assertTrue(isAllowedExternalHost("labkey.com", true, ()->wildcardHosts));
            assertTrue(isAllowedExternalHost("sub1.lkpoc.labkey.com", true, ()->wildcardHosts));
            assertTrue(isAllowedExternalHost("sub2.lkpoc.labkey.com", true, ()->wildcardHosts));
            assertTrue(isAllowedExternalHost("sub1.trial.labkey.host", true, ()->wildcardHosts));
            assertTrue(isAllowedExternalHost("sub2.trial.labkey.host", true, ()->wildcardHosts));

            // bad
            assertFalse(isAllowedExternalHost("trial.labkey.host", true, ()->wildcardHosts));
            assertFalse(isAllowedExternalHost("sub1.sub2.lkpoc.labkey.com", true, ()->wildcardHosts));
            assertFalse(isAllowedExternalHost("google.com", true, ()->wildcardHosts));
            assertFalse(isAllowedExternalHost("sub1.sub2.labkey.com", true, ()->wildcardHosts));
        }
    }
}
