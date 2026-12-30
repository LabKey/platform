/*
 * Copyright (c) 2026 LabKey Corporation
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

import org.apache.logging.log4j.Logger;
import org.fhcrc.cpas.exp.xml.DataBaseType;
import org.fhcrc.cpas.exp.xml.DataClassType;
import org.fhcrc.cpas.exp.xml.DomainDescriptorType;
import org.fhcrc.cpas.exp.xml.ExperimentArchiveType;
import org.fhcrc.cpas.exp.xml.ExperimentRunType;
import org.fhcrc.cpas.exp.xml.ExperimentType;
import org.fhcrc.cpas.exp.xml.InputOutputRefsType;
import org.fhcrc.cpas.exp.xml.MaterialBaseType;
import org.fhcrc.cpas.exp.xml.ProtocolActionSetType;
import org.fhcrc.cpas.exp.xml.ProtocolApplicationBaseType;
import org.fhcrc.cpas.exp.xml.SampleSetType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.labkey.api.data.Container;
import org.labkey.api.exp.XarContext;
import org.labkey.api.exp.XarFormatException;
import org.labkey.api.exp.XarSource;
import org.labkey.api.exp.api.ExpData;
import org.labkey.api.exp.api.ExpDataClass;
import org.labkey.api.exp.api.ExpMaterial;
import org.labkey.api.exp.api.ExpObject;
import org.labkey.api.exp.api.ExpProtocol;
import org.labkey.api.exp.api.ExpSampleType;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.exp.api.SampleTypeService;
import org.labkey.api.exp.xar.LsidUtils;
import org.labkey.api.security.User;
import org.labkey.api.security.permissions.Permission;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.security.permissions.UpdatePermission;
import org.labkey.api.util.StringUtilsLabKey;
import org.labkey.experiment.api.ExpDataImpl;
import org.labkey.experiment.api.ExpMaterialImpl;
import org.labkey.experiment.api.ExperimentServiceImpl;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiFunction;

/**
 * GH Issue 1754: selects the runs of an archive whose samples and sources all exist already, in any folder, so that
 * {@link XarReader} can load their lineage without creating types or placeholder samples and sources.
 * Samples and sources resolve by type and name: the archive's LSIDs are relative to the importing folder, even for
 * those that belong to another folder.
 */
class ExistingLineageLinker
{
    private static final int MAX_LOGGED_NAMES = 10;

    private final ExperimentArchiveType _archive;
    private final XarSource _xarSource;
    private final XarContext _rootContext;
    private final User _user;
    private final Container _container;
    private final Logger _log;

    // Keyed by the LSID in the archive, after resolving its substitutions. Null if missing.
    private final Map<String, ExpSampleType> _sampleTypes = new LinkedHashMap<>();
    private final Map<String, ExpDataClass> _dataClasses = new LinkedHashMap<>();
    private final Map<String, String> _missingTypeNames = new HashMap<>();
    // A type's domain has the same LSID as the type. Not resolved.
    private final Set<String> _typeDomainUris = new HashSet<>();

    // Keyed by the LSID in the archive, as is
    private final Map<String, MaterialBaseType> _xmlSamples = new HashMap<>();
    private final Map<String, DataBaseType> _xmlSources = new HashMap<>();
    private final Map<String, ExpMaterialImpl> _samples = new HashMap<>();
    private final Map<String, ExpDataImpl> _sources = new HashMap<>();

    private final List<ExperimentRunType> _runs = new ArrayList<>();
    private final Set<String> _runInputs = new HashSet<>();
    private final Set<String> _incompleteTypeLsids = new HashSet<>();

    // Why runs were skipped
    private final Map<String, Integer> _runsByMissingType = new TreeMap<>();
    private final Set<String> _notFound = new LinkedHashSet<>();
    private final Set<String> _locked = new LinkedHashSet<>();
    private final Set<String> _withoutLineage = new LinkedHashSet<>();
    private final Set<String> _skippedAssayRuns = new LinkedHashSet<>();
    private int _notFoundRuns = 0;
    private int _lockedRuns = 0;
    private int _partialRuns = 0;

    ExistingLineageLinker(ExperimentArchiveType archive, XarSource xarSource, XarContext rootContext, User user, Container container, Logger log)
    {
        _archive = archive;
        _xarSource = xarSource;
        _rootContext = rootContext;
        _user = user;
        _container = container;
        _log = log;
    }

    void link() throws XarFormatException
    {
        linkTypes();
        indexSamplesAndSources();

        if (_archive.getExperimentRuns() != null)
        {
            for (ExperimentRunType run : _archive.getExperimentRuns().getExperimentRunArray())
                linkRun(run);
        }
        logSkippedRuns();
    }

    private void linkTypes() throws XarFormatException
    {
        if (_archive.getSampleSets() != null)
        {
            for (SampleSetType xType : _archive.getSampleSets().getSampleSetArray())
            {
                _typeDomainUris.add(xType.getAbout());
                String lsid = resolveTypeLsid(xType.getAbout());
                ExpSampleType type = findType(xType.getName(), SampleTypeService.get()::getSampleType);
                _sampleTypes.put(lsid, type);
                if (type == null)
                    _missingTypeNames.put(lsid, xType.getName());
                else
                    _xarSource.addSampleType(lsid, type);
            }
        }
        if (_archive.getDataClasses() != null)
        {
            for (DataClassType xType : _archive.getDataClasses().getDataClassArray())
            {
                _typeDomainUris.add(xType.getAbout());
                String lsid = resolveTypeLsid(xType.getAbout());
                ExpDataClass type = findType(xType.getName(), ExperimentService.get()::getDataClass);
                _dataClasses.put(lsid, type);
                if (type == null)
                    _missingTypeNames.put(lsid, xType.getName());
                else
                    _xarSource.addDataClass(lsid, type);
            }
        }
    }

    /** Looks in the folder, then its project, then /Shared */
    private <T extends ExpObject> @Nullable T findType(String name, BiFunction<Container, String, T> finder)
    {
        for (Container c : ExperimentServiceImpl.get().createContainerList(_container, true))
        {
            T type = c.hasPermission(_user, ReadPermission.class) ? finder.apply(c, name) : null;
            if (type != null)
                return type;
        }
        return null;
    }

    private String resolveTypeLsid(String lsid) throws XarFormatException
    {
        return lsid.contains("${") ? LsidUtils.resolveLsidFromTemplate(lsid, _rootContext, "SampleSet") : lsid;
    }

    /** A run refers to its inputs by LSID only. Each is defined as a starting input, or as an output of another run. */
    private void indexSamplesAndSources() throws XarFormatException
    {
        if (_archive.getStartingInputDefinitions() != null)
        {
            for (MaterialBaseType material : _archive.getStartingInputDefinitions().getMaterialArray())
                _xmlSamples.put(material.getAbout(), material);
            for (DataBaseType data : _archive.getStartingInputDefinitions().getDataArray())
                indexSource(data);
        }
        if (_archive.getExperimentRuns() != null)
        {
            for (ExperimentRunType run : _archive.getExperimentRuns().getExperimentRunArray())
            {
                for (ProtocolApplicationBaseType app : getProtocolApplications(run))
                {
                    for (MaterialBaseType material : app.getOutputMaterials().getMaterialArray())
                        _xmlSamples.put(material.getAbout(), material);
                    for (DataBaseType data : app.getOutputDataObjects().getDataArray())
                        indexSource(data);
                }
            }
        }
    }

    // Plain data files aren't in a data class, so they load as usual
    private void indexSource(DataBaseType data) throws XarFormatException
    {
        if (data.getCpasType() != null && _dataClasses.containsKey(resolveTypeLsid(data.getCpasType())))
            _xmlSources.put(data.getAbout(), data);
    }

    private static ProtocolApplicationBaseType[] getProtocolApplications(ExperimentRunType run)
    {
        return run.getProtocolApplications() == null ? new ProtocolApplicationBaseType[0] : run.getProtocolApplications().getProtocolApplicationArray();
    }

    private void linkRun(ExperimentRunType run) throws XarFormatException
    {
        Set<String> sampleOutputs = new LinkedHashSet<>();
        Set<String> sourceOutputs = new LinkedHashSet<>();
        Set<String> inputs = new LinkedHashSet<>();
        for (ProtocolApplicationBaseType app : getProtocolApplications(run))
        {
            for (MaterialBaseType material : app.getOutputMaterials().getMaterialArray())
                sampleOutputs.add(material.getAbout());
            for (DataBaseType data : app.getOutputDataObjects().getDataArray())
                sourceOutputs.add(data.getAbout());
            if (app.getInputRefs() != null)
            {
                for (InputOutputRefsType.MaterialLSID ref : app.getInputRefs().getMaterialLSIDArray())
                    inputs.add(ref.getStringValue());
                for (InputOutputRefsType.DataLSID ref : app.getInputRefs().getDataLSIDArray())
                    inputs.add(ref.getStringValue());
            }
        }
        inputs.removeAll(sampleOutputs);
        inputs.removeAll(sourceOutputs);

        boolean isLineageRun = isLineageProtocol(run.getProtocolLSID());
        Set<String> missingTypes = new LinkedHashSet<>();
        Set<String> notFound = new LinkedHashSet<>();
        List<ExpMaterialImpl> samples = new ArrayList<>();
        boolean hasLineage = false;
        Set<String> withoutLineage = new LinkedHashSet<>();

        for (String lsid : sampleOutputs)
        {
            ExpMaterialImpl sample = getSample(lsid, isLineageRun, UpdatePermission.class, missingTypes, notFound);
            if (sample != null)
            {
                samples.add(sample);
                if (sample.getRunId() != null)
                    hasLineage = true;
                else
                    withoutLineage.add(sample.getName());
            }
        }
        for (String lsid : sourceOutputs)
        {
            ExpDataImpl source = getSource(lsid, UpdatePermission.class, missingTypes, notFound);
            if (source != null)
            {
                if (source.getRunId() != null)
                    hasLineage = true;
                else
                    withoutLineage.add(source.getName());
            }
        }
        if (hasLineage)
        {
            _log.debug("Skipping run '{}' because its samples or sources already have parents", run.getName());
            if (!isLineageRun)
                _skippedAssayRuns.add(run.getName());
            if (!withoutLineage.isEmpty())
            {
                _partialRuns++;
                _withoutLineage.addAll(withoutLineage);
                addIncompleteTypes(sampleOutputs, sourceOutputs);
            }
            return;
        }
        for (String lsid : inputs)
        {
            ExpMaterialImpl sample = getSample(lsid, isLineageRun, ReadPermission.class, missingTypes, notFound);
            if (sample != null)
                samples.add(sample);
            getSource(lsid, ReadPermission.class, missingTypes, notFound);
        }

        List<String> locked = isLineageRun ? getLocked(samples) : Collections.emptyList();
        if (missingTypes.isEmpty() && notFound.isEmpty() && locked.isEmpty())
        {
            _runs.add(run);
            _runInputs.addAll(inputs);
            return;
        }

        if (!isLineageRun)
            _skippedAssayRuns.add(run.getName());
        missingTypes.forEach(type -> _runsByMissingType.merge(type, 1, Integer::sum));
        if (!notFound.isEmpty())
        {
            _notFoundRuns++;
            _notFound.addAll(notFound);
        }
        if (!locked.isEmpty())
        {
            _lockedRuns++;
            _locked.addAll(locked);
        }
        addIncompleteTypes(sampleOutputs, sourceOutputs);
    }

    private void addIncompleteTypes(Set<String> sampleOutputs, Set<String> sourceOutputs)
    {
        sampleOutputs.forEach(lsid -> addIncompleteType(_xmlSamples.get(lsid).getCpasType(), _sampleTypes));
        sourceOutputs.stream().filter(_xmlSources::containsKey).forEach(lsid -> addIncompleteType(_xmlSources.get(lsid).getCpasType(), _dataClasses));
    }

    private void addIncompleteType(@Nullable String xmlType, Map<String, ? extends ExpObject> types)
    {
        try
        {
            ExpObject type = xmlType == null ? null : types.get(resolveTypeLsid(xmlType));
            if (type != null)
                _incompleteTypeLsids.add(type.getLSID());
        }
        catch (XarFormatException e)
        {
            throw new IllegalStateException("Already resolved: " + xmlType, e);
        }
    }

    private boolean isLineageProtocol(String archiveLsid) throws XarFormatException
    {
        String lsid = LsidUtils.resolveLsidFromTemplate(archiveLsid, _rootContext, ExpProtocol.DEFAULT_CPAS_TYPE);
        return ExperimentService.SAMPLE_ALIQUOT_PROTOCOL_LSID.equals(lsid) || ExperimentService.SAMPLE_DERIVATION_PROTOCOL_LSID.equals(lsid);
    }

    private static List<String> getLocked(List<ExpMaterialImpl> samples)
    {
        return samples.stream()
                .filter(sample -> !sample.isOperationPermitted(SampleTypeService.SampleOperations.EditLineage))
                .map(ExpMaterial::getName)
                .toList();
    }

    /** Returns null without a reason if the LSID isn't a sample's, or is an assay run's plain material, which loads as usual */
    private @Nullable ExpMaterialImpl getSample(String lsid, boolean isLineageRun, Class<? extends Permission> permission, Set<String> missingTypes, Set<String> notFound) throws XarFormatException
    {
        MaterialBaseType xSample = _xmlSamples.get(lsid);
        if (xSample == null)
            return null;

        ExpMaterialImpl sample = _samples.get(lsid);
        if (sample == null)
        {
            String typeLsid = xSample.getCpasType() == null ? null : resolveTypeLsid(xSample.getCpasType());
            if (_missingTypeNames.containsKey(typeLsid))
            {
                missingTypes.add(_missingTypeNames.get(typeLsid));
                return null;
            }
            ExpSampleType type = _sampleTypes.get(typeLsid);
            if (type == null && !isLineageRun)
                return null;
            if (type != null)
                sample = (ExpMaterialImpl) type.getSample(_container, xSample.getName());
            if (sample != null)
            {
                _samples.put(lsid, sample);
                _xarSource.addMaterial(null, sample, LsidUtils.resolveLsidFromTemplate(lsid, _rootContext, type.getLSID(), ExpMaterial.DEFAULT_CPAS_TYPE));
            }
        }

        if (sample == null || !sample.getContainer().hasPermission(_user, permission))
        {
            notFound.add(xSample.getName());
            return null;
        }
        return sample;
    }

    /** Returns null without a reason if the LSID isn't a source's */
    private @Nullable ExpDataImpl getSource(String lsid, Class<? extends Permission> permission, Set<String> missingTypes, Set<String> notFound) throws XarFormatException
    {
        DataBaseType xSource = _xmlSources.get(lsid);
        if (xSource == null)
            return null;

        ExpDataImpl source = _sources.get(lsid);
        if (source == null)
        {
            String typeLsid = resolveTypeLsid(xSource.getCpasType());
            if (_missingTypeNames.containsKey(typeLsid))
            {
                missingTypes.add(_missingTypeNames.get(typeLsid));
                return null;
            }
            ExpDataClass type = _dataClasses.get(typeLsid);
            source = (ExpDataImpl) type.getData(_container, xSource.getName());
            if (source != null)
            {
                _sources.put(lsid, source);
                _xarSource.addData(null, source, LsidUtils.resolveLsidFromTemplate(lsid, _rootContext, type.getLSID(), ExpData.DEFAULT_CPAS_TYPE));
            }
        }

        if (source == null || !source.getContainer().hasPermission(_user, permission))
        {
            notFound.add(xSource.getName());
            return null;
        }
        return source;
    }

    private void logSkippedRuns()
    {
        _runsByMissingType.forEach((type, count) ->
            _log.error("Lineage wasn't imported for {} because '{}' doesn't exist in this folder, its project or /Shared.", StringUtilsLabKey.pluralize(count, "run"), type));
        if (_notFoundRuns > 0)
            _log.warn("Lineage wasn't imported for {} because these samples or sources weren't found: {}", StringUtilsLabKey.pluralize(_notFoundRuns, "run"), summarize(_notFound));
        if (_lockedRuns > 0)
            _log.warn("Lineage wasn't imported for {} because the status of these samples doesn't allow it: {}", StringUtilsLabKey.pluralize(_lockedRuns, "run"), summarize(_locked));
        if (_partialRuns > 0)
            _log.warn("Lineage wasn't imported for {} because some of their samples or sources already have parents. These still have none: {}", StringUtilsLabKey.pluralize(_partialRuns, "run"), summarize(_withoutLineage));
        if (!_skippedAssayRuns.isEmpty())
            _log.warn("These runs weren't imported: {}", summarize(_skippedAssayRuns));
    }

    private static String summarize(Set<String> names)
    {
        String first = String.join(", ", names.stream().limit(MAX_LOGGED_NAMES).toList());
        return names.size() <= MAX_LOGGED_NAMES ? first : first + " and " + (names.size() - MAX_LOGGED_NAMES) + " more";
    }

    @NotNull List<ExpSampleType> getSampleTypes()
    {
        return _sampleTypes.values().stream().filter(Objects::nonNull).toList();
    }

    @NotNull List<ExpDataClass> getDataClasses()
    {
        return _dataClasses.values().stream().filter(Objects::nonNull).toList();
    }

    @NotNull List<ExperimentRunType> getRuns()
    {
        return _runs;
    }

    /** False if every run was skipped and there are no assay designs or run groups */
    boolean hasContentToLoad() throws XarFormatException
    {
        if (!_runs.isEmpty() || _archive.getExperimentArray().length > 0)
            return true;
        if (_archive.getProtocolActionDefinitions() != null)
        {
            for (ProtocolActionSetType actionSet : _archive.getProtocolActionDefinitions().getProtocolActionSetArray())
            {
                if (!isLineageProtocol(actionSet.getParentProtocolLSID()))
                    return true;
            }
        }
        return false;
    }

    boolean isTypeDomain(DomainDescriptorType domain)
    {
        return _typeDomainUris.contains(domain.getDomainURI());
    }

    /** True for an assay batch if all of its runs were skipped. A run without an ExperimentLSID could be in any batch. */
    boolean isSkippedBatch(ExperimentType experiment)
    {
        return experiment.isSetBatchProtocolLSID() &&
                _runs.stream().allMatch(run -> run.isSetExperimentLSID() && !run.getExperimentLSID().equals(experiment.getAbout()));
    }

    boolean isRunInput(String archiveLsid)
    {
        return _runInputs.contains(archiveLsid);
    }

    @Nullable ExpMaterialImpl getSample(String archiveLsid)
    {
        return _samples.get(archiveLsid);
    }

    @Nullable ExpDataImpl getSource(String archiveLsid)
    {
        return _sources.get(archiveLsid);
    }

    /** LSIDs of the types that have samples or sources without all of the archive's lineage */
    @NotNull Set<String> getIncompleteTypeLsids()
    {
        return _incompleteTypeLsids;
    }
}
