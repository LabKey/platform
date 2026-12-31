/*
 * Copyright (c) 2008-2026 LabKey Corporation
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

package org.labkey.api.webdav;

import org.junit.After;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.cache.Cache;
import org.labkey.api.cache.CacheManager;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.files.FileContentService;
import org.labkey.api.security.Group;
import org.labkey.api.security.MutableSecurityPolicy;
import org.labkey.api.security.SecurityManager;
import org.labkey.api.security.SecurityPolicyManager;
import org.labkey.api.security.User;
import org.labkey.api.security.UserManager;
import org.labkey.api.security.roles.NoPermissionsRole;
import org.labkey.api.security.roles.ReaderRole;
import org.labkey.api.util.FileUtil;
import org.labkey.api.util.GUID;
import org.labkey.api.util.JunitUtil;
import org.labkey.api.util.Path;
import org.labkey.api.util.StringUtilsLabKey;
import org.labkey.api.util.TestContext;

import java.util.Collection;
import java.util.List;

public class WebdavResolverImpl extends AbstractWebdavResolver
{
    static WebdavResolverImpl _instance = new WebdavResolverImpl(WebdavService.getPath());

    final Path _rootPath;

    private WebdavResolverImpl(Path path)
    {
        _rootPath = path;
        ContainerManager.addContainerListener(new WebdavListener());
    }

    public static WebdavResolver get()
    {
        return _instance;
    }

    @Override
    public boolean requiresLogin()
    {
        return false;
    }

    @Override
    public Path getRootPath()
    {
        return _rootPath;
    }

    WebFolderResource _root = null;

    @Override
    protected synchronized WebdavResource getRoot()
    {
        if (null == _root)
        {
            _root = new WebFolderResource(this, ContainerManager.getRoot())
            {
                @Override
                public boolean canList(User user, boolean forRead)
                {
                    return true;
                }
            };
        }
        return _root;
    }

    @Override
    public String toString()
    {
        return "webdav";
    }

    private class WebdavListener extends AbstractWebdavListener
    {
        @Override
        protected void clearFolderCache()
        {
            _folderCache.clear();
        }

        @Override
        protected void invalidate(Path containerPath, boolean recursive)
        {
            final Path path = getRootPath().append(containerPath);
            _folderCache.remove(path);
            if (recursive)
                _folderCache.removeUsingFilter(test -> test.startsWith(path));
            if (containerPath.isEmpty())
            {
                synchronized (WebdavResolverImpl.this)
                {
                    _root = null;
                }
            }
        }
    }

    // Cache with short-lived entries to make webdav perform reasonably.  WebdavResolverImpl is a singleton, so we
    // end up with just one of these. Bounded because Ehcache drops an expired entry only when it's read again, so
    // crawling every container would otherwise keep one folder per container.
    private final Cache<Path, WebFolderResource> _folderCache = CacheManager.getBlockingCache(Path.class, CacheManager.DEFAULT_CACHE_SIZE, 5 * CacheManager.MINUTE, "WebDAV folders", null);

    public class WebFolderResource extends AbstractWebFolderResource
    {
        private final String documentId;

        WebFolderResource(WebdavResolver resolver, Container c)
        {
            super(resolver, c);
            documentId =  "dav:" + _resolver.getRootPath().append(_containerId.toString()).toString("/","/");
        }

        @Override
        public String getDocumentId()
        {
            return documentId;
        }

        @Override
        public WebdavResource find(Path.Part childPart)
        {
            String child = childPart.toString();
            Container container = getContainer();

            // The container can be deleted while a caller, such as DavCrawler, still holds this resource
            if (null == container)
                return new UnboundResource(getPath().append(child));

            if (child.startsWith("@"))
            {
                for (WebdavService.Provider p : WebdavService.get().getProviders())
                {
                    var r = p.resolve(this, child);
                    if (null != r)
                        return r;
                }
            }

            Container c = container.getChild(child);
            if (null != c)
            {
                Path path = getPath().append(c.getName());
                return _folderCache.get(path, null, (_,_) -> new WebFolderResource(WebdavResolverImpl.this, c));
            }

            return new UnboundResource(this.getPath().append(child));
        }
    }


    public static class TestCase extends Assert
    {
        private Container testContainer = null;
        
        @SuppressWarnings("DataFlowIssue") // Don't worry about NPEs
        @Test
        public void testContainers()
        {
            TestContext context = TestContext.get();
            User guest = UserManager.getGuestUser();
            User user = context.getUser();
            assertNotNull("login before running this test", user);
            assertFalse("login before running this test", user.isGuest());
            
            Container junitContainer = JunitUtil.getTestContainer();
            testContainer = ContainerManager.createContainer(junitContainer, "c" + StringUtilsLabKey.getPaddedUniquifier(9), TestContext.get().getUser());
            Container c = testContainer;

            WebdavResolver resolver = WebdavResolverImpl.get();

            assertNull(resolver.lookup(Path.parse("..")));
            assertNull(resolver.lookup(Path.parse("/..")));
            assertNull(resolver.lookup(Path.parse(c.getPath() + "/./../../..")));

            Path rootPath = resolver.getRootPath();
            WebdavResource root = resolver.lookup(rootPath);
            assertNotNull(root);
            assertTrue(root.isCollection());
            assertTrue(root.canRead(user,true));
            assertFalse(root.canCreate(user,true));

            WebdavResource junit = resolver.lookup(rootPath.append(c.getParsedPath()));
            assertNotNull(junit);
            assertTrue(junit.isCollection());

            Path pathTest = c.getParsedPath().append("dav");
            Container cTest = ContainerManager.ensureContainer(pathTest, TestContext.get().getUser());

            MutableSecurityPolicy policyNone = new MutableSecurityPolicy(cTest);
            policyNone.addRoleAssignment(SecurityManager.getGroup(Group.groupGuests), NoPermissionsRole.class);
            policyNone.addRoleAssignment(user, ReaderRole.class);
            SecurityPolicyManager.savePolicyForTests(policyNone, TestContext.get().getUser());

            WebdavResource rTest = resolver.lookup(rootPath.append(pathTest));
            assertNotNull(rTest);
            assertTrue(rTest.canRead(user,true));
            assertFalse(rTest.canWrite(user,true));
            assertNotNull(rTest.parent());
            assertTrue(rTest.parent().isCollection());


            Collection<String> names = resolver.lookup(junit.getPath()).listNames();
            assertNotNull(resolver.lookup(junit.getPath().append("webdav")));
            assertTrue(names.contains("dav"));

            MutableSecurityPolicy policyRead = new MutableSecurityPolicy(cTest);
            policyRead.addRoleAssignment(SecurityManager.getGroup(Group.groupGuests), ReaderRole.class);
            SecurityPolicyManager.savePolicyForTests(policyRead, TestContext.get().getUser());
            rTest = resolver.lookup(rootPath.append(pathTest));
            assertTrue(rTest.canRead(guest,true));

            ContainerManager.rename(cTest, user, "webdav");
            Path pathNew = c.getParsedPath().append("webdav");
            assertFalse(resolver.lookup(rootPath.append(pathTest)).exists());
            assertTrue(resolver.lookup(rootPath.append(pathNew)).exists());

            names = resolver.lookup(junit.getPath()).listNames();
            assertTrue(names.contains("webdav"));
            assertFalse(names.contains("dav"));

            WebdavResource rNotFound = resolver.lookup(rootPath.append("NotFound").append(GUID.makeHash()));
            assertFalse(rNotFound.exists());
        }


        @Test
        public void testDeletedContainer()
        {
            testContainer = ContainerManager.createContainer(JunitUtil.getTestContainer(), "c" + StringUtilsLabKey.getPaddedUniquifier(9), TestContext.get().getUser());
            WebdavResource folder = WebdavResolverImpl.get().lookup(WebdavResolverImpl.get().getRootPath().append(testContainer.getParsedPath()));
            assertNotNull(folder);
            assertTrue(folder.isCollection());
            assertFalse(folder.listNames().isEmpty()); // Populates the folder's cached child names

            deleteContainer(testContainer.getParsedPath());

            for (String child : List.of(FileContentService.ASSAY_FILES, FileContentService.SCRIPTS_LINK, FileContentService.FILES_LINK, "child"))
                assertFalse(child, folder.find(Path.toPathPart(child)).exists());
            assertTrue(folder.listNames().isEmpty());
        }


        @SuppressWarnings("deprecation") // Testing a deprecated method
        @Test
        public void testNormalize()
        {
            assertNull(FileUtil.normalize(".."));
            assertNull(FileUtil.normalize("/.."));
            assertNull(FileUtil.normalize("/./.."));
            assertEquals("/dir/down", FileUtil.normalize("/dir//down"));
            assertNull(FileUtil.normalize("/dir/../down/../.."));
            assertEquals("/", FileUtil.normalize("./dir/..//"));
            assertEquals("/down", FileUtil.normalize("/dir/./../down/"));
        }


        @Test
        public void testFileContent()
        {

        }


        @Test
        public void testPipeline()
        {

        }


        @After
        public void tearDown()
        {
            if (null != testContainer)
            {
                Path parsedPath = testContainer.getParsedPath();
                testContainer = null;
                deleteContainer(parsedPath.append("dav"));
                deleteContainer(parsedPath.append("webdav"));
                deleteContainer(parsedPath);
            }
        }
        

        void deleteContainer(Path path)
        {
            Container x = ContainerManager.getForPath(path);
            if (null != x)
                ContainerManager.delete(x, TestContext.get().getUser());
        }
    }
}
