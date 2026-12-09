/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.harvest.ore;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.apache.http.HttpHost;
import org.apache.http.config.Registry;
import org.apache.http.config.RegistryBuilder;
import org.apache.http.conn.DnsResolver;
import org.apache.http.conn.socket.ConnectionSocketFactory;
import org.apache.http.conn.socket.PlainConnectionSocketFactory;
import org.apache.http.impl.client.HttpClientBuilder;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.impl.conn.PoolingHttpClientConnectionManager;
import org.apache.http.protocol.HttpContext;
import org.dspace.app.client.DSpaceHttpClientFactory;
import org.dspace.services.ConfigurationService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;

/**
 * Unit tests for {@link SafeResourceFetcher}, driven against a {@link MockWebServer}.
 */
public class SafeResourceFetcherTest {

    private static final String PREFIX = "oai.harvester.ore.file.";

    private final SafeResourceFetcher fetcher = new SafeResourceFetcher();

    private final Map<String, Object> config = new HashMap<>();

    private MockWebServer server;

    private MockedStatic<DSpaceHttpClientFactory> httpClientFactory;

    @Before
    public void setUp() throws IOException {
        // the host confinement is always on, so the test hosts have to be allowed explicitly for the address
        // and redirect checks to be what the tests actually exercise
        config.put(PREFIX + "allowedUrlPrefix", new String[] {"127.0.0.1", "169.254.169.254"});
        // MockWebServer answers on 127.0.0.1, which the predicate blocks, so the tests exempt it explicitly
        config.put(PREFIX + "allowedInternalHosts", new String[] {"127.0.0.1"});
        server = new MockWebServer();
        server.start(InetAddress.getByName("127.0.0.1"), 0);
        httpClientFactory = mockStatic(DSpaceHttpClientFactory.class);
        httpClientFactory.when(() -> DSpaceHttpClientFactory.getInstance()).thenReturn(new PlaintextClientFactory());
    }

    @After
    public void tearDown() throws IOException {
        httpClientFactory.close();
        server.shutdown();
    }

    @Test
    public void returnsTheBodyOfAnAllowedUrl() throws Exception {
        server.enqueue(new MockResponse().setBody("aggregated bitstream"));
        try (InputStream body = fetcher.fetch(url("/bitstreams/1"), policy())) {
            assertEquals("aggregated bitstream", new String(body.readAllBytes(), UTF_8));
        }
        RecordedRequest request = server.takeRequest();
        assertEquals("/bitstreams/1", request.getPath());
    }

    @Test
    public void rejectsTheServerAddressWhenItIsNotExempted() {
        config.remove(PREFIX + "allowedInternalHosts");
        OreResourceRejectedException rejected =
            assertThrows(OreResourceRejectedException.class, () -> fetcher.fetch(url("/bitstreams/1"), policy()));
        assertEquals(RejectionReason.ADDRESS_BLOCKED, rejected.getReason());
        assertEquals(0, server.getRequestCount());
    }

    @Test
    public void rejectsARedirectToTheMetadataService() {
        String metadata = "http://169.254.169.254/latest/meta-data/iam/security-credentials/";
        server.enqueue(new MockResponse().setResponseCode(302).addHeader("Location", metadata));
        OreResourceRejectedException rejected =
            assertThrows(OreResourceRejectedException.class, () -> fetcher.fetch(url("/ore"), policy()));
        assertEquals(RejectionReason.ADDRESS_BLOCKED, rejected.getReason());
        assertEquals(metadata, rejected.getUrl());
        // the hop is judged before it is fetched, so nothing was ever sent to the metadata service
        assertEquals(1, server.getRequestCount());
    }

    @Test
    public void rejectsARedirectChainOverTheCap() {
        config.put(PREFIX + "maxRedirects", 2);
        for (int hop = 0; hop < 3; hop++) {
            server.enqueue(new MockResponse().setResponseCode(302).addHeader("Location", "/hop" + hop));
        }
        OreResourceRejectedException rejected =
            assertThrows(OreResourceRejectedException.class, () -> fetcher.fetch(url("/ore"), policy()));
        assertEquals(RejectionReason.TOO_MANY_REDIRECTS, rejected.getReason());
        assertEquals(3, server.getRequestCount());
    }

    @Test
    public void refusesAnHttpsToHttpDowngrade() {
        String downgraded = "http://127.0.0.1:" + server.getPort() + "/plain";
        server.enqueue(new MockResponse().setResponseCode(301).addHeader("Location", downgraded));
        URI secure = URI.create("https://127.0.0.1:" + server.getPort() + "/secure");
        OreResourceRejectedException rejected =
            assertThrows(OreResourceRejectedException.class, () -> fetcher.fetch(secure, policy()));
        assertEquals(RejectionReason.REDIRECT_DOWNGRADE, rejected.getReason());
        assertEquals(downgraded, rejected.getUrl());
        assertEquals(1, server.getRequestCount());
    }

    @Test
    public void rejectsADeclaredLengthOverTheCap() {
        config.put(PREFIX + "maxBytes", 16L);
        server.enqueue(new MockResponse().setBody(body(4096)));
        OreResourceRejectedException rejected =
            assertThrows(OreResourceRejectedException.class, () -> fetcher.fetch(url("/big"), policy()));
        assertEquals(RejectionReason.RESPONSE_TOO_LARGE, rejected.getReason());
    }

    @Test
    public void rejectsABodyThatOutgrowsTheCapWhileStreaming() throws Exception {
        config.put(PREFIX + "maxBytes", 16L);
        server.enqueue(new MockResponse().setChunkedBody(body(4096), 512));
        try (InputStream body = fetcher.fetch(url("/big"), policy())) {
            assertThrows(SafeResourceFetcher.ResponseTooLargeException.class, () -> body.readAllBytes());
        }
    }

    @Test
    public void rejectsABodyThatLiesAboutItsLength() throws Exception {
        config.put(PREFIX + "maxBytes", 16L);
        // chunked framing wins over the header, so the declared length never gets the chance to be trusted
        server.enqueue(new MockResponse().setChunkedBody(body(4096), 512).setHeader("Content-Length", "4"));
        try (InputStream body = fetcher.fetch(url("/liar"), policy())) {
            assertThrows(SafeResourceFetcher.ResponseTooLargeException.class, () -> body.readAllBytes());
        }
    }

    @Test
    public void neverReturnsABytePastTheCap() throws Exception {
        config.put(PREFIX + "maxBytes", 16L);
        server.enqueue(new MockResponse().setChunkedBody(body(4096), 512));
        try (InputStream body = fetcher.fetch(url("/big"), policy())) {
            // the bitstore copies through a buffer far larger than the cap
            byte[] buffer = new byte[8192];
            int returned = 0;
            try {
                int read;
                while ((read = body.read(buffer, 0, buffer.length)) >= 0) {
                    returned += read;
                }
                fail("a body over the cap must be refused");
            } catch (SafeResourceFetcher.ResponseTooLargeException expected) {
                assertTrue("returned " + returned + " bytes past a cap of 16", returned <= 16);
            }
        }
    }

    @Test
    public void acceptsABodyOfExactlyTheCap() throws Exception {
        config.put(PREFIX + "maxBytes", 16L);
        server.enqueue(new MockResponse().setChunkedBody(body(16), 8));
        try (InputStream body = fetcher.fetch(url("/exact"), policy())) {
            assertEquals(16, body.readAllBytes().length);
        }
    }

    @Test
    public void countsSkippedBytesAgainstTheCap() throws Exception {
        config.put(PREFIX + "maxBytes", 16L);
        server.enqueue(new MockResponse().setChunkedBody(body(4096), 512));
        try (InputStream body = fetcher.fetch(url("/big"), policy())) {
            assertThrows(SafeResourceFetcher.ResponseTooLargeException.class, () -> body.skip(4096));
        }
    }

    @Test
    public void tellsAServerThatMayRecoverFromAMissingFile() {
        // the harvester keeps a temporarily failed record for the next run, but moves on past a permanent one
        server.enqueue(new MockResponse().setResponseCode(503));
        server.enqueue(new MockResponse().setResponseCode(429));
        server.enqueue(new MockResponse().setResponseCode(404));
        assertEquals(RejectionReason.FETCH_FAILED_TEMPORARILY, rejectionOf(url("/busy")));
        assertEquals(RejectionReason.FETCH_FAILED_TEMPORARILY, rejectionOf(url("/throttled")));
        assertEquals(RejectionReason.FETCH_FAILED, rejectionOf(url("/missing")));
        assertTrue(RejectionReason.HOST_UNRESOLVABLE.isTemporary());
        assertFalse(RejectionReason.ADDRESS_BLOCKED.isTemporary());
    }

    @Test
    public void closingAnOversizedBodyDoesNotReadTheRestOfIt() throws Exception {
        config.put(PREFIX + "maxBytes", 16L);
        ExecutorService closer = Executors.newSingleThreadExecutor();
        try (EndlessChunkedServer endless = new EndlessChunkedServer()) {
            InputStream body = fetcher.fetch(URI.create("http://127.0.0.1:" + endless.getPort() + "/endless"),
                                             policy());
            assertThrows(SafeResourceFetcher.ResponseTooLargeException.class, () -> body.readAllBytes());
            // the bitstore closes the stream right after the cap trips; a close that drains the body never ends
            Future<?> closing = closer.submit(() -> {
                body.close();
                return null;
            });
            try {
                closing.get(10, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                fail("close() kept downloading the body after the size cap was hit");
            }
        } finally {
            closer.shutdownNow();
        }
    }

    @Test
    public void rejectsARedirectToAnotherPortOrHostBeforeSendingIt() {
        // confined to the server's own origin, so neither another port nor another name for it may be followed
        config.put(PREFIX + "allowedUrlPrefix", new String[] {"http://127.0.0.1:" + server.getPort()});
        String otherPort = "http://127.0.0.1:" + (server.getPort() + 1) + "/solr/admin/cores";
        String otherHost = "http://localhost:" + server.getPort() + "/x";
        server.enqueue(new MockResponse().setResponseCode(302).addHeader("Location", otherPort));
        server.enqueue(new MockResponse().setResponseCode(302).addHeader("Location", otherHost));

        OreResourceRejectedException toPort =
            assertThrows(OreResourceRejectedException.class, () -> fetcher.fetch(url("/a"), policy()));
        assertEquals(RejectionReason.HOST_NOT_ALLOWED, toPort.getReason());
        assertEquals(otherPort, toPort.getUrl());
        OreResourceRejectedException toHost =
            assertThrows(OreResourceRejectedException.class, () -> fetcher.fetch(url("/b"), policy()));
        assertEquals(RejectionReason.HOST_NOT_ALLOWED, toHost.getReason());
        assertEquals(otherHost, toHost.getUrl());
        assertEquals(2, server.getRequestCount());
    }

    @Test
    public void keepsTheDefaultPortOutOfTheHostHeader() throws Exception {
        // pinning makes the port explicit; a presigned URL signs Host without it and would fail its check
        httpClientFactory.when(() -> DSpaceHttpClientFactory.getInstance())
                         .thenReturn(new PortRewritingClientFactory(server.getPort()));
        server.enqueue(new MockResponse().setBody("signed"));

        try (InputStream body = fetcher.fetch(URI.create("http://127.0.0.1/presigned?X-Amz-Signature=s"), policy())) {
            assertEquals("signed", new String(body.readAllBytes(), UTF_8));
        }
        assertEquals("127.0.0.1", server.takeRequest().getHeader("Host"));
    }

    @Test
    public void pinsTheConnectionToTheValidatedAddressAndDoesNotReResolve() throws Exception {
        // the validator vets the host once; the connection must then target that exact address rather than
        // look the host up a second time, which is what defeats DNS rebinding between check and connect
        RecordingDnsResolver dns = new RecordingDnsResolver();
        httpClientFactory.when(() -> DSpaceHttpClientFactory.getInstance())
                         .thenReturn(new PinningProbeClientFactory(dns));
        server.enqueue(new MockResponse().setBody("pinned"));

        try (InputStream body = fetcher.fetch(url("/pin"), policy())) {
            assertEquals("pinned", new String(body.readAllBytes(), UTF_8));
        }

        // a regression such as dropping the explicit port in pinnedHost makes DefaultRoutePlanner rebuild the
        // target by name, which sends the connect back through the resolver; a pinned address never does
        assertTrue("the connection must not re-resolve the pinned host, but it looked up " + dns.resolvedHosts(),
                   dns.resolvedHosts().isEmpty());
    }

    private RejectionReason rejectionOf(URI url) {
        return assertThrows(OreResourceRejectedException.class, () -> fetcher.fetch(url, policy())).getReason();
    }

    private URI url(String path) {
        return URI.create("http://127.0.0.1:" + server.getPort() + path);
    }

    private static String body(int length) {
        return "x".repeat(length);
    }

    /**
     * No harvest context, so the address checks have to hold on their own; the test hosts are permitted
     * through allowedUrlPrefix in {@link #setUp()}.
     */
    private OreEgressPolicy policy() {
        return OreEgressPolicy.strictest(configuration());
    }

    /**
     * Answers with whatever default the caller passes in, so the tests run against the shipped defaults and
     * only the entries a test puts in {@link #config} differ.
     */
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

    /**
     * Stands in for the Spring-managed factory. It also serves https over a plaintext socket, so the redirect
     * rules can be exercised against MockWebServer without a test certificate authority.
     */
    private static class PlaintextClientFactory extends DSpaceHttpClientFactory {

        @Override
        public HttpClientBuilder builder(boolean setProxy) {
            Registry<ConnectionSocketFactory> plaintext = RegistryBuilder.<ConnectionSocketFactory>create()
                .register("http", PlainConnectionSocketFactory.getSocketFactory())
                .register("https", PlainConnectionSocketFactory.getSocketFactory())
                .build();
            return HttpClients.custom().setConnectionManager(new PoolingHttpClientConnectionManager(plaintext));
        }
    }

    /**
     * Like {@link PlaintextClientFactory}, but wires a resolver into the connection manager that records every
     * host the client asks it to look up, so a test can prove the connect bypassed it.
     */
    private static class PinningProbeClientFactory extends DSpaceHttpClientFactory {

        private final DnsResolver dnsResolver;

        PinningProbeClientFactory(DnsResolver dnsResolver) {
            this.dnsResolver = dnsResolver;
        }

        @Override
        public HttpClientBuilder builder(boolean setProxy) {
            Registry<ConnectionSocketFactory> plaintext = RegistryBuilder.<ConnectionSocketFactory>create()
                .register("http", PlainConnectionSocketFactory.getSocketFactory())
                .register("https", PlainConnectionSocketFactory.getSocketFactory())
                .build();
            PoolingHttpClientConnectionManager manager =
                new PoolingHttpClientConnectionManager(plaintext, null, null, dnsResolver, -1, TimeUnit.MILLISECONDS);
            return HttpClients.custom().setConnectionManager(manager);
        }
    }

    /**
     * Like {@link PlaintextClientFactory}, but connects every request to the given port, so a URL on the default
     * port can be served by MockWebServer.
     */
    private static class PortRewritingClientFactory extends DSpaceHttpClientFactory {

        private final int port;

        PortRewritingClientFactory(int port) {
            this.port = port;
        }

        @Override
        public HttpClientBuilder builder(boolean setProxy) {
            ConnectionSocketFactory toPort = new PlainConnectionSocketFactory() {
                @Override
                public Socket connectSocket(int connectTimeout, Socket socket, HttpHost host,
                                            InetSocketAddress remoteAddress, InetSocketAddress localAddress,
                                            HttpContext context) throws IOException {
                    return super.connectSocket(connectTimeout, socket, host,
                                               new InetSocketAddress(remoteAddress.getAddress(), port),
                                               localAddress, context);
                }
            };
            Registry<ConnectionSocketFactory> registry = RegistryBuilder.<ConnectionSocketFactory>create()
                .register("http", toPort)
                .build();
            return HttpClients.custom().setConnectionManager(new PoolingHttpClientConnectionManager(registry));
        }
    }

    /**
     * Answers every request with a chunked body that never ends, which MockWebServer cannot do because it
     * buffers the whole body first.
     */
    private static class EndlessChunkedServer implements AutoCloseable {

        private final ServerSocket serverSocket;
        private final Thread writer;

        EndlessChunkedServer() throws IOException {
            serverSocket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
            writer = new Thread(this::serve, "endless-chunked-body");
            writer.setDaemon(true);
            writer.start();
        }

        int getPort() {
            return serverSocket.getLocalPort();
        }

        private void serve() {
            try (Socket socket = serverSocket.accept()) {
                skipRequestHeaders(socket.getInputStream());
                OutputStream out = socket.getOutputStream();
                out.write("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n".getBytes(UTF_8));
                byte[] chunk = ("1000\r\n" + body(4096) + "\r\n").getBytes(UTF_8);
                while (!serverSocket.isClosed()) {
                    out.write(chunk);
                }
            } catch (IOException e) {
                // the client went away or the test closed the server, either ends the body
            }
        }

        private static void skipRequestHeaders(InputStream in) throws IOException {
            int matched = 0;
            byte[] end = "\r\n\r\n".getBytes(UTF_8);
            while (matched < end.length) {
                int read = in.read();
                if (read < 0) {
                    return;
                }
                matched = read == end[matched] ? matched + 1 : (read == end[0] ? 1 : 0);
            }
        }

        @Override
        public void close() throws IOException {
            serverSocket.close();
        }
    }

    /**
     * Records the hosts it is asked to resolve. It still answers with loopback so that, if a regression does
     * route a connect through here, the test fails on the recorded lookup rather than on a connection error.
     */
    private static class RecordingDnsResolver implements DnsResolver {

        private final List<String> hosts = Collections.synchronizedList(new ArrayList<>());

        @Override
        public InetAddress[] resolve(String host) throws UnknownHostException {
            hosts.add(host);
            return new InetAddress[] {InetAddress.getByName("127.0.0.1")};
        }

        List<String> resolvedHosts() {
            return hosts;
        }
    }
}
