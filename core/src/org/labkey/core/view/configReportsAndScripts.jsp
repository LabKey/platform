<%
/*
 * Copyright (c) 2009-2026 LabKey Corporation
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
%>
<%@ page import="org.labkey.api.cloud.RemoteScriptService" %>
<%@ page import="org.labkey.api.reports.ExternalScriptEngineDefinition" %>
<%@ page import="org.labkey.api.security.permissions.AdminOperationsPermission" %>
<%@ page import="org.labkey.api.settings.AppProps" %>
<%@ page import="org.labkey.api.util.HtmlString" %>
<%@ page import="org.labkey.api.view.template.ClientDependencies" %>
<%@ page import="java.lang.Override" %>
<%@ page import="org.labkey.api.cloud.RemoteScriptService" %>
<%@ page extends="org.labkey.api.jsp.JspBase" %>
<%@ taglib prefix="labkey" uri="http://www.labkey.org/taglib" %>
<%!
    @Override
    public void addClientDependencies(ClientDependencies dependencies)
    {
        dependencies.add("Ext4");
    }
%>
<%
    boolean hasAdminOpsPerms = getContainer().hasPermission(getUser(), AdminOperationsPermission.class);
    boolean baseServerUrlSet = !AppProps.getInstance().getBaseServerUrl().contains("localhost");
    RemoteScriptService remoteScriptService = RemoteScriptService.get();
    boolean remoteRunnerConfigured = remoteScriptService != null && remoteScriptService.isEnabled();
%>
<style type="text/css">
    #enginesGrid .x4-grid-body {
        border-top-width: 0;
    }

    .readonlyField {
        opacity: 0.7;
    }

    label[data-qtip] {
        cursor: help;
    }
</style>

<script type="text/javascript" nonce="<%=getScriptNonce()%>">
    (function() {
        Ext4.QuickTips.init();

        const R_TYPE = <%=q(ExternalScriptEngineDefinition.Type.R.name())%>;

        // Rserve file sharing constants (these should map to RserveScriptEngine.ModusOperandi enums
        var FILE_EXCHANGE_CLOUD = 'Cloud';
        var FILE_EXCHANGE_LOCAL = 'Local';
        var FILE_EXCHANGE_MAPPED = 'FileShare';

        var defaultR, countR = 0;
        let grid;
        let addMenu;

        var DockerImageFields = {
            imageName: {label: 'Docker Image Name', description: "Enter the Docker image name to use for R. Default is &apos;labkey/rsandbox&apos;, which includes Rlabkey.", allowBlank: false},
            mount: {label: 'Home Directory', description: "Enter the volume (image directory) inside the Docker container to mount as the docker R user&apos;s home directory. Default is &apos;/home/rdocker&apos;."},
            hostReadOnlyMount: {label: 'Mount (ro): host directory', description: "Additional mount: host directory (read-only). Optional read-only mount point"},
            containerReadOnlyMount: {label: 'Mount (ro): container directory', description: "Additional mount: container directory (read-only). Optional read-only mount point"},
            hostReadWriteMount: {label: 'Mount (rw): host directory', description: "Additional mount: host directory (read and write). Optional read/write mount point"},
            containerReadWriteMount: {label: 'Mount (rw): container directory', description: "Additional mount: container directory (read and write). Optional read/write mount point"},
            appArmorProfile: {label: 'AppArmor Profile', description: ''},
            extraENVs: {label: 'Extra Variables', description: 'Additional environment variables to be passed in when running a container. Usage example: &apos;USERID=1000,USER=rstudio&apos;, which will be converted to &apos;-e USERID=1000 -e USER=rstudio&apos; for docker run command. ' +
                        'A special variable &apos;DETACH=TRUE&apos; will force container to run in detached mode, with &apos;--detach&apos;'}
        };

        var renderLanguageVersionColumn = function(value, p, record) {
            var label = value;
            Ext4.each(record.data.languageVersionOptions, function(option) {
                if (option.value === value)
                    label = option.label;
            });
            return Ext4.htmlEncode(label);
        };

        var CONTEXTS = ['report', 'transform', 'pipeline'];
        var CONTEXT_LABELS = {report: 'Reports', transform: 'Transform scripts', pipeline: 'Pipelines'};

        var isSameLanguage = function(a, b) {
            if (a.type !== b.type)
                return false;
            if (a.type !== 'External')
                return true;
            var extensions = (a.extensions || '').toLowerCase().split(',');
            return (b.extensions || '').toLowerCase().split(',').some(function(ext) { return extensions.indexOf(ext) !== -1; });
        };

        var getOtherEngines = function(record) {
            var others = [];
            if (grid) {
                grid.store.each(function(rec) {
                    if (rec.data.external && rec.data.rowId !== record.rowId && isSameLanguage(rec.data, record))
                        others.push(rec.data);
                });
            }
            return others;
        };

        // another engine of the record's language that is the site default for the context
        var getOtherSiteDefault = function(record, context) {
            return getOtherEngines(record).filter(function(other) {
                return (other.defaultContexts || []).indexOf(context) !== -1;
            })[0];
        };

        // Mirrors the Rserve provider: an engine that copies files (Auto) can't run transform scripts or pipelines
        var getSupportedContexts = function(record, fileExchange) {
            if (record.editor === 'rserve')
                return (!fileExchange || fileExchange === FILE_EXCHANGE_CLOUD) ? ['report'] : CONTEXTS.slice();
            return record.supportedContexts || CONTEXTS.slice();
        };

        // The server saves External and Perl engines with a py extension as Python engines
        var getSubmittedLanguage = function(record, values) {
            var extensions = values.extensions !== undefined ? values.extensions : record.extensions;
            var type = record.type;
            var isPython = (extensions || '').toLowerCase().split(',').some(function(ext) { return ext.trim() === 'py'; });
            if ((type === 'External' || type === 'Perl') && isPython)
                type = 'Python';
            return {rowId: record.rowId, type: type, extensions: extensions};
        };

        var getSiteDefaultField = function(record) {
            var checked = record.defaultContexts || [];
            var current = record.rowId ? checked : [];
            var supported = record.supportedContexts;
            var protectedDefault = getOtherEngines(record).length > 0;
            var items = [];

            Ext4.each(CONTEXTS, function(context) {
                var label = CONTEXT_LABELS[context];
                var item = {
                    boxLabel: label,
                    name: 'defaultContext_' + context,
                    id: 'editEngine_default_' + context,
                    checked: checked.indexOf(context) !== -1
                };
                if (current.indexOf(context) !== -1 && protectedDefault) {
                    item.readOnly = true;
                    item.readOnlyCls = 'readonlyField';
                    item.boxLabelAttrTpl = " data-qtitle='Site default' data-qtip='This engine is the site default for " + label.toLowerCase() + ". To change it, make another engine the site default.'";
                }
                else if (supported && supported.indexOf(context) === -1) {
                    item.disabled = true;
                    item.boxLabelAttrTpl = " data-qtitle='Not supported' data-qtip='This engine can&apos;t run " + label.toLowerCase() + ".'";
                }
                items.push(item);
            });

            return {
                xtype: 'checkboxgroup',
                fieldLabel: 'Site Default For',
                id: 'editEngine_defaultContexts',
                labelAttrTpl: " data-qtitle='Site default' data-qtip='Use this engine for its language wherever a folder doesn&apos;t choose its own engine'",
                columns: 1,
                vertical: true,
                items: items
            };
        };

        var renderDefaultContextsColumn = function(value) {
            var labels = [];
            Ext4.each(value || [], function(context) {
                labels.push(Ext4.htmlEncode(CONTEXT_LABELS[context] || context));
            });
            return labels.join('<br>');
        };

        var renderNameColumn = function(value, p, record) {
            var txt, data = record.data;

            if (data.enabled)
                txt = '<b>' + Ext4.htmlEncode(value) + '</b><br>';
            else
                txt = '<b><span class="labkey-disabled">' +  Ext4.htmlEncode(value) + '</span></b><br>';

            if (data.type === R_TYPE)
            {
                if ((data.defaultContexts || []).length > 0)
                    txt = txt.concat('<i style="font-weight: bold">default : true</i><br>');
                if (data.sandboxed)
                    txt = txt.concat('<i>sandboxed : true</i><br>');
            }
            txt = txt.concat('<i>enabled : ' + Ext4.htmlEncode(data.enabled) + '</i><br>');
            txt = txt.concat('<i>external : ' + Ext4.htmlEncode(data.external) + '</i><br>');

            return txt;
        };

        var getEngineSpecificItems = function(record) {
            var items = [];
            if (record.editor === 'remoteRunner')
                items = getRemoteRunnerConfigItems(items, record);

            if (record.type === R_TYPE) {
                if (record.editor === 'docker') {
                    items = items.concat([{
                        name: 'pandocEnabled',
                        xtype: 'hidden',
                        value: true
                    }]);
                    items = getDockerConfigItems(items, record, DockerImageFields);
                }

                items.push({
                    fieldLabel: 'Sandboxed',
                    name: 'sandboxed',
                    id: 'editEngine_sandboxed',
                    labelAttrTpl: " data-qtitle='Mark as sandboxed' data-qtip='Mark the R engine as sandboxed'",
                    xtype: 'checkbox',
                    checked: record.sandboxed
                });

                if (record.editor !== 'docker') {
                    items.push({
                        fieldLabel: 'Use pandoc & rmarkdown',
                        name: 'pandocEnabled',
                        id: 'editEngine_pandocEnabled',
                        labelAttrTpl: " data-qtitle='Enable rmarkdown v2' data-qtip='Select this option if you have rmarkdown and pandoc installed. Please see knitr help documentation on labkey.org for more information.'",
                        xtype: 'checkbox',
                        checked: record.pandocEnabled
                    });
                }
            }
            else if (record.editor === 'jupyter') {
                items.push({
                    fieldLabel: 'Remote URL',
                    name: 'remoteUrl',
                    id: 'editEngine_remoteUrl',
                    labelAttrTpl: " data-qtitle='Remote URL' data-qtip='The URL of the service endpoint'",
                    value: record.remoteUrl
                });
            }
            return items;
        };

        // The runner's endpoint and staging bucket are site-wide, so this shows their status and links to the settings page
        var getRemoteRunnerConfigItems = function(items, record) {
            var configuredHtml = '<span style="color:green;" class="fa fa-check-circle"></span> configured';
            var notConfiguredHtml = '<span style="color:red;" class="fa fa-times-circle"></span> not configured';

            items.push({
                xtype: 'box',
                html: '<table><tr><td width="105"><label>Runner:</label></td><td>' +
                        (<%=remoteRunnerConfigured%> ? configuredHtml : notConfiguredHtml) +
                        ' <a href="cloudservices-configureRemoteRunner.view">settings</a></td></tr></table>'
            });

            // R engines get this checkbox below
            if (record.type !== R_TYPE) {
                items.push({
                    fieldLabel: 'Sandboxed',
                    name: 'sandboxed',
                    id: 'editEngine_sandboxed',
                    labelAttrTpl: " data-qtitle='Mark as sandboxed' data-qtip='Mark the engine as sandboxed'",
                    xtype: 'checkbox',
                    checked: record.sandboxed
                });
            }
            return items;
        };

        // adds docker engine specific config form items
        var getDockerConfigItems = function(items, record, imageFields) {
            items = items.concat([{
                name: 'dockerImageRowId',
                xtype: 'hidden',
                value: record.dockerImageRowId
            }]);

            var dockerConditionHtmlTpl = '<table>' +
                    '<tr>' +
                    '<td width="105"><label>' + '?LABEL?' + ':</label>' +
                    '</td>' +
                    '<td>' + '?CONTENT?' + '</td>' +
                    '</tr>' +
                    '</table>';

            var configuredHtml = '<span style="color:green;" class="fa fa-check-circle"></span>';
            var notConfiguredHtml = '<span style="color:red;" class="fa fa-times-circle"></span>\<a href="admin-customizeSite.view">site settings</a>';

            items = items.concat([{
                xtype: 'box',
                html: dockerConditionHtmlTpl.replace('?LABEL?', 'Base server URL (not localhost)').replace('?CONTENT?', <%=baseServerUrlSet%> ? configuredHtml : notConfiguredHtml)
            }]);

            items = items.concat([{
                xtype: 'box',
                html: dockerConditionHtmlTpl.replace('?LABEL?', 'Docker').replace('?CONTENT?', '<a href="docker-configure.view">docker</a>')
            }]);

            var dockerConfig = record.dockerImageConfig ? JSON.parse(record.dockerImageConfig) : {};
            var imageConfigFields = [];
            Ext4.iterate(imageFields, function(key, val) {
                var config = {
                    fieldLabel: val.label,
                    id: 'dockerimage-' + key,
                    name: 'dockerimage-' + key,
                    labelWidth: 200,
                    width: 500,
                    allowBlank: val.allowBlank !== undefined ? val.allowBlank : true,
                    value: dockerConfig[key]
                };
                if (val.hidden)
                    config.hidden = true;
                if (val.description) {
                    config.labelAttrTpl = " data-qtitle='" + Ext4.htmlEncode(val.label) + "' data-qtip='" + Ext4.htmlEncode(val.description) + "'";
                }
                imageConfigFields.push(config);
            });

            return items.concat(imageConfigFields);
        };

        var deleteSelected = function(grid) {
            var selections = grid.getSelectionModel().getSelection();

            if (selections.length == 0)
            {
                Ext4.Msg.show({title: 'Delete Engine Configuration', msg: 'There is no engine selected.', buttons: Ext4.Msg.OK, width: 200});
                return false;
            }

            var record = selections[0].data;
            var params = [];

            if (!record.external)
            {
                Ext4.Msg.show({title: 'Delete Engine Configuration', msg: 'JVM script engines cannot be deleted but you can disable them.', buttons: Ext4.Msg.OK, width: 300});
                return false;
            }

            if ((record.defaultContexts || []).length > 0 && getOtherEngines(record).length > 0) {
                // deletion of a site default engine is not allowed, unless it is the only engine of its language
                Ext4.Msg.show({title: 'Delete Engine Configuration', msg: 'A site default engine cannot be deleted. Please choose another engine as the site default prior to deleting this configuration.', buttons: Ext4.Msg.OK, width: 400});
                return false;
            }

            Ext4.Msg.confirm('Delete Engine Configuration', "Are you sure you wish to delete the selected configuration: " + record.name + "?", function(btn, text) {
                if (btn == 'yes')
                {
                    Ext4.Ajax.request({

                        url: LABKEY.ActionURL.buildURL("core", "scriptEnginesDelete"),
                        method: "POST",
                        jsonData : {
                            "rowId" : record.rowId,
                            "extensions" : record.extensions,
                            "type" : record.type
                        },
                        success: function(){grid.store.load();},
                        failure: function(){Ext4.Msg.alert("Delete Engine Configuration", "Deletion Failed");}
                    });
                }
            });
        };

        var editSelected = function(button, grid)
        {
            var selections = grid.getSelectionModel().getSelection();
            if (selections.length == 0)
            {
                Ext4.Msg.show({title: 'Edit Engine Configuration', msg: 'There is no engine selected.', buttons: Ext4.Msg.OK, width: 200});
                return false;
            }

            editRecord(button, grid, selections[0].data);
        };

        var editRecord= function(button, grid, record) {
            let formPanel = new Ext4.form.Panel({
                bodyStyle:'padding:5px 5px 0',
                defaultType: 'textfield',
                items: getFieldsForRecord(record)
            });

            let win = new Ext4.Window({
                title: 'Edit Engine Configuration',
                layout:'form',
                border: false,
                width: (record.editor === 'rserve' || record.editor === 'docker') ? 600 : 475,
                autoHeight : true,
                closeAction:'destroy',
                modal: true,
                items: formPanel,
                resizable: false,
                buttons: [{
                    text: 'Submit',
                    id: 'btn_submit',
                    hidden: <%=!hasAdminOpsPerms%>,
                    disabled: saveDisabled(record),
                    handler: function(){submitForm(win, formPanel, grid, record);}
                },{
                    text: <%=q(!hasAdminOpsPerms ? "Close" : "Cancel")%>,
                    id: 'btn_cancel',
                    handler: function(){win.close();}
                }]
            });

            win.show(button);
        };

        // returns the form fields for the configuration dialog
        var getAllFields = function(record) {
            let pathMapStore = new Ext4.data.JsonStore({
                fields: [{
                        name: 'localURI',
                        allowBlank: false
                    },{
                        name: 'remoteURI',
                        allowBlank: false
                    }
                ],
                idProperty: 'localURI',
                root: 'paths'
            });

            if (record.pathMap)
                pathMapStore.loadData(record.pathMap.paths);

            var languageVersionField = {
                fieldLabel: 'Language Version',
                name: 'languageVersion',
                id: 'editEngine_languageVersion',
                value: record.languageVersion
            };

            if (record.languageVersionOptions) {
                Ext4.apply(languageVersionField, {
                    xtype: 'combo',
                    store: Ext4.create('Ext.data.Store', {fields: ['value', 'label', 'description'], data: record.languageVersionOptions}),
                    valueField: 'value',
                    displayField: 'label',
                    queryMode: 'local',
                    editable: false,
                    forceSelection: true,
                    matchFieldWidth: false,
                    listConfig: {
                        minWidth: 420,
                        getInnerTpl: function() { return '<b>{label:htmlEncode}</b><br>{description:htmlEncode}'; }
                    }
                });
            }

            // standard fields at the top of the form
            var fields = [{
                fieldLabel: "Name",
                name: 'name',
                id: 'editEngine_name',
                allowBlank: false,
                value: record.name
            },{
                fieldLabel: 'Language',
                name: 'languageName',
                id: 'editEngine_languageName',
                allowBlank: false,
                value: record.languageName
            }, languageVersionField, {
                fieldLabel: 'File Extensions',
                name: 'extensions',
                id: 'editEngine_extensions',
                allowBlank: false,
                labelAttrTpl: " data-qtitle='File Extensions' data-qtip='The list of file extensions (separated by commas) that this engine is associated with'",
                value: record.extensions
            },{
                xtype: 'displayfield',
                fieldLabel: 'Runs On',
                name: 'runsOn',
                id: 'editEngine_runsOn',
                htmlEncode: true,
                hidden: !record.runsOn,
                value: record.runsOn
            },{
                fieldLabel: 'Machine Name',
                name: 'machine',
                id: 'editEngine_machine',
                labelAttrTpl: " data-qtitle='Machine Name' data-qtip='Specify the machine name or IP address that Rserve is running on'",
                allowBlank: false,
                value: record.machine,
                width: 275
            },{
                fieldLabel: 'Port',
                name: 'port',
                id: 'editEngine_port',
                labelAttrTpl: " data-qtitle='Port' data-qtip='The port used to connect to Rserve'",
                value: record.port,
                width: 275
            },{
                fieldLabel  : 'Data Exchange',
                name        : 'dataExchangeOptions',
                id          : 'editEngine_dataExchangeOptions',
                xtype       : 'fieldcontainer',
                labelAttrTpl: " data-qtitle='Data Exchange Options' data-qtip='Controls how files are exchanged between the Rserve and LabKey servers.'",
                items       : [{
                        xtype   : 'radiogroup',
                        width   : 300,
                        items : [{
                                boxLabel : 'Auto',
                                boxLabelAttrTpl: " data-qtitle='Auto' data-qtip='Assumes no sharing, files are copied/sent to remote services regardless of the location of the remote Rserve server.'",
                                name : 'fileExchange',
                                inputValue : FILE_EXCHANGE_CLOUD,
                                checked : (record.fileExchange === FILE_EXCHANGE_CLOUD || !record.fileExchange )
                            },{
                                boxLabel : 'Local',
                                boxLabelAttrTpl: " data-qtitle='Local' data-qtip='Assumes all instances are on the same local file system.'",
                                name : 'fileExchange',
                                inputValue : FILE_EXCHANGE_LOCAL,
                                checked : (record.fileExchange === FILE_EXCHANGE_LOCAL)
                            },{
                                boxLabel : 'Mapped',
                                boxLabelAttrTpl: " data-qtitle='Mapped' data-qtip='Establishes a shared file system using mapped local and remote file system paths.'",
                                name : 'fileExchange',
                                inputValue : FILE_EXCHANGE_MAPPED,
                                checked : (record.fileExchange === FILE_EXCHANGE_MAPPED)
                        }
                        ],
                        listeners : {
                            'change': function (cb, value) {
                                cb.up('panel').down('gridpanel[name=pathMap]').setVisible(value.fileExchange === FILE_EXCHANGE_MAPPED);
                                var supported = getSupportedContexts(record, value.fileExchange);
                                Ext4.each(CONTEXTS, function(context) {
                                    var box = Ext4.getCmp('editEngine_default_' + context);
                                    if (!box || box.readOnly)
                                        return;
                                    var isSupported = supported.indexOf(context) !== -1;
                                    if (!isSupported)
                                        box.setValue(false);
                                    else if (box.isDisabled() && !record.rowId && !getOtherSiteDefault(record, context))
                                        box.setValue(true);
                                    box.setDisabled(!isSupported);
                                });
                            }
                        }
                    },{
                        xtype: 'gridpanel',
                        name: 'pathMap',
                        id: 'editEngine_pathMap',
                        hidden : record.fileExchange !== FILE_EXCHANGE_MAPPED,
                        stripeRows: true,
                        autoEncode: true,
                        enableColumnHide: false,
                        store: pathMapStore,
                        plugins: [
                            Ext4.create('Ext.grid.plugin.CellEditing', {
                                clicksToEdit: 1
                            })
                        ],
                        columns: [{
                            id: 'localURI',
                            header: 'Local',
                            dataIndex: 'localURI',
                            editable: true,
                            editor: 'textfield',
                            width: 225,
                            renderer: 'htmlEncode'
                        },{
                            id: 'remoteURI',
                            header: 'Remote',
                            dataIndex: 'remoteURI',
                            editable: true,
                            editor: 'textfield',
                            width: 225,
                            renderer: 'htmlEncode'
                        }
                        ],
                        tbar: [{
                            text: 'Add',
                            handler: function () {
                                var data = {'localURI': '', 'remoteURI': ''};
                                pathMapStore.add(data);
                            }
                        },{
                            text: 'Remove',
                            handler: function (btn, evt, a, b) {
                                var grid = Ext4.getCmp('editEngine_pathMap');
                                if (grid) {
                                    var record = grid.getSelectionModel().getSelection();
                                    pathMapStore.remove(record);
                                }
                            }
                        }
                        ],
                        width: 470,
                        height: 160,
                        viewConfig: {forceFit: true}
                    }
                ]
            },{
                xtype: 'checkbox',
                fieldLabel: 'Change Password',
                id: 'editEngine_changePassword',
                name: 'changePassword',
                uncheckedValue: 'false',
                listeners: {
                    scope: this,
                    'change': function (cb, value) {
                        cb.up('panel').down('textfield[name=user]').setDisabled(!value);
                        cb.up('panel').down('textfield[name=password]').setDisabled(!value);
                    }
                }
            },{
                fieldLabel: 'Remote User',
                name: 'user',
                id: 'editEngine_user',
                labelAttrTpl: " data-qtitle='Remote User' data-qtip='The user for the remote service login'",
                disabled: true,
                value: record.user,
                width: 275
            },{
                fieldLabel: 'Remote Password',
                name: 'password',
                id: 'editEngine_password',
                labelAttrTpl: " data-qtitle='Remote Password' data-qtip='The password for the remote service login account'",
                inputType: 'password',
                disabled: true,
                width: 275
            },{
                fieldLabel: 'Program Path',
                name: 'exePath',
                id: 'editEngine_exePath',
                labelAttrTpl: " data-qtitle='Program Path' data-qtip='Specify the absolute path to the program including the program itself'",
                allowBlank: false,
                value: record.exePath,
                disabled: !record.external,
                width: 275
            },{
                fieldLabel: 'Program Command',
                name: 'exeCommand',
                id: 'editEngine_exeCommand',
                labelAttrTpl: " data-qtitle='Program Command' data-qtip='The command used when the program is invoked'",
                disabled: !record.external,
                value: record.exeCommand,
                width: 275
            },{
                fieldLabel: 'Output File Name',
                name: 'outputFileName',
                id: 'editEngine_outputFileName',
                value: record.outputFileName,
                labelAttrTpl: " data-qtitle='Output File Name' data-qtip='If the console output is written to a file, the name should be specified here. The substitution syntax \\${scriptName} will be replaced with the name (minus the extension) of the script being executed.'",
                disabled: !record.external,
                readOnly: record.editor === 'docker'
            }];

            // engine specific fields
            fields = fields.concat(getEngineSpecificItems(record));

            if (record.external && record.kind)
                fields.push(getSiteDefaultField(record));

            // standard fields at the bottom of the form
            fields = fields.concat([{
                fieldLabel: 'Enabled',
                name: 'enabled',
                id: 'editEngine_enabled',
                labelAttrTpl: " data-qtitle='Enable Engine' data-qtip='If a script engine is disabled, it cannot be used to run reports and scripts'",
                xtype: 'checkbox',
                checked: record.enabled
            },{
                name: 'external',
                xtype: 'hidden',
                value: record.external
            },{
                name: 'rowId',
                xtype: 'hidden',
                value: record.rowId
            },{
                name: 'type',
                xtype: 'hidden',
                value: record.type
            },{
                name: 'kind',
                xtype: 'hidden',
                value: record.kind
            }]);

            return fields;
        };

        var getFieldsForRecord = function(record) {
            // JVM engines have no provider, so they show the local fields
            var editor = record.editor || 'local';
            var items = [];

            Ext4.each(getAllFields(record), function(rec){
                switch (rec.name) {
                    case 'machine':
                    case 'port':
                    case 'dataExchangeOptions' :
                    case 'changePassword':
                    case 'user':
                    case 'password':
                        if (editor === 'rserve')
                            items.push(rec);
                        break;
                    case 'exePath':
                        if (editor === 'local')
                            items.push(rec);
                        break;
                    case 'exeCommand':
                        if (editor === 'local' || editor === 'rserve')
                            items.push(rec);
                        break;
                    default:
                        items.push(rec);
                        break;
                }
            });

            // do any configuration on the fields, enabled, disabled, editable etc.
            Ext4.each(items, function(item){
                switch (item.name) {
                    case 'languageVersion':
                        item.readOnly = !record.external && !record.languageVersionOptions;
                        break;
                    case 'name':
                    case 'machine':
                    case 'port':
                        item.readOnly = !record.external;
                        break;
                    case 'languageName':
                    case 'extensions':
                        if (editor !== 'jupyter')
                            item.readOnly = (!record.external || editor === 'docker');
                        break;
                    case 'outputFileName':
                        item.hidden = editor === 'jupyter';
                        break;
                }
            });

            return items;
        };

        var saveDisabled = function(record) {
            if (record.editor === 'docker')
                return <%=(!baseServerUrlSet)%>;
            return false;
        };

        var submitForm = function(win, panel, grid, record) {
            // client side validation
            var form = panel.getForm();
            if (form && !form.isValid())
            {
                Ext4.Msg.show({title: 'Engine Definition', msg: 'Not all fields have been properly completed.', buttons: Ext4.Msg.OK, width: 300});
                return false;
            }

            var values = form.getFieldValues();
            delete values.runsOn;

            if (Ext4.getCmp('editEngine_defaultContexts')) {
                var defaultContexts = CONTEXTS.filter(function(context) {
                    delete values['defaultContext_' + context];
                    return Ext4.getCmp('editEngine_default_' + context).getValue();
                });
                values.defaultContexts = defaultContexts;
                var submitted = getSubmittedLanguage(record, values);

                if (defaultContexts.length > 0 && !values.enabled) {
                    Ext4.Msg.show({title: 'Engine Definition', msg: 'Engine must be enabled to set defaults.', buttons: Ext4.Msg.OK, width: 200});
                    return false;
                }

                if (record.type === R_TYPE) {
                    var missing = CONTEXTS.filter(function(context) {
                        return defaultContexts.indexOf(context) === -1 && !getOtherSiteDefault(submitted, context) && !Ext4.getCmp('editEngine_default_' + context).isDisabled();
                    });
                    if (missing.length > 0) {
                        Ext4.Msg.show({title: 'Engine Definition', msg: 'Site default R engine missing for ' + missing.map(function(context) { return CONTEXT_LABELS[context].toLowerCase(); }).join(', ') + '. You must specify one R engine to be the site default.', buttons: Ext4.Msg.OK, width: 300});
                        return false;
                    }
                }

                var replaced = [];
                Ext4.each(defaultContexts, function(context) {
                    var other = getOtherSiteDefault(submitted, context);
                    if (other)
                        replaced.push(CONTEXT_LABELS[context].toLowerCase() + " (currently '" + other.name + "')");
                });
                if (replaced.length > 0 && !confirm("Are you sure you want to set '" + values.name + "' as the site default for " + replaced.join(', ') + "?"))
                    return;
            }

            if (values.fileExchange === FILE_EXCHANGE_MAPPED) {
                // Get the pathMap store data as an array of JSON objects of the form: {'localURI':'A', 'remoteURI':'B'}
                if (panel.items.get('editEngine_dataExchangeOptions')) {
                    var pathMapItem = panel.items.get('editEngine_dataExchangeOptions').items.get('editEngine_pathMap');
                    if (pathMapItem)
                    {
                        var pathMapDatas = Ext4.pluck(pathMapItem.store.data.items, 'data');
                        values['pathMap'] = {
                            paths: pathMapDatas
                        };
                    }
                }
            }

            if (record.editor === 'docker') {
                var imageConfig = {};
                Ext4.iterate(DockerImageFields, function(key, val) {
                    var field = panel.items.get('dockerimage-' + key);
                    if (field) {
                        imageConfig[key] = field.getValue();
                    }
                });
                values['dockerImageConfig'] = JSON.stringify(imageConfig);
            }

            Ext4.Ajax.request({
                url: LABKEY.ActionURL.buildURL("core", "scriptEnginesSave"),
                method: 'POST',
                jsonData: values,
                success: function(resp, opt){
                    var o = Ext4.decode(resp.responseText);
                    if (o.success)
                    {
                        win.close();
                        grid.store.load();
                    }
                    else
                        handleFailure(resp, opt);
                },
                failure: handleFailure
            })
        };

        var handleFailure = function(resp, opt) {
            var jsonResp = Ext4.decode(resp.responseText);
            if (jsonResp) {
                var errorHTML = '';
                if (jsonResp.errors) {
                    errorHTML = jsonResp.errors.filter(function(error) { return error.msg; })
                            .map(function(error) { return Ext4.htmlEncode(error.msg); })
                            .join('<br>');
                }
                else if (jsonResp.exception) {
                    errorHTML = Ext4.htmlEncode(jsonResp.exception);
                }
                Ext4.Msg.alert('Error', errorHTML);
            }
            else {
                LABKEY.Utils.displayAjaxErrorResponse(resp, opt);
            }
        };

        var showEngines = function() {
            var store = new Ext4.data.Store({
                model: 'LABKEY.model.ScriptEngineModel',
                proxy: {
                    type: 'ajax',
                    url: LABKEY.ActionURL.buildURL("core", "scriptEnginesSummary", <%=q(getContainer().getPath())%>),
                    reader: {
                        type: 'json',
                        root: 'views'
                    }
                },
                autoLoad: true,
                listeners: {
                    load: function (store, records, options) {
                        defaultR = null;
                        countR = 0;
                        Ext4.each(records, function (rec) {
                            if (rec.data && rec.data.type === R_TYPE) {
                                if ((rec.data.defaultContexts || []).indexOf('report') !== -1)
                                    defaultR = rec.data;
                                countR++;
                            }
                        });

                        // Availability can depend on the configured engines, such as the single Perl engine
                        loadEngineKinds();
                    }
                },
                sorters: [{property: 'languageName', direction: "ASC"},
                    {property: 'name', direction: "ASC"}]
            });

            addMenu = Ext4.create('Ext.menu.Menu', {
                id: 'mainMenu',
                cls: 'extContainer',
                items: []
            });

            grid = new Ext4.grid.Panel({
                el:'enginesGrid',
                autoScroll:false,
                autoHeight:true,
                enableHdMenu: false,
                width:850,
                store: store,
                listeners: {
                    itemdblclick: function(comp, record, item, index, e, eOpts) {
                        e.stopEvent();
                        editSelected(e, comp);
                    }
                },
                columns:[
                    {header:'Name', dataIndex:'name', minWidth: 180, renderer:renderNameColumn},
                    {header:'Language', dataIndex:'languageName'},
                    {header:'Language Version', dataIndex:'languageVersion', renderer:renderLanguageVersionColumn},
                    {header:'File Extensions', dataIndex:'extensions'},
                    {header:'Remote', dataIndex:'remote'},
                    {header:'Site Default For', dataIndex:'defaultContexts', renderer:renderDefaultContextsColumn},
                    {header:'Application Location', dataIndex:'exePath', hidden:true},
                    {header:'Run Command', dataIndex:'exeCommand', hidden:true},
                    {header:'Output File Name', dataIndex:'outputFileName', hidden:true}
                ],
                forceFit: true,
                buttons: [
                    {text:'Add', id: 'btn_addEngine', menu: addMenu, hidden: <%=!hasAdminOpsPerms%>},
                    {text:'Delete', id: 'btn_deleteEngine', listeners:{click:function(button, event) {deleteSelected(grid);}}, hidden: <%=!hasAdminOpsPerms%>},
                    {text:'Edit', id: 'btn_editEngine', listeners:{click:function(button, event) {editSelected(button, grid);}}, hidden: <%=!hasAdminOpsPerms%>},
                    {text:'Done', id: 'btn_done', listeners:{click:function(button, event) {window.location = LABKEY.ActionURL.buildURL('admin', 'showAdmin');}}}
                ],
                buttonAlign:'left'
            });
            grid.render();
        };

        // Builds the Add menu from the engine kinds the server offers
        var loadEngineKinds = function() {
            Ext4.Ajax.request({
                url: LABKEY.ActionURL.buildURL('core', 'scriptEngineKinds'),
                method: 'GET',
                success: function(resp) {
                    var kinds = Ext4.decode(resp.responseText).kinds;
                    addMenu.removeAll();
                    Ext4.each(kinds, function(kind) {
                        var text = Ext4.htmlEncode(kind.menuLabel);
                        addMenu.add({
                            id: 'add_' + kind.type + '_' + kind.kind,
                            text: text,
                            // consider not adding the menu item if the engine is not available
                            disabled: !kind.available,
                            handler: function(item) { addEngine(item, kind); }
                        });
                    });
                },
                failure: handleFailure
            });
        };

        var addEngine = function(button, kind) {
            var record = Ext4.apply({editor: kind.editor, runsOn: kind.runsOn}, Ext4.clone(kind.template));
            // A new engine becomes the site default wherever its language has none
            record.supportedContexts = getSupportedContexts(record, record.fileExchange);
            record.defaultContexts = record.supportedContexts.filter(function(context) { return !getOtherSiteDefault(record, context); });
            if (record.type === R_TYPE) {
                if (countR > 0 && !defaultR) {
                    Ext4.Msg.confirm('Site default missing', "None of the existing R engine(s) has been set as 'Site Default'. A site default must be specified in order to add additional R engines. Continue?", function (btn) {
                        if (btn === 'yes')
                            editRecord(button, grid, record);
                    });
                    return;
                }
            }
            editRecord(button, grid, record);
        };

        var init = function() {
            Ext4.define('LABKEY.model.ScriptEngineModel', {
                extend: 'Ext.data.Model',
                fields: [
                    {name:'name'},
                    {name:'exePath'},
                    {name:'exeCommand'},
                    {name:'machine'},
                    {name:'port'},
                    {name:'fileExchange'},
                    {name:'pathMap'},
                    {name:'user'},
                    {name:'password'},
                    {name:'extensions'},
                    {name:'languageName'},
                    {name:'languageVersion'},
                    {name:'languageVersionOptions'},
                    {name:'rowId'},
                    {name:'type'},
                    {name:'sandboxed', type:'boolean'},
                    {name:'enabled', type:'boolean'},
                    {name:'external', type:'boolean'},
                    {name:'remote', type:'boolean'},
                    {name:'kind'},
                    {name:'editor'},
                    {name:'runsOn'},
                    {name:'available', type:'boolean'},
                    {name:'defaultContexts'},
                    {name:'supportedContexts'},
                    {name:'docker', type:'boolean'},
                    {name:'dockerImageRowId'},
                    {name:'dockerImageConfig'},
                    {name:'outputFileName'},
                    {name:'pandocEnabled', type:'boolean'},
                    {name:'remoteUrl'}
                ]
            });
            showEngines();
        };

        Ext4.onReady(init);
    })();
</script>

<labkey:errors/>

<labkey:panel title="Scripting Engine Configurations">
    <%=getTroubleshooterWarning(hasAdminOpsPerms, HtmlString.unsafe("<br>"))%>
    <p>
        A scripting engine enables the execution of scripting code on the server, for example, in a report or a QC validation script.
        Scripting languages like JavaScript, R, and Perl can be configured below.
        For details see <%=helpLink("configureScripting", "Configure Scripting Engines")%>.
    </p>

    <div id="enginesGrid" class="extContainer"></div>
</labkey:panel>


