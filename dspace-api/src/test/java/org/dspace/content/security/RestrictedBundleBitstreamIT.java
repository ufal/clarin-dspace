/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.content.security;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import org.apache.commons.codec.CharEncoding;
import org.apache.commons.io.IOUtils;
import org.apache.solr.client.solrj.SolrQuery;
import org.apache.solr.common.SolrDocument;
import org.apache.solr.common.SolrDocumentList;
import org.dspace.AbstractIntegrationTestWithDatabase;
import org.dspace.app.mediafilter.TikaTextExtractionFilter;
import org.dspace.app.mediafilter.service.MediaFilterService;
import org.dspace.authorize.factory.AuthorizeServiceFactory;
import org.dspace.authorize.service.AuthorizeService;
import org.dspace.builder.BitstreamBuilder;
import org.dspace.builder.BundleBuilder;
import org.dspace.builder.CollectionBuilder;
import org.dspace.builder.CommunityBuilder;
import org.dspace.builder.ItemBuilder;
import org.dspace.builder.ResourcePolicyBuilder;
import org.dspace.builder.VersionBuilder;
import org.dspace.builder.WorkspaceItemBuilder;
import org.dspace.content.Bitstream;
import org.dspace.content.Bundle;
import org.dspace.content.Collection;
import org.dspace.content.Community;
import org.dspace.content.Item;
import org.dspace.content.WorkspaceItem;
import org.dspace.content.factory.ContentServiceFactory;
import org.dspace.content.service.BitstreamService;
import org.dspace.content.service.BundleService;
import org.dspace.content.service.InstallItemService;
import org.dspace.content.service.ItemService;
import org.dspace.content.service.WorkspaceItemService;
import org.dspace.core.Constants;
import org.dspace.discovery.MockSolrSearchCore;
import org.dspace.eperson.Group;
import org.dspace.eperson.factory.EPersonServiceFactory;
import org.dspace.eperson.service.GroupService;
import org.dspace.services.ConfigurationService;
import org.dspace.services.factory.DSpaceServicesFactory;
import org.dspace.versioning.Version;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * Tests of the requirement that some bundles and bitstreams should not inherit parent container
 * policies (e.g. TEXT, LICENSE, SWORD)
 *
 * @author Kim Shepherd
 */
public class RestrictedBundleBitstreamIT extends AbstractIntegrationTestWithDatabase {

    private final BitstreamService bitstreamService = ContentServiceFactory.getInstance().getBitstreamService();
    private final BundleService bundleService = ContentServiceFactory.getInstance().getBundleService();
    private final WorkspaceItemService workspaceItemService =
            ContentServiceFactory.getInstance().getWorkspaceItemService();
    private final InstallItemService installItemService = ContentServiceFactory.getInstance().getInstallItemService();
    private final ItemService itemService = ContentServiceFactory.getInstance().getItemService();
    private final AuthorizeService authorizeService = AuthorizeServiceFactory.getInstance().getAuthorizeService();
    private final GroupService groupService = EPersonServiceFactory.getInstance().getGroupService();

    Collection collection;

    @Before
    @Override
    public void setUp() throws Exception {
        super.setUp();
        context.turnOffAuthorisationSystem();
        Community parentCommunity = CommunityBuilder.createCommunity(context)
                .withName("parent community")
                .build();
        collection = CollectionBuilder.createCollection(context, parentCommunity)
                .withName("Test Restricted Bundle Collection").build();
        context.restoreAuthSystemState();
    }
    @Test
    public void testRestrictedBundleBitstreamInProgress() throws Exception {
        context.turnOffAuthorisationSystem();
        WorkspaceItem workspaceItem = WorkspaceItemBuilder.createWorkspaceItem(context, collection)
                .withSubmitter(eperson)
                .withTitle("In-progress item with a license added")
                .build();
        context.restoreAuthSystemState();

        Bundle licenseBundle = BundleBuilder.createBundle(context, workspaceItem.getItem())
            .withName("LICENSE").build();
        Bitstream licenseBitstream = BitstreamBuilder.createBitstream(context, licenseBundle,
                IOUtils.toInputStream("TEST LICENCE", CharEncoding.UTF_8)).build();

        // Install the item
        context.turnOffAuthorisationSystem();
        installItemService.installItem(context, workspaceItem);
        context.restoreAuthSystemState();

        Bundle reloadedLicenseBundle = context.reloadEntity(licenseBundle);
        Bitstream reloadedBitstream = context.reloadEntity(licenseBitstream);

        // Expect license bundle and bitstream to have NO policies
        Assert.assertTrue("Installed license bundle should have NO policies",
                authorizeService.getPolicies(context, reloadedLicenseBundle).isEmpty());
        Assert.assertTrue("Installed license bitstream should have NO policies",
                authorizeService.getPolicies(context, reloadedBitstream).isEmpty());

    }

    @Test
    public void testRestrictedBundleBitstreamArchived() throws Exception {
        context.turnOffAuthorisationSystem();
        // New public item, in archive. Then add a SWORD bundle + bitstream.
        Item item = ItemBuilder.createItem(context, collection)
                .withTitle("Archived item with SWORD bundle added")
                .inArchive()
                .build();
        Bundle swordBundle = BundleBuilder.createBundle(context, item).withName("SWORD").build();
        InputStream bitstreamContent = IOUtils.toInputStream("Test archived bitstream", CharEncoding.UTF_8);
        Bitstream bitstream = BitstreamBuilder.createBitstream(context, item, bitstreamContent)
                .withName("SWORD file").build();
        bundleService.addBitstream(context, swordBundle, bitstream);
        context.restoreAuthSystemState();

        // Expect NO policies on bundle or bitstream
        Bundle reloadedSwordBundle = context.reloadEntity(swordBundle);
        Bitstream reloadedSwordBitstream = context.reloadEntity(bitstream);
        Assert.assertTrue("SWORD bundle should contain no resource policies",
                authorizeService.getPolicies(context, reloadedSwordBundle).isEmpty());
        Assert.assertTrue("SWORD bitstream should contain no resource policies",
                authorizeService.getPolicies(context, reloadedSwordBitstream).isEmpty());
    }

    @Test
    public void testRestrictedBundleBitstreamMediaFilter() throws Exception {
        MediaFilterService mediaFilterService = DSpaceServicesFactory.getInstance().getServiceManager()
                .getServiceByName(null, MediaFilterService.class);
        mediaFilterService.setFilterClasses(List.of(new TikaTextExtractionFilter()));

        context.turnOffAuthorisationSystem();
        Group anonymous = groupService.findByName(context, Group.ANONYMOUS);
        Item item = ItemBuilder.createItem(context, collection)
                .withTitle("Archived item with a public original and restricted text")
                .inArchive()
                .build();
        Bitstream original = BitstreamBuilder.createBitstream(context, item,
                IOUtils.toInputStream("source", CharEncoding.UTF_8))
                .withName("derived.pdf").withReaderGroup(anonymous).build();
        Bundle textBundle = BundleBuilder.createBundle(context, item).withName("TEXT").build();
        Bitstream text = BitstreamBuilder.createBitstream(context, textBundle,
                IOUtils.toInputStream("extracted text", CharEncoding.UTF_8))
                .withName("derived.pdf.txt").build();
        authorizeService.addPolicy(context, text, Constants.READ, anonymous);
        Assert.assertTrue("Anonymous should have READ on the text before the policy refresh",
                authorizeService.getPoliciesActionFilter(context, text, Constants.READ).stream()
                        .anyMatch(policy -> anonymous.equals(policy.getGroup())));

        mediaFilterService.updatePoliciesOfDerivativeBitstreams(context, item, original);
        context.restoreAuthSystemState();

        Assert.assertTrue("TEXT bitstream should contain no resource policies",
                authorizeService.getPolicies(context, text).isEmpty());
        Assert.assertTrue("TEXT bundle should contain no resource policies",
                authorizeService.getPolicies(context, textBundle).isEmpty());
    }

    @Test
    public void testRestrictedBundleBitstreamAddedWhileWithdrawn() throws Exception {
        context.turnOffAuthorisationSystem();
        // A withdrawn item is not archived, but a restricted bundle added to it must still get no policies,
        // otherwise it is public once the item is reinstated.
        Item item = ItemBuilder.createItem(context, collection)
                .withTitle("Withdrawn item with a license added")
                .withdrawn()
                .build();
        Bundle originalBundle = BundleBuilder.createBundle(context, item).withName("ORIGINAL").build();
        Bundle licenseBundle = BundleBuilder.createBundle(context, item).withName("LICENSE").build();
        Bitstream licenseBitstream = BitstreamBuilder.createBitstream(context, licenseBundle,
                IOUtils.toInputStream("TEST LICENCE", CharEncoding.UTF_8)).build();

        itemService.reinstate(context, context.reloadEntity(item));
        context.restoreAuthSystemState();

        // Query the policies from the database: the in-memory policy list of a DSpaceObject is not updated
        // when policies are added or removed.
        Assert.assertFalse("Reinstated item's ORIGINAL bundle should be readable again",
                authorizeService.getPoliciesActionFilter(context, originalBundle, Constants.READ).isEmpty());
        Assert.assertTrue("Reinstated item's license bundle should have NO policies",
                authorizeService.getPolicies(context, licenseBundle).isEmpty());
        Assert.assertTrue("Reinstated item's license bitstream should have NO policies",
                authorizeService.getPolicies(context, licenseBitstream).isEmpty());
    }

    @Test
    public void testRestrictedBundleWithdrawnBeforeRestrictionStaysAdminOnlyOnReinstate() throws Exception {
        context.turnOffAuthorisationSystem();
        Item item = ItemBuilder.createItem(context, collection)
                .withTitle("Item withdrawn while its license was still public")
                .inArchive()
                .build();
        Bundle licenseBundle = BundleBuilder.createBundle(context, item).withName("LICENSE").build();
        Bitstream licenseBitstream = BitstreamBuilder.createBitstream(context, licenseBundle,
                IOUtils.toInputStream("TEST LICENCE", CharEncoding.UTF_8)).build();
        // The anonymous READ policies a LICENSE bundle got before the bundle was restricted
        Group anonymous = groupService.findByName(context, Group.ANONYMOUS);
        authorizeService.addPolicy(context, licenseBundle, Constants.READ, anonymous);
        authorizeService.addPolicy(context, licenseBitstream, Constants.READ, anonymous);

        itemService.withdraw(context, item);
        itemService.reinstate(context, item);
        context.restoreAuthSystemState();

        Assert.assertTrue("Reinstated item's license bundle should have NO policies",
                authorizeService.getPolicies(context, licenseBundle).isEmpty());
        Assert.assertTrue("Reinstated item's license bitstream should have NO policies",
                authorizeService.getPolicies(context, licenseBitstream).isEmpty());
    }

    @Test
    public void testRestrictedTextIsIndexedWhenNonAdminReindexes() throws Exception {
        context.turnOffAuthorisationSystem();
        Item item = ItemBuilder.createItem(context, collection)
                .withTitle("Archived item with extracted text")
                .inArchive()
                .build();
        Bitstream source = BitstreamBuilder.createBitstream(context, item,
                IOUtils.toInputStream("source", CharEncoding.UTF_8))
                .withName("source.pdf").build();
        Bundle textBundle = BundleBuilder.createBundle(context, item).withName("TEXT").build();
        Bitstream text = BitstreamBuilder.createBitstream(context, textBundle,
                IOUtils.toInputStream("restrictedfulltextword", CharEncoding.UTF_8))
                .withName("source.pdf.txt").build();
        recordSourceChecksum(text, source);
        // A user with WRITE on the item (e.g. allowed to edit metadata) is not allowed to read the admin-only TEXT
        ResourcePolicyBuilder.createResourcePolicy(context, eperson, null)
                .withDspaceObject(item).withAction(Constants.WRITE).build();
        context.restoreAuthSystemState();

        // The edit is reindexed with the editor's context, so the authorization system is on.
        context.setCurrentUser(eperson);
        item = context.reloadEntity(item);
        itemService.addMetadata(context, item, "dc", "description", null, null, "edited by a non-admin");
        itemService.update(context, item);
        context.commit();

        String fullText = String.valueOf(getIndexedItem(item).getFieldValues("fulltext"));
        Assert.assertTrue("The extracted text should be indexed, but was: " + fullText,
                fullText.contains("restrictedfulltextword"));
    }

    @Test
    public void testRestrictedTextOfBothVersionsIsIndexedWhenNonAdminDepositsNewVersion() throws Exception {
        context.turnOffAuthorisationSystem();
        Item item = ItemBuilder.createItem(context, collection)
                .withTitle("Archived item with extracted text, versioned")
                .inArchive()
                .build();
        Bitstream source = BitstreamBuilder.createBitstream(context, item,
                IOUtils.toInputStream("source", CharEncoding.UTF_8))
                .withName("source.pdf").build();
        Bundle textBundle = BundleBuilder.createBundle(context, item).withName("TEXT").build();
        Bitstream text = BitstreamBuilder.createBitstream(context, textBundle,
                IOUtils.toInputStream("versionedfulltextword", CharEncoding.UTF_8))
                .withName("source.pdf.txt").build();
        recordSourceChecksum(text, source);
        context.restoreAuthSystemState();
        context.commit();

        // A submitter or reviewer creates and deposits the new version, so both versions are reindexed
        // with that user's context and the authorization system on.
        context.setCurrentUser(eperson);
        context.turnOffAuthorisationSystem();
        Version version = VersionBuilder.createVersion(context, context.reloadEntity(item), "new version").build();
        Item newItem = version.getItem();
        installItemService.installItem(context, workspaceItemService.findByItem(context, newItem));
        context.restoreAuthSystemState();
        context.commit();

        SolrDocument oldDocument = getIndexedItem(item);
        Assert.assertEquals("The old version should have been reindexed",
                Boolean.FALSE, oldDocument.getFirstValue("latestVersion"));
        String oldFullText = String.valueOf(oldDocument.getFieldValues("fulltext"));
        Assert.assertTrue("The old version's text should be indexed, but was: " + oldFullText,
                oldFullText.contains("versionedfulltextword"));
        String newFullText = String.valueOf(getIndexedItem(newItem).getFieldValues("fulltext"));
        Assert.assertTrue("The new version's text should be indexed, but was: " + newFullText,
                newFullText.contains("versionedfulltextword"));
    }

    @Test
    public void testRestrictedTextOfReplacedFileIsNotIndexed() throws Exception {
        context.turnOffAuthorisationSystem();
        Item item = ItemBuilder.createItem(context, collection)
                .withTitle("Archived item whose restricted file is replaced")
                .inArchive()
                .build();
        Bitstream restrictedSource = BitstreamBuilder.createBitstream(context, item,
                IOUtils.toInputStream("restricted source", CharEncoding.UTF_8))
                .withName("report.pdf").build();
        authorizeService.removeAllPolicies(context, restrictedSource);
        Bundle textBundle = BundleBuilder.createBundle(context, item).withName("TEXT").build();
        Bitstream text = BitstreamBuilder.createBitstream(context, textBundle,
                IOUtils.toInputStream("replacedrestrictedword", CharEncoding.UTF_8))
                .withName("report.pdf.txt").build();
        recordSourceChecksum(text, restrictedSource);
        context.restoreAuthSystemState();
        context.commit();
        String fullText = String.valueOf(getIndexedItem(item).getFieldValues("fulltext"));
        Assert.assertFalse("The text of a restricted file should not be indexed, but was: " + fullText,
                fullText.contains("replacedrestrictedword"));

        // The restricted file is replaced by a public file with the same name, e.g. a redacted version. Its old
        // extracted text stays in TEXT until the media filter runs again.
        context.turnOffAuthorisationSystem();
        bitstreamService.delete(context, context.reloadEntity(restrictedSource));
        BitstreamBuilder.createBitstream(context, context.reloadEntity(item),
                IOUtils.toInputStream("public redacted source", CharEncoding.UTF_8))
                .withName("report.pdf").build();
        context.restoreAuthSystemState();
        context.commit();

        fullText = String.valueOf(getIndexedItem(item).getFieldValues("fulltext"));
        Assert.assertFalse("The text extracted from the replaced restricted file should not be indexed, but was: "
                + fullText, fullText.contains("replacedrestrictedword"));
    }

    @Test
    public void testMediaFilterReplacesTextOfReplacedFileWithoutForce() throws Exception {
        context.turnOffAuthorisationSystem();
        Item item = ItemBuilder.createItem(context, collection)
                .withTitle("Archived item whose restricted file is replaced, then filtered")
                .inArchive()
                .build();
        Bitstream restrictedSource = BitstreamBuilder.createBitstream(context, item,
                IOUtils.toInputStream("restrictedoriginalword", CharEncoding.UTF_8))
                .withName("report.txt").guessFormat().build();
        authorizeService.removeAllPolicies(context, restrictedSource);
        context.restoreAuthSystemState();
        runDSpaceScript("filter-media", "-i", item.getHandle());

        context.turnOffAuthorisationSystem();
        bitstreamService.delete(context, context.reloadEntity(restrictedSource));
        Bitstream publicSource = BitstreamBuilder.createBitstream(context, context.reloadEntity(item),
                IOUtils.toInputStream("publicredactedword", CharEncoding.UTF_8))
                .withName("report.txt").guessFormat().build();
        context.restoreAuthSystemState();
        context.commit();

        // The regular run, without -f, must not keep the text of the replaced file just because a text with
        // the derived name exists.
        runDSpaceScript("filter-media", "-i", item.getHandle());

        String fullText = String.valueOf(getIndexedItem(item).getFieldValues("fulltext"));
        Assert.assertTrue("The text of the new file should be indexed, but was: " + fullText,
                fullText.contains("publicredactedword"));
        Assert.assertFalse("The text of the replaced file should be gone, but was: " + fullText,
                fullText.contains("restrictedoriginalword"));
        List<Bitstream> texts = getTextBitstreams(item, "report.txt.txt");
        Assert.assertEquals("Only the new text should be left", 1, texts.size());
        Assert.assertEquals(publicSource.getChecksumAlgorithm() + ":" + publicSource.getChecksum(),
                getRecordedSourceChecksum(texts.get(0)));

        // Text that belongs to the current file is not extracted again
        runDSpaceScript("filter-media", "-i", item.getHandle());
        Assert.assertEquals(texts.get(0).getID(), getTextBitstreams(item, "report.txt.txt").get(0).getID());
    }

    @Test
    public void testMediaFilterRemovesOnlyStaleTextNextToSameNamedUpload() throws Exception {
        context.turnOffAuthorisationSystem();
        Item item = ItemBuilder.createItem(context, collection)
                .withTitle("Archived item with extracted and uploaded text of the same name")
                .inArchive()
                .build();
        Bitstream source = BitstreamBuilder.createBitstream(context, item,
                IOUtils.toInputStream("original scan", CharEncoding.UTF_8))
                .withName("scan.txt").guessFormat().build();
        context.restoreAuthSystemState();
        context.commit();

        runDSpaceScript("filter-media", "-i", item.getHandle());
        Bitstream extracted = getTextBitstreams(item, "scan.txt.txt").get(0);
        Assert.assertNotNull(getRecordedSourceChecksum(extracted));

        context.turnOffAuthorisationSystem();
        bitstreamService.delete(context, context.reloadEntity(source));
        Item reloadedItem = context.reloadEntity(item);
        BitstreamBuilder.createBitstream(context, reloadedItem,
                IOUtils.toInputStream("replacement scan", CharEncoding.UTF_8))
                .withName("scan.txt").guessFormat().build();
        Bitstream uploaded = BitstreamBuilder.createBitstream(context, reloadedItem,
                IOUtils.toInputStream("corrected OCR text", CharEncoding.UTF_8), "TEXT")
                .withName("scan.txt.txt").build();
        context.restoreAuthSystemState();
        context.commit();

        runDSpaceScript("filter-media", "-i", item.getHandle());

        List<Bitstream> texts = getTextBitstreams(item, "scan.txt.txt");
        Assert.assertEquals("Only the uploaded text should be left", 1, texts.size());
        Assert.assertEquals(uploaded.getID(), texts.get(0).getID());
        Assert.assertNotEquals(extracted.getID(), texts.get(0).getID());
    }

    @Test
    public void testMediaFilterKeepsUploadedTextWithUnrelatedIsFormatOf() throws Exception {
        context.turnOffAuthorisationSystem();
        Item item = ItemBuilder.createItem(context, collection)
                .withTitle("Archived item with uploaded OCR text linked to a scan")
                .inArchive()
                .build();
        BitstreamBuilder.createBitstream(context, item, IOUtils.toInputStream("scan", CharEncoding.UTF_8))
                .withName("scan.txt").guessFormat().build();
        Bitstream uploaded = BitstreamBuilder.createBitstream(context, item,
                IOUtils.toInputStream("uploaded OCR text", CharEncoding.UTF_8), "TEXT")
                .withName("scan.txt.txt")
                .withMetadata("dc", "relation", "isformatof", null, "https://example.org/ocr/scan")
                .build();
        context.restoreAuthSystemState();
        context.commit();

        runDSpaceScript("filter-media", "-i", item.getHandle());

        Assert.assertEquals(uploaded.getID(), getTextBitstreams(item, "scan.txt.txt").get(0).getID());
    }

    @Test
    public void testMediaFilterKeepsLegacyTextWithoutReadWhenTextIsNotRestricted() throws Exception {
        ConfigurationService configurationService = DSpaceServicesFactory.getInstance().getConfigurationService();
        configurationService.setProperty("core.authorization.restricted-bundle", new String[] {"LICENSE", "SWORD"});

        context.turnOffAuthorisationSystem();
        Item item = ItemBuilder.createItem(context, collection)
                .withTitle("Archived item with legacy extracted text without READ policies")
                .inArchive()
                .build();
        BitstreamBuilder.createBitstream(context, item, IOUtils.toInputStream("source", CharEncoding.UTF_8))
                .withName("legacy.txt").guessFormat().build();
        Bitstream legacy = BitstreamBuilder.createBitstream(context, item,
                IOUtils.toInputStream("legacy filter output", CharEncoding.UTF_8), "TEXT")
                .withName("legacy.txt.txt").build();
        legacy.setSource(context, "Written by FormatFilter org.dspace.app.mediafilter.TikaTextExtractionFilter");
        bitstreamService.update(context, legacy);
        authorizeService.removeAllPolicies(context, legacy);
        context.restoreAuthSystemState();
        context.commit();

        runDSpaceScript("filter-media", "-i", item.getHandle());

        Assert.assertEquals(legacy.getID(), getTextBitstreams(item, "legacy.txt.txt").get(0).getID());
    }

    @Test
    public void testMediaFilterKeepsTextItDidNotWriteOrThatHasPolicies() throws Exception {
        context.turnOffAuthorisationSystem();
        Item item = ItemBuilder.createItem(context, collection)
                .withTitle("Archived item with text from different origins")
                .inArchive()
                .build();
        for (String name : new String[] {"uploaded.txt", "older.txt", "versioned.txt"}) {
            BitstreamBuilder.createBitstream(context, item, IOUtils.toInputStream("source " + name,
                    CharEncoding.UTF_8)).withName(name).guessFormat().build();
        }
        Bundle textBundle = BundleBuilder.createBundle(context, item).withName("TEXT").build();
        // Admin-only text the media filter did not write, e.g. uploaded OCR text: must not be overwritten
        Bitstream uploaded = BitstreamBuilder.createBitstream(context, textBundle,
                IOUtils.toInputStream("uploaded ocr text", CharEncoding.UTF_8)).withName("uploaded.txt.txt").build();
        // Filter output from before TEXT was restricted, still with its own READ policy: left alone, as before
        Bitstream older = BitstreamBuilder.createBitstream(context, textBundle,
                IOUtils.toInputStream("older filter output", CharEncoding.UTF_8)).withName("older.txt.txt").build();
        older.setSource(context, "Written by FormatFilter org.dspace.app.mediafilter.TikaTextExtractionFilter");
        authorizeService.addPolicy(context, older, Constants.READ, groupService.findByName(context, Group.ANONYMOUS));
        // Admin-only filter output without a source checksum, e.g. copied by versioning: extracted again
        Bitstream versioned = BitstreamBuilder.createBitstream(context, textBundle,
                IOUtils.toInputStream("versioned filter output", CharEncoding.UTF_8))
                .withName("versioned.txt.txt").build();
        versioned.setSource(context, "Written by FormatFilter org.dspace.app.mediafilter.TikaTextExtractionFilter");
        bitstreamService.update(context, older);
        bitstreamService.update(context, versioned);
        context.restoreAuthSystemState();
        context.commit();

        runDSpaceScript("filter-media", "-i", item.getHandle());

        Assert.assertEquals(uploaded.getID(), getTextBitstreams(item, "uploaded.txt.txt").get(0).getID());
        Assert.assertEquals(older.getID(), getTextBitstreams(item, "older.txt.txt").get(0).getID());
        List<Bitstream> regenerated = getTextBitstreams(item, "versioned.txt.txt");
        Assert.assertEquals(1, regenerated.size());
        Assert.assertNotEquals(versioned.getID(), regenerated.get(0).getID());
        Assert.assertNotNull(getRecordedSourceChecksum(regenerated.get(0)));
    }

    @Test
    public void testMediaFilterRemovesTextOfReplacedFileWhenNewFileYieldsNoText() throws Exception {
        context.turnOffAuthorisationSystem();
        Item item = ItemBuilder.createItem(context, collection)
                .withTitle("Archived item whose restricted file is replaced by a file without text")
                .inArchive()
                .build();
        Bitstream restrictedSource = BitstreamBuilder.createBitstream(context, item,
                IOUtils.toInputStream("restrictedoriginalword", CharEncoding.UTF_8))
                .withName("scan.txt").guessFormat().build();
        authorizeService.removeAllPolicies(context, restrictedSource);
        context.restoreAuthSystemState();
        runDSpaceScript("filter-media", "-i", item.getHandle());
        Assert.assertEquals(1, getTextBitstreams(item, "scan.txt.txt").size());

        // e.g. a redacted version that is an image only; here an empty file, on which the text filter fails
        context.turnOffAuthorisationSystem();
        bitstreamService.delete(context, context.reloadEntity(restrictedSource));
        BitstreamBuilder.createBitstream(context, context.reloadEntity(item),
                IOUtils.toInputStream("", CharEncoding.UTF_8))
                .withName("scan.txt").guessFormat().build();
        context.restoreAuthSystemState();
        context.commit();
        runDSpaceScript("filter-media", "-i", item.getHandle());

        Assert.assertTrue("The text of the replaced file should be removed",
                getTextBitstreams(item, "scan.txt.txt").isEmpty());
    }

    private List<Bitstream> getTextBitstreams(Item item, String name) throws Exception {
        // The media filter script works in its own context; start a new transaction to see its changes
        context.commit();
        List<Bitstream> texts = new ArrayList<>();
        for (Bundle bundle : itemService.getBundles(itemService.find(context, item.getID()), "TEXT")) {
            for (Bitstream bitstream : bundle.getBitstreams()) {
                if (name.equals(bitstream.getName())) {
                    texts.add(bitstream);
                }
            }
        }
        return texts;
    }

    private String getRecordedSourceChecksum(Bitstream text) {
        return bitstreamService.getMetadataFirstValue(text, "dc", "relation", "isformatof", Item.ANY);
    }

    // What the media filter records on the text it extracts, so that the text can be tied to its source file
    private void recordSourceChecksum(Bitstream text, Bitstream source) throws Exception {
        text.setSource(context, "Written by FormatFilter org.dspace.app.mediafilter.TikaTextExtractionFilter");
        bitstreamService.addMetadata(context, text, "dc", "relation", "isformatof", null,
                source.getChecksumAlgorithm() + ":" + source.getChecksum());
        bitstreamService.update(context, text);
    }

    private SolrDocument getIndexedItem(Item item) throws Exception {
        MockSolrSearchCore solrSearchCore = DSpaceServicesFactory.getInstance().getServiceManager()
                .getServiceByName(null, MockSolrSearchCore.class);
        SolrDocumentList documents = solrSearchCore.getSolr()
                .query(new SolrQuery("search.resourceid:" + item.getID())).getResults();
        Assert.assertEquals(1, documents.size());
        return documents.get(0);
    }
}
