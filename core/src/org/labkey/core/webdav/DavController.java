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

/* This code derived from tomcat WebdavServet */

package org.labkey.core.webdav;

import com.google.errorprone.annotations.MustBeClosed;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import jakarta.servlet.http.HttpSession;
import jakarta.servlet.http.Part;
import org.apache.commons.beanutils.ConversionException;
import org.apache.commons.collections4.IteratorUtils;
import org.apache.commons.io.FileUtils;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.commons.lang3.time.FastDateFormat;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONWriter;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.labkey.api.action.ApiUsageException;
import org.labkey.api.action.BaseViewAction;
import org.labkey.api.action.HasViewContext;
import org.labkey.api.action.IgnoresAllocationTracking;
import org.labkey.api.action.PermissionCheckableAction;
import org.labkey.api.action.ReadOnlyApiAction;
import org.labkey.api.action.SpringActionController;
import org.labkey.api.attachments.SpringAttachmentFile;
import org.labkey.api.cache.Cache;
import org.labkey.api.cache.CacheManager;
import org.labkey.api.cloud.CloudStoreService;
import org.labkey.api.collections.ConcurrentHashSet;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.ConvertHelper;
import org.labkey.api.data.Sort;
import org.labkey.api.exp.api.DataType;
import org.labkey.api.exp.api.ExpData;
import org.labkey.api.exp.api.ExpProtocol;
import org.labkey.api.exp.api.ExpRun;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.files.FileContentService;
import org.labkey.api.module.ModuleLoader;
import org.labkey.api.pipeline.PipeRoot;
import org.labkey.api.pipeline.PipelineService;
import org.labkey.api.premium.AntiVirusService;
import org.labkey.api.premium.PremiumService;
import org.labkey.api.query.ValidationException;
import org.labkey.api.resource.Resource;
import org.labkey.api.search.SearchService;
import org.labkey.api.security.Group;
import org.labkey.api.security.LoginUrls;
import org.labkey.api.security.MutableSecurityPolicy;
import org.labkey.api.security.RequiresNoPermission;
import org.labkey.api.security.RequiresPermission;
import org.labkey.api.security.SecurityManager;
import org.labkey.api.security.SecurityPolicyManager;
import org.labkey.api.security.User;
import org.labkey.api.security.UserManager;
import org.labkey.api.security.permissions.AbstractContainerScopingTest;
import org.labkey.api.security.permissions.AdminPermission;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.security.roles.AuthorRole;
import org.labkey.api.security.roles.EditorRole;
import org.labkey.api.security.roles.ReaderRole;
import org.labkey.api.settings.AppProps;
import org.labkey.api.settings.LookAndFeelProperties;
import org.labkey.api.settings.OptionalFeatureService;
import org.labkey.api.settings.WriteableAppProps;
import org.labkey.api.test.TestWhen;
import org.labkey.api.util.CSRFException;
import org.labkey.api.util.CSRFUtil;
import org.labkey.api.util.ConfigurationException;
import org.labkey.api.util.DateUtil;
import org.labkey.api.util.ErrorRenderer;
import org.labkey.api.util.ExceptionUtil;
import org.labkey.api.util.FileStream;
import org.labkey.api.util.FileUtil;
import org.labkey.api.util.GUID;
import org.labkey.api.util.HeartBeat;
import org.labkey.api.util.HttpUtil;
import org.labkey.api.util.MemTracker;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.Pair;
import org.labkey.api.util.Path;
import org.labkey.api.util.ResponseHelper;
import org.labkey.api.util.ShutdownListener;
import org.labkey.api.util.StringUtilsLabKey;
import org.labkey.api.util.URIUtil;
import org.labkey.api.util.URLHelper;
import org.labkey.api.util.XmlBeansUtil;
import org.labkey.api.util.logging.LogHelper;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.DefaultModelAndView;
import org.labkey.api.view.JspView;
import org.labkey.api.view.NavTree;
import org.labkey.api.view.RedirectException;
import org.labkey.api.view.ViewBackgroundInfo;
import org.labkey.api.view.ViewContext;
import org.labkey.api.view.ViewServlet;
import org.labkey.api.view.WebPartView;
import org.labkey.api.view.template.PageConfig;
import org.labkey.api.webdav.CaseSensitiveDavPath;
import org.labkey.api.webdav.DavException;
import org.labkey.api.webdav.DavPath;
import org.labkey.api.webdav.DirectRequest;
import org.labkey.api.webdav.WebdavResolver;
import org.labkey.api.webdav.WebdavResolverImpl;
import org.labkey.api.webdav.WebdavResource;
import org.labkey.api.webdav.WebdavService;
import org.labkey.api.webdav.WebdavStatus;
import org.labkey.core.view.template.bootstrap.AppTemplate;
import org.labkey.core.view.template.bootstrap.PrintTemplate;
import org.labkey.core.webdav.apache.XMLWriter;
import org.labkey.vfs.FileLike;
import org.springframework.beans.MutablePropertyValues;
import org.springframework.beans.PropertyValues;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.validation.BindException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.multipart.support.StandardServletMultipartResolver;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.Controller;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.ParserConfigurationException;
import java.io.BufferedInputStream;
import java.io.BufferedWriter;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.FilterWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.RandomAccessFile;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.SocketException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.WritableByteChannel;
import java.nio.file.Files;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.StringTokenizer;
import java.util.TimeZone;
import java.util.Vector;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.labkey.api.action.ApiJsonWriter.CONTENT_TYPE_JSON;
import static org.labkey.api.files.FileContentService.UPLOADED_FILE;


/**
 * Derived from Tomcat's WebdavServlet
 */
public class DavController extends SpringActionController
{
    private static final Logger _log = LogHelper.getLogger(DavController.class, "WebDAV request handling");
    private static final DefaultActionResolver _actionResolver = new DefaultActionResolver(DavController.class);

    public static final String name = "_dav_";
    // RFC 2046 Section 5.1.1: boundary characters are limited to bchars
    public static final String mimeSeparation = "labkey_mime_" + GUID.makeHash() + "_separator";
    public static final String CONTENT_TYPE_HTML = "text/html";

    static boolean _readOnly = false;
    static boolean _locking = true;
    static boolean _requiresLogin = false;
    static boolean _overwriteCollection = true; // must be true to pass litmus

    WebdavResponse _webdavresponse;
    WebdavResolver _webdavresolver;
    WebdavResolver _userresolver;


    protected Controller resolveHTMLActionName(Controller actionController, String actionName)
    {
        return null;
    }


    HttpServletRequest getRequest()
    {
        return getViewContext().getRequest();
    }

    WebdavResponse getResponse()
    {
        return _webdavresponse;
    }

    void setResolver(WebdavResolver resolver)
    {
        _webdavresolver = resolver;
        _requiresLogin = resolver.requiresLogin();
    }

    void setUserResolver(WebdavResolver resolver)
    {
        _userresolver = resolver;
    }
    
    WebdavResolver getResolver()
    {
        return _webdavresolver;
    }

    // clients that support following redirects when getting a resource
    boolean supportsGetRedirect()
    {
        return HttpUtil.isBrowser(getRequest());
    }


    URLHelper getURL()
    {
        return (URLHelper)getRequest().getAttribute(ViewServlet.ORIGINAL_URL_URLHELPER);
    }


    ActionURL getLoginURL()
    {
        return urlProvider(LoginUrls.class).getLoginURL(getContainer(), getURL());
    }


    public DavController()
    {
        setActionResolver(_actionResolver);
    }


    @Override
    public ModelAndView handleRequest(HttpServletRequest request, HttpServletResponse response)
    {
        response.setCharacterEncoding("UTF-8");
        _webdavresponse = new WebdavResponse(response);

        MultipartHttpServletRequest multipartRequest = null;

        try
        {
            String contentType = request.getContentType();
            if (null != contentType && contentType.startsWith("multipart"))
            {
                try
                {
                    multipartRequest = new StandardServletMultipartResolver().resolveMultipart(request);
                    request = multipartRequest;
                }
                catch (MultipartException x)
                {
                    _webdavresponse.sendError(ExceptionUtil.isClientRequestFailure(x) ? WebdavStatus.SC_BAD_REQUEST : WebdavStatus.SC_INTERNAL_SERVER_ERROR, x);
                    return null;
                }
            }

            ViewContext context = getViewContext();
            context.setRequest(request);
            context.setResponse(response);

            String method = getViewContext().getActionURL().getAction();
            Controller action = resolveAction(method.toLowerCase());

            if (null == action)
            {
                _webdavresponse.sendError(WebdavStatus.SC_METHOD_NOT_ALLOWED);
                return null;
            }

            String skipProfiling;
            try
            {
                skipProfiling = request.getParameter("skip-profiling");
            }
            catch (IllegalStateException x)
            {
                if (!ExceptionUtil.isInvalidParameterException(x))
                    throw x;
                ExceptionUtil.handleException(request, response, x, null, false);
                return null;
            }

            Class<? extends Controller> actionClass = action.getClass();
            if (actionClass.isAnnotationPresent(IgnoresAllocationTracking.class) || "true".equals(skipProfiling))
            {
                MemTracker.get().ignore();
            }

            try
            {
                if (action instanceof HasViewContext)
                    ((HasViewContext) action).setViewContext(context);
                action.handleRequest(request, response);
            }
            catch (RedirectException ex)
            {
                ExceptionUtil.unsafeRedirect(response, ex.getURL());
            }
            catch (Exception ex)
            {
                _webdavresponse.sendError(WebdavStatus.SC_INTERNAL_SERVER_ERROR, ex);
            }
        }
        finally
        {
            if (multipartRequest != null)
            {
                // Be sure that temp files are deleted. This typically is handled via garbage collection
                // but there is no guarantee that it will actually run in a timely fashion, or ever depending
                // on how the server is shut down
                try
                {
                    for (Part part : request.getParts())
                    {
                        part.delete();
                    }
                }
                catch (IOException | ServletException ignored) {}
            }
        }
        for (Map.Entry<Closeable, Throwable> e : closables.entrySet())
        {
            Closeable c = e.getKey();
            Throwable t = e.getValue();
            _log.warn("{} not closed", c.getClass().getName(), t);
        }
        return null;
    }


    @Override
    public PageConfig defaultPageConfig()
    {
        PageConfig config = super.defaultPageConfig();
        config.setTemplate(PageConfig.Template.None);
        return config;
    }

    private class WebdavResponse extends HttpServletResponseWrapper
    {
        private WebdavStatus _status = null;
        private boolean _sendError = false;

        WebdavResponse(HttpServletResponse response)
        {
            super(response);
        }

        @Override
        public HttpServletResponse getResponse()
        {
            return (HttpServletResponse)super.getResponse();
        }

        @Override
        public void sendError(int code)
        {
            sendError(WebdavStatus.fromCode(code));
        }

        @Override
        public void sendError(int sc, String msg)
        {
            sendError(WebdavStatus.fromCode(sc), msg);
        }

        @Override
        public void setStatus(int code)
        {
            setStatus(WebdavStatus.fromCode(code));
        }

        WebdavStatus sendError(WebdavStatus status)
        {
            return sendError(status, status.message);
        }

        WebdavStatus sendError(WebdavStatus status, Exception x)
        {
            if (status.code >= HttpServletResponse.SC_INTERNAL_SERVER_ERROR)
                ExceptionUtil.logExceptionToMothership(getRequest(), x);
            else
                _log.debug("{} response", status.code, x);
            if (x instanceof ConfigurationException)
            {
                // These exceptions are skipped in the logExceptionToMothership() call. They're useful to log here
                _log.error("Unexpected exception, likely caused by server configuration problems", x);
            }
            String message = x.getMessage() != null ? x.getMessage() : status.message;
            if (x instanceof ConfigurationException)
                message += "\nThis may be a server configuration problem.  Contact the site administrator.";
            return sendError(status, message);
        }

        WebdavStatus sendError(WebdavStatus status, Path path)
        {
            return sendError(status, String.valueOf(path));
        }

        WebdavStatus sendError(WebdavStatus status, String message)
        {
            assert !_sendError;
            try
            {
                if (null == StringUtils.trimToNull(message))
                {
                    super.sendError(status.code);
                }
                else
                {
                    String accept = StringUtils.join(getRequest().getHeader("Accept"), "," , getRequest().getParameter("Accept"));
                    if (CONTENT_TYPE_JSON.equals(getRequest().getHeader("Content-Type")) ||
                            accept.contains(CONTENT_TYPE_JSON))
                    {
                        JSONObject o = new JSONObject();
                        o.put("success", false);
                        o.put("status", status.code);
                        o.put("exception", message);
                        // if this is a multi-part post, it's probably really a background ext form, respond in an ext compatible way
                        if (!"XMLHttpRequest".equals(getRequest().getHeader("X-Requested-With")) &&
                                isPost() &&
                                getRequest() instanceof MultipartHttpServletRequest)
                        {
                            super.setHeader("Content-Type", "text/html");
                            super.getWriter().write("<html><body><textarea>" + o + "</textarea></body></html>");
                        }
                        else
                        {
                            super.setHeader("Content-Type", CONTENT_TYPE_JSON);
                            super.getWriter().write(o.toString());
                            super.setStatus(HttpServletResponse.SC_OK);
                        }
                    }
                    else if (CONTENT_TYPE_HTML.equals(getRequest().getHeader("Content-Type)")) ||
                            accept.contains(CONTENT_TYPE_HTML))
                    {
                        try
                        {
                            ExceptionUtil.renderErrorView(getViewContext(), new PageConfig(getRequest()), ErrorRenderer.ErrorType.notFound, status.code, message, null, false, false );
                            return WebdavStatus.fromCode(status.code);
                        }
                        catch (Exception e)
                        {
                            _log.debug("Failed to render the error page.", e);
                            super.sendError(status.code, message);
                        }
                    }
                    else
                    {
                        super.sendError(status.code, message);
                    }
                }
                _status = status;
                _sendError = true;
            }
            catch (Exception x)
            {
                ExceptionUtil.logExceptionToMothership(getRequest(), x);
            }
            return _status;
        }

        WebdavStatus setStatus(WebdavStatus status)
        {
            assert _status == null || (200 <= _status.code && _status.code < 300);
            try
            {
                super.setStatus(status.code);
            }
            catch (Exception x)
            {
                ExceptionUtil.logExceptionToMothership(getRequest(), x);
            }
            _status = status;
            return status;
        }

        @Override
        public int getStatus()
        {
            if (_status != null)
                return _status.code;

            return HttpServletResponse.SC_OK;
        }

        WebdavStatus getWebdavStatus()
        {
            return _status;
        }

        void setPublicStatic(int days)
        {
            ResponseHelper.setPublicStatic(this.getResponse(), days);
        }

        void setContentEncoding(String value)
        {
            super.setHeader("Content-Encoding", value);
            super.addHeader("Vary", "Accept-Encoding");
        }

        void setCacheForUserOnly()
        {
            ResponseHelper.setPrivate(this.getResponse());
        }

        @Override
        public void setContentType(String contentType)
        {
            super.setContentType(contentType);
        }

        void setContentLength(long contentLength)
        {
            if (contentLength < Integer.MAX_VALUE)
            {
                super.setContentLength((int)contentLength);
            }
            else
            {
                // Set the content-length as String to be able to use a long
                super.setHeader("content-length", "" + contentLength);
            }
        }

        void setContentRange(long fileLength)
        {
            super.addHeader("Content-Range", "bytes */" + fileLength);
        }

        void addContentRange(Range range)
        {
            super.addHeader("Content-Range", "bytes "+ range.start + "-" + range.end + "/" + range.length);
        }


        void setEntityTag(String etag)
        {
            super.setHeader("ETag", etag);
        }

        void setLastModified(long d)
        {
            super.setHeader("Last-Modified", getHttpDateFormat(d));
        }

        void addLockToken(String lockToken)
        {
            super.addHeader("Lock-Token", "<" + LOCK_TOKEN_SCHEME + lockToken + ">");
        }

        void setMethodsAllowed(CharSequence methods)
        {
            super.addHeader("Allow", methods.toString());
        }

        void addOptionsHeaders()
        {
            super.addHeader("DAV", "1,2");
            super.addHeader("MS-Author-Via", "DAV");
        }

        void setRealm(String realm)
        {
            super.setHeader("WWW-Authenticate", "Basic realm=\"" + realm  + "\"");
        }

        StringBuilder sbLogResponse = new StringBuilder();

        @Override
        public PrintWriter getWriter() throws IOException
        {
            PrintWriter responseWriter = super.getWriter();
            assert track(responseWriter);

            if (!_log.isDebugEnabled())
                return responseWriter;

            PrintWriter p = new PrintWriter(new FilterWriter(responseWriter)
            {
                @Override
                public void write(int c) throws IOException
                {
                    super.write(c);
                    sbLogResponse.append(c);
                }

                @Override
                public void write(String str, int off, int len) throws IOException
                {
                    super.write(str, off, len);
                    sbLogResponse.append(str, off, len);
                }

                @Override
                public void write(char @NotNull [] cbuf) throws IOException
                {
                    super.write(cbuf);
                    sbLogResponse.append(cbuf);
                }

                @Override
                public void write(@NotNull String str) throws IOException
                {
                    write(str, 0, str.length());
                }

                @Override
                public void write(char[] cbuf, int off, int len) throws IOException
                {
                    super.write(cbuf,off,len);
                    sbLogResponse.append(cbuf,off,len);
                }

                @Override
                public void close() throws IOException
                {
                    super.close();
                    assert untrack(out);
                }
            });
            assert track(p);
            return p;
        }
    }


    @RequiresNoPermission
    private abstract class DavAction extends PermissionCheckableAction
    {
        final String method;
        final boolean allowDuringUpgrade;

        protected DavAction(String method)
        {
            this.method = method;
            this.allowDuringUpgrade = false;
        }

        protected DavAction(String method, boolean allow)
        {
            this.method = method;
            this.allowDuringUpgrade = allow;
        }

        @Override
        public ModelAndView handleRequest(@NotNull HttpServletRequest request, @NotNull HttpServletResponse response)
        {
            clearLastError();

            long start=0;
            if (_log.isEnabled(Level.DEBUG))
            {
                long modified = getRequest().getDateHeader("If-Modified-Since");
                boolean isBasicAuthentication = SecurityManager.isBasicAuthentication(getRequest());
                String username = getUser().getName();
                String auth = username + (isBasicAuthentication ? ":basic" : !getUser().isGuest() ? ":session" : "");
                _log.debug(">>>> {} {} ({}) {}", request.getMethod(), getResourcePath(), auth, modified == -1 ? "" : "   (If-Modified-Since:" + DateUtil.toISO(modified) + ")");
                if (1==0) // verbose
                {
                    IteratorUtils.asIterator(request.getHeaderNames()).forEachRemaining(name -> _log.debug("{}: {}", name, request.getHeader(name)));
                }
                start = System.currentTimeMillis();
            }

            try
            {
                try
                {
                    if (!allowDuringUpgrade && (ModuleLoader.getInstance().isUpgradeRequired() || !ModuleLoader.getInstance().isStartupComplete()))
                    {
                        throw new DavException(WebdavStatus.SC_SERVICE_UNAVAILABLE, "Server has not completed startup.");
                    }

                    if (_requiresLogin && getUser().isGuest())
                        throw new UnauthorizedException(resolvePath());

                    checkIfHeader();

//                    _log.info("DoMethod " + method + " " + getResourcePath());    // TODO TEMP logging
                    WebdavStatus ret = doMethod();
                    assert null != ret || getResponse().getWebdavStatus() != null;
                    if (null != ret && 200 <= ret.code && ret.code < 300)
                        getResponse().setStatus(ret);
                }
                catch (SocketException ex)
                {
                    return null; // ignore
                }
                catch (IOException ex)
                {
                    if (ExceptionUtil.isClientAbortException(ex))
                        return null; // ignore
                    DavException dex = new DavException(ex);
                    getResponse().sendError(dex.getStatus(), dex.getMessage());
                    ExceptionUtil.logExceptionToMothership(request, ex);
                }
                catch (CloudStoreService.ServiceException ex)
                {
                    throw new DavException(WebdavStatus.SC_SERVICE_UNAVAILABLE, ex.getMessage(), ex.getCause());
                }
            }
            catch (UnauthorizedException uex)
            {
                setLastError(uex);
                WebdavResource resource = uex.getResource();
                Path resourcePath = uex.getResourcePath();
                if (!getUser().isGuest())
                {
                    getResponse().sendError(WebdavStatus.SC_FORBIDDEN, resourcePath);
                }
                else if ("GET".equals(method) && HttpUtil.isBrowser(getRequest()))
                {
                    ExceptionUtil.unsafeRedirect(getResponse(), getLoginURL().getLocalURIString());
                }
                else
                {
                    if (!HttpUtil.isBrowser(getRequest()))
                    {
                        getResponse().setRealm(LookAndFeelProperties.getInstance(ContainerManager.getRoot()).getDescription());
                    }
                    getResponse().sendError(WebdavStatus.SC_UNAUTHORIZED, resourcePath);
                }
            }
            catch (ConfigurationException ex)
            {
                getResponse().sendError(WebdavStatus.SC_INTERNAL_SERVER_ERROR, ex);
            }
            catch (DavException dex)
            {
                setLastError(dex);
                if (dex.getStatus().equals(WebdavStatus.SC_NOT_FOUND))
                {
                    SearchService.get().notFound((URLHelper)getRequest().getAttribute(ViewServlet.ORIGINAL_URL_URLHELPER));
                }
                getResponse().sendError(dex.getStatus(), dex.getMessage());

                if (dex.getStatus() != null && dex.getStatus().code == HttpServletResponse.SC_INTERNAL_SERVER_ERROR)
                {
                    ExceptionUtil.logExceptionToMothership(request, dex);
                }
            }

            if (_log.isDebugEnabled())
            {
                if (!getResponse().sbLogResponse.isEmpty())
                    _log.debug(getResponse().sbLogResponse);
                WebdavStatus status = getResponse().getWebdavStatus();
                _log.debug("<<<< {} {} {}", status != null ? status.code : 0, null != status ? status.message : "", DateUtil.formatDuration(System.currentTimeMillis() - start));
            }

            return null;
        }

        WebdavStatus doMethod() throws DavException, IOException, RedirectException
        {
            WebdavResource resource = resolvePath();
            if (null != resource)
            {
                StringBuilder methodsAllowed = determineMethodsAllowed(resource);
                getResponse().setMethodsAllowed(methodsAllowed);
            }
            WebdavStatus ret = WebdavStatus.SC_METHOD_NOT_ALLOWED;
            getResponse().setStatus(ret);
            return ret;
        }

        protected Pair<Integer, Boolean> getDepthParameter(int defaultDepth, int maxDepth, boolean defaultListRoot)
        {
            String depthStr = getRequest().getHeader("Depth");
            if (null == depthStr)
                depthStr = getRequest().getParameter("depth");
            if (null == depthStr)
                return new Pair<>(defaultDepth, defaultListRoot);
            int depth = defaultDepth;
            boolean noroot = depthStr.endsWith(",noroot");
            if (noroot)
                depthStr = depthStr.substring(0,depthStr.length()-",noroot".length());
            try
            {
                depth = Math.min(maxDepth, Math.max(0,Integer.parseInt(depthStr.trim())));
            }
            catch (NumberFormatException ignored) {}
            return new Pair<>(depth, depth>0 && noroot);
        }
    }


    @RequiresNoPermission
    public class GetAction extends DavAction
    {
        public GetAction()
        {
            super("GET", true);
        }

        protected GetAction(String method)
        {
            super(method, true);
        }

        @Override
        public final WebdavStatus doMethod() throws DavException, IOException
        {
            try
            {
                WebdavStatus status = _doMethod();
                return status;
            }
            catch (DavException x)
            {
                // last ditch effort to find matching container on GET, e.g. /labkey/home/ --> /labkey/home/project-begin.view
                // might be a little cleaner to register a javax.servlet.Filter
                if (x.getStatus() != WebdavStatus.SC_NOT_FOUND || !"GET".equals(method))
                    throw x;
                Container c = ContainerManager.resolveContainerPathAlias(getResourcePath().toString());
                if (null == c)
                    throw x;
                // NOTE: AppProps.getInstance().getSiteWelcomePageUrlString() is handled before we even get here.  See WebdavServlet.
                if (c.isRoot())
                    throw new RedirectException(AppProps.getInstance().getHomePageActionURL());
                throw new RedirectException(c.getStartURL(getUser()));
            }
        }

        protected WebdavStatus _doMethod() throws DavException, IOException
        {
            WebdavResource resource = resolvePath();
            if (null == resource || resource instanceof WebdavResolverImpl.UnboundResource)
                return notFound();
            if (resource.isCollection() && !allowHtmlListing(getResourcePath()))
            {
                WebdavResource welcome = welcomePage(getResourcePath());
                if (null == welcome || !welcome.isFile())
                    return notFound(resource.getPath());
                resource = welcome;
            }
            if (!(resource.isCollection() ? resource.canList(getUser(), true) : resource.canRead(getUser(), true)))
                return unauthorized(resource);
            if (!resource.exists())
                return notFound(resource.getPath());

            // http://www.ietf.org/rfc/rfc4709.txt
            if (resource.isCollection())
                return serveCollection(resource, !"HEAD".equals(method));
            else
                return serveResource(resource, !"HEAD".equals(method));
        }
    }

    @RequiresNoPermission
    public class Md5sumAction extends GetAction
    {
        public Md5sumAction()
        {
            super("MD5SUM");
        }

        @Override
        protected WebdavStatus _doMethod() throws DavException, IOException
        {
            WebdavResource resource = resolvePath();
            if (null == resource || resource instanceof WebdavResolverImpl.UnboundResource)
                return notFound();
            if (!resource.exists())
                return notFound(resource.getPath());

            if (resource.isCollection() && !resource.canList(getUser(), true) || !resource.canRead(getUser(), true))
                return unauthorized(resource);

            Collection<? extends WebdavResource> resources;
            if (resource.isCollection())
                resources = resource.list();
            else
                resources = Collections.singletonList(resource);

            getResponse().setContentType("text/plain");
            Writer out = getResponse().getWriter();
            for (WebdavResource r : resources)
            {
                try
                {
                    // CONSIDER: replace with json response with file name
                    if (r.isFile())
                        out.write(r.getMD5(getUser()) + " *" + r.getName() + "\n");
                }
                catch (Exception x)
                {
                    out.write("ERROR: " + r.getName() + ": " + x.getMessage() + "\n");
                }
            }
            out.flush();
            return WebdavStatus.SC_OK;
        }
    }

    @RequiresPermission(ReadPermission.class)
    public class ZipAction extends DavAction
    {
        public static final String PARAM_ZIPNAME = "zipName";
        public static final String PARAM_DEPTH = "depth";

        public ZipAction()
        {
            super("ZIP");
        }

        @Override
        WebdavStatus doMethod() throws DavException, IOException, RedirectException
        {
            User user = getUser();
            WebdavResource resource = resolvePath();
            if (null == resource)
                return notFound();

            //check for zipName parameter
            HttpServletRequest request = getViewContext().getRequest();
            String zipName = request.getParameter(PARAM_ZIPNAME);
            if (null == zipName)
            {
                Resource namingResource = resource;
                while (namingResource != null && namingResource.getName().startsWith("@"))
                {
                    namingResource = namingResource.parent();
                }
                if (namingResource != null)
                {
                    zipName = namingResource.getName() + " files";
                }
                else
                {
                    zipName = "Files";
                }
            }

            int depth = 1;
            try
            {
                depth = Integer.parseInt(request.getParameter(PARAM_DEPTH));
            }
            catch (NumberFormatException ignore) {}

            Set<String> includeNames = null;
            if (request.getParameterValues("file") != null)
            {
                includeNames = new HashSet<>(Arrays.asList(request.getParameterValues("file")));
            }

            //-1 means infinite (...well, as deep as max int)
            if (-1 == depth)
                depth = Integer.MAX_VALUE;

            HttpServletResponse response = getViewContext().getResponse();
            ResponseHelper.resetContent(response);
            response.setContentType("application/zip");
            ResponseHelper.setContentDisposition(response, ResponseHelper.ContentDispositionType.attachment, zipName + ".zip");

            try (ZipOutputStream out = new ZipOutputStream(response.getOutputStream()))
            {
                addResource(resource, out, user, resource, depth, includeNames);
            }
            return WebdavStatus.SC_OK;
        }

        /** @param includeNames if non-null, the set of children to include in the zip. If null, all are included */
        private void addResource(WebdavResource resource, ZipOutputStream out, User user, WebdavResource rootResource, int depth, Set<String> includeNames)
                throws IOException, DavException
        {
            if (!resource.canRead(user, true))
                return;

            if (resource.isCollection())
            {
                if (depth > 0)
                {
                    for (WebdavResource child : resource.list())
                    {
                        if (includeNames == null || includeNames.contains(child.getName()))
                        {
                            addResource(child, out, user, rootResource, depth - 1, null);
                        }
                    }
                }
            }
            else
            {
                String entryName = rootResource.getPath().equals(resource.getPath())
                        ? resource.getName()
                        : rootResource.getPath().relativize(resource.getPath()).toString();

                ZipEntry entry = new ZipEntry(entryName);
                out.putNextEntry(entry);

                try (InputStream in = getResourceInputStream(resource, user))
                {
                    FileUtil.copyData(in, out);
                }
            }
        }
    }


    @RequiresNoPermission
    public class HeadAction extends GetAction
    {
        public HeadAction()
        {
            super("HEAD");
        }

        @Override
        protected WebdavStatus _doMethod() throws DavException, IOException
        {
            // CYBERDUCK uses head to probe permissions
            checkRequireLogin(resolvePath());
            return super._doMethod();
        }
    }


    private class MountAction extends DavAction
    {
        public MountAction()
        {
            super("--MOUNT--"); // make spring happy?  why do I need a zero-constructor arg
        }

        public MountAction(String method)
        {
            super(method);
        }

        @Override
        protected WebdavStatus doMethod() throws DavException, IOException
        {
            WebdavResource resource = resolvePath();
            if (null == resource || !resource.exists())
                return notFound();
            if (resource.isFile())
                resource = (WebdavResource)resource.parent();
            if (!resource.canList(getUser(), true))
                return unauthorized(resource);

            String root = resolvePath("/").getHref(getViewContext());
            if (!root.endsWith("/")) root += "/";
            String path = resource.getHref(getViewContext());
            if (!path.endsWith("/")) path += "/";
            String open = path.substring(root.length());
            URLHelper url;
            try
            {
                url = new URLHelper(path);
            }
            catch (URISyntaxException x)
            {
                throw new RuntimeException(x);
            }

            if (method.equals("DAVMOUNT"))
            {

                StringBuilder sb = new StringBuilder();
                sb.append("<dm:mount xmlns:dm=\"http://purl.org/NET/webdav/mount\">\n");
                sb.append("  <dm:url>").append(PageFlowUtil.filter(root)).append("</dm:url>\n");
                if (!open.isEmpty())
                    sb.append("  <dm:open>").append(PageFlowUtil.filter(open)).append("</dm:open>\n");
                sb.append("</dm:mount>\n");

                getResponse().setContentType("application/davmount+xml");
                ResponseHelper.setContentDisposition(getResponse(), ResponseHelper.ContentDispositionType.attachment, resource.getName() + ".davmount");
                Writer w = getResponse().getWriter();
                w.write(sb.toString());
                close(w, "response writer");
            }
            else if (method.equals("CYBERDUCK"))
            {
                String sb = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                        "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n" +
                        "<plist version=\"1.0\">\n" +
                        "<dict>\n" +
                        "<key>Hostname</key>\n" +
                        "<string>" + PageFlowUtil.filter(AppProps.getInstance().getServerName()) + "</string>\n" +
                        "<key>Nickname</key>\n" +
                        "<string>" + PageFlowUtil.filter(LookAndFeelProperties.getInstance(ContainerManager.getRoot()).getShortName()) + "</string>\n" +
                        "<key>Path</key>\n" +
                        "<string>" + url.getEncodedLocalURIString().replace("%40", "@") + "</string>\n" +
                        "<key>Port</key>\n" +
                        "<string>" + AppProps.getInstance().getServerPort() + "</string>\n" +
                        "<key>Protocol</key>\n" +
                        "<string>" + (AppProps.getInstance().isSSLRequired() ? "davs" : "dav") + "</string>\n" +
                        "<key>Username</key>\n" +
                        "<string>" + PageFlowUtil.filter(getUser().isGuest() ? getUser().getName() : getUser().getEmail()) + "</string>\n" +
                        "</dict>\n" +
                        "</plist>\n";

                getResponse().setContentType("application/x-cyberduck+xml");
                ResponseHelper.setContentDisposition(getResponse(), ResponseHelper.ContentDispositionType.attachment, resource.getName() + ".duck");
                Writer w = getResponse().getWriter();
                w.write(sb);
                close(w, "response writer");
            }

            return WebdavStatus.SC_OK;
        }
    }


    @RequiresNoPermission
    public class DavmountAction extends MountAction
    {
        public DavmountAction()
        {
            super("DAVMOUNT");
        }
    }

    public class CyberduckAction extends MountAction
    {
        public CyberduckAction()
        {
            super("CYBERDUCK");
        }
    }





    @RequiresNoPermission
    public class PostAction extends PutAction
    {
        public PostAction()
        {
            super("POST");
        }

        @Override
        public WebdavStatus doMethod() throws DavException, IOException, RedirectException
        {
            if (PremiumService.get().isFileUploadDisabled())
                return WebdavStatus.SC_METHOD_NOT_ALLOWED;

            try
            {
                CSRFUtil.validate(getRequest(), getResponse());
            }
            catch (CSRFException ex)
            {
                throw new UnauthorizedException(null, ex.getMessage());
            }

            WebdavResource resource = resolvePath();
            if (null == resource)
                return notFound();

            Boolean createIntermediates = getBooleanParameter("createIntermediates");
            if (!resource.exists() && Boolean.TRUE != createIntermediates)
                return notFound();

            // Assume resource is a collection if we are creating intermediates
            boolean isCollection = resource.isCollection() || Boolean.TRUE == createIntermediates;

            if (isCollection)
            {
                String filename = getFilenameParameter();
                FileStream stream;
                
                if (getRequest() instanceof MultipartHttpServletRequest multipartRequest)
                {
                    var fileMap = PageFlowUtil.getFileMap(multipartRequest);
                    if (fileMap.size() > 1)
                        return WebdavStatus.SC_NOT_IMPLEMENTED;
                    if (fileMap.isEmpty())
                        return WebdavStatus.SC_METHOD_NOT_ALLOWED;

                    Map.Entry<String, MultipartFile> entry = fileMap.entrySet().iterator().next();
                    MultipartFile file = entry.getValue();
                    if (null == filename)
                    {
                        filename = file.getOriginalFilename();
                    }
                    stream = new SpringAttachmentFile(file);
                }
                else
                {
                    // CONSIDER: enforce ContentType=text/plain?
                    String content = Objects.toString(getRequest().getParameter("content"),"");
                    stream = new FileStream.ByteArrayFileStream(content.getBytes(StringUtilsLabKey.DEFAULT_CHARSET));
                }

                if (StringUtils.isEmpty(filename) || filename.contains("/"))
                    return WebdavStatus.SC_METHOD_NOT_ALLOWED;
                WebdavResource dest = resource.find(Path.toPathPart(filename));
                if (null == dest)
                    return WebdavStatus.SC_METHOD_NOT_ALLOWED;

                setFileStream(stream, dest.getName());

                setResource(dest);
                WebdavStatus status = super.doMethod();

                // if _returnUrl then redirect, else respond as if PROPFIND
                String returnUrl = getRequest().getParameter(ActionURL.Param.returnUrl.name());
                if (null != StringUtils.trimToNull(returnUrl))
                {
                    try
                    {
                        URLHelper url = new URLHelper(returnUrl + (returnUrl.indexOf('?')==-1 ? '?' : '&') + "status=" + status);
                        throw new RedirectException(url);
                    }
                    catch (URISyntaxException e)
                    {
                        throw new RuntimeException(e);
                    }
                }

                if (status == WebdavStatus.SC_CREATED)
                {
                    if (!resource.isCollection())                           // If we added a directory as parent, we need to re-resolve
                        resource = resolvePath(true);
                    WebdavResource newDest = resource.find(Path.toPathPart(filename));       // #30569: get newly created resource object that now has metadata
                    PropfindAction action = new PropfindAction()
                    {
                        @Override
                        protected InputStream getInputStream()
                        {
                            return new ByteArrayInputStream(new byte[0]);
                        }

                        @Override
                        protected Pair<Integer, Boolean> getDepthParameter(int defaultDepth, int maxDepth, boolean defaultListRoot)
                        {
                            return new Pair<>(0,Boolean.FALSE);
                        }
                    };
                    action.setResource(newDest);
                    return action.doMethod();
                }
                return status;
            }
            else
            {
                return new GetAction().doMethod();
            }
        }
    }


    static class ResourceFilter
    {
        boolean accept(WebdavResource r)
        {
            return true;
        }
    }

    Boolean getBooleanParameter(String name)
    {
        String v = getRequest().getParameter(name);
        if (StringUtils.isEmpty(v))
            return null;
        try
        {
            // handle webdav style
            if ("T".equals(v))
                return Boolean.TRUE;
            if ("F".equals(v))
                return Boolean.FALSE;
            return ConvertHelper.convert(v, Boolean.class);
        }
        catch (Exception ignored) {}
        return null;
    }


    @RequiresNoPermission
    public class PropfindAction extends DavAction
    {
        WebdavResource _resource = null;
        boolean defaultListRoot = true; // return root node when depth>0?
        int defaultDepth = 1;
        
        public PropfindAction()
        {
            super("PROPFIND");
        }

        public PropfindAction(String method)
        {
            super(method);
        }

        protected void setResource(WebdavResource r)
        {
            _resource = r;
        }

        WebdavResource getResource() throws DavException
        {
            if (null == _resource)
                _resource = resolvePath();
            return _resource;
        }

        protected InputStream getInputStream() throws IOException
        {
            return getRequest().getInputStream();
        }

        protected ResourceFilter getResourceFilter()
        {
            Boolean isCollection = getBooleanParameter("isCollection");
            // Other possible filters???

            if (null == isCollection)
                return new ResourceFilter();
            if (isCollection)
            {
                return new ResourceFilter()
                    {
                        @Override
                        boolean accept(WebdavResource r)
                        {
                            return null != r && r.isCollection();
                        }
                    };
            }
            else
            {
                return new ResourceFilter()
                    {
                        @Override
                        boolean accept(WebdavResource r)
                        {
                            return null != r && r.isFile();
                        }
                    };
            }
        }


        @Override
        public WebdavStatus doMethod() throws DavException, IOException
        {
            WebdavResource root = getResource();
            checkRequireLogin(root);
            if (root == null || !root.exists())
                return notFound();

            if (!root.canList(getUser(), true))
                return unauthorized(root);

            // RFC 4918 Section 10.2: the Depth header is 0, 1 or infinity, and infinity may be refused (Section 9.1.1)
            String depthHeader = "PROPFIND".equals(method) ? getRequest().getHeader("Depth") : null;
            if (null != depthHeader)
            {
                String d = Strings.CS.removeEnd(depthHeader.trim(), ",noroot");
                if ("infinity".equalsIgnoreCase(d))
                    return sendPreconditionError(WebdavStatus.SC_FORBIDDEN, "propfind-finite-depth");
                if (!"0".equals(d) && !"1".equals(d))
                    throw new DavException(WebdavStatus.SC_BAD_REQUEST, "Invalid Depth: " + depthHeader);
            }

            List<String> properties = null;
            Find type = null;
            Pair<Integer, Boolean> depthParam = getDepthParameter(defaultDepth, maxDepth, defaultListRoot);
            int depth = depthParam.first;
            boolean noroot = depthParam.second;

            Node propNode = null;

            if ("PROPFIND".equals(method))
            {
                ReadAheadInputStream is = new ReadAheadInputStream(getInputStream());
                try
                {
                    if (is.available() > 0)
                    {
                        DocumentBuilder documentBuilder = XmlBeansUtil.newDocumentBuilder();
                        Document document = documentBuilder.parse(is);

                        // Get the root element of the document
                        Element rootElement = document.getDocumentElement();
                        NodeList childList = rootElement.getChildNodes();

                        for (int i = 0; i < childList.getLength(); i++)
                        {
                            Node currentNode = childList.item(i);
                            switch (currentNode.getNodeType())
                            {
                                case Node.TEXT_NODE:
                                    break;
                                case Node.ELEMENT_NODE:
                                    if (currentNode.getNodeName().endsWith("prop"))
                                    {
                                        type = Find.FIND_BY_PROPERTY;
                                        propNode = currentNode;
                                    }
                                    if (currentNode.getNodeName().endsWith("propname"))
                                    {
                                        type = Find.FIND_PROPERTY_NAMES;
                                    }
                                    if (currentNode.getNodeName().endsWith("allprop"))
                                    {
                                        type = Find.FIND_ALL_PROP;
                                    }
                                    break;
                                default:
                                    break;
                            }
                        }
                    }
                }
                catch (Exception e)
                {
                    throw new DavException(WebdavStatus.SC_BAD_REQUEST);
                }
                finally
                {
                    close(is, "propfind request stream");
                }
            }

            if (type == null)
            {
                // No XML posted, check for HTTP parameters
                String typeParam = getRequest().getParameter("type");
                if ("propname".equalsIgnoreCase(typeParam))
                {
                    type = Find.FIND_PROPERTY_NAMES;
                }
                else
                {
                    String[] propNames = getRequest().getParameterValues("propname");
                    if ("prop".equalsIgnoreCase(typeParam) || (propNames != null && propNames.length > 0))
                    {
                        type = Find.FIND_BY_PROPERTY;
                        if (propNames != null && propNames.length > 0)
                        {
                            properties = new Vector<>(Arrays.asList(getRequest().getParameterValues("propname")));
                        }
                    }
                    else
                    {
                        type = Find.FIND_ALL_PROP;
                    }
                }
            }
            else if (Find.FIND_BY_PROPERTY == type && null != propNode)
            {
                properties = new Vector<>();
                NodeList childList = propNode.getChildNodes();

                for (int i = 0; i < childList.getLength(); i++)
                {
                    Node currentNode = childList.item(i);
                    switch (currentNode.getNodeType())
                    {
                        case Node.TEXT_NODE:
                            break;
                        case Node.ELEMENT_NODE:
                            String nodeName = currentNode.getNodeName();
                            String propertyName;
                            if (nodeName.indexOf(':') != -1)
                            {
                                propertyName = nodeName.substring(nodeName.indexOf(':') + 1);
                            }
                            else
                            {
                                propertyName = nodeName;
                            }
                            properties.add(propertyName);
                            break;
                    }
                }
            }


            ResourceFilter f = getResourceFilter();

            // Create multistatus object
            Writer writer = getResponse().getWriter();
            assert track(writer);
            ResourceWriter resourceWriter = null;
            try
            {
                resourceWriter = getResourceWriter(writer);
                resourceWriter.beginResponse(getResponse());

                if (depth == 0)
                {
                    // probably not useful to apply filter here
                    resourceWriter.writeProperties(root, type, properties);
                }
                else
                {
                    // The stack always contains the object of the current level
                    LinkedList<WebdavResource> stack = new LinkedList<>();
                    stack.addLast(root);

                    // Stack of the objects one level below
                    boolean skipFirst = noroot;
                    WebdavResource resource;
                    LinkedList<WebdavResource> stackBelow = new LinkedList<>();

                    while ((!stack.isEmpty()) && (depth >= 0))
                    {
                        resource = stack.removeFirst();

                        if (null == resource || !resource.canList(getUser(), true))
                            continue;

                        if (isTempFile(resource))
                            continue;

                        if (skipFirst)
                            skipFirst = false;
                        else if (f.accept(resource))
                            resourceWriter.writeProperties(resource, type, properties);

                        if (resource.isCollection() && depth > 0)
                        {
                            var listResources = resource.list();
                            if (null != listResources)
                                stackBelow.addAll(listResources);

                            // Displaying the lock-null resources present in that
                            // collection
                            List<Path> currentLockNullResources = lockNullResources.get(resource.getPath());
                            if (currentLockNullResources != null)
                            {
                                for (Path currentLockNullResource : currentLockNullResources)
                                {
                                    Path lockNullPath = currentLockNullResource;
                                    resourceWriter.writeLockNullProperties(lockNullPath, type, properties);
                                }
                            }
                        }

                        if (stack.isEmpty())
                        {
                            depth--;
                            stack = stackBelow;
                            stackBelow = new LinkedList<>();
                        }

                        resourceWriter.sendData();
                    }
                }
            }
            catch (IOException|DavException|ConfigurationException|CloudStoreService.ServiceException x)
            {
                throw x;
            }
            catch (Exception x)
            {
                throw new DavException(x);    
            }
            finally
            {
                if (resourceWriter != null)
                {
                    try {
                        resourceWriter.endResponse();
                        resourceWriter.sendData();
                    }
                    catch (Exception ignored) { }
                }
            }

            close(writer, "response writer");
            return WebdavStatus.SC_MULTI_STATUS;
        }

        protected ResourceWriter getResourceWriter(Writer writer)
        {
            return new XMLResourceWriter(writer);
        }
    }

    public static class JsonForm
    {
        private int _limit = -1;
        private int _start = -1;
        private boolean _collections = true;
        private boolean _paging = false;
        private Map<String, String> _sort = Collections.emptyMap();

        public static final String SORT_PROP = "property";
        public static final String SORT_DIR = "direction";

        public JsonForm(PropertyValues props)
        {
            BaseViewAction.springBindParameters(this, "form", props);

            if (props.contains("sort"))
            {
                Object sort = props.getPropertyValue("sort").getValue();
                if (sort instanceof String[] sortArray)
                {
                    assert sortArray.length == 1 : "Unsupported sort array length";

                    try
                    {
                        JSONArray jsonArray = new JSONArray(sortArray[0]);
                        JSONObject sortObj = jsonArray.getJSONObject(0);

                        _sort = new HashMap<>();

                        _sort.put(SORT_PROP, sortObj.get(SORT_PROP).toString());
                        _sort.put(SORT_DIR, sortObj.get(SORT_DIR).toString());
                    }
                    catch (JSONException e)
                    {
                        throw new ApiUsageException(e);
                    }
                }
            }
        }

        public void setLimit(int limit)
        {
            _limit = limit;
        }

        public int getLimit()
        {
            return _limit;
        }

        public void setStart(int start)
        {
            _start = start;
        }

        public int getStart()
        {
            return _start;
        }

        public boolean getPaging()
        {
            return _paging;
        }

        public void setPaging(boolean paging)
        {
            _paging = paging;
        }

        public Map<String, String> getSort()
        {
            return _sort;
        }

        public void setCollections(boolean collections)
        {
            _collections = collections;
        }

        public boolean includeCollections()
        {
            return _collections;
        }
    }

    @RequiresNoPermission
    public class JsonAction extends PropfindAction
    {
        // depth > 1 NYI
        public JsonAction()
        {
            super("JSON");
            defaultListRoot = false;
            defaultDepth = 1;

        }

        @Override
        public WebdavStatus doMethod() throws DavException, IOException
        {
            // Map Bind Parameters
            JsonForm form = new JsonForm(new MutablePropertyValues(getRequest().getParameterMap()));

            WebdavResource root = getResource();
            if (root == null || !root.exists())
                return notFound();

            if (!root.canList(getUser(), true))
                return unauthorized(root);

            Writer writer = getResponse().getWriter();
            assert track(writer);
            ResourceWriter resourceWriter = null;

            try
            {
                resourceWriter = getResourceWriter(writer);
                resourceWriter.beginResponse(getResponse());

                Map<String, Boolean> rootPermissions = new HashMap<>();
                rootPermissions.put("canRead", root.canRead(getUser(), false));
                rootPermissions.put("canUpload", root.canCreate(getUser(), false));
                rootPermissions.put("canEdit", root.canWrite(getUser(), false));
                rootPermissions.put("canDelete", root.canDelete(getUser(), false));
                rootPermissions.put("canRename", root.canRename(getUser(), false));
                resourceWriter.writeProperty("permissions", rootPermissions);

                if (root.isCollection())
                {
                    ArrayList<WebdavResource> resources = new ArrayList<>();
                    var children = root.list();  // 17749

                    // Build resource set
                    for (var child : children)
                    {
                        if (child.getName().startsWith("."))
                            continue;
                        if (child.canList(getUser(), true))
                        {
                            if (child.isCollection())
                            {
                                if (form.includeCollections())
                                    resources.add(child);
                            }
                            else if (child.exists())
                            {
                                resources.add(child);
                            }
                        }
                    }

                    // Establish size
                    resourceWriter.writeProperty("fileCount", resources.size());

                    // Fix for Issue 22598
                    // these comparisons on the attributes of a file (last modified, size, created by, description) runs the risk
                    // of the file being deleted or its attribute being modified by some other process while this sort is going on.
                    // this may lead to: IllegalArgumentException: Comparison method violates its general contract!
                    // shouldn't happen too often, so when it does we will stop and then try the entire sort again a maximum of 5 times
                    boolean sortComplete = false;
                    int numAttempts = 0;
                    while (!sortComplete)
                    {
                        try
                        {
                            // Sort
                            resources.sort((o1, o2) ->
                            {
                                if (o1 == null && o2 == null) return 0;
                                if (o1 == null) return 1;
                                if (o2 == null) return -1;

                                boolean o1Collection = o1.isCollection();
                                boolean o2Collection = o2.isCollection();

                                if (o1Collection && o2Collection || (!o1Collection && !o2Collection))
                                {
                                    try
                                    {
                                        return doCompare(o1, o2, form);
                                    }
                                    catch (IOException e)
                                    {
                                        throw new RuntimeException(e);
                                    }
                                }
                                if (o1Collection)
                                    return -1;
                                else
                                    return 1;
                            });
                            // made it to the end of the sort ok
                            sortComplete=true;
                        }
                        catch (IllegalArgumentException e)
                        {
                            sortComplete = false;
                            numAttempts++;
                            if(numAttempts > 4)
                            {
                                throw e;
                            }
                        }
                    }

                    // Support for Limits
                    int limitCount = 0;
                    int limitMax = form.getPaging() ? form.getLimit()-1 : resources.size();

                    // Support for Indexing
                    for (int i=Math.max(0,form.getStart()) ; i < resources.size() ; i++)
                    {
                        if (limitCount > limitMax)
                            break;

                        resourceWriter.writeProperties(resources.get(i), Find.FIND_ALL_PROP, new ArrayList<>());

                        if (limitMax > 0)
                            limitCount++;
                    }
                }

                resourceWriter.sendData();
            }
            catch (ConfigurationException | IOException | DavException | CloudStoreService.ServiceException x)
            {
                throw x;
            }
            catch (Exception x)
            {
                throw new DavException(x);
            }
            finally
            {
                if (resourceWriter != null)
                {
                    resourceWriter.endResponse();
                }
            }

            try
            {
                resourceWriter.sendData();
            }
            catch (Exception ignored) { }

            close(writer, "response writer");
            return WebdavStatus.SC_MULTI_STATUS;
        }

        @Override
        protected WebdavResource getResource() throws DavException
        {
            String node = getRequest().getParameter("node");
            if (null != node)
                return resolvePath(node);
            return super.getResource();
        }

        @Override
        protected ResourceWriter getResourceWriter(Writer writer)
        {
            return new JSONResourceWriter(writer);
        }

        private int doCompare(WebdavResource o1, WebdavResource o2, JsonForm form) throws IOException
        {
            String sortDir = form.getSort().get(JsonForm.SORT_DIR);
            Sort.SortDirection direction = Sort.SortDirection.fromString(sortDir != null ? sortDir : Sort.SortDirection.ASC.name());

            return getCompareValue(o1, o2, direction, form.getSort().get(JsonForm.SORT_PROP));
        }

        private int getCompareValue(WebdavResource resource1, WebdavResource resource2, Sort.SortDirection direction, @Nullable String prop) throws IOException
        {
            if ("lastmodified".equalsIgnoreCase(prop))
            {
                if (resource1.isFile() && resource2.isFile())
                    return compareDate(new Date(resource1.getLastModified()), new Date(resource2.getLastModified()), direction);
                else
                    return 0;
            }
            else if ("size".equalsIgnoreCase(prop))
            {
                if (resource1.isFile() && resource2.isFile())
                    return compareLong(resource1.getContentLength(), resource2.getContentLength(), direction);
                else
                    return 0;
            }
            else if ("createdby".equalsIgnoreCase(prop))
            {
                User createdBy1 = resource1.getCreatedBy();
                User createdBy2 = resource2.getCreatedBy();
                if (createdBy1 != null && createdBy2 != null)
                    return compareString(createdBy1.getDisplayName(getUser()), createdBy2.getDisplayName(getUser()), direction, false);
                else
                    return 0;
            }
            else if ("description".equalsIgnoreCase(prop))
            {
                return compareString(resource1.getDescription(), resource2.getDescription(), direction, false);
            }

            // default to name
            return compareString(resource1.getName(), resource2.getName(), direction, true);
        }

        private int compareString(String str1, String str2, Sort.SortDirection direction, boolean ignoreCase)
        {
            String first = direction == Sort.SortDirection.ASC ? str1 : str2;
            String second = direction == Sort.SortDirection.ASC ? str2 : str1;

            if (first == null && second == null) return 0;
            if (first == null) return 1;
            if (second == null) return -1;

            if (ignoreCase)
                return first.compareToIgnoreCase(second);
            else
                return first.compareTo(second);
        }

        private int compareLong(long num1, long num2, Sort.SortDirection direction)
        {
            long first = direction == Sort.SortDirection.ASC ? num1 : num2;
            long second = direction == Sort.SortDirection.ASC ? num2 : num1;

            return Long.compare(first, second);
        }

        private int compareDate(Date date1, Date date2, Sort.SortDirection direction)
        {
            Date first = direction == Sort.SortDirection.ASC ? date1 : date2;
            Date second = direction == Sort.SortDirection.ASC ? date2 : date1;

            if (first == null && second == null) return 0;
            if (first == null) return 1;
            if (second == null) return -1;

            return first.compareTo(second);
        }
    }


    interface ResourceWriter
    {
        void beginResponse(WebdavResponse response);
        void endResponse();

        void writeProperty(String propertyName, Object propertyValue);

        /**
         * @param type             Propfind type
         * @param propertiesVector If the propfind type is find properties by
         *                         name, then this Vector contains those properties
         */
        void writeProperties(WebdavResource resource, Find type, List<String> propertiesVector) throws Exception;

        /**
         * @param path             Path of the current resource
         * @param type             Propfind type
         * @param propertiesVector If the propfind type is find properties by
         *                         name, then this Vector contains those properties
         */
        void writeLockNullProperties(Path path, Find type, List<String> propertiesVector);

        void sendData() throws Exception;
    }


    long _contentLength(WebdavResource r)
    {
        try
        {
            return r.getContentLength();
        }
        catch (IOException x)
        {
        return 0;
        }
    }


    class XMLResourceWriter implements ResourceWriter
    {
        private void writeSupportedLock()
        {
            xml.writeElement(null, "supportedlock", XMLWriter.OPENING);
            for (String scope : List.of("exclusive", "shared"))
            {
                xml.writeElement(null, "lockentry", XMLWriter.OPENING);
                xml.writeElement(null, "lockscope", XMLWriter.OPENING);
                xml.writeElement(null, scope, XMLWriter.NO_CONTENT);
                xml.writeElement(null, "lockscope", XMLWriter.CLOSING);
                xml.writeElement(null, "locktype", XMLWriter.OPENING);
                xml.writeElement(null, "write", XMLWriter.NO_CONTENT);
                xml.writeElement(null, "locktype", XMLWriter.CLOSING);
                xml.writeElement(null, "lockentry", XMLWriter.CLOSING);
            }
            xml.writeElement(null, "supportedlock", XMLWriter.CLOSING);
        }

        private void writeLockDiscovery(Path path)
        {
            xml.writeElement(null, "lockdiscovery", XMLWriter.OPENING);
            for (LockInfo lock : locksCovering(path))
                lock.toXML(xml, null, lock.tokensCreatedBy(getUser()));
            xml.writeElement(null, "lockdiscovery", XMLWriter.CLOSING);
        }

        XMLWriter xml;

        XMLResourceWriter(Writer writer)
        {
            xml = new XMLWriter(writer);
        }

        @Override
        public void beginResponse(WebdavResponse response)
        {
            response.setStatus(WebdavStatus.SC_MULTI_STATUS);
            response.setContentType("text/xml; charset=UTF-8");

            xml.writeXMLHeader();
            xml.writeElement(null, "multistatus" + generateNamespaceDeclarations(), XMLWriter.OPENING);
        }

        @Override
        public void endResponse()
        {
            xml.writeElement(null, "multistatus", XMLWriter.CLOSING);
        }

        @Override
        public void writeProperty(String propertyName, Object propertyValue)
        {
            /* NYI */
        }

        @Override
        public void writeProperties(WebdavResource resource, Find type, List<String> propertiesVector)
        {
            boolean exists = resource.exists();
            boolean isFile = exists && resource.isFile();

            xml.writeElement(null, "response", XMLWriter.OPENING);
            String status = "HTTP/1.1 " + WebdavStatus.SC_OK;

            xml.writeElement(null, "href", XMLWriter.OPENING);
            xml.writeText(davHref(resource));
            xml.writeElement(null, "href", XMLWriter.CLOSING);

            String displayName = resource.getPath().toString().equals("/") ? "/" : resource.getName();

            switch (type)
            {
                case FIND_ALL_PROP:
                {
                    xml.writeElement(null, "propstat", XMLWriter.OPENING);
                    xml.writeElement(null, "prop", XMLWriter.OPENING);

                    Path path = resource.getPath();
                    String pathStr = path.encode("/", isFile ? "" : "/");
                    xml.writeProperty(null, "path", pathStr);

                    long created = resource.getCreated();
                    xml.writeProperty(null, "creationdate", created == Long.MIN_VALUE ? timestampZERO_iso : getISOCreationDate(created));

                    long modified = resource.getLastModified();
                    if (modified == Long.MIN_VALUE)
                        modified = created;

                    // Why does this use getHttpDateFormat() instead of getISOCreationDate()?
                    // http://www.webdav.org/specs/rfc4918.html#PROPERTY_creationdate
                    // http://www.webdav.org/specs/rfc4918.html#PROPERTY_getlastmodified
                    xml.writeProperty(null, "getlastmodified", modified == Long.MIN_VALUE ? timestampZERO_http : getHttpDateFormat(modified));
                    if (null == displayName)
                    {
                        xml.writeElement(null, "displayname", XMLWriter.NO_CONTENT);
                    }
                    else
                    {
                        xml.writeProperty(null, "displayname", displayName);
                    }
                    if (exists)
                    {
                        User createdby = resource.getCreatedBy();
                        if (null != createdby)
                            xml.writeProperty(null, "createdby", UserManager.getDisplayName(createdby.getUserId(), getUser()));

                        if (isFile)
                        {
                            User modifiedby = resource.getModifiedBy();
                            if (null != modifiedby)
                                xml.writeProperty(null, "modifiedby", UserManager.getDisplayName(modifiedby.getUserId(), getUser()));
                            xml.writeProperty(null, "getcontentlength", String.valueOf(_contentLength(resource)));
                            String contentType = resource.getContentType();
                            if (contentType != null)
                            {
                                xml.writeProperty(null, "getcontenttype", contentType);
                            }
                            xml.writeProperty(null, "getetag", resource.getETag());
                            xml.writeElement(null, "resourcetype", XMLWriter.NO_CONTENT);
                        }
                        else
                        {
                            xml.writeElement(null, "resourcetype", XMLWriter.OPENING);
                            xml.writeProperty(null, "collection", "1");
                            xml.writeElement(null, "resourcetype", XMLWriter.CLOSING);
                        }

                        if (isFileSystemFileOrDirectory(resource))
                        {
                            String absolutePath = resource.getAbsolutePath(getUser());
                            if (null != absolutePath)
                                xml.writeProperty(null, "absolutePath", absolutePath);
                        }
                    }

                    StringBuilder methodsAllowed = determineMethodsAllowed(resource);
                    xml.writeProperty(null, "options", methodsAllowed.toString());

                    xml.writeProperty(null, "iconHref", resource.getIconHref());

                    xml.writeProperty(null, "iconFontCls", resource.getIconFontCls());

                    xml.writeProperty(null, "source", "");

                    // RFC 4918 Section 18.2: class 2 resources report both, and allprop includes them (Section 14.2)
                    writeSupportedLock();
                    writeLockDiscovery(resource.getPath());

                    xml.writeElement(null, "prop", XMLWriter.CLOSING);
                    xml.writeElement(null, "status", XMLWriter.OPENING);
                    xml.writeText(status);
                    xml.writeElement(null, "status", XMLWriter.CLOSING);
                    xml.writeElement(null, "propstat", XMLWriter.CLOSING);

                    break;
                }

                case FIND_PROPERTY_NAMES:

                    xml.writeElement(null, "propstat", XMLWriter.OPENING);
                    xml.writeElement(null, "prop", XMLWriter.OPENING);

                    xml.writeElement(null, "path", XMLWriter.NO_CONTENT);
                    xml.writeElement(null, "creationdate", XMLWriter.NO_CONTENT);
                    xml.writeElement(null, "displayname", XMLWriter.NO_CONTENT);
                    if (exists)
                    {
                        xml.writeElement(null, "createdby", XMLWriter.NO_CONTENT);
                        xml.writeElement(null, "getcontentlanguage", XMLWriter.NO_CONTENT);
                        xml.writeElement(null, "getcontentlength", XMLWriter.NO_CONTENT);
                        xml.writeElement(null, "getcontenttype", XMLWriter.NO_CONTENT);
                        xml.writeElement(null, "getetag", XMLWriter.NO_CONTENT);
                        xml.writeElement(null, "getlastmodified", XMLWriter.NO_CONTENT);
                        xml.writeElement(null, "modifiedby", XMLWriter.NO_CONTENT);
                        if (isFileSystemFileOrDirectory(resource))
                            xml.writeElement(null, "absolutePath", XMLWriter.NO_CONTENT);
                        //xml.writeElement(null, "directget", XMLWriter.NO_CONTENT);
                    }
                    //xml.writeElement(null, "directput", XMLWriter.NO_CONTENT);
                    xml.writeElement(null, "actions", XMLWriter.NO_CONTENT);
                    xml.writeElement(null, "description", XMLWriter.NO_CONTENT);
                    xml.writeElement(null, "iconHref", XMLWriter.NO_CONTENT);
                    xml.writeElement(null, "iconFontCls", XMLWriter.NO_CONTENT);
                    xml.writeElement(null, "history", XMLWriter.NO_CONTENT);
                    xml.writeElement(null, "md5sum", XMLWriter.NO_CONTENT);
                    xml.writeElement(null, "href", XMLWriter.NO_CONTENT);
                    xml.writeElement(null, "ishidden", XMLWriter.NO_CONTENT);
                    xml.writeElement(null, "isreadonly", XMLWriter.NO_CONTENT);
                    xml.writeElement(null, "resourcetype", XMLWriter.NO_CONTENT);
                    xml.writeElement(null, "source", XMLWriter.NO_CONTENT);
                    xml.writeElement(null, "options", XMLWriter.NO_CONTENT);
                    xml.writeElement(null, "supportedlock", XMLWriter.NO_CONTENT);
                    xml.writeElement(null, "lockdiscovery", XMLWriter.NO_CONTENT);

                    xml.writeElement(null, "prop", XMLWriter.CLOSING);
                    xml.writeElement(null, "status", XMLWriter.OPENING);
                    xml.writeText(status);
                    xml.writeElement(null, "status", XMLWriter.CLOSING);
                    xml.writeElement(null, "propstat", XMLWriter.CLOSING);

                    break;

                case FIND_BY_PROPERTY:

                    List<String> propertiesNotFound = new Vector<>();

                    // Parse the list of properties

                    xml.writeElement(null, "propstat", XMLWriter.OPENING);
                    xml.writeElement(null, "prop", XMLWriter.OPENING);

                    for (String property : propertiesVector)
                    {
                        switch (property)
                        {
                            case "path" ->
                            {
                                Path path = resource.getPath();
                                String pathStr = path.encode("/", isFile ? "" : "/");
                                xml.writeProperty(null, "path", pathStr);
                            }
                            case "actions" ->
                            {
                                Collection<NavTree> actions = resource.getActions(getUser());
                                xml.writeElement(null, "actions", XMLWriter.OPENING);
                                for (NavTree action : actions)
                                {
                                    xml.writeElement(null, "action", XMLWriter.OPENING);
                                    if (action.getText() != null)
                                    {
                                        xml.writeProperty(null, "message", action.getText());
                                    }
                                    if (action.getHref() != null)
                                    {
                                        xml.writeProperty(null, "href", action.getHref());
                                    }
                                    xml.writeElement(null, "action", XMLWriter.CLOSING);
                                }
                                xml.writeElement(null, "actions", XMLWriter.CLOSING);
                            }
                            case "creationdate" ->
                            {
                                long created = resource.getCreated();
                                if (created == Long.MIN_VALUE)
                                    xml.writeElement(null, "creationdate", XMLWriter.NO_CONTENT);
                                else
                                    xml.writeProperty(null, "creationdate", getISOCreationDate(resource.getCreated()));
                            }
                            case "createdby" ->
                            {
                                User createdby = resource.getCreatedBy();
                                if (null != createdby)
                                    xml.writeProperty(null, "createdby", UserManager.getDisplayName(createdby.getUserId(), getUser()));
                                else
                                    xml.writeElement(null, "createdby", XMLWriter.NO_CONTENT);
                            }
                            case "modifiedby" ->
                            {
                                User modifiedBy = resource.getModifiedBy();
                                if (null != modifiedBy)
                                    xml.writeProperty(null, "modifiedby", UserManager.getDisplayName(modifiedBy.getUserId(), getUser()));
                                else
                                    xml.writeElement(null, "modifiedby", XMLWriter.NO_CONTENT);
                            }
                            case "description" ->
                            {
                                String description = resource.getDescription();
                                if (null != description)
                                    xml.writeProperty(null, "description", description);
                                else
                                    xml.writeElement(null, "description", XMLWriter.NO_CONTENT);
                            }
                            case "displayname" ->
                            {
                                if (null == displayName)
                                {
                                    xml.writeElement(null, "displayname", XMLWriter.NO_CONTENT);
                                }
                                else
                                {
                                    xml.writeElement(null, "displayname", XMLWriter.OPENING);
                                    xml.writeText(displayName);
                                    xml.writeElement(null, "displayname", XMLWriter.CLOSING);
                                }
                            }
                            case "getcontentlanguage" ->
                            {
                                if (!exists)
                                {
                                    propertiesNotFound.add(property);
                                }
                                else
                                {
                                    xml.writeElement(null, "getcontentlanguage", XMLWriter.NO_CONTENT);
                                }
                            }
                            case "getcontentlength" ->
                            {
                                if (!exists)
                                {
                                    propertiesNotFound.add(property);
                                }
                                else
                                {
                                    xml.writeProperty(null, "getcontentlength", (String.valueOf(_contentLength(resource))));
                                }
                            }
                            case "getcontenttype" ->
                            {
                                if (!exists)
                                {
                                    propertiesNotFound.add(property);
                                }
                                else
                                {
                                    xml.writeProperty(null, "getcontenttype", resource.getContentType());
                                }
                            }
                            case "absolutePath" ->
                            {
                                if (!exists)
                                {
                                    propertiesNotFound.add(property);
                                }
                                else if (isFileSystemFileOrDirectory(resource))
                                {
                                    String absolutePath = resource.getAbsolutePath(getUser());
                                    if (null != absolutePath)
                                        xml.writeProperty(null, "absolutePath", absolutePath);
                                }
                            }
                            case "getetag" ->
                            {
                                if (!exists)
                                {
                                    propertiesNotFound.add(property);
                                }
                                else
                                {
                                    xml.writeProperty(null, "getetag", resource.getETag());
                                }
                            }
                            case "getlastmodified" ->
                            {
                                if (!exists)
                                {
                                    propertiesNotFound.add(property);
                                }
                                else
                                {
                                    long modified = resource.getLastModified();
                                    if (modified == Long.MIN_VALUE)
                                        xml.writeProperty(null, "getlastmodified", "");
                                    else
                                        xml.writeProperty(null, "getlastmodified", getHttpDateFormat(modified));
                                }
                            }
                            case "href" ->
                            {
                                xml.writeElement(null, "href", XMLWriter.OPENING);
                                xml.writeText(davHref(resource));
                                xml.writeElement(null, "href", XMLWriter.CLOSING);
                            }
                            case "iconHref" -> xml.writeProperty(null, "iconHref", resource.getIconHref());
                            case "iconFontCls" -> xml.writeProperty(null, "iconFontCls", resource.getIconFontCls());
                            case "ishidden" ->
                            {
                                xml.writeElement(null, "ishidden", XMLWriter.OPENING);
                                xml.writeText("0");
                                xml.writeElement(null, "ishidden", XMLWriter.CLOSING);
                            }
                            case "isreadonly" ->
                            {
                                xml.writeElement(null, "isreadonly", XMLWriter.OPENING);
                                xml.writeText(resource.canWrite(getUser(), false) ? "0" : "1");
                                xml.writeElement(null, "isreadonly", XMLWriter.CLOSING);
                            }
                            case "resourcetype" ->
                            {
                                if (resource.isCollection())
                                {
                                    xml.writeElement(null, "resourcetype", XMLWriter.OPENING);
                                    xml.writeProperty(null, "collection", "1");
                                    xml.writeElement(null, "resourcetype", XMLWriter.CLOSING);
                                }
                                else
                                {
                                    xml.writeElement(null, "resourcetype", XMLWriter.NO_CONTENT);
                                }
                            }
                            case "source" -> xml.writeProperty(null, "source", "");
                            case "md5sum" ->
                            {
                                String md5sum = null;
                                try
                                {
                                    md5sum = resource.getMD5(getUser());
                                }
                                catch (IOException x)
                                {
                                    /* */
                                }
                                if (null == md5sum)
                                {
                                    xml.writeElement(null, "md5sum", XMLWriter.NO_CONTENT);
                                }
                                else
                                {
                                    xml.writeElement(null, "md5sum", XMLWriter.OPENING);
                                    xml.writeText(md5sum);
                                    xml.writeElement(null, "md5sum", XMLWriter.CLOSING);
                                }
                            }
                            case "history" ->
                            {
                                xml.writeElement(null, "history", XMLWriter.OPENING);
                                Collection<WebdavResolver.History> list = resource.getHistory();
                                for (WebdavResolver.History history : list)
                                {
                                    xml.writeElement(null, "entry", XMLWriter.OPENING);
                                    xml.writeElement(null, "date", XMLWriter.OPENING);
                                    xml.writeText(DateUtil.toISO(history.getDate()));
                                    xml.writeElement(null, "date", XMLWriter.CLOSING);
                                    xml.writeElement(null, "user", XMLWriter.OPENING);
                                    xml.writeText(history.getUser().getDisplayName(null));
                                    xml.writeElement(null, "user", XMLWriter.CLOSING);
                                    xml.writeElement(null, "message", XMLWriter.OPENING);
                                    xml.writeText(history.getMessage());
                                    xml.writeElement(null, "message", XMLWriter.CLOSING);
                                    if (null != history.getHref())
                                    {
                                        xml.writeElement(null, "href", XMLWriter.OPENING);
                                        xml.writeText(history.getHref());
                                        xml.writeElement(null, "href", XMLWriter.CLOSING);
                                    }
                                    xml.writeElement(null, "entry", XMLWriter.CLOSING);
                                }
                                xml.writeElement(null, "history", XMLWriter.CLOSING);
                            }
                            case "options" ->
                            {
                                StringBuilder methodsAllowed = determineMethodsAllowed(resource);
                                xml.writeProperty(null, "options", methodsAllowed.toString());
                            }
                            case "supportedlock" -> writeSupportedLock();
                            case "lockdiscovery" -> writeLockDiscovery(resource.getPath());
                            case "custom" ->
                            {
                                xml.writeElement(null, "custom", XMLWriter.OPENING);
                                for (Map.Entry<String, String> entry : resource.getCustomProperties(getUser()).entrySet())
                                {
                                    xml.writeProperty(null, entry.getKey(), entry.getValue());
                                }
                                xml.writeElement(null, "custom", XMLWriter.CLOSING);
                            }
                            default ->
                            {
                                // ignore not well-formed property names, must be a valid XML element
                                if (XMLWriter.isValidXmlElementName(property))
                                    propertiesNotFound.add(property);
                            }
                        }
                    }

                    xml.writeElement(null, "prop", XMLWriter.CLOSING);
                    xml.writeElement(null, "status", XMLWriter.OPENING);
                    xml.writeText(status);
                    xml.writeElement(null, "status", XMLWriter.CLOSING);
                    xml.writeElement(null, "propstat", XMLWriter.CLOSING);

                    if (!propertiesNotFound.isEmpty())
                    {
                        xml.writeElement(null, "propstat", XMLWriter.OPENING);
                        xml.writeElement(null, "prop", XMLWriter.OPENING);
                        for (String property : propertiesNotFound)
                            xml.writeElement(null, property, XMLWriter.NO_CONTENT);
                        xml.writeElement(null, "prop", XMLWriter.CLOSING);
                        xml.writeElement(null, "status", XMLWriter.OPENING);
                        xml.writeText("HTTP/1.1 " + WebdavStatus.SC_NOT_FOUND);
                        xml.writeElement(null, "status", XMLWriter.CLOSING);
                        xml.writeElement(null, "propstat", XMLWriter.CLOSING);
                    }
                    break;
            }

            xml.writeElement(null, "response", XMLWriter.CLOSING);
        }

        @Override
        public void writeLockNullProperties(Path path, Find type, List<String> propertiesVector)
        {
            // Retrieving the lock associated with the lock-null resource
            LockInfo lock = resourceLocks.get(path);
            if (lock == null)
                return;

            WebdavResource resource = resolvePath(path);
            if (null == resource)
                return;

            xml.writeElement(null, "response", XMLWriter.OPENING);
            String status = "HTTP/1.1 " + WebdavStatus.SC_OK;

            // Generating href element
            xml.writeElement(null, "href", XMLWriter.OPENING);
            xml.writeText(resource.getHref(getViewContext()));
            xml.writeElement(null, "href", XMLWriter.CLOSING);

            switch (type)
            {
                case FIND_ALL_PROP:

                    xml.writeElement(null, "propstat", XMLWriter.OPENING);
                    xml.writeElement(null, "prop", XMLWriter.OPENING);

                    xml.writeProperty(null, "creationdate", getISOCreationDate(lock.creationDate.getTime()));
                    xml.writeElement(null, "displayname", XMLWriter.OPENING);
                    xml.writeText(resource.getName());
                    xml.writeElement(null, "displayname", XMLWriter.CLOSING);
                    xml.writeProperty(null, "getlastmodified", getHttpDateFormat(lock.creationDate.getTime()));
                    xml.writeProperty(null, "getcontentlength", String.valueOf(0));
                    xml.writeProperty(null, "getcontenttype", "");
                    xml.writeProperty(null, "getetag", "");
                    xml.writeElement(null, "resourcetype", XMLWriter.OPENING);
                    xml.writeElement(null, "lock-null", XMLWriter.NO_CONTENT);
                    xml.writeElement(null, "resourcetype", XMLWriter.CLOSING);

                    xml.writeProperty(null, "source", "");

                    xml.writeElement(null, "prop", XMLWriter.CLOSING);
                    xml.writeElement(null, "status", XMLWriter.OPENING);
                    xml.writeText(status);
                    xml.writeElement(null, "status", XMLWriter.CLOSING);
                    xml.writeElement(null, "propstat", XMLWriter.CLOSING);

                    break;

                case FIND_PROPERTY_NAMES:

                    xml.writeElement(null, "propstat", XMLWriter.OPENING);
                    xml.writeElement(null, "prop", XMLWriter.OPENING);

                    xml.writeElement(null, "creationdate", XMLWriter.NO_CONTENT);
                    xml.writeElement(null, "displayname", XMLWriter.NO_CONTENT);
                    xml.writeElement(null, "getcontentlanguage", XMLWriter.NO_CONTENT);
                    xml.writeElement(null, "getcontentlength", XMLWriter.NO_CONTENT);
                    xml.writeElement(null, "getcontenttype", XMLWriter.NO_CONTENT);
                    xml.writeElement(null, "getetag", XMLWriter.NO_CONTENT);
                    xml.writeElement(null, "getlastmodified", XMLWriter.NO_CONTENT);
                    xml.writeElement(null, "resourcetype", XMLWriter.NO_CONTENT);
                    xml.writeElement(null, "source", XMLWriter.NO_CONTENT);

                    xml.writeElement(null, "prop", XMLWriter.CLOSING);
                    xml.writeElement(null, "status", XMLWriter.OPENING);
                    xml.writeText(status);
                    xml.writeElement(null, "status", XMLWriter.CLOSING);
                    xml.writeElement(null, "propstat", XMLWriter.CLOSING);

                    break;

                case FIND_BY_PROPERTY:

                    List<String> propertiesNotFound = new Vector<>();

                    // Parse the list of properties

                    xml.writeElement(null, "propstat", XMLWriter.OPENING);
                    xml.writeElement(null, "prop", XMLWriter.OPENING);

                    for (String property : propertiesVector)
                    {
                        switch (property)
                        {
                            case "creationdate" ->
                                    xml.writeProperty(null, "creationdate", getISOCreationDate(lock.creationDate.getTime()));
                            case "displayname" ->
                            {
                                xml.writeElement(null, "displayname", XMLWriter.OPENING);
                                xml.writeText(resource.getName());
                                xml.writeElement(null, "displayname", XMLWriter.CLOSING);
                            }
                            case "getcontentlanguage" ->
                                    xml.writeElement(null, "getcontentlanguage", XMLWriter.NO_CONTENT);
                            case "getcontentlength" -> xml.writeProperty(null, "getcontentlength", (String.valueOf(0)));
                            case "getcontenttype" -> xml.writeProperty(null, "getcontenttype", "");
                            case "getetag" -> xml.writeProperty(null, "getetag", "");
                            case "getlastmodified" ->
                                    xml.writeProperty(null, "getlastmodified", getHttpDateFormat(lock.creationDate.getTime()));
                            case "resourcetype" ->
                            {
                                xml.writeElement(null, "resourcetype", XMLWriter.OPENING);
                                xml.writeElement(null, "lock-null", XMLWriter.NO_CONTENT);
                                xml.writeElement(null, "resourcetype", XMLWriter.CLOSING);
                            }
                            case "source" -> xml.writeProperty(null, "source", "");
                            default ->
                            {
                                // ignore not well-formed property names, must be a valid XML element
                                if (XMLWriter.isValidXmlElementName(property))
                                    propertiesNotFound.add(property);
                            }
                        }

                    }

                    xml.writeElement(null, "prop", XMLWriter.CLOSING);
                    xml.writeElement(null, "status", XMLWriter.OPENING);
                    xml.writeText(status);
                    xml.writeElement(null, "status", XMLWriter.CLOSING);
                    xml.writeElement(null, "propstat", XMLWriter.CLOSING);

                    if (!propertiesNotFound.isEmpty())
                    {
                        status = "HTTP/1.1 " + WebdavStatus.SC_NOT_FOUND;
                        xml.writeElement(null, "propstat", XMLWriter.OPENING);
                        xml.writeElement(null, "prop", XMLWriter.OPENING);

                        for (String aPropertiesNotFound : propertiesNotFound)
                            xml.writeElement(null, aPropertiesNotFound, XMLWriter.NO_CONTENT);

                        xml.writeElement(null, "prop", XMLWriter.CLOSING);
                        xml.writeElement(null, "status", XMLWriter.OPENING);
                        xml.writeText(status);
                        xml.writeElement(null, "status", XMLWriter.CLOSING);
                        xml.writeElement(null, "propstat", XMLWriter.CLOSING);
                    }
                    break;
            }

            xml.writeElement(null, "response", XMLWriter.CLOSING);
        }

        @Override
        public void sendData() throws IOException
        {
            xml.sendData();
        }
    }


    class JSONResourceWriter implements ResourceWriter
    {
        BufferedWriter out;
        JSONWriter json;
        Map<String, Object> extraProps;

        JSONResourceWriter(Writer writer)
        {
            if (writer instanceof BufferedWriter)
                out = (BufferedWriter)writer;
            else
                out = new BufferedWriter(writer);
            json = new JSONWriter(out);
            extraProps = new HashMap<>();
        }

        @Override
        public void beginResponse(WebdavResponse response)
        {
            response.setContentType("application/json; charset=UTF-8");
            json.object();
            json.key("files");
            json.array();
        }

        @Override
        public void endResponse()
        {
            json.endArray();

            for (Map.Entry<String, Object> entry : extraProps.entrySet())
            {
                json.key(entry.getKey()).value(entry.getValue());
            }

            json.endObject();
        }

        @Override
        public void writeProperty(String propertyName, Object propertyValue)
        {
            extraProps.put(propertyName, propertyValue);
        }

        @Override
        public void writeProperties(WebdavResource resource, Find type, List<String> propertiesVector) throws Exception
        {
            json.object();
            json.key("id").value(resource.getPath().encode());
            String displayName = resource.getPath().isEmpty() ? "/" : resource.getName();
            json.key("href").value(resource.getLocalHref(getViewContext()));
            var nioPath = resource.getNioPath();
            if (null != nioPath)
                json.key("dataFileUrl").value(FileUtil.pathToString(nioPath));
            json.key("text").value(displayName);
            json.key("iconHref").value(resource.getIconHref());
            json.key("iconFontCls").value(resource.getIconFontCls());
            json.key("options").value(determineMethodsAllowed(resource));
            json.key("canDelete").value(resource.canDelete(getUser(), false));
            json.key("canRename").value(resource.canRename(getUser(), false));
            json.key("canEdit").value(resource.canWrite(getUser(), false));
            json.key("canUpload").value(resource.canCreate(getUser(), false));
            json.key("canRead").value(resource.canRead(getUser(), false));

            long created = resource.getCreated();
            if (Long.MIN_VALUE != created)
                json.key("creationdate").value(getISOCreationDate(created));
            User createdby = resource.getCreatedBy();
            if (null != createdby)
                json.key("createdby").value(UserManager.getDisplayName(createdby.getUserId(), getUser()));
            String description = resource.getDescription();
            if (null != description)
                json.key("description").value(description);
            json.key("collection").value(resource.isCollection());
            if (resource.isFile())
            {
                long lastModified = resource.getLastModified();
                if (Long.MIN_VALUE != lastModified)
                {
                    json.key("lastmodified").value(getISOCreationDate(lastModified));
                    json.key("lastModifiedFormatted").value(getDisplayDate(resource, lastModified));
                }
                long length = resource.getContentLength();
                json.key("contentlength").value(length);
                if (length >= 0)
                    json.key("size").value(length);
                String contentType = resource.getContentType();
                if (contentType != null)
                    json.key("contenttype").value(contentType);
                json.key("etag").value(resource.getETag());

                // UNDONE: Don't calculate directget URL for every item -- it may be expensive to generate.
                // UNDONE: Client doesn't support handling directget yet
                //if (propertiesVector.contains("directget"))
                    //json.key("directget").value(writeDirectRequest(resource.getDirectGetRequest(getViewContext())));
                //if (propertiesVector.contains("directput"))
                    //json.key("directput").value(writeDirectRequest(resource.getDirectPutRequest(getViewContext())));

                json.key("leaf").value(true);
            }
            else
            {
                json.key("leaf").value(false);
            }

            if (isFileSystemFileOrDirectory(resource))
            {
                String absolutePath = resource.getAbsolutePath(getUser());
                if (null != absolutePath)
                    json.key("absolutePath").value(absolutePath);
            }

            Collection<NavTree> actions = resource.getActions(getUser());
            if (!actions.isEmpty())
            {
                JSONArray actionArr = new JSONArray();
                for (NavTree action : actions)
                {
                    JSONObject actionObj = new JSONObject();
                    if (action.getText() != null)
                    {
                        actionObj.put("message", PageFlowUtil.filter(action.getText()));
                    }
                    if (action.getHref() != null)
                    {
                        actionObj.put("href", PageFlowUtil.filter(action.getHref()));
                    }
                    actionArr.put(actionObj);
                }
                json.key("actions").value(actionArr);
            }

            json.endObject();
            out.newLine();
        }

        @Override
        public void writeLockNullProperties(Path path, Find type, List<String> propertiesVector)
        {
            // Retrieving the lock associated with the lock-null resource
            LockInfo lock = resourceLocks.get(path);
            if (lock == null)
                return;

            WebdavResource resource = resolvePath(path);
            if (null == resource)
                return;

            json.object();
            json.key("id").value(resource.getPath());
            json.key("href").value(resource.getHref(getViewContext()));
            json.key("text").value(resource.getName());
            json.key("creationdate").value(lock.creationDate);
            json.key("lastmodified").value(lock.creationDate);
            json.endObject();
        }

        @Override
        public void sendData() throws IOException
        {
            out.flush();
        }
    }

    private static boolean isFileSystemFileOrDirectory(WebdavResource resource)
    {
        if (resource.isFile())
            return true;
        File file = resource.getFile();
        return null != file && file.isDirectory();
    }



    @RequiresNoPermission
    public class MkcolAction extends DavAction
    {
        public MkcolAction()
        {
            super("MKCOL");
        }

        @Override
        WebdavStatus doMethod() throws DavException, IOException
        {
            checkReadOnly();
            checkLocked();

            Path path = getResourcePath();
            WebdavResource resource = resolvePath();
            if (null == resource || path.isEmpty())
                throw new DavException(WebdavStatus.SC_FORBIDDEN, "Unauthorized: " + path);

            checkFolderName(path.getName());

            // MKCOL with missing intermediate should fail (RFC2518:8.3.1)
            Resource parent = resource.parent();
            Boolean createIntermediates = getBooleanParameter("createIntermediates");
            createIntermediates = createIntermediates != null ? createIntermediates : false;
            if (!createIntermediates && (null == parent || !parent.isCollection()))
                throw new DavException(WebdavStatus.SC_CONFLICT, path.getParent() + " is not a collection");
            if (createIntermediates)
                checkNewFolderNames(parent);

            boolean exists = resource.exists();

            // Can't create a collection if a resource already exists at the given path
            if (exists)
            {
                if (createIntermediates)
                {
                    // issue 36970 : the collection may have already been created by a previous request
                    return WebdavStatus.SC_CREATED;
                }
                else
                {
                    // Get allowed methods
                    StringBuilder methodsAllowed = determineMethodsAllowed(resource);
                    getResponse().setMethodsAllowed(methodsAllowed);
                    throw new DavException(WebdavStatus.SC_METHOD_NOT_ALLOWED, "Failed to create directory on server. This directory already exists.");
                }
            }

            checkAllowedFileName(resource.getName(), false);

            try (InputStream is = new ReadAheadInputStream(getRequest().getInputStream()))
            {
                if (is.available() > 0)
                {
                    try
                    {
                        DocumentBuilder documentBuilder = XmlBeansUtil.newDocumentBuilder();
                        // TODO : Process this request body
                        documentBuilder.parse(new InputSource(is));
                        throw new DavException(WebdavStatus.SC_NOT_IMPLEMENTED);
                    }
                    catch (SAXException | ParserConfigurationException e)
                    {
                        // Parse error - assume invalid content
                        throw new DavException(WebdavStatus.SC_UNSUPPORTED_MEDIA_TYPE);
                    }
                }
            }

            if (!resource.canCreate(getUser(),true))
                return unauthorized(resource);

            boolean result = resource.createCollection(getUser());

            if (result)
            {
                updateDataObject(resource);
                resource.notify(getViewContext(), "folder created");
                // Removing any lock-null resource which would be present
                lockNullResources.remove(path);

                Container srcContainer = resource.getContainerId() == null ? null : ContainerManager.getForId(resource.getContainerId());
                clearWebfilesFileCache(srcContainer);

                return WebdavStatus.SC_CREATED;
            }

            throw new DavException(WebdavStatus.SC_CONFLICT);
        }
    }


    @RequiresNoPermission
    public class PutAction extends DavAction
    {
        // this is a member so PostAction() can set it
        WebdavResource _resource;
        FileStream _fis;

        public PutAction()
        {
            super("PUT");
        }

        protected PutAction(String method)
        {
            super(method);
        }

        protected void setResource(WebdavResource r)
        {
            _resource = r;
        }

        WebdavResource getResource()
        {
            if (null == _resource)
                _resource = resolvePath();
            return _resource;
        }

        // CONSIDER: add name to FileStream interface
        // NOTE: Very important, PostAction does not automatically handle AVS like other SpringController
        // because it overrides handleRequest()
        protected void setFileStream(final FileStream fis, String name) throws IOException, DavException
        {
            final Date lastModified = getLastModifiedHeader();

            FileStream keepalive = new FileStream()
            {
                @Override
                public long getSize() throws IOException
                {
                    return fis.getSize();
                }

                @Override
                public InputStream openInputStream() throws IOException
                {
                    return SessionKeepAliveFilter.wrap(fis.openInputStream(), getRequest());
                }

                @Override
                public @Nullable ReadableByteChannel getInputChannel() throws IOException
                {
                    InputStream in = fis.openInputStream();
                    if (in instanceof FileInputStream fIn)
                    {
                        // This means the file is already on the server. That's usually the slowest part of the upload
                        // sequence, so it's less important to keep the session alive as bytes are consumed from the
                        // Channel. See issue 47755
                        return fIn.getChannel();
                    }
                    return Channels.newChannel(SessionKeepAliveFilter.wrap(in, getRequest()));
                }

                @Override
                public void closeInputStream() throws IOException
                {
                    fis.closeInputStream();
                }

                @Override
                public @Nullable Date getLastModified()
                {
                    return lastModified;
                }
            };

            String notAllowedMsg = FileUtil.isAllowedFileName(name, true);
            if (StringUtils.isNotBlank(notAllowedMsg))
            {
                throw new DavException(WebdavStatus.SC_NOT_ACCEPTABLE, notAllowedMsg);
            }
            AntiVirusService avs = AntiVirusService.get();

            // if no virus checker, use input stream as is (POST requests are already scanned)
            if (null == avs)
            {
                _fis = keepalive;
                return;
            }

            // otherwise, save to temp directory, scan, return wrapper over saved file
            FileLike tmp = getTempUploadDir().resolveChild(GUID.makeGUID());
            fis.transferTo(tmp.toNioPathForWrite().toFile());

            ViewBackgroundInfo info = new ViewBackgroundInfo(getContainer(), getUser(), null);
            AntiVirusService.ScanResult result = avs.scan(new AntiVirusService.FileScannable(tmp.toNioPathForRead().toFile(), name), info);
            if (result.result == AntiVirusService.Result.OK)
            {
                _fis = new FileStream.FileFileStream(tmp, true);
            }
            else
            {
                // Delete the temp file that failed the virus scan
                tmp.delete();
                if (result.result == AntiVirusService.Result.CONFIGURATION_ERROR)
                    throw new ConfigurationException(result.message);
                else
                    throw new DavException(WebdavStatus.SC_BAD_REQUEST, result.message + ". " + AntiVirusService.MALICIOUS_FILE_ERROR_MESSAGE);
            }
        }

        /** Spools the body first, so a body that doesn't fill the range exactly leaves the file untouched */
        private void writeRange(RandomAccessFile raf, Range range, FileStream body) throws IOException, DavException
        {
            long length = range.end - range.start + 1;
            File spool = FileUtil.createTempFile("webdavRange", null);
            try
            {
                try (InputStream in = body.openInputStream(); OutputStream out = new FileOutputStream(spool))
                {
                    if (IOUtils.copyLarge(in, out, 0, length + 1) != length)
                        throw new DavException(WebdavStatus.SC_BAD_REQUEST, "The body must fill Content-Range exactly");
                }
                raf.seek(range.start);
                try (InputStream in = new FileInputStream(spool))
                {
                    byte[] buf = new byte[64 * 1024];
                    for (int n; (n = in.read(buf)) > 0; )
                        raf.write(buf, 0, n);
                }
                raf.getFD().sync();
            }
            finally
            {
                FileUtil.deleteTempFile(spool);
            }
        }

        FileStream getFileStream(String name) throws DavException, IOException
        {
            if (null == _fis)
            {
                final InputStream is = getRequest().getInputStream();
                String contentLength = getRequest().getHeader("Content-Length");
                long size = -1;
                try
                {
                    if (null != contentLength)
                        size = Long.parseLong(contentLength);
                }
                catch (NumberFormatException x)
                {
                    throw new DavException(WebdavStatus.SC_BAD_REQUEST, "Content-Length: " + contentLength);
                }
                // NOTE Mac Finder does not set content-length, but we don't really need it
                final long _size = size;
                final Date lastModified = getLastModifiedHeader();
                FileStream fis = new FileStream()
                {
                    @Override
                    public @Nullable Date getLastModified()
                    {
                        return lastModified;
                    }
                    @Override
                    public long getSize()
                    {
                        return _size;
                    }
                    @Override
                    public InputStream openInputStream()
                    {
                        return is;
                    }
                    @Override
                    public void closeInputStream()
                    {
                        /* */
                    }
                };
                setFileStream(fis, name);
            }
            return _fis;
        }

        @Override
        WebdavStatus doMethod() throws DavException, IOException, RedirectException
        {
            checkReadOnly();
            if (PremiumService.get().isFileUploadDisabled())
                throw new DavException(WebdavStatus.SC_METHOD_NOT_ALLOWED, "File upload is disabled");
            checkLocked();

            WebdavResource resource = getResource();
            if (resource == null)
                return notFound();
            checkPreconditions(resource);
            checkAllowedFileName(resource.getName(), !resource.isCollection());

            boolean exists = resource.exists();
            boolean overwrite = getOverwriteParameter(true);

            boolean deleteFileOnFail = false;
            boolean temp = false;

            if (exists && !resource.canWrite(getUser(),true) || !exists && !resource.canCreate(getUser(),true))
                return unauthorized(resource);
            checkLocked();
            if (resource.isCollectionType() || exists && resource.isCollection())
                throw new DavException(WebdavStatus.SC_METHOD_NOT_ALLOWED, "Cannot overwrite folder");

            // RFC 4918 Section 9.7.1: no implicit parent collections unless a LabKey client asks for them
            if (!exists)
            {
                Resource parent = resource.parent();
                if (Boolean.TRUE.equals(getBooleanParameter("createIntermediates")))
                    checkNewFolderNames(parent);
                else if (null == parent || !parent.isCollection())
                    throw new DavException(WebdavStatus.SC_CONFLICT, resource.getPath().getParent() + " is not a collection");
            }

            if (exists)
            {
                if (!overwrite)
                {
                    // allow finder to overwrite zero byte files without overwrite header
                    boolean finderException = HttpUtil.isMacFinder(getRequest()) && 0 == resource.getContentLength();
                    if (!finderException)
                        throw new DavException(WebdavStatus.SC_FILE_MATCH, "Cannot overwrite file");
                }
            }

            Range range = parseContentRange();
            RandomAccessFile raf = null;
            OutputStream os = null;

            try
            {
                if (!exists)
                {
                    temp = getTemporary();
                    if (temp)
                        markTempFile(resource);
                    deleteFileOnFail = true;
                }

                File file = resource.getFile();
                boolean isBrowserDev = getUser().isTrustedBrowserDev();
                if (range != null)
                {
                    if (resource.getContentType().startsWith("text/html") && !isBrowserDev)
                        throw new DavException(WebdavStatus.SC_FORBIDDEN, "Partial writing of html files is not allowed");
                    if (null != AntiVirusService.get())
                        throw new DavException(WebdavStatus.SC_FORBIDDEN, "Partial writing not supported with virus scanner enabled");
                    if (null == file)
                        return WebdavStatus.SC_NOT_IMPLEMENTED;
                    raf = new RandomAccessFile(file,"rw");
                    assert track(raf);
                    if (range.start > raf.length())
                        throw new DavException(WebdavStatus.SC_REQUESTED_RANGE_NOT_SATISFIABLE);
                    writeRange(raf, range, getFileStream(resource.getName()));
                    resource.notify(getViewContext(), "modified range " + range);
                }
                else
                {

                    if (resource.getContentType().startsWith("text/html") && !isBrowserDev)
                    {
                        ByteArrayOutputStream bos = new ByteArrayOutputStream(4 * 1025);
                        FileUtil.copyData(getFileStream(resource.getName()).openInputStream(), bos);
                        byte[] buf = bos.toByteArray();
                        String html = new String(buf, StringUtilsLabKey.DEFAULT_CHARSET);
                        List<String> errors = new ArrayList<>();
                        List<String> script = new ArrayList<>();
                        PageFlowUtil.validateHtml(html, errors, script);
                        if (!script.isEmpty())
                            throw new DavException(WebdavStatus.SC_FORBIDDEN, "User is not allowed to save script in html files.");
                        resource.copyFrom(getUser(), new FileStream.ByteArrayFileStream(buf));
                    }
                    else
                    {
                        try
                        {
                            resource.copyFrom(getUser(), getFileStream(resource.getName()));
                        }
                        catch (IOException io)
                        {
                            if (null != resource.getFile() && !resource.getFile().exists())
                                throw new DavException(WebdavStatus.SC_INTERNAL_SERVER_ERROR, "Can not create resource: " + resource.getPath(), io);
                            throw io;
                        }
                    }

                    if (!temp)
                    {
                        if (exists)
                        {
                            fireFileReplacedEvent(resource);
                        }
                        else
                        {
                            fireFileCreatedEvent(resource);
                        }
                    }
                }

                // if we got here then we succeeded
                deleteFileOnFail = false;
            }
            finally
            {
                getFileStream(resource.getName()).closeInputStream();
                close(os, "put action outputstream");
                close(raf, "put action outputdata");
                if (deleteFileOnFail)
                {
                    resource.delete(getUser());
                }

                if (_log.isDebugEnabled())
                {
                    File f = resource.getFile();
                    if (null != f && f.exists())
                        _log.debug("{} length={}", f.getName(), f.length());
                }
            }

            lockNullResources.remove(resource.getPath());
            if (exists && !overwrite) //TODO: review this
                return WebdavStatus.SC_OK;
            else
                return WebdavStatus.SC_CREATED;
        }
    }

    @Nullable
    private Date getLastModifiedHeader()
    {
        Date lastModified = null;
        String lastModifiedHeader = getRequest().getHeader("X-LABKEY-Last-Modified");
        if (lastModifiedHeader == null)
        {
            lastModifiedHeader = getRequest().getParameter("X-LABKEY-Last-Modified");
        }
        if (lastModifiedHeader != null)
        {
            try
            {
                lastModified = new Date(Long.parseLong(lastModifiedHeader));
            }
            catch (NumberFormatException ignored) {}
        }
        return lastModified;
    }

    @RequiresNoPermission
    public class DeleteAction extends DavAction
    {
        public DeleteAction()
        {
            super("DELETE");
        }

        @Override
        WebdavStatus doMethod() throws DavException, IOException
        {
            checkReadOnly();
            checkLocked();
            checkPreconditions(resolvePath());

            return deleteResource(getResourcePath());
        }
    }


    /**
     * Delete a resource.
     *
     * @param path      Path of the resource which is to be deleted
     * @return SC_NO_CONTENT indicates success
     */
    private WebdavStatus deleteResource(Path path) throws DavException, IOException
    {
        checkLocked(path);

        WebdavResource resource = resolvePath(path);
        boolean exists = resource != null && resource.exists();
        if (!exists)
            return notFound();

        List<String> messages = new ArrayList<>();
        if (!resource.canDelete(getUser(),true,messages))
            return unauthorized(resource, messages);

        if (!resource.isCollection())
        {
            if (!resource.delete(getUser()))
            {
                resource.notify(getViewContext(), "fileDeleteFailed");
                if (null != resource.getFile())
                    throw new ConfigurationException("Unable to delete resource: " + resource.getPath().toString());
                else
                    throw new DavException(WebdavStatus.SC_INTERNAL_SERVER_ERROR, "Unable to delete resource: " + resource.getPath().toString());
            }

            boolean temp = rmTempFile(resource);
            if (!temp)
            {
                fireFileDeletedEvent(resource);
            }
        }
        else
        {
            LinkedHashMap<Path,WebdavStatus> errorList = new LinkedHashMap<>();

            deleteCollection(resource, errorList);
            removeFromDataObject(resource);
            if (!resource.delete(getUser()))
            {
                resource.notify(getViewContext(), "dirDeleteFailed");
                errorList.put(resource.getPath(), WebdavStatus.SC_INTERNAL_SERVER_ERROR);
            }
            else
                resource.notify(getViewContext(), "deleted");
            if (!errorList.isEmpty())
                return sendReport(errorList);
        }

        // RFC 4918 Section 9.6: DELETE destroys locks rooted on the deleted resource
        removeLocksBelow(path);

        Container srcContainer = resource.getContainerId() == null ? null : ContainerManager.getForId(resource.getContainerId());
        clearWebfilesFileCache(srcContainer);

        return WebdavStatus.SC_NO_CONTENT;
    }

    // The following fire*Event() methods should be replaced with a full subscribe-notify implementation, but for now
    // just add to the method bodies
    private void fireFileReplacedEvent(WebdavResource resource)
    {
        long start = System.currentTimeMillis();
        resource.notify(getViewContext(), "replaced");
        updateIndexAndDataObject(resource);

        Container srcContainer = resource.getContainerId() == null ? null : ContainerManager.getForId(resource.getContainerId());
        clearWebfilesFileCache(srcContainer);

        java.nio.file.Path file = resource.getNioPath();
        if (null != file)
            FileContentService.get().fireFileReplacedEvent(file, getUser(), srcContainer);

        _log.debug("fireFileReplaceEvent: {}", DateUtil.formatDuration(System.currentTimeMillis() - start));
    }

    private void clearWebfilesFileCache(Container srcContainer)
    {
        if (srcContainer != null)
            WebFilesResolverImpl.get().invalidateCache(srcContainer.getParsedPath(), true);
    }

    private void fireFileCreatedEvent(WebdavResource resource)
    {
        long start = System.currentTimeMillis();
        resource.notify(getViewContext(), "created");
        updateIndexAndDataObject(resource);

        Container srcContainer = resource.getContainerId() == null ? null : ContainerManager.getForId(resource.getContainerId());
        java.nio.file.Path file = resource.getNioPath();
        if (null != file)
            FileContentService.get().fireFileCreateEvent(file, getUser(), srcContainer);
        _log.debug("fireFileCreatedEvent: {}", DateUtil.formatDuration(System.currentTimeMillis() - start));
    }

    private void updateIndexAndDataObject(WebdavResource resource)
    {
        addToIndex(resource);
        updateDataObject(resource);
    }

    private void updateDataObject(WebdavResource resource)
    {
        java.nio.file.Path file = resource.getNioPath();
        if (file != null)
        {
            Container c = resource.getContainerId() == null ? null : ContainerManager.getForId(resource.getContainerId());
            if (c != null)
            {
                ExpData data = ExperimentService.get().getExpDataByURL(file, c);

                if (data == null)
                {
                    data = ExperimentService.get().createData(c, UPLOADED_FILE);
                    data.setName(FileUtil.getFileName(file));
                    data.setDataFileURI(file.toUri());
                }
                if (data.getDataFileUrl() != null && data.getDataFileUrl().length() > ExperimentService.get().getTinfoData().getColumn("DataFileURL").getScale())
                {
                    // If the path is too long to store, bail out without creating an exp.data row
                    return;
                }
                data.save(getUser());

                if (getRequest().getParameter("description") != null)
                {
                    try
                    {
                        data.setComment(getUser(), getRequest().getParameter("description"));
                    }
                    catch (ValidationException ignored) {}
                }
            }
        }
    }

    private void fireFileDeletedEvent(WebdavResource resource)
    {
        long start = System.currentTimeMillis();
        resource.notify(getViewContext(), "deleted");
        removeFromIndex(resource);
        removeFromDataObject(resource);

        Container srcContainer = resource.getContainerId() == null ? null : ContainerManager.getForId(resource.getContainerId());
        java.nio.file.Path file = resource.getNioPath();
        if (null != file)
            FileContentService.get().fireFileDeletedEvent(file, getUser(), srcContainer);

        _log.debug("fireFileDeletedEvent: {}", DateUtil.formatDuration(System.currentTimeMillis() - start));
    }

    private void removeFromDataObject(WebdavResource resource)
    {
        Container c = resource.getContainerId() == null ? null : ContainerManager.getForId(resource.getContainerId());
        java.nio.file.Path file = resource.getNioPath();
        if (c != null && file != null)
        {
            ExpData data = ExperimentService.get().getExpDataByURL(file, c);
            if (data != null && ExperimentService.get().getRunsUsingDatas(Arrays.asList(data)).isEmpty())
            {
                data.delete(getUser());
            }
        }
    }


    /**
     * Deletes a collection.
     *
     * @param coll collection to be deleted
     * @param errorList Contains the list of the errors which occurred
     */
    private void deleteCollection(WebdavResource coll, Map<Path,WebdavStatus> errorList)
    {
        Path path = coll.getPath();

        _log.debug("Delete:{}", path);

        Collection<? extends WebdavResource> children = coll.list();
        List<String> outMessage = new ArrayList<>();

        for (WebdavResource child : children)
        {
            Path childName = child.getPath();

            if (LockResult.LOCKED == isLocked(childName))
            {
                errorList.put(childName, WebdavStatus.SC_LOCKED);
            }
            else
            {
                outMessage.clear();
                if (!child.canDelete(getUser(),true,outMessage))
                {
                    child.notify(getViewContext(), "fileDeleteFailed");
                    setLastError(new DavException(WebdavStatus.SC_FORBIDDEN, outMessage.isEmpty() ? null : outMessage.getFirst(), child.getPath()));
                    errorList.put(childName, WebdavStatus.SC_FORBIDDEN);
                    continue;
                }

                if (child.isCollection())
                    deleteCollection(child, errorList);

                try
                {
                    removeFromDataObject(child);
                    if (!child.delete(getUser()))
                        errorList.put(childName, WebdavStatus.SC_INTERNAL_SERVER_ERROR);
                }
                catch (IOException x)
                {
                    errorList.put(childName, WebdavStatus.SC_INTERNAL_SERVER_ERROR);
                }

                boolean temp = rmTempFile(child);
                if (!temp)
                {
                    child.notify(getViewContext(), "deleted");
                    removeFromIndex(child);
                }
                else
                {
                    child.notify(getViewContext(), "fileDeleteFailed");
                }
            }
        }
    }

    /**
     * Send a multistatus element containing a complete error report to the client.
     *
     * @param errors The errors to be displayed
     */
    private WebdavStatus sendReport(Map<Path,WebdavStatus> errors) throws IOException
    {
        WebdavResponse response = getResponse();
        response.setStatus(WebdavStatus.SC_MULTI_STATUS);

        String absoluteUri = getRequest().getRequestURI();
        Path relativePath = getResourcePath();

        XMLWriter generatedXML = new XMLWriter();
        generatedXML.writeXMLHeader();

        generatedXML.writeElement(null, "multistatus" + generateNamespaceDeclarations(), XMLWriter.OPENING);

        for (Path errorPath : errors.keySet())
        {
            WebdavStatus status = errors.get(errorPath);
            generatedXML.writeElement(null, "response", XMLWriter.OPENING);
            generatedXML.writeElement(null, "href", XMLWriter.OPENING);
            String toAppend = relativePath.relativize(errorPath).toString();
            if (!toAppend.startsWith("/"))
                toAppend = "/" + toAppend;
            generatedXML.writeText(absoluteUri + toAppend);
            generatedXML.writeElement(null, "href", XMLWriter.CLOSING);
            generatedXML.writeElement(null, "status", XMLWriter.OPENING);
            if (status == WebdavStatus.SC_CONFLICT)
                generatedXML.writeText("HTTP/1.1 " + status.code);    // litmus doesn't want the string...
            else
                generatedXML.writeText("HTTP/1.1 " + status.toString());
            generatedXML.writeElement(null, "status", XMLWriter.CLOSING);
            generatedXML.writeElement(null, "response", XMLWriter.CLOSING);
        }

        generatedXML.writeElement(null, "multistatus", XMLWriter.CLOSING);

        Writer writer = response.getWriter();
        writer.write(generatedXML.toString());
        close(writer, "response writer");
        return WebdavStatus.SC_MULTI_STATUS;
    }


    @RequiresNoPermission
    public class TraceAction extends DavAction
    {
        public TraceAction()
        {
            super("TRACE");
        }
    }


    @RequiresNoPermission
    public class PropPatchAction extends DavAction
    {
        public PropPatchAction()
        {
            super("PROPPATCH");
        }

        @Override
        WebdavStatus doMethod() throws DavException, IOException
        {
            checkReadOnly();
            checkLocked();

            WebdavResource resource = resolvePath();
            if (null == resource || !resource.exists())
                return notFound();
            if (!resource.canWrite(getUser(), true))
                return unauthorized(resource);
            checkPreconditions(resource);

            List<PropUpdate> updates = parsePropertyUpdate();
            Map<PropUpdate, WebdavStatus> results = new LinkedHashMap<>();
            Long lastModified = null;
            for (PropUpdate u : updates)
            {
                WebdavStatus status = WebdavStatus.SC_FORBIDDEN;
                if (u.set() && WIN32_NAMESPACE.equals(u.namespace()) && WIN32_PROPERTIES.contains(u.name()))
                {
                    status = WebdavStatus.SC_OK;
                    if (WIN32_LAST_MODIFIED.equals(u.name()))
                    {
                        lastModified = parseWin32Time(u.value());
                        if (null == lastModified)
                            status = WebdavStatus.SC_CONFLICT;
                    }
                }
                results.put(u, status);
            }

            // RFC 4918 Section 9.2: all or nothing, and the rest report 424
            boolean failed = results.values().stream().anyMatch(st -> st != WebdavStatus.SC_OK);
            if (failed)
                results.replaceAll((_, st) -> st == WebdavStatus.SC_OK ? WebdavStatus.SC_FAILED_DEPENDENCY : st);
            else if (null != lastModified)
                resource.setLastModified(lastModified);

            Writer writer = getResponse().getWriter();
            assert track(writer);
            try
            {
                XMLResourceWriter resourceWriter = new XMLResourceWriter(writer);
                resourceWriter.beginResponse(getResponse());
                XMLWriter xml = resourceWriter.xml;
                xml.writeElement(null, "response", XMLWriter.OPENING);
                xml.writeElement(null, "href", XMLWriter.OPENING);
                xml.writeText(davHref(resource));
                xml.writeElement(null, "href", XMLWriter.CLOSING);
                for (WebdavStatus status : new LinkedHashSet<>(results.values()))
                {
                    xml.writeElement(null, "propstat", XMLWriter.OPENING);
                    xml.writeElement(null, "prop", XMLWriter.OPENING);
                    for (Map.Entry<PropUpdate, WebdavStatus> e : results.entrySet())
                        if (e.getValue() == status)
                            writePropName(xml, e.getKey());
                    xml.writeElement(null, "prop", XMLWriter.CLOSING);
                    xml.writeElement(null, "status", XMLWriter.OPENING);
                    xml.writeText("HTTP/1.1 " + status);
                    xml.writeElement(null, "status", XMLWriter.CLOSING);
                    xml.writeElement(null, "propstat", XMLWriter.CLOSING);
                }
                xml.writeElement(null, "response", XMLWriter.CLOSING);
                resourceWriter.endResponse();
                resourceWriter.sendData();
                return WebdavStatus.SC_MULTI_STATUS;
            }
            finally
            {
                close(writer, "response writer");
            }
        }

        /** RFC 4918 Section 14.19: propertyupdate holds set and remove instructions, applied in document order */
        private List<PropUpdate> parsePropertyUpdate() throws DavException, IOException
        {
            Document document;
            try
            {
                document = XmlBeansUtil.newDocumentBuilder().parse(new InputSource(getRequest().getInputStream()));
            }
            catch (SAXException | ParserConfigurationException x)
            {
                throw new DavException(WebdavStatus.SC_BAD_REQUEST, "Malformed propertyupdate");
            }
            Element root = document.getDocumentElement();
            if (!isDav(root, "propertyupdate"))
                throw new DavException(WebdavStatus.SC_BAD_REQUEST, "Expected propertyupdate");

            List<PropUpdate> updates = new ArrayList<>();
            for (Element instruction : childElements(root))
            {
                boolean set = isDav(instruction, "set");
                if (!set && !isDav(instruction, "remove"))
                    continue;
                for (Element prop : childElements(instruction))
                    if (isDav(prop, "prop"))
                        for (Element property : childElements(prop))
                            updates.add(new PropUpdate(set, Objects.toString(property.getNamespaceURI(), ""), property.getLocalName(), property.getTextContent()));
            }
            if (updates.isEmpty())
                throw new DavException(WebdavStatus.SC_BAD_REQUEST, "No properties to update");
            return updates;
        }

        private void writePropName(XMLWriter xml, PropUpdate u)
        {
            if (DAV_NAMESPACE.equals(u.namespace()))
                xml.writeElement(null, u.name(), XMLWriter.NO_CONTENT);
            else if (u.namespace().isEmpty())
                xml.writeElement(null, u.name() + " xmlns=\"\"", XMLWriter.NO_CONTENT);
            else
                xml.writeElement("ns0", PageFlowUtil.filter(u.namespace()), u.name(), XMLWriter.NO_CONTENT);
        }
    }

    private static final String DAV_NAMESPACE = "DAV:";
    // Windows Explorer sets these on every upload and treats any failure as a failed upload (Issue 33197); only the modified time is kept
    private static final String WIN32_NAMESPACE = "urn:schemas-microsoft-com:";
    private static final String WIN32_LAST_MODIFIED = "Win32LastModifiedTime";
    private static final Set<String> WIN32_PROPERTIES = Set.of(WIN32_LAST_MODIFIED, "Win32CreationTime", "Win32LastAccessTime", "Win32FileAttributes");

    private record PropUpdate(boolean set, String namespace, String name, String value) {}

    private static boolean isDav(Element e, String localName)
    {
        return DAV_NAMESPACE.equals(e.getNamespaceURI()) && localName.equals(e.getLocalName());
    }

    private static List<Element> childElements(Element parent)
    {
        List<Element> elements = new ArrayList<>();
        for (Node n = parent.getFirstChild(); null != n; n = n.getNextSibling())
            if (n instanceof Element e)
                elements.add(e);
        return elements;
    }

    /** @return millis, or null when the value isn't an RFC 1123 date such as "Tue, 23 Oct 2018 00:53:45 GMT" */
    private static @Nullable Long parseWin32Time(String value)
    {
        try
        {
            return DateUtil.parseDateTime(value.trim(), "EEE, dd MMM yyyy HH:mm:ss zzz").getTime();
        }
        catch (ConversionException | ParseException x)
        {
            return null;
        }
    }

    @RequiresNoPermission
    public class CopyAction extends DavAction
    {
        public CopyAction()
        {
            super("COPY");
        }

        @Override
        WebdavStatus doMethod() throws DavException, IOException
        {
            checkReadOnly();
            checkLocked(getDestinationPath());
            checkPreconditions(resolvePath());

            var depth = getDepthParameter(Integer.MAX_VALUE, Integer.MAX_VALUE, true);
            return copyResource(depth.getKey());
        }
    }


    @RequiresNoPermission
    public class MoveAction extends DavAction
    {
        public MoveAction()
        {
            super("MOVE");
        }

        @Override
        WebdavStatus doMethod() throws DavException, IOException
        {
            checkReadOnly();
            checkLocked();

            Path destinationPath = getDestinationPath();
            if (destinationPath == null)
                throw new DavException(WebdavStatus.SC_BAD_REQUEST);

            WebdavResource src = resolvePath();
            checkPreconditions(src);
            if (null == src || !src.exists())
                return notFound();

            WebdavResource dest = resolvePath(destinationPath);
            if (null == dest || dest.getPath().equals(src.getPath()))
                throw new DavException(WebdavStatus.SC_FORBIDDEN);
            checkAllowedFileName(dest.getName(), !src.isCollection());
            if (src.isCollection())
                checkFolderName(dest.getName());

            // RFC 4918 Section 7.5, 9.9.4: every lock the MOVE touches needs its token, not just the source's
            checkLockedBelow(src.getPath());
            checkLockedBelow(destinationPath);

            boolean overwrite = getOverwriteParameter(COPY_MOVE_OVERWRITE_DEFAULT);
            boolean exists = dest.exists();

            if (!src.canRead(getUser(), true))
                return unauthorized(src);
            // MOVE removes the resource from the source location, so confirm the caller could delete it there.
            if (!src.canMove(getUser()))
                return unauthorized(src);
            if (exists && !dest.canWrite(getUser(),true) || !exists && !dest.canCreate(getUser(),true))
                return unauthorized(dest);

            if (destinationPath.isDirectory() && src.isFile())
            {
                return WebdavStatus.SC_NO_CONTENT;
            }

            // RFC 4918 Section 9.9.4: no implicit parent collections at the destination
            Resource destParent = dest.parent();
            if (null == destParent || !destParent.isCollection())
                throw new DavException(WebdavStatus.SC_CONFLICT, destinationPath.getParent() + " is not a collection");

            // Don't allow creating text/html via rename (circumventing script checking)
            if (!isSafeCopy(src,dest))
                throw new DavException(WebdavStatus.SC_FORBIDDEN, "Cannot create 'text/html' file using move.");

            if (exists)
            {
                if (!overwrite)
                    throw new DavException(WebdavStatus.SC_PRECONDITION_FAILED);
                if (dest.isCollection())
                {
                    if (!_overwriteCollection || !src.isCollection())
                        throw new DavException(WebdavStatus.SC_FORBIDDEN, "Cannot overwrite folder");
                    WebdavStatus ret = deleteResource(destinationPath);
                    if (ret != WebdavStatus.SC_NO_CONTENT)
                        return ret;
                }
            }

            //Remember source children prior to move so we can remove from index. Issue #39696
            Collection<? extends WebdavResource> movedChildren = null;
            if (src.isCollection())
                movedChildren = src.list();

            // File based
            File srcFile = src.getFile();
            File destFile = dest.getFile();
            if (srcFile != null && destFile != null)
            {
                File tmp = null;
                try
                {
                    if (destFile.exists())
                    {
                        WebdavResource parent = (WebdavResource)dest.parent();
                        tmp = FileUtil.appendName(parent.getFile(), "~rename" + GUID.makeHash() + "~" + dest.getName());
                        markTempFile(tmp);
                        if (!destFile.renameTo(tmp))
                            throw new ConfigurationException("Could not remove destination: " + dest.getPath());
                    }
                    // NOTE: destFile get's marked temp even if renameTo fails, this is OK for our uses or Temporary=T (always uniquified names)
                    if (getTemporary())
                        markTempFile(dest);
                    try
                    {
                        if (srcFile.isDirectory())
                        {
                            FileUtils.moveDirectory(srcFile, destFile);
                        }
                        else
                        {
                            FileUtils.moveFile(srcFile, destFile);
                        }
                    }
                    catch (IOException ex)
                    {
                        if (null != tmp)
                            tmp.renameTo(destFile);
                        throw new ConfigurationException("Could not move source:" + src.getPath(), ex);
                    }
                }
                finally
                {
                    if (null != tmp)
                    {
                        tmp.delete();
                        rmTempFile(tmp);
                    }
                }
            }
            // Stream based
            else
            {
                if (getTemporary())
                    markTempFile(dest);
                dest.moveFrom(getUser(),src);
            }

            // FileSystemResource caches file/directory/exists status, we need to reload the object
            WebdavResource destReload = resolvePath(destinationPath, true);
            if (null != destReload)
                dest = destReload;

            if (rmTempFile(src))
            {
                fireFileCreatedEvent(dest);
            }
            else
            {
                fireFileMovedEvent(dest, src, movedChildren);
            }

            // RFC 4918 Section 7.6: locks don't travel with the resource, and the replaced destination's are gone too
            removeLocksBelow(src.getPath());
            removeLocksBelow(destinationPath);

            return exists ? WebdavStatus.SC_OK : WebdavStatus.SC_CREATED;
        }
    }

    private void fireFileMovedEvent(@NotNull WebdavResource dest, @NotNull WebdavResource src, @Nullable Collection<? extends WebdavResource> movedChildren)
    {
        long start = System.currentTimeMillis();
        src.notify(getViewContext(), null == dest.getFile() ? "deleted" : "deleted: moved to " + dest.getFile().getPath());
        dest.notify(getViewContext(), null == src.getFile() ? "created" : "created: moved from " + src.getFile().getPath());

        Container srcContainer = src.getContainerId() == null ? null : ContainerManager.getForId(src.getContainerId());

        java.nio.file.Path srcPath = src.getNioPath();
        java.nio.file.Path destPath = dest.getNioPath();
        if (srcPath != null && destPath != null)
        {
            FileContentService.get().fireFileMoveEvent(srcPath, destPath, getUser(), srcContainer);
        }

        removeFromIndex(src);
        if (movedChildren != null)
            movedChildren.forEach(this::removeFromIndex);

        addToIndex(dest);
        if (dest.isCollection() && dest.list() != null)
            dest.list().forEach(this::addToIndex);

        _log.debug("fireFileMovedEvent: {}", DateUtil.formatDuration(System.currentTimeMillis() - start));
    }

    boolean isSafeCopy(WebdavResource src, WebdavResource dest)
    {
        // Don't allow creating text/html via rename (circumventing script checking)
        if (src.isFile() && !getUser().isTrustedBrowserDev())
        {
            String contentTypeSrc = Objects.toString(src.getContentType(),"");
            String contentTypeDest = Objects.toString(dest.getContentType(),"");
            if (contentTypeDest.startsWith("text/html") && !contentTypeDest.equals(contentTypeSrc))
                return false;
        }
        return true;
    }


    // should probably be scoped to resolver?
    // each collection is syncrhonized which is good for isLocked()
    // however, modifying locks should use the lockingLock
    private static final Object lockingLock = new Object();
    private static final Map<Path,List<Path>> lockNullResources = Collections.synchronizedMap(new HashMap<>());
    private static final Map<Path,LockInfo> resourceLocks = Collections.synchronizedMap(new HashMap<>());
    private static final List<LockInfo> collectionLocks = Collections.synchronizedList(new ArrayList<>());
    private static final AtomicInteger lockCounter = new AtomicInteger(); // helps with debugging
    private static final int maxDepth = 3;


    @RequiresNoPermission
    public class LockAction extends DavAction
    {
        public LockAction()
        {
            super("LOCK");
        }

        @Override
        WebdavStatus doMethod() throws DavException, IOException, RedirectException
        {
            // GH Issue 1392: a lock blocks everyone else's writes, so taking one requires write access and a login
            WebdavResource resource = resolvePath();
            if (resource == null)
                return notFound();
            if (getUser().isGuest())
                return unauthorized(resource);
            if (resource.exists() ? !resource.canWrite(getUser(), true) : !resource.canCreate(getUser(), true))
                return unauthorized(resource);

            if (isStaticContent(getResourcePath()))
            {
                return getResponse().sendError(WebdavStatus.SC_FORBIDDEN);
            }

            Path path1 = getResourcePath();
//            _log.info("LOCK " + path1.toString()); // TODO: TEMP logging

            LockInfo lock = new LockInfo();

            // Parsing lock request

            // Parsing depth header

            String depthStr = getRequest().getHeader("Depth");

            if (depthStr == null)
            {
                lock.depth = maxDepth;
            }
            else
            {
                if (depthStr.equals("0"))
                {
                    lock.depth = 0;
                }
                else
                {
                    lock.depth = maxDepth;
                }
            }

            int lockDuration = parseLockTimeout(getRequest().getHeader("Timeout"));
            lock.expiresAt = System.currentTimeMillis() + lockDuration * 1000L;

            int lockRequestType = LOCK_CREATION;
            boolean created = false;

            Node lockInfoNode = null;


            try
            {
                DocumentBuilder documentBuilder = XmlBeansUtil.newDocumentBuilder();
                Document document = documentBuilder.parse(new InputSource(getRequest().getInputStream()));

                // Get the root element of the document
                Element rootElement = document.getDocumentElement();
                lockInfoNode = rootElement;
            }
            catch (IOException | SAXException | ParserConfigurationException e)
            {
                lockRequestType = LOCK_REFRESH;
            }

            if (lockInfoNode != null)
            {
                // Reading lock information

                NodeList childList = lockInfoNode.getChildNodes();

                Node lockScopeNode = null;
                Node lockTypeNode = null;
                Node lockOwnerNode = null;

                for (int i = 0; i < childList.getLength(); i++)
                {
                    Node currentNode = childList.item(i);
                    switch (currentNode.getNodeType())
                    {
                        case Node.TEXT_NODE:
                            break;
                        case Node.ELEMENT_NODE:
                            String nodeName = currentNode.getNodeName();
                            if (nodeName.endsWith("lockscope"))
                            {
                                lockScopeNode = currentNode;
                            }
                            if (nodeName.endsWith("locktype"))
                            {
                                lockTypeNode = currentNode;
                            }
                            if (nodeName.endsWith("owner"))
                            {
                                lockOwnerNode = currentNode;
                            }
                            break;
                    }
                }

                if (lockScopeNode != null)
                {

                    childList = lockScopeNode.getChildNodes();
                    for (int i = 0; i < childList.getLength(); i++)
                    {
                        Node currentNode = childList.item(i);
                        switch (currentNode.getNodeType())
                        {
                            case Node.TEXT_NODE:
                                break;
                            case Node.ELEMENT_NODE:
                                String tempScope = currentNode.getNodeName();
                                if (tempScope.indexOf(':') != -1)
                                {
                                    lock.scope = tempScope.substring
                                            (tempScope.indexOf(':') + 1);
                                }
                                else
                                {
                                    lock.scope = tempScope;
                                }
                                break;
                        }
                    }

                    if (lock.scope == null)
                    {
                        // Bad request
                        getResponse().setStatus(WebdavStatus.SC_BAD_REQUEST);
                    }
                }
                else
                {
                    // Bad request
                    getResponse().setStatus(WebdavStatus.SC_BAD_REQUEST);
                }

                if (lockTypeNode != null)
                {

                    childList = lockTypeNode.getChildNodes();
                    for (int i = 0; i < childList.getLength(); i++)
                    {
                        Node currentNode = childList.item(i);
                        switch (currentNode.getNodeType())
                        {
                            case Node.TEXT_NODE:
                                break;
                            case Node.ELEMENT_NODE:
                                String tempType = currentNode.getNodeName();
                                if (tempType.indexOf(':') != -1)
                                {
                                    lock.type = tempType.substring(tempType.indexOf(':') + 1);
                                }
                                else
                                {
                                    lock.type = tempType;
                                }
                                break;
                        }
                    }

                    if (lock.type == null)
                    {
                        // Bad request
                        getResponse().setStatus(WebdavStatus.SC_BAD_REQUEST);
                    }

                }
                else
                {
                    // Bad request
                    getResponse().setStatus(WebdavStatus.SC_BAD_REQUEST);
                }

                if (lockOwnerNode != null)
                {
                    childList = lockOwnerNode.getChildNodes();
                    for (int i = 0; i < childList.getLength(); i++)
                    {
                        Node currentNode = childList.item(i);
                        switch (currentNode.getNodeType())
                        {
                            case Node.TEXT_NODE:
                                lock.owner += currentNode.getNodeValue();
                                break;
                            case Node.ELEMENT_NODE:
                            {
                                XMLWriter domWriter = new XMLWriter();
//                                domWriter.setQualifiedNames(false);
                                domWriter.print(currentNode);
                                domWriter.sendData();
                                lock.owner += domWriter.toString();
                                break;
                            }
                        }
                    }

                    if (lock.owner == null)
                    {
                        // Bad request
                        getResponse().setStatus(WebdavStatus.SC_BAD_REQUEST);
                    }
                }
                else
                {
                    lock.owner = "";
                }
            }

            Path path = getResourcePath();
            lock.path = path;

            if (lockRequestType == LOCK_CREATION)
            {
                // RFC 4918 Section 6.1/6.2: a new lock needs no other lock's token, it just can't conflict: shared locks coexist
                for (LockInfo existing : locksCovering(lock.path))
                    if (existing.isExclusive() || lock.isExclusive())
                        return getResponse().sendError(WebdavStatus.SC_LOCKED);

                // Generating lock id, lockCounter is just for human debugging
                // the { } are just for quick validation of lock-token header
                String lockToken = "{" + lockCounter.incrementAndGet() + "_" + GUID.makeHash(path.toString()) + "}";

                if (resource.isCollection() && (lock.depth == maxDepth))
                {
                    // Locking a collection (and all its member resources)

                    // Checking if a child resource of this collection is
                    // already locked
                    ArrayList<Path> lockPaths = new ArrayList<>();
                    for (LockInfo currentLock : collectionLocks.toArray(new LockInfo[0]))
                    {
                        if (currentLock.hasExpired())
                        {
                            removeLock(currentLock.path);
                            continue;
                        }
                        if ((currentLock.path.startsWith(lock.path)) &&
                                ((currentLock.isExclusive()) ||
                                        (lock.isExclusive())))
                        {
                            // A child collection of this collection is locked
                            lockPaths.add(currentLock.path);
                        }
                    }
                    for (LockInfo currentLock : resourceLocks.values().toArray(new LockInfo[0]))
                    {
                        if (currentLock.hasExpired())
                        {
                            removeLock(currentLock.path);
                            continue;
                        }
                        if ((currentLock.path.startsWith(lock.path)) &&
                                ((currentLock.isExclusive()) ||
                                        (lock.isExclusive())))
                        {
                            // A child resource of this collection is locked
                            lockPaths.add(currentLock.path);
                        }
                    }

                    if (!lockPaths.isEmpty())
                    {
                        // One of the child paths was locked
                        // We generate a multistatus error report

                        getResponse().setStatus(WebdavStatus.SC_CONFLICT);

                        XMLWriter generatedXML = new XMLWriter();
                        generatedXML.writeXMLHeader();

                        generatedXML.writeElement("D", DEFAULT_NAMESPACE,
                                "multistatus", XMLWriter.OPENING);

                        for (Path lockPath : lockPaths)
                        {
                            generatedXML.writeElement("D", "response", XMLWriter.OPENING);
                            generatedXML.writeElement("D", "href", XMLWriter.OPENING);
                            generatedXML.writeText(getRequest().getContextPath() + lockPath.encode(null, null, DavController::encodePathSegment));
                            generatedXML.writeElement("D", "href", XMLWriter.CLOSING);
                            generatedXML.writeElement("D", "status", XMLWriter.OPENING);
                            generatedXML.writeText("HTTP/1.1 " + WebdavStatus.SC_LOCKED + " " + WebdavStatus.SC_LOCKED.message);
                            generatedXML.writeElement("D", "status", XMLWriter.CLOSING);
                            generatedXML.writeElement("D", "response", XMLWriter.CLOSING);
                        }

                        generatedXML.writeElement("D", "multistatus", XMLWriter.CLOSING);

                        Writer writer = getResponse().getWriter();
                        writer.write(generatedXML.toString());
                        close(writer, "lock writer");

                        return WebdavStatus.SC_CONFLICT;
                    }

                    boolean addLock = true;


                    synchronized (lockingLock)
                    {
                        // Checking if there is already a shared lock on this path
                        for (LockInfo currentLock : collectionLocks.toArray(new LockInfo[0]))
                        {
                            if (currentLock.path.equals(lock.path))
                            {
                                if (currentLock.isExclusive())
                                {
                                    return getResponse().sendError(WebdavStatus.SC_LOCKED);
                                }
                                else
                                {
                                    if (lock.isExclusive())
                                    {
                                        return getResponse().sendError(WebdavStatus.SC_LOCKED);
                                    }
                                }

                                currentLock.tokens.put(lockToken, getUser().getUserId());
                                lock = currentLock;
                                addLock = false;
                            }
                        }

                        if (addLock)
                        {
                            lock.tokens.put(lockToken, getUser().getUserId());
                            collectionLocks.add(lock);
                        }
                    } // synchronized
                    getResponse().addLockToken(lockToken);
                }
                else
                {
                    // Locking a single resource

                    synchronized (lockingLock)
                    {
                        // Retrieving an already existing lock on that resource
                        LockInfo presentLock = resourceLocks.get(lock.path);
                        if (presentLock != null)
                        {

                            if ((presentLock.isExclusive()) || (lock.isExclusive()))
                            {
                                // If either lock is exclusive, the lock can't be
                                // granted
                                return getResponse().sendError(WebdavStatus.SC_LOCKED);
                            }
                            else
                            {
                                presentLock.tokens.put(lockToken, getUser().getUserId());
                                lock = presentLock;
                            }
                        }
                        else
                        {

                            // RFC 4918 Section 7.3: LOCK of an unmapped URL creates a locked empty resource
                            if (!resource.exists())
                            {
                                createEmptyResource(resource);
                                created = true;
                            }
                            lock.tokens.put(lockToken, getUser().getUserId());
                            resourceLocks.put(lock.path, lock);
                        }
                    } // synchronized
                    // RFC 4918 Section 10.5: every new lock, including one joining a shared lock, returns its token
                    getResponse().addLockToken(lockToken);
                }
            }

            if (lockRequestType == LOCK_REFRESH)
            {
                Set<String> submitted = getSubmittedTokens();
                boolean renewed = false;

                synchronized (lockingLock)
                {
                    // Checking resource locks
                    LockInfo toRenew = resourceLocks.get(path);

                    if (toRenew != null && toRenew.isSubmittedBy(submitted, getUser()))
                    {
                        toRenew.expiresAt = lock.expiresAt;
                        lock = toRenew;
                        renewed = true;
                    }

                    // RFC 4918 Section 9.10.2: a collection lock may be refreshed through any resource in its scope
                    for (LockInfo toRenewColl : collectionLocks.toArray(new LockInfo[0]))
                    {
                        if (path.startsWith(toRenewColl.path) && toRenewColl.isSubmittedBy(submitted, getUser()))
                        {
                            toRenewColl.expiresAt = lock.expiresAt;
                            lock = toRenewColl;
                            renewed = true;
                        }
                    }
                }

                // RFC 4918 Section 10.4.3: an If header naming no current lock is false
                if (!renewed)
                    throw new DavException(WebdavStatus.SC_PRECONDITION_FAILED, "No lock to refresh");
            }

            // Set the status, then generate the XML response containing
            // the lock information
            XMLWriter generatedXML = new XMLWriter();
            generatedXML.writeXMLHeader();
            generatedXML.writeElement("D", DEFAULT_NAMESPACE, "prop",
                    XMLWriter.OPENING);

            generatedXML.writeElement("D", "lockdiscovery", XMLWriter.OPENING);

            lock.toXML(generatedXML, "D", lock.tokensCreatedBy(getUser()));

            generatedXML.writeElement("D", "lockdiscovery", XMLWriter.CLOSING);

            generatedXML.writeElement("D", "prop", XMLWriter.CLOSING);

            // RFC 4918 Section 9.10.6: set before the body commits the response
            WebdavStatus status = created ? WebdavStatus.SC_CREATED : WebdavStatus.SC_OK;
            getResponse().setStatus(status);
            getResponse().setContentType("text/xml; charset=UTF-8");
            Writer writer = getResponse().getWriter();
            writer.write(generatedXML.toString());
            close(writer, "lock writer");

            if (_log.isDebugEnabled())
                _log.debug("lock: {}", lock);

            return status;
        }
    }


    @RequiresNoPermission
    public class UnlockAction extends DavAction
    {
        public UnlockAction()
        {
            super("UNLOCK");
        }

        @Override
        WebdavStatus doMethod() throws DavException, IOException
        {
            if (isStaticContent(getResourcePath()))
            {
                return getResponse().sendError(WebdavStatus.SC_FORBIDDEN);
            }

            Path path = getResourcePath();
            String lockTokenHeader = getLockTokenHeader();
            if (null == lockTokenHeader)
                throw new DavException(WebdavStatus.SC_BAD_REQUEST, "UNLOCK requires a Lock-Token header");

            _log.debug("lock token: {}", lockTokenHeader);

            // RFC 4918 Section 9.11.1: the token must name a lock covering the Request-URI, and only its creator or an admin may remove it
            Integer creator = locksCovering(path).stream()
                    .map(lock -> lock.tokens.get(Strings.CS.removeStart(lockTokenHeader, LOCK_TOKEN_SCHEME)))
                    .filter(Objects::nonNull)
                    .findFirst().orElse(null);
            if (null == creator)
                return sendPreconditionError(WebdavStatus.SC_CONFLICT, "lock-token-matches-request-uri");
            if (creator != getUser().getUserId() && !canRemoveAnyLock())
                throw new DavException(WebdavStatus.SC_FORBIDDEN, "Only the lock's creator or an administrator may remove it");

            // Checking resource locks

            synchronized (lockingLock)
            {
                LockInfo lock = resourceLocks.get(path);
                if (lock != null)
                {
                    lock.tokens.keySet().removeIf(token -> lockTokenHeader.equals(LOCK_TOKEN_SCHEME + token));

                    if (lock.tokens.isEmpty())
                    {
                        resourceLocks.remove(path);
                        // Removing any lock-null resource which would be present
                        lockNullResources.remove(path);
                    }

                }

                // Checking inheritable collection locks

                // RFC 4918 Section 9.11: the Request-URI may be any resource within the lock's scope
                for (LockInfo lockColl : collectionLocks.toArray(new LockInfo[0]))
                {
                    if (path.startsWith(lockColl.path))
                    {
                        lockColl.tokens.keySet().removeIf(token -> lockTokenHeader.equals(LOCK_TOKEN_SCHEME + token));

                        if (lockColl.tokens.isEmpty())
                        {
                            collectionLocks.remove(lockColl);
                            // Removing any lock-null resource which would be present
                            lockNullResources.remove(path);
                        }

                    }
                }
            }// syncronized

            return getResponse().setStatus(WebdavStatus.SC_NO_CONTENT);
        }

        private boolean canRemoveAnyLock()
        {
            WebdavResource resource = resolvePath();
            Container c = null == resource || null == resource.getContainerId() ? null : ContainerManager.getForId(resource.getContainerId());
            return null != c ? c.hasPermission(getUser(), AdminPermission.class) : getUser().hasSiteAdminPermission();
        }
    }


    enum LockResult
    {
        NOT_LOCKED,
        HAS_LOCK,
        LOCKED
    }


    private static final String LOCK_TOKEN_SCHEME = "opaquelocktoken:";

    private @Nullable IfHeader _ifHeader;
    private @Nullable String _ifHeaderError;
    private boolean _ifHeaderParsed;

    private @Nullable IfHeader getIfHeader()
    {
        if (!_ifHeaderParsed)
        {
            _ifHeaderParsed = true;
            try
            {
                _ifHeader = IfHeader.parse(getRequest().getHeader("If"));
            }
            catch (IllegalArgumentException x)
            {
                _ifHeaderError = x.getMessage();
            }
        }
        return _ifHeader;
    }

    /** RFC 4918 Section 10.4.3: 412 when the If header is false */
    private void checkIfHeader() throws DavException
    {
        IfHeader ifHeader = getIfHeader();
        if (null != _ifHeaderError)
            throw new DavException(WebdavStatus.SC_BAD_REQUEST, _ifHeaderError);
        if (null != ifHeader && !ifHeader.evaluate(this::getIfResourceState))
            throw new DavException(WebdavStatus.SC_PRECONDITION_FAILED, "If header is false");
    }

    private IfHeader.ResourceState getIfResourceState(@Nullable String resourceTag)
    {
        Path path = null == resourceTag ? getResourcePath() : pathFromUri(resourceTag);
        if (null == path)
            return new IfHeader.ResourceState(null, Set.of());
        WebdavResource r = resolvePath(path);
        String eTag = null != r && r.exists() && r.canRead(getUser(), false) ? r.getETag(true) : null;
        Set<String> tokens = new HashSet<>();
        for (LockInfo lock : locksCovering(path))
            for (String token : lock.tokens.keySet())
                tokens.add(LOCK_TOKEN_SCHEME + token);
        return new IfHeader.ResourceState(eTag, tokens);
    }

    /** The resource path of a Resource-Tag, which may be an absolute URI or an absolute path */
    private @Nullable Path pathFromUri(String uri)
    {
        try
        {
            String raw = new URI(uri).getRawPath();
            if (null == raw)
                return null;
            String decoded = PageFlowUtil.decode(raw);
            String contextPath = getRequest().getContextPath();
            if (StringUtils.isNotEmpty(contextPath) && decoded.startsWith(contextPath + "/"))
                decoded = decoded.substring(contextPath.length());
            return Path.parse(decoded).normalize();
        }
        catch (URISyntaxException x)
        {
            return null;
        }
    }

    /** The URI in the Lock-Token header, or null when there is none; 400 when it is malformed (RFC 4918 Section 10.5) */
    private @Nullable String getLockTokenHeader() throws DavException
    {
        String header = getRequest().getHeader("Lock-Token");
        if (null == header)
            return null;
        try
        {
            return IfHeader.parseCodedUrl(header);
        }
        catch (IllegalArgumentException x)
        {
            throw new DavException(WebdavStatus.SC_BAD_REQUEST, x.getMessage());
        }
    }

    /** RFC 4918 Section 7.5, 10.4.1: a token is submitted by appearing exactly in If, or in UNLOCK's Lock-Token */
    private Set<String> getSubmittedTokens()
    {
        Set<String> tokens = new HashSet<>();
        IfHeader ifHeader = getIfHeader();
        if (null != ifHeader)
            tokens.addAll(ifHeader.getStateTokens());
        try
        {
            String lockToken = getLockTokenHeader();
            if (null != lockToken)
                tokens.add(lockToken);
        }
        catch (DavException ignored)
        {
            // UNLOCK reports a malformed Lock-Token; elsewhere it submits nothing
        }
        return tokens;
    }

    /** LOCKED when any lock covering {@code path} lacks a submitted token (RFC 4918 Section 7.5) */
    private LockResult isLocked(Path path)
    {
        List<LockInfo> locks = locksCovering(path);
        if (locks.isEmpty())
            return LockResult.NOT_LOCKED;
        Set<String> submitted = getSubmittedTokens();
        for (LockInfo lock : locks)
        {
            if (!lock.isSubmittedBy(submitted, getUser()))
            {
                _log.debug("LOCKED {} by {}", path, lock.path);
                return LockResult.LOCKED;
            }
        }
        return LockResult.HAS_LOCK;
    }


    private void removeLock(Path path)
    {
        synchronized (lockingLock)
        {
            LockInfo lock = resourceLocks.get(path);
            if ((lock != null) && (lock.hasExpired()))
                resourceLocks.remove(path);
        }
    }


    private void checkRequireLogin(WebdavResource r) throws DavException
    {
        // by default require login for OPTIONS and PROPFIND.
        // this helps many clients that won't prompt for credentials
        // if the initial OPTIONS request works.
        // AllowNoLogin header returns to normal behavior (simple permission check)
        boolean isBasicAuthentication = SecurityManager.isBasicAuthentication(getRequest());
        boolean isGuest = getUser().isGuest();

        // if user is authenticated or is trying to authenticate we're OK
        if (!isGuest || isBasicAuthentication)
            return;
        // force non browsers to log-in, except windowsexplorer over http (avoid cryptic "appears to be invalid" message)
        //if (isWindowsExplorer() && "http".equals(getRequest().getScheme()))
        //    return;
        if (!HttpUtil.isBrowser(getRequest()))
            throw new UnauthorizedException(r);
    }


    @RequiresNoPermission
    public class OptionsAction extends DavAction
    {
        public OptionsAction()
        {
            super("OPTIONS");
        }

        @Override
        public WebdavStatus doMethod() throws DavException
        {
            checkRequireLogin(null);
            WebdavResponse response = getResponse();
            response.addOptionsHeaders();
            StringBuilder methodsAllowed = determineMethodsAllowed();
            response.setMethodsAllowed(methodsAllowed);
            return WebdavStatus.SC_OK;
        }
    }


    static Cache<Path,JSONObject> exceptionCache = CacheManager.getCache(Path.class, 1000, 5*CacheManager.MINUTE, "WebDAV errors");

    private @Nullable Path getErrorCacheKey()
    {
        Path path = getResourcePath();
        HttpServletRequest request = getRequest();
        HttpSession session = null;
        try
        {
            request.getSession(true);
        }
        catch (IllegalStateException ignored) {}
        if (null == session)
            return null;
        String sessionId = session.getId();
        String pageId = StringUtils.defaultIfBlank(request.getParameter("pageId"), "-");
        Path p = new Path(sessionId).append(String.valueOf(pageId));
        if (null != path)
            p = p.append(path);
        return p;
    }


    private void setLastError(@NotNull DavException error)
    {
        if (WebdavStatus.SC_NOT_FOUND == error.getStatus())
            return;
        Path key = getErrorCacheKey();
        if (null != key)
            exceptionCache.put(key, error.toJSON());
    }


    private void clearLastError()
    {
        Path key = getErrorCacheKey();
        if (null != key)
            exceptionCache.remove(key);
    }

    /*
     * JSON clients can use this API for more robust/easier error description than might be available over web-dav
     */
    @RequiresNoPermission
    public class LastErrorAction extends ReadOnlyApiAction<Object>
    {
        @Override
        public Object execute(Object o, BindException bindErrors)
        {
            JSONObject ret = new JSONObject();
            ret.put("success",true);
            JSONArray errors = new JSONArray();
            ret.put("errors", errors);

            Path key = getErrorCacheKey();
            if (key != null)
            {
                JSONObject x = exceptionCache.get(key);
                if (null != x)
                {
                    exceptionCache.remove(key);
                }
                if (null != x)
                {
                    errors.put(x);
                }
            }

            return ret;
        }
    }

    /** allow html listing of this resource */
    private boolean allowHtmlListing(Path path)
    {
        // ask the resolver to answer this
        WebdavResolver.LookupResult result = resolvePathResult(path,false);
        if (null != result && null != result.resolver)
            return result.resolver.allowHtmlListing();
        return false;
    }


    /** if !allowHtmlListing() is there a default page? */
    private WebdavResource welcomePage(Path path)
    {
        // ask the resolver to answer this
        WebdavResolver.LookupResult result = resolvePathResult(path, false);
        if (null != result && null != result.resolver)
        {
            Path.Part name = result.resolver.defaultWelcomePage();
            if (null == name)
                return null;
            Path welcomePath = path.append(name);
            return resolvePath(welcomePath);
        }
        return null;
    }


    private WebdavStatus serveCollection(WebdavResource resource, boolean content)
            throws DavException
    {
        String contentType = resource.getContentType();

        // Skip directory listings if we have been configured to suppress them
        if (!allowHtmlListing(resource.getPath()))
            return notFound();

        // Set the appropriate output headers
        if (contentType != null)
            getResponse().setContentType(contentType);

        // Serve the directory browser
        if (content)
            return listHtml(resource);

        return WebdavStatus.SC_OK;
    }



    static final boolean supportStaticGzFiles = true;

    boolean isStaticContent(Path path)
    {
        final Boolean[] isStatic = {true};
        WebdavService.get().getEnabledRootResolvers().forEach(webdavResolver -> {
            if (!webdavResolver.isStaticContent() && path.startsWith(webdavResolver.getRootPath()))
                isStatic[0] = false;
        });
        return isStatic[0];
    }


    private static final Map<Path, Boolean> hasZipMap = new ConcurrentHashMap<>();

/*
    InputStream getGzipStream(WebdavResource r) throws DavException, IOException
    {
        // kinda hacky, but good enough for now
        assert isStaticContent(r.getPath());
        if (!supportStaticGzFiles || !isStaticContent(r.getPath()))
            return null;
        Boolean hasZip = hasZipMap.get(r.getPath());
        if (Boolean.FALSE == hasZip)
            return null;

        File file = r.getFile();
        if (null == file)
            return null;
        File fileGz = new File(file.getPath() + ".gz");

        try
        {
            if (Boolean.TRUE == hasZip)
                return new FileInputStream(fileGz);

            if (file.exists() && fileGz.exists() && file.lastModified() <= fileGz.lastModified())
            {
                InputStream ret = new FileInputStream(fileGz);
                hasZipMap.put(r.getPath(), Boolean.TRUE);
                return ret;
            }
        }
        catch (FileNotFoundException x)
        {
        }
        hasZipMap.put(r.getPath(), Boolean.FALSE);
        return null;
    }
*/

    WebdavResource getGzipResource(WebdavResource r)
    {
        // kinda hacky, but good enough for now
        assert isStaticContent(r.getPath());
        if (!supportStaticGzFiles || !isStaticContent(r.getPath()))
            return null;
        Boolean hasZip = hasZipMap.get(r.getPath());
        if (Boolean.FALSE == hasZip)
            return null;

        // hasZip could be null or TRUE, either way look for .gz
        // NOTE if hasZip ever becomes false, it stays that way. which is only weird for extrawebapp
        WebdavResource gz = (WebdavResource)r.parent().find(Path.toPathPart(r.getName() + ".gz"));
        if (null != gz && gz.exists())
        {
            File rFile = r.getFile();
            File gzFile = gz.getFile();
            if (null != rFile && null != gzFile)
            {
                String rParent = rFile.getParent();
                String gzParent = gzFile.getParent();
                if (null != rParent && rParent.equals(gzParent))
                {
                    if (null == hasZip)
                        hasZipMap.put(r.getPath(), Boolean.TRUE);
                    return gz;
                }
            }
        }

        hasZipMap.put(r.getPath(), Boolean.FALSE);
        return null;
    }


    static final Path jquery = new Path("internal","jQuery");
    static final Pattern hashedPattern = Pattern.compile("^(.+\\.)?\\p{XDigit}{20}\\.\\w{2,5}$");

    public static boolean alwaysCacheFile(Path p)
    {
        String firstpart = p.get(0);
        if (firstpart.startsWith("ext-"))
            return true;
        if (p.startsWith(jquery))
            return true;
        String name = p.getName();
        if (name.contains(".cache.") || name.endsWith(".ttf") || name.endsWith(".woff") || name.endsWith(".woff2"))
            return true;
        return hashedPattern.matcher(name).matches();
    }

    private static final URI PROJECT_ROOT = AppProps.getInstance().getProjectRoot() == null ? null : new File(AppProps.getInstance().getProjectRoot()).toURI();

    private WebdavStatus serveResource(WebdavResource resource, boolean content)
            throws DavException, IOException
    {
        boolean isStatic = isStaticContent(resource.getPath());

        if (!isStatic && !ModuleLoader.getInstance().isStartupComplete())
            throw new DavException(WebdavStatus.SC_SERVICE_UNAVAILABLE, "Server has not completed startup.");

        // If the resource is not a collection, and the resource path ends with "/"
        if (resource.getPath().isDirectory())
            return notFound(resource.getPath());

        // Parse range specifier
        List<DavController.Range> ranges = parseRange(resource);

        // ETag header
        // NOTE it is better to use an older etag and newer content, than vice-versa
        String eTag = resource.getETag(true);
        getResponse().setEntityTag(eTag);

        // Last-Modified header
        long modified = resource.getLastModified();
        if (modified != Long.MIN_VALUE)
            getResponse().setLastModified(modified);

        if (isStatic)
        {
            assert resource.canRead(User.guest,true);

            if (!resource.getName().contains(".nocache."))
            {
                boolean allowCaching = AppProps.getInstance().isCachingAllowed();
                boolean alwaysCache = alwaysCacheFile(resource.getPath());
                if (allowCaching || alwaysCache)
                {
                    getResponse().setPublicStatic(alwaysCache ? 365 : 35);
                }
            }
            getResponse().setHeader("Access-Control-Allow-Origin", "*");
        }
        else
        {
            if (!resource.canRead(UserManager.getGuestUser(),false))
                getResponse().setCacheForUserOnly();
        }

        // Check if the conditions specified in the optional If headers are satisfied.
        if (!ResponseHelper.checkIfHeaders(getRequest(), getResponse(), eTag, modified))
            return null;

        String contentDisposition = getRequest().getParameter("contentDisposition");
        if (!"attachment".equals(contentDisposition) && !"inline".equals(contentDisposition))
            contentDisposition = null;
        // default is to let the browser decide whether render inline or download, unless resource does not want to support "inline"
        if (!resource.allowInline())
            contentDisposition = "attachment";

        if (!StringUtils.isEmpty(contentDisposition))
        {
            ResponseHelper.setContentDisposition(getResponse(), contentDisposition);
        }

        // Find content type
        String contentType = resource.getContentType();

        // Get content length
        long contentLength = resource.getContentLength();

        // Special case for zero length files, which would cause a
        // (silent) IllegalStateException when setting the output buffer size
        if (contentLength == 0L)
            content = false;

        boolean fullContent = (((ranges == null) || (ranges.isEmpty())) && (getRequest().getHeader("Range") == null)) || (ranges == FULL);
        OutputStream ostream = null;
        Writer writer = null;

        if (fullContent)
        {
            // Set the appropriate output headers
            if (contentType != null)
            {
                getResponse().setContentType(contentType);
            }

            WebdavResource gz = null;

            // if static content look for gzip version
            if (isStatic && !AppProps.getInstance().isDevMode())
            {
                String accept = getRequest().getHeader("accept-encoding");
                if (null != accept && accept.contains("gzip"))
                {
                    gz = getGzipResource(resource);
                    if (null != gz)
                        getResponse().setContentEncoding("gzip");
                }
            }

            if (content)
            {
                if (supportsGetRedirect())
                {
                    // Use redirect to the alternate get location
                    DirectRequest req = resource.getDirectGetRequest(getViewContext(), contentDisposition);
                    if (req != null)
                    {
                        String uri = req.getEndpoint().toASCIIString();
                        ExceptionUtil.unsafeRedirect(getResponse(), uri);
                        return null;
                    }
                }

                java.nio.file.Path file = null==gz ? resource.getNioPath() : gz.getNioPath();
                if (file != null && WebdavService.get().getPreGzippedExtensions().contains(FileUtil.getExtension(FileUtil.getFileName(file))))
                {
                    String accept = getRequest().getHeader("accept-encoding");
                    if (null != accept && accept.contains("gzip"))
                    {
                        getResponse().setContentEncoding("gzip");
                    }
                }

                // Issue 51344 - slow downloads from remote file system. Only for files that aren't part of the
                // webapp itself, or under the source root (for development machines)
                boolean avoidSendFile = null != getRequest().getAttribute("avoidSendFile");
                avoidSendFile |= file != null &&
                        OptionalFeatureService.get().isFeatureEnabled(FileStream.STAGE_FILE_TRANSFERS) &&
                        !URIUtil.isDescendant(ModuleLoader.getInstance().getWebappDir().toURI(), file.toUri()) &&
                        (PROJECT_ROOT == null || !URIUtil.isDescendant(PROJECT_ROOT, file.toUri()));

                HttpServletRequest request = getRequest();
                if (!avoidSendFile && null != file && !FileUtil.hasCloudScheme(file) && Boolean.TRUE == request.getAttribute("org.apache.tomcat.sendfile.support"))
                {
                    String absolutePath = file.toFile().getAbsolutePath();
                    long length = Files.size(file);
                    request.setAttribute("org.apache.tomcat.sendfile.filename", absolutePath);
                    request.setAttribute("org.apache.tomcat.sendfile.start", Long.valueOf(0L));
                    request.setAttribute("org.apache.tomcat.sendfile.end", Long.valueOf(length));
                    request.setAttribute("org.apache.tomcat.sendfile.token", this);
                    getResponse().setContentLength(length);
                    _log.debug("sendfile: {}", absolutePath);
                }
                else
                {
                    try
                    {
                        ostream = getResponse().getOutputStream();
                    }
                    catch (IllegalStateException e)
                    {
                        // If it fails, we try to get a Writer instead if we're trying to serve a text file
                        if (fullContent && ((contentType == null) || (contentType.startsWith("text")) || (contentType.endsWith("xml"))))
                        {
                            writer = getResponse().getWriter();
                        }
                        else
                        {
                            throw e;
                        }
                    }

                    try (InputStream is = getResourceInputStream(gz==null?resource:gz,getUser()))
                    {
                        if (ostream != null)
                            copy(is, ostream);
                        else if (writer != null)
                            copy(is, writer);
                    }
                }
            }
        }
        else
        {
            if ((ranges == null) || (ranges.isEmpty()))
                return null;

            // Partial content response.
            getResponse().setStatus(WebdavStatus.SC_PARTIAL_CONTENT);

            ostream = getResponse().getOutputStream();

            if (ranges.size() == 1)
            {

                Range range = ranges.getFirst();
                getResponse().addContentRange(range);
                long length = range.end - range.start + 1;
                getResponse().setContentLength(length);

                if (contentType != null)
                    getResponse().setContentType(contentType);

                // UNDONE: allow resource subclass to handle ranges.  See org.jclouds.blobstore.options.GetOptions
                if (content)
                {
                    try (InputStream is = getResourceInputStream(resource, getUser()))
                    {
                        copy(is, ostream, range.start, range.end);
                    }
                }
            }
            else
            {
                // UNDONE: allow resource subclass to handle ranges.  See org.jclouds.blobstore.options.GetOptions
                getResponse().setContentType("multipart/byteranges; boundary=" + mimeSeparation);
                if (content)
                    copy(resource, ostream, ranges.iterator(), contentType);
            }
            // RFC 9110 Section 15.3.7: DavAction sets the returned status, so it must not override the 206
            return WebdavStatus.SC_PARTIAL_CONTENT;
        }
        return WebdavStatus.SC_OK;
    }

    // Size at which we attempt to do memory-mapped I/O
    private static final int MEMORY_MAPPED_SIZE_MINIMUM = 8 * 1024 * 1024;  // 8MB

    // Size of the buffer for memory-mapped I/O. Want something pretty big as it's semi-expensive to initialize
    private static final int MEMORY_MAPPED_BUFFER_SIZE = 1024 * 1024;  // 1MB
    // Size of buffer for non-memory-mapped I/O
    private static final int SMALL_BUFFER_SIZE = 64 * 1024;  // 64KB

    protected void copy(InputStream istream, OutputStream ostream) throws IOException
    {
        ReadableByteChannel inChannel = Channels.newChannel(istream);
        try (WritableByteChannel outChannel = Channels.newChannel(ostream))
        {
            if (inChannel instanceof FileChannel fileInChannel && fileInChannel.size() > MEMORY_MAPPED_SIZE_MINIMUM)
            {
                // Issue 48174 - Use memory-mapped I/O for large files for best perf
                long position = 0;
                long totalSize = fileInChannel.size();
                while (position < totalSize)
                {
                    ByteBuffer buffer = fileInChannel.map(FileChannel.MapMode.READ_ONLY, position, Math.min(totalSize - position, MEMORY_MAPPED_BUFFER_SIZE));
                    outChannel.write(buffer);
                    position += buffer.position();
                }
            }
            else
            {
                ByteBuffer buffer = ByteBuffer.allocateDirect(SMALL_BUFFER_SIZE);
                while (inChannel.read(buffer) != -1)
                {
                    buffer.flip();
                    while (buffer.hasRemaining())
                    {
                        outChannel.write(buffer);
                    }
                    buffer.clear();
                }
            }
        }
        finally
        {
            close(istream, "copy InputStream");
            close(inChannel, "copy channel");
        }
    }


    protected void copy(InputStream istream, OutputStream ostream, long start, long end) throws IOException
    {
        try
        {
            long skip = istream.skip(start);
            if (skip < start)
                throw new IOException();
            long remaining = end - start + 1;
            byte[] buffer = new byte[SMALL_BUFFER_SIZE];
            int len;
            while (remaining > 0 && -1 < (len = istream.read(buffer)))
            {
                long copy = Math.min(len,remaining);
                ostream.write(buffer,0,(int)copy);
                remaining -= copy;
            }
        }
        finally
        {
            close(istream, "copy InputStream");
        }
    }


    protected void copy(WebdavResource resource, OutputStream ostream, Iterator<DavController.Range> ranges, String contentType) throws IOException, DavException
    {
        while (ranges.hasNext())
        {
            Range currentRange = ranges.next();

            // Writing MIME header.
            println(ostream);
            println(ostream, "--" + mimeSeparation);
            if (contentType != null)
                println(ostream, "Content-Type: " + contentType);
            println(ostream, "Content-Range: bytes " + currentRange.start + "-" + currentRange.end + "/" + currentRange.length);
            println(ostream);

            try (InputStream resourceInputStream = getResourceInputStream(resource, getUser());
                 InputStream istream = new BufferedInputStream(resourceInputStream, 16*1024))
            {
                copy(istream, ostream, currentRange.start, currentRange.end);
            }
        }
        println(ostream);
        print(ostream, "--" + mimeSeparation + "--");
    }

    // RFC 2046 Section 5.1.1: multipart lines end in CRLF
    void println(OutputStream ostream) throws IOException
    {
        print(ostream, "\r\n");
    }

    void println(OutputStream ostream, String s) throws IOException
    {
        print(ostream, s);
        print(ostream, "\r\n");
    }

    void print(OutputStream stream, String s) throws IOException
    {
        stream.write(s.getBytes(StringUtilsLabKey.DEFAULT_CHARSET));
    }


    protected void copy(InputStream istream, Writer writer) throws IOException
    {
        Reader reader = new InputStreamReader(istream, StringUtilsLabKey.DEFAULT_CHARSET);
        try
        {
            assert track(reader);
            char[] buffer = new char[8 * 1024];
            int len;
            while (-1 < (len = reader.read(buffer)))
                writer.write(buffer, 0, len);
        }
        finally
        {
            close(reader, "reader");
            close(istream, "input stream");
        }
    }


    private StringBuilder determineMethodsAllowed()
    {
        WebdavResource resource = resolvePath();
        if (resource == null)
            return new StringBuilder();
        return determineMethodsAllowed(resource);
    }


    private StringBuilder determineMethodsAllowed(WebdavResource resource)
    {
        User user = getUser();
        StringBuilder methodsAllowed = new StringBuilder("OPTIONS");

        boolean createResource = resource.canCreate(user,false) && !PremiumService.get().isFileUploadDisabled();
        boolean createCollection = resource.canCreateCollection(user,false);
        boolean lock = _locking && !user.isGuest() && (resource.exists() ? resource.canWrite(user,false) : resource.canCreate(user,false));

        if (!resource.exists())
        {
            if (createResource)
                methodsAllowed.append(", PUT");
            if (createCollection)
                methodsAllowed.append(", MKCOL");
            if (lock)
                methodsAllowed.append(", LOCK");
        }
        else
        {
            boolean read = resource.canRead(user,false);
            boolean delete = resource.canDelete(user,false,null);

            if (read)
                methodsAllowed.append(", GET, HEAD, COPY");
            if (delete)
                methodsAllowed.append(", DELETE");
            if (delete && read && resource.canRename(user,false))
                methodsAllowed.append(", MOVE");
            if (lock)
                methodsAllowed.append(", LOCK, UNLOCK");
            methodsAllowed.append(", PROPFIND");
            if (resource.canWrite(user,false))
                methodsAllowed.append(", PROPPATCH");

            if (resource.isCollection())
            {
                if (createResource)
                    methodsAllowed.append(", POST");
                // PUT and MKCOL actually apply to _children_ of this resource
                if (createResource)
                    methodsAllowed.append(", PUT");
                if (createCollection)
                    methodsAllowed.append(", MKCOL");
            }
            else if (resource.canWrite(user,false) && !PremiumService.get().isFileUploadDisabled())
            {
                methodsAllowed.append(", PUT");
            }
        }
        return methodsAllowed;
    }

    private String _urlResourcePathStr = null;
    private Path _resourcePath = null;


    public void setUrlResourcePath(String path)
    {
        _urlResourcePathStr = path;
    }


    @NotNull
    String getUrlResourcePathStr()
    {
        if (_urlResourcePathStr == null)
        {
            ActionURL url = getViewContext().getActionURL();
            String path = url.getParameter("path");
            if (path == null || path.isEmpty())
                path = "/";
            _urlResourcePathStr = path;
        }
        if (!_urlResourcePathStr.startsWith("/"))
            return "/" + _urlResourcePathStr;
        return _urlResourcePathStr;
    }


    Path getResourcePath()
    {
        if (null == _resourcePath)
        {
            String str = getUrlResourcePathStr();
            Path p = Path.parse(str).normalize();
            Path urlDirectory = p.isDirectory() ? p : p.getParent();
            if (Strings.CI.equals("GET",getViewContext().getActionURL().getAction()))
            {
                String filename = StringUtils.trimToNull(getRequest().getParameter("filename"));
                if (null != filename)
                {
                    if (!p.isDirectory())
                    {
                        String oldname = p.getName();
                        String oldExt = oldname.substring(oldname.lastIndexOf('.')+1);
                        String newExt = filename.substring(filename.lastIndexOf('.')+1);
                        if (!Strings.CI.equals(oldExt,newExt))
                            filename = null;
                    }
                    if (null != filename)
                        p = urlDirectory.append(filename);
                }
            }
            _resourcePath = p;
        }
        return _resourcePath;
    }

    @Nullable String getFilenameParameter()
    {
        String filename = StringUtils.trimToNull(getRequest().getParameter("filename"));
        if (null == filename)
            return null;
        int slash = Math.max(filename.lastIndexOf("/"), filename.lastIndexOf("\\"));
        filename = filename.substring(slash+1);
        return filename;
    }

    Path getDestinationPath()
    {
        HttpServletRequest request = getRequest();

        String destinationPath = request.getHeader("Destination");
        if (destinationPath == null)
            return null;

        // Remove url encoding from destination
        destinationPath = PageFlowUtil.decode(destinationPath);

        int protocolIndex = destinationPath.indexOf("://");
        if (protocolIndex >= 0)
        {
            // if the Destination URL contains the protocol, we can safely
            // trim everything upto the first "/" character after "://"
            int firstSeparator = destinationPath.indexOf("/", protocolIndex + 4);
            if (firstSeparator < 0)
            {
                destinationPath = "/";
            }
            else
            {
                destinationPath = destinationPath.substring(firstSeparator);
            }
        }
        else
        {
            String hostName = request.getServerName();
            if ((hostName != null) && (destinationPath.startsWith(hostName)))
            {
                destinationPath = destinationPath.substring(hostName.length());
            }

            int portIndex = destinationPath.indexOf(":");
            if (portIndex >= 0)
            {
                destinationPath = destinationPath.substring(portIndex);
            }

            if (destinationPath.startsWith(":"))
            {
                int firstSeparator = destinationPath.indexOf("/");
                if (firstSeparator < 0)
                {
                    destinationPath = "/";
                }
                else
                {
                    destinationPath = destinationPath.substring(firstSeparator);
                }
            }
        }

        // Normalise destination path (remove '.' and '..')
        destinationPath = FileUtil.normalize(destinationPath);

        String contextPath = request.getContextPath();
        if ((contextPath != null) && (destinationPath.startsWith(contextPath)))
        {
            destinationPath = destinationPath.substring(contextPath.length());
        }

/*
        This is kinda correct, but really need to have access to the servet config parameters or something,
        for now we don't need this since we always resolve starting from "/"

        String pathInfo = request.getPathInfo();
        if (pathInfo != null)
        {
            String servletPath = request.getServletPath();
            if ((servletPath != null) && (destinationPath.startsWith(servletPath)))
            {
                destinationPath = destinationPath.substring(servletPath.length());
            }
        }
*/

        Path path = Path.parse(destinationPath).normalize();
        log("Dest path: " + path);

        // some user agents incorrectly double encode!  check here
        if (destinationPath.contains("%") && Strings.CS.contains(request.getHeader("User-Agent"),"cadaver"))
        {
            Resource r = resolvePath(path);
            if (null == r || r instanceof WebdavResolverImpl.UnboundResource)
            {
                String decodeAgain = PageFlowUtil.decode(destinationPath);
                if (!decodeAgain.equals(destinationPath))
                {
                    Path pathDecodeAgain = Path.parse(decodeAgain).normalize();
                    resolvePath(pathDecodeAgain);
                }
            }
        }

        return path;
    }


    @Nullable WebdavResource resolvePath()
    {
        return resolvePath(false);
    }

    @Nullable WebdavResource resolvePath(boolean reload)
    {
        // NOTE: security is enforced via WebFolderInfo, however we expect the container to be a parent of the path
        Container c = getContainer();
        Path path = getResourcePath();
        if (null == path)
            return null;
        // fullPath should start with container path
        Path containerPath = c.getParsedPath();
        if (!path.startsWith(containerPath))
            return null;
        return resolvePath(path, reload);
    }

    // per request cache
    Map<DavPath, WebdavResolver.LookupResult> resourceCache = new HashMap<>();
    WebdavResolver.LookupResult nullDavFileInfo = new WebdavResolver.LookupResult(null,null);

    @Nullable WebdavResource resolvePath(String path)
    {
        return resolvePath(Path.parse(path));
    }


    @Nullable WebdavResource resolvePath(Path path)
    {
        return resolvePath(path,false);
    }

    @Nullable WebdavResource resolvePath(Path path, boolean reload)
    {
        WebdavResolver.LookupResult result = resolvePathResult(path, reload);
        return null==result ? null : result.resource;
    }

    @Nullable WebdavResolver.LookupResult resolvePathResult(Path path, boolean reload)
    {
        WebdavResolver.LookupResult result = null;

        if (!reload)
        {
            result = resourceCache.get(new CaseSensitiveDavPath(path)); // first try to find by strict case match
            if (result == null)
            {
                result = resourceCache.get(new DavPath(path)); // then try os-based case match
                if (result != null && result.resource != null && result.resource.toDavPath() instanceof CaseSensitiveDavPath)
                    result = null; // reject cache if cache key class doesn't match
            }

        }

        if (result == null)
        {
            result = getResolver().lookupEx(path);
            if (result == null || result.resource == null)
                resourceCache.put(new DavPath(path), nullDavFileInfo);
            else
                resourceCache.put(result.resource.toDavPath(), result);
        }

        if (null == result || nullDavFileInfo == result || null == result.resource)
            return null;

        boolean isRoot = path.isEmpty();
        if (!isRoot && path.isDirectory() && result.resource.isFile())
            return null;
        return result;
    }



    // Deliberately F, not RFC 4918 Section 10.6's T: LabKey's file browser omits the header unless the user chose to overwrite
    static final boolean COPY_MOVE_OVERWRITE_DEFAULT = false;

    boolean getOverwriteParameter(boolean defaultOverwrite)
    {
        String overwrite = getRequest().getHeader("Overwrite");
        if (null == overwrite)
            overwrite = getRequest().getParameter("overwrite");
        if (null == overwrite)
            return defaultOverwrite;
        return overwrite.equalsIgnoreCase("T");
    }


    /** this is not part of the DAV protocol, but is used by the DropApplet to indicate this file is temporary */
    boolean getTemporary()
    {
        String overwriteHeader = getRequest().getHeader("Temporary");
        return overwriteHeader != null && overwriteHeader.equalsIgnoreCase("T");
    }


    private static final Pattern CONTENT_RANGE = Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+|\\*)");

    /** @return the inclusive byte range of a partial PUT, or null when there is no Content-Range header */
    private @Nullable Range parseContentRange() throws DavException
    {
        String rangeHeader = getRequest().getHeader("Content-Range");
        if (rangeHeader == null)
            return null;

        // RFC 9110 Section 14.5: refuse a Content-Range we can't apply, before anything is written
        Matcher m = CONTENT_RANGE.matcher(rangeHeader.trim());
        if (!m.matches())
            throw new DavException(WebdavStatus.SC_BAD_REQUEST, "Unsupported Content-Range: " + rangeHeader);
        Range range = new Range();
        try
        {
            range.start = Long.parseLong(m.group(1));
            range.end = Long.parseLong(m.group(2));
            range.length = "*".equals(m.group(3)) ? -1 : Long.parseLong(m.group(3));
        }
        catch (NumberFormatException e)
        {
            throw new DavException(WebdavStatus.SC_BAD_REQUEST, "Unsupported Content-Range: " + rangeHeader);
        }
        if (range.start > range.end || (range.length >= 0 && range.end >= range.length))
            throw new DavException(WebdavStatus.SC_BAD_REQUEST, "Invalid Content-Range: " + rangeHeader);
        return range;
    }

    /**
     * Full range marker.
     */
    private static final List<Range> FULL = Collections.emptyList();

    /**
     * Parse the range header.
     *
     * @return Vector of ranges
     */
    private List<Range> parseRange(WebdavResource resource) throws DavException
    {
        // Checking If-Range
        String headerValue = getRequest().getHeader("If-Range");

        if (headerValue != null)
        {

            long headerValueTime = (-1L);
            try
            {
                headerValueTime = getRequest().getDateHeader("If-Range");
            }
            catch (Exception e)
            {
                // fall through
            }

            String eTag = resource.getETag();

            if (headerValueTime == (-1L))
            {

                // If the ETag the client gave does not match the entity
                // etag, then the entire entity is returned.
                if (!eTag.equals(headerValue.trim()))
                    return FULL;
            }
            else
            {
                // If the timestamp of the entity the client got is older than
                // the last modification date of the entity, the entire entity
                // is returned.
                long lastModified = resource.getLastModified();
                if (lastModified > (headerValueTime + 1000))
                    return FULL;
            }
        }

        long fileLength = _contentLength(resource);

        if (fileLength == 0)
            return null;

        // Retrieving the range header (if any is specified
        String rangeHeader = getRequest().getHeader("Range");

        if (rangeHeader == null)
            return null;
        // bytes is the only range unit supported (and I don't see the point
        // of adding new ones).
        if (!rangeHeader.startsWith("bytes="))
        {
            getResponse().setContentRange(fileLength);
            throw new DavException(WebdavStatus.SC_REQUESTED_RANGE_NOT_SATISFIABLE);
        }

        rangeHeader = rangeHeader.substring("bytes=".length());

        // Vector which will contain all the ranges which are successfully
        // parsed.
        ArrayList<Range> result = new ArrayList<>();
        StringTokenizer commaTokenizer = new StringTokenizer(rangeHeader, ",");

        // Parsing the range list
        while (commaTokenizer.hasMoreTokens())
        {
            String rangeDefinition = commaTokenizer.nextToken().trim();

            Range currentRange = new Range();
            currentRange.length = fileLength;

            int dashPos = rangeDefinition.indexOf('-');

            if (dashPos == -1)
            {
                getResponse().setContentRange(fileLength);
                throw new DavException(WebdavStatus.SC_REQUESTED_RANGE_NOT_SATISFIABLE);
            }

            if (dashPos == 0)
            {

                try
                {
                    long offset = Long.parseLong(rangeDefinition);
                    currentRange.start = fileLength + offset;
                    currentRange.end = fileLength - 1;
                }
                catch (NumberFormatException e)
                {
                    getResponse().setContentRange(fileLength);
                    throw new DavException(WebdavStatus.SC_REQUESTED_RANGE_NOT_SATISFIABLE);
                }

            }
            else
            {

                try
                {
                    currentRange.start = Long.parseLong(rangeDefinition.substring(0, dashPos));
                    if (dashPos < rangeDefinition.length() - 1)
                        currentRange.end = Long.parseLong(rangeDefinition.substring(dashPos + 1));
                    else
                        currentRange.end = fileLength - 1;
                }
                catch (NumberFormatException e)
                {
                    getResponse().setContentRange(fileLength);
                    throw new DavException(WebdavStatus.SC_REQUESTED_RANGE_NOT_SATISFIABLE);
                }
            }

            if (!currentRange.validate())
            {
                getResponse().setContentRange(fileLength);
                throw new DavException(WebdavStatus.SC_REQUESTED_RANGE_NOT_SATISFIABLE);
            }

            result.add(currentRange);
        }

        return result;
    }


    public static class ListPage
    {
        public Path root = Path.emptyPath;
        public WebdavResource resource;
        public URLHelper loginURL;
        public Path getDirectory()
        {
            Path path = resource.getPath();
            assert path.startsWith(root);
            return root.relativize(path);
        }
    }

    public Path getResourceRootPath(WebdavResource resource)
    {
        final Path[] rootPath = new Path[1];
        WebdavService.get().getEnabledRootResolvers().forEach(webdavResolver -> {
            if (resource.getPath().startsWith(webdavResolver.getRootPath()))
                rootPath[0] = webdavResolver.getRootPath();
        });
        return rootPath[0];
    }

    WebdavStatus listHtml(WebdavResource resource)
    {
        if (!ModuleLoader.getInstance().isStartupComplete())
            throw new RedirectException(getUpgradeMaintenanceRedirect(getRequest(), null));

        try
        {
            ListPage page = new ListPage();
            page.resource = resource;
            page.loginURL = getLoginURL();
            Path resourceRootPath = getResourceRootPath(resource);
            if (resourceRootPath != null)
                page.root = resourceRootPath;

            PageConfig config = new PageConfig(getViewContext().getRequest(), resource.getPath() + "-- webdav");

            if ("html".equals(getViewContext().getRequest().getParameter("listing")))
            {
                JspView<ListPage> v = new JspView<>("/org/labkey/core/webdav/list.jsp", page);
                v.setFrame(WebPartView.FrameType.NONE);
                PrintTemplate print = new PrintTemplate(getViewContext(), v, config);
                print.render(getViewContext().getRequest(), getViewContext().getResponse());
            }
            else
            {
                JspView<ListPage> v = new JspView<>("/org/labkey/core/webdav/davListing.jsp", page);
                config.addClientDependencies(v.getClientDependencies());

                DefaultModelAndView<?> template = new AppTemplate(getViewContext(), v, config);
                template.render(getViewContext().getRequest(), getViewContext().getResponse());
            }
            return WebdavStatus.SC_OK;
        }
        catch (Exception x)
        {
            return getResponse().sendError(WebdavStatus.SC_INTERNAL_SERVER_ERROR, x);
        }
    }

    void log(String message)
    {
        _log.debug(message);
    }

    void log(String message, Exception x)
    {
        _log.debug(message, x);
    }


//    private static final FastDateFormat creationDateFormat = FastDateFormat.getInstance("yyyy-MM-dd'T'HH:mm:ss'Z'", TimeZone.getTimeZone("GMT"));
    private static final FastDateFormat creationDateFormat = FastDateFormat.getInstance("yyyy-MM-dd'T'HH:mm:ss'-00:00'", TimeZone.getTimeZone("GMT"));

    private String getISOCreationDate(long creationDate)
    {
        return creationDateFormat.format(new Date(creationDate));
    }

    // Clients display this rather than the ISO timestamp, which is an instant a browser renders in the viewer's time zone.
    // Takes the display format from the resource's own container; a _webdav request's ViewContext container doesn't resolve.
    private String getDisplayDate(WebdavResource resource, long date)
    {
        GUID containerId = resource.getContainerId();
        Container c = null != containerId ? ContainerManager.getForId(containerId) : null;
        return DateUtil.formatDateTime(null != c ? c : ContainerManager.getRoot(), new Date(date));
    }

    private static final FastDateFormat httpDateFormat = FastDateFormat.getInstance("EEE, dd MMM yyyy HH:mm:ss zzz", TimeZone.getTimeZone("GMT"), Locale.US);

    private String getHttpDateFormat(long date)
    {
        return httpDateFormat.format(new Date(date));
    }

    String timestampZERO_iso = getISOCreationDate(DateUtil.parseISODateTime("1900-01-01 00:00:00"));
    String timestampZERO_http = getHttpDateFormat(DateUtil.parseISODateTime("1900-01-01 00:00:00"));


    /**
     * Generate the namespace declarations.
     */
    private String generateNamespaceDeclarations()
    {
        return " xmlns=\"" + DEFAULT_NAMESPACE + "\"";
    }



    /**
     * Copy a resource.
     *
     * @return boolean true if the copy is successful
     */
    private WebdavStatus copyResource(int depth) throws DavException, IOException
    {
        boolean overwrite = getOverwriteParameter(COPY_MOVE_OVERWRITE_DEFAULT);
        Path destinationPath = getDestinationPath();
        if (destinationPath == null)
            throw new DavException(WebdavStatus.SC_BAD_REQUEST);
        _log.debug("Dest path :{}", destinationPath);

        WebdavResource resource = resolvePath();
        WebdavResource destination = resolvePath(destinationPath);

        if (null == resource || null == destination)
            throw new DavException(WebdavStatus.SC_FORBIDDEN);

        if (!resource.canRead(getUser(),true))
           unauthorized(resource);
        if (!destination.canWrite(getUser(),true))
            unauthorized(destination);

        if (destination.exists())
        {
            if (!overwrite)
                throw new DavException(WebdavStatus.SC_PRECONDITION_FAILED);
        }
        else
        {
            var parent = destination.parent();
            if (null != parent && !parent.isCollection())
                throw new DavException(WebdavStatus.SC_CONFLICT);
        }

        if (!resource.exists())
        {
            // https://www.rfc-editor.org/rfc/rfc2518#section-8.8.4 implies that this should not fail if overwrite=T
            // IMHO we can make users do RMCOL/DELETE if that is the intentsion
            throw new DavException(WebdavStatus.SC_NOT_FOUND);
        }

        checkAllowedFileName(destination.getName(), !destination.isCollection());
        if (resource.isCollection())
            checkFolderName(destination.getName());
        WebdavStatus successStatus = destination.exists() ? WebdavStatus.SC_NO_CONTENT : WebdavStatus.SC_CREATED;

        if (null != resource.getFile() && null != destination.getFile())
            if (resource.getFile().getAbsolutePath().equals(destination.getFile().getAbsolutePath()))
                throw new DavException(WebdavStatus.SC_CONFLICT);
        Resource parent = destination.parent();
        if (parent == null || !parent.exists())
            throw new DavException(WebdavStatus.SC_CONFLICT);
        if (destination.exists() && !destination.canWrite(getUser(),true))
            return unauthorized(destination);

        if (destination.exists())
        {
            if (!overwrite)
                throw new DavException(WebdavStatus.SC_PRECONDITION_FAILED);
            if (destination.isCollection())
            {
                if (!_overwriteCollection)
                    throw new DavException(WebdavStatus.SC_FORBIDDEN, "Can't overwrite existing directory: " + destination.getPath());
                WebdavStatus ret = deleteResource(destinationPath);
                if (ret != WebdavStatus.SC_NO_CONTENT)
                    return ret;
            }
        }

        // Don't allow creating text/html via copy/rename (circumventing script checking)
        if (!isSafeCopy(resource,destination))
            throw new DavException(WebdavStatus.SC_FORBIDDEN, "Cannot create 'text/html' file using copy.");

        // Copying source to destination
        LinkedHashMap<Path,WebdavStatus> errorList = new LinkedHashMap<>();
        WebdavStatus ret = copyResource(depth, resource, errorList, destinationPath);
        boolean result = ret == null;

        if ((!result) || (!errorList.isEmpty()))
            return sendReport(errorList);

        // Removing any lock-null resource which would be present at the destination path
        lockNullResources.remove(destinationPath);

        return successStatus;
    }


    /**
     * Copy a collection.
     *
     * @param src resources to be copied
     * @param errorList Hashtable containing the list of errors which occurred
     * during the copy operation
     * @param destPath Destination path
     */
    private WebdavStatus copyResource(int depth, WebdavResource src, Map<Path,WebdavStatus> errorList, Path destPath) throws DavException
    {
        _log.debug("Copy: {} To: {}", src.getPath(), destPath);

        // Checked per member, since a container's children include folders the user can't read
        if (!src.canRead(getUser(), true))
        {
            errorList.put(src.getPath(), WebdavStatus.SC_FORBIDDEN);
            return WebdavStatus.SC_FORBIDDEN;
        }

        WebdavResource dest = resolvePath(destPath);

        if (src.isCollection())
        {
            if (!dest.createCollection(getUser()))
            {
                errorList.put(dest.getPath(), WebdavStatus.SC_CONFLICT);
                return WebdavStatus.SC_CONFLICT;
            }
            if (depth == 0)
                return null;

            try
            {
                Collection<? extends WebdavResource> children = src.list();
                for (WebdavResource child : children)
                {
                    Path childDest = dest.getPath().append(child.getName());
                    copyResource(depth-1, child, errorList, childDest);
                }
            }
            catch (Exception e)
            {
                errorList.put(dest.getPath(), WebdavStatus.SC_INTERNAL_SERVER_ERROR);
                return WebdavStatus.SC_INTERNAL_SERVER_ERROR;
            }
        }
        else
        {
            try
            {
                boolean exists = dest.exists();
                dest.copyFrom(getUser(), src);
                if (exists)
                    dest.notify(getViewContext(), "overwrite: copied from " + src.getPath());
                else
                    dest.notify(getViewContext(), "create: copied from " + src.getPath());
                addToIndex(dest);
            }
            catch (IOException ex)
            {
                Resource parent = dest.parent();
                if (null != parent && !parent.exists())
                {
                    errorList.put(src.getPath(), WebdavStatus.SC_CONFLICT);
                    return WebdavStatus.SC_CONFLICT;
                }
                else
                {
                    errorList.put(src.getPath(), WebdavStatus.SC_INTERNAL_SERVER_ERROR);
                    return WebdavStatus.SC_INTERNAL_SERVER_ERROR;
                }
            }
        }

        return null;
    }

    /**
     * Holds lock information.
     */
    private static class LockInfo
    {
        public LockInfo()
        {
            // Ignore
        }


        // ------------------------------------------------- Instance Variables


        Path path = Path.rootPath;
        String type = "write";
        String scope = "exclusive";
        int depth = 0;
        String owner = "";
        /** Each token mapped to the id of the user who created it (RFC 4918 Section 6.4) */
        final Map<String, Integer> tokens = new ConcurrentHashMap<>();
        long expiresAt = 0;
        final Date creationDate = new Date();


        // ----------------------------------------------------- Public Methods


        /**
         * Get a String representation of this lock token.
         */
        @Override
        public String toString()
        {
            StringBuilder result =  new StringBuilder("Type:");
            result.append(type);
            result.append("\nScope:");
            result.append(scope);
            result.append("\nDepth:");
            result.append(depth);
            result.append("\nOwner:");
            result.append(owner);
            result.append("\nExpiration:");
            result.append(new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).format(expiresAt));
            for (String token : tokens.keySet())
            {
                result.append("\nToken:");
                result.append(token);
            }
            result.append("\n");
            return result.toString();
        }


        /**
         * Return true if the lock has expired.
         */
        public boolean hasExpired()
        {
            return (System.currentTimeMillis() > expiresAt);
        }


        /**
         * Return true if the lock is exclusive.
         */
        public boolean isExclusive()
        {
            return (scope.equals("exclusive"));
        }

        List<String> tokensCreatedBy(User user)
        {
            return tokens.entrySet().stream().filter(e -> e.getValue() == user.getUserId()).map(Map.Entry::getKey).toList();
        }

        /** RFC 4918 Section 6.4: a token submits the lock only for the user who created it */
        boolean isSubmittedBy(Set<String> submitted, User user)
        {
            return tokensCreatedBy(user).stream().anyMatch(token -> submitted.contains(LOCK_TOKEN_SCHEME + token));
        }


        /**
         * Appends this lock's activelock element.
         * @param visibleTokens the tokens to list: only their creator should see them, since anyone who can see the resource sees its locks
         */
        public void toXML(XMLWriter generatedXML, @Nullable String prefix, List<String> visibleTokens)
        {
            generatedXML.writeElement(prefix, "activelock", XMLWriter.OPENING);

            generatedXML.writeElement(prefix, "locktype", XMLWriter.OPENING);
            generatedXML.writeElement(prefix, type, XMLWriter.NO_CONTENT);
            generatedXML.writeElement(prefix, "locktype", XMLWriter.CLOSING);

            generatedXML.writeElement(prefix, "lockscope", XMLWriter.OPENING);
            generatedXML.writeElement(prefix, scope, XMLWriter.NO_CONTENT);
            generatedXML.writeElement(prefix, "lockscope", XMLWriter.CLOSING);

            generatedXML.writeElement(prefix, "depth", XMLWriter.OPENING);
            if (depth == maxDepth) {
                generatedXML.writeText("Infinity");
            } else {
                generatedXML.writeText("0");
            }
            generatedXML.writeElement(prefix, "depth", XMLWriter.CLOSING);

            generatedXML.writeElement(prefix, "owner", XMLWriter.OPENING);
            generatedXML.writeText(owner);
            generatedXML.writeElement(prefix, "owner", XMLWriter.CLOSING);

            generatedXML.writeElement(prefix, "timeout", XMLWriter.OPENING);
            long timeout = (expiresAt - System.currentTimeMillis()) / 1000;
            generatedXML.writeText("Second-" + timeout);
            generatedXML.writeElement(prefix, "timeout", XMLWriter.CLOSING);

            if (!visibleTokens.isEmpty())
            {
                generatedXML.writeElement(prefix, "locktoken", XMLWriter.OPENING);
                for (String token : visibleTokens)
                {
                    generatedXML.writeElement(prefix, "href", XMLWriter.OPENING);
                    generatedXML.writeText(LOCK_TOKEN_SCHEME + token);
                    generatedXML.writeElement(prefix, "href", XMLWriter.CLOSING);
                }
                generatedXML.writeElement(prefix, "locktoken", XMLWriter.CLOSING);
            }

            generatedXML.writeElement(prefix, "activelock", XMLWriter.CLOSING);
        }
    }


    private static class Range
    {
        long start;
        long end;
        long length;

        /**
         * Validate range.
         */
        boolean validate()
        {
            if (end >= length)
                end = length - 1;
            return ((start >= 0) && (end >= 0) && (start <= end) && (length > 0));
        }

        void recycle()
        {
            start = 0;
            end = 0;
            length = 0;
        }

        @Override
        public String toString()
        {
            return "[" + start + "-" + end + "," + length + "]";
        }
    }

    enum Find
    {
        FIND_BY_PROPERTY,
        FIND_ALL_PROP,
        FIND_PROPERTY_NAMES
    }


    /**
     * Create a new lock.
     */
    private static final int LOCK_CREATION = 0;


    /**
     * Refresh lock.
     */
    private static final int LOCK_REFRESH = 1;


    /**
     * Default lock timeout value.
     */
    private static final int DEFAULT_TIMEOUT = 3600;


    /**
     * Maximum lock timeout.
     */
    private static final int MAX_TIMEOUT = 604800;

    /**
     * Default namespace.
     */
    private static final String DEFAULT_NAMESPACE = "DAV:";


    /** This class is just to make .available() work as expected above */
    private class ReadAheadInputStream extends FilterInputStream
    {
        ByteArrayOutputStream bos = null;
        InputStream is;

        ReadAheadInputStream(InputStream is) throws IOException
        {
            super(is instanceof BufferedInputStream ? is : new BufferedInputStream(is));
            this.is = is;
            assert super.markSupported();
            byte[] buf = new byte[1];
            super.mark(1025);
            int r = super.read(buf);
            super.reset();
            assert r <= 0 || available() > 0;
            if (_log.isDebugEnabled())
                bos = new ByteArrayOutputStream();

            assert track(this.is);  // InputStream
            assert track(in);       // BufferedInputStream
            assert track(this);
        }

        @Override
        public int available() throws IOException
        {
            String method = getRequest().getMethod();
            // GET, HEAD, and MKCOL request have no inputstream and are correctly 'available=0' in http, but in https were showing 'available>0' (fix for ISSUE: 25318 and 25437)
            if (!"GET".equals(method) && !"HEAD".equals(method)) {
                return super.available();
            }
            return 0;
        }

        @Override
        public int read() throws IOException
        {
            int i = super.read();
            if (null != bos)
                bos.write(i);
            return i;
        }

        @Override
        public int read(byte @NotNull [] b) throws IOException
        {
            int r = super.read(b);
            if (null != bos && r > 0)
                bos.write(b, 0, r);
            return r;
        }

        @Override
        public int read(byte @NotNull [] b, int off, int len) throws IOException
        {
            int r = super.read(b, off, len);
            if (null != bos && r > 0)
                bos.write(b, off, r);
            return r;
        }

        @Override
        public void close() throws IOException
        {
            super.close();
            if (null != bos)
                _log.debug(bos.toString());
            bos = null;

            assert untrack(in);     // BufferedInputStream
            assert untrack(is);     // InputStream
            assert untrack(this);   // FilterStream
        }
    }



    static class UnauthorizedException extends DavException
    {
        UnauthorizedException(WebdavResource resource)
        {
            super(WebdavStatus.SC_UNAUTHORIZED);
            this.resource = resource;
        }
        UnauthorizedException(WebdavResource resource, String message)
        {
            super(WebdavStatus.SC_UNAUTHORIZED);
            this.resource = resource;
            this.message = message;
        }
    }

    WebdavStatus unauthorized(WebdavResource resource) throws DavException
    {
        throw new UnauthorizedException(resource);
    }

    WebdavStatus unauthorized(WebdavResource resource, List<String> messages) throws DavException
    {
        String message = null!=messages && !messages.isEmpty() ? messages.getFirst() : null;
        throw new UnauthorizedException(resource, message);
    }

    WebdavStatus notFound() throws DavException
    {
        return notFound(getResourcePath());
    }

    WebdavStatus notFound(Path path) throws DavException
    {
        throw new DavException(WebdavStatus.SC_NOT_FOUND, null, path);
    }

    private void checkReadOnly() throws DavException
    {
        if (_readOnly)
            throw new DavException(WebdavStatus.SC_FORBIDDEN);
    }


    private void checkLocked() throws DavException
    {
        checkLocked(getResourcePath());
    }


    private void checkLocked(Path path) throws DavException
    {
        if (LockResult.LOCKED == isLocked(path))
            throw new DavException(WebdavStatus.SC_LOCKED, path.toString());
    }


    /**
     * RFC 9110 Section 13.1, 13.2.2: 412 before a state-changing method when If-Match, If-None-Match or If-Unmodified-Since is false.
     * ETags compare as strings, the same way GET compares them.
     */
    private void checkPreconditions(@Nullable WebdavResource resource) throws DavException
    {
        // An unreadable resource answers as a missing one, so a 412 can't reveal its modified time or size
        boolean exists = null != resource && resource.exists() && resource.canRead(getUser(), false);
        String eTag = exists ? resource.getETag(true) : null;

        String ifMatch = getRequest().getHeader("If-Match");
        if (null != ifMatch)
        {
            if (!exists || !("*".equals(ifMatch.trim()) || matchesETag(ifMatch, eTag)))
                throw new DavException(WebdavStatus.SC_PRECONDITION_FAILED, "If-Match");
        }
        else if (exists)
        {
            // RFC 9110 Section 13.1.4: ignored when If-Match is present
            long since = getDateHeaderOrMissing("If-Unmodified-Since");
            if (since != -1 && resource.getLastModified() / 1000 > since / 1000)
                throw new DavException(WebdavStatus.SC_PRECONDITION_FAILED, "If-Unmodified-Since");
        }

        String ifNoneMatch = getRequest().getHeader("If-None-Match");
        if (null != ifNoneMatch && exists && ("*".equals(ifNoneMatch.trim()) || matchesETag(ifNoneMatch, eTag)))
            throw new DavException(WebdavStatus.SC_PRECONDITION_FAILED, "If-None-Match");
    }

    private static boolean matchesETag(String header, String eTag)
    {
        for (String candidate : header.split(","))
            if (candidate.trim().equals(eTag))
                return true;
        return false;
    }

    /** @return the header's time, or -1 when it is absent or not a valid HTTP-date (RFC 9110 Section 13.1.4 says to ignore an invalid one) */
    private long getDateHeaderOrMissing(String name)
    {
        try
        {
            return getRequest().getDateHeader(name);
        }
        catch (IllegalArgumentException x)
        {
            return -1;
        }
    }

    /** RFC 4918 Section 16: a DAV:error body naming the failed precondition */
    private WebdavStatus sendPreconditionError(WebdavStatus status, String precondition) throws IOException
    {
        getResponse().setStatus(status);
        getResponse().setContentType("application/xml; charset=UTF-8");
        Writer writer = getResponse().getWriter();
        writer.write("<?xml version=\"1.0\" encoding=\"utf-8\" ?>\n<D:error xmlns:D=\"DAV:\"><D:" + precondition + "/></D:error>");
        close(writer, "precondition error writer");
        return status;
    }

    /** RFC 4918 Section 10.7: the first Timeout value that parses, capped at MAX_TIMEOUT; DEFAULT_TIMEOUT when none does */
    static int parseLockTimeout(@Nullable String header)
    {
        for (String value : StringUtils.split(StringUtils.defaultString(header), ','))
        {
            value = value.trim();
            if (Strings.CI.equalsAny(value, "Infinite", "infinity"))
                return MAX_TIMEOUT;
            String seconds = Strings.CI.startsWith(value, "Second-") ? value.substring("Second-".length()) : "";
            if (seconds.matches("[0-9]+"))
            {
                long n = seconds.length() > 9 ? MAX_TIMEOUT : Long.parseLong(seconds);
                return 0 == n ? DEFAULT_TIMEOUT : (int) Math.min(n, MAX_TIMEOUT);
            }
        }
        return DEFAULT_TIMEOUT;
    }

    private void createEmptyResource(WebdavResource resource) throws DavException, IOException
    {
        Resource parent = resource.parent();
        if (null == parent || !parent.isCollection())
            throw new DavException(WebdavStatus.SC_CONFLICT, resource.getPath().getParent() + " is not a collection");
        checkAllowedFileName(resource.getName(), true);
        resource.copyFrom(getUser(), new FileStream.ByteArrayFileStream(new byte[0]));
        fireFileCreatedEvent(resource);
    }

    /** 423 when {@code root} or anything inside it is locked by a token the request doesn't carry */
    private void checkLockedBelow(Path root) throws DavException
    {
        List<Path> paths = lockPathsBelow(root);
        paths.add(root);
        for (Path p : paths)
            checkLocked(p);
    }

    /** Unexpired locks whose scope includes {@code path} */
    private static List<LockInfo> locksCovering(Path path)
    {
        List<LockInfo> locks = new ArrayList<>();
        synchronized (lockingLock)
        {
            // Drop expired locks rather than skip them: LOCK reads the maps directly, and would refuse a lock an expired one still occupies
            resourceLocks.values().removeIf(LockInfo::hasExpired);
            collectionLocks.removeIf(LockInfo::hasExpired);
            LockInfo lock = resourceLocks.get(path);
            if (null != lock)
                locks.add(lock);
            for (LockInfo coll : collectionLocks.toArray(new LockInfo[0]))
                if (path.startsWith(coll.path))
                    locks.add(coll);
        }
        return locks;
    }

    private List<Path> lockPathsBelow(Path root)
    {
        List<Path> paths = new ArrayList<>();
        synchronized (lockingLock)
        {
            for (LockInfo lock : resourceLocks.values().toArray(new LockInfo[0]))
                if (lock.path.startsWith(root) && !lock.hasExpired())
                    paths.add(lock.path);
            for (LockInfo lock : collectionLocks.toArray(new LockInfo[0]))
                if (lock.path.startsWith(root) && !lock.hasExpired())
                    paths.add(lock.path);
        }
        return paths;
    }

    private static void removeLocksBelow(Path root)
    {
        synchronized (lockingLock)
        {
            resourceLocks.keySet().removeIf(p -> p.startsWith(root));
            collectionLocks.removeIf(lock -> lock.path.startsWith(root));
            lockNullResources.keySet().removeIf(p -> p.startsWith(root));
            lockNullResources.values().forEach(paths -> paths.removeIf(p -> p.startsWith(root)));
        }
    }


    /** Path chars RFC 3986 Section 3.3 allows unencoded, less '+', which {@link PageFlowUtil#decode} reads as a space, and ';', which starts a path parameter Tomcat strips */
    private static final BitSet PATH_SEGMENT_SAFE = new BitSet(128);
    static
    {
        for (char c : "-._~!$&'()*,=:@".toCharArray())
            PATH_SEGMENT_SAFE.set(c);
        PATH_SEGMENT_SAFE.set('a', 'z' + 1);
        PATH_SEGMENT_SAFE.set('A', 'Z' + 1);
        PATH_SEGMENT_SAFE.set('0', '9' + 1);
    }

    /**
     * Percent-encodes one URL path segment, leaving the characters RFC 3986 allows there (e.g. '@', ':') as-is.
     * Unlike {@link PageFlowUtil#encodeURIComponent(String)} it doesn't encode "'", so don't use it for URLs placed in HTML or JavaScript.
     */
    static @NotNull String encodePathSegment(String s)
    {
        StringBuilder sb = new StringBuilder(s.length());
        for (byte b : s.getBytes(StringUtilsLabKey.DEFAULT_CHARSET))
        {
            int c = b & 0xFF;
            if (PATH_SEGMENT_SAFE.get(c))
                sb.append((char) c);
            else
                sb.append('%').append(Character.toUpperCase(Character.forDigit(c >> 4, 16))).append(Character.toUpperCase(Character.forDigit(c & 0xF, 16)));
        }
        return sb.toString();
    }

    /** Some clients compare hrefs as strings, so leave the characters RFC 3986 allows in a path unencoded */
    private String davHref(WebdavResource resource)
    {
        return resource.getLocalHref(getViewContext(), DavController::encodePathSegment);
    }

    /** Converts FileNotFound into SC_NOT_FOUND */
    @MustBeClosed
    @NotNull private InputStream getResourceInputStream(WebdavResource r, User user) throws IOException, DavException
    {
        try
        {
            InputStream result = r.getInputStream(user);
            if (result == null)
            {
                throw new DavException(WebdavStatus.SC_NOT_FOUND, String.valueOf(r.getPath()));
            }
            return result;
        }
        catch (FileNotFoundException fnfe)
        {
            throw new DavException(WebdavStatus.SC_NOT_FOUND, String.valueOf(r.getPath()), fnfe);
        }
    }



    Map<Closeable,Throwable> closables = new IdentityHashMap<>();

    boolean track(Closeable c)
    {
        closables.put(c, new Throwable());
        return true;
    }

    boolean untrack(Closeable c)
    {
        if (null != c)
            closables.remove(c);
        return true;
    }

    private void close(Closeable c, String msg)
    {
        try
        {
            if (null != c)
            {
                c.close();
                assert untrack(c);
            }
        }
        catch (Exception e)
        {
            log(msg, e);
        }
    }


    private static final Set<String> _tempFiles = new ConcurrentSkipListSet<>();
    private static final Set<Path> _tempResources = new ConcurrentHashSet<>();

    private void markTempFile(WebdavResource r)
    {
        _tempResources.add(r.getPath());
        markTempFile(r.getFile());
    }

    public static void markTempFile(File f)
    {
        if (null != f)
            _tempFiles.add(f.getPath());
    }
    
    public static boolean rmTempFile(WebdavResource r)
    {
        rmTempFile(r.getFile());
        return _tempResources.remove(r.getPath());
    }

    public static boolean rmTempFile(File f)
    {
        if (null != f)
            return _tempFiles.remove(f.getPath());
        return false;
    }

    public static boolean isTempFile(File f)
    {
        if (f != null)
            return _tempFiles.contains(f.getPath());
        return false;
    }

    private boolean isTempFile(WebdavResource r)
    {
        return _tempResources.contains(r.getPath());
    }

    public static ShutdownListener getShutdownListener()
    {
        return ShutdownListener.of("Temp file deletion", null, () -> {
                for (String path : new ArrayList<>(_tempFiles))
                    new File(path).delete();
            });
    }


    private void addToIndex(WebdavResource r)
    {
        _log.debug("addToIndex: {}", r.getPath());

        try
        {
            // a lot of tools up load temporary 0 length files, let's not index them
            if (!r.shouldIndex() || r.getContentLength() == 0 || r.getName().startsWith("._"))
            {
                _log.debug("!shouldIndex(): {}", r.getPath());
                return;
            }
        }
        catch (IOException x)
        {
            _log.debug("!shouldIndex(): {}", r.getPath(), x);
            return;
        }


        boolean isFile = r.isFile();
        // UNDONE: FileSystemResource.isFile() may not be correct after MoveAction
        // UNDONE: fix FileSystemResource or at least move this hack into MoveAction (CopyAction?)
        if (!isFile && null != r.getFile())
        {
            isFile = r.getFile().isFile();
            if (isFile)
            {
                resourceCache.remove(r.toDavPath());
                r = resolvePath(r.getPath());
                isFile = r.isFile();
            }
        }
        if (!isFile)
            return;

        if (isTempFile(r))
            return;
        
        SearchService.get().defaultTask().getQueue(ContainerManager.getForId(r.getContainerId()), SearchService.PRIORITY.modified).addResource(r);
    }


    private void removeFromIndex(WebdavResource r)
    {
        _log.debug("removeFromIndex: {}", r.getPath());
        SearchService.get().deleteResource(r.getDocumentId());
    }


    /**
     * There seems to be no 'legal' way to update the lastAccessedTime for a session
     * However, catalina.Session has an access() endAccess() method used when a request starts/ends
     */
    public static class SessionKeepAliveFilter extends FilterInputStream
    {
        static InputStream wrap(InputStream in, HttpServletRequest request)
        {
            HttpSession facade = request.getSession(true);
            HttpSession inner = null;
            try
            {
                // org.apache.catalina.Session inner = ((org.apache.catalina.session.StandardSessionFacade)facade).session;
                Field f = facade.getClass().getDeclaredField("session");
                f.setAccessible(true);
                inner = (HttpSession)f.get(facade);
            }
            catch (NoSuchFieldException | IllegalAccessException ignored) {}
            if (null == inner)
                inner = facade;
            Method access = null;
            Method endAccess = null;
            try
            {
                access = inner.getClass().getMethod("access");
                endAccess = inner.getClass().getMethod("endAccess");
            }
            catch (NoSuchMethodException ignored) {}
            if (null == access || null == endAccess)
                return in;
            return new SessionKeepAliveFilter(in, inner, access, endAccess);
        }

        final HttpSession session;
        final Method accessMethod;
        final Method endAccessMethod;
        long time;

        SessionKeepAliveFilter(InputStream in, HttpSession session, Method access, Method endAccess)
        {
            super(in);
            this.session = session;
            this.accessMethod = access;
            this.endAccessMethod = endAccess;
            // set up so that access() gets called immediately, for easier testing
            this.time = 0; // HeartBeat.currentTimeMillis();
            access();
        }

        private void access()
        {
            long now = HeartBeat.currentTimeMillis();
            if (now - time >= 60*1000)
            {
                time = now;
                try
                {
                    accessMethod.invoke(session);
                    endAccessMethod.invoke(session);
                }
                catch (IllegalAccessException | InvocationTargetException ignored) {}
            }
        }

        @Override
        public int read() throws IOException
        {
            access();
            return super.read();
        }

        @Override
        public int read(byte @NotNull [] bytes) throws IOException
        {
            access();
            return super.read(bytes, 0, bytes.length);
        }

        @Override
         public int read(byte @NotNull [] bytes, int i, int i1) throws IOException
        {
            access();
            return super.read(bytes, i, i1);
        }
    }

    void checkAllowedFileName(String s, boolean checkExtension) throws DavException
    {
        String msg = FileUtil.isAllowedFileName(s, checkExtension);
        if (null == msg)
            return;
        throw new DavException(WebdavStatus.SC_BAD_REQUEST, msg);
    }

    // Issue 35021
    static void checkFolderName(String name) throws DavException
    {
        if (StringUtils.trim(name).length() != name.length())
            throw new DavException(WebdavStatus.SC_CONFLICT, "Folder name may not have leading or trailing whitespace: '" + name + "'");
    }

    /** Checks each collection a request would create, from this one up to the first that exists */
    static void checkNewFolderNames(@Nullable Resource collection) throws DavException
    {
        for (Resource r = collection; null != r && !r.exists(); r = r.parent())
            checkFolderName(r.getName());
    }

    @TestWhen(TestWhen.When.BVT)
    public static class TestCase extends AbstractContainerScopingTest
    {
        @Test
        public void testEncodePathSegment()
        {
            record Case(String plain, String encoded) {}
            for (Case c : List.of(
                    new Case("@files", "@files"),
                    new Case("a:b=d,e$f&g'h(i)j*k!l~m_n-o.p", "a:b=d,e$f&g'h(i)j*k!l~m_n-o.p"),
                    new Case("a;b", "a%3Bb"),
                    new Case("a+b c", "a%2Bb%20c"),
                    new Case("a/b?c#d%e", "a%2Fb%3Fc%23d%25e"),
                    new Case("<\"snow☃man\">", "%3C%22snow%E2%98%83man%22%3E")))
            {
                assertEquals(c.plain(), c.encoded(), encodePathSegment(c.plain()));
                assertEquals(c.plain(), c.plain(), PageFlowUtil.decode(c.encoded()));
            }
        }

        @Test
        public void testWin32TimeParsing()
        {
            assertNull(parseWin32Time("BogusDate"));
            assertEquals(Long.valueOf(1540256025000L), parseWin32Time(" Tue, 23 Oct 2018 00:53:45 GMT "));
        }

        @Test
        public void testElementName()
        {
            assertFalse(XMLWriter.isValidXmlElementName(""));
            assertFalse(XMLWriter.isValidXmlElementName("na me"));
            assertFalse(XMLWriter.isValidXmlElementName("na<me"));
            assertTrue(XMLWriter.isValidXmlElementName("name3"));
            assertFalse(XMLWriter.isValidXmlElementName("3name"));
            assertTrue(XMLWriter.isValidXmlElementName("name.3"));
            assertFalse(XMLWriter.isValidXmlElementName(".name"));
            assertTrue(XMLWriter.isValidXmlElementName("_xml"));
            assertFalse(XMLWriter.isValidXmlElementName("xml_"));
        }

        private File _scratchDir;

        @After
        public void deleteScratchDir()
        {
            if (null != _scratchDir)
                FileUtil.deleteDir(_scratchDir);
        }

        // Issue 35021: no way of creating a folder over WebDAV may give it leading or trailing whitespace
        @Test
        public void testFolderNameWhitespace() throws Exception
        {
            Container folder = getSharedContainer("FolderNames");
            User editor = createUserInRole(folder, EditorRole.class);
            _scratchDir = FileUtil.appendName(MoveActionContainerScopingTestCase.ensureFilesDir(folder), GUID.makeHash());
            File source = FileUtil.appendName(_scratchDir, "source");
            Path base = MoveActionContainerScopingTestCase.filesPath(folder).append(_scratchDir.getName());
            Path sourcePath = base.append(source.getName());
            Map<String, String> intermediates = Map.of("createIntermediates", "true");

            interface Request { MockHttpServletResponse send(String name) throws Exception; }
            record Op(String method, Request request) {}
            List<Op> ops = List.of(
                    new Op("MKCOL", name -> MoveActionContainerScopingTestCase.doRequest("MKCOL", folder, base.append(name), editor, Map.of(), null)),
                    new Op("MKCOL collection", name -> MoveActionContainerScopingTestCase.doRequest("MKCOL", folder, base.append(name, true), editor, Map.of(), null)),
                    new Op("MKCOL intermediate", name -> MoveActionContainerScopingTestCase.doRequest("MKCOL", folder, base.append(name, "child"), editor, Map.of(), null, intermediates)),
                    new Op("PUT intermediate", name -> MoveActionContainerScopingTestCase.doRequest("PUT", folder, base.append(name, "a.txt"), editor, Map.of(), "x", intermediates)),
                    new Op("COPY", name -> MoveActionContainerScopingTestCase.doRequest("COPY", folder, sourcePath, editor, Map.of("Destination", base.append(name).encode(null, null, DavController::encodePathSegment)), null)),
                    new Op("MOVE", name -> MoveActionContainerScopingTestCase.doRequest("MOVE", folder, sourcePath, editor, Map.of("Destination", base.append(name).encode(null, null, DavController::encodePathSegment)), null)));

            // The plain-name row runs last: it proves each request is well formed, and its MOVE takes the source away
            record Case(String prefix, String suffix, WebdavStatus expected) {}
            for (Case c : List.of(
                    new Case("\n", "", WebdavStatus.SC_CONFLICT),
                    new Case("\r", "", WebdavStatus.SC_CONFLICT),
                    new Case("\t", "", WebdavStatus.SC_CONFLICT),
                    new Case("", "\n", WebdavStatus.SC_CONFLICT),
                    new Case("", "\r", WebdavStatus.SC_CONFLICT),
                    new Case("", "\t", WebdavStatus.SC_CONFLICT),
                    new Case("", "", WebdavStatus.SC_CREATED)))
            {
                for (int i = 0; i < ops.size(); i++)
                {
                    String name = c.prefix() + "folder" + i + c.suffix();
                    String label = ops.get(i).method() + " " + JSONObject.quote(name);
                    FileUtil.mkdirs(source);
                    assertEquals(label, c.expected().code, ops.get(i).request().send(name).getStatus());
                    if (c.expected() == WebdavStatus.SC_CONFLICT)
                    {
                        assertFalse(label + " created it", FileUtil.appendName(_scratchDir, name).exists());
                        assertFalse(label + " created it trimmed", FileUtil.appendName(_scratchDir, name.strip()).exists());
                        assertTrue(label + " lost the source", source.isDirectory());
                    }
                }
            }
        }

        // RFC 4918 Section 6.4: only a lock's creator may use its token, and only the creator or an admin may remove the lock
        @Test
        public void testLockBelongsToItsCreator() throws Exception
        {
            Container folder = getSharedContainer("Lock");
            User owner = createUserInRole(folder, EditorRole.class);
            User other = createUserInRole(folder, EditorRole.class);
            File file = MoveActionContainerScopingTestCase.writeFile(MoveActionContainerScopingTestCase.ensureFilesDir(folder), "owned.txt");
            Path path = MoveActionContainerScopingTestCase.filesPath(folder).append(file.getName());

            MockHttpServletResponse lock = doLock(folder, path, owner);
            assertEquals(HttpServletResponse.SC_OK, lock.getStatus());
            String token = lock.getHeader("Lock-Token");
            assertNotNull(token);
            try
            {
                String uri = IfHeader.parseCodedUrl(token);
                assertTrue("The creator's PROPFIND shows the token", propfind(folder, path, owner).contains(uri));
                assertFalse("Another user's PROPFIND shows the token", propfind(folder, path, other).contains(uri));

                Map<String, Object> submit = Map.of("If", "(" + token + ")");
                assertEquals("PUT with another user's token", WebdavStatus.SC_LOCKED.code, MoveActionContainerScopingTestCase.doRequest("PUT", folder, path, other, submit, "stolen").getStatus());
                assertEquals("UNLOCK with another user's token", HttpServletResponse.SC_FORBIDDEN, MoveActionContainerScopingTestCase.doRequest("UNLOCK", folder, path, other, Map.of("Lock-Token", token), null).getStatus());
                assertEquals("secret", Files.readString(file.toPath()));

                int put = MoveActionContainerScopingTestCase.doRequest("PUT", folder, path, owner, submit, "mine").getStatus();
                assertTrue("PUT with the creator's own token got " + put, put < 300);
                unlock(folder, path, getAdmin(), token);
            }
            finally
            {
                MoveActionContainerScopingTestCase.doRequest("UNLOCK", folder, path, owner, Map.of("Lock-Token", token), null);
            }
        }

        private static String propfind(Container folder, Path path, User user) throws Exception
        {
            return MoveActionContainerScopingTestCase.doRequest("PROPFIND", folder, path, user, Map.of("Depth", "0"), null).getContentAsString();
        }

        // RFC 4918 Section 6.6: an expired lock is gone, so it can't block a new one
        @Test
        public void testExpiredLockIsGone() throws Exception
        {
            Container folder = getSharedContainer("Lock");
            User first = createUserInRole(folder, EditorRole.class);
            User second = createUserInRole(folder, EditorRole.class);
            File file = MoveActionContainerScopingTestCase.writeFile(MoveActionContainerScopingTestCase.ensureFilesDir(folder), "expiring.txt");
            Path path = MoveActionContainerScopingTestCase.filesPath(folder).append(file.getName());

            assertEquals(HttpServletResponse.SC_OK, doLock(folder, path, first).getStatus());
            synchronized (lockingLock)
            {
                LockInfo stale = resourceLocks.get(path);
                assertNotNull("The first lock", stale);
                stale.expiresAt = 0;
            }

            MockHttpServletResponse lock = doLock(folder, path, second);
            String token = lock.getHeader("Lock-Token");
            try
            {
                assertEquals("LOCK over an expired lock", HttpServletResponse.SC_OK, lock.getStatus());
            }
            finally
            {
                if (null != token)
                    unlock(folder, path, second, token);
            }
        }

        @Test
        public void testLockTimeoutParsing()
        {
            record Case(@Nullable String header, int seconds) {}
            for (Case c : List.of(
                    new Case(null, DEFAULT_TIMEOUT),
                    new Case("Second-30", 30),
                    new Case("second-30", 30),
                    new Case("Second-0", DEFAULT_TIMEOUT),
                    new Case("Second-abc", DEFAULT_TIMEOUT),
                    new Case("Second--1", DEFAULT_TIMEOUT),
                    new Case("Second--2147484", DEFAULT_TIMEOUT),
                    new Case("Second-4100000000", MAX_TIMEOUT),
                    new Case("Infinite", MAX_TIMEOUT),
                    new Case("Infinite, Second-4100000000", MAX_TIMEOUT),
                    new Case("Extend-5, Second-30", 30),
                    new Case("bogus", DEFAULT_TIMEOUT)))
            {
                assertEquals(c.header(), c.seconds(), parseLockTimeout(c.header()));
            }
        }

        // Conditional headers must not reveal the modified time or size of a file the user can't read
        @Test
        public void testPreconditionsNeedRead() throws Exception
        {
            Container folder = createRestrictedContainer("Unreadable");
            User outsider = createUser();
            File file = MoveActionContainerScopingTestCase.writeFile(MoveActionContainerScopingTestCase.ensureFilesDir(folder));
            Path path = MoveActionContainerScopingTestCase.filesPath(folder).append(file.getName());
            String copy = MoveActionContainerScopingTestCase.filesPath(folder).append("copy.txt").encode(null, null, DavController::encodePathSegment);

            for (String since : List.of("Thu, 01 Jan 1970 00:00:00 GMT", "Fri, 31 Dec 9999 23:59:59 GMT"))
            {
                for (String method : List.of("PUT", "DELETE", "COPY", "MOVE"))
                {
                    Map<String, Object> headers = Map.of("If-Unmodified-Since", since, "Destination", copy);
                    int status = MoveActionContainerScopingTestCase.doRequest(method, folder, path, outsider, headers, "x").getStatus();
                    assertEquals(method + " If-Unmodified-Since " + since, HttpServletResponse.SC_FORBIDDEN, status);
                }
            }
            assertEquals("secret", Files.readString(file.toPath()));
        }

        // A cross-site form can POST, so a POST that becomes a method changing state needs the CSRF token
        @Test
        public void testMethodOverrideNeedsCsrfToken() throws Exception
        {
            Container folder = getSharedContainer("Files");
            User editor = createUserInRole(folder, EditorRole.class);
            File file = MoveActionContainerScopingTestCase.writeFile(MoveActionContainerScopingTestCase.ensureFilesDir(folder), "forged.txt");
            Path path = MoveActionContainerScopingTestCase.filesPath(folder).append(file.getName());

            MockHttpServletRequest read = MoveActionContainerScopingTestCase.davRequest("POST", folder, path, editor, Map.of("Depth", "0"), null, Map.of("method", "PROPFIND"));
            read.removeHeader(CSRFUtil.csrfHeader);
            assertEquals("PROPFIND by POST without a token", WebdavStatus.SC_MULTI_STATUS.code, MoveActionContainerScopingTestCase.send(read).getStatus());

            MockHttpServletRequest forged = MoveActionContainerScopingTestCase.davRequest("POST", folder, path, editor, Map.of(), null, Map.of("method", "DELETE"));
            forged.removeHeader(CSRFUtil.csrfHeader);
            assertEquals("DELETE by POST without a token", HttpServletResponse.SC_FORBIDDEN, MoveActionContainerScopingTestCase.send(forged).getStatus());
            assertTrue("The file survives a forged DELETE", file.exists());

            assertEquals("DELETE by POST with the token", HttpServletResponse.SC_NO_CONTENT, MoveActionContainerScopingTestCase.doRequest("POST", folder, path, editor, Map.of(), null, Map.of("method", "DELETE")).getStatus());
            assertFalse(file.exists());
        }

        // COPY recurses into a container's children, which include folders the user can't read
        @Test
        public void testCopySkipsUnreadableMembers() throws Exception
        {
            Container source = createContainer("CopySource");
            Container hidden = createChildContainer(source, "Hidden");
            MutableSecurityPolicy policy = new MutableSecurityPolicy(hidden);
            policy.addRoleAssignment(getAdmin(), ReaderRole.class);
            SecurityPolicyManager.savePolicyForTests(policy, getAdmin());
            MoveActionContainerScopingTestCase.writeFile(MoveActionContainerScopingTestCase.ensureFilesDir(hidden), "hidden.txt");
            MoveActionContainerScopingTestCase.writeFile(MoveActionContainerScopingTestCase.ensureFilesDir(source), "visible.txt");
            Container target = createContainer("CopyTarget");
            File targetDir = MoveActionContainerScopingTestCase.ensureFilesDir(target);
            User user = createUserInRole(source, ReaderRole.class);
            grantRole(user, target, EditorRole.class);

            Path from = WebdavService.getPath().append(source.getParsedPath());
            String to = MoveActionContainerScopingTestCase.filesPath(target).append("copied").encode(null, null, DavController::encodePathSegment);
            MockHttpServletResponse copy = MoveActionContainerScopingTestCase.doRequest("COPY", source, from, user, Map.of("Destination", to, "Depth", "infinity"), null);

            Set<String> copied;
            try (var files = Files.walk(targetDir.toPath()))
            {
                copied = files.map(p -> p.getFileName().toString()).collect(Collectors.toSet());
            }
            assertTrue("COPY got " + copy.getStatus() + " " + copy.getContentAsString() + " and copied " + copied, copied.contains("visible.txt"));
            assertFalse("COPY copied a file from a folder the user can't read", copied.contains("hidden.txt"));
        }

        @Test
        public void testPutHonorsDisabledUpload() throws Exception
        {
            Assume.assumeTrue("Needs a premium module", PremiumService.get().isDisableFileUploadSupported());
            Container folder = getSharedContainer("Files");
            User editor = createUserInRole(folder, EditorRole.class);
            File dir = MoveActionContainerScopingTestCase.ensureFilesDir(folder);
            Path path = MoveActionContainerScopingTestCase.filesPath(folder).append("blocked.txt");

            boolean disabled = AppProps.getInstance().isFileUploadDisabled();
            setFileUploadDisabled(true);
            try
            {
                assertEquals("PUT while upload is disabled", HttpServletResponse.SC_METHOD_NOT_ALLOWED, MoveActionContainerScopingTestCase.doRequest("PUT", folder, path, editor, Map.of(), "x").getStatus());
                assertFalse(FileUtil.appendName(dir, path.getName()).exists());
            }
            finally
            {
                setFileUploadDisabled(disabled);
            }
        }

        private void setFileUploadDisabled(boolean disabled)
        {
            WriteableAppProps props = AppProps.getWriteableInstance();
            props.setFileUploadDisabled(disabled);
            props.save(getAdmin());
        }

        // A PUT with Content-Range changes the file only when the body fills the range exactly
        @Test
        public void testPartialPut() throws Exception
        {
            Container folder = getSharedContainer("Files");
            User editor = createUserInRole(folder, EditorRole.class);
            File file = MoveActionContainerScopingTestCase.writeFile(MoveActionContainerScopingTestCase.ensureFilesDir(folder), "partial.txt");
            Path path = MoveActionContainerScopingTestCase.filesPath(folder).append(file.getName());

            record Case(String range, String body, int status, String content) {}
            for (Case c : List.of(
                    new Case("bytes 1-3/*", "EC", HttpServletResponse.SC_BAD_REQUEST, "secret"),
                    new Case("bytes 1-3/*", "ECRE", HttpServletResponse.SC_BAD_REQUEST, "secret"),
                    new Case("bytes 0-2147483000/*", "ECR", HttpServletResponse.SC_BAD_REQUEST, "secret"),
                    new Case("bytes 7-8/*", "xx", WebdavStatus.SC_REQUESTED_RANGE_NOT_SATISFIABLE.code, "secret"),
                    new Case("bytes 1-3/*", "ECR", HttpServletResponse.SC_CREATED, "sECRet"),
                    new Case("bytes 6-8/*", "ive", HttpServletResponse.SC_CREATED, "sECRetive")))
            {
                String label = c.range() + " with " + c.body();
                assertEquals(label, c.status(), MoveActionContainerScopingTestCase.doRequest("PUT", folder, path, editor, Map.of("Content-Range", c.range()), c.body()).getStatus());
                assertEquals(label, c.content(), Files.readString(file.toPath()));
            }
        }

        // Malformed headers get a client error, not a 500
        @Test
        public void testMalformedRangeAndTimeout() throws Exception
        {
            Container folder = getSharedContainer("Files");
            User editor = createUserInRole(folder, EditorRole.class);
            File file = MoveActionContainerScopingTestCase.writeFile(MoveActionContainerScopingTestCase.ensureFilesDir(folder), "ranged.txt");
            Path path = MoveActionContainerScopingTestCase.filesPath(folder).append(file.getName());

            assertEquals("Range: bytes", WebdavStatus.SC_REQUESTED_RANGE_NOT_SATISFIABLE.code, MoveActionContainerScopingTestCase.doRequest("GET", folder, path, editor, Map.of("Range", "bytes"), null).getStatus());

            MockHttpServletResponse lock = MoveActionContainerScopingTestCase.doRequest("LOCK", folder, path, editor, Map.of("Depth", "0", "Timeout", "Second-abc"), LOCK_BODY);
            String token = lock.getHeader("Lock-Token");
            if (null != token)
                unlock(folder, path, editor, token);
            assertEquals("Timeout: Second-abc", HttpServletResponse.SC_OK, lock.getStatus());
        }

        // GH Issue 1392: LOCK requires a login plus write (or, for a new name, create) access, and OPTIONS offers it only then
        @Test
        public void testLockRequiresWritePermission() throws Exception
        {
            allowGuestAccess();
            Container folder = getSharedContainer("Lock");
            User reader = createUserInRole(folder, ReaderRole.class);
            User author = createUserInRole(folder, AuthorRole.class);
            User editor = createUserInRole(folder, EditorRole.class);

            MoveActionContainerScopingTestCase.writeFile(MoveActionContainerScopingTestCase.ensureFilesDir(folder));
            Path existing = MoveActionContainerScopingTestCase.filesPath(folder).append("secret.txt");
            Path created = MoveActionContainerScopingTestCase.filesPath(folder).append("new.txt");

            record Case(String who, User user, Path path, int expected) {}
            for (Case c : List.of(
                    new Case("guest", User.guest, existing, HttpServletResponse.SC_UNAUTHORIZED),
                    new Case("guest", User.guest, created, HttpServletResponse.SC_UNAUTHORIZED),
                    new Case("reader", reader, existing, HttpServletResponse.SC_FORBIDDEN),
                    new Case("reader", reader, created, HttpServletResponse.SC_FORBIDDEN),
                    new Case("author", author, existing, HttpServletResponse.SC_FORBIDDEN),
                    new Case("author", author, created, HttpServletResponse.SC_CREATED),
                    new Case("editor", editor, existing, HttpServletResponse.SC_OK)))
            {
                String label = c.who() + " " + c.path().getName();
                MockHttpServletResponse resp = doLock(folder, c.path(), c.user());
                String token = resp.getHeader("Lock-Token");
                if (null != token)
                    unlock(folder, c.path(), c.user(), token);
                assertEquals("LOCK by " + label, c.expected(), resp.getStatus());
                boolean granted = c.expected() < 300;
                assertEquals("Lock-Token for " + label, granted, null != token);

                // Marks the guest as a browser so OPTIONS answers instead of demanding a login
                MockHttpServletResponse options = MoveActionContainerScopingTestCase.doRequest("OPTIONS", folder, c.path(), c.user(), Map.of("x-requested-with", "XMLHttpRequest"), null);
                assertEquals("OPTIONS by " + label, HttpServletResponse.SC_OK, options.getStatus());
                String allow = options.getHeader("Allow");
                assertNotNull("Allow for " + label, allow);
                assertEquals("Allow offers LOCK to " + label + ": " + allow, granted, List.of(allow.split(",\\s*")).contains("LOCK"));
            }
        }

        // A guest can't take a lock even when Guests may edit, but must still honor one
        @Test
        public void testGuestBlockedByLock() throws Exception
        {
            allowGuestAccess();
            // Own folder, since the Guests grant would leak into tests sharing one
            Container folder = createContainer("GuestEditor");
            // Every user is in Guests, so this makes the editor an Editor too
            grantRole(SecurityManager.getGroup(Group.groupGuests), folder, EditorRole.class);
            User editor = createUser();
            File file = MoveActionContainerScopingTestCase.writeFile(MoveActionContainerScopingTestCase.ensureFilesDir(folder));
            Path path = MoveActionContainerScopingTestCase.filesPath(folder).append(file.getName());

            assertEquals("A guest LOCK", HttpServletResponse.SC_UNAUTHORIZED, doLock(folder, path, User.guest).getStatus());

            MockHttpServletResponse lock = doLock(folder, path, editor);
            assertEquals(HttpServletResponse.SC_OK, lock.getStatus());
            String token = lock.getHeader("Lock-Token");
            assertNotNull(token);
            try
            {
                MockHttpServletResponse put = MoveActionContainerScopingTestCase.doRequest("PUT", folder, path, User.guest, Map.of(), "overwritten");
                assertEquals("A guest PUT to a locked file", WebdavStatus.SC_LOCKED.code, put.getStatus());
                assertEquals("secret", Files.readString(file.toPath()));
            }
            finally
            {
                unlock(folder, path, editor, token);
            }
        }

        // A collection lock conflicts with a lock inside it, returns a Lock-Token, and UNLOCK releases it
        @Test
        public void testCollectionLock() throws Exception
        {
            Container folder = getSharedContainer("Lock");
            User owner = createUserInRole(folder, EditorRole.class);
            User other = createUserInRole(folder, EditorRole.class);
            File file = MoveActionContainerScopingTestCase.writeFile(MoveActionContainerScopingTestCase.ensureFilesDir(folder));
            Path dir = MoveActionContainerScopingTestCase.filesPath(folder);
            Path filePath = dir.append(file.getName());
            Path child = dir.append("child.txt");

            MockHttpServletResponse fileLock = doLock(folder, filePath, other);
            assertEquals("File LOCK", HttpServletResponse.SC_OK, fileLock.getStatus());
            String fileToken = fileLock.getHeader("Lock-Token");
            assertNotNull(fileToken);
            try
            {
                assertEquals("Collection LOCK over a locked file", HttpServletResponse.SC_CONFLICT, doLock(folder, dir, owner, "infinity").getStatus());
            }
            finally
            {
                unlock(folder, filePath, other, fileToken);
            }

            MockHttpServletResponse lock = doLock(folder, dir, owner, "infinity");
            assertEquals("Collection LOCK", HttpServletResponse.SC_OK, lock.getStatus());
            String token = lock.getHeader("Lock-Token");
            assertNotNull("Lock-Token for a collection lock", token);

            assertEquals("PUT under another user's collection lock", WebdavStatus.SC_LOCKED.code, MoveActionContainerScopingTestCase.doRequest("PUT", folder, child, other, Map.of(), "x").getStatus());
            unlock(folder, dir, owner, token);
            assertEquals("PUT after UNLOCK", HttpServletResponse.SC_CREATED, MoveActionContainerScopingTestCase.doRequest("PUT", folder, child, other, Map.of(), "x").getStatus());
        }

        private static MockHttpServletResponse doLock(Container folder, Path path, User user) throws Exception
        {
            return doLock(folder, path, user, "0");
        }

        private static final String LOCK_BODY = """
                <?xml version="1.0" encoding="utf-8" ?>
                <D:lockinfo xmlns:D="DAV:">
                  <D:lockscope><D:exclusive/></D:lockscope>
                  <D:locktype><D:write/></D:locktype>
                  <D:owner>junit</D:owner>
                </D:lockinfo>""";

        private static MockHttpServletResponse doLock(Container folder, Path path, User user, String depth) throws Exception
        {
            return MoveActionContainerScopingTestCase.doRequest("LOCK", folder, path, user, Map.of("Depth", depth, "Timeout", "Second-60"), LOCK_BODY);
        }

        // Locks live in static maps, so release each one rather than leave it for later tests
        private static void unlock(Container folder, Path path, User user, String token) throws Exception
        {
            assertEquals("UNLOCK " + path, HttpServletResponse.SC_NO_CONTENT, MoveActionContainerScopingTestCase.doRequest("UNLOCK", folder, path, user, Map.of("Lock-Token", token), null).getStatus());
        }

    }

    public static class MoveActionContainerScopingTestCase extends AbstractContainerScopingTest
    {
        private Container _folder;
        private User _mover;

        @Before
        public void setUp() throws Exception
        {
            _folder = createContainer("Folder");
            // Author = Read + Insert but NOT Delete. This lets the caller pass the source-read and destination-create
            // checks so a same-folder MOVE's outcome turns solely on the source-delete guard under test.
            _mover = createUserInRole(_folder, AuthorRole.class);
        }

        // Documents the precondition the MOVE fix relies on: MOVE removes the source, so it requires Delete there.
        // An Author can read and create but, lacking Delete, must not be able to rename/move.
        @Test
        public void testRenamePermissionInvariant()
        {
            WebdavResource files = WebdavService.get().lookup(filesPath(_folder));
            assertNotNull("Expected a @files webdav node for the test folder", files);
            assertTrue("Author should be able to read @files", files.canRead(_mover, true));
            assertTrue("Author should be able to create in @files (so the destination check passes)", files.canCreate(_mover, true));
            assertFalse("Author must NOT be able to rename/move @files (lacks Delete)", files.canRename(_mover, true));
            assertTrue("Admin should be able to rename @files", files.canRename(getAdmin(), true));
        }

        // Drives an actual MOVE through WebdavServlet/DavController. The caller can read and create in the (single)
        // folder but cannot delete, so only the source-delete guard can forbid the move. Without the fix the move
        // succeeds (SC_CREATED), removing a file the caller has no right to delete; with the fix it is forbidden.
        @Test
        public void testMoveActionRequiresSourceDelete() throws Exception
        {
            File dir = ensureFilesDir(_folder);
            File srcFile = writeFile(dir);
            assertTrue("Source file should resolve through the resolver", WebdavService.get().lookup(filesPath(_folder).append("secret.txt")).exists());

            Path src = filesPath(_folder).append("secret.txt");
            Path dest = filesPath(_folder).append("moved.txt");

            MockHttpServletResponse resp = doMove(_folder, src, dest, _mover);
            assertEquals("A caller without Delete on the source must be forbidden from MOVE", HttpServletResponse.SC_FORBIDDEN, resp.getStatus());
            assertTrue("Source file must still exist after a forbidden move", srcFile.exists());

            // Positive control: the same MOVE driven by an admin (who has Delete, hence rename) succeeds, proving the
            // guard forbids only the under-privileged caller rather than every MOVE.
            MockHttpServletResponse adminResp = doMove(_folder, src, dest, getAdmin());
            assertEquals("An admin must be allowed to MOVE", HttpServletResponse.SC_CREATED, adminResp.getStatus());
            assertFalse("Source file should no longer exist after a successful move", srcFile.exists());
            assertTrue("Destination file should exist after a successful move", new File(dir, "moved.txt").exists());
        }

        // Ensure moves by a caller who CAN delete in the source but lacks Insert in the target are forbidden
        @Test
        public void testMoveActionRequiresTargetCreate() throws Exception
        {
            Container source = createContainer("DeleteSource");
            Container target = createContainer("NoInsertTarget");

            // Editor in the source (Read+Insert+Update+Delete) -> passes the source read and delete checks.
            // Reader in the target (no Insert) -> proves read access to the target is not enough; Insert is required.
            User editorInSourceOnly = createUserInRole(source, EditorRole.class);
            grantRole(editorInSourceOnly, target, ReaderRole.class);

            File srcDir = ensureFilesDir(source);
            File targetDir = ensureFilesDir(target);
            File srcFile = writeFile(srcDir);

            Path src = filesPath(source).append("secret.txt");
            Path dest = filesPath(target).append("moved.txt");

            MockHttpServletResponse resp = doMove(source, src, dest, editorInSourceOnly);
            assertEquals("A caller without Insert on the target must be forbidden from MOVE", HttpServletResponse.SC_FORBIDDEN, resp.getStatus());
            assertTrue("Source file must still exist after a forbidden move", srcFile.exists());
            assertFalse("Destination file must not have been created", FileUtil.appendName(targetDir, "moved.txt").exists());

            // Positive control: a caller who is also Editor (hence Insert) in the target can complete the same
            // cross-container MOVE, proving the destination guard forbids only the under-privileged caller.
            User editorInBoth = createUserInRole(source, EditorRole.class);
            grantRole(editorInBoth, target, EditorRole.class);
            MockHttpServletResponse okResp = doMove(source, src, dest, editorInBoth);
            assertEquals("With Insert on the target the MOVE must succeed", HttpServletResponse.SC_CREATED, okResp.getStatus());
            assertFalse("Source file should no longer exist after a successful move", srcFile.exists());
            assertTrue("Destination file should exist after a successful move", FileUtil.appendName(targetDir, "moved.txt").exists());
        }

        // A path under a container that doesn't exist resolves to an UnboundResource
        @Test
        public void testMissingContainerRefusesCreate() throws Exception
        {
            Path missing = WebdavService.getPath().append(GUID.makeGUID()).append(FileContentService.FILES_LINK);
            WebdavResource resource = WebdavService.get().lookup(missing.append("x.txt"));
            assertNotNull(resource);
            assertFalse(resource.canCreate(getAdmin(), true));
            assertFalse(resource.canCreateCollection(getAdmin(), true));
            assertFalse(resource.canWrite(getAdmin(), true));

            File srcFile = writeFile(ensureFilesDir(_folder));
            MockHttpServletResponse resp = doMove(_folder, filesPath(_folder).append("secret.txt"), missing.append("moved.txt"), getAdmin());
            assertEquals("A MOVE into a missing container must be refused, not fail", HttpServletResponse.SC_FORBIDDEN, resp.getStatus());
            assertTrue(srcFile.exists());
        }

        // A file that backs experiment data (used by a run) can be moved but not deleted. Test via Java API
        @Test
        public void testImportedFileCanMoveButNotDelete() throws Exception
        {
            File dir = ensureFilesDir(_folder);
            File srcFile = writeFile(dir, "imported.txt");
            importFileIntoRun(_folder, srcFile);

            User admin = getAdmin();
            WebdavResource resource = WebdavService.get().lookup(filesPath(_folder).append("imported.txt"));
            assertNotNull("Imported file should resolve through the resolver", resource);
            assertTrue("Imported file should exist", resource.exists());
            assertFalse("Precondition: a file used by a run must report a non-empty action list", resource.getActions(admin).isEmpty());

            List<String> messages = new ArrayList<>();
            assertFalse("Admin must NOT be able to delete a file that has been imported by an assay", resource.canDelete(admin, true, messages));
            assertTrue("canDelete() should explain that the file was imported by an assay", messages.stream().anyMatch(m -> m.contains("imported by an assay")));
            assertTrue("Admin MUST still be able to move a file that has been imported by an assay", resource.canMove(admin));
        }

        // A file that backs experiment data (used by a run) can be moved but not deleted. Test via WebDAV HTTP request
        @Test
        public void testMoveActionMovesImportedFileButDeleteForbidden() throws Exception
        {
            File dir = ensureFilesDir(_folder);

            // DELETE of a file imported by a run is forbidden, and the file survives.
            File imported = writeFile(dir, "imported.txt");
            importFileIntoRun(_folder, imported);
            MockHttpServletResponse deleteResp = doDelete(_folder, filesPath(_folder).append(imported.getName()), getAdmin());
            assertEquals("DELETE of a file imported by an assay must be forbidden", HttpServletResponse.SC_FORBIDDEN, deleteResp.getStatus());
            assertTrue("File must still exist after a forbidden delete", imported.exists());

            // MOVE of an imported file succeeds, relocating it within the file root.
            Path src = filesPath(_folder).append(imported.getName());
            Path dest = filesPath(_folder).append("moved.txt");
            MockHttpServletResponse moveResp = doMove(_folder, src, dest, getAdmin());
            assertEquals("MOVE of a file imported by an assay must succeed", HttpServletResponse.SC_CREATED, moveResp.getStatus());
            assertFalse("Source file should no longer exist after a successful move", imported.exists());
            assertTrue("Destination file should exist after a successful move", FileUtil.appendName(dir, dest.getName()).exists());
        }

        // Ensure special nodes like @pipeline can't be deleted or moved
        @Test
        public void testNonDeletableNodeIsNotMovable() throws Exception
        {
            // Configure an explicit pipeline root so the @pipeline webdav node resolves to a PipelineFolderResource.
            File fileRoot = ensureFilesDir(_folder).getParentFile();
            File pipelineDir = FileUtil.appendName(fileRoot, "pipelineOverrideRoot");
            if (!pipelineDir.exists())
                assertTrue("Test requires a writable pipeline root directory", pipelineDir.mkdirs());
            PipelineService.get().setPipelineRoot(getAdmin(), _folder, PipelineService.PRIMARY_ROOT, false, pipelineDir.toURI());

            WebdavResource pipelineNode = WebdavService.get().lookup(pipelinePath(_folder));
            assertNotNull("Test requires the @pipeline webdav node to resolve to a PipelineFolderResource", pipelineNode);
            assertNotNull("The pipeline node must be backed by a writable file root", pipelineNode.getFile());

            User admin = getAdmin();
            assertFalse("The pipeline node must never be deletable", pipelineNode.canDelete(admin, true, null));
            assertFalse("A node that is not deletable must also not be movable", pipelineNode.canMove(admin));
        }

        private static Path filesPath(Container c)
        {
            return WebdavService.getPath().append(c.getParsedPath()).append(FileContentService.FILES_LINK);
        }

        private static Path pipelinePath(Container c)
        {
            return WebdavService.getPath().append(c.getParsedPath()).append(FileContentService.PIPELINE_LINK);
        }

        private static File ensureFilesDir(Container c)
        {
            WebdavResource filesNode = WebdavService.get().lookup(filesPath(c));
            assertNotNull("Test requires a @files node for " + c.getName(), filesNode);
            File dir = filesNode.getFile();
            assertNotNull("Test requires a file root for " + c.getName(), dir);
            if (!dir.exists())
                dir.mkdirs();
            return dir;
        }

        private static File writeFile(File dir) throws IOException
        {
            return writeFile(dir, "secret.txt");
        }

        private static File writeFile(File dir, String name) throws IOException
        {
            File f = FileUtil.appendName(dir, name);
            try (FileOutputStream os = new FileOutputStream(f))
            {
                os.write("secret".getBytes(StringUtilsLabKey.DEFAULT_CHARSET));
            }
            return f;
        }

        // Registers the file as experiment data used by a run, so the resolver's WebdavResource reports a
        // non-empty action list - the same state that, in production, blocks deletion of an imported file
        // while still permitting a move.
        private void importFileIntoRun(Container c, File file) throws Exception
        {
            ExperimentService expSvc = ExperimentService.get();
            User admin = getAdmin();

            ExpData data = expSvc.createData(c, new DataType("Data"), file.getName());
            data.setDataFileURI(file.toURI());
            data.save(admin);

            ExpRun run = expSvc.createExperimentRun(c, "import of " + file.getName());
            PipeRoot pipeRoot = PipelineService.get().findPipelineRoot(c);
            assertNotNull("Test requires a pipeline root for " + c.getName(), pipeRoot);
            run.setFilePathRoot(pipeRoot.getRootPath());
            ExpProtocol protocol = expSvc.ensureSampleDerivationProtocol(admin);
            run.setProtocol(protocol);

            ViewBackgroundInfo info = new ViewBackgroundInfo(c, admin, null);
            // Wiring the data as a run input is enough for getRunsUsingDatas() to associate the run with the file.
            expSvc.saveSimpleExperimentRun(run, Collections.emptyMap(), Map.of(data, "Data"), Collections.emptyMap(),
                    Collections.emptyMap(), Collections.emptyMap(), info, null, false);
        }

        private static MockHttpServletResponse doDelete(Container sourceContainer, Path srcResource, User user) throws Exception
        {
            return doRequest("DELETE", sourceContainer, srcResource, user, Map.of(), null);
        }

        private static MockHttpServletResponse doMove(Container sourceContainer, Path srcResource, Path destResource, User user) throws Exception
        {
            return doRequest("MOVE", sourceContainer, srcResource, user, Map.of("Destination", destResource.toString()), null);
        }

        private static MockHttpServletResponse doRequest(String method, Container c, Path resource, User user, Map<String, Object> headers, @Nullable String body) throws Exception
        {
            return doRequest(method, c, resource, user, headers, body, Map.of());
        }

        private static MockHttpServletResponse doRequest(String method, Container c, Path resource, User user, Map<String, Object> headers, @Nullable String body, Map<String, String> parameters) throws Exception
        {
            return send(davRequest(method, c, resource, user, headers, body, parameters));
        }

        private static MockHttpServletResponse send(MockHttpServletRequest req) throws Exception
        {
            MockHttpServletResponse resp = new MockHttpServletResponse();
            new WebdavServlet(false).service(req, resp);
            return resp;
        }

        private static MockHttpServletRequest davRequest(String method, Container c, Path resource, User user, Map<String, Object> headers, @Nullable String body, Map<String, String> parameters)
        {
            String servletPath = "/" + WebdavService.getServletPath();

            // The mock request's query string comes from this URL
            ActionURL url = new ActionURL(name, method.toLowerCase(), c);
            parameters.forEach(url::addParameter);
            HttpServletRequest base = ViewServlet.mockRequest(method, url, user, headers, body);
            MockHttpServletRequest req = (MockHttpServletRequest) base;
            req.setServletPath(servletPath);
            req.setPathInfo(resource.toString().substring(servletPath.length()));
            req.setRequestURI(resource.encode(null, null, DavController::encodePathSegment));
            // mockRequest() attaches a body only to POST
            if (null != body)
                req.setContent(body.getBytes(StringUtilsLabKey.DEFAULT_CHARSET));
            return req;
        }
    }
}
