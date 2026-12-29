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

package org.labkey.experiment.api;

import org.apache.commons.beanutils.ConversionException;
import org.apache.commons.collections4.MapUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Test;
import org.labkey.api.assay.AssayFlagHandler;
import org.labkey.api.assay.AssayProvider;
import org.labkey.api.audit.AuditLogService;
import org.labkey.api.audit.ExperimentAuditEvent;
import org.labkey.api.collections.CaseInsensitiveHashMap;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerFilter;
import org.labkey.api.data.MutableColumnInfo;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.Table;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TableSelector;
import org.labkey.api.dataiterator.DataIteratorBuilder;
import org.labkey.api.dataiterator.DataIteratorContext;
import org.labkey.api.exp.api.ExpProtocol;
import org.labkey.api.exp.api.ExpRun;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.exp.query.ExpQCFlagTable;
import org.labkey.api.exp.query.ExpSchema;
import org.labkey.api.pipeline.PipeRoot;
import org.labkey.api.pipeline.PipelineService;
import org.labkey.api.qc.DataState;
import org.labkey.api.qc.DataStateManager;
import org.labkey.api.query.BatchValidationException;
import org.labkey.api.query.DefaultQueryUpdateService;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.InvalidKeyException;
import org.labkey.api.query.LookupForeignKey;
import org.labkey.api.query.QueryService;
import org.labkey.api.query.QueryUpdateService;
import org.labkey.api.query.QueryUpdateServiceException;
import org.labkey.api.query.RowIdForeignKey;
import org.labkey.api.query.UserIdQueryForeignKey;
import org.labkey.api.query.UserSchema;
import org.labkey.api.query.ValidationException;
import org.labkey.api.security.User;
import org.labkey.api.security.UserPrincipal;
import org.labkey.api.security.permissions.AbstractContainerScopingTest;
import org.labkey.api.security.permissions.DeletePermission;
import org.labkey.api.security.permissions.InsertPermission;
import org.labkey.api.security.permissions.Permission;
import org.labkey.api.security.permissions.UpdatePermission;
import org.labkey.api.security.roles.EditorRole;
import org.labkey.api.view.NotFoundException;
import org.labkey.api.view.UnauthorizedException;
import org.labkey.api.view.ViewBackgroundInfo;
import org.labkey.experiment.ExperimentAuditProvider;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static java.util.Collections.emptyMap;

public class ExpQCFlagTableImpl extends ExpTableImpl<ExpQCFlagTable.Column> implements ExpQCFlagTable
{
    private static final Logger LOG = LogManager.getLogger(ExpQCFlagTableImpl.class);

    private AssayProvider _provider;
    private ExpProtocol _assayProtocol;
    private final Map<String, String> _columnMapping = new CaseInsensitiveHashMap<>();

    public ExpQCFlagTableImpl(String name, UserSchema schema, ContainerFilter cf)
    {
        super(name, ExperimentServiceImpl.get().getTinfoAssayQCFlag(), schema, cf);
    }

    @Override
    public MutableColumnInfo createColumn(String alias, Column column)
    {
        switch (column)
        {
            case RowId:
                var rowIdColumnInfo = wrapColumn(alias, _rootTable.getColumn("RowId"));
                rowIdColumnInfo.setFk(new RowIdForeignKey(rowIdColumnInfo));
                rowIdColumnInfo.setHidden(true);
                return rowIdColumnInfo;
            case Run:
                _columnMapping.put(column.name(), "RunId");
                var runColumnInfo = wrapColumn(alias, _rootTable.getColumn("RunId"));
                runColumnInfo.setFk(getExpSchema().getRunIdForeignKey(getContainerFilter()));
                return runColumnInfo;
            case FlagType:
                return wrapColumn(alias, _rootTable.getColumn("FlagType"));
            case Description:
                return wrapColumn(alias, _rootTable.getColumn("Description"));
            case Comment:
                return wrapColumn(alias, _rootTable.getColumn("Comment"));
            case Enabled:
                return wrapColumn(alias, _rootTable.getColumn("Enabled"));
            case Created:
                return wrapColumn(alias, _rootTable.getColumn("Created"));
            case CreatedBy:
                var createdByColumn = wrapColumn(alias, _rootTable.getColumn("CreatedBy"));
                createdByColumn.setFk(new UserIdQueryForeignKey(getUserSchema()));
                return createdByColumn;
            case Modified:
                return wrapColumn(alias, _rootTable.getColumn("Modified"));
            case ModifiedBy:
                var modifiedByColumn = wrapColumn(alias, _rootTable.getColumn("ModifiedBy"));
                modifiedByColumn.setFk(new UserIdQueryForeignKey(getUserSchema()));
                return modifiedByColumn;
            case IntKey1:
                _columnMapping.put(column.name(), alias);
                return wrapColumn(alias, _rootTable.getColumn("IntKey1"));
            case IntKey2:
                _columnMapping.put(column.name(), alias);
                return wrapColumn(alias, _rootTable.getColumn("IntKey2"));
            case Key1:
                _columnMapping.put(column.name(), alias);
                return wrapColumn(alias, _rootTable.getColumn("Key1"));
            case Key2:
                _columnMapping.put(column.name(), alias);
                return wrapColumn(alias, _rootTable.getColumn("Key2"));
        }
        throw new IllegalArgumentException("Unknown column " + column);
    }

    @Override
    protected void populateColumns()
    {
        addColumn(Column.RowId);
        addColumn(Column.Run);
        addColumn(Column.FlagType);
        addColumn(Column.Description);
        setTitleColumn(Column.Description.toString());
        addColumn(Column.Comment);
        addColumn(Column.Enabled);
        addColumn(Column.Created);
        addColumn(Column.CreatedBy);
        addColumn(Column.Modified);
        addColumn(Column.ModifiedBy);

        addColumn(Column.IntKey1).setHidden(true);
        addColumn(Column.IntKey2).setHidden(true);
        addColumn(Column.Key1).setHidden(true);
        addColumn(Column.Key2).setHidden(true);
    }

    @Override
    public void setAssayProtocol(AssayProvider provider, ExpProtocol protocol)
    {
        checkLocked();

        if (_provider != null && !_provider.equals(provider))
        {
            throw new IllegalStateException("Cannot change assay provider when it has already been set to " + provider.getName());
        }
        _provider = provider;

        if (_assayProtocol != null && !_assayProtocol.equals(protocol))
        {
            throw new IllegalStateException("Cannot change assay protocol when it has already been set to " + _assayProtocol.getLSID());
        }
        _assayProtocol = protocol;

        getMutableColumn(Column.Run).setFk(new LookupForeignKey("RowId")
        {
            @Override
            public TableInfo getLookupTableInfo()
            {
                return null == _provider ? null :  _provider.createProtocolSchema(_userSchema.getUser(), _userSchema.getContainer(), _assayProtocol, null).createRunsTable(getContainerFilter());
            }
        });

        AssayFlagHandler handler = provider != null ? AssayFlagHandler.getHandler(provider) : null;
        if (handler != null)
        {
            handler.fixupQCFlagTable(this, _provider, _assayProtocol);
        }

        SQLFragment protocolSQL = SQLFragment.unsafe("RunId IN (SELECT er.RowId FROM ");
        protocolSQL.append(ExperimentService.get().getTinfoExperimentRun(), "er");
        protocolSQL.unsafeAppend(" WHERE ProtocolLSID = ?)");
        protocolSQL.add(_assayProtocol.getLSID());
        addCondition(protocolSQL, FieldKey.fromParts("ProtocolLSID"));
    }

    @Override
    protected void applyContainerFilter(ContainerFilter filter)
    {
        FieldKey containerFieldKey = FieldKey.fromParts("Container");
        clearConditions(containerFieldKey);
        SQLFragment sql = SQLFragment.unsafe("RunId IN (SELECT er.RowId FROM ");
        sql.append(ExperimentService.get().getTinfoExperimentRun(), "er");
        sql.unsafeAppend(" WHERE ");
        sql.append(filter.getSQLFragment(getSchema(), SQLFragment.unsafe("er.Container")));
        sql.unsafeAppend(")");

        addCondition(sql, containerFieldKey);
    }

    @Override
    public boolean hasPermission(@NotNull UserPrincipal user, @NotNull Class<? extends Permission> perm)
    {
        return getContainer().hasPermission(user, perm);
    }

    @Override
    public QueryUpdateService getUpdateService()
    {
        return new UpdateService(this);
    }

    public class UpdateService extends DefaultQueryUpdateService
    {
        private static final int INSERT = 1;
        private static final int UPDATE = 2;
        private static final int DELETE = 3;

        public UpdateService(TableInfo queryTable)
        {
            super(queryTable, ExperimentService.get().getTinfoAssayQCFlag(), ExpQCFlagTableImpl.this._columnMapping);
        }

        @Override
        protected Map<String, Object> _insert(User user, Container c, Map<String, Object> row) throws SQLException, ValidationException
        {
            checkRunPermission(user, row, InsertPermission.class);
            Map<String, Object> newRow = super._insert(user, c, row);
            addAuditEvent(user, INSERT, row);
            return newRow;
        }

        @Override
        protected Map<String, Object> _update(User user, Container c, Map<String, Object> row, Map<String, Object> oldRow, Object[] keys) throws SQLException, ValidationException
        {
            checkRunPermission(user, oldRow, UpdatePermission.class);
            if (getRunId(row) != null)
                checkRunPermission(user, row, UpdatePermission.class);
            Map<String, Object> newRow = super._update(user, c, row, oldRow, keys);
            addAuditEvent(user, UPDATE, row);
            return newRow;
        }

        @Override
        protected Map<String, Object> deleteRow(User user, Container container, Map<String, Object> oldRowMap) throws QueryUpdateServiceException, SQLException, InvalidKeyException
        {
            if (oldRowMap == null)
                return null;
            checkRunPermission(user, oldRowMap, DeletePermission.class);
            Map<String, Object> newRow = super.deleteRow(user, container, oldRowMap);
            addAuditEvent(user, DELETE, oldRowMap);
            return newRow;
        }

        // GH Issue 1808
        @Override
        public int loadRows(User user, Container container, DataIteratorBuilder rows, @Nullable ArrayList<Map<String, Object>> outputRows, DataIteratorContext context, @Nullable Map<String, Object> extraScriptContext)
        {
            context.getErrors().addRowError(new ValidationException("Bulk loading QC flags is not supported."));
            return 0;
        }

        // GH Issue 1808
        @Override
        protected int truncateRows(User user, Container container)
        {
            throw new UnsupportedOperationException("Truncation of this table is not supported.");
        }

        // GH Issue 1808: flag rows are resolved by RowId alone, so verify the flag's run is in this assay design and the user has permission in the run's container
        private void checkRunPermission(User user, Map<String, Object> row, Class<? extends Permission> perm)
        {
            Long runId = getRunId(row);
            ExpRun run = runId != null ? ExperimentService.get().getExpRun(runId) : null;
            if (run == null || (_assayProtocol != null && !_assayProtocol.getLSID().equals(run.getProtocol().getLSID())))
                throw new NotFoundException("Run not found for QC flag: " + runId);
            if (!run.getContainer().hasPermission(user, perm))
                throw new UnauthorizedException("You do not have permission to modify QC flags for run: " + runId);
        }

        private @Nullable Long getRunId(Map<String, Object> row)
        {
            return row.containsKey("RunId") ? MapUtils.getLong(row, "RunId") : (row.containsKey("Run") ? MapUtils.getLong(row, "Run") : null);
        }

        private void addAuditEvent(@Nullable User user, int action, Map<String, Object> row)
        {
            // for now we are only auditing QCState related flag events
            if (row.containsKey("IntKey1") && row.get("IntKey1") != null)
            {
                try
                {
                    Long runId = getRunId(row);
                    Long qcId = MapUtils.getLong(row,"IntKey1");
                    String comment = (String)row.get("Comment");

                    ExpRun run = runId != null ? ExperimentService.get().getExpRun(runId) : null;
                    if (run != null)
                    {
                        // check if there is a QC state associated with this flag
                        DataState state = qcId != null ? DataStateManager.getInstance().getStateForRowId(run.getProtocol().getContainer(), qcId) : null;
                        if (state != null)
                        {
                            // GH Issue 1619: use the run's container, not the request's container
                            ExperimentAuditEvent event = new ExperimentAuditEvent(run.getContainer(), comment);

                            event.setProtocolLsid(run.getProtocol().getLSID());
                            event.setRunLsid(run.getLSID());
                            event.setProtocolRun(ExperimentAuditProvider.getKey3(run.getProtocol(), run));

                            switch (action)
                            {
                                case INSERT:
                                    event.setMessage("QC State was set to: " + state.getLabel());
                                    break;
                                case UPDATE:
                                    event.setMessage("QC State was updated to: " + state.getLabel());
                                    break;
                                case DELETE:
                                    event.setMessage("QC State was removed: " + state.getLabel());
                                    break;
                            }
                            event.setQcState(state.getRowId());
                            AuditLogService.get().addEvent(user, event);
                        }
                    }
                }
                catch (ConversionException e)
                {
                    LOG.warn("Unable to log audit event for QC flag changes: {}", e.getMessage());
                }
            }
        }
    }

    public static class TestCase extends AbstractContainerScopingTest
    {
        // GH Issue 1808
        @Test
        public void testQCFlagWritesScopedToRunContainer() throws Exception
        {
            User admin = getAdmin();
            // restricted so the editor's role is saved on folder A's own policy instead of the shared parent's
            Container folderA = createRestrictedContainer("A");
            Container folderB = createRestrictedContainer("B");
            User editorA = createUserInRole(folderA, EditorRole.class);

            ExpProtocol protocolA = createProtocol(folderA, "QCFlagTestA", admin);
            ExpProtocol protocolB = createProtocol(folderB, "QCFlagTestB", admin);
            ExpRun runB = createRun(folderB, protocolB, admin);
            long flagA = insertFlag(createRun(folderA, protocolA, admin), admin);
            long flagB = insertFlag(runB, admin);

            QueryUpdateService designQus = getUpdateService(editorA, folderA, protocolA);
            QueryUpdateService expQus = getUpdateService(editorA, folderA, null);
            List<Map<String, Object>> updateB = List.of(new CaseInsensitiveHashMap<>(Map.of("RowId", flagB, "Comment", "changed")));
            List<Map<String, Object>> keyB = List.of(new CaseInsensitiveHashMap<>(Map.of("RowId", flagB)));
            List<Map<String, Object>> insertB = List.of(new CaseInsensitiveHashMap<>(Map.of("Run", runB.getRowId(), "FlagType", "GH1808", "Enabled", true)));

            // B's run isn't in folder A's assay design
            assertThrows(NotFoundException.class, () -> designQus.updateRows(editorA, folderA, updateB, null, new BatchValidationException(), null, null));
            assertThrows(NotFoundException.class, () -> designQus.deleteRows(editorA, folderA, keyB, null, null));

            // exp.QCFlags has no design filter, so the editor's lack of permission in folder B is what stops these
            assertThrows(UnauthorizedException.class, () -> expQus.updateRows(editorA, folderA, updateB, null, new BatchValidationException(), null, null));
            assertThrows(UnauthorizedException.class, () -> expQus.deleteRows(editorA, folderA, keyB, null, null));
            assertThrows(UnauthorizedException.class, () -> expQus.insertRows(editorA, folderA, insertB, new BatchValidationException(), null, null));
            assertEquals("Folder B's QC flag should be unchanged", "original", getComment(flagB));
            assertEquals("No QC flag should be added to folder B's run", 1, new TableSelector(ExperimentService.get().getTinfoAssayQCFlag(),
                    new SimpleFilter(FieldKey.fromParts("RunId"), runB.getRowId()), null).getRowCount());

            // positive control: the editor can update a QC flag in their own folder
            designQus.updateRows(editorA, folderA, List.of(new CaseInsensitiveHashMap<>(Map.of("RowId", flagA, "Comment", "changed"))), null, new BatchValidationException(), null, null);
            assertEquals("Folder A's QC flag should be updated", "changed", getComment(flagA));
        }

        private QueryUpdateService getUpdateService(User user, Container c, @Nullable ExpProtocol protocol)
        {
            UserSchema schema = QueryService.get().getUserSchema(user, c, ExpSchema.SCHEMA_NAME);
            if (protocol == null)
                return schema.getTable(ExpSchema.TableType.QCFlags.name()).getUpdateService();

            ExpQCFlagTableImpl table = ExperimentServiceImpl.get().createQCFlagsTable(ExpSchema.TableType.QCFlags.name(), schema, null);
            table.populate();
            table.setAssayProtocol(null, protocol);
            return table.getUpdateService();
        }

        private ExpProtocol createProtocol(Container c, String name, User user) throws Exception
        {
            ExpProtocol protocol = ExperimentService.get().createExpProtocol(c, ExpProtocol.ApplicationType.ProtocolApplication, name);
            return ExperimentService.get().insertSimpleProtocol(protocol, user);
        }

        private ExpRun createRun(Container c, ExpProtocol protocol, User user) throws Exception
        {
            ExpRun run = ExperimentService.get().createExperimentRun(c, protocol.getName() + " run");
            run.setProtocol(protocol);
            PipeRoot pipeRoot = PipelineService.get().findPipelineRoot(c);
            assertNotNull(pipeRoot);
            run.setFilePathRoot(pipeRoot.getRootFileLike());
            return ExperimentService.get().saveSimpleExperimentRun(run, emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptyMap(), new ViewBackgroundInfo(c, user, null), null, false);
        }

        private long insertFlag(ExpRun run, User user)
        {
            Map<String, Object> row = new HashMap<>();
            row.put("RunId", run.getRowId());
            row.put("FlagType", "GH1808");
            row.put("Enabled", true);
            row.put("Comment", "original");
            return ((Number) Table.insert(user, ExperimentService.get().getTinfoAssayQCFlag(), row).get("RowId")).longValue();
        }

        private @Nullable String getComment(long flagRowId)
        {
            return new TableSelector(ExperimentService.get().getTinfoAssayQCFlag().getColumn("Comment"),
                    new SimpleFilter(FieldKey.fromParts("RowId"), flagRowId), null).getObject(String.class);
        }
    }
}
