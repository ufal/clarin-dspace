/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.discovery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;

import org.apache.commons.io.IOUtils;
import org.dspace.authorize.ResourcePolicy;
import org.dspace.authorize.service.AuthorizeService;
import org.dspace.authorize.service.ResourcePolicyService;
import org.dspace.content.Bitstream;
import org.dspace.content.Bundle;
import org.dspace.content.Item;
import org.dspace.content.clarin.ClarinLicense;
import org.dspace.content.clarin.ClarinLicense.Confirmation;
import org.dspace.content.clarin.ClarinLicenseResourceMapping;
import org.dspace.content.service.BitstreamService;
import org.dspace.content.service.clarin.ClarinLicenseResourceMappingService;
import org.dspace.core.Constants;
import org.dspace.eperson.Group;
import org.dspace.eperson.service.GroupService;
import org.dspace.services.ConfigurationService;
import org.dspace.storage.bitstore.service.BitstreamStorageService;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;

@RunWith(MockitoJUnitRunner.class)
public class FullTextContentStreamsTest {

    private static final String HANDLE = "1234567/123";
    private static final String CONTENT_TYPE = "text/plain";
    private static final String RESTRICTED_BUNDLES_PROPERTY = "core.authorization.restricted-bundle";

    @InjectMocks
    private FullTextContentStreams streams;

    @Mock
    private BitstreamService bitstreamService;

    @Mock
    private BitstreamStorageService bitstreamStorageService;

    @Mock
    private AuthorizeService authorizeService;

    @Mock
    private ResourcePolicyService resourcePolicyService;

    @Mock
    private GroupService groupService;

    @Mock
    private ConfigurationService configurationService;

    @Mock
    private Group anonymousGroup;

    @Mock
    private ResourcePolicy anonymousReadPolicy;

    @Mock
    private Group nestedAnonymousGroup;

    @Mock
    private ResourcePolicy nestedGroupReadPolicy;

    @Mock
    private ResourcePolicy embargoedReadPolicy;

    @Mock
    private Item item;

    @Mock
    private Bundle originalBundle;

    @Mock
    private Bundle textBundle;

    @Mock
    private Bitstream textBitstream1;

    @Mock
    private Bitstream textBitstream2;

    @Mock
    private Bitstream textBitstream3;

    @Mock
    private Bitstream derivedTextBitstream;

    @Mock
    private Bitstream sourceBitstream;

    @Mock
    private Bitstream publicOriginalBitstream;

    @Mock
    private Bitstream otherOriginalBitstream;

    @Mock
    private ClarinLicenseResourceMappingService clarinLicenseResourceMappingService;

    @Mock
    private ClarinLicenseResourceMapping licenseMapping;

    @Mock
    private ClarinLicense license;

    @Before
    public void setUp() throws Exception {
        when(item.getHandle()).thenReturn(HANDLE);
        when(originalBundle.getName()).thenReturn("ORIGINAL");
        when(textBundle.getName()).thenReturn("TEXT");

        when(textBitstream1.getName()).thenReturn("Full Text 1");
        when(textBitstream2.getName()).thenReturn("Full Text 2");
        when(textBitstream3.getName()).thenReturn("Full Text 3");

        when(textBitstream1.getSizeBytes()).thenReturn(1L);
        when(textBitstream2.getSizeBytes()).thenReturn(2L);
        when(textBitstream3.getSizeBytes()).thenReturn(3L);

        when(bitstreamStorageService.retrieve(null, textBitstream1))
            .thenReturn(new ByteArrayInputStream("This is text 1".getBytes(StandardCharsets.UTF_8)));
        when(bitstreamStorageService.retrieve(null, textBitstream2))
            .thenReturn(new ByteArrayInputStream("This is text 2".getBytes(StandardCharsets.UTF_8)));
        when(bitstreamStorageService.retrieve(null, textBitstream3))
            .thenReturn(new ByteArrayInputStream("This is text 3".getBytes(StandardCharsets.UTF_8)));

        // By default every TEXT bitstream is readable by anonymous users.
        when(groupService.findByName(null, Group.ANONYMOUS)).thenReturn(anonymousGroup);
        when(anonymousReadPolicy.getGroup()).thenReturn(anonymousGroup);
        when(resourcePolicyService.isDateValid(anonymousReadPolicy)).thenReturn(true);
        when(authorizeService.getPoliciesActionFilter(null, textBitstream1, Constants.READ))
            .thenReturn(Collections.singletonList(anonymousReadPolicy));
        when(authorizeService.getPoliciesActionFilter(null, textBitstream2, Constants.READ))
            .thenReturn(Collections.singletonList(anonymousReadPolicy));
        when(authorizeService.getPoliciesActionFilter(null, textBitstream3, Constants.READ))
            .thenReturn(Collections.singletonList(anonymousReadPolicy));
        // By default the ORIGINAL bundle holds one public file without a license: text without any ORIGINAL
        // file is never indexed.
        when(originalBundle.getBitstreams()).thenReturn(Arrays.asList(publicOriginalBitstream));
        when(authorizeService.getPoliciesActionFilter(null, publicOriginalBitstream, Constants.READ))
            .thenReturn(Collections.singletonList(anonymousReadPolicy));

        // By default the TEXT bundle is not restricted, so a TEXT bitstream carries its own policies.
        when(configurationService.getArrayProperty(RESTRICTED_BUNDLES_PROPERTY, Constants.DEFAULT_RESTRICTED_BUNDLES))
            .thenReturn(new String[0]);

        streams.bitstreamService = bitstreamService;
        streams.bitstreamStorageService = bitstreamStorageService;
        streams.authorizeService = authorizeService;
        streams.resourcePolicyService = resourcePolicyService;
        streams.groupService = groupService;
        streams.clarinLicenseResourceMappingService = clarinLicenseResourceMappingService;
        streams.configurationService = configurationService;
    }

    @Test
    public void testItemWithNoBundles() throws Exception {
        when(item.getBundles()).thenReturn(null);

        streams.init(item);

        assertEquals("Source info should give you the handle", HANDLE, streams.getSourceInfo());
        assertEquals("Content type should be plain text", CONTENT_TYPE, streams.getContentType());
        assertEquals("The name should be empty", "", streams.getName());
        assertEquals("The size of the streams should be zero", (Long) 0L, streams.getSize());
        assertTrue("Content stream should be empty", streams.isEmpty());
        InputStream inputStream = streams.getStream();
        assertNotNull(inputStream);
        assertEquals("Input stream should be empty", -1, inputStream.read());
    }

    @Test
    public void testItemWithOnlyOriginalBundle() throws Exception {
        when(item.getBundles()).thenReturn(Arrays.asList(originalBundle));

        streams.init(item);

        assertEquals("Source info should give you the handle", HANDLE, streams.getSourceInfo());
        assertEquals("Content type should be plain text", CONTENT_TYPE, streams.getContentType());
        assertEquals("The name should be empty", "", streams.getName());
        assertEquals("The size of the streams should be zero", (Long) 0L, streams.getSize());
        assertTrue("Content stream should be empty", streams.isEmpty());
        InputStream inputStream = streams.getStream();
        assertNotNull(inputStream);
        assertEquals("Input stream should be empty", -1, inputStream.read());
    }

    @Test
    public void testItemWithEmptyTextBundle() throws Exception {
        when(item.getBundles()).thenReturn(Arrays.asList(originalBundle, textBundle));
        when(textBundle.getBitstreams()).thenReturn(null);

        streams.init(item);

        assertEquals("Source info should give you the handle", HANDLE, streams.getSourceInfo());
        assertEquals("Content type should be plain text", CONTENT_TYPE, streams.getContentType());
        assertEquals("The name should be empty", "", streams.getName());
        assertEquals("The size of the streams should be zero", (Long) 0L, streams.getSize());
        assertTrue("Content stream should be empty", streams.isEmpty());
        InputStream inputStream = streams.getStream();
        assertNotNull(inputStream);
        assertEquals("Input stream should be empty", -1, inputStream.read());
    }

    @Test
    public void testItemWithOnlyOneTextBitstream() throws Exception {
        when(item.getBundles()).thenReturn(Arrays.asList(originalBundle, textBundle));
        when(textBundle.getBitstreams()).thenReturn(Arrays.asList(textBitstream1));

        streams.init(item);

        assertEquals("Source info should give you the handle", HANDLE, streams.getSourceInfo());
        assertEquals("Content type should be plain text", CONTENT_TYPE, streams.getContentType());
        assertEquals("The name should match the name of the bitstream", "Full Text 1", streams.getName());
        assertEquals("The size of the streams should match the size of bitstream 1", (Long) 1L, streams.getSize());
        assertFalse("Content stream should not be empty", streams.isEmpty());
        InputStream inputStream = streams.getStream();
        assertNotNull(inputStream);
        assertEquals("The data in the input stream should match the text of the bitstream", "\nThis is text 1",
                     IOUtils.toString(inputStream, StandardCharsets.UTF_8));
    }

    @Test
    public void testItemWithMultipleTextBitstreams() throws Exception {
        when(item.getBundles()).thenReturn(Arrays.asList(originalBundle, textBundle));
        when(textBundle.getBitstreams()).thenReturn(Arrays.asList(textBitstream1, textBitstream2, textBitstream3));

        streams.init(item);

        assertEquals("Source info should give you the handle", HANDLE, streams.getSourceInfo());
        assertEquals("Content type should be plain text", CONTENT_TYPE, streams.getContentType());
        assertEquals("The name should match the concatenation of the names of the bitstreams",
                     "Full Text 1;Full Text 2;Full Text 3", streams.getName());
        assertEquals("The size of the streams should be the sum of the bitstream sizes", (Long) 6L, streams.getSize());
        assertFalse("Content stream should not be empty", streams.isEmpty());
        InputStream inputStream = streams.getStream();
        assertNotNull(inputStream);
        assertEquals("The data in the input stream should match 'This is text 1'", "\nThis is text 1" +
            "\nThis is text 2\nThis is text 3", IOUtils.toString(inputStream, StandardCharsets.UTF_8));
    }

    @Test
    public void testBitstreamThrowingExceptionShouldNotStopIndexing() throws Exception {
        when(item.getBundles()).thenReturn(Arrays.asList(originalBundle, textBundle));
        when(textBundle.getBitstreams()).thenReturn(Arrays.asList(textBitstream1, textBitstream2, textBitstream3));
        when(bitstreamStorageService.retrieve(null, textBitstream2)).thenThrow(new IOException("NOTFOUND"));

        streams.init(item);

        assertEquals("Source info should give you the handle", HANDLE, streams.getSourceInfo());
        assertEquals("Content type should be plain text", CONTENT_TYPE, streams.getContentType());
        assertEquals("The name should match the concatenation of the names of the bitstreams",
                     "Full Text 1;Full Text 2;Full Text 3", streams.getName());
        assertEquals("The size of the streams should be the sum of the bitstream sizes", (Long) 6L, streams.getSize());
        assertFalse("Content stream should not be empty", streams.isEmpty());
        InputStream inputStream = streams.getStream();
        assertNotNull(inputStream);
        String content = IOUtils.toString(inputStream, StandardCharsets.UTF_8);
        assertTrue("The data should contain data of the first bitstream that is not corrupt",
                   content.contains("This is text 1"));
        assertFalse("The data should NOT contain data of the second bitstream that is corrupt",
                    content.contains("This is text 2"));
        assertTrue("The data should contain data of the third bitstream that is not corrupt",
                   content.contains("This is text 3"));
        assertTrue("The data should contain data on the exception that occurred",
                   content.contains("java.io.IOException"));
        assertTrue("The data should contain data on the exception that occurred",
                   content.contains("NOTFOUND"));
    }

    @Test
    public void testRestrictedTextBitstreamIsNotIndexed() throws Exception {
        when(item.getBundles()).thenReturn(Arrays.asList(originalBundle, textBundle));
        when(textBundle.getBitstreams()).thenReturn(Arrays.asList(textBitstream1, textBitstream2, textBitstream3));
        // The second bitstream is not readable by anonymous users and must be skipped.
        when(authorizeService.getPoliciesActionFilter(null, textBitstream2, Constants.READ))
            .thenReturn(Collections.emptyList());

        streams.init(item);

        assertEquals("Only the anonymously readable bitstreams should be included",
                     "Full Text 1;Full Text 3", streams.getName());
        assertEquals("The size should exclude the restricted bitstream", (Long) 4L, streams.getSize());
        assertFalse("Content stream should not be empty", streams.isEmpty());
        InputStream inputStream = streams.getStream();
        assertNotNull(inputStream);
        String content = IOUtils.toString(inputStream, StandardCharsets.UTF_8);
        assertTrue("The data should contain the text of the first (readable) bitstream",
                   content.contains("This is text 1"));
        assertFalse("The data should NOT contain the text of the restricted bitstream",
                    content.contains("This is text 2"));
        assertTrue("The data should contain the text of the third (readable) bitstream",
                   content.contains("This is text 3"));
    }

    @Test
    public void testTextWithRestrictedSourceOriginalIsNotIndexed() throws Exception {
        when(derivedTextBitstream.getName()).thenReturn("doc.pdf.txt");
        when(sourceBitstream.getName()).thenReturn("doc.pdf");

        when(item.getBundles()).thenReturn(Arrays.asList(originalBundle, textBundle));
        when(originalBundle.getBitstreams()).thenReturn(Arrays.asList(sourceBitstream));
        when(textBundle.getBitstreams()).thenReturn(Arrays.asList(derivedTextBitstream));

        // The extracted-text derivative itself is readable by anonymous users ...
        when(authorizeService.getPoliciesActionFilter(null, derivedTextBitstream, Constants.READ))
            .thenReturn(Collections.singletonList(anonymousReadPolicy));
        // ... but its matching source file in the ORIGINAL bundle is restricted (policy drift).
        when(authorizeService.getPoliciesActionFilter(null, sourceBitstream, Constants.READ))
            .thenReturn(Collections.emptyList());

        streams.init(item);

        assertTrue("Text must be excluded when its source file is not anonymously readable",
                   streams.isEmpty());
        assertEquals("The name should be empty", "", streams.getName());
    }

    @Test
    public void testTextReadableViaGroupContainingAnonymousIsIndexed() throws Exception {
        when(item.getBundles()).thenReturn(Arrays.asList(originalBundle, textBundle));
        when(textBundle.getBitstreams()).thenReturn(Arrays.asList(textBitstream1));
        // The READ policy is granted not to Anonymous directly, but to a group that contains Anonymous,
        // which still makes the bitstream anonymously readable.
        when(nestedGroupReadPolicy.getGroup()).thenReturn(nestedAnonymousGroup);
        when(resourcePolicyService.isDateValid(nestedGroupReadPolicy)).thenReturn(true);
        when(groupService.isParentOf(null, nestedAnonymousGroup, anonymousGroup)).thenReturn(true);
        when(authorizeService.getPoliciesActionFilter(null, textBitstream1, Constants.READ))
            .thenReturn(Collections.singletonList(nestedGroupReadPolicy));

        streams.init(item);

        assertFalse("Text readable through a group that contains Anonymous must be indexed",
                    streams.isEmpty());
        assertEquals("Only the readable bitstream should be included", "Full Text 1", streams.getName());
    }

    @Test
    public void testTextUnderEmbargoIsNotIndexed() throws Exception {
        when(item.getBundles()).thenReturn(Arrays.asList(originalBundle, textBundle));
        when(textBundle.getBitstreams()).thenReturn(Arrays.asList(textBitstream1));
        // The Anonymous READ policy exists but its start date is still in the future
        when(embargoedReadPolicy.getGroup()).thenReturn(anonymousGroup);
        when(resourcePolicyService.isDateValid(embargoedReadPolicy)).thenReturn(false);
        when(authorizeService.getPoliciesActionFilter(null, textBitstream1, Constants.READ))
            .thenReturn(Collections.singletonList(embargoedReadPolicy));

        streams.init(item);

        assertTrue("Text must be excluded while the Anonymous READ policy is not date-valid", streams.isEmpty());
    }

    @Test
    public void testTextOfSourceWithSignInLicenseIsNotIndexed() throws Exception {
        publicTextOfLicensedSource("doc.pdf");
        when(licenseMapping.getLicense()).thenReturn(license);
        for (Confirmation confirmation : Arrays.asList(Confirmation.ASK_ONLY_ONCE, Confirmation.ASK_ALWAYS)) {
            when(license.getConfirmation()).thenReturn(confirmation);

            streams.init(item);

            assertTrue("Text must be excluded when the license of its source is " + confirmation,
                       streams.isEmpty());
        }
    }

    @Test
    public void testTextOfSourceWithAnonymousLicenseIsIndexed() throws Exception {
        publicTextOfLicensedSource("doc.pdf");
        when(licenseMapping.getLicense()).thenReturn(license);
        for (Confirmation confirmation : Arrays.asList(Confirmation.NOT_REQUIRED, Confirmation.ALLOW_ANONYMOUS)) {
            when(license.getConfirmation()).thenReturn(confirmation);

            streams.init(item);

            assertEquals("Text must be indexed when the license of its source is " + confirmation,
                         "doc.pdf.txt", streams.getName());
        }
    }

    @Test
    public void testTextOfRenamedSourceIsCheckedAgainstAllOriginals() throws Exception {
        // doc.pdf was renamed after its text was extracted, so no ORIGINAL file is called doc.pdf
        publicTextOfLicensedSource("renamed.pdf");
        when(licenseMapping.getLicense()).thenReturn(license);
        when(license.getConfirmation()).thenReturn(Confirmation.ASK_ALWAYS);

        streams.init(item);

        assertTrue("Text must be excluded when an ORIGINAL file has a sign-in license", streams.isEmpty());
    }

    @Test
    public void testTextIsNotIndexedWhenLicenseMappingHasNoLicense() throws Exception {
        publicTextOfLicensedSource("doc.pdf");

        streams.init(item);

        assertTrue("Text must be excluded when the license cannot be checked", streams.isEmpty());
    }

    @Test
    public void testTextWithSignInLicenseOfItsOwnIsNotIndexed() throws Exception {
        UUID textId = UUID.randomUUID();
        when(derivedTextBitstream.getID()).thenReturn(textId);
        when(item.getBundles()).thenReturn(Arrays.asList(originalBundle, textBundle));
        when(textBundle.getBitstreams()).thenReturn(Arrays.asList(derivedTextBitstream));
        when(authorizeService.getPoliciesActionFilter(null, derivedTextBitstream, Constants.READ))
            .thenReturn(Collections.singletonList(anonymousReadPolicy));
        when(clarinLicenseResourceMappingService.findByBitstreamUUID(null, textId))
            .thenReturn(Collections.singletonList(licenseMapping));
        when(licenseMapping.getLicense()).thenReturn(license);
        when(license.getConfirmation()).thenReturn(Confirmation.ASK_ALWAYS);

        streams.init(item);

        assertTrue("Text must be excluded when its own license requires sign-in", streams.isEmpty());
    }

    @Test
    public void testTextWithoutAnyOriginalFileIsNotIndexed() throws Exception {
        // the ORIGINAL file was deleted, its text and the copied Anonymous READ policy stayed
        when(item.getBundles()).thenReturn(Arrays.asList(textBundle));
        when(textBundle.getBitstreams()).thenReturn(Arrays.asList(textBitstream1));

        streams.init(item);

        assertTrue("Text must be excluded when no ORIGINAL file is left to check", streams.isEmpty());
    }

    @Test
    public void testTextOfPublicSourceIsIndexedNextToRestrictedOriginal() throws Exception {
        publicTextOfLicensedSource("doc.pdf");
        // doc.pdf itself has no license; the other ORIGINAL file has no READ policy at all, so it is restricted
        when(clarinLicenseResourceMappingService.findByBitstreamUUID(null, sourceBitstream.getID()))
            .thenReturn(Collections.emptyList());
        when(otherOriginalBitstream.getName()).thenReturn("restricted.pdf");
        when(originalBundle.getBitstreams()).thenReturn(Arrays.asList(sourceBitstream, otherOriginalBitstream));

        streams.init(item);

        assertEquals("Only the matching source decides about its text", "doc.pdf.txt", streams.getName());
    }

    @Test
    public void testTextOfRenamedSourceIsIndexedWhenAllOriginalsArePublic() throws Exception {
        publicTextOfLicensedSource("renamed.pdf");
        when(clarinLicenseResourceMappingService.findByBitstreamUUID(null, sourceBitstream.getID()))
            .thenReturn(Collections.emptyList());
        when(originalBundle.getBitstreams()).thenReturn(Arrays.asList(sourceBitstream, publicOriginalBitstream));

        streams.init(item);

        assertEquals("Text must be indexed when every ORIGINAL file is public", "doc.pdf.txt", streams.getName());
    }

    @Test
    public void testSourceAccessIsCheckedOncePerItem() throws Exception {
        UUID publicId = UUID.randomUUID();
        UUID otherId = UUID.randomUUID();
        when(publicOriginalBitstream.getID()).thenReturn(publicId);
        when(otherOriginalBitstream.getID()).thenReturn(otherId);
        when(item.getBundles()).thenReturn(Arrays.asList(originalBundle, textBundle));
        when(originalBundle.getBitstreams()).thenReturn(Arrays.asList(publicOriginalBitstream, otherOriginalBitstream));
        when(textBundle.getBitstreams()).thenReturn(Arrays.asList(textBitstream1, textBitstream2, textBitstream3));
        when(authorizeService.getPoliciesActionFilter(null, otherOriginalBitstream, Constants.READ))
            .thenReturn(Collections.singletonList(anonymousReadPolicy));

        streams.init(item);

        assertEquals("Full Text 1;Full Text 2;Full Text 3", streams.getName());

        verify(authorizeService, times(1)).getPoliciesActionFilter(null, publicOriginalBitstream, Constants.READ);
        verify(clarinLicenseResourceMappingService, times(1)).findByBitstreamUUID(null, publicId);
        verify(authorizeService, times(1)).getPoliciesActionFilter(null, otherOriginalBitstream, Constants.READ);
        verify(clarinLicenseResourceMappingService, times(1)).findByBitstreamUUID(null, otherId);
    }

    /**
     * Anonymous may read the ORIGINAL file and doc.pdf.txt, and the ORIGINAL file has a license mapping.
     */
    private void publicTextOfLicensedSource(String sourceName) throws Exception {
        UUID sourceId = UUID.randomUUID();
        when(derivedTextBitstream.getName()).thenReturn("doc.pdf.txt");
        when(sourceBitstream.getName()).thenReturn(sourceName);
        when(sourceBitstream.getID()).thenReturn(sourceId);

        when(item.getBundles()).thenReturn(Arrays.asList(originalBundle, textBundle));
        when(originalBundle.getBitstreams()).thenReturn(Arrays.asList(sourceBitstream));
        when(textBundle.getBitstreams()).thenReturn(Arrays.asList(derivedTextBitstream));

        when(authorizeService.getPoliciesActionFilter(null, derivedTextBitstream, Constants.READ))
            .thenReturn(Collections.singletonList(anonymousReadPolicy));
        when(authorizeService.getPoliciesActionFilter(null, sourceBitstream, Constants.READ))
            .thenReturn(Collections.singletonList(anonymousReadPolicy));

        when(clarinLicenseResourceMappingService.findByBitstreamUUID(null, sourceId))
            .thenReturn(Collections.singletonList(licenseMapping));
    }

    @Test
    public void testRestrictedTextBundleIsIndexedWhenSourceIsReadable() throws Exception {
        restrictTextBundle();
        when(derivedTextBitstream.getName()).thenReturn("doc.pdf.txt");
        when(sourceBitstream.getName()).thenReturn("doc.pdf");

        when(item.getBundles()).thenReturn(Arrays.asList(originalBundle, textBundle));
        when(originalBundle.getBitstreams()).thenReturn(Arrays.asList(sourceBitstream));
        when(textBundle.getBitstreams()).thenReturn(Arrays.asList(derivedTextBitstream));

        // A text bitstream in a restricted TEXT bundle has no policies at all (admin only),
        // so only its public source file decides.
        when(authorizeService.getPoliciesActionFilter(null, sourceBitstream, Constants.READ))
            .thenReturn(Collections.singletonList(anonymousReadPolicy));
        givenSourceChecksum(sourceBitstream, "abc");
        givenRecordedSourceChecksum(derivedTextBitstream, "MD5:abc");

        streams.init(item);

        assertFalse("Text of a public source must be indexed even when the TEXT bundle is restricted",
                    streams.isEmpty());
        assertEquals("The name should match the text bitstream", "doc.pdf.txt", streams.getName());
    }

    @Test
    public void testRestrictedTextBundleIsNotIndexedWhenSourceWasReplaced() throws Exception {
        restrictTextBundle();
        when(derivedTextBitstream.getName()).thenReturn("doc.pdf.txt");
        when(sourceBitstream.getName()).thenReturn("doc.pdf");

        when(item.getBundles()).thenReturn(Arrays.asList(originalBundle, textBundle));
        when(originalBundle.getBitstreams()).thenReturn(Arrays.asList(sourceBitstream));
        when(textBundle.getBitstreams()).thenReturn(Arrays.asList(derivedTextBitstream));

        // The public file was uploaded in place of a restricted one with the same name; the text was extracted
        // from the restricted one.
        givenSourceChecksum(sourceBitstream, "new");
        givenRecordedSourceChecksum(derivedTextBitstream, "MD5:old");
        // lenient: the source policies are not consulted once the checksum does not match
        lenient().when(authorizeService.getPoliciesActionFilter(null, sourceBitstream, Constants.READ))
            .thenReturn(Collections.singletonList(anonymousReadPolicy));

        streams.init(item);

        assertTrue("Text extracted from a replaced file must not be indexed for the new file",
                   streams.isEmpty());
    }

    @Test
    public void testTextWithReadPolicyIsNotIndexedWhenRecordedSourceWasReplaced() throws Exception {
        when(derivedTextBitstream.getName()).thenReturn("doc.pdf.txt");
        when(sourceBitstream.getName()).thenReturn("doc.pdf");

        when(item.getBundles()).thenReturn(Arrays.asList(originalBundle, textBundle));
        when(originalBundle.getBitstreams()).thenReturn(Arrays.asList(sourceBitstream));
        when(textBundle.getBitstreams()).thenReturn(Arrays.asList(derivedTextBitstream));

        // TEXT is not restricted, so the text carries policies, here public ones; the file it was extracted
        // from was replaced by another public file with the same name.
        givenSourceChecksum(sourceBitstream, "new");
        givenRecordedSourceChecksum(derivedTextBitstream, "MD5:old");
        // lenient: the policies are not consulted once the checksum does not match
        lenient().when(authorizeService.getPoliciesActionFilter(null, derivedTextBitstream, Constants.READ))
            .thenReturn(Collections.singletonList(anonymousReadPolicy));
        lenient().when(authorizeService.getPoliciesActionFilter(null, sourceBitstream, Constants.READ))
            .thenReturn(Collections.singletonList(anonymousReadPolicy));

        streams.init(item);

        assertTrue("Text that records another source file must not be indexed, whatever its policies",
                   streams.isEmpty());
    }

    @Test
    public void testUploadedTextWithUnrelatedIsFormatOfIsIndexed() throws Exception {
        when(derivedTextBitstream.getName()).thenReturn("doc.pdf.txt");
        when(sourceBitstream.getName()).thenReturn("doc.pdf");

        when(item.getBundles()).thenReturn(Arrays.asList(originalBundle, textBundle));
        when(originalBundle.getBitstreams()).thenReturn(Arrays.asList(sourceBitstream));
        when(textBundle.getBitstreams()).thenReturn(Arrays.asList(derivedTextBitstream));

        lenient().when(bitstreamService.getMetadataFirstValue(derivedTextBitstream, "dc", "relation", "isformatof",
                Item.ANY)).thenReturn("https://example.org/ocr/doc");
        lenient().when(sourceBitstream.getChecksumAlgorithm()).thenReturn("MD5");
        lenient().when(sourceBitstream.getChecksum()).thenReturn("abc");
        lenient().when(authorizeService.getPoliciesActionFilter(null, derivedTextBitstream, Constants.READ))
            .thenReturn(Collections.singletonList(anonymousReadPolicy));
        lenient().when(authorizeService.getPoliciesActionFilter(null, sourceBitstream, Constants.READ))
            .thenReturn(Collections.singletonList(anonymousReadPolicy));

        streams.init(item);

        assertEquals("Public uploaded text with a source URI should be indexed", "doc.pdf.txt", streams.getName());
    }

    @Test
    public void testRestrictedTextWithChecksumButNoFilterProvenanceIsNotIndexed() throws Exception {
        restrictTextBundle();
        when(derivedTextBitstream.getName()).thenReturn("doc.pdf.txt");
        when(sourceBitstream.getName()).thenReturn("doc.pdf");

        when(item.getBundles()).thenReturn(Arrays.asList(originalBundle, textBundle));
        when(originalBundle.getBitstreams()).thenReturn(Arrays.asList(sourceBitstream));
        when(textBundle.getBitstreams()).thenReturn(Arrays.asList(derivedTextBitstream));

        lenient().when(bitstreamService.getMetadataFirstValue(derivedTextBitstream, "dc", "relation", "isformatof",
                Item.ANY)).thenReturn("MD5:abc");
        lenient().when(sourceBitstream.getChecksumAlgorithm()).thenReturn("MD5");
        lenient().when(sourceBitstream.getChecksum()).thenReturn("abc");
        lenient().when(authorizeService.getPoliciesActionFilter(null, sourceBitstream, Constants.READ))
            .thenReturn(Collections.singletonList(anonymousReadPolicy));

        streams.init(item);

        assertTrue("A matching checksum alone must not make admin-only uploaded text public", streams.isEmpty());
    }

    @Test
    public void testRestrictedTextBundleIsNotIndexedWithoutRecordedSourceChecksum() throws Exception {
        restrictTextBundle();
        when(derivedTextBitstream.getName()).thenReturn("doc.pdf.txt");
        givenRecordedSourceChecksum(derivedTextBitstream, null);
        when(sourceBitstream.getName()).thenReturn("doc.pdf");

        when(item.getBundles()).thenReturn(Arrays.asList(originalBundle, textBundle));
        when(originalBundle.getBitstreams()).thenReturn(Arrays.asList(sourceBitstream));
        when(textBundle.getBitstreams()).thenReturn(Arrays.asList(derivedTextBitstream));
        // lenient: the source policies are not consulted without a recorded checksum
        lenient().when(authorizeService.getPoliciesActionFilter(null, sourceBitstream, Constants.READ))
            .thenReturn(Collections.singletonList(anonymousReadPolicy));

        streams.init(item);

        assertTrue("Admin-only text that does not record its source must not be indexed",
                   streams.isEmpty());
    }

    @Test
    public void testRestrictedTextBundleIsNotIndexedWhenSourceIsRestricted() throws Exception {
        restrictTextBundle();
        when(derivedTextBitstream.getName()).thenReturn("doc.pdf.txt");
        when(sourceBitstream.getName()).thenReturn("doc.pdf");

        when(item.getBundles()).thenReturn(Arrays.asList(originalBundle, textBundle));
        when(originalBundle.getBitstreams()).thenReturn(Arrays.asList(sourceBitstream));
        when(textBundle.getBitstreams()).thenReturn(Arrays.asList(derivedTextBitstream));

        when(authorizeService.getPoliciesActionFilter(null, sourceBitstream, Constants.READ))
            .thenReturn(Collections.emptyList());
        givenSourceChecksum(sourceBitstream, "abc");
        givenRecordedSourceChecksum(derivedTextBitstream, "MD5:abc");

        streams.init(item);

        assertTrue("Text must be excluded when its source file is not anonymously readable",
                   streams.isEmpty());
    }

    @Test
    public void testRestrictedTextBundleIsNotIndexedWithoutSource() throws Exception {
        restrictTextBundle();
        when(derivedTextBitstream.getName()).thenReturn("notes.txt");
        when(sourceBitstream.getName()).thenReturn("doc.pdf");

        when(item.getBundles()).thenReturn(Arrays.asList(originalBundle, textBundle));
        when(originalBundle.getBitstreams()).thenReturn(Arrays.asList(sourceBitstream));
        when(textBundle.getBitstreams()).thenReturn(Arrays.asList(derivedTextBitstream));

        streams.init(item);

        assertTrue("Text in a restricted TEXT bundle must be excluded when no source file matches",
                   streams.isEmpty());
    }

    @Test
    public void testRestrictedTextBundleKeepsCheckingLegacyTextPolicies() throws Exception {
        restrictTextBundle();
        when(derivedTextBitstream.getName()).thenReturn("doc.pdf.txt");
        when(sourceBitstream.getName()).thenReturn("doc.pdf");

        when(item.getBundles()).thenReturn(Arrays.asList(originalBundle, textBundle));
        when(originalBundle.getBitstreams()).thenReturn(Arrays.asList(sourceBitstream));
        when(textBundle.getBitstreams()).thenReturn(Arrays.asList(derivedTextBitstream));

        // A text bitstream created before TEXT was restricted keeps its own READ policies; here an admin
        // limited it to a non-anonymous group, so the public source file alone must not open it.
        ResourcePolicy groupReadPolicy = mock(ResourcePolicy.class);
        Group otherGroup = mock(Group.class);
        when(groupReadPolicy.getGroup()).thenReturn(otherGroup);
        when(resourcePolicyService.isDateValid(groupReadPolicy)).thenReturn(true);
        when(authorizeService.getPoliciesActionFilter(null, derivedTextBitstream, Constants.READ))
            .thenReturn(Collections.singletonList(groupReadPolicy));
        // lenient: the source is not consulted once the text itself is found unreadable
        lenient().when(authorizeService.getPoliciesActionFilter(null, sourceBitstream, Constants.READ))
            .thenReturn(Collections.singletonList(anonymousReadPolicy));

        streams.init(item);

        assertTrue("Text with READ policies that exclude anonymous users must not be indexed",
                   streams.isEmpty());
    }

    @Test
    public void testRestrictedTextBundleIndexesLegacyPublicTextWithoutSource() throws Exception {
        restrictTextBundle();
        when(derivedTextBitstream.getName()).thenReturn("notes.txt");
        when(sourceBitstream.getName()).thenReturn("doc.pdf");

        when(item.getBundles()).thenReturn(Arrays.asList(originalBundle, textBundle));
        when(originalBundle.getBitstreams()).thenReturn(Arrays.asList(sourceBitstream));
        when(textBundle.getBitstreams()).thenReturn(Arrays.asList(derivedTextBitstream));

        // A public text bitstream created before TEXT was restricted, whose name matches no source file,
        // is checked against every ORIGINAL file
        when(authorizeService.getPoliciesActionFilter(null, derivedTextBitstream, Constants.READ))
            .thenReturn(Collections.singletonList(anonymousReadPolicy));
        when(authorizeService.getPoliciesActionFilter(null, sourceBitstream, Constants.READ))
            .thenReturn(Collections.singletonList(anonymousReadPolicy));

        streams.init(item);

        assertFalse("Public text created before TEXT was restricted must still be indexed",
                    streams.isEmpty());
        assertEquals("The name should match the text bitstream", "notes.txt", streams.getName());
    }

    @Test
    public void testRestrictedTextOfSourceWithSignInLicenseIsNotIndexed() throws Exception {
        restrictTextBundle();
        publicTextOfLicensedSource("doc.pdf");
        when(authorizeService.getPoliciesActionFilter(null, derivedTextBitstream, Constants.READ))
            .thenReturn(Collections.emptyList());
        when(licenseMapping.getLicense()).thenReturn(license);
        when(license.getConfirmation()).thenReturn(Confirmation.ASK_ALWAYS);
        givenSourceChecksum(sourceBitstream, "abc");
        givenRecordedSourceChecksum(derivedTextBitstream, "MD5:abc");

        streams.init(item);

        assertTrue("Admin-only text must be excluded when the license of its source requires sign-in",
                   streams.isEmpty());
    }

    private void restrictTextBundle() {
        when(configurationService.getArrayProperty(RESTRICTED_BUNDLES_PROPERTY, Constants.DEFAULT_RESTRICTED_BUNDLES))
            .thenReturn(Constants.DEFAULT_RESTRICTED_BUNDLES);
    }

    private void givenSourceChecksum(Bitstream source, String checksum) {
        when(source.getChecksumAlgorithm()).thenReturn("MD5");
        when(source.getChecksum()).thenReturn(checksum);
    }

    // what the media filter records on the text it extracts
    private void givenRecordedSourceChecksum(Bitstream text, String recordedChecksum) {
        when(text.getSource())
            .thenReturn("Written by FormatFilter org.dspace.app.mediafilter.TikaTextExtractionFilter");
        when(bitstreamService.getMetadataFirstValue(text, "dc", "relation", "isformatof", Item.ANY))
            .thenReturn(recordedChecksum);
    }

}
