/*
 * Copyright (c) 2024-2026 LabKey Corporation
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
package org.labkey.filecontent;

import org.apache.commons.io.file.CountingPathVisitor;
import org.apache.commons.io.file.PathUtils;
import org.apache.commons.lang3.mutable.MutableBoolean;
import org.apache.commons.lang3.mutable.MutableInt;
import org.apache.commons.lang3.time.DateUtils;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.CoreSchema;
import org.labkey.api.data.JdbcType;
import org.labkey.api.data.Parameter;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SqlExecutor;
import org.labkey.api.data.SqlSelector;
import org.labkey.api.data.StopIteratingException;
import org.labkey.api.data.TableInfo;
import org.labkey.api.files.FileContentService;
import org.labkey.api.search.SearchService;
import org.labkey.api.util.FileUtil;
import org.labkey.api.util.HeartBeat;
import org.labkey.api.util.SystemMaintenance.MaintenanceTask;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Date;
import java.util.Objects;

public class FileRootMaintenanceTask implements MaintenanceTask
{
    // Spend no more than 10 minutes crawling and computing folder sizes
    private static final int MAX_MINUTES = 10;

    @Override
    public String getDescription()
    {
        return "Calculate file root sizes";
    }

    @Override
    public String getName()
    {
        return "FileRootMaintenanceTask";
    }

    @Override
    public boolean canDisable()
    {
        return false;
    }

    @Override
    public void run(Logger log)
    {
        FileContentService service = FileContentService.get();

        if (service != null)
        {
            long deadline = HeartBeat.currentTimeMillis() + DateUtils.MILLIS_PER_MINUTE * MAX_MINUTES;
            MutableInt rootCount = new MutableInt();
            MutableBoolean finished = new MutableBoolean(true);
            TableInfo containers = CoreSchema.getInstance().getTableInfoContainers();

            Path indexPath = SearchService.get().getIndexPath();

            SqlExecutor executor = new SqlExecutor(containers.getSchema());
            SQLFragment selectSql = SQLFragment.unsafe("SELECT RowId, EntityId, FileRootSize FROM ").append(containers).unsafeAppend(" ORDER BY FileRootLastCrawled NULLS FIRST");

            new SqlSelector(containers.getSchema(), selectSql)
                .forEach(FileRootRecord.class, record -> {
                    Container c = ContainerManager.getForId(record.entityId());
                    if (c != null)
                    {
                        Path root = service.getFileRootPath(c);
                        try
                        {
                            Long size = null != root && Files.isDirectory(root) ? getSize(root, indexPath) : null;
                            long current = HeartBeat.currentTimeMillis();

                            // Update FileRootSize only if it changed. Always update LastCrawled, even for invalid file
                            // roots and non-changing sizes.
                            boolean sizeChanged = !Objects.equals(record.fileRootSize(), size);
                            SQLFragment updateSql = SQLFragment.unsafe("UPDATE ").append(containers);
                            if (sizeChanged)
                                // Use a TypedValue to avoid a type conversion problem on Postgres when the value is null
                                updateSql.unsafeAppend(" SET FileRootLastCrawled = ?, FileRootSize = ? WHERE EntityId = ?", new Date(current), new Parameter.TypedValue(size, JdbcType.BIGINT), record.entityId());
                            else
                                updateSql.unsafeAppend(" SET FileRootLastCrawled = ? WHERE EntityId = ?", new Date(current), record.entityId());

                            // core.Containers has no PK, so Table.update() is not an option
                            executor.execute(updateSql);
                            ContainerManager.uncache(c);  // Container stashes FileRootLastCrawled & FileRootSize

                            rootCount.increment();

                            if (current >= deadline)
                            {
                                finished.setFalse();
                                throw new StopIteratingException();
                            }
                        }
                        catch (IOException e)
                        {
                            log.error("Failed to get size for {} in {}", root, c.getPath(), e);
                        }
                    }
                });

            if (finished.getValue())
                log.info("Completed crawling all {} file roots", rootCount.getValue());
            else
                log.info("Crawled {} file roots before reaching the {}-minute deadline. Crawling will continue during the next system maintenance run.", rootCount.getValue(), MAX_MINUTES);
        }
    }

    /** @param excluded directory to leave out, such as the search index, which is inside the site-wide file root by default */
    private static long getSize(@NotNull Path root, @Nullable Path excluded) throws IOException
    {
        // The index path is admin-entered, so it may not be normalized
        Path skip = null == excluded ? null : excluded.toAbsolutePath().normalize();
        CountingPathVisitor visitor = new CountingPathVisitor.Builder()
            .setDirectoryFilter((dir, _) -> dir.toAbsolutePath().normalize().equals(skip) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE)
            .get();
        return PathUtils.visitFileTree(visitor, root).getPathCounters().getByteCounter().getLong();
    }

    private record FileRootRecord(int rowId, String entityId, Long fileRootSize) {}

    public static class TestCase extends Assert
    {
        @Test
        public void testGetSize() throws IOException
        {
            Path root = Files.createTempDirectory("fileRootMaintenanceTest");
            try
            {
                Path index = FileUtil.createDirectories(root.resolve("index/nested")).getParent();
                Files.write(root.resolve("a.txt"), new byte[10]);
                Files.write(FileUtil.createDirectory(root.resolve("project")).resolve("b.txt"), new byte[20]);
                Files.write(index.resolve("segment"), new byte[100]);
                Files.write(index.resolve("nested/segment"), new byte[200]);

                assertEquals("No exclusion", 330, getSize(root, null));
                assertEquals("Excluded directory", 30, getSize(root, index));
                assertEquals("Unnormalized exclusion", 30, getSize(root, root.resolve("project/../index")));
                assertEquals("Exclusion outside the root", 20, getSize(root.resolve("project"), index));
            }
            finally
            {
                FileUtil.deleteDir(root);
            }
        }
    }
}
