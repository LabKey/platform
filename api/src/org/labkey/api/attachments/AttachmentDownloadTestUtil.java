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
package org.labkey.api.attachments;

import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.labkey.api.security.AuthFilter;
import org.labkey.api.util.FileUtil;
import org.labkey.api.util.MimeMap;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.ResponseHelper;
import org.labkey.api.util.StringUtilsLabKey;
import org.labkey.api.view.ActionURL;
import org.labkey.filters.ContentSecurityPolicyFilter;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** GH Issue 1972: files and expected response headers shared by attachment download tests */
public class AttachmentDownloadTestUtil
{
    public static final byte[] CONTENT = "content".getBytes(StringUtilsLabKey.DEFAULT_CHARSET);

    /** A file's name and the Content-Type its uploading client claimed */
    public record UploadedFile(String name, String declaredType)
    {
        public AttachmentFile toAttachmentFile(String prefix)
        {
            return new ByteArrayAttachmentFile(prefix + name, CONTENT, declaredType);
        }
    }

    public static final List<UploadedFile> FILES = List.of(
        new UploadedFile("image.png", "image/png"),
        new UploadedFile("doc.pdf", "application/pdf"),
        new UploadedFile("drawing.svg", "image/svg+xml"),
        new UploadedFile("page.html", "text/html"),
        new UploadedFile("spoof.png", "text/html"));

    public enum InlineParam
    {
        NONE, TRUE, FALSE;

        public ActionURL apply(ActionURL url)
        {
            ActionURL ret = url.clone().deleteParameter("inline");
            return this == NONE ? ret : ret.addParameter("inline", this == TRUE);
        }
    }

    /** Whether a file with this name may open in the browser */
    public static boolean isInlineType(String filename)
    {
        return Set.of("png", "pdf").contains(FileUtil.getExtension(filename));
    }

    public static boolean expectInline(String filename, InlineParam param, boolean actionAllowsInline)
    {
        return actionAllowsInline && param == InlineParam.TRUE && isInlineType(filename);
    }

    /** Inline responses carry the type the name implies, whatever the client claimed; everything but PDF is sandboxed */
    public static void assertDownload(String label, MockHttpServletResponse response, String filename, boolean inline)
    {
        assertEquals(label, HttpServletResponse.SC_OK, response.getStatus());
        String disposition = response.getHeader("Content-Disposition");
        assertTrue(label + ": " + disposition, Strings.CI.startsWith(disposition, inline ? "inline" : "attachment"));
        String servedType = StringUtils.substringBefore(response.getContentType(), ";").trim();
        if (inline)
            assertEquals(label, PageFlowUtil.getContentTypeFor(filename), servedType);
        assertEquals(label, "nosniff", response.getHeader(AuthFilter.X_CONTENT_TYPE_OPTIONS_HEADER_NAME));
        String cspHeader = ContentSecurityPolicyFilter.ContentSecurityPolicyType.Enforce.getHeaderName();
        assertEquals(label, !MimeMap.MimeType.PDF.getContentType().equals(servedType), response.getHeaders(cspHeader).contains(ResponseHelper.FILE_SANDBOX_POLICY));
    }
}
