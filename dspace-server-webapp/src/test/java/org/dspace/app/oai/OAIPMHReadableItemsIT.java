/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.oai;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.apache.solr.client.solrj.SolrClient;
import org.dspace.app.rest.test.AbstractControllerIntegrationTest;
import org.dspace.authorize.factory.AuthorizeServiceFactory;
import org.dspace.authorize.service.AuthorizeService;
import org.dspace.builder.CollectionBuilder;
import org.dspace.builder.CommunityBuilder;
import org.dspace.builder.ItemBuilder;
import org.dspace.content.Collection;
import org.dspace.content.Item;
import org.dspace.content.service.ItemService;
import org.dspace.core.Context;
import org.dspace.solr.MockSolrServer;
import org.dspace.xoai.app.XOAI;
import org.dspace.xoai.services.api.cache.XOAICacheService;
import org.dspace.xoai.services.api.xoai.ItemRepositoryResolver;
import org.dspace.xoai.services.impl.solr.DSpaceSolrServerResolver;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.AutowireCapableBeanFactory;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Every OAI-PMH context publishes the metadata of the items that Anonymous can read.
 */
@TestPropertySource(properties = {"oai.enabled = true"})
public class OAIPMHReadableItemsIT extends AbstractControllerIntegrationTest {

    // Turns the stored OAI answers off
    @MockBean
    private XOAICacheService xoaiCacheService;

    @Autowired
    private ItemService itemService;

    @Autowired
    private ItemRepositoryResolver itemRepositoryResolver;

    @Autowired
    private AutowireCapableBeanFactory beanFactory;

    private final AuthorizeService authorizeService = AuthorizeServiceFactory.getInstance().getAuthorizeService();

    private MockSolrServer mockOAISolr;
    private Collection collection;

    @Before
    public void setUpOAI() throws Exception {
        mockOAISolr = new MockSolrServer("oai");
        useSolr(mockOAISolr.getSolrServer());

        context.turnOffAuthorisationSystem();
        parentCommunity = CommunityBuilder.createCommunity(context).withName("Parent Community").build();
        collection = CollectionBuilder.createCollection(context, parentCommunity).withName("Collection").build();
        createItem("Public item");
        authorizeService.removeAllPolicies(context, createItem("Restricted item"));
        itemService.withdraw(context, createItem("Withdrawn item"));
        context.restoreAuthSystemState();
        context.commit();

        XOAI indexer = new XOAI(new Context(), false, false);
        beanFactory.autowireBean(indexer);
        indexer.index();
    }

    @After
    public void tearDownOAI() throws Exception {
        useSolr(null);
        mockOAISolr.destroy();
    }

    @Test
    public void requestContextHasReadableItems() throws Exception {
        assertOnlyPublicItem("request");
    }

    @Test
    public void openaireContextHasReadableItems() throws Exception {
        assertOnlyPublicItem("openaire");
    }

    @Test
    public void openaireDataContextHasReadableItems() throws Exception {
        assertOnlyPublicItem("openaire_data");
    }

    @Test
    public void withdrawnItemIsADeletedRecordInEveryContext() throws Exception {
        for (String oaiContext : new String[] {"request", "openaire", "openaire_data"}) {
            String records = listRecords(oaiContext);
            assertThat(oaiContext, records, allOf(containsString("status=\"deleted\""),
                    not(containsString("Withdrawn item"))));
        }
    }

    private String listRecords(String oaiContext) throws Exception {
        return getClient().perform(get("/oai/" + oaiContext)
                        .param("verb", "ListRecords").param("metadataPrefix", "oai_dc"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private void assertOnlyPublicItem(String oaiContext) throws Exception {
        String records = listRecords(oaiContext);

        assertThat(records, allOf(containsString("Public item"), not(containsString("Restricted item"))));
    }

    private Item createItem(String title) throws Exception {
        Item item = ItemBuilder.createItem(context, collection)
                .withTitle(title)
                .withAuthor("Doe, Jane")
                .withType("info:eu-repo/semantics/article")
                .build();
        // The field has an authority in the test configuration, so give the value without one
        itemService.addMetadata(context, item, "dc", "relation", null, null,
                "info:eu-repo/grantAgreement/EC/H2020/101000123", null, -1);
        return item;
    }

    private void useSolr(SolrClient client) {
        ReflectionTestUtils.setField(DSpaceSolrServerResolver.class, "server", client);
        ReflectionTestUtils.setField(itemRepositoryResolver, "itemRepository", null);
    }
}
