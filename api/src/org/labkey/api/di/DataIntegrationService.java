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
package org.labkey.api.di;

import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.labkey.api.data.ColumnInfo;
import org.labkey.api.data.Container;
import org.labkey.api.data.TableInfo;
import org.labkey.api.dataiterator.DataIterator;
import org.labkey.api.dataiterator.DataIteratorBuilder;
import org.labkey.api.dataiterator.DataIteratorContext;
import org.labkey.api.pipeline.PipelineJobException;
import org.labkey.api.query.BatchValidationException;
import org.labkey.api.security.User;
import org.labkey.api.services.ServiceRegistry;
import org.labkey.api.util.Pair;
import org.labkey.api.view.NotFoundException;
import org.labkey.remoteapi.Connection;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * Services provided for running ETLs within the server, and for incremental reimport of lists and datasets
 * (see ReimportDataBuilder), which ETLs do not use.
 * User: matthewb
 * Date: 2013-04-03
 */
public interface DataIntegrationService
{
    String MODULE_NAME = "DataIntegration";

    static DataIntegrationService get()
    {
        return ServiceRegistry.get().getService(DataIntegrationService.class);
    }

    static void setInstance(DataIntegrationService impl)
    {
        ServiceRegistry.get().registerService(DataIntegrationService.class, impl);
    }

    void registerStepProviders();
    @Nullable Long runTransformNow(Container c, User u, String transformId) throws PipelineJobException, NotFoundException;

    boolean resetTransformState(Container c, User user, @NotNull String transformId);

    /** @return a pair with the total number of rows that were deleted across all tables in the ETL, and any error messages */
    Pair<Long, String> truncateTargets(Container c, User user, String transformId);

    RemoteConnection getRemoteConnection(String name, Container c, @Nullable Logger log);

    /**
     * Returns the Set of transform job IDs for the container
     */
    Set<Long> getTransformRunJobIds(Container c);

    /**
     * Execute an efficient reimport operation Create a dataIterator based on target.getQueryUpdateService()
     * using a diffing merge operation e.g. ignore unchanged rows in import
     *
     * The provided DataIterator must be scrollable.  Usually it would be backed
     * by a file-based DataLoader, but that is not required.  It _must_ return the same data on each pass!
     *
     * Target table must have a diImportHash (VARCHAR) column, which is matched against an MD5 hash of the raw (unconverted) data values from input dataiterator
     * If the target has a diModified (TIMESTAMP) column, it is set to the import time; it is not compared to the input's "modified"
     * NOTE: if dataiterator contains generated data (e.g. LSID, they can be excluded form hash using setHashColumns)
     * NOTE: hash is column order sensitive
     *
     * NOTE! Not the same as QueryUpdateService.ImportOptions.REPLACE.  Each of these
     * enums is a separate operation (ReimportOperations.UPDATE does not imply UPDATE+INSERT like QueryUpdateService.ImportOptions.REPLACE does)
     */
    enum ReimportOperations
    {
        INSERT,
        UPDATE, REPLACE, // pick ONE
        DELETE
    }


    interface ReimportDataBuilder
    {
        void setReimportOptions(Set<ReimportOperations> ops);
        ReimportDataBuilder setTarget(TableInfo tableInfo);
        ReimportDataBuilder setSource(DataIteratorBuilder dib);

        /**
         * Allow caller to specify we should use this alternate unique (NOT NULL) key instead of target.getPkColumns()
         *
         * This _almost_ lets solves the dataset lsid case (e.g. use (ptid,sequencenum)).  However, we allow specifying
         * the sequencenum in so many different ways that this isn't sufficient (see SequenceNumImportHelper)
         */
        void useAlternateKey(List<ColumnInfo> ak);

        /* CONSDIER: extend TableInfo so it can supply this DataIterator (e.g. DataIterator getPrimaryKeyDataiterator(DataIterator in)) */
        void setPrimaryKeyHelper(BiFunction<DataIterator, DataIteratorContext, DataIterator> wrap);

        /* Ignore import data with modified <= modifiedSince.  This option is not supported with ReimportOperations.DELETE */
        void setModifiedSince(Timestamp modifiedSince);

        /** config params to pass to QUS insert/merge */
        void setConfigParameters(Map<Enum, Object> config);

        /** check that this Reimport configuration is valid (valid target table, valid options etc) */
        void validate();
        void execute();

        //void dryRun(BatchValidationException ex);

        // after execute() or dryRun() this method can be used
        // NOTE: if a merge is performed insert/updated are not separated (SPEC?)
        // if merge >= 0 then getInserted() and getUpdated() will == -1 (and vice versa)
        int getProcessed();     // rows read from source, might not be set if there is nothing to do (e.g. delete rows from emtpy table)
        int getInserted();      // rows inserted
        int getUpdated();       // rows updates
        int getMerged();        // in the case of merge, insert and updated rows are combined into one number (sorry)
        int getDeleted();       // rows deleted
    }

    boolean supportsReimport(TableInfo ti);
    ReimportDataBuilder createReimportBuilder(User user, Container container, TableInfo ti, BatchValidationException ex);

    enum Columns
    {
        TransformRunId("diTransformRunId"),
        TransformModified("diModified"),
        TransformModifiedBy("diModifiedBy"),
        TransformRowVersion("diRowVersion"),
        TransformCreated("diCreated"),
        TransformCreatedBy("diCreatedBy"),
        TransformImportHash("diImportHash");

        final String _name;

        Columns(String name)
        {
            _name = name;
        }

        public String getColumnName()
        {
            return _name;
        }
    }

    class RemoteConnection
    {
        public Connection connection;
        public String remoteContainer;
    }
}
