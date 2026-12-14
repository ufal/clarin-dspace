/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.rest.utils;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.dspace.services.ConfigurationService;
import org.junit.Test;

/**
 * Unit tests for {@link Utils}
 */
public class UtilsTest {

    @Test
    public void testIsTrustedRedirectUrlAcceptsTrustedHosts() {
        ConfigurationService config = redirectConfig();
        String[] trusted = {
            "http://localhost:4000",
            "http://localhost:4000/home",
            "HTTPS://LOCALHOST:4000/home",
            "http://localhost:8080/server/api/authn/status",
            "http://localhost:4000/search?query=a@b.org",
            "http://localhost:4000?query=a\\b",
            "http://localhost:4000#a@b",
            "http://localhost:4000/search?query=kůň"
        };
        for (String url : trusted) {
            assertTrue(url, Utils.isTrustedRedirectUrl(url, config));
        }
    }

    @Test
    public void testIsTrustedRedirectUrlRejectsOtherHostsAndUrlTricks() {
        ConfigurationService config = redirectConfig();
        String[] rejected = {
            null,
            "",
            "http://dspace.org/home",
            "http://dspace.org\\@localhost:4000/home",
            "http://dspace.org@localhost:4000/home",
            "http://localhost:4000\\dspace.org/home",
            "http://localhost:4000@dspace.org/home",
            "//dspace.org/home",
            "/home",
            "ftp://localhost:4000/home",
            "javascript://localhost:4000/%0aalert(1)"
        };
        for (String url : rejected) {
            assertFalse(String.valueOf(url), Utils.isTrustedRedirectUrl(url, config));
        }
    }

    @Test
    public void testIsTrustedRedirectUrlComparesHostsInAsciiForm() {
        ConfigurationService config = redirectConfig();
        // An ignore-case compare takes the dotless and the dotted i for i, browsers go to a different host
        assertFalse(Utils.isTrustedRedirectUrl("https://lındat.example.org/home", config));
        assertFalse(Utils.isTrustedRedirectUrl("https://LİNDAT.example.org/home", config));
        assertTrue(Utils.isTrustedRedirectUrl("https://LINDAT.example.org/home", config));
        assertTrue(Utils.isTrustedRedirectUrl("https://KŮŇ.example.org/home", config));
    }

    private ConfigurationService redirectConfig() {
        ConfigurationService config = mock(ConfigurationService.class);
        when(config.getProperty("dspace.server.url")).thenReturn("http://localhost:8080/server");
        when(config.getArrayProperty("rest.cors.allowed-origins"))
                .thenReturn(new String[] {"http://localhost:4000", "https://lindat.example.org",
                    "https://kůň.example.org"});
        return config;
    }
}
