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
package org.labkey.experiment.xar;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.labkey.api.admin.FolderImportContext;
import org.labkey.api.exp.api.ExpDataClass;
import org.labkey.api.exp.api.ExpSampleType;
import org.labkey.api.pipeline.PipelineJob;
import org.labkey.api.writer.VirtualFile;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class XarImportContext extends FolderImportContext
{
    private boolean _strictValidateExistingSampleType = true;
    private boolean _missingTypes = false;

    // What this folder leaves for FolderLineageFinisher. Transient because it's only used within the import task.
    private transient PipelineJob _job;
    private final transient List<ExpSampleType> _sampleTypes = new ArrayList<>();
    private final transient List<ExpDataClass> _dataClasses = new ArrayList<>();
    private final transient Set<String> _incompleteTypeLsids = new HashSet<>();
    private final transient List<VirtualFile> _crossFolderRunDirs = new ArrayList<>();
    private transient VirtualFile _sampleStatusRoot;

    /** The context that a folder's XAR importers share */
    public static @NotNull XarImportContext getOrAdd(FolderImportContext ctx)
    {
        XarImportContext xarCtx = ctx.getContext(XarImportContext.class);
        if (xarCtx == null)
        {
            xarCtx = new XarImportContext();
            ctx.addContext(XarImportContext.class, xarCtx);
        }
        return xarCtx;
    }

    public boolean isStrictValidateExistingSampleType()
    {
        return _strictValidateExistingSampleType;
    }

    public void setStrictValidateExistingSampleType(boolean strictValidateExistingSampleType)
    {
        _strictValidateExistingSampleType = strictValidateExistingSampleType;
    }

    /** True if the archive has data for a sample type or data class that the target folder can't resolve */
    public boolean isMissingTypes()
    {
        return _missingTypes;
    }

    public void setMissingTypes(boolean missingTypes)
    {
        _missingTypes = missingTypes;
    }

    public @Nullable PipelineJob getJob()
    {
        return _job;
    }

    public void setJob(@Nullable PipelineJob job)
    {
        _job = job;
    }

    public List<ExpSampleType> getSampleTypes()
    {
        return _sampleTypes;
    }

    public List<ExpDataClass> getDataClasses()
    {
        return _dataClasses;
    }

    /** LSIDs of the types with rows in this folder whose lineage wasn't all imported */
    public Set<String> getIncompleteTypeLsids()
    {
        return _incompleteTypeLsids;
    }

    /** The archive directories that have a cross-folder runs XAR */
    public List<VirtualFile> getCrossFolderRunDirs()
    {
        return _crossFolderRunDirs;
    }

    /** The archive root to load sample statuses from, or null if there are none to load */
    public @Nullable VirtualFile getSampleStatusRoot()
    {
        return _sampleStatusRoot;
    }

    public void setSampleStatusRoot(@Nullable VirtualFile sampleStatusRoot)
    {
        _sampleStatusRoot = sampleStatusRoot;
    }
}
