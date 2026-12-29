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

package org.labkey.study;

import com.google.common.base.Suppliers;
import org.apache.commons.lang3.mutable.MutableInt;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.admin.FolderSerializationRegistry;
import org.labkey.api.admin.notification.NotificationService;
import org.labkey.api.admin.sitevalidation.SiteValidationService;
import org.labkey.api.attachments.AttachmentParentType;
import org.labkey.api.attachments.AttachmentService;
import org.labkey.api.audit.AuditLogService;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.DbSchema;
import org.labkey.api.data.DbSchemaType;
import org.labkey.api.data.PropertySchema;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SqlExecutor;
import org.labkey.api.data.SqlSelector;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TableSelector;
import org.labkey.api.data.dialect.SqlDialect;
import org.labkey.api.data.views.DataViewService;
import org.labkey.api.exp.LsidManager;
import org.labkey.api.exp.PropertyType;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.exp.property.PropertyService;
import org.labkey.api.message.digest.ReportAndDatasetChangeDigestProvider;
import org.labkey.api.migration.DatabaseMigrationService;
import org.labkey.api.migration.DefaultMigrationSchemaHandler;
import org.labkey.api.module.AdminLinkManager;
import org.labkey.api.module.DefaultFolderType;
import org.labkey.api.module.FolderTypeManager;
import org.labkey.api.module.Module;
import org.labkey.api.module.ModuleContext;
import org.labkey.api.module.ModuleLoader;
import org.labkey.api.module.SpringModule;
import org.labkey.api.pipeline.PipeRoot;
import org.labkey.api.pipeline.PipelineService;
import org.labkey.api.qc.DataStateManager;
import org.labkey.api.qc.export.DataStateImportExportHelper;
import org.labkey.api.query.DefaultSchema;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.QueryService;
import org.labkey.api.query.snapshot.QuerySnapshotService;
import org.labkey.api.reports.ReportContentEmailManager;
import org.labkey.api.reports.ReportService;
import org.labkey.api.reports.report.QueryReport;
import org.labkey.api.search.SearchService;
import org.labkey.api.security.SecurityManager;
import org.labkey.api.security.User;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.security.roles.ReaderRole;
import org.labkey.api.security.roles.RoleManager;
import org.labkey.api.services.ServiceRegistry;
import org.labkey.api.settings.OptionalFeatureService;
import org.labkey.api.specimen.SpecimenSampleTypeDomainKind;
import org.labkey.api.specimen.model.AdditiveTypeDomainKind;
import org.labkey.api.specimen.model.DerivativeTypeDomainKind;
import org.labkey.api.specimen.model.LocationDomainKind;
import org.labkey.api.specimen.model.PrimaryTypeDomainKind;
import org.labkey.api.specimen.model.SpecimenDomainKind;
import org.labkey.api.specimen.model.SpecimenEventDomainKind;
import org.labkey.api.specimen.model.SpecimenTablesProvider;
import org.labkey.api.specimen.model.VialDomainKind;
import org.labkey.api.study.Dataset;
import org.labkey.api.study.ParticipantCategory;
import org.labkey.api.study.SpecimenService;
import org.labkey.api.study.Study;
import org.labkey.api.study.StudyInternalService;
import org.labkey.api.study.StudyService;
import org.labkey.api.study.StudyUrls;
import org.labkey.api.study.TimepointType;
import org.labkey.api.study.importer.ImportHelperService;
import org.labkey.api.study.model.CohortService;
import org.labkey.api.study.model.ParticipantGroupService;
import org.labkey.api.study.model.VisitService;
import org.labkey.api.study.publish.StudyPublishService;
import org.labkey.api.study.reports.CrosstabReport;
import org.labkey.api.study.reports.CrosstabReportDescriptor;
import org.labkey.api.study.security.StudySecurityEscalationAuditProvider;
import org.labkey.api.study.security.permissions.ManageStudyPermission;
import org.labkey.api.studydesign.StudyDesignManager;
import org.labkey.api.studydesign.query.StudyDesignQuerySchema;
import org.labkey.api.studydesign.query.StudyPersonnelDomainKind;
import org.labkey.api.studydesign.query.StudyProductAntigenDomainKind;
import org.labkey.api.studydesign.query.StudyProductDomainKind;
import org.labkey.api.studydesign.query.StudyTreatmentDomainKind;
import org.labkey.api.studydesign.query.StudyTreatmentProductDomainKind;
import org.labkey.api.usageMetrics.UsageMetricsService;
import org.labkey.api.util.JspTestCase;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.SystemMaintenance;
import org.labkey.api.util.TestContext;
import org.labkey.api.util.UsageReportingLevel;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.BaseWebPartFactory;
import org.labkey.api.view.DefaultWebPartFactory;
import org.labkey.api.view.HtmlView;
import org.labkey.api.view.HttpView;
import org.labkey.api.view.JspView;
import org.labkey.api.view.NavTree;
import org.labkey.api.view.Portal;
import org.labkey.api.view.ViewContext;
import org.labkey.api.view.WebPartFactory;
import org.labkey.api.view.WebPartView;
import org.labkey.api.wiki.WikiRenderingService;
import org.labkey.api.writer.ContainerUser;
import org.labkey.study.assay.ExperimentListenerImpl;
import org.labkey.study.assay.StudyPublishManager;
import org.labkey.study.assay.query.PublishAuditProvider;
import org.labkey.study.audit.ParticipantGroupAuditProvider;
import org.labkey.study.audit.StudyAuditProvider;
import org.labkey.study.controllers.CohortController;
import org.labkey.study.controllers.CreateChildStudyAction;
import org.labkey.study.controllers.DatasetController;
import org.labkey.study.controllers.ParticipantGroupController;
import org.labkey.study.controllers.SharedStudyController;
import org.labkey.study.controllers.StudyController;
import org.labkey.study.controllers.StudyDefinitionController;
import org.labkey.study.controllers.StudyPropertiesController;
import org.labkey.study.controllers.publish.PublishConfirmContainerScopingTest;
import org.labkey.study.controllers.publish.PublishController;
import org.labkey.study.controllers.reports.ReportsController;
import org.labkey.study.controllers.security.SecurityController;
import org.labkey.study.dataset.DataStatesTest;
import org.labkey.study.dataset.DatasetAuditProvider;
import org.labkey.study.dataset.DatasetDuplicateKeyValidatorFactory;
import org.labkey.study.dataset.DatasetNotificationInfoProvider;
import org.labkey.study.dataset.DatasetNullKeyMetric;
import org.labkey.study.dataset.DatasetSnapshotProvider;
import org.labkey.study.dataset.DatasetViewProvider;
import org.labkey.study.importer.StudyImporterFactory;
import org.labkey.study.model.CohortDomainKind;
import org.labkey.study.model.ContinuousDatasetDomainKind;
import org.labkey.study.model.DatasetDefinition;
import org.labkey.study.model.DatasetLsidImportHelper;
import org.labkey.study.model.DateDatasetDomainKind;
import org.labkey.study.model.GroupSecurityType;
import org.labkey.study.model.ImportHelperServiceImpl;
import org.labkey.study.model.Participant;
import org.labkey.study.model.ParticipantGroupManager;
import org.labkey.study.model.ParticipantGroupServiceImpl;
import org.labkey.study.model.ParticipantIdImportHelper;
import org.labkey.study.model.ProtocolDocumentType;
import org.labkey.study.model.SequenceNumImportHelper;
import org.labkey.study.model.StudyDomainKind;
import org.labkey.study.model.StudyImpl;
import org.labkey.study.model.StudyLsidHandler;
import org.labkey.study.model.StudyManager;
import org.labkey.study.model.StudyTestHelper;
import org.labkey.study.model.TestDatasetDomainKind;
import org.labkey.study.model.VisitDatasetDomainKind;
import org.labkey.study.model.VisitImpl;
import org.labkey.study.pipeline.StudyPipeline;
import org.labkey.study.qc.StudyQCImportExportHelper;
import org.labkey.study.qc.StudyQCStateHandler;
import org.labkey.study.query.DatasetQueryView;
import org.labkey.study.query.DatasetUpdateService;
import org.labkey.study.query.QueryDatasetQueryChangeListener;
import org.labkey.study.query.StudyQuerySchema;
import org.labkey.study.query.StudySchemaProvider;
import org.labkey.study.reports.ParticipantReport;
import org.labkey.study.reports.ParticipantReportDescriptor;
import org.labkey.study.reports.StudyCrosstabReport;
import org.labkey.study.reports.StudyQueryReport;
import org.labkey.study.reports.StudyRReport;
import org.labkey.study.reports.StudyReportUIProvider;
import org.labkey.study.view.DatasetsWebPartView;
import org.labkey.study.view.StudyListWebPartFactory;
import org.labkey.study.view.StudyToolsWebPartFactory;
import org.labkey.study.view.SubjectDetailsWebPartFactory;
import org.labkey.study.view.SubjectsWebPart;
import org.labkey.study.writer.DatasetDataWriter;
import org.labkey.study.writer.DefaultStudyDesignWriter;
import org.labkey.study.writer.StudyWriterFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;

public class StudyModule extends SpringModule implements SearchService.DocumentProvider
{
    public static final String MODULE_NAME = "Study";

    private static final String TIME_KEY_TYPE = "TimeKey";
    private static final String UNKNOWN_KEY_TYPE = "Unknown";

    public static final BaseWebPartFactory reportsPartFactory = new ReportsWebPartFactory();
    public static final WebPartFactory dataToolsWebPartFactory = new StudyToolsWebPartFactory();
    public static final WebPartFactory datasetsPartFactory = new DatasetsWebPartFactory();
    public static final WebPartFactory manageStudyPartFactory = new org.labkey.study.view.StudySummaryWebPartFactory();
    public static final WebPartFactory studyDesignSummaryWebPartFactory = new StudySummaryWebPartFactory();
    public static final WebPartFactory studyListWebPartFactory = new StudyListWebPartFactory();
    public static final WebPartFactory studyScheduleWebPartFactory = new StudyScheduleWebPartFactory();
    public static final WebPartFactory subjectDetailsWebPartFactory = new SubjectDetailsWebPartFactory();
    public static final WebPartFactory subjectsWebPartFactory = new SubjectsWebPartFactory();

    @Override
    public String getName()
    {
        return MODULE_NAME;
    }

    @Override
    public Double getSchemaVersion()
    {
        return 26.001;
    }

    @Override
    protected void init()
    {
        addController("study", StudyController.class);  // Default controller for this module -- must be registered first!
        addController("cohort", CohortController.class);
        addController("dataset", DatasetController.class);
        addController("participant-group", ParticipantGroupController.class);
        addController("publish", PublishController.class);
        addController("study-definition", StudyDefinitionController.class);
        addController("study-properties", StudyPropertiesController.class);
        addController("study-reports", ReportsController.class);
        addController("study-security", SecurityController.class);
        addController("study-shared", SharedStudyController.class);

        ServiceRegistry.get().registerService(StudyService.class, StudyServiceImpl.INSTANCE);
        DefaultSchema.registerProvider(StudyQuerySchema.SCHEMA_NAME, new StudySchemaProvider(this));
        ParticipantGroupService.setInstance(new ParticipantGroupServiceImpl());
        CohortService.setInstance(new CohortServiceImpl());
        VisitService.setInstance(new VisitServiceImpl());
        ImportHelperService.setInstance(new ImportHelperServiceImpl());
        StudyInternalService.setInstance(new StudyInternalServiceImpl());

        PropertyService.get().registerDomainKind(new VisitDatasetDomainKind());
        PropertyService.get().registerDomainKind(new DateDatasetDomainKind());
        PropertyService.get().registerDomainKind(new ContinuousDatasetDomainKind());
        PropertyService.get().registerDomainKind(new TestDatasetDomainKind());
        PropertyService.get().registerDomainKind(new CohortDomainKind());
        PropertyService.get().registerDomainKind(new StudyDomainKind());

        // specimen-related domain kinds
        PropertyService.get().registerDomainKind(new AdditiveTypeDomainKind());
        PropertyService.get().registerDomainKind(new DerivativeTypeDomainKind());
        PropertyService.get().registerDomainKind(new PrimaryTypeDomainKind());
        PropertyService.get().registerDomainKind(new SpecimenDomainKind());
        PropertyService.get().registerDomainKind(new SpecimenEventDomainKind());
        PropertyService.get().registerDomainKind(new VialDomainKind());
        PropertyService.get().registerDomainKind(new LocationDomainKind());
        PropertyService.get().registerDomainKind(new SpecimenSampleTypeDomainKind());

        // study design domains
        PropertyService.get().registerDomainKind(new StudyProductDomainKind());
        PropertyService.get().registerDomainKind(new StudyProductAntigenDomainKind());
        PropertyService.get().registerDomainKind(new StudyTreatmentProductDomainKind());
        PropertyService.get().registerDomainKind(new StudyTreatmentDomainKind());
        PropertyService.get().registerDomainKind(new StudyPersonnelDomainKind());

        QuerySnapshotService.registerProvider(StudySchema.getInstance().getSchemaName(), DatasetSnapshotProvider.getInstance());

        ExperimentService.get().addExperimentListener(new ExperimentListenerImpl());

        DataViewService.get().registerProvider(DatasetViewProvider.TYPE, new DatasetViewProvider());

        NotificationService.get().registerNotificationType(ParticipantCategory.SEND_PARTICIPANT_GROUP_TYPE, "Study", "fa-users");

        AttachmentService.get().registerAttachmentParentType(ProtocolDocumentType.get());

        // Register so all administrators get this permission
        RoleManager.registerPermission(new ManageStudyPermission());

        QueryService.get().addQueryListener(new QueryDatasetQueryChangeListener());
    }

    @Override
    public boolean hasScripts()
    {
        return true;
    }

    @Override
    @NotNull
    protected Collection<WebPartFactory> createWebPartFactories()
    {
        return List.of(
            dataToolsWebPartFactory,
            datasetsPartFactory,
            manageStudyPartFactory,
            reportsPartFactory,
            studyDesignSummaryWebPartFactory,
            studyListWebPartFactory,
            studyScheduleWebPartFactory,
            subjectDetailsWebPartFactory,
            subjectsWebPartFactory,
            new SharedStudyController.StudyFilterWebPartFactory()
        );
    }

    @Override
    @NotNull
    public Collection<String> getSummary(Container c)
    {
        Study study = StudyManager.getInstance().getStudy(c);

        if (study != null)
        {
            Collection<String> list = new LinkedList<>();
            list.add("Study: " + study.getLabel());
            long participants = StudyManager.getInstance().getParticipantCount(study);
            if (0 < participants)
                list.add(participants + " " + StudyService.get().getSubjectNounPlural(c));
            int datasets = study.getDatasets().size();
            if (0 < datasets)
                list.add(datasets + " datasets");
            return list;
        }
        else
            return Collections.emptyList();
    }

    @Override
    protected void startupAfterSpringConfig(ModuleContext moduleContext)
    {
        PipelineService.get().registerPipelineProvider(new StudyPipeline(this));

        // This is in the First group because when a container is deleted,
        // the Experiment listener needs to be called after the Study listener,
        // because Study needs the metadata held by Experiment to delete properly.
        ContainerManager.addContainerListener(new StudyContainerListener(), ContainerManager.ContainerListener.Order.First);
        StudyPublishService.setInstance(new StudyPublishManager());

        LsidManager.get().registerHandler("Study", new StudyLsidHandler());
        WikiRenderingService wikiService = WikiRenderingService.get();
        wikiService.registerMacroProvider("study", new StudyMacroProvider());
        registerFolderTypes();
        SecurityManager.addViewFactory(new SecurityController.StudySecurityViewFactory());
        AuditLogService.get().registerAuditType(new PublishAuditProvider());
        AuditLogService.get().registerAuditType(new DatasetAuditProvider());
        AuditLogService.get().registerAuditType(new StudyAuditProvider());
        AuditLogService.get().registerAuditType(new StudySecurityEscalationAuditProvider());
        AuditLogService.get().registerAuditType(new ParticipantGroupAuditProvider());

        ReportService.get().registerReport(new StudyQueryReport());
        ReportService.get().registerReport(new CrosstabReport());
        ReportService.get().registerReport(new StudyCrosstabReport());
        ReportService.get().registerReport(new StudyRReport());
        ReportService.get().registerReport(new ParticipantReport());

        ReportService.get().registerDescriptor(new CrosstabReportDescriptor());
        ReportService.get().registerDescriptor(new ParticipantReportDescriptor());

        DataStateManager.getInstance().registerDataStateHandler(new StudyQCStateHandler());

        ReportService.get().addUIProvider(new StudyReportUIProvider());
        ReportService.get().addGlobalItemFilterType(QueryReport.TYPE);

        SearchService.get().addSearchCategory(StudyManager.subjectCategory);
        SearchService.get().addSearchCategory(StudyManager.datasetCategory);
        SearchService.get().addDocumentProvider(this);

        SystemMaintenance.addTask(new PurgeParticipantsMaintenanceTask());
        if (null != SpecimenService.get())
            SystemMaintenance.addTask(new SpecimenRefreshMaintenanceTask());
        SystemMaintenance.addTask(new DefragmentParticipantVisitIndexesTask());
        SystemMaintenance.addTask(new DatasetNullKeyMetric());

        FolderSerializationRegistry folderRegistry = FolderSerializationRegistry.get();
        if (null != folderRegistry)
        {
            folderRegistry.addFactories(new StudyWriterFactory(), new StudyImporterFactory());
        }

        SiteValidationService validationService = SiteValidationService.get();
        if (null != validationService)
            validationService.registerProviderFactory(getName(), new DatasetDuplicateKeyValidatorFactory());

        DatasetDefinition.cleanupOrphanedDatasetDomains();

        OptionalFeatureService.get().addExperimentalFeatureFlag(StudyQuerySchema.EXPERIMENTAL_STUDY_SUBSCHEMAS, "Use sub-schemas in Study",
            "Separate study tables into three groups 'datasets', 'specimens', and 'design'", false);

        OptionalFeatureService.get().addExperimentalFeatureFlag(DatasetQueryView.EXPERIMENTAL_LINKED_DATASET_CHECK,
            "Assay linked to study consistency check",
            "Flags rows in assay linked datasets where the subject and timepoint may be different from the source assay.",
            false);

        OptionalFeatureService.get().addExperimentalFeatureFlag(DatasetQueryView.EXPERIMENTAL_QUERY_DATASETS,
            "Allow query based dataset snapshots",
            "Allow unprovisioned, query-based dataset snapshots to be created.",
            false);

        ReportAndDatasetChangeDigestProvider.get().addNotificationInfoProvider(new DatasetNotificationInfoProvider());

        AdminLinkManager.getInstance().addListener((adminNavTree, container, user) -> {
            if (container.hasPermission(user, ReadPermission.class) && container.getActiveModules().contains(StudyModule.this) && container.hasPermission(user, ManageStudyPermission.class))
            {
                adminNavTree.addChild(new NavTree("Manage Study", PageFlowUtil.urlProvider(StudyUrls.class).getManageStudyURL(container)));
            }
        });

        UsageMetricsService svc = UsageMetricsService.get();
        if (null != svc)
        {
            svc.registerUsageMetrics(MODULE_NAME, metrics -> {
                metrics.put("studyCount", () -> new SqlSelector(StudySchema.getInstance().getSchema(), SQLFragment.unsafe("SELECT COUNT(*) FROM study.study")).getObject(Long.class), "Studies across the server");
                metrics.put("datasetCount", () -> new SqlSelector(StudySchema.getInstance().getSchema(), SQLFragment.unsafe("SELECT COUNT(*) FROM study.dataset")).getObject(Long.class), "Datasets across all studies, all dataset types included");

                metrics.put("securityType", () -> new SqlSelector(StudySchema.getInstance().getSchema(), SQLFragment.unsafe("SELECT SecurityType, COUNT(*) FROM study.Study GROUP BY SecurityType")).getValueMap(), "Studies by security type (BASIC_READ, BASIC_WRITE, ADVANCED_READ, ADVANCED_WRITE)");
                metrics.put("timepointType", () -> new SqlSelector(StudySchema.getInstance().getSchema(), SQLFragment.unsafe("SELECT TimepointType, COUNT(*) FROM study.Study GROUP BY TimepointType")).getValueMap(), "Studies by timepoint type (VISIT, DATE, CONTINUOUS)");

                metrics.put("linkedSampleTypeDatasetCount", () -> new SqlSelector(StudySchema.getInstance().getSchema(), SQLFragment.unsafe("SELECT COUNT(PublishSourceType) FROM study.dataset WHERE PublishSourceType = 'SampleType'")).getObject(Long.class), "Datasets linked from sample types; same value as datasetsLinkedFromSamples");
                metrics.put("linkedAssayDatasetCount", () -> new SqlSelector(StudySchema.getInstance().getSchema(), SQLFragment.unsafe("SELECT COUNT(PublishSourceType) FROM study.dataset WHERE PublishSourceType = 'Assay'")).getObject(Long.class), "Datasets linked from assay results; same value as datasetsLinkedFromAssays");

                metrics.put("redcapCount", () -> new SqlSelector(PropertySchema.getInstance().getSchema(), SQLFragment.unsafe("SELECT COUNT(*) FROM prop.PropertySets WHERE Category = 'RedcapConfigurationSettings'")).getObject(Long.class), "Saved REDCap configuration property sets across all containers");

                // Note: study.StudySnapshot maintains a rows for deleted child studies (allowing re-creation of those child studies).
                // In that case, Destination is set to null. COUNT(DISTINCT) skips these null values, so this returns the count of existing child studies.
                metrics.put("publishStudyCount", () -> new SqlSelector(PropertySchema.getInstance().getSchema(), SQLFragment.unsafe("SELECT COUNT(DISTINCT destination) FROM study.StudySnapshot WHERE Type = 'publish'")).getObject(Long.class), "Existing child studies created by publishing a study; deleted children excluded");

                SqlDialect dialect = StudySchema.getInstance().getSqlDialect();
                metrics.put("demographicsDatasetCount", () -> new SqlSelector(StudySchema.getInstance().getSchema(), SQLFragment.unsafe("SELECT COUNT(*) FROM study.Dataset WHERE DemographicData = ").appendValue(true, dialect)).getObject(Long.class), "Demographics datasets across all studies");
                metrics.put("standardDatasetCount", () -> new SqlSelector(StudySchema.getInstance().getSchema(), SQLFragment.unsafe("SELECT COUNT(*) FROM study.Dataset WHERE Type = 'Standard'")).getObject(Long.class), "Datasets of type Standard across all studies; placeholder datasets excluded");

                metrics.put("managedThirdKeyCount", () -> new SqlSelector(StudySchema.getInstance().getSchema(), SQLFragment.unsafe("SELECT COUNT(*) FROM study.Dataset WHERE KeyManagementType <> 'None'")).getObject(Long.class), "Datasets whose additional key is server-managed (RowId or GUID)");
                metrics.put("thirdKeyCount", () -> new SqlSelector(StudySchema.getInstance().getSchema(), SQLFragment.unsafe("SELECT COUNT(*) FROM study.Dataset WHERE (KeyManagementType = 'None' AND KeyPropertyName IS NOT NULL) OR (UseTimeKeyField = ").appendValue(true, dialect).unsafeAppend(")")).getObject(Long.class), "Datasets with a user-managed additional key field or using time as the additional key");
                metrics.put("thirdKeyDatasetsByType", StudyModule::getThirdKeyDatasetsByType, "Datasets counted by thirdKeyCount, by data type of the additional key field; TimeKey is time from the visit date, Unknown is a missing key field");
                metrics.put("datasetsWithNullKeyColumns", DatasetNullKeyMetric::getLastResult, "Datasets with at least one NULL as of the last system maintenance run since startup, by row-identifying column; _key and thirdKey (the key field's own column) cover only datasets with an additional key, notChecked is datasets that failed or ran past the time limit");

                metrics.put("datasetsLinkedFromAssays", () -> new SqlSelector(StudySchema.getInstance().getSchema(), SQLFragment.unsafe("SELECT COUNT(*) FROM study.Dataset WHERE PublishSourceType = 'Assay'")).getObject(Long.class), "Datasets linked from assay results; same value as linkedAssayDatasetCount");
                metrics.put("datasetsLinkedFromSamples", () -> new SqlSelector(StudySchema.getInstance().getSchema(), SQLFragment.unsafe("SELECT COUNT(*) FROM study.Dataset WHERE PublishSourceType = 'SampleType'")).getObject(Long.class), "Datasets linked from sample types; same value as linkedSampleTypeDatasetCount");

                // Counted here, not in the specimen module, to find servers that hold specimen data without deploying that module
                SQLFragment specimenVials = SQLFragment.unsafe("FROM exp.Material WHERE CpasType = ? OR CpasType IN (SELECT LSID FROM exp.MaterialSource WHERE Name = ?)",
                    StudyService.SPECIMEN_NAMESPACE_PREFIX, SpecimenService.SAMPLE_TYPE_NAME);
                metrics.put("specimenContainerCount", () -> new SqlSelector(StudySchema.getInstance().getSchema(), SQLFragment.unsafe("SELECT COUNT(DISTINCT Container) ").append(specimenVials)).getObject(Long.class), "Containers holding imported specimen vials, whether or not the specimen module is deployed");
                metrics.put("specimenVialCount", () -> new SqlSelector(StudySchema.getInstance().getSchema(), SQLFragment.unsafe("SELECT COUNT(*) ").append(specimenVials)).getObject(Long.class), "Imported specimen vials across the server, whether or not the specimen module is deployed");

                metrics.put("assayScheduleCount", () -> new SqlSelector(StudySchema.getInstance().getSchema(), SQLFragment.unsafe("SELECT COUNT(DISTINCT container) FROM study.AssaySpecimen")).getObject(Long.class), "Containers with at least one assay schedule entry");

                metrics.put("alternateParticipantIdCount", () -> new SqlSelector(StudySchema.getInstance().getSchema(), SQLFragment.unsafe("SELECT COUNT(*) FROM study.Study WHERE AlternateIdPrefix IS NOT NULL")).getObject(Long.class), "Studies with an alternate participant ID prefix configured");
                metrics.put("participantIdMappingCount", () -> new SqlSelector(StudySchema.getInstance().getSchema(), SQLFragment.unsafe("SELECT COUNT(DISTINCT container) FROM study.Participant WHERE AlternateId IS NOT NULL")).getObject(Long.class), "Containers with at least one participant assigned an alternate ID");
                metrics.put("participantAliasCount", () -> new SqlSelector(StudySchema.getInstance().getSchema(), SQLFragment.unsafe("SELECT COUNT(*) FROM study.Study WHERE ParticipantAliasDatasetId IS NOT NULL")).getObject(Long.class), "Studies with a participant alias dataset configured");

                metrics.put("datasetsWithFileColumnCount", () -> new SqlSelector(StudySchema.getInstance().getSchema(), SQLFragment.unsafe("""
                        SELECT COUNT(DISTINCT DD.DomainURI) FROM
                             exp.PropertyDescriptor D\s
                                 JOIN exp.PropertyDomain PD ON D.propertyId = PD.propertyid
                                 JOIN exp.DomainDescriptor DD on PD.domainID = DD.domainId
                        WHERE DD.storageSchemaName = ? AND D.rangeURI = ?""", StudySchema.getInstance().getDatasetSchemaName(), PropertyType.FILE_LINK.getTypeUri())).getObject(Long.class), "Datasets with at least one File column");

                // grab the counts of report and dataset notification settings (by notification option)
                Supplier<Collection<? extends StudyImpl>> allStudies = Suppliers.memoize(() -> StudyManager.getInstance().getAllStudies());
                metrics.put("reportAndDatasetNotificationOptions", () -> {
                    Map<ReportContentEmailManager.NotifyOption, Integer> notifyOptionCounts = new HashMap<>();
                    allStudies.get().forEach(study -> {
                        Map<Integer, SortedSet<Integer>> settings = ReportContentEmailManager.getUserCategoryMap(study.getContainer());
                        for (SortedSet<Integer> config : settings.values())
                        {
                            ReportContentEmailManager.NotifyOption option = ReportContentEmailManager.removeNotifyOption(config);
                            notifyOptionCounts.put(option, 1 + notifyOptionCounts.computeIfAbsent(option, (k) -> 0));
                        }
                    });
                    return notifyOptionCounts.entrySet().stream()
                        .collect(Collectors.toMap(e -> e.getKey().name(), Map.Entry::getValue));
                }, "Users subscribed to report and dataset change notifications by option (NONE, ALL, CATEGORY, DATASET); a user counts once per study they subscribe in");

                metrics.put("cloudBackedStudies", () -> allStudies.get().stream()
                    .filter(s -> {
                        PipeRoot pr = PipelineService.get().findPipelineRoot(s.getContainer());
                        return pr != null && pr.isCloudRoot();
                    })
                    .count(), "Studies whose pipeline root is in cloud storage");

                // Count the studies that have configured at least one group for per-dataset access control
                metrics.put("perDatasetSecurityStudyCount", () -> allStudies.get().stream()
                    .filter(study -> study.getSecurityType().isSupportsPerDatasetPermissions())
                    .filter(study -> SecurityManager.getGroups(study.getContainer().getProject(), true).stream()
                        .anyMatch(group -> GroupSecurityType.getTypeForGroup(group, study) == GroupSecurityType.PER_DATASET))
                    .count(), "Studies with a security type supporting per-dataset permissions and at least one project group set to per-dataset access");

                // Count the studies that use products and treatments
                record StudyDesignCounts(int products, int treatments) {}
                Supplier<StudyDesignCounts> studyDesignCounts = Suppliers.memoize(() -> {
                    MutableInt hasProducts = new MutableInt(0);
                    MutableInt hasTreatments = new MutableInt(0);

                    allStudies.get().stream()
                            .map(study->StudyQuerySchema.createSchema(study, User.getSearchUser(), RoleManager.getRole(ReaderRole.class)))
                            .forEach(schema->{
                                if (StudyDesignManager.get().isModuleActive(schema.getContainer()))
                                {
                                    TableInfo products = schema.getTable(StudyDesignQuerySchema.PRODUCT_TABLE_NAME);
                                    if (new TableSelector(products).exists())
                                        hasProducts.increment();

                                    TableInfo treatments = schema.getTable(StudyDesignQuerySchema.TREATMENT_TABLE_NAME);
                                    if (new TableSelector(treatments).exists())
                                        hasTreatments.increment();
                                }
                            });
                    return new StudyDesignCounts(hasProducts.intValue(), hasTreatments.intValue());
                });

                metrics.put("studyProducts", () -> studyDesignCounts.get().products(), "Studies with at least one study product, counted only in folders with the StudyDesign module active");
                metrics.put("studyTreatments", () -> studyDesignCounts.get().treatments(), "Studies with at least one treatment, counted only in folders with the StudyDesign module active");

                return metrics;
            });
        }

        DataStateImportExportHelper.registerProvider(new StudyQCImportExportHelper());
    }

    /** Reports every type, including zeros, so a type that drops to none overwrites its previously reported count */
    private static Map<String, Long> getThirdKeyDatasetsByType()
    {
        Map<String, Long> counts = new TreeMap<>();
        for (PropertyType type : PropertyType.values())
            counts.put(type.getXarName(), 0L);
        counts.put(TIME_KEY_TYPE, 0L);
        counts.put(UNKNOWN_KEY_TYPE, 0L);

        // DomainURI is unique only within a project, so MIN() guarantees one type per dataset
        SQLFragment sql = SQLFragment.unsafe("""
            SELECT KeyType, COUNT(*) AS DatasetCount FROM (
                SELECT CASE WHEN ds.UseTimeKeyField = ? THEN ? ELSE (
                    SELECT MIN(pd.RangeURI) FROM exp.DomainDescriptor dd
                        JOIN exp.PropertyDomain pdom ON pdom.DomainId = dd.DomainId
                        JOIN exp.PropertyDescriptor pd ON pd.PropertyId = pdom.PropertyId
                    WHERE dd.DomainURI = ds.TypeURI AND LOWER(pd.Name) = LOWER(ds.KeyPropertyName)
                ) END AS KeyType
                FROM study.Dataset ds
                WHERE (ds.KeyManagementType = 'None' AND ds.KeyPropertyName IS NOT NULL) OR ds.UseTimeKeyField = ?
            ) keys
            GROUP BY KeyType""", true, TIME_KEY_TYPE, true);

        new SqlSelector(StudySchema.getInstance().getSchema(), sql).forEach(rs -> {
            String keyType = rs.getString("KeyType");
            if (!TIME_KEY_TYPE.equals(keyType))
            {
                PropertyType type = PropertyType.getFromURI(null, keyType, null);
                keyType = type == null ? UNKNOWN_KEY_TYPE : type.getXarName();
            }
            counts.merge(keyType, rs.getLong("DatasetCount"), Long::sum);
        });

        return counts;
    }

    @Override
    public void registerMigrationHandlers(@NotNull DatabaseMigrationService service)
    {
        service.registerSchemaHandler(new DefaultMigrationSchemaHandler(StudySchema.getInstance().getSchema())
        {
            @Override
            public @Nullable FieldKey getContainerFieldKey(TableInfo sourceTable)
            {
                return "StudySnapshot".equals(sourceTable.getName()) ? FieldKey.fromParts("Source") : super.getContainerFieldKey(sourceTable);
            }

            @Override
            public @NotNull Collection<AttachmentParentType> getAttachmentTypes()
            {
                SpecimenService ss = SpecimenService.get();

                return ss != null ?
                    List.of(
                        ProtocolDocumentType.get(),
                        ss.getSpecimenRequestEventType()
                    ) :
                    List.of(ProtocolDocumentType.get());
            }
        });

        service.registerSchemaHandler(new DefaultMigrationSchemaHandler(StudySchema.getInstance().getDatasetSchema())
        {
            @Override
            public @Nullable FieldKey getContainerFieldKey(TableInfo sourceTable)
            {
                // Datasets don't have a Container column, so treat as site-wide. TODO: Treat shared datasets differently?
                return SITE_WIDE_TABLE;
            }
        });

        service.registerSchemaHandler(new DefaultMigrationSchemaHandler(DbSchema.get(SpecimenTablesProvider.SCHEMA_NAME, DbSchemaType.Provisioned))
        {
            @Override
            public @Nullable FieldKey getContainerFieldKey(TableInfo sourceTable)
            {
                // The "_specimen" tables lack both a container column and an FK to a table that does, but they're single-container tables
                return sourceTable.getName().endsWith("_specimen") ? SITE_WIDE_TABLE : super.getContainerFieldKey(sourceTable);
            }
        });
    }

    @Override
    @NotNull
    public Set<String> getSchemaNames()
    {
        HashSet<String> set = new HashSet<>();
        set.add(StudySchema.getInstance().getSchemaName());
        set.addAll(getProvisionedSchemaNames());

        return set;
    }

    @Override
    @NotNull
    public Set<String> getProvisionedSchemaNames()
    {
        return PageFlowUtil.set("studydataset", "studydesign", "specimentables");
    }

    private void registerFolderTypes()
    {
        FolderTypeManager.get().registerFolderType(this, new StudyFolderType(this, getActiveModulesForStudyFolder()));
        FolderTypeManager.get().registerFolderType(this, new DataspaceStudyFolderType(this, getActiveModulesForDataspaceFolder()));
    }

    private Set<Module> getActiveModulesForStudyFolder()
    {
        Set<Module> active = DefaultFolderType.getDefaultModuleSet();
        active.add(this);
        Set<String> dependencies = getModuleDependenciesAsSet();
        for (String moduleName : dependencies)
            active.add(ModuleLoader.getInstance().getModule(moduleName));
        return active;
    }

    private Set<Module> getActiveModulesForDataspaceFolder()
    {
        Set<Module> active = getActiveModulesForStudyFolder();
        Module cds = ModuleLoader.getInstance().getModule("CDS");
        if (null != cds)
            active.add(cds);
        return active;
    }

    private static class ReportsWebPartFactory extends BaseWebPartFactory
    {
        public ReportsWebPartFactory()
        {
            super("Views", WebPartFactory.LOCATION_BODY, WebPartFactory.LOCATION_RIGHT);
            addLegacyNames("Reports", "Reports and Views");
        }

        @Override
        public WebPartView<?> getWebPartView(@NotNull ViewContext portalCtx, @NotNull Portal.WebPart webPart)
        {
            if (!portalCtx.hasPermission(ReadPermission.class))
                return HtmlView.notAuthorized("Views", portalCtx.getUser());

            if (null == StudyManager.getInstance().getStudy(portalCtx.getContainer()))
                return HtmlView.of("Views", StudyService.NO_STUDY_MESSAGE);
            return new ReportsController.ReportsWebPart(!WebPartFactory.LOCATION_RIGHT.equalsIgnoreCase(webPart.getLocation()));
        }
    }

    private static class StudyScheduleWebPartFactory extends BaseWebPartFactory
    {
        public StudyScheduleWebPartFactory()
        {
            super("Study Schedule", false, false, WebPartFactory.LOCATION_BODY);
        }

        @Override
        public WebPartView<?> getWebPartView(@NotNull ViewContext portalCtx, @NotNull Portal.WebPart webPart)
        {
            JspView<Portal.WebPart> view = new JspView<>("/org/labkey/study/view/studySchedule.jsp", webPart);
            view.setTitle("Study Schedule");
            view.setFrame(WebPartView.FrameType.PORTAL);
            Container c = portalCtx.getContainer();
            Study study = StudyManager.getInstance().getStudy(c);
            String timepointMenuName;

            if (study != null && study.getTimepointType() == TimepointType.DATE)
            {
                timepointMenuName = "Manage Timepoints";
            }
            else
            {
                timepointMenuName = "Manage Visits";
            }

            if (c.hasPermission(portalCtx.getUser(), ManageStudyPermission.class))
            {
                NavTree menu = new NavTree();
                menu.addChild("Manage Datasets", new ActionURL(StudyController.ManageTypesAction.class, c));
                menu.addChild(timepointMenuName, new ActionURL(StudyController.ManageVisitsAction.class, c));
                view.setNavMenu(menu);
            }

            return view;
        }
    }

    private static class SubjectsWebPartFactory extends DefaultWebPartFactory
    {
        public SubjectsWebPartFactory()
        {
            super(
                "Subject List",
                SubjectsWebPart.class,
                WebPartFactory.LOCATION_BODY,
                WebPartFactory.LOCATION_RIGHT,
                Participant.class.getName() + ":" + WebPartFactory.LOCATION_BODY,
                Participant.class.getName() + ":" + WebPartFactory.LOCATION_RIGHT
            );
        }

        @Override
        public String getDisplayName(Container container, String location)
        {
            return StudyModule.getWebPartSubjectNoun(container) + " List";
        }

        @Override
        public WebPartView<?> getWebPartView(@NotNull ViewContext portalCtx, @NotNull Portal.WebPart webPart)
        {
            if (!portalCtx.hasPermission(ReadPermission.class))
                return HtmlView.notAuthorized(getDisplayName(portalCtx.getContainer(), webPart.getLocation()), portalCtx.getUser());

            if (null == StudyManager.getInstance().getStudy(portalCtx.getContainer()))
                return HtmlView.of("Subject List", StudyService.NO_STUDY_MESSAGE);
            return new SubjectsWebPart(portalCtx, HttpView.BODY.equals(webPart.getLocation()), webPart.getIndex());
        }
    }

    public static String getWebPartSubjectNoun(Container container)
    {
        String subjectNoun = StudyService.get().getSubjectNounSingular(container);
        if (subjectNoun == null)
            subjectNoun = "Subject";
        if (!Character.isUpperCase(subjectNoun.charAt(0)))
            subjectNoun = Character.toUpperCase(subjectNoun.charAt(0)) + subjectNoun.substring(1);
        return subjectNoun;
    }

    private static class DatasetsWebPartFactory extends DefaultWebPartFactory
    {
        public DatasetsWebPartFactory()
        {
            super("Datasets", DatasetsWebPartView.class);
        }

        @Override
        public WebPartView<?> getWebPartView(@NotNull ViewContext portalCtx, @NotNull Portal.WebPart webPart)
        {
            if (!portalCtx.hasPermission(ReadPermission.class))
                return HtmlView.notAuthorized("Datasets", portalCtx.getUser());

            if (null == StudyManager.getInstance().getStudy(portalCtx.getContainer()))
                return HtmlView.of("Datasets", StudyService.NO_STUDY_MESSAGE);

            return new DatasetsWebPartView();
        }
    }

    private static class StudySummaryWebPartFactory extends BaseWebPartFactory
    {
        public StudySummaryWebPartFactory()
        {
            super("Study Protocol Summary");
        }

        @Override
        public WebPartView<?> getWebPartView(@NotNull ViewContext portalCtx, @NotNull Portal.WebPart webPart)
        {
            JspView<?> view = new JspView<>("/org/labkey/study/designer/view/studySummary.jsp");
            view.setTitle("Study Protocol Summary");
            view.setFrame(WebPartView.FrameType.PORTAL);
            return view;
        }
    }

    @Override
    public @NotNull Set<Class<?>> getIntegrationTests()
    {
        return Set.of(
                DatasetDefinition.TestCleanupOrphanedDatasetDomains.class,
                DataStatesTest.class,
                ParticipantGroupManager.ContainerScopingTestCase.class,
                StudyImpl.ProtocolDocumentTestCase.class,
                StudyManager.StudySnapshotTestCase.class,
                StudyManager.VisitCreationTestCase.class,
                StudyModule.TestCase.class,
                VisitImpl.TestCase.class,
                DatasetController.DatasetAuditHistoryScopingTestCase.class,
                DatasetDuplicateKeyValidatorFactory.TestCase.class,
                DatasetNullKeyMetric.TestCase.class,
                DatasetUpdateService.TestCase.class,
                DatasetLsidImportHelper.TestCase.class,
                PublishConfirmContainerScopingTest.class,
                CreateChildStudyAction.ContainerScopingTestCase.class,
                StudyController.ContainerScopingTestCase.class,
                ReportsController.ContainerScopingTestCase.class,
                SpecimenTablesProvider.TestCase.class);
    }

    @Override
    public @NotNull Collection<Supplier<Class<?>>> getIntegrationTestFactories()
    {
        List<Supplier<Class<?>>> list = new ArrayList<>(super.getIntegrationTestFactories());
        list.add(new JspTestCase("/org/labkey/study/model/DatasetImportTestCase.jsp"));
        return list;
    }

    @Override
    public @NotNull Set<Class<?>> getUnitTests()
    {
        return Set.of(
            DatasetDataWriter.TestCase.class,
            DatasetQueryView.TestCase.class,
            DefaultStudyDesignWriter.TestCase.class,
            ParticipantIdImportHelper.ParticipantIdTest.class,
            ReportsController.TestCase.class,
            SequenceNumImportHelper.SequenceNumTest.class,
            StudyImpl.DateMathTestCase.class
        );
    }

    @Override
    public void enumerateDocuments(SearchService.TaskIndexingQueue queue, Date modifiedSince)
    {
        StudyManager._enumerateDocuments(queue, modifiedSince);
    }
    
    @Override
    public void indexDeleted()
    {
        new SqlExecutor(StudySchema.getInstance().getSchema()).execute(SQLFragment.unsafe("UPDATE study.Participant SET LastIndexed = NULL"));
    }

    @Override
    public JSONObject getPageContextJson(ContainerUser context)
    {
        Container c = context.getContainer();
        Map<String, String> moduleProperties = getDefaultPageContextJson(c);
        StudyImpl study = StudyManager.getInstance().getStudy(c);
        StudyService studyService = StudyService.get();
        JSONObject ret = new JSONObject(moduleProperties);

        if (study != null)
        {
            JSONObject subject = new JSONObject();
            subject.put("tableName", studyService.getSubjectTableName(c));
            subject.put("nounSingular", studyService.getSubjectNounSingular(c));
            subject.put("nounPlural", studyService.getSubjectNounPlural(c));
            subject.put("columnName", studyService.getSubjectColumnName(c));

            ret.put("subject", subject);
            ret.put("timepointType", study.getTimepointType().name());
        }

        return ret;
    }

    public static class TestCase extends Assert
    {
        @Test
        public void testUsageMetrics()
        {
            List<String> metricNames = List.of(
                "studyCount",
                "datasetCount",
                "timepointType",
                "specimenContainerCount",
                "specimenVialCount",
                "managedThirdKeyCount",
                "thirdKeyCount",
                "thirdKeyDatasetsByType",
                "datasetsWithNullKeyColumns"
            );
            Map<String, Object> metrics = UsageReportingLevel.MothershipReportTestHelper.getModuleMetrics(UsageReportingLevel.ON, MODULE_NAME);
            assertTrue("Mothership report missing expected metrics", metrics.keySet().containsAll(metricNames));

            long total = ((Map<?, ?>) metrics.get("thirdKeyDatasetsByType")).values().stream().mapToLong(n -> ((Number) n).longValue()).sum();
            assertEquals("Counts by type should add up to thirdKeyCount", ((Number) metrics.get("thirdKeyCount")).longValue(), total);
        }

        @Test
        public void testThirdKeyDatasetsByType() throws Exception
        {
            User user = TestContext.get().getUser();
            StudyImpl study = StudyTestHelper.createStudy(user, TimepointType.DATE);
            try
            {
                Map<String, Long> expected = getThirdKeyDatasetsByType();
                int id = 1000;

                for (PropertyType type : List.of(PropertyType.DATE_TIME, PropertyType.DATE, PropertyType.TIME, PropertyType.DOUBLE,
                    PropertyType.FLOAT, PropertyType.DECIMAL, PropertyType.INTEGER, PropertyType.BOOLEAN, PropertyType.STRING))
                {
                    StudyTestHelper.createDataset(study, user, type, new DatasetDefinition.Builder("ds" + ++id).setDatasetId(id).setKeyPropertyName(StudyTestHelper.KEY_FIELD));
                    expected.merge(type.getXarName(), 1L, Long::sum);
                }

                // Key name differs in case from the field
                StudyTestHelper.createDataset(study, user, PropertyType.INTEGER, new DatasetDefinition.Builder("ds" + ++id).setDatasetId(id).setKeyPropertyName(StudyTestHelper.KEY_FIELD.toUpperCase()));
                expected.merge(PropertyType.INTEGER.getXarName(), 1L, Long::sum);

                StudyTestHelper.createDataset(study, user, PropertyType.STRING, new DatasetDefinition.Builder("ds" + ++id).setDatasetId(id).setUseTimeKeyField(true));
                expected.merge(TIME_KEY_TYPE, 1L, Long::sum);

                StudyTestHelper.createDataset(study, user, null, new DatasetDefinition.Builder("ds" + ++id).setDatasetId(id).setKeyPropertyName(StudyTestHelper.KEY_FIELD));
                expected.merge(UNKNOWN_KEY_TYPE, 1L, Long::sum);

                // Not counted: managed key, demographic, no additional key
                StudyTestHelper.createDataset(study, user, PropertyType.INTEGER, new DatasetDefinition.Builder("ds" + ++id).setDatasetId(id).setKeyPropertyName(StudyTestHelper.KEY_FIELD).setKeyManagementType(Dataset.KeyManagementType.RowId));
                StudyTestHelper.createDataset(study, user, PropertyType.INTEGER, new DatasetDefinition.Builder("ds" + ++id).setDatasetId(id).setDemographicData(true));
                StudyTestHelper.createDataset(study, user, PropertyType.INTEGER, new DatasetDefinition.Builder("ds" + ++id).setDatasetId(id));

                assertEquals(expected, getThirdKeyDatasetsByType());
            }
            finally
            {
                ContainerManager.delete(study.getContainer(), user);
            }
        }
    }
}
