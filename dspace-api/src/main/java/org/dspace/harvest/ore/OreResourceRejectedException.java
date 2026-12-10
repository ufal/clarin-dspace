/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.harvest.ore;

import java.net.URI;
import java.net.URISyntaxException;

import org.dspace.content.crosswalk.CrosswalkException;

/**
 * Thrown when an ORE aggregated resource may not be fetched. It extends {@link CrosswalkException} so that
 * it travels through the existing crosswalk signatures without changing them.
 */
public class OreResourceRejectedException extends CrosswalkException {

    private final RejectionReason reason;
    private final String url;

    public OreResourceRejectedException(RejectionReason reason, String url, String detail) {
        super(buildMessage(reason, url, detail));
        this.reason = reason;
        this.url = url;
    }

    public OreResourceRejectedException(RejectionReason reason, String url, String detail, Throwable cause) {
        super(buildMessage(reason, url, detail), cause);
        this.reason = reason;
        this.url = url;
    }

    public RejectionReason getReason() {
        return reason;
    }

    /**
     * @return the URL that was refused; for a redirect chain this is the offending hop, not the original URL
     */
    public String getUrl() {
        return url;
    }

    /**
     * @return the refused URL without its query string and userinfo, safe to log
     */
    public String getRedactedUrl() {
        return redact(url);
    }

    /**
     * Strip the query string and any userinfo from a rejected URL: a rejected presigned S3/CDN URL can carry
     * reusable credentials in those parts, which must not leak into logs or exception messages.
     *
     * @param url the rejected URL
     * @return scheme, host, port and path only, or a placeholder when the URL cannot be parsed
     */
    static String redact(String url) {
        if (url == null) {
            return "";
        }
        try {
            URI uri = new URI(url);
            if (uri.getHost() != null) {
                StringBuilder redacted = new StringBuilder();
                if (uri.getScheme() != null) {
                    redacted.append(uri.getScheme()).append("://");
                }
                redacted.append(uri.getHost());
                if (uri.getPort() > 0) {
                    redacted.append(':').append(uri.getPort());
                }
                if (uri.getRawPath() != null) {
                    redacted.append(uri.getRawPath());
                }
                return redacted.toString();
            }
        } catch (URISyntaxException e) {
            // fall through to the placeholder
        }
        return "<unparseable url>";
    }

    // the message ends up in generic error handlers (packagers, XSLT CLI), so it only ever carries the redacted URL
    private static String buildMessage(RejectionReason reason, String url, String detail) {
        StringBuilder message = new StringBuilder("ORE resource rejected [").append(reason).append("]: ")
            .append(redact(url));
        if (detail != null && !detail.isEmpty()) {
            message.append(" (").append(detail).append(')');
        }
        return message.toString();
    }
}
