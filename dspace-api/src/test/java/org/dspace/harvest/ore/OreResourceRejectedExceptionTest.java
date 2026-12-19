/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.harvest.ore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Unit tests for {@link OreResourceRejectedException}.
 */
public class OreResourceRejectedExceptionTest {

    private static final String PRESIGNED =
        "https://user:pass@bucket.example.org:8443/files/a.pdf?X-Amz-Signature=secret&X-Amz-Credential=key";

    @Test
    public void messageCarriesNoQueryOrUserinfo() {
        OreResourceRejectedException rejected =
            new OreResourceRejectedException(RejectionReason.HOST_NOT_ALLOWED, PRESIGNED, "host bucket.example.org");
        String message = rejected.getMessage();
        assertTrue(message, message.contains("https://bucket.example.org:8443/files/a.pdf"));
        assertFalse(message, message.contains("secret"));
        assertFalse(message, message.contains("pass"));
        assertFalse(message, message.contains("X-Amz"));
    }

    @Test
    public void keepsTheRawUrlForCallersThatRedactItThemselves() {
        OreResourceRejectedException rejected =
            new OreResourceRejectedException(RejectionReason.FETCH_FAILED, PRESIGNED, null, new RuntimeException());
        assertEquals(PRESIGNED, rejected.getUrl());
        assertEquals("https://bucket.example.org:8443/files/a.pdf", rejected.getRedactedUrl());
    }

    @Test
    public void redactsUnparseableAndMissingUrls() {
        assertEquals("<unparseable url>", OreResourceRejectedException.redact("http://host/a b?token=secret"));
        assertEquals("<unparseable url>", OreResourceRejectedException.redact("/relative?token=secret"));
        assertEquals("", OreResourceRejectedException.redact(null));
    }
}
