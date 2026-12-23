/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.discovery;

import static org.dspace.core.Utils.emptyIfNull;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.SequenceInputStream;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import com.google.common.base.Function;
import com.google.common.collect.Iterables;
import jakarta.annotation.Nullable;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.ArrayUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Logger;
import org.apache.solr.common.util.ContentStreamBase;
import org.dspace.authorize.AuthorizationBitstreamUtils;
import org.dspace.authorize.ResourcePolicy;
import org.dspace.authorize.factory.AuthorizeServiceFactory;
import org.dspace.authorize.service.AuthorizeService;
import org.dspace.authorize.service.ResourcePolicyService;
import org.dspace.content.Bitstream;
import org.dspace.content.BitstreamFormat;
import org.dspace.content.Bundle;
import org.dspace.content.Item;
import org.dspace.content.factory.ClarinServiceFactory;
import org.dspace.content.factory.ContentServiceFactory;
import org.dspace.content.service.BitstreamService;
import org.dspace.content.service.clarin.ClarinLicenseResourceMappingService;
import org.dspace.core.Constants;
import org.dspace.core.Context;
import org.dspace.eperson.Group;
import org.dspace.eperson.factory.EPersonServiceFactory;
import org.dspace.eperson.service.GroupService;
import org.dspace.services.ConfigurationService;
import org.dspace.services.factory.DSpaceServicesFactory;
import org.dspace.storage.bitstore.factory.StorageServiceFactory;
import org.dspace.storage.bitstore.service.BitstreamStorageService;

/**
 * Construct a <code>ContentStream</code> from a <code>File</code>
 */
public class FullTextContentStreams extends ContentStreamBase {
    private static final Logger log = org.apache.logging.log4j.LogManager.getLogger(FullTextContentStreams.class);

    public static final String FULLTEXT_BUNDLE = "TEXT";

    /**
     * Start of the dc.source the media filter (MediaFilterServiceImpl.processBitstream) sets on every
     * bitstream it writes.
     */
    public static final String FORMAT_FILTER_SOURCE_PREFIX = "Written by FormatFilter ";

    /**
     * Metadata field (dc.relation.isformatof) in which the media filter records, on the text it extracts, the
     * checksum of the source file, see {@link #getSourceChecksum(Bitstream)}.
     */
    public static final String SOURCE_CHECKSUM_SCHEMA = "dc";
    public static final String SOURCE_CHECKSUM_ELEMENT = "relation";
    public static final String SOURCE_CHECKSUM_QUALIFIER = "isformatof";

    protected final Context context;
    protected List<FullTextBitstream> fullTextStreams;
    protected BitstreamService bitstreamService;
    protected BitstreamStorageService bitstreamStorageService;
    protected AuthorizeService authorizeService;
    protected ResourcePolicyService resourcePolicyService;
    protected GroupService groupService;
    protected ClarinLicenseResourceMappingService clarinLicenseResourceMappingService;
    protected ConfigurationService configurationService;
    protected Group anonymousGroup;
    private boolean anonymousGroupResolved;
    private Boolean textBundleRestricted;
    private List<Bitstream> originals;
    private Map<String, List<Bitstream>> originalsByName;
    private Map<Bitstream, Boolean> sourceAccess;
    private Boolean allOriginalsDownloadable;

    public FullTextContentStreams(Context context, Item parentItem) throws SQLException {
        this.context = context;
        init(parentItem);
    }

    protected void init(Item parentItem) {
        fullTextStreams = new ArrayList<>();
        originals = null;
        originalsByName = null;
        sourceAccess = new IdentityHashMap<>();
        allOriginalsDownloadable = null;

        if (parentItem != null) {
            sourceInfo = parentItem.getHandle();

            //extracted full text is always extracted as plain text
            contentType = "text/plain";

            buildFullTextList(parentItem);
        }
    }

    private void buildFullTextList(Item parentItem) {
        // now get full text of any bitstreams in the TEXT bundle
        // trundle through the bundles
        List<Bundle> myBundles = parentItem.getBundles();

        for (Bundle myBundle : emptyIfNull(myBundles)) {
            if (StringUtils.equals(FULLTEXT_BUNDLE, myBundle.getName())) {
                // a-ha! grab the text out of the bitstreams
                List<Bitstream> bitstreams = myBundle.getBitstreams();
                log.debug("Processing full-text bitstreams. Item handle: " + sourceInfo);

                for (Bitstream fulltextBitstream : emptyIfNull(bitstreams)) {
                    if (fulltextBitstream == null) {
                        log.error("Found a NULL bitstream when processing full-text files: item handle:" + sourceInfo);
                        continue;
                    }

                    if (!isAnonymousReadable(parentItem, fulltextBitstream)) {
                        log.debug("Skipping restricted full-text bitstream "
                                + fulltextBitstream.getSequenceID() + " for item " + sourceInfo);
                        continue;
                    }

                    fullTextStreams.add(new FullTextBitstream(sourceInfo, fulltextBitstream));

                    log.debug("Added BitStream: "
                            + fulltextBitstream.getStoreNumber() + " "
                            + fulltextBitstream.getSequenceID() + " "
                            + fulltextBitstream.getName());
                }
            }
        }
    }

    /**
     * Full text is indexed only when Anonymous can download the TEXT bitstream and its ORIGINAL source.
     * The text gets a copy of the source policies only once, so both are checked. Text of an item without
     * ORIGINAL files is skipped, because its license can no longer be checked. An error counts as no.
     *
     * <p>A file replaced by another one with the same name keeps its old extracted text until the media filter
     * runs again, and that text must not be attributed to the new file. So a text on which the media filter
     * recorded the checksum of its source is only indexed when one of the source files has that checksum.</p>
     *
     * <p>When TEXT is on the {@code core.authorization.restricted-bundle} list, its bitstreams carry no
     * policies at all (admin only), so only the source files decide. Such text needs filter provenance and a source
     * checksum. A TEXT bitstream that still has READ policies (created before the bundle was restricted) is
     * checked as before.</p>
     */
    private boolean isAnonymousReadable(Item parentItem, Bitstream textBitstream) {
        try {
            List<Bitstream> sources = findSourceBitstreams(parentItem, textBitstream);
            if (sources.isEmpty()) {
                return false;
            }
            String recordedChecksum = null;
            if (StringUtils.startsWith(textBitstream.getSource(), FORMAT_FILTER_SOURCE_PREFIX)) {
                recordedChecksum = getBitstreamService().getMetadataFirstValue(textBitstream,
                    SOURCE_CHECKSUM_SCHEMA, SOURCE_CHECKSUM_ELEMENT, SOURCE_CHECKSUM_QUALIFIER, Item.ANY);
            }
            if (recordedChecksum != null && !isChecksumOfOneOf(recordedChecksum, sources)) {
                return false;
            }
            if (isTextBundleRestricted() && !hasReadPolicy(textBitstream)) {
                if (recordedChecksum == null) {
                    return false;
                }
            } else if (!hasAnonymousRead(textBitstream)) {
                return false;
            }
            if (!licenseAllowsAnonymous(textBitstream)) {
                return false;
            }
            // With no same-named original, the fallback returns the cached originals list itself.
            if (sources != originals) {
                return allSourcesDownloadable(sources);
            }
            if (allOriginalsDownloadable == null) {
                allOriginalsDownloadable = allSourcesDownloadable(originals);
            }
            return allOriginalsDownloadable;
        } catch (SQLException | RuntimeException e) {
            log.error("Unable to check read access for full-text bitstream of item "
                    + sourceInfo + ": " + e.getMessage(), e);
            return false;
        }
    }

    private boolean allSourcesDownloadable(List<Bitstream> sources) throws SQLException {
        for (Bitstream source : sources) {
            Boolean allowed = sourceAccess.get(source);
            if (allowed == null) {
                allowed = anonymousCanDownload(source);
                sourceAccess.put(source, allowed);
            }
            if (!allowed) {
                return false;
            }
        }
        return true;
    }

    /**
     * True when Anonymous may read the bitstream and its CLARIN license, if any, lets anonymous users
     * download it (confirmation NOT_REQUIRED or ALLOW_ANONYMOUS).
     */
    private boolean anonymousCanDownload(Bitstream bitstream) throws SQLException {
        return hasAnonymousRead(bitstream) && licenseAllowsAnonymous(bitstream);
    }

    private boolean licenseAllowsAnonymous(Bitstream bitstream) throws SQLException {
        return AuthorizationBitstreamUtils.licenseAllowsAnonymous(
            getClarinLicenseResourceMappingService().findByBitstreamUUID(context, bitstream.getID()));
    }

    /**
     * True when a date-valid READ policy is given to Anonymous or to a group that contains Anonymous.
     */
    private boolean hasAnonymousRead(Bitstream bitstream) throws SQLException {
        Group anonymous = getAnonymousGroup();
        if (anonymous == null) {
            return false;
        }
        List<ResourcePolicy> policies =
            getAuthorizeService().getPoliciesActionFilter(context, bitstream, Constants.READ);
        for (ResourcePolicy policy : policies) {
            Group policyGroup = policy.getGroup();
            if (policyGroup == null || !getResourcePolicyService().isDateValid(policy)) {
                continue;
            }
            if (anonymous.equals(policyGroup)
                    || getGroupService().isParentOf(context, policyGroup, anonymous)) {
                return true;
            }
        }
        return false;
    }

    private boolean hasReadPolicy(Bitstream bitstream) throws SQLException {
        return !getAuthorizeService().getPoliciesActionFilter(context, bitstream, Constants.READ).isEmpty();
    }

    private boolean isChecksumOfOneOf(String recordedChecksum, List<Bitstream> sources) {
        for (Bitstream source : sources) {
            if (recordedChecksum.equals(getSourceChecksum(source))) {
                return true;
            }
        }
        return false;
    }

    /**
     * @return the value the media filter records on a text extracted from the given source file: the source's
     *         checksum algorithm and checksum, or null when the source has no checksum. Versioning copies both
     *         the bitstream checksums and the bitstream metadata, so a new version keeps the link.
     */
    public static String getSourceChecksum(Bitstream source) {
        if (source == null || StringUtils.isBlank(source.getChecksum())) {
            return null;
        }
        return source.getChecksumAlgorithm() + ":" + source.getChecksum();
    }

    private boolean isTextBundleRestricted() {
        if (textBundleRestricted == null) {
            textBundleRestricted = ArrayUtils.contains(getConfigurationService().getArrayProperty(
                "core.authorization.restricted-bundle", Constants.DEFAULT_RESTRICTED_BUNDLES), FULLTEXT_BUNDLE);
        }
        return textBundleRestricted;
    }

    /**
     * Looked up once per item instead of once per bitstream.
     */
    private Group getAnonymousGroup() throws SQLException {
        if (!anonymousGroupResolved) {
            anonymousGroup = getGroupService().findByName(context, Group.ANONYMOUS);
            anonymousGroupResolved = true;
        }
        return anonymousGroup;
    }

    /**
     * The ORIGINAL files the text was extracted from. Text extraction names its output "source name" + ".txt".
     * When no ORIGINAL file has that name (renamed, or text added by hand), all ORIGINAL files count.
     */
    private List<Bitstream> findSourceBitstreams(Item parentItem, Bitstream textBitstream) {
        String textName = textBitstream.getName();
        String sourceName = textName != null && textName.endsWith(".txt")
            ? textName.substring(0, textName.length() - ".txt".length()) : null;

        if (originals == null) {
            originals = collectOriginals(parentItem);
        }
        if (sourceName == null) {
            return originals;
        }
        if (originalsByName == null) {
            originalsByName = indexOriginalsByName();
        }
        return originalsByName.getOrDefault(sourceName, originals);
    }

    private List<Bitstream> collectOriginals(Item parentItem) {
        List<Bitstream> files = new ArrayList<>();
        for (Bundle bundle : emptyIfNull(parentItem.getBundles())) {
            if (StringUtils.equals(Constants.CONTENT_BUNDLE_NAME, bundle.getName())) {
                for (Bitstream bitstream : emptyIfNull(bundle.getBitstreams())) {
                    if (bitstream == null) {
                        continue;
                    }
                    files.add(bitstream);
                }
            }
        }
        return files;
    }

    private Map<String, List<Bitstream>> indexOriginalsByName() {
        Map<String, List<Bitstream>> byName = new HashMap<>();
        for (Bitstream bitstream : originals) {
            String name = bitstream.getName();
            if (name != null) {
                byName.computeIfAbsent(name, key -> new ArrayList<>()).add(bitstream);
            }
        }
        return byName;
    }

    @Override
    public String getName() {
        return StringUtils.join(Iterables.transform(fullTextStreams, new Function<FullTextBitstream, String>() {
            @Nullable
            @Override
            public String apply(@Nullable FullTextBitstream input) {
                return input == null ? "" : input.getFileName();
            }
        }), ";");
    }

    @Override
    public Long getSize() {
        long result = 0;

        if (CollectionUtils.isNotEmpty(fullTextStreams)) {
            Iterable<Long> individualSizes = Iterables
                .transform(fullTextStreams, new Function<FullTextBitstream, Long>() {
                    @Nullable
                    @Override
                    public Long apply(@Nullable FullTextBitstream input) {
                        return input == null ? 0L : input.getSize();
                    }
                });

            for (Long size : individualSizes) {
                result += size;
            }
        }

        return result;
    }

    @Override
    public Reader getReader() throws IOException {
        return super.getReader();
    }

    @Override
    public InputStream getStream() throws IOException {
        try {
            return new SequenceInputStream(new FullTextEnumeration(fullTextStreams.iterator()));
        } catch (Exception e) {
            log.error("Unable to add full text bitstreams to SOLR for item " + sourceInfo + ": " + e.getMessage(), e);
            return new ByteArrayInputStream((e.getClass() + ": " + e.getMessage()).getBytes(StandardCharsets.UTF_8));
        }
    }

    public boolean isEmpty() {
        return CollectionUtils.isEmpty(fullTextStreams);
    }

    private BitstreamService getBitstreamService() {
        if (bitstreamService == null) {
            bitstreamService = ContentServiceFactory.getInstance().getBitstreamService();
        }
        return bitstreamService;
    }

    private BitstreamStorageService getBitstreamStorageService() {
        if (bitstreamStorageService == null) {
            bitstreamStorageService = StorageServiceFactory.getInstance().getBitstreamStorageService();
        }
        return bitstreamStorageService;
    }

    private AuthorizeService getAuthorizeService() {
        if (authorizeService == null) {
            authorizeService = AuthorizeServiceFactory.getInstance().getAuthorizeService();
        }
        return authorizeService;
    }

    private ResourcePolicyService getResourcePolicyService() {
        if (resourcePolicyService == null) {
            resourcePolicyService = AuthorizeServiceFactory.getInstance().getResourcePolicyService();
        }
        return resourcePolicyService;
    }

    private GroupService getGroupService() {
        if (groupService == null) {
            groupService = EPersonServiceFactory.getInstance().getGroupService();
        }
        return groupService;
    }

    private ClarinLicenseResourceMappingService getClarinLicenseResourceMappingService() {
        if (clarinLicenseResourceMappingService == null) {
            clarinLicenseResourceMappingService =
                ClarinServiceFactory.getInstance().getClarinLicenseResourceMappingService();
        }
        return clarinLicenseResourceMappingService;
    }

    private ConfigurationService getConfigurationService() {
        if (configurationService == null) {
            configurationService = DSpaceServicesFactory.getInstance().getConfigurationService();
        }
        return configurationService;
    }

    private class FullTextBitstream {
        private final String itemHandle;
        private final Bitstream bitstream;

        public FullTextBitstream(final String parentHandle, final Bitstream file) {
            this.itemHandle = parentHandle;
            this.bitstream = file;
        }

        public String getContentType(final Context context) throws SQLException {
            BitstreamFormat format = bitstream != null ? bitstream.getFormat(context) : null;
            return format == null ? null : StringUtils.trimToEmpty(format.getMIMEType());
        }

        public String getFileName() {
            return bitstream != null ? StringUtils.trimToEmpty(bitstream.getName()) : null;
        }

        public long getSize() {
            return bitstream != null ? bitstream.getSizeBytes() : -1;
        }

        public InputStream getInputStream() throws SQLException, IOException {
            // Read access was already decided when the stream was selected. Reading through BitstreamService
            // would check READ again for the user whose change triggered the reindex, who usually cannot read
            // the admin-only text of a restricted TEXT bundle.
            return getBitstreamStorageService().retrieve(context, bitstream);
        }

        public String getItemHandle() {
            return itemHandle;
        }
    }

    /**
     * {@link Enumeration} is implemented because instances of this class are
     * passed to a JDK class that requires this obsolete type.
     */
    @SuppressWarnings("JdkObsolete")
    private static class FullTextEnumeration implements Enumeration<InputStream> {

        private final Iterator<FullTextBitstream> fulltextIterator;

        public FullTextEnumeration(final Iterator<FullTextBitstream> fulltextIterator) {
            this.fulltextIterator = fulltextIterator;
        }

        @Override
        public boolean hasMoreElements() {
            return fulltextIterator.hasNext();
        }

        @Override
        public InputStream nextElement() {
            InputStream inputStream = null;
            FullTextBitstream bitstream = null;

            try {
                bitstream = fulltextIterator.next();
                inputStream = bitstream.getInputStream();
            } catch (Exception e) {
                log.warn("Unable to add full text bitstream " + (bitstream == null ? "NULL" :
                    bitstream.getFileName() + " for item " + bitstream.getItemHandle())
                             + " to SOLR:" + e.getMessage(), e);

                inputStream = new ByteArrayInputStream(
                    (e.getClass() + ": " + e.getMessage()).getBytes(StandardCharsets.UTF_8));
            }

            return inputStream == null ? null : new SequenceInputStream(
                new ByteArrayInputStream("\n".getBytes(StandardCharsets.UTF_8)), inputStream);
        }
    }

}

