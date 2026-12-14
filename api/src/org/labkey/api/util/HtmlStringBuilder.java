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
import org.jetbrains.annotations.Nullable;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.util.DOM.Renderable;

import java.util.List;
import java.util.regex.Pattern;

import static org.labkey.api.util.DOM.BR;
import static org.labkey.api.util.DOM.SPAN;
import static org.labkey.api.util.DOM.cl;

/// A mutable builder for constructing an [HtmlString] incrementally. Plain `String` arguments
/// passed to [#append(String)] are automatically HTML-encoded; pre-encoded [HtmlString] values
/// are appended as-is. Start with [#unsafe(String)] when the first chunk is constant markup, and pass
/// [DOM] elements straight to [#of(Renderable)] or [#append(Renderable)]. Call [#getHtmlString()] to obtain
/// the final immutable [HtmlString].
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

    public static HtmlStringBuilder of(@Nullable String s)
    {
        return new HtmlStringBuilder().append(s);
    }

    public static HtmlStringBuilder of(@Nullable HtmlString hs)
    {
        return new HtmlStringBuilder().append(hs);
    }

    public static HtmlStringBuilder of(@Nullable HasHtmlString hhs)
    {
        return new HtmlStringBuilder().append(hhs);
    }

    public static HtmlStringBuilder of(@Nullable Renderable renderable)
    {
        return new HtmlStringBuilder().append(renderable);
    }

    public static HtmlStringBuilder unsafe(@CompileTimeConstant String s)
    {
        return new HtmlStringBuilder().unsafeAppend(s);
    }

    // Create a new HtmlStringBuilder initialized with an HtmlString repeated count times
    public static HtmlStringBuilder repeat(HtmlString hs, int count)
    {
        HtmlStringBuilder builder = new HtmlStringBuilder();
        builder._sb.append(StringUtils.repeat(hs.toString(), count));
        return builder;
    }

    public HtmlStringBuilder unsafeAppend(@CompileTimeConstant String s)
    {
        _sb.append(s);
        return this;
    }

    public HtmlStringBuilder append(@Nullable String s)
    {
        _sb.append(h(s));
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

    public HtmlStringBuilder append(@Nullable HtmlString hs)
    {
        if (hs != null)
            _sb.append(hs);
        return this;
    }

    public HtmlStringBuilder append(@Nullable HasHtmlString hhs)
    {
        if (hhs != null)
            _sb.append(hhs.getHtmlString());
        return this;
    }

    public HtmlStringBuilder append(@Nullable HtmlStringBuilder hsb)
    {
        if (hsb != null)
            _sb.append(hsb._sb);
        return this;
    }

    public HtmlStringBuilder append(@Nullable Renderable renderable)
    {
        if (renderable != null)
            renderable.appendTo(_sb);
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

    public static class TestCase extends Assert
    {
        private static final String RAW = "<a href=\"x\">&</a>";
        private static final String ENCODED = "&lt;a href=&quot;x&quot;&gt;&amp;&lt;/a&gt;";

        private record Case(String description, HtmlStringBuilder builder, String expected) {}

        @Test
        public void testBuild()
        {
            for (Case c : List.of(
                new Case("of()", of(), ""),
                new Case("of(String)", of(RAW), ENCODED),
                new Case("unsafe", unsafe(RAW), RAW),
                new Case("of(HtmlString)", of(HtmlString.unsafe(RAW)), RAW),
                new Case("of(HasHtmlString)", of(unsafe(RAW)), RAW),
                new Case("of(Renderable)", of(SPAN(cl("c"), RAW)), "<span class=\"c\">" + ENCODED + "</span>"),
                new Case("of(null Renderable)", of((Renderable) null), ""),
                new Case("of(null HtmlString)", of((HtmlString) null), ""),
                new Case("of(null HasHtmlString)", of((HasHtmlString) null), ""),
                new Case("append(String)", unsafe("<p>").append(RAW).unsafeAppend("</p>"), "<p>" + ENCODED + "</p>"),
                new Case("append(null String)", of().append((String) null), ""),
                new Case("append(char, int, long)", of().append('<').append(-1).append(2L), "&lt;-12"),
                new Case("append(Renderable)", unsafe("<p>").append(BR()).append(HtmlString.NBSP), "<p><br />&nbsp;"),
                new Case("append(null Renderable)", unsafe("<p>").append((Renderable) null), "<p>"),
                new Case("append(null HtmlString)", unsafe("<p>").append((HtmlString) null), "<p>"),
                new Case("append(null HasHtmlString)", unsafe("<p>").append((HasHtmlString) null), "<p>"),
                new Case("append(null HtmlStringBuilder)", unsafe("<p>").append((HtmlStringBuilder) null), "<p>"),
                new Case("append(HtmlStringBuilder)", of("&").append(unsafe("<hr>")), "&amp;<hr>"),
                new Case("repeat", repeat(HtmlString.NBSP, 3), "&nbsp;&nbsp;&nbsp;"),
                new Case("startTag/endTag", of().startTag("b").append(RAW).endTag("b"), "<b>" + ENCODED + "</b>"),
                new Case("insert", of("b").insert(0, HtmlString.unsafe("<i>")), "<i>b")
            ))
            {
                assertEquals(c.description(), c.expected(), c.builder().getHtmlString().toString());
                assertEquals(c.description(), c.expected(), c.builder().toString());
                assertEquals(c.description(), c.expected().isEmpty(), c.builder().isEmpty());
                assertEquals(c.description(), c.expected().length(), c.builder().length());
            }
        }
    }
}
