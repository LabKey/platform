/*
 * Copyright (c) 2026 LabKey Corporation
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
import React, { FC, useEffect } from 'react';
import { PreviewRendererProps, QueryParseError } from '@labkey/components';

// QueryWebPart resolves renderTo through jQuery's #id selector, so it must be an element id. Handed a DOM node it
// reads node.id, which is '' for a node React created, and then renders nothing without erroring. Hard-coded rather
// than from useId, whose ids contain colons that the selector can't parse.
const RENDER_TO_ID = 'query-editor-preview';

/**
 * The SDMS data preview: server-rendered DataRegion HTML, as the ExtJS editor did it. Unsaved SQL previews through
 * an ad-hoc session query, so the grid reflects the editor rather than the saved query. The apps will supply a
 * GridPanel-based renderer instead; QueryEditor doesn't care which it gets.
 */
export const QueryWebPartPreview: FC<PreviewRendererProps> = ({
    definition,
    metadataText,
    onErrors,
    queryText,
    runId,
}) => {
    useEffect(() => {
        const target = document.getElementById(RENDER_TO_ID);
        if (!target) return;
        target.innerHTML = '';

        const config: Record<string, unknown> = {
            allowChooseQuery: false,
            allowChooseView: false,
            allowHeaderLock: false,
            buttonBarPosition: 'top', // Issue 12644
            disableAnalytics: true,
            errorType: 'json',
            frame: 'none',
            masking: false,
            renderTo: RENDER_TO_ID,
            schemaName: definition.schemaName,
            title: '',
            failure: (response: { parseErrors?: QueryParseError[] }) => {
                onErrors(response?.parseErrors ?? []);
            },
        };

        // A built-in table has no editable SQL, so preview the query itself rather than an ad-hoc copy of it.
        if (definition.userDefined) {
            config.sql = queryText;
        } else {
            config.queryName = definition.name;
        }
        if (metadataText) {
            config.metadata = { type: 'xml', value: metadataText };
        }

        new window['LABKEY'].QueryWebPart(config);

        return () => {
            // The web part renders into this node directly; React won't clear what it injected.
            target.innerHTML = '';
        };
        // runId is the trigger: it changes on every requested run, and the text is a snapshot taken with it.
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, [runId]);

    return <div className="query-editor__preview" id={RENDER_TO_ID} />;
};

QueryWebPartPreview.displayName = 'QueryWebPartPreview';
