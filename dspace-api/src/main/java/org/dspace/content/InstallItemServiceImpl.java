/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.content;

import java.io.IOException;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.dspace.authorize.AuthorizeException;
import org.dspace.authorize.ResourcePolicy;
import org.dspace.authorize.service.ResourcePolicyService;
import org.dspace.content.factory.ContentServiceFactory;
import org.dspace.content.logic.Filter;
import org.dspace.content.logic.FilterUtils;
import org.dspace.content.service.CollectionService;
import org.dspace.content.service.InstallItemService;
import org.dspace.content.service.ItemService;
import org.dspace.core.Constants;
import org.dspace.core.Context;
import org.dspace.discovery.IsoLangCodes;
import org.dspace.embargo.service.EmbargoService;
import org.dspace.eperson.EPerson;
import org.dspace.eperson.service.GroupService;
import org.dspace.event.Event;
import org.dspace.handle.service.HandleService;
import org.dspace.identifier.Identifier;
import org.dspace.identifier.IdentifierException;
import org.dspace.identifier.service.IdentifierService;
import org.dspace.services.ConfigurationService;
import org.dspace.supervision.SupervisionOrder;
import org.dspace.supervision.service.SupervisionOrderService;
import org.dspace.versioning.Version;
import org.dspace.versioning.service.VersionHistoryService;
import org.dspace.versioning.service.VersioningService;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Support to install an Item in the archive.
 *
 * @author dstuve
 * @version $Revision$
 */
public class InstallItemServiceImpl implements InstallItemService {

    // CLARIN: detail prefix of the transient event published when a workspace item's owning collection
    // is set, so HandleServiceImpl can choose the per-community PID prefix at install time (the handle is
    // minted before setOwningCollection persists the collection on multi-prefix deployments).
    public static final String SET_OWNING_COLLECTION_EVENT_DETAIL = "setCollection:";

    @Autowired(required = true)
    protected ContentServiceFactory contentServiceFactory;
    @Autowired(required = true)
    protected CollectionService collectionService;
    @Autowired(required = true)
    protected EmbargoService embargoService;
    @Autowired(required = true)
    protected IdentifierService identifierService;
    @Autowired(required = true)
    protected ItemService itemService;
    @Autowired(required = true)
    protected SupervisionOrderService supervisionOrderService;
    @Autowired(required = false)
    private ResourcePolicyService resourcePolicyService;
    @Autowired(required = true)
    protected GroupService groupService;
    @Autowired(required = true)
    protected VersioningService versioningService;
    @Autowired(required = true)
    protected VersionHistoryService versionHistoryService;
    @Autowired(required = true)
    protected HandleService handleService;

    Logger log = LogManager.getLogger(InstallItemServiceImpl.class);

    @Autowired
    protected ConfigurationService configurationService;

    protected InstallItemServiceImpl() {
    }

    @Override
    public Item installItem(Context c, InProgressSubmission is)
        throws SQLException, AuthorizeException {
        return installItem(c, is, null);
    }

    @Override
    public Item installItem(Context c, InProgressSubmission is,
                            String suppliedHandle) throws SQLException,
        AuthorizeException {
        Item item = is.getItem();
        Collection collection = is.getCollection();
        // CLARIN: a handle from the submission can be older than the title, see identifiers.submission.register.
        // Not for a researcher profile, it is not finished here.
        boolean updateHandleMetadata = suppliedHandle == null && item.getHandle() != null
            && itemService.getMetadataFirstValue(item, "dspace", "object", "owner", Item.ANY) == null;
        // Get map of filters to use for identifier types.
        Map<Class<? extends Identifier>, Filter> filters = FilterUtils.getIdentifierFilters(false);
        try {
            if (suppliedHandle == null) {
                // Register with the filters we've set up
                identifierService.register(c, item, filters);
            } else {
                // This will register the handle but a pending DOI won't be compatible and so won't be registered
                identifierService.register(c, item, suppliedHandle);
            }
        } catch (IdentifierException e) {
            throw new RuntimeException("Can't create an Identifier!", e);
        }

        populateMetadata(c, item);

        // Finish up / archive the item
        item = finishItem(c, item, is);

        fixRelationMetadata(c, item);

        // As this is a BRAND NEW item, as a final step we need to remove the
        // submitter item policies created during deposit and replace them with
        // the default policies from the collection.
        itemService.inheritCollectionDefaultPolicies(c, item, collection, false);

        //Allow submitter to edit item
        if (isCollectionAllowedForSubmitterEditing(item.getOwningCollection()) &&
                isInSubmitGroup(c, item.getSubmitter(), item.getOwningCollection())) {
            createResourcePolicy(c, item, Constants.WRITE);
        }

        if (updateHandleMetadata) {
            try {
                handleService.updateHandleMetadata(c, item);
            } catch (IOException e) {
                log.error("Cannot update the metadata of the handle {}", item.getHandle(), e);
            }
        }

        return item;
    }

    @Override
    public Item restoreItem(Context c, InProgressSubmission is,
                            String suppliedHandle)
        throws SQLException, IOException, AuthorizeException {
        Item item = is.getItem();

        try {
            if (suppliedHandle == null) {
                identifierService.register(c, item);
            } else {
                identifierService.register(c, item, suppliedHandle);
            }
        } catch (IdentifierException e) {
            throw new RuntimeException("Can't create an Identifier!");
        }

        // Even though we are restoring an item it may not have the proper dates. So let's
        // double check its associated date(s)
        DCDate now = DCDate.getCurrent();

        // If the item doesn't have a date.accessioned, set it to today
        List<MetadataValue> dateAccessioned = itemService
            .getMetadata(item, MetadataSchemaEnum.DC.getName(), "date", "accessioned", Item.ANY);
        if (dateAccessioned.isEmpty()) {
            itemService.addMetadata(c, item, MetadataSchemaEnum.DC.getName(),
                                    "date", "accessioned", null, now.toString());
        }

        // If issue date is set as "today" (literal string), then set it to current date
        // In the below loop, we temporarily clear all issued dates and re-add, one-by-one,
        // replacing "today" with today's date.
        // NOTE: As of DSpace 4.0, DSpace no longer sets an issue date by default
        List<MetadataValue> currentDateIssued = itemService
            .getMetadata(item, MetadataSchemaEnum.DC.getName(), "date", "issued", Item.ANY);
        itemService.clearMetadata(c, item, MetadataSchemaEnum.DC.getName(), "date", "issued", Item.ANY);
        for (MetadataValue dcv : currentDateIssued) {
            if (dcv.getValue() != null && dcv.getValue().equalsIgnoreCase("today")) {
                DCDate issued = new DCDate(now.getYear(), now.getMonth(), now.getDay(), -1, -1, -1);
                itemService.addMetadata(c, item, dcv.getMetadataField(), dcv.getLanguage(), issued.toString());
            } else if (dcv.getValue() != null) {
                itemService.addMetadata(c, item, dcv.getMetadataField(), dcv.getLanguage(), dcv.getValue());
            }
        }

        // Record that the item was restored
        String provDescription = "Restored into DSpace on " + now + " (GMT).";
        itemService.addMetadata(c, item, MetadataSchemaEnum.DC.getName(),
                                "description", "provenance", "en", provDescription);

        return finishItem(c, item, is);
    }

    protected void populateMetadata(Context c, Item item)
        throws SQLException, AuthorizeException {
        // create accession date
        DCDate now = DCDate.getCurrent();
        itemService.addMetadata(c, item, MetadataSchemaEnum.DC.getName(),
                                "date", "accessioned", null, now.toString());

        // CLARIN: add date available if not under embargo, otherwise it will
        // be set when the embargo is lifted.
        // this will flush out fatal embargo metadata
        // problems before we set inArchive.
        if (embargoService.getEmbargoTermsAsDate(c, item) == null) {
            itemService.addMetadata(c, item, MetadataSchemaEnum.DC.getName(),
                                    "date", "available", null, now.toString());
        }

        // If issue date is set as "today" (literal string), then set it to current date
        // In the below loop, we temporarily clear all issued dates and re-add, one-by-one,
        // replacing "today" with today's date.
        // NOTE: As of DSpace 4.0, DSpace no longer sets an issue date by default
        List<MetadataValue> currentDateIssued = itemService
            .getMetadata(item, MetadataSchemaEnum.DC.getName(), "date", "issued", Item.ANY);
        itemService.clearMetadata(c, item, MetadataSchemaEnum.DC.getName(), "date", "issued", Item.ANY);
        for (MetadataValue dcv : currentDateIssued) {
            if (dcv.getValue() != null && dcv.getValue().equalsIgnoreCase("today")) {
                DCDate issued = new DCDate(now.getYear(), now.getMonth(), now.getDay(), -1, -1, -1);
                itemService.addMetadata(c, item, dcv.getMetadataField(), dcv.getLanguage(), issued.toString());
            } else if (dcv.getValue() != null) {
                itemService.addMetadata(c, item, dcv.getMetadataField(), dcv.getLanguage(), dcv.getValue());
            }
        }

        String provDescription = "Made available in DSpace on " + now
            + " (GMT). " + getBitstreamProvenanceMessage(c, item);

        // If an issue date was passed in and it wasn't set to "today" (literal string)
        // then note this previous issue date in provenance message
        if (!currentDateIssued.isEmpty()) {
            String previousDateIssued = currentDateIssued.get(0).getValue();
            if (previousDateIssued != null && !previousDateIssued.equalsIgnoreCase("today")) {
                DCDate d = new DCDate(previousDateIssued);
                provDescription = provDescription + "  Previous issue date: "
                    + d.toString();
            }
        }

        // Add provenance description
        itemService.addMetadata(c, item, MetadataSchemaEnum.DC.getName(),
                                "description", "provenance", "en", provDescription);

        // CLARIN: Add language name into metadata. The lang name is fetched from the `lang_codes.txt`.
        addLanguageNameToMetadata(c, item);
    }

    /**
     * Final housekeeping when adding a new Item into the archive.
     * This method is used by *both* installItem() and restoreItem(),
     * so all actions here will be run for a newly added item or a restored item.
     *
     * @param c    DSpace Context
     * @param item Item in question
     * @param is   InProgressSubmission object
     * @return final "archived" Item
     * @throws SQLException       if database error
     * @throws AuthorizeException if authorization error
     */
    protected Item finishItem(Context c, Item item, InProgressSubmission is)
        throws SQLException, AuthorizeException {
        // create collection2item mapping
        collectionService.addItem(c, is.getCollection(), item);

        // set owning collection
        item.setOwningCollection(is.getCollection());

        // set in_archive=true
        item.setArchived(true);

        // save changes ;-)
        itemService.update(c, item);

        // Notify interested parties of newly archived Item
        c.addEvent(new Event(Event.INSTALL, Constants.ITEM, item.getID(),
                             item.getHandle(), itemService.getIdentifiers(c, item)));

        // remove in-progress submission
        contentServiceFactory.getInProgressSubmissionService(is).deleteWrapper(c, is);

        // set embargo lift date and take away read access if indicated.
        embargoService.setEmbargo(c, item);

        // delete all related supervision orders
        deleteSupervisionOrders(c, item);

        return item;
    }

    private void deleteSupervisionOrders(Context c, Item item) throws SQLException, AuthorizeException {
        List<SupervisionOrder> supervisionOrders = supervisionOrderService.findByItem(c, item);
        for (SupervisionOrder supervisionOrder : supervisionOrders) {
            supervisionOrderService.delete(c, supervisionOrder);
        }
    }

    @Override
    public String getBitstreamProvenanceMessage(Context context, Item myitem)
        throws SQLException {
        // Get non-internal format bitstreams
        List<Bitstream> bitstreams = itemService.getNonInternalBitstreams(context, myitem);

        // Create provenance description
        StringBuilder myMessage = new StringBuilder();
        myMessage.append("No. of bitstreams: ").append(bitstreams.size()).append("\n");

        // Add sizes and checksums of bitstreams
        for (Bitstream bitstream : bitstreams) {
            myMessage.append(bitstream.getName()).append(": ")
                     .append(bitstream.getSizeBytes()).append(" bytes, checksum: ")
                     .append(bitstream.getChecksum()).append(" (")
                     .append(bitstream.getChecksumAlgorithm()).append(")\n");
        }

        return myMessage.toString();
    }

    @Override
    public String getSubmittedByProvenanceMessage(Context context, Item item) throws SQLException {
        // get date
        DCDate now = DCDate.getCurrent();

        // Create provenance description
        StringBuffer provmessage = new StringBuffer();

        //behavior to generate provenance message, if set true, personal data (e.g. email) of submitter will be hidden
        //default value false, personal data of submitter will be shown in provenance message
        String isProvenancePrivacyActiveProperty =
                configurationService.getProperty("metadata.privacy.dc.description.provenance", "false");
        boolean isProvenancePrivacyActive = Boolean.parseBoolean(isProvenancePrivacyActiveProperty);

        if (item.getSubmitter() != null && !isProvenancePrivacyActive) {
            provmessage.append("Submitted by ").append(item.getSubmitter().getFullName())
                    .append(" (").append(item.getSubmitter().getEmail()).append(") on ")
                    .append(now.toString());
        } else {
            // else, null submitter
            provmessage.append("Submitted by unknown (probably automated or submitter hidden) on ")
                    .append(now.toString());
        }
        provmessage.append("\n");

        // add sizes and checksums of bitstreams
        provmessage.append(getBitstreamProvenanceMessage(context, item));
        return provmessage.toString();
    }

    /**
     * Language is stored in the metadatavalue in the ISO format e.g., `fra, cse,..` and not in the human satisfying
     * format e.g., `France, Czech`. This method converts ISO format into human satisfying format e.g., `cse -> Czech`
     * and stores it into `local.language.name` metadata field.
     * @param c
     * @param item
     * @throws SQLException
     */
    private void addLanguageNameToMetadata(Context c, Item item) throws SQLException {
        itemService.clearMetadata(c, item, "local", "language", "name", null);
        List<MetadataValue> languageMetadata = itemService.getMetadataByMetadataString(item, "dc.language.iso");
        for (MetadataValue mv: languageMetadata) {
            if (StringUtils.isBlank(mv.getValue())) {
                log.error("Cannot get name of the iso language (`dc.language.iso`) because the value is blank.");
                return;
            }
            String langName = IsoLangCodes
                    .getLangForCode(mv.getValue());
            if (StringUtils.isBlank(langName)) {
                log.error(String
                        .format("No language found for iso code %s",
                                langName));
                return;
            }
            itemService.addMetadata(c, item, "local", "language", "name", null, langName);
        }
    }

    /**
     * Checks if the provided collection is allowed for submitter metadata editing.
     *
     * This method retrieves a list of allowed collection names and IDs from the system configuration,
     * and checks if the given collection's name or ID matches any of the allowed values.
     *
     * @param collection The collection to be checked.
     * @return True if the collection's name or ID is in the allowed list for submitter editing, false otherwise.
     * @throws SQLException If there is an issue retrieving the configuration or querying the database.
     */
    private boolean isCollectionAllowedForSubmitterEditing(Collection collection) throws SQLException {
        if (Objects.isNull(collection)) {
            return false;
        }
        // Retrieve the allowed collections for submitter edition as an array
        String[] editableCollections = configurationService.getArrayProperty("allow.edit.metadata", new String[] {});

        if (Objects.isNull(editableCollections) || editableCollections.length == 0) {
            return false;
        }

        Set<String> allowedNamesOrIds = new HashSet<>(Arrays.asList(editableCollections));

        // Check if the provided collection's name or ID is in the allowed set
        return allowedNamesOrIds.contains(collection.getName()) ||
                allowedNamesOrIds.contains(collection.getID().toString());
    }

    /**
     * Checks if the given ePerson is in the submit group of the collection.
     * A submit group is identified by the name containing "SUBMIT" and the collection UUID.
     *
     * @param context           The current DSpace context.
     * @param ePerson           the EPerson that is checked to be member of the collection submit group
     * @param collection        the collection
     * @return true if the EPerson is a member (direct or indirect) of a submit group, false otherwise
     */
    private boolean isInSubmitGroup(Context context, EPerson ePerson, Collection collection) throws SQLException {
        return groupService.isMember(context, ePerson, "COLLECTION_" + collection.getID() + "_SUBMIT");
    }

    /**
     * Creates a resource policy for an item, granting the specified action to the current user.
     *
     * @param context The current DSpace context.
     * @param item The item for which the resource policy is being created.
     * @param action The action to be assigned to the resource policy (e.g., write, read).
     * @throws SQLException If there is an issue interacting with the database.
     * @throws AuthorizeException If the current user does not have sufficient authorization
     *                            to create the resource policy.
     */
    private void createResourcePolicy(Context context, Item item, int action) throws SQLException, AuthorizeException {
        context.turnOffAuthorisationSystem();
        ResourcePolicy resPol = resourcePolicyService.create(context, item.getSubmitter(), null);
        resPol.setAction(action);
        resPol.setdSpaceObject(item);
        context.restoreAuthSystemState();
    }

    /**
     * This method adds the "dc.relation.isreplacedby" metadata field to the previous item, if exists.
     *
     * @param c Context
     * @param item Item being installed
     * @throws SQLException If there is an issue interacting with the database.
     */
    private void fixRelationMetadata(Context c, Item item) throws SQLException, AuthorizeException {
        String dcRelationReplaces = itemService.getMetadataFirstValue(item, "dc", "relation", "replaces", Item.ANY);
        if (dcRelationReplaces == null) {
            // nothing need to be done if the new item doesn't have "dc.relation.replaces" metadata field
            return;
        }
        Version itemVersion = versioningService.getVersion(c, item);
        if (itemVersion != null) {
            Version previousItemVersion =
                    versionHistoryService.getPrevious(c, itemVersion.getVersionHistory(), itemVersion);
            if (previousItemVersion != null) {
                Item previousItem = previousItemVersion.getItem();
                if (previousItem != null) {
                    String previousIdentifierUri =
                            itemService.getMetadataFirstValue(previousItem, "dc", "identifier", "uri", Item.ANY);
                    if (dcRelationReplaces.equals(previousIdentifierUri)) {
                        // set "dc.relation.isreplacedby" metadata field to the previous item,
                        // pointing to the handle of the new item
                        // reload the previous item to avoid "detached entity" error
                        // when updating it in the setIsReplacedByMetadata() method
                        setIsReplacedByMetadata(c, c.reloadEntity(previousItem), item);
                    }
                }
            }
        }
    }

    private void setIsReplacedByMetadata(Context c, Item previousItem, Item newItem)
            throws SQLException, AuthorizeException {
        String identifierUri = itemService.getMetadataFirstValue(newItem, "dc", "identifier","uri", Item.ANY);
        if (StringUtils.isBlank(identifierUri)) {
            log.warn("The new item (id: {}) doesn't have the metadata dc.identifier.uri, " +
                            "so it's not possible to add dc.relation.isreplacedby to the previous item",
                    newItem.getID());
        } else {
            boolean isReplacedByAlreadyExists =
                    itemService.getMetadata(previousItem, "dc", "relation", "isreplacedby", Item.ANY)
                            .stream()
                            .anyMatch(m -> identifierUri.equals(m.getValue()));
            if (!isReplacedByAlreadyExists) {
                itemService.addMetadata(c, previousItem, "dc", "relation", "isreplacedby", null, identifierUri);
                try {
                    c.turnOffAuthorisationSystem();
                    itemService.update(c, previousItem);
                } catch (AuthorizeException e) {
                    throw new SQLException("Unable to update previous item after adding dc.relation.isreplacedby", e);
                } finally {
                    c.restoreAuthSystemState();
                }
            }
        }
    }
}
