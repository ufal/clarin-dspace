/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.rest;

import static org.dspace.content.clarin.ClarinLicense.Confirmation;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;

import org.apache.commons.io.IOUtils;
import org.dspace.app.rest.test.AbstractControllerIntegrationTest;
import org.dspace.authorize.service.AuthorizeService;
import org.dspace.builder.BitstreamBuilder;
import org.dspace.builder.ClarinLicenseBuilder;
import org.dspace.builder.ClarinLicenseLabelBuilder;
import org.dspace.builder.ClarinLicenseResourceMappingBuilder;
import org.dspace.builder.CollectionBuilder;
import org.dspace.builder.CommunityBuilder;
import org.dspace.builder.ItemBuilder;
import org.dspace.content.Bitstream;
import org.dspace.content.Collection;
import org.dspace.content.Item;
import org.dspace.content.clarin.ClarinLicense;
import org.dspace.content.clarin.ClarinLicenseLabel;
import org.dspace.content.clarin.ClarinLicenseResourceMapping;
import org.dspace.content.service.clarin.ClarinLicenseLabelService;
import org.dspace.content.service.clarin.ClarinLicenseResourceMappingService;
import org.dspace.content.service.clarin.ClarinLicenseService;
import org.dspace.core.Constants;
import org.dspace.eperson.Group;
import org.dspace.eperson.service.GroupService;
import org.dspace.services.ConfigurationService;
import org.junit.Before;
import org.junit.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Files generated from a licensed ORIGINAL file (extracted text, thumbnails) are downloadable only under the license
 * of their ORIGINAL source file.
 */
public class ClarinDerivativeLicenseIT extends AbstractControllerIntegrationTest {

    @Autowired
    private ClarinLicenseService clarinLicenseService;
    @Autowired
    private ClarinLicenseLabelService clarinLicenseLabelService;
    @Autowired
    private ClarinLicenseResourceMappingService clarinLicenseResourceMappingService;
    @Autowired
    private ConfigurationService configurationService;
    @Autowired
    private AuthorizeService authorizeService;
    @Autowired
    private GroupService groupService;

    private Item item;
    private ClarinLicenseLabel label;

    @Before
    public void createItem() throws Exception {
        context.turnOffAuthorisationSystem();
        parentCommunity = CommunityBuilder.createCommunity(context).build();
        Collection col = CollectionBuilder.createCollection(context, parentCommunity).build();
        item = ItemBuilder.createItem(context, col).withTitle("Licensed item").build();
        label = ClarinLicenseLabelBuilder.createClarinLicenseLabel(context).build();
        label.setLabel("lbl");
        label.setExtended(false);
        label.setTitle("Test Title");
        clarinLicenseLabelService.update(context, label);
        context.restoreAuthSystemState();
    }

    @Test
    public void textAndThumbnailOfLicensedFileNeedTheLicense() throws Exception {
        context.turnOffAuthorisationSystem();
        Bitstream original = file("ORIGINAL", "data.pdf");
        license(original, Confirmation.ASK_ONLY_ONCE, "Login license");
        Bitstream text = file("TEXT", "data.pdf.txt");
        Bitstream thumbnail = file("THUMBNAIL", "data.pdf.jpg");
        context.restoreAuthSystemState();

        // the ORIGINAL file needs the license (existing behaviour, control)
        getClient().perform(get(content(original))).andExpect(status().isUnauthorized());
        // so do the files generated from it
        getClient().perform(get(content(text))).andExpect(status().isUnauthorized());
        getClient().perform(get(content(thumbnail))).andExpect(status().isUnauthorized());

        // an administrator is not subject to the license
        String adminToken = getAuthToken(admin.getEmail(), password);
        getClient(adminToken).perform(get(content(text))).andExpect(status().isOk());
        getClient(adminToken).perform(get(content(thumbnail))).andExpect(status().isOk());
    }

    @Test
    public void derivativeOfUnlicensedFileInMixedItemStaysOpen() throws Exception {
        context.turnOffAuthorisationSystem();
        file("ORIGINAL", "free.pdf");
        Bitstream gated = file("ORIGINAL", "gated.pdf");
        license(gated, Confirmation.ASK_ALWAYS, "Always license");
        Bitstream freeText = file("TEXT", "free.pdf.txt");
        Bitstream gatedText = file("TEXT", "gated.pdf.txt");
        context.restoreAuthSystemState();

        getClient().perform(get(content(freeText))).andExpect(status().isOk());
        getClient().perform(get(content(gatedText))).andExpect(status().isUnauthorized());
    }

    @Test
    public void derivativeOfUnknownSourceGetsTheStrictestLicenseOfTheItem() throws Exception {
        context.turnOffAuthorisationSystem();
        Bitstream open = file("ORIGINAL", "open.pdf");
        license(open, Confirmation.NOT_REQUIRED, "Open license");
        Bitstream gated = file("ORIGINAL", "gated.pdf");
        license(gated, Confirmation.ASK_ONLY_ONCE, "Login license");
        Bitstream orphan = file("TEXT", "renamed.txt");
        context.restoreAuthSystemState();

        getClient().perform(get(content(orphan))).andExpect(status().isUnauthorized());
    }

    @Test
    public void derivativeOfOpenLicensedFileStaysOpen() throws Exception {
        context.turnOffAuthorisationSystem();
        Bitstream open = file("ORIGINAL", "open.pdf");
        license(open, Confirmation.NOT_REQUIRED, "Open license");
        Bitstream text = file("TEXT", "open.pdf.txt");
        context.restoreAuthSystemState();

        getClient().perform(get(content(text))).andExpect(status().isOk());
    }

    @Test
    public void derivativeBundlesCanBeConfigured() throws Exception {
        context.turnOffAuthorisationSystem();
        Bitstream original = file("ORIGINAL", "data.pdf");
        license(original, Confirmation.ASK_ONLY_ONCE, "Login license");
        Bitstream thumbnail = file("THUMBNAIL", "data.pdf.jpg");
        context.restoreAuthSystemState();

        configurationService.setProperty("clarin.license.derivative.bundles", "TEXT");
        try {
            getClient().perform(get(content(thumbnail))).andExpect(status().isOk());
        } finally {
            configurationService.setProperty("clarin.license.derivative.bundles", null);
        }
    }

    private Bitstream file(String bundle, String name) throws Exception {
        Bitstream bitstream = BitstreamBuilder.createBitstream(context, item, IOUtils.toInputStream(
                        "content of " + name, StandardCharsets.UTF_8), bundle)
                .withName(name)
                .build();
        if ("TEXT".equals(bundle)) {
            // New TEXT files are readable by administrators only (core.authorization.restricted-bundle). Text
            // extracted before that restriction is still readable by anyone, so the license is what protects it.
            authorizeService.addPolicy(context, bitstream, Constants.READ,
                    groupService.findByName(context, Group.ANONYMOUS));
        }
        return bitstream;
    }

    private void license(Bitstream bitstream, Confirmation confirmation, String name) throws Exception {
        ClarinLicense license = ClarinLicenseBuilder.createClarinLicense(context).build();
        license.setConfirmation(confirmation);
        license.setDefinition("Def " + name);
        license.setRequiredInfo("");
        license.setName(name);
        license.setLicenseLabels(new HashSet<>(List.of(label)));
        clarinLicenseService.update(context, license);
        // a new file gets the license of the other files of the item already
        clarinLicenseResourceMappingService.detachLicenses(context, bitstream);
        ClarinLicenseResourceMapping mapping =
                ClarinLicenseResourceMappingBuilder.createClarinLicenseResourceMapping(context).build();
        mapping.setLicense(license);
        mapping.setBitstream(bitstream);
        clarinLicenseResourceMappingService.update(context, mapping);
    }

    private static String content(Bitstream bitstream) {
        return "/api/core/bitstreams/" + bitstream.getID() + "/content";
    }
}
