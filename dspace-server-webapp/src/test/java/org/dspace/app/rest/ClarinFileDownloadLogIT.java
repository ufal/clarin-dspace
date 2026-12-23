/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.rest;

import static org.junit.Assert.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.apache.commons.io.IOUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.dspace.app.rest.test.AbstractControllerIntegrationTest;
import org.dspace.builder.BitstreamBuilder;
import org.dspace.builder.CollectionBuilder;
import org.dspace.builder.CommunityBuilder;
import org.dspace.builder.ItemBuilder;
import org.dspace.content.Bitstream;
import org.dspace.content.Collection;
import org.dspace.content.Item;
import org.dspace.services.ConfigurationService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Every file download must leave one line in the download log, also when Matomo is off.
 */
public class ClarinFileDownloadLogIT extends AbstractControllerIntegrationTest {

    private static final String LOGGER = "org.dspace.app.statistics.clarin.ClarinFileDownloadLogger";

    @Autowired
    private ConfigurationService configurationService;

    private final CapturingAppender appender = new CapturingAppender();
    private Item item;
    private Bitstream bitstream;

    @Before
    public void setUpItem() throws Exception {
        context.turnOffAuthorisationSystem();
        parentCommunity = CommunityBuilder.createCommunity(context).build();
        Collection collection = CollectionBuilder.createCollection(context, parentCommunity).build();
        item = ItemBuilder.createItem(context, collection).withTitle("Test item").build();
        try (InputStream is = IOUtils.toInputStream("content", StandardCharsets.UTF_8)) {
            bitstream = BitstreamBuilder.createBitstream(context, item, is).withName("file.txt").build();
        }
        context.restoreAuthSystemState();

        configurationService.setProperty("matomo.enabled", false);
        appender.start();
        ((Logger) LogManager.getLogger(LOGGER)).addAppender(appender);
    }

    @After
    public void removeAppender() {
        ((Logger) LogManager.getLogger(LOGGER)).removeAppender(appender);
        configurationService.setProperty("matomo.enabled", null);
    }

    @Test
    public void anonymousDownloadIsLogged() throws Exception {
        getClient().perform(get(contentUrl())).andExpect(status().isOk());

        assertEquals(List.of("The user name: ANONYMOUS, uuid: null is downloading bitstream name: file.txt, uuid: "
                                 + bitstream.getID() + "."), appender.lines);
    }

    @Test
    public void downloadByHandleOfUserIsLogged() throws Exception {
        getClient(getAuthToken(eperson.getEmail(), password))
            .perform(get(handleUrl()))
            .andExpect(status().isOk());

        assertEquals(List.of("The user name: " + eperson.getFullName() + ", uuid: " + eperson.getID()
                                 + " is downloading bitstream name: file.txt, uuid: " + bitstream.getID() + "."),
                     appender.lines);
    }

    @Test
    public void zipDownloadIsLoggedOnce() throws Exception {
        getClient().perform(get(zipUrl()).param("handleId", item.getHandle())).andExpect(status().isOk());

        assertEquals(List.of("The user name: ANONYMOUS, uuid: null is downloading all bitstreams in a single ZIP file "
                                 + "from the Item titled: Test item, handle: " + item.getHandle() + "."),
                     appender.lines);
    }

    @Test
    public void resumedDownloadIsNotLogged() throws Exception {
        getClient().perform(get(contentUrl()).header("Range", "bytes=1-")).andExpect(status().isPartialContent());
        getClient().perform(get(handleUrl()).header("Range", "bytes=1-")).andExpect(status().isPartialContent());
        getClient().perform(get(zipUrl()).param("handleId", item.getHandle()).header("Range", "bytes=1-"))
                   .andExpect(status().isOk());

        assertEquals(List.of(), appender.lines);
    }

    @Test
    public void headRequestOfZipIsNotLogged() throws Exception {
        getClient().perform(head(zipUrl()).param("handleId", item.getHandle())).andExpect(status().isOk());

        assertEquals(List.of(), appender.lines);
    }

    private String contentUrl() {
        return "/api/core/bitstreams/" + bitstream.getID() + "/content";
    }

    private String handleUrl() {
        return "/api/core/bitstreams/handle/" + item.getHandle() + "/file.txt";
    }

    private String zipUrl() {
        return "/api/core/items/" + item.getID() + "/allzip";
    }

    private static class CapturingAppender extends AbstractAppender {

        private final List<String> lines = new ArrayList<>();

        CapturingAppender() {
            super("ClarinFileDownloadLogIT", null, null, true, Property.EMPTY_ARRAY);
        }

        @Override
        public void append(LogEvent event) {
            lines.add(event.getMessage().getFormattedMessage());
        }
    }
}
