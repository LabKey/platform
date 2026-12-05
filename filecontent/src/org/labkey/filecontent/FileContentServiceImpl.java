/*
 * Copyright (c) 2009-2026 LabKey Corporation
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

import org.apache.commons.io.FilenameUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.After;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.action.SpringActionController;
import org.labkey.api.admin.AdminUrls;
import org.labkey.api.attachments.AttachmentDirectory;
import org.labkey.api.attachments.AttachmentService;
import org.labkey.api.cache.Cache;
import org.labkey.api.cache.CacheManager;
import org.labkey.api.cloud.CloudStoreService;
import org.labkey.api.collections.CaseInsensitiveHashMap;
import org.labkey.api.data.CompareType;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.ContainerManager.ContainerListener;
import org.labkey.api.data.ContainerType;
import org.labkey.api.data.CoreSchema;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.SqlExecutor;
import org.labkey.api.data.TabContainerType;
import org.labkey.api.data.Table;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TableSelector;
import org.labkey.api.data.WorkbookContainerType;
import org.labkey.api.exp.Lsid;
import org.labkey.api.exp.api.ExpData;
import org.labkey.api.exp.api.ExpProtocol;
import org.labkey.api.exp.api.ExpRun;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.exp.query.ExpDataTable;
import org.labkey.api.exp.query.ExpSchema;
import org.labkey.api.files.DirectoryPattern;
import org.labkey.api.files.FileContentService;
import org.labkey.api.files.FileListener;
import org.labkey.api.files.FilesAdminOptions;
import org.labkey.api.files.UnsetRootDirectoryException;
import org.labkey.api.files.view.FilesWebPart;
import org.labkey.api.module.Module;
import org.labkey.api.module.ModuleLoader;
import org.labkey.api.pipeline.PipeRoot;
import org.labkey.api.pipeline.PipelineService;
import org.labkey.api.pipeline.PipelineUrls;
import org.labkey.api.query.BatchValidationException;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.QueryUpdateService;
import org.labkey.api.security.User;
import org.labkey.api.security.permissions.AdminOperationsPermission;
import org.labkey.api.settings.AppProps;
import org.labkey.api.settings.RandomSiteSettingsPropertyHandler;
import org.labkey.api.settings.StartupPropertyEntry;
import org.labkey.api.settings.WriteableAppProps;
import org.labkey.api.test.TestWhen;
import org.labkey.api.util.ContainerUtil;
import org.labkey.api.util.DOM;
import org.labkey.api.util.FileUtil;
import org.labkey.api.util.GUID;
import org.labkey.api.util.HtmlString;
import org.labkey.api.util.NetworkDrive;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.Path;
import org.labkey.api.util.TestContext;
import org.labkey.api.util.URIUtil;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.HttpView;
import org.labkey.api.view.ViewBackgroundInfo;
import org.labkey.api.view.ViewContext;
import org.labkey.api.view.template.WarningProvider;
import org.labkey.api.view.template.WarningService;
import org.labkey.api.view.template.Warnings;
import org.labkey.api.webdav.WebdavResource;
import org.labkey.api.webdav.WebdavService;
import org.labkey.filecontent.files.FileRoot;
import org.labkey.filecontent.files.MissingRootDirectoryException;
import org.labkey.vfs.FileLike;

import java.beans.PropertyChangeEvent;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.labkey.api.settings.AppProps.SCOPE_SITE_SETTINGS;
import static org.labkey.api.util.DOM.Attribute.href;
import static org.labkey.api.util.DOM.at;

public class FileContentServiceImpl implements FileContentService, WarningProvider
{
    private static final Logger _log = LogManager.getLogger(FileContentServiceImpl.class);
    private static final String UPLOAD_LOG = ".upload.log";
    private static final FileContentServiceImpl INSTANCE = new FileContentServiceImpl();

    private final ContainerListener _containerListener = new FileContentServiceContainerListener();
    private final List<FileListener> _fileListeners = new CopyOnWriteArrayList<>();

    private final List<DirectoryPattern> _ziploaderPattern = new CopyOnWriteArrayList<>();

    private volatile boolean _fileRootSetViaStartupProperty = false;
    private String _problematicFileRootMessage;

    @Override
    public int fixContainerForExpDataFiles(User admin)
    {
        _log.info("Populating exp.data with rows for all the files in all containers");
        ensureFileDataInAllContainers(admin);

        // Delete entries with duplicate datafileurls
        SQLFragment sql = SQLFragment.unsafe("""
                DELETE FROM exp.data WHERE RowId IN (SELECT RowId
                                                     FROM exp.data
                                                     WHERE datafileurl IN (SELECT DataFileURL
                                                                           FROM (SELECT DataFileURL, COUNT(*) AS count
                                                                                 FROM exp.data
                                                                                 WHERE DataFileURL IS NOT NULL
                                                                                 GROUP BY DataFileUrl) c
                                                                           WHERE c.count > 1))
                                                     AND datafileurl LIKE '%/sampletype/%'""");
        int count = new SqlExecutor(ExperimentService.get().getSchema().getScope()).execute(sql);
        _log.info("Deleted {} duplicate entries from exp.data", count);
        _log.info("Repopulating file data in exp.data.");
        ensureFileDataInAllContainers(admin);
        return count;
    }

    private void ensureFileDataInAllContainers(User user)
    {
        ContainerManager.getAllChildren(ContainerManager.getRoot()).forEach(c ->
                {

                    ExpDataTable expDataTable = ExperimentService.get().createDataTable("data", new ExpSchema(user, c), null);
                    if (expDataTable != null)
                        ensureFileDataUnsynchronized(expDataTable);
                }
        );
    }

    enum FileAction
    {
        UPLOAD,
        DELETE
    }

    static FileContentServiceImpl getInstance()
    {
        return INSTANCE;
    }

    private FileContentServiceImpl()
    {
        WarningService.get().register(this);
    }

    @Override
    public @Nullable Container getContainerForFilePath(java.nio.file.Path path)
    {
        // Ignore cloud files for now
        if (FileUtil.hasCloudScheme(path))
            return null;

        // Anchor on the most specific root holding the path: the site default root or a custom file root
        Container anchor = null;
        java.nio.file.Path anchorPath = null;
        java.nio.file.Path defaultRootPath = getSiteDefaultRoot().toPath();
        if (URIUtil.isDescendant(defaultRootPath.toUri(), path.toUri()))
        {
            anchor = ContainerManager.getRoot();
            anchorPath = defaultRootPath;
        }

        for (FileRoot root : FileRootManager.get().getFileRoots())
        {
            // Skip cloud roots before resolving: resolution goes through CloudStoreService, which may be absent or misconfigured
            if (isCloudFileRoot(root.getPath()))
                continue;
            Container c = ContainerManager.getForId(root.getContainer());
            if (c == null || c.isRoot() || isUseDefaultRoot(c))
                continue;
            java.nio.file.Path rootPath = getExistingFileRootPath(c);
            if (rootPath != null && URIUtil.isDescendant(rootPath.toUri(), path.toUri()) && (anchorPath == null || URIUtil.isDescendant(anchorPath.toUri(), rootPath.toUri())))
            {
                anchor = c;
                anchorPath = rootPath;
            }
        }

        if (anchor == null)
            return null;

        // Child folder roots default to a matching subdirectory, so walk the path's segments down the container tree
        Container owner = anchor;

        for (java.nio.file.Path segment : anchorPath.relativize(path))
        {
            Container child = owner.getChild(segment.toString());
            if (child == null)
                break;
            owner = child;
        }

        // A child's default root sits beside the parent's @files, so a moved child's old location belongs to no folder
        if (owner.isRoot())
            return null;

        java.nio.file.Path fileRoot = getExistingFileRootPath(owner);
        return fileRoot != null && URIUtil.isDescendant(fileRoot.toUri(), path.toUri()) ? owner : null;
    }

    private @Nullable java.nio.file.Path getExistingFileRootPath(@NotNull Container c)
    {
        return isFileRootDisabled(c) ? null : resolveFileRootPath(c, false);
    }

    @Override
    public @Nullable File getFileRoot(@NotNull Container c, @NotNull ContentType type)
    {
        switch (type)
        {
            case files:
            case assayfiles:
                String folderName = getFolderName(type);
                if (folderName == null)
                    folderName = "";

                java.nio.file.Path dir = getFileRootPath(c);
                return dir != null ? dir.resolve(folderName).toFile() : null;

            case scripts:
                java.nio.file.Path scriptsRoot = getFileRootPath(c, type);
                return scriptsRoot != null ? scriptsRoot.toFile() : null;

            case pipeline:
                PipeRoot root = PipelineService.get().findPipelineRoot(c);
                return root != null ? root.getRootPath() : null;
        }
        return null;
    }

    @Override
    public @Nullable java.nio.file.Path getFileRootPath(@NotNull Container c, @NotNull ContentType type)
    {
        switch (type)
        {
            case files:
            case assayfiles:
                java.nio.file.Path fileRootPath = getFileRootPath(c);
                if (null != fileRootPath && !FileUtil.hasCloudScheme(fileRootPath))  // Don't add @files when we're in the cloud
                    fileRootPath = fileRootPath.resolve(getFolderName(type));
                return fileRootPath;

            case scripts:
                // Return null rather than the bare file root so callers can't mistake the root itself for the @scripts directory.
                java.nio.file.Path scriptsRootPath = getFileRootPath(c);
                if (null == scriptsRootPath || FileUtil.hasCloudScheme(scriptsRootPath))
                    return null;
                return scriptsRootPath.resolve(getFolderName(type));

            case pipeline:
                PipeRoot root = PipelineService.get().findPipelineRoot(c);
                return root != null ? root.getRootNioPath() : null;
        }
        return null;
    }

    // Returns full uri to file root for this container.  filePath is optional relative path to a file under the file root
    @Override
    public @Nullable URI getFileRootUri(@NotNull Container c, @NotNull ContentType type, @Nullable String filePath)
    {
        java.nio.file.Path root = FileContentService.get().getFileRootPath(c, FileContentService.ContentType.files);
        if (root != null)
        {
            String path = root.toString();
            if (filePath != null) {
                path += filePath;
            }

            // non-unix needs a leading slash
            if (!path.startsWith("/") && !path.startsWith("\\"))
            {
                path = "/" + path;
            }
            return FileUtil.createUri(path);
        }

        return null;
    }

    @Override
    public @Nullable File getFileRoot(@NotNull Container c)
    {
        java.nio.file.Path path = getFileRootPath(c);
        throwIfPathNotFile(path, c);
        return path.toFile();
    }

    @Override
    public @Nullable java.nio.file.Path getFileRootPath(@NotNull Container c)
    {
        if (c.isRoot())
            return getSiteDefaultRootPath();

        if (!isFileRootDisabled(c))
            return resolveFileRootPath(c, true);

        return null;
    }

    @Override
    public @Nullable java.nio.file.Path getConfiguredFileRootPath(@NotNull Container c, @NotNull ContentType type)
    {
        java.nio.file.Path fileRootPath = c.isRoot() ? getSiteDefaultRootPath() : resolveFileRootPath(c, false);
        if (null != fileRootPath && !FileUtil.hasCloudScheme(fileRootPath))
            fileRootPath = fileRootPath.resolve(getFolderName(type));
        return fileRootPath;
    }

    private @Nullable java.nio.file.Path resolveFileRootPath(@NotNull Container c, boolean createDir)
    {
        FileRoot root = FileRootManager.get().getFileRoot(c);

        // check if there is a site wide file root
        if (root.getPath() == null || isUseDefaultRoot(c))
            return getDefaultRootPath(c, createDir);
        else
            return getNioPath(c, root.getPath());
    }

    @Override
    public File getDefaultRoot(Container c, boolean createDir)
    {
        return getDefaultRootPath(c, createDir).toFile();
    }

    @Override
    public java.nio.file.Path getDefaultRootPath(@NotNull Container c, boolean createDir)
    {
        Container firstOverride = getFirstAncestorWithOverride(c);

        java.nio.file.Path parentRoot;
        if (firstOverride == null)
        {
            parentRoot = getSiteDefaultRoot().toPath();
            firstOverride = ContainerManager.getRoot();
        }
        else
        {
            parentRoot = getFileRootPath(firstOverride);
        }

        if (parentRoot != null && firstOverride != null)
        {
            java.nio.file.Path fileRootPath;
            if (FileUtil.hasCloudScheme(parentRoot))
            {
                // For cloud root, we don't have to create directories for this path
                fileRootPath = CloudStoreService.get().getPathForOtherContainer(firstOverride, c, FileUtil.pathToString(parentRoot), new Path(""));
            }
            else
            {
                // For local, the path may be several directories deep (since it matches the LK folder path), so we should create the directories for that path
                fileRootPath = FileUtil.appendPath(parentRoot.toFile(), Path.parse(getRelativePath(c, firstOverride))).toPath();

                try
                {
                    if (createDir && !NetworkDrive.exists(fileRootPath))
                        FileUtil.createDirectories(fileRootPath);
                }
                catch (IOException e)
                {
                    return null; //  throw new RuntimeException(e);    TODO: does returning null make certain tests, like TargetedMSQCGuideSetTest pass on Windows?
                }
            }

            return fileRootPath;
        }
        return null;
    }

    // Return pretty path string for defaultFileRoot and boolean true if defaultFileRoot is cloud
    @Override
    public DefaultRootInfo getDefaultRootInfo(Container container)
    {
        String defaultRoot = "";
        boolean isDefaultRootCloud = false;
        java.nio.file.Path defaultRootPath = getDefaultRootPath(container, false);
        String cloudName = null;
        if (defaultRootPath != null)
        {
            isDefaultRootCloud = FileUtil.hasCloudScheme(defaultRootPath);
            if (isDefaultRootCloud && !container.isProject())
            {
                FileRoot fileRoot = getDefaultFileRoot(container);
                if (null != fileRoot)
                    defaultRoot = fileRoot.getPath();
                if (null != defaultRoot)
                    cloudName = getCloudRootName(defaultRoot);
            }
            else
            {
                defaultRoot = FileUtil.getAbsolutePath(container, defaultRootPath.toUri());
            }
        }
        return new DefaultRootInfo(defaultRootPath, defaultRoot, isDefaultRootCloud, cloudName);
    }

    @Nullable
    // Get FileRoot associated with path returned form getDefaultRootPath()
    public FileRoot getDefaultFileRoot(Container c)
    {
        Container firstOverride = getFirstAncestorWithOverride(c);

        if (firstOverride == null)
            firstOverride = ContainerManager.getRoot();

        if (null != firstOverride)
            return FileRootManager.get().getFileRoot(firstOverride);
        return null;
    }

    private @NotNull String getRelativePath(Container c, Container ancestor)
    {
        return c.getPath().replaceAll("^" + Pattern.quote(ancestor.getPath()), "");
    }

    //returns the first parent container that has a custom file root, or NULL if none have overrides
    private Container getFirstAncestorWithOverride(Container c)
    {
        Container toTest = c.getParent();
        if (toTest == null)
            return null;

        while (isUseDefaultRoot(toTest))
        {
            if (toTest == null || toTest.equals(ContainerManager.getRoot()))
                return null;

            toTest = toTest.getParent();
        }

        return toTest;
    }

    private java.nio.file.Path getNioPath(Container c, @NotNull String fileRootPath)
    {
        if (isCloudFileRoot(fileRootPath))
            return CloudStoreService.get().getPath(c, getCloudRootName(fileRootPath), new org.labkey.api.util.Path(""));

        return FileUtil.stringToPath(c, fileRootPath, false);       // fileRootPath is unencoded
    }

    private boolean isCloudFileRoot(String fileRootPseudoPath)
    {
        return Strings.CS.startsWith(fileRootPseudoPath, FileContentService.CLOUD_ROOT_PREFIX);
    }

    private String getCloudRootName(@NotNull String fileRootPseudoPath)
    {
        return fileRootPseudoPath.substring(fileRootPseudoPath.indexOf(FileContentService.CLOUD_ROOT_PREFIX) + FileContentService.CLOUD_ROOT_PREFIX.length() + 1);
    }

    @Override
    public boolean isCloudRoot(Container c)
    {
        if (null != c)
        {
            java.nio.file.Path fileRootPath = getFileRootPath(c);
            return null != fileRootPath && FileUtil.hasCloudScheme(fileRootPath);
        }
        return false;
    }

    @Override
    @NotNull
    public String getCloudRootName(Container c)
    {
        if (null != c)
        {
            if (isCloudRoot(c))
            {
                FileRoot root = FileRootManager.get().getFileRoot(c);
                if (null == root.getPath() || isUseDefaultRoot(c))
                {
                    Container firstOverride = getFirstAncestorWithOverride(c);
                    if (null == firstOverride)
                        firstOverride = ContainerManager.getRoot();
                    root = FileRootManager.get().getFileRoot(firstOverride);
                    if (null == root.getPath())
                        return "";
                }
                return getCloudRootName(root.getPath());
            }
        }
        return "";
    }

    @Override
    public void setCloudRoot(@NotNull Container c, String cloudRootName)
    {
        _setFileRoot(c, FileContentService.CLOUD_ROOT_PREFIX + "/" + cloudRootName);
    }

    @Override
    public void setFileRoot(@NotNull Container c, @Nullable File path)
    {
        _setFileRoot(c, (null != path ? FileUtil.getAbsoluteCaseSensitiveFile(path).getAbsolutePath() : null));
    }

    @Override
    public void setFileRootPath(@NotNull Container c, @Nullable String strPath)
    {
        String absolutePath = null;
        if (strPath != null)
        {
            URI uri = FileUtil.createUri(strPath, false);      // strPath is unencoded
            if (FileUtil.hasCloudScheme(uri))
                absolutePath = FileUtil.getAbsolutePath(c, uri);
            else
                absolutePath = FileUtil.getAbsoluteCaseSensitiveFile(new File(uri)).getAbsolutePath();
        }
        _setFileRoot(c, absolutePath);
    }

    private void _setFileRoot(@NotNull Container c, @Nullable String absolutePath)
    {
        if (!c.isContainerFor(ContainerType.DataType.fileRoot))
            throw new IllegalArgumentException("File roots cannot be set for containers of type " + c.getContainerType().getName());
        
        FileRoot root = FileRootManager.get().getFileRoot(c);
        root.setEnabled(true);

        String oldValue = root.getPath();
        String newValue = null;

        // clear out the root
        if (absolutePath == null)
            root.setPath(null);
        else
        {
            root.setPath(absolutePath);
            newValue = root.getPath();
        }

        FileRootManager.get().saveFileRoot(null, root);
        ContainerManager.ContainerPropertyChangeEvent evt = new ContainerManager.ContainerPropertyChangeEvent(
                c, ContainerManager.Property.WebRoot, oldValue, newValue);
        ContainerManager.firePropertyChangeEvent(evt);
    }

    @Override
    public void disableFileRoot(Container container)
    {
        if (container == null || container.isRoot())
            throw new IllegalArgumentException("Disabling either a null project or the root project is not allowed.");

        Container effective = container.getContainerFor(ContainerType.DataType.fileRoot);
        if (effective != null)
        {
            FileRoot root = FileRootManager.get().getFileRoot(effective);
            String oldValue = root.getPath();
            root.setEnabled(false);
            FileRootManager.get().saveFileRoot(null, root);

            ContainerManager.ContainerPropertyChangeEvent evt = new ContainerManager.ContainerPropertyChangeEvent(
                    container, ContainerManager.Property.WebRoot, oldValue, null);
            ContainerManager.firePropertyChangeEvent(evt);
        }
    }

    @Override
    public boolean isFileRootDisabled(Container c)
    {
        Container effective = c.getContainerFor(ContainerType.DataType.fileRoot);
        if (null == effective)
            return false;

        FileRoot root = FileRootManager.get().getFileRoot(effective);
        return !root.isEnabled();
    }

    @Override
    public boolean isUseDefaultRoot(Container c)
    {
        if (c == null)
            return true;
        
        Container effective = c.getContainerFor(ContainerType.DataType.fileRoot);
        if (null == effective)
            return true;

        FileRoot root = FileRootManager.get().getFileRoot(effective);
        return root.isUseDefault() || StringUtils.isEmpty(root.getPath());
    }

    @Override
    public void setIsUseDefaultRoot(Container c, boolean useDefaultRoot)
    {
        Container effective = c.getContainerFor(ContainerType.DataType.fileRoot);
        if (effective != null)
        {
            FileRoot root = FileRootManager.get().getFileRoot(effective);
            String oldValue = root.getPath();
            root.setEnabled(true);
            root.setUseDefault(useDefaultRoot);
            if (useDefaultRoot)
                root.setPath(null);
            FileRootManager.get().saveFileRoot(null, root);

            ContainerManager.ContainerPropertyChangeEvent evt = new ContainerManager.ContainerPropertyChangeEvent(
                    effective, ContainerManager.Property.WebRoot, oldValue, null);
            ContainerManager.firePropertyChangeEvent(evt);
        }
    }

    @Override
    public @NotNull java.nio.file.Path getSiteDefaultRootPath()
    {
        return getSiteDefaultRoot().toPath();
    }

    @Override
    public @NotNull File getSiteDefaultRoot()
    {
        // Site default is always on file system
        File root = AppProps.getInstance().getFileSystemRoot();

        try
        {
            if (!NetworkDrive.exists(root))
            {
                File configuredRoot = root;
                root = getDefaultRoot();
                if (configuredRoot != null && !configuredRoot.equals(root))
                {
                    String message = "The configured site-wide file root " + configuredRoot + " does not exist. Falling back to " + root;
                    if (!message.equals(_problematicFileRootMessage))
                    {
                        _problematicFileRootMessage = message;
                        _log.error(_problematicFileRootMessage);
                    }
                }
            }
            else
            {
                _problematicFileRootMessage = null;
            }

            if (!NetworkDrive.exists(root))
            {
                if (FileUtil.mkdirs(root))
                {
                    _log.info("Created site-wide file root {}", root);
                }
                else
                {
                    _log.error("Failed when attempting to create site-wide file root {}", root);
                }
            }
        }
        catch (IOException e)
        {
            throw new RuntimeException("Unable to create file root directory", e);
        }

        return root;
    }

    @Override
    public String getProblematicFileRootMessage()
    {
        return _problematicFileRootMessage;
    }

    private @NotNull File getDefaultRoot() throws IOException
    {
        File explodedPath = ModuleLoader.getInstance().getCoreModule().getExplodedPath();

        File root = explodedPath.getParentFile();
        if (root != null)
        {
            if (root.getParentFile() != null)
                root = root.getParentFile();
        }
        File defaultRoot = new File(root, "files");
        if (!NetworkDrive.exists(defaultRoot))
            FileUtil.mkdirs(defaultRoot);

        return defaultRoot;
    }

    @Override
    public void setSiteDefaultRoot(File root, User user)
    {
        if (root == null)
            throw new IllegalArgumentException("Invalid site root: specified root is null");

        if (!NetworkDrive.exists(root))
            throw new IllegalArgumentException("Invalid site root: " + root.getAbsolutePath() + " does not exist");

        File prevRoot = getSiteDefaultRoot();
        WriteableAppProps props = AppProps.getWriteableInstance();

        props.setFileSystemRoot(root.getAbsolutePath());
        props.save(user);

        FileRootManager.get().clearCache();
        ContainerManager.ContainerPropertyChangeEvent evt = new ContainerManager.ContainerPropertyChangeEvent(
                ContainerManager.getRoot(), ContainerManager.Property.SiteRoot, prevRoot, root);
        ContainerManager.firePropertyChangeEvent(evt);
    }

    @Override
    public void setWebfilesEnabled(boolean enabled, User user)
    {
        WriteableAppProps props = AppProps.getWriteableInstance();
        props.setWebfilesEnabled(enabled);
        props.save(user);
    }

    @Override
    public FileSystemAttachmentParent registerDirectory(Container c, String name, String path, boolean relative)
    {
        FileSystemAttachmentParent parent = new FileSystemAttachmentParent();
        parent.setContainer(c);
        if (null == name)
            name = path;
        parent.setName(name);
        parent.setPath(path);
        parent.setRelative(relative);
        //We do this because insert does not return new fields
        parent.setEntityid(GUID.makeGUID());

        FileSystemAttachmentParent ret = Table.insert(HttpView.currentContext().getUser(), CoreSchema.getInstance().getMappedDirectories(), parent);
        ContainerManager.ContainerPropertyChangeEvent evt = new ContainerManager.ContainerPropertyChangeEvent(
                c, ContainerManager.Property.AttachmentDirectory, null, ret);
        ContainerManager.firePropertyChangeEvent(evt);
        return ret;
    }

    @Override
    public void unregisterDirectory(Container c, String name)
    {
        FileSystemAttachmentParent parent = getRegisteredDirectory(c, name);
        // Otherwise the attachment records outlive the directory row that is their parent
        if (null != parent)
            AttachmentService.get().deleteAttachmentRecords(parent);
        SimpleFilter filter = SimpleFilter.createContainerFilter(c);
        filter.addCondition(FieldKey.fromParts("Name"), name);
        Table.delete(CoreSchema.getInstance().getMappedDirectories(), filter);
        ContainerManager.ContainerPropertyChangeEvent evt = new ContainerManager.ContainerPropertyChangeEvent(
                c, ContainerManager.Property.AttachmentDirectory, parent, null);
        ContainerManager.firePropertyChangeEvent(evt);
    }

    @Override
    public @Nullable AttachmentDirectory getMappedAttachmentDirectory(Container c, boolean createDir) throws UnsetRootDirectoryException
    {
        return getMappedAttachmentDirectory(c, ContentType.files, createDir);
    }

    @Override
    @Nullable
    public AttachmentDirectory getMappedAttachmentDirectory(Container c, ContentType contentType, boolean createDir) throws UnsetRootDirectoryException
    {
        try
        {
            if (createDir) //force create
                getMappedDirectory(c, true);
            else if (null == getMappedDirectory(c, false))
                return null;

            return new FileSystemAttachmentParent(c, contentType);
        }
        catch (IOException e)
        {
            _log.error("Cannot get mapped directory for {}", c.getPath(), e);
            return null;
        }
    }

    public java.nio.file.Path getMappedDirectory(Container c, boolean create) throws UnsetRootDirectoryException, IOException
    {
        java.nio.file.Path root = getFileRootPath(c);
        if (!FileUtil.hasCloudScheme(root))
        {
            if (null == root)
            {
                if (create)
                    throw new UnsetRootDirectoryException(c.isRoot() ? c : c.getProject());
                else
                    return null;
            }

            if (!NetworkDrive.exists(root))
            {
                if (create)
                    throw new MissingRootDirectoryException(c.isRoot() ? c : c.getProject(), root);
                else
                    return null;

            }
        }
        return root;
    }

    @Override
    public FileSystemAttachmentParent getRegisteredDirectory(Container c, String name)
    {
        SimpleFilter filter = SimpleFilter.createContainerFilter(c);
        filter.addCondition(FieldKey.fromParts("Name"), name);

        return new TableSelector(CoreSchema.getInstance().getMappedDirectories(), filter, null).getObject(FileSystemAttachmentParent.class);
    }

    @Override
    public FileSystemAttachmentParent getRegisteredDirectoryFromEntityId(Container c, String entityId)
    {
        SimpleFilter filter = SimpleFilter.createContainerFilter(c);
        filter.addCondition(FieldKey.fromParts("EntityId"), entityId);

        return new TableSelector(CoreSchema.getInstance().getMappedDirectories(), filter, null).getObject(FileSystemAttachmentParent.class);
    }

    @Override
    public @NotNull Collection<AttachmentDirectory> getRegisteredDirectories(Container c)
    {
        SimpleFilter filter = SimpleFilter.createContainerFilter(c);

        return Collections.unmodifiableCollection(new TableSelector(CoreSchema.getInstance().getMappedDirectories(), filter, null).getCollection(FileSystemAttachmentParent.class));
    }

    private class FileContentServiceContainerListener implements ContainerListener
    {
        @Override
        public void containerCreated(Container c, User user)
        {
            try
            {
                // Will create directory if it's a default dir
                getMappedDirectory(c, false);
            }
            catch (IOException ex)
            {
            /* */
            }
        }

        @Override
        public void containerDeleted(Container c, User user)
        {
            java.nio.file.Path dir = null;
            try
            {
                // don't delete the file contents if they have a project override
                if (isUseDefaultRoot(c) && !isCloudRoot(c))         // Don't do anything for cloud root here. CloudContainerListener will handle
                    dir = getMappedDirectory(c, false);

                if (null != dir)
                {
                    FileUtil.deleteDir(dir);
                }
            }
            catch (Exception e)
            {
                _log.error("containerDeleted", e);
            }

            ContainerUtil.purgeTable(CoreSchema.getInstance().getMappedDirectories(), c, null);
        }

        @Override
        public void containerMoved(Container c, Container oldParent, User user)
        {
            /* **** Cases:
                SRC                         DEST
                specific local path         same -- no work
                specific cloud path         same -- no work
                local default               local default -- move tree
                local default               cloud default -- move tree
                cloud default               local default -- move tree
                cloud default               cloud default -- if change bucket, move tree
             *************************************************************/
            if (isUseDefaultRoot(c))
            {
                java.nio.file.Path srcParent = getFileRootPath(oldParent);
                java.nio.file.Path dest = getFileRootPath(c);
                if (null != srcParent && null != dest)
                {
                    if (!FileUtil.hasCloudScheme(srcParent))
                    {
                        File src = new File(srcParent.toFile(), c.getName());
                        if (NetworkDrive.exists(src))
                        {
                            if (!FileUtil.hasCloudScheme(dest))
                            {
                                // local -> local
                                moveFileRoot(src, dest.toFile(), user, c);
                            }
                            else
                            {
                                // local -> cloud; source starts under @files
                                File filesSrc = FileUtil.appendName(src, FILES_LINK);
                                if (NetworkDrive.exists(filesSrc))
                                    moveFileRoot(filesSrc.toPath(), dest, user, c);
                                FileUtil.deleteDir(src);        // moveFileRoot will delete @files, but we need to delete its parent
                            }
                        }
                    }
                    else
                    {
                        // Get source path using moving container and parent's config (cloudRoot), because that config must be the source config
                        java.nio.file.Path src = CloudStoreService.get().getPath(c, getCloudRootName(oldParent), new Path(""));
                        if (!FileUtil.hasCloudScheme(dest))
                        {
                            // cloud -> local; destination is under @files
                            dest = dest.resolve(FILES_LINK);
                            moveFileRoot(src, dest, user, c);
                        }
                        else
                        {
                            // cloud -> cloud
                            if (!getCloudRootName(oldParent).equals(getCloudRootName(c)))
                            {
                                // Different configs
                                moveFileRoot(src, dest, user, c);
                            }
                        }
                    }
                }
            }
        }

        @Override
        public void propertyChange(PropertyChangeEvent propertyChangeEvent)
        {
            ContainerManager.ContainerPropertyChangeEvent evt = (ContainerManager.ContainerPropertyChangeEvent)propertyChangeEvent;
            Container c = evt.container;

            switch (evt.property)
            {
                case Name:          // container rename event
                {
                    String oldValue = (String) propertyChangeEvent.getOldValue();
                    String newValue = (String) propertyChangeEvent.getNewValue();

                    java.nio.file.Path location;
                    try
                    {
                        location = getMappedDirectory(c, false);
                        if (location != null && !FileUtil.hasCloudScheme(location))    // If cloud, folder name for container not dependent on Name
                        {
                            //Don't rely on container object. Seems not to point to the
                            //new location even AFTER rename. Just construct new file paths
                            File locationFile = location.toFile();
                            File parentDir = locationFile.getParentFile();
                            File oldLocation = new File(parentDir, oldValue);
                            File newLocation = new File(parentDir, newValue);
                            if (NetworkDrive.exists(newLocation))
                                moveToDeleted(newLocation);

                            if (NetworkDrive.exists(oldLocation))
                            {
                                oldLocation.renameTo(newLocation);
                                fireFileMoveEvent(oldLocation, newLocation, evt.user, evt.container);
                            }
                        }
                    }
                    catch (IOException ex)
                    {
                        _log.error(ex);
                    }

                    break;
                }
            }
        }
    }


    @Override
    public @Nullable String getFolderName(FileContentService.ContentType type)
    {
        if (type != null)
            return "@" + type.name();
        return null;
    }


    /**
     * Move the file or directory into a ".deleted" directory under the parent directory.
     * @return True if successfully moved.
     */
    private static boolean moveToDeleted(File fileToMove) throws IOException
    {
        if (!NetworkDrive.exists(fileToMove))
            return false;

        File parent = fileToMove.getParentFile();

        File deletedDir = new File(parent, ".deleted");
        if (!NetworkDrive.exists(deletedDir))
            if (!FileUtil.mkdir(deletedDir))
                return false;

        File newLocation = new File(deletedDir, fileToMove.getName());
        if (NetworkDrive.exists(newLocation))
            FileUtil.deleteDir(newLocation);

        return fileToMove.renameTo(newLocation);
    }

    static void logFileAction(java.nio.file.Path directory, String fileName, FileAction action, User user)
    {
        try (BufferedWriter fw = Files.newBufferedWriter(directory.resolve(UPLOAD_LOG), StandardOpenOption.APPEND, StandardOpenOption.CREATE))
        {
            fw.write(action.toString() + "\t" + fileName + "\t" + new Date() + "\t" + (user == null ? "(unknown)" : user.getEmail()) + "\n");
        }
        catch (Exception x)
        {
            //Just log it.
            _log.error(x);
        }
    }

    @Override
    public FilesAdminOptions getAdminOptions(Container c)
    {
        FileRoot root = FileRootManager.get().getFileRoot(c);
        String xml = null;

        if (!StringUtils.isBlank(root.getProperties()))
        {
            xml = root.getProperties();
        }
        return new FilesAdminOptions(c, xml);
    }

    @Override
    public void setAdminOptions(Container c, FilesAdminOptions options)
    {
        if (options != null)
        {
            setAdminOptions(c, options.serialize());
        }
    }

    @Override
    public void setAdminOptions(Container c, String properties)
    {
        FileRoot root = FileRootManager.get().getFileRoot(c);

        root.setProperties(properties);
        FileRootManager.get().saveFileRoot(null, root);
    }

    public static final String NAMESPACE_PREFIX = "FileProperties";
    public static final String PROPERTIES_DOMAIN = "File Properties";
    public static final String TYPE_PROPERTIES = "FileProperties";

    @Override
    public String getDomainURI(Container container)
    {
        return getDomainURI(container, getAdminOptions(container).getFileConfig());
    }

    @Override
    public String getDomainURI(Container container, FilesAdminOptions.fileConfig config)
    {
        while (config == FilesAdminOptions.fileConfig.useParent && container != container.getParent())
        {
            container = container.getParent();
            config = getAdminOptions(container).getFileConfig();
        }

        //String typeURI = "urn:lsid:" + AppProps.getInstance().getDefaultLsidAuthority() + ":List" + ".Folder-" + container.getRowId() + ":" + name;

        return new Lsid("urn:lsid:labkey.com:" + NAMESPACE_PREFIX + ".Folder-" + container.getRowId() + ':' + TYPE_PROPERTIES).toString();
    }

    @Override @Nullable
    public ExpData getDataObject(WebdavResource resource, Container c)
    {
        return getDataObject(resource, c, null, false);
    }

    @Nullable
    private static ExpData getDataObject(WebdavResource resource, Container c, User user, boolean create)
    {
        // TODO: S3: seems to only be called from Search and currently we're not searching in cloud. SaveCustomPropsAction seems unused
        if (resource != null)
        {
            File file = resource.getFile();
            if (file != null)
            {
                ExpData data = ExperimentService.get().getExpDataByURL(file, c);

                if (data == null && create)
                {
                    data = ExperimentService.get().createData(c, FileContentService.UPLOADED_FILE);
                    data.setName(file.getName());
                    data.setDataFileURI(file.toURI());
                    data.save(user);
                }
                return data;
            }
        }
        return null;
    }

    @Override
    public QueryUpdateService getFilePropsUpdateService(TableInfo tinfo, Container container)
    {
        return new FileQueryUpdateService(tinfo, container);
    }

    @Override
    public boolean isValidProjectRoot(String root)
    {
        File f = new File(root);
        return NetworkDrive.exists(f) && f.isDirectory();
    }

    @Override
    public void moveFileRoot(java.nio.file.Path prev, java.nio.file.Path dest, @Nullable User user, @Nullable Container container)
    {
        if (!FileUtil.hasCloudScheme(prev) && !FileUtil.hasCloudScheme(dest))
        {
            moveFileRoot(prev.toFile(), dest.toFile(), user, container);    // Both files; try rename
        }
        else
        {
            try
            {
                // At least one is in the cloud
                FileUtil.copyDirectory(prev, dest);
                FileUtil.deleteDir(prev);                          // TODO use more efficient delete
                fireFileMoveEvent(prev, dest, user, container);
            }
            catch (IOException e)
            {
                _log.error("error occurred moving the file root", e);
            }
        }
    }

    @Override
    public void moveFileRoot(File prev, File dest, @Nullable User user, @Nullable Container container)
    {
        try
        {
            _log.info("moving {} to {}", prev.getPath(), dest.getPath());
            boolean doRename = true;

            // Our best bet for perf is to do a rename, which doesn't require creating an actual copy.
            // If it exists, try deleting the target directory, which will only succeed if it's empty, but would
            // enable using renameTo() method. Don't delete if it's a symbolic link, since it wouldn't be recreated
            // in the same way.
            if (NetworkDrive.exists(dest) && !Files.isSymbolicLink(dest.toPath()))
                doRename = dest.delete();

            if (doRename && !prev.renameTo(dest))
            {
                _log.info("rename failed, attempting to copy");

                //listFiles can return null, which could cause a NPE
                File[] children = prev.listFiles();
                if (children != null)
                {
                    for (File file : children)
                        FileUtil.copyBranch(file, dest);
                }
                FileUtil.deleteDir(prev);
            }
            fireFileMoveEvent(prev, dest, user, container);
        }
        catch (IOException e)
        {
            _log.error("error occurred moving the file root", e);
        }
    }

    @Override
    public void fireFileCreateEvent(@NotNull File created, @Nullable User user, @Nullable Container container)
    {
        fireFileCreateEvent(created.toPath(), user, container);
    }

    @Override
    public void fireFileCreateEvent(@NotNull java.nio.file.Path created, @Nullable User user, @Nullable Container container)
    {
        java.nio.file.Path absPath = FileUtil.getAbsoluteCaseSensitivePath(container, created);
        for (FileListener fileListener : _fileListeners)
        {
            fileListener.fileCreated(absPath, user, container);
        }
    }

    @Override
    public void fireFileReplacedEvent(@NotNull java.nio.file.Path replaced, @Nullable User user, @Nullable Container container)
    {
        java.nio.file.Path absPath = FileUtil.getAbsoluteCaseSensitivePath(container, replaced);
        for (FileListener fileListener : _fileListeners)
        {
            fileListener.fileReplaced(absPath, user, container);
        }
    }

    @Override
    public void fireFileDeletedEvent(@NotNull java.nio.file.Path deleted, @Nullable User user, @Nullable Container container)
    {
        java.nio.file.Path absPath = FileUtil.getAbsoluteCaseSensitivePath(container, deleted);
        for (FileListener fileListener : _fileListeners)
        {
            fileListener.fileDeleted(absPath, user, container);
        }
    }

    @Override
    public int fireFileMoveEvent(@NotNull File src, @NotNull File dest, @Nullable User user, @Nullable Container container)
    {
        return fireFileMoveEvent(src.toPath(), dest.toPath(), user, container);
    }

    @Override
    public int fireFileMoveEvent(@NotNull java.nio.file.Path src, @NotNull java.nio.file.Path dest, @Nullable User user, @Nullable Container container)
    {
        return fireFileMoveEvent(src, dest, user, container, null);
    }

    @Override
    public int fireFileMoveEvent(@NotNull java.nio.file.Path src, @NotNull java.nio.file.Path dest, @Nullable User user, @Nullable Container sourceContainer, @Nullable Container targetContainer)
    {
        // Make sure that we've got the best representation of the file that we can
        java.nio.file.Path absSrc = FileUtil.getAbsoluteCaseSensitivePath(sourceContainer, src);
        java.nio.file.Path absDest = FileUtil.getAbsoluteCaseSensitivePath(targetContainer != null ? targetContainer : sourceContainer, dest);
        int result = 0;
        for (FileListener fileListener : _fileListeners)
        {
            result += fileListener.fileMoved(absSrc, absDest, user, sourceContainer, targetContainer);
        }
        return result;
    }

    @Override
    public void addFileListener(FileListener listener)
    {
        _fileListeners.add(listener);
    }

    @Override
    public Map<String, Collection<File>> listFiles(@NotNull Container container)
    {
        Map<String, Collection<File>> files = new LinkedHashMap<>();
        for (FileListener fileListener : _fileListeners)
        {
            files.put(fileListener.getSourceName(), new HashSet<>(fileListener.listFiles(container)));
        }
        return files;
    }

    @Override
    public SQLFragment listSampleFilesQuery(@NotNull User currentUser)
    {
        SQLFragment frag = new SQLFragment();
        SQLFragment.SqlSeparator union = SQLFragment.sep("", "UNION\n");
        boolean empty = true;
        frag.unsafeAppend("(");

        for (FileListener fileListener : _fileListeners)
        {
            SQLFragment subselect = fileListener.listSampleFilesQuery();
            if (subselect != null && !subselect.isEmpty())
            {
                frag.append(union.next());
                frag.append(subselect);
                empty = false;
            }
        }
        frag.unsafeAppend(")");
        return empty ? new SQLFragment() : frag;
    }

    @Override
    public SQLFragment listFilesQuery(@NotNull User currentUser)
    {
        SQLFragment frag = new SQLFragment();
        if (currentUser == null || !currentUser.hasSiteAdminPermission())
        {
            frag.unsafeAppend("SELECT\n");
            frag.unsafeAppend("  CAST(NULL AS VARCHAR) AS Container,\n");
            frag.unsafeAppend("  NULL AS Created,\n");
            frag.unsafeAppend("  NULL AS CreatedBy,\n");
            frag.unsafeAppend("  NULL AS Modified,\n");
            frag.unsafeAppend("  NULL AS ModifiedBy,\n");
            frag.unsafeAppend("  NULL AS FilePath,\n");
            frag.unsafeAppend("  NULL AS SourceKey,\n");
            frag.unsafeAppend("  NULL AS SourceName\n");
            frag.unsafeAppend("WHERE 1 = 0");
        }
        else
        {
            SQLFragment.SqlSeparator union = SQLFragment.sep("", "UNION\n");
            frag.unsafeAppend("(");
            for (FileListener fileListener : _fileListeners)
            {
                SQLFragment subselect = fileListener.listFilesQuery();
                if (subselect != null)
                {
                    frag.append(union.next());
                    frag.append(subselect);
                }
            }
            frag.unsafeAppend(")");
        }
        return frag;
    }

    @Override
    public void setFileRootSetViaStartupProperty(boolean fileRootSetViaStartupProperty)
    {
        _fileRootSetViaStartupProperty = fileRootSetViaStartupProperty;
    }

    @Override
    public boolean isFileRootSetViaStartupProperty()
    {
        return _fileRootSetViaStartupProperty;
    }

    public ContainerListener getContainerListener()
    {
        return _containerListener;
    }

    public Set<Map<String, Object>> getNodes(boolean isShowOverridesOnly, @Nullable String browseUrl, Container c)
    {
        Set<Map<String, Object>> children = new LinkedHashSet<>();

        try {
            java.nio.file.Path assayFilesRoot = getFileRootPath(c, ContentType.assayfiles);
            if (NetworkDrive.exists(assayFilesRoot))
            {
                Map<String, Object> node = createFileSetNode(c, ASSAY_FILES, assayFilesRoot);
                node.put("default", false);
                node.put("webdavURL", FilesWebPart.getRootPath(c, ASSAY_FILES).toString());
                children.add(node);
            }

            AttachmentDirectory root = getMappedAttachmentDirectory(c, false);
            if (root != null)
            {
                boolean isDefault = isUseDefaultRoot(c);
                if (!isDefault || !isShowOverridesOnly)
                {
                    ActionURL config = PageFlowUtil.urlProvider(AdminUrls.class).getProjectSettingsFileURL(c);
                    Map<String, Object> node = createFileSetNode(c, FILES_LINK, root.getFileSystemDirectoryPath());
                    node.put("default", isUseDefaultRoot(c));
                    node.put("configureURL", config.getEncodedLocalURIString());
                    node.put("browseURL", browseUrl);
                    node.put("webdavURL", FilesWebPart.getRootPath(c, FILES_LINK).toString());

                    children.add(node);
                }
            }

            for (AttachmentDirectory fileSet : getRegisteredDirectories(c))
            {
                ActionURL config = new ActionURL(FileContentController.ShowAdminAction.class, c);
                Map<String, Object> node =  createFileSetNode(c, fileSet.getName(), fileSet.getFileSystemDirectoryPath());
                node.put("configureURL", config.getEncodedLocalURIString());
                node.put("browseURL", browseUrl);
                node.put("webdavURL", FilesWebPart.getRootPath(c, FILE_SETS_LINK, fileSet.getName()).toString());
                node.put("rootType", "fileset");

                children.add(node);
            }

            PipeRoot pipeRoot = PipelineService.get().findPipelineRoot(c);
            if (pipeRoot != null)
            {
                boolean isDefault = PipelineService.get().hasSiteDefaultRoot(c);
                if (!isDefault || !isShowOverridesOnly)
                {
                    ActionURL config = PageFlowUtil.urlProvider(PipelineUrls.class).urlSetup(c);
                    ActionURL pipelineBrowse = PageFlowUtil.urlProvider(PipelineUrls.class).urlBrowse(c, null);
                    Map<String, Object> node = createFileSetNode(c, PIPELINE_LINK, pipeRoot.getRootNioPath());
                    node.put("default", isDefault );
                    node.put("configureURL", config.getEncodedLocalURIString());
                    node.put("browseURL", pipelineBrowse.getEncodedLocalURIString());
                    node.put("webdavURL", FilesWebPart.getRootPath(c, PIPELINE_LINK).toString());

                    children.add(node);
                }
            }
        }
        catch (UnsetRootDirectoryException ignored) {}
        return children;
    }

    protected Map<String, Object> createFileSetNode(Container container, String name, java.nio.file.Path dir)
    {
        Map<String, Object> node = new HashMap<>();
        if (dir != null)
        {
            node.put("name", name);
            node.put("path", FileUtil.getAbsolutePath(container, dir));
            node.put("leaf", true);
        }
        return node;
    }

    public String getAbsolutePathFromDataFileUrl(String dataFileUrl, Container container)
    {
        return FileUtil.getAbsolutePath(container, FileUtil.createUri(dataFileUrl));
    }

    @Nullable
    @Override
    public URI getWebDavUrl(@NotNull FileLike path, @NotNull Container container, @NotNull PathType type)
    {
        return getWebDavUrl(path.toNioPathForRead(), container, type);
    }

    @Nullable
    @Override
    public URI getWebDavUrl(@NotNull java.nio.file.Path path, @NotNull Container container, @NotNull PathType type)
    {
        PipeRoot root = PipelineService.get().getPipelineRootSetting(container);
        java.nio.file.Path assayFilesPath = getFileRootPath(container, ContentType.assayfiles);
        path = path.toAbsolutePath();
        String relPath = null;
        URI rootWebDavUrl = null;

        try
        {
            // currently, only report if the file is under the parent container
            if (root != null && root.isUnderRoot(path))
            {
                relPath = root.relativePath(path);
                rootWebDavUrl = root.getWebdavURL();
            }
            else if (assayFilesPath != null && URIUtil.isDescendant(assayFilesPath.toUri(), path.toUri()))
            {
                relPath = assayFilesPath.relativize(path).toString();
                rootWebDavUrl = FilesWebPart.getRootPath(container, ASSAY_FILES);
            }

            if (relPath != null)
            {
                relPath = Path.parse(FilenameUtils.separatorsToUnix(relPath)).encode();

                return switch (type)
                {
                    case folderRelative -> new URI(relPath);
                    case serverRelative -> new URI(rootWebDavUrl + (rootWebDavUrl.getPath().endsWith("/") ? "" : "/") + relPath);
                    case full -> new URI(AppProps.getInstance().getBaseServerUrl() + rootWebDavUrl + (rootWebDavUrl.getPath().endsWith("/") ? "" : "/") + relPath);
                };
            }
        }
        catch (InvalidPathException | URISyntaxException e)
        {
            _log.error("Invalid WebDav URL from: {}", path, e);
        }

        return null;
    }

    @Override
    public String getDataFileRelativeFileRootPath(@NotNull String dataFileUrl, Container container)
    {
        Set<Map<String, Object>> children = getNodes(false, null, container);
        String filesRoot = null; // the path for @files
        for (Map<String, Object> child : children)
        {
            String rootName = (String) child.get("name");
            String rootPath = (String) child.get("path");

            // skip default @pipeline, which is the same as @files
            if (PIPELINE_LINK.equals(rootName))
            {
                 if((boolean) child.get("default") || rootPath.equals(filesRoot))
                     continue;
            }

            if (FILES_LINK.equals(rootName))
                filesRoot = rootPath;

            String absoluteFilePath = getAbsolutePathFromDataFileUrl(dataFileUrl, container);
            if (Strings.CS.startsWith(absoluteFilePath, rootPath))
            {
                String offset = absoluteFilePath.replace(rootPath, "").replace("\\", "/");
                int lastSlash = offset.lastIndexOf("/");
                if (lastSlash <= 0)
                    return "/";
                else
                    return offset.substring(0, lastSlash);
            }
        }
        return null;
    }

    @Override
    public void ensureFileData(@NotNull ExpDataTable table)
    {
        if (table.getUserSchema() == null)
            throw new IllegalArgumentException("getUserSchema() returned null from " + table);

        Container container = table.getUserSchema().getContainer();

        synchronized (_fileDataUpToDateCache)
        {
            if (_fileDataUpToDateCache.get(container) != null) // already synced in the past 5 minutes, skip
                return;

            _fileDataUpToDateCache.put(container, true);
        }

        ensureFileDataUnsynchronized(table);
    }

    // N.B. Use the synchronized method above. This is exposed only because of the need to use it in for data repair (e.g., in an upgrade script).
    private void ensureFileDataUnsynchronized(@NotNull ExpDataTable table)
    {
        if (table.getUserSchema() == null)
            throw new IllegalArgumentException("getUserSchema() returned null from " + table);

        Container container = table.getUserSchema().getContainer();
        // The current user may not have insert permission, and they didn't necessarily upload the files anyway
        User user = User.getAdminServiceUser();
        QueryUpdateService qus = table.getUpdateService();
        if (qus == null)
        {
            throw new IllegalArgumentException("getUpdateServer() returned null from " + table);
        }
        Set<String> existingDataFileUrls = getDataFileUrls(container);
        Collection<AttachmentDirectory> filesets = getRegisteredDirectories(container);
        Set<Map<String, Object>> children = getNodes(false, null, container);
        String filesRoot = null; // the path for @files
        for (Map<String, Object> child : children)
        {
            String rootName = (String) child.get("name");
            String rootPathVal = (String) child.get("path");

            // skip default @pipeline, which is the same as @files
            if (PIPELINE_LINK.equals(rootName))
            {
                if((boolean) child.get("default") || rootPathVal.equals(filesRoot))
                    continue;
            }

            if (FILES_LINK.equals(rootName))
                filesRoot = rootPathVal;

            String rootDavUrl = (String) child.get("webdavURL");

            WebdavResource resource = getResource(rootDavUrl);
            if (resource == null)
                continue;

            List<Map<String, Object>> rows = new ArrayList<>();
            BatchValidationException errors = new BatchValidationException();
            File file = resource.getFile();

            if (file == null)
            {
                String rootType = (String) child.get("rootType");
                if ("fileset".equals(rootType))
                {
                    for (AttachmentDirectory fileset : filesets)
                    {
                        if (fileset.getName().equals(rootName))
                        {
                            file = fileset.getFileSystemDirectory();
                            break;
                        }
                    }
                }
            }

            if (file == null)
                continue;

            try (var ignore = SpringActionController.ignoreSqlUpdates())
            {
                java.nio.file.Path rootPath = file.toPath();

                try (Stream<java.nio.file.Path> pathStream = Files.walk(rootPath, 100)) // prevent symlink loop
                {
                    pathStream
                            .filter(path -> !Files.isSymbolicLink(path) && path.compareTo(rootPath) != 0) // exclude symlink & root
                            .forEach(path -> {
                                if (!containsUrlOrVariation(existingDataFileUrls, path))
                                {
                                    String url = path.toUri().toString();
                                    rows.add(new CaseInsensitiveHashMap<>(Collections.singletonMap("DataFileUrl", url)));
                                    existingDataFileUrls.add(url); // roots can overlap, e.g. a fileset under @files
                                }
                            });
                }
                _log.debug("Inserting {} rows into {}", rows.size(), table);
                qus.insertRows(user, container, rows, errors, null, null);
            }
            catch (Exception e)
            {
                _log.error("Error listing content of directory: {}", file.getAbsolutePath(), e);
            }
        }
    }


    @Override
    public void addZiploaderPattern(DirectoryPattern directoryPattern)
    {
       _ziploaderPattern.add(directoryPattern);
    }

    @Override
    public List<DirectoryPattern> getZiploaderPatterns(Container container)
    {
        List<DirectoryPattern> registeredPatterns = new ArrayList<>();
        for(Module module : container.getActiveModules())
        {
            _ziploaderPattern.forEach(p -> {
                if(p.getModule().getName().equalsIgnoreCase(module.getName()))
                    registeredPatterns.add(p);
            });
        }
        return registeredPatterns;
    }

    // Probed up to four times per file in a full walk of the file root, so a List here is O(files x rows)
    public Set<String> getDataFileUrls(Container container)
    {
        SimpleFilter filter = SimpleFilter.createContainerFilter(container);
        filter.addCondition(FieldKey.fromParts("DataFileUrl"), null, CompareType.NONBLANK);
        Set<String> urls = new HashSet<>();
        new TableSelector(ExperimentService.get().getTinfoData(), Collections.singleton("DataFileUrl"), filter, null).forEach(String.class, urls::add);
        return urls;
    }

    public Path getPath(String uri)
    {
        Path path = Path.decode(uri);

        if (!path.startsWith(WebdavService.getPath()) && path.contains(WebdavService.getPath().getName()))
        {
            String newPath = path.toString();
            int idx = newPath.indexOf(WebdavService.getPath().toString());

            if (idx != -1)
            {
                newPath = newPath.substring(idx);
                path = Path.parse(newPath);
            }
        }
        return path;
    }

    @Nullable
    public WebdavResource getResource(String uri)
    {
        Path path = getPath(uri);
        return WebdavService.get().getResolver().lookup(path);
    }

    public static void throwIfPathNotFile(java.nio.file.Path path, Container container)
    {
        if (null == path)
        {
            throw new RuntimeException("No path to evaluate in " + container.getPath());
        }
        if (FileUtil.hasCloudScheme(path))
        {
            throw new RuntimeException("Cannot get File object from Cloud File Root in " + container.getPath());
        }
    }

    private boolean containsUrlOrVariation(Set<String> existingUrls, java.nio.file.Path path)
    {
        String url = path.toUri().toString();
        if (existingUrls.contains(url))
            return true;

        boolean urlHasTrailingSlash = (Files.isDirectory(path) && (url.endsWith("/") || url.endsWith(File.pathSeparator)));
        if (urlHasTrailingSlash && existingUrls.contains(url.substring(0, url.length() - 1)))
            return true;

        if (!FileUtil.hasCloudScheme(path))
        {
            File file = path.toFile();
            String legacyUrl = file.toURI().toString();
            if (existingUrls.contains(legacyUrl))      // Legacy URI format (file:/users/...)
                return true;

            return existingUrls.contains(file.getPath());
        }
        return false;
    }

    @Override
    public File getMoveTargetFile(String absoluteFilePath, @NotNull Container sourceContainer, @NotNull Container targetContainer)
    {
        if (absoluteFilePath == null)
            return null;

        File file = new File(absoluteFilePath);
        if (!NetworkDrive.exists(file))
        {
            _log.warn("File '{}' not found and cannot be moved", absoluteFilePath);
            return null;
        }

        File sourceFileRoot = getFileRoot(sourceContainer);
        if (sourceFileRoot == null)
            return null;

        String sourceRootPath = sourceFileRoot.getAbsolutePath();
        if (!absoluteFilePath.startsWith(sourceRootPath))
        {
            _log.warn("File '{}' not currently located in source folder '{}'. Not moving.", absoluteFilePath, sourceRootPath);
            return null;
        }
        File targetFileRoot = getFileRoot(targetContainer);
        if (targetFileRoot == null)
            return null;

        String targetPath = absoluteFilePath.replace(sourceRootPath, targetFileRoot.getAbsolutePath());
        File targetFile = new File(targetPath);
        return FileUtil.findUniqueFileName(file.getName(), targetFile.getParentFile());
    }

    @Override
    public void addDynamicWarnings(@NotNull Warnings warnings, @Nullable ViewContext context, boolean showAllWarnings)
    {
        if (_problematicFileRootMessage != null && context != null && ContainerManager.getRoot().hasPermission(context.getUser(), AdminOperationsPermission.class))
        {
            warnings.add(DOM.createHtmlFragment(_problematicFileRootMessage, " ", DOM.A(at(href, PageFlowUtil.urlProvider(AdminUrls.class).getFilesSiteSettingsURL()), "Configure File System Access")));
        }
        else if (showAllWarnings)
        {
            try
            {
                warnings.add(HtmlString.of("Configured site-wide file root " + getDefaultRoot() + " does not exist. Falling back to " + getDefaultRoot()));
            }
            catch (IOException ignored) {}
        }
    }

    // Cache with short-lived entries so that exp.files can perform reasonably
    private static final Cache<Container, Boolean> _fileDataUpToDateCache = CacheManager.getCache(Container.class, CacheManager.UNLIMITED, 5 * CacheManager.MINUTE, "Files");

    @TestWhen(TestWhen.When.BVT)
    public static class TestCase extends AssertionError
    {
        private static final String TRICKY_CHARACTERS_FOR_PROJECT_NAMES = "\u2603~!@$&()_+{}-=[],.#\u00E4\u00F6\u00FC";

        private static final String PROJECT1 = "FileRootTestProject1" + TRICKY_CHARACTERS_FOR_PROJECT_NAMES;
        private static final String PROJECT1_SUBFOLDER1 = "Subfolder1";
        private static final String PROJECT1_SUBFOLDER2 = "Subfolder2" + TRICKY_CHARACTERS_FOR_PROJECT_NAMES;
        private static final String PROJECT1_SUBSUBFOLDER = "SubSubfolder";
        private static final String PROJECT1_SUBSUBFOLDER_SIBLING = "SubSubfolderSibling";
        private static final String PROJECT2 = "FileRootTestProject2";

        private static final String FILE_ROOT_SUFFIX = "_FileRootTest";
        private static final String TXT_FILE = "FileContentTestFile.txt";

        private Map<Container, File> _expectedPaths;

        @Test
        public void fileRootsTest()
        {
            //pre-clean
            cleanup();

            _expectedPaths = new HashMap<>();

            FileContentService svc = FileContentService.get();
            Assert.assertNotNull(svc);

            Container project1 = ContainerManager.createContainer(ContainerManager.getRoot(), PROJECT1, TestContext.get().getUser());
            _expectedPaths.put(project1, null);

            Container project2 = ContainerManager.createContainer(ContainerManager.getRoot(), PROJECT2, TestContext.get().getUser());
            _expectedPaths.put(project2, null);

            Container subfolder1 = ContainerManager.createContainer(project1, PROJECT1_SUBFOLDER1, TestContext.get().getUser());
            _expectedPaths.put(subfolder1, null);

            Container subfolder2 = ContainerManager.createContainer(project1, PROJECT1_SUBFOLDER2, TestContext.get().getUser());
            _expectedPaths.put(subfolder2, null);

            Container subsubfolder = ContainerManager.createContainer(subfolder1, PROJECT1_SUBSUBFOLDER, TestContext.get().getUser());
            _expectedPaths.put(subsubfolder, null);

            //set custom root on project, then expect children to inherit
            File testRoot = getTestRoot();

            svc.setFileRoot(project1, testRoot);
            _expectedPaths.put(project1, testRoot);

            //the subfolder should inherit from the parent
            _expectedPaths.put(subfolder1, new File(testRoot, subfolder1.getName()));
            assertPathsEqual("Incorrect values returned by getDefaultRoot", _expectedPaths.get(subfolder1), svc.getDefaultRoot(subfolder1, false));
            assertPathsEqual("Subfolder1 has incorrect root", _expectedPaths.get(subfolder1), svc.getFileRoot(subfolder1));

            _expectedPaths.put(subfolder2, new File(testRoot, subfolder2.getName()));
            assertPathsEqual("Incorrect values returned by getDefaultRoot", _expectedPaths.get(subfolder2), svc.getDefaultRoot(subfolder2, false));
            assertPathsEqual("Subfolder2 has incorrect root", _expectedPaths.get(subfolder2), svc.getFileRoot(subfolder2));

            _expectedPaths.put(subsubfolder, new File(_expectedPaths.get(subfolder1), subsubfolder.getName()));
            assertPathsEqual("Incorrect values returned by getDefaultRoot", _expectedPaths.get(subsubfolder), svc.getDefaultRoot(subsubfolder, false));
            assertPathsEqual("SubSubfolder has incorrect root", _expectedPaths.get(subsubfolder), svc.getFileRoot(subsubfolder));

            //override root on 1st child, expect children of that folder to inherit
            _expectedPaths.put(subfolder1, new File(testRoot, "CustomSubfolder"));
            _expectedPaths.get(subfolder1).mkdirs();
            svc.setFileRoot(subfolder1, _expectedPaths.get(subfolder1));
            assertPathsEqual("SubSubfolder has incorrect root", new File(_expectedPaths.get(subfolder1), subsubfolder.getName()), svc.getFileRoot(subsubfolder));

            //reset project, we assume overridden child roots to remain the same
            svc.setFileRoot(project1, null);
            assertPathsEqual("Subfolder1 has incorrect root", _expectedPaths.get(subfolder1), svc.getFileRoot(subfolder1));
            assertPathsEqual("SubSubfolder has incorrect root", new File(_expectedPaths.get(subfolder1), subsubfolder.getName()), svc.getFileRoot(subsubfolder));

        }

        @Test
        public void testContainerForFilePath()
        {
            //pre-clean
            cleanup();

            FileContentService svc = FileContentService.get();
            Assert.assertNotNull(svc);

            Container project1 = ContainerManager.createContainer(ContainerManager.getRoot(), PROJECT1, TestContext.get().getUser());
            Container subfolder1 = ContainerManager.createContainer(project1, PROJECT1_SUBFOLDER1, TestContext.get().getUser());
            Container project2 = ContainerManager.createContainer(ContainerManager.getRoot(), PROJECT2, TestContext.get().getUser());

            java.nio.file.Path project2File = svc.getFileRootPath(project2, ContentType.files).resolve(TXT_FILE);
            Assert.assertEquals("Default root path", project2, svc.getContainerForFilePath(project2File));

            File testRoot = getTestRoot();
            svc.setFileRoot(project1, testRoot);

            java.nio.file.Path subfolderFile = svc.getFileRootPath(subfolder1, ContentType.files).resolve(TXT_FILE);
            Assert.assertEquals("Inherited custom root path", subfolder1, svc.getContainerForFilePath(subfolderFile));
            Assert.assertEquals("Custom root path", project1, svc.getContainerForFilePath(testRoot.toPath().resolve("unmatched").resolve(TXT_FILE)));

            java.nio.file.Path unmanaged = svc.getSiteDefaultRoot().toPath().resolve(FILE_ROOT_SUFFIX + "Unmanaged").resolve(TXT_FILE);
            Assert.assertNull("Unmanaged path", svc.getContainerForFilePath(unmanaged));

            File subfolderRoot = new File(testRoot, "CustomSubfolder");
            subfolderRoot.mkdirs();
            svc.setFileRoot(subfolder1, subfolderRoot);

            java.nio.file.Path movedSubfolderFile = svc.getFileRootPath(subfolder1, ContentType.files).resolve(TXT_FILE);
            Assert.assertEquals("Moved custom root path", subfolder1, svc.getContainerForFilePath(movedSubfolderFile));
            Assert.assertNull("Stale default root path", svc.getContainerForFilePath(subfolderFile));
        }

        private void assertPathsEqual(String msg, File expected, File actual)
        {
            String expectedPath = FileUtil.getAbsoluteCaseSensitiveFile(expected).getPath();
            String actualPath = FileUtil.getAbsoluteCaseSensitiveFile(actual).getPath();
            Assert.assertEquals(msg, expectedPath, actualPath);
        }

        private File getTestRoot()
        {
            FileContentService svc = FileContentService.get();
            File siteRoot = svc.getSiteDefaultRoot();
            File testRoot = new File(siteRoot, FILE_ROOT_SUFFIX);
            testRoot.mkdirs();
            Assert.assertTrue("Unable to create test file root", NetworkDrive.exists(testRoot));

            return testRoot;
        }

        @Test
        //when we move a folder, we expect child files to follow, and expect
        // any file paths stored in the DB to also get updated
        public void testFolderMove() throws Exception
        {
            //pre-clean
            cleanup();

            _expectedPaths = new HashMap<>();

            FileContentService svc = FileContentService.get();
            Assert.assertNotNull(svc);

            Container project1 = ContainerManager.createContainer(ContainerManager.getRoot(), PROJECT1, TestContext.get().getUser());
            _expectedPaths.put(project1, null);

            Container project2 = ContainerManager.createContainer(ContainerManager.getRoot(), PROJECT2, TestContext.get().getUser());
            _expectedPaths.put(project2, null);

            Container subfolder1 = ContainerManager.createContainer(project1, PROJECT1_SUBFOLDER1, TestContext.get().getUser());
            _expectedPaths.put(subfolder1, null);

            Container subfolder2 = ContainerManager.createContainer(project1, PROJECT1_SUBFOLDER2, TestContext.get().getUser());
            _expectedPaths.put(subfolder2, null);

            Container subsubfolder = ContainerManager.createContainer(subfolder1, PROJECT1_SUBSUBFOLDER, TestContext.get().getUser());
            Container subsubfolderSibling = ContainerManager.createContainer(subfolder1, PROJECT1_SUBSUBFOLDER_SIBLING, TestContext.get().getUser());
            _expectedPaths.put(subsubfolder, null);

            //create a test file that we will follow
            File fileRoot = svc.getFileRoot(subsubfolder, ContentType.files);
            fileRoot.mkdirs();

            File childFile = new File(fileRoot, TXT_FILE);
            childFile.createNewFile();

            ExpData data = ExperimentService.get().createData(subsubfolder, UPLOADED_FILE);
            data.setDataFileURI(childFile.toPath().toUri());
            data.save(TestContext.get().getUser());

            ExpProtocol protocol = ExperimentService.get().createExpProtocol(subsubfolder, ExpProtocol.ApplicationType.ProtocolApplication, "DummyProtocol");
            protocol = ExperimentService.get().insertSimpleProtocol(protocol, TestContext.get().getUser());

            ExpRun expRun = ExperimentService.get().createExperimentRun(subsubfolder, "DummyRun");
            expRun.setProtocol(protocol);
            expRun.setFilePathRootPath(childFile.getParentFile().toPath());

            ViewBackgroundInfo info = new ViewBackgroundInfo(subsubfolder, TestContext.get().getUser(), null);
            ExpRun run = ExperimentService.get().saveSimpleExperimentRun(
                    expRun,
                    Collections.emptyMap(),
                    Collections.singletonMap(data, "Data"),
                    Collections.emptyMap(),
                    Collections.emptyMap(),
                    Collections.emptyMap(),
                    info,
                    _log,
                    false);

            Assert.assertTrue("File not found: " + childFile.getPath(), NetworkDrive.exists(childFile));
            ContainerManager.move(subsubfolder, subfolder2, TestContext.get().getUser());
            Container movedSubfolder = ContainerManager.getChild(subfolder2, subsubfolder.getName());

            _expectedPaths.put(movedSubfolder, new File(svc.getFileRoot(subfolder2), movedSubfolder.getName()));
            assertPathsEqual("Incorrect values returned by getDefaultRoot", _expectedPaths.get(movedSubfolder), svc.getDefaultRoot(movedSubfolder, false));
            assertPathsEqual("SubSubfolder has incorrect root", _expectedPaths.get(movedSubfolder), svc.getFileRoot(movedSubfolder));

            File expectedFile = new File(svc.getFileRoot(movedSubfolder, ContentType.files), TXT_FILE);
            Assert.assertTrue("File was not moved, expected: " + expectedFile.getPath(), NetworkDrive.exists(expectedFile));

            ExpData movedData = ExperimentService.get().getExpData(data.getRowId());
            Assert.assertNotNull(movedData);

            // Reload the run after it's path has hopefully been updated
            expRun = ExperimentService.get().getExpRun(expRun.getRowId());

            assertPathsEqual("Incorrect data file path", expectedFile, FileUtil.stringToPath(movedSubfolder, movedData.getDataFileUrl()).toFile());
            assertPathsEqual("Incorrect run root path", expectedFile.getParentFile(), expRun.getFilePathRoot());

            // Issue 38206 - file paths get mangled with multiple folder moves
            ContainerManager.move(subsubfolderSibling, subfolder2, TestContext.get().getUser());

            // Reload the run after it's path has hopefully NOT been updated
            expRun = ExperimentService.get().getExpRun(expRun.getRowId());
            assertPathsEqual("Incorrect run root path", expectedFile.getParentFile(), expRun.getFilePathRoot());
        }

        @Test
        public void testWorkbooksAndTabs()
        {
            //pre-clean
            cleanup();

            FileContentService svc = FileContentService.get();
            Assert.assertNotNull(svc);

            Container project1 = ContainerManager.createContainer(ContainerManager.getRoot(), PROJECT1, TestContext.get().getUser());

            Container workbook = ContainerManager.createContainer(project1, null, null, null, WorkbookContainerType.NAME, TestContext.get().getUser());
            File expectedWorkbookRoot = new File(svc.getFileRoot(project1), workbook.getName());
            assertPathsEqual("Workbook has incorrect file root", expectedWorkbookRoot, svc.getFileRoot(workbook));

            Container tab = ContainerManager.createContainer(project1, "tab", null, null, TabContainerType.NAME, TestContext.get().getUser());
            File expectedTabRoot = new File(svc.getFileRoot(project1), tab.getName());
            assertPathsEqual("Folder tab has incorrect file root", expectedTabRoot, svc.getFileRoot(tab));
        }

        /**
         * Test that the Site Settings can be configured from startup properties
         */
        @Test
        public void testStartupPropertiesForSiteRootSettings() throws IOException
        {
            // save the original Site Root File settings so that we can restore them when this test is done
            File originalSiteRootFile = FileContentService.get().getSiteDefaultRoot();

            // create the new site root file to test with as a child of the current site root file so that we know it is in a dir that exist
            String originalSiteRootFilePath = originalSiteRootFile.getAbsolutePath();
            File testSiteRootFile = new File(originalSiteRootFilePath, "testSiteRootFile");
            testSiteRootFile.createNewFile();

            ModuleLoader.getInstance().handleStartupProperties(new RandomSiteSettingsPropertyHandler(){
                @Override
                public @NotNull Collection<StartupPropertyEntry> getStartupPropertyEntries()
                {
                    return List.of(new StartupPropertyEntry("siteFileRoot", testSiteRootFile.getAbsolutePath(), "startup", SCOPE_SITE_SETTINGS));
                }

                @Override
                public boolean performChecks()
                {
                    return false;
                }
            });

            // now check that the expected changes occurred to the Site Root File settings on the server
            File newSiteRootFile = FileContentService.get().getSiteDefaultRoot();
            Assert.assertEquals("The expected change in Site Root File was not found", testSiteRootFile.getAbsolutePath(), newSiteRootFile.getAbsolutePath());

            // restore the Site Root File server settings to how they were originally
            FileContentService.get().setSiteDefaultRoot(originalSiteRootFile, null);
            testSiteRootFile.delete();
        }

        @After
        public void cleanup()
        {
            FileContentService svc = FileContentService.get();
            Assert.assertNotNull(svc);

            deleteContainerAndFiles(svc, ContainerManager.getForPath(PROJECT1));
            deleteContainerAndFiles(svc, ContainerManager.getForPath(PROJECT2));

            File testRoot = getTestRoot();
            if (NetworkDrive.exists(testRoot))
            {
                FileUtil.deleteDir(testRoot);
            }
        }

        private void deleteContainerAndFiles(FileContentService svc, @Nullable Container c)
        {
            if (c != null)
            {
                ContainerManager.deleteAll(c, TestContext.get().getUser());

                File file1 = svc.getFileRoot(c);
                if (NetworkDrive.exists(file1))
                {
                    FileUtil.deleteDir(file1);
                }
            }
        }
    }
}
