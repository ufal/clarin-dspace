/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.rest;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.InputStream;
import java.net.URI;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import org.apache.commons.codec.CharEncoding;
import org.apache.commons.io.IOUtils;
import org.dspace.app.rest.test.AbstractControllerIntegrationTest;
import org.dspace.builder.BitstreamBuilder;
import org.dspace.builder.CollectionBuilder;
import org.dspace.builder.CommunityBuilder;
import org.dspace.builder.ItemBuilder;
import org.dspace.content.Bitstream;
import org.dspace.content.Collection;
import org.dspace.content.Item;
import org.dspace.content.service.BitstreamService;
import org.dspace.services.ConfigurationService;
import org.dspace.storage.bitstore.S3BitStoreService;
import org.dspace.storage.bitstore.S3DirectDownloadServiceImpl;
import org.dspace.storage.bitstore.SyncBitstreamStorageServiceImpl;
import org.dspace.storage.bitstore.factory.StorageServiceFactory;
import org.dspace.storage.bitstore.service.BitstreamStorageService;
import org.dspace.storage.bitstore.service.S3DirectDownloadService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.HttpHeaders;
import org.springframework.test.util.ReflectionTestUtils;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * Integration tests for the 302-to-presigned-URL branch of the bitstream content endpoints.
 *
 * @author Milan Majchrak (dspace at dataquest.sk)
 */
public class BitstreamS3DirectDownloadIT extends AbstractControllerIntegrationTest {

    private static final String PRESIGNED_URL = "https://s3.example.test/dspace/12345?X-Amz-Signature=abc";
    private static final String BUCKET = "test-bucket";
    private static final String FILE_NAME = "testfile.txt";
    private static final String FILE_CONTENT = "TestBitstreamContent";
    private static final int EXPIRATION_SECONDS = 120;
    private static final String ATTACHMENT_DISPOSITION =
            "attachment; filename=\"" + FILE_NAME + "\"; filename*=UTF-8''" + FILE_NAME;

    @Autowired
    private ConfigurationService configurationService;

    @Autowired
    private BitstreamService bitstreamService;

    @Autowired
    private BitstreamRestController bitstreamRestController;

    @MockBean(name = "s3DirectDownload")
    private S3DirectDownloadService s3DirectDownloadService;

    private Item item;

    @Before
    public void setUpConfigAndItem() throws Exception {
        configurationService.setProperty("assetstore.s3.enabled", true);
        configurationService.setProperty("s3.download.direct.enabled", true);
        configurationService.setProperty("s3.download.direct.expiration", EXPIRATION_SECONDS);
        configurationService.setProperty("assetstore.s3.bucketName", BUCKET);

        context.turnOffAuthorisationSystem();
        parentCommunity = CommunityBuilder.createCommunity(context).withName("Parent Community").build();
        Collection collection = CollectionBuilder.createCollection(context, parentCommunity)
                .withName("Collection").build();
        item = ItemBuilder.createItem(context, collection).withTitle("Public item").build();
        context.restoreAuthSystemState();
    }

    @After
    public void resetConfig() {
        configurationService.setProperty("assetstore.s3.enabled", false);
        configurationService.setProperty("s3.download.direct.enabled", false);
        configurationService.setProperty("s3.download.direct.expiration", null);
        configurationService.setProperty("assetstore.s3.bucketName", null);
    }

    @Test
    public void redirectsToPresignedUrl() throws Exception {
        when(s3DirectDownloadService.generatePresignedUrl(anyString(), anyString(), anyInt(), anyString(),
                nullable(String.class), nullable(String.class)))
                .thenReturn(PRESIGNED_URL);
        Bitstream bitstream = originalBundleBitstream();

        getClient().perform(get("/api/core/bitstreams/" + bitstream.getID() + "/content"))
                .andExpect(status().isFound())
                .andExpect(header().string(HttpHeaders.LOCATION, PRESIGNED_URL))
                .andExpect(header().doesNotExist(HttpHeaders.CONTENT_LENGTH));

        verify(s3DirectDownloadService)
                .generatePresignedUrl(eq(BUCKET), anyString(), eq(EXPIRATION_SECONDS), eq(FILE_NAME),
                        eq(ATTACHMENT_DISPOSITION), eq("text/plain"));
    }

    @Test
    public void redirectKeepsInlineDisposition() throws Exception {
        // The redirect must serve what the streaming path would: inline for an allowlisted format
        configurationService.setProperty("webui.content_disposition_inline", new String[] {"text/plain"});
        when(s3DirectDownloadService.generatePresignedUrl(anyString(), anyString(), anyInt(), anyString(),
                nullable(String.class), nullable(String.class)))
                .thenReturn(PRESIGNED_URL);
        Bitstream bitstream = originalBundleBitstream();

        getClient().perform(get("/api/core/bitstreams/" + bitstream.getID() + "/content"))
                .andExpect(status().isFound())
                .andExpect(header().string(HttpHeaders.LOCATION, PRESIGNED_URL));

        verify(s3DirectDownloadService)
                .generatePresignedUrl(eq(BUCKET), anyString(), eq(EXPIRATION_SECONDS), eq(FILE_NAME),
                        eq("inline; filename=\"" + FILE_NAME + "\"; filename*=UTF-8''" + FILE_NAME), eq("text/plain"));
    }

    @Test
    public void redirectKeepsBitstreamContentType() throws Exception {
        Bitstream bitstream = originalBundleBitstream();
        try (S3Presigner presigner = S3Presigner.builder()
                .region(Region.US_EAST_1)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test")))
                .build()) {
            S3DirectDownloadServiceImpl service = new S3DirectDownloadServiceImpl();
            ReflectionTestUtils.setField(service, "s3Presigner", presigner);
            // the service checks that the object exists before it signs the URL
            S3AsyncClient s3AsyncClient = mock(S3AsyncClient.class);
            when(s3AsyncClient.headObject(any(Consumer.class)))
                    .thenReturn(CompletableFuture.completedFuture(HeadObjectResponse.builder().build()));
            S3BitStoreService s3BitStoreService = mock(S3BitStoreService.class);
            ReflectionTestUtils.setField(s3BitStoreService, "s3AsyncClient", s3AsyncClient);
            ReflectionTestUtils.setField(service, "s3BitStoreService", s3BitStoreService);
            ReflectionTestUtils.setField(bitstreamRestController, "s3DirectDownloadService", service);
            try {
                String location = getClient().perform(get("/api/core/bitstreams/" + bitstream.getID() + "/content"))
                        .andExpect(status().isFound())
                        .andExpect(header().exists(HttpHeaders.LOCATION))
                        .andReturn().getResponse().getHeader(HttpHeaders.LOCATION);

                assertThat(Arrays.asList(URI.create(location).getQuery().split("&")),
                        hasItem("response-content-type=text/plain"));
            } finally {
                ReflectionTestUtils.setField(bitstreamRestController, "s3DirectDownloadService",
                        s3DirectDownloadService);
            }
        }
    }

    @Test
    public void redirectDoesNotOpenStream() throws Exception {
        when(s3DirectDownloadService.generatePresignedUrl(anyString(), anyString(), anyInt(), anyString(),
                nullable(String.class), nullable(String.class)))
                .thenReturn(PRESIGNED_URL);
        Bitstream bitstream = originalBundleBitstream();
        BitstreamStorageService storage = StorageServiceFactory.getInstance().getBitstreamStorageService();
        BitstreamStorageService storageSpy = spy(storage);
        ReflectionTestUtils.setField(bitstreamService, "bitstreamStorageService", storageSpy);
        try {
            getClient().perform(get("/api/core/bitstreams/" + bitstream.getID() + "/content"))
                    .andExpect(status().isFound());

            // The redirect has no body, so the stored file must never be opened.
            verify(storageSpy, never()).retrieve(any(), eq(bitstream));
        } finally {
            ReflectionTestUtils.setField(bitstreamService, "bitstreamStorageService", storage);
        }
    }

    @Test
    public void redirectsToPresignedUrlByHandle() throws Exception {
        when(s3DirectDownloadService.generatePresignedUrl(anyString(), anyString(), anyInt(), anyString(),
                nullable(String.class), nullable(String.class)))
                .thenReturn(PRESIGNED_URL);
        originalBundleBitstream();
        String[] handleParts = item.getHandle().split("/");

        getClient().perform(get("/api/core/bitstreams/handle/" + handleParts[0] + "/" + handleParts[1]
                        + "/" + FILE_NAME))
                .andExpect(status().isFound())
                .andExpect(header().string(HttpHeaders.LOCATION, PRESIGNED_URL))
                .andExpect(header().doesNotExist(HttpHeaders.CONTENT_LENGTH));

        verify(s3DirectDownloadService)
                .generatePresignedUrl(eq(BUCKET), anyString(), eq(EXPIRATION_SECONDS), eq(FILE_NAME),
                        eq(ATTACHMENT_DISPOSITION), eq("text/plain"));
    }

    @Test
    public void streamsWhenDirectDownloadIsDisabled() throws Exception {
        configurationService.setProperty("s3.download.direct.enabled", false);
        Bitstream bitstream = originalBundleBitstream();

        getClient().perform(get("/api/core/bitstreams/" + bitstream.getID() + "/content"))
                .andExpect(status().isOk())
                .andExpect(content().string(FILE_CONTENT));
    }

    @Test
    public void streamsWhenAssetstoreIsNotOnS3() throws Exception {
        configurationService.setProperty("assetstore.s3.enabled", false);
        Bitstream bitstream = originalBundleBitstream();

        getClient().perform(get("/api/core/bitstreams/" + bitstream.getID() + "/content"))
                .andExpect(status().isOk())
                .andExpect(content().string(FILE_CONTENT));
    }

    @Test
    public void streamsFileFromTheLocalAssetstore() throws Exception {
        Bitstream bitstream = originalBundleBitstream();
        setStoreNumber(bitstream, 0);

        getClient().perform(get("/api/core/bitstreams/" + bitstream.getID() + "/content"))
                .andExpect(status().isOk())
                .andExpect(content().string(FILE_CONTENT));
        getClient().perform(get("/api/core/bitstreams/handle/" + item.getHandle() + "/" + FILE_NAME))
                .andExpect(status().isOk())
                .andExpect(content().string(FILE_CONTENT));
    }

    @Test
    public void streamsBitstreamOutsideTheOriginalBundle() throws Exception {
        context.turnOffAuthorisationSystem();
        Bitstream bitstream;
        try (InputStream is = IOUtils.toInputStream(FILE_CONTENT, CharEncoding.UTF_8)) {
            bitstream = BitstreamBuilder.createBitstream(context, item, is, false)
                    .withName("process_output.txt")
                    .build();
        }
        setStoreNumber(bitstream, SyncBitstreamStorageServiceImpl.SYNCHRONIZED_STORES_NUMBER);
        context.restoreAuthSystemState();

        getClient(getAuthToken(admin.getEmail(), password))
                .perform(get("/api/core/bitstreams/" + bitstream.getID() + "/content"))
                .andExpect(status().isOk())
                .andExpect(content().string(FILE_CONTENT));
    }

    @Test
    public void serverErrorWhenBucketIsNotConfigured() throws Exception {
        configurationService.setProperty("assetstore.s3.bucketName", null);
        Bitstream bitstream = originalBundleBitstream();

        getClient().perform(get("/api/core/bitstreams/" + bitstream.getID() + "/content"))
                .andExpect(status().isInternalServerError());
    }

    @Test
    public void saysWhyTheFileIsNotDownloaded() throws Exception {
        when(s3DirectDownloadService.generatePresignedUrl(anyString(), anyString(), anyInt(), anyString(),
                nullable(String.class), nullable(String.class)))
                .thenThrow(new IllegalArgumentException("Requested S3 object does not exist"));
        Bitstream bitstream = originalBundleBitstream();

        getClient().perform(get("/api/core/bitstreams/" + bitstream.getID() + "/content"))
                .andExpect(status().isInternalServerError())
                .andExpect(status().reason("The file could not be downloaded from the storage."));
        // with the type and the name of the file the client would save the error as the file
        getClient().perform(get("/api/core/bitstreams/handle/" + item.getHandle() + "/" + FILE_NAME))
                .andExpect(status().isInternalServerError())
                .andExpect(status().reason("The file could not be downloaded from the storage."))
                .andExpect(header().doesNotExist(HttpHeaders.CONTENT_TYPE))
                .andExpect(header().doesNotExist(HttpHeaders.CONTENT_DISPOSITION));
    }

    private Bitstream originalBundleBitstream() throws Exception {
        context.turnOffAuthorisationSystem();
        Bitstream bitstream;
        try (InputStream is = IOUtils.toInputStream(FILE_CONTENT, CharEncoding.UTF_8)) {
            bitstream = BitstreamBuilder.createBitstream(context, item, is)
                    .withName(FILE_NAME)
                    .withMimeType("text/plain")
                    .build();
        }
        // in both stores: S3 can serve it, and the test can still read it from the local one
        setStoreNumber(bitstream, SyncBitstreamStorageServiceImpl.SYNCHRONIZED_STORES_NUMBER);
        context.restoreAuthSystemState();
        return bitstream;
    }

    private void setStoreNumber(Bitstream bitstream, int storeNumber) throws Exception {
        context.turnOffAuthorisationSystem();
        Bitstream current = context.reloadEntity(bitstream);
        current.setStoreNumber(storeNumber);
        bitstreamService.update(context, current);
        context.commit();
        context.restoreAuthSystemState();
    }
}
