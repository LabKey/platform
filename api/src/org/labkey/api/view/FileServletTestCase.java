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
package org.labkey.api.view;

import jakarta.servlet.http.HttpServletResponse;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.util.GUID;
import org.labkey.api.util.JunitUtil;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.TestContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;

/** GH Issue 1413: /files/ URLs must resolve the container by path, entityId, or __r rowId. */
public class FileServletTestCase extends Assert
{
    private static final String FILE_NAME = "test.txt";
    private static final String FOLDER_NAME = "FileServletTest";
    private static final String SPACE_FOLDER_NAME = "FileServlet Test";

    private static Container _folder;
    private static Container _spaceFolder;

    @BeforeClass
    public static void setUp()
    {
        cleanUp();
        Container parent = JunitUtil.getTestContainer();
        _folder = ContainerManager.createContainer(parent, FOLDER_NAME, TestContext.get().getUser());
        _spaceFolder = ContainerManager.createContainer(parent, SPACE_FOLDER_NAME, TestContext.get().getUser());
    }

    @AfterClass
    public static void cleanUp()
    {
        Container parent = JunitUtil.getTestContainer();
        for (String name : List.of(FOLDER_NAME, SPACE_FOLDER_NAME))
        {
            Container c = parent.getChild(name);
            if (null != c)
                ContainerManager.deleteAll(c, TestContext.get().getUser());
        }
    }

    private record Case(String name, String pathInfo, @Nullable String expectedForward) {}

    // The new-style form passes "@files/<name>" through as fileName; the legacy form passes just the name
    private static String expectedForward(@NotNull Container c, boolean atFiles)
    {
        return c.getEncodedPath() + "filecontent-sendFile.view?fileName=" + PageFlowUtil.encodeURIComponent((atFiles ? "@files/" : "") + FILE_NAME);
    }

    @Test
    public void testContainerResolution() throws Exception
    {
        String unknownPath = JunitUtil.getTestContainer().getPath() + "/NoSuchFolder" + GUID.makeHash();

        for (Case tc : List.of(
            new Case("path form", _folder.getPath() + "/@files/" + FILE_NAME, expectedForward(_folder, true)),
            new Case("legacy path form", _folder.getPath() + "/" + FILE_NAME, expectedForward(_folder, false)),
            new Case("entityId form", "/" + _folder.getId() + "/@files/" + FILE_NAME, expectedForward(_folder, true)),
            new Case("entityId form, name with space", "/" + _spaceFolder.getId() + "/@files/" + FILE_NAME, expectedForward(_spaceFolder, true)),
            new Case("__r rowId form", "/__r" + _folder.getRowId() + "/@files/" + FILE_NAME, expectedForward(_folder, true)),
            new Case("__r rowId form, name with space", "/__r" + _spaceFolder.getRowId() + "/@files/" + FILE_NAME, expectedForward(_spaceFolder, true)),
            new Case("unknown entityId", "/" + GUID.makeGUID() + "/@files/" + FILE_NAME, null),
            new Case("unknown path", unknownPath + "/@files/" + FILE_NAME, null)))
        {
            MockHttpServletResponse response = service(tc.pathInfo());
            String message = tc.name() + " (" + tc.pathInfo() + ")";
            if (null == tc.expectedForward())
            {
                assertEquals(message + ": status", HttpServletResponse.SC_NOT_FOUND, response.getStatus());
                assertNull(message + ": forward", response.getForwardedUrl());
            }
            else
            {
                assertNotEquals(message + ": status", HttpServletResponse.SC_NOT_FOUND, response.getStatus());
                assertEquals(message + ": forward", tc.expectedForward(), response.getForwardedUrl());
            }
        }
    }

    private static MockHttpServletResponse service(String pathInfo) throws Exception
    {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/files" + pathInfo);
        request.setServletPath("/files");
        request.setPathInfo(pathInfo);
        MockHttpServletResponse response = new MockHttpServletResponse();
        new FileServlet().service(request, response);
        return response;
    }
}
