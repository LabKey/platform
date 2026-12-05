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

package org.labkey.api.assay.actions;

import org.apache.commons.beanutils.ConversionException;
import org.apache.commons.io.FileUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.labkey.api.assay.AbstractAssayProvider;
import org.labkey.api.assay.AssayDataCollector;
import org.labkey.api.assay.AssayFileWriter;
import org.labkey.api.assay.AssayProvider;
import org.labkey.api.assay.AssayRunUploadContext;
import org.labkey.api.assay.AssayService;
import org.labkey.api.collections.CollectionUtils;
import org.labkey.api.data.ColumnInfo;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TableSelector;
import org.labkey.api.defaults.DefaultValueService;
import org.labkey.api.exp.ExperimentException;
import org.labkey.api.exp.ObjectProperty;
import org.labkey.api.exp.OntologyManager;
import org.labkey.api.exp.PropertyDescriptor;
import org.labkey.api.exp.PropertyType;
import org.labkey.api.exp.api.ExpExperiment;
import org.labkey.api.exp.api.ExpProtocol;
import org.labkey.api.exp.api.ExpRun;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.exp.property.Domain;
import org.labkey.api.exp.property.DomainProperty;
import org.labkey.api.pipeline.PipelineService;
import org.labkey.api.assay.transform.DefaultTransformResult;
import org.labkey.api.assay.transform.PendingFileAudit;
import org.labkey.api.assay.transform.PreparedTransform;
import org.labkey.api.assay.transform.TransformResult;
import org.labkey.api.qc.TsvDataExchangeHandler;
import org.labkey.api.query.DefaultSchema;
import org.labkey.api.query.PdLookupForeignKey;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.security.permissions.DeletePermission;
import org.labkey.api.security.permissions.UpdatePermission;
import org.labkey.api.study.Study;
import org.labkey.api.study.StudyService;
import org.labkey.api.study.publish.StudyPublishService;
import org.labkey.api.study.assay.ParticipantVisitResolverType;
import org.labkey.api.util.FileUtil;
import org.labkey.api.util.GUID;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.NotFoundException;
import org.labkey.api.view.UnauthorizedException;
import org.labkey.vfs.FileLike;
import org.labkey.vfs.FileSystemLike;
import org.springframework.validation.BindException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static java.util.Collections.emptyMap;

public class AssayRunUploadForm<ProviderType extends AssayProvider> extends ProtocolIdForm implements AssayRunUploadContext<ProviderType>
{
    protected Map<DomainProperty, String> _batchProperties = null;
    protected Map<DomainProperty, String> _runProperties = null;
    private String _comments;
    private String _name;
    private Long _workflowTaskId;
    private String _dataCollectorName;
    private boolean _multiRunUpload;
    private String _uploadStep;
    private String _targetStudy;
    private boolean _resetDefaultValues;
    private Map<String, FileLike> _uploadedData;
    private boolean _successfulUploadComplete;
    private String _uploadAttemptID = GUID.makeGUID();
    private Map<DomainProperty, FileLike> _additionalFiles;
    private Long _batchId;
    private Long _reRunId;
    private String _severityLevel;
    protected BindException _errors;
    private List<AssayDataCollector> _collectors;
    private TransformResult _transformResult = DefaultTransformResult.createEmptyResult();
    private @Nullable PreparedTransform _preparedTransform;
    private @Nullable List<PendingFileAudit> _pendingFileAudits;
    private ExpRun _reRun;
    private boolean _allowCrossRunFileInputs;

    public static FileLike BLANK_FILE = new FileSystemLike.Builder(new File("/")).noMemCheck().root();

    public List<? extends DomainProperty> getRunDataProperties()
    {
        Domain domain = getProvider().getResultsDomain(getProtocol());
        return domain.getProperties();
    }

    @Override
    public Map<DomainProperty, String> getRunProperties() throws ExperimentException
    {
        if (_runProperties == null)
            _runProperties = getPropertyMapFromRequest(getProvider().getRunDomain(getProtocol()));

        return Collections.unmodifiableMap(_runProperties);
    }

    @Override
    public Map<DomainProperty, String> getBatchProperties() throws ExperimentException
    {
        if (_batchProperties == null)
            _batchProperties = getPropertyMapFromRequest(getProvider().getBatchDomain(getProtocol()));

        return Collections.unmodifiableMap(_batchProperties);
    }

    protected Map<DomainProperty, String> getPropertyMapFromRequest(Domain domain) throws ExperimentException
    {
        List<? extends DomainProperty> columns = domain.getProperties();
        Map<DomainProperty, String> properties = new LinkedHashMap<>();
        Map<DomainProperty, FileLike> additionalFiles = getAdditionalPostedFiles(columns);
        Map<DomainProperty, Object> defaults = getDefaultValues(domain, false);

        for (DomainProperty pd : columns)
        {
            String propName = UploadWizardAction.getInputName(pd);
            String value = StringUtils.trimToNull(getRequest().getParameter(propName));
            if (pd.getPropertyDescriptor().getPropertyType() == PropertyType.BOOLEAN && (value == null || value.isEmpty()))
                value = Boolean.FALSE.toString();

            if (AbstractAssayProvider.PARTICIPANT_VISIT_RESOLVER_PROPERTY_NAME.equalsIgnoreCase(pd.getName()) && value != null)
                value = ParticipantVisitResolverType.Serializer.encode(value, getRequest());

            if (additionalFiles.containsKey(pd))
            {
                if (BLANK_FILE.equals(additionalFiles.get(pd))) // file has been removed
                    properties.put(pd, null);
                else
                    properties.put(pd, additionalFiles.get(pd).toNioPathForRead().toString());
            }
            else
                properties.put(pd, value);

            // Issue 54112: Retain previous file values when reimporting a run
            if (PropertyType.FILE_LINK == pd.getPropertyDescriptor().getPropertyType())
            {
                boolean postedNewFile = additionalFiles.containsKey(pd);
                String current = properties.get(pd);
                boolean hasValue = current != null && !current.isEmpty();

                if (!postedNewFile && !hasValue)
                {
                    Object prior = defaults.get(pd);
                    if (prior != null)
                        properties.put(pd, prior.toString());
                }
            }
        }

        return properties;
    }

    public String getSeverityLevel()
    {
        return _severityLevel;
    }

    public void setSeverityLevel(String severityLevel)
    {
        _severityLevel = severityLevel;
    }

    @Override
    public String getComments()
    {
        return _comments;
    }

    public void setComments(String comments)
    {
        _comments = comments;
    }

    @Override
    public String getName()
    {
        return _name;
    }

    public void setName(String name)
    {
        _name = name;
    }

    @Override
    public @Nullable Long getWorkflowTaskId()
    {
        return _workflowTaskId;
    }

    public void setWorkflowTaskId(Long workflowTaskId)
    {
        _workflowTaskId = workflowTaskId;
    }

    public String getDataCollectorName()
    {
        return _dataCollectorName;
    }

    public void setDataCollectorName(String dataCollectorName)
    {
        _dataCollectorName = dataCollectorName;
    }

    /** Used after the data has been successfully loaded - we don't need to offer to use it again */ 
    public void clearUploadedData()
    {
        _uploadedData = null;
        _runProperties = null;
    }

    private List<AssayDataCollector> getDataCollectors()
    {
        if (_collectors == null)
            _collectors = getProvider().getDataCollectors(emptyMap(), this);
        return _collectors;
    }

    @Nullable
    @Override
    public FileLike getOriginalFileLocation()
    {
        AssayDataCollector<?> collector = getSelectedDataCollector();
        if (collector != null)
        {
            return collector.getOriginalFileLocation();
        }
        return null;
    }

    @Nullable
    public AssayDataCollector getSelectedDataCollector()
    {
        List<AssayDataCollector> collectors = getDataCollectors();
        for (AssayDataCollector collector : collectors)
        {
            if (collector.getShortName().equals(_dataCollectorName))
            {
                return collector;
            }
        }
        if (collectors.size() == 1)
        {
            return collectors.getFirst();
        }
        return null;
    }

    @Override
    public void init() throws ExperimentException
    {
        AssayDataCollector collector = getSelectedDataCollector();
        if(null != collector)
        {
            collector.initDir(this);
        }
    }

    @Override @NotNull
    public Map<String, FileLike> getUploadedData() throws ExperimentException
    {
        if (_uploadedData == null)
        {
            AssayDataCollector collector = getSelectedDataCollector();
            if (collector != null)
            {
                try
                {
                    _uploadedData = CollectionUtils.enforceValueClass(new HashMap<>(), FileLike.class);
                    _uploadedData.putAll(collector.createData(this));
                }
                catch (IOException e)
                {
                    throw new ExperimentException(e);
                }
                return _uploadedData;
            }
            return emptyMap();
        }
        return _uploadedData;
    }

    public Map<DomainProperty, FileLike> getAdditionalFiles()
    {
        return _additionalFiles;
    }

    public static File getAssayDirectory(Container c, File root)
    {
        if (null != root)
            return new File(root.getAbsolutePath(), AssayFileWriter.DIR_NAME);
        else
            return new File(PipelineService.get().findPipelineRoot(c).getRootPath().getAbsolutePath(), AssayFileWriter.DIR_NAME);
    }

    public Map<DomainProperty, FileLike> getAdditionalPostedFiles(List<? extends DomainProperty> pds) throws ExperimentException
    {
        if (_additionalFiles != null)
            return _additionalFiles;

        Map<String, DomainProperty> fileParameters = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        List<String> filePdNames = new ArrayList<>();

        for (DomainProperty pd : pds)
        {
            if (pd.getPropertyDescriptor().getPropertyType() == PropertyType.FILE_LINK)
            {
                fileParameters.put(UploadWizardAction.getInputName(pd), pd);
                filePdNames.add(pd.getName());
            }
        }

        if (fileParameters.isEmpty())
            return _additionalFiles = emptyMap();

        AssayFileWriter<AssayRunUploadForm<ProviderType>> writer = new AssayFileWriter<>();
        try
        {
            // Initialize member variable so we know that we've already tried to save the posted files in case of error
            _additionalFiles = new HashMap<>();
            Map<String, FileLike> postedFiles = writer.savePostedFiles(this, fileParameters.keySet(), false, false);
            for (Map.Entry<String, FileLike> entry : postedFiles.entrySet())
                _additionalFiles.put(fileParameters.get(entry.getKey()), entry.getValue());

            if (!(getViewContext().getRequest() instanceof MultipartHttpServletRequest request))
                return _additionalFiles;

            File assayDirectory = getAssayDirectory(getContainer(), null);

            // Hidden values in form containing previously uploaded files if the previous upload resulted in error
            var fileMap = PageFlowUtil.getFileMap(request);
            for (String fileParam : filePdNames)
            {
                DomainProperty domainProperty = fileParameters.get(fileParam);
                MultipartFile multiFile = fileMap.get(fileParam);

                // If the file is removed from form after error, override hidden file name with an empty file
                if (null != multiFile && multiFile.getOriginalFilename().isEmpty())
                {
                    _additionalFiles.put(domainProperty, BLANK_FILE);
                    continue;
                }

                String previousFileName = request.getParameter(fileParam);
                if (previousFileName == null)
                    continue;

                // Only add a hidden file parameter if it is a valid file in the pipeline root directory and
                // a new file hasn't been uploaded for that parameter
                File previousFile = FileUtil.appendName(assayDirectory, previousFileName);
                if (previousFile.isFile() && FileUtils.directoryContains(assayDirectory, previousFile) && !_additionalFiles.containsKey(domainProperty))
                    _additionalFiles.put(domainProperty, FileSystemLike.wrapFile(previousFile));
            }
        }
        catch (IOException e)
        {
            throw new RuntimeException(e);
        }

        return _additionalFiles;
    }

    @NotNull
    @Override
    public Map<?, String> getInputDatas()
    {
        return emptyMap();
    }

    @Override
    public boolean isAllowCrossRunFileInputs()
    {
        return _allowCrossRunFileInputs;
    }

    public void setAllowCrossRunFileInputs(boolean allowCrossRunFileInputs)
    {
        _allowCrossRunFileInputs = allowCrossRunFileInputs;
    }

    @Override
    @NotNull
    public ProviderType getProvider()
    {
        return (ProviderType)super.getProvider();
    }

    @Override
    public ActionURL getActionURL()
    {
        return getViewContext().getActionURL();
    }

    public boolean isMultiRunUpload()
    {
        return _multiRunUpload;
    }

    public void setMultiRunUpload(boolean multiRunUpload)
    {
        _multiRunUpload = multiRunUpload;
    }

    public String getUploadStep()
    {
        return _uploadStep;
    }

    public void setUploadStep(String step)
    {
        if (step == null)
        {
            _uploadStep = UploadWizardAction.BatchStepHandler.NAME;
        }
        else
        {
            _uploadStep = step;
        }
    }

    @Override
    public String getTargetStudy()
    {
        return _targetStudy;
    }

    public void setTargetStudy(String targetStudy)
    {
        _targetStudy = targetStudy;
    }

    public String getBatchPropertyValue(PropertyDescriptor key, String value)
    {
        if (AbstractAssayProvider.TARGET_STUDY_PROPERTY_NAME.equals(key.getName()))
        {
            if (value == null || value.isEmpty())
            {
                return "[None]";
            }
            Set<Study> targets = StudyPublishService.get().getValidPublishTargets(getUser(), ReadPermission.class);
            Container container = ContainerManager.getForId(value);
            if (null != container)
            {
                Study study = StudyService.get().getStudy(container);
                if (study != null && targets.contains(study))
                {
                    return container.getPath() + " (" + study.getLabel() + ")";
                }
            }
        }
        else if (AbstractAssayProvider.PARTICIPANT_VISIT_RESOLVER_PROPERTY_NAME.equals(key.getName()))
        {
            if (!getProvider().getParticipantVisitResolverTypes().isEmpty())
            {
                ParticipantVisitResolverType type = AbstractAssayProvider.findType(value, getProvider().getParticipantVisitResolverTypes());
                if (type != null)
                    return type.getDescription();
            }
        }

        PdLookupForeignKey lookupKey = null;
        if (key.getLookupQuery() != null || key.getConceptURI() != null)
        {
            // TODO ContainerFilter
            //  Does this look weird??  Yes, it is does. Usually one has a schema in hand which owns the FK
            DefaultSchema schema = DefaultSchema.get(getUser(), getContainer());
            lookupKey = PdLookupForeignKey.create(schema, key);
        }

        if (lookupKey != null)
        {
            TableInfo lookupTable = lookupKey.getLookupTableInfo();
            if (lookupTable != null)
            {
                List<ColumnInfo> pks = lookupTable.getPkColumns();
                if (pks.size() == 1)
                {
                    ColumnInfo pk = pks.getFirst();
                    try
                    {
                        Object filterValue = pk.convert(value);
                        SimpleFilter filter = new SimpleFilter(pk.getFieldKey(), filterValue);
                        Set<String> cols = new HashSet<>();
                        cols.add(lookupTable.getTitleColumn());
                        cols.add(pks.getFirst().getName());
                        Map<String, Object>[] maps = new TableSelector(lookupTable, cols, filter, null).setForDisplay(true).getMapArray();
                        if (maps.length > 0)
                        {
                            Object title = maps[0].get(lookupTable.getTitleColumn());
                            if (title != null)
                                value = title.toString();
                        }
                    }
                    catch (ConversionException e)
                    {
                        // Use the raw value as the display value
                    }
                }
            }
        }

        return value;
    }

    public boolean isResetDefaultValues()
    {
        return _resetDefaultValues;
    }

    public void setResetDefaultValues(boolean resetDefaultValues)
    {
        _resetDefaultValues = resetDefaultValues;
    }

    public boolean isSuccessfulUploadComplete()
    {
        return _successfulUploadComplete;
    }

    public void setSuccessfulUploadComplete(boolean successfulUploadComplete)
    {
        _successfulUploadComplete = successfulUploadComplete;
    }

    @Override
    public String getUploadAttemptID()
    {
        return _uploadAttemptID;
    }

    @Override
    public void setUploadAttemptID(String uploadAttemptID)
    {
        _uploadAttemptID = uploadAttemptID;
    }

    public void resetUploadAttemptID()
    {
        _uploadAttemptID = GUID.makeGUID();
    }

    public Long getBatchId()
    {
        return _batchId;
    }

    public void setBatchId(Long batchId)
    {
        _batchId = batchId;
    }

    public void clearDefaultValues(Domain domain)
    {
        DefaultValueService.get().clearDefaultValues(getContainer(), domain, getUser());
    }

    // Issue 22698 - don't retain uploaded files as default values
    private void stripFileProperties(Map<DomainProperty, Object> values)
    {
        for (DomainProperty prop: values.keySet())
        {
            if (prop.getPropertyDescriptor().getPropertyType() == PropertyType.FILE_LINK)
            {
                values.put(prop, null);
            }
        }
    }

    public void saveDefaultBatchValues() throws ExperimentException
    {
        Map<DomainProperty, Object> objectMap = new HashMap<>(getBatchProperties());
        stripFileProperties(objectMap);
        DefaultValueService.get().setDefaultValues(getContainer(), objectMap, getUser());
    }

    public void saveDefaultRunValues() throws ExperimentException
    {
        Map<DomainProperty, Object> objectMap = new HashMap<>(getRunProperties());
        stripFileProperties(objectMap);
        DefaultValueService.get().setDefaultValues(getContainer(), objectMap, getUser());
    }

    public void saveDefaultValues(Map<DomainProperty, String> values, String scope) throws ExperimentException
    {
        if (values.isEmpty())
            return;

        Map<DomainProperty, Object> objectMap = new HashMap<>(values);
        DefaultValueService.get().setDefaultValues(getContainer(), objectMap, getUser(), scope);
    }

    public Map<DomainProperty, Object> getDefaultValues(Domain domain, String scope) throws ExperimentException
    {
        if (isResetDefaultValues())
            clearDefaultValues(domain);
        return DefaultValueService.get().getDefaultValues(getContainer(), domain, getUser(), scope);
    }

    public Map<DomainProperty, Object> getDefaultValues(Domain domain) throws ExperimentException
    {
        return getDefaultValues(domain, true);
    }

    private Map<DomainProperty, Object> getDefaultValues(Domain domain, boolean includeNameAndComment) throws ExperimentException
    {
        ExpRun reRun = getReRun();
        if (reRun != null)
        {
            Map<DomainProperty, Object> ret = new HashMap<>();
            String batchDomainURI = AbstractAssayProvider.getDomainURIForPrefix(getProtocol(), ExpProtocol.ASSAY_DOMAIN_BATCH);
            String runDomainURI = AbstractAssayProvider.getDomainURIForPrefix(getProtocol(), ExpProtocol.ASSAY_DOMAIN_RUN);
            if (batchDomainURI.equals(domain.getTypeURI()))
            {
                // we're getting batch values
                ExpExperiment batch = AssayService.get().findBatch(reRun);
                if (batch != null)
                {
                    Map<String, ObjectProperty> batchProperties = batch.getObjectProperties();
                    for (DomainProperty property : domain.getProperties())
                    {
                        ObjectProperty value = batchProperties.get(property.getPropertyURI());
                        ret.put(property, value != null ? value.value() : null);
                    }
                }
            }
            else if (runDomainURI.equals(domain.getTypeURI()))
            {
                // we're getting run values
                Map<String, Object> values = OntologyManager.getProperties(getContainer(), reRun.getLSID());
                for (DomainProperty property : domain.getProperties())
                    ret.put(property, values.get(property.getPropertyURI()));

                // bad hack here to temporarily create domain properties for name and comments.  These need to be
                // repopulated just like the rest of the domain properties, but they aren't actually part of the
                // domain- they're hard columns on the ExperimentRun table.  Since the DomainProperty objects are
                // just used to calculate the input form element names, this hack works to pre-populate the values.
                if (includeNameAndComment)
                {
                    DomainProperty nameProperty = domain.addProperty();
                    nameProperty.setName("Name");
                    ret.put(nameProperty, reRun.getName());
                    nameProperty.delete();

                    DomainProperty commentsProperty = domain.addProperty();
                    commentsProperty.setName("Comments");
                    ret.put(commentsProperty, reRun.getComments());
                    commentsProperty.delete();
                }
            }
            return ret;
        }

        return getDefaultValues(domain, null);
    }

    public void setErrors(BindException errors)
    {
        _errors = errors;
    }

    public BindException getErrors()
    {
        return _errors;
    }

    @Override
    public TransformResult getTransformResult()
    {
        return _transformResult;
    }

    @Override
    public void setTransformResult(TransformResult transformResult)
    {
        _transformResult = transformResult;
    }

    @Override
    public boolean supportsPreparedTransform()
    {
        return true;
    }

    @Override
    public @Nullable PreparedTransform getPreparedTransform()
    {
        return _preparedTransform;
    }

    @Override
    public void setPreparedTransform(@Nullable PreparedTransform prepared)
    {
        _preparedTransform = prepared;
    }

    @Override
    public @Nullable List<PendingFileAudit> getPendingFileAudits()
    {
        return _pendingFileAudits;
    }

    @Override
    public void setPendingFileAudits(@Nullable List<PendingFileAudit> audits)
    {
        _pendingFileAudits = audits;
    }

    @Override
    public Long getReRunId()
    {
        return _reRunId;
    }

    public void setReRunId(Long reRunId)
    {
        _reRunId = reRunId;
    }

    public ExpRun getReRun()
    {
        if (_reRunId != null && _reRun == null)
        {
            ExpRun reRun = ExperimentService.get().getExpRun(_reRunId);
            // Must be in this folder and assay, so ids from elsewhere look missing
            if (reRun == null || !getContainer().equals(reRun.getContainer()) || !getProtocol().equals(reRun.getProtocol()))
            {
                throw new NotFoundException("Existing run " + _reRunId + " could not be found.");
            }
            if (!reRun.getContainer().hasPermission(getUser(), ReadPermission.class))
            {
                throw new UnauthorizedException("You do not have read access for run id " + _reRunId);
            }
            if (getProvider().getReRunSupport() == AssayProvider.ReRunSupport.ReRunAndReplace &&
                    !reRun.getContainer().hasPermission(getUser(), UpdatePermission.class))
            {
                throw new UnauthorizedException("You do not have permission to replace run " + _reRunId);
            }
            if (getProvider().getReRunSupport() == AssayProvider.ReRunSupport.ReRunAndDelete &&
                    !reRun.getContainer().hasPermission(getUser(), DeletePermission.class))
            {
                throw new UnauthorizedException("You do not have permission to delete run " + _reRunId);
            }
            _reRun = reRun;
        }
        return _reRun;
    }

    @Override
    public void uploadComplete(ExpRun run) throws ExperimentException
    {
        AssayDataCollector<AssayRunUploadForm<ProviderType>> collector = getSelectedDataCollector();
        if (collector != null)
        {
            _uploadedData = CollectionUtils.checkValueClass(collector.uploadComplete(this, run),FileLike.class);
        }

        TsvDataExchangeHandler.removeWorkingDirectory(this);
    }

    @Override
    public Logger getLogger()
    {
        return null;
    }
}
