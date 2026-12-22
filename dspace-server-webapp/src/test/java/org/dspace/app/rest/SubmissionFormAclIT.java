/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.rest;

import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;

import jakarta.ws.rs.core.MediaType;
import org.dspace.app.rest.model.patch.AddOperation;
import org.dspace.app.rest.model.patch.MoveOperation;
import org.dspace.app.rest.model.patch.Operation;
import org.dspace.app.rest.model.patch.RemoveOperation;
import org.dspace.app.rest.test.AbstractControllerIntegrationTest;
import org.dspace.builder.CollectionBuilder;
import org.dspace.builder.CommunityBuilder;
import org.dspace.builder.WorkspaceItemBuilder;
import org.dspace.content.Collection;
import org.dspace.content.WorkspaceItem;
import org.junit.Before;
import org.junit.Test;
import org.springframework.test.web.servlet.ResultActions;

/**
 * The form field local.hasCMDI has an ACL that keeps it for admins. The submission PATCH must respect it.
 */
public class SubmissionFormAclIT extends AbstractControllerIntegrationTest {

    private static final String FIELD_PATH = "/sections/traditionalpageone/local.hasCMDI";

    private Collection collection;

    @Before
    public void setUpCollection() throws Exception {
        context.turnOffAuthorisationSystem();
        parentCommunity = CommunityBuilder.createCommunity(context).withName("Parent Community").build();
        collection = CollectionBuilder.createCollection(context, parentCommunity).withName("Collection").build();
        context.restoreAuthSystemState();
    }

    @Test
    public void submitterCannotSetAdminOnlyField() throws Exception {
        WorkspaceItem witem = createSubmittersItem();

        patchAsSubmitter(witem, new AddOperation(FIELD_PATH, List.of(Map.of("value", "yes"))))
                .andExpect(status().isForbidden());

        getClient(getAuthToken(admin.getEmail(), password))
                .perform(get("/api/core/items/" + witem.getItem().getID()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metadata['local.hasCMDI']").doesNotExist());
    }

    @Test
    public void submitterCannotRemoveAdminOnlyField() throws Exception {
        WorkspaceItem witem = createSubmittersItem("yes");

        patchAsSubmitter(witem, new RemoveOperation(FIELD_PATH + "/0"))
                .andExpect(status().isForbidden());

        assertHasCMDI(witem, "yes");
    }

    @Test
    public void submitterCannotMoveValuesOfAdminOnlyField() throws Exception {
        WorkspaceItem witem = createSubmittersItem("yes", "no");

        patchAsSubmitter(witem, new MoveOperation("/sections/traditionalpageone/dc.title/0", FIELD_PATH + "/1"))
                .andExpect(status().isForbidden());

        assertHasCMDI(witem, "yes");
    }

    @Test
    public void removingSectionKeepsAdminOnlyField() throws Exception {
        WorkspaceItem witem = createSubmittersItem("yes");

        patchAsSubmitter(witem, new RemoveOperation("/sections/traditionalpageone"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sections.traditionalpageone['dc.title']").doesNotExist());

        assertHasCMDI(witem, "yes");
    }

    @Test
    public void adminCanSetAdminOnlyField() throws Exception {
        WorkspaceItem witem = createSubmittersItem();

        getClient(getAuthToken(admin.getEmail(), password))
                .perform(patch("/api/submission/workspaceitems/" + witem.getID())
                        .content(getPatchContent(List.of(
                                new AddOperation(FIELD_PATH, List.of(Map.of("value", "yes"))))))
                        .contentType(MediaType.APPLICATION_JSON_PATCH_JSON))
                .andExpect(status().isOk());

        assertHasCMDI(witem, "yes");
    }

    private WorkspaceItem createSubmittersItem(String... hasCMDI) {
        context.turnOffAuthorisationSystem();
        context.setCurrentUser(eperson);
        WorkspaceItemBuilder builder = WorkspaceItemBuilder.createWorkspaceItem(context, collection)
                .withTitle("Item with an admin only field");
        for (String value : hasCMDI) {
            builder.withMetadata("local", "hasCMDI", null, value);
        }
        WorkspaceItem witem = builder.build();
        context.restoreAuthSystemState();
        return witem;
    }

    private ResultActions patchAsSubmitter(WorkspaceItem witem, Operation operation) throws Exception {
        return getClient(getAuthToken(eperson.getEmail(), password))
                .perform(patch("/api/submission/workspaceitems/" + witem.getID())
                        .content(getPatchContent(List.of(operation)))
                        .contentType(MediaType.APPLICATION_JSON_PATCH_JSON));
    }

    private void assertHasCMDI(WorkspaceItem witem, String value) throws Exception {
        getClient(getAuthToken(admin.getEmail(), password))
                .perform(get("/api/core/items/" + witem.getItem().getID()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metadata['local.hasCMDI'][0].value", is(value)));
    }
}
