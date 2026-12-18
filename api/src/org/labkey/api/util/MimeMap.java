/*
 * Copyright (c) 2003-2026 Fred Hutchinson Cancer Research Center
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
package org.labkey.api.util;

import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.util.logging.LogHelper;

import java.io.File;
import java.io.InputStream;
import java.net.FileNameMap;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * A mime type map that implements the java.net.FileNameMap interface.
 * Copied from Tomcat, modified to read from mime.txt, loaded as a classloader resource.
 */
public class MimeMap implements FileNameMap
{
    private static final Map<String, MimeType> mimeTypeMap = new HashMap<>(101);
    private static final Map<String, MimeType> extensionMap = new HashMap<>();

    public static final MimeMap DEFAULT = new MimeMap();

    public static class MimeType
    {
        private final String _contentType;
        private final boolean _json;

        public MimeType(String contentType)
        {
            this(contentType, false);
        }

        private MimeType(String contentType, boolean json)
        {
            _contentType = contentType;
            _json = json;
        }

        public String getContentType()
        {
            return _contentType;
        }

        public boolean isImage()
        {
            return _contentType.startsWith("image/");
        }

        /** True for image types every browser renders in an {@code <img>}; SVG qualifies because an {@code <img>} never runs its script */
        public boolean isInlineImage()
        {
            return INLINE_IMAGE_TYPES.contains(_contentType);
        }

        @Override
        public String toString()
        {
            return _contentType;
        }

        @Override
        public boolean equals(Object o)
        {
            if (this == o) return true;
            if (o == null || getClass() != o.getClass()) return false;

            return Objects.equals(_contentType, ((MimeType) o)._contentType);
        }

        @Override
        public int hashCode()
        {
            return Objects.hashCode(_contentType);
        }

        // Constants for a few common mime types. We could add a lot more. If you add/remove constants then modify the list below.
        // And if you can find a more official MimeType enum or constant list in one of our libraries then by all means get rid of these.
        public static final MimeType GIF = new MimeType("image/gif");
        public static final MimeType JPEG = new MimeType("image/jpeg");
        public static final MimeType PDF = new MimeType("application/pdf");
        public static final MimeType PNG = new MimeType("image/png");
        public static final MimeType SVG = new MimeType("image/svg+xml");

        public static final MimeType HTML = new MimeType("text/html");
        public static final MimeType PLAIN = new MimeType("text/plain");
        public static final MimeType XML = new MimeType("text/xml");
        public static final MimeType JSON = new MimeType("application/json", true);
        public static final MimeType TEXT_JSON = new MimeType("text/json", true);
        public static final MimeType CSP_REPORT_URI_JSON = new MimeType("application/csp-report", true);
        public static final MimeType CSP_REPORT_TO_JSON = new MimeType("application/reports+json", true);

        // Every browser displays these in an <img>
        private static final Set<String> INLINE_IMAGE_TYPES = Set.of(GIF._contentType, JPEG._contentType, PNG._contentType, SVG._contentType);
    }

    static
    {
        for (MimeType mt : Arrays.asList(MimeType.GIF, MimeType.JPEG, MimeType.PDF, MimeType.PNG, MimeType.SVG, MimeType.HTML, MimeType.PLAIN, MimeType.XML,
                MimeType.TEXT_JSON, MimeType.JSON, MimeType.CSP_REPORT_URI_JSON, MimeType.CSP_REPORT_TO_JSON))
        {
            mimeTypeMap.put(mt.getContentType(), mt);
        }

        try (InputStream is = MimeMap.class.getResourceAsStream("mime.txt"))
        {
            // tab delimited file is easier to edit in a spreadsheet
            List<String> lines = IOUtils.readLines(is, StringUtilsLabKey.DEFAULT_CHARSET);
            for (String line : lines)
            {
                int tab = StringUtils.indexOfAny(line, "\t ");
                if (tab < 0) continue;
                String extn = StringUtils.trimToNull(line.substring(0,tab));
                String mimeType = StringUtils.trimToNull(line.substring(tab+1));
                if (null != extn && null != mimeType)
                {
                    MimeType mt = mimeTypeMap.computeIfAbsent(mimeType, MimeType::new);
                    extensionMap.put(extn, mt);
                }
            }
        }
        catch (Exception e)
        {
            LogHelper.getLogger(MimeMap.class, "Resolves file names and extensions to MIME types").error("Failed loading MIME types", e);
        }
    }


    private static final Set<String> INLINE_TYPES = Set.of(MimeType.HTML.getContentType(), MimeType.PLAIN.getContentType(), MimeType.JSON.getContentType(),
            MimeType.PDF.getContentType(), "text/csv", "text/comma-separated-values", "text/tab-separated-values");

    private static final List<String> INLINE_TYPE_PREFIXES = List.of("image/", "audio/", "video/");

    /**
     * GH Issue 1972: false forces a response of this type to download whatever the caller asked for.
     * True only permits inline; allowInlineForFilenameDefault() decides what opens inline by default.
     */
    public static boolean canInline(@Nullable String contentType)
    {
        String baseType = baseType(contentType);
        return INLINE_TYPES.contains(baseType) || INLINE_TYPE_PREFIXES.stream().anyMatch(baseType::startsWith);
    }

    /**
     * GH Issue 1972: true if a browser rendering this type may run script from it: HTML, or any XML, which can hold
     * XHTML or SVG elements and XSLT. PDF script runs in the viewer's sandbox and JavaScript runs only when a page loads it.
     */
    public static boolean mayContainBrowserScript(@Nullable String contentType)
    {
        String baseType = baseType(contentType);
        return baseType.contains("html") || isXmlType(baseType);
    }

    public static boolean mayContainBrowserScript(@NotNull MimeType type)
    {
        return mayContainBrowserScript(type.getContentType());
    }

    static boolean isXmlType(String baseType)
    {
        return "text/xml".equals(baseType) || "application/xml".equals(baseType) || "text/xsl".equals(baseType) || baseType.endsWith("+xml");
    }

    // Locale.ROOT, since a Turkish default locale lowercases "IMAGE/SVG+XML" to "ımage/svg+xml"
    static String baseType(@Nullable String contentType)
    {
        return StringUtils.substringBefore(StringUtils.trimToEmpty(contentType), ";").trim().toLowerCase(Locale.ROOT);
    }

    public MimeType getMimeType(String extn)
    {
        extn = extn.toLowerCase();
        return extensionMap.get(extn);
    }

    private static final Set<String> DEFAULT_INLINE_TYPES = Set.of(MimeType.GIF.getContentType(), MimeType.JPEG.getContentType(),
            MimeType.PNG.getContentType(), MimeType.PDF.getContentType());

    /** Previously only used by attachment (and attachment like) actions.
     * Most usages force "Content-Disposition: attachment" but these types are still harmless
     * consider deprecating? */
    public boolean allowInlineForFilenameDefault(String filename)
    {
        MimeType mime = getMimeTypeFor(filename);
        return null != mime && DEFAULT_INLINE_TYPES.contains(baseType(mime.getContentType()));
    }


    @Nullable
    public MimeType getMimeTypeFor(String fileName)
    {
        String extn = FileUtil.getExtension(fileName);
        if (null == extn)
            return null;
        return getMimeType(extn);
    }


    public String getContentType(String extn)
    {
        MimeType type = getMimeType(extn);
        return type == null ? null : type.getContentType();
    }

    public boolean isInlineImage(String extn)
    {
        MimeType type = getMimeType(extn);
        return type != null && type.isInlineImage();
    }


    public boolean isInlineImageFor(String fileName)
    {
        String extn = FileUtil.getExtension(fileName);
        if (extn != null)
        {
            return isInlineImage(extn);
        }
        else
        {
            return false;
        }
    }

    public boolean isInlineImageFor(@NotNull File file)
    {
        String extn = FileUtil.getExtension(file);
        if (extn != null)
        {
            return isInlineImage(extn);
        }
        else
        {
            return false;
        }
    }


    public boolean isOfficeDocument(String extn)
    {
        MimeType mimeType = getMimeType(extn);
        if (null == mimeType)
            return false;
        String contentType = mimeType.getContentType();
        if (!contentType.startsWith("application/"))
            return false;
        String subType = contentType.substring("application/".length());
        return (subType.startsWith("vnd.openxmlformats-officedocument") || subType.startsWith("vnd.ms") || subType.startsWith("ms") || subType.equals("x-excel"));
    }


    public boolean isOfficeDocumentFor(String fileName)
    {
        String extn = FileUtil.getExtension(fileName);
        if (extn != null)
        {
            return isOfficeDocument(extn);
        }
        else
        {
            return false;
        }
    }


    public boolean isJsonContentTypeHeader(String contentType)
    {
        if (null == contentType)
            return false;
        var i = contentType.indexOf(";");
        if (i > 0)
            contentType = contentType.substring(0, i);
        var mt = mimeTypeMap.get(contentType.trim());
        return null != mt && mt._json;
    }


    @Override
    public String getContentTypeFor(String fileName)
    {
        String extn = FileUtil.getExtension(fileName);
        if (extn != null)
        {
            return getContentType(extn);
        }
        else
        {
            // no extension, no content type
            return null;
        }
    }



    public static class TestCase extends Assert
    {
        @Test
        public void testMimeMap()
        {
            MimeMap m = new MimeMap();

            MimeType h = new MimeType("text/html");
            assertEquals(h,m.getMimeType("html"));
            assertEquals(h.hashCode(), m.getMimeType("html").hashCode());

            assertEquals("image/jpeg", m.getContentTypeFor("photo.jpg"));
            assertEquals("image/jpeg", m.getContentTypeFor("photo.jpeg"));
            assertEquals("text/html", m.getContentTypeFor("file.htm"));
            assertEquals("text/html", m.getContentTypeFor("file.html"));

            assertTrue(m.isInlineImageFor("photo.jpg"));
            assertTrue(m.isInlineImageFor("photo.svg"));
            assertFalse(m.isInlineImageFor("file.html"));
            assertTrue(m.allowInlineForFilenameDefault("photo.jpg"));
            assertFalse(m.allowInlineForFilenameDefault("drawing.svg"));
            assertFalse(m.allowInlineForFilenameDefault("file.html"));
            for (String filename : Arrays.asList("photo.gif", "photo.png", "doc.pdf"))
                assertTrue(filename, m.allowInlineForFilenameDefault(filename));
            // canInline() types still download by default
            for (String filename : Arrays.asList("sample.txt", "data.csv", "data.tsv", "data.json", "photo.tiff", "photo.bmp", "song.mp3", "movie.mp4", "data.xml", "unknown"))
                assertFalse(filename, m.allowInlineForFilenameDefault(filename));
            MimeType pdf = m.getMimeType("pdf");
            assertTrue(canInline(pdf.getContentType()));
            assertFalse(pdf.isInlineImage());
            assertFalse(m.getMimeType("tiff").isInlineImage());

            assertTrue(m.isOfficeDocument("doc"));
            assertTrue(m.isOfficeDocument("docx"));
            assertTrue(m.isOfficeDocument("xls"));
            assertTrue(m.isOfficeDocument("xlsx"));
            assertTrue(m.isOfficeDocument("ppt"));
            assertTrue(m.isOfficeDocument("pptx"));
        }

        @Test
        public void testCanInline()
        {
            for (String type : Arrays.asList("text/html", "TEXT/PLAIN; charset=UTF-8", "application/json", "text/csv", "text/comma-separated-values",
                    "text/tab-separated-values", "application/pdf", "image/png", "image/webp", "image/svg+xml", "audio/mpeg", "video/mp4"))
                assertTrue(type, canInline(type));
            for (String type : Arrays.asList(null, "", "text/xml", "application/xml", "application/xhtml+xml", "application/rss+xml", "text/xsl",
                    "application/octet-stream", "application/javascript", "message/rfc822", "text/x-server-parsed-html"))
                assertFalse(type, canInline(type));
        }

        @Test
        public void testMayContainBrowserScript()
        {
            for (String type : Arrays.asList("text/html", "TEXT/HTML; charset=UTF-8", "text/x-server-parsed-html", "image/svg+xml", "text/xml",
                    "application/xml", "application/xhtml+xml", "application/rss+xml", "text/xsl"))
                assertTrue(type, mayContainBrowserScript(type));
            for (String type : Arrays.asList(null, "", "text/plain", "application/json", "text/csv", "image/png", "application/pdf",
                    "application/javascript", "text/javascript", "application/octet-stream"))
                assertFalse(type, mayContainBrowserScript(type));
            assertTrue(mayContainBrowserScript(MimeType.SVG));
            assertFalse(mayContainBrowserScript(MimeType.PNG));
        }
    }
}
