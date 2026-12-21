/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.xoai.app;

import java.sql.SQLException;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

import org.dspace.content.Bitstream;
import org.dspace.content.Bundle;
import org.dspace.content.Item;
import org.dspace.core.Constants;
import org.dspace.core.Context;
import org.dspace.event.Consumer;
import org.dspace.event.Event;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/**
 * Updates the OAI index after every change of an item, wherever it comes from: REST, a script or the command line.
 */
public class OAIConsumer implements Consumer {

    private final Set<UUID> changedItems = new LinkedHashSet<>();

    private AnnotationConfigApplicationContext applicationContext;
    private XOAI indexer;

    @Override
    public void initialize() {
        // The indexer is created with the first change of an item, most commands do not need it
    }

    @Override
    public void consume(Context ctx, Event event) throws SQLException {
        if (event.getSubjectType() == Constants.ITEM) {
            changedItems.add(event.getSubjectID());
        } else if (event.getObjectType() == Constants.ITEM) {
            // The item was added to a collection or removed from it
            changedItems.add(event.getObjectID());
        } else if (event.getSubjectType() == Constants.BITSTREAM) {
            // The name, the format or a policy of the file
            Bitstream bitstream = (Bitstream) event.getSubject(ctx);
            if (bitstream != null) {
                for (Bundle bundle : bitstream.getBundles()) {
                    bundle.getItems().stream().map(Item::getID).forEach(changedItems::add);
                }
            }
        }
    }

    @Override
    public void end(Context ctx) throws Exception {
        if (changedItems.isEmpty()) {
            return;
        }
        try {
            getIndexer().update(changedItems);
        } finally {
            changedItems.clear();
        }
    }

    @Override
    public void finish(Context ctx) {
        if (applicationContext != null) {
            applicationContext.close();
        }
    }

    private XOAI getIndexer() {
        if (indexer == null) {
            applicationContext = new AnnotationConfigApplicationContext(BasicConfiguration.class);
            // This context has no user, so OAI shows what an anonymous visitor can read. It uses the database session
            // of the current thread, so it sees the changes that are being committed and must not be closed.
            indexer = new XOAI(new Context(), false, false);
            applicationContext.getAutowireCapableBeanFactory().autowireBean(indexer);
        }
        return indexer;
    }
}
