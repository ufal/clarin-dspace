/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.storage.secure;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Tests write path validation against a symlinked base directory.
 */
public class SecureFileAccessTest {

    @Rule
    public TemporaryFolder tempDir = new TemporaryFolder();

    @Test
    public void validatePathForWrite_acceptsChildOfSymlinkedBase() throws IOException {
        Path target = tempDir.newFolder("target").toPath().toRealPath();
        Path link = tempDir.getRoot().toPath().toAbsolutePath().resolve("link");
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            Assume.assumeNoException(e);
        }

        String base = link.toString();
        String candidate = SecureFileAccess.calculateAbsolutePathUsingBaseDir("item/file.txt", base);
        assertEquals(target.resolve("item/file.txt"),
                SecureFileAccess.validatePathForWrite(candidate, List.of(base), "itemexport"));
        String outside = link.resolve("../outside").toString();
        assertThrows(IOException.class,
                () -> SecureFileAccess.validatePathForWrite(outside, List.of(base), "itemexport"));
    }
}
