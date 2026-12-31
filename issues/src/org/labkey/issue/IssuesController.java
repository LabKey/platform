/*
 * Copyright (c) 2004-2026 Fred Hutchinson Cancer Research Center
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

package org.labkey.issue;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.lang3.BooleanUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.labkey.api.action.ApiResponse;
import org.labkey.api.action.ApiSimpleResponse;
import org.labkey.api.action.BaseViewAction;
import org.labkey.api.action.FormViewAction;
import org.labkey.api.action.HasBindParameters;
import org.labkey.api.action.HasViewContext;
import org.labkey.api.action.Marshal;
import org.labkey.api.action.Marshaller;
import org.labkey.api.action.MutatingApiAction;
import org.labkey.api.action.ReadOnlyApiAction;
import org.labkey.api.action.ReturnUrlForm;
import org.labkey.api.action.SimpleApiJsonForm;
import org.labkey.api.action.SimpleRedirectAction;
import org.labkey.api.action.SimpleViewAction;
import org.labkey.api.action.SpringActionController;
import org.labkey.api.admin.notification.NotificationService;
import org.labkey.api.attachments.Attachment;
import org.labkey.api.attachments.AttachmentFile;
import org.labkey.api.attachments.AttachmentParent;
import org.labkey.api.attachments.AttachmentService;
import org.labkey.api.attachments.BaseDownloadAction;
import org.labkey.api.attachments.SpringAttachmentFile;
import org.labkey.api.collections.CaseInsensitiveHashMap;
import org.labkey.api.collections.CaseInsensitiveHashSet;
import org.labkey.api.data.BeanViewForm;
import org.labkey.api.data.ColumnHeaderType;
import org.labkey.api.data.ColumnInfo;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.DataRegion;
import org.labkey.api.data.DataRegionSelection;
import org.labkey.api.data.DbScope;
import org.labkey.api.data.NormalContainerType;
import org.labkey.api.data.ObjectFactory;
import org.labkey.api.data.PHI;
import org.labkey.api.data.RenderContext;
import org.labkey.api.data.Results;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.TSVGridWriter;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TableSelector;
import org.labkey.api.exp.property.Domain;
import org.labkey.api.exp.property.DomainProperty;
import org.labkey.api.issues.AbstractIssuesListDefDomainKind;
import org.labkey.api.issues.Issue;
import org.labkey.api.issues.IssueDetailHeaderLinkProvider;
import org.labkey.api.issues.IssueService;
import org.labkey.api.issues.IssuesDomainKindProperties;
import org.labkey.api.issues.IssuesListDefService;
import org.labkey.api.issues.IssuesSchema;
import org.labkey.api.issues.IssuesUrls;
import org.labkey.api.module.Module;
import org.labkey.api.module.ModuleHtmlView;
import org.labkey.api.module.ModuleLoader;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.QueryAction;
import org.labkey.api.query.QueryForm;
import org.labkey.api.query.QueryService;
import org.labkey.api.query.QueryUpdateService;
import org.labkey.api.query.QueryView;
import org.labkey.api.query.UserSchema;
import org.labkey.api.query.ValidationException;
import org.labkey.api.search.SearchResultTemplate;
import org.labkey.api.search.SearchScope;
import org.labkey.api.search.SearchService;
import org.labkey.api.search.SearchUrls;
import org.labkey.api.security.Group;
import org.labkey.api.security.RequiresLogin;
import org.labkey.api.security.RequiresPermission;
import org.labkey.api.security.SecurityManager;
import org.labkey.api.security.User;
import org.labkey.api.security.UserManager;
import org.labkey.api.security.permissions.AbstractContainerScopingTest;
import org.labkey.api.security.permissions.AdminPermission;
import org.labkey.api.security.permissions.DeletePermission;
import org.labkey.api.security.permissions.InsertPermission;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.security.permissions.UpdatePermission;
import org.labkey.api.security.roles.EditorRole;
import org.labkey.api.security.roles.FolderAdminRole;
import org.labkey.api.security.roles.OwnerRole;
import org.labkey.api.security.roles.ReaderRole;
import org.labkey.api.security.roles.RoleManager;
import org.labkey.api.security.roles.SubmitterRole;
import org.labkey.api.util.ButtonBuilder;
import org.labkey.api.util.CSRFUtil;
import org.labkey.api.util.DOM;
import org.labkey.api.util.GUID;
import org.labkey.api.util.HtmlString;
import org.labkey.api.util.InputBuilder;
import org.labkey.api.util.JsonUtil;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.Pair;
import org.labkey.api.util.TestContext;
import org.labkey.api.util.URLHelper;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.HtmlView;
import org.labkey.api.view.HttpView;
import org.labkey.api.view.JspView;
import org.labkey.api.view.NavTree;
import org.labkey.api.view.NotFoundException;
import org.labkey.api.view.RedirectException;
import org.labkey.api.view.UnauthorizedException;
import org.labkey.api.view.ViewContext;
import org.labkey.api.view.ViewServlet;
import org.labkey.api.view.WebPartView;
import org.labkey.api.view.template.PageConfig;
import org.labkey.api.writer.ContainerUser;
import org.labkey.issue.actions.DeleteIssueListAction;
import org.labkey.issue.actions.GetRelatedFolder;
import org.labkey.issue.actions.InsertIssueDefAction;
import org.labkey.issue.actions.IssueValidation;
import org.labkey.issue.actions.ValidateIssueDefNameAction;
import org.labkey.issue.model.CommentAttachmentParent;
import org.labkey.issue.model.CustomColumn;
import org.labkey.issue.model.IssueListDef;
import org.labkey.issue.model.IssueManager;
import org.labkey.issue.model.IssueObject;
import org.labkey.issue.model.IssueObject.CommentObject;
import org.labkey.issue.model.IssuePage;
import org.labkey.issue.query.IssueDefDomainKind;
import org.labkey.issue.query.IssuesQuerySchema;
import org.labkey.issue.view.IssuesListView;
import org.springframework.beans.MutablePropertyValues;
import org.springframework.beans.PropertyValues;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.util.LinkedCaseInsensitiveMap;
import org.springframework.validation.BindException;
import org.springframework.validation.Errors;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.Controller;

import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static org.labkey.api.util.DOM.at;

public class IssuesController extends SpringActionController
{
    private static final Logger _log = LogManager.getLogger(IssuesController.class);
    private static final String helpTopic = "issues";
    private static final DefaultActionResolver _actionResolver = new DefaultActionResolver(
        IssuesController.class,
        GetRelatedFolder.class,
        InsertIssueDefAction.class,
        ValidateIssueDefNameAction.class,
        DeleteIssueListAction.class
    );

    public IssuesController()
    {
        setActionResolver(_actionResolver);
    }

    public static class IssuesUrlsImpl implements IssuesUrls
    {
        @Override
        public ActionURL getDetailsURL(Container c)
        {
            return new ActionURL(DetailsAction.class, c);
        }

        @Override
        public ActionURL getInsertURL(Container c, String issueDefName)
        {
            ActionURL url = new ActionURL(InsertAction.class, c);
            url.addParameter("issueDefName", issueDefName);
            return url;
        }

        @Override
        public ActionURL getListURL(Container c, String issueDefName)
        {
            ActionURL url = new ActionURL(ListAction.class, c);
            url.addParameter("issueDefName", issueDefName);
            return url;
        }
    }


    public static ActionURL getDetailsURL(Container c, Integer issueId, boolean print)
    {
        ActionURL url = new ActionURL(DetailsAction.class, c);

        if (print)
            url.addParameter(ActionURL.Param._print, "1");

        if (null != issueId)
            url.addParameter("issueId", issueId.toString());

        return url;
    }


    @Override
    public PageConfig defaultPageConfig()
    {
        PageConfig config = super.defaultPageConfig();
        config.setHelpTopic(helpTopic);

        String templateHeader = getViewContext().getRequest().getHeader("X-TEMPLATE");
        if (!StringUtils.isEmpty(templateHeader))
        {
            try { config.setTemplate(PageConfig.Template.valueOf(templateHeader)); } catch (IllegalArgumentException x) { /* */ }
        }

        return config;
    }

    /**
     * @param redirect if the issue isn't in this container, whether to redirect the browser to same URL except in the
     * issue's parent container
     * @throws RedirectException if the issue lives in another container and the user has at least read permission to it
     */
    private IssueObject getIssue(int issueId, boolean redirect) throws RedirectException
    {
        IssueObject result = IssueManager.getIssue(redirect ? null : getContainer(), getUser(), issueId);
        // See if it's from a different container
        if (result != null && redirect && !result.getContainerId().equals(getContainer().getId()))
        {
            Container issueContainer = ContainerManager.getForId(result.getContainerId());
            // Make sure the user has read permission before redirecting
            if (issueContainer.hasPermission(getUser(), ReadPermission.class))
            {
                ActionURL url = getViewContext().getActionURL().clone();
                url.setContainer(issueContainer);
                throw new RedirectException(url);
            }
            return null;
        }
        return result;
    }


    private ActionURL issueURL(Class<? extends Controller> action)
    {
        return new ActionURL(action, getContainer());
    }


    public static ActionURL issueURL(Container c, Class<? extends Controller> action)
    {
        return new ActionURL(action, c);
    }


    @RequiresPermission(ReadPermission.class)
    public static class BeginAction extends SimpleViewAction<Object>
    {
        @Override
        public ModelAndView getView(Object o, BindException errors)
        {
            if (IssueManager.getIssueListDefs(getContainer()).size() > 1)
            {
                ActionURL url = QueryService.get().urlFor(getUser(), getContainer(), QueryAction.executeQuery, "issues", IssuesQuerySchema.TableType.IssueListDef.name());
                return HttpView.redirect(url);
            }
            else
                return HttpView.redirect(getListURL(getContainer()));
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            root.addChild("Issues", getListURL(getContainer()));
        }
    }

    public static ActionURL getListURL(Container c)
    {
        ActionURL url = new ActionURL(ListAction.class, c);
        url.addParameter(DataRegion.LAST_FILTER_PARAM, "true");
        return url;
    }


    @RequiresPermission(ReadPermission.class)
    public class ListAction extends SimpleViewAction<ListForm>
    {
        public ListAction() {}

        public ListAction(ViewContext ctx)
        {
            setViewContext(ctx);
        }

        @Override
        public ModelAndView getView(IssuesController.ListForm form, BindException errors)
        {
            String issueDefName = getViewContext().getActionURL().getParameter(IssuesListView.ISSUE_LIST_DEF_NAME);
            if (issueDefName == null)
                issueDefName = IssueManager.getDefaultIssueListDefName(getContainer());

            IssueListDef issueListDef = IssueManager.getIssueListDef(getContainer(), issueDefName);
            if (issueListDef != null)
            {
                IssueManager.EntryTypeNames names = IssueManager.getEntryTypeNames(getContainer(), issueDefName);

                // convert AssignedTo/Email to AssignedTo/DisplayName: old bookmarks
                // reference Email, which is no longer displayed.
                ActionURL url = getViewContext().cloneActionURL();
                String[] emailFilters = url.getKeysByPrefix(issueDefName + ".AssignedTo/Email");
                if (emailFilters != null && emailFilters.length > 0)
                {
                    for (String emailFilter : emailFilters)
                        url.deleteParameter(emailFilter);
                    return HttpView.redirect(url);
                }

                getPageConfig().setRssProperties(new IssuesController.RssAction().getUrl(), names.pluralName);

                return new IssuesListView(issueDefName);
            }
            return new HtmlView(getUndefinedIssueListMessage(getViewContext(), issueDefName));
        }

        @Nullable
        private String getIssueDefName()
        {
            String issueDefName = getViewContext().getActionURL().getParameter(IssuesListView.ISSUE_LIST_DEF_NAME);
            if (issueDefName == null)
            {
                String issueId = getViewContext().getActionURL().getParameter("issueId");
                if (issueId != null)
                {
                    IssueObject issue = IssueManager.getIssue(getContainer(), getUser(), NumberUtils.toInt(issueId));
                    if (issue != null)
                    {
                        IssueListDef def = IssueManager.getIssueListDef(issue);
                        return def != null ? def.getName() : null;
                    }
                }
            }
            return issueDefName;
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            String issueDefName = getViewContext().getActionURL().getParameter(IssuesListView.ISSUE_LIST_DEF_NAME);
            if (issueDefName == null)
                issueDefName = IssueManager.getDefaultIssueListDefName(getContainer());

            IssueManager.EntryTypeNames names = IssueManager.getEntryTypeNames(getContainer(), issueDefName != null ? issueDefName : IssueListDef.DEFAULT_ISSUE_LIST_NAME);

            ActionURL url = new ActionURL(ListAction.class, getContainer()).
                    addParameter(IssuesListView.ISSUE_LIST_DEF_NAME, getIssueDefName()).
                    addParameter(DataRegion.LAST_FILTER_PARAM, "true");

            root.addChild(names.pluralName + " List", url);
        }
    }


    @RequiresPermission(ReadPermission.class)
    public static class ExportTsvAction extends SimpleViewAction<QueryForm>
    {
        @Override
        public ModelAndView getView(QueryForm form, BindException errors) throws Exception
        {
            getPageConfig().setTemplate(PageConfig.Template.None);
            QueryView view = QueryView.create(form, errors);
            HttpServletResponse response = getViewContext().getResponse();
            response.setHeader("X-Robots-Tag", "noindex");

            try (TSVGridWriter writer = view.getTsvWriter())
            {
                return new HttpView()
                {
                    @Override
                    protected void renderInternal(Object model, HttpServletRequest request, HttpServletResponse response) throws Exception
                    {
                        writer.setColumnHeaderType(ColumnHeaderType.Caption);
                        writer.write(getViewContext().getResponse());
                    }
                };
            }
        }

        @Override
        public void addNavTrail(NavTree root)
        {
        }
    }

    @RequiresPermission(ReadPermission.class)
    public class DetailsAction extends AbstractIssueAction
    {
        public DetailsAction()
        {
        }

        public DetailsAction(IssueObject issue, ViewContext context)
        {
            _issue = issue;
            setViewContext(context);
        }

        @Override
        public ModelAndView getView(IssuesController.IssuesForm form, boolean reshow, BindException errors)
        {
            int issueId = form.getIssueId();
            _issue = getIssue(issueId, true);

            IssueManager.EntryTypeNames names =  getEntryTypeNames();
            if (null == _issue)
            {
                throw new NotFoundException("Unable to find " + names.singularName + " " + form.getIssueId());
            }

            // Issue was found; strip _docId parameter and redirect
            SearchService.stripDocIdParameterAndRedirect(getViewContext().getActionURL());

            IssuePage page = new IssuePage(getContainer(), getUser());
            page.setMode(DataRegion.MODE_DETAILS);
            page.setPrint(isPrint());
            page.setIssue(_issue);
            page.setCustomColumnConfiguration(getColumnConfiguration());
            //pass user's update perms to jsp page to determine whether to show notify list
            page.setUserHasUpdatePermissions(IssueValidation.hasUpdatePermission(getUser(), _issue, getContainer()));
            page.setUserHasAdminPermissions(hasAdminPermission(getUser(), _issue));
            page.setMoveDestinations(!IssueManager.getMoveDestinationContainers(getContainer(), getUser(), getIssueListDef().getName()).isEmpty());
            page.setRequiredFields(IssueManager.getRequiredIssueFields(getContainer()));
            page.setIssueListDef(getIssueListDef());

            IssuesQuerySchema schema = new IssuesQuerySchema(getUser(), getContainer());
            TableInfo issueTable = schema.createTable(getIssueListDef().getName(), null);
            page.setAdditionalDetailInfo(getIssueListDef().getDomainKind().getAdditionalDetailInfo(issueTable, issueId));

            // remove any notifications related to this user/objectid/type
            NotificationService.get().removeNotifications(getContainer(), "issue:" + _issue.getIssueId(), Arrays.asList(IssueObject.class.getName()), getUser().getUserId());

            return new JspView<>("/org/labkey/issue/view/detailView.jsp", page);
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            new ListAction(getViewContext()).addNavTrail(root);
            if (null != _issue)
                root.addChild(getSingularEntityName() + " " + _issue.getIssueId() + ": " + StringUtils.trimToEmpty(_issue.getTitle()), getURL());
        }

        public ActionURL getURL()
        {
            return new ActionURL(DetailsAction.class, getContainer()).addParameter("issueId", _issue.getIssueId());
        }
    }

    @RequiresPermission(ReadPermission.class)
    public class DetailsListAction extends AbstractIssueAction
    {
        @Override
        public ModelAndView getView(IssuesController.IssuesForm form, boolean reshow, BindException errors)
        {
            IssueListDef issueListDef = IssueManager.getIssueListDef(getContainer(), form.getIssueDefName());
            HttpView view;

            if (issueListDef != null)
            {
                _issue = new IssueObject();
                _issue.setIssueDefName(form.getIssueDefName());

                // convert AssignedTo/Email to AssignedTo/DisplayName: old bookmarks
                // reference Email, which is no longer displayed.
                ActionURL url = getViewContext().cloneActionURL();
                String[] emailFilters = url.getKeysByPrefix(form.getIssueDefName() + ".AssignedTo/Email");
                if (emailFilters != null && emailFilters.length > 0)
                {
                    for (String emailFilter : emailFilters)
                        url.deleteParameter(emailFilter);
                    return HttpView.redirect(url);
                }

                Set<String> issueIds = DataRegionSelection.getSelected(getViewContext(), false);
                if (issueIds.isEmpty())
                {
                    issueIds = new LinkedHashSet<>();

                    UserSchema userSchema = QueryService.get().getUserSchema(getUser(), getContainer(), IssuesQuerySchema.SCHEMA_NAME);
                    TableInfo table = userSchema.getTable(form.getIssueDefName());
                    if (table != null)
                    {
                        List<String> ids = new TableSelector(table, Collections.singleton(table.getColumn(FieldKey.fromParts("issueId"))),
                                null, null).getArrayList(String.class);

                        issueIds.addAll(ids);
                    }
                }

                IssuePage page = new IssuePage(getContainer(), getUser());
                page.setPrint(isPrint());
                view = new JspView<>("/org/labkey/issue/view/detailList.jsp", page);

                page.setMode(DataRegion.MODE_DETAILS);
                page.setIssueIds(issueIds);
                page.setCustomColumnConfiguration(getColumnConfiguration());
                page.setRequiredFields(IssueManager.getRequiredIssueFields(getContainer()));
                page.setDataRegionSelectionKey(getViewContext().getRequest().getParameter(DataRegionSelection.DATA_REGION_SELECTION_KEY));
                page.setIssueListDef(getIssueListDef());

                getPageConfig().setNoIndex(); // We want crawlers to index the single issue detail page, no the multiple page
                getPageConfig().setNoFollow();
            }
            else
            {
                view = HtmlView.err("Invalid or missing issue list name specified");
            }

            return view;
        }

        @Override
        public void validateCommand(IssuesForm form, Errors errors)
        {
        }

        @Override
        public boolean handlePost(IssuesController.IssuesForm form, BindException errors)
        {
            return true;
        }

        @Override
        public ActionURL getSuccessURL(IssuesController.IssuesForm form)
        {
            return null;
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            IssueManager.EntryTypeNames names = getEntryTypeNames();
            new ListAction(getViewContext()).addNavTrail(root);
            root.addChild(names.singularName + " Details");
        }
    }


    @RequiresPermission(InsertPermission.class)
    public class InsertAction extends AbstractIssueAction
    {
        @Override
        public ModelAndView getView(IssuesController.IssuesForm form, boolean reshow, BindException errors)
        {
            _issue = reshow ? form.getBean() : new IssueObject();
            _issue.setIssueDefName(form.getIssueDefName() != null ? form.getIssueDefName() : IssueManager.getDefaultIssueListDefName(getContainer()));

            IssueListDef issueListDef = IssueManager.getIssueListDef(getContainer(), _issue.getIssueDefName());
            if (issueListDef == null)
            {
                return new HtmlView(getUndefinedIssueListMessage(getViewContext(), _issue.getIssueDefName()));
            }

            if (_issue.getAssignedTo() != null)
            {
                User user = UserManager.getUser(_issue.getAssignedTo());

                if (user != null)
                {
                    _issue.setAssignedTo(user.getUserId());
                }
            }

            User defaultUser = IssueManager.getDefaultAssignedToUser(getContainer(), getIssueListDef().getName());
            if (defaultUser != null)
                _issue.setAssignedTo(defaultUser.getUserId());

            _issue.open(getContainer(), getUser());
            _issue.setPriority(form.getPriority());

            // add any of the default values from the URL for the custom/extra properties
            CustomColumnConfiguration customColumnConfig = getColumnConfiguration();
            for (DomainProperty property : customColumnConfig.getCustomProperties())
            {
                String paramName = IssueDetailHeaderLinkProvider.PARAM_PREFIX + "." + property.getName();
                String paramVal = getViewContext().getRequest().getParameter(paramName);
                if (paramVal != null)
                    _issue.setProperty(property.getName(), paramVal);
            }

            beforeReshow(reshow, form, _issue, issueListDef);

            IssuePage page = new IssuePage(getContainer(), getUser());
            page.setAction(Issue.action.insert);
            page.setMode(DataRegion.MODE_UPDATE);
            page.setIssue(_issue);
            page.setPrevIssue(_issue);
            page.setCustomColumnConfiguration(customColumnConfig);
            page.setBody(form.getComment() == null ? form.getBody() : form.getComment());
            page.setCallbackURL(form.getCallbackURL());
            page.setReturnUrl(form.getReturnActionURL());
            page.setVisibleFields(getVisibleFields(page.getAction(), customColumnConfig));
            page.setReadOnlyFields(getReadOnlyFields(page.getAction()));
            page.setRequiredFields(IssueManager.getRequiredIssueFields(getContainer()));
            page.setErrors(errors);
            page.setIssueListDef(getIssueListDef());
            page.setDirty(form.isDirty());

            return new JspView<>("/org/labkey/issue/view/updateView.jsp", page);
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            IssueManager.EntryTypeNames names = getEntryTypeNames();
            new ListAction(getViewContext()).addNavTrail(root);
            root.addChild("Insert New " + names.singularName);
        }

        @Override
        public ActionURL getSuccessURL(IssuesController.IssuesForm form)
        {
            if (!StringUtils.isEmpty(form.getCallbackURL()))
            {
                ActionURL url = new ActionURL(form.getCallbackURL());
                url.addParameter("issueId", _issue.getIssueId());
                url.addParameter("assignedTo", _issue.getAssignedTo());

                try
                {
                    // Forward to the callback URL to treat it as a POST. Need to pass along the token on the URL, since our
                    // AuthenticatedRequest hides this parameter from the MockRequest used to forward.
                    HttpServletRequest request = getViewContext().getRequest();
                    url.addParameter(CSRFUtil.csrfName, request.getParameter(CSRFUtil.csrfName));
                    ViewServlet.forwardActionURL(request, getViewContext().getResponse(), url);
                }
                catch (IOException | ServletException e)
                {
                    throw new RuntimeException(e);
                }

                return null;
            }

            return form.getReturnActionURL(getDetailsURL(getContainer(), _issue.getIssueId(), false));
        }
    }

    /**
     * Generates a standard message if no issue list is available in the current folder (plus a link to create a list)
     */
    public static DOM.Renderable getUndefinedIssueListMessage(ContainerUser context, String issueDefName)
    {
        String warningMessage =
                issueDefName == null ?
                (IssueManager.getIssueListDefs(context.getContainer()).isEmpty() ?
                        "There are no issues lists defined for this folder." :
                        String.format("'%s' not specified.", IssuesListView.ISSUE_LIST_DEF_NAME)) :
                String.format("There is no issues list '%s' defined in this folder.", issueDefName);
        boolean userHasAdmin = context.getContainer().hasPermission(context.getUser(), AdminPermission.class);
        ButtonBuilder.Button button = PageFlowUtil.button(userHasAdmin ? "Manage Issue List Definitions" : "Show Available Issue Lists").href(QueryService.get().urlFor(context.getUser(),
                context.getContainer(),
                QueryAction.executeQuery,
                "issues",
                IssuesQuerySchema.TableType.IssueListDef.name())).build();

        return DOM.SPAN(DOM.LK.errorClass(), warningMessage, DOM.P(), button);
    }

    public static class IssuesApiForm extends SimpleApiJsonForm implements HasViewContext
    {
        private JSONArray _issues;
        private List<IssuesForm> _issueForms;
        private ViewContext _context;

        @Override
        public void setViewContext(ViewContext context)
        {
            _context = context;
        }

        @Override
        public ViewContext getViewContext()
        {
            return _context;
        }

        // used for form binding
        public void setIssues(JSONArray issues)
        {
            _issues = issues;
        }

        public JSONArray getIssues()
        {
            if (_issues == null)
            {
                if (getJsonObject().has("issues"))
                {
                    _issues = getJsonObject().getJSONArray("issues");
                }
            }
            return _issues;
        }

        /**
         * Parse out the issues forms from the JSON data
         */
        public List<IssuesForm> getIssueForms()
        {
            if (_issueForms == null)
            {
                _issueForms = new ArrayList<>();
                JSONArray issues = getIssues();
                if (issues != null)
                {
                    for (JSONObject rec : JsonUtil.toJSONObjectList(issues))
                    {
                        IssuesForm form = new IssuesForm();
                        form.setUser(getViewContext().getUser());
                        form.setContainer(getViewContext().getContainer());
                        Map<String, Object> stringMap = new CaseInsensitiveHashMap<>();
                        for (String prop : rec.keySet())
                        {
                            Object value = rec.get(prop);
                            stringMap.put(prop, JSONObject.NULL.equals(value) ? null : value.toString());
                        }
                        form.setValuesToBind(stringMap);
                        _issueForms.add(form);
                    }
                }
            }
            return _issueForms;
        }
    }

    @Deprecated // use the more general purpose IssuesAction
    @RequiresPermission(InsertPermission.class)
    public class InsertIssuesAction extends AbstractIssueApiAction
    {
        @Override
        Issue.action getAction(IssuesForm form)
        {
            return Issue.action.insert;
        }
    }

    /**
     * General API action to insert, update, resolve, close and reopen issues
     */
    @RequiresPermission(ReadPermission.class)
    public class IssuesAction extends AbstractIssueApiAction
    {
        @Override
        Issue.action getAction(IssuesForm form)
        {
            if (form.getValuesToBind().containsKey("action"))
                return parseEnumParameter(Issue.action.class, form.getAsString("action"), "action");
            return null;
        }
    }

    abstract class AbstractIssueApiAction extends MutatingApiAction<IssuesApiForm>
    {
        abstract Issue.action getAction(IssuesForm form);

        @Override
        public void validateForm(IssuesApiForm form, Errors errors)
        {
            if (form.getIssueForms().isEmpty())
            {
                errors.reject(SpringActionController.ERROR_MSG, "At least one issue record is required");
                return;
            }

            // Fetch the default
            IssueListDef defaultIssueListDef = IssueManager.getDefaultIssueListDef(getContainer());

            for (IssuesForm issuesForm : form.getIssueForms())
            {
                Issue.action action = getAction(issuesForm);
                IssueListDef formIssueListDef = IssueServiceImpl.getIssueListDef(getContainer(), issuesForm.getBean());
                IssueListDef issueListDef = formIssueListDef != null ? formIssueListDef : defaultIssueListDef;
                AbstractIssuesListDefDomainKind kind = issueListDef.getDomainKind();
                if (kind != null)
                {
                    IssueObject prevIssue = action != Issue.action.insert ? IssueManager.getIssue(getContainer(), getUser(), issuesForm.getIssueId()) : null;
                    Map<String, Object> prevIssueProps = prevIssue == null ? Collections.emptyMap() : prevIssue.getProperties();

                    Map<String, Object> stringMap = new CaseInsensitiveHashMap<>(issuesForm.getValuesToBind());
                    for (DomainProperty prop : issueListDef.getDomain(getUser()).getProperties())
                    {
                        if (!IssueDefDomainKind.RESOLUTION_LOOKUP.equalsIgnoreCase(prop.getName()))
                            stringMap.computeIfAbsent(prop.getName(), (propName) -> Objects.toString(prevIssueProps.get(propName), null));
                    }
                    // Be sure that the posted values take precedence, even if they're null
                    stringMap.putAll(issuesForm.getValuesToBind());
                    issuesForm.setValuesToBind(stringMap);
                }
                IssueObject issue = issuesForm.getBean();

                setTypedProperties(issue, issuesForm, issueListDef.getName());
                IssueService.get().validateIssue(getContainer(), getUser(), issue, action, errors);
            }
        }

        @Override
        public ApiResponse execute(IssuesApiForm form, BindException errors) throws Exception
        {
            Map<String, MultipartFile> attachmentMap = getFileMap();
            List<Integer> newIssueIds = new ArrayList<>();
            IssueListDef defaultIssueListDef = IssueManager.getDefaultIssueListDef(getContainer());

            try (DbScope.Transaction transaction = IssuesSchema.getInstance().getSchema().getScope().ensureTransaction())
            {
                for (IssuesForm issuesForm : form.getIssueForms())
                {
                    Issue.action action = getAction(issuesForm);

                    if (action != Issue.action.insert)
                    {
                        // if we are updating an existing issue pull in existing values
                        IssueObject prevIssue = IssueManager.getIssue(getContainer(), getUser(), issuesForm.getIssueId());
                        if (prevIssue != null)
                            issuesForm.setOldValues(prevIssue);
                    }
                    IssueObject issue = issuesForm.getBean();
                    IssueListDef issueListDef = IssueServiceImpl.getIssueListDef(getContainer(), issue);
                    if (issueListDef == null)
                    {
                        issueListDef = defaultIssueListDef;
                        issue.setIssueDefId(issueListDef.getRowId());
                    }

                    setTypedProperties(issue, issuesForm, issueListDef.getName());

                    // handle attachments, the attachment value is a | delimited array of file names
                    String attachments = issuesForm.getAsString("attachment");
                    List<AttachmentFile> attachmentFiles = new ArrayList<>();
                    if (!StringUtils.isBlank(attachments))
                    {
                        for (String name : attachments.split("\\|"))
                        {
                            if (attachmentMap.containsKey(name.trim()))
                            {
                                MultipartFile file = attachmentMap.get(name.trim());
                                if (!file.isEmpty())
                                {
                                    attachmentFiles.add(new SpringAttachmentFile(file));
                                }
                            }
                        }
                    }

                    Issue newIssue = IssueService.get().saveIssue(getViewContext(), issue, action, attachmentFiles, errors);
                    if (!errors.hasErrors())
                        newIssueIds.add(newIssue.getIssueId());
                }

                if (!errors.hasErrors())
                {
                    transaction.commit();

                    ApiSimpleResponse response = new ApiSimpleResponse();
                    response.put("issues", newIssueIds);
                    response.put("success", !errors.hasErrors());
                    return response;
                }
                return null;
            }
        }
    }

    /**
     * Helper to apply typed values from the form bean onto the IssueObject.
     */
    private void setTypedProperties(IssueObject issue, IssuesForm form, String queryName)
    {
        // bind the user schema table to the form bean, so we can get typed properties
        UserSchema userSchema = QueryService.get().getUserSchema(getUser(), getContainer(), IssuesQuerySchema.SCHEMA_NAME);
        TableInfo table = userSchema.getTable(queryName);
        if (table != null)
        {
            form.setTable(table);
            // force the form to recalculate values after binding the schema
            form.isValid();
            issue.setProperties(form.getTypedColumns());
        }
    }

    abstract class AbstractIssueAction extends FormViewAction<IssuesForm>
    {
        protected IssueObject _issue = null;
        private IssueListDef _issueListDef;
        private CustomColumnConfiguration _columnConfiguration;

        @Override
        public boolean handlePost(IssuesForm form, BindException errors)
        {
            if (form.getSkipPost())
                return false;

            try (DbScope.Transaction transaction = IssuesSchema.getInstance().getSchema().getScope().ensureTransaction())
            {
                Issue.action action = form.getAction();
                IssueObject issue = form.getBean();

                setTypedProperties(issue, form, issue.getIssueDefName());
                _issue = (IssueObject)IssueService.get().saveIssue(getViewContext(), issue, action, getAttachmentFileList(), errors);

                if (!errors.hasErrors())
                {
                    transaction.commit();
                    return true;
                }
                else
                    return false;
            }
        }

        @Override
        public void validateCommand(IssuesController.IssuesForm form, Errors errors)
        {
            if (!form.getSkipPost())
            {
                IssueObject oldIssue = getIssue(form.getIssueId(), false);
                form.setOldValues(oldIssue);
                Issue.action action = form.getAction();
                IssueObject issue = form.getBean();

                setTypedProperties(issue, form, issue.getIssueDefName());
                IssueService.get().validateIssue(getContainer(), getUser(), issue, action, errors);
            }
        }

        @Override
        public ActionURL getSuccessURL(IssuesController.IssuesForm form)
        {
            if (getIssue(form.getIssueId(), false).getStatus().equals("closed"))
            {
                // redirect to the issue list only when closing an issue, all other updates redirect to the details view
                if (Issue.action.close == form.getAction())
                {
                    ActionURL url = new ActionURL(ListAction.class, getContainer()).addParameter(DataRegion.LAST_FILTER_PARAM, "true");
                    IssueListDef issueListDef = getIssueListDef();

                    if (issueListDef != null)
                        url.addParameter(IssuesListView.ISSUE_LIST_DEF_NAME, issueListDef.getName());

                    return url;
                }
            }

            return form.getForwardURL();
        }

        /**
         * @param redirect if the issue isn't in this container, whether to redirect the browser to same URL except in the
         * issue's parent container
         * @throws RedirectException if the issue lives in another container and the user has at least read permission to it
         */
        protected IssueObject getIssue(int issueId, boolean redirect) throws RedirectException
        {
            IssueObject result = IssueManager.getIssue(redirect ? null : getContainer(), getUser(), issueId);
            // See if it's from a different container
            if (result != null && redirect && !result.getContainerId().equals(getContainer().getId()))
            {
                Container issueContainer = ContainerManager.getForId(result.getContainerId());
                // Make sure the user has read permission before redirecting
                if (issueContainer.hasPermission(getUser(), ReadPermission.class))
                {
                    ActionURL url = getViewContext().getActionURL().clone();
                    url.setContainer(issueContainer);
                    throw new RedirectException(url);
                }
                return null;
            }
            return result;
        }

        public IssueObject getIssue()
        {
            return _issue;
        }

        protected String getSingularEntityName()
        {
            return getEntryTypeNames().singularName;
        }

        /**
         * Specifies which fields have visible values
         */
        protected Set<String> getVisibleFields(Issue.action action, CustomColumnConfiguration ccc)
        {
            final Set<String> visible = new HashSet<>(20);

            visible.add("title");
            visible.add("assignedTo");
            visible.add("type");
            visible.add("area");
            visible.add("priority");
            visible.add("milestone");
            visible.add("comments");
            visible.add("attachments");

            // Add all the enabled custom fields
            for (CustomColumn cc : ccc.getCustomColumns(getUser()))
            {
                visible.add(cc.getName());
            }
            visible.add("notifyList");
            visible.add("related");

            switch (action)
            {
                case update, resolve, close -> {
                    visible.add("resolution");
                    visible.add("duplicate");
                }
                case reopen -> {
                    visible.add("resolution");
                }
            }

            return visible;
        }

        /**
         * Specifies which fields have read only values
         */
        protected Set<String> getReadOnlyFields(Issue.action action)
        {
            final Set<String> readOnly = new HashSet<>(20);

            switch (action)
            {
                case update, reopen -> {
                    readOnly.add("resolution");
                }
                case close -> {
                    readOnly.add("resolution");
                    readOnly.add("duplicate");
                    readOnly.add("assignedTo");
                }
            }

            return readOnly;
        }

        protected boolean hasAdminPermission(User user, IssueObject issue)
        {
            return getContainer().hasPermission(user, AdminPermission.class,
                    (issue.getCreatedBy() == user.getUserId() ? RoleManager.roleSet(OwnerRole.class) : Set.of()));
        }

        public CustomColumnConfiguration getColumnConfiguration()
        {
            if (_columnConfiguration == null)
            {
                _columnConfiguration = new CustomColumnConfigurationImpl(getContainer(), getUser(), getIssueListDef());
            }
            return _columnConfiguration;
        }

        @Nullable
        protected IssueListDef getIssueListDef()
        {
            if (_issueListDef == null)
            {
                IssueObject issue = getIssue();
                if (issue != null)
                {
                    String issueDefName = issue.getIssueDefName();
                    if (issueDefName != null)
                    {
                        _issueListDef = IssueManager.getIssueListDef(getContainer(), issueDefName);
                    }
                    else
                    {
                        _issueListDef = IssueManager.getIssueListDef(getIssue());
                    }
                }
            }
            return _issueListDef;
        }

        protected IssueManager.EntryTypeNames getEntryTypeNames()
        {
            IssueListDef issueListDef = getIssueListDef();
            return IssueManager.getEntryTypeNames(getContainer(), issueListDef != null ? issueListDef.getName() : IssueListDef.DEFAULT_ISSUE_LIST_NAME);
        }

        /**
         * Prior to reshowing the form, we want to propagate any custom field values that may
         * have been set before submitting.
         */
        protected void beforeReshow(boolean reshow, IssuesForm form, IssueObject issue, IssueListDef issueListDef)
        {
            if (reshow && issueListDef != null)
            {
                setTypedProperties(issue, form, issueListDef.getName());
            }
        }
    }

    public static class CustomColumnConfigurationImpl implements CustomColumnConfiguration
    {
        private final Map<String, CustomColumn> _columnMap = new LinkedCaseInsensitiveMap<>();
        private final Set<String> _baseNames = new CaseInsensitiveHashSet();
        private final Map<String, DomainProperty> _propertyMap = new CaseInsensitiveHashMap<>();
        private final List<DomainProperty> _customProperties = new ArrayList<>();

        public CustomColumnConfigurationImpl(Container c, User user, IssueListDef issueDef)
        {
            if (issueDef != null)
            {
                Domain domain = issueDef.getDomain(user);
                if (domain.getDomainKind() instanceof AbstractIssuesListDefDomainKind)
                {
                    _baseNames.addAll(Arrays.asList("title", "type", "area", "notifylist", "priority", "milestone",
                            "assignedto", "resolution"));
                }

                for (DomainProperty prop : domain.getProperties())
                {
                    _propertyMap.put(prop.getName(), prop);
                    if (!_baseNames.contains(prop.getName()))
                    {
                        _customProperties.add(prop);
                        // treat anything higher than NotPHI as needing special permission
                        CustomColumn col = new CustomColumn(c,
                                prop.getName().toLowerCase(),
                                prop.getLabel() != null ? prop.getLabel() : ColumnInfo.labelFromName(prop.getName()),
                                prop.getLookup() != null,
                                prop.getPHI().isExportLevelAllowed(PHI.NotPHI) ? ReadPermission.class : InsertPermission.class);

                        _columnMap.put(col.getName(), col);
                    }
                }
            }
        }

        @Override
        public Map<String, DomainProperty> getPropertyMap()
        {
            return _propertyMap;
        }

        @Override
        public Collection<DomainProperty> getCustomProperties()
        {
            return _customProperties;
        }

        @Override
        public CustomColumn getCustomColumn(String name)
        {
            return _columnMap.get(name);
        }

        @Override
        public Collection<CustomColumn> getCustomColumns(User user)
        {
            return _columnMap.values();
        }

        @Override
        public boolean shouldDisplay(User user, String name)
        {
            CustomColumn col = _columnMap.get(name);
            // short term hack
            if (col != null)
            {
                return col.getContainer().hasPermission(user, col.getPermission());
            }
            else return _baseNames.contains(name);
        }

        @Nullable
        @Override
        public String getCaption(String name)
        {
            CustomColumn col = _columnMap.get(name);
            return col != null ? col.getCaption() : ColumnInfo.labelFromName(name);
        }
    }

    // SAME as AttachmentForm, just to demonstrate GuidString
    public static class _AttachmentForm implements BaseDownloadAction.InlineDownloader
    {
        private GUID _entityId = null;
        private String _name = null;

        public GUID getEntityId()
        {
            return _entityId;
        }

        @SuppressWarnings("unused")
        public void setEntityId(GUID entityId)
        {
            _entityId = entityId;
        }

        public String getName()
        {
            return _name;
        }

        @SuppressWarnings("unused")
        public void setName(String name)
        {
            _name = name;
        }
    }

    public static class IssueAttachmentForm extends _AttachmentForm
    {
        private Integer _issueId;

        public Integer getIssueId()
        {
            return _issueId;
        }

        public void setIssueId(Integer issueId)
        {
            _issueId = issueId;
        }
    }

    public static ActionURL getDownloadURL(IssueObject issue, CommentObject comment, Attachment attachment)
    {
        return new ActionURL(DownloadAction.class, issue.lookupContainer())
            .addParameter("issueId", issue.getIssueId())
            .addParameter("entityId", comment.getEntityId())
            .addParameter("name", attachment.getName());
    }

    @RequiresPermission(ReadPermission.class)
    public static class DownloadAction extends BaseDownloadAction<IssueAttachmentForm>
    {
        @Nullable
        @Override
        public Pair<AttachmentParent, String> getAttachment(IssueAttachmentForm form)
        {
            if (form.getIssueId() == null || form.getEntityId() == null)
                throw new NotFoundException();

            Container c = getContainer();

            SimpleFilter filter = new SimpleFilter();
            filter.addCondition(FieldKey.fromParts("IssueId"), form.getIssueId());
            filter.addCondition(FieldKey.fromParts("EntityId"), form.getEntityId());
            filter.addCondition(FieldKey.fromString("IssueId/Container"), c);

            TableInfo table = IssuesSchema.getInstance().getTableInfoComments();
            TableSelector ts = new TableSelector(table, table.getColumns("EntityId"), filter, null);

            // Verifies that IssueId, EntityId, and Container are all correct
            final CommentObject comment = ts.getObject(CommentObject.class);
            if (comment == null)
                throw new NotFoundException("Comment not found");

            // I don't see a good way to select the Container column (which is in the Issues table, not Comments) above,
            // so push it in here. The Comment select already verified that c is the correct container.
            comment.setContainerId(c.getId());

            return new Pair<>(new CommentAttachmentParent(comment), form.getName());
        }
    }


    @RequiresPermission(ReadPermission.class)
    public class UpdateAction extends AbstractIssueAction
    {
        @Override
        public ModelAndView getView(IssuesController.IssuesForm form, boolean reshow, BindException errors) throws Exception
        {
            int issueId = form.getIssueId();
            _issue = reshow ? form.getBean() : getIssue(issueId, true);
            if (_issue == null)
            {
                throw new NotFoundException();
            }

            IssueObject prevIssue = _issue.clone();
            User user = getUser();
            Issue.action action = Issue.action.update;
            action.checkPermission(getContainer(), getUser(), _issue);

            _issue.beforeUpdate(getContainer());
            beforeReshow(reshow, form, _issue, getIssueListDef());

            IssuePage page = new IssuePage(getContainer(), user);
            page.setAction(action);
            page.setMode(DataRegion.MODE_UPDATE);
            page.setIssue(_issue);
            page.setPrevIssue(prevIssue);
            page.setCustomColumnConfiguration(getColumnConfiguration());
            page.setBody(form.getComment());
            page.setReturnUrl(form.getReturnActionURL());
            page.setVisibleFields(getVisibleFields(page.getAction(), getColumnConfiguration()));
            page.setReadOnlyFields(getReadOnlyFields(page.getAction()));
            page.setRequiredFields(IssueManager.getRequiredIssueFields(getContainer()));
            page.setErrors(errors);
            page.setIssueListDef(getIssueListDef());
            page.setDirty(form.isDirty());

            return new JspView<>("/org/labkey/issue/view/updateView.jsp", page);
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            new DetailsAction(_issue, getViewContext()).addNavTrail(root);
            root.addChild("Update " + getSingularEntityName() + ": " + StringUtils.trimToEmpty(_issue.getTitle()));
        }
    }

    @RequiresPermission(ReadPermission.class)
    public class ResolveAction extends AbstractIssueAction
    {
        @Override
        public ModelAndView getView(IssuesController.IssuesForm form, boolean reshow, BindException errors) throws Exception
        {
            int issueId = form.getIssueId();
            _issue = reshow ? form.getBean() : getIssue(issueId, true);
            if (null == _issue)
            {
                throw new NotFoundException();
            }

            IssueObject prevIssue = _issue.clone();
            User user = getUser();
            Issue.action action = Issue.action.resolve;
            action.checkPermission(getContainer(), getUser(), _issue);

            _issue.beforeResolve(getContainer(), user);

            if (_issue.getResolution() == null || _issue.getResolution().isEmpty())
            {
                if (form.getAsString("resolution") != null)
                {
                    _issue.setResolution(form.getAsString("resolution"));
                }
            }
            beforeReshow(reshow, form, _issue, getIssueListDef());

            IssuePage page = new IssuePage(getContainer(), user);
            page.setAction(action);
            page.setMode(DataRegion.MODE_UPDATE);
            page.setIssue(_issue);
            page.setPrevIssue(prevIssue);
            page.setCustomColumnConfiguration(getColumnConfiguration());
            page.setBody(form.getComment());
            page.setVisibleFields(getVisibleFields(page.getAction(), getColumnConfiguration()));
            page.setReadOnlyFields(getReadOnlyFields(page.getAction()));
            page.setRequiredFields(IssueManager.getRequiredIssueFields(getContainer()));
            page.setErrors(errors);
            page.setIssueListDef(getIssueListDef());
            page.setDirty(form.isDirty());

            return new JspView<>("/org/labkey/issue/view/updateView.jsp", page);
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            IssueManager.EntryTypeNames names = getEntryTypeNames();
            new DetailsAction(_issue, getViewContext()).addNavTrail(root);
            root.addChild("Resolve " + names.singularName);
        }
    }

    @RequiresPermission(ReadPermission.class)
    public class CloseAction extends AbstractIssueAction
    {
        @Override
        public ModelAndView getView(IssuesController.IssuesForm form, boolean reshow, BindException errors) throws Exception
        {
            int issueId = form.getIssueId();
            _issue = reshow ? form.getBean() : getIssue(issueId, true);
            if (null == _issue)
            {
                throw new NotFoundException();
            }

            IssueObject prevIssue = _issue.clone();
            User user = getUser();
            Issue.action action = Issue.action.close;
            action.checkPermission(getContainer(), getUser(), _issue);

            _issue.close(user);
            beforeReshow(reshow, form, _issue, getIssueListDef());

            IssuePage page = new IssuePage(getContainer(), user);
            page.setAction(action);
            page.setMode(DataRegion.MODE_UPDATE);
            page.setIssue(_issue);
            page.setPrevIssue(prevIssue);
            page.setCustomColumnConfiguration(getColumnConfiguration());
            page.setBody(form.getComment());
            page.setVisibleFields(getVisibleFields(page.getAction(), getColumnConfiguration()));
            page.setReadOnlyFields(getReadOnlyFields(page.getAction()));
            page.setRequiredFields(IssueManager.getRequiredIssueFields(getContainer()));
            page.setErrors(errors);
            page.setIssueListDef(getIssueListDef());
            page.setDirty(form.isDirty());

            return new JspView<>("/org/labkey/issue/view/updateView.jsp", page);
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            IssueManager.EntryTypeNames names = getEntryTypeNames();
            new DetailsAction(_issue, getViewContext()).addNavTrail(root);
            root.addChild("Close " + names.singularName);
        }
    }


    @RequiresPermission(ReadPermission.class)
    public class ReopenAction extends AbstractIssueAction
    {
        @Override
        public ModelAndView getView(IssuesController.IssuesForm form, boolean reshow, BindException errors) throws Exception
        {
            int issueId = form.getIssueId();
            _issue = reshow ? form.getBean() : getIssue(issueId, true);
            if (_issue == null)
            {
                throw new NotFoundException();
            }

            IssueObject prevIssue = _issue.clone();

            User user = getUser();
            Issue.action action = Issue.action.reopen;
            action.checkPermission(getContainer(), getUser(), _issue);

            _issue.beforeReOpen(getContainer(), true);
            _issue.open(getContainer(), user);
            beforeReshow(reshow, form, _issue, getIssueListDef());

            IssuePage page = new IssuePage(getContainer(), user);
            page.setAction(action);
            page.setMode(DataRegion.MODE_UPDATE);
            page.setIssue(_issue);
            page.setPrevIssue(prevIssue);
            page.setCustomColumnConfiguration(getColumnConfiguration());
            page.setBody(form.getComment());
            page.setVisibleFields(getVisibleFields(page.getAction(), getColumnConfiguration()));
            page.setReadOnlyFields(getReadOnlyFields(page.getAction()));
            page.setRequiredFields(IssueManager.getRequiredIssueFields(getContainer()));
            page.setErrors(errors);
            page.setIssueListDef(getIssueListDef());
            page.setDirty(form.isDirty());

            return new JspView<>("/org/labkey/issue/view/updateView.jsp", page);
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            IssueManager.EntryTypeNames names = getEntryTypeNames();
            new DetailsAction(_issue, getViewContext()).addNavTrail(root);
            root.addChild("Reopen " + names.singularName);
        }
    }

    @RequiresLogin
    @RequiresPermission(ReadPermission.class)
    public class EmailPrefsAction extends FormViewAction<EmailPrefsForm>
    {
        private String _message = null;

        @Override
        public ModelAndView getView(EmailPrefsForm form, boolean reshow, BindException errors)
        {
            form.setSavedPrefs(IssueManager.getUserEmailPreferences(getContainer(), getUser().getUserId()));
            form.setIssueId(form.getIssueId() == null ? 0 : form.getIssueId().intValue());
            form.setMessage(_message);
            return new JspView<>("/org/labkey/issue/view/emailPreferences.jsp", form, errors);
        }

        @Override
        public boolean handlePost(EmailPrefsForm form, BindException errors)
        {
            int emailPref = 0;
            for (int pref : form.getEmailPreference())
            {
                emailPref |= pref;
            }
            IssueManager.setUserEmailPreferences(getContainer(), getUser().getUserId(),
                    emailPref, getUser().getUserId());
            _message = "Settings updated successfully";
            return true;
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            new ListAction(getViewContext()).addNavTrail(root);
            root.addChild("Email preferences");
        }

        @Override
        public void validateCommand(EmailPrefsForm emailPrefsForm, Errors errors)
        {
        }

        @Override
        public ActionURL getSuccessURL(EmailPrefsForm emailPrefsForm)
        {
            return null;
        }
    }

    @RequiresPermission(AdminPermission.class)
    public static class GetMoveDestinationAction extends ReadOnlyApiAction<IssuesForm>
    {
        @Override
        public ApiResponse execute(IssuesController.IssuesForm form, BindException errors)
        {
            ApiSimpleResponse response = new ApiSimpleResponse();
            Collection<Map<String, String>> containers = new LinkedList<>();

            for (Container c : IssueManager.getMoveDestinationContainers(getContainer(), getUser(), form.getIssueDefName()))
            {
                containers.add(PageFlowUtil.map(
                        "containerId", c.getId(),
                        "containerPath", c.getPath()));
            }
            response.put("containers", containers);

            return response;
        }
    }

    @RequiresPermission(AdminPermission.class)
    public static class GetContainersAction extends ReadOnlyApiAction<Object>
    {
        @Override
        public ApiResponse execute(Object object, BindException errors)
        {
            ApiSimpleResponse response = new ApiSimpleResponse();
            Collection<Map<String, Object>> responseContainers = new LinkedList<>();
            Container root = ContainerManager.getRoot();
            List<Container> allContainers = ContainerManager.getAllChildren(root, getUser(), AdminPermission.class, NormalContainerType.NAME);

            // remove current container
            allContainers.remove(getContainer());
            allContainers.remove(root);

            for (Container container : allContainers)
            {
                // remove containers that start with underscore
                if (container.getName().startsWith("_")) continue;

                if(includeContainer(container))
                {
                    Map<String, Object> map = new HashMap<>();
                    map.put("containerId", container.getId());
                    map.put("containerPath", container.getPath());
                    responseContainers.add(map);
                }
            }

            response.put("containers", responseContainers);

            return response;
        }
        protected boolean includeContainer(Container c)
        {
           return true;
        }
    }

    public static class MoveIssueForm extends ReturnUrlForm implements HasBindParameters
    {
        private String _targetContainerId = null;
        private Integer[] _issueIds = null;

        public String getTargetContainerId()
        {
            return _targetContainerId;
        }

        public void setTargetContainerId(String targetContainerId)
        {
            _targetContainerId = targetContainerId;
        }

        public Integer[] getIssueIds()
        {
            return _issueIds;
        }

        public void setIssueIds(Integer[] issueIds)
        {
            _issueIds = issueIds;
        }

        // rename "containerId" -> targetContainerId

        @Override
        public @NotNull BindException bindParameters(PropertyValues pvs)
        {
            MutablePropertyValues mpvs = new MutablePropertyValues(pvs);
            if (mpvs.contains("containerId"))
                mpvs.addPropertyValue("targetContainerId", mpvs.getPropertyValue("containerId").getValue());
            return BaseViewAction.springBindParameters(this, "form", mpvs);
        }
    }

    @RequiresPermission(AdminPermission.class)
    public static class MoveAction extends MutatingApiAction<MoveIssueForm>
    {
        @Override
        public ApiResponse execute(MoveIssueForm form, BindException errors)
        {
            if (form.getIssueIds() == null || form.getIssueIds().length == 0)
                throw new NotFoundException("No issues specified to move");

            // The client supplies the destination; resolve it and validate it per issue below
            Container dest = form.getTargetContainerId() != null ? ContainerManager.getForId(form.getTargetContainerId()) : null;
            if (dest == null)
                throw new NotFoundException("Target container not found");

            if (!dest.hasPermission(getUser(), AdminPermission.class))
                throw new UnauthorizedException();

            List<Integer> issueIds = Arrays.asList(form.getIssueIds());
            for (Integer issueId : issueIds)
            {
                // getIssue(null, ...) resolves by global id, so each issue and the chosen destination must be
                // authorized explicitly rather than relying on the current container's Admin grant.
                IssueObject issue = IssueManager.getIssue(null, getUser(), issueId);
                if (issue == null)
                    throw new NotFoundException("Issue not found: " + issueId);

                Container source = issue.getContainerFromId();
                // Moving an issue removes it from its source folder, so require Admin there.
                if (source == null || !source.hasPermission(getUser(), AdminPermission.class))
                    throw new UnauthorizedException();

                // The destination must be a legitimate move target for this issue's list definition. This also
                // confirms the user can access the matching issue list in the destination.
                IssueListDef issueListDef = IssueManager.getIssueListDef(issue);
                if (issueListDef == null || !IssueManager.getMoveDestinationContainers(source, getUser(), issueListDef.getName()).contains(dest))
                    throw new UnauthorizedException();
            }

            try
            {
                IssueManager.moveIssues(getUser(), issueIds, dest);
            }
            catch (IOException x)
            {
                // TODO: do we want to do anything with the message here?
                return new ApiSimpleResponse("success", false);
            }
            return new ApiSimpleResponse("success", true);
        }
    }

    @RequiresPermission(AdminPermission.class)
    public class AdminAction extends FormViewAction<IssuesDomainKindProperties>
    {
        @Override
        public ModelAndView getView(IssuesDomainKindProperties form, boolean reshow, BindException errors) throws Exception
        {
            String issueDefName = getViewContext().getActionURL().getParameter(IssuesListView.ISSUE_LIST_DEF_NAME);
            IssueListDef issueListDef = IssueManager.getIssueListDef(getContainer(), issueDefName);

            if (issueListDef == null)
            {
                return new HtmlView(getUndefinedIssueListMessage(getViewContext(), issueDefName));
            }

            return ModuleHtmlView.get(ModuleLoader.getInstance().getModule("core"), ModuleHtmlView.getGeneratedViewPath("issuesListDesigner"));
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            setHelpTopic("adminIssues");

            String issueDefName = getViewContext().getActionURL().getParameter(IssuesListView.ISSUE_LIST_DEF_NAME);
            IssueManager.EntryTypeNames names = IssueManager.getEntryTypeNames(getContainer(), issueDefName != null ? issueDefName : IssueListDef.DEFAULT_ISSUE_LIST_NAME);
            new ListAction(getViewContext()).addNavTrail(root);
            root.addChild(names.pluralName + " Admin Page", new ActionURL(AdminAction.class, getContainer()));
        }

        @Override
        public void validateCommand(IssuesDomainKindProperties form, Errors errors)
        {}

        @Override
        public boolean handlePost(IssuesDomainKindProperties form, BindException errors) throws Exception
        {
            // this allows for the shared domain case where we only want to update the issue list def options in this container
            ValidationException exception = IssuesListDefService.get().updateIssueDefinition(getContainer(), getUser(), null, null, form);
            return !exception.hasErrors();
        }

        @Override
        public URLHelper getSuccessURL(IssuesDomainKindProperties form)
        {
            return null;
        }
    }

    private static List<Group> getSelectableAssignmentGroups(Container c, User user)
    {
        return SecurityManager.getGroups(c.getProject(), true).stream()
                .filter(group -> !group.isGuests() && (!group.isUsers() || user.hasRootAdminPermission()))
                .toList();
    }

    @Marshal(Marshaller.Jackson)
    @RequiresPermission(AdminPermission.class)
    public static class GetProjectGroupsAction extends ReadOnlyApiAction<Object>
    {
        @Override
        public Object execute(Object form, BindException errors)
        {
            List<UserGroupForm> groups = new ArrayList<>();

            getSelectableAssignmentGroups(getContainer(), getUser()).forEach(group -> {
                String displayText = (group.isProjectGroup() ? "" : "Site: ") + group.getName();

                UserGroupForm userGroups = new UserGroupForm();
                userGroups.setUserId(group.getUserId());
                userGroups.setDisplayName(displayText);
                groups.add(userGroups);
            });

            return groups;
        }
    }

    @Marshal(Marshaller.Jackson)
    @RequiresPermission(AdminPermission.class)
    public static class GetUsersForGroupAction extends ReadOnlyApiAction<UserGroupForm>
    {
        @Override
        public Object execute(UserGroupForm form, BindException errors)
        {
            Integer groupId = form.getGroupId();
            Group group = null != groupId ? SecurityManager.getGroup(groupId) : null;
            // ensure group is in scope for the container
            boolean inScope = group != null && getSelectableAssignmentGroups(getContainer(), getUser())
                    .stream().anyMatch(g -> g.getUserId() == group.getUserId());
            // if either the specified group is null or we can't resolve the group we default to all
            // users with update in the current container.
            if (inScope || group == null)
            {
                return IssueManager.getUsersForGroup(getContainer(), group)
                    .map(user -> {
                        UserGroupForm userGroupForm = new UserGroupForm();
                        if (groupId != null)
                            userGroupForm.setGroupId(groupId);
                        userGroupForm.setUserId(user.getUserId());
                        userGroupForm.setDisplayName(user.getDisplayName(getUser()));
                        return userGroupForm;
                    })
                    .sorted(Comparator.comparing(UserGroupForm::getDisplayName, String.CASE_INSENSITIVE_ORDER))
                    .collect(Collectors.toList());
            }
            else
            {
                return Collections.emptyList();
            }
        }
    }

    public static class UserGroupForm
    {
        Integer groupId;
        Integer userId;
        String displayName;

        public Integer getGroupId()
        {
            return groupId;
        }

        public void setGroupId(Integer groupId)
        {
            this.groupId = groupId;
        }

        public String getDisplayName()
        {
            return displayName;
        }

        public void setDisplayName(String displayName)
        {
            this.displayName = displayName;
        }

        public Integer getUserId()
        {
            return userId;
        }

        public void setUserId(Integer userId)
        {
            this.userId = userId;
        }
    }

    @RequiresPermission(ReadPermission.class)
    public class RssAction extends SimpleViewAction
    {
        @Override
        public void checkPermissions() throws UnauthorizedException
        {
            setUnauthorizedType(UnauthorizedException.Type.sendBasicAuth);
            super.checkPermissions();
        }

        @Override
        public ModelAndView getView(Object o, BindException errors) throws Exception
        {
            getPageConfig().setTemplate(PageConfig.Template.None);
            DataRegion r = new DataRegion();
            TableInfo tinfo = IssuesSchema.getInstance().getTableInfoIssues();
            List<ColumnInfo> cols = tinfo.getColumns("IssueId,Created,CreatedBy,Area,Type,Title,AssignedTo,Priority,Status,Milestone");
            r.addColumns(cols);

            try (Results results = r.getResults(new RenderContext(getViewContext())))
            {
                ObjectFactory<IssueObject> f = ObjectFactory.Registry.getFactory(IssueObject.class);
                List<IssueObject> issues = f.handleArrayList(results);

                String urlString = getDetailsURL(getContainer(), 1, isPrint()).toString();
                String detailsURLPrefix = urlString.substring(0, urlString.length() - 1);

                WebPartView v = new JspView<>("/org/labkey/issue/view/rss.jsp", new RssBean(issues, detailsURLPrefix));
                v.setFrame(WebPartView.FrameType.NOT_HTML);

                return v;
            }
            catch (SQLException x)
            {
                throw new ServletException(x);
            }
        }

        @Override
        public void addNavTrail(NavTree root)
        {
        }

        private ActionURL getUrl()
        {
            return issueURL(RssAction.class);
        }
    }


    public static class RssBean
    {
        public List<IssueObject> issues;
        public String detailsURLPrefix;

        private RssBean(List<IssueObject> issues, String detailsURLPrefix)
        {
            this.issues = issues;
            this.detailsURLPrefix = detailsURLPrefix;
        }
    }


    @RequiresPermission(ReadPermission.class)
    public class JumpToIssueAction extends SimpleRedirectAction
    {
        @Override
        public ActionURL getRedirectURL(Object o)
        {
            String issueId = (String)getProperty("issueId");
            if (issueId != null)
            {
                issueId = issueId.trim();
                try
                {
                    int id = Integer.parseInt(issueId);
                    IssueObject issue = getIssue(id, true);
                    if (issue != null)
                    {
                        ActionURL url = getDetailsURL(getContainer(), issue.getIssueId(), false);
                        return url;
                    }
                }
                catch (NumberFormatException e)
                {
                    // fall through
                }

                //Search for the query term instead
                return urlProvider(SearchUrls.class).getSearchURL(getContainer(), issueId, IssueSearchResultTemplate.NAME);
            }

            ActionURL url = getViewContext().cloneActionURL();
            url.deleteParameters();
            url.addParameter("error", "Invalid issue ID or search term.");
            url.setAction(ListAction.class);
            url.addParameter(DataRegion.LAST_FILTER_PARAM, "true");

            return url;
        }
    }


    public static class IssueSearchResultTemplate implements SearchResultTemplate
    {
        public static final String NAME = "issue";

        @Override
        public String getName()
        {
            return NAME;
        }

        @Override
        public String getCategories()
        {
            return "issue";
        }

        @Override
        public SearchScope getSearchScope()
        {
            return SearchScope.FolderAndSubfolders;
        }

        @NotNull
        @Override
        public String getResultNameSingular()
        {
            return "issue";
        }

        @NotNull
        @Override
        public String getResultNamePlural()
        {
            return "issues";
        }

        @Override
        public boolean includeNavigationLinks()
        {
            return false;
        }

        @Override
        public boolean includeAdvanceUI()
        {
            return false;
        }

        @Override
        public HtmlString getExtraHtml(ViewContext ctx)
        {
            String q = ctx.getActionURL().getParameter("q");

            if (StringUtils.isNotBlank(q))
            {
                String status = ctx.getActionURL().getParameter("status");
                ActionURL statusResearchURL = ctx.cloneActionURL().deleteParameter("status");
                statusResearchURL.replaceParameter(ActionURL.Param._dc, (int)Math.round(1000 * Math.random()));

                StringBuilder html = new StringBuilder("<table width=100% cellpadding=\"0\" cellspacing=\"0\"><tr>\n");
                html.append("<td class=\"labkey-search-filter\">&nbsp;");

                appendStatus(html, null, status, "All", false, statusResearchURL);
                appendStatus(html, "Open", status, "Open", true, statusResearchURL);
                appendStatus(html, "Resolved", status, "Resolved", true, statusResearchURL);
                appendStatus(html, "Closed", status, "Closed", true, statusResearchURL);

                html.append("</td></tr></table>");
                return HtmlString.unsafe(html.toString());
            }
            else
            {
                return null;
            }
        }

        @Override
        public HtmlString getHiddenInputsHtml(ViewContext ctx)
        {
            String status = ctx.getActionURL().getParameter("status");
            if (status != null)
            {
                return InputBuilder.hidden().id("search-type").name("status").value(status).getHtmlString();
            }

            return null;
        }

        @Override
        public String reviseQuery(ViewContext ctx, String q)
        {
            String status = ctx.getActionURL().getParameter("status");

            if (null != status)
                return "+(" + q + ") +status:" + status;
            else
                return q;
        }

        private void appendStatus(StringBuilder sb, @Nullable String status, @Nullable String currentStatus, @NotNull String label, boolean addParam, ActionURL statusResearchURL)
        {
            sb.append("<span>");

            if (!Objects.equals(status, currentStatus))
            {
                sb.append("<a href=\"");

                if (addParam)
                    statusResearchURL = statusResearchURL.clone().addParameter("status", status);

                sb.append(PageFlowUtil.filter(statusResearchURL));
                sb.append("\">");
                sb.append(label);
                sb.append("</a>");
            }
            else
            {
                sb.append(label);
            }

            sb.append("</span>&nbsp;");
        }

        @Override
        public void addNavTrail(NavTree root, ViewContext ctx, @NotNull SearchScope scope, @Nullable String category)
        {
            String issueListDefName = IssueManager.getDefaultIssueListDefName(ctx.getContainer());
            String status = ctx.getActionURL().getParameter("status");
            String pluralName = IssueManager.getEntryTypeNames(ctx.getContainer(), issueListDefName != null ? issueListDefName : IssueListDef.DEFAULT_ISSUE_LIST_NAME).pluralName;
            root.addChild(pluralName + " List", issueURL(ctx.getContainer(), ListAction.class).addParameter(DataRegion.LAST_FILTER_PARAM, "true"));
            root.addChild("Search " + (null != status ? status + " " : "") + pluralName);
        }
    }


    // SearchForm and SearchAction are left for backward compatibility (e.g., firefox search plugins)
    public static class SearchForm
    {
        private String _q = null;

        public String getQ()
        {
            return _q;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setQ(String q)
        {
            _q = q;
        }
    }

    @SuppressWarnings({"UnusedDeclaration"})
    @RequiresPermission(ReadPermission.class)
    public static class SearchAction extends SimpleRedirectAction<SearchForm>
    {
        @Override
        public ActionURL getRedirectURL(SearchForm form)
        {
            return urlProvider(SearchUrls.class).getSearchURL(getContainer(), form.getQ(), IssueSearchResultTemplate.NAME);
        }
    }


    @RequiresPermission(ReadPermission.class)
    public class GetIssueAction extends ReadOnlyApiAction<IssueIdForm>
    {
        private JSONObject getUsers(Set<Integer> userIds)
        {
            var currentUser = getUser();
            var users = new JSONObject();
            for (var userId : userIds)
            {
                var user = UserManager.getUser(userId);

                if (user != null)
                    users.put(String.valueOf(user.getUserId()), User.getUserProps(user, currentUser, getContainer(), false));
            }
            return users;
        }

        @Override
        public ApiResponse execute(IssueIdForm issueIdForm, BindException errors)
        {
            User user = getUser();
            IssueObject issue = getIssue(issueIdForm.getIssueId(), false);
            if (issue == null)
                throw new NotFoundException("The issue : " + issueIdForm.getIssueId() + " was not found.");

            JSONObject jsonIssue = new JSONObject(issue);
            jsonIssue.remove("lastComment");
            jsonIssue.remove("class");

            if (!SecurityManager.canSeeUserDetails(getContainer(), getUser()))
            {
                jsonIssue.remove("notifyListUserEmail");
                jsonIssue.remove("notifyListEmail");
            }
            var userIds = new HashSet<Integer>();
            userIds.add(issue.getAssignedTo());
            userIds.add(issue.getCreatedBy());
            userIds.add(issue.getModifiedBy());

            JSONArray comments = new JSONArray();
            jsonIssue.put("comments", comments);
            for (CommentObject c : issue.getCommentObjects())
            {
                JSONObject jsonComment = new JSONObject(c);
                jsonComment.put("createdByName", c.getCreatedByName(user));
                jsonComment.put("comment", c.getHtmlComment());

                // attachments
                List<Attachment> attachments = new ArrayList<>(AttachmentService.get().getAttachments(new CommentAttachmentParent(c)));
                if (!attachments.isEmpty())
                {
                    // just return the attachment names
                    jsonComment.put("attachments", attachments.stream()
                            .map(Attachment::getName)
                            .collect(Collectors.toList()));
                }
                comments.put(comments.length(),  jsonComment);
                userIds.add(c.getCreatedBy());
                userIds.add(c.getModifiedBy());
            }
            jsonIssue.put("users", getUsers(userIds));
            jsonIssue.put("success", Boolean.TRUE);
            return new ApiSimpleResponse(jsonIssue);
        }
    }

    public static class EmailPrefsForm
    {
        private Integer[] _emailPreference = new Integer[0];
        private Integer _issueId;
        private String issueDefName;
        private int _savedPrefs;
        private String _message;

        public Integer[] getEmailPreference()
        {
            return _emailPreference;
        }

        public void setEmailPreference(Integer[] emailPreference)
        {
            _emailPreference = emailPreference;
        }

        public Integer getIssueId()
        {
            return _issueId;
        }

        public void setIssueId(Integer issueId)
        {
            _issueId = issueId;
        }

        public String getIssueDefName()
        {
            return issueDefName;
        }

        public void setIssueDefName(String issueDefName)
        {
            this.issueDefName = issueDefName;
        }

        public int getSavedPrefs()
        {
            return _savedPrefs;
        }

        public void setSavedPrefs(int savedPrefs)
        {
            _savedPrefs = savedPrefs;
        }

        public String getMessage()
        {
            return _message;
        }

        public void setMessage(String message)
        {
            _message = message;
        }
    }

    public static class IssuesForm extends BeanViewForm<IssueObject>
    {
        public IssuesForm()
        {
            super(IssueObject.class, IssuesSchema.getInstance().getTableInfoIssues(), extraProps());
            setValidateRequired(false);
        }

        private static Map<String, Class<?>> extraProps()
        {
            Map<String, Class<?>> map = new LinkedHashMap<>();
            map.put("action", String.class);
            map.put("callbackURL", String.class);
            return map;
        }

        public Issue.action getAction()
        {
            if (getValuesToBind().containsKey("action"))
                return parseEnumParameter(Issue.action.class, getAsString("action"), "action");

            throw new NotFoundException("No action specified");
        }

        public String getComment()
        {
            return getAsString("comment");
        }

        public String getNotifyList()
        {
            return getAsString("notifyList");
        }

        // XXX: change return value to typed ReturnURLString
        public String getCallbackURL()
        {
            return getAsString("callbackURL");
        }

        public String getBody()
        {
            return getAsString("body");
        }

        public String getPriority()
        {
            return getAsString("priority");
        }

        private String getIssueDefName()
        {
            return getAsString(IssuesListView.ISSUE_LIST_DEF_NAME);
        }

        private String getIssueDefId()
        {
            return getAsString(IssuesListView.ISSUE_LIST_DEF_ID);
        }

        // Make this method public
        @Override
        public void setTable(@NotNull TableInfo table)
        {
            super.setTable(table);
        }

        /**
         * A bit of a hack but to allow the mothership controller to continue to create issues
         * in the way that it previously did, we need to be able to tell the issues controller
         * to not handle the post, and just get the view.
         */
        public boolean getSkipPost()
        {
            return BooleanUtils.toBoolean(getAsString("skipPost"));
        }

        public ActionURL getForwardURL()
        {
            ActionURL url;
            String callbackURL = getCallbackURL();
            if (callbackURL != null)
            {
                url = new ActionURL(callbackURL).addParameter("issueId", "" + getBean().getIssueId());
                return url;
            }
            else
            {
                return getDetailsURL(getViewContext().getContainer(), getBean().getIssueId(), false);
            }
        }

        public int getIssueId()
        {
            return NumberUtils.toInt(getAsString("issueId"));
        }

        public boolean isDirty()
        {
            return BooleanUtils.toBoolean(getAsString("dirty"));
        }
    }

    public static class SummaryBean
    {
        public boolean hasPermission;
        public Collection<Map<String, Object>> bugs;
        public ActionURL insertURL;
        public String issueDefName;
    }

    @Override
    protected synchronized void afterAction(Throwable t)
    {
        super.afterAction(t);
    }

    public static class ListForm extends QueryForm
    {
        @NotNull
        @Override
        public String getSchemaName()
        {
            return IssuesQuerySchema.SCHEMA_NAME;
        }

        @Override
        protected UserSchema createSchema()
        {
            return new IssuesQuerySchema(getUser(), getContainer());
        }

    }

    public static class IssueIdForm
    {
        private int issueId = -1;

        public int getIssueId()
        {
            return issueId;
        }

        public void setIssueId(int issueId)
        {
            this.issueId = issueId;
        }
    }

    public static class MoveActionContainerScopingTestCase extends AbstractContainerScopingTest
    {
        @Test
        public void testMoveRequiresSourceAdmin() throws Exception
        {
            // Admin in the destination only
            // Positive control is in IssuesTest.moveIssueTest().
            assertCrossContainerMoveRejected(MoverScope.DESTINATION);
        }

        @Test
        public void testMoveRequiresDestinationAdmin() throws Exception
        {
            // Admin in the source only: driving the action through the source folder gets past @RequiresPermission and
            // the source-admin guard, so the move's outcome turns solely on the destination-admin guard -> 403.
            assertCrossContainerMoveRejected(MoverScope.SOURCE);
        }

        private enum MoverScope { SOURCE, DESTINATION }

        /**
         * Create a source and destination folder, put an issue in the source (owned by the site admin), then attempt to
         * move it as a caller who is a folder admin in exactly one of the two folders ({@code moverScope}).
         */
        private void assertCrossContainerMoveRejected(MoverScope moverScope) throws Exception
        {
            User admin = getAdmin();
            Container source = createContainer("Source"); // the issue lives here
            Container dest = createContainer("Dest");

            ensureIssuesEnabled(source);

            // Create an issue in the source folder (as the site admin)
            int issueId = createTestIssue(source, admin, "Scoping test issue");

            // A folder admin in exactly one of the two folders; drive the action through that folder
            Container moverFolder = moverScope == MoverScope.SOURCE ? source : dest;
            User mover = createUserInRole(moverFolder, FolderAdminRole.class);
            // Make them a reader in the other folder
            grantRole(mover, moverScope == MoverScope.SOURCE ? dest : source, ReaderRole.class);

            ActionURL url = new ActionURL(MoveAction.class, moverFolder)
                    .addParameter("issueIds", String.valueOf(issueId))
                    .addParameter("targetContainerId", dest.getId());
            assertStatus(HttpServletResponse.SC_FORBIDDEN, post(url, mover));

            // The issue must remain in its source container
            assertNotNull("Issue should still exist in its source folder", IssueManager.getIssue(source, admin, issueId));
        }

        private static void ensureIssuesEnabled(Container c)
        {
            Module issueModule = ModuleLoader.getInstance().getModule(IssuesModule.NAME);
            Set<Module> activeModules = c.getActiveModules();
            if (!activeModules.contains(issueModule))
            {
                Set<Module> newActiveModules = new HashSet<>(activeModules);
                newActiveModules.add(issueModule);
                c.setActiveModules(newActiveModules);
            }
            if (IssueManager.getIssueListDef(c, IssueListDef.DEFAULT_ISSUE_LIST_NAME) == null)
                IssueManager.createIssueListDef(c, TestContext.get().getUser(), IssueDefDomainKind.NAME, IssueListDef.DEFAULT_ISSUE_LIST_NAME);
        }
    }

    /**
     * GitHub Issue #1243 regression test.
     */
    public static class GetUsersForGroupScopingTestCase extends AbstractContainerScopingTest
    {
        private static final String PROJECT_A = "IssuesGroupScopingA";
        private static final String PROJECT_B = "IssuesGroupScopingB";

        private Container _projectA;
        private Group _groupA;
        private Group _groupB;
        private User _member;

        @Before
        public void setup() throws Exception
        {
            deleteProjects();
            User admin = getAdmin();
            _projectA = ContainerManager.createContainer(ContainerManager.getRoot(), PROJECT_A, admin);
            Container projectB = ContainerManager.createContainer(ContainerManager.getRoot(), PROJECT_B, admin);

            // Security groups must be associated with a project, so each group's container is its owning project.
            _groupA = SecurityManager.createGroup(_projectA, "ScopingGroupA", admin);
            _groupB = SecurityManager.createGroup(projectB, "ScopingGroupB", admin);

            // A user who can be assigned issues in project A (UpdatePermission via Editor) and is a member of both groups.
            _member = createUserInRole(_projectA, EditorRole.class);
            SecurityManager.addMember(_groupA, _member);
            SecurityManager.addMember(_groupB, _member);
        }

        @After
        public void tearDown()
        {
            deleteProjects();
        }

        @Test
        public void doesNotEnumerateAnotherProjectsGroupMembers() throws Exception
        {
            // group B is in a different project from the source request.
            String content = requestUsersForGroup(_projectA, _groupB).getContentAsString();
            assertFalse("A group id from another project must not enumerate that group's members through this folder",
                    content.contains("\"userId\" : " + _member.getUserId()));
        }

        @Test
        public void enumeratesOwnProjectGroupMembers() throws Exception
        {
            // Control: the request project's own group resolves in scope and returns its members.
            String content = requestUsersForGroup(_projectA, _groupA).getContentAsString();
            assertTrue("An in-project group id must enumerate its members",
                    content.contains("\"userId\" : " + _member.getUserId()));
        }

        private MockHttpServletResponse requestUsersForGroup(Container project, Group group) throws Exception
        {
            ActionURL url = new ActionURL(GetUsersForGroupAction.class, project)
                    .addParameter("groupId", group.getUserId());
            return get(url, getAdmin());
        }

        private void deleteProjects()
        {
            User admin = getAdmin();
            for (String name : new String[]{PROJECT_A, PROJECT_B})
            {
                Container c = ContainerManager.getForPath("/" + name);
                if (c != null)
                    ContainerManager.deleteAll(c, admin);
            }
            _projectA = null;
        }
    }

    /**
     * GitHub Issue 1317 regression test.
     */
    public static class GetIssuePermissionTestCase extends AbstractIssuesTestCase
    {
        private static final String ISSUE_TITLE = "getIssue() permission test issue";

        @Test
        public void testSubmitterCannotReadIssue() throws Exception
        {
            Container c = createIssuesContainer("Submitter");
            int issueId = createTestIssue(c, getAdmin(), ISSUE_TITLE);

            // A reader should be able to access the issue
            User reader = createUserInRole(c, ReaderRole.class);
            IssueObject asReader = IssueManager.getIssue(c, reader, issueId);
            assertNotNull("Reader should be able to read the issue", asReader);
            assertEquals(ISSUE_TITLE, asReader.getTitle());

            // A submitter holds InsertPermission but not ReadPermission, so the issue shouldn't be accessible.
            User submitter = createUserInRole(c, SubmitterRole.class);
            assertNull("Submitter should not be able to read an issue", IssueManager.getIssue(c, submitter, issueId));
            assertNull("Submitter should not be able to read an issue in an unspecified container", IssueManager.getIssue(null, submitter, issueId));
        }
    }

    /**
     * GitHub Issue 2029 regression test.
     */
    public static class TruncateIssuesTestCase extends AbstractIssuesTestCase
    {
        @Test
        public void testFolderAdminCannotTruncateAcrossFolders() throws Exception
        {
            User admin = getAdmin();
            Container mine = createIssuesContainer("Mine");
            Container other = createIssuesContainer("Other");
            int myIssueId = createRelatedIssuePair(mine, admin);
            int otherIssueId = createRelatedIssuePair(other, admin);

            User folderAdmin = createUserInRole(mine, FolderAdminRole.class);
            UserSchema schema = QueryService.get().getUserSchema(folderAdmin, mine, IssuesQuerySchema.SCHEMA_NAME);
            TableInfo table = schema.getTable(IssuesQuerySchema.TableType.RelatedIssues.name());
            QueryUpdateService qus = table.getUpdateService();
            assertNotNull(qus);

            // The related-issues table has no container column, so a truncate would reach every folder
            assertThrows(UnauthorizedException.class, () -> qus.truncateRows(folderAdmin, mine, null, null));

            assertEquals("Links in the folder admin's own folder should remain", 1, countRelatedIssues(myIssueId));
            assertEquals("Links in another folder should remain", 1, countRelatedIssues(otherIssueId));
        }

        @Test
        public void testFolderAdminCanTruncateIssueList() throws Exception
        {
            User admin = getAdmin();
            Container mine = createIssuesContainer("IssueList");
            Container other = createIssuesContainer("OtherIssueList");
            int myIssueId = createTestIssue(mine, admin, "Truncated issue");
            int otherIssueId = createTestIssue(other, admin, "Untouched issue");

            User editor = createUserInRole(mine, EditorRole.class);
            assertFalse("Only folder admins may truncate an issue list", getIssuesTable(editor, mine).hasPermission(editor, DeletePermission.class));

            User folderAdmin = createUserInRole(mine, FolderAdminRole.class);
            TableInfo table = getIssuesTable(folderAdmin, mine);
            // TruncateTableAction requires DeletePermission on the table
            assertTrue(table.hasPermission(folderAdmin, DeletePermission.class));
            QueryUpdateService qus = table.getUpdateService();
            assertNotNull(qus);
            assertThrows(UnauthorizedException.class, () -> qus.deleteRows(folderAdmin, mine, List.of(Map.of("IssueId", myIssueId)), null, null));

            qus.truncateRows(folderAdmin, mine, null, null);
            assertNull("Issue should be gone after truncate", IssueManager.getIssue(mine, admin, myIssueId));
            assertNotNull("Issue in another folder should remain", IssueManager.getIssue(other, admin, otherIssueId));
        }

        private TableInfo getIssuesTable(User user, Container c)
        {
            return QueryService.get().getUserSchema(user, c, IssuesQuerySchema.SCHEMA_NAME).getTable(IssueListDef.DEFAULT_ISSUE_LIST_NAME);
        }

        // Returns the id of the issue that carries the link
        private int createRelatedIssuePair(Container c, User user)
        {
            int target = createTestIssue(c, user, "Truncate target");
            return createTestIssue(c, user, "Truncate source", target);
        }

        private long countRelatedIssues(int issueId)
        {
            return new TableSelector(IssuesSchema.getInstance().getTableInfoRelatedIssues(),
                    new SimpleFilter(FieldKey.fromParts("IssueId"), issueId), null).getRowCount();
        }
    }

    private static abstract class AbstractIssuesTestCase extends AbstractContainerScopingTest
    {
        protected Container createIssuesContainer(String name)
        {
            Container c = createContainer(name, ModuleLoader.getInstance().getModule(IssuesModule.NAME));
            IssueManager.createIssueListDef(c, getAdmin(), IssueDefDomainKind.NAME, IssueListDef.DEFAULT_ISSUE_LIST_NAME);
            return c;
        }
    }

    private static int createTestIssue(Container c, User user, String title, Integer... relatedIssueIds)
    {
        IssueObject issue = new IssueObject();
        issue.open(c, user);
        issue.setAssignedTo(user.getUserId());
        issue.setTitle(title);
        issue.setPriority("3");
        issue.setIssueDefName(IssueListDef.DEFAULT_ISSUE_LIST_NAME);
        issue.setRelatedIssues(List.of(relatedIssueIds));
        ObjectFactory.Registry.getFactory(IssueObject.class).toMap(issue, issue.getProperties());
        IssueManager.saveIssue(user, c, issue);
        return issue.getIssueId();
    }
}
