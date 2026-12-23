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
package org.labkey.pipeline;

import org.labkey.api.pipeline.PipelineService;
import org.labkey.api.util.DOM;
import org.labkey.api.view.HtmlView;
import org.labkey.api.view.ViewContext;
import org.labkey.api.view.WebPartView;
import org.labkey.api.writer.HtmlWriter;
import org.labkey.pipeline.status.PipelineQueryView;
import org.labkey.pipeline.status.StatusController;

public class PipelineWebPart extends WebPartView<Object>
{
    private static final String partName = "Data Pipeline";

    public static String getPartName()
    {
        return partName;
    }

    public PipelineWebPart(ViewContext viewContext)
    {
        super(getPartName());
        setTitleHref(StatusController.urlShowList(viewContext.getContainer(), false));
    }

    @Override
    protected void renderView(Object model, HtmlWriter out) throws Exception
    {
        WebPartView<?> view;

        if (!PipelineService.get().hasValidPipelineRoot(getViewContext().getContainer()) &&
                !PipelineService.get().canModifyPipelineRoot(getViewContext().getUser(), getViewContext().getContainer()))
        {
            view = new HtmlView(DOM.TABLE(DOM.cl("DataRegion"), DOM.TR(DOM.TD("Setup required.  Please contact your project administrator."))));
            view.setTitle(getPartName());
        }
        else
        {
            view = new PipelineQueryView(getViewContext(), null, StatusController.ShowPartRegionAction.class, PipelineService.PipelineButtonOption.Minimal, getViewContext().getActionURL());
            view.setPortalLinks(getPortalLinks());
        }

        include(view);
    }
}
