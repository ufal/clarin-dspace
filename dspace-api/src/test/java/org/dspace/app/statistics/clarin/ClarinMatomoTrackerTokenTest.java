/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.statistics.clarin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.dspace.AbstractDSpaceTest;
import org.dspace.services.ConfigurationService;
import org.dspace.services.factory.DSpaceServicesFactory;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.mock.web.MockHttpServletRequest;

public class ClarinMatomoTrackerTokenTest extends AbstractDSpaceTest {

    private static final String TOKEN_PROPERTY = "matomo.auth.token";
    private static final String TOKEN = "0123456789abcdef0123456789abcdef";

    private final ConfigurationService configurationService =
            DSpaceServicesFactory.getInstance().getConfigurationService();
    private String originalToken;

    @Before
    public void rememberToken() {
        originalToken = configurationService.getProperty(TOKEN_PROPERTY);
    }

    @After
    public void restoreToken() {
        configurationService.setProperty(TOKEN_PROPERTY, originalToken);
    }

    @Test
    public void requestIsCreatedOnlyWithAToken() {
        ClarinMatomoTracker tracker = new ClarinMatomoTracker();

        configurationService.setProperty(TOKEN_PROPERTY, "");
        assertNull(tracker.createMatomoRequest(new MockHttpServletRequest(), "page", "http://localhost/oai"));

        configurationService.setProperty(TOKEN_PROPERTY, TOKEN);
        assertEquals(TOKEN, tracker.createMatomoRequest(new MockHttpServletRequest(), "page", "http://localhost/oai")
                .getAuthToken());
    }
}
