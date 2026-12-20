/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.rest.repository;

import static org.dspace.app.rest.repository.ClarinLicenseRestRepository.OPERATION_PATH_LICENSE_GRANTED;
import static org.dspace.app.rest.repository.ClarinLicenseRestRepository.OPERATION_PATH_LICENSE_RESOURCE;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.net.URLConnection;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.commons.lang3.ArrayUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Logger;
import org.dspace.app.rest.Parameter;
import org.dspace.app.rest.SearchRestMethod;
import org.dspace.app.rest.converter.WorkspaceItemConverter;
import org.dspace.app.rest.exception.ClarinLicenseNotFoundException;
import org.dspace.app.rest.exception.DSpaceBadRequestException;
import org.dspace.app.rest.exception.RepositoryMethodNotImplementedException;
import org.dspace.app.rest.exception.UnprocessableEntityException;
import org.dspace.app.rest.model.ErrorRest;
import org.dspace.app.rest.model.WorkspaceItemRest;
import org.dspace.app.rest.model.patch.JsonValueEvaluator;
import org.dspace.app.rest.model.patch.Operation;
import org.dspace.app.rest.model.patch.Patch;
import org.dspace.app.rest.model.patch.ReplaceOperation;
import org.dspace.app.rest.repository.handler.service.UriListHandlerService;
import org.dspace.app.rest.submit.SubmissionService;
import org.dspace.app.rest.submit.UploadableStep;
import org.dspace.app.rest.submit.step.ClarinLicenseSubmissionUtils;
import org.dspace.app.rest.utils.BigMultipartFile;
import org.dspace.app.rest.utils.Utils;
import org.dspace.app.util.SubmissionConfig;
import org.dspace.app.util.SubmissionConfigReaderException;
import org.dspace.app.util.SubmissionStepConfig;
import org.dspace.authorize.AuthorizeException;
import org.dspace.authorize.service.AuthorizeService;
import org.dspace.content.Collection;
import org.dspace.content.Item;
import org.dspace.content.LicenseUtils;
import org.dspace.content.MetadataValue;
import org.dspace.content.WorkspaceItem;
import org.dspace.content.service.BitstreamFormatService;
import org.dspace.content.service.BitstreamService;
import org.dspace.content.service.CollectionService;
import org.dspace.content.service.ItemService;
import org.dspace.content.service.WorkspaceItemService;
import org.dspace.content.service.clarin.ClarinLicenseResourceMappingService;
import org.dspace.content.service.clarin.ClarinLicenseService;
import org.dspace.core.Constants;
import org.dspace.core.Context;
import org.dspace.eperson.EPerson;
import org.dspace.eperson.EPersonServiceImpl;
import org.dspace.eperson.Group;
import org.dspace.eperson.service.GroupService;
import org.dspace.event.Event;
import org.dspace.importer.external.datamodel.ImportRecord;
import org.dspace.importer.external.exception.FileMultipleOccurencesException;
import org.dspace.importer.external.metadatamapping.MetadatumDTO;
import org.dspace.importer.external.service.ImportService;
import org.dspace.services.ConfigurationService;
import org.dspace.storage.secure.SecureFileAccess;
import org.dspace.submit.factory.SubmissionServiceFactory;
import org.dspace.submit.service.SubmissionConfigService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;
import org.springframework.util.ObjectUtils;
import org.springframework.web.multipart.MultipartFile;


/**
 * This is the repository responsible to manage WorkspaceItem Rest object
 *
 * @author Andrea Bollini (andrea.bollini at 4science.it)
 * @author Pasquale Cavallo (pasquale.cavallo at 4science.it)
 */
@Component(WorkspaceItemRest.CATEGORY + "." + WorkspaceItemRest.PLURAL_NAME)
public class WorkspaceItemRestRepository extends DSpaceRestRepository<WorkspaceItemRest, Integer>
    implements ReloadableEntityObjectRepository<WorkspaceItem, Integer> {

    public static final String OPERATION_PATH_SECTIONS = "sections";

    public static final String SHARE_TOKEN = "shareToken";

    private static final Logger log = org.apache.logging.log4j.LogManager.getLogger(WorkspaceItemRestRepository.class);

    @Autowired
    WorkspaceItemService wis;

    @Autowired
    ItemService itemService;

    @Autowired
    BitstreamService bitstreamService;

    @Autowired
    BitstreamFormatService bitstreamFormatService;

    @Autowired
    ConfigurationService configurationService;

    @Autowired
    WorkspaceItemConverter workspaceItemConverter;

    @Autowired
    SubmissionService submissionService;

    @Autowired
    EPersonServiceImpl epersonService;

    @Autowired
    CollectionService collectionService;

    @Autowired
    AuthorizeService authorizeService;

    @Autowired
    ImportService importService;

    @Autowired
    private UriListHandlerService uriListHandlerService;

    @Autowired
    ClarinLicenseService clarinLicenseService;

    @Autowired
    ClarinLicenseResourceMappingService clarinLicenseResourceMappingService;

    @Autowired
    WorkspaceItemService workspaceItemService;

    @Autowired
    GroupService groupService;

    private SubmissionConfigService submissionConfigService;

    public WorkspaceItemRestRepository() throws SubmissionConfigReaderException {
        submissionConfigService = SubmissionServiceFactory.getInstance().getSubmissionConfigService();
    }

    @PreAuthorize("hasPermission(#id, 'WORKSPACEITEM', 'READ')")
    @Override
    public WorkspaceItemRest findOne(Context context, Integer id) {
        WorkspaceItem witem = null;
        try {
            witem = wis.find(context, id);
        } catch (SQLException e) {
            throw new RuntimeException(e.getMessage(), e);
        }
        if (witem == null) {
            return null;
        }
        return converter.toRest(witem, utils.obtainProjection());
    }

    @PreAuthorize("hasAuthority('ADMIN')")
    @Override
    public Page<WorkspaceItemRest> findAll(Context context, Pageable pageable) {
        try {
            long total = wis.countTotal(context);
            List<WorkspaceItem> witems = wis.findAll(context, pageable.getPageSize(),
                    Math.toIntExact(pageable.getOffset()));
            return converter.toRestPage(witems, pageable, total, utils.obtainProjection());
        } catch (SQLException e) {
            throw new RuntimeException(e.getMessage(), e);
        }
    }

    @PreAuthorize("hasPermission(#submitterID, 'EPERSON', 'READ')")
    @SearchRestMethod(name = "findBySubmitter")
    public Page<WorkspaceItemRest> findBySubmitter(@Parameter(value = "uuid", required = true) UUID submitterID,
            Pageable pageable) {
        try {
            Context context = obtainContext();
            EPerson ep = epersonService.find(context, submitterID);
            long total = wis.countByEPerson(context, ep);
            List<WorkspaceItem> witems = wis.findByEPerson(context, ep, pageable.getPageSize(),
                    Math.toIntExact(pageable.getOffset()));
            return converter.toRestPage(witems, pageable, total, utils.obtainProjection());
        } catch (SQLException e) {
            throw new RuntimeException(e.getMessage(), e);
        }
    }

    @Override
    protected WorkspaceItemRest createAndReturn(Context context) throws SQLException, AuthorizeException {
        WorkspaceItem source = submissionService.createWorkspaceItem(context, getRequestService().getCurrentRequest());
        return converter.toRest(source, utils.obtainProjection());
    }

    @Override
    public Class<WorkspaceItemRest> getDomainClass() {
        return WorkspaceItemRest.class;
    }

    @PreAuthorize("hasPermission(#id, 'WORKSPACEITEM', 'WRITE')")
    @Override
    public WorkspaceItemRest upload(HttpServletRequest request, String apiCategory, String model, Integer id,
                                    MultipartFile file) throws SQLException {

        Context context = obtainContext();
        WorkspaceItemRest wsi = findOne(context, id);
        WorkspaceItem source = wis.find(context, id);
        List<ErrorRest> errors = submissionService.uploadFileToInprogressSubmission(context, request, wsi, source,
                file);
        wsi = converter.toRest(source, utils.obtainProjection());

        if (!errors.isEmpty()) {
            wsi.getErrors().addAll(errors);
        }

        context.commit();
        return wsi;
    }

    @PreAuthorize("hasPermission(#id, 'WORKSPACEITEM', 'WRITE')")
    @Override
    public void patch(Context context, HttpServletRequest request, String apiCategory, String model, Integer id,
                      Patch patch) throws SQLException, AuthorizeException {
        List<Operation> operations = patch.getOperations();
        WorkspaceItemRest wsi = findOne(context, id);
        WorkspaceItem source = wis.find(context, id);
        for (Operation op : operations) {
            //the value in the position 0 is a null value
            String[] path = op.getPath().substring(1).split("/", 3);
            if (OPERATION_PATH_LICENSE_RESOURCE.equals(path[0])) {
                this.maintainLicensesForItem(context, source, op);
                continue;
            }
            if (OPERATION_PATH_LICENSE_GRANTED.equals(path[0])) {
                this.grantDistributionLicense(context, source, op);
                continue;
            }
            if (OPERATION_PATH_SECTIONS.equals(path[0])) {
                String section = path[1];
                submissionService.evaluatePatchToInprogressSubmission(context, request, source, wsi, section, op);
            } else {
                throw new DSpaceBadRequestException(
                    "Patch path operation need to starts with '" + OPERATION_PATH_SECTIONS + "'");
            }
        }
        wis.update(context, source);

        try {
            uploadFileFromURL(context, request, id);
        } catch (IOException | URISyntaxException e) {
            throw new DSpaceBadRequestException(
                    "Cannot upload file from URL because: " + e.getMessage());
        }
    }

    @PreAuthorize("hasPermission(#id, 'WORKSPACEITEM', 'DELETE')")
    @Override
    protected void delete(Context context, Integer id) throws AuthorizeException {
        WorkspaceItem witem = null;
        try {
            witem = wis.find(context, id);
            wis.deleteAll(context, witem);
            context.addEvent(new Event(Event.DELETE, Constants.ITEM, witem.getItem().getID(), null,
                itemService.getIdentifiers(context, witem.getItem())));
        } catch (SQLException | IOException e) {
            log.error(e.getMessage(), e);
        }
    }

    @Override
    public Iterable<WorkspaceItemRest> upload(Context context, HttpServletRequest request,
            List<MultipartFile> uploadfiles)
        throws SQLException, FileNotFoundException, IOException, AuthorizeException {
        List<WorkspaceItemRest> results = new ArrayList<>();

        String uuid = request.getParameter("owningCollection");
        if (StringUtils.isBlank(uuid)) {
            uuid = configurationService.getProperty("submission.default.collection");
        }
        Collection collection = null;
        if (StringUtils.isNotBlank(uuid)) {
            collection = collectionService.find(context, UUID.fromString(uuid));
        } else {
            collection = collectionService.findAuthorizedOptimized(context, Constants.ADD).get(0);
        }

        SubmissionConfig submissionConfig =
            submissionConfigService.getSubmissionConfigByCollection(collection);
        List<WorkspaceItem> result = null;
        List<ImportRecord> records = new ArrayList<>();
        try {
            for (MultipartFile mpFile : uploadfiles) {
                File file = Utils.getFile(mpFile, "upload-loader", "filedataloader");
                try {
                    ImportRecord record = importService.getRecord(file, mpFile.getOriginalFilename());
                    if (record != null) {
                        records.add(record);
                        break;
                    }
                } catch (Exception e) {
                    log.error("Error processing data", e);
                    throw e;
                } finally {
                    file.delete();
                }
            }
        } catch (FileMultipleOccurencesException e) {
            throw new UnprocessableEntityException("Too many entries in file");
        } catch (Exception e) {
            log.error("Error importing metadata", e);
        }
        WorkspaceItem source = submissionService.
            createWorkspaceItem(context, getRequestService().getCurrentRequest());
        merge(context, records, source);
        result = new ArrayList<>();
        result.add(source);

        //perform upload of bitstream if there is exact one result and convert workspaceitem to entity rest
        if (!result.isEmpty()) {
            for (WorkspaceItem wi : result) {
                List<ErrorRest> errors = new ArrayList<ErrorRest>();
                wi.setMultipleFiles(uploadfiles.size() > 1);
                //load bitstream into bundle ORIGINAL only if there is one result (approximately this is the
                // right behaviour for pdf file but not for other bibliographic format e.g. bibtex)
                if (result.size() == 1) {
                    for (int i = 0; i < submissionConfig.getNumberOfSteps(); i++) {
                        SubmissionStepConfig stepConfig = submissionConfig.getStep(i);
                        ClassLoader loader = this.getClass().getClassLoader();
                        Class stepClass;
                        try {
                            stepClass = loader.loadClass(stepConfig.getProcessingClassName());
                            Object stepInstance = stepClass.newInstance();
                            if (UploadableStep.class.isAssignableFrom(stepClass)) {
                                UploadableStep uploadableStep = (UploadableStep) stepInstance;
                                for (MultipartFile mpFile : uploadfiles) {
                                    ErrorRest err = uploadableStep.upload(context,
                                        submissionService, stepConfig, wi, mpFile);
                                    if (err != null) {
                                        errors.add(err);
                                    }
                                }
                            }
                        } catch (Exception e) {
                            log.error(e.getMessage(), e);
                        }
                    }
                }
                WorkspaceItemRest wsi = converter.toRest(wi, utils.obtainProjection());
                if (result.size() == 1) {
                    if (!errors.isEmpty()) {
                        wsi.getErrors().addAll(errors);
                    }
                }
                results.add(wsi);
            }
        }
        return results;
    }

    @Override
    protected WorkspaceItemRest createAndReturn(Context context, List<String> stringList)
        throws AuthorizeException, SQLException, RepositoryMethodNotImplementedException {

        HttpServletRequest req = getRequestService().getCurrentRequest().getHttpServletRequest();
        WorkspaceItem workspaceItem = uriListHandlerService.handle(context, req, stringList, WorkspaceItem.class);
        return converter.toRest(workspaceItem, utils.obtainProjection());
    }

    /**
     * This is a search method that will return the WorkspaceItemRest object found through the UUID of an item. It'll
     * find the Item through the given UUID and try to resolve the WorkspaceItem relevant for that item and return it.
     * It'll return a 401/403 if the current user isn't allowed to view the WorkspaceItem.
     * It'll return a 204 if nothing was found
     * @param itemUuid  The UUID for the Item to be used
     * @param pageable  The pageable if present
     * @return          The resulting WorkspaceItem object
     */
    @SearchRestMethod(name = "item")
    public WorkspaceItemRest findByItemUuid(@Parameter(value = "uuid", required = true) UUID itemUuid,
                                            Pageable pageable) {
        try {
            Context context = obtainContext();
            Item item = itemService.find(context, itemUuid);
            WorkspaceItem workspaceItem = wis.findByItem(context, item);
            if (workspaceItem == null) {
                return null;
            }
            if (!authorizeService.authorizeActionBoolean(context, workspaceItem.getItem(), Constants.READ)) {
                throw new AccessDeniedException("The current user does not have rights to view the WorkflowItem");
            }
            return converter.toRest(workspaceItem, utils.obtainProjection());
        } catch (SQLException e) {
            throw new RuntimeException(e.getMessage(), e);
        }
    }

    @Override
    public WorkspaceItem findDomainObjectByPk(Context context, Integer id) throws SQLException {
        return wis.find(context, id);
    }

    @Override
    public Class<Integer> getPKClass() {
        return Integer.class;
    }

    private void merge(Context context, List<ImportRecord> records, WorkspaceItem item) throws SQLException {
        for (MetadataValue metadataValue : itemService.getMetadata(
            item.getItem(), Item.ANY, Item.ANY, Item.ANY, Item.ANY)) {
            itemService.clearMetadata(context, item.getItem(),
                metadataValue.getMetadataField().getMetadataSchema().getNamespace(),
                metadataValue.getMetadataField().getElement(),
                metadataValue.getMetadataField().getQualifier(),
                metadataValue.getLanguage());
        }
        for (ImportRecord record : records) {
            if (record != null && record.getValueList() != null) {
                for (MetadatumDTO metadataValue : record.getValueList()) {
                    itemService.addMetadata(context, item.getItem(), metadataValue.getSchema(),
                        metadataValue.getElement(), metadataValue.getQualifier(), null,
                        metadataValue.getValue());
                }
            }
        }
    }

    /**
     * If the admin writes path/filename in the `local.bitstream.redirectToURL` input field, from the tomcat
     * temp directory will be loaded file which will be converted to the MultipartFile and uploaded as normal bitstream.
     * The uploaded bitstream will be showed in the UI.
     *
     * @param context from the servlet
     * @param request current patch request
     * @param id of the workspace item
     */
    private void uploadFileFromURL(Context context, HttpServletRequest request, Integer id) throws SQLException,
            AuthorizeException, IOException, URISyntaxException {
        WorkspaceItem witem = wis.find(context, id);
        List<MetadataValue> mdv = itemService.getMetadataByMetadataString(witem.getItem(),
                "local.bitstream.redirectToURL");

        if (ArrayUtils.isEmpty(mdv.toArray())) {
            return;
        }

        String fileName = mdv.get(0).getValue();
        if (StringUtils.isBlank(fileName)) {
            return;
        }

        if (!authorizeService.isAdmin(context)) {
            throw new AuthorizeException("Only an administrator can upload a file from the server.");
        }

        List<String> allowedDirs = Arrays.stream(configurationService.getArrayProperty(
                        "upload.big.file.allowed.dirs", new String[] {System.getProperty("java.io.tmpdir")}))
                .filter(dir -> {
                    boolean usable = StringUtils.isNotBlank(dir) && new File(dir).isDirectory();
                    if (!usable) {
                        log.warn("upload.big.file.allowed.dirs entry '{}' is not an existing directory", dir);
                    }
                    return usable;
                })
                .collect(Collectors.toList());
        if (allowedDirs.isEmpty()) {
            log.error("upload.big.file.allowed.dirs has no existing directory, uploads from the server are refused");
        }
        Path path;
        try {
            path = SecureFileAccess.validatePathForRead(fileName, allowedDirs, "upload a file from the server");
            // A named pipe or a device would block the request or never end
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Not a regular file: " + fileName);
            }
        } catch (IOException e) {
            // One answer for a missing file and a refused one, so the field cannot tell which server paths exist
            log.warn("Refused to upload the file {} from the server: {}", fileName, e.getMessage());
            throw new IOException("Not a regular file in upload.big.file.allowed.dirs: " + fileName);
        }
        boolean shouldDeleteFile = configurationService.getBooleanProperty("delete.big.file.after.upload", false);
        if (shouldDeleteFile) {
            validateDeletePath(fileName, allowedDirs);
        }
        String name = new File(fileName).getName();
        String mimeType = URLConnection.guessContentTypeFromName(name);

        // If the checked file is swapped for a symbolic link before this open, the open fails
        try (InputStream stream = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            BigMultipartFile multipartFile = new BigMultipartFile(name, name, mimeType, stream);

            List<ErrorRest> errors = submissionService.uploadFileToInprogressSubmission(context, request,
                    findOne(context, id), witem, multipartFile);
            if (!errors.isEmpty()) {
                // The field and the file stay, so the admin can fix the cause and save again
                throw new IOException("The file was not stored: " + errors.get(0).getMessage());
            }
        }

        wis.update(context, witem);

        // remove metadata from the item, because that file was uploading after every save
        itemService.clearMetadata(context, witem.getItem(), "local", "bitstream", "redirectToURL", Item.ANY);
        // The file is deleted only after its bitstream and the cleared field are stored
        context.commit();

        // delete file
        if (shouldDeleteFile) {
            try {
                // The upload can take long, so check the directory again right before the delete
                validateDeletePath(fileName, allowedDirs);
                // Unlike FileUtils.forceDelete, this never deletes a directory with its content
                Files.delete(Path.of(fileName));
            } catch (IOException e) {
                // The bitstream is stored, so a failed delete only leaves the file behind
                log.warn("The file {} was uploaded from the server but not deleted: {}", fileName, e.getMessage());
            }
        }
    }

    /**
     * The file is deleted by the submitted path, so the directory of that path must be allowed too.
     */
    private static void validateDeletePath(String fileName, List<String> allowedDirs) throws IOException {
        SecureFileAccess.validatePathForRead(new File(fileName).getParent(), allowedDirs,
                "delete a file uploaded from the server");
    }

    @SearchRestMethod(name = SHARE_TOKEN)
    public Page<WorkspaceItemRest> findByShareToken(@Parameter(value = SHARE_TOKEN, required = true) String shareToken,
                                            Pageable pageable) {
        try {
            Context context = obtainContext();
            List<WorkspaceItem> witems  = workspaceItemService.findByShareToken(context, shareToken);
            if (CollectionUtils.isEmpty(witems)) {
                String errorMessage = "The workspace item with share token:" + shareToken + " does not exist.";
                log.error(errorMessage);
                throw new DSpaceBadRequestException(errorMessage);
            }
            // One token can be used to share only one item
            Collection collection = witems.get(0).getCollection();
            Group submittersGroup = collection.getSubmitters();
            boolean isSubmitterGroupMember = submittersGroup != null &&
                    groupService.isMember(context, context.getCurrentUser(), submittersGroup);
            boolean canRead = authorizeService.authorizeActionBoolean(context, witems.get(0).getItem(), Constants.READ);
            if (!canRead && !isSubmitterGroupMember) {
                String errorMessage = "The current user does not have rights to view the WorkflowItem";
                log.error(errorMessage);
                throw new AccessDeniedException(errorMessage);
            }
            // It must return a Page because the FE cannot parse single result from the search endpoint because
            // the FE service always expects a Page object.
            return converter.toRestPage(witems, pageable, utils.obtainProjection());
        } catch (SQLException e) {
            String errorMessage = "Cannot retrieve a workspace item with the share token: " + shareToken +
                    " because: " + e.getMessage();
            log.error(errorMessage, e);
            throw new RuntimeException(errorMessage, e);
        }
    }

    /**
     * Detach the clarin license from the bitstreams and if the clarin license is not null attach the
     * new clarin license to the bitstream.
     * @param context DSpace context object
     * @param source WorkspaceItem object
     * @param op should be ReplaceOperation, if it is not - do nothing
     */
    private void maintainLicensesForItem(Context context, WorkspaceItem source, Operation op)
            throws SQLException, AuthorizeException {
        // Get item
        Item item = source.getItem();
        if (Objects.isNull(item)) {
            log.warn("Cannot maintain CLARIN licenses: workspace item {} has no underlying item.", source.getID());
            return;
        }
        // Get value from operation
        if (!(op instanceof ReplaceOperation)) {
            log.warn("Ignoring non-replace operation '{}' on license patch path for workspace item {}.",
                    op.getOp(), source.getID());
            return;
        }

        String clarinLicenseName;
        if (op.getValue() instanceof String) {
            clarinLicenseName = (String) op.getValue();
        } else {
            JsonValueEvaluator jsonValEvaluator = (JsonValueEvaluator) op.getValue();
            // replace operation has value wrapped in the ObjectNode
            JsonNode jsonNodeValue = jsonValEvaluator.getValueNode().get("value");
            if (ObjectUtils.isEmpty(jsonNodeValue)) {
                log.info("Cannot get clarin license name value from the ReplaceOperation.");
                return;
            }
            clarinLicenseName = jsonNodeValue.asText();
        }

        // Delegate to the shared helper so the legacy `/license` path and the
        // section path `/sections/clarin-license/select` apply the same logic.
        try {
            ClarinLicenseSubmissionUtils.applyLicense(context, item, clarinLicenseName);
        } catch (ClarinLicenseNotFoundException ex) {
            throw new UnprocessableEntityException(ex.getMessage(), ex);
        }
    }

    private void grantDistributionLicense(Context context, WorkspaceItem source, Operation op)
            throws SQLException, AuthorizeException {
        // For Default License between user and repo
        EPerson submitter = context.getCurrentUser();

        // Get item
        Item item = source.getItem();
        try {
            // remove any existing DSpace license (just in case the user
            // accepted it previously)
            itemService.removeDSpaceLicense(context, item);

            if (op instanceof ReplaceOperation) {
                // It must be AddOperation
                return;
            }

            if (op.getValue() instanceof String) {
                log.error("Cannot set distribution license value because value is not string, it must be" +
                        "'true' or 'false' wrapped into string.");
                return;
            }
            String opValue = (String) op.getValue();

            // Validate if OP value is 'true' or 'false'
            if (!StringUtils.equalsAny("true", "false")) {
                log.error("Operation value is not 'true' or 'false'.");
                return;
            }

            // It is unsigned, do not continue for signing.
            if (StringUtils.equals("false", opValue)) {
                return;
            }

            // Sign the license
            String license = LicenseUtils.getLicenseText(context.getCurrentLocale(), source.getCollection(), item,
                    submitter);

            LicenseUtils.grantLicense(context, item, license, null);
        } catch (IOException e) {
            e.printStackTrace();
        }
    }
}
