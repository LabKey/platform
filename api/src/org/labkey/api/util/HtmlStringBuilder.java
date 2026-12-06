/*
 * Copyright (c) 2019-2026 LabKey Corporation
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

import com.google.errorprone.annotations.CompileTimeConstant;
import org.apache.commons.lang3.StringUtils;
import org.jetbrains.annotations.NotNull;

import java.util.regex.Pattern;

/// A mutable builder for constructing an [HtmlString] incrementally. Plain `String` arguments
/// passed to [#append(String)] are automatically HTML-encoded; pre-encoded [HtmlString] values
/// are appended as-is. Call [#getHtmlString()] to obtain the final immutable [HtmlString].
///
/// For structured HTML with elements and attributes, prefer the [DOM] DSL instead.
///
/// @see HtmlString
/// @see DOM
public class HtmlStringBuilder implements HasHtmlString, SafeToRender
{
    private final StringBuilder _sb = new StringBuilder();

    // Use of() factory methods
    private HtmlStringBuilder()
    {
    }

    public static HtmlStringBuilder of()
    {
        return new HtmlStringBuilder();
    }

    public static HtmlStringBuilder of(String s)
    {
        return new HtmlStringBuilder().append(s);
    }

    public static HtmlStringBuilder of(HtmlString hs)
    {
        return new HtmlStringBuilder().append(hs);
    }

    public static HtmlStringBuilder of(HasHtmlString hhs)
    {
        return new HtmlStringBuilder().append(hhs);
    }

    // Create a new HtmlStringBuilder initialized with an HtmlString repeated count times
    public static HtmlStringBuilder repeat(HtmlString hs, int count)
    {
        HtmlStringBuilder builder = new HtmlStringBuilder();
        builder._sb.append(StringUtils.repeat(hs.toString(), count));
        return builder;
    }

    public HtmlStringBuilder append(String s)
    {
        _sb.append(h(s));
        return this;
    }

    public HtmlStringBuilder unsafeAppend(@CompileTimeConstant String s)
    {
        _sb.append(s);
        return this;
    }

    public HtmlStringBuilder append(char c)
    {
        _sb.append(h(String.valueOf(c)));
        return this;
    }

    public HtmlStringBuilder append(int i)
    {
        return append(Integer.toString(i));
    }

    public HtmlStringBuilder append(long l)
    {
        return append(Long.toString(l));
    }

    public HtmlStringBuilder append(HtmlString hs)
    {
        _sb.append(hs.toString());
        return this;
    }

    public HtmlStringBuilder append(HasHtmlString hhs)
    {
        _sb.append(hhs.getHtmlString());
        return this;
    }

    public HtmlStringBuilder append(HtmlStringBuilder hsb)
    {
        _sb.append(hsb._sb);
        return this;
    }

    public HtmlStringBuilder insert(int offset, HtmlString str)
    {
        _sb.insert(offset, str.toString());
        return this;
    }

    /**
     * startTag() and endTag() help reduce the usages of HtmlString.unsafe()
     * If you are using these a lot consider using org.labkey.api.util.DOM instead
     */
    private final static Pattern tagPattern = Pattern.compile("[a-zA-Z]+");

    public HtmlStringBuilder startTag(@NotNull @CompileTimeConstant String tag)
    {
        assert(tagPattern.matcher(tag).matches());
        _sb.append("<").append(tag).append(">");
        return this;
    }

    public HtmlStringBuilder endTag(@NotNull @CompileTimeConstant String tag)
    {
        assert(tagPattern.matcher(tag).matches());
        _sb.append("</").append(tag).append(">");
        return this;
    }

    public int length()
    {
        return _sb.length();
    }

    public boolean isEmpty()
    {
        return length() == 0;
    }

    private static String h(String s)
    {
        return PageFlowUtil.filter(s);
    }

    @Override
    public HtmlString getHtmlString()
    {
        return HtmlString.unsafe(_sb.toString());
    }

    @Override
    public String toString()
    {
        return getHtmlString().toString();
    }
}
