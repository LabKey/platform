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

package org.labkey.api.data;

import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.time.FastDateFormat;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.attachments.DocumentWriter;
import org.labkey.api.security.AuthFilter;
import org.labkey.api.util.ResponseHelper;
import org.labkey.filters.ContentSecurityPolicyFilter;
import org.springframework.http.ContentDisposition;
import org.springframework.mock.web.MockHttpServletResponse;

import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.TimeZone;

/**
 * A DocumentWriter that holds its contents in memory as a byte array such that it can be cached for reuse
 * User: jeckels
 * Date: Nov 18, 2005
 */
public class CacheableWriter implements DocumentWriter
{
    public static final CacheableWriter noDocument = new CacheableWriter() {
        @Override
        public String toString()
        {
            return "No Document";
        }
    };

    private String _contentType;
    private ContentDisposition _disposition;
    private int _size;
    private final ByteArrayOutputStream _bOut = new ByteArrayOutputStream();
    private byte[] _bytes;

    public CacheableWriter()
    {
    }

    public CacheableWriter(String contentType, InputStream is) throws IOException
    {
        this(contentType, IOUtils.toByteArray(is));
    }

    public CacheableWriter(String contentType, byte[] bytes)
    {
        _bytes = bytes;
        _size = _bytes.length;
        _contentType = contentType;
    }

    @Override
    public void setContentType(String contentType)
    {
        _contentType = contentType;
    }

    @Override
    public void setContentDisposition(ContentDisposition value)
    {
        _disposition = value;
    }

    @Override
    public void setContentLength(int size)
    {
        _size = size;
    }

    @Override
    public OutputStream getOutputStream()
    {
        return _bOut;
    }

    public byte[] getBytes()
    {
        if (_bytes == null)
        {
            _bytes = _bOut.toByteArray();
        }

        return _bytes;
    }

    public void writeToResponse(HttpServletResponse response, Calendar expires) throws IOException
    {
        ResponseHelper.resetContent(response, ResponseHelper.CACHE_HEADERS);
        response.setContentType(_contentType);
        // GH Issue 1972: these are uploads (logos, favicons, background images), so a scripted SVG opened directly must not run
        ResponseHelper.setFileSecurityHeaders(response);
        if (expires != null)
        {
            String expiration = FastDateFormat.getInstance("EEE, dd MMM yyyy HH:mm:ss zzz", TimeZone.getTimeZone("GMT")).format(expires);
            response.setHeader("Expires", expiration);
        }
        if (_disposition != null)
        {
            ResponseHelper.setContentDisposition(response, _disposition);
        }
        response.setContentLength(_size);
        response.getOutputStream().write(getBytes());
    }

    public static class TestCase extends Assert
    {
        @Test
        public void testWriteToResponseSandboxes() throws IOException
        {
            MockHttpServletResponse response = new MockHttpServletResponse();
            new CacheableWriter("image/svg+xml", "<svg/>".getBytes(StandardCharsets.UTF_8)).writeToResponse(response, null);
            assertEquals("nosniff", response.getHeader(AuthFilter.X_CONTENT_TYPE_OPTIONS_HEADER_NAME));
            assertTrue(response.getHeaders(ContentSecurityPolicyFilter.ContentSecurityPolicyType.Enforce.getHeaderName()).contains(ResponseHelper.FILE_SANDBOX_POLICY));
            assertEquals("<svg/>", response.getContentAsString());
        }
    }
}
