/*
 * Copyright (c) 2011-2026 LabKey Corporation
 *
 * Licensed under the Apache License, Version 2.0: http://www.apache.org/licenses/LICENSE-2.0
 */

function showQCFlagToggleWindow(schemaName, runId, editable) {
    var canUpdate = editable && LABKEY.user.canUpdate;
    var errorMessage = function (error, fallback) {
        return error && error.exception ? error.exception : fallback;
    };

    LABKEY.Query.selectRows({
        schemaName: schemaName,
        queryName: 'QCFlags',
        containerFilter: LABKEY.Query.containerFilter.allFolders,
        filterArray: [LABKEY.Filter.create('Run/RowId', runId)],
        columns: 'RowId,FlagType,Description,Comment,Enabled,Run/Folder/Path',
        sort: 'FlagType,RowId',
        success: function (data) {
            var rows = data.rows;
            // Flags live in the run's folder, which can differ from the current one under allFolders.
            var containerPath = rows.length ? rows[0]['Run/Folder/Path'] : LABKEY.container.path;

            LABKEY.Utils.modal('Run QC Flags', null, function () {
                var modal = $('#lk-utils-modal');
                // The modal element is shared with other dialogs on the page, so undo the widening on close.
                modal.find('.modal-dialog').addClass('modal-lg');
                modal.one('hidden.bs.modal', function () {
                    modal.find('.modal-dialog').removeClass('modal-lg');
                });
                modal.find('h2.modal-title').replaceWith('<h4 class="modal-title">Run QC Flags</h4>');

                var html = [
                    '<table class="table table-condensed qcflag-table"><thead><tr>',
                    '<th>Enabled</th><th>Flag</th><th>Description</th><th>Comment</th>',
                    '</tr></thead><tbody>'
                ];
                rows.forEach(function (row) {
                    html.push(
                        '<tr>',
                        '<td><input type="checkbox" name="enabled" aria-label="Enabled: ', LABKEY.Utils.encodeHtml(row.FlagType), '"',
                            row.Enabled ? ' checked' : '', canUpdate ? '' : ' disabled', '></td>',
                        '<td class="text-nowrap">', LABKEY.Utils.encodeHtml(row.FlagType), '</td>',
                        '<td>', LABKEY.Utils.encodeHtml(row.Description), '</td>',
                        '<td>', canUpdate
                            ? '<textarea name="comment" class="form-control" rows="1" aria-label="Comment: ' + LABKEY.Utils.encodeHtml(row.FlagType) + '">' + LABKEY.Utils.encodeHtml(row.Comment) + '</textarea>'
                            : LABKEY.Utils.encodeHtml(row.Comment), '</td>',
                        '</tr>'
                    );
                });
                html.push(
                    '</tbody></table>',
                    '<div class="labkey-error qcflag-error"></div>',
                    '<div class="text-right">',
                    canUpdate
                        ? '<button type="button" class="btn btn-primary qcflag-save" disabled>Save</button> '
                          + '<button type="button" class="btn btn-default qcflag-close">Cancel</button>'
                        : '<button type="button" class="btn btn-default qcflag-close">OK</button>',
                    '</div>'
                );

                var body = $('#modal-fn-body').html(html.join(''));

                body.on('change input', 'input, textarea', function () {
                    body.find('.qcflag-save').prop('disabled', false);
                });
                body.on('click', '.qcflag-close', function () {
                    modal.modal('hide');
                });
                body.on('click', '.qcflag-save', function () {
                    var saveBtn = $(this);
                    var updates = [];
                    body.find('tbody tr').each(function (i) {
                        var tr = $(this), orig = rows[i];
                        var enabled = tr.find('[name=enabled]').prop('checked');
                        var textarea = tr.find('[name=comment]')[0];
                        // defaultValue has the browser's normalization of the stored comment (CRLF, leading newline), so it compares cleanly with value.
                        var commentChanged = textarea.value !== textarea.defaultValue;
                        if (enabled !== orig.Enabled || commentChanged) {
                            var update = { RowId: orig.RowId, Enabled: enabled };
                            if (commentChanged)
                                update.Comment = textarea.value;
                            updates.push(update);
                        }
                    });
                    if (!updates.length) {
                        modal.modal('hide');
                        return;
                    }

                    saveBtn.prop('disabled', true).text('Saving...');
                    LABKEY.Query.updateRows({
                        schemaName: schemaName,
                        queryName: 'QCFlags',
                        containerPath: containerPath,
                        rows: updates,
                        success: function () {
                            window.location.reload();
                        },
                        failure: function (error) {
                            saveBtn.prop('disabled', false).text('Save');
                            body.find('.qcflag-error').text(errorMessage(error, 'Save failed.'));
                        }
                    });
                });
            });
        },
        failure: function (error) {
            LABKEY.Utils.alert('Run QC Flags', errorMessage(error, 'Unable to load QC flags.'));
        }
    });
}
