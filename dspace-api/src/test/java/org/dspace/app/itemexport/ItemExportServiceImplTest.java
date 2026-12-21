/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.itemexport;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.dspace.content.Bitstream;
import org.dspace.content.Bundle;
import org.dspace.content.Item;
import org.dspace.content.service.BitstreamService;
import org.dspace.storage.secure.SecureFileAccess;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

/**
 * Tests bitstream export when a name normalizes to an existing path.
 */
public class ItemExportServiceImplTest {

    private static final int MAX_VALIDATIONS = 20;

    @Rule
    public TemporaryFolder tempDir = new TemporaryFolder();

    @Test
    public void writeBitstreams_nameNormalizesToManifest() throws Exception {
        assertCollisionResolved("folder/../contents");
    }

    @Test
    public void writeBitstreams_nameNormalizesToItemDirectory() throws Exception {
        assertCollisionResolved("folder/..");
    }

    @Test
    public void writeBitstreams_normalizedCollisionUsesForwardSlashInManifest() throws Exception {
        Path itemDir = tempDir.getRoot().toPath().toRealPath();
        Path existing = itemDir.resolve("a/b.txt");
        byte[] original = "existing content".getBytes(StandardCharsets.UTF_8);
        Files.createDirectory(existing.getParent());
        Files.write(existing, original);

        byte[] content = "bitstream content".getBytes(StandardCharsets.UTF_8);
        ItemExportServiceImpl service = new ItemExportServiceImpl();
        service.bitstreamService = mock(BitstreamService.class);
        Item item = mockItemWithBitstream(service.bitstreamService, "a/./b.txt", content);
        service.writeBitstreams(null, item, itemDir.toFile(), false);

        List<String> lines = Files.readAllLines(itemDir.resolve("contents"));
        assertEquals(1, lines.size());
        assertEquals("1_a/b.txt", lines.get(0).split("\t")[0]);
        assertArrayEquals(content, Files.readAllBytes(itemDir.resolve("1_a/b.txt")));
        assertArrayEquals(original, Files.readAllBytes(existing));
    }

    private void assertCollisionResolved(String name) throws Exception {
        Path itemDir = tempDir.getRoot().toPath().toRealPath();
        byte[] content = "bitstream content".getBytes(StandardCharsets.UTF_8);
        ItemExportServiceImpl service = new ItemExportServiceImpl();
        service.bitstreamService = mock(BitstreamService.class);
        Item item = mockItemWithBitstream(service.bitstreamService, name, content);

        AtomicInteger validations = new AtomicInteger();
        try (MockedStatic<SecureFileAccess> access = Mockito.mockStatic(SecureFileAccess.class, CALLS_REAL_METHODS)) {
            access.when(() -> SecureFileAccess.validatePathForWrite(anyString(), anyList(), anyString()))
                    .thenAnswer(invocation -> {
                        if (validations.incrementAndGet() > MAX_VALIDATIONS) {
                            throw new AssertionError("Exceeded " + MAX_VALIDATIONS + " path validations for " + name);
                        }
                        return invocation.callRealMethod();
                    });
            service.writeBitstreams(null, item, itemDir.toFile(), false);
        }

        Path manifest = itemDir.resolve("contents");
        List<String> lines = Files.readAllLines(manifest);
        assertEquals(1, lines.size());
        String[] fields = lines.get(0).split("\t");
        assertEquals(2, fields.length);
        assertEquals("bundle:ORIGINAL", fields[1]);
        Path relative = Path.of(fields[0]);
        assertFalse(relative.isAbsolute());
        Path exported = itemDir.resolve(relative).toRealPath();
        assertTrue(exported.startsWith(itemDir));
        assertFalse(exported.equals(manifest));
        assertArrayEquals(content, Files.readAllBytes(exported));
    }

    private Item mockItemWithBitstream(BitstreamService service, String name, byte[] content) throws Exception {
        Item item = mock(Item.class);
        Bundle bundle = mock(Bundle.class);
        Bitstream bitstream = mock(Bitstream.class);
        when(item.getBundles()).thenReturn(List.of(bundle));
        when(bundle.getBitstreams()).thenReturn(List.of(bitstream));
        when(bundle.getName()).thenReturn("ORIGINAL");
        when(bundle.getPrimaryBitstream()).thenReturn(null);
        when(bitstream.getName()).thenReturn(name);
        when(bitstream.getDescription()).thenReturn(null);
        when(service.isRegisteredBitstream(bitstream)).thenReturn(false);
        when(service.retrieve(null, bitstream)).thenAnswer(invocation -> new ByteArrayInputStream(content));
        return item;
    }
}
