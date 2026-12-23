/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.content;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.utils.IOUtils;

/**
 * Tar stream for listing the entries. It limits the headers, because they are read into memory, and the sparse
 * files, because their holes are read as zeros. Over a limit it throws an IOException.
 */
class LimitedTarInputStream extends TarArchiveInputStream {

    private static final int MAX_HEADER_SIZE = 256 * 1024;
    /** Global headers are applied to every entry of the archive. */
    private static final int MAX_GLOBAL_HEADER_SIZE = 4 * 1024;
    private static final long MAX_SPARSE_SIZE = 1024L * 1024 * 1024;

    private final LimitedInputStream source;
    private long globalHeaderSize = 0;
    private long sparseSize = 0;

    LimitedTarInputStream(InputStream is) {
        this(new LimitedInputStream(is));
    }

    private LimitedTarInputStream(LimitedInputStream source) {
        super(source);
        this.source = source;
    }

    /**
     * Skip the content of the current entry and read the headers of the next one.
     *
     * @return the next entry, or null at the end of the archive
     * @throws IOException if the archive cannot be read or is over a limit
     */
    TarArchiveEntry nextEntry() throws IOException {
        TarArchiveEntry current = getCurrentEntry();
        if (current != null && current.isSparse()) {
            sparseSize += current.getRealSize();
            checkLimit(sparseSize, MAX_SPARSE_SIZE);
        }
        if (current != null) {
            source.allowed = Long.MAX_VALUE;
            IOUtils.skip(this, Long.MAX_VALUE);
        }
        source.allowed = MAX_HEADER_SIZE;
        return getNextEntry();
    }

    /**
     * The parent calls this also after each header that belongs to the next entry.
     */
    @Override
    public TarArchiveEntry getNextEntry() throws IOException {
        TarArchiveEntry current = getCurrentEntry();
        if (current != null && current.isGlobalPaxHeader()) {
            globalHeaderSize += current.getSize();
            checkLimit(globalHeaderSize, MAX_GLOBAL_HEADER_SIZE);
        }
        return super.getNextEntry();
    }

    private static void checkLimit(long size, long limit) throws IOException {
        if (size > limit) {
            throw new IOException("The tar archive is over the limit of " + limit + " bytes.");
        }
    }

    /**
     * Fails after the allowed number of bytes.
     */
    private static class LimitedInputStream extends FilterInputStream {
        private long allowed = MAX_HEADER_SIZE;

        LimitedInputStream(InputStream is) {
            super(is);
        }

        @Override
        public int read() throws IOException {
            int value = super.read();
            count(value < 0 ? 0 : 1);
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int size = super.read(buffer, offset, length);
            count(Math.max(size, 0));
            return size;
        }

        @Override
        public long skip(long length) throws IOException {
            long size = super.skip(length);
            count(size);
            return size;
        }

        private void count(long size) throws IOException {
            allowed -= size;
            if (allowed < 0) {
                throw new IOException("The headers of a tar entry are over " + MAX_HEADER_SIZE + " bytes.");
            }
        }
    }
}
