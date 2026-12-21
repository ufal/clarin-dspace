/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.storage.bitstore.service;

/**
 * Service for generating presigned URLs for direct downloads from S3.
 *
 * @author Milan Majchrak (dspace at dataquest.sk)
 */
public interface S3DirectDownloadService {
    /** Generate a presigned URL for the S3 object, named {@code bitstreamName}, valid 1 second to 7 days. */
    String generatePresignedUrl(String bucket, String key, int expirationSeconds, String bitstreamName);

    /**
     * Generate a presigned URL, serving it with a caller-supplied Content-Disposition.
     *
     * Without this the redirect always forced {@code attachment}, so turning on direct downloads silently
     * disabled inline preview for every format in {@code webui.content_disposition_inline}.
     *
     * @param bucket             the S3 bucket name
     * @param key                the bitstream path in the S3 bucket
     * @param expirationSeconds  the number of seconds until the URL expires, 1 second to 7 days
     * @param bitstreamName      the name of the bitstream, used when no disposition is given
     * @param contentDisposition the Content-Disposition to serve (control characters become spaces),
     *                           or null for {@code attachment}
     * @return the presigned URL
     */
    String generatePresignedUrl(String bucket, String key, int expirationSeconds, String bitstreamName,
                                String contentDisposition);

    /**
     * Generate a presigned URL with the supplied Content-Disposition and Content-Type.
     *
     * @param bucket             the S3 bucket name
     * @param key                the bitstream path in the S3 bucket
     * @param expirationSeconds  the number of seconds until the URL expires, 1 second to 7 days
     * @param bitstreamName      the name of the bitstream, used when no disposition is given
     * @param contentDisposition the Content-Disposition to serve, or null for {@code attachment}
     * @param contentType        the MIME type to serve, or blank to keep the stored type
     * @return the presigned URL
     */
    String generatePresignedUrl(String bucket, String key, int expirationSeconds, String bitstreamName,
                                String contentDisposition, String contentType);
}
