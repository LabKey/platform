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

package org.labkey.api.util;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.Marker;
import org.apache.logging.log4j.message.Message;
import org.apache.logging.log4j.simple.SimpleLogger;
import org.apache.logging.log4j.util.PropertiesUtil;
import org.apache.tomcat.util.http.InvalidParameterException;
import org.apache.tomcat.util.http.fileupload.FileUploadException;
import org.apache.tomcat.util.http.fileupload.InvalidFileNameException;
import org.apache.tomcat.util.http.fileupload.MultipartStream;
import org.apache.tomcat.util.http.fileupload.impl.FileCountLimitExceededException;
import org.apache.tomcat.util.http.fileupload.impl.IOFileUploadException;
import org.apache.tomcat.util.http.fileupload.impl.InvalidContentTypeException;
import org.apache.tomcat.util.http.fileupload.impl.SizeException;
import org.apache.tomcat.util.res.StringManager;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.action.ApiJsonWriter;
import org.labkey.api.action.ApiResponseWriter;
import org.labkey.api.action.ApiSimpleResponse;
import org.labkey.api.action.ApiUsageException;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.CoreSchema;
import org.labkey.api.data.RequestTestUtil;
import org.labkey.api.data.DbScope;
import org.labkey.api.data.RequestCancellation;
import org.labkey.api.data.RuntimeSQLException;
import org.labkey.api.data.SQLGenerationException;
import org.labkey.api.data.dialect.SqlDialect;
import org.labkey.api.miniprofiler.MiniProfiler;
import org.labkey.api.module.ModuleLoader;
import org.labkey.api.search.SearchService;
import org.labkey.api.security.AuthFilter;
import org.labkey.api.security.LoginUrls;
import org.labkey.api.security.User;
import org.labkey.api.security.UserManager;
import org.labkey.api.settings.AppProps;
import org.labkey.api.settings.LookAndFeelProperties;
import org.labkey.api.util.logging.LogHelper;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.BadRequestException;
import org.labkey.api.view.HttpStatusException;
import org.labkey.api.view.HttpView;
import org.labkey.api.view.NotFoundException;
import org.labkey.api.view.RedirectException;
import org.labkey.api.view.RequestBasicAuthException;
import org.labkey.api.view.TooManyRequestsException;
import org.labkey.api.view.UnauthorizedException;
import org.labkey.api.view.ViewContext;
import org.labkey.api.view.ViewServlet;
import org.labkey.api.view.WebPartView;
import org.labkey.api.view.template.PageConfig;
import org.labkey.api.webdav.DavException;
import org.labkey.api.writer.PrintWriters;
import org.labkey.filters.ContentSecurityPolicyFilter;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;

import jakarta.servlet.ServletException;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.CharConversionException;
import java.io.EOFException;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.MalformedURLException;
import java.net.SocketException;
import java.net.URISyntaxException;
import java.nio.charset.CharacterCodingException;
import java.security.Principal;
import java.sql.BatchUpdateException;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public class ExceptionUtil
{
    public static final String REQUEST_EXCEPTION_ATTRIBUTE = ExceptionUtil.class.getName() + "$exception";
    public static final String CALCULATED_COLUMN_SQL_TAG = "/* CALCULATED-EXPRESSION-COLUMN-QUERY */";
    public static final String REQUEST_TIMEOUT_MESSAGE = "This request took too long and was cancelled";
    /** Stack frames from here down are container plumbing, not useful in a trace */
    public static final String SERVLET_SERVICE_FRAME_PREFIX = HttpServlet.class.getName() + ".service(";

    private static final JobRunner JOB_RUNNER = new JobRunner("Mothership Reporting", 1);
    private static final Logger LOG = LogHelper.getLogger(ExceptionUtil.class, "Handles rendering of errors during requests");
    /**
     * Remember all the exceptions we've seen since the server started up.
     * Key is the exception's hash as calculated by {@link #hashStackTrace(ExceptionStackTrace)}.
     */
    private static final Map<String, ExceptionTally> EXCEPTION_TALLIES = Collections.synchronizedMap(new HashMap<>());

    public static void copyDecorations(Throwable source, Throwable target)
    {
        for (Map.Entry<Enum<?>, String> entry : getExceptionDecorations(source).entrySet())
        {
            decorateException(target, entry.getKey(), entry.getValue(), false);
        }
    }

    private static class ExceptionTally
    {
        /** Total number of times the exception has happened */
        private final AtomicInteger _count = new AtomicInteger(0);
        /** Timestamp of the last time we reported it */
        private long _lastReported = System.currentTimeMillis();
    }

    private ExceptionUtil()
    {
    }

    public static String renderStackTrace(@Nullable StackTraceElement[] stackTrace)
    {
        return renderStackTrace(stackTrace, 2);
    }

    public static String renderStackTrace(@Nullable StackTraceElement[] stackTrace, int linesToSkip)
    {
        if (stackTrace == null)
        {
            return MiniProfiler.NO_STACK_TRACE_AVAILABLE;
        }
        StringBuilder trace = new StringBuilder();

        for (int i = linesToSkip; i < stackTrace.length; i++)
        {
            String line = String.valueOf(stackTrace[i]);
            if (line.startsWith(SERVLET_SERVICE_FRAME_PREFIX))
                break;
            trace.append("\n\tat ");
            trace.append(line);
        }

        return trace.toString();
    }

    @NotNull
    public static Throwable unwrapException(@NotNull Throwable ex)
    {
        Throwable cause=ex;

        while (null != cause)
        {
            ex = cause;
            cause = null;

            if (ex.getClass() == RuntimeException.class || ex.getClass() == UnexpectedException.class || ex.getClass() == RuntimeSQLException.class || ex instanceof InvocationTargetException)
            {
                cause = ex.getCause();
            }
            else if (ex.getClass() == ServletException.class && ((ServletException)ex).getRootCause() != null)
            {
                ex = ((ServletException)ex).getRootCause();
            }
            else if (ex instanceof BatchUpdateException)
            {
                cause = ((BatchUpdateException)ex).getNextException();
            }
        }

        return ex;
    }

    // RuntimeSQLException impersonates its SQLException rather than exposing it as the cause
    private static @Nullable SQLGenerationException getSqlParameterException(Throwable ex)
    {
        Throwable sqlx = ex instanceof RuntimeSQLException rse ? rse.getSQLException() : ex instanceof DataAccessException ? ex.getCause() : ex;
        // SQLParameterException lives in the query module; other SQLGenerationExceptions can come from saved views or code bugs
        return sqlx instanceof SQLGenerationException sge && sqlx instanceof SkipMothershipLogging ? sge : null;
    }

    public static HtmlString renderException(Throwable e)
    {
        StringWriter sw = new StringWriter();
        e.printStackTrace(new PrintWriter(sw));
        String s = PageFlowUtil.filter(sw.toString());
        s = s.replace(" ", "&nbsp;");
        s = s.replace("\t", "&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;");
        return HtmlString.unsafe("<pre class='exception-stacktrace'>\n" + s + "</pre>\n");
    }

    public static HtmlString getUnauthorizedMessage(ViewContext context)
    {
        return HtmlString.unsafe("<table width=\"100%\"><tr><td align=left>" +
                (context.getUser().isGuest() ? "Please sign in to see this data." : "You do not have permission to see this data.") +
                "</td></tr></table>");
    }

    public static WebPartView<?> getErrorWebPartView(int responseStatus, String message, Throwable ex,
                                                  HttpServletRequest request)
    {
        ErrorRenderer renderer = getErrorRenderer(responseStatus, message, ex, request, true, false);
        return new WebPartErrorView(renderer);
    }


    public static ErrorRenderer getErrorRenderer(int responseStatus, String message, Throwable ex,
                             @Nullable HttpServletRequest request, boolean isPart, boolean isStartupFailure)
    {
        String errorCode = null;
        if (!isStartupFailure && responseStatus == HttpServletResponse.SC_INTERNAL_SERVER_ERROR)
        {
            errorCode = logExceptionToMothership(request, ex);
        }

        if (isPart)
            return new WebPartErrorRenderer(responseStatus, errorCode, message, ex, isStartupFailure);
        else
            return new ErrorRenderer(responseStatus, errorCode, message, ex, isStartupFailure);
    }

    private static ExceptionReportingLevel getExceptionReportingLevel()
    {
        // Assume reporting level HIGH during initial install. Admin hasn't made a choice yet plus early exceptions
        // (e.g., before root container is created) will cause AppProps to throw.
        boolean installing = ModuleLoader.getInstance().isUpgradeRequired() && ModuleLoader.getInstance().isNewInstall();
        return installing ? ExceptionReportingLevel.HIGH : AppProps.getInstance().getExceptionReportingLevel();
    }

    private static boolean isSelfReportExceptions()
    {
        // Assume false during initial install, as we likely not far enough along to be able to store the exception
        boolean installing = ModuleLoader.getInstance().isUpgradeRequired() && ModuleLoader.getInstance().isNewInstall();
        return !installing && AppProps.getInstance().isSelfReportExceptions();
    }

    /** @param request may be null if this is coming from a background thread or init  */
    public static String logExceptionToMothership(@Nullable HttpServletRequest request, Throwable ex)
    {
        return logExceptionToMothership(request, ex, true);
    }

    /** @param request may be null if this is coming from a background thread or init  */
    public static String logExceptionToMothership(@Nullable HttpServletRequest request, Throwable ex, boolean writeToLog4J)
    {
        if (ContextListener.isShuttingDown())
            return null;

        ex = unwrapException(ex);

        if (isIgnorable(ex))
            return null;

        String requestURL = request == null ? null : (String) request.getAttribute(ViewServlet.ORIGINAL_URL_STRING);
        // Need this extra check to make sure we're not in an infinite loop if there's
        // an exception when trying to submit an exception
        if (requestURL != null && MothershipReport.isMothershipExceptionReport(requestURL))
            return null;

        String extraInfo = "";
        String sqlState = null;
        for (Throwable t = ex ; t != null ; t = t.getCause())
        {
            if (t instanceof DataAccessResourceFailureException)
            {
                // Don't report exceptions from database connectivity issues
                return null;
            }
            if (t instanceof RuntimeSQLException runtimeSQLException)
            {
                // Unwrap RuntimeSQLExceptions
                t = runtimeSQLException.getSQLException();
            }

            if (t instanceof SQLException sqlException)
            {
                if (sqlException.getMessage() != null && sqlException.getMessage().contains("terminating connection due to administrator command"))
                {
                    // Don't report exceptions from Postgres shutting down
                    return null;
                }
                sqlState = sqlException.getSQLState();
                String extraSqlInfo = CoreSchema.getInstance().getSqlDialect().getExtraInfo(sqlException);
                if (extraSqlInfo != null)
                {
                    extraInfo = extraSqlInfo;
                }
            }

            if (t instanceof DeadlockPreventingException)
            {
                String extraSqlInfo = CoreSchema.getInstance().getSqlDialect().getOtherDatabaseThreads();
                if (extraSqlInfo != null)
                {
                    extraInfo = extraSqlInfo;
                }
            }

            if (sqlState != null)
                break;
        }

        String errorCode = null;
        try
        {
            // Once to labkey.org, if so configured
            errorCode = sendReport(createReportFromThrowable(request, ex, requestURL, MothershipReport.Target.remote, getExceptionReportingLevel(), null, sqlState, extraInfo));

            // And once to the local server, if so configured. If submitting to both labkey.org and the local server, the errorCode will be the same.
            if (isSelfReportExceptions())
            {
                String newErrorCode = sendReport(createReportFromThrowable(request, ex, requestURL, MothershipReport.Target.local, ExceptionReportingLevel.HIGH, errorCode, sqlState, extraInfo));
                if (null == errorCode)
                    errorCode = newErrorCode; // which may still be null, if server is configured to not send reports to either location.
            }
        }
        finally
        {
            if (writeToLog4J)
            {
                String message = "Exception detected";
                if (null != errorCode)
                    message += " and logged to mothership with error code " + errorCode;
                String decorations = getExtendedMessage(ex);

                if (!extraInfo.isBlank() || !decorations.isBlank())
                {
                    message += "\nAdditional exception info:";
                    if (!extraInfo.isBlank())
                    {
                        message += "\n" + extraInfo;
                    }
                    if (!decorations.isBlank())
                    {
                        message += "\n" + decorations;
                    }
                    if (HttpView.hasCurrentView())
                    {
                        ViewContext viewContext = HttpView.currentContext();
                        message += "\nCurrent URL: " + viewContext.getActionURL();
                        if (null != viewContext.getUser())
                        {
                            message += "\nCurrent user: " + (viewContext.getUser().isGuest() ? "Guest" : viewContext.getUser().getEmail());
                        }
                    }

                    LOG.error(message, ex);
                }
            }
        }

        return errorCode;
    }

    private static String sendReport(MothershipReport report)
    {
        if (null != report)
        {
            JOB_RUNNER.execute(report);
            return report.getErrorCode();
        }
        return null;
    }

    /** Figure out exactly what text for the stack trace and other details we should submit */
    @Nullable
    public static MothershipReport createReportFromThrowable(
        @Nullable HttpServletRequest request,
        Throwable ex,
        String requestURL,
        MothershipReport.Target target,
        ExceptionReportingLevel level,
        @Nullable String errorCode,
        @Nullable String sqlState,
        @Nullable String extraInfo
    )
    {
        Map<Enum<?>, String> decorations = getExceptionDecorations(ex);

        String exceptionMessage = null;
        if (!decorations.isEmpty() && (level == ExceptionReportingLevel.MEDIUM || level == ExceptionReportingLevel.HIGH))
            exceptionMessage = getExtendedMessage(ex);

        StringWriter stringWriter = new StringWriter();
        PrintWriter printWriter = new PrintWriter(stringWriter, true);
        ex.printStackTrace(printWriter);
        if (ex instanceof ServletException servletException && servletException.getRootCause() != null)
        {
            printWriter.println("Nested ServletException cause is:");
            servletException.getRootCause().printStackTrace(printWriter);
        }
        String browser = request == null ? null : request.getHeader("User-Agent");

        ExceptionStackTrace stackTrace = new ExceptionStackTrace(stringWriter.getBuffer().toString(), false);

        if (!shouldSend(level, target.isLocal(), stackTrace))
            return null;

        if (extraInfo != null)
            stackTrace = new ExceptionStackTrace(stackTrace.stackTrace + "\n" + extraInfo, false);

        String referrerURL = null;
        String username = "NOT SET";
        if (request != null)
        {
            referrerURL = request.getHeader("Referer");
            if (request.getUserPrincipal() != null)
            {
                User user = (User)request.getUserPrincipal();
                username = user.getEmail() == null ? "Guest" : user.getEmail();
            }
        }

        return createReportFromStacktrace(stackTrace, exceptionMessage, browser, sqlState, requestURL, referrerURL, username, target, level, errorCode);
    }

    // Prepares a client-side stack trace for hashing
    private static void prepareClientStackTrace(StringBuilder sb, BufferedReader reader) throws IOException
    {
        // Skip message part of the exception for hashing as this can differ easily between browsers
        reader.readLine();
        String line;

        // Our client-side applications generate resource paths that are prefixed with webpack://<app-name>
        // where the <app-name> is configured by the application entry in entryPoints.js. This pattern
        // matches against these to coalesce the same error generated by different applications.
        Pattern p = Pattern.compile("webpack://[\\w-]+/");

        while ((line = reader.readLine()) != null)
        {
            line = line.trim();

            Matcher m = p.matcher(line);
            if (m.find())
                line = m.replaceAll("");

            sb.append(line);
            sb.append("\n");
        }
    }

    // Prepares a server-side stack trace for hashing
    private static void prepareServerStackTrace(StringBuilder sb, BufferedReader reader) throws IOException
    {
        String[] ignoreLineNumberList = {"at java.", "at org.apache.", "at javax.", "at sun."};
        String line = reader.readLine();

        // Strip off the message part of the exception for hashing
        if (line != null)
        {
            int index = line.indexOf(":");
            if (index != -1)
            {
                sb.append(line, 0, index);
            }
            else
            {
                sb.append(line);
            }
        }
        while ((line = reader.readLine()) != null)
        {
            // Don't include the other threads when de-duping stack traces
            if (line.startsWith(SqlDialect.SEPARATOR_BANNER))
                break;

            // Don't include lines that vary based on reflection
            if (line.trim().startsWith("at ") &&
                    !line.trim().startsWith("at sun.reflect.")
                    && !(line.trim().startsWith("..."))
                    && !line.trim().startsWith("Position: ") // Postgres stack traces can include a third line that indicates the position of the error in the SQL
                    && !line.trim().startsWith("Detail:")    // Postgres stack traces can include a second details line
                    && !line.trim().startsWith("Detalhe:"))  // which is oddly sometimes prefixed by "Detalhe:" instead of "Detail:"
            {
                // Don't include line numbers that depend on non-labkey version install
                if (line.trim().startsWith("Caused by:") && line.indexOf(":", line.indexOf(":") + 1) != -1)
                {
                    line = line.substring(0, line.indexOf(":", line.indexOf(":") + 1));
                }
                else
                {
                    for (String ignoreLineNumber : ignoreLineNumberList)
                    {
                        if (line.trim().startsWith(ignoreLineNumber) && line.contains("("))
                        {
                            line = line.substring(0, line.lastIndexOf("("));
                            break;
                        }
                    }
                }

                sb.append(line);
                sb.append("\n");
            }
        }
    }

    private static String hashStackTrace(ExceptionStackTrace stackTrace)
    {
        return hashStackTrace(stackTrace.stackTrace, stackTrace.clientException);
    }

    public static String hashStackTrace(String fullStackTrace, boolean isClientException)
    {
        BufferedReader reader = new BufferedReader(new StringReader(fullStackTrace));
        StringBuilder sb = new StringBuilder();

        try
        {
            if (isClientException)
                prepareClientStackTrace(sb, reader);
            else
                prepareServerStackTrace(sb, reader);
        }
        catch (IOException e)
        {
            // Shouldn't happen - this is an in-memory source
            throw UnexpectedException.wrap(e);
        }

        return HashHelpers.hash(sb.toString());
    }

    private record ExceptionStackTrace(String stackTrace, boolean clientException) {}

    /**
     * This has been separated from logExceptionToMothership() in order to provide more verbose server-side logging of client context
     */
    public static @Nullable String logClientExceptionToMothership(
        String fullStackTrace,
        String exceptionMessage,
        String browser,
        String sqlState,
        String requestURL,
        String referrerURL,
        String username
    )
    {
        String errorCode = null;
        ExceptionStackTrace stackTrace = new ExceptionStackTrace(fullStackTrace, true);

        try
        {
            // Once to labkey.org, if so configured
            ExceptionReportingLevel level = getExceptionReportingLevel();
            if (shouldSend(level, false, stackTrace))
            {
                errorCode = sendReport(createReportFromStacktrace(stackTrace, exceptionMessage, browser, sqlState, requestURL, referrerURL, username, MothershipReport.Target.remote, level, null));
            }

            // And once to the local server, if so configured
            if (isSelfReportExceptions() && shouldSend(ExceptionReportingLevel.HIGH, true, stackTrace))
            {
                String newErrorCode = sendReport(createReportFromStacktrace(stackTrace, exceptionMessage, browser, sqlState, requestURL, referrerURL, username, MothershipReport.Target.local, ExceptionReportingLevel.HIGH, errorCode));
                if (null == errorCode)
                    errorCode = newErrorCode;
            }
        }
        finally
        {
            String message = "Client exception detected";
            if (null != errorCode)
                message += " and logged to mothership with error code " + errorCode + " ";

            message += "\nrequestURL: " + requestURL;
            if (null != referrerURL && !referrerURL.equals(requestURL))
                message += "\nreferrerURL: " + referrerURL;
            message += "\nbrowser: " + browser;
            message += "\n" + stackTrace.stackTrace;

            LOG.error(message);
        }

        return errorCode;
    }

    private static boolean shouldSend(ExceptionReportingLevel level, boolean local, ExceptionStackTrace stackTrace)
    {
        boolean send = true;
        
        if (level == ExceptionReportingLevel.NONE)
        {
            send = false;
        }
        else if (local && ModuleLoader.getInstance().isUpgradeInProgress())
        {
            LOG.error("Not logging exception to local mothership because upgrade is in progress");
            send = false;
        }
        // In dev mode, don't report to labkey.org if the Mothership module is installed.
        else if (!local && AppProps.getInstance().isDevMode() && MothershipReport.isShowSelfReportExceptions())
        {
            send = false;
        }
        else if (!local)
        {
            String hash = hashStackTrace(stackTrace);
            ExceptionTally tally = EXCEPTION_TALLIES.computeIfAbsent(hash, _ -> new ExceptionTally());
            // Once we've reported an exception 5 times within this server session, don't report it more than every 5 minutes
            if (tally._count.incrementAndGet() > 5 && System.currentTimeMillis() - tally._lastReported < 1000 * 60 * 5)
            {
                LOG.debug("Not logging exception to mothership because it has been reported too many times recently");
                MothershipReport.incrementDroppedExceptionCount();
                send = false;
            }
            else
            {
                tally._lastReported = System.currentTimeMillis();
            }
        }

        return send;
    }

    @NotNull
    private static MothershipReport createReportFromStacktrace(
        ExceptionStackTrace exceptionStackTrace,
        String exceptionMessage,
        String browser,
        String sqlState,
        String requestURL,
        String referrerURL,
        String username,
        MothershipReport.Target target,
        ExceptionReportingLevel level,
        @Nullable String errorCode
    )
    {
        try
        {
            MothershipReport report = new MothershipReport(MothershipReport.Type.ReportException, target, errorCode);
            report.addServerSessionParams();
            report.addParam("stackTrace", exceptionStackTrace.stackTrace);
            report.addParam("clientException", exceptionStackTrace.clientException);
            report.addParam("sqlState", sqlState);
            report.addParam("browser", browser);

            Map<String, Map<String, Object>> modulesMap = new HashMap<>();
            UsageReportingLevel.putModulesBuildInfo(modulesMap);
            report.setMetrics(Collections.singletonMap("modules", modulesMap));

            if (requestURL != null)
            {
                try
                {
                    ActionURL url = new ActionURL(requestURL);
                    report.addParam("pageflowName", url.getController());
                    report.addParam("pageflowAction", url.getAction());
                }
                catch (IllegalArgumentException x)
                {
                    // fall through
                }
            }

            if (level == ExceptionReportingLevel.MEDIUM || level == ExceptionReportingLevel.HIGH)
            {
                report.addParam("exceptionMessage", exceptionMessage);
                report.addParam("requestURL", requestURL);
                report.addParam("referrerURL", referrerURL);
                report.addHostName();

                if (level == ExceptionReportingLevel.HIGH)
                {
                    if (username == null)
                        username = "NOT SET";
                    report.addParam("username", username);
                }
            }

            return report;
        }
        catch (MalformedURLException | URISyntaxException e)
        {
            throw new RuntimeException(e);
        }
    }

    public static boolean isIgnorable(Throwable ex)
    {
        Map<Enum<?>, String> decorations = getExceptionDecorations(ex);
        
        return ex == null ||
                null != decorations.get(ExceptionInfo.SkipMothershipLogging) ||
                ex instanceof SkipMothershipLogging ||
                isClientAbortException(ex) ||
                isServerCancelledQuery(ex) ||
                isInvalidParameterException(ex) ||
                isMaxPostSizeExceeded(ex) ||
                (ex instanceof IllegalStateException && "Page needs a session and none is available".equalsIgnoreCase(ex.getMessage()));
    }

    /** The server stopped this request itself, cancelling its query or interrupting a wait such as a lock acquire */
    private static boolean isServerCancelledQuery(Throwable ex)
    {
        for (Throwable t = ex; t != null; t = getCause(t))
        {
            if (t instanceof SQLException sqlEx && SqlDialect.isCancelException(sqlEx))
                return RequestCancellation.getSource(Thread.currentThread()) != null || ContextListener.isShuttingDown();
            if (t instanceof InterruptedException)
                return RequestCancellation.getSource(Thread.currentThread()) != null;
        }
        return false;
    }

    /** Unlike a client abort, the client is still waiting for a response */
    public static boolean isRequestTimeout(Throwable ex)
    {
        if (RequestCancellation.getSource(Thread.currentThread()) != RequestCancellation.Source.TIMEOUT)
            return false;

        for (Throwable t = ex; t != null; t = getCause(t))
        {
            if (t instanceof AbortedRequestException)
                return true;
        }
        return isServerCancelledQuery(ex);
    }

    /**
     * Tomcat throws InvalidParameterException for an unparseable query string or form body, and rethrows it from every
     * later parameter read. Returns false when it wraps a server-side failure instead, e.g., a bad upload temp dir.
     */
    public static boolean isInvalidParameterException(Throwable ex)
    {
        return ex instanceof InvalidParameterException && isClientRequestFailure(ex);
    }

    // Tomcat and Spring report server-side upload failures (bad temp dir, full disk) with the same exceptions as
    // malformed requests, so only these causes mark a failure as the client's
    private static final List<Class<? extends Throwable>> CLIENT_REQUEST_FAILURES = List.of(
        org.apache.coyote.BadRequestException.class, // Client read failure or disconnect
        CharacterCodingException.class,
        CharConversionException.class,
        MultipartStream.MalformedStreamException.class,
        MultipartStream.IllegalBoundaryException.class,
        InvalidContentTypeException.class,
        InvalidFileNameException.class,
        SizeException.class,
        FileCountLimitExceededException.class,
        MaxUploadSizeExceededException.class
    );

    /** @return whether a parameter or multipart parsing failure was caused by what the client sent */
    public static boolean isClientRequestFailure(Throwable ex)
    {
        if (ex instanceof InvalidParameterException && ex.getCause() == null)
            return true;

        return Stream.iterate(ex, Objects::nonNull, Throwable::getCause)
            .anyMatch(t -> CLIENT_REQUEST_FAILURES.stream().anyMatch(c -> c.isInstance(t)) ||
                isMaxPostSizeExceeded(t) ||
                // Tomcat throws a cause-less FileUploadException for a malformed header, e.g., no boundary
                (t.getClass() == FileUploadException.class && t.getCause() == null));
    }

    /** Tomcat reports multipart form fields over the connector's maxPostSize as a plain IllegalStateException */
    public static boolean isMaxPostSizeExceeded(Throwable ex)
    {
        return ex != null && ex.getClass() == IllegalStateException.class && ex.getMessage() != null &&
            ex.getMessage().equals(StringManager.getManager("org.apache.catalina.connector").getString("coyoteRequest.maxPostSizeExceeded"));
    }

    private static @Nullable IllegalStateException getParameterFailure(Throwable ex, HttpServletRequest request)
    {
        if (ex instanceof InvalidParameterException ipe)
            return ipe;

        try
        {
            request.getParameterMap();
            return null;
        }
        // Tomcat throws a plain IllegalStateException for some multipart failures, e.g., fields over maxPostSize
        catch (IllegalStateException ise)
        {
            return ise;
        }
    }

    static class WebPartErrorView extends WebPartView<Object>
    {
        private final ErrorRenderer _renderer;

        WebPartErrorView(ErrorRenderer renderer)
        {
            super(FrameType.DIV);
            _renderer = renderer;
        }

        @Override
        protected void renderView(Object model, HttpServletRequest request, HttpServletResponse response) throws Exception
        {
            PrintWriter out = response.getWriter();
            _renderer.renderStart(out);
            _renderer.renderContent(out, request, null);
            _renderer.renderEnd(out);
        }
    }

    public static boolean isClientAbortException(Throwable ex)
    {
        if (ex != null)
        {
            String className = ex.getClass().getName();
            if (className.endsWith("SocketTimeoutException") ||
                className.endsWith("CancelledException") ||
                className.endsWith("ClientAbortException") ||
                // A FileUploadException can also wrap a server-side failure, e.g., a full disk
                (className.endsWith("FileUploadException") && isClientRequestFailure(ex)))
            {
                LOG.trace("Client abort exception", ex);
                return true;
            }
            if (ex.getClass().equals(IllegalStateException.class) && ex.getMessage() != null &&
                    ("Cannot create a session after the response has been committed".equals(ex.getMessage()) ||
                        "Cannot call sendError() after the response has been committed".equals(ex.getMessage()) ||
                            ex.getMessage().contains("Session already invalidated")))

            {
                LOG.trace("Client abort exception", ex);
                return true;
            }
            if (ex.getClass().equals(SocketException.class) && "Connection reset".equalsIgnoreCase(ex.getMessage()))
            {
                LOG.trace("Client abort exception", ex);
                return true;
            }
            // Bug 15371 and 34605
            if (ex.getClass().equals(IOException.class) && ex.getMessage() != null && (ex.getMessage().contains("disconnected client") || ex.getMessage().contains("Socket read failed")))
            {
                LOG.trace("Client abort exception", ex);
                return true;
            }
            // Bug 32056
            if (ex.getClass().equals(EOFException.class))
            {
                LOG.trace("Client abort exception", ex);
                return true;
            }

            if (ex instanceof AbortedRequestException || ex instanceof DbScope.ConnectionAlreadyReleasedException)
            {
                return true;
            }

            // Recurse to see if the root exception is a client abort exception
            if (ex.getCause() != ex)
            {
                return isClientAbortException(ex.getCause());
            }
        }
        return false;
    }

    public static ActionURL handleException(@NotNull HttpServletRequest request, @NotNull HttpServletResponse response, Throwable ex, @Nullable String message, boolean startupFailure)
    {
        return handleException(request, response, ex, message, startupFailure, SearchService.get(), LOG, null, null);
    }

    // This is called by SpringActionController (to display unhandled exceptions) and called directly by AuthFilter.doFilter() (to display startup errors and bypass normal request handling)
    public static ActionURL handleException(@NotNull HttpServletRequest request, @NotNull HttpServletResponse response, Throwable ex, @Nullable String message, boolean startupFailure, ViewContext context, @Nullable PageConfig pageConfig)
    {
        return handleException(request, response, ex, message, startupFailure, SearchService.get(), LOG, context, pageConfig);
    }

    static ActionURL handleException(@NotNull HttpServletRequest request, @NotNull HttpServletResponse response, Throwable ex, @Nullable String message, boolean startupFailure,
        SearchService ss, Logger log, ViewContext context, @Nullable PageConfig pageConfig)
    {
        try
        {
            DbScope.closeAllConnectionsForCurrentThread();
        }
        catch (Throwable t)
        {
            // This will fail if, for example, we're dealing with a startup exception
        }

        // First, get rid of RuntimeException, InvocationTargetException, etc. wrappers
        ex = unwrapException(ex);
        request.setAttribute(REQUEST_EXCEPTION_ATTRIBUTE, ex);

        // unhandledException indicates whether the exception is expected or not
        // assume it is unhandled and clear for Unauthorized, NotFound, etc
        Throwable unhandledException = ex;
        String responseStatusMessage = null;    // set to use non default status message

        // A request timeout or malformed upload looks like a client abort, but the client is still waiting for a response
        if ((isClientAbortException(ex) || (isServerCancelledQuery(ex) && !ContextListener.isShuttingDown())) && !isRequestTimeout(ex) && !isInvalidParameterException(ex))
        {
            // The client dropped the connection or abandoned the request. We don't care about this case,
            // and don't need to send an error back to the browser either.
            return null;
        }

        int responseStatus = HttpServletResponse.SC_OK;
        ErrorRenderer.ErrorType errorType = ErrorRenderer.ErrorType.execution;

        if (response.isCommitted())
        {
            // if we can't reset(), flushing might make it slightly less likely to send half-written attributes etc
            try {response.getOutputStream().flush();} catch (Exception ignored) {}
            try {response.getWriter().flush();} catch (Exception ignored) {}
            try {response.flushBuffer();} catch (Exception ignored) {}
        }

        if (ex instanceof RedirectException rex)
        {
            String url = rex.getURL();
            unsafeRedirect(response, url, rex.getHttpStatusCode());
            return null;
        }

        if (!response.isCommitted())
        {
            try
            {
                ResponseHelper.resetContent(response, ResponseHelper.CACHE_HEADERS);
                ResponseHelper.setNoCache(response);
            }
            catch (IllegalStateException x)
            {
                // This is fine, just can't clear the existing response as it's
                // been at least partially written back to the client
            }
        }

        User user = (User) request.getUserPrincipal();
        boolean isGET = "GET".equals(request.getMethod());
        Map<String, String> headers = new TreeMap<>();
        IllegalStateException parameterFailure = getParameterFailure(ex, request);

        if (ContextListener.isShuttingDown())
        {
            try
            {
                response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE, "The server is shutting down");
            }
            catch (IOException e)
            {
                // Do nothing
            }
            return null;
        }
        // Any error page reads request parameters, which would rethrow, so respond without one
        else if (parameterFailure != null)
        {
            int status;
            String statusMessage;
            if (isInvalidParameterException(parameterFailure))
            {
                log.debug("Invalid request parameters", parameterFailure);
                status = ((InvalidParameterException) parameterFailure).getErrorCode();
                statusMessage = "Invalid request parameters";
            }
            else if (isMaxPostSizeExceeded(parameterFailure))
            {
                log.debug("Request parameters too large", parameterFailure);
                status = HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE;
                statusMessage = "Request parameters too large";
            }
            else
            {
                log.error("Unable to read request parameters", parameterFailure);
                logExceptionToMothership(request, parameterFailure, false);
                status = HttpServletResponse.SC_INTERNAL_SERVER_ERROR;
                statusMessage = "Unable to read request parameters";
            }
            try
            {
                response.sendError(status, statusMessage);
            }
            catch (IOException | IllegalStateException e)
            {
                // Do nothing; IllegalStateException means the response was already committed
            }
            return null;
        }
        else if (isRequestTimeout(ex))
        {
            responseStatus = HttpServletResponse.SC_SERVICE_UNAVAILABLE;
            message = REQUEST_TIMEOUT_MESSAGE;
            responseStatusMessage = message;
            unhandledException = null;
        }
        else if (ex instanceof ApiUsageException)
        {
            responseStatus = HttpServletResponse.SC_BAD_REQUEST;
            errorType = ErrorRenderer.ErrorType.notFound;
            if (ex.getMessage() != null)
            {
                message = ex.getMessage();
                responseStatusMessage = message;
            }
            else
                message = responseStatus + ": API usage error - bad request";
        }
        else if (ex instanceof BadRequestException)
        {
            responseStatus = ((BadRequestException) ex).getStatus();
            errorType = ErrorRenderer.ErrorType.notFound;
            message = ex.getMessage();
            unhandledException = null;
        }
        else if (ex instanceof FileUtil.InvalidPathReferenceException ipre)
        {
            responseStatus = HttpServletResponse.SC_NOT_FOUND;
            errorType = ErrorRenderer.ErrorType.notFound;
            if (ex.getMessage() != null)
            {
                message = ex.getMessage();
                responseStatusMessage = message;
            }
            else
                message = responseStatus + ": Page not Found";
            unhandledException = null;
            log.info("InvalidPathReferenceException: {}", ipre.getInput());
            log.debug("InvalidPathReferenceException", ex);
        }
        else if (ex instanceof NotFoundException)
        {
            responseStatus = HttpServletResponse.SC_NOT_FOUND;
            errorType = ErrorRenderer.ErrorType.notFound;
            if (ex.getMessage() != null)
            {
                message = ex.getMessage();
                responseStatusMessage = message;
            }
            else
                message = responseStatus + ": Page not Found";

            URLHelper url = (URLHelper)request.getAttribute(ViewServlet.ORIGINAL_URL_URLHELPER);
            if (null != url && null != url.getParameter(ActionURL.Param._docid.name()))
            {
                if (null != ss)
                    ss.notFound(url);
            }
            unhandledException = null;
        }
        else if (ex instanceof UnauthorizedException uae)
        {
            // This header allows for requests to explicitly ask to not get basic auth headers back
            // useful for when the page wants to handle 401s itself
            String headerHint = request.getHeader("X-ONUNAUTHORIZED");

            boolean isGuest = user == null || user.isGuest();
            UnauthorizedException.Type type = uae.getType();
            boolean overrideBasicAuth = "UNAUTHORIZED".equals(headerHint);
            boolean isCSRFViolation = uae instanceof CSRFException;

            // check for redirect to login page -- unauthorized guest
            if (isGET)
            {
                // If user has not logged in or agreed to terms, not really unauthorized yet...
                if (!isCSRFViolation && isGuest && type == UnauthorizedException.Type.redirectToLogin && !overrideBasicAuth && HttpView.hasCurrentView())
                {
                    // Issue 43307: If this is a locked project then just show the login page in the root. Register,
                    // forgot my password, profile update, password reset, etc. aren't going to work right in a locked
                    // project.
                    Container c = HttpView.getContextContainer();
                    if (c.getLockState().isLocked())
                        c = ContainerManager.getRoot();

                    // Issue 43387 - Retain original container info on login redirect URL, even if it resolved to something else
                    ActionURL loginURL = PageFlowUtil.urlProvider(LoginUrls.class).getLoginURL(c, HttpView.getContextURLHelper());
                    Path originalContainerPath = (Path)request.getAttribute(ViewServlet.ORIGINAL_URL_CONTAINER_PATH);
                    if (originalContainerPath != null)
                    {
                        loginURL.setExtraPath(originalContainerPath.toString("/", ""));
                    }
                    return loginURL;
                }
            }

            // we know who you are, you're just forbidden from seeing it (unless bad CSRF, silly kids)
            responseStatus = isGuest || isCSRFViolation ? HttpServletResponse.SC_UNAUTHORIZED : HttpServletResponse.SC_FORBIDDEN;
            errorType = ErrorRenderer.ErrorType.permission;

            message = ex.getMessage();
            responseStatusMessage = message;

            if (isGuest && type == UnauthorizedException.Type.sendBasicAuth && !overrideBasicAuth)
            {
                headers.put("WWW-Authenticate", "Basic realm=\"" + LookAndFeelProperties.getInstance(ContainerManager.getRoot()).getDescription() + "\"");

                if (isGET)
                    message = "You must log in to view this content.";
            }

            unhandledException = null;
        }
        // Must come after the more specific HttpStatusException subclasses (BadRequestException, NotFoundException,
        // UnauthorizedException)
        else if (ex instanceof HttpStatusException hse)
        {
            responseStatus = hse.getStatus();
            errorType = ErrorRenderer.ErrorType.notFound;
            message = ex.getMessage();
            responseStatusMessage = message;

            if (ex instanceof TooManyRequestsException tmre)
                headers.put("Retry-After", String.valueOf(tmre.getRetryAfterSeconds()));

            unhandledException = null;
        }
        else if (getSqlParameterException(ex) instanceof SQLGenerationException sge)
        {
            responseStatus = HttpServletResponse.SC_BAD_REQUEST;
            errorType = ErrorRenderer.ErrorType.notFound;
            message = sge.getMessage();
            unhandledException = null;
        }
        else if (ex instanceof SQLException)
        {
            responseStatus = HttpServletResponse.SC_INTERNAL_SERVER_ERROR;
            message = SqlDialect.GENERIC_ERROR_MESSAGE;

            if (ex instanceof BatchUpdateException)
            {
                if (null != ((BatchUpdateException)ex).getNextException())
                    ex = ((BatchUpdateException)ex).getNextException();
                unhandledException = ex;
            }
        }
        else if (ex instanceof ConfigurationException)
        {
            errorType = ErrorRenderer.ErrorType.configuration;
        }

        if (null == message && null != unhandledException)
        {
            responseStatus = HttpServletResponse.SC_INTERNAL_SERVER_ERROR;
            message = ex.getMessage();
        }

        //don't log unauthorized (basic-auth challenge), forbiddens, or simple not found (404s)
        if (null != unhandledException && responseStatus != HttpServletResponse.SC_BAD_REQUEST)
        {
            log.error("Unhandled exception: {}", message, unhandledException);
        }

        ApiResponseWriter.Format responseFormat = ApiResponseWriter.getResponseFormat(request, null);

        if (response.isCommitted())
        {
            // This is fine, just can't clear the existing response as it has
            // been at least partially written back to the client

            if (ex != null)
            {
                try
                {
                    response.getWriter().println("\"> --></script>");
                    response.getWriter().println();
                    response.getWriter().println();
                    response.getWriter().println("<pre>");
                    response.getWriter().println(PageFlowUtil.filter(ex.toString()));
                    response.getWriter().println("</pre>");
                }
                catch (IOException | IllegalStateException e)
                {
                    // Give up at this point
                }
            }
        }
        else if (responseFormat != null)
        {
            try
            {
                response.setContentType(request.getContentType());
                response.setCharacterEncoding("utf-8");

                response.setStatus(responseStatus);

                for (Map.Entry<String, String> entry : headers.entrySet())
                    response.addHeader(entry.getKey(), entry.getValue());

                ApiSimpleResponse errorResponse = new ApiSimpleResponse("success", false);

                if (responseStatusMessage != null || message != null)
                    errorResponse.put("exception", Objects.toString(message, responseStatusMessage));

                ApiResponseWriter writer = responseFormat.createWriter(response, null, null);

                errorResponse.render(writer);
                writer.close();
            }
            catch (Exception x)
            {
                log.error("Global.handleException", x);
            }
        }
        else
        {
            response.setContentType("text/html");
            response.setStatus(responseStatus);
            for (Map.Entry<String, String> entry : headers.entrySet())
                response.addHeader(entry.getKey(), entry.getValue());
            renderErrorPage(ex, responseStatus, message, request, response, context, pageConfig, errorType, log, startupFailure);
        }

        return null;
    }

    private static void renderErrorPage(Throwable ex, int responseStatus, String message, HttpServletRequest request, HttpServletResponse response, ViewContext context, PageConfig originalConfig, ErrorRenderer.ErrorType errorType, Logger log, boolean startupFailure)
    {
        ErrorRenderer renderer = getErrorRenderer(responseStatus, message, ex, request, false, startupFailure);

        if (ex instanceof UnauthorizedException)
        {
           errorType = ErrorRenderer.ErrorType.permission;
        }

        if (ex instanceof DavException)
        {
            errorType = ErrorRenderer.ErrorType.notFound;
        }

        if (context == null)
        {
            // context is null in cases of garbage urls, this helps in rendering error page in App template
            context = new ViewContext();
            context.setRequest(request);
            context.setResponse(response);
        }

        // Setup a fresh PageConfig, as we don't want to pull in ClientDependencies or other config that might have
        // been initialized from the "real" page that we ultimately didn't render due to an error
        try (var ignored = HttpView.initForRequest(context, request, response))
        {
            PageConfig pageConfig = HttpView.currentPageConfig();

            // Issue 41891: do not add google analytics on error pages.
            pageConfig.setAllowTrackingScript(PageConfig.TrueFalse.False);

            if (originalConfig == null)
            {
                pageConfig.setTemplate(PageConfig.Template.Home);
            }
            else
            {
                pageConfig.setTemplate(originalConfig.getTemplate());
            }

            HttpView<?> errorView = null;
            try
            {
                renderer.setErrorType(errorType);

                Path originalContainerPath = (Path) request.getAttribute(ViewServlet.ORIGINAL_URL_CONTAINER_PATH);

                // Issue 43387 - don't render the full header if the container referenced in the request isn't the same
                if (ex instanceof UnauthorizedException && (context.getContainer() == null || !context.getContainer().getParsedPath().equals(originalContainerPath)))
                {
                    renderHeaderlessReactErrorPage(ex, responseStatus, request, response, pageConfig, log, renderer, context, null);
                }
                else
                {
                    if (HttpView.hasCurrentView())
                    {
                        errorView = pageConfig.getTemplate().getTemplate(context, new ErrorView(renderer), pageConfig);
                    }

                    if (errorView == null)
                    {
                        errorView = PageConfig.Template.Body.getTemplate(context, new ErrorView(renderer), pageConfig);
                    }

                    addDependenciesAndRender(responseStatus, pageConfig, errorView, ex, request, response);
                }
            }
            catch (ConfigurationException ce)
            {
                throw ce;
            }
            catch (Exception e)
            {
                // non config exceptions like SqlScriptException that occur during startup
                if (null != ModuleLoader.getInstance().getStartupFailure())
                {
                    throw new ConfigurationException(ex.getMessage(), ex);
                }

                renderHeaderlessReactErrorPage(ex, responseStatus, request, response, pageConfig, log, renderer, context, e);
            }
        }
    }

    private static void renderHeaderlessReactErrorPage(Throwable ex, int responseStatus, HttpServletRequest request, HttpServletResponse response, PageConfig pageConfig, Logger log, ErrorRenderer renderer, ViewContext context, @Nullable Exception errorRenderException)
    {
        HttpView<?> errorView;
        // try to render just the react app
        try
        {
            errorView = PageConfig.Template.App.getTemplate(context, new ErrorView(renderer), pageConfig);
            addDependenciesAndRender(responseStatus, pageConfig, errorView, ex, request, response);
        }
        catch (Exception exc)
        {
            if (errorRenderException != null)
            {
                log.error("Global.handleException", errorRenderException);
            }
            log.error("Failed to create App template", exc);
        }
    }

    public static void renderErrorView(ViewContext context, PageConfig pageConfig, ErrorRenderer.ErrorType errorType, int responseStatus, String message, @Nullable Throwable ex, boolean isPart, boolean isStartupFailure) throws Exception
    {
        ErrorRenderer renderer = ExceptionUtil.getErrorRenderer(responseStatus, message, ex, context.getRequest(), isPart, isStartupFailure);
        renderer.setErrorType(errorType);
        HttpView<?> errorView = PageConfig.Template.App.getTemplate(context, new ErrorView(renderer), pageConfig);
        if (null != errorView)
        {
            addDependenciesAndRender(responseStatus, pageConfig, errorView, ex, context.getRequest(), context.getResponse());
        }
    }

    private static void addDependenciesAndRender(int responseStatus, PageConfig pageConfig, HttpView<?> errorView, @Nullable Throwable ex, HttpServletRequest request, HttpServletResponse response) throws Exception
    {
        if (null == errorView)
        {
            LOG.error("Failed to create errorView in response to exception", ex);
            return;
        }
        pageConfig.addClientDependencies(errorView.getClientDependencies());

        var title = responseStatus + ": " + ErrorView.ERROR_PAGE_TITLE;
        if (null != ex)
        {
            if (null != ex.getMessage())
            {
                title += " -- " + ex.getMessage();
            }
            else
            {
                title += " -- " + ex;
            }
        }
        pageConfig.setTitle(title, false);
        response.setStatus(responseStatus);
        errorView.getView().render(errorView.getModel(), request, response);
    }

    // Temporary redirect. "Unsafe" in the sense that the URL is not checked against the admin-configured allow list.
    // Callers are responsible for ensuring any external redirect is safe.
    public static void unsafeRedirect(HttpServletResponse response, String url)
    {
        unsafeRedirect(response, url, HttpServletResponse.SC_MOVED_TEMPORARILY);
    }

    // Pass in HTTP status code to designate temporary vs. permanent redirect
    public static void unsafeRedirect(HttpServletResponse response, String url, int httpStatusCode)
    {
        response.setStatus(httpStatusCode);
        response.setDateHeader("Expires", 0);
        response.setHeader("Location", response.encodeRedirectURL(url));
        response.setContentType("text/html; charset=UTF-8");

        // backup strategy!
        try
        {
            if (response.isCommitted())
            {
                PrintWriter out = response.getWriter();
                out.println("\"'>--></script><script type=\"text/javascript\" nonce=\"" + PageFlowUtil.filter(HttpView.currentPageConfig().getScriptNonce()) + "\">");
                out.println("window.location = " + PageFlowUtil.jsString(url) + ";");
                out.println("</script>");
            }
        }
        catch (IOException x)
        {
            LOG.error("unsafeRedirect", x);
        }
    }

    public enum ExceptionInfo
    {
        ResolveURL,     // suggestion for where to fix this e.g. sourceQuery.view
        ResolveText,    // text to go with the ResolveURL
        HelpURL,
        DialectSQL,
        LabkeySQL,
        QueryName,
        QuerySchema,
        SkipMothershipLogging,
        ExtraMessage
    }


    private final static WeakHashMap<Throwable, HashMap<Enum<?>, String>> _exceptionDecorations = new WeakHashMap<>();
    
    public static boolean decorateException(Throwable t, Enum<?> key, String value, boolean overwrite)
    {
        t = unwrapException(t);
        synchronized (_exceptionDecorations)
        {
            HashMap<Enum<?>, String> m = _exceptionDecorations.computeIfAbsent(t, _ -> new HashMap<>());
            if (overwrite || !m.containsKey(key))
            {
                LOG.debug("add decoration to {}@{} {}={}", t.getClass(), System.identityHashCode(t), key, value);
                m.put(key,value);
                return true;
            }
        }
        return false;
    }


    @NotNull
    public static Map<Enum<?>, String> getExceptionDecorations(Throwable start)
    {
        HashMap<Enum<?>, String> collect = new HashMap<>();
        LinkedList<Throwable> list = new LinkedList<>();

        Throwable next = unwrapException(start);
        while (null != next)
        {
            list.addFirst(next);
            next = getCause(next);
        }

        synchronized (_exceptionDecorations)
        {
            for (Throwable th : list)
            {
                HashMap<Enum<?>, String> m = _exceptionDecorations.get(th);
                if (null != m)
                    collect.putAll(m);
            }
        }
        return collect;
    }


    @Nullable
    public static String getExceptionDecoration(Throwable t, Enum<?> e)
    {
        // could optimize...
        return getExceptionDecorations(t).get(e);
    }


    @NotNull
    public static String getExtendedMessage(Throwable t)
    {
        StringBuilder sb = new StringBuilder(t.toString());
        for (Map.Entry<Enum<?>, String> e : getExceptionDecorations(t).entrySet())
            sb.append("\n").append(e.getKey()).append("=").append(e.getValue());
        return sb.toString();
    }


    @Nullable
    public static Throwable getCause(Throwable t)
    {
        Throwable cause = switch (t)
        {
            case RuntimeSQLException runtimeSQLException -> runtimeSQLException.getSQLException();
            case ServletException servletException -> servletException.getRootCause();
            case BatchUpdateException throwables -> throwables.getNextException();
            case null, default -> t.getCause();
        };
        return cause==t ? null : cause;
    }


    static class ExceptionResponse
    {
        ActionURL redirect;
        MockServletResponse response;
        String body;
    }

    public static class TestCase extends Assert
    {
        ExceptionResponse handleIt(final User user, Exception ex)
        {
            return handleIt(user, ex, null);
        }

        ExceptionResponse handleIt(final User user, Exception ex, @Nullable IllegalStateException parameterFailure)
        {
            final MockServletResponse res = new MockServletResponse();
            InvocationHandler h = (_, method, objects) -> {
                // still calls in 'headers' for validation
                res.addHeader(method.getDeclaringClass().getSimpleName() + "." + method.getName(), objects.length==0 ? "" : objects.length==1 ? String.valueOf(objects[0]) : Arrays.toString(objects));
                return null;
            };
            SearchService dummySearch = (SearchService) Proxy.newProxyInstance(this.getClass().getClassLoader(), new Class[]{SearchService.class}, h);
            Logger dummyLog = new SimpleLogger("mock logger", Level.ALL, false, false, false, false, "", null, new PropertiesUtil(PropertiesUtil.getSystemProperties()), null)
            {
                @Override
                public void logMessage(String fqcn, Level level, Marker marker, Message message, Throwable throwable)
                {
                    if (level.isMoreSpecificThan(Level.ERROR))
                        res.addHeader("Logger.error", message.getFormattedMessage());
                }
            };
            HttpServletRequestWrapper req = new HttpServletRequestWrapper(TestContext.get().getRequest())
            {
                @Override
                public Principal getUserPrincipal()
                {
                    return user;
                }

                @Override
                public String getMethod()
                {
                    return "GET";
                }

                @Override
                public Map<String, String[]> getParameterMap()
                {
                    if (parameterFailure != null)
                        throw parameterFailure;
                    return super.getParameterMap();
                }
            };
            ExceptionUtil.decorateException(ex, ExceptionInfo.SkipMothershipLogging, "true", true);
            if (parameterFailure != null)
                ExceptionUtil.decorateException(parameterFailure, ExceptionInfo.SkipMothershipLogging, "true", true);
            ActionURL url = ExceptionUtil.handleException(req, res, ex, null, false, dummySearch, dummyLog, null, null);
            ExceptionResponse ret = new ExceptionResponse();
            ret.redirect = url;
            ret.response = res;
            ret.body = res.getBodyAsText();
            return ret;
        }


        @Test
        public void testUnauthorized()
        {
            User guest = UserManager.getGuestUser();
            User me = TestContext.get().getUser();
            ExceptionResponse answer;

            // Guest Unauthorized
            answer = handleIt(guest, new UnauthorizedException("Not on my watch"));
            assertNotNull("expect return url for login redirect", answer.redirect);
            assertEquals(0, answer.response.status);  // status not set

            // Non-Guest Unauthorized
            answer = handleIt(me, new UnauthorizedException("Not on my watch"));
            assertNull(answer.redirect);
            assertEquals(HttpServletResponse.SC_FORBIDDEN, answer.response.status);

            // Guest Basic Unauthorized
            answer = handleIt(guest, new RequestBasicAuthException());
            assertNull("BasicAuth should not redirect", answer.redirect);
            assertEquals(HttpServletResponse.SC_UNAUTHORIZED, answer.response.status);
            assertTrue(answer.response.headers.containsKey("WWW-Authenticate"));

            // Non-Guest Basic Unauthorized
            answer = handleIt(me, new RequestBasicAuthException());
            assertNull("BasicAuth should not redirect", answer.redirect);
            assertEquals(HttpServletResponse.SC_FORBIDDEN, answer.response.status);
            assertFalse(answer.response.headers.containsKey("WWW-Authenticate"));

            // Guest CSRF
            answer = handleIt(guest, new CSRFException(TestContext.get().getRequest()));
            assertNull(answer.redirect);
            assertEquals(HttpServletResponse.SC_UNAUTHORIZED, answer.response.status);

            // Non-Guest CSRF
            answer = handleIt(me, new CSRFException(TestContext.get().getRequest()));
            assertNull(answer.redirect);
            assertEquals(HttpServletResponse.SC_UNAUTHORIZED, answer.response.status);
        }

        @Test
        public void testRedirect()
        {
            User guest = UserManager.getGuestUser();
            ExceptionResponse answer;

            ActionURL url = new ActionURL("controller", "action", JunitUtil.getTestContainer());
            answer = handleIt(guest, new RedirectException(url));
            assertNull(answer.redirect);
            assertEquals(HttpServletResponse.SC_MOVED_TEMPORARILY, answer.response.status);
            assertTrue(answer.response.headers.containsKey("Location"));
        }

        @Test
        public void testNotFound()
        {
            User guest = UserManager.getGuestUser();
            ExceptionResponse answer;

            answer = handleIt(guest, new NotFoundException("Not here"));
            assertNull("not found does not redirect", answer.redirect);
            assertEquals(HttpServletResponse.SC_NOT_FOUND, answer.response.status);
            assertTrue(answer.body.contains("Not here"));

            // simulate a search result not found
            HttpServletRequest req = TestContext.get().getRequest();
            ActionURL orig = new ActionURL("controller", "action", JunitUtil.getTestContainer());
            orig.addParameter(ActionURL.Param._docid, "fred");
            req.setAttribute(ViewServlet.ORIGINAL_URL_URLHELPER, orig);

            answer = handleIt(guest, new NotFoundException("Not here"));
            assertNull("not found does not redirect", answer.redirect);
            assertEquals(HttpServletResponse.SC_NOT_FOUND, answer.response.status);
            assertTrue(answer.body.contains("Not here"));
            assertTrue(answer.response.headers.containsKey("SearchService.notFound"));
        }

        @Test
        public void testInvalidParameters()
        {
            User guest = UserManager.getGuestUser();
            InvalidParameterException ipe = new InvalidParameterException("Invalid chunk ignored");
            ExceptionResponse answer;

            answer = handleIt(guest, ipe, ipe);
            assertEquals(HttpServletResponse.SC_BAD_REQUEST, answer.response.status);
            assertFalse(answer.response.headers.containsKey("Logger.error"));

            // Rendering the 404 page would read the unparseable parameters
            answer = handleIt(guest, new NotFoundException("Not here"), ipe);
            assertEquals(HttpServletResponse.SC_BAD_REQUEST, answer.response.status);
            assertFalse(answer.response.headers.containsKey("Logger.error"));

            answer = handleIt(guest, new NotFoundException("Not here"), new InvalidParameterException("Too big", HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE));
            assertEquals(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE, answer.response.status);

            assertTrue(isIgnorable(new InvalidParameterException("Character decoding failed")));
            assertTrue(isIgnorable(new InvalidParameterException("Character decoding failed", new CharConversionException("isHexDigit"))));

            // Tomcat wraps every multipart failure the same way; these causes are the client's
            answer = handleIt(guest, new NotFoundException("Not here"), new InvalidParameterException(new IOFileUploadException("Processing failed", new MultipartStream.MalformedStreamException("Stream ended unexpectedly"))));
            assertEquals(HttpServletResponse.SC_BAD_REQUEST, answer.response.status);
            assertFalse(answer.response.headers.containsKey("Logger.error"));
            assertTrue(isIgnorable(new InvalidParameterException(new org.apache.coyote.BadRequestException("Connection reset"))));

            // Thrown directly, the upload failure looks like a client abort but still needs a response
            InvalidParameterException truncated = new InvalidParameterException(new IOFileUploadException("Processing failed", new MultipartStream.MalformedStreamException("Stream ended unexpectedly")));
            answer = handleIt(guest, truncated, truncated);
            assertEquals(HttpServletResponse.SC_BAD_REQUEST, answer.response.status);

            InvalidParameterException noBoundary = new InvalidParameterException(new FileUploadException("the request was rejected because no multipart boundary was found"));
            answer = handleIt(guest, noBoundary, noBoundary);
            assertEquals(HttpServletResponse.SC_BAD_REQUEST, answer.response.status);
            assertFalse(answer.response.headers.containsKey("Logger.error"));

            IllegalStateException tooLarge = new IllegalStateException(StringManager.getManager("org.apache.catalina.connector").getString("coyoteRequest.maxPostSizeExceeded"));
            answer = handleIt(guest, tooLarge, tooLarge);
            assertEquals(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE, answer.response.status);
            assertFalse(answer.response.headers.containsKey("Logger.error"));
            assertTrue(isIgnorable(tooLarge));
        }

        @Test
        public void testUnconvertibleParameterValue()
        {
            User guest = UserManager.getGuestUser();
            String message = "Could not convert value 'abc' (String) for Integer field 'userId'";
            class ParameterException extends SQLGenerationException implements SkipMothershipLogging
            {
                ParameterException() { super(message); }
            }
            SQLGenerationException parameterException = new ParameterException();

            for (Exception ex : List.of(new UncategorizedSQLException("ExecutingSelector", null, parameterException), new RuntimeSQLException(parameterException)))
            {
                ExceptionResponse answer = handleIt(guest, ex);
                assertEquals(HttpServletResponse.SC_BAD_REQUEST, answer.response.status);
                assertFalse(answer.response.headers.containsKey("Logger.error"));
                assertTrue(answer.body.contains("Could not convert value"));
            }

            // A bad filter value that got past SimpleFilter came from saved config or code, so it stays a server error
            ExceptionResponse answer = handleIt(guest, new RuntimeSQLException(new SQLGenerationException(message)));
            assertEquals(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, answer.response.status);
        }

        @Test
        public void testServerSideParameterFailures()
        {
            User guest = UserManager.getGuestUser();
            ExceptionResponse answer;

            // Tomcat reports a bad upload temp dir or a full disk as an InvalidParameterException too
            InvalidParameterException badTempDir = new InvalidParameterException(new IOException("The temporary upload location is not valid"));
            answer = handleIt(guest, new NotFoundException("Not here"), badTempDir);
            assertEquals(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, answer.response.status);
            assertTrue(answer.response.headers.containsKey("Logger.error"));

            InvalidParameterException diskFull = new InvalidParameterException(new IOFileUploadException("Processing failed", new IOException("No space left on device")));
            answer = handleIt(guest, diskFull, diskFull);
            assertEquals(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, answer.response.status);
            assertTrue(answer.response.headers.containsKey("Logger.error"));

            // A plain IllegalStateException, e.g., no multipart config, must not escape the error handler
            answer = handleIt(guest, new NotFoundException("Not here"), new IllegalStateException("Unable to process parts as no multi-part configuration has been provided"));
            assertEquals(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, answer.response.status);
            assertTrue(answer.response.headers.containsKey("Logger.error"));

            assertFalse(isIgnorable(new InvalidParameterException(new IOException("No space left on device"))));
            assertFalse(isClientRequestFailure(new MultipartException("Failed to parse multipart servlet request", new IOException("The temporary upload location is not valid"))));
            assertTrue(isClientRequestFailure(new MaxUploadSizeExceededException(1024)));
        }

        @Test
        public void testServerError()
        {
            User me = TestContext.get().getUser();
            ExceptionResponse answer;

            answer = handleIt(me, new NullPointerException());
            assertEquals(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, answer.response.status);
            assertTrue(answer.response.headers.containsKey("Logger.error"));
        }

        @Test
        public void testCancelledQuery() throws Exception
        {
            User me = TestContext.get().getUser();

            // A statement cancelled or a wait interrupted by something other than the server is still an error
            RequestTestUtil.runOnRequestThread(() -> RequestTestUtil.doRequest(null, () -> {
                assertFalse(isIgnorable(cancelledQuery()));
                assertFalse(isIgnorable(interruptedLock()));
                ExceptionResponse answer = handleIt(me, cancelledQuery());
                assertEquals(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, answer.response.status);
                assertTrue(answer.response.headers.containsKey("Logger.error"));
                assertEquals(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, writeApiError(cancelledQuery()).status());
            }));

            // The client is still waiting on a timed-out request, so it gets an error, but nothing's logged
            RequestTestUtil.runOnRequestThread(() -> RequestTestUtil.doRequest(RequestCancellation.Source.TIMEOUT, () -> {
                assertTrue(isIgnorable(cancelledQuery()));
                assertTrue(isRequestTimeout(cancelledQuery()));
                assertTrue(isRequestTimeout(new AbortedRequestException("test")));
                assertTrue(isRequestTimeout(new RuntimeException(new AbortedRequestException("test"))));
                assertTrue(isRequestTimeout(interruptedLock()));

                for (Exception ex : List.of(cancelledQuery(), interruptedLock(), new AbortedRequestException("test")))
                {
                    ExceptionResponse answer = handleIt(me, ex);
                    assertEquals(HttpServletResponse.SC_SERVICE_UNAVAILABLE, answer.response.status);
                    assertFalse(answer.response.headers.containsKey("Logger.error"));

                    // API actions write their own errors
                    ApiError apiError = writeApiError(ex);
                    assertEquals(HttpServletResponse.SC_SERVICE_UNAVAILABLE, apiError.status());
                    assertTrue(apiError.body(), apiError.body().contains(REQUEST_TIMEOUT_MESSAGE));
                }
            }));

            // Nobody's waiting on a disconnected client
            for (RequestCancellation.Source source : List.of(RequestCancellation.Source.CLIENT_DISCONNECT, RequestCancellation.Source.WS_CLOSE))
            {
                RequestTestUtil.runOnRequestThread(() -> RequestTestUtil.doRequest(source, () -> {
                    assertTrue(isIgnorable(cancelledQuery()));
                    assertTrue(isIgnorable(interruptedLock()));
                    assertFalse(isRequestTimeout(cancelledQuery()));
                    assertFalse(isRequestTimeout(interruptedLock()));
                    assertFalse(isRequestTimeout(new AbortedRequestException("test")));

                    for (Exception ex : List.of(cancelledQuery(), interruptedLock(), new AbortedRequestException("test")))
                    {
                        ExceptionResponse answer = handleIt(me, ex);
                        assertEquals(0, answer.response.status);
                        assertFalse(answer.response.headers.containsKey("Logger.error"));
                    }
                }));
            }
        }

        private static DeadlockPreventingException interruptedLock()
        {
            return new DeadlockPreventingException("Failed to acquire lock", new InterruptedException());
        }

        private record ApiError(int status, String body) {}

        private static ApiError writeApiError(Exception ex)
        {
            try
            {
                MockHttpServletResponse response = new MockHttpServletResponse();
                new ApiJsonWriter(response).writeResponse(ex);
                return new ApiError(response.getStatus(), response.getContentAsString());
            }
            catch (IOException e)
            {
                throw new RuntimeException(e);
            }
        }

        private static RuntimeSQLException cancelledQuery()
        {
            return new RuntimeSQLException(new SQLException("ERROR: canceling statement due to user request", "57014"));
        }

        @Test
        public void testSecurityHeaderRetention()
        {
            final User user = UserManager.getGuestUser();
            final MockServletResponse res = new MockServletResponse();
            res.setHeader(ContentSecurityPolicyFilter.ContentSecurityPolicyType.Report.getHeaderName(), "default-src 'self'");
            res.setHeader(AuthFilter.STRICT_TRANSPORT_SECURITY_HEADER_NAME, "max-age=31536000");
            final String contentHeader = "Content-Disposition";
            res.setHeader(contentHeader, "attachment");
            ResponseHelper.setPublicStatic(res, Duration.ofDays(1));

            HttpServletRequestWrapper req = new HttpServletRequestWrapper(TestContext.get().getRequest())
            {
                @Override
                public Principal getUserPrincipal()
                {
                    return user;
                }

                @Override
                public String getMethod()
                {
                    return "GET";
                }
            };

            ExceptionUtil.handleException(req, res, new RuntimeException("Test Exception"), null, false);

            assertEquals("default-src 'self'", res.getHeader(ContentSecurityPolicyFilter.ContentSecurityPolicyType.Report.getHeaderName()));
            assertEquals("max-age=31536000", res.getHeader(AuthFilter.STRICT_TRANSPORT_SECURITY_HEADER_NAME));
            assertNull(res.getHeader(contentHeader));
            assertTrue(res.getHeader("Cache-Control"), res.getHeader("Cache-Control").contains("no-store"));
        }
    }

    /**
     * Mock response for testing purposes.
     */
    static class MockServletResponse implements HttpServletResponse
    {
        Map<String, String> headers = new TreeMap<>();
        int status = 0;
        String message = null;
        String redirect = null;
        String contentType = null;
        String characterEncoding = null;
        long contentLength = 0;
        ByteArrayOutputStream os = new ByteArrayOutputStream();
        Locale locale = null;
        PrintWriter printWriter = PrintWriters.getPrintWriter(os);


        ServletOutputStream servletOutputStream = new ServletOutputStream()
        {
            @Override
            public void write(int i)
            {
                os.write(i);
            }

            @Override
            public boolean isReady()
            {
                return true;
            }

            @Override
            public void setWriteListener(WriteListener writeListener)
            {
                throw new UnsupportedOperationException();
            }
        };


        @Override
        public void addCookie(Cookie cookie)
        {
        }

        @Override
        public boolean containsHeader(String s)
        {
            return headers.containsKey(s);
        }

        @Override
        public String encodeURL(String s)
        {
            throw new IllegalStateException();
        }

        @Override
        public String encodeRedirectURL(String s)
        {
            return s;
        }

        @Override
        public void sendError(int i, String s)
        {
            status = i;
            message = s;
        }

        @Override
        public void sendError(int i)
        {
            status = i;
        }

        @Override
        public void sendRedirect(String s)
        {
            redirect = s;
        }

        @Override
        public void sendRedirect(String s, int i, boolean b)
        {
            redirect = s;
        }

        @Override
        public void setDateHeader(String s, long l)
        {
            headers.put(s, DateUtil.toISO(l));
        }

        @Override
        public void addDateHeader(String s, long l)
        {
            headers.put(s, DateUtil.toISO(l));
        }

        @Override
        public void setHeader(String s, String s1)
        {
            headers.put(s,s1);
        }

        @Override
        public void addHeader(String s, String s1)
        {
            headers.put(s,s1);
        }

        @Override
        public void setIntHeader(String s, int i)
        {
            headers.put(s,String.valueOf(i));
        }

        @Override
        public void addIntHeader(String s, int i)
        {
            headers.put(s,String.valueOf(i));
        }

        @Override
        public void setStatus(int i)
        {
            status = i;
        }

        @Override
        public String getCharacterEncoding()
        {
            return characterEncoding;
        }

        @Override
        public String getContentType()
        {
            return contentType;
        }

        @Override
        public ServletOutputStream getOutputStream()
        {
            return servletOutputStream;
        }

        @Override
        public PrintWriter getWriter()
        {
            return printWriter;
        }

        @Override
        public void setCharacterEncoding(String s)
        {
            characterEncoding = s;
        }

        @Override
        public void setContentLength(int i)
        {
            contentLength = i;
        }

        @Override
        public void setContentLengthLong(long len)
        {
            contentLength = len;
        }

        @Override
        public void setContentType(String s)
        {
            contentType = s;
        }

        @Override
        public void setBufferSize(int i)
        {
        }

        @Override
        public int getBufferSize()
        {
            return 0;
        }

        @Override
        public void flushBuffer()
        {
        }

        @Override
        public void resetBuffer()
        {
            printWriter.flush();
            os.reset();
        }

        @Override
        public boolean isCommitted()
        {
            return false;
        }

        @Override
        public void reset()
        {
            resetBuffer();
            headers.clear();
            status = 0;
            message = null;
        }

        @Override
        public void setLocale(Locale locale)
        {
            this.locale = locale;
        }

        @Override
        public Locale getLocale()
        {
            return locale;
        }

        public String getBodyAsText()
        {
            printWriter.flush();
            return new String(os.toByteArray(), 0, os.size());
        }

        @Override
        public int getStatus()
        {
            return status;
        }

        @Override
        public String getHeader(String s)
        {
            return headers.get(s);
        }

        @Override
        public Collection<String> getHeaders(String s)
        {
            String value = headers.get(s);
            return null == value ? List.of() : List.of(value);
        }

        @Override
        public Collection<String> getHeaderNames()
        {
            return headers.keySet();
        }
    }
}
