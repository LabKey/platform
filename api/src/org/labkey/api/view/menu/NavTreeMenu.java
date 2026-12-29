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

package org.labkey.api.view.menu;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.labkey.api.data.Container;
import org.labkey.api.portal.ProjectUrls;
import org.labkey.api.util.DOM;
import org.labkey.api.util.DOM.Attribute;
import org.labkey.api.util.LinkBuilder;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.Collapsible;
import org.labkey.api.view.HttpView;
import org.labkey.api.view.NavTree;
import org.labkey.api.view.NavTreeManager;
import org.labkey.api.view.ViewContext;
import org.labkey.api.view.WebPartView;
import org.labkey.api.writer.HtmlWriter;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

import static org.labkey.api.util.DOM.Attribute.height;
import static org.labkey.api.util.DOM.Attribute.src;
import static org.labkey.api.util.DOM.Attribute.style;
import static org.labkey.api.util.DOM.Attribute.width;
import static org.labkey.api.util.DOM.DIV;
import static org.labkey.api.util.DOM.IMG;
import static org.labkey.api.util.DOM.TABLE;
import static org.labkey.api.util.DOM.TD;
import static org.labkey.api.util.DOM.TR;
import static org.labkey.api.util.DOM.at;
import static org.labkey.api.util.DOM.cl;

public class NavTreeMenu extends WebPartView<Object> implements Collapsible
{
    private List<NavTree> _elements;
    private String _collapseId;
    protected boolean _highlightSelection = true;

    protected NavTreeMenu(ViewContext context, String collapseId, String title, @Nullable ActionURL titleHref, boolean collapseByDefault, boolean applyCollapseState, List<NavTree> elements)
    {
        super(title);
        setFrame(FrameType.LEFT_NAVIGATION);
        _collapseId = collapseId;
        if (titleHref != null)
            setTitleHref(titleHref);
        _elements = elements;
        if (applyCollapseState)
        {
            // assume we're collapsed
            setCollapsed(collapseByDefault);
            NavTreeManager.applyExpandState(this, context);
        }
    }

    public NavTreeMenu(ViewContext context, String rootId, String title, boolean collapseByDefault, NavTree... elements)
    {
        this(context, rootId, title, null, collapseByDefault, true, Arrays.asList(elements));
    }

    public NavTreeMenu(ViewContext context, String rootId, NavTree... elements)
        {
        this(context, rootId, null, null, false, true, Arrays.asList(elements));
    }

    @Override
    public boolean isCollapsed()
    {
        Object collapsed = getViewContext().get("collapsed");
        return (collapsed instanceof Boolean) && ((Boolean) collapsed).booleanValue();
    }

    @Override
    public void setCollapsed(boolean collapsed)
    {
        enableExpandCollapse(_collapseId, collapsed);
    }
    
    public void setHighlightSelection(boolean highlightSelection)
    {
        _highlightSelection = highlightSelection;
    }

    protected void setId(String id)
    {
        _collapseId = id;
    }
    
    protected void setElements(ViewContext context, List<NavTree> elements)
    {
        _elements = elements;
        NavTreeManager.applyExpandState(this, context);
    }

    @NotNull
    @Override
    public List<? extends Collapsible> getChildren()
    {
        return Collections.emptyList();
    }

    public List<NavTree> getElements()
    {
        return _elements;
    }

    @Override
    public Collapsible findSubtree(String path)
    {
        if (path == null)
            return this;
        else
            return null;
    }

    @Override
    public String getId()
    {
        return _collapseId;
    }

    @Override
    protected void renderView(Object model, HtmlWriter out) throws Exception
    {
        if (_elements != null)
        {
            boolean indent = _elements.stream().anyMatch(NavTree::hasChildren);
            Predicate<String> isSelected = getSelectionMatcher();

            TABLE(
                cl("labkey-nav-tree"),
                (DOM.Renderable) ret -> {
                    for (NavTree element : _elements)
                        renderLinks(element, 0, "", element.getId(), indent, isSelected, ret);
                    return ret;
                }
            ).appendTo(out);
        }
    }

    private Predicate<String> getSelectionMatcher()
    {
        if (!_highlightSelection)
            return _ -> false;

        Container c = getViewContext().getContainer();
        ActionURL currentUrl = getViewContext().getActionURL();
        if (!c.isInFolderNav())
        {
            currentUrl = currentUrl.clone();
            currentUrl.setParsedPath(currentUrl.getParsedPath().getParent());
            c = c.getParent();
        }
        String pattern = PageFlowUtil.urlProvider(ProjectUrls.class).getStartURL(c).getLocalURIString();
        ActionURL url = currentUrl;

        return link -> null != link && matchPath(link, url, pattern);
    }

    private void renderLinks(NavTree nav, int level, String pathToHere, String rootId, boolean indentForExpansionGifs,
                             Predicate<String> isSelected, Appendable out)
    {
        String text = nav.getText();
        if (null != text)
        {
            if (level == 0)
                level = 1;
            // Escaped key so embedded '/' characters aren't confused with path separators when the expanded path is posted
            pathToHere = pathToHere + "/" + nav.getEscapedKey();
        }

        boolean hasChildren = nav.hasChildren();
        boolean collapsed = nav.isCollapsed();

        if (level > 0)
        {
            TR(cl("labkey-nav-tree-row", "labkey-header"),
                TD(cl("labkey-nav-tree-node"),
                    hasChildren ? renderExpandCollapse(text, collapsed, pathToHere, rootId) :
                        indentForExpansionGifs ? DIV(cl("labkey-nav-tree-indenter")) : null
                ),
                renderText(nav, isSelected)
            ).appendTo(out);
        }

        // Render children as nested table in a row
        if (hasChildren)
        {
            boolean childIndent = indentForExpansionGifs || nav.getChildren().stream().anyMatch(NavTree::hasChildren);
            int childLevel = level + 1;
            String childPath = pathToHere;

            TR(at(collapsed, style, "display:none"),
                TD(),
                TD(
                    TABLE(cl("labkey-nav-tree-child"),
                        (DOM.Renderable) ret -> {
                            for (NavTree child : nav.getChildren())
                                renderLinks(child, childLevel, childPath, rootId, childIndent, isSelected, ret);
                            return ret;
                        }
                    )
                )
            ).appendTo(out);
        }
    }

    private LinkBuilder renderExpandCollapse(@Nullable String text, boolean collapsed, String pathToHere, String rootId)
    {
        ViewContext context = getViewContext();
        ActionURL expandCollapseUrl = PageFlowUtil.urlProvider(ProjectUrls.class).getExpandCollapseURL(context.getContainer(), pathToHere, rootId);
        String image = context.getContextPath() + "/_images/" + (collapsed ? "plus.gif" : "minus.gif");
        String alt = (collapsed ? "Expand " : "Collapse ") + StringUtils.defaultString(text);

        return LinkBuilder.simpleLink(IMG(at(src, image, width, 9, height, 9, Attribute.alt, alt)), expandCollapseUrl)
            .onClick("return LABKEY.Utils.toggleLink(this,true);");
    }

    private DOM.Renderable renderText(NavTree nav, Predicate<String> isSelected)
    {
        String text = StringUtils.defaultString(nav.getText());
        String link = nav.getHref();
        String script = nav.getScript();

        if (null == link)
        {
            String id = null;
            if (StringUtils.isNotBlank(script))
            {
                var config = HttpView.currentPageConfig();
                id = config.makeId("navtree");
                config.addHandler(id, "click", script);
            }
            return TD(at(Attribute.id, id).cl("labkey-nav-tree-text"), text);
        }

        // Always open links to external sites in a new window or tab
        String target = null != nav.getTarget() ? nav.getTarget() :
            Strings.CI.startsWithAny(link, "http://", "https://") ? "_blank" : null;
        String rel = StringUtils.trimToNull(
            (nav.isNoFollow() ? "nofollow " : "") + ("_blank".equals(target) ? "noopener noreferrer" : ""));

        LinkBuilder lb = LinkBuilder.simpleLink(text, link)
            .id(nav.getId())
            .target(target)
            .rel(rel)
            .onClick(script);
        if (isSelected.test(link))
            lb.addClass("nav-tree-selected");

        return TD(cl("labkey-nav-tree-text"), lb);
    }

    protected boolean matchPath(String link, ActionURL currentUrl, String pattern)
    {
        if (link.endsWith(pattern))
        {
            ActionURL urlLink;
            urlLink = new ActionURL(link);
            return currentUrl.getParsedPath().equals(urlLink.getParsedPath());
        }
        return false;
    }
}
