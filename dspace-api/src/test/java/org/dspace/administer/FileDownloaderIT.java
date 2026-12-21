/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.administer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockserver.model.HttpRequest.request;
import static org.mockserver.model.HttpResponse.response;

import java.io.InputStream;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.apache.commons.io.IOUtils;
import org.dspace.AbstractIntegrationTestWithDatabase;
import org.dspace.authorize.AuthorizeException;
import org.dspace.builder.CollectionBuilder;
import org.dspace.builder.CommunityBuilder;
import org.dspace.builder.ItemBuilder;
import org.dspace.builder.WorkspaceItemBuilder;
import org.dspace.content.Bitstream;
import org.dspace.content.Collection;
import org.dspace.content.Community;
import org.dspace.content.Item;
import org.dspace.content.WorkspaceItem;
import org.dspace.content.factory.ContentServiceFactory;
import org.dspace.content.service.BitstreamService;
import org.dspace.services.ConfigurationService;
import org.dspace.services.factory.DSpaceServicesFactory;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.mockserver.junit.MockServerRule;
import org.mockserver.model.Delay;

public class FileDownloaderIT extends AbstractIntegrationTestWithDatabase {

    private static final String ALLOWED_INTERNAL_HOSTS = "file-downloader.allowed-internal-hosts";
    private static final String CONNECT_TIMEOUT = "file-downloader.connect-timeout";
    private static final String READ_TIMEOUT = "file-downloader.read-timeout";
    private static final String[] JVM_PROXY_PROPERTIES = {"http.proxyHost", "http.proxyPort", "http.nonProxyHosts"};

    @Rule
    public MockServerRule mockServerRule = new MockServerRule(this);

    private final ConfigurationService configurationService =
            DSpaceServicesFactory.getInstance().getConfigurationService();
    private final BitstreamService bitstreamService = ContentServiceFactory.getInstance().getBitstreamService();

    private Item item;
    private WorkspaceItem workspaceItem;

    //Prepare a community and a collection before the test
    @Before
    @Override
    public void setUp() throws Exception {
        super.setUp();
        // the mock server runs on localhost, which is blocked unless allowed
        configurationService.setProperty(ALLOWED_INTERNAL_HOSTS, "localhost");
        context.setCurrentUser(admin);
        Community community = CommunityBuilder.createCommunity(context).build();
        Collection collection = CollectionBuilder.createCollection(context, community)
                .withSubmitterGroup(eperson)
                .build();
        item = ItemBuilder.createItem(context, collection).withTitle("FileDownloaderIT Item").build();
        context.setCurrentUser(eperson);
        workspaceItem = WorkspaceItemBuilder.createWorkspaceItem(context, collection)
                .withTitle("FileDownloaderIT WorkspaceItem")
                .withSubmitter(eperson)
                .build();

        mockServerRule.getClient().when(request()
                .withMethod("GET")
                .withPath("/test400")
        ).respond(
                response()
                        .withStatusCode(400)
                        .withBody("test")
        );

        mockServerRule.getClient().when(request()
                .withMethod("GET")
                .withPath("/test")
        ).respond(
                response()
                        .withStatusCode(200)
                        .withHeader("Content-Disposition", "attachment; filename=\"test.txt\"")
                        .withBody("test")
        );

        mockServerRule.getClient().when(request()
                .withMethod("GET")
                .withPath("/redirect")
        ).respond(
                response()
                        .withStatusCode(302)
                        .withHeader("Location", "/test")
        );

        mockServerRule.getClient().when(request()
                .withMethod("GET")
                .withPath("/redirect-internal")
        ).respond(
                response()
                        .withStatusCode(302)
                        .withHeader("Location",
                                String.format("http://127.0.0.1:%s/test", mockServerRule.getPort()))
        );

        mockServerRule.getClient().when(request()
                .withMethod("GET")
                .withPath("/redirect-no-location")
        ).respond(
                response()
                        .withStatusCode(302)
                        .withBody("redirect body")
        );

        // a Location header, so following it by mistake would save /test and fail the test
        mockServerRule.getClient().when(request()
                .withMethod("GET")
                .withPath("/multiple-choices")
        ).respond(
                response()
                        .withStatusCode(300)
                        .withHeader("Location", "/test")
                        .withBody("choose one")
        );

        mockServerRule.getClient().when(request()
                .withMethod("GET")
                .withPath("/not-modified")
        ).respond(
                response()
                        .withStatusCode(304)
        );

        mockServerRule.getClient().when(request()
                .withMethod("GET")
                .withPath("/no-content")
        ).respond(
                response()
                        .withStatusCode(204)
        );
    }

    @After
    public void resetAllowedInternalHosts() {
        configurationService.setProperty(ALLOWED_INTERNAL_HOSTS, null);
        configurationService.setProperty(READ_TIMEOUT, null);
    }

    @Test
    public void testNonPositiveTimeoutIsRejected() throws Exception {
        String[] args = new String[] {"file-downloader", "-w", workspaceItem.getID().toString(),
                "-u", String.format("http://localhost:%s/test", mockServerRule.getPort()),
                "-e", eperson.getEmail()};

        configurationService.setProperty(READ_TIMEOUT, 0);
        IllegalArgumentException read = assertThrows(IllegalArgumentException.class, () -> runDSpaceScript(args));
        assertTrue(read.getMessage(), read.getMessage().contains(READ_TIMEOUT));
        assertTrue(read.getMessage(), read.getMessage().contains("0"));

        configurationService.setProperty(READ_TIMEOUT, null);
        configurationService.setProperty(CONNECT_TIMEOUT, -1);
        IllegalArgumentException connect = assertThrows(IllegalArgumentException.class, () -> runDSpaceScript(args));
        assertTrue(connect.getMessage(), connect.getMessage().contains(CONNECT_TIMEOUT));
        assertTrue(connect.getMessage(), connect.getMessage().contains("-1"));
        mockServerRule.getClient().verifyZeroInteractions();
    }

    /** A server that accepts the request and never answers fails the download once the read timeout passes. */
    @Test
    public void testServerThatNeverAnswersTimesOut() throws Exception {
        configurationService.setProperty(READ_TIMEOUT, 500);
        mockServerRule.getClient().when(request().withMethod("GET").withPath("/slow"))
                .respond(response().withStatusCode(200).withBody("late").withDelay(new Delay(TimeUnit.SECONDS, 30)));
        context.setCurrentUser(eperson);
        Item i = workspaceItem.getItem();

        String[] args = new String[] {"file-downloader", "-w", workspaceItem.getID().toString(),
                "-u", String.format("http://localhost:%s/slow", mockServerRule.getPort()),
                "-e", eperson.getEmail()};

        assertThrows(SocketTimeoutException.class, () -> runDSpaceScript(args));
        assertEquals(0, i.getBundles("ORIGINAL").size());
    }

    /** A URL on an internal address is refused by the resolver that the download client connects through. */
    @Test
    public void testInternalUrlIsRejected() throws Exception {
        configurationService.setProperty(ALLOWED_INTERNAL_HOSTS, null);
        context.setCurrentUser(eperson);
        Item i = workspaceItem.getItem();

        String[] args = new String[] {"file-downloader", "-w", workspaceItem.getID().toString(),
                "-u", String.format("http://localhost:%s/test", mockServerRule.getPort()),
                "-e", eperson.getEmail()};

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> runDSpaceScript(args));
        assertTrue(e.getMessage(), e.getMessage().contains("internal address"));
        // the refusal must come from the connection's own resolver, not from a separate pre-check
        assertTrue(String.valueOf(e.getCause()), e.getCause() instanceof FileDownloader.InternalAddressException);
        assertEquals(0, i.getBundles("ORIGINAL").size());
    }

    /** A redirect to an internal address is refused even when the first host is allowed. */
    @Test
    public void testRedirectToInternalAddressIsRejected() throws Exception {
        context.setCurrentUser(eperson);
        Item i = workspaceItem.getItem();

        String[] args = new String[] {"file-downloader", "-w", workspaceItem.getID().toString(),
                "-u", String.format("http://localhost:%s/redirect-internal", mockServerRule.getPort()),
                "-e", eperson.getEmail()};

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> runDSpaceScript(args));
        assertTrue(e.getMessage(), e.getMessage().contains("internal address"));
        assertTrue(String.valueOf(e.getCause()), e.getCause() instanceof FileDownloader.InternalAddressException);
        assertEquals(0, i.getBundles("ORIGINAL").size());
    }

    /** A redirect is followed and the file is taken from its target. */
    @Test
    public void testRedirectIsFollowed() throws Exception {
        context.setCurrentUser(eperson);
        Item i = workspaceItem.getItem();

        String[] args = new String[] {"file-downloader", "-w", workspaceItem.getID().toString(),
                "-u", String.format("http://localhost:%s/redirect", mockServerRule.getPort()),
                "-e", eperson.getEmail()};

        runDSpaceScript(args);

        assertEquals(1, i.getBundles("ORIGINAL").size());
        List<Bitstream> bitstreams = i.getBundles("ORIGINAL").get(0).getBitstreams();
        assertEquals(1, bitstreams.size());
        // name and content come from the redirect target, not from the redirect response
        assertEquals("test.txt", bitstreams.get(0).getName());
        assertEquals("test", content(bitstreams.get(0)));
    }

    /** A redirect without a Location header is an error, not a file. */
    @Test
    public void testRedirectWithoutLocationIsRejected() throws Exception {
        context.setCurrentUser(eperson);
        Item i = workspaceItem.getItem();

        String[] args = new String[] {"file-downloader", "-w", workspaceItem.getID().toString(),
                "-u", String.format("http://localhost:%s/redirect-no-location", mockServerRule.getPort()),
                "-e", eperson.getEmail()};

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> runDSpaceScript(args));
        assertTrue(e.getMessage(), e.getMessage().contains("Location"));
        assertEquals(0, i.getBundles("ORIGINAL").size());
    }

    /** A 3xx status that is not followed (300, 304) is an error, not a file. */
    @Test
    public void testRedirectStatusThatIsNotFollowedIsRejected() throws Exception {
        context.setCurrentUser(eperson);
        Item i = workspaceItem.getItem();

        for (String path : new String[] {"multiple-choices", "not-modified"}) {
            String[] args = new String[] {"file-downloader", "-w", workspaceItem.getID().toString(),
                    "-u", String.format("http://localhost:%s/%s", mockServerRule.getPort(), path),
                    "-e", eperson.getEmail()};

            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> runDSpaceScript(args));
            assertTrue(e.getMessage(), e.getMessage().contains("status code of 30"));
        }
        assertEquals(0, i.getBundles("ORIGINAL").size());
    }

    /** A response without a body (204) is an error, not an empty file. */
    @Test
    public void testResponseWithoutContentIsRejected() throws Exception {
        context.setCurrentUser(eperson);
        Item i = workspaceItem.getItem();

        String[] args = new String[] {"file-downloader", "-w", workspaceItem.getID().toString(),
                "-u", String.format("http://localhost:%s/no-content", mockServerRule.getPort()),
                "-e", eperson.getEmail()};

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> runDSpaceScript(args));
        assertTrue(e.getMessage(), e.getMessage().contains("no content"));
        assertEquals(0, i.getBundles("ORIGINAL").size());
    }

    /** Neither the DSpace proxy configuration nor the JVM proxy properties are used for downloads. */
    @Test
    public void testConfiguredProxyIsNotUsed() throws Exception {
        context.setCurrentUser(eperson);
        Item i = workspaceItem.getItem();
        // a proxy resolves the target itself, so it would skip the address check; nothing listens on this
        // port, so the download fails if either the DSpace proxy or the JVM proxy is used
        String deadProxyPort = String.valueOf(findUnusedPort());
        Map<String, String> previousJvmProperties = new HashMap<>();
        for (String key : JVM_PROXY_PROPERTIES) {
            previousJvmProperties.put(key, System.getProperty(key));
        }
        String previousProxyHost = configurationService.getProperty("http.proxy.host");
        String previousProxyPort = configurationService.getProperty("http.proxy.port");
        String[] previousHostsToIgnore = configurationService.getArrayProperty("http.proxy.hosts-to-ignore");

        String[] args = new String[] {"file-downloader", "-w", workspaceItem.getID().toString(),
                "-u", String.format("http://localhost:%s/test", mockServerRule.getPort()),
                "-e", eperson.getEmail()};
        try {
            configurationService.setProperty("http.proxy.host", "127.0.0.1");
            configurationService.setProperty("http.proxy.port", deadProxyPort);
            configurationService.setProperty("http.proxy.hosts-to-ignore", null);
            System.setProperty("http.proxyHost", "127.0.0.1");
            System.setProperty("http.proxyPort", deadProxyPort);
            // empty, so the JDK does not add its default localhost exclusions
            System.setProperty("http.nonProxyHosts", "");
            runDSpaceScript(args);
        } finally {
            previousJvmProperties.forEach(FileDownloaderIT::restoreSystemProperty);
            configurationService.setProperty("http.proxy.host", previousProxyHost);
            configurationService.setProperty("http.proxy.port", previousProxyPort);
            configurationService.setProperty("http.proxy.hosts-to-ignore", previousHostsToIgnore);
        }

        assertEquals(1, i.getBundles("ORIGINAL").size());
        assertEquals("test", content(i.getBundles("ORIGINAL").get(0).getBitstreams().get(0)));
    }

    //Test that when an error occurs no bitstream is actually added to the item
    @Test()
    public void testDownloadFileError() throws Exception {


        BitstreamService bitstreamService = ContentServiceFactory.getInstance().getBitstreamService();
        int oldBitCount = bitstreamService.countTotal(context);

        int port = mockServerRule.getPort();
        String[] args = new String[]{"file-downloader", "-i", item.getID().toString(),
                "-u", String.format("http://localhost:%s/test400", port), "-e", admin.getEmail()};
        try {
            runDSpaceScript(args);
        } catch (IllegalArgumentException e) {
            assertEquals(0, item.getBundles().size());
            int newBitCount = bitstreamService.countTotal(context);
            assertEquals(oldBitCount, newBitCount);
            return;
        }
        assertEquals("Not expecting to get here", 0, 1);
    }


    //Test that FileDownlaoder actually adds the bitstream to the item
    @Test
    public void testDownloadFile() throws Exception {

          int port = mockServerRule.getPort();
          String[] args = new String[] {"file-downloader", "-i", item.getID().toString(),
                  "-u", String.format("http://localhost:%s/test", port), "-e", admin.getEmail()};
        runDSpaceScript(args);


        assertEquals(1, item.getBundles().size());
        List<Bitstream> bs = item.getBundles().get(0).getBitstreams();
        assertEquals(1, bs.size());
        assertNotNull("Expecting name to be defined", bs.get(0).getName());

    }

    @Test
    public void testDownloadFileForAuthorizedUserWithNoPermissionToAddFile() {
        context.setCurrentUser(eperson);
        int port = mockServerRule.getPort();
        String[] args = new String[] {"file-downloader", "-i", item.getID().toString(),
                "-u", String.format("http://localhost:%s/test", port), "-e", eperson.getEmail()};
        assertThrows(AuthorizeException.class, () -> runDSpaceScript(args));
    }

    @Test
    public void testDownloadFileAsSubmitterWithWorkspaceItem() throws Exception {
        context.setCurrentUser(eperson);
        Item i = workspaceItem.getItem();
        assertEquals("FileDownloaderIT WorkspaceItem", i.getName());
        assertEquals(0, i.getBundles("ORIGINAL").size());
        assertEquals(i.getSubmitter().getID(), eperson.getID());

        int port = mockServerRule.getPort();
        String[] args = new String[] {"file-downloader", "-w", workspaceItem.getID().toString(),
                "-u", String.format("http://localhost:%s/test", port), "-e", eperson.getEmail()};

        runDSpaceScript(args);

        assertEquals(1, i.getBundles("ORIGINAL").size());
        List<Bitstream> bs = i.getBundles("ORIGINAL").get(0).getBitstreams();
        assertEquals(1, bs.size());
    }

    private String content(Bitstream bitstream) throws Exception {
        try (InputStream is = bitstreamService.retrieve(context, bitstream)) {
            return IOUtils.toString(is, StandardCharsets.UTF_8);
        }
    }

    private static int findUnusedPort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static void restoreSystemProperty(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }

}