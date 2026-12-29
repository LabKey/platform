/*
 * Copyright (c) 2011-2026 LabKey Corporation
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

import org.apache.commons.beanutils.ConversionException;
import org.apache.commons.beanutils.ConvertUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.json.JSONArray;
import org.labkey.api.action.ApiUsageException;
import org.labkey.api.assay.actions.AssayRunUploadForm;
import org.labkey.api.assay.pipeline.AssayRunAsyncContext;
import org.labkey.api.assay.pipeline.AssayUploadPipelineJob;
import org.labkey.api.assay.sample.AssaySampleLookupContext;
import org.labkey.api.assay.transform.DataTransformService;
import org.labkey.api.assay.transform.PendingFileAudit;
import org.labkey.api.assay.transform.PreparedTransform;
import org.labkey.api.assay.transform.TransformDataHandler;
import org.labkey.api.assay.transform.TransformResult;
import org.labkey.api.collections.LongHashMap;
import org.labkey.api.audit.TransactionAuditProvider;
import org.labkey.api.data.ColumnInfo;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.ConvertHelper;
import org.labkey.api.data.DbScope;
import org.labkey.api.data.ExpDataFileConverter;
import org.labkey.api.data.ForeignKey;
import org.labkey.api.data.RemapCache;
import org.labkey.api.data.validator.ColumnValidator;
import org.labkey.api.data.validator.ColumnValidators;
import org.labkey.api.dataiterator.DataIteratorBuilder;
import org.labkey.api.exp.ExperimentDataHandler;
import org.labkey.api.exp.ExperimentException;
import org.labkey.api.exp.Lsid;
import org.labkey.api.exp.ObjectProperty;
import org.labkey.api.exp.OntologyManager;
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
import org.labkey.api.exp.api.ExpRunItem;
import org.labkey.api.exp.api.ExpSampleType;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.exp.api.ProvenanceService;
import org.labkey.api.exp.api.SampleTypeService;
import org.labkey.api.exp.property.DomainProperty;
import org.labkey.api.exp.property.Lookup;
import org.labkey.api.exp.property.ValidatorContext;
import org.labkey.api.pipeline.PipelineService;
import org.labkey.api.pipeline.PipelineValidationException;
import org.labkey.api.query.AbstractQueryUpdateService;
import org.labkey.api.query.BatchValidationException;
import org.labkey.api.query.PropertyValidationError;
import org.labkey.api.query.QueryService;
import org.labkey.api.query.SimpleValidationError;
import org.labkey.api.query.ValidationError;
import org.labkey.api.query.ValidationException;
import org.labkey.api.security.User;
import org.labkey.api.security.permissions.InsertPermission;
import org.labkey.api.security.permissions.DeletePermission;
import org.labkey.api.security.permissions.UpdatePermission;
import org.labkey.api.study.assay.ParticipantVisitResolver;
import org.labkey.api.study.assay.ParticipantVisitResolverType;
import org.labkey.api.util.FileUtil;
import org.labkey.api.util.Pair;
import org.labkey.api.util.UnexpectedException;
import org.labkey.api.view.HttpView;
import org.labkey.api.view.NotFoundException;
import org.labkey.api.view.UnauthorizedException;
import org.labkey.api.view.ViewBackgroundInfo;
import org.labkey.api.workflow.WorkflowService;
import org.labkey.api.writer.ContainerUser;
import org.labkey.vfs.FileLike;
import org.labkey.vfs.FileSystemLike;

import java.io.File;
import java.io.FileFilter;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.Lock;
import java.util.stream.Collectors;

import static java.util.Collections.unmodifiableCollection;
import static org.labkey.api.assay.AssayFileWriter.TEMP_DIR_NAME;

public class DefaultAssayRunCreator<ProviderType extends AbstractAssayProvider> implements AssayRunCreator<ProviderType>
{
    private static final Logger LOG = LogManager.getLogger(DefaultAssayRunCreator.class);
    public static final String CROSS_RUN_DATA_INPUT_ROLE = "cross run input";

    private final ProviderType _provider;

    public DefaultAssayRunCreator(ProviderType provider)
    {
        _provider = provider;
    }

    /** Records transform output prepared before the transaction, or runs the scripts now if none was. */
    public TransformResult transform(AssayRunUploadContext<ProviderType> context, ExpRun run) throws ValidationException
    {
        PreparedTransform prepared = context.getPreparedTransform();
        if (prepared != null)
        {
            context.setPreparedTransform(null);
            return DataTransformService.get().recordTransform(context, run, prepared);
        }
        return DataTransformService.get().transformAndValidate(context, run, DataTransformService.TransformOperation.INSERT);
    }

    @Override
    public @Nullable PreparedTransform prepareTransform(AssayRunUploadContext<ProviderType> context) throws ExperimentException, ValidationException
    {
        if (!hasTransformBeforeRun(context))
            return null;

        context.init();
        return prepareTransformAfterInit(context);
    }

    private PreparedTransform prepareTransformAfterInit(AssayRunUploadContext<ProviderType> context) throws ExperimentException, ValidationException
    {
        Map<DomainProperty, String> allProperties = new HashMap<>(context.getRunProperties());
        allProperties.putAll(context.getBatchProperties());

        // Collecting the inputs saves posted files, whose audit events belong to the import transaction that isn't open yet
        List<PendingFileAudit> fileAudits = new ArrayList<>();
        context.setPendingFileAudits(fileAudits);
        Map<ExpData, String> resolverInputs = new HashMap<>();
        PreparedTransform prepared;
        try
        {
            ParticipantVisitResolverType resolverType = findResolverType(allProperties);
            if (resolverType != null)
                resolverType.configureRun(context, null, resolverInputs);
            Map<ExpData, String> inputDatas = new HashMap<>(resolverInputs);
            addInputDatas(context, inputDatas);
            prepared = runTransformBeforeRun(context, inputDatas.keySet());
        }
        catch (Exception e)
        {
            PreparedTransform.addFileAuditEventsForRemainingFiles(context.getUser(), fileAudits);
            throw e;
        }
        finally
        {
            context.setPendingFileAudits(null);
        }
        prepared.holdFileAudits(context.getUser(), fileAudits);
        // Run creation reuses these rather than resolving again, since a thaw list resolver writes a new file each time
        prepared.setResolverDataInputs(resolverInputs);
        return prepared;
    }

    private @Nullable ParticipantVisitResolverType findResolverType(Map<DomainProperty, String> allProperties)
    {
        return allProperties.entrySet().stream()
            .filter(entry -> entry.getKey().getName().equals(AbstractAssayProvider.PARTICIPANT_VISIT_RESOLVER_PROPERTY_NAME))
            .findFirst()
            .map(entry -> AbstractAssayProvider.findType(entry.getValue(), getProvider().getParticipantVisitResolverTypes()))
            .orElse(null);
    }

    private boolean hasTransformBeforeRun(AssayRunUploadContext<ProviderType> context)
    {
        return context.getProvider().isTransformBeforeRunSupported(context.getProtocol())
            && !context.getProvider().getValidationAndAnalysisScripts(context.getProtocol(), AssayProvider.Scope.ALL).isEmpty()
            && context.supportsPreparedTransform()
            && context.getPreparedTransform() == null;
    }

    private PreparedTransform runTransformBeforeRun(AssayRunUploadContext<ProviderType> context, Collection<ExpData> inputDatas) throws ExperimentException, ValidationException
    {
        if (ExperimentService.get().getSchema().getScope().isTransactionActive())
            throw new IllegalStateException("Transform scripts must run before the import transaction is opened");

        // No import lock: script callbacks into the server may need it
        PreparedTransform prepared = null;
        try
        {
            prepared = DataTransformService.get().executeTransform(context, null, inputDatas, DataTransformService.TransformOperation.INSERT);
        }
        finally
        {
            // Issue 51300: this runs outside saveExperimentRun's cleanup, so drop the primary file of a failed import here
            if (prepared == null)
                cleanPrimaryFile(context);
        }
        context.setPreparedTransform(prepared);
        return prepared;
    }

    /** Issue 26811: If we don't have a view, assume that we are on a background job thread already. */
    public static boolean isBackgroundImport(AssayProvider provider, ExpProtocol protocol, boolean forceAsync)
    {
        return forceAsync || (provider.isBackgroundUpload(protocol) && HttpView.hasCurrentView());
    }

    /** Queueing a background job only writes the batch and job rows; the import itself takes the lock when the job runs. */
    public static Lock[] protocolImportLocks(boolean importInBackground)
    {
        return importInBackground ? new Lock[0] : new Lock[] { ExperimentService.get().getProtocolImportLock() };
    }

    /** Batch must belong to the import's folder and protocol; same message for missing or foreign ids. */
    public static @Nullable ExpExperiment resolveBatch(AssayRunUploadContext<?> context, @Nullable Long batchId)
    {
        return resolveBatch(context.getContainer(), context.getUser(), context.getProtocol(), batchId);
    }

    public static @Nullable ExpExperiment resolveBatch(Container container, User user, ExpProtocol protocol, @Nullable Long batchId)
    {
        // JSON optLong yields 0 when absent, which has always meant "new batch"
        if (batchId == null || batchId <= 0)
            return null;
        ExpExperiment batch = ExperimentService.get().getExpExperiment(batchId);
        // Older run groups have no batch protocol; addRuns accepts them
        if (batch == null || !container.equals(batch.getContainer()) || (batch.getBatchProtocol() != null && !protocol.equals(batch.getBatchProtocol())))
            throw new NotFoundException("Batch " + batchId + " could not be found.");
        if (!batch.getContainer().hasPermission(user, InsertPermission.class))
            throw new UnauthorizedException("You do not have permission to add runs to batch " + batchId);
        return batch;
    }

    /** Run being re-imported must belong to the import's folder and protocol. */
    public static @Nullable ExpRun resolveReplacedRun(AssayRunUploadContext<?> context)
    {
        return resolveReplacedRun(context.getContainer(), context.getUser(), context.getProtocol(), context.getProvider(), context.getReRunId());
    }

    public static @Nullable ExpRun resolveReplacedRun(Container container, User user, ExpProtocol protocol, AssayProvider provider, @Nullable Long reRunId)
    {
        if (reRunId == null || reRunId <= 0)
            return null;
        ExpRun run = ExperimentService.get().getExpRun(reRunId);
        if (run == null || !container.equals(run.getContainer()) || !protocol.equals(run.getProtocol()))
            throw new NotFoundException("Run " + reRunId + " could not be found.");
        // ReRunAndDelete deletes the old run on save
        if (provider.getReRunSupport() == AssayProvider.ReRunSupport.ReRunAndDelete &&
                !run.getContainer().hasPermission(user, DeletePermission.class))
            throw new UnauthorizedException("You do not have permission to delete run " + reRunId);
        // Only ReRunAndReplace marks the old run as replaced
        if (provider.getReRunSupport() != AssayProvider.ReRunSupport.ReRunAndReplace)
            return run;
        if (!run.getContainer().hasPermission(user, UpdatePermission.class))
            throw new UnauthorizedException("You do not have permission to replace run " + reRunId);
        if (run.getReplacedByRun() != null)
            throw new NotFoundException("Run " + reRunId + " has already been replaced.");
        return run;
    }

    /**
     * Create and save an experiment run synchronously or asynchronously in a background job depending upon the assay design.
     *
     * @param context The context used to create and save the batch and run.
     * @param batchId if not null, the run group that's already created for this batch. If null, a new one will be created.
     * @return Pair of batch and run that were inserted.  ExpBatch will not be null, but ExpRun may be null when inserting the run async.
     */
    @Override
    public Pair<ExpExperiment, ExpRun> saveExperimentRun(
            AssayRunUploadContext<ProviderType> context,
            @Nullable Long batchId,
            boolean forceAsync,
            Map<TransactionAuditProvider.TransactionDetail, Object> transactionDetails
    ) throws ExperimentException, ValidationException
    {
        ExpExperiment exp = resolveBatch(context, batchId);
        resolveReplacedRun(context);

        AssayProvider provider = context.getProvider();
        ExpProtocol protocol = context.getProtocol();
        ExpRun run = null;
        // Check if assay protocol is configured to import in the background.
        boolean importInBackground = isBackgroundImport(provider, protocol, forceAsync);
        DbScope scope = ExperimentService.get().getSchema().getScope();

        // Callers that open their own transaction prepare the transform before it; init() would delete its output files
        PreparedTransform prepared = null;
        if (context.getPreparedTransform() == null)
        {
            context.init();
            if (!importInBackground && !scope.isTransactionActive() && hasTransformBeforeRun(context))
                prepared = prepareTransformAfterInit(context);
        }

        try (PreparedTransform ignored = prepared; DbScope.Transaction transaction = scope.ensureTransaction(protocolImportLocks(importInBackground)))
        {
            TransactionAuditProvider.TransactionAuditEvent auditEvent = transaction.getAuditEvent();
            if (auditEvent == null)
            {
                auditEvent = AbstractQueryUpdateService.createTransactionAuditEvent(context.getContainer(), context.getReRunId() == null ? QueryService.AuditAction.UPDATE : QueryService.AuditAction.INSERT, transactionDetails);
                AbstractQueryUpdateService.addTransactionAuditEvent(transaction, context.getUser(), auditEvent);
            }
            if (!importInBackground)
            {
                if ((Object) context.getUploadedData().get(AssayDataCollector.PRIMARY_FILE) instanceof File errFile)
                {
                    throw new ClassCastException("FileLike expected: " + errFile + " context: " + context.getClass() + " " + context);
                }
                FileLike primaryFile = context.getUploadedData().get(AssayDataCollector.PRIMARY_FILE);
                if (primaryFile != null)
                    auditEvent.addDetail(TransactionAuditProvider.TransactionDetail.ImportFileName, primaryFile.getName());
                run = AssayService.get().createExperimentRun(context.getName(), context.getContainer(), protocol, primaryFile);
                run.setComments(context.getComments());
                run.setWorkflowTaskId(context.getWorkflowTaskId());

                exp = saveExperimentRun(context, exp, run, false, transactionDetails);

                // re-fetch the run after it has been fully constructed
                run = ExperimentService.get().getExpRun(run.getRowId());

                context.uploadComplete(run);
            }
            else
            {
                context.uploadComplete(null);
                context.setTransactionAuditId(transaction.getAuditId());
                FileLike primaryFile = context.getUploadedData().get(AssayDataCollector.PRIMARY_FILE);
                if (primaryFile != null)
                    auditEvent.addDetail(TransactionAuditProvider.TransactionDetail.ImportFileName, primaryFile.getName());
                auditEvent.addDetail(TransactionAuditProvider.TransactionDetail.ImportOptions, "BackgroundImport");
                exp = saveExperimentRunAsync(context, exp);
            }
            transaction.commit();
        }

        return Pair.of(exp, run);
    }

    private ExpExperiment saveExperimentRunAsync(AssayRunUploadContext<ProviderType> context, @Nullable ExpExperiment batch) throws ExperimentException
    {
        try
        {
            // Whether we need to save batch properties
            boolean forceSaveBatchProps = false;
            if (batch == null)
            {
                // No batch yet, so make one
                batch = AssayService.get().createStandardBatch(context.getContainer(), null, context.getProtocol());
                batch.save(context.getUser());
                // It's brand new, so we need to eventually set its properties
                forceSaveBatchProps = true;
            }

            // Queue up a pipeline job to do the actual import in the background
            ViewBackgroundInfo info = new ViewBackgroundInfo(context.getContainer(), context.getUser(), context.getActionURL());

            FileLike primaryFile = context.getUploadedData().get(AssayDataCollector.PRIMARY_FILE);
            // Check if the primary file from the previous import is no longer present for a re-run
            if (primaryFile == null && !context.getUploadedData().isEmpty())
            {
                // Choose another file as the primary
                primaryFile = context.getUploadedData().entrySet().iterator().next().getValue();
            }
            if (primaryFile == null)
                throw new ExperimentException("A background assay import requires a data file");
            AssayRunAsyncContext asyncContext = context.getProvider().createRunAsyncContext(context);
            final AssayUploadPipelineJob<ProviderType> pipelineJob = new AssayUploadPipelineJob<>(
                asyncContext,
                info,
                batch,
                forceSaveBatchProps,
                PipelineService.get().getPipelineRootSetting(context.getContainer()),
                primaryFile
            );

            context.setPipelineJobGUID(pipelineJob.getJobGUID());

            AssayResultsFileWriter<AssayRunUploadContext<ProviderType>> resultsFileWriter = new AssayResultsFileWriter<>(context.getProtocol(), null, pipelineJob.getJobGUID());
            resultsFileWriter.savePostedFiles(context);

            // Don't queue the job until the transaction is committed, since otherwise the thread
            // that's running the job might start before it can access the job's row in the database.
            ExperimentService.get().getSchema().getScope().addCommitTask(() -> {
                try
                {
                    PipelineService.get().queueJob(pipelineJob, asyncContext.getJobNotificationProvider());
                }
                catch (PipelineValidationException e)
                {
                    throw UnexpectedException.wrap(e);
                }
            }, DbScope.CommitTaskOption.POSTCOMMIT);
        }
        catch (IOException e)
        {
            throw new ExperimentException(e);
        }

        return batch;
    }

    /**
     * @param batch if not null, the run group that's already created for this batch. If null, a new one needs to be created
     * @param run The run to save
     * @return the run and batch that were inserted
     */
    @Override
    public ExpExperiment saveExperimentRun(
        final AssayRunUploadContext<ProviderType> context,
        @Nullable ExpExperiment batch,
        @NotNull ExpRun run,
        boolean forceSaveBatchProps,
        @Nullable Map<TransactionAuditProvider.TransactionDetail, Object> transactionDetails
    ) throws ExperimentException, ValidationException
    {
        context.setAutoFillDefaultResultColumns(run.getRowId() > 0); // need to setAutoFillDefaultResultColumns before run is saved

        final Container container = context.getContainer();

        Map<ExpMaterial, String> inputMaterials = new HashMap<>();
        Map<ExpData, String> inputDatas = new HashMap<>();
        Map<ExpMaterial, String> outputMaterials = new HashMap<>();
        Map<ExpData, String> outputDatas = new HashMap<>();
        Map<ExpData, String> transformedDatas = new HashMap<>();

        Map<DomainProperty, String> runProperties = context.getRunProperties();
        Map<String, Object> unresolvedRunProperties = context.getUnresolvedRunProperties();
        Map<DomainProperty, String> batchProperties = context.getBatchProperties();

        Map<DomainProperty, String> allProperties = new HashMap<>();
        allProperties.putAll(runProperties);
        allProperties.putAll(batchProperties);

        ParticipantVisitResolverType resolverType = findResolverType(allProperties);
        PreparedTransform preparedBeforeRun = context.getPreparedTransform();
        if (preparedBeforeRun != null && preparedBeforeRun.getResolverDataInputs() != null)
            inputDatas.putAll(preparedBeforeRun.getResolverDataInputs());
        else if (resolverType != null)
            resolverType.configureRun(context, run, inputDatas);
        addInputDatas(context, inputDatas);

        // TODO: Share these RemapCache and materialCache instances with AbstractAssayTsvDataHandler.checkData and ExpressionMatrixDataHandler.importFile
        // Cache of resolved alternate lookup keys -> rowId
        final RemapCache cache = new RemapCache(true);
        // Cache of rowId -> ExpMaterial
        final Map<Long, ExpMaterial> materialCache = new LongHashMap<>();

        addInputMaterials(context, inputMaterials, cache, materialCache);
        addOutputMaterials(context, outputMaterials, cache, materialCache);
        addOutputDatas(context, inputDatas, outputDatas);

        boolean success = false;
        DbScope scope = ExperimentService.get().getSchema().getScope();
        PreparedTransform prepared = null;
        if (!scope.isTransactionActive() && hasTransformBeforeRun(context))
            prepared = runTransformBeforeRun(context, inputDatas.keySet());

        try (PreparedTransform ignored = prepared; DbScope.Transaction transaction = scope.ensureTransaction(ExperimentService.get().getProtocolImportLock()))
        {
            if (transaction.getAuditId() == null)
            {
                var auditAction = context.getReRunId() == null ? QueryService.AuditAction.UPDATE : QueryService.AuditAction.INSERT;
                if (context.getTransactionAuditId() != null)
                {
                    var auditEvent = new TransactionAuditProvider.TransactionAuditEvent(container, auditAction, context.getTransactionAuditId());
                    transaction.setAuditEvent(auditEvent);
                }
                else
                {
                    var auditEvent = AbstractQueryUpdateService.createTransactionAuditEvent(container, auditAction, transactionDetails);
                    AbstractQueryUpdateService.addTransactionAuditEvent(transaction, context.getUser(), auditEvent);
                }
            }
            if (preparedBeforeRun != null)
                preparedBeforeRun.recordFileAuditEvents(transaction);

            // Kanban 2260: sync, background and upload wizard imports all save here. Whether the run is new to its task is
            // read before the save; the limit is checked just before commit, so its job lock isn't held through the data load.
            WorkflowService workflowService = WorkflowService.get();
            Long workflowTaskId = workflowService == null ? null : run.getWorkflowTaskId();
            boolean addsTaskRun = workflowTaskId != null && WorkflowService.addsTaskRun(workflowTaskId, run.getRowId() > 0 ? run.getRowId() : null,
                    getProvider().getReRunSupport() == AssayProvider.ReRunSupport.ReRunAndReplace ? context.getReRunId() : null);

            boolean saveBatchProps = forceSaveBatchProps;

            // Add any material/data inputs related to the specimen IDs, etc in the incoming data.
            // Some subclasses may actually create ExpMaterials or do other database changes, so do this inside the
            // overall transaction
            resolveParticipantVisits(context, inputMaterials, inputDatas, outputMaterials, outputDatas, allProperties, resolverType);

            // Check for circular inputs/outputs
            checkForCycles(inputMaterials, outputMaterials);
            checkForCycles(inputDatas, outputDatas);

            // Create the batch, if needed
            if (batch == null)
            {
                // Make sure that we have a batch to associate with this run
                batch = AssayService.get().createStandardBatch(run.getContainer(), null, context.getProtocol());
                batch.save(context.getUser());
                saveBatchProps = true;
            }
            run.save(context.getUser());
            // Add the run to the batch so that we can find it when we're loading the data files
            batch.addRuns(context.getUser(), run);
            assert batch.equals(run.getBatch()) : "Run's batch should be the current batch";

            ViewBackgroundInfo info = new ViewBackgroundInfo(context.getContainer(), context.getUser(), context.getActionURL());
            XarContext xarContext = new AssayUploadXarContext("Simple Run Creation", context);

            run = ExperimentService.get().saveSimpleExperimentRun(
                run,
                inputMaterials,
                inputDatas,
                outputMaterials,
                outputDatas,
                transformedDatas,
                info,
                context.getLogger() != null ? context.getLogger() : LOG,
                false
            );

            // handle data transformation
            TransformResult transformResult = transform(context, run);

            if (transformResult.getWarnings() != null && context instanceof AssayRunUploadForm<ProviderType> uploadForm)
            {
                context.setTransformResult(transformResult);
                uploadForm.setName(run.getName());
                uploadForm.setComments(run.getComments());
                throw new ValidationException(" ");
            }

            if (saveBatchProps)
                saveProperties(context, batch, transformResult.getBatchProperties(), batchProperties);
            if (null != transformResult.getAssayId())
                run.setName(transformResult.getAssayId());
            if (null != transformResult.getComments())
                run.setComments(transformResult.getComments());
            if (null != transformResult.getAssayId() || null != transformResult.getComments())
                run.save(context.getUser());
            saveProperties(context, run, transformResult.getRunProperties(), runProperties);

            AssayResultsFileWriter<AssayRunUploadContext<ProviderType>> resultsFileWriter = new AssayResultsFileWriter<>(context.getProtocol(), run, null);
            resultsFileWriter.savePostedFiles(context);

            Path assayResultsRunDir = AssayResultsFileWriter.getAssayFilesDirectoryPath(run);
            if (null != assayResultsRunDir && !FileUtil.hasCloudScheme(assayResultsRunDir))
            {
                FileLike assayResultFileRoot = FileSystemLike.wrapFile(assayResultsRunDir);
                if (assayResultFileRoot != null)
                    QueryService.get().setEnvironment(QueryService.Environment.ASSAYFILESPATH, assayResultFileRoot);
            }

            importResultData(context, run, inputDatas, outputDatas, info, xarContext, transformResult);

            var reRunId = context.getReRunId();
            if (reRunId != null && getProvider().getReRunSupport() == AssayProvider.ReRunSupport.ReRunAndReplace)
            {
                final ExpRun replacedRun = resolveReplacedRun(context);
                if (replacedRun == null)
                    throw new ExperimentException(String.format("Unable to find run to be replaced (RowId %d)", reRunId));
                replacedRun.setReplacedByRun(run);
                replacedRun.save(context.getUser());

                String auditMessage = String.format("Run id %d was replaced by run id %d", replacedRun.getRowId(), run.getRowId());
                ExperimentService.get().auditRunEvent(context.getUser(), context.getProtocol(), replacedRun, null, auditMessage, context.getAuditUserComment());

                transaction.addCommitTask(() -> replacedRun.archiveDataFiles(context.getUser()), DbScope.CommitTaskOption.POSTCOMMIT);
                // Issue 51710: Remove replaced assay runs from the search index
                transaction.addCommitTask(() -> AssayService.get().deindexAssayRuns(List.of(replacedRun)), DbScope.CommitTaskOption.POSTCOMMIT);
            }

            AssayService.get().ensureUniqueBatchName(batch, context.getProtocol(), context.getUser());

            ExperimentService.get().onRunDataCreated(context.getProtocol(), run, container, context.getUser());

            if (workflowTaskId != null)
                workflowService.checkTaskAcceptsAssayRun(container, context.getUser(), workflowTaskId, context.getProtocol().getRowId(), List.of(run.getRowId()), addsTaskRun);

            transaction.commit();
            success = true;

            // Inspect the run properties for a “prov:objectInputs” property that is a list of LSID strings.
            // Attach run's starting protocol application with starting input LSIDs.
            Object provInputsProperty = unresolvedRunProperties.get(ProvenanceService.PROVENANCE_INPUT_PROPERTY);
            if (provInputsProperty != null)
            {
                ProvenanceService pvs = ProvenanceService.get();
                Set<String> runInputLSIDs = null;
                if (provInputsProperty instanceof String provInputs)
                {
                    // parse as a JSONArray of values or a comma-separated list of values
                    if (provInputs.startsWith("[") && provInputs.endsWith("]"))
                        provInputsProperty = new JSONArray(provInputs);
                    else
                        runInputLSIDs = Set.of(provInputs.split(","));
                }

                if (provInputsProperty instanceof JSONArray jsonArray)
                {
                    runInputLSIDs = jsonArray.toList().stream()
                        .map(String::valueOf)
                        .collect(Collectors.toSet());
                }

                if (runInputLSIDs != null && !runInputLSIDs.isEmpty())
                {
                    ExpProtocolApplication inputProtocolApp = run.getInputProtocolApplication();
                    pvs.addProvenanceInputs(context.getUser(), container, inputProtocolApp, runInputLSIDs);
                }
            }

            ExperimentService.get().queueSyncRunEdges(run);

            return batch;
        }
        catch (IOException | ConvertHelper.FileConversionException | BatchValidationException e)
        {
            // HACK: Rethrowing these as ApiUsageException avoids any upstream consequences of wrapping them in ExperimentException.
            // Namely, that they are logged to the server/mothership. There has to be a better way.
            if (e instanceof ConvertHelper.FileConversionException fce)
                throw new ApiUsageException(fce.getMessage(), fce);
            else if (e instanceof BatchValidationException bve)
                throw new ApiUsageException(bve.getMessage(), bve);

            throw new ExperimentException(e);
        }
        finally
        {
            if (!success)
            {
                // clean up the run results file dir here if it was created, for non-async imports
                AssayResultsFileWriter<AssayRunUploadContext<ProviderType>> resultsFileWriter = new AssayResultsFileWriter<>(context.getProtocol(), run, null);
                resultsFileWriter.cleanupPostedFiles(context.getContainer(), false);

                cleanPrimaryFile(context);
            }
        }
    }

    private void cleanPrimaryFile(AssayRunUploadContext<ProviderType> context) throws ExperimentException
    {
        // Do not clear the primary file for run re-imports
        if (context.getReRunId() != null)
            return;

        try
        {
            // Issue 51300: don't keep the primary file if the new run failed to save
            FileLike primaryFile = context.getUploadedData().get(AssayDataCollector.PRIMARY_FILE);

            // If the uploaded file is in the temp directory, then do not delete it as it may be reused in the next import attempt.
            if (primaryFile != null && primaryFile.exists() && !primaryFile.getPath().contains(TEMP_DIR_NAME))
                primaryFile.delete();
        }
        catch (IOException e)
        {
            throw new ExperimentException(e);
        }
    }

    private void resolveParticipantVisits(
        AssayRunUploadContext<ProviderType> context,
        Map<ExpMaterial, String> inputMaterials,
        Map<ExpData, String> inputDatas,
        Map<ExpMaterial, String> outputMaterials,
        Map<ExpData, String> outputDatas,
        Map<DomainProperty, String> allProperties,
        @Nullable ParticipantVisitResolverType resolverType
    ) throws ExperimentException
    {
        try
        {
            ParticipantVisitResolver resolver = null;
            if (resolverType != null)
            {
                String targetStudyId = null;
                for (Map.Entry<DomainProperty, String> property : allProperties.entrySet())
                {
                    if (AbstractAssayProvider.TARGET_STUDY_PROPERTY_NAME.equals(property.getKey().getName()))
                    {
                        targetStudyId = property.getValue();
                        break;
                    }
                }
                Container targetStudy = null;
                if (targetStudyId != null && !targetStudyId.isEmpty())
                    targetStudy = ContainerManager.getForId(targetStudyId);

                resolver = resolverType.createResolver(
                        unmodifiableCollection(inputMaterials.keySet()),
                        unmodifiableCollection(inputDatas.keySet()),
                        unmodifiableCollection(outputMaterials.keySet()),
                        unmodifiableCollection(outputDatas.keySet()),
                        context.getContainer(),
                        targetStudy, context.getUser());
            }

            resolveExtraRunData(resolver, context, inputMaterials, inputDatas, outputMaterials, outputDatas);
        }
        catch (IOException e)
        {
            throw new ExperimentException(e);
        }
    }

    protected void importStandardResultData(
        AssayRunUploadContext<ProviderType> context,
        ExpRun run,
        Map<ExpData, String> inputDatas,
        Map<ExpData, String> outputDatas,
        ViewBackgroundInfo info,
        XarContext xarContext
    ) throws ExperimentException, BatchValidationException
    {
        DataIteratorBuilder rawData = context.getRawData();
        List<ExpData> insertedDatas = new ArrayList<>();

        if (rawData != null)
        {
            insertedDatas.addAll(outputDatas.keySet());

            ExpData primaryData = null;
            // Decide which file to treat as the primary, to which the data rows will be attached
            for (Map.Entry<ExpData, String> entry : outputDatas.entrySet())
            {
                if (ExpDataRunInput.DEFAULT_ROLE.equalsIgnoreCase(entry.getValue()))
                {
                    primaryData = entry.getKey();
                }
            }
            if (primaryData == null && !insertedDatas.isEmpty())
                primaryData = insertedDatas.getFirst();

            if (primaryData != null)
            {
                TsvDataHandler dataHandler = new TsvDataHandler();
                dataHandler.setAllowEmptyData(true);
                dataHandler.importRows(primaryData, context.getUser(), run, context.getProtocol(), getProvider(), rawData, null, context.shouldAutoFillDefaultResultColumns(), context);
            }
        }
        else
        {
            for (Map.Entry<ExpData, String> entry : inputDatas.entrySet())
            {
                // skip any of the cross run inputData that are already in the outputData
                if (CROSS_RUN_DATA_INPUT_ROLE.equals(entry.getValue()))
                    continue;

                insertedDatas.add(entry.getKey());
            }

            insertedDatas.addAll(outputDatas.keySet());

            Logger logger = context.getLogger() != null ? context.getLogger() : LOG;
            for (ExpData insertedData : insertedDatas)
            {
                ExperimentDataHandler dataHandler = insertedData.findDataHandler();

                FileLike fileLike = FileSystemLike.wrapFile(insertedData.getFile());
                if (dataHandler instanceof AbstractAssayTsvDataHandler tsvHandler)
                {
                    tsvHandler.importFile(insertedData, fileLike, info, logger, xarContext, context.isAllowLookupByAlternateKey(), context.shouldAutoFillDefaultResultColumns());
                }
                else
                {
                    dataHandler.importFile(insertedData, fileLike, info, logger, xarContext);
                }
            }
        }
    }

    private void importResultData(
        AssayRunUploadContext<ProviderType> context,
        ExpRun run,
        Map<ExpData, String> inputDatas,
        Map<ExpData, String> outputDatas,
        ViewBackgroundInfo info,
        XarContext xarContext,
        TransformResult transformResult
    ) throws ExperimentException, BatchValidationException
    {
        if (transformResult.getTransformedData().isEmpty())
        {
            importStandardResultData(context, run, inputDatas, outputDatas, info, xarContext);
            return;
        }

        DataType dataType = context.getProvider().getDataType();
        if (dataType == null)
        {
            // we know that we are importing transformed data at this point
            dataType = TsvDataHandler.RELATED_TRANSFORM_FILE_DATA_TYPE;
        }

        ExpData data = ExperimentService.get().createData(context.getContainer(), dataType);
        ExperimentDataHandler handler = data.findDataHandler();

        // this should assert to always be true
        if (handler instanceof TransformDataHandler transformDataHandler)
        {
            for (Map.Entry<ExpData, DataIteratorBuilder> entry : transformResult.getTransformedData().entrySet())
            {
                ExpData expData = entry.getKey();
                // The object may have already been claimed by
                if (expData.getSourceApplication() == null)
                {
                    expData.setSourceApplication(run.getOutputProtocolApplication());
                }
                expData.save(context.getUser());

                run.getOutputProtocolApplication().addDataInput(context.getUser(), expData, ExpDataRunInput.IMPORTED_DATA_ROLE);
                // Add to the cached list of outputs
                run.getDataOutputs().add(expData);

                transformDataHandler.importTransformDataMap(expData, context, run, entry.getValue());
            }
        }
    }

    protected void addInputMaterials(
            AssayRunUploadContext<ProviderType> context,
            Map<ExpMaterial, String> inputMaterials,
            @NotNull RemapCache cache,
            @NotNull Map<Long, ExpMaterial> materialCache
    ) throws ExperimentException, ValidationException
    {
        addMaterials(context, inputMaterials, context.getInputMaterials(), null, cache, materialCache);

        // Find lookups to a SampleType and add the resolved material as an input sample
        for (Map.Entry<DomainProperty, String> entry : context.getRunProperties().entrySet())
        {
            String value = StringUtils.trimToNull(entry.getValue());
            if (value == null)
                continue;

            // Lookup must point at "Samples.*", "exp.materials.*", or "exp.Materials"
            DomainProperty dp = entry.getKey();
            var sampleLookup = AssaySampleLookupContext.checkSampleLookup(context.getContainer(), context.getUser(), dp);
            if (!sampleLookup.isLookup())
                continue;

            String role = AssayService.get().getPropertyInputLineageRole(dp);
            addMaterials(context, inputMaterials, Map.of(value, role), sampleLookup.expSampleType(), cache, materialCache);
        }
    }

    protected void addInputDatas(
        AssayRunUploadContext<ProviderType> context,
        @NotNull Map<ExpData, String> inputDatas
    ) throws ExperimentException, ValidationException
    {
        Logger log = context.getLogger() != null ? context.getLogger() : LOG;

        Map<?, String> inputs = context.getInputDatas();
        addDatas(context.getContainer(), inputDatas, inputs, log);

        // Inspect the uploaded files which will be added as outputs of the run
        if (context.isAllowCrossRunFileInputs())
        {
            Map<String, FileLike> files = context.getUploadedData();
            for (Map.Entry<String, FileLike> entry : files.entrySet())
            {
                String key = entry.getKey();
                if (AssayDataCollector.PRIMARY_FILE.equals(key))
                {
                    FileLike file = entry.getValue();

                    // Check if the file is created by a run
                    // Don't use getExpDataByURL(String). That method expects string in a very particular format.
                    ExpData existingData = ExperimentService.get().getExpDataByURL(file.toNioPathForRead(), context.getContainer());
                    if (existingData != null && existingData.getRunId() != null && !inputDatas.containsKey(existingData))
                    {
                        // Add this file as an input to the run. When we add the outputs to the run, we will detect
                        // that this file was already added as an input and create a new exp.data for the same file
                        // path and attach it as an output.
                        log.debug("found existing cross run file input: name={}, rowId={}, dataFileUrl={}", existingData.getName(), existingData.getRowId(), existingData.getDataFileUrl());
                        inputDatas.put(existingData, CROSS_RUN_DATA_INPUT_ROLE);
                    }
                }
            }
        }
    }

    // CONSIDER: Move this to ExperimentService
    // Resolve submitted values into ExpData objects
    protected void addDatas(Container c, @NotNull Map<ExpData, String> resolved, @NotNull Map<?, String> unresolved, @Nullable Logger log) throws ValidationException
    {
        for (Map.Entry<?, String> entry : unresolved.entrySet())
        {
            Object o = entry.getKey();
            String role = entry.getValue();

            if (o instanceof ExpData expData)
            {
                resolved.put(expData, role);
            }
            else
            {
                File file = ExpDataFileConverter.convert(o);
                if (file != null)
                {
                    ExpData data = ExperimentService.get().getExpDataByURL(file, c);
                    if (data == null)
                    {
                        DataType dataType = AbstractAssayProvider.RELATED_FILE_DATA_TYPE;
                        data = createData(c, file, file.getName(), dataType, false, true, log);
                    }

                    resolved.put(data, role);
                }
            }
        }
    }

    public static ExpData generateResultData(User user, Container container, AssayProvider provider, List<Map<String, Object>> dataArray, Map<Object, String> outputData) throws ValidationException
    {
        return generateResultData(user, container, provider, dataArray, outputData, null);
    }

    public static ExpData generateResultData(User user, Container container, AssayProvider provider, List<Map<String, Object>> dataArray, Map<Object, String> outputData, @Nullable Logger log) throws ValidationException
    {
        if (log == null)
            log = LOG;

        ExpData newData = null;

        // Don't create an empty result data file if there are other outputs from this run, or if the user didn't
        // include any data rows
        if (!dataArray.isEmpty() && outputData.isEmpty())
        {
            DataType dataType = provider.getDataType();
            if (dataType == null)
                dataType = AbstractAssayProvider.RELATED_FILE_DATA_TYPE;

            newData = createData(container, "Analysis Results", dataType, log);
            newData.save(user);
            outputData.put(newData, ExpDataRunInput.DEFAULT_ROLE);
        }

        return newData;
    }

    // Find an existing ExpData for the File or null.
    public static @Nullable ExpData findExistingData(Container c, @Nullable File file, @Nullable Logger log)
    {
        if (file == null)
            return null;

        if (log == null)
            log = LOG;

        List<? extends ExpData> existing = ExperimentService.get().getAllExpDataByURL(file, c);
        if (!existing.isEmpty())
        {
            for (ExpData d : existing)
            {
                log.debug("found existing exp.data for file, rowId={}, runId={}, dataFileUrl={}", d.getRowId(), d.getRunId(), d.getDataFileUrl());
            }

            // pick the most recently created one
            return existing.getFirst();
        }

        return null;
    }

    public static @NotNull ExpData createData(Container c, String name, @NotNull DataType dataType, @Nullable Logger log) throws ValidationException
    {
        // NOTE: reuseExistingData and errorOnDataOwned flags are irrelevant when we aren't providing a File
        return createData(c, null, name, dataType, false, false, log);
    }

    public static @NotNull ExpData createData(
        Container c,
        File file,
        String name,
        @Nullable DataType dataType,
        boolean reuseExistingData,
        boolean errorIfDataOwned,
        @Nullable Logger log
    ) throws ValidationException
    {
        if (log == null)
            log = LOG;

        ExpData data = findExistingData(c, file, log);

        ExpRun previousRun;
        if (data != null && null != (previousRun = data.getRun()))
        {
            // There's an existing data, but it's already marked as being created by another run
            String msg = "File '" + data.getName() + "' has been previously imported in run '" + previousRun.getName() + "' (" + previousRun.getRowId() + ")";
            if (reuseExistingData && errorIfDataOwned)
                throw new ValidationException(msg);

            log.debug(msg);

            // Create a new one for the same path so the new run can claim it as its own
            if (!reuseExistingData)
            {
                log.debug("ignoring existing exp.data, will create a new one");
                data = null;
            }
        }

        if (data == null)
        {
            if (dataType == null)
                dataType = AbstractAssayProvider.RELATED_FILE_DATA_TYPE;

            log.debug("creating assay exp.data for file. dataType={}, file={}", dataType.getNamespacePrefix(), file);
            data = ExperimentService.get().createData(c, dataType, name);
            data.setLSID(ExperimentService.get().generateGuidLSID(c, dataType));
            if (file != null)
            {
                data.setDataFileURI(FileUtil.getAbsoluteCaseSensitiveFile(file).toURI());
            }
        }
        else
        {
            if (dataType != null && !dataType.matches(new Lsid(data.getLSID())))
            {
                // Reset its LSID so that it's the correct type // CONSIDER: creating a new ExpData with the correct type instead
                String newLsid = ExperimentService.get().generateGuidLSID(c, dataType);
                log.debug("LSID doesn't match desired type. Changed the LSID from '{}' to '{}'", data.getLSID(), newLsid);
                data.setLSID(newLsid);
            }
        }
        return data;
    }

    protected void addOutputMaterials(
        AssayRunUploadContext<ProviderType> context,
        Map<ExpMaterial, String> outputMaterials,
        @NotNull RemapCache cache,
        @NotNull Map<Long, ExpMaterial> materialCache
    ) throws ExperimentException, ValidationException
    {
        addMaterials(context, outputMaterials, context.getOutputMaterials(), null, cache, materialCache);
    }

    protected void addMaterials(
        AssayRunUploadContext<ProviderType> context,
        @NotNull Map<ExpMaterial, String> resolved,
        @NotNull Map<?, String> unresolved,
        @Nullable ExpSampleType sampleType,
        @NotNull RemapCache cache,
        @NotNull Map<Long, ExpMaterial> materialCache
    ) throws ExperimentException, ValidationException
    {
        for (Map.Entry<?, String> entry : unresolved.entrySet())
        {
            Object sampleIdentifier = entry.getKey();
            ExpMaterial material = ExperimentService.get().findExpMaterial(context.getContainer(), context.getUser(), sampleIdentifier, sampleType, cache, materialCache);
            if (material == null)
                throw new ExperimentException("Unable to resolve sample: " + sampleIdentifier);

            if (!resolved.containsKey(material))
            {
                if (!material.isOperationPermitted(SampleTypeService.SampleOperations.AddAssayData))
                    throw new ExperimentException(SampleTypeService.get().getOperationNotPermittedMessage(Collections.singleton(material), SampleTypeService.SampleOperations.AddAssayData));
                if (sampleType == null || sampleType.getLSID().equals(material.getCpasType()))
                    resolved.put(material, entry.getValue());
            }
        }
    }

    protected void addOutputDatas(
        AssayRunUploadContext<ProviderType> context,
        Map<ExpData, String> inputDatas,
        Map<ExpData, String> outputDatas
    ) throws ExperimentException, ValidationException
    {
        Logger log = context.getLogger() != null ? context.getLogger() : LOG;

        // Create set of existing input files
        Set<FileLike> inputFiles = new HashSet<>();
        for (ExpData inputData : inputDatas.keySet())
        {
            FileLike f = inputData.getFileLike();
            if (f != null)
                inputFiles.add(f);
        }

        Map<String, FileLike> files = context.getUploadedData();

        AssayDataType dataType;
        for (Map.Entry<String, FileLike> entry : files.entrySet())
        {
            FileLike file = entry.getValue();
            dataType = context.getProvider().getDataType();

            // Reuse existing exp.data as the assay output file unless:
            // - we are re-importing the run
            // - or the output file is already one of the input files and if we are allowing cross-run file inputs
            boolean reuseExistingData = true;
            if (context.getReRunId() != null)
                reuseExistingData = false;
            if (context.isAllowCrossRunFileInputs() && inputFiles.contains(file))
                reuseExistingData = false;

            // For Luminex re-import, we want to reuse the existing exp.data but not
            // throw an error when we discover that the exp.data is already owned. The
            // original run will be duplicated for re-import and then will be deleted.
            boolean errorIfDataOwned = getProvider().getReRunSupport() != AssayProvider.ReRunSupport.ReRunAndDelete;

            log.debug("adding output data: file={}", file.toNioPathForRead());
            log.debug("  context.getReRunId()={}", context.getReRunId());
            log.debug("  provider.getReRunSupport()={}", getProvider().getReRunSupport());
            log.debug("  context.allowCrossRunFileInputs={}", context.isAllowCrossRunFileInputs());
            log.debug("  inputFiles.contains(file)={}", inputFiles.contains(file));
            log.debug("==> reuseExistingData = {}", reuseExistingData);
            log.debug("==> errorIfDataOwned = {}", errorIfDataOwned);

            ExpData data = DefaultAssayRunCreator.createData(context.getContainer(), file.toNioPathForRead().toFile(), file.getName(), dataType, reuseExistingData, errorIfDataOwned, log);
            String role = ExpDataRunInput.DEFAULT_ROLE;
            if (dataType != null && dataType.getFileType().isType(file))
            {
                if (dataType.getRole() != null)
                {
                    role = dataType.getRole();
                }
            }
            outputDatas.put(data, role);
        }

        FileLike primaryFile = files.get(AssayDataCollector.PRIMARY_FILE);
        if (primaryFile != null)
        {
            addRelatedOutputDatas(context, inputFiles, outputDatas, primaryFile);
        }

        Map<?, String> outputs = context.getOutputDatas();
        addDatas(context.getContainer(), outputDatas, outputs, log);
    }

    /**
     * Add files that follow the general naming convention (same basename) as the primary file
     */
    public void addRelatedOutputDatas(
        AssayRunUploadContext<ProviderType> context,
        Set<FileLike> inputFiles,
        Map<ExpData, String> outputDatas,
        final FileLike primaryFile
    ) throws ValidationException
    {
        AssayDataType dataType = getProvider().getDataType();
        final String baseName = dataType == null ? null : dataType.getFileType().getBaseName(primaryFile.toNioPathForRead());
        if (baseName != null)
        {
            // Grab all the files that are related based on naming convention
            File primary = primaryFile.toNioPathForRead().toFile();
            File parent = primary.getParentFile();
            // converting to File land to reuse the FileFilter
            File[] relatedFiles = parent.listFiles(getRelatedOutputDataFileFilter(primary, baseName));
            if (relatedFiles != null)
            {
                // A transform that ran before the run was created already wrote its files here; recording it attributes them to the script
                PreparedTransform prepared = context.getPreparedTransform();
                Set<Path> transformOutputs = prepared == null ? Set.of() : prepared.getOutputFiles();

                for (File f : relatedFiles)
                {
                    FileLike relatedFile = primaryFile.getParent().resolveChild(f.getName());
                    // Ignore files already considered inputs to the run
                    if (inputFiles.contains(relatedFile) || transformOutputs.contains(PreparedTransform.normalize(f)))
                        continue;

                    Pair<ExpData, String> dataOutput = createdRelatedOutputData(context, baseName, f);
                    if (dataOutput != null)
                    {
                        outputDatas.put(dataOutput.getKey(), dataOutput.getValue());
                    }
                }
            }
        }
    }

    protected void resolveExtraRunData(
        ParticipantVisitResolver resolver,
        AssayRunUploadContext context,
        Map<ExpMaterial, String> inputMaterials,
        Map<ExpData, String> inputDatas,
        Map<ExpMaterial, String> outputMaterials,
        Map<ExpData, String> outputDatas
    ) throws ExperimentException
    {
    }

    /**
     * Create an ExpData object for the file, and figure out what its role name should be
     * @return null if the file is already linked to another run
     */
    @Nullable
    public static Pair<ExpData, String> createdRelatedOutputData(AssayRunUploadContext<?> context, String baseName, File relatedFile) throws ValidationException
    {
        String roleName = null;
        DataType dataType = null;
        for (AssayDataType inputType : context.getProvider().getRelatedDataTypes())
        {
            // Check if we recognize it as a specially handled file type
            if (inputType.getFileType().isMatch(relatedFile.getName(), baseName))
            {
                roleName = inputType.getRole();
                dataType = inputType;
                break;
            }
        }
        // If not, make up a new type and role for it
        if (roleName == null)
        {
            roleName = relatedFile.getName().substring(baseName.length());
            while (!roleName.isEmpty() && (roleName.startsWith(".") || roleName.startsWith("-") || roleName.startsWith("_") || roleName.startsWith(" ")))
            {
                roleName = roleName.substring(1);
            }
            if (roleName.isEmpty())
            {
                roleName = null;
            }
        }
        if (dataType == null)
        {
            dataType = AbstractAssayProvider.RELATED_FILE_DATA_TYPE;
        }

        // Find an existing data that isn't owned by another run or create a new own
        ExpData data = findExistingData(context.getContainer(), relatedFile, context.getLogger());
        if (data != null)
        {
            if (data.getSourceApplication() == null)
                return new Pair<>(data, roleName);

            // The file is already linked to another run, so this one must have not created it
            return null;
        }

        data = createData(context.getContainer(), relatedFile, relatedFile.getName(), dataType, true, true, context.getLogger());
        assert data.getSourceApplication() == null;
        return Pair.of(data, roleName);
    }

    // Disallow creating a run with inputs which are also outputs
    protected void checkForCycles(
        Map<? extends ExpRunItem, String> inputs,
        Map<? extends ExpRunItem, String> outputs
    ) throws ExperimentException
    {
        for (ExpRunItem input : inputs.keySet())
        {
            if (outputs.containsKey(input))
            {
                String role = outputs.get(input);
                throw new ExperimentException("Circular input/output '" + input.getName() + "' with role '" + role + "'");
            }
        }
    }

    private void saveProperties(
        final AssayRunUploadContext<ProviderType> context,
        ExpObject expObject,
        Map<DomainProperty, String> transformResultProperties,
        Map<DomainProperty, String> properties
    ) throws ValidationException
    {
        Map<DomainProperty, String> propsToSave = transformResultProperties.isEmpty() ? properties : transformResultProperties;
        List<ValidationError> errors = validateProperties(context, propsToSave);
        if (!errors.isEmpty())
            throw new ValidationException(errors);

        savePropertyObject(expObject, propsToSave, context.getUser());
    }

    protected void savePropertyObject(ExpObject object, Map<DomainProperty, String> properties, User user) throws ValidationException
    {
        for (Map.Entry<DomainProperty, String> entry : properties.entrySet())
        {
            DomainProperty pd = entry.getKey();
            String value = entry.getValue();

            // resolve any file links for batch or run properties
            if (PropertyType.FILE_LINK.getTypeUri().equals(pd.getType().getTypeURI()))
            {
                File resolvedFile = ExpDataFileConverter.convert(value);
                if (resolvedFile != null)
                    value = resolvedFile.getAbsolutePath();
            }

            // Treat the empty string as a null in the database, which is our normal behavior when receiving data
            // from HTML forms.
            if (StringUtils.trimToNull(value) == null)
            {
                value = null;
            }
            if (value != null)
            {
                object.setProperty(user, pd.getPropertyDescriptor(), value);
            }
            else
            {
                // We still need to validate blanks
                List<ValidationError> errors = new ArrayList<>();
                OntologyManager.validateProperty(pd.getValidators(), pd.getPropertyDescriptor(), new ObjectProperty(object.getLSID(), object.getContainer(), pd.getPropertyDescriptor(), value), errors, new ValidatorContext(pd.getContainer(), user));
                if (!errors.isEmpty())
                    throw new ValidationException(errors);
            }
        }
    }

    public static List<ValidationError> validateColumnProperties(ContainerUser context, Map<ColumnInfo, String> properties)
    {
        List<ValidationError> errors = new ArrayList<>();
        RemapCache cache = new RemapCache();
        for (Map.Entry<ColumnInfo, String> entry : properties.entrySet())
        {
            validateProperty(context, entry.getKey(), entry.getValue(), cache, errors);
        }
        return errors;
    }

    public static List<ValidationError> validateProperties(ContainerUser context, Map<DomainProperty, String> properties)
    {
        List<ValidationError> errors = new ArrayList<>();
        RemapCache cache = new RemapCache();
        for (Map.Entry<DomainProperty, String> entry : properties.entrySet())
        {
            validateProperty(context, entry.getKey(), entry.getValue(), cache, errors);
        }
        return errors;
    }

    private static void validateProperty(ContainerUser context, ColumnInfo columnInfo, String value, RemapCache cache, List<ValidationError> errors)
    {
        Lookup lookup = null;
        if (columnInfo.isLookup())
        {
            ForeignKey fk = columnInfo.getFk();
            lookup = new Lookup(fk.getLookupContainer(), fk.getLookupSchemaName(), fk.getLookupTableName());
        }
        validateProperty(context, ColumnValidators.create(columnInfo, null), value, columnInfo.getName(),
                false, lookup, columnInfo.getJavaClass(), cache, errors);
    }

    private static void validateProperty(ContainerUser context, DomainProperty dp, String value, RemapCache cache, List<ValidationError> errors)
    {
        String label = dp.getPropertyDescriptor().getNonBlankCaption();
        PropertyType type = dp.getPropertyDescriptor().getPropertyType();
        validateProperty(context, ColumnValidators.create(null, dp), value, label, dp.isRequired(),
                dp.getLookup(), type.getJavaType(), cache, errors);
    }

    private static void validateProperty(
        ContainerUser context,
        List<ColumnValidator> validators,
        String value,
        String label,
        Boolean required,
        Lookup lookup,
        Class<?> type,
        RemapCache cache,
        List<ValidationError> errors
    )
    {
        boolean missing = (value == null || value.isEmpty());
        int rowNum = 0;

        if (required && missing)
        {
            errors.add(new SimpleValidationError(label + " is required and must be of type " + ColumnInfo.getFriendlyTypeName(type) + "."));
        }
        else if (!missing)
        {
            try
            {
                Object o;
                if (type == File.class)
                    o = ExpDataFileConverter.convert(value);
                else
                    o = ConvertUtils.convert(value, type);
                ValidatorContext validatorContext = new ValidatorContext(context.getContainer(), context.getUser());
                for (ColumnValidator validator : validators)
                {
                    String msg = validator.validate(rowNum, o, validatorContext, null);
                    if (msg != null)
                        errors.add(new PropertyValidationError(msg, label));
                }
            }
            catch (ConversionException e)
            {
                String message;
                if (e instanceof ConvertHelper.FileConversionException fce)
                    message = fce.getMessage();
                else
                {
                    message = ConvertHelper.getStandardConversionErrorMessage(value, label, type);
                    if (e.getCause() instanceof ArithmeticException)
                        message += ": " + e.getCause().getLocalizedMessage();
                    else
                        message += ".";
                }

                // Attempt to resolve lookups by display value
                boolean skipError = false;
                if (lookup != null)
                {
                    Object remappedValue = OntologyManager.getRemappedValueForLookup(context.getUser(), context.getContainer(), cache, lookup, value);
                    if (remappedValue != null)
                        skipError = true;
                }

                if (!skipError)
                    errors.add(new SimpleValidationError(message));
            }
        }
    }

    protected FileFilter getRelatedOutputDataFileFilter(final File primaryFile, final String baseName)
    {
        // baseName doesn't include the trailing '.', so add it here.  We want to associate myRun.jpg
        // with myRun.xls, but we don't want to associate myRun2.xls with myRun.xls (which will happen without
        // the trailing dot in the check).
        return f -> f.getName().startsWith(baseName + ".") && !primaryFile.equals(f);
    }

    protected ProviderType getProvider()
    {
        return _provider;
    }
}
