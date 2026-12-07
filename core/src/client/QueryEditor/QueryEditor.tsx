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
import React, { FC, useCallback, useMemo, useRef } from 'react';
import { ActionURL } from '@labkey/api';
import {
    Alert,
    AppContexts,
    BeforeUnload,
    PREVIEW_DATA_TAB,
    QueryEditor,
    QueryEditorTab,
    redirect,
    SQL_SOURCE_TAB,
    XML_METADATA_TAB,
} from '@labkey/components';

import { QueryWebPartPreview } from './QueryWebPartPreview';

import './queryEditor.scss';

// The metadata editor's Edit Source button arrives with a #metadata fragment, and the ExtJS editor also honored
// #data and #source. Unknown or absent lands on SQL Source, as it did.
const TAB_BY_HASH: Record<string, QueryEditorTab> = {
    data: PREVIEW_DATA_TAB,
    metadata: XML_METADATA_TAB,
    source: SQL_SOURCE_TAB,
};

export const QueryEditorApp: FC = () => {
    // The editor is reached from URLs the ExtJS editor minted, which spell the query name 'query.queryName'.
    const { initialTab, queryName, returnUrl, schemaName } = useMemo(() => {
        const params = ActionURL.getParameters();
        return {
            initialTab: TAB_BY_HASH[window.location.hash.replace('#', '').toLowerCase()] ?? SQL_SOURCE_TAB,
            queryName: params['query.queryName'] ?? params.queryName,
            returnUrl: ActionURL.getReturnUrl(),
            schemaName: params.schemaName,
        };
    }, []);

    const onCancel = useCallback(() => {
        redirect(returnUrl || ActionURL.buildURL('query', 'begin.view', undefined, { schemaName, queryName }));
    }, [queryName, returnUrl, schemaName]);

    // A deleted query has nowhere to go back to, so land on the schema, as the ExtJS delete page did.
    const onDeleted = useCallback(() => {
        redirect(ActionURL.buildURL('query', 'begin.view', undefined, { schemaName }));
    }, [schemaName]);

    // Save & Finish lands on the query's results, as the ExtJS editor did. The saved name is passed in because a
    // rename changes it out from under the URL this page was opened with.
    // Prefer the execute URL the server supplied: a query's results page is not always executeQuery.view -- a
    // sample type's is its own grid, which is what the ExtJS editor navigated to. A rename invalidates it.
    const onFinish = useCallback(
        (savedName: string, executeUrl?: string) => {
            redirect(
                executeUrl && savedName === queryName
                    ? executeUrl
                    : ActionURL.buildURL('query', 'executeQuery.view', undefined, {
                          schemaName,
                          'query.queryName': savedName,
                      })
            );
        },
        [queryName, schemaName]
    );

    // BeforeUnload is LKS-only, so the guard lives here rather than in the shared editor.
    const dirtyRef = useRef(false);
    const onDirtyChange = useCallback((dirty: boolean) => {
        dirtyRef.current = dirty;
    }, []);
    const beforeUnload = useCallback((event: BeforeUnloadEvent) => {
        if (dirtyRef.current) event.preventDefault();
    }, []);

    // metadataQuery spells the parameter queryName, unlike sourceQuery's query.queryName.
    const metadataEditUrl = useMemo(
        () => ActionURL.buildURL('query', 'metadataQuery.view', undefined, { queryName, schemaName }),
        [queryName, schemaName]
    );

    if (!schemaName || !queryName) {
        return <Alert>A schema name and query name are required.</Alert>;
    }

    return (
        <BeforeUnload beforeunload={beforeUnload}>
            <QueryEditor
                initialTab={initialTab}
                metadataEditUrl={metadataEditUrl}
                onCancel={onCancel}
                onDeleted={onDeleted}
                onDirtyChange={onDirtyChange}
                onFinish={onFinish}
                previewRenderer={QueryWebPartPreview}
                queryName={queryName}
                schemaName={schemaName}
                showTitle={false}
            />
        </BeforeUnload>
    );
};

QueryEditorApp.displayName = 'QueryEditorApp';

export const App: FC = () => (
    <AppContexts>
        <QueryEditorApp />
    </AppContexts>
);

App.displayName = 'App';
