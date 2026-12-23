/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.rest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.io.IOUtils;
import org.dspace.app.rest.test.AbstractControllerIntegrationTest;
import org.dspace.builder.BitstreamBuilder;
import org.dspace.builder.CollectionBuilder;
import org.dspace.builder.CommunityBuilder;
import org.dspace.builder.ItemBuilder;
import org.dspace.content.Bitstream;
import org.dspace.content.Collection;
import org.dspace.content.Item;
import org.dspace.matomo.MatomoSyncEventHandler;
import org.dspace.matomo.client.MatomoAbstractClient;
import org.dspace.matomo.client.MatomoRequestBuilder;
import org.dspace.matomo.client.MatomoResponseReader;
import org.dspace.services.ConfigurationService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * A file download must reach Matomo as one hit in the CLARIN 7.x format when
 * {@code matomo.tracker.bitstream.site_id} is set, and as the vanilla hit when it is not.
 */
public class ClarinMatomoBitstreamDownloadIT extends AbstractControllerIntegrationTest {

    private static final String SITE_ID_PROPERTY = "matomo.tracker.bitstream.site_id";
    private static final String TOKEN_PROPERTY = "matomo.auth.token";

    @Autowired
    private MatomoSyncEventHandler matomoSyncEventHandler;
    @Autowired
    private ConfigurationService configurationService;

    private final CapturingMatomoClient matomoClient = new CapturingMatomoClient();
    private Object originalMatomoClient;
    private Object originalMatomoEnabled;
    private Item item;
    private Bitstream bitstream;

    @Before
    public void setUpItem() throws Exception {
        context.turnOffAuthorisationSystem();
        parentCommunity = CommunityBuilder.createCommunity(context).build();
        Collection collection = CollectionBuilder.createCollection(context, parentCommunity).build();
        item = ItemBuilder.createItem(context, collection).withTitle("Test item").build();
        bitstream = createBitstream("my file.txt");
        context.restoreAuthSystemState();

        originalMatomoClient = ReflectionTestUtils.getField(matomoSyncEventHandler, "matomoClient");
        ReflectionTestUtils.setField(matomoSyncEventHandler, "matomoClient", matomoClient);
        originalMatomoEnabled = configurationService.getPropertyValue("matomo.enabled");
        configurationService.setProperty("matomo.enabled", true);
    }

    @After
    public void restoreMatomoClient() {
        ReflectionTestUtils.setField(matomoSyncEventHandler, "matomoClient", originalMatomoClient);
        configurationService.setProperty(SITE_ID_PROPERTY, null);
        configurationService.setProperty(TOKEN_PROPERTY, null);
        configurationService.setProperty("matomo.enabled", originalMatomoEnabled);
    }

    @Test
    public void contentDownloadSendsClarinHit() throws Exception {
        configurationService.setProperty(SITE_ID_PROPERTY, "4");
        configurationService.setProperty(TOKEN_PROPERTY, "test-token");

        getClient().perform(get("/api/core/bitstreams/" + bitstream.getID() + "/content"))
                   .andExpect(status().isOk());

        assertEquals(1, matomoClient.hits.size());
        Map<String, String> hit = matomoClient.hits.get(0);
        assertEquals("4", hit.get("idsite"));
        assertEquals("127.0.0.1", hit.get("cip"));
        assertEquals(fileUrl("my+file.txt"), hit.get("url"));
        assertFalse(hit.containsKey("download"));
        assertEquals("Bitstream Download / Single File", hit.get("action_name"));
        assertEquals(item.getHandle(), hit.get("dimension1"));
        assertEquals("1", hit.get("bots"));
    }

    @Test
    public void contentDownloadSendsClarinHitWithDefaultSettings() throws Exception {
        getClient().perform(get("/api/core/bitstreams/" + bitstream.getID() + "/content"))
                   .andExpect(status().isOk());

        assertEquals(1, matomoClient.hits.size());
        assertEquals(configurationService.getProperty("matomo.request.siteid"), matomoClient.hits.get(0).get("idsite"));
        assertEquals(fileUrl("my+file.txt"), matomoClient.hits.get(0).get("url"));
    }

    @Test
    public void contentDownloadKeepsVanillaHitWithoutSiteId() throws Exception {
        configurationService.setProperty(SITE_ID_PROPERTY, "");

        getClient().perform(get("/api/core/bitstreams/" + bitstream.getID() + "/content"))
                   .andExpect(status().isOk());

        assertEquals(1, matomoClient.hits.size());
        Map<String, String> hit = matomoClient.hits.get(0);
        String bitstreamUrl = configurationService.getProperty("dspace.ui.url") + "/bitstreams/" + bitstream.getID();
        assertEquals(configurationService.getProperty("matomo.request.siteid"), hit.get("idsite"));
        assertEquals(bitstreamUrl, hit.get("url"));
        assertEquals(bitstreamUrl + "/download", hit.get("download"));
        assertFalse(hit.containsKey("dimension1"));
    }

    @Test
    public void resumedDownloadByHandleIsCountedOnce() throws Exception {
        String url = "/api/core/bitstreams/handle/" + item.getHandle() + "/my file.txt";

        getClient().perform(get(url)).andExpect(status().isOk());
        getClient().perform(get(url).header("Range", "bytes=10-")).andExpect(status().isPartialContent());

        assertEquals(1, matomoClient.hits.size());
    }

    @Test
    public void zipDownloadSendsOneHitPerFile() throws Exception {
        configurationService.setProperty(SITE_ID_PROPERTY, "4");
        context.turnOffAuthorisationSystem();
        createBitstream("second.txt");
        context.restoreAuthSystemState();

        getClient().perform(get("/api/core/items/" + item.getID() + "/allzip").param("handleId", item.getHandle()))
                   .andExpect(status().isOk());

        assertEquals(2, matomoClient.hits.size());
        assertEquals(fileUrl("my+file.txt"), matomoClient.hits.get(0).get("url"));
        assertEquals(fileUrl("second.txt"), matomoClient.hits.get(1).get("url"));
        assertEquals("Bitstream Download / Zip Archive", matomoClient.hits.get(0).get("action_name"));
    }

    @Test
    public void resumedZipDownloadIsNotCountedAgain() throws Exception {
        getClient().perform(get("/api/core/items/" + item.getID() + "/allzip").param("handleId", item.getHandle())
                                .header("Range", "bytes=10-"))
                   .andExpect(status().isOk());

        assertEquals(0, matomoClient.hits.size());
    }

    @Test
    public void headRequestOfZipIsNotCounted() throws Exception {
        getClient().perform(head("/api/core/items/" + item.getID() + "/allzip").param("handleId", item.getHandle()))
                   .andExpect(status().isOk());

        assertEquals(0, matomoClient.hits.size());
    }

    private Bitstream createBitstream(String name) throws Exception {
        try (InputStream is = IOUtils.toInputStream("content of " + name, StandardCharsets.UTF_8)) {
            return BitstreamBuilder.createBitstream(context, item, is).withName(name).build();
        }
    }

    private String fileUrl(String encodedName) {
        return configurationService.getProperty("dspace.ui.url") + "/bitstream/handle/" + item.getHandle() + "/"
            + encodedName;
    }

    /**
     * Keeps every hit instead of sending it, decoded the way Matomo reads a bulk request (PHP parse_str).
     */
    private static class CapturingMatomoClient extends MatomoAbstractClient<Void, Void, Void> {

        private final List<Map<String, String>> hits = new ArrayList<>();

        CapturingMatomoClient() {
            super("http://matomo.test/matomo.php", null, new MatomoRequestBuilder(), new MatomoResponseReader(),
                  null);
        }

        @Override
        protected void executeRequest(String requestBody, String cookies, BiConsumer<Void, String> consumer) {
            try {
                for (JsonNode request : new ObjectMapper().readTree(requestBody).get("requests")) {
                    Map<String, String> hit = new HashMap<>();
                    for (String pair : request.asText().substring(1).split("&")) {
                        String[] keyValue = pair.split("=", 2);
                        hit.put(keyValue[0], URLDecoder.decode(keyValue[1], StandardCharsets.UTF_8));
                    }
                    hits.add(hit);
                }
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        protected Void createRequest(String requestBody, String cookies) {
            return null;
        }

        @Override
        protected int getStatusCode(Void response) {
            return 200;
        }

        @Override
        protected String getResponseContent(Void response) {
            return "";
        }
    }
}
