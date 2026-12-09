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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.dspace.app.rest.test.AbstractControllerIntegrationTest;
import org.dspace.builder.CollectionBuilder;
import org.dspace.builder.CommunityBuilder;
import org.dspace.builder.ItemBuilder;
import org.dspace.content.Collection;
import org.junit.Test;

/**
 * Integration tests of the query syntax that /api/discover/search accepts in the query and filter parameters.
 */
public class DiscoverySearchQueryIT extends AbstractControllerIntegrationTest {

    /**
     * A search query may use the standard query syntax, but not Solr local parameters ("{!...}") or
     * the magic fields "_query_" / "_val_", which change how Solr parses the query. Those are rejected,
     * including when they are nested in the middle of the query or hidden with escape sequences.
     */
    @Test
    public void discoverSearchObjectsRejectsSolrLocalParamsInQuery() throws Exception {
        String join = "{!join from=search.resourceid to=search.resourceid fromIndex=search}*:*";

        getClient().perform(get("/api/discover/search/objects").param("query", join))
                   .andExpect(status().isBadRequest());
        getClient().perform(get("/api/discover/search/objects").param("query", "Local OR " + join))
                   .andExpect(status().isBadRequest());
        getClient().perform(get("/api/discover/search/objects").param("query", "_val_:\"query($q)\""))
                   .andExpect(status().isBadRequest());
        // the standard parser de-escapes before resolving magic fields, so escaped forms are rejected too
        getClient().perform(get("/api/discover/search/objects")
                        .param("query", "\\_query\\_:\"\\{\\!join fromIndex=search}*:*\""))
                   .andExpect(status().isBadRequest());
        getClient().perform(get("/api/discover/search/objects")
                        .param("query", "\\u005Fquery\\u005F:\"x\""))
                   .andExpect(status().isBadRequest());
        // U+3000 is whitespace to the query parser, so it may separate a magic field from its ":"
        getClient().perform(get("/api/discover/search/objects").param("query", "_val_" + (char) 0x3000 + ":1"))
                   .andExpect(status().isBadRequest());
        // the query parser also skips C-style comments between a field name and its ":"
        getClient().perform(get("/api/discover/search/objects").param("query", "_val_ /* c */:1"))
                   .andExpect(status().isBadRequest());
        // the facets endpoint must reject it up front, as it does not report a failed search as a 400
        getClient().perform(get("/api/discover/search/facets").param("query", "{!lucene}*:*"))
                   .andExpect(status().isBadRequest());

        // words that merely contain a magic field name are ordinary search terms
        getClient().perform(get("/api/discover/search/objects").param("query", "cross_val_score my_query_tool"))
                   .andExpect(status().isOk());
    }

    /**
     * A filter value that only looks like a range ("[" ... " TO " ... "]") must not skip escaping.
     * With the stricter range check it is escaped to a single literal term that matches nothing, while a
     * genuine range filter keeps working.
     */
    @Test
    public void discoverSearchObjectsEscapesRangeLikeFilterValue() throws Exception {
        context.turnOffAuthorisationSystem();
        parentCommunity = CommunityBuilder.createCommunity(context).withName("Parent Community").build();
        Collection col = CollectionBuilder.createCollection(context, parentCommunity).withName("Collection").build();
        ItemBuilder.createItem(context, col).withTitle("Range A").build();
        ItemBuilder.createItem(context, col).withTitle("Range B").build();
        context.restoreAuthSystemState();

        String payload = "[zzzz1 TO zzzz2] OR "
                + "{!join from=search.resourceid to=search.resourceid fromIndex=search}*:*"
                + " OR [zzzz1 TO zzzz2]";
        getClient().perform(get("/api/discover/search/objects").param("f.title", payload + ",equals"))
                   .andExpect(status().isOk())
                   .andExpect(jsonPath("$._embedded.searchResult.page.totalElements", is(0)));

        // dateIssued is not a search filter on this branch, so a title range stands in for a genuine range;
        // only the two items have a title between "R" and "S" (not the community or the collection)
        getClient().perform(get("/api/discover/search/objects").param("f.title", "[R TO S],equals"))
                   .andExpect(status().isOk())
                   .andExpect(jsonPath("$._embedded.searchResult.page.totalElements", is(2)));
    }
}
