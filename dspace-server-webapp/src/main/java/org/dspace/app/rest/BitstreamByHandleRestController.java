/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.rest;

import static org.dspace.core.Constants.CONTENT_BUNDLE_NAME;

import java.io.IOException;
import java.net.URI;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Logger;
import org.dspace.app.rest.model.BitstreamRest;
import org.dspace.app.rest.utils.BitstreamResource;
import org.dspace.app.rest.utils.ContextUtil;
import org.dspace.app.rest.utils.HttpHeadersInitializer;
import org.dspace.app.statistics.clarin.ClarinFileDownloadLogger;
import org.dspace.authorize.AuthorizeException;
import org.dspace.authorize.service.AuthorizeService;
import org.dspace.content.Bitstream;
import org.dspace.content.BitstreamFormat;
import org.dspace.content.Bundle;
import org.dspace.content.DSpaceObject;
import org.dspace.content.Item;
import org.dspace.content.service.BitstreamService;
import org.dspace.core.Constants;
import org.dspace.core.Context;
import org.dspace.eperson.EPerson;
import org.dspace.handle.service.HandleService;
import org.dspace.services.ConfigurationService;
import org.dspace.services.EventService;
import org.dspace.storage.bitstore.S3BitStoreService;
import org.dspace.storage.bitstore.service.S3DirectDownloadService;
import org.dspace.usage.UsageEvent;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRange;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * This controller provides a direct download endpoint for bitstreams
 * identified by an Item handle and the bitstream filename.
 *
 * <p>Endpoints: {@code GET /api/core/bitstreams/handle/{prefix}/{suffix}/{filename}} and
 * {@code GET /api/core/bitstreams/handle/{prefix}/{suffix}?filename={filename}}</p>
 *
 * <p>This is used by the command-line download instructions (curl commands)
 * shown on the item page in the UI. Only bitstreams in ORIGINAL bundles are served.</p>
 *
 * <p>Prefer the query-parameter form for filenames that are not plain ASCII words. Where a reverse
 * proxy rewrites the request path, as the {@code /repository/} namespace deployment does, it
 * percent-decodes the path first and re-escapes only its own small set, so a double quote, angle
 * bracket, square bracket, caret, backtick, brace or pipe arrives at Tomcat bare and the request
 * line is rejected with 400 before this controller runs; query strings are proxied verbatim. A
 * backslash is refused by Tomcat in a path even when it stays percent-encoded, so the path form
 * cannot carry one on any deployment. {@code BitstreamByHandleRequestTargetTest} pins both.</p>
 *
 * <p>Note: {@code @PreAuthorize} is not used because authorization depends on the resolved
 * bitstream (looked up by handle + filename), not on a UUID path variable. Authorization
 * is explicitly checked via {@link AuthorizeService#authorizeAction} after the bitstream
 * is resolved.</p>
 */
@RestController
@RequestMapping("/api/" + BitstreamRest.CATEGORY + "/" + BitstreamRest.PLURAL_NAME + "/handle")
public class BitstreamByHandleRestController {

    private static final Logger log =
            org.apache.logging.log4j.LogManager.getLogger(BitstreamByHandleRestController.class);

    private static final int BUFFER_SIZE = 4096 * 10;

    @Autowired
    private BitstreamService bitstreamService;

    @Autowired
    private HandleService handleService;

    @Autowired
    private AuthorizeService authorizeService;

    @Autowired
    private EventService eventService;

    @Autowired
    private ConfigurationService configurationService;

    @Autowired
    private S3DirectDownloadService s3DirectDownloadService;

    @Autowired
    private S3BitStoreService s3BitStoreService;

    /**
     * Download a bitstream by item handle, with the filename in a query parameter.
     *
     * <p>Serves the same bitstream as {@link #downloadBitstreamByHandle}, and is the form to use
     * when the filename may contain characters a rewriting reverse proxy strips of their encoding.
     * The two forms need different encoders: in a query string {@code +} decodes to a space and
     * {@code &} and {@code #} end the value, so a filename containing any of them must arrive
     * percent-encoded. {@code URLEncoder.encode} and {@code encodeURIComponent} both do that.</p>
     *
     * <p>This mapping also shadows the generic resource controller's
     * {@code /api/{apiCategory}/{model}/{id}/{rel}/{relid}} route for the literal segment
     * {@code handle}, which answered 200 with an empty body and cannot resolve a bitstream, since a
     * bitstream id is a UUID.</p>
     *
     * @param prefix   the handle prefix (e.g. "11234")
     * @param suffix   the handle suffix (e.g. "1-5814")
     * @param filename the bitstream filename (e.g. "pdtvallex-4.5.xml")
     * @param request  the HTTP request
     * @param response the HTTP response
     * @return the file, or the part of it the Range header asks for; null when the response is already set
     * @throws IOException if the file cannot be read
     */
    @RequestMapping(method = {RequestMethod.GET, RequestMethod.HEAD},
                    value = "/{prefix}/{suffix}")
    public ResponseEntity<Resource> downloadBitstreamByHandleFilenameParam(@PathVariable String prefix,
                                                                           @PathVariable String suffix,
                                                                           @RequestParam("filename") String filename,
                                                                           HttpServletRequest request,
                                                                           HttpServletResponse response)
            throws IOException {
        return downloadBitstreamByHandle(prefix, suffix, filename, request, response);
    }

    /**
     * Download a bitstream by item handle and filename.
     *
     * @param prefix   the handle prefix (e.g. "11234")
     * @param suffix   the handle suffix (e.g. "1-5814")
     * @param filename the bitstream filename (e.g. "pdtvallex-4.5.xml")
     * @param request  the HTTP request
     * @param response the HTTP response
     * @return the file, or the part of it the Range header asks for; null when the response is already set
     * @throws IOException if the file cannot be read
     */
    @RequestMapping(method = {RequestMethod.GET, RequestMethod.HEAD},
                    value = "/{prefix}/{suffix}/{filename:.+}")
    public ResponseEntity<Resource> downloadBitstreamByHandle(@PathVariable String prefix,
                                                              @PathVariable String suffix,
                                                              @PathVariable String filename,
                                                              HttpServletRequest request,
                                                              HttpServletResponse response) throws IOException {
        String handle = prefix + "/" + suffix;

        Context context = ContextUtil.obtainContext(request);
        if (Objects.isNull(context)) {
            log.error("Cannot obtain the context from the request.");
            response.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "Cannot obtain the context from the request.");
            return null;
        }

        try {
            // Resolve handle to DSpaceObject
            DSpaceObject dso = handleService.resolveToObject(context, handle);
            if (Objects.isNull(dso) || !(dso instanceof Item)) {
                log.warn("Handle '{}' does not resolve to a valid Item.", handle);
                response.sendError(HttpServletResponse.SC_NOT_FOUND,
                        "Handle '" + handle + "' does not resolve to a valid item.");
                return null;
            }

            Item item = (Item) dso;
            Bitstream bitstream = findBitstreamByName(item, filename);

            if (bitstream == null) {
                log.warn("No bitstream with name '{}' found for handle '{}'.", filename, handle);
                response.sendError(HttpServletResponse.SC_NOT_FOUND,
                        "Bitstream '" + filename + "' not found for handle '" + handle + "'.");
                return null;
            }

            // Authorization is checked explicitly here (not via @PreAuthorize) because the
            // bitstream identity is resolved from handle+filename, not from a UUID path variable.
            authorizeService.authorizeAction(context, bitstream, Constants.READ);

            // Fire usage event for download statistics
            if (StringUtils.isBlank(request.getHeader("Range"))) {
                eventService.fireEvent(
                    new UsageEvent(
                        UsageEvent.Action.VIEW,
                        request,
                        context,
                        bitstream));
                ClarinFileDownloadLogger.logFile(context, bitstream);
            }

            // Retrieve content metadata
            BitstreamFormat format = bitstream.getFormat(context);
            String mimeType = (format != null) ? format.getMIMEType() : MediaType.APPLICATION_OCTET_STREAM_VALUE;
            String name = StringUtils.isNotBlank(bitstream.getName())
                    ? bitstream.getName() : bitstream.getID().toString();

            HttpHeadersInitializer headersInitializer = new HttpHeadersInitializer()
                    .withBufferSize(BUFFER_SIZE)
                    .withFileName(name)
                    .withMimetype(mimeType)
                    .withDisposition(HttpHeadersInitializer.CONTENT_DISPOSITION_ATTACHMENT)
                    .with(request)
                    .with(response);

            // findBitstreamByName searches ORIGINAL bundles only, so every hit here is safe to redirect.
            if (isS3DirectDownload(bitstream)) {
                context.complete();
                redirectToS3DownloadUrl(name, bitstream.getInternalId(), headersInitializer.initialiseHeaders(),
                        response);
                return null;
            }

            EPerson currentUser = context.getCurrentUser();
            BitstreamResource resource = new BitstreamResource(name, bitstream.getID(),
                    currentUser != null ? currentUser.getID() : null, context.getSpecialGroupUuids(), false);
            Long lastModified = bitstreamService.getLastModified(bitstream);
            // Close the DB connection now, so that it does not stay open during the download
            context.complete();

            headersInitializer.withChecksum(resource.getChecksum()).withLength(resource.contentLength());
            if (lastModified != null) {
                headersInitializer.withLastModified(lastModified);
            }
            if (!headersInitializer.isValid()) {
                return null;
            }
            HttpHeaders headers = headersInitializer.initialiseHeaders();
            if (RequestMethod.HEAD.name().equals(request.getMethod())) {
                return ResponseEntity.ok().headers(headers).build();
            }
            try {
                HttpRange.toResourceRegions(HttpRange.parseRanges(request.getHeader(HttpHeaders.RANGE)), resource);
            } catch (IllegalArgumentException e) {
                // Spring would send the whole file with the 416
                return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                        .header(HttpHeaders.CONTENT_RANGE, "bytes */" + resource.contentLength()).build();
            }
            // Spring sets the length of what it really sends: the whole file, one range or several ranges
            headers.remove(HttpHeaders.CONTENT_LENGTH);
            return ResponseEntity.ok().headers(headers).body(resource);
        } catch (AuthorizeException e) {
            log.warn("Unauthorized access to bitstream '{}' for handle '{}'.", filename, handle);
            if (context.getCurrentUser() == null) {
                response.sendError(HttpServletResponse.SC_UNAUTHORIZED,
                        "You are not authorized to download this file.");
            } else {
                response.sendError(HttpServletResponse.SC_FORBIDDEN,
                        "You are not authorized to download this file.");
            }
        } catch (SQLException e) {
            log.error("Database error while downloading bitstream '{}' for handle '{}': {}",
                    filename, handle, e.getMessage());
            response.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "An internal error occurred.");
        }
        return null;
    }

    private boolean isS3DirectDownload(Bitstream bitstream) {
        // store 0 is the local assetstore, S3 does not have its files
        return bitstream.getStoreNumber() != 0
                && configurationService.getBooleanProperty("s3.download.direct.enabled")
                && configurationService.getBooleanProperty("assetstore.s3.enabled");
    }

    /** Send a 302 to a presigned S3 URL instead of streaming the file through this backend. */
    private void redirectToS3DownloadUrl(String bitName, String bitInternalId, HttpHeaders headers,
                                         HttpServletResponse response) throws IOException {
        try {
            String bucket = configurationService.getProperty("assetstore.s3.bucketName", "");
            if (StringUtils.isBlank(bucket)) {
                throw new IllegalStateException("S3 bucket name is not configured");
            }

            String bitstreamPath = s3BitStoreService.getFullKey(bitInternalId);
            if (StringUtils.isBlank(bitstreamPath)) {
                throw new IllegalStateException("Failed to get bitstream path for internal ID: " + bitInternalId);
            }

            int expirationTime = configurationService.getIntProperty("s3.download.direct.expiration", 3600);
            String presignedUrl = s3DirectDownloadService
                    .generatePresignedUrl(bucket, bitstreamPath, expirationTime, bitName,
                            headers.getFirst(HttpHeaders.CONTENT_DISPOSITION),
                            headers.getFirst(HttpHeaders.CONTENT_TYPE));

            if (StringUtils.isBlank(presignedUrl)) {
                throw new IllegalStateException("Failed to generate presigned URL for bitstream: " + bitInternalId);
            }

            response.setStatus(HttpStatus.FOUND.value());
            response.setHeader(HttpHeaders.LOCATION, URI.create(presignedUrl).toString());
        } catch (Exception e) {
            log.error("Error generating S3 presigned URL for bitstream: {}", bitInternalId, e);
            response.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "The file could not be downloaded from the storage.");
        }
    }

    /**
     * Find a bitstream by name in the ORIGINAL bundles of an item.
     * Bitstreams in other bundles (THUMBNAIL, TEXT, LICENSE, etc.) are not returned.
     *
     * @param item     the item to search
     * @param filename the exact filename to match
     * @return the matching Bitstream, or null if not found
     */
    private Bitstream findBitstreamByName(Item item, String filename) {
        List<Bundle> bundles = item.getBundles(CONTENT_BUNDLE_NAME);
        for (Bundle bundle : bundles) {
            for (Bitstream bitstream : bundle.getBitstreams()) {
                if (StringUtils.equals(bitstream.getName(), filename)) {
                    return bitstream;
                }
            }
        }
        return null;
    }
}
