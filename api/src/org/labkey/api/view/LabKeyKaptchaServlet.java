/*
 * Copyright (c) 2024-2026 LabKey Corporation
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
package org.labkey.api.view;

import com.google.code.kaptcha.Constants;
import com.google.code.kaptcha.Producer;
import com.google.code.kaptcha.util.Config;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.Serializable;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.Objects;
import java.util.Properties;

import jakarta.servlet.Servlet;
import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.labkey.api.util.SessionHelper;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockServletConfig;

/**
 * This servlet uses the settings passed into it via the Producer api.
 * Cloned from https://github.com/penggle/kaptcha/blob/master/src/main/java/com/google/code/kaptcha/servlet/KaptchaServlet.java
 * and adapted for javax -> jakarta namespace
 *
 * @author testvoogd@hotmail.com
 * @author jon
 * @author cliffano
 */
public class LabKeyKaptchaServlet extends HttpServlet implements Servlet
{
    private final Properties props = new Properties();

    private Producer kaptchaProducer = null;

    private static final String SESSION_KEY = "KaptchaChallenge";

    // One attribute so text and image are always replaced together
    private record Challenge(String text, @Nullable String queryString, byte[] image) implements Serializable {}

    /*
     * (non-Javadoc)
     *
     * @see javax.servlet.Servlet#init(javax.servlet.ServletConfig)
     */
    @Override
    public void init(ServletConfig conf) throws ServletException
    {
        super.init(conf);

        // Switch off disk based caching.
        ImageIO.setUseCache(false);

        Enumeration<?> initParams = conf.getInitParameterNames();
        while (initParams.hasMoreElements())
        {
            String key = (String) initParams.nextElement();
            String value = conf.getInitParameter(key);
            this.props.put(key, value);
        }

        Config config = new Config(this.props);
        this.kaptchaProducer = config.getProducerImpl();
    }

    @Override
    public void doGet(HttpServletRequest req, HttpServletResponse resp)
            throws IOException
    {
        setHeaders(resp);

        HttpSession session = req.getSession();
        String queryString = req.getQueryString();
        Challenge challenge;

        // Lock so overlapping first fetches of one URL can't each serve a different image
        synchronized (SessionHelper.getSessionLock(session))
        {
            challenge = (Challenge) session.getAttribute(SESSION_KEY);

            // Re-fetches of the same URL (browser re-requests, HEAD-then-GET) must not change the answer
            if (challenge == null || !Objects.equals(queryString, challenge.queryString()))
            {
                String capText = this.kaptchaProducer.createText();
                BufferedImage bi = this.kaptchaProducer.createImage(capText);
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                ImageIO.write(bi, "jpg", bytes);
                challenge = new Challenge(capText, queryString, bytes.toByteArray());
                session.setAttribute(SESSION_KEY, challenge);
            }
        }

        resp.getOutputStream().write(challenge.image());
    }

    @Override
    protected void doHead(HttpServletRequest req, HttpServletResponse resp)
    {
        setHeaders(resp);
    }

    private static void setHeaders(@NotNull HttpServletResponse resp)
    {
        // Set to expire far in the past.
        resp.setDateHeader("Expires", 0);
        // Set standard HTTP/1.1 no-cache headers.
        resp.setHeader("Cache-Control", "no-store, no-cache, must-revalidate");
        // Set IE extended HTTP/1.1 no-cache headers (use addHeader).
        resp.addHeader("Cache-Control", "post-check=0, pre-check=0");
        // Set standard HTTP/1.0 no-cache header.
        resp.setHeader("Pragma", "no-cache");

        // return a jpeg
        resp.setContentType("image/jpeg");
    }

    private static @Nullable String getExpectedText(@Nullable HttpSession session)
    {
        Challenge challenge = session == null ? null : (Challenge) session.getAttribute(SESSION_KEY);
        return challenge == null ? null : challenge.text();
    }

    /** Returns the expected captcha text and removes it, so each image can be checked only once. */
    public static @Nullable String consumeExpectedText(@Nullable HttpSession session)
    {
        if (session == null)
            return null;

        // Lock so parallel posts can't both read the text before either removes it
        synchronized (SessionHelper.getSessionLock(session))
        {
            String text = getExpectedText(session);
            session.removeAttribute(SESSION_KEY);
            return text;
        }
    }

    public static class TestCase extends Assert
    {
        private LabKeyKaptchaServlet _servlet;

        @Before
        public void setUp() throws ServletException
        {
            MockServletConfig config = new MockServletConfig();
            config.addInitParameter(Constants.KAPTCHA_TEXTPRODUCER_CHAR_LENGTH, "6");
            _servlet = new LabKeyKaptchaServlet();
            _servlet.init(config);
        }

        private MockHttpServletResponse fetch(MockHttpServletRequest req, String method, String queryString) throws Exception
        {
            req.setMethod(method);
            req.setRequestURI("/kaptcha.jpg");
            req.setQueryString(queryString);
            MockHttpServletResponse resp = new MockHttpServletResponse();
            _servlet.service(req, resp);
            return resp;
        }

        private MockHttpServletResponse fetch(MockHttpSession session, String method, String queryString) throws Exception
        {
            MockHttpServletRequest req = new MockHttpServletRequest();
            req.setSession(session);
            return fetch(req, method, queryString);
        }

        private static String text(MockHttpSession session)
        {
            return getExpectedText(session);
        }

        @Test
        public void testRefetchSameUrlKeepsTextAndImage() throws Exception
        {
            MockHttpSession session = new MockHttpSession();
            byte[] first = fetch(session, "GET", "ts=1").getContentAsByteArray();
            String expected = text(session);
            assertNotNull(expected);
            assertTrue(first.length > 0);

            MockHttpServletResponse head = fetch(session, "HEAD", "ts=1");
            assertEquals("image/jpeg", head.getContentType());
            assertEquals(0, head.getContentAsByteArray().length);
            assertEquals("HEAD changed the expected text", expected, text(session));

            byte[] second = fetch(session, "GET", "ts=1").getContentAsByteArray();
            assertEquals("Re-GET changed the expected text", expected, text(session));
            assertArrayEquals("Re-GET of the same URL returned a different image", first, second);
        }

        @Test
        public void testHeadOnFreshRequestCreatesNothing() throws Exception
        {
            MockHttpServletRequest req = new MockHttpServletRequest();
            MockHttpServletResponse resp = fetch(req, "HEAD", "ts=1");
            assertNull("HEAD created a session", req.getSession(false));
            assertEquals("image/jpeg", resp.getContentType());
            assertEquals(0, resp.getContentAsByteArray().length);

            MockHttpSession session = new MockHttpSession();
            fetch(session, "HEAD", "ts=1");
            assertNull("HEAD stored captcha text", text(session));
        }

        @Test
        public void testNewQueryStringRegenerates() throws Exception
        {
            MockHttpSession session = new MockHttpSession();
            byte[] first = fetch(session, "GET", "ts=1").getContentAsByteArray();
            byte[] second = fetch(session, "GET", "ts=2").getContentAsByteArray();
            assertNotNull(text(session));
            assertFalse("A new query string must produce a new image", Arrays.equals(first, second));
        }

        @Test
        public void testConsumeExpectedText() throws Exception
        {
            assertNull(consumeExpectedText(null));

            MockHttpSession session = new MockHttpSession();
            fetch(session, "GET", "ts=1");
            String expected = text(session);
            fetch(session, "HEAD", "ts=1");
            fetch(session, "GET", "ts=1");

            assertEquals(expected, consumeExpectedText(session));
            assertNull(text(session));
            assertNull("Second consume must find nothing", consumeExpectedText(session));

            fetch(session, "GET", "ts=1");
            assertNotNull("GET after consume must generate new text, even for the same URL", text(session));
        }
    }
}
