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

package org.labkey.api.wiki;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.NodeVisitor;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.util.HtmlString;
import org.labkey.api.util.SafeToRenderEnum;
import org.labkey.api.view.HtmlView;
import org.labkey.api.view.HttpView;
import org.labkey.api.view.JspView;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * All of the different types of raw wiki content that can then be rendered to HTML or other views.
 * User: Tamra Myers
 * Date: Aug 17, 2006
 */
public enum WikiRendererType implements SafeToRenderEnum
{
    RADEOX
        {
            @Override
            public String getDisplayName() {return "Wiki Page";}
            @Override
            public String getFileExtension() {return ".wiki"; }
            @Override
            public HttpView<?> getSyntaxHelpView()
            {
                return new JspView<>("/org/labkey/api/wiki/wikiRadeoxHelp.jsp");
            }
            @Override
            public String bestAttemptConvertToMarkdown(String content)
            {
                // Extract code blocks first into placeholders so their contents are not
                // touched by inline transforms (italic, strikethrough, links, macro stripping).
                List<String> codeBlocks = new ArrayList<>();
                Matcher cm = Pattern.compile("\\{code\\}(.*?)\\{code\\}", Pattern.DOTALL).matcher(content);
                StringBuilder protectedContent = new StringBuilder();
                while (cm.find())
                {
                    cm.appendReplacement(protectedContent, Matcher.quoteReplacement("\0CODE" + codeBlocks.size() + "\0"));
                    codeBlocks.add(cm.group(1));
                }
                cm.appendTail(protectedContent);

                StringBuilder sb = new StringBuilder();
                for (String line : protectedContent.toString().split("\n", -1))
                {
                    // Headings: !!! before !! before ! to avoid partial matches
                    if (line.startsWith("!!! "))
                        line = "### " + line.substring(4);
                    else if (line.startsWith("!! "))
                        line = "## " + line.substring(3);
                    else if (line.startsWith("! "))
                        line = "# " + line.substring(2);
                    // Horizontal rule
                    else if (line.strip().equals("----"))
                        line = "---";
                    // Ordered lists (# conflicts with Markdown headings)
                    else if (line.startsWith("## "))
                        line = "    1. " + line.substring(3);
                    else if (line.startsWith("# "))
                        line = "1. " + line.substring(2);
                    // Nested unordered lists (* is already Markdown-compatible)
                    else if (line.startsWith("** "))
                        line = "    * " + line.substring(3);

                    // Italic: ''text'' or //text// (avoid matching :// in URLs)
                    line = line.replaceAll("''(.+?)''", "*$1*");
                    line = line.replaceAll("(?<!:)//(.+?)//", "*$1*");
                    // Strikethrough: --text-- → ~~text~~
                    line = line.replaceAll("--(.+?)--", "~~$1~~");
                    // Named links: [Title | URL] → [Title](URL)
                    line = line.replaceAll("\\[([^|\\]]+?)\\s*\\|\\s*([^\\]]+)\\]", "[$1]($2)");

                    sb.append(line).append("\n");
                }

                // Strip remaining {macro} tags (code placeholders contain no '{' so are safe)
                String result = sb.toString().replaceAll("\\{[^}]+\\}", "");

                // Restore code blocks as Markdown fences
                for (int i = 0; i < codeBlocks.size(); i++)
                    result = result.replace("\0CODE" + i + "\0", "```" + codeBlocks.get(i) + "```");

                return result.stripTrailing();
            }
        },
    HTML
        {
            @Override
            public String getDisplayName() {return "HTML";}
            @Override
            public String getFileExtension() {return ".html"; }
            @Override
            public String getContentType()
            {
                return "text/html";
            }
            @Override
            public HttpView<?> getSyntaxHelpView()
            {
                // Note: UseVisualEditor is always false -- remove or fix?
                return new JspView<>("/org/labkey/api/wiki/wikiHtmlHelp.jsp", false);
            }
            @Override
            public String bestAttemptConvertToMarkdown(String content)
            {
                org.jsoup.nodes.Document doc = Jsoup.parse(content);
                StringBuilder sb = new StringBuilder();
                Deque<String> listStack = new ArrayDeque<>();   // "ul" or "ol", tracks nesting

                doc.body().traverse(new NodeVisitor()
                {
                    @Override
                    public void head(Node node, int depth)
                    {
                        if (node instanceof TextNode tn)
                            sb.append(tn.text());
                        else if (node instanceof Element el)
                        {
                            String tag = el.tagName();
                            if (tag.matches("h[1-6]"))
                                sb.append("\n").append("#".repeat(tag.charAt(1) - '0')).append(" ");
                            else if (tag.equals("ul") || tag.equals("ol"))
                                listStack.push(tag);
                            else if (tag.equals("li"))
                            {
                                sb.append("\n");
                                int indent = Math.max(0, listStack.size() - 1) * 4;
                                sb.append(" ".repeat(indent));
                                sb.append("ol".equals(listStack.peek()) ? "1. " : "* ");
                            }
                            else if (tag.equals("a") && !el.attr("href").isEmpty())
                                sb.append("[");
                            else if (tag.equals("tr"))
                                sb.append("\n| ");
                            else if (List.of("p", "div").contains(tag))
                                sb.append("\n");
                        }
                    }

                    @Override
                    public void tail(Node node, int depth)
                    {
                        if (node instanceof Element el)
                        {
                            String tag = el.tagName();
                            if (tag.equals("ul") || tag.equals("ol"))
                            {
                                if (!listStack.isEmpty())
                                    listStack.pop();
                            }
                            else if (tag.equals("a") && !el.attr("href").isEmpty())
                                sb.append("](").append(el.attr("href")).append(")");
                            else if (tag.equals("td") || tag.equals("th"))
                                sb.append(" | ");
                            else if (tag.matches("h[1-6]|p|div|li|br"))
                                sb.append("\n");
                        }
                    }
                });
                return sb.toString().strip();
            }
        },
    TEXT_WITH_LINKS
        {
            @Override
            public String getDisplayName() {return "Plain Text";}
            @Override
            public String getFileExtension() {return ".txt"; }
        },
    MARKDOWN
        {
            @Override
            public String getDisplayName() {return "Markdown";}
            @Override
            public String getFileExtension() {return ".md";}
            @Override
            public HttpView<?> getSyntaxHelpView(){
                return new JspView<>("/org/labkey/api/wiki/wikiMarkdownHelp.jsp");
            }
        };

    public abstract String getDisplayName();

    public abstract String getFileExtension();

    /** Best-effort conversion of raw wiki source to Markdown for embedding/indexing. */
    public String bestAttemptConvertToMarkdown(String content)
    {
        return content;
    }

    public String getContentType()
    {
        return "text/plain";
    }

    public HttpView<?> getSyntaxHelpView()
    {
        return new HtmlView(HtmlString.EMPTY_STRING);  // No syntax help by default
    }

    public static WikiRendererType getType(String filename)
    {
        for (WikiRendererType wikiRendererType : WikiRendererType.values())
        {
            if (filename.toLowerCase().endsWith(wikiRendererType.getFileExtension().toLowerCase()))
            {
                return wikiRendererType;
            }
        }
        // Default to HTML
        return WikiRendererType.HTML;
    }

    public String getDocumentName(String wikiName)
    {
        return wikiName + getFileExtension();
    }

    public static class TestCase extends Assert
    {
        @Test
        public void testPassthrough()
        {
            String text = "Hello **world** with _some_ content\n\n## Already markdown";
            assertEquals(text, MARKDOWN.bestAttemptConvertToMarkdown(text));
            assertEquals(text, TEXT_WITH_LINKS.bestAttemptConvertToMarkdown(text));
        }

        @Test
        public void testRadeoxHeadings()
        {
            assertEquals("# Heading One", RADEOX.bestAttemptConvertToMarkdown("! Heading One").strip());
            assertEquals("## Heading Two", RADEOX.bestAttemptConvertToMarkdown("!! Heading Two").strip());
            assertEquals("### Heading Three", RADEOX.bestAttemptConvertToMarkdown("!!! Heading Three").strip());
        }

        @Test
        public void testRadeoxLists()
        {
            assertEquals("1. First", RADEOX.bestAttemptConvertToMarkdown("# First").strip());
            assertEquals("    1. Nested", RADEOX.bestAttemptConvertToMarkdown("## Nested").stripTrailing());
            assertEquals("    * Nested", RADEOX.bestAttemptConvertToMarkdown("** Nested").stripTrailing());
            // Unordered first level is already Markdown-compatible
            String result = RADEOX.bestAttemptConvertToMarkdown("* Item");
            assertTrue(result.contains("Item"));
        }

        @Test
        public void testRadeoxHorizontalRule()
        {
            assertEquals("---", RADEOX.bestAttemptConvertToMarkdown("----").strip());
        }

        @Test
        public void testRadeoxInlineFormatting()
        {
            assertEquals("*italic*", RADEOX.bestAttemptConvertToMarkdown("''italic''").strip());
            assertEquals("*italic*", RADEOX.bestAttemptConvertToMarkdown("//italic//").strip());
            assertEquals("~~strike~~", RADEOX.bestAttemptConvertToMarkdown("--strike--").strip());
        }

        @Test
        public void testRadeoxUrlNotItalicized()
        {
            String input = "Visit https://www.labkey.com for info";
            String result = RADEOX.bestAttemptConvertToMarkdown(input);
            assertTrue("URL must be preserved intact", result.contains("https://www.labkey.com"));
        }

        @Test
        public void testRadeoxLinks()
        {
            assertEquals("[LabKey](https://www.labkey.com)",
                RADEOX.bestAttemptConvertToMarkdown("[LabKey | https://www.labkey.com]").strip());
            // With extra whitespace around the URL
            assertEquals("[LabKey](https://www.labkey.com)",
                RADEOX.bestAttemptConvertToMarkdown("[LabKey |  https://www.labkey.com]").strip());
        }

        @Test
        public void testRadeoxCodeBlock()
        {
            String input = "{code}SELECT * FROM study.participant{code}";
            String result = RADEOX.bestAttemptConvertToMarkdown(input);
            assertTrue(result.contains("```"));
            assertTrue("Code content must be preserved", result.contains("SELECT * FROM study.participant"));
        }

        @Test
        public void testRadeoxCodeBlockProtectsInlineMarkup()
        {
            // Markup characters inside {code}...{code} must NOT be transformed
            String input = "{code}path = '//foo//bar' and --keep-- and [t | u]{code}";
            String result = RADEOX.bestAttemptConvertToMarkdown(input);
            assertTrue("// inside code must be preserved", result.contains("//foo//bar"));
            assertTrue("-- inside code must be preserved", result.contains("--keep--"));
            assertTrue("[..|..] inside code must be preserved", result.contains("[t | u]"));
        }

        @Test
        public void testRadeoxMacroStripping()
        {
            assertEquals("", RADEOX.bestAttemptConvertToMarkdown("{toc}").strip());
            String result = RADEOX.bestAttemptConvertToMarkdown("Before {include:SomePage} after");
            assertTrue(result.contains("Before"));
            assertTrue(result.contains("after"));
            assertFalse(result.contains("{include"));
        }

        @Test
        public void testHtmlHeadings()
        {
            assertEquals("# Title", HTML.bestAttemptConvertToMarkdown("<h1>Title</h1>").strip());
            assertEquals("## Section", HTML.bestAttemptConvertToMarkdown("<h2>Section</h2>").strip());
            assertEquals("### Sub", HTML.bestAttemptConvertToMarkdown("<h3>Sub</h3>").strip());
            assertEquals("#### Deep", HTML.bestAttemptConvertToMarkdown("<h4>Deep</h4>").strip());
        }

        @Test
        public void testHtmlTagsStripped()
        {
            assertEquals("plain text", HTML.bestAttemptConvertToMarkdown("<div><span>plain</span> <b>text</b></div>").strip());
        }

        @Test
        public void testHtmlParagraphs()
        {
            String result = HTML.bestAttemptConvertToMarkdown("<p>First paragraph</p><p>Second paragraph</p>");
            assertTrue(result.contains("First paragraph"));
            assertTrue(result.contains("Second paragraph"));
        }

        @Test
        public void testHtmlUnorderedList()
        {
            String result = HTML.bestAttemptConvertToMarkdown("<ul><li>One</li><li>Two</li></ul>");
            assertTrue("Items should have * prefix: " + result, result.contains("* One"));
            assertTrue("Items should have * prefix: " + result, result.contains("* Two"));
        }

        @Test
        public void testHtmlOrderedList()
        {
            String result = HTML.bestAttemptConvertToMarkdown("<ol><li>First</li><li>Second</li></ol>");
            assertTrue("Items should have 1. prefix: " + result, result.contains("1. First"));
            assertTrue("Items should have 1. prefix: " + result, result.contains("1. Second"));
        }

        @Test
        public void testHtmlNestedList()
        {
            String result = HTML.bestAttemptConvertToMarkdown(
                "<ul><li>Outer<ul><li>Inner</li></ul></li></ul>");
            assertTrue("Outer item: " + result, result.contains("* Outer"));
            assertTrue("Inner item should be indented: " + result, result.contains("    * Inner"));
        }

        @Test
        public void testHtmlAnchorPreservesHref()
        {
            String result = HTML.bestAttemptConvertToMarkdown("Visit <a href=\"https://www.labkey.com\">LabKey</a> today");
            assertTrue("href should be preserved: " + result, result.contains("[LabKey](https://www.labkey.com)"));
        }

        @Test
        public void testHtmlAnchorWithoutHref()
        {
            // Anchor with no href should just emit its text — not wrapped in []()
            String result = HTML.bestAttemptConvertToMarkdown("<a name=\"bookmark\">jump</a>");
            assertEquals("jump", result.strip());
        }

        @Test
        public void testHtmlTableCellsSeparated()
        {
            String result = HTML.bestAttemptConvertToMarkdown(
                "<table><tr><td>A</td><td>B</td><td>C</td></tr></table>");
            assertTrue("Cells must be separated, not run together: " + result,
                result.contains("A") && result.contains("B") && result.contains("C")
                    && !result.contains("ABC"));
        }

        @Test
        public void testNeverLoseText()
        {
            String radeoxDoc = """
                ! Introduction
                This is ''important'' content with a [link | https://example.com]
                !! Details
                More text here {toc}
                """;
            String radeoxResult = RADEOX.bestAttemptConvertToMarkdown(radeoxDoc);
            for (String word : List.of("Introduction", "important", "content", "link", "Details", "More", "text", "here"))
                assertTrue("RADEOX conversion lost word: " + word, radeoxResult.contains(word));

            String htmlDoc = "<h1>Title</h1><p>Body <b>content</b> here</p><ul><li>Item one</li><li>Item two</li></ul>";
            String htmlResult = HTML.bestAttemptConvertToMarkdown(htmlDoc);
            for (String word : List.of("Title", "Body", "content", "here", "Item", "one", "two"))
                assertTrue("HTML conversion lost word: " + word, htmlResult.contains(word));
        }
    }
}
