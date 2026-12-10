/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.harvest.ore;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;

import org.apache.commons.lang3.StringUtils;
import org.apache.http.Header;
import org.apache.http.HttpEntity;
import org.apache.http.HttpHost;
import org.apache.http.HttpStatus;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.conn.ConnectTimeoutException;
import org.apache.http.conn.HttpHostConnectException;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.protocol.HTTP;
import org.dspace.app.client.DSpaceHttpClientFactory;

/**
 * Fetches an ORE aggregated resource under an {@link OreEgressPolicy}: redirects are followed by hand so
 * that every hop is validated again with a fresh DNS lookup, the socket is pinned to the address that was
 * validated, and the body is capped.
 */
public class SafeResourceFetcher {

    private static final String HTTPS = "https";

    /** HttpClient 4.5 has no HttpStatus constant for 308. */
    private static final int SC_PERMANENT_REDIRECT = 308;

    /** Nor for 429. */
    private static final int SC_TOO_MANY_REQUESTS = 429;

    private final OreUrlValidator validator = new OreUrlValidator();

    /**
     * Fetch a resource.
     *
     * @param url    the resource to fetch
     * @param policy the rules to apply, to this URL and to every redirect hop
     * @return the response body; closing it releases the connection
     * @throws OreResourceRejectedException if the URL, a redirect hop or the response is not acceptable
     * @throws IOException                  if the transfer itself fails
     */
    public InputStream fetch(URI url, OreEgressPolicy policy) throws OreResourceRejectedException, IOException {
        CloseableHttpClient client = buildClient(policy);
        boolean streamReturned = false;
        try {
            URI current = url;
            int hops = 0;
            while (true) {
                OreUrlValidator.Decision decision = validator.validate(current, policy);
                if (!decision.isAllowed()) {
                    throw new OreResourceRejectedException(decision.getReason(), current.toString(),
                                                           decision.getDetail());
                }

                CloseableHttpResponse response = execute(client, current, decision.getAddresses());
                boolean responseReturned = false;
                try {
                    int status = response.getStatusLine().getStatusCode();
                    if (isRedirect(status)) {
                        current = nextHop(current, response, policy, hops++);
                        continue;
                    }
                    InputStream body = openBody(current, response, policy);
                    responseReturned = true;
                    streamReturned = true;
                    return new CappedStream(body, response, client, policy.getMaxBytes());
                } finally {
                    if (!responseReturned) {
                        response.close();
                    }
                }
            }
        } finally {
            if (!streamReturned) {
                client.close();
            }
        }
    }

    private InputStream openBody(URI current, CloseableHttpResponse response, OreEgressPolicy policy)
        throws OreResourceRejectedException, IOException {
        int status = response.getStatusLine().getStatusCode();
        if (status != HttpStatus.SC_OK) {
            throw new OreResourceRejectedException(mayRecover(status) ? RejectionReason.FETCH_FAILED_TEMPORARILY
                                                       : RejectionReason.FETCH_FAILED,
                                                   current.toString(), "HTTP status " + status);
        }
        HttpEntity entity = response.getEntity();
        if (entity == null) {
            throw new OreResourceRejectedException(RejectionReason.FETCH_FAILED, current.toString(),
                                                   "no response body");
        }
        if (policy.getMaxBytes() >= 0 && entity.getContentLength() > policy.getMaxBytes()) {
            throw new OreResourceRejectedException(RejectionReason.RESPONSE_TOO_LARGE, current.toString(),
                                                   "declared " + entity.getContentLength() + " bytes");
        }
        return entity.getContent();
    }

    private CloseableHttpClient buildClient(OreEgressPolicy policy) {
        RequestConfig requestConfig = RequestConfig.custom()
                                                   .setRedirectsEnabled(false)
                                                   .setConnectTimeout(policy.getConnectTimeoutMs())
                                                   .setConnectionRequestTimeout(policy.getConnectTimeoutMs())
                                                   .setSocketTimeout(policy.getReadTimeoutMs())
                                                   .build();
        // compression is off so that a compressed body cannot expand past the byte cap; builder(true) keeps the
        // configured egress proxy, which then owns the connect and therefore the address pinning
        return DSpaceHttpClientFactory.getInstance().builder(true)
                                      .setDefaultRequestConfig(requestConfig)
                                      .disableContentCompression()
                                      .disableAutomaticRetries()
                                      .build();
    }

    /**
     * Try the validated addresses in turn. The validator vetted every one of them, so failing over is
     * security-neutral, and it keeps a round-robin DNS entry with one dead address working as it did before.
     */
    private CloseableHttpResponse execute(CloseableHttpClient client, URI uri, List<InetAddress> addresses)
        throws IOException {
        IOException lastFailure = null;
        for (InetAddress address : addresses) {
            try {
                return client.execute(pinnedHost(uri, address), newRequest(uri));
            } catch (ConnectTimeoutException | HttpHostConnectException e) {
                lastFailure = e;
            }
        }
        // the list is never empty: the validator rejects a host that resolves to nothing
        throw lastFailure != null ? lastFailure : new IOException("no address to connect to for " + uri.getHost());
    }

    private HttpGet newRequest(URI uri) {
        HttpGet request = new HttpGet(requestTarget(uri));
        if (uri.getPort() <= 0) {
            // pinning forces an explicit port onto the HttpHost, but the default port must stay out of Host:
            // or presigned S3 and signed-CDN URLs fail their signature check
            request.setHeader(HTTP.TARGET_HOST, uri.getHost());
        }
        return request;
    }

    /**
     * Connect to the address that was validated, but keep the hostname so Host: and SNI still carry the name.
     */
    private HttpHost pinnedHost(URI uri, InetAddress address) {
        String scheme = lower(uri.getScheme());
        // the port has to be explicit: DefaultRoutePlanner rebuilds a portless HttpHost by name and would
        // throw the pinned address away, leaving the connection to a second, unvalidated DNS lookup
        int port = uri.getPort() > 0 ? uri.getPort() : (HTTPS.equals(scheme) ? 443 : 80);
        return new HttpHost(address, uri.getHost(), port, scheme);
    }

    private String requestTarget(URI uri) {
        String path = StringUtils.defaultIfEmpty(uri.getRawPath(), "/");
        return uri.getRawQuery() == null ? path : path + "?" + uri.getRawQuery();
    }

    private URI nextHop(URI current, CloseableHttpResponse response, OreEgressPolicy policy, int hop)
        throws OreResourceRejectedException {
        if (hop >= policy.getMaxRedirects()) {
            throw new OreResourceRejectedException(RejectionReason.TOO_MANY_REDIRECTS, current.toString(),
                                                   "more than " + policy.getMaxRedirects() + " hops");
        }
        Header location = response.getFirstHeader("Location");
        if (location == null || StringUtils.isBlank(location.getValue())) {
            throw new OreResourceRejectedException(RejectionReason.FETCH_FAILED, current.toString(),
                                                   "redirect without a Location header");
        }
        URI next;
        try {
            next = current.resolve(new URI(location.getValue().trim()));
        } catch (URISyntaxException e) {
            // not chained: the exception's own message repeats the whole Location value, query string included
            throw new OreResourceRejectedException(RejectionReason.MALFORMED_AUTHORITY, current.toString(),
                                                   "unparseable Location header: " + e.getReason());
        } catch (IllegalArgumentException e) {
            throw new OreResourceRejectedException(RejectionReason.MALFORMED_AUTHORITY, current.toString(),
                                                   "unparseable Location header");
        }
        if (HTTPS.equals(lower(current.getScheme())) && !HTTPS.equals(lower(next.getScheme()))) {
            throw new OreResourceRejectedException(RejectionReason.REDIRECT_DOWNGRADE, next.toString(),
                                                   "https redirected to " + next.getScheme());
        }
        return next;
    }

    private static boolean mayRecover(int status) {
        return status >= HttpStatus.SC_INTERNAL_SERVER_ERROR || status == HttpStatus.SC_REQUEST_TIMEOUT
            || status == SC_TOO_MANY_REQUESTS;
    }

    private static boolean isRedirect(int status) {
        return status == HttpStatus.SC_MOVED_PERMANENTLY || status == HttpStatus.SC_MOVED_TEMPORARILY
            || status == HttpStatus.SC_SEE_OTHER || status == HttpStatus.SC_TEMPORARY_REDIRECT
            || status == SC_PERMANENT_REDIRECT;
    }

    private static String lower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    /**
     * Marks a failure on the remote side of a transfer while the body is read. The bitstore wraps whatever the
     * stream throws in a plain {@link IOException}, so a caller finds this one in the cause chain to tell a
     * download that broke off from a local storage failure.
     */
    public static class TransferFailedException extends IOException {
        public TransferFailedException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * Signals that the response outgrew the configured cap while it was being read. It has to be an
     * {@link IOException} to be throwable from {@link InputStream#read()}.
     */
    public static class ResponseTooLargeException extends TransferFailedException {
        public ResponseTooLargeException(long maxBytes) {
            super("ORE resource exceeded the configured maximum of " + maxBytes + " bytes", null);
        }
    }

    /**
     * Counts what is actually read rather than trusting Content-Length, and releases the connection and the
     * client when it is closed.
     */
    private static class CappedStream extends FilterInputStream {

        private static final int SKIP_BUFFER_SIZE = 8192;

        private final CloseableHttpResponse response;
        private final CloseableHttpClient client;
        private final long maxBytes;
        private long consumed;
        private boolean endReached;

        CappedStream(InputStream in, CloseableHttpResponse response, CloseableHttpClient client, long maxBytes) {
            super(in);
            this.response = response;
            this.client = client;
            this.maxBytes = maxBytes;
        }

        @Override
        public int read() throws IOException {
            if (remaining() <= 0) {
                return readPastCap();
            }
            int read = readRemote(() -> super.read());
            if (read >= 0) {
                consumed++;
            } else {
                endReached = true;
            }
            return read;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (length == 0) {
                return 0;
            }
            if (remaining() <= 0) {
                return readPastCap();
            }
            // never ask for more than the cap leaves, so no byte past it ever reaches the caller
            int allowed = (int) Math.min(length, remaining());
            int read = readRemote(() -> super.read(buffer, offset, allowed));
            if (read > 0) {
                consumed += read;
            } else if (read < 0) {
                endReached = true;
            }
            return read;
        }

        /**
         * Skipped bytes go through {@link #read(byte[], int, int)}, so they count against the cap as well.
         */
        @Override
        public long skip(long n) throws IOException {
            if (n <= 0) {
                return 0;
            }
            byte[] scratch = new byte[(int) Math.min(n, SKIP_BUFFER_SIZE)];
            long skipped = 0;
            while (skipped < n) {
                int read = read(scratch, 0, (int) Math.min(scratch.length, n - skipped));
                if (read < 0) {
                    break;
                }
                skipped += read;
            }
            return skipped;
        }

        private long remaining() {
            return maxBytes < 0 ? Long.MAX_VALUE : maxBytes - consumed;
        }

        /**
         * The cap is used up: a body of exactly the cap ends here, anything more is refused without returning it.
         */
        private int readPastCap() throws IOException {
            int read = readRemote(() -> super.read());
            if (read < 0) {
                endReached = true;
                return -1;
            }
            throw new ResponseTooLargeException(maxBytes);
        }

        private static int readRemote(RemoteRead read) throws IOException {
            try {
                return read.read();
            } catch (TransferFailedException e) {
                throw e;
            } catch (IOException e) {
                throw new TransferFailedException("ORE resource transfer failed", e);
            }
        }

        @Override
        public void close() throws IOException {
            try {
                if (endReached) {
                    super.close();
                }
                // otherwise the connection is shut down below without closing the entity stream first: for a
                // chunked body that stream reads and discards the rest, which never ends if the server says so
            } finally {
                try {
                    response.close();
                } finally {
                    client.close();
                }
            }
        }
    }

    @FunctionalInterface
    private interface RemoteRead {
        int read() throws IOException;
    }
}
