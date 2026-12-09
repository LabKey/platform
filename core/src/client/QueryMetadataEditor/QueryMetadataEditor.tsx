/*
 * Copyright (c) 2020-2026 LabKey Corporation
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

import { List } from 'immutable';
import React, { FC, PureComponent } from 'react';
import {
    Alert,
    AppContexts,
    BeforeUnload,
    DomainDesign,
    DomainField,
    DomainForm,
    IBannerMessage,
    LoadingSpinner,
    Modal,
    redirect,
    IFieldChange,
    resolveErrorMessage,
} from '@labkey/components';
import { ActionURL, getServerContext } from '@labkey/api';

import { AliasFieldModal } from './components/AliaseFieldModal';
import { fetchQueryMetadata, resetQueryMetadata, saveQueryMetadata } from './actions';

import './queryMetadataEditor.scss';

interface IAppState {
    domain: DomainDesign;
    messages?: List<IBannerMessage>;
    queryName: string;
    returnUrl: string;
    schemaName: string;
    showAlias: boolean;
    showSave: boolean;
    showEditSourceConfirmationModal: boolean;
    showResetConfirmationModal: boolean;
    showViewDataConfirmationModal: boolean;
    navigateAfterSave: boolean;
    userDefinedQuery: boolean;
    error: string;
}

class QueryMetadataEditor extends PureComponent<any, Partial<IAppState>> {
    private _dirty: boolean = false;

    constructor(props) {
        super(props);

        const { schemaName, queryName, returnUrl } = ActionURL.getParameters();
        const _queryName = queryName ?? ActionURL.getParameter('query.queryName');

        let error;
        if (!schemaName || !_queryName) {
            error = 'Missing required parameter: schemaName and queryName.';
        }

        this.state = {
            schemaName,
            queryName: _queryName,
            returnUrl,
            messages: List<IBannerMessage>(), // TODO: This should be IBannerMessage[]
            showAlias: false,
            showSave: true,
            showEditSourceConfirmationModal: false,
            showResetConfirmationModal: false,
            showViewDataConfirmationModal: false,
            navigateAfterSave: false,
            userDefinedQuery: false,
            error,
        };
    }

    componentDidMount() {
        const { schemaName, queryName, messages } = this.state;

        if (schemaName && queryName) {
            fetchQueryMetadata(schemaName, queryName)
                .then(data => {
                    const domain = DomainDesign.create(data.domainDesign ? data.domainDesign : data, undefined);
                    this.setState(() => ({
                        domain,
                        userDefinedQuery: data.userDefinedQuery,
                    }));
                })
                .catch(error => {
                    this.setState(() => ({
                        messages: messages.set(0, { message: error.exception, messageType: 'danger' }),
                        error: resolveErrorMessage(error)
                    }));
                });
        }
    }

    handleWindowBeforeUnload = event => {
        if (this._dirty) {
            event.returnValue = 'Changes you made may not be saved.';
        }
    };

    onChangeHandler = (newDomain: DomainDesign, dirty: boolean, rowIndexChange?, changes?: IFieldChange[]) => {
        this._dirty = this._dirty || dirty; // if the state is already dirty, leave it as such

        if (newDomain) {
            this.setState(() => ({
                domain: newDomain,
                showSave: true,
            }));
        }
    };

    showMessage = (message: string, messageType: string, index: number, additionalState?: Partial<IAppState>) => {
        const { messages } = this.state;

        this.setState(
            Object.assign({}, additionalState, {
                messages: messages.set(index, { message, messageType }),
            })
        );
    };

    dismissChangeConfirmation = () => {
        const { showViewDataConfirmationModal, showEditSourceConfirmationModal } = this.state;

        this.setState(
            () => ({
                showResetConfirmationModal: false,
                showViewDataConfirmationModal: false,
                showEditSourceConfirmationModal: false,
            }),
            () => {
                if (showViewDataConfirmationModal) {
                    this.navigateToViewData();
                }
                if (showEditSourceConfirmationModal) {
                    this.navigateToEditSource();
                }
            }
        );
    };

    dismissAlert = (index: any) => {
        this.setState(() => ({
            messages: this.state.messages.setIn([index], [{ message: undefined, messageType: undefined }]),
        }));
    };

    aliasFieldBtnHandler = () => {
        this.setState(() => ({ showAlias: true }));
    };

    onHideAliasField = (): any => {
        this.setState(() => ({ showAlias: false }));
    };

    onAddAliasField = (domainField: DomainField): any => {
        this._dirty = true;

        const { domain } = this.state;
        const newFields = domain.fields.push(domainField);
        const newDomain = domain.set('fields', newFields) as DomainDesign;

        this.setState(() => ({
            showAlias: false,
            domain: newDomain,
            showSave: true,
        }));
    };

    onConfirmEditSource = () => {
        if (this._dirty) {
            this.onSaveBtnHandler(this.navigateToEditSource);
        } else {
            this.navigateToEditSource();
        }
    };

    navigateToViewData = () => {
        this._dirty = false;

        const { schemaName, queryName } = this.state;
        redirect(
            ActionURL.buildURL('query', 'executeQuery', getServerContext().container.path, {
                schemaName,
                'query.queryName': queryName,
            })
        );
    };

    onConfirmViewData = () => {
        if (this._dirty) {
            this.onSaveBtnHandler(this.navigateToViewData);
        } else {
            this.navigateToViewData();
        }
    };

    onSaveBtnHandler = onSaveNavigation => {
        const { domain, schemaName, messages, navigateAfterSave, userDefinedQuery } = this.state;
        saveQueryMetadata(domain, schemaName, userDefinedQuery)
            .then(() => {
                this._dirty = false;
                this.showMessage('Save Successful', 'success', 0);

                this.setState(
                    () => ({
                        showSave: false,
                    }),
                    () => {
                        if (navigateAfterSave) {
                            onSaveNavigation();
                        }
                    }
                );
            })
            .catch(error => {
                this.setState(() => ({
                    messages: messages.set(0, { message: error.exception, messageType: 'danger' }),
                }));
            });
    };

    navigateToEditSource = () => {
        this._dirty = false;

        const { schemaName, queryName } = this.state;
        redirect(
            ActionURL.buildURL('query', 'sourceQuery', getServerContext().container.path, {
                schemaName,
                'query.queryName': queryName,
            }) + '#metadata'
        );
    };

    editSourceBtnHandler = () => {
        this.setState(() => ({
            navigateAfterSave: true,
        }));

        if (this._dirty) {
            this.setState(() => ({
                showEditSourceConfirmationModal: true,
            }));
        } else {
            this.onConfirmEditSource();
        }
    };

    viewDataBtnHandler = () => {
        this.setState(() => ({
            navigateAfterSave: true,
        }));

        if (this._dirty) {
            this.setState(() => ({
                showViewDataConfirmationModal: true,
            }));
        } else {
            this.onConfirmViewData();
        }
    };

    onConfirmReset = () => {
        const { schemaName, queryName, messages } = this.state;

        resetQueryMetadata(schemaName, queryName)
            .then(domain => {
                this.setState(() => ({
                    domain,
                    showResetConfirmationModal: false,
                }));
            })
            .catch(error => {
                this.setState(() => ({
                    messages: messages.set(0, { message: error.exception, messageType: 'danger' }),
                }));
            });
    };

    onResetBtnHandler = () => {
        this.setState(() => ({
            showResetConfirmationModal: true,
        }));
    };

    renderButtons() {
        const { showSave, userDefinedQuery } = this.state;

        return (
            <div className="domain-form-panel query-metadata-editor-buttons">
                {!userDefinedQuery && (
                    <button className="btn btn-default" onClick={this.aliasFieldBtnHandler} type="button">
                        Alias Field
                    </button>
                )}
                <button className="btn btn-default" onClick={this.editSourceBtnHandler} type="button">
                    Edit Source
                </button>
                <button className="btn btn-default" onClick={this.viewDataBtnHandler} type="button">
                    View Data
                </button>
                <button className="btn btn-default" onClick={this.onResetBtnHandler} type="button">
                    Reset To Default
                </button>
                <button
                    className="btn btn-primary save-button pull-right"
                    disabled={!showSave}
                    onClick={this.onSaveBtnHandler}
                    type="button"
                >
                    Save
                </button>
            </div>
        );
    }

    renderConfirmationModal(
        title: string,
        msg: string,
        onConfirm: any,
        onCancel: any,
        confirmButtonText: string,
        cancelButtonText: string
    ) {
        return (
            <Modal
                title={title}
                onConfirm={onConfirm}
                onCancel={onCancel}
                confirmClass="btn-danger"
                confirmText={confirmButtonText}
                cancelText={cancelButtonText}
            >
                {msg}
            </Modal>
        );
    }

    render() {
        const {
            domain,
            showAlias,
            messages,
            showEditSourceConfirmationModal,
            showResetConfirmationModal,
            showViewDataConfirmationModal,
            error,
        } = this.state;
        const isLoading = domain === undefined;

        if (error) {
            return <Alert>{error}</Alert>;
        }
        if (isLoading) {
            return <LoadingSpinner />;
        }

        return (
            <BeforeUnload beforeunload={this.handleWindowBeforeUnload}>
                {domain && (
                    <DomainForm
                        headerTitle="Metadata Properties"
                        helpTopic="metadataSql"
                        domain={domain}
                        onChange={this.onChangeHandler}
                        domainFormDisplayOptions={{
                            hideRequired: true,
                            isDragDisabled: true,
                            hideValidators: true,
                            phiLevelDisabled: true,
                            hideAddFieldsButton: true,
                            hideTextOptions: true,
                            disableMvEnabled: true,
                            hideImportExport: true,
                            hideInferFromFile: true,
                        }}
                    />
                )}

                {messages &&
                    messages.size > 0 &&
                    messages.map((bannerMessage, idx) => (
                        <Alert key={idx} bsStyle={bannerMessage.messageType} onDismiss={() => this.dismissAlert(idx)}>
                            {bannerMessage.message}
                        </Alert>
                    )).toArray()}

                {domain && this.renderButtons()}

                {showAlias && (
                    <AliasFieldModal
                        domainFields={domain.fields}
                        onHide={this.onHideAliasField}
                        onAdd={this.onAddAliasField}
                    />
                )}

                {showResetConfirmationModal &&
                    this.renderConfirmationModal(
                        'Confirm Reset',
                        'Are you sure you want to reset? You will lose any edits you made.',
                        this.onConfirmReset,
                        this.dismissChangeConfirmation,
                        'Reset',
                        'Cancel'
                    )}

                {showEditSourceConfirmationModal &&
                    this.renderConfirmationModal(
                        'Save Changes?',
                        'Do you want to save your changes?',
                        this.onConfirmEditSource,
                        this.dismissChangeConfirmation,
                        'Yes, Save',
                        'No, Edit Source'
                    )}

                {showViewDataConfirmationModal &&
                    this.renderConfirmationModal(
                        'Save Changes?',
                        'Do you want to save your changes?',
                        this.onConfirmViewData,
                        this.dismissChangeConfirmation,
                        'Yes, Save',
                        'No, View Data'
                    )}
            </BeforeUnload>
        );
    }
}

export const App: FC = () => (
    <AppContexts includeGlobalState={false}>
        <QueryMetadataEditor />
    </AppContexts>
);
