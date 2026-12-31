/*
 * Copyright (c) 2017-2026 LabKey Corporation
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
package org.labkey.api;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterRegistration;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletRegistration;
import org.apache.catalina.filters.CorsFilter;
import org.jetbrains.annotations.NotNull;
import org.json.JSONObject;
import org.labkey.api.action.ApiQueryResponse;
import org.labkey.api.action.ApiResponseWriter;
import org.labkey.api.action.ApiXmlWriter;
import org.labkey.api.action.BaseViewAction;
import org.labkey.api.action.ConcurrencyLimiter;
import org.labkey.api.action.SpringActionController;
import org.labkey.api.admin.SubfolderWriter;
import org.labkey.api.assay.AssayResultsFileWriter;
import org.labkey.api.assay.ReplacedRunFilter;
import org.labkey.api.assay.sample.MaterialInputRoleComparator;
import org.labkey.api.assay.transform.PreparedTransform;
import org.labkey.api.attachments.AttachmentService;
import org.labkey.api.attachments.ImageServlet;
import org.labkey.api.attachments.LookAndFeelResourceType;
import org.labkey.api.audit.AuditLogService;
import org.labkey.api.audit.provider.SystemUpgradeAuditProvider;
import org.labkey.api.audit.query.AbstractAuditDomainKind;
import org.labkey.api.cache.BlockingCache;
import org.labkey.api.cache.CacheManager;
import org.labkey.api.cache.ContainerKeySimpleCache;
import org.labkey.api.cache.NightlyRecalculatingSuppliers;
import org.labkey.api.cache.SimpleKeyMappingCache;
import org.labkey.api.cache.UserKeySimpleCache;
import org.labkey.api.collections.ArrayListMap;
import org.labkey.api.collections.BoundMap;
import org.labkey.api.collections.CaseInsensitiveHashMap;
import org.labkey.api.collections.CaseInsensitiveHashSet;
import org.labkey.api.collections.CaseInsensitiveMapWrapper;
import org.labkey.api.collections.CollectionUtils;
import org.labkey.api.collections.DeltaTrackingMap;
import org.labkey.api.collections.LabKeyCollectors;
import org.labkey.api.collections.OneBasedList;
import org.labkey.api.collections.Sampler;
import org.labkey.api.collections.Sets;
import org.labkey.api.collections.SwapQueue;
import org.labkey.api.compliance.ComplianceService;
import org.labkey.api.data.AbstractForeignKey;
import org.labkey.api.data.AbstractTableInfo;
import org.labkey.api.data.AccumulatingCommitTask;
import org.labkey.api.data.Aggregate;
import org.labkey.api.data.AsyncQueryRequest;
import org.labkey.api.data.BatchSize;
import org.labkey.api.data.BindingTestCase;
import org.labkey.api.data.BooleanFormat;
import org.labkey.api.data.BuilderObjectFactory;
import org.labkey.api.data.CacheReplayCommitTask;
import org.labkey.api.data.CacheableWriter;
import org.labkey.api.data.CompareType;
import org.labkey.api.data.ConnectionUsage;
import org.labkey.api.data.ContainerDisplayColumn;
import org.labkey.api.data.ContainerFilter;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.ConvertHelper;
import org.labkey.api.data.DatabaseCache;
import org.labkey.api.data.DbSchema;
import org.labkey.api.data.DbScope;
import org.labkey.api.data.DbSequenceManager;
import org.labkey.api.data.DisplayColumn;
import org.labkey.api.data.ExcelColumn;
import org.labkey.api.data.ExcelWriter;
import org.labkey.api.data.JsonTest;
import org.labkey.api.data.LabKeySQLFragment;
import org.labkey.api.data.MaterializedQueryHelper;
import org.labkey.api.data.MultiValuedRenderContext;
import org.labkey.api.data.NameGenerator;
import org.labkey.api.data.PropertyManager;
import org.labkey.api.data.RecordFactory;
import org.labkey.api.data.RequestCancellation;
import org.labkey.api.data.RepeatedCommitTaskMonitor;
import org.labkey.api.data.ResultSetImpl;
import org.labkey.api.data.ResultSetSelectorTestCase;
import org.labkey.api.data.RowLocks;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.SqlExecutingSelector;
import org.labkey.api.data.SqlScanner;
import org.labkey.api.data.SqlSelectorTestCase;
import org.labkey.api.data.StatementUtils;
import org.labkey.api.data.TSVMapWriter;
import org.labkey.api.data.TSVWriter;
import org.labkey.api.data.Table;
import org.labkey.api.data.TableSelectorTestCase;
import org.labkey.api.data.TempTableInClauseGenerator;
import org.labkey.api.data.TransactionFilter;
import org.labkey.api.data.WorkbookContainerType;
import org.labkey.api.data.dialect.JdbcMetaDataTest;
import org.labkey.api.data.dialect.ParameterSubstitutionTest;
import org.labkey.api.data.dialect.PostgresSnapshot;
import org.labkey.api.data.dialect.SqlDialect;
import org.labkey.api.data.dialect.StandardDialectStringHandler;
import org.labkey.api.data.queryprofiler.Query;
import org.labkey.api.data.queryprofiler.QueryCounter;
import org.labkey.api.data.queryprofiler.QueryProfiler;
import org.labkey.api.dataiterator.CachingDataIterator;
import org.labkey.api.dataiterator.DataIteratorStreamTestCase;
import org.labkey.api.dataiterator.DataIteratorUtil;
import org.labkey.api.dataiterator.DiskCachingDataIterator;
import org.labkey.api.dataiterator.ExistingRecordDataIterator;
import org.labkey.api.dataiterator.GenerateUniqueDataIterator;
import org.labkey.api.dataiterator.LookAheadDataIterator;
import org.labkey.api.dataiterator.MatchMakerDataIterator;
import org.labkey.api.dataiterator.QueryDataIteratorBuilder;
import org.labkey.api.dataiterator.RemoveDuplicatesDataIterator;
import org.labkey.api.dataiterator.ResultSetDataIterator;
import org.labkey.api.dataiterator.SimpleTranslator;
import org.labkey.api.dataiterator.StatementDataIterator;
import org.labkey.api.exp.PropertyType;
import org.labkey.api.exp.api.ExperimentJSONConverter;
import org.labkey.api.exp.property.DomainTemplateGroup;
import org.labkey.api.files.FileSystemWatcherImpl;
import org.labkey.api.iterator.MarkableIterator;
import org.labkey.api.jsp.RecompilingJspClassLoader;
import org.labkey.api.mbean.LabKeyManagement;
import org.labkey.api.mbean.OperationsMXBean;
import org.labkey.api.mcp.AbstractAgentAction;
import org.labkey.api.mcp.McpService;
import org.labkey.api.module.CodeOnlyModule;
import org.labkey.api.module.FolderTypeManager;
import org.labkey.api.module.JavaVersion;
import org.labkey.api.module.ModuleArchiveTestCase;
import org.labkey.api.module.ModuleContext;
import org.labkey.api.module.ModuleDependencySorter;
import org.labkey.api.module.ModuleHtmlView;
import org.labkey.api.module.ModuleHtmlViewDefinition;
import org.labkey.api.module.ModuleLoader;
import org.labkey.api.module.ModuleLoader.StartupPropertyStartupListener;
import org.labkey.api.module.ModuleXml;
import org.labkey.api.query.AbstractQueryUpdateService;
import org.labkey.api.query.AliasManager;
import org.labkey.api.query.DetailsURL;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.QueryView;
import org.labkey.api.query.SchemaKey;
import org.labkey.api.query.SimpleQueryUpdateService;
import org.labkey.api.reader.ExcelFactory;
import org.labkey.api.reader.ExcelLoader;
import org.labkey.api.reader.JSONDataLoader;
import org.labkey.api.reader.MapLoader;
import org.labkey.api.reader.StrictBoundedReader;
import org.labkey.api.reader.TabLoader;
import org.labkey.api.reports.ExternalScriptEngine;
import org.labkey.api.reports.model.ViewCategoryManager;
import org.labkey.api.reports.report.ReportType;
import org.labkey.api.reports.report.r.RReport;
import org.labkey.api.search.SearchHitNormalizeHrefTestCase;
import org.labkey.api.search.SearchScope;
import org.labkey.api.security.ApiKeyCacheTest;
import org.labkey.api.security.ApiKeyManager;
import org.labkey.api.security.ApiKeyManager.ApiKeyMaintenanceTask;
import org.labkey.api.security.AuthenticationConfiguration;
import org.labkey.api.security.AuthenticationLogoType;
import org.labkey.api.security.AuthenticationManager;
import org.labkey.api.security.AvatarType;
import org.labkey.api.security.Encryption;
import org.labkey.api.security.EntropyPasswordValidator;
import org.labkey.api.security.GroupManager;
import org.labkey.api.security.LimitedUser;
import org.labkey.api.security.LoginFailureLogger;
import org.labkey.api.security.NestedGroupsTest;
import org.labkey.api.security.RoleSet;
import org.labkey.api.security.SecurityManager;
import org.labkey.api.security.UserManager;
import org.labkey.api.security.ValidEmail;
import org.labkey.api.security.impersonation.ImpersonationTestCase;
import org.labkey.api.settings.AppProps;
import org.labkey.api.settings.AppPropsTestCase;
import org.labkey.api.settings.BaseServerProperties;
import org.labkey.api.settings.LookAndFeelFolderPropertiesTest;
import org.labkey.api.settings.LookAndFeelProperties;
import org.labkey.api.settings.OptionalFeatureFlag;
import org.labkey.api.settings.OptionalFeatureService;
import org.labkey.api.settings.OptionalFeatureService.FeatureType;
import org.labkey.api.settings.WriteableLookAndFeelProperties;
import org.labkey.api.usageMetrics.CountDistribution;
import org.labkey.api.usageMetrics.UsageMetrics;
import org.labkey.api.util.ChecksumUtil;
import org.labkey.api.util.Compress;
import org.labkey.api.util.ContextListener;
import org.labkey.api.util.CspCommentScanner;
import org.labkey.api.util.DateUtil;
import org.labkey.api.util.DebugInfoDumper;
import org.labkey.api.util.DomTestCase;
import org.labkey.api.util.ExceptionUtil;
import org.labkey.api.util.ExtUtil;
import org.labkey.api.util.FileStream;
import org.labkey.api.util.FileType;
import org.labkey.api.util.FileUtil;
import org.labkey.api.util.Formats;
import org.labkey.api.util.GUID;
import org.labkey.api.util.HelpTopic;
import org.labkey.api.util.HtmlStringBuilder;
import org.labkey.api.util.IntegerUtils;
import org.labkey.api.util.JSoupUtil;
import org.labkey.api.util.JobRunner;
import org.labkey.api.util.JsonUtil;
import org.labkey.api.util.JspTestCase;
import org.labkey.api.util.MailHelper;
import org.labkey.api.util.MailMetrics;
import org.labkey.api.util.MemTracker;
import org.labkey.api.util.MimeMap;
import org.labkey.api.util.MothershipReport;
import org.labkey.api.util.NumberUtilsLabKey;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.Pair;
import org.labkey.api.util.Path;
import org.labkey.api.util.RateLimiter;
import org.labkey.api.util.ResponseHelper;
import org.labkey.api.util.SessionHelper;
import org.labkey.api.util.SmtpTransportProvider;
import org.labkey.api.util.StringExpressionFactory;
import org.labkey.api.util.StringUtilsLabKey;
import org.labkey.api.util.SvgUtil;
import org.labkey.api.util.SystemMaintenance;
import org.labkey.api.util.SystemMaintenanceStartupListener;
import org.labkey.api.util.TracedOperation;
import org.labkey.api.util.URIUtil;
import org.labkey.api.util.URLHelper;
import org.labkey.api.util.ValueUtil;
import org.labkey.api.util.VersionNumber;
import org.labkey.api.util.XmlBeansUtil;
import org.labkey.api.util.emailTemplate.EmailTemplate;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.FileServlet;
import org.labkey.api.view.FileServletTestCase;
import org.labkey.api.view.JspTemplate;
import org.labkey.api.view.LabKeyKaptchaServlet;
import org.labkey.api.view.Portal;
import org.labkey.api.view.RedirectorServlet;
import org.labkey.api.view.ViewContext;
import org.labkey.api.view.ViewServlet;
import org.labkey.api.view.ViewServletTestCase;
import org.labkey.api.view.WebPartFactory;
import org.labkey.api.view.template.PageConfig;
import org.labkey.api.webdav.WebdavResolverImpl;
import org.labkey.api.websocket.SameOriginEndpoint;
import org.labkey.api.wiki.WikiRendererType;
import org.labkey.api.writer.ContainerUser;
import org.labkey.filters.ContentSecurityPolicyFilter;

import javax.management.StandardMBean;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import static java.util.EnumSet.allOf;
import static org.labkey.api.settings.LookAndFeelProperties.Properties.applicationMenuDisplayMode;
import static org.labkey.api.settings.SiteSettingsProperties.allowApiKeys;
import static org.labkey.api.settings.SiteSettingsProperties.allowSessionKeys;
import static org.labkey.api.settings.SiteSettingsProperties.apiKeyExpirationSeconds;

/**
 * {@link org.labkey.api.module.Module} implementation for the API module itself, registering some of the basic
 * resource types within LabKey Server.
 */
public class ApiModule extends CodeOnlyModule
{
    private static final String CORS_PREFIX = "cors.";
    private static final String CORS_FILTER_NAME = "CorsFilter";

    @Override
    protected void init()
    {
        ModuleLoader.getInstance().registerResourcePrefix("/org/labkey/vfs", this);
        // In init() so module upgrade code also sees configured sizes
        BatchSize.populate();
        AttachmentService.get().registerAttachmentParentType(ReportType.get());
        AttachmentService.get().registerAttachmentParentType(LookAndFeelResourceType.get());
        AttachmentService.get().registerAttachmentParentType(AuthenticationLogoType.get());
        AttachmentService.get().registerAttachmentParentType(AvatarType.get());

        PropertyManager.registerEncryptionMigrationHandler();
        AuthenticationManager.registerEncryptionMigrationHandler();
        MailHelper.registerProvider(new SmtpTransportProvider());

        LabKeyManagement.register(new StandardMBean(new OperationsMXBeanImpl(), OperationsMXBean.class, true), "Operations");

        OptionalFeatureService.get().addFeatureFlag(new OptionalFeatureFlag(FileStream.STAGE_FILE_TRANSFERS,
            "Stage file uploads and downloads to temporary local file",
            "When using a non-local file system, using a specific API that requires a locally staged copy of the file as the source can sometimes be significantly faster than streaming the file directly to/from storage",
            false, false, FeatureType.Optional));
        OptionalFeatureService.get().addFeatureFlag(new OptionalFeatureFlag(MothershipReport.FEATURE_FLAG_EXTENDED_METRICS,
            "Send extended metrics information to LabKey",
            "Send additional usage information to https://www.labkey.org along with standard usage metrics. This " +
            "information includes a list of unique, active users registered on the server. Providing this information " +
            "is not necessary in most cases. Clients with multi-server contracts and user-based pricing may be asked to " +
            "enable this feature to help comply with their licensing terms.",
            false,
            false,
            OptionalFeatureService.FeatureType.Optional
        ));
    }

    @NotNull
    @Override
    protected Collection<? extends WebPartFactory> createWebPartFactories()
    {
        return Collections.emptyList();
    }

    @Override
    protected void doStartup(ModuleContext moduleContext)
    {
        SystemMaintenance.addTask(new ApiKeyMaintenanceTask());
        SystemMaintenance.addTask(new NightlyRecalculatingSuppliers.RecalculationMaintenanceTask());
        AuthenticationManager.registerMetricsProvider();
        ContentSecurityPolicyFilter.registerMetricsProvider();
        MailHelper.init();
        MailMetrics.registerMetricsProvider();
        AuditLogService.get().registerAuditType(new SystemUpgradeAuditProvider());
        // Handle system maintenance startup properties as late as possible; we want all system maintenance tasks to be registered first
        ContextListener.addStartupListener(new SystemMaintenanceStartupListener());
        ContextListener.addStartupListener(new StartupPropertyStartupListener());
        ContextListener.addStartupListener(new SystemUpgradeAuditProvider.SystemUpgradeStartupListener());
    }

    @Override
    public void registerFilters(ServletContext servletCtx)
    {
        addCSPFilter(servletCtx, "csp.enforce", "enforce", "EnforceContentSecurityPolicyFilter");
        addCSPFilter(servletCtx, "csp.report", "report", "ReportContentSecurityPolicyFilter");

        addCorsFilter(servletCtx);
    }

    private void addCorsFilter(ServletContext servletCtx)
    {
        String allowedOrigins = servletCtx.getInitParameter(CORS_PREFIX + "allowedOrigins");
        String allowedMethods = servletCtx.getInitParameter(CORS_PREFIX + "allowedMethods");
        String allowedHeaders = servletCtx.getInitParameter(CORS_PREFIX + "allowedHeaders");
        String exposedHeaders = servletCtx.getInitParameter(CORS_PREFIX + "exposedHeaders");
        String supportCredentials = servletCtx.getInitParameter(CORS_PREFIX + "supportCredentials");
        String preflightMaxAge = servletCtx.getInitParameter(CORS_PREFIX + "preflightMaxAge");
        String requestDecorate = servletCtx.getInitParameter(CORS_PREFIX + "requestDecorate");
        String urlPattern = servletCtx.getInitParameter(CORS_PREFIX + "urlPattern");

        if (allowedOrigins != null || allowedMethods != null || allowedHeaders != null ||
            exposedHeaders != null || supportCredentials != null || urlPattern != null ||
            requestDecorate != null || preflightMaxAge != null)
        {
            FilterRegistration registration = servletCtx.addFilter(CORS_FILTER_NAME, new CorsFilter());
            registration.addMappingForUrlPatterns(allOf(DispatcherType.class), false, urlPattern == null ? "/*" : urlPattern);
            Map<String, String> params = new HashMap<>();
            addParam(params, "cors.allowed.origins", allowedOrigins);
            addParam(params, "cors.allowed.methods", allowedMethods);
            addParam(params, "cors.allowed.headers", allowedHeaders);
            addParam(params, "cors.exposed.headers", exposedHeaders);
            addParam(params, "cors.support.credentials", supportCredentials);
            addParam(params, "cors.preflight.maxage", preflightMaxAge);
            addParam(params, "cors.request.decorate", requestDecorate);
            registration.setInitParameters(params);
        }
    }

    private void addParam(Map<String, String> params, String name, String value)
    {
        if (value != null)
        {
            params.put(name, value);
        }
    }

    private void addCSPFilter(ServletContext servletCtx, String parameterName, String disposition, String filterName)
    {
        String policy = servletCtx.getInitParameter(parameterName);
        if (null != policy)
        {
            FilterRegistration registration = servletCtx.addFilter(filterName, new ContentSecurityPolicyFilter());
            registration.addMappingForUrlPatterns(allOf(DispatcherType.class), false, "/*");
            registration.setInitParameters(Map.of("policy", policy, "disposition", disposition));
        }
    }

    @Override
    public void registerServlets(ServletContext servletCtx)
    {
        servletCtx.addListener(UserManager.SessionListener.class);

        ServletRegistration.Dynamic viewServletDynamic = servletCtx.addServlet("ViewServlet", new ViewServlet());
        viewServletDynamic.setLoadOnStartup(1);
        viewServletDynamic.setMultipartConfig(SpringActionController.getMultiPartConfigElement());
        viewServletDynamic.addMapping("*.view");
        viewServletDynamic.addMapping("*.api");
        viewServletDynamic.addMapping("*.post");

        servletCtx.addServlet("ImageServlet", new ImageServlet()).
                addMapping("*.image");

        ServletRegistration.Dynamic kaptchaDynamic = servletCtx.addServlet("Kaptcha", new LabKeyKaptchaServlet());
        kaptchaDynamic.setInitParameter("kaptcha.textproducer.char.length", "6");
        kaptchaDynamic.addMapping("/kaptcha.jpg");

        // File Servlet. Maps standard requests for files onto the filecontent module.
        // Requests like http://host/labkey/files/home/test.pdf become
        // http://host/labkey/filecontent/home/sendFile.view?fileName=test.pdf
        // see http://host/labkey/filecontent/home/begin.view for description of how to
        // set up a static web parallel to the labkey folder hierarchy
        // maps http://host/labkey/files/proj/dir/test.html to
        // http://host/labkey/filecontent/proj/dir/sendFile.view?file=test.html
        servletCtx.addServlet("FileServlet", new FileServlet()).
            addMapping("/files/*");

        String legacyContextPath = servletCtx.getInitParameter("legacyContextPath");
        if (legacyContextPath != null)
        {
            ServletRegistration.Dynamic redirectorDynamic = servletCtx.addServlet("RedirectorServlet", new RedirectorServlet(legacyContextPath));
            redirectorDynamic.addMapping(legacyContextPath + "/*");
            redirectorDynamic.setMultipartConfig(SpringActionController.getMultiPartConfigElement());
        }
    }

    @Override
    public @NotNull Set<Class<?>> getUnitTests()
    {
        return Set.of(
            AbstractAgentAction.TestCase.class,
            AbstractTableInfo.TestCase.class,
            Aggregate.TestCase.class,
            ApiResponseWriter.TestCase.class,
            ApiXmlWriter.TestCase.class,
            ArrayListMap.TestCase.class,
            AssayResultsFileWriter.TestCase.class,
            AuthenticationManager.ParsePositiveTest.class,
            AuthenticationManager.ReauthTokenTest.class,
            BaseServerProperties.TestCase.class,
            BaseViewAction.TestCase.class,
            BatchSize.TestCase.class,
            BooleanFormat.TestCase.class,
            BoundMap.TestCase.class,
            BuilderObjectFactory.TestCase.class,
            CacheManager.TestCase.class,
            CacheReplayCommitTask.TestCase.class,
            CacheableWriter.TestCase.class,
            CachingDataIterator.ScrollTestCase.class,
            CaseInsensitiveHashMap.TestCase.class,
            CaseInsensitiveHashSet.TestCase.class,
            CaseInsensitiveMapWrapper.TestCase.class,
            ChecksumUtil.TestCase.class,
            CollectionUtils.TestCase.class,
            Compress.TestCase.class,
            ConcurrencyLimiter.TestCase.class,
            Constants.TestCase.class,
            ConvertHelper.TestCase.class,
            CspCommentScanner.TestCase.class,
            DataIteratorStreamTestCase.class,
            DataIteratorUtil.TestCase.class,
            DatabaseCache.TestCase.class,
            DateUtil.TestCase.class,
            DbScope.DialectTestCase.class,
            DeltaTrackingMap.TestCase.class,
            DetailsURL.TestCase.class,
            DiskCachingDataIterator.DiskTestCase.class,
            EmailTemplate.TestCase.class,
            EntropyPasswordValidator.TestCase.class,
            ExcelFactory.ExcelFactoryTestCase.class,
            ExcelLoader.ExcelLoaderTestCase.class,
            ExcelWriter.TestCase.class,
            ExistingRecordDataIterator.TestCase.class,
            ExperimentJSONConverter.TestCase.class,
            ExternalScriptEngine.TestCase.class,
            ExtUtil.TestCase.class,
            FieldKey.TestCase.class,
            FileType.TestCase.class,
            FileUtil.TestCase.class,
            Formats.TestCase.class,
            GenerateUniqueDataIterator.TestCase.class,
            GUID.TestCase.class,
            HelpTopic.TestCase.class,
            HtmlStringBuilder.TestCase.class,
            ImpersonationTestCase.class,
            IntegerUtils.TestCase.class,
            JSONDataLoader.HeaderMatchTest.class,
            JSONDataLoader.MetadataTest.class,
            JSONDataLoader.RowTest.class,
            JSoupUtil.TestCase.class,
            JavaVersion.TestCase.class,
            JobRunner.TestCase.class,
            JsonTest.class,
            JsonUtil.TestCase.class,
            LabKeyKaptchaServlet.TestCase.class,
            LabKeySQLFragment.TestCase.class,
            LimitedUser.TestCase.class,
            LoginFailureLogger.TestCase.class,
            LookAheadDataIterator.TestCase.class,
            MailMetrics.TestCase.class,
            MarkableIterator.TestCase.class,
            MaterializedQueryHelper.TestCase.class,
            McpService.TestCase.class,
            MemTracker.TestCase.class,
            ModuleArchiveTestCase.class,
            ModuleContext.TestCase.class,
            ModuleDependencySorter.TestCase.class,
            ModuleHtmlViewDefinition.TestCase.class,
            ModuleLoader.TestCase.class,
            MultiValuedRenderContext.TestCase.class,
            NameGenerator.TestCase.class,
            NumberUtilsLabKey.TestCase.class,
            OneBasedList.TestCase.class,
            PageConfig.TestCase.class,
            PageFlowUtil.TestCase.class,
            Pair.TestCase.class,
            Path.TestCase.class,
            PropertyType.TestCase.class,
            Query.TestCase.class,
            QueryProfiler.TestCase.class,
            RateLimiter.TestCase.class,
            RReport.TestCase.class,
            RecompilingJspClassLoader.TestCase.class,
            RemoveDuplicatesDataIterator.DeDuplicateTestCase.class,
            RepeatedCommitTaskMonitor.TestCase.class,
            ReplacedRunFilter.TestCase.class,
            ResponseHelper.TestCase.class,
            Sets.TestCase.class,
            SQLFragment.UnitTestCase.class,
            SameOriginEndpoint.TestCase.class,
            Sampler.TestCase.class,
            SchemaKey.TestCase.class,
            SearchHitNormalizeHrefTestCase.class,
            SessionHelper.TestCase.class,
            SimpleFilter.BetweenClauseTestCase.class,
            SimpleFilter.ContainsOneOfTestCase.class,
            SimpleFilter.FilterTestCase.class,
            SimpleFilter.InClauseTestCase.class,
            SimpleFilter.SqlClauseTestCase.class,
            SimpleKeyMappingCache.TestCase.class,
            SpringActionController.TestCase.class,
            SqlExecutingSelector.TestCase.class,
            SqlDialect.ExecutionPlanTypeTestCase.class,
            SqlScanner.TestCase.class,
            StrictBoundedReader.TestCase.class,
            StringExpressionFactory.TestCase.class,
            StringUtilsLabKey.TestCase.class,
            SubfolderWriter.TestCase.class,
            SvgUtil.TestCase.class,
            SwapQueue.TestCase.class,
            SystemUpgradeAuditProvider.TestCase.class,
            TSVMapWriter.Tests.class,
            TSVWriter.TestCase.class,
            TabLoader.HeaderMatchTest.class,
            Table.IsSelectTestCase.class,
            Table.LogExceptionTestCase.class,
            TracedOperation.TestCase.class,
            URIUtil.TestCase.class,
            UsageMetrics.TestCase.class,
            ValidEmail.TestCase.class,
            ValueUtil.TestCase.class,
            VersionNumber.TestCase.class,
            ViewContext.TestCase.class,
            XmlBeansUtil.TestCase.class
        );
    }

    @Override
    public @NotNull Collection<Supplier<Class<?>>> getIntegrationTestFactories()
    {
        List<Supplier<Class<?>>> list = new ArrayList<>(super.getIntegrationTestFactories());
        list.add(new JspTestCase("/org/labkey/api/module/testSimpleModule.jsp"));
        list.add(new JspTestCase("/org/labkey/api/module/actionAndFormTest.jsp"));
        list.add(new JspTestCase("/org/labkey/vfs/vfsTestCase.jsp"));
        list.add(new JspTestCase("/org/labkey/api/view/ViewHeadersAndMetaTestCase.jsp"));
        return list;
    }

    @Override
    public @NotNull Set<Class<?>> getIntegrationTests()
    {
        return Set.of(
            AbstractAuditDomainKind.TestCase.class,
            AbstractForeignKey.TestCase.class,
            AbstractQueryUpdateService.TestCase.class,
            AccumulatingCommitTask.TestCase.class,
            ActionURL.TestCase.class,
            AliasManager.TestCase.class,
            ApiKeyCacheTest.class,
            ApiKeyManager.TestCase.class,
            ApiQueryResponse.TestCase.class,
            AppPropsTestCase.class,
            AsyncQueryRequest.TestCase.class,
            AuthenticationManager.VerifyCredentialTestCase.class,
            BindingTestCase.class,
            BlockingCache.BlockingCacheTest.class,
            CompareType.TestCase.class,
            ConnectionUsage.TestCase.class,
            ContainerDisplayColumn.TestCase.class,
            ContainerFilter.TestCase.class,
            ContainerKeySimpleCache.TestCase.class,
            ContainerManager.TestCase.class,
            ContentSecurityPolicyFilter.TestCase.class,
            CountDistribution.TestCase.class,
            DataIteratorUtil.TableMapTestCase.class,
            org.labkey.api.assay.transform.DataTransformService.ScriptLocationTestCase.class,
            DbSchema.DDLMethodsTestCase.class,
            DbSchema.SchemaCasingTestCase.class,
            DbSchema.TableSelectTestCase.class,
            DbSchema.TransactionTestCase.class,
            DbScope.GroupConcatTestCase.class,
            DbScope.SchemaNameTestCase.class,
            DbScope.PoolStatisticsTestCase.class,
            DbScope.TransactionTestCase.class,
            DbSequenceManager.TestCase.class,
            DebugInfoDumper.TestCase.class,
            DisplayColumn.TestCase.class,
            DomTestCase.class,
            DomainTemplateGroup.TestCase.class,
            Encryption.TestCase.class,
            ExcelColumn.TestCase.class,
            ExceptionUtil.TestCase.class,
            FileServletTestCase.class,
            FileSystemWatcherImpl.TestCase.class,
            FolderTypeManager.TestCase.class,
            GroupManager.TestCase.class,
            JdbcMetaDataTest.class,
            JspTemplate.TestCase.class,
            LabKeyCollectors.TestCase.class,
            LookAndFeelFolderPropertiesTest.class,
            MapLoader.MapLoaderTestCase.class,
            MatchMakerDataIterator.TestCase.class,
            MaterialInputRoleComparator.TestCase.class,
            MimeMap.TestCase.class,
            ModuleHtmlView.TestCase.class,
            ModuleXml.TestCase.class,
            NestedGroupsTest.class,
            ParameterSubstitutionTest.class,
            Portal.TestCase.class,
            PostgresSnapshot.TestCase.class,
            PreparedTransform.TestCase.class,
            PropertyManager.TestCase.class,
            QueryCounter.TestCase.class,
            QueryDataIteratorBuilder.TestCase.class,
            QueryProfiler.ColumnTestCase.class,
            QueryProfiler.ExecutionPlanUnavailableTestCase.class,
            QueryView.TestCase.class,
            RecordFactory.TestCase.class,
            RequestCancellation.TestCase.class,
            RepeatedCommitTaskMonitor.IntegrationTestCase.class,
            ResultSetDataIterator.TestCase.class,
            ResultSetImpl.TestCase.class,
            ResultSetSelectorTestCase.class,
            RoleSet.TestCase.class,
            RowLocks.TestCase.class,
            SearchScope.TestCase.class,
            SecurityManager.TestCase.class,
            SimpleQueryUpdateService.TestCase.class,
            SimpleTranslator.TranslateTestCase.class,
            SQLFragment.InClauseTestCase.class,
            SqlSelectorTestCase.class,
            StandardDialectStringHandler.TestCase.class,
            StatementDataIterator.TestCase.class,
            StatementUtils.TestCase.class,
            TabLoader.TabLoaderTestCase.class,
            Table.DataIteratorTestCase.class,
            Table.TestCase.class,
            TableSelectorTestCase.CoreTableSelectorTest.class,
            TempTableInClauseGenerator.TestCase.class,
            TransactionFilter.TestCase.class,
            URLHelper.TestCase.class,
            UserKeySimpleCache.TestCase.class,
            UserManager.TestCase.class,
            ViewCategoryManager.TestCase.class,
            ViewServletTestCase.class,
            WebdavResolverImpl.TestCase.class,
            WikiRendererType.TestCase.class,
            WorkbookContainerType.TestCase.class,
            WriteableLookAndFeelProperties.TestCase.class
        );
    }

    @Override
    public JSONObject getPageContextJson(ContainerUser context)
    {
        JSONObject json = new JSONObject(getDefaultPageContextJson(context.getContainer()));

        AuthenticationConfiguration.SSOAuthenticationConfiguration<?> config = AuthenticationManager.getAutoRedirectSSOAuthConfiguration();
        if (config != null)
            json.put("AutoRedirectSSOAuthConfiguration", config.getDescription());

        JSONObject complianceSettings = ComplianceService.get().getPageContextJson();
        if (complianceSettings != null)
            json.put("compliance", complianceSettings);

        LookAndFeelProperties properties = LookAndFeelProperties.getInstance(context.getContainer());
        json.put(applicationMenuDisplayMode.name(), properties.getApplicationMenuDisplayMode());
        json.put(allowApiKeys.name(), AppProps.getInstance().isAllowApiKeys());
        json.put(apiKeyExpirationSeconds.name(), AppProps.getInstance().getApiKeyExpirationSeconds());
        json.put(allowSessionKeys.name(), AppProps.getInstance().isAllowSessionKeys());

        json.put("moduleNames", ModuleLoader.getInstance().getModules().stream().map(module -> module.getName().toLowerCase()).toArray());
        return json;
    }

    @Override
    public void startBackgroundThreads()
    {
        Encryption.initEncryptionKeyTest();
    }
}
