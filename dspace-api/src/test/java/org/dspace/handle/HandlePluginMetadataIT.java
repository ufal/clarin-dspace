/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.handle;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import net.handle.hdllib.Encoder;
import net.handle.hdllib.HandleValue;
import net.handle.hdllib.Util;
import org.dspace.AbstractIntegrationTestWithDatabase;
import org.dspace.authorize.factory.AuthorizeServiceFactory;
import org.dspace.builder.CollectionBuilder;
import org.dspace.builder.CommunityBuilder;
import org.dspace.builder.ItemBuilder;
import org.dspace.builder.WorkspaceItemBuilder;
import org.dspace.content.Collection;
import org.dspace.content.Item;
import org.dspace.core.Constants;
import org.dspace.eperson.Group;
import org.dspace.eperson.factory.EPersonServiceFactory;
import org.dspace.handle.factory.HandleServiceFactory;
import org.junit.Before;
import org.junit.Test;

/**
 * The handle record has the metadata of an archived item with anonymous READ only.
 */
public class HandlePluginMetadataIT extends AbstractIntegrationTestWithDatabase {

    private static final String TITLE = "Item title";

    private Collection collection;

    @Before
    public void createCollection() {
        context.turnOffAuthorisationSystem();
        parentCommunity = CommunityBuilder.createCommunity(context).withName("Parent Community").build();
        collection = CollectionBuilder.createCollection(context, parentCommunity).build();
    }

    @Test
    public void publicItemHasItsTitleInTheRecord() throws Exception {
        String handle = ItemBuilder.createItem(context, collection).withTitle(TITLE).build().getHandle();
        finishSetup();

        assertEquals(TITLE, HandlePlugin.getMapHandleValues(handle).get("TITLE"));
        assertEquals(TITLE, rawValues(handle).get("TITLE"));
    }

    @Test
    public void itemWithoutAnonymousReadHasOnlyItsUrl() throws Exception {
        Group admins = EPersonServiceFactory.getInstance().getGroupService().findByName(context, Group.ADMIN);
        String handle = ItemBuilder.createItem(context, collection).withTitle(TITLE).withReaderGroup(admins).build()
                .getHandle();
        finishSetup();

        assertOnlyUrl(handle);
    }

    @Test
    public void withdrawnItemHasOnlyItsUrl() throws Exception {
        String handle = ItemBuilder.createItem(context, collection).withTitle(TITLE).withdrawn().build().getHandle();
        finishSetup();

        assertOnlyUrl(handle);
    }

    @Test
    public void unfinishedSubmissionHasOnlyItsUrl() throws Exception {
        Item item = WorkspaceItemBuilder.createWorkspaceItem(context, collection).withTitle(TITLE).build().getItem();
        Group anonymous = EPersonServiceFactory.getInstance().getGroupService().findByName(context, Group.ANONYMOUS);
        AuthorizeServiceFactory.getInstance().getAuthorizeService().addPolicy(context, item, Constants.READ, anonymous);
        String handle = item.getHandle();
        if (handle == null) {
            handle = HandleServiceFactory.getInstance().getHandleService().createHandle(context, item);
        }
        finishSetup();

        assertOnlyUrl(handle);
    }

    private void finishSetup() throws Exception {
        context.commit();
        context.restoreAuthSystemState();
    }

    private void assertOnlyUrl(String handle) throws Exception {
        assertFalse(HandlePlugin.getMapHandleValues(handle).containsKey("TITLE"));
        assertEquals(Set.of("URL"), rawValues(handle).keySet());
    }

    private Map<String, String> rawValues(String handle) throws Exception {
        Map<String, String> values = new HashMap<>();
        for (byte[] raw : new HandlePlugin().getRawHandleValues(Util.encodeString(handle), null, null)) {
            HandleValue value = new HandleValue();
            Encoder.decodeHandleValue(raw, 0, value);
            values.put(value.getTypeAsString(), value.getDataAsString());
        }
        return values;
    }
}
