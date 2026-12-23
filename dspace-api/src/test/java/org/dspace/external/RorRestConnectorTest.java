/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.external;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.io.IOException;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.SocketPolicy;
import org.dspace.content.authority.Choices;
import org.junit.Test;

/**
 * An outage of ROR must not reach the code that saves an item.
 */
public class RorRestConnectorTest {

    private static final String ROR_ID = "024d6js02";

    @Test
    public void refusedConnectionGivesNoMatch() throws IOException {
        String closedServer;
        try (MockWebServer server = new MockWebServer()) {
            closedServer = server.url("/v2/organizations").toString();
        }
        RorRestConnector connector = connectorFor(closedServer);

        assertFailed(connector.getBestMatch("Charles University", "en"));
        assertFailed(connector.getMatches("Charles University", 0, 20, "en"));
        assertNull(connector.getChoice(ROR_ID, "en"));
        assertEquals(ROR_ID, connector.getLabel(ROR_ID, "en"));
    }

    @Test(timeout = 30000)
    public void silentServerGivesNoMatch() throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE));

            assertFailed(connectorFor(server.url("/v2/organizations").toString())
                    .getBestMatch("Charles University", "en"));
        }
    }

    private RorRestConnector connectorFor(String url) {
        RorRestConnector connector = new RorRestConnector();
        connector.setApiUrl(url);
        return connector;
    }

    private void assertFailed(Choices choices) {
        assertEquals(0, choices.values.length);
        assertEquals(Choices.CF_FAILED, choices.confidence);
    }
}
