/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.authorize;

import static org.dspace.content.clarin.ClarinLicense.Confirmation;

import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.dspace.content.Bitstream;
import org.dspace.content.Bundle;
import org.dspace.content.Item;
import org.dspace.content.clarin.ClarinLicense;
import org.dspace.content.clarin.ClarinLicenseResourceMapping;
import org.dspace.content.service.BitstreamService;
import org.dspace.content.service.clarin.ClarinLicenseResourceMappingService;
import org.dspace.content.service.clarin.ClarinLicenseResourceUserAllowanceService;
import org.dspace.core.Constants;
import org.dspace.core.Context;
import org.dspace.eperson.EPerson;
import org.dspace.services.ConfigurationService;
import org.dspace.services.model.Request;
import org.dspace.utils.DSpace;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Authorize the user if could download the Item's bitstream.
 *
 * @author Milan Majchrak (milan.majchrak at dataquest.sk)
 */
@Component
public class AuthorizationBitstreamUtils {

    private static final Logger log = LoggerFactory.getLogger(AuthorizationBitstreamUtils.class);

    @Autowired
    ClarinLicenseResourceUserAllowanceService clarinLicenseResourceUserAllowanceService;
    @Autowired
    ClarinLicenseResourceMappingService clarinLicenseResourceMappingService;
    @Autowired
    BitstreamService bitstreamService;
    @Autowired
    ConfigurationService configurationService;

    /**
     * Bundles with files generated from the ORIGINAL files (extracted text, thumbnails). Such a file has no Clarin
     * license mapping of its own; the license of its ORIGINAL source file applies to it.
     */
    public static final String PROPERTY_DERIVATIVE_BUNDLES = "clarin.license.derivative.bundles";
    private static final String[] DEFAULT_DERIVATIVE_BUNDLES = {"TEXT", "THUMBNAIL"};

    /**
     * Check if the current user is authorized to download the bitstream in the three steps:
     * 1. If the current user is submitter of the item where the current bitstream is -> the user is authorized.
     * 2. If the request contains token which is verified -> the user is authorized.
     * 3. If the bitstream license requires confirmation every time or the user didn't fill in required
     *    metadata for the bitstream's license -> the user is not authorized.
     * @param context
     * @return
     * @throws SQLException
     */
    public boolean authorizeBitstream(Context context, Bitstream bitstream) throws SQLException,
            AuthorizeException {
        if (Objects.isNull(bitstream)) {
            return false;
        }
        if (Objects.isNull(context)) {
            return false;
        }

        // Load the current user
        EPerson currentUser = context.getCurrentUser();
        // Load the current user ID or if the user do not exist set ID to null
        UUID userID = null; // user not logged in
        if (Objects.nonNull(currentUser)) {
            userID = currentUser.getID();
        }

        // The license of the ORIGINAL source file applies to a derived file (extracted text, thumbnail).
        UUID bitstreamUUID = getLicenseSource(context, bitstream).getID();
        // 1. If the current user is submitter of the item where the current bitstream is -> the user is authorized.
        if (userIsSubmitter(context, bitstream, currentUser, userID)) {
            return true;
        }

        // 2. If the request contains token which is verified -> the user is authorized.
        if (isTokenVerified(context, bitstreamUUID)) {
            return true;
        }

        // 3. If the bitstream license requires confirmation every time or the user didn't fill in required
        // metadata for the bitstream's license -> the user is not authorized.
        return isUserAllowedToAccessTheResource(context, userID, bitstreamUUID);
    }

    /**
     * Do not allow download for anonymous users. Allow it only if the bitstream has Clarin License and the license has
     * confirmation = 3 (allow anonymous).
     *
     * @param context DSpace context object
     * @param bitstreamID downloading Bitstream UUID
     * @return if the current user is authorized
     */
    public boolean authorizeLicenseWithUser(Context context, UUID bitstreamID) throws SQLException {
        // If the current user is null that means that the user is not signed
        if (Objects.nonNull(context.getCurrentUser())) {
            // User is signed
            return true;
        }

        // The license of the ORIGINAL source file applies to a derived file (extracted text, thumbnail).
        Bitstream bitstream = bitstreamService.find(context, bitstreamID);
        UUID licenseSourceID = Objects.isNull(bitstream) ? bitstreamID : getLicenseSource(context, bitstream).getID();

        // Get ClarinLicenseResourceMapping where the bitstream is mapped with clarin license
        List<ClarinLicenseResourceMapping> clarinLicenseResourceMappings =
                clarinLicenseResourceMappingService.findByBitstreamUUID(context, licenseSourceID);

        return licenseAllowsAnonymous(clarinLicenseResourceMappings);
    }

    /**
     * Whether the Clarin license mapped to a bitstream lets an anonymous user download it. This is the
     * license part of the download gate; the READ policy of the bitstream is checked separately.
     *
     * @param clarinLicenseResourceMappings the license mappings of one bitstream
     * @return true if the bitstream has no Clarin license, or its confirmation is ALLOW_ANONYMOUS or NOT_REQUIRED
     */
    public static boolean licenseAllowsAnonymous(List<ClarinLicenseResourceMapping> clarinLicenseResourceMappings) {
        // Bitstream does not have Clarin License
        if (CollectionUtils.isEmpty(clarinLicenseResourceMappings)) {
            return true;
        }

        // Bitstream should have only one type of the Clarin license, so we could get first record
        ClarinLicense clarinLicense = Objects.requireNonNull(clarinLicenseResourceMappings.get(0)).getLicense();
        // ALLOW_ANONYMOUS - Allow download for anonymous users, but with license confirmation
        // NOT_REQUIRED - License confirmation is not required
        if ((clarinLicense.getConfirmation() == Confirmation.ALLOW_ANONYMOUS) ||
                (clarinLicense.getConfirmation() == Confirmation.NOT_REQUIRED)) {
            return true;
        }
        return false;
    }

    /**
     * Whether a Clarin license applies to the bitstream, its own or the one of its ORIGINAL source file.
     */
    public boolean hasClarinLicense(Context context, Bitstream bitstream) throws SQLException {
        return CollectionUtils.isNotEmpty(clarinLicenseResourceMappingService.findByBitstreamUUID(context,
                getLicenseSource(context, bitstream).getID()));
    }

    /**
     * The bitstream whose Clarin license governs access to the given bitstream.
     * <ul>
     *     <li>A bitstream with its own license mapping: itself.</li>
     *     <li>A file in a derivative bundle (see {@link #PROPERTY_DERIVATIVE_BUNDLES}) of an item that has licensed
     *     ORIGINAL files: the ORIGINAL file its name was derived from ({@code a.pdf} gives {@code a.pdf.txt} and
     *     {@code a.pdf.jpg}). If no ORIGINAL file matches, the ORIGINAL file with the strictest license, so that
     *     a derived file is never less protected than its source.</li>
     *     <li>Anything else: itself.</li>
     * </ul>
     *
     * @param context   DSpace context object
     * @param bitstream the bitstream that is accessed
     * @return the bitstream whose license applies
     */
    public Bitstream getLicenseSource(Context context, Bitstream bitstream) throws SQLException {
        if (CollectionUtils.isNotEmpty(clarinLicenseResourceMappingService.findByBitstreamUUID(context,
                bitstream.getID()))) {
            return bitstream;
        }
        String[] derivativeBundles = configurationService.getArrayProperty(PROPERTY_DERIVATIVE_BUNDLES,
                DEFAULT_DERIVATIVE_BUNDLES);
        for (Bundle bundle : bitstream.getBundles()) {
            if (!StringUtils.equalsAnyIgnoreCase(bundle.getName(), derivativeBundles)) {
                continue;
            }
            for (Item item : bundle.getItems()) {
                Bitstream source = findLicenseSourceInItem(context, item, bitstream.getName());
                if (Objects.nonNull(source)) {
                    return source;
                }
            }
        }
        return bitstream;
    }

    private Bitstream findLicenseSourceInItem(Context context, Item item, String derivativeName)
            throws SQLException {
        Bitstream nameMatch = null;
        Bitstream strictest = null;
        int strictestRank = -1;
        for (Bundle original : item.getBundles(Constants.CONTENT_BUNDLE_NAME)) {
            for (Bitstream candidate : original.getBitstreams()) {
                String candidateName = candidate.getName();
                if (StringUtils.isNotEmpty(candidateName) && StringUtils.startsWith(derivativeName,
                        candidateName + ".") && (nameMatch == null ||
                        candidateName.length() > nameMatch.getName().length())) {
                    nameMatch = candidate;
                }
                List<ClarinLicenseResourceMapping> mappings =
                        clarinLicenseResourceMappingService.findByBitstreamUUID(context, candidate.getID());
                if (CollectionUtils.isNotEmpty(mappings) && Objects.nonNull(mappings.get(0))
                        && Objects.nonNull(mappings.get(0).getLicense())) {
                    int rank = strictnessRank(mappings.get(0).getLicense().getConfirmation());
                    if (rank > strictestRank) {
                        strictestRank = rank;
                        strictest = candidate;
                    }
                }
            }
        }
        if (Objects.isNull(strictest)) {
            // no ORIGINAL file of the item has a license
            return null;
        }
        return Objects.nonNull(nameMatch) ? nameMatch : strictest;
    }

    /**
     * How much a license with this confirmation asks from the user, a higher number asks more.
     *
     * @param confirmation the confirmation of a license, or null
     * @return the rank of the confirmation
     */
    public static int strictnessRank(Confirmation confirmation) {
        if (Objects.isNull(confirmation)) {
            return 0;
        }
        switch (confirmation) {
            case ASK_ALWAYS:
                return 3;
            case ASK_ONLY_ONCE:
                return 2;
            case ALLOW_ANONYMOUS:
                return 1;
            default:
                return 0;
        }
    }

    private boolean userIsSubmitter(Context context, Bitstream bitstream, EPerson currentUser, UUID userID) {
        try {
            // Load Bitstream's Item, the Item contains the Bitstream
            Item item = (Item) bitstreamService.getParentObject(context, bitstream);

            // If the Item is submitted by the current user, the submitter is always authorized to access his own
            // bitstream
            EPerson submitter = null;
            if (Objects.nonNull(item)) {
                submitter = item.getSubmitter();
            }

            if (Objects.nonNull(submitter) && Objects.nonNull(userID)) {
                if (Objects.nonNull(currentUser) &&
                        StringUtils.equals(submitter.getID().toString(), userID.toString())) {
                    return true;
                }
            }
        } catch (SQLException sqle) {
            log.error("Failed to get parent object for bitstream", sqle);
            return false;
        } catch (ClassCastException ex) {
            // parent object is not an Item
            // special bitstreams e.g. images of community/collection
            return false;
        }

        return false;
    }

    private boolean isTokenVerified(Context context, UUID bitstreamID) throws DownloadTokenExpiredException,
            SQLException {
        // Load the current request.
        Request currentRequest = new DSpace().getRequestService().getCurrentRequest();
        if (Objects.isNull(currentRequest)) {
            return false;
        }

        HttpServletRequest request = currentRequest.getHttpServletRequest();
        if (Objects.isNull(request)) {
            return false;
        }

        // Load the token from the request
        String dtoken = null;
        try {
            dtoken = request.getParameter("dtoken");
        } catch (IllegalStateException e) {
            //If the dspace kernel is null (eg. when we get here from OAI)
        } catch (Exception e) {
            //
        }

        if (StringUtils.isBlank(dtoken)) {
            return false;
        }

        boolean tokenFound = clarinLicenseResourceUserAllowanceService.verifyToken(context, bitstreamID, dtoken);
        // Check token
        if (tokenFound) { // database token match with url token
            return true;
        } else {
            throw new DownloadTokenExpiredException("The download token is invalid or expires.");
        }
    }

    /**
     * Check if the Clarin License attached to the downloading bitstream requires custom user information and
     * check if the current user has filled in that required info in the past.
     * @param context DSpace context object
     * @param userID UUID of the current user
     * @param bitstreamID UUID of the downloading bitstream
     */
    private boolean isUserAllowedToAccessTheResource(Context context, UUID userID, UUID bitstreamID)
            throws MissingLicenseAgreementException, SQLException {
        boolean allowed = clarinLicenseResourceUserAllowanceService
                .isUserAllowedToAccessTheResource(context, userID, bitstreamID);

        if (!allowed) {
            throw new MissingLicenseAgreementException("Missing license agreement!");
        }
        return true;
    }
}
