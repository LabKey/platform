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
package org.labkey.list.model;

import org.apache.logging.log4j.Logger;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.Test;
import org.labkey.api.admin.FolderArchiveDataTypes;
import org.labkey.api.admin.FolderExportContext;
import org.labkey.api.admin.StaticLoggerGetter;
import org.labkey.api.attachments.AttachmentService;
import org.labkey.api.attachments.InputStreamAttachmentFile;
import org.labkey.api.collections.CaseInsensitiveHashMap;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.TableInfo;
import org.labkey.api.exp.PropertyType;
import org.labkey.api.exp.list.ListDefinition;
import org.labkey.api.exp.list.ListItem;
import org.labkey.api.exp.list.ListService;
import org.labkey.api.query.BatchValidationException;
import org.labkey.api.query.QueryUpdateService;
import org.labkey.api.security.User;
import org.labkey.api.test.TestTimeout;
import org.labkey.api.util.TestContext;
import org.labkey.api.util.logging.LogHelper;
import org.labkey.api.writer.MemoryVirtualFile;
import org.labkey.list.view.ListItemAttachmentParent;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;

// Archive attachment files are paired with rows by position among same-named values
@TestTimeout(TestTimeout.DEFAULT * 5)
public class ListAttachmentExportImportTestCase extends ListQueryUpdateService.ListTestSupport
{
    private static final Logger LOG = LogHelper.getLogger(ListAttachmentExportImportTestCase.class, "List attachment export/import test");

    private static final String SOURCE_PROJECT = "ListAttachmentExportImportTest Source";
    private static final String TARGET_PROJECT = "ListAttachmentExportImportTest Target";
    private static final String LIST_NAME = "AttachmentRoundTrip";
    private static final String ATTACHMENT_FIELD = "File";
    private static final String FILE_NAME = "image.png";

    private User _user;
    private Container _source;
    private Container _target;
    private ListDefinition _list;

    // ListWriter exports every list in the folder, so each test starts from empty folders
    @Before
    public void setup() throws Exception
    {
        _user = TestContext.get().getUser();

        cleanup();
        _source = ContainerManager.ensureContainer(SOURCE_PROJECT, _user);
        _target = ContainerManager.ensureContainer(TARGET_PROJECT, _user);
        _list = createList(_source, _user, LIST_NAME, ListDefinition.KeyType.Varchar, Map.of(ATTACHMENT_FIELD, PropertyType.ATTACHMENT));
    }

    @AfterClass
    public static void cleanup()
    {
        deleteProject(SOURCE_PROJECT);
        deleteProject(TARGET_PROJECT);
    }

    private QueryUpdateService updateService(ListDefinition list)
    {
        TableInfo table = list.getTable(_user);
        assertNotNull("expected the list table to resolve", table);
        QueryUpdateService qus = table.getUpdateService();
        assertNotNull("expected an update service", qus);
        return qus;
    }

    private void insertRow(String key, String content) throws Exception
    {
        Map<String, Object> row = new CaseInsensitiveHashMap<>();
        row.put(KEY_NAME, key);
        row.put(ATTACHMENT_FIELD, new InputStreamAttachmentFile(new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)), FILE_NAME));

        BatchValidationException errors = new BatchValidationException();
        updateService(_list).insertRows(_user, _source, List.of(row), errors, null, null);
        if (errors.hasErrors())
            throw errors.getLastRowError();
    }

    private String attachmentContent(ListDefinition list, Container c, String key) throws Exception
    {
        ListItem item = list.getListItem(key, _user, c);
        assertNotNull("expected list item '" + key + "' in " + c.getPath(), item);

        try (InputStream is = AttachmentService.get().getInputStream(new ListItemAttachmentParent(item.getEntityId(), c), FILE_NAME))
        {
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private MemoryVirtualFile exportLists() throws Exception
    {
        MemoryVirtualFile listsDir = new MemoryVirtualFile();
        FolderExportContext ctx = new FolderExportContext(_user, _source, Set.of(FolderArchiveDataTypes.LIST_DATA), "new", new StaticLoggerGetter(LOG));
        assertTrue("expected the list to be exported", new ListWriter().write(_source, _user, listsDir, ctx));
        return listsDir;
    }

    private ListDefinition importArchive(MemoryVirtualFile listsDir, boolean merge) throws Exception
    {
        List<String> errors = new LinkedList<>();
        new ListImporter(new ListImportContext(null, merge)).processMany(listsDir, _target, _user, errors, LOG);
        assertEquals("import errors", List.of(), errors);

        ListDefinition imported = ListService.get().getList(_target, LIST_NAME);
        assertNotNull("expected the list to be imported", imported);
        return imported;
    }

    @Test
    public void duplicateAttachmentNamesSurviveExportImport() throws Exception
    {
        // An unsorted select returns insertion order (Zeta, Alpha), unlike the TSV's key order (Alpha, Zeta)
        insertRow("Zeta", "zeta-content");
        insertRow("Alpha", "alpha-content");

        assertEquals("source Alpha attachment", "alpha-content", attachmentContent(_list, _source, "Alpha"));
        assertEquals("source Zeta attachment", "zeta-content", attachmentContent(_list, _source, "Zeta"));

        ListDefinition imported = importArchive(exportLists(), false);

        assertEquals("imported Alpha attachment", "alpha-content", attachmentContent(imported, _target, "Alpha"));
        assertEquals("imported Zeta attachment", "zeta-content", attachmentContent(imported, _target, "Zeta"));
    }

    @Test
    public void mergeIntoNonEmptyTargetKeepsAttachmentsAligned() throws Exception
    {
        insertRow("Alpha", "alpha-content");
        insertRow("Beta", "beta-content");

        MemoryVirtualFile listsDir = exportLists();
        ListDefinition imported = importArchive(listsDir, false);

        // Alpha stays unchanged in the merge while Beta is re-inserted from the archive
        updateService(imported).deleteRows(_user, _target, List.of(Map.of(KEY_NAME, "Beta")), null, null);
        assertNull("expected Beta to be deleted", imported.getListItem("Beta", _user, _target));

        importArchive(listsDir, true);

        assertEquals("merged Alpha attachment", "alpha-content", attachmentContent(imported, _target, "Alpha"));
        assertEquals("merged Beta attachment", "beta-content", attachmentContent(imported, _target, "Beta"));
    }
}
