/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.content;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.archivers.tar.TarConstants;
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream;
import org.apache.commons.lang3.StringUtils;
import org.dspace.content.service.BitstreamService;
import org.dspace.core.Context;
import org.dspace.util.FileInfo;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Tests how much of an uploaded file is read for its preview.
 */
public class PreviewContentServiceImplTest {

    private static final int MB = 1024 * 1024;
    private static final int XZ_DICTIONARY_64_MB = 28;
    private static final int XZ_DICTIONARY_1_GB = 36;

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private final Context context = mock(Context.class);
    private final PreviewContentServiceImpl service = new PreviewContentServiceImpl();

    @Before
    public void setUp() {
        ReflectionTestUtils.setField(service, "maxPreviewCount", 1000);
    }

    @Test
    public void shortTextIsReturnedWhole() throws Exception {
        assertEquals("first\nsecond\n", previewText("text/plain", "first\r\nsecond"));
    }

    @Test
    public void longTextIsCut() throws Exception {
        String expected = StringUtils.repeat("a\n", 997) + " . . .";

        assertEquals(expected, previewText("text/plain", StringUtils.repeat("a\r\n", 5000)));
    }

    @Test
    public void longHtmlIsCut() throws Exception {
        assertEquals(1_000_000, htmlPreview(StringUtils.repeat('a', 3 * MB)).trim().length());
    }

    @Test
    public void htmlIsReadWithoutACopyOfTheFile() throws Exception {
        assertEquals("<p>text</p>\n", htmlPreview("<p>text</p>"));
        verify(service.bitstreamService, never()).retrieveFile(any(), any(), anyBoolean());
    }

    private String htmlPreview(String html) throws Exception {
        Bitstream bitstream = bitstream("text/html", "page.html");
        service.bitstreamService = mock(BitstreamService.class);
        when(service.bitstreamService.retrieve(context, bitstream))
                .thenReturn(new ByteArrayInputStream(html.getBytes(StandardCharsets.UTF_8)));

        return service.getFilePreviewContent(context, bitstream).get(0).content;
    }

    @Test
    public void gzipFileShowsItsUnpackedSize() throws Exception {
        File file = folder.newFile();
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(file.toPath()))) {
            writeZeros(out, 2 * MB);
        }

        FileInfo root = preview("application/gzip", "data.bin.gz", file).get(0);

        assertEquals("2 MB", root.sub.get("data.bin").size);
    }

    @Test
    public void gzipFileIsNotUnpackedOverTheLimit() throws Exception {
        File file = folder.newFile();
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(file.toPath()))) {
            writeZeros(out, 101 * MB);
        }

        assertTrue(preview("application/gzip", "data.bin.gz", file).isEmpty());
    }

    @Test
    public void tarGzipFileListsTheEntriesUpToTheLimit() throws Exception {
        File file = folder.newFile();
        try (TarArchiveOutputStream out = new TarArchiveOutputStream(
                new GZIPOutputStream(Files.newOutputStream(file.toPath())))) {
            for (String name : List.of("docs/first.bin", "docs/big.bin", "docs/last.bin")) {
                TarArchiveEntry entry = new TarArchiveEntry(name);
                entry.setSize(name.contains("big") ? 101 * MB : 10);
                out.putArchiveEntry(entry);
                writeZeros(out, (int) entry.getSize());
                out.closeArchiveEntry();
            }
        }

        FileInfo docs = preview("application/gzip", "data.tar.gz", file).get(0);

        assertTrue(docs.sub.containsKey("first.bin"));
        assertFalse(docs.sub.containsKey("last.bin"));
    }

    @Test
    public void tarEntryWithALongNameIsListed() throws Exception {
        String name = StringUtils.repeat('a', 1500);

        for (int mode : List.of(TarArchiveOutputStream.LONGFILE_GNU, TarArchiveOutputStream.LONGFILE_POSIX)) {
            File file = folder.newFile();
            try (TarArchiveOutputStream out = new TarArchiveOutputStream(Files.newOutputStream(file.toPath()))) {
                out.setLongFileMode(mode);
                out.putArchiveEntry(new TarArchiveEntry("docs/" + name));
                out.closeArchiveEntry();
            }

            FileInfo docs = preview("application/x-tar", "data.tar", file).get(0);

            assertEquals(Set.of(name), docs.sub.keySet());
        }
    }

    @Test
    public void tarFileListsTheEntriesUpToATooLongHeader() throws Exception {
        byte[] header = paxRecord("path=" + StringUtils.repeat('a', 300_000));

        for (byte type : List.of(TarConstants.LF_GNUTYPE_LONGNAME, TarConstants.LF_PAX_EXTENDED_HEADER_LC)) {
            assertEquals(Set.of("first.bin"), tarEntries(out -> writeTarEntry(out, "header", type, header)));
        }
    }

    @Test
    public void tarFileListsTheEntriesUpToTooManyHeaders() throws Exception {
        assertEquals(Set.of("first.bin"), tarEntries(out -> {
            for (int i = 0; i < 1000; i++) {
                writeTarEntry(out, "header", TarConstants.LF_GNUTYPE_LONGNAME, new byte[0]);
            }
        }));
    }

    @Test
    public void tarFileListsTheEntriesUpToTooLongGlobalHeaders() throws Exception {
        assertEquals(Set.of("first.bin", "0.bin", "1.bin"), tarEntries(out -> {
            for (int i = 0; i < 5; i++) {
                TarArchiveEntry header = new TarArchiveEntry("header", TarConstants.LF_PAX_GLOBAL_EXTENDED_HEADER);
                header.addPaxHeader("key" + i, StringUtils.repeat('a', 1500));
                out.putArchiveEntry(header);
                writeTarEntry(out, "docs/" + i + ".bin", TarConstants.LF_NORMAL, new byte[0]);
            }
        }));
    }

    @Test
    public void tarFileWithASparseFileIsListed() throws Exception {
        assertEquals(Set.of("first.bin", "sparse.bin", "last.bin"), tarEntries(out ->
                writeSparseFile(out, 1000, "1\n0\n1000\n", 512 + 1000)));
    }

    @Test
    public void tarFileListsTheEntriesUpToATooLongSparseMap() throws Exception {
        String map = "100000\n" + StringUtils.repeat("0\n0\n", 100_000);

        assertEquals(Set.of("first.bin"), tarEntries(out -> writeSparseFile(out, 1000, map, map.length())));
        // The size of a folder is only in its header, no content follows
        assertEquals(Set.of("first.bin"), tarEntries(out -> {
            TarArchiveEntry directory = new TarArchiveEntry("docs/folder/", TarConstants.LF_DIR);
            directory.setSize(100 * MB);
            out.putArchiveEntry(directory);
            out.closeArchiveEntry();
            writeSparseFile(out, 1000, map, map.length());
        }));
    }

    @Test
    public void tarFileListsTheEntriesUpToATooLongSparseFile() throws Exception {
        assertEquals(Set.of("first.bin", "sparse.bin"), tarEntries(out ->
                writeSparseFile(out, 2_000_000_000, "1\n1999999999\n1\n", 512 + 1)));
    }

    @Test
    public void entryWithoutATrailingSlashIsAFile() throws Exception {
        String folderPath = folder.getRoot().getAbsolutePath().replace('\\', '/');

        List<FileInfo> infos = preview("application/zip", "data.zip", zip(folderPath));

        FileInfo current = infos.get(0);
        while (current.sub != null) {
            current = current.sub.values().iterator().next();
        }
        assertEquals(folder.getRoot().getName(), current.name);
        assertFalse(current.isDirectory);
    }

    @Test
    public void tooDeepEntryIsLeftOut() throws Exception {
        List<FileInfo> infos = preview("application/zip", "data.zip",
                zip(StringUtils.repeat("a/", 101) + "deep.txt", "docs/readme.txt"));

        assertEquals(1, infos.size());
        assertEquals("docs", infos.get(0).name);
    }

    @Test
    public void entryWithATooLongPathIsLeftOut() throws Exception {
        List<FileInfo> infos = preview("application/zip", "data.zip",
                zip(StringUtils.repeat('a', 2001), StringUtils.repeat('b', 2000)));

        assertEquals(Set.of(StringUtils.repeat('b', 2000)), infos.get(0).sub.keySet());
    }

    @Test
    public void xzFileShowsItsUnpackedSize() throws Exception {
        FileInfo root = preview("application/x-xz", "data.bin.xz", xz(XZ_DICTIONARY_64_MB)).get(0);

        assertEquals("2 MB", root.sub.get("data.bin").size);
    }

    @Test
    public void xzFileThatNeedsTooMuchMemoryHasNoPreview() throws Exception {
        assertTrue(preview("application/x-xz", "data.bin.xz", xz(XZ_DICTIONARY_1_GB)).isEmpty());
    }

    @Test
    public void sevenZipFileListsItsEntries() throws Exception {
        File file = folder.newFile();
        try (SevenZOutputFile out = new SevenZOutputFile(file)) {
            for (String name : List.of("docs/first.txt", "docs/second.txt")) {
                SevenZArchiveEntry entry = new SevenZArchiveEntry();
                entry.setName(name);
                out.putArchiveEntry(entry);
                out.write(new byte[3 * MB]);
                out.closeArchiveEntry();
            }
        }

        FileInfo docs = preview("application/x-7z-compressed", "data.7z", file).get(0);

        assertEquals(Set.of("first.txt", "second.txt"), docs.sub.keySet());
        assertEquals("3 MB", docs.sub.get("first.txt").size);
    }

    /**
     * @param dictionaryBits the size of the dictionary as it is stored in the header of the block
     */
    private File xz(int dictionaryBits) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (OutputStream out = new XZCompressorOutputStream(bytes, 1)) {
            writeZeros(out, 2 * MB);
        }
        ByteBuffer data = ByteBuffer.wrap(bytes.toByteArray()).order(ByteOrder.LITTLE_ENDIAN);
        // The stream header has 12 bytes. The block header starts with its size and ends with its checksum.
        int checksumPosition = 12 + data.get(12) * 4;
        data.put(16, (byte) dictionaryBits);
        CRC32 checksum = new CRC32();
        checksum.update(data.array(), 12, checksumPosition - 12);
        data.putInt(checksumPosition, (int) checksum.getValue());
        File file = folder.newFile();
        Files.write(file.toPath(), data.array());
        return file;
    }

    private interface TarContent {
        void write(TarArchiveOutputStream out) throws IOException;
    }

    /**
     * @return the files listed for a tar with docs/first.bin, the content and docs/last.bin
     */
    private Set<String> tarEntries(TarContent content) throws Exception {
        File file = folder.newFile();
        try (TarArchiveOutputStream out = new TarArchiveOutputStream(Files.newOutputStream(file.toPath()))) {
            // longer than the limit of the headers
            writeTarEntry(out, "docs/first.bin", TarConstants.LF_NORMAL, new byte[MB]);
            content.write(out);
            writeTarEntry(out, "docs/last.bin", TarConstants.LF_NORMAL, new byte[0]);
        }
        return preview("application/x-tar", "data.tar", file).get(0).sub.keySet();
    }

    private void writeTarEntry(TarArchiveOutputStream out, String name, byte type, byte[] content)
            throws IOException {
        TarArchiveEntry entry = new TarArchiveEntry(name, type);
        entry.setSize(content.length);
        out.putArchiveEntry(entry);
        out.write(content);
        out.closeArchiveEntry();
    }

    private void writeSparseFile(TarArchiveOutputStream out, int realSize, String map, int size) throws IOException {
        ByteArrayOutputStream header = new ByteArrayOutputStream();
        for (String value : List.of("major=1", "minor=0", "name=docs/sparse.bin", "realsize=" + realSize)) {
            header.write(paxRecord("GNU.sparse." + value));
        }
        writeTarEntry(out, "header", TarConstants.LF_PAX_EXTENDED_HEADER_LC, header.toByteArray());
        writeTarEntry(out, "sparse", TarConstants.LF_NORMAL,
                Arrays.copyOf(map.getBytes(StandardCharsets.UTF_8), size));
    }

    /**
     * A pax record starts with its own length.
     */
    private byte[] paxRecord(String value) {
        int length = value.length() + 2;
        while (length != value.length() + 2 + String.valueOf(length).length()) {
            length = value.length() + 2 + String.valueOf(length).length();
        }
        return (length + " " + value + "\n").getBytes(StandardCharsets.UTF_8);
    }

    private File zip(String... names) throws IOException {
        File file = folder.newFile();
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(file.toPath()))) {
            for (String name : names) {
                out.putNextEntry(new ZipEntry(name));
                out.closeEntry();
            }
        }
        return file;
    }

    private void writeZeros(OutputStream out, int size) throws IOException {
        byte[] block = new byte[MB];
        for (int left = size; left > 0; left -= MB) {
            out.write(block, 0, Math.min(left, MB));
        }
    }

    private String previewText(String mimeType, String content) throws Exception {
        File file = folder.newFile();
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
        return preview(mimeType, "file.txt", file).get(0).content;
    }

    private List<FileInfo> preview(String mimeType, String name, File file) throws Exception {
        return service.processFileToFilePreview(context, bitstream(mimeType, name), file);
    }

    private Bitstream bitstream(String mimeType, String name) throws Exception {
        BitstreamFormat format = mock(BitstreamFormat.class);
        when(format.getMIMEType()).thenReturn(mimeType);
        Bitstream bitstream = mock(Bitstream.class);
        when(bitstream.getFormat(context)).thenReturn(format);
        when(bitstream.getName()).thenReturn(name);
        return bitstream;
    }
}
