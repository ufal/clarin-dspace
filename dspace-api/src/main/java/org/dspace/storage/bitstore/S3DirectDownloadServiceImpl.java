/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.storage.bitstore;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Duration;
import java.util.concurrent.CompletionException;

import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.dspace.storage.bitstore.service.S3DirectDownloadService;
import org.springframework.beans.factory.annotation.Autowired;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.http.HttpStatusCode;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.regions.providers.DefaultAwsRegionProviderChain;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;

/**
 * Generates presigned S3 URLs so a bitstream is downloaded straight from the object store.
 *
 * @author Milan Majchrak (dspace at dataquest.sk)
 */
public class S3DirectDownloadServiceImpl implements S3DirectDownloadService {

    private static final Logger log = LogManager.getLogger(S3DirectDownloadServiceImpl.class);

    /** SigV4 signs only between 1 second and 7 days. */
    private static final Duration MIN_SIGNATURE_DURATION = Duration.ofSeconds(1);
    private static final Duration MAX_SIGNATURE_DURATION = Duration.ofDays(7);

    @Autowired
    private S3BitStoreService s3BitStoreService;

    private volatile S3Presigner s3Presigner;

    @Override
    public String generatePresignedUrl(String bucket, String key, int expirationSeconds, String bitstreamName) {
        return generatePresignedUrl(bucket, key, expirationSeconds, bitstreamName, null);
    }

    @Override
    public String generatePresignedUrl(String bucket, String key, int expirationSeconds, String bitstreamName,
                                       String contentDisposition) {
        return generatePresignedUrl(bucket, key, expirationSeconds, bitstreamName, contentDisposition, null);
    }

    /** {@inheritDoc} */
    @Override
    public String generatePresignedUrl(String bucket, String key, int expirationSeconds, String bitstreamName,
                                       String contentDisposition, String contentType) {
        if (StringUtils.isBlank(bucket)) {
            throw new IllegalArgumentException("Cannot presign an S3 URL without a bucket name");
        }
        if (StringUtils.isBlank(key)) {
            throw new IllegalArgumentException("Cannot presign an S3 URL without an object key");
        }
        if (bitstreamName == null) {
            throw new IllegalArgumentException("Cannot presign an S3 URL without a bitstream name");
        }

        Duration signatureDuration = Duration.ofSeconds(expirationSeconds);
        if (signatureDuration.compareTo(MIN_SIGNATURE_DURATION) < 0
                || signatureDuration.compareTo(MAX_SIGNATURE_DURATION) > 0) {
            throw new IllegalArgumentException("s3.download.direct.expiration is " + expirationSeconds
                    + " seconds; a presigned URL is valid for at least 1 second and at most 7 days");
        }

        // Verify object exists before generating URL
        if (!doesObjectExist(bucket, key)) {
            log.error("Cannot generate presigned URL, object does not exist or cannot be checked: bucket={}, key={}",
                    bucket, key);
            throw new IllegalArgumentException("Requested S3 object does not exist or cannot be checked");
        }

        // The caller passes the disposition it would have served itself, so that redirecting to S3 does not
        // silently turn an inline preview into a download; falling back to `attachment` is the safe default.
        // S3 sends this header, not Tomcat, so control characters are replaced with spaces here.
        String disposition = StringUtils.isNotBlank(contentDisposition)
                ? contentDisposition.replaceAll("[\\x00-\\x1F\\x7F]", " ")
                : buildContentDisposition(bitstreamName);

        GetObjectRequest getObjectRequest = GetObjectRequest.builder()
                .bucket(bucket)
                .key(key)
                .responseContentDisposition(disposition)
                .responseContentType(StringUtils.isNotBlank(contentType) ? contentType : null)
                .build();
        GetObjectPresignRequest presignRequest = GetObjectPresignRequest.builder()
                .signatureDuration(signatureDuration)
                .getObjectRequest(getObjectRequest)
                .build();

        try {
            return getS3Presigner().presignGetObject(presignRequest).url().toString();
        } catch (Exception e) {
            log.error("Failed to generate presigned URL for bucket: {}, key: {}", bucket, key, e);
            throw new IllegalStateException("Failed to generate presigned URL", e);
        }
    }

    /**
     * Whether the object is really there. A URL we cannot verify is never signed.
     * A 403, an expired credential or a timeout is a misconfiguration the operator has to see, not a missing
     * object, so it is logged at ERROR rather than DEBUG.
     */
    private boolean doesObjectExist(String bucket, String key) {
        try {
            getS3Client().headObject(r -> r.bucket(bucket).key(key)).join();
            return true;
        } catch (CompletionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof NoSuchKeyException
                    || (cause instanceof S3Exception
                        && ((S3Exception) cause).statusCode() == HttpStatusCode.NOT_FOUND)) {
                log.debug("headObject(bucket={}, key={}): object not found", bucket, key);
            } else {
                log.error("headObject(bucket={}, key={}) failed for a reason other than a missing object; "
                        + "refusing to sign a URL", bucket, key, cause);
            }
            return false;
        } catch (Exception e) {
            log.error("headObject(bucket={}, key={}) failed; refusing to sign a URL", bucket, key, e);
            return false;
        }
    }

    /** The client of the assetstore. It is null only when the assetstore did not start, so try to start it again. */
    private S3AsyncClient getS3Client() throws IOException {
        if (s3BitStoreService.s3AsyncClient == null) {
            s3BitStoreService.init();
        }
        if (s3BitStoreService.s3AsyncClient == null) {
            throw new IllegalStateException("S3 client was not initialized after calling init() "
                    + "on S3BitStoreService.");
        }
        return s3BitStoreService.s3AsyncClient;
    }

    /**
     * Build the Content-Disposition value the way vanilla's HttpHeadersInitializer does: an ASCII
     * fallback in {@code filename} for clients that predate RFC 5987, plus the real UTF-8 name in
     * {@code filename*} for everyone else. S3 direct download has no upstream counterpart, so the
     * logic is copied from vanilla rather than shared.
     */
    private String buildContentDisposition(String name) {
        return String.format("attachment; filename=\"%s\"; filename*=UTF-8''%s",
                createFallbackAsciiName(name), createEncodedUtf8Name(name));
    }

    /**
     * Creates a safe ASCII-only fallback filename by removing diacritics (accents)
     * and replacing any remaining non-ASCII characters.
     * E.g., "ä-ö-é.pdf" becomes "a-o-e.pdf".
     * @param originalFilename The original filename.
     * @return A string containing only ASCII characters.
     */
    private String createFallbackAsciiName(String originalFilename) {
        if (originalFilename == null) {
            return "";
        }
        String normalized = Normalizer.normalize(originalFilename, Normalizer.Form.NFD);
        String withoutAccents = normalized.replaceAll("\\p{InCombiningDiacriticalMarks}+", "");
        // Two deviations from vanilla: CR/LF are dropped so a crafted name cannot inject a header,
        // and \ and " are escaped so the name cannot close the quoted-string early.
        return withoutAccents.replaceAll("[^\\x00-\\x7F]", "")
                .replaceAll("[\\r\\n]", "")
                .replace("\\", "\\\\")
                .replace("\"", "\\\"");
    }

    /**
     * Creates a percent-encoded UTF-8 filename according to RFC 5987.
     * This is for the `filename*` parameter.
     * E.g., "ä ö é.pdf" becomes "%C3%A4%20%C3%B6%20%C3%A9.pdf".
     * @param originalFilename The original filename.
     * @return A percent-encoded string.
     */
    private String createEncodedUtf8Name(String originalFilename) {
        if (originalFilename == null) {
            return "";
        }
        return URLEncoder.encode(originalFilename, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private S3Presigner getS3Presigner() {
        if (s3Presigner == null) {
            synchronized (this) {
                if (s3Presigner == null) {
                    s3Presigner = buildS3Presigner();
                }
            }
        }
        return s3Presigner;
    }

    /** The assetstore's S3AsyncClient cannot presign, so build a second client against the same S3. */
    private S3Presigner buildS3Presigner() {
        String accessKey = s3BitStoreService.getAwsAccessKey();
        String secretKey = s3BitStoreService.getAwsSecretKey();
        boolean staticCredentials = StringUtils.isNotBlank(accessKey) && StringUtils.isNotBlank(secretKey);

        S3Presigner.Builder builder = S3Presigner.builder().region(resolveRegion(staticCredentials));
        if (staticCredentials) {
            builder.credentialsProvider(
                    StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secretKey)));
        } else {
            builder.credentialsProvider(DefaultCredentialsProvider.create());
        }

        String endpoint = s3BitStoreService.getEndpoint();
        if (StringUtils.isNotBlank(endpoint)) {
            // Path style matches what S3BitStoreService forces on a custom endpoint, so both address the same URL
            builder.endpointOverride(URI.create(endpoint))
                   .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build());
        }
        return builder.build();
    }

    /** Resolves the region the assetstore client picks for the same kind of credentials. */
    private Region resolveRegion(boolean staticCredentials) {
        String regionName = s3BitStoreService.getAwsRegionName();
        if (StringUtils.isNotBlank(regionName)) {
            try {
                return Region.of(regionName);
            } catch (IllegalArgumentException e) {
                log.warn("Invalid aws_region: {}, resolving the region without it", regionName);
            }
        }
        if (!staticCredentials) {
            try {
                return new DefaultAwsRegionProviderChain().getRegion();
            } catch (SdkClientException e) {
                log.warn("No AWS region found by the SDK provider chain, presigning with us-east-1");
            }
        }
        return Region.US_EAST_1;
    }

    protected void setS3Presigner(S3Presigner s3Presigner) {
        this.s3Presigner = s3Presigner;
    }

    protected void setS3BitStoreService(S3BitStoreService s3BitStoreService) {
        this.s3BitStoreService = s3BitStoreService;
    }
}
