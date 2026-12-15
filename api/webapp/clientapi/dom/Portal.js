/**
 * @fileOverview
 * @author <a href="https://www.labkey.org">LabKey</a> (<a href="mailto:info@labkey.com">info@labkey.com</a>)
 * @license Copyright (c) 2010-2026 LabKey Corporation
 * <p/>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p/>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p/>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 * <p/>
 */
(function() {

    /**
     * @description Portal class to allow programmatic administration of portal pages.
     * @class Portal class to allow programmatic administration of portal pages.
     *            <p>Additional Documentation:
     *              <ul>
     *                  <li><a href= "https://www.labkey.org/Documentation/wiki-page.view?name=projects">Project and Folder Administration</a></li>
     *                  <li><a href= "https://www.labkey.org/Documentation/wiki-page.view?name=addModule">Add Web Parts</a></li>
     *                  <li><a href= "https://www.labkey.org/Documentation/wiki-page.view?name=manageWebParts">Manage Web Parts</a></li>
     *              </ul>
     *           </p>
     */
    LABKEY.Portal = new function() {
        const MOVE_ACTION = 'move';
        const REMOVE_ACTION = 'remove';
        const TOGGLE_FRAME_ACTION = 'toggle_frame';
        const MOVE_UP = 0;
        const MOVE_DOWN = 1;
        const MOVE_TOP = 2;
        const MOVE_BOTTOM = 3;
        const MOVE_LEFT = 0;
        const MOVE_RIGHT = 1;

        // Must match the icon classes Portal.java assigns to the web part menu's move items
        const MOVE_BUTTONS = [
            { iconCls: 'fa-angle-double-up', method: 'moveWebPartToTop', up: true },
            { iconCls: 'fa-angle-up', method: 'moveWebPartUp', up: true },
            { iconCls: 'fa-angle-down', method: 'moveWebPartDown', up: false },
            { iconCls: 'fa-angle-double-down', method: 'moveWebPartToBottom', up: false },
        ];
        const DISABLED_CLS = 'labkey-btn-default-toolbar-small-disabled';

        function updateDOM(action, webPartId, direction) {
            const target = document.getElementById('webpart_' + webPartId);
            if (!target) return;

            const parentEl = target.parentNode;

            if (action === MOVE_ACTION) {
                const siblings = getSiblingWebparts(parentEl);
                const position = siblings.indexOf(target);

                if (direction === MOVE_UP && position > 0)
                    parentEl.insertBefore(target, siblings[position - 1]);
                else if (direction === MOVE_TOP && position > 0)
                    parentEl.insertBefore(target, siblings[0]);
                else if (direction === MOVE_DOWN && position < siblings.length - 1)
                    parentEl.insertBefore(target, siblings[position + 1].nextSibling);
                else if (direction === MOVE_BOTTOM && position < siblings.length - 1)
                    parentEl.insertBefore(target, siblings[siblings.length - 1].nextSibling);
            } else if (action === REMOVE_ACTION) {
                parentEl.removeChild(target);
            }

            refreshMoveButtons(parentEl);
        }

        function getSiblingWebparts(parentEl) {
            return Array.from(parentEl.children).filter(el => el.getAttribute('name') === 'webpart');
        }

        // Server omits onclick on disabled items, so handlers must follow the enabled state as web parts change position
        function refreshMoveButtons(parentEl) {
            const siblings = getSiblingWebparts(parentEl);

            siblings.forEach(function(webpart, position) {
                const webPartId = webpart.id.replace('webpart_', '');

                MOVE_BUTTONS.forEach(function(button) {
                    const icon = webpart.querySelector('.labkey-fa-portal-nav.' + button.iconCls);
                    if (!icon) return;

                    const enabled = button.up ? position > 0 : position < siblings.length - 1;
                    icon.classList.toggle(DISABLED_CLS, !enabled);

                    const anchor = icon.closest('a');
                    if (anchor) {
                        if (enabled) {
                            anchor.onclick = function() {
                                LABKEY.Portal[button.method]({ webPartId: webPartId, updateDOM: true });
                                return false;
                            };
                        } else {
                            anchor.onclick = null;
                        }
                    }
                });
            });
        }

        function defaultErrorHandler(exceptionObj, responseObj) {
            LABKEY.Utils.displayAjaxErrorResponse(responseObj, exceptionObj);
        }

        function mapIndexConfigParameters(config, action, direction) {
            const params = {};

            LABKEY.Utils.applyTranslated(params, config, { success: false, failure: false, scope: false });

            if (action === MOVE_ACTION) {
                params.direction = direction;
            }

            const userSuccess = LABKEY.Utils.getOnSuccess(config);
            let success = userSuccess;
            if (config.updateDOM) {
                success = function(webparts, responseObj, options) {
                    updateDOM(action, config.webPartId, direction);
                    userSuccess?.call(this, webparts, responseObj, options);
                };
            }
            success = LABKEY.Utils.getCallbackWrapper(success, config.scope);

            return {
                failure: LABKEY.Utils.getCallbackWrapper(LABKEY.Utils.getOnFailure(config) || defaultErrorHandler, config.scope, true),
                params,
                success,
            };
        }

        function moveWebPart(config, direction) {
            const { failure, params, success } = mapIndexConfigParameters(config, MOVE_ACTION, direction);
            LABKEY.Ajax.request({
                url: LABKEY.ActionURL.buildURL('project', 'moveWebPartAsync.api', config.containerPath),
                method: 'POST',
                params,
                success,
                failure,
            });
        }

        // TODO: This should be considered 'Native UI' and be migrated away from ExtJS
        const showEditTabWindow = function(title, handler, name) {
            LABKEY.requiresExt4Sandbox(function() {
                Ext4.onReady(function() {
                    const nameTextField = Ext4.create('Ext.form.field.Text', {
                        xtype: 'textfield',
                        fieldLabel: 'Name',
                        labelWidth: 50,
                        width: 250,
                        name: 'tabName',
                        value: name ?? '',
                        maxLength: 64,
                        enforceMaxLength: true,
                        enableKeyEvents: true,
                        labelSeparator: '',
                        selectOnFocus: true,
                        listeners: {
                            scope: this,
                            keypress: function(field, event) {
                                if (event.getKey() === event.ENTER) {
                                    handler(nameTextField.getValue(), editTabWindow);
                                }
                            }
                        },
                    });

                    const editTabWindow = Ext4.create('Ext.window.Window', {
                        title: title,
                        closeAction: 'destroy',
                        modal: true,
                        border: false,
                        items: [{
                            xtype: 'panel',
                            border: false,
                            frame: false,
                            bodyPadding: 5,
                            items: [nameTextField]
                        }],
                        buttons: [{
                            text: 'Ok',
                            scope: this,
                            handler: function() {
                                handler(nameTextField.getValue(), editTabWindow);
                            },
                        },{
                            text: 'Cancel',
                            scope: this,
                            handler: function() {
                                editTabWindow.close();
                            }
                        }],
                    });

                    // TODO: Until async CSS load blocking is complete give style a moment to load
                    setTimeout(function() {
                        editTabWindow.show(false, function() {
                            nameTextField.focus();
                        }, this);
                    }, 100);
                });
            });
        };

        const showPermissions = function(webpartID, permission, containerPath) {
            const display = function() {
                Ext4.onReady(function() {
                    Ext4.create('LABKEY.Portal.WebPartPermissionsPanel', {
                        webPartId: webpartID,
                        permission: permission,
                        containerPath: containerPath,
                        autoShow: true,
                    });
                });
            };

            const loader = function() {
                LABKEY.requiresExt4Sandbox(function() {
                    LABKEY.requiresScript('WebPartPermissionsPanel.js', display, this);
                }, this);
            };

            // Require a webpartID for any action
            if (webpartID) {
                if (LABKEY.Portal.WebPartPermissionsPanel) {
                    display();
                } else {
                    loader();
                }
            }
        };

        /** @scope LABKEY.Portal.prototype */
        return {

            /**
             * Get the web parts on a portal page, grouped by page region.
             * @param config An object which contains the following configuration properties.
             * @param {String} [config.pageId] The ID of the portal page (folder tab) to query.
             * If not provided, the container's ID is used as the page ID, which is not the default page for every folder type.
             * @param {String} [config.containerPath] Specifies the container in which the web part query should be performed.
             * If not provided, the method will operate on the current container.
             * @param {Function} config.success
             Function called when this function completes successfully.
             This function will be called with the following arguments:
             <ul>
             <li>webparts: an object with one property for each page region, generally 'body' and 'right'.  The value
             of each property is an ordered array of objects indicating the current web part configuration
             on the page.  Each object has the following properties:
             <ul>
             <li>name: the name of the web part</li>
             <li>index: the index of the web part</li>
             <li>webPartId: the unique integer ID of this web part.</li>
             </ul>
             </li>
             <li>responseObj: the XMLHttpResponseObject instance used to make the AJAX request</li>
             <li>options: the options used for the AJAX request</li>
             </ul>
             * @param {Function} [config.failure] Function called when execution fails.
             *       This function will be called with the following arguments:
             <ul>
             <li>exceptionObj: A JavaScript Error object caught by the calling code.</li>
             <li>responseObj: The XMLHttpRequest object containing the response data.</li>
             <li>options: the options used for the AJAX request</li>
             </ul>
             */
            getWebParts: function(config) {
                const params = {};
                if (config.pageId != null) {
                    params.pageId = config.pageId;
                }

                LABKEY.Ajax.request({
                    url: LABKEY.ActionURL.buildURL('project', 'getWebParts.api', config.containerPath),
                    success: LABKEY.Utils.getCallbackWrapper(LABKEY.Utils.getOnSuccess(config), config.scope),
                    failure: LABKEY.Utils.getCallbackWrapper(LABKEY.Utils.getOnFailure(config), config.scope, true),
                    params,
                });
            },

            /**
             * Move an existing web part up within its page region, identifying the web part by its unique web part ID.
             * @param config An object which contains the following configuration properties.
             * @param {String} [config.containerPath] Specifies the container in which the web part modification should be performed.
             * If not provided, the method will operate on the current container.
             * @param {String} config.webPartId The unique integer ID of the web part to be moved.
             * @param {Boolean} [config.updateDOM] Indicates whether the current page's DOM should be updated to reflect changes to web part layout.
             * Defaults to false.
             * @param {Function} config.success
             Function called when this function completes successfully.
             This function will be called with the following arguments:
             <ul>
             <li>webparts: an object with one property for each page region, generally 'body' and 'right'.  The value
             of each property is an ordered array of objects indicating the current web part configuration
             on the page.  Each object has the following properties:
             <ul>
             <li>name: the name of the web part</li>
             <li>index: the index of the web part</li>
             <li>webPartId: the unique integer ID of this web part.</li>
             </ul>
             </li>
             <li>responseObj: the XMLHttpResponseObject instance used to make the AJAX request</li>
             <li>options: the options used for the AJAX request</li>
             </ul>
             * @param {Function} [config.failure] Function called when execution fails.
             *       This function will be called with the following arguments:
             <ul>
             <li>exceptionObj: A JavaScript Error object caught by the calling code.</li>
             <li>responseObj: The XMLHttpRequest object containing the response data.</li>
             <li>options: the options used for the AJAX request</li>
             </ul>
             */
            moveWebPartUp: function(config) {
                moveWebPart(config, MOVE_UP);
            },

            /**
             * Move an existing web part down within its page region, identifying the web part by its unique web part ID.
             * @param config An object which contains the following configuration properties.
             * @param {String} [config.containerPath] Specifies the container in which the web part modification should be performed.
             * If not provided, the method will operate on the current container.
             * @param {String} config.webPartId The unique integer ID of the web part to be moved.
             * @param {Boolean} [config.updateDOM] Indicates whether the current page's DOM should be updated to reflect changes to web part layout.
             * Defaults to false.
             * @param {Function} config.success
             Function called when this function completes successfully.
             This function will be called with the following arguments:
             <ul>
             <li>webparts: an object with one property for each page region, generally 'body' and 'right'.  The value
             of each property is an ordered array of objects indicating the current web part configuration
             on the page.  Each object has the following properties:
             <ul>
             <li>name: the name of the web part</li>
             <li>index: the index of the web part</li>
             <li>webPartId: the unique integer ID of this web part.</li>
             </ul>
             </li>
             <li>responseObj: the XMLHttpResponseObject instance used to make the AJAX request</li>
             <li>options: the options used for the AJAX request</li>
             </ul>
             * @param {Function} [config.failure] Function called when execution fails.
             *       This function will be called with the following arguments:
             <ul>
             <li>exceptionObj: A JavaScript Error object caught by the calling code.</li>
             <li>responseObj: The XMLHttpRequest object containing the response data.</li>
             <li>options: the options used for the AJAX request</li>
             </ul>
             */
            moveWebPartDown: function(config) {
                moveWebPart(config, MOVE_DOWN);
            },

            /**
             * Move an existing web part to the top of its page region. Takes the same configuration as {@link LABKEY.Portal.moveWebPartUp}.
             */
            moveWebPartToTop: function(config) {
                moveWebPart(config, MOVE_TOP);
            },

            /**
             * Move an existing web part to the bottom of its page region. Takes the same configuration as {@link LABKEY.Portal.moveWebPartUp}.
             */
            moveWebPartToBottom: function(config) {
                moveWebPart(config, MOVE_BOTTOM);
            },

            /**
             * Remove an existing web part from its portal page.
             * @param config An object which contains the following configuration properties.
             * @param {String} [config.pageId] The ID of the portal page whose web parts are passed to the success callback.
             * If not provided, the container's ID is used as the page ID, which is not the default page for every folder type.
             * @param {String} [config.containerPath] Specifies the container in which the web part modification should be performed.
             * If not provided, the method will operate on the current container.
             * @param {String} config.webPartId The unique integer ID of the web part to be removed.
             * @param {Boolean} [config.updateDOM] Indicates whether the current page's DOM should be updated to reflect changes to web part layout.
             * Defaults to false.
             * @param {Function} config.success
             Function called when this function completes successfully.
             This function will be called with the following arguments:
             <ul>
             <li>webparts: an object with one property for each page region, generally 'body' and 'right'.  The value
             of each property is an ordered array of objects indicating the current web part configuration
             on the page.  Each object has the following properties:
             <ul>
             <li>name: the name of the web part</li>
             <li>index: the index of the web part</li>
             <li>webPartId: the unique integer ID of this web part.</li>
             </ul>
             </li>
             <li>responseObj: the XMLHttpResponseObject instance used to make the AJAX request</li>
             <li>options: the options used for the AJAX request</li>
             </ul>
             * @param {Function} [config.failure] Function called when execution fails.
             *       This function will be called with the following arguments:
             <ul>
             <li>exceptionObj: A JavaScript Error object caught by the calling code.</li>
             <li>responseObj: The XMLHttpRequest object containing the response data.</li>
             <li>options: the options used for the AJAX request</li>
             </ul>
             */
            removeWebPart: function(config) {
                const { failure, params, success } = mapIndexConfigParameters(config, REMOVE_ACTION);
                LABKEY.Ajax.request({
                    url: LABKEY.ActionURL.buildURL('project', 'deleteWebPartAsync.api', config.containerPath),
                    method: 'POST',
                    params,
                    success,
                    failure,
                });
            },

            toggleWebPartFrame: function(config) {
                const { failure, params, success } = mapIndexConfigParameters(config, TOGGLE_FRAME_ACTION);
                LABKEY.Ajax.request({
                    url: LABKEY.ActionURL.buildURL('project', 'toggleWebPartFrameAsync.api', config.containerPath),
                    method: 'POST',
                    params,
                    success,
                    failure,
                });
            },

            /**
             * Move a folder tab to the left.
             * @param pageId the pageId of the tab.
             * @param domId the id of the anchor tag of the tab.
             */
            moveTabLeft: function(pageId, domId) {
                LABKEY.Ajax.request({
                    url: LABKEY.ActionURL.buildURL('admin', 'moveTab.api', LABKEY.container.path),
                    method: 'POST',
                    params: { direction: MOVE_LEFT, pageId },
                    success: LABKEY.Utils.getCallbackWrapper(function(response) {
                        if (domId && response.pageIdToSwap && response.pageIdToSwap !== response.pageId) {
                            const tabAnchor = document.getElementById(domId);
                            const tab = tabAnchor?.parentElement;
                            const prevTab = tab?.previousElementSibling;

                            if (prevTab) {
                                prevTab.before(tab);
                            }
                        }
                    }, this, false),
                    failure: function(response) {
                        // Currently no-op when failure occurs.
                    },
                });
            },

            /**
             * Move a folder tab to the right.
             * @param pageId the pageId of the tab.
             * @param domId the id of the anchor tag of the tab.
             */
            moveTabRight: function(pageId, domId) {
                LABKEY.Ajax.request({
                    url: LABKEY.ActionURL.buildURL('admin', 'moveTab.api', LABKEY.container.path),
                    method: 'POST',
                    params: { direction: MOVE_RIGHT, pageId },
                    success: LABKEY.Utils.getCallbackWrapper(function(response) {
                        if (domId && response.pageIdToSwap && response.pageIdToSwap !== response.pageId) {
                            const tabAnchor = document.getElementById(domId);
                            const tab = tabAnchor?.parentElement;
                            const nextTab = tab?.nextElementSibling;

                            if (nextTab) {
                                nextTab.after(tab);
                            }
                        }
                    }, this, false),
                    failure: function(response, options) {
                        // Currently no-op when failure occurs.
                    },
                });
            },

            /**
             * Allows an administrator to add a new portal page tab.
             */
            addTab: function() {
                const addTabHandler = function(tabName, editWindow) {
                    LABKEY.Ajax.request({
                        url: LABKEY.ActionURL.buildURL('admin', 'addTab.api'),
                        method: 'POST',
                        jsonData: { tabName },
                        success: function(response) {
                            const jsonResp = LABKEY.Utils.decode(response.responseText);
                            if (jsonResp?.success && jsonResp.url) {
                                window.location = jsonResp.url;
                            }
                        },
                        failure: function(response) {
                            const jsonResp = LABKEY.Utils.decode(response.responseText);
                            let errorMsg;
                            if (jsonResp?.errors)
                                errorMsg = jsonResp.errors[0].message;
                            else
                                errorMsg = 'An unknown error occurred. Please contact your administrator.';
                            Ext4.Msg.alert('Error', errorMsg);
                        },
                    });
                };

                if (LABKEY.pageAdminMode) {
                    showEditTabWindow('Add Tab', addTabHandler, null);
                }
            },

            /**
             * Shows a hidden tab.
             * @param tabPageId the pageId of the tab.
             */
            showTab: function(tabPageId) {
                LABKEY.Ajax.request({
                    url: LABKEY.ActionURL.buildURL('admin', 'showTab.api'),
                    method: 'POST',
                    jsonData: { tabPageId },
                    success: function(response) {
                        const jsonResp = LABKEY.Utils.decode(response.responseText);
                        if (jsonResp?.success && jsonResp.url) {
                            window.location = jsonResp.url;
                        }
                    },
                    failure: function(response) {
                        const jsonResp = LABKEY.Utils.decode(response.responseText);
                        if (jsonResp?.errors) {
                            alert(jsonResp.errors[0].message);
                        }
                    },
                });
            },

            /**
             * Allows an administrator to rename a tab.
             * @param tabPageId the pageId of the tab.
             * @param domId the id of the anchor tag of the tab.
             * @param currentLabel the current label of the tab.
             */
            renameTab: function(tabPageId, domId, currentLabel) {
                const tabLinkEl = document.getElementById(domId);

                if (tabLinkEl) {
                    const renameHandler = function(tabName, editWindow) {
                        LABKEY.Ajax.request({
                            url: LABKEY.ActionURL.buildURL('admin', 'renameTab.api'),
                            method: 'POST',
                            jsonData: { tabName, tabPageId },
                            success: function(response) {
                                const jsonResp = LABKEY.Utils.decode(response.responseText);
                                if (jsonResp?.success) {
                                    tabLinkEl.textContent = tabName;
                                }
                                editWindow.close();
                            },
                            failure: function(response) {
                                const jsonResp = LABKEY.Utils.decode(response.responseText);
                                let errorMsg;
                                if (jsonResp?.errors)
                                    errorMsg = jsonResp.errors[0].message;
                                else
                                    errorMsg = 'An unknown error occurred. Please contact your administrator.';
                                Ext4.Msg.alert('Error', errorMsg);
                            },
                        });
                    };

                    if (LABKEY.pageAdminMode) {
                        showEditTabWindow('Rename Tab', renameHandler, currentLabel);
                    }
                }
            },

            _showPermissions: showPermissions,
        };
    };
})();
