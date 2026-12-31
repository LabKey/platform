/*
 * Copyright (c) 2020-2026 LabKey Corporation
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
import org.labkey.api.data.ColumnInfo;
import org.labkey.api.data.Container;
import org.labkey.api.data.DbScope;
import org.labkey.api.data.LookupResolutionType;
import org.labkey.api.data.TableInfo;
import org.labkey.api.dataiterator.DataIterator;
import org.labkey.api.dataiterator.DataIteratorContext;
import org.labkey.api.dataiterator.DetailedAuditLogDataIterator;
import org.labkey.api.dataiterator.WrapperDataIterator;
import org.labkey.api.exp.ExperimentException;
import org.labkey.api.exp.FileXarSource;
import org.labkey.api.exp.PropertyType;
import org.labkey.api.exp.XarContext;
import org.labkey.api.exp.XarFormatException;
import org.labkey.api.exp.XarSource;
import org.labkey.api.exp.api.ExpDataClass;
import org.labkey.api.exp.api.ExpMaterial;
import org.labkey.api.exp.api.ExpObject;
import org.labkey.api.exp.api.ExpSampleType;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.exp.api.SampleTypeService;
import org.labkey.api.exp.xar.LsidUtils;
import org.labkey.api.pipeline.PipelineJob;
import org.labkey.api.query.AbstractQueryUpdateService;
import org.labkey.api.query.BatchValidationException;
import org.labkey.api.query.QueryService;
import org.labkey.api.query.QueryUpdateService;
import org.labkey.api.query.UserSchema;
import org.labkey.api.query.ValidationException;
import org.labkey.api.reader.DataLoader;
import org.labkey.api.security.User;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.util.FileUtil;
import org.labkey.api.util.URLHelper;
import org.labkey.api.util.UnexpectedException;
import org.labkey.api.writer.VirtualFile;
import org.labkey.experiment.CompressedInputStreamXarSource;
import org.labkey.experiment.XarReader;
import org.labkey.experiment.api.SampleTypeServiceImpl;
import org.labkey.experiment.xar.FolderXarImporterFactory;
import org.labkey.experiment.xar.XarImportContext;
import org.labkey.vfs.FileLike;
import org.labkey.vfs.FileSystemLike;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.labkey.api.dataiterator.SimpleTranslator.getContainerFileRootPath;
import static org.labkey.api.dataiterator.SimpleTranslator.getFileRootSubstitutedFilePath;
import static org.labkey.api.exp.XarContext.XAR_JOB_ID_NAME;
import static org.labkey.experiment.api.SampleTypeServiceImpl.SampleChangeType.insert;
import static org.labkey.experiment.api.SampleTypeServiceImpl.SampleChangeType.update;
import static org.labkey.experiment.samples.AbstractExpFolderWriter.XAR_CROSS_FOLDER_RUNS_NAME;
import static org.labkey.experiment.samples.AbstractExpFolderWriter.XAR_RUNS_NAME;
import static org.labkey.experiment.samples.AbstractExpFolderWriter.XAR_RUNS_XML_NAME;

public abstract class AbstractExpFolderImporter implements FolderImporter
{
    protected abstract VirtualFile getXarDir(VirtualFile root);
    protected abstract void importDataFiles(FolderImportContext ctx, VirtualFile xarDir, List<ExpSampleType> sampleTypes, List<ExpDataClass> dataClasses, XarContext xarContext) throws IOException, SQLException;
    protected abstract boolean isXarTypesFile(String fileName);
    protected abstract boolean excludeTable(String tableName);

    @Override
    public String getDescription()
    {
        return getDataType().toLowerCase();
    }

    @Override
    public void process(@Nullable PipelineJob job, FolderImportContext ctx, VirtualFile root) throws Exception
    {
        VirtualFile xarDir = getXarDir(root);

        if (xarDir != null)
        {
            // #44384 Generate a relative Path object for the folder's VirtualFile
            FileLike xarDirPath = FileSystemLike.wrapFile(Path.of(xarDir.getLocation()).toAbsolutePath());
            FileLike typesXarFile = null;
            FileLike runsXarFile = null;
            boolean hasCrossFolderRuns = false;
            Logger log = ctx.getLogger();

            if (null != job)
                job.setStatus("IMPORT " + getDescription());
            log.info("Starting {}", getDescription());

            for (String file: xarDir.list())
            {
                if (isXarTypesFile(file))
                {
                    if (typesXarFile == null)
                        typesXarFile = xarDirPath.resolveChild(file);
                    else
                        log.error("More than one types XAR file found in the sample type directory: ", file);
                }
                else if (file.equalsIgnoreCase(XAR_RUNS_NAME) || file.equalsIgnoreCase(XAR_RUNS_XML_NAME))
                {
                    if (runsXarFile == null)
                        runsXarFile = xarDirPath.resolveChild(file);
                    else
                        log.error("More than one runs XAR file found in the sample type directory: ", file);
                }
                else if (file.equalsIgnoreCase(XAR_CROSS_FOLDER_RUNS_NAME))
                {
                    hasCrossFolderRuns = true;
                }
            }

            // push in an additional context so that other XAR Importers can share states
            XarImportContext xarCtx = XarImportContext.getOrAdd(ctx);
            xarCtx.setStrictValidateExistingSampleType(false);

            try (DbScope.Transaction transaction = ExperimentService.get().getSchema().getScope().ensureTransaction())
            {
                List<ExpSampleType> sampleTypes = new ArrayList<>();
                List<ExpDataClass> dataClasses = new ArrayList<>();
                XarContext xarContext;
                if (typesXarFile != null)
                {
                    XarReader typesReader = getXarReader(job, ctx, root, typesXarFile);
                    xarContext = typesReader.getXarSource().getXarContext();
                    typesReader.setStrictValidateExistingSampleType(xarCtx.isStrictValidateExistingSampleType());
                    typesReader.parseAndLoad(false, ctx.getAuditBehaviorType());
                    sampleTypes.addAll(typesReader.getSampleTypes());
                    dataClasses.addAll(typesReader.getDataClasses());
                }
                else
                {
                    log.info("No types XAR file to process.");
                    xarContext = getXarContext(job, ctx);
                }

                // GH Issue 1754: a subfolder's archive can have data files for the project's types
                Map<String, String> sampleTypeFiles = getDataFiles(xarDir, SampleTypeFolderWriter.SAMPLE_TYPE_PREFIX);
                sampleTypes.addAll(getExistingSampleTypes(ctx, sampleTypeFiles, sampleTypes));
                Map<String, String> dataClassFiles = getDataFiles(xarDir, DataClassFolderWriter.DATA_CLASS_PREFIX);
                dataClasses.addAll(getExistingTypes(ctx, dataClassFiles, dataClasses, c -> ExperimentService.get().getDataClasses(c, false)));
                // Not ||, so that both kinds of missing types are logged
                if (logMissingTypes(ctx, sampleTypeFiles, sampleTypes) | logMissingTypes(ctx, dataClassFiles, dataClasses))
                    xarCtx.setMissingTypes(true);

                // import any exported tsv data files
                importDataFiles(ctx, xarDir, sampleTypes, dataClasses, xarContext);

                // handle wiring up any derivation runs
                if (runsXarFile != null)
                {
                    log.info("Importing the runs XAR file: {}", runsXarFile.getName());
                    XarReader runsReader = getRunsReader(job, ctx, xarDir, runsXarFile, typesXarFile != null ? typesXarFile : runsXarFile);
                    // Otherwise it would create the missing types in this folder, including sources that the data class importer didn't find
                    runsReader.setLinkExistingOnly(xarCtx.isMissingTypes());
                    runsReader.parseAndLoad(false, ctx.getAuditBehaviorType());
                    xarCtx.getIncompleteTypeLsids().addAll(runsReader.getIncompleteTypeLsids());
                }

                boolean hasFinalStep = ctx.getImportedFolders() != null;
                if (!hasFinalStep)
                {
                    if (hasCrossFolderRuns)
                        log.warn("Lineage with parents or children in other folders was not imported: {}", XAR_CROSS_FOLDER_RUNS_NAME);

                    // handle aliquot rollup calculation for all sample types, this is a noop for the data class importer
                    for (ExpSampleType sampleType : sampleTypes)
                    {
                        int count = SampleTypeService.get().recomputeSampleTypeRollup(sampleType, ctx.getContainer());
                        SampleTypeServiceImpl.SampleChangeType reason = count > 0 ? update : insert;
                        SampleTypeServiceImpl.get().refreshSampleTypeMaterializedView(sampleType, reason);
                    }

                    // A required parent can be missing only because its run wasn't imported
                    if (!hasCrossFolderRuns)
                    {
                        List<String> errors = FolderLineageFinisher.getRequiredParentErrors(sampleTypes, dataClasses, xarCtx.getIncompleteTypeLsids(), List.of(ctx.getContainer().getId()));
                        if (!errors.isEmpty())
                            throw new IllegalArgumentException(String.join("\n", errors));
                    }
                }

                transaction.commit();

                // After the commit, since the final step also runs when a folder's import failed
                if (hasFinalStep)
                {
                    xarCtx.setJob(job);
                    xarCtx.getSampleTypes().addAll(sampleTypes);
                    xarCtx.getDataClasses().addAll(dataClasses);
                    if (hasCrossFolderRuns)
                        xarCtx.getCrossFolderRunDirs().add(xarDir);
                }
                log.info("Finished {}", getDescription());
            }
        }
    }

    /** Reads runs whose types can belong to the folder's project */
    static XarReader getRunsReader(@Nullable PipelineJob job, FolderImportContext ctx, VirtualFile xarDir, FileLike runsXarFile, FileLike logXarFile) throws Exception
    {
        XarSource runsXarSource;
        if (runsXarFile.getName().toLowerCase().endsWith(".xar.xml"))
            runsXarSource = new FileXarSource(runsXarFile, job, ctx.getContainer(), ctx.getXarJobIdContext());
        else
        {
            FileLike logFile = logXarFile.exists() ? CompressedInputStreamXarSource.getLogFileFor(logXarFile) : null;
            runsXarSource = new CompressedInputStreamXarSource(xarDir.getInputStream(runsXarFile.getName()), runsXarFile, logFile, job, ctx.getUser(), ctx.getContainer(), ctx.getXarJobIdContext());
        }
        try
        {
            runsXarSource.init();
        }
        catch (Exception e)
        {
            ctx.getLogger().error("Failed to initialize runs XAR source", e);
            throw e;
        }
        XarReader runsReader = new FolderXarImporterFactory.FolderExportXarReader(runsXarSource, job, ctx);
        runsReader.setStrictValidateExistingSampleType(XarImportContext.getOrAdd(ctx).isStrictValidateExistingSampleType());
        runsReader.setResolveTypesFromProject(true);
        return runsReader;
    }

    /** Data file name without its prefix, as generated by getDataFileKey(), to the full file name */
    protected static Map<String, String> getDataFiles(VirtualFile dir, String prefix)
    {
        Map<String, String> dataFiles = new HashMap<>();
        for (String file : dir.list())
        {
            if (file.toLowerCase().endsWith(".tsv") && file.startsWith(prefix))
                dataFiles.put(FileUtil.getBaseName(file.substring(prefix.length()) + ".tsv"), file);
        }
        return dataFiles;
    }

    // tsv file name will have been generated from a sanitized table name
    private static String getDataFileKey(ExpObject type)
    {
        return FileUtil.makeLegalName(type.getName() + ".tsv");
    }

    /** The project that a subfolder belongs to, or null for a project */
    private static @Nullable Container getParentProject(Container c)
    {
        Container project = c.getProject();
        return c.equals(project) ? null : project;
    }

    protected static List<ExpSampleType> getExistingSampleTypes(FolderImportContext ctx, Map<String, String> dataFiles, List<ExpSampleType> loadedTypes)
    {
        return getExistingTypes(ctx, dataFiles, loadedTypes, c -> SampleTypeService.get().getSampleTypes(c, false));
    }

    /** The types for the data files that don't belong to a loaded type, from the folder itself or else its project */
    private static <T extends ExpObject> List<T> getExistingTypes(FolderImportContext ctx, Map<String, String> dataFiles, List<T> loadedTypes, Function<Container, Collection<? extends T>> typesFn)
    {
        Set<String> unmatched = new HashSet<>(dataFiles.keySet());
        loadedTypes.forEach(type -> unmatched.remove(getDataFileKey(type)));
        if (unmatched.isEmpty())
            return List.of();

        List<T> candidates = new ArrayList<>(typesFn.apply(ctx.getContainer()));
        Container project = getParentProject(ctx.getContainer());
        if (project != null && project.hasPermission(ctx.getUser(), ReadPermission.class))
            candidates.addAll(typesFn.apply(project));

        return candidates.stream().filter(type -> unmatched.remove(getDataFileKey(type))).toList();
    }

    /** @return true if any data file's type is missing */
    private static boolean logMissingTypes(FolderImportContext ctx, Map<String, String> dataFiles, List<? extends ExpObject> types)
    {
        Set<String> missing = new TreeSet<>(dataFiles.keySet());
        types.forEach(type -> missing.remove(getDataFileKey(type)));
        for (String key : missing)
            ctx.getLogger().error("Skipping data file {}. Its type was not found in {} or a parent project.", dataFiles.get(key), ctx.getContainer().getPath());
        return !missing.isEmpty();
    }

    protected XarContext getXarContext(@Nullable PipelineJob job, FolderImportContext ctx)
    {
        return new XarContext(getDescription(), ctx.getContainer(), ctx.getUser(), job == null ? getDummyPipelineJob(ctx) : job, ctx.getXarJobIdContext());
    }

    protected XarReader getXarReader(@Nullable PipelineJob job, FolderImportContext ctx, VirtualFile root, FileLike typesXarFile) throws IOException, ExperimentException
    {
        VirtualFile xarDir = getXarDir(root);
        Logger log = ctx.getLogger();

        FileLike logFile = null;
        // we don't need the log file in cases where the xarFile is a virtual file and not in the file system
        if (typesXarFile.exists())
            logFile = CompressedInputStreamXarSource.getLogFileFor(typesXarFile);

        if (job == null)
        {
            // need to fake up a job for the XarReader
            job = getDummyPipelineJob(ctx);
        }

        XarSource typesXarSource;

        if (typesXarFile.getName().toLowerCase().endsWith(".xar.xml"))
            typesXarSource = new FileXarSource(typesXarFile, job, ctx.getContainer(), ctx.getXarJobIdContext());
        else
            typesXarSource = new CompressedInputStreamXarSource(xarDir.getInputStream(typesXarFile.getName()), typesXarFile, logFile, job, ctx.getUser(), ctx.getContainer(), ctx.getXarJobIdContext());
        try
        {
            typesXarSource.init();
        }
        catch (Exception e)
        {
            log.error("Failed to initialize types XAR source", e);
            throw(e);
        }
        return new FolderXarImporterFactory.FolderExportXarReader(typesXarSource, job, ctx);
    }

    protected PipelineJob getDummyPipelineJob(FolderImportContext ctx)
    {
        return new PipelineJob()
        {
            @Override
            public User getUser()
            {
                return ctx.getUser();
            }

            @Override
            public Container getContainer()
            {
                return ctx.getContainer();
            }

            @Override
            public synchronized Logger getLogger()
            {
                return ctx.getLogger();
            }

            @Override
            public URLHelper getStatusHref()
            {
                return null;
            }

            @Override
            public String getDescription()
            {
                return "Sample Type and Data Class XAR Import";
            }
        };
    }

    protected void importTsvData(FolderImportContext ctx, XarContext xarContext, String schemaName, List<? extends ExpObject> expObjects,
                                 Map<String, String> dataFileMap, VirtualFile dir, boolean fileRequired, boolean isUpdate) throws IOException, SQLException
    {
        Logger log = ctx.getLogger();
        UserSchema userSchema = QueryService.get().getUserSchema(ctx.getUser(), ctx.getContainer(), schemaName);
        if (userSchema != null)
        {
            Map<String, String> xarJobIdContext = ctx.getXarJobIdContext();
            if (xarJobIdContext != null)
                xarContext.addSubstitution(XAR_JOB_ID_NAME, xarJobIdContext.get(XAR_JOB_ID_NAME));

            for (ExpObject expObject : expObjects)
            {
                String tableName = expObject.getName();
                String fileName = getDataFileKey(expObject);
                if (dataFileMap.containsKey(fileName))
                {
                    String dataFileName = dataFileMap.get(fileName);
                    TableInfo tinfo = userSchema.getTable(tableName);
                    if (tinfo != null)
                    {
                        log.info("Importing data file: {}", dataFileName);
                        try (InputStream is = dir.getInputStream(dataFileName))
                        {
                            if (null != is)
                            {
                                BatchValidationException errors = new BatchValidationException();
                                DataLoader loader = DataLoader.get().createLoader(dataFileName, null, is, true, null, null);

                                QueryUpdateService qus = tinfo.getUpdateService();
                                if (qus != null)
                                {
                                    DataIteratorContext context = new DataIteratorContext(errors);
                                    context.setInsertOption(QueryUpdateService.InsertOption.MERGE);
                                    context.putConfigParameter(QueryUpdateService.ConfigParameters.SkipInsertOptionValidation, Boolean.TRUE); // allow merge during folder import, needed for eval data loading
                                    context.setLookupResolutionType(LookupResolutionType.alternateThenPrimaryKey);
                                    ((AbstractQueryUpdateService)qus).setAttachmentDirectory(dir.getDir(tableName));
                                    Map<Enum, Object> options = new HashMap<>();
                                    try
                                    {
                                        options.put(DetailedAuditLogDataIterator.AuditConfigs.AuditBehavior, ctx.getAuditBehaviorType());
                                    }
                                    catch (Exception e)
                                    {
                                        log.error("Unable to get audit behavior for import. Default behavior will be used.");
                                    }
                                    options.put(SampleTypeService.ConfigParameters.DeferAliquotRuns, true);
                                    if (isUpdate)
                                        options.put(QueryUpdateService.ConfigParameters.SkipRequiredFieldValidation, true);
                                    options.put(ExperimentService.QueryOptions.DeferRequiredLineageValidation, true);
                                    options.put(ExperimentService.QueryOptions.UseProvidedLsidForXarImport, !isUpdate);
                                    context.setConfigParameters(options);

                                    DataIterator data = new ResolveLsidAndFileLinkDataIterator(loader.getDataIterator(context), xarContext, expObject instanceof ExpDataClass ? "DataClass" : ExpMaterial.DEFAULT_CPAS_TYPE, tinfo);
                                    int count = qus.loadRows(ctx.getUser(), ctx.getContainer(), data, context, null);
                                    log.info("Imported a total of {} rows into : {}", count, tableName);

                                    if (context.getErrors().hasErrors())
                                    {
                                        for (ValidationException error : context.getErrors().getRowErrors())
                                            log.error(error.getMessage());
                                    }
                                }
                                else
                                    log.error("Unable to import TSV data for {}. Could not find query update service for table {}.", dataFileName, tableName);
                            }
                        }
                    }
                    else
                    {
                        log.error("Failed to find table '{}.{}' to import data file: {}", schemaName, tableName, dataFileName);
                    }
                }
                else if (fileRequired && !excludeTable(tableName))
                {
                    log.error("Unable to import TSV data for table {}. File not found.", tableName);
                }
            }
        }
        else
        {
            log.error("Could not find {} schema.", schemaName);
        }
    }

    private static class ResolveLsidAndFileLinkDataIterator extends WrapperDataIterator
    {
        final XarContext _xarContext;
        final String _baseType;
        int _lsidColumnIndex = -1;
        Supplier<Object> _lsidTemplateSupplier = null;
        Supplier<Object> _lsidResolvedSupplier = null;
        final String _fileRootPath;
        Set<Integer> _fileColumnIndexes = new HashSet<>();

        ResolveLsidAndFileLinkDataIterator(DataIterator delegate, XarContext xarContext, String baseType, @NotNull TableInfo tinfo)
        {
            super(delegate);
            _xarContext = xarContext;
            _baseType = baseType;

            for (int i=1 ; i<=delegate.getColumnCount() ; i++)
            {
                if ("lsid".equalsIgnoreCase(delegate.getColumnInfo(i).getName()))
                {
                    _lsidColumnIndex = i;
                    _lsidTemplateSupplier = delegate.getSupplier(i);
                    _lsidResolvedSupplier = () -> {
                        try
                        {
                            return LsidUtils.resolveLsidFromTemplate((String)_lsidTemplateSupplier.get(), _xarContext, _baseType);
                        }
                        catch (XarFormatException xfe)
                        {
                            throw UnexpectedException.wrap(xfe);
                        }
                    };
                }
                else
                {
                    ColumnInfo column = tinfo.getColumn(delegate.getColumnInfo(i).getFieldKey());
                    if (column != null && PropertyType.FILE_LINK == column.getPropertyType())
                        _fileColumnIndexes.add(i);
                }
            }


            String fileRootPath = null;
            if (!_fileColumnIndexes.isEmpty())
                fileRootPath = getContainerFileRootPath(xarContext.getContainer());
            _fileRootPath = fileRootPath;

        }

        @Override
        public Supplier<Object> getSupplier(int i)
        {
            if (i==_lsidColumnIndex)
                return _lsidResolvedSupplier;

            if (_fileColumnIndexes.contains(i))
                return () -> get(i);

            return _delegate.getSupplier(i);
        }

        @Override
        public Object get(int i)
        {
            if (i==_lsidColumnIndex)
                return _lsidResolvedSupplier.get();

            Object value = _delegate.get(i);
            if (_fileColumnIndexes.contains(i))
            {
                if (value instanceof String filePath)
                    return getFileRootSubstitutedFilePath(filePath, _fileRootPath);
            }
            return value;
        }
    }
}
