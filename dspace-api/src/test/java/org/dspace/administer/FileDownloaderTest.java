/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.administer;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockserver.model.HttpRequest.request;
import static org.mockserver.model.HttpResponse.response;

import java.io.IOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpServer;
import org.apache.http.HttpVersion;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpUriRequest;
import org.apache.http.conn.DnsResolver;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClientBuilder;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.message.BasicHeader;
import org.apache.http.message.BasicStatusLine;
import org.apache.http.util.EntityUtils;
import org.dspace.administer.FileDownloader.InternalAddressBlockingDnsResolver;
import org.dspace.administer.FileDownloader.InternalAddressException;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.mockserver.junit.MockServerRule;
import org.mockserver.verify.VerificationTimes;

/**
 * Unit tests for the address checks of {@link FileDownloader}. They need no DSpace kernel.
 */
public class FileDownloaderTest {

    // .invalid never resolves in real DNS, so reaching the mock server under this name proves that the client
    // connected to the address our resolver returned
    private static final String TEST_HOST = "files.example.invalid";
    private static final String[] NO_ALLOWED_HOSTS = {};
    // TEST-NET-1: public for isInternal, but nothing answers there
    private static final String UNREACHABLE_PUBLIC_ADDRESS = "192.0.2.1";
    private static final int SHORT_CONNECT_TIMEOUT_MS = 300;

    @Rule
    public MockServerRule mockServerRule = new MockServerRule(this);

    @Before
    public void setUp() {
        mockServerRule.getClient().when(request()
                .withMethod("GET")
                .withPath("/test")
        ).respond(
                response()
                        .withStatusCode(200)
                        .withBody("test")
        );
    }

    /** Loopback, private, link-local, CGNAT, multicast and unique local addresses are internal. */
    @Test
    public void testInternalAddressesAreBlocked() throws Exception {
        String[] internal = {"127.0.0.1", "0.0.0.0", "0.1.2.3", "10.0.0.1", "172.17.0.2", "192.168.1.1",
            "169.254.169.254", "100.64.0.1", "224.0.0.1", "::1", "::", "fe80::1", "fd00::1", "fc00::1",
            "::ffff:127.0.0.1"};
        for (String address : internal) {
            assertTrue(address, FileDownloader.isInternal(InetAddress.getByName(address)));
        }
    }

    /** An IPv4-mapped address that DNS returns as Inet6Address is judged by its IPv4 part. */
    @Test
    public void testIpv4MappedAddressFromDnsIsBlocked() throws Exception {
        // DNS answers stay Inet6Address, only literals are converted to Inet4Address
        byte[] mapped = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xff, (byte) 0xff, (byte) 172, 18, 0, 3};
        assertTrue(FileDownloader.isInternal(Inet6Address.getByAddress(null, mapped, -1)));
    }

    /** Ordinary public addresses are allowed. */
    @Test
    public void testPublicAddressesAreAllowed() throws Exception {
        String[] external = {"8.8.8.8", "100.128.0.1", "195.113.20.1", "2001:4860:4860::8888"};
        for (String address : external) {
            assertFalse(address, FileDownloader.isInternal(InetAddress.getByName(address)));
        }
    }

    /** 192.0.0.0/24, 198.18.0.0/15 and 240.0.0.0/4 (with broadcast) are internal, their neighbours are not. */
    @Test
    public void testReservedIpv4RangesAreBlocked() throws Exception {
        String[] internal = {"192.0.0.192", "198.18.0.1", "198.19.255.254", "240.0.0.1", "255.255.255.255"};
        for (String address : internal) {
            assertTrue(address, FileDownloader.isInternal(InetAddress.getByName(address)));
        }
        String[] external = {"192.0.1.1", "198.17.255.254", "198.20.0.1", "223.5.5.5"};
        for (String address : external) {
            assertFalse(address, FileDownloader.isInternal(InetAddress.getByName(address)));
        }
    }

    /** IPv4-compatible, IPv4-translated, NAT64 and 6to4 addresses are judged by the IPv4 address they carry. */
    @Test
    public void testIpv6AddressesWithEmbeddedIpv4AreJudgedByTheIpv4Part() throws Exception {
        // IPv4-compatible ::a.b.c.d, NAT64 64:ff9b::/96 and 6to4 2002::/16
        String[] internal = {"::7f00:1", "::a00:1", "::ffff:0:7f00:1", "::ffff:0:a00:1", "64:ff9b::7f00:1",
            "64:ff9b::a9fe:a9fe", "2002:7f00:1::1", "2002:c0a8:101::1"};
        for (String address : internal) {
            assertTrue(address, FileDownloader.isInternal(InetAddress.getByName(address)));
        }
        String[] external = {"::808:808", "::ffff:0:808:808", "64:ff9b::808:808", "2002:808:808::1"};
        for (String address : external) {
            assertFalse(address, FileDownloader.isInternal(InetAddress.getByName(address)));
        }
    }

    /** Teredo addresses hide their IPv4 addresses, so the whole 2001::/32 range is internal. */
    @Test
    public void testTeredoAddressesAreBlocked() throws Exception {
        assertTrue(FileDownloader.isInternal(InetAddress.getByName("2001:0:4136:e378:8000:63bf:3fff:fdd2")));
        assertFalse(FileDownloader.isInternal(InetAddress.getByName("2001:4860:4860::8888")));
    }

    /** One internal address among the answers is enough to refuse the host. */
    @Test
    public void testResolverRefusesHostWithAnyInternalAddress() {
        DnsResolver resolver = new InternalAddressBlockingDnsResolver(host -> addresses("8.8.8.8", "127.0.0.1"),
                NO_ALLOWED_HOSTS);
        assertThrows(InternalAddressException.class, () -> resolver.resolve(TEST_HOST));
    }

    /** Public answers are passed on unchanged. */
    @Test
    public void testResolverReturnsPublicAddresses() throws Exception {
        InetAddress[] publicAddresses = addresses("8.8.8.8", "2001:4860:4860::8888");
        DnsResolver resolver = new InternalAddressBlockingDnsResolver(host -> publicAddresses, NO_ALLOWED_HOSTS);
        assertArrayEquals(publicAddresses, resolver.resolve(TEST_HOST));
    }

    /** Allowlist entries match regardless of case, spaces, IPv6 brackets and a trailing dot. */
    @Test
    public void testAllowedHostsIgnoreCaseBracketsAndTrailingDot() throws Exception {
        InetAddress[] loopback = addresses("127.0.0.1");
        DnsResolver resolver = new InternalAddressBlockingDnsResolver(host -> loopback,
                new String[] {" Files.Example.Invalid. ", "[::1]"});
        for (String host : new String[] {"files.example.invalid", "FILES.example.invalid.", "::1", "[::1]"}) {
            assertArrayEquals(host, loopback, resolver.resolve(host));
        }
        assertThrows(InternalAddressException.class, () -> resolver.resolve("other.example.invalid"));
    }

    /** The client refuses a host that resolves to an internal address and sends nothing. */
    @Test
    public void testClientRefusesHostThatResolvesToInternalAddress() throws Exception {
        DnsResolver resolver = new InternalAddressBlockingDnsResolver(host -> addresses("127.0.0.1"),
                NO_ALLOWED_HOSTS);
        try (CloseableHttpClient client = newClient(HttpClients.custom(), resolver)) {
            assertThrows(InternalAddressException.class, () -> client.execute(new HttpGet(testUrl())));
        }
        mockServerRule.getClient().verify(request().withPath("/test"), VerificationTimes.never());
    }

    /** The client connects to the address the resolver returned, once, and keeps the original Host header. */
    @Test
    public void testClientConnectsToTheAddressTheResolverReturned() throws Exception {
        // if real DNS pointed the name at loopback, reaching the mock server would prove nothing
        Assume.assumeFalse(resolvesToLoopback(TEST_HOST));
        AtomicInteger lookups = new AtomicInteger();
        DnsResolver resolver = new InternalAddressBlockingDnsResolver(host -> {
            lookups.incrementAndGet();
            return addresses("127.0.0.1");
        }, new String[] {TEST_HOST});
        try (CloseableHttpClient client = newClient(HttpClients.custom(), resolver);
             CloseableHttpResponse response = client.execute(new HttpGet(testUrl()))) {
            assertEquals(200, response.getStatusLine().getStatusCode());
            assertEquals("test", EntityUtils.toString(response.getEntity(), StandardCharsets.UTF_8));
        }
        assertEquals(1, lookups.get());
        mockServerRule.getClient().verify(request().withPath("/test")
                .withHeader("Host", TEST_HOST + ":" + mockServerRule.getPort()), VerificationTimes.once());
    }

    /**
     * DNS rebinding: the first answer is public, any later one internal. The client must use the first,
     * checked answer and never look the host up again, so the internal service is not reached.
     */
    @Test
    public void testDnsRebindingCannotRedirectTheConnection() throws Exception {
        AtomicInteger lookups = new AtomicInteger();
        DnsResolver rebinding = host -> addresses(
                lookups.incrementAndGet() == 1 ? UNREACHABLE_PUBLIC_ADDRESS : "127.0.0.1");
        DnsResolver resolver = new InternalAddressBlockingDnsResolver(rebinding, NO_ALLOWED_HOSTS);
        HttpClientBuilder builder = HttpClients.custom()
                .setDefaultRequestConfig(RequestConfig.custom().setConnectTimeout(SHORT_CONNECT_TIMEOUT_MS).build());
        try (CloseableHttpClient client = newClient(builder, resolver)) {
            assertThrows(IOException.class, () -> client.execute(new HttpGet(testUrl())));
        }
        assertEquals(1, lookups.get());
        mockServerRule.getClient().verify(request().withPath("/test"), VerificationTimes.never());
    }

    /**
     * A server may close the connection after a redirect without a body. The next hop must still work, because
     * retries are disabled and a reused dead connection would fail the download.
     */
    @Test
    public void testRequestAfterBodylessRedirectUsesAFreshConnection() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().add("Location", "/test");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/test", exchange -> {
            byte[] body = "test".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        String base = String.format("http://%s:%d", TEST_HOST, server.getAddress().getPort());
        DnsResolver resolver = new InternalAddressBlockingDnsResolver(host -> addresses("127.0.0.1"),
                new String[] {TEST_HOST});
        try (CloseableHttpClient client = newClient(HttpClients.custom(), resolver)) {
            try (CloseableHttpResponse redirect = client.execute(new HttpGet(base + "/redirect"))) {
                assertEquals(302, redirect.getStatusLine().getStatusCode());
            }
            try (CloseableHttpResponse response = client.execute(new HttpGet(base + "/test"))) {
                assertEquals("test", EntityUtils.toString(response.getEntity(), StandardCharsets.UTF_8));
            }
        } finally {
            server.stop(0);
        }
    }

    /** A chain of exactly five redirects is followed to the file. */
    @Test
    public void testFiveRedirectsAreFollowed() throws Exception {
        for (int hop = 0; hop < 5; hop++) {
            redirect("/chain/" + hop, hop < 4 ? "/chain/" + (hop + 1) : "/test");
        }
        try (CloseableHttpClient client = newClient(HttpClients.custom(), allowTestHost());
             CloseableHttpResponse response = FileDownloader.download(client, testUri("/chain/0"))) {
            assertEquals(200, response.getStatusLine().getStatusCode());
            assertEquals("test", EntityUtils.toString(response.getEntity(), StandardCharsets.UTF_8));
        }
    }

    /** A redirect loop stops after five redirects. */
    @Test
    public void testRedirectLoopIsStopped() throws Exception {
        redirect("/loop", "/loop");
        try (CloseableHttpClient client = newClient(HttpClients.custom(), allowTestHost())) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> FileDownloader.download(client, testUri("/loop")));
            assertTrue(e.getMessage(), e.getMessage().startsWith("Too many redirects"));
        }
        mockServerRule.getClient().verify(request().withPath("/loop"), VerificationTimes.exactly(6));
    }

    /** The scheme is checked on every hop, not only for the URL the user gave. */
    @Test
    public void testRedirectToOtherSchemeIsRejected() throws Exception {
        redirect("/to-ftp", "ftp://localhost/x");
        try (CloseableHttpClient client = newClient(HttpClients.custom(), allowTestHost())) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> FileDownloader.download(client, testUri("/to-ftp")));
            assertTrue(e.getMessage(), e.getMessage().startsWith("Only http and https"));
        }
    }

    /** A redirect from https to http is refused before the http URL is requested. */
    @Test
    public void testRedirectFromHttpsToHttpIsRejected() throws Exception {
        CloseableHttpResponse redirect = mock(CloseableHttpResponse.class);
        when(redirect.getStatusLine()).thenReturn(new BasicStatusLine(HttpVersion.HTTP_1_1, 302, "Found"));
        when(redirect.getFirstHeader("Location"))
                .thenReturn(new BasicHeader("Location", testUri("/test").toString()));
        CloseableHttpClient client = mock(CloseableHttpClient.class);
        when(client.execute(any(HttpUriRequest.class))).thenReturn(redirect);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
            () -> FileDownloader.download(client, URI.create("https://" + TEST_HOST + "/start")));
        assertTrue(e.getMessage(), e.getMessage().startsWith("Redirect from https to"));
        mockServerRule.getClient().verify(request().withPath("/test"), VerificationTimes.never());
    }

    private void redirect(String path, String location) {
        mockServerRule.getClient().when(request().withMethod("GET").withPath(path))
                .respond(response().withStatusCode(302).withHeader("Location", location));
    }

    private static DnsResolver allowTestHost() {
        return new InternalAddressBlockingDnsResolver(host -> addresses("127.0.0.1"), new String[] {TEST_HOST});
    }

    private URI testUri(String path) {
        return URI.create(String.format("http://%s:%d%s", TEST_HOST, mockServerRule.getPort(), path));
    }

    // DSpaceHttpClientFactory needs the DSpace kernel, which this test does not start
    private static CloseableHttpClient newClient(HttpClientBuilder builder, DnsResolver resolver) {
        return FileDownloader.buildClient(builder, resolver);
    }

    private String testUrl() {
        return String.format("http://%s:%d/test", TEST_HOST, mockServerRule.getPort());
    }

    private static boolean resolvesToLoopback(String host) {
        try {
            return Arrays.stream(InetAddress.getAllByName(host)).anyMatch(InetAddress::isLoopbackAddress);
        } catch (UnknownHostException e) {
            return false;
        }
    }

    private static InetAddress[] addresses(String... literals) throws UnknownHostException {
        InetAddress[] result = new InetAddress[literals.length];
        for (int i = 0; i < literals.length; i++) {
            result[i] = InetAddress.getByName(literals[i]);
        }
        return result;
    }
}
