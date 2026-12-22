/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.content.clarin;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.apache.commons.collections4.CollectionUtils;
import org.dspace.authorize.AuthorizationBitstreamUtils;
import org.dspace.authorize.AuthorizeException;
import org.dspace.authorize.service.AuthorizeService;
import org.dspace.content.Bitstream;
import org.dspace.content.Bundle;
import org.dspace.content.Item;
import org.dspace.content.MetadataValue;
import org.dspace.content.dao.clarin.ClarinLicenseDAO;
import org.dspace.content.service.ItemService;
import org.dspace.content.service.clarin.ClarinLicenseResourceMappingService;
import org.dspace.content.service.clarin.ClarinLicenseService;
import org.dspace.core.Constants;
import org.dspace.core.Context;
import org.dspace.core.LogHelper;
import org.hibernate.ObjectNotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Service implementation for the ClarinLicense object.
 * This class is responsible for all business logic calls for the ClarinLicense object and
 * is autowired by spring. This class should never be accessed directly.
 *
 * @author Milan Majchrak (milan.majchrak at dataquest.sk)
 */
public class ClarinLicenseServiceImpl implements ClarinLicenseService {

    private static final Logger log = LoggerFactory.getLogger(ClarinLicenseServiceImpl.class);

    @Autowired
    ClarinLicenseDAO clarinLicenseDAO;

    @Autowired
    AuthorizeService authorizeService;

    @Autowired
    ItemService itemService;

    @Autowired
    ClarinLicenseResourceMappingService clarinLicenseResourceMappingService;

    @Override
    public ClarinLicense create(Context context) throws SQLException, AuthorizeException {
        if (!authorizeService.isAdmin(context)) {
            throw new AuthorizeException(
                    "You must be an admin to create an CLARIN License");
        }

        // Create a table row
        ClarinLicense clarinLicense = clarinLicenseDAO.create(context, new ClarinLicense());

        log.info(LogHelper.getHeader(context, "create_clarin_license", "clarin_license_id="
                + clarinLicense.getID()));

        return clarinLicense;
    }

    @Override
    public ClarinLicense create(Context context, ClarinLicense clarinLicense) throws SQLException, AuthorizeException {
        if (!authorizeService.isAdmin(context)) {
            throw new AuthorizeException(
                    "You must be an admin to create an CLARIN License");
        }

        return clarinLicenseDAO.create(context, clarinLicense);
    }

    @Override
    public ClarinLicense find(Context context, int valueId) throws SQLException {
        return clarinLicenseDAO.findByID(context, ClarinLicense.class, valueId);
    }

    @Override
    public ClarinLicense findByName(Context context, String name) throws SQLException {
        return clarinLicenseDAO.findByName(context, name);
    }

    @Override
    public List<ClarinLicense> findByNameLike(Context context, String name) throws SQLException {
        return clarinLicenseDAO.findByNameLike(context, name);
    }

    @Override
    public List<ClarinLicense> findByLabel(Context context, String label) throws SQLException {
        return clarinLicenseDAO.findByLabel(context, label);
    }

    @Override
    public ClarinLicense findByItem(Context context, Item item) throws SQLException {
        List<MetadataValue> dcRights =
                itemService.getMetadata(item, "dc", "rights", null, Item.ANY);
        List<MetadataValue> dcRightsUri =
                itemService.getMetadata(item, "dc", "rights", "uri", Item.ANY);

        if (dcRights.size() != dcRightsUri.size()) {
            log.warn("The item {} has different length of dc_rights and dc_rights_uri", item.getID());
        }
        ClarinLicense namedLicense =
                dcRights.isEmpty() ? null : this.findByName(context, dcRights.get(0).getValue());
        if (Objects.nonNull(namedLicense) && dcRights.size() == 1 && dcRightsUri.size() == 1
                && Objects.equals(namedLicense.getDefinition(), dcRightsUri.get(0).getValue())) {
            return namedLicense;
        }

        // the metadata are wrong or the license was renamed, so the license of the files is used first
        Map<Integer, ClarinLicense> licenses = new HashMap<>();
        for (ClarinLicenseResourceMapping mapping : this.findLicenseMappings(context, item)) {
            if (Objects.nonNull(mapping.getLicense())) {
                licenses.put(mapping.getLicense().getID(), mapping.getLicense());
            }
        }
        if (licenses.isEmpty() && Objects.nonNull(namedLicense)) {
            return namedLicense;
        }
        if (licenses.isEmpty() && !dcRightsUri.isEmpty()) {
            Set<String> links = dcRightsUri.stream().map(MetadataValue::getValue).collect(Collectors.toSet());
            for (ClarinLicense clarinLicense : clarinLicenseDAO.findAll(context, ClarinLicense.class)) {
                if (links.contains(clarinLicense.getDefinition())) {
                    licenses.put(clarinLicense.getID(), clarinLicense);
                }
            }
        }
        return licenses.size() == 1 ? licenses.values().iterator().next() : null;
    }

    @Override
    public void addLicenseMetadataToItem(Context context, ClarinLicense clarinLicense, Item item) throws SQLException {
        if (Objects.isNull(clarinLicense) || Objects.isNull(item)) {
            log.error("Cannot add clarin license to the item metadata because the Item or the CLARIN License is null.");
        }
        if (Objects.isNull(clarinLicense.getDefinition()) ||
                Objects.isNull(clarinLicense.getName())) {
            log.error("Cannot add clarin license to the item metadata because one of the necessary clairn license" +
                    "attribute is null: " +
                    "name: " + clarinLicense.getName() +
                    ", definition: " + clarinLicense.getDefinition());
        }
        itemService.addMetadata(context, item, "dc", "rights", "uri", Item.ANY,
                clarinLicense.getDefinition());
        itemService.addMetadata(context, item, "dc", "rights", null, Item.ANY,
                clarinLicense.getName());
        if (Objects.nonNull(clarinLicense.getNonExtendedClarinLicenseLabel())) {
            itemService.addMetadata(context, item, "dc", "rights", "label", Item.ANY,
                    clarinLicense.getNonExtendedClarinLicenseLabel().getLabel());
        }
    }

    @Override
    public void clearLicenseMetadataFromItem(Context context, Item item) throws SQLException {
        itemService.clearMetadata(context, item, "dc", "rights", "holder", Item.ANY);
        itemService.clearMetadata(context, item,"dc", "rights", "uri", Item.ANY);
        itemService.clearMetadata(context, item, "dc", "rights", null, Item.ANY);
        itemService.clearMetadata(context, item, "dc", "rights", "label", Item.ANY);
    }

    @Override
    public ClarinLicense findStrictestFileLicense(Context context, Item item) throws SQLException {
        Map<UUID, ClarinLicense> licenses = new HashMap<>();
        for (ClarinLicenseResourceMapping mapping : this.findLicenseMappings(context, item)) {
            if (Objects.nonNull(mapping.getLicense())) {
                licenses.putIfAbsent(mapping.getBitstream().getID(), mapping.getLicense());
            }
        }
        // in the order of the files, as the download check takes it
        ClarinLicense strictest = null;
        for (Bundle bundle : item.getBundles(Constants.CONTENT_BUNDLE_NAME)) {
            for (Bitstream bitstream : bundle.getBitstreams()) {
                ClarinLicense license = licenses.get(bitstream.getID());
                if (Objects.nonNull(license) && (Objects.isNull(strictest)
                        || AuthorizationBitstreamUtils.strictnessRank(license.getConfirmation())
                        > AuthorizationBitstreamUtils.strictnessRank(strictest.getConfirmation()))) {
                    strictest = license;
                }
            }
        }
        return strictest;
    }

    @Override
    public void addClarinLicenseToBitstream(Context context, Item item, Bundle bundle, Bitstream bitstream) {
        try {
            if (!Objects.equals(bundle.getName(), Constants.CONTENT_BUNDLE_NAME)) {
                return;
            }

            if (Objects.isNull(item)) {
                return;
            }

            List<MetadataValue> rights = itemService.getMetadata(item, "dc", "rights", Item.ANY, Item.ANY);
            ClarinLicense clarinLicense = CollectionUtils.isEmpty(rights) ? null : this.findByItem(context, item);
            if (Objects.isNull(clarinLicense)) {
                // the license of the item is not known, so the new file gets the strictest license of the other files
                ClarinLicense strictest = this.findStrictestFileLicense(context, item);
                if (Objects.nonNull(strictest) && CollectionUtils.isEmpty(
                        clarinLicenseResourceMappingService.findByBitstreamUUID(context, bitstream.getID()))) {
                    this.clarinLicenseResourceMappingService.attachLicense(context, strictest, bitstream);
                }
                return;
            }

            // The item bitstreams has the license -> detach old license and attach the new license
            Set<UUID> licensedBitstreams = this.findBitstreamsWithLicense(context, item, clarinLicense);
            List<Bundle> bundles = item.getBundles(Constants.CONTENT_BUNDLE_NAME);
            for (Bundle clarinBundle : bundles) {
                List<Bitstream> bitstreamList = clarinBundle.getBitstreams();
                for (Bitstream bundleBitstream : bitstreamList) {
                    // the agreements of the users are deleted together with the mapping, so keep a correct one
                    if (licensedBitstreams.contains(bundleBitstream.getID())) {
                        continue;
                    }
                    // in case bitstream ID exists in license table for some reason .. just remove it
                    this.clarinLicenseResourceMappingService.detachLicenses(context, bundleBitstream);
                    // add the license to bitstream
                    this.clarinLicenseResourceMappingService.attachLicense(context, clarinLicense, bundleBitstream);
                }
            }

            this.clearLicenseMetadataFromItem(context, item);
            this.addLicenseMetadataToItem(context, clarinLicense, item);
        } catch (SQLException | AuthorizeException e) {
            log.error("Something went wrong in the maintenance of clarin license in the bitstream bundle: "
                    + e.getMessage());
        }
    }

    private List<ClarinLicenseResourceMapping> findLicenseMappings(Context context, Item item) throws SQLException {
        List<UUID> bitstreamIDs = new ArrayList<>();
        for (Bundle bundle : item.getBundles(Constants.CONTENT_BUNDLE_NAME)) {
            bundle.getBitstreams().forEach(bitstream -> bitstreamIDs.add(bitstream.getID()));
        }
        return clarinLicenseResourceMappingService.findByBitstreamUUIDs(context, bitstreamIDs);
    }

    /**
     * The files of the item whose only license is the given one.
     */
    private Set<UUID> findBitstreamsWithLicense(Context context, Item item, ClarinLicense clarinLicense)
            throws SQLException {
        Set<UUID> withLicense = new HashSet<>();
        Set<UUID> withOtherLicense = new HashSet<>();
        for (ClarinLicenseResourceMapping mapping : this.findLicenseMappings(context, item)) {
            ClarinLicense mappedLicense = mapping.getLicense();
            boolean isSame = mappedLicense != null && mappedLicense.getID().equals(clarinLicense.getID());
            (isSame ? withLicense : withOtherLicense).add(mapping.getBitstream().getID());
        }
        withLicense.removeAll(withOtherLicense);
        return withLicense;
    }

    @Override
    public List<ClarinLicense> findAll(Context context) throws SQLException, AuthorizeException {
        return clarinLicenseDAO.findAll(context, ClarinLicense.class);
    }


    @Override
    public void delete(Context context, ClarinLicense clarinLicense) throws SQLException, AuthorizeException {
        if (!authorizeService.isAdmin(context)) {
            throw new AuthorizeException(
                    "You must be an admin to delete an CLARIN License");
        }

        clarinLicenseDAO.delete(context, clarinLicense);
    }

    @Override
    public void update(Context context, ClarinLicense newClarinLicense) throws SQLException, AuthorizeException {
        if (!authorizeService.isAdmin(context)) {
            throw new AuthorizeException(
                    "You must be an admin to update an CLARIN License");
        }

        if (Objects.isNull(newClarinLicense)) {
            throw new IllegalArgumentException("Cannot update clarin license because the new clarin license is null");
        }

        ClarinLicense foundClarinLicense = find(context, newClarinLicense.getID());
        if (Objects.isNull(foundClarinLicense)) {
            throw new ObjectNotFoundException(newClarinLicense.getID(),
                    "Cannot update the license because the clarin license wasn't found in the database.");
        }

        clarinLicenseDAO.save(context, newClarinLicense);
    }
}
