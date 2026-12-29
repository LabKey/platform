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

package org.labkey.api.query;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.beanutils.ConversionException;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.poi.ss.usermodel.Workbook;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.action.ApiQueryResponse;
import org.labkey.api.attachments.ByteArrayAttachmentFile;
import org.labkey.api.compliance.ComplianceService;
import org.labkey.api.data.AbstractTableInfo;
import org.labkey.api.data.ActionButton;
import org.labkey.api.data.AnalyticsProviderItem;
import org.labkey.api.data.ButtonBar;
import org.labkey.api.data.ButtonBarConfig;
import org.labkey.api.data.ColumnHeaderType;
import org.labkey.api.data.ColumnInfo;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerFilter;
import org.labkey.api.data.ContainerFilterable;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.DataRegion;
import org.labkey.api.data.DataRegionSelection;
import org.labkey.api.data.DetailsColumn;
import org.labkey.api.data.DisplayColumn;
import org.labkey.api.data.ExcelWriter;
import org.labkey.api.data.HtmlExportWriter;
import org.labkey.api.data.MenuButton;
import org.labkey.api.data.PanelButton;
import org.labkey.api.data.RenderContext;
import org.labkey.api.data.Results;
import org.labkey.api.data.ResultsImpl;
import org.labkey.api.data.ShowRows;
import org.labkey.api.data.SimpleDisplayColumn;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.Sort;
import org.labkey.api.data.TSVGridWriter;
import org.labkey.api.data.TSVWriter;
import org.labkey.api.data.Table;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.UpdateColumn;
import org.labkey.api.data.dialect.SqlDialect;
import org.labkey.api.exp.RawValueColumn;
import org.labkey.api.query.snapshot.QuerySnapshotService;
import org.labkey.api.reports.Report;
import org.labkey.api.reports.ReportService;
import org.labkey.api.reports.report.ReportUrls;
import org.labkey.api.reports.report.r.RReport;
import org.labkey.api.reports.report.view.ReportUtil;
import org.labkey.api.reports.report.view.RunReportView;
import org.labkey.api.reports.report.view.ScriptReportBean;
import org.labkey.api.rstudio.RStudioService;
import org.labkey.api.security.User;
import org.labkey.api.security.permissions.AdminPermission;
import org.labkey.api.security.permissions.DeletePermission;
import org.labkey.api.security.permissions.InsertPermission;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.security.permissions.UpdatePermission;
import org.labkey.api.settings.AppProps;
import org.labkey.api.settings.ResourceURL;
import org.labkey.api.study.UnionTable;
import org.labkey.api.study.reports.CrosstabReport;
import org.labkey.api.util.ExceptionUtil;
import org.labkey.api.util.FileUtil;
import org.labkey.api.util.GUID;
import org.labkey.api.util.HtmlString;
import org.labkey.api.util.JunitUtil;
import org.labkey.api.util.LinkBuilder;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.Pair;
import org.labkey.api.util.ResponseHelper;
import org.labkey.api.util.StringExpression;
import org.labkey.api.util.StringExpressionFactory;
import org.labkey.api.util.StringUtilsLabKey;
import org.labkey.api.util.TestContext;
import org.labkey.api.util.URLHelper;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.DataView;
import org.labkey.api.view.GridView;
import org.labkey.api.view.HttpView;
import org.labkey.api.view.JspView;
import org.labkey.api.view.NavTrailConfig;
import org.labkey.api.view.NavTree;
import org.labkey.api.view.PopupMenuView;
import org.labkey.api.view.ViewContext;
import org.labkey.api.view.ViewServlet;
import org.labkey.api.view.WebPartView;
import org.labkey.api.view.template.ClientDependency;
import org.labkey.api.writer.ContainerUser;
import org.labkey.api.writer.HtmlWriter;
import org.springframework.validation.BindException;
import org.springframework.validation.Errors;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URISyntaxException;
import java.sql.ResultSet;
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
import java.util.TreeMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.stream.Collectors;

import static org.labkey.api.action.SpringActionController.ERROR_MSG;
import static org.labkey.api.util.DOM.P;
import static org.labkey.api.util.DOM.LK.errorClass;

/**
 * View that generates the majority of standard data grids/tables in the LabKey Server UI.
 * The backing query is lazily invoked when it comes time to render the QueryView.
 */
public class QueryView extends WebPartView<Object> implements ContainerUser
{
    public static final String EXCEL_WEB_QUERY_EXPORT_TYPE = "excelWebQuery";
    public static final String DATAREGIONNAME_DEFAULT = "query";

    private static final Logger _log = LogManager.getLogger(QueryView.class);
    private static final Map<String, ExportScriptFactory> _exportScriptFactories = new ConcurrentSkipListMap<>();

    protected static final String INSERT_DATA_TEXT = "Insert Data";
    protected static final String INSERT_ROW_TEXT = "Insert New Row";
    protected static final String IMPORT_BULK_DATA_TEXT = "Import Bulk Data";

    protected DataRegion.ButtonBarPosition _buttonBarPosition = DataRegion.ButtonBarPosition.TOP;
    private ButtonBarConfig _buttonBarConfig = null;
    private boolean _showDetailsColumn = true;
    private boolean _showUpdateColumn = true;
    private DataRegion.MessageSupplier _messageSupplier;

    private String _linkTarget;

    // Overrides for any URLs that might already be set on the TableInfo
    private DetailsURL _updateURL;
    private DetailsURL _detailsURL;
    private String _insertURL;
    private String _importURL;
    private String _deleteURL;

    private boolean _hasExportRStudioPanel = false;


    public static void register(ExportScriptFactory factory)
    {
        register(factory, false);
    }

    public static void register(ExportScriptFactory factory, boolean overrideBaseFactory)
    {
        if (!overrideBaseFactory)
            assert null == _exportScriptFactories.get(factory.getScriptType());

        _exportScriptFactories.put(factory.getScriptType(), factory);
    }

    public static ExportScriptFactory getExportScriptFactory(String type)
    {
        return _exportScriptFactories.get(type);
    }

    static public QueryView create(ViewContext context, UserSchema schema, QuerySettings settings, BindException errors)
    {
        return schema.createView(context, settings, errors);
    }

    static public QueryView create(QueryForm form, BindException errors)
    {
        form.ensureSchemaExists();

        return create(form.getViewContext(), form.getSchema(), form.getQuerySettings(), errors);
    }

    private QueryDefinition _queryDef;
    private CustomView _customView;
    private UserSchema _schema;
    private Errors _errors;
    private final List<QueryException> _parseErrors = new ArrayList<>();
    private QuerySettings _settings;
    private boolean _showRecordSelectors = false;

    private boolean _shadeAlternatingRows = true;
    private boolean _showFilterDescription = true;
    private boolean _showBorders = true;
    private boolean _showSurroundingBorder = true;
    private Report _report;

    private boolean _showExportButtons = true;
    private boolean _showRStudioButton = false; // might want show by default if rstudio is configured
    private boolean _showInsertNewButton = true;
    private boolean _showImportDataButton = true;
    private boolean _showDeleteButton = true;
    private boolean _showDeleteButtonConfirmationText = true;
    private boolean _showConfiguredButtons = true;
    private boolean _allowExportExternalQuery = true;

    private static final Set<ContainerFilter.Type> STANDARD_CONTAINER_FILTERS = Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(ContainerFilter.Type.Current, ContainerFilter.Type.CurrentAndSubfolders, ContainerFilter.Type.AllFolders)));

    /** The container filters (called "Folder Filter" in the UI) that should be available to users in the Views menu */
    @NotNull
    private Set<ContainerFilter.Type> _allowableContainerFilterTypes = STANDARD_CONTAINER_FILTERS;
    private boolean _useQueryViewActionExportURLs = false;
    private boolean _printView = false;
    private boolean _exportView = false;
    private boolean _apiResponseView = false;
    private boolean _showPagination = true;
    private boolean _showPaginationCount = true;
    private boolean _showPaginationCountAsync = false;
    private boolean _showReports = true;
    private ReportService.ItemFilter _itemFilter = DEFAULT_ITEM_FILTER;

    public static ReportService.ItemFilter DEFAULT_ITEM_FILTER = (type, label) ->
    {
        if (ReportService.get().getGlobalItemFilterTypes().contains(type)) return true;
        if (RReport.TYPE.equals(type)) return true;
        return CrosstabReport.TYPE.equals(type);
    };

    private TableInfo _table;

    public QueryView(QueryForm form, Errors errors)
    {
        this(form.getSchema(), form.getQuerySettings(), errors);
    }


    /**
     * Must call setSettings before using the view
     */
    public QueryView(UserSchema schema)
    {
        super(FrameType.DIV);
        setSchema(schema);
    }

    @Override
    public void setTitle(CharSequence title)
    {
        super.setTitle(title);
        if (StringUtils.isNotEmpty(title) && getFrame()==FrameType.DIV)
            setFrame(FrameType.PORTAL);
    }


    /** Use the constructor that takes an Errors object instead */
    @Deprecated
    protected QueryView(UserSchema schema, QuerySettings settings)
    {
        this(schema, settings, null);
    }

    public QueryView(UserSchema schema, QuerySettings settings, @Nullable Errors errors)
    {
        this(schema);
        // TODO: stop passing in null Errors. For now, new one up if null.
        _errors = errors != null ? errors : new BindException(new Object(), "form");
        if (null != settings)
            setSettings(settings);
    }

    public QuerySettings getSettings()
    {
        return _settings;
    }


    protected void setSettings(QuerySettings settings)
    {
        if (null != _settings || null == _schema)
            throw new IllegalStateException();
        _settings = settings;
        _queryDef = settings.getQueryDef(_schema);
        // Disable external exports (scripts, etc) since they will run in a different HTTP session that doesn't
        // have access to the temporary query
        if (_queryDef != null)
        {
            _allowExportExternalQuery &= !_queryDef.isTemporary();
        }
        _customView = settings.getCustomView(getViewContext(), getQueryDef());
    }


    protected int getMaxRows()
    {
        if (getShowRows() == ShowRows.NONE)
            return Table.NO_ROWS;
        if (getShowRows() != ShowRows.PAGINATED)
            return Table.ALL_ROWS;
        return getSettings().getMaxRows();
    }


    protected long getOffset()
    {
        if (getShowRows() != ShowRows.PAGINATED)
            return 0;
        return getSettings().getOffset();
    }

    protected ShowRows getShowRows()
    {
        return getSettings().getShowRows();
    }

    protected String getSelectionKey()
    {
        return getSettings().getSelectionKey();
    }

    /**
     * Returns an ActionURL for the "returnUrl" parameter or the current ActionURL if none.
     */
    public URLHelper getReturnUrl()
    {
        return getSettings().getReturnUrlHelper(ViewServlet.getRequestURL());
    }

    protected boolean verboseErrors()
    {
        return true;
    }


    protected boolean ignoreUserFilter()
    {
        return (getViewContext().getRequest() != null && getViewContext().getRequest().getParameter(param(QueryParam.ignoreFilter)) != null) ||
                (getSettings() != null && getSettings().getIgnoreUserFilter());
    }

    // ignores filters on the custom view but not those added through query settings
    protected boolean ignoreViewFilter()
    {
        return getSettings() != null && getSettings().getIgnoreViewFilter();
    }

    protected void renderErrors(HtmlWriter out, String message, List<? extends Throwable> errors)
    {
        boolean isEditable = getQueryDef() != null && getQueryDef().canEdit(getUser()) && getQueryDef().isSqlEditable();
        P(
            errorClass(),
            message,
            isEditable ? HtmlString.NBSP : null,
            isEditable ? LinkBuilder.simpleLink("Edit Query", Objects.requireNonNull(getSchema().urlFor(QueryAction.sourceQuery, getQueryDef()))) : null
        ).appendTo(out);

        Set<String> seen = new HashSet<>();

        if (verboseErrors())
        {
            for (Throwable e : errors)
            {
                if (e instanceof QueryParseException)
                {
                    out.write(e.getMessage());
                }
                else
                {
                    out.write(e.toString());
                }

                String resolveURL = ExceptionUtil.getExceptionDecoration(e, ExceptionUtil.ExceptionInfo.ResolveURL);
                if (null != resolveURL && seen.add(resolveURL))
                {
                    String resolveText = ExceptionUtil.getExceptionDecoration(e, ExceptionUtil.ExceptionInfo.ResolveText);
                    if (getUser().isPlatformDeveloper())
                    {
                        out.write(" ");
                        out.write(LinkBuilder.labkeyLink(Objects.toString(resolveText, "resolve"), resolveURL));
                    }
                }
                out.write(HtmlString.BR);
            }
        }
    }

    /* delay load menu, because it is usually visible==false */
    private class QueryNavTreeMenuButton extends MenuButton
    {
        private boolean populated = false;

        QueryNavTreeMenuButton(String label)
        {
            super(label);
            setVisible(false);
        }

        @Override
        public void setVisible(boolean visible)
        {
            if (visible && !populated)
            {
                populateMenu();
                populated = true;
            }
            super.setVisible(visible);
        }

        private void populateMenu()
        {
            if (getQueryDef() != null)
            {
                NavTree editQueryItem;
                if (getQueryDef().isSqlEditable() && getQueryDef().canEdit(getUser()))
                    editQueryItem = new NavTree("Edit Query", getSchema().urlFor(QueryAction.sourceQuery, getQueryDef()));
                else
                    editQueryItem = new NavTree("View Definition", getSchema().urlFor(QueryAction.schemaBrowser, getQueryDef()));
                addMenuItem(editQueryItem);

                if (getQueryDef().isMetadataEditable() && getQueryDef().canEditMetadata(getUser()))
                {
                    NavTree editMetadataItem = new NavTree("Edit Metadata", getSchema().urlFor(QueryAction.metadataQuery, getQueryDef()));
                    addMenuItem(editMetadataItem);
                }
            }

            addSeparator();

            if (getSchema().shouldRenderTableList())
            {
                String current = getQueryDef() != null ? getQueryDef().getName() : null;
                URLHelper target = urlRefreshQuery();

                for (QueryDefinition query : getSchema().getTablesAndQueries(true))
                {
                    String name = query.getName();
                    NavTree item = new NavTree(name, target.clone().replaceParameter(param(QueryParam.queryName), name));
                    // Intentionally don't set the description so we can avoid having to instantiate all of the TableInfos,
                    // which can be expensive for some schemas
                    if (name.equals(current))
                        item.setStrong(true);
                    item.setImageSrc(new ResourceURL("/reports/grid.gif"));
                    item.setImageCls("fa fa-table");
                    addMenuItem(item);
                }
            }
            else
            {
                ActionURL schemaBrowserURL = PageFlowUtil.urlProvider(QueryUrls.class).urlSchemaBrowser(getContainer(), getSchema().getName());
                addMenuItem("Schema Browser", schemaBrowserURL);
            }
        }
    }


    public MenuButton createQueryPickerButton(String label)
    {
        return new QueryNavTreeMenuButton(label);
    }


    @Override
    public User getUser()
    {
        return _schema.getUser();
    }

    public UserSchema getSchema()
    {
        return _schema;
    }

    protected void setSchema(UserSchema schema)
    {
        if (null != _settings || null != _schema)
            throw new IllegalStateException();
        _schema = schema;
    }

    @Override
    public Container getContainer()
    {
        return _schema.getContainer();
    }

    protected StringExpression urlExpr(QueryAction action)
    {
        StringExpression expr = switch (action)
        {
            case detailsQueryRow -> _detailsURL;
            case updateQueryRow -> _updateURL;
            default -> null;

            // NOTE: details/update URL may not get picked up from TableInfo if subclass overrides createTable()
            // but that case should use QueryView.setDetailsURL/setUpdateURL() anyway
        };

        if (null == expr)
            expr = getQueryDef().urlExpr(action, _schema.getContainer());

        if (expr == null)
            return null;

        // Don't append the returnUrl parameter in API responses
        if (!isApiResponseView())
        {
            switch (action)
            {
                case detailsQueryRow:
                case updateQueryRow:
                case insertQueryRow:
                case importData:
                case updateQueryRows:
                case deleteQueryRows:
                {
                    // ICK
                    URLHelper returnUrl = getReturnUrl();
                    if (returnUrl != null)
                    {
                        String encodedReturnURL = PageFlowUtil.encode(returnUrl.getLocalURIString());
                        expr = ((StringExpressionFactory.AbstractStringExpression) expr).addParameter(ActionURL.Param.returnUrl.name(), encodedReturnURL);
                    }
                }
            }
        }

        return expr;
    }

    @Nullable
    protected ActionURL urlFor(QueryAction action)
    {
        ActionURL ret = null;
        switch (action)
        {
            case deleteQueryRows:
                if (null != _deleteURL)
                    ret = DetailsURL.fromString(_deleteURL).setContainerContext(_schema.getContainer()).getActionURL();
                break;
            case detailsQueryRow:
                // TODO kinda suspect... since this is a per-row url
                if (null != _detailsURL)
                    ret = _detailsURL.getActionURL();
                break;
            case updateQueryRow:
                // TODO also kinda suspect...
                if (null != _updateURL)
                    ret = _updateURL.getActionURL();
                break;
            case insertQueryRow:
                if (null != _insertURL)
                    ret = DetailsURL.fromString(_insertURL).setContainerContext(_schema.getContainer()).getActionURL();
                break;
            case importData:
                if (null != _importURL)
                    ret = DetailsURL.fromString(_importURL).setContainerContext(_schema.getContainer()).getActionURL();
                break;
        }

        if (null == ret && null != getQueryDef())
            ret = _schema.urlFor(action, getQueryDef());

        if (ret == null)
        {
            return null;
        }

        // Issue 11280: Export URLs don't include the query's base sort/filter.
        // The solution is to expand the custom view's saved sort/filter before adding the base sort/filter.
        // NOTE: This is a temporary solution.
        //
        // We won't need to expand the saved custom view filters or analyticsProviders.  Filters can be applied
        // in any order and the analyticsProviders don't make much sense in the exported xls or tsv files.
        //
        // The correct long term solution is to (a) create proper QueryView subclasses using UserSchema.createView()
        // and (b) use POST instead of GET for the export actions (or others) to match the LABKEY.QueryWebPart config behavior.
        // Using POST is necessary since the LABKEY.QueryWebPart config expresses other options (column lists, grid rendering options, etc) that can't be expressed on URLs.
        //
        // Issue 17313: Exporting from a grid should respect "Apply View Filter" state
        if (_customView != null)
        {
            if (_customView.getName() != null)
                ret.addParameter(DATAREGIONNAME_DEFAULT + "." + QueryParam.viewName, _customView.getName());

            if (!ignoreUserFilter() && _customView != null && _customView.hasFilterOrSort())
            {
                _customView.applyFilterAndSortToURL(ret, DATAREGIONNAME_DEFAULT);
            }
        }

        // Applying the base sort/filter to the url is lossy in that anyone consuming the url can't
        // determine if the sort/filter originated from QuerySettings or from a user applied sort/filter.
        getSettings().getBaseFilter().applyToURL(ret, DATAREGIONNAME_DEFAULT);

        if (!getSettings().getBaseSort().getSortList().isEmpty())
            getSettings().getBaseSort().applyToURL(ret, DATAREGIONNAME_DEFAULT, true);

        switch (action)
        {
            case deleteQuery:
            case sourceQuery:
                break;
            case detailsQueryRow:
            case updateQueryRow:
            case insertQueryRow:
            case importData:
            case updateQueryRows:
            case deleteQueryRows:
                ret.addReturnUrl(getReturnUrl());
                break;
            case editSnapshot:
                ret.addParameter("snapshotName", getSettings().getQueryName());
            case createSnapshot:

            case exportRowsExcel:
            case exportRowsXLSX:
            case exportRowsTsv:
            case exportScript:
            case signRowsExcel:
            case signRowsXLSX:
            case signRowsTsv:
            case selectAll:
            case printRows:
            {
                if (_useQueryViewActionExportURLs)
                {
                    ret = getViewContext().cloneActionURL();
                    ret.addParameter("exportType", action.name());
                    ret.addParameter("dataRegionName", getExportRegionName());

                    // NOTE: Default export will export all rows, but the user may choose to export ShowRows.SELECTED in the export panel
                    ret.deleteParameter(getExportRegionName() + ".maxRows");
                    ret.replaceParameter(getExportRegionName() + ".showRows", ShowRows.ALL.toString());
                    break;
                }
                ActionURL expandedURL = getViewContext().cloneActionURL();
                addParamsByPrefix(ret, expandedURL, getDataRegionName() + ".", DATAREGIONNAME_DEFAULT + ".");
                // Copy the other parameters that aren't scoped to the data region as well. Some exports may use them.
                // For example, see issue 15451
                for (Map.Entry<String, String[]> entry : expandedURL.getParameterMap().entrySet())
                {
                    String name = entry.getKey();
                    // schemaName isn't prefixed with the data region name, and don't specify a special data region name
                    if (!name.equals("schemaName") && !name.equals("dataRegionName") && !name.startsWith(getDataRegionName() + ".") && !name.startsWith(DATAREGIONNAME_DEFAULT + "."))
                    {
                        for (String value : entry.getValue())
                        {
                            ret.addParameter(entry.getKey(), value);
                        }
                    }
                }

                ret.addParameter(DATAREGIONNAME_DEFAULT + "." + QueryParam.selectionKey, getSelectionKey());

                // NOTE: Default export will export all rows, but the user may choose to export ShowRows.SELECTED in the export panel
                ret.deleteParameter(DATAREGIONNAME_DEFAULT + ".maxRows");
                ret.replaceParameter(DATAREGIONNAME_DEFAULT + ".showRows", ShowRows.ALL.toString());
                break;
            }
            case excelWebQueryDefinition:
            {
                if (_useQueryViewActionExportURLs)
                {
                    ActionURL expandedURL = getViewContext().cloneActionURL();
                    expandedURL.addParameter("exportType", EXCEL_WEB_QUERY_EXPORT_TYPE);
                    expandedURL.addParameter("exportRegion", getDataRegionName());
                    ret.addParameter("queryViewActionURL", expandedURL.getLocalURIString());

                    // NOTE: Default export will export all rows, but the user may choose to export ShowRows.SELECTED in the export panel
                    ret.deleteParameter(getExportRegionName() + ".maxRows");
                    ret.replaceParameter(getExportRegionName() + ".showRows", ShowRows.ALL.toString());
                    break;
                }
                ActionURL expandedURL = getViewContext().cloneActionURL();
                addParamsByPrefix(ret, expandedURL, getDataRegionName() + ".", DATAREGIONNAME_DEFAULT + ".");

                // NOTE: Default export will export all rows, but the user may choose to export ShowRows.SELECTED in the export panel
                ret.deleteParameter(DATAREGIONNAME_DEFAULT + ".maxRows");
                ret.replaceParameter(DATAREGIONNAME_DEFAULT + ".showRows", ShowRows.ALL.toString());
                break;
            }
            case createRReport:
                ScriptReportBean bean = new ScriptReportBean();
                bean.setReportType(RReport.TYPE);
                bean.setSchemaName(_schema.getSchemaName());
                bean.setQueryName(getSettings().getQueryName());
                bean.setViewName(getSettings().getViewName());
                bean.setDataRegionName(getDataRegionName());

                bean.setRedirectUrl(getReturnUrl().getLocalURIString());
                return ReportUtil.getScriptReportDesignerURL(_viewContext, bean);
        }
        return ret;
    }

    protected ActionButton actionButton(String label, QueryAction action)
    {
        return actionButton(label, action, null, null);
    }

    protected ActionButton actionButton(String label, QueryAction action, @Nullable String parameterToAdd, @Nullable String parameterValue)
    {
        ActionURL url = urlFor(action);
        if (url == null)
        {
            return null;
        }
        if (parameterToAdd != null)
            url.addParameter(parameterToAdd, parameterValue);
        return new ActionButton(label, url);
    }

    protected String param(QueryParam param)
    {
        return param(param.toString());
    }

    protected String param(String param)
    {
        return getDataRegionName() + "." + param;
    }

    protected URLHelper urlRefreshQuery()
    {
        URLHelper ret = getSettings().getReturnUrlHelper(getSettings().getSortFilterURL());
        ret = ret.clone();
        ret.deleteParameter(param(QueryParam.queryName));
        ret.deleteParameter(param(QueryParam.viewName));
        ret.deleteParameter(param(QueryParam.reportId));
        for (String key : ret.getKeysByPrefix(getDataRegionName() + "."))
        {
            ret.deleteFilterParameters(key);
        }
        return ret;
    }

    protected ActionURL urlBaseView()
    {
        ActionURL ret = getSettings().getSortFilterURL();
        for (String key : ret.getKeysByPrefix(getDataRegionName() + "."))
        {
            ret.deleteFilterParameters(key);
        }
        ret.deleteParameter(DataRegion.LAST_FILTER_PARAM);
        return ret;
    }

    protected URLHelper urlChangeView()
    {
        URLHelper ret = getSettings().getReturnUrlHelper();
        if (null == ret)
        {
            ret = getSettings().getSortFilterURL();
        }
        else if (getSettings().getDataRegionName() != null)
        {
            ret = ret.clone();
            // if we are using a returnUrl for this QV, make sure we apply any sort and filter
            // parameters so that reports stay in sync with the data region.
            URLHelper url = getSettings().getSortFilterURL();
            for (String param : url.getKeysByPrefix(getSettings().getDataRegionName()))
            {
                ret.replaceParameter(param, url.getParameter(param));
            }
        }
        else
        {
            ret = ret.clone();
        }

        ret.deleteParameter(param(QueryParam.viewName));
        ret.deleteParameter(param(QueryParam.reportId));
        ret.deleteParameter(RunReportView.CACHE_PARAM);
        ret.deleteParameter(RunReportView.TAB_PARAM);
        return ret;
    }

    protected void addParamsByPrefix(ActionURL target, ActionURL source, String oldPrefix, String newPrefix)
    {
        for (String key : source.getKeysByPrefix(oldPrefix))
        {
            String suffix = key.substring(oldPrefix.length());
            String newKey = newPrefix + suffix;
            for (String value : source.getParameterValues(key))
            {
                boolean isQueryParam = false;
                try
                {
                    Enum.valueOf(QueryParam.class, suffix);
                    isQueryParam = true;
                }
                catch (Exception ignore) { }

                if (suffix.equals("sort"))
                {
                    // Prepend source sort parameter before target's existing sort
                    String targetSort = target.getParameter(key);
                    if (targetSort != null && !targetSort.isEmpty())
                        value = value + "," + targetSort;
                    target.replaceParameter(newKey, value);
                }
                else if (isQueryParam)
                {
                    // Issue 20779: Error: Query 'Containers,Containers' in schema 'core' doesn't exist
                    // Issue 21101: Cannot export QueryWebPart views using a custom sql query to Excel file
                    // Only a single non-empty value is accepted for query parameters -- overwrite the existing parameter so we don't have duplicate parameters.
                    if (value != null && !value.isEmpty())
                        target.replaceParameter(newKey, value);
                }
                else
                {
                    target.addParameter(newKey, value);
                }
            }
        }
    }

    protected boolean canInsert()
    {
        TableInfo table = getTable();
        return table != null && table.hasPermission(getUser(), InsertPermission.class) && table.getUpdateService() != null;
    }

    protected boolean canUpdate()
    {
        TableInfo table = getTable();
        return table != null && table.hasPermission(getUser(), UpdatePermission.class) && table.getUpdateService() != null;
    }

    protected boolean canDelete()
    {
        TableInfo table = getTable();
        return table != null && table.hasPermission(getUser(), DeletePermission.class);
    }

    protected boolean isAdmin()
    {
        TableInfo table = getTable();
        return table != null && table.hasPermission(getUser(), AdminPermission.class);
    }

    private boolean allowQueryTableInsertURLOverride()
    {
        TableInfo table = getTable();
        return table != null && table.hasInsertURLOverride() && table.allowQueryTableURLOverrides();
    }

    protected boolean allowQueryTableUpdateURLOverride()
    {
        TableInfo table = getTable();
        return table != null && table.hasUpdateURLOverride() && table.allowQueryTableURLOverrides();
    }

    private boolean allowQueryTableDeleteURLOverride()
    {
        TableInfo table = getTable();
        return table != null && table.hasDeleteURLOverride() && table.allowQueryTableURLOverrides();
    }

    public boolean showInsertNewButton()
    {
        return _showInsertNewButton;
    }

    public void setShowInsertNewButton(boolean showInsertNewButton)
    {
        _showInsertNewButton = showInsertNewButton;
    }

    public boolean showImportDataButton()
    {
        return _showImportDataButton;
    }

    public void setShowImportDataButton(boolean show)
    {
        _showImportDataButton = show;
    }

    public boolean showDeleteButton()
    {
        return _showDeleteButton;
    }

    public void setShowDeleteButton(boolean showDeleteButton)
    {
        _showDeleteButton = showDeleteButton;
    }

    public boolean showDeleteButtonConfirmationText()
    {
        return _showDeleteButtonConfirmationText;
    }

    public void setShowDeleteButtonConfirmationText(boolean showDeleteButtonConfirmationText)
    {
        _showDeleteButtonConfirmationText = showDeleteButtonConfirmationText;
    }

    public boolean showRecordSelectors()
    {
        return _showRecordSelectors;
    }

    /**
     * Show record selectors usually doesn't need to be explicitly set.  If the ButtonBar contains
     * a button that requires selection, the record selectors will be added.
     */
    public void setShowRecordSelectors(boolean showRecordSelectors)
    {
        _showRecordSelectors = showRecordSelectors;
    }

    protected void populateReportButtonBar(ButtonBar bar)
    {
        MenuButton queryButton = createQueryPickerButton("Query");
        queryButton.setVisible(getSettings().getAllowChooseQuery());
        bar.add(queryButton);

        if (getSettings().getAllowChooseView())
        {
            bar.add(createViewButton(_itemFilter));
            populateChartsReports(bar);
        }

        if (showExportButtons())
        {
            ActionButton b = createPrintButton();
            if (null != b)
                bar.add(b);
        }
    }

    protected void populateButtonBar(DataView view, ButtonBar bar)
    {
        MenuButton queryButton = createQueryPickerButton("Query");
        queryButton.setVisible(getSettings().getAllowChooseQuery());
        bar.add(queryButton);

        if (getSettings().getAllowChooseView())
        {
            bar.add(createViewButton(_itemFilter));
        }

        populateChartsReports(bar);

        if ((canInsert() || allowQueryTableInsertURLOverride()) && (showInsertNewButton() || showImportDataButton()))
        {
            bar.add(createInsertMenuButton());
        }

        if ((canDelete() || allowQueryTableDeleteURLOverride()) && showDeleteButton())
        {
            bar.add(createDeleteButton());
        }

        if (showExportButtons())
        {
            List<String> recordSelectorColumns = view.getDataRegion().getRecordSelectorValueColumns();

            PanelButton b = createExportButton(recordSelectorColumns);
            if (b.hasSubPanels())
            {
                // Issue 24530: Add record selectors for exporting selected items.  Assumes that all export panels support selection.
                if ((recordSelectorColumns != null && !recordSelectorColumns.isEmpty()) || (getTable() != null && !getTable().getPkColumns().isEmpty()))
                {
                    bar.setAlwaysShowRecordSelectors(true);
                }
                bar.add(b);
            }

            ActionButton rs = createExportToRStudioButton();
            if (null != rs)
                bar.add(rs);
        }
    }

    @Nullable ActionButton createExportToRStudioButton()
    {
        ActionButton rstudio = new ActionButton("RStudio");
        String script = DataRegion.getJavaScriptObjectReference(getDataRegionName()) + ".toggleButtonPanel('export','rstudio'); return false;";
        rstudio.setScript(script, false);
        rstudio.setVisible(showRStudioButton());
        rstudio.setEnabled(_hasExportRStudioPanel);
        rstudio.setDisplayPermission(ReadPermission.class);
        return rstudio;
    }

    @Nullable
    public ActionButton createEditMultipleButton()
    {
        ActionButton btn = null;
        ActionURL editMultipleURL = urlFor(QueryAction.updateQueryRows);
        if (editMultipleURL != null)
        {
            editMultipleURL.addParameter(DataRegionSelection.DATA_REGION_SELECTION_KEY, _settings.getSelectionKey());
            btn = new ActionButton(editMultipleURL, "Edit Multiple");
            btn.setActionType(ActionButton.Action.POST);
            btn.setDisplayPermission(UpdatePermission.class);
            btn.setRequiresSelection(true, 2, null);
        }
        return btn;
    }

    @Nullable
    public ActionButton createDeleteButton()
    {
        return createDeleteButton(showDeleteButtonConfirmationText());
    }

    public ActionButton createDeleteButton(boolean showConfirmation)
    {
        ActionURL urlDelete = urlFor(QueryAction.deleteQueryRows);
        if (urlDelete != null)
        {
            ActionButton btnDelete = new ActionButton(urlDelete, "Delete");
            btnDelete.setIconCls("trash");
            btnDelete.setActionType(ActionButton.Action.POST);
            btnDelete.setDisplayPermission(DeletePermission.class);
            if (showConfirmation)
                btnDelete.setRequiresSelection(true, "Are you sure you want to delete the selected row?", "Are you sure you want to delete the selected rows?");
            else
                btnDelete.setRequiresSelection(true);
            return btnDelete;
        }
        return null;
    }

    public ActionButton createInsertMenuButton()
    {
        return createInsertMenuButton(null, null);
    }

    public ActionButton createInsertMenuButton(ActionURL overrideInsertUrl, ActionURL overrideImportUrl)
    {
        MenuButton button = new MenuButton("Insert");
        button.setTooltip(getInsertButtonText(INSERT_DATA_TEXT));
        button.setIconCls("plus");
        boolean hasInsertNewOption = false;
        boolean hasImportDataOption = false;

        if (showInsertNewButton())
        {
            ActionURL urlInsert = overrideInsertUrl == null ? urlFor(QueryAction.insertQueryRow) : overrideInsertUrl;
            if (urlInsert != null)
            {
                NavTree insertNew = new NavTree(getInsertButtonText(getInsertButtonText(INSERT_ROW_TEXT)), urlInsert);
                button.addMenuItem(insertNew);
                hasInsertNewOption = true;
            }
        }

        if (showImportDataButton())
        {
            ActionURL urlImport = overrideImportUrl == null ? urlFor(QueryAction.importData) : overrideImportUrl;
            if (urlImport != null && urlImport != AbstractTableInfo.LINK_DISABLER_ACTION_URL)
            {
                NavTree importData = new NavTree(getInsertButtonText(IMPORT_BULK_DATA_TEXT), urlImport);
                button.addMenuItem(importData);
                hasImportDataOption = true;
            }
        }

        return hasInsertNewOption &&  hasImportDataOption? button : hasInsertNewOption ? createInsertButton() : hasImportDataOption ? createImportButton() : null;
    }

    public ActionButton createInsertButton()
    {
        ActionURL urlInsert = urlFor(QueryAction.insertQueryRow);
        if (urlInsert != null)
        {
            ActionButton btnInsert = new ActionButton(urlInsert, getInsertButtonText(INSERT_ROW_TEXT));
            btnInsert.setActionType(ActionButton.Action.LINK);
            btnInsert.setTooltip(getInsertButtonText(INSERT_ROW_TEXT));
            btnInsert.setIconCls("plus");
            return btnInsert;
        }
        return null;
    }

    public ActionButton createImportButton()
    {
        ActionURL urlImport = urlFor(QueryAction.importData);
        if (urlImport != null && urlImport != AbstractTableInfo.LINK_DISABLER_ACTION_URL)
        {
            ActionButton btnInsert = new ActionButton(urlImport, getInsertButtonText(IMPORT_BULK_DATA_TEXT));
            btnInsert.setActionType(ActionButton.Action.LINK);
            btnInsert.setTooltip(getInsertButtonText(IMPORT_BULK_DATA_TEXT));
            btnInsert.setIconCls("plus");
            return btnInsert;
        }
        return null;
    }

    protected String getInsertButtonText(String btnTxt)
    {
        return StringUtils.capitalize(btnTxt.toLowerCase());
    }

    @Nullable
    protected ActionButton createPrintButton()
    {
        ActionButton btnPrint = actionButton("Print", QueryAction.printRows);
        if (null == btnPrint)
            return null;
        btnPrint.setIconCls("print");
        btnPrint.setTarget("_blank");
        return btnPrint;
    }

    /**
     * Make all links rendered in columns target the specified browser window/tab
     */
    public void setLinkTarget(String linkTarget)
    {
        _linkTarget = linkTarget;
    }

    public abstract static class ExportOptionsBean
    {
        private final String _dataRegionName;
        private final String _exportRegionName;
        private final String _selectionKey;
        private final ColumnHeaderType _headerType;
        private final boolean _includeSignButton;
        private final String _email;

        protected ExportOptionsBean(String dataRegionName, String exportRegionName, @Nullable String selectionKey,
                                    ColumnHeaderType headerType, boolean includeSignButton, @Nullable String email)
        {
            _dataRegionName = dataRegionName;
            _exportRegionName = exportRegionName;
            _selectionKey = selectionKey;
            _headerType = headerType;
            _includeSignButton = includeSignButton;
            _email = email;
        }

        public String getDataRegionName()
        {
            return _dataRegionName;
        }

        public String getExportRegionName()
        {
            return _exportRegionName;
        }

        @Nullable
        public String getSelectionKey()
        {
            return _selectionKey;
        }

        /** @return false if the region won't support row selectors, usually because it doesn't have a primary key */
        public boolean isSelectable()
        {
            return _selectionKey != null;
        }

        public boolean hasSelected(ViewContext context)
        {
            if (!isSelectable())
            {
                return false;
            }
            Set<String> selected = DataRegionSelection.getSelected(context, _selectionKey, false);
            return !selected.isEmpty();
        }

        public ColumnHeaderType getHeaderType()
        {
            return _headerType;
        }

        public boolean isIncludeSignButton()
        {
            return _includeSignButton;
        }

        public String getEmail()
        {
            return _email;
        }
    }

    public static class ExcelExportOptionsBean extends ExportOptionsBean
    {
        private final ActionURL _xlsURL;
        private final ActionURL _xlsxURL;
        private final ActionURL _iqyURL;
        private final ActionURL _signXlsURL;
        private final ActionURL _signXlsxURL;

        public ExcelExportOptionsBean(
                String dataRegionName, String exportRegionName, @Nullable String selectionKey, ColumnHeaderType headerType,
                ActionURL xlsURL, ActionURL xlsxURL, ActionURL iqyURL, ActionURL signXlsURL, ActionURL signXlsxURL, @Nullable String email)
        {
            super(dataRegionName, exportRegionName, selectionKey, headerType, (null != signXlsURL && null != signXlsxURL), email);
            _xlsURL = xlsURL;
            _xlsxURL = xlsxURL;
            _iqyURL = iqyURL;
            _signXlsURL = null != signXlsURL ? signXlsURL : new ActionURL();
            _signXlsxURL = null != signXlsxURL ? signXlsxURL : new ActionURL();
        }

        @NotNull
        public ActionURL getXlsxURL()
        {
            return _xlsxURL;
        }

        public ActionURL getIqyURL()
        {
            return _iqyURL;
        }

        @NotNull
        public ActionURL getXlsURL()
        {
            return _xlsURL;
        }

        @NotNull
        public ActionURL getSignXlsURL()
        {
            return _signXlsURL;
        }

        @NotNull
        public ActionURL getSignXlsxURL()
        {
            return _signXlsxURL;
        }
    }

    public static class TextExportOptionsBean extends ExportOptionsBean
    {
        private final ActionURL _tsvURL;
        private final ActionURL _signTsvURL;

        public TextExportOptionsBean(
                String dataRegionName, String exportRegionName, @Nullable String selectionKey, ColumnHeaderType headerType,
                ActionURL tsvURL, ActionURL signTsvURL, @Nullable String email)
        {
            super(dataRegionName, exportRegionName, selectionKey, headerType, (null != signTsvURL), email);
            _tsvURL = tsvURL;
            _signTsvURL = null != signTsvURL ? signTsvURL : new ActionURL();
        }

        @NotNull
        public ActionURL getTsvURL()
        {
            return _tsvURL;
        }

        @NotNull
        public ActionURL getSignTsvURL()
        {
            return _signTsvURL;
        }
    }

    @NotNull
    public PanelButton createExportButton(@Nullable List<String> recordSelectorColumns)
    {
        String buttonText = "Export";
        ActionURL signRowsXlsURL = null;
        ActionURL signRowsXlsxURL = null;
        ActionURL signRowsTsvURL = null;
        ComplianceService complianceService = ComplianceService.get();
        if (complianceService.hasElecSignPermission(getContainer(), getUser()) && !getUser().isImpersonated())
        {
            // We build a URL using Query's mechanism because it does a lot of work to get the properties right;
            // Then build our URL to the ComplianceController using those properties. If any fail, just bail on creating button.
            signRowsXlsURL = complianceService.urlFor(getContainer(), QueryAction.signRowsExcel, urlFor(QueryAction.signRowsExcel));
            signRowsXlsxURL = complianceService.urlFor(getContainer(), QueryAction.signRowsXLSX, urlFor(QueryAction.signRowsXLSX));
            signRowsTsvURL = complianceService.urlFor(getContainer(), QueryAction.signRowsTsv, urlFor(QueryAction.signRowsTsv));
            if (null != signRowsXlsURL && null != signRowsXlsxURL && null != signRowsTsvURL)
                buttonText += " / Sign Data";
        }

        PanelButton button = new PanelButton("export", buttonText, getDataRegionName());
        button.setActionName("export");     // #32594: API can set a buttonConfig including "export"; since the caption may differ, add action so BuiltinButtonConfig can figure it out
        ActionURL xlsURL = urlFor(QueryAction.exportRowsExcel);
        ActionURL xlsxURL = urlFor(QueryAction.exportRowsXLSX);
        ActionURL tsvURL = urlFor(QueryAction.exportRowsTsv);

        button.setIconCls("download");
        button.setTabAlignTop(true);
        boolean hasRecordSelectors = (recordSelectorColumns != null && !recordSelectorColumns.isEmpty()) ||
                                     (getTable() != null && !getTable().getPkColumns().isEmpty());

        if (xlsURL != null && xlsxURL != null)
        {
            ExcelExportOptionsBean excelBean = new ExcelExportOptionsBean(
                    getDataRegionName(),
                    getExportRegionName(),
                    hasRecordSelectors ? getSettings().getSelectionKey() : null,
                    getColumnHeaderType(),
                    xlsURL,
                    xlsxURL,
                    _allowExportExternalQuery ? urlFor(QueryAction.excelWebQueryDefinition) : null,
                    signRowsXlsURL,
                    signRowsXlsxURL,
                    getUser().getEmail()
            );
            button.addSubPanel("Excel", new JspView<>("/org/labkey/api/query/excelExportOptions.jsp", excelBean));
        }

        if (tsvURL != null)
        {
            TextExportOptionsBean textBean = new TextExportOptionsBean(
                    getDataRegionName(),
                    getExportRegionName(),
                    hasRecordSelectors ? getSettings().getSelectionKey() : null,
                    getColumnHeaderType(),
                    tsvURL,
                    signRowsTsvURL,
                    getUser().getEmail()
            );
            button.addSubPanel("Text", new JspView<>("/org/labkey/api/query/textExportOptions.jsp", textBean));
        }

        if (_allowExportExternalQuery)
        {
            addExportScriptItems(button);
            addExportRStudio(button, hasRecordSelectors ? getSettings().getSelectionKey() : null);
        }

        return button;
    }


    public void addExportRStudio(PanelButton exportButton, String selectionKey)
    {
        RStudioService rss = RStudioService.get();
        if (null == rss || null == rss.getRStudioLink(getUser(), getContainer()))
            return;
        if (null == getExportScriptFactory("r"))
            return;
        ActionURL exportUrl = urlFor(QueryAction.exportScript);
        if (null == exportUrl)
            return;
        exportUrl.replaceParameter("scriptType","r");
        TextExportOptionsBean textBean = new TextExportOptionsBean(getDataRegionName(), getExportRegionName(), selectionKey,
                getColumnHeaderType(), exportUrl, null, null);
        HttpView<?> exportView = rss.getExportToRStudioView(textBean);
        if (exportView == null)
            return;
        exportButton.addSubPanel("RStudio", exportView);
        _hasExportRStudioPanel = true;
    }


    public void addExportScriptItems(PanelButton button)
    {
        if (!_exportScriptFactories.isEmpty())
        {
            Map<String, ActionURL> options = new LinkedHashMap<>();

            for (ExportScriptFactory factory : _exportScriptFactories.values())
            {
                ActionURL url = urlFor(QueryAction.exportScript);
                if (null != url)
                {
                    url.addParameter("scriptType", factory.getScriptType());
                    options.put(factory.getMenuText(), url);
                }
            }

            if (!options.isEmpty())
                button.addSubPanel("Script", new JspView<>("/org/labkey/api/query/scriptExportOptions.jsp", options));
        }
    }

    public ReportService.ItemFilter getViewItemFilter()
    {
        return _itemFilter;
    }

    public void setViewItemFilter(ReportService.ItemFilter filter)
    {
        if (filter != null)
            _itemFilter = filter;
    }

    public MenuButton createViewButton(ReportService.ItemFilter filter)
    {
        setViewItemFilter(filter);
        String current = null;

        // if we are not rendering a report or not showing reports, we use the current view name to set the menu item
        // selection, an empty string denotes the default view, a customized default view will have a null name.
        if (_report == null || !_showReports)
            current = (_customView != null) ? Objects.toString(_customView.getName(), "") : "";

        URLHelper target = urlChangeView();
        MenuButton button = new MenuButton("Grid Views");
        button.setTooltip("Grid views");
        button.setIconCls("table");
        NavTree menu = button.getNavTree();

        if (getSettings().isAllowCustomizeView())
            addCustomizeViewItems(button);

        if (!getQueryDef().isTemporary())
        {
            button.addSeparator();
            addGridViews(button, target, current);
            button.addSeparator();
            addManageViewItems(button, PageFlowUtil.map(
                    "schemaName", getSchema().getSchemaName(),
                    "queryName", getSettings().getQueryName()));
            addFilterItems(button);
        }

        return button;
    }

    protected MenuButton createReportButton()
    {
        MenuButton button = new MenuButton("Reports");
        NavTree menu = button.getNavTree();

        if (!getQueryDef().isTemporary() && _report == null)
        {
            List<ReportService.DesignerInfo> reportDesigners = new ArrayList<>();
            getSettings().setSchemaName(getSchema().getSchemaName());

            for (ReportService.UIProvider provider : ReportService.get().getUIProviders())
            {
                for (ReportService.DesignerInfo designerInfo : provider.getDesignerInfo(getViewContext(), getSettings()))
                {
                    if (designerInfo.getType() != ReportService.DesignerType.VISUALIZATION)
                        reportDesigners.add(designerInfo);
                }
            }

            reportDesigners.sort(Comparator.comparing(ReportService.DesignerInfo::getLabel));

            ReportService.ItemFilter viewItemFilter = getItemFilter();

            for (ReportService.DesignerInfo designer : reportDesigners)
            {
                if (viewItemFilter.accept(designer.getReportType(), designer.getLabel()))
                {
                    NavTree item = new NavTree("Create " + designer.getLabel(), designer.getDesignerURL());
                    item.setImageSrc(designer.getIconURL());
                    item.setImageCls(designer.getIconCls());

                    menu.addChild(item);
                }
            }
        }

        // existing reports
        if (!getQueryDef().isTemporary())
        {
            addReportViews(button);
        }

        return button;
    }

    private MenuButton createChartButton()
    {
        MenuButton button = new MenuButton("Charts");
        button.setIconCls("area-chart");

        if (!getQueryDef().isTemporary() && _report == null)
        {
            List<ReportService.DesignerInfo> reportDesigners = new ArrayList<>();
            getSettings().setSchemaName(getSchema().getSchemaName());

            for (ReportService.UIProvider provider : ReportService.get().getUIProviders())
            {
                for (ReportService.DesignerInfo designerInfo : provider.getDesignerInfo(getViewContext(), getSettings()))
                {
                    if (designerInfo.getType() == ReportService.DesignerType.VISUALIZATION)
                        reportDesigners.add(designerInfo);
                }
            }

            reportDesigners.sort(Comparator.comparing(ReportService.DesignerInfo::getLabel));

            for (ReportService.DesignerInfo designer : reportDesigners)
            {
                NavTree item = new NavTree("Create " + designer.getLabel(), designer.getDesignerURL());
                item.setImageSrc(designer.getIconURL());
                item.setImageCls(designer.getIconCls());
                button.addMenuItem(item);
            }
        }

        if (!getQueryDef().isTemporary())
        {
            addChartViews(button);
        }

        return button;
    }

    protected void populateChartsReports(ButtonBar bar)
    {
        if (isShowReports())
        {
            MenuButton reportButton = createReportButton();
            MenuButton chartButton = createChartButton();
            NavTree uiProviderLinks = createUIProviderLinks();

            if (reportButton.getNavTree().hasChildren())
            {
                chartButton.setTooltip("Charts / Reports");
                NavTree chartMenu = chartButton.getNavTree();
                chartMenu.addSeparator();
                for (NavTree child : reportButton.getNavTree().getChildren())
                    chartButton.addMenuItem(child);
            }
            if (uiProviderLinks != null && uiProviderLinks.hasChildren())
            {
                chartButton.addSeparator();
                for (NavTree child : uiProviderLinks.getChildren())
                    chartButton.addMenuItem(child);
            }

            if (chartButton.getNavTree().hasChildren())
                bar.add(chartButton);
        }
    }

    private NavTree createUIProviderLinks()
    {
        NavTree menu = null;
        List<ReportService.UIProvider> uiProviders = ReportService.get().getUIProviders();
        Map<String, List<NavTree>> uiProviderAddedViews = new TreeMap<>();

        for (ReportService.UIProvider provider : uiProviders)
        {
            for (Pair<NavTree, String> additionalItem : provider.getAdditionalChartingMenuItems(getViewContext(), getSettings()))
            {
                if (!uiProviderAddedViews.containsKey(additionalItem.second))
                    uiProviderAddedViews.put(additionalItem.second, new ArrayList<>());
                uiProviderAddedViews.get(additionalItem.second).add(additionalItem.first);
            }
        }

        if (!uiProviderAddedViews.isEmpty())
        {
            menu = new NavTree();
            for (Map.Entry<String, List<NavTree>> entry : uiProviderAddedViews.entrySet())
            {
                List<NavTree> navItems = entry.getValue();
                navItems.sort(Comparator.comparing(NavTree::getText));
                for (NavTree item : navItems)
                    menu.addChild(item);
            }
        }

        return menu;
    }

    public ReportService.ItemFilter getItemFilter()
    {
        QueryDefinition def = QueryService.get().getQueryDef(getUser(), getContainer(), getSchema().getSchemaName(), getSettings().getQueryName());
        if (def == null)
            def = QueryService.get().createQueryDefForTable(getSchema(), getSettings().getQueryName());

        return new WrappedItemFilter(_itemFilter, def);
    }

    private static class WrappedItemFilter implements ReportService.ItemFilter
    {
        private final ReportService.ItemFilter _filter;
        private final Map<String, ViewOptions.ViewFilterItem> _filterItemMap = new HashMap<>();


        public WrappedItemFilter(ReportService.ItemFilter filter, QueryDefinition def)
        {
            _filter = filter;

            if (def != null)
            {
                for (ViewOptions.ViewFilterItem item : def.getViewOptions().getViewFilterItems())
                    _filterItemMap.put(item.getViewType(), item);
            }
        }

        @Override
        public boolean accept(String type, String label)
        {
            if (_filter.accept(type, label))
            {
                if (_filterItemMap.containsKey(type))
                    return _filterItemMap.get(type).isEnabled();
                else
                    return true;
            }

            if (_filterItemMap.containsKey(type))
                return _filterItemMap.get(type).isEnabled();

            return false;
        }
    }

    protected void addFilterItems(MenuButton button)
    {
        if (_customView != null && _customView.hasFilterOrSort())
        {
            URLHelper url = getSettings().getReturnUrlHelper(getSettings().getSortFilterURL());
            url = url.clone();
            NavTree item;
            String label = "Apply Grid Filter";
            if (ignoreUserFilter())
            {
                url.deleteParameter(param(QueryParam.ignoreFilter));
                item = new NavTree(label, url);
            }
            else
            {
                url.replaceParameter(param(QueryParam.ignoreFilter), "1");
                item = new NavTree(label, url);
                item.setSelected(true);
            }
            item.setScript(DataRegion.getJavaScriptObjectReference(getDataRegionName()) + ".clearSelected({quiet: true});");
            button.addMenuItem(item);
        }

        TableInfo t = getTable();
        if (t instanceof UnionTable ut)
        {
            t = ut.getComponentTable();   // check against a component table
        }
        if (null != t && t.supportsContainerFilter() && !getAllowableContainerFilterTypes().isEmpty())
        {
            NavTree containerFilterItem = new NavTree("Folder Filter");
            button.addMenuItem(containerFilterItem);

            ContainerFilter selectedFilter = getContainerFilter();
            ContainerFilter.Type selectedFilterType = null != selectedFilter ? selectedFilter.getType() : ContainerFilter.Type.Current;

            for (ContainerFilter.Type filterType : getAllowableContainerFilterTypes())
            {
                URLHelper url = getSettings().getReturnUrlHelper(getSettings().getSortFilterURL());
                url = url.clone();
                String propName = getDataRegionName() + DataRegion.CONTAINER_FILTER_NAME;
                url.replaceParameter(propName, filterType.name());
                NavTree filterItem = new NavTree(filterType.toString(), url);

                if (selectedFilterType == filterType)
                {
                    filterItem.setSelected(true);
                }
                filterItem.setNoFollow(true);
                containerFilterItem.addChild(filterItem);
            }
        }
    }

    protected String getChangeViewScript(String viewName)
    {
        return DataRegion.getJavaScriptObjectReference(getDataRegionName()) + ".changeView({type:'view', viewName:" + PageFlowUtil.jsString(viewName) + "});";
    }

    protected String getChangeReportScript(String reportId)
    {
        return DataRegion.getJavaScriptObjectReference(getDataRegionName()) + ".changeView({type:'report', reportId:" + PageFlowUtil.jsString(reportId) + "});";
    }

    protected void addGridViews(MenuButton menu, URLHelper target, String currentView)
    {
        List<CustomView> views = new ArrayList<>(getQueryDef().getCustomViews(getViewContext().getUser(), getViewContext().getRequest(), false, false).values());
        List<NavTree> viewItems = new ArrayList<>();

        // default grid view stays at the top level. The default will have a getName == null
        boolean hasDefault = false;
        for (CustomView view : views)
        {
            if (view.getName() == null)
            {
                hasDefault = true;
                break;
            }
        }

        // To make generating menu items easier, create a default custom view if it doesn't exist yet.
        if (!hasDefault)
        {
            // don't pass getUser() as owner, we want the default view to appear as "public"
            CustomView defaultView = getQueryDef().createCustomView();
            views.addFirst(defaultView);
        }

        // sort the grid view alphabetically, with default first (null name), then private views over public ones
        views.sort((o1, o2) ->
        {
            if (o1.getName() == null) return -1;
            if (o2.getName() == null) return 1;
            if (!o1.isShared() && o2.isShared()) return -1;
            if (o1.isShared() && !o2.isShared()) return 1;

            return o1.getName().compareToIgnoreCase(o2.getName());
        });

        for (CustomView view : views)
        {
            if (view.isHidden())
                continue;

            NavTree item;
            String name = view.getName();
            if (name == null)
            {
                String label = Objects.toString(view.getLabel(), "Default");

                item = new NavTree(label, (ActionURL) null);
                item.setScript(getChangeViewScript(""));
                if ("".equals(currentView))
                    item.setStrong(true);
            }
            else
            {
                String label = view.getLabel();

                item = new NavTree(label, (ActionURL) null);
                item.setScript(getChangeViewScript(name));
                if (name.equals(currentView))
                    item.setStrong(true);
            }

            StringBuilder description = new StringBuilder();
            if (view.isSession())
            {
                item.setEmphasis(true);
                description.append("Unsaved ");
            }
            if (view.isShared())
                description.append("Shared ");
            else
                description.append("Private ");

            if (view.getContainer() != null && !view.getContainer().equals(getContainer()))
                description.append("Inherited from '").append(PageFlowUtil.filter(view.getContainer().getPath())).append("'");

            if (!description.isEmpty())
                item.setDescription(description.toString());

            try
            {
                URLHelper iconUrl;
                if (null != view.getCustomIconUrl())
                    iconUrl = new URLHelper(view.getCustomIconUrl());
                else
                    iconUrl = new URLHelper(view.isShared() ? "/reports/grid.gif" : "/reports/icon_private_view.png");
                iconUrl.setContextPath(AppProps.getInstance().getParsedContextPath());
                item.setImageSrc(iconUrl);

                if (null != view.getCustomIconCls())
                    item.setImageCls(view.getCustomIconCls());
            }
            catch (URISyntaxException e)
            {
                _log.error("Invalid custom view icon url", e);
            }

            viewItems.add(item);
            menu.addMenuItem(item);
        }

        // enable menu filtering for the module list if > 10 items
        if (viewItems.size() > 10)
        {
            String menuFilterItemCls = PopupMenuView.getMenuFilterItemCls(menu.getNavTree());
            for (NavTree item : viewItems)
                item.setMenuFilterItemCls(menuFilterItemCls);
        }

    }

    protected void addReportViews(MenuButton menu)
    {
        List<Report> allReports = new ArrayList<>();
        // Ask the schema for the report keys so that we get legacy ones for backwards compatibility too
        for (String reportKey : getSchema().getReportKeys(getSettings().getQueryName()))
        {
            allReports.addAll(ReportUtil.getReportsIncludingInherited(getContainer(), getUser(), reportKey));
        }
        Map<String, List<Report>> views = new TreeMap<>();
        ReportService.ItemFilter viewItemFilter = getItemFilter();

        for (Report report : allReports)
        {
            // Filter out reports that don't match what this view is supposed to show. This can prevent
            // reports that were created on the same schema and table/query from a different view from showing up on a
            // view that's doing magic to add additional filters, for example.
            if (viewItemFilter.accept(report.getType(), null)
                    && !report.getType().equals(ReportService.TIME_CHART_REPORT_TYPE)
                    && !report.getType().equals(ReportService.GENERIC_CHART_REPORT_TYPE))
            {
                if (canViewReport(getUser(), getContainer(), report) && !report.getDescriptor().isHidden())
                {
                    if (!views.containsKey(report.getType()))
                        views.put(report.getType(), new ArrayList<>());

                    views.get(report.getType()).add(report);
                }
            }
        }

        if (!views.isEmpty())
            menu.addSeparator();

        for (Map.Entry<String, List<Report>> entry : views.entrySet())
        {
            List<Report> reports = entry.getValue();

            // sort the list of reports within each type grouping
            reports.sort((o1, o2) ->
            {
                String n1 = Objects.toString(o1.getDescriptor().getReportName(), "");
                String n2 = Objects.toString(o2.getDescriptor().getReportName(), "");

                return n1.compareToIgnoreCase(n2);
            });

            for (Report report : reports)
            {
                String reportId = report.getDescriptor().getReportId().toString();
                NavTree item = new NavTree(report.getDescriptor().getReportName(), (ActionURL) null);
                if (report.getDescriptor().getReportId().equals(getSettings().getReportId()))
                    item.setStrong(true);
                item.setImageSrc(ReportUtil.getIconUrl(getContainer(), report));
                item.setScript(getChangeReportScript(reportId));
                menu.addMenuItem(item);
            }
        }
    }

    protected void addChartViews(MenuButton menu)
    {
        List<Report> reports = new ArrayList<>();
        // Ask the schema for the report keys so that we get legacy ones for backwards compatibility too
        for (String reportKey : getSchema().getReportKeys(getSettings().getQueryName()))
        {
            reports.addAll(ReportUtil.getReportsIncludingInherited(getContainer(), getUser(), reportKey));
        }
        Map<String, List<Report>> views = new TreeMap<>();
        ReportService.ItemFilter viewItemFilter = getItemFilter();

        for (Report report : reports)
        {
            // Filter out reports that don't match what this view is supposed to show. This can prevent
            // reports that were created on the same schema and table/query from a different view from showing up on a
            // view that's doing magic to add additional filters, for example.
            if (viewItemFilter.accept(report.getType(), null) &&
                    (report.getType().equals(ReportService.TIME_CHART_REPORT_TYPE) || report.getType().equals(ReportService.GENERIC_CHART_REPORT_TYPE)))
            {
                if (canViewReport(getUser(), getContainer(), report))
                {
                    if (!views.containsKey(report.getType()))
                        views.put(report.getType(), new ArrayList<>());

                    views.get(report.getType()).add(report);
                }
            }
        }

        if (!views.isEmpty())
            menu.addSeparator();

        for (Map.Entry<String, List<Report>> entry : views.entrySet())
        {
            List<Report> charts = entry.getValue();

            charts.sort((o1, o2) ->
            {
                String n1 = Objects.toString(o1.getDescriptor().getReportName(), "");
                String n2 = Objects.toString(o2.getDescriptor().getReportName(), "");

                return n1.compareToIgnoreCase(n2);
            });

            for (Report chart : charts)
            {
                String chartId = chart.getDescriptor().getReportId().toString();
                NavTree item = new NavTree(chart.getDescriptor().getReportName(), (ActionURL) null);
                item.setImageSrc(ReportUtil.getIconUrl(getContainer(), chart));
                item.setImageCls(ReportUtil.getIconCls(chart));
                item.setScript(getChangeReportScript(chartId));

                if (chart.getDescriptor().getReportId().equals(getSettings().getReportId()))
                    item.setStrong(true);

                menu.addMenuItem(item);
            }
        }
    }

    protected boolean canViewReport(User user, Container c, Report report)
    {
        return true;
    }

    public void addCustomizeViewItems(MenuButton button)
    {
        if (_report == null)
        {
            ActionURL urlTableInfo = getSchema().urlFor(QueryAction.tableInfo);
            urlTableInfo.addParameter(QueryParam.queryName.toString(), getQueryDef().getName());

            NavTree customizeView = new NavTree("Customize Grid");
            customizeView.setScript(DataRegion.getJavaScriptObjectReference(getDataRegionName()) + ".toggleShowCustomizeView();");
            customizeView.setImageCls("fa fa-pencil");
            button.addMenuItem(customizeView);
        }

        if (isAdmin() && QueryService.get().isQuerySnapshot(getContainer(), getSchema().getSchemaName(), getSettings().getQueryName()))
        {
            QuerySnapshotService.Provider provider = QuerySnapshotService.get(getSchema().getSchemaName());
            if (provider != null)
            {
                NavTree item = button.addMenuItem("Edit Snapshot", provider.getEditSnapshotURL(getSettings(), getViewContext()));
            }
        }
    }

    public void addManageViewItems(MenuButton button, Map<String, String> params)
    {
        ActionURL url = PageFlowUtil.urlProvider(ReportUrls.class).urlManageViews(getContainer());
        for (Map.Entry<String, String> entry : params.entrySet())
            url.addParameter(entry.getKey(), entry.getValue());

        NavTree item = button.addMenuItem("Manage Views", url);
        item.setImageCls("fa fa-cog");
    }

    public String getDataRegionName()
    {
        return getSettings().getDataRegionName();
    }

    private String getExportRegionName()
    {
        return _useQueryViewActionExportURLs ? getDataRegionName() : DATAREGIONNAME_DEFAULT;
    }

    private String _baseId = null;

    /**
     * Use this html encoded dataRegionName as the base id for menus and attribute values that need to be rendered into the DOM.
     */
    protected String getBaseMenuId()
    {
        if (_baseId == null)
            _baseId = PageFlowUtil.filter(getDataRegionName());
        return _baseId;
    }

    protected String h(Object o)
    {
        return PageFlowUtil.filter(o);
    }

    /**
     * this is the choke point for rendering reports and views, if this method is overridden you need to call
     * super in order to have report/view rendering to work properly.
     */
    @Override
    protected void renderView(Object model, HttpServletRequest request, HttpServletResponse response) throws Exception
    {
        if (isReportView(getViewContext()))
            renderReportView(request, response);
        else
            renderDataRegion(HtmlWriter.of(response));
    }

    private void renderReportView(HttpServletRequest request, HttpServletResponse response) throws IOException
    {
        if (_report != null)
        {
            try
            {
                ReportDataRegion dr = new ReportDataRegion(getSettings(), getViewContext(), _report);
                RenderContext ctx = new RenderContext(getViewContext());

                if (!isPrintView())
                {
                    // not sure why this is necessary (adding the reportId to the context)
                    ctx.put("reportId", _report.getDescriptor().getReportId());

                    ButtonBar bar = new ButtonBar();
                    populateReportButtonBar(bar);
                    dr.setButtonBar(bar);
                }
                dr.render(ctx, request, response);
            }
            catch (Exception e)
            {
                renderErrors(HtmlWriter.of(response), "Error rendering report :  " + _report.getDescriptor().getReportName(), Collections.singletonList(e));
            }
        }
    }

    protected SqlDialect getSqlDialect()
    {
        return getSchema().getDbSchema().getSqlDialect();
    }

    protected DataRegion createDataRegion()
    {
        DataRegion rgn = new DataRegion();
        configureDataRegion(rgn);
        return rgn;
    }

    protected void configureDataRegion(DataRegion rgn)
    {
        rgn.setDisplayColumns(getDisplayColumns());
        rgn.setSettings(getSettings());
        rgn.setShowRecordSelectors(showRecordSelectors());
        rgn.setSelectAllURL(urlFor(QueryAction.selectAll));

        rgn.setShadeAlternatingRows(isShadeAlternatingRows());
        rgn.setShowFilterDescription(isShowFilterDescription());
        rgn.setShowBorders(isShowBorders());
        rgn.setShowSurroundingBorder(isShowSurroundingBorder());
        rgn.setShowPagination(isShowPagination());
        rgn.setShowPaginationCount(isShowPaginationCount());
        rgn.setShowPaginationCountAsync(isShowPaginationCountAsync());

        if (_messageSupplier != null)
            rgn.addMessageSupplier(_messageSupplier);

        if (_customView != null && _customView.getErrors() != null)
        {
            rgn.addMessageSupplier(dataRegion -> _customView.getErrors().stream()
                .map(e -> new DataRegion.Message(e, DataRegion.MessageType.ERROR, DataRegion.MessagePart.view))
                .collect(Collectors.toList()));
        }

        TableInfo table = getTable();
        if (table instanceof FilteredTable<?> ft && ft.hasRulesOmittedColumns())
        {
            rgn.addMessageSupplier(x -> List.of(new DataRegion.Message("PHI protected columns have been omitted", DataRegion.MessageType.WARNING, DataRegion.MessagePart.header)));
        }

        // Allow region to specify header lock, optionally override
        if (rgn.getAllowHeaderLock())
            rgn.setAllowHeaderLock(getSettings().getAllowHeaderLock());

        rgn.setTable(table);

        if (isShowConfiguredButtons())
        {
            // We first apply the button bar config from the table:
            ButtonBarConfig tableBarConfig = table == null ? null : table.getButtonBarConfig();
            if (tableBarConfig != null)
                rgn.addButtonBarConfig(tableBarConfig);
            // Then any overriding button bar config (from javascript) is applied:
            if (_buttonBarConfig != null)
                rgn.addButtonBarConfig(_buttonBarConfig);
        }

        if (table != null && table.getAggregateRowConfig() != null)
        {
            rgn.setAggregateRowConfig(table.getAggregateRowConfig());
        }
    }

    public void setButtonBarPosition(DataRegion.ButtonBarPosition buttonBarPosition)
    {
        _buttonBarPosition = buttonBarPosition;
    }

    public void setButtonBarConfig(ButtonBarConfig buttonBarConfig)
    {
        _buttonBarConfig = buttonBarConfig;
    }

    public ButtonBarConfig getButtonBarConfig()
    {
        return _buttonBarConfig;
    }

    private boolean isReportView(ViewContext viewContext)
    {
        _report = getSettings().getReportView(viewContext);

        return _report != null && StringUtils.trimToNull(getSettings().getViewName()) == null;
    }

    public DataView createDataView()
    {
        DataRegion rgn = createDataRegion();

        //if explicit set of fieldkeys has been set
        //add those specifically to the region
        if (null != getSettings().getFieldKeys())
        {
            TableInfo table = getTable();
            if (table != null)
            {
                rgn.clearColumns();
                List<FieldKey> keys = getSettings().getFieldKeys();
                FieldKey starKey = FieldKey.fromParts("*");

                // include details and update columns if they've been requested
                addDetailsAndUpdateColumns(rgn.getDisplayColumns(), table);

                //special-case: if one of the keys is *, add all columns from the
                //TableInfo and remove the * so that Query doesn't choke on it
                if (keys.contains(starKey))
                {
                    keys.remove(starKey);
                    List<FieldKey> allKeys = new ArrayList<>(table.getColumns().stream().map(ColumnInfo::getFieldKey).toList());
                    allKeys.addAll(keys);
                    keys = allKeys;
                    // Since the client requested all columns, don't filter which ones get sent back
                    getSettings().setFieldKeys(null);
                }

                if (!keys.isEmpty())
                    getFieldKeyDisplayColumns(table, keys).forEach(rgn::addDisplayColumn);
            }
        }
        else if (null != getSettings().getExtraFieldKeys())
        {
            TableInfo table = getTable();
            if (table != null)
            {
                List<FieldKey> keys = getSettings().getExtraFieldKeys();
                if (!keys.isEmpty())
                    getFieldKeyDisplayColumns(table, keys).forEach(rgn::addDisplayColumn);
            }
        }

        GridView ret = new GridView(rgn, _errors);
        setupDataView(ret);
        return ret;
    }

    /** Display columns for explicitly requested field keys, carrying over the custom view's column properties (e.g., title). */
    private List<DisplayColumn> getFieldKeyDisplayColumns(TableInfo table, List<FieldKey> keys)
    {
        Map<FieldKey, Map<CustomView.ColumnProperty, String>> viewProps = new HashMap<>();
        if (_customView != null)
            _customView.getColumnProperties().forEach(e -> viewProps.put(e.getKey(), e.getValue()));

        Map<FieldKey, Map<CustomView.ColumnProperty, String>> fields = new LinkedHashMap<>();
        for (FieldKey key : keys)
            fields.putIfAbsent(key, viewProps.getOrDefault(key, Collections.emptyMap()));

        return QueryService.get().getDisplayColumns(table, fields.entrySet());
    }

    protected void setupDataView(DataView ret)
    {
        DataRegion rgn = ret.getDataRegion();
        ret.setFrame(WebPartView.FrameType.NONE);
        rgn.setAllowAsync(true);
        ButtonBar bb = new ButtonBar();
        if (!(isApiResponseView() || isPrintView() || isExportView()))
        {
            populateButtonBar(ret, bb);

            // TODO: Until the "More" menu is dynamically populated the "Print" button has been moved back to the bar.
            // Print button is rendered separately to respect ordering -- we want it rendering after all custom buttons
            // added by overrides of populateButtonBar().
            // bar.add(populateMoreMenu());
            if (showExportButtons())
                bb.add(createPrintButton());
        }
        rgn.setButtonBar(bb);

        rgn.setButtonBarPosition(isApiResponseView() || isPrintView() ? DataRegion.ButtonBarPosition.NONE : _buttonBarPosition);

        if (getSettings() != null && getSettings().getShowRows() == ShowRows.ALL)
        {
            // Don't cache if the ResultSet is likely to be very large
            ret.getRenderContext().setCache(false);
        }

        ActionURL customViewUrl = null;
        if (_customView != null && _customView.hasFilterOrSort() && !ignoreViewFilter())
        {
            customViewUrl = new ActionURL();
            _customView.applyFilterAndSortToURL(customViewUrl, getDataRegionName());
        }

            // Apply base sorts and filters from custom view and from QuerySettings.
        if (!ignoreUserFilter())
        {
            SimpleFilter filter;
            if (ret.getRenderContext().getBaseFilter() instanceof SimpleFilter)
            {
                filter = (SimpleFilter) ret.getRenderContext().getBaseFilter();
            }
            else
            {
                filter = new SimpleFilter(ret.getRenderContext().getBaseFilter());
            }
            Sort sort = ret.getRenderContext().getBaseSort();
            if (sort == null)
            {
                sort = new Sort();
            }

            // We need to set the base sort/filter _before_ adding the customView sort/filter.
            // If the user has set a sort on their custom view, we want their sort to take precedence.
            filter.addAllClauses(getSettings().getBaseFilter());
            sort.insertSort(getSettings().getBaseSort());

            if (customViewUrl != null)
            {
                try
                {
                    filter.addUrlFilters(customViewUrl, getDataRegionName());
                }
                catch (ConversionException e)
                {
                    _errors.reject(ERROR_MSG, "Invalid grid view filter: " + e.getMessage());
                }
                sort.addURLSort(customViewUrl, getDataRegionName());
            }

            ret.getRenderContext().setBaseFilter(filter);
            ret.getRenderContext().setBaseSort(sort);
        }

        // Apply analytics providers from custom view and query settings
        List<AnalyticsProviderItem> analyticsProviders = new LinkedList<>();
        if (ret.getRenderContext().getBaseAnalyticsProviders() != null)
            analyticsProviders.addAll(ret.getRenderContext().getBaseAnalyticsProviders());
        if (getSettings().getAnalyticsProviders() != null)
            analyticsProviders.addAll(getSettings().getAnalyticsProviders());
        if (customViewUrl != null)
            analyticsProviders.addAll(AnalyticsProviderItem.fromURL(customViewUrl, getDataRegionName()));
        ret.getRenderContext().setBaseAnalyticsProviders(analyticsProviders);

        // XXX: Move to QuerySettings?
        if (_customView != null)
            ret.getRenderContext().setView(_customView);

        // TODO: Don't set available container filters in render context
        // 11082: Need to push list of available container filters to DataRegion.js
        ret.getRenderContext().put("allowableContainerFilterTypes", getAllowableContainerFilterTypes());
    }


    protected void renderDataRegion(HtmlWriter out) throws Exception
    {
        // make sure table has been instantiated
        getTable();
        List<QueryException> errors = getParseErrors();
        if (errors.isEmpty())
        {
            include(createDataView(), out.unwrap());
        }
        else
        {
            renderErrors(out, "Query '" + getQueryDef().getName() + "' has errors", errors);
        }
    }


    protected ColumnHeaderType getColumnHeaderType()
    {
        return ColumnHeaderType.Caption;
    }

    public TSVGridWriter getTsvWriter() throws IOException
    {
        return getTsvWriter(getColumnHeaderType());
    }

    protected TSVGridWriter getTsvWriter(ColumnHeaderType headerType) throws IOException
    {
        return getTsvWriter(headerType, Collections.emptyMap());
    }

    protected TSVGridWriter getTsvWriter(ColumnHeaderType headerType, @NotNull Map<String, String> renameColumnMap)
    {
        _exportView = true;
        DataView view = createDataView();
        DataRegion rgn = view.getDataRegion();
        rgn.setAllowAsync(false);
        rgn.setShowPagination(false);
        rgn.prepareDisplayColumns(getContainer());
        RenderContext rc = view.getRenderContext();
        rc.setCache(false);
        TSVGridWriter tsv = new TSVGridWriter(()->rgn.getResults(rc), getExportColumns(rgn.getDisplayColumns()), renameColumnMap);
        tsv.setFilenamePrefix(getSettings().getQueryName() != null ? getSettings().getQueryName() : "query");
        // don't step on default
        if (null != headerType)
            tsv.setColumnHeaderType(headerType);
        return tsv;
    }

    public Results getResults() throws SQLException, IOException
    {
        return getResults(ShowRows.ALL);
    }

    public Results getResults(ShowRows showRows) throws SQLException, IOException
    {
        return getResults(showRows, false, false);
    }

    public Results getResults(ShowRows showRows, boolean async, boolean cache) throws SQLException, IOException
    {
        _exportView = true;
        DataView view = createDataView();
        DataRegion rgn = view.getDataRegion();
        ShowRows prevShowRows = getSettings().getShowRows();
        try
        {
            // Set to the desired row policy
            getSettings().setShowRows(showRows);
            rgn.setAllowAsync(async);
            view.getRenderContext().setCache(cache);
            RenderContext ctx = view.getRenderContext();
            if (null == rgn.getResults(ctx))
                return null;
            return new ResultsImpl(ctx);
        }
        finally
        {
            // We have to reset the show-rows setting, since we don't know what's going to be done with this
            // queryview after the call to 'getResults'.  It's possible it could still be rendered to the client,
            // as happens with study datasets.
            getSettings().setShowRows(prevShowRows);
        }
    }


    @Nullable
    public ResultSet getResultSet() throws SQLException, IOException
    {
        Results r = getResults();
        return r == null ? null : r.getResultSet();
    }


    public List<DisplayColumn> getExportColumns(List<DisplayColumn> list)
    {
        List<DisplayColumn> ret = new ArrayList<>(list);
        ret.removeIf(next -> next instanceof DetailsColumn || next instanceof UpdateColumn);
        return ret;
    }

    public final ExcelWriter getExcelWriter(@NotNull ExcelExportConfig config) throws IOException
    {
        // Call the appropriate overridden method
        ExcelWriter ew = getExcelWriter(config.getDocType(), null);
        return configureExcelWriter(ew, config);
    }

    public ExcelWriter getExcelWriter(ExcelWriter.ExcelDocumentType docType, @Nullable Map<String, String> renameColumnMap) throws IOException
    {
        DataView view = createDataView();
        DataRegion rgn = view.getDataRegion();

        RenderContext rc = configureForExcelExport(docType, view, rgn);

        ExcelWriter ew = new ExcelWriter(()->rgn.getResults(rc), getExportColumns(rgn.getDisplayColumns()), docType, renameColumnMap);

        ew.setFilenamePrefix(getSettings().getQueryName());
        ew.setAutoSize(true);
        return ew;
    }

    /**
     * Sets configuration settings for the provided ExcelWriter according the provided config and this QueryView
     * @param excelWriter to configure (CALLER TO CLOSE)
     * @param config additional properties to set on the writer
     */
    public ExcelWriter configureExcelWriter(ExcelWriter excelWriter, ExcelExportConfig config)
    {
        DataView view = createDataView();
        DataRegion rgn = view.getDataRegion();

        RenderContext rc = configureForExcelExport(excelWriter.getDocumentType(), view, rgn);
        rgn.prepareDisplayColumns(view.getViewContext().getContainer());
        rgn.setAllowAsync(false);
        excelWriter.setDisplayColumns(getExportColumns(rgn.getDisplayColumns()));
        excelWriter.setResultsFactory(()->rgn.getResults(rc));
        excelWriter.setCaptionType(config.getHeaderType() == null ? getColumnHeaderType() : config.getHeaderType());
        excelWriter.setRenameColumnMap(config.getRenamedColumns());
        excelWriter.setShowInsertableColumnsOnly(config.getInsertColumnsOnly(), config.getIncludeColumns(), config.getExcludeColumns());
        excelWriter.setAutoSize(true);

        return excelWriter;
    }

    protected ExcelWriter getExcelTemplateWriter(@NotNull ExcelExportConfig config)
    {
        // The template should be based on the actual columns in the table, not the user's default view,
        // which may be hiding columns or showing values joined through lookups

        //NOTE: if the the user passed a viewName param on the URL, we will use these columns
        //with the caveat that we will skip and non-user editable columns or those that do
        //map to fields in this table (ie. lookups).  we will also append any missing
        //required columns.

        //TODO: the latter might be problematic if the value of required column is set
        //in a validation script.  however, the dev could always set it to userEditable=false or nullable=true
        List<FieldKey> fieldKeys = new ArrayList<>(20);
        TableInfo t = createTable();

        if (!config.getRespectView())
        {
            for (ColumnInfo columnInfo : t.getColumns())
            {
                FieldKey fieldKey = columnInfo.getFieldKey();
                // Issue 43760: "isUserEditable" does not mean what you think it means. UniqueIdFields must be marked as "UserEditable"
                // in order to show up in a details view, but then that makes them show up in the export, where they shouldn't.  Booo.
                if (config.getIncludeColumns().contains(fieldKey) || (columnInfo.isUserEditable() && !columnInfo.isUniqueIdField()))
                {
                    fieldKeys.add(fieldKey);
                }
            }

            // Add remaining includeCols to the end
            for (FieldKey includeCol : config.getIncludeColumns())
            {
                if (!fieldKeys.contains(includeCol))
                    fieldKeys.add(includeCol);
            }

        }
        else
        {
            // get list of required columns so we can verify presence
            Set<FieldKey> requiredCols = new HashSet<>(config.getIncludeColumns());
            for (ColumnInfo c : t.getColumns())
            {
                if (c.inferIsShownInInsertView())
                    requiredCols.add(c.getFieldKey());
            }


            for (FieldKey key : getCustomView().getColumns())
            {
                if (key.getParent() != null)
                    continue;

                if (requiredCols.contains(key))
                {
                    fieldKeys.add(key);
                    requiredCols.remove(key);
                    continue;
                }

                Map<FieldKey, ColumnInfo> cols = QueryService.get().getColumns(t, Collections.singleton(key));
                ColumnInfo col = cols.get(key);
                if (col != null && col.isUserEditable())
                {
                    fieldKeys.add(key);
                    requiredCols.remove(key);
                }
            }

            // Add any remaining required columns to the end
            fieldKeys.addAll(requiredCols);
        }

        List<DisplayColumn> displayColumns = getExcelTemplateDisplayColumns(fieldKeys);
        return new ExcelWriter(()->null, displayColumns, config.getDocType(), config.getRenamedColumns());
    }

    protected List<DisplayColumn> getExcelTemplateDisplayColumns(List<FieldKey> fieldKeys)
    {
        // Force the view to use our special list
        getSettings().setFieldKeys(fieldKeys);

        DataView view = createDataView();
        DataRegion rgn = view.getDataRegion();
        rgn.setAllowAsync(false);
        rgn.setShowPagination(false);

        // Add explicitly requested columns, even if they don't actually exist on the table.
        // They may be magic columns supported on the import side, e.g. "MaterialsInputs/Foo" for SampleTypes.
        List<DisplayColumn> displayColumns = rgn.getDisplayColumns();
        Set<FieldKey> displayColumnFieldKeys = displayColumns.stream()
                .map(DisplayColumn::getColumnInfo)
                .filter(Objects::nonNull)
                .map(ColumnInfo::getFieldKey)
                .collect(Collectors.toSet());

        for (FieldKey fieldKey : fieldKeys)
        {
            if (!displayColumnFieldKeys.contains(fieldKey))
            {
                DisplayColumn dc = new SimpleDisplayColumn();
                dc.setName(fieldKey.getName());
                displayColumns.add(dc);
            }
        }

        displayColumns = getExportColumns(displayColumns);

        // Need to remove special MV columns
        displayColumns.removeIf(col -> col.getColumnInfo() instanceof RawValueColumn);

        return displayColumns;
    }

    protected RenderContext configureForExcelExport(ExcelWriter.ExcelDocumentType docType, DataView view, DataRegion rgn)
    {
        if (getSettings().getShowRows() == ShowRows.ALL)
        {
            // Limit the rows returned based on the document type.
            // The maxRows setting isn't used unless showRows is PAGINATED.
            getSettings().setShowRows(ShowRows.PAGINATED);
            getSettings().setMaxRows(docType.getMaxRows());
        }
        getSettings().setOffset(Table.NO_OFFSET);
        rgn.prepareDisplayColumns(view.getViewContext().getContainer()); // Prep the display columns to translate generic date/time formats, see #21094
        rgn.setAllowAsync(false);
        RenderContext rc = view.getRenderContext();
        // Cache resultset only for SAS/SHARE data sources. See #12966 (which removed caching) and #13638 (which added it back for SAS)
        boolean sas = "SAS".equals(rgn.getTable().getSqlDialect().getProductName());
        rc.setCache(sas);
        return rc;
    }

    public static class ExcelExportConfig
    {
        private HttpServletResponse response;
        private ColumnHeaderType headerType;
        private Workbook workbook = null;
        private ExcelWriter.ExcelDocumentType docType = ExcelWriter.ExcelDocumentType.xlsx;
        private Map<String, String> renamedColumns = new HashMap<>();
        private boolean templateOnly = false;
        private boolean insertColumnsOnly = false;
        private boolean respectView = false;
        private List<FieldKey> includeColumns = Collections.emptyList();
        private List<FieldKey> excludeColumns = Collections.emptyList();
        private String prefix = null;

        public ExcelExportConfig(HttpServletResponse response, ColumnHeaderType headerType)
        {
            this.response = response;
            this.headerType = headerType;
        }

        public ExcelExportConfig setPrefix(String prefix)
        {
            this.prefix = prefix;
            return this;
        }

        public String getPrefix()
        {
            return this.prefix;
        }

        public ExcelExportConfig setExcludeColumns(List<FieldKey> excludeColumns)
        {
            this.excludeColumns = excludeColumns;
            return this;
        }

        public List<FieldKey> getExcludeColumns()
        {
            return this.excludeColumns;
        }

        public ExcelExportConfig setIncludeColumns(List<FieldKey> includeColumns)
        {
            this.includeColumns = includeColumns;
            return this;
        }

        public List<FieldKey> getIncludeColumns()
        {
            return this.includeColumns;
        }

        public ExcelExportConfig setRespectView(boolean respectView)
        {
            this.respectView = respectView;
            return this;
        }

        public boolean getRespectView()
        {
            return this.respectView;
        }

        public ExcelExportConfig setInsertColumnsOnly(boolean insertColumnsOnly)
        {
            this.insertColumnsOnly = insertColumnsOnly;
            return this;
        }

        public boolean getInsertColumnsOnly()
        {
            return this.insertColumnsOnly;
        }

        public ExcelExportConfig setHeaderType(ColumnHeaderType headerType)
        {
            this.headerType = headerType;
            return this;
        }

        public ColumnHeaderType getHeaderType()
        {
            return this.headerType;
        }

        public ExcelExportConfig setTemplateOnly(boolean templateOnly)
        {
            this.templateOnly = templateOnly;
            return this;
        }

        public boolean getTemplateOnly()
        {
            return this.templateOnly;
        }

        public ExcelExportConfig setRenamedColumns(Map<String, String> renamedColumns)
        {
            this.renamedColumns = renamedColumns;
            return this;
        }

        public Map<String, String> getRenamedColumns()
        {
            return this.renamedColumns;
        }

        public ExcelExportConfig setDocType(ExcelWriter.ExcelDocumentType docType)
        {
            this.docType = docType;
            return this;
        }

        public ExcelWriter.ExcelDocumentType getDocType()
        {
            return this.docType;
        }

        public ExcelExportConfig setResponse(HttpServletResponse response)
        {
            this.response = response;
            return this;
        }

        public @NotNull HttpServletResponse getResponse()
        {
            return this.response;
        }
        public ExcelExportConfig setWorkbook(Workbook workbook)
        {
            this.workbook = workbook;
            return this;
        }

        public @Nullable Workbook getWorkbook()
        {
            return this.workbook;
        }
    }

    public void exportToExcel(HttpServletResponse response) throws IOException
    {
        exportToExcel(new ExcelExportConfig(response, getColumnHeaderType()));
    }

    public void exportToExcel(HttpServletResponse response, Workbook workbook) throws IOException
    {
        exportToExcel(new ExcelExportConfig(response, getColumnHeaderType()).setWorkbook(workbook));
    }

    public void exportToExcel(HttpServletResponse response, ColumnHeaderType headerType, ExcelWriter.ExcelDocumentType docType) throws IOException
    {
        exportToExcel(new ExcelExportConfig(response, headerType).setDocType(docType));
    }

    public void exportToExcel(HttpServletResponse response, ColumnHeaderType headerType, ExcelWriter.ExcelDocumentType docType, @NotNull Map<String, String> renameColumn) throws IOException
    {
        exportToExcel(
                new ExcelExportConfig(response, headerType)
                        .setDocType(docType)
                        .setRenamedColumns(renameColumn)
        );
    }

    public void exportToExcel(ExcelExportConfig config) throws IOException
    {
        _exportView = true;
        TableInfo table = getTable();
        if (table != null)
        {
            ExcelWriter ew = config.getTemplateOnly() ? getExcelTemplateWriter(config) : getExcelWriter(config);
            ew.setCaptionType(config.getHeaderType() == null ? getColumnHeaderType() : config.getHeaderType());
            ew.setShowInsertableColumnsOnly(config.getInsertColumnsOnly(), config.getIncludeColumns(), config.getExcludeColumns());
            if (config.getPrefix() != null)
                ew.setFilenamePrefix(config.getPrefix());
            ew.setAutoSize(true);
            ew.renderWorkbook(config.getResponse());

            if (!config.getTemplateOnly())
                logAuditEvent("Exported to Excel", ew.getDataRowCount());
        }
    }

    @Nullable
    public ByteArrayAttachmentFile exportToExcelFile(ExcelWriter.ExcelDocumentType docType, @Nullable Map<String, String> metadata,
                                                     @Nullable List<Integer> rowsOut, boolean includeTimestamp) throws Exception
    {
        return exportToExcelFile(docType, getColumnHeaderType(), metadata, rowsOut, includeTimestamp);
    }

    @Nullable
    public ByteArrayAttachmentFile exportToExcelFile(ExcelWriter.ExcelDocumentType docType, ColumnHeaderType headerType, @Nullable Map<String, String> metadata,
                                                     @Nullable List<Integer> rowsOut, boolean includeTimestamp) throws Exception
    {
        _exportView = true;
        TableInfo table = getTable();
        if (table != null)
        {
            ByteArrayOutputStream byteStream = new ByteArrayOutputStream();
            try (OutputStream stream = new BufferedOutputStream(byteStream))
            {
                ExcelWriter ew = getExcelWriter(docType, null);
                ew.setCaptionType(headerType);
                ew.setShowInsertableColumnsOnly(false, null);
                ew.setMetadata(metadata);
                ew.renderWorkbook(stream);
                String extension = docType.name();
                String filename = includeTimestamp ?
                                    FileUtil.makeFileNameWithTimestamp(ew.getFilenamePrefix(), extension) :
                                    ew.getFilenamePrefix() + "." + extension;
                ByteArrayAttachmentFile byteArrayAttachmentFile =
                        new ByteArrayAttachmentFile(filename, byteStream.toByteArray(), docType.getMimeType());

                if (null != rowsOut)
                    rowsOut.add(ew.getDataRowCount());
                logAuditEvent("Exported to Excel file", ew.getDataRowCount());
                return byteArrayAttachmentFile;
            }
        }

        return null;
    }

    public void exportToTsv(HttpServletResponse response) throws IOException
    {
        exportToTsv(response, TSVWriter.DELIM.TAB, TSVWriter.QUOTE.DOUBLE, getColumnHeaderType());
    }

    public void exportToTsv(final HttpServletResponse response, final TSVWriter.DELIM delim, final TSVWriter.QUOTE quote, ColumnHeaderType headerType) throws IOException
    {
        exportToTsv(response, delim, quote, headerType, Collections.emptyMap());
    }

    public void exportToTsv(final HttpServletResponse response, final TSVWriter.DELIM delim, final TSVWriter.QUOTE quote, ColumnHeaderType headerType, @NotNull Map<String, String> renameColumnMap) throws IOException
    {
        _exportView = true;
        TableInfo table = getTable();

        if (table != null)
        {
            int rowCount = doExport(response, delim, quote, headerType, renameColumnMap);
            logAuditEvent("Exported to TSV", rowCount);
        }
    }

    private int doExport(HttpServletResponse response, final TSVWriter.DELIM delim, final TSVWriter.QUOTE quote, ColumnHeaderType headerType, @NotNull Map<String, String> renameColumnMap) throws IOException
    {
        try (TSVGridWriter tsv = renameColumnMap.isEmpty() ? getTsvWriter(headerType) : getTsvWriter(headerType, renameColumnMap))
        {
            tsv.setDelimiterCharacter(delim);
            tsv.setQuoteCharacter(quote);
            tsv.write(response);
            return tsv.getDataRowCount();
        }
    }

    @Nullable
    public ByteArrayAttachmentFile exportToTsvFile(final TSVWriter.DELIM delim, final TSVWriter.QUOTE quote, ColumnHeaderType headerType,
                                                   @Nullable List<String> commentLines, @Nullable List<Integer> rowsOut, boolean includeTimestamp) throws Exception
    {
        _exportView = true;
        TableInfo table = getTable();
        if (table != null)
        {
            StringBuilder tsvBuilder = new StringBuilder();

            try (TSVGridWriter tsvWriter = getTsvWriter(headerType))
            {
                tsvWriter.setDelimiterCharacter(delim);
                tsvWriter.setQuoteCharacter(quote);
                if (null != commentLines)
                    tsvWriter.setFileHeader(commentLines);
                tsvWriter.write(tsvBuilder);
                String extension = delim.extension;
                String filename = includeTimestamp ?
                        FileUtil.makeFileNameWithTimestamp(tsvWriter.getFilenamePrefix(), extension) :
                        tsvWriter.getFilenamePrefix() + "." + extension;
                String contentType = delim.contentType;
                ByteArrayAttachmentFile byteArrayAttachmentFile = new ByteArrayAttachmentFile(filename, tsvBuilder.toString().getBytes(StringUtilsLabKey.DEFAULT_CHARSET), contentType);

                if (null != rowsOut)
                    rowsOut.add(tsvWriter.getDataRowCount());
                logAuditEvent("Exported to TSV file", tsvWriter.getDataRowCount());
                return byteArrayAttachmentFile;
            }
        }

        return null;
    }

    public void exportToApiResponse(ApiQueryResponse response)
    {
        TableInfo table = getTable();
        if (table != null)
        {
            _apiResponseView = true;
            setShowDetailsColumn(response.isIncludeDetailsColumn());
            setShowUpdateColumn(response.isIncludeUpdateColumn());
            DataView view = createDataView();
            DataRegion rgn = view.getDataRegion();
            rgn.setShowPaginationCount(!response.isMetaDataOnly());

            //force the pk column(s) into the default list of columns
            List<ColumnInfo> pkCols = table.getPkColumns();
            for (ColumnInfo pkCol : pkCols)
            {
                if (null == rgn.getDisplayColumn(pkCol.getName()))
                    rgn.addColumn(pkCol);
            }

            RenderContext ctx = view.getRenderContext();
            rgn.setAllowAsync(false);
            rgn.prepareDisplayColumns(ctx.getContainer());
            List<DisplayColumn> displayColumns;
            if (response.isIncludeDetailsColumn() || response.isIncludeUpdateColumn())
                displayColumns = rgn.getDisplayColumns();
            else
                displayColumns = getExportColumns(rgn.getDisplayColumns());
            response.initialize(ctx, rgn, table, displayColumns);
        }
        else
        {
            //table was null--try to get parse errors
            List<QueryException> errors = getParseErrors();
            if (null != errors && !errors.isEmpty())
                throw errors.getFirst();
        }
    }

    public void exportToExcelWebQuery(HttpServletResponse response) throws Exception
    {
        TableInfo table = getTable();
        if (null == table)
            return;

        DataView view = createDataView();
        DataRegion rgn = view.getDataRegion();

        // Backwards compatibility for export URLs that don't specify a showRows value, see issue 24523
        if (getViewContext().getRequest().getParameter(getSettings().getDataRegionName() + ".showRows") == null)
        {
            getSettings().setShowRows(ShowRows.ALL);
        }

        // We're not sure if we're dealing with a version of Excel that can handle more than 65535 rows.
        // Assume that it can, and rely on the fact that Excel throws out rows if there are more than it can handle
        RenderContext ctx = configureForExcelExport(ExcelWriter.ExcelDocumentType.xlsx, view, rgn);

        Results results = rgn.getResults(ctx);

        // Bug 5610 & 6179. Excel web queries don't work over SSL if caching is disabled,
        // so we need to allow caching so that Excel can read from IE on Windows.
        // Set the headers to allow the client to cache, but not proxies
        ResponseHelper.setPrivate(response);

        HtmlExportWriter writer = new HtmlExportWriter();
        writer.write(results, getExportColumns(rgn.getDisplayColumns()), response, ctx, true);

        logAuditEvent("Exported to Excel Web Query data", writer.getDataRowCount());
    }

    /**
     * Mark all rows in the query view as selected in the user's session.
     */
    public int selectAll() throws IOException
    {
        if (StringUtils.isEmpty(getSelectionKey()))
            throw new IllegalStateException();

        TableInfo table = getTable();
        if (table == null)
            throw new IllegalStateException();

        return DataRegionSelection.setSelectionForAll(this, this.getSelectionKey(), true);
    }

    public void logAuditEvent(String comment, int dataRowCount)
    {
        QueryService.get().addAuditEvent(this, comment, dataRowCount);
    }

    public CustomView getCustomView()
    {
        return _customView;
    }

    public void setCustomView(CustomView customView)
    {
        _customView = customView;
    }

    public void setCustomView(String viewName)
    {
        _settings.setViewName(viewName);
        _customView = _settings.getCustomView(getViewContext(), getQueryDef());
    }

    protected TableInfo createTable()
    {
        QueryDefinition qdef = getQueryDef();
        if (null == qdef)
            return null;
        qdef.setContainerFilter(getContainerFilter());
        return qdef.getTable(_schema, _parseErrors, true);
    }

    final public TableInfo getTable()
    {
        // We'll have parseErrors if we already tried and failed to create the table
        if (_table != null || !_parseErrors.isEmpty())
            return _table;
        _table = createTable();

        /* TODO ContainerFilter check that this is correct for hasUnionTable() */
        if (_table instanceof ContainerFilterable && _table.supportsContainerFilter())
        {
            ContainerFilter filter = getContainerFilter();
            if (filter != null)
            {
                // If table has a Union version, apply the filter to the Union
                UserSchema userSchema = _table.getUserSchema();
                if (ContainerFilter.Type.Current != filter.getType() && null != userSchema && _table.hasUnionTable())
                {
                    Set<Container> containers = new HashSet<>();
                    if (ContainerFilter.Type.AllFolders != filter.getType())
                    {
                        Collection<GUID> containerIds = filter.getIds();
                        if (null != containerIds)
                        {
                            for (GUID id : containerIds)
                                containers.add(ContainerManager.getForId(id));
                        }
                    }
                    else
                    {
                        containers = ContainerManager.getAllChildren(ContainerManager.getRoot());
                    }

                    if (!containers.isEmpty())
                        _table = userSchema.getUnionTable(_table, containers);
                }
            }
        }

        return _table;
    }

    // This can be used to override the container filter that would otherwise be provided by the QuerySettings
    ContainerFilter _overrideContainerFilter = null;

    public void setContainerFilter(ContainerFilter cf)
    {
        _overrideContainerFilter = cf;
    }

    @Nullable
    protected ContainerFilter getContainerFilter()
    {
        if (null != _overrideContainerFilter)
            return _overrideContainerFilter;

        String filterName = _settings.getContainerFilterName();

        if (filterName == null && _customView != null)
            filterName = _customView.getContainerFilterName();

        if (filterName != null)
            return ContainerFilter.getContainerFilterByName(filterName, getContainer(), getUser());

        return null;
    }

    List<DisplayColumn> _queryDefDisplayColumns = null;

    public List<DisplayColumn> getDisplayColumns()
    {
        TableInfo table = getTable();
        if (table == null)
            return Collections.emptyList();

        List<DisplayColumn> ret = new ArrayList<>();
        addDetailsAndUpdateColumns(ret, table);

        if (null == _queryDefDisplayColumns)
            _queryDefDisplayColumns = getQueryDef().getDisplayColumns(_customView, table);
        ret.addAll(_queryDefDisplayColumns);

        if (_linkTarget != null)
        {
            for (DisplayColumn displayColumn : ret)
            {
                displayColumn.setLinkTarget(_linkTarget);
            }
        }
        return ret;
    }

    protected void addDetailsAndUpdateColumns(List<DisplayColumn> ret, TableInfo table)
    {
        // Print view and export view don't need details and update columns,
        // but the selectRows API can turn them on to include the URLs in the response format.
        if (isPrintView() || isExportView())
            return;

        if (_showDetailsColumn && (null != _detailsURL || table.hasDetailsURL()))
        {
            StringExpression urlDetails = urlExpr(QueryAction.detailsQueryRow);

            if (urlDetails != null && urlDetails != AbstractTableInfo.LINK_DISABLER)
            {
                // We'll decide at render time if we have enough columns in the results to make the DetailsColumn visible
                DisplayColumn dc = createDetailsColumn(urlDetails, table);
                if (null != dc)
                    ret.add(dc);
            }
        }

        if (_showUpdateColumn && (canUpdate() || allowQueryTableUpdateURLOverride()))
        {
            StringExpression urlUpdate = urlExpr(QueryAction.updateQueryRow);
            if (urlUpdate != null)
            {
                DisplayColumn dc = createUpdateColumn(urlUpdate, table);
                if (null != dc)
                    ret.addFirst(dc);
            }
        }
    }

    /**
     * The intent of this method is to ensure that the update/details URL inherit the
     * ContainerContext from the table unless explicitly set. This is relevant because QWPs can
     * supply custom update/detailsURLs as a string, which has no ContainerContext. Most TableInfos
     * always set the ContainerContext on the details/update URLs to ContainerContext.FieldKeyContext,
     * which delegates the container to row-level (usually based on a container column).
     */
    private void ensureUrlContainerContext(StringExpression se, TableInfo table)
    {
        if (se instanceof DetailsURL du)
        {
            if (!du.hasContainerContext())
            {
                du.setContainerContext(table.getContainerContext());
            }
        }
    }

    @Nullable
    protected DisplayColumn createDetailsColumn(StringExpression urlDetails, TableInfo table)
    {
        ensureUrlContainerContext(urlDetails, table);

        return new DetailsColumn(urlDetails, table);
    }

    protected DisplayColumn createUpdateColumn(StringExpression urlUpdate, TableInfo table)
    {
        ensureUrlContainerContext(urlUpdate, table);

        return new UpdateColumn.Impl(urlUpdate);
    }

    public QueryDefinition getQueryDef()
    {
        return _queryDef;
    }

    public List<QueryException> getParseErrors()
    {
        return _parseErrors;
    }

    public NavTrailConfig getNavTrailConfig()
    {
        NavTrailConfig ret = new NavTrailConfig(getRootContext());
        ret.setExtraChildren(new NavTree(getSchema().getSchemaName() + " queries", getSchema().urlFor(QueryAction.begin)));
        return ret;
    }

    public void setShowExportButtons(boolean showExportButtons)
    {
        _showExportButtons = showExportButtons;
    }

    public boolean showExportButtons()
    {
        return _showExportButtons;
    }

    public boolean showRStudioButton()
    {
        return _showRStudioButton;
    }

    /** Currently requires showExportButtons(), or button will not be enabled */
    public void setShowRStudioButton(boolean showRStudioButton)
    {
        _showRStudioButton = showRStudioButton;
    }

    public void setShowDetailsColumn(boolean showDetailsColumn)
    {
        _showDetailsColumn = showDetailsColumn;
    }

    public void setShowUpdateColumn(boolean showUpdateColumn)
    {
        _showUpdateColumn = showUpdateColumn;
    }

    public void setUpdateURL(String updateURL)
    {
        _updateURL = null==updateURL ? null : DetailsURL.fromString(updateURL);
    }

    public void setUpdateURL(DetailsURL updateURL)
    {
        _updateURL = updateURL;
    }

    public void setDetailsURL(String detailsURL)
    {
        _detailsURL = null==detailsURL ? null : DetailsURL.fromString(detailsURL);
    }

    public void setDetailsURL(DetailsURL detailsURL)
    {
        _detailsURL = detailsURL;
    }

    public void setDeleteURL(String deleteURL)
    {
        _deleteURL = deleteURL;
    }

    public void setInsertURL(String insertURL)
    {
        _insertURL = insertURL;
    }

    public void setImportURL(String importURL)
    {
        _importURL = importURL;
    }

    public void setPrintView(boolean b)
    {
        _printView = b;
    }

    public boolean isPrintView()
    {
        return _printView;
    }

    public boolean isExportView()
    {
        return _exportView;
    }

    public boolean isApiResponseView()
    {
        return _apiResponseView;
    }

    public void setApiResponseView(boolean apiResponseView)
    {
        _apiResponseView = apiResponseView;
    }

    public boolean isUseQueryViewActionExportURLs()
    {
        return _useQueryViewActionExportURLs;
    }

    public void setUseQueryViewActionExportURLs(boolean useQueryViewActionExportURLs)
    {
        _useQueryViewActionExportURLs = useQueryViewActionExportURLs;
    }

    public boolean isAllowExportExternalQuery()
    {
        return _allowExportExternalQuery;
    }

    public void setAllowExportExternalQuery(boolean allowExportExternalQuery)
    {
        _allowExportExternalQuery = allowExportExternalQuery;
    }

    public boolean isShadeAlternatingRows()
    {
        return _shadeAlternatingRows;
    }

    public void setShadeAlternatingRows(boolean shadeAlternatingRows)
    {
        _shadeAlternatingRows = shadeAlternatingRows;
    }

    public boolean isShowFilterDescription()
    {
        return _showFilterDescription;
    }

    public void setShowFilterDescription(boolean showFilterDescription)
    {
        _showFilterDescription = showFilterDescription;
    }

    public boolean isShowBorders()
    {
        return _showBorders;
    }

    public void setShowBorders(boolean showBorders)
    {
        _showBorders = showBorders;
    }

    public boolean isShowSurroundingBorder()
    {
        return _showSurroundingBorder;
    }

    public void setShowSurroundingBorder(boolean showSurroundingBorder)
    {
        _showSurroundingBorder = showSurroundingBorder;
    }

    public boolean isShowPagination()
    {
        return _showPagination;
    }

    public void setShowPagination(boolean showPagination)
    {
        _showPagination = showPagination;
    }

    public boolean isShowPaginationCount()
    {
        return _showPaginationCount;
    }

    public void setShowPaginationCount(boolean showPaginationCount)
    {
        _showPaginationCount = showPaginationCount;
    }

    /**
     * Issue 51036: the client counts rows with a query API request built from the URL, so only opt in where that
     * request reproduces this view. Override to return false if a subclass changes the table or filters.
     */
    public boolean isShowPaginationCountAsync()
    {
        return _showPaginationCountAsync && getSettings().getBaseFilter().getClauses().isEmpty();
    }

    public void setShowPaginationCountAsync(boolean showPaginationCountAsync)
    {
        _showPaginationCountAsync = showPaginationCountAsync;
    }

    /**
     * controls display of the reports and charts button
     */
    public boolean isShowReports()
    {
        // buttons can be hidden either through query settings or method overriding
        return _showReports && getSettings().isShowReports();
    }

    public void setShowReports(boolean showReports)
    {
        _showReports = showReports;
    }

    public boolean isShowConfiguredButtons()
    {
        return _showConfiguredButtons;
    }

    public void setShowConfiguredButtons(boolean showConfiguredButtons)
    {
        _showConfiguredButtons = showConfiguredButtons;
    }

    @NotNull
    public Set<ContainerFilter.Type> getAllowableContainerFilterTypes()
    {
        return _allowableContainerFilterTypes;
    }

    public void setAllowableContainerFilterTypes(@NotNull Collection<ContainerFilter.Type> allowableContainerFilterTypes)
    {
        _allowableContainerFilterTypes = Collections.unmodifiableSet(new LinkedHashSet<>(allowableContainerFilterTypes));
    }

    public void setAllowableContainerFilterTypes(ContainerFilter.Type... allowableContainerFilterTypes)
    {
        setAllowableContainerFilterTypes(Arrays.asList(allowableContainerFilterTypes));
    }

    public void disableContainerFilterSelection()
    {
        _allowableContainerFilterTypes = Collections.emptySet();
    }

    public List<AnalyticsProviderItem> getAnalyticsProviders()
    {
        return getSettings().getAnalyticsProviders();
    }

    @NotNull
    @Override
    public LinkedHashSet<ClientDependency> getClientDependencies()
    {
        LinkedHashSet<ClientDependency> resources = new LinkedHashSet<>();
        resources.addAll(super.getClientDependencies());

        ButtonBarConfig cfg = _buttonBarConfig;
        if (cfg == null)
        {
            TableInfo ti = _table;
            if (ti == null)
            {
                List<QueryException> errors = new ArrayList<>();
                QueryDefinition queryDef = getQueryDef();
                if (queryDef != null)
                {
                    if (null != getContainerFilter())
                        queryDef.setContainerFilter(getContainerFilter());
                    ti = queryDef.getTable(getSchema(), errors, true, false);
                }
            }

            if (ti != null)
                cfg = ti.getButtonBarConfig();
        }

        if (cfg != null && cfg.getScriptIncludes() != null)
        {
            for (String script : cfg.getScriptIncludes())
            {
                resources.add(ClientDependency.fromPath(script));
            }
        }

        List<DisplayColumn> displayColumns = getDisplayColumns();

        if (null != displayColumns)
        {
            for (DisplayColumn dc : displayColumns)
            {
                resources.addAll(dc.getClientDependencies());
            }
        }

        return resources;
    }

    public void setMessageSupplier(DataRegion.MessageSupplier messageSupplier)
    {
        _messageSupplier = messageSupplier;
    }

    public static class TestCase extends Assert
    {
        private static final FieldKey NAME = FieldKey.fromParts("Name");
        private static final FieldKey TITLE = FieldKey.fromParts("Title");
        private static final FieldKey PARENT_NAME = FieldKey.fromParts("Parent", "Name");
        private static final String CUSTOM_CAPTION = "Custom Name Caption";
        private static final String CUSTOM_LOOKUP_CAPTION = "Custom Parent Caption";

        @Test
        public void testFieldKeysKeepCustomViewCaption() throws IOException
        {
            try (ViewContext.StackResetter resetter = pushContext())
            {
                QueryView view = createContainersView(resetter.getContext());
                view.getSettings().setFieldKeys(new ArrayList<>(List.of(NAME, TITLE)));

                assertEquals(List.of(CUSTOM_CAPTION, "Title"), getCaptions(view));
                assertEquals(CUSTOM_CAPTION + "\tTitle", getTsvHeader(view, ColumnHeaderType.Caption));
            }
        }

        @Test
        public void testFieldKeysImportFieldIgnoresCustomViewCaption() throws IOException
        {
            try (ViewContext.StackResetter resetter = pushContext())
            {
                QueryView view = createContainersView(resetter.getContext(), List.of(
                    Map.entry(NAME, Map.of(CustomView.ColumnProperty.columnTitle, CUSTOM_CAPTION)),
                    Map.entry(PARENT_NAME, Map.of(CustomView.ColumnProperty.columnTitle, CUSTOM_LOOKUP_CAPTION))
                ));
                view.getSettings().setFieldKeys(new ArrayList<>(List.of(NAME, PARENT_NAME)));

                assertEquals(CUSTOM_CAPTION + "\t" + CUSTOM_LOOKUP_CAPTION, getTsvHeader(view, ColumnHeaderType.Caption));
                assertEquals("Name\tParent/Name", getTsvHeader(view, ColumnHeaderType.ImportField));
            }
        }

        @Test
        public void testStarFieldKeyKeepsCustomViewCaption()
        {
            try (ViewContext.StackResetter resetter = pushContext())
            {
                QueryView view = createContainersView(resetter.getContext(), List.of(
                    Map.entry(NAME, Map.of(CustomView.ColumnProperty.columnTitle, CUSTOM_CAPTION)),
                    Map.entry(PARENT_NAME, Map.of(CustomView.ColumnProperty.columnTitle, CUSTOM_LOOKUP_CAPTION))
                ));
                view.getSettings().setFieldKeys(new ArrayList<>(List.of(FieldKey.fromParts("*"), PARENT_NAME, NAME)));

                List<String> captions = getCaptions(view);
                assertNull(view.getSettings().getFieldKeys());
                assertEquals(view.getTable().getColumns().size() + 1, captions.size());
                assertEquals(1, Collections.frequency(captions, CUSTOM_CAPTION));
                assertEquals(CUSTOM_LOOKUP_CAPTION, captions.getLast());
                assertTrue(captions.contains("Title"));
            }
        }

        @Test
        public void testExtraFieldKeysKeepCustomViewCaption()
        {
            try (ViewContext.StackResetter resetter = pushContext())
            {
                QueryView view = createContainersView(resetter.getContext());
                view.getSettings().setExtraFieldKeys(List.of(NAME));

                assertEquals(List.of(CUSTOM_CAPTION, CUSTOM_CAPTION), getCaptions(view));
            }
        }

        private ViewContext.StackResetter pushContext()
        {
            User user = TestContext.get().getUser();
            Container c = JunitUtil.getTestContainer();
            return ViewContext.pushMockViewContext(user, c, c.getStartURL(user));
        }

        /** core.Containers with an unsaved custom view that retitles only the Name column */
        private QueryView createContainersView(ViewContext context)
        {
            return createContainersView(context, List.of(Map.entry(NAME, Map.of(CustomView.ColumnProperty.columnTitle, CUSTOM_CAPTION))));
        }

        private QueryView createContainersView(ViewContext context, List<Map.Entry<FieldKey, Map<CustomView.ColumnProperty, String>>> columnProperties)
        {
            UserSchema schema = QueryService.get().getUserSchema(context.getUser(), context.getContainer(), "core");
            QuerySettings settings = schema.getSettings(context, DATAREGIONNAME_DEFAULT, "Containers");
            QueryView view = schema.createView(context, settings, null);
            view.setShowDetailsColumn(false);
            view.setShowUpdateColumn(false);

            CustomView customView = view.getQueryDef().createCustomView(context.getUser(), "captionTest");
            customView.setColumnProperties(columnProperties);
            view.setCustomView(customView);
            return view;
        }

        private List<String> getCaptions(QueryView view)
        {
            return view.createDataView().getDataRegion().getDisplayColumns().stream()
                .map(ColumnHeaderType.Caption::getText)
                .toList();
        }

        private String getTsvHeader(QueryView view, ColumnHeaderType headerType) throws IOException
        {
            StringBuilder sb = new StringBuilder();
            try (TSVGridWriter tsv = view.getTsvWriter(headerType))
            {
                tsv.write(sb);
            }
            return sb.toString().lines().findFirst().orElseThrow();
        }
    }
}
