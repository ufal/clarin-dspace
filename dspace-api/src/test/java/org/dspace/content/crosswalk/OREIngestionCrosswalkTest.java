/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.content.crosswalk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.InetAddress;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.SocketPolicy;
import org.apache.http.config.Registry;
import org.apache.http.config.RegistryBuilder;
import org.apache.http.conn.socket.ConnectionSocketFactory;
import org.apache.http.conn.socket.PlainConnectionSocketFactory;
import org.apache.http.impl.client.HttpClientBuilder;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.impl.conn.PoolingHttpClientConnectionManager;
import org.dspace.app.client.DSpaceHttpClientFactory;
import org.dspace.content.Bitstream;
import org.dspace.content.Bundle;
import org.dspace.content.Item;
import org.dspace.content.factory.ContentServiceFactory;
import org.dspace.content.service.BitstreamFormatService;
import org.dspace.content.service.BitstreamService;
import org.dspace.content.service.BundleService;
import org.dspace.content.service.ItemService;
import org.dspace.core.Constants;
import org.dspace.core.Context;
import org.dspace.harvest.ore.OreEgressPolicy;
import org.dspace.harvest.ore.OreResourceRejectedException;
import org.dspace.harvest.ore.RejectionReason;
import org.dspace.services.ConfigurationService;
import org.dspace.services.factory.DSpaceServicesFactory;
import org.jdom2.Element;
import org.jdom2.input.SAXBuilder;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.mockito.stubbing.Answer;

/**
 * Unit tests for the file handling of {@link OREIngestionCrosswalk}: the DSpace services are mocks, the files are
 * fetched for real from a {@link MockWebServer}, so the tests need neither a kernel nor a database.
 */
public class OREIngestionCrosswalkTest {

    private static final String PREFIX = "oai.harvester.ore.file.";

    private final Map<String, Object> config = new HashMap<>();

    private final Context context = mock(Context.class);
    private final Item item = mock(Item.class);
    private final BitstreamService bitstreamService = mock(BitstreamService.class);
    private final ItemService itemService = mock(ItemService.class);

    private MockWebServer server;
    private MockedStatic<ContentServiceFactory> contentServiceFactory;
    private MockedStatic<DSpaceServicesFactory> servicesFactory;
    private MockedStatic<DSpaceHttpClientFactory> httpClientFactory;
    private OREIngestionCrosswalk crosswalk;

    @Before
    public void setUp() throws Exception {
        config.put(PREFIX + "allowedUrlPrefix", new String[] {"127.0.0.1"});
        config.put(PREFIX + "allowedInternalHosts", new String[] {"127.0.0.1"});
        server = new MockWebServer();
        server.start(InetAddress.getByName("127.0.0.1"), 0);

        ContentServiceFactory contentServices = mock(ContentServiceFactory.class);
        BundleService bundleService = mock(BundleService.class);
        when(contentServices.getBitstreamService()).thenReturn(bitstreamService);
        when(contentServices.getBitstreamFormatService()).thenReturn(mock(BitstreamFormatService.class));
        when(contentServices.getBundleService()).thenReturn(bundleService);
        when(contentServices.getItemService()).thenReturn(itemService);
        when(itemService.getBundles(any(Item.class), anyString())).thenReturn(Collections.emptyList());
        when(bundleService.create(any(), any(), anyString())).thenReturn(mock(Bundle.class));
        when(item.getType()).thenReturn(Constants.ITEM);

        DSpaceServicesFactory services = mock(DSpaceServicesFactory.class);
        when(services.getConfigurationService()).thenReturn(configuration());

        contentServiceFactory = mockStatic(ContentServiceFactory.class);
        contentServiceFactory.when(ContentServiceFactory::getInstance).thenReturn(contentServices);
        servicesFactory = mockStatic(DSpaceServicesFactory.class);
        servicesFactory.when(DSpaceServicesFactory::getInstance).thenReturn(services);
        httpClientFactory = mockStatic(DSpaceHttpClientFactory.class);
        httpClientFactory.when(DSpaceHttpClientFactory::getInstance).thenReturn(new PlaintextClientFactory());

        crosswalk = new OREIngestionCrosswalk();
    }

    @After
    public void tearDown() throws IOException {
        httpClientFactory.close();
        servicesFactory.close();
        contentServiceFactory.close();
        server.shutdown();
    }

    @Test
    public void storesAnAllowedFile() throws Exception {
        server.enqueue(new MockResponse().setBody("file"));
        when(bitstreamService.create(any(), any(), any())).thenAnswer(storedLikeTheBitstore());
        ingest(fileUrl("/bitstreams/1"));
        assertEquals(1, server.getRequestCount());
    }

    @Test
    public void aLocalStorageFailureIsNotTakenForADownloadFailure() throws Exception {
        // the skip path is for files the remote side would not deliver; a full disk or a failing S3 upload
        // has to stop the harvest and reach the administrator, as it did before
        server.enqueue(new MockResponse().setBody("file"));
        when(bitstreamService.create(any(), any(), any())).thenAnswer(invocation -> {
            ((InputStream) invocation.getArgument(2)).readAllBytes();
            throw new IOException(new IOException("No space left on device"));
        });
        IOException failure = assertThrows(IOException.class, () -> ingest(fileUrl("/bitstreams/1")));
        assertEquals("No space left on device", failure.getCause().getMessage());
    }

    @Test
    public void aBrokenDownloadDropsTheRecordForNow() throws Exception {
        server.enqueue(new MockResponse().setBody("x".repeat(65536))
                                         .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY));
        when(bitstreamService.create(any(), any(), any())).thenAnswer(storedLikeTheBitstore());
        OreResourceRejectedException rejected =
            assertThrows(OreResourceRejectedException.class, () -> ingest(fileUrl("/bitstreams/1")));
        assertEquals(RejectionReason.FETCH_FAILED_TEMPORARILY, rejected.getReason());
    }

    @Test
    public void ingestsAnEntryWithoutAnAlternateLinkOrAnRdfType() throws Exception {
        // both are optional in a harvested document, so neither may be dereferenced blindly
        server.enqueue(new MockResponse().setBody("file"));
        when(bitstreamService.create(any(), any(), any())).thenAnswer(storedLikeTheBitstore());
        String href = fileUrl("/bitstreams/1");
        String xml = "<atom:entry xmlns:atom=\"http://www.w3.org/2005/Atom\""
            + " xmlns:oreatom=\"http://www.openarchives.org/ore/atom/\""
            + " xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">"
            + "<atom:link rel=\"http://www.openarchives.org/ore/terms/aggregates\" href=\"" + href + "\""
            + " title=\"file\" type=\"application/pdf\"/>"
            + "<oreatom:triples><rdf:Description rdf:about=\"" + href + "\"/></oreatom:triples>"
            + "</atom:entry>";
        crosswalk.setOreEgressPolicy(OreEgressPolicy.strictest(configuration()));
        crosswalk.ingest(context, item, new SAXBuilder().build(new StringReader(xml)).getRootElement(), true);
        assertEquals(1, server.getRequestCount());
    }

    @Test
    public void anOversizedDownloadDropsTheRecord() throws Exception {
        config.put(PREFIX + "maxBytes", 16L);
        server.enqueue(new MockResponse().setChunkedBody("x".repeat(4096), 512));
        when(bitstreamService.create(any(), any(), any())).thenAnswer(storedLikeTheBitstore());
        OreResourceRejectedException rejected =
            assertThrows(OreResourceRejectedException.class, () -> ingest(fileUrl("/bitstreams/1")));
        assertEquals(RejectionReason.RESPONSE_TOO_LARGE, rejected.getReason());
    }

    @Test
    public void refusesAnInternalAddressWithoutContactingIt() throws Exception {
        config.remove(PREFIX + "allowedInternalHosts");
        OreResourceRejectedException rejected =
            assertThrows(OreResourceRejectedException.class, () -> ingest(fileUrl("/bitstreams/1")));
        assertEquals(RejectionReason.ADDRESS_BLOCKED, rejected.getReason());
        assertEquals(0, server.getRequestCount());
    }

    @Test
    public void refusesARecordWithALocalFileBeforeStoringAnyOfItsFiles() throws Exception {
        // a file stored before the rejection would stay in the assetstore after the rollback, with no row
        // pointing at it
        OreResourceRejectedException rejected = assertThrows(OreResourceRejectedException.class,
            () -> ingest(fileUrl("/bitstreams/1"), "file:///etc/passwd"));
        assertEquals(RejectionReason.SCHEME_NOT_ALLOWED, rejected.getReason());
        verify(bitstreamService, never()).create(any(), any(), any());
        assertEquals(0, server.getRequestCount());
    }

    @Test
    public void skipsARecordWithAnAggregatedResourceWithoutAnHref() throws Exception {
        // a rejection skips this one record; a plain CrosswalkException used to stop the whole harvest
        String xml = "<atom:entry xmlns:atom=\"http://www.w3.org/2005/Atom\">"
            + "<atom:link rel=\"http://www.openarchives.org/ore/terms/aggregates\" title=\"file\"/>"
            + "</atom:entry>";
        crosswalk.setOreEgressPolicy(OreEgressPolicy.strictest(configuration()));
        OreResourceRejectedException rejected = assertThrows(OreResourceRejectedException.class,
            () -> crosswalk.ingest(context, item, new SAXBuilder().build(new StringReader(xml)).getRootElement(),
                                   true));
        assertEquals(RejectionReason.MALFORMED_AUTHORITY, rejected.getReason());
        assertEquals(0, server.getRequestCount());
    }

    @Test
    public void usesOriginalForADSpaceBitstreamWithoutABundleName() throws Exception {
        // a null bundle name made getBundles throw a NullPointerException on the next resource
        server.enqueue(new MockResponse().setBody("file"));
        when(bitstreamService.create(any(), any(), any())).thenAnswer(storedLikeTheBitstore());
        String href = fileUrl("/bitstreams/1");
        String xml = "<atom:entry xmlns:atom=\"http://www.w3.org/2005/Atom\""
            + " xmlns:oreatom=\"http://www.openarchives.org/ore/atom/\""
            + " xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">"
            + "<atom:link rel=\"http://www.openarchives.org/ore/terms/aggregates\" href=\"" + href + "\""
            + " title=\"file\" type=\"application/pdf\"/>"
            + "<oreatom:triples><rdf:Description rdf:about=\"" + href + "\">"
            + "<rdf:type rdf:resource=\"http://www.dspace.org/objectModel/DSpaceBitstream\"/>"
            + "</rdf:Description></oreatom:triples></atom:entry>";
        crosswalk.setOreEgressPolicy(OreEgressPolicy.strictest(configuration()));
        crosswalk.ingest(context, item, new SAXBuilder().build(new StringReader(xml)).getRootElement(), true);
        verify(itemService).getBundles(item, "ORIGINAL");
    }

    private void ingest(String... hrefs) throws Exception {
        crosswalk.setOreEgressPolicy(OreEgressPolicy.strictest(configuration()));
        crosswalk.ingest(context, item, entry(hrefs), true);
    }

    private String fileUrl(String path) {
        return "http://127.0.0.1:" + server.getPort() + path;
    }

    private Element entry(String... hrefs) throws Exception {
        StringBuilder xml = new StringBuilder("<atom:entry xmlns:atom=\"http://www.w3.org/2005/Atom\">")
            .append("<atom:link rel=\"alternate\" href=\"").append(fileUrl("/handle/1/2")).append("\"/>");
        for (String href : hrefs) {
            xml.append("<atom:link rel=\"http://www.openarchives.org/ore/terms/aggregates\" href=\"")
               .append(href).append("\" title=\"file\" type=\"application/pdf\"/>");
        }
        xml.append("</atom:entry>");
        return new SAXBuilder().build(new StringReader(xml.toString())).getRootElement();
    }

    /**
     * Reads the stream to the end and wraps whatever goes wrong in a plain IOException, as DSBitStoreService and
     * S3BitStoreService do.
     */
    private static Answer<Bitstream> storedLikeTheBitstore() {
        return invocation -> {
            try (InputStream in = invocation.getArgument(2)) {
                in.readAllBytes();
            } catch (Exception e) {
                throw new IOException(e);
            }
            return mock(Bitstream.class);
        };
    }

    private ConfigurationService configuration() {
        return mock(ConfigurationService.class, invocation -> {
            Object[] arguments = invocation.getArguments();
            if (arguments.length == 0) {
                return null;
            }
            Object value = config.get(arguments[0]);
            if (value != null) {
                return value;
            }
            return arguments.length > 1 ? arguments[1] : null;
        });
    }

    private static class PlaintextClientFactory extends DSpaceHttpClientFactory {

        @Override
        public HttpClientBuilder builder(boolean setProxy) {
            Registry<ConnectionSocketFactory> plaintext = RegistryBuilder.<ConnectionSocketFactory>create()
                .register("http", PlainConnectionSocketFactory.getSocketFactory())
                .build();
            return HttpClients.custom().setConnectionManager(new PoolingHttpClientConnectionManager(plaintext));
        }
    }
}
