/*
 * Copyright (c) 2023-2026 LabKey Corporation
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

import org.jetbrains.annotations.Nullable;
import org.labkey.api.admin.AbstractFolderContext;
import org.labkey.api.admin.FolderArchiveDataTypes;
import org.labkey.api.admin.FolderExportContext;
import org.labkey.api.admin.FolderWriter;
import org.labkey.api.admin.FolderWriterFactory;
import org.labkey.api.attachments.AttachmentArchiveWriter;
import org.labkey.api.data.ColumnInfo;
import org.labkey.api.data.Container;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.Sort;
import org.labkey.api.data.SqlSelector;
import org.labkey.api.data.TableInfo;
import org.labkey.api.exp.Lsid;
import org.labkey.api.exp.api.ExpDataClass;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.exp.query.ExpDataClassDataTable;
import org.labkey.api.exp.query.ExpSchema;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.QueryService;
import org.labkey.api.query.UserSchema;
import org.labkey.api.writer.VirtualFile;
import org.labkey.experiment.api.ExpDataClassAttachmentParent;
import org.labkey.experiment.xar.XarExportSelection;

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public abstract class DataClassFolderWriter extends AbstractExpFolderWriter
{
    public static final String DEFAULT_DIRECTORY = "data-classes";
    public static final String XAR_TYPES_NAME = "data_classes.xar";                 // the file which contains data class definitions
    public static final String XAR_TYPES_XML_NAME = XAR_TYPES_NAME + ".xml";
    public static final String DATA_CLASS_PREFIX = "DATA_CLASS_";
    public static final List<String> EXCLUDED_TYPES = List.of("MoleculeSet", "MolecularSpecies");

    private DataClassFolderWriter(){}

    @Override
    public void write(Container c, FolderExportContext ctx, VirtualFile vf) throws Exception
    {
        // We will divide the data class definitions from the runs into two separate XAR files, the reason is
        // during import we want all data to be imported via the query update service and any lineage will be wired up
        // by the runs XAR.
        XarExportSelection typesSelection = new XarExportSelection();
        Set<ExpDataClass> dataClasses = new HashSet<>();
        _exportPhiLevel = ctx.getPhiLevel();
        boolean exportDataClassData = ctx.getDataTypes().contains(FolderArchiveDataTypes.DATA_CLASS_DATA);
        VirtualFile xarDir = vf.getDir(DEFAULT_DIRECTORY);

        ExpExportContext exportContext = ctx.getContext(ExpExportContext.class);
        if (exportContext == null)
            throw new IllegalStateException("An instance of ExpExportContext is expected to be available from the FolderExportContext");

        // The design and data folder writers share the same write method. We need to determine
        // if the xar has previously been written to avoid potentially creating the xar twice
        // during the same export pass
        if (exportContext.isDataClassXarCreated())
            return;

        for (ExpDataClass dataClass : ExperimentService.get().getDataClasses(c, false))
        {
            // ignore data classes that are filtered out
            if (EXCLUDED_TYPES.contains(dataClass.getName()))
                continue;

            dataClasses.add(dataClass);
            typesSelection.addDataClass(dataClass);
        }

        // UNDONE: The other exporters use FOLDER_RELATIVE, but it wants to use ${AutoFileLSID} replacements for DataClass LSIDs when exporting the TSV data.. see comment in ExportLsidDataColumn
        _relativizedLSIDs = ctx.getRelativizedLSIDs();
        // create the XAR which contains the sample type and data class definitions
        if (!dataClasses.isEmpty())
            writeXar(ctx, typesSelection, xarDir, XAR_TYPES_NAME);

        if (exportDataClassData)
        {
            List<ExpDataClass> projectClasses = getProjectTypes(c, ctx.getUser(), ctx.getLogger(), dataClasses, project -> ExperimentService.get().getDataClasses(project, false))
                    .stream().filter(dataClass -> !EXCLUDED_TYPES.contains(dataClass.getName())).toList();

            // get the list of derivation runs for these data classes — only sample derivation protocol runs
            // with no material inputs/outputs (those are handled by the sample type writer)
            // Sample derivation protocols involving data classes can be either to/from another data
            //   class or also to/from a sample type. If it's the latter, we will let the sample writer handle it
            //   since on import, data classes run before sample types.
            Set<Long> dataClassIds = Stream.concat(dataClasses.stream(), projectClasses.stream()).map(ExpDataClass::getRowId).collect(Collectors.toSet());
            ExperimentService service = ExperimentService.get();
            Set<Long> classIdsWithRows = Set.of();
            if (!dataClassIds.isEmpty())
            {
                TableInfo data = service.getTinfoData();
                classIdsWithRows = new HashSet<>(new SqlSelector(data.getSchema(),
                        new SQLFragment("SELECT DISTINCT ClassId FROM ").append(data).append(" WHERE Container = ?").add(c)).getArrayList(Long.class));
            }
            if (!Collections.disjoint(dataClassIds, classIdsWithRows))
            {
                writeRunsXar(ctx, service.getDerivationRunIdsForDataClassExport(dataClassIds, c, false), xarDir, XAR_RUNS_NAME);
                writeRunsXar(ctx, service.getDerivationRunIdsForDataClassExport(dataClassIds, c, true), xarDir, XAR_CROSS_FOLDER_RUNS_NAME);
            }

            // write the data class data as .tsv files
            for (ExpDataClass projectClass : projectClasses)
            {
                if (classIdsWithRows.contains(projectClass.getRowId()))
                    dataClasses.add(projectClass);
            }
            writeDataClassDataFiles(dataClasses, ctx, xarDir);
        }

        exportContext.setDataClassXarCreated(true);
    }

    private void writeDataClassDataFiles(Set<ExpDataClass> dataClasses, FolderExportContext ctx, VirtualFile dir) throws Exception
    {
        // write out the DataClass rows
        UserSchema userSchema = QueryService.get().getUserSchema(ctx.getUser(), ctx.getContainer(), ExpSchema.SCHEMA_EXP_DATA);
        if (userSchema != null)
        {
            for (ExpDataClass dataClass : dataClasses)
            {
                TableInfo tinfo = userSchema.getTable(dataClass.getName());
                if (tinfo != null)
                {
                    Collection<ColumnInfo> columns = getColumnsToExport(ctx, tinfo);

                    if (!columns.isEmpty())
                    {
                        SimpleFilter filter = SimpleFilter.createContainerFilter(ctx.getContainer());

                        // Sort by RowId so data get exported (and then imported) in the same order as created (default is the reverse order)
                        Sort sort = new Sort(FieldKey.fromParts("RowId"));
                        writeTsv(tinfo, columns, filter, sort, dir, DATA_CLASS_PREFIX + dataClass.getName());

                        AttachmentArchiveWriter.write(tinfo, this::isExportable, tinfo.getColumn(FieldKey.fromParts(ExpDataClassDataTable.Column.LSID)),
                            lsid -> new ExpDataClassAttachmentParent(ctx.getContainer(), Lsid.parse(lsid)), filter, sort, dir, tinfo.getName(), ctx.getLogger());
                    }
                }
            }
        }
    }

    public static class DataClassDesignWriter extends DataClassFolderWriter
    {
        @Override
        public @Nullable String getDataType()
        {
            return FolderArchiveDataTypes.DATA_CLASS_DESIGNS;
        }

        public static class Factory implements FolderWriterFactory
        {
            @Override
            public FolderWriter create()
            {
                return new DataClassDesignWriter();
            }
        }
    }

    public static class DataClassDataWriter extends DataClassFolderWriter
    {
        @Override
        public @Nullable String getDataType()
        {
            return FolderArchiveDataTypes.DATA_CLASS_DATA;
        }

        @Override
        public boolean selectedByDefault(AbstractFolderContext.ExportType type, boolean forTemplate)
        {
            return super.selectedByDefault(type, forTemplate) && !forTemplate;
        }

        public static class Factory implements FolderWriterFactory
        {
            @Override
            public FolderWriter create()
            {
                return new DataClassDataWriter();
            }
        }
    }
}
