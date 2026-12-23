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

import org.apache.logging.log4j.Logger;
import org.labkey.api.admin.BaseFolderWriter;
import org.labkey.api.admin.FolderExportContext;
import org.labkey.api.admin.LoggerGetter;
import org.labkey.api.assay.TsvDataHandler;
import org.labkey.api.collections.CaseInsensitiveHashSet;
import org.labkey.api.data.ColumnHeaderType;
import org.labkey.api.data.ColumnInfo;
import org.labkey.api.data.Container;
import org.labkey.api.data.DataColumn;
import org.labkey.api.data.DisplayColumn;
import org.labkey.api.data.DisplayColumnFactory;
import org.labkey.api.data.MultiValuedForeignKey;
import org.labkey.api.data.MutableColumnInfo;
import org.labkey.api.data.PHI;
import org.labkey.api.data.PropertyStorageSpec;
import org.labkey.api.data.RenderContext;
import org.labkey.api.data.ResultsFactory;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.Sort;
import org.labkey.api.data.SqlSelector;
import org.labkey.api.data.TSVGridWriter;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.WrappedColumnInfo;
import org.labkey.api.exp.Lsid;
import org.labkey.api.exp.PropertyType;
import org.labkey.api.exp.api.ColumnExporter;
import org.labkey.api.exp.api.ExpObject;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.exp.query.ExpMaterialTable;
import org.labkey.api.exp.query.SamplesSchema;
import org.labkey.api.exp.xar.LSIDRelativizer;
import org.labkey.api.query.AliasedColumn;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.QueryService;
import org.labkey.api.security.User;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.util.ExceptionUtil;
import org.labkey.api.writer.VirtualFile;
import org.labkey.experiment.XarExporter;
import org.labkey.experiment.api.AliasInsertHelper;
import org.labkey.experiment.xar.XarExportSelection;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.labkey.experiment.samples.SampleTypeFolderWriter.getAliquotedFromNameColumn;

public abstract class AbstractExpFolderWriter extends BaseFolderWriter implements ColumnExporter
{
    public static final String XAR_RUNS_NAME = "runs.xar";                      // the file which contains the derivation runs for sample types and data classes
    public static final String XAR_RUNS_XML_NAME = XAR_RUNS_NAME + ".xml";
    public static final String XAR_CROSS_FOLDER_RUNS_NAME = "cross_folder_runs.xar";    // derivation runs with an input or output in another folder

    protected PHI _exportPhiLevel = PHI.NotPHI;
    protected LSIDRelativizer.RelativizedLSIDs _relativizedLSIDs;

    @Override
    public boolean show(Container c)
    {
        // need to always return true, so it can be used in a folder template
        return true;
    }

    @Override
    public void initialize(FolderExportContext ctx)
    {
        super.initialize(ctx);

        if (ctx.getContext(ExpExportContext.class) == null)
        {
            ctx.addContext(ExpExportContext.class, new ExpExportContext(ctx.getUser(), ctx.getContainer(), ctx.getDataTypes(), null, ctx.getLoggerGetter()));
        }
    }

    /**
     * GH Issue 1754: the project's types that a sub-project can have data for.
     * Skips a type with the same name as one of the sub-project's own, since archives identify types by name.
     */
    static <T extends ExpObject> List<T> getProjectTypes(Container c, User user, Logger log, Collection<T> folderTypes, Function<Container, Collection<? extends T>> typesFn)
    {
        Container project = c.getProject();
        if (project == null || project.equals(c))
            return List.of();

        if (!project.hasPermission(user, ReadPermission.class))
        {
            log.warn("No permission to read {}, so data in {} for its sample types and sources will be skipped.", project.getPath(), c.getPath());
            return List.of();
        }

        Set<String> folderTypeNames = folderTypes.stream().map(ExpObject::getName).collect(Collectors.toCollection(CaseInsensitiveHashSet::new));
        List<T> projectTypes = new ArrayList<>();
        for (T type : typesFn.apply(project))
        {
            if (!folderTypeNames.contains(type.getName()))
                projectTypes.add(type);
            else
                log.warn("{} has its own '{}', so any data there for the one in {} will be skipped.", c.getPath(), type.getName(), project.getPath());
        }
        return projectTypes;
    }

    protected void writeXar(FolderExportContext ctx, XarExportSelection selection, VirtualFile dir, String fileName) throws Exception
    {
        boolean omitForeignDetails = XAR_CROSS_FOLDER_RUNS_NAME.equals(fileName);
        XarExporter exporter = new XarExporter(_relativizedLSIDs, selection, ctx.getUser(), fileName + ".xml", ctx.getLogger(), ctx.getContainer(), omitForeignDetails);
        try (OutputStream fOut = dir.getOutputStream(fileName))
        {
            exporter.writeAsArchive(fOut);
        }
    }

    protected void writeRunsXar(FolderExportContext ctx, List<Long> runIds, VirtualFile dir, String fileName) throws Exception
    {
        if (runIds.isEmpty())
            return;

        XarExportSelection selection = new XarExportSelection();
        selection.addRunIds(runIds);
        writeXar(ctx, selection, dir, fileName);
    }

    protected void writeTsv(TableInfo tinfo, Collection<ColumnInfo> columns, SimpleFilter filter, Sort sort, VirtualFile dir, String baseName) throws IOException
    {
        ResultsFactory factory = ()->QueryService.get().getSelectBuilder(tinfo).columns(columns).filter(filter).sort(sort).select();
        try (TSVGridWriter tsvWriter = new TSVGridWriter(factory))
        {
            tsvWriter.setApplyFormats(false);
            tsvWriter.setColumnHeaderType(ColumnHeaderType.ImportField); // Issue 53431
            PrintWriter out = dir.getPrintWriter(baseName + ".tsv");
            tsvWriter.write(out);
        }
    }

    Collection<ColumnInfo> getColumnsToExport(FolderExportContext ctx, TableInfo tinfo)
    {
        Map<FieldKey, ColumnInfo> columns = new LinkedHashMap<>();
        Set<PropertyStorageSpec> baseProps = tinfo.getDomainKind().getBaseProperties(tinfo.getDomain());
        Set<String> basePropNames = baseProps.stream()
                .map(PropertyStorageSpec::getName)
                .collect(Collectors.toCollection(CaseInsensitiveHashSet::new));

        for (ColumnInfo col : tinfo.getColumns())
        {
            if (!isExportable(col))
                continue;

            if ((basePropNames.contains(col.getName())
                    && !ExpMaterialTable.Column.Name.name().equalsIgnoreCase(col.getName())
                    && !ExpMaterialTable.Column.LSID.name().equalsIgnoreCase(col.getName()))
                    || shouldExcludeColumn(tinfo, col, ctx)
            )
            {
                continue;
            }

            Collection<ColumnInfo> exportColumns = getExportColumns(tinfo, col, ctx);
            if (exportColumns != null)
            {
                exportColumns.forEach(exportCol -> columns.put(exportCol.getFieldKey(), exportCol));
            }
        }
        return columns.values();
    }

    @Override
    public boolean shouldExcludeColumn(TableInfo tableInfo, ColumnInfo col, FolderExportContext context)
    {
        for (ColumnExporter exporter : ExperimentService.get().getColumnExporters())
        {
            if (exporter.shouldExcludeColumn(tableInfo, col, context))
                return true;
        }
        return false;
    }

    @Override
    public Collection<ColumnInfo> getExportColumns(TableInfo tinfo, ColumnInfo col, FolderExportContext ctx)
    {
        Collection<ColumnInfo> columns;
        for (ColumnExporter exporter : ExperimentService.get().getColumnExporters())
        {
            columns = exporter.getExportColumns(tinfo, col, ctx);
            if (columns != null)
                return columns;
        }

        if (ExpMaterialTable.Column.Flag.name().equalsIgnoreCase(col.getName()))
        {
            // substitute the comment value for the lsid lookup value
            FieldKey flagFieldKey = FieldKey.fromParts(ExpMaterialTable.Column.Flag.name(), "Comment");
            Map<FieldKey, ColumnInfo> select = QueryService.get().getColumns(tinfo, Collections.singletonList(flagFieldKey));
            return Collections.singletonList(new AliasedColumn(tinfo, ExpMaterialTable.Column.Flag.name(), select.get(flagFieldKey)));
        }
        else if (ExpMaterialTable.Column.Alias.name().equalsIgnoreCase(col.getName()))
        {
            MutableColumnInfo aliasCol = WrappedColumnInfo.wrap(col);

            if (tinfo.getSchema().getName().equalsIgnoreCase(SamplesSchema.SCHEMA_NAME))
                aliasCol.setDisplayColumnFactory(new SampleTypeAliasColumnFactory(aliasCol));
            else
                aliasCol.setDisplayColumnFactory(new DataClassAliasColumnFactory(aliasCol));

            return Collections.singletonList(aliasCol);
        }
        else if (col.getFk() instanceof MultiValuedForeignKey)
        {
            // skip multi-value columns
            // NOTE: This assumes that we are exporting the junction table and lookup target tables.  Is that ok?
            // NOTE: This needs to happen after the Alias column is handled since it has a MultiValuedForeignKey.
            // CONSIDER: Alternate strategy would be to export the lookup target values?
            ctx.getLogger().info("Skipping multi-value column: {}", col.getName());
        }
        else if (ExpMaterialTable.Column.AliquotedFromLSID.name().equalsIgnoreCase(col.getName()))
        {
            // In order to reimport Aliquots, the AliquotedFrom field, which is the
            // name of the aliquot's parent, must be present.  We get the name from the LSID.
            return Collections.singletonList(getAliquotedFromNameColumn(tinfo));
        }
        else if (col.isKeyField() ||
                ExpMaterialTable.Column.LSID.name().equalsIgnoreCase(col.getName()) ||
                (col.isUserEditable() && !col.isHidden() && !col.isReadOnly()))
        {
            MutableColumnInfo wrappedCol = WrappedColumnInfo.wrap(col);
            // Relativize the LSID column or any column with LSID values (e.g. MoleculeSet.intendedMoleculeLsid)
            if ("lsidtype".equalsIgnoreCase(col.getSqlTypeName()) || (col.getName().toLowerCase().endsWith("lsid") && col.isStringType() && col.getScale() == 300))
            {
                wrappedCol.setDisplayColumnFactory(colInfo -> new ExportLsidDataColumn(colInfo, _relativizedLSIDs));
            }
            else if (PropertyType.FILE_LINK == col.getPropertyType())
            {
                wrappedCol.setDisplayColumnFactory(colInfo -> new TsvDataHandler.ExportFileLinkColumn(colInfo, ctx.getFileRootPath()));
            }
            else
            {
                wrappedCol.setDisplayColumnFactory(TsvDataHandler.ExportDataColumn::new);
            }
            columns = new ArrayList<>();
            columns.add(wrappedCol);

            // If the column is MV enabled, export the data in the indicator column as well
            if (col.isMvEnabled())
            {
                ColumnInfo mvIndicator = tinfo.getColumn(col.getMvColumnName());
                if (null == mvIndicator)
                    ExceptionUtil.logExceptionToMothership(null, new IllegalStateException("MV indicator column not found: " + tinfo.getName() + "|" + col.getMvColumnName()));
                else
                    columns.add(mvIndicator);
            }
            return columns;
        }
        return null;
    }

    protected boolean isExportable(ColumnInfo col)
    {
        return col.getPHI().isExportLevelAllowed(_exportPhiLevel);
    }

    private static class SampleTypeAliasColumnFactory extends AbstractAliasColumnFactory
    {
        public SampleTypeAliasColumnFactory(ColumnInfo aliasColumn)
        {
            super(aliasColumn);
        }

        @Override
        Collection<String> getAliases(String lsid)
        {
            return AliasInsertHelper.getAliases(lsid);
        }
    }

    private static class DataClassAliasColumnFactory extends AbstractAliasColumnFactory
    {
        public DataClassAliasColumnFactory(ColumnInfo aliasColumn)
        {
            super(aliasColumn);
        }

        @Override
        Collection<String> getAliases(String lsid)
        {
            SQLFragment sql = SQLFragment.unsafe("SELECT AL.name FROM ").append(ExperimentService.get().getTinfoAlias(), "AL")
                    .unsafeAppend(" JOIN ").append(ExperimentService.get().getTinfoDataAliasMap(), "DM")
                    .unsafeAppend(" ON AL.rowId = DM.alias")
                    .unsafeAppend(" WHERE DM.lsid = ?")
                    .add(lsid);

            return new SqlSelector(ExperimentService.get().getSchema(), sql).getCollection(String.class);
        }
    }

    private abstract static class AbstractAliasColumnFactory implements DisplayColumnFactory
    {
        private final ColumnInfo _aliasColumn;

        public AbstractAliasColumnFactory(ColumnInfo aliasColumn)
        {
            _aliasColumn = aliasColumn;
        }

        @Override
        public DisplayColumn createRenderer(ColumnInfo colInfo)
        {
            return new DataColumn(_aliasColumn)
            {
                @Override
                public Object getValue(RenderContext ctx)
                {
                    Object val = super.getValue(ctx);

                    if (val != null)
                    {
                        Collection<String> aliases = getAliases(String.valueOf(val));
                        if (!aliases.isEmpty())
                            return String.join(",", aliases);
                    }
                    return "";
                }
            };
        }

        abstract Collection<String> getAliases(String lsid);
    }

    protected static class NameFromLsidDataColumn extends TsvDataHandler.ExportDataColumn
    {
        protected NameFromLsidDataColumn(ColumnInfo col) { super(col); }

        @Override
        public Object getValue(RenderContext ctx)
        {
            String lsid = (String) super.getValue(ctx);
            if (lsid == null)
                return null;

            String[] parts = lsid.split(":");
            if (parts.length == 0)
                return null;

            return parts[parts.length-1];
        }
    }

    // similar to XarExporter.relativizeLSIDPropertyValue but for columns
    private static class ExportLsidDataColumn extends TsvDataHandler.ExportDataColumn
    {
        private final LSIDRelativizer.RelativizedLSIDs relativizedLSIDs;

        private ExportLsidDataColumn(ColumnInfo col, LSIDRelativizer.RelativizedLSIDs relativizedLSIDs)
        {
            super(col);
            this.relativizedLSIDs = relativizedLSIDs;
        }

        @Override
        public Object getValue(RenderContext ctx)
        {
            Object o = super.getValue(ctx);
            if (o instanceof String s)
            {
                assert Lsid.isLsid(s);
                // UNDONE: This always generates the ${AutoFileLSID} when using FOLDER_RELATIVE!! why do we do that!?!
                return relativizedLSIDs.relativize(s);
            }

            return o;
        }
    }

    /**
     * Export context to help manage both sample type and data class exports.
     */
    public static class ExpExportContext extends FolderExportContext
    {
        private boolean _sampleXarCreated;
        private boolean _dataClassXarCreated;

        public ExpExportContext(User user, Container c, Set<String> dataTypes, String format, LoggerGetter logger)
        {
            super(user, c, dataTypes, format, logger);
        }

        public boolean isSampleXarCreated()
        {
            return _sampleXarCreated;
        }

        public void setSampleXarCreated(boolean sampleXarCreated)
        {
            _sampleXarCreated = sampleXarCreated;
        }

        public boolean isDataClassXarCreated()
        {
            return _dataClassXarCreated;
        }

        public void setDataClassXarCreated(boolean dataClassXarCreated)
        {
            _dataClassXarCreated = dataClassXarCreated;
        }
    }
}
