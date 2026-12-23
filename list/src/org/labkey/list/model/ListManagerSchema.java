/*
 * Copyright (c) 2014-2026 LabKey Corporation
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
package org.labkey.list.model;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.labkey.api.audit.AuditLogService;
import org.labkey.api.data.ActionButton;
import org.labkey.api.data.ButtonBar;
import org.labkey.api.data.Container;
import org.labkey.api.data.DataRegion;
import org.labkey.api.data.MenuButton;
import org.labkey.api.data.ContainerFilter;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.DisplayColumn;
import org.labkey.api.data.RenderContext;
import org.labkey.api.data.SimpleDisplayColumn;
import org.labkey.api.data.Sort;
import org.labkey.api.data.TableInfo;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.lists.permissions.DesignListPermission;
import org.labkey.api.module.Module;
import org.labkey.api.query.DefaultSchema;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.QuerySchema;
import org.labkey.api.query.QuerySettings;
import org.labkey.api.query.QueryView;
import org.labkey.api.query.UserSchema;
import org.labkey.api.security.User;
import org.labkey.api.security.permissions.AdminPermission;
import org.labkey.api.util.ButtonBuilder;
import org.labkey.api.util.LinkBuilder;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.DataView;
import org.labkey.api.view.ViewContext;
import org.labkey.api.writer.HtmlWriter;
import org.labkey.list.controllers.ListController;
import org.springframework.validation.BindException;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

public class ListManagerSchema extends UserSchema
{
    private static final Set<String> TABLE_NAMES;
    public static final String LIST_MANAGER = "ListManager";
    /** Site-admin-only: every picklist, including other users' private ones, which are hidden everywhere else. */
    public static final String ALL_PICKLISTS = "AllPicklists";
    public static final String SCHEMA_NAME = "ListManager";

    static
    {
        Set<String> names = new TreeSet<>();
        names.add(LIST_MANAGER);
        TABLE_NAMES = Collections.unmodifiableSet(names);
    }

    public ListManagerSchema(User user, Container container)
    {
        super(SCHEMA_NAME, "Contains list of lists", user, container, ExperimentService.get().getSchema());
        _hidden = true;
    }

    public static void register(Module module)
    {
        DefaultSchema.registerProvider(SCHEMA_NAME, new DefaultSchema.SchemaProvider(module)
        {
            @Override
            public boolean isAvailable(DefaultSchema schema, Module module)
            {
                return true;
            }

            @Override
            public QuerySchema createSchema(DefaultSchema schema, Module module)
            {
                return new ListManagerSchema(schema.getUser(), schema.getContainer());
            }
        });
    }

    @Nullable
    @Override
    public TableInfo createTable(String name, ContainerFilter cf)
    {
        if (LIST_MANAGER.equalsIgnoreCase(name))
        {
            TableInfo dbTable = getDbSchema().getTable("list");
            ListManagerTable table = new ListManagerTable(this, dbTable, cf);
            table.setName("Available Lists");
            return table;
        }
        else if (ALL_PICKLISTS.equalsIgnoreCase(name) && getUser().hasSiteAdminPermission())
        {
            ListManagerTable table = ListManagerTable.allPicklists(this, getDbSchema().getTable("list"), cf);
            table.setName("All Picklists");
            return table;
        }
        else
        {
            return null;
        }
    }

    @Override
    protected QuerySettings createQuerySettings(String dataRegionName, String queryName, String viewName)
    {
        QuerySettings settings = super.createQuerySettings(dataRegionName, queryName, viewName);
        if (LIST_MANAGER.equalsIgnoreCase(queryName))
        {
            settings.setBaseSort(new Sort("Name"));
        }
        return settings;
    }

    @Override
    @NotNull
    public QueryView createView(ViewContext context, @NotNull QuerySettings settings, BindException errors)
    {
        if (LIST_MANAGER.equalsIgnoreCase(settings.getQueryName()))
        {
            QueryView qv = new QueryView(this, settings, errors)
            {
                final QuerySettings s = getSettings();

                @Override
                protected void populateButtonBar(DataView view, ButtonBar bar)
                {
                    bar.add(super.createViewButton(getViewItemFilter()));
                    populateChartsReports(bar);
                    bar.add(createDeleteButton());
                    List<String> recordSelectorColumns = view.getDataRegion().getRecordSelectorValueColumns();
                    bar.add(super.createExportButton(recordSelectorColumns));
                    bar.add(createCreateNewListButton());
                    bar.add(createImportListArchiveButton());
                    bar.add(createExportArchiveButton());
                }

                private ActionButton createCreateNewListButton()
                {
                    ActionURL urlCreate = new ActionURL(ListController.EditListDefinitionAction.class, getContainer());
                    ActionButton btnCreate = new ActionButton("Create New List", urlCreate);
                    btnCreate.setDisplayPermission(DesignListPermission.class);
                    return btnCreate;
                }

                private ButtonBuilder.Button createImportListArchiveButton()
                {
                    ActionURL urlImport = new ActionURL(ListController.ImportListArchiveAction.class, getContainer());
                    urlImport.addReturnUrl(getReturnUrl());
                    ButtonBuilder.Button btnImport = new ButtonBuilder("Import List Archive")
                            .href(urlImport)
                            .build();
                    btnImport.setDisplayPermission(DesignListPermission.class);
                    return btnImport;
                }

                @Override
                public ActionButton createDeleteButton()
                {
                    if (!getContainer().hasPermission(getUser(), DesignListPermission.class))
                        return null;

                    if (!getContainer().hasPermission(getUser(), AdminPermission.class))
                    {
                        ActionURL urlDelete = new ActionURL(ListController.DeleteListDefinitionAction.class, getContainer());
                        urlDelete.addReturnUrl(getReturnUrl());
                        ActionButton btnDelete = new ActionButton(urlDelete, "Delete");
                        btnDelete.setIconCls("trash");
                        btnDelete.setActionType(ActionButton.Action.GET);
                        btnDelete.setRequiresSelection(true);
                        return btnDelete;
                    }

                    MenuButton menuDelete = new MenuButton("Delete");
                    menuDelete.setIconCls("trash");
                    menuDelete.setDisplayPermission(DesignListPermission.class);
                    menuDelete.setRequiresSelection(true);

                    ActionURL urlDelete = new ActionURL(ListController.DeleteListDefinitionAction.class, getContainer());
                    urlDelete.addReturnUrl(getReturnUrl());
                    menuDelete.addMenuItem("Delete List", "if (verifySelected(" + DataRegion.getJavaScriptObjectReference(getDataRegionName()) + ".form, \"" +
                            urlDelete.getLocalURIString() + "\", \"GET\", \"rows\")) " + DataRegion.getJavaScriptObjectReference(getDataRegionName()) + ".form.submit()");


                    ActionURL urlTruncate = new ActionURL(ListController.TruncateListDataAction.class, getContainer());
                    urlTruncate.addReturnUrl(getReturnUrl());
                    menuDelete.addMenuItem("Delete All Data from List", "if (verifySelected(" + DataRegion.getJavaScriptObjectReference(getDataRegionName()) + ".form, \"" +
                            urlTruncate.getLocalURIString() + "\", \"GET\", \"rows\")) " + DataRegion.getJavaScriptObjectReference(getDataRegionName()) + ".form.submit()");

                    return menuDelete;
                }

                private ActionButton createExportArchiveButton()
                {
                    ActionURL urlExport = new ActionURL(ListController.ExportListArchiveAction.class, getContainer());
                    ActionButton btnExport = new ActionButton(urlExport, "Export List Archive");
                    btnExport.setRequiresSelection(true);
                    btnExport.setActionType(ActionButton.Action.POST);
                    btnExport.setDisplayPermission(DesignListPermission.class);
                    return btnExport;
                }

                @Override
                protected void addDetailsAndUpdateColumns(List<DisplayColumn> ret, TableInfo table)
                {
                    if (getContainer().hasPermission(getUser(), DesignListPermission.class))
                    {
                        ret.add(new SimpleDisplayColumn()
                        {
                            @Override
                            public void renderGridCellContents(RenderContext ctx, HtmlWriter out)
                            {
                                Container c = ContainerManager.getForId(ctx.get(FieldKey.fromParts("container")).toString());
                                ActionURL designUrl = new ActionURL(ListController.EditListDefinitionAction.class, c);
                                designUrl.addParameter("listId", ctx.get(FieldKey.fromParts("listId")).toString());
                                out.write(LinkBuilder.labkeyLink("Design", designUrl));
                            }
                        });
                    }

                    if (AuditLogService.get().isViewable())
                    {
                        ret.add(new SimpleDisplayColumn()
                        {
                            @Override
                            public void renderGridCellContents(RenderContext ctx, HtmlWriter out)
                            {
                                Container c = ContainerManager.getForId(ctx.get(FieldKey.fromParts("container")).toString());
                                ActionURL historyUrl = new ActionURL(ListController.HistoryAction.class, c);
                                historyUrl.addParameter("listId", ctx.get(FieldKey.fromParts("listId")).toString());
                                out.write(LinkBuilder.labkeyLink("View History", historyUrl));
                            }
                        });
                    }
                }
            };

            qv.setAllowableContainerFilterTypes(
                ContainerFilter.Type.Current,
                ContainerFilter.Type.CurrentAndSubfolders,
                ContainerFilter.Type.CurrentPlusProjectAndShared,
                ContainerFilter.Type.AllFolders
            );

            return qv;
        }

        if (ALL_PICKLISTS.equalsIgnoreCase(settings.getQueryName()))
        {
            QueryView qv = new QueryView(this, settings, errors)
            {
                @Override
                protected void populateButtonBar(DataView view, ButtonBar bar)
                {
                    // List ids are unique only within a container and this grid spans containers, so the selection must name each row's own container for DeleteListDefinitionAction to resolve it
                    view.getDataRegion().setRecordSelectorValueColumns("ListId", "Container");

                    bar.add(super.createViewButton(getViewItemFilter()));
                    bar.add(createDeleteButton());
                    bar.add(super.createExportButton(view.getDataRegion().getRecordSelectorValueColumns()));
                }

                @Override
                public ActionButton createDeleteButton()
                {
                    ActionURL urlDelete = new ActionURL(ListController.DeleteListDefinitionAction.class, getContainer());
                    urlDelete.addReturnUrl(getReturnUrl());
                    ActionButton btnDelete = new ActionButton(urlDelete, "Delete");
                    btnDelete.setIconCls("trash");
                    btnDelete.setActionType(ActionButton.Action.GET);
                    btnDelete.setRequiresSelection(true);
                    return btnDelete;
                }
            };

            qv.setAllowableContainerFilterTypes(
                ContainerFilter.Type.Current,
                ContainerFilter.Type.CurrentAndSubfolders,
                ContainerFilter.Type.CurrentPlusProjectAndShared,
                ContainerFilter.Type.AllFolders
            );

            return qv;
        }

        return super.createView(context, settings, errors);
    }
    @Override
    public Set<String> getTableNames()
    {
        if (!getUser().hasSiteAdminPermission())
            return TABLE_NAMES;

        Set<String> names = new TreeSet<>(TABLE_NAMES);
        names.add(ALL_PICKLISTS);
        return Collections.unmodifiableSet(names);
    }
}
