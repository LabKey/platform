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
package org.labkey.test.tests.assay;

import org.jetbrains.annotations.Nullable;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.experimental.categories.Category;
import org.labkey.remoteapi.CommandException;
import org.labkey.remoteapi.Connection;
import org.labkey.remoteapi.assay.ImportRunCommand;
import org.labkey.remoteapi.assay.ImportRunResponse;
import org.labkey.remoteapi.query.ContainerFilter;
import org.labkey.remoteapi.query.Filter;
import org.labkey.test.BaseWebDriverTest;
import org.labkey.test.TestFileUtils;
import org.labkey.test.TestTimeoutException;
import org.labkey.test.categories.Assays;
import org.labkey.test.categories.Daily;
import org.labkey.test.params.assay.GeneralAssayDesign;
import org.labkey.test.util.ApiPermissionsHelper;
import org.labkey.test.util.EscapeUtil;
import org.labkey.test.util.PermissionsHelper.MemberType;

import java.io.File;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;
import static org.labkey.test.util.PermissionsHelper.AUTHOR_ROLE;
import static org.labkey.test.util.PermissionsHelper.EDITOR_ROLE;

/** importRun must only reuse a batch or re-import a run from the same folder and assay. */
@Category({Daily.class, Assays.class})
public class AssayImportRunScopeTest extends BaseWebDriverTest
{
    private static final String ASSAY_NAME = "ScopeAssay";
    private static final String OTHER_ASSAY_NAME = "OtherScopeAssay";
    private static final String FOLDER_A = "FolderA";
    private static final String FOLDER_B = "FolderB";
    private static final String EDITOR = "scope_editor@assayimportrunscope.test";
    private static final String AUTHOR = "scope_author@assayimportrunscope.test";
    private static final File DATA_FILE = TestFileUtils.getSampleData("assay/GPAT_Run1.tsv");

    private static int _assayA;
    private static int _assayB;
    private static int _otherAssayA;

    @BeforeClass
    public static void setupProject() throws Exception
    {
        AssayImportRunScopeTest init = getCurrentTest();
        init.doSetup();
    }

    private void doSetup() throws Exception
    {
        _containerHelper.createProject(getProjectName(), "Assay");
        _containerHelper.createSubfolder(getProjectName(), FOLDER_A, "Assay");
        _containerHelper.createSubfolder(getProjectName(), FOLDER_B, "Assay");

        Connection admin = createDefaultConnection();
        _assayA = new GeneralAssayDesign(ASSAY_NAME).createAssay(pathA(), admin).getProtocolId();
        _assayB = new GeneralAssayDesign(ASSAY_NAME).createAssay(pathB(), admin).getProtocolId();
        _otherAssayA = new GeneralAssayDesign(OTHER_ASSAY_NAME).createAssay(pathA(), admin).getProtocolId();

        _userHelper.createUser(EDITOR);
        _userHelper.createUser(AUTHOR);
        ApiPermissionsHelper permissions = new ApiPermissionsHelper(this);
        permissions.addMemberToRole(EDITOR, EDITOR_ROLE, MemberType.user, pathA());
        permissions.addMemberToRole(AUTHOR, AUTHOR_ROLE, MemberType.user, pathA());
    }

    @Override
    protected void doCleanup(boolean afterTest) throws TestTimeoutException
    {
        super.doCleanup(afterTest);
        _userHelper.deleteUsers(false, EDITOR, AUTHOR);
    }

    @Test
    public void testReRunFromOtherFolderRejected() throws Exception
    {
        ImportRunResponse runB = importRun(createDefaultConnection(), pathB(), _assayB, null, null);

        expectStatus(404, () -> importRunAs(EDITOR, pathA(), _assayA, null, runB.getRunId()));
        assertNull("Run in other folder should not be replaced", replacedBy(pathB(), runB.getRunId()));
    }

    @Test
    public void testBatchFromOtherFolderRejected() throws Exception
    {
        ImportRunResponse runB = importRun(createDefaultConnection(), pathB(), _assayB, null, null);

        expectStatus(404, () -> importRunAs(EDITOR, pathA(), _assayA, runB.getBatchId(), null));
        assertEquals("Batch in other folder should not gain a run", 1, runsInBatch(pathB(), runB.getBatchId()));
    }

    @Test
    public void testReRunFromOtherAssayRejected() throws Exception
    {
        ImportRunResponse otherRun = importRun(createDefaultConnection(), pathA(), _otherAssayA, null, null);

        expectStatus(404, () -> importRunAs(EDITOR, pathA(), _assayA, null, otherRun.getRunId()));
    }

    @Test
    public void testReplaceRequiresUpdatePermission() throws Exception
    {
        ImportRunResponse runA = importRun(createDefaultConnection(), pathA(), _assayA, null, null);

        expectStatus(403, () -> importRunAs(AUTHOR, pathA(), _assayA, null, runA.getRunId()));
        assertNull("Run should not be replaced without update permission", replacedBy(pathA(), runA.getRunId()));
    }

    @Test
    public void testSameFolderImportsStillWork() throws Exception
    {
        ImportRunResponse first = importRunAs(EDITOR, pathA(), _assayA, null, null);

        ImportRunResponse sameBatch = importRunAs(EDITOR, pathA(), _assayA, first.getBatchId(), null);
        assertEquals("Run should join the existing batch", first.getBatchId(), sameBatch.getBatchId());

        ImportRunResponse reRun = importRunAs(EDITOR, pathA(), _assayA, null, first.getRunId());
        assertEquals("Old run should be replaced by the re-import", Integer.valueOf(reRun.getRunId()), replacedBy(pathA(), first.getRunId()));

        // A run can only be replaced once
        expectStatus(404, () -> importRunAs(EDITOR, pathA(), _assayA, null, first.getRunId()));
    }

    private ImportRunResponse importRun(Connection cn, String path, int assayId, @Nullable Integer batchId, @Nullable Integer reRunId) throws Exception
    {
        // ImportRunCommand has no reRunId setter
        ImportRunCommand command = new ImportRunCommand(assayId, DATA_FILE)
        {
            @Override
            protected Map<String, Object> createParameterMap()
            {
                Map<String, Object> params = super.createParameterMap();
                if (reRunId != null)
                    params.put("reRunId", reRunId);
                return params;
            }
        };
        if (batchId != null)
            command.setBatchId(batchId);
        return command.execute(cn, path);
    }

    // Impersonation sticks to the shared session, so always stop it before the admin calls that follow
    private ImportRunResponse importRunAs(String user, String path, int assayId, @Nullable Integer batchId, @Nullable Integer reRunId) throws Exception
    {
        Connection cn = createDefaultConnection().impersonate(user);
        try
        {
            return importRun(cn, path, assayId, batchId, reRunId);
        }
        finally
        {
            cn.stopImpersonating();
        }
    }

    private interface ApiCall
    {
        void run() throws Exception;
    }

    private void expectStatus(int expected, ApiCall call) throws Exception
    {
        try
        {
            call.run();
            fail("Expected HTTP " + expected + " but the import succeeded");
        }
        catch (CommandException e)
        {
            assertEquals("Unexpected status: " + e.getMessage(), expected, e.getStatusCode());
        }
    }

    private @Nullable Integer replacedBy(String path, int runId) throws Exception
    {
        // exp.Runs, because the assay's Runs query hides replaced runs by default
        var rows = executeSelectRowCommand("exp", "Runs", ContainerFilter.Current, path,
                List.of(new Filter("RowId", runId))).getRows();
        assertEquals("Run " + runId + " should exist", 1, rows.size());
        Object value = rows.get(0).get("ReplacedByRun");
        return value == null ? null : ((Number) value).intValue();
    }

    private int runsInBatch(String path, int batchId) throws Exception
    {
        var rows = executeSelectRowCommand(runsSchema(), "Runs", ContainerFilter.Current, path,
                List.of(new Filter("Batch", batchId))).getRows();
        assertNotNull(rows);
        return rows.size();
    }

    private String runsSchema()
    {
        return "assay.General." + EscapeUtil.fieldKeyEncodePart(ASSAY_NAME);
    }

    private String pathA()
    {
        return getProjectName() + "/" + FOLDER_A;
    }

    private String pathB()
    {
        return getProjectName() + "/" + FOLDER_B;
    }

    @Override
    protected String getProjectName()
    {
        return "AssayImportRunScopeTest Project";
    }

    @Override
    public List<String> getAssociatedModules()
    {
        return Collections.emptyList();
    }
}
