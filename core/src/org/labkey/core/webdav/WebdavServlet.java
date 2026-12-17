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

package org.labkey.core.webdav;

/**
 * User: matthewb
 * Date: Apr 17, 2008
 */

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.hc.core5.http.HttpStatus;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.labkey.api.miniprofiler.RequestInfo;
import org.labkey.api.settings.AppProps;
import org.labkey.api.util.CSRFException;
import org.labkey.api.util.CSRFUtil;
import org.labkey.api.util.MemTracker;
import org.labkey.api.util.Path;
import org.labkey.api.util.ResponseHelper;
import org.labkey.api.util.URLHelper;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.HttpView;
import org.labkey.api.view.ViewContext;
import org.labkey.api.view.ViewServlet;
import org.labkey.api.webdav.WebdavResolver;
import org.labkey.api.webdav.WebdavResolverImpl;

import java.io.IOException;
import java.net.URISyntaxException;
import java.util.Set;


public class WebdavServlet extends HttpServlet
{
    Logger _log = LogManager.getLogger(WebdavServlet.class);

    final WebdavResolver _resolver;
    String _serverHeader;

    public WebdavServlet()
    {
        this(false);
    }
    
    public WebdavServlet(boolean asStatic)
    {
        _resolver = asStatic ? ModuleStaticResolverImpl.get() : WebdavResolverImpl.get();
    }

    @Override
    protected void service(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException
    {
        if (null != _serverHeader)
            response.setHeader("Server", _serverHeader);
        response.setBufferSize(32768);

        String fullPath = (null==request.getServletPath()?"":request.getServletPath()) + (null==request.getPathInfo()?"":request.getPathInfo());

        _log.debug("{}: {}; {}", request.getMethod(), request.getRequestURL(), request.getPathInfo());
        URLHelper helper;
        try
        {
            helper = new URLHelper(request);
        }
        catch (IllegalArgumentException x)
        {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, x.getMessage());
            return;
        }

        // Store the original URL in case we need to redirect for authentication
        if (null == request.getAttribute(ViewServlet.ORIGINAL_URL_STRING))
        {
            request.setAttribute(ViewServlet.ORIGINAL_URL_URLHELPER, helper);
            request.setAttribute(ViewServlet.ORIGINAL_URL_STRING, helper.getURIString());
        }

        String method = request.getMethod();
        if ("GET".equals(method) || "POST".equals(method))
        {
            String m = request.getHeader("Method");
            if (m == null)
                m = helper.getParameter("method");
            if (!StringUtils.isEmpty(m) && !Strings.CS.equals(method,m))
            {
                // POST can map to mutating methods, but GET can not
                m = m.toUpperCase();
                boolean readOnly = Set.of("PROPFIND", "OPTIONS", "JSON", "LASTERROR", "ZIP", "GET", "MD5SUM").contains(m);
                if (!readOnly && !"POST".equals(method))
                {
                    response.sendError(HttpServletResponse.SC_BAD_REQUEST);
                    return;
                }
                // A cross-site form can POST, so a POST that becomes a method changing state needs the CSRF token
                if (!readOnly && !"POST".equals(m))
                {
                    try
                    {
                        CSRFUtil.validate(request, response);
                    }
                    catch (CSRFException x)
                    {
                        response.sendError(HttpServletResponse.SC_FORBIDDEN, x.getMessage());
                        return;
                    }
                }
                method = m;
            }
        }

        if ("GET".equals(method) && "/".equals(fullPath) && AppProps.getInstance().getSiteWelcomePageUrlString() != null)
        {
            try
            {
                URLHelper url = new URLHelper(AppProps.getInstance().getSiteWelcomePageUrlString());
                Path path = url.getParsedPath();
                if (!AppProps.getInstance().getContextPath().isEmpty() && path.startsWith(AppProps.getInstance().getParsedContextPath()))
                    path = path.subpath(1, path.size());
                String queryString = StringUtils.trimToEmpty(url.getQueryString());
                RequestDispatcher r = request.getRequestDispatcher(path.toString("/", null) + queryString);
                r.forward(request, response);
                if (response.getStatus() != HttpStatus.SC_NOT_FOUND)
                    return;
            }
            catch (URISyntaxException e)
            {
            }
            LogManager.getRootLogger().error("Improper welcome URL: {}", AppProps.getInstance().getSiteWelcomePageUrlString());
            try {ResponseHelper.resetContent(response);}catch(IllegalStateException x){/*pass*/}
        }

        ActionURL dispatchUrl = new ActionURL(DavController.name, method.toLowerCase(), null);
        dispatchUrl.addParameters(helper.getParameters());
        dispatchUrl.replaceParameter("path",fullPath);
        dispatchUrl.setScheme(request.getScheme());
        dispatchUrl.setHost(request.getServerName());
        dispatchUrl.setPort(request.getServerPort());

        ViewContext context = new ViewContext();
        context.setRequest(request);
        context.setResponse(response);
        context.setActionURL(dispatchUrl);
        DavController dav = new DavController();
        dav.setResolver(_resolver);
        dav.setViewContext(context);
        dav.setUrlResourcePath(fullPath);
        int stackSize = HttpView.getStackSize();
        // Only track non-GET requests
        try (RequestInfo t = "GET".equalsIgnoreCase(method) ? null : MemTracker.get().startProfiler(request, method.toUpperCase() + " " + fullPath);
            var autoClose= HttpView.initForRequest(context, request, response))
        {
            dav.handleRequest(request, response);
        }
    }
}
