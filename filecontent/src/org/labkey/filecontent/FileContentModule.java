/*
 * Copyright (c) 2008-2026 LabKey Corporation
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

import com.google.common.base.Suppliers;
import org.apache.commons.lang3.StringUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.labkey.api.admin.FolderSerializationRegistry;
import org.labkey.api.attachments.AttachmentService;
import org.labkey.api.audit.AuditLogService;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.CoreSchema;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.SqlSelector;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TableSelector;
import org.labkey.api.exp.property.PropertyService;
import org.labkey.api.files.FileContentService;
import org.labkey.api.files.FileSystemAttachmentType;
import org.labkey.api.files.view.FilesWebPart;
import org.labkey.api.message.digest.DailyMessageDigest;
import org.labkey.api.message.settings.MessageConfigService;
import org.labkey.api.module.DefaultModule;
import org.labkey.api.module.ModuleContext;
import org.labkey.api.pipeline.PipelineService;
import org.labkey.api.query.FieldKey;
import org.labkey.api.usageMetrics.SimpleMetricsService;
import org.labkey.api.usageMetrics.UsageMetricsService;
import org.labkey.api.util.FileUtil;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.Pair;
import org.labkey.api.util.SystemMaintenance;
import org.labkey.api.view.Portal;
import org.labkey.api.view.WebPartFactory;
import org.labkey.api.webdav.WebdavService;
import org.labkey.filecontent.message.FileContentDigestProvider;
import org.labkey.filecontent.message.FileEmailConfig;
import org.labkey.filecontent.message.ShortMessageDigest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class FileContentModule extends DefaultModule
{
    public static final String NAME = "FileContent";

    @Override
    public String getName()
    {
        return NAME;
    }

    static void incrementNamedFileSetMetric(String metricName)
    {
        SimpleMetricsService.get().increment(FileContentMetricArea.NAMED_FILE_SETS, metricName);
    }

    private static boolean usesNamedFileSet(@Nullable String webPartProperties)
    {
        if (webPartProperties == null)
            return false;

        String fileSet = null;
        String fileRoot = null;
        for (Pair<String, String> prop : PageFlowUtil.fromQueryString(webPartProperties))
        {
            if (FilesWebPart.FILESET_PROPERTY_NAME.equals(prop.getKey()))
                fileSet = StringUtils.trimToNull(prop.getValue());
            else if (FilesWebPart.FILE_ROOT_PROPERTY_NAME.equals(prop.getKey()))
                fileRoot = StringUtils.trimToNull(prop.getValue());
        }
        return FilesWebPart.usesNamedFileSet(fileSet, fileRoot);
    }

    @Override
    public Double getSchemaVersion()
    {
        return 27.000;
    }

    @Override
    protected void init()
    {
        addController("filecontent", FileContentController.class);
        PropertyService.get().registerDomainKind(new FilePropertiesDomainKind());
        FileContentService.setInstance(FileContentServiceImpl.getInstance());
        AttachmentService.get().registerAttachmentParentType(FileSystemAttachmentType.get());
    }

    @Override
    @NotNull
    protected Collection<WebPartFactory> createWebPartFactories()
    {
        return List.of(
            new FilesWebPart.Factory()
        );
    }

    @Override
    public boolean hasScripts()
    {
        return true;
    }

    @NotNull
    @Override
    public Collection<String> getSummary(Container c)
    {
        List<String> result = new ArrayList<>();
        FileContentServiceImpl service = FileContentServiceImpl.getInstance();
        Path file = service.getFileRootPath(c, FileContentService.ContentType.files);
        if (file != null && Files.isDirectory(file))
        {
            int fileCount = 0;
            int directoryCount = 0;
            try
            {
                List<String> fileNames = new ArrayList<>();
                List<String> directoryNames = new ArrayList<>();
                try (Stream<Path> paths = Files.list(file))
                {
                    for (Path child : paths.collect(Collectors.toSet()))
                    {
                        if (!Files.isDirectory(child))
                        {
                            fileCount++;
                            if (fileNames.size() < 3)
                            {
                                fileNames.add(FileUtil.getFileName(child));
                            }
                        }
                        else
                        {
                            directoryCount++;
                            if (directoryNames.size() < 3)
                            {
                                directoryNames.add(FileUtil.getFileName(child));
                            }
                        }
                    }
                }
                if (fileCount == 1)
                {
                    result.add("One file: " + fileNames.getFirst());
                }
                if (fileCount > 1)
                {
                    result.add(fileCount + " files, including: " + StringUtils.join(fileNames, ", "));
                }
                if (directoryCount == 1)
                {
                    result.add("One directory in the file system, which may contain additional files: " + directoryNames.getFirst());
                }
                if (directoryCount > 1)
                {
                    result.add(directoryCount + " directories in the file system, which may contain additional files, including: " + StringUtils.join(directoryNames, ", "));
                }
            }
            catch (IOException ignored) {}
        }

        return result;
    }

    @Override
    public void doStartup(ModuleContext moduleContext)
    {
        SimpleMetricsService.get().describeFeatureAreas(FileContentMetricArea.values());

        WebdavService.get().addProvider(new FileWebdavProvider());

        // initialize message digests
        ShortMessageDigest.getInstance().addProvider(new FileContentDigestProvider(FileEmailConfig.SHORT_DIGEST));

        // Note: DailyMessageDigest timer is initialized by the AnnouncementModule
        DailyMessageDigest.getInstance().addProvider(new FileContentDigestProvider(FileEmailConfig.DAILY_DIGEST));

        // initialize message config provider
        MessageConfigService.get().registerConfigType(new FileEmailConfig());
        ContainerManager.addContainerListener(new FileContentContainerListener());
        ContainerManager.addContainerListener(FileContentServiceImpl.getInstance().getContainerListener());

        FolderSerializationRegistry fsr = FolderSerializationRegistry.get();
        if (fsr != null)
        {
            fsr.addFactories(new FileWriter.Factory(), new FileImporter.Factory());
        }

        AuditLogService.get().registerAuditType(new FileSystemBatchAuditProvider());

        UsageMetricsService.get().registerUsageMetrics(getName(), metrics -> {
            // During system maintenance, FileRootMaintenanceTask populates FileRootSize and FileRootLastCrawled for every container (subject to a timeout)
            TableInfo containers = CoreSchema.getInstance().getTableInfoContainers();
            SQLFragment select = SQLFragment.unsafe("SELECT SUM(FileRootSize) AS TotalSize, MIN(FileRootLastCrawled) EarliestCrawl, COUNT(*) AS AllFileRoots, COUNT(FileRootLastCrawled) AS FileRootsCrawled FROM ").append(containers);
            Supplier<Map<String, Object>> map = Suppliers.memoize(() -> new SqlSelector(containers.getSchema(), select)
                .getMap());
            metrics.put("fileRootsTotalSize", () -> map.get().get("TotalSize"), "Sum of all containers' file root sizes in bytes, as of each one's last system maintenance crawl, excluding the full-text search index; null if none crawled");
            metrics.put("fileRootsEarliestCrawlTime", () -> map.get().get("EarliestCrawl"), "Oldest last-crawled time across containers' file roots, showing how stale fileRootsTotalSize may be; null if none crawled");
            metrics.put("fileRootsCrawled", () -> ((Number)map.get().get("FileRootsCrawled")).longValue(), "Containers whose file root has been crawled for size at least once, including invalid or missing roots");
            metrics.put("fileRootsNotYetCrawled", () -> ((Number)map.get().get("AllFileRoots")).longValue() - ((Number)map.get().get("FileRootsCrawled")).longValue(), "Containers whose file root has never been crawled for size");

            // findPipelineRoot() is non-null only for a valid pipeline override on the folder or an ancestor, since a disabled file root has no default
            Supplier<Map<Boolean, Long>> disabledFileRoots = Suppliers.memoize(() -> new TableSelector(FileRootManager.getTinfoFileRoots(), PageFlowUtil.set("Container"),new SimpleFilter(FieldKey.fromParts("Enabled"), false), null)
                .getArrayList(String.class).stream()
                .map(ContainerManager::getForId)
                .filter(c -> c != null && !c.isRoot())
                .collect(Collectors.partitioningBy(c -> PipelineService.get().findPipelineRoot(c) != null, Collectors.counting())));
            metrics.put("disabledFileRootsWithPipelineOverride", () -> disabledFileRoots.get().get(true), "Folders with a disabled file root that still have a valid pipeline root override on the folder or an ancestor");
            metrics.put("disabledFileRootsWithoutPipelineOverride", () -> disabledFileRoots.get().get(false), "Folders with a disabled file root and no valid pipeline root override");

            TableInfo mappedDirectories = CoreSchema.getInstance().getMappedDirectories();
            Supplier<Map<String, Object>> fileSets = Suppliers.memoize(() -> new SqlSelector(mappedDirectories.getSchema(),
                    SQLFragment.unsafe("SELECT COUNT(*) AS NamedFileSets, COUNT(DISTINCT Container) AS NamedFileSetContainers FROM ").append(mappedDirectories, "md"))
                .getMap());
            metrics.put("namedFileSets", () -> fileSets.get().get("NamedFileSets"), "Named file sets across all containers");
            metrics.put("namedFileSetContainers", () -> fileSets.get().get("NamedFileSetContainers"), "Distinct containers that define at least one named file set");

            metrics.put("filesWebPartsUsingFileSet", () -> {
                try (Stream<String> webPartProperties = new TableSelector(Portal.getTableInfoPortalWebParts(), PageFlowUtil.set("Properties"), new SimpleFilter(FieldKey.fromParts("Name"), FilesWebPart.PART_NAME), null)
                    .uncachedStream(String.class))
                {
                    return webPartProperties.filter(FileContentModule::usesNamedFileSet).count();
                }
            }, "Files web parts across the server configured to show a named file set");

            return metrics;
        });

        SystemMaintenance.addTask(new FileRootMaintenanceTask());
    }

    @Override
    public void startBackgroundThreads()
    {
        ShortMessageDigest.getInstance().initializeTimer();
    }

    @Override
    @NotNull
    public Set<String> getSchemaNames()
    {
        return PageFlowUtil.set(FileRootManager.FILE_CONTENT_SCHEMA_NAME);
    }

    @Override
    public @NotNull Set<Class<?>> getUnitTests()
    {
        return Set.of(FileRootMaintenanceTask.TestCase.class);
    }

    @Override
    public @NotNull Set<Class<?>> getIntegrationTests()
    {
        return Set.of(
            FileContentController.TestCase.class,
            FileContentServiceImpl.TestCase.class
        );
    }
}
