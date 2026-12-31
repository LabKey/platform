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

import org.apache.commons.beanutils.ConversionException;
import org.apache.commons.collections4.map.LRUMap;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.Logger;
import org.apache.xmlbeans.SchemaType;
import org.apache.xmlbeans.XmlCursor;
import org.apache.xmlbeans.XmlError;
import org.apache.xmlbeans.XmlException;
import org.apache.xmlbeans.XmlObject;
import org.apache.xmlbeans.XmlOptions;
import org.fhcrc.cpas.exp.xml.ContactType;
import org.fhcrc.cpas.exp.xml.DataBaseType;
import org.fhcrc.cpas.exp.xml.DataClassType;
import org.fhcrc.cpas.exp.xml.DataProtocolInputType;
import org.fhcrc.cpas.exp.xml.DataType;
import org.fhcrc.cpas.exp.xml.DomainDescriptorType;
import org.fhcrc.cpas.exp.xml.ExperimentArchiveDocument;
import org.fhcrc.cpas.exp.xml.ExperimentArchiveType;
import org.fhcrc.cpas.exp.xml.ExperimentLogEntryType;
import org.fhcrc.cpas.exp.xml.ExperimentRunType;
import org.fhcrc.cpas.exp.xml.ExperimentType;
import org.fhcrc.cpas.exp.xml.ImportAlias;
import org.fhcrc.cpas.exp.xml.InputOutputRefsType;
import org.fhcrc.cpas.exp.xml.MaterialBaseType;
import org.fhcrc.cpas.exp.xml.MaterialProtocolInputType;
import org.fhcrc.cpas.exp.xml.MaterialType;
import org.fhcrc.cpas.exp.xml.PropertyCollectionType;
import org.fhcrc.cpas.exp.xml.PropertyDescriptorType;
import org.fhcrc.cpas.exp.xml.PropertyObjectDeclarationType;
import org.fhcrc.cpas.exp.xml.PropertyObjectType;
import org.fhcrc.cpas.exp.xml.ProtocolActionSetType;
import org.fhcrc.cpas.exp.xml.ProtocolActionType;
import org.fhcrc.cpas.exp.xml.ProtocolApplicationBaseType;
import org.fhcrc.cpas.exp.xml.ProtocolBaseType;
import org.fhcrc.cpas.exp.xml.SampleSetType;
import org.fhcrc.cpas.exp.xml.SimpleTypeNames;
import org.fhcrc.cpas.exp.xml.SimpleValueCollectionType;
import org.fhcrc.cpas.exp.xml.SimpleValueType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;
import org.labkey.api.admin.FolderImportContext;
import org.labkey.api.assay.AbstractAssayProvider;
import org.labkey.api.assay.AssayProvider;
import org.labkey.api.assay.AssayService;
import org.labkey.api.assay.security.DesignAssayPermission;
import org.labkey.api.collections.LongHashMap;
import org.labkey.api.data.BeanObjectFactory;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.DbScope;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.Table;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TableSelector;
import org.labkey.api.defaults.DefaultValueService;
import org.labkey.api.exp.ChangePropertyDescriptorException;
import org.labkey.api.exp.DomainDescriptor;
import org.labkey.api.exp.ExperimentException;
import org.labkey.api.exp.IdentifiableBase;
import org.labkey.api.exp.Lsid;
import org.labkey.api.exp.ObjectProperty;
import org.labkey.api.exp.OntologyManager;
import org.labkey.api.exp.PropertyDescriptor;
import org.labkey.api.exp.PropertyType;
import org.labkey.api.exp.ProtocolApplicationParameter;
import org.labkey.api.exp.ProtocolParameter;
import org.labkey.api.exp.XarContext;
import org.labkey.api.exp.XarFormatException;
import org.labkey.api.exp.XarSource;
import org.labkey.api.exp.api.ExpData;
import org.labkey.api.exp.api.ExpDataClass;
import org.labkey.api.exp.api.ExpDataProtocolInput;
import org.labkey.api.exp.api.ExpExperiment;
import org.labkey.api.exp.api.ExpMaterial;
import org.labkey.api.exp.api.ExpMaterialProtocolInput;
import org.labkey.api.exp.api.ExpProtocol;
import org.labkey.api.exp.api.ExpProtocolApplication;
import org.labkey.api.exp.api.ExpProtocolInput;
import org.labkey.api.exp.api.ExpProtocolInputCriteria;
import org.labkey.api.exp.api.ExpRun;
import org.labkey.api.exp.api.ExpSampleType;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.exp.api.SampleTypeService;
import org.labkey.api.exp.property.Domain;
import org.labkey.api.exp.property.DomainKind;
import org.labkey.api.exp.property.DomainProperty;
import org.labkey.api.exp.property.PropertyService;
import org.labkey.api.exp.query.ExpMaterialTable;
import org.labkey.api.exp.query.ExpSchema;
import org.labkey.api.exp.xar.LsidUtils;
import org.labkey.api.gwt.client.AuditBehaviorType;
import org.labkey.api.pipeline.PipelineJob;
import org.labkey.api.pipeline.PipelineService;
import org.labkey.api.query.BatchValidationException;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.QueryService;
import org.labkey.api.query.UserSchema;
import org.labkey.api.query.ValidationException;
import org.labkey.api.security.LimitedUser;
import org.labkey.api.security.User;
import org.labkey.api.security.permissions.PlatformDeveloperPermission;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.security.roles.EditorRole;
import org.labkey.api.security.roles.Role;
import org.labkey.api.security.roles.RoleManager;
import org.labkey.api.study.SpecimenService;
import org.labkey.api.study.publish.StudyPublishService;
import org.labkey.api.util.DateUtil;
import org.labkey.api.util.FileUtil;
import org.labkey.api.util.GUID;
import org.labkey.api.util.JunitUtil;
import org.labkey.api.util.Pair;
import org.labkey.api.util.TestContext;
import org.labkey.api.util.XmlBeansUtil;
import org.labkey.api.util.logging.LogHelper;
import org.labkey.experiment.api.AliasInsertHelper;
import org.labkey.experiment.api.Data;
import org.labkey.experiment.api.DataClass;
import org.labkey.experiment.api.DataInput;
import org.labkey.experiment.api.ExpDataClassImpl;
import org.labkey.experiment.api.ExpDataImpl;
import org.labkey.experiment.api.ExpMaterialImpl;
import org.labkey.experiment.api.ExpProtocolApplicationImpl;
import org.labkey.experiment.api.ExpProtocolImpl;
import org.labkey.experiment.api.ExpRunImpl;
import org.labkey.experiment.api.ExpSampleTypeImpl;
import org.labkey.experiment.api.Experiment;
import org.labkey.experiment.api.ExperimentRun;
import org.labkey.experiment.api.ExperimentServiceImpl;
import org.labkey.experiment.api.IdentifiableEntity;
import org.labkey.experiment.api.Material;
import org.labkey.experiment.api.MaterialInput;
import org.labkey.experiment.api.Protocol;
import org.labkey.experiment.api.ProtocolAction;
import org.labkey.experiment.api.ProtocolActionPredecessor;
import org.labkey.experiment.api.ProtocolActionStepDetail;
import org.labkey.experiment.api.ProtocolApplication;
import org.labkey.experiment.api.RunItem;
import org.labkey.experiment.api.SampleTypeServiceImpl;
import org.labkey.experiment.api.property.DomainImpl;
import org.labkey.experiment.exp.xar.XarReaderRegistry;
import org.labkey.experiment.pipeline.MoveRunsPipelineJob;
import org.labkey.experiment.xar.AbstractXarImporter;
import org.labkey.experiment.xar.AutoFileLSIDReplacer;
import org.labkey.experiment.xar.XarExpander;
import org.labkey.vfs.FileLike;

import javax.xml.namespace.QName;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.labkey.api.dataiterator.SimpleTranslator.getContainerFileRootPath;
import static org.labkey.api.dataiterator.SimpleTranslator.getFileRootSubstitutedFilePath;
import static org.labkey.api.exp.api.ColumnExporter.FILE_ROOT_SUBSTITUTION;
import static org.labkey.api.exp.api.ExperimentService.SAMPLE_ALIQUOT_PROTOCOL_LSID;
import static org.labkey.api.exp.api.ExperimentService.SAMPLE_DERIVATION_PROTOCOL_LSID;
import static org.labkey.api.study.publish.StudyPublishService.STUDY_PUBLISH_PROTOCOL_LSID;
import static org.labkey.experiment.XarExporter.GPAT_ASSAY_PROTOCOL_LSID_SUB;

public class XarReader extends AbstractXarImporter
{
    private static final Logger LOG = LogHelper.getLogger(XarReader.class, "XAR parsing");

    /** The folder-specific part of an assay design, domain or property LSID, up to any "#property" suffix */
    private static final Pattern FOLDER_LSID_PATTERN = Pattern.compile("\\.Folder-\\d+[^:#]*:[^#]+");

    private final Set<String> _experimentLSIDs = new HashSet<>();
    private final Map<String, Integer> _propertyIdMap = new HashMap<>();
    private final Map<Long, Long> _runWorkflowTaskMap = new LongHashMap<>();
    private final FolderImportContext _folderImportContext;
    /** Retain replacement info so we can wire them up after all runs have been imported */
    private final Map<Long, String> _runReplacedByMap = new LongHashMap<>();

    private final List<DeferredDataLoad> _deferredDataLoads = new ArrayList<>();

    private boolean _reloadExistingRuns = false;
    private boolean _useOriginalFileUrl = false;
    private boolean _strictValidateExistingSampleType = true;
    /** The project to resolve types from, or null if only the current folder applies */
    private @Nullable Container _typesProject = null;
    private boolean _linkExistingOnly = false;
    private @Nullable ExistingLineageLinker _linker = null;

    private final String _fileRootPath;

    private final List<ExpRun> _loadedRuns = new ArrayList<>();
    private final List<ExpSampleType> _loadedSampleTypes = new ArrayList<>();
    private final List<ExpDataClass> _loadedDataClasses = new ArrayList<>();
    private final Map<String, ExpProtocol> _loadedProtocols = new HashMap<>();
    /** Property URI in the archive to the property URI of the project's type or assay design */
    private final Map<String, String> _projectPropertyURIs = new HashMap<>();
    private final Map<String, Long> _rootMaterialLSIDsToRowIds = new LRUMap<>(1_000);

    public static final String CONTACT_PROPERTY = "terms.fhcrc.org#Contact";
    public static final String CONTACT_ID_PROPERTY = "terms.fhcrc.org#ContactId";
    public static final String CONTACT_EMAIL_PROPERTY = "terms.fhcrc.org#Email";
    public static final String CONTACT_FIRST_NAME_PROPERTY = "terms.fhcrc.org#FirstName";
    public static final String CONTACT_LAST_NAME_PROPERTY = "terms.fhcrc.org#LastName";

    public static final String ORIGINAL_URL_PROPERTY = "terms.fhcrc.org#Data.OriginalURL";
    public static final String ORIGINAL_URL_PROPERTY_NAME = "OriginalURL";
    private final List<String> _processedRunsLSIDs = new ArrayList<>();
    private AuditBehaviorType _auditBehaviorType = null;

    public XarReader(XarSource source, @Nullable PipelineJob job)
    {
        this(source, job, null);
    }

    public XarReader(XarSource source, @Nullable PipelineJob job, FolderImportContext ctx)
    {
        super(source, job);
        _fileRootPath = getContainerFileRootPath(getContainer());
        _folderImportContext = ctx;
    }

    @Override
    protected Logger getLog()
    {
        // Without a job, the default is the server log, which the folder import's caller doesn't see
        return _job == null && _folderImportContext != null ? _folderImportContext.getLogger() : super.getLog();
    }

    public void setReloadExistingRuns(boolean reloadExistingRuns)
    {
        _reloadExistingRuns = reloadExistingRuns;
    }

    public void setUseOriginalFileUrl(boolean useOriginalFileUrl)
    {
        _useOriginalFileUrl = useOriginalFileUrl;
    }

    public void setStrictValidateExistingSampleType(boolean strictValidateExistingSampleType)
    {
        _strictValidateExistingSampleType = strictValidateExistingSampleType;
    }

    /**
     * GH Issue 1754: a subfolder's archive includes the project's types and assay designs that its runs use.
     * When true, those not found in the current folder resolve by name to the project's instead of being created.
     */
    public void setResolveTypesFromProject(boolean resolveTypesFromProject)
    {
        _typesProject = null;
        Container project = getContainer().getProject();
        if (!resolveTypesFromProject || project == null || project.equals(getContainer()))
            return;

        if (project.hasPermission(getUser(), ReadPermission.class))
            _typesProject = project;
        else
            getLog().warn("No permission to read {}, so its sample types, sources and assay designs won't be used for the runs in {}", project.getPath(), getContainer().getPath());
    }

    /**
     * GH Issue 1754: when true, only loads the runs whose samples and sources all exist already, in any folder, and
     * logs why others were skipped. Never creates sample types, data classes, or their samples or sources.
     * Assay designs load either way.
     */
    public void setLinkExistingOnly(boolean linkExistingOnly)
    {
        _linkExistingOnly = linkExistingOnly;
    }

    /** LSIDs of the sample types and data classes with rows whose lineage was skipped by setLinkExistingOnly() */
    public Set<String> getIncompleteTypeLsids()
    {
        return _linker == null ? Collections.emptySet() : _linker.getIncompleteTypeLsids();
    }

    private @Nullable ExpSampleTypeImpl getProjectSampleType(String name)
    {
        if (_typesProject == null || SampleTypeServiceImpl.get().getSampleType(getContainer(), name) != null)
            return null;
        return SampleTypeServiceImpl.get().getSampleType(_typesProject, name);
    }

    private @Nullable ExpDataClass getProjectDataClass(String name)
    {
        if (_typesProject == null || ExperimentService.get().getDataClass(getContainer(), name) != null)
            return null;
        return ExperimentService.get().getDataClass(_typesProject, name);
    }

    /** Unresolved domain URI in the archive to the domain of the project's type. A type's LSID is also its domain's URI. */
    private Map<String, Domain> getProjectTypeDomains()
    {
        Map<String, Domain> domains = new HashMap<>();
        if (_experimentArchive.getSampleSets() != null)
        {
            for (SampleSetType sampleSet : _experimentArchive.getSampleSets().getSampleSetArray())
            {
                ExpSampleType sampleType = getProjectSampleType(sampleSet.getName());
                if (sampleType != null)
                    domains.put(sampleSet.getAbout(), sampleType.getDomain());
            }
        }
        if (_experimentArchive.getDataClasses() != null)
        {
            for (DataClassType xDataClass : _experimentArchive.getDataClasses().getDataClassArray())
            {
                ExpDataClass dataClass = getProjectDataClass(xDataClass.getName());
                if (dataClass != null)
                    domains.put(xDataClass.getAbout(), dataClass.getDomain());
            }
        }
        return domains;
    }

    private void mapProjectPropertyURIs(DomainDescriptorType xDomain, Domain projectDomain) throws XarFormatException
    {
        for (PropertyDescriptorType xProp : xDomain.getPropertyDescriptorArray())
        {
            DomainProperty projectProp = projectDomain.getPropertyByName(xProp.getName());
            String propertyURI = xProp.getPropertyURI();
            if (projectProp == null)
            {
                getLog().warn("The project's '{}' has no field '{}', so the archive's values for it won't be imported.", xDomain.getName(), xProp.getName());
                continue;
            }
            if (propertyURI == null)
                continue;
            if (propertyURI.contains("${"))
                propertyURI = LsidUtils.resolveLsidFromTemplate(propertyURI, getRootContext());
            _projectPropertyURIs.put(propertyURI, projectProp.getPropertyURI());
        }
    }

    public void parseAndLoad(boolean reloadExistingRuns, @Nullable AuditBehaviorType auditBehaviorType) throws ExperimentException
    {
        _reloadExistingRuns = reloadExistingRuns;
        _auditBehaviorType = auditBehaviorType;
        parseAndLoad();
    }

    public List<String> getSampleTypeNames() throws ExperimentException
    {
        try
        {
            ExperimentArchiveDocument document = _xarSource.getDocument();
            ExperimentArchiveType.SampleSets sampleSets = document.getExperimentArchive().getSampleSets();
            if (sampleSets != null)
            {
                return Arrays.stream(sampleSets.getSampleSetArray())
                        .map(SampleSetType::getName)
                        .collect(Collectors.toList());
            }
            else
            {
                return Collections.emptyList();
            }
        }
        catch (IOException | XmlException e)
        {
            throw new XarFormatException(e);
        }
    }

    public void parseAndLoad() throws ExperimentException
    {
        try
        {
            ExperimentArchiveDocument document = _xarSource.getDocument();

            // Create an XmlOptions instance and set the error listener.
            XmlOptions validateOptions = new XmlOptions();
            ArrayList<XmlError> errorList = new ArrayList<>();
            validateOptions.setErrorListener(errorList);

            // Validate the XML.
            if (!document.validate(validateOptions))
                checkValidationErrors(document, errorList);

            _experimentArchive = document.getExperimentArchive();
            loadDoc();

            Path expDir = _xarSource.getRootPath().resolve("export");
            if (Files.exists(expDir) && Files.isDirectory(expDir) &&
                _experimentArchive.getExperimentRuns() != null && _experimentArchive.getExperimentRuns().getExperimentRunArray().length > 0)
            {
                ExperimentRunType a = _experimentArchive.getExperimentRuns().getExperimentRunArray(0);
                a.setCreateNewIfDuplicate(false);
                a.setGenerateDataFromStepRecord(false);
                
                if (a.isSetExperimentLog())
                    for (int i = a.getExperimentLog().getExperimentLogEntryArray().length - 1; i >= 0; i--)
                        a.getExperimentLog().removeExperimentLogEntry(i);

                try (OutputStream fos = Files.newOutputStream(expDir.resolve("experiment.xar.xml")))
                {
                    XmlOptions xOpt = new XmlOptions().setSavePrettyPrint();
                    document.save(fos, xOpt);
                }
            }
        }
        catch (IOException | XmlException e)
        {
            throw new XarFormatException(e);
        }
    }

    private void checkValidationErrors(ExperimentArchiveDocument xd, ArrayList<XmlError> errorList) throws XarFormatException
    {
        StringBuilder errorSB = new StringBuilder();

        boolean bHasDerivedTypeErrorsOnly = true;
        for (XmlError error : errorList)
        {
            // for one particular error type, try a fallback strategy
            if (bHasDerivedTypeErrorsOnly)
            {
                try
                {
                    XmlObject xObj = error.getObjectLocation();
                    XmlObject xObjWild;
                    String typeName;
                    if (null != xObj)
                    {
                        QName qName = xObj.schemaType().getName();
                        if (qName != null)
                        {
                            typeName = qName.getLocalPart();
                            if (typeName.endsWith("BaseType"))
                            {
                                String wType = "org.fhcrc.cpas.exp.xml." + typeName.substring(0, typeName.indexOf("BaseType")) + "Type";
                                SchemaType swType = xd.schemaType().getTypeSystem().typeForClassname(wType);
                                if (null != swType)
                                {
                                    getLog().warn("Schema validation error: {}", error.getMessage());
                                    xObjWild = xObj.changeType(swType);
                                    bHasDerivedTypeErrorsOnly = xObjWild.validate();
                                    if (bHasDerivedTypeErrorsOnly)
                                        getLog().warn("Fixed by change to wildcard type");
                                    continue;
                                }
                            }
                        }
                    }
                    // if fallback strategy throws, just report original error
                } catch (Exception ignored) {   }
            }
            bHasDerivedTypeErrorsOnly = false;
            errorSB.append("Schema validation error: ");
            errorSB.append(error.getMessage());
            errorSB.append("\n");
            errorSB.append("Location of invalid XML: Line ");
            errorSB.append(error.getLine());
            errorSB.append("\n");
            errorSB.append("Source of invalid XML: ");
            errorSB.append(error.getCursorLocation().xmlText());
            errorSB.append("\n");
        }

        if (!bHasDerivedTypeErrorsOnly)
        {
            throw new XarFormatException("Document failed schema validation\n"
                    + "The current schema for this _document can be found at " + ExperimentService.SCHEMA_LOCATION + " \n"
                    + "Validation errors found: \n"
                    + errorSB);
        }
    }

    private void loadDoc() throws ExperimentException
    {
        try (DbScope.Transaction transaction = ExperimentService.get().getSchema().getScope().ensureTransaction())
        {
            if (_linkExistingOnly)
            {
                _linker = new ExistingLineageLinker(_experimentArchive, _xarSource, getRootContext(), getUser(), getContainer(), getLog());
                _linker.link();
                _loadedSampleTypes.addAll(_linker.getSampleTypes());
                _loadedDataClasses.addAll(_linker.getDataClasses());
                if (!_linker.hasContentToLoad())
                {
                    transaction.commit();
                    return;
                }
            }

            List<ExperimentRunType> runs = getRunsToLoad();
            // Start by clearing out existing things that we're going to be importing
            deleteExistingExperimentRuns(runs);

            ExperimentArchiveType.ProtocolActionDefinitions actionDefs = _experimentArchive.getProtocolActionDefinitions();
            if (actionDefs != null)
            {
                deleteUniqueActions(actionDefs.getProtocolActionSetArray());
            }

            ExperimentArchiveType.ProtocolDefinitions protocolDefs = _experimentArchive.getProtocolDefinitions();
            if (protocolDefs != null)
            {
                deleteUniqueProtocols(protocolDefs.getProtocolArray());
            }

            ExperimentArchiveType.DomainDefinitions domainDefs = _experimentArchive.getDomainDefinitions();
            if (domainDefs != null)
            {
                Map<String, Domain> projectTypeDomains = getProjectTypeDomains();
                for (DomainDescriptorType domain : _experimentArchive.getDomainDefinitions().getDomainArray())
                {
                    if (_linker != null && _linker.isTypeDomain(domain))
                        continue;

                    Domain projectDomain = projectTypeDomains.get(domain.getDomainURI());
                    if (projectDomain == null)
                        loadDomain(domain);
                    else
                        mapProjectPropertyURIs(domain, projectDomain);
                }
            }

            ExperimentArchiveType.SampleSets sampleSets = _experimentArchive.getSampleSets();
            if (sampleSets != null && _linker == null)
            {
                for (SampleSetType sampleSet : sampleSets.getSampleSetArray())
                {
                    _loadedSampleTypes.add(loadSampleType(sampleSet));
                }
            }

            ExperimentArchiveType.DataClasses dataClasses = _experimentArchive.getDataClasses();
            if (dataClasses != null && _linker == null)
            {
                for (DataClassType dataClass : dataClasses.getDataClassArray())
                {
                    _loadedDataClasses.add(loadDataClass(dataClass));
                }
            }

            // Then start loading
            if (protocolDefs != null)
            {
                // Load protocols first as they might be referenced from experiments (assay batches)
                try (DbScope.Transaction protocolTransaction = ExperimentService.get().getSchema().getScope().ensureTransaction(ExperimentService.get().getProtocolImportLock()))
                {
                    for (ProtocolBaseType p : protocolDefs.getProtocolArray())
                    {
                        loadProtocol(p);
                    }
                    protocolTransaction.commit();
                }
                getLog().debug("Protocol import complete");
            }

            for (ExperimentType exp : _experimentArchive.getExperimentArray())
            {
                if (_linker != null && _linker.isSkippedBatch(exp))
                    continue;

                loadExperiment(exp);
                getLog().debug("Experiment/Run group import complete");
            }

            if (actionDefs != null)
            {
                for (ProtocolActionSetType actionSet : actionDefs.getProtocolActionSetArray())
                {
                    loadActionSet(actionSet);
                }

                getLog().debug("Protocol action set import complete");
            }

            List<ExpMaterial> startingMaterials = new ArrayList<>();
            List<Data> startingData = new ArrayList<>();

            if (_experimentArchive.getStartingInputDefinitions() != null)
            {
                for (MaterialBaseType material : _experimentArchive.getStartingInputDefinitions().getMaterialArray())
                {
                    // ignore dups of starting inputs
                    if (_linker == null || _linker.isRunInput(material.getAbout()))
                        startingMaterials.add(loadMaterial(material, null, null, getRootContext()));
                }
                for (DataBaseType data : _experimentArchive.getStartingInputDefinitions().getDataArray())
                {
                    if (_linker == null || _linker.isRunInput(data.getAbout()))
                        startingData.add(loadData(data, null, null, getRootContext()));
                }

                getLog().debug("Starting input import complete");
            }

            for (ExperimentRunType experimentRun : runs)
            {
                loadExperimentRun(experimentRun, startingMaterials, startingData);
            }

            if (_folderImportContext != null)
                _folderImportContext.setAssayRunWorkflowTaskMap(_runWorkflowTaskMap);

            resolveReplacedByRunLSIDs();

            transaction.commit();
        }
        catch (SQLException | BatchValidationException e)
        {
            throw new XarFormatException(e);
        }

        for (DeferredDataLoad deferredDataLoad : _deferredDataLoads)
        {
            Path path = deferredDataLoad.getData().getFilePath();
            if (path != null)
            {
                if (Files.exists(path))
                    deferredDataLoad.getData().importDataFile(_job, _xarSource);
                else
                    getLog().warn("Data file {} does not exist and could not be loaded.", FileUtil.getFileName(path));
            }
        }

        for (ExpRun loadedRun : _loadedRuns)
        {
            try
            {
                ExperimentService.get().onRunDataCreated(loadedRun.getProtocol(), loadedRun, getContainer(), getUser());
                ExperimentService.get().queueSyncRunEdges(loadedRun);
            }
            catch (BatchValidationException e)
            {
                throw new ExperimentException(e);
            }
        }
    }

    private void resolveReplacedByRunLSIDs() throws XarFormatException, BatchValidationException
    {
        for (Map.Entry<Long, String> entry : _runReplacedByMap.entrySet())
        {
            String runLSID = LsidUtils.resolveLsidFromTemplate(entry.getValue(), _xarSource.getXarContext(), ExpRun.DEFAULT_CPAS_TYPE, ExpRun.DEFAULT_CPAS_TYPE);
            ExpRunImpl replacedByRun = ExperimentServiceImpl.get().getExpRun(runLSID);
            if (replacedByRun != null && replacedByRun.getContainer().equals(getContainer()))
            {
                ExpRunImpl run = ExperimentServiceImpl.get().getExpRun(entry.getKey());
                if (run == null)
                {
                    throw new XarFormatException("Could not find previously imported run with RowId " + entry.getKey());
                }
                run.setReplacedByRun(replacedByRun);
                run.save(getUser());
            }
            else
            {
                getLog().warn("Could not resolve replacement run {} so it will not be referenced.", entry.getValue());
            }
        }
    }

    private void logErrorAndThrow(String msg) throws XarFormatException
    {
        logErrorAndThrow(msg, null);
    }

    private void logErrorAndThrow(String msg, @Nullable Throwable t) throws XarFormatException
    {
        getLog().error(msg, t);
        throw new XarFormatException(msg, t);
    }

    private String prefixNameWithDomainLSID(String lsid, String name)
    {
        return name.startsWith(lsid + "#") ? name : lsid + "#" + name;
    }

    // For backwards compatibility, try to find properties by name if it can't be found by uri
    @Nullable
    private DomainProperty findPropertyByUriOrName(Domain domain, String name)
    {
        String propertyURI = prefixNameWithDomainLSID(domain.getTypeURI(), name);
        DomainProperty dp = domain.getPropertyByURI(propertyURI);
        if (dp == null)
            dp = domain.getPropertyByName(name);
        return dp;
    }

    private ExpSampleTypeImpl loadSampleType(SampleSetType sampleSet) throws XarFormatException
    {
        String sampleSetName = sampleSet.getName();
        ExpSampleTypeImpl existingMaterialSource = SampleTypeServiceImpl.get().getSampleType(getContainer(), sampleSetName);

        getLog().debug("Importing SampleType with name '{}'", sampleSetName);
        String lsid = LsidUtils.resolveLsidFromTemplate(sampleSet.getAbout(), getRootContext(), "SampleSet");
        ExpSampleTypeImpl projectSampleType = getProjectSampleType(sampleSetName);
        if (projectSampleType != null)
        {
            getLog().info("Using the project's SampleType with name '{}'", sampleSetName);
            _xarSource.addSampleType(lsid, projectSampleType);
            return projectSampleType;
        }
        if (existingMaterialSource == null)
            existingMaterialSource = SampleTypeServiceImpl.get().getSampleType(lsid);

        ExpSampleTypeImpl materialSource = SampleTypeServiceImpl.get().createSampleType();
        materialSource.setDescription(sampleSet.getDescription());
        materialSource.setName(sampleSet.getName());
        materialSource.setLSID(lsid);
        materialSource.setContainer(getContainer());
        materialSource.setMaterialLSIDPrefix(LsidUtils.resolveLsidFromTemplate(sampleSet.getMaterialLSIDPrefix(), getRootContext(), ExpMaterial.DEFAULT_CPAS_TYPE));

        Domain domain = materialSource.getDomain();
        String[] keyFieldArray = sampleSet.getKeyFieldArray();
        List<String> keyFields = keyFieldArray != null && keyFieldArray.length > 0 ?
                Arrays.asList(keyFieldArray) :
                Collections.emptyList();

        if (sampleSet.isSetNameExpression())
        {
            materialSource.setNameExpression(sampleSet.getNameExpression());
        }

        if (sampleSet.isSetAliquotNameExpression())
        {
            materialSource.setAliquotNameExpression(sampleSet.getAliquotNameExpression());
        }

        if (keyFields.size() == 1 && keyFields.getFirst().equals(ExpMaterialTable.Column.Name.name()))
        {
            // We can use Name as the idCol1 without requiring it to be a domain property
            materialSource.setIdCol1(ExpMaterialTable.Column.Name.name());
        }
        else if (!keyFields.isEmpty())
        {
            List<String> propertyURIs = new ArrayList<>(keyFields.size());
            for (String keyField : keyFields)
            {
                DomainProperty dp = findPropertyByUriOrName(domain, keyField);
                if (dp == null)
                    logErrorAndThrow("Failed to find keyField '" + keyField + " when importing SampleType with LSID '" + lsid + "' ");
                else
                    propertyURIs.add(dp.getPropertyURI());
            }
            materialSource.setIdCols(propertyURIs);
        }

        if (sampleSet.getParentField() != null)
        {
            DomainProperty dp = findPropertyByUriOrName(domain, sampleSet.getParentField());
            if (dp == null)
                logErrorAndThrow("Failed to find parentField '" + sampleSet.getParentField() + " when importing SampleSet with LSID '" + lsid + "' ");
            else
                materialSource.setParentCol(dp.getPropertyURI());
        }

        if (sampleSet.isSetLabelColor())
        {
            materialSource.setLabelColor(sampleSet.getLabelColor());
        }

        if (sampleSet.isSetMetricUnit())
        {
            materialSource.setMetricUnit(sampleSet.getMetricUnit());
        }

        if (sampleSet.isSetAutoLinkTargetContainerId())
        {
            materialSource.setAutoLinkTargetContainer(ContainerManager.getForId(sampleSet.getAutoLinkTargetContainerId()));
        }

        if (sampleSet.isSetAutoLinkCategory())
        {
            materialSource.setAutoLinkCategory(sampleSet.getAutoLinkCategory());
        }

        SampleSetType.ParentImportAlias parentImportAlias = sampleSet.getParentImportAlias();
        if (parentImportAlias != null)
        {
            Map<String, Map<String, Object>> aliasMap = new LinkedHashMap<>();
            for (ImportAlias importAlias : parentImportAlias.getAliasArray())
            {
                Boolean required = importAlias.isSetRequired() && importAlias.getRequired();
                aliasMap.put(importAlias.getName(), Map.of("inputType", importAlias.getValue(), "required", required));
            }
            materialSource.setImportAliasMap(aliasMap);
        }

        if (sampleSet.isSetCategory())
        {
            materialSource.setCategory(sampleSet.getCategory());
        }

        if (existingMaterialSource != null)
        {
            if (_strictValidateExistingSampleType)
            {
                List<IdentifiableEntity.Difference> diffs = new ArrayList<>();
                IdentifiableEntity.diff(materialSource.getNameExpression(), existingMaterialSource.getNameExpression(), "Name Expression", diffs);
                IdentifiableEntity.diff(materialSource.getAliquotNameExpression(), existingMaterialSource.getAliquotNameExpression(), "Aliquot Name Expression", diffs);
                IdentifiableEntity.diff(materialSource.getLabelColor(), existingMaterialSource.getLabelColor(), "Label Color", diffs);
                IdentifiableEntity.diff(materialSource.getMetricUnit(), existingMaterialSource.getMetricUnit(), "Metric Unit", diffs);
                IdentifiableEntity.diff(materialSource.getCategory(), existingMaterialSource.getCategory(), "Category", diffs);

                // Issue 37936 - Skip validation of description for the magic specimen/sample link, which is auto-generated based on the container name
                if (!existingMaterialSource.getName().equalsIgnoreCase(SpecimenService.SAMPLE_TYPE_NAME))
                {
                    // Issue 42708 - don't compare the material LSID prefix. Just keep the current one, which should be
                    // enough to assign unique LSIDs for new entries
                    IdentifiableEntity.diff(materialSource.getDescription(), existingMaterialSource.getDescription(), "Description", diffs);
                }
                if (!diffs.isEmpty())
                {
                    getLog().error("The SampleSet specified with name '{}' has {} differences from the one that has already been loaded", sampleSetName, diffs.size());
                    for (IdentifiableEntity.Difference diff : diffs)
                    {
                        getLog().error(diff.toString());
                    }
                    throw new XarFormatException("SampleSet with name '" + sampleSetName + "' does not match existing SampleSet");
                }
            }

            _xarSource.addSampleType(lsid, existingMaterialSource);
            return existingMaterialSource;
        }

        materialSource.save(getUser());

        return materialSource;
    }

    private ExpDataClass loadDataClass(DataClassType dataClassType) throws ExperimentException
    {
        String dataClassName = dataClassType.getName();
        ExpDataClass existingDataClass = ExperimentService.get().getDataClass(getContainer(), dataClassName);

        String lsid = LsidUtils.resolveLsidFromTemplate(dataClassType.getAbout(), getRootContext(), "DataClass");
        ExpDataClass projectDataClass = getProjectDataClass(dataClassName);
        if (projectDataClass != null)
        {
            getLog().info("Using the project's DataClass with name '{}'", dataClassName);
            _xarSource.addDataClass(lsid, projectDataClass);
            return projectDataClass;
        }
        if (existingDataClass == null)
            existingDataClass = ExperimentService.get().getDataClass(lsid);

        getLog().debug("Importing DataClass with name '{}'", dataClassName);
        DataClass bean = new DataClass();
        bean.setContainer(getContainer());
        bean.setName(dataClassType.getName());
        bean.setLSID(lsid);
        ExpDataClass dataClass = new ExpDataClassImpl(bean);

        if (dataClassType.getDescription() != null)
            dataClass.setDescription(dataClassType.getDescription());

        if (dataClassType.getNameExpression() != null)
            dataClass.setNameExpression(dataClassType.getNameExpression());

        if (dataClassType.getCategory() != null)
            dataClass.setCategory(dataClassType.getCategory());

        if (dataClassType.getSampleType() != null)
        {
            ExpSampleType sampleType = SampleTypeService.get().getSampleType(getContainer(), dataClassType.getSampleType(), true);
            if (sampleType != null)
                dataClass.setSampleType(sampleType.getRowId());
            else
                getLog().warn("DataClass Sample Type : '{}' was not found.", dataClassType.getSampleType());
        }

        DataClassType.ParentImportAlias parentImportAlias = dataClassType.getParentImportAlias();
        if (parentImportAlias != null)
        {
            Map<String, Map<String, Object>> aliasMap = new LinkedHashMap<>();
            for (ImportAlias importAlias : parentImportAlias.getAliasArray())
            {
                Boolean required = importAlias.isSetRequired() && importAlias.getRequired();
                aliasMap.put(importAlias.getName(), Map.of("inputType", importAlias.getValue(), "required", required));
            }
            dataClass.setImportAliasMap(aliasMap);
        }

        if (existingDataClass != null)
        {
            if (_strictValidateExistingSampleType)
            {
                List<IdentifiableEntity.Difference> diffs = new ArrayList<>();
                IdentifiableEntity.diff(dataClassType.getDescription(), existingDataClass.getDescription(), "Description", diffs);
                IdentifiableEntity.diff(dataClassType.getNameExpression(), existingDataClass.getNameExpression(), "Name Expression", diffs);
                IdentifiableEntity.diff(dataClassType.getCategory(), existingDataClass.getCategory(), "Category", diffs);

                if (!diffs.isEmpty())
                {
                    getLog().error("The DataClass specified with LSID '{}' has {} differences from the one that has already been loaded", lsid, diffs.size());
                    for (IdentifiableEntity.Difference diff : diffs)
                    {
                        getLog().error(diff.toString());
                    }
                    throw new XarFormatException("DataClass with LSID '" + lsid + "' does not match existing DataClass");
                }
            }

            _xarSource.addDataClass(lsid, existingDataClass);
            return existingDataClass;
        }
        dataClass.save(getUser());
        return dataClass;
    }

    private static @Nullable DomainDescriptor getDomainDescriptorByName(Container c, String name)
    {
        return OntologyManager.getDomainDescriptors(c).stream()
                .filter(dd -> name.equals(dd.getName()))
                .findFirst()
                .orElse(null);
    }

    private Domain loadDomain(DomainDescriptorType xDomain) throws ExperimentException
    {
        // gpat assay support renaming, use name instead of lsid to find existing
        boolean useName = xDomain.getDomainURI().contains(":AssayDomain-");
        Pair<Domain, Map<DomainProperty, Object>> loaded = PropertyService.get().createDomain(getContainer(), getRootContext(), xDomain);
        Domain domain = loaded.getKey();
        Map<DomainProperty, Object> newDefaultValues = loaded.getValue();
        String lsid = domain.getTypeURI();

        DomainDescriptor existingDomainDescriptor = OntologyManager.getDomainDescriptor(lsid, getContainer());
        if (existingDomainDescriptor == null && useName && _typesProject != null)
        {
            // fetchDomainDescriptorFromDB() searches the whole project, so it could return a sibling folder's domain
            existingDomainDescriptor = getDomainDescriptorByName(getContainer(), xDomain.getName());
            if (existingDomainDescriptor == null)
                existingDomainDescriptor = getDomainDescriptorByName(_typesProject, xDomain.getName());
        }
        else if (existingDomainDescriptor == null && useName)
        {
            existingDomainDescriptor = OntologyManager.fetchDomainDescriptorFromDB(xDomain.getName(), getContainer(), true);
            // Issue 50673 experiment run imports via folder archive from another server are failing
            // exclude descriptor from Shared/
            if (existingDomainDescriptor != null && existingDomainDescriptor.getContainer().getId().equals(ContainerManager.getSharedContainer().getId()) && !getContainer().getId().equals(ContainerManager.getSharedContainer().getId()))
                existingDomainDescriptor = null;
        }
        DomainImpl existingDomain = existingDomainDescriptor == null ? null : new DomainImpl(existingDomainDescriptor);
        if (existingDomain != null)
        {
            boolean isProjectDomain = _typesProject != null && _typesProject.equals(existingDomain.getContainer());
            Pair<Pattern, Pattern> lsidIgnorePatterns = useName ? getAssayLsidNameDiff(existingDomain.getTypeURI(), lsid, isProjectDomain) : null;
            Map<String, DomainProperty> newProps = new HashMap<>();
            for (DomainProperty prop : domain.getProperties())
            {
                newProps.put(prop.getPropertyURI(), prop);
            }

            List<IdentifiableEntity.Difference> diffs = new ArrayList<>();
            IdentifiableEntity.diff(existingDomain.getName(), domain.getName(), "Name", diffs);
            Map<String, DomainProperty> oldProps = new HashMap<>();
            for (DomainProperty oldProp : existingDomain.getProperties())
            {
                oldProps.put(oldProp.getPropertyURI(), oldProp);
            }

            Set<String> thisKeys = oldProps.keySet();
            Set<String> otherKeys = newProps.keySet();
            Map<String, String> thisKeysMap = new HashMap<>(); // full lsid, cleaned lsid
            Map<String, String> otherKeysMap = new HashMap<>(); // cleaned lsid, full lsid
            if (lsidIgnorePatterns != null) // on folder/assay import, ${XarJobId} is added to lsid, which might result in lsid differences in protocols
            {
                for (String thisKey : thisKeys)
                {
                    thisKeysMap.put(thisKey, lsidIgnorePatterns.first.matcher(thisKey).replaceAll(""));
                }
                for (String otherKey : otherKeys)
                {
                    otherKeysMap.put(lsidIgnorePatterns.second.matcher(otherKey).replaceAll(""), otherKey);
                }
                thisKeys = new HashSet<>(thisKeysMap.values());
                otherKeys = otherKeysMap.keySet();
            }

            Map<DomainProperty, Object> existingDefaultValues = DefaultValueService.get().getDefaultValues(existingDomain.getContainer(), existingDomain);
            if (!IdentifiableEntity.diff(thisKeys, otherKeys, "Domain Properties", diffs))
            {
                for (String key : oldProps.keySet())
                {
                    DomainProperty oldProp = oldProps.get(key);
                    String otherURI = key;
                    if (lsidIgnorePatterns != null)
                    {
                        String uriKey = thisKeysMap.get(key);
                        otherURI = otherKeysMap.get(uriKey);
                    }
                    DomainProperty newProp = newProps.get(otherURI);
                    if (isProjectDomain)
                        _projectPropertyURIs.put(newProp.getPropertyURI(), oldProp.getPropertyURI());

                    IdentifiableEntity.diff(oldProp.getDescription(), newProp.getDescription(), key + " description", diffs);
                    IdentifiableEntity.diff(oldProp.getFormat(), newProp.getFormat(), key + " format string", diffs);
                    IdentifiableEntity.diff(oldProp.getLabel(), newProp.getLabel(), key + " label", diffs);
                    IdentifiableEntity.diff(oldProp.getName(), newProp.getName(), key + " name", diffs);
                    IdentifiableEntity.diff(oldProp.isHidden(), newProp.isHidden(), key + " hidden", diffs);
                    IdentifiableEntity.diff(oldProp.isShownInDetailsView(), newProp.isShownInDetailsView(), key + " shown in details view", diffs);
                    IdentifiableEntity.diff(oldProp.isShownInInsertView(), newProp.isShownInInsertView(), key + " shown in insert view", diffs);
                    IdentifiableEntity.diff(oldProp.isShownInUpdateView(), newProp.isShownInUpdateView(), key + " shown in update view", diffs);
                    if (lsidIgnorePatterns == null)
                        IdentifiableEntity.diff(oldProp.getPropertyURI(), newProp.getPropertyURI(), key + " property URI", diffs);
                    IdentifiableEntity.diff(oldProp.getPropertyDescriptor().getRangeURI(), newProp.getPropertyDescriptor().getRangeURI(), key + " range URI", diffs);
                    IdentifiableEntity.diff(oldProp.getPropertyDescriptor().getConceptURI(), newProp.getPropertyDescriptor().getConceptURI(), key + " concept URI", diffs);
                    IdentifiableEntity.diff(oldProp.isMvEnabled(), newProp.isMvEnabled(), key + " missing value enabled", diffs);
                    IdentifiableEntity.diff(oldProp.getURL(), newProp.getURL(), key + " url", diffs);
                    IdentifiableEntity.diff(oldProp.getImportAliasSet(), newProp.getImportAliasSet(), key + " import aliases", diffs);
                    IdentifiableEntity.diff(oldProp.getDefaultValueTypeEnum(), newProp.getDefaultValueTypeEnum(), key + " default value type", diffs);
                    IdentifiableEntity.diff(oldProp.getPrincipalConceptCode(), newProp.getPrincipalConceptCode(), key + " principal concept code", diffs);
                    IdentifiableEntity.diff(oldProp.getSourceOntology(), newProp.getSourceOntology(), key + " source ontology", diffs);
                    IdentifiableEntity.diff(oldProp.getConceptImportColumn(), newProp.getConceptImportColumn(), key + " concept import column", diffs);
                    IdentifiableEntity.diff(oldProp.getConceptLabelColumn(), newProp.getConceptLabelColumn(), key + " concept label column", diffs);
                    IdentifiableEntity.diff(oldProp.getConceptSubtree(), newProp.getConceptSubtree(), key + " concept lookup subtree", diffs);
                    IdentifiableEntity.diff(existingDefaultValues.get(oldProp), newDefaultValues.get(newProp), key + " default value", diffs);
                }
            }

            if (!diffs.isEmpty())
            {
                getLog().error("The domain specified with LSID '{}' has {} differences from the domain that has already been loaded", lsid, diffs.size());
                for (IdentifiableEntity.Difference diff : diffs)
                {
                    getLog().error(diff.toString());
                }
                throw new XarFormatException("Domain with LSID '" + lsid + "' does not match existing domain");
            }

            return new DomainImpl(existingDomainDescriptor);
        }

        try
        {
            DomainKind<?> kind = domain.getDomainKind();
            if (kind != null)
                domain.setPropertyForeignKeys(kind.getPropertyForeignKeys(getContainer())); // GitHub Issue 1117

            domain.save(getUser());
            DefaultValueService.get().setDefaultValues(domain.getContainer(), newDefaultValues);
        }
        catch (ChangePropertyDescriptorException e)
        {
            throw new XarFormatException(e);
        }

        return domain;
    }

    private void deleteUniqueActions(ProtocolActionSetType[] actionDefs) throws ExperimentException
    {
        for (ProtocolActionSetType actionDef : actionDefs)
        {
            String protocolLSID = LsidUtils.resolveLsidFromTemplate(actionDef.getParentProtocolLSID(), getRootContext(), ExpProtocol.DEFAULT_CPAS_TYPE);
            ExpProtocol existingProtocol = ExperimentService.get().getExpProtocol(protocolLSID);

            if (existingProtocol != null)
            {
                // First make sure it isn't in use by some run that's not part of this file
                if (!ExperimentService.get().hasProtocolApplications(protocolLSID) &&
                    ExperimentService.get().getExpRunsForProtocolIds(false, existingProtocol.getRowId()).isEmpty())
                {
                    getLog().debug("Deleting existing action set with parent protocol LSID '{}' so that the protocol specified in the file can be uploaded", protocolLSID);
                    existingProtocol.delete(getUser());
                }
                else
                {
                    getLog().debug("Existing action set with parent protocol LSID '{}' is referenced by other experiment runs, so it cannot be updated", protocolLSID);
                }
            }
        }
    }

    private void deleteUniqueProtocols(ProtocolBaseType[] protocolDefs) throws ExperimentException
    {
        for (ProtocolBaseType protocol : protocolDefs)
        {
            String protocolLSID = LsidUtils.resolveLsidFromTemplate(protocol.getAbout(), getRootContext(), ExpProtocol.DEFAULT_CPAS_TYPE);
            ExpProtocol existingProtocol = ExperimentService.get().getExpProtocol(protocolLSID);

            if (existingProtocol != null)
            {
                // Delete any protocols from the XAR that are in the database but aren't referenced as part of a ProtocolActionSet
                if (existingProtocol.getParentProtocols().isEmpty())
                {
                    getLog().debug("Deleting existing protocol with LSID '{}' so that the protocol specified in the file can be uploaded", protocolLSID);
                    existingProtocol.delete(getUser());
                }
                else
                {
                    getLog().debug("Existing protocol with LSID '{}' is referenced by other experiment runs, so it cannot be updated", protocolLSID);
                }
            }
        }
    }

    private List<ExperimentRunType> getRunsToLoad()
    {
        if (_linker != null)
            return _linker.getRuns();

        ExperimentArchiveType.ExperimentRuns experimentRuns = _experimentArchive.getExperimentRuns();
        return experimentRuns == null ? Collections.emptyList() : Arrays.asList(experimentRuns.getExperimentRunArray());
    }

    private void deleteExistingExperimentRuns(List<ExperimentRunType> runs) throws ExperimentException
    {
        for (ExperimentRunType experimentRun : runs)
        {
            String runLSID = LsidUtils.resolveLsidFromTemplate(experimentRun.getAbout(), getRootContext(), ExpRun.DEFAULT_CPAS_TYPE, ExpRun.DEFAULT_CPAS_TYPE);

            // Clear out any existing runs with the same LSID
            ExpRun existingRun = ExperimentService.get().getExpRun(runLSID);
            if (existingRun != null)
            {
                Path existingFilePathRoot = existingRun.getFilePathRoot() == null ? null : FileUtil.getAbsoluteCaseSensitivePath(getRootContext().getContainer(), existingRun.getFilePathRootPath());
                Path newFilePathRoot = _xarSource.getRootPath() == null ? null : FileUtil.getAbsoluteCaseSensitivePath(getRootContext().getContainer(), _xarSource.getRootPath());
                if (_reloadExistingRuns || !Objects.equals(existingFilePathRoot, newFilePathRoot))
                {
                    getLog().debug("Deleting existing experiment run with LSID'{}' so that the run specified in the file can be uploaded", runLSID);
                    existingRun.delete(getUser());
                }
            }
        }
    }

    private ExpProtocolImpl getProtocolFromLsid(String lsid)
    {
        ExpProtocol batchProtocol = _loadedProtocols.get(lsid);
        if (batchProtocol == null)
            batchProtocol = ExperimentService.get().getExpProtocol(lsid);

        if (batchProtocol != null)
            return (ExpProtocolImpl) batchProtocol;

        return null;
    }

    private void loadExperiment(ExperimentType exp) throws SQLException, XarFormatException
    {
        if (exp == null)
            throw new XarFormatException("No experiment found");

        PropertyCollectionType xbProps = exp.getProperties();
        if (null != xbProps)
        {
            Map<String, Object> mProps = getSimplePropertiesMap(xbProps);
            Object lsidAuthorityTemplate = mProps.get("terms.fhcrc.org#XarTemplate.LSIDAuthority");
            if (lsidAuthorityTemplate instanceof String)
            {
                getRootContext().addSubstitution("LSIDAuthority", (String)lsidAuthorityTemplate);
            }
            Object lsidNamespaceSuffixTemplate = mProps.get("terms.fhcrc.org#XarTemplate.LSIDNamespaceSuffix");
            if (lsidNamespaceSuffixTemplate instanceof String)
            {
                getRootContext().addSubstitution("LSIDNamespace.Suffix", (String)lsidNamespaceSuffixTemplate);
            }
        }

        String experimentLSID = LsidUtils.resolveLsidFromTemplate(exp.getAbout(), getRootContext(), ExpExperiment.DEFAULT_CPAS_TYPE);
        _experimentLSIDs.add(experimentLSID);

        TableInfo tiExperiment = ExperimentServiceImpl.get().getTinfoExperiment();

        ExpExperiment experiment = ExperimentService.get().getExpExperiment(experimentLSID);
        if (null == experiment)
        {
            Experiment experimentDataObject = new Experiment();

            experimentDataObject.setLSID(experimentLSID);
            experimentDataObject.setHypothesis(trimString(exp.getHypothesis()));
            experimentDataObject.setName(trimString(exp.getName()));
            if (null != exp.getContact())
                experimentDataObject.setContactId(exp.getContact().getContactId());
            experimentDataObject.setExperimentDescriptionURL(trimString(exp.getExperimentDescriptionURL()));
            experimentDataObject.setComments(trimString(exp.getComments()));
            experimentDataObject.setContainer(getContainer());

            if (exp.isSetBatchProtocolLSID())
            {
                String batchProtocolLSID = LsidUtils.resolveLsidFromTemplate(exp.getBatchProtocolLSID(), getRootContext(), ExpProtocol.DEFAULT_CPAS_TYPE);

                ExpProtocol batchProtocol = getProtocolFromLsid(batchProtocolLSID);

                if (batchProtocol == null)
                {
                    throw new XarFormatException("Could not resolve protocol with LSID '" + batchProtocolLSID + "'");
                }
                experimentDataObject.setBatchProtocolId(batchProtocol.getRowId());
            }

            Table.insert(getUser(), tiExperiment, experimentDataObject);

            ObjectProperty contactProperty = null;
            if (null != exp.getContact())
                contactProperty = readContact(exp.getContact(), experimentLSID);

            savePropertyCollection(xbProps, experimentLSID, experimentLSID, contactProperty);
        }
        else
        {
            if (!experiment.getContainer().equals(getContainer()))
            {
                throw new XarFormatException("This experiment already exists in another folder, " + experiment.getContainer().getPath());
            }
        }

        if (null != exp.getContact())
            getRootContext().addSubstitution("ContactId", exp.getContact().getContactId());

        getLog().debug("Finished loading Experiment with LSID '{}'", experimentLSID);
    }

    public List<ExpRun> getExperimentRuns()
    {
        return _loadedRuns;
    }

    public List<ExpSampleType> getSampleTypes()
    {
        return _loadedSampleTypes;
    }

    public List<ExpDataClass> getDataClasses()
    {
        return _loadedDataClasses;
    }

    private void loadExperimentRun(ExperimentRunType a, List<ExpMaterial> startingMaterials, List<Data> startingData) throws SQLException, ExperimentException
    {
        XarContext runContext = new XarContext(getRootContext());

        String experimentLSID = null;
        if (a.isSetExperimentLSID())
        {
            experimentLSID = LsidUtils.resolveLsidFromTemplate(a.getExperimentLSID(), runContext, ExpExperiment.DEFAULT_CPAS_TYPE);
        }
        else
        {
            if (_experimentLSIDs.size() == 1)
            {
                experimentLSID = _experimentLSIDs.iterator().next();
            }
        }

        runContext.addSubstitution("ExperimentLSID", experimentLSID);

        String runLSID = LsidUtils.resolveLsidFromTemplate(a.getAbout(), runContext, ExpRun.DEFAULT_CPAS_TYPE, ExpRun.DEFAULT_CPAS_TYPE);

        // First check if the run has already been deleted
        ExpRun existingRun = ExperimentService.get().getExpRun(runLSID);
        if (existingRun != null)
        {
            getLog().debug("Experiment run already exists, it will NOT be reimported, LSID '{}'", runLSID);
            for (ExpData d : existingRun.getAllDataUsedByRun())
            {
                _deferredDataLoads.add(new DeferredDataLoad(d, existingRun));
            }
            getLog().info("Experiment run '{}' complete", existingRun.getName());
            getLog().debug("Experiment run import complete, LSID '{}'", runLSID);
            return;
        }

        Lsid pRunLSID = new Lsid(runLSID);
        String runProtocolLSID = LsidUtils.resolveLsidFromTemplate(a.getProtocolLSID(), getRootContext(), ExpProtocol.DEFAULT_CPAS_TYPE);
        ExpProtocol protocol = getProtocolFromLsid(runProtocolLSID);

        if (protocol == null)
        {
            throw new XarFormatException("Unknown protocol " + runProtocolLSID + " referenced by ExperimentRun " + pRunLSID);
        }

        if (null != AssayService.get())
        {
            AssayProvider ap = AssayService.get().getProvider(protocol);
            if (null != ap)
            {
                ap.getXarCallbacks(getUser(),getContainer()).beforeXarImportRun(a);
            }
        }

        ExperimentRun run = ExperimentServiceImpl.get().getExperimentRun(pRunLSID.toString());

        if (null != run)
        {
            if (a.getCreateNewIfDuplicate())
            {
                while (null != run)
                {
                    //make the lsid unique and retry
                    String suffix = Long.toString(Math.round(Math.random() * 100));
                    pRunLSID = pRunLSID.edit().setObjectId(pRunLSID.getObjectId() + "." + suffix).build();
                    run = ExperimentServiceImpl.get().getExperimentRun(pRunLSID.toString());
                }
            }
            else
            {
                throw new XarFormatException("An ExperimentRun with LSID " + pRunLSID + " already exists");
            }
        }


        ExperimentRun vals = new ExperimentRun();
        // todo not sure about having roots stored in database
        // todo support substitutions here?

        vals.setLSID(pRunLSID.toString());

        vals.setName(trimString(a.getName()));
        vals.setProtocolLSID(protocol.getLSID());
        vals.setComments(trimString(a.getComments()));

        vals.setFilePathRoot(FileUtil.getAbsolutePath(_xarSource.getJobRootPath()));
        vals.setContainer(getContainer());

        if (_job != null)
        {
            // remember which job created the run so we can show this run on the job details page
            vals.setJobId(PipelineService.get().getJobId(_job.getUser(), _job.getContainer(), _job.getJobGUID()));
        }

        ExpRunImpl impl = new ExpRunImpl(vals);
        try
        {
            impl.save(getUser());
            run = impl.getDataObject();
            String taskIdStr = a.getWorkflowTaskId();
            if (taskIdStr != null)
                _runWorkflowTaskMap.put(run.getRowId(), Long.valueOf(taskIdStr));
            String replacedByLSID = a.getReplacedByRunLSID();
            if (replacedByLSID != null)
                // Save for later so that we can resolve after everything's been imported
            {
                _runReplacedByMap.put(impl.getRowId(), replacedByLSID);
            }
        }
        catch (BatchValidationException x)
        {
            throw new ExperimentException(x);
        }

        if (experimentLSID != null)
        {
            ExpExperiment e = ExperimentService.get().getExpExperiment(experimentLSID);
            ExpProtocol batchProtocol = e.getBatchProtocol();
            // Not an ideal fix, but avoid wiring up a run to an experiment that's a batch for a different protocol on
            // this server. See issue 24588
            if (batchProtocol == null || run.getProtocolLSID().equals(batchProtocol.getLSID()))
            {
                e.addRuns(getUser(), new ExpRunImpl(run));
            }
        }

        runContext.setCurrentRun(new ExpRunImpl(run));

        PropertyCollectionType xbProps = a.getProperties();

        savePropertyCollection(xbProps, run.getLSID(), run.getLSID(), null);


        // if ExperimentLog is present and ProtocolApps section is not, generate from log
        // if both are present, look for generatedata attribute

        if ((a.getProtocolApplications().getProtocolApplicationArray().length == 0) || a.getGenerateDataFromStepRecord())
        {
            ExperimentLogEntryType [] steps = a.getExperimentLog().getExperimentLogEntryArray();

            if ((null != steps) && (steps.length > 0))
            {
                ProtocolActionStepDetail stepProtocol = ExperimentServiceImpl.get().getProtocolActionStepDetail(runProtocolLSID, steps[0].getActionSequenceRef());
                if (stepProtocol == null)
                {
                    throw new XarFormatException("Protocol Not Found for Action Sequence =" + steps[0].getActionSequenceRef() + " in parent protocol " + runProtocolLSID);
                }
                String stepProtocolLSID = trimString(stepProtocol.getLSID());
                if (!stepProtocolLSID.equals(runProtocolLSID))
                {
                    throw new XarFormatException("Invalid ExperimentRun start action: " + stepProtocolLSID);
                }

                XarExpander expander = new XarExpander(_xarSource, _job, run, startingData, startingMaterials, _experimentArchive);

                expander.expandSteps(steps, runContext, a);
                loadProtocolApplications(a, run, runContext);
            }
        }
        else
        {
            loadProtocolApplications(a, run, runContext);
        }
        _processedRunsLSIDs.add(runLSID);
        ExpRun loadedRun = ExperimentService.get().getExpRun(runLSID);
        assert loadedRun != null;
        XarReaderRegistry.get().postProcessImportedRun(getContainer(), getUser(), loadedRun, getLog());
        _loadedRuns.add(loadedRun);
        getLog().debug("Finished loading ExperimentRun with LSID '{}'", runLSID);
    }

    public List<String> getProcessedRunsLSIDs()
    {
        return _processedRunsLSIDs;
    }

    private void loadProtocolApplications(ExperimentRunType a, ExperimentRun run, XarContext context)
            throws SQLException, ExperimentException
    {
        ProtocolApplicationBaseType[] protApps = a.getProtocolApplications().getProtocolApplicationArray();
        boolean firstApp = true;
        for (ProtocolApplicationBaseType protApp : protApps)
        {
            loadProtocolApplication(protApp, run, context, firstApp);
            firstApp = false;
        }
    }

    private java.sql.Timestamp getSqlTimestamp(Calendar date)
    {
        if (date != null)
            return new java.sql.Timestamp(date.getTimeInMillis());

        return null;
    }

    private void loadProtocolApplication(ProtocolApplicationBaseType xmlProtocolApp,
                                         ExperimentRun experimentRun,
                                         XarContext context, boolean firstApp) throws SQLException, ExperimentException
    {
        InputOutputRefsType.MaterialLSID[] inputMaterialLSIDs;
        InputOutputRefsType.DataLSID[] inputDataLSIDs;
        if (xmlProtocolApp.getInputRefs() == null)
        {
            inputMaterialLSIDs = new InputOutputRefsType.MaterialLSID[0];
            inputDataLSIDs = new InputOutputRefsType.DataLSID[0];
        }
        else
        {
            inputMaterialLSIDs = xmlProtocolApp.getInputRefs().getMaterialLSIDArray();
            inputDataLSIDs = xmlProtocolApp.getInputRefs().getDataLSIDArray();
        }

        TableInfo tiProtApp = ExperimentServiceImpl.get().getTinfoProtocolApplication();
        TableInfo tiMaterialInput = ExperimentServiceImpl.get().getTinfoMaterialInput();
        TableInfo tiDataInput = ExperimentServiceImpl.get().getTinfoDataInput();

        java.sql.Timestamp sqlDateTime = null;
        java.sql.Timestamp sqlStartTime = null;
        java.sql.Timestamp sqlEndTime = null;
        Integer recordCount = null;

        if (!xmlProtocolApp.isNilActivityDate())
        {
            sqlDateTime = getSqlTimestamp(xmlProtocolApp.getActivityDate());
        }
        if (sqlDateTime == null)
        {
            sqlDateTime = new java.sql.Timestamp(System.currentTimeMillis());
        }
        if (!xmlProtocolApp.isNilStartTime())
        {
            sqlStartTime = getSqlTimestamp(xmlProtocolApp.getStartTime());
        }
        if (!xmlProtocolApp.isNilEndTime())
        {
            sqlEndTime = getSqlTimestamp(xmlProtocolApp.getEndTime());
        }
        if (!xmlProtocolApp.isNilRecordCount())
        {
            recordCount = xmlProtocolApp.getRecordCount();
        }

        String protAppLSID = LsidUtils.resolveLsidFromTemplate(xmlProtocolApp.getAbout(), context, ExpProtocolApplication.DEFAULT_CPAS_TYPE);
        String protocolLSID = LsidUtils.resolveLsidFromTemplate(xmlProtocolApp.getProtocolLSID(), context, ExpProtocol.DEFAULT_CPAS_TYPE);
        ExpProtocol protocol = getProtocolFromLsid(protocolLSID);

        if (protocol == null)
        {
            throw new XarFormatException("Unknown protocol " + xmlProtocolApp.getProtocolLSID() + " referenced by protocol application " + protAppLSID);
        }

        long runId = experimentRun.getRowId();

        ProtocolApplication protocolApp = ExperimentServiceImpl.get().getProtocolApplication(protAppLSID);
        if (protocolApp == null)
        {
            protocolApp = new ProtocolApplication();

            protocolApp.setLSID(protAppLSID);
            protocolApp.setName(trimString(xmlProtocolApp.getName()));
            String cpasType = trimString(xmlProtocolApp.getCpasType());
            checkProtocolApplicationCpasType(cpasType);
            protocolApp.setCpasType(cpasType);
            protocolApp.setProtocolLSID(protocol.getLSID());
            protocolApp.setActivityDate(sqlDateTime);
            protocolApp.setActionSequence(xmlProtocolApp.getActionSequence());
            protocolApp.setRunId(runId);
            protocolApp.setComments(trimString(xmlProtocolApp.getComments()));
            protocolApp.setStartTime(sqlStartTime);
            protocolApp.setEndTime(sqlEndTime);
            protocolApp.setRecordCount(recordCount);

            protocolApp = Table.insert(getUser(), tiProtApp, protocolApp);
        }

        if (null == protocolApp)
            throw new XarFormatException("No row found");

        long protAppId = protocolApp.getRowId();

        PropertyCollectionType xbProps = xmlProtocolApp.getProperties();

        savePropertyCollection(xbProps, protAppLSID, experimentRun.getLSID(), null);

        SimpleValueCollectionType xbParams = xmlProtocolApp.getProtocolApplicationParameters();
        if (xbParams != null)
            loadProtocolApplicationParameters(xbParams, protAppId);

        for (InputOutputRefsType.MaterialLSID inputMaterialLSID : inputMaterialLSIDs)
        {
            String declaredType = (inputMaterialLSID.isSetCpasType() ? inputMaterialLSID.getCpasType() : ExpMaterial.DEFAULT_CPAS_TYPE);
            checkMaterialCpasType(declaredType);
            String lsid = LsidUtils.resolveLsidFromTemplate(inputMaterialLSID.getStringValue(), context, declaredType, ExpMaterial.DEFAULT_CPAS_TYPE);

            ExpMaterial inputRow = _xarSource.getMaterial(firstApp ? null : new ExpRunImpl(experimentRun), new ExpProtocolApplicationImpl(protocolApp), lsid);
            String operationPermitMsg = getOperationNotPermittedMessage(protocolApp.getProtocolLSID(), inputRow);
            if (operationPermitMsg != null)
                throw new XarFormatException(operationPermitMsg);

            if (firstApp)
            {
                _xarSource.addMaterial(experimentRun.getLSID(), inputRow, null);
            }
            SimpleFilter filter = new SimpleFilter(FieldKey.fromParts("MaterialId"), inputRow.getRowId());
            filter = filter.addCondition(FieldKey.fromParts("TargetApplicationId"), protAppId);
            if (new TableSelector(tiMaterialInput, filter, null).getObject(MaterialInput.class) == null)
            {
                MaterialInput mi = new MaterialInput();
                mi.setMaterialId(inputRow.getRowId());
                mi.setTargetApplicationId(protAppId);
                String roleName = inputMaterialLSID.getRoleName();
                mi.setRole(roleName);
                Table.insert(getUser(), tiMaterialInput, mi);
            }
        }

        for (InputOutputRefsType.DataLSID inputDataLSID : inputDataLSIDs)
        {
            String declaredType = (inputDataLSID.isSetCpasType() ? inputDataLSID.getCpasType() : ExpData.DEFAULT_CPAS_TYPE);
            if (declaredType.contains("${"))
            {
                declaredType = LsidUtils.resolveLsidFromTemplate(declaredType, context, ExpDataClassImpl.NAMESPACE_PREFIX);
            }
            ExpDataClass dataClass = checkDataCpasType(declaredType);
            String lsid = LsidUtils.resolveLsidFromTemplate(inputDataLSID.getStringValue(), context, declaredType, new AutoFileLSIDReplacer(inputDataLSID.getDataFileUrl(), getContainer(), _xarSource));

            ExpData data = _xarSource.getData(firstApp ? null : new ExpRunImpl(experimentRun), new ExpProtocolApplicationImpl(protocolApp), lsid);
            if (firstApp)
            {
                _xarSource.addData(experimentRun.getLSID(), data, null);
            }

            if (dataClass != null)
            {
                data.setCpasType(dataClass.getLSID());
            }

            SimpleFilter filter = new SimpleFilter(FieldKey.fromParts("DataId"), data.getRowId());
            filter = filter.addCondition(FieldKey.fromParts("TargetApplicationId"), protAppId);
            if (new TableSelector(tiDataInput, filter, null).getObject(DataInput.class) == null)
            {
                DataInput input = new DataInput();
                input.setDataId(data.getRowId());
                input.setTargetApplicationId(protAppId);
                String roleName = inputDataLSID.getRoleName();
                input.setRole(roleName);

                Table.insert(getUser(), tiDataInput, input);
            }
        }

        MaterialBaseType [] outputMaterials = xmlProtocolApp.getOutputMaterials().getMaterialArray();
        for (MaterialBaseType outputMaterial : outputMaterials)
        {
            loadMaterial(outputMaterial, experimentRun, protAppId, context);
        }

        DataBaseType [] outputData = xmlProtocolApp.getOutputDataObjects().getDataArray();
        for (DataBaseType d : outputData)
        {
            loadData(d, experimentRun, protAppId, context);
        }
        getLog().debug("Finished loading ProtocolApplication with LSID '{}'", protocolLSID);
    }

    private @Nullable String getOperationNotPermittedMessage(String protocolLSID, ExpMaterial material)
    {
        // For existing samples, we check their current status to see if it allows runs to be added.
        if ((protocolLSID.equals(SAMPLE_ALIQUOT_PROTOCOL_LSID) || protocolLSID.equals(SAMPLE_DERIVATION_PROTOCOL_LSID)) &&
                !material.isOperationPermitted(SampleTypeService.SampleOperations.EditLineage))
            return SampleTypeService.get().getOperationNotPermittedMessage(Collections.singleton(material), SampleTypeService.SampleOperations.EditLineage);

        return null;
    }

    private ExpMaterial loadMaterial(
        MaterialBaseType xbMaterial,
        @Nullable ExperimentRun run,
        Long sourceApplicationId,
        XarContext context
    ) throws ExperimentException
    {
        TableInfo tiMaterial = ExperimentServiceImpl.get().getTinfoMaterial();

        String declaredType = xbMaterial.getCpasType();
        if (null == declaredType)
            declaredType = ExpMaterial.DEFAULT_CPAS_TYPE;
        if (declaredType.contains("${"))
        {
            declaredType = LsidUtils.resolveLsidFromTemplate(declaredType, context, "SampleSet");
        }
        ExpSampleType sampleSet = checkMaterialCpasType(declaredType);
        if (sampleSet != null)
            declaredType = sampleSet.getLSID();

        String materialLSID = LsidUtils.resolveLsidFromTemplate(xbMaterial.getAbout(), context, declaredType, ExpMaterial.DEFAULT_CPAS_TYPE);
        String rootMaterialLSID = LsidUtils.resolveLsidFromTemplate(xbMaterial.getRootMaterialLSID(), context, declaredType, ExpMaterial.DEFAULT_CPAS_TYPE);
        String aliquotedFromLSID = LsidUtils.resolveLsidFromTemplate(xbMaterial.getAliquotedFromLSID(), context, declaredType, ExpMaterial.DEFAULT_CPAS_TYPE);

        ExpMaterialImpl material = _linker == null ? null : _linker.getSample(xbMaterial.getAbout());
        if (material == null)
            material = ExperimentServiceImpl.get().getExpMaterial(materialLSID);
        if (material == null && sampleSet != null)
        {
            // Try resolving it by name within the sample type in case we have it under a different LSID
            material = (ExpMaterialImpl) sampleSet.getSample(context.getContainer(), xbMaterial.getName());
            if (material != null)
            {
                // Remember this as an alternate LSID during import
                _xarSource.addMaterial(null, material, materialLSID);
                if (run != null)
                {
                    _xarSource.addMaterial(run.getLSID(), material, materialLSID);
                }
            }
        }
        if (material == null)
        {
            Material m = new Material();
            if (!StringUtils.isEmpty(rootMaterialLSID))
            {
                if (!_rootMaterialLSIDsToRowIds.containsKey(rootMaterialLSID))
                {
                    ExpMaterialImpl rootMaterial = ExperimentServiceImpl.get().getExpMaterial(rootMaterialLSID);
                    _rootMaterialLSIDsToRowIds.put(rootMaterialLSID, rootMaterial == null ? null : rootMaterial.getRowId());
                }

                Long rootMaterialRowId = _rootMaterialLSIDsToRowIds.get(rootMaterialLSID);
                if (rootMaterialRowId != null)
                    m.setRootMaterialRowId(rootMaterialRowId);
            }
            m.setAliquotedFromLSID(aliquotedFromLSID);
            m.setLSID(materialLSID);
            m.setName(trimString(xbMaterial.getName()));
            m.setCpasType(declaredType);
            for (ExpSampleType sampleType : _loadedSampleTypes)
            {
                if (sampleType.getLSID().equals(declaredType))
                    m.setMaterialSourceId(sampleType.getRowId());
            }

            if (null != run)
                m.setRunId(run.getRowId());

            m.setContainer(getContainer());

            if (null != sourceApplicationId)
                m.setSourceApplicationId(sourceApplicationId);

            PropertyCollectionType xbProps = xbMaterial.getProperties();
            if (null == xbProps)
                xbProps = xbMaterial.addNewProperties();

            Map<String, ObjectProperty> props = loadObjectProperties(xbProps, materialLSID, null);

            try
            {
                ExpMaterialImpl mi = new ExpMaterialImpl(m);
                mi.save(getUser());
                mi.setProperties(getUser(), props, false);

                if (_auditBehaviorType == AuditBehaviorType.DETAILED)
                {
                    SampleTypeServiceImpl service = SampleTypeServiceImpl.get();
                    service.addAuditEvent(getUser(), getContainer(), service.getCommentDetailed(QueryService.AuditAction.INSERT, false), null, mi, null);
                }
                if (xbMaterial.isSetAlias())
                {
                    AliasInsertHelper.handleInsertUpdate(getContainer(), getUser(), mi.getLSID(),
                            ExperimentService.get().getTinfoMaterialAliasMap(), xbMaterial.getAlias());
                }
            }
            catch (ValidationException vex)
            {
                throw new XarFormatException(vex.getMessage(), vex);
            }

            loadExtendedMaterialType(xbMaterial, materialLSID, run);
            material = new ExpMaterialImpl(m);
        }
        else
        {
            if (run != null)
            {
                String permitMsg = getOperationNotPermittedMessage(run.getProtocolLSID(), material);
                if (permitMsg != null)
                    throw new XarFormatException(permitMsg);
            }

            updateSourceInfo(material.getDataObject(), sourceApplicationId, run, rootMaterialLSID, aliquotedFromLSID, tiMaterial);
        }

        _xarSource.addMaterial(run == null ? null : run.getLSID(), material, null);

        getLog().debug("Finished loading material with LSID '{}'", materialLSID);
        return material;
    }

    private void updateSourceInfo(RunItem output, Long sourceApplicationId,
                                  ExperimentRun run, String rootMaterialLSID, String aliquotedFromLSID, TableInfo tableInfo)
            throws XarFormatException
    {
        String description = output.getClass().getSimpleName();
        String lsid = output.getLSID();
        boolean changed = false;
        boolean isAliquot = aliquotedFromLSID != null;

        getLog().debug("Found an existing entry for {} LSID {}, not reloading its values from scratch", description, lsid);

        // if the output is an aliquot, we need to allow for changing from a null value to a non-null value.
        if (sourceApplicationId != null)
        {
            if (output.getSourceApplicationId() == null)
            {
                getLog().debug("Updating {} with LSID '{}', setting SourceApplicationId", description, lsid);
                output.setSourceApplicationId(sourceApplicationId);
                changed = true;
            }
            else if (!isAliquot)
            {
                throw new XarFormatException(description + " with LSID '" + lsid + "' already has a source application of " + output.getSourceApplicationId() + ", cannot set it to " + sourceApplicationId);
            }
        }
        if (run != null && sourceApplicationId != null)
        {
            if (output.getRunId() == null)
            {
                getLog().debug("Updating {} with LSID '{}', setting its RunId", description, lsid);
                output.setRunId(run.getRowId());
                changed = true;
            }
            else if (!isAliquot)
            {
                throw new XarFormatException(description + " with LSID '" + lsid + "' already has an experiment run id of " + output.getRunId() + ", cannot set it to " + run.getRowId());
            }
        }

        // The aliquot samples will have been imported with the TSV file, but we need to attach their parent and root samples
        // from the Aliquot run protocols.
        if (output instanceof Material)
        {
            if (rootMaterialLSID != null)
            {
                ExpMaterial rootMaterial = null;
                if (run != null)
                    rootMaterial = getRootMaterial(run, rootMaterialLSID, aliquotedFromLSID);
                getLog().debug("Updating {} with aliquot root", description);

                long newRootRowId = rootMaterial != null ? rootMaterial.getRowId() : output.getRowId();
                long rowId = output.getRowId();
                Long existingRootRowId = ((Material) output).getRootMaterialRowId();

                // When importing over existing samples, if the root rowId does not match the rowId, we only log an info message here and don't update.
                if (!Objects.equals(existingRootRowId, rowId))
                {
                    getLog().info("{} with LSID '{}' already has root material rowId of {}; not updating to {}.", description, lsid, existingRootRowId, newRootRowId);
                }
                else if (!Objects.equals(existingRootRowId, newRootRowId))
                {
                    ((Material) output).setRootMaterialRowId(newRootRowId);
                    changed = true;
                }
            }
            // GH Issue 1754: a starting input's parent can be missing here. Storing its archive LSID would keep the aliquot's own run, in another XAR, from setting the parent.
            if (aliquotedFromLSID != null && (run != null || ExperimentServiceImpl.get().getExpMaterial(aliquotedFromLSID) != null))
            {
                ExpMaterial aliquotParent = null;
                if (run != null)
                    aliquotParent = _xarSource.getMaterial(run.getExpObject(), null, aliquotedFromLSID);
                getLog().debug("Updating {} with aliquot parent LSID", description);

                String newParentLsid = aliquotParent != null ? aliquotParent.getLSID() : aliquotedFromLSID;
                // When importing over existing samples, the LSIDs will never match, so we only log an info message here and don't update.
                if (((Material) output).getAliquotedFromLSID() != null && !((Material) output).getAliquotedFromLSID().equalsIgnoreCase(aliquotedFromLSID))
                {
                    getLog().info("{} with LSID '{}' already has aliquot parent LSID of {}; not updating to {}.", description, lsid, ((Material) output).getAliquotedFromLSID(), newParentLsid);
                }
                else
                {
                    ((Material) output).setAliquotedFromLSID(newParentLsid);
                    changed = true;
                }
            }
        }

        if (changed)
        {
            Table.update(getUser(), tableInfo, output, output.getRowId());
        }
    }

    private ExpMaterial getRootMaterial(ExperimentRun run, String rootMaterialLSID, @Nullable String aliquotedFromLSID) throws XarFormatException
    {
        if (aliquotedFromLSID == null)
            return _xarSource.getMaterial(run.getExpObject(), null, rootMaterialLSID);

        if (_linker == null)
        {
            try
            {
                return _xarSource.getMaterial(run.getExpObject(), null, rootMaterialLSID);
            }
            catch (XarFormatException e)
            {
                getLog().debug("Using the root of the aliquot's parent because the archive doesn't include root {}", rootMaterialLSID);
            }
        }

        // GH Issue 1754: a run includes the aliquot's parent, but its root can be in another folder
        ExpMaterial parent = _xarSource.getMaterial(run.getExpObject(), null, aliquotedFromLSID);
        ExpMaterial root = parent.getRootMaterialRowId() == null ? null : ExperimentService.get().getExpMaterial(parent.getRootMaterialRowId());
        return root == null ? parent : root;
    }

    private @Nullable String findOriginalUrlProperty(PropertyCollectionType xbProps)
    {
        if (xbProps != null)
        {
            SimpleValueType[] simpleValArray = xbProps.getSimpleValArray();
            if (simpleValArray != null)
            {
                for (SimpleValueType simpleValue : simpleValArray)
                {
                    if (ORIGINAL_URL_PROPERTY.equals(simpleValue.getOntologyEntryURI()) && ORIGINAL_URL_PROPERTY_NAME.equals(simpleValue.getName()))
                    {
                        return simpleValue.getStringValue();
                    }
                }
            }
        }
        return null;
    }

    private Data loadData(DataBaseType xbData,
                          ExperimentRun experimentRun,
                          Long sourceApplicationId,
                          XarContext context) throws SQLException, ExperimentException
    {
        TableInfo tiData = ExperimentServiceImpl.get().getTinfoData();

        String declaredType = xbData.getCpasType();
        if (null == declaredType)
            declaredType = "Data";
        if (declaredType.contains("${"))
        {
            declaredType = LsidUtils.resolveLsidFromTemplate(declaredType, context, "Data");
        }
        ExpDataClass expDataClass = checkDataCpasType(declaredType);
        if (expDataClass != null)
            declaredType = expDataClass.getLSID();

        String dataLSID = LsidUtils.resolveLsidFromTemplate(xbData.getAbout(), context, declaredType, new AutoFileLSIDReplacer(xbData.getDataFileUrl(), getContainer(), _xarSource));
        ExpDataImpl expData = _linker == null ? null : _linker.getSource(xbData.getAbout());
        if (expData == null)
            expData = ExperimentServiceImpl.get().getExpData(dataLSID);
        if (expData == null && expDataClass != null)
        {
            // Try resolving it by name within the data class in case we have it under a different LSID
            ExpDataImpl data = (ExpDataImpl) expDataClass.getData(getContainer(), xbData.getName());
            if (data != null)
            {
                // Remember this as an alternate LSID during import
                _xarSource.addData(null, data, dataLSID);
                if (experimentRun != null)
                {
                    _xarSource.addData(experimentRun.getLSID(), data, dataLSID);
                }
                expData = data;
            }
        }

        boolean isLinkedSource = false;
        if (expData != null)
        {
            Data data = expData.getDataObject();
            Path existingFile = expData.getFilePath();
            String uri = _xarSource.getCanonicalDataFileURL(trimString(xbData.getDataFileUrl()));
            if (uri != null && existingFile != null && !Files.isDirectory(existingFile))
            {
                Path newFile = FileUtil.stringToPath(context.getContainer(), uri);
                if (null == newFile)
                    throw new ExperimentException("Unable to create path from URI: " + uri);

                boolean newFileExists = !Files.isDirectory(newFile) && Files.exists(newFile);
                if (!newFileExists)
                {
                    getLog().warn("The data file with LSID {} (referenced as {} in the xar.xml, does not exist.", dataLSID, xbData.getAbout());
                }

                // Issue 37561: if the existing file does not exist, don't try to keep using it or compare its contents
                if (!Files.exists(existingFile))
                {
                    getLog().debug("Updating {} with LSID '{}', setting dataFileUrl", data.getClass().getSimpleName(), dataLSID);
                    data.setDataFileUrl(uri);
                }
                else if (newFileExists && !newFile.equals(existingFile))
                {
                    byte[] existingHash = hashFile(existingFile);
                    byte[] newHash = hashFile(newFile);
                    if (!Arrays.equals(existingHash, newHash))
                    {
                        throw new ExperimentException("The data file with LSID " + dataLSID + " (referenced as "
                                + xbData.getAbout() + " in the xar.xml, does not have the same contents as the " +
                                "existing data file that has already been loaded.");
                    }
                }
            }

            // GH Issue 1754: a run can use another folder's sources as inputs. Only a run that the linker selected can have them as outputs.
            isLinkedSource = expDataClass != null && (_linker != null || (sourceApplicationId == null && expData.getContainer().equals(_typesProject)));
            if (!isLinkedSource && !expData.getContainer().equals(getContainer()))
            {
                Container otherContainer = expData.getContainer();
                String containerDesc = otherContainer == null ? expData.getContainer().getPath() : otherContainer.getPath();
                throw new XarFormatException("Cannot reference a data file (" + expData.getDataFileUrl() + ") that has already been loaded into another container, " + containerDesc);
            }

            updateSourceInfo(data, sourceApplicationId, experimentRun, null, null, tiData);
        }
        else
        {
            Data data = new Data();
            data.setLSID(dataLSID);
            data.setName(trimString(xbData.getName()));
            data.setCpasType(declaredType);
            ExpDataClass currentDataClass = null;
            for (ExpDataClass dataClass : _loadedDataClasses)
            {
                if (dataClass.getLSID().equals(declaredType))
                {
                    currentDataClass = dataClass;
                    data.setClassId(dataClass.getRowId());
                }
            }

            // This existing hack is that newData has the source URL, but the dest container
            // We change to set it with the source container here -- Handler must change the container along with the dataFileURL (Dave 2/15/18)
            data.setContainer(_job instanceof MoveRunsPipelineJob ?
                    ((MoveRunsPipelineJob)_job).getSourceContainer() :
                    getContainer());

            if (null != sourceApplicationId)
            {
                data.setSourceApplicationId(sourceApplicationId);
                data.setRunId(experimentRun.getRowId());
            }

            if (null != trimString(xbData.getDataFileUrl()))
            {
                data.setDataFileUrl(_xarSource.getCanonicalDataFileURL(trimString(xbData.getDataFileUrl())));
            }
            else if (_useOriginalFileUrl)
            {
                String original = findOriginalUrlProperty(xbData.getProperties());
                if (null != original)
                {
                    URI uri = FileUtil.createUri(original);
                    if (FileUtil.FILE_SCHEME.equals(uri.getScheme()) && new File(uri).exists())
                    {
                        // fail rather than silently drop the URL: a legacy archive naming paths outside this folder's roots is not importable here
                        data.setDataFileUrl(_xarSource.getCanonicalDataFileURL(original));
                    }
                }
            }

            expData = new ExpDataImpl(data);
            expData.save(getUser());
            if (_auditBehaviorType == AuditBehaviorType.DETAILED && currentDataClass != null)
            {
                UserSchema userSchema = QueryService.get().getUserSchema(getUser(), getContainer(), ExpSchema.SCHEMA_EXP_DATA.toString());
                TableInfo dataTable = userSchema.getTable(currentDataClass.getName());
                if (dataTable != null)
                {
                    Map<String, Object> row = BeanObjectFactory.Registry.getFactory(Data.class).toMap(data, null);
                    dataTable.getAuditHandler(_auditBehaviorType).addAuditEvent(getUser(), getContainer(), dataTable, _auditBehaviorType, null, QueryService.AuditAction.INSERT, Collections.singletonList(row), null);
                }
            }

            PropertyCollectionType xbProps = xbData.getProperties();
            if (null == xbProps)
                xbProps = xbData.addNewProperties();

            savePropertyCollection(xbProps, dataLSID, null, null);

            Path path = expData.getFilePath();
            if (null != path)
            {
                String originalUrl = findOriginalUrlProperty(xbProps);
                if (null != originalUrl)
                    getRootContext().addData(new ExpDataImpl(data), originalUrl);
            }

            loadExtendedDataType(xbData, dataLSID, experimentRun);
        }

        if (isLinkedSource)
        {
            getLog().debug("Using the existing Data with LSID '{}', not reloading its file", expData.getLSID());
        }
        else if (expData.isFileOnDisk())
        {
            _deferredDataLoads.add(new DeferredDataLoad(expData, new ExpRunImpl(experimentRun)));
        }
        else
        {
            getLog().info("No data file found for {}. (LSID: {}, path: {})", expData.getName(), expData.getLSID(), expData.getDataFileUrl());
        }


        _xarSource.addData(experimentRun == null ? null : experimentRun.getLSID(), expData, null);
        getLog().debug("Finished loading Data with LSID '{}'", dataLSID);
        return expData.getDataObject();
    }

    private byte[] hashFile(Path existingFile) throws ExperimentException
    {
        try (InputStream fIn =  Files.newInputStream(existingFile))
        {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            DigestInputStream dIn = new DigestInputStream(fIn, digest);
            byte[] b = new byte[4096];
            while (dIn.read(b) != -1)
            {
            }
            return digest.digest();
        }
        catch (IOException | NoSuchAlgorithmException e)
        {
            throw new ExperimentException(e);
        }
    }

    private void loadProtocolApplicationParameters(SimpleValueCollectionType xbParams,
                                                   long protAppId)
    {
        TableInfo tiValueTable = ExperimentServiceImpl.get().getTinfoProtocolApplicationParameter();
        for (SimpleValueType simple : xbParams.getSimpleValArray())
        {
            ProtocolApplicationParameter param = new ProtocolApplicationParameter();
            param.setProtocolApplicationId(protAppId);
            param.setRunId(protAppId);
            param.setXMLBeanValue(simple, getLog());
            ExperimentServiceImpl.get().loadParameter(getUser(), param, tiValueTable, FieldKey.fromParts("ProtocolApplicationId"), protAppId);
        }
    }


    private List<ProtocolParameter> readProtocolParameters(SimpleValueCollectionType xbParams)
    {
        List<ProtocolParameter> result = new ArrayList<>();
        for (SimpleValueType simple : xbParams.getSimpleValArray())
        {
            ProtocolParameter param = new ProtocolParameter();
            param.setXMLBeanValue(simple, getLog());
            result.add(param);
        }
        return result;
    }

    private ObjectProperty readContact(ContactType contact,
                                       String parentLSID)
    {
        String propertyURI = GUID.makeURN();

        Map<String, ObjectProperty> childProps = new HashMap<>();

        if (null != contact.getContactId() && !contact.getContactId().isEmpty())
        {
            childProps.put(CONTACT_ID_PROPERTY, new ObjectProperty(propertyURI, getContainer(), CONTACT_ID_PROPERTY, trimString(contact.getContactId()), "Contact Id"));
        }
        if (null != contact.getEmail() && !contact.getEmail().isEmpty())
        {
            childProps.put(CONTACT_EMAIL_PROPERTY, new ObjectProperty(propertyURI, getContainer(), CONTACT_EMAIL_PROPERTY, trimString(contact.getEmail()), "Contact Email"));
        }
        if (null != contact.getFirstName() && !contact.getFirstName().isEmpty())
        {
            childProps.put(CONTACT_FIRST_NAME_PROPERTY, new ObjectProperty(propertyURI, getContainer(), CONTACT_FIRST_NAME_PROPERTY, trimString(contact.getFirstName()), "Contact First Name"));
        }
        if (null != contact.getLastName() && !contact.getLastName().isEmpty())
        {
            childProps.put(CONTACT_LAST_NAME_PROPERTY, new ObjectProperty(propertyURI, getContainer(), CONTACT_LAST_NAME_PROPERTY, trimString(contact.getLastName()), "Contact Last Name"));
        }

        if (childProps.isEmpty())
        {
            return null;
        }

        ObjectProperty contactProperty = new ObjectProperty(parentLSID, getContainer(), CONTACT_PROPERTY, new IdentifiableBase(propertyURI), "Contact");
        contactProperty.setChildProperties(childProps);

        return contactProperty;
    }

    private void setPropertyId(ObjectProperty objectProperty)
    {
        Integer id = _propertyIdMap.get(objectProperty.getPropertyURI());
        if (id != null)
        {
            objectProperty.setPropertyId(id.intValue());
            return;
        }
        PropertyDescriptor pd = OntologyManager.getPropertyDescriptor(objectProperty.getPropertyURI(), getContainer());
        if (pd != null)
        {
            objectProperty.setPropertyId(pd.getPropertyId());
            _propertyIdMap.put(objectProperty.getPropertyURI(), pd.getPropertyId());
        }
    }

    private Map<String, ObjectProperty> readPropertyCollection(PropertyCollectionType xbValues,
                                                               String parentLSID, boolean checkForDuplicates) throws XarFormatException
    {
        Map<String, ObjectProperty> existingProps = OntologyManager.getPropertyObjects(getContainer(), parentLSID);
        Map<String, ObjectProperty> result = new HashMap<>();

        for (SimpleValueType simpleProp : xbValues.getSimpleValArray())
        {
            PropertyType propType = PropertyType.getFromXarName(simpleProp.getValueType().toString());
            String value = trimString(simpleProp.getStringValue());
            if (value != null && value.startsWith("urn:lsid:"))
            {
                value = LsidUtils.resolveLsidFromTemplate(value, getRootContext());
            }
            else if (propType == PropertyType.FILE_LINK && !StringUtils.isEmpty(value) && value.startsWith(FILE_ROOT_SUBSTITUTION) && _fileRootPath != null)
            {
                value = getFileRootSubstitutedFilePath(value, _fileRootPath);
            }

            if (StudyPublishService.AUTO_LINK_TARGET_PROPERTY_URI.equals(simpleProp.getOntologyEntryURI()) && value != null)
            {
                Container autoLinkContainer = ContainerManager.getForPath(value);
                if (autoLinkContainer != null)
                    value = autoLinkContainer.getId();
            }

            String ontologyEntryURI = trimString(simpleProp.getOntologyEntryURI());
            if (ontologyEntryURI != null && ontologyEntryURI.contains("${"))
            {
                ontologyEntryURI = LsidUtils.resolveLsidFromTemplate(simpleProp.getOntologyEntryURI(), getRootContext());
            }
            ontologyEntryURI = _projectPropertyURIs.getOrDefault(ontologyEntryURI, ontologyEntryURI);
            ObjectProperty objectProp = new ObjectProperty(parentLSID, getContainer(), ontologyEntryURI, value, propType, simpleProp.getName());
            setPropertyId(objectProp);

            if (checkForDuplicates && existingProps.containsKey(ontologyEntryURI))
            {
                ObjectProperty existingProp = existingProps.get(ontologyEntryURI);
                Object existingValue = existingProp.value();
                Object newValue = objectProp.value();
                if ((existingValue != null && !existingValue.equals(newValue)) || (existingValue == null && newValue != null) )
                {
                    throw new XarFormatException("Property: " + ontologyEntryURI + " of object " + parentLSID + " already exists with value " + existingProp);
                }
            }
            // Set the child properties to an empty map to prevent ExperimentService.savePropertyCollection from having to query to retrieve child props.
            objectProp.setChildProperties(Collections.emptyMap());
            result.put(ontologyEntryURI, objectProp);
        }

        for (PropertyObjectType xbPropObject : xbValues.getPropertyObjectArray())
        {
            PropertyObjectDeclarationType propObjDecl = xbPropObject.getPropertyObjectDeclaration();
            String ontologyEntryURI = trimString(propObjDecl.getOntologyEntryURI());
            if (ontologyEntryURI != null && ontologyEntryURI.contains("${"))
            {
                ontologyEntryURI = LsidUtils.resolveLsidFromTemplate(ontologyEntryURI, getRootContext());
            }
            ontologyEntryURI = _projectPropertyURIs.getOrDefault(ontologyEntryURI, ontologyEntryURI);
            if (checkForDuplicates && existingProps.containsKey(ontologyEntryURI))
            {
                throw new XarFormatException("Duplicate nested property for ParentURI " + parentLSID + ", OntologyEntryURI = " + propObjDecl.getOntologyEntryURI());
            }

            String uri = GUID.makeURN();
            ObjectProperty childProperty = new ObjectProperty(parentLSID, getContainer(), ontologyEntryURI, new IdentifiableBase(uri), propObjDecl.getName());
            setPropertyId(childProperty);
            childProperty.setChildProperties(readPropertyCollection(xbPropObject.getChildProperties(), uri, checkForDuplicates));
            result.put(ontologyEntryURI, childProperty);
        }

        return result;
    }


    @NotNull
    private Map<String, ObjectProperty> loadObjectProperties(PropertyCollectionType xbProps, String parentLSID, ObjectProperty additionalProperty) throws XarFormatException
    {
        Map<String, ObjectProperty> propsToInsert = new HashMap<>();
        if (xbProps != null)
        {
            propsToInsert.putAll(readPropertyCollection(xbProps, parentLSID, true));
        }
        if (additionalProperty != null)
        {
            propsToInsert.put(additionalProperty.getPropertyURI(), additionalProperty);
        }
        return propsToInsert;
    }


    private void savePropertyCollection(
        PropertyCollectionType xbProps,
        String parentLSID,
        String ownerLSID,
        ObjectProperty additionalProperty) throws SQLException, XarFormatException
    {
        Map<String, ObjectProperty> propsToInsert = loadObjectProperties(xbProps, parentLSID, additionalProperty);

        if (!propsToInsert.isEmpty())
        {
            ExperimentServiceImpl.get().savePropertyCollection(propsToInsert, ownerLSID, getContainer(), false);
        }
    }

    private void loadExtendedMaterialType(MaterialBaseType xbMaterial,
                                          String materialLSID,
                                          ExperimentRun run)
    {
        String cpasTypeName = xbMaterial.getCpasType();

        if (null != cpasTypeName)
        {
            MaterialType extMaterial = (MaterialType) xbMaterial.changeType(MaterialType.type);
            loadMaterialWildcardProperties(extMaterial, materialLSID, run);
        }
    }

    private void loadExtendedDataType(DataBaseType xbData,
                                      String dataLSID,
                                      ExperimentRun run)
    {
        String cpasTypeName = trimString(xbData.getCpasType());

        if (null != cpasTypeName)
        {
            // todo here's where we dynamically load a Data derived type
            DataType extData = (DataType) xbData.changeType(DataType.type);
            loadDataWildcardProperties(extData, dataLSID, run);
        }
    }

    /** Patterns for the parts of the existing and incoming LSIDs to ignore when comparing an assay design that was matched by name */
    private @Nullable Pair<Pattern, Pattern> getAssayLsidNameDiff(String existingLsid, String importLsid, boolean isProjectDesign)
    {
        if (isProjectDesign)
            return new Pair<>(FOLDER_LSID_PATTERN, FOLDER_LSID_PATTERN);

        for (String separator : List.of(".", ":"))
        {
            String folderSubstr = ".Folder-" + getContainer().getRowId() + separator;
            int existingStartInd = existingLsid.indexOf(folderSubstr);
            int incomingStartInd = importLsid.indexOf(folderSubstr);
            if (existingStartInd > -1 && incomingStartInd > -1)
                return new Pair<>(getSuffixPattern(existingLsid, existingStartInd), getSuffixPattern(importLsid, incomingStartInd));
        }
        return null;
    }

    private static Pattern getSuffixPattern(String lsid, int start)
    {
        return Pattern.compile(Pattern.quote(lsid.substring(start)));
    }

    /** True for an assay design and its ".Core" and ".Output" protocols, which share its LSID prefix but not its application type */
    private static boolean isAssayProtocolLsid(String lsid)
    {
        Protocol probe = new Protocol();
        probe.setLSID(lsid);
        probe.setApplicationType(ExpProtocol.ApplicationType.ExperimentRun.name());
        return AssayService.get().getProvider(new ExpProtocolImpl(probe)) != null;
    }

    private void loadProtocol(ProtocolBaseType p) throws ExperimentException, SQLException
    {
        String protocolLSID = LsidUtils.resolveLsidFromTemplate(p.getAbout(), getRootContext(), ExpProtocol.DEFAULT_CPAS_TYPE);
        ExpProtocolImpl existingProtocol = ExperimentServiceImpl.get().getExpProtocol(protocolLSID);

        // gpat assay support renaming, use name instead of lsid to find existing
        boolean useName = p.getAbout().contains(GPAT_ASSAY_PROTOCOL_LSID_SUB);
        if (useName)
            existingProtocol = ExperimentServiceImpl.get().getExpProtocol(getContainer(), p.getName());

        boolean isProjectDesign = false;
        if (existingProtocol == null && _typesProject != null && (useName || isAssayProtocolLsid(protocolLSID)))
        {
            existingProtocol = ExperimentServiceImpl.get().getExpProtocol(_typesProject, p.getName());
            isProjectDesign = existingProtocol != null;
        }

        Pair<Pattern, Pattern> ignoreNameDiff = null;
        if (existingProtocol != null && (useName || isProjectDesign))
            ignoreNameDiff = getAssayLsidNameDiff(existingProtocol.getLSID(), protocolLSID, isProjectDesign);

        Protocol xarProtocol = readProtocol(p);

        Protocol protocol;

        if (existingProtocol != null)
        {
            List<IdentifiableEntity.Difference> diffs = existingProtocol.getDataObject().diff(xarProtocol, ignoreNameDiff);
            
            if (diffs.size() == 1 && !xarProtocol.getContainer().equals(existingProtocol.getContainer()) &&
                (isProjectDesign || existingProtocol.getContainer().equals(ContainerManager.getSharedContainer())))
            {
                getLog().log(isProjectDesign ? Level.INFO : Level.DEBUG, "Reusing the protocol '{}' found in {}", existingProtocol.getName(), existingProtocol.getContainer().getPath());
            }
            else if (!diffs.isEmpty())
            {
                getLog().error("The protocol specified in the file with LSID '{}' has {} differences from the protocol that has already been loaded", protocolLSID, diffs.size());
                for (IdentifiableEntity.Difference diff : diffs)
                {
                    getLog().error(diff.toString());
                }
                throw new XarFormatException("Protocol with LSID '" + protocolLSID + "' does not match existing protocol");
            }
            protocol = existingProtocol.getDataObject();
            getLog().debug("Protocol with LSID '{}' matches a protocol with the same LSID that has already been loaded.", protocolLSID);
            if (useName || isProjectDesign)
                _loadedProtocols.put(protocolLSID, existingProtocol);
        }
        else
        {
            final String xarProtocolLSID = xarProtocol.getLSID();
            if (xarProtocolLSID.equals(ExperimentService.SAMPLE_DERIVATION_PROTOCOL_LSID) ||
                    xarProtocolLSID.equals(SAMPLE_ALIQUOT_PROTOCOL_LSID) ||
                    xarProtocolLSID.equals(STUDY_PUBLISH_PROTOCOL_LSID))
            {
                // derivation, aliquot, and publish protocols are created in the shared folder
                switch (xarProtocolLSID)
                {
                    case SAMPLE_DERIVATION_PROTOCOL_LSID -> ExperimentService.get().ensureSampleDerivationProtocol(getUser());
                    case SAMPLE_ALIQUOT_PROTOCOL_LSID -> ExperimentServiceImpl.get().ensureSampleAliquotProtocol(getUser());
                    case STUDY_PUBLISH_PROTOCOL_LSID -> StudyPublishService.get().ensureStudyPublishProtocol(getUser());
                }
                ExpProtocolImpl ensuredExpProtocol = ExperimentServiceImpl.get().getExpProtocol(protocolLSID);

                if (ensuredExpProtocol == null)
                    throw new XarFormatException("Protocol with LSID '" + protocolLSID + "' does not exist.");

                protocol = ensuredExpProtocol.getDataObject();
            }
            else
            {
                // Match the assay designer: design permission, plus platform developer for transform scripts
                if (AssayService.get().getProvider(new ExpProtocolImpl(xarProtocol)) != null &&
                        !getContainer().hasPermission(getUser(), DesignAssayPermission.class))
                    throw new XarFormatException("You must have permission to design assays to import the assay design with LSID '" + protocolLSID + "'.");
                if (hasTransformScript(xarProtocol) && !getContainer().hasPermission(getUser(), PlatformDeveloperPermission.class))
                    throw new XarFormatException("You must be a platform developer or site admin to import the protocol with LSID '" + protocolLSID + "' because it configures transform scripts.");
                protocol = ExperimentServiceImpl.get().saveProtocol(getUser(), xarProtocol);
            }

            getLog().debug("Finished loading Protocol with LSID '{}'", protocolLSID);
        }

        ExpProtocolImpl protocolImpl = new ExpProtocolImpl(protocol);

        _xarSource.addProtocol(protocolImpl);
        XarReaderRegistry.get().postProcessImportedProtocol(getContainer(), getUser(), protocolImpl, _job == null ? LOG : _job.getLogger());
    }

    private void loadActionSet(ProtocolActionSetType actionSet) throws XarFormatException
    {
        TableInfo tiAction = ExperimentServiceImpl.get().getTinfoProtocolAction();

        //Check that the parent is defined already
        String parentLSID = LsidUtils.resolveLsidFromTemplate(actionSet.getParentProtocolLSID(), getRootContext(), ExpProtocol.DEFAULT_CPAS_TYPE);
        ExpProtocol parentProtocol = _loadedProtocols.get(parentLSID);
        if (parentProtocol == null)
            parentProtocol = _xarSource.getProtocol(parentLSID, "Parent");

        ProtocolActionType[] xActions = actionSet.getProtocolActionArray();

        List<ProtocolAction> existingActions = ExperimentServiceImpl.get().getProtocolActions(parentProtocol.getRowId());
        boolean alreadyLoaded = !existingActions.isEmpty();
        if (alreadyLoaded && existingActions.size() != xActions.length)
        {
            throw new XarFormatException("Protocol actions for protocol " + parentLSID + " do not match those that have " +
                    "already been loaded. The existing protocol has " + existingActions.size() +
                    " actions but the file contains " + xActions.length + " actions.");
        }

        int priorSeq = -1;

        for (ProtocolActionType xAction : xActions)
        {
            String childLSID = LsidUtils.resolveLsidFromTemplate(xAction.getChildProtocolLSID(), getRootContext(), ExpProtocol.DEFAULT_CPAS_TYPE);

            int currentSeq = xAction.getActionSequence();
            if (currentSeq <= priorSeq)
            {
                throw new XarFormatException("Sequence number under parent protocol '" + parentLSID + "' not unique and ascending: " + currentSeq);
            }
            priorSeq = currentSeq;

            long parentProtocolRowId = parentProtocol.getRowId();
            ExpProtocol childProtocol = _loadedProtocols.get(childLSID);
            if (childProtocol == null)
                childProtocol = _xarSource.getProtocol(childLSID, "ActionSet child");
            long childProtocolRowId = childProtocol.getRowId();

            ProtocolAction action = null;
            // Look for an existing action that matches
            for (ProtocolAction existingAction : existingActions)
            {
                if (existingAction.getChildProtocolId() == childProtocolRowId &&
                    existingAction.getParentProtocolId() == parentProtocolRowId &&
                    existingAction.getSequence() == currentSeq)
                {
                    action = existingAction;
                }
            }

            if (action == null)
            {
                if (alreadyLoaded)
                {
                    throw new XarFormatException("Protocol actions for protocol " + parentLSID + " do not match the ones " +
                            "that have already been loaded - no match found for action defined in file with child protocol " +
                            childLSID + " and action sequence " + currentSeq);
                }
                action = new ProtocolAction();
                action.setParentProtocolId(parentProtocolRowId);
                action.setChildProtocolId(childProtocolRowId);
                action.setSequence(currentSeq);
                action = Table.insert(getUser(), tiAction, action);
            }

            long actionRowId = action.getRowId();

            ProtocolActionType.PredecessorAction[] predecessors = xAction.getPredecessorActionArray();
            if (predecessors == null)
            {
                predecessors = new ProtocolActionType.PredecessorAction[0];
            }
            List<ProtocolActionPredecessor> existingPredecessors = ExperimentServiceImpl.get().getProtocolActionPredecessors(parentProtocol.getLSID(), childProtocol.getLSID());

            if (alreadyLoaded && predecessors.length != existingPredecessors.size())
            {
                throw new XarFormatException("Predecessors for child protocol " + childLSID + " do not match those " +
                        "that have already been loaded. The existing protocol has " + existingPredecessors.size() +
                        " predecessors but the file contains " + predecessors.length + " predecessors.");
            }

            for (ProtocolActionType.PredecessorAction xPredecessor : predecessors)
            {
                int predecessorActionSequence = xPredecessor.getActionSequenceRef();
                ProtocolActionStepDetail predecessorRow = ExperimentServiceImpl.get().getProtocolActionStepDetail(parentProtocol.getLSID(), predecessorActionSequence);
                if (predecessorRow == null)
                {
                    throw new XarFormatException("Protocol Not Found for Action Sequence =" + predecessorActionSequence + " in parent protocol " + parentLSID);
                }
                int predecessorRowId = predecessorRow.getActionId();

                ProtocolActionPredecessor predecessor = null;
                for (ProtocolActionPredecessor existingPredecessor : existingPredecessors)
                {
                    if (predecessorActionSequence == existingPredecessor.getPredecessorSequence())
                    {
                        predecessor = existingPredecessor;
                    }
                }

                if (predecessor == null)
                {
                    if (alreadyLoaded)
                    {
                        throw new XarFormatException("Predecessors for child protocol " + childLSID + " do not match the ones " +
                                "that have already been loaded - no match found for predecessor defined in file with predecessor " +
                                "sequence " + predecessorActionSequence);
                    }

                    ExperimentServiceImpl.get().insertProtocolPredecessor(getUser(), actionRowId, predecessorRowId);
                }
            }
        }
    }

    private String trimString(String s)
    {
        return s == null ? null : s.trim();
    }

    private static boolean hasTransformScript(Protocol protocol)
    {
        String suffix = "#" + AbstractAssayProvider.TRANSFORM_SCRIPT_PROPERTY_NAME;
        return protocol.retrieveObjectProperties().entrySet().stream()
                .anyMatch(e -> e.getKey().endsWith(suffix) && StringUtils.isNotBlank(e.getValue().getStringValue()));
    }

    private Protocol readProtocol(ProtocolBaseType p) throws XarFormatException, SQLException
    {
        Protocol protocol = new Protocol();
        protocol.setLSID(LsidUtils.resolveLsidFromTemplate(p.getAbout(), getRootContext(), ExpProtocol.DEFAULT_CPAS_TYPE));
        protocol.setName(trimString(p.getName()));
        protocol.setProtocolDescription(trimString(p.getProtocolDescription()));
        String applicationType = trimString(p.getApplicationType());
        if (applicationType == null)
            applicationType = ExpProtocolApplication.DEFAULT_CPAS_TYPE;
        protocol.setApplicationType(applicationType);

        if ((!p.isSetMaxInputMaterialPerInstance()) || p.isNilMaxInputMaterialPerInstance())
            protocol.setMaxInputMaterialPerInstance(null);
        else
            protocol.setMaxInputMaterialPerInstance(p.getMaxInputMaterialPerInstance());

        if ((!p.isSetMaxInputDataPerInstance()) || p.isNilMaxInputDataPerInstance())
            protocol.setMaxInputDataPerInstance(null);
        else
            protocol.setMaxInputDataPerInstance(p.getMaxInputDataPerInstance());

        if ((!p.isSetOutputMaterialPerInstance()) || p.isNilOutputMaterialPerInstance())
            protocol.setOutputMaterialPerInstance(null);
        else
            protocol.setOutputMaterialPerInstance(p.getOutputMaterialPerInstance());

        if ((!p.isSetOutputDataPerInstance()) || p.isNilOutputDataPerInstance())
            protocol.setOutputDataPerInstance(null);
        else
            protocol.setOutputDataPerInstance(p.getOutputDataPerInstance());

        String materialType = trimString(p.getOutputMaterialType());
        protocol.setOutputMaterialType(materialType == null ? ExpMaterial.DEFAULT_CPAS_TYPE : materialType);
        String dataType = trimString(p.getOutputDataType());
        protocol.setOutputDataType(dataType == null ? "Data" : dataType);

        List<ExpProtocolInput> protocolInputs = new ArrayList<>(10);
        if (p.isSetInputs())
        {
            ProtocolBaseType.Inputs inputs = p.getInputs();
            protocolInputs.addAll(loadMaterialProtocolInputs(inputs.getMaterialInputArray(), true));
            protocolInputs.addAll(loadDataProtocolInputs(inputs.getDataInputArray(), true));
        }
        if (p.isSetOutputs())
        {
            ProtocolBaseType.Outputs outputs = p.getOutputs();
            protocolInputs.addAll(loadMaterialProtocolInputs(outputs.getMaterialOutputArray(), false));
            protocolInputs.addAll(loadDataProtocolInputs(outputs.getDataOutputArray(), false));
        }
        protocol.storeProtocolInputs(protocolInputs);

        protocol.setInstrument(trimString(p.getInstrument()));
        protocol.setSoftware(trimString(p.getSoftware()));
        if (null != p.getContact())
            protocol.setContactId(p.getContact().getContactId());

        if (null != p.getStatus())
            protocol.setStatus(ExpProtocol.Status.valueOf(p.getStatus()));
        else if (ExpRun.DEFAULT_CPAS_TYPE.equals(applicationType))
            protocol.setStatus(ExpProtocol.Status.Active);

        protocol.setContainer(getContainer());

        // Protocol parameters
        List<ProtocolParameter> params = Collections.emptyList();
        SimpleValueCollectionType xbParams = p.getParameterDeclarations();
        if (null != xbParams)
        {
            params = readProtocolParameters(xbParams);
        }
        protocol.storeProtocolParameters(params);

        Map<String, ObjectProperty> properties = new HashMap<>();

        // Protocol properties
        PropertyCollectionType xbProps = p.getProperties();
        if (null != xbProps)
        {
            // now save the properties
            properties = readPropertyCollection(xbProps, protocol.getLSID(), false);
        }

        if (p.getContact() != null)
        {
            ObjectProperty contactProperty = readContact(p.getContact(), protocol.getLSID());
            if (contactProperty != null)
            {
                properties.put(contactProperty.getPropertyURI(), contactProperty);
            }
        }
        protocol.storeObjectProperties(properties);

        return protocol;
    }

    private List<ExpProtocolInput> loadMaterialProtocolInputs(MaterialProtocolInputType[] inputs, boolean input) throws SQLException, XarFormatException
    {
        if (inputs == null || inputs.length == 0)
            return Collections.emptyList();

        List<ExpProtocolInput> protocolInputs = new ArrayList<>(inputs.length);
        for (MaterialProtocolInputType pi : inputs)
        {
            ExpMaterialProtocolInput protocolInput = loadMaterialProtocolInput(pi, input);
            protocolInputs.add(protocolInput);
        }

        return protocolInputs;
    }

    private List<ExpProtocolInput> loadDataProtocolInputs(DataProtocolInputType[] inputs, boolean input) throws XarFormatException, SQLException
    {
        if (inputs == null || inputs.length == 0)
            return Collections.emptyList();

        List<ExpProtocolInput> protocolInputs = new ArrayList<>(inputs.length);
        for (DataProtocolInputType pi : inputs)
        {
            ExpDataProtocolInput protocolInput = loadDataProtocolInput(pi, input);
            protocolInputs.add(protocolInput);
        }

        return protocolInputs;
    }

    private ExpDataProtocolInput loadDataProtocolInput(DataProtocolInputType pi, boolean input) throws SQLException, XarFormatException
    {
        String name = pi.getName();
        String dataClassName = pi.getDataClass();
        ExpDataClass dc = null;
        if (dataClassName != null)
        {
            dc = ExperimentService.get().getDataClass(getContainer(), dataClassName, true);
            if (dc == null)
                logErrorAndThrow("DataClass '" + dataClassName + "' not found for protocol input '" + name + "'");
        }

        ExpProtocolInputCriteria criteria = null;
        if (pi.isSetCriteria())
        {
            String criteriaType = pi.getCriteria().getType();
            String criteriaConfig = pi.getCriteria().getStringValue();
            criteria = ExperimentServiceImpl.get().createProtocolInputCriteria(criteriaType, criteriaConfig);
        }

        int minOccurs = 1;
        if (pi.isSetMinOccurs())
            minOccurs = pi.getMinOccurs();

        Integer maxOccurs = null;
        if (pi.isSetMinOccurs())
            maxOccurs = pi.getMaxOccurs();

        ExpDataProtocolInput protocolInput = ExperimentServiceImpl.get().createDataProtocolInput(getContainer(), name, 0, input, dc, criteria, minOccurs, maxOccurs);

        savePropertyCollection(pi.getProperties(), protocolInput.getLSID(), protocolInput.getLSID(), null);

        return protocolInput;
    }

    private ExpMaterialProtocolInput loadMaterialProtocolInput(MaterialProtocolInputType pi, boolean input) throws SQLException, XarFormatException
    {
        String name = pi.getName();
        String sampleTypeName = pi.getSampleSet();
        ExpSampleType sampleType = null;
        if (sampleTypeName != null)
        {
            sampleType = SampleTypeService.get().getSampleType(getContainer(), sampleTypeName, true);
            if (sampleType == null)
                logErrorAndThrow("SampleSet '" + sampleTypeName + "' not found for protocol input '" + name + "'");
        }

        ExpProtocolInputCriteria criteria = null;
        if (pi.isSetCriteria())
        {
            String criteriaType = pi.getCriteria().getType();
            String criteriaConfig = pi.getCriteria().getStringValue();
            criteria = ExperimentServiceImpl.get().createProtocolInputCriteria(criteriaType, criteriaConfig);
        }

        int minOccurs = 1;
        if (pi.isSetMinOccurs())
            minOccurs = pi.getMinOccurs();

        Integer maxOccurs = null;
        if (pi.isSetMinOccurs())
            maxOccurs = pi.getMaxOccurs();

        ExpMaterialProtocolInput protocolInput = ExperimentServiceImpl.get().createMaterialProtocolInput(getContainer(), name, 0, input, sampleType, criteria, minOccurs, maxOccurs);

        savePropertyCollection(pi.getProperties(), protocolInput.getLSID(), protocolInput.getLSID(), null);

        return protocolInput;
    }

    private Map<String, Object> getSimplePropertiesMap(PropertyCollectionType xbProps) throws XarFormatException
    {
        Map<String, Object> mSimpleProperties = new HashMap<>();
        SimpleValueType[] aSVals = xbProps.getSimpleValArray();
        for (SimpleValueType sVal : aSVals)
        {
            String key = sVal.getOntologyEntryURI();
            Object val;
            SimpleTypeNames.Enum valType = sVal.getValueType();
            try
            {
                val = switch (valType.intValue())
                        {
                            case (SimpleTypeNames.INT_INTEGER) -> Integer.valueOf(sVal.getStringValue());
                            case (SimpleTypeNames.INT_DOUBLE) -> Double.valueOf(sVal.getStringValue());
                            case (SimpleTypeNames.INT_DATE_TIME) -> new Date(DateUtil.parseDateTime(getContainer(), sVal.getStringValue()));
                            default -> sVal.getStringValue();
                        };
            }
            catch (ConversionException e)
            {
                val = sVal.getStringValue();
                logErrorAndThrow("Failed to parse value " + val
                        + ":   Declared as type " + valType + " ; returned as string instead", e);
            }
            mSimpleProperties.put(key, val);
        }

        return mSimpleProperties;
    }

    private void loadMaterialWildcardProperties(MaterialType xbOriginal,
                                                String parentLSID,
                                                ExperimentRun run)
    {
        PropertyCollectionType xbProps = xbOriginal.getProperties();
        if (null == xbProps)
            xbProps = xbOriginal.addNewProperties();
        loadWildcardProperties(xbOriginal, parentLSID, run);
        xbOriginal.setProperties(xbProps);
    }

    private void loadDataWildcardProperties(DataType xbOriginal,
                                            String parentLSID,
                                            ExperimentRun run)
    {
        PropertyCollectionType xbProps = xbOriginal.getProperties();
        if (null == xbProps)
            xbProps = xbOriginal.addNewProperties();
        loadWildcardProperties(xbOriginal, parentLSID, run);
        xbOriginal.setProperties(xbProps);
    }

    private void loadWildcardProperties(XmlObject xObj,
                                        String parentLSID,
                                        ExperimentRun run)
    {
        XmlObject xElem;
        String key = null;

        XmlCursor c = xObj.newCursor();
        XmlCursor cTest;
        Map<String, String> m = new HashMap<>();
        c.getAllNamespaces(m);
        String nsObject = c.getName().getNamespaceURI();

        c.selectPath("./*");

        while (c.hasNextSelection())
        {
            try
            {
                c.toNextSelection();
                String nsChild = c.getName().getNamespaceURI();

                // skip elements in the object's own namespace
                if (nsChild.equals(nsObject))
                    continue;

                key = c.getName().getLocalPart();
                xElem = c.getObject();
                cTest = c.newCursor();
                String stringValue = null;
                String propertyURI = nsChild + "." + key;

                PropertyType propertyType = PropertyType.XML_TEXT;
                if (!xElem.isNil())
                {
                    stringValue = c.xmlText();

                    // clone the cursor and check for complex elements
                    // if none, also load value as string for usability.
                    if (!cTest.toFirstChild() && !cTest.toFirstAttribute())
                    {
                        propertyType = PropertyType.STRING;
                        stringValue = trimString(c.getTextValue());
                    }
                }

                OntologyManager.insertProperties(getContainer(), getUser(), run.getLSID(), new ObjectProperty(parentLSID, getContainer(), propertyURI, stringValue, propertyType));
            }
            catch (Exception e)
            {
                getLog().debug("Skipped element {} exception {}", key, e.getMessage(), e);
            }

        }
        c.dispose();
    }

    private static class DeferredDataLoad
    {
        private final ExpData _data;
        private final ExpRun _run;

        public DeferredDataLoad(ExpData data, ExpRun run)
        {
            _data = data;
            _run = run;
        }

        public ExpData getData()
        {
            return _data;
        }

        public ExpRun getRun()
        {
            return _run;
        }
    }

    public static class TestCase extends Assert
    {
        private static final String PROTOCOL_NAME = "XarReaderTestRunProtocol";
        private static final String STEP_NAME = "XarReaderTestStep";

        private static Container getParent()
        {
            return ContainerManager.getChild(JunitUtil.getTestContainer(), TestCase.class.getName());
        }

        @BeforeClass
        public static void setUp()
        {
            cleanUp();
            ContainerManager.createContainer(JunitUtil.getTestContainer(), TestCase.class.getName(), TestContext.get().getUser());
        }

        @AfterClass
        public static void cleanUp()
        {
            Container parent = getParent();
            if (parent != null)
                ContainerManager.deleteAll(parent, TestContext.get().getUser());
        }

        private record Case(String name, boolean seedWithRun, boolean expectReplaced) {}

        // Re-importing action sets replaces a parent protocol only when nothing uses it: a run (run protocol) or a protocol application (step)
        @Test
        public void testReimportReplacesOnlyUnusedProtocols() throws Exception
        {
            User user = TestContext.get().getUser();
            for (Case tc : List.of(new Case("unused", false, true), new Case("usedByRun", true, false)))
            {
                Container c = ContainerManager.createContainer(getParent(), tc.name(), user);
                importXar(c, xar(tc.seedWithRun()));
                long runProtocolBefore = getProtocol(c, PROTOCOL_NAME).getRowId();
                long stepBefore = getProtocol(c, STEP_NAME).getRowId();

                importXar(c, xar(false));

                assertEquals(tc.name(), tc.expectReplaced(), runProtocolBefore != getProtocol(c, PROTOCOL_NAME).getRowId());
                assertEquals(tc.name() + " step", tc.expectReplaced(), stepBefore != getProtocol(c, STEP_NAME).getRowId());
                assertEquals(tc.name(), tc.seedWithRun() ? 1 : 0, ExperimentService.get().getExpRuns(c, null, null).size());
            }
        }

        // Creating an assay design via XAR requires DesignAssayPermission; plain protocols need only Insert
        @Test
        public void testAssayProtocolImportRequiresDesignPermission() throws Exception
        {
            User admin = TestContext.get().getUser();
            Role designer = RoleManager.getRole("org.labkey.assay.security.AssayDesignerRole");
            assertNotNull("AssayDesignerRole not registered", designer);
            User editor = new LimitedUser(admin, EditorRole.class);
            User editorDesigner = new LimitedUser(admin, EditorRole.class, designer.getClass());

            Container c = ContainerManager.createContainer(getParent(), "assayPermission", admin);
            try
            {
                importXar(c, assayXar(), editor);
                fail("Editor should not be able to import an assay design");
            }
            catch (XarFormatException expected)
            {
                assertTrue(expected.getMessage(), expected.getMessage().contains("permission to design assays"));
            }
            assertTrue(ExperimentService.get().getExpProtocols(c).stream().noneMatch(p -> ASSAY_NAME.equals(p.getName())));

            try
            {
                importXar(c, assayXar(true), editorDesigner);
                fail("Non-developer should not be able to import an assay design with transform scripts");
            }
            catch (XarFormatException expected)
            {
                assertTrue(expected.getMessage(), expected.getMessage().contains("platform developer"));
            }

            importXar(c, assayXar(), editorDesigner);
            getProtocol(c, ASSAY_NAME);

            String orphan = assayXar(true).replace("GeneralAssayProtocol", "NoSuchAssayProtocol").replace(ASSAY_NAME, "XarReaderTestOrphan");
            try
            {
                importXar(c, orphan, editor);
                fail("Script on an unresolved assay protocol should need platform developer");
            }
            catch (XarFormatException expected)
            {
                assertTrue(expected.getMessage(), expected.getMessage().contains("platform developer"));
            }

            Container plain = ContainerManager.createContainer(getParent(), "plainProtocol", admin);
            importXar(plain, xar(false), editor);
            getProtocol(plain, PROTOCOL_NAME);
        }

        private static final String ASSAY_NAME = "XarReaderTestAssay";

        private static String assayXar()
        {
            return assayXar(false);
        }

        private static String assayXar(boolean withScript)
        {
            String script = !withScript ? "" : """
                            <exp:Properties>
                                <exp:SimpleVal Name="TransformScript" OntologyEntryURI="urn:lsid:${LSIDAuthority}:GeneralAssayProtocol.Folder-${Container.RowId}:%1$s#TransformScript" ValueType="String">/tmp/transform.R</exp:SimpleVal>
                            </exp:Properties>
                """.formatted(ASSAY_NAME);
            return """
                <exp:ExperimentArchive xmlns:exp="http://cpas.fhcrc.org/exp/xml" xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                    <exp:ProtocolDefinitions>
                        <exp:Protocol rdf:about="urn:lsid:${LSIDAuthority}:GeneralAssayProtocol.Folder-${Container.RowId}:%1$s">
                            <exp:Name>%1$s</exp:Name>
                            <exp:ApplicationType>ExperimentRun</exp:ApplicationType>
                            <exp:MaxInputMaterialPerInstance>1</exp:MaxInputMaterialPerInstance>
                            <exp:MaxInputDataPerInstance>1</exp:MaxInputDataPerInstance>
                            <exp:OutputMaterialType>Material</exp:OutputMaterialType>
                            <exp:OutputDataType>Data</exp:OutputDataType>
                %2$s
                        </exp:Protocol>
                    </exp:ProtocolDefinitions>
                </exp:ExperimentArchive>
                """.formatted(ASSAY_NAME, script);
        }

        private static ExpProtocol getProtocol(Container c, String name)
        {
            return ExperimentService.get().getExpProtocols(c).stream()
                    .filter(p -> name.equals(p.getName()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("No " + name + " in " + c.getPath()));
        }

        private static void importXar(Container c, String xml) throws ExperimentException
        {
            importXar(c, xml, TestContext.get().getUser());
        }

        private static void importXar(Container c, String xml, User user) throws ExperimentException
        {
            XarSource source = new XarSource(TestCase.class.getName(), c, user, null)
            {
                @Override
                public ExperimentArchiveDocument getDocument() throws XmlException
                {
                    return ExperimentArchiveDocument.Factory.parse(xml, XmlBeansUtil.getDefaultParseOptions());
                }

                @Override
                public Path getRootPath()
                {
                    return Objects.requireNonNull(PipelineService.get().findPipelineRoot(c)).getRootFileLike().toNioPathForRead();
                }

                @Override
                public boolean shouldIgnoreDataFiles()
                {
                    return true;
                }

                @Override
                protected String canonicalizeDataFileURL(String dataFileURL)
                {
                    return dataFileURL;
                }

                @Override
                public FileLike getLogFilePath()
                {
                    throw new UnsupportedOperationException();
                }
            };
            new XarReader(source, null).parseAndLoad();
        }

        private static String xar(boolean withRun)
        {
            String run = !withRun ? "" : """
                <exp:StartingInputDefinitions>
                    <exp:Material rdf:about="${FolderLSIDBase}:XarReaderTestInput">
                        <exp:Name>XarReaderTestInput</exp:Name>
                    </exp:Material>
                </exp:StartingInputDefinitions>
                <exp:ExperimentRuns>
                    <exp:ExperimentRun rdf:about="${FolderLSIDBase}:XarReaderTestRun">
                        <exp:Name>XarReaderTestRun</exp:Name>
                        <exp:ProtocolLSID>${FolderLSIDBase}:%1$s</exp:ProtocolLSID>
                        <exp:ExperimentLog>
                            <exp:ExperimentLogEntry ActionSequenceRef="1"/>
                            <exp:ExperimentLogEntry ActionSequenceRef="10"/>
                            <exp:ExperimentLogEntry ActionSequenceRef="20"/>
                        </exp:ExperimentLog>
                        <exp:ProtocolApplications/>
                    </exp:ExperimentRun>
                </exp:ExperimentRuns>
                """.formatted(PROTOCOL_NAME);
            return """
                <exp:ExperimentArchive xmlns:exp="http://cpas.fhcrc.org/exp/xml" xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
                    <exp:ProtocolDefinitions>
                        <exp:Protocol rdf:about="${FolderLSIDBase}:%1$s">
                            <exp:Name>%1$s</exp:Name>
                            <exp:ApplicationType>ExperimentRun</exp:ApplicationType>
                            <exp:MaxInputMaterialPerInstance xsi:nil="true"/>
                            <exp:MaxInputDataPerInstance xsi:nil="true"/>
                            <exp:OutputMaterialPerInstance xsi:nil="true"/>
                            <exp:OutputDataPerInstance xsi:nil="true"/>
                            <exp:ParameterDeclarations>
                                <exp:SimpleVal Name="ApplicationLSIDTemplate" OntologyEntryURI="terms.fhcrc.org#XarTemplate.ApplicationLSID" ValueType="String">${RunLSIDBase}:DoRun</exp:SimpleVal>
                                <exp:SimpleVal Name="ApplicationNameTemplate" OntologyEntryURI="terms.fhcrc.org#XarTemplate.ApplicationName" ValueType="String">Run</exp:SimpleVal>
                            </exp:ParameterDeclarations>
                        </exp:Protocol>
                        <exp:Protocol rdf:about="${FolderLSIDBase}:%2$s">
                            <exp:Name>%2$s</exp:Name>
                            <exp:ApplicationType>ProtocolApplication</exp:ApplicationType>
                            <exp:MaxInputMaterialPerInstance>1</exp:MaxInputMaterialPerInstance>
                            <exp:MaxInputDataPerInstance>0</exp:MaxInputDataPerInstance>
                            <exp:OutputMaterialPerInstance>1</exp:OutputMaterialPerInstance>
                            <exp:OutputDataPerInstance>0</exp:OutputDataPerInstance>
                            <exp:ParameterDeclarations>
                                <exp:SimpleVal Name="ApplicationLSIDTemplate" OntologyEntryURI="terms.fhcrc.org#XarTemplate.ApplicationLSID" ValueType="String">${RunLSIDBase}:DoStep</exp:SimpleVal>
                                <exp:SimpleVal Name="ApplicationNameTemplate" OntologyEntryURI="terms.fhcrc.org#XarTemplate.ApplicationName" ValueType="String">Step</exp:SimpleVal>
                                <exp:SimpleVal Name="OutputMaterialLSIDTemplate" OntologyEntryURI="terms.fhcrc.org#XarTemplate.OutputMaterialLSID" ValueType="String">${RunLSIDBase}:StepOutput</exp:SimpleVal>
                                <exp:SimpleVal Name="OutputMaterialNameTemplate" OntologyEntryURI="terms.fhcrc.org#XarTemplate.OutputMaterialName" ValueType="String">Step output</exp:SimpleVal>
                            </exp:ParameterDeclarations>
                        </exp:Protocol>
                        <exp:Protocol rdf:about="${FolderLSIDBase}:XarReaderTestOutput">
                            <exp:Name>XarReaderTestOutput</exp:Name>
                            <exp:ApplicationType>ExperimentRunOutput</exp:ApplicationType>
                            <exp:MaxInputMaterialPerInstance xsi:nil="true"/>
                            <exp:MaxInputDataPerInstance xsi:nil="true"/>
                            <exp:OutputMaterialPerInstance>0</exp:OutputMaterialPerInstance>
                            <exp:OutputDataPerInstance>0</exp:OutputDataPerInstance>
                            <exp:ParameterDeclarations>
                                <exp:SimpleVal Name="ApplicationLSIDTemplate" OntologyEntryURI="terms.fhcrc.org#XarTemplate.ApplicationLSID" ValueType="String">${RunLSIDBase}:DoOutput</exp:SimpleVal>
                                <exp:SimpleVal Name="ApplicationNameTemplate" OntologyEntryURI="terms.fhcrc.org#XarTemplate.ApplicationName" ValueType="String">Output</exp:SimpleVal>
                            </exp:ParameterDeclarations>
                        </exp:Protocol>
                    </exp:ProtocolDefinitions>
                    <exp:ProtocolActionDefinitions>
                        <exp:ProtocolActionSet ParentProtocolLSID="${FolderLSIDBase}:%1$s">
                            <exp:ProtocolAction ChildProtocolLSID="${FolderLSIDBase}:%1$s" ActionSequence="1">
                                <exp:PredecessorAction ActionSequenceRef="1"/>
                            </exp:ProtocolAction>
                            <exp:ProtocolAction ChildProtocolLSID="${FolderLSIDBase}:%2$s" ActionSequence="10">
                                <exp:PredecessorAction ActionSequenceRef="1"/>
                            </exp:ProtocolAction>
                            <exp:ProtocolAction ChildProtocolLSID="${FolderLSIDBase}:XarReaderTestOutput" ActionSequence="20">
                                <exp:PredecessorAction ActionSequenceRef="10"/>
                            </exp:ProtocolAction>
                        </exp:ProtocolActionSet>
                        <exp:ProtocolActionSet ParentProtocolLSID="${FolderLSIDBase}:%2$s">
                            <exp:ProtocolAction ChildProtocolLSID="${FolderLSIDBase}:%2$s" ActionSequence="1">
                                <exp:PredecessorAction ActionSequenceRef="1"/>
                            </exp:ProtocolAction>
                        </exp:ProtocolActionSet>
                    </exp:ProtocolActionDefinitions>
                """.formatted(PROTOCOL_NAME, STEP_NAME) + run + "</exp:ExperimentArchive>";
        }
    }
}
