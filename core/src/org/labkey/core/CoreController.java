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

package org.labkey.core;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.apache.commons.beanutils.ConversionException;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Logger;
import org.apache.xmlbeans.XmlObject;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.action.ApiResponse;
import org.labkey.api.action.ApiSimpleResponse;
import org.labkey.api.action.ApiUsageException;
import org.labkey.api.action.ExportAction;
import org.labkey.api.action.MutatingApiAction;
import org.labkey.api.action.ReadOnlyApiAction;
import org.labkey.api.action.ReturnUrlForm;
import org.labkey.api.action.SimpleApiJsonForm;
import org.labkey.api.action.SimpleRedirectAction;
import org.labkey.api.action.SimpleViewAction;
import org.labkey.api.action.SpringActionController;
import org.labkey.api.admin.AbstractFolderContext.ExportType;
import org.labkey.api.admin.AdminUrls;
import org.labkey.api.admin.CoreUrls;
import org.labkey.api.admin.FolderImportContext;
import org.labkey.api.admin.FolderImporter;
import org.labkey.api.admin.FolderSerializationRegistry;
import org.labkey.api.admin.FolderWriter;
import org.labkey.api.assay.AssayQCService;
import org.labkey.api.attachments.Attachment;
import org.labkey.api.attachments.AttachmentCache;
import org.labkey.api.attachments.AttachmentParent;
import org.labkey.api.attachments.AttachmentService;
import org.labkey.api.attachments.LookAndFeelResourceAttachmentParent;
import org.labkey.api.data.CacheableWriter;
import org.labkey.api.data.ColumnInfo;
import org.labkey.api.data.CompareType;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.ContainerType;
import org.labkey.api.data.ContainerTypeRegistry;
import org.labkey.api.data.CoreSchema;
import org.labkey.api.data.DataRegionSelection;
import org.labkey.api.data.DbScope;
import org.labkey.api.data.NormalContainerType;
import org.labkey.api.data.PropertyManager;
import org.labkey.api.data.Results;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TableSelector;
import org.labkey.api.data.WorkbookContainerType;
import org.labkey.api.exp.Identifiable;
import org.labkey.api.exp.LsidManager;
import org.labkey.api.exp.ObjectProperty;
import org.labkey.api.exp.OntologyManager;
import org.labkey.api.exp.OntologyObject;
import org.labkey.api.exp.PropertyDescriptor;
import org.labkey.api.exp.PropertyType;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.files.FileContentService;
import org.labkey.api.mcp.ChatHistoryService;
import org.labkey.api.mcp.McpService;
import org.labkey.api.module.AllowedDuringUpgrade;
import org.labkey.api.module.FolderType;
import org.labkey.api.module.FolderTypeManager;
import org.labkey.api.module.IgnoresForbiddenProjectCheck;
import org.labkey.api.module.Module;
import org.labkey.api.module.ModuleLoader;
import org.labkey.api.module.ModuleProperty;
import org.labkey.api.module.Summary;
import org.labkey.api.pipeline.PipeRoot;
import org.labkey.api.pipeline.PipelineService;
import org.labkey.api.qc.AbstractDeleteDataStateAction;
import org.labkey.api.qc.AbstractManageDataStatesForm;
import org.labkey.api.qc.AbstractManageQCStatesAction;
import org.labkey.api.qc.AbstractManageQCStatesBean;
import org.labkey.api.qc.DataStateHandler;
import org.labkey.api.qc.DeleteDataStateForm;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.QueryService;
import org.labkey.api.query.SchemaKey;
import org.labkey.api.query.UserSchema;
import org.labkey.api.reports.ExternalScriptEngineDefinition;
import org.labkey.api.reports.ExternalScriptEngineFactory;
import org.labkey.api.reports.LabKeyScriptEngineManager;
import org.labkey.api.reports.ScriptEngineProvider;
import org.labkey.api.reports.ScriptEngineProviderRegistry;
import org.labkey.api.script.ScriptService;
import org.labkey.api.security.AdminConsoleAction;
import org.labkey.api.security.IgnoresTermsOfUse;
import org.labkey.api.security.MutableSecurityPolicy;
import org.labkey.api.security.RequiresLogin;
import org.labkey.api.security.RequiresNoPermission;
import org.labkey.api.security.RequiresPermission;
import org.labkey.api.security.SecurityManager;
import org.labkey.api.security.SecurityManager.NewUserStatus;
import org.labkey.api.security.SecurityPolicyManager;
import org.labkey.api.security.User;
import org.labkey.api.security.UserManager;
import org.labkey.api.security.ValidEmail;
import org.labkey.api.security.permissions.AbstractActionPermissionTest;
import org.labkey.api.security.permissions.AdminOperationsPermission;
import org.labkey.api.security.permissions.AdminPermission;
import org.labkey.api.security.permissions.DeletePermission;
import org.labkey.api.security.permissions.InsertPermission;
import org.labkey.api.security.permissions.Permission;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.security.permissions.UpdatePermission;
import org.labkey.api.security.roles.FolderAdminRole;
import org.labkey.api.security.roles.ReaderRole;
import org.labkey.api.security.roles.RoleManager;
import org.labkey.api.services.ServiceRegistry;
import org.labkey.api.settings.AdminConsole;
import org.labkey.api.settings.AppProps;
import org.labkey.api.settings.CustomLabelProvider;
import org.labkey.api.settings.CustomLabelService;
import org.labkey.api.settings.LookAndFeelProperties;
import org.labkey.api.settings.OptionalFeatureService;
import org.labkey.api.study.Study;
import org.labkey.api.study.StudyService;
import org.labkey.api.usageMetrics.SimpleMetricsService;
import org.labkey.api.util.Compress;
import org.labkey.api.util.DateUtil;
import org.labkey.api.util.FileUtil;
import org.labkey.api.util.GUID;
import org.labkey.api.util.HtmlString;
import org.labkey.api.util.HtmlStringBuilder;
import org.labkey.api.util.JsonUtil;
import org.labkey.api.util.JunitUtil;
import org.labkey.api.util.MimeMap;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.PageFlowUtil.Content;
import org.labkey.api.util.PageFlowUtil.NoContent;
import org.labkey.api.util.Path;
import org.labkey.api.util.ResponseHelper;
import org.labkey.api.util.StringUtilsLabKey;
import org.labkey.api.util.TestContext;
import org.labkey.api.util.URIUtil;
import org.labkey.api.util.URLHelper;
import org.labkey.api.util.logging.LogHelper;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.BadRequestException;
import org.labkey.api.view.FolderTab;
import org.labkey.api.view.HtmlView;
import org.labkey.api.view.JspView;
import org.labkey.api.view.NavTree;
import org.labkey.api.view.NotFoundException;
import org.labkey.api.view.Portal;
import org.labkey.api.view.RedirectException;
import org.labkey.api.view.UnauthorizedException;
import org.labkey.api.view.ViewContext;
import org.labkey.api.view.ViewServlet;
import org.labkey.api.view.template.ClientDependency;
import org.labkey.api.view.template.WarningService;
import org.labkey.api.view.template.Warnings;
import org.labkey.api.webdav.WebdavResolver;
import org.labkey.api.webdav.WebdavResource;
import org.labkey.api.wiki.WikiRendererType;
import org.labkey.api.wiki.WikiRenderingService;
import org.labkey.api.writer.FileSystemFile;
import org.labkey.api.writer.VirtualFile;
import org.labkey.api.writer.Writer;
import org.labkey.api.writer.ZipUtil;
import org.labkey.core.metrics.WebSocketConnectionManager;
import org.labkey.core.portal.ProjectController;
import org.labkey.core.qc.CoreQCStateHandler;
import org.labkey.core.reports.ExternalScriptEngineDefinitionImpl;
import org.labkey.core.reports.ScriptEngineManagerImpl;
import org.labkey.core.script.RhinoLanguageVersion;
import org.labkey.core.security.SecurityController;
import org.labkey.core.workbook.CreateWorkbookBean;
import org.labkey.core.workbook.MoveWorkbooksBean;
import org.labkey.core.workbook.WorkbookFolderType;
import org.labkey.folder.xml.FolderDocument;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.validation.BindException;
import org.springframework.validation.Errors;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.Controller;

import javax.script.ScriptEngine;
import javax.script.ScriptEngineFactory;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import static org.labkey.api.view.template.WarningService.SESSION_WARNINGS_BANNER_KEY;

public class CoreController extends SpringActionController
{
    private static final Map<Container, Content> _customStylesheetCache = new ConcurrentHashMap<>();
    private static final Logger _log = LogHelper.getLogger(CoreController.class, "Attachment icon warnings");
    private static final ActionResolver _actionResolver = new DefaultActionResolver(
            CoreController.class,
            LabKeyAssistantAgentAction.class
    );

    public CoreController()
    {
        setActionResolver(_actionResolver);
    }

    public static class CoreUrlsImpl implements CoreUrls
    {
        private ActionURL getRevisionURL(Class<? extends Controller> actionClass, Container c)
        {
            ActionURL url = new ActionURL(actionClass, c);
            url.addParameter("revision", AppProps.getInstance().getLookAndFeelRevision());
            return url;
        }

        @Override
        public ActionURL getCustomStylesheetURL()
        {
            return getCustomStylesheetURL(ContainerManager.getRoot());
        }

        @Override
        public ActionURL getCustomStylesheetURL(Container c)
        {
            Container settingsContainer = LookAndFeelProperties.getSettingsContainer(c);
            Content css;
            try
            {
                css = getCustomStylesheetContent(settingsContainer);
            }
            catch (Exception e)
            {
                throw new RuntimeException(e);
            }

            if (css instanceof NoContent)
                return null;
            return getRevisionURL(CustomStylesheetAction.class, settingsContainer);
        }

        @Override
        public ActionURL getDownloadFileLinkBaseURL(Container container, PropertyDescriptor pd)
        {
            return new ActionURL(DownloadFileLinkAction.class, container).addParameter("propertyId", pd.getPropertyId());
        }

        @Override
        public ActionURL getAttachmentIconURL(Container c, String filename)
        {
            ActionURL url = new ActionURL(GetAttachmentIconAction.class, c);

            if (null != filename)
            {
                int dotPos = filename.lastIndexOf(".");
                if (dotPos > -1 && dotPos < filename.length() - 1)
                    url.addParameter("extension", filename.substring(dotPos + 1).toLowerCase());
            }

            return url;
        }

        @Override
        public ActionURL getProjectsURL(Container c)
        {
            return new ActionURL(ProjectsAction.class, c);
        }

        @Override
        public ActionURL getPermissionsURL(@NotNull Container c)
        {
            return new ActionURL(SecurityController.PermissionsAction.class, c);
        }

        @Override
        public ActionURL getDismissWarningsActionURL(ViewContext viewContext)
        {
            return new ActionURL(DismissWarningsAction.class, viewContext.getContainer());
        }

        @Override
        public ActionURL getDisplayWarningsActionURL(ViewContext viewContext)
        {
            return new ActionURL(DisplayWarningsAction.class, viewContext.getContainer());
        }

        @Override
        public ActionURL getStyleGuideURL(@NotNull Container container)
        {
            return new ActionURL(CoreController.StyleGuideAction.class, container);
        }

        @Override
        public ActionURL getManageQCStatesURL(@NotNull Container container)
        {
            return new ActionURL(CoreController.ManageQCStatesAction.class, container);
        }
    }

    abstract static class BaseStylesheetAction extends ExportAction<Object>
    {
        @Override
        public void checkPermissions() throws UnauthorizedException
        {
            // Stylesheets can be retrieved always by anyone.  This do-nothing override is even more permissive than
            //  using @RequiresNoPermission and @IgnoresTermsOfUse since it also allows access in the root container even
            //  when impersonation is limited to a specific project.
        }

        @Override
        public void export(Object o, HttpServletResponse response, BindException errors) throws Exception
        {
            HttpServletRequest request = getViewContext().getRequest();
            Content content = getContent(request, response);

            // No custom stylesheet for this container
            if (content instanceof NoContent)
                return;

            PageFlowUtil.sendContent(request, response, content, getContentType());
        }

        String getContentType()
        {
            return "text/css";
        }

        abstract Content getContent(HttpServletRequest request, HttpServletResponse response) throws Exception;
    }

    public static void registerAdminConsoleLinks()
    {
        AdminConsole.addLink(AdminConsole.SettingsLinkType.Configuration, "views and scripting", new ActionURL(ConfigureReportsAndScriptsAction.class, ContainerManager.getRoot()));
    }

    @RequiresPermission(ReadPermission.class)
    public static class ProjectsAction extends SimpleViewAction
    {
        @Override
        public ModelAndView getView(Object o, BindException errors)
        {
            Portal.WebPart config = new Portal.WebPart();
            config.setIndex(1);
            config.setRowId(-1);
            JspView<Portal.WebPart> view = new JspView<>("/org/labkey/core/project/projects.jsp", config);
            view.setTitle("Projects");
            return view;
        }

        @Override
        public void addNavTrail(NavTree root)
        {
        }
    }

    @RequiresPermission(ReadPermission.class)
    public static class DownloadFileLinkAction extends SimpleViewAction<DownloadFileLinkForm>
    {
        @Override
        public ModelAndView getView(DownloadFileLinkForm form, BindException errors) throws Exception
        {
            if (form.getPropertyId() == null)
            {
                throw new NotFoundException("No propertyId specified");
            }
            PropertyDescriptor pd = OntologyManager.getPropertyDescriptor(form.getPropertyId().intValue());
            if (pd == null)
                throw new NotFoundException();

            if (pd.getPropertyType() != PropertyType.FILE_LINK)
                throw new IllegalArgumentException("Property not file link type");

            OntologyObject obj = null;
            File file;
            if (form.getObjectId() != null || form.getObjectURI() != null)
            {
                if (form.getObjectId() != null)
                {
                    obj = OntologyManager.getOntologyObject(form.getObjectId().intValue());
                }
                else if (form.getObjectURI() != null)
                {
                    // Don't filter by container - we'll redirect to the correct container ourselves
                    obj = OntologyManager.getOntologyObject(null, form.getObjectURI());
                }
                if (obj == null)
                    throw new NotFoundException("No matching ontology object found");

                if (!obj.getContainer().equals(getContainer()))
                {
                    // Kanban #1924: Assure permission in the object's container
                    if (!obj.getContainer().hasPermission(getUser(), ReadPermission.class))
                        throw new UnauthorizedException();
                    ActionURL correctedURL = getViewContext().getActionURL().clone();
                    Container objectContainer = obj.getContainer();
                    if (objectContainer == null)
                        throw new NotFoundException();
                    correctedURL.setContainer(objectContainer);
                    throw new RedirectException(correctedURL);
                }

                Map<String, ObjectProperty> properties = OntologyManager.getPropertyObjects(obj.getContainer(), obj.getObjectURI());
                ObjectProperty fileProperty = properties.get(pd.getPropertyURI());
                if (fileProperty == null || fileProperty.getPropertyType() != PropertyType.FILE_LINK || fileProperty.getStringValue() == null)
                    throw new NotFoundException();
                file = new File(fileProperty.getStringValue());
            }
            else if (form.getSchemaName() != null && form.getQueryName() != null && form.getPk() != null)
            {
                UserSchema schema = QueryService.get().getUserSchema(getUser(), getContainer(), form.getSchemaName());
                if (schema == null)
                    throw new NotFoundException("Schema not found");

                TableInfo table = schema.getTable(form.getQueryName(), false);
                if (table == null)
                    throw new NotFoundException("Query not found in schema");

                List<ColumnInfo> pkCols = table.getPkColumns();
                if (pkCols.size() != 1)
                    throw new NotFoundException("Query must have only one pk column");
                ColumnInfo pkCol = pkCols.getFirst();

                ColumnInfo col = table.getColumn(pd.getName());
                if (col == null)
                    throw new NotFoundException("PropertyColumn not found on table");
                if (!col.getPropertyURI().equals(pd.getPropertyURI()))
                    throw new BadRequestException("Column " + pd.getName() + " is not a file link type");

                try
                {
                    Object pkVal = pkCol.convert(form.getPk());
                    SimpleFilter filter = new SimpleFilter(pkCol.getFieldKey(), pkVal);
                    var select = QueryService.get().getSelectBuilder(table)
                            .columns(col)
                            .filter(filter);
                    // Pass true for a cached result set so getSize() can report the row count without iterating
                    try (Results results = select.select(true))
                    {
                        if (results.getSize() != 1 || !results.next())
                            throw new NotFoundException("Row not found for primary key");

                        String filename = results.getString(col.getFieldKey());
                        if (filename == null)
                            throw new NotFoundException();

                        file = new File(filename);
                    }
                }
                catch (ConversionException e)
                {
                    throw new NotFoundException("Invalid value specified for PK, could not convert to " + pkCol.getJavaClass());
                }
            }
            else
            {
                throw new NotFoundException("objectURI or schemaName, queryName, and pk required.");
            }

            // For security reasons, make sure the user hasn't tried to download a file that's not under
            // the pipeline root.  Otherwise, they could get access to any file on the server.
            PipeRoot pipeRoot = PipelineService.get().findPipelineRoot(getContainer());
            if (pipeRoot != null && !pipeRoot.hasPermission(getContainer(), getUser(), ReadPermission.class))
                throw new UnauthorizedException();

            FileContentService svc = FileContentService.get();
            boolean managed = (pipeRoot != null && pipeRoot.isUnderRoot(file)) ||
                    Stream.of(FileContentService.ContentType.files, FileContentService.ContentType.assayfiles)
                            .map(type -> svc.getConfiguredFileRootPath(getContainer(), type))
                            .anyMatch(fileRoot -> fileRoot != null && URIUtil.isDescendant(fileRoot.toUri(), file.toURI()));

            if (!managed)
                throw new NotFoundException("Cannot download file that isn't under a file root for container " + getContainer().getPath());

            if (!file.exists())
            {
                Identifiable identifiable = null;
                if (obj != null)
                    identifiable = LsidManager.get().getObject(obj.getObjectURI());
                if (identifiable != null && identifiable.getName() != null)
                {
                    throw new NotFoundException("The file '" + file.getName() + "' attached to the object '" + identifiable.getName() + "' cannot be found. It may have been deleted.");
                }
                throw new NotFoundException("File " + file.getName() + " does not exist on the server file system. It may have been deleted.");
            }

            if (file.isDirectory())
                ZipUtil.zipToStream(getViewContext().getResponse(), file, false);
            else
            {
                // If the URL has requested that the content be sent inline or not (instead of as an attachment), respect that
                // Otherwise, default to sending as attachment
                boolean canInline = MimeMap.DEFAULT.canInlineFor(file.getName());
                // Default to rendering inline when possible, but let caller force download as an attachment
                boolean asAttachment = !canInline || (form.getInline() != null && !form.getInline().booleanValue());
                PageFlowUtil.streamFile(getViewContext().getResponse(), file.toPath(), asAttachment);
            }
            return null;
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            throw new UnsupportedOperationException("Not Yet Implemented");
        }
    }

    public static class DownloadFileLinkForm
    {
        private Integer _propertyId;
        private Integer _objectId;
        private String _objectURI;
        private SchemaKey _schemaName;
        private String _queryName;
        private String _pk;
        private Boolean _inline;

        public Integer getObjectId()
        {
            return _objectId;
        }

        public void setObjectId(Integer objectId)
        {
            _objectId = objectId;
        }

        public Integer getPropertyId()
        {
            return _propertyId;
        }

        public void setPropertyId(Integer propertyId)
        {
            _propertyId = propertyId;
        }

        public String getObjectURI()
        {
            return _objectURI;
        }

        public void setObjectURI(String objectURI)
        {
            _objectURI = objectURI;
        }

        public SchemaKey getSchemaName()
        {
            return _schemaName;
        }

        public void setSchemaName(SchemaKey schemaName)
        {
            _schemaName = schemaName;
        }

        public String getQueryName()
        {
            return _queryName;
        }

        public void setQueryName(String queryName)
        {
            _queryName = queryName;
        }

        public String getPk()
        {
            return _pk;
        }

        public void setPk(String pk)
        {
            _pk = pk;
        }

        public Boolean getInline()
        {
            return _inline;
        }

        public void setInline(Boolean inline)
        {
            _inline = inline;
        }
    }

    @RequiresNoPermission
    @IgnoresTermsOfUse
    @AllowedDuringUpgrade
    public static class CustomStylesheetAction extends BaseStylesheetAction
    {
        @Override
        Content getContent(HttpServletRequest request, HttpServletResponse response) throws Exception
        {
            return getCustomStylesheetContent(getContainer());
        }
    }


    private static Content getCustomStylesheetContent(Container c) throws IOException, ServletException
    {
        Content content = _customStylesheetCache.get(c);
        Integer dependsOn = AppProps.getInstance().getLookAndFeelRevision();

        if (null == content || !dependsOn.equals(content.dependencies))
        {
            AttachmentParent parent = new LookAndFeelResourceAttachmentParent(c);
            Attachment cssAttachment = AttachmentCache.lookupCustomStylesheetAttachment(parent);

            if (null == cssAttachment)
            {
                content = new NoContent(dependsOn);
            }
            else
            {
                CacheableWriter writer = new CacheableWriter();
                AttachmentService.get().writeDocument(writer, parent, cssAttachment.getName(), false);
                content = new Content(new String(writer.getBytes()));
                content.dependencies = dependsOn;
                content.compressed = compressCSS(content.content);
            }

            _customStylesheetCache.put(c, content);
        }

        return content;
    }

    private static byte[] compressCSS(String s)
    {
        String c = s;

        try
        {
            if (!StringUtilsLabKey.isText(s))
            {
                c = "\n/* CSS FILE CONTAINS NON-PRINTABLE CHARACTERS */\n";
            }
            else
            {
                c = c.replaceAll("/\\*(?:.|[\\n\\r])*?\\*/", "");
                c = c.replaceAll("(?:\\s|[\\n\\r])+", " ");
                c = c.replaceAll("\\s*}\\s*", "}\r\n");
            }
        }
        catch (StackOverflowError e)
        {
            // replaceAll() can blow up
            _log.error("StackOverflowError compressing CSS");
        }
        return Compress.compressGzip(c.trim());
    }

    public static class GetAttachmentIconForm
    {
        private String _extension;

        public String getExtension()
        {
            return _extension;
        }

        public void setExtension(String extension)
        {
            _extension = extension;
        }
    }

    @RequiresNoPermission
    public static class GetAttachmentIconAction extends SimpleViewAction<GetAttachmentIconForm>
    {
        @Override
        public ModelAndView getView(GetAttachmentIconForm form, BindException errors) throws Exception
        {
            String path = Attachment.getFileIcon(StringUtils.trimToEmpty(form.getExtension()));

            if (path != null)
            {
                //open the file and stream it back to the client
                HttpServletResponse response = getViewContext().getResponse();
                response.setContentType(PageFlowUtil.getContentTypeFor(path));
                ResponseHelper.setPublic(response);

                WebdavResolver staticFiles = ServiceRegistry.get().getService(WebdavResolver.class);
                WebdavResource file = staticFiles.lookup(Path.parse(path));

                if (file != null)
                {
                    try (OutputStream os = response.getOutputStream(); InputStream is = file.getInputStream())
                    {
                        if (null != is)
                            FileUtil.copyData(is, os);
                    }
                }
                else
                {
                    _log.warn("Unable to retrieve icon file: {}", path);
                }
            }
            else
            {
                _log.warn("No icon file found for extension: {}", StringUtils.trimToEmpty(form.getExtension()));
            }
            return null;
        }

        @Override
        public void addNavTrail(NavTree root)
        {
        }
    }

    // Requires at least insert permission. Will check for admin if needed
    @RequiresPermission(InsertPermission.class)
    public static class CreateContainerAction extends MutatingApiAction<SimpleApiJsonForm>
    {
        @Override
        public ApiResponse execute(SimpleApiJsonForm form, BindException errors)
        {
            JSONObject json = form.getJsonObject();
            if (json == null)
            {
                throw new NotFoundException("No JSON posted");
            }
            String name = StringUtils.trimToNull(json.optString("name"));
            String title = StringUtils.trimToNull(json.optString("title"));
            String description = StringUtils.trimToNull(json.optString("description"));
            String typeName = StringUtils.trimToNull(json.optString("type"));
            boolean isWorkbook = false;
            if (typeName == null)
            {
                isWorkbook = json.optBoolean("isWorkbook");
                typeName = isWorkbook ? WorkbookContainerType.NAME : NormalContainerType.NAME;
            }
            ContainerType type = ContainerTypeRegistry.get().getType(typeName);
            if (type == null)
                throw new ApiUsageException("Unknown container type: " + typeName);

            Class<? extends Permission> permClass = type.getPermissionNeededToCreate();
            if (!getContainer().hasPermission(getUser(), permClass))
            {
                Permission perm = RoleManager.getPermission(permClass);
                throw new UnauthorizedException("Insufficient permissions to create subfolders. " + perm.getName() + " permission required.");
            }

            if (name != null && getContainer().getChild(name) != null)
            {
                throw new ApiUsageException("A child container with the name '" + name + "' already exists");
            }

            try
            {
                String folderTypeName = json.optString("folderType", isWorkbook ? WorkbookFolderType.NAME : null);

                FolderType folderType = null;
                if (folderTypeName != null)
                {
                    folderType = FolderTypeManager.get().getFolderType(folderTypeName);
                }

                if (null != folderType && Container.hasRestrictedModule(folderType) && !getContainer().hasEnableRestrictedModules(getUser()))
                {
                    throw new UnauthorizedException("The folder type requires a restricted module for which you do not have permission.");
                }

                Set<Module> ensureModules = new HashSet<>();
                if (json.has("ensureModules") && !json.isNull("ensureModules"))
                {
                    List<String> requestedModules = StreamSupport.stream(json.getJSONArray("ensureModules").spliterator(), false)
                        .map(Object::toString).toList();
                    for (String moduleName : requestedModules)
                    {
                        Module module = ModuleLoader.getInstance().getModule(moduleName);
                        if (module == null)
                            throw new NotFoundException("'" + moduleName + "' was not found.");
                        else if (module.getRequireSitePermission() && !getContainer().hasEnableRestrictedModules(getUser()))
                            throw new UnauthorizedException("'" + moduleName + "' is a restricted module for which you do not have permission.");
                        else
                            ensureModules.add(module);
                    }
                }

                Container newContainer = ContainerManager.createContainer(getContainer(), name, title, description, typeName, getUser());
                if (folderType != null)
                {
                    newContainer.setFolderType(folderType, getUser(), errors);
                }
                if (!ensureModules.isEmpty())
                {
                    ensureModules.addAll(newContainer.getActiveModules());
                    newContainer.setActiveModules(ensureModules);
                }

                return new ApiSimpleResponse(newContainer.toJSON(getUser()));
            }
            catch (IllegalArgumentException e)
            {
                throw new ApiUsageException(e);
            }
        }
    }

    public static class DeleteContainerForm
    {
        private String _comment;

        public String getComment()
        {
            return _comment;
        }

        public void setComment(String comment)
        {
            _comment = comment;
        }
    }

    // Requires at least delete permission. Will check for admin if needed
    @RequiresPermission(DeletePermission.class)
    public static class DeleteContainerAction extends MutatingApiAction<DeleteContainerForm>
    {
        private Container target;

        @Override
        public void validateForm(DeleteContainerForm form, Errors errors)
        {
            target = getContainer();

            if (!ContainerManager.isDeletable(target))
                errors.reject(ERROR_MSG, "The path " + target.getPath() + " is not deletable.");
        }

        @Override
        public ApiResponse execute(DeleteContainerForm form, BindException errors)
        {
            Class<? extends Permission> permClass = getContainer().getPermissionNeededToDelete();
            if (!target.hasPermission(getUser(), permClass))
            {
                Permission perm = RoleManager.getPermission(permClass);
                throw new UnauthorizedException("Insufficient permissions to delete folder. " + perm.getName() + " permission required.");
            }

            ContainerManager.deleteAll(target, getUser(), form.getComment());

            return new ApiSimpleResponse();
        }
    }

    @RequiresPermission(AdminPermission.class)
    public static class MoveContainerAction extends MutatingApiAction<SimpleApiJsonForm>
    {
        private Container target;
        private Container parent;

        @Override
        public void validateForm(SimpleApiJsonForm form, Errors errors)
        {
            JSONObject json = form.getJsonObject();
            target = validateContainer(json, "container", "Target", errors);

            if (target == null)
                return;

            // This covers /home and /shared
            if (target.isProject() || target.isRoot())
            {
                errors.reject(ERROR_MSG, "Cannot move project/root Containers.");
                return;
            }

            // User has admin in target, but not in target's parent. It's okay to provide details here.
            if (!target.getParent().hasPermission(getUser(), AdminPermission.class))
                throw new UnauthorizedException("Insufficient permissions in target's current parent.");

            parent = validateContainer(json, "parent", "Parent", errors);

            if (parent == null)
                return;

            // Check children
            if (parent.hasChildren())
            {
                List<Container> children = parent.getChildren();
                for (Container child : children)
                {
                    if (child.getName().equalsIgnoreCase(target.getName()))
                    {
                        errors.reject(ERROR_MSG, "Subfolder of '" + parent.getPath() + "' with name '" +
                                target.getName() + "' already exists.");
                        return;
                    }
                }
            }

            // Make sure not attempting to make parent a child. Might need to do this with permission bypass.
            List<Container> children = ContainerManager.getAllChildren(target, getUser()); // assumes read permission
            if (children.contains(parent))
            {
                errors.reject(ERROR_MSG, "The container '" + json.get("parent") + "' is not a valid parent folder.");
            }
        }

        private @Nullable Container validateContainer(JSONObject json, String key, String description, Errors errors)
        {
            String identifier = json.optString(key, null);

            if (null == identifier)
            {
                errors.reject(ERROR_MSG, description + " container must be specified for move operation.");
                return null;
            }

            Path path = Path.parse(identifier);
            Container c = ContainerManager.getForPath(path);

            if (null == c)
            {
                c = ContainerManager.getForId(identifier);
            }

            // Treat non-existent and bad permissions equivalently to not leak any info
            if (null == c || !c.hasPermission(getUser(), ReadPermission.class))
            {
                throw new NotFoundException(description + " not found");
            }

            if (!c.hasPermission(getUser(), AdminPermission.class))
            {
                throw new UnauthorizedException("You must be an administrator for the target container");
            }

            return c;
        }

        @Override
        public ApiResponse execute(SimpleApiJsonForm form, BindException errors) throws Exception
        {
            // Check if parent is unchanged
            if (target.getParent().getPath().equals(parent.getPath()))
            {
                return new ApiSimpleResponse("success", true);
            }

            // Prepare aliases
            JSONObject object = form.getJsonObject();
            boolean addAlias = object.optBoolean("addAlias"); // optional, false by default

            List<String> aliasList = new ArrayList<>(ContainerManager.getAliasesForContainer(target));
            aliasList.add(target.getPath());

            // Perform move
            ContainerManager.move(target, parent, getUser());

            Container afterMoveTarget = ContainerManager.getForId(target.getId());
            if (null != afterMoveTarget)
            {
                // Save aliases
                if (addAlias)
                    ContainerManager.saveAliasesForContainer(afterMoveTarget, aliasList, getUser());

                // Prepare response
                Map<String, Object> response = new HashMap<>();
                response.put("success", true);
                response.put("newPath", afterMoveTarget.getPath());
                return new ApiSimpleResponse(response);
            }
            return new ApiSimpleResponse();
        }
    }

    @RequiresPermission(InsertPermission.class)
    public static class CreateWorkbookAction extends SimpleViewAction<CreateWorkbookBean>
    {
        @Override
        public ModelAndView getView(CreateWorkbookBean bean, BindException errors)
        {
            if (bean.getTitle() == null)
            {
                //suggest a name
                //per spec it should be "<user-display-name> YYYY-MM-DD"
                bean.setTitle(getUser().getDisplayName(getUser()) + " " + DateUtil.formatIsoDate());
            }

            return new JspView<>("/org/labkey/core/workbook/createWorkbook.jsp", bean, errors);
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            root.addChild("Create New Workbook");
        }
    }

    public static class UpdateDescriptionForm
    {
        private String _description;

        public String getDescription()
        {
            return _description;
        }

        public void setDescription(String description)
        {
            _description = description;
        }
    }

    @RequiresPermission(UpdatePermission.class)
    public static class UpdateDescriptionAction extends MutatingApiAction<UpdateDescriptionForm>
    {
        @Override
        public ApiResponse execute(UpdateDescriptionForm form, BindException errors) throws Exception
        {
            String description = StringUtils.trimToNull(form.getDescription());
            ContainerManager.updateDescription(getContainer(), description, getUser());
            return new ApiSimpleResponse("description", description);
        }
    }

    public static class UpdateTitleForm
    {
        private String _title;

        public String getTitle()
        {
            return _title;
        }

        public void setTitle(String title)
        {
            _title = title;
        }
    }

    @RequiresPermission(UpdatePermission.class)
    public static class UpdateTitleAction extends MutatingApiAction<UpdateTitleForm>
    {
        @Override
        public ApiResponse execute(UpdateTitleForm form, BindException errors) throws Exception
        {
            String title = StringUtils.trimToNull(form.getTitle());
            ContainerManager.updateTitle(getContainer(), title, getUser());
            return new ApiSimpleResponse("title", title);
        }
    }

    @RequiresPermission(AdminPermission.class)
    public static class MoveWorkbooksAction extends SimpleViewAction
    {
        @Override
        public ModelAndView getView(Object o, BindException errors)
        {
            Container parentContainer = getContainer();
            Set<String> ids = DataRegionSelection.getSelected(getViewContext(), true);
            if (ids.isEmpty())
                throw new RedirectException(parentContainer.getStartURL(getUser()));

            MoveWorkbooksBean bean = new MoveWorkbooksBean();
            for (String id : ids)
            {
                Container wb = ContainerManager.getForId(id);
                if (null != wb)
                    bean.addWorkbook(wb);
            }

            return new JspView<>("/org/labkey/core/workbook/moveWorkbooks.jsp", bean, errors);
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            root.addChild("Move Workbooks");
        }
    }

    public static class ExtContainerTreeForm
    {
        private int _node;
        private String _nodeId; // container GUID
        private boolean _move = false;
        private boolean _showContainerTabs = false;
        private boolean _useTitles = false;
        private boolean _annotateLeaf = false;
        private String _requiredPermission;

        public int getNode()
        {
            return _node;
        }

        public void setNode(int node)
        {
            _node = node;
        }

        public String getNodeId()
        {
            return _nodeId;
        }

        public void setNodeId(String nodeId)
        {
            _nodeId = nodeId;
        }

        public boolean isMove()
        {
            return _move;
        }

        public void setMove(boolean move)
        {
            _move = move;
        }

        public String getRequiredPermission()
        {
            return _requiredPermission;
        }

        public void setRequiredPermission(String requiredPermission)
        {
            _requiredPermission = requiredPermission;
        }

        public boolean isShowContainerTabs()
        {
            return _showContainerTabs;
        }

        public void setShowContainerTabs(boolean showContainerTabs)
        {
            _showContainerTabs = showContainerTabs;
        }

        public boolean isUseTitles()
        {
            return _useTitles;
        }

        public void setUseTitles(boolean useTitles)
        {
            _useTitles = useTitles;
        }

        public boolean isAnnotateLeaf()
        {
            return _annotateLeaf;
        }

        public void setAnnotateLeaf(boolean annotateLeaf)
        {
            _annotateLeaf = annotateLeaf;
        }
    }

    private enum AccessType
    {
        /** User shouldn't see the folder at all */
        none,
        /** User has permission to access the folder itself */
        direct,
        /** User doesn't have permission to access the folder, but it still needs to be displayed because they have access to a subfolder */
        indirect
    }

    @RequiresPermission(ReadPermission.class)
    public static class GetExtContainerTreeAction extends ReadOnlyApiAction<ExtContainerTreeForm>
    {
        protected Class<? extends Permission> _reqPerm = ReadPermission.class;
        protected boolean _move = false;

        @Override
        public ApiResponse execute(ExtContainerTreeForm form, BindException errors) throws Exception
        {
            User user = getUser();
            JSONArray children = new JSONArray();
            _move = form.isMove();

            Container parent = ContainerManager.getForRowId(form.getNode());
            if (parent == null && !StringUtils.isEmpty(form.getNodeId()))
                parent = ContainerManager.getForId(form.getNodeId());
            if (null != parent)
            {
                if (!form.isShowContainerTabs() && parent.isContainerTab())
                    parent = parent.getParent();            // Don't show container tab, show parent

                //determine which permission should be required for a child to show up
                if (null != form.getRequiredPermission())
                {
                    Permission perm = RoleManager.getPermission(form.getRequiredPermission());
                    if (null != perm)
                        _reqPerm = perm.getClass();
                }

                for (Container child : parent.getChildren())
                {
                    // Don't show workbook and don't show containerTabs if we're told not to
                    if (child.includePropertiesAsChild(form.isShowContainerTabs()))
                    {
                        AccessType accessType = getAccessType(child, user, _reqPerm);
                        if (accessType != AccessType.none)
                        {
                            JSONObject childProps = getContainerProps(child, form);
                            if (accessType == AccessType.indirect)
                            {
                                // Disable so they can't act on it directly, since they have no permission
                                childProps.put("disabled", true);
                            }
                            children.put(childProps);
                        }
                    }
                }
            }

            HttpServletResponse resp = getViewContext().getResponse();
            resp.setContentType("application/json");
            resp.getWriter().write(children.toString());

            return null;
        }

        /**
         * Determine if the user can access the folder directly, or only because they have permission to a subfolder,
         * or not at all
         */
        protected AccessType getAccessType(Container container, User user, Class<? extends Permission> perm)
        {
            if (container.hasPermission(user, perm))
            {
                return AccessType.direct;
            }
            // If no direct permission, check if they have permission to a subfolder
            for (Container child : container.getChildren())
            {
                AccessType childAccess = getAccessType(child, user, perm);
                if (childAccess == AccessType.direct || childAccess == AccessType.indirect)
                {
                    // They can access a subfolder, so give them indirect access so they can see but not use it
                    return AccessType.indirect;
                }
            }
            // No access to the folder or any of its subfolders
            return AccessType.none;
        }

        protected JSONObject getContainerProps(Container c, ExtContainerTreeForm form)
        {
            JSONObject props = new JSONObject();
            props.put("id", c.getRowId());
            props.put("text", form.isUseTitles() ? c.getTitle() : c.getName());
            props.put("containerPath", c.getPath());
            props.put("expanded", false);
            props.put("iconCls", "x4-tree-icon-parent");
            props.put("isContainerTab", c.isContainerTab());
            props.put("folderTypeHasContainerTabs", c.getFolderType().hasContainerTabs());
            props.put("containerTabTypeOveridden", ContainerManager.isContainerTabTypeThisOrChildrenOverridden(c));      // also set if child container tab overridden

            // default to exclude leaf boolean because you cannot 'drop' on a leaf as an append action
            if (form.isAnnotateLeaf())
                props.put("leaf", !c.hasChildren());

            return props;
        }
    }

    @RequiresPermission(ReadPermission.class)
    public static class GetExtSecurityContainerTreeAction extends GetExtContainerTreeAction
    {
        @Override
        protected JSONObject getContainerProps(Container c, ExtContainerTreeForm form)
        {
            JSONObject props = super.getContainerProps(c, form);
            String text = c.getName();
            if (!c.getPolicy().getResourceId().equals(c.getResourceId()))
            {
                text += "*";
                props.put("inherit", true);
            }
            if (c.equals(getContainer()))
                props.put("cls", "tree-node-selected");

            props.put("text", text);

            ActionURL url = new ActionURL(SecurityController.PermissionsAction.class, c);
            props.put("href", url.getLocalURIString());

            //if the current container is an ancestor of the request container
            //recurse into the children so that we can show the request container
            if (getContainer().isDescendant(c))
            {
                JSONArray childrenProps = new JSONArray();
                for (Container child : c.getChildren())
                {
                    if (child.includePropertiesAsChild(form.isShowContainerTabs()))
                    {
                        AccessType accessType = getAccessType(child, getUser(), _reqPerm);
                        if (accessType != AccessType.none)
                        {
                            JSONObject childProps = getContainerProps(child, form);
                            if (accessType == AccessType.indirect)
                            {
                                // Disable so they can't act on it directly, since they have no permission
                                childProps.put("disabled", true);
                            }
                            childProps.put("expanded", getContainer().isDescendant(child));
                            childrenProps.put(childProps);
                        }
                    }
                }
                props.put("children", childrenProps);
                props.put("expanded", true);
            }

            return props;
        }
    }

    @RequiresPermission(ReadPermission.class)
    public static class GetExtMWBContainerTreeAction extends GetExtContainerTreeAction
    {
        @Override
        protected JSONObject getContainerProps(Container c, ExtContainerTreeForm form)
        {
            JSONObject props = super.getContainerProps(c, form);
            if (c.equals(getContainer()))
                props.put("disabled", true);
            return props;
        }
    }

    @RequiresPermission(ReadPermission.class)
    public static class GetExtContainerAdminTreeAction extends GetExtContainerTreeAction
    {
        @Override
        protected JSONObject getContainerProps(Container c, ExtContainerTreeForm form)
        {
            JSONObject props = super.getContainerProps(c, form);
            if (c.equals(getContainer()))
            {
                props.put("cls", "x-tree-node-current");
                if (_move)
                    props.put("hidden", true);
            }

            props.put("isProject", c.isProject());

            if (c.equals(ContainerManager.getHomeContainer()) || c.equals(ContainerManager.getSharedContainer()) ||
                    c.equals(ContainerManager.getRoot()))
            {
                props.put("notModifiable", true);
            }

            //if the current container is an ancestor of the request container
            //recurse into the children so that we can show the request container
            if (getContainer().isDescendant(c))
            {
                JSONArray childrenProps = new JSONArray();
                for (Container child : c.getChildren())
                {
                    if (child.includePropertiesAsChild(form.isShowContainerTabs()))
                    {
                        AccessType accessType = getAccessType(child, getUser(), _reqPerm);
                        if (accessType != AccessType.none)
                        {
                            JSONObject childProps = getContainerProps(child, form);
                            //childProps.put("expanded", true);
                            if (accessType == AccessType.indirect)
                            {
                                // Disable so they can't act on it directly, since they have no permission
                                childProps.put("disabled", true);
                            }
                            childrenProps.put(childProps);
                        }
                    }
                }
                props.put("children", childrenProps);
                props.put("expanded", true);
            }

            return props;
        }
    }

    @RequiresPermission(AdminPermission.class)
    public static class GetContainerTreeRootInfoAction extends ReadOnlyApiAction<Object>
    {
        @Override
        public ApiResponse execute(Object form, BindException errors)
        {
            ApiSimpleResponse response = new ApiSimpleResponse();

            response.put("current", getContainerProps(getContainer()));

            Container p = getContainer().getProject();
            if (p != null)
                response.put("project", getContainerProps(p));

            return response;
        }

        private Map<String, Object> getContainerProps(Container c)
        {
            Map<String, Object> props = new HashMap<>();
            props.put("id", c.getRowId());
            props.put("title", c.getTitle());
            props.put("path", c.getPath());
            StudyService studyService = StudyService.get();
            props.put("isDataspace", null != studyService && studyService.isDataspace(c));
            return props;
        }
    }

    public static class MoveWorkbookForm
    {
        public int _workbookId = -1;
        public int _newParentId = -1;

        public int getNewParentId()
        {
            return _newParentId;
        }

        public void setNewParentId(int newParentId)
        {
            _newParentId = newParentId;
        }

        public int getWorkbookId()
        {

            return _workbookId;
        }

        public void setWorkbookId(int workbookId)
        {
            _workbookId = workbookId;
        }
    }

    @RequiresPermission(AdminPermission.class)
    public static class MoveWorkbookAction extends MutatingApiAction<MoveWorkbookForm>
    {
        @Override
        public ApiResponse execute(MoveWorkbookForm form, BindException errors) throws Exception
        {
            if (form.getWorkbookId() < 0)
                throw new IllegalArgumentException("You must supply a workbookId parameter!");
            if (form.getNewParentId() < 0)
                throw new IllegalArgumentException("You must specify a newParentId parameter!");

            Container wb = ContainerManager.getForRowId(form.getWorkbookId());
            if (null == wb || !(wb.isWorkbook()) || !(wb.isDescendant(getContainer())))
                throw new IllegalArgumentException("No workbook found with id '" + form.getWorkbookId() + "'");

            Container newParent = ContainerManager.getForRowId(form.getNewParentId());
            if (null == newParent || newParent.isWorkbook())
                throw new IllegalArgumentException("No folder found with id '" + form.getNewParentId() + "'");

            if (wb.getParent().equals(newParent))
                throw new IllegalArgumentException("Workbook is already in the target folder.");

            //user must be allowed to create workbooks in the new parent folder
            if (!newParent.hasPermission(getUser(), InsertPermission.class))
                throw new UnauthorizedException("You do not have permission to move workbooks to the folder '" + newParent.getName() + "'.");

            //workbook name must be unique within parent
            if (newParent.hasChild(wb.getName()))
                throw new RuntimeException("Can't move workbook '" + wb.getTitle() + "' because another workbook or subfolder in the target folder has the same name.");

            ContainerManager.move(wb, newParent, getUser());

            return new ApiSimpleResponse("moved", true);
        }
    }

    @RequiresPermission(ReadPermission.class)
    public static class GetFolderTypesAction extends ReadOnlyApiAction<Object>
    {
        @Override
        public ApiResponse execute(Object form, BindException errors)
        {
            Map<String, Object> folderTypes = new HashMap<>();
            for (FolderType folderType : FolderTypeManager.get().getEnabledFolderTypes(true))
            {
                Map<String, Object> folderTypeJSON = new HashMap<>();
                folderTypeJSON.put("name", folderType.getName());
                folderTypeJSON.put("description", folderType.getDescription());
                folderTypeJSON.put("defaultModule", folderType.getDefaultModule() == null ? null : folderType.getDefaultModule().getName());
                folderTypeJSON.put("label", folderType.getLabel());
                folderTypeJSON.put("workbookType", folderType.isWorkbookType());
                folderTypeJSON.put("hasRestrictedModule", Container.hasRestrictedModule(folderType));
                folderTypeJSON.put("isProjectOnlyType", folderType.isProjectOnlyType());
                List<String> activeModulesJSON = new ArrayList<>();
                for (Module module : folderType.getActiveModules())
                {
                    activeModulesJSON.add(module.getName());
                }
                folderTypeJSON.put("activeModules", activeModulesJSON);
                folderTypeJSON.put("requiredWebParts", toJSON(folderType.getRequiredWebParts()));
                folderTypeJSON.put("preferredWebParts", toJSON(folderType.getPreferredWebParts()));
                folderTypes.put(folderType.getName(), folderTypeJSON);
            }
            return new ApiSimpleResponse(folderTypes);
        }

        private List<Map<String, Object>> toJSON(List<Portal.WebPart> webParts)
        {
            List<Map<String, Object>> result = new ArrayList<>();
            for (Portal.WebPart webPart : webParts)
            {
                Map<String, Object> webPartJSON = new HashMap<>();
                webPartJSON.put("name", webPart.getName());
                webPartJSON.put("properties", webPart.getPropertyMap());
                result.add(webPartJSON);
            }
            return result;
        }
    }

    @RequiresPermission(UpdatePermission.class) @RequiresLogin
    public static class GetModulePropertiesAction extends ReadOnlyApiAction<ModulePropertiesForm>
    {
        @Override
        public ApiResponse execute(ModulePropertiesForm form, BindException errors)
        {
            JSONObject ret = new JSONObject();

            if (form.getModuleName() == null)
            {
                errors.reject(ERROR_MSG, "Must provide the name of the module");
                return null;
            }

            Module m = ModuleLoader.getInstance().getModule(form.getModuleName());
            if (m == null)
            {
                errors.reject(ERROR_MSG, "Unknown module: " + form.getModuleName());
                return null;
            }

            List<ModuleProperty> included = new ArrayList<>();
            if(form.getProperties() == null)
            {
                included.addAll(m.getModuleProperties().values());
            }
            else
            {
                for (String name : form.getProperties())
                    included.add(m.getModuleProperties().get(name));
            }

            if (form.isIncludePropertyValues())
            {
                JSONObject siteValues = new JSONObject();
                for (ModuleProperty mp : included)
                {
                    JSONObject record = new JSONObject();

                    Container c = mp.isCanSetPerContainer() ? getContainer() :  ContainerManager.getRoot();
                    User propUser = PropertyManager.SHARED_USER;   //currently user-specific props not supported
                    int propUserId = propUser.getUserId();

                    Map<Container, Map<Integer, String>> propValues = PropertyManager.getPropertyValueAndAncestors(propUser, c, mp.getCategory(), mp.getName(), true);
                    List<JSONObject> containers = new ArrayList<>();
                    for (Container ct : propValues.keySet())
                    {
                        JSONObject o = new JSONObject();
                        // Ancestor containers may include a parent project or the root the caller lacks Read on; don't leak their configured value
                        boolean canReadContainer = ct.hasPermission(getUser(), ReadPermission.class);
                        o.put("value", canReadContainer && propValues.get(ct) != null && propValues.get(ct).get(propUserId) != null ? propValues.get(ct).get(propUserId) : "");
                        o.put("container", ct.toJSON(getUser()));
                        boolean canEdit = true;
                        for (Class<? extends Permission> p : mp.getEditPermissions())
                        {
                            if (!ct.hasPermission(getUser(), p))
                            {
                                canEdit = false;
                                break;
                            }
                        }
                        o.put("canEdit", canEdit);
                        if (mp.isOptionsByContainer() && null != mp.getOptionsSupplier())
                        {
                            o.put("options", ModuleProperty.toOptionMaps(mp.getOptionsSupplier().get(ct)));
                        }
                        containers.add(o);
                        ct.getParent();
                    }
                    record.put("effectiveValue", mp.getEffectiveValue(getContainer()));
                    Collections.reverse(containers);  //reverse so root first
                    record.put("siteValues", containers);

                    siteValues.put(mp.getName(), record);
                }
                ret.put("values", siteValues);
            }

            if(form.isIncludePropertyDescriptors())
            {
                Map<String, JSONObject> pds = new LinkedHashMap<>();
                for (ModuleProperty mp : included)
                {
                    pds.put(mp.getName(), mp.toJson(getContainer()));
                }

                ret.put("properties", pds);
            }

            return new ApiSimpleResponse(ret);
        }
    }

    static class ModulePropertiesForm
    {
        private String _moduleName;
        private String[] _properties;
        private boolean _includePropertyDescriptors;
        private boolean _includePropertyValues;

        public String getModuleName()
        {
            return _moduleName;
        }

        public void setModuleName(String moduleName)
        {
            _moduleName = moduleName;
        }

        public String[] getProperties()
        {
            return _properties;
        }

        public void setProperties(String[] properties)
        {
            _properties = properties;
        }

        public boolean isIncludePropertyDescriptors()
        {
            return _includePropertyDescriptors;
        }

        public void setIncludePropertyDescriptors(boolean includePropertyDescriptors)
        {
            _includePropertyDescriptors = includePropertyDescriptors;
        }

        public boolean isIncludePropertyValues()
        {
            return _includePropertyValues;
        }

        public void setIncludePropertyValues(boolean includePropertyValues)
        {
            _includePropertyValues = includePropertyValues;
        }
    }

    @RequiresPermission(ReadPermission.class) @RequiresLogin
    public static class GetModuleSummaryAction extends ReadOnlyApiAction<Object>
    {
        @Override
        public ApiResponse execute(Object o, BindException errors) throws Exception
        {
            ArrayList<Summary> allSummaries = new ArrayList<>();

            for (Module m : ModuleLoader.getInstance().getModules())
            {
                List<Summary> summaries = m.getDetailedSummary(getContainer(), getUser());
                allSummaries.addAll(summaries);
            }

            return new ApiSimpleResponse("moduleSummary", allSummaries.stream().map(Summary::toJSON).toList());
        }
    }

    //Note: ModuleProperty.saveValue() performs additional permissions check
    @RequiresPermission(ReadPermission.class) @RequiresLogin
    public static class SaveModulePropertiesAction extends MutatingApiAction<SaveModulePropertiesForm>
    {
        @Override
        public ApiResponse execute(SaveModulePropertiesForm form, BindException errors)
        {
            ViewContext ctx = getViewContext();
            JSONObject formData = form.getJsonObject();
            JSONArray a = formData.getJSONArray("properties");
            try (DbScope.Transaction transaction = ExperimentService.get().ensureTransaction())
            {
                for (int i = 0 ; i < a.length(); i++)
                {
                    JSONObject row = a.getJSONObject(i);
                    String moduleName = row.getString("moduleName");
                    String name = row.getString("propName");
                    if (moduleName == null)
                        throw new IllegalArgumentException("Missing moduleName for property: " + name);
                    if (name == null)
                        throw new IllegalArgumentException("Missing property name");

                    Module m = ModuleLoader.getInstance().getModule(moduleName);
                    if (m == null)
                        throw new IllegalArgumentException("Unknown module: " + moduleName);

                    ModuleProperty mp = m.getModuleProperties().get(name);
                    if (mp == null)
                        throw new IllegalArgumentException("Invalid module property: " + name);

                    String containerId = row.optString("container", null);
                    Container ct = null != containerId ? ContainerManager.getForId(containerId) : null;
                    if (ct == null && row.getBoolean("currentContainer"))
                        ct = getContainer();
                    if (ct == null)
                        throw new IllegalArgumentException("Invalid container: " + row.getString("container"));

                    mp.saveValue(ctx.getUser(), ct, row.optString("value", null));
                }
                transaction.commit();
            }
            catch (IllegalArgumentException e)
            {
                errors.reject(ERROR_MSG, e.getMessage());
            }

            JSONObject ret = new JSONObject();
            ret.put("success", errors.getErrorCount() == 0);
            return new ApiSimpleResponse(ret);
        }
    }

    public static class SaveModulePropertiesForm extends SimpleApiJsonForm
    {
        String moduleName;
        String properties;

        public String getModuleName()
        {
            return moduleName;
        }

        public void setModuleName(String moduleName)
        {
            this.moduleName = moduleName;
        }

        public String getProperties()
        {
            return properties;
        }

        public void setProperties(String properties)
        {
            this.properties = properties;
        }
    }

    @RequiresPermission(ReadPermission.class)
    @IgnoresTermsOfUse  // Used by folder management, which is used to configure important terms/compliance settings (e.g., active modules)
    public static class GetContainerInfoAction extends ReadOnlyApiAction<ContainerInfoForm>
    {
        @Override
        public ApiResponse execute(ContainerInfoForm form, BindException errors)
        {
            // Provide information about container, specifically an array of child tab folders that were deleted
            Container container = form.getContainerPath() != null ? ContainerManager.getForPath(form.getContainerPath()) : getContainer();
            if (container == null)
                throw new NotFoundException("No container found for path: " + form.getContainerPath());
            // Kanban #1924: Assure permission to the container
            if (!container.hasPermission(getUser(), ReadPermission.class))
                throw new UnauthorizedException("You do not have permission to view the container information.");
            JSONArray deletedFolders = new JSONArray();
            for (FolderTab folderTab : container.getDeletedTabFolders(form.getNewFolderType()))
            {
                JSONObject deletedFolder = new JSONObject();
                deletedFolder.put("label", folderTab.getCaption(getViewContext()));
                deletedFolder.put("name", folderTab.getName());
                deletedFolders.put(deletedFolder);
            }
            JSONObject ret = new JSONObject();
            ret.put("deletedFolders", deletedFolders);
            ret.put("success", errors.getErrorCount() == 0);
            return new ApiSimpleResponse(ret);
        }
    }

    public static class ContainerInfoForm
    {
        private String _containerPath;
        private String _newFolderType;

        public String getContainerPath()
        {
            return _containerPath;
        }

        public void setContainerPath(String containerPath)
        {
            _containerPath = containerPath;
        }

        public String getNewFolderType()
        {
            return _newFolderType;
        }

        public void setNewFolderType(String newFolderType)
        {
            _newFolderType = newFolderType;
        }
    }

    @RequiresPermission(ReadPermission.class)
    public static class GetRegisteredFolderWritersAction extends ReadOnlyApiAction<FolderWriterForm>
    {
        @Override
        public ApiResponse execute(FolderWriterForm form, BindException errors)
        {
            FolderSerializationRegistry registry = FolderSerializationRegistry.get();
            if (null == registry)
            {
                throw new RuntimeException();
            }

            Collection<FolderWriter> registeredWriters = registry.getRegisteredFolderWriters();
            List<Map<String, Object>> writerChildrenMap = new ArrayList<>();

            for (FolderWriter writer : registeredWriters)
            {
                Map<String, Object> writerMap = new HashMap<>();
                String dataType = writer.getDataType();
                boolean excludeForDataspace = "Study".equals(dataType) && shouldExcludeStudyForDataspace();
                boolean excludeForTemplate = form.isForTemplate() && !writer.includeWithTemplate();

                if (dataType != null && writer.show(getContainer()) && !excludeForDataspace && !excludeForTemplate)
                {
                    writerMap.put("name", dataType);
                    writerMap.put("selectedByDefault", writer.selectedByDefault(form.getExportType(), form.isForTemplate()));

                    Collection<Writer<?, ?>> childWriters = writer.getChildren(true, form.isForTemplate());
                    if (!childWriters.isEmpty())
                    {
                        List<Map<String, Object>> children = new ArrayList<>();
                        for (Writer<?, ?> child : childWriters)
                        {
                            dataType = child.getDataType();
                            if (dataType != null)
                            {
                                children.add(Map.of("name", dataType,
                                        "selectedByDefault", child.selectedByDefault(form.getExportType(), form.isForTemplate())));
                            }
                        }

                        if (!children.isEmpty())
                            writerMap.put("children", children);
                    }

                    writerChildrenMap.add(writerMap);
                }
            }

            ApiSimpleResponse response = new ApiSimpleResponse();
            response.put("writers", writerChildrenMap);
            return response;
        }

        private boolean shouldExcludeStudyForDataspace()
        {
            Study study = StudyService.get().getStudy(getContainer());
            if (study == null)
                return false;

            return !study.allowExport(getUser());
        }
    }

    public static class FolderWriterForm
    {
        private String _exportType;
        private boolean _forTemplate;

        public ExportType getExportType()
        {
            if ("study".equalsIgnoreCase(_exportType))
                return ExportType.STUDY;

            return ExportType.ALL;
        }

        public void setExportType(String exportType)
        {
            _exportType = exportType;
        }

        public boolean isForTemplate()
        {
            return _forTemplate;
        }

        public void setForTemplate(boolean forTemplate)
        {
            _forTemplate = forTemplate;
        }
    }

    @RequiresPermission(ReadPermission.class)
    public class GetRegisteredFolderImportersAction extends ReadOnlyApiAction<FolderImporterForm>
    {
        @Override
        public ApiResponse execute(FolderImporterForm form, BindException errors) throws Exception
        {
            FolderSerializationRegistry registry = FolderSerializationRegistry.get();
            if (null == registry)
                throw new RuntimeException();

            List<FolderImporter> registeredImporters = new ArrayList<>(registry.getRegisteredFolderImporters());
            if (form.isSortAlpha())
                registeredImporters.sort(new ImporterAlphaComparator());

            List<Map<String, Object>> selectableImporters = isCloudArchive(form) ?
                    getCloudArchiveImporters(form, registeredImporters) :
                    getSelectableImporters(form, registeredImporters);

            ApiSimpleResponse response = new ApiSimpleResponse();
            response.put("importers", selectableImporters);
            return response;
        }

        private static final String DATATYPE_KEY = "dataType";
        private static final String DESCRIPTION_KEY = "description";
        private static final String IS_VALID_FOR_ARCHIVE_KEY = "isValidForImportArchive";

        private List<Map<String, Object>> getCloudArchiveImporters(FolderImporterForm form, List<FolderImporter> registeredImporters) throws Exception
        {
            return getSelectableImporters(form, registeredImporters, true, null);
        }

        private boolean isCloudArchive(FolderImporterForm form)
        {
            String path = form.getArchiveFilePath();
            return StringUtils.isNotBlank(path) && FileUtil.hasCloudScheme(form.getArchiveFilePath());
        }

        private List<Map<String, Object>> getSelectableImporters(FolderImporterForm form, List<FolderImporter> registeredImporters) throws Exception
        {
            FolderImportContext folderImportCtx = getFolderImportContext(form);
            boolean isZipArchive = isZipArchive(form); // if archive is a zip, we can't tell what objects it has at this point

            return getSelectableImporters(form, registeredImporters, isZipArchive, folderImportCtx);
        }

        private List<Map<String, Object>> getSelectableImporters(FolderImporterForm form, List<FolderImporter> registeredImporters, boolean isZipOrCloudArchive, @Nullable FolderImportContext folderImportCtx) throws Exception
        {
            List<Map<String, Object>> selectableImporters = new ArrayList<>();
            for (FolderImporter importer : registeredImporters)
            {
                if (importer.getDataType() != null)
                {
                    selectableImporters.add(getImporterProps(form, importer, isZipOrCloudArchive, folderImportCtx));
                }
            }

            return selectableImporters;
        }

        private Map<String, Object> getImporterProps(FolderImporterForm form, FolderImporter importer, boolean isZipOrCloudArchive, @Nullable FolderImportContext folderImportCtx) throws Exception
        {
            Map<String, Object> importerMap = new HashMap<>();
            importerMap.put(DATATYPE_KEY, importer.getDataType());
            importerMap.put(DESCRIPTION_KEY, importer.getDescription());
            importerMap.put(IS_VALID_FOR_ARCHIVE_KEY, isZipOrCloudArchive || (folderImportCtx != null && importer.isValidForImportArchive(folderImportCtx)));

            Map<String, Boolean> childrenDataTypes = importer.getChildrenDataTypes(form.getArchiveFilePath(), getUser(), getContainer());
            if (childrenDataTypes != null)
            {
                importerMap.put("children", getChildProps(childrenDataTypes, isZipOrCloudArchive));
            }

            return importerMap;
        }

        private List<Map<String, Object>> getChildProps(Map<String, Boolean> childrenDataTypes, boolean isZipArchive)
        {
            List<Map<String, Object>> childrenProps = new ArrayList<>();
            for (Map.Entry<String, Boolean> entry : childrenDataTypes.entrySet())
            {
                Map<String, Object> props = new HashMap<>();
                props.put(DATATYPE_KEY, entry.getKey());
                props.put(IS_VALID_FOR_ARCHIVE_KEY, isZipArchive || entry.getValue());
                childrenProps.add(props);
            }

            return childrenProps;
        }
    }

    private FolderImportContext getFolderImportContext(FolderImporterForm form) throws IOException
    {
        VirtualFile vf = getArchiveFileParent(form.getArchiveFilePath());
        if (vf != null)
        {
            XmlObject folderXml = vf.getXmlBean("folder.xml");
            if (folderXml instanceof FolderDocument)
                return new FolderImportContext(getUser(), getContainer(), (FolderDocument) folderXml, null, null, vf);
        }

        return null;
    }

    private boolean isZipArchive(FolderImporterForm form) throws IOException
    {
        // consider this a zip archive if the file ends with .zip and isn't sitting next to a folder.xml
        if (form.getArchiveFilePath() != null && form.getArchiveFilePath().toLowerCase().endsWith(".zip"))
        {
            VirtualFile vf = getArchiveFileParent(form.getArchiveFilePath());
            return null != vf && vf.getXmlBean("folder.xml") == null;
        }
        return false;
    }

    private VirtualFile getArchiveFileParent(String archiveFilePath)
    {
        if (archiveFilePath != null)
        {
            java.nio.file.Path archiveFile = FileUtil.stringToPath(getContainer(), archiveFilePath);
            if (Files.exists(archiveFile) && Files.isRegularFile(archiveFile))
            {
                return new FileSystemFile(archiveFile.getParent());
            }
        }

        return null;
    }

    private static class ImporterAlphaComparator implements Comparator<FolderImporter>
    {
        @Override
        public int compare(FolderImporter o1, FolderImporter o2)
        {
            if (o1.getDataType() == null && o2.getDataType() == null)
                return 0;
            else if (o1.getDataType() == null)
                return -1;
            else
                return o1.getDataType().compareTo(o2.getDataType());
        }
    }

    public static class FolderImporterForm
    {
        private boolean _sortAlpha;
        private String _archiveFilePath;

        public boolean isSortAlpha()
        {
            return _sortAlpha;
        }

        public void setSortAlpha(boolean sortAlpha)
        {
            _sortAlpha = sortAlpha;
        }

        public String getArchiveFilePath()
        {
            return _archiveFilePath;
        }

        public void setArchiveFilePath(String archiveFilePath)
        {
            _archiveFilePath = archiveFilePath;
        }
    }

    public static class LoadLibraryForm
    {
        private String[] _library;

        public String[] getLibrary()
        {
            return _library;
        }

        @SuppressWarnings("UnusedDeclaration")
        public void setLibrary(String[] library)
        {
            _library = library;
        }
    }

    @RequiresNoPermission
    @IgnoresForbiddenProjectCheck // Skip the "forbidden project" check since it disallows root. See #43278.
    public static class LoadLibraryAction extends ReadOnlyApiAction<LoadLibraryForm>
    {
        @Override
        public void validateForm(LoadLibraryForm form, Errors errors)
        {
            if (form.getLibrary() == null || form.getLibrary().length == 0)
            {
                errors.reject(ERROR_MSG, "Specify a \"library\" to load.");
            }
        }

        @Override
        public Object execute(LoadLibraryForm form, BindException errors)
        {
            String[] requestLibraries = form.getLibrary();
            JSONObject libraries = new JSONObject();

            for (String library : requestLibraries)
            {
                if (!StringUtils.isBlank(library))
                {
                    ClientDependency cd = ClientDependency.fromPath(library);

                    // only allow libs
                    if (cd != null && ClientDependency.TYPE.lib.equals(cd.getPrimaryType()))
                    {
                        Set<String> dependencies = cd.getCssPaths(getContainer());
                        dependencies.addAll(PageFlowUtil.getExtJSStylesheets(getContainer(), Collections.singleton(cd)));
                        dependencies.addAll(cd.getJsPaths(getContainer()));
                        libraries.put(library, new JSONArray(dependencies));
                    }
                }
            }

            ApiSimpleResponse response = new ApiSimpleResponse("success", true);
            response.put("libraries", libraries);

            return response;
        }
    }


    // use of illegal filename chars is intentional
    private static final String TOKEN_PREFIX = "upload://";

    @RequiresNoPermission
    public static class StyleGuideAction extends SimpleViewAction<Object>
    {
        @Override
        public ModelAndView getView(Object o, BindException errors)
        {
            return new JspView<>("/org/labkey/core/view/styleGuide.jsp", o, errors);
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            root.addChild("LabKey Style Guide");
        }
    }

    @AdminConsoleAction(AdminOperationsPermission.class)
    public static class ConfigureReportsAndScriptsAction extends SimpleViewAction<Object>
    {
        @Override
        public ModelAndView getView(Object o, BindException errors)
        {
            return new JspView<>("/org/labkey/core/view/configReportsAndScripts.jsp");
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            setHelpTopic("configureScripting");
            urlProvider(AdminUrls.class).addAdminNavTrail(root, "Views and Scripting Configuration", getClass(), getContainer());
        }
    }

    /** The engine kinds the admin page can add, in Add menu order */
    @AdminConsoleAction(AdminOperationsPermission.class)
    public static class ScriptEngineKindsAction extends ReadOnlyApiAction<Object>
    {
        @Override
        public ApiResponse execute(Object o, BindException errors)
        {
            List<Map<String, Object>> kinds = ScriptEngineProviderRegistry.get().getRegistrations().stream()
                    .map(registration -> {
                        ScriptEngineProvider.Description description = registration.provider().describe();
                        ExternalScriptEngineDefinitionImpl def = new ExternalScriptEngineDefinitionImpl();
                        def.setType(registration.type());
                        def.setKind(registration.kind());
                        Map<String, Object> kind = new LinkedHashMap<>();
                        kind.put("type", registration.type().name());
                        kind.put("kind", registration.kind().name());
                        kind.put("menuLabel", description.menuLabel());
                        kind.put("runsOn", description.runsOn());
                        kind.put("editor", description.editor());
                        kind.put("available", description.available());
                        kind.put("template", description.template());
                        kind.put("supportedContexts", Arrays.stream(LabKeyScriptEngineManager.EngineContext.values())
                                .filter(context -> registration.provider().supportsContext(def, context))
                                .map(Enum::name)
                                .toList());
                        return kind;
                    })
                    .toList();

            return new ApiSimpleResponse("kinds", kinds);
        }
    }

    @AdminConsoleAction(AdminOperationsPermission.class)
    public static class ScriptEnginesSummaryAction extends ReadOnlyApiAction<Object>
    {
        @Override
        public ApiResponse execute(Object o, BindException errors)
        {
            List<Map<String, Object>> views = new ArrayList<>();

            LabKeyScriptEngineManager manager = LabKeyScriptEngineManager.get();

            for (ScriptEngineFactory factory : manager.getEngineFactories())
            {
                Map<String, Object> record = getScriptEngineBaseProperties(factory);

                if (factory instanceof ExternalScriptEngineFactory externalFactory)
                {
                    ExternalScriptEngineDefinition def = externalFactory.getDefinition();
                    ScriptEngineProvider provider = ScriptEngineProviderRegistry.get().get(def.getType(), def.getKind());

                    record.put("rowId", def.getRowId());
                    record.put("type", def.getType().name());
                    record.put("kind", def.getKind().name());
                    ScriptEngineProvider.Description description = provider != null ? provider.describe() : null;
                    record.put("runsOn", description != null ? description.runsOn() : def.getKind().name());
                    record.put("editor", description != null ? description.editor() : null);
                    record.put("available", provider != null && provider.isAvailable());

                    record.put("remote", def.getKind() != ExternalScriptEngineDefinition.EngineKind.LOCAL);

                    record.put("exePath", def.getExePath());
                    record.put("exeCommand", def.getExeCommand());
                    record.put("outputFileName", def.getOutputFileName());
                    record.put("pandocEnabled", String.valueOf(def.isPandocEnabled()));
                    record.put("sandboxed", String.valueOf(def.isSandboxed()));
                    record.put("defaultContexts", Arrays.stream(LabKeyScriptEngineManager.EngineContext.values())
                            .filter(context -> ScriptEngineManagerImpl.isSiteDefault(def, context))
                            .map(Enum::name)
                            .toList());
                    record.put("supportedContexts", Arrays.stream(LabKeyScriptEngineManager.EngineContext.values())
                            .filter(context -> ScriptEngineManagerImpl.supportsContext(def, context))
                            .map(Enum::name)
                            .toList());

                    if (provider != null)
                        provider.toJSON(def, record);
                }
                views.add(record);
            }
            return new ApiSimpleResponse("views", views);
        }
    }

    private static Map<String, Object> getScriptEngineBaseProperties(ScriptEngineFactory factory)
    {
        Map<String, Object> record = new HashMap<>();

        record.put("name", factory.getEngineName());
        record.put("extensions", StringUtils.join(factory.getExtensions(), ','));
        record.put("languageName", factory.getLanguageName());
        record.put("languageVersion", factory.getLanguageVersion());

        boolean isExternal = factory instanceof ExternalScriptEngineFactory;
        record.put("external", String.valueOf(isExternal));

        if (factory instanceof ScriptService)
        {
            record.put("languageVersionOptions", Arrays.stream(RhinoLanguageVersion.values())
                .map(v -> Map.of("value", String.valueOf(v.getVersion()), "label", v.getLabel(), "description", v.getDescription()))
                .toList());
        }

        LabKeyScriptEngineManager svc = LabKeyScriptEngineManager.get();
        record.put("enabled", String.valueOf(svc.isFactoryEnabled(factory)));

        return record;
    }

    @AdminConsoleAction(AdminOperationsPermission.class)
    public static class ScriptEnginesSaveAction extends MutatingApiAction<ExternalScriptEngineDefinitionImpl>
    {
        @Override
        public void validateForm(ExternalScriptEngineDefinitionImpl def, Errors errors)
        {
            // validate definition
            if (StringUtils.isEmpty(def.getName()))
                errors.rejectValue("name", ERROR_MSG, "The Name field cannot be empty");

            if (def.isExternal())
            {
                ScriptEngineManagerImpl.applyPythonType(def);
                ScriptEngineProvider provider = def.getType() != null ? ScriptEngineProviderRegistry.get().get(def.getType(), def.getKind()) : null;
                if (provider != null)
                    provider.validate(def, errors);
                else
                    errors.reject(ERROR_MSG, "Unsupported script engine: " + def.getType() + " " + def.getKind());

                SimpleFilter filter = new SimpleFilter();
                filter.addCondition(FieldKey.fromParts("name"), def.getName());
                if (def.getRowId() != null)
                    filter.addCondition(FieldKey.fromParts("rowid"), def.getRowId(), CompareType.NEQ);
                if (new TableSelector(CoreSchema.getInstance().getTableInfoReportEngines(), filter, null).exists())
                {
                    errors.rejectValue("Name", ERROR_MSG, "Unable to save duplicate engine name: " + def.getName());
                }

                if (provider != null && def.getDefaultContextsInput() != null)
                    validateSiteDefaults(def, def.getDefaultContextsInput(), errors);
                if (provider != null && def.getRowId() != null)
                    validateExistingMappings(def, errors);
            }
            else if (ScriptEngineManagerImpl.isRhino(def) && StringUtils.isNotBlank(def.getLanguageVersion()) && RhinoLanguageVersion.fromVersion(def.getLanguageVersion()) == null)
            {
                errors.rejectValue("languageVersion", ERROR_MSG, "Unsupported language version: " + def.getLanguageVersion());
            }
        }

        @Override
        public ApiResponse execute(ExternalScriptEngineDefinitionImpl def, BindException errors) throws Exception
        {
            LabKeyScriptEngineManager svc = LabKeyScriptEngineManager.get();
            if (def.isExternal())
                Objects.requireNonNull(ScriptEngineProviderRegistry.get().get(def.getType(), def.getKind())).beforeSave(def, getUser());

            // Saving a site default replaces the language's previous default in that context
            svc.saveDefinition(getUser(), def);
            return new ApiSimpleResponse("success", true);
        }

        private static void validateSiteDefaults(ExternalScriptEngineDefinitionImpl def, Set<LabKeyScriptEngineManager.EngineContext> contexts, Errors errors)
        {
            ScriptEngineManagerImpl mgr = (ScriptEngineManagerImpl) LabKeyScriptEngineManager.get();
            if (!contexts.isEmpty() && !def.isEnabled())
                errors.reject(ERROR_MSG, "A site default engine must be enabled.");

            for (LabKeyScriptEngineManager.EngineContext context : LabKeyScriptEngineManager.EngineContext.values())
            {
                boolean current = def.getRowId() != null && ScriptEngineManagerImpl.isSiteDefault(def, context);
                if (contexts.contains(context) && !current && !ScriptEngineManagerImpl.supportsContext(def, context))
                    errors.reject(ERROR_MSG, "'" + def.getName() + "' can't be the site default for " + contextLabel(context) + ".");
                else if (!contexts.contains(context) && current && mgr.hasOtherEngineOfLanguage(def))
                    errors.reject(ERROR_MSG, "'" + def.getName() + "' is the site default for " + contextLabel(context) + ". Make another engine the site default first.");
            }
        }

        // Reject edits that stop the engine running where a folder or the site default already uses it
        private static void validateExistingMappings(ExternalScriptEngineDefinitionImpl def, Errors errors)
        {
            ExternalScriptEngineDefinition stored = LabKeyScriptEngineManager.get().getEngineDefinitions().stream()
                    .filter(e -> Objects.equals(e.getRowId(), def.getRowId()))
                    .findFirst().orElse(null);
            if (stored == null)
                return;

            Set<LabKeyScriptEngineManager.EngineContext> defaults = def.getDefaultContextsInput();
            for (LabKeyScriptEngineManager.EngineContext context : LabKeyScriptEngineManager.EngineContext.values())
            {
                boolean keepsSiteDefault = defaults == null || defaults.contains(context);
                if (ScriptEngineManagerImpl.supportsContext(stored, context) && !ScriptEngineManagerImpl.supportsContext(def, context) && ScriptEngineManagerImpl.isMapped(def, context, keepsSiteDefault))
                    errors.reject(ERROR_MSG, "'" + def.getName() + "' is used for " + contextLabel(context) + " and can't run them with these settings.");
            }
        }

        private static String contextLabel(LabKeyScriptEngineManager.EngineContext context)
        {
            return switch (context)
            {
                case report -> "reports";
                case transform -> "transform scripts";
                case pipeline -> "pipelines";
            };
        }
    }

    @RequiresPermission(ReadPermission.class) // platform developer perm will be checked below
    public static class GetScriptEngineForExtensionAction extends ReadOnlyApiAction<HasScriptEngineForExtensionForm>
    {
        @Override
        public Object execute(HasScriptEngineForExtensionForm form, BindException errors) throws Exception
        {
            if (!getUser().isPlatformDeveloper())
                throw new UnauthorizedException();

            if (form.getExetension() != null)
            {
                String extension = form.getExetension();
                if (extension.startsWith("."))
                    extension = extension.substring(1);

                // called by the assay designer UI
                ScriptEngine engine = LabKeyScriptEngineManager.get().getEngineByExtension(getContainer(), extension, LabKeyScriptEngineManager.EngineContext.transform);
                if (engine != null)
                    return getScriptEngineBaseProperties(engine.getFactory());
                throw new NotFoundException("Script engine for the extension '" + form.getExetension() + "' has not been registered.");
            }
            throw new IllegalArgumentException("No file extension provided.");
        }
    }

    public static class HasScriptEngineForExtensionForm
    {
        private String _extension;

        public void setExtension(String extension)
        {
            _extension = extension;
        }

        public String getExetension()
        {
            return _extension;
        }
    }

    @RequiresNoPermission
    @AllowedDuringUpgrade
    public static class DismissWarningsAction extends MutatingApiAction<Object>
    {
        @Override
        public Object execute(Object o, BindException errors)
        {
            HttpSession session = getViewContext().getRequest().getSession(true);
            session.setAttribute(SESSION_WARNINGS_BANNER_KEY, false);
            return success();
        }
    }

    /**
     * This action doesn't require any permissions, as the call to WarningService.getWarnings()
     * only returns warnings appropriate for the user/guest
     */
    @RequiresNoPermission
    @AllowedDuringUpgrade
    public static class DisplayWarningsAction extends MutatingApiAction<Object>
    {
        @Override
        public ApiResponse execute(Object o, BindException errors)
        {
            // Reset Session Attribute so warnings will display on next page load
            ViewContext context = getViewContext();
            HttpSession session = context.getRequest().getSession(true);
            session.setAttribute(SESSION_WARNINGS_BANNER_KEY, true);

            JSONObject json = new JSONObject();
            json.put("success", true);

            // Collect server-side warnings
            Warnings warnings = WarningService.get().getWarnings(context);

            if (!warnings.isEmpty())
            {
                // Send warnings content for optional client-side consumption
                json.put("warningsHtml", WarningService.get().getWarningsHtml(warnings, context).toString());
            }

            return new ApiSimpleResponse(json);
        }
    }

    @RequiresLogin
    public static class WebSocketConnectionAction extends MutatingApiAction<WebSocketConnectionForm>
    {
        @Override
        public Object execute(WebSocketConnectionForm form, BindException errors)
        {
            WebSocketConnectionManager.getInstance().incrementCounter(form.isConnected());
            return success();
        }
    }

    public static class WebSocketConnectionForm
    {
        private boolean _connected;

        public boolean isConnected()
        {
            return _connected;
        }

        public void setConnected(boolean connected)
        {
            _connected = connected;
        }
    }

    @AdminConsoleAction(AdminOperationsPermission.class)
    public static class ScriptEnginesDeleteAction extends MutatingApiAction<ExternalScriptEngineDefinitionImpl>
    {
        @Override
        public ApiResponse execute(ExternalScriptEngineDefinitionImpl def, BindException errors)
        {
            ApiSimpleResponse response = new ApiSimpleResponse();
            LabKeyScriptEngineManager svc = LabKeyScriptEngineManager.get();
            ExternalScriptEngineDefinition savedDef = svc.getEngineDefinition(def.getRowId(), def.getType());
            if (savedDef != null)
            {
                if (svc instanceof ScriptEngineManagerImpl impl && impl.isProtectedSiteDefault(savedDef))
                {
                    errors.reject(ERROR_MSG, "The engine '" + savedDef.getName() + "' is a site default; make another engine the default before deleting it");
                    return null;
                }
                svc.deleteDefinition(getUser(), savedDef);
                response.put("success", true);
            }
            else
                response.put("success", false);
            return response;
        }
    }

    public static class TestCase extends AbstractActionPermissionTest
    {
        @Override
        @Test
        public void testActionPermissions()
        {
            User user = TestContext.get().getUser();
            assertTrue(user.hasSiteAdminPermission());

            CoreController controller = new CoreController();

            // @RequiresPermission(ReadPermission.class)
            assertForReadPermission(user, false,
                    new ProjectsAction(),
                    new DownloadFileLinkAction(),
                    new GetExtContainerTreeAction(),
                    new GetExtSecurityContainerTreeAction(),
                    new GetExtMWBContainerTreeAction(),
                    new GetExtContainerAdminTreeAction(),
                    new GetFolderTypesAction(),
                    new SaveModulePropertiesAction(),
                    new GetContainerInfoAction(),
                    new GetRegisteredFolderWritersAction(),
                controller.new GetRegisteredFolderImportersAction()
            );

            // @RequiresPermission(InsertPermission.class)
            assertForInsertPermission(user,
                    new CreateContainerAction(),
                    new CreateWorkbookAction()
            );

            // @RequiresPermission(UpdatePermission.class)
            assertForUpdateOrDeletePermission(user,
                    new UpdateDescriptionAction(),
                    new UpdateTitleAction(),
                    new GetModulePropertiesAction()
            );

            // @RequiresPermission(DeletePermission.class)
            assertForUpdateOrDeletePermission(user,
                    new DeleteContainerAction()
            );

            // @RequiresPermission(AdminPermission.class)
            assertForAdminPermission(user,
                    new MoveContainerAction(),
                    new MoveWorkbooksAction(),
                    new GetContainerTreeRootInfoAction(),
                    new MoveWorkbookAction()
            );
        }
    }

    public class ManageQCStatesBean extends AbstractManageQCStatesBean
    {
        ManageQCStatesBean(ActionURL returnUrl)
        {
            super(returnUrl);
            _qcStateHandler = new CoreQCStateHandler();
            _manageAction = new ManageQCStatesAction();
            _deleteAction = DeleteQCStateAction.class;
            _noun = "assay";
            _dataNoun = "assay";
        }
    }

    public static class ManageQCStatesForm extends AbstractManageDataStatesForm
    {
        private Long _defaultQCState;
        private boolean _requireCommentOnQCStateChange;

        public Long getDefaultQCState()
        {
            return _defaultQCState;
        }

        public void setDefaultQCState(Long defaultQCState)
        {
            _defaultQCState = defaultQCState;
        }

        public boolean isRequireCommentOnQCStateChange()
        {
            return _requireCommentOnQCStateChange;
        }

        public void setRequireCommentOnQCStateChange(boolean requireCommentOnQCStateChange)
        {
            _requireCommentOnQCStateChange = requireCommentOnQCStateChange;
        }
    }

    @RequiresPermission(AdminPermission.class)
    public class ManageQCStatesAction extends AbstractManageQCStatesAction<ManageQCStatesForm>
    {
        public ManageQCStatesAction()
        {
            super(new CoreQCStateHandler(), ManageQCStatesForm.class);
        }

        @Override
        public boolean hasQcStateDefaultsPanel()
        {
            return true;
        }

        @Override
        public HtmlString getQcStateDefaultsPanel(Container container, DataStateHandler<ManageQCStatesForm> qcStateHandlerAbstract)
        {
            CoreQCStateHandler qcStateHandler = (CoreQCStateHandler)qcStateHandlerAbstract;

            HtmlStringBuilder panelHtml = HtmlStringBuilder.of();
            panelHtml.unsafeAppend("  <table class=\"lk-fields-table\">");
            panelHtml.unsafeAppend("      <tr>");
            panelHtml.unsafeAppend("          <td colspan=\"2\">These settings allow different default QC states depending on data source.");
            panelHtml.unsafeAppend("              If set, all imported data without an explicit QC state will have the selected state automatically assigned.</td>");
            panelHtml.unsafeAppend("      </tr>");
            panelHtml.unsafeAppend("      <tr>");
            panelHtml.unsafeAppend("          <th align=\"right\" width=\"300px\">Default QC state:</th>");
            panelHtml.append(getQcStateHtml(container, qcStateHandler, "defaultQCState", qcStateHandler.getDefaultQCState(container)));
            panelHtml.unsafeAppend("      </tr>");
            panelHtml.unsafeAppend("  </table>");

            return panelHtml.getHtmlString();
        }

        @Override
        public boolean hasDataVisibilityPanel()
        {
            return false;
        }

        @Override
        public HtmlString getDataVisibilityPanel(Container container, DataStateHandler<ManageQCStatesForm> qcStateHandler)
        {
            throw new IllegalStateException("This action does not support a data visibility panel.");
        }

        @Override
        public boolean hasRequiresCommentPanel()
        {
            return true;
        }

        @Override
        public HtmlString getRequiresCommentPanel(Container container, DataStateHandler<ManageQCStatesForm> qcStateHandler)
        {
            HtmlStringBuilder panelHtml = HtmlStringBuilder.of();
            panelHtml.unsafeAppend("  <table class=\"lk-fields-table\">");
            panelHtml.unsafeAppend("      <tr>");
            panelHtml.unsafeAppend("          <td colspan=\"2\">This setting determines whether a comment is required when updating an assay run QC state.");
            panelHtml.unsafeAppend("      </tr>");
            panelHtml.unsafeAppend("      <tr>");
            panelHtml.unsafeAppend("          <th align=\"right\" width=\"300px\">Require Comment on QC State Change:</th>");
            panelHtml.unsafeAppend("          <td>");
            panelHtml.unsafeAppend("              <select name=\"requireCommentOnQCStateChange\">");
            panelHtml.unsafeAppend("                  <option value=\"false\">No</option>");
            String selectedText = (qcStateHandler.isRequireCommentOnQCStateChange(container)) ? " selected" : "";
            panelHtml.unsafeAppend("                  <option value=\"true\"").append(selectedText).unsafeAppend(">Yes</option>");
            panelHtml.unsafeAppend("              </select>");
            panelHtml.unsafeAppend("          </td>");
            panelHtml.unsafeAppend("      </tr>");
            panelHtml.unsafeAppend("  </table>");

            return panelHtml.getHtmlString();
        }

        @Override
        public ModelAndView getView(ManageQCStatesForm manageQCStatesForm, boolean reshow, BindException errors)
        {
            // currently only assays support management of QC states (outside of study)
            if (AssayQCService.getProvider().supportsQC())
            {
                return new JspView<>("/org/labkey/api/qc/view/manageQCStates.jsp",
                        new ManageQCStatesBean(manageQCStatesForm.getReturnActionURL()), errors);
            }
            else
            {
                return new HtmlView(HtmlString.of("An Assay QC provider is not configured for this server."));
            }
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            setHelpTopic("manageQC");
            root.addChild("Manage Assay QC States");
        }

        @Override
        public URLHelper getSuccessURL(ManageQCStatesForm manageQCStatesForm)
        {
            return getSuccessURL(manageQCStatesForm, ManageQCStatesAction.class, ProjectController.BeginAction.class);  // TODO: fix last class
        }
    }

    @RequiresPermission(AdminPermission.class)
    public class DeleteQCStateAction extends AbstractDeleteDataStateAction
    {
        public DeleteQCStateAction()
        {
            super();
            _dataStateHandler = new CoreQCStateHandler();
        }

        @Override
        public ActionURL getSuccessURL(DeleteDataStateForm form)
        {
            ActionURL returnUrl = new ActionURL(ManageQCStatesAction.class, getContainer());
            if (form.getManageReturnUrl() != null)
                returnUrl.addParameter(ActionURL.Param.returnUrl, form.getManageReturnUrl());
            return returnUrl;
        }
    }

    public static class TransformWikiForm
    {
        private String _body;
        private String _fromFormat;
        private String _toFormat;

        public String getBody()
        {
            return _body;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setBody(String body)
        {
            _body = body;
        }

        public String getFromFormat()
        {
            return _fromFormat;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setFromFormat(String fromFormat)
        {
            _fromFormat = fromFormat;
        }

        public String getToFormat()
        {
            return _toFormat;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setToFormat(String toFormat)
        {
            _toFormat = toFormat;
        }
    }

    @SuppressWarnings("unused") // Called from JavaScript: discuss.js, wikiEdit.js
    @RequiresPermission(ReadPermission.class)
    public static class TransformWikiAction extends MutatingApiAction<TransformWikiForm>
    {
        @Override
        public ApiResponse execute(TransformWikiForm form, BindException errors)
        {
            ApiSimpleResponse response = new ApiSimpleResponse();
            String newBody = form.getBody();

            if (WikiRendererType.HTML.name().equals(form.getToFormat()))
            {
                WikiRendererType fromType = WikiRendererType.valueOf(form.getFromFormat());
                newBody = WikiRenderingService.get().getFormattedHtml(fromType, newBody, null).toString();
            }

            response.put("toFormat", form.getToFormat());
            response.put("fromFormat", form.getFromFormat());
            response.put("body", newBody);

            return response;
        }
    }

    @RequiresLogin
    public static class IncrementClientSideMetricCountAction extends MutatingApiAction<ClientSideMetricForm>
    {
        @Override
        public void validateForm(ClientSideMetricForm form, Errors errors)
        {
            if (StringUtils.isEmpty(form.getFeatureArea()) || StringUtils.isEmpty(form.getMetricName()))
                errors.reject(ERROR_MSG, "Must provide both a featureArea and metricName.");
        }

        @Override
        public ApiResponse execute(ClientSideMetricForm form, BindException errors)
        {
            ApiSimpleResponse response = new ApiSimpleResponse();
            String featureArea = form.getFeatureArea();
            String metricName = form.getMetricName();
            response.put("featureArea", featureArea);
            response.put("metricName", metricName);
            response.put("count", SimpleMetricsService.get().increment(CoreModule.CORE_MODULE_NAME, featureArea, metricName));
            return response;
        }
    }

    public static class ClientSideMetricForm
    {
        private String _featureArea;
        private String _metricName;

        public String getFeatureArea()
        {
            return _featureArea;
        }

        public void setFeatureArea(String featureArea)
        {
            _featureArea = featureArea;
        }

        public String getMetricName()
        {
            return _metricName;
        }

        public void setMetricName(String metricName)
        {
            _metricName = metricName;
        }
    }

    public static class ChatHistoryForm
    {
        private String _conversationId;

        public String getConversationId()
        {
            return _conversationId;
        }

        public void setConversationId(String conversationId)
        {
            _conversationId = conversationId;
        }
    }

    private static final String HIDDEN_CHAT_MESSAGE = "This message was sent from a folder you no longer have permission to see.";

    /** Matches the client's ChatMessage, which shows an error as an assistant message. */
    private static JSONObject toChatMessage(ChatHistoryService.ChatSnippet snippet)
    {
        JSONObject message = new JSONObject()
                .put("id", String.valueOf(snippet.rowId()))
                .put("timestamp", snippet.created().getTime());
        if (snippet.hidden())
        {
            message.put("hidden", true);
            return switch (snippet.role())
            {
                case user -> message.put("role", "user").put("text", HIDDEN_CHAT_MESSAGE);
                case assistant -> message.put("role", "assistant").put("segments", new JSONArray().put(new JSONObject(Map.of("type", "html", "html", "<p>" + HIDDEN_CHAT_MESSAGE + "</p>"))));
                case error -> message.put("role", "assistant").put("error", HIDDEN_CHAT_MESSAGE);
            };
        }
        return switch (snippet.role())
        {
            case user -> message.put("role", "user").put("text", snippet.content());
            case assistant -> message.put("role", "assistant").put("segments", new JSONArray(snippet.content()));
            case error -> message.put("role", "assistant").put("error", snippet.content());
        };
    }

    @RequiresLogin
    @RequiresPermission(ReadPermission.class)
    public static class GetChatHistoryAction extends ReadOnlyApiAction<ChatHistoryForm>
    {
        @Override
        public void validateForm(ChatHistoryForm form, Errors errors)
        {
            if (!OptionalFeatureService.get().isFeatureEnabled(McpService.ENABLE_LABKEY_ASSISTANT))
                errors.reject(ERROR_GENERIC, "LabKey Assistant is not enabled.");
            else if (!McpService.get().isAIFeaturesReady())
                errors.reject(ERROR_MSG, "Agent actions are not available.");
            else if (!GUID.isGUID(form.getConversationId()))
                errors.rejectValue("conversationId", ERROR_MSG, "Invalid conversationId");
        }

        @Override
        public Object execute(ChatHistoryForm form, BindException errors)
        {
            HttpSession session = getViewContext().getSession();
            GUID conversationId = new GUID(form.getConversationId());
            String agentName = McpService.get().getIssuingAgentName(session, conversationId);
            // Stale rows are left to the session listener
            if (null == agentName || !McpService.get().isConversationOpen(session, agentName, conversationId))
                throw new NotFoundException("Conversation not found");

            List<ChatHistoryService.ChatSnippet> snippets = ChatHistoryService.get().getChatHistory(getUser(), conversationId);
            if (snippets.isEmpty())
                throw new NotFoundException("Conversation not found");

            return new JSONObject()
                    .put("success", true)
                    .put("conversationId", conversationId)
                    .put("messages", new JSONArray(snippets.stream().map(CoreController::toChatMessage).toList()));
        }
    }

    @RequiresPermission(ReadPermission.class)
    public static class GetCustomLabelsAction extends ReadOnlyApiAction<CustomLabelForm>
    {
        @Override
        public Object execute(CustomLabelForm form, BindException errors)
        {
            ApiSimpleResponse response = new ApiSimpleResponse();
            response.put("labels", CustomLabelService.get().getCustomLabels(getContainer()));
            response.put("success", true);
            return response;
        }
    }

    @RequiresPermission(AdminPermission.class)
    public static class CustomLabelsAction extends MutatingApiAction<CustomLabelForm>
    {
        CustomLabelProvider _customLabelProvider;
        @Override
        public void validateForm(CustomLabelForm form, Errors errors)
        {
            if (StringUtils.isEmpty(form.getProvider()))
                errors.reject(ERROR_MSG, "Label provider cannot be empty");

            _customLabelProvider = CustomLabelService.get().getCustomLabelProvider(form.getProvider());
            if (_customLabelProvider == null)
                errors.reject(ERROR_MSG, "Label provider not found for: " + form.getProvider());
        }

        @Override
        public Object execute(CustomLabelForm form, BindException errors)
        {
            ApiSimpleResponse response = new ApiSimpleResponse();
            String mode = form.getMode();
            boolean isReset = "reset".equalsIgnoreCase(mode);
            if (isReset)
                _customLabelProvider.resetLabels(getContainer(), getUser());
            else
            {
                try
                {
                    HashMap<String, String> labels = JsonUtil.DEFAULT_MAPPER.readValue(form.getLabelsJson(), HashMap.class);
                    _customLabelProvider.saveLabels(labels, getContainer(), getUser());
                }
                catch (Exception e)
                {
                    errors.reject(ERROR_GENERIC, e.getMessage());
                    return null;
                }
            }

            response.put("success", true);
            return response;
        }
    }

    public static class CustomLabelForm
    {
        private String _mode;
        private String _provider;
        private String _labelsJson;

        public String getMode()
        {
            return _mode;
        }

        public void setMode(String mode)
        {
            _mode = mode;
        }

        public String getLabelsJson()
        {
            return _labelsJson;
        }

        public void setLabelsJson(String labelsJson)
        {
            _labelsJson = labelsJson;
        }

        public String getProvider()
        {
            return _provider;
        }

        public void setProvider(String provider)
        {
            _provider = provider;
        }

    }

    // Called by various client components to ensure safe redirects, GitHub Issue #1023. This action redirects to
    // local URLs only, never to an external site, even if the host is on the "Allowed External Redirect Hosts" list.
    // Why is this safe? First, ActionURL is guaranteed to be a local URL (schema, host, and port are always taken
    // from local AppProps, even if an absolute URL is requested via getURIString() or similar). Second,
    // SimpleRedirectAction throws RedirectException which also guarantees local redirects (instances of that class
    // always use getLocalURIString()).
    @SuppressWarnings("unused")
    @RequiresNoPermission
    public static class SafeRedirectAction extends SimpleRedirectAction<ReturnUrlForm>
    {
        @Override
        public ActionURL getRedirectURL(ReturnUrlForm form) throws Exception
        {
            return form.getReturnActionURL(AppProps.getInstance().getHomePageActionURL());
        }
    }

    public static class MoveContainerTestCase extends Assert
    {
        private static final String FOLDER_NAME = "MoveContainerFolder";
        private static final String NEW_PARENT = "NewParent";
        private static final ValidEmail TEST_EMAIL;

        static
        {
            try
            {
                TEST_EMAIL = new ValidEmail("testMove@myDomain.com");
            }
            catch (ValidEmail.InvalidEmailException e)
            {
                throw new RuntimeException(e);
            }
        }

        @Test
        public void testMoveContainer() throws Exception
        {
            doCleanup();

            User adminUser = TestContext.get().getUser();
            Container junit = JunitUtil.getTestContainer();
            Container folder = ContainerManager.createContainer(junit, FOLDER_NAME, adminUser);
            Container newParent = ContainerManager.createContainer(junit, NEW_PARENT, adminUser);

            NewUserStatus newUserStatus = SecurityManager.addUser(TEST_EMAIL, null);
            User nonAdminUser = newUserStatus.getUser();
            // Create and save a new, non-empty policy for the folder so it doesn't inherit permissions
            MutableSecurityPolicy policy = new MutableSecurityPolicy(folder.getPolicy());
            policy.addRoleAssignment(nonAdminUser, ReaderRole.class);
            SecurityPolicyManager.savePolicyForTests(policy, adminUser);

            // Admin permissions nowhere... should fail
            moveFolder(nonAdminUser, folder, newParent, HttpServletResponse.SC_FORBIDDEN);

            // Give nonAdminUser admin permission in just the folder being moved and try again (should fail)
            policy = new MutableSecurityPolicy(folder.getPolicy());
            policy.addRoleAssignment(nonAdminUser, FolderAdminRole.class);
            SecurityPolicyManager.savePolicyForTests(policy, adminUser);
            moveFolder(nonAdminUser, folder, newParent, HttpServletResponse.SC_FORBIDDEN);

            // Give nonAdminUser admin permission in the new parent as well and try again (should still fail)
            MutableSecurityPolicy newParentPolicy = new MutableSecurityPolicy(newParent);
            newParentPolicy.addRoleAssignment(nonAdminUser, FolderAdminRole.class);
            SecurityPolicyManager.savePolicyForTests(newParentPolicy, adminUser);
            moveFolder(nonAdminUser, folder, newParent, HttpServletResponse.SC_FORBIDDEN);

            // Give nonAdminUser admin permission in the folder's current parent and try again (should now succeed)
            policy = new MutableSecurityPolicy(folder.getParent().getPolicy());
            policy.addRoleAssignment(nonAdminUser, FolderAdminRole.class);
            SecurityPolicyManager.savePolicyForTests(policy, adminUser);
            moveFolder(nonAdminUser, folder, newParent, HttpServletResponse.SC_OK);
            folder = ContainerManager.getForId(folder.getId()); // Refresh its path
            assertNotNull(folder);
            assertEquals(junit.getPath() + "/" + NEW_PARENT + "/" + FOLDER_NAME, folder.getPath());
            // Should be able to move it back
            moveFolder(nonAdminUser, folder, junit, HttpServletResponse.SC_OK);
            folder = ContainerManager.getForId(folder.getId()); // Refresh its path
            assertNotNull(folder);
            assertEquals(junit.getPath() + "/" + FOLDER_NAME, folder.getPath());

            // Happy path -- admin user should be able to move folder to new parent and back
            moveFolder(adminUser, folder, newParent, HttpServletResponse.SC_OK);
            folder = ContainerManager.getForId(folder.getId()); // Refresh its path
            assertNotNull(folder);
            assertEquals(junit.getPath() + "/" + NEW_PARENT + "/" + FOLDER_NAME, folder.getPath());
            moveFolder(adminUser, folder, junit, HttpServletResponse.SC_OK);
            folder = ContainerManager.getForId(folder.getId()); // Refresh its path
            assertNotNull(folder);
            assertEquals(junit.getPath() + "/" + FOLDER_NAME, folder.getPath());
        }

        private void moveFolder(User user, Container folder, Container newParent, int expectedResponseCode) throws Exception
        {
            JSONObject json = new JSONObject().put("container", folder.getId()).put("parent", newParent.getId());
            HttpServletRequest request = ViewServlet.mockRequest(RequestMethod.POST.name(), new ActionURL(MoveContainerAction.class, folder), user, Map.of("Content-Type", "application/json"), json.toString());
            MockHttpServletResponse response = ViewServlet.mockDispatch(request, null);
            assertEquals("Unexpected response code", expectedResponseCode, response.getStatus());
        }

        private static void doCleanup() throws Exception
        {
            Container folder = ContainerManager.getForPath(JunitUtil.getTestContainer().getPath() + "/" + FOLDER_NAME);
            if (folder != null)
            {
                ContainerManager.deleteAll(folder, TestContext.get().getUser());
            }

            Container newParent = ContainerManager.getForPath(JunitUtil.getTestContainer().getPath() + "/" + NEW_PARENT);
            if (newParent != null)
            {
                ContainerManager.deleteAll(newParent, TestContext.get().getUser());
            }

            User u = UserManager.getUser(TEST_EMAIL);
            if (u != null)
                UserManager.deleteUser(u.getUserId());
        }
    }
}
