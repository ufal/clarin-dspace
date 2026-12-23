/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.rest.repository;

import static jakarta.ws.rs.core.MediaType.APPLICATION_JSON;
import static org.dspace.app.rest.utils.ContextUtil.obtainContext;
import static org.dspace.content.clarin.ClarinLicense.Confirmation;
import static org.dspace.content.clarin.ClarinLicense.EXTRA_EMAIL;
import static org.dspace.content.clarin.ClarinLicense.SEND_TOKEN;
import static org.dspace.content.clarin.ClarinUserRegistration.ANONYMOUS_USER_REGISTRATION;
import static org.springframework.web.bind.annotation.RequestMethod.POST;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.mail.MessagingException;
import jakarta.mail.SendFailedException;
import jakarta.mail.internet.AddressException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.NotFoundException;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.dspace.app.rest.exception.DSpaceBadRequestException;
import org.dspace.app.rest.model.BitstreamRest;
import org.dspace.app.rest.model.ClarinUserMetadataRest;
import org.dspace.app.rest.model.ItemRest;
import org.dspace.app.rest.security.ClarinBitstreamAccessTokenSecurityBean;
import org.dspace.authorize.AuthorizeException;
import org.dspace.authorize.DownloadTokenExpiredException;
import org.dspace.authorize.MissingLicenseAgreementException;
import org.dspace.authorize.service.AuthorizeService;
import org.dspace.content.Bitstream;
import org.dspace.content.Bundle;
import org.dspace.content.DSpaceObject;
import org.dspace.content.Item;
import org.dspace.content.clarin.ClarinLicense;
import org.dspace.content.clarin.ClarinLicenseResourceMapping;
import org.dspace.content.clarin.ClarinLicenseResourceUserAllowance;
import org.dspace.content.clarin.ClarinUserMetadata;
import org.dspace.content.clarin.ClarinUserRegistration;
import org.dspace.content.service.BitstreamService;
import org.dspace.content.service.ItemService;
import org.dspace.content.service.clarin.ClarinItemService;
import org.dspace.content.service.clarin.ClarinLicenseResourceMappingService;
import org.dspace.content.service.clarin.ClarinLicenseResourceUserAllowanceService;
import org.dspace.content.service.clarin.ClarinUserMetadataService;
import org.dspace.content.service.clarin.ClarinUserRegistrationService;
import org.dspace.core.Constants;
import org.dspace.core.Context;
import org.dspace.core.Email;
import org.dspace.core.I18nUtil;
import org.dspace.eperson.EPerson;
import org.dspace.services.ConfigurationService;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/" + ClarinUserMetadataRest.CATEGORY + "/" + ClarinUserMetadataRest.NAME + "/" + "manage")
public class ClarinUserMetadataRestController {
    private static final Logger log = LoggerFactory.getLogger(ClarinUserMetadataRestController.class);

    public static final String CHECK_EMAIL_RESPONSE_CONTENT = "checkEmail";

    private static final List<String> OPTIONAL_METADATA_KEYS = List.of("ORGANIZATION");

    @Autowired
    ClarinUserMetadataService clarinUserMetadataService;
    @Autowired
    ClarinLicenseResourceMappingService clarinLicenseResourceMappingService;
    @Autowired
    ClarinLicenseResourceUserAllowanceService clarinLicenseResourceUserAllowanceService;
    @Autowired
    ClarinUserRegistrationService clarinUserRegistrationService;
    @Autowired
    BitstreamService bitstreamService;

    @Autowired
    ItemService itemService;
    @Autowired
    ClarinItemService clarinItemService;

    @Autowired
    ConfigurationService configurationService;
    @Autowired
    ClarinBitstreamAccessTokenSecurityBean clarinBitstreamAccessTokenSecurity;
    @Autowired
    AuthorizeService authorizeService;

    @Autowired
    ObjectMapper objectMapper;

    // Enum to distinguish between the two types of the email
    enum MailType { ALLZIP, BITSTREAM }

    @RequestMapping(value = "/zip", method = POST, consumes = APPLICATION_JSON)
    @PreAuthorize("permitAll()")
    public ResponseEntity manageUserMetadataForZIP(@RequestParam("itemUUID") UUID itemUUID,
                                             HttpServletRequest request)
            throws SQLException, IOException, AuthorizeException {

        // Get context from the request
        Context context = obtainContext(request);
        // Validate parameters
        if (Objects.isNull(context)) {
            return null;
        }
        if (Objects.isNull(itemUUID)) {
            return null;
        }

        // Get current user from the context to find out if the user is signed in
        EPerson currentUser = context.getCurrentUser();
        String downloadToken = this.generateToken();

        Item item = itemService.find(context, itemUUID);
        if (Objects.isNull(item)) {
            log.error("Cannot find the item with ID: " + itemUUID);
            throw new NotFoundException("Cannot find the item with ID: " + itemUUID);
        }
        authorizeService.authorizeAction(context, item, Constants.READ);
        // Load the name because it is used in the email, and it must be loaded before the `sendEmailWithDownloadLink`
        // method otherwise it will throw an exception about Lazy loading.
        item.getName();

        boolean shouldEmailToken = false;
        ClarinLicense clarinLicense = null;
        Set<String> requiredInfoKeys = new HashSet<>();

        Map<ClarinLicenseResourceMapping, Set<String>> keysByMapping = new LinkedHashMap<>();

        // Check every file before any user metadata or download token is written, combining all licence requirements.
        for (Bundle original : item.getBundles("ORIGINAL")) {
            for (Bitstream bitstream : original.getBitstreams()) {
                this.authorizeBitstreamRead(context, bitstream);
                // Get mapping between clarin license and the bitstream
                ClarinLicenseResourceMapping clarinLicenseResourceMapping =
                        this.getLicenseResourceMapping(context, bitstream.getID());
                ClarinLicense bitstreamLicense = this.getClarinLicense(clarinLicenseResourceMapping);
                if (Objects.isNull(currentUser) &&
                        (bitstreamLicense.getConfirmation() != Confirmation.ALLOW_ANONYMOUS)) {
                    throw new AuthorizeException("Anonymous user is not allowed to get access token");
                }
                Set<String> keys = getRequiredInfoKeys(bitstreamLicense);
                keysByMapping.put(clarinLicenseResourceMapping, keys);
                requiredInfoKeys.addAll(keys);
                shouldEmailToken |= this.shouldEmailToken(clarinLicenseResourceMapping);
            }
        }

        ClarinUserMetadataRest[] clarinUserMetadataRestArray = getClarinUserMetadata(request);
        checkForRequiredInfoKeys(clarinUserMetadataRestArray, requiredInfoKeys);
        List<ClarinUserMetadataRest> firstFileMetadata = null;

        for (Map.Entry<ClarinLicenseResourceMapping, Set<String>> entry : keysByMapping.entrySet()) {
            ClarinLicenseResourceMapping clarinLicenseResourceMapping = entry.getKey();
            List<ClarinUserMetadataRest> clarinUserMetadataRestList = getFilteredUserMetadataForClarinLicense(
                    clarinUserMetadataRestArray, entry.getValue());
            if (clarinLicense == null) {
                clarinLicense = getClarinLicense(clarinLicenseResourceMapping);
                firstFileMetadata = clarinUserMetadataRestList;
            }
            if (Objects.isNull(currentUser)) {
                // The user is not signed in
                this.processNonSignedInUser(context, clarinUserMetadataRestList, clarinLicenseResourceMapping,
                        downloadToken);

            } else {
                // The user is signed in
                this.processSignedInUser(context, currentUser, clarinUserMetadataRestList,
                        clarinLicenseResourceMapping, downloadToken);
            }
        }

        String itemHandle = shouldEmailToken ? item.getHandle() : null;
        context.commit();
        if (clarinLicense != null && shouldEmailToken) {
            // If yes - send token to e-mail
            try {
                String email = getEmailFromUserMetadata(
                        getFilteredUserMetadataForClarinLicense(clarinUserMetadataRestArray, requiredInfoKeys));
                this.sendEmailWithDownloadLink(context, item, clarinLicense,
                        email, downloadToken, null, MailType.ALLZIP, firstFileMetadata, itemHandle);
            } catch (MessagingException e) {
                log.error("Cannot send the download email because: " + e.getMessage());
                throw new RuntimeException("Cannot send the download email because: " + e.getMessage());
            }

            return ResponseEntity.ok().body(CHECK_EMAIL_RESPONSE_CONTENT);
        } else {
            // If no - send token in the response to download the bitstream immediately
            return ResponseEntity.ok().body(downloadToken);
        }
    }

    @RequestMapping(method = POST, consumes = APPLICATION_JSON)
    @PreAuthorize("permitAll()")
    public ResponseEntity manageUserMetadata(@RequestParam("bitstreamUUID") UUID bitstreamUUID,
                                             @RequestParam(value = "accessToken", required = false) String accessToken,
                                                     HttpServletRequest request)
            throws SQLException, IOException, AuthorizeException {

        // Get context from the request
        Context context = obtainContext(request);
        // Validate parameters
        if (Objects.isNull(context)) {
            return null;
        }


        Bitstream bitstream = bitstreamService.find(context, bitstreamUUID);
        if (Objects.isNull(bitstream)) {
            log.error("Cannot find the bitstream with ID: " + bitstreamUUID);
            return null;
        }
        // A valid request-a-copy access token stands in for READ, as on download. Without it the user needs READ
        // on the file and on its item, whose name and handle go into the e-mails.
        String validAccessToken = this.validAccessToken(context, bitstream, accessToken);
        if (Objects.isNull(validAccessToken)) {
            authorizeService.authorizeAction(context, bitstreamService.getParentObject(context, bitstream),
                    Constants.READ);
            this.authorizeBitstreamRead(context, bitstream);
        }
        // Load the name because it is used in the email, and it must be loaded before the `sendEmailWithDownloadLink`
        // method otherwise it will throw an exception about Lazy loading.
        bitstream.getName();

        // Get current user from the context to find out if the user is signed in
        EPerson currentUser = context.getCurrentUser();
        String downloadToken = this.generateToken();

        // Get mapping between clarin license and the bitstream
        ClarinLicenseResourceMapping clarinLicenseResourceMapping =
                this.getLicenseResourceMapping(context, bitstream.getID());
        if (Objects.isNull(clarinLicenseResourceMapping)) {
            throw new NotFoundException("Cannot find the license resource mapping between clarin license" +
                    " and the bitstream");
        }

        ClarinLicense clarinLicense  = this.getClarinLicense(clarinLicenseResourceMapping);
        if (Objects.isNull(currentUser) && (clarinLicense.getConfirmation() != Confirmation.ALLOW_ANONYMOUS)) {
            throw new AuthorizeException("Anonymous user is not allowed to get access token");
        }

        ClarinUserMetadataRest[] clarinUserMetadataRestArray = getClarinUserMetadata(request);

        Set<String> requiredInfoKeys = getRequiredInfoKeys(clarinLicense);
        checkForRequiredInfoKeys(clarinUserMetadataRestArray, requiredInfoKeys);
        List<ClarinUserMetadataRest> clarinUserMetadataRestList = getFilteredUserMetadataForClarinLicense(
                clarinUserMetadataRestArray, requiredInfoKeys);

        if (Objects.isNull(currentUser)) {
            // The user is not signed in
            this.processNonSignedInUser(context, clarinUserMetadataRestList, clarinLicenseResourceMapping,
                    downloadToken);

        } else {
            // The user is signed in
            this.processSignedInUser(context, currentUser, clarinUserMetadataRestList, clarinLicenseResourceMapping,
                    downloadToken);
        }

        boolean shouldEmailToken = this.shouldEmailToken(clarinLicenseResourceMapping);
        context.commit();
        if (shouldEmailToken) {
            // If yes - send token to e-mail
            try {
                String email = getEmailFromUserMetadata(clarinUserMetadataRestList);
                List<Item> items = clarinItemService.findByBitstreamUUID(context, bitstreamUUID);
                if (CollectionUtils.isEmpty(items)) {
                    throw new NotFoundException("No items found for the given bitstream UUID: " + bitstreamUUID);
                } else if (items.size() > 1) {
                    // This situation is not expected. A bitstream should be linked to only one item.
                    log.error("Multiple items ({}) found for bitstream UUID: {}. Expected only one.",
                            items.size(), bitstreamUUID);
                }
                this.sendEmailWithDownloadLink(context, bitstream, clarinLicense, email, downloadToken,
                        validAccessToken, MailType.BITSTREAM, clarinUserMetadataRestList, items.get(0).getHandle());
            } catch (MessagingException e) {
                log.error("Cannot send the download email because: " + e.getMessage());
                throw new RuntimeException("Cannot send the download email because: " + e.getMessage());
            }

            return ResponseEntity.ok().body(CHECK_EMAIL_RESPONSE_CONTENT);
        } else {
            // If no - send token in the response to download the bitstream immediately
            return ResponseEntity.ok().body(downloadToken);
        }
    }

    private void sendEmailWithDownloadLink(Context context, DSpaceObject dso,
                                           ClarinLicense clarinLicense,
                                           String email,
                                           String downloadToken,
                                           String accessToken,
                                           MailType mailType,
                                           List<ClarinUserMetadataRest> clarinUserMetadataRestList,
                                           String itemHandle)
            throws IOException, MessagingException {
        if (StringUtils.isBlank(email)) {
            log.error("Cannot send email with download link because the email is empty.");
            throw new DSpaceBadRequestException("Cannot send email with download link because the email is empty.");
        }

        if (Objects.isNull(dso)) {
            log.error("Cannot send email with download link because the DSpaceObject is null.");
            throw new DSpaceBadRequestException(
                    "Cannot send email with download link because the DSpaceObject is null.");
        }

        // Fetch DSpace main cfg info and send it in the email
        String uiUrl = configurationService.getProperty("dspace.ui.url", "");
        String helpDeskEmail = configurationService.getProperty("lr.help.mail", "");
        String helpDeskPhoneNum = configurationService.getProperty("mail.message.helpdesk.telephone", "");
        String dspaceName = configurationService.getProperty("dspace.name", "");
        String dspaceNameShort = configurationService.getProperty("dspace.shortname", "");

        if (StringUtils.isEmpty(uiUrl)) {
            log.error("Cannot load the `dspace.ui.url` property from the cfg.");
            throw new RuntimeException("Cannot load the `dspace.ui.url` property from the cfg.");
        }
        // Compose download link
        // Redirect to `/api/bitstreams/{bitstreamId}/download?dtoken={downloadToken}` or
        // `/api/items/{itemId}/download?dtoken={downloadToken}`
        String downloadLink = uiUrl + "/"  + (dso instanceof Item ? ItemRest.PLURAL_NAME : BitstreamRest.PLURAL_NAME) +
                "/" + dso.getID() + "/download";
        String downloadLinkWithToken = downloadLinkWithTokens(downloadLink, downloadToken, accessToken);
        try {
            Locale locale = context.getCurrentLocale();
            Email bean = Email.getEmail(I18nUtil.getEmailFilename(locale, "clarin_download_link"));
            bean.addArgument(dso.getName());
            bean.addArgument(downloadLinkWithToken);
            bean.addArgument(clarinLicense.getDefinition());
            bean.addArgument(helpDeskEmail);
            bean.addArgument(helpDeskPhoneNum);
            bean.addArgument(dspaceNameShort);
            bean.addArgument(dspaceName);
            bean.addArgument(uiUrl);
            bean.addRecipient(email);
            bean.send();
        } catch (MessagingException e) {
            log.error("Cannot send the email with download link, because: " + e.getMessage());
            throw new MessagingException(e.getMessage());
        }
        // If previous mail fails with exception, this block never executes = admin is NOT
        // notified, if the mail is not really sent (if it fails HERE, not later, e.g. due to mail server issue).
        sendAdminNotificationEmail(context, downloadLink, dso, clarinLicense,
                                    mailType, clarinUserMetadataRestList, itemHandle);

    }


    /**
     * The request-a-copy access token when it is valid for this bitstream and its item, otherwise null.
     */
    private String validAccessToken(Context context, Bitstream bitstream, String accessToken)
            throws SQLException {
        if (StringUtils.isBlank(accessToken) || configurationService.getProperty("request.item.type") == null) {
            return null;
        }
        try {
            clarinBitstreamAccessTokenSecurity.authorizeAccessTokenRequest(context, bitstream, accessToken);
            return accessToken;
        } catch (AuthorizeException e) {
            log.debug("The access token is not valid for bitstream {}: {}", bitstream.getID(), e.getMessage());
            return null;
        }
    }

    /**
     * The download link for the e-mail. A request-a-copy access token goes with it, otherwise the requester could
     * not open the file from the e-mail.
     */
    static String downloadLinkWithTokens(String downloadLink, String downloadToken, String accessToken) {
        String link = downloadLink + "?dtoken=" + downloadToken;
        if (StringUtils.isNotBlank(accessToken)) {
            link += "&accessToken=" + URLEncoder.encode(accessToken, StandardCharsets.UTF_8);
        }
        return link;
    }

    private List<String> getCCEmails(String ccAdmin, ClarinLicense clarinLicense) {
        List<String> ccEmails = new ArrayList<>();
        if (ccAdmin != null && !ccAdmin.isEmpty()) {
            ccEmails.add(ccAdmin);
        }

        String licenseName = clarinLicense.getName().trim().replace(" ", "_").toLowerCase();
        String[] licenseSpecialRecipients = configurationService.getArrayProperty("download.email.cc." + licenseName);

        if (licenseSpecialRecipients != null) {
            for (String cc : licenseSpecialRecipients) {
                if (!cc.isEmpty()) {
                    ccEmails.add(cc.trim());
                }
            }
        }

        return ccEmails;
    }

    private void addAdminEmailArguments(Email mail, MailType mailType, DSpaceObject dso, String downloadLink,
                                        ClarinLicense clarinLicense, Context context,
                                        List<ClarinUserMetadataRest> extraMetadata,
                                        String itemHandle) {
        if (mailType == MailType.ALLZIP) {
            mail.addArgument("all files requested");
        } else if (mailType == MailType.BITSTREAM) {
            mail.addArgument(dso.getName());
        } else {
            throw new IllegalArgumentException("The mail type is not supported.");
        }
        mail.addArgument(downloadLink);
        mail.addArgument(clarinLicense.getDefinition());
        if (context.getCurrentUser() != null) {
            mail.addArgument(context.getCurrentUser().getFullName());
            mail.addArgument(context.getCurrentUser().getEmail());

        } else {
            // used in place of Full Name of user
            mail.addArgument("Anonymous user");
            // used in place of user's email
            mail.addArgument("Anonymous user");
        }
        StringBuilder exdata = new StringBuilder();
        for (ClarinUserMetadataRest data : extraMetadata) {
            exdata.append(data.getMetadataKey()).append(": ").append(data.getMetadataValue()).append(", ");
        }
        mail.addArgument(exdata.toString());
        mail.addArgument(itemHandle);
    }

    private void sendAdminNotificationEmail(Context context,
                                            String downloadLink,
                                            DSpaceObject dso,
                                            ClarinLicense clarinLicense,
                                            MailType mailType,
                                            List<ClarinUserMetadataRest> extraMetadata,
                                            String itemHandle)
            throws IOException {
        Locale locale = context.getCurrentLocale();
        String ccAdmin = configurationService.getProperty("download.email.cc");
        for (String cc : getCCEmails(ccAdmin, clarinLicense)) {
            Email email2Admin = Email.getEmail(I18nUtil.getEmailFilename(locale, "clarin_download_link_admin"));
            email2Admin.addRecipient(cc);
            addAdminEmailArguments(email2Admin, mailType, dso, downloadLink,
                                        clarinLicense, context, extraMetadata, itemHandle);
            try {
                email2Admin.send();
            } catch (MessagingException e) {
                // The user already has the download link, the request must not fail
                log.error("Cannot send the notification email to admin because: " + e.getMessage());
                boolean refusedAddress = e instanceof AddressException
                        ? cc.equals(((AddressException) e).getRef())
                        : e instanceof SendFailedException && !(e instanceof SMTPSendFailedException);
                if (!refusedAddress) {
                    break;
                }
            }
        }
    }

    private String getEmailFromUserMetadata(List<ClarinUserMetadataRest> clarinUserMetadataRestList) {
        return getFieldFromUserMetadata(EXTRA_EMAIL, clarinUserMetadataRestList);
    }

    private String getFieldFromUserMetadata(String field, List<ClarinUserMetadataRest> clarinUserMetadataRestList) {
        String ret = "";
        for (ClarinUserMetadataRest clarinUserMetadataRest : clarinUserMetadataRestList) {
            if (StringUtils.equals(clarinUserMetadataRest.getMetadataKey(), field)) {
                ret = clarinUserMetadataRest.getMetadataValue();
            }
        }
        return ret;
    }

    public List<ClarinUserMetadata> processSignedInUser(Context context, EPerson currentUser,
                                              List<ClarinUserMetadataRest> clarinUserMetadataRestList,
                                              ClarinLicenseResourceMapping clarinLicenseResourceMapping,
                                              String downloadToken)
            throws SQLException, AuthorizeException {
        // If exists userMetadata records in the table update them or create them in other case
        // Get UserRegistration which has the UserMetadata list
        List<ClarinUserRegistration> clarinUserRegistrationList =
                clarinUserRegistrationService.findByEPersonUUID(context, currentUser.getID());
        if (CollectionUtils.isEmpty(clarinUserRegistrationList)) {
            throw new NotFoundException("Cannot find user registration object associated to the user with" +
                    "id: " + currentUser.getID());
        }

        // The userUUID is unique so the list has only one record
        ClarinUserRegistration clarinUserRegistration = clarinUserRegistrationList.get(0);
        if (Objects.isNull(clarinUserRegistration)) {
            throw new NullPointerException("The user registration object associated to the user with id:" +
                    currentUser.getID() + " is null.");
        }

        // List of the new user metadata - passed from the request
        List<ClarinUserMetadata> clarinUserMetadataList = new ArrayList<>();

        // Create user metadata records from request
        for (ClarinUserMetadataRest clarinUserMetadataRest : clarinUserMetadataRestList) {
            ClarinUserMetadata clarinUserMetadata = this.clarinUserMetadataService.create(context);
            clarinUserMetadata.setMetadataKey(clarinUserMetadataRest.getMetadataKey());
            clarinUserMetadata.setMetadataValue(clarinUserMetadataRest.getMetadataValue());
            clarinUserMetadata.setEperson(clarinUserRegistration);
            clarinUserMetadataService.update(context, clarinUserMetadata);
            // Add userMetadata to the list of the new user metadata
            clarinUserMetadataList.add(clarinUserMetadata);
        }

        // Process clrua with the new clarin user metadata
        ClarinLicenseResourceUserAllowance clrua =
                this.createClrua(context, clarinLicenseResourceMapping, clarinUserMetadataList, downloadToken,
                clarinUserRegistration);

        // Add Clarin License Resource Allowance to the user metadata records
        for (ClarinUserMetadata clarinUserMetadata : clarinUserMetadataList) {
            clarinUserMetadata.setTransaction(clrua);
            clarinUserMetadataService.update(context, clarinUserMetadata);
        }
        return clarinUserMetadataList;
    }

    private ClarinLicenseResourceUserAllowance createClrua(Context context,
                                                           ClarinLicenseResourceMapping clarinLicenseResourceMapping,
                                                           List<ClarinUserMetadata> clarinUserMetadataList,
                                                           String downloadToken,
                                                           ClarinUserRegistration clarinUserRegistration)
            throws SQLException, AuthorizeException {
        // Create ClarinResourceUserAllowance record to generate token.
        ClarinLicenseResourceUserAllowance clrua =
                clarinLicenseResourceUserAllowanceService.create(context);
        clrua.setLicenseResourceMapping(clarinLicenseResourceMapping);
        clrua.setUserMetadata(clarinUserMetadataList);
        clrua.setCreatedOn(Calendar.getInstance().getTime());
        // Generate token to download the bitstream. The token is sent by the response or by the e-mail.
        clrua.setToken(downloadToken);
        if (Objects.nonNull(clarinUserRegistration)) {
            clrua.setUserRegistration(clarinUserRegistration);
        }
        // Turn off the authorization system to update the user metadata because the ANONYMOUS user cannot update
        try {
            context.turnOffAuthorisationSystem();
            clarinLicenseResourceUserAllowanceService.update(context, clrua);
        } finally {
            context.restoreAuthSystemState();
        }
        return clrua;
    }

    public List<ClarinUserMetadata> processNonSignedInUser(Context context,
                                                  List<ClarinUserMetadataRest> clarinUserMetadataRestList,
                                                  ClarinLicenseResourceMapping clarinLicenseResourceMapping,
                                                  String downloadToken) throws SQLException, AuthorizeException {
        // Create ClarinUserMetadataRecord from the ClarinUserMetadataRest List.
        // Add created ClarinUserMetadata to the List.
        List<ClarinUserMetadata> clarinUserMetadataList = this.createUserMetadataFromRequest(context,
                clarinUserMetadataRestList);

        // Get anonymous user registration - user metadata should not have `user_registration_id = null`
        ClarinUserRegistration clarinUserRegistration = null;
        List<ClarinUserRegistration> clarinUserRegistrationList = clarinUserRegistrationService
                .findByEmail(context, ANONYMOUS_USER_REGISTRATION);
        for (ClarinUserRegistration fetchedClarinuserRegistration : clarinUserRegistrationList) {
            if (!StringUtils.equals(fetchedClarinuserRegistration.getOrganization(), ANONYMOUS_USER_REGISTRATION)) {
                continue;
            }
            clarinUserRegistration = fetchedClarinuserRegistration;
            break;
        }

        // Create ClarinResourceUserAllowance record to generate token.
        ClarinLicenseResourceUserAllowance clrua = this.createClrua(context, clarinLicenseResourceMapping,
                clarinUserMetadataList, downloadToken, clarinUserRegistration);
        // Add Clarin License Resource Allowance to the user metadata records
        for (ClarinUserMetadata clarinUserMetadata : clarinUserMetadataList) {
            clarinUserMetadata.setTransaction(clrua);
            clarinUserMetadata.setEperson(clarinUserRegistration);
            // Turn off the authorization system to update the user metadata because the ANONYMOUS user cannot update
            try {
                context.turnOffAuthorisationSystem();
                clarinUserMetadataService.update(context, clarinUserMetadata);
            } finally {
                context.restoreAuthSystemState();
            }
        }
        return clarinUserMetadataList;
    }

    private String generateToken() {
        return UUID.randomUUID().toString();
    }

    public ClarinLicenseResourceMapping getLicenseResourceMapping(Context context, UUID bitstreamUUID)
            throws SQLException {
        // Get ClarinLicense to check if it needs to generate the token
        List<ClarinLicenseResourceMapping> clarinLicenseResourceMappingList =
                clarinLicenseResourceMappingService.findByBitstreamUUID(context, bitstreamUUID);
        if (CollectionUtils.isEmpty(clarinLicenseResourceMappingList)) {
            // Cannot find the license resource mapping between clarin license and the bitstream
            throw new NotFoundException("Cannot find the license resource mapping between clarin license" +
                    " and the bitstream");
        }
        // Every resource mapping between license and the bitstream has only one record,
        // because the bitstream has unique UUID, so get the first record from the List
        ClarinLicenseResourceMapping clarinLicenseResourceMapping = clarinLicenseResourceMappingList.get(0);
        if (Objects.isNull(clarinLicenseResourceMapping)) {
            throw new NullPointerException("The ClarinLicenseResourceMapping object from the list is null.");
        }
        return clarinLicenseResourceMapping;
    }

    private ClarinLicense getClarinLicense(ClarinLicenseResourceMapping clarinLicenseResourceMapping) {
        // Get ClarinLicense from the ClarinLicenseResourceMapping
        ClarinLicense clarinLicense = clarinLicenseResourceMapping.getLicense();
        if (Objects.isNull(clarinLicense)) {
            throw new NullPointerException("The ClarinLicense of the ClarinLicenseResourceMapping with id: "
                    + clarinLicenseResourceMapping.getID() + "is null.");
        }
        return clarinLicense;
    }

    /**
     * Check that the current user has READ on the bitstream. A bitstream READ check also runs the CLARIN licence
     * check, which fails until the user confirms the licence. Confirming the licence is what this controller is
     * for, so only the READ policy check is enforced here.
     */
    private void authorizeBitstreamRead(Context context, Bitstream bitstream)
            throws SQLException, AuthorizeException {
        try {
            authorizeService.authorizeAction(context, bitstream, Constants.READ);
        } catch (MissingLicenseAgreementException | DownloadTokenExpiredException e) {
            // Thrown only by the CLARIN licence check, which runs after the READ policy check has passed.
        }
    }

    private boolean shouldEmailToken(ClarinLicenseResourceMapping clarinLicenseResourceMapping) {
        ClarinLicense clarinLicense = this.getClarinLicense(clarinLicenseResourceMapping);

        // If the required info contains the key work `SEND_TOKEN` it should generate the token.
        if (StringUtils.isBlank(clarinLicense.getRequiredInfo())) {
            return false;
        }
        return clarinLicense.getRequiredInfo().contains(SEND_TOKEN);
    }


    private List<ClarinUserMetadata> createUserMetadataFromRequest(Context context,
                                                                   List<ClarinUserMetadataRest>
                                                                           clarinUserMetadataRestList)
            throws SQLException, AuthorizeException {
        List<ClarinUserMetadata> clarinUserMetadataList = new ArrayList<>();
        for (ClarinUserMetadataRest clarinUserMetadataRest : clarinUserMetadataRestList) {
            ClarinUserMetadata clarinUserMetadata = clarinUserMetadataService.create(context);
            clarinUserMetadata.setMetadataValue(clarinUserMetadataRest.getMetadataValue());
            clarinUserMetadata.setMetadataKey(clarinUserMetadataRest.getMetadataKey());
            // Turn off the authorization system to update the user metadata because the ANONYMOUS user cannot update
            try {
                context.turnOffAuthorisationSystem();
                clarinUserMetadataService.update(context, clarinUserMetadata);
            } finally {
                context.restoreAuthSystemState();
            }
            // Add created ClarinUserMetadata to the list
            clarinUserMetadataList.add(clarinUserMetadata);
        }
        return clarinUserMetadataList;
    }

    /**
     * Get ClarinUserMetadataRest array from the request body. Throws exception if the request body is empty or invalid.
     *
     * @param request request
     * @return ClarinUserMetadataRest array
     */
    private ClarinUserMetadataRest[] getClarinUserMetadata(HttpServletRequest request) throws IOException {
        ClarinUserMetadataRest[] clarinUserMetadataRestArray;
        try {
            clarinUserMetadataRestArray = objectMapper.readValue(
                    request.getInputStream(), ClarinUserMetadataRest[].class);
        } catch (JsonProcessingException ex) {
            throw new DSpaceBadRequestException("Missing or Invalid User Data", ex);
        }
        if (Objects.isNull(clarinUserMetadataRestArray) ||
                Arrays.stream(clarinUserMetadataRestArray).anyMatch(Objects::isNull)) {
            throw new DSpaceBadRequestException("Missing or Invalid User Data");
        }
        return clarinUserMetadataRestArray;
    }

    /**
     * Gets the required info keys for the given ClarinLicense.
     * "SEND_TOKEN" requires "EXTRA_EMAIL".
     *
     * @param clarinLicense the ClarinLicense object to get required info keys from
     * @return Set of required info keys for the given ClarinLicense
     */
    private static Set<String> getRequiredInfoKeys(ClarinLicense clarinLicense) {
        return Optional.ofNullable(clarinLicense.getRequiredInfo())
                .map(requiredInfo -> Arrays.stream(requiredInfo.split(","))
                        .map(String::trim)
                        .filter(StringUtils::isNotBlank)
                        .map(s -> SEND_TOKEN.equals(s) ? EXTRA_EMAIL : s)
                        .collect(Collectors.toSet()))
                .orElse(new HashSet<>());
    }

    /**
     * Checks if the given array of ClarinUserMetadataRest objects contains all required info keys.
     * Note that the OPTIONAL_METADATA_KEYS are not required.
     *
     * @param clarinUserMetadataRestArray the array of ClarinUserMetadataRest objects to check
     * @param requiredInfoKeys the set of required info keys to check against
     */
    private static void checkForRequiredInfoKeys(ClarinUserMetadataRest[] clarinUserMetadataRestArray,
                                                 Set<String> requiredInfoKeys) {
        if (!requiredInfoKeys.stream().allMatch(requiredInfoKey ->
                OPTIONAL_METADATA_KEYS.contains(requiredInfoKey) ||
                Arrays.stream(clarinUserMetadataRestArray)
                        .anyMatch(clarinUserMetadataRest ->
                                requiredInfoKey.equals(clarinUserMetadataRest.getMetadataKey())
                                        && StringUtils.isNotBlank(clarinUserMetadataRest.getMetadataValue())))) {
            throw new DSpaceBadRequestException("Missing required user metadata keys for the license.");
        }
    }

    /**
     * Filters the given array of ClarinUserMetadataRest objects to include only those
     * required by the given ClarinLicense.
     * Note that the "IP" should be included if present.
     *
     * @param clarinUserMetadataRestArray the array of ClarinUserMetadataRest objects to filter
     * @param requiredInfoKeys the set of required keys for the given ClarinLicense
     * @return a list of filtered ClarinUserMetadataRest objects
     */
    private static List<ClarinUserMetadataRest> getFilteredUserMetadataForClarinLicense(
            ClarinUserMetadataRest[] clarinUserMetadataRestArray,
            Set<String> requiredInfoKeys) {
        return Arrays.stream(clarinUserMetadataRestArray)
                .filter(clarinUserMetadataRest ->
                        StringUtils.isNotBlank(clarinUserMetadataRest.getMetadataValue())
                                && ("IP".equals(clarinUserMetadataRest.getMetadataKey())
                                    || requiredInfoKeys.contains(clarinUserMetadataRest.getMetadataKey())))
                .collect(Collectors.toList());
    }
}
