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
package org.labkey.api.search;

import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.settings.AppProps;
import org.labkey.api.util.GUID;
import org.labkey.api.util.Path;

import java.util.List;

public class SearchHitNormalizeHrefTestCase extends Assert
{
    // CTX, GUID, and OTHER are replaced by the context path, the hit container's entityId, and an unrelated entityId
    // Hrefs use the encoded form FileWebdavProvider indexes, so @files is %40files
    private record Case(String name, String href, String expected, boolean rootContextOnly)
    {
        Case(String name, String href, String expected)
        {
            this(name, href, expected, false);
        }
    }

    private static final List<Case> CASES = List.of(
        new Case("legacy flat", "CTX/files/GUID/a.txt", "CTX/files/Proj/Sub/a.txt"),
        new Case("@files", "CTX/files/GUID/%40files/a.txt", "CTX/files/Proj/Sub/%40files/a.txt"),
        new Case("nested @files", "CTX/files/GUID/%40files/sub/dir/a.txt", "CTX/files/Proj/Sub/%40files/sub/dir/a.txt"),
        new Case("legacy flat with query", "CTX/files/GUID/a.txt?renderAs=DEFAULT", "CTX/files/Proj/Sub/a.txt?renderAs=DEFAULT"),
        new Case("@files with query", "CTX/files/GUID/%40files/a.txt?renderAs=DEFAULT", "CTX/files/Proj/Sub/%40files/a.txt?renderAs=DEFAULT"),
        new Case("ActionURL with hit GUID", "CTX/GUID/project-begin.view", "CTX/Proj/Sub/project-begin.view"),
        new Case("non-files URL without GUID", "CTX/Proj/Sub/wiki-page.view?name=home", "CTX/Proj/Sub/wiki-page.view?name=home"),
        new Case("@files with other GUID", "CTX/files/OTHER/%40files/a.txt", "CTX/files/OTHER/%40files/a.txt"),
        new Case("legacy flat with other GUID", "CTX/files/OTHER/a.txt", "CTX/files/OTHER/a.txt"),
        new Case("files root without file", "CTX/files/GUID", "CTX/files/GUID"),
        // Relative hrefs get a leading slash, so they sit under the context path only when it is root
        new Case("relative @files", "files/GUID/%40files/a.txt", "/files/Proj/Sub/%40files/a.txt", true)
    );

    @Test
    public void testNormalizeHref()
    {
        Container root = ContainerManager.createFakeContainer(null, null);
        Container proj = ContainerManager.createFakeContainer("Proj", root);
        Container sub = ContainerManager.createFakeContainer("Sub", proj);
        String other = GUID.makeGUID();

        for (String ctx : List.of("/labkey", ""))
        {
            Path contextPath = ctx.isEmpty() ? Path.rootPath : Path.parse(ctx);
            for (Case c : CASES)
            {
                if (c.rootContextOnly() && !ctx.isEmpty())
                    continue;

                SearchService.SearchHit hit = new SearchService.SearchHit();
                hit.url = expand(c.href(), ctx, sub.getId(), other);
                String expected = expand(c.expected(), ctx, sub.getId(), other);
                assertEquals(c.name() + " [context '" + ctx + "']: " + hit.url, expected, hit.normalizeHref(contextPath, sub));
            }
        }
    }

    // fullHref looks up the hit's container, so this case needs a real one
    @Test
    public void testFullHrefFileUrl()
    {
        Container shared = ContainerManager.getSharedContainer();
        Path contextPath = AppProps.getInstance().getParsedContextPath();
        String ctx = contextPath.encode("/", "/");
        String base = AppProps.getInstance().getBaseServerUrl();

        for (String rest : List.of("a.txt", "%40files/sub/report-2024.txt?renderAs=DEFAULT"))
        {
            SearchService.SearchHit hit = new SearchService.SearchHit();
            hit.container = shared.getId();
            hit.url = ctx + "files/" + shared.getId() + "/" + rest;
            assertEquals(hit.url, base + ctx + "files/Shared/" + rest, hit.fullHref(contextPath));
        }
    }

    private static String expand(String template, String ctx, String guid, String other)
    {
        return template.replace("CTX", ctx).replace("GUID", guid).replace("OTHER", other);
    }
}
