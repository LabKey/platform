/*
 * Copyright (c) 2015-2026 LabKey Corporation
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
package org.labkey.api.reader;

import org.apache.commons.io.ByteOrderMark;
import org.apache.commons.io.input.BOMInputStream;
import org.apache.commons.io.input.XmlStreamReader;
import org.labkey.api.util.StringUtilsLabKey;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.Charset;

/**
 *  Factory methods to create Readers, ensuring correct character sets and buffering by default.
 */
public class Readers
{
    public static Reader getUnbufferedReader(InputStream in)
    {
        return new InputStreamReader(in, StringUtilsLabKey.DEFAULT_CHARSET);
    }

    public static Reader getUnbufferedReader(File file) throws FileNotFoundException
    {
        return getUnbufferedReader(new FileInputStream(file));
    }

    public static BufferedReader getReader(InputStream in)
    {
        return new BufferedReader(getUnbufferedReader(in));
    }

    public static BufferedReader getReader(File file) throws FileNotFoundException
    {
        return getReader(new FileInputStream(file));
    }

    // Detects XML file character encoding based on BOM, XML prolog, or content type... falling back on UTF-8
    public static BufferedReader getXmlReader(InputStream in) throws IOException
    {
        return new BufferedReader(XmlStreamReader.builder().setInputStream(in).get());
    }

    // Detects XML file character encoding based on BOM, XML prolog, or content type... falling back on UTF-8
    public static BufferedReader getXmlReader(File file) throws IOException
    {
        return new BufferedReader(XmlStreamReader.builder().setFile(file).get());
    }

    /**
     * Detects text file character encoding based on BOM... falling back on UTF-8 if no BOM present
     */
    public static BufferedReader getBOMDetectingReader(InputStream in) throws IOException
    {
        return new BufferedReader(getBOMDetectingUnbufferedReader(in));
    }

    /**
     * Detects text file character encoding based on BOM... falling back on UTF-8 if no BOM present
     */
    public static Reader getBOMDetectingUnbufferedReader(InputStream in) throws IOException
    {
        return getBOMDetectingUnbufferedReader(in, ByteOrderMark.UTF_8, ByteOrderMark.UTF_16BE, ByteOrderMark.UTF_16LE, ByteOrderMark.UTF_32BE, ByteOrderMark.UTF_32LE);
    }

    /**
     * Decodes as a browser would, per <a href="https://encoding.spec.whatwg.org/#bom-sniff">WHATWG Encoding BOM sniff</a>:
     * no UTF-32, so FF FE 00 00 is UTF-16LE. Use for content a browser renders.
     */
    public static Reader getBrowserBOMDetectingUnbufferedReader(InputStream in) throws IOException
    {
        return getBOMDetectingUnbufferedReader(in, ByteOrderMark.UTF_8, ByteOrderMark.UTF_16BE, ByteOrderMark.UTF_16LE);
    }

    private static Reader getBOMDetectingUnbufferedReader(InputStream in, ByteOrderMark... boms) throws IOException
    {
        BOMInputStream bos = BOMInputStream.builder()
            .setInputStream(in)
            .setByteOrderMarks(boms)
            .get();
        Charset charset = bos.hasBOM() ? Charset.forName(bos.getBOM().getCharsetName()) : StringUtilsLabKey.DEFAULT_CHARSET;
        return new InputStreamReader(bos, charset);
    }

    /**
     * Detects text file character encoding based on BOM... falling back on UTF-8 if no BOM present
     */
    public static Reader getBOMDetectingUnbufferedReader(File file) throws IOException
    {
        return getBOMDetectingUnbufferedReader(new FileInputStream(file));
    }
}
