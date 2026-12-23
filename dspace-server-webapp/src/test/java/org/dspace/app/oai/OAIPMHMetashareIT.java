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
import org.dspace.builder.CollectionBuilder;
import org.dspace.builder.CommunityBuilder;
import org.dspace.builder.ItemBuilder;
import org.dspace.content.Collection;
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
 * The META-SHARE format of OAI-PMH.
 */
@TestPropertySource(properties = {"oai.enabled = true"})
public class OAIPMHMetashareIT extends AbstractControllerIntegrationTest {

    // Turns the stored OAI answers off
    @MockBean
    private XOAICacheService xoaiCacheService;

    @Autowired
    private ItemRepositoryResolver itemRepositoryResolver;

    @Autowired
    private AutowireCapableBeanFactory beanFactory;

    private MockSolrServer mockOAISolr;
    private Collection collection;

    @Before
    public void setUpOAI() throws Exception {
        mockOAISolr = new MockSolrServer("oai");
        useSolr(mockOAISolr.getSolrServer());

        context.turnOffAuthorisationSystem();
        parentCommunity = CommunityBuilder.createCommunity(context).withName("Parent Community").build();
        collection = CollectionBuilder.createCollection(context, parentCommunity).withName("Collection").build();
        createItem("Czech corpus", "corpus", null);
        createItem("Old grammar", null, "languageDescription");
        // "annotated text" cannot be the name of an XML element
        createItem("Two types", "corpus", "annotated text");
        createItem("Old letters", "annotated text", null);
        context.restoreAuthSystemState();
        context.commit();

        XOAI indexer = new XOAI(context, false, false);
        beanFactory.autowireBean(indexer);
        indexer.index();
    }

    @After
    public void tearDownOAI() throws Exception {
        useSolr(null);
        mockOAISolr.destroy();
    }

    @Test
    public void metashareHasOnlyLanguageResources() throws Exception {
        String records = getClient().perform(get("/oai/request")
                        .param("verb", "ListRecords").param("metadataPrefix", "oai_metasharev2"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(records, allOf(containsString("Czech corpus"), containsString("Old grammar"),
                containsString("Two types"), not(containsString("Old letters"))));
    }

    private void createItem(String title, String type, String metashareType) {
        ItemBuilder builder = ItemBuilder.createItem(context, collection).withTitle(title);
        if (type != null) {
            builder.withType(type);
        }
        if (metashareType != null) {
            builder.withMetadata("metashare", "ResourceInfo#ContentInfo", "resourceType", metashareType);
        }
        builder.build();
    }

    private void useSolr(SolrClient client) {
        ReflectionTestUtils.setField(DSpaceSolrServerResolver.class, "server", client);
        ReflectionTestUtils.setField(itemRepositoryResolver, "itemRepository", null);
    }
}
