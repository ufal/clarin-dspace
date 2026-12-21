/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.matomo.model;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import org.dspace.app.statistics.clarin.ClarinMatomoBitstreamEnricher;
import org.dspace.content.Bitstream;
import org.dspace.content.Community;
import org.dspace.content.Item;
import org.dspace.content.service.BitstreamService;
import org.dspace.core.Context;
import org.dspace.service.ClientInfoService;
import org.dspace.services.ConfigurationService;
import org.dspace.usage.UsageEvent;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;

/**
 * Unit test for {@link ClarinMatomoBitstreamEnricher}. It sits in this package to read the request parameters.
 */
@RunWith(MockitoJUnitRunner.class)
public class ClarinMatomoBitstreamEnricherTest {

    private static final String HANDLE = "123456789/1";

    @Mock
    private ConfigurationService configurationService;
    @Mock
    private BitstreamService bitstreamService;
    @Mock
    private ClientInfoService clientInfoService;
    @Mock
    private UsageEvent usageEvent;
    @Mock
    private Context context;
    @Mock
    private Bitstream bitstream;
    @Mock
    private Item item;
    @Mock
    private HttpServletRequest request;

    @InjectMocks
    private ClarinMatomoBitstreamEnricher enricher;

    private MatomoRequestDetails details;

    @Before
    public void setUp() {
        // what the vanilla enrichers put in before this one
        details = new MatomoRequestDetails()
            .addParameter("idsite", "1")
            .addParameter("url", "http://localhost:4000/bitstreams/uuid")
            .addParameter("download", "http://localhost:4000/bitstreams/uuid/download")
            .addParameter("action_name", "Item title");
    }

    @Test
    public void downloadBecomesClarinPageView() throws Exception {
        mockFileOfItem("a b&c#d+e.txt", "/server/api/core/bitstreams/uuid/content");
        when(request.getHeader("User-Agent")).thenReturn("Mozilla/5.0 (X11) #x & co");
        when(request.getHeader("Accept-Language")).thenReturn("cs,en;q=0.5");
        when(request.getHeader("Referer")).thenReturn("https://example.org/?a=1&b=2");

        Map<String, String> parameters = enricher.enrich(usageEvent, details).parameters;

        assertEquals("4", parameters.get("idsite"));
        assertEquals("http://localhost:4000/bitstream/handle/123456789/1/a+b%26c%23d%2Be.txt",
                     decode(parameters.get("url")));
        assertEquals("", parameters.get("download"));
        assertEquals("Bitstream Download / Single File", decode(parameters.get("action_name")));
        assertEquals("Mozilla/5.0 (X11) #x & co", decode(parameters.get("ua")));
        assertEquals("cs,en;q=0.5", decode(parameters.get("lang")));
        // the query can have the access token of a requested copy
        assertEquals("https://example.org/", decode(parameters.get("urlref")));
        assertEquals(HANDLE, decode(parameters.get("dimension3")));
        assertEquals("1", parameters.get("bots"));
    }

    @Test
    public void addressOfTheVisitorIsSentWithToken() throws Exception {
        mockFileOfItem("a.txt", "/server/api/core/bitstreams/uuid/content");
        when(configurationService.getProperty("matomo.async-client.token")).thenReturn("test-token");
        when(clientInfoService.getClientIp(request)).thenReturn("192.0.2.10");

        assertEquals("192.0.2.10", enricher.enrich(usageEvent, details).parameters.get("cip"));
    }

    @Test
    public void onlyValidAddressOfTheVisitorIsSent() throws Exception {
        mockFileOfItem("a.txt", "/server/api/core/bitstreams/uuid/content");
        when(configurationService.getProperty("matomo.async-client.token")).thenReturn("test-token");
        when(clientInfoService.getClientIp(request)).thenReturn("unknown&idsite=2");

        assertEquals("", enricher.enrich(usageEvent, details).parameters.get("cip"));
    }

    @Test
    public void addressOfTheVisitorIsNotSentWithoutToken() throws Exception {
        mockFileOfItem("a.txt", "/server/api/core/bitstreams/uuid/content");

        assertEquals("", enricher.enrich(usageEvent, details).parameters.get("cip"));
    }

    @Test
    public void zipFileGetsZipTitle() throws Exception {
        mockFileOfItem("a.txt", "/server/api/core/items/uuid/allzip");

        Map<String, String> parameters = enricher.enrich(usageEvent, details).parameters;

        assertEquals("Bitstream Download / Zip Archive", decode(parameters.get("action_name")));
    }

    @Test
    public void fileNamedAllzipIsNoZip() throws Exception {
        mockFileOfItem("allzip", "/server/api/core/bitstreams/handle/123456789/1/allzip");

        Map<String, String> parameters = enricher.enrich(usageEvent, details).parameters;

        assertEquals("Bitstream Download / Single File", decode(parameters.get("action_name")));
    }

    @Test
    public void unnamedFileUsesItsUuid() throws Exception {
        UUID uuid = UUID.randomUUID();
        mockFileOfItem(null, "/server/api/core/bitstreams/uuid/content");
        when(bitstream.getID()).thenReturn(uuid);

        Map<String, String> parameters = enricher.enrich(usageEvent, details).parameters;

        assertEquals("http://localhost:4000/bitstream/handle/123456789/1/" + uuid, decode(parameters.get("url")));
    }

    @Test
    public void nothingChangesWithoutSiteId() {
        Map<String, String> before = Map.copyOf(details.parameters);

        assertEquals(before, enricher.enrich(usageEvent, details).parameters);
    }

    @Test
    public void nothingChangesForBitstreamOutsideItem() throws Exception {
        when(configurationService.getProperty("matomo.tracker.bitstream.site_id")).thenReturn("4");
        when(usageEvent.getObject()).thenReturn(bitstream);
        when(usageEvent.getContext()).thenReturn(context);
        when(bitstreamService.getParentObject(context, bitstream)).thenReturn(mock(Community.class));
        Map<String, String> before = Map.copyOf(details.parameters);

        assertEquals(before, enricher.enrich(usageEvent, details).parameters);
    }

    private void mockFileOfItem(String name, String requestUri) throws SQLException {
        when(configurationService.getProperty("matomo.tracker.bitstream.site_id")).thenReturn("4");
        when(configurationService.getProperty("matomo.custom.dimension.handle.id", "1")).thenReturn("3");
        when(configurationService.getProperty("dspace.ui.url")).thenReturn("http://localhost:4000");
        when(usageEvent.getObject()).thenReturn(bitstream);
        when(usageEvent.getContext()).thenReturn(context);
        when(usageEvent.getRequest()).thenReturn(request);
        when(request.getRequestURI()).thenReturn(requestUri);
        when(bitstreamService.getParentObject(context, bitstream)).thenReturn(item);
        when(item.getHandle()).thenReturn(HANDLE);
        when(bitstream.getName()).thenReturn(name);
    }

    /**
     * Matomo reads each bulk request with PHP parse_str, which decodes every value once.
     */
    private static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }
}
