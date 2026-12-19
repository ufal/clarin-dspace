/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.harvest;

import static org.junit.Assert.assertEquals;

import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.dspace.AbstractIntegrationTestWithDatabase;
import org.dspace.builder.CollectionBuilder;
import org.dspace.builder.CommunityBuilder;
import org.dspace.content.Collection;
import org.dspace.content.Community;
import org.dspace.harvest.HarvestedCollection;
import org.dspace.harvest.factory.HarvestServiceFactory;
import org.dspace.harvest.service.HarvestedCollectionService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Integration tests for the harvest command line script.
 */
public class HarvestCliIT extends AbstractIntegrationTestWithDatabase {

    private static final String OAI_ROOT = "<OAI-PMH xmlns=\"http://www.openarchives.org/OAI/2.0/\" "
        + "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xsi:schemaLocation=\""
        + "http://www.openarchives.org/OAI/2.0/ http://www.openarchives.org/OAI/2.0/OAI-PMH.xsd\">"
        + "<responseDate>2026-12-09T00:00:00Z</responseDate><request>oai</request>";

    private final HarvestedCollectionService harvestedCollectionService =
        HarvestServiceFactory.getInstance().getHarvestedCollectionService();

    private MockWebServer oaiServer;

    @Before
    public void startOaiServer() throws Exception {
        oaiServer = new MockWebServer();
        oaiServer.setDispatcher(new EmptyOaiSource());
        oaiServer.start();
    }

    @After
    public void stopOaiServer() throws Exception {
        oaiServer.shutdown();
    }

    @Test
    public void aRunStartedByHandRetriesACollectionInUnknownErrorStatus() throws Exception {
        context.turnOffAuthorisationSystem();
        Community community = CommunityBuilder.createCommunity(context).build();
        Collection collection = CollectionBuilder.createCollection(context, community).build();
        HarvestedCollection harvestRow = harvestedCollectionService.create(context, collection);
        harvestRow.setHarvestParams(HarvestedCollection.TYPE_DMD, oaiServer.url("/oai/request").toString(),
                                    "all", "dc");
        // the status a harvest leaves when records were postponed, and the one the scheduler skips
        harvestRow.setHarvestStatus(HarvestedCollection.STATUS_UNKNOWN_ERROR);
        harvestedCollectionService.update(context, harvestRow);
        context.restoreAuthSystemState();
        context.commit();

        // before, the harvester refused to start with "Provided collection is not set up for harvesting"
        runDSpaceScript("harvest", "-r", "-c", collection.getID().toString(), "-e", admin.getEmail());

        context.uncacheEntity(harvestRow);
        HarvestedCollection after = harvestedCollectionService.find(context, context.reloadEntity(collection));
        assertEquals(HarvestedCollection.STATUS_READY, after.getHarvestStatus());
        assertEquals("OAI server did not contain any updates", after.getHarvestMessage());
    }

    /**
     * An OAI-PMH source that offers oai_dc and has no records.
     */
    private static class EmptyOaiSource extends Dispatcher {
        @Override
        public MockResponse dispatch(RecordedRequest request) {
            String path = String.valueOf(request.getPath());
            String body;
            if (path.contains("verb=Identify")) {
                body = "<Identify><repositoryName>test</repositoryName><baseURL>oai</baseURL>"
                    + "<protocolVersion>2.0</protocolVersion><adminEmail>a@b.c</adminEmail>"
                    + "<earliestDatestamp>2000-01-01T00:00:00Z</earliestDatestamp><deletedRecord>no</deletedRecord>"
                    + "<granularity>YYYY-MM-DDThh:mm:ssZ</granularity></Identify>";
            } else if (path.contains("verb=ListMetadataFormats")) {
                body = "<ListMetadataFormats><metadataFormat><metadataPrefix>oai_dc</metadataPrefix>"
                    + "<schema>x</schema><metadataNamespace>http://www.openarchives.org/OAI/2.0/oai_dc/"
                    + "</metadataNamespace></metadataFormat></ListMetadataFormats>";
            } else if (request.getRequestUrl().queryParameter("until").matches(".*T\\d\\d:\\d\\d:\\d\\dZ")) {
                body = "<error code=\"noRecordsMatch\">no records</error>";
            } else {
                body = "<error code=\"badArgument\">until is not a date in this granularity</error>";
            }
            return new MockResponse().setHeader("Content-Type", "text/xml; charset=utf-8")
                                     .setBody(OAI_ROOT + body + "</OAI-PMH>");
        }
    }
}
