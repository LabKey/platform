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

package org.labkey.wiki;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.collections4.MultiValuedMap;
import org.apache.commons.collections4.multimap.ArrayListValuedHashMap;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.labkey.api.action.ApiResponse;
import org.labkey.api.action.ApiSimpleResponse;
import org.labkey.api.action.BaseViewAction;
import org.labkey.api.action.ConfirmAction;
import org.labkey.api.action.FormHandlerAction;
import org.labkey.api.action.FormViewAction;
import org.labkey.api.action.MutatingApiAction;
import org.labkey.api.action.ReadOnlyApiAction;
import org.labkey.api.action.ReturnUrlForm;
import org.labkey.api.action.SimpleViewAction;
import org.labkey.api.action.SpringActionController;
import org.labkey.api.admin.AdminUrls;
import org.labkey.api.attachments.Attachment;
import org.labkey.api.attachments.AttachmentDownloadTestUtil.InlineParam;
import org.labkey.api.attachments.AttachmentDownloadTestUtil.UploadedFile;
import org.labkey.api.attachments.AttachmentForm;
import org.labkey.api.attachments.AttachmentParent;
import org.labkey.api.attachments.AttachmentService;
import org.labkey.api.attachments.BaseDownloadAction;
import org.labkey.api.collections.IntHashMap;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.PropertyManager;
import org.labkey.api.data.PropertyManager.WritablePropertyMap;
import org.labkey.api.exceptions.OptimisticConflictException;
import org.labkey.api.module.FolderType;
import org.labkey.api.module.FolderTypeManager;
import org.labkey.api.module.Module;
import org.labkey.api.module.ModuleLoader;
import org.labkey.api.search.SearchService;
import org.labkey.api.security.ActionNames;
import org.labkey.api.security.RequiresLogin;
import org.labkey.api.security.RequiresPermission;
import org.labkey.api.security.User;
import org.labkey.api.security.UserManager;
import org.labkey.api.security.WikiTermsOfUseProvider;
import org.labkey.api.security.permissions.AbstractActionPermissionTest;
import org.labkey.api.security.permissions.AbstractContainerScopingTest;
import org.labkey.api.security.permissions.AdminPermission;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.security.permissions.UpdatePermission;
import org.labkey.api.security.roles.AuthorRole;
import org.labkey.api.security.roles.EditorRole;
import org.labkey.api.security.roles.FolderAdminRole;
import org.labkey.api.security.roles.ReaderRole;
import org.labkey.api.settings.AdminConsole;
import org.labkey.api.settings.AppProps;
import org.labkey.api.test.TestWhen;
import org.labkey.api.util.DOM;
import org.labkey.api.util.GUID;
import org.labkey.api.util.HtmlString;
import org.labkey.api.util.HtmlStringBuilder;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.Pair;
import org.labkey.api.util.Path;
import org.labkey.api.util.TestContext;
import org.labkey.api.util.logging.LogHelper;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.GridView;
import org.labkey.api.view.HtmlView;
import org.labkey.api.view.HttpView;
import org.labkey.api.view.JspView;
import org.labkey.api.view.NavTree;
import org.labkey.api.view.NavTreeManager;
import org.labkey.api.view.NotFoundException;
import org.labkey.api.view.Portal;
import org.labkey.api.view.RedirectException;
import org.labkey.api.view.UnauthorizedException;
import org.labkey.api.view.VBox;
import org.labkey.api.view.ViewContext;
import org.labkey.api.view.ViewServlet;
import org.labkey.api.view.WebPartConfigurationException;
import org.labkey.api.view.WebPartFactory;
import org.labkey.api.view.WebPartView;
import org.labkey.api.view.template.PageConfig;
import org.labkey.api.view.template.PageConfig.Template;
import org.labkey.api.wiki.FormattedHtml;
import org.labkey.api.wiki.WikiPartFactory;
import org.labkey.api.wiki.WikiRendererType;
import org.labkey.api.wiki.WikiRenderingService.SubstitutionMode;
import org.labkey.wiki.DiffMatchPatch.Diff;
import org.labkey.wiki.model.Wiki;
import org.labkey.wiki.model.WikiEditModel;
import org.labkey.wiki.model.WikiTree;
import org.labkey.wiki.model.WikiVersion;
import org.labkey.wiki.model.WikiVersionsGrid;
import org.labkey.wiki.model.WikiView;
import org.labkey.wiki.view.PermanentRedirectException;
import org.springframework.beans.MutablePropertyValues;
import org.springframework.validation.BindException;
import org.springframework.validation.Errors;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.Controller;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.labkey.api.attachments.AttachmentDownloadTestUtil.FILES;
import static org.labkey.api.attachments.AttachmentDownloadTestUtil.assertDownload;
import static org.labkey.api.attachments.AttachmentDownloadTestUtil.expectInline;

public class WikiController extends SpringActionController
{
    private static final Logger LOG = LogHelper.getLogger(WikiController.class, "Wiki action debugging");
    private static final DefaultActionResolver _actionResolver = new DefaultActionResolver(WikiController.class);

    public WikiController()
    {
        setActionResolver(_actionResolver);
    }

    public static void registerAdminConsoleLinks()
    {
        AdminConsole.addLink(AdminConsole.SettingsLinkType.Management, "site-wide terms of use", getEditWikiURL(ContainerManager.getRoot(), EditWikiAction.class, WikiTermsOfUseProvider.TERMS_OF_USE_WIKI_NAME, true), AdminPermission.class);
    }

    protected BaseWikiPermissions getPermissions()
    {
        //if we need to do anything more complicated, return various derived classes based on context
        return new BaseWikiPermissions(getUser(), getContainer());
    }

    @Override
    protected @Nullable HttpView<PageConfig> getTemplate(ViewContext context, ModelAndView mv, Controller action, PageConfig page)
    {
        HttpView<PageConfig> template = super.getTemplate(context, mv, action, page);

        if (null != template && !(action instanceof EditWikiAction) && page.getTemplate() != Template.Print)
        {
            VBox vbox = new VBox();

            vbox.addView(SearchService.get().getSearchView(false, 0, false, true));

            for (WikiPartFactory factory : WikiManager.get().getWikiPartFactories())
            {
                if (factory.shouldInclude(context))
                {
                    try
                    {
                        WebPartFactory wbf = factory.getWebPartFactory();
                        vbox.addView(wbf.getWebPartView(context, wbf.createWebPart()));
                    }
                    catch (WebPartConfigurationException ignored) {}
                }
            }

            WikiTOC toc = new WikiTOC(context);
            page.addClientDependencies(toc.getClientDependencies());
            vbox.addView(toc); //TODO: establish insertion order?

            template.setView(WebPartFactory.LOCATION_RIGHT, vbox);
        }

        return template;
    }

    public static class CustomizeWikiPartView extends JspView<Portal.WebPart>
    {
        private List<Container> _containerList;
        private Map<String, String> _containerNameTitleMap;

        public CustomizeWikiPartView(Portal.WebPart webPart)
        {
            super("/org/labkey/wiki/view/customizeWiki.jsp", webPart);
        }

        @Override
        public void prepareWebPart(Portal.WebPart webPart) throws ServletException
        {
            super.prepareWebPart(webPart);

            ViewContext context = getViewContext();

            //get all containers that include wiki pages
            _containerList = populateWikiContainerList(context);
            if (!_containerList.contains(context.getContainer()))
                _containerList.addFirst(context.getContainer());

            //get wiki page list for the currently stored container (or current container if null)
            Container cStored;

            if (webPart == null)
                cStored = context.getContainer();
            else
            {
                String id = webPart.getPropertyMap().get("webPartContainer");
                //is this still a valid container id? if not, use current container
                //also use the current container if the stored container doesn't
                //have any pages left in it
                cStored = id == null ? context.getContainer() : ContainerManager.getForId(id);

                if (cStored == null || !_containerList.contains(cStored))
                {
                    cStored = context.getContainer();

                    //reset the webPartContainer property so that customizeWiki.jsp selects the correct one in the UI
                    webPart.getPropertyMap().put("webPartContainer", cStored.getId());
                }
            }

            _containerNameTitleMap = WikiSelectManager.getNameTitleMap(cStored);
        }

        public List<Container> getContainerList()
        {
            return _containerList;
        }

        public Map<String, String> getContainerNameTitleMap()
        {
            return _containerNameTitleMap;
        }
    }

    public static List<Container> populateWikiContainerList(ViewContext context)
    {
        //retrieve all containers
        MultiValuedMap<Container, Container> mm = ContainerManager.getContainerTree();

        //get wikis for containers recursively
        List<Container> children = new ArrayList<>();
        populateWikiContainerListRecursive(context, ContainerManager.getRoot(), children, mm);

        return children;
    }

    private static void populateWikiContainerListRecursive(ViewContext context, Container c, List<Container> children, MultiValuedMap<Container, Container> mm)
    {
        //get a list of containers in root and add to arraylist
        Collection<Container> arrCont = mm.get(c);

        //check for children
        if (arrCont != null)
        {
            for (Container cChild : arrCont)
            {
                //does user have permissions to read this container?
                //add this container if it contains any wiki pages or if it's the current container
                if (cChild.hasPermission(context.getUser(), ReadPermission.class) &&
                        (cChild.getId().equals(context.getContainer().getId()) || WikiSelectManager.hasPages(cChild)))
                {
                    children.add(cChild);
                }

                //check container's children
                populateWikiContainerListRecursive(context, cChild, children, mm);
            }
        }
    }

    private ActionURL getBeginURL(Container c)
    {
        return getPageURL(getDefaultPage(c), c);
    }

    public static ActionURL getPageURL(Container c, @Nullable String name)
    {
        return getWikiURL(c, PageAction.class, name);
    }

    public static ActionURL getEditWikiURL(Container c, Class<? extends Controller> actionClass, @Nullable String name, Boolean create)
    {
        ActionURL url = getWikiURL(c, actionClass, name);
        if (create)
            url.addParameter("create", 1);

        return url;
    }

    public static ActionURL getWikiURL(Container c, Class<? extends Controller> actionClass, @Nullable String name)
    {
        ActionURL url = new ActionURL(actionClass, c);

        if (null != name)
            url.addParameter("name", name);

        return url;
    }

    /**
     * This method represents the point of entry into the pageflow
     */
    @RequiresPermission(ReadPermission.class)
    public class BeginAction extends SimpleViewAction<Object>
    {
        @SuppressWarnings("UnusedDeclaration")
        public BeginAction()
        {
        }

        public BeginAction(ViewContext ctx)
        {
            setViewContext(ctx);
        }

        @Override
        public ModelAndView getView(Object o, BindException errors)
        {
            return HttpView.redirect(getUrl());
        }

        public ActionURL getUrl()
        {
            return getBeginURL(getContainer());
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            root.addChild("Start Page", getUrl());
        }
    }

    public static Wiki getDefaultPage(Container c)
    {
        //look for page named "default"
        Wiki wiki = WikiSelectManager.getWiki(c, "default");

        //handle case where no page named "default" exists by getting first page in ordered list
        //note that this does not automatically display page selected on web part customize. should it?
        if (wiki == null)
        {
            if (!WikiSelectManager.hasPages(c))
            {
                wiki = new Wiki(c, "default");
            }
            else
            {
                String firstName = WikiSelectManager.getPageNames(c).getFirst();
                wiki = WikiSelectManager.getWiki(c, firstName);
            }
        }

        return wiki;
    }

    @RequiresPermission(ReadPermission.class) //will test explicitly below
    public class DeleteAction extends ConfirmAction<WikiNameForm>
    {
        private Wiki _wiki = null;

        @Override
        public String getConfirmText()
        {
            return "Delete";
        }

        @Override
        public ModelAndView getConfirmView(WikiNameForm form, BindException errors)
        {
            if (getPageConfig().getTitle() == null)
                setTitle("Delete Wiki");
            _wiki = WikiSelectManager.getWiki(getContainer(), form.getName());
            if (null == _wiki)
                throw new NotFoundException();

            BaseWikiPermissions perms = getPermissions();
            if (!perms.allowDelete(_wiki))
                throw new UnauthorizedException("You do not have permissions to delete this wiki page");

            // GH Issue 1468: warn up front, rather than failing on submit, when the subtree can't be deleted
            return new JspView<>("/org/labkey/wiki/view/wikiDelete.jsp", new WikiDeleteBean(_wiki, findUndeletableDescendant(perms, _wiki)));
        }

        @Override
        public boolean handlePost(WikiNameForm form, BindException errors) throws Exception
        {
            Container c = getContainer();
            _wiki = WikiSelectManager.getWiki(c, form.getName());
            if (null == _wiki)
                throw new NotFoundException();

            BaseWikiPermissions perms = getPermissions();
            if (!perms.allowDelete(_wiki))
                throw new UnauthorizedException("You do not have permissions to delete this wiki page");

            // GH Issue 1468: permission on the root page (e.g., as its creator) doesn't extend to descendants created by
            // others. Check the whole subtree up front so the delete is all-or-nothing, then check each page again just
            // before it's deleted to catch any child added concurrently.
            if (form.getIsDeletingSubtree())
            {
                Wiki blocked = findUndeletableDescendant(perms, _wiki);
                if (null != blocked)
                    throw undeletableDescendantException(blocked);
            }

            try
            {
                //delete page and all versions
                getWikiManager().deleteWiki(getUser(), c, _wiki, form.getIsDeletingSubtree(), descendant -> {
                    if (!perms.allowDelete(descendant))
                        throw undeletableDescendantException(descendant);
                });
            }
            catch (OptimisticConflictException e)
            {
                // Issue 13549: if someone else already deleted the wiki, no need to throw exception
            }
            return true;
        }

        // Returns the first descendant (depth-first) the user cannot delete, or null if all are deletable.
        // A single blocked page prevents the subtree delete, so there's no need to collect every blocked page.
        private @Nullable Wiki findUndeletableDescendant(BaseWikiPermissions perms, Wiki wiki)
        {
            for (Wiki child : wiki.children())
            {
                if (!perms.allowDelete(child))
                    return child;

                Wiki blocked = findUndeletableDescendant(perms, child);
                if (null != blocked)
                    return blocked;
            }
            return null;
        }

        private UnauthorizedException undeletableDescendantException(Wiki descendant)
        {
            return new UnauthorizedException("You do not have permissions to delete the child wiki page '" + descendant.getName() + "', so this wiki subtree can't be deleted");
        }

        @Override
        public void validateCommand(WikiNameForm wikiNameForm, Errors errors)
        {
        }

        @Override
        public @NotNull ActionURL getSuccessURL(WikiNameForm wikiNameForm)
        {
            return new BeginAction(getViewContext()).getUrl();
        }

        @Override
        public ActionURL getCancelUrl()
        {
            return new PageAction(getViewContext(), _wiki, null).getUrl();
        }

        @Override
        public ActionURL getFailURL(WikiNameForm wikiNameForm, BindException errors)
        {
            return _wiki != null ? new ManageAction(getViewContext(), _wiki).getUrl() : null;
        }
    }

    public record WikiDeleteBean(Wiki wiki, @Nullable Wiki undeletableDescendant){}

    public enum NextAction
    {
        page(PageAction.class), manage(ManageAction.class), edit(EditWikiAction.class);

        private final Class<? extends Controller> _action;

        NextAction(Class<? extends Controller> action)
        {
            _action = action;
        }

        public Class<? extends Controller> getAction()
        {
            return _action;
        }
    }

    @RequiresPermission(ReadPermission.class) //will test explicitly below
    public class ManageAction extends FormViewAction<WikiManageForm>
    {
        private Wiki _wiki = null;
        private WikiVersion _wikiVersion = null;
        private boolean _isRename = false;

        @SuppressWarnings({"UnusedDeclaration"})
        public ManageAction()
        {
        }

        ManageAction(ViewContext ctx, Wiki wiki)
        {
            setViewContext(ctx);
            _wiki = wiki;
        }

        @Override
        public ModelAndView getView(WikiManageForm form, boolean reshow, BindException errors)
        {
            String name = form.getNewName();

            if (name == null || (errors != null && errors.getErrorCount()>0))
                name = form.getName();

            _wiki = WikiSelectManager.getWiki(getContainer(), name);

            if (null == _wiki)
                throw new NotFoundException();

            BaseWikiPermissions perms = getPermissions();

            if (!perms.allowUpdate(_wiki))
                throw new UnauthorizedException("You do not have permissions to manage this wiki page");

            ManageBean bean = new ManageBean();
            bean.wiki = _wiki;
            bean.pageNames = WikiSelectManager.getPageNames(getContainer());
            bean.siblings = WikiSelectManager.getChildren(getContainer(), _wiki.getParent());
            bean.possibleParents = WikiSelectManager.getPossibleParents(getContainer(), _wiki);
            bean.aliases = new ArrayList<>(WikiSelectManager.getAliases(getContainer(), _wiki.getRowId()));

            JspView<ManageBean> manageView = new JspView<>("/org/labkey/wiki/view/wikiManage.jsp", bean, errors);
            manageView.setTitle("Wiki Configuration");
            getPageConfig().setFocusId("name");

            return manageView;
        }

        public static class ManageBean
        {
            public Wiki wiki;
            public List<String> pageNames;
            public Collection<WikiTree> siblings;
            public Set<WikiTree> possibleParents;
            public Collection<String> aliases;
        }

        @Override
        public void validateCommand(WikiManageForm form, Errors errors)
        {
            //check name
            String originalName = form.getName();
            String newName = form.getNewName();
            if (originalName == null)
            {
                errors.rejectValue("name", ERROR_MSG, "You must provide a name for this page.");
            }
            else if (newName != null && !newName.equalsIgnoreCase(originalName))
            {
                // rename - check for existing wiki with this name
                if (WikiManager.wikiNameExists(getContainer(), newName))
                    errors.rejectValue("name", ERROR_MSG, "A page with the name '" + newName + "' already exists in this folder. Please choose a different name.");
                _isRename = true;
            }
        }

        @Override
        public boolean handlePost(WikiManageForm form, BindException errors)
        {
            String originalName = form.getName();
            String newName = _isRename ? form.getNewName() : originalName;
            Container c = getContainer();
            Wiki wiki = WikiSelectManager.getWiki(c, originalName);

            if (null == wiki)
            {
                throw new NotFoundException();
            }

            _wiki = new Wiki(wiki); // Clone so we don't mutate the cached copy

            BaseWikiPermissions perms = getPermissions();
            if (!perms.allowUpdate(_wiki))
                throw new UnauthorizedException("You do not have permissions to manage this wiki page");

            // Get the latest version based on previous properties
            WikiVersion versionOld = _wiki.getLatestVersion();

            // Now update wiki with newly submitted properties

            _wiki.setName(newName);
            _wiki.setParent(form.getParent());
            _wiki.setShouldIndex(form.isShouldIndex());
            String title = form.getTitle() == null ? newName : form.getTitle();

            //update version only if title has changed
            if (versionOld.getTitle().compareTo(title) != 0)
            {
                // Make a copy, otherwise we're changing the cached copy, and updateWiki() will think nothing changed.
                _wikiVersion = new WikiVersion(versionOld);
                _wikiVersion.setTitle(title);
            }
            else
            {
                _wikiVersion = null;
            }

            List<String> newAliases = new ArrayList<>();

            // Update aliases
            if (_isRename && form.isAddAlias())
            {
                newAliases.add(originalName);
            }
            if (null != form.getAliases())
            {
                Arrays.stream(form.getAliases().split("\n"))
                    .map(StringUtils::trimToNull)
                    .filter(Objects::nonNull)
                    .forEach(newAliases::add);
                newAliases.sort(String.CASE_INSENSITIVE_ORDER);
            }
            Collection<String> existingAliases = WikiSelectManager.getAliases(getContainer(), _wiki.getRowId());
            if (!newAliases.equals(existingAliases))
            {
                try
                {
                    // Best effort for alias editing -- reshow with error message if duplicates are encountered, but
                    // regardless of errors here, complete all other edits.
                    WikiManager.get().replaceAliases(_wiki, newAliases, errors);
                }
                finally
                {
                    WikiCache.uncache(c, wiki, true);
                }
            }

            getWikiManager().updateWiki(getUser(), _wiki, _wikiVersion, false);

            int[] siblingOrder = form.getSiblingOrderArray();

            if (siblingOrder.length > 0)
            {
                List<Wiki> siblings = WikiSelectManager.getChildWikis(getContainer(), _wiki.getParent());
                updateDisplayOrder(siblings, siblingOrder);
            }

            return !errors.hasErrors();
        }

        @Override
        public ActionURL getSuccessURL(WikiManageForm form)
        {
            ActionURL nextPage = getViewContext().cloneActionURL();
            nextPage.setAction(PageAction.class);
            try
            {
                // Check if we have a request of where to send the user next
                String nextActionString = form.getNextAction();
                if (nextActionString != null && !nextActionString.isEmpty())
                {
                    nextPage.setAction(NextAction.valueOf(nextActionString).getAction());
                }
            }
            catch (IllegalArgumentException ignored) {}
            nextPage.deleteParameters();
            nextPage.addParameter("name", _wiki.getName());
            return nextPage;
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            setHelpTopic("wikiUserGuide#manage");
            if (null == _wikiVersion)
                _wikiVersion = _wiki.getLatestVersion();
            new PageAction(getViewContext(), _wiki, _wikiVersion).addNavTrail(root);
            root.addChild("Manage \"" + _wikiVersion.getTitle() + "\"");
        }

        public ActionURL getUrl()
        {
            return new ActionURL(ManageAction.class, getContainer()).addParameter("name", _wiki.getName());
        }
    }

    private void updateDisplayOrder(List<Wiki> pages, int[] order)
    {
        if (!verifyOrder(pages, order))
        {
            for (int i = 0; i < order.length; i++)
            {
                for (Wiki sibling : pages)
                {
                    if (sibling.getRowId() == order[i])
                    {
                        sibling.setDisplayOrder(i + 1);
                        getWikiManager().updateWiki(getUser(), sibling, null, false);
                        break;
                    }
                }
            }
        }
    }

    private boolean verifyOrder(List<Wiki> wikis, int[] ids)
    {
        if (ids.length != wikis.size())
            return false;
        int i = 0;
        for (Wiki page : wikis)
        {
            if (page.getRowId() != ids[i++])
                return false;
        }
        return true;
    }

    public static ActionURL getDownloadURL(Container c, Wiki wiki, String filename)
    {
        return new ActionURL(DownloadAction.class, c)
            .addParameter("entityId", wiki.getEntityId())
            .addParameter("name", filename);
    }

    @RequiresPermission(ReadPermission.class)
    public class DownloadAction extends BaseDownloadAction<AttachmentForm>
    {
        @Override
        public @Nullable Pair<AttachmentParent, String> getAttachment(AttachmentForm form)
        {
            Wiki wiki = getWikiManager().getWikiByEntityId(getContainer(), form.getEntityId());
            if (null == wiki)
                throw new NotFoundException("Unable to find wiki page");

            return new Pair<>(wiki.getAttachmentParent(), form.getName());
        }
    }

    public class PrintMultipleBean
    {
        public Set<WikiTree> wikiTrees;
        public String displayName = getUser().getDisplayName(getUser());

        private PrintMultipleBean(Set<WikiTree> wikis)
        {
            wikiTrees = wikis;
        }
    }

    private abstract class PrintMultipleAction<FORM> extends SimpleViewAction<FORM>
    {
        @Override
        public ModelAndView getView(FORM form, BindException errors)
        {
            getPageConfig().setRobotsNone();
            Container c = getContainer();
            Set<WikiTree> wikiTrees = getWikiTrees(form, c);

            JspView<PrintMultipleBean> v = new JspView<>("/org/labkey/wiki/view/wikiPrintAll.jsp", new PrintMultipleBean(wikiTrees));
            // Rendering everything early to collect and add the client dependencies to the view; the JSP will re-render
            // everything, but double rendering is likely better than holding all rendered content in memory.
            wikiTrees.forEach(tree -> {
                Wiki wiki = WikiSelectManager.getWiki(c, tree.getName());
                WikiVersion version = wiki.getLatestVersion();
                if (version != null)
                    version.render(v, c, wiki);
            });
            v.setFrame(WebPartView.FrameType.NONE);
            getPageConfig().setTemplate(Template.Print);

            return v;
        }

        @Override
        public String getCommandClassMethodName()
        {
            return "getWikiTrees";
        }

        public abstract Set<WikiTree> getWikiTrees(FORM form, Container c);
    }

    // Require update to prevent bots from excessive crawling of expensive action, GitHub Issue #1415
    @RequiresPermission(UpdatePermission.class)
    public class PrintAllAction extends PrintMultipleAction<Object>
    {
        @Override
        public Set<WikiTree> getWikiTrees(Object o, Container c)
        {
            return WikiSelectManager.getWikiTrees(c);
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            root.addChild("Print all pages in " + getContainer().getPath());
        }
    }

    // Require update to prevent bots from excessive crawling of expensive action, GitHub Issue #1415
    @RequiresPermission(UpdatePermission.class)
    public class PrintBranchAction extends PrintMultipleAction<WikiNameForm>
    {
        private Wiki _rootWiki;

        @Override
        public Set<WikiTree> getWikiTrees(WikiNameForm form, Container c)
        {
            if (null == form.getName() || form.getName().trim().isEmpty())
                throw new NotFoundException("You must supply a page name!");

            _rootWiki = WikiSelectManager.getWiki(c, form.getName());
            if (null == _rootWiki)
                throw new NotFoundException("The wiki page named '" + form.getName() + "' was not found.");

            // build a set of all descendants of the root page
            return WikiSelectManager.getWikiTrees(c, _rootWiki);
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            root.addChild("Print of " + _rootWiki.getLatestVersion().getTitle() + " and Descendants");
        }
    }

    @RequiresPermission(ReadPermission.class)
    public class PrintRawAction extends SimpleViewAction<WikiNameForm>
    {
        private String _name;

        @Override
        public ModelAndView getView(WikiNameForm form, BindException errors)
        {
            Container c = getContainer();
            _name = form.getName();
            if (_name == null)
                throw new NotFoundException();

            WikiTree tree = WikiSelectManager.getWikiTree(c, _name);

            //just want to re-use same jsp
            Set<WikiTree> wikis = Collections.singleton(tree);
            JspView<PrintRawBean> v = new JspView<>("/org/labkey/wiki/view/wikiPrintRaw.jsp", new PrintRawBean(wikis));
            v.setFrame(WebPartView.FrameType.NONE);
            getPageConfig().setTemplate(Template.Print);

            return v;
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            root.addChild("Print Page '" + _name + "'");
        }
    }

    // Require update to prevent bots from excessive crawling of expensive action, GitHub Issue #1415
    @RequiresPermission(UpdatePermission.class)
    public class PrintAllRawAction extends SimpleViewAction<Object>
    {
        @Override
        public ModelAndView getView(Object o, BindException errors)
        {
            Container c = getContainer();
            Set<WikiTree> wikiTrees = WikiSelectManager.getWikiTrees(c);
            JspView<PrintRawBean> v = new JspView<>("/org/labkey/wiki/view/wikiPrintRaw.jsp", new PrintRawBean(wikiTrees));
            v.setFrame(WebPartView.FrameType.NONE);
            getPageConfig().setTemplate(Template.Print);

            return v;
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            root.addChild("Print All Pages");
        }
    }

    public class PrintRawBean
    {
        public final Set<WikiTree> wikis;
        public final String displayName;

        private PrintRawBean(Set<WikiTree> wikis)
        {
            this.wikis = wikis;
            displayName = getUser().getDisplayName(getUser());
        }
    }

    public static class CopyWikiForm
    {
        private String _path;
        private String _sourceContainer;
        private String _destContainer;
        private String _pageName;
        private boolean _isCopyingHistory;

        public String getPageName()
        {
            return _pageName;
        }

        public void setPageName(String pageName)
        {
            _pageName = pageName;
        }

        public String getPath()
        {
            return _path;
        }

        public void setPath(String path)
        {
            _path = path;
        }

        public String getSourceContainer()
        {
            return _sourceContainer;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setSourceContainer(String sourceContainer)
        {
            _sourceContainer = sourceContainer;
        }

        public String getDestContainer()
        {
            return _destContainer;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setDestContainer(String destContainer)
        {
            _destContainer = destContainer;
        }

        public boolean getIsCopyingHistory()
        {
            return _isCopyingHistory;
        }

        public void setIsCopyingHistory(boolean isCopyingHistory)
        {
            _isCopyingHistory = isCopyingHistory;
        }
    }

    private Container getSourceContainer(String source)
    {
        Container cSource;
        if (source == null)
            cSource = getContainer();
        else
            cSource = ContainerManager.getForPath(source);
        return cSource;
    }

    private static final String DEST_NOT_FOUND_MESSAGE = "No destination container found, or you do not have permission to copy to it.";

    // Returns the destination folder, creating it if it doesn't exist yet. The user must be an admin of the folder,
    // or, if it's going to be created, an admin of the closest folder above it that already exists.
    private @NotNull Container getDestContainer(String destContainer, String path, BindException errors)
    {
        if (destContainer == null)
            destContainer = path;
        if (destContainer == null)
            throw new NotFoundException(DEST_NOT_FOUND_MESSAGE);

        Container c = ContainerManager.getForPath(destContainer);

        if (null != c)
        {
            if (!c.hasPermission(getUser(), AdminPermission.class))
                throw new NotFoundException(DEST_NOT_FOUND_MESSAGE);
            return c;
        }

        // Check permission before creating anything. Admin on the root means site or application admin, so only
        // they can create a new top-level project this way.
        Container ancestor = getNearestExistingAncestor(Path.parse(destContainer));
        if (!ancestor.hasPermission(getUser(), AdminPermission.class))
            throw new NotFoundException(DEST_NOT_FOUND_MESSAGE);

        // Create the folder as the user and make it a Collaboration folder, #30597. Only a newly created folder gets
        // this folder type; an existing one keeps its own, which is why we looked it up first.
        c = ContainerManager.ensureContainer(destContainer, getUser());
        FolderType collaboration = FolderTypeManager.get().getFolderType("Collaboration");

        if (null != collaboration)
            ContainerManager.setFolderType(c, collaboration, getUser(), errors);

        return c;
    }

    // Walks up the path and returns the first folder that exists, falling back to the root
    private static @NotNull Container getNearestExistingAncestor(Path path)
    {
        for (Path p = path.getParent(); p != null && !p.isEmpty(); p = p.getParent())
        {
            Container c = ContainerManager.getForPath(p);
            if (null != c)
                return c;
        }
        return ContainerManager.getRoot();
    }

    private void displayWikiModuleInDestContainer(Container cDest)
    {
        Set<Module> activeModules = new HashSet<>(cDest.getActiveModules());
        Module module = ModuleLoader.getInstance().getModule("Wiki");

        if (module != null)
        {
            //add wiki to active modules
            activeModules.add(module);
            cDest.setActiveModules(activeModules, getUser());
        }
    }

    @RequiresPermission(AdminPermission.class)
    public class CopyWikiAction extends FormHandlerAction<CopyWikiForm>
    {
        private Container _cDest;

        @Override
        public void validateCommand(CopyWikiForm copyWikiForm, Errors errors)
        {
        }

        @Override
        public ActionURL getSuccessURL(CopyWikiForm copyWikiForm)
        {
            return getBeginURL(_cDest);
        }

        @Override
        public boolean handlePost(CopyWikiForm form, BindException errors) throws Exception
        {
            //user must have admin perms on both source and destination container

            // Check the source first, since getting the destination may create folders
            Container cSrc = getSourceContainer(form.getSourceContainer());
            if (cSrc == null || !cSrc.hasPermission(getUser(), AdminPermission.class))
                throw new NotFoundException("No source container found, or you do not have permission to copy from it.");

            // Checks destination permissions and creates the folder if needed
            _cDest = getDestContainer(form.getDestContainer(), form.getPath(), errors);

            if (errors.hasErrors())
                return false;

            if (cSrc.equals(_cDest))
            {
                throw new NotFoundException("Cannot copy a wiki into the folder it is being copied from.");
            }

            //get page name if specified (indicates we are copying subtree)
            String pageName = form.getPageName();
            //get selected page (top of subtree)
            Wiki parentPage = null;

            if (pageName != null)
            {
                parentPage = WikiSelectManager.getWiki(cSrc, pageName);

                if (parentPage == null)
                    throw new NotFoundException("No page named '" + pageName + "' exists in the source container.");
            }

            //get source wiki pages
            List<String> srcPageNames;

            if (parentPage != null)
                // TODO: make subtrees work; previously getWikiManager().getSubTreePageList(cSrc, parentPage), now
                // something like WikiSelectManager.getDescendents(cSrc, name)
                srcPageNames = WikiSelectManager.getPageNames(cSrc);
            else
                srcPageNames = WikiSelectManager.getPageNames(cSrc);

            //get existing destination wiki page names
            List<String> destPageNames = WikiSelectManager.getPageNames(_cDest);

            //map source page row ids to new page row ids
            Map<Integer, Integer> pageIdMap = new IntHashMap<>();
            //shortcut for root topics
            pageIdMap.put(null, null);

            //copy each page in the list
            for (String name : srcPageNames)
            {
                Wiki srcWikiPage = WikiSelectManager.getWiki(cSrc, name);
                getWikiManager().copyPage(getUser(), cSrc, srcWikiPage, _cDest, destPageNames, pageIdMap, form.getIsCopyingHistory());
            }

            //display the wiki module in the destination container
            displayWikiModuleInDestContainer(_cDest);

            return true;
        }
    }

    @RequiresPermission(AdminPermission.class)
    public class CopyWikiLocationAction extends SimpleViewAction<CopyWikiForm>
    {
        @Override
        public ModelAndView getView(CopyWikiForm form, BindException errors)
        {
            //get projects and folders for which user has admin permissions
            Container c = getContainer();
            ActionURL currentURL = getViewContext().cloneActionURL();
            ContainerTreeSelected ct = new ContainerTreeSelected("/", getUser(), AdminPermission.class, currentURL);
            ct.setCurrent(c);
            ct.setInitialLevel(1);

            CopyBean bean = new CopyBean();
            bean.folderList = ct.getHtmlString();               // folder tree
            bean.destContainer = c.getPath();                   // hidden input
            bean.sourceContainer = form.getSourceContainer();   // hidden input
            Container sourceContainer = getSourceContainer(form.getSourceContainer());
            bean.cancelURL = null == sourceContainer ? getBeginURL(c) : getBeginURL(sourceContainer);

            setHelpTopic("docTools");
            getPageConfig().setTemplate(Template.Dialog);
            getPageConfig().setShowHeader(true);

            return new JspView<>("/org/labkey/wiki/view/wikiCopy.jsp", bean);
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            //setHelpTopic("wikiUserGuide#copy");
            root.addChild("Copy Wiki Location");
        }
    }

    public static class CopyBean
    {
        public HtmlString folderList;
        public String destContainer;
        public String sourceContainer;
        public ActionURL cancelURL;
    }

    private ActionURL getSourceURL(String pageName, int version)
    {
        ActionURL url = new ActionURL(SourceAction.class, getContainer());
        url.addParameter("name", pageName);
        url.addParameter("version", version);
        return url;
    }

    @RequiresPermission(ReadPermission.class)
    public class SourceAction extends PageAction
    {
        public SourceAction()
        {
            _source = true;
        }
    }

    public static class WikiPrintBean
    {
        private final WikiVersion _version;

        private HtmlString _html;

        private WikiPrintBean(WikiVersion version)
        {
            _version = version;
        }

        public WikiVersion getVersion()
        {
            return _version;
        }

        public HtmlString getHtml()
        {
            return _html;
        }

        private void setHtml(HtmlString html)
        {
            _html = html;
        }
    }

    @RequiresPermission(ReadPermission.class)
    public class PageAction extends SimpleViewAction<WikiNameForm>
    {
        boolean _source = false;
        private Wiki _wiki = null;
        private WikiVersion _wikiversion = null;

        boolean isSource()
        {
            return _source;
        }

        public PageAction()
        {
        }

        public PageAction(ViewContext ctx, Wiki wiki, WikiVersion wikiversion)
        {
            setViewContext(ctx);
            _wiki = wiki;
            _wikiversion = wikiversion;
        }

        @Override
        public ModelAndView getView(WikiNameForm form, BindException errors)
        {
            if (PageFlowUtil.checkPortalPageForNonDefaultParams(getViewContext().getRequest()))
                getPageConfig().setNoIndex();

            String name = null != form.getName() ? form.getName().trim() : null;
            //if there's no name parameter, find default page and reload with parameter.
            //default page is not necessarily same page displayed in wiki web part
            if (null == name || name.isEmpty())
                throw new RedirectException(new BeginAction(getViewContext()).getUrl());

            //page may be existing page, or may be new page
            _wiki = WikiSelectManager.getWiki(getContainer(), name);
            boolean existing = _wiki != null;

            if (!existing)
            {
                // Redirect if name is an alias
                String realName = WikiSelectManager.getNameForAlias(getContainer(), name);
                if (null != realName)
                {
                    LOG.debug("PageAction: requested wiki name, \"{}\", is an alias; redirecting to \"{}\". Referrer: {}", name, realName, getViewContext().getRequest().getHeader("Referer"));
                    throw new PermanentRedirectException(getViewContext().getActionURL().clone().replaceParameter("name", realName));
                }

                _wiki = new Wiki(getContainer(), name);
                _wikiversion = new WikiVersion(name);
                //set new page title to be the name.
                _wikiversion.setTitle(name);
                // check if this is a search result hit
                SearchService.get().notFound(getViewContext().getActionURL());
            }
            else
            {
                // Result was found; strip the "_docid" parameter and redirect as a convenience
                SearchService.stripDocIdParameterAndRedirect(getViewContext().getActionURL());

                int version = form.getVersion();

                if (0 == version)
                    _wikiversion = _wiki.getLatestVersion();
                else
                    _wikiversion = WikiSelectManager.getVersion(_wiki, version);

                if (_wikiversion == null)
                    throw new NotFoundException("Wiki version not found");
            }

            if (isSource())
            {
                if ("none".equals(getViewContext().getRequest().getParameter(ActionURL.Param._template.name())))
                {
                    getPageConfig().setTemplate(Template.None);
                    HtmlView html = new HtmlView(HtmlString.unsafe(_wikiversion.getBody()));
                    html.setFrame(WebPartView.FrameType.NONE);
                    html.setContentType("text/plain");
                    return html;
                }
                else
                {
                    return new HtmlView(DOM.PRE(_wikiversion.getBody()));
                }
            }
            else if (isPrint())
            {
                WikiVersion version = _wiki.getLatestVersion();
                WikiPrintBean printBean = new WikiPrintBean(version);
                JspView<WikiPrintBean> view = new JspView<>("/org/labkey/wiki/view/wikiPrint.jsp", printBean);
                // Render content early so we can set the dependencies on the view
                if (version != null)
                    printBean.setHtml(version.render(view, _wiki.lookupContainer(), _wiki));
                view.setFrame(WebPartView.FrameType.NONE);
                return view;
            }
            else
            {
                return new WikiView(_wiki, _wikiversion, existing);
            }
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            new BeginAction(getViewContext()).addNavTrail(root);
            appendWikiTrail(root, _wiki);
            if (isSource())
                root.addChild("source");
        }

        public void appendWikiTrail(NavTree root, Wiki wiki)
        {
            if (null == wiki)
                return;
            appendWikiTrail(root, wiki.getParentWiki());
            WikiVersion v = wiki.getLatestVersion();
            root.addChild(v == null ? wiki.getName() : v.getTitle(), getPageURL(wiki, getContainer()));
        }

        ActionURL getUrl()
        {
            return getPageURL(_wiki, getContainer());
        }
    }

    public static ActionURL getPageURL(Wiki wiki, Container c)
    {
        ActionURL url = new ActionURL(PageAction.class, c);
        return url.addParameter("name", wiki.getName());
    }

    private ActionURL getVersionURL(String name)
    {
        ActionURL url = new ActionURL(VersionAction.class, getContainer());
        url.addParameter("name", name);
        return url;
    }

    @RequiresPermission(ReadPermission.class)
    public class VersionAction extends SimpleViewAction<WikiNameForm>
    {
        private Wiki _wiki = null;
        private WikiVersion _wikiversion = null;

        @SuppressWarnings({"UnusedDeclaration"})
        public VersionAction()
        {
        }

        public VersionAction(ViewContext ctx, Wiki wiki, WikiVersion wikiversion)
        {
            setViewContext(ctx);
            _wiki = wiki;
            _wikiversion = wikiversion;
        }

        @Override
        public ModelAndView getView(WikiNameForm form, BindException errors)
        {
            String name = null != form.getName() ? form.getName().trim() : null;
            int version = form.getVersion();

            _wiki = WikiSelectManager.getWiki(getContainer(), name);
            if (null == _wiki)
                throw new NotFoundException();

            //return latest version first since it may be cached
            _wikiversion = _wiki.getLatestVersion();

            if (version > 0)
            {
                //if version requested is higher than latest version, throw not found
                if (version > _wikiversion.getVersion())
                    throw new NotFoundException();

                //if this is a valid version that is not the latest version, get that version
                if (version != _wikiversion.getVersion())
                    _wikiversion = WikiSelectManager.getVersion(_wiki, version);
            }

            if (null == _wikiversion)
                throw new NotFoundException();

            VersionBean bean = new VersionBean(_wiki, _wikiversion, getPermissions());

            getPageConfig().setNoIndex();
            getPageConfig().setNoFollow();
            JspView<VersionBean> view = new JspView<>("/org/labkey/wiki/view/wikiVersion.jsp", bean);
            // Render the wiki content now so we can set the client dependencies on the view
            bean.render(view);

            return view;
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            String pageTitle = _wikiversion.getTitle();
            pageTitle = pageTitle.concat(" (Version " + _wikiversion.getVersion() + " of " + WikiSelectManager.getVersionCount(_wiki) + ")");

            new VersionsAction(getViewContext(), _wiki, _wikiversion).addNavTrail(root);
            root.addChild(pageTitle, getUrl());
        }

        public ActionURL getUrl()
        {
            ActionURL url = new ActionURL(VersionAction.class, getContainer());
            url.addParameter("name", _wiki.getName());
            url.addParameter("version", " "+ _wikiversion.getVersion());
            return url;
        }
    }


    public class VersionBean
    {
        public final Wiki wiki;
        public final String title;
        public final WikiVersion wikiVersion;
        public final ActionURL pageURL;
        public final ActionURL versionsURL;
        public final ActionURL sourceURL;
        public final ActionURL makeCurrentURL;
        public final boolean hasReadPermission;
        public final boolean hasAdminPermission;
        public final boolean hasSetCurVersionPermission;
        public final String createdBy;
        public final Date created;
        public final String versionLink;            //base url for different versions of this page
        public final ActionURL compareLink;         //base url for comparing to another version

        public HtmlString html = null;

        private VersionBean(Wiki wiki, WikiVersion wikiVersion, BaseWikiPermissions perms)
        {
            this.wiki = wiki;
            this.wikiVersion = wikiVersion;

            title = wikiVersion.getTitle();
            pageURL = wiki.getPageURL();
            versionsURL = wiki.getVersionsURL();
            sourceURL = getSourceURL(wiki.getName(), wikiVersion.getVersion());
            makeCurrentURL = getMakeCurrentURL(wiki.getName(), wikiVersion.getVersion());
            hasReadPermission = perms.allowRead(wiki);
            hasAdminPermission = perms.allowAdmin();
            hasSetCurVersionPermission = perms.allowUpdate(wiki);
            createdBy = UserManager.getDisplayName(wikiVersion.getCreatedBy(), getUser());
            created = wikiVersion.getCreated();
            versionLink = getVersionURL(wiki.getName()).toString();
            compareLink = getCompareVersionsURL(wiki.getName());
        }

        private void render(HttpView<?> view)
        {
            if (wikiVersion != null)
            {
                html = wikiVersion.render(view, wiki.lookupContainer(), wiki);
            }
        }
    }


    private ActionURL getCompareVersionsURL(String name)
    {
        ActionURL url = new ActionURL(CompareVersionsAction.class, getContainer());
        url.addParameter("name", name);
        return url;
    }


    @RequiresPermission(ReadPermission.class)
    public class CompareVersionsAction extends SimpleViewAction<CompareForm>
    {
        private Wiki _wiki = null;
        private WikiVersion _wikiVersion1 = null;
        private WikiVersion _wikiVersion2 = null;

        @Override
        public ModelAndView getView(CompareForm form, BindException errors) throws Exception
        {
            String name = null != form.getName() ? form.getName().trim() : null;
            _wiki = WikiSelectManager.getWiki(getContainer(), name);

            if (null == _wiki)
                throw new NotFoundException();

            _wikiVersion1 = WikiSelectManager.getVersion(_wiki, form.getEarlierVersion());

            if (null == _wikiVersion1)
                throw new NotFoundException();

            _wikiVersion2 = WikiSelectManager.getVersion(_wiki, form.getLaterVersion());

            if (null == _wikiVersion2)
                throw new NotFoundException();

            DiffMatchPatch diffTool = new DiffMatchPatch();
            List<Diff> diffs = diffTool.diff_main(StringUtils.trimToEmpty(_wikiVersion1.getBody()), StringUtils.trimToEmpty(_wikiVersion2.getBody()));
            HtmlString htmlDiffs = diffTool.diff_prettyHtmlCompact(diffs);
            HtmlView htmlView = new HtmlView(htmlDiffs);
            htmlView.setTitle("Source Differences");

            TextExtractor te1 = new TextExtractor(_wikiVersion1.getHtml(getContainer(), _wiki));
            TextExtractor te2 = new TextExtractor(_wikiVersion2.getHtml(getContainer(), _wiki));
            diffs = diffTool.diff_main(te1.extract(), te2.extract());
            HtmlString textDiffs = diffTool.diff_prettyHtmlCompact(diffs);
            HtmlView textView = new HtmlView(textDiffs);
            textView.setTitle("Text Differences");

            getPageConfig().setNoIndex();
            getPageConfig().setNoFollow();
            return new VBox(htmlView, textView);
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            String pageTitle = _wikiVersion1.getTitle();
            pageTitle = pageTitle.concat(" (Comparing version " + _wikiVersion1.getVersion() + " to version " + _wikiVersion2.getVersion() + ")");

            new VersionAction(getViewContext(), _wiki, _wikiVersion1).addNavTrail(root);
            root.addChild(pageTitle);
        }
    }


    public static class CompareForm
    {
        private String name;
        private int version1;
        private int version2;

        public String getName()
        {
            return name;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setName(String name)
        {
            this.name = name;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public int getVersion1()
        {
            return version1;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setVersion1(int version1)
        {
            this.version1 = version1;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public int getVersion2()
        {
            return version2;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setVersion2(int version2)
        {
            this.version2 = version2;
        }

        private int getEarlierVersion()
        {
            return Math.min(version1, version2);
        }

        private int getLaterVersion()
        {
            return Math.max(version1, version2);
        }
    }


    private ActionURL getVersionsURL(String name)
    {
        ActionURL url = new ActionURL(VersionsAction.class, getContainer());
        url.addParameter("name", name);
        return url;
    }


    @RequiresPermission(ReadPermission.class) //requires update or update_own; will check below
    public class VersionsAction extends SimpleViewAction<WikiNameForm>
    {
        Wiki _wiki;
        WikiVersion _wikiversion;

        @SuppressWarnings({"UnusedDeclaration"})
        public VersionsAction()
        {
        }

        public VersionsAction(ViewContext ctx, Wiki wiki, WikiVersion wikiversion)
        {
            setViewContext(ctx);
            _wiki = wiki;
            _wikiversion = wikiversion;
        }

        @Override
        public ModelAndView getView(WikiNameForm form, BindException errors)
        {
            String wikiname = form.getName();
            if (wikiname == null)
                throw new NotFoundException();

            _wiki = WikiSelectManager.getWiki(getContainer(), wikiname);
            if (null == _wiki)
                throw new NotFoundException();

            _wikiversion = _wiki.getLatestVersion();

            BaseWikiPermissions perms = getPermissions();
            if (!perms.allowUpdate(_wiki))
                throw new UnauthorizedException("You do not have permissions to view the history for this page!");

            LinkBarView lb = new LinkBarView(
                    new NavTree("return to page", getViewContext().cloneActionURL().setAction(PageAction.class)),
                    new NavTree("view current version", getViewContext().cloneActionURL().setAction(VersionAction.class))
                    );
            GridView gridView = new WikiVersionsGrid(_wiki, _wikiversion, errors);
            VBox historyView = new VBox(lb, gridView);
            historyView.setFrame(WebPartView.FrameType.PORTAL);
            historyView.setTitle("History");

            VBox view = new VBox(historyView);

            Wiki wiki = WikiSelectManager.getWiki(getContainer(), form.getName());
            if (wiki != null)
                view.addView(AttachmentService.get().getHistoryView(getViewContext(), wiki.getAttachmentParent(), errors));
            getPageConfig().setNoIndex();
            getPageConfig().setNoFollow();
            setHelpTopic("wikiUserGuide#history");

            return view;
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            //setHelpTopic("wikiUserGuide#history");
            new PageAction(getViewContext(), _wiki, _wikiversion).addNavTrail(root);
            root.addChild("History for Page \"" + _wiki.getName() + "\"", getUrl());
        }

        public ActionURL getUrl()
        {
            return getVersionsURL(_wiki.getName());
        }
    }

    private ActionURL getMakeCurrentURL(String pageName, int version)
    {
        ActionURL url = new ActionURL(MakeCurrentAction.class, getContainer());
        url.addParameter("name", pageName);
        url.addParameter("version", version);

        return url;
    }

    @RequiresPermission(ReadPermission.class) //will check in code below
    public class MakeCurrentAction extends FormViewAction<WikiNameForm>
    {
        Wiki _wiki;
        WikiVersion _wikiversion;

        @Override
        public ModelAndView getView(WikiNameForm wikiNameForm, boolean reshow, BindException errors)
        {
            return null;
        }

        @Override
        public boolean handlePost(WikiNameForm form, BindException errors)
        {
            String wikiName = form.getName();
            int version = form.getVersion();

            _wiki = WikiSelectManager.getWiki(getContainer(), wikiName);
            _wikiversion = WikiSelectManager.getVersion(_wiki, version);

            //per Britt and Adam, users with update perms on this page should be able
            //to set the current version--requiring admin doesn't make sense, as any
            //user with update perms could just as easily update the page to be the
            //same as some previous version
            BaseWikiPermissions perms = getPermissions();
            if (!perms.allowUpdate(_wiki))
                throw new UnauthorizedException("You do not have permission to set the current version of this page.");

            //update wiki & insert new wiki version
            getWikiManager().updateWiki(getUser(), _wiki, _wikiversion, false);
            return true;
        }

        @Override
        public void validateCommand(WikiNameForm wikiNameForm, Errors errors)
        {
        }

        @Override
        public ActionURL getSuccessURL(WikiNameForm wikiNameForm)
        {
            return new VersionAction(getViewContext(), _wiki, _wikiversion).getUrl();
        }

        @Override
        public void addNavTrail(NavTree root)
        {
        }
    }

    public static class WikiManageForm
    {
        private String _name;
        private String _title;
        private Integer _parent;
        private String _siblingOrder;
        private String _nextAction;
        private boolean _shouldIndex;
        private boolean _addAlias;
        private String _newName;
        private String _aliases;

        public boolean isShouldIndex()
       {
            return _shouldIndex;
       }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setShouldIndex(boolean shouldIndex)
       {
            _shouldIndex = shouldIndex;
       }

        @SuppressWarnings({"UnusedDeclaration"})
        public String getSiblingOrder()
        {
            return _siblingOrder;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setSiblingOrder(String siblingIdList)
        {
             _siblingOrder = siblingIdList;
        }

        private int[] breakIdList(String list)
        {
            if (list == null)
                return new int[0];
            else
            {
                String[] idStrs = list.split(",");
                int[] ids = new int[idStrs.length];
                for (int i = 0; i < idStrs.length; i++)
                    ids[i] = Integer.parseInt(idStrs[i]);
                return ids;
            }
        }

        public int[] getSiblingOrderArray()
        {
            return breakIdList(_siblingOrder);
        }

        public String getName()
        {
            return _name;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setName(String name)
        {
            _name = name;
        }

        public String getTitle()
        {
            return _title;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setTitle(String title)
        {
            _title = title;
        }

        public Integer getParent()
        {
            return _parent;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setParent(Integer parent)
        {
            _parent = parent;
        }

        public String getNextAction()
        {
            return _nextAction;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setNextAction(String nextAction)
        {
            _nextAction = nextAction;
        }

        public String getNewName()
        {
            return _newName;
        }

        public void setNewName(String newName)
        {
            _newName = newName;
        }

        public boolean isAddAlias()
        {
            return _addAlias;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setAddAlias(boolean addAlias)
        {
            _addAlias = addAlias;
        }

        public String getAliases()
        {
            return _aliases;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setAliases(String aliases)
        {
            _aliases = aliases;
        }
    }

    public static class WikiNameForm
    {
        private String _name;
        private String _redirect;
        private int _parent;
        private int _version;
        private boolean _isDeletingSubtree;

        public int getVersion()
         {
             return _version;
         }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setVersion(int version)
         {
             _version = version;
         }

        public int getParent()
         {
             return _parent;
         }

        public void setParent(int parent)
         {
             _parent = parent;
         }

        public String getName()
         {
             return _name;
         }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setName(String name)
         {
             _name = name;
         }

        public String getRedirect()
         {
             return _redirect;
         }

        public void setRedirect(String redirect)
         {
             _redirect = redirect;
         }

        public boolean getIsDeletingSubtree()
     {
         return _isDeletingSubtree;
     }

        public void setIsDeletingSubtree(boolean isDeletingSubtree)
         {
             _isDeletingSubtree = isDeletingSubtree;
         }
    }

    @RequiresPermission(ReadPermission.class)
    public static class GetPagesAction extends ReadOnlyApiAction<Object>
    {
        @Override
        public ApiResponse execute(Object o, BindException errors)
        {
            Map<String, String> wikiMap = WikiSelectManager.getNameTitleMap(getContainer());
            if (null == wikiMap)
                return new ApiSimpleResponse("pages", null);

            List<Map<String, String>> pages = new ArrayList<>(wikiMap.size());

            for (Entry<String, String> entry : wikiMap.entrySet())
            {
                String name = entry.getKey();
                String title = entry.getValue();
                Map<String, String> pageMap = new HashMap<>();
                pageMap.put("name", name);
                pageMap.put("title", title);
                pages.add(pageMap);
            }

            return new ApiSimpleResponse("pages", pages);
        }
    }

    public static class EditWikiForm extends ReturnUrlForm
    {
        private String _name;
        private String _format;
        private String _defName;
        private boolean _create;
        private int _webPartId;

        public boolean getCreate() { return _create; }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setCreate(boolean create) { _create = create; }

        public String getName()
        {
            return _name;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setName(String name)
        {
            _name = name;
        }

        public String getFormat()
        {
            return _format;
        }

        public void setFormat(String format)
        {
            _format = format;
        }

        public String getDefName()
        {
            return _defName;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setDefName(String defName)
        {
            _defName = defName;
        }

        public int getWebPartId()
        {
            return _webPartId;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setWebPartId(int webPartId)
        {
            _webPartId = webPartId;
        }
    }

    @ActionNames("edit, editWiki")
    @RequiresPermission(ReadPermission.class) //will check below
    public class EditWikiAction extends SimpleViewAction<EditWikiForm>
    {
        private WikiVersion _wikiVer = null;
        private Wiki _wiki = null;

        @Override
        public ModelAndView getView(EditWikiForm form, BindException errors)
        {
            //region get the wiki
            Wiki wiki = null;
            WikiVersion curVersion = null;

            if (null != form.getName() && !form.getName().isEmpty())
            {
                wiki = WikiSelectManager.getWiki(getContainer(), form.getName());
                if (null == wiki && !form.getCreate())
                {
                    throw new NotFoundException("There is no wiki in the current folder named '" + form.getName() + "'!");
                }
            }
            //endregion

            //region check permissions
            BaseWikiPermissions perms = getPermissions();

            if (null == wiki)
            {
                //if no wiki, this is an insert, so user must have insert perms
                if (!perms.allowInsert())
                    throw new UnauthorizedException("You do not have permissions to create new wiki pages in this folder!");

                if (form.getCreate())
                    form.setDefName(form.getName());
            }
            else
            {
                //get the current version
                curVersion = wiki.getLatestVersion();
                if (null == curVersion)
                    throw new NotFoundException("Could not locate the current version of the wiki named '" + form.getName() + "'!");
                //updating wiki--use BaseWikiPermissions
                if (!perms.allowUpdate(wiki))
                    throw new UnauthorizedException("You do not have permissions to edit this wiki page!");
            }
            //endregion

            //region get the user's editor preference
            Map<String, String> properties = PropertyManager.getProperties(getUser(),
                    getContainer(), SetEditorPreferenceAction.CAT_EDITOR_PREFERENCE);
            boolean useVisualEditor = !("false".equalsIgnoreCase(properties.get(SetEditorPreferenceAction.PROP_USE_VISUAL_EDITOR)));
            String defFormat = properties.get(SaveWikiAction.PROP_DEFAULT_FORMAT);
            if ((null == form.getFormat() || form.getFormat().isEmpty())
                    && null != defFormat && !defFormat.isEmpty())
                form.setFormat(defFormat);

            WikiEditModel model = new WikiEditModel(
                getContainer(),
                wiki,
                curVersion,
                form.getReturnUrlHelper(),
                form.getCancelActionURL(),
                form.getFormat(),
                form.getDefName(),
                useVisualEditor,
                form.getWebPartId(),
                getUser()
            );
            //endregion

            //region stash the wiki so we can build the nav trail
            _wiki = wiki;
            _wikiVer = curVersion;
            //endregion

            return new JspView<>("/org/labkey/wiki/view/wikiEdit.jsp", model);
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            setHelpTopic("wikiUserGuide#edit");

            // This adds "Admin Console" to the navtrail for the site-wide terms of use case
            urlProvider(AdminUrls.class).addAdminNavTrail(root, getContainer());
            if (null != _wiki && null != _wikiVer)
            {
                ActionURL pageUrl = new ActionURL(WikiController.PageAction.class, getContainer());
                pageUrl.addParameter("name", _wiki.getName());
                root.addChild(_wikiVer.getTitle(), pageUrl);
                root.addChild("Edit");
            }
            else
            {
                root.addChild("New Page");
            }
        }
    }

    public static class SaveWikiForm
    {
        private GUID _entityId;
        private String _name;
        private String _title;
        private String _body;
        private Integer _parent;
        private Integer _pageVersionId;
        private String _rendererType;
        private String _pageId;
        private int _index = -1;
        private int _webPartId = -1;
        private boolean _showAttachments = true;
        private boolean _shouldIndex = true;

        public GUID getEntityId()
        {
            return _entityId;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setEntityId(GUID entityId)
        {
            _entityId = entityId;
        }

        public String getName()
        {
            return _name;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setName(String name)
        {
            _name = name;
        }

        public String getTitle()
        {
            return _title;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setTitle(String title)
        {
            _title = title;
        }

        public String getBody()
        {
            return _body;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setBody(String body)
        {
            _body = PageFlowUtil.wafDecode(body);
        }

        public boolean isNew()
        {
            return null == _entityId;
        }

        @SuppressWarnings({"UnusedDeclaration"})   // Used for bean population; our code uses getParentId() TODO: Merge these?
        public Integer getParent()
        {
            return _parent;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setParent(Integer parent)
        {
            _parent = parent;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public Integer getPageVersionId()
        {
            return null == _pageVersionId ? -1 : _pageVersionId;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setPageVersionId(Integer pageVersionId)
        {
            _pageVersionId = pageVersionId;
        }

        public Integer getParentId()
        {
            return _parent;
        }

        public String getRendererType()
        {
            return _rendererType;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setRendererType(String rendererType)
        {
            _rendererType = rendererType;
        }

        public String getPageId()
        {
            return _pageId;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setPageId(String pageId)
        {
            _pageId = pageId;
        }

        public int getIndex()
        {
            return _index;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setIndex(int index)
        {
            _index = index;
        }

        public int getWebPartId()
        {
            return _webPartId;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setWebPartId(int webPartId)
        {
            _webPartId = webPartId;
        }

        public boolean isShowAttachments()
        {
            return _showAttachments;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setShowAttachments(boolean showAttachments)
        {
            _showAttachments = showAttachments;
        }

        public boolean isShouldIndex()
        {
            return _shouldIndex;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setShouldIndex(boolean shouldIndex)
        {
            _shouldIndex = shouldIndex;
        }
    }

    @RequiresPermission(ReadPermission.class) //will check below
    public class SaveWikiAction extends MutatingApiAction<SaveWikiForm>
    {
        public final static String PROP_DEFAULT_FORMAT = "defaultFormat";
        private String sanitizedHtml = null;

        @Override
        public ApiResponse execute(SaveWikiForm form, BindException errors) throws Exception
        {
            //if no entityId was passed, insert it
            if (form.isNew())
                return insertWiki(form);
            else
                return updateWiki(form);
        }

        @Override
        public void validateForm(SaveWikiForm form, Errors errors)
        {
            User user = getUser();
            Container container = getContainer();
            String name = null != form.getName() ? form.getName().trim() : null;

            //must have a name
            //cannot start with _ if not admin
            //if new, must be unique
            if (null == name || name.length() <= 0)
                errors.rejectValue("name", ERROR_MSG, "You must provide a name for this page.");
            else if (name.startsWith("_") && !container.hasPermission(getUser(), AdminPermission.class))
                errors.rejectValue("name", ERROR_MSG, "Wiki names starting with underscore are reserved for administrators.");

            // name and title must have valid characters
            if (null != name && !ViewServlet.validChars(name))
                errors.rejectValue("name", ERROR_MSG, "Wiki name contains invalid characters.");
            if (null != form.getTitle() && !ViewServlet.validChars(form.getTitle()))
                errors.rejectValue("title", ERROR_MSG, "Wiki title contains invalid characters.");

            // name and title max 255 chars
            if (null != name && name.length() > 255)
                errors.rejectValue("name", ERROR_MSG, "Wiki names must be < 256 characters.");
            if(null != form.getTitle() && form.getTitle().length() > 255)
                errors.rejectValue("title", ERROR_MSG, "Wiki titles must be < 256 characters.");

            //check to ensure that there is not an existing wiki with the same name
            //but different entity id (works for both insert and update case)
            if (null != name && !name.isEmpty())
            {
                Wiki existingWiki = WikiSelectManager.getWiki(container, name);
                if (null != existingWiki && (null == form.getEntityId() || !Strings.CI.equals(existingWiki.getEntityId(), form.getEntityId().toString())))
                    errors.rejectValue("name", ERROR_MSG, "Page '" + name + "' already exists within this folder.");
            }

            //if HTML body, must be valid according to tidy
            if (null != form.getBody() && (null == form.getRendererType() || parseEnumParameter(WikiRendererType.class, form.getRendererType(), "rendererType") == WikiRendererType.HTML))
            {
                String body = form.getBody();
                ArrayList<String> tidyErrors = new ArrayList<>();

                boolean isBrowserDev = user.isTrustedBrowserDev();
                PageFlowUtil.validateHtml(body, tidyErrors, isBrowserDev);

                if (!isBrowserDev)
                {
                    this.sanitizedHtml = PageFlowUtil.sanitizeHtml(body, tidyErrors);
                }

                for (String err : tidyErrors)
                    errors.rejectValue("body", ERROR_MSG, err);
            }
        }

        protected ApiResponse insertWiki(SaveWikiForm form) throws Exception
        {
            if (!getPermissions().allowInsert())
                throw new UnauthorizedException("You do not have permissions to create a new wiki page in this folder!");

            String wikiname = form.getName();
            LOG.debug("Inserting wiki {}", wikiname);

            Container c = getContainer();
            Wiki wiki = new Wiki(c, wikiname);
            wiki.setParent(form.getParentId());
            wiki.setShowAttachments(form.isShowAttachments());
            wiki.setShouldIndex(form.isShouldIndex());

            WikiVersion wikiversion = new WikiVersion(wikiname);

            //if user has not submitted title, use page name as title
            String title = form.getTitle() == null ? wikiname : form.getTitle();
            wikiversion.setTitle(title);
            wikiversion.setBody(StringUtils.isEmpty(this.sanitizedHtml) ? form.getBody() : this.sanitizedHtml);
            wikiversion.setRendererTypeEnum(parseEnumParameter(WikiRendererType.class, form.getRendererType(), "rendererType"));

            //insert new wiki and new version
            User user = getUser();
            getWikiManager().insertWiki(user, c, wiki, wikiversion, null, false, null);

            //if webPartId was sent, update the corresponding
            //web part to show the newly inserted page
            int webPartId = form.getWebPartId();

            if (webPartId > 0 && getPermissions().allowAdmin())
            {
                //get web part referenced by webPartId
                Portal.WebPart webPart = Portal.getPart(c, webPartId);
                if (null != webPart && webPart.getName().equals("Wiki"))
                {
                    webPart.setProperty("webPartContainer", c.getId());
                    webPart.setProperty("name", wikiname);
                    Portal.updatePart(user, webPart);
                }
            }

            //save the user's new page format so we can use it
            //as the default for the next new page
            WritablePropertyMap properties = PropertyManager.getWritableProperties(
                    user, c, SetEditorPreferenceAction.CAT_EDITOR_PREFERENCE, true);
            properties.put(PROP_DEFAULT_FORMAT, wikiversion.getRendererTypeEnum().name());
            properties.save();

            //return an API response containing the current wiki and version data
            ApiSimpleResponse resp = new ApiSimpleResponse("success", true);
            resp.put("wikiProps", getWikiProps(wiki, wikiversion));
            return resp;
        }

        protected HashMap<String, Object> getWikiProps(Wiki wiki, WikiVersion wikiversion)
        {
            HashMap<String, Object> wikiProps = new HashMap<>();
            wikiProps.put("entityId", wiki.getEntityId());
            wikiProps.put("rowId", wiki.getRowId());
            wikiProps.put("name", wiki.getName()); //String source will be JS encoded
            wikiProps.put("title", wikiversion.getTitle());
            wikiProps.put("body", wikiversion.getBody()); //CONSIDER: do we really need to return the body here?
            wikiProps.put("rendererType", wikiversion.getRendererTypeEnum().name());
            wikiProps.put("parent", wiki.getParent());
            wikiProps.put("pageVersionId", wiki.getPageVersionId());
            wikiProps.put("showAttachments", wiki.isShowAttachments());
            wikiProps.put("shouldIndex", wiki.isShouldIndex());

            return wikiProps;
        }

        private ApiResponse updateWiki(SaveWikiForm form)
        {
            if (null == form.getEntityId())
                throw new IllegalArgumentException("The entityId parameter must be supplied.");

            Wiki wikiUpdate = getWikiManager().getWikiByEntityId(getContainer(), form.getEntityId().toString());
            if (wikiUpdate == null)
                throw new NotFoundException("Could not find the wiki page matching the passed id; if it was a valid page, it may have been deleted by another user.");

            // issue 12960: if the wiki was updated by a different user, don't allow the save
            if (!wikiUpdate.getPageVersionId().equals(form.getPageVersionId()))
                throw new NotFoundException("This wiki version has already been updated by a different user.");

            LOG.debug("Updating wiki {}", wikiUpdate.getName());

            if (!getPermissions().allowUpdate(wikiUpdate))
                throw new UnauthorizedException("You are not allowed to edit this wiki page.");

            WikiVersion wikiversion = new WikiVersion(wikiUpdate.getLatestVersion());

            //if title is null, use name
            String title = null == form.getTitle() || form.getTitle().isEmpty() ? form.getName() : form.getTitle();
            WikiRendererType currentRendererType = parseEnumParameter(WikiRendererType.class, form.getRendererType(), "rendererType");

            //only insert new version if something has changed
            if (wikiUpdate.getName().trim().compareTo(form.getName()) != 0 ||
                    wikiversion.getTitle().trim().compareTo(title) != 0 ||
                    (null == wikiversion.getBody() && null != form.getBody()) ||
                    (null != wikiversion.getBody() && null == form.getBody()) ||
                    (null != wikiversion.getBody() && null != form.getBody() && wikiversion.getBody().compareTo(form.getBody().trim()) != 0) ||
                    !wikiversion.getRendererTypeEnum().equals(currentRendererType) ||
                    !Objects.equals(wikiUpdate.getParent(), form.getParentId()) ||
                    wikiUpdate.isShowAttachments() != form.isShowAttachments() ||
                    wikiUpdate.isShouldIndex() != form.isShouldIndex())
            {
                wikiUpdate.setShowAttachments(form.isShowAttachments());
                wikiUpdate.setShouldIndex(form.isShouldIndex());
                wikiUpdate.setName(form.getName());
                wikiUpdate.setParent(form.getParentId());
                wikiversion.setTitle(title);
                wikiversion.setBody(StringUtils.isEmpty(this.sanitizedHtml) ? form.getBody() : this.sanitizedHtml);
                wikiversion.setRendererTypeEnum(currentRendererType);
                getWikiManager().updateWiki(getUser(), wikiUpdate, wikiversion, false);
            }

            //return an API response containing the current wiki and version data
            ApiSimpleResponse resp = new ApiSimpleResponse("success", true);
            resp.put("wikiProps", getWikiProps(wikiUpdate, wikiversion));
            return resp;
        }
    }

    public static class AttachFilesForm
    {
        private String _entityId;
        private String[] _toDelete;

        public String getEntityId()
        {
            return _entityId;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setEntityId(String entityId)
        {
            _entityId = entityId;
        }

        public String[] getToDelete()
        {
            return _toDelete;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setToDelete(String[] toDelete)
        {
            _toDelete = toDelete;
        }
    }

    @RequiresPermission(ReadPermission.class)
    public class AttachFilesAction extends MutatingApiAction<AttachFilesForm>
    {
        @SuppressWarnings({"UnusedDeclaration"})
        public AttachFilesAction()
        {
            //because this will typically be called from a hidden iframe
            //we must respond with a content-type of text/html or the
            //browser will prompt the user to save the response, as the
            //browser won't natively show application/json content-type
            setContentTypeOverride("text/html");
        }

        @Override
        public ApiResponse execute(AttachFilesForm form, BindException errors)
        {
            if (null == form.getEntityId() || form.getEntityId().isEmpty())
                throw new IllegalArgumentException("The entityId parameter is required!");

            //get the wiki using the entity id
            Wiki wiki = getWikiManager().getWikiByEntityId(getContainer(), form.getEntityId());
            if (null == wiki)
                throw new IllegalArgumentException("Could not find the wiki with entity id '" + form.getEntityId() + "'!");

            // Mutating a page's attachments requires UpdatePermission on the page
            if (!getPermissions().allowUpdate(wiki))
                throw new UnauthorizedException("You do not have permission to modify this wiki page's attachments.");

            if (!(getViewContext().getRequest() instanceof MultipartHttpServletRequest))
                throw new IllegalArgumentException("You must use the 'multipart/form-data' mimetype when posting to attachFiles.api");

            Map<String, Object> warnings = new HashMap<>();

            String[] deleteNames = form.getToDelete();
            List<String> names;
            if (null == deleteNames || 0 == deleteNames.length)
                names = Collections.emptyList();
            else
                names = Arrays.asList(deleteNames);
            String message = getWikiManager().updateAttachments(getUser(), wiki, names, getAttachmentFileList());

            if (null != message)
            {
                warnings.put("files", message);
            }

            // uncache just this wiki
            WikiCache.uncache(getContainer(), wiki, false);

            //build the response
            ApiSimpleResponse resp = new ApiSimpleResponse();
            resp.put("success", true);
            if (!warnings.isEmpty())
                resp.put("warnings", warnings);

            Wiki wikiUpdated = WikiSelectManager.getWiki(getContainer(), wiki.getName());
            assert(null != wikiUpdated);
            List<Object> attachments = new ArrayList<>();

            if (null != wikiUpdated.getAttachments())
            {
                for (Attachment att : wikiUpdated.getAttachments())
                {
                    ActionURL downloadURL = getDownloadURL(getContainer(), wikiUpdated, att.getName());
                    Map<String, Object> attProps = new HashMap<>();
                    attProps.put("name", att.getName());
                    attProps.put("iconUrl", getViewContext().getContextPath() + att.getFileIcon());
                    attProps.put("downloadUrl", downloadURL.toString());
                    attachments.add(attProps);
                }
            }

            resp.put("attachments", attachments);
            return resp;
        }
    }

    public record GetWikiTocForm(String currentPage){}

    @RequiresPermission(ReadPermission.class)
    public static class GetWikiTocAction extends ReadOnlyApiAction<GetWikiTocForm>
    {
        @Override
        public ApiResponse execute(GetWikiTocForm form, BindException errors)
        {
            ApiSimpleResponse response = new ApiSimpleResponse();

            Container container = getContainer();

            List<NavTree> toc = WikiSelectManager.getNavTree(container, getUser());

            List<Map<String, Object>> pageProps = getChildrenProps(toc);
            response.put("pages", pageProps);

            Set<String> expandedPaths = NavTreeManager.getExpandedPathsCopy(getViewContext(), WikiTOC.getNavTreeId(getContainer()));
            applyExpandedState(pageProps, expandedPaths, form.currentPage());

            //include info about the current container
            Map<String, Object> containerProps = new HashMap<>();
            containerProps.put("name", container.getName());
            containerProps.put("id", container.getId());
            containerProps.put("path", container.getPath());

            if (form.currentPage() != null)
            {
                Wiki wiki = WikiSelectManager.getWiki(getContainer(), form.currentPage());
                if (wiki != null)
                {
                    WikiVersion version = wiki.getLatestVersion();
                    if (version != null)
                    {
                        containerProps.put("wikititle", version.getTitle());
                        containerProps.put("wikibody", version.getBody());
                        containerProps.put("wikihtml", HtmlString.toString(version.getHtml(getContainer(), wiki)));
                    }
                }

            }
            response.put("container", containerProps);

            //include the user's TOC displayed preference
            Map<String, String> properties = PropertyManager.getProperties(
                    getUser(), getContainer(),
                    SetEditorPreferenceAction.CAT_EDITOR_PREFERENCE);

            response.put("displayToc", "true".equals(properties.get(SetTocPreferenceAction.PROP_TOC_DISPLAYED)));

            return response;
        }

        public void applyExpandedState(List<Map<String,Object>> pages, Set<String> expandedPaths, String currentPage)
        {
            if (null != expandedPaths)
            {
                for (String path : expandedPaths)
                {
                    if (null != path)
                        expandPath(path.split("/"), 1, pages, false); //start at index 1 since these paths all start with /
                }
            }

            if (null != currentPage)
            {
                Wiki wiki = WikiSelectManager.getWiki(getContainer(), currentPage);
                if (null != wiki && null != wiki.getLatestVersion())
                {
                    LinkedList<String> path = new LinkedList<>();
                    Wiki parent = wiki.getParentWiki();
                    while (null != parent && null != parent.getLatestVersion())
                    {
                        path.addFirst(parent.getName());
                        parent = parent.getParentWiki();
                    }
                    
                    expandPath(path.toArray(new String[0]), 0, pages, true);
                }
            }
        }

        protected void expandPath(String[] path, int idx, List<Map<String, Object>> pages, boolean expandAncestors)
        {
            if (null == pages || null == path || path.length == 0 || idx >= path.length)
                return;

            //find the propset in pages that matches the current path part
            path[idx] = PageFlowUtil.decode(path[idx]); //decode path part before comparing!

            for (Map<String, Object> pageProps : pages)
            {
                if (path[idx].equals(pageProps.get("text").toString()))
                {
                    //add the expanded property
                    if (expandAncestors || idx == (path.length - 1))
                        pageProps.put("expanded", true);

                    //recurse children
                    expandPath(path, idx + 1, (List<Map<String, Object>>)pageProps.get("children"), expandAncestors);
                }
            }
        }

        public List<Map<String, Object>> getChildrenProps(List<NavTree> pages)
        {
            List<Map<String, Object>> ret = new ArrayList<>();
            String contextPath = AppProps.getInstance().getContextPath();

            for (NavTree page : pages)
            {
                Map<String, Object> props = new HashMap<>();
                ActionURL pageLink = new ActionURL(page.getHref());
                props.put("name", pageLink.getParameter("name"));
                props.put("text", page.getText() + " (" + pageLink.getParameter("name") + ")");
                props.put("href", page.getHref());
                props.put("leaf", !page.hasChildren());

                if (page.hasChildren())
                    props.put("children", getChildrenProps(page.getChildren()));
                else
                    props.put("icon", contextPath + "/_images/page.png");

                ret.add(props);
            }

            return ret;
        }
    }

    public static class SetEditorPreferenceForm
    {
        public boolean _useVisual;

        public boolean isUseVisual()
        {
            return _useVisual;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setUseVisual(boolean useVisual)
        {
            _useVisual = useVisual;
        }
    }

    @RequiresLogin
    public static class SetEditorPreferenceAction extends MutatingApiAction<SetEditorPreferenceForm>
    {
        public static final String CAT_EDITOR_PREFERENCE = "editorPreference";
        public static final String PROP_USE_VISUAL_EDITOR = "useVisualEditor";

        @Override
        public ApiResponse execute(SetEditorPreferenceForm form, BindException errors)
        {
            //save user's editor preference
            WritablePropertyMap properties = PropertyManager.getWritableProperties(
                    getUser(), getContainer(),
                    CAT_EDITOR_PREFERENCE, true);
            properties.put(PROP_USE_VISUAL_EDITOR, String.valueOf(form.isUseVisual()));
            properties.save();

            return new ApiSimpleResponse("success", true);
        }
    }

    public static class SetTocPreferenceForm
    {
        private boolean _displayed = false;

        public boolean isDisplayed()
        {
            return _displayed;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setDisplayed(boolean displayed)
        {
            _displayed = displayed;
        }
    }

    @RequiresLogin
    public static class SetTocPreferenceAction extends MutatingApiAction<SetTocPreferenceForm>
    {
        public static final String PROP_TOC_DISPLAYED = "displayToc";

        @Override
        public ApiResponse execute(SetTocPreferenceForm form, BindException errors)
        {
            //use the same category as editor preference to save on storage
            WritablePropertyMap properties = PropertyManager.getWritableProperties(
                    getUser(), getContainer(),
                    SetEditorPreferenceAction.CAT_EDITOR_PREFERENCE, true);
            properties.put(PROP_TOC_DISPLAYED, String.valueOf(form.isDisplayed()));
            properties.save();

            return new ApiSimpleResponse("success", true);
        }
    }

    // Require update to prevent bots from excessive crawling of expensive action, GitHub Issue #1415
    @RequiresPermission(UpdatePermission.class)
    public class BackLinksAction extends SimpleViewAction<Object>
    {
        @Override
        public ModelAndView getView(Object o, BindException errors)
        {
            Container c = getContainer();
            MultiValuedMap<Wiki, String> pagesWithInvalidLinks = new ArrayListValuedHashMap<>();
            MultiValuedMap<Wiki, String> pagesAndReferences = new ArrayListValuedHashMap<>();
            Map<Wiki, Collection<String>> unusedAttachments = new TreeMap<>(Comparator.comparing(Wiki::getName, String.CASE_INSENSITIVE_ORDER));
            Set<WikiTree> trees = WikiSelectManager.getWikiTrees(c);
            WikiManager mgr = getWikiManager();

            for (WikiTree tree : trees)
            {
                Wiki wiki = WikiSelectManager.getWiki(c, tree.getRowId());
                FormattedHtml html = mgr.formatWiki(c, wiki, wiki.getLatestVersion(), SubstitutionMode.Substitute);

                Set<String> attachmentNames = wiki.getAttachments()
                    .stream()
                    .map(Attachment::getName)
                    .collect(Collectors.toSet());

                // Make a copy that we'll mutate
                Set<String> orphanedAttachments = new HashSet<>(attachmentNames);

                for (String name : html.getWikiDependencies())
                {
                    if (name.startsWith("#"))
                    {
                        if (!html.getAnchors().contains(name))
                            pagesWithInvalidLinks.put(wiki, name);
                    }
                    else
                    {
                        if (attachmentNames.contains(name))
                        {
                            orphanedAttachments.remove(name);
                        }
                        else
                        {
                            Wiki target = WikiSelectManager.getWiki(c, name);

                            if (null == target)
                                pagesWithInvalidLinks.put(wiki, name);
                            else
                                pagesAndReferences.put(target, wiki.getName());
                        }
                    }
                }

                if (!orphanedAttachments.isEmpty())
                {
                    unusedAttachments.put(wiki, orphanedAttachments);
                }
            }

            HtmlStringBuilder html = HtmlStringBuilder
                .of(renderTable(c, pagesWithInvalidLinks, "Pages with invalid links", false))
                .append(renderUnusedAttachments(c, unusedAttachments))
                .append(renderTable(c, pagesAndReferences, "Back links (i.e., pages with a list of all referencing pages)", true));

            return new HtmlView(html);
        }

        private HtmlStringBuilder renderUnusedAttachments(Container c, Map<Wiki, Collection<String>> unusedAttachments)
        {
            HtmlStringBuilder html = HtmlStringBuilder.of();
            int row = 0;

            for (Entry<Wiki, Collection<String>> entry : unusedAttachments.entrySet())
            {
                String name = entry.getKey().getName();
                Collection<String> unused = entry.getValue();

                html.unsafeAppend("    <tr class=\"").append(row++ % 2 == 0 ? "labkey-alternate-row" : "labkey-row").unsafeAppend("\"><td>");
                html.append(getSimpleLink(name, getPageURL(c, name)));
                html.unsafeAppend("</td><td>");
                String sep = "";

                for (String attachmentName : unused)
                {
                    html.append(sep);
                    html.append(attachmentName);
                    sep = ", ";
                }

                html.unsafeAppend("</td></tr>\n");
            }

            if (html.isEmpty())
                return html;

            return HtmlStringBuilder
                .unsafe("<table>\n<tr><td colspan=2><b>")
                .append("Pages with unlinked attachments")
                .unsafeAppend("</b></td></tr>\n")
                .append(html)
                .unsafeAppend("</table><br>\n");
        }

        private HtmlStringBuilder renderTable(Container c, MultiValuedMap<Wiki, String> mmap, String title, boolean linkToNames)
        {
            HtmlStringBuilder html = HtmlStringBuilder.of();
            Set<Wiki> wikis = new TreeSet<>((o1, o2) -> o1.getName().compareToIgnoreCase(o2.getName()));
            wikis.addAll(mmap.keySet());
            int row = 0;

            for (Wiki wiki : wikis)
            {
                HtmlStringBuilder linksHtml = HtmlStringBuilder.of();
                List<String> names = new ArrayList<>(mmap.get(wiki));
                names.sort(String.CASE_INSENSITIVE_ORDER);
                String sep = "";

                for (String name : names)
                {
                    linksHtml.append(sep);
                    if (linkToNames)
                        linksHtml.append(getSimpleLink(name, getPageURL(c, name)));
                    else
                        linksHtml.append(name);
                    sep = ", ";
                }

                if (linksHtml.isEmpty())
                    continue;

                html.unsafeAppend("    <tr class=\"").append(row++ % 2 == 0 ? "labkey-alternate-row" : "labkey-row").unsafeAppend("\"><td>");
                html.append(getSimpleLink(wiki.getName(), getPageURL(c, wiki.getName())));

                html.unsafeAppend("</td><td>");
                html.append(linksHtml);
                html.unsafeAppend("</td></tr>\n");
            }

            if (html.isEmpty())
                return html;

            return HtmlStringBuilder
                .unsafe("<table>\n<tr><td colspan=2><b>")
                .append(title)
                .unsafeAppend("</b></td></tr>\n")
                .append(html)
                .unsafeAppend("</table><br>\n");
        }

        private HtmlString getSimpleLink(String name, ActionURL url)
        {
            return HtmlString.unsafe("<a href=\"" + PageFlowUtil.filter(url) + "\">" + PageFlowUtil.filter(name) + "</a>");
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            root.addChild("Back Links");
        }
    }

    private WikiManager getWikiManager()
    {
        return WikiManager.get();
    }

    public static class CopyWikiContainerScopingTestCase extends AbstractContainerScopingTest
    {
        private Container _source;
        private Container _dest;

        @Before
        public void createWikiToCopy()
        {
            // Two folders and a wiki page that lives in the source. Each test makes a limited user an admin on exactly
            // one of the folders to exercise a different side of CopyWikiAction's cross-container authorization.
            _source = createContainer("Source");
            _dest = createContainer("Dest");
            WikiManager.get().insertWiki(getAdmin(), _source, "page", "body", WikiRendererType.HTML, "Page");
        }

        @Test
        public void testCopyWikiRequiresSourceAdmin() throws Exception
        {
            // Caller administers the destination only
            assertCrossContainerCopyRejected(_dest);
        }

        @Test
        public void testCopyWikiRequiresDestAdmin() throws Exception
        {
            // Caller administers the source only
            assertCrossContainerCopyRejected(_source);
        }

        // Drives a source->dest copy posted through callerAdminContainer an admin on BOTH folders must be
        // accepted (redirect) and actually copy the page
        private void assertCrossContainerCopyRejected(Container callerAdminContainer) throws Exception
        {
            User limitedAdmin = createUserInRole(callerAdminContainer, FolderAdminRole.class);
            ActionURL url = new ActionURL(CopyWikiAction.class, callerAdminContainer)
                    .addParameter("sourceContainer", _source.getPath())
                    .addParameter("destContainer", _dest.getPath());

            assertStatus(HttpServletResponse.SC_NOT_FOUND, post(url, limitedAdmin));
            assertTrue("No pages should have been copied into the destination", WikiSelectManager.getPageNames(_dest).isEmpty());

            assertStatus(HttpServletResponse.SC_FOUND, post(url, getAdmin()));
            assertFalse("An admin copy across both folders should have copied the wiki page", WikiSelectManager.getPageNames(_dest).isEmpty());
        }

        @Test
        public void testCopyWikiCannotCreateFolderWithoutParentAdmin() throws Exception
        {
            // Caller administers the source only, so must not be able to create a folder under the destination
            User limitedAdmin = createUserInRole(_source, FolderAdminRole.class);
            String newPath = _dest.getPath() + "/NewChild";

            assertStatus(HttpServletResponse.SC_NOT_FOUND, post(copyUrl(newPath), limitedAdmin));
            assertNull("The destination folder should not have been created", ContainerManager.getForPath(newPath));
        }

        @Test
        public void testCopyWikiChecksSourceBeforeCreatingFolder() throws Exception
        {
            // Caller administers the destination's parent but not the source. The source check has to come first,
            // otherwise the folder would be created and then left behind when the source check fails.
            User limitedAdmin = createUserInRole(_dest, FolderAdminRole.class);
            String newPath = _dest.getPath() + "/NewChild";
            ActionURL url = new ActionURL(CopyWikiAction.class, _dest)
                    .addParameter("sourceContainer", _source.getPath())
                    .addParameter("destContainer", newPath);

            assertStatus(HttpServletResponse.SC_NOT_FOUND, post(url, limitedAdmin));
            assertNull("The destination folder should not have been created", ContainerManager.getForPath(newPath));
        }

        @Test
        public void testCopyWikiCannotCreateProjectWithoutSiteAdmin() throws Exception
        {
            User limitedAdmin = createUserInRole(_source, FolderAdminRole.class);
            String newPath = "/CopyWikiNewProject-" + GUID.makeGUID();

            try
            {
                assertStatus(HttpServletResponse.SC_NOT_FOUND, post(copyUrl(newPath), limitedAdmin));
                assertNull("A new top-level project should not have been created", ContainerManager.getForPath(newPath));
            }
            finally
            {
                Container leftover = ContainerManager.getForPath(newPath);
                if (leftover != null)
                    ContainerManager.deleteAll(leftover, getAdmin());
            }
        }

        @Test
        public void testCopyWikiCreatesFolderUnderAdministeredParent() throws Exception
        {
            // Caller administers both the source and the parent of the new destination folder
            User limitedAdmin = createUserInRole(_source, FolderAdminRole.class);
            grantRole(limitedAdmin, _dest, FolderAdminRole.class);
            String newPath = _dest.getPath() + "/NewChild";

            assertStatus(HttpServletResponse.SC_FOUND, post(copyUrl(newPath), limitedAdmin));
            Container created = ContainerManager.getForPath(newPath);
            assertNotNull("The destination folder should have been created", created);
            assertEquals("Collaboration", created.getFolderType().getName());
            assertFalse("The wiki page should have been copied", WikiSelectManager.getPageNames(created).isEmpty());
        }

        private ActionURL copyUrl(String destPath)
        {
            return new ActionURL(CopyWikiAction.class, _source)
                    .addParameter("sourceContainer", _source.getPath())
                    .addParameter("destContainer", destPath);
        }

        @Test
        public void testAttachFilesRequiresUpdate() throws Exception
        {
            Container folder = createContainer("AttachFolder");
            WikiManager.get().insertWiki(getAdmin(), folder, "attachPage", "body", WikiRendererType.HTML, "Attach Page");
            String entityId = WikiSelectManager.getWiki(folder, "attachPage").getEntityId();

            ActionURL url = new ActionURL(AttachFilesAction.class, folder).addParameter("entityId", entityId);

            // A Reader must not be able to delete/replace the page's attachments
            User reader = createUserInRole(folder, ReaderRole.class);
            assertStatus(HttpServletResponse.SC_FORBIDDEN, post(url, reader));

            // Positive control: an Editor passes the UpdatePermission guard.
            User editor = createUserInRole(folder, EditorRole.class);
            assertNotEquals("An editor must pass the attachment UpdatePermission guard, not be blocked at 403",
                HttpServletResponse.SC_FORBIDDEN, post(url, editor).getStatus());
        }

        @Test
        public void testSaveWikiRepointsWebPartOnlyForAdmin() throws Exception
        {
            // GH Issue 1861
            Container folder = createContainer("WebPartFolder");
            WikiManager.get().insertWiki(getAdmin(), folder, "original", "body", WikiRendererType.HTML, "Original");
            Portal.addPart(folder, Portal.getPortalPart("Wiki"), WebPartFactory.LOCATION_BODY,
                Map.of("name", "original", "webPartContainer", folder.getId()));
            // addPart's returned WebPart never gets the inserted row's id
            int webPartId = Portal.getParts(folder).stream()
                .filter(part -> "Wiki".equals(part.getName()))
                .findFirst().orElseThrow().getRowId();
            ActionURL url = new ActionURL(SaveWikiAction.class, folder);

            User author = createUserInRole(folder, AuthorRole.class);
            assertStatus(HttpServletResponse.SC_OK, postJson(url, author, newPageJson("authorPage", webPartId)));
            assertNotNull("The author's page should still be created", WikiSelectManager.getWiki(folder, "authorPage"));
            Portal.WebPart webPart = Portal.getPart(folder, webPartId);
            assertNotNull(webPart);
            assertEquals("An author must not repoint the web part", "original", webPart.getPropertyMap().get("name"));

            assertStatus(HttpServletResponse.SC_OK, postJson(url, getAdmin(), newPageJson("adminPage", webPartId)));
            webPart = Portal.getPart(folder, webPartId);
            assertNotNull(webPart);
            assertEquals("An admin creating a page from the web part should repoint it", "adminPage", webPart.getPropertyMap().get("name"));
        }

        private JSONObject newPageJson(String name, int webPartId)
        {
            return new JSONObject()
                .put("name", name)
                .put("title", name)
                .put("body", "<p>" + name + "</p>")
                .put("rendererType", WikiRendererType.HTML.name())
                .put("webPartId", webPartId);
        }
    }

    // GH Issue 1860 regression test
    public static class EditWikiFormTestCase extends Assert
    {
        private static EditWikiForm bind(Map<String, String> params)
        {
            EditWikiForm form = new EditWikiForm();
            BindException errors = BaseViewAction.defaultBindParameters(form, "form", new MutablePropertyValues(params));
            assertFalse("Unexpected binding errors: " + errors.getAllErrors(), errors.hasErrors());
            return form;
        }

        private static @Nullable String cancelUrl(EditWikiForm form)
        {
            return StringUtils.trimToNull(Objects.toString(form.getCancelUrl(), null));
        }

        private static void assertDropped(String url)
        {
            EditWikiForm form = bind(Map.of("returnUrl", url, "cancelUrl", url));
            assertNull("returnUrl should be dropped: " + url, form.getReturnUrl());
            assertNull("cancelUrl should be dropped: " + url, cancelUrl(form));
        }

        @Test
        public void testUnsafeUrlsDropped()
        {
            assertDropped("https://evil.example.com/phish");
            assertDropped("//evil.example.com/phish");
            assertDropped("javascript:alert(1)");
        }

        @Test
        public void testLocalUrlKept()
        {
            String url = "/home/wiki-page.view?name=X";
            EditWikiForm form = bind(Map.of("returnUrl", url, "cancelUrl", url));
            assertTrue(Objects.toString(form.getReturnUrl(), "").contains("wiki-page.view"));
            assertTrue(Objects.toString(cancelUrl(form), "").contains("wiki-page.view"));
        }

        @Test
        public void testMissingOrEmptyIsNull()
        {
            EditWikiForm missing = bind(Map.of("name", "X"));
            assertNull(missing.getReturnUrl());
            assertNull(cancelUrl(missing));

            EditWikiForm empty = bind(Map.of("returnUrl", "", "cancelUrl", ""));
            assertNull(empty.getReturnUrl());
            assertNull(cancelUrl(empty));
        }
    }

    @TestWhen(TestWhen.When.BVT)
    public static class PermissionTestCase extends AbstractActionPermissionTest
    {
        @Override
        @Test
        public void testActionPermissions()
        {
            User user = TestContext.get().getUser();
            assertTrue(user.hasSiteAdminPermission());
            WikiController controller = new WikiController();

            // TODO: Check more actions

            // @RequiresPermission(ReadPermission.class)
            assertForReadPermission(user, false,
                controller.new PageAction(),
                controller.new PrintRawAction()
            );

            // @RequiresPermission(UpdatePermission.class)
            assertForUpdateOrDeletePermission(user,
                controller.new BackLinksAction(),
                controller.new PrintAllAction(),
                controller.new PrintAllRawAction(),
                controller.new PrintBranchAction()
            );
        }
    }

    // GH Issue 1972: wiki attachments download even when the URL asks for inline=true
    public static class AttachmentDownloadTestCase extends AbstractContainerScopingTest
    {
        @Test
        public void testDownloadHeaders() throws Exception
        {
            Container c = createContainer("A");
            WikiManager.get().insertWiki(getAdmin(), c, "page", "body", WikiRendererType.HTML, "Page");
            Wiki wiki = Objects.requireNonNull(WikiSelectManager.getWiki(c, "page"));
            AttachmentService.get().addAttachments(wiki.getAttachmentParent(), FILES.stream().map(file -> file.toAttachmentFile("")).toList(), getAdmin());

            for (UploadedFile file : FILES)
            {
                for (InlineParam param : InlineParam.values())
                {
                    ActionURL url = param.apply(getDownloadURL(c, wiki, file.name()));
                    assertDownload(url.getLocalURIString(), get(url, getAdmin()), file.name(), expectInline(file.name(), param, false));
                }
            }
        }
    }
}
