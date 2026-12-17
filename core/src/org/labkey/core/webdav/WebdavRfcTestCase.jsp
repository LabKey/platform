<%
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
%>
<%@ page import="org.jetbrains.annotations.Nullable" %>
<%@ page import="org.junit.After" %>
<%@ page import="org.junit.AfterClass" %>
<%@ page import="org.junit.Before" %>
<%@ page import="org.junit.BeforeClass" %>
<%@ page import="org.junit.Test" %>
<%@ page import="static org.junit.Assert.*" %>
<%@ page import="org.labkey.api.data.Container" %>
<%@ page import="org.labkey.api.data.ContainerManager" %>
<%@ page import="org.labkey.api.files.FileContentService" %>
<%@ page import="org.labkey.api.security.User" %>
<%@ page import="org.labkey.api.util.FileUtil" %>
<%@ page import="org.labkey.api.util.GUID" %>
<%@ page import="org.labkey.api.util.JunitUtil" %>
<%@ page import="org.labkey.api.util.Path" %>
<%@ page import="org.labkey.api.util.TestContext" %>
<%@ page import="org.labkey.api.view.ActionURL" %>
<%@ page import="org.labkey.api.view.ViewServlet" %>
<%@ page import="org.labkey.api.webdav.WebdavResource" %>
<%@ page import="org.labkey.api.webdav.WebdavService" %>
<%@ page import="org.labkey.core.webdav.DavController" %>
<%@ page import="org.labkey.core.webdav.ModuleStaticResolverImpl" %>
<%@ page import="org.labkey.core.webdav.WebdavServlet" %>
<%@ page import="org.springframework.mock.web.MockHttpServletRequest" %>
<%@ page import="org.springframework.mock.web.MockHttpServletResponse" %>
<%@ page import="java.io.File" %>
<%@ page import="java.nio.charset.StandardCharsets" %>
<%@ page import="java.nio.file.Files" %>
<%@ page import="java.util.HashMap" %>
<%@ page import="java.util.List" %>
<%@ page import="java.util.Map" %>
<%@ page import="java.util.regex.Matcher" %>
<%@ page import="java.util.regex.Pattern" %>
<%@ page extends="org.labkey.api.jsp.JspTest.BVT" %>
<%!
    // RFC 4918 (WebDAV), RFC 9110 (HTTP) and RFC 2046 (multipart) conformance of the "/" and "/_webdav" endpoints,
    // driven through the production WebdavServlet. Assertion messages cite the section each check enforces. Lock checks compare tokens, not owners, so a request without the token stands in for
    // another client.

    private static final String CONTAINER_NAME = "WebdavRfcTestCase";
    private static final String DIGITS = "0123456789";
    // Served from the core module's webapp through the "/" mapping
    private static final Path STATIC_FILE = Path.parse("/TemplateHelper.js");
    private static final String NO_LOCK = "(<opaquelocktoken:{0_nosuchlock}>)";
    private static final String BOGUS_ETAG = "\"no-such-etag\"";

    private static Container _c;
    // A fresh folder under @files per test, so a lock a failing test leaks can't block the next one
    private Path _dir;
    private File _dirFile;

    @BeforeClass
    public static void setUpClass()
    {
        Container parent = JunitUtil.getTestContainer();
        Container old = ContainerManager.getForPath(parent.getParsedPath().append(CONTAINER_NAME));
        if (null != old)
            ContainerManager.deleteAll(old, TestContext.get().getUser());
        _c = ContainerManager.createContainer(parent, CONTAINER_NAME, TestContext.get().getUser());
    }

    @AfterClass
    public static void tearDownClass()
    {
        if (null != _c)
            ContainerManager.deleteAll(_c, TestContext.get().getUser());
    }

    @Before
    public void setUp()
    {
        Path files = WebdavService.getPath().append(_c.getParsedPath()).append(FileContentService.FILES_LINK);
        WebdavResource root = WebdavService.get().lookup(files);
        assertNotNull("Test requires a @files node", root);
        assertNotNull("Test requires a file root", root.getFile());
        String name = "t" + GUID.makeHash();
        _dir = files.append(name);
        _dirFile = FileUtil.appendName(root.getFile(), name);
        assertTrue(_dirFile.mkdirs());
        assertNotNull("Test requires " + STATIC_FILE + " in the static content tree", ModuleStaticResolverImpl.get().lookup(STATIC_FILE));
    }

    @After
    public void tearDown()
    {
        FileUtil.deleteDir(_dirFile);
    }

    // ---- HIGH ----

    // RFC 9110 Section 14.5 (400 for a refused Content-Range), Section 15.5 (a 4xx request is not fulfilled)
    @Test
    public void testPutWithRefusedContentRangeLeavesFile() throws Exception
    {
        for (String contentRange : List.of("bytes 0-3/*", "bytes garbage", "items 0-3/10"))
        {
            File f = write("cr.txt", DIGITS);
            MockHttpServletResponse resp;
            try
            {
                resp = request("PUT", _dir.append("cr.txt"), Map.of("Content-Range", contentRange), "XXXX");
            }
            catch (AssertionError e)
            {
                // The server's own assert fires after the write, so report what it left behind
                throw new AssertionError("RFC 9110 Section 14.5: PUT with Content-Range " + contentRange + " hit a server assertion; file is now " + read(f), e);
            }
            String after = read(f);
            if (isSuccess(resp))
                assertEquals("RFC 9110 Section 14.1.2/14.5: Content-Range " + contentRange + " succeeded, so only bytes 0-3 change", "XXXX456789", after);
            else
                assertEquals("RFC 9110 Section 14.5/15.5: Content-Range " + contentRange + " got " + resp.getStatus() + ", so the file must be untouched", DIGITS, after);
        }
    }

    // RFC 9110 Section 14.1.2: byte positions are inclusive, so bytes 2-4 carry three bytes
    @Test
    public void testPutPartialContentRange() throws Exception
    {
        File f = write("partial.txt", DIGITS);
        MockHttpServletResponse resp = request("PUT", _dir.append("partial.txt"), Map.of("Content-Range", "bytes 2-4/10"), "abc");
        assertTrue("RFC 9110 Section 14.1.2/14.5: partial PUT of bytes 2-4 got " + resp.getStatus(), isSuccess(resp));
        assertEquals("RFC 9110 Section 14.1.2: bytes 2-4 replace three bytes", "01abc56789", read(f));
    }

    // RFC 9110 Section 13.1.1, Section 13.1.2, Section 13.1.4: a server MUST NOT perform the method when a precondition is false (412, Section 15.5.13)
    @Test
    public void testMutatingMethodsHonorPreconditions() throws Exception
    {
        record Case(String rfc, String method, Map<String, Object> headers) {}
        List<Case> cases = List.of(
                new Case("RFC 9110 Section 13.1.1", "PUT", Map.of("If-Match", BOGUS_ETAG)),
                new Case("RFC 9110 Section 13.1.2", "PUT", Map.of("If-None-Match", "*")),
                new Case("RFC 9110 Section 13.1.4", "PUT", Map.of("If-Unmodified-Since", "Thu, 01 Jan 1970 00:00:00 GMT")),
                new Case("RFC 9110 Section 13.1.1", "DELETE", Map.of("If-Match", BOGUS_ETAG)),
                new Case("RFC 9110 Section 13.1.1", "MOVE", Map.of("If-Match", BOGUS_ETAG)),
                new Case("RFC 9110 Section 13.1.1", "COPY", Map.of("If-Match", BOGUS_ETAG)));
        for (int i = 0; i < cases.size(); i++)
        {
            Case c = cases.get(i);
            String name = "pre" + i + ".txt";
            File f = write(name, DIGITS);
            Map<String, Object> headers = new HashMap<>(c.headers());
            headers.put("Destination", _dir.append("dest" + i + ".txt").toString());
            MockHttpServletResponse resp = request(c.method(), _dir.append(name), headers, "changed");
            String label = c.rfc() + ": " + c.method() + " " + c.headers();
            assertFalse(label + " must not be performed, got " + resp.getStatus(), isSuccess(resp));
            assertEquals(label + " must leave the file alone", DIGITS, read(f));
            assertFalse(label + " must not create the destination", FileUtil.appendName(_dirFile, "dest" + i + ".txt").exists());
            assertEquals(label + ", RFC 9110 Section 15.5.13", 412, resp.getStatus());
        }
    }

    // RFC 4918 Section 9.9.4, Section 11.3: MOVE onto a locked destination fails with 423
    @Test
    public void testMoveHonorsDestinationLock() throws Exception
    {
        File src = write("src.txt", "source");
        File dest = write("dest.txt", DIGITS);
        String token = lock(_dir.append("dest.txt"), "0");
        try
        {
            MockHttpServletResponse resp = request("MOVE", _dir.append("src.txt"), Map.of("Destination", _dir.append("dest.txt").toString(), "Overwrite", "T"), null);
            assertEquals("RFC 4918 Section 9.9.4/11.3: MOVE onto a locked destination", 423, resp.getStatus());
            assertEquals("RFC 4918 Section 7.5: the locked destination must be untouched", DIGITS, read(dest));
            assertTrue("RFC 4918 Section 7.5: a refused MOVE leaves the source", src.exists());
        }
        finally
        {
            unlockQuietly(_dir.append("dest.txt"), token);
        }
    }

    // RFC 4918 Section 7.5, Section 9.9.4: MOVE of a collection with a locked member fails with 423
    @Test
    public void testMoveHonorsMemberLock() throws Exception
    {
        assertTrue(new File(_dirFile, "sub").mkdir());
        File inner = write("sub/inner.txt", DIGITS);
        Path innerPath = _dir.append("sub").append("inner.txt");
        String token = lock(innerPath, "0");
        try
        {
            MockHttpServletResponse resp = request("MOVE", _dir.append("sub"), Map.of("Destination", _dir.append("moved").toString()), null);
            assertEquals("RFC 4918 Section 7.5/9.9.4: MOVE of a collection with a locked member", 423, resp.getStatus());
            assertTrue("RFC 4918 Section 7.5: the locked member must stay put", inner.exists());
        }
        finally
        {
            unlockQuietly(innerPath, token);
        }
    }

    // ---- MEDIUM ----

    // RFC INCONSISTENCY: RFC 4918 Section 10.6 says a COPY or MOVE without an Overwrite header MUST be treated as
    // "Overwrite: T". LabKey deliberately treats it as F, because its file browser omits the header unless the user
    // chose to overwrite; following the RFC would silently replace files. See DavController.COPY_MOVE_OVERWRITE_DEFAULT.
    @Test
    public void testMissingOverwriteKeepsDestination() throws Exception
    {
        for (String method : List.of("COPY", "MOVE"))
        {
            File src = write(method + "-src.txt", "new");
            File dest = write(method + "-dest.txt", DIGITS);
            MockHttpServletResponse resp = request(method, _dir.append(method + "-src.txt"), Map.of("Destination", _dir.append(method + "-dest.txt").toString()), null);
            // Not RFC 4918 Section 10.6, which would replace the destination here (see above)
            assertEquals("RFC 4918 Section 10.6 deviation (LabKey default F): " + method + " over an existing destination with no Overwrite header", 412, resp.getStatus());
            assertEquals(method + " must leave the destination alone", DIGITS, read(dest));
            assertTrue(method + " must leave the source alone", src.exists());

            resp = request(method, _dir.append(method + "-src.txt"), Map.of("Destination", _dir.append(method + "-dest.txt").toString(), "Overwrite", "T"), null);
            String rfc = "COPY".equals(method) ? "RFC 4918 Section 9.8.5" : "RFC 4918 Section 9.9.4";
            assertTrue(rfc + ": " + method + " with Overwrite: T got " + resp.getStatus(), isSuccess(resp));
            assertEquals(rfc + ": " + method + " with Overwrite: T must replace the destination", "new", read(dest));
        }
    }

    // RFC 4918 Section 18.2: class 2 resources support DAV:supportedlock (Section 15.10) and DAV:lockdiscovery (Section 15.8); allprop includes them (Section 9.1, Section 14.2)
    @Test
    public void testPropfindReportsLockProperties() throws Exception
    {
        write("data.txt", DIGITS);
        String named = """
                <?xml version="1.0" encoding="utf-8" ?>
                <D:propfind xmlns:D="DAV:"><D:prop><D:supportedlock/><D:lockdiscovery/></D:prop></D:propfind>""";
        MockHttpServletResponse resp = request("PROPFIND", _dir.append("data.txt"), Map.of("Depth", "0"), named);
        assertEquals("RFC 4918 Section 9.1", 207, resp.getStatus());
        assertTrue("RFC 4918 Section 18.2/15.10: supportedlock must list a lockentry: " + resp.getContentAsString(), resp.getContentAsString().contains("lockentry"));

        String all = """
                <?xml version="1.0" encoding="utf-8" ?>
                <D:propfind xmlns:D="DAV:"><D:allprop/></D:propfind>""";
        resp = request("PROPFIND", _dir.append("data.txt"), Map.of("Depth", "0"), all);
        assertEquals("RFC 4918 Section 9.1", 207, resp.getStatus());
        assertTrue("RFC 4918 Section 9.1/14.2: allprop must include supportedlock: " + resp.getContentAsString(), resp.getContentAsString().contains("supportedlock"));
    }

    // RFC 4918 Section 9.10.2: a refresh names its lock in the If header; Section 10.4.3: an If header that matches nothing fails with 412
    @Test
    public void testLockRefreshWithUnknownToken() throws Exception
    {
        write("data.txt", DIGITS);
        MockHttpServletResponse resp = request("LOCK", _dir.append("data.txt"), Map.of("If", NO_LOCK, "Timeout", "Second-30"), null);
        assertEquals("RFC 4918 Section 9.10.2/10.4.3: refresh with a token that matches no lock", 412, resp.getStatus());
    }

    // RFC 9110 Section 15.3.7: 206 for a satisfiable range; Section 9.3.2: HEAD matches GET; Section 14.6 and RFC 2046 Section 5.1.1: multipart/byteranges framing
    @Test
    public void testRangeRequests() throws Exception
    {
        write("data.txt", DIGITS);
        for (Path p : List.of(STATIC_FILE, _dir.append("data.txt")))
        {
            MockHttpServletResponse get = request("GET", p, Map.of("Range", "bytes=0-3"), null);
            assertEquals("RFC 9110 Section 15.3.7: GET range of " + p, 206, get.getStatus());
            assertEquals("RFC 9110 Section 14.1.2: bytes=0-3 of " + p + " is four bytes", 4, get.getContentAsByteArray().length);
            String contentRange = get.getHeader("Content-Range");
            assertTrue("RFC 9110 Section 14.4: Content-Range of " + p + ": " + contentRange, null != contentRange && contentRange.startsWith("bytes 0-3/"));

            MockHttpServletResponse head = request("HEAD", p, Map.of("Range", "bytes=0-3"), null);
            assertEquals("RFC 9110 Section 9.3.2/15.3.7: HEAD range of " + p, 206, head.getStatus());

            MockHttpServletResponse multi = request("GET", p, Map.of("Range", "bytes=0-1,4-5"), null);
            assertEquals("RFC 9110 Section 15.3.7: multi-range GET of " + p, 206, multi.getStatus());
            String contentType = multi.getContentType();
            Matcher m = Pattern.compile("boundary=\"?([^\";]+)\"?").matcher(null == contentType ? "" : contentType);
            assertTrue("RFC 9110 Section 14.6: Content-Type of " + p + ": " + contentType, null != contentType && contentType.startsWith("multipart/byteranges") && m.find());
            assertTrue("RFC 2046 Section 5.1.1: boundary of " + p + " uses characters outside bchars: " + m.group(1), m.group(1).matches("[0-9A-Za-z'()+_,\\-./:=? ]{1,70}"));
            assertTrue("RFC 2046 Section 5.1.1: multipart body of " + p + " must put each delimiter after a CRLF", multi.getContentAsString().contains("\r\n--" + m.group(1)));
        }
    }

    // RFC 4918 Section 9.7.1: PUT into a missing collection fails with 409 rather than creating it
    @Test
    public void testPutRequiresExistingParent() throws Exception
    {
        MockHttpServletResponse put = request("PUT", _dir.append("absent").append("child.txt"), Map.of(), "x");
        assertEquals("RFC 4918 Section 9.7.1: PUT into a missing collection", 409, put.getStatus());
        assertFalse("RFC 4918 Section 9.7.1: PUT must not create intermediate collections", new File(_dirFile, "absent").exists());
    }

    // RFC 4918 Section 9.3.1: MKCOL under a missing collection fails with 409 rather than creating it
    @Test
    public void testMkcolRequiresExistingParent() throws Exception
    {
        Path target = _dir.append("absent").append("folder");
        // Collection URLs are often sent with a trailing slash, so try both spellings
        for (String uri : List.of(target + "/", target.toString()))
        {
            MockHttpServletResponse mkcol = request("MKCOL", Path.parse(uri), Map.of(), null);
            assertEquals("RFC 4918 Section 9.3.1: MKCOL " + uri + " under a missing collection", 409, mkcol.getStatus());
            assertFalse("RFC 4918 Section 9.3.1: MKCOL must not create intermediate collections", new File(_dirFile, "absent").exists());
        }
    }

    // RFC 4918 Section 9.9.4: MOVE into a missing collection fails with 409 rather than creating it
    @Test
    public void testMoveRequiresExistingParent() throws Exception
    {
        File src = write("src.txt", DIGITS);
        MockHttpServletResponse move = request("MOVE", _dir.append("src.txt"), Map.of("Destination", _dir.append("absent").append("dest.txt").toString()), null);
        assertEquals("RFC 4918 Section 9.9.4: MOVE into a missing collection", 409, move.getStatus());
        assertFalse("RFC 4918 Section 9.9.4: MOVE must not create intermediate collections", new File(_dirFile, "absent").exists());
        assertTrue("RFC 4918 Section 9.9.4: a refused MOVE leaves the source", src.exists());
    }

    // RFC 4918 Section 10.2: Depth is 0, 1 or infinity; Section 9.1.1: infinity is honored or refused with 403 propfind-finite-depth
    @Test
    public void testPropfindDepth() throws Exception
    {
        assertTrue(new File(_dirFile, "a/b").mkdirs());
        write("a/b/deep.txt", DIGITS);

        MockHttpServletResponse infinity = request("PROPFIND", _dir, Map.of("Depth", "infinity"), null);
        boolean refused = infinity.getStatus() == 403 && infinity.getContentAsString().contains("propfind-finite-depth");
        boolean complete = infinity.getStatus() == 207 && infinity.getContentAsString().contains("deep.txt");
        assertTrue("RFC 4918 Section 9.1.1: Depth: infinity got " + infinity.getStatus() + " without the full tree or a propfind-finite-depth refusal", refused || complete);

        for (Path p : List.of(Path.rootPath, _dir))
            assertEquals("RFC 4918 Section 10.2, RFC 9110 Section 15.5.1: Depth: bogus on " + p, 400, request("PROPFIND", p, Map.of("Depth", "bogus"), null).getStatus());
    }

    // RFC 4918 Section 9.11: UNLOCK may name any resource within the lock's scope
    @Test
    public void testUnlockThroughMemberUrl() throws Exception
    {
        assertTrue(new File(_dirFile, "locked").mkdir());
        write("locked/child.txt", DIGITS);
        Path folder = _dir.append("locked");
        Path child = folder.append("child.txt");
        String token = lock(folder, "infinity");
        try
        {
            assertEquals("RFC 4918 Section 9.11: UNLOCK through a member of the lock's scope", 204, request("UNLOCK", child, Map.of("Lock-Token", token), null).getStatus());
            MockHttpServletResponse put = request("PUT", child, Map.of(), "changed");
            assertTrue("RFC 4918 Section 9.11: the lock must be gone after UNLOCK, but PUT got " + put.getStatus(), isSuccess(put));
        }
        finally
        {
            unlockQuietly(folder, token);
        }
    }

    // RFC 4918 Section 7.3: LOCK of an unmapped URL creates a locked empty resource and answers 201 (Section 9.10.6)
    @Test
    public void testLockOnUnmappedUrlCreatesEmptyResource() throws Exception
    {
        Path created = _dir.append("new.txt");
        MockHttpServletResponse lock = lockRequest(created, "0");
        String token = lock.getHeader("Lock-Token");
        try
        {
            assertTrue("RFC 4918 Section 9.10.6: LOCK of an unmapped URL got " + lock.getStatus(), isSuccess(lock));
            MockHttpServletResponse get = request("GET", created, Map.of(), null);
            assertEquals("RFC 4918 Section 7.3: GET of a locked empty resource", 200, get.getStatus());
            assertEquals("RFC 4918 Section 7.3: a locked empty resource has no content", 0, get.getContentAsByteArray().length);
            assertEquals("RFC 4918 Section 7.3: PROPFIND of a locked empty resource", 207, request("PROPFIND", created, Map.of("Depth", "0"), null).getStatus());
            assertEquals("RFC 4918 Section 7.3/9.10.6: LOCK that creates a resource", 201, lock.getStatus());
        }
        finally
        {
            unlockQuietly(created, token);
        }
    }

    // RFC 9110 Section 10.2.1: Allow lists the methods the target resource supports, including PUT on a writable file
    @Test
    public void testAllowListsPutForWritableFile() throws Exception
    {
        write("data.txt", DIGITS);
        MockHttpServletResponse resp = request("OPTIONS", _dir.append("data.txt"), Map.of(), null);
        assertEquals(200, resp.getStatus());
        String allow = resp.getHeader("Allow");
        assertNotNull("RFC 9110 Section 10.2.1: OPTIONS must send Allow", allow);
        assertTrue("RFC 9110 Section 10.2.1: Allow for a writable file must include PUT: " + allow, List.of(allow.split(",\\s*")).contains("PUT"));
    }

    // RFC 4918 Section 9.6: DELETE destroys locks rooted on the resource; Section 7.6: MOVE must not carry the lock along
    @Test
    public void testDeleteAndMoveDestroyLocks() throws Exception
    {
        for (String method : List.of("DELETE", "MOVE"))
        {
            String rfc = "DELETE".equals(method) ? "RFC 4918 Section 9.6" : "RFC 4918 Section 7.6";
            String name = method + ".txt";
            write(name, DIGITS);
            Path p = _dir.append(name);
            String token = lock(p, "0");
            try
            {
                MockHttpServletResponse resp = request(method, p, Map.of("If", "(" + token + ")", "Destination", _dir.append(method + "-moved.txt").toString()), null);
                assertTrue(rfc + ": " + method + " by the lock holder got " + resp.getStatus(), isSuccess(resp));
                MockHttpServletResponse put = request("PUT", p, Map.of(), "again");
                assertTrue(rfc + ": the lock must not outlive " + method + ", but PUT to the freed name got " + put.getStatus(), isSuccess(put));
            }
            finally
            {
                unlockQuietly(p, token);
            }
        }
    }

    // ---- If header (RFC 4918 Section 10.4) ----

    // RFC 4918 Section 7.5, 10.4.1: a lock is satisfied only when its own token appears in If; a true If header is not enough
    @Test
    public void testLockRequiresItsExactToken() throws Exception
    {
        File f = write("locked.txt", DIGITS);
        Path p = _dir.append("locked.txt");
        String token = lock(p, "0");
        String damaged = token.replace("}>", "}x>");
        try
        {
            // The second list always holds (Section 10.4.8), so the header is true without naming the lock
            MockHttpServletResponse put = request("PUT", p, Map.of("If", "(" + damaged + ") (Not <DAV:no-lock>)"), "changed");
            assertEquals("RFC 4918 Section 7.5/10.4.1: a damaged token does not submit the lock", 423, put.getStatus());
            assertEquals("RFC 4918 Section 7.5: the locked file must be untouched", DIGITS, read(f));

            MockHttpServletResponse unlock = request("UNLOCK", p, Map.of("Lock-Token", damaged), null);
            assertFalse("RFC 4918 Section 10.5: a damaged Lock-Token must not release the lock, got " + unlock.getStatus(), isSuccess(unlock));
            assertEquals("RFC 4918 Section 7.5: the lock must survive a damaged UNLOCK", 423, request("PUT", p, Map.of(), "changed").getStatus());

            MockHttpServletResponse owned = request("PUT", p, Map.of("If", "(" + token + ")"), "changed");
            assertTrue("RFC 4918 Section 10.4.1: the exact token submits the lock, got " + owned.getStatus(), isSuccess(owned));
        }
        finally
        {
            unlockQuietly(p, token);
        }
    }

    // RFC 4918 Section 10.4.3, 10.4.4: entity-tag conditions are evaluated, and a false If header gets 412
    @Test
    public void testIfHeaderEntityTags() throws Exception
    {
        File plain = write("plain.txt", DIGITS);
        Path plainPath = _dir.append("plain.txt");
        record Case(String rfc, String ifHeader, boolean holds) {}
        for (Case c : List.of(
                new Case("RFC 4918 Section 10.4.4", "([" + wrongETag(plainPath) + "])", false),
                new Case("RFC 4918 Section 10.4.3", "(Not [" + eTag(plainPath) + "])", false),
                new Case("RFC 4918 Section 10.4.8", "(<DAV:no-lock>)", false),
                new Case("RFC 4918 Section 10.4.2", "<" + plainPath + "> ([" + wrongETag(plainPath) + "])", false),
                new Case("RFC 4918 Section 10.4.3", "([" + wrongETag(plainPath) + "]) ([" + eTag(plainPath) + "])", true)))
        {
            MockHttpServletResponse put = request("PUT", plainPath, Map.of("If", c.ifHeader()), "new content");
            String label = c.rfc() + ": If: " + c.ifHeader() + " got " + put.getStatus();
            if (c.holds())
            {
                assertTrue(label, isSuccess(put));
                write("plain.txt", DIGITS);
            }
            else
            {
                assertEquals(label, 412, put.getStatus());
                assertEquals(label + "; the file must be untouched", DIGITS, read(plain));
            }
        }

        File locked = write("locked.txt", DIGITS);
        Path lockedPath = _dir.append("locked.txt");
        String token = lock(lockedPath, "0");
        try
        {
            // The token is submitted (Section 10.4.1), but neither list holds because both name a stale entity tag
            String wrong = wrongETag(lockedPath);
            String ifHeader = "(" + token + " [" + wrong + "]) (Not <DAV:no-lock> [" + wrong + "])";
            MockHttpServletResponse put = request("PUT", lockedPath, Map.of("If", ifHeader), "changed");
            assertEquals("RFC 4918 Section 10.4.3/10.4.4: If: " + ifHeader, 412, put.getStatus());
            assertEquals("RFC 4918 Section 10.4.3: the locked file must be untouched", DIGITS, read(locked));

            ifHeader = "<" + lockedPath + "> (" + token + " [" + eTag(lockedPath) + "])";
            put = request("PUT", lockedPath, Map.of("If", ifHeader), "changed");
            assertTrue("RFC 4918 Section 10.4.2/10.4.4: If: " + ifHeader + " got " + put.getStatus(), isSuccess(put));
        }
        finally
        {
            unlockQuietly(lockedPath, token);
        }
    }

    private static String eTag(Path p) throws Exception
    {
        String eTag = request("HEAD", p, Map.of(), null).getHeader("ETag");
        assertNotNull("ETag of " + p, eTag);
        return eTag;
    }

    private static String wrongETag(Path p) throws Exception
    {
        return eTag(p).replaceFirst("\"", "\"stale-");
    }

    // TODO RFC 4918 Section 9.2: PROPPATCH is a class 1 requirement, but only Windows Explorer gets it (Issue 33197); everyone else gets 405.
    // List PROPPATCH in Allow, and answer 207 with a propstat per property: 200 for one that was set, 403/409 for one that wasn't,
    // and 424 for the rest when any fails (Section 9.2.1). Until then Cyberduck and rclone can't preserve modification times.
    @Test
    public void testProppatch()
    {
    }

    // ---- helpers ----

    private static User getAdmin()
    {
        return TestContext.get().getUser();
    }

    private static boolean isSuccess(MockHttpServletResponse resp)
    {
        return resp.getStatus() >= 200 && resp.getStatus() < 300;
    }

    private File write(String relativePath, String content) throws Exception
    {
        File f = new File(_dirFile, relativePath);
        Files.writeString(f.toPath(), content);
        return f;
    }

    private static String read(File f) throws Exception
    {
        return Files.readString(f.toPath());
    }

    // Mirrors the servlet mappings: /_webdav/* has servlet path /_webdav, and the "/" mapping puts the whole URI in the servlet path
    private static MockHttpServletResponse request(String method, Path path, Map<String, Object> headers, @Nullable String body) throws Exception
    {
        String uri = path.toString();
        String webdavPrefix = "/" + WebdavService.getServletPath();
        MockHttpServletRequest req = (MockHttpServletRequest) ViewServlet.mockRequest(method, new ActionURL(DavController.name, method.toLowerCase(), _c), getAdmin(), new HashMap<>(headers), null);
        if (uri.startsWith(webdavPrefix + "/"))
        {
            req.setServletPath(webdavPrefix);
            req.setPathInfo(uri.substring(webdavPrefix.length()));
        }
        else
        {
            req.setServletPath(uri);
            req.setPathInfo(null);
        }
        req.setRequestURI(uri);
        // mockRequest() attaches a body only to POST
        if (null != body)
            req.setContent(body.getBytes(StandardCharsets.UTF_8));

        MockHttpServletResponse resp = new MockHttpServletResponse();
        new WebdavServlet(true).service(req, resp);
        return resp;
    }

    private static MockHttpServletResponse lockRequest(Path path, String depth) throws Exception
    {
        String body = """
                <?xml version="1.0" encoding="utf-8" ?>
                <D:lockinfo xmlns:D="DAV:">
                  <D:lockscope><D:exclusive/></D:lockscope>
                  <D:locktype><D:write/></D:locktype>
                  <D:owner>junit</D:owner>
                </D:lockinfo>""";
        return request("LOCK", path, Map.of("Depth", depth, "Timeout", "Second-30"), body);
    }

    private static String lock(Path path, String depth) throws Exception
    {
        MockHttpServletResponse resp = lockRequest(path, depth);
        assertTrue("LOCK " + path + " got " + resp.getStatus(), isSuccess(resp));
        String token = resp.getHeader("Lock-Token");
        assertNotNull("Lock-Token for " + path, token);
        return token;
    }

    // Locks live in static maps for up to their timeout; release without asserting so the original failure surfaces
    private static void unlockQuietly(Path path, @Nullable String token) throws Exception
    {
        if (null != token)
            request("UNLOCK", path, Map.of("Lock-Token", token), null);
    }
%>
