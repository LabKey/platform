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

import { QueryDataPreview } from './QueryDataPreview';

import './queryEditor.scss';

// A Map, not an object literal: the key comes from the URL, and a plain object would resolve #constructor and
// #__proto__ through the prototype chain to a truthy non-tab that the ?? fallback below would not catch.
const TAB_BY_HASH = new Map<string, QueryEditorTab>([
    ['data', PREVIEW_DATA_TAB],
    ['metadata', XML_METADATA_TAB],
    ['source', SQL_SOURCE_TAB],
]);

function tabFromHash(hash: string): QueryEditorTab {
    return TAB_BY_HASH.get(hash.slice(1).toLowerCase()) ?? SQL_SOURCE_TAB;
}

export const QueryEditorApp: FC = () => {
    const { initialTab, queryName, returnUrl, schemaName } = useMemo(() => {
        const params = ActionURL.getParameters();
        return {
            initialTab: tabFromHash(window.location.hash),
            queryName: params['query.queryName'] ?? params.queryName,
            returnUrl: ActionURL.getReturnUrl(),
            schemaName: params.schemaName,
        };
    }, []);

    const onCancel = useCallback(() => {
        redirect(returnUrl || ActionURL.buildURL('query', 'begin.view', undefined, { schemaName, queryName }));
    }, [queryName, returnUrl, schemaName]);

    const onDeleted = useCallback(() => {
        redirect(ActionURL.buildURL('query', 'begin.view', undefined, { schemaName }));
    }, [schemaName]);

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
        if (!dirtyRef.current) return;
        // Both forms: preventDefault is the current spec, returnValue is what Chrome before 119 honours. The
        // browser supplies the wording either way -- a message assigned here has been ignored since 2017.
        event.preventDefault();
        event.returnValue = true;
    }, []);

    // metadataQuery spells the parameter queryName, unlike sourceQuery's query.queryName. Built from the name
    // the editor currently holds, so a rename doesn't leave this pointing at a query that no longer exists.
    const metadataEditUrl = useCallback(
        (currentQueryName: string) =>
            ActionURL.buildURL('query', 'metadataQuery.view', undefined, {
                queryName: currentQueryName,
                schemaName,
            }),
        [schemaName]
    );

    if (!schemaName || !queryName) {
        return <Alert>A schema name and query name are required.</Alert>;
    }

    return (
        <BeforeUnload beforeunload={beforeUnload}>
            <QueryEditor
                dataPreviewRenderer={QueryDataPreview}
                initialTab={initialTab}
                metadataEditUrl={metadataEditUrl}
                onCancel={onCancel}
                onDeleted={onDeleted}
                onDirtyChange={onDirtyChange}
                onFinish={onFinish}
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
