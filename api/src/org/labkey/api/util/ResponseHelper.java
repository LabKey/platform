/*
 * Copyright (c) 2018-2026 LabKey Corporation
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


// place to centralize some common usages

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.lang3.StringUtils;
import org.jetbrains.annotations.NotNull;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.collections.CaseInsensitiveHashSet;
import org.labkey.api.collections.CaseInsensitiveLinkedHashMap;
import org.labkey.api.security.AuthFilter;
import org.labkey.filters.ContentSecurityPolicyFilter;
import org.springframework.http.ContentDisposition;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringTokenizer;
import java.util.function.Consumer;

import static jakarta.servlet.http.HttpServletResponse.SC_NOT_MODIFIED;

public class ResponseHelper
{
    public enum ContentDispositionType
    {
        attachment("attachment")
        {
            @Override
            final ContentDisposition.Builder builder()
            {
                return ContentDisposition.attachment();
            }
        },
        inline("inline")
        {
            @Override
            final ContentDisposition.Builder builder()
            {
                return ContentDisposition.inline();
            }
        },
        formData("form-data")
        {
            @Override
            final ContentDisposition.Builder builder()
            {
                return ContentDisposition.formData();
            }
        };

        final String _type;

        ContentDispositionType(String type)
        {
            this._type = type;
        }

        abstract ContentDisposition.Builder builder();

        public String toHeaderValue()
        {
            return _type;
        }
        public String toHeaderValue(@NotNull String filename)
        {
            // filename should not have any path components "/", and should look like a legal filename
            String safeName = FileUtil.makeLegalName(Path.parse(filename).getName());
            return builder().filename(safeName, StandardCharsets.UTF_8).build().toString();
        }
    }


    /** Headers describing a response body, cleared by {@link #resetContent} */
    public static final Set<String> CONTENT_HEADERS = Set.of("Content-Type", "Content-Disposition", "Content-Length", "Content-Encoding", "Content-Range", "ETag", "Last-Modified");
    /** Pass to {@link #resetContent(HttpServletResponse, List)} when the caller sets its own caching */
    public static final List<String> CACHE_HEADERS = List.of("Cache-Control", "Pragma", "Expires");

    /**
     * Use instead of {@link HttpServletResponse#reset()} before writing new content or an error: discards the body,
     * status, and {@link #CONTENT_HEADERS}, but keeps every other header, including cookies and the security headers
     * set by filters.
     */
    public static void resetContent(HttpServletResponse response)
    {
        resetContent(response, List.of());
    }

    /** Like {@link #resetContent(HttpServletResponse)}, but also clears {@code alsoClear}, e.g. cache headers the caller replaces */
    public static void resetContent(HttpServletResponse response, List<String> alsoClear)
    {
        CaseInsensitiveHashSet headersToClear = new CaseInsensitiveHashSet(CONTENT_HEADERS);
        headersToClear.addAll(alsoClear);
        reset(response, headersToClear);
    }

    /** Use instead of {@link HttpServletResponse#reset()} to rewrite a body of the same type: like {@link #resetContent(HttpServletResponse)}, but keeps Content-Type */
    public static void resetBody(HttpServletResponse response)
    {
        reset(response, bodyHeaders());
    }

    private static Set<String> bodyHeaders()
    {
        CaseInsensitiveHashSet headers = new CaseInsensitiveHashSet(CONTENT_HEADERS);
        headers.remove("Content-Type");
        return headers;
    }

    // reset() rather than resetBuffer(), which leaves getOutputStream() throwing after an earlier getWriter()
    private static void reset(HttpServletResponse response, Set<String> headersToClear)
    {
        // The file sandbox belongs to the Content-Type being cleared, so it must not carry over to an error page
        boolean dropFileSandbox = headersToClear.contains("Content-Type");
        String cspHeader = ContentSecurityPolicyFilter.ContentSecurityPolicyType.Enforce.getHeaderName();
        Map<String, List<String>> kept = new CaseInsensitiveLinkedHashMap<>();
        for (String name : response.getHeaderNames())
        {
            if (!headersToClear.contains(name) && !kept.containsKey(name))
            {
                Collection<String> values = response.getHeaders(name);
                if (dropFileSandbox && cspHeader.equalsIgnoreCase(name))
                    values = values.stream().filter(value -> !FILE_SANDBOX_POLICY.equals(value)).toList();
                kept.put(name, List.copyOf(values));
            }
        }
        //noinspection ServletResponseReset
        response.reset();
        kept.forEach((name, values) -> values.forEach(value -> response.addHeader(name, value)));
    }

    public static void setNoCache(HttpServletResponse response)
    {
        response.setHeader("Expires", "Sun, 01 Jan 2000 00:00:00 GMT");
        // facebook uses  private, no-cache, no-store, must-revalidate
        // google uses    no-cache, no-store, max-age=0, must-revalidate
        // amazon uses    no-cache, no-store
        response.setHeader("Cache-Control", "private, no-cache, no-store, max-age=0, must-revalidate");
        response.setHeader("Pragma", "no-cache");
    }

    // NOTE: this is actually weaker than setNoCache(), but does allow browser caching, use setNoCache() unless you have a reason
    // NOTE: see Bug 5610 & 6179 for one such reason
    public static void setPrivate(HttpServletResponse response)
    {
        response.setHeader("Expires", "");
        response.setHeader("Cache-Control", "private");
        response.setHeader("Pragma", "private");
        response.addHeader("Vary", "Cookie");
    }

    public static void setPrivate(HttpServletResponse response, Duration duration)
    {
        response.setDateHeader("Expires", HeartBeat.currentTimeMillis() + duration.toMillis());
        response.setHeader("Cache-Control", "private, max-age=" + duration.toSeconds());
        response.setHeader("Pragma", "private");
        response.addHeader("Vary", "Cookie");
    }

    public static void setPrivate(HttpServletResponse response, int days)
    {
        setPrivate(response, Duration.ofDays(days));
    }

    // NOTE: this is actually weaker than NoCache, but does allow browser caching
    public static void setPublic(HttpServletResponse response)
    {
        response.setHeader("Expires", "");
        response.setHeader("Cache-Control", "public");
        if (null != response.getHeader("Pragma"))
            response.setHeader("Pragma", "");
    }

    public static void setPublicStatic(HttpServletResponse response, Duration duration)
    {
        response.setDateHeader("Expires", HeartBeat.currentTimeMillis() + duration.toMillis());
        response.setHeader("Cache-Control", "public, max-age=" + duration.toSeconds());
        if (null != response.getHeader("Pragma"))
            response.setHeader("Pragma", "");
    }

    public static void setPublicStatic(HttpServletResponse response, int days)
    {
        setPublicStatic(response, Duration.ofDays(days));
    }

    public static void setContentDisposition(HttpServletResponse response, String type)
    {
        type = type.toLowerCase();
        for (var e : ContentDispositionType.values())
        {
            if (e._type.equals(type))
            {
                response.setHeader("Content-Disposition", e._type);
                return;
            }
        }
        throw new IllegalStateException("unexpected value for Content-Disposition: " + type);
    }

    public static void setContentDisposition(HttpServletResponse response, ContentDisposition disposition)
    {
        response.setHeader("Content-Disposition", disposition.toString());
    }

    public static void setContentDisposition(HttpServletResponse response, ContentDispositionType type)
    {
        response.setHeader("Content-Disposition", type.toHeaderValue());
    }

    public static void setContentDisposition(HttpServletResponse response, ContentDispositionType type, @NotNull String filename)
    {
        response.setHeader("Content-Disposition", type.toHeaderValue(filename));
    }

    // Without allow-scripts nothing runs; allow-same-origin keeps the session cookie on relative resources; allow-downloads lets links to other files download
    public static final String FILE_SANDBOX_POLICY = "sandbox allow-same-origin allow-downloads";

    /**
     * GH Issue 1972: keep script in a user-supplied file (SVG, HTML, XML) from running in this origin when the browser
     * opens it directly. Call after the content type is final and before the body is written.
     */
    public static void setFileSecurityHeaders(HttpServletResponse response)
    {
        setFileSecurityHeaders(response, true);
    }

    /** @param sandbox false only for content no user can supply or replace, or when an admin has opted out */
    public static void setFileSecurityHeaders(HttpServletResponse response, boolean sandbox)
    {
        response.setHeader(AuthFilter.X_CONTENT_TYPE_OPTIONS_HEADER_NAME, "nosniff");
        if (!sandbox)
            return;
        // Browser PDF viewers won't render in a sandboxed document, and PDF script can't reach the page origin
        String baseType = StringUtils.substringBefore(StringUtils.trimToEmpty(response.getContentType()), ";").trim();
        if (!MimeMap.MimeType.PDF.getContentType().equalsIgnoreCase(baseType))
            response.addHeader(ContentSecurityPolicyFilter.ContentSecurityPolicyType.Enforce.getHeaderName(), FILE_SANDBOX_POLICY);
    }

    /**
     * Check if the conditions specified in the optional If headers are
     * satisfied.
     *
     * @param request   The servlet request we are processing
     * @param response  The servlet response we are creating
     * @return boolean true if the resource meets all the specified conditions,
     *         and false if any of the conditions is not satisfied, in which case
     *         request processing is stopped
     */
    public static boolean checkIfHeaders(HttpServletRequest request,
                                         HttpServletResponse response,
                                         String eTag, long lastModified)
        throws IOException
    {
        return checkIfMatch(request, response, eTag)
                && checkIfModifiedSince(request, response, eTag, lastModified)
                && checkIfNoneMatch(request, response, eTag)
                && checkIfUnmodifiedSince(request, response, lastModified);
    }

    /**
     * Check if the if-match condition is satisfied.
     *
     *
     * @return boolean true if the resource meets the specified condition,
     *         and false if the condition is not satisfied, in which case request
     *         processing is stopped
     */
    private static boolean checkIfMatch(HttpServletRequest request, HttpServletResponse response, String eTag) throws IOException
    {
        String headerValue = request.getHeader("If-Match");
        if (headerValue != null)
        {
            if (headerValue.indexOf('*') == -1)
            {
                StringTokenizer commaTokenizer = new StringTokenizer
                        (headerValue, ",");
                boolean conditionSatisfied = false;

                while (!conditionSatisfied && commaTokenizer.hasMoreTokens())
                {
                    String currentToken = commaTokenizer.nextToken();
                    if (currentToken.trim().equals(eTag))
                        conditionSatisfied = true;
                }

                // If none of the given ETags match, 412 Precondition failed is
                // sent back
                if (!conditionSatisfied)
                {
                    response.sendError(HttpServletResponse.SC_PRECONDITION_FAILED);
                    return false;
                }
            }
        }
        return true;
    }


    /**
     * Check if the if-modified-since condition is satisfied.
     *
     * @return boolean true if the resource meets the specified condition,
     *         and false if the condition is not satisfied, in which case request
     *         processing is stopped
     */
    private static boolean checkIfModifiedSince(HttpServletRequest request, HttpServletResponse response, String eTag, long lastModified)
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
                        response.setStatus(SC_NOT_MODIFIED);
                        response.addHeader("ETag", eTag);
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


    /**
     * Check if the if-none-match condition is satisfied.
     *
     * @return boolean true if the resource meets the specified condition,
     *         and false if the condition is not satisfied, in which case request
     *         processing is stopped
     */
    private static boolean checkIfNoneMatch(HttpServletRequest request, HttpServletResponse response, String eTag) throws IOException
    {
        String headerValue = request.getHeader("If-None-Match");
        if (headerValue != null)
        {
            boolean conditionSatisfied = false;

            if (!headerValue.equals("*"))
            {
                StringTokenizer commaTokenizer = new StringTokenizer(headerValue, ",");
                while (!conditionSatisfied && commaTokenizer.hasMoreTokens())
                {
                    String currentToken = commaTokenizer.nextToken();
                    if (currentToken.trim().equals(eTag))
                        conditionSatisfied = true;
                }
            }
            else
            {
                conditionSatisfied = true;
            }

            if (conditionSatisfied)
            {
                // For GET and HEAD, we should respond with
                // 304 Not Modified.
                // For every other method, 412 Precondition Failed is sent
                // back.
                String method = request.getMethod();
                if (("GET".equals(method)) || ("HEAD".equals(method)))
                {
                    response.setStatus(HttpServletResponse.SC_NOT_MODIFIED);
                    response.setHeader("ETag", eTag);
                    return false;
                }
                response.sendError(HttpServletResponse.SC_PRECONDITION_FAILED);
                return false;
            }
        }
        return true;
    }


    /**
     * Check if the if-unmodified-since condition is satisfied.
     *
     * @return boolean true if the resource meets the specified condition,
     *         and false if the condition is not satisfied, in which case request
     *         processing is stopped
     */
    private static boolean checkIfUnmodifiedSince(HttpServletRequest request, HttpServletResponse response, long lastModified) throws IOException
    {
        try
        {
            long headerValue = request.getDateHeader("If-Unmodified-Since");
            if (headerValue != -1)
            {
                if (lastModified >= (headerValue + 1000))   // UNDONE: why the +1000???
                {
                    // The entity has not been modified since the date
                    // specified by the client. This is not an error case.
                    response.sendError(HttpServletResponse.SC_PRECONDITION_FAILED);
                    return false;
                }
            }
        }
        catch (IllegalArgumentException illegalArgument)
        {
            return true;
        }
        return true;
    }

    public static class TestCase extends Assert
    {
        private static final String CSP = ContentSecurityPolicyFilter.ContentSecurityPolicyType.Enforce.getHeaderName();
        private static final String VARY = "Vary";
        private static final String ROBOTS = "X-Robots-Tag";

        private record Case(String description, Consumer<HttpServletResponse> reset, Set<String> cleared) {}

        private static MockHttpServletResponse populate() throws IOException
        {
            MockHttpServletResponse response = new MockHttpServletResponse();
            response.setHeader(CSP, "default-src 'self'");
            response.addCookie(new Cookie("X-LABKEY-CSRF", "token"));
            response.addCookie(new Cookie("JSESSIONID", "session"));
            response.addHeader(VARY, "Cookie");
            response.addHeader(VARY, "Accept-Encoding");
            response.setHeader(ROBOTS, "noindex");
            setNoCache(response);
            response.setContentType("text/html;charset=UTF-8");
            setContentDisposition(response, ContentDispositionType.attachment, "stale.txt");
            response.setContentLength(5);
            response.setHeader("ETag", "stale");
            response.setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
            response.getWriter().write("stale");
            return response;
        }

        @Test
        public void testReset() throws IOException
        {
            Set<String> contentAndCache = new CaseInsensitiveHashSet(CONTENT_HEADERS);
            contentAndCache.addAll(CACHE_HEADERS);

            for (Case c : List.of(
                new Case("resetContent", ResponseHelper::resetContent, new CaseInsensitiveHashSet(CONTENT_HEADERS)),
                new Case("resetContent with lower-case cache headers", r -> resetContent(r, CACHE_HEADERS.stream().map(String::toLowerCase).toList()), contentAndCache),
                new Case("resetBody", ResponseHelper::resetBody, bodyHeaders())))
            {
                MockHttpServletResponse response = populate();
                Map<String, List<String>> before = new CaseInsensitiveLinkedHashMap<>();
                response.getHeaderNames().forEach(name -> before.put(name, response.getHeaders(name)));

                c.reset().accept(response);

                assertEquals(c.description(), HttpServletResponse.SC_OK, response.getStatus());
                assertEquals(c.description(), 0, response.getContentAsByteArray().length);
                before.forEach((name, values) -> {
                    if (c.cleared().contains(name))
                        assertNull(c.description() + ": " + name, response.getHeader(name));
                    else
                        assertEquals(c.description() + ": " + name, values, response.getHeaders(name));
                });
            }
        }

        @Test
        public void testResetDropsFileSandbox()
        {
            MockHttpServletResponse response = sandboxedFileResponse();
            resetContent(response);
            assertEquals(List.of("default-src 'self'"), response.getHeaders(CSP));

            // resetBody keeps the Content-Type, so the body it rewrites still needs the sandbox
            response = sandboxedFileResponse();
            resetBody(response);
            assertEquals(List.of("default-src 'self'", FILE_SANDBOX_POLICY), response.getHeaders(CSP));
        }

        private static MockHttpServletResponse sandboxedFileResponse()
        {
            MockHttpServletResponse response = new MockHttpServletResponse();
            response.setHeader(CSP, "default-src 'self'");
            response.setContentType("text/html");
            setFileSecurityHeaders(response);
            assertEquals(List.of("default-src 'self'", FILE_SANDBOX_POLICY), response.getHeaders(CSP));
            return response;
        }

        @Test
        public void testResetBodyKeepsCharset() throws IOException
        {
            MockHttpServletResponse response = populate();
            resetBody(response);
            assertEquals("text/html;charset=UTF-8", response.getContentType());
            assertEquals("UTF-8", response.getCharacterEncoding());
        }
    }
}
