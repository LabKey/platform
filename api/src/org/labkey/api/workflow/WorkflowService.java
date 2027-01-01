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
package org.labkey.api.workflow;

import jakarta.servlet.http.HttpServletRequest;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.labkey.api.data.Container;
import org.labkey.api.dataiterator.DataIteratorBuilder;
import org.labkey.api.exp.api.ExpRun;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.query.QueryWorkflowHandler;
import org.labkey.api.query.RuntimeValidationException;
import org.labkey.api.query.ValidationException;
import org.labkey.api.security.User;
import org.labkey.api.services.ServiceRegistry;

import java.util.Arrays;
import java.util.Collection;
import java.util.Map;

import static org.labkey.api.dataiterator.DetailedAuditLogDataIterator.AuditConfigs.AuditUserComment;

public interface WorkflowService extends QueryWorkflowHandler
{
    enum WorkflowConfigs
    {
        ActionId,
        JobId,
    }

    enum ActionType
    {
        AssayImport("assay types", "Imported assay data", WorkEntity.EntityType.Sample),
        DeriveSamples("derivation sample type parameters", "Derived samples", WorkEntity.EntityType.Sample),
        AliquotSamples("aliquot sample type parameters", "Aliquot samples", WorkEntity.EntityType.Sample),
        PoolSamples("pooling sample type parameters", "Pooled samples", WorkEntity.EntityType.Sample),
        AddToStorage("input parameters", "Added samples to storage", WorkEntity.EntityType.Sample),
        MoveInStorage("input parameters", "Moved samples in storage", WorkEntity.EntityType.Sample),
        CheckOut("input parameters", "Checked out samples", WorkEntity.EntityType.Sample),
        CheckIn("input parameters", "Checked in samples", WorkEntity.EntityType.Sample),
        RemoveFromStorage("sample status value", "Removed samples from storage", WorkEntity.EntityType.Sample),
        UpdateSampleStatus("sample status value", "Updated sample status", WorkEntity.EntityType.Sample),
        DeriveSamplesFromSources("derivation source type parameters", "Derived samples from sources", WorkEntity.EntityType.Source),
        DeriveSources("derivation source type parameters", "Derived sources", WorkEntity.EntityType.Source);

        private final String _inputDescription;
        private final String _auditMessage;
        private final WorkEntity.EntityType _inputEntityType;

        ActionType(String inputDescription, String auditMessage,  WorkEntity.EntityType inputEntityType)
        {
            _inputDescription = inputDescription;
            _auditMessage = auditMessage;
            _inputEntityType = inputEntityType;
        }

        public String getInputDescription()
        {
            return _inputDescription;
        }

        public String getAuditMessage()
        {
            return _auditMessage;
        }

        public WorkEntity.EntityType getInputEntityType()
        {
            return _inputEntityType;
        }
    }

    static void setInstance(WorkflowService impl)
    {
        ServiceRegistry.get().registerService(WorkflowService.class, impl);
        ServiceRegistry.get().registerService(QueryWorkflowHandler.class, impl);
    }

    static WorkflowService get()
    {
        return ServiceRegistry.get().getService(WorkflowService.class);
    }

    void populateConfigParams(HttpServletRequest request, Map<Enum, Object> configParameters) throws ValidationException;

    @Override
    default void onUpdateComplete(@NotNull Container container, @NotNull User user, @NotNull Map<Enum, Object> configParameters)
    {
        if (configParameters.containsKey(WorkflowConfigs.ActionId))
            onActionComplete(container, user, (Long) configParameters.get(WorkflowConfigs.ActionId), (String) configParameters.get(AuditUserComment));
    }

    void onActionComplete(@NotNull Container container, @NotNull User user, @NotNull Long actionId, @Nullable String userAuditComment);
    void onActionComplete(@NotNull Container container, @NotNull User user, @NotNull Long taskId, @NotNull ActionType actionType);
    boolean actionWillAddSamples(Long actionId);
    boolean actionWillAddSources(Long actionId);

    /** Rejects a source update or merge that sends an actionId: job actions only create sources. */
    void checkSourceUpdate(@Nullable Long actionId) throws RuntimeValidationException;

    /**
     * Kanban 2260: rejects linking a run to a task that doesn't list its assay design, or a save that adds a run to a task
     * already holding the most runs allowed. Inside a transaction it also locks the task, so concurrent imports into it are
     * counted one at a time. A new link needs an active task whose job is in a folder the run's lookups can see.
     * @param excludedRunIds runs that mustn't count against the task: the run itself once saved, or one the save replaces or moves
     * @param addsRun false when the save only replaces or re-saves a run already on the task (see {@link #addsTaskRun});
     *                then only the task's assay design is checked, with no folder or status check, count or lock
     */
    void checkTaskAcceptsAssayRun(@NotNull Container runContainer, @NotNull User user, long taskId, long protocolId, @NotNull Collection<Long> excludedRunIds, boolean addsRun) throws ValidationException;

    /**
     * Kanban 2260: false when the run, or the run a re-import replaces, is already on the task, so a task over the runs
     * limit at upgrade can still be corrected.
     * @param replacedRunId set only when the provider replaces the earlier run on re-import
     */
    static boolean addsTaskRun(long taskId, @Nullable Long runId, @Nullable Long replacedRunId)
    {
        for (Long id : Arrays.asList(runId, replacedRunId))
        {
            ExpRun existing = id == null ? null : ExperimentService.get().getExpRun(id);
            if (existing != null && existing.getReplacedByRun() == null && Long.valueOf(taskId).equals(existing.getWorkflowTaskId()))
                return false;
        }
        return true;
    }

    DataIteratorBuilder getSampleCreationDataIteratorBuilder(DataIteratorBuilder data, Container container, User user);

    DataIteratorBuilder getSourceCreationDataIteratorBuilder(DataIteratorBuilder data, Container container, User user);

    DataIteratorBuilder getActionAuditDataIteratorBuilder(DataIteratorBuilder data, Container container, User user);

    @Nullable
    Job getJob(Long jobId);

    @Nullable
    Job getELNReferencePlaceholderJob(Container container);
}
