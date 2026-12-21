/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.matomo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import java.util.HashMap;
import java.util.Map;

import org.dspace.AbstractDSpaceTest;
import org.dspace.services.ConfigurationService;
import org.dspace.services.factory.DSpaceServicesFactory;
import org.junit.After;
import org.junit.Test;

/**
 * The Matomo settings of a CLARIN 7.x {@code local.cfg} must reach the keys the Matomo integration of DSpace reads.
 */
public class ClarinMatomoConfigurationTest extends AbstractDSpaceTest {

    private final ConfigurationService configurationService =
        DSpaceServicesFactory.getInstance().getConfigurationService();
    private final Map<String, Object> originalValues = new HashMap<>();

    @After
    public void restoreConfiguration() {
        originalValues.forEach(configurationService::setProperty);
    }

    @Test
    public void trackEnabledTurnsMatomoOff() {
        set("matomo.track.enabled", "false");

        assertFalse(configurationService.getBooleanProperty("matomo.enabled", true));
    }

    @Test
    public void downloadsGoToTheTrackerHost() {
        set("matomo.tracker.host.url", "https://matomo.example.org/piwik.php");

        assertEquals("https://matomo.example.org/piwik.php",
                     configurationService.getProperty("matomo.async-client.baseurl"));
    }

    @Test
    public void downloadsUseTheAuthToken() {
        set("matomo.auth.token", "test-token");

        assertEquals("test-token", configurationService.getProperty("matomo.async-client.token"));
    }

    private void set(String key, String value) {
        originalValues.put(key, configurationService.getPropertyValue(key));
        configurationService.setProperty(key, value);
    }
}
