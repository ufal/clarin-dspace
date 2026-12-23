/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.rest.repository;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

import jakarta.servlet.http.HttpServletRequest;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Logger;
import org.dspace.app.rest.Parameter;
import org.dspace.app.rest.SearchRestMethod;
import org.dspace.app.rest.converter.MetadataBitstreamWrapperConverter;
import org.dspace.app.rest.exception.DSpaceBadRequestException;
import org.dspace.app.rest.exception.RESTAuthorizationException;
import org.dspace.app.rest.exception.UnprocessableEntityException;
import org.dspace.app.rest.model.MetadataBitstreamWrapperRest;
import org.dspace.app.rest.model.wrapper.MetadataBitstreamWrapper;
import org.dspace.app.rest.security.BitstreamMetadataReadPermissionEvaluatorPlugin;
import org.dspace.authorize.AuthorizeException;
import org.dspace.authorize.service.AuthorizeService;
import org.dspace.content.Bitstream;
import org.dspace.content.Bundle;
import org.dspace.content.DSpaceObject;
import org.dspace.content.Item;
import org.dspace.content.PreviewContent;
import org.dspace.content.Thumbnail;
import org.dspace.content.service.BitstreamService;
import org.dspace.content.service.ItemService;
import org.dspace.content.service.PreviewContentService;
import org.dspace.core.Constants;
import org.dspace.core.Context;
import org.dspace.handle.service.HandleService;
import org.dspace.services.ConfigurationService;
import org.dspace.util.FileInfo;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Component;

/**
 * This controller returns content of the bitstream to the `Preview` box in the Item View.
 */
@Component(MetadataBitstreamWrapperRest.CATEGORY + "." + MetadataBitstreamWrapperRest.PLURAL_NAME)
public class MetadataBitstreamRestRepository extends DSpaceRestRepository<MetadataBitstreamWrapperRest, Integer> {
    private static Logger log = org.apache.logging.log4j.LogManager.getLogger(MetadataBitstreamRestRepository.class);
    private static String TEXT_HTML_MIME_TYPE = "text/html";

    @Autowired
    HandleService handleService;

    @Autowired
    MetadataBitstreamWrapperConverter metadataBitstreamWrapperConverter;

    @Autowired
    ItemService itemService;

    @Autowired
    BitstreamService bitstreamService;

    @Autowired
    PreviewContentService previewContentService;

    @Autowired
    ConfigurationService configurationService;

    @Autowired
    AuthorizeService authorizeService;

    @Autowired
    private BitstreamMetadataReadPermissionEvaluatorPlugin metadataReadPermission;

    /**
     * List one page of the bitstreams of the item identified by the handle, with their preview content.
     * The caller needs READ on that item (401 for anonymous, 403 otherwise); the check runs before any preview
     * content is generated or stored. Files whose metadata the caller cannot read are left out, by the same rule as in
     * {@link BitstreamRestRepository#findOne}.
     * The content of HTML files is left out, see {@link #findHtmlPreview}.
     */
    @SearchRestMethod(name = "byHandle")
    public Page<MetadataBitstreamWrapperRest> findByHandle(@Parameter(value = "handle", required = true) String handle,
                                                           @Parameter(value = "fileGrpType") String fileGrpType,
                                                           Pageable pageable) throws Exception {
        if (StringUtils.isBlank(handle)) {
            throw new DSpaceBadRequestException("handle cannot be null!");
        }
        Context context = obtainContext();
        if (Objects.isNull(context)) {
            throw new RuntimeException("Cannot obtain the context from the request.");
        }
        HttpServletRequest request = getRequestService().getCurrentRequest().getHttpServletRequest();
        String contextPath = request.getContextPath();
        List<MetadataBitstreamWrapperRest> rs = new ArrayList<>();
        DSpaceObject dso;

        boolean previewContentCreated = false;

        try {
            dso = handleService.resolveToObject(context, handle);
        } catch (Exception e) {
            throw new RuntimeException("Cannot resolve handle: " + handle);
        }

        if (!(dso instanceof Item)) {
            throw new UnprocessableEntityException("Cannot fetch bitstreams from different object than Item.");
        }

        Item item = (Item) dso;
        // The handle is resolved here rather than by a uuid path variable, so no @PreAuthorize covers this item.
        try {
            authorizeService.authorizeAction(context, item, Constants.READ);
        } catch (AuthorizeException e) {
            throw new RESTAuthorizationException(e);
        }
        List<String> fileGrpTypes = (fileGrpType == null ? List.of() : Arrays.asList(fileGrpType.split(",")));
        List<Bundle> bundles = findEnabledBundles(fileGrpTypes, item);
        if (!authorizeService.isAdmin(context, item)) {
            // Files of older items can still have their own READ policies in these bundles
            bundles.removeIf(bundle -> restrictedBundles().contains(bundle.getName()));
        }
        List<Bitstream> bitstreams = new ArrayList<>();
        for (Bundle bundle : bundles) {
            Thumbnail thumbnail = StringUtils.equals("THUMBNAIL", bundle.getName())
                    ? itemService.getThumbnail(context, item, false) : null;
            List<Bitstream> candidates = Objects.nonNull(thumbnail) ? List.of(thumbnail.getThumb())
                    : bundle.getBitstreams();
            // READ on the item was checked above, so READ on the bundle is enough for all its files
            boolean bundleReadable = authorizeService.authorizeActionBoolean(context, bundle, Constants.READ);
            for (Bitstream bitstream : candidates) {
                if (bundleReadable || metadataReadPermission.metadataReadPermissionOnBitstream(context, bitstream)) {
                    bitstreams.add(bitstream);
                }
            }
        }

        // An item can have hundreds of files, so only the files of the requested page get their preview
        List<Bitstream> page = bitstreams.stream()
                .skip(pageable.getOffset()).limit(pageable.getPageSize()).collect(Collectors.toList());
        for (Bitstream bitstream : page) {
            List<FileInfo> fileInfos = new ArrayList<>();
            boolean canPreview = previewContentService.canPreview(context, bitstream, true);
            // canPreview covers both file.preview.enabled and READ authorization
            if (canPreview && !isHtml(context, bitstream)) {
                try {
                    // Generate new content if we didn't find any
                    if (!previewContentService.hasPreview(context, bitstream)) {
                        boolean allowComposePreviewContent = configurationService.getBooleanProperty
                                ("create.file-preview.on-item-page-load", false);
                        if (allowComposePreviewContent) {
                            try {
                                fileInfos.addAll(previewContentService.getFilePreviewContent(context, bitstream));
                            } catch (AuthorizeException e) {
                                log.warn("Cannot create preview content for bitstream: {} because: {}",
                                        bitstream.getID(), e.getMessage());
                            }
                            if (!fileInfos.isEmpty()) {
                                for (FileInfo fi : fileInfos) {
                                    previewContentService.createPreviewContent(context, bitstream, fi);
                                }
                                previewContentCreated = true;
                            }
                        }
                    } else {
                        List<PreviewContent> prContents = previewContentService.getPreview(context, bitstream);
                        for (PreviewContent pc : prContents) {
                            fileInfos.add(previewContentService.createFileInfo(pc));
                        }
                    }
                } catch (Exception e) {
                    log.error("Cannot create preview content for bitstream: {} because: {}",
                            bitstream.getID(), e.getMessage());
                }
            }
            rs.add(toRest(context, item, bitstream, fileInfos, canPreview, contextPath));
        }

        // commit changes if any preview content was generated
        if (previewContentCreated) {
            context.commit();
        }

        return new PageImpl<>(rs, pageable, bitstreams.size());
    }

    /**
     * The preview of one HTML file. It is not stored in the database because it could be longer than the limit of the
     * database column, so the file is read only when the user opens its preview.
     *
     * @return the file with its content, or null when the file has no HTML preview or the user cannot read it
     */
    @SearchRestMethod(name = "htmlPreview")
    public MetadataBitstreamWrapperRest findHtmlPreview(@Parameter(value = "uuid", required = true) UUID uuid)
            throws Exception {
        Context context = obtainContext();
        Bitstream bitstream = bitstreamService.find(context, uuid);
        if (Objects.isNull(bitstream) || bitstream.isDeleted() || !isHtml(context, bitstream)
                || !(bitstreamService.getParentObject(context, bitstream) instanceof Item item)
                || !authorizeService.authorizeActionBoolean(context, item, Constants.READ)
                || (!authorizeService.isAdmin(context, item) && bitstream.getBundles().stream()
                        .anyMatch(bundle -> restrictedBundles().contains(bundle.getName())))
                || !previewContentService.canPreview(context, bitstream, true)) {
            return null;
        }
        String contextPath = getRequestService().getCurrentRequest().getHttpServletRequest().getContextPath();
        return toRest(context, item, bitstream, previewContentService.getFilePreviewContent(context, bitstream), true,
                contextPath);
    }

    private List<String> restrictedBundles() {
        return Arrays.asList(configurationService.getArrayProperty(
                "core.authorization.restricted-bundle", Constants.DEFAULT_RESTRICTED_BUNDLES));
    }

    private boolean isHtml(Context context, Bitstream bitstream) throws SQLException {
        return StringUtils.equals(bitstream.getFormat(context).getMIMEType(), TEXT_HTML_MIME_TYPE);
    }

    private MetadataBitstreamWrapperRest toRest(Context context, Item item, Bitstream bitstream,
                                                List<FileInfo> fileInfos, boolean canPreview, String contextPath)
            throws Exception {
        String url = previewContentService.composePreviewURL(context, item, bitstream, contextPath);
        MetadataBitstreamWrapper bts = new MetadataBitstreamWrapper(bitstream, fileInfos,
                bitstream.getFormat(context).getMIMEType(),
                bitstream.getDescription(), url, canPreview);
        return metadataBitstreamWrapperConverter.convert(bts, utils.obtainProjection());
    }

    /**
     * Check if the user is requested a specific bundle or all bundles.
     * The bundles of an item have no order of their own, so they are sorted to keep the pages consistent.
     */
    protected List<Bundle> findEnabledBundles(List<String> fileGrpTypes, Item item) {
        List<Bundle> itemBundles = new ArrayList<>(item.getBundles());
        itemBundles.sort(Comparator.comparing(Bundle::getID));
        if (fileGrpTypes.size() == 0) {
            return itemBundles;
        }

        List<Bundle> bundles = new ArrayList<>();
        for (String fileGrpType : fileGrpTypes) {
            for (Bundle bundle : itemBundles) {
                if (fileGrpType.equals(bundle.getName())) {
                    bundles.add(bundle);
                }
            }
        }

        return bundles;
    }

    @Override
    public MetadataBitstreamWrapperRest findOne(Context context, Integer integer) {
        return null;
    }

    @Override
    public Page<MetadataBitstreamWrapperRest> findAll(Context context, Pageable pageable) {
        return null;
    }

    @Override
    public Class<MetadataBitstreamWrapperRest> getDomainClass() {
        return MetadataBitstreamWrapperRest.class;
    }
}
