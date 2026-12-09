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
import React, { FC, useEffect, useRef } from 'react';
import { DataPreviewRendererProps, QueryParseError } from '@labkey/components';

const RENDER_TO_PREFIX = 'query-editor-preview';

// QueryWebPart resolves its target with document.getElementById, so these ids have to be unique document-wide.
// runId restarts at 1 for each mounted editor, which would collide across a remount or two editors on one page.
let nextTargetId = 0;

/**
 * The SDMS data preview: server-rendered DataRegion HTML. Unsaved SQL previews through
 * an ad-hoc session query, so the grid reflects the editor rather than the saved query.
 */
export const QueryDataPreview: FC<DataPreviewRendererProps> = ({
    definition,
    metadataText,
    onErrors,
    queryText,
    runId,
}) => {
    const hostRef = useRef<HTMLDivElement>(null);
    const latestRunIdRef = useRef(runId);
    latestRunIdRef.current = runId;

    useEffect(() => {
        const host = hostRef.current;
        if (!host) return;

        // Anything an earlier run left may still be rendering into its own node; hide it rather than remove it.
        Array.from(host.children).forEach(child => ((child as HTMLElement).style.display = 'none'));

        const target = document.createElement('div');
        target.id = `${RENDER_TO_PREFIX}-${++nextTargetId}`;
        host.appendChild(target);

        const config: Record<string, unknown> = {
            allowChooseQuery: false,
            allowChooseView: false,
            allowHeaderLock: false,
            buttonBarPosition: 'top', // Issue 12644
            disableAnalytics: true,
            errorType: 'json',
            frame: 'none',
            masking: false,
            renderTo: target.id,
            schemaName: definition.schemaName,
            title: '',
            failure: (response: { parseErrors?: QueryParseError[] }) => {
                // Hiding a superseded run's node stops its grid landing, but its failure callback still fires and
                // would report errors for SQL the editor has already moved on from.
                if (latestRunIdRef.current !== runId) return;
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
            // Leave the node in the DOM: a request still in flight resolves it by id, and removing it would make
            // QueryWebPart alert that its render target is gone. React drops it with the host on unmount.
            target.style.display = 'none';
        };
        // runId is the trigger: it changes on every requested run, and the text is a snapshot taken with it.
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, [runId]);

    return <div className="query-editor__preview" ref={hostRef} />;
};

QueryDataPreview.displayName = 'QueryDataPreview';
