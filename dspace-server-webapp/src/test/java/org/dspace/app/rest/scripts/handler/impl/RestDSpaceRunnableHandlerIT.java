/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.rest.scripts.handler.impl;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import java.util.LinkedList;
import java.util.Set;

import org.dspace.app.rest.test.AbstractControllerIntegrationTest;
import org.dspace.authorize.service.AuthorizeService;
import org.dspace.builder.EPersonBuilder;
import org.dspace.builder.ProcessBuilder;
import org.dspace.content.Bitstream;
import org.dspace.content.ProcessStatus;
import org.dspace.core.Constants;
import org.dspace.core.Context;
import org.dspace.eperson.EPerson;
import org.dspace.eperson.service.EPersonService;
import org.dspace.scripts.Process;
import org.dspace.scripts.service.ProcessService;
import org.junit.After;
import org.junit.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Lifecycle of a script process run through the REST handler when its owner changes or is deleted
 * while the script runs.
 */
public class RestDSpaceRunnableHandlerIT extends AbstractControllerIntegrationTest {

    private static final String SCRIPT_NAME = "mock-script";

    @Autowired
    private ProcessService processService;

    @Autowired
    private EPersonService ePersonService;

    @Autowired
    private AuthorizeService authorizeService;

    private Integer processId;

    @After
    public void deleteProcess() throws Exception {
        ProcessBuilder.deleteProcess(processId);
    }

    @Test
    public void completesProcessAfterOwnerChangedTheirName() throws Exception {
        EPerson owner = createOwner("renamed-owner@example.com");
        RestDSpaceRunnableHandler handler = createHandler(owner);
        renameOwner(owner);

        handler.start();
        handler.handleCompletion();

        try (Context check = new Context()) {
            Process process = processService.find(check, processId);
            assertThat(process.getProcessStatus(), is(ProcessStatus.COMPLETED));
            // The owner keeps access to the log of their process
            Bitstream logBitstream = processService.getBitstream(check, process, Process.OUTPUT_TYPE);
            assertThat(logBitstream, notNullValue());
            assertThat(authorizeService.authorizeActionBoolean(check, check.reloadEntity(owner), logBitstream,
                                                               Constants.READ, false), is(true));
        }
    }

    @Test
    public void ownerLoadedBeforeTheirNameChangedStillOwnsTheProcess() throws Exception {
        EPerson owner = createOwner("stale-owner@example.com");
        createHandler(owner);
        renameOwner(owner);

        try (Context check = new Context()) {
            check.setCurrentUser(owner);
            Process process = processService.find(check, processId);
            assertThat(processService.authorizeActionBoolean(check, process), is(true));
        }
    }

    @Test
    public void completesProcessWhoseOwnerWasDeletedWhileRunning() throws Exception {
        EPerson owner = createOwner("deleted-owner@example.com");
        RestDSpaceRunnableHandler handler = createHandler(owner);
        handler.start();

        context.turnOffAuthorisationSystem();
        ePersonService.delete(context, context.reloadEntity(owner));
        context.restoreAuthSystemState();
        context.commit();

        handler.handleCompletion();

        try (Context check = new Context()) {
            Process process = processService.find(check, processId);
            assertThat(process.getProcessStatus(), is(ProcessStatus.COMPLETED));
            assertThat(process.getEPerson(), nullValue());
            Bitstream logBitstream = processService.getBitstream(check, process, Process.OUTPUT_TYPE);
            assertThat(logBitstream, notNullValue());
            assertThat(authorizeService.getPolicies(check, logBitstream), empty());
        }
    }

    private EPerson createOwner(String email) throws Exception {
        context.turnOffAuthorisationSystem();
        EPerson owner = EPersonBuilder.createEPerson(context)
                                      .withEmail(email)
                                      .withNameInMetadata("Script", "Owner")
                                      .build();
        context.restoreAuthSystemState();
        context.commit();
        return owner;
    }

    /**
     * Changes the owner's name in the database while the given instance keeps the old one, like the owner held
     * by a handler while its script runs.
     */
    private void renameOwner(EPerson owner) throws Exception {
        context.uncacheEntity(owner);
        context.turnOffAuthorisationSystem();
        EPerson renamed = ePersonService.find(context, owner.getID());
        renamed.setLastName(context, "Renamed");
        ePersonService.update(context, renamed);
        context.restoreAuthSystemState();
        context.commit();
    }

    private RestDSpaceRunnableHandler createHandler(EPerson owner) {
        RestDSpaceRunnableHandler handler = new RestDSpaceRunnableHandler(owner, SCRIPT_NAME, new LinkedList<>(),
                                                                          Set.of());
        try (Context lookup = new Context()) {
            processId = handler.getProcess(lookup).getID();
        }
        return handler;
    }
}
