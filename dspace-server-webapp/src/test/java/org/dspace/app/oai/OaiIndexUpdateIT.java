/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.oai;

import static com.jayway.jsonpath.JsonPath.read;
import static org.dspace.app.rest.matcher.MetadataMatcher.matchMetadata;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.data.rest.webmvc.RestMediaTypes.TEXT_URI_LIST_VALUE;
import static org.springframework.http.MediaType.parseMediaType;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.ws.rs.core.MediaType;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.pool2.KeyedObjectPool;
import org.apache.solr.client.solrj.SolrClient;
import org.apache.solr.client.solrj.SolrQuery;
import org.apache.solr.common.SolrException;
import org.dspace.app.rest.model.ResourcePolicyRest;
import org.dspace.app.rest.model.patch.ReplaceOperation;
import org.dspace.app.rest.test.AbstractControllerIntegrationTest;
import org.dspace.authorize.ResourcePolicy;
import org.dspace.authorize.factory.AuthorizeServiceFactory;
import org.dspace.authorize.service.AuthorizeService;
import org.dspace.builder.BitstreamBuilder;
import org.dspace.builder.ClarinLicenseBuilder;
import org.dspace.builder.ClarinLicenseLabelBuilder;
import org.dspace.builder.CollectionBuilder;
import org.dspace.builder.CommunityBuilder;
import org.dspace.builder.ItemBuilder;
import org.dspace.builder.ProcessBuilder;
import org.dspace.builder.WorkspaceItemBuilder;
import org.dspace.content.Bitstream;
import org.dspace.content.BitstreamFormat;
import org.dspace.content.Collection;
import org.dspace.content.DSpaceObject;
import org.dspace.content.Item;
import org.dspace.content.clarin.ClarinLicense;
import org.dspace.content.clarin.ClarinLicenseLabel;
import org.dspace.content.service.BitstreamFormatService;
import org.dspace.content.service.CollectionService;
import org.dspace.content.service.ItemService;
import org.dspace.content.service.clarin.ClarinLicenseLabelService;
import org.dspace.content.service.clarin.ClarinLicenseService;
import org.dspace.core.Constants;
import org.dspace.core.Context;
import org.dspace.eperson.Group;
import org.dspace.eperson.factory.EPersonServiceFactory;
import org.dspace.eperson.service.GroupService;
import org.dspace.event.Event;
import org.dspace.event.factory.EventServiceFactory;
import org.dspace.handle.factory.HandleServiceFactory;
import org.dspace.handle.service.HandleService;
import org.dspace.services.ConfigurationService;
import org.dspace.solr.MockSolrServer;
import org.dspace.xoai.app.XOAI;
import org.dspace.xoai.data.DSpaceItem;
import org.dspace.xoai.services.api.cache.XOAICacheService;
import org.dspace.xoai.services.api.cache.XOAILastCompilationCacheService;
import org.dspace.xoai.services.api.xoai.ItemRepositoryResolver;
import org.dspace.xoai.services.impl.solr.DSpaceSolrServerResolver;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.AutowireCapableBeanFactory;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * The OAI index and the stored OAI answers follow every change of an item, without a run of
 * {@code dspace oai import}.
 */
@TestPropertySource(properties = {"oai.enabled = true"})
public class OaiIndexUpdateIT extends AbstractControllerIntegrationTest {

    private static final String TITLE = "Item that OAI follows";
    private static final String CONSUMERS = "event.dispatcher.default.consumers";

    @Autowired
    private CollectionService collectionService;

    @Autowired
    private ItemService itemService;

    @Autowired
    private BitstreamFormatService bitstreamFormatService;

    @Autowired
    private ClarinLicenseService clarinLicenseService;

    @Autowired
    private ClarinLicenseLabelService clarinLicenseLabelService;

    @Autowired
    private ConfigurationService configurationService;

    @Autowired
    private ItemRepositoryResolver itemRepositoryResolver;

    @Autowired
    private AutowireCapableBeanFactory beanFactory;

    private final AuthorizeService authorizeService = AuthorizeServiceFactory.getInstance().getAuthorizeService();
    private final GroupService groupService = EPersonServiceFactory.getInstance().getGroupService();
    private final HandleService handleService = HandleServiceFactory.getInstance().getHandleService();

    private MockSolrServer mockOAISolr;
    private Collection collection;
    private Item item;
    private Bitstream bitstream;
    private String adminToken;

    @Override
    @Before
    public void setUp() throws Exception {
        super.setUp();

        mockOAISolr = new MockSolrServer("oai");
        useSolr(mockOAISolr.getSolrServer());
        configurationService.addPropertyValue(CONSUMERS, "oai");
        forgetDispatchers();

        context.turnOffAuthorisationSystem();
        parentCommunity = CommunityBuilder.createCommunity(context).withName("Parent Community").build();
        collection = CollectionBuilder.createCollection(context, parentCommunity).withName("Collection").build();
        item = ItemBuilder.createItem(context, collection).withTitle(TITLE).withIssueDate("2023-01-01").build();
        try (InputStream is = IOUtils.toInputStream("text", StandardCharsets.UTF_8)) {
            bitstream = BitstreamBuilder.createBitstream(context, item, is)
                    .withName("old-name.txt").withMimeType("text/plain").build();
        }
        context.restoreAuthSystemState();
        context.commit();

        adminToken = getAuthToken(admin.getEmail(), password);
    }

    @After
    public void tearDownOAI() throws Exception {
        configurationService.reloadConfig();
        forgetDispatchers();
        useSolr(null);
        mockOAISolr.destroy();
    }

    @Test
    public void itemWithoutAnonymousReadIsListedAsDeleted() throws Exception {
        assertThat(listRecords(), containsString(TITLE));

        deleteAnonymousRead(item);

        String records = listRecords();
        assertThat(records, not(containsString(TITLE)));
        assertThat(records, containsString("status=\"deleted\""));
        assertThat(getRecord("oai_dc"), not(containsString(TITLE)));
    }

    @Test
    public void itemComesBackWithAnonymousRead() throws Exception {
        deleteAnonymousRead(item);

        ResourcePolicyRest policy = new ResourcePolicyRest();
        policy.setAction(Constants.actionText[Constants.READ]);
        getClient(adminToken).perform(post("/api/authz/resourcepolicies")
                        .content(new ObjectMapper().writeValueAsBytes(policy))
                        .param("resource", item.getID().toString())
                        .param("group", groupService.findByName(context, Group.ANONYMOUS).getID().toString())
                        .contentType(contentType))
                .andExpect(status().isCreated());

        assertThat(listRecords(), containsString(TITLE));
        assertThat(getRecord("oai_dc"), containsString(TITLE));
    }

    @Test
    public void itemDeletedWithItsCollectionLeavesOai() throws Exception {
        getClient(adminToken).perform(delete("/api/core/collections/" + collection.getID()))
                .andExpect(status().isNoContent());

        assertThat(listRecords(), not(containsString(TITLE)));
    }

    @Test
    public void itemDeletedWithItsCommunityLeavesOai() throws Exception {
        getClient(adminToken).perform(delete("/api/core/communities/" + parentCommunity.getID()))
                .andExpect(status().isNoContent());

        assertThat(listRecords(), not(containsString(TITLE)));
    }

    @Test
    public void collectionWithoutHandleIsDeleted() throws Exception {
        context.turnOffAuthorisationSystem();
        Collection other = CollectionBuilder.createCollection(context, parentCommunity).withName("Other").build();
        handleService.unbindHandle(context, other);
        context.restoreAuthSystemState();

        getClient(adminToken).perform(delete("/api/core/collections/" + other.getID()))
                .andExpect(status().isNoContent());
    }

    @Test
    public void itemOfCollectionWithoutHandleStaysInOai() throws Exception {
        context.turnOffAuthorisationSystem();
        Collection other = CollectionBuilder.createCollection(context, parentCommunity).withName("Other").build();
        handleService.unbindHandle(context, context.reloadEntity(collection));
        handleService.unbindHandle(context, context.reloadEntity(parentCommunity));
        context.restoreAuthSystemState();

        getClient(adminToken).perform(post("/api/core/items/" + item.getID() + "/mappedCollections")
                        .contentType(parseMediaType(TEXT_URI_LIST_VALUE))
                        .content("https://localhost:8080/spring-rest/api/core/collections/" + other.getID()))
                .andExpect(status().isNoContent());

        String records = listRecords();
        assertThat(records, containsString(TITLE));
        assertThat(records, containsString("col_" + other.getHandle().replace("/", "_")));
    }

    @Test
    public void mappedItemStaysInOaiAfterTheOtherCollectionIsDeleted() throws Exception {
        context.turnOffAuthorisationSystem();
        Collection other = CollectionBuilder.createCollection(context, parentCommunity).withName("Other").build();
        Item mapped = ItemBuilder.createItem(context, collection).withTitle("Mapped item").build();
        collectionService.addItem(context, other, mapped);
        context.restoreAuthSystemState();
        context.commit();

        getClient(adminToken).perform(delete("/api/core/collections/" + other.getID()))
                .andExpect(status().isNoContent());

        String records = listRecords();
        assertThat(records, containsString("Mapped item"));
        assertThat(records, not(containsString("col_" + other.getHandle().replace("/", "_"))));
    }

    @Test
    public void movedItemIsInItsNewCollection() throws Exception {
        context.turnOffAuthorisationSystem();
        Collection other = CollectionBuilder.createCollection(context, parentCommunity).withName("Other").build();
        context.restoreAuthSystemState();

        getClient(adminToken).perform(put("/api/core/items/" + item.getID() + "/owningCollection")
                        .contentType(parseMediaType(TEXT_URI_LIST_VALUE))
                        .content("https://localhost:8080/spring-rest/api/core/collections/" + other.getID()))
                .andExpect(status().isOk());

        String records = listRecords();
        assertThat(records, containsString("col_" + other.getHandle().replace("/", "_")));
        assertThat(records, not(containsString("col_" + collection.getHandle().replace("/", "_"))));
    }

    @Test
    public void mappedItemIsAlsoInTheOtherCollection() throws Exception {
        context.turnOffAuthorisationSystem();
        Collection other = CollectionBuilder.createCollection(context, parentCommunity).withName("Other").build();
        context.restoreAuthSystemState();
        String mappedCollections = "/api/core/items/" + item.getID() + "/mappedCollections";
        String otherSet = "col_" + other.getHandle().replace("/", "_");

        getClient(adminToken).perform(post(mappedCollections)
                        .contentType(parseMediaType(TEXT_URI_LIST_VALUE))
                        .content("https://localhost:8080/spring-rest/api/core/collections/" + other.getID()))
                .andExpect(status().isNoContent());
        assertThat(listRecords(), containsString(otherSet));

        getClient(adminToken).perform(delete(mappedCollections + "/" + other.getID()))
                .andExpect(status().isNoContent());
        assertThat(listRecords(), not(containsString(otherSet)));
    }

    @Test
    public void itemThatCannotBeIndexedIsNotListed() throws Exception {
        AuthorizeService brokenService = mock(AuthorizeService.class);
        when(brokenService.authorizeActionBoolean(any(), any(), anyInt())).thenThrow(new RuntimeException());
        XOAI indexer = newIndexer();
        ReflectionTestUtils.setField(indexer, "authorizeService", brokenService);

        indexer.update(Set.of(item.getID()));

        assertThat(listRecords(), not(containsString(TITLE)));
    }

    @Test
    public void embargoFromTheAccessControlTabIsInOai() throws Exception {
        assertThat(listRecords(), containsString(TITLE));
        assertThat(getRecord("oai_dc"), containsString(TITLE));

        changeAccess("{\"name\": \"embargo\", \"startDate\": \"" + LocalDate.now().plusYears(1) + "\"}");
        assertThat(listRecords(), not(containsString(TITLE)));
        assertThat(getRecord("oai_dc"), not(containsString(TITLE)));

        changeAccess("{\"name\": \"openaccess\"}");
        assertThat(listRecords(), containsString(TITLE));
        assertThat(getRecord("oai_dc"), containsString(TITLE));
    }

    @Test
    public void uploadedAndDeletedFileIsInOai() throws Exception {
        assertThat(getRecord("cmdi"), containsString("old-name.txt"));

        String bundle = "/api/core/bundles/" + bitstream.getBundles().get(0).getID() + "/bitstreams";
        getClient(adminToken).perform(multipart(bundle)
                        .file(new MockMultipartFile("file", "second-file.txt", "text/plain", "text".getBytes())))
                .andExpect(status().isCreated());
        assertThat(getRecord("cmdi"), containsString("second-file.txt"));

        getClient(adminToken).perform(delete("/api/core/bitstreams/" + bitstream.getID()))
                .andExpect(status().isNoContent());
        assertThat(getRecord("cmdi"), not(containsString("old-name.txt")));
    }

    @Test
    public void firstImportIsFullAlsoAfterAChange() throws Exception {
        XOAI importer = newIndexer();
        // No import has run yet, the index has only what the consumer added
        ReflectionTestUtils.setField(importer, "xoaiLastCompilationCacheService",
                mock(XOAILastCompilationCacheService.class));
        mockOAISolr.getSolrServer().deleteByQuery("item.id:" + item.getID());
        context.turnOffAuthorisationSystem();
        ItemBuilder.createItem(context, context.reloadEntity(collection)).withTitle("Newer item").build();
        context.restoreAuthSystemState();
        context.commit();
        assertThat(listRecords(), allOf(not(containsString(TITLE)), containsString("Newer item")));

        importer.index();
        beanFactory.getBean(XOAICacheService.class).deleteAll();

        assertThat(listRecords(), allOf(containsString(TITLE), containsString("Newer item")));
    }

    @Test
    public void previousVersionThatLeftTheArchiveLeavesOai() throws Exception {
        assertThat(listRecords(), containsString(TITLE));

        // The same change as in VersioningConsumer with versioning.unarchive.previous.version
        item = context.reloadEntity(item);
        item.setArchived(false);
        context.addEvent(new Event(Event.MODIFY, Constants.ITEM, item.getID(), null));
        context.commit();

        assertThat(listRecords(), not(containsString(TITLE)));
    }

    @Test
    public void importFindsAChangeOlderThanTheNewestRecord() throws Exception {
        XOAI importer = newIndexer();
        importer.index();

        // The dispatcher without the OAI consumer stands for a change that did not get into the index
        context.turnOffAuthorisationSystem();
        context.setDispatcher("noindex");
        item = context.reloadEntity(item);
        itemService.setMetadataSingleValue(context, item, "dc", "title", null, null, "Title that OAI missed");
        itemService.update(context, item);
        context.commit();
        context.setDispatcher(null);
        ItemBuilder.createItem(context, context.reloadEntity(collection)).withTitle("Newer item").build();
        context.commit();
        context.restoreAuthSystemState();
        assertThat(listRecords(), allOf(containsString(TITLE), containsString("Newer item")));

        importer.index();
        beanFactory.getBean(XOAICacheService.class).deleteAll();

        assertThat(listRecords(), containsString("Title that OAI missed"));
    }

    @Test
    public void newFileNameIsInOai() throws Exception {
        assertThat(getRecord("cmdi"), containsString("old-name.txt"));

        ReplaceOperation rename = new ReplaceOperation("/metadata/dc.title/0/value", "new-name.txt");
        getClient(adminToken).perform(patch("/api/core/bitstreams/" + bitstream.getID())
                        .content(getPatchContent(List.of(rename)))
                        .contentType(MediaType.APPLICATION_JSON_PATCH_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metadata", matchMetadata("dc.title", "new-name.txt")));

        assertThat(getRecord("cmdi"), containsString("new-name.txt"));
    }

    @Test
    public void newFilePolicyIsInOai() throws Exception {
        String before = getRecord("ccmm-xml");

        deleteAnonymousRead(bitstream);

        assertThat(anonymousAccess(getRecord("ccmm-xml")), not(anonymousAccess(before)));
    }

    @Test
    public void newFileFormatIsInOai() throws Exception {
        assertThat(getRecord("cmdi"), not(containsString("application/pdf")));

        BitstreamFormat pdf = bitstreamFormatService.findByMIMEType(context, "application/pdf");
        getClient(adminToken).perform(put("/api/core/bitstreams/" + bitstream.getID() + "/format")
                        .contentType(parseMediaType(TEXT_URI_LIST_VALUE))
                        .content("https://localhost:8080/spring-rest/api/core/bitstreamformats/" + pdf.getID()))
                .andExpect(status().isOk());

        assertThat(getRecord("cmdi"), containsString("application/pdf"));
    }

    @Test
    public void newLicenseIsInOai() throws Exception {
        context.turnOffAuthorisationSystem();
        ClarinLicenseLabel label = ClarinLicenseLabelBuilder.createClarinLicenseLabel(context).build();
        label.setLabel("PUB");
        label.setTitle("Publicly Available");
        clarinLicenseLabelService.update(context, label);
        ClarinLicense license = ClarinLicenseBuilder.createClarinLicense(context).build();
        license.setName("Licence of the item");
        license.setDefinition("http://example.org/licence");
        license.setLicenseLabels(new HashSet<>(List.of(label)));
        clarinLicenseService.update(context, license);
        context.restoreAuthSystemState();

        getClient(adminToken).perform(put("/api/core/items/" + item.getID() + "/bundles")
                        .param("licenseID", license.getID().toString()))
                .andExpect(status().isOk());

        assertThat(getRecord("oai_dc"), containsString("http://example.org/licence"));
    }

    @Test
    public void submissionIsNotIndexed() throws Exception {
        context.turnOffAuthorisationSystem();
        configurationService.setProperty("identifiers.submission.register", true);
        Item submitted;
        try (InputStream is = IOUtils.toInputStream("text", StandardCharsets.UTF_8)) {
            submitted = WorkspaceItemBuilder.createWorkspaceItem(context, collection).withTitle("Not finished")
                    .withFulltext("draft.txt", "draft.txt", is).build().getItem();
        }
        context.restoreAuthSystemState();
        assertNotNull(submitted.getHandle());

        deleteAnonymousRead(submitted.getBundles("ORIGINAL").get(0).getBitstreams().get(0));

        SolrQuery query = new SolrQuery("item.id:" + submitted.getID());
        assertEquals(0, mockOAISolr.getSolrServer().query(query).getResults().getNumFound());
    }

    @Test
    public void itemIsMovedAlsoWithoutOaiIndex() throws Exception {
        context.turnOffAuthorisationSystem();
        Collection other = CollectionBuilder.createCollection(context, parentCommunity).withName("Other").build();
        context.restoreAuthSystemState();
        useSolr(brokenSolr());

        getClient(adminToken).perform(put("/api/core/items/" + item.getID() + "/owningCollection")
                        .contentType(parseMediaType(TEXT_URI_LIST_VALUE))
                        .content("https://localhost:8080/spring-rest/api/core/collections/" + other.getID()))
                .andExpect(status().isOk());
    }

    @Test
    public void itemIsDeletedAlsoWithoutOaiIndex() throws Exception {
        useSolr(brokenSolr());

        getClient(adminToken).perform(delete("/api/core/items/" + item.getID()))
                .andExpect(status().isNoContent());
        getClient(adminToken).perform(get("/api/core/items/" + item.getID()))
                .andExpect(status().isNotFound());
    }

    /**
     * The event consumer has its own Spring context, but all of them share the Solr client.
     */
    private void useSolr(SolrClient client) {
        ReflectionTestUtils.setField(DSpaceSolrServerResolver.class, "server", client);
        ReflectionTestUtils.setField(itemRepositoryResolver, "itemRepository", null);
    }

    private SolrClient brokenSolr() {
        return mock(SolrClient.class, invocation -> {
            throw new SolrException(SolrException.ErrorCode.NOT_FOUND, "oai");
        });
    }

    /**
     * The dispatchers in the pool keep the consumers they were created with.
     */
    private void forgetDispatchers() throws Exception {
        KeyedObjectPool<?, ?> pool = (KeyedObjectPool<?, ?>) ReflectionTestUtils.getField(
                EventServiceFactory.getInstance().getEventService(), "dispatcherPool");
        pool.clear();
    }

    private XOAI newIndexer() throws Exception {
        XOAI indexer = new XOAI(new Context(), false, false);
        beanFactory.autowireBean(indexer);
        return indexer;
    }

    /**
     * Replace the access conditions of the item the way the "Access Control" tab does it.
     */
    private void changeAccess(String condition) throws Exception {
        String access = "{\"item\": {\"mode\": \"replace\", \"accessConditions\": [" + condition + "]}}";
        String response = getClient(adminToken).perform(multipart("/api/system/scripts/bulk-access-control/processes")
                        .file(new MockMultipartFile("file", "access.json", "application/json", access.getBytes()))
                        .param("properties", "[{\"name\": \"-u\", \"value\": \"" + item.getID() + "\"},"
                                + "{\"name\": \"-f\", \"value\": \"access.json\"}]"))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        ProcessBuilder.deleteProcess(read(response, "$.processId"));
    }

    private String anonymousAccess(String record) {
        return StringUtils.substringBetween(record, "<ccmm:access_rights>", "</ccmm:access_rights>");
    }

    private void deleteAnonymousRead(DSpaceObject dso) throws Exception {
        for (ResourcePolicy policy : authorizeService.getPoliciesActionFilter(context, dso, Constants.READ)) {
            getClient(adminToken).perform(delete("/api/authz/resourcepolicies/" + policy.getID()))
                    .andExpect(status().isNoContent());
        }
    }

    private String listRecords() throws Exception {
        return getClient().perform(get("/oai/request").param("verb", "ListRecords").param("metadataPrefix", "oai_dc"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private String getRecord(String format) throws Exception {
        return getClient().perform(get("/oai/request").param("verb", "GetRecord").param("metadataPrefix", format)
                        .param("identifier", DSpaceItem.buildIdentifier(item.getHandle())))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }
}
