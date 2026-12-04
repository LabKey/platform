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

package org.labkey.api.assay;

import jakarta.servlet.http.HttpServletRequest;
import org.apache.commons.collections4.MapUtils;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.json.JSONArray;
import org.labkey.api.assay.actions.AssayRunUploadForm;
import org.labkey.api.assay.actions.DesignerAction;
import org.labkey.api.assay.actions.UploadWizardAction;
import org.labkey.api.assay.pipeline.AssayRunAsyncContext;
import org.labkey.api.assay.plate.FilterCriteria;
import org.labkey.api.assay.security.DesignAssayPermission;
import org.labkey.api.assay.transform.AnalysisScript;
import org.labkey.api.assay.transform.DataExchangeHandler;
import org.labkey.api.assay.transform.DataTransformService;
import org.labkey.api.audit.AuditLogService;
import org.labkey.api.audit.provider.FileSystemAuditProvider;
import org.labkey.api.collections.LongHashMap;
import org.labkey.api.data.ActionButton;
import org.labkey.api.data.ButtonBar;
import org.labkey.api.data.ColumnInfo;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerFilter;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.DataRegion;
import org.labkey.api.data.DetailsColumn;
import org.labkey.api.data.DisplayColumn;
import org.labkey.api.data.ImportAliasable;
import org.labkey.api.data.RuntimeSQLException;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.SqlExecutor;
import org.labkey.api.data.SqlSelector;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TableSelector;
import org.labkey.api.defaults.DefaultValueService;
import org.labkey.api.exp.DomainNotFoundException;
import org.labkey.api.exp.ExperimentException;
import org.labkey.api.exp.Lsid;
import org.labkey.api.exp.LsidManager;
import org.labkey.api.exp.ObjectProperty;
import org.labkey.api.exp.OntologyManager;
import org.labkey.api.exp.PropertyDescriptor;
import org.labkey.api.exp.PropertyType;
import org.labkey.api.exp.XarContext;
import org.labkey.api.exp.api.DataType;
import org.labkey.api.exp.api.ExpData;
import org.labkey.api.exp.api.ExpDataRunInput;
import org.labkey.api.exp.api.ExpExperiment;
import org.labkey.api.exp.api.ExpMaterial;
import org.labkey.api.exp.api.ExpObject;
import org.labkey.api.exp.api.ExpProtocol;
import org.labkey.api.exp.api.ExpProtocolApplication;
import org.labkey.api.exp.api.ExpRun;
import org.labkey.api.exp.api.ExpSampleType;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.exp.api.ExperimentUrls;
import org.labkey.api.exp.api.IAssayDomainType;
import org.labkey.api.exp.property.Domain;
import org.labkey.api.exp.property.DomainProperty;
import org.labkey.api.exp.property.PropertyService;
import org.labkey.api.exp.query.ExpRunTable;
import org.labkey.api.files.FileContentService;
import org.labkey.api.gwt.client.DefaultValueType;
import org.labkey.api.gwt.client.model.GWTDomain;
import org.labkey.api.gwt.client.model.GWTPropertyDescriptor;
import org.labkey.api.module.Module;
import org.labkey.api.pipeline.PipeRoot;
import org.labkey.api.pipeline.PipelineService;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.FilteredTable;
import org.labkey.api.query.QueryService;
import org.labkey.api.query.QuerySettings;
import org.labkey.api.query.QueryView;
import org.labkey.api.query.SimpleValidationError;
import org.labkey.api.query.ValidationException;
import org.labkey.api.query.ValidationException.SEVERITY;
import org.labkey.api.reports.ExternalScriptEngine;
import org.labkey.api.reports.LabKeyScriptEngineManager;
import org.labkey.api.reports.report.r.ParamReplacementSvc;
import org.labkey.api.security.User;
import org.labkey.api.security.permissions.AdminPermission;
import org.labkey.api.settings.AppProps;
import org.labkey.api.settings.OptionalFeatureService;
import org.labkey.api.study.Dataset;
import org.labkey.api.study.TimepointType;
import org.labkey.api.study.assay.ParticipantVisitResolverType;
import org.labkey.api.study.publish.PublishKey;
import org.labkey.api.study.publish.StudyPublishService;
import org.labkey.api.util.FileUtil;
import org.labkey.api.util.HelpTopic;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.Pair;
import org.labkey.api.util.StringUtilsLabKey;
import org.labkey.api.util.URIUtil;
import org.labkey.api.util.logging.LogHelper;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.DetailsView;
import org.labkey.api.view.NavTree;
import org.labkey.api.view.NotFoundException;
import org.labkey.api.view.ViewContext;
import org.labkey.vfs.FileLike;
import org.springframework.validation.BindException;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.Controller;

import javax.script.ScriptEngine;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

import static java.util.Collections.emptyList;
import static org.labkey.api.data.CompareType.IN;
import static org.labkey.api.util.PageFlowUtil.jsString;

public abstract class AbstractAssayProvider implements AssayProvider
{
    public static final String ASSAY_NAME_SUBSTITUTION = "${AssayName}";
    public static final String TARGET_STUDY_PROPERTY_NAME = "TargetStudy";
    public static final String TARGET_STUDY_PROPERTY_CAPTION = "Target Study";

    public static final String PARTICIPANT_VISIT_RESOLVER_PROPERTY_NAME = "ParticipantVisitResolver";
    public static final String PARTICIPANT_VISIT_RESOLVER_PROPERTY_CAPTION = "Participant Visit Resolver";

    public static final String PARTICIPANTID_PROPERTY_NAME = "ParticipantID";
    public static final String VISITID_PROPERTY_NAME = "VisitID";
    public static final String PARTICIPANTID_PROPERTY_CAPTION = "Participant ID";
    public static final String VISITID_PROPERTY_CAPTION = "Visit ID";
    public static final String SPECIMENID_PROPERTY_NAME = "SpecimenID";
    public static final String SPECIMENID_PROPERTY_CAPTION = "Specimen ID";
    public static final String DATE_PROPERTY_NAME = "Date";
    public static final String DATE_PROPERTY_CAPTION = "Date";

    public static final String ASSAY_SPECIMEN_MATCH_COLUMN_NAME = "AssayMatch";

    public static final String IMPORT_DATA_LINK_NAME = "Import Data";
    public static final String MANAGE_ASSAY_DESIGN_LINK = "Manage assay design";
    public static final String SET_DEFAULT_VALUES_LINK = "Set default values";

    public static final FieldKey BATCH_ROWID_FROM_RUN = FieldKey.fromParts(AssayService.BATCH_COLUMN_NAME, "RowId");

    public static final DataType RELATED_FILE_DATA_TYPE = new DataType("RelatedFile");
    public static final String SAVE_SCRIPT_FILES_PROPERTY_SUFFIX = "SaveScriptFiles";
    public static final String EDITABLE_RUNS_PROPERTY_SUFFIX = "EditableRuns";
    public static final String EDITABLE_RESULTS_PROPERTY_SUFFIX = "EditableResults";
    public static final String BACKGROUND_UPLOAD_PROPERTY_SUFFIX = "BackgroundUpload";
    public static final String QC_ENABLED_PROPERTY_SUFFIX = "QCEnabled";
    public static final String PLATE_METADATA_PROPERTY_SUFFIX = "PlateMetadata";

    // The result row LSID namespace prefix <code>_resultRowLSIDPrefix</code> should end with this constant.
    public static final String RESULT_LSID_PREFIX_PART = "AssayResultRow";

    private static final Logger LOG = LogHelper.getLogger(AbstractAssayProvider.class, "Base functionality for all assay types");

    protected final String _protocolLSIDPrefix;
    protected final String _runLSIDPrefix;
    protected final String _resultRowLSIDPrefix;
    protected final Set<Module> _requiredModules = new HashSet<>();

    private final Module _declaringModule;
    @Nullable protected AssayDataType _dataType;

    public int _maxFileInputs = 1;

    public AbstractAssayProvider(String protocolLSIDPrefix, String runLSIDPrefix, @Nullable AssayDataType dataType, Module declaringModule)
    {
        this(protocolLSIDPrefix, runLSIDPrefix, null, dataType, declaringModule);
    }

    public AbstractAssayProvider(String protocolLSIDPrefix, String runLSIDPrefix, String resultRowLSIDPrefix, @Nullable AssayDataType dataType, Module declaringModule)
    {
        _protocolLSIDPrefix = protocolLSIDPrefix;
        _runLSIDPrefix = runLSIDPrefix;
        _resultRowLSIDPrefix = resultRowLSIDPrefix;
        if (resultRowLSIDPrefix != null && !resultRowLSIDPrefix.endsWith(RESULT_LSID_PREFIX_PART))
            throw new IllegalArgumentException("Assay result row LSID prefix should end with '" + RESULT_LSID_PREFIX_PART + "': " + resultRowLSIDPrefix);

        _declaringModule = declaringModule;
        _dataType = dataType;
    }

    @Override
    public AssayProviderSchema createProviderSchema(User user, Container container, Container targetStudy)
    {
        return new AssayProviderSchema(user, container, this, targetStudy);
    }

    @Override
    public ActionURL linkToStudy(User user, Container assayDataContainer, ExpProtocol protocol, @Nullable Container study, @Nullable String datasetCategory, Map<Long, PublishKey> dataKeys, List<String> errors)
    {
        try
        {
            SimpleFilter filter = new SimpleFilter();
            filter.addInClause(getTableMetadata(protocol).getResultRowIdFieldKey(), dataKeys.keySet());

            AssayProtocolSchema schema = createProtocolSchema(user, assayDataContainer, protocol, study);
            TableInfo dataTable = schema.createDataTable(ContainerFilter.Type.CurrentAndSubfolders.create(schema));

            FieldKey objectIdFK = getTableMetadata(protocol).getResultRowIdFieldKey();
            FieldKey runLSIDFK = new FieldKey(getTableMetadata(protocol).getRunFieldKeyFromResults(), ExpRunTable.Column.LSID.toString());

            Map<FieldKey, ColumnInfo> columns = QueryService.get().getColumns(dataTable, Arrays.asList(objectIdFK, runLSIDFK));
            ColumnInfo rowIdColumn = columns.get(objectIdFK);
            ColumnInfo runLSIDColumn = columns.get(runLSIDFK);

            SQLFragment sql = QueryService.get().getSelectBuilder(dataTable).columns(columns.values()).filter(filter).buildSqlFragment();

            List<Map<String, Object>> dataMaps = new ArrayList<>();
            Container sourceContainer = null;
            Map<Container, Set<Long>> rowIdsByTargetContainer = new HashMap<>();

            try (ResultSet rs = new SqlSelector(dataTable.getSchema(), sql).getResultSet())
            {
                while (rs.next())
                {
                    PublishKey publishKey = dataKeys.get(rowIdColumn.getLongValue(rs));

                    Container targetStudyContainer = study;
                    if (publishKey.getTargetStudy() != null)
                        targetStudyContainer = publishKey.getTargetStudy();
                    assert targetStudyContainer != null;

                    TimepointType studyType = StudyPublishService.get().getTimepointType(targetStudyContainer);

                    Map<String, Object> dataMap = new HashMap<>();

                    String runLSID = (String)runLSIDColumn.getValue(rs);
                    int resultRowId = (int)rowIdColumn.getValue(rs);
                    String sourceLSID = getSourceLSID(runLSID, publishKey.getDataId(), resultRowId);

                    if (sourceContainer == null)
                    {
                        sourceContainer = ExperimentService.get().getExpRun(runLSID).getContainer();
                    }

                    dataMap.put(StudyPublishService.PARTICIPANTID_PROPERTY_NAME, publishKey.getParticipantId());

                    if (!studyType.isVisitBased())
                    {
                        dataMap.put(StudyPublishService.DATE_PROPERTY_NAME, publishKey.getDate());
                    }
                    else
                    {
                        // add the sequencenum only for visit-based studies, a date based sequencenum will get calculated
                        // for date-based studies in the ETL layer
                        dataMap.put(StudyPublishService.SEQUENCENUM_PROPERTY_NAME, publishKey.getVisitId());
                    }

                    dataMap.put(StudyPublishService.SOURCE_LSID_PROPERTY_NAME, sourceLSID);
                    dataMap.put(getTableMetadata(protocol).getDatasetRowIdPropertyName(), publishKey.getDataId());
                    dataMap.put(StudyPublishService.TARGET_STUDY_PROPERTY_NAME, targetStudyContainer);

                    // Remember which rows we're planning to link, partitioned by the target study
                    Set<Long> rowIds = rowIdsByTargetContainer.computeIfAbsent(targetStudyContainer, _ -> new HashSet<>());
                    rowIds.add(publishKey.getDataId());

                    dataMaps.add(dataMap);
                }

                StudyPublishService.get().checkForAlreadyLinkedRows(user, Pair.of(Dataset.PublishSource.Assay, protocol.getRowId()), errors, rowIdsByTargetContainer);
                if (!errors.isEmpty())
                {
                    return null;
                }
                
                return StudyPublishService.get().publishData(user, sourceContainer, study, datasetCategory, protocol.getName(),
                        Pair.of(Dataset.PublishSource.Assay, protocol.getRowId()),
                        dataMaps, getTableMetadata(protocol).getDatasetRowIdPropertyName(), errors);
            }
        }
        catch (SQLException e)
        {
            throw new RuntimeSQLException(e);
        }
    }

    protected String getSourceLSID(String runLSID, long dataId, int resultRowId)
    {
        return runLSID;
    }

    @Override
    public void registerLsidHandler()
    {
        LsidManager.get().registerHandler(_runLSIDPrefix, new LsidManager.ExpRunLsidHandler());
        String resultRowLSIDPrefix = getResultRowLSIDPrefix();
        if (resultRowLSIDPrefix != null)
        {
            LsidManager.get().registerHandler(resultRowLSIDPrefix, new LsidManager.AssayResultLsidHandler(this));
        }
    }

    @Override
    public Priority getPriority(ExpProtocol protocol)
    {
        if (ExpProtocol.ApplicationType.ExperimentRun.equals(protocol.getApplicationType()))
        {
            Lsid lsid = new Lsid(protocol.getLSID());
            if (_protocolLSIDPrefix.equals(lsid.getNamespacePrefix()))
            {
                return Priority.HIGH;
            }
        }
        return null;
    }

    @Override
    public String getProtocolPattern()
    {
        return "%:" + Lsid.encodePart(_protocolLSIDPrefix).replace("%", "\\%") + ".%";
    }

    @Override
    @NotNull
    public abstract AssayTableMetadata getTableMetadata(@NotNull ExpProtocol protocol);

    public static String getDomainURIForPrefix(ExpProtocol protocol, String domainPrefix)
    {
        String result = getDomainURIForPrefixIfExists(protocol, domainPrefix);
        if (result == null)
        {
            throw new IllegalArgumentException("No domain match for prefix '" + domainPrefix + "' in protocol with LSID '" + protocol.getLSID() + "'");
        }
        return result;
    }

    @Nullable
    public static String getDomainURIForPrefixIfExists(ExpProtocol protocol, String domainPrefix)
    {
        String result = null;
        for (String uri : protocol.getObjectProperties().keySet())
        {
            Lsid uriLSID = new Lsid(uri);
            if (uriLSID.getNamespacePrefix() != null && uriLSID.getNamespacePrefix().startsWith(domainPrefix))
            {
                if (result == null)
                {
                    result = uri;
                }
                else
                {
                    throw new IllegalStateException("More than one domain matches for prefix '" + domainPrefix + "' in protocol with LSID '" + protocol.getLSID() + "'");
                }
            }
        }
        return result;
    }

    public static Domain getDomainByPrefix(ExpProtocol protocol, String domainPrefix, boolean forUpdate)
    {
        Container container = protocol.getContainer();
        return PropertyService.get().getDomain(container, getDomainURIForPrefix(protocol, domainPrefix), forUpdate);
    }

    @Nullable
    public static Domain getDomainByPrefixIfExists(ExpProtocol protocol, String domainPrefix, boolean forUpdate)
    {
        String domainURI = getDomainURIForPrefixIfExists(protocol, domainPrefix);
        if (null == domainURI)
            return null;
        Container container = protocol.getContainer();
        return PropertyService.get().getDomain(container, domainURI, forUpdate);
    }

    @Override
    public Domain getResultsDomain(ExpProtocol protocol)
    {
        return getResultsDomain(protocol, false);
    }

    @Override
    public Domain getResultsDomain(ExpProtocol protocol, boolean forUpdate)
    {
        return getDomainByPrefix(protocol, ExpProtocol.ASSAY_DOMAIN_DATA, forUpdate);
    }

    protected @Nullable Domain getResultsDomainIfExists(ExpProtocol protocol)
    {
        return getDomainByPrefixIfExists(protocol, ExpProtocol.ASSAY_DOMAIN_DATA, false);
    }

    @Override
    public void beforeDomainChange(User user, ExpProtocol protocol, GWTDomain<GWTPropertyDescriptor> orig, GWTDomain<GWTPropertyDescriptor> update) throws ValidationException
    {
    }

    @Override
    public void afterDomainChange(User user, ExpProtocol protocol, GWTDomain<GWTPropertyDescriptor> orig, GWTDomain<GWTPropertyDescriptor> update) throws ValidationException
    {
    }

    @Override
    public Domain getBatchDomain(ExpProtocol protocol)
    {
        return getBatchDomain(protocol, false);
    }

    @Override
    public Domain getBatchDomain(ExpProtocol protocol, boolean forUpdate)
    {
        return getDomainByPrefix(protocol, ExpProtocol.ASSAY_DOMAIN_BATCH, forUpdate);
    }

    @Override
    public Domain getRunDomain(ExpProtocol protocol)
    {
        return getRunDomain(protocol,false);
    }

    @Override
    public Domain getRunDomain(ExpProtocol protocol, boolean forUpdate)
    {
        return getDomainByPrefix(protocol, ExpProtocol.ASSAY_DOMAIN_RUN, forUpdate);
    }

    protected PropertyDescriptor addProperty(Container sourceContainer, String name, Integer value, Map<String, Object> dataMap, Collection<PropertyDescriptor> types)
    {
        return addProperty(sourceContainer, name, value, PropertyType.INTEGER, dataMap, types);
    }

    protected PropertyDescriptor addProperty(Container sourceContainer, String name, Double value, Map<String, Object> dataMap, Collection<PropertyDescriptor> types)
    {
        return addProperty(sourceContainer, name, value, PropertyType.DOUBLE, dataMap, types);
    }

    protected PropertyDescriptor addProperty(Container sourceContainer, String name, Boolean value, Map<String, Object> dataMap, Collection<PropertyDescriptor> types)
    {
        return addProperty(sourceContainer, name, value, PropertyType.BOOLEAN, dataMap, types);
    }

    protected PropertyDescriptor addProperty(Container sourceContainer, String name, Date value, Map<String, Object> dataMap, Collection<PropertyDescriptor> types)
    {
        return addProperty(sourceContainer, name, value, PropertyType.DATE_TIME, dataMap, types);
    }

    protected PropertyDescriptor addProperty(Container sourceContainer, String name, String value, Map<String, Object> dataMap, Collection<PropertyDescriptor> types)
    {
        return addProperty(sourceContainer, name, value, PropertyType.STRING, dataMap, types);
    }

    protected PropertyDescriptor addProperty(PropertyDescriptor pd, ObjectProperty value, Map<String, Object> dataMap, Collection<PropertyDescriptor> types)
    {
        return addProperty(pd, value == null ? null : value.getValueMvAware(), dataMap, types);
    }

    protected PropertyDescriptor addProperty(PropertyDescriptor pd, Object value, Map<String, Object> dataMap, Collection<PropertyDescriptor> types)
    {
        dataMap.put(pd.getName(), value);
        if (types != null)
            types.add(pd);
        return pd;
    }

    protected PropertyDescriptor addProperty(Container sourceContainer, String name, Object value, PropertyType type, Map<String, Object> dataMap, Collection<PropertyDescriptor> types)
    {
        return addProperty(createPublishPropertyDescriptor(sourceContainer, name, type), value, dataMap, types);
    }

    protected PropertyDescriptor createPublishPropertyDescriptor(Container sourceContainer, String name, PropertyType type)
    {
        String label = name;
        if (name.contains(" "))
            name = name.replace(" ", "");
        PropertyDescriptor pd = new PropertyDescriptor(null, type, name, label, sourceContainer);
        if (type.getJavaType() == Double.class)
            pd.setFormat("0.###");
        return pd;
    }

    protected DomainProperty addProperty(Domain domain, String name, PropertyType type)
    {
        return addProperty(domain, name, name, type);
    }

    protected DomainProperty addProperty(Domain domain, String name, String label, PropertyType type)
    {
        return addProperty(domain, name, label, type, null);
    }

    protected DomainProperty addProperty(Domain domain, String name, String label, PropertyType type, @Nullable String description)
    {
        DomainProperty prop = domain.addProperty();
        prop.setLabel(label);
        prop.setName(name);
        prop.setType(PropertyService.get().getType(domain.getContainer(), type.getXmlName()));
        prop.setDescription(description);
        if (AbstractAssayProvider.PARTICIPANTID_PROPERTY_NAME.equals(prop.getName()))
            prop.setDimension(true);
        if (AbstractAssayProvider.VISITID_PROPERTY_NAME.equals(prop.getName()))
            prop.setMeasure(false);

        if (allowDefaultValues(domain))
        {
            if (AbstractAssayProvider.PARTICIPANTID_PROPERTY_NAME.equals(prop.getName()) ||
                AbstractAssayProvider.SPECIMENID_PROPERTY_NAME.equals(prop.getName()) ||
                AbstractAssayProvider.VISITID_PROPERTY_NAME.equals(prop.getName()) ||
                AbstractAssayProvider.DATE_PROPERTY_NAME.equals(prop.getName()))
            {
                prop.setDefaultValueTypeEnum(DefaultValueType.FIXED_EDITABLE);
            }
            else
            {
                prop.setDefaultValueTypeEnum(getDefaultValueDefault(domain));
            }
        }
        return prop;
    }

    public static String getPresubstitutionLsid(String prefix)
    {
        return getPresubstitutionLsid(prefix, ASSAY_NAME_SUBSTITUTION);
    }

    public static String getPresubstitutionLsid(String prefix, String idSub)
    {
        return "urn:lsid:" + XarContext.LSID_AUTHORITY_SUBSTITUTION + ":" + prefix + ".Folder-" + XarContext.CONTAINER_ID_SUBSTITUTION + ":" + idSub;
    }

    protected String getPresubstitutionRunLsid()
    {
        return getPresubstitutionLsid(ExpProtocol.ASSAY_DOMAIN_RUN);
    }

    protected String getPresubstitutionBatchLsid()
    {
        return getPresubstitutionLsid(ExpProtocol.ASSAY_DOMAIN_BATCH);
    }

    protected Pair<Domain, Map<DomainProperty, Object>> createRunDomain(Container c, User user)
    {
        Domain domain = PropertyService.get().createDomain(c, getPresubstitutionRunLsid(), "Run Fields");
        domain.setDescription("Define the run fields for this assay design. The user is prompted for these fields once per run and they will be applied to all rows in the run.");
        return new Pair<>(domain, Collections.emptyMap());
    }

    protected Pair<Domain, Map<DomainProperty, Object>> createBatchDomain(Container c, User user)
    {
        return createBatchDomain(c, user, true);
    }

    protected Pair<Domain, Map<DomainProperty, Object>> createBatchDomain(Container c, User user, boolean includeStandardProperties)
    {
        Domain domain = PropertyService.get().createDomain(c, getPresubstitutionBatchLsid(), "Batch Fields");
        domain.setDescription("Define the batch fields for this assay design. The user is prompted for these fields once for each set of runs they import to this assay.");

        if (includeStandardProperties)
        {
            List<ParticipantVisitResolverType> resolverTypes = getParticipantVisitResolverTypes();
            if (resolverTypes != null && !resolverTypes.isEmpty())
            {
                DomainProperty resolverProperty = addProperty(domain, PARTICIPANT_VISIT_RESOLVER_PROPERTY_NAME, PARTICIPANT_VISIT_RESOLVER_PROPERTY_CAPTION, PropertyType.STRING);
                resolverProperty.setHidden(true);
            }

            DomainProperty studyProp = addProperty(domain, TARGET_STUDY_PROPERTY_NAME, TARGET_STUDY_PROPERTY_CAPTION, PropertyType.STRING);
            studyProp.setShownInInsertView(true);
        }

        return new Pair<>(domain, Collections.emptyMap());
    }

    /**
     * @return domains and their default property values
     */
    @Override
    public List<Pair<Domain, Map<DomainProperty, Object>>> createDefaultDomains(Container c, User user)
    {
        List<Pair<Domain, Map<DomainProperty, Object>>> result = new ArrayList<>();

        result.add(createBatchDomain(c, user));
        result.add(createRunDomain(c, user));

        return result;
    }

    @Override
    public List<AssayDataCollector> getDataCollectors(@Nullable Map<String, org.labkey.vfs.FileLike> uploadedFiles, AssayRunUploadForm context)
    {
        return getDataCollectors(uploadedFiles, context, true);
    }

    @Override
    public String getResourceName()
    {
        return getName();
    }

    public List<AssayDataCollector> getDataCollectors(@Nullable Map<String, org.labkey.vfs.FileLike> uploadedFiles, AssayRunUploadForm<?> context, boolean allowFileReuseOnReRun)
    {
        List<AssayDataCollector> result = new ArrayList<>();
        if (!PipelineDataCollector.getFileQueue(context).isEmpty())
        {
            result.add(new PipelineDataCollector<>());
        }
        else
        {
            if (allowFileReuseOnReRun && context.getReRun() != null)
            {
                // In the re-run scenario, figure out what files to offer up for reuse

                Map<String, org.labkey.vfs.FileLike> reusableFiles = new HashMap<>();
                // Include any files that were uploaded as part of this request
                if (uploadedFiles != null && !uploadedFiles.isEmpty())
                {
                    reusableFiles.putAll(uploadedFiles);
                }
                else
                {
                    // Look for input data files to the original version of the run
                    List<? extends ExpData> inputDatas = context.getReRun().getInputDatas(ExpDataRunInput.DEFAULT_ROLE, ExpProtocol.ApplicationType.ExperimentRunOutput);
                    if (inputDatas.size() == 1)
                    {
                        // There's exactly one input, so just use it
                        addReusableData(reusableFiles, inputDatas.getFirst());
                    }
                    else if (inputDatas.size() > 1)
                    {
                        // The original run was likely run through a transform script
                        // See https://www.labkey.org/issues/home/Developer/issues/details.view?issueId=16952
                        for (ExpData inputData : inputDatas)
                        {
                            // Look for a file that was created by the "core" step in the protocol. Transformed files
                            // are created by the ExperimentRunOutput step, and will have a different ActionSequence
                            if (inputData.getSourceApplication().getApplicationType() == ExpProtocol.ApplicationType.ProtocolApplication && inputData.getSourceApplication().getActionSequence() == ExperimentService.SIMPLE_PROTOCOL_CORE_STEP_SEQUENCE && inputData.getSourceApplication().getActionSequence() == ExperimentService.SIMPLE_PROTOCOL_CORE_STEP_SEQUENCE)
                            {
                                if (reusableFiles.size() >= getMaxFileInputs())
                                {
                                    throw new IllegalStateException("More than " + getMaxFileInputs() + " primary data file(s) associated with run: " + context.getReRun().getRowId() + "(\"" + reusableFiles.values() + "\" and \"" + inputData + "\")");
                                }
                                addReusableData(reusableFiles, inputData);
                            }
                        }
                    }
                }

                // Filter out any files that aren't under the current pipeline root, since we won't be able to resolve
                // them successfully due to security restrictions for what's an allowable input to the new run. See issue 18387.
                PipeRoot pipeRoot = PipelineService.get().findPipelineRoot(context.getContainer());
                for (Iterator<Map.Entry<String, FileLike>> iter = reusableFiles.entrySet().iterator(); iter.hasNext(); )
                {
                    Map.Entry<String, FileLike> entry = iter.next();
                    // If it's not under the current pipeline root
                    if (pipeRoot == null || !pipeRoot.isUnderRoot(entry.getValue()))
                    {
                        // Remove it from both collections
                        iter.remove();
                        reusableFiles.remove(entry.getKey());
                    }
                }

                if (getMaxFileInputs() == 1)
                {
                    // This assay only allows for one input file, so keep it simple with separate options
                    // to reuse or re-upload
                    if (!reusableFiles.isEmpty())
                    {
                        result.add(new PreviouslyUploadedDataCollector<>(reusableFiles));
                    }
                    result.add(new FileUploadDataCollector<>(getMaxFileInputs()));
                }
                else
                {
                    // We allow multiple files per assay run, so give a UI that lets the user mix and match
                    // between existing ones and new ones
                    result.add(new FileUploadDataCollector<>(getMaxFileInputs(), reusableFiles));
                }
            }
            else
            {
                // Normal (non-rerun) scenario
                if (uploadedFiles != null)
                {
                    result.add(new PreviouslyUploadedDataCollector<>(uploadedFiles));
                }
                result.add(new FileUploadDataCollector<>(getMaxFileInputs()));
            }
        }
        return result;
    }

    private void addReusableData(Map<String, org.labkey.vfs.FileLike> reusableFiles, ExpData inputData)
    {
        // Not all datas are associated with a file
        if (inputData.getFile() != null)
        {
            String key = AssayDataCollector.PRIMARY_FILE + (reusableFiles.isEmpty() ? "" : Integer.toString(reusableFiles.size()));
            File f = inputData.getFile();
            if (f != null)
            {
                reusableFiles.put(key, org.labkey.vfs.FileSystemLike.wrapFile(f));
            }
        }
    }

    @Override
    public AssayRunCreator<?> getRunCreator()
    {
        return new DefaultAssayRunCreator<>(this);
    }

    @Override
    public ExpProtocol createAssayDefinition(User user, Container container, String name, String description, ExpProtocol.Status status, @NotNull XarContext context)
            throws ExperimentException
    {
        String protocolLsid = getAssayProtocolLsid(container, name, context);

        ExpProtocol protocol = ExperimentService.get().createExpProtocol(container, ExpProtocol.ApplicationType.ExperimentRun, name);
        protocol.setProtocolDescription(description);
        protocol.setLSID(protocolLsid);
        protocol.setMaxInputMaterialPerInstance(1);
        protocol.setMaxInputDataPerInstance(1);
        protocol.setStatus(status);

        return ExperimentService.get().insertSimpleProtocol(protocol, user);
    }

    protected String getAssayProtocolLsid(Container container, String assayName, XarContext context)
    {
        return new Lsid(_protocolLSIDPrefix, "Folder-" + container.getRowId(), assayName).toString();
    }

    @Override
    @Nullable
    public Pair<ExpProtocol.AssayDomainTypes, DomainProperty> findTargetStudyProperty(ExpProtocol protocol)
    {
        DomainProperty targetStudyDP;

        Domain domain = getResultsDomain(protocol);
        if (domain != null && null != (targetStudyDP = domain.getPropertyByName(AbstractAssayProvider.TARGET_STUDY_PROPERTY_NAME)))
            return new Pair<>(ExpProtocol.AssayDomainTypes.Result, targetStudyDP);

        domain = getRunDomain(protocol);
        if (domain != null && null != (targetStudyDP = domain.getPropertyByName(AbstractAssayProvider.TARGET_STUDY_PROPERTY_NAME)))
            return new Pair<>(ExpProtocol.AssayDomainTypes.Run, targetStudyDP);

        domain = getBatchDomain(protocol);
        if (domain != null && null != (targetStudyDP = domain.getPropertyByName(AbstractAssayProvider.TARGET_STUDY_PROPERTY_NAME)))
            return new Pair<>(ExpProtocol.AssayDomainTypes.Batch, targetStudyDP);

        return null;
    }

    // CONSIDER: combining with .getTargetStudy()
    // UNDONE: Doesn't look at TargetStudy in Results domain yet.
    @Override
    public Set<Container> getAssociatedStudyContainers(ExpProtocol protocol, Collection<Long> rowIds)
    {
        Pair<ExpProtocol.AssayDomainTypes, DomainProperty> pair = findTargetStudyProperty(protocol);
        if (pair == null)
            return Collections.emptySet();

        DomainProperty targetStudyColumn = pair.second;

        ResolverCache cache = new ResolverCache();

        Set<Container> result = new HashSet<>();

        for (ExpData data : getDatasForResultRows(rowIds, protocol, cache))
        {
            Container container = null;
            if (data.getRunId() != null)
            {
                ExpRun run = cache.getRun(data.getRunId());
                if (run != null)
                {
                    // Ignore Results domain TargetStudy for now.
                    // The participant resolver will find the TargetStudy on the row.
                    ExpObject source = pair.first == ExpProtocol.AssayDomainTypes.Run ? run : cache.getBatch(run);

                    if (source != null)
                    {
                        Map<String, Object> properties = OntologyManager.getProperties(source.getContainer(), source.getLSID());
                        String targetStudyId = (String) properties.get(targetStudyColumn.getPropertyURI());

                        if (targetStudyId != null)
                            container = ContainerManager.getForId(targetStudyId);
                    }
                }
            }
            result.add(container);
        }
        return result;
    }

    @Nullable
    public final ExpData getDataForDataRow(long resultRowId, ExpProtocol protocol)
    {
        Set<ExpData> matches = getDatasForResultRows(Collections.singleton(resultRowId), protocol, new ResolverCache());
        return matches.isEmpty() ? null : matches.iterator().next();
    }

    /** Resolve result rows to their owning ExpData object. Optional method for assays that support link to study */
    public Set<ExpData> getDatasForResultRows(Collection<Long> rowIds, ExpProtocol protocol, ResolverCache cache)
    {
        return Collections.emptySet();
    }

    public static class ResolverCache
    {
        private final Map<Long, ExpData> _dataById = new LongHashMap<>();
        private final Map<Long, ExpRun> _runById = new LongHashMap<>();
        private final Map<ExpRun, ExpExperiment> _batchByRun = new HashMap<>();

        private <K, T extends ExpObject> T get(K key, Map<K, T> cache, Supplier<T> supplier)
        {
            if (key == null)
            {
                return null;
            }
            // Don't use computeIfAbsent() because it treats null values as if they weren't in the map at all
            if (cache.containsKey(key))
            {
                return cache.get(key);
            }
            T result = supplier.get();
            cache.put(key, result);
            return result;

        }

        public ExpData getDataById(long dataId)
        {
            return get(dataId, _dataById, () -> ExperimentService.get().getExpData(dataId));
        }

        public ExpRun getRun(long runId)
        {
            return get(runId, _runById, () -> ExperimentService.get().getExpRun(runId));
        }

        public ExpExperiment getBatch(ExpRun run)
        {
            return get(run, _batchByRun, () -> AssayService.get().findBatch(run));
        }
    }

    @Override
    public ActionURL getImportURL(Container container, ExpProtocol protocol)
    {
        return PageFlowUtil.urlProvider(AssayUrls.class).getProtocolURL(container, protocol, UploadWizardAction.class);
    }

    public static ParticipantVisitResolverType findType(String name, List<ParticipantVisitResolverType> types)
    {
        if (name == null)
        {
            return null;
        }

        String decodedName = ParticipantVisitResolverType.Serializer.decodeBaseStringValue(name);
        if (decodedName == null)
        {
            return null;
        }
        for (ParticipantVisitResolverType type : types)
        {
            if (decodedName.equals(type.getName()))
            {
                return type;
            }
        }
        throw new NotFoundException("Unexpected resolver type: " + name);
    }

    private Set<String> getPropertyDomains(ExpProtocol protocol)
    {
        Set<String> result = new HashSet<>();
        for (ObjectProperty prop : protocol.getObjectProperties().values())
        {
            Lsid lsid = new Lsid(prop.getPropertyURI());
            if (lsid.getNamespacePrefix() != null && lsid.getNamespacePrefix().startsWith(ExpProtocol.ASSAY_DOMAIN_PREFIX))
            {
                result.add(prop.getPropertyURI());
            }
        }
        return result;
    }

    @Override
    public @NotNull List<Domain> getDomains(ExpProtocol protocol)
    {
        List<Domain> domains = new ArrayList<>();
        for (String uri : getPropertyDomains(protocol))
        {
            Domain domain = PropertyService.get().getDomain(protocol.getContainer(), uri);
            if (domain != null)
                domains.add(domain);
        }

        // Rely on the assay provider to return a list of default domains in the right order (Collections.sort() is
        // stable so that domains that haven't been inserted and have id 0 stay in the same order), and rely on the fact
        // that they get inserted in the same order, so they will have ascending ids.
        domains.sort(Comparator.comparing(Domain::getTypeId));

        return domains;
    }

    @Override
    public @NotNull List<Pair<Domain, Map<DomainProperty, Object>>> getDomainsAndDefaultValues(ExpProtocol protocol)
    {
        List<Pair<Domain, Map<DomainProperty, Object>>> domainAndDefaultValues = new ArrayList<>();
        for (Domain domain : getDomains(protocol))
        {
            Map<DomainProperty, Object> values = DefaultValueService.get().getDefaultValues(domain.getContainer(), domain);
            domainAndDefaultValues.add(Pair.of(domain, values));
        }

        return domainAndDefaultValues;
    }

    @Override
    public Pair<ExpProtocol, List<Pair<Domain, Map<DomainProperty, Object>>>> getAssayTemplate(User user, Container targetContainer)
    {
        ExpProtocol copy = ExperimentService.get().createExpProtocol(targetContainer, ExpProtocol.ApplicationType.ExperimentRun, "Unknown");
        copy.setName(null);
        return new Pair<>(copy, createDefaultDomains(targetContainer, user));
    }

    @Override
    public Pair<ExpProtocol, List<Pair<Domain, Map<DomainProperty, Object>>>> getAssayTemplate(User user, Container targetContainer, ExpProtocol toCopy)
    {
        ExpProtocol copy = ExperimentService.get().createExpProtocol(targetContainer, toCopy.getApplicationType(), toCopy.getName());
        copy.setDescription(toCopy.getDescription());
        Map<String, ObjectProperty> copiedProps = new HashMap<>();
        for (ObjectProperty prop : toCopy.getObjectProperties().values())
        {
            copiedProps.put(createPropertyURI(copy, prop.getName()), prop);
        }
        copy.setObjectProperties(copiedProps);

        List<Pair<Domain, Map<DomainProperty, Object>>> originalDomains = getDomainsAndDefaultValues(toCopy);
        List<Pair<Domain, Map<DomainProperty, Object>>> copiedDomains = new ArrayList<>(originalDomains.size());
        for (Pair<Domain, Map<DomainProperty, Object>> domainInfo : originalDomains)
        {
            Domain domain = domainInfo.getKey();
            Map<DomainProperty, Object> originalDefaults = domainInfo.getValue();
            Map<DomainProperty, Object> copiedDefaults = new HashMap<>();

            String uri = domain.getTypeURI();
            Lsid domainLsid = new Lsid(uri);
            String name = domain.getName();
            String defaultPrefix = toCopy.getName() + " ";
            if (name.startsWith(defaultPrefix))
                name = name.substring(defaultPrefix.length());
            Domain domainCopy = PropertyService.get().createDomain(targetContainer, getPresubstitutionLsid(domainLsid.getNamespacePrefix()), name);
            domainCopy.setDescription(domain.getDescription());
            for (DomainProperty propSrc : domain.getProperties())
            {
                DomainProperty propCopy = domainCopy.addProperty();
                copiedDefaults.put(propCopy, originalDefaults.get(propSrc));
                propCopy.copyFrom(propSrc, targetContainer);
            }
            copiedDomains.add(new Pair<>(domainCopy, copiedDefaults));
        }
        return new Pair<>(copy, copiedDomains);
    }

    @Override
    public boolean isFileLinkPropertyAllowed(ExpProtocol protocol, Domain domain)
    {
        Lsid domainLsid = new Lsid(domain.getTypeURI());
        return domainLsid.getNamespacePrefix().equals(ExpProtocol.ASSAY_DOMAIN_BATCH) ||
                domainLsid.getNamespacePrefix().equals(ExpProtocol.ASSAY_DOMAIN_RUN) ||
                domainLsid.getNamespacePrefix().equals(ExpProtocol.ASSAY_DOMAIN_DATA);
    }

    // UNDONE: also look at result row for TargetStudy
    // CONSIDER: combine with .getAssociatedStudyContainer()
    public Container getTargetStudy(ExpRun run)
    {
        ExpProtocol protocol = run.getProtocol();
        Domain batchDomain = getBatchDomain(protocol);
        List<? extends DomainProperty> batchColumns = batchDomain.getProperties();
        Domain runDomain = getRunDomain(protocol);
        List<? extends DomainProperty> runColumns = runDomain.getProperties();

        List<DomainProperty> pds = new ArrayList<>();
        pds.addAll(runColumns);
        pds.addAll(batchColumns);

        Map<String, ObjectProperty> props = new HashMap<>(run.getObjectProperties());
        ExpExperiment batch = AssayService.get().findBatch(run);
        if (batch != null)
        {
            props.putAll(batch.getObjectProperties());
        }

        for (DomainProperty pd : pds)
        {
            ObjectProperty prop = props.get(pd.getPropertyURI());
            if (prop != null && TARGET_STUDY_PROPERTY_NAME.equals(pd.getName()))
            {
                return ContainerManager.getForId(prop.getStringValue());
            }
        }
        return null;
    }

    private Map<String, Set<String>> _requiredDomainProperties;

    @Override
    public boolean isMandatoryDomainProperty(Domain domain, String propertyName)
    {
        if (_requiredDomainProperties == null)
            _requiredDomainProperties = getRequiredDomainProperties();

        Lsid domainLsid = new Lsid(domain.getTypeURI());
        String domainPrefix = domainLsid.getNamespacePrefix();

        Set<String> domainSet = _requiredDomainProperties.get(domainPrefix);
        return domainSet != null && domainSet.contains(propertyName);
    }

    protected Map<String, Set<String>> getRequiredDomainProperties()
    {
        Map<String, Set<String>> domainMap = new HashMap<>();
        Set<String> batchProperties = new HashSet<>();
        domainMap.put(ExpProtocol.ASSAY_DOMAIN_BATCH, batchProperties);
        batchProperties.add(PARTICIPANT_VISIT_RESOLVER_PROPERTY_NAME);
        return domainMap;
    }

    @Override
    public boolean allowDefaultValues(Domain domain)
    {
        Lsid domainLsid = new Lsid(domain.getTypeURI());
        return !ExpProtocol.ASSAY_DOMAIN_DATA.equals(domainLsid.getNamespacePrefix());
    }

    @Override
    public DefaultValueType[] getDefaultValueOptions(Domain domain)
    {
        return DefaultValueType.values();
    }

    @Override
    public DefaultValueType getDefaultValueDefault(Domain domain)
    {
        return DefaultValueType.LAST_ENTERED;
    }

    @Override
    public boolean hasCustomView(IAssayDomainType domainType, boolean details)
    {
        return false;
    }

    @Override
    public ModelAndView createBeginView(ViewContext context, ExpProtocol protocol)
    {
        return null;
    }

    @Override
    public ModelAndView createBatchesView(ViewContext context, ExpProtocol protocol)
    {
        return null;
    }

    @Override
    public ModelAndView createBatchDetailsView(ViewContext context, ExpProtocol protocol, ExpExperiment batch)
    {
        return null;
    }

    @Override
    public ModelAndView createRunsView(ViewContext context, ExpProtocol protocol)
    {
        return null;
    }

    @Override
    public ModelAndView createRunDetailsView(ViewContext context, ExpProtocol protocol, ExpRun run)
    {
        return null;
    }

    @Override
    public ModelAndView createResultsView(ViewContext context, ExpProtocol protocol, BindException errors)
    {
        return null;
    }

    @Override
    public ModelAndView createResultDetailsView(ViewContext context, ExpProtocol protocol, ExpData data, Object dataRowId)
    {
        AssayProtocolSchema schema = createProtocolSchema(context.getUser(), context.getContainer(), protocol, null);
        QuerySettings settings = schema.getSettings(context, AssayProtocolSchema.DATA_TABLE_NAME, AssayProtocolSchema.DATA_TABLE_NAME);
        QueryView queryView = schema.createDataQueryView(context, settings, null);

        DataRegion region = new DataRegion();

        // remove the DetailsColumn from the column list
        List<DisplayColumn> columns = queryView.getDisplayColumns();
        columns.removeIf(column -> column instanceof DetailsColumn);
        region.setDisplayColumns(columns);

        ExpRun run = data.getRun();
        ActionURL runUrl = PageFlowUtil.urlProvider(AssayUrls.class).getAssayResultsURL(
            context.getContainer(), protocol,
            queryView.getTable().getContainerFilter(), run.getRowId());

        ButtonBar bb = new ButtonBar();
        bb.getList().add(new ActionButton("Show Run", runUrl));
        region.setButtonBar(bb, DataRegion.MODE_DETAILS);

        return new DetailsView(region, dataRowId);
    }

    @Override
    public void deleteProtocol(ExpProtocol protocol, User user, @Nullable final String auditUserComment) throws ExperimentException
    {
        List<Domain> domains = getDomains(protocol);

        Set<Container> defaultValueContainers = new HashSet<>();
        defaultValueContainers.add(protocol.getContainer());
        defaultValueContainers.addAll(protocol.getExpRunContainers());
        clearDefaultValues(defaultValueContainers, domains);

        for (Domain domain : domains)
        {
            for (DomainProperty prop : domain.getProperties())
            {
                prop.delete();
            }
            try
            {
                domain.delete(user, auditUserComment);
            }
            catch (DomainNotFoundException e)
            {
                throw new ExperimentException(e);
            }

            // Make sure we kill the pointer to the domain as well
            PropertyDescriptor prop = OntologyManager.getPropertyDescriptor(domain.getTypeURI(), domain.getContainer());
            if (prop != null)
            {
                OntologyManager.deletePropertyDescriptor(prop);
            }
        }

        // Issue 48101: Grid views are not cleaned up for assay protocol tables after assay delete
        AssayProvider provider = AssayService.get().getProvider(protocol);
        AssayProtocolSchema schema = provider != null ? provider.createProtocolSchema(user, protocol.getContainer(), protocol, null) : null;
        if (schema != null)
            QueryService.get().fireQueryDeleted(user, protocol.getContainer(), null, schema.getSchemaPath(), schema.getTableNames());

        // Take care of a few extra settings, such as whether runs and data rows are editable
        for (Map.Entry<String, ObjectProperty> entry : protocol.getObjectProperties().entrySet())
        {
            if (entry.getKey().startsWith(protocol.getLSID() + "#"))
            {
                PropertyDescriptor prop = OntologyManager.getPropertyDescriptor(entry.getKey(), protocol.getContainer());
                if (prop != null)
                {
                    OntologyManager.deletePropertyDescriptor(prop);
                }
            }
        }
    }

    private void clearDefaultValues(Set<Container> containers, List<Domain> domains)
    {
        for (Domain domain : domains)
        {
            for (Container container : containers)
                DefaultValueService.get().clearDefaultValues(container, domain);
        }
    }


    @Override
    public Class<? extends Controller> getDesignerAction()
    {
        return DesignerAction.class;
    }

    /**
     * Adds the materials as inputs to the run as a whole, plus as inputs for the "work" node for the run.
     * @param materialInputs Map of materials to roles. If role is null, a generic role of "Sample" will be used.
     */
    public static void addInputMaterials(ExpRun expRun, User user, Map<ExpMaterial, String> materialInputs)
    {
        if (materialInputs.isEmpty())
            return;

        for (ExpProtocolApplication protApp : expRun.getProtocolApplications())
        {
            if (!ExpProtocol.ApplicationType.ExperimentRunOutput.equals(protApp.getApplicationType()))
            {
                Map<ExpMaterial, String> newInputs = new LinkedHashMap<>(materialInputs);
                for (ExpMaterial material : protApp.getInputMaterials())
                    newInputs.remove(material);

                Map<String, Set<Long>> inputGroups = new HashMap<>();
                for (Map.Entry<ExpMaterial, String> entry : newInputs.entrySet())
                {
                    ExpMaterial newInput = entry.getKey();
                    String role = entry.getValue();
                    if (role == null)
                    {
                        ExpSampleType st = newInput.getSampleType();
                        role = st != null ? st.getName() : "Sample";
                    }

                    inputGroups.computeIfAbsent(role, _ -> new HashSet<>()).add(newInput.getRowId());
                }

                for (var entry : inputGroups.entrySet())
                    protApp.addMaterialInputs(user, entry.getValue(), entry.getKey(), null);
            }
        }
    }

    @Override
    public boolean hasUsefulDetailsPage()
    {
        return true;
    }

    private static final String SCRIPT_PATH_DELIMITER = "|";

    @Override
    public Pair<ValidationException, Pair<String, String>> setValidationAndAnalysisScripts(ExpProtocol protocol, @NotNull List<AnalysisScript> scripts) throws ExperimentException
    {
        Map<String, ObjectProperty> props = new HashMap<>(protocol.getObjectProperties());
        String propertyURI = createPropertyURI(protocol, TRANSFORM_SCRIPT_PROPERTY_NAME);
        ValidationException validationErrors = new ValidationException();

        for (AnalysisScript script : scripts)
        {
            FileLike scriptFile = script.getScript();
            String ext = FileUtil.getExtension(scriptFile);
            if (scriptFile.isFile() && ext != null)
            {
                validateScriptLocation(protocol.getContainer(), scriptFile, validationErrors);

                ScriptEngine engine = LabKeyScriptEngineManager.get().getEngineByExtension(protocol.getContainer(), ext, LabKeyScriptEngineManager.EngineContext.pipeline);
                if (engine != null)
                {
                    // check for deprecated tokens in text scripts
                    if (!(engine instanceof ExternalScriptEngine ese && ese.isBinary(scriptFile)))
                    {
                        String scriptText;
                        try (InputStream is = scriptFile.openInputStream())
                        {
                            scriptText = IOUtils.toString(is, StringUtilsLabKey.DEFAULT_CHARSET);
                        }
                        catch (IOException e)
                        {
                            throw new ExperimentException("Failed to read script: " + e.getMessage(), e);
                        }

                        validationErrors.addErrors(ParamReplacementSvc.get().validateDeprecatedReplacements(scriptText, scriptFile.getName()));
                    }
                }
                else
                {
                    validationErrors.addError(new SimpleValidationError("Script engine for the extension '" + ext + "' has not been registered.", null, SEVERITY.ERROR, new HelpTopic("configureScripting")));
                }
            }
            else
            {
                validationErrors.addError(new SimpleValidationError("The transform script '" + scriptFile.getPath() + "' is invalid or does not exist.", null, SEVERITY.ERROR));
            }
        }

        // don't persist if any validation error has severity=ERROR
        if (validationErrors.getErrors().stream().anyMatch(e -> SEVERITY.ERROR == e.getSeverity()))
            return new Pair<>(validationErrors, null);

        JSONArray json = AnalysisScript.toJson(scripts);
        ObjectProperty oldProp = props.get(propertyURI);
        String oldJson = oldProp == null ? null : oldProp.getStringValue();
        if (json != null)
        {
            ObjectProperty prop = new ObjectProperty(protocol.getLSID(), protocol.getContainer(),
                    propertyURI, json.toString());
            props.put(propertyURI, prop);
        }
        else
        {
            props.remove(propertyURI);
        }
        protocol.setObjectProperties(props);

        return new Pair<>(validationErrors, new Pair<>(oldJson, json == null ? null : json.toString()));
    }

    /** Property name suffix used when storing transform scripts on assay protocol objects */
    public static final String TRANSFORM_SCRIPT_PROPERTY_NAME = "TransformScript";

    /**
     * Deprecated feature flag. When enabled, transform scripts may live at arbitrary file system paths instead of
     * being confined to the assay design container's @scripts directory. Registered by AssayModule.
     */
    public static final String DEPRECATED_ARBITRARY_TRANSFORM_SCRIPT_PATHS = "arbitraryTransformScriptPaths";

    /**
     * GitHub Issue #159: transform scripts configured on an assay design must reside in that design's container's
     * {@code @scripts} directory, which only platform developers can write to. Module-provided scripts are supplied
     * via {@link Scope#ASSAY_TYPE} and never reach this code path, so every script persisted with a design must be
     * under {@code @scripts}.
     */
    private void validateScriptLocation(Container container, FileLike scriptFile, ValidationException validationErrors)
    {
        String error = getScriptLocationError(container, scriptFile);
        if (error != null)
            validationErrors.addError(new SimpleValidationError(error, null, SEVERITY.ERROR, new HelpTopic("programmaticQC")));
    }

    /** Returns an error message if the script lies outside the container's @scripts directory, otherwise null. */
    public static @Nullable String getScriptLocationError(Container container, FileLike scriptFile)
    {
        if (OptionalFeatureService.get().isFeatureEnabled(DEPRECATED_ARBITRARY_TRANSFORM_SCRIPT_PATHS))
            return null;

        FileContentService fileContentService = FileContentService.get();
        if (fileContentService == null)
        {
            LOG.warn("FileContentService is not available; unable to validate the location of transform script '{}'.", scriptFile.toNioPathForRead());
            return null;
        }

        // Returns null when there's no usable file root and for cloud roots, which have no @scripts directory at all
        // (see ScriptsResourceProvider).
        java.nio.file.Path scriptsDir = fileContentService.getFileRootPath(container, FileContentService.ContentType.scripts);
        if (scriptsDir == null)
        {
            LOG.warn("Skipping the {} location check for transform script '{}': unable to resolve the directory for container '{}'.",
                    FileContentService.SCRIPTS_LINK, scriptFile.toNioPathForRead(), container.getPath());
            return null;
        }

        // Normalize both sides (strip "." and "..", correct case on case-insensitive file systems) before comparing
        File scriptsDirFile = FileUtil.getAbsoluteCaseSensitiveFile(scriptsDir.toFile());
        File normalizedScriptFile = FileUtil.getAbsoluteCaseSensitiveFile(scriptFile.toNioPathForRead().toFile());

        if (!URIUtil.isDescendant(scriptsDirFile.toURI(), normalizedScriptFile.toURI()))
            return "The transform script must exist within this folder's " + FileContentService.SCRIPTS_LINK + " directory.";
        return null;
    }

    @NotNull
    @Override
    public List<AnalysisScript> getValidationAndAnalysisScripts(ExpProtocol protocol, Scope scope)
    {
        List<AnalysisScript> result = new ArrayList<>();
        if (scope == Scope.ASSAY_DEF || scope == Scope.ALL)
        {
            ObjectProperty transformScripts = protocol.getObjectProperties().get(createPropertyURI(protocol, TRANSFORM_SCRIPT_PROPERTY_NAME));
            if (transformScripts != null)
            {
                List<AnalysisScript> scripts = AnalysisScript.fromJson(transformScripts.getStringValue());
                if (scripts != null)
                    return scripts;

                // try the legacy serialization
                for (String scriptPath : transformScripts.getStringValue().split("\\" + SCRIPT_PATH_DELIMITER))
                    result.add(new AnalysisScript(new File(scriptPath), Set.of(DataTransformService.TransformOperation.INSERT)));
            }
        }
        return result;
    }

    @Override
    public void setSaveScriptFiles(ExpProtocol protocol, boolean save)
    {
        setBooleanProperty(protocol, SAVE_SCRIPT_FILES_PROPERTY_SUFFIX, save);
    }

    private void setBooleanProperty(ExpProtocol protocol, String propertySuffix, boolean value)
    {
        Map<String, ObjectProperty> props = new HashMap<>(protocol.getObjectProperties());

        String propertyURI = createPropertyURI(protocol, propertySuffix);
        ObjectProperty prop = new ObjectProperty(protocol.getLSID(), protocol.getContainer(), propertyURI, value);
        props.put(propertyURI, prop);

        protocol.setObjectProperties(props);
    }

    @Override
    public void setEditableResults(ExpProtocol protocol, boolean editable)
    {
        setBooleanProperty(protocol, EDITABLE_RESULTS_PROPERTY_SUFFIX, editable);
    }

    @Override
    public boolean supportsEditableResults()
    {
        return false;
    }

    @Override
    public boolean isEditableResults(ExpProtocol protocol)
    {
        return supportsEditableResults() && Boolean.TRUE.equals(getBooleanProperty(protocol, EDITABLE_RESULTS_PROPERTY_SUFFIX));
    }

    @Override
    public void setEditableRuns(ExpProtocol protocol, boolean editable)
    {
        setBooleanProperty(protocol, EDITABLE_RUNS_PROPERTY_SUFFIX, editable);
    }

    @Override
    public boolean isEditableRuns(ExpProtocol protocol)
    {
        return Boolean.TRUE.equals(getBooleanProperty(protocol, EDITABLE_RUNS_PROPERTY_SUFFIX));
    }

    @Override
    public boolean supportsBackgroundUpload()
    {
        return false;
    }

    @Override
    public ReRunSupport getReRunSupport()
    {
        return ReRunSupport.None;
    }

    @Override
    public boolean isExclusionSupported()
    {
        return false;
    }

    @Override
    public void setBackgroundUpload(ExpProtocol protocol, boolean background)
    {
        setBooleanProperty(protocol, BACKGROUND_UPLOAD_PROPERTY_SUFFIX, background);
    }

    @Override
    public boolean isBackgroundUpload(ExpProtocol protocol)
    {
        return supportsBackgroundUpload() && Boolean.TRUE.equals(getBooleanProperty(protocol, BACKGROUND_UPLOAD_PROPERTY_SUFFIX));
    }

    @Override
    public boolean isSaveScriptFiles(ExpProtocol protocol)
    {
        return Boolean.TRUE.equals(getBooleanProperty(protocol, SAVE_SCRIPT_FILES_PROPERTY_SUFFIX));
    }

    @Override @Nullable
    public AssaySaveHandler getSaveHandler()
    {
        return null;
    }

    @Override
    public AssayRunUploadContext.Factory<? extends AbstractAssayProvider, ? extends AssayRunUploadContext.Factory<?, ?>> createRunUploadFactory(ExpProtocol protocol, ViewContext context)
    {
        return new AssayRunUploadContextImpl.Factory<>(protocol, this, context);
    }

    @Override
    public AssayRunUploadContext.Factory<? extends AbstractAssayProvider, ? extends AssayRunUploadContext.Factory<?, ?>> createRunUploadFactory(ExpProtocol protocol, User user, Container c)
    {
        return new AssayRunUploadContextImpl.Factory<>(protocol, this, user, c);
    }

    protected Boolean getBooleanProperty(ExpProtocol protocol, String propertySuffix)
    {
        ObjectProperty prop = protocol.getObjectProperties().get(createPropertyURI(protocol, propertySuffix));

        if (prop != null && prop.value() instanceof Boolean b)
            return b;

        return null;
    }

    private static String createPropertyURI(ExpProtocol protocol, String propertySuffix)
    {
        return protocol.getLSID() + "#" + propertySuffix;
    }

    @Override
    @Nullable public AssayDataType getDataType()
    {
        return _dataType;
    }

    @NotNull
    @Override
    public List<AssayDataType> getRelatedDataTypes()
    {
        return emptyList();
    }

    public void setMaxFileInputs(int maxFileInputs)
    {
        _maxFileInputs = maxFileInputs;
    }

    public int getMaxFileInputs()
    {
        return _maxFileInputs;
    }

    /**
     * Return the helper to handle data exchange between the server and external scripts.
     */
    @Override
    public DataExchangeHandler createDataExchangeHandler()
    {
        return null;
    }

    @Override
    public AssayRunDatabaseContext<?> createRunDatabaseContext(ExpRun run, User user, HttpServletRequest request)
    {
        return new AssayRunDatabaseContext<>(run, user, request);
    }

    @Override
    public AssayRunAsyncContext<?> createRunAsyncContext(AssayRunUploadContext<?> context) throws IOException, ExperimentException
    {
        return new AssayRunAsyncContext<>(context);
    }

    @Override
    public List<NavTree> getHeaderLinks(ViewContext viewContext, ExpProtocol protocol, ContainerFilter containerFilter)
    {
        List<NavTree> result = new ArrayList<>();

        NavTree manageMenu = getManageMenuNavTree(viewContext, protocol);
        if (manageMenu.getChildCount() > 0) result.add(manageMenu);

        result.add(new NavTree("view batches", PageFlowUtil.addLastFilterParameter(PageFlowUtil.urlProvider(AssayUrls.class).getAssayBatchesURL(viewContext.getContainer(), protocol, containerFilter), AssayProtocolSchema.getLastFilterScope(protocol))));
        result.add(new NavTree("view runs", PageFlowUtil.addLastFilterParameter(PageFlowUtil.urlProvider(AssayUrls.class).getAssayRunsURL(viewContext.getContainer(), protocol, containerFilter), AssayProtocolSchema.getLastFilterScope(protocol))));
        result.add(new NavTree("view results", PageFlowUtil.addLastFilterParameter(PageFlowUtil.urlProvider(AssayUrls.class).getAssayResultsURL(viewContext.getContainer(), protocol, containerFilter), AssayProtocolSchema.getLastFilterScope(protocol))));
        if (isBackgroundUpload(protocol))
        {
            ActionURL url = PageFlowUtil.urlProvider(AssayUrls.class).getShowUploadJobsURL(viewContext.getContainer(), protocol, containerFilter);
            result.add(new NavTree("view upload jobs", PageFlowUtil.addLastFilterParameter(url, AssayProtocolSchema.getLastFilterScope(protocol))));
        }

        StudyPublishService svc = StudyPublishService.get();

        if (AuditLogService.get().isViewable() && null != svc)
            result.add(new NavTree("view link to study history", svc.getPublishHistory(viewContext.getContainer(),
                    Dataset.PublishSource.Assay, protocol.getRowId(), containerFilter)));

        return result;
    }

    private NavTree getManageMenuNavTree(ViewContext context, ExpProtocol protocol)
    {
        Container protocolContainer = protocol.getContainer();
        Container contextContainer = context.getContainer();
        NavTree manageMenu = new NavTree(MANAGE_ASSAY_DESIGN_LINK);

        final AssayUrls assayUrls = Objects.requireNonNull(PageFlowUtil.urlProvider(AssayUrls.class));
        final ExperimentUrls experimentUrls = Objects.requireNonNull(PageFlowUtil.urlProvider(ExperimentUrls.class));

        if (allowUpdate(context, protocol))
        {
            ActionURL editURL = assayUrls.getDesignerURL(protocolContainer, protocol, false, context.getActionURL());
            if (editURL != null)
            {
                var child = manageMenu.addChild("Edit assay design","");
                if (protocolContainer.equals(contextContainer))
                    child.setHref(editURL.toString());
                else
                    child.setScript("if (window.confirm('This assay is defined in the " + protocolContainer.getPath() + " folder. Would you still like to edit it?')) { window.location = " + jsString(editURL.toString()) + "; } return false;");
            }

            ActionURL copyURL = assayUrls.getChooseCopyDestinationURL(protocol, protocolContainer);
            if (copyURL != null)
                manageMenu.addChild("Copy assay design", copyURL.toString());
        }

        if (allowDelete(context, protocol))
        {
            manageMenu.addChild("Delete assay design", experimentUrls.getDeleteProtocolURL(protocol, assayUrls.getAssayListURL(contextContainer)));
        }

        ActionURL exportURL = experimentUrls.getExportProtocolURL(protocolContainer, protocol);
        manageMenu.addChild("Export assay design", exportURL.toString());

        if (contextContainer.hasPermission(context.getUser(), AdminPermission.class))
        {
            List<Domain> domains = getDomains(protocol);
            if (!domains.isEmpty())
            {
                NavTree setDefaultsTree = new NavTree(SET_DEFAULT_VALUES_LINK);
                for (Domain domain : domains)
                {
                    if (allowDefaultValues(domain) && !domain.getProperties().isEmpty())
                    {
                        ActionURL url = assayUrls.getSetDefaultValuesAssayURL(contextContainer, getName(), domain, context.getActionURL());
                        setDefaultsTree.addChild(domain.getName(), url);
                    }
                }
                if (setDefaultsTree.hasChildren())
                {
                    manageMenu.addChild(setDefaultsTree);
                }
            }
        }

        // add registered AssayHeaderLinkProvider's manage assay links
        for (AssayHeaderLinkProvider headerLinkProvider : AssayService.get().getAssayHeaderLinkProviders())
        {
            manageMenu.addChildren(headerLinkProvider.getManageAssayDesignLinks(protocol, context.getContainer(), context.getUser()));
        }

        return manageMenu;
    }

    protected boolean allowUpdate(ViewContext viewContext, ExpProtocol protocol)
    {
        Container container = protocol.getContainer();
        return container.hasPermission(viewContext.getUser(), DesignAssayPermission.class);
    }

    protected boolean allowDelete(ViewContext viewContext, ExpProtocol protocol)
    {
        Container container = protocol.getContainer();
        // Just need to check DesignAssayPermission here.
        // Experiment/ConfirmDelete.jsp checks for getRunsWithoutPermission
        // ExperimentServiceImpl.deleteProtocolByRowIds checks for AdminPermission for assay runs
        return container.hasPermission(viewContext.getUser(), DesignAssayPermission.class);
    }

    @Override
    public String getRunLSIDPrefix()
    {
        return _runLSIDPrefix;
    }

    @Override
    public @Nullable String getResultRowLSIDPrefix()
    {
        return _resultRowLSIDPrefix;
    }

    @Override
    public @Nullable String getResultRowLSIDExpression()
    {
        if (getResultRowLSIDPrefix() == null)
            return null;

        // need to use same encoding as Lsid.encodePart
        return "urn:lsid:" + Lsid.encodePart(AppProps.getInstance().getDefaultLsidAuthority()) + ":" + Lsid.encodePart(getResultRowLSIDPrefix());
    }

    @Override
    public Pair<ExpProtocol, Integer> getAssayResultRowIdFromLsid(Container container, Lsid assayResultRowLsid)
    {
        assert getResultRowLSIDPrefix().equals(assayResultRowLsid.getNamespacePrefix());
        String namespaceSuffix = assayResultRowLsid.getNamespaceSuffix();

        // LSID namespace suffix format expected to be: "Protocol-" + <protocol-row-id>
        ExpProtocol protocol = null;
        if (namespaceSuffix.startsWith("Protocol-"))
        {
            try
            {
                int protocolId = Integer.parseInt(namespaceSuffix.substring("Protocol-".length()));
                if (protocolId > 0)
                    protocol = ExperimentService.get().getExpProtocol(protocolId);
            }
            catch (NumberFormatException ex)
            {
                // ignore
            }
        }

        if (protocol == null)
            return null;

        // LSID object id expected to be rowId
        int rowId = -1;
        try
        {
            rowId = Integer.parseInt(assayResultRowLsid.getObjectId());
        }
        catch (NumberFormatException ex)
        {
            // ignore
        }

        if (rowId <= 0)
            return null;

        return Pair.of(protocol, rowId);
    }

    @Override
    public Module getDeclaringModule()
    {
        return _declaringModule;
    }

    @Override
    @NotNull
    public Set<Module> getRequiredModules()
    {
        return Collections.unmodifiableSet(_requiredModules);
    }

    @Override
    public boolean supportsQC()
    {
        return false;
    }

    @Override
    public void setQCEnabled(ExpProtocol protocol, boolean qcEnabled)
    {
        if (supportsQC())
            setBooleanProperty(protocol, QC_ENABLED_PROPERTY_SUFFIX, qcEnabled);
    }

    @Override
    public boolean isQCEnabled(ExpProtocol protocol)
    {
        return supportsQC() && Boolean.TRUE.equals(getBooleanProperty(protocol, QC_ENABLED_PROPERTY_SUFFIX));
    }

    @Override
    public boolean supportsPlateMetadata(ExpProtocol protocol)
    {
        return false;
    }

    @Override
    public void setPlateMetadataEnabled(ExpProtocol protocol, boolean metadataEnabled)
    {
        if (supportsPlateMetadata(protocol))
            setBooleanProperty(protocol, PLATE_METADATA_PROPERTY_SUFFIX, metadataEnabled);
    }

    @Override
    public boolean isPlateMetadataEnabled(ExpProtocol protocol)
    {
        return supportsPlateMetadata(protocol) && Boolean.TRUE.equals(getBooleanProperty(protocol, PLATE_METADATA_PROPERTY_SUFFIX));
    }

    @Override
    public @NotNull List<FilterCriteria> getFilterCriteria(ExpProtocol protocol)
    {
        Domain resultsDomain = getResultsDomainIfExists(protocol);
        if (resultsDomain == null)
            return Collections.emptyList();

        return getFilterCriteria(protocol, resultsDomain);
    }

    protected @NotNull List<FilterCriteria> getFilterCriteria(ExpProtocol protocol, Domain resultsDomain)
    {
        return Collections.emptyList();
    }

    @Override
    public boolean hasFilterCriteria(ExpProtocol protocol)
    {
        Domain resultsDomain = getResultsDomainIfExists(protocol);
        if (resultsDomain == null)
            return false;

        return hasFilterCriteria(protocol, resultsDomain);
    }

    protected boolean hasFilterCriteria(ExpProtocol protocol, Domain resultsDomain)
    {
        return false;
    }

    public record AssayFileMoveData(ExpRun run, Container sourceContainer, String fieldName, File sourceFile, File targetFile) {}

    public record AssayMoveData(Map<String, Integer> counts, Map<Long, List<AssayFileMoveData>> fileMovesByRunId) {}

    @Override
    public void moveRuns(List<ExpRun> runs, Container targetContainer, User user, AssayMoveData assayMoveData) throws ExperimentException
    {
        if (runs.isEmpty())
            return;

        Container sourceContainer = runs.getFirst().getContainer();
        ExpProtocol assayProtocol = runs.getFirst().getProtocol();

        ExperimentService experimentService = ExperimentService.get();

        Map<String, Integer> updateCounts = assayMoveData.counts;

        // update Experiment and batch properties
        moveRunsBatch(runs, sourceContainer, targetContainer, user, assayMoveData);

        // update ExperimentRun container, filepathroot, modified/modifiedby
        String filePathRoot = AssayRunUploadForm.getAssayDirectory(targetContainer, null).getAbsolutePath();
        TableInfo runsTable = experimentService.getTinfoExperimentRun();
        List<Long> runRowIds = runs.stream().map(ExpRun::getRowId).toList();
        SQLFragment updateSql = SQLFragment.unsafe("UPDATE ").append(runsTable)
                .unsafeAppend(" SET container = ").appendValue(targetContainer.getEntityId())
                .unsafeAppend(", modified = ").appendValue(new Date())
                .unsafeAppend(", modifiedby = ").appendValue(user.getUserId())
                .unsafeAppend(", filePathRoot = ").appendValue(filePathRoot)
                .unsafeAppend(" WHERE rowid ");
        runsTable.getSchema().getSqlDialect().appendInClauseSql(updateSql, runRowIds);
        int updateRunsCount = new SqlExecutor(runsTable.getSchema()).execute(updateSql);
        // N.B. The name "runs" is used to extract data for creating a notification in the apps, so keep it in sync
        // with the AssayRunDataType EntityDataType
        updateCounts.put("runs", updateCounts.getOrDefault("runs", 0) + updateRunsCount);

        FileContentService fileContentService = FileContentService.get();
        boolean canMoveFile = fileContentService != null && fileContentService.getFileRoot(sourceContainer) != null;
        // run property files need to be moved before exp.object
        // this is because view.objectproperiesview that's used to find run property is queried over exp.object.
        // the old container is needed to find the property correctly
        if (canMoveFile)
            updateRunFiles(runs, sourceContainer, targetContainer, user, assayMoveData);

        // update Exp.Object where object.objecturi IN experimentrun.lsid
        TableInfo expObjectTable = OntologyManager.getTinfoObject();
        updateSql = SQLFragment.unsafe("UPDATE ").append(expObjectTable)
                .unsafeAppend(" SET container = ").appendValue(targetContainer.getEntityId())
                .unsafeAppend(" WHERE objecturi IN ( SELECT lsid FROM ")
                .append(runsTable)
                .unsafeAppend(" WHERE rowid ");
        runsTable.getSchema().getSqlDialect().appendInClauseSql(updateSql, runRowIds);
        updateSql.unsafeAppend(")");
        int expObjectCount = new SqlExecutor(expObjectTable.getSchema()).execute(updateSql);

        // update Exp.Object where object.objecturi IN exp.data.lsid
        TableInfo expDataTable = experimentService.getTinfoData();
        updateSql = SQLFragment.unsafe("UPDATE ").append(expObjectTable)
                .unsafeAppend(" SET container = ").appendValue(targetContainer.getEntityId())
                .unsafeAppend(" WHERE objecturi IN ( SELECT lsid FROM ")
                .append(expDataTable)
                .unsafeAppend(" WHERE runid ");
        runsTable.getSchema().getSqlDialect().appendInClauseSql(updateSql, runRowIds);
        updateSql.unsafeAppend(")");
        expObjectCount += new SqlExecutor(expObjectTable.getSchema()).execute(updateSql);
        updateCounts.put("expObject", updateCounts.getOrDefault("expObject", 0) + expObjectCount);

        // update Exp.Data
        updateSql = SQLFragment.unsafe("UPDATE ").append(expDataTable)
                .unsafeAppend(" SET container = ").appendValue(targetContainer.getEntityId())
                .unsafeAppend(", modified = ").appendValue(new Date())
                .unsafeAppend(", modifiedby = ").appendValue(user.getUserId())
                .unsafeAppend(" WHERE runid ");
        expDataTable.getSchema().getSqlDialect().appendInClauseSql(updateSql, runRowIds);
        int expDataCount = new SqlExecutor(expDataTable.getSchema()).execute(updateSql);
        updateCounts.put("expData", updateCounts.getOrDefault("expData", 0) + expDataCount);

        // update exp.data.datafileurl
        if (canMoveFile)
            updateDataFileUrl(runs, sourceContainer, targetContainer, user, assayMoveData);

        // handle results level data
        moveAssayResults(runs, assayProtocol, sourceContainer, targetContainer, user, assayMoveData);
    }

    private void moveRunsBatch(List<ExpRun> runs, Container sourceContainer, Container targetContainer, User user, AssayMoveData assayMoveData) throws ExperimentException
    {
        Map<Long, List<AssayFileMoveData>> movedFiles = assayMoveData.fileMovesByRunId();

        Map<String, Integer> updateCounts = assayMoveData.counts;

        TableInfo experimentTable = ExperimentService.get().getTinfoExperiment();
        TableInfo runsTable = ExperimentService.get().getTinfoExperimentRun();
        List<Long> runBatchIds = runs.stream().map(ExpRun::getBatch).filter(Objects::nonNull).map(ExpExperiment::getRowId).toList();

        Map<Long, ExpExperiment> batches = new LongHashMap<>();
        Map<Long, ExpRun> batchRun = new LongHashMap<>();
        Set<String> batchLsids = new HashSet<>();
        for (ExpRun expRun : runs)
        {
            ExpExperiment batch = expRun.getBatch();
            if (batch == null)
                continue;
            Long batchId = batch.getRowId();
            if (!batches.containsKey(batchId))
            {
                batches.put(batchId, batch);
                batchRun.put(batchId, expRun);
                batchLsids.add(batch.getLSID());
            }
        }

        Set<Long> batchRowIds = batches.keySet();
        SimpleFilter filter = new SimpleFilter();
        filter.addCondition(FieldKey.fromParts("batchid"), batchRowIds, IN);
        TableSelector ts = new TableSelector(runsTable, runsTable.getColumns("rowid"), filter, null);
        List<Long> allBatchRuns = ts.getArrayList(Long.class);
        List<Long> runRowIds = runs.stream().map(ExpRun::getRowId).toList();
        if (allBatchRuns.size() > runRowIds.size())
            throw new IllegalArgumentException("All runs from the same batch must be selected for move operation.");
        for (Long runId : allBatchRuns)
        {
            if (!runRowIds.contains(runId))
                throw new IllegalArgumentException("All runs from the same batch must be selected for move operation.");
        }

        // update exp.experiment
        SQLFragment updateExperimentSql = SQLFragment.unsafe("UPDATE ").append(experimentTable)
                .unsafeAppend(" SET container = ").appendValue(targetContainer.getEntityId())
                .unsafeAppend(", modified = ").appendValue(new Date())
                .unsafeAppend(", modifiedby = ").appendValue(user.getUserId())
                .unsafeAppend(" WHERE rowid ");
        experimentTable.getSchema().getSqlDialect().appendInClauseSql(updateExperimentSql, runBatchIds);
        int updateExpCount = new SqlExecutor(experimentTable.getSchema()).execute(updateExperimentSql);
        updateCounts.put("experiments", updateCounts.getOrDefault("experiments", 0) + updateExpCount);

        // move batch files
        // batch property files needs to be moved before updating exp.object for the batch
        // objectpropertiesview joins exp.object for finding properties with matched container, so the old container needs to be used for finding file props
        ExpProtocol assayProtocol = runs.getFirst().getProtocol();
        List<? extends DomainProperty> fileDomainProps = getBatchDomain(assayProtocol)
                .getProperties().stream()
                .filter(prop -> PropertyType.FILE_LINK.getTypeUri().equals(prop.getRangeURI())).toList();

        Map<String, AssayFileMoveReference> fileMoveReferences = new HashMap<>();
        Map<String, Integer> fileMoveCounts = new HashMap<>();

        FileContentService fileContentService = FileContentService.get();
        if (fileContentService != null && !fileDomainProps.isEmpty())
        {
            for (ExpExperiment experiment : batches.values())
            {
                for (DomainProperty fileProp : fileDomainProps )
                {
                    String sourceFileName;
                    File sourceFile;
                    Object fileValue = experiment.getProperty(fileProp);
                    if (fileValue == null)
                        continue;

                    if (fileValue instanceof String)
                    {
                        sourceFileName = (String) fileValue;
                        sourceFile = new File(sourceFileName);
                    }
                    else
                    {
                        sourceFile = (File) fileValue;
                        sourceFileName = sourceFile.getAbsolutePath();
                    }

                    File updatedFile = fileContentService.getMoveTargetFile(sourceFileName, sourceContainer, targetContainer);
                    if (updatedFile != null)
                    {
                        if (!fileMoveReferences.containsKey(sourceFileName))
                            fileMoveReferences.put(sourceFileName, new AssayFileMoveReference(sourceFileName, updatedFile, experiment.getName(), fileProp.getName()));

                        if (!fileMoveCounts.containsKey(sourceFileName))
                            fileMoveCounts.put(sourceFileName, 0);
                        fileMoveCounts.put(sourceFileName, fileMoveCounts.get(sourceFileName) + 1);

                        ExpRun run = batchRun.get(experiment.getRowId());
                        Long runId = run.getRowId();
                        movedFiles.putIfAbsent(runId, new ArrayList<>());
                        movedFiles.get(runId).add(new AssayFileMoveData(run, run.getContainer(), fileProp.getName(), sourceFile, updatedFile));
                    }
                }
            }

            for (String sourceFileName : fileMoveReferences.keySet())
            {
                AssayFileMoveReference ref = fileMoveReferences.get(sourceFileName);
                int count = fileMoveCounts.get(sourceFileName);
                File sourceFile = new File(sourceFileName);
                if (!ExperimentService.get().canMoveFileReference(user, sourceContainer, sourceFile, count))
                    throw new ExperimentException("Assay batch " + ref.runName + " cannot be moved since it references a shared file: " + sourceFile.getName());

                fileContentService.fireFileMoveEvent(sourceFile.toPath(), ref.updatedFile.toPath(), user, sourceContainer, targetContainer);
                FileSystemAuditProvider.FileSystemAuditEvent event = new FileSystemAuditProvider.FileSystemAuditEvent(targetContainer, "File moved from " + sourceContainer.getPath() + " to " + targetContainer.getPath() + ".");
                event.setProvidedFileName(sourceFile.getName());
                event.setFile(ref.updatedFile.getName());
                event.setDirectory(ref.updatedFile.getParent());
                AuditLogService.get().addEvent(user, event);
            }

        }

        // update Exp.Object where object.objecturi IN batchLsids
        TableInfo expObjectTable = OntologyManager.getTinfoObject();
        SQLFragment updateSql = SQLFragment.unsafe("UPDATE ").append(expObjectTable)
                .unsafeAppend(" SET container = ").appendValue(targetContainer.getEntityId())
                .unsafeAppend(" WHERE objecturi ");
        runsTable.getSchema().getSqlDialect().appendInClauseSql(updateSql, batchLsids);
        int expObjectCount = new SqlExecutor(expObjectTable.getSchema()).execute(updateSql);
        updateCounts.put("expObject", updateCounts.getOrDefault("expObject", 0) + expObjectCount);
    }

    private void updateRunFiles(List<ExpRun> runs, Container sourceContainer, Container targetContainer, User user, AssayMoveData assayMoveData) throws ExperimentException
    {
        Map<Long, List<AssayFileMoveData>> movedFiles = assayMoveData.fileMovesByRunId();

        ExpProtocol assayProtocol = runs.getFirst().getProtocol();

        List<? extends DomainProperty> fileDomainProps = getRunDomain(assayProtocol)
                .getProperties().stream()
                .filter(prop -> PropertyType.FILE_LINK.getTypeUri().equals(prop.getRangeURI())).toList();

        if (fileDomainProps.isEmpty())
            return;

        FileContentService fileContentService = FileContentService.get();
        if (fileContentService == null)
            return;

        Map<String, AssayFileMoveReference> fileMoveReferences = new HashMap<>();
        Map<String, Integer> fileMoveCounts = new HashMap<>();

        for (ExpRun run : runs)
        {
            for (DomainProperty fileProp : fileDomainProps)
            {
                String sourceFileName;
                File sourceFile;
                Object fileValue = run.getProperty(fileProp);
                if (fileValue == null)
                    continue;

                if (fileValue instanceof String)
                {
                    sourceFileName = (String) fileValue;
                    sourceFile = new File(sourceFileName);
                }
                else
                {
                    sourceFile = (File) fileValue;
                    sourceFileName = sourceFile.getAbsolutePath();
                }

                File updatedFile = fileContentService.getMoveTargetFile(sourceFileName, sourceContainer, targetContainer);
                if (updatedFile != null)
                {
                    if (!fileMoveReferences.containsKey(sourceFileName))
                        fileMoveReferences.put(sourceFileName, new AssayFileMoveReference(sourceFileName, updatedFile, run.getName(), fileProp.getName()));

                    if (!fileMoveCounts.containsKey(sourceFileName))
                        fileMoveCounts.put(sourceFileName, 0);
                    fileMoveCounts.put(sourceFileName, fileMoveCounts.get(sourceFileName) + 1);

                    Long runId = run.getRowId();
                    movedFiles.putIfAbsent(runId, new ArrayList<>());
                    movedFiles.get(runId).add(new AssayFileMoveData(run, run.getContainer(), fileProp.getName(), sourceFile, updatedFile));
                }
            }
        }

        for (String sourceFileName : fileMoveReferences.keySet())
        {
            AssayFileMoveReference ref = fileMoveReferences.get(sourceFileName);
            int count = fileMoveCounts.get(sourceFileName);
            File sourceFile = new File(sourceFileName);
            if (!ExperimentService.get().canMoveFileReference(user, sourceContainer, sourceFile, count))
                throw new ExperimentException("Assay run " + ref.runName + " cannot be moved since it references a shared file: " + sourceFile.getName());

            fileContentService.fireFileMoveEvent(sourceFile.toPath(), ref.updatedFile.toPath(), user, sourceContainer, targetContainer);
            FileSystemAuditProvider.FileSystemAuditEvent event = new FileSystemAuditProvider.FileSystemAuditEvent(targetContainer, "File moved from " + sourceContainer.getPath() + " to " + targetContainer.getPath() + ".");
            event.setProvidedFileName(sourceFile.getName());
            event.setFile(ref.updatedFile.getName());
            event.setDirectory(ref.updatedFile.getParent());
            event.setFieldName(ref.fieldName);
            AuditLogService.get().addEvent(user, event);
        }

    }

    private void updateDataFileUrl(List<ExpRun> runs, Container sourceContainer, Container targetContainer, User user, AssayMoveData assayMoveData)
    {
        Map<Long, List<AssayFileMoveData>> movedFiles = assayMoveData.fileMovesByRunId();
        TableInfo expDataTable = ExperimentService.get().getTinfoData();

        List<Long> runRowIds = runs.stream().map(ExpRun::getRowId).toList();
        SimpleFilter filter = new SimpleFilter();
        filter.addCondition(FieldKey.fromParts("runid"), runRowIds, IN);
        TableSelector ts = new TableSelector(expDataTable, expDataTable.getColumns("runid","datafileurl"), filter, null);
        Map<Long, String> runFile = ts.getValueMap(Long.class);
        FileContentService fileContentService = FileContentService.get();
        if (fileContentService == null)
            return;

        if (runFile.isEmpty())
            return;

        Map<Long, ExpRun> runMap = new LongHashMap<>();
        runs.forEach(run -> runMap.put(run.getRowId(), run));
        for (Long runId : runFile.keySet())
        {
            String oldFileUrl = runFile.get(runId);
            if (StringUtils.isEmpty(oldFileUrl))
                continue;

            try
            {
                URI uri = URI.create(oldFileUrl);
                File sourceFile = new File(uri);
                File updatedFile = fileContentService.getMoveTargetFile(sourceFile.getAbsolutePath(), sourceContainer, targetContainer);
                if (updatedFile != null)
                {
                    ExpRun run = runMap.get(runId.longValue());
                    if (!ExperimentService.get().canMoveFileReference(user, sourceContainer, sourceFile, 1))
                        throw new ExperimentException("Assay run " + run.getName() + " cannot be moved since it references a shared file: " + sourceFile.getName());

                    movedFiles.putIfAbsent(runId, new ArrayList<>());
                    movedFiles.get(runId).add(new AssayFileMoveData(run, run.getContainer(), null, sourceFile, updatedFile));
                    fileContentService.fireFileMoveEvent(sourceFile.toPath(), updatedFile.toPath(), user, sourceContainer, targetContainer);
                    FileSystemAuditProvider.FileSystemAuditEvent event = new FileSystemAuditProvider.FileSystemAuditEvent(targetContainer, "File moved from " + sourceContainer.getPath() + " to " + targetContainer.getPath() + ".");
                    event.setProvidedFileName(sourceFile.getName());
                    event.setFile(updatedFile.getName());
                    event.setDirectory(updatedFile.getParent());
                    AuditLogService.get().addEvent(user, event);
                }
            }
            catch (Exception e)
            {
                LOG.warn("Failed to parse file URI {}", oldFileUrl, e);
            }
        }
    }

    protected void moveAssayResults(List<ExpRun> runs, ExpProtocol protocol, Container sourceContainer, Container targetContainer, User user, AssayMoveData assayMoveData) throws ExperimentException
    {
        String tableName = AssayProtocolSchema.DATA_TABLE_NAME;
        AssaySchema schema = createProtocolSchema(user, targetContainer, protocol, null);
        FilteredTable<?> assayResultTable = (FilteredTable<?>) schema.getTable(tableName);
        if (assayResultTable == null)
            return;

        updateResultFiles(assayResultTable, runs, protocol, sourceContainer, targetContainer, user, assayMoveData);
    }

    record AssayFileMoveReference(String sourceFilePath, File updatedFile, String runName, String fieldName) {}

    private void updateResultFiles(FilteredTable<?> assayResultTable, List<ExpRun> runs, ExpProtocol assayProtocol, Container sourceContainer, Container targetContainer, User user, AssayMoveData assayMoveData) throws ExperimentException
    {
        FileContentService fileContentService = FileContentService.get();
        if (fileContentService == null)
            return;

        if (fileContentService.getFileRoot(sourceContainer) == null)
            return;

        Domain resultsDomain = getResultsDomain(assayProtocol);
        if (resultsDomain == null)
            return;

        List<String> fileFields = resultsDomain
                .getProperties().stream()
                .filter(prop -> PropertyType.FILE_LINK.getTypeUri().equals(prop.getRangeURI()))
                .map(ImportAliasable::getName)
                .toList();

        if (fileFields.isEmpty())
            return;

        Map<Long, List<AssayFileMoveData>> movedFiles = assayMoveData.fileMovesByRunId();

        SimpleFilter filter = new SimpleFilter();
        List<Long> runRowIds = runs.stream().map(ExpRun::getRowId).toList();
        filter.addCondition(FieldKey.fromParts("run"), runRowIds, IN);

        Map<Long, ExpRun> runMap = new LongHashMap<>();
        runs.forEach(run -> runMap.put(run.getRowId(), run));

        for (String fileField : fileFields)
        {
            Map<String, AssayFileMoveReference> fileMoveReferences = new HashMap<>();
            Map<String, List<Long>> fileMoveResultRowIds = new HashMap<>();
            var fileColumn = assayResultTable.getColumn(fileField);
            TableSelector ts = new TableSelector(assayResultTable, assayResultTable.getColumns("rowid", "run", fileField), filter, null);
            Map<String, Object>[] resultFiles = ts.getMapArray();

            for (Map<String, Object> resultRow : resultFiles)
            {
                String sourceFileName = (String) fileColumn.getValue(resultRow);
                if (StringUtils.isEmpty(sourceFileName))
                    continue;
                Long resultRowId = MapUtils.getLong(resultRow,"rowid");
                Long resultRunId = MapUtils.getLong(resultRow,"run");
                if (!fileMoveResultRowIds.containsKey(sourceFileName))
                    fileMoveResultRowIds.put(sourceFileName, new ArrayList<>());
                fileMoveResultRowIds.get(sourceFileName).add(resultRowId);
                File updatedFile = fileContentService.getMoveTargetFile(sourceFileName, sourceContainer, targetContainer);
                if (updatedFile != null)
                {
                    File sourceFile = new File(sourceFileName);
                    ExpRun run = runMap.get(resultRunId);

                    if (!fileMoveReferences.containsKey(sourceFileName))
                        fileMoveReferences.put(sourceFileName, new AssayFileMoveReference(sourceFileName, updatedFile, run.getName(),fileField));

                    movedFiles.putIfAbsent(resultRunId, new ArrayList<>());
                    movedFiles.get(resultRunId).add(new AssayFileMoveData(run, run.getContainer(), fileField, sourceFile, updatedFile));
                }
            }

            for (String sourceFileName : fileMoveReferences.keySet())
            {
                AssayFileMoveReference ref = fileMoveReferences.get(sourceFileName);
                int count = fileMoveResultRowIds.get(sourceFileName).size();
                File sourceFile = new File(sourceFileName);
                if (!ExperimentService.get().canMoveFileReference(user, sourceContainer, sourceFile, count))
                    throw new ExperimentException("Assay run " + ref.runName + " cannot be moved since it references a shared file: " + sourceFile.getName());

                File updatedFile = ref.updatedFile;
                // update the exp.Object row for the file results row
                // TODO refactor so that the updates to the related exp.Object rows are done in the ExpDataFileListener (see similar updates in moveRuns() and moveRunsBatch())
                // TODO also use exp.data.objectId instead of objecturi
                TableInfo expDataTable = ExperimentService.get().getTinfoData();
                TableInfo expObjectTable = OntologyManager.getTinfoObject();
                SQLFragment updateSql = SQLFragment.unsafe("UPDATE ").append(expObjectTable)
                        .unsafeAppend(" SET container = ").appendValue(targetContainer.getEntityId())
                        .unsafeAppend(" WHERE objecturi IN ( SELECT lsid FROM ")
                        .append(expDataTable)
                        .unsafeAppend(" WHERE datafileurl = ").appendValue(FileUtil.pathToString(sourceFile.toPath()));
                updateSql.unsafeAppend(")");
                new SqlExecutor(expObjectTable.getSchema()).execute(updateSql);

                fileContentService.fireFileMoveEvent(sourceFile.toPath(), updatedFile.toPath(), user, sourceContainer, targetContainer);

                var realTable = assayResultTable.getRealTable();
                var realFileColumn = realTable.getColumn(fileField);
                updateSql = SQLFragment.unsafe("UPDATE ").append(assayResultTable.getRealTable())
                        .unsafeAppend(" SET ")
                        .appendIdentifier(realFileColumn.getSelectIdentifier())
                        .unsafeAppend(" = ").appendValue(updatedFile.getAbsolutePath())
                        .unsafeAppend(" WHERE rowId ").appendInClause(fileMoveResultRowIds.get(sourceFileName), realTable.getSqlDialect());
                new SqlExecutor(assayResultTable.getSchema()).execute(updateSql);

                FileSystemAuditProvider.FileSystemAuditEvent event = new FileSystemAuditProvider.FileSystemAuditEvent(targetContainer, "File moved from " + sourceContainer.getPath() + " to " + targetContainer.getPath() + ".");
                event.setProvidedFileName(sourceFile.getName());
                event.setFile(updatedFile.getName());
                event.setDirectory(updatedFile.getParent());
                event.setFieldName(ref.fieldName);
                AuditLogService.get().addEvent(user, event);
            }

        }
    }
}
