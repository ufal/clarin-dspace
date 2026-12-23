/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.administer;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.commons.cli.ParseException;
import org.apache.commons.lang3.StringUtils;
import org.apache.http.Header;
import org.apache.http.HttpEntity;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.conn.DnsResolver;
import org.apache.http.impl.NoConnectionReuseStrategy;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClientBuilder;
import org.apache.http.impl.conn.SystemDefaultDnsResolver;
import org.dspace.app.client.DSpaceHttpClientFactory;
import org.dspace.authorize.AuthorizeException;
import org.dspace.content.Bitstream;
import org.dspace.content.BitstreamFormat;
import org.dspace.content.Bundle;
import org.dspace.content.DSpaceObject;
import org.dspace.content.Item;
import org.dspace.content.factory.ContentServiceFactory;
import org.dspace.content.service.BitstreamFormatService;
import org.dspace.content.service.BitstreamService;
import org.dspace.content.service.ItemService;
import org.dspace.content.service.WorkspaceItemService;
import org.dspace.core.Context;
import org.dspace.eperson.EPerson;
import org.dspace.eperson.factory.EPersonServiceFactory;
import org.dspace.eperson.service.EPersonService;
import org.dspace.identifier.IdentifierNotFoundException;
import org.dspace.identifier.IdentifierNotResolvableException;
import org.dspace.identifier.factory.IdentifierServiceFactory;
import org.dspace.identifier.service.IdentifierService;
import org.dspace.scripts.DSpaceRunnable;
import org.dspace.scripts.configuration.ScriptConfiguration;
import org.dspace.services.ConfigurationService;
import org.dspace.services.factory.DSpaceServicesFactory;
import org.dspace.utils.DSpace;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public class FileDownloader extends DSpaceRunnable<FileDownloaderConfiguration> {

    private static final Logger log = LoggerFactory.getLogger(FileDownloader.class);
    private static final String ALLOWED_INTERNAL_HOSTS = "file-downloader.allowed-internal-hosts";
    private static final String CONNECT_TIMEOUT = "file-downloader.connect-timeout";
    private static final String READ_TIMEOUT = "file-downloader.read-timeout";
    private static final int DEFAULT_CONNECT_TIMEOUT_MS = 10_000;
    private static final int DEFAULT_READ_TIMEOUT_MS = 60_000;
    private static final int MAX_REDIRECTS = 5;
    private static final Set<Integer> REDIRECT_CODES = Set.of(301, 302, 303, 307, 308);
    private static final Set<String> SUPPORTED_SCHEMES = Set.of("http", "https");
    private static final byte[] IPV4_MAPPED_PREFIX = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xff, (byte) 0xff};
    private static final byte[] IPV4_COMPATIBLE_PREFIX = new byte[12];
    private static final byte[] IPV4_TRANSLATED_PREFIX = {0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xff, (byte) 0xff, 0, 0};
    private static final byte[] TEREDO_PREFIX = {0x20, 0x01, 0, 0};
    private static final byte[] NAT64_PREFIX = {0, 0x64, (byte) 0xff, (byte) 0x9b, 0, 0, 0, 0, 0, 0, 0, 0};
    private static final byte[] SIX_TO_FOUR_PREFIX = {0x20, 0x02};
    private boolean help = false;
    private UUID itemUUID;
    private int workspaceID;
    private String pid;
    private URI uri;
    private String epersonMail;
    private String bitstreamName;
    private EPersonService epersonService;
    private ItemService itemService;
    private  WorkspaceItemService workspaceItemService;
    private IdentifierService identifierService;
    private BitstreamService bitstreamService;
    private BitstreamFormatService bitstreamFormatService;

    /**
     * This method will return the Configuration that the implementing DSpaceRunnable uses
     *
     * @return The {@link ScriptConfiguration} that this implementing DspaceRunnable uses
     */
    @Override
    public FileDownloaderConfiguration getScriptConfiguration() {
        return new DSpace().getServiceManager().getServiceByName("file-downloader",
                FileDownloaderConfiguration.class);
    }

    /**
     * This method has to be included in every script and handles the setup of the script by parsing the CommandLine
     * and setting the variables
     *
     * @throws ParseException If something goes wrong
     */
    @Override
    public void setup() throws ParseException {
        log.debug("Setting up {}", FileDownloader.class.getName());
        if (commandLine.hasOption("h")) {
            help = true;
            return;
        }

        if (!commandLine.hasOption("u")) {
            throw new ParseException("No URL option has been provided");
        }

        if (!commandLine.hasOption("i") && !commandLine.hasOption("w") && !commandLine.hasOption("p")) {
            throw new ParseException("No item id option has been provided");
        }

        if (getEpersonIdentifier() == null && !commandLine.hasOption("e")) {
            throw new ParseException("No eperson option has been provided");
        }


        this.epersonService = EPersonServiceFactory.getInstance().getEPersonService();
        this.itemService = ContentServiceFactory.getInstance().getItemService();
        this.workspaceItemService = ContentServiceFactory.getInstance().getWorkspaceItemService();
        this.bitstreamService = ContentServiceFactory.getInstance().getBitstreamService();
        this.bitstreamFormatService = ContentServiceFactory.getInstance().getBitstreamFormatService();
        this.identifierService = IdentifierServiceFactory.getInstance().getIdentifierService();

        try {
            uri = new URI(commandLine.getOptionValue("u"));
        } catch (URISyntaxException e) {
            throw new ParseException("The provided URL is not a valid URL");
        }

        if (commandLine.hasOption("i")) {
            itemUUID = UUID.fromString(commandLine.getOptionValue("i"));
        } else if (commandLine.hasOption("w")) {
            workspaceID = Integer.parseInt(commandLine.getOptionValue("w"));
        } else if (commandLine.hasOption("p")) {
            pid = commandLine.getOptionValue("p");
        }

        epersonMail = commandLine.getOptionValue("e");

        if (commandLine.hasOption("n")) {
            bitstreamName = commandLine.getOptionValue("n");
        }
    }

    /**
     * This method has to be included in every script and this will be the main execution block for the script that'll
     * contain all the logic needed
     *
     * @throws Exception If something goes wrong
     */
    @Override
    public void internalRun() throws Exception {
        log.debug("Running {}", FileDownloader.class.getName());
        if (help) {
            printHelp();
            return;
        }

        Context context = new Context();
        context.setCurrentUser(getEperson(context));

        //find the item by the given id
        Item item = findItem(context);
        if (item == null) {
            throw new IllegalArgumentException("No item found for the given ID");
        }

        DnsResolver dnsResolver = new InternalAddressBlockingDnsResolver(SystemDefaultDnsResolver.INSTANCE,
                DSpaceServicesFactory.getInstance().getConfigurationService().getArrayProperty(ALLOWED_INTERNAL_HOSTS));
        ConfigurationService configurationService = DSpaceServicesFactory.getInstance().getConfigurationService();
        // without timeouts a server that accepts the connection and never answers holds a script thread forever
        int connectTimeout = configurationService.getIntProperty(CONNECT_TIMEOUT, DEFAULT_CONNECT_TIMEOUT_MS);
        if (connectTimeout <= 0) {
            throw new IllegalArgumentException(CONNECT_TIMEOUT + " must be positive, got " + connectTimeout);
        }
        int readTimeout = configurationService.getIntProperty(READ_TIMEOUT, DEFAULT_READ_TIMEOUT_MS);
        if (readTimeout <= 0) {
            throw new IllegalArgumentException(READ_TIMEOUT + " must be positive, got " + readTimeout);
        }
        RequestConfig timeouts = RequestConfig.custom()
                .setConnectTimeout(connectTimeout)
                .setConnectionRequestTimeout(connectTimeout)
                .setSocketTimeout(readTimeout)
                .build();
        // no proxy: a proxy resolves the host itself, so the address check would not apply
        try (CloseableHttpClient client = buildClient(DSpaceHttpClientFactory.getInstance().builder(false)
                .setDefaultRequestConfig(timeouts), dnsResolver);
             CloseableHttpResponse response = download(client, uri)) {
            int status = response.getStatusLine().getStatusCode();
            if (status >= 300) {
                throw new IllegalArgumentException("The provided URL returned a status code of " + status);
            }
            HttpEntity entity = response.getEntity();
            if (entity == null) {
                throw new IllegalArgumentException("The provided URL returned no content");
            }

            //use the provided value, the content-disposition header, the last part of the uri
            if (bitstreamName == null) {
                bitstreamName = Optional.ofNullable(response.getFirstHeader("Content-Disposition"))
                        .map(Header::getValue)
                        .filter(value -> value.contains("filename=")).flatMap(value -> Stream.of(value.split(";"))
                                .filter(v -> v.contains("filename="))
                                .findFirst()
                                .map(fvalue -> fvalue.replaceFirst("filename=", "").replaceAll("\"", "")))
                        .orElse(uri.getPath().substring(uri.getPath().lastIndexOf('/') + 1));
            }

            // closed together with the response: closing the stream itself would first read the rest of the
            // body, which never ends for an endless response when saving fails (e.g. no permission to add files)
            saveFileToItem(context, item, entity.getContent(), bitstreamName);
        }

        context.commit();
    }

    /**
     * Configure a client for downloads. Every connection resolves its host through the given resolver, so it
     * goes only to an address the resolver accepted. Redirects are left to {@link #download}.
     */
    static CloseableHttpClient buildClient(HttpClientBuilder builder, DnsResolver dnsResolver) {
        return builder.setDnsResolver(dnsResolver)
                .disableRedirectHandling()
                .disableAutomaticRetries()
                // a fresh connection per hop: with retries off, a pooled connection that the server already
                // closed would fail the download
                .setConnectionReuseStrategy(NoConnectionReuseStrategy.INSTANCE)
                // keep the bytes exactly as served (no transparent gunzip) and carry no cookies between hops
                .disableContentCompression()
                .disableCookieManagement()
                .build();
    }

    /**
     * GET the URL. Redirects are followed here, not by the client, so that every hop goes through the address
     * check again. The caller closes the returned response.
     */
    static CloseableHttpResponse download(CloseableHttpClient client, URI target) throws IOException {
        URI current = target;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            CloseableHttpResponse response = get(client, current);
            if (!REDIRECT_CODES.contains(response.getStatusLine().getStatusCode())) {
                return response;
            }
            Header location = response.getFirstHeader("Location");
            response.close();
            if (location == null) {
                throw new IllegalArgumentException("Redirect without a Location header from " + current);
            }
            URI next = current.resolve(location.getValue());
            if ("https".equalsIgnoreCase(current.getScheme()) && !"https".equalsIgnoreCase(next.getScheme())) {
                throw new IllegalArgumentException("Redirect from https to " + next + " is not allowed");
            }
            current = next;
        }
        throw new IllegalArgumentException("Too many redirects for " + target);
    }

    private static CloseableHttpResponse get(CloseableHttpClient client, URI target) throws IOException {
        if (target.getScheme() == null || !SUPPORTED_SCHEMES.contains(target.getScheme().toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Only http and https URLs are supported: " + target);
        }
        if (StringUtils.isBlank(target.getHost())) {
            throw new IllegalArgumentException("The URL has no host: " + target);
        }
        try {
            return client.execute(new HttpGet(target));
        } catch (InternalAddressException e) {
            throw new IllegalArgumentException("Downloading from an internal address is not allowed: " + target, e);
        }
    }

    /**
     * True for loopback, private, link-local, multicast, CGNAT (100.64.0.0/10), IETF protocol assignments
     * (192.0.0.0/24, includes a cloud metadata address), benchmarking (198.18.0.0/15), reserved (240.0.0.0/4,
     * which includes the broadcast address), 0.0.0.0/8, IPv6 unique local addresses and Teredo (2001::/32).
     * An IPv6 address that carries an IPv4 address (IPv4-mapped, IPv4-compatible, IPv4-translated, NAT64 or
     * 6to4) is judged by that IPv4 address.
     */
    static boolean isInternal(InetAddress address) throws UnknownHostException {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return true;
        }
        byte[] raw = address.getAddress();
        int first = raw[0] & 0xff;
        if (raw.length == 4) {
            int second = raw[1] & 0xff;
            return first == 0 || first >= 240
                    || (first == 100 && second >= 64 && second < 128)
                    || (first == 192 && second == 0 && raw[2] == 0)
                    || (first == 198 && (second == 18 || second == 19));
        }
        if (startsWith(raw, TEREDO_PREFIX)) {
            // a Teredo address carries its IPv4 addresses obfuscated, so the whole range is blocked
            return true;
        }
        byte[] embedded = embeddedIpv4(raw);
        if (embedded != null) {
            return isInternal(InetAddress.getByAddress(embedded));
        }
        return (first & 0xfe) == 0xfc;
    }

    /**
     * The IPv4 address inside an IPv4-mapped (::ffff:a.b.c.d), IPv4-compatible (::a.b.c.d), IPv4-translated
     * (::ffff:0:a.b.c.d), NAT64 (64:ff9b::a.b.c.d) or 6to4 (2002:aabb:ccdd::/48) IPv6 address, or null for any
     * other address.
     */
    private static byte[] embeddedIpv4(byte[] ipv6) {
        if (startsWith(ipv6, IPV4_MAPPED_PREFIX) || startsWith(ipv6, IPV4_COMPATIBLE_PREFIX)
                || startsWith(ipv6, IPV4_TRANSLATED_PREFIX) || startsWith(ipv6, NAT64_PREFIX)) {
            return Arrays.copyOfRange(ipv6, 12, 16);
        }
        if (startsWith(ipv6, SIX_TO_FOUR_PREFIX)) {
            return Arrays.copyOfRange(ipv6, 2, 6);
        }
        return null;
    }

    private static boolean startsWith(byte[] bytes, byte[] prefix) {
        return Arrays.equals(bytes, 0, prefix.length, prefix, 0, prefix.length);
    }

    /**
     * Lower case, without the brackets of an IPv6 literal and without a trailing dot, so that "[::1]" matches
     * "::1" and "localhost." matches "localhost".
     */
    private static String normalizeHost(String host) {
        String normalized = StringUtils.trimToEmpty(host).toLowerCase(Locale.ROOT);
        if (normalized.startsWith("[") && normalized.endsWith("]")) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        return StringUtils.removeEnd(normalized, ".");
    }

    /**
     * Resolves hosts for the download client and refuses internal addresses. The client connects only to the
     * addresses returned here, so there is no second, unchecked DNS lookup that a rebinding attack could
     * answer differently. Hosts listed in file-downloader.allowed-internal-hosts are not checked.
     */
    static final class InternalAddressBlockingDnsResolver implements DnsResolver {

        private final DnsResolver delegate;
        private final Set<String> allowedHosts;

        InternalAddressBlockingDnsResolver(DnsResolver delegate, String[] allowedHosts) {
            this.delegate = delegate;
            this.allowedHosts = Arrays.stream(allowedHosts)
                    .map(FileDownloader::normalizeHost)
                    .filter(StringUtils::isNotEmpty)
                    .collect(Collectors.toSet());
        }

        @Override
        public InetAddress[] resolve(String host) throws UnknownHostException {
            InetAddress[] addresses = delegate.resolve(host);
            if (allowedHosts.contains(normalizeHost(host))) {
                return addresses;
            }
            for (InetAddress address : addresses) {
                if (isInternal(address)) {
                    throw new InternalAddressException(host);
                }
            }
            return addresses;
        }
    }

    /**
     * Thrown by {@link InternalAddressBlockingDnsResolver}. It extends UnknownHostException, the only checked
     * exception a DnsResolver may throw, and the HTTP client passes it to the caller unchanged.
     */
    static final class InternalAddressException extends UnknownHostException {

        private static final long serialVersionUID = 1L;

        InternalAddressException(String host) {
            super("Refused an internal address for host " + host);
        }
    }

    private Item findItem(Context context) throws SQLException {
        if (itemUUID != null) {
            return itemService.find(context, itemUUID);
        } else if (workspaceID != 0) {
            return workspaceItemService.find(context, workspaceID).getItem();
        } else {
            try {
                DSpaceObject dso = identifierService.resolve(context, pid);
                if (dso instanceof Item) {
                    return (Item) dso;
                } else {
                    throw new IllegalArgumentException("The provided identifier does not resolve to an item");
                }
            } catch (IdentifierNotFoundException | IdentifierNotResolvableException e) {
                throw new IllegalArgumentException(e);
            }
        }
    }

    private void saveFileToItem(Context context, Item item, InputStream is, String name)
            throws SQLException, AuthorizeException, IOException {
        log.debug("Saving file to item {}", item.getID());
        List<Bundle> originals = item.getBundles("ORIGINAL");
        Bitstream b;
        if (originals.isEmpty()) {
            b = itemService.createSingleBitstream(context, is, item);
        } else {
            Bundle bundle = originals.get(0);
            b = bitstreamService.create(context, bundle, is);
        }
        b.setName(context, name);
        //now guess format of the bitstream
        BitstreamFormat bf = bitstreamFormatService.guessFormat(context, b);
        b.setFormat(context, bf);
    }

    private EPerson getEperson(Context context) throws SQLException {
        if (getEpersonIdentifier() != null) {
            return epersonService.find(context, getEpersonIdentifier());
        } else {
            return epersonService.findByEmail(context, epersonMail);
        }
    }
}

