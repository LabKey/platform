/*
 * Copyright (c) 2012-2026 LabKey Corporation
 *
 * Licensed under the Apache License, Version 2.0: http://www.apache.org/licenses/LICENSE-2.0
 */
LABKEY.requiresCss("_images/icons.css");
LABKEY.requiresCss("dataview/DataViewsPanel.css");

Ext4.define('File.panel.Browser', {

    extend : 'Ext.panel.Panel',

    alias: ['widget.filebrowser'],

    /**
     * @cfg {Boolean} adminUser
     */
    adminUser : false,

    /**
     * @cfg {Boolean} allowSelection
     */
    allowSelection : true,

    /**
     * @cfg {String} bodyCls
     */
    bodyCls : 'fbody',

    /**
     * @cfg {Boolean} border
     */
    border : true,

    /**
     * @cfg {Boolean} bufferFiles
     */
    bufferFiles : true,

    /**
     * Size renderer used in the details panel.
     * @cfg {Ext4.util.Format.fileSize} fileSize
     */
    detailsSizeRenderer : function(value, metaData, record) {
        var render = null;

        // Details panel renders a template without a record.
        if ((record && !record.get("collection")) || value) {
            render = Ext4.util.Format.fileSize(value);

            // If larger than 1k, include the total bytes
            if (value > 1024) {
                var fmt = LABKEY.extDefaultNumberFormat || '0,000';
                var bytes = Ext4.util.Format.number(value, fmt);
                render = render + ' (' + bytes + ' bytes)';
            }
        }

        return render;
    },

    expandToOffset: true,          // Don't expand if offset is gone

    /**
     * Size renderer used in the grid file listing.
     * @cfg {Ext4.util.Format.fileSize} fileSize
     */
    gridSizeRenderer : function(value, metaData, record) {
        var render = null;

        // Details panel renders a template without a record.
        if (record && !record.get("collection")) {
            render = Ext4.util.Format.fileSize(value);

            // If larger than 1k, include the total bytes
            if (value > 1024) {
                var fmt = LABKEY.extDefaultNumberFormat || '0,000';
                var bytes = Ext4.util.Format.number(value, fmt);
                render = '<span title="' + bytes + ' bytes">' + render + '</span>';
            }
        }

        return render;
    },

    /**
     *
     */
    usageRenderer : function(value) {
        if (!value || value.length === 0) return "";
        var result = "<span title='";
        for (var i = 0; i < value.length; i++) {
            if (i > 0) {
                result += ", ";
            }
            result += Ext4.htmlEncode(value[i].message);
        }
        result += "'>";
        for (i = 0; i < value.length; i++) {
            if (i > 0) {
                result += ", ";
            }
            if (value[i].href) {
                result += "<a href=\'" + value[i].href + "'>";
            }
            result += Ext4.htmlEncode(value[i].message);
            if (value[i].href) {
                result += "</a>";
            }
        }
        result += "</span>";
        return result;
    },

    /**
     * @cfg {Boolean} frame
     */
    frame : false,

    /**
     * REQUIRED
     * @cfg {File.system.Abstract} fileSystem
     */
    fileSystem : undefined,

    /**
     * @cfg {Object} folderSeparator
     */
    folderSeparator : '/',

    /**
     * @cfg {Object} gridConfig
     */
    // Declared in initComponent

    /**
     * @cfg {Boolean} layout
     */
    layout : 'border',

    /**
     * @cfg {Boolean} listDirectories
     */
    listDirectories: true,

    /**
     * @cfg {String} cls
     */
    cls : 'fbrowser',

    /**
     * @cfg {Number} minWidth
     */
    minWidth : 650,

    /**
     * @cfg {Boolean} expandUpload
     */
    expandUpload : false,

    /**
     * Specifies a narrow layout for the upload panel. Radio buttons and input fields will be stack vertically. 
     * @cfg {Boolean} useNarrowUpload
     */
    useNarrowUpload : false,

    /**
     * Disable right click context menu
     * @cfg {Boolean} disableContextMenu
     */
    disableContextMenu : false,

    /**
     * @cfg {Boolean} isWebDav
     */
    isWebDav : false,

    /**
     * @cfg {Boolean} disableFileUpload
     */
    disableFileUpload: false,

    /**
     * @cfg {Boolean} rootName
     */
    rootName : LABKEY.serverName || "LabKey Server",

    /**
     * @cfg {Boolean} showAddressBar
     */
    showAddressBar : true,

    /**
     * @cfg {Boolean} showColumnHeaders
     */
    showColumnHeaders : true,

    /**
     * @cfg {Boolean} showDetails
     */
    showDetails : true,

    /**
     * @cfg {Boolean} showFolderTree
     */
    showFolderTree : true,

    /**
     * Hide grid and details
     * @cfg {Boolean} showFolderTreeOnly
     */
    showFolderTreeOnly: false,

    /**
     * @cfg {Boolean} showProperties
     */
    showProperties : false,

    /**
     * @cfg {Boolean} showUpload
     */
    showUpload : true,

    /**
     * @cfg (Boolean) showToolbar
     */
    showToolbar : true,

    /**
     * @cfg {String} statePrefix
     */
    statePrefix : undefined,

    /**
     * The directory that should be expanded to when the browser is initialized. This will only be used
     * if a previous path has not been saved. This should be a path relative to the current base URL.
     * @cfg {String} [startDirectory]
     */
    startDirectory: undefined,

    /**
     * If you do not want to use the default actions you can specify them specifically (by name) or as
     * complete Ext.Actions.
     * @cfg {Array} tbarItems
     */
    tbarActions: undefined,

    /**
     * An additional set of toolbar configurable items that can be supplied at runtime.
     * @cfg {Array} tbarItems
     */
    // Declared in initComponent

    /**
     * EXPERIMENTAL
     * Allow for the file browser to bind to history and update web browser navigation on folder navigation.
     */
    useHistory: false,

    useServerActions: true,

    useServerFileProperties: true,

    statics : {
        /**
         * Prefers the string the server formatted; formatting the raw instant here renders in the viewer's time zone.
         */
        renderTimestamp : function(value, formattedValue) {
            return LABKEY.Utils.encodeHtml(formattedValue || Ext4.util.Format.date(value, LABKEY.extDefaultDateTimeFormat || 'Y-m-d H:i:s'));
        },

        /**
         * Requests the set of actions available for the given containerPath
         * @private
         */
        _getActions : function(cb, containerPath, scope) {
            var params = {path : LABKEY.ActionURL.decodePath(scope.getFullFolderOffset()) };
            var returnUrl = LABKEY.ActionURL.getReturnUrl();
            if (returnUrl) {
                params.returnUrl = returnUrl;
            }
            Ext4.Ajax.request({
                url: LABKEY.ActionURL.buildURL('pipeline', 'actions.api', containerPath, params),
                method: 'GET',
                disableCaching: false,
                success : Ext4.isFunction(cb) ? cb : undefined,
                failure: function() {},           // Do nothing on fail because pipeline.actions only for @files, not @cloud (30570)
                scope: scope
            });
        },

        /**
         * This requests the pipeline action configuration from pipeline/getPipelineActionConfig.
         * NOTE: The shape of the returned configuration is as follows:
         * {
         *      expandFileUpload: {boolean}
         *      fileConfig: {string}
         *      gridConfig: {Object}
         *      importDataEnabled: {boolean}
         *      inheritedFileConfig: {boolean/object}
         *      inheritedTbarConfig: {boolean/object}
         *      tbarActions: {Array} - An Array of objects specifying tbar actions currently
         *                              available via the users configuration. NOTE: This is
         *                              not the permissions to show these actions.
         * }
         */
        _getPipelineConfiguration : function(cb, containerPath, scope, errorCb) {
            var cacheResult = File.panel.Browser._pipelineConfigurationCache[containerPath];

            if (Ext4.isObject(cacheResult)) {
                // cache hit
                Ext4.isFunction(cb) ? cb.call(scope, cacheResult) : undefined
            }
            else if (Ext4.isArray(cacheResult)) {
                // cache miss -- inflight
                File.panel.Browser._pipelineConfigurationCache[containerPath].push({fn: cb, scope: scope, errorFn: errorCb});
            }
            else if (scope && scope.isWebDav) {
                Ext4.isFunction(cb) ? cb.call(scope, {}) : undefined
            }
            else {
                // prep cache
                File.panel.Browser._pipelineConfigurationCache[containerPath] = [{fn: cb, scope: scope, errorFn: errorCb}];

                // cache miss
                Ext4.Ajax.request({
                    url: LABKEY.ActionURL.buildURL('pipeline', 'getPipelineActionConfig.api', containerPath),
                    method: 'GET',
                    disableCaching: false,
                    success : function(response) {

                        var json = Ext4.decode(response.responseText);
                        var callbacks = File.panel.Browser._pipelineConfigurationCache[containerPath], cb;
                        File.panel.Browser._pipelineConfigurationCache[containerPath] = json;

                        for (var c=0; c < callbacks.length; c++) {
                            cb = callbacks[c];
                            if (Ext4.isFunction(cb.fn)) {
                                cb.fn.call(cb.scope || window, json);
                            }
                        }
                    },
                    failure: function(response, error) {
                        var errorCallbacks = File.panel.Browser._pipelineConfigurationCache[containerPath], cb;
                        for (var c=0; c < errorCallbacks.length; c++) {
                            cb = errorCallbacks[c];
                            if (Ext4.isFunction(cb.errorFn)) {
                                cb.errorFn.call(cb.scope || window, error);
                            }
                        }
                        return LABKEY.Utils.displayAjaxErrorResponse(response, error);
                    },
                    scope: scope
                });
            }
        },

        _clearPipelineConfiguration : function(containerPath) {
            if (File.panel.Browser._pipelineConfigurationCache[containerPath]) {
                File.panel.Browser._pipelineConfigurationCache[containerPath] = undefined;
            }
        },

        _pipelineConfigurationCache : {},

        _toggleActions : function(browser, selection) {
            var fileSystem = browser.fileSystem;

            browser.getActions().each(function(action) {
                // 'updateEnabled' is only part of File.panel.Action interface. Quack, quack!
                if (Ext4.isFunction(action.updateEnabled)) {
                    action.updateEnabled(fileSystem, selection);
                }
            });

            LABKEY.Utils.signalWebDriverTest("import-actions-updated", selection.length);
        }
    },

    constructor : function(config) {

        //
        // Check for required configurations
        //
        if (!config.fileSystem) {
            console.error(this.$className, ' requires a \'fileSystem\' for initialization.');
        }

        Ext4.QuickTips.init();

        // Clone the config so we don't modify the original config object
        var _config = Ext4.Object.merge({}, config);

        this.callParent([_config]);

        this.addEvents('folderchange');

        if (this.hasStatePrefix()) {
            Ext4.state.Manager.setProvider(new Ext4.state.CookieProvider());
        }
        else {
            this.statePrefix = undefined;
        }
    },

    initComponent : function() {

        var fileListTemplate =
            '<tpl for="files">' +
                '<tpl if="xindex &lt; 11">' +
                    '- {.}&lt;br/&gt;' +
                '</tpl>' +
                '<tpl if="xindex == 11">' +
                    '... too many files to display&lt;br/&gt;' +
                '</tpl>' +
            '</tpl>';

        //
        // Configure private members
        //
        Ext4.apply(this, {
            actionsConfig : {},
            actionProviders: {}, // index of Action Providers
            fileProps: [],
            importDataEnabled: true,
            pipelineActions: [], // array of pipeline models that are currently available. See File.data.Pipeline
            STATE_LOCK: false,
            useHistory: this.useHistory && Ext4.supports.History,

            //
            // Message Templates
            //
            longMsgNoSelectionTpl: new Ext4.XTemplate('This action requires selection from this list of file(s):&lt;br/&gt;', fileListTemplate).compile(),
            longMsgEnabledTpl: new Ext4.XTemplate('This action will use the selected file(s):&lt;br/&gt;', fileListTemplate).compile(),
            longMsgNoMultiSelectTpl: new Ext4.XTemplate('This action can only operate on one file at a time from the selected list:&lt;br/&gt;', fileListTemplate).compile(),
            longMsgNoMatchTpl: new Ext4.XTemplate('This action can only operate on this list of file(s):&lt;br/&gt;', fileListTemplate).compile(),

            shortMsgTpl: new Ext4.XTemplate('<span style="margin-left: 5px;" class="labkey-mv">{msg}</span>').compile(),
            shortMsgEnabledTpl: new Ext4.XTemplate('<span style="margin-left:5px;" class="labkey-mv">using {count} out of {total} file(s)</span>').compile()
        });

        Ext4.applyIf(this, {
            gridConfig: {},
            tbarItems: []
        });

        // Initialize the actions that are available
        this.getActions();

        this.items = this.getItems();

        this.callParent();

        // Attach history
        if (this.useHistory) {

            // safety check for now to make sure the browser is in WebDav
            if (LABKEY.ActionURL.getController() !== '_webdav'
                    && LABKEY.ActionURL.getController() !== ''
                    && LABKEY.ActionURL.getController() !== '_webfiles') {
                this.useHistory = false;
                console.warn('File Browser: Using history is only supported in WebDav view at this time.');
            }
            else {
                Ext4.EventManager.on(window, 'popstate', function() {
                    if (!this.STATE_LOCK) {
                        var nodeId = this.fileSystem.changeFromURL(location.pathname, false);
                        this._ensureVisible(nodeId);
                    }
                }, this);
            }
        }

        // Attach listeners
        this.on('folderchange', this.onFolderChange, this);

        this._initFolderOffset(this.fileSystem.getOffsetURL());

        if (!this.showFolderTreeOnly) {
            this.updateActions();
        }

        if (this.showToolbar) {
            this.configureToolbar();
        }
    },

    /**
     * Ensures initialized actions. Returns the set of actions
     * @returns {Object}
     */
    getActions : function() {
        if (!this.actionsMap) {
            this.actionsMap = {};

            this.actionsMap.parentFolder = Ext4.create('File.panel.Action', {
                text: 'Parent Folder',
                hardText: 'Parent Folder',
                itemId: 'parentFolder',
                tooltip: 'Navigate to parent folder',
                fontCls: 'fa-arrow-up',
                handler: this.onNavigateParent,
                actionType: File.panel.Action.Type.NOMIN,
                scope: this,
                hideText: true
            });

            this.actionsMap.refresh = Ext4.create('File.panel.Action', {
                text: 'Refresh',
                hardText: 'Refresh',
                itemId: 'refresh',
                tooltip: 'Refresh the contents of the current folder',
                fontCls: 'fa-refresh',
                handler : this.onRefresh,
                actionType : File.panel.Action.Type.NOMIN,
                scope: this,
                hideText: true
            });

            this.actionsMap.createDirectory = Ext4.create('File.panel.Action', {
                text: 'Create Folder',
                hardText: 'Create Folder',
                itemId: 'createDirectory',
                tooltip: 'Create a new folder on the server',
                fontCls: 'fa-folder',
                stacked: true,
                stackedCls: 'fa-plus labkey-fa-plus-folder',
                handler : this.onCreateDirectory,
                actionType : File.panel.Action.Type.NOMIN,
                scope: this,
                hideText: true
            });

            this.actionsMap.download = Ext4.create('File.panel.Action', {
                text: 'Download',
                hardText: 'Download',
                itemId: 'download',
                tooltip: 'Download the selected files or folders',
                fontCls: 'fa-download',
                disabled: true,
                handler: this.onDownload,
                actionType: File.panel.Action.Type.ATLEASTONE,
                scope: this,
                hideText: true
            });

            this.actionsMap.viewFile = Ext4.create('File.panel.Action', {
                text: 'View File',
                hardText: 'View File',
                itemId: 'viewFile',
                tooltip: 'View file in new window',
                disabled: true,
                handler: this.onViewFile,
                actionType : File.panel.Action.Type.ONLYONE,
                actionItemType : File.panel.Action.ItemType.ONLY_FILE,
                scope: this
            });

            this.actionsMap.deletePath = Ext4.create('File.panel.Action', {
                text: 'Delete',
                hardText: 'Delete',
                itemId: 'deletePath',
                tooltip: 'Delete the selected files or folders',
                fontCls: 'fa-trash-o',
                handler: this.onDelete,
                actionType : File.panel.Action.Type.ATLEASTONE,
                scope: this,
                disabled: true,
                hideText: true,
                shouldDisable : function(fileSystem, record) {
                    return !fileSystem.canDelete(record);
                }
            });

            this.actionsMap.renamePath = Ext4.create('File.panel.Action', {
                text: 'Rename',
                hardText: 'Rename',
                itemId: 'renamePath',
                tooltip: 'Rename the selected file or folder',
                fontCls: 'fa-pencil',
                handler : this.onRename,
                actionType : File.panel.Action.Type.ONLYONE,
                scope: this,
                disabled: true,
                hideText: true,
                shouldDisable : function(fileSystem, record) {
                    return !fileSystem.canMove(record);
                }
            });

            this.actionsMap.movePath = Ext4.create('File.panel.Action', {
                text: 'Move',
                hardText: 'Move',
                itemId: 'movePath',
                tooltip: 'Move the selected file or folder',
                fontCls: 'fa-sign-out',
                handler : this.onMovePath,
                actionType : File.panel.Action.Type.ATLEASTONE,
                scope: this,
                disabled: true,
                hideText: true
            });

            this.actionsMap.help = Ext4.create('File.panel.Action', {
                text: 'Help',
                hardText: 'Help',
                itemId: 'help',
                scope: this
            });

            this.actionsMap.showHistory = Ext4.create('File.panel.Action', {
                text: 'Show History',
                hardText: 'Show History',
                itemId: 'showHistory',
                scope: this
            });

            if (!this.disableFileUpload) {
                this.actionsMap.upload = Ext4.create('File.panel.Action', {
                    text: 'Upload Files',
                    hardText: 'Upload Files',
                    itemId: 'upload',
                    fontCls: 'fa-file',
                    stacked: true,
                    stackedCls: 'fa-arrow-up labkey-fa-upload-files',
                    enableToggle: true,
                    pressed: this.showUpload && this.expandUpload,
                    handler : this.onUpload,
                    scope: this,
                    tooltip: 'Upload files or folders from your local machine to the server'
                });
            }

            this.actionsMap.folderTreeToggle = Ext4.create('File.panel.Action', {
                text: 'Toggle Folder Tree',
                hardText: 'Toggle Folder Tree',
                itemId: 'folderTreeToggle',
                enableToggle: true,
                fontCls: 'fa-sitemap',
                tooltip: 'Show or hide the folder tree',
                hideText: true,
                handler : function() { this.tree.toggleCollapse(); },
                actionType : File.panel.Action.Type.NOMIN,
                scope: this
            });

            this.actionsMap.importData = Ext4.create('File.panel.Action', {
                text: 'Import Data',
                hardText: 'Import Data',
                itemId: 'importData',
                handler: this.onImportData,
                fontCls: 'fa-database',
                tooltip: 'Import data from files into the database, or analyze data files',
                actionType : File.panel.Action.Type.NOMIN,
                scope: this
            });

            this.actionsMap.customize = Ext4.create('File.panel.Action', {
                text: 'Admin',
                hardText: 'Admin',
                itemId: 'customize',
                fontCls: 'fa-cog',
                tooltip: 'Configure the buttons shown on the toolbar',
                actionType: File.panel.Action.Type.NOMIN,
                handler: this.showAdminWindow,
                scope: this
            });

            this.actionsMap.editFileProps = Ext4.create('File.panel.Action', {
                text: 'Edit Properties',
                hardText: 'Edit Properties',
                itemId: 'editFileProps',
                fontCls: 'fa-wrench',
                tooltip: 'Edit properties on the selected file(s)',
                actionType: File.panel.Action.Type.ATLEASTONE,
                handler: this.onEditFileProps,
                disabled : true,
                hideText: true,
                scope: this
            });

            this.actionsMap.emailPreferences = Ext4.create('File.panel.Action', {
                text: 'Email Preferences',
                hardText: 'Email Preferences',
                itemId: 'emailPreferences',
                fontCls: 'fa-envelope',
                tooltip: 'Configure email notifications on file actions.',
                hideText: true,
                actionType: File.panel.Action.Type.NOMIN,
                handler: this.onEmailPreferences,
                scope: this
            });

            this.actionsMap.auditLog = Ext4.create('File.panel.Action', {
                text: 'Audit History',
                hardText: 'Audit History',
                itemId: 'auditLog',
                fontCls: 'fa-users',
                tooltip: 'View the files audit log for this folder.',
                actionType : File.panel.Action.Type.NOMIN,
                handler : function() {
                    window.location = LABKEY.ActionURL.buildURL('filecontent', 'showFilesHistory', this.containerPath);
                },
                scope: this
            });

            this.actionsMap.manage = Ext4.create('File.panel.Action', {
                text: 'Manage',
                hardText: 'Manage',
                itemId: 'manage',
                fontCls: 'fa-archive',
                tooltip: 'Use the file manager for more advanced actions',
                actionType: File.panel.Action.Type.NOMIN,
                handler : function() {
                    window.location = LABKEY.ActionURL.buildURL('filecontent', 'begin', this.containerPath);
                },
                scope: this
            });

            this.actionsMap.createRun = Ext4.create('File.panel.Action', {
                text: 'Create Run',
                hardText: 'Create Run',
                itemId: 'createRun',
                handler: this.onCreateRun,
                fontCls: 'fa-sitemap',
                tooltip: 'Create run with selected files as inputs or outputs',
                actionType: File.panel.Action.Type.ATLEASTONE,
                scope: this
            });

            this.explicitActions = new Ext4.util.MixedCollection();

            if (Ext4.isArray(this.actions)) {
                Ext4.each(this.actions, function(action) {
                    if (Ext4.isString(action)) {
                        if (this.actionsMap[action]) {
                            this.explicitActions.add(action, this.actionsMap[action]);
                        }
                        else if (action === '->') {
                            this.explicitActions.add('tb-separator', '->');
                        }
                        else {
                            console.warn('"' + action + '" is not a valid file browser action');
                        }
                    }
                    else if (action instanceof Ext4.Action) {
                        this.explicitActions.add(action.itemId, action);
                    }
                }, this);
            }
        }

        return this.explicitActions;
    },

    configureToolbar : function() {
        if (this.useServerActions) {
            File.panel.Browser._getPipelineConfiguration(function(json) {
                if (json.config) {
                    // Configure the actions on the toolbar based on whether they should be shown
                    this.initializeToolbar({
                        tbarActions: json.config.tbarActions,
                        actions: json.config.actions
                    });
                }
            }, this.containerPath, this, function(error) {
                this.initializeToolbar({
                    tbarActions: undefined,
                    actions: undefined
                });
            });
        }
        else {
            this.addToolbar(this.getActions().getRange());
        }
    },

    /**
     * Configure all actions according the current pipeline configuration.
     */
    configureActions : function(onComplete, keepGridSelection) {
        if (this.useServerActions) {
            // Whenever actions need to be configured the cache needs to be cleared
            File.panel.Browser._clearPipelineConfiguration(this.containerPath);

            File.panel.Browser._getPipelineConfiguration(function(json) {
                if (json.config) {
                    // Configure the actions on the toolbar based on whether they should be shown
                    this.initializeToolbar({
                        tbarActions: json.config.tbarActions,
                        actions: json.config.actions
                    });
                    this.updateActions(onComplete, keepGridSelection);
                }
                else if (Ext4.isFunction(onComplete)) {
                    onComplete.call(this);
                }
            }, this.containerPath, this);
        }
        else if (Ext4.isFunction(onComplete)) {
            onComplete.call(this);
        }
    },

    initializeToolbar : function(config) {
        if (Ext4.isArray(config)) {
            config = config[0];
        }

        // Need to remove/clean up all actions before re-initializing them below
        this.removeToolbar();

        var actions = this.getActions(),
            tbarConfig = config.tbarActions,
            actionButtons = config.actions,
            buttons = [], i, action,
            reset = false;

        if (Ext4.isArray(tbarConfig)) {
            // initialize only actions specified in these configs
            Ext4.each(tbarConfig, function(config) {
                var action = actions.get(config.id);
                if (action) {
                    action.hideText = config.hideText;
                    action.hideIcon = config.hideIcon;
                }
                else {
                    console.warn('Unable to find action for: ', config.id + '. Skipping configuration.');
                }
            });
        }
        else {
            reset = true;
        }

        // initialize all actions
        actions.each(function(action) {
            if (reset) {
                action.hideText = action.resetProps.hideText;
                action.hideIcon = action.resetProps.hideIcon;
            }
            action.setText(action.hideText ? undefined : action.hardText);
            if (action.hideIcon) {
                action.fontCls = undefined;
            }
        });

        if (tbarConfig) {
            var actionConfig;
            var hiddenActions = [];

            // Iterate across tbarConfig as button ordering is determined by array order
            for (i=0; i < tbarConfig.length; i++) {

                // check map to ensure that we should process this action
                if (actions.get(tbarConfig[i].id)) {
                    actionConfig = tbarConfig[i];

                    // issue 19166
                    if (!(actionConfig.hideText && actionConfig.hideIcon)) {
                        // get the real action
                        action = actions.get(actionConfig.id);
                        if (action) {
                            buttons.push(action);
                        }
                        else {
                            console.warn('Unable to find action:', actionConfig.id);
                        }
                    }
                    else {
                        hiddenActions.push(actionConfig.id);
                    }
                }
            }
        }
        else {
            this.getActions().each(function(action) {
                buttons.push(action);
            });
        }

        this.linkIdMap = {};
        this.hiddenActions = hiddenActions;

        if (Ext4.isArray(actionButtons)) {
            var link, id;
            Ext4.each(actionButtons, function(button) {
                link = button.links[0];

                if (link.display === 'toolbar') {

                    //
                    // Store an id lookup for the component id of this button
                    // based on its provider id
                    //
                    id = Ext4.id();
                    this.linkIdMap[link.id] = id;

                    action = Ext4.create('File.panel.Action', {
                        id: id,
                        providerItemId: link.id,
                        text: link.label,
                        disabled: true,
                        handler: this.executeToolbarAction,
                        scope: this
                    });
                    buttons.push(action);
                }
            }, this);
        }

        this.addToolbar(buttons);
    },

    addToolbar : function(buttons) {
        if (this.getToolbar()) {
            throw 'Unable to add toolbar. Toolbar already in place, consider calling removeToolbar()';
        }

        this.addDocked({
            xtype: 'toolbar',
            itemId: 'actionToolbar',
            dock: 'top',
            items: buttons,
            enableOverflow: true
        });
    },

    getToolbar : function() {
        return this.getComponent('actionToolbar');
    },

    removeToolbar : function() {
        var tb = this.getToolbar();
        if (tb) {
            this.removeDocked(tb);
            this.actionsMap = undefined;
        }
    },

    executeToolbarAction : function(item, e) {
        if (Ext4.isString(item.providerItemId)) {
            var action = this.actionMap[item.providerItemId];

            if (action) {
                this.executeImportAction(action);
            }
        }
    },

    attachPreview : function(id, record) {
        if (this && !this.fileSystem.canRead(record)) {
            return;
        }
        if (record.get('collection')) {
            return;
        }
        var img = Ext4.fly(id, 'previewAnchor');
        if (img) {
            Ext4.create('File.panel.Preview', {
                title: false,
                target: id,
                record: record
            });
        }
    },

    // minor hack call with scope having decorateIcon functions
    iconRenderer: function(value, metadata, record/*, rowIndex, colIndex, store, grid*/) {
        if (!value) {
            if (record.get('collection')) {
                value = 'fa fa-folder-o';
            }
            else {
                var name = record.get('name');
                var i = name.lastIndexOf(".");
                var ext = i >= 0 ? name.substring(i + 1) : name;
                value = File.util.IconUtil.getFontAwesomeIcon(ext);
            }
        }

        value = value + " labkey-file-icon";
        var img = {tag: 'span', 'class': value, id: Ext4.id(null, 'icon')};
        var html = Ext4.DomHelper.markup(img);
        Ext4.defer(this.attachPreview, 10, this, [img.id, record]);
        return html;
    },

    _generateColumns : function(columnNames) {
        // all keys must be lower-case
        var columns = {
            iconfacls: {
                renderer: this.iconRenderer,
                text: '',
                dataIndex: 'iconfacls',
                sortable: !this.bufferFiles,
                width: 25,
                height: 20,
                scope: this
            },
            name: {
                xtype: 'templatecolumn',
                text : 'Name',
                dataIndex: 'name',
                sortable: true,
                height: 20,
                minWidth: 188,
                flex: 3,
                tpl: (
                    '<div height="16px" width="100%">' +
                        '<div style="float: left;"></div>' +
                        '<div style="padding-left: 8px; white-space:normal !important;">' +
                            '<span style="display: inline-block; white-space: nowrap;">{name:htmlEncode}</span>' +
                        '</div>' +
                    '</div>'
                ),
                scope: this
            },
            lastmodified: {
                header: "Last Modified",
                flex: 2,
                dataIndex: 'lastmodified',
                sortable: true,
                hidden: false,
                height: 20,
                renderer: function(value, metaData, record) {
                    return File.panel.Browser.renderTimestamp(value, record && record.get('lastModifiedFormatted'));
                }
            },
            size: {
                header: "Size",
                flex: 1,
                dataIndex: 'size',
                sortable: true,
                hidden: false,
                height: 20,
                renderer: this.gridSizeRenderer,
                align: 'right'
            },
            createdby: {
                header: "Created By",
                flex: 2,
                dataIndex: 'createdby',
                sortable: true,
                hidden: false,
                height: 20,
                renderer: Ext4.htmlEncode
            },
            description: {
                header: "Description",
                flex: 3,
                dataIndex: 'description',
                sortable: true,
                hidden: false,
                height: 20,
                renderer: Ext4.htmlEncode
            },
            actions: {
                header: "Usages",
                flex: 2,
                dataIndex: 'actions',
                sortable: !this.bufferFiles,
                hidden: false,
                height: 20,
                showContextMenu: false,
                renderer: this.usageRenderer
            },
            filelink: {
                header: "Download Link",
                flex: 2,
                dataIndex: 'fileLink',
                sortable: !this.bufferFiles,
                hidden: true,
                showContextMenu: false,
                height: 20
            },
            fileext: {
                header: "File Extension",
                flex: 1,
                dataIndex: 'fileExt',
                sortable: !this.bufferFiles,
                hidden: true,
                height: 20,
                renderer: Ext4.htmlEncode
            },
            absolutepath: {
                header: "Absolute File Path",
                flex: 7,
                dataIndex: 'absolutePath',
                sortable: !this.bufferFiles,
                hidden: true,
                height: 20,
                renderer: Ext4.htmlEncode
            }
        };

        var columnSet = [];
        Ext4.each(columnNames, function(name) {
            if (name) {
                var col = columns[name.toLowerCase()];
                if (col) {
                    columnSet.push(col);
                }
                else {
                    console.warn('column "' + name + '" is not a valid column');
                }
            }
        }, this);
        return columnSet;
    },

    initGridColumns : function() {
        var columnNames,
            includeExtraColumns = true;

        if (Ext4.isArray(this.columns)) {
            columnNames = this.columns;
            includeExtraColumns = false;
        }
        else {
            columnNames = [
                'iconfacls', 'name', 'lastmodified', 'size',
                'createdby', 'description', 'actions', 'fileLink', 'fileExt', 'absolutePath'
            ];
        }

        var columns = this._generateColumns(columnNames);
        this.setDefaultColumns(columns);

        if (includeExtraColumns) {
            File.panel.Browser._getPipelineConfiguration(this._onExtraColumns, this.containerPath, this);
        }

        return columns;
    },

    _onExtraColumns : function(json) {
        var finalColumns = [];

        // initially populate the finalColumns array with the defaults
        var defaultColumns = this.getDefaultColumns();
        var customColumns = json.fileProperties ? json.fileProperties : [], i;

        for (i = 0; i < defaultColumns.length; i++) {
            finalColumns.push(defaultColumns[i]);
        }

        for (i = 0; i < customColumns.length; i++) {
            finalColumns.push({
                header: customColumns[i].label || customColumns[i].name,
                flex: 1,
                dataIndex: customColumns[i].name,
                height: 20,
                hidden: customColumns[i].hidden,
                sortable: false            // sorting of custom file properties are not supported
            });
        }

        // apply the gridConfig metadata, i.e. hidden and sortable state, if it exists
        if (json.config && json.config.gridConfig) {
            var gridConfigColInfo = json.config.gridConfig.columns.map(function(value, index) {
                value.ind = index;
                return value;
            });
            finalColumns = finalColumns.map(function(value, index) {
                value.ind = index;
                return value;
            });
            for (i = 0; i < gridConfigColInfo.length; i++) {
                var index = gridConfigColInfo[i].id - 1;

                if (finalColumns[index]) {
                    finalColumns[index].hidden = gridConfigColInfo[i].hidden;
                    finalColumns[index].sortable = gridConfigColInfo[i].sortable;
                    finalColumns[index].position = gridConfigColInfo[i].ind;

                    if (!json.canSeeFilePaths && 'absolutePath' === finalColumns[index].dataIndex) {
                        finalColumns[index].hidden = true;    // Hide if user can't see file paths, even if customization showed it
                    }
                }
            }
            if (gridConfigColInfo.length > 0) {
                finalColumns.sort(function(a, b) {
                    if (a.position !== undefined && b.position !== undefined)
                        return a.position - b.position;
                    else if (a.position !== undefined)
                        return -1;
                    else if (b.position !== undefined)
                        return 1;
                    return a.ind - b.ind;
                })
            }
        }

        this.setDefaultColumns(finalColumns);
        this.setExtraColumns(customColumns);
    },

    setFileObjects : function(fileObjects) {
        this.fileObjects = fileObjects;
    },

    getFileObjects : function() {
        if (this.fileObjects) {
            return this.fileObjects.slice(0);
        }
    },

    setExtraColumns : function(extraColumns) {
        this.extraColumns = extraColumns.slice(0);
        this.fireEvent('columnchange', this.onColumnChange(this.getColumns()));
    },

    getExtraColumns : function() {
        if (this.extraColumns) {
            return this.extraColumns.slice(0);
        }
        return [];
    },

    getExtraColumnNames : function() {
        return Ext4.Array.pluck(this.getExtraColumns(), 'name');
    },

    setDefaultColumns : function(defaultColumns) {
        this.defaultColumns = defaultColumns.slice(0);
    },

    getDefaultColumns : function() {
        if (this.defaultColumns) {
            return this.defaultColumns.slice(0);
        }
    },

    getColumns : function() {
        return this.getDefaultColumns();
    },

    onColumnChange : function(allTheColumns) {
        if (this.getGrid()) {
            this.getGrid().reconfigure(this.getGrid().getStore(), allTheColumns); // REMEMBER: Check if passing in the store fires reload
        }
    },

    getItems : function() {
        // TODO: Separate initial loading from tree impl, requires handing through more generic model to onFolderChange()
        var items = [this.getFolderTreeCfg()];

        if (!this.showFolderTreeOnly) {
            items.push(this.getGridCfg());

            if (this.showUpload === true) {
                items.push(this.getUploadPanel());
            }

            if (this.showDetails === true) {
                items.push(this.getDetailPanel());
            }
        }

        items.push(this.getFileDeleteProgressWindow())

        return items;
    },

    getFileStore : function() {

        if (this.fileStore) {
            return this.fileStore;
        }

        var storeConfig = {
            model : this.fileSystem.getModel(),
            proxy : this.fileSystem.getProxyCfg('json', {
                collections: this.listDirectories
            })
        };

        if (this.bufferFiles) {
            Ext4.apply(storeConfig, {
                remoteSort : true,
                buffered : true,
                leadingBufferZone : 300,
                pageSize : 200,
                purgePageCount : 0
            });
        }

        Ext4.apply(storeConfig.proxy.extraParams, {
            paging : this.bufferFiles
        });

        this.fileStore = Ext4.create('File.store.GridStore', storeConfig);

        this.on('folderchange', this.updateGridProxy, this);

        //
        // 'load' only works on non-buffered stores
        //
        if (this.useServerFileProperties) {
            this.fileStore.on(this.bufferFiles ? 'prefetch' : 'load', this.attachCustomFileProperties, this);
        }

        this.fileStore.on('load', function() {
            this.onSelection(this.getGrid(), this.getGridSelection());
        }, this, {single: true});
        if (!this.showFolderTreeOnly) {
            this.fileStore.on('beforeload', function() {
                this.getGrid().setLoading(true);
            }, this);
            this.fileStore.on('load', function() {
                this.getGrid().setLoading(false);
            }, this);
        }
        this.fileStore.on('refresh', function(store) {
            LABKEY.Utils.signalWebDriverTest("file-list-updated", store.getTotalCount());
        }, this);

        return this.fileStore;
    },

    attachCustomFileProperties : function() {

        if (this.isWebDav) {
            return;
        }

        //Copied array so as not to be include name/Row Id in extra columns
        var extraColumnNames = this.getExtraColumnNames();

        // Formerly we did selectRows on Exp.Data here and asked for columns Run and Flag/Comment. But those were not used by the processing
        Ext4.Ajax.request({
            url: LABKEY.ActionURL.buildURL('fileContent', 'getCustomProperties.api', undefined, {
                customProperties: extraColumnNames
            }),
            success: LABKEY.Utils.getCallbackWrapper(function(data) {
                if (data)
                    this.processCustomFileProperties(data.rows, extraColumnNames);
            }),
            scope: this
        });
    },

    processCustomFileProperties : function(rows, extraColumnNames) {
        this.setFileObjects(rows);
        var propName, rec, recId, idx, values, value, cell, fileStore = this.getFileStore();

        Ext4.each(rows, function(row) {
            idx = fileStore.findExact('dataFileUrl', row.dataFileUrl);

            if (idx >= 0) {
                rec = fileStore.getAt(idx);
                recId = rec.get('id');
                propName = this.fileProps[recId];
                if (!propName) {
                    propName = {};
                }

                values = {};
                Ext4.each(extraColumnNames, function(columnName) {

                    cell = row[columnName];
                    value = Ext4.htmlEncode(cell.displayValue ? cell.displayValue : cell.value);

                    if (cell.url && value) {
                        value = "<a href='" + cell.url + "'>" + value + "</a>";
                    }

                    values[columnName] = value;
                    propName[columnName] = cell.value;

                }, this);
                rec.set(values);

                propName.rowId = row.rowId;
                propName.name = row.name;
                this.fileProps[recId] = propName;
            }
        }, this);
    },

    updateGridProxy : function() {
        if (!this.gridTask) {
            this.gridTask = new Ext4.util.DelayedTask(function() {
                if (this.getGrid()) {
                    this.getGrid().getSelectionModel().select([]);
                }
                var fileStore = this.getFileStore();
                fileStore.getProxy().url = this.getFolderURL();
                fileStore.load();
            }, this);
        }
        this.gridTask.delay(50);
    },

    getBaseURL : function() {
        return this.fileSystem.getBaseURL();
    },

    getFolderURL : function() {
        return this.fileSystem.concatPaths(this.fileSystem.getContextBaseURL(), this.getFolderOffset());
    },

    getFolderOffset : function() {
        return this.rootOffset;
    },

    getFullFolderOffset: function() {
        if (!this.fileSystem || !this.fileSystem.baseUrl)
            return this.rootOffset;

        // Issue 31892: Contents of subfolders not always displayed in Files web part
        // file root might be configured at child or sibling node of @files or @pipeline
        // The path parameter pass in api call together with container needs to have the full relative path of the directory, not just the directory name
        if (this.fileSystem.baseUrl.indexOf(this.fileSystem.containerPath) !== 0)
            return this.rootOffset;

        var relativePath = this.fileSystem.baseUrl.replace(this.fileSystem.containerPath, '');

        var prefixes = ['filesets', 'files', 'pipeline', 'wiki', 'cloud']; //filesets needs to be before files since it contains 'files' substring
        Ext4.each(prefixes, function(prefix) {
            var found = false;
            if (relativePath.indexOf('%40' + prefix) === 0)
            {
                relativePath = relativePath.replace('%40' + prefix, '');
                found = true;
            }
            else if (relativePath.indexOf('/%40' + prefix) === 0)
            {
                relativePath = relativePath.replace('/%40' + prefix, '');
                found = true;
            }
            if (found)
                return false; //break loop
        });

        if (relativePath && relativePath !== '/') {
            var rootOffset = this.rootOffset;
            if (Ext4.String.endsWith(relativePath, '/'))
                relativePath = relativePath.substring(0, relativePath.length - 1);     // strip trailing '/'
            if (rootOffset.indexOf('/') === 0)
                rootOffset = rootOffset.substring(1);                               // strip leading '/'
            return relativePath + '/' + rootOffset;

        }
        return this.rootOffset;
    },

    getCurrentDirectory : function() {
        return this.fileSystem.concatPaths(this.fileSystem.getBaseURL(), this.getFolderOffset());
    },

    /**
     * @private
     * Initializes the rootOffset property based on the current fileSystem configuration.
     * @param {string} offsetPath - The path offset from the root
     */
    _initFolderOffset : function(offsetPath) {
        // Replace the base URL so only offsets are used
        var path = offsetPath.replace(this.fileSystem.getBaseURL(), this.folderSeparator);

        // If we don't go anywhere, don't fire a folder change
        if (this.rootOffset !== path) {
            this.rootOffset = path;
        }
    },

    setFolderOffset : function(offsetPath, model, skipHistory) {

        var oldRootOffset = this.rootOffset;

        this._initFolderOffset(offsetPath);

        // if the offset changes, fire a folder change
        if (oldRootOffset !== this.rootOffset) {
            this.fireEvent('folderchange', this.rootOffset, model, offsetPath);

            if (this.useHistory && skipHistory !== true) {
                history.pushState(undefined, this.rootOffset, this.fileSystem.changeOffsetURL(this.rootOffset));
            }
        }

        if (!this.showFolderTreeOnly) {
            this.updateActions();
        }
    },

    getFolderTreeStoreCfg : function(configs) {
        return Ext4.apply({}, configs, {
            model : this.fileSystem.getModel('xml'),
            proxy : this.fileSystem.getProxyCfg('xml'),
            root : {
                text : this.fileSystem.rootName,
                // name property used by details panel template
                name : this.fileSystem.rootName,
                id : this.fileSystem.getBaseURL(),
                // uri property used by details panel template
                uri : this.fileSystem.getAbsoluteURL(),
                expanded : true,
                cls : 'fileset-root-node', // for selenium testing
                icon : LABKEY.contextPath + '/_images/labkey.png'
            },
            sorters: [{
                sorterFn: function (o1, o2) {
                    // Issue 43342 - do a case-insensitive sort
                    return o1.get('name').localeCompare(o2.get('name'), undefined, { sensitivity: 'base' });
                }
            }]
        });
    },

    onShowHidden : function(s, node) {
        if (node && node.data && Ext4.isString(node.data.name)) {
            if (node.data.name.indexOf('.') === 0) {
                return false;
            }
        }
    },

    getFolderTreeCfg : function() {
        var me = this;
        var listeners = {
            load: {
                fn : function(treeStore) {
                    // skip child container nodes for customize files page
                    if (me.showFolderTreeOnly)
                    {
                        var containerPath = LABKEY.ActionURL.encodePath(LABKEY.container.path);
                        treeStore.filterBy(function(record) {
                            var id = record.get('id');
                            if (id === containerPath || id === containerPath + '/') // root: current container
                                return true;
                            else if (id.indexOf(containerPath + '/%40') === 0) // if any of @files, @filesets, @pipeline, @wiki, @cloud
                                return true;

                            return false; // filter out child containers
                         }, treeStore, true);

                        treeStore.getRootNode().expand(); // root is collapsed after filtering, re-expand
                    }

                    var nodeId;

                    this.loadRootNode(treeStore, function() {
                        if (!Ext4.isEmpty(this.startDirectory)) {
                            nodeId = this.fileSystem.getBaseURL() + this.startDirectory;

                            if (this.hasStatePrefix()) {
                                Ext4.state.Manager.clear(this.statePrefix + '.currentDirectory');
                            }
                        }
                        else if (this.hasStatePrefix()) {
                            // Retrieve the last visited folder from the container cookie
                            var startFolder = Ext4.state.Manager.get(this.statePrefix + '.currentDirectory');
                            if (startFolder) {
                                nodeId = startFolder;
                            }
                        }
                        else {
                            nodeId = this.fileSystem.getOffsetURL();
                        }

                        if (!nodeId) {
                            nodeId = this.folderSeparator;
                        }

                        this._ensureVisible(nodeId);
                    }, this);
                },
                single: true
            },
            scope: this
        };

        if (!this.showHidden) {
            Ext4.apply(listeners, {
                beforeappend: this.onShowHidden
            });
        }

        this.on('folderchange', this.expandPath, this);

        var store = Ext4.create('Ext.data.TreeStore', this.getFolderTreeStoreCfg({
            listeners: listeners
        }));

        var options = Ext4.apply({}, this.folderTreeOptions, {
            hidden: false,
            collapsed: false
        });

        if (!this.tree) {
            this.tree = Ext4.create('Ext.tree.Panel', {
                itemId: 'treenav',
                region: 'west',
                cls: 'themed-panel treenav-panel',
                width: options.width ? options.width : 225,
                store: store,
                hidden: options.hidden,
                collapsed: options.collapsed,
                collapsible: !this.showFolderTreeOnly,
                collapseMode: 'mini',
                split: !this.showFolderTreeOnly,
                useArrows: !this.showFolderTreeOnly,
                border: false,
                listeners: {
                    select: this.onTreeSelect,
                    afterrender: function(tree) {
                        if (tree.body) {
                            tree.body.set({'tabIndex': -1});
                        }
                        const view = tree.getView();
                        if (view && view.el) {
                            view.el.set({'tabIndex': 0});
                        }
                    },
                    scope: this
                }
            });
        }
        return this.tree;
    },

    /**
     * This makes a separate request for the root node's metadata.
     */
    loadRootNode : function(treeStore, callback, scope) {

        var operation = new Ext4.data.Operation({
            action: 'read',
            params: {
                depth: 0 // only the root node result
            }
        });
        var isWebDav = this.isWebDav;
        treeStore.getProxy().read(operation, function(s) {

            if (s.success) {
                treeStore.getRootNode().set('options', s.resultSet.records[0].get('options'));
            }
            else if (!isWebDav && s.error && s.error.status === 404) {
                Ext4.Msg.alert("Error", "File root directory configured for this web part could not be found.");
            }

            if (this.showUpload) {
                this.getUploadPanel().onLoad();
            }

            if (Ext4.isFunction(callback)) {
                callback.call(scope || this);
            }
        }, this);
    },

    /**
     * Helper method to ensure that the ID is wrapped by this.folderSeparator on either side. Tree nodes require this.
     * @param id
     * @returns {String}
     */
    ensureNodeId : function(id) {
        var _id = id, sep = this.folderSeparator;
        if (_id[0] != sep)
            _id = sep + _id;
        if (_id[_id.length-1] != sep)
            _id += sep;
        return _id;
    },

    /**
     * Ensures the visibility of a node with 'id'. This will recurse down the folder tree
     * expanding until that node is found. If it is not found, it will stop at the closest parent.
     * @param id
     * @param {boolean} _recurse - private variable for recursion
     * @private
     */
    _ensureVisible : function(id, _recurse) {
        if (!this.expandToOffset) {
            return;
        }
        if (_recurse !== true) {
            this.lockState();
        }
        else if (!this.STATE_LOCK) {
            throw '_ensureVisible() was called during another recursion.';
        }

        var nodeId = this.ensureNodeId(id),
            tree = this.tree,
            node = tree.getView().getTreeStore().getRootNode().findChild('id', nodeId, true),
            path;

        if (node) {
            if (!node.isLeaf()) {
                path = this.vStack.pop();
                if (path) {
                    if (tree.getSelectionModel().isSelected(node)) {
                        // degenerate case
                        this.unlockState(true /* refresh */);
                    }
                    else {
                        tree.getView().getTreeStore().on('load', function() {
                            this._ensureVisible(path, true /* _recurse */);
                        }, this, {single: true});

                        tree.getSelectionModel().select(node);
                    }
                }
                else {
                    tree.getSelectionModel().select(node);
                    this.unlockState();
                }
            }
            // else, it is a leaf. return
        }
        else {
            // couldn't find the node
            path = this.fileSystem.getParentPath(nodeId);

            // see if the nodeId is a direct child of root
            if (path == this.folderSeparator) {
                this.unlockState(true /* refresh */);
                // update actions on Files web part load
                if (!this.isWebDav && this.tree && this.tree.getStore()) {
                    var root = this.tree.getStore().getRootNode();
                    this.onFolderChange(null, root);
                }
            }
            else {
                // otherwise, prepare to recursively ensure visibility
                if (nodeId.length > 0 && nodeId.substring(nodeId.length-1) !== this.folderSeparator) {
                    nodeId += this.folderSeparator;
                }

                this.vStack.push(nodeId);
                this._ensureVisible(path, true /* _recurse */);
            }
        }
    },

    lockState : function() {
        if (!this.STATE_LOCK) {
            this.tree.getEl().mask();
            this.getFileStore().LOCKED = true;
            this.STATE_LOCK = true;
            this.vStack = [];
        }
        else {
            throw 'File Browser: Unable to lock state. Already locked.';
        }
    },

    // clean up once initial folder selection has finished
    unlockState : function(refresh) {
        if (this.STATE_LOCK) {
            this.tree.getEl().unmask();
            this.getFileStore().LOCKED = false;
            this.STATE_LOCK = false;
            this.vStack = undefined;

            if (this.lastSelectedNode) {
                this.changeFolder(this.lastSelectedNode, true /* skipHistory */);
                this.lastSelectedNode = undefined;
            }

            if (refresh === true) {
                this.onRefresh();
            }
        }
        else {
            throw 'File Browser: Unable to unlock state. Already unlocked.';
        }
    },

    expandPath : function(p, model) {
        var path = this.ensureNodeId(model.data.id),
            treeView = this.tree.getView();

        var idx = treeView.getStore().find('id', path);
        if (idx) {
            var rec = treeView.getStore().getAt(idx);
            if (rec) {
                treeView.expand(rec);
                this.tree.getSelectionModel().select(rec, false, true);
            }
        }
    },

    onTreeSelect : function(selModel, rec) {
        this.lastSelectedNode = rec;
        if (this.STATE_LOCK) {
            this.tree.getView().expand(rec);
        }
        else {
            this.changeFolder(rec, false);
            this.tree.getView().expand(rec);
        }
    },

    getGrid : function() {
        if (this.grid) {
            return this.grid;
        }
    },

    getGridSelection : function() {
        var grid = this.getGrid();
        var selection = [];
        if (grid) {
            selection = grid.getSelectionModel().getSelection();
        }
        return selection;
    },

    /**
     * updateActions will request the set of actions available from both the server and the pipeline
     * Note: You should probably consider calling configureActions instead
     */
    updateActions : function(onComplete, keepGridSelection) {
        if (this.isPipelineRoot && this.useServerActions) {
            var actionsReady = false,
                pipelineReady = false,
                actions,
                me = this;

            var check = function() {
                if (actionsReady && pipelineReady) {
                    me.updatePipelineActions(actions, onComplete, keepGridSelection);
                }
            };

            var actionCb = function(response) {
                var o = Ext4.decode(response.responseText);
                actions = o.success ? o.actions : [];
                actionsReady = true;
                check();
            };

            var pipeCb = function(json) {
                me.configureActionConfigs(json);
                pipelineReady = true;
                check();
            };

            File.panel.Browser._getActions(actionCb, this.containerPath, this);
            File.panel.Browser._getPipelineConfiguration(pipeCb, this.containerPath, this);
        }
        else {
            this.updatePipelineActions([], onComplete);
        }
    },

    // worst named method ever
    configureActionConfigs : function(json) {
        var actionConfigs = json.config.actions;

        if (actionConfigs) {
            this.importDataEnabled = json.config.importDataEnabled ? true : false;

            for (var i=0; i < actionConfigs.length; i++) {
                this.actionsConfig[actionConfigs[i].id] = Ext4.create('File.data.PipelineAction', actionConfigs[i]);
            }
        }

        var importData = this.getActions().get('importData');
        if (importData) {
            if (!this.importDataEnabled && !this.adminUser) {
                importData.hide();
            }
            else {
                importData.show();
            }
        }
    },

    updatePipelineActions : function(actions, onComplete, keepGridSelection) {

        this.pipelineActions = []; // reset pipeline actions
        this.actionMap = {};
        this.actionProviders = {};

        if ((this.importDataEnabled || this.adminUser) && !Ext4.isEmpty(actions)) {
            var pipelineActions = File.data.Pipeline.parseActions(actions);
            var pa, config, providerId, link, enabled;

            for (var i=0; i < pipelineActions.length; i++) {

                pa = pipelineActions[i];
                link = pa.getLink();
                enabled = false;

                if (link) {

                    providerId = pa.get('groupId');
                    config = this.actionsConfig[providerId];

                    if (link.href) {
                        var display = 'enabled';
                        if (config) {
                            var linkConfig = config.getLink(link.id);
                            if (linkConfig) {
                                display = linkConfig.display;
                            }
                        }

                        //
                        // Set the actions enabled state
                        //
                        enabled = display !== 'disabled';
                        pa.data.link.enabled = enabled;
                    }

                    // 24432: Admins see allowed to perform all actions regardless
                    // of whether they are marked as enabled/disabled
                    if (this.adminUser || enabled) {
                        this.pipelineActions.push(pa);
                        this.actionMap[pa.getId()] = pa;

                        if (!this.actionProviders[providerId]) {
                            this.actionProviders[providerId] = {
                                label: pa.get('groupLabel'),
                                actions: []
                            }
                        }

                        this.actionProviders[providerId].actions.push(pa);
                    }
                }
                else {
                    console.warn('improperly configured pipeline action (id):', pa.id);
                }
            }
        }

        if (!keepGridSelection)
            this.clearGridSelection();

        if (Ext4.isFunction(onComplete)) {
            onComplete.call(this);
        }
    },

    onCreateRun : function() {

        var radios = [{
            xtype: 'radio',
            labelSeparator: '',
            boxLabel: 'Inputs',
            name: 'data',
            inputValue: 'dataInputs',
            width : '100%',
            validateOnChange: false,
            validateOnBlur: false,
            checked: true
        },{
            xtype: 'radio',
            labelSeparator: '',
            boxLabel: 'Outputs',
            name: 'data',
            inputValue: 'dataOutputs',
            width : '100%',
            validateOnChange: false,
            validateOnBlur: false
        }];

        var radioGroup = {
            xtype: 'radiogroup',
            fieldLabel: "Create a new run with the selected files as inputs or outputs.",
            tooltip: "This will use the selected file(s) in a new sample derivation run.",
            columns: 1,
            labelSeparator: '',
            items: radios,
            labelWidth: 350,
            bodyStyle: 'margin-bottom: 4px;',
            validateOnChange: false,
        };

        var actionPanelId = Ext4.id();
        var items = [{
            xtype: 'form',
            id: actionPanelId,
            bodyStyle: 'padding: 10px;',
            labelAlign: 'left',
            itemCls: 'x-check-group',
            items: [radioGroup],
            bodyPadding: 10,
            margin: '5px 5px 10px 5px'
        }];

        var win = Ext4.create('Ext.Window', {
            title: 'Create Run',
            cls: 'data-window',
            width: 725,
            minHeight: 100,
            maxHeight: 500,
            autoScroll: true,
            closeAction: 'destroy',
            modal: true,
            items: items,
            autoShow: true,
            buttons: [{
                text: 'Cancel',
                handler: function() {
                    win.close();
                },
                scope: this
            },{
                text: 'Create Run',
                handler: function() {
                    this.submitCreateRunForm(Ext4.getCmp(actionPanelId));
                    win.close();
                },
                scope: this
            }]
        });
    },

    onImportData : function() {

        //
        // Build up an array of actions which are grouped by Provider
        // These are then handed to a form to be rendered
        //
        var pa, alreadyChecked = false, radios,
            provider, actions = [],
            actionMap = {}, hasAdmin = false, link, label, enabled;

        //
        // make sure we've processed the current selection
        // ensureSelection()
        //
        this.onSelection(this.getGrid(), this.getGridSelection());

        //
        // Iterator over the action providers building the set of radios
        //
        Ext4.iterate(this.actionProviders, function(ag, provider) {
            pa = provider.actions[0];
            radios = [];

            Ext4.each(provider.actions, function(action) {

                link = action.getLink();
                enabled = action.getEnabled();

                if (link.href && (link.enabled || this.adminUser)) {
                    label = link.text;

                    //
                    // Administrators always see all actions
                    //
                    if (!link.enabled && this.adminUser) {
                        label = label.concat(' <span class="labkey-error">*</span>');
                        hasAdmin = true;
                    }

                    actionMap[action.getId()] = action;

                    radios.push({
                        xtype: 'radio',
                        checked: enabled && !alreadyChecked,
                        disabled: !enabled,
                        labelSeparator: '',
                        boxLabel: label,
                        name: 'importAction',
                        inputValue: action.getId(),
                        width : '100%',
                        validateOnChange: false,
                        validateOnBlur: false
                    });

                    if (enabled) {
                        alreadyChecked = true;
                    }
                }

            }, this);

            actions.push({
                xtype: 'radiogroup',
                fieldLabel: provider.label + '<br>' + pa.getShortMessage(),
                tooltip: pa.getLongMessage(),
                minHeight: 40,
                columns: 1,
                labelSeparator: '',
                items: radios,
                labelWidth: 275,
                paEnabled: pa.getEnabled(),
                disabled: !pa.getEnabled(),
                disabledCls: 'import-provider',
                bodyStyle: 'margin-bottom: 4px;',
                validateOnChange: false,
                listeners: {
                    render: {
                        fn: function(rg) {
                            var label = rg.getEl().down('label'),
                                icon = rg.paEnabled ? 'info.png' : 'warning-icon-alt.png';

                            if (label) {
                                label.createChild({
                                    tag: 'img',
                                    src: LABKEY.contextPath + '/_images/' + icon,
                                    style: 'margin-bottom: 0px; margin-left: 8px; padding: 0px;',
                                    'data-qtip': rg.tooltip,
                                    width: 12,
                                    height: 12
                                });
                            }
                        },
                        scope: this
                    }
                }
            });

        }, this);

        var actionPanelId = Ext4.id();

        var items = [{
            xtype: 'form',
            id: actionPanelId,
            bodyStyle: 'padding: 10px;',
            labelAlign: 'left',
            itemCls: 'x-check-group',
            items: actions
        }];

        if (hasAdmin) {
            items.push({
                html: 'Actions marked with an asterisk <span class="labkey-error">*</span> are only visible to Administrators.',
                bodyStyle: 'padding: 10px',
                border: false
            });
        }

        var win = Ext4.create('Ext.Window', {
            title: 'Import Data',
            cls: 'data-window',
            width: 725,
            minHeight: 200,
            maxHeight: 500,
            autoScroll: true,
            closeAction: 'destroy',
            modal: true,
            items: items,
            autoShow: true,
            buttons: [{
                text: 'Cancel',
                handler: function() {
                    win.close();
                },
                scope: this
            },{
                text: 'Import',
                handler: function() {
                    this.submitForm(Ext4.getCmp(actionPanelId), actionMap);
                    win.close();
                },
                scope: this
            }]
        });
    },

    submitForm : function(panel, actionMap) {
        // client side validation
        var selection = panel.getForm().getValues();
        var action = actionMap[selection.importAction];

        if (Ext4.isObject(action)) {
            this.executeImportAction(action);
        }
        else {
            console.warn('failed to find action for submission.');
        }
    },

    getFileRelativePath : function(path) {
        return path.split('%40files').pop();
    },

    submitCreateRunForm : function(panel) {
        // client side validation
        var selection = panel.getForm().getValues();
        var param = selection.data;

        var files = this.getGridSelection();

        // Right now we're just handling one editor. runEditors will always be defined at this point, checking out of
        // abundance of caution.
        var url = this.runEditors ? Object.values(this.runEditors)[0] : '';  

        if (files.length === 0) {
            window.location = url;
        }
        else {
            var fileString ="";
            var failed = false;
            for (var j = 0; j < files.length; j++) {
                if (fileString) {
                    fileString += ';';
                }
                if (files[j].data.collection) {
                    failed = true;
                    LABKEY.Utils.alert("Unsupported operation", "Directory selection is not supported for run creation. " +
                            "Please select files only.");
                    break;
                }

                fileString += this.getFileRelativePath(files[j].id);
            }
            if (!failed) {
                var loc = new URL(url, LABKEY.ActionURL.getBaseURL());
                loc.searchParams.append(param, fileString);
                window.location = loc;
            }
        }
    },

    executeImportAction : function(action) {
        if (action) {
            var selections = this.getGridSelection();
            var link = action.getLink();

            //
            // if there are no selections, treat as if all are selected
            //
            var noSelection = selections.length == 0;
            if (noSelection) {
                var store = this.getGrid().getStore();
                selections = store.getRange(0, store.getCount()-1);
            }

            if (link && link.href) {
                if (selections.length == 0) {
                    Ext4.Msg.alert("Execute Action", "There are no files selected");
                    return false;
                }

                var form = document.createElement("form");
                form.setAttribute("method", "post");
                form.setAttribute("action", link.href);

                for (var i=0; i < selections.length; i++)
                {
                    var files = action.getFiles();
                    // Track if the selected file is a valid input
                    var foundMatch = false;
                    for (var j = 0; j < files.length; j++)
                    {
                        if (files[j] === selections[i].data.name)
                        {
                            var fileField = document.createElement("input");
                            fileField.setAttribute("type", "hidden");
                            fileField.setAttribute("name", "file");
                            fileField.setAttribute("value", selections[i].data.name);
                            form.appendChild(fileField);
                            foundMatch = true;
                            break;
                        }
                    }
                    if (!foundMatch && !noSelection)
                    {
                        Ext4.Msg.alert("Execute Action", "The file '" + Ext4.htmlEncode(selections[i].data.name) + "' is not a valid input for " + action.data.groupLabel);
                        return false;
                    }
                }
                var hiddenField = document.createElement("input");
                hiddenField.setAttribute("type", "hidden");
                hiddenField.setAttribute("name", "X-LABKEY-CSRF");
                hiddenField.setAttribute("value", LABKEY.CSRF);
                form.appendChild(hiddenField);
                document.body.appendChild(form);
                form.submit();
            }
        }
    },

    /**
     * Helper to enable and disable the import data action, marker classes
     * are used to help with automated tests.
     */
    enableImportData : function(enabled) {
        var importData = this.getActions().get('importData');

        if (this.showToolbar && importData && this.getToolbar()) {
            var el = this.getToolbar().getEl(),
                cls = 'labkey-import-enabled';

            if (enabled) {
                if (el) {
                    el.addCls(cls);
                }
                importData.enable();
            }
            else {
                if (el) {
                    el.removeCls(cls);
                }
                importData.disable();
            }
        }
    },

    onSelection : function(grid, selectedRecords) {

        this.enableImportData(false);

        if (this.pipelineActions && this.pipelineActions.length > 0) {

            var selections = selectedRecords,
                emptySelection = false,
                action,
                files,
                selectionCount,
                selectedFiles,
                selectionMap = {},
                currentDir = this.fileSystem.getDirectoryName(this.getCurrentDirectory()),
                store = grid.getStore(),
                count = store.getCount();

            if (!selections.length && count > 0) {
                emptySelection = true;
                selections = store.data.getRange(0, count-1); // get all the loaded records without loading more into buffer
            }

            // Issue 25493: Intermittent JS error from FileBrowser.
            if (!selections) {
                return;
            }

            for (var i=0; i < selections.length; i++) {
                selectionMap[selections[i].data.name] = true;
            }

            //
            // Iterate over the actions comparing the selections
            //
            for (i=0; i < this.pipelineActions.length; i++) {
                action = this.pipelineActions[i];
                files = action.getFiles();
                selectionCount = 0;
                selectedFiles = [];

                if (emptySelection && !action.supportsEmptySelect()) {
                    action.setEnabled(false);
                    action.setMessage(
                            this.shortMsgTpl.apply({msg: 'a file must be selected first'}),
                            this.longMsgNoSelectionTpl.apply({files: files})
                    );
                }
                else if (files && files.length > 0) {
                    for (var f=0; f < files.length; f++) {
                        //
                        // Check if this file has been selected
                        //
                        if (files[f] in selectionMap) {
                            selectionCount++;
                            selectedFiles.push(files[f]);
                        }
                        else if (emptySelection && action.supportsEmptySelect()) {
                            // special case for flow actions, TODO: get the flow guys to buy into the
                            // idea of either sending down all files in the folder or running the action
                            // from the parent folder (with the child folder selected)
                            if (files[f] == currentDir) {
                                selectionCount++;
                                selectedFiles.push(files[f]);
                            }
                        }
                    }

                    if (selectionCount >= 1) {
                        if (selectionCount == 1 || action.supportsMultiSelect()) {
                            action.setEnabled(true);
                            action.setMessage(
                                    this.shortMsgEnabledTpl.apply({count: selectionCount, total: selections.length}),
                                    this.longMsgEnabledTpl.apply({files: selectedFiles})
                            );
                        }
                        else {
                            action.setEnabled(false);
                            action.setMessage(
                                    this.shortMsgTpl.apply({msg: 'only one file can be selected at a time'}),
                                    this.longMsgNoMultiSelectTpl.apply({files: selectedFiles})
                            );
                        }
                    }
                    else {
                        action.setEnabled(false);
                        action.setMessage(
                                this.shortMsgTpl.apply({msg: 'none of the selected files can be used'}),
                                this.longMsgNoMatchTpl.apply({files: files})
                        );
                    }
                }
            }

            if (this.pipelineActions.length > 0)
                this.enableImportData(true);

            //
            // Update any action buttons that have been activated
            //
            var btn, disable;

            // Skip if we don't have the button information back yet
            if (this.linkIdMap) {
                Ext4.iterate(this.actionMap, function(providerId, action) {
                    btn = Ext4.getCmp(this.linkIdMap[providerId]);

                    //
                    // Check if the action button supports multiple selection, or the empty selection
                    //
                    if (btn) {
                        if (emptySelection && !action.supportsEmptySelect())
                            disable = true;
                        else {
                            disable = selections.length == 0 || (!action.supportsMultiSelect() && selections.length > 1);

                            // Disable the button if none of the files for this action are selected.
                            if(!disable && !action.supportsEmptySelect()) {
                                files = action.getFiles();
                                var match = false;
                                for (var f=0; f < files.length; f++) {
                                    if (files[f] in selectionMap) {
                                        match = true;
                                        break;
                                    }
                                }
                                disable = !match;
                            }
                        }
                        btn.setDisabled(disable);
                    }

                }, this);
            }
        }

        if (this.showDetails) {
            if (selectedRecords.length == 1)
                this.getDetailPanel().update(selectedRecords[0].data);
            else if (this.currentDirectory)
                this.getDetailPanel().update(this.currentDirectory.data);
        }

        this.fireEvent('selectionchange', File.panel.Browser._toggleActions(this, selectedRecords));

        this.selectedRecord = selectedRecords[0];

        this.selectionProcessed = true;
    },

    getGridCfg : function() {
        var config = Ext4.Object.merge({}, this.gridConfig);

        // Optional Configurations
        Ext4.applyIf(config, {
            flex : 4,
            region : 'center',
            border: false,
            viewConfig: {
                emptyText: '<span style="margin-left: 5px; opacity: 0.3;"><i>No Files Found</i></span>',
                loadMask: false, // Handle masking manually
                listeners: {
                    // Wire up keyboard handling for the file list. We want the list to be considered
                    // a single focusable area, with the ability to navigate through the list using the
                    // up and down arrows
                    afterrender: function(view) {
                        function seedTabIndex() {
                            if (!view.el) return;
                            var rows = view.el.select('tr.x4-grid-row');
                            if (rows.getCount() === 0) {
                                // No rows yet (data still loading): keep view itself focusable
                                view.el.set({tabIndex: 0});
                                return;
                            }
                            // View is not a tab stop; individual rows use roving tabindex
                            view.el.set({tabIndex: -1});
                            var sel = view.getSelectionModel().getSelection(),
                                targetRow = sel.length > 0 ? view.getNode(sel[0]) : null;
                            if (!targetRow) targetRow = rows.item(0).dom;
                            rows.set({tabIndex: -1});
                            Ext4.fly(targetRow).set({tabIndex: 0});
                        }
                        seedTabIndex();
                        view._seedTabIndex = seedTabIndex;

                        // ExtJS's built-in keyNav on view.el handles UP/DOWN selection.
                        // This listener keeps the roving tabindex in sync and moves DOM
                        // focus to the selected row (for both keyboard and mouse selection).
                        view.getSelectionModel().on('select', function(sm, record) {
                            if (!view.el) return;
                            var node = view.getNode(record);
                            if (node && node.nodeType === 1) {
                                view.el.select('tr.x4-grid-row').set({tabIndex: -1});
                                Ext4.fly(node).set({tabIndex: 0});
                                node.focus();
                            }
                        });
                    },
                    refresh: function(view) {
                        // Re-seed after data reloads (DOM rows are replaced)
                        if (view._seedTabIndex) view._seedTabIndex();
                    }
                },

                // https://www.sencha.com/forum/showthread.php?263392-Two-Infinite-Scrolling-grids-PageMap-error
                handleMouseOverOrOut: function(e) {
                    var me = this,
                            isMouseout = e.type === 'mouseout',
                            method = isMouseout ? e.getRelatedTarget : e.getTarget,
                            nowOverItem = method.call(e, me.itemSelector) || method.call(e, me.dataRowSelector);

                    // If the mouse event of whatever type tells use that we are no longer over the current mouseOverItem...
                    if (!me.mouseOverItem || nowOverItem !== me.mouseOverItem) {

                        // First fire mouseleave for the item we just left (If it is in this view)
                        if (me.el.contains(me.mouseOverItem)) {
                            if (me.mouseOverItem) {
                                e.item = me.mouseOverItem;
                                e.newType = 'mouseleave';
                                me.handleEvent(e);
                            }
                        }

                        // If we are over an item *in this view*, fire the mouseenter
                        if (me.el.contains(nowOverItem)) {
                            me.mouseOverItem = nowOverItem;
                            if (me.mouseOverItem) {
                                e.item = me.mouseOverItem;
                                e.newType = 'mouseenter';
                                me.handleEvent(e);
                            }
                        }
                    }
                }
            }
        });

        if (!config.selModel && !config.selType && this.allowSelection) {
            config.selModel = {
                checkSelector: 'td.x4-grid-cell-row-checker',
                mode: 'MULTI',
                pruneRemoved: false // designated 'private' on Ext.selection.Model in Ext 4.1.0
            };
            config.multiSelect = true;
            config.selType = 'checkboxmodel';
        }

        Ext4.apply(config, {
            xtype   : 'grid',
            cls     : 'labkey-filecontent-grid',
            store   : this.getFileStore(),
            columns : this.initGridColumns(),
            hideHeaders: !this.showColumnHeaders,
            listeners : {
                beforerender : function(g) { this.grid = g; },
                afterrender : function(g) {
                    if (g.getStore().totalCount === undefined) { // totalCount is undefined until first load
                        g.setLoading(true);
                    }
                    if (g.body) {
                        g.body.set({'tabIndex': -1});
                    }
                },
                selectionchange : this.onSelection,
                itemdblclick : function(g, rec) {
                    if (rec && rec.data) {
                        if (this.fireEvent('doubleclick', rec)) {
                            this.viewFile(rec);
                        }
                    }
                },

                cellcontextmenu : function(grid, td, cellIndex, record, tr, rowIndex, e, eOpts) {
                    if (this.disableContextMenu)
                        return;
                    if (record && record.data) {

                        // Issue 21404: Can no longer copy download link from files in file browser
                        // Don't show the custom context menu for columns containing a link (by marking the column
                        // with 'showContextMenu = false') and let the browser show it's right-click menu instead.
                        var showContext = true;
                        var columns = grid.getGridColumns();
                        if (cellIndex > 0 && cellIndex < columns.length) {
                            var column = columns[cellIndex];
                            if (column.initialConfig && column.initialConfig.showContextMenu === false)
                                showContext = false;
                        }

                        if (showContext)
                            this.showContextMenu(record, e);
                    }
                },

                containercontextmenu : function(grid, e, eOpts) {
                    if (this.disableContextMenu)
                        return;
                    this.showContextMenu(null, e);
                },

                scope : this
            }
        });

        return config;
    },

    /**
     * Call this whenever you want to change folders under the root.
     * @param model - the record whose 'id' is the valid path
     * @param {boolean} [skipHistory=false]
     */
    changeFolder : function(model, skipHistory) {
        this.setFolderOffset(model.data.id, model, skipHistory);
    },

    /**
     * Is called immediately after a folder change has occurred. NOTE: This does
     * not occur necessarily after the grid has loaded so do not modify the grid state.
     * @param path
     * @param model
     */
    onFolderChange : function(path, model) {
        var tb = this.getDockedComponent(0),
            action,
            actions = this.getActions();

        if (tb) {
            action = tb.getComponent('deletePath');
            if (action)
                action.setDisabled(!this.fileSystem.canDelete(model)); // TODO: Check grid selection

            action = tb.getComponent('createDirectory');
            if (action)
                action.setDisabled(!this.fileSystem.canMkdir(model));

            action = tb.getComponent('upload');
            if (action)
                action.setDisabled(!this.fileSystem.canWrite(model));

            if (actions.get('download')) {
                actions.get('download').setDisabled(!this.fileSystem.canRead(model));
            }
            if (actions.get('renamePath')) {
                actions.get('renamePath').setDisabled(true);
            }
            if (actions.get('movePath')) {
                actions.get('movePath').setDisabled(true);
            }
            if (actions.get('deletePath')) {
                actions.get('deletePath').setDisabled(true);
            }
        }
        this.currentDirectory = model;

        if (this.showDetails) {
            if (this.currentDirectory)
                this.getDetailPanel().update(this.currentDirectory.data);
        }

        // Save the current folder in a state (cookie) for use on start
        if (this.hasStatePrefix()) {
            Ext4.state.Manager.set(this.statePrefix + '.currentDirectory', model.data.id);
        }
    },

    // calling select does not fire 'selectionchange'
    clearGridSelection : function() {
        var grid = this.getGrid();

        if (grid) {
            grid.getSelectionModel().select([]);
            this.onSelection(grid, []);
        }
    },

    getUploadPanel : function() {
        if (this.uploadPanel) {
            return this.uploadPanel;
        }

        this.uploadPanel = Ext4.create('File.panel.Upload', {
            region : 'north',
            header : false,
            cls : 'upload-files-panel',
            hidden : !this.expandUpload,
            fileSystem : this.fileSystem,
            isCloudPath : this.isCloudPath,
            style: 'border-bottom: 1px solid #b4b4b4;',
            narrowLayout: this.useNarrowUpload,
            listeners : {
                transfercomplete : function(options) {
                    this.reload({
                        callback: function() {
                            this.afterFileSystemChange(true, options);
                        },
                        scope: this
                    });
                },
                render : {
                    fn : function(up) {
                        var store = this.getComponent('treenav').getView().getTreeStore();
                        up.changeWorkingDirectory(this.getFolderOffset(), store.tree.root, this.getCurrentDirectory());
                    },
                    single: true
                },
                show : function() {
                    Ext4.defer(function() {
                        var btn = this.getActions().get('upload');
                        if (btn && !btn.pressed) {
                            btn.toggle(true);
                        }
                    }, 100, this);
                },
                hide : function() {
                    Ext4.defer(function() {
                        var btn = this.getActions().get('upload');
                        if (btn && btn.pressed) {
                            btn.toggle(false);
                        }
                    }, 100, this);
                },
                scope : this
            }
        });

        // link upload panel to know when directory changes
        this.on('folderchange', this.uploadPanel.changeWorkingDirectory, this.uploadPanel);

        return this.uploadPanel;
    },

    getDetailPanel : function() {
        if (this.details)
            return this.details;

        var detailsTpl = new Ext4.XTemplate(
           '<table class="fb-details">' +
                '<tr><th>Name:</th><td>{name:htmlEncode}</td></tr>' +
                '<tpl if="description != undefined && description.length">' +
                    '<tr><th>Description:</td><td>{description:htmlEncode}</td></tr>' +
                '</tpl>' +
                '<tpl if="lastmodified != undefined">' +
                    '<tr><th>Modified:</th><td>{[this.renderLastModified(values)]}</td></tr>' +
                '</tpl>' +
                '<tpl if="createdby != undefined && createdby.length">' +
                    '<tr><th>Created By:</th><td>{createdby:htmlEncode}</td></tr>' +
                '</tpl>' +
                '<tpl if="size != undefined && size">' +
                    '<tr><th>Size:</th><td>{size:this.renderSize}</td></tr>' +
                '</tpl>' +
                '<tr><th>WebDav URL:</th><td colspan="3"><a target="_blank" rel="noopener noreferrer" href="{[Ext4.util.Format.htmlEncode(values.href||values.uri)]}">{[Ext4.util.Format.htmlEncode(LABKEY.ActionURL.decodePath(values.href||values.uri||""))]}</a></td></tr>' +
                '<tpl if="absolutePath != undefined && absolutePath">' +
                    '<tr><th>Absolute Path:</th><td>{absolutePath:htmlEncode}</td></tr>' +
                '</tpl>' +
           '</table>',
        {
            renderLastModified : function(values) {
                return File.panel.Browser.renderTimestamp(values.lastmodified, values.lastModifiedFormatted);
            },
            renderSize : function(d) {
                return this.detailsSizeRenderer(d);
            }
        },{
            detailsSizeRenderer : this.detailsSizeRenderer
        });

        this.details = Ext4.create('Ext.Panel', {
            region : 'south',
            minHeight : 100,
            tpl : detailsTpl,
            border: false,
            style: 'border-top: 1px solid #b4b4b4;',
            listeners: {
                afterrender: {
                    fn: function(p) { Ext4.defer(this.detailCheck, 250, this); },
                    single: true,
                    scope: this
                },
                scope: this
            },
            scope: this
        });

        this.on('folderchange', function() { this.details.update(''); }, this);

        return this.details;
    },

    detailCheck : function() {
        if (this.showDetails) {
            if (this.getHeight() < 300) {
                this.getDetailPanel().hide();
            }
            else {
                this.getDetailPanel().show();
            }
        }
    },

    reload : function(options) {
        this.getFileStore().load(options);
        var nodes = this.tree.getSelectionModel().getSelection(),
                treeStore = this.tree.getStore();

        treeStore.on('load', function() {
            this.tree.getView().refresh();
        }, this, {single: true});

        var node = (nodes && nodes.length ? nodes[0] : treeStore.getRootNode());
        treeStore.load({node: node});

        if (this.showDetails) {
            this.getDetailPanel().update(node.data);
        }
    },

    onCreateDirectory : function() {

        var onCreateDir = function(panel) {

            var path = this.getFolderURL();

            if (!LABKEY.Utils.endsWith(path, this.folderSeparator))
                path = path + this.folderSeparator;
            if (panel.getForm().isValid()) {
                var values = panel.getForm().getValues();
                if (values && values.folderName) {
                    var folder = values.folderName;
                    var browser = this;
                    this.fileSystem.createDirectory({
                        path : path + this.fileSystem.encodeForURL(folder),
                        success : function(path) {
                            win.close();
                            this.afterFileSystemChange();
                        },
                        failure : function(response, options) {
                            var message = '';
                            if (response.exception) {
                                message = response.exception;
                            }
                            else {
                                message = 'Failed to create directory on server. This directory may already exist '
                                        + 'or this may be a server configuration problem. Please contact the site administrator.';
                            }
                            browser.showErrorMsg('Error', message);
                        },
                        scope : this
                    });
                }
            }

        };

        var win = Ext4.create('Ext.Window', {
            title : 'Create Folder',
            modal : true,
            autoShow : true,
            items : [{
                xtype: 'form',
                itemId: 'foldernameform',
                border: false, frame : false,
                padding: 10,
                items : [{
                    xtype : 'textfield',
                    name : 'folderName',
                    itemId : 'foldernamefield',
                    flex : 1,
                    allowBlank : false,
                    emptyText : 'Folder Name',
                    width : 250,
                    regex: /^[^@\/\\;:?<>*|"^][^\/\\;:?<>*|"^]*$/,
                    regexText: "Folder must be a legal filename and not start with '@' or contain one of '/', '\\', ';', ':', '?', '<', '>', '*', '|', '\"', or '^'",
                    listeners : {
                        afterrender : function(field) {
                            var map = new Ext4.util.KeyMap({
                                target: field.el,
                                binding: [{
                                    key   : Ext4.EventObject.ENTER,
                                    fn    : function() { onCreateDir.call(this, field.up('form')); },
                                    scope : this
                                },{
                                    key   : Ext4.EventObject.ESC,
                                    fn    : function() { win.close(); },
                                    scope : this
                                }]
                            });
                        },
                        scope : this
                    },
                    scope : this
                }]
            }],
            cls : 'data-window',
            defaultFocus : 'foldernamefield',
            buttons : [
                {text : 'Submit', handler : function(b) {
                    onCreateDir.call(this, b.up('window').getComponent('foldernameform'));
                }, scope: this},
                {text : 'Cancel', handler : function() { win.close(); }, scope: this}
            ]
        });
    },

    afterFileSystemChange : function(afterTransfer, options) {
        this.configureActions(function() {
            if (afterTransfer === true) {
                if (this.getExtraColumns().length > 0 && options) {
                    // Only show file property editor after transferComplete if extra properties exist
                    this.onCustomFileProperties(options);
                }
            }
            else {
                this.onRefresh();
            }
        });
    },

    getFileDeleteProgressWindow : function() {
        if (this.fileDeleteProgressWindow)
            return this.fileDeleteProgressWindow;

        this.deleteProgressBar = Ext4.create('Ext.ProgressBar', {
            width: 500,
            height: 25,
            border: false,
            autoRender : true,
            style: 'background-color: transparent; -moz-border-radius: 5px; -webkit-border-radius: 5px; -o-border-radius: 5px; -ms-border-radius: 5px; -khtml-border-radius: 5px; border-radius: 5px;'
        });

        var progressBarContainer = Ext4.create('Ext.container.Container', {
            width: 500,
            margin: 4,
            items: [this.deleteProgressBar]
        });

        this.statusText = Ext4.create('Ext.form.Label', {
            text: '',
            style: 'display: inline-block ;text-align: center',
            width: 500,
            margin: 4,
            border: false
        });

        this.fileDeleteProgressWindow = Ext4.create('Ext.window.Window', {
            title: 'Delete Progress',
            layout: 'vbox',
            bodyPadding: 5,
            closable: false,
            border: false,
            items: [this.statusText, progressBarContainer]
        });

        return this.fileDeleteProgressWindow;
    },

    showDeleteProgressWindow : function()
    {
        if (this.getFileDeleteProgressWindow())
        {
            this.getFileDeleteProgressWindow().show();
            this.getFileDeleteProgressWindow().center();
        }
        if (this.deleteProgressBar)
            this.deleteProgressBar.setVisible(true);
    },

    hideDeleteProgressWindow : function()
    {
        if (this.fileDeleteProgressWindow)
        {
            this.fileDeleteProgressWindow.hide();
            this.fileDeleteProgressWindow.center();
        }
        if (this.deleteProgressBar)
            this.deleteProgressBar.reset(true);
        if (this.statusText)
            this.statusText.setText('');
    },

    onDeleteProgress : function(progress) {
        if (progress == 100) {
            this.hideDeleteProgressWindow();
        } else {
            this.deleteProgressBar.updateProgress(progress/100);
        }
    },

    onDelete : function() {

        var recs = this.getGridSelection();
        var deleted = 0;
        if (recs && recs.length > 0) {

            var msg = recs.length === 1 ? 'Are you sure that you want to delete the ' + (recs[0].data.collection ? 'folder' : 'file') +' \'' + Ext4.htmlEncode(recs[0].data.name) + '\'?'
                    : 'Are you sure you want to delete the ' + recs.length + ' selected files?';
            Ext4.Msg.show({
                title : 'Delete Files',
                cls : 'data-window',
                msg : msg,
                buttons : Ext4.Msg.YESNO,
                icon : Ext4.Msg.QUESTION,
                fn : function(btn) {
                    if (btn === 'yes') {
                        this.showDeleteProgressWindow();
                        this.statusText.setText('Deleting ' + recs[0].data.name + ' ...');
                        if (recs.length === 1 && recs[0].data.collection) {
                            // delete a potentially large directory
                            this.deleteProgressBar.wait({
                                interval: 500,
                                increment: 15,
                                text: 'Deleting...',
                                scope: this
                            });
                        }

                        for (var i = 0; i < recs.length; i++) {
                            this.fileSystem.deletePath({
                                path : recs[i].data.href,
                                success : function(path) {
                                    deleted++;
                                    this.statusText.setText('Deleted ' + path + ' successfully.');
                                    if ( (deleted * 20) % recs.length === 0)
                                        this.onDeleteProgress(deleted/recs.length * 100);
                                    if (deleted === recs.length) {
                                        this.afterFileSystemChange();
                                    }
                                },
                                failure : function(response) {
                                    var extraErrorInfo = response.errors && response.errors.length ? response.errors[0] : null;
                                    var message = '';
                                    if (extraErrorInfo && extraErrorInfo.message) {
                                        if (extraErrorInfo.resourceName) {
                                            message = Ext4.htmlEncode(extraErrorInfo.resourceName) + ': ';
                                        }
                                        message += Ext4.htmlEncode(extraErrorInfo.message);
                                    }
                                    else {
                                        message = 'Failed to delete.';
                                    }
                                    this.hideDeleteProgressWindow();
                                    this.showErrorMsg('Error', message);
                                },
                                scope : this
                            });
                        }
                    }
                },
                scope : this
            });
        }
    },

    onDownload : function(config) {

        var recs = this.getGridSelection();

        if (recs.length >= 1) {
            this.fileSystem.downloadResource({
                record: recs,
                directoryURL : LABKEY.ActionURL.getBaseURL(true) + this.getFolderURL()
            });
        }
        else {
            this.showErrorMsg('Error', 'Please select a file or folder to download.');
        }
    },

    onViewFile : function() {
        var recs = this.getGridSelection();
        if (recs.length === 1) {
            var rec = recs[0];
            this.viewFile(rec);
        }
        else {
            this.showErrorMsg('Error', 'Please select a file to view.');
        }
    },

    viewFile : function(rec) {
        if (rec.data.collection)
            this.changeFolder(rec);
        else if (rec.data.href)
            window.open(rec.data.href, '_blank');
    },

    onEmailPreferences : function() {
        Ext4.create('File.panel.EmailProps', { containerPath: this.containerPath });
    },

    onMovePath : function() {
        if (!this.getCurrentDirectory()) {
            console.error('onMovePath failed.');
            return;
        }

        var selections = this.getGridSelection();

        var listeners = {};
        if (!this.showHidden) {
            listeners.beforeappend = this.onShowHidden;
        }

        //
        // Setup a custom tree to display for move selection
        //
        var tp = Ext4.create('Ext.tree.Panel', {
            store: Ext4.create('Ext.data.TreeStore', this.getFolderTreeStoreCfg({listeners: listeners})),
            cls: 'themed-panel treenav-panel',
            height: 400,
            width: 450,
            split: true,
            header: false,
            rootVisible: true,
            autoScroll: true,
            containerScroll: true,
            collapsible: false,
            collapsed: false,
            cmargins: '0 0 0 0',
            border: true,
            stateful: false,
            pathSeparator: ';',
            useArrows: true
        });

        var okHandler = function(win) {
            var node = tp.getSelectionModel().getLastSelected();
            if (!node) {
                this.showErrorMsg('Error', 'Please pick a destination folder.');
                return;
            }

            var currentDir = this.getCurrentDirectory();
            if (node.data.id === currentDir || node.data.id === (currentDir + '/')) {
                this.showErrorMsg('Error', 'The selection is already in the selected destination folder.');
                return;
            }

            var allowMove = true;
            Ext4.each(selections, function(rec){
                if (node.data.id.indexOf(rec.data.id) === 0) {
                    this.showErrorMsg('Error', 'The selection can not be moved to itself or a subfolder within the selection.');
                    allowMove = false;
                }
            }, this);
            if (!allowMove)
                return;

            var destination = node.data.id;

            var toMove = [];
            for (var i=0; i < win.fileRecords.length; i++) {
                toMove.push({record : win.fileRecords[i]});
            }

            this.doMove(toMove, destination);
            win.close();
        };

        Ext4.create('Ext.window.Window', {
            title: "Choose Destination",
            modal: true,
            autoShow : true,
            cls: 'data-window',
            closeAction: 'hide',
            origName: name,
            fileRecords: selections,
            draggable : false,
            defaultFocus: tp,
            items: [{
                bodyStyle: 'padding: 10px;',
                border : false, frame : false,
                items: [{
                    border: false,
                    html: 'Choose target location for ' + selections.length + ' files:'
                }, tp]
            }],
            buttons: [{
                text: 'Move',
                scope: this,
                handler: function(btn) {
                    okHandler.call(this, btn.findParentByType('window'));
                }
            },{
                text: 'Cancel',
                handler: function(btn) {
                    btn.findParentByType('window').hide();
                }
            }],
            listeners: {
                afterrender: function(win) {
                    Ext4.create("Ext.util.KeyNav", win.getEl(), {
                        enter: function() {
                            okHandler.call(this, win);
                        }
                    })
                },
                scope: this
            }
        });
    },

    doMove : function(toMove, destination) {

        for (var i = 0; i < toMove.length; i++) {
            var selected = toMove[i];

            var dest = this.fileSystem.concatPaths(destination, encodeURIComponent(selected.newName || selected.record.data.name));

            // WebDav.movePath handles the "do you want to overwrite" case
            this.fileSystem.movePath({
                fileRecord : selected,
                source: selected.record.data.id,
                destination: dest,
                isFile: !selected.record.data.collection,
                success: function() {
                    this.afterFileSystemChange();
                },
                failure: function(response) {
                    var extraErrorInfo = response.errors && response.errors.length ? response.errors[0] : null;
                    var message = '';
                    if (response.status === 412)
                        message = 'Failed to move file on server. File already exists in destination folder. Please remove the file in the destination folder and try again.';
                    else if (extraErrorInfo && extraErrorInfo.message)
                    {
                        if (extraErrorInfo.resourceName)
                            message = Ext4.htmlEncode(extraErrorInfo.resourceName) + ": ";
                        message += Ext4.htmlEncode(extraErrorInfo.message);
                    }
                    else if (response.status === 500)
                        message = 'Failed to move file on server. This may be a server configuration problem. Please contact the site administrator.';
                    if (message)
                        this.showErrorMsg('Error', message);
                    else
                        LABKEY.Utils.displayAjaxErrorResponse(response);
                },
                scope: this
            });
        }
    },

    onRename : function() {

        if (!this.getCurrentDirectory()) {
            console.error('onRename failed.');
            return;
        }

        var me = this;
        var okHandler = function() {
            var field = Ext4.getCmp('renameText');
            var newName = field.getValue();

            if (!newName || !field.isValid()) {
                return;
            }

            if (newName.toLowerCase() === win.origName.toLowerCase()) {
                var noun = win.fileRecord.get('collection') ? "folder" : "file";
                field.markInvalid("Unable to rename " + noun + " by casing only");
                return;
            }

            if (newName != win.origName) {
                var destination = me.getCurrentDirectory();

                me.doMove([{
                    record: win.fileRecord,
                    newName: newName
                }], destination);
            }

            win.close();
        };

        var name = this.selectedRecord.get('name');

        var win = Ext4.create('Ext.window.Window', {
            title: "Rename",
            autoHeight: true,
            modal: true,
            cls : 'data-window',
            closeAction: 'destroy',
            origName: name,
            fileRecord: this.selectedRecord,
            draggable : false,
            autoShow : true,
            defaultFocus: '#nameField',
            items: [{
                xtype: 'form',
                labelAlign: 'top',
                border : false, frame : false,
                padding : 10,
                items: [{
                    xtype: 'textfield',
                    id : 'renameText',
                    itemId: 'nameField',
                    allowBlank: false,
                    regex: /^[^@\/\\;:?<>*|"^][^\/\\;:?<>*|"^]*$/,
                    regexText: "Folder must be a legal filename and not start with '@' or contain one of '/', '\\', ';', ':', '?', '<', '>', '*', '|', '\"', or '^'",
                    width: 250,
                    labelAlign: 'top',
                    value: name
                }]
            }],
            buttons: [{
                text: 'Rename',
                handler: function(btn) {
                    okHandler.call(this, win);
                },
                scope: this
            },{
                text: 'Cancel',
                handler: function() {
                    win.close();
                }
            }],
            listeners: {
                afterrender: function(win) {
                    Ext4.create("Ext.util.KeyNav", win.getEl(), {
                        enter: function() {
                            okHandler.call(this, win);
                        }
                    })
                },
                scope: this
            }
        });

    },

    onRefresh : function() {
        if (!this.refreshTask) {
            this.refreshTask = new Ext4.util.DelayedTask(this.reload, this);
        }
        this.refreshTask.delay(100);
        this.selectedRecord = undefined;
    },

    // TODO: This should work even when a tree is not present
    onNavigateParent : function() {
        var tree = this.getComponent('treenav');
        if (tree && tree.getSelectionModel().hasSelection()) {
            var sm = tree.getSelectionModel();
            var node = sm.getSelection()[0];
            if (node && node.parentNode) {
                sm.select(node.parentNode);
            }
        }
    },

    onUpload : function() {
        var up = this.getUploadPanel();
        up.setVisible(!up.isVisible());
    },

    showAdminWindow : function() {
        if (this.adminWindow && !this.adminWindow.isDestroyed) {
            this.adminWindow.show();
        }
        else {
            File.panel.Browser._getPipelineConfiguration(function(json) {
                this.adminWindow = Ext4.create('Ext.window.Window', {
                    cls: 'data-window',
                    title: 'Manage File Browser Configuration',
                    closeAction: 'destroy',
                    layout: 'fit',
                    modal: true,
                    autoShow: true,
                    items: [{
                        xtype : 'fileadmin',
                        width : 750,
                        height: 562,
                        plain : true,
                        border: false,
                        pipelineFileProperties: json.config,
                        fileProperties : json.fileProperties,
                        isPipelineRoot : this.isPipelineRoot,
                        containerPath : this.containerPath,
                        disableFileUpload: this.disableFileUpload,
                        listeners: {
                            success: function(fileAdmin, updates) {

                                this.configureActions();

                                if (updates.gridChanged) {
                                    this.initGridColumns();
                                }

                                if (updates.expandUploadChanged) {
                                    // probably a better way, for now just set it here
                                    this.expandUpload = !this.expandUpload;

                                    if (this.showUpload) {
                                        // only update the panel if necessary
                                        var upload = this.getUploadPanel(),
                                            upVisible = upload.isVisible();

                                        if (this.expandUpload && !upVisible) {
                                            upload.show();
                                        }
                                        else if (!this.expandUpload && upVisible) {
                                            upload.hide();
                                        }
                                    }
                                }

                                this.adminWindow.close();
                            },
                            cancel: function() { this.adminWindow.close(); },
                            scope: this
                        }
                    }]
                });
            }, this.containerPath, this);
        }
    },

    onEditFileProps : function() {
        this.onCustomFileProperties({
            fileRecords: this.getGridSelection(),
            showErrors: true
        });
    },

    onCustomFileProperties : function(options) {

        if (!options) {
            return;
        }

        // check for file names instead of file records
        if (options.fileNames) {
            options.fileRecords = [];
            for (var i = 0; i < options.fileNames.length; i++) {
                var index = this.getFileStore().findExact('name', options.fileNames[i].name);
                if (index > -1) {
                    options.fileRecords.push(this.getFileStore().getAt(index));
                }
            }
        }

        // no selected files in options
        if (!options.fileRecords || options.fileRecords.length === 0) {
            if (options.showErrors)
                this.showErrorMsg('Error', 'No files selected.');
            return;
        }

        Ext4.each(options.fileRecords, function(record) {
            if (!this.fileProps[record.data.id]) {
                this.fileProps[record.data.id] = record.data;
            }

            // Copy 'description' from fileRecord to fileProps.
            this.fileProps[record.data.id]["Flag/Comment"] = record.data.description;
        }, this);

        var editPropsPanel = Ext4.create('File.panel.EditCustomFileProps', {
            itemId: 'editFilePropsPanel',
            extraColumns: this.getExtraColumns(),
            fileRecords: options.fileRecords,
            winId: 'editFilePropsWin',
            fileProps: this.fileProps,
            containerPath: this.containerPath
        });

        Ext4.create('Ext.Window', {
            title : 'Extended File Properties',
            id : 'editFilePropsWin',
            cls : 'data-window',
            modal : true,
            width : 400,
            autoShow: true,
            items: [editPropsPanel],
            listeners : {
                afterrender: function(win) {
                    Ext4.create("Ext.util.KeyNav", win.getEl(), {
                        enter: function() {
                            if (editPropsPanel) {
                                editPropsPanel.doSave();
                            }
                        }
                    });
                },
                successfulsave : function() {
                    // TODO: Improve performance
                    this.getGrid().getStore().load();
                },
                scope : this
            }
        });
    },

    showErrorMsg : function(title, msg) {
        Ext4.Msg.show({
            title: title,
            msg: msg,
            cls : 'data-window',
            icon: Ext4.Msg.ERROR, buttons: Ext4.Msg.OK
        });
    },

    hasStatePrefix : function() {
        return Ext4.isString(this.statePrefix);
    },

    showContextMenu : function(record, e) {
        var menu = this.getContextMenu();

        // iterate the menu items actions to restore original action's text
        // We have to do this every time we reshow the menu. After some actions
        // (e.g., renaming a file), the actions will unset their text causing
        // the context menu items to lose their label... :(
        menu.items.each(function(item) {
            if (item.itemId) {
                if (this.actions.indexOf(item.itemId) > -1) {
                    item.setText(item.initialConfig.hardText);
                }
            }
        }, this);

        menu.setItem(record);
        menu.showAt(e.getX(), e.getY());
        e.preventDefault();
    },

    getContextMenu : function() {
        if (!this.contextMenu) {
            // TODO: This should respect the visibility/availability as specified by the pipeline configuration
            var actions = this.getActions().map,
                    items;
            this.configureActions(null, true);

            if (this.isWebDav) {
                items = [
                    actions.upload,
                    actions.download,
                    '-',
                    actions.viewFile,
                    actions.createDirectory,
                    '-',
                    actions.movePath,
                    actions.deletePath,
                    actions.renamePath,
                    '-',
                    actions.refresh
                ];
            }
            else {
                items = [
                    actions.upload,
                    actions.download,
                    actions.importData,
                    '-',
                    actions.viewFile,
                    actions.createDirectory,
                    '-',
                    actions.movePath,
                    actions.deletePath,
                    actions.renamePath,
                    actions.editFileProps,
                    '-',
                    actions.refresh
                ];
            }

            //Issue 46778: File browser dropdown menu shows 'blank' options (that work) for buttons that are not shown
            var visibleItems = [];
            for (var i=0; i < items.length; i++) {
                var item = items[i];
                if (!item)
                    continue;

                if (item === '-')
                    visibleItems.push(item);
                else if (!this.hiddenActions || this.hiddenActions.indexOf(item['itemId']) === -1) {
                    visibleItems.push(item);
                }
            }

            this.contextMenu = Ext4.create('File.panel.ContextMenu', {
                items: visibleItems
            });
        }

        return this.contextMenu;
    }
});

Ext4.define('File.store.GridStore', {
    extend: 'Ext.data.Store',

    LOCKED: false,

    QUEUED: false,

    CURRENT: false,

    load : function() {
        if (this.LOCKED !== true) {
            if (this.isLoading()) {
                this.QUEUED = this.getProxy().url;
                if (this.QUEUED != this.CURRENT) {
                    this.on('load', function() {
                        this.QUEUED = false;
                        this.load();
                    }, this, {single: true});
                }
            }
            else {
                this.CURRENT = this.getProxy().url;
                this.callParent(arguments);
            }
        }
    }
});
