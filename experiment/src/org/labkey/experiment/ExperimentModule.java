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
package org.labkey.experiment;

import com.google.common.base.Suppliers;
import org.apache.commons.lang3.math.NumberUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.json.JSONObject;
import org.labkey.api.admin.FolderSerializationRegistry;
import org.labkey.api.assay.AbstractAssayProvider;
import org.labkey.api.assay.AssayProvider;
import org.labkey.api.assay.AssayService;
import org.labkey.api.assay.transform.DataTransformService;
import org.labkey.api.attachments.AttachmentService;
import org.labkey.api.audit.AuditLogService;
import org.labkey.api.collections.LongHashMap;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerFilter;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.DbSchema;
import org.labkey.api.data.DbSchemaType;
import org.labkey.api.data.JdbcType;
import org.labkey.api.data.NameGenerator;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.SimpleFilter.FilterClause;
import org.labkey.api.data.SqlSelector;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TableSelector;
import org.labkey.api.data.UpgradeCode;
import org.labkey.api.defaults.DefaultValueService;
import org.labkey.api.exp.ExperimentException;
import org.labkey.api.exp.ExperimentRunType;
import org.labkey.api.exp.AbstractFileXarSource;
import org.labkey.api.exp.Lsid;
import org.labkey.api.exp.OntologyManager;
import org.labkey.api.exp.PropertyType;
import org.labkey.api.exp.api.DefaultExperimentDataHandler;
import org.labkey.api.exp.api.ExpData;
import org.labkey.api.exp.api.ExpDataClass;
import org.labkey.api.exp.api.ExpLineageService;
import org.labkey.api.exp.api.ExpMaterial;
import org.labkey.api.exp.api.ExpProtocol;
import org.labkey.api.exp.api.ExpRunAttachmentType;
import org.labkey.api.exp.api.ExpSampleType;
import org.labkey.api.exp.api.ExperimentJSONConverter;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.exp.api.SampleTypeDomainKind;
import org.labkey.api.exp.api.SampleTypeService;
import org.labkey.api.exp.api.StorageProvisioner;
import org.labkey.api.exp.property.DomainAuditProvider;
import org.labkey.api.exp.property.DomainUtil;
import org.labkey.api.exp.property.ExperimentProperty;
import org.labkey.api.exp.property.PropertyService;
import org.labkey.api.exp.property.SystemProperty;
import org.labkey.api.exp.query.ExpDataClassTable;
import org.labkey.api.exp.query.ExpSampleTypeTable;
import org.labkey.api.exp.query.ExpSchema;
import org.labkey.api.exp.query.SamplesSchema;
import org.labkey.api.exp.xar.LSIDRelativizer;
import org.labkey.api.exp.xar.LsidUtils;
import org.labkey.api.files.FileContentService;
import org.labkey.api.files.TableUpdaterFileListener;
import org.labkey.api.migration.DatabaseMigrationService;
import org.labkey.api.migration.ExperimentDeleteService;
import org.labkey.api.migration.MigrationTableHandler;
import org.labkey.api.module.ModuleContext;
import org.labkey.api.module.ModuleLoader;
import org.labkey.api.module.SpringModule;
import org.labkey.api.module.Summary;
import org.labkey.api.ontology.OntologyService;
import org.labkey.api.ontology.Quantity;
import org.labkey.api.ontology.Unit;
import org.labkey.api.pipeline.PipelineService;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.QueryService;
import org.labkey.api.search.SearchService;
import org.labkey.api.security.User;
import org.labkey.api.security.UserManager;
import org.labkey.api.security.roles.RoleManager;
import org.labkey.api.settings.AppProps;
import org.labkey.api.settings.OptionalFeatureFlag;
import org.labkey.api.settings.OptionalFeatureService;
import org.labkey.api.usageMetrics.ExperimentMetricArea;
import org.labkey.api.usageMetrics.SimpleMetricsService;
import org.labkey.api.usageMetrics.UsageMetricGroup;
import org.labkey.api.usageMetrics.UsageMetrics;
import org.labkey.api.usageMetrics.UsageMetricsService;
import org.labkey.api.util.GUID;
import org.labkey.api.util.JobRunner;
import org.labkey.api.util.JspTestCase;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.StringUtilsLabKey;
import org.labkey.api.util.SystemMaintenance;
import org.labkey.api.view.AlwaysAvailableWebPartFactory;
import org.labkey.api.view.BaseWebPartFactory;
import org.labkey.api.view.HttpView;
import org.labkey.api.view.JspView;
import org.labkey.api.view.Portal;
import org.labkey.api.view.ViewContext;
import org.labkey.api.view.WebPartFactory;
import org.labkey.api.view.WebPartView;
import org.labkey.api.view.template.WarningService;
import org.labkey.api.vocabulary.security.DesignVocabularyPermission;
import org.labkey.api.webdav.WebdavResource;
import org.labkey.api.webdav.WebdavService;
import org.labkey.api.writer.ContainerUser;
import org.labkey.experiment.api.AliasInsertHelper;
import org.labkey.experiment.api.DataClassDomainKind;
import org.labkey.experiment.api.DataColorManager;
import org.labkey.experiment.api.DataColorTable;
import org.labkey.experiment.api.DataMapDiffColumnTestCase;
import org.labkey.experiment.api.EdgeDiagnosticsTestCase;
import org.labkey.experiment.api.ExpDataClassImpl;
import org.labkey.experiment.api.ExpDataClassTableImpl;
import org.labkey.experiment.api.ExpDataClassType;
import org.labkey.experiment.api.ExpDataImpl;
import org.labkey.experiment.api.ExpDataTableImpl;
import org.labkey.experiment.api.ExpMaterialImpl;
import org.labkey.experiment.api.ExpMaterialTableImpl;
import org.labkey.experiment.api.ExpQCFlagTableImpl;
import org.labkey.experiment.api.ExpProtocolImpl;
import org.labkey.experiment.api.ExpSampleTypeImpl;
import org.labkey.experiment.api.ExpSampleTypeTableImpl;
import org.labkey.experiment.api.ExperimentServiceImpl;
import org.labkey.experiment.api.ExperimentStressTest;
import org.labkey.experiment.api.GraphAlgorithms;
import org.labkey.experiment.api.ImportAbortResourceTestCase;
import org.labkey.experiment.api.LineageTest;
import org.labkey.experiment.api.LogDataType;
import org.labkey.experiment.api.Protocol;
import org.labkey.experiment.api.SampleIndexDocumentTestCase;
import org.labkey.experiment.api.SampleMergeTestCase;
import org.labkey.experiment.api.SampleProvidedAmountAuditTestCase;
import org.labkey.experiment.api.SampleTypeFilterSuggestionProvider;
import org.labkey.experiment.api.SampleTypeServiceImpl;
import org.labkey.experiment.api.UniqueValueCounterTestCase;
import org.labkey.experiment.api.VocabularyDomainKind;
import org.labkey.experiment.api.data.ChildOfCompareType;
import org.labkey.experiment.api.data.ChildOfMethod;
import org.labkey.experiment.api.data.LineageCompareType;
import org.labkey.experiment.api.data.ParentOfCompareType;
import org.labkey.experiment.api.data.ParentOfMethod;
import org.labkey.experiment.api.property.DomainImpl;
import org.labkey.experiment.api.property.DomainPropertyImpl;
import org.labkey.experiment.api.property.LengthValidatorKind;
import org.labkey.experiment.api.property.LookupValidatorKind;
import org.labkey.experiment.api.property.PropertyServiceImpl;
import org.labkey.experiment.api.property.RangeValidatorKind;
import org.labkey.experiment.api.property.RegExValidatorKind;
import org.labkey.experiment.api.property.StorageNameGenerator;
import org.labkey.experiment.api.property.StorageProvisionerImpl;
import org.labkey.experiment.api.property.TextChoiceValidatorKind;
import org.labkey.experiment.controllers.exp.ExperimentController;
import org.labkey.experiment.controllers.property.PropertyController;
import org.labkey.experiment.defaults.DefaultValueServiceImpl;
import org.labkey.experiment.exp.api.ExpProtocolAttachmentType;
import org.labkey.experiment.exp.api.FilterProtocolInputCriteria;
import org.labkey.experiment.exp.property.DomainPropertyAuditProvider;
import org.labkey.experiment.lineage.ExpLineageServiceImpl;
import org.labkey.experiment.lineage.LineagePerfTest;
import org.labkey.experiment.pipeline.ExperimentPipelineProvider;
import org.labkey.experiment.pipeline.XarTestPipelineJob;
import org.labkey.experiment.samples.CrossFolderRunXarTestCase;
import org.labkey.experiment.samples.DataClassAttachmentExportImportTestCase;
import org.labkey.experiment.samples.DataClassFolderImporter;
import org.labkey.experiment.samples.DataClassFolderWriter;
import org.labkey.experiment.samples.SampleStatusFolderImporter;
import org.labkey.experiment.samples.SampleTimelineAuditProvider;
import org.labkey.experiment.samples.SampleTimelineMetadataDisplayColumn;
import org.labkey.experiment.samples.SampleTypeFolderImporter;
import org.labkey.experiment.samples.SampleTypeFolderWriter;
import org.labkey.experiment.samples.SubfolderSampleDataExportImportTestCase;
import org.labkey.experiment.security.DataClassDesignerRole;
import org.labkey.experiment.security.SampleTypeDesignerRole;
import org.labkey.experiment.types.TypesController;
import org.labkey.experiment.xar.FolderXarImporterFactory;
import org.labkey.experiment.xar.FolderXarWriterFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static org.labkey.api.data.ColumnRenderPropertiesImpl.STORAGE_UNIQUE_ID_CONCEPT_URI;
import static org.labkey.api.data.ColumnRenderPropertiesImpl.TEXT_CHOICE_CONCEPT_URI;
import static org.labkey.api.exp.api.ExperimentService.MODULE_NAME;
import static org.labkey.api.exp.query.ExpSchema.SAMPLE_FILES_TABLE;

public class ExperimentModule extends SpringModule
{
    private static final String SAMPLE_TYPE_WEB_PART_NAME = "Sample Types";
    private static final String PROTOCOL_WEB_PART_NAME = "Protocols";

    public static final String AMOUNT_AND_UNIT_UPGRADE_PROP = "AmountAndUnitAudit";
    public static final String TRANSACTION_ID_PROP = "AuditTransactionId";
    public static final String AUDIT_COUNT_PROP = "AuditRecordCount";
    public static final String EXPERIMENT_RUN_WEB_PART_NAME = "Experiment Runs";

    @Override
    public String getName()
    {
        return MODULE_NAME;
    }

    @Override
    public Double getSchemaVersion()
    {
        return 26.010;
    }

    @Nullable
    @Override
    public UpgradeCode getUpgradeCode()
    {
        return new ExperimentUpgradeCode();
    }

    @Override
    protected void init()
    {
        addController("experiment", ExperimentController.class);
        addController("experiment-types", TypesController.class);
        addController("property", PropertyController.class);
        ExperimentService.setInstance(new ExperimentServiceImpl());
        SampleTypeService.setInstance(new SampleTypeServiceImpl());
        DefaultValueServiceImpl defaultValueServiceImpl = new DefaultValueServiceImpl();
        DefaultValueService.setInstance(defaultValueServiceImpl);
        UserManager.addUserListener(new UserManager.UserListener()
        {
            @Override
            public void userDeletedFromSite(User user)
            {
                defaultValueServiceImpl.clearDefaultValues(user);
            }
        });
        StorageProvisioner.setInstance(StorageProvisionerImpl.get());
        ExpLineageService.setInstance(new ExpLineageServiceImpl());

        PropertyServiceImpl propertyServiceImpl = new PropertyServiceImpl();
        PropertyService.setInstance(propertyServiceImpl);
        UsageMetricsService.get().registerUsageMetrics(getName(), propertyServiceImpl);

        UsageMetricsService.get().registerUsageMetrics(getName(), FileLinkMetricsProvider.getInstance());

        UsageMetricsService.get().registerUsageMetrics(getName(), SpecialCharacterMetricsProvider.getInstance());

        UsageMetricsService.get().registerUsageMetrics(getName(), IllegalFieldNameMetricsProvider.getInstance());

        ExperimentProperty.register();
        SamplesSchema.register(this);
        ExpSchema.register(this);

        PropertyService.get().registerDomainKind(new SampleTypeDomainKind());
        PropertyService.get().registerDomainKind(new DataClassDomainKind());
        PropertyService.get().registerDomainKind(new VocabularyDomainKind());

        QueryService.get().addCompareType(new ChildOfCompareType());
        QueryService.get().addCompareType(new ParentOfCompareType());
        QueryService.get().addCompareType(new LineageCompareType());
        QueryService.get().registerMethod(ChildOfMethod.NAME, new ChildOfMethod(), JdbcType.BOOLEAN, 2, 3);
        QueryService.get().registerMethod(ParentOfMethod.NAME, new ParentOfMethod(), JdbcType.BOOLEAN, 2, 3);
        QueryService.get().addQueryListener(new ExperimentQueryChangeListener());
        QueryService.get().addQueryListener(new PropertyQueryChangeListener());
        QueryService.get().registerFilterSuggestionProvider(new SampleTypeFilterSuggestionProvider());

        PropertyService.get().registerValidatorKind(new RegExValidatorKind());
        PropertyService.get().registerValidatorKind(new RangeValidatorKind());
        PropertyService.get().registerValidatorKind(new LookupValidatorKind());
        PropertyService.get().registerValidatorKind(new LengthValidatorKind());
        PropertyService.get().registerValidatorKind(new TextChoiceValidatorKind());

        ExperimentService.get().registerExperimentDataHandler(new DefaultExperimentDataHandler());
        ExperimentService.get().registerProtocolInputCriteria(new FilterProtocolInputCriteria.Factory());
        ExperimentService.get().registerNameExpressionType("sampletype", "exp", "MaterialSource", "nameexpression");
        ExperimentService.get().registerNameExpressionType("aliquots", "exp", "MaterialSource", "aliquotnameexpression");
        ExperimentService.get().registerNameExpressionType("dataclass", "exp", "DataClass", "nameexpression");

        OptionalFeatureService.get().addExperimentalFeatureFlag(SAMPLE_FILES_TABLE, "Manage Unreferenced Sample Files",
                "Enable 'Unreferenced Sample Files' table to view and delete sample files that are no longer referenced by samples", false);

        OptionalFeatureService.get().addExperimentalFeatureFlag(NameGenerator.EXPERIMENTAL_ALLOW_GAP_COUNTER, "Allow gap with withCounter and rootSampleCount expression",
            "Check this option if gaps in the count generated by withCounter or rootSampleCount name expression are allowed.", true);
        OptionalFeatureService.get().addExperimentalFeatureFlag(AppProps.QUANTITY_COLUMN_SUFFIX_TESTING, "Quantity column suffix testing",
                "If a column name contains a \"__<unit>\" suffix, this feature allows for testing it as a Quantity display column", false);
        OptionalFeatureService.get().addExperimentalFeatureFlag(ExperimentService.EXPERIMENTAL_FEATURE_FROM_EXPANCESTORS, "SQL syntax: 'FROM EXPANCESTORS()'",
                "Support for querying lineage of experiment objects", false, true);
        OptionalFeatureService.get().addFeatureFlag(new OptionalFeatureFlag(ExpMaterialTableImpl.MATERIALIZE_AT_STARTUP_FLAG, "Rebuild sample type caches at startup",
                "Rebuild the cached copy of every sample type in the background after startup and when this is enabled, so the first reads of large sample types after a restart are fast. Adds database load for a few minutes after each restart.",
                false, false, OptionalFeatureService.FeatureType.Optional));
        OptionalFeatureService.get().addFeatureListener(ExpMaterialTableImpl.MATERIALIZE_AT_STARTUP_FLAG, (_, enabled) -> {
            if (enabled)
                JobRunner.getDefault().execute(ExpMaterialTableImpl::materializeAllAsync);
        });

        RoleManager.registerPermission(new DesignVocabularyPermission(), true);
        RoleManager.registerRole(new SampleTypeDesignerRole());
        RoleManager.registerRole(new DataClassDesignerRole());

        AttachmentService.get().registerAttachmentParentType(ExpRunAttachmentType.get());
        AttachmentService.get().registerAttachmentParentType(ExpProtocolAttachmentType.get());

        WebdavService.get().addExpDataProvider((path, container) -> ExperimentService.get().getAllExpDataByURL(path, container));
        ExperimentService.get().registerObjectReferencer(ExperimentServiceImpl.get());

        addModuleProperty(new LineageMaximumDepthModuleProperty(this));
        WarningService.get().register(new ExperimentWarningProvider());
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
        List<WebPartFactory> result = new ArrayList<>();

        BaseWebPartFactory runGroupsFactory = new BaseWebPartFactory(RunGroupWebPart.WEB_PART_NAME, WebPartFactory.LOCATION_BODY, WebPartFactory.LOCATION_RIGHT)
        {
            @Override
            public WebPartView<?> getWebPartView(@NotNull ViewContext portalCtx, @NotNull Portal.WebPart webPart)
            {
                return new RunGroupWebPart(portalCtx, WebPartFactory.LOCATION_RIGHT.equalsIgnoreCase(webPart.getLocation()), webPart);
            }
        };
        runGroupsFactory.addLegacyNames("Experiments", "Experiment", "Experiment Navigator", "Narrow Experiments");
        result.add(runGroupsFactory);

        BaseWebPartFactory runTypesFactory = new BaseWebPartFactory(RunTypeWebPart.WEB_PART_NAME, WebPartFactory.LOCATION_BODY, WebPartFactory.LOCATION_RIGHT)
        {
            @Override
            public WebPartView<?> getWebPartView(@NotNull ViewContext portalCtx, @NotNull Portal.WebPart webPart)
            {
                return new RunTypeWebPart();
            }
        };
        result.add(runTypesFactory);

        result.add(new ExperimentRunWebPartFactory());
        BaseWebPartFactory sampleTypeFactory = new BaseWebPartFactory(SAMPLE_TYPE_WEB_PART_NAME, WebPartFactory.LOCATION_BODY, WebPartFactory.LOCATION_RIGHT)
        {
            @Override
            public WebPartView<?> getWebPartView(@NotNull ViewContext portalCtx, @NotNull Portal.WebPart webPart)
            {
                return new SampleTypeWebPart(WebPartFactory.LOCATION_RIGHT.equalsIgnoreCase(webPart.getLocation()), portalCtx);
            }
        };
        sampleTypeFactory.addLegacyNames("Narrow Sample Sets", "Sample Sets");
        result.add(sampleTypeFactory);
        result.add(new AlwaysAvailableWebPartFactory("Samples Menu", false, false, WebPartFactory.LOCATION_MENUBAR) {
            @Override
            public WebPartView<?> getWebPartView(@NotNull ViewContext portalCtx, @NotNull Portal.WebPart webPart)
            {
                WebPartView<?> view = new JspView<>("/org/labkey/experiment/samplesAndAnalytes.jsp", webPart);
                view.setTitle("Samples");
                return view;
            }
        });

        result.add(new AlwaysAvailableWebPartFactory("Data Classes", false, false, WebPartFactory.LOCATION_BODY, WebPartFactory.LOCATION_RIGHT) {
            @Override
            public WebPartView<?> getWebPartView(@NotNull ViewContext portalCtx, @NotNull Portal.WebPart webPart)
            {
                return new DataClassWebPart(WebPartFactory.LOCATION_RIGHT.equalsIgnoreCase(webPart.getLocation()), portalCtx, webPart);
            }
        });

        BaseWebPartFactory narrowProtocolFactory = new BaseWebPartFactory(PROTOCOL_WEB_PART_NAME, WebPartFactory.LOCATION_RIGHT)
        {
            @Override
            public WebPartView<?> getWebPartView(@NotNull ViewContext portalCtx, @NotNull Portal.WebPart webPart)
            {
                return new ProtocolWebPart(WebPartFactory.LOCATION_RIGHT.equalsIgnoreCase(webPart.getLocation()), portalCtx);
            }
        };
        narrowProtocolFactory.addLegacyNames("Narrow Protocols");
        result.add(narrowProtocolFactory);

        return result;
    }

    private void addDataResourceResolver(String categoryName)
    {
        SearchService.get().addResourceResolver(categoryName, new SearchService.ResourceResolver()
        {
            @Override
            public WebdavResource resolve(@NotNull String resourceIdentifier)
            {
                ExpDataImpl data = ExpDataImpl.fromDocumentId(resourceIdentifier);
                if (data == null)
                    return null;

                return data.createIndexDocument(null);
            }

            @Override
            public Map<String, Object> getCustomSearchJson(User user, @NotNull String resourceIdentifier)
            {
                ExpDataImpl data = ExpDataImpl.fromDocumentId(resourceIdentifier);
                if (data == null)
                    return null;

                return ExperimentJSONConverter.serializeData(data, user, ExperimentJSONConverter.DEFAULT_SETTINGS).toMap();
            }

            @Override
            public Map<String, Map<String, Object>> getCustomSearchJsonMap(User user, @NotNull Collection<String> resourceIdentifiers)
            {
                Map<String, ExpData> idDataMap = ExpDataImpl.fromDocumentIds(resourceIdentifiers);
                if (idDataMap == null)
                    return null;

                Map<String, Map<String, Object>> searchJsonMap = new HashMap<>();
                for (String resourceIdentifier : idDataMap.keySet())
                    searchJsonMap.put(resourceIdentifier, ExperimentJSONConverter.serializeData(idDataMap.get(resourceIdentifier), user, ExperimentJSONConverter.DEFAULT_SETTINGS).toMap());
                return searchJsonMap;
            }
        });
    }

    private void addDataClassResourceResolver(String categoryName)
    {
        SearchService.get().addResourceResolver(categoryName, new SearchService.ResourceResolver(){
            @Override
            public Map<String, Object> getCustomSearchJson(User user, @NotNull String resourceIdentifier)
            {
                int rowId = NumberUtils.toInt(resourceIdentifier.replace(categoryName + ":", ""));
                if (rowId == 0)
                    return null;

                ExpDataClass dataClass = ExperimentService.get().getDataClass(rowId);
                if (dataClass == null)
                    return null;

                Map<String, Object> properties = ExperimentJSONConverter.serializeExpObject(dataClass, null, ExperimentJSONConverter.DEFAULT_SETTINGS, user).toMap();

                //Need to map to proper Icon
                properties.put("type", "dataClass" + (dataClass.getCategory() != null ? ":" + dataClass.getCategory() : ""));

                return properties;
            }
        });
    }

    private void addSampleTypeResourceResolver(String categoryName)
    {
        SearchService.get().addResourceResolver(categoryName, new SearchService.ResourceResolver(){
            @Override
            public Map<String, Object> getCustomSearchJson(User user, @NotNull String resourceIdentifier)
            {
                int rowId = NumberUtils.toInt(resourceIdentifier.replace(categoryName + ":", ""));
                if (rowId == 0)
                    return null;

                ExpSampleType sampleType = SampleTypeService.get().getSampleType(rowId);
                if (sampleType == null)
                    return null;

                Map<String, Object> properties = ExperimentJSONConverter.serializeExpObject(sampleType, null, ExperimentJSONConverter.DEFAULT_SETTINGS, user).toMap();

                //Need to map to proper Icon
                properties.put("type", "sampleSet");

                return properties;
            }
        });
    }

    private void addSampleResourceResolver(String categoryName)
    {
        SearchService.get().addResourceResolver(categoryName, new SearchService.ResourceResolver(){
            @Override
            public Map<String, Object> getCustomSearchJson(User user, @NotNull String resourceIdentifier)
            {
                int rowId = NumberUtils.toInt(resourceIdentifier.replace(categoryName + ":", ""));
                if (rowId == 0)
                    return null;

                ExpMaterial material = ExperimentService.get().getExpMaterial(rowId);
                if (material == null)
                    return null;

                return ExperimentJSONConverter.serializeMaterial(material, user, ExperimentJSONConverter.DEFAULT_SETTINGS).toMap();
            }

            @Override
            public Map<String, Map<String, Object>> getCustomSearchJsonMap(User user, @NotNull Collection<String> resourceIdentifiers)
            {
                Set<Long> rowIds = new HashSet<>();
                Map<Long, String> rowIdIdentifierMap = new LongHashMap<>();
                for (String resourceIdentifier : resourceIdentifiers)
                {
                    long rowId = NumberUtils.toLong(resourceIdentifier.replace(categoryName + ":", ""));
                    if (rowId != 0)
                    {
                        rowIds.add(rowId);
                        rowIdIdentifierMap.put(rowId, resourceIdentifier);
                    }
                }

                Map<String, Map<String, Object>> searchJsonMap = new HashMap<>();
                for (ExpMaterial material : ExperimentService.get().getExpMaterials(rowIds))
                {
                    searchJsonMap.put(
                        rowIdIdentifierMap.get(material.getRowId()),
                        ExperimentJSONConverter.serializeMaterial(material, user, ExperimentJSONConverter.DEFAULT_SETTINGS).toMap()
                    );
                }

                return searchJsonMap;
            }
        });
    }

    @Override
    public void startBackgroundThreads()
    {
        if (OptionalFeatureService.get().isFeatureEnabled(ExpMaterialTableImpl.MATERIALIZE_AT_STARTUP_FLAG))
            JobRunner.getDefault().execute(ExpMaterialTableImpl::materializeAllAsync);
    }

    @Override
    protected void startupAfterSpringConfig(ModuleContext moduleContext)
    {
        SimpleMetricsService simpleMetrics = SimpleMetricsService.get();
        simpleMetrics.describeFeatureAreas(ExperimentMetricArea.values());

        SearchService ss = SearchService.get();
//        ss.addSearchCategory(OntologyManager.conceptCategory);
        ss.addSearchCategory(ExpSampleTypeImpl.searchCategory);
        ss.addSearchCategory(ExpSampleTypeImpl.mediaSearchCategory);
        ss.addSearchCategory(ExpMaterialImpl.searchCategory);
        ss.addSearchCategory(ExpMaterialImpl.mediaSearchCategory);
        ss.addSearchCategory(ExpDataClassImpl.SEARCH_CATEGORY);
        ss.addSearchCategory(ExpDataClassImpl.MEDIA_SEARCH_CATEGORY);
        ss.addSearchCategory(ExpDataImpl.expDataCategory);
        ss.addSearchCategory(ExpDataImpl.expMediaDataCategory);
        ss.addSearchResultTemplate(new ExpDataImpl.DataSearchResultTemplate());
        addDataResourceResolver(ExpDataImpl.expDataCategory.getName());
        addDataResourceResolver(ExpDataImpl.expMediaDataCategory.getName());
        addDataClassResourceResolver(ExpDataClassImpl.SEARCH_CATEGORY.getName());
        addDataClassResourceResolver(ExpDataClassImpl.MEDIA_SEARCH_CATEGORY.getName());
        addSampleTypeResourceResolver(ExpSampleTypeImpl.searchCategory.getName());
        addSampleTypeResourceResolver(ExpSampleTypeImpl.mediaSearchCategory.getName());
        addSampleResourceResolver(ExpMaterialImpl.searchCategory.getName());
        addSampleResourceResolver(ExpMaterialImpl.mediaSearchCategory.getName());
        ss.addDocumentProvider(ExperimentServiceImpl.get());

        PipelineService.get().registerPipelineProvider(new ExperimentPipelineProvider(this));
        ExperimentService.get().registerExperimentRunTypeSource(container -> Collections.singleton(ExperimentRunType.ALL_RUNS_TYPE));
        ExperimentService.get().registerDataType(new LogDataType());

        AuditLogService.get().registerAuditType(new DomainAuditProvider());
        AuditLogService.get().registerAuditType(new DomainPropertyAuditProvider());
        AuditLogService.get().registerAuditType(new ExperimentAuditProvider());
        AuditLogService.get().registerAuditType(new SampleTypeAuditProvider());
        AuditLogService.get().registerAuditType(new SampleTimelineAuditProvider());

        DataColorManager.getInstance().registerHandler(SampleTypeServiceImpl.get());

        FileContentService fileContentService = FileContentService.get();
        if (null != fileContentService)
        {
            fileContentService.addFileListener(new ExpDataFileListener());
            fileContentService.addFileListener(new TableUpdaterFileListener(ExperimentService.get().getTinfoExperimentRun(), "FilePathRoot", TableUpdaterFileListener.Type.fileRootPath, "RowId"));
            fileContentService.addFileListener(new FileLinkFileListener());
        }
        ContainerManager.addContainerListener(new ContainerManager.ContainerListener()
        {
            @Override
            public void containerDeleted(Container c, User user)
            {
                try
                {
                    ExperimentService.get().deleteAllExpObjInContainer(c, user);
                }
                catch (ExperimentException ee)
                {
                    throw new RuntimeException(ee);
                }
            }
        },
        // This is in the Last group because when a container is deleted,
        // the Experiment listener needs to be called after the Study listener,
        // because Study needs the metadata held by Experiment to delete properly.
        // but it should be before the CoreContainerListener
        ContainerManager.ContainerListener.Order.Last);

        if (ModuleLoader.getInstance().shouldInsertData())
            SystemProperty.registerProperties();

        FolderSerializationRegistry folderRegistry = FolderSerializationRegistry.get();
        if (null != folderRegistry)
        {
            folderRegistry.addFactories(new FolderXarWriterFactory(), new FolderXarImporterFactory());
            folderRegistry.addWriterFactory(new SampleTypeFolderWriter.SampleTypeDesignWriter.Factory());
            folderRegistry.addWriterFactory(new SampleTypeFolderWriter.SampleTypeDataWriter.Factory());
            folderRegistry.addWriterFactory(new DataClassFolderWriter.DataClassDesignWriter.Factory());
            folderRegistry.addWriterFactory(new DataClassFolderWriter.DataClassDataWriter.Factory());
            folderRegistry.addImportFactory(new SampleTypeFolderImporter.Factory());
            folderRegistry.addImportFactory(new DataClassFolderImporter.Factory());
            folderRegistry.addImportFactory(new SampleStatusFolderImporter.Factory());
        }

        AttachmentService.get().registerAttachmentParentType(ExpDataClassType.get());

        WebdavService.get().addProvider(new ScriptsResourceProvider());

        SystemMaintenance.addTask(new FileLinkMetricsMaintenanceTask());
        SystemMaintenance.addTask(new SpecialCharacterMetricsMaintenanceTask());
        SystemMaintenance.addTask(new IllegalFieldNameMetricsMaintenanceTask());

        UsageMetricsService svc = UsageMetricsService.get();
        if (null != svc)
        {
            svc.registerUsageMetrics(getName(), metrics -> {

                DbSchema schema = ExperimentService.get().getSchema();
                if (AssayService.get() != null)
                {
                    UsageMetricGroup assayMetrics = metrics.group("assay", "Assay usage. Each assay provider name maps to protocolCount (designs, archived included), runCount, resultRowCount (null if the provider doesn't count), and implementingClass");
                    SQLFragment baseRunSQL = SQLFragment.unsafe("SELECT COUNT(*) FROM ").append(ExperimentService.get().getTinfoExperimentRun(), "r").unsafeAppend(" WHERE lsid LIKE ?");
                    SQLFragment baseProtocolSQL = SQLFragment.unsafe("SELECT * FROM ").append(ExperimentService.get().getTinfoProtocol(), "p").unsafeAppend(" WHERE lsid LIKE ? AND ApplicationType = ?");
                    for (AssayProvider assayProvider : AssayService.get().getAssayProviders())
                    {
                        UsageMetricGroup protocolMetrics = assayMetrics.group(assayProvider.getName());

                        // Run count across all assay designs of this type
                        SQLFragment runSQL = new SQLFragment(baseRunSQL);
                        runSQL.add(Lsid.namespaceLikeString(assayProvider.getRunLSIDPrefix()));
                        protocolMetrics.put("runCount", () -> new SqlSelector(schema, runSQL).getObject(Long.class));

                        // Number of assay designs of this type
                        SQLFragment protocolSQL = new SQLFragment(baseProtocolSQL);
                        protocolSQL.add(assayProvider.getProtocolPattern());
                        protocolSQL.add(ExpProtocol.ApplicationType.ExperimentRun.toString());
                        Supplier<List<Protocol>> protocols = Suppliers.memoize(() -> new SqlSelector(schema, protocolSQL).getArrayList(Protocol.class));
                        protocolMetrics.put("protocolCount", () -> protocols.get().size());

                        protocolMetrics.put("resultRowCount", () -> assayProvider.getResultRowCount(protocols.get().stream().map(ExpProtocolImpl::new).collect(Collectors.toList())));

                        // Primary implementation class
                        protocolMetrics.put("implementingClass", assayProvider::getClass);
                    }
                    assayMetrics.put("autoLinkedAssayCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) FROM exp.protocol EP JOIN exp.objectPropertiesView OP ON EP.lsid = OP.objecturi WHERE OP.propertyuri = 'terms.labkey.org#AutoCopyTargetContainer'")).getObject(Long.class), "Assay designs with auto-link to a study configured; archived included");
                    assayMetrics.put("protocolsWithTransformScriptCount", () -> new SqlSelector(schema, SQLFragment.unsafe(
                            "SELECT COUNT(*) FROM exp.protocol EP JOIN exp.objectPropertiesView OP ON EP.lsid = OP.objecturi WHERE OP.name = ? AND status = ?",
                            AbstractAssayProvider.TRANSFORM_SCRIPT_PROPERTY_NAME,
                            ExpProtocol.Status.Active.toString()
                    )).getObject(Long.class), "Active assay designs with at least one transform script");
                    assayMetrics.put("protocolsWithTransformScriptRunOnEditCount", () -> new SqlSelector(schema, SQLFragment.unsafe(
                            "SELECT COUNT(*) FROM exp.protocol EP JOIN exp.objectPropertiesView OP ON EP.lsid = OP.objecturi WHERE OP.name = ? AND status = ? AND OP.stringvalue LIKE ?",
                            AbstractAssayProvider.TRANSFORM_SCRIPT_PROPERTY_NAME,
                            ExpProtocol.Status.Active.toString(),
                            "%\"" + DataTransformService.TransformOperation.UPDATE + "\"%"
                    )).getObject(Long.class), "Active assay designs with a transform script that runs on update");
                    assayMetrics.put("protocolsWithTransformScriptRunOnImportCount", () -> new SqlSelector(schema, SQLFragment.unsafe(
                            "SELECT COUNT(*) FROM exp.protocol EP JOIN exp.objectPropertiesView OP ON EP.lsid = OP.objecturi WHERE OP.name = ? AND status = ? AND OP.stringvalue LIKE ?",
                            AbstractAssayProvider.TRANSFORM_SCRIPT_PROPERTY_NAME,
                            ExpProtocol.Status.Active.toString(),
                            "%\"" + DataTransformService.TransformOperation.INSERT + "\"%"
                    )).getObject(Long.class), "Active assay designs with a transform script that runs on import");

                    // GitHub Issue #159: approximate count of assay designs whose transform scripts aren't in an
                    // @scripts directory. This is done in SQL instead of parsing each script so there are some caveats
                    // for cases that aren't counted:
                    // 1. Any path containing "@scripts" matches, so a script in a sibling container's @scripts looks compliant here but is rejected on save.
                    // 2. Undercounts designs with a MIX of compliant and non-compliant scripts
                    assayMetrics.put("protocolsWithTransformScriptNotInScriptsDirCount", () -> new SqlSelector(schema, SQLFragment.unsafe(
                            "SELECT COUNT(*) FROM exp.protocol EP JOIN exp.objectPropertiesView OP ON EP.lsid = OP.objecturi WHERE OP.name = ? AND status = ? AND OP.stringvalue NOT LIKE ?",
                            AbstractAssayProvider.TRANSFORM_SCRIPT_PROPERTY_NAME,
                            ExpProtocol.Status.Active.toString(),
                            "%" + FileContentService.SCRIPTS_LINK + "%"
                    )).getObject(Long.class), "Active assay designs with no transform script path containing @scripts; approximate");

                    assayMetrics.put("standardAssayWithPlateSupportCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) FROM exp.protocol EP JOIN exp.objectPropertiesView OP ON EP.lsid = OP.objecturi WHERE OP.name = 'PlateMetadata' AND floatValue = 1")).getObject(Long.class), "Assay designs with plate support enabled; archived included");
                    SQLFragment runsWithPlateSQL = SQLFragment.unsafe("""
                        SELECT COUNT(*) FROM exp.experimentrun r
                            INNER JOIN exp.object o ON o.objectUri = r.lsid
                            INNER JOIN exp.objectproperty op ON op.objectId = o.objectId
                        WHERE op.propertyid IN (
                            SELECT propertyid FROM exp.propertydescriptor WHERE name = ? AND lookupquery = ?
                    )""");
                    assayMetrics.put("standardAssayRunsWithPlateTemplate", () -> new SqlSelector(schema, new SQLFragment(runsWithPlateSQL).add("PlateTemplate").add("PlateTemplate")).getObject(Long.class), "Assay runs with a plate template selected");
                    assayMetrics.put("standardAssayRunsWithPlateSet", () -> new SqlSelector(schema, new SQLFragment(runsWithPlateSQL).add("PlateSet").add("PlateSet")).getObject(Long.class), "Assay runs with a plate set selected");

                    assayMetrics.put("assayRunsFileColumnCount", () -> new SqlSelector(schema, SQLFragment.unsafe("""
                        SELECT COUNT(DISTINCT DD.DomainURI) FROM
                             exp.PropertyDescriptor D\s
                                 JOIN exp.PropertyDomain PD ON D.propertyId = PD.propertyid
                                 JOIN exp.DomainDescriptor DD on PD.domainID = DD.domainId
                        WHERE DD.domainUri LIKE ? AND D.rangeURI = ?""", "urn:lsid:%:" + ExpProtocol.AssayDomainTypes.Run.getPrefix() + ".%", PropertyType.FILE_LINK.getTypeUri())).getObject(Long.class), "Assay designs whose run fields include a File field; counts designs, not fields");

                    assayMetrics.put("assayResultsFileColumnCount", () -> new SqlSelector(schema, SQLFragment.unsafe("""
                        SELECT COUNT(DISTINCT DD.DomainURI) FROM
                             exp.PropertyDescriptor D\s
                                 JOIN exp.PropertyDomain PD ON D.propertyId = PD.propertyid
                                 JOIN exp.DomainDescriptor DD on PD.domainID = DD.domainId
                        WHERE DD.domainUri LIKE ? AND D.rangeURI = ?""", "urn:lsid:%:" + ExpProtocol.AssayDomainTypes.Result.getPrefix() + ".%", PropertyType.FILE_LINK.getTypeUri())).getObject(Long.class), "Assay designs whose result fields include a File field; counts designs, not fields");

                    // metric to count the number of Luminex and Standard assay runs that were imported with > 1 data file
                    assayMetrics.put("assayRunsWithMultipleInputFiles", () -> new SqlSelector(schema, SQLFragment.unsafe("""
                        SELECT COUNT(*) FROM (
                            SELECT sourceapplicationid, COUNT(*) AS count FROM exp.data
                            WHERE lsid NOT LIKE '%:RelatedFile.%' AND sourceapplicationid IN (
                                SELECT rowid FROM exp.protocolapplication
                                WHERE lsid LIKE '%:SimpleProtocol.CoreStep' AND (protocollsid LIKE '%:LuminexAssayProtocol.%' OR protocollsid LIKE '%:GeneralAssayProtocol.%')
                            )
                            GROUP BY sourceapplicationid
                        ) x WHERE count > 1""")).getObject(Long.class), "Luminex and Standard assay runs imported with more than one data file");

                    UsageMetricGroup sampleLookupCountMetrics = assayMetrics.group("sampleLookupCount", "Assay fields that look up samples, by batch, run, and result domain; resultDomainWithMultiple counts result domains with more than one");
                    SQLFragment baseAssaySampleLookupSQL = SQLFragment.unsafe("SELECT COUNT(*) FROM exp.propertydescriptor WHERE (lookupschema = 'samples' OR (lookupschema = 'exp' AND lookupquery =  'Materials')) AND propertyuri LIKE ?");

                    SQLFragment batchAssaySampleLookupSQL = new SQLFragment(baseAssaySampleLookupSQL);
                    batchAssaySampleLookupSQL.add("urn:lsid:%:" + ExpProtocol.AssayDomainTypes.Batch.getPrefix() + ".%");
                    sampleLookupCountMetrics.put("batchDomain", () -> new SqlSelector(schema, batchAssaySampleLookupSQL).getObject(Long.class));

                    SQLFragment runAssaySampleLookupSQL = new SQLFragment(baseAssaySampleLookupSQL);
                    runAssaySampleLookupSQL.add("urn:lsid:%:" + ExpProtocol.AssayDomainTypes.Run.getPrefix() + ".%");
                    sampleLookupCountMetrics.put("runDomain", () -> new SqlSelector(schema, runAssaySampleLookupSQL).getObject(Long.class));

                    SQLFragment resultAssaySampleLookupSQL = new SQLFragment(baseAssaySampleLookupSQL);
                    resultAssaySampleLookupSQL.add("urn:lsid:%:" + ExpProtocol.AssayDomainTypes.Result.getPrefix() + ".%");
                    sampleLookupCountMetrics.put("resultDomain", () -> new SqlSelector(schema, resultAssaySampleLookupSQL).getObject(Long.class));

                    SQLFragment resultAssayMultipleSampleLookupSQL = SQLFragment.unsafe(
                            """
                                    SELECT COUNT(*) FROM (
                                        SELECT PD.domainid, COUNT(*) AS PropCount
                                        FROM exp.propertydescriptor D
                                            JOIN exp.PropertyDomain PD ON D.propertyId = PD.propertyid
                                        WHERE (lookupschema = 'samples' OR (lookupschema = 'exp' AND lookupquery = 'Materials'))
                                            AND propertyuri LIKE ?
                                        GROUP BY PD.domainid
                                    ) X WHERE X.PropCount > 1"""
                    );
                    resultAssayMultipleSampleLookupSQL.add("urn:lsid:%:" + ExpProtocol.AssayDomainTypes.Result.getPrefix() + ".%");
                    sampleLookupCountMetrics.put("resultDomainWithMultiple", () -> new SqlSelector(schema, resultAssayMultipleSampleLookupSQL).getObject(Long.class));


                    // Putting these metrics at the same level as the other BooleanColumnCount metrics (e.g., sampleTypeWithBooleanColumnCount)
                    metrics.put("assayResultWithBooleanColumnCount", () -> new SqlSelector(schema, SQLFragment.unsafe("""
                            SELECT COUNT(DISTINCT DD.DomainURI) FROM
                                 exp.PropertyDescriptor D\s
                                     JOIN exp.PropertyDomain PD ON D.propertyId = PD.propertyid
                                     JOIN exp.DomainDescriptor DD on PD.domainID = DD.domainId
                            WHERE D.propertyURI LIKE ? AND D.rangeURI = ?""", "urn:lsid:%:" + ExpProtocol.AssayDomainTypes.Result.getPrefix() + ".%", PropertyType.BOOLEAN.getTypeUri())).getObject(Long.class), "Assay designs whose result fields include a Boolean field");

                    metrics.put("assayRunWithBooleanColumnCount", () -> new SqlSelector(schema, SQLFragment.unsafe("""
                            SELECT COUNT(DISTINCT DD.DomainURI) FROM
                                 exp.PropertyDescriptor D\s
                                     JOIN exp.PropertyDomain PD ON D.propertyId = PD.propertyid
                                     JOIN exp.DomainDescriptor DD on PD.domainID = DD.domainId
                            WHERE D.propertyURI LIKE ? AND D.rangeURI = ?""", "urn:lsid:%:" + ExpProtocol.AssayDomainTypes.Run.getPrefix() + ".%", PropertyType.BOOLEAN.getTypeUri())).getObject(Long.class), "Assay designs whose run fields include a Boolean field");
                }

                metrics.put("autoLinkedSampleSetCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) FROM exp.materialsource WHERE autoLinkTargetContainer IS NOT NULL")).getObject(Long.class), "Sample types with auto-link to a study configured");
                metrics.put("sampleSetCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) FROM exp.materialsource")).getObject(Long.class), "Sample types");

                Supplier<Collection<Map<String, Object>>> numSampleCounts = Suppliers.memoize(() -> new SqlSelector(schema, SQLFragment.unsafe("""
                        SELECT totalCount, numberNameCount FROM
                                    (SELECT cpastype, COUNT(*) AS totalCount from exp.material GROUP BY cpastype) t
                                JOIN
                                    (SELECT cpastype, COUNT(*) AS numberNameCount FROM exp.material m WHERE m.name SIMILAR TO '[0-9.]*' GROUP BY cpastype) ns
                                ON t.cpastype = ns.cpastype""")).getMapCollection());
                metrics.put("sampleSetWithNumberNamesCount", () -> numSampleCounts.get().size(), "Sample types with at least one sample named only with digits and periods; untyped materials count as one more type");
                metrics.put("sampleSetWithOnlyNumberNamesCount", () -> numSampleCounts.get().stream().filter(
                        map -> (Long) map.get("totalCount") > 0 && map.get("totalCount").equals(map.get("numberNameCount"))
                ).count(), "Sample types whose sample names are all digits and periods");

                metrics.put("sampleCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) FROM exp.material")).getObject(Long.class), "Samples, aliquots included, plus untyped materials");
                metrics.put("aliquotCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) FROM exp.material where aliquotedfromlsid IS NOT NULL")).getObject(Long.class), "Aliquots");
                metrics.put("sampleNullAmountCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) FROM exp.material WHERE storedamount IS NULL")).getObject(Long.class), "Samples and untyped materials with no stored amount; aliquots included");
                metrics.put("sampleNegativeAmountCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) FROM exp.material WHERE storedamount < 0")).getObject(Long.class), "Samples and untyped materials with a negative stored amount");
                metrics.put("sampleUnitsDifferCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) from exp.material m JOIN exp.materialSource s ON m.materialsourceid = s.rowid WHERE m.units != s.metricunit")).getObject(Long.class), "Samples whose units differ from their sample type's metric unit; null units on either side not counted");
                metrics.put("sampleTypesWithoutUnitsCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) from exp.materialSource WHERE category IS NULL AND metricunit IS NULL")).getObject(Long.class), "Uncategorized sample types with no metric unit; categorized types such as media excluded");
                metrics.put("sampleTypesWithMassTypeUnit", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) from exp.materialSource WHERE category IS NULL AND metricunit IN ('kg', 'g', 'mg', 'ug', 'ng')")).getObject(Long.class), "Uncategorized sample types with a mass metric unit (kg, g, mg, ug, ng)");
                metrics.put("sampleTypesWithVolumeTypeUnit", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) from exp.materialSource WHERE category IS NULL AND metricunit IN ('L', 'mL', 'uL')")).getObject(Long.class), "Uncategorized sample types with a volume metric unit (L, mL, uL)");
                metrics.put("sampleTypesWithCountTypeUnit", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) from exp.materialSource WHERE category IS NULL AND metricunit = ?", "unit")).getObject(Long.class), "Uncategorized sample types with the count metric unit 'unit'");

                UsageMetricGroup sampleColorMetrics = metrics.group("sampleColors", "Sample color usage; only colorCount is reported when no colors exist");
                Supplier<Long> colorCount = Suppliers.memoize(() -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) FROM exp.datacolors")).getObject(Long.class));
                sampleColorMetrics.put("colorCount", colorCount, "Sample colors defined, archived included");
                UsageMetrics colorDetailMetrics = sampleColorMetrics.reportedIf(() -> colorCount.get() > 0);
                colorDetailMetrics.put("archivedColorCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) FROM exp.datacolors WHERE archived = ?", true)).getObject(Long.class), "Archived sample colors");
                colorDetailMetrics.put("samplesWithColorCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) FROM exp.material WHERE expmaterialcolor IS NOT NULL")).getObject(Long.class), "Samples with a color assigned");
                colorDetailMetrics.put("samplesWithArchivedColorCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) FROM exp.material m JOIN exp.datacolors dc ON m.expmaterialcolor = dc.rowid WHERE dc.archived = ?", true)).getObject(Long.class), "Samples assigned a color that is now archived");

                colorDetailMetrics.put("sampleTypesWithColorsEnabledCount", () -> new SqlSelector(schema, SQLFragment.unsafe(
                        "SELECT COUNT(*) FROM exp.materialsource ms WHERE EXISTS (" +
                                "SELECT 1 FROM exp.datacolors dc WHERE dc.container = ms.container AND dc.archived = ? AND NOT EXISTS (" +
                                "SELECT 1 FROM exp.datatypecolorexclusion e WHERE e.datatype = ? AND e.datatyperowid = ms.rowid AND e.colorrowid = dc.rowid))",
                        false, ExperimentService.DataTypeForExclusion.SampleType.name())).getObject(Long.class), "Sample types whose folder has at least one active color not excluded for the type");
                colorDetailMetrics.put("sampleTypesWithColorsDisabledCount", () -> new SqlSelector(schema, SQLFragment.unsafe(
                        "SELECT COUNT(DISTINCT datatyperowid) FROM exp.datatypecolorexclusion WHERE datatype = ?")
                        .add(ExperimentService.DataTypeForExclusion.SampleType.name())).getObject(Long.class), "Sample types with at least one color excluded, not necessarily all");

                metrics.put("duplicateSampleMaterialNameCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) as duplicateCount FROM " +
                        "(SELECT name, cpastype FROM exp.material WHERE cpastype <> 'Material' GROUP BY name, cpastype HAVING COUNT(*) > 1) d")).getObject(Long.class), "Names used by more than one sample within a sample type; counts names, not samples");
                metrics.put("duplicateSpecimenMaterialNameCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) as duplicateCount FROM " +
                        "(SELECT name, cpastype FROM exp.material WHERE cpastype = 'Material' GROUP BY name, cpastype HAVING COUNT(*) > 1) d")).getObject(Long.class), "Names used by more than one untyped material, such as specimens; counts names, not materials");
                SQLFragment duplicateCaseInsensitiveSampleNameCountSql = SQLFragment.unsafe("""
                        SELECT COUNT(*) FROM
                            (
                                SELECT 1 AS found
                                FROM exp.material
                                WHERE materialsourceid IS NOT NULL
                                GROUP BY LOWER(name), materialsourceid
                                HAVING COUNT(*) > 1
                            ) AS duplicates
                        """);
                SQLFragment duplicateCaseInsensitiveDataNameCountSql = SQLFragment.unsafe("""
                        SELECT COUNT(*) FROM
                            (
                                SELECT 1 AS found
                                FROM exp.data
                                WHERE classid IS NOT NULL
                                GROUP BY LOWER(name), classid
                                HAVING COUNT(*) > 1
                            ) AS duplicates
                        """);
                metrics.put("duplicateCaseInsensitiveSampleNameCount", () -> new SqlSelector(schema, duplicateCaseInsensitiveSampleNameCountSql).getObject(Long.class), "Names used more than once within a sample type ignoring case, exact duplicates included; counts names, not samples");
                metrics.put("duplicateCaseInsensitiveDataNameCount", () -> new SqlSelector(schema, duplicateCaseInsensitiveDataNameCountSql).getObject(Long.class), "Names used more than once within a data class ignoring case, exact duplicates included; counts names, not rows");

                metrics.put("dataClassCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) FROM exp.dataclass")).getObject(Long.class), "Data classes, including source types and Biologics registry and media types");
                metrics.put("dataClassRowCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) FROM exp.data WHERE classid IN (SELECT rowid FROM exp.dataclass)")).getObject(Long.class), "Data class rows");
                metrics.put("dataWithDataParentsCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(DISTINCT d.sourceApplicationId) FROM exp.data d\n" +
                        "JOIN exp.datainput di ON di.targetapplicationid = d.sourceapplicationid")).getObject(Long.class), "Protocol steps that both produced data and consumed data inputs; approximates derivations from data parents, counting steps, not data");

                Supplier<Collection<Map<String, Object>>> numDataClassObjectsCounts = Suppliers.memoize(() -> new SqlSelector(schema, SQLFragment.unsafe("""
                        SELECT totalCount, numberNameCount FROM
                                    (SELECT cpastype, COUNT(*) AS totalCount from exp.data GROUP BY cpastype) t
                                JOIN
                                    (SELECT cpastype, COUNT(*) AS numberNameCount FROM exp.data m WHERE m.name SIMILAR TO '[0-9.]*' GROUP BY cpastype) ns
                                ON t.cpastype = ns.cpastype""")).getMapCollection());
                metrics.put("dataClassWithNumberNamesCount", () -> numDataClassObjectsCounts.get().size(), "Data types with at least one row named only with digits and periods; includes non-data-class data such as files");
                metrics.put("dataClassWithOnlyNumberNamesCount", () -> numDataClassObjectsCounts.get().stream().filter(map ->
                        (Long) map.get("totalCount") > 0 && map.get("totalCount").equals(map.get("numberNameCount"))).count(), "Data types whose names are all digits and periods; includes non-data-class data such as files");

                metrics.put("ontologyPrincipalConceptCodeCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) FROM exp.propertydescriptor WHERE principalconceptcode IS NOT NULL")).getObject(Long.class), "Fields with a principal ontology concept code");
                metrics.put("ontologyLookupColumnCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) FROM exp.propertydescriptor WHERE concepturi = ?", OntologyService.conceptCodeConceptURI)).getObject(Long.class), "Ontology lookup fields");
                metrics.put("ontologyConceptSubtreeCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) FROM exp.propertydescriptor WHERE conceptsubtree IS NOT NULL")).getObject(Long.class), "Fields restricted to an ontology concept subtree");
                metrics.put("ontologyConceptImportColumnCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) FROM exp.propertydescriptor WHERE conceptimportcolumn IS NOT NULL")).getObject(Long.class), "Fields with an ontology concept import field set");
                metrics.put("ontologyConceptLabelColumnCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) FROM exp.propertydescriptor WHERE conceptlabelcolumn IS NOT NULL")).getObject(Long.class), "Fields with an ontology concept label field set");

                metrics.put("scannableColumnCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) FROM exp.propertydescriptor WHERE scannable = ?", true)).getObject(Long.class), "Fields marked scannable");
                metrics.put("uniqueIdColumnCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) FROM exp.propertydescriptor WHERE concepturi = ?", STORAGE_UNIQUE_ID_CONCEPT_URI)).getObject(Long.class), "Unique ID fields");
                metrics.put("sampleTypeWithUniqueIdCount", () -> new SqlSelector(schema, SQLFragment.unsafe("""
                        SELECT COUNT(DISTINCT DD.DomainURI) FROM
                             exp.PropertyDescriptor D\s
                                 JOIN exp.PropertyDomain PD ON D.propertyId = PD.propertyid
                                 JOIN exp.DomainDescriptor DD on PD.domainID = DD.domainId
                        WHERE D.conceptURI = ?""", STORAGE_UNIQUE_ID_CONCEPT_URI)).getObject(Long.class), "Domains with a Unique ID field; in practice sample types");

                metrics.put("fileColumnCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) FROM exp.propertydescriptor WHERE rangeURI = ?", PropertyType.FILE_LINK.getTypeUri())).getObject(Long.class), "File fields across all domains");
                metrics.put("sampleTypeWithFileColumnCount", () -> new SqlSelector(schema, SQLFragment.unsafe("""
                        SELECT COUNT(DISTINCT DD.DomainURI) FROM
                             exp.PropertyDescriptor D\s
                                 JOIN exp.PropertyDomain PD ON D.propertyId = PD.propertyid
                                 JOIN exp.DomainDescriptor DD on PD.domainID = DD.domainId
                        WHERE DD.storageSchemaName = ? AND D.rangeURI = ?""", SampleTypeDomainKind.PROVISIONED_SCHEMA_NAME, PropertyType.FILE_LINK.getTypeUri())).getObject(Long.class), "Sample types with at least one File field");
                metrics.put("sampleTypeWithBooleanColumnCount", () -> new SqlSelector(schema, SQLFragment.unsafe("""
                        SELECT COUNT(DISTINCT DD.DomainURI) FROM
                             exp.PropertyDescriptor D\s
                                 JOIN exp.PropertyDomain PD ON D.propertyId = PD.propertyid
                                 JOIN exp.DomainDescriptor DD on PD.domainID = DD.domainId
                        WHERE DD.storageSchemaName = ? AND D.rangeURI = ?""", SampleTypeDomainKind.PROVISIONED_SCHEMA_NAME, PropertyType.BOOLEAN.getTypeUri())).getObject(Long.class), "Sample types with at least one Boolean field");
                metrics.put("sampleTypeWithMultiValueColumnCount", () -> new SqlSelector(schema, SQLFragment.unsafe("""
                        SELECT COUNT(DISTINCT DD.DomainURI) FROM
                             exp.PropertyDescriptor D\s
                                 JOIN exp.PropertyDomain PD ON D.propertyId = PD.propertyid
                                 JOIN exp.DomainDescriptor DD on PD.domainID = DD.domainId
                        WHERE DD.storageSchemaName = ? AND D.rangeURI = ?""", SampleTypeDomainKind.PROVISIONED_SCHEMA_NAME, PropertyType.MULTI_CHOICE.getTypeUri())).getObject(Long.class), "Sample types with at least one multi-value Text Choice field");

                metrics.put("sampleTypeAliquotSpecificField", () -> new SqlSelector(schema, SQLFragment.unsafe("""
                        SELECT COUNT(DISTINCT D.PropertyURI) FROM
                             exp.PropertyDescriptor D\s
                                 JOIN exp.PropertyDomain PD ON D.propertyId = PD.propertyid
                                 JOIN exp.DomainDescriptor DD on PD.domainID = DD.domainId
                        WHERE DD.storageSchemaName = ? AND D.derivationDataScope = ?""", SampleTypeDomainKind.PROVISIONED_SCHEMA_NAME, ExpSchema.DerivationDataScopeType.ChildOnly.name())).getObject(Long.class), "Sample type fields that apply only to aliquots");
                metrics.put("sampleTypeParentOnlyField", () -> new SqlSelector(schema, SQLFragment.unsafe("""
                        SELECT COUNT(DISTINCT D.PropertyURI) FROM
                             exp.PropertyDescriptor D\s
                                 JOIN exp.PropertyDomain PD ON D.propertyId = PD.propertyid
                                 JOIN exp.DomainDescriptor DD on PD.domainID = DD.domainId
                        WHERE DD.storageSchemaName = ? AND (D.derivationDataScope = ? OR D.derivationDataScope IS NULL)""", SampleTypeDomainKind.PROVISIONED_SCHEMA_NAME, ExpSchema.DerivationDataScopeType.ParentOnly.name())).getObject(Long.class), "Sample type fields that apply only to parent samples, including fields with no aliquot setting");
                metrics.put("sampleTypeParentAndAliquotField", () -> new SqlSelector(schema, SQLFragment.unsafe("""
                        SELECT COUNT(DISTINCT D.PropertyURI) FROM
                             exp.PropertyDescriptor D\s
                                 JOIN exp.PropertyDomain PD ON D.propertyId = PD.propertyid
                                 JOIN exp.DomainDescriptor DD on PD.domainID = DD.domainId
                        WHERE DD.storageSchemaName = ? AND D.derivationDataScope = ?""", SampleTypeDomainKind.PROVISIONED_SCHEMA_NAME, ExpSchema.DerivationDataScopeType.All.name())).getObject(Long.class), "Sample type fields that apply to both parent samples and aliquots");

                metrics.put("attachmentColumnCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) FROM exp.propertydescriptor WHERE rangeURI = ?", PropertyType.ATTACHMENT.getTypeUri())).getObject(Long.class), "Attachment fields across all domains");
                metrics.put("dataClassWithAttachmentColumnCount", () -> new SqlSelector(schema, SQLFragment.unsafe("""
                        SELECT COUNT(DISTINCT DD.DomainURI) FROM
                             exp.PropertyDescriptor D\s
                                 JOIN exp.PropertyDomain PD ON D.propertyId = PD.propertyid
                                 JOIN exp.DomainDescriptor DD on PD.domainID = DD.domainId
                        WHERE DD.storageSchemaName = ? AND D.rangeURI = ?""", DataClassDomainKind.PROVISIONED_SCHEMA_NAME, PropertyType.ATTACHMENT.getTypeUri())).getObject(Long.class), "Data classes with at least one Attachment field");
                metrics.put("dataClassWithBooleanColumnCount", () -> new SqlSelector(schema, SQLFragment.unsafe("""
                        SELECT COUNT(DISTINCT DD.DomainURI) FROM
                             exp.PropertyDescriptor D\s
                                 JOIN exp.PropertyDomain PD ON D.propertyId = PD.propertyid
                                 JOIN exp.DomainDescriptor DD on PD.domainID = DD.domainId
                        WHERE DD.storageSchemaName = ? AND D.rangeURI = ?""", DataClassDomainKind.PROVISIONED_SCHEMA_NAME, PropertyType.BOOLEAN.getTypeUri())).getObject(Long.class), "Data classes with at least one Boolean field");
                metrics.put("dataClassWithMultiValueColumnCount", () -> new SqlSelector(schema, SQLFragment.unsafe("""
                        SELECT COUNT(DISTINCT DD.DomainURI) FROM
                             exp.PropertyDescriptor D\s
                                 JOIN exp.PropertyDomain PD ON D.propertyId = PD.propertyid
                                 JOIN exp.DomainDescriptor DD on PD.domainID = DD.domainId
                        WHERE DD.storageSchemaName = ? AND D.rangeURI = ?""", DataClassDomainKind.PROVISIONED_SCHEMA_NAME, PropertyType.MULTI_CHOICE.getTypeUri())).getObject(Long.class), "Data classes with at least one multi-value Text Choice field");

                metrics.put("textChoiceColumnCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) FROM exp.propertydescriptor WHERE concepturi = ?", TEXT_CHOICE_CONCEPT_URI)).getObject(Long.class), "Single-value Text Choice fields");
                metrics.put("multiValueTextChoiceColumnCount", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) FROM exp.propertydescriptor WHERE rangeuri = ?", PropertyType.MULTI_CHOICE.getTypeUri())).getObject(Long.class), "Multi-value Text Choice fields");

                metrics.put("domainsWithDateTimeColumnCount", () -> new SqlSelector(schema, SQLFragment.unsafe("""
                        SELECT COUNT(DISTINCT DD.DomainURI) FROM
                             exp.PropertyDescriptor D\s
                                 JOIN exp.PropertyDomain PD ON D.propertyId = PD.propertyid
                                 JOIN exp.DomainDescriptor DD on PD.domainID = DD.domainId
                        WHERE D.rangeURI = ?""", PropertyType.DATE_TIME.getTypeUri())).getObject(Long.class), "Domains of any kind with a DateTime field");

                metrics.put("domainsWithDateColumnCount", () -> new SqlSelector(schema, SQLFragment.unsafe("""
                        SELECT COUNT(DISTINCT DD.DomainURI) FROM
                             exp.PropertyDescriptor D\s
                                 JOIN exp.PropertyDomain PD ON D.propertyId = PD.propertyid
                                 JOIN exp.DomainDescriptor DD on PD.domainID = DD.domainId
                        WHERE D.rangeURI = ?""", PropertyType.DATE.getTypeUri())).getObject(Long.class), "Domains of any kind with a Date field");

                metrics.put("domainsWithTimeColumnCount", () -> new SqlSelector(schema, SQLFragment.unsafe("""
                        SELECT COUNT(DISTINCT DD.DomainURI) FROM
                             exp.PropertyDescriptor D\s
                                 JOIN exp.PropertyDomain PD ON D.propertyId = PD.propertyid
                                 JOIN exp.DomainDescriptor DD on PD.domainID = DD.domainId
                        WHERE D.rangeURI = ?""", PropertyType.TIME.getTypeUri())).getObject(Long.class), "Domains of any kind with a Time field");

                metrics.put("maxObjectObjectId", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT MAX(ObjectId) FROM exp.Object")).getObject(Long.class), "Highest exp.Object id; proxy for experiment objects ever created", UsageMetrics.Kind.CUMULATIVE);
                metrics.put("maxMaterialRowId", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT MAX(RowId) FROM exp.Material")).getObject(Long.class), "Highest material row id; proxy for samples ever created", UsageMetrics.Kind.CUMULATIVE);

                metrics.put("domainFieldsWithContainerAlias", () -> new SqlSelector(schema, SQLFragment.unsafe("SELECT COUNT(*) FROM exp.propertydescriptor WHERE LOWER(importaliases) = 'container' OR importaliases ILIKE '%, container' OR importaliases ILIKE 'container, %' OR importaliases ILIKE '%, container, %'")).getObject(Long.class), "Fields with 'container' as an import alias");

                return ExperimentService.get().addDomainMetrics(metrics);
            });
        }
    }

    @Override
    public void registerMigrationHandlers(@NotNull DatabaseMigrationService service)
    {
        ExperimentMigrationSchemaHandler handler = new ExperimentMigrationSchemaHandler();
        service.registerSchemaHandler(handler);
        service.registerTableHandler(new MigrationTableHandler()
        {
            @Override
            public TableInfo getTableInfo()
            {
                return DbSchema.get("premium", DbSchemaType.Bare).getTable("Exclusions");
            }

            @Override
            public void adjustFilter(TableInfo sourceTable, SimpleFilter filter, Set<GUID> containers)
            {
                // Include experiment runs that were copied
                FilterClause includedClause = handler.getIncludedRowIdClause(sourceTable, FieldKey.fromParts("RunId"));
                if (includedClause != null)
                    filter.addClause(includedClause);
            }
        });
        service.registerTableHandler(new MigrationTableHandler()
        {
            @Override
            public TableInfo getTableInfo()
            {
                return DbSchema.get("premium", DbSchemaType.Bare).getTable("ExclusionMaps");
            }

            @Override
            public void adjustFilter(TableInfo sourceTable, SimpleFilter filter, Set<GUID> containers)
            {
                // Include experiment runs that were copied
                FilterClause includedClause = handler.getIncludedRowIdClause(sourceTable, FieldKey.fromParts("ExclusionId", "RunId"));
                if (includedClause != null)
                    filter.addClause(includedClause);
            }
        });
        service.registerTableHandler(new MigrationTableHandler()
        {
            @Override
            public TableInfo getTableInfo()
            {
                return DbSchema.get("assayrequest", DbSchemaType.Bare).getTable("RequestRunsJunction");
            }

            @Override
            public void adjustFilter(TableInfo sourceTable, SimpleFilter filter, Set<GUID> containers)
            {
                // Include experiment runs that were copied
                FilterClause includedClause = handler.getIncludedRowIdClause(sourceTable, FieldKey.fromParts("RunId"));
                if (includedClause != null)
                    filter.addClause(includedClause);
            }
        });
        service.registerSchemaHandler(new SampleTypeMigrationSchemaHandler());
        DataClassMigrationSchemaHandler dcHandler = new DataClassMigrationSchemaHandler();
        service.registerSchemaHandler(dcHandler);
        ExperimentDeleteService.setInstance(dcHandler);
    }

    @Override
    @NotNull
    public Collection<String> getSummary(Container c)
    {
        Collection<String> list = new LinkedList<>();
        int runGroupCount = ExperimentService.get().getExperiments(c, null, false, true).size();
        if (runGroupCount > 0)
            list.add(StringUtilsLabKey.pluralize(runGroupCount, "Run Group"));

        User user = HttpView.currentContext().getUser();

        Set<ExperimentRunType> runTypes = ExperimentService.get().getExperimentRunTypes(c);
        for (ExperimentRunType runType : runTypes)
        {
            if (runType == ExperimentRunType.ALL_RUNS_TYPE)
                continue;

            long runCount = runType.getRunCount(user, c);
            if (runCount > 0)
                list.add(runCount + " runs of type " + runType.getDescription());
        }

        int dataClassCount = ExperimentService.get().getDataClasses(c, false).size();
        if (dataClassCount > 0)
            list.add(dataClassCount + " Data Class" + (dataClassCount > 1 ? "es" : ""));

        int sampleTypeCount = SampleTypeService.get().getSampleTypes(c, false).size();
        if (sampleTypeCount > 0)
            list.add(sampleTypeCount + " Sample Type" + (sampleTypeCount > 1 ? "s" : ""));

        return list;
    }

    @Override
    public @NotNull ArrayList<Summary> getDetailedSummary(Container c, User user)
    {
        ArrayList<Summary> summaries = new ArrayList<>();

        // Assay types
        long assayTypeCount = AssayService.get().getAssayProtocols(c).stream().filter(p -> p.getContainer().equals(c)).count();
        if (assayTypeCount > 0)
            summaries.add(new Summary(assayTypeCount, "Assay Type"));

        // Run count
        int runGroupCount = ExperimentService.get().getExperiments(c, user, false, true).size();
        if (runGroupCount > 0)
            summaries.add(new Summary(runGroupCount, "Assay run"));

        // Number of Data Classes
        List<? extends ExpDataClass> dataClasses = ExperimentService.get().getDataClasses(c, false);
        int dataClassCount = dataClasses.size();
        if (dataClassCount > 0)
            summaries.add(new Summary(dataClassCount, "Data Class"));

        ExpSchema expSchema = new ExpSchema(user, c);

        // Individual Data Class row counts
        {
            // The table-level container filter is set to ensure data class types are included
            // that may not be defined in the target container but may have rows of data in the target container
            TableInfo table = ExpSchema.TableType.DataClasses.createTable(expSchema, null, ContainerFilter.Type.CurrentPlusProjectAndShared.create(c, user));

            // Issue 47919: The "DataCount" column is filtered to only count data in the target container
            if (table instanceof ExpDataClassTableImpl tableImpl)
                tableImpl.setDataCountContainerFilter(ContainerFilter.Type.Current.create(c, user));

            Set<String> columns = new LinkedHashSet<>();
            columns.add(ExpDataClassTable.Column.Name.name());
            columns.add(ExpDataClassTable.Column.DataCount.name());

            Map<String, Number> results = new TableSelector(table, columns).getValueMap(String.class);
            for (var entry : results.entrySet())
            {
                long count = entry.getValue().longValue();
                if (count > 0)
                    summaries.add(new Summary(count, entry.getKey()));
            }
        }

        // Sample Types
        int sampleTypeCount = SampleTypeService.get().getSampleTypes(c, false).size();
        if (sampleTypeCount > 0)
            summaries.add(new Summary(sampleTypeCount, "Sample Type"));

        // Individual Sample Type row counts
        {
            // The table-level container filter is set to ensure data class types are included
            // that may not be defined in the target container but may have rows of data in the target container
            TableInfo table = ExpSchema.TableType.SampleSets.createTable(expSchema, null, ContainerFilter.Type.CurrentPlusProjectAndShared.create(c, user));

            // Issue 51557: The "SampleCount" column is filtered to only count data in the target container
            if (table instanceof ExpSampleTypeTableImpl tableImpl)
                tableImpl.setSampleCountContainerFilter(ContainerFilter.Type.Current.create(c, user));

            Set<String> columns = new LinkedHashSet<>();
            columns.add(ExpSampleTypeTable.Column.Name.name());
            columns.add(ExpSampleTypeTable.Column.SampleCount.name());

            Map<String, Number> results = new TableSelector(table, columns).getValueMap(String.class);
            for (var entry : results.entrySet())
            {
                long count = entry.getValue().longValue();
                if (count > 0)
                {
                    String name = entry.getKey();
                    Summary s = name.equals("MixtureBatches")
                            ? new Summary(count, "Batch")
                            : new Summary(count, name);
                    summaries.add(s);
                }
            }
        }

        return summaries;
    }

    @Override
    public @NotNull Set<Class<?>> getIntegrationTests()
    {
        return Set.of(
            EdgeDiagnosticsTestCase.class,
            AbstractFileXarSource.TestCase.class,
            ExperimentController.ContainerScopingTestCase.class,
            CrossFolderRunXarTestCase.class,
            DataClassAttachmentExportImportTestCase.class,
            DataColorTable.TestCase.class,
            DataMapDiffColumnTestCase.class,
            DefaultValueServiceImpl.TestCase.class,
            DomainImpl.TestCase.class,
            DomainUtil.LookupScopeTestCase.class,
            DomainPropertyImpl.TestCase.class,
            ExpDataClassType.TestCase.class,
            ExpDataTableImpl.TestCase.class,
            ExpMaterialTableImpl.IncrementalUpdateTestCase.class,
            ExpQCFlagTableImpl.TestCase.class,
            ExperimentServiceImpl.AuditDomainUriTest.class,
            ExperimentServiceImpl.LineageQueryTestCase.class,
            ExperimentServiceImpl.ParseInputOutputAliasTestCase.class,
            ExperimentServiceImpl.TestCase.class,
            ExperimentStressTest.class,
            IllegalFieldNameMetricsMaintenanceTask.TestCase.class,
            ImportAbortResourceTestCase.class,
            LineagePerfTest.class,
            LineageTest.class,
            OntologyManager.TestCase.class,
            PropertyServiceImpl.TestCase.class,
            SampleMergeTestCase.class,
            SampleProvidedAmountAuditTestCase.class,
            SampleIndexDocumentTestCase.class,
            SamplesSchema.TestCase.class,
            SampleTypeFilterSuggestionProvider.TestCase.class,
            SampleTypeServiceImpl.TestCase.class,
            SpecialCharacterMetricsMaintenanceTask.TestCase.class,
            StorageNameGenerator.TestCase.class,
            StorageProvisionerImpl.TestCase.class,
            SubfolderSampleDataExportImportTestCase.class,
            UniqueValueCounterTestCase.class,
            XarReader.TestCase.class,
            XarTestPipelineJob.TestCase.class
        );
    }

    @Override
    public @NotNull Collection<Supplier<Class<?>>> getIntegrationTestFactories()
    {
        List<Supplier<Class<?>>> list = new ArrayList<>(super.getIntegrationTestFactories());
        list.add(new JspTestCase("/org/labkey/experiment/api/ExpDataClassDataTestCase.jsp"));
        list.add(new JspTestCase("/org/labkey/experiment/api/ExpSampleTypeTestCase.jsp"));
        return list;
    }

    @Override
    public @NotNull Set<Class<?>> getUnitTests()
    {
        return Set.of(
            AliasInsertHelper.TestCase.class,
            DomainUtil.ImportAliasTestCase.class,
            DomainUtil.SystemFieldLabelTestCase.class,
            GraphAlgorithms.TestCase.class,
            LSIDRelativizer.TestCase.class,
            Lsid.TestCase.class,
            LsidUtils.TestCase.class,
            PropertyController.TestCase.class,
            Quantity.TestCase.class,
            SampleTimelineMetadataDisplayColumn.TestCase.class,
            Unit.TestCase.class
        );
    }

    @Override
    @NotNull
    public Collection<String> getSchemaNames()
    {
        return List.of(
            ExpSchema.SCHEMA_NAME,
            DataClassDomainKind.PROVISIONED_SCHEMA_NAME,
            SampleTypeDomainKind.PROVISIONED_SCHEMA_NAME
        );
    }

    @NotNull
    @Override
    public Collection<String> getProvisionedSchemaNames()
    {
        return PageFlowUtil.set(DataClassDomainKind.PROVISIONED_SCHEMA_NAME, SampleTypeDomainKind.PROVISIONED_SCHEMA_NAME);
    }

    @Override
    public JSONObject getPageContextJson(ContainerUser context)
    {
        JSONObject json = super.getPageContextJson(context);
        json.put(SAMPLE_FILES_TABLE, OptionalFeatureService.get().isFeatureEnabled(SAMPLE_FILES_TABLE));
        return json;
    }
}
