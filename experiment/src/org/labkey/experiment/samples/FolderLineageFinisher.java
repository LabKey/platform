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
package org.labkey.experiment.samples;

import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;
import org.labkey.api.admin.FolderImportContext;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.DbSchema;
import org.labkey.api.data.DbScope;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SqlExecutor;
import org.labkey.api.data.SqlSelector;
import org.labkey.api.exp.api.ExpDataClass;
import org.labkey.api.exp.api.ExpObject;
import org.labkey.api.exp.api.ExpSampleType;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.exp.api.SampleTypeService;
import org.labkey.api.pipeline.CancelledException;
import org.labkey.api.pipeline.PipelineJob;
import org.labkey.api.writer.VirtualFile;
import org.labkey.experiment.XarReader;
import org.labkey.experiment.api.ExperimentServiceImpl;
import org.labkey.experiment.api.SampleTypeServiceImpl;
import org.labkey.experiment.xar.XarImportContext;
import org.labkey.vfs.FileLike;
import org.labkey.vfs.FileSystemLike;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static org.labkey.experiment.samples.AbstractExpFolderWriter.XAR_CROSS_FOLDER_RUNS_NAME;

/**
 * GH Issue 1754: the part of a folder import that has to wait until the samples and sources of every folder are in
 * place. Each folder's rows are already committed, so a failure is logged as an error and the other steps continue.
 */
class FolderLineageFinisher
{
    // Protects against a cycle in existing data
    private static final int MAX_ALIQUOT_DEPTH = 100;

    interface StatusImporter
    {
        void importStatuses(@Nullable PipelineJob job, FolderImportContext ctx, VirtualFile root) throws Exception;
    }

    private record FolderType(String container, long typeId) {}

    private final Logger _log;
    private final StatusImporter _statusImporter;
    private final Map<FolderImportContext, XarImportContext> _folders = new LinkedHashMap<>();
    private final Map<Long, ExpSampleType> _sampleTypes = new LinkedHashMap<>();
    private final Map<Long, ExpDataClass> _dataClasses = new LinkedHashMap<>();
    private final Set<FolderType> _folderTypes = new HashSet<>();

    FolderLineageFinisher(FolderImportContext ctx, StatusImporter statusImporter)
    {
        _log = ctx.getLogger();
        _statusImporter = statusImporter;

        for (FolderImportContext folderCtx : Objects.requireNonNull(ctx.getImportedFolders()))
        {
            XarImportContext xarCtx = folderCtx.getContext(XarImportContext.class);
            if (xarCtx == null)
                continue;

            _folders.put(folderCtx, xarCtx);
            for (ExpSampleType type : xarCtx.getSampleTypes())
            {
                _sampleTypes.put(type.getRowId(), type);
                _folderTypes.add(new FolderType(folderCtx.getContainer().getId(), type.getRowId()));
            }
            xarCtx.getDataClasses().forEach(type -> _dataClasses.put(type.getRowId(), type));
        }
    }

    void finish()
    {
        Set<String> incompleteTypeLsids = new HashSet<>();
        for (Map.Entry<FolderImportContext, XarImportContext> folder : _folders.entrySet())
        {
            importCrossFolderRuns(folder.getKey(), folder.getValue());
            incompleteTypeLsids.addAll(folder.getValue().getIncompleteTypeLsids());
        }

        if (!_sampleTypes.isEmpty())
            attempt("Failed to update the root samples of the imported aliquots", this::updateAliquotRoots);

        attempt("Failed to check for missing required parents", () ->
            getRequiredParentErrors(_sampleTypes.values(), _dataClasses.values(), incompleteTypeLsids, getContainerIds()).forEach(_log::error));

        // Each folder's archive has its own statuses
        for (Map.Entry<FolderImportContext, XarImportContext> folder : _folders.entrySet())
        {
            XarImportContext xarCtx = folder.getValue();
            if (xarCtx.getSampleStatusRoot() != null)
                attempt("Failed to import the sample statuses for " + folder.getKey().getContainer().getPath(),
                    () -> _statusImporter.importStatuses(xarCtx.getJob(), folder.getKey(), xarCtx.getSampleStatusRoot()));
        }

        // Available aliquot counts and amounts depend on the statuses
        updateRollups();
    }

    private interface Step
    {
        void run() throws Exception;
    }

    private boolean attempt(String errorMessage, Step step)
    {
        try
        {
            step.run();
            return true;
        }
        catch (CancelledException e)
        {
            throw e;
        }
        catch (Exception e)
        {
            _log.error(errorMessage, e);
            return false;
        }
    }

    private void importCrossFolderRuns(FolderImportContext ctx, XarImportContext xarCtx)
    {
        for (VirtualFile xarDir : xarCtx.getCrossFolderRunDirs())
        {
            String path = ctx.getContainer().getPath();
            _log.info("Importing the lineage between {} and other folders", path);
            boolean success = attempt("Failed to import the lineage between " + path + " and other folders", () -> {
                if (xarCtx.getJob() != null)
                    xarCtx.getJob().setStatus("IMPORT cross-folder lineage");

                FileLike runsXarFile = FileSystemLike.wrapFile(Path.of(xarDir.getLocation()).toAbsolutePath()).resolveChild(XAR_CROSS_FOLDER_RUNS_NAME);
                XarReader reader = AbstractExpFolderImporter.getRunsReader(xarCtx.getJob(), ctx, xarDir, runsXarFile, runsXarFile);
                reader.setLinkExistingOnly(true);
                reader.parseAndLoad(false, ctx.getAuditBehaviorType());
                xarCtx.getIncompleteTypeLsids().addAll(reader.getIncompleteTypeLsids());
            });
            if (!success)
            {
                xarCtx.getSampleTypes().stream().map(ExpObject::getLSID).forEach(xarCtx.getIncompleteTypeLsids()::add);
                xarCtx.getDataClasses().stream().map(ExpObject::getLSID).forEach(xarCtx.getIncompleteTypeLsids()::add);
            }
        }
    }

    /** An aliquot imported before its parent's own lineage has the parent as its root, instead of the parent's root */
    private void updateAliquotRoots()
    {
        DbSchema schema = ExperimentService.get().getSchema();
        SQLFragment sql = SQLFragment.unsafe("UPDATE ").append(ExperimentService.get().getTinfoMaterial())
            .unsafeAppend(" SET RootMaterialRowId = p.RootMaterialRowId FROM ").append(ExperimentService.get().getTinfoMaterial(), "p")
            .unsafeAppend(" WHERE exp.Material.AliquotedFromLSID IS NOT NULL AND p.LSID = exp.Material.AliquotedFromLSID AND p.RootMaterialRowId <> exp.Material.RootMaterialRowId AND exp.Material.MaterialSourceId ")
            .appendInClause(_sampleTypes.keySet(), schema.getSqlDialect())
            .unsafeAppend(" AND exp.Material.Container ").appendInClause(getContainerIds(), schema.getSqlDialect());

        try (DbScope.Transaction transaction = schema.getScope().ensureTransaction())
        {
            int depth = 0;
            // Each pass corrects the next generation of aliquots
            while (depth < MAX_ALIQUOT_DEPTH && new SqlExecutor(schema).execute(sql) > 0)
                depth++;
            if (depth == MAX_ALIQUOT_DEPTH)
                _log.warn("Stopped updating the root samples of the imported aliquots after {} generations. Some aliquots may have the wrong root.", MAX_ALIQUOT_DEPTH);
            transaction.commit();
        }
    }

    private Collection<String> getContainerIds()
    {
        return _folders.keySet().stream().map(ctx -> ctx.getContainer().getId()).toList();
    }

    private void updateRollups()
    {
        if (_sampleTypes.isEmpty())
            return;

        // The roots of the imported aliquots can be in folders that aren't part of the import
        DbSchema schema = ExperimentService.get().getSchema();
        SQLFragment sql = SQLFragment.unsafe("SELECT DISTINCT root.Container, root.MaterialSourceId AS TypeId FROM ")
            .append(ExperimentService.get().getTinfoMaterial(), "m")
            .unsafeAppend(" INNER JOIN ").append(ExperimentService.get().getTinfoMaterial(), "root").unsafeAppend(" ON root.RowId = m.RootMaterialRowId")
            .unsafeAppend(" WHERE m.RootMaterialRowId <> m.RowId AND m.MaterialSourceId ").appendInClause(_sampleTypes.keySet(), schema.getSqlDialect())
            .unsafeAppend(" AND m.Container ").appendInClause(getContainerIds(), schema.getSqlDialect());
        _folderTypes.addAll(new SqlSelector(schema, sql).getArrayList(FolderType.class));

        for (FolderType folderType : _folderTypes)
        {
            ExpSampleType type = _sampleTypes.get(folderType.typeId());
            Container c = ContainerManager.getForId(folderType.container());
            if (type != null && c != null)
                attempt("Failed to update the aliquot counts and amounts of '" + type.getName() + "' in " + c.getPath(),
                    () -> SampleTypeService.get().recomputeSampleTypeRollup(type, c));
        }
        // Needed even if no rollup changed, since updateAliquotRoots() doesn't refresh the view
        for (ExpSampleType type : _sampleTypes.values())
            SampleTypeServiceImpl.get().refreshSampleTypeMaterializedView(type, SampleTypeServiceImpl.SampleChangeType.update);
    }

    /** Returns an error for each type that has rows without a required parent in the given folders */
    static List<String> getRequiredParentErrors(Collection<ExpSampleType> sampleTypes, Collection<ExpDataClass> dataClasses, Set<String> skipTypeLsids, Collection<String> containerIds) throws IOException
    {
        List<String> errors = new ArrayList<>();
        for (ExpSampleType sampleType : sampleTypes)
        {
            if (skipTypeLsids.contains(sampleType.getLSID()))
                continue;
            String invalidParentType = ExperimentServiceImpl.get().getInvalidRequiredImportAliasUpdate(sampleType.getLSID(), true, sampleType.getImportAliasMap(), Collections.emptySet(), sampleType.getContainer(), containerIds);
            if (invalidParentType != null)
                errors.add("'" + invalidParentType + "' cannot be required as a parent type of '" + sampleType.getName() + "' when there are samples without a parent of this type.");
        }
        for (ExpDataClass dataClass : dataClasses)
        {
            if (skipTypeLsids.contains(dataClass.getLSID()))
                continue;
            String invalidParentType = ExperimentServiceImpl.get().getInvalidRequiredImportAliasUpdate(dataClass.getLSID(), false, dataClass.getImportAliasMap(), Collections.emptySet(), dataClass.getContainer(), containerIds);
            if (invalidParentType != null)
                errors.add("'" + invalidParentType + "' cannot be required as a parent type of '" + dataClass.getName() + "' when there are data without a parent of this type.");
        }
        return errors;
    }
}
