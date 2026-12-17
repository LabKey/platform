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
package org.labkey.core.webdav;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** The WebDAV If request header, RFC 4918 Section 10.4 */
public class IfHeader
{
    public static final String NO_LOCK = "DAV:no-lock";

    /** Exactly one of stateToken and entityTag is set */
    public record Condition(boolean not, @Nullable String stateToken, @Nullable String entityTag) {}

    /** resourceTag is null for a No-tag-list, which applies to the Request-URI */
    public record StateList(@Nullable String resourceTag, List<Condition> conditions) {}

    /** What a condition is evaluated against: the resource's entity tag (null if it has none) and the lock tokens covering it */
    public record ResourceState(@Nullable String entityTag, Set<String> lockTokens) {}

    private final List<StateList> _lists;

    private IfHeader(List<StateList> lists)
    {
        _lists = List.copyOf(lists);
    }

    public List<StateList> getLists()
    {
        return _lists;
    }

    /** @return null when the header is absent; throws IllegalArgumentException when it is malformed */
    public static @Nullable IfHeader parse(@Nullable String header)
    {
        if (null == header || header.isBlank())
            return null;
        return new IfHeader(new Parser(header).parse());
    }

    /** RFC 4918 Section 10.4.1: a state token is submitted by appearing anywhere in the header, whether or not its list holds */
    public Set<String> getStateTokens()
    {
        Set<String> tokens = new LinkedHashSet<>();
        for (StateList list : _lists)
            for (Condition c : list.conditions())
                if (null != c.stateToken())
                    tokens.add(c.stateToken());
        return tokens;
    }

    /**
     * RFC 4918 Section 10.4.3: true when any list holds, and a list holds when all its conditions do.
     * @param stateOf the state of the list's resource, given its Resource-Tag (null for the Request-URI)
     */
    public boolean evaluate(Function<@Nullable String, ResourceState> stateOf)
    {
        for (StateList list : _lists)
        {
            ResourceState state = stateOf.apply(list.resourceTag());
            if (list.conditions().stream().allMatch(c -> holds(c, state)))
                return true;
        }
        return false;
    }

    private static boolean holds(Condition c, ResourceState state)
    {
        boolean match;
        String eTag = c.entityTag();
        if (null == eTag)
            // Section 10.4.8: DAV:no-lock never names a current lock
            match = !NO_LOCK.equals(c.stateToken()) && state.lockTokens().contains(c.stateToken());
        else
            match = null != state.entityTag() && weakMatch(eTag, state.entityTag());
        return c.not() != match;
    }

    /** RFC 9110 Section 8.8.3.2 weak comparison, which RFC 4918 Section 10.4.4 permits */
    static boolean weakMatch(@NotNull String a, @NotNull String b)
    {
        return opaque(a).equals(opaque(b));
    }

    private static String opaque(String eTag)
    {
        String trimmed = eTag.trim();
        return trimmed.startsWith("W/") ? trimmed.substring(2) : trimmed;
    }

    /** @return the Coded-URL's URI, e.g. the Lock-Token header (RFC 4918 Section 10.5); throws IllegalArgumentException when malformed */
    public static String parseCodedUrl(String header)
    {
        String trimmed = header.trim();
        if (trimmed.length() < 3 || trimmed.charAt(0) != '<' || trimmed.charAt(trimmed.length() - 1) != '>' || trimmed.indexOf('>') != trimmed.length() - 1)
            throw new IllegalArgumentException("Expected <URI>: " + header);
        return trimmed.substring(1, trimmed.length() - 1);
    }

    private static class Parser
    {
        private final String _s;
        private int _pos = 0;

        Parser(String s)
        {
            _s = s;
        }

        List<StateList> parse()
        {
            List<StateList> lists = new ArrayList<>();
            Boolean tagged = null;
            String tag = null;
            while (skipSpace())
            {
                char ch = _s.charAt(_pos);
                if (ch == '<')
                {
                    // Section 10.4.2: tagged and untagged lists can't be mixed
                    if (Boolean.FALSE.equals(tagged))
                        throw error("Resource-Tag after an untagged list");
                    tagged = true;
                    tag = readCodedUrl();
                    if (!skipSpace() || _s.charAt(_pos) != '(')
                        throw error("Resource-Tag without a list");
                }
                else if (ch == '(')
                {
                    if (null == tagged)
                        tagged = false;
                    lists.add(new StateList(tagged ? tag : null, readList()));
                }
                else
                {
                    throw error("Unexpected '" + ch + "'");
                }
            }
            if (lists.isEmpty())
                throw error("No lists");
            return lists;
        }

        private List<Condition> readList()
        {
            _pos++; // '('
            List<Condition> conditions = new ArrayList<>();
            while (true)
            {
                if (!skipSpace())
                    throw error("Unterminated list");
                if (_s.charAt(_pos) == ')')
                {
                    _pos++;
                    break;
                }
                boolean not = false;
                if (_s.startsWith("Not", _pos))
                {
                    not = true;
                    _pos += 3;
                    if (!skipSpace())
                        throw error("Not without a condition");
                }
                char ch = _s.charAt(_pos);
                if (ch == '<')
                    conditions.add(new Condition(not, readCodedUrl(), null));
                else if (ch == '[')
                    conditions.add(new Condition(not, null, readEntityTag()));
                else
                    throw error("Unexpected '" + ch + "'");
            }
            if (conditions.isEmpty())
                throw error("Empty list");
            return conditions;
        }

        /** Reads "<...>" and returns the text between the brackets */
        private String readCodedUrl()
        {
            int start = _pos + 1;
            int end = _s.indexOf('>', start);
            if (end < 0)
                throw error("Missing '>'");
            _pos = end + 1;
            return _s.substring(start, end);
        }

        /** "[" entity-tag "]", where the quoted opaque-tag may itself contain ']' */
        private String readEntityTag()
        {
            int start = _pos + 1;
            int quote = _s.indexOf('"', start);
            int closeQuote = quote < 0 ? -1 : _s.indexOf('"', quote + 1);
            int end = closeQuote < 0 ? -1 : _s.indexOf(']', closeQuote + 1);
            if (end < 0)
                throw error("Malformed entity tag");
            _pos = end + 1;
            return _s.substring(start, end).trim();
        }

        /** @return false at the end of the header */
        private boolean skipSpace()
        {
            while (_pos < _s.length() && Character.isWhitespace(_s.charAt(_pos)))
                _pos++;
            return _pos < _s.length();
        }

        private IllegalArgumentException error(String message)
        {
            return new IllegalArgumentException("Malformed If header at " + _pos + ": " + message);
        }
    }

    public static class TestCase extends Assert
    {
        private static final String TOKEN = "opaquelocktoken:{1_abc}";
        private static final String ETAG = "W/\"4-100\"";
        private static final ResourceState LOCKED = new ResourceState(ETAG, Set.of(TOKEN));
        private static final ResourceState UNLOCKED = new ResourceState(ETAG, Set.of());

        @Test
        public void testEvaluate()
        {
            record Case(String header, ResourceState state, boolean expected) {}
            for (Case c : List.of(
                    new Case("(<" + TOKEN + ">)", LOCKED, true),
                    new Case("(<" + TOKEN + ">)", UNLOCKED, false),
                    new Case("(<opaquelocktoken:{1_abc}x>)", LOCKED, false),
                    new Case("(<DAV:no-lock>)", LOCKED, false),
                    new Case("(Not <DAV:no-lock>)", UNLOCKED, true),
                    new Case("([" + ETAG + "])", UNLOCKED, true),
                    new Case("([\"4-100\"])", UNLOCKED, true),
                    new Case("([W/\"4-101\"])", UNLOCKED, false),
                    new Case("(Not [" + ETAG + "])", UNLOCKED, false),
                    new Case("(<" + TOKEN + "> [W/\"4-101\"]) (Not <DAV:no-lock> [W/\"4-101\"])", LOCKED, false),
                    new Case("(<" + TOKEN + "> [W/\"4-101\"]) (<" + TOKEN + "> [" + ETAG + "])", LOCKED, true),
                    new Case("([\"a]b\"])", new ResourceState("\"a]b\"", Set.of()), true),
                    new Case("([W/\"4-100\"])", new ResourceState(null, Set.of()), false)))
            {
                IfHeader h = IfHeader.parse(c.header());
                assertNotNull(c.header(), h);
                assertEquals(c.header(), c.expected(), h.evaluate(_ -> c.state()));
            }
        }

        @Test
        public void testTaggedLists()
        {
            IfHeader h = IfHeader.parse("</a> (<" + TOKEN + ">) </b> ([" + ETAG + "]) (Not <DAV:no-lock>)");
            assertNotNull(h);
            assertEquals(List.of("/a", "/b", "/b"), h.getLists().stream().map(StateList::resourceTag).toList());
            Map<String, ResourceState> states = Map.of("/a", UNLOCKED, "/b", new ResourceState("\"other\"", Set.of()));
            // The /a list fails (not locked) but the second /b list holds
            assertTrue(h.evaluate(states::get));
        }

        @Test
        public void testSubmittedTokens()
        {
            IfHeader h = IfHeader.parse("([" + ETAG + "]) (Not <" + TOKEN + ">) (<DAV:no-lock>)");
            assertNotNull(h);
            assertEquals(Set.of(TOKEN, NO_LOCK), h.getStateTokens());
        }

        @Test
        public void testMalformed()
        {
            assertNull(IfHeader.parse(null));
            assertNull(IfHeader.parse("  "));
            for (String header : List.of("<" + TOKEN + ">", "(", "()", "(Not)", "(" + TOKEN + ")", "([W/\"x\")", "(<a>) </b> (<c>)", "</b>", "x"))
                assertThrows(header, IllegalArgumentException.class, () -> IfHeader.parse(header));
            assertEquals(TOKEN, IfHeader.parseCodedUrl(" <" + TOKEN + "> "));
            for (String header : List.of(TOKEN, "<" + TOKEN, "<a>b>", "<>"))
                assertThrows(header, IllegalArgumentException.class, () -> IfHeader.parseCodedUrl(header));
        }
    }
}
