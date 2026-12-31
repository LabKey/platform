/*
 * Copyright (c) 2021-2026 LabKey Corporation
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
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.labkey.api.admin.FolderImportContext;
import org.labkey.api.admin.FolderImporter;
import org.labkey.api.admin.FolderImporterFactory;
import org.labkey.api.data.DbScope;
import org.labkey.api.exp.XarContext;
import org.labkey.api.exp.api.ExpSampleType;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.exp.api.SampleTypeService;
import org.labkey.api.exp.query.SamplesSchema;
import org.labkey.api.pipeline.PipelineJob;
import org.labkey.api.pipeline.PipelineJobWarning;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.ViewContext;
import org.labkey.api.writer.VirtualFile;
import org.labkey.experiment.XarReader;
import org.labkey.experiment.xar.XarImportContext;
import org.labkey.vfs.FileLike;
import org.labkey.vfs.FileSystemLike;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.labkey.experiment.samples.SampleTypeFolderWriter.DEFAULT_DIRECTORY;
import static org.labkey.experiment.samples.SampleTypeFolderWriter.XAR_TYPES_NAME;
import static org.labkey.experiment.samples.SampleTypeFolderWriter.XAR_TYPES_XML_NAME;

public class SampleStatusFolderImporter extends SampleTypeFolderImporter
{
    private SampleStatusFolderImporter()
    {
    }

    @Override
    public String getDataType()
    {
        return "Sample Status Data";
    }

    @Override
    public String getDescription()
    {
        return getDataType().toLowerCase();
    }

    @Override
    public void process(@Nullable PipelineJob job, FolderImportContext ctx, VirtualFile root) throws Exception
    {
        if (ctx.getImportedFolders() == null)
        {
            importStatuses(job, ctx, root);
            return;
        }

        // A status can lock a sample's lineage, so statuses have to wait for the lineage between folders
        XarImportContext xarCtx = XarImportContext.getOrAdd(ctx);
        xarCtx.setJob(job);
        xarCtx.setSampleStatusRoot(root);
    }

    @Override
    public @NotNull Collection<PipelineJobWarning> postProcess(FolderImportContext ctx, VirtualFile root) throws Exception
    {
        if (ctx.getImportedFolders() != null)
        {
            // Trigger scripts need a ViewContext
            try (ViewContext.StackResetter ignored = ViewContext.ensureViewContext(ctx.getUser(), ctx.getContainer(), new ActionURL("dummy", "dummy", ctx.getContainer())))
            {
                new FolderLineageFinisher(ctx, this::importStatuses).finish();
            }
        }
        return Collections.emptyList();
    }

    private void importStatuses(@Nullable PipelineJob job, FolderImportContext ctx, VirtualFile root) throws Exception
    {
        VirtualFile xarDir = root.getDir(DEFAULT_DIRECTORY);

        if (xarDir != null)
        {
            // #44384 Generate a relative Path object for the folder's VirtualFile
            FileLike xarDirPath = FileSystemLike.wrapFile(Path.of(xarDir.getLocation()).toAbsolutePath());
            FileLike typesXarFile = null;
            Map<String, String> sampleStatusDataFiles = getDataFiles(xarDir, SampleTypeFolderWriter.SAMPLE_STATUS_PREFIX);
            Logger log = ctx.getLogger();

            if (null != job)
                job.setStatus("IMPORT " + getDescription());
            log.info("Starting Sample Status Data import");

            for (String file: xarDir.list())
            {
                if (file.equalsIgnoreCase(XAR_TYPES_NAME) || file.equalsIgnoreCase(XAR_TYPES_XML_NAME))
                {
                    if (typesXarFile == null)
                        typesXarFile = xarDirPath.resolveChild(file);
                    else
                        log.error("More than one types XAR file found in the sample type directory: ", file);
                }
            }

            try (DbScope.Transaction transaction = ExperimentService.get().getSchema().getScope().ensureTransaction())
            {
                List<ExpSampleType> sampleTypes = new ArrayList<>();
                XarContext xarContext;
                if (typesXarFile != null)
                {
                    XarReader typesReader = getXarReader(job, ctx, root, typesXarFile);
                    xarContext = typesReader.getXarSource().getXarContext();
                    List<String> sampleTypeNames = typesReader.getSampleTypeNames();
                    SampleTypeService.get().getSampleTypes(ctx.getContainer(), false)
                            .stream().filter(sampleType -> sampleTypeNames.contains(sampleType.getName())).forEach(sampleTypes::add);
                }
                else
                {
                    log.info("No sample types XAR file to process.");
                    xarContext = getXarContext(job, ctx);
                }

                sampleTypes.addAll(getExistingSampleTypes(ctx, sampleStatusDataFiles, sampleTypes));

                // process any sample status data files
                importTsvData(ctx, xarContext, SamplesSchema.SCHEMA_NAME, sampleTypes, sampleStatusDataFiles, xarDir, false, true);

                transaction.commit();
                log.info("Finished importing Sample Status Data");
            }
        }
    }

    public static class Factory implements FolderImporterFactory
    {
        @Override
        public FolderImporter create()
        {
            return new SampleStatusFolderImporter();
        }

        @Override
        public int getPriority()
        {
            // make sure this importer runs after everything that imports data related to samples
            return 85;
        }
    }
}
