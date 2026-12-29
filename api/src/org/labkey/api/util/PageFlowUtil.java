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

import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.apache.commons.beanutils.ConversionException;
import org.apache.commons.io.ByteOrderMark;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.ArrayUtils;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.logging.log4j.Logger;
import org.apache.tika.detect.DefaultDetector;
import org.apache.tika.detect.Detector;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.mime.MimeType;
import org.apache.tika.mime.MimeTypeException;
import org.apache.tika.mime.MimeTypes;
import org.apache.tika.parser.ParseContext;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.action.UrlProvider;
import org.labkey.api.action.UrlProviderOverrideHandler;
import org.labkey.api.action.UrlProviderService;
import org.labkey.api.admin.CoreUrls;
import org.labkey.api.admin.notification.NotificationService;
import org.labkey.api.collections.CaseInsensitiveHashMap;
import org.labkey.api.data.BaseColumnInfo;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.DataRegion;
import org.labkey.api.data.Project;
import org.labkey.api.data.RequestCancellation;
import org.labkey.api.module.Module;
import org.labkey.api.module.ModuleLoader;
import org.labkey.api.products.ProductMenuProvider;
import org.labkey.api.products.ProductRegistry;
import org.labkey.api.query.QueryParam;
import org.labkey.api.reader.Readers;
import org.labkey.api.security.AuthFilter;
import org.labkey.api.security.AuthenticationManager;
import org.labkey.api.security.SecurityLogger;
import org.labkey.api.security.User;
import org.labkey.api.security.permissions.AdminPermission;
import org.labkey.api.settings.AppProps;
import org.labkey.api.settings.CustomLabelService;
import org.labkey.api.settings.LookAndFeelProperties;
import org.labkey.api.settings.OptionalFeatureService;
import org.labkey.api.settings.ResourceURL;
import org.labkey.api.settings.TemplateResourceHandler;
import org.labkey.api.settings.Theme;
import org.labkey.api.stats.AnalyticsProvider;
import org.labkey.api.stats.AnalyticsProviderRegistry;
import org.labkey.api.util.DOM.Renderable;
import org.labkey.api.util.logging.LogHelper;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.HttpView;
import org.labkey.api.view.NotFoundException;
import org.labkey.api.view.ViewContext;
import org.labkey.api.view.template.ClientDependency;
import org.labkey.api.view.template.PageConfig;
import org.labkey.api.writer.ContainerUser;
import org.labkey.filters.ContentSecurityPolicyFilter;
import org.labkey.vfs.FileLike;
import org.springframework.beans.PropertyValue;
import org.springframework.beans.PropertyValues;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXNotRecognizedException;
import org.xml.sax.SAXNotSupportedException;
import org.xml.sax.SAXParseException;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.XMLReaderFactory;

import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.TransformerFactoryConfigurationError;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.io.StringReader;
import java.io.StringWriter;
import java.io.UnsupportedEncodingException;
import java.lang.reflect.Proxy;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.ParsePosition;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.Formatter;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.apache.commons.lang3.StringUtils.isNotBlank;
import static org.labkey.api.data.DataRegion.LAST_FILTER_PARAM;
import static org.labkey.api.util.DOM.A;
import static org.labkey.api.util.DOM.Attribute.height;
import static org.labkey.api.util.DOM.Attribute.style;
import static org.labkey.api.util.DOM.Attribute.tabindex;
import static org.labkey.api.util.DOM.Attribute.title;
import static org.labkey.api.util.DOM.Attribute.valign;
import static org.labkey.api.util.DOM.Attribute.width;
import static org.labkey.api.util.DOM.IMG;
import static org.labkey.api.util.DOM.SPAN;
import static org.labkey.api.util.DOM.TD;
import static org.labkey.api.util.DOM.TR;
import static org.labkey.api.util.DOM.at;
import static org.labkey.api.util.DOM.cl;
import static org.labkey.api.util.DOM.id;
import static org.labkey.api.util.HtmlString.NBSP;


public class PageFlowUtil
{
    private enum TransformFormat
    {
        html,
        xml
    }

    private static final Logger _log = LogHelper.getLogger(PageFlowUtil.class, "HTML validation and file operation errors");
    private static final String _newline = System.lineSeparator();

    private static final Pattern urlPatternStart = Pattern.compile("((http|https|ftp|mailto)://\\S+)");

    /**
     * Default parser class.
     */
    private static final String DEFAULT_PARSER_NAME = "org.apache.xerces.parsers.SAXParser";

    private static final char NONPRINTING_ALTCHAR = '~';

    public static final String SESSION_PAGE_ADMIN_MODE = "session-page-admin-mode";

    /**
     * Whether the user has entered the "Page Admin Mode". Used for showing/hiding controls like adding/moving/removing webparts and tabs.
     * @return boolean
     */
    public static boolean isPageAdminMode(ViewContext context)
    {
        if (context == null || context.getContainer() == null || !context.hasPermission("PageAdminMode", AdminPermission.class))
            return false;

        HttpSession session = context.getSession();
        return session != null && session.getAttribute(SESSION_PAGE_ADMIN_MODE) != null;
    }

    static public String filterXML(String s)
    {
        return filter(s,false,false);
    }


    /** HTML encode a string */
    static public String filter(CharSequence s, boolean encodeSpace, boolean encodeLinks)
    {
        return filter(s, encodeSpace, encodeLinks, "<br>\n");
    }

    static public String filter(CharSequence s, boolean encodeSpace, boolean encodeLinks, String NL)
    {
        if (null == s || s.isEmpty())
            return "";

        int len = s.length();
        StringBuilder sb = new StringBuilder(2 * len);
        boolean newline = false;

        CachingSupplier<Matcher> urlMatcher = new CachingSupplier<>(() -> urlPatternStart.matcher(s));

        for (int i = 0; i < len; ++i)
        {
            char c = s.charAt(i);

            if (!Character.isWhitespace(c))
                newline = false;
            else if ('\r' == c || '\n' == c)
                newline = true;

            switch (c)
            {
                case '&':
                    sb.append("&amp;");
                    break;
                case '"':
                    sb.append("&quot;");
                    break;
                case '\'':
                    sb.append("&#039;");    // works for xml and html
                    break;
                case '<':
                    sb.append("&lt;");
                    break;
                case '>':
                    sb.append("&gt;");
                    break;
                case '\\':
                    sb.append("&#92;");
                    break;
                case '\n':
                    if (encodeSpace)
                        sb.append(NL);
                    else
                        sb.append(c);
                    break;
                case '\r':
                    break;
                case '\t':
                    if (!encodeSpace)
                        sb.append(c);
                    else if (newline)
                        sb.append("&nbsp;&nbsp;&nbsp;&nbsp;");
                    else
                        sb.append("&nbsp; &nbsp; ");
                    break;
                case ' ':
                    if (encodeSpace && newline)
                        sb.append("&nbsp;");
                    else
                        sb.append(' ');
                    break;
                case 'f':
                case 'h':
                case 'm':
                    if (encodeLinks)
                    {
                        if (StringUtilsLabKey.startsWithURL(s.subSequence(i, Math.min(s.length(),i+10))))
                        {
                            urlMatcher.get().region(i, s.length());
                            if (urlMatcher.get().lookingAt())
                            {
                                String href = urlMatcher.get().group(1);
                                if (href.endsWith("."))
                                    href = href.substring(0, href.length() - 1);
                                // for html/xml careful of " and "> and "/>
                                int lastQuote = Math.max(href.lastIndexOf("\""), href.lastIndexOf("'"));
                                if (lastQuote >= href.length()-3)
                                    href = href.substring(0, lastQuote);
                                String filterHref = filter(href, false, false);
                                sb.append("<a href=\"").append(filterHref).append("\">").append(filterHref).append("</a>");
                                i += href.length() - 1;
                                break;
                            }
                        }
                    }
                    sb.append(c);
                    break;
                default:
                    if (c >= ' ')
                        sb.append(c);
                    else
                    {
                        if (c == 0x08) // backspace (e.g. xtandem output)
                            break;
                        sb.append(NONPRINTING_ALTCHAR);
                    }
                    break;
            }
        }

        return sb.toString();
    }

    /** HTML encode an object (using toString()) */
    public static String filter(Object o)
    {
        return filter(o == null ? null : o.toString());
    }

    /**
     * HTML encode a string
     */
    public static String filter(CharSequence s)
    {
        return filter(s, false, false);
    }


    /** HTML encode a string */
    static public String filter(CharSequence s, boolean translateWhiteSpace)
    {
        return filter(s, translateWhiteSpace, false);
    }

    static public String filterControlChars(Object o)
    {
        String s = o == null ? null : o.toString();
        if (null == s || s.isEmpty())
            return "";

        int len = s.length();
        int first = 0;
        while (first < len && isPrintable(s.charAt(first)))
            first++;
        if (first == len)
            return s;

        StringBuilder sb = new StringBuilder(len).append(s, 0, first);
        for (int i = first; i < len; ++i)
        {
            char c = s.charAt(i);
            sb.append(isPrintable(c) ? c : NONPRINTING_ALTCHAR);
        }

        return sb.toString();
    }

    private static boolean isPrintable(char c)
    {
        return c >= ' ' || c == '\n' || c == '\r' || c == '\t';
    }

    /**
     * put quotes around a JavaScript string, and HTML encode that.
     */
    public static String filterQuote(Object value)
    {
        if (value == null)
            return "null";
        String s = value.toString();
        //replace single backslash
        s = s.replaceAll("\\\\", "\\\\\\\\");
        //replace double quote
        s = s.replaceAll("\"", "\\\\\"");
        String ret = PageFlowUtil.filter("\"" + s + "\"");
        ret = ret.replace("&#039;", "\\&#039;");
        return ret;
    }

    /**
     * Creates a JavaScript string literal of an HTML escaped value.
     * Ext, for example, will use the 'id' config parameter as an attribute value in an XTemplate.
     * The string value is inserted directly into the dom and so should be HTML encoded.
     *
     * @param s String to escaped
     * @return The JavaScript string literal of the HTML escaped value.
     */
    // For example, given the string: "\"'>--></script><script type=\"text/javascript\">alert(\"8(\")</script>"
    // the method will return: "'&quot;&#039;&gt;--&gt;&lt;/script&gt;&lt;script type=&quot;text/javascript&quot;&gt;alert(&quot;8(&quot;)&lt;/script&gt;'"
    public static String qh(String s)
    {
        return PageFlowUtil.jsString(PageFlowUtil.filter(s));
    }

    public static String jsString(CharSequence cs)
    {
        if (cs == null)
            return "''";

        return jsString(cs.toString());
    }

    @Deprecated // usages look wrong to me -- they should just use q()?
    public static HtmlString jsString(HtmlString hs)
    {
        return HtmlString.unsafe(jsString(hs.toString()));
    }

    public static String jsString(ActionURL url)
    {
        return jsString(url.getLocalURIString());
    }

    public static String jsString(String s)
    {
        if (s == null)
            return "''";

        StringBuilder js = new StringBuilder(s.length() + 10);
        js.append("'");
        int len = s.length();
        char prev = 0;
        for (int i = 0 ; i<len ; i++)
        {
            char c = s.charAt(i);
            switch (c)
            {
                case '\\':
                    js.append("\\\\");
                    break;
                case '/':
                    if (prev == '<')
                        js.append("\\/"); // JSONObject.toString() escapes '/'
                    else
                        js.append('/');
                    break;
                case '\n':
                    js.append("\\n");
                    break;
                case '\r':
                    js.append("\\r");
                    break;
                case '<':
                    js.append("\\x3C");
                    break;
                case '>':
                    js.append("\\x3E");
                    break;
                case '\'':
                    js.append("\\'");
                    break;
                case '\"':
                    js.append("\\\"");
                    break;
                case '\u2028':
                    js.append("\\u2028");
                    break;
                case '\u2029':
                    js.append("\\u2029");
                    break;
                default:
                    js.append(c);
                    break;
            }
            prev = c;
        }
        js.append("'");
        return js.toString();
    }

    private static final List<Pair<String, String>> _emptyPairList = Collections.emptyList();

    public static List<Pair<String, String>> fromQueryString(String query)
    {
        return fromQueryString(query, StringUtilsLabKey.DEFAULT_CHARSET.name());
    }

    public static List<Pair<String, String>> fromQueryString(String query, String encoding)
    {
        if (null == query || query.isEmpty())
            return _emptyPairList;

        if (null == encoding)
            encoding = StringUtilsLabKey.DEFAULT_CHARSET.name();

        List<Pair<String, String>> parameters = new ArrayList<>();
        if (query.startsWith("?"))
            query = query.substring(1);
        String[] terms = query.split("&");

        try
        {
            for (String term : terms)
            {
                if (term.isEmpty())
                    continue;

                // NOTE: faster to decode entire term all at once, but key may contain '=' char
                int ind = term.indexOf('=');
                String key;
                String val;
                if (ind == -1)
                {
                    key = URLDecoder.decode(term.trim(), encoding);
                    val = "";
                }
                else
                {
                    key = URLDecoder.decode(term.substring(0, ind).trim(), encoding);
                    val = URLDecoder.decode(term.substring(ind + 1).trim(), encoding);
                }

                parameters.add(new Pair<>(key, val));
            }
        }
        catch (UnsupportedEncodingException x)
        {
            throw new IllegalArgumentException(encoding, x);
        }

        return parameters;
    }


    public static Map<String, String> mapFromQueryString(String queryString)
    {
        Map<String, String> m = new LinkedHashMap<>();
        for (Pair<String, String> p : fromQueryString(queryString))
            m.put(p.getKey(), p.getValue());

        return m;
    }


    public static String toQueryString(Collection<? extends Map.Entry<?,?>> c)
    {
        return toQueryString(c, false);
    }


    public static String toQueryString(Collection<? extends Map.Entry<?,?>> c, boolean allowSubstSyntax)
    {
        if (null == c || c.isEmpty())
            return null;
        String strAnd = "";
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<?,?> entry : c)
        {
            sb.append(strAnd);
            Object key = entry.getKey();
            if (null == key)
                continue;
            Object v = entry.getValue();
            String value = v == null ? "" : String.valueOf(v);
            sb.append(encodeURIComponent(String.valueOf(key)));
            sb.append('=');
            if (allowSubstSyntax && value.length()>3 && value.startsWith("${") && value.endsWith("}"))
                sb.append(value);
            else
                sb.append(encodeURIComponent(value));
            strAnd = "&";
        }
        return sb.toString();
    }


    public static String toQueryString(PropertyValues pvs)
    {
        if (null == pvs || pvs.isEmpty())
            return null;
        String strAnd = "";
        StringBuilder sb = new StringBuilder();
        for (PropertyValue entry : pvs.getPropertyValues())
        {
            Object key = entry.getName();
            String encKey = encodeURIComponent(String.valueOf(key));
            Object v = entry.getValue();
            if (v == null || v instanceof String || !v.getClass().isArray())
            {
                sb.append(strAnd);
                sb.append(encKey);
                sb.append('=');
                sb.append(encodeURIComponent(v==null?"":String.valueOf(v)));
                strAnd = "&";
            }
            else
            {
                Object[] a = (Object[])v;
                for (Object o : a)
                {
                    sb.append(strAnd);
                    sb.append(encKey);
                    sb.append('=');
                    sb.append(encodeURIComponent(o==null?"":String.valueOf(o)));
                    strAnd = "&";
                }
            }
        }
        return sb.toString();
    }

    // Identifies LabKey-specific parameters that shouldn't be persisted or exported, #30532
    public static boolean isInternalParameter(@NotNull String parameterName)
    {
        return parameterName.startsWith("X-LABKEY-");
    }

    /**
        Return a map of <T, T>. Note: iteration order of this map is unpredictable.
     */
    public static <T> Map<T, T> map(T... args)
    {
        HashMap<T, T> m = new HashMap<>();
        for (int i = 0; i < args.length; i += 2)
            m.put(args[i], args[i + 1]);
        return m;
    }


    /**
        Return a case-insensitive map of Objects. Note: iteration order of this map is unpredictable.
     */
    public static Map<String, Object> mapInsensitive(Object... args)
    {
        Map<String,Object> m = new CaseInsensitiveHashMap<>();
        for (int i = 0; i < args.length; i += 2)
            m.put(String.valueOf(args[i]), args[i + 1]);
        return m;
    }


    /**
     * Return a set of T that iterates in the order of the provided arguments.
     */
    public static <T> Set<T> set(T... args)
    {
        HashSet<T> s = new LinkedHashSet<>();

        if (null != args)
            s.addAll(Arrays.asList(args));

        return s;
    }


    // mime type concatenation, but ignoring "application/"
    // Text that is first urlencoded to flatten UNICODE to ASCII then base64 encoded to avoid WAF rejection
    public static final String WAF_PREFIX = "/*{{base64/x-www-form-urlencoded/wafText}}*/";

    /**
     * De-obfuscates content that's often intercepted by web application firewalls that are scanning for likely
     * SQL or script injection. We have a handful of endpoints that intentionally accept SQL or script, so we
     * encode the text to avoid tripping alarms. It's a simple BASE64 encoding that obscures the content, and lets the
     * WAF scan for and reject malicious content on all other parameters. See issue 48509.
     */
    @Nullable
    public static String wafDecode(@Nullable String encoded)
    {
        if (StringUtils.isBlank(encoded))
            return null;

        if (Strings.CS.startsWith(encoded, WAF_PREFIX))
        {
            encoded = encoded.substring(WAF_PREFIX.length());
            if (!Pattern.matches("[A-Za-z0-9+/=]*", encoded))
                throw new ConversionException("Bad parameter encoding");
            var step1 = java.util.Base64.getDecoder().decode(encoded);
            var step2 = new String(step1, StandardCharsets.US_ASCII);
            return PageFlowUtil.decode(step2);
        }

        return encoded;
    }

    /**
     * Obfuscates content that's often intercepted by web application firewalls that are scanning for likely
     * SQL or script injection. We have a handful of endpoints that intentionally accept SQL or script, so we
     * encode the text to avoid tripping alarms. It's a simple BASE64 encoding that obscures the content, and lets the
     * WAF scan for and reject malicious content on all other parameters. See issue 48509.
     */
    @Nullable
    public static String wafEncode(@Nullable String plain)
    {
        if (StringUtils.isBlank(plain))
        {
            return null;
        }
        var step1 = PageFlowUtil.encodeURIComponent(plain);
        var step2 = step1.getBytes(StandardCharsets.US_ASCII);
        return WAF_PREFIX + java.util.Base64.getEncoder().encodeToString(step2);
    }

    // https://datatracker.ietf.org/doc/html/rfc2396#section-2.2
    private static final String RESERVED_MARKS = ";/?:@&=+$,";

    // https://datatracker.ietf.org/doc/html/rfc2396#section-2.3
    // Note: The single-quote "'" character is not included in our mapping
    private static final String UNRESERVED_MARKS = "-_.!~*()";

    // This maps a subset of unreserved marks to their hex encoding.
    // The reason for this subset is that URLEncoder.encode() already
    // skips encoding "-", "_", ".", "*" characters.
    // See https://stackoverflow.com/a/607403.
    private static final Map<String, String> DECODE_UNRESERVED_MARKS = Map.of(
        "!", "%21",
        "~", "%7E",
        // "'", "%27", -- Intentionally keep the single-quote character encoded
        "(", "%28",
        ")", "%29"
    );

    private static @NotNull String encode(String s, boolean decodeUnreservedMarks)
    {
        // NOTE: If you are modifying this function, then be sure to keep the behavior of
        // encodeURIComponent() consistent with the JavaScript implementation.
        if (null == s)
            return "";

        String encoded = URLEncoder.encode(s, StringUtilsLabKey.DEFAULT_CHARSET);
        encoded = Strings.CS.replace(encoded, "+", "%20");

        if (decodeUnreservedMarks)
        {
            // URLEncoder.encode() encodes some unreserved marks that JavaScript's encodeURIComponent()
            // does not. Here we decode these marks so that we match encodeURIComponent() encoding.
            // See https://stackoverflow.com/a/607403
            for (var entry : DECODE_UNRESERVED_MARKS.entrySet())
                encoded = Strings.CS.replace(encoded, entry.getValue(), entry.getKey());
        }

        return encoded;
    }

    /**
     * URL encode string.
     * NOTE: this should be used on parts of a url, not an entire url.
     * NOTE: This is not equivalent to JavaScript encodeURIComponent().
     * If you are looking for that, then use {@link PageFlowUtil#encodeURIComponent}.
     */
    public static @NotNull String encode(String s)
    {
        return encode(s, false);
    }

    /**
     * URL encode string. Intended to be equivalent to JavaScript encodeURIComponent() with
     * the notable exception that it does encode the single-quote character "'". The reason being
     * that we do not want to accidentally allow encoding of a URL to escape quotes in HTML generation.
     * NOTE: this should be used on parts of a url, not an entire url.
     */
    public static @NotNull String encodeURIComponent(String s)
    {
        return encode(s, true);
    }

    public static @NotNull String encodeURIComponent(String s, boolean decodeSingleQuote)
    {
        String encoded = encodeURIComponent(s);
        if (!decodeSingleQuote)
            return encoded;
        return Strings.CS.replace(encoded, "%27", "'");
    }

    /**
     * Intended to be equivalent to JavaScript encodeURI().
     */
    static final BitSet dontEncode = new BitSet(256);
    static
    {
        String except = RESERVED_MARKS + UNRESERVED_MARKS;
        for (int i=0 ; i<except.length() ; i++)
            dontEncode.set(except.charAt(i));
        for (int i='a' ; i<='z' ; i++)
            dontEncode.set(i);
        for (int i='A' ; i<='Z' ; i++)
            dontEncode.set(i);
        for (int i='0' ; i<='9' ; i++)
            dontEncode.set(i);
    }

    public static String encodeURI(String s)
    {
        StringBuilder sb = new StringBuilder();
        int len=s.length(),start=0,end;
        while (start < s.length())
        {
            for (end=start; end < len && dontEncode.get(s.charAt(end)) ; end++)
                { /* */ }
            sb.append(s,start,end);
            if (end < len)
            {
                String ch = s.substring(end,end+1);
                if (ch.charAt(0)==' ')
                    sb.append("%20");
                else
                    sb.append(URLEncoder.encode(ch, StringUtilsLabKey.DEFAULT_CHARSET));
            }
            start = end+1;
        }
        return sb.toString();
    }


    /**
     * URL decode a string.
     */
    public static String decode(String s)
    {
        return null == s ? "" : URLDecoder.decode(s, StringUtilsLabKey.DEFAULT_CHARSET);
    }

    /**
     * Encode path URL parts, preserving path separators.
     * @param path The raw path to encode.
     * @return An encoded version of the path parameter.
     */
    public static String encodePath(String path)
    {
        String[] parts = StringUtils.splitPreserveAllTokens(path, '/');
        for (int i = 0; i < parts.length; i++)
        {
            if (!parts[i].isEmpty())
                parts[i] = encodeURIComponent(parts[i]);
        }
        return StringUtils.join(parts, '/');
    }


    @Nullable
    public static Cookie getCookie(HttpServletRequest request, String cookieName)
    {
        for (Cookie cookie : request.getCookies())
        {
            if (cookieName.equals(cookie.getName()))
                return cookie;
        }
        return null;
    }


    // Cookie helper function -- loops through Cookie array and returns first matching value (or defaultValue if not found)
    public static String getCookieValue(Cookie[] cookies, String cookieName, @Nullable String defaultValue)
    {
        if (null != cookies)
            for (Cookie cookie : cookies)
            {
                if (cookieName.equals(cookie.getName()))
                    return cookie.getValue();
            }
        return defaultValue;
    }

    public static int[] toInts(Collection<String> strings)
    {
        return toInts(strings.toArray(new String[0]));
    }

    public static long[] toLongs(Collection<String> strings)
    {
        return toLongs(strings.toArray(new String[0]));
    }

    public static int[] toInts(String[] strings)
    {
        int[] result = new int[strings.length];
        for (int i = 0; i < strings.length; i++)
        {
            result[i] = Integer.parseInt(strings[i]);
        }
        return result;
    }

    public static long[] toLongs(String[] strings)
    {
        long[] result = new long[strings.length];
        for (int i = 0; i < strings.length; i++)
        {
            result[i] = Long.parseLong(strings[i]);
        }
        return result;
    }

    private static MimeMap _mimeMap;

    public static String getContentTypeFor(@NotNull String filename)
    {
        // Lazy initialization
        if (_mimeMap == null)
        {
            _mimeMap = new MimeMap();
        }

        String contentType = _mimeMap.getContentTypeFor(filename);
        if (null == contentType)
        {
            contentType = "application/octet-stream";
        }
        return contentType;
    }

    public static String getContentTypeFor(File file)
    {
        MediaType type = getMediaTypeFor(file);
        if (type == null || type.toString() == null)
        {
            return "application/octet-stream";
        }
        return type.toString();
    }

    /**
     * Uses Tika to examine the contents of a file to detect the content type
     * of a file.
     * @return MediaType object
     */
    public static MediaType getMediaTypeFor(File file)
    {
        return getMediaTypeFor(file.toPath());
    }

    private static final Detector DETECTOR = new DefaultDetector();

    public static MediaType getMediaTypeFor(Path file)
    {
        Metadata metaData = new Metadata();
        String filename = file.getFileName().toString();

        // use the metadata to hint at the type for a faster lookup
        metaData.add(TikaCoreProperties.RESOURCE_NAME_KEY, filename);
        metaData.add(HttpHeaders.CONTENT_TYPE, PageFlowUtil.getContentTypeFor(filename));

        try (TikaInputStream tis = TikaInputStream.get(file))
        {
            return DETECTOR.detect(tis, metaData, new ParseContext());
        }
        catch (IOException e)
        {
            throw new RuntimeException(e);
        }
    }

    /**
     * Sets up the response to stream back a file. The content type is inferred by the filename extension.
     */
    public static void prepareResponseForFile(HttpServletResponse response, Map<String, String> responseHeaders, @NotNull String filename, boolean asAttachment)
    {
        _prepareResponseForFile(response, responseHeaders, getContentTypeFor(filename), filename, asAttachment, true);
    }

    /**
     * Like {@link #prepareResponseForFile(HttpServletResponse, Map, String, boolean)}, but script in the file runs in this origin.
     * Only for content no user can supply or replace. For a file under a file or pipeline root, call only when
     * {@link org.labkey.api.webdav.WebdavService#isFileSandboxEnabled()} is false.
     */
    public static void prepareResponseForFileNoSandbox(HttpServletResponse response, Map<String, String> responseHeaders, @NotNull String filename, boolean asAttachment)
    {
        _prepareResponseForFile(response, responseHeaders, getContentTypeFor(filename), filename, asAttachment, false);
    }

    /**
     * Sets up the response to stream back a file. The content type is detected by the file contents.
     */
    public static void prepareResponseForFile(HttpServletResponse response, Map<String, String> responseHeaders, Path file, boolean asAttachment)
    {
        if (file == null)
            throw new IllegalArgumentException("file cannot be null");

        String fileName = file.getFileName().toString();
        MediaType mediaType = getMediaTypeFor(file);
        String contentType = getContentTypeFor(fileName);

        if (MediaType.TEXT_PLAIN.equals(mediaType) && Strings.CS.startsWith(contentType,"text/"))
        {
            // don't do anything, extension is probably fine
        }
        else if (mediaType != null && mediaType.compareTo(MediaType.parse(contentType)) != 0)
        {
            try
            {
                MimeType mimeType = MimeTypes.getDefaultMimeTypes().forName(mediaType.toString());
                contentType = mediaType.toString();

                // replace the extension of the filename with one that matches the content type
                String ext = FileUtil.getExtension(fileName);
                if (ext != null && mimeType != null)
                {
                    fileName = fileName.substring(0, fileName.length() - (ext.length() + 1)) + mimeType.getExtension();
                }
            }
            catch (MimeTypeException e)
            {
                throw new RuntimeException(e);
            }
        }
        _prepareResponseForFile(response, responseHeaders, contentType, fileName, asAttachment, true);
    }

    private static void _prepareResponseForFile(HttpServletResponse response, Map<String, String> responseHeaders, String fileContentType, String fileName, boolean asAttachment, boolean sandbox)
    {
        String contentType = responseHeaders.get("Content-Type");
        if (null == contentType && null != fileContentType)
            contentType = fileContentType;
        if (responseHeaders.keySet().stream().anyMatch(ResponseHelper.CACHE_HEADERS::contains))
            ResponseHelper.resetContent(response, ResponseHelper.CACHE_HEADERS);
        else
            ResponseHelper.resetContent(response);
        response.setContentType(contentType);
        // GH Issue 1972: whatever the caller asks for, only inline-safe types open in the browser
        if (asAttachment || !MimeMap.canInline(contentType))
        {
            ResponseHelper.setContentDisposition(response, ResponseHelper.ContentDispositionType.attachment, fileName);
        }
        else
        {
            ResponseHelper.setContentDisposition(response, ResponseHelper.ContentDispositionType.inline, fileName);
        }
        for (Map.Entry<String, String> entry : responseHeaders.entrySet())
            response.setHeader(entry.getKey(), entry.getValue());
        ResponseHelper.setFileSecurityHeaders(response, sandbox);
    }

    public static void streamFile(HttpServletResponse response, Path file, boolean asAttachment, boolean detectContentType) throws IOException
    {
        String filename = file.getFileName().toString();
        if (detectContentType)
            streamFile(response, Collections.emptyMap(), file, asAttachment);
        else
        {
            try (InputStream is = Files.newInputStream(file))
            {
                streamFile(response, Collections.emptyMap(), filename, is, asAttachment);
            }
            catch (FileNotFoundException e)
            {
                throw new NotFoundException(filename);
            }
        }
    }

    public static void streamFile(HttpServletResponse response, FileLike file, boolean asAttachment) throws IOException
    {
        streamFile(response, file.toNioPathForRead(), asAttachment, false);
    }

    public static void streamFile(HttpServletResponse response, Path file, boolean asAttachment) throws IOException
    {
        streamFile(response, file, asAttachment, false);
    }

    public static void streamFile(@NotNull HttpServletResponse response, @NotNull Map<String, String> responseHeaders, FileLike file, boolean asAttachment) throws IOException
    {
        streamFile(response, responseHeaders, file.toNioPathForRead(), asAttachment);
    }

    public static void streamFile(@NotNull HttpServletResponse response, @NotNull Map<String, String> responseHeaders, Path file, boolean asAttachment) throws IOException
    {
        try (InputStream is = Files.newInputStream(file))
        {
            prepareResponseForFile(response, responseHeaders, file, asAttachment);
            ServletOutputStream out = response.getOutputStream();
            FileUtil.copyData(is, out);
        }
    }

    /**
     * Read the file and stream it to the browser through the response. The content type of the file is detected
     * from the file name extension.
     */
    public static void streamFile(@NotNull HttpServletResponse response, @NotNull Map<String, String> responseHeaders, @NotNull String name, InputStream is, boolean asAttachment) throws IOException
    {
        try
        {
            prepareResponseForFile(response, responseHeaders, name, asAttachment);
            ServletOutputStream out = response.getOutputStream();
            FileUtil.copyData(is, out);
        }
        finally
        {
            IOUtils.closeQuietly(is);
        }
    }


    public static void streamFileBytes(@NotNull HttpServletResponse response, @NotNull String filename, byte @NotNull [] bytes, boolean asAttachment) throws IOException
    {
        prepareResponseForFile(response, Collections.emptyMap(), filename, asAttachment);
        response.getOutputStream().write(bytes);
    }


    public static void streamLogFile(HttpServletResponse response, long startingOffset, File logFile) throws IOException
    {
        if (logFile.exists())
        {
            try (FileInputStream fIn = new FileInputStream(logFile))
            {
                //noinspection ResultOfMethodCallIgnored
                fIn.skip(startingOffset);
                OutputStream out = response.getOutputStream();
                response.setContentType("text/plain");
                FileUtil.copyData(fIn, out);
            }
        }
    }


    public static class Content
    {
        public Content(String s)
        {
            this(s, null, System.currentTimeMillis());
        }

        public Content(String s, byte @Nullable [] e, long m)
        {
            content = s;
            encoded = e;
            if (null == e && null != s)
                encoded = s.getBytes(StringUtilsLabKey.DEFAULT_CHARSET);
            modified = m;
        }

        public Content copy()
        {
            Content ret = new Content(content, encoded, modified);
            ret.dependencies = dependencies;
            ret.compressed = compressed;
            return ret;
        }

        public Object dependencies;
        public String content;
        public byte[] encoded;
        public byte[] compressed;
        public long modified;

        @Override
        public boolean equals(Object o)
        {
            if (this == o) return true;
            if (o == null || getClass() != o.getClass()) return false;

            Content content1 = (Content) o;

            if (modified != content1.modified) return false;
            if (content != null ? !content.equals(content1.content) : content1.content != null) return false;
            if (dependencies != null ? !dependencies.equals(content1.dependencies) : content1.dependencies != null)
                return false;
            if (!Arrays.equals(encoded, content1.encoded)) return false;
            //if (!Arrays.equals(compressed, content1.compressed)) return false;
            return true;
        }

        @Override
        public int hashCode()
        {
            int result = dependencies != null ? dependencies.hashCode() : 0;
            result = 31 * result + (content != null ? content.hashCode() : 0);
            result = 31 * result + (encoded != null ? Arrays.hashCode(encoded) : 0);
            //result = 31 * result + (compressed != null ? Arrays.hashCode(compressed) : 0);
            result = 31 * result + Long.hashCode(modified);
            return result;
        }
    }


    // Marker class for caching absence of content -- can't use a single marker object because of dependency handling.
    public static class NoContent extends Content
    {
        public NoContent(Object dependsOn)
        {
            super(null);
            dependencies = dependsOn;
        }
    }

    public static void sendContent(HttpServletRequest request, HttpServletResponse response, Content content, String contentType) throws IOException
    {
        // TODO content.getContentType()
        response.setContentType(contentType);
        ResponseHelper.setPrivate(response, 35);
        response.setDateHeader("Last-Modified", content.modified);

        if (!checkIfModifiedSince(request, content.modified))
        {
            response.setStatus(HttpServletResponse.SC_NOT_MODIFIED);
            return;
        }

        if (StringUtils.trimToEmpty(request.getHeader("Accept-Encoding")).contains("gzip") && null != content.compressed)
        {
            response.setHeader("Content-Encoding", "gzip");
            response.getOutputStream().write(content.compressed);
        }
        else
        {
            response.getOutputStream().write(content.encoded);
        }
    }


    /**
     * TODO: This code needs to be shared with DavController.checkModifiedSince
     *
     * CONSIDER: implementing these actions directly via WebdavResolver using something
     * like the SymbolicLink class.
     *
     * ref 10499
     */
    private static boolean checkIfModifiedSince(HttpServletRequest request, long lastModified)
    {
        try
        {
            long headerValue = request.getDateHeader("If-Modified-Since");
            if (headerValue != -1)
            {
                // If an If-None-Match header has been specified, if modified since
                // is ignored.
                if ((request.getHeader("If-None-Match") == null))
                {
                    if (lastModified < headerValue + 1000)
                    {
                    // The entity has not been modified since the date
                    // specified by the client. This is not an error case.
                    return false;
                    }
                }
            }
        }
        catch (IllegalArgumentException illegalArgument)
        {
            return true;
        }
        return true;
    }


    // Fetch the contents of a text file, and return it in a String.
    @NotNull
    public static String getFileContentsAsString(File aFile)
    {
        try
        {
            return getReaderContentsAsString(Readers.getReader(aFile));
        }
        catch (FileNotFoundException e)
        {
            StringBuilder contents = new StringBuilder();

            _log.error(e);
            contents.append("File not found");
            contents.append(_newline);

            return contents.toString();
        }
    }


    /** Fetch the contents of an InputStream using the standard LabKey charset (currently UTF-8) and return in a String. Closes the InputStream after consuming it */
    public static String getStreamContentsAsString(InputStream is)
    {
		return getReaderContentsAsString(Readers.getReader(is));
    }


    /** Fetch the contents of a BufferedReader and return in a String. Closes the reader after consuming it */
    @NotNull
	public static String getReaderContentsAsString(BufferedReader reader)
	{
		StringBuilder contents = new StringBuilder();
		try (Reader ignored = reader)
		{
            String line;

			while ((line = reader.readLine()) != null)
			{
				contents.append(line);
				contents.append(_newline);
			}
		}
		catch (IOException e)
		{
			_log.error("getStreamContentsAsString", e);
		}
		return contents.toString();
	}


    // Fetch the contents of an input stream, and return it in a list, skipping comment lines if skipComments == true.
    // Assumes stream is encoded using the LabKey standard character set
    public static List<String> getStreamContentsAsList(InputStream is, boolean skipComments) throws IOException
    {
        List<String> contents = new ArrayList<>();

        try (BufferedReader input = Readers.getReader(is))
        {
            String line;
            while ((line = input.readLine()) != null)
                if (!skipComments || !line.startsWith("#"))
                    contents.add(line);
        }

        return contents;
    }

    public static boolean empty(String str)
    {
        return null == str || str.trim().isEmpty();
    }


    private static final Pattern patternPhone = Pattern.compile("((1[\\D]?)?\\(?(\\d\\d\\d)\\)?[\\D]*)?(\\d\\d\\d)[\\D]?(\\d\\d\\d\\d)");

    public static String formatPhoneNo(String s)
    {
        s = StringUtils.trimToNull(s);
        if (null == s)
            return "";
        Matcher m = patternPhone.matcher(s);
        if (!m.find())
            return s;
        //for (int i=0 ; i<=m.groupCount() ; i++) System.err.println(i + " " + m.group(i));
        StringBuilder sb = new StringBuilder(20);
        m.appendReplacement(sb, "");
        String area = m.group(3);
        String exch = m.group(4);
        String num = m.group(5);
        if (null != area && !area.isEmpty())
            sb.append("(").append(area).append(") ");
        sb.append(exch).append("-").append(num);
        m.appendTail(sb);
        return sb.toString();
    }

    /**
     *  Returns an onClick handler that posts to the specified href, providing a CSRF token. If confirmMessage is not null,
     *  displays a confirmation dialog and requires an "OK" before posting. Used by NavTree, LinkBuilder, and ButtonBuilder,
     *  this shouldn't be called directly by other code paths.
     */
    public static String postOnClickJavaScript(String href, @Nullable String confirmMessage)
    {
        return null == confirmMessage ? "LABKEY.Utils.postToAction(" + jsString(href) + ");" : "LABKEY.Utils.confirmAndPost(" + jsString(confirmMessage) + ", " + jsString(href) + ");";
    }

    public static String postOnClickJavaScriptEvent()
    {
        return """
               const href = this.dataset['href'];
               const confirmMessage = this.dataset['confirmmessage'];
               if (confirmMessage)
                LABKEY.Utils.confirmAndPost(confirmMessage, href);
               else
                LABKEY.Utils.postToAction(href);
               """;
    }

    public static ButtonBuilder button(String text)
    {
        return new ButtonBuilder(text);
    }

    @Deprecated(forRemoval = true) // Use LinkBuilder.simpleLink() or LinkBuilder.labkeyLink() instead
    public static LinkBuilder link(String text)
    {
        return LinkBuilder.labkeyLink(text);
    }

    @Deprecated(forRemoval = true) // Use LinkBuilder.simpleLink() or LinkBuilder.labkeyLink() instead
    public static LinkBuilder link(String text, URLHelper url)
    {
        return LinkBuilder.labkeyLink(text, url);
    }

    public static LinkBuilder iconLink(String iconCls, @Nullable String tooltip)
    {
        return new LinkBuilder().iconCls(iconCls).tooltip(tooltip);
    }

    private static final String ARBITRARY_LETTER = "Q";

    /**
     * Converts the provided string into a legal HTML ID or Name, based on the HTML 4 rules:
     * <ul>
     * <li>Must begin with a letter ([A-Za-z])</li>
     * <li>May be followed by any number of letters, digits ([0-9]), hyphens ("-"), underscores ("_"), colons (":"), and periods (".")</li>
     * </ul>
     * See <a href="https://www.w3.org/TR/html4/types.html#type-id">W3C HTML 4.01 Specification</a><br>
     *
     * Removes all illegal characters (e.g., whitespace and non-alphanumeric characters except the four mentioned above) and then
     * pre-pends an arbitrary letter if the stripped version doesn't start with a letter. The return value is guaranteed to have
     * a legal form, but of course it's not guaranteed to be unique on the page.
     *
     * @param s Any string
     * @return A legal HTML ID produced from the string. Passing null is valid and returns a single letter ID.
     */
    public static @NotNull HtmlString makeHtmlId(@Nullable String s)
    {
        final String ret;

        if (null == s)
        {
            ret = ARBITRARY_LETTER;
        }
        else
        {
            String stripped = s.replaceAll("[^0-9A-Za-z\\-_:.]", "");

            if (stripped.isEmpty())
                ret = ARBITRARY_LETTER;
            else if (!Character.isLetter(stripped.charAt(0)))
                ret = ARBITRARY_LETTER + stripped;
            else
                ret = stripped;
        }

        // We've stripped all characters that could possibly cause HTML problems
        return HtmlString.unsafe(ret);
    }

    public static HtmlString generateBackButton()
    {
        return generateBackButton("Back");
    }

    public static HtmlString generateBackButton(String text)
    {
        return button(text).onClick("LABKEY.setDirty(false); window.history.back(); return false;").getHtmlString();
    }

    /* Renders text and a drop down arrow image wrapped in a link not of type labkey-button */
    public static HtmlString generateDropDownTextLink(String text, String href, boolean bold,
                                                  String id, Map<String, String> properties)
    {
        if (StringUtils.isBlank(id))
            id = HttpView.currentPageConfig().makeId("dropdown_");
        String onclick = "if (this.className.indexOf('labkey-disabled-button') != -1) return false; ";
        HttpView.currentPageConfig().addHandler(id+"PopupLink", "click", onclick);
        return HtmlString.of(
            A(
                at(properties).id(id+"PopupLink").cl("labkey-menu-text-link","dropdown-toggle").at(bold, style, "font-weight:bold;").at(DOM.Attribute.href, href),
                SPAN(id(id+"PopupText"), text),
                NBSP,
                SPAN(cl("fa","fa-caret-down").at(style,"position:relative;color:lightgray;"))
            )
        );
    }

    /* Renders image and a drop-down wrapped in an unstyled link */
    public static HtmlString generateDropDownImage(String text, String href, String imageSrc, String imageId,
                                               Integer imageHeight, Integer imageWidth, Map<String, String> properties)
    {
        var page = HttpView.currentPageConfig();

        String anchorId = page.makeId("A_");
        String onclick="if (this.className.indexOf('labkey-disabled-button') != -1) return false; ";
        page.addHandler(anchorId, "click", onclick);
        return HtmlString.of(
            A(
                at(properties).id(anchorId).at(DOM.Attribute.href,href),
                IMG(id(imageId).at(title,text, DOM.Attribute.src,imageSrc,height,imageHeight,width,imageWidth))
            )
        );
    }

    /* Renders image using font icon and a drop-down wrapped in an unstyled link */
    public static HtmlString generateDropDownFontIconImage(String text, String href, String imageCls,
                                                           String imageId, Map<String, String> properties)
    {
        PageConfig page = HttpView.currentPageConfig();
        String id = page.makeId("a_");
        page.addHandler(id,"click","if (this.className.indexOf('labkey-disabled-button') != -1) return false;");
        return HtmlString.of(
            A(
                at(properties).id(id).at(DOM.Attribute.href, href),
                SPAN(id(imageId).at(title,text).cl(imageCls))
            )
        );
    }

    /**
     * If the provided text uses ", return '. If it uses ', return ".
     * This is useful to quote javascript.
     */
    public static char getUnusedQuoteSymbol(String text)
    {
        if (text == null || text.isEmpty())
            return '"';

        int singleQuote = text.indexOf('\'');
        int doubleQuote = text.indexOf('"');
        if (doubleQuote == -1 || (singleQuote != -1 && singleQuote <= doubleQuote))
            return '"';
        return '\'';
    }

    public static char getUsedQuoteSymbol(String text)
    {
        char c = getUnusedQuoteSymbol(text);
        if (c == '"')
            return '\'';
        return '"';
    }

    public static HelpPopupBuilder popupHelp(@NotNull String helpText)
    {
        return new HelpPopupBuilder(helpText);
    }

    public static HelpPopupBuilder popupHelp(@NotNull Renderable helpHtml, String titleText)
    {
        return new HelpPopupBuilder(helpHtml, titleText);
    }

    // NOTE: these are attached via query selector, so they must be the same for every popup
    private static final String popupHideScript = "return hideHelpDivDelay();";
    private static final String popupShowScript = "return showHelpDivDelay(this, 'popuptitle' in this.dataset ? this.dataset['popuptitle'] : '', this.dataset['popupcontent'], 'popupwidth' in this.dataset ? this.dataset['popupwidth'] : 'auto' );";

    public static class HelpPopupBuilder implements SafeToRender, HasHtmlString
    {
        final String helpText;
        final String titleText;
        final Renderable helpHtml;
        Renderable linkHtml = HtmlString.unsafe("<span class=\"labkey-help-pop-up\">?</span>");
        int width = 0;
        String onClickScript = null;

        HelpPopupBuilder(@NotNull String helpText)
        {
            this.helpText = helpText;
            this.helpHtml = null;
            this.titleText = null;
        }

        HelpPopupBuilder(@NotNull Renderable helpHtml, String titleText)
        {
            this.helpHtml = helpHtml;
            this.helpText = null;
            this.titleText = titleText;
        }

        public HelpPopupBuilder link(Renderable linkHtml)
        {
            this.linkHtml = linkHtml;
            return this;
        }

        public HelpPopupBuilder width(int width)
        {
            this.width = width;
            return this;
        }

        public HelpPopupBuilder script(String onClickScript)
        {
            this.onClickScript = onClickScript;
            return this;
        }

        @Override
        public String toString()
        {
            return getHtmlString().toString();
        }

        @Override
        public HtmlString getHtmlString()
        {
            assert(helpText != null || helpHtml != null);
            if (null != helpText)
                return textPopup();
            else
                return htmlPopup();
        }

        private HtmlString textPopup()
        {
            Objects.requireNonNull(helpText);

            if (onClickScript == null)
                onClickScript = popupShowScript;

            var config = HttpView.currentPageConfig();
            String id = config.makeId("helpPopup");
            config.addHandler(id, "click", onClickScript);

            return DOM.createHtml(A(id(id).at(tabindex,"-1", title, helpText, style, "pointer: help"), linkHtml));
        }

        private HtmlString htmlPopup()
        {
            Objects.requireNonNull(helpHtml);

            String id = null;

            var config = HttpView.currentPageConfig();
            config.addHandlerForQuerySelector("A._helpPopup", "mouseout", popupHideScript);
            config.addHandlerForQuerySelector("A._helpPopup", "mouseover", popupShowScript);
            if (null == onClickScript)
            {
                config.addHandlerForQuerySelector("A._helpPopup", "click", popupShowScript);
            }
            else
            {
                id = config.makeId("helpPopup");
                config.addHandler(id, "click", onClickScript);
            }
            return DOM.createHtml(A(id(id).cl("_helpPopup").at(tabindex,"-1", style, "cursor: help")
                .data(width != 0, "popupwidth", width)
                .data(isNotBlank(titleText),"popuptitle", titleText)
                .data("popupcontent", helpHtml.renderToString()),
                linkHtml));
        }
    }


    public static String convertNodeToHtml(Node node) throws TransformerException, IOException
    {
        return convertNodeToString(node, TransformFormat.html);
    }

    public static String convertNodeToXml(Node node) throws TransformerException, IOException
    {
        return convertNodeToString(node, TransformFormat.xml);
    }

    private static String convertNodeToString(Node node, TransformFormat format) throws TransformerException, IOException
    {
        try
        {
            Transformer t = TransformerFactory.newInstance().newTransformer();
            t.setOutputProperty(OutputKeys.METHOD, format.toString());
            t.setOutputProperty(OutputKeys.ENCODING, StringUtilsLabKey.DEFAULT_CHARSET.name());

            try (ByteArrayOutputStream out = new ByteArrayOutputStream())
            {
                t.transform(new DOMSource(node), new StreamResult(out));
                return out.toString(StringUtilsLabKey.DEFAULT_CHARSET).trim();
            }
        }
        catch (TransformerFactoryConfigurationError e)
        {
            throw new RuntimeException("There was a problem creating the XML transformer factory." +
                " If you specified a class name in the 'javax.xml.transform.TransformerFactory' system property," +
                " please ensure that this class is included in the classpath for web application.", e);
        }
    }


    private static void parserSetFeature(XMLReader parser, String feature, boolean b)
    {
        try
        {
            parser.setFeature(feature, b);
        }
        catch (SAXNotSupportedException | SAXNotRecognizedException e)
        {
            _log.error("parserSetFeature", e);
        }
    }

    public static SafeToRender getAppIncludes(ViewContext context, @NotNull PageConfig config)
    {
        return _getStandardIncludes(context, config, config.getClientDependencies(), false, false);
    }

    public static SafeToRender getStandardIncludes(ViewContext context, @Nullable LinkedHashSet<ClientDependency> resources, boolean includePostParameters)
    {
        return _getStandardIncludes(context, null, resources, true, includePostParameters);
    }

    public static SafeToRender getStandardIncludes(ViewContext context, @NotNull PageConfig config)
    {
        return _getStandardIncludes(context, config, config.getClientDependencies(), true, config.shouldIncludePostParameters());
    }

    private static SafeToRender _getStandardIncludes(ViewContext context, @Nullable PageConfig config, @Nullable LinkedHashSet<ClientDependency> extraResources,
            boolean includeDefaultResources, boolean includePostParameters)
    {
        Container c = context.getContainer();

        if (null == c)
            c = ContainerManager.getRoot();

        LinkedHashSet<ClientDependency> resources = new LinkedHashSet<>();

        if (includeDefaultResources)
        {
            // TODO: Turn this into a lib.xml
            // core/css/core.js requires jQuery
            resources.add(ClientDependency.fromPath("internal/jQuery"));
            resources.add(ClientDependency.fromPath("core/css/core.js"));

            // Always include clientapi and internal
            resources.add(ClientDependency.fromPath("clientapi"));
            resources.add(ClientDependency.fromPath("internal"));
        }

        if (extraResources != null)
            resources.addAll(extraResources);

        resources.removeIf(Objects::isNull);

        // Use a SafeToRenderBuilder since standard includes are a mix of HTML and JavaScript
        SafeToRenderBuilder builder = SafeToRenderBuilder.of()
            .append(getFaviconIncludes(c))
            .append(getLabkeyJS(context, config, resources, includePostParameters))
            .append(getStylesheetIncludes(c, resources, includeDefaultResources))
            .append(getManifestIncludes(c, resources))
            .append(getJavaScriptIncludes(c, resources));

        return builder;
    }

    public static HtmlString getFaviconIncludes(Container c)
    {
        ResourceURL faviconURL = TemplateResourceHandler.FAVICON.getURL(c);

        HtmlStringBuilder builder = HtmlStringBuilder.unsafe("<link rel=\"shortcut icon\" href=\"")
            .append(faviconURL.toString())
            .unsafeAppend("\">\n")
            .unsafeAppend("<link rel=\"icon\" href=\"")
            .append(faviconURL.toString())
            .unsafeAppend("\">\n");

        return builder.getHtmlString();
    }

    // Outputs <link> elements for standard stylesheets (but not Ext stylesheets). Note hrefs are relative, so callers may
    // need to output a <base> element prior to calling.
    public static SafeToRender getStylesheetIncludes(Container c)
    {
        return getStylesheetIncludes(c, null, true);
    }

    // Outputs <link> elements for standard stylesheets, Ext stylesheets, and client dependency stylesheets, as required.
    // Note that hrefs are relative, so callers may need to output a <base> element prior to calling.
    private static SafeToRender getStylesheetIncludes(Container c, @Nullable LinkedHashSet<ClientDependency> resources, boolean includeDefaultResources)
    {
        CoreUrls coreUrls = urlProvider(CoreUrls.class);
        StringBuilder sb = new StringBuilder();

        Formatter F = new Formatter(sb);
        String link = "<link href=\"%s\" type=\"text/css\" rel=\"stylesheet\">\n";

        Set<String> preIncludedCss = getExtJSStylesheets(c, resources);
        for (String cssPath : preIncludedCss)
            F.format(link, PageFlowUtil.filter(staticResourceUrl(cssPath)));

        if (includeDefaultResources)
        {
            F.format(link, PageFlowUtil.filter(staticResourceUrl("/core/css/core.css")));
            F.format(link, PageFlowUtil.filter(staticResourceUrl("/core/css/" + resolveThemeName(c) + ".css")));

            ActionURL rootCustomStylesheetURL = coreUrls.getCustomStylesheetURL();

            if (c.isRoot())
            {
                    /* Add the root customStylesheet */
                if (null != rootCustomStylesheetURL)
                    F.format(link, PageFlowUtil.filter(rootCustomStylesheetURL));
            }
            else
            {
                ActionURL containerCustomStylesheetURL = coreUrls.getCustomStylesheetURL(c);

                    /* Add the container relative customStylesheet */
                if (null != containerCustomStylesheetURL)
                    F.format(link, PageFlowUtil.filter(containerCustomStylesheetURL));
                else if (null != rootCustomStylesheetURL)
                    F.format(link, PageFlowUtil.filter(rootCustomStylesheetURL));
            }
        }

        SafeToRenderBuilder builder = SafeToRenderBuilder.of();
        builder.append(HtmlString.unsafe(sb.toString()));

        if (resources != null)
            writeCss(c, builder, resources, preIncludedCss);

        return builder;
    }

    @NotNull
    public static Set<String> getExtJSStylesheets(Container c, Set<ClientDependency> resources)
    {
        // TODO: After the UX Refresh is permanently in place this could be refactored to exist within ClientDependency
        // getCssPaths(). Currently, the stylesheet ordering still matters so it is easier to just make this accessible
        // here.
        Set<String> extCSS = new HashSet<>();

        if (null != resources)
        {
            boolean ext3Included = false;
            boolean ext4Included = false;
            String themeName = resolveThemeName(c);

            for (ClientDependency resource : resources)
            {
                for (String paths : resource.getJsPaths(c, AppProps.getInstance().isDevMode()))
                {
                    if (!ext3Included && paths.startsWith("ext-3.4.1/ext-all"))
                    {
                        ext3Included = true;
                        extCSS.add("core/css/ext3_" + themeName + ".css");
                    }

                    if (!ext4Included && paths.startsWith("ext-4.2.1/ext-all"))
                    {
                        ext4Included = true;
                        extCSS.add("core/css/ext4_" + themeName + ".css");
                    }

                    if (ext3Included && ext4Included)
                        break;
                }
            }
        }

        return extCSS;
    }

    private static void writeCss(Container c, SafeToRenderBuilder builder, LinkedHashSet<ClientDependency> resources, Set<String> preIncludedCss)
    {
        HtmlStringBuilder html = HtmlStringBuilder.of();
        Set<String> cssFiles = new HashSet<>();
        if (resources != null)
        {
            for (ClientDependency r : resources)
            {
                for (String script : r.getCssPaths(c))
                {
                    html.unsafeAppend("<link href=\"");
                    if (!ClientDependency.isExternalDependency(script))
                    {
                        html.append(AppProps.getInstance().getContextPath());
                        html.append("/");
                    }
                    html.append(script);
                    html.unsafeAppend("\" type=\"text/css\" rel=\"stylesheet\">");

                    cssFiles.add(script);
                }
            }
        }

        builder.append(html);

        //cache list of CSS files to prevent double-loading
        if (!cssFiles.isEmpty())
        {
            SafeToRenderBuilder scriptBuilder = SafeToRenderBuilder.of();
            scriptBuilder.append(HttpView.currentPageConfig().getScriptTagStart());
            scriptBuilder.append(JavaScriptFragment.unsafe("LABKEY.requestedCssFiles("));
            String comma = "";

            if (null != preIncludedCss)
            {
                for (String path : preIncludedCss)
                {
                    scriptBuilder.append(JavaScriptFragment.unsafe(comma + jsString(path)));
                    comma = ",";
                }
            }

            for (String s : cssFiles)
            {
                if (!ClientDependency.isExternalDependency(s))
                {
                    scriptBuilder.append(JavaScriptFragment.unsafe(comma + jsString(s)));
                    comma = ",";
                }
            }
            scriptBuilder.append(JavaScriptFragment.unsafe(");\n"));
            scriptBuilder.append(HtmlString.unsafe("</script>\n"));

            builder.append(scriptBuilder);
        }
    }

    // Manifest files are included as links in the HTML head. These files are used to identify resources for progressive
    // web apps like flash page and home page link icons. There can be multiple on the same page.
    private static HtmlString getManifestIncludes(Container c, @Nullable LinkedHashSet<ClientDependency> resources)
    {
        StringBuilder sb = new StringBuilder();

        if (resources != null)
        {
            Set<String> manifestFiles = new HashSet<>();
            for (ClientDependency r : resources)
            {
                for (String manifest : r.getManifestPaths(c))
                {
                    if (!manifestFiles.contains(manifest))
                    {
                        sb.append("<link href=\"");
                        if (!ClientDependency.isExternalDependency(manifest))
                        {
                            sb.append(AppProps.getInstance().getContextPath());
                            sb.append("/");
                        }
                        sb.append(filter(manifest));
                        sb.append("\" rel=\"manifest\">");

                        manifestFiles.add(manifest);
                    }
                }
            }
        }

        // TODO: Rewrite the above using LinkBuilder
        return HtmlString.unsafe(sb.toString());
    }

    // TODO: Remove... unused? (Move string to JSpBase.getExtJs3Root())
    public static String extJsRoot()
    {
        return "ext-3.4.1";
    }

    public static @NotNull String resolveThemeName(Container c)
    {
        return resolveTheme(c).name().toLowerCase();
    }

    public static @NotNull Theme resolveTheme(Container c)
    {
        Theme theme = Theme.DEFAULT;

        if (c != null)
        {
            theme = Theme.getTheme(LookAndFeelProperties.getInstance(c).getThemeName());
            if (null == theme)
                theme = Theme.Overcast;
        }

        return theme;
    }

    /**
     * Return URL for static webapp resources.
     *
     * If we had a way to configure a domain for static resources, this would be the place to
     * fix-up the generated URL.
     */
    final static String staticResourcePrefix = AppProps.getInstance().getStaticFilesPrefix();

    public static String staticResourceUrl(String resourcePath)
    {
        String slash = resourcePath.startsWith("/") ? "" : "/";
        if (null != staticResourcePrefix)
        {
            return staticResourcePrefix + slash + resourcePath;
        }
        if (resourcePath.contains(".cache.") || resourcePath.endsWith(".ttf") || resourcePath.endsWith(".woff2"))        // CONSIDER: move DavController.alwaysCache() somewhere we can call it
            return AppProps.getInstance().getContextPath() + slash + resourcePath;
        else
            return AppProps.getInstance().getContextPath() + slash + resourcePath + "?" + getServerSessionHash();
    }


    public static SafeToRender getLabkeyJS(ViewContext context, @Nullable PageConfig config, @Nullable LinkedHashSet<ClientDependency> resources, boolean includePostParameters)
    {
        SafeToRenderBuilder builder = SafeToRenderBuilder.of()
            .append(getScriptTag("/labkey.js"));

        // Include client-side error reporting scripts only if necessary and as early as possible.
        if (AppProps.getInstance().getExceptionReportingLevel() != ExceptionReportingLevel.NONE || AppProps.getInstance().isSelfReportExceptions())
        {
            builder
                .append(getScriptTag("/stacktrace.min.js"))
                .append(getScriptTag("/mothership.js"));
        }

        return builder
            .append(HttpView.currentPageConfig().getScriptTagStart())
            .append(JavaScriptFragment.unsafe("LABKEY.init("))
            .append(JavaScriptFragment.unsafe(jsInitObject(context, config, resources, includePostParameters).toString()))
            .append(JavaScriptFragment.unsafe(");\n"))
            .append(HtmlString.unsafe("</script>\n"));
    }

    public static HtmlString getScriptTag(String path)
    {
        HtmlString nonce = HttpView.currentPageConfig().getScriptNonce();
        return HtmlStringBuilder.unsafe("<script src=\"")
            .append(staticResourceUrl(path))
            .unsafeAppend("\" type=\"text/javascript\" nonce=\"").append(nonce).unsafeAppend("\"></script>\n")
            .getHtmlString();
    }

    private static SafeToRender getJavaScriptIncludes(Container c, LinkedHashSet<ClientDependency> resources)
    {
        /*
           scripts: the scripts that should be explicitly included
           included: the scripts that are implicitly included, which will include the component scripts on a minified library.
          */
        LinkedHashSet<String> includes = new LinkedHashSet<>();
        LinkedHashSet<String> implicitIncludes = new LinkedHashSet<>();

        getJavaScriptFiles(c, resources, includes, implicitIncludes);

        SafeToRenderBuilder builder = SafeToRenderBuilder.of();

        builder.append(HttpView.currentPageConfig().getScriptTagStart());
        builder.append(JavaScriptFragment.unsafe("LABKEY.loadedScripts("));
        String comma = "";
        for (String s : implicitIncludes)
        {
            if (!ClientDependency.isExternalDependency(s))
            {
                builder.append(JavaScriptFragment.unsafe(comma + jsString(s)));
                comma = ",";
            }
        }
        builder.append(JavaScriptFragment.unsafe(");\n"));
        builder.append(HtmlString.unsafe("</script>\n"));

        HtmlString nonce = HttpView.currentPageConfig().getScriptNonce();
        for (String s : includes)
        {
            var path = ClientDependency.isExternalDependency(s) ? s : staticResourceUrl("/" + s);
            builder.append(HtmlString.unsafe("<script src=\""))
                .append(HtmlString.of(path))
                .append(HtmlString.unsafe("\" type=\"text/javascript\" nonce=\"")).append(nonce).append(HtmlString.unsafe("\"></script>\n"));
        }

        return builder.getSafeToRender();
    }

    /** use this version if you don't care which errors are html parsing errors and which are safety warnings */
    public static String validateHtml(String html, Collection<String> errors, boolean scriptAsErrors)
    {
        return validateHtml(html, errors, scriptAsErrors ? null : errors);
    }

    /** validate an html fragment */
    @SuppressWarnings("HttpUrlsUsage")
    public static String validateHtml(String html, Collection<String> errors, Collection<String> scriptWarnings)
    {
        if (!errors.isEmpty() || (null != scriptWarnings && !scriptWarnings.isEmpty()))
            throw new IllegalArgumentException("empty errors collection expected");

        String trimmedHtml = StringUtils.trimToEmpty(html);

        if (trimmedHtml.isEmpty())
            return "";

        trimmedHtml = StringUtils.trimToEmpty(trimmedHtml);
        if (trimmedHtml.isEmpty())
            return html;

        // UNDONE: use convertHtmlToDocument() instead of tidy() to avoid double parsing
        String xml = StringUtils.trimToEmpty(JSoupUtil.tidyHTML(trimmedHtml, true, errors));
        if (!errors.isEmpty())
        {
            if (scriptWarnings != null)
            {
                scriptWarnings.add("Unable to complete script check due to errors in HTML");
            }
            return null;
        }

        if (null != scriptWarnings)
        {
            try
            {
                XMLReader parser = XMLReaderFactory.createXMLReader(DEFAULT_PARSER_NAME);
                parserSetFeature(parser, "http://xml.org/sax/features/namespaces", false);
                parserSetFeature(parser, "http://xml.org/sax/features/namespace-prefixes", false);
                parserSetFeature(parser, "http://xml.org/sax/features/validation", false);
                parserSetFeature(parser, "http://apache.org/xml/features/validation/dynamic", false);
                parserSetFeature(parser, "http://apache.org/xml/features/nonvalidating/load-dtd-grammar", false);
                parserSetFeature(parser, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
                parserSetFeature(parser, "http://apache.org/xml/features/validation/schema", false);
                parserSetFeature(parser, "http://apache.org/xml/features/validation/schema-full-checking", false);
                parserSetFeature(parser, "http://apache.org/xml/features/validation/dynamic", false);
                parserSetFeature(parser, "http://apache.org/xml/features/continue-after-fatal-error", false);

                ValidateHandler handler = new ValidateHandler(scriptWarnings);
                parser.setContentHandler(handler);
                // Wrap the whole value in a parent tag so that we know there's a single root element
                parser.parse(new InputSource(new StringReader("<p>" + xml + "</p>")));

                // Browsers parse as HTML, which hides different markup than XML does (e.g. CDATA, <xmp>), so check both trees
                for (org.jsoup.nodes.Element e : Jsoup.parse(trimmedHtml).getAllElements())
                {
                    boolean inSvg = null != e.closest("svg");
                    handler.checkElement(e.tagName(), inSvg);
                    for (org.jsoup.nodes.Attribute a : e.attributes())
                        handler.checkAttribute(e.tagName(), a.getKey(), a.getValue(), inSvg);
                }
            }
            catch (IOException | SAXException e)
            {
                _log.error(e.getMessage(), e);
                errors.add(e.getMessage());
                scriptWarnings.add("Unable to complete script check due to errors in HTML");
            }
        }

        if (!errors.isEmpty() || (null != scriptWarnings && !scriptWarnings.isEmpty()))
            return null;

        // let's return html not xhtml
        String tidy = StringUtils.trimToEmpty(JSoupUtil.tidyHTML(html, false, errors));
        //FIX: 4528: old code searched for "<body>" but the body element can have attributes
        //and Word includes some when saving as HTML (even Filtered HTML).
        int beginOpenBodyIndex = tidy.indexOf("<body");
        int beginCloseBodyIndex = tidy.lastIndexOf("</body>");
        assert beginOpenBodyIndex != -1 && beginCloseBodyIndex != -1: "Tidied HTML did not include a body element!";
        int endOpenBodyIndex = tidy.indexOf('>', beginOpenBodyIndex);
        assert endOpenBodyIndex != -1 : "Could not find closing > of open body element!";

        tidy = tidy.substring(endOpenBodyIndex + 1, beginCloseBodyIndex).trim();
        return tidy;
    }

    public static String sanitizeHtml(String html, Collection<String> errors)
    {
        if (html == null)
            return null;
        // Issue 33356 - don't let users include an <a target="_blank"> without ensuring it has a rel="noopener noreferrer"
        if (!html.toLowerCase().contains("_blank"))
            return html;
        boolean modified = false;
        try
        {
            Document document = JSoupUtil.convertHtmlToDocument(html, false, errors);
            NodeList hrefs = document.getElementsByTagName("a");
            for(int hrefIndex = 0; hrefIndex < hrefs.getLength(); hrefIndex++)
            {
                Element href = (Element) hrefs.item(hrefIndex);
                String target = href.getAttribute("target");
                if ("_blank".equals(target))
                {
                    String rel = href.getAttribute("rel");
                    if (!rel.contains("noopener") || !rel.contains("noreferrer"))
                    {
                        modified = true;
                        href.setAttribute("rel", "noopener noreferrer");
                    }
                }
            }
            if (!modified)
                return html;
            String xhtml = documentToString(document);
            if (xhtml != null && !html.contains("<body>")) // tidy adds <html><body> wrapping
            {
                int beginOpenBodyIndex = xhtml.indexOf("<body");
                int beginCloseBodyIndex = xhtml.lastIndexOf("</body>");
                int endOpenBodyIndex = xhtml.indexOf('>', beginOpenBodyIndex);
                xhtml = xhtml.substring(endOpenBodyIndex + 1, beginCloseBodyIndex).trim();
            }

            return xhtml;
        }
        catch (Exception e)
        {
            _log.error(e.getMessage(), e);
            errors.add(e.getMessage());
            return null;
        }
    }

    public static String documentToString(Document document)
    {
        try
        {
            TransformerFactory tf = TransformerFactory.newInstance();
            Transformer trans = tf.newTransformer();
            StringWriter sw = new StringWriter();
            trans.transform(new DOMSource(document), new StreamResult(sw));
            return sw.toString();
        }
        catch (TransformerException tEx)
        {
            _log.error("Failed to convert XML document to string", tEx);
        }
        return null;
    }

    private static final int SERVER_HASH = 0x7fffffff & AppProps.getInstance().getServerSessionGUID().hashCode();
    private static final String SERVER_HASH_STRING = Integer.toString(SERVER_HASH);

    public static JSONObject jsInitObject(ContainerUser context, @Nullable PageConfig config, @Nullable LinkedHashSet<ClientDependency> resources, boolean includePostParameters)
    {
        AppProps appProps = AppProps.getInstance();
        String contextPath = appProps.getContextPath();
        JSONObject json = new JSONObject();

        // Expose some experimental flags to the client
        // Note: If you update this set of flags please update enum on client in @labkey/api
        JSONObject experimental = new JSONObject();
        experimental.put("containerRelativeURL", true);
        experimental.put("disableGuestAccount", !AuthenticationManager.isGuestAccessAllowed());
        experimental.put(RequestCancellation.CLIENT_FLAG_CANCEL_ABANDONED_REQUESTS, RequestCancellation.isCancelAbandonedRequestsEnabled());
        json.put("experimental", experimental);

        json.put("contextPath", contextPath);
        json.put("imagePath", contextPath + "/_images");
        json.put("extJsRoot", extJsRoot());
        json.put("extThemeName_42", resolveThemeName(context.getContainer()));
        json.put("devMode", appProps.isDevMode());
        json.put("homeContainer", ContainerManager.getHomeContainer().getName());
        Container shared = ContainerManager.getSharedContainer();
        if (null != shared) // not good
            json.put("sharedContainer", shared.getName());
        json.put("hash", getServerSessionHash());
        json.put("timezone", DateUtil.getTimeZone().getID());

        Container container = context.getContainer();
        User user = context.getUser();

        if (container != null)
            json.put("moduleContext", getModuleClientContext(context, resources));

        // Current container determines default formats and date parsing mode; fall back on root setting, which is better than nothing.
        Container settingsContainer = null != container ? container : ContainerManager.getRoot();
        json.put("extDefaultDateFormat", ExtUtil.toExtDateFormat(DateUtil.getDateFormatString(settingsContainer)));
        json.put("extDefaultDateTimeFormat", ExtUtil.toExtDateFormat(DateUtil.getDateTimeFormatString(settingsContainer)));
        String numberFormat = Formats.getNumberFormatString(settingsContainer);
        if (null != numberFormat)
            json.put("extDefaultNumberFormat", ExtUtil.toExtNumberFormat(numberFormat));
        json.put("standardDisplayFormats", Map.of(
            "dateFormats", DateUtil.STANDARD_DATE_DISPLAY_FORMATS,
            "timeFormats", DateUtil.STANDARD_TIME_DISPLAY_FORMATS
        ));

        json.put("useMDYDateParsing", LookAndFeelProperties.getInstance(ContainerManager.getRoot()).getDateParsingMode().getDayMonth() == DateUtil.MonthDayOption.MONTH_DAY);

        // For now, all input forms should format using ISO date format, to ensure we can parse the dates we format. We can't
        // guarantee that the default date display formats are parseable. We might change this in the future, so use this
        // property instead of hard-coding formats on the client.
        json.put("extDateInputFormat", ExtUtil.toExtDateFormat(DateUtil.getStandardDateFormatString()));

        if (null != user)
        {
            SecurityLogger.indent("jsInitObject");
            json.put("user", User.getUserProps(user, container));
            if (user.isImpersonated())
                json.put("impersonatingUser", User.getUserProps(user.getImpersonatingUser(), container));
            SecurityLogger.outdent();
        }

        if (null != container)
        {
            json.put("container", container.toJSON(user, config != null && config.isIncludePermissions(), true, config != null && config.isIncludeInheritableFormats()));
            json.put("demoMode", DemoMode.isDemoMode(container, user));
        }

        Container project = (null == container || container.isRoot()) ? null : container.getProject();

        if (null != project)
        {
            JSONObject projectProps = new JSONObject();
            projectProps.put("id", project.getId());
            projectProps.put("path", project.getPath());
            projectProps.put("name", project.getName());
            projectProps.put("title", project.getTitle());
            projectProps.put("rootId", ContainerManager.getRoot().getId());
            json.put("project", projectProps);
        }

        String serverName = appProps.getServerName();
        json.put("serverName", StringUtils.isNotEmpty(serverName) ? serverName : "LabKey Server");
        json.put("versionString", appProps.getReleaseVersion());
        json.put("helpLinkPrefix", HelpTopic.getHelpLinkPrefix());
        json.put("jdkJavaDocLinkPrefix", HelpTopic.getJdkJavaDocLinkPrefix());

        if (OptionalFeatureService.get().isFeatureEnabled(NotificationService.EXPERIMENTAL_NOTIFICATION_MENU) && user != null)
            json.put("notifications", Map.of("unreadCount", NotificationService.get().getUnreadNotificationCountByUser(null, user.getUserId())));

        json.put("mcpReady", AIFeaturesStatus.isReady());

        JSONObject defaultHeaders = new JSONObject();
        defaultHeaders.put("X-ONUNAUTHORIZED", "UNAUTHORIZED");

        boolean pageAdminMode = false;
        // Be tolerant of not having a ViewContext, or having one but being detached from an HttpServletRequest
        if (context instanceof ViewContext viewContext)
        {
            pageAdminMode = isPageAdminMode(viewContext);
            HttpServletRequest request = viewContext.getRequest();
            if (request != null)
            {
                json.put("login", AuthenticationManager.getLoginPageConfiguration(getTermsOfUseProject(project, request.getParameter(ActionURL.Param.returnUrl.name()))));
                if (includePostParameters && "post".equalsIgnoreCase(request.getMethod()))
                    json.put("postParameters", request.getParameterMap());
                String tok = CSRFUtil.getExpectedToken(request, null);
                if (null != tok)
                {
                    json.put("CSRF", tok);
                    defaultHeaders.put(CSRFUtil.csrfHeader, tok);
                }
            }
        }
        json.put("pageAdminMode", pageAdminMode);
        if (appProps.isUserRequestedAdminOnlyMode() || ModuleLoader.getInstance().isUpgradeRequired())
            json.put("adminOnlyMode", true);
        json.put("defaultHeaders", defaultHeaders);

        AnalyticsProviderRegistry analyticsProviderRegistry = AnalyticsProviderRegistry.get();
        if (analyticsProviderRegistry != null)
        {
            Map<String, String> analyticProviders = new HashMap<>();
            for (AnalyticsProvider provider : analyticsProviderRegistry.getAllAnalyticsProviders())
                analyticProviders.put(provider.getName(), provider.getLabel());
            json.put("analyticProviders", analyticProviders);
        }

        CustomLabelService customLabelService = CustomLabelService.get();
        if (customLabelService != null)
        {
            Map<String, Map<String, String>> moduleLabels = customLabelService.getCustomLabels(container);
            if (!moduleLabels.isEmpty())
                json.put("labels", moduleLabels);
        }

        // Include a few server-generated GUIDs/UUIDs
        json.put("uuids", Arrays.asList(GUID.makeGUID(), GUID.makeGUID(), GUID.makeGUID()));

        if (null != config)
            json.put("portalContext", config.getPortalContext());

        return json;
    }

    public static String getServerSessionHash()
    {
        return SERVER_HASH_STRING;
    }

    @Nullable
    public static Project getTermsOfUseProject(Container container, String returnUrl)
    {
        Container termsContainer = null;

        if (null != returnUrl)
        {
            try
            {
                URLHelper urlHelper = new URLHelper(returnUrl);
                Container redirectContainer = ContainerManager.getForURL(new ActionURL(urlHelper.getLocalURIString()));
                if (null != redirectContainer)
                    termsContainer = redirectContainer.getProject();
            }
            catch (IllegalArgumentException | URISyntaxException iae)
            {
                // the redirect URL isn't an action url or isn't well formed, so we can't get the container. Ignore.
            }
        }

        if (null == termsContainer)
        {
            if (null == container || container.isRoot())
                return null;
            else
                termsContainer = container.getProject();
        }

        return new Project(termsContainer);
    }

    private static class ValidateHandler extends org.xml.sax.helpers.DefaultHandler
    {
        private static final HashSet<String> _illegalElements = new HashSet<>();

        static
        {
            _illegalElements.add("link");
            _illegalElements.add("style");
            _illegalElements.add("script");
            _illegalElements.add("object");
            _illegalElements.add("applet");
            _illegalElements.add("form");
            _illegalElements.add("input");
            _illegalElements.add("button");
            _illegalElements.add("frame");
            _illegalElements.add("frameset");
            _illegalElements.add("iframe");
            _illegalElements.add("embed");
            _illegalElements.add("plaintext");
            _illegalElements.add("base");
            // Raw text in browsers but not in one of our parse trees (jsoup parses noscript with scripting off)
            _illegalElements.add("noscript");
            _illegalElements.add("xmp");
            _illegalElements.add("noembed");
            _illegalElements.add("noframes");
            // Browsers with customizable <select> keep markup that jsoup's HTML parser drops
            _illegalElements.add("select");
        }

        private final Collection<String> _errors;
        private final HashSet<String> _reported = new HashSet<>();
        private int _svgDepth = 0;


        ValidateHandler(Collection<String> errors)
        {
            _errors = errors;
        }

        @Override
        public void processingInstruction(String target, String data)
        {
            if (!_reported.contains("processingInstruction"))
            {
                _reported.add("processingInstruction");
                _errors.add("Illegal processing instruction <?" + target + ">.");
            }
        }

        @Override
        public void startElement(String uri, String localName, String qName, Attributes attributes)
        {
            if ("svg".equalsIgnoreCase(qName))
                _svgDepth++;
            checkElement(qName, _svgDepth > 0);
            for (int i = 0; i < attributes.getLength(); i++)
                checkAttribute(qName, attributes.getQName(i), attributes.getValue(i), _svgDepth > 0);
        }

        @Override
        public void endElement(String uri, String localName, String qName)
        {
            if ("svg".equalsIgnoreCase(qName))
                _svgDepth--;
        }

        // Shares keys with the HTML checks, so markup both catch is reported once
        private void report(String key, String message)
        {
            if (_reported.add(key))
                _errors.add(message);
        }

        void checkElement(String qName, boolean inSvg)
        {
            String e = qName.toLowerCase();
            if ((e.startsWith("?") || e.startsWith("<") || _illegalElements.contains(e)) && !_reported.contains(e))
            {
                _reported.add(e);
                _errors.add("Illegal element <" + qName + ">. For permissions to use this element, contact your system administrator.");
            }
            if (inSvg)
                SvgScriptRules.checkElement(qName, qName, this::report);
        }

        void checkAttribute(String qName, String attributeName, String attributeValue, boolean inSvg)
        {
            String e = qName.toLowerCase();
            String a = attributeName.toLowerCase();
            String value = attributeValue.toLowerCase();

            if ((a.startsWith("on") || a.startsWith("behavior")) && !_reported.contains(a))
            {
                _reported.add(a);
                _errors.add("Illegal attribute '" + attributeName + "' on element <" + qName + ">.");
            }
            if ("meta".equals(e) && "http-equiv".equals(a) && "refresh".equals(value.trim()) && !_reported.contains(a))
            {
                _reported.add(a);
                _errors.add("Illegal attribute '" + attributeName + "' on element <" + qName + ">.");
            }
            if (isUrlAttribute(e, a))
            {
                // SVG animation values is a semicolon-separated list, so each entry is its own URL
                String[] urls = "values".equals(a) ? value.split(";") : new String[]{value};
                if (Arrays.stream(urls).anyMatch(ValidateHandler::isScriptUrl) && !_reported.contains("href"))
                {
                    _reported.add("href");
                    _errors.add("Script is not allowed in '" + a + "' attribute on element <" + qName + ">.");
                }
            }
            if ("style".equals(a))
            {
                String valueStrippedOfComments = value.replaceAll("/\\*.*?\\*/", "");
                if ((valueStrippedOfComments.contains("behavior") || valueStrippedOfComments.contains("url") || valueStrippedOfComments.contains("expression")) && !_reported.contains("style"))
                {
                    _reported.add("style");
                    _errors.add("Style attribute cannot contain behaviors, expressions, or urls. Error on element <" + qName + ">.");
                }
            }
            if (inSvg)
                SvgScriptRules.checkAttribute(qName, attributeName, attributeName, attributeValue, this::report);
        }

        // SVG animation can set an href, so its values are URLs too
        private static boolean isUrlAttribute(String element, String attribute)
        {
            return "href".equals(attribute) || "src".equals(attribute) || attribute.endsWith(":href") ||
                (("animate".equals(element) || "set".equals(element)) && ("to".equals(attribute) || "from".equals(attribute) || "values".equals(attribute)));
        }

        private static boolean isScriptUrl(String url)
        {
            // Browsers' URL parser drops tab, CR, and LF anywhere, so "javascr\tipt:" is still a javascript: URL
            String u = StringUtils.remove(StringUtils.remove(StringUtils.remove(url, '\t'), '\n'), '\r');
            return u.contains("script") && u.indexOf("script") < u.indexOf(":");
        }

        @Override
        public void warning(SAXParseException e)
        {
        }

        @Override
        public void error(SAXParseException e)
        {
            _errors.add(e.getMessage());
        }

        @Override
        public void fatalError(SAXParseException e)
        {
            _errors.add(e.getMessage());
        }
    }


    /**
     * GH Issue 1972: true for {@link MimeMap#mayContainBrowserScript} types that may also be served inline (the rest are always sent
     * as an attachment); uploads of these must pass {@link #findScriptInFile} unless the user is a trusted browser developer
     */
    public static boolean isScriptCheckedType(@Nullable String contentType)
    {
        return MimeMap.mayContainBrowserScript(contentType) && MimeMap.canInline(contentType);
    }

    /** Returns a message for each kind of script found in a file of a {@link #isScriptCheckedType} type; unparseable XML reports one too, since it can't be cleared */
    public static @NotNull List<String> findScriptInFile(@Nullable String contentType, byte[] content)
    {
        String baseType = MimeMap.baseType(contentType);
        List<String> script = new ArrayList<>();
        if (MimeMap.isXmlType(baseType))
            findSvgScript(content, script);
        else if (MimeMap.mayContainBrowserScript(baseType))
            findHtmlScript(content, script);
        return script;
    }

    // ISO-2022 escapes switch charsets mid-file, which can hide markup from a UTF-8 decode
    private static void findHtmlScript(byte[] content, List<String> script)
    {
        String html;
        try (Reader reader = Readers.getBrowserBOMDetectingUnbufferedReader(new ByteArrayInputStream(content)))
        {
            html = IOUtils.toString(reader);
        }
        catch (IOException e)
        {
            script.add("Unable to complete script check: " + e.getMessage());
            return;
        }

        if (html.indexOf('\u001B') >= 0)
            script.add("HTML can't contain escape characters, which some character sets use to switch encodings.");
        else
            validateHtml(html, new ArrayList<>(), script);
    }

    private static void findSvgScript(byte[] content, Collection<String> script)
    {
        Set<String> found = new LinkedHashSet<>();
        try (InputStream in = new ByteArrayInputStream(content))
        {
            XmlBeansUtil.newUntrustedSAXParser().parse(in, new SvgScriptHandler(found));
        }
        catch (IOException | SAXException | ParserConfigurationException e)
        {
            found.add("Unable to complete script check due to errors in SVG: " + e.getMessage());
        }
        script.addAll(found);
    }

    /** Script checks for SVG, in an SVG file or inside HTML; report() takes a key, for reporting each kind of problem once, and a message */
    private static final class SvgScriptRules
    {
        // foreignObject can embed HTML, so its frame and plugin elements count too
        private static final Set<String> SCRIPT_ELEMENTS = Set.of("script", "handler", "iframe", "frame", "frameset", "object", "embed", "applet");

        static void checkElement(String name, String qName, BiConsumer<String, String> report)
        {
            String e = name.toLowerCase();
            if (SCRIPT_ELEMENTS.contains(e))
                report.accept(e, "Illegal element <" + qName + ">.");
        }

        static void checkAttribute(String elementQName, String name, String qName, String value, BiConsumer<String, String> report)
        {
            String a = name.toLowerCase();
            // Browsers ignore whitespace and control characters inside a URL scheme
            String v = value.replaceAll("[\\s\\p{Cntrl}]", "").toLowerCase();

            if (a.startsWith("on"))
                report.accept(a, "Illegal attribute '" + qName + "' on element <" + elementQName + ">.");
            // Any attribute, since animation values (values, to, from, by) can set an href
            if (v.contains("javascript:") || v.contains("vbscript:"))
                report.accept("href", "Script is not allowed in '" + qName + "' attribute on element <" + elementQName + ">.");
            if ("attributename".equals(a) && v.startsWith("on"))
                report.accept(a, "Animating event handler '" + value + "' on element <" + elementQName + "> is not allowed.");
        }
    }

    private static class SvgScriptHandler extends org.xml.sax.helpers.DefaultHandler
    {
        private final Set<String> _found;

        SvgScriptHandler(Set<String> found)
        {
            _found = found;
        }

        private void report(String key, String message)
        {
            _found.add(message);
        }

        @Override
        public void processingInstruction(String target, String data)
        {
            // An XSLT stylesheet can generate script
            if ("xml-stylesheet".equalsIgnoreCase(target))
                _found.add("Illegal processing instruction <?" + target + ">.");
        }

        @Override
        public void startElement(String uri, String localName, String qName, Attributes attributes)
        {
            SvgScriptRules.checkElement(StringUtils.defaultIfEmpty(localName, qName), qName, this::report);
            for (int i = 0; i < attributes.getLength(); i++)
                SvgScriptRules.checkAttribute(qName, StringUtils.defaultIfEmpty(attributes.getLocalName(i), attributes.getQName(i)), attributes.getQName(i), attributes.getValue(i), this::report);
        }
    }


    /* This a robot taming check.  We don't want to index portal-like pages e.g. project-begin.view and wiki-page.view (embedded webparts)
     * with dataregion filters.  These pages have low search value ROI and robots can get obsessed with all the combinations of parameters
     */
    public static boolean checkPortalPageForNonDefaultParams(HttpServletRequest req)
    {
        // this simple check might be good enough
        // Don't index page with non default parameters (e.g. targeting webparts in the page)
        for (var e = req.getParameterNames() ; e.hasMoreElements() ; )
        {
            String p = e.nextElement();
            if (p.contains(".") && !p.endsWith(LAST_FILTER_PARAM))    // we use .lastFilter for lots of links, but it won't do anything for a robot
                return true;
        }
        return false;
    }


    public static boolean isRobotUserAgent(String userAgent)
    {
        if (StringUtils.isEmpty(userAgent))
            return true;
        userAgent = userAgent.toLowerCase();

        /* our big crawlers are... */
        // Google
//        if (userAgent.contains("googlebot"))
//            return true;
        // Yahoo
        if (userAgent.contains("yahoo! slurp"))
            return true;
        // Microsoft
//        if (userAgent.contains("bingbot") || userAgent.contains("msnbot"))
//            return true;
        if (userAgent.contains("msiecrawler"))  // client site-crawler
            return false;
        // Pingdom
//        if (userAgent.contains("pingdom.com_bot"))
//            return true;
        // a bot
        if (userAgent.contains("rpt-httpclient"))
            return true;
        if (userAgent.contains("qwantify"))
            return true;
        if (userAgent.contains("elb-healthchecker"))
            return true;

        // just about every bot contains "bot", "crawler" or "spider"
        // including yandexbot, ahrefsbot, mj12bot, ezooms.bot, gigabot, voilabot, exabot
        if (userAgent.contains("bot") || userAgent.contains("crawler") || userAgent.contains("spider"))
            return true;

        // Not a robot, but not a "real" user and known in some cases to issue many requests without reusing sessions
        if (userAgent.contains("mathematica httpclient"))
            return true;

        return false;
    }

    public static List<String> splitStringToValues(@NotNull String str, char delimiter)
    {
        return splitStringToValues(str, delimiter, true, true, true);
    }

    public static List<String> splitStringToValues(@NotNull String str, char delimiter, boolean removeDuplicates, boolean removeEmpty, boolean sort)
    {
        // Split on delimiter using backslash as the escape char
        Stream<String> valueStream = splitStringToValues(str, delimiter, '\\').map(String::trim);

        if (removeDuplicates)
            valueStream = valueStream.distinct();
        if (removeEmpty)
            valueStream = valueStream.filter(StringUtils::isNotEmpty);
        if (sort)
            valueStream = valueStream.sorted();

        return valueStream.toList();
    }

    private static Stream<String> splitStringToValues(@NotNull String str, char delimiter, char escape)
    {
        List<String> result = new ArrayList<>();
        StringBuilder currentToken = new StringBuilder();
        boolean escaped = false;

        for (char c : str.toCharArray())
        {
            if (escaped)
            {
                currentToken.append(c);
                escaped = false;
            }
            else if (c == escape)
            {
                escaped = true;
            }
            else if (c == delimiter)
            {
                result.add(currentToken.toString());
                currentToken.setLength(0);
            }
            else
            {
                currentToken.append(c);
            }
        }
        result.add(currentToken.toString());

        return result.stream();
    }

    /**
     * Trims all values and escapes the delimiter and backslash with backslash within each value. Then joins the
     * values using delimiter into a string.
     */
    public static String joinValuesToString(@NotNull List<String> values, char delimiter)
    {
        return values.stream()
            .map(String::trim)
            .map(value -> value.replaceAll("([\\\\" + delimiter + "])", "\\\\$1"))
            .collect(Collectors.joining(String.valueOf(delimiter)));
    }


    private static char peek(ParsePosition p, char[] s)
    {
        int i=p.getIndex();
        return i < s.length-1 ? s[i+1] : '\0';
    }

    private static char next(ParsePosition p, char[] s)
    {
        int i=p.getIndex();
        if (i >= s.length-1)
            return '\0';
        p.setIndex(i+1);
        return s[i+1];
    }

    public static List<String> splitStringToValuesForImport(String str)
    {
        enum STATE {BEFORETOKEN, INTOKEN, INQUOTEDTOKEN, AFTERTOKEN}

        if (str == null)
            return null;
        List<String> result = new ArrayList<>();
        StringBuilder currentToken = new StringBuilder();
        STATE state = STATE.BEFORETOKEN;
        char[] charArray = str.toCharArray();
        ParsePosition pos = new ParsePosition(-1);

        char c;
        do
        {
            c = next(pos, charArray);
            switch (state)
            {
                case BEFORETOKEN ->
                {
                    assert currentToken.isEmpty();
                    if (Character.isWhitespace(c))
                       continue;
                    if (c == '"')
                        state = STATE.INQUOTEDTOKEN;
                    else if (c == ',' || c == '\0')
                        result.add(currentToken.toString());
                    else
                    {
                        currentToken.append(c);
                        state = STATE.INTOKEN;
                    }
                }
                case AFTERTOKEN ->
                {
                    assert currentToken.isEmpty();
                    if (Character.isWhitespace(c))
                        continue;
                    if (c == ',' || c == '\0')
                        state = STATE.BEFORETOKEN;
                    else
                        throw new ConversionException("Badly formatted list of strings");
                }
                case INTOKEN ->
                {
                    if (c == ',' || c == '\0')
                    {
                        result.add(currentToken.toString().trim());
                        currentToken.setLength(0);
                        state = STATE.BEFORETOKEN;
                    }
                    else
                    {
                        currentToken.append(c);
                    }
                }
                case INQUOTEDTOKEN ->
                {
                    if (c == '\0')
                        throw new ConversionException("Unterminated quoted string");
                    else if (c != '"')
                    {
                        currentToken.append(c);
                    }
                    else if (peek(pos, charArray) == '"')
                    {
                        next(pos, charArray);
                        currentToken.append('"');
                    }
                    else
                    {
                        result.add(currentToken.toString());
                        currentToken.setLength(0);
                        state = STATE.AFTERTOKEN;
                    }
                }
            }
        } while (0 != c);
        return result;
    }

    // Google Sheets compatible version of joinValuesToString()
    public static String joinValuesToStringForExport(@NotNull List<String> values)
    {
        return joinValuesToStringForExport(values, ", ");
    }

    public static String joinValuesToStringForExport(@NotNull List<String> values, String delimiter)
    {
        return values.stream()
                .map(value -> null==value ? "" : shouldEscapeForExport(value) ? "\"" + Strings.CS.replace(value,"\"", "\"\"") + "\"": value)
                .collect(Collectors.joining(delimiter));
    }

    private static boolean shouldEscapeForExport(@NotNull String value)
    {
        if (value.isEmpty())
            return true;
        if (Character.isWhitespace(value.charAt(0)) || Character.isWhitespace(value.charAt(value.length()-1)))
            return true;
        return StringUtils.containsAny(value,",\"");
    }

    /// Generate one row of tab-delimited output using RFC 4180 quoting rules.
    /// Fields containing tabs, newlines, or double quotes are enclosed in double quotes,
    /// with embedded double quotes escaped by doubling.
    public static String joinValuesWithTabs4180(@NotNull List<String> values)
    {
        return values.stream()
                .map(value -> null == value ? "" : StringUtils.containsAny(value, "\t\n\r\"") ? "\"" + Strings.CS.replace(value, "\"", "\"\"") + "\"" : value)
                .collect(Collectors.joining("\t"));
    }


    static final String FIELD_ENCODED_PREFIX = "%_";

    /// Because of various bugs related encoding of INPUT.name values in multipart/formdata, we now recommend encoding
    /// all names in all forms.
    /// The choice of using encodeURI component is somewhat arbitrary, any encoding that can remove
    /// double-quote and backslash from the name would be fine.
    ///
    ///  This must be kept in sync with org.labkey.test.util.EscapeUtil#getFormFieldName
    public static String encodeFormName(String name)
    {
        final String escapeChar = "%";
        final String problemChars = "\\\"";
        final String unclean = escapeChar + problemChars;
        if (!StringUtils.containsAny(name, unclean))
            return name;
        // CONSIDER: use encode(name) for simplicity or only encode the unclean chars?
        return FIELD_ENCODED_PREFIX + encode(name);
    }


    public static String decodeFormName(@NotNull String name)
    {
        if (!name.startsWith(FIELD_ENCODED_PREFIX))
            return name;
        return decode(name.substring(FIELD_ENCODED_PREFIX.length()));
    }


    /** Use in preference to {@link MultipartHttpServletRequest#getFileMap()} */
    static public Map<String, MultipartFile> getFileMap(HttpServletRequest req)
    {
        if (!(req instanceof MultipartHttpServletRequest mpreq))
            return Collections.emptyMap();
        Map<String, MultipartFile> htmlMap = mpreq.getFileMap();
        Map<String, MultipartFile> formMap = new LinkedHashMap<>();
        htmlMap.forEach((key, value) -> formMap.put(PageFlowUtil.decodeFormName(key), value));
        return formMap;
    }

    static public MultiValueMap<String, MultipartFile> getMultiFileMap(HttpServletRequest req)
    {
        MultiValueMap<String, MultipartFile> formMap = new LinkedMultiValueMap<>();
        if (!(req instanceof MultipartHttpServletRequest mpreq))
            return formMap;
        MultiValueMap<String, MultipartFile> htmlMap = mpreq.getMultiFileMap();
        htmlMap.forEach((key, value) -> formMap.put(PageFlowUtil.decodeFormName(key), value));
        return formMap;
    }


    public static class TestCase extends Assert
    {
        @Test
        public void testFilterControlChars()
        {
            assertEquals("", filterControlChars(null));
            assertEquals("", filterControlChars(""));
            String clean = "plain text\twith\r\nwhitespace";
            assertSame(clean, filterControlChars(clean));
            assertEquals("42", filterControlChars(42));
            assertEquals("~a~b\n~", filterControlChars("\u0000a\u0007b\n\u001F"));
        }

        @Test
        public void testScriptDetection()
        {
            assertHtmlParsing("<b>No script here, friends</b>", 0, 0);
            assertHtmlParsing("<p><script>alert('script');</script></p>", 0, 1);

            // Spacing around the <script> element
            assertHtmlParsing("<p>< script>alert('script');</script></p>", 0, 0);
            assertHtmlParsing("<p>< script  >alert('script');</script></p>", 0, 0);
            assertHtmlParsing("<p><script  >alert('script');</script></p>", 0, 1);

            // Bogus tag trips error reporting, so assume there might be script
            assertHtmlParsing("<Bad.Tag><script>alert('script');</script></Bad.Tag>", 0, 1);
            assertHtmlParsing("<Bad.Tag>No script here, friends</Bad.Tag>", 0, 0);

            // Unclosed tags - not considered an error
            assertHtmlParsing("<b><script>alert('script');</script>", 0, 1);
            assertHtmlParsing("<b><script>alert('script')", 0, 1);
            assertHtmlParsing("<b>No script", 0, 0);

            // Extra closed tags - not considered an error
            assertHtmlParsing("</b><script>alert('script');</script>", 0, 1);

            assertHtmlParsing("<svg><a xlink:href=\"javascript:alert(1)\"><text>x</text></a></svg>", 0, 1);
            assertHtmlParsing("<svg><a><animate attributeName=\"href\" values=\"javascript:alert(1)\"/><text>x</text></a></svg>", 0, 1);
            assertHtmlParsing("<svg><a><animate attributeName=\"href\" values=\"https://x;javascript:alert(1)\"/><text>x</text></a></svg>", 0, 1);
            assertHtmlParsing("<svg><a><animate attributeName=\"href\" values=\"https://x; javascript:alert(1)\"/><text>x</text></a></svg>", 0, 1);
            assertHtmlParsing("<svg><a><animate attributeName=\"href\" values=\"#a;https://example.com/script/b\"/><text>x</text></a></svg>", 0, 0);
            assertHtmlParsing("<a href=\"javascr&#9;ipt:alert(1)\">x</a>", 0, 1);
            assertHtmlParsing("<a href=\"javascri&#10;pt:alert(1)\">x</a>", 0, 1);
            assertHtmlParsing("<a href=\"javas&#13;cript:alert(1)\">x</a>", 0, 1);
            assertHtmlParsing("<a href=\"javascr\tipt:alert(1)\">x</a>", 0, 1);
            assertHtmlParsing("<svg><a><set attributeName=\"href\" to=\"javascript:alert(1)\"/><text>x</text></a></svg>", 0, 1);
            // SVG's own checks apply inside <svg>, reporting what the HTML checks also catch only once
            assertHtmlParsing("<svg><a><animate attributeName=\"href\" by=\"javascript:alert(1)\"/><text>x</text></a></svg>", 0, 1);
            assertHtmlParsing("<svg><set attributeName=\"onclick\" to=\"alert(1)\"/></svg>", 0, 1);
            assertHtmlParsing("<svg><handler>alert(1)</handler></svg>", 0, 1);
            assertHtmlParsing("<svg onload=\"alert(1)\"><script>alert(1)</script></svg>", 0, 2);
            assertHtmlParsing("<p title=\"Never use javascript: links\">x</p><svg><text>javascript: links</text></svg>", 0, 0);
            assertHtmlParsing("<meta http-equiv=\"refresh\" content=\"0;url=https://example.com\"/>", 0, 1);
            assertHtmlParsing("<base href=\"https://example.com/\"/>", 0, 1);
            assertHtmlParsing("<meta http-equiv=\"Content-Type\" content=\"text/html; charset=utf-8\"/><p>Transcript: from Word</p>", 0, 0);

            // Markup that the XML and HTML parsers hide differently
            assertHtmlParsing("<![CDATA[><script>alert(1)</script>]]>", 0, 1);
            assertHtmlParsing("<![CDATA[><img src=x onerror=alert(1)>]]>", 0, 1);
            assertHtmlParsing("<xmp><p title=\"</xmp><img src=x onerror=alert(1)>\"></xmp>", 0, 2);
            assertHtmlParsing("<noscript><p title=\"</noscript><img src=x onerror=alert(1)>\"></noscript>", 0, 1);
            assertHtmlParsing("<noembed><p title=\"</noembed><img src=x onerror=alert(1)>\"></noembed>", 0, 2);
            assertHtmlParsing("<noframes><p title=\"</noframes><img src=x onerror=alert(1)>\"></noframes>", 0, 2);
            assertHtmlParsing("<select><![CDATA[><img src=x onerror=alert(1)>]]></select>", 0, 2);
            assertHtmlParsing("<p><img src=\"x\"/onerror=alert(1)></p>", 0, 1);
            assertHtmlParsing("<![CDATA[><body onload=alert(1)>]]>", 0, 1);
            assertHtmlParsing("<p><a href=\"/home/wiki-page.view?name=x\" class=\"labkey-text-link\">More info</a></p><!-- <![CDATA[ ]]> --><ul style=\"list-style-type: none;\"><li><strong>Module: </strong>Core<br/></li></ul>", 0, 0);
        }

        private void assertHtmlParsing(String html, int expectedErrors, int expectedScriptWarnings)
        {
            List<String> errors = new ArrayList<>();
            List<String> scriptWarnings = new ArrayList<>();
            PageFlowUtil.validateHtml(html, errors, scriptWarnings);
            assertEquals("Wrong number of errors", expectedErrors, errors.size());
            assertEquals("Wrong number of script warnings", expectedScriptWarnings, scriptWarnings.size());
        }

        @Test
        public void testPhone()
        {
            assertEquals("555-1212", formatPhoneNo("5551212"));
            assertEquals("(206) 555-1212", formatPhoneNo("2065551212"));
            assertEquals("(206) 555-1212", formatPhoneNo("12065551212"));
            assertEquals("(206) 555-1212", formatPhoneNo("206.555.1212"));
            assertEquals("(206) 555-1212", formatPhoneNo("1-206) 555.1212  "));
            assertEquals("(206) 555-1212", formatPhoneNo("1-206) 555.1212  "));
            assertEquals("(206) 555-1212", formatPhoneNo("1(206) 555.1212  "));
            assertEquals("(206) 555-1212", formatPhoneNo("1 (206)555.1212"));
            assertEquals("(206) 555-1212", formatPhoneNo("(206)-555.1212  "));
            assertEquals("work (206) 555-1212", formatPhoneNo("work (206)555.1212"));
            assertEquals("(206) 555-1212 x0001", formatPhoneNo("206.555.1212 x0001"));
        }

        @Test
        public void testFilter()
        {
            assertEquals("this is a test", filter("this is a test"));
            assertEquals("&lt;this is a test", filter("<this is a test"));
            assertEquals("this is a test&lt;", filter("this is a test<"));
            assertEquals("&#039;t&#039;&amp;his is a test&quot;", filter("'t'&his is a test\""));
            assertEquals("&lt;&gt;&quot;&amp;", filter("<>\"&"));
        }

        @Test
        public void testWafEncode()
        {
            var sb = new StringBuilder(0xFFFF);
            for (int ch = 0 ; ch <= 0xFFFF ; ch++)
            {
                if (ch >= 0xD800 && ch <= 0xDFFF)   // surrogate characters (emojis etc)
                    continue;
                sb.append((char)ch);
            }
            String sql = sb.toString();
            String enc = PageFlowUtil.wafEncode(sql);
            String dec = PageFlowUtil.wafDecode(enc);
            assertEquals(sql, dec);

            String uri = PageFlowUtil.encodeURIComponent(sql);
            byte[] bytes = uri.getBytes(StandardCharsets.US_ASCII);
            assert(bytes.length == uri.length());
            for (int i=0 ; i<uri.length() ; i++)
                assertEquals("failed at index " + i, uri.charAt(i), bytes[i]);
        }

        @Test
        public void testEncodeURI()
        {
            assertEquals("/hello/world?", encodeURI("/hello/world?"));
            assertEquals("/hel%20lo/wo%3Crld?", encodeURI("/hel lo/wo<rld?"));
            assertEquals("/hel%20lo/wo%3Crld?%3E", encodeURI("/hel lo/wo<rld?>"));
            assertEquals("https://labkey.org/FilesWebpart%20%20%E2%98%83-.!~()/project-begin.view",
                    encodeURI("https://labkey.org/FilesWebpart  ☃-.!~()/project-begin.view"));
        }

        @Test
        public void testEncodeURIComponent()
        {
            assertEquals("%20", encodeURIComponent(" "));
            assertEquals("%2Fhello%2Fworld%3F", encodeURIComponent("/hello/world?"));
            assertEquals("%2Fhello%2Fworld", encodeURIComponent("/hello/world"));
            assertEquals("FilesWebpart%20%20%E2%98%83-.!~()", encodeURIComponent("FilesWebpart  ☃-.!~()"));

            // Additional test cases
            assertEquals("hello", encodeURIComponent("hello"));
            assertEquals("test123", encodeURIComponent("test123"));
            assertEquals("encodeURI", encodeURIComponent("encodeURI"));

            // Strings with spaces
            assertEquals("hello%20world", encodeURIComponent("hello world"));
            assertEquals("multiple%20%20%20%20spaces", encodeURIComponent("multiple    spaces"));
            assertEquals("leading%20space%20", encodeURIComponent("leading space "));
            assertEquals("%20trailing%20space", encodeURIComponent(" trailing space"));

            // Strings with special characters
            assertEquals("hello%40world.com", encodeURIComponent("hello@world.com"));
            assertEquals("100%25%20sure", encodeURIComponent("100% sure"));
            assertEquals("some%23hash", encodeURIComponent("some#hash"));
            assertEquals("query%3Dstring", encodeURIComponent("query=string"));
            assertEquals("foo%2Fbar%2Fbaz", encodeURIComponent("foo/bar/baz"));
            assertEquals("hello%2Bworld", encodeURIComponent("hello+world"));

            // Strings with reserved characters (note: single-quote character is encoded)
            assertEquals("!%20*%20%27%20(%20)%20%3B%20%3A%20%40%20%26%20%3D%20%2B%20%24%20%2C%20%2F%20%3F%20%25%20%23%20%5B%20%5D",
                    encodeURIComponent("! * ' ( ) ; : @ & = + $ , / ? % # [ ]"));

            // URL with query parameters
            assertEquals("https%3A%2F%2Fexample.com%2Fsearch%3Fq%3DencodeURIComponent%26lang%3Den%23section",
                    encodeURIComponent("https://example.com/search?q=encodeURIComponent&lang=en#section"));

            // Strings with Unicode characters
            assertEquals("%E3%81%93%E3%82%93%E3%81%AB%E3%81%A1%E3%81%AF", encodeURIComponent("こんにちは")); // Japanese
            assertEquals("%D0%9F%D1%80%D0%B8%D0%B2%D0%B5%D1%82", encodeURIComponent("Привет")); // Russian
            assertEquals("%EC%95%88%EB%85%95%ED%95%98%EC%84%B8%EC%9A%94", encodeURIComponent("안녕하세요")); // Korean
            assertEquals("%D9%85%D8%B1%D8%AD%D8%A8%D8%A7", encodeURIComponent("مرحبا")); // Arabic
            assertEquals("%E4%BD%A0%E5%A5%BD", encodeURIComponent("你好")); // Chinese

            // Strings with mixed characters
            assertEquals("hello%2Bworld%3D42%26foo%23bar", encodeURIComponent("hello+world=42&foo#bar"));
            assertEquals("John%20%26%20Jane%27s%20%40%20party!", encodeURIComponent("John & Jane's @ party!"));
            assertEquals("some-url%2Fpath%3Fname%3Dfoo%26value%3Dbar", encodeURIComponent("some-url/path?name=foo&value=bar"));

            // Strings with emojis
            assertEquals("100%25%20complete%20%F0%9F%92%AF", encodeURIComponent("100% complete 💯"));
            assertEquals("%F0%9F%8E%89%F0%9F%8E%8A%F0%9F%9A%80%F0%9F%8C%8C%F0%9F%8E%87", encodeURIComponent("🎉🎊🚀🌌🎇"));

            // Newline and tab characters
            assertEquals("line1%0Aline2", encodeURIComponent("line1\nline2"));
            assertEquals("tab%09separated%09values", encodeURIComponent("tab\tseparated\tvalues"));

            // Hexadecimal sequences
            assertEquals("%2520%20%2523%20%252B%20%252F", encodeURIComponent("%20 %23 %2B %2F"));

            // Combination of alphanumeric, special, and Unicode characters
            assertEquals("abc123DEF456!%40%23%24%25%5E%26*()_%2B%E4%BD%A0%E5%A5%BD%E3%81%93%E3%82%93%E3%81%AB%E3%81%A1%E3%81%AF",
                    encodeURIComponent("abc123DEF456!@#$%^&*()_+你好こんにちは"));
        }

        @Test
        public void testRobot()
        {
            @SuppressWarnings("HttpUrlsUsage")
            List<String> bots = Arrays.asList(
                "Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html",
                "Mozilla/5.0 (compatible; bingbot/2.0; +http://www.bing.com/bingbot.htm)",
                "Pingdom.com_bot_version_1.4_(http://www.pingdom.com/)",
                "Googlebot-Image/1.0",
                "Mozilla/5.0 (compatible; AhrefsBot/2.0; +http://ahrefs.com/robot/)",
                "Mozilla/5.0 (compatible; YandexBot/3.0; +http://yandex.com/bots)",
                "Gigabot/3.0 (http://www.gigablast.com/spider.html)",
                "msnbot-media/1.1 (+http://search.msn.com/msnbot.htm)",
                "Mozilla/5.0 (compatible; Ezooms/1.0; ezooms.bot@gmail.com)",
                "Mozilla/5.0 (iPhone; U; CPU iPhone OS 4_1 like Mac OS X; en-us) AppleWebKit/532.9 (KHTML, like Gecko) Version/4.0.5 Mobile/8B117 Safari/6531.22.7 (compatible; Googlebot-Mobile/2.1; +http://www.google.com/bot.html)",
                "Mozilla/5.0 (compatible; MJ12bot/v1.4.0; http://www.majestic12.co.uk/bot.php?+)",
                "Mozilla/5.0 (Windows; U; Windows NT 5.1; fr; rv:1.8.1) VoilaBot BETA 1.2 (support.voilabot@orange-ftgroup.com)",
                "Mozilla/5.0 (compatible; Exabot/3.0; +http://www.exabot.com/go/robot)",
                "Yeti/1.0 (NHN Corp.; http://help.naver.com/robots/)",
                "DoCoMo/2.0 N905i(c100;TB;W24H16) (compatible; Googlebot-Mobile/2.1; +http://www.google.com/bot.html)",
                "SAMSUNG-SGH-E250/1.0 Profile/MIDP-2.0 Configuration/CLDC-1.1 UP.Browser/6.2.3.3.c.1.101 (GUI) MMP/2.0 (compatible; Googlebot-Mobile/2.1; +http://www.google.com/bot.html)",
                "Mozilla/5.0 (compatible; AhrefsBot/1.0; +http://ahrefs.com/robot/)",
                "SETOOZBOT/5.0 ( compatible; SETOOZBOT/0.30 ; http://www.setooz.com/bot.html )",
                "Mozilla/5.0 (compatible; bnf.fr_bot; +http://www.bnf.fr/fr/outils/a.dl_web_capture_robot.html)",
                "AdMedia bot",
                "Mozilla/5.0 (iPhone; CPU iPhone OS 5_0_1 like Mac OS X) (compatible; Yeti-Mobile/0.1; +http://help.naver.com/robots/)",
                "Mozilla/5.0 (compatible; Dow Jones Searchbot)");
            List<String> nots = Arrays.asList(
                "Mozilla/5.0 (Windows NT 6.1; WOW64) AppleWebKit/535.7 (KHTML, like Gecko) Chrome/16.0.912.36 Safari/535.7",
                "Mozilla/5.0 (Macintosh; Intel Mac OS X 10.6; rv:9.0a2) Gecko/20111101 Firefox/9.0a2",
                "Mozilla/5.0 (compatible; MSIE 10.0; Windows NT 6.1; WOW64; Trident/6.0)",
                "Opera/9.80 (Windows NT 6.1; U; es-ES) Presto/2.9.181 Version/12.00",
                "Mozilla/5.0 (Macintosh; U; Intel Mac OS X 10_6_8; de-at) AppleWebKit/533.21.1 (KHTML, like Gecko) Version/5.0.5 Safari/533.21.1"
            );
            for (String ua : bots)
                assertTrue(isRobotUserAgent(ua));
            for (String ua : nots)
                assertFalse(isRobotUserAgent(ua));
        }

        @Test
        public void testMakeHtmlId()
        {
            testMakeHtmlId(null);
            testMakeHtmlId("");
            testMakeHtmlId("!@#$");
            testMakeHtmlId(")(*&^%$");
            testMakeHtmlId("</html>");
            testMakeHtmlId("123@#$%");
            testMakeHtmlId("foo");
            testMakeHtmlId("!@#1!@#");
            testMakeHtmlId("ABC");
            testMakeHtmlId("!BC234");
            testMakeHtmlId("1A-34-FB-44");
        }

        private void testMakeHtmlId(@Nullable String id)
        {
            HtmlString legalId = makeHtmlId(id);
            assertTrue(id + " was converted to " + legalId + ", which is not a legal HTML ID!", isLegalId(legalId.toString()));
        }

        private boolean isLegalId(String id)
        {
            return !id.isEmpty() && Character.isLetter(id.charAt(0)) && id.replaceAll("[0-9A-Za-z\\-_:.]", "").isEmpty();
        }

        @Test
        public void testFilterURL()
        {
            String html;

            html = filter("click here http://this/is/a/test.view.", true, true);
            assertTrue(html.contains("href=\"http:"));
            assertTrue(html.contains("view</a>."));

            html = filter("click here http://this/is/a/test.view ", true, true);
            assertTrue(html.contains("href=\"http:"));
            assertTrue(html.contains("view</a>"));

            html = filter("click here http://this/is/a/test.view", true, true);
            assertTrue(html.contains("href=\"http:"));
            assertTrue(html.contains("view</a>"));
        }

        @Test
        public void testJoinValuesToString()
        {
            String expression = PageFlowUtil.joinValuesToString(List.of(), '|');
            Assert.assertEquals("", expression);

            expression = PageFlowUtil.joinValuesToString(List.of("a", "b", "c", " b  "), '|');
            Assert.assertEquals("a|b|c|b", expression);

            expression = PageFlowUtil.joinValuesToString(List.of("a", "b|B", "|C|c|"), '|');
            Assert.assertEquals("a|b\\|B|\\|C\\|c\\|", expression);

            expression = PageFlowUtil.joinValuesToString(List.of("a\\a", "b"), '|');
            Assert.assertEquals("a\\\\a|b", expression);

            expression = PageFlowUtil.joinValuesToString(List.of("a\\", "b"), '|');
            Assert.assertEquals("a\\\\|b", expression);
        }

        @Test
        public void testSplitStringToValues()
        {
            List<String> values = PageFlowUtil.splitStringToValues("", '|');
            Assert.assertEquals(new ArrayList<>(), values);

            values = PageFlowUtil.splitStringToValues("\\|C\\|c\\||a|b\\|B", '|');
            Assert.assertEquals(List.of("a", "b|B", "|C|c|"), values);

            values = PageFlowUtil.splitStringToValues("a\\\\a", '|');
            Assert.assertEquals(List.of("a\\a"), values);

            values = PageFlowUtil.splitStringToValues("a\\\\|b", '|');
            Assert.assertEquals(List.of("a\\", "b"), values);

            values = PageFlowUtil.splitStringToValues("b|a|c| b ||", '|');
            Assert.assertEquals(List.of("a", "b", "c"), values);

            values = PageFlowUtil.splitStringToValues("b|a|c| b ||", '|', true, true, false);
            Assert.assertEquals(List.of("b", "a", "c"), values);

            values = PageFlowUtil.splitStringToValues("b|a|c| b ||", '|', true, false, true);
            Assert.assertEquals(List.of("", "a", "b", "c"), values);

            values = PageFlowUtil.splitStringToValues("b|a|c| b ||", '|', false, true, true);
            Assert.assertEquals(List.of("a", "b", "b", "c"), values);

            values = PageFlowUtil.splitStringToValues("b|a|c| b ||", '|', false, false, true);
            Assert.assertEquals(List.of("", "", "a", "b", "b", "c"), values);

            values = PageFlowUtil.splitStringToValues("b|a|c| b ||", '|', false, true, false);
            Assert.assertEquals(List.of("b", "a", "c", "b"), values);

            values = PageFlowUtil.splitStringToValues("b|a|c| b ||", '|', true, false, false);
            Assert.assertEquals(List.of("b", "a", "c", ""), values);

            values = PageFlowUtil.splitStringToValues("b|a|c| b ||", '|', false, false, false);
            Assert.assertEquals(List.of("b", "a", "c", "b", "", ""), values);
        }

        @Test
        public void testJoinAndSplit()
        {
            RandomStringUtils random = RandomStringUtils.insecure();
            List<String> values = new LinkedList<>();
            for (int i = 0; i < 100; i++)
            {
                values.add(random.next(100, 'A', 'B', '\\', '|'));
            }
            assertEquals(values, splitStringToValues(joinValuesToString(values, '|'), '|', false, false, false));
        }

        @Test
        public void testGoogleSheetMultiValue()
        {
           var googleMultiChoice = """
                Option 1, Option 2, "A""quote", "B,comma", C\\backslash
                """.trim();
           var expectedList = List.of("Option 1", "Option 2", "A\"quote", "B,comma", "C\\backslash");
           var list = splitStringToValuesForImport(googleMultiChoice);
           assertEquals(expectedList.size(), list.size());
           for (int i=0 ; i<expectedList.size() ; i++)
               assertEquals(expectedList.get(i), list.get(i));
           var join = joinValuesToStringForExport(list);
           assertEquals(googleMultiChoice, join);

           // some non-canonical spacing, different quotes, and some empty values
            var googleMultiChoiceAlt = """
                Option 1   ,"Option 2"\t,, "A""quote", "B,comma",  , C\\backslash,
                """.trim();
            expectedList = List.of("Option 1", "Option 2", "", "A\"quote", "B,comma", "","C\\backslash","");
            list = splitStringToValuesForImport(googleMultiChoiceAlt);
            assertEquals(expectedList.size(), list.size());
            for (int i=0 ; i<expectedList.size() ; i++)
                assertEquals(expectedList.get(i), list.get(i));
            assertEquals(expectedList, splitStringToValuesForImport(joinValuesToStringForExport(list)));

            // should null -> null or List.of()
            assertNull(splitStringToValuesForImport(null));
            // should "" -> List.of() or List.of("")
            assertEquals(List.of(""), splitStringToValuesForImport(""));
            assertEquals(List.of("",""), splitStringToValuesForImport(","));
            assertEquals(List.of("","",""), splitStringToValuesForImport(",  ,"));

            List<List<String>> quickTests = Arrays.asList(
                    List.of(""),
                    List.of("",""),
                    List.of("","",""),
                    List.of(" A", "B ", "C D"),
                    List.of(",A", "B,", "C,D"),
                    List.of("\tA", "B\t", "C\tD"),
                    List.of("\"A", "B\"", "C\"D")
            );
            for (List<String> test : quickTests)
                assertEquals(test, splitStringToValuesForImport(joinValuesToStringForExport(test)));

            List<String> specialCharArrays = Arrays.asList(
                    "&^G'{\"И<2&)&]#~%:\uD83D\uDC7E*!안GaC;",
                    ",~-",
                    "<=0\\!41%d!By&]b",
                    "A)D'z:&",
                    "b$Dyf)D;C@",
                    "c_x-eИ",
                    "d[dF2cは=&G&1",
                    "e^\"#x"
            );

            String specialCharStr = "\"&^G'{\"\"И<2&)&]#~%:\uD83D\uDC7E*!안GaC;\", \",~-\", <=0\\!41%d!By&]b, A)D'z:&, b$Dyf)D;C@, c_x-eИ, d[dF2cは=&G&1, \"e^\"\"#x\"";

            assertEquals(specialCharStr, joinValuesToStringForExport(specialCharArrays));
            assertEquals(specialCharArrays, splitStringToValuesForImport(specialCharStr));
        }

        @Test
        public void testGoogleSheetMultiValueBad()
        {
            try
            {
                splitStringToValuesForImport("\"A\"dreck,B,C"); // unescaped "
                fail("Expected exception");
            }
            catch (ConversionException e)
            {
                // expected
            }

            try
            {
                splitStringToValuesForImport("A,\"B,C"); // unterminated "
                fail("Expected exception");
            }
            catch (ConversionException e)
            {
                // expected
            }
        }


            @Test
        public void encodePath()
        {
            assertEquals("a/b/c", PageFlowUtil.encodePath("a/b/c"));
            assertEquals("/a/b/c/", PageFlowUtil.encodePath("/a/b/c/"));
        }

        private void assertEncodeDecode(String test)
        {
            assertFalse(StringUtils.containsAny(encodeFormName(test), "\\\""));
            assertEquals(test, decodeFormName(encodeFormName(test)));
        }

        private void assertReencode(String a)
        {
            // We want to make sure there are no ambiguous encodings
            var b = encodeFormName(a);
            var c = encodeFormName(b);
            assertFalse(StringUtils.containsAny(b, "\\\""));
            assertFalse(StringUtils.containsAny(c, "\\\""));
            if (a.equals(b))
                assertEquals(a,c);
            else
                assertNotEquals(b,c);
        }

        @Test
        public void testInlineSvgBlocksScript() throws IOException
        {
            record Case(String filename, boolean sandboxed, boolean canInline) {}
            String cspHeader = ContentSecurityPolicyFilter.ContentSecurityPolicyType.Enforce.getHeaderName();
            for (Case c : List.of(
                new Case("xss.svg", true, true),
                new Case("xss.html", true, true),
                new Case("xss.xml", true, false),
                new Case("xss.xsl", true, false),
                new Case("image.png", true, true),
                new Case("doc.pdf", false, true),
                new Case("unknown.zzz", true, false)))
            {
                for (boolean asAttachment : new boolean[]{false, true})
                {
                    MockHttpServletResponse response = new MockHttpServletResponse();
                    streamFileBytes(response, c.filename(), new byte[0], asAttachment);
                    String label = c.filename() + (asAttachment ? " as attachment" : " inline");
                    assertEquals(label, "nosniff", response.getHeader(AuthFilter.X_CONTENT_TYPE_OPTIONS_HEADER_NAME));
                    assertEquals(label, c.sandboxed(), response.getHeaders(cspHeader).contains(ResponseHelper.FILE_SANDBOX_POLICY));
                    assertEquals(label, !asAttachment && c.canInline(), Strings.CI.startsWith(response.getHeader("Content-Disposition"), "inline"));
                }
            }
        }

        @Test
        public void testPrepareResponseForFileNoSandbox()
        {
            MockHttpServletResponse response = new MockHttpServletResponse();
            prepareResponseForFileNoSandbox(response, Collections.emptyMap(), "report.html", false);
            assertEquals("nosniff", response.getHeader(AuthFilter.X_CONTENT_TYPE_OPTIONS_HEADER_NAME));
            assertFalse(response.getHeaders(ContentSecurityPolicyFilter.ContentSecurityPolicyType.Enforce.getHeaderName()).contains(ResponseHelper.FILE_SANDBOX_POLICY));
        }

        private static final String SVG_OPEN = "<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:xlink=\"http://www.w3.org/1999/xlink\">";
        private static final String SVG_TYPE = MimeMap.MimeType.SVG.getContentType();

        private static List<String> svgScript(String body)
        {
            return findScriptInFile(SVG_TYPE, (SVG_OPEN + body + "</svg>").getBytes(StringUtilsLabKey.DEFAULT_CHARSET));
        }

        @Test
        public void testIsScriptCheckedType()
        {
            for (String type : List.of("text/html", "TEXT/HTML; charset=UTF-8", "image/svg+xml"))
                assertTrue(type, isScriptCheckedType(type));
            // Script-capable, but never served inline
            for (String type : List.of("text/xml", "application/xml", "application/xhtml+xml", "application/rss+xml", "text/x-server-parsed-html"))
                assertFalse(type, isScriptCheckedType(type));
            for (String type : List.of("", "text/plain", "image/png", "application/pdf", "application/json"))
                assertFalse(type, isScriptCheckedType(type));
            assertFalse(isScriptCheckedType(null));
            assertEquals(SVG_TYPE, getContentTypeFor("drawing.SVG"));
            // Served without Content-Encoding, so a browser can't render it
            assertFalse(MimeMap.canInline(getContentTypeFor("drawing.svgz")));
        }

        @Test
        public void testFindScriptInHtmlFile()
        {
            String html = MimeMap.MimeType.HTML.getContentType();
            byte[] bad = "<html><body><p onclick=\"alert(1)\">x</p><script>alert(1)</script></body></html>".getBytes(StringUtilsLabKey.DEFAULT_CHARSET);
            assertFalse(findScriptInFile(html, bad).isEmpty());
            byte[] good = "<html><body><p>Hello</p></body></html>".getBytes(StringUtilsLabKey.DEFAULT_CHARSET);
            assertEquals(List.of(), findScriptInFile(html, good));
            assertEquals(List.of(), findScriptInFile(html, ArrayUtils.addAll(ByteOrderMark.UTF_8.getBytes(), good)));

            String script = "<html><body><script>alert(1)</script></body></html>";
            // U+011B encodes as 1B 01 in UTF-16LE, which mustn't read as an escape
            String safe = "<html><body><p>\u011B</p></body></html>";
            for (ByteOrderMark bom : List.of(ByteOrderMark.UTF_16LE, ByteOrderMark.UTF_16BE))
            {
                Charset charset = Charset.forName(bom.getCharsetName());
                assertFalse(bom.getCharsetName(), findScriptInFile(html, ArrayUtils.addAll(bom.getBytes(), script.getBytes(charset))).isEmpty());
                assertEquals(bom.getCharsetName(), List.of(), findScriptInFile(html, ArrayUtils.addAll(bom.getBytes(), safe.getBytes(charset))));
            }
            // Browsers ignore UTF-32 BOMs, so a UTF-32LE BOM decodes as UTF-16LE
            byte[] utf32LeBom = ArrayUtils.addAll(ByteOrderMark.UTF_32LE.getBytes(), script.getBytes(StandardCharsets.UTF_16LE));
            assertFalse("UTF-32LE BOM", findScriptInFile(html, utf32LeBom).isEmpty());
            // In ISO-2022-JP the "<!--" is two JIS characters, so a browser runs the script that a UTF-8 decode sees inside a comment
            String iso2022 = "<html><head><meta charset=\"iso-2022-jp\"></head><body>\u001B$B<!--\u001B(B<script>alert(1)</script></body></html>";
            assertFalse("ISO-2022-JP", findScriptInFile(html, iso2022.getBytes(StandardCharsets.US_ASCII)).isEmpty());
        }

        @Test
        public void testFindScriptInMaliciousSvg()
        {
            List<String> bodies = List.of(
                "<script>alert(1)</script>",
                "<s:script xmlns:s=\"http://www.w3.org/2000/svg\">alert(1)</s:script>",
                "<rect onload=\"alert(1)\"/>",
                "<animate onbegin=\"alert(1)\" attributeName=\"x\" dur=\"1s\"/>",
                "<a xlink:href=\"javascript:alert(1)\"><text>x</text></a>",
                "<a href=\"java&#x09;script:alert(1)\"><text>x</text></a>",
                "<a><animate attributeName=\"href\" values=\"#;javascript:alert(1)\"/><text>x</text></a>",
                "<set attributeName=\"onclick\" to=\"alert(1)\"/>",
                "<foreignObject><body xmlns=\"http://www.w3.org/1999/xhtml\"><script>alert(1)</script></body></foreignObject>",
                "<foreignObject><iframe xmlns=\"http://www.w3.org/1999/xhtml\" src=\"https://example.com\"/></foreignObject>"
            );
            for (String body : bodies)
                assertFalse(body, svgScript(body).isEmpty());

            String entity = "<?xml version=\"1.0\"?><!DOCTYPE svg [<!ENTITY j \"javascript:\">]>" + SVG_OPEN + "<a href=\"&j;alert(1)\"/></svg>";
            assertFalse(entity, findScriptInFile(SVG_TYPE, entity.getBytes(StringUtilsLabKey.DEFAULT_CHARSET)).isEmpty());

            String xslt = "<?xml-stylesheet type=\"text/xsl\" href=\"x.xsl\"?>" + SVG_OPEN + "</svg>";
            assertFalse(xslt, findScriptInFile(SVG_TYPE, xslt.getBytes(StringUtilsLabKey.DEFAULT_CHARSET)).isEmpty());

            assertFalse("gzipped SVG doesn't parse", findScriptInFile(SVG_TYPE, Compress.compressGzip(SVG_OPEN + "<script>alert(1)</script></svg>")).isEmpty());

            // Stays small enough to be harmless if the limits regress
            String entityBomb = "<!DOCTYPE svg [<!ENTITY a \"" + "A".repeat(10_000) + "\">]>" + SVG_OPEN + "<text>" + "&a;".repeat(200) + "</text></svg>";
            assertFalse("entity expansion", findScriptInFile(SVG_TYPE, entityBomb.getBytes(StringUtilsLabKey.DEFAULT_CHARSET)).isEmpty());
            assertFalse("malformed", findScriptInFile(SVG_TYPE, "<svg><script>alert(1)</svg>".getBytes(StringUtilsLabKey.DEFAULT_CHARSET)).isEmpty());
        }

        @Test
        public void testFindScriptInBenignSvg()
        {
            String inkscape = """
                <?xml version="1.0" encoding="UTF-8" standalone="no"?>
                <svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink"
                     xmlns:sodipodi="http://sodipodi.sourceforge.net/DTD/sodipodi-0.dtd"
                     xmlns:inkscape="http://www.inkscape.org/namespaces/inkscape" width="10" height="10">
                  <sodipodi:namedview id="base" inkscape:zoom="1"/>
                  <defs><style>.a{fill:#f00}</style><linearGradient id="g"><stop offset="0"/></linearGradient></defs>
                  <a href="https://www.labkey.org"><rect class="a" opacity="0.5" width="5" height="5"/></a>
                  <use xlink:href="#g"/>
                  <animate attributeName="opacity" values="0;1" dur="1s"/>
                </svg>
                """;
            assertEquals(List.of(), findScriptInFile(SVG_TYPE, inkscape.getBytes(StringUtilsLabKey.DEFAULT_CHARSET)));

            // Illustrator: external DTD (must not be fetched) and internal entities
            String illustrator = """
                <?xml version="1.0" encoding="utf-8"?>
                <!DOCTYPE svg PUBLIC "-//W3C//DTD SVG 1.1//EN" "http://www.w3.org/Graphics/SVG/1.1/DTD/svg11.dtd" [
                  <!ENTITY ns_svg "http://www.w3.org/2000/svg">
                ]>
                <svg version="1.1" xmlns="&ns_svg;"><style type="text/css">.st0{fill:none;}</style><path class="st0" d="M0 0L1 1"/></svg>
                """;
            assertEquals(List.of(), findScriptInFile(SVG_TYPE, illustrator.getBytes(StringUtilsLabKey.DEFAULT_CHARSET)));
        }

        @Test
        public void testFormNameEncoding()
        {
            assertEncodeDecode("test");
            assertEncodeDecode("a/b/c");
            assertEncodeDecode("a'b.c");
            assertEncodeDecode("%");
            assertEncodeDecode("\"");
            assertEncodeDecode("\"\"");
            assertEncodeDecode("%22");
            assertEncodeDecode("%22%22");
            assertEncodeDecode("%22\"");
            assertEncodeDecode("\"22");

            assertReencode("test");
            assertReencode("a/b/c");
            assertReencode("a'b.c");
            assertReencode("%");
            assertReencode("\"");
            assertReencode("\"\"");
            assertReencode("%22");
            assertReencode("%22%22");
            assertReencode("%22\"");
            assertReencode("\"22");
        }
    }

    /**
     * Returns a specified <code>UrlProvider</code> interface implementation, for use
     * in writing URLs implemented in other modules.
     *
     * @param inter interface extending UrlProvider
     * @return an implementation of the interface
     * @throws IllegalArgumentException if the provider is not available. Use urlProviderOptional() if you're OK with it not being present
     */
    @NotNull
    static public <P extends UrlProvider> P urlProvider(Class<P> inter)
    {
        P result = urlProviderOptional(inter);
        if (result == null)
        {
            throw new IllegalArgumentException("No provider registered for " + inter.getName());
        }
        return result;
    }

    /**
     * Returns a specified <code>UrlProvider</code> interface implementation, for use
     * in writing URLs implemented in other modules.
     *
     * @param inter interface extending UrlProvider
     * @return an implementation of the interface.
     */
    @Nullable
    static public <P extends UrlProvider> P urlProviderOptional(Class<P> inter)
    {
        return UrlProviderService.getInstance().getUrlProvider(inter);
    }

    /**
     * Returns a specified <code>UrlProvider</code> interface implementation, for use
     * in writing URLs implemented in other modules. If the user passes true for the checkForOverrides param,
     * we will create and return a UrlProviderOverrideHandler which will take into account any module registered
     * overrides to the given interface. If module overrides exist, they will be checked first for non-null results
     * when a given method of the interface is invoked before falling back to the default implementation.
     *
     * @param inter interface extending UrlProvider
     * @param checkForOverrides true to check for module overrides to this interface
     * @return an implementation of the interface.
     */
    @NotNull
    static public <P extends UrlProvider> P urlProvider(Class<P> inter, boolean checkForOverrides)
    {
        if (checkForOverrides)
        {
            P impl = urlProvider(inter);
            ClassLoader cl = inter.getClassLoader();
            return (P) Proxy.newProxyInstance(cl, new Class[]{inter}, new UrlProviderOverrideHandler(inter, impl));
        }

        return urlProvider(inter);
    }

    /**
     * CONSOLIDATE ALL .lastFilter handling
     */
    public static void saveLastFilter(ViewContext context, ActionURL url, String scope)
    {
        boolean lastFilter = BaseColumnInfo.booleanFromString(url.getParameter(scope + DataRegion.LAST_FILTER_PARAM));
        if (lastFilter)
            return;
        ActionURL clone = url.clone();

        // Don't store offset. It's especially bad because there may not be that many rows the next time you
        // get to a URL that uses the .lastFilter
        for (String paramName : clone.getParameterMap().keySet())
        {
            if (paramName.endsWith("." + QueryParam.offset))
                clone.deleteParameter(paramName);
        }

        // CONSIDER: Should we pass through only selected params that don't contain "."?  They are not usually dataregion related.
        // We know pageId should not be persisted (Issue 45617)
        clone.deleteParameter("pageId");
        clone.deleteParameter(scope + DataRegion.LAST_FILTER_PARAM);

        clone.setReadOnly();

        HttpSession session = context.getRequest().getSession(false);
        // We should already have a session at this point, but check anyway - see bug #7761
        if (session != null)
        {
            try
            {
                session.setAttribute(url.getPath() + "#" + scope + DataRegion.LAST_FILTER_PARAM, clone);
            }
            catch (IllegalStateException ignored)
            {
                // Session may have been invalidated elsewhere, but there's no way to check
            }
        }
    }

    public static ActionURL getLastFilter(ViewContext context, ActionURL url)
    {
        ActionURL ret = (ActionURL) context.getSession().getAttribute(url.getPath() + "#" + DataRegion.LAST_FILTER_PARAM);
        return ret != null ? ret.clone() : url.clone();
    }

    public static ActionURL addLastFilterParameter(ActionURL url)
    {
        return url.addParameter(DataRegion.LAST_FILTER_PARAM, "true");
    }


    public static ActionURL addLastFilterParameter(ActionURL url, String scope)
    {
        return url.addParameter(scope + DataRegion.LAST_FILTER_PARAM, "true");
    }
    public static JSONObject getModuleClientContext(ContainerUser context, @Nullable LinkedHashSet<ClientDependency> resources)
    {
        JSONObject ret = new JSONObject();

        // Don't call getPageContextJson() implementations until all modules have started, #33401
        if (ModuleLoader.getInstance().isStartupComplete())
        {
            Container c = context.getContainer();
            User u = context.getUser();
            Set<Module> modules = new HashSet<>();

            if (resources != null)
            {
                for (ClientDependency cd : resources)
                {
                    modules.addAll(cd.getRequiredModuleContexts(c));
                }
            }

            modules.addAll(c.getActiveModules(u));

            for (Module m : modules)
            {
                ret.put(m.getName().toLowerCase(), m.getPageContextJson(context));
            }
        }

        return ret;
    }

    public static void getJavaScriptFiles(Container c, LinkedHashSet<ClientDependency> dependencies, LinkedHashSet<String> includes, LinkedHashSet<String> implicitIncludes)
    {
        for (ClientDependency r : dependencies)
        {
            HttpServletRequest request = HttpView.currentRequest();
            boolean debugScriptMode = null != request && Boolean.parseBoolean(request.getParameter("debugScripts"));

            if (AppProps.getInstance().isDevMode() || debugScriptMode)
            {
                includes.addAll(r.getJsPaths(c, true));
                implicitIncludes.addAll(r.getJsPaths(c, true));
            }
            else
            {
                includes.addAll(r.getJsPaths(c, false));
                //include both production and devmode scripts for requiresScript()
                implicitIncludes.addAll(r.getJsPaths(c, true));
                implicitIncludes.addAll(r.getJsPaths(c, false));
            }
        }
    }

    public static HtmlString getDataRegionHtmlForPropertyObjects(Map<String, Object> propValueMap)
    {
        Map<String, String> stringValMap = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : propValueMap.entrySet())
            stringValMap.put(entry.getKey(), null==entry.getValue() ? "" : entry.getValue().toString());
        return getDataRegionHtmlForPropertyValues(stringValMap);
    }

    public static HtmlString getDataRegionHtmlForPropertyValues(Map<String, String> propValueMap)
    {
        StringBuilder sb = new StringBuilder();
        final AtomicInteger rowCount = new AtomicInteger();
        DOM.TABLE(cl("labkey-data-region-legacy","labkey-show-borders"),
                TR(TD(cl("labkey-column-header"),"Property"),TD(cl("labkey-column-header"),"Value")),
                propValueMap.entrySet().stream().map(entry ->
                    TR(cl(rowCount.getAndIncrement() % 2 == 0, "labkey-alternate-row", "labkey-row"),
                        TD(at(valign,"top"),entry.getKey()),
                        TD(at(valign,"top"),entry.getValue())))
        ).appendTo(sb);
        return HtmlString.unsafe(sb.toString());
    }

    /**
     * Convert String containing HTML into a Document, add nonces to all {@code <script>} tags, and turn the Document
     * back into a String.
     */
    public static String addScriptNonces(String html)
    {
        Document doc = JSoupUtil.convertHtmlToDocument(StringUtils.trimToEmpty(html), false, new LinkedList<>());
        String ret = "";
        if (doc != null)
        {
            if (addScriptNonces(doc) > 0)
            {
                try
                {
                    ret = convertNodeToHtml(doc);
                }
                catch (TransformerException | IOException e)
                {
                    throw new RuntimeException(e);
                }
            }
            else
            {
                // If there are no script tags, just return the passed in HTML
                ret = html;
            }
        }

        return ret;
    }

    /*
     * Add nonce attribute to <script> tags in the Document.
     * We don't require the <%=scriptNonce%> syntax (as with module HTML view), because we already parsed the page.
     * ModuleHtmlView does not parse the page and does a raw regexp substitution.
     */
    public static int addScriptNonces(Document doc)
    {
        NodeList nl = doc.getElementsByTagName("script");

        if (nl.getLength() > 0)
        {
            // If rendering outside a request (e.g., search crawler), substitute blank
            String nonce = HttpView.hasCurrentView() ? HttpView.currentPageConfig().getScriptNonce().toString() : "";

            for (int i = 0, length = nl.getLength(); i < length; i++)
            {
                Element script = (Element) nl.item(i);
                script.setAttribute("nonce", nonce);
            }
        }

        return nl.getLength();
    }

    public static class AppUrls
    {
        protected static ActionURL appendFrag(ActionURL url, String... appURLParts)
        {
            if (url == null)
                return null;

            String s = url.getFragment();
            String fragment = (s == null ? "" : s) + "/" + String.join("/", appURLParts);
            return (ActionURL) url.setFragment(fragment);
        }

        protected static ActionURL app(Container container, boolean includeDefault)
        {
            return getAppURL(container, includeDefault);
        }

        public static ActionURL getAppURL(Container container, boolean includeDefault)
        {
            ProductMenuProvider menuProvider = ProductRegistry.get().getPrimaryProductMenuForContainer(container);
            if (menuProvider != null)
                return menuProvider.getAppURL(container);

            return includeDefault ? new ActionURL() : null;
        }

        public static String getAppName(Container container)
        {
            ProductMenuProvider product = ProductRegistry.get().getPrimaryProductMenuForContainer(container);
            if (product != null)
                return product.getProductName();

            return "";
        }
    }
}
