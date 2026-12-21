/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.content;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.StringWriter;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamWriter;

import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZFile;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream;
import org.apache.commons.io.input.BoundedInputStream;
import org.apache.commons.io.input.BoundedReader;
import org.apache.commons.lang3.StringUtils;
import org.dspace.app.util.Util;
import org.dspace.authorize.AuthorizeException;
import org.dspace.authorize.MissingLicenseAgreementException;
import org.dspace.authorize.service.AuthorizeService;
import org.dspace.content.dao.PreviewContentDAO;
import org.dspace.content.service.BitstreamService;
import org.dspace.content.service.PreviewContentService;
import org.dspace.core.Constants;
import org.dspace.core.Context;
import org.dspace.services.ConfigurationService;
import org.dspace.storage.bitstore.service.BitstreamStorageService;
import org.dspace.util.FileInfo;
import org.dspace.util.FileTreeViewGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

/**
 * Service implementation for the PreviewContent object.
 *
 * @author Michaela Paurikova (dspace at dataquest.sk)
 */
public class PreviewContentServiceImpl implements PreviewContentService {

    /**
     * logger
     */
    private static final Logger log = LoggerFactory.getLogger(PreviewContentServiceImpl.class);

    private final String ARCHIVE_TYPE_ZIP = "zip";
    private final String ARCHIVE_TYPE_TAR = "tar";
    private final String ARCHIVE_TYPE_GZ = "gz";
    private final String ARCHIVE_TYPE_TGZ = "tgz";
    private final String ARCHIVE_TYPE_XZ = "xz";
    private final String ARCHIVE_TYPE_7Z = "7z";

    // This constant is used to limit the length of the preview content stored in the database to prevent
    // the database from being overloaded with large amounts of data.
    private static final int MAX_PREVIEW_COUNT_LENGTH = 2000;
    // HTML is not stored in the database, so its preview can be longer.
    private static final int MAX_HTML_PREVIEW_LENGTH = 1_000_000;
    // An archive is read until it unpacks to this multiple of its own size, or to the minimum for a small archive.
    private static final int MAX_UNPACK_RATIO = 100;
    private static final long MIN_UNPACK_LIMIT = 100L * 1024 * 1024;
    // The memory for unpacking one archive. The highest xz level needs 65 MB.
    private static final int MAX_UNPACK_MEMORY_KB = 256 * 1024;
    // Entries nested deeper, or with a longer path, are left out of the preview.
    private static final int MAX_PATH_DEPTH = 100;
    private static final int MAX_PATH_LENGTH = 2000;
    // Initial capacity for the list of extracted file paths, set to 200 based on typical archive file counts.
    private static final int ESTIMATED_FILE_COUNT = 200;

    // Configured ZIP file preview limit (default: 1000) - if the ZIP file contains more files, it will be truncated
    @Value("${file.preview.zip.limit.length:1000}")
    private int maxPreviewCount;


    @Autowired
    PreviewContentDAO previewContentDAO;
    @Autowired(required = true)
    AuthorizeService authorizeService;
    @Autowired
    ConfigurationService configurationService;
    @Autowired
    BitstreamService bitstreamService;
    @Autowired
    BitstreamStorageService bitstreamStorageService;

    @Override
    public PreviewContent create(Context context, Bitstream bitstream, String name, String content,
                                 boolean isDirectory, String size, Map<String, PreviewContent> subPreviewContents)
            throws SQLException {
        // no authorization required!
        // Create a table row
        PreviewContent previewContent = previewContentDAO.create(context, new PreviewContent(bitstream, name, content,
                isDirectory, size, subPreviewContents));
        log.info("Created new preview content of ID = {}", previewContent.getID());
        return previewContent;
    }

    @Override
    public PreviewContent create(Context context, PreviewContent previewContent) throws SQLException {
        //no authorization required!
        PreviewContent newPreviewContent = previewContentDAO.create(context, new PreviewContent(previewContent));
        log.info("Created new preview content of ID = {}", newPreviewContent.getID());
        return newPreviewContent;
    }

    @Override
    public void delete(Context context, PreviewContent previewContent) throws SQLException, AuthorizeException {
        if (!authorizeService.isAdmin(context)) {
            throw new AuthorizeException(
                    "You must be an admin to delete an CLARIN Content Preview");
        }
        previewContentDAO.delete(context, previewContent);
    }

    @Override
    public PreviewContent find(Context context, int valueId) throws SQLException {
        return previewContentDAO.findByID(context, PreviewContent.class, valueId);
    }

    @Override
    public List<PreviewContent> findByBitstream(Context context, UUID bitstreamId) throws SQLException {
        return previewContentDAO.findByBitstream(context, bitstreamId);
    }

    @Override
    public boolean hasPreview(Context context, Bitstream bitstream) throws SQLException {
        return previewContentDAO.hasPreview(context, bitstream);
    }

    @Override
    public List<PreviewContent> getPreview(Context context, Bitstream bitstream) throws SQLException {
        return previewContentDAO.getPreview(context, bitstream);
    }

    @Override
    public List<PreviewContent> findAll(Context context) throws SQLException {
        return previewContentDAO.findAll(context, PreviewContent.class);
    }

    @Override
    public boolean canPreview(Context context, Bitstream bitstream, boolean authorization)
            throws SQLException, AuthorizeException {
        // Check it is allowed by configuration
        boolean isAllowedByCfg = configurationService.getBooleanProperty("file.preview.enabled", true);
        if (!isAllowedByCfg) {
            return false;
        }
        if (authorization) {
            // Verify that bitstream policy allows user to READ the bitstream.
            // If not, the preview content is disabled.
            try {
                authorizeService.authorizeAction(context, bitstream, Constants.READ);
            } catch (AuthorizeException e) {
                // In case the license agreement(for bitstream downloading) is needed,
                // the MissingLicenseAgreementException, that extends AuthorizeException, is thrown.
                // For this case we also disable the content preview.
                // Otherwise, user could see the content of some files without accepting the agreement,
                // which could cause a security issue.
                return false;
            }
        }
        return true;
    }

    @Override
    public List<FileInfo> getFilePreviewContent(Context context, Bitstream bitstream) throws Exception {
        List<FileInfo> fileInfos = new ArrayList<>();
        File file = null;

        try {
            if (StringUtils.equals(bitstream.getFormat(context).getMIMEType(), "text/html")) {
                // HTML is not stored, so it is read on every request. `retrieveFile` would leave a temporary copy
                // of the whole file each time when the file is in S3.
                fileInfos.add(new FileInfo(getFileContent(bitstreamService.retrieve(context, bitstream), false),
                        false));
                return fileInfos;
            }
            file = bitstreamService.retrieveFile(context, bitstream, true); // Retrieve the file

            if (Objects.nonNull(file)) {
                fileInfos = processFileToFilePreview(context, bitstream, file);
            }
        } catch (MissingLicenseAgreementException e) {
            log.warn("File Preview disabled: Missing license agreement!");
            throw e;
        } catch (AuthorizeException e) {
            log.warn("File Preview disabled: Authorization error!");
            throw e;
        } catch (IOException e) {
            log.error("IOException during file processing: ", e);
            throw e;
        } finally {
            if (Objects.nonNull(file)) {
                bitstreamStorageService.releaseFile(bitstream, file);
            }
        }
        return fileInfos;
    }

    @Override
    public PreviewContent createPreviewContent(Context context, Bitstream bitstream, FileInfo fi) throws SQLException {
        Hashtable<String, PreviewContent> sub = createSubMap(fi.sub, value -> {
            try {
                return createPreviewContent(context, bitstream, value);
            } catch (SQLException e) {
                String msg = "Database error occurred while creating new preview content " +
                        "for bitstream with ID = " + bitstream.getID() + " Error msg: " + e.getMessage();
                log.error(msg, e);
                throw new RuntimeException(msg, e);
            }
        });
        return create(context, bitstream, fi.name, fi.content, fi.isDirectory, fi.size, sub);
    }

    @Override
    public FileInfo createFileInfo(PreviewContent pc) {
        Hashtable<String, FileInfo> sub = createSubMap(pc.sub, this::createFileInfo);
        return new FileInfo(pc.name, pc.content, pc.size, pc.isDirectory, sub);
    }

    @Override
    public List<FileInfo> processFileToFilePreview(Context context, Bitstream bitstream, File file) throws Exception {
        List<FileInfo> fileInfos = new ArrayList<>();
        String bitstreamMimeType = bitstream.getFormat(context).getMIMEType();
        if (bitstreamMimeType.equals("text/plain")) {
            if (!validateBitstreamNameWithType(bitstream, "zip,tar,gz,tar.gz,tar.bz2,tar.xz,xz,7z")) {
                throw new IOException("The file has an incorrect type according to the MIME type stored in the " +
                        "database. This could cause the ZIP file to be previewed as a text file, potentially leading" +
                        " to a database error.");
            }
            String data = getFileContent(new FileInputStream(file), true);
            fileInfos.add(new FileInfo(data, false));
        } else {
            String data = "";
            Map<String, String> archiveTypes = Map.of(
                    "application/zip", ARCHIVE_TYPE_ZIP,
                    "application/x-tar", ARCHIVE_TYPE_TAR,
                    "application/gzip", ARCHIVE_TYPE_GZ,
                    "application/x-gzip", ARCHIVE_TYPE_GZ,
                    "application/x-gtar", ARCHIVE_TYPE_TGZ,
                    "application/x-xz", ARCHIVE_TYPE_XZ,
                    "application/x-7z-compressed", ARCHIVE_TYPE_7Z
            );
            if (archiveTypes.containsKey(bitstreamMimeType)) {
                data = extractFile(file, archiveTypes.get(bitstreamMimeType), bitstream);
                fileInfos = FileTreeViewGenerator.parse(data);
            }
        }
        return fileInfos;
    }

    public String composePreviewURL(Context context, Item item, Bitstream bitstream, String contextPath) {
        String identifier = null;
        if (Objects.nonNull(item) && Objects.nonNull(item.getHandle())) {
            identifier = "handle/" + item.getHandle();
        } else if (Objects.nonNull(item)) {
            identifier = "item/" + item.getID();
        } else {
            identifier = "id/" + bitstream.getID();
        }
        String url = contextPath + "/api/core/bitstreams/" + identifier;
        try {
            if (bitstream.getName() != null) {
                url += "/" + Util.encodeBitstreamName(bitstream.getName(), "UTF-8");
            }
        } catch (UnsupportedEncodingException uee) {
            log.error("UnsupportedEncodingException", uee);
        }
        url += "?sequence=" + bitstream.getSequenceID();

        String isAllowed = "n";
        try {
            if (authorizeService.authorizeActionBoolean(context, bitstream, Constants.READ)) {
                isAllowed = "y";
            }
        } catch (SQLException e) {
            log.error("Cannot authorize bitstream action because: " + e.getMessage());
        }

        url += "&isAllowed=" + isAllowed;
        return url;
    }

    /**
     * Validate the bitstream name with the specified type. Check if the ZIP file is not previewed as a text file.
     * @param bitstream
     * @param forbiddenTypes "in the form of 'type1,type2,type3'"
     * @return
     */
    private boolean validateBitstreamNameWithType(Bitstream bitstream, String forbiddenTypes) {
        ArrayList<String> forbiddenTypesList = new ArrayList(Arrays.asList(forbiddenTypes.split(",")));
        for (String forbiddenType : forbiddenTypesList) {
            if (bitstream.getName().endsWith(forbiddenType)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Define the hierarchy organization for preview content and file info.
     * The hierarchy is established by the sub map.
     * If a content item contains a sub map, it is considered a directory; if not, it is a file.
     * @param sourceMap  sub map that is used as a pattern
     * @param creator    creator function
     * @return           created sub map
     */
    private <T, U> Hashtable<String, T> createSubMap(Map<String, U> sourceMap, Function<U, T> creator) {
        if (sourceMap == null) {
            return null;
        }

        Hashtable<String, T> sub = new Hashtable<>();
        for (Map.Entry<String, U> entry : sourceMap.entrySet()) {
            sub.put(entry.getKey(), creator.apply(entry.getValue()));
        }
        return sub;
    }

    /**
     * Adds the path and the size of a file in an archive to the list of file paths.
     * @param filePaths the list of file paths to add to
     * @param path the file path
     * @param size the size of the file
     */
    private void addFilePath(List<String> filePaths, String path, long size) {
        if (path == null || path.indexOf('\0') >= 0 || path.length() > MAX_PATH_LENGTH
                || StringUtils.countMatches(path, '/') > MAX_PATH_DEPTH) {
            log.debug("Archive entry left out of the preview: {}", StringUtils.abbreviate(path, 200));
            return;
        }
        filePaths.add(path + "|" + size);
    }

    /**
     * Processes tar.gz file, extracting its entries and adding their paths to the provided list.
     * @param filePaths the list to populate with the extracted file paths
     * @param file the tar.gz file data
     * @param bitstream Bitstream object
     */
    private void processTarGzipFile(List<String> filePaths, File file, Bitstream bitstream) {
        try (LimitedTarInputStream tarInput = getTarGzipInputStream(file)) {
            processTarFile(filePaths, tarInput);
        } catch (IOException ex) {
            log.warn("Error while processing file {}", bitstream.getName(), ex);
        }
    }

    /**
     * Processes gzip file, extracting its entries and adding their paths to the provided list.
     * @param filePaths the list to populate with the extracted file paths
     * @param file the gzip file data
     * @param bitstream Bitstream object
     */
    private void processGzipFile(List<String> filePaths, File file, Bitstream bitstream) {
        String fileName = bitstream.getName();
        if (fileName == null) {
            logBitstreamNameIsNull();
        } else {
            if (fileName.toLowerCase().endsWith(".tar.gz") || fileName.toLowerCase().endsWith(".tgz")) {
                processTarGzipFile(filePaths, file, bitstream);
            } else {
                try (InputStream is = limitUnpackedSize(
                        new GzipCompressorInputStream(new FileInputStream(file)), file)) {
                    long fileSize = getUncompressedFileSize(is);
                    addFilePath(filePaths, getFileNameFromBitstream(fileName, ".gz"), fileSize);
                } catch (IOException ex) {
                    log.warn("Error while processing file {}", fileName, ex);
                }
            }
        }
    }

    /**
     * Processes xz file, extracting its entries and adding their paths to the provided list.
     * @param filePaths the list to populate with the extracted file paths
     * @param file the xz file data
     * @param bitstream Bitstream object
     */
    private void processXzFile(List<String> filePaths, File file, Bitstream bitstream) {
        String fileName = bitstream.getName();
        if (fileName == null) {
            logBitstreamNameIsNull();
        } else {
            if (fileName.toLowerCase().endsWith("tar.xz")) {
                try (LimitedTarInputStream tarInput = getTarXzInputStream(file)) {
                    processTarFile(filePaths, tarInput);
                } catch (IOException ex) {
                    log.warn("Error while processing file {}", fileName, ex);
                }
            } else {
                try (InputStream is = getXzInputStream(file)) {
                    long fileSize = getUncompressedFileSize(is);
                    addFilePath(filePaths, getFileNameFromBitstream(fileName, ".xz"), fileSize);
                } catch (IOException ex) {
                    log.warn("Error while processing file {}", fileName, ex);
                }
            }
        }
    }

    /**
     * Processes 7z file, extracting its entries and adding their paths to the provided list.
     * @param filePaths the list to populate with the extracted file paths
     * @param file the 7z file data
     * @param bitstream Bitstream object
     */
    private void process7zFile(List<String> filePaths, File file, Bitstream bitstream) {
        try (SevenZFile sevenZFile = SevenZFile.builder().setFile(file)
                .setMaxMemoryLimitKiB(MAX_UNPACK_MEMORY_KB).get()) {
            // The list of the entries is in the header, nothing has to be unpacked
            for (SevenZArchiveEntry entry : sevenZFile.getEntries()) {
                if (filePaths.size() >= maxPreviewCount) {
                    filePaths.add("... (too many files)");
                    break;
                }
                if (!entry.isDirectory()) {
                    String name = entry.getName();
                    long size = entry.getSize();
                    addFilePath(filePaths, name, size);
                }
            }
        } catch (IOException ex) {
            log.warn("Error while processing file {}", bitstream.getName(), ex);
        }
    }

    /**
     * Processes a TAR file, extracting its entries and adding their paths to the provided list.
     * @param filePaths the list to populate with the extracted file paths
     * @param file the TAR file data
     * @param bitstream Bitstream object
     */
    private void processTarFile(List<String> filePaths, File file, Bitstream bitstream) {
        try (LimitedTarInputStream tarInput = getTarInputStream(file)) {
            processTarFile(filePaths, tarInput);
        } catch (IOException ex) {
            log.warn("Error while processing file {}", bitstream.getName(), ex);
        }
    }

    /**
     * Parses a ZIP file and extracts the names and sizes of its entries.
     *
     * @param filePaths the list to populate with entry names
     * @param file      the ZIP file to read
     * @param bitstream Bitstream object
     */
    private void processZipFile(List<String> filePaths, File file, Bitstream bitstream) {
        try (ZipFile zipFile = new ZipFile(file)) {
            Enumeration<? extends ZipEntry> entries = zipFile.entries();
            while (entries.hasMoreElements()) {
                if (filePaths.size() >= maxPreviewCount) {
                    filePaths.add("... (too many files)");
                    break;
                }
                ZipEntry entry = entries.nextElement();
                if (!entry.isDirectory()) {
                    addFilePath(filePaths, entry.getName(), entry.getSize());
                }
            }
        } catch (IOException ex) {
            log.warn("Error while processing file {}", bitstream.getName(), ex);
        }
    }

    /**
     * Builds an XML response string based on the provided list of file paths.
     * @param filePaths the list of file paths to include in the XML response
     * @return an XML string representation of the file paths
     */
    private String buildXmlResponse(List<String> filePaths) {
        StringWriter stringWriter = new StringWriter();
        XMLOutputFactory factory = XMLOutputFactory.newInstance();
        XMLStreamWriter writer = null;
        try {
            writer = factory.createXMLStreamWriter(stringWriter);

            writer.writeStartDocument("UTF-8", "1.0");
            writer.writeStartElement("root");

            int count = 0;
            for (String filePath : filePaths) {
                if (count >= maxPreviewCount) {
                    writer.writeStartElement("element");
                    writer.writeCharacters("...too many files...|0");
                    writer.writeEndElement();
                    break;
                }
                writer.writeStartElement("element");
                writer.writeCharacters(filePath);
                writer.writeEndElement();
                count++;
            }

            writer.writeEndElement(); // </root>
            writer.writeEndDocument();
            writer.flush();
            writer.close();

        } catch (Exception e) {
            log.error("Failed to build XML response", e);
            return "<root><error>Failed to generate preview</error></root>";
        }

        return stringWriter.toString();
    }

    /**
     * Processes  file data based on the specified file type (tar or zip),
     * and returns an XML representation of the file paths.
     * @param file the file data
     * @param fileType the type of file to extract ("tar" or "zip")
     * @param bitstream the bitstream object
     * @return an XML string representing the extracted file paths
     */
    private String extractFile(File file, String fileType, Bitstream bitstream) {
        List<String> filePaths = new ArrayList<>(ESTIMATED_FILE_COUNT);
        // Process the file based on its type
        switch (fileType) {
            case ARCHIVE_TYPE_TGZ:
                processTarGzipFile(filePaths, file, bitstream);
                break;
            case ARCHIVE_TYPE_GZ:
                processGzipFile(filePaths, file, bitstream);
                break;
            case ARCHIVE_TYPE_XZ:
                processXzFile(filePaths, file, bitstream);
                break;
            case ARCHIVE_TYPE_7Z:
                process7zFile(filePaths, file, bitstream);
                break;
            case ARCHIVE_TYPE_TAR:
                processTarFile(filePaths, file, bitstream);
                break;
            case ARCHIVE_TYPE_ZIP:
                processZipFile(filePaths, file, bitstream);
                break;
            default:
            // No default case required here
        }
        return buildXmlResponse(filePaths);
    }

    /**
     * Read the beginning of the file and return it as String
     * @param input the content of the file, it is closed here
     * @param cutResult whether to limit the content length to the length of the database column
     * @return content of the file as a String
     * @throws IOException if an error occurs reading the file
     */
    private String getFileContent(InputStream input, boolean cutResult) throws IOException {
        StringBuilder content = new StringBuilder();
        // A line break can take two characters in the file and it takes one in the content
        int maxCharsToRead = cutResult ? 2 * (MAX_PREVIEW_COUNT_LENGTH + 1) : MAX_HTML_PREVIEW_LENGTH;

        try (BufferedReader reader = new BufferedReader(new BoundedReader(
                new InputStreamReader(input, StandardCharsets.UTF_8), maxCharsToRead))) {

            String line;
            while ((line = reader.readLine()) != null) {
                if (cutResult && content.length() > MAX_PREVIEW_COUNT_LENGTH) {
                    content.append(" . . .");
                    break;
                }
                content.append(line).append("\n");
            }
        } catch (IOException e) {
            log.error("IOException during creating the preview content because: ", e);
            throw e; // Optional: rethrow if you want the exception to propagate
        }

        return cutResult ? ensureMaxLength(content.toString()) : content.toString();
    }

    /**
     * Trims the input string to ensure it does not exceed the maximum length for the database column.
     * @param input The original string to be trimmed.
     * @return A string that is truncated to the maximum length if necessary.
     */
    private static String ensureMaxLength(String input) {
        if (input == null) {
            return null;
        }

        // Check if the input string exceeds the maximum preview length
        if (input.length() > MAX_PREVIEW_COUNT_LENGTH) {
            // Truncate the string and append " . . ."
            int previewLength = MAX_PREVIEW_COUNT_LENGTH - 6; // Subtract length of " . . ."
            return input.substring(0, previewLength) + " . . .";
        } else {
            // Return the input string as is if it's within the preview length
            return input;
        }
    }

    private static LimitedTarInputStream getTarInputStream(File file) throws IOException {
        return getTarInputStream(new FileInputStream(file));
    }

    private static LimitedTarInputStream getTarGzipInputStream(File file) throws IOException {
        return getTarInputStream(limitUnpackedSize(new GzipCompressorInputStream(new FileInputStream(file)), file));
    }

    private static LimitedTarInputStream getTarXzInputStream(File file) throws IOException {
        return getTarInputStream(getXzInputStream(file));
    }

    private static InputStream getXzInputStream(File file) throws IOException {
        return limitUnpackedSize(
                new XZCompressorInputStream(new FileInputStream(file), false, MAX_UNPACK_MEMORY_KB), file);
    }

    private static LimitedTarInputStream getTarInputStream(InputStream fis) {
        return new LimitedTarInputStream(new BufferedInputStream(fis));
    }

    /**
     * Limits how much of an archive is unpacked, by the size of the archive.
     */
    private static InputStream limitUnpackedSize(InputStream unpacked, File file) throws IOException {
        return BoundedInputStream.builder()
                .setInputStream(unpacked)
                .setMaxCount(Math.max(MIN_UNPACK_LIMIT, file.length() * MAX_UNPACK_RATIO))
                .setOnMaxCount((max, count) -> {
                    throw new IOException("The archive unpacks to more than " + max + " bytes.");
                })
                .get();
    }

    private void processTarFile(List<String> filePaths, LimitedTarInputStream tarInput) throws IOException {
        TarArchiveEntry entry;
        while ((entry = tarInput.nextEntry()) != null) {
            if (filePaths.size() >= maxPreviewCount) {
                filePaths.add("... (too many files)");
                break;
            }
            if (!entry.isDirectory()) {
                String name = entry.getName();
                long size = entry.getSize();
                addFilePath(filePaths, name, size);
            }
        }
    }

    private static long getUncompressedFileSize(InputStream is) throws IOException {
        return is.transferTo(OutputStream.nullOutputStream());
    }

    private static String getFileNameFromBitstream(String fileName, String extension) {
        if (fileName.toLowerCase().endsWith(extension)) {
            return fileName.substring(0, fileName.length() - extension.length());
        } else {
            return fileName;
        }
    }

    private static void logBitstreamNameIsNull() {
        log.warn("Error while processing file: Bitstream name is null");
    }
}