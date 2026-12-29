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

import org.jetbrains.annotations.Nullable;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.portal.ProjectUrls;
import org.labkey.api.util.GUID;
import org.labkey.api.util.JunitUtil;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.TestContext;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

/** ViewServlet resolves a URL's container by path, permalink, or alias, redirecting GETs only for an alias. */
public class ViewServletTestCase extends Assert
{
    private static final String FOLDER_NAME = "ViewServletTest";
    private static final String ALIAS_NAME = "ViewServletTestOldName";

    private static Container _folder;

    @BeforeClass
    public static void setUp()
    {
        cleanUp();
        _folder = ContainerManager.createContainer(JunitUtil.getTestContainer(), FOLDER_NAME, TestContext.get().getUser());
        ContainerManager.saveAliasesForContainer(_folder, List.of(aliasPath()), TestContext.get().getUser());
    }

    // Deleting the folder also deletes its aliases
    @AfterClass
    public static void cleanUp()
    {
        Container c = JunitUtil.getTestContainer().getChild(FOLDER_NAME);
        if (null != c)
            ContainerManager.deleteAll(c, TestContext.get().getUser());
    }

    private static String aliasPath()
    {
        return JunitUtil.getTestContainer().getPath() + "/" + ALIAS_NAME;
    }

    /** expected is null for an unresolved container; redirect is true when a GET should redirect to the folder's path */
    private record Case(String name, String method, String extraPath, @Nullable Container expected, boolean redirect) {}

    @Test
    public void testCanonicalizeContainer()
    {
        String unknownPath = JunitUtil.getTestContainer().getPath() + "/NoSuchFolder" + GUID.makeHash();

        for (Case tc : List.of(
            new Case("path", "GET", _folder.getPath(), _folder, false),
            new Case("entityId", "GET", _folder.getId(), _folder, false),
            new Case("__r rowId", "GET", ContainerManager.PERMALINK_ROWID_PREFIX + _folder.getRowId(), _folder, false),
            new Case("__r non-numeric", "GET", ContainerManager.PERMALINK_ROWID_PREFIX + "abc", null, false),
            new Case("alias GET", "GET", aliasPath(), _folder, true),
            new Case("alias POST", "POST", aliasPath(), _folder, false),
            new Case("unknown path", "GET", unknownPath, null, false)))
        {
            String message = tc.name() + " (" + tc.method() + " " + tc.extraPath() + ")";
            ActionURL url = PageFlowUtil.urlProvider(ProjectUrls.class).getBeginURL(_folder).setExtraPath(tc.extraPath());
            MockHttpServletRequest request = new MockHttpServletRequest(tc.method(), url.getLocalURIString());

            if (tc.redirect())
            {
                RedirectException redirect = assertThrows(message, RedirectException.class, () -> ViewServlet.canonicalizeContainer(request, url));
                String expectedURL = PageFlowUtil.urlProvider(ProjectUrls.class).getBeginURL(tc.expected()).getLocalURIString();
                assertEquals(message + ": redirect", expectedURL, redirect.getURL());
            }
            else
            {
                assertEquals(message, tc.expected(), ViewServlet.canonicalizeContainer(request, url));
            }
        }
    }
}
