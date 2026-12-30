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

package org.labkey.api.action;

import jakarta.servlet.MultipartConfigElement;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.lang3.EnumUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.action.ApiResponseWriter.Format;
import org.labkey.api.admin.AdminUrls;
import org.labkey.api.collections.CaseInsensitiveHashMap;
import org.labkey.api.data.ConnectionUsage;
import org.labkey.api.data.Container;
import org.labkey.api.data.TransactionFilter;
import org.labkey.api.data.dialect.SqlDialect;
import org.labkey.api.module.AllowedBeforeInitialUserIsSet;
import org.labkey.api.module.AllowedDuringUpgrade;
import org.labkey.api.module.Module;
import org.labkey.api.module.ModuleHtmlView;
import org.labkey.api.module.ModuleLoader;
import org.labkey.api.module.SimpleAction;
import org.labkey.api.premium.AntiVirusProviderRegistry;
import org.labkey.api.query.QueryService;
import org.labkey.api.security.ActionNames;
import org.labkey.api.security.LoginUrls;
import org.labkey.api.security.User;
import org.labkey.api.security.UserManager;
import org.labkey.api.settings.AppProps;
import org.labkey.api.util.ConfigurationException;
import org.labkey.api.util.ExceptionUtil;
import org.labkey.api.util.FileUtil;
import org.labkey.api.util.HttpUtil;
import org.labkey.api.util.MemTracker;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.Path;
import org.labkey.api.util.URLHelper;
import org.labkey.api.util.logging.LogHelper;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.BadRequestException;
import org.labkey.api.view.HttpView;
import org.labkey.api.view.NavTree;
import org.labkey.api.view.NotFoundException;
import org.labkey.api.view.RedirectException;
import org.labkey.api.view.UnauthorizedException;
import org.labkey.api.view.ViewBackgroundInfo;
import org.labkey.api.view.ViewContext;
import org.labkey.api.view.ViewServlet;
import org.labkey.api.view.template.PageConfig;
import org.labkey.vfs.FileLike;
import org.labkey.vfs.FileSystemLike;
import org.springframework.beans.BeansException;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.StandardServletMultipartResolver;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.View;
import org.springframework.web.servlet.ViewResolver;
import org.springframework.web.servlet.mvc.Controller;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.Writer;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static java.lang.Boolean.FALSE;
import static java.lang.Boolean.TRUE;
import static org.labkey.api.view.template.PageConfig.Template.Dialog;

/**
 * CONSIDER using DispatchServlet instead of Controller here, or perhaps make the Module expose a DispatchServlet
 * This class acts pretty much as DispatchServlet. However, it does not follow all the rules/conventions of DispatchServlet.
 * Whenever a discrepancy is found that someone cares about, please go ahead and make a change in the direction of better
 * compatibility.
 */
public abstract class SpringActionController implements Controller, HasViewContext, ViewResolver, ApplicationContextAware
{
    // This is a prefix to indicate that a field is present on a form
    // For instance for checkboxes (with checkbox name = 'myField' use hidden name="@myField"
    // if you change this, change labkey.js (LABKEY.fieldMarker) as well
    public static final String FIELD_MARKER = "@";

    // common error codes
    public static final String ERROR_MSG = null;
    /** Use this error code only when no further error message is available. */
    public static final String ERROR_GENERIC = "GenericError";
    public static final String ERROR_CONVERSION = "typeMismatch";
    public static final String ERROR_REQUIRED = "requiredError";
    public static final String ERROR_UNIQUE = "uniqueConstraint";

    /** HTTP parameter name for clients to specify a preferred response format. See supported values in ApiResponseWriter.Format */
    public static final String RESPONSE_FORMAT_PARAMETER_NAME = "respFormat";

    private static final Map<Class<? extends Controller>, ActionDescriptor> _classToDescriptor = new HashMap<>();

    private static final Logger _log = LogHelper.getLogger(SpringActionController.class, "Problems with actions and template");

    public void setActionResolver(ActionResolver actionResolver)
    {
        _actionResolver = actionResolver;
    }

    public ActionResolver getActionResolver()
    {
        return _actionResolver;
    }

    /** Parses a client-supplied enum name, responding with a 400 if it's missing or unrecognized. Issue 45567: the message omits the bogus value. */
    public static @NotNull <E extends Enum<E>> E parseEnumParameter(@NotNull Class<E> enumClass, @Nullable String value, @NotNull String parameterName)
    {
        E result = EnumUtils.getEnum(enumClass, value);
        if (result == null)
            throw new BadRequestException("Invalid " + parameterName + " parameter");
        return result;
    }

    /** Parses an optional client-supplied enum name, returning defaultValue if it's blank and responding with a 400 if it's unrecognized. */
    @Contract("_, _, _, !null -> !null")
    public static <E extends Enum<E>> @Nullable E parseEnumParameter(@NotNull Class<E> enumClass, @Nullable String value, @NotNull String parameterName, @Nullable E defaultValue)
    {
        return StringUtils.isBlank(value) ? defaultValue : parseEnumParameter(enumClass, value, parameterName);
    }

    protected static void registerAction(ActionDescriptor ad)
    {
        ActionDescriptor prev = _classToDescriptor.put(ad.getActionClass(), ad);
        if (null != prev)
            throw new IllegalStateException("Action class '" + prev.getActionClass() + "' has already registered with a controller");
    }

    @Nullable
    static ActionDescriptor getActionDescriptor(Class<? extends Controller> actionClass)
    {
        return _classToDescriptor.get(actionClass);
    }

    public static String getControllerName(Class<? extends Controller> actionClass)
    {
        var ad = getActionDescriptor(actionClass);
        if (null == ad)
            throw new IllegalStateException("Action class '" + actionClass + "' has not been registered with a controller");
        return ad.getControllerName();
    }

    public static String getActionName(Class<? extends Controller> actionClass)
    {
        var ad = getActionDescriptor(actionClass);
        if (null == ad)
            throw new IllegalStateException("Action class '" + actionClass + "' has not been registered with a controller");
        return ad.getPrimaryName();
    }

    public static Collection<ActionDescriptor> getRegisteredActionDescriptors()
    {
        return new ArrayList<>(_classToDescriptor.values());
    }

    protected static String h(@Nullable CharSequence s)
    {
        return PageFlowUtil.filter(s);
    }

    protected static String h(@Nullable Object o)
    {
        return PageFlowUtil.filter(o);
    }

    // I don't think there is an interface for this
    public interface ActionResolver
    {
        Controller resolveActionName(Controller actionController, String actionName);
        void addTime(Controller action, long elapsedTime, @Nullable ConnectionUsage.Snapshot connectionUsage);
        Collection<ActionDescriptor> getActionDescriptors();
    }

    public interface ActionDescriptor
    {
        String getControllerName();
        String getPrimaryName();
        List<String> getAllNames();
        Class<? extends Controller> getActionClass();
        Controller createController(Controller actionController);

        void addTime(long time, @Nullable ConnectionUsage.Snapshot connectionUsage);
        void addException(Exception x);
        ActionStats getStats();
    }

    public interface ActionStats
    {
        Class<? extends ActionType> getActionType();
        long getCount();
        long getElapsedTime();
        long getMaxTime();
        /** Invocations measured since connection tracking was last turned on; the connection stats cover only these */
        long getTrackedCount();
        long getTrackedElapsedTime();
        long getBorrows();
        /** Summed over connections, so exceeds wall time when a request holds several at once */
        long getConnectionHeldTime();
        /** Time holding at least one connection */
        long getConnectionWallTime();
        int getMaxConcurrent();
        long getAcquireTime();
        /** Portion of acquire time inside the pool's getConnection() */
        long getAcquirePoolTime();
        /** Portion of acquire time in per-connection setup */
        long getAcquireSetupTime();
        long getUnreturned();
        boolean hasExceptions();
        List<Exception> getExceptions();

        default double getBorrowsPerInvocation()
        {
            return 0 == getTrackedCount() ? 0 : getBorrows() / (double) getTrackedCount();
        }

        /** Clamped because elapsed time has millisecond resolution and connection time has nanosecond resolution */
        default double getConnectionWallFraction()
        {
            return 0 == getTrackedElapsedTime() ? 0 : Math.min(1.0, getConnectionWallTime() / (double) getTrackedElapsedTime());
        }
    }

    ApplicationContext _applicationContext = null;
    ActionResolver _actionResolver;
    ViewContext _viewContext;


    public SpringActionController()
    {
    }

    @Override
    public void setApplicationContext(@NotNull ApplicationContext applicationContext) throws BeansException
    {
        _applicationContext = applicationContext;
    }

    public ApplicationContext getApplicationContext()
    {
        return _applicationContext;
    }

    @Override
    public void setViewContext(ViewContext context)
    {
        _viewContext = context;
    }

    @Override
    public ViewContext getViewContext()
    {
        return _viewContext;
    }

    public boolean isPost()
    {
        return getViewContext().getMethod() == HttpUtil.Method.POST;
    }

    protected Container getContainer()
    {
        return getViewContext().getContainer();
    }

    protected User getUser()
    {
        return getViewContext().getUser();
    }

    // Convenience method
    protected static <P extends UrlProvider> P urlProvider(Class<P> inter)
    {
        return PageFlowUtil.urlProvider(inter);
    }

    protected ViewBackgroundInfo getViewBackgroundInfo()
    {
        ViewContext vc = getViewContext();
        return new ViewBackgroundInfo(vc.getContainer(), vc.getUser(), vc.getActionURL());
    }

    public PageConfig defaultPageConfig()
    {
        PageConfig page = HttpView.currentPageConfig();

        HttpServletRequest request = getViewContext().getRequest();
        if (null != StringUtils.trimToNull(request.getParameter(ActionURL.Param._print.name())))
            page.setTemplate(PageConfig.Template.Print);
        String templateName = StringUtils.trimToNull(request.getParameter(ActionURL.Param._template.name()));
        if (null != templateName)
        {
            try
            {
                PageConfig.Template template = PageConfig.Template.valueOf(templateName);
                page.setTemplate(template);
            }
            catch (IllegalArgumentException ex)
            {
                _log.debug("Illegal page template type", ex);
            }
        }

        // If admin has turned off LabKey searching of this folder then turn off external search bot indexing as well.
        // This should improve search results (e.g., Google will tend to point to latest version of labkey.org docs pages, instead of archived versions).
        if (!getViewContext().getContainer().isSearchable())
            page.setNoIndex();

        return page;
    }

    @Override
    public View resolveViewName(@NotNull String viewName, @NotNull Locale locale)
    {
        if (null != _applicationContext)
        {
            // WWSD (what would spring do)
        }

        return HttpView.viewFromString(viewName);
    }

    /** returns an uninitialized instance of the named action */
    public Controller resolveAction(String name)
    {
        name = StringUtils.trimToNull(name);
        if (null == name)
            return null;

        Controller c = null;
        if (null != _actionResolver)
            c = _actionResolver.resolveActionName(this, name);

        if (null != _applicationContext)
        {
            // WWSD (what would spring do)
        }
        return c;
    }

    private ModelAndView handleBadRequestException(HttpServletRequest request, HttpServletResponse response, Controller controller, String message) throws Exception
    {
        return handleBadRequestException(request, response, controller, new BadRequestException(message));
    }

    private ModelAndView handleBadRequestException(HttpServletRequest request, HttpServletResponse response, Controller controller, BadRequestException x) throws Exception
    {
        return handleBadRequestException(request, response, controller, x, HttpServletResponse.SC_BAD_REQUEST);
    }

    private ModelAndView handleBadRequestException(HttpServletRequest request, HttpServletResponse response, Controller controller, BadRequestException x, int status) throws Exception
   {
       // TODO: we are assuming that all ApiActions respond with JSON and all !ApiAction respond HTML. Would be better to be explicit.
       boolean jsonResponse = controller instanceof BaseApiAction;
       boolean textResponse = controller instanceof ExportAction;
       boolean htmlWrappedJson = !"XMLHttpRequest".equals(request.getHeader("X-Requested-With" )); // might be hidden form post (e.g. Ext)

       if (jsonResponse)
       {
           if (!htmlWrappedJson)
           {
               // Issue 53120: Set content-type, status when responding with JSON content
               response.setContentType(ApiJsonWriter.CONTENT_TYPE_JSON);
               response.setStatus(status);
           }

           Writer w = response.getWriter();
           JSONObject json = new JSONObject();
           json.put("success", false);
           json.put("status", status);
           json.put("exception", x.getMessage());
           if (htmlWrappedJson)
               w.write("<html><body><textarea>");
           json.write(w);
           if (htmlWrappedJson)
               w.write("</textarea></body></html>");
           return null;
       }

       if (textResponse)
       {
           response.setStatus(status);
           response.setContentType("text/plain");
           Writer w = response.getWriter();
           w.write(x.getMessage());
           return null;
       }

       // TODO design/text for custom view
       if (x instanceof AntiVirusException)
       {
           response.setStatus(status);
           HttpView<?> view = SimpleErrorView.fromMessage(x.getMessage());

           PageConfig page = new PageConfig(request);
           page.setTemplate(Dialog);
           renderInTemplate(getViewContext(), null, page, view);
           return null;
       }

       response.sendError(status, x.getMessage());
       return null;
   }

    public static void setResponseFormat(@NotNull HttpServletRequest request, @Nullable Format defaultFormat)
    {
        Format responseFormat = Format.getFormatByName(request.getParameter(RESPONSE_FORMAT_PARAMETER_NAME), null);
        if (responseFormat == null)
        {
            responseFormat = defaultFormat;
        }
        if (responseFormat != null)
        {
            ApiResponseWriter.setResponseFormat(request, responseFormat);
        }
    }

    @Override
    public ModelAndView handleRequest(HttpServletRequest request, @NotNull HttpServletResponse response)
    {
        request.setAttribute(DispatcherServlet.WEB_APPLICATION_CONTEXT_ATTRIBUTE, getApplicationContext());
        _viewContext.setApplicationContext(_applicationContext);

        Throwable throwable = null;

        ViewContext context = getViewContext();
        context.setRequest(request);
        context.setResponse(response);

        ActionURL url = context.getActionURL();
        long startTime = System.currentTimeMillis();
        ConnectionUsage.Mark connectionMark = ConnectionUsage.mark();
        Controller controller = null;
        PageConfig pageConfig = null;

        try
        {
            controller = resolveAction(url.getAction());
            if (null == controller)
            {
                throw new NotFoundException("Unable to find action '" + url.getAction() + "' to handle request in controller '" + url.getController() + "'");
            }
            setActionForThread(controller);

            if (!(controller instanceof PermissionCheckable checkable))
                throw new IllegalStateException("All actions must implement PermissionCheckable. " + controller.getClass().getName() + " should extend PermissionCheckableAction or one of its subclasses.");

            setResponseFormat(request, checkable.getDefaultResponseFormat());

            ActionURL redirectURL = getUpgradeMaintenanceRedirect(request, controller);

            if (null != redirectURL)
            {
                _log.debug("URL {} was redirected to {} instead", url, redirectURL);
                throw new RedirectException(redirectURL);
            }

            // This container check used to be in checkPermissions(), but that meant actions with lenient permissions checking
            // (e.g., CustomStylesheetAction) failed to validate the container. We now proactively validate the container on
            // all view-based URLs. #21950
            Container c = context.getContainer();
            if (null == c)
            {
                if (!url.isProject())
                {
                    throw new NotFoundException("No such folder or workbook: " +  url.getExtraPath());
                }
                else
                {
                    throw new NotFoundException("No such project: " +  url.getExtraPath());
                }
            }

            pageConfig = defaultPageConfig();

            if (controller instanceof HasViewContext)
                ((HasViewContext)controller).setViewContext(context);
            if (controller instanceof HasPageConfig)
                ((HasPageConfig)controller).setPageConfig(pageConfig);

            Class<? extends Controller> actionClass = controller.getClass();
            if (actionClass.isAnnotationPresent(IgnoresAllocationTracking.class) || "true".equals(request.getParameter("skip-profiling")))
            {
                MemTracker.get().ignore();
            }

            // MULTIPART-FORMDATA handling (before permission check because permissionCheck needs CSRF parameter)
            String contentType = request.getContentType();
            if (null != contentType && contentType.startsWith("multipart"))
            {
                try
                {
                    ViewBackgroundInfo info = new ViewBackgroundInfo(context.getContainer(), context.getUser(), context.getActionURL().clone());
                    StandardServletMultipartResolver resolver = AntiVirusProviderRegistry.get().getMultipartResolver(info);
                    request = resolver.resolveMultipart(request);
                    context.setRequest(request);
                    // ViewServlet doesn't check validChars for parameters in a multipart request, so check again
                    if (!ViewServlet.validChars(request))
                        return handleBadRequestException(request, response, controller, "Illegal characters in request body");
                }
                catch (RuntimeException x)
                {
                    // TODO class AntiVirusException extends BadRequestException
                    // TODO Better/custom error report page/response
                    if (x.getCause() instanceof BadRequestException)
                        return handleBadRequestException(request, response, controller, (BadRequestException)x.getCause());
                    if (x instanceof MultipartException && ExceptionUtil.isClientRequestFailure(x))
                    {
                        _log.debug("Unable to parse multipart request", x);
                        int status;
                        String message;
                        if (x instanceof MaxUploadSizeExceededException)
                        {
                            status = HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE;
                            message = StringUtils.defaultIfBlank(ExceptionUtils.getRootCause(x).getMessage(), x.getMessage());
                        }
                        else
                        {
                            status = HttpServletResponse.SC_BAD_REQUEST;
                            message = "Unable to parse multipart request";
                        }
                        return handleBadRequestException(request, response, controller, new BadRequestException(message, x), status);
                    }
                    throw x;
                }
            }

            checkable.checkPermissions();

            boolean export = ExportAction.class.isAssignableFrom(actionClass);
            // Actions can annotate themselves with an ActionType, which helps custom schemas that want to limit access from generic actions
            if (actionClass.isAnnotationPresent(Action.class))
            {
                Action actionAnnotation = actionClass.getAnnotation(Action.class);
                if (actionAnnotation.value().equals(ActionType.Export.class) ||
                    actionAnnotation.value().equals(ActionType.PhiReport.class) ||
                    actionAnnotation.value().equals(ActionType.SelectData.class) ||
                    actionAnnotation.value().equals(ActionType.SelectMetaData.class))
                {
                    // Consider these action types read-only and, except for exports, eligible for killing after a timeout
                    request.setAttribute(TransactionFilter.READ_ONLY_ATTRIBUTE_NAME, true);
                }
                export |= actionAnnotation.value().equals(ActionType.Export.class);
                QueryService.get().setEnvironment(QueryService.Environment.ACTION, actionAnnotation.value());
            }

            if (export)
                request.setAttribute(TransactionFilter.EXPORT_ATTRIBUTE_NAME, true);

            // After the permission check so unauthorized requests can't consume @ConcurrencyLimit permits, and held
            // through rendering because the action's memory is live for that whole time.
            try (ConcurrencyLimiter.Permit ignored = ConcurrencyLimiter.acquire(actionClass, context))
            {
                beforeAction(controller);
                ModelAndView mv = controller.handleRequest(request, response);
                if (mv != null)
                {
                    renderInTemplate(context, controller, pageConfig, mv);
                }
            }
        }
        catch (HttpRequestMethodNotSupportedException x)
        {
            response.setStatus(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            throwable = x;
        }
        catch (Throwable x)
        {
            handleException(x, context, pageConfig);
            throwable = x;
        }
        finally
        {
            try
            {
                afterAction(throwable);
                clearActionForThread(controller);
            }
            finally
            {
                // Measure even when no action resolved, else the unclosed mark stays on this pooled thread forever
                ConnectionUsage.Snapshot connectionUsage = ConnectionUsage.measure(connectionMark);

                if (null != controller)
                    _actionResolver.addTime(controller, System.currentTimeMillis() - startTime, connectionUsage);
            }
        }

        return null;
    }

    private static FileLike TEMP_UPLOAD_DIR;
    /** Issue 46598 - use a directory of the primary temp dir for file uploads */
    public static FileLike getTempUploadDir()
    {
        if (TEMP_UPLOAD_DIR == null)
        {
            var httpUploads = FileUtil.appendName(new File(System.getProperty("java.io.tmpdir")), "httpUploads").getAbsoluteFile();
            httpUploads.mkdirs();
            if (!httpUploads.isDirectory())
                throw new ConfigurationException("Can't create temp upload directory: " + httpUploads);
            TEMP_UPLOAD_DIR = new FileSystemLike.Builder(httpUploads).readwrite().noMemCheck().root();
        }
        return TEMP_UPLOAD_DIR;
    }

    public static MultipartConfigElement getMultiPartConfigElement()
    {
        return new MultipartConfigElement(SpringActionController.getTempUploadDir().toNioPathForWrite().toString());
    }

    protected void handleException(Throwable x, ViewContext context, PageConfig pageConfig)
    {
        HttpServletRequest request = getViewContext().getRequest();
        HttpServletResponse response = getViewContext().getResponse();

        // IF we get here with a deadlock exception AND this is a get AND we haven't committed the response yet,
        // THEN ask the caller to retry.
        if (x instanceof Exception && SqlDialect.isTransactionException((Exception)x) && "GET".equals(request.getMethod()) && !response.isCommitted())
        {
            if (!"1".equals(getViewContext().getActionURL().getParameter("_retry_")))
            {
                ActionURL url = getViewContext().cloneActionURL().addParameter("_retry_", "1");
                ExceptionUtil.unsafeRedirect(response, url.getLocalURIString());
                return;
            }
        }
            
        ActionURL errorURL = ExceptionUtil.handleException(request, response, x, null, false, context, pageConfig);
        if (null != errorURL)
            ExceptionUtil.unsafeRedirect(response, errorURL.toString());
    }


    public static ActionURL getUpgradeMaintenanceRedirect(HttpServletRequest request, Controller action)
    {
        if (UserManager.hasNoRealUsers())
        {
            // Let the "initial user" view & post, stylesheet & javascript actions, etc. through... otherwise redirect to initial user action
            if (null != action && action.getClass().isAnnotationPresent(AllowedBeforeInitialUserIsSet.class))
                return null;
            else
                return urlProvider(LoginUrls.class).getInitialUserURL();
        }

        boolean upgradeRequired = ModuleLoader.getInstance().isUpgradeRequired();
        boolean startupComplete = ModuleLoader.getInstance().isStartupComplete();
        boolean maintenanceMode = AppProps.getInstance().isUserRequestedAdminOnlyMode();

        if (upgradeRequired || !startupComplete || maintenanceMode)
        {
            boolean actionIsAllowed = (null != action && action.getClass().isAnnotationPresent(AllowedDuringUpgrade.class));

            if (null != action)
                _log.debug("Action {} allowed: {}", action.getClass(), actionIsAllowed);

            if (!actionIsAllowed)
            {
                User user = (User)request.getUserPrincipal();

                // Don't redirect the indexer... let it get the page content, #12042 and #11345
                if (user.isSearchUser())
                    return null;

                URLHelper returnUrl = null;
                try
                {
                    StringBuilder url = new StringBuilder(request.getRequestURL().toString());
                    if (!StringUtils.isBlank(request.getQueryString()))
                    {
                        url.append("?");
                        url.append(request.getQueryString());
                    }
                    returnUrl = new URLHelper(url.toString());
                }
                catch (URISyntaxException e)
                {
                    // ignore
                }

                if (!user.isTroubleshooter())
                {
                    if (HttpUtil.isApiLike(request, action))
                    {
                        UnauthorizedException uae = new UnauthorizedException(upgradeRequired || !startupComplete ?
                                "server is not ready" :
                                "server is in admin-only mode");
                        uae.setType(UnauthorizedException.Type.sendBasicAuth);
                        throw uae;
                    }
                    return urlProvider(AdminUrls.class).getMaintenanceURL(returnUrl);
                }
                else if (upgradeRequired || !startupComplete)
                {
                    return urlProvider(AdminUrls.class).getModuleStatusURL(returnUrl);
                }
            }
        }

        return null;
    }

    protected void renderInTemplate(ViewContext context, Controller action, PageConfig page, ModelAndView mv) throws Exception
    {
        View view = resolveView(mv);
        mv.setView(view);

        if (mv instanceof HttpView<?> httpView)
            page.addClientDependencies(httpView.getClientDependencies());

        HttpView<PageConfig> template = getTemplate(context, mv, action, page);

        if (null != template)
            page.addClientDependencies(template.getClientDependencies());

        ModelAndView render = template == null ? mv : template;
        render.getView().render(render.getModel(), context.getRequest(), context.getResponse());
    }


    // Send plain text back to browser; useful for script responses, e.g.
    protected void sendPlainText(String message) throws IOException
    {
        HttpServletResponse response = getViewContext().getResponse();
        response.setContentType("text/plain");

        try (PrintWriter out = response.getWriter())
        {
            out.print(message);
        }

        response.flushBuffer();
    }


    protected @Nullable HttpView<PageConfig> getTemplate(ViewContext context, ModelAndView mv, Controller action, PageConfig page)
    {
        NavTree root = new NavTree();
        addNavTrail(action, root);

        if (root.hasChildren())
        {
            List<NavTree> children = root.getChildren();
            page.setNavTrail(children);
            if (null == page.getTitle())
                page.setTitle(children.getLast().getText());
        }

        return page.getTemplate().getTemplate(context, mv, page);
    }


    View resolveView(ModelAndView mv) throws Exception
    {
        View view;
        if (mv.isReference())
        {
            // We need to resolve the view name.
            view = resolveViewName(mv.getViewName(), Locale.getDefault());

            if (view == null)
            {
                throw new ServletException("Could not resolve view with name '" + mv.getViewName() + "' in controller " + this.getClass().getName());
            }
        }
        else
        {
            // No need to lookup: the ModelAndView object contains the actual View object.
            view = mv.getView();
            if (view == null)
            {
                throw new ServletException("ModelAndView [" + mv + "] neither contains a view name nor a View object");
            }
        }
        return view;
    }

    protected void addNavTrail(Controller action, NavTree root)
    {
        if (action instanceof NavTrailAction)
        {
            ((NavTrailAction)action).addNavTrail(root);
            if (!isValidNavTree(root))
                throw new IllegalStateException(action.getClass().getName() + " is generating a malformed NavTree");
        }
    }

    // NavTrail renders only the first level children, so flag the NavTree as invalid if any child has children. This
    // most likely means that addNavTrail() chained calls to addChild(), which adds nodes that will never render.
    private boolean isValidNavTree(NavTree tree)
    {
        return tree.getChildren().stream()
            .noneMatch(NavTree::hasChildren);
    }

    protected void beforeAction(Controller action) throws ServletException
    {
    }

    protected void afterAction(Throwable t)
    {
    }

    public static abstract class BaseActionDescriptor implements ActionDescriptor
    {
        private long _count = 0;
        private long _elapsedTime = 0;
        private long _maxTime = 0;
        private long _borrows = 0;
        private long _heldNanos = 0;
        private long _wallNanos = 0;
        private int _maxConcurrent = 0;
        private long _acquireNanos = 0;
        private long _acquirePoolNanos = 0;
        private long _acquireSetupNanos = 0;
        private long _unreturned = 0;
        private long _trackedCount = 0;
        private long _trackedElapsedTime = 0;
        private int _connectionGeneration = 0;
        private List<Exception> _exceptions = null;

        @Override
        synchronized public void addTime(long time, @Nullable ConnectionUsage.Snapshot connectionUsage)
        {
            _count++;
            _elapsedTime += time;

            if (time > _maxTime)
                _maxTime = time;

            if (null == connectionUsage || !connectionUsage.isCurrent())
                return;

            syncConnectionGeneration(connectionUsage.generation());
            _trackedCount++;
            _trackedElapsedTime += time;
            _borrows += connectionUsage.borrows();
            _heldNanos += connectionUsage.heldNanos();
            _wallNanos += connectionUsage.wallNanos();
            _maxConcurrent = Math.max(_maxConcurrent, connectionUsage.maxConcurrent());
            _acquireNanos += connectionUsage.acquireNanos();
            _acquirePoolNanos += connectionUsage.poolNanos();
            _acquireSetupNanos += connectionUsage.setupNanos();
            _unreturned += connectionUsage.unreturned();
        }

        private void syncConnectionGeneration(int generation)
        {
            if (generation == _connectionGeneration)
                return;

            _connectionGeneration = generation;
            _trackedCount = 0;
            _trackedElapsedTime = 0;
            _borrows = 0;
            _heldNanos = 0;
            _wallNanos = 0;
            _maxConcurrent = 0;
            _acquireNanos = 0;
            _acquirePoolNanos = 0;
            _acquireSetupNanos = 0;
            _unreturned = 0;
        }

        @Override
        public void addException(Exception ex)
        {
            if (null == _exceptions)
                _exceptions = new ArrayList<>();
            if (_exceptions.size() < 20)
                _exceptions.add(ex);
        }

        @Override
        synchronized public ActionStats getStats()
        {
            syncConnectionGeneration(ConnectionUsage.getGeneration());
            return new BaseActionStats(_count, _elapsedTime, _maxTime, _trackedCount, _trackedElapsedTime, _borrows, _heldNanos, _wallNanos, _maxConcurrent, _acquireNanos, _acquirePoolNanos, _acquireSetupNanos, _unreturned, _exceptions);
        }

        // Immutable stats holder to eliminate external synchronization needs
        private class BaseActionStats implements ActionStats
        {
            private final long _count;
            private final long _elapsedTime;
            private final long _maxTime;
            private final long _trackedCount;
            private final long _trackedElapsedTime;
            private final long _borrows;
            private final long _heldNanos;
            private final long _wallNanos;
            private final int _maxConcurrent;
            private final long _acquireNanos;
            private final long _acquirePoolNanos;
            private final long _acquireSetupNanos;
            private final long _unreturned;
            private final List<Exception> _exceptions;

            private BaseActionStats(long count, long elapsedTime, long maxTime, long trackedCount, long trackedElapsedTime, long borrows, long heldNanos, long wallNanos, int maxConcurrent, long acquireNanos, long acquirePoolNanos, long acquireSetupNanos, long unreturned, List<Exception> ex)
            {
                _count = count;
                _elapsedTime = elapsedTime;
                _maxTime = maxTime;
                _trackedCount = trackedCount;
                _trackedElapsedTime = trackedElapsedTime;
                _borrows = borrows;
                _heldNanos = heldNanos;
                _wallNanos = wallNanos;
                _maxConcurrent = maxConcurrent;
                _acquireNanos = acquireNanos;
                _acquirePoolNanos = acquirePoolNanos;
                _acquireSetupNanos = acquireSetupNanos;
                _unreturned = unreturned;
                _exceptions = ex;
            }

            @Override
            public long getCount()
            {
                return _count;
            }

            @Override
            public long getElapsedTime()
            {
                return _elapsedTime;
            }

            @Override
            public long getMaxTime()
            {
                return _maxTime;
            }

            @Override
            public long getTrackedCount()
            {
                return _trackedCount;
            }

            @Override
            public long getTrackedElapsedTime()
            {
                return _trackedElapsedTime;
            }

            @Override
            public long getBorrows()
            {
                return _borrows;
            }

            @Override
            public long getConnectionHeldTime()
            {
                return TimeUnit.NANOSECONDS.toMillis(_heldNanos);
            }

            @Override
            public long getConnectionWallTime()
            {
                return TimeUnit.NANOSECONDS.toMillis(_wallNanos);
            }

            @Override
            public int getMaxConcurrent()
            {
                return _maxConcurrent;
            }

            @Override
            public long getAcquireTime()
            {
                return TimeUnit.NANOSECONDS.toMillis(_acquireNanos);
            }

            @Override
            public long getAcquirePoolTime()
            {
                return TimeUnit.NANOSECONDS.toMillis(_acquirePoolNanos);
            }

            @Override
            public long getAcquireSetupTime()
            {
                return TimeUnit.NANOSECONDS.toMillis(_acquireSetupNanos);
            }

            @Override
            public long getUnreturned()
            {
                return _unreturned;
            }

            @Override
            @Nullable
            public Class<? extends ActionType> getActionType()
            {
                ActionDescriptor desc = BaseActionDescriptor.this;
                Class<? extends Controller> actionClass = desc.getActionClass();
                Action actionAnnotation = actionClass.getAnnotation(Action.class);

                return  null != actionAnnotation ? actionAnnotation.value() : null;
            }

            @Override
            public boolean hasExceptions()
            {
                return null != _exceptions && !_exceptions.isEmpty();
            }

            @Override
            public List<Exception> getExceptions()
            {
                return null == _exceptions ? Collections.emptyList() : _exceptions;
            }
        }
    }

    public static class HTMLFileActionResolver implements ActionResolver
    {
        private final Map<String, ActionDescriptor> _nameToDescriptor;
        private final String _controllerName;

        public HTMLFileActionResolver(String controllerName)
        {
            _nameToDescriptor = new HashMap<>();
            _controllerName = controllerName;
        }

        @Override
        public void addTime(Controller action, long elapsedTime, @Nullable ConnectionUsage.Snapshot connectionUsage)
        {
            /* Never called */
        }        

        @Override
        public Controller resolveActionName(Controller actionController, String actionName)
        {
            if(_nameToDescriptor.get(actionName) != null)
            {
                return _nameToDescriptor.get(actionName).createController(actionController);
            }

            if (null == _controllerName)
                return null;
            Module module = ModuleLoader.getInstance().getModuleForController(_controllerName);
            if (null == module)
                return null;

            Path path = ModuleHtmlView.getViewPath(module, actionName);
            if (!ModuleHtmlView.exists(module, path))
                return null;


            HTMLFileActionDescriptor htmlDescriptor = createFileActionDescriptor(module, actionName);
            _nameToDescriptor.put(actionName, htmlDescriptor);

            return htmlDescriptor.createController(actionController);
        }

        protected HTMLFileActionDescriptor createFileActionDescriptor(Module module, String actionName)
        {
            return new HTMLFileActionDescriptor(module, actionName);
        }

        protected class HTMLFileActionDescriptor extends BaseActionDescriptor
        {
            private final String _moduleName;
            private final String _primaryName;
            private final List<String> _allNames;

            protected HTMLFileActionDescriptor(Module module, String primaryName)
            {
                _moduleName = module.getName();
                _primaryName = primaryName;
                _allNames = Collections.singletonList(_primaryName);
            }

            @Override
            public String getControllerName()
            {
                return _controllerName;
            }

            @Override
            public String getPrimaryName()
            {
                return _primaryName;
            }

            @Override
            public List<String> getAllNames()
            {
                return _allNames;
            }

            @Override
            public Class<? extends Controller> getActionClass()
            {
                return SimpleAction.class;
            }

            @Override
            public Controller createController(Controller actionController)
            {
                Module m = ModuleLoader.getInstance().getModule(_moduleName);
                if (null == m)
                    return null;
                Path path = ModuleHtmlView.getViewPath(m, getPrimaryName());
                return new SimpleAction(m, path);
            }
        }

        // WARNING: This might not be thread safe.
        @Override
        public Collection<ActionDescriptor> getActionDescriptors()
        {
            return _nameToDescriptor.values();
        }
        
        public ActionDescriptor getActionDescriptor(String actionName)
        {
            return _nameToDescriptor.get(actionName);
        }
    }


    public static class DefaultActionResolver implements ActionResolver
    {
        private final Class<? extends Controller> _outerClass;
        private final String _controllerName;
        private final Map<String, ActionDescriptor> _nameToDescriptor;

        private HTMLFileActionResolver _htmlResolver;

        @SafeVarargs
        public DefaultActionResolver(Class<? extends Controller> outerClass, Class<? extends Controller>... otherClasses)
        {
            _outerClass = outerClass;
            _controllerName = ViewServlet.getControllerName(_outerClass);
            _htmlResolver = null; // This gets loaded if file-based actions are used.

            Map<String, ActionDescriptor> nameToDescriptor = new CaseInsensitiveHashMap<>();

            // Add all concrete inner classes of this controller
            addInnerClassActions(nameToDescriptor, _outerClass);

            // Add all actions that were passed in
            for (Class<? extends Controller> actionClass : otherClasses)
                addAction(nameToDescriptor, actionClass);

            _nameToDescriptor = nameToDescriptor;
        }

        private void addInnerClassActions(Map<String, ActionDescriptor> nameToDescriptor, Class<? extends Controller> outerClass)
        {
            Class<?>[] innerClasses = outerClass.getDeclaredClasses();

            for (Class<?> innerClass : innerClasses)
                if (Controller.class.isAssignableFrom(innerClass) && !Modifier.isAbstract(innerClass.getModifiers()))
                    addAction(nameToDescriptor, innerClass.asSubclass(Controller.class));
        }

        private void addAction(Map<String, ActionDescriptor> nameToDescriptor, Class<? extends Controller> actionClass)
        {
            try
            {
                ActionDescriptor ad = new DefaultActionDescriptor(actionClass);

                for (String name : ad.getAllNames())
                {
                    ActionDescriptor existingDescriptor = nameToDescriptor.put(name, ad);
                    if (existingDescriptor != null)
                    {
                        throw new IllegalStateException("Duplicate action name " + name + " registered for " + ad.getActionClass() + " and " + existingDescriptor.getActionClass());
                    }
                }

                registerAction(ad);
            }
            catch (Exception e)
            {
                // Too early to log to mothership
                _log.error("Exception while registering action class", e);
            }
        }


        @Override
        public Controller resolveActionName(Controller actionController, String name)
        {
            ActionDescriptor ad;
            synchronized (_nameToDescriptor)
            {
                ad = _nameToDescriptor.get(name);
            }

            if (ad == null)
            {
                // Check if this action is described in the file-based action directory
                return resolveHTMLActionName(actionController, name);
            }

            return ad.createController(actionController);
        }


        @Override
        public void addTime(Controller action, long elapsedTime, @Nullable ConnectionUsage.Snapshot connectionUsage)
        {
            ActionDescriptor ad = getActionDescriptor(action.getClass());
            if (null != ad)
                ad.addTime(elapsedTime, connectionUsage);
        }


        private class DefaultActionDescriptor extends BaseActionDescriptor
        {
            private final Class<? extends Controller> _actionClass;
            private final Constructor<?> _con;
            private final String _primaryName;
            private final List<String> _allNames;

            private DefaultActionDescriptor(Class<? extends Controller> actionClass) throws ServletException
            {
                if (actionClass.getConstructors().length == 0)
                    throw new ServletException(actionClass.getName() + " has no public constructors");

                _actionClass = actionClass;

                // @ActionNames("name1, name2") annotation overrides default behavior of using class name to generate name
                ActionNames actionNames = actionClass.getAnnotation(ActionNames.class);

                _allNames = (null != actionNames ? initializeNames(actionNames.value().split(",")) : initializeNames(getDefaultActionName()));
                _primaryName = _allNames.getFirst();

                Constructor<?> con = null;

                if (_outerClass != null)
                {
                    try
                    {
                        con = actionClass.getConstructor(_outerClass);
                    }
                    catch (NoSuchMethodException x)
                    {
                        /* */
                    }
                }

                try
                {
                    _con = (null != con ? con : actionClass.getConstructor());
                }
                catch (NoSuchMethodException x)
                {
                    throw new RuntimeException("Zero-argument constructor not found for " + actionClass.getName(), x);
                }
            }

            private List<String> initializeNames(String... names)
            {
                List<String> list = new ArrayList<>(names.length);
                for (String name : names)
                    list.add(name.trim());
                return list;
            }

            @Override
            public Class<? extends Controller> getActionClass()
            {
                return _actionClass;
            }

            @Override
            public Controller createController(Controller actionController)
            {
                try
                {
                    if (_con.getParameterTypes().length == 1)
                        return (Controller)_con.newInstance(actionController);
                    else
                        return (Controller)_con.newInstance();
                }
                catch (IllegalAccessException | InstantiationException | InvocationTargetException e)
                {
                    _log.error("Unexpected error attempting to instantiate {}", getActionClass(), e);
                    throw new RuntimeException(e);
                }
            }

            @Override
            public String getControllerName()
            {
                return _controllerName;
            }

            @Override
            public String getPrimaryName()
            {
                return _primaryName;
            }

            @Override
            public List<String> getAllNames()
            {
                return _allNames;
            }

            private String getDefaultActionName()
            {
                String name = _actionClass.getName();
                name = name.substring(name.lastIndexOf(".")+1);
                name = name.substring(name.lastIndexOf("$")+1);
                if (name.endsWith("Action"))
                    name = name.substring(0,name.length()-"Action".length());
                if (name.endsWith("Controller"))
                    name = name.substring(0,name.length()-"Controller".length());
                name = name.substring(0,1).toLowerCase() + name.substring(1);

                return name;
            }
        }


        protected Controller resolveHTMLActionName(Controller actionController, String actionName)
        {
            if (_htmlResolver == null)
            {
                _htmlResolver = getHTMLFileActionResolver();
            }

            Controller thisActionsController = _htmlResolver.resolveActionName(actionController, actionName);

            if (thisActionsController != null)
            {
                synchronized (_nameToDescriptor)
                {
                    // The HTMLFileResolver registers the action
                    _nameToDescriptor.put(actionName, _htmlResolver.getActionDescriptor(actionName));
                }
            }

            return thisActionsController;
        }

        protected HTMLFileActionResolver getHTMLFileActionResolver()
        {
            return new HTMLFileActionResolver(_controllerName);
        }
        
        @Override
        public Collection<ActionDescriptor> getActionDescriptors()
        {
            synchronized (_nameToDescriptor)
            {
                return new ArrayList<>(_nameToDescriptor.values());
            }
        }
    }

    // helpers for debug checks related to Action
    private static final ThreadLocal<ArrayList<Class<?>>> currentAction = ThreadLocal.withInitial(ArrayList::new);
    private static final ThreadLocal<Boolean> ignoreUpdates = ThreadLocal.withInitial(() -> FALSE);

    public static void setActionForThread(Controller c)
    {
        if (null != c)
            setActionForThread(c.getClass());
    }

    public static void setActionForThread(Class<?> c)
    {
        currentAction.get().add(c);
    }

    public static void clearActionForThread(Controller c)
    {
        if (null != c)
            clearActionForThread(c.getClass());
    }

    public static void clearActionForThread(Class<?> c)
    {
        ArrayList<Class<?>> list = currentAction.get();
        Class<?> last = list.removeLast();
        if (last != c)
            throw new IllegalStateException("Unexpected last action class: " + last.getName() + " vs. " + c.getName());
    }

    @Nullable
    public static Class<?> getActionForThread()
    {
        ArrayList<Class<?>> list = currentAction.get();
        if (!list.isEmpty())
            return list.getLast();
        return null;
    }

    public static void checkForMutatingSql(Supplier<String> mutatingSqlSupplier)
    {
        if (ignoreUpdates.get())
            return;
        Class<?> actionClass = getActionForThread();
        if (null == actionClass)
            return;

        ViewContext vc = HttpView.currentContext();
        boolean readonly = false;

        // Action classes listed below have a single code path that responds to GET and POST, so check for mutating SQL
        // regardless of the current method
        if (
            ReadOnlyApiAction.class.isAssignableFrom(actionClass) ||
            SimpleAction.class.isAssignableFrom(actionClass) ||
            SimpleRedirectAction.class.isAssignableFrom(actionClass) ||
            SimpleViewAction.class.isAssignableFrom(actionClass)
        )
        {
            readonly = true;
        }
        else
        {
            if (null != vc && "GET".equals(vc.getRequest().getMethod()))
            {
                readonly = true;
                // Action classes listed below have different code paths for GET vs. POST. Treat them as read-only when
                // current method is GET.
                if (AppProps.getInstance().isDevMode() && !(
                    ConfirmAction.class.isAssignableFrom(actionClass) ||
                    FormViewAction.class.isAssignableFrom(actionClass)
                ))
                    _log.warn("Action {} accepted GET unexpectedly... might need to update checkForMutatingSql()", actionClass.getName());
            }
        }

        if (readonly)
        {
            // Supplier allows the quick checks above us to short-circuit the mutating SQL parsing & detection work
            String mutatingSql = mutatingSqlSupplier.get();
            if (mutatingSql != null)
            {
                boolean verbose = _log.isDebugEnabled() || mutatingActionsWarned.add(actionClass.getName());
                String message = "MUTATING SQL executed as part of handling action: " +
                        (null == vc ? "" : vc.getRequest().getMethod()) + " " +
                        actionClass.getName() + (verbose ? ("\n" + mutatingSql) : "");
                throw new IllegalStateException(message);
            }
        }
    }

    private static final Set<String> mutatingActionsWarned = new CopyOnWriteArraySet<>();

    public interface _AutoCloseable extends AutoCloseable
    {
        @Override
        void close();
    }

    /** use this AutoCloseable to mark a section of code as allowing UPDATES even within a read-only action (e.g. for auditing) */
    public static _AutoCloseable ignoreSqlUpdates()
    {
        final Boolean prevValue = ignoreUpdates.get();
        ignoreUpdates.set(TRUE);
        return () -> ignoreUpdates.set(prevValue);
    }

    public static class TestCase extends Assert
    {
        @Test
        public void testParseEnumParameter()
        {
            assertEquals(Format.JSON, parseEnumParameter(Format.class, Format.JSON.name(), "format"));

            for (String bad : new String[]{null, "", " ", "json", "JSON' and extractvalue(1"})
            {
                BadRequestException e = assertThrows(bad, BadRequestException.class, () -> parseEnumParameter(Format.class, bad, "format"));
                assertEquals(bad, HttpServletResponse.SC_BAD_REQUEST, e.getStatus());
                assertEquals(bad, "Invalid format parameter", e.getMessage());

                if (StringUtils.isBlank(bad))
                {
                    assertEquals(bad, Format.XML, parseEnumParameter(Format.class, bad, "format", Format.XML));
                    assertNull(bad, parseEnumParameter(Format.class, bad, "format", null));
                }
                else
                {
                    assertThrows(bad, BadRequestException.class, () -> parseEnumParameter(Format.class, bad, "format", Format.XML));
                }
            }
            assertEquals(Format.JSON, parseEnumParameter(Format.class, Format.JSON.name(), "format", Format.XML));
        }
    }
}
