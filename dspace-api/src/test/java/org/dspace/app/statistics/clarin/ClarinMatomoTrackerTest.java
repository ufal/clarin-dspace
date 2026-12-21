/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.statistics.clarin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.servlet.http.HttpServletRequest;
import org.dspace.AbstractDSpaceTest;
import org.junit.Test;

/**
 * Tests that {@link ClarinMatomoTracker#getIpAddress(HttpServletRequest)} resolves the client IP
 * through the trusted-proxy aware ClientInfoService and keeps the IPv4-only constraint of Matomo.
 */
public class ClarinMatomoTrackerTest extends AbstractDSpaceTest {

    private final ClarinMatomoTracker tracker = new ClarinMatomoTracker();

    private HttpServletRequest requestFrom(String remoteAddr, String xForwardedFor) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRemoteAddr()).thenReturn(remoteAddr);
        when(request.getHeader("X-Forwarded-For")).thenReturn(xForwardedFor);
        return request;
    }

    @Test
    public void returnsClientIpv4() {
        assertEquals("8.8.8.8", tracker.getIpAddress(requestFrom("8.8.8.8", null)));
    }

    @Test
    public void ignoresForwardedForFromUntrustedPeer() {
        // The peer is not a trusted proxy, so its X-Forwarded-For value must not be used as the client IP.
        assertEquals("8.8.8.8", tracker.getIpAddress(requestFrom("8.8.8.8", "1.2.3.4")));
    }

    @Test
    public void usesForwardedForFromTrustedProxy() {
        // localhost is a trusted proxy, so the client address it added to X-Forwarded-For is used.
        assertEquals("8.8.4.4", tracker.getIpAddress(requestFrom("127.0.0.1", "8.8.4.4")));
    }

    @Test
    public void skipsIpv6Address() {
        // Matomo cannot handle IPv6, so an IPv6 client resolves to null.
        assertNull(tracker.getIpAddress(requestFrom("2001:db8::1", null)));
    }

    @Test
    public void returnsNullForNullRequest() {
        assertNull(tracker.getIpAddress(null));
    }
}
