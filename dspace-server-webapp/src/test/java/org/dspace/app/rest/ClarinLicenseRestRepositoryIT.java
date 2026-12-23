/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.rest;

import static com.jayway.jsonpath.JsonPath.read;
import static org.apache.commons.codec.CharEncoding.UTF_8;
import static org.apache.commons.io.IOUtils.toInputStream;
import static org.dspace.app.rest.utils.Utils.DEFAULT_PAGE_SIZE;
import static org.dspace.content.clarin.ClarinLicense.Confirmation;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.ws.rs.core.MediaType;
import org.dspace.app.rest.converter.ClarinLicenseConverter;
import org.dspace.app.rest.matcher.ClarinLicenseLabelMatcher;
import org.dspace.app.rest.matcher.ClarinLicenseMatcher;
import org.dspace.app.rest.model.ClarinLicenseLabelRest;
import org.dspace.app.rest.model.ClarinLicenseRest;
import org.dspace.app.rest.model.patch.Operation;
import org.dspace.app.rest.model.patch.ReplaceOperation;
import org.dspace.app.rest.projection.Projection;
import org.dspace.app.rest.test.AbstractControllerIntegrationTest;
import org.dspace.builder.BitstreamBuilder;
import org.dspace.builder.ClarinLicenseBuilder;
import org.dspace.builder.ClarinLicenseLabelBuilder;
import org.dspace.builder.ClarinUserMetadataBuilder;
import org.dspace.builder.ClarinUserRegistrationBuilder;
import org.dspace.builder.CollectionBuilder;
import org.dspace.builder.CommunityBuilder;
import org.dspace.builder.ItemBuilder;
import org.dspace.builder.ResourcePolicyBuilder;
import org.dspace.builder.WorkspaceItemBuilder;
import org.dspace.content.Bitstream;
import org.dspace.content.Collection;
import org.dspace.content.Item;
import org.dspace.content.WorkspaceItem;
import org.dspace.content.clarin.ClarinLicense;
import org.dspace.content.clarin.ClarinLicenseLabel;
import org.dspace.content.clarin.ClarinLicenseResourceMapping;
import org.dspace.content.clarin.ClarinUserRegistration;
import org.dspace.content.service.BitstreamService;
import org.dspace.content.service.clarin.ClarinLicenseLabelService;
import org.dspace.content.service.clarin.ClarinLicenseResourceMappingService;
import org.dspace.content.service.clarin.ClarinLicenseService;
import org.dspace.core.Constants;
import org.hamcrest.Matchers;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Integration tests for the Clarin License Rest Repository
 *
 * @author Milan Majchrak (milan.majchrak at dataquest.sk)
 */
public class ClarinLicenseRestRepositoryIT extends AbstractControllerIntegrationTest {

    private static final String BASE_URI = "/api/core/clarinlicenses";

    @Autowired
    BitstreamService bitstreamService;

    @Autowired
    ClarinLicenseService clarinLicenseService;

    @Autowired
    ClarinLicenseLabelService clarinLicenseLabelService;

    @Autowired
    ClarinLicenseConverter clarinLicenseConverter;

    @Autowired
    ClarinLicenseResourceMappingService clarinLicenseResourceMappingService;
    ClarinLicense firstCLicense;
    ClarinLicense secondCLicense;

    ClarinLicenseLabel firstCLicenseLabel;
    ClarinLicenseLabel secondCLicenseLabel;
    ClarinLicenseLabel thirdCLicenseLabel;

    Item publicItem1;

    Item publicItem2;
    Item publicItem3;

    @Before
    public void setup() throws Exception {
        context.turnOffAuthorisationSystem();
        // create LicenseLabels
        firstCLicenseLabel = ClarinLicenseLabelBuilder.createClarinLicenseLabel(context).build();
        firstCLicenseLabel.setLabel("CC");
        firstCLicenseLabel.setExtended(true);
        firstCLicenseLabel.setTitle("CLL Title1");
        clarinLicenseLabelService.update(context, firstCLicenseLabel);

        secondCLicenseLabel = ClarinLicenseLabelBuilder.createClarinLicenseLabel(context).build();
        secondCLicenseLabel.setLabel("CCC");
        secondCLicenseLabel.setExtended(true);
        secondCLicenseLabel.setTitle("CLL Title2");
        clarinLicenseLabelService.update(context, secondCLicenseLabel);

        thirdCLicenseLabel = ClarinLicenseLabelBuilder.createClarinLicenseLabel(context).build();
        thirdCLicenseLabel.setLabel("DBC");
        thirdCLicenseLabel.setExtended(false);
        thirdCLicenseLabel.setTitle("CLL Title3");
        clarinLicenseLabelService.update(context, thirdCLicenseLabel);

        // create ClarinLicenses
        firstCLicense = ClarinLicenseBuilder.createClarinLicense(context).build();
        firstCLicense.setName("CL Name1");
        firstCLicense.setConfirmation(Confirmation.NOT_REQUIRED);
        firstCLicense.setDefinition("CL Definition1");
        firstCLicense.setRequiredInfo("CL Req1");
        // add ClarinLicenseLabels to the ClarinLicense
        HashSet<ClarinLicenseLabel> firstClarinLicenseLabels = new HashSet<>();
        firstClarinLicenseLabels.add(firstCLicenseLabel);
//        firstClarinLicenseLabels.add(secondCLicenseLabel);
        firstClarinLicenseLabels.add(thirdCLicenseLabel);
        firstCLicense.setLicenseLabels(firstClarinLicenseLabels);
        clarinLicenseService.update(context, firstCLicense);

        secondCLicense = ClarinLicenseBuilder.createClarinLicense(context).build();
        secondCLicense.setName("CL Name2");
        secondCLicense.setConfirmation(Confirmation.ASK_ONLY_ONCE);
        secondCLicense.setDefinition("CL Definition2");
        secondCLicense.setRequiredInfo("CL Req2");
        // add ClarinLicenseLabels to the ClarinLicense
        HashSet<ClarinLicenseLabel> secondClarinLicenseLabels = new HashSet<>();
        secondClarinLicenseLabels.add(thirdCLicenseLabel);
        secondClarinLicenseLabels.add(firstCLicenseLabel);
        secondCLicense.setLicenseLabels(secondClarinLicenseLabels);
        clarinLicenseService.update(context, secondCLicense);

        //create collection for items
        parentCommunity = CommunityBuilder.createCommunity(context)
                .withName("Parent Community")
                .build();
        Collection col1 = CollectionBuilder.createCollection(context, parentCommunity).withName("Collection1").build();
        Collection col2 = CollectionBuilder.createCollection(context, parentCommunity).withName("Collection2").build();
        Collection col3 = CollectionBuilder.createCollection(context, parentCommunity).withName("Collection3").build();

        // create two items with the first license
        // the publicItem1 has license information added to the metadata
        publicItem1 = ItemBuilder.createItem(context, col1)
                .withTitle("Public item 1")
                .withIssueDate("2022-10-17")
                .withAuthor("Smith, Donald").withAuthor("Doe, John")
                .withSubject("ExtraEntry")
                .withMetadata("dc", "rights", null, firstCLicense.getName())
                .withMetadata("dc", "rights", "uri", firstCLicense.getDefinition())
                .withMetadata("dc", "rights", "label",
                        Objects.requireNonNull(firstCLicense.getNonExtendedClarinLicenseLabel()).getLabel())
                .build();

        publicItem2 = ItemBuilder.createItem(context, col2)
                .withTitle("Public item 2")
                .withIssueDate("2016-02-13")
                .withAuthor("Smith, Maria").withAuthor("Doe, Jane")
                .withSubject("TestingForMore").withSubject("ExtraEntry")
                .build();

        // create item with the second license
        publicItem3 = ItemBuilder.createItem(context, col3)
                .withTitle("Public item 3")
                .withIssueDate("2016-02-13")
                .withAuthor("Smith, Maria").withAuthor("Doe, Jane")
                .withSubject("AnotherTest").withSubject("TestingForMore")
                .withSubject("ExtraEntry")
                .build();

        context.restoreAuthSystemState();

    }

    @Test
    public void clarinLicensesAndLicenseLabelsAreInitialized() throws Exception {
        Assert.assertNotNull(firstCLicense);
        Assert.assertNotNull(secondCLicense);
        Assert.assertNotNull(firstCLicenseLabel);
        Assert.assertNotNull(secondCLicenseLabel);
        Assert.assertNotNull(thirdCLicenseLabel);
        Assert.assertNotNull(firstCLicense.getLicenseLabels());
        Assert.assertNotNull(secondCLicense.getLicenseLabels());
    }

    @Test
    public void findAll() throws Exception {
        String authTokenAdmin = getAuthToken(admin.getEmail(), password);
        getClient(authTokenAdmin).perform(get(BASE_URI))
                .andExpect(status().isOk())
                .andExpect(content().contentType(contentType))
                .andExpect(jsonPath("$._embedded.clarinlicenses", Matchers.hasItem(
                        ClarinLicenseMatcher.matchClarinLicense(firstCLicense))
                ))
                .andExpect(jsonPath("$._embedded.clarinlicenses", Matchers.hasItem(
                        ClarinLicenseMatcher.matchClarinLicense(secondCLicense))
                ))
                .andExpect(jsonPath("$._embedded.clarinlicenses[0].clarinLicenseLabel", Matchers.is(
                        ClarinLicenseLabelMatcher.matchClarinLicenseLabel(
                                Objects.requireNonNull(getNonExtendedLicenseLabel(firstCLicense.getLicenseLabels()))))
                ))
                .andExpect(jsonPath("$._embedded.clarinlicenses[0].extendedClarinLicenseLabels",
                        Matchers.hasItem(
                                ClarinLicenseLabelMatcher.matchClarinLicenseLabel(
                                        Objects.requireNonNull(getExtendedLicenseLabels(
                                                firstCLicense.getLicenseLabels())))
                                )))
                .andExpect(jsonPath("$._links.self.href", Matchers.containsString(BASE_URI)));
    }

    /**
     * Should find one license by the name.
     */
    @Test
    public void searchBy() throws Exception {
        String authTokenAdmin = getAuthToken(admin.getEmail(), password);
        getClient(authTokenAdmin).perform(get(BASE_URI + "/search/byName")
                        .param("name", "CL Name1"))
                .andExpect(status().isOk())
                .andExpect(content().contentType(contentType))
                .andExpect(jsonPath("$._embedded.clarinlicenses", Matchers.hasItem(
                        ClarinLicenseMatcher.matchClarinLicense(firstCLicense))
                ));
    }

    /**
     * Should find all licenses by the common substring of it's the name.
     */
    @Test
    public void searchByLike() throws Exception {
        String authTokenAdmin = getAuthToken(admin.getEmail(), password);
        getClient(authTokenAdmin).perform(get(BASE_URI + "/search/byNameLike")
                        .param("name", "Name"))
                .andExpect(status().isOk())
                .andExpect(content().contentType(contentType))
                .andExpect(jsonPath("$._embedded.clarinlicenses", Matchers.hasItem(
                        ClarinLicenseMatcher.matchClarinLicense(firstCLicense))
                ))
                .andExpect(jsonPath("$._embedded.clarinlicenses", Matchers.hasItem(
                        ClarinLicenseMatcher.matchClarinLicense(secondCLicense))
                ))
                .andExpect(jsonPath("$._embedded.clarinlicenses[0].clarinLicenseLabel", Matchers.is(
                        ClarinLicenseLabelMatcher.matchClarinLicenseLabel(
                                Objects.requireNonNull(getNonExtendedLicenseLabel(firstCLicense.getLicenseLabels()))))
                ))
                .andExpect(jsonPath("$._embedded.clarinlicenses[0].extendedClarinLicenseLabels",
                        Matchers.hasItem(
                                ClarinLicenseLabelMatcher.matchClarinLicenseLabel(
                                        Objects.requireNonNull(getExtendedLicenseLabels(
                                                firstCLicense.getLicenseLabels())))
                        )))
                .andExpect(jsonPath("$._links.self.href", Matchers.containsString(BASE_URI)));
    }

    /**
     * This method tests requests for incorrect page parameter (e.g. page=5).
     */
    @Test
    public void searchWithIncorrectPageParameter() throws Exception {
        testRequestWithIncorrectPageable("", null, 2, 10);
        testRequestWithIncorrectPageable("/search/byName", "CL Name1", 1, 20);
        testRequestWithIncorrectPageable("/search/byNameLike", "Name", 2, 30);
    }

    @Test
    public void create() throws Exception {
        ClarinLicenseRest clarinLicenseRest = new ClarinLicenseRest();
        clarinLicenseRest.setName("name");
        clarinLicenseRest.setBitstreams(0);
        clarinLicenseRest.setConfirmation(Confirmation.NOT_REQUIRED.getValue());
        clarinLicenseRest.setRequiredInfo("Not required");
        clarinLicenseRest.setDefinition("definition");
        clarinLicenseConverter.setExtendedClarinLicenseLabels(clarinLicenseRest, firstCLicense.getLicenseLabels(),
                Projection.DEFAULT);
        clarinLicenseConverter.setClarinLicenseLabel(clarinLicenseRest, firstCLicense.getLicenseLabels(),
                Projection.DEFAULT);
        context.turnOffAuthorisationSystem();
        ClarinUserRegistration clarinUserRegistration = ClarinUserRegistrationBuilder
                .createClarinUserRegistration(context).withEPersonID(admin.getID()).build();
        context.restoreAuthSystemState();
        // id of created clarin license
        AtomicReference<Integer> idRef = new AtomicReference<>();
        String authTokenAdmin = getAuthToken(admin.getEmail(), password);
        try {
            getClient(authTokenAdmin).perform(post(BASE_URI)
                            .content(new ObjectMapper().writeValueAsBytes(clarinLicenseRest))
                            .contentType(org.springframework.http.MediaType.APPLICATION_JSON))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.name", is(clarinLicenseRest.getName())))
                    .andExpect(jsonPath("$.definition",
                            is(clarinLicenseRest.getDefinition())))
                    .andExpect(jsonPath("$.confirmation",
                            is(clarinLicenseRest.getConfirmation())))
                    .andExpect(jsonPath("$.requiredInfo",
                            is(clarinLicenseRest.getRequiredInfo())))
                    .andExpect(jsonPath("$.bitstreams",
                            is(clarinLicenseRest.getBitstreams())))
                    .andExpect(jsonPath("$.type",
                            is(ClarinLicenseRest.NAME)))

                    .andExpect(jsonPath("$.clarinLicenseLabel.label",
                            is(clarinLicenseRest.getClarinLicenseLabel().getLabel())))
                    .andExpect(jsonPath("$.clarinLicenseLabel.title",
                            is(clarinLicenseRest.getClarinLicenseLabel().getTitle())))
                    .andExpect(jsonPath("$.clarinLicenseLabel.extended",
                            is(clarinLicenseRest.getClarinLicenseLabel().isExtended())))
                    .andExpect(jsonPath("$.clarinLicenseLabel.type",
                            is(ClarinLicenseLabelRest.NAME)))

                    .andExpect(jsonPath("$.extendedClarinLicenseLabels[0].label",
                            is(clarinLicenseRest.getExtendedClarinLicenseLabels().get(0).getLabel())))
                    .andExpect(jsonPath("$.extendedClarinLicenseLabels[0].title",
                            is(clarinLicenseRest.getExtendedClarinLicenseLabels().get(0).getTitle())))
                    .andExpect(jsonPath("$.extendedClarinLicenseLabels[0].extended",
                            is(clarinLicenseRest.getExtendedClarinLicenseLabels().get(0).isExtended())))
                    .andExpect(jsonPath("$.extendedClarinLicenseLabels[0].type",
                            is(ClarinLicenseLabelRest.NAME)))
                    .andDo(result -> idRef.set(read(result.getResponse().getContentAsString(),
                            "$.id")));
        } finally {
            if (Objects.nonNull(idRef.get())) {
                // remove created clarin license
                ClarinLicenseBuilder.deleteClarinLicense(idRef.get());
            }
        }
        ClarinUserMetadataBuilder.deleteClarinUserMetadata(clarinUserRegistration.getID());
    }

    // Edit
    @Test
    public void update() throws Exception {
        context.turnOffAuthorisationSystem();
        // clarin license to update
        ClarinLicense clarinLicense = ClarinLicenseBuilder.createClarinLicense(context).build();
        clarinLicense.setName("default name");
        clarinLicense.setDefinition("default definition");
        clarinLicense.setConfirmation(Confirmation.NOT_REQUIRED);
        clarinLicense.setRequiredInfo("default info");

        Set<ClarinLicenseLabel> clarinLicenseLabels = new HashSet<>();
        clarinLicenseLabels.add(firstCLicenseLabel);
        clarinLicenseLabels.add(secondCLicenseLabel);
        clarinLicense.setLicenseLabels(clarinLicenseLabels);

        // clarin license with updated values
        ClarinLicense clarinLicenseUpdated = ClarinLicenseBuilder.createClarinLicense(context).build();
        clarinLicenseUpdated.setName("updated name");
        clarinLicenseUpdated.setDefinition("updated definition");
        clarinLicenseUpdated.setConfirmation(Confirmation.ASK_ALWAYS);
        clarinLicenseUpdated.setRequiredInfo("updated info");

        Set<ClarinLicenseLabel> clarinLicenseLabelUpdated = new HashSet<>();
        clarinLicenseLabelUpdated.add(firstCLicenseLabel);
        clarinLicenseLabelUpdated.add(thirdCLicenseLabel);
        clarinLicenseUpdated.setLicenseLabels(clarinLicenseLabelUpdated);
        context.restoreAuthSystemState();

        ClarinLicenseRest clarinLicenseRest = clarinLicenseConverter.convert(clarinLicenseUpdated, Projection.DEFAULT);

        String authTokenAdmin = getAuthToken(admin.getEmail(), password);
        getClient(authTokenAdmin).perform(get(BASE_URI + "/" + clarinLicense.getID()))
                .andExpect(status().isOk());

        getClient(authTokenAdmin).perform(put(BASE_URI + "/" + clarinLicense.getID())
                        .content(new ObjectMapper().writeValueAsBytes(clarinLicenseRest))
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON))
                .andExpect(status().isOk());

        getClient(authTokenAdmin).perform(get(BASE_URI + "/" + clarinLicense.getID()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", Matchers.is(
                        ClarinLicenseMatcher.matchClarinLicenseWithoutId(clarinLicenseUpdated))
                ));
    }

    @Test
    public void updateLicenseWithALabelThatHasAnIcon() throws Exception {
        context.turnOffAuthorisationSystem();
        thirdCLicenseLabel.setIcon(new byte[] {1, 2, 3});
        ClarinLicense clarinLicense = ClarinLicenseBuilder.createClarinLicense(context).build();
        clarinLicense.setName("default name");
        clarinLicense.setDefinition("default definition");
        clarinLicense.setConfirmation(Confirmation.NOT_REQUIRED);
        clarinLicense.setLicenseLabels(new HashSet<>(Set.of(thirdCLicenseLabel)));
        context.restoreAuthSystemState();

        String authTokenAdmin = getAuthToken(admin.getEmail(), password);
        String license = getClient(authTokenAdmin).perform(get(BASE_URI + "/" + clarinLicense.getID()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.clarinLicenseLabel.icon", is("AQID")))
                .andReturn().getResponse().getContentAsString();

        getClient(authTokenAdmin).perform(put(BASE_URI + "/" + clarinLicense.getID())
                        .content(license.replace("default name", "updated name"))
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name", is("updated name")))
                .andExpect(jsonPath("$.clarinLicenseLabel.icon", is("AQID")));
    }

    // 403
    @Test
    public void forbiddenUpdateClarinLicense() throws Exception {
        context.turnOffAuthorisationSystem();
        // clarin license to update
        ClarinLicense clarinLicense = ClarinLicenseBuilder.createClarinLicense(context).build();

        clarinLicense.setName("default name");
        clarinLicense.setDefinition("default definition");
        clarinLicense.setConfirmation(Confirmation.NOT_REQUIRED);
        clarinLicense.setRequiredInfo("default info");

        Set<ClarinLicenseLabel> clarinLicenseLabels = new HashSet<>();
        clarinLicenseLabels.add(firstCLicenseLabel);
        clarinLicenseLabels.add(thirdCLicenseLabel);
        clarinLicense.setLicenseLabels(clarinLicenseLabels);
        context.restoreAuthSystemState();

        ClarinLicenseRest clarinLicenseRest = clarinLicenseConverter.convert(clarinLicense, Projection.DEFAULT);
        String authTokenUser = getAuthToken(eperson.getEmail(), password);
        getClient(authTokenUser).perform(delete(BASE_URI + "/" + clarinLicense.getID())
                .content(new ObjectMapper().writeValueAsBytes(clarinLicenseRest))
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden())
        ;
    }

    // 404
    @Test
    public void notFoundUpdateClarinLicense() throws Exception {
        context.turnOffAuthorisationSystem();
        // clarin license to update
        ClarinLicense clarinLicense = ClarinLicenseBuilder.createClarinLicense(context).build();

        clarinLicense.setName("default name");
        clarinLicense.setDefinition("default definition");
        clarinLicense.setConfirmation(Confirmation.NOT_REQUIRED);
        clarinLicense.setRequiredInfo("default info");

        Set<ClarinLicenseLabel> clarinLicenseLabels = new HashSet<>();
        clarinLicenseLabels.add(firstCLicenseLabel);
        clarinLicenseLabels.add(thirdCLicenseLabel);
        clarinLicense.setLicenseLabels(clarinLicenseLabels);
        context.restoreAuthSystemState();

        ClarinLicenseRest clarinLicenseRest = clarinLicenseConverter.convert(clarinLicense, Projection.DEFAULT);

        String authTokenAdmin = getAuthToken(admin.getEmail(), password);
        getClient(authTokenAdmin).perform(put(BASE_URI + "/" + clarinLicense.getID() + "124679")
                .content(new ObjectMapper().writeValueAsBytes(clarinLicenseRest))
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON))
                .andExpect(status().isNotFound())
        ;
    }

    // 204
    @Test
    public void deleteClarinLicense() throws Exception {
        context.turnOffAuthorisationSystem();
        ClarinLicense clarinLicense = ClarinLicenseBuilder.createClarinLicense(context).build();
        context.restoreAuthSystemState();

        String authTokenAdmin = getAuthToken(admin.getEmail(), password);
        getClient(authTokenAdmin).perform(get(BASE_URI + "/" + clarinLicense.getID()))
                .andExpect(status().isOk());

        getClient(authTokenAdmin).perform(delete(BASE_URI + "/" + clarinLicense.getID()))
                .andExpect(status().isNoContent());

        getClient(authTokenAdmin).perform(get(BASE_URI + "/" + clarinLicense.getID()))
                .andExpect(status().isNotFound());
    }

    // 400
    @Test
    public void deleteUsedClarinLicense() throws Exception {
        context.turnOffAuthorisationSystem();
        // no item names the license, only the file uses it
        Bitstream bitstream = BitstreamBuilder.createBitstream(context, publicItem3, toInputStream("test", UTF_8))
                .build();
        clarinLicenseResourceMappingService.attachLicense(context, secondCLicense, bitstream);
        context.restoreAuthSystemState();

        String authTokenAdmin = getAuthToken(admin.getEmail(), password);
        getClient(authTokenAdmin).perform(delete(BASE_URI + "/" + secondCLicense.getID()))
                .andExpect(status().isBadRequest());

        getClient(authTokenAdmin).perform(get(BASE_URI + "/" + secondCLicense.getID()))
                .andExpect(status().isOk());
        Assert.assertEquals(1, clarinLicenseResourceMappingService
                .findByBitstreamUUID(context, bitstream.getID()).size());
    }

    @Test
    public void deleteClarinLicenseOfSubmission() throws Exception {
        context.turnOffAuthorisationSystem();
        // a submission without files that has chosen the license
        WorkspaceItemBuilder.createWorkspaceItemWithNoClarinLicense(context, publicItem3.getOwningCollection())
                .withTitle("Submission")
                .withMetadata("dc", "rights", null, secondCLicense.getName())
                .withMetadata("dc", "rights", "uri", secondCLicense.getDefinition())
                .withMetadata("dc", "rights", "label", "CCC")
                .build();
        context.restoreAuthSystemState();

        String authTokenAdmin = getAuthToken(admin.getEmail(), password);
        getClient(authTokenAdmin).perform(delete(BASE_URI + "/" + secondCLicense.getID()))
                .andExpect(status().isBadRequest());

        getClient(authTokenAdmin).perform(get(BASE_URI + "/" + secondCLicense.getID()))
                .andExpect(status().isOk());
    }

    @Test
    public void deleteClarinLicenseOfDeletedBitstream() throws Exception {
        context.turnOffAuthorisationSystem();
        Bitstream bitstream = BitstreamBuilder.createBitstream(context, publicItem3, toInputStream("test", UTF_8))
                .build();
        clarinLicenseResourceMappingService.attachLicense(context, secondCLicense, bitstream);
        // a file deleted before its mappings were removed together with it
        bitstream.setDeleted(true);
        bitstreamService.update(context, bitstream);
        context.restoreAuthSystemState();
        Assert.assertEquals(1, clarinLicenseResourceMappingService
                .findByBitstreamUUID(context, bitstream.getID()).size());

        getClient(getAuthToken(admin.getEmail(), password)).perform(delete(BASE_URI + "/" + secondCLicense.getID()))
                .andExpect(status().isNoContent());
    }

    // 401
    @Test
    public void unauthorizedDeleteClarinLicense() throws Exception {
        context.turnOffAuthorisationSystem();
        ClarinLicense clarinLicense = ClarinLicenseBuilder.createClarinLicense(context).build();
        context.restoreAuthSystemState();

        getClient().perform(delete(BASE_URI + "/" + clarinLicense.getID()))
                .andExpect(status().isUnauthorized())
        ;
    }

    // 403
    @Test
    public void forbiddenDeleteClarinLicense() throws Exception {
        context.turnOffAuthorisationSystem();
        ClarinLicense clarinLicense = ClarinLicenseBuilder.createClarinLicense(context).build();
        context.restoreAuthSystemState();

        String authTokenUser = getAuthToken(eperson.getEmail(), password);
        getClient(authTokenUser).perform(delete(BASE_URI + "/" + clarinLicense.getID()))
                .andExpect(status().isForbidden())
        ;
    }

    // 404
    @Test
    public void notFoundDeleteClarinLicense() throws Exception {
        String authTokenAdmin = getAuthToken(admin.getEmail(), password);
        getClient(authTokenAdmin).perform(delete(BASE_URI + "/" + 1239990))
                .andExpect(status().isNotFound())
        ;
    }

    @Test
    public void findAllBitstreamsAttachedToLicense() throws Exception {
        context.turnOffAuthorisationSystem();
        // create bitstreams and add them with licenses to the clarin license resource mapping
        BitstreamBuilder.createBitstream(context, publicItem1, toInputStream("test 1", UTF_8))
                .withFormat("test format")
                .build();

        BitstreamBuilder.createBitstream(context, publicItem1, toInputStream("test 2", UTF_8))
                .withFormat("test format")
                .build();
        context.restoreAuthSystemState();

        String tokenAdmin = getAuthToken(admin.getEmail(), password);
        // Check if the Clarin License was attached to the Bitstreams
        getClient(tokenAdmin).perform(get(BASE_URI + "/" + firstCLicense.getID()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bitstreams", is(2)));
    }

    /**
     * PUT /api/core/items/{uuid}/bundles?licenseID= moves every ORIGINAL bitstream from its license to the new one
     * and writes the dc.rights metadata of the item; the id -1 only detaches.
     */
    @Test
    public void updateLicenseForBundleAttachesAndDetachesLicense() throws Exception {
        context.turnOffAuthorisationSystem();
        Collection col = CollectionBuilder.createCollection(context, parentCommunity).withName("Bundle col").build();
        Item item = ItemBuilder.createItem(context, col).withTitle("Item without license").build();
        List<Bitstream> bitstreams = List.of(
                BitstreamBuilder.createBitstream(context, item, toInputStream("test", UTF_8))
                        .withName("file.txt")
                        .build(),
                BitstreamBuilder.createBitstream(context, item, toInputStream("test 2", UTF_8))
                        .withName("file2.txt")
                        .build());
        context.restoreAuthSystemState();
        String tokenAdmin = getAuthToken(admin.getEmail(), password);
        String itemUri = "/api/core/items/" + item.getID();

        // a valid license replaces the current one on every bitstream of the ORIGINAL bundle and in the metadata
        getClient(tokenAdmin).perform(put(itemUri + "/bundles")
                        .param("licenseID", String.valueOf(secondCLicense.getID())))
                .andExpect(status().isOk());
        getClient(tokenAdmin).perform(put(itemUri + "/bundles")
                        .param("licenseID", String.valueOf(firstCLicense.getID())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type", is("item")))
                .andExpect(jsonPath("$.id", is(item.getID().toString())));
        getClient(tokenAdmin).perform(get(itemUri))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metadata['dc.rights'][0].value", is(firstCLicense.getName())))
                .andExpect(jsonPath("$.metadata['dc.rights.uri'][0].value", is(firstCLicense.getDefinition())))
                .andExpect(jsonPath("$.metadata['dc.rights.label'][0].value",
                        is(firstCLicense.getNonExtendedClarinLicenseLabel().getLabel())));
        for (Bitstream bitstream : bitstreams) {
            List<ClarinLicenseResourceMapping> mappings =
                    clarinLicenseResourceMappingService.findByBitstreamUUID(context, bitstream.getID());
            Assert.assertEquals(1, mappings.size());
            Assert.assertEquals(firstCLicense.getID(), mappings.get(0).getLicense().getID());
        }

        // the id -1 only detaches the current license
        getClient(tokenAdmin).perform(put(itemUri + "/bundles").param("licenseID", "-1"))
                .andExpect(status().isOk());
        getClient(tokenAdmin).perform(get(itemUri))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metadata['dc.rights']").doesNotExist())
                .andExpect(jsonPath("$.metadata['dc.rights.uri']").doesNotExist())
                .andExpect(jsonPath("$.metadata['dc.rights.label']").doesNotExist());
        for (Bitstream bitstream : bitstreams) {
            Assert.assertTrue(clarinLicenseResourceMappingService.findByBitstreamUUID(context, bitstream.getID())
                    .isEmpty());
        }
    }

    /**
     * When the new license does not exist anymore, the item keeps its current license.
     */
    @Test
    public void updateLicenseForBundleKeepsLicenseWhenNewOneDoesNotExist() throws Exception {
        context.turnOffAuthorisationSystem();
        Collection col = CollectionBuilder.createCollection(context, parentCommunity).withName("Bundle col").build();
        Item item = ItemBuilder.createItem(context, col).withTitle("Item with license").build();
        Bitstream bitstream = BitstreamBuilder.createBitstream(context, item, toInputStream("test", UTF_8))
                .withName("file.txt")
                .build();
        context.restoreAuthSystemState();
        String tokenAdmin = getAuthToken(admin.getEmail(), password);
        String itemUri = "/api/core/items/" + item.getID();
        getClient(tokenAdmin).perform(put(itemUri + "/bundles")
                        .param("licenseID", String.valueOf(firstCLicense.getID())))
                .andExpect(status().isOk());

        getClient(tokenAdmin).perform(put(itemUri + "/bundles")
                        .param("licenseID", String.valueOf(Integer.MAX_VALUE)))
                .andExpect(status().isUnprocessableEntity());

        getClient(tokenAdmin).perform(get(itemUri))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metadata['dc.rights'][0].value", is(firstCLicense.getName())));
        List<ClarinLicenseResourceMapping> mappings =
                clarinLicenseResourceMappingService.findByBitstreamUUID(context, bitstream.getID());
        Assert.assertEquals(1, mappings.size());
        Assert.assertEquals(firstCLicense.getID(), mappings.get(0).getLicense().getID());
    }

    /**
     * The license PUT needs ADD on the item: 403 for a user with only WRITE, 401 for an anonymous call.
     */
    @Test
    public void updateLicenseForBundleNeedsAddRightsOnItem() throws Exception {
        context.turnOffAuthorisationSystem();
        ResourcePolicyBuilder.createResourcePolicy(context, eperson, null)
                .withDspaceObject(publicItem2)
                .withAction(Constants.WRITE)
                .build();
        context.restoreAuthSystemState();
        String tokenEPerson = getAuthToken(eperson.getEmail(), password);
        getClient(tokenEPerson).perform(put("/api/core/items/" + publicItem2.getID() + "/bundles")
                .param("licenseID", String.valueOf(firstCLicense.getID())))
                .andExpect(status().isForbidden());
        getClient().perform(put("/api/core/items/" + publicItem2.getID() + "/bundles")
                .param("licenseID", String.valueOf(firstCLicense.getID())))
                .andExpect(status().isUnauthorized());
    }

    // 405 - licences have no PATCH, for any caller
    @Test
    public void patchClarinLicenseIsNotAllowedForAnonymous() throws Exception {
        getClient().perform(patch(BASE_URI + "/" + firstCLicense.getID())
                .content(getLicenseNamePatch())
                .contentType(MediaType.APPLICATION_JSON_PATCH_JSON))
                .andExpect(status().isMethodNotAllowed());

        getClient().perform(get(BASE_URI + "/" + firstCLicense.getID()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name", is(firstCLicense.getName())));
    }

    // 405 - an unknown id with an empty patch used to end in a server error
    @Test
    public void patchUnknownClarinLicenseIsNotAllowed() throws Exception {
        getClient().perform(patch(BASE_URI + "/" + Integer.MAX_VALUE)
                .content("[]")
                .contentType(MediaType.APPLICATION_JSON_PATCH_JSON))
                .andExpect(status().isMethodNotAllowed());
    }

    @Test
    public void patchClarinLicenseIsNotAllowedForAdmin() throws Exception {
        String authTokenAdmin = getAuthToken(admin.getEmail(), password);
        getClient(authTokenAdmin).perform(patch(BASE_URI + "/" + firstCLicense.getID())
                .content(getLicenseNamePatch())
                .contentType(MediaType.APPLICATION_JSON_PATCH_JSON))
                .andExpect(status().isMethodNotAllowed());

        getClient(authTokenAdmin).perform(get(BASE_URI + "/" + firstCLicense.getID()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name", is(firstCLicense.getName())));
    }

    // 405 - the removed PATCH never looked up a licence, it loaded a workspace item by the path id,
    // so passing the submitter's own workspace item id was enough; no licence with that id is needed
    @Test
    public void patchWithWorkspaceItemIdDoesNotChangeTheWorkspaceItem() throws Exception {
        context.turnOffAuthorisationSystem();
        Collection collection = CollectionBuilder.createCollection(context, parentCommunity)
                .withName("Submission collection")
                .withSubmitterGroup(eperson)
                .build();
        context.setCurrentUser(eperson);
        WorkspaceItem workspaceItem = WorkspaceItemBuilder.createWorkspaceItem(context, collection)
                .withTitle("Submitter's workspace item")
                .build();
        context.restoreAuthSystemState();

        String authTokenSubmitter = getAuthToken(eperson.getEmail(), password);
        getClient(authTokenSubmitter).perform(patch(BASE_URI + "/" + workspaceItem.getID())
                .content(getLicenseNamePatch())
                .contentType(MediaType.APPLICATION_JSON_PATCH_JSON))
                .andExpect(status().isMethodNotAllowed());

        String authTokenAdmin = getAuthToken(admin.getEmail(), password);
        getClient(authTokenAdmin).perform(get("/api/core/items/" + workspaceItem.getItem().getID()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metadata['dc.title'][0].value", is("Submitter's workspace item")))
                .andExpect(jsonPath("$.metadata['dc.rights.license']").doesNotExist());
    }

    private String getLicenseNamePatch() {
        List<Operation> operations = List.of(new ReplaceOperation("/name", "Changed by PATCH"));
        return getPatchContent(operations);
    }

    private ClarinLicenseLabel getNonExtendedLicenseLabel(List<ClarinLicenseLabel> clarinLicenseLabelList) {
        for (ClarinLicenseLabel clarinLicenseLabel : clarinLicenseLabelList) {
            if (clarinLicenseLabel.isExtended()) {
                continue;
            }
            return clarinLicenseLabel;
        }
        return null;
    }

    private ClarinLicenseLabel getExtendedLicenseLabels(List<ClarinLicenseLabel> clarinLicenseLabelList) {
        for (ClarinLicenseLabel clarinLicenseLabel : clarinLicenseLabelList) {
            if (!clarinLicenseLabel.isExtended()) {
                continue;
            }
            return clarinLicenseLabel;
        }
        return null;
    }

    private void testRequestWithIncorrectPageable(String uri,
                                                  String nameValue,
                                                  int expectedTotal,
                                                  int pageNumber) throws Exception {
        String authTokenAdmin = getAuthToken(admin.getEmail(), password);
        MockHttpServletRequestBuilder mockBuilder = get(BASE_URI + uri)
                .param("page", String.valueOf(pageNumber));
        if (nameValue != null) {
            mockBuilder = mockBuilder.param("name", nameValue);
        }

        getClient(authTokenAdmin).perform(mockBuilder)
                .andExpect(status().isOk())
                .andExpect(content().contentType(contentType))
                .andExpect(jsonPath("$._embedded").doesNotExist())
                .andExpect(jsonPath("$._links.self.href", Matchers.containsString(BASE_URI)))
                .andExpect(jsonPath("$.page.size", Matchers.equalTo(DEFAULT_PAGE_SIZE)))
                .andExpect(jsonPath("$.page.totalElements", Matchers.equalTo(expectedTotal)))
                .andExpect(jsonPath("$.page.totalPages", Matchers.equalTo(1)))
                .andExpect(jsonPath("$.page.number", Matchers.equalTo(pageNumber)));
    }

}
