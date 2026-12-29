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

package org.labkey.api.assay.query;

import org.jetbrains.annotations.Nullable;
import org.labkey.api.assay.AbstractAssayProvider;
import org.labkey.api.assay.AssayProtocolSchema;
import org.labkey.api.assay.AssayProvider;
import org.labkey.api.assay.AssayResultsHeaderProvider;
import org.labkey.api.assay.AssayService;
import org.labkey.api.assay.ReplacedRunFilter;
import org.labkey.api.data.ActionButton;
import org.labkey.api.data.ButtonBar;
import org.labkey.api.data.ColumnInfo;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerFilter;
import org.labkey.api.data.DataRegion;
import org.labkey.api.data.MenuButton;
import org.labkey.api.data.RenderContext;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.Sort;
import org.labkey.api.exp.api.ExpProtocol;
import org.labkey.api.exp.api.ExpRun;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.exp.query.ExpRunTable;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.QueryService;
import org.labkey.api.query.QuerySettings;
import org.labkey.api.security.permissions.DeletePermission;
import org.labkey.api.security.permissions.InsertPermission;
import org.labkey.api.security.permissions.UpdatePermission;
import org.labkey.api.study.StudyUrls;
import org.labkey.api.study.publish.StudyPublishService;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.Pair;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.DataView;
import org.labkey.api.view.ViewContext;

import java.util.Collections;
import java.util.Map;
import java.util.Set;

/**
 * User: brittp
 * Date: Jun 29, 2007
 * Time: 11:13:44 AM
 */
public class ResultsQueryView extends AssayBaseQueryView
{
    private final ReplacedRunFilter _replacedRunFilter;

    public ResultsQueryView(ExpProtocol protocol, ViewContext context, QuerySettings settings)
    {
        this(protocol, AssayService.get().getProvider(protocol).createProtocolSchema(context.getUser(), context.getContainer(), protocol, null), settings);
    }

    public ResultsQueryView(ExpProtocol protocol, AssayProtocolSchema schema, QuerySettings settings)
    {
        super(protocol, schema, settings);

        _replacedRunFilter = ReplacedRunFilter.getFromURL(this, getReplacedFieldKey());
    }

    private FieldKey getReplacedFieldKey()
    {
        return new FieldKey(_provider.getTableMetadata(_protocol).getRunFieldKeyFromResults(), ExpRunTable.Column.Replaced);
    }


    @Override
    protected DataRegion createDataRegion()
    {
        ResultsDataRegion rgn = new ResultsDataRegion(_provider, _protocol);
        initializeDataRegion(rgn);
        return rgn;
    }

    protected void initializeDataRegion(DataRegion rgn)
    {
        configureDataRegion(rgn);
        rgn.setShowRecordSelectors(true);
    }

    @Override
    public DataView createDataView()
    {
        DataView view = super.createDataView();
        Sort sort = view.getRenderContext().getBaseSort();
        if (sort == null)
        {
            sort = new Sort();
        }
        // Add a default sort to the end of any sorts that have already been specified (by a custom view, for example)
        sort.appendSortColumn(AssayService.get().getProvider(_protocol).getTableMetadata(_protocol).getResultRowIdFieldKey(), Sort.SortDirection.ASC, false);
        view.getDataRegion().addHiddenFormField("rowId", "" + _protocol.getRowId());
        String returnUrl = getViewContext().getRequest().getParameter(ActionURL.Param.returnUrl.name());

        if (returnUrl == null)
        {
            // 27693: Respect returnUrl from async webpart requests
            if (getSettings().getReturnUrlHelper() != null)
                returnUrl = getSettings().getReturnUrlHelper().toString();
            else
                returnUrl = getViewContext().getActionURL().toString();
        }

        view.getDataRegion().addHiddenFormField(ActionURL.Param.returnUrl, returnUrl);

        String redirectUrl = getViewContext().getRequest().getParameter(ActionURL.Param.redirectUrl.name());
        if (redirectUrl != null)
            view.getDataRegion().addHiddenFormField(ActionURL.Param.redirectUrl, redirectUrl);

        view.getTable();
        SimpleFilter filter = (SimpleFilter) view.getRenderContext().getBaseFilter();
        if (filter == null)
        {
            filter = new SimpleFilter();
            view.getRenderContext().setBaseFilter(filter);
        }
        _replacedRunFilter.addFilterCondition(filter, getReplacedFieldKey());

        return view;
    }

    // Returns null if Study module is not available or can't but published
    // See method in assay SampleTypeContentsView.getLinktToStudyButton
    @Nullable
    private ActionButton getLinkToStudyButton(DataView view, Container container)
    {
        if (null == StudyPublishService.get() || StudyPublishService.get().getValidPublishTargets(getUser(), InsertPermission.class).isEmpty())
            return null;

        StudyUrls urls = PageFlowUtil.urlProviderOptional(StudyUrls.class);
        if (urls == null)
            return null;

        ActionURL publishURL = urls.getLinkToStudyURL(getContainer(), _protocol);
        for (Pair<String, String> param : publishURL.getParameters())
        {
            if (!"rowId".equalsIgnoreCase(param.getKey()))
                view.getDataRegion().addHiddenFormField(param.getKey(), param.getValue());
        }
        publishURL.deleteParameters();

        ContainerFilter containerFilter = view.getDataRegion().getTable().getContainerFilter();
        if (containerFilter != null && containerFilter.getType() != null)
            publishURL.addParameter("containerFilterName", containerFilter.getType().name());

        ActionButton publishButton = new ActionButton(publishURL, "Link to Study", ActionButton.Action.POST);
        publishButton.setDisplayPermission(InsertPermission.class);
        publishButton.setRequiresSelection(true);

        return publishButton;
    }


    @Override
    protected void populateButtonBar(DataView view, ButtonBar bar)
    {
        if (showControls())
        {
            super.populateButtonBar(view, bar);

            ActionButton publishButton = getLinkToStudyButton(view, getContainer());
            if (publishButton != null)
                bar.add(publishButton);

            bar.addAll(AssayService.get().getImportButtons(_protocol, getUser(), getContainer(), false));
            FieldKey runFK = _provider.getTableMetadata(_protocol).getRunRowIdFieldKeyFromResults();
            String runId = getViewContext().getRequest().getParameter(view.getDataRegion().getName() + "." + runFK + "~eq");

            if (runId != null && _provider.getReRunSupport() != AssayProvider.ReRunSupport.None)
            {
                try
                {
                    // Don't give the user to re-import if the run has already been replaced
                    ExpRun run = ExperimentService.get().getExpRun(Integer.parseInt(runId));
                    // Run may live in a subfolder; re-import must happen in its own folder
                    if (run != null && run.getReplacedByRun() == null &&
                            run.getContainer().hasPermission(getUser(), InsertPermission.class) &&
                            // ReRunAndReplace keeps the old run and needs Update, matching the save; others delete it
                            run.getContainer().hasPermission(getUser(), _provider.getReRunSupport() == AssayProvider.ReRunSupport.ReRunAndReplace ? UpdatePermission.class : DeletePermission.class))
                    {
                        ActionURL reRunURL = _provider.getImportURL(run.getContainer(), _protocol);
                        reRunURL.addParameter("reRunId", runId);
                        bar.add(new ActionButton("Re-import run", reRunURL).setTooltip("Import a revised version of this run, with updated metadata or data file."));
                    }
                }
                catch (NumberFormatException ignored) {}
            }

            if (_provider != null && _provider.getReRunSupport() == AssayProvider.ReRunSupport.ReRunAndReplace)
            {
                MenuButton button = new MenuButton("Replaced Filter");
                for (ReplacedRunFilter.Type type : ReplacedRunFilter.Type.values())
                {
                    ActionURL url = view.getViewContext().cloneActionURL();
                    type.addToURL(url, getDataRegionName(), getReplacedFieldKey());
                    button.addMenuItem(type.getTitle(), url).setSelected(type == _replacedRunFilter.getType());
                }
                bar.add(button);
            }

            // give the registered AssayResultsHeaderProvider a chance to include links
            for (AssayResultsHeaderProvider headerLinkProvider : AssayService.get().getAssayResultsHeaderProviders())
            {
                bar.addAll(headerLinkProvider.getButtons(_provider, _protocol, getViewContext(), runId));
            }

        }
    }

    public static class ResultsDataRegion extends DataRegion
    {
        private ColumnInfo _matchColumn;
        protected final AssayProvider _provider;
        protected final ExpProtocol _protocol;

        public ResultsDataRegion(AssayProvider provider, ExpProtocol protocol)
        {
            _provider = provider;
            _protocol = protocol;
        }

        @Override
        protected boolean isErrorRow(RenderContext ctx, int rowIndex)
        {
            // If we know that the specimen info doesn't match, flag the row as being problematic
            return _matchColumn != null && Boolean.FALSE.equals(_matchColumn.getValue(ctx));
        }

        @Override
        public void addQueryColumns(Set<ColumnInfo> columns)
        {
            super.addQueryColumns(columns);
            FieldKey fk = new FieldKey(_provider.getTableMetadata(_protocol).getSpecimenIDFieldKey(), AbstractAssayProvider.ASSAY_SPECIMEN_MATCH_COLUMN_NAME);
            Map<FieldKey, ColumnInfo> newColumns = QueryService.get().getColumns(getTable(), Collections.singleton(fk), columns);
            _matchColumn = newColumns.get(fk);
            if (_matchColumn != null)
            {
                // Add the column that decides if the specimen info has changed on the study side
                // Don't add until perf problems are resolved
//                columns.add(_matchColumn);
            }
        }
    }
}
