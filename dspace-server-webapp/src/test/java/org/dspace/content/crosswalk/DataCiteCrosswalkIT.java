/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.content.crosswalk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.List;

import org.dspace.AbstractIntegrationTestWithDatabase;
import org.dspace.builder.CollectionBuilder;
import org.dspace.builder.CommunityBuilder;
import org.dspace.builder.ItemBuilder;
import org.dspace.content.Collection;
import org.dspace.content.Item;
import org.dspace.content.authority.Choices;
import org.dspace.content.authority.factory.ContentAuthorityServiceFactory;
import org.dspace.content.authority.service.MetadataAuthorityService;
import org.dspace.core.factory.CoreServiceFactory;
import org.dspace.services.ConfigurationService;
import org.dspace.services.factory.DSpaceServicesFactory;
import org.jdom2.Element;
import org.jdom2.Namespace;
import org.junit.Before;
import org.junit.Test;

/**
 * CLARIN: the DataCite service refuses metadata that do not match its schema, see DIM2DataCite.xsl.
 * The stylesheet is XSLT 2.0. It needs Saxon, which is here but not in the tests of dspace-api.
 */
public class DataCiteCrosswalkIT extends AbstractIntegrationTestWithDatabase {

    private static final Namespace DATACITE = Namespace.getNamespace("http://datacite.org/schema/kernel-4");

    private Collection collection;

    @Before
    @Override
    public void setUp() throws Exception {
        super.setUp();
        context.turnOffAuthorisationSystem();
        parentCommunity = CommunityBuilder.createCommunity(context).build();
        collection = CollectionBuilder.createCollection(context, parentCommunity).build();
        context.restoreAuthSystemState();
    }

    @Test
    public void itemWithoutTypeHasOneResourceType() throws Exception {
        assertResourceType(disseminate(item()), "Other", "(:unav) unknown");
    }

    @Test
    public void clarinTypeIsOther() throws Exception {
        assertResourceType(disseminate(item().withType("toolService")), "Other", "toolService");
    }

    @Test
    public void typeOutsideOfTheDataCiteListIsOther() throws Exception {
        assertResourceType(disseminate(item().withType("teachingMaterials")), "Other", "teachingMaterials");
    }

    @Test
    public void typeFromTheDataCiteListStays() throws Exception {
        assertResourceType(disseminate(item().withType("Dataset;speech")), "Dataset", "speech");
    }

    @Test
    public void authorPickedFromOrcidHasTheOrcidId() throws Exception {
        ConfigurationService configurationService = DSpaceServicesFactory.getInstance().getConfigurationService();
        MetadataAuthorityService metadataAuthorityService =
            ContentAuthorityServiceFactory.getInstance().getMetadataAuthorityService();
        String controlled = configurationService.getProperty("authority.controlled.dc.contributor.author");
        configurationService.setProperty("authority.controlled.dc.contributor.author", "true");
        metadataAuthorityService.clearCache();
        try {
            Element resource = disseminate(item()
                .withAuthor("Carberry, Josiah", "0000-0002-1825-0097", Choices.CF_ACCEPTED)
                .withAuthor("Novak, Jan", "0000-0001-5109-3700", Choices.CF_UNCERTAIN)
                .withAuthor("Doe, Jane", "7b9c4a3e-0c1f-4a55-9d3b-2f1f5f3f9c11", Choices.CF_ACCEPTED));

            List<Element> creators = resource.getChild("creators", DATACITE).getChildren("creator", DATACITE);
            assertEquals(3, creators.size());
            assertEquals("https://orcid.org/0000-0002-1825-0097",
                creators.get(0).getChildText("nameIdentifier", DATACITE));
            assertNull(creators.get(1).getChild("nameIdentifier", DATACITE));
            assertNull(creators.get(2).getChild("nameIdentifier", DATACITE));
        } finally {
            configurationService.setProperty("authority.controlled.dc.contributor.author", controlled);
            metadataAuthorityService.clearCache();
        }
    }

    private ItemBuilder item() {
        context.turnOffAuthorisationSystem();
        return ItemBuilder.createItem(context, collection).withTitle("Test item");
    }

    private Element disseminate(ItemBuilder builder) throws Exception {
        Item item = builder.build();
        context.restoreAuthSystemState();
        DisseminationCrosswalk crosswalk = (DisseminationCrosswalk) CoreServiceFactory.getInstance().getPluginService()
            .getNamedPlugin(DisseminationCrosswalk.class, "DataCite");
        return crosswalk.disseminateElement(context, item);
    }

    private void assertResourceType(Element resource, String general, String value) {
        List<Element> types = resource.getChildren("resourceType", DATACITE);
        assertEquals(1, types.size());
        assertEquals(general, types.get(0).getAttributeValue("resourceTypeGeneral"));
        assertEquals(value, types.get(0).getText());
    }
}
