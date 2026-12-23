/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.rest.utils;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.dspace.services.ConfigurationService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * The lines {@link DSpaceAPIRequestLoggingFilter} writes for a request contain no tokens.
 */
public class DSpaceAPIRequestLoggingFilterTest {

    private static final String TOKEN = "3f2504e0-4f89-11d3-9a0c-0305e82c3301";

    private final List<String> lines = new ArrayList<>();
    private final Logger logger = (Logger) LogManager.getLogger(DSpaceAPIRequestLoggingFilter.class);
    private final AbstractAppender appender = new AbstractAppender("lines", null, null, true, Property.EMPTY_ARRAY) {
        @Override
        public void append(LogEvent event) {
            lines.add(event.getMessage().getFormattedMessage());
        }
    };
    private Level oldLevel;
    private DSpaceAPIRequestLoggingFilter filter;

    @Before
    public void setUp() {
        ConfigurationService configurationService = mock(ConfigurationService.class);
        when(configurationService.getBooleanProperty(eq("logging.server.include-query-string"), eq(false)))
            .thenReturn(true);
        when(configurationService.getBooleanProperty("logging.server.include-after-request")).thenReturn(true);
        when(configurationService.getIntProperty(eq("logging.server.max-payload-length"), anyInt())).thenReturn(100);
        filter = new DSpaceAPIRequestLoggingFilter();
        ReflectionTestUtils.setField(filter, "configurationService", configurationService);
        appender.start();
        logger.addAppender(appender);
        oldLevel = logger.getLevel();
        logger.setLevel(Level.INFO);
    }

    @After
    public void tearDown() {
        logger.removeAppender(appender);
        logger.setLevel(oldLevel);
        appender.stop();
    }

    /**
     * Sends a GET request through the filter and returns the lines it logged, before and after the request.
     */
    private List<String> log(String uri, String query, String header, String referrer) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        request.setQueryString(query);
        if (header != null) {
            request.addHeader(header, referrer);
        }
        lines.clear();
        filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
        assertEquals(2, lines.size());
        return lines;
    }

    /**
     * Checks that no part of the token is in the line, also not the part after its first hyphen.
     */
    private void assertHidden(String line) {
        assertThat(line, not(containsString(TOKEN)));
        assertThat(line, not(containsString(TOKEN.substring(TOKEN.indexOf('-') + 1))));
    }

    @Test
    public void hidesTokensInTheReferrer() throws Exception {
        List<String> referrers = List.of(
            "/items/x?accessToken=" + TOKEN,
            "/items/x?accessToken=abc%2B" + TOKEN,
            "/forgot/" + TOKEN,
            "/forgot/abc%2B" + TOKEN,
            "/request-a-copy/" + TOKEN + "/grant",
            "/login/auth-failed?netid=" + TOKEN,
            "/info/end-user-agreement?redirect=%252Fitems%252Fx%253FaccessToken%253D" + TOKEN,
            "/info/end-user-agreement?redirect=%252Frequest-a-copy%252F" + TOKEN + "%252Fgrant");
        for (String referrer : referrers) {
            String line = log("/server/api", null, "X-REFERRER", referrer).get(0);
            assertHidden(line);
        }
    }

    @Test
    public void hidesTokensInTheRefererHeader() throws Exception {
        String line = log("/server/api/core/bitstreams/1/content", null, "Referer",
                          "https://example.org/bitstreams/1/download?dtoken=" + TOKEN).get(0);
        assertHidden(line);
        assertThat(line, containsString("originated from https://example.org/bitstreams/1/download?dtoken=***"));
    }

    @Test
    public void hidesTokensInTheRequest() throws Exception {
        for (String line : log("/server/api/tools/itemrequests/" + TOKEN, null, null, null)) {
            assertHidden(line);
            assertThat(line, containsString("/server/api/tools/itemrequests/***]"));
        }
        for (String line : log("/server/api/tools/itemrequests/search/byAccessToken", "accessToken=" + TOKEN,
                               null, null)) {
            assertHidden(line);
            assertThat(line, containsString("/server/api/tools/itemrequests/search/byAccessToken?accessToken=***]"));
        }
    }

    @Test
    public void keepsOtherAddressesAsTheyAre() throws Exception {
        String line = log("/server/api/core/items/1", "embed=thumbnail", "X-REFERRER",
                          "/items/1/request-a-copy?bitstream=2").get(0);
        assertThat(line, containsString("GET /server/api/core/items/1?embed=thumbnail] originated from "
            + "/items/1/request-a-copy?bitstream=2"));

        line = log("/server/api/discover/search/objects", "query=x", "X-REFERRER", "/search?query=x").get(0);
        assertThat(line, containsString("GET /server/api/discover/search/objects?query=x] originated from "
            + "/search?query=x"));
    }
}
